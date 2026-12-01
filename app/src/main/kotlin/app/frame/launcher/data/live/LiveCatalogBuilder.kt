package app.frame.launcher.data.live

import android.util.Log
import app.frame.launcher.data.GenreTable
import app.frame.launcher.data.LanguagePreferencesRules
import app.frame.launcher.data.ProviderMapRepository
import app.frame.launcher.data.RegionSnapshotRepository
import app.frame.launcher.data.SetupLanguageChoices
import app.frame.launcher.data.model.AppEntry
import app.frame.launcher.data.model.LiveCatalog
import app.frame.launcher.data.model.MediaCreditPerson
import app.frame.launcher.data.model.MediaItem
import app.frame.launcher.data.model.ProviderMapEntry
import app.frame.launcher.data.tmdb.TmdbClient
import app.frame.launcher.data.tmdb.TmdbDetailResponse
import app.frame.launcher.data.tmdb.TmdbDiscoverItem
import app.frame.launcher.data.tmdb.TmdbImagesDto
import app.frame.launcher.data.tmdb.TmdbPersonCombinedCreditsResponse
import app.frame.launcher.data.tmdb.TmdbVideoDto
import app.frame.launcher.data.trakt.TraktPlaybackEntry
import app.frame.launcher.data.trakt.TraktShowProgressEntry
import app.frame.launcher.data.trakt.TraktUserData
import app.frame.launcher.data.tv.TvProgramRecord
import app.frame.launcher.data.tv.TvReadResult
import app.frame.launcher.domain.rules.LiveDataRules
import app.frame.launcher.domain.rules.LocalizedText
import app.frame.launcher.domain.rules.TasteFeature
import app.frame.launcher.domain.rules.TasteFeatureType
import app.frame.launcher.domain.rules.isLatinScriptLanguage
import app.frame.launcher.ui.stage.ClearLogoManager
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.ceil

data class PlatformPoolStats(
  val appId: String,
  val appName: String,
  val installed: Boolean,
  val newCount: Int,
  val popularCount: Int,
  val tvFreshCount: Int,
  val channelCount: Int,
)

data class LiveBuildOutput(
  val catalog: LiveCatalog,
  val stats: List<PlatformPoolStats>,
  val staleTvPackages: List<String>,
  val watchNextCount: Int,
  val traktPlaybackCount: Int = 0,
  val traktWatchedCount: Int = 0,
  val traktRecsCount: Int = 0,
  val suggestedCount: Int = 0,
)

/**
 * Converts TMDB and `TvProviderReader` output into the `LiveCatalog` model
 * according to §11.1, §11.3, and §11.5 rules.
 */
class LiveCatalogBuilder(
  internal val providerMapRepository: ProviderMapRepository,
  internal val tmdbClient: TmdbClient,
  internal val clearLogoManager: ClearLogoManager?,
  internal val historyStore: CatalogHistoryStore,
  internal val genreTable: GenreTable = GenreTable.EMPTY,
  internal val regionSnapshotRepository: RegionSnapshotRepository = RegionSnapshotRepository(emptyMap()),
) {
  internal val isoDateFormatter: DateTimeFormatter = DateTimeFormatter.ISO_LOCAL_DATE

  private data class BuildContext(
    val locale: Locale,
    val region: String,
    val choices: SetupLanguageChoices,
    val uiLanguage: String,
    val language: String,
    val summaryTmdbLanguage: String,
    val titleTmdbLanguage: String?,
    val tvSearchLanguages: List<String>,
    val detailLanguageSignature: String,
    val catalogSignature: String,
    val todayDate: LocalDate,
    val todayStr: String,
    val recentSinceStr: String,
    val movieDigitalSinceStr: String,
    val moviePrimarySinceStr: String,
    val seriesSinceStr: String,
    val todayEpochDay: Long,
    val nowMs: Long,
    val tmdbEnabled: Boolean,
    val regionPriorities: Map<Int, Int>,
    val activeEntries: List<ProviderMapEntry>,
    val activeEntriesById: Map<String, ProviderMapEntry>,
    val dockAppOrder: List<String>,
    val selectedPlatformIds: List<String>?,
    val installedPackages: Set<String>,
    val installedIds: Set<String>,
    val tvData: TvReadResult,
    val traktData: TraktUserData,
    val alreadyWatchedKeys: Set<String>,
    val fullyWatchedKeys: Set<String>,
    val keptRegions: Set<String>,
    val keptOverviewLangs: Set<String>,
    val detailCache: MutableMap<String, TmdbDetailResponse>,
    val matchCache: MutableMap<String, CachedTmdbMatch>,
    val semaphore: Semaphore,
    val newDetails: MutableMap<String, TmdbDetailResponse>,
  )

  private data class BuildPoolsResult(
    val rawPools: Map<String, RawPlatformPool>,
    val matchedWatchNext: List<MatchedTvRecord>,
    val seasonConfirmDetails: Map<String, TmdbDetailResponse>,
    val platformPools: Map<String, PlatformCandidatePools>,
    val localBoostCandidates: List<PoolCandidate>,
    val voteFilteredTrending: List<TmdbDiscoverItem>,
  )

  private data class BuildNowResult(
    val resolvedContinue: List<ContinueWatchCandidate>,
    val tasteAffinities: Map<TasteFeatureType, Map<String, Double>>,
    val nowSelectedSpecs: List<SelectedSpec>,
  )

  private data class BuildChannelsResult(
    val matchedTvByApp: Map<String, List<MatchedTvRecord>>,
    val channelSpecsByApp: Map<String, List<SelectedSpec>>,
  )

  suspend fun build(
    installedPackages: Set<String>,
    preferredDockIds: List<String>,
    hiddenAppIds: Set<String>,
    tvData: TvReadResult,
    selectedPlatformIds: List<String>? = null,
    languageChoices: SetupLanguageChoices? = null,
    traktData: TraktUserData = TraktUserData(),
    hasTvListingsPermission: Boolean = tvData.watchNext.isNotEmpty(),
    nowMs: Long = System.currentTimeMillis(),
    extraDockEntries: List<ProviderMapEntry> = emptyList(),
    onProgress: ((completed: Int, total: Int) -> Unit)? = null,
  ): LiveBuildOutput = coroutineScope {
    val ctx = initBuildContext(
      installedPackages = installedPackages,
      preferredDockIds = preferredDockIds,
      hiddenAppIds = hiddenAppIds,
      tvData = tvData,
      selectedPlatformIds = selectedPlatformIds,
      languageChoices = languageChoices,
      traktData = traktData,
      hasTvListingsPermission = hasTvListingsPermission,
      nowMs = nowMs,
      extraDockEntries = extraDockEntries,
    )
    val poolsResult = buildPlatformPoolsStep(ctx, onProgress)
    val nowResult = buildNowSelectionStep(ctx, poolsResult)
    val channelsResult = buildChannelsStep(ctx, poolsResult, nowResult)

    // 5. Resolve details and clean clearlogos eagerly for Now and channel items 1..10;
    // items 11..20 stay lightweight and are completed in the background by PrepQueue.
    val cleanLogosByKey = resolveEagerDetailsAndLogosStep(
      ctx = ctx,
      nowSelectedSpecs = nowResult.nowSelectedSpecs,
      channelSpecsByApp = channelsResult.channelSpecsByApp,
    )

    // 6. Build MediaItem objects and deduplicate matching TMDB items
    materializeBuildOutputStep(
      ctx = ctx,
      poolsResult = poolsResult,
      nowResult = nowResult,
      channelsResult = channelsResult,
      cleanLogosByKey = cleanLogosByKey,
    )
  }

  private suspend fun initBuildContext(
    installedPackages: Set<String>,
    preferredDockIds: List<String>,
    hiddenAppIds: Set<String>,
    tvData: TvReadResult,
    selectedPlatformIds: List<String>?,
    languageChoices: SetupLanguageChoices?,
    traktData: TraktUserData,
    hasTvListingsPermission: Boolean,
    nowMs: Long,
    extraDockEntries: List<ProviderMapEntry>,
  ): BuildContext = coroutineScope {
    val locale = tmdbClient.systemLocale()
    val region = tmdbClient.systemRegion(locale)
    val choices = languageChoices ?: LanguagePreferencesRules.defaultPreferences(locale.toLanguageTag())
    val uiLanguage = choices.uiLanguage
    val language = tmdbClient.bcp47ForTmdb(uiLanguage)
    val summaryTmdbLanguage = when (choices.summaryLanguage.lowercase(Locale.US)) {
      LanguagePreferencesRules.LANG_GLOBAL,
      LanguagePreferencesRules.LANG_ORIGINAL,
      -> "en-US"
      else -> tmdbClient.bcp47ForTmdb(choices.summaryLanguage)
    }
    val systemLanguageTag = tmdbClient.bcp47ForTmdb(locale.toLanguageTag())
    val titleTmdbLanguage = when (choices.titleLanguage.lowercase(Locale.US)) {
      LanguagePreferencesRules.LANG_ORIGINAL -> null
      LanguagePreferencesRules.LANG_GLOBAL -> "en-US"
      else -> tmdbClient.bcp47ForTmdb(choices.titleLanguage)
    }
    val tvSearchLanguages = deduplicateSearchLanguages(
      listOfNotNull(systemLanguageTag, language, titleTmdbLanguage, summaryTmdbLanguage, "en-US"),
    )
    val detailLanguageSignature = detailLanguageSignature(choices)
    val catalogSignature = catalogSignature(choices, hasTvListingsPermission)
    val todayDate = Instant.ofEpochMilli(nowMs).atZone(ZoneId.systemDefault()).toLocalDate()
    val todayStr = todayDate.format(isoDateFormatter)
    val recentSinceStr = todayDate.minusYears(LiveDataRules.POPULAR_RECENT_YEARS).format(isoDateFormatter)
    val movieDigitalSinceStr = todayDate.minusDays(LiveDataRules.NEW_MOVIE_DIGITAL_WINDOW_DAYS).format(isoDateFormatter)
    val moviePrimarySinceStr = todayDate.minusDays(LiveDataRules.NEW_MOVIE_PRIMARY_WINDOW_DAYS).format(isoDateFormatter)
    val seriesSinceStr = todayDate.minusDays(LiveDataRules.NEW_SERIES_WINDOW_DAYS).format(isoDateFormatter)
    val todayEpochDay = historyStore.epochDayFor(nowMs)

    val tmdbEnabled = tmdbClient.isConfigured
    val regionPriorities = when {
      regionSnapshotRepository.isBundledRegion(region) -> regionSnapshotRepository.prioritiesForRegion(region)
      tmdbEnabled -> {
        val moviePrioDeferred = async { tmdbClient.fetchWatchProviders("movie", region, language) }
        val tvPrioDeferred = async { tmdbClient.fetchWatchProviders("tv", region, language) }
        mergeProviderPriorities(moviePrioDeferred.await(), tvPrioDeferred.await())
      }
      else -> emptyMap()
    }

    val activeEntries = resolveActiveDockEntries(
      installedPackages = installedPackages,
      preferredDockIds = preferredDockIds,
      hiddenAppIds = hiddenAppIds,
      selectedPlatformIds = selectedPlatformIds,
      regionPriorities = regionPriorities,
      tmdbEnabled = tmdbEnabled,
      extraDockEntries = extraDockEntries,
      region = region,
    )
    val activeEntriesById = activeEntries.associateBy { it.id }
    val dockAppOrder = activeEntries.map { it.id }
    val installedIds = (providerMapRepository.entries + extraDockEntries)
      .filter { it.packageNameForRegion(region) in installedPackages }
      .mapTo(mutableSetOf()) { it.id }

    val alreadyWatchedKeys = buildAlreadyWatchedKeys(traktData)
    val fullyWatchedKeys = buildFullyWatchedKeys(traktData)
    val keptRegions = setOf(region.uppercase(Locale.US))
    val keptOverviewLangs = setOfNotNull(
      "en",
      uiLanguage.substringBefore('-').lowercase(Locale.US),
      choices.summaryLanguage.substringBefore('-').lowercase(Locale.US),
      choices.titleLanguage.substringBefore('-').lowercase(Locale.US),
      locale.language.lowercase(Locale.US),
    )

    val detailCache = historyStore.loadDetailCache(nowMs, requiredLanguageTag = detailLanguageSignature)
    val matchCache = historyStore.loadMatchCache(nowMs)
    val semaphore = Semaphore(LiveDataRules.TMDB_CONCURRENCY_LIMIT)
    val newDetails = mutableMapOf<String, TmdbDetailResponse>()

    BuildContext(
      locale = locale,
      region = region,
      choices = choices,
      uiLanguage = uiLanguage,
      language = language,
      summaryTmdbLanguage = summaryTmdbLanguage,
      titleTmdbLanguage = titleTmdbLanguage,
      tvSearchLanguages = tvSearchLanguages,
      detailLanguageSignature = detailLanguageSignature,
      catalogSignature = catalogSignature,
      todayDate = todayDate,
      todayStr = todayStr,
      recentSinceStr = recentSinceStr,
      movieDigitalSinceStr = movieDigitalSinceStr,
      moviePrimarySinceStr = moviePrimarySinceStr,
      seriesSinceStr = seriesSinceStr,
      todayEpochDay = todayEpochDay,
      nowMs = nowMs,
      tmdbEnabled = tmdbEnabled,
      regionPriorities = regionPriorities,
      activeEntries = activeEntries,
      activeEntriesById = activeEntriesById,
      dockAppOrder = dockAppOrder,
      selectedPlatformIds = selectedPlatformIds,
      installedPackages = installedPackages,
      installedIds = installedIds,
      tvData = tvData,
      traktData = traktData,
      alreadyWatchedKeys = alreadyWatchedKeys,
      fullyWatchedKeys = fullyWatchedKeys,
      keptRegions = keptRegions,
      keptOverviewLangs = keptOverviewLangs,
      detailCache = detailCache,
      matchCache = matchCache,
      semaphore = semaphore,
      newDetails = newDetails,
    )
  }

  private suspend fun buildPlatformPoolsStep(
    ctx: BuildContext,
    onProgress: ((completed: Int, total: Int) -> Unit)?,
  ): BuildPoolsResult = coroutineScope {
    // 1. Fetch New and Popular pools for each dock platform (if TMDB is configured)
    val rawPools = fetchAllPlatformPools(
      entries = ctx.activeEntries,
      region = ctx.region,
      language = ctx.summaryTmdbLanguage,
      movieDigitalSinceStr = ctx.movieDigitalSinceStr,
      moviePrimarySinceStr = ctx.moviePrimarySinceStr,
      seriesSinceStr = ctx.seriesSinceStr,
      recentSinceStr = ctx.recentSinceStr,
      todayStr = ctx.todayStr,
      tmdbEnabled = ctx.tmdbEnabled,
      alreadyWatchedKeys = ctx.alreadyWatchedKeys,
      onProgress = onProgress,
    )

    val matchedWatchNext = matchTvRecords(
      records = ctx.tvData.watchNext,
      searchLanguages = ctx.tvSearchLanguages,
      matchCache = ctx.matchCache,
      semaphore = ctx.semaphore,
      nowMs = ctx.nowMs,
      tmdbEnabled = ctx.tmdbEnabled,
    )
    val userWatchedSeriesKeys = buildUserWatchedSeriesKeys(ctx.traktData, matchedWatchNext)

    // Confirm New pool candidates (§11.9: films via discover digital/primary without release_dates;
    // series with first_air_date <= 60d directly, only older returning series need details for seasons).
    val seasonConfirmDetails = ConcurrentHashMap<String, TmdbDetailResponse>()
    if (ctx.tmdbEnabled) {
      val seriesNeedingSeasonConfirm = rawPools.values
        .flatMap { it.newItems }
        .filter { !it.adult }
        .filter { (it.mediaType ?: "movie") == "tv" }
        .filter { LiveDataRules.EXCLUDED_GENRES_NEW.none { g -> g in it.genreIds } }
        .filter { "tv:${it.id}" !in ctx.alreadyWatchedKeys }
        .filter { !isDiscoverFirstAirRecentImpl(it.firstAirDate, ctx.todayDate) }
        .distinctBy { "tv:${it.id}" }

      seriesNeedingSeasonConfirm.map { item ->
        async {
          val key = "tv:${item.id}"
          val cached = synchronized(ctx.newDetails) { ctx.detailCache[key] }
          if (cached != null) {
            seasonConfirmDetails[key] = cached
          } else {
            ctx.semaphore.withPermit { tmdbClient.fetchBaseDetails("tv", item.id, ctx.summaryTmdbLanguage) }
              ?.let { seasonConfirmDetails[key] = it }
          }
        }
      }.awaitAll()
    }

    // Relative vote threshold (pool median) & confirmed New / Popular candidate lists (already-watched excluded)
    val platformPools = buildPlatformCandidatePools(
      activeEntriesById = ctx.activeEntriesById,
      rawPools = rawPools,
      alreadyWatchedKeys = ctx.alreadyWatchedKeys,
      userWatchedSeriesKeys = userWatchedSeriesKeys,
      region = ctx.region,
      todayDate = ctx.todayDate,
      detailCache = ctx.detailCache,
      seasonConfirmDetails = seasonConfirmDetails,
    )

    // Trending/all/day pool (genre, adult, already-watched, and relative vote threshold pre-filter)
    val rawTrending = if (ctx.tmdbEnabled) {
      tmdbClient.fetchTrendingDay(ctx.summaryTmdbLanguage, page = 1)
        .filter { !it.adult && (it.mediaType == "movie" || it.mediaType == "tv") }
        .filter { LiveDataRules.EXCLUDED_GENRES_NOW.none { g -> g in it.genreIds } }
        .filter { "${it.mediaType}:${it.id}" !in ctx.alreadyWatchedKeys }
    } else {
      emptyList()
    }
    val voteFilteredTrending = filterByMedianVote(rawTrending)
      .filter { it.voteCount > 0 }

    // 2. Match TV Watch Next and fresh TV listing items to TMDB

    // Local-origin boost (20% floor): fetch extra local popular items if dock platforms lack local titles
    val localBoostCandidates = if (ctx.tmdbEnabled) {
      fetchLocalBoostCandidates(
        entries = ctx.activeEntries,
        region = ctx.region,
        language = ctx.summaryTmdbLanguage,
        logoLanguage = ctx.choices.logoLanguage,
        summaryLanguage = ctx.choices.summaryLanguage,
        titleTmdbLanguage = ctx.titleTmdbLanguage,
        recentSinceStr = ctx.recentSinceStr,
        todayStr = ctx.todayStr,
        todayDate = ctx.todayDate,
        dockOrder = ctx.dockAppOrder,
        installedIds = ctx.installedIds,
        regionPriorities = ctx.regionPriorities,
        alreadyWatchedKeys = ctx.alreadyWatchedKeys,
        detailCache = ctx.detailCache,
        newDetails = ctx.newDetails,
        semaphore = ctx.semaphore,
      )
    } else {
      emptyList()
    }

    BuildPoolsResult(
      rawPools = rawPools,
      matchedWatchNext = matchedWatchNext,
      seasonConfirmDetails = seasonConfirmDetails,
      platformPools = platformPools,
      localBoostCandidates = localBoostCandidates,
      voteFilteredTrending = voteFilteredTrending,
    )
  }

  private suspend fun buildNowSelectionStep(
    ctx: BuildContext,
    poolsResult: BuildPoolsResult,
  ): BuildNowResult {
    // 2b. Merge Watch Next with Trakt playback progress & 60-day show next_episode
    val continueAllowedIds = resolveContinueWatchNextAllowedIds(ctx.selectedPlatformIds, ctx.dockAppOrder)
    val mergedContinue = mergeContinueCandidates(
      watchNext = poolsResult.matchedWatchNext.filter { rec ->
        val recKey = if (rec.mediaType != null && rec.tmdbId != null) "${rec.mediaType}:${rec.tmdbId}" else null
        rec.record.appId != null &&
          rec.record.appId in continueAllowedIds &&
          (recKey == null || recKey !in ctx.fullyWatchedKeys)
      },
      traktPlayback = if (ctx.traktData.connected) ctx.traktData.playback else emptyList(),
      traktShowProgress = if (ctx.traktData.connected) ctx.traktData.showProgress else emptyMap(),
      nowMs = ctx.nowMs,
      allowedWatchNextAppIds = continueAllowedIds,
    )
    val resolvedContinue = resolveContinueCandidates(
      candidates = mergedContinue,
      region = ctx.region,
      language = ctx.summaryTmdbLanguage,
      logoLanguage = ctx.choices.logoLanguage,
      summaryLanguage = ctx.choices.summaryLanguage,
      titleTmdbLanguage = ctx.titleTmdbLanguage,
      todayStr = ctx.todayStr,
      dockOrder = ctx.dockAppOrder,
      installedIds = ctx.installedIds,
      regionPriorities = ctx.regionPriorities,
      detailCache = ctx.detailCache,
      newDetails = ctx.newDetails,
      semaphore = ctx.semaphore,
      tmdbEnabled = ctx.tmdbEnabled,
      selectedPlatformIds = ctx.selectedPlatformIds,
    )

    // 3. Build the Now (~20 items) selection plan
    val seenHistory = historyStore.readSeenHistory()
    val trendingCandidates = resolveTrendingCandidates(
      items = poolsResult.voteFilteredTrending,
      region = ctx.region,
      language = ctx.summaryTmdbLanguage,
      logoLanguage = ctx.choices.logoLanguage,
      summaryLanguage = ctx.choices.summaryLanguage,
      titleTmdbLanguage = ctx.titleTmdbLanguage,
      todayStr = ctx.todayStr,
      dockOrder = ctx.dockAppOrder,
      installedIds = ctx.installedIds,
      regionPriorities = ctx.regionPriorities,
      detailCache = ctx.detailCache,
      newDetails = ctx.newDetails,
      seenHistory = seenHistory,
      todayEpochDay = ctx.todayEpochDay,
      semaphore = ctx.semaphore,
      tmdbEnabled = ctx.tmdbEnabled,
    )
    val watchlistCandidates = resolveWatchlistCandidates(
      watchlist = if (ctx.traktData.connected) ctx.traktData.watchlist else emptyList(),
      region = ctx.region,
      language = ctx.summaryTmdbLanguage,
      logoLanguage = ctx.choices.logoLanguage,
      summaryLanguage = ctx.choices.summaryLanguage,
      titleTmdbLanguage = ctx.titleTmdbLanguage,
      todayStr = ctx.todayStr,
      dockOrder = ctx.dockAppOrder,
      installedIds = ctx.installedIds,
      regionPriorities = ctx.regionPriorities,
      detailCache = ctx.detailCache,
      newDetails = ctx.newDetails,
      seenHistory = seenHistory,
      todayEpochDay = ctx.todayEpochDay,
      semaphore = ctx.semaphore,
      tmdbEnabled = ctx.tmdbEnabled,
    )

    // 3b. Taste profile + Suggested pool (§11.3)
    val tasteAffinities = computeTasteAffinities(
      traktData = ctx.traktData,
      matchedWatchNext = poolsResult.matchedWatchNext,
      language = ctx.summaryTmdbLanguage,
      logoLanguage = ctx.choices.logoLanguage,
      summaryLanguage = ctx.choices.summaryLanguage,
      titleTmdbLanguage = ctx.titleTmdbLanguage,
      region = ctx.region,
      detailCache = ctx.detailCache,
      newDetails = ctx.newDetails,
      semaphore = ctx.semaphore,
      tmdbEnabled = ctx.tmdbEnabled,
      nowMs = ctx.nowMs,
    )
    val traktRecCandidates = resolveTraktRecommendations(
      recommendations = if (ctx.traktData.connected) ctx.traktData.recommendations else emptyList(),
      alreadyWatchedKeys = ctx.alreadyWatchedKeys,
      region = ctx.region,
      language = ctx.summaryTmdbLanguage,
      logoLanguage = ctx.choices.logoLanguage,
      summaryLanguage = ctx.choices.summaryLanguage,
      titleTmdbLanguage = ctx.titleTmdbLanguage,
      todayStr = ctx.todayStr,
      dockOrder = ctx.dockAppOrder,
      installedIds = ctx.installedIds,
      regionPriorities = ctx.regionPriorities,
      detailCache = ctx.detailCache,
      newDetails = ctx.newDetails,
      seenHistory = seenHistory,
      todayEpochDay = ctx.todayEpochDay,
      semaphore = ctx.semaphore,
      tmdbEnabled = ctx.tmdbEnabled,
    )
    // Warm details for top pool items so Suggested scoring uses full director/cast credits
    prewarmPoolCandidateDetails(
      platformPools = poolsResult.platformPools,
      language = ctx.summaryTmdbLanguage,
      logoLanguage = ctx.choices.logoLanguage,
      summaryLanguage = ctx.choices.summaryLanguage,
      titleTmdbLanguage = ctx.titleTmdbLanguage,
      region = ctx.region,
      detailCache = ctx.detailCache,
      newDetails = ctx.newDetails,
      semaphore = ctx.semaphore,
      tmdbEnabled = ctx.tmdbEnabled,
    )
    val rankedSuggestedPool = buildRankedSuggestedCandidates(
      traktRecs = traktRecCandidates,
      platformPools = poolsResult.platformPools,
      localBoost = poolsResult.localBoostCandidates,
      trendingCandidates = trendingCandidates,
      alreadyWatchedKeys = ctx.alreadyWatchedKeys,
      affinities = tasteAffinities,
      detailCache = ctx.detailCache,
      region = ctx.region,
    )
    // Verify textless backdrop + region/dock availability for top ranked Suggested candidates
    val verifiedSuggested = verifySuggestedCandidates(
      ranked = rankedSuggestedPool,
      affinities = tasteAffinities,
      region = ctx.region,
      language = ctx.summaryTmdbLanguage,
      logoLanguage = ctx.choices.logoLanguage,
      summaryLanguage = ctx.choices.summaryLanguage,
      titleTmdbLanguage = ctx.titleTmdbLanguage,
      todayStr = ctx.todayStr,
      dockOrder = ctx.dockAppOrder,
      installedIds = ctx.installedIds,
      regionPriorities = ctx.regionPriorities,
      detailCache = ctx.detailCache,
      newDetails = ctx.newDetails,
      semaphore = ctx.semaphore,
      tmdbEnabled = ctx.tmdbEnabled,
    )

    val nowSelectedSpecs = selectNowSpecs(
      continueCandidates = resolvedContinue,
      watchlistCandidates = watchlistCandidates,
      suggestedCandidates = verifiedSuggested,
      installedIds = ctx.installedIds,
      dockOrder = ctx.dockAppOrder,
      platformPools = poolsResult.platformPools,
      trendingCandidates = trendingCandidates,
      localBoost = poolsResult.localBoostCandidates,
      seenHistory = seenHistory,
      todayEpochDay = ctx.todayEpochDay,
      todayDate = ctx.todayDate,
      selectedPlatformIds = ctx.selectedPlatformIds,
    )

    return BuildNowResult(
      resolvedContinue = resolvedContinue,
      tasteAffinities = tasteAffinities,
      nowSelectedSpecs = nowSelectedSpecs,
    )
  }

  private suspend fun buildChannelsStep(
    ctx: BuildContext,
    poolsResult: BuildPoolsResult,
    nowResult: BuildNowResult,
  ): BuildChannelsResult {
    val nowHeadSpecs = nowResult.nowSelectedSpecs.take(LiveDataRules.TV_CHANNEL_HEAD_EXCLUSION_COUNT)
    val nowHeadKeys = nowHeadSpecs.mapTo(mutableSetOf()) { it.canonicalTitleKey }
    val nowHeadTmdbKeys = nowHeadSpecs.mapNotNullTo(mutableSetOf()) { it.tmdbKey }

    // 4. Match fresh TV programs (for channels) and build channels per platform
    val matchedTvByApp = linkedMapOf<String, List<MatchedTvRecord>>()
    for ((appId, records) in ctx.tvData.freshChannelProgramsByAppId) {
      val appListLimit = if (LiveDataRules.isNonContentExempt(appId)) {
        LiveDataRules.CHANNEL_TARGET_COUNT
      } else {
        LiveDataRules.CHANNEL_APP_LIST_MAX
      }
      val nonDuplicate = records.filter { rec ->
        normalizeTitle(rec.title) !in nowHeadKeys
      }.take(appListLimit)
      matchedTvByApp[appId] = matchTvRecords(
        records = nonDuplicate,
        searchLanguages = ctx.tvSearchLanguages,
        matchCache = ctx.matchCache,
        semaphore = ctx.semaphore,
        nowMs = ctx.nowMs,
        tmdbEnabled = ctx.tmdbEnabled,
      ).filter { matched ->
        val k = if (matched.mediaType != null && matched.tmdbId != null) {
          "${matched.mediaType}:${matched.tmdbId}"
        } else {
          null
        }
        k == null || k !in nowHeadTmdbKeys
      }
    }

    val channelSpecsByApp = buildAllChannelSpecs(
      activeEntries = ctx.activeEntries,
      resolvedContinue = nowResult.resolvedContinue,
      matchedTvByApp = matchedTvByApp,
      rawPools = poolsResult.rawPools,
      platformPools = poolsResult.platformPools,
      nowHeadKeys = nowHeadKeys,
      tasteAffinities = nowResult.tasteAffinities,
      detailCache = ctx.detailCache,
      seasonConfirmDetails = poolsResult.seasonConfirmDetails,
    )

    return BuildChannelsResult(
      matchedTvByApp = matchedTvByApp,
      channelSpecsByApp = channelSpecsByApp,
    )
  }

  private suspend fun resolveEagerDetailsAndLogosStep(
    ctx: BuildContext,
    nowSelectedSpecs: List<SelectedSpec>,
    channelSpecsByApp: Map<String, List<SelectedSpec>>,
  ): Map<String, String?> = coroutineScope {
    val eagerChannelSpecs = channelSpecsByApp.values.flatMap { it.take(LiveDataRules.CHANNEL_EAGER_DETAIL_LIMIT) }
    val allSelectedSpecs = nowSelectedSpecs + eagerChannelSpecs
    val origLangByKey = allSelectedSpecs
      .mapNotNull { spec ->
        val k = spec.tmdbKey ?: return@mapNotNull null
        val ol = spec.originalLanguage?.trim()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        k to ol
      }
      .toMap()
    val allTmdbKeys = allSelectedSpecs
      .mapNotNull { it.tmdbKey }
      .distinct()

    val nowTmdbKeys = nowSelectedSpecs.mapNotNullTo(mutableSetOf()) { it.tmdbKey }
    if (ctx.tmdbEnabled && allTmdbKeys.isNotEmpty()) {
      allTmdbKeys.map { key ->
        async {
          val parts = key.split(':')
          val mt = parts[0]
          val id = parts[1].toIntOrNull() ?: return@async
          fetchOrGetDetail(
            mediaType = mt,
            tmdbId = id,
            language = ctx.summaryTmdbLanguage,
            logoLanguage = ctx.choices.logoLanguage,
            originalLanguage = origLangByKey[key],
            summaryLanguage = ctx.choices.summaryLanguage,
            titleTmdbLanguage = ctx.titleTmdbLanguage,
            region = ctx.region,
            needEnglishFallbackForNonLatinOrig = key in nowTmdbKeys || ctx.titleTmdbLanguage == null,
            detailCache = ctx.detailCache,
            newDetails = ctx.newDetails,
            semaphore = ctx.semaphore,
            tmdbEnabled = true,
            keptRegions = ctx.keptRegions,
            keptOverviewLangs = ctx.keptOverviewLangs,
          )
        }
      }.awaitAll()

      if (ctx.choices.logoLanguage.equals(LanguagePreferencesRules.LANG_ORIGINAL, ignoreCase = true)) {
        allTmdbKeys.map { key ->
          async {
            if (origLangByKey[key] != null) return@async
            val detail = synchronized(ctx.newDetails) { ctx.detailCache[key] } ?: return@async
            val origPrimary = detail.originalLanguage?.substringBefore('-')?.trim()?.lowercase(Locale.US)
              ?.takeIf { it.isNotBlank() && it != "en" && isLatinScriptLanguage(it) }
              ?: return@async
            val hasOrigLogo = detail.images?.logos.orEmpty().any {
              it.iso6391.equals(origPrimary, ignoreCase = true)
            }
            if (hasOrigLogo) return@async
            val parts = key.split(':')
            val mt = parts[0]
            val id = parts[1].toIntOrNull() ?: return@async
            val extraImages = ctx.semaphore.withPermit {
              tmdbClient.fetchImages(mt, id, tmdbClient.buildIncludeImageLanguage("original", origPrimary))
            } ?: return@async
            if (extraImages.logos.isEmpty()) return@async
            val existingBackdrops = detail.images?.backdrops.orEmpty()
            val mergedLogos = (detail.images?.logos.orEmpty() + extraImages.logos).distinctBy { it.filePath }
            val updated = TmdbClient.trimDetailAtParse(
              detail = detail.copy(
                images = TmdbImagesDto(
                  backdrops = existingBackdrops,
                  logos = mergedLogos,
                ),
              ),
              region = ctx.region,
              summaryLanguage = ctx.choices.summaryLanguage,
              logoLanguage = ctx.choices.logoLanguage,
              uiLanguage = ctx.summaryTmdbLanguage,
            )
            synchronized(ctx.newDetails) {
              ctx.detailCache[key] = updated
              ctx.newDetails[key] = updated
            }
          }
        }.awaitAll()
      }
    }

    val cleanLogosByKey = resolveCleanLogos(
      keys = allTmdbKeys,
      detailCache = ctx.detailCache,
      logoLanguage = ctx.choices.logoLanguage,
      uiLanguage = ctx.uiLanguage,
      semaphore = ctx.semaphore,
    )

    if (ctx.newDetails.isNotEmpty()) {
      historyStore.saveDetailCache(
        entries = ctx.newDetails,
        nowMs = ctx.nowMs,
        languageTag = ctx.detailLanguageSignature,
        keptRegions = ctx.keptRegions,
        keptOverviewLangs = ctx.keptOverviewLangs,
      )
    }
    historyStore.saveMatchCache(ctx.matchCache, ctx.nowMs)

    cleanLogosByKey
  }

  private suspend fun materializeBuildOutputStep(
    ctx: BuildContext,
    poolsResult: BuildPoolsResult,
    nowResult: BuildNowResult,
    channelsResult: BuildChannelsResult,
    cleanLogosByKey: Map<String, String?>,
  ): LiveBuildOutput {
    val itemsById = linkedMapOf<String, MediaItem>()
    val materializedNowItems = mutableListOf<MediaItem>()

    nowResult.nowSelectedSpecs.forEach { spec ->
      val item = materializeItem(
        spec = spec,
        detailCache = ctx.detailCache,
        cleanLogosByKey = cleanLogosByKey,
        region = ctx.region,
        language = ctx.summaryTmdbLanguage,
        choices = ctx.choices,
        installedPackages = ctx.installedPackages,
        dockOrder = ctx.dockAppOrder,
        regionPriorities = ctx.regionPriorities,
      )
      if (item != null) {
        val existing = itemsById.putIfAbsent(item.id, item)
        materializedNowItems += existing ?: item
      }
    }

    // Collect titles fetched in the set languages + matched TV Watch Next titles for dedupe (§11.9 & polish 32)
    val matchedTvTitlesByKey = mutableMapOf<String, MutableSet<String>>()
    (poolsResult.matchedWatchNext + channelsResult.matchedTvByApp.values.flatten()).forEach { rec ->
      if (rec.mediaType != null && rec.tmdbId != null) {
        val k = "${rec.mediaType}:${rec.tmdbId}"
        val set = matchedTvTitlesByKey.getOrPut(k) { mutableSetOf() }
        listOfNotNull(rec.record.title, rec.matchedTitle).forEach { t ->
          val n = normalizeTitle(t)
          if (n.isNotBlank()) set += n
        }
      }
    }
    val extraMatchedTitles = mutableSetOf<String>()
    val localizedTitlesByMatchedId = linkedMapOf<String, Set<String>>()
    materializedNowItems.forEach { item ->
      if (item.tmdbMatched && item.tmdbId != null) {
        val titlesForItem = mutableSetOf<String>()
        listOfNotNull(item.title, item.englishTitle, item.originalTitle).forEach { t ->
          val n = normalizeTitle(t)
          if (n.isNotBlank()) titlesForItem += n
        }
        val detailKey = "${item.mediaType ?: "movie"}:${item.tmdbId}"
        ctx.detailCache[detailKey]?.let { d ->
          listOfNotNull(
            d.title,
            d.name,
            d.originalTitle,
            d.originalName,
            d.resolvedEnglishTitle,
            d.resolvedTitle,
          ).forEach { t ->
            val n = normalizeTitle(t)
            if (n.isNotBlank()) titlesForItem += n
          }
          d.translations?.translations.orEmpty().forEach { tr ->
            listOfNotNull(tr.data.title, tr.data.name).forEach { t ->
              val n = normalizeTitle(t)
              if (n.isNotBlank()) titlesForItem += n
            }
          }
        }
        matchedTvTitlesByKey[detailKey]?.let { titlesForItem += it }
        extraMatchedTitles += titlesForItem
        localizedTitlesByMatchedId[item.id] = titlesForItem
      }
    }

    val nowRawItems = deduplicateNowItems(
      items = materializedNowItems,
      additionalMatchedTitles = extraMatchedTitles,
      localizedTitlesByMatchedId = localizedTitlesByMatchedId,
    )
    val nowIds = arrangeNowOrder(nowRawItems).map { it.id }

    val appsList = mutableListOf<AppEntry>()
    val stats = mutableListOf<PlatformPoolStats>()
    ctx.activeEntries.forEach { entry ->
      val channelSpecs = channelsResult.channelSpecsByApp[entry.id].orEmpty()
      val channelItemIds = mutableListOf<String>()
      val channelItemCategories = linkedMapOf<String, String>()
      channelSpecs.forEach { spec ->
        val item = materializeItem(
          spec = spec,
          detailCache = ctx.detailCache,
          cleanLogosByKey = cleanLogosByKey,
          region = ctx.region,
          language = ctx.summaryTmdbLanguage,
          choices = ctx.choices,
          installedPackages = ctx.installedPackages,
          dockOrder = ctx.dockAppOrder,
          regionPriorities = ctx.regionPriorities,
          channelOwnerAppId = entry.id,
        )
        if (item != null) {
          val existing = itemsById[item.id]
          if (existing == null) {
            itemsById[item.id] = item
          } else if (existing.primaryAppId != entry.id && entry.id !in existing.alsoAppIds) {
            itemsById[item.id] = existing.copy(alsoAppIds = (existing.alsoAppIds + entry.id).distinct())
          }
          if (item.id !in channelItemIds) {
            channelItemIds += item.id
          }
          val detail = spec.tmdbKey?.let { ctx.detailCache[it] }
          channelItemCategories[item.id] = resolveChannelItemCategory(
            specReason = spec.homeReason,
            detail = detail,
            region = ctx.region,
            entry = entry,
          )
        }
      }

      val pkg = entry.packageNameForRegion(ctx.region)
      val installed = pkg in ctx.installedPackages
      val prio = entry.listingPriority(ctx.regionPriorities) ?: Int.MAX_VALUE
      val pools = poolsResult.platformPools[entry.id]
      appsList += AppEntry(
        id = entry.id,
        name = entry.name,
        role = if (entry.aggregator) LiveDataRules.ROLE_AGGREGATOR else LiveDataRules.ROLE_CHANNEL,
        packageName = pkg,
        logoPath = entry.logoPath,
        aggregator = entry.aggregator,
        itemIds = channelItemIds,
        installed = installed,
        displayPriority = prio,
        itemCategories = channelItemCategories,
      )
      stats += PlatformPoolStats(
        appId = entry.id,
        appName = entry.name,
        installed = installed,
        newCount = pools?.newItems?.size ?: 0,
        popularCount = pools?.popularItems?.size ?: 0,
        tvFreshCount = ctx.tvData.freshChannelProgramsByAppId[entry.id]?.size ?: 0,
        channelCount = channelItemIds.size,
      )
    }

    // Record TMDB items shown in Now today into seen_history
    val seenTodayKeys = nowIds.mapNotNull { id ->
      val item = itemsById[id] ?: return@mapNotNull null
      if (item.mediaType != null && item.tmdbId != null) "${item.mediaType}:${item.tmdbId}" else null
    }
    if (seenTodayKeys.isNotEmpty()) {
      historyStore.recordNowSeen(seenTodayKeys, ctx.todayEpochDay)
    }

    val catalog = LiveCatalog(
      generatedAtEpochMs = ctx.nowMs,
      region = ctx.region,
      languageTag = ctx.language,
      languageSignature = ctx.catalogSignature,
      apps = appsList,
      items = itemsById.values.toList(),
      homeItemIds = nowIds,
      regionProviderPriorities = ctx.regionPriorities,
      tmdbEnabled = ctx.tmdbEnabled,
      lastError = null,
    )

    val suggestedCount = nowIds.count { id ->
      LiveDataRules.normalizeReason(itemsById[id]?.homeReason) == LiveDataRules.REASON_SUGGESTED
    }

    return LiveBuildOutput(
      catalog = catalog,
      stats = stats,
      staleTvPackages = ctx.tvData.stalePackages,
      watchNextCount = ctx.tvData.watchNext.size,
      traktPlaybackCount = if (ctx.traktData.connected) ctx.traktData.playback.size else 0,
      traktWatchedCount = if (ctx.traktData.connected) {
        ctx.traktData.watchedMovies.size + ctx.traktData.watchedShows.size
      } else {
        0
      },
      traktRecsCount = if (ctx.traktData.connected) ctx.traktData.recommendations.size else 0,
      suggestedCount = suggestedCount,
    )
  }

  /**
   * §8.14 Fast progressive person filmography search:
   * 1. Films in one `discover/movie` request (`with_people`, `with_watch_providers`, `watch_region`,
   *    `with_watch_monetization_types=flatrate|free|ads`, `sort_by=popularity.desc`), plus any dock
   *    platform `fallbackRegion` in parallel; emits immediately on response, then resolves
   *    per-film platform providers via light `GET /3/movie/{id}/watch/providers` (concurrency 6).
   * 2. Series from `person/{id}/combined_credits` (self/guest/talk/news/reality dropped, sorted by
   *    popularity, cap 20), checked with lightweight `GET /3/tv/{id}/watch/providers` at concurrency 6.
   * 3. Emits items progressively with title + backdrop as soon as discover/credits respond — BEFORE
   *    any `detail_cache.json` disk load, full detail fetch, or logo analysis.
   * 4. Per-day memory + disk cache in [CatalogHistoryStore] makes reopening instant.
   */
  fun streamPersonDockTitles(
    personId: Int,
    installedPackages: Set<String>,
    dockAppOrder: List<String>,
    choices: SetupLanguageChoices,
    regionPriorities: Map<Int, Int>,
    preferDirectorFirst: Boolean = false,
    nowMs: Long = System.currentTimeMillis(),
    searchLogger: (String) -> Unit = { msg -> runCatching { Log.i(LiveDataRules.LOG_TAG_SEARCH, msg) } },
  ): Flow<PersonSearchProgress> = streamPersonDockTitlesImpl(
    personId = personId,
    installedPackages = installedPackages,
    dockAppOrder = dockAppOrder,
    choices = choices,
    regionPriorities = regionPriorities,
    preferDirectorFirst = preferDirectorFirst,
    nowMs = nowMs,
    searchLogger = searchLogger,
  )

  /**
   * §8.14 Loads additional `discover/movie` pages on demand for a person search.
   */
  suspend fun loadMorePersonMovies(
    personId: Int,
    page: Int,
    installedPackages: Set<String>,
    dockAppOrder: List<String>,
    choices: SetupLanguageChoices,
    regionPriorities: Map<Int, Int>,
    nowMs: Long = System.currentTimeMillis(),
  ): Triple<List<MediaItem>, Set<String>, Int> = loadMorePersonMoviesImpl(
    personId = personId,
    page = page,
    installedPackages = installedPackages,
    dockAppOrder = dockAppOrder,
    choices = choices,
    regionPriorities = regionPriorities,
    nowMs = nowMs,
  )

  /**
   * §8.14 / Brief item 3: Fetches full TMDB detail (logo, overview, trailer) and runs logo plate
   * analysis ONLY for the focused result and the next 2 items, using the existing detail cache.
   */
  suspend fun enrichPersonResultItems(
    items: List<MediaItem>,
    installedPackages: Set<String>,
    dockAppOrder: List<String>,
    choices: SetupLanguageChoices,
    regionPriorities: Map<Int, Int>,
    markEmptyProvidersAsNotInApps: Boolean = false,
    nowMs: Long = System.currentTimeMillis(),
    searchLogger: (String) -> Unit = { msg -> runCatching { Log.i(LiveDataRules.LOG_TAG_SEARCH, msg) } },
  ): Pair<List<MediaItem>, Set<String>> = enrichPersonResultItemsImpl(
    items = items,
    installedPackages = installedPackages,
    dockAppOrder = dockAppOrder,
    choices = choices,
    regionPriorities = regionPriorities,
    markEmptyProvidersAsNotInApps = markEmptyProvidersAsNotInApps,
    nowMs = nowMs,
    searchLogger = searchLogger,
  )

  internal suspend fun searchTmdbMulti(
    query: String,
    choices: SetupLanguageChoices,
  ): TextSearchQueryResult = searchTmdbMultiImpl(query = query, choices = choices)

  suspend fun buildPersonDockTitles(
    personId: Int,
    installedPackages: Set<String>,
    dockAppOrder: List<String>,
    choices: SetupLanguageChoices,
    regionPriorities: Map<Int, Int>,
    preferDirectorFirst: Boolean = false,
    nowMs: Long = System.currentTimeMillis(),
  ): Pair<List<MediaItem>, Set<String>> = buildPersonDockTitlesImpl(
    personId = personId,
    installedPackages = installedPackages,
    dockAppOrder = dockAppOrder,
    choices = choices,
    regionPriorities = regionPriorities,
    preferDirectorFirst = preferDirectorFirst,
    nowMs = nowMs,
  )

  internal data class StagedCatalogSession(
    val region: String,
    val locale: Locale,
    var choices: SetupLanguageChoices,
    var language: String,
    var summaryTmdbLanguage: String,
    var titleTmdbLanguage: String?,
    var detailLanguageSignature: String,
    var catalogSignature: String,
    val nowMs: Long,
    val todayEpochDay: Long,
    val todayStr: String,
    val todayDate: LocalDate,
    val recentSinceStr: String,
    val movieDigitalSinceStr: String,
    val moviePrimarySinceStr: String,
    val seriesSinceStr: String,
    val tmdbEnabled: Boolean,
    var hasTvListingsPermission: Boolean,
    val regionPriorities: Map<Int, Int>,
    val activeEntries: List<ProviderMapEntry>,
    val dockAppOrder: List<String>,
    val selectedPlatformIds: List<String>?,
    val installedPackages: Set<String>,
    val installedIds: Set<String>,
    var tvData: TvReadResult,
    var traktData: TraktUserData,
    var tvSearchLanguages: List<String>,
    var alreadyWatchedKeys: Set<String>,
    var fullyWatchedKeys: Set<String>,
    var userWatchedSeriesKeys: Set<String>,
    val rawPools: MutableMap<String, RawPlatformPool>,
    var rawTrending: List<TmdbDiscoverItem>,
    var popularPoolsFetched: Boolean,
    var backgroundPlanCompleted: Boolean,
    val seasonConfirmDetails: MutableMap<String, TmdbDetailResponse>,
    val platformPools: MutableMap<String, PlatformCandidatePools>,
    var trendingCandidates: List<PoolCandidate>,
    var localBoostCandidates: List<PoolCandidate>,
    var resolvedContinue: List<ContinueWatchCandidate>,
    var watchlistCandidates: List<PoolCandidate>,
    var tasteAffinities: Map<TasteFeatureType, Map<String, Double>>,
    var verifiedSuggested: List<PoolCandidate>,
    var nowSelectedSpecs: List<SelectedSpec>,
    var channelSpecsByApp: Map<String, List<SelectedSpec>>,
    var matchedWatchNext: List<MatchedTvRecord>,
    var matchedTvByApp: Map<String, List<MatchedTvRecord>>,
    val detailCache: MutableMap<String, TmdbDetailResponse>,
    val newDetails: MutableMap<String, TmdbDetailResponse>,
    val matchCache: MutableMap<String, CachedTmdbMatch>,
    val cleanLogosByKey: MutableMap<String, String?>,
    val reelBackdropsByKey: MutableMap<String, String> = linkedMapOf(),
    val keptRegions: Set<String>,
    val keptOverviewLangs: Set<String>,
    val semaphore: Semaphore,
  ) {
    val nowHeadSpecs: List<SelectedSpec> get() = nowSelectedSpecs.take(3)
    val nowIntroTailSpecs: List<SelectedSpec> get() = nowSelectedSpecs.drop(3).take(9)
    val nowRestSpecs: List<SelectedSpec> get() = nowSelectedSpecs.drop(12)
    val channelHeadSpecs: List<SelectedSpec> get() = channelSpecsByApp.values.mapNotNull { it.firstOrNull() }
    val channelTailSpecs: List<SelectedSpec>
      get() = channelSpecsByApp.values.flatMap {
        it.drop(1).take(LiveDataRules.CHANNEL_EAGER_DETAIL_LIMIT - 1)
      }
  }

  internal data class MatchedTvRecord(
    val record: TvProgramRecord,
    val mediaType: String?,
    val tmdbId: Int?,
    val matchedTitle: String? = null,
  )

  companion object {
    internal fun deduplicateSearchLanguages(languages: List<String>): List<String> =
      deduplicateSearchLanguagesImpl(languages)

    internal fun normalizeTitle(raw: String): String =
      normalizeTitleImpl(raw)

    internal fun cleanTvTitleForSearch(raw: String): String =
      cleanTvTitleForSearchImpl(raw)

    internal fun scoreTitleMatch(query: String, targetYear: Int?, candidate: TmdbDiscoverItem): Double =
      scoreTitleMatchImpl(query, targetYear, candidate)

    internal fun tokenJaccard(a: String, b: String): Double =
      tokenJaccardImpl(a, b)

    internal fun resolveNewReasonFromDiscover(
      item: TmdbDiscoverItem,
      mediaType: String,
      todayDate: LocalDate,
      fromDigitalDiscover: Boolean = false,
    ): String? = resolveNewReasonFromDiscoverImpl(item, mediaType, todayDate, fromDigitalDiscover)

    internal fun resolveNewReasonForDetail(
      detail: TmdbDetailResponse,
      mediaType: String,
      region: String,
      todayDate: LocalDate,
      fallbackRegion: String? = null,
      fromDigitalDiscover: Boolean = false,
      userWatchesSeries: Boolean = false,
    ): String? = resolveNewReasonForDetailImpl(
      detail = detail,
      mediaType = mediaType,
      region = region,
      todayDate = todayDate,
      fallbackRegion = fallbackRegion,
      fromDigitalDiscover = fromDigitalDiscover,
      userWatchesSeries = userWatchesSeries,
    )

    internal fun hasDetailCredits(detail: TmdbDetailResponse, mediaType: String): Boolean =
      hasDetailCreditsImpl(detail, mediaType)

    internal fun extractDirectorsOrCreators(
      detail: TmdbDetailResponse,
      mediaType: String,
    ): List<MediaCreditPerson> = extractDirectorsOrCreatorsImpl(detail, mediaType)

    internal fun extractTopCast(
      detail: TmdbDetailResponse,
      limit: Int = TmdbClient.TRIM_CAST_LIMIT,
    ): List<MediaCreditPerson> = extractTopCastImpl(detail, limit)

    internal fun buildAlreadyWatchedKeys(traktData: TraktUserData): Set<String> =
      buildAlreadyWatchedKeysImpl(traktData)

    internal fun buildUserWatchedSeriesKeys(
      traktData: TraktUserData,
      matchedWatchNext: List<MatchedTvRecord>,
    ): Set<String> = buildUserWatchedSeriesKeysImpl(traktData, matchedWatchNext)

    internal fun isRecentReleaseStr(
      dateStr: String?,
      todayDate: LocalDate,
      cutoffDate: LocalDate = todayDate.minusYears(LiveDataRules.POPULAR_RECENT_YEARS),
    ): Boolean = isRecentReleaseStrImpl(dateStr, todayDate, cutoffDate)

    internal fun isRecentReleaseItem(
      item: TmdbDiscoverItem,
      todayDate: LocalDate,
      cutoffDate: LocalDate = todayDate.minusYears(LiveDataRules.POPULAR_RECENT_YEARS),
    ): Boolean = isRecentReleaseItemImpl(item, todayDate, cutoffDate)

    internal fun isOwnProductionDetail(
      detail: TmdbDetailResponse,
      entry: ProviderMapEntry,
    ): Boolean = isOwnProductionDetailImpl(detail, entry)

    internal fun buildFullyWatchedKeys(traktData: TraktUserData): Set<String> =
      buildFullyWatchedKeysImpl(traktData)

    internal fun mergeContinueCandidates(
      watchNext: List<MatchedTvRecord>,
      traktPlayback: List<TraktPlaybackEntry>,
      traktShowProgress: Map<Int, TraktShowProgressEntry>,
      nowMs: Long,
      windowMs: Long = LiveDataRules.TRAKT_SHOW_PROGRESS_WINDOW_MS,
      allowedWatchNextAppIds: Set<String>? = null,
    ): List<ContinueWatchCandidate> =
      mergeContinueCandidatesImpl(
        watchNext = watchNext,
        traktPlayback = traktPlayback,
        traktShowProgress = traktShowProgress,
        nowMs = nowMs,
        windowMs = windowMs,
        allowedWatchNextAppIds = allowedWatchNextAppIds,
      )

    internal fun extractFeaturesFromDetail(detail: TmdbDetailResponse): List<TasteFeature> =
      extractFeaturesFromDetailImpl(detail)

    internal fun detailLanguageSignature(choices: SetupLanguageChoices): String =
      detailLanguageSignatureImpl(choices)

    internal fun normalizeTrailerLanguageCode(language: String?): String? =
      normalizeTrailerLanguageCodeImpl(language)

    /**
     * §11.1 Picks a YouTube trailer key strictly by language order
     * `summary → original → en → any`, then `official Trailer → Trailer → Teaser`.
     */
    internal fun pickTrailerKey(
      videos: List<TmdbVideoDto>,
      summaryLanguage: String,
      originalLanguage: String?,
    ): String? = pickTrailerKeyImpl(videos, summaryLanguage, originalLanguage)

    internal fun catalogSignature(
      choices: SetupLanguageChoices,
      hasTvListingsPermission: Boolean,
    ): String = catalogSignatureImpl(choices, hasTvListingsPermission)

    internal fun resolveEnglishTitleFromDetail(detail: TmdbDetailResponse): String? =
      resolveEnglishTitleFromDetailImpl(detail)

    internal fun resolveEnglishTitle(
      detail: TmdbDetailResponse,
      originalTitle: String?,
      language: String = "tr-TR",
    ): String? = resolveEnglishTitleImpl(detail, originalTitle, language)

    internal fun findTranslationTitle(detail: TmdbDetailResponse, langPrimary: String): String? =
      findTranslationTitleImpl(detail, langPrimary)

    internal fun findTranslationOverview(detail: TmdbDetailResponse, langPrimary: String): String? =
      findTranslationOverviewImpl(detail, langPrimary)

    /**
     * §9.6 & §11.1 Resolves the displayed title and the exact BCP-47 language tag it is written in.
     * Tags a title with language X only if `translations` has a non-empty title for X (or
     * `original_language` == X); otherwise tags it with the language it really is (original →
     * `original_language`, English fallback → `en`).
     */
    internal fun resolveLocalizedTitle(
      detail: TmdbDetailResponse,
      titleLanguage: String,
      uiLanguage: String,
      fallbackTitle: String = "",
      tvTitle: String? = null,
      specFallbackTitle: String = "",
    ): LocalizedText = resolveLocalizedTitleImpl(
      detail = detail,
      titleLanguage = titleLanguage,
      uiLanguage = uiLanguage,
      fallbackTitle = fallbackTitle,
      tvTitle = tvTitle,
      specFallbackTitle = specFallbackTitle,
    )

    /**
     * §9.6 & §11.1 Resolves the summary (overview) and the exact language tag it is written in.
     */
    internal fun resolveLocalizedSummary(
      detail: TmdbDetailResponse,
      summaryLanguage: String,
      uiLanguage: String,
      fallbackSummary: String = "",
    ): LocalizedText = resolveLocalizedSummaryImpl(
      detail = detail,
      summaryLanguage = summaryLanguage,
      uiLanguage = uiLanguage,
      fallbackSummary = fallbackSummary,
    )

    internal fun pickLogoCandidates(
      detail: TmdbDetailResponse,
      language: String,
    ): List<String> = pickLogoCandidatesImpl(
      detail = detail,
      logoLanguage = language.substringBefore('-').lowercase(Locale.US),
      uiLanguage = language,
    )

    internal fun pickLogoCandidates(
      detail: TmdbDetailResponse,
      logoLanguage: String,
      uiLanguage: String,
    ): List<String> = pickLogoCandidatesImpl(detail, logoLanguage, uiLanguage)

    /**
     * Turkish episode markers stripped when matching provider TV channel titles to TMDB.
     */
    private val TURKISH_EPISODE_TITLE_TOKENS = listOf("Sezon", "B\u00f6l\u00fcm", "K\u0131s\u0131m")

    internal val EPISODE_SUFFIX_REGEX = Regex(
      "(?:\\s*[:\\-|\\u00B7·]\\s*|\\s+)(?:\\d+\\.?\\s*(?:Season|Episode|${TURKISH_EPISODE_TITLE_TOKENS.joinToString("|") { Regex.escape(it) }})|(?:Season|Episode|${TURKISH_EPISODE_TITLE_TOKENS.joinToString("|") { Regex.escape(it) }})\\s*\\d*|S\\d+.*|E\\d+.*).*$",
      RegexOption.IGNORE_CASE,
    )

    /**
     * Deduplicates items selected for Now (§8.12, §11.3 & Polish Item 32):
     * - Never contains the same TMDB ID twice (deduped by mediaType + tmdbId).
     * - Drops any unmatched non-TMDB item whose normalized title matches any TMDB-matched item's
     *   title, englishTitle, originalTitle, or localized detail titles (including same-package
     *   continue items where one matched TMDB and the other did not).
     */
    internal fun deduplicateNowItems(
      items: List<MediaItem>,
      additionalMatchedTitles: Set<String> = emptySet(),
      localizedTitlesByMatchedId: Map<String, Set<String>> = emptyMap(),
    ): List<MediaItem> = deduplicateNowItemsImpl(items, additionalMatchedTitles, localizedTitlesByMatchedId)

    /**
     * Final pass for the Now list (§11.3 item 2 & item 4):
     * - Leaving the "continue" block (first <=3) untouched, distributes local-origin titles
     *   approximately evenly across the rest of the list (preserving share).
     * - If two consecutive frames share the same primary platform in the final order, swaps
     *   the second frame with a subsequent eligible frame.
     */
    internal fun arrangeNowOrder(items: List<MediaItem>): List<MediaItem> =
      arrangeNowOrderImpl(items)

    internal fun <T> arrangeOrderByPlatformAndLocal(
      items: List<T>,
      appIdOf: (T) -> String?,
      reasonOf: (T) -> String?,
      isLocalOf: (T) -> Boolean,
    ): List<T> = arrangeOrderByPlatformAndLocalImpl(items, appIdOf, reasonOf, isLocalOf)

    internal fun isSelfOrGuestCharacter(character: String?): Boolean =
      isSelfOrGuestCharacterImpl(character)

    internal fun extractDirectorOrCreatorKeys(
      credits: TmdbPersonCombinedCreditsResponse,
    ): Set<String> = extractDirectorOrCreatorKeysImpl(credits)

    internal fun filterPersonTvCredits(
      credits: TmdbPersonCombinedCreditsResponse,
      cap: Int = LiveDataRules.PERSON_TV_CANDIDATE_CAP,
    ): List<PersonTvCandidate> = filterPersonTvCreditsImpl(credits, cap)

    internal fun sortPersonEntries(
      entries: List<PersonSortableEntry>,
      preferDirectorFirst: Boolean,
    ): List<PersonSortableEntry> = sortPersonEntriesImpl(entries, preferDirectorFirst)
  }
}
