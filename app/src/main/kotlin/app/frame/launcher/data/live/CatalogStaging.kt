package app.frame.launcher.data.live

import app.frame.launcher.data.LanguagePreferencesRules
import app.frame.launcher.data.SetupLanguageChoices
import app.frame.launcher.data.model.AppEntry
import app.frame.launcher.data.model.LiveCatalog
import app.frame.launcher.data.model.ProviderMapEntry
import app.frame.launcher.data.tmdb.TmdbClient
import app.frame.launcher.data.tmdb.TmdbDetailResponse
import app.frame.launcher.data.tmdb.TmdbDiscoverItem
import app.frame.launcher.data.tmdb.TmdbImagesDto
import app.frame.launcher.data.trakt.TraktUserData
import app.frame.launcher.data.tv.TvReadResult
import app.frame.launcher.domain.rules.LiveDataRules
import app.frame.launcher.domain.rules.SetupReadinessRules
import app.frame.launcher.domain.rules.TasteFeatureType
import app.frame.launcher.domain.rules.isLatinScriptTitle
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.ceil

private data class StagedInitState(
  val region: String,
  val locale: Locale,
  val choices: SetupLanguageChoices,
  val language: String,
  val summaryTmdbLanguage: String,
  val titleTmdbLanguage: String?,
  val detailLanguageSignature: String,
  val catalogSignature: String,
  val nowMs: Long,
  val todayEpochDay: Long,
  val todayStr: String,
  val todayDate: LocalDate,
  val recentSinceStr: String,
  val movieDigitalSinceStr: String,
  val moviePrimarySinceStr: String,
  val seriesSinceStr: String,
  val tmdbEnabled: Boolean,
  val hasTvListingsPermission: Boolean,
  val regionPriorities: Map<Int, Int>,
  val activeEntries: List<ProviderMapEntry>,
  val activeEntriesById: Map<String, ProviderMapEntry>,
  val dockAppOrder: List<String>,
  val selectedPlatformIds: List<String>?,
  val installedPackages: Set<String>,
  val installedIds: Set<String>,
  val tvData: TvReadResult,
  val traktData: TraktUserData,
  val tvSearchLanguages: List<String>,
  val alreadyWatchedKeys: Set<String>,
  val fullyWatchedKeys: Set<String>,
  val userWatchedSeriesKeys: Set<String>,
  val rawPools: MutableMap<String, RawPlatformPool>,
  val matchedWatchNext: List<LiveCatalogBuilder.MatchedTvRecord>,
  val detailCache: MutableMap<String, TmdbDetailResponse>,
  val newDetails: MutableMap<String, TmdbDetailResponse>,
  val matchCache: MutableMap<String, CachedTmdbMatch>,
  val seasonConfirmDetails: MutableMap<String, TmdbDetailResponse>,
  val keptRegions: Set<String>,
  val keptOverviewLangs: Set<String>,
  val semaphore: Semaphore,
)

private data class StagedPoolsState(
  val popularPoolsFetched: Boolean,
  val platformPools: MutableMap<String, PlatformCandidatePools>,
  val rawTrending: List<TmdbDiscoverItem>,
  val seenHistory: SeenHistoryStore,
  val resolvedContinue: List<ContinueWatchCandidate>,
  val watchlistCandidates: List<PoolCandidate>,
  val trendingCandidates: List<PoolCandidate>,
  val localBoostCandidates: List<PoolCandidate>,
)

/**
 * §11.9 Stage 1 (Scenarios A & C): fetches cheap list endpoints (`watch/providers`, `discover`,
 * `trending/all/day`, Watch Next search) and plans Now 1–20 + channels in screen order without
 * blocking on bulk detail fetches for unshown candidates.
 *
 * When [forSetupReady] is true (Scenario A Step 2), stays strictly on the ready path (< 20 requests):
 * page-1 New pools + trending list + Now 1–3 continue/watchlist only; Popular/fallback/page-2,
 * new-season confirmation, local boost, trending/suggested details, and channel TV matching run in
 * [completeBackgroundPlan] after Ready.
 */
internal suspend fun LiveCatalogBuilder.prepareListsAndPlan(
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
  regionPrioritiesOverride: Map<Int, Int>? = null,
  forSetupReady: Boolean = false,
  onProgress: ((completed: Int, total: Int) -> Unit)? = null,
): LiveCatalogBuilder.StagedCatalogSession = coroutineScope {
  val init = initStagedContext(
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
    regionPrioritiesOverride = regionPrioritiesOverride,
    forSetupReady = forSetupReady,
    onProgress = onProgress,
  )
  val pools = prepareStagedPoolsStep(init, forSetupReady = forSetupReady)
  prepareStagedTasteAndPlansStep(init, pools, forSetupReady = forSetupReady)
}

private suspend fun LiveCatalogBuilder.initStagedContext(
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
  regionPrioritiesOverride: Map<Int, Int>?,
  forSetupReady: Boolean,
  onProgress: ((completed: Int, total: Int) -> Unit)?,
): StagedInitState = coroutineScope {
  val locale = tmdbClient.systemLocale()
  val region = tmdbClient.systemRegion(locale)
  val choices = languageChoices ?: LanguagePreferencesRules.defaultPreferences(locale.toLanguageTag())
  val uiLanguage = choices.uiLanguage
  val language = tmdbClient.bcp47ForTmdb(uiLanguage)
  val summaryTmdbLanguage = resolveSummaryTmdbLanguage(choices)
  val systemLanguageTag = tmdbClient.bcp47ForTmdb(locale.toLanguageTag())
  val titleTmdbLanguage = resolveTitleTmdbLanguage(choices)
  val tvSearchLanguages = deduplicateSearchLanguagesImpl(
    listOfNotNull(systemLanguageTag, language, titleTmdbLanguage, summaryTmdbLanguage, "en-US"),
  )
  val detailLanguageSignature = detailLanguageSignatureImpl(choices)
  val catalogSignature = catalogSignatureImpl(choices, hasTvListingsPermission)
  val todayDate = Instant.ofEpochMilli(nowMs).atZone(ZoneId.systemDefault()).toLocalDate()
  val todayStr = todayDate.format(isoDateFormatter)
  val recentSinceStr = todayDate.minusYears(LiveDataRules.POPULAR_RECENT_YEARS).format(isoDateFormatter)
  val movieDigitalSinceStr = todayDate.minusDays(LiveDataRules.NEW_MOVIE_DIGITAL_WINDOW_DAYS).format(isoDateFormatter)
  val moviePrimarySinceStr = todayDate.minusDays(LiveDataRules.NEW_MOVIE_PRIMARY_WINDOW_DAYS).format(isoDateFormatter)
  val seriesSinceStr = todayDate.minusDays(LiveDataRules.NEW_SERIES_WINDOW_DAYS).format(isoDateFormatter)
  val todayEpochDay = historyStore.epochDayFor(nowMs)

  val tmdbEnabled = tmdbClient.isConfigured
  val regionPriorities = when {
    !regionPrioritiesOverride.isNullOrEmpty() -> regionPrioritiesOverride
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

  val alreadyWatchedKeys = buildAlreadyWatchedKeysImpl(traktData)
  val fullyWatchedKeys = buildFullyWatchedKeysImpl(traktData)

  val rawPools = fetchAllPlatformPools(
    entries = activeEntries,
    region = region,
    language = summaryTmdbLanguage,
    movieDigitalSinceStr = movieDigitalSinceStr,
    moviePrimarySinceStr = moviePrimarySinceStr,
    seriesSinceStr = seriesSinceStr,
    recentSinceStr = recentSinceStr,
    todayStr = todayStr,
    tmdbEnabled = tmdbEnabled,
    alreadyWatchedKeys = alreadyWatchedKeys,
    includePopular = !forSetupReady,
    allowPage2AndFallback = !forSetupReady,
    onProgress = onProgress,
  ).toMutableMap()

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
  val seasonConfirmDetails = ConcurrentHashMap<String, TmdbDetailResponse>()

  val matchedWatchNext = matchTvRecords(
    records = tvData.watchNext,
    searchLanguages = tvSearchLanguages,
    matchCache = matchCache,
    semaphore = semaphore,
    nowMs = nowMs,
    tmdbEnabled = tmdbEnabled,
  )
  val userWatchedSeriesKeys = buildUserWatchedSeriesKeysImpl(traktData, matchedWatchNext)

  StagedInitState(
    region = region,
    locale = locale,
    choices = choices,
    language = language,
    summaryTmdbLanguage = summaryTmdbLanguage,
    titleTmdbLanguage = titleTmdbLanguage,
    detailLanguageSignature = detailLanguageSignature,
    catalogSignature = catalogSignature,
    nowMs = nowMs,
    todayEpochDay = todayEpochDay,
    todayStr = todayStr,
    todayDate = todayDate,
    recentSinceStr = recentSinceStr,
    movieDigitalSinceStr = movieDigitalSinceStr,
    moviePrimarySinceStr = moviePrimarySinceStr,
    seriesSinceStr = seriesSinceStr,
    tmdbEnabled = tmdbEnabled,
    hasTvListingsPermission = hasTvListingsPermission,
    regionPriorities = regionPriorities,
    activeEntries = activeEntries,
    activeEntriesById = activeEntriesById,
    dockAppOrder = dockAppOrder,
    selectedPlatformIds = selectedPlatformIds,
    installedPackages = installedPackages,
    installedIds = installedIds,
    tvData = tvData,
    traktData = traktData,
    tvSearchLanguages = tvSearchLanguages,
    alreadyWatchedKeys = alreadyWatchedKeys,
    fullyWatchedKeys = fullyWatchedKeys,
    userWatchedSeriesKeys = userWatchedSeriesKeys,
    rawPools = rawPools,
    matchedWatchNext = matchedWatchNext,
    detailCache = detailCache,
    newDetails = newDetails,
    matchCache = matchCache,
    seasonConfirmDetails = seasonConfirmDetails,
    keptRegions = keptRegions,
    keptOverviewLangs = keptOverviewLangs,
    semaphore = semaphore,
  )
}

private suspend fun LiveCatalogBuilder.prepareStagedPoolsStep(
  init: StagedInitState,
  forSetupReady: Boolean,
): StagedPoolsState {
  if (init.tmdbEnabled && !forSetupReady) {
    confirmReturningTvSeasonsBase(
      rawPools = init.rawPools,
      alreadyWatchedKeys = init.alreadyWatchedKeys,
      todayDate = init.todayDate,
      summaryTmdbLanguage = init.summaryTmdbLanguage,
      detailCache = init.detailCache,
      seasonConfirmDetails = init.seasonConfirmDetails,
      semaphore = init.semaphore,
      tmdbEnabled = true,
    )
  }

  var popularPoolsFetched = !forSetupReady
  var platformPools = buildPlatformCandidatePools(
    activeEntriesById = init.activeEntriesById,
    rawPools = init.rawPools,
    alreadyWatchedKeys = init.alreadyWatchedKeys,
    userWatchedSeriesKeys = init.userWatchedSeriesKeys,
    region = init.region,
    todayDate = init.todayDate,
    detailCache = init.detailCache,
    seasonConfirmDetails = init.seasonConfirmDetails,
  )

  val rawTrending = if (init.tmdbEnabled) {
    tmdbClient.fetchTrendingDay(init.summaryTmdbLanguage, page = 1)
      .filter { !it.adult && (it.mediaType == "movie" || it.mediaType == "tv") }
      .filter { LiveDataRules.EXCLUDED_GENRES_NOW.none { g -> g in it.genreIds } }
      .filter { "${it.mediaType}:${it.id}" !in init.alreadyWatchedKeys }
  } else {
    emptyList()
  }
  val voteFilteredTrending = filterByMedianVote(rawTrending).filter { it.voteCount > 0 }
  val seenHistory = historyStore.readSeenHistory()

  val continueAllowedIds = resolveContinueWatchNextAllowedIds(init.selectedPlatformIds, init.dockAppOrder)
  val mergedContinue = mergeContinueCandidatesImpl(
    watchNext = init.matchedWatchNext.filter { rec ->
      val recKey = if (rec.mediaType != null && rec.tmdbId != null) "${rec.mediaType}:${rec.tmdbId}" else null
      rec.record.appId != null &&
        rec.record.appId in continueAllowedIds &&
        (recKey == null || recKey !in init.fullyWatchedKeys)
    },
    traktPlayback = if (init.traktData.connected) init.traktData.playback else emptyList(),
    traktShowProgress = if (init.traktData.connected) init.traktData.showProgress else emptyMap(),
    nowMs = init.nowMs,
    allowedWatchNextAppIds = continueAllowedIds,
  )
  val continueLimit = if (forSetupReady) {
    LiveDataRules.WATCH_NEXT_MAX_IN_NOW
  } else {
    LiveDataRules.WATCH_NEXT_MAX_IN_NOW + 3
  }
  val resolvedContinue = resolveContinueCandidates(
    candidates = selectContinueCandidatesForStaging(mergedContinue, continueLimit),
    region = init.region,
    language = init.summaryTmdbLanguage,
    logoLanguage = init.choices.logoLanguage,
    summaryLanguage = init.choices.summaryLanguage,
    titleTmdbLanguage = init.titleTmdbLanguage,
    todayStr = init.todayStr,
    dockOrder = init.dockAppOrder,
    installedIds = init.installedIds,
    regionPriorities = init.regionPriorities,
    detailCache = init.detailCache,
    newDetails = init.newDetails,
    semaphore = init.semaphore,
    tmdbEnabled = init.tmdbEnabled,
    selectedPlatformIds = init.selectedPlatformIds,
  )

  val watchlistCandidates = if (init.traktData.connected && init.traktData.watchlist.isNotEmpty() &&
    (!forSetupReady || resolvedContinue.size < 3)
  ) {
    val wlTake = if (forSetupReady) (3 - resolvedContinue.size).coerceAtLeast(1) else LiveDataRules.WATCHLIST_MAX_IN_NOW + 2
    resolveWatchlistCandidates(
      watchlist = init.traktData.watchlist.take(wlTake),
      region = init.region,
      language = init.summaryTmdbLanguage,
      logoLanguage = init.choices.logoLanguage,
      summaryLanguage = init.choices.summaryLanguage,
      titleTmdbLanguage = init.titleTmdbLanguage,
      todayStr = init.todayStr,
      dockOrder = init.dockAppOrder,
      installedIds = init.installedIds,
      regionPriorities = init.regionPriorities,
      detailCache = init.detailCache,
      newDetails = init.newDetails,
      seenHistory = seenHistory,
      todayEpochDay = init.todayEpochDay,
      semaphore = init.semaphore,
      tmdbEnabled = init.tmdbEnabled,
    )
  } else {
    emptyList()
  }

  // In ready path, fetch Popular page 1 ONLY if New + Continue + Watchlist has < 3 items for Now 1–3.
  if (forSetupReady && init.tmdbEnabled) {
    val readyCandidatesCount = resolvedContinue.size + watchlistCandidates.size +
      platformPools.values.sumOf { it.newItems.size }
    if (readyCandidatesCount < SetupReadinessRules.FIRST_FRAME_COUNT) {
      val popPools = fetchAllPlatformPools(
        entries = init.activeEntries,
        region = init.region,
        language = init.summaryTmdbLanguage,
        movieDigitalSinceStr = init.movieDigitalSinceStr,
        moviePrimarySinceStr = init.moviePrimarySinceStr,
        seriesSinceStr = init.seriesSinceStr,
        recentSinceStr = init.recentSinceStr,
        todayStr = init.todayStr,
        tmdbEnabled = true,
        alreadyWatchedKeys = init.alreadyWatchedKeys,
        includeNew = false,
        includePopular = true,
        allowPage2AndFallback = false,
      )
      popPools.forEach { (appId, popPool) ->
        val cur = init.rawPools[appId] ?: RawPlatformPool(emptyList(), emptyList())
        init.rawPools[appId] = cur.copy(
          popularItems = popPool.popularItems,
          ownProductionKeys = cur.ownProductionKeys + popPool.ownProductionKeys,
        )
      }
      popularPoolsFetched = true
      platformPools = buildPlatformCandidatePools(
        activeEntriesById = init.activeEntriesById,
        rawPools = init.rawPools,
        alreadyWatchedKeys = init.alreadyWatchedKeys,
        userWatchedSeriesKeys = init.userWatchedSeriesKeys,
        region = init.region,
        todayDate = init.todayDate,
        detailCache = init.detailCache,
        seasonConfirmDetails = init.seasonConfirmDetails,
      )
    }
  }

  val totalPoolCandidatesBeforeTrending = resolvedContinue.size + watchlistCandidates.size +
    platformPools.values.sumOf { it.newItems.size + it.popularItems.size }

  val trendingCandidates = if (!forSetupReady || totalPoolCandidatesBeforeTrending < 3) {
    resolveTrendingCandidates(
      items = voteFilteredTrending.take(6),
      region = init.region,
      language = init.summaryTmdbLanguage,
      logoLanguage = init.choices.logoLanguage,
      summaryLanguage = init.choices.summaryLanguage,
      titleTmdbLanguage = init.titleTmdbLanguage,
      todayStr = init.todayStr,
      dockOrder = init.dockAppOrder,
      installedIds = init.installedIds,
      regionPriorities = init.regionPriorities,
      detailCache = init.detailCache,
      newDetails = init.newDetails,
      seenHistory = seenHistory,
      todayEpochDay = init.todayEpochDay,
      semaphore = init.semaphore,
      tmdbEnabled = init.tmdbEnabled,
    ).take(LiveDataRules.TRENDING_MAX_COUNT_IN_NOW)
  } else {
    emptyList()
  }

  val minLocalCount = ceil(LiveDataRules.NOW_TARGET_COUNT * LiveDataRules.MIN_LOCAL_ORIGIN_SHARE).toInt()
  val poolLocalCount = (
    platformPools.values.flatMap { it.newItems + it.popularItems } + trendingCandidates
    ).count { it.isLocalOrigin && LiveDataRules.EXCLUDED_GENRES_NOW.none { g -> g in it.summary.genreIds } }
  val localBoostCandidates = if (!forSetupReady && init.tmdbEnabled && poolLocalCount < minLocalCount) {
    fetchLocalBoostCandidates(
      entries = init.activeEntries,
      region = init.region,
      language = init.summaryTmdbLanguage,
      logoLanguage = init.choices.logoLanguage,
      summaryLanguage = init.choices.summaryLanguage,
      titleTmdbLanguage = init.titleTmdbLanguage,
      recentSinceStr = init.recentSinceStr,
      todayStr = init.todayStr,
      todayDate = init.todayDate,
      dockOrder = init.dockAppOrder,
      installedIds = init.installedIds,
      regionPriorities = init.regionPriorities,
      alreadyWatchedKeys = init.alreadyWatchedKeys,
      detailCache = init.detailCache,
      newDetails = init.newDetails,
      semaphore = init.semaphore,
      maxCandidates = minLocalCount * 2,
    )
  } else {
    emptyList()
  }

  return StagedPoolsState(
    popularPoolsFetched = popularPoolsFetched,
    platformPools = platformPools,
    rawTrending = rawTrending,
    seenHistory = seenHistory,
    resolvedContinue = resolvedContinue,
    watchlistCandidates = watchlistCandidates,
    trendingCandidates = trendingCandidates,
    localBoostCandidates = localBoostCandidates,
  )
}

private suspend fun LiveCatalogBuilder.prepareStagedTasteAndPlansStep(
  init: StagedInitState,
  pools: StagedPoolsState,
  forSetupReady: Boolean,
): LiveCatalogBuilder.StagedCatalogSession {
  val tasteAffinities = if (!forSetupReady) {
    computeTasteAffinities(
      traktData = init.traktData,
      matchedWatchNext = init.matchedWatchNext,
      language = init.summaryTmdbLanguage,
      logoLanguage = init.choices.logoLanguage,
      summaryLanguage = init.choices.summaryLanguage,
      titleTmdbLanguage = init.titleTmdbLanguage,
      region = init.region,
      detailCache = init.detailCache,
      newDetails = init.newDetails,
      semaphore = init.semaphore,
      tmdbEnabled = false,
      nowMs = init.nowMs,
    )
  } else {
    emptyMap()
  }
  val traktRecCandidates = if (!forSetupReady && init.traktData.connected && init.traktData.recommendations.isNotEmpty()) {
    resolveTraktRecommendations(
      recommendations = init.traktData.recommendations.take(LiveDataRules.SUGGESTED_MAX_IN_NOW + 4),
      alreadyWatchedKeys = init.alreadyWatchedKeys,
      region = init.region,
      language = init.summaryTmdbLanguage,
      logoLanguage = init.choices.logoLanguage,
      summaryLanguage = init.choices.summaryLanguage,
      titleTmdbLanguage = init.titleTmdbLanguage,
      todayStr = init.todayStr,
      dockOrder = init.dockAppOrder,
      installedIds = init.installedIds,
      regionPriorities = init.regionPriorities,
      detailCache = init.detailCache,
      newDetails = init.newDetails,
      seenHistory = pools.seenHistory,
      todayEpochDay = init.todayEpochDay,
      semaphore = init.semaphore,
      tmdbEnabled = init.tmdbEnabled,
    )
  } else {
    emptyList()
  }
  val verifiedSuggested = if (!forSetupReady && tasteAffinities.isNotEmpty()) {
    val rankedSuggestedPool = buildRankedSuggestedCandidates(
      traktRecs = traktRecCandidates,
      platformPools = pools.platformPools,
      localBoost = pools.localBoostCandidates,
      trendingCandidates = pools.trendingCandidates,
      alreadyWatchedKeys = init.alreadyWatchedKeys,
      affinities = tasteAffinities,
      detailCache = init.detailCache,
      region = init.region,
    )
    verifySuggestedCandidates(
      ranked = rankedSuggestedPool.take(LiveDataRules.SUGGESTED_MAX_IN_NOW + 2),
      affinities = tasteAffinities,
      region = init.region,
      language = init.summaryTmdbLanguage,
      logoLanguage = init.choices.logoLanguage,
      summaryLanguage = init.choices.summaryLanguage,
      titleTmdbLanguage = init.titleTmdbLanguage,
      todayStr = init.todayStr,
      dockOrder = init.dockAppOrder,
      installedIds = init.installedIds,
      regionPriorities = init.regionPriorities,
      detailCache = init.detailCache,
      newDetails = init.newDetails,
      semaphore = init.semaphore,
      tmdbEnabled = init.tmdbEnabled,
    )
  } else {
    emptyList()
  }

  val rawNowSpecs = selectNowSpecs(
    continueCandidates = pools.resolvedContinue,
    watchlistCandidates = pools.watchlistCandidates,
    suggestedCandidates = verifiedSuggested,
    installedIds = init.installedIds,
    dockOrder = init.dockAppOrder,
    platformPools = pools.platformPools,
    trendingCandidates = pools.trendingCandidates,
    localBoost = pools.localBoostCandidates,
    seenHistory = pools.seenHistory,
    todayEpochDay = init.todayEpochDay,
    todayDate = init.todayDate,
    selectedPlatformIds = init.selectedPlatformIds,
  )
  val nowSelectedSpecs = arrangeOrderByPlatformAndLocalImpl(
    items = rawNowSpecs,
    appIdOf = { it.preferredAppId },
    reasonOf = { it.homeReason },
    isLocalOf = { it.isLocalOrigin },
  )

  val nowHeadSpecs = nowSelectedSpecs.take(LiveDataRules.TV_CHANNEL_HEAD_EXCLUSION_COUNT)
  val nowHeadKeys = nowHeadSpecs.mapTo(mutableSetOf()) { it.canonicalTitleKey }
  val nowHeadTmdbKeys = nowHeadSpecs.mapNotNullTo(mutableSetOf()) { it.tmdbKey }

  val matchedTvByApp = linkedMapOf<String, List<LiveCatalogBuilder.MatchedTvRecord>>()
  if (!forSetupReady) {
    for ((appId, records) in init.tvData.freshChannelProgramsByAppId) {
      val appListLimit = if (LiveDataRules.isNonContentExempt(appId)) {
        LiveDataRules.CHANNEL_TARGET_COUNT
      } else {
        LiveDataRules.CHANNEL_APP_LIST_MAX
      }
      val nonDuplicate = records.filter { rec ->
        normalizeTitleImpl(rec.title) !in nowHeadKeys
      }.take(appListLimit)
      matchedTvByApp[appId] = matchTvRecords(
        records = nonDuplicate,
        searchLanguages = init.tvSearchLanguages,
        matchCache = init.matchCache,
        semaphore = init.semaphore,
        nowMs = init.nowMs,
        tmdbEnabled = init.tmdbEnabled,
      ).filter { matched ->
        val k = if (matched.mediaType != null && matched.tmdbId != null) {
          "${matched.mediaType}:${matched.tmdbId}"
        } else {
          null
        }
        k == null || k !in nowHeadTmdbKeys
      }
    }
  }

  val channelSpecsByApp = if (!forSetupReady) {
    buildAllChannelSpecs(
      activeEntries = init.activeEntries,
      resolvedContinue = pools.resolvedContinue,
      matchedTvByApp = matchedTvByApp,
      rawPools = init.rawPools,
      platformPools = pools.platformPools,
      nowHeadKeys = nowHeadKeys,
      tasteAffinities = tasteAffinities,
      detailCache = init.detailCache,
      seasonConfirmDetails = init.seasonConfirmDetails,
    )
  } else {
    emptyMap()
  }

  historyStore.saveMatchCache(init.matchCache, init.nowMs)

  return LiveCatalogBuilder.StagedCatalogSession(
    region = init.region,
    locale = init.locale,
    choices = init.choices,
    language = init.language,
    summaryTmdbLanguage = init.summaryTmdbLanguage,
    titleTmdbLanguage = init.titleTmdbLanguage,
    detailLanguageSignature = init.detailLanguageSignature,
    catalogSignature = init.catalogSignature,
    nowMs = init.nowMs,
    todayEpochDay = init.todayEpochDay,
    todayStr = init.todayStr,
    todayDate = init.todayDate,
    recentSinceStr = init.recentSinceStr,
    movieDigitalSinceStr = init.movieDigitalSinceStr,
    moviePrimarySinceStr = init.moviePrimarySinceStr,
    seriesSinceStr = init.seriesSinceStr,
    tmdbEnabled = init.tmdbEnabled,
    hasTvListingsPermission = init.hasTvListingsPermission,
    regionPriorities = init.regionPriorities,
    activeEntries = init.activeEntries,
    dockAppOrder = init.dockAppOrder,
    selectedPlatformIds = init.selectedPlatformIds,
    installedPackages = init.installedPackages,
    installedIds = init.installedIds,
    tvData = init.tvData,
    traktData = init.traktData,
    tvSearchLanguages = init.tvSearchLanguages,
    alreadyWatchedKeys = init.alreadyWatchedKeys,
    fullyWatchedKeys = init.fullyWatchedKeys,
    userWatchedSeriesKeys = init.userWatchedSeriesKeys,
    rawPools = init.rawPools,
    rawTrending = pools.rawTrending,
    popularPoolsFetched = pools.popularPoolsFetched,
    backgroundPlanCompleted = !forSetupReady,
    seasonConfirmDetails = init.seasonConfirmDetails,
    platformPools = pools.platformPools,
    trendingCandidates = pools.trendingCandidates,
    localBoostCandidates = pools.localBoostCandidates,
    resolvedContinue = pools.resolvedContinue,
    watchlistCandidates = pools.watchlistCandidates,
    tasteAffinities = tasteAffinities,
    verifiedSuggested = verifiedSuggested,
    nowSelectedSpecs = nowSelectedSpecs,
    channelSpecsByApp = channelSpecsByApp,
    matchedWatchNext = init.matchedWatchNext,
    matchedTvByApp = matchedTvByApp,
    detailCache = init.detailCache,
    newDetails = init.newDetails,
    matchCache = init.matchCache,
    cleanLogosByKey = linkedMapOf(),
    keptRegions = init.keptRegions,
    keptOverviewLangs = init.keptOverviewLangs,
    semaphore = init.semaphore,
  )
}

/**
 * §11.9 Scenario A Step 3 (background, after Ready): fetches Popular lists (and thin-pool page 2 /
 * fallbackRegion), confirms returning TV seasons via base calls, resolves trending/local/suggested,
 * matches channel TV programs, and plans Now 4–20 + channels while keeping Now 1–3 pinned.
 */
internal suspend fun LiveCatalogBuilder.completeBackgroundPlan(
  session: LiveCatalogBuilder.StagedCatalogSession,
) = coroutineScope {
  if (session.backgroundPlanCompleted) return@coroutineScope
  val activeEntriesById = session.activeEntries.associateBy { it.id }

  if (session.tmdbEnabled) {
    if (!session.popularPoolsFetched) {
      val popAndFallbackPools = fetchAllPlatformPools(
        entries = session.activeEntries,
        region = session.region,
        language = session.summaryTmdbLanguage,
        movieDigitalSinceStr = session.movieDigitalSinceStr,
        moviePrimarySinceStr = session.moviePrimarySinceStr,
        seriesSinceStr = session.seriesSinceStr,
        recentSinceStr = session.recentSinceStr,
        todayStr = session.todayStr,
        tmdbEnabled = true,
        alreadyWatchedKeys = session.alreadyWatchedKeys,
        includeNew = false,
        includePopular = true,
        allowPage2AndFallback = true,
      )
      popAndFallbackPools.forEach { (appId, popPool) ->
        val cur = session.rawPools[appId] ?: RawPlatformPool(emptyList(), emptyList())
        session.rawPools[appId] = cur.copy(
          newItems = (cur.newItems + popPool.newItems).distinctBy { "${it.mediaType}:${it.id}" },
          popularItems = (cur.popularItems + popPool.popularItems).distinctBy { "${it.mediaType}:${it.id}" },
          digitalNewMovieIds = cur.digitalNewMovieIds + popPool.digitalNewMovieIds,
          ownProductionKeys = cur.ownProductionKeys + popPool.ownProductionKeys,
        )
      }
      session.popularPoolsFetched = true
    }

    confirmReturningTvSeasonsBase(
      rawPools = session.rawPools,
      alreadyWatchedKeys = session.alreadyWatchedKeys,
      todayDate = session.todayDate,
      summaryTmdbLanguage = session.summaryTmdbLanguage,
      detailCache = session.detailCache,
      seasonConfirmDetails = session.seasonConfirmDetails,
      semaphore = session.semaphore,
      tmdbEnabled = true,
    )
  }

  val updatedPools = buildPlatformCandidatePools(
    activeEntriesById = activeEntriesById,
    rawPools = session.rawPools,
    alreadyWatchedKeys = session.alreadyWatchedKeys,
    userWatchedSeriesKeys = session.userWatchedSeriesKeys,
    region = session.region,
    todayDate = session.todayDate,
    detailCache = session.detailCache,
    seasonConfirmDetails = session.seasonConfirmDetails,
  )
  session.platformPools.clear()
  session.platformPools.putAll(updatedPools)

  val seenHistory = historyStore.readSeenHistory()
  val voteFilteredTrending = filterByMedianVote(session.rawTrending).filter { it.voteCount > 0 }
  if (session.trendingCandidates.isEmpty() && session.tmdbEnabled && voteFilteredTrending.isNotEmpty()) {
    session.trendingCandidates = resolveTrendingCandidates(
      items = voteFilteredTrending.take(6),
      region = session.region,
      language = session.summaryTmdbLanguage,
      logoLanguage = session.choices.logoLanguage,
      summaryLanguage = session.choices.summaryLanguage,
      titleTmdbLanguage = session.titleTmdbLanguage,
      todayStr = session.todayStr,
      dockOrder = session.dockAppOrder,
      installedIds = session.installedIds,
      regionPriorities = session.regionPriorities,
      detailCache = session.detailCache,
      newDetails = session.newDetails,
      seenHistory = seenHistory,
      todayEpochDay = session.todayEpochDay,
      semaphore = session.semaphore,
      tmdbEnabled = true,
    ).take(LiveDataRules.TRENDING_MAX_COUNT_IN_NOW)
  }

  if (session.traktData.connected && session.traktData.watchlist.isNotEmpty()) {
    session.watchlistCandidates = resolveWatchlistCandidates(
      watchlist = session.traktData.watchlist.take(LiveDataRules.WATCHLIST_MAX_IN_NOW + 2),
      region = session.region,
      language = session.summaryTmdbLanguage,
      logoLanguage = session.choices.logoLanguage,
      summaryLanguage = session.choices.summaryLanguage,
      titleTmdbLanguage = session.titleTmdbLanguage,
      todayStr = session.todayStr,
      dockOrder = session.dockAppOrder,
      installedIds = session.installedIds,
      regionPriorities = session.regionPriorities,
      detailCache = session.detailCache,
      newDetails = session.newDetails,
      seenHistory = seenHistory,
      todayEpochDay = session.todayEpochDay,
      semaphore = session.semaphore,
      tmdbEnabled = session.tmdbEnabled,
    )
  }

  val minLocalCount = ceil(LiveDataRules.NOW_TARGET_COUNT * LiveDataRules.MIN_LOCAL_ORIGIN_SHARE).toInt()
  val poolLocalCount = (
    session.platformPools.values.flatMap { it.newItems + it.popularItems } + session.trendingCandidates
    ).count { it.isLocalOrigin && LiveDataRules.EXCLUDED_GENRES_NOW.none { g -> g in it.summary.genreIds } }
  if (session.tmdbEnabled && poolLocalCount < minLocalCount) {
    session.localBoostCandidates = fetchLocalBoostCandidates(
      entries = session.activeEntries,
      region = session.region,
      language = session.summaryTmdbLanguage,
      logoLanguage = session.choices.logoLanguage,
      summaryLanguage = session.choices.summaryLanguage,
      titleTmdbLanguage = session.titleTmdbLanguage,
      recentSinceStr = session.recentSinceStr,
      todayStr = session.todayStr,
      todayDate = session.todayDate,
      dockOrder = session.dockAppOrder,
      installedIds = session.installedIds,
      regionPriorities = session.regionPriorities,
      alreadyWatchedKeys = session.alreadyWatchedKeys,
      detailCache = session.detailCache,
      newDetails = session.newDetails,
      semaphore = session.semaphore,
      maxCandidates = minLocalCount * 2,
    )
  }

  val tasteAffinities = computeTasteAffinities(
    traktData = session.traktData,
    matchedWatchNext = session.matchedWatchNext,
    language = session.summaryTmdbLanguage,
    logoLanguage = session.choices.logoLanguage,
    summaryLanguage = session.choices.summaryLanguage,
    titleTmdbLanguage = session.titleTmdbLanguage,
    region = session.region,
    detailCache = session.detailCache,
    newDetails = session.newDetails,
    semaphore = session.semaphore,
    tmdbEnabled = false,
    nowMs = session.nowMs,
  )
  session.tasteAffinities = tasteAffinities
  if (tasteAffinities.isNotEmpty()) {
    val traktRecs = if (session.traktData.connected && session.traktData.recommendations.isNotEmpty()) {
      resolveTraktRecommendations(
        recommendations = session.traktData.recommendations.take(LiveDataRules.SUGGESTED_MAX_IN_NOW + 4),
        alreadyWatchedKeys = session.alreadyWatchedKeys,
        region = session.region,
        language = session.summaryTmdbLanguage,
        logoLanguage = session.choices.logoLanguage,
        summaryLanguage = session.choices.summaryLanguage,
        titleTmdbLanguage = session.titleTmdbLanguage,
        todayStr = session.todayStr,
        dockOrder = session.dockAppOrder,
        installedIds = session.installedIds,
        regionPriorities = session.regionPriorities,
        detailCache = session.detailCache,
        newDetails = session.newDetails,
        seenHistory = seenHistory,
        todayEpochDay = session.todayEpochDay,
        semaphore = session.semaphore,
        tmdbEnabled = session.tmdbEnabled,
      )
    } else {
      emptyList()
    }
    val rankedSuggested = buildRankedSuggestedCandidates(
      traktRecs = traktRecs,
      platformPools = session.platformPools,
      localBoost = session.localBoostCandidates,
      trendingCandidates = session.trendingCandidates,
      alreadyWatchedKeys = session.alreadyWatchedKeys,
      affinities = tasteAffinities,
      detailCache = session.detailCache,
      region = session.region,
    )
    session.verifiedSuggested = verifySuggestedCandidates(
      ranked = rankedSuggested.take(LiveDataRules.SUGGESTED_MAX_IN_NOW + 2),
      affinities = tasteAffinities,
      region = session.region,
      language = session.summaryTmdbLanguage,
      logoLanguage = session.choices.logoLanguage,
      summaryLanguage = session.choices.summaryLanguage,
      titleTmdbLanguage = session.titleTmdbLanguage,
      todayStr = session.todayStr,
      dockOrder = session.dockAppOrder,
      installedIds = session.installedIds,
      regionPriorities = session.regionPriorities,
      detailCache = session.detailCache,
      newDetails = session.newDetails,
      semaphore = session.semaphore,
      tmdbEnabled = session.tmdbEnabled,
    )
  } else {
    session.verifiedSuggested = emptyList()
  }

  replanWithPinnedHead(session, pinExistingHead = true)

  val nowHeadSpecs = session.nowSelectedSpecs.take(LiveDataRules.TV_CHANNEL_HEAD_EXCLUSION_COUNT)
  val nowHeadKeys = nowHeadSpecs.mapTo(mutableSetOf()) { it.canonicalTitleKey }
  val nowHeadTmdbKeys = nowHeadSpecs.mapNotNullTo(mutableSetOf()) { it.tmdbKey }

  val matchedTvByApp = linkedMapOf<String, List<LiveCatalogBuilder.MatchedTvRecord>>()
  for ((appId, records) in session.tvData.freshChannelProgramsByAppId) {
    val appListLimit = if (LiveDataRules.isNonContentExempt(appId)) {
      LiveDataRules.CHANNEL_TARGET_COUNT
    } else {
      LiveDataRules.CHANNEL_APP_LIST_MAX
    }
    val nonDuplicate = records.filter { rec ->
      normalizeTitleImpl(rec.title) !in nowHeadKeys
    }.take(appListLimit)
    matchedTvByApp[appId] = matchTvRecords(
      records = nonDuplicate,
      searchLanguages = session.tvSearchLanguages,
      matchCache = session.matchCache,
      semaphore = session.semaphore,
      nowMs = session.nowMs,
      tmdbEnabled = session.tmdbEnabled,
    ).filter { matched ->
      val k = if (matched.mediaType != null && matched.tmdbId != null) {
        "${matched.mediaType}:${matched.tmdbId}"
      } else {
        null
      }
      k == null || k !in nowHeadTmdbKeys
    }
  }
  session.matchedTvByApp = matchedTvByApp

  session.channelSpecsByApp = buildAllChannelSpecs(
    activeEntries = session.activeEntries,
    resolvedContinue = session.resolvedContinue,
    matchedTvByApp = matchedTvByApp,
    rawPools = session.rawPools,
    platformPools = session.platformPools,
    nowHeadKeys = nowHeadKeys,
    tasteAffinities = tasteAffinities,
    detailCache = session.detailCache,
    seasonConfirmDetails = session.seasonConfirmDetails,
  )
  session.backgroundPlanCompleted = true
  historyStore.saveMatchCache(session.matchCache, session.nowMs)
}

private fun LiveCatalogBuilder.replanWithPinnedHead(
  session: LiveCatalogBuilder.StagedCatalogSession,
  pinExistingHead: Boolean,
) {
  val seenHistory = historyStore.readSeenHistory()
  val rawNowSpecs = selectNowSpecs(
    continueCandidates = session.resolvedContinue,
    watchlistCandidates = session.watchlistCandidates,
    suggestedCandidates = session.verifiedSuggested,
    installedIds = session.installedIds,
    dockOrder = session.dockAppOrder,
    platformPools = session.platformPools,
    trendingCandidates = session.trendingCandidates,
    localBoost = session.localBoostCandidates,
    seenHistory = seenHistory,
    todayEpochDay = session.todayEpochDay,
    todayDate = session.todayDate,
    selectedPlatformIds = session.selectedPlatformIds,
  )
  if (!pinExistingHead || session.nowHeadSpecs.isEmpty()) {
    session.nowSelectedSpecs = arrangeOrderByPlatformAndLocalImpl(
      items = rawNowSpecs,
      appIdOf = { it.preferredAppId },
      reasonOf = { it.homeReason },
      isLocalOf = { it.isLocalOrigin },
    )
    return
  }
  val pinned = session.nowHeadSpecs
  val pinnedKeys = pinned.mapTo(mutableSetOf()) {
    it.tmdbKey ?: "tv:${it.tvRecord?.packageName}:${it.tvRecord?.rowId}"
  }
  val restCandidates = rawNowSpecs.filter { spec ->
    val k = spec.tmdbKey ?: "tv:${spec.tvRecord?.packageName}:${spec.tvRecord?.rowId}"
    k !in pinnedKeys
  }
  val arrangedRest = arrangeOrderByPlatformAndLocalImpl(
    items = restCandidates,
    appIdOf = { it.preferredAppId },
    reasonOf = { it.homeReason },
    isLocalOf = { it.isLocalOrigin },
  )
  session.nowSelectedSpecs = (pinned + arrangedRest).take(LiveDataRules.NOW_TARGET_COUNT)
}

/**
 * Updates [session] when `READ_TV_LISTINGS` is granted during setup Step 5 without re-fetching
 * discover lists. Returns true if Now 1–3 changed and needs detail/frame verification.
 */
internal suspend fun LiveCatalogBuilder.applyTvPermissionGranted(
  session: LiveCatalogBuilder.StagedCatalogSession,
  newTvData: TvReadResult,
): Boolean {
  val prevHeadKeys = session.nowHeadSpecs.map { it.tmdbKey ?: it.canonicalTitleKey }
  session.tvData = newTvData
  session.hasTvListingsPermission = true
  session.catalogSignature = catalogSignatureImpl(session.choices, hasTvListingsPermission = true)

  if (newTvData.watchNext.isNotEmpty()) {
    session.matchedWatchNext = matchTvRecords(
      records = newTvData.watchNext,
      searchLanguages = session.tvSearchLanguages,
      matchCache = session.matchCache,
      semaphore = session.semaphore,
      nowMs = session.nowMs,
      tmdbEnabled = session.tmdbEnabled,
    )
    session.userWatchedSeriesKeys = buildUserWatchedSeriesKeysImpl(session.traktData, session.matchedWatchNext)
    val activeEntriesById = session.activeEntries.associateBy { it.id }
    val updatedPools = buildPlatformCandidatePools(
      activeEntriesById = activeEntriesById,
      rawPools = session.rawPools,
      alreadyWatchedKeys = session.alreadyWatchedKeys,
      userWatchedSeriesKeys = session.userWatchedSeriesKeys,
      region = session.region,
      todayDate = session.todayDate,
      detailCache = session.detailCache,
      seasonConfirmDetails = session.seasonConfirmDetails,
    )
    session.platformPools.clear()
    session.platformPools.putAll(updatedPools)
    val continueAllowedIds = resolveContinueWatchNextAllowedIds(session.selectedPlatformIds, session.dockAppOrder)
    val mergedContinue = mergeContinueCandidatesImpl(
      watchNext = session.matchedWatchNext.filter { rec ->
        val recKey = if (rec.mediaType != null && rec.tmdbId != null) "${rec.mediaType}:${rec.tmdbId}" else null
        rec.record.appId != null &&
          rec.record.appId in continueAllowedIds &&
          (recKey == null || recKey !in session.fullyWatchedKeys)
      },
      traktPlayback = if (session.traktData.connected) session.traktData.playback else emptyList(),
      traktShowProgress = if (session.traktData.connected) session.traktData.showProgress else emptyMap(),
      nowMs = session.nowMs,
      allowedWatchNextAppIds = continueAllowedIds,
    )
    session.resolvedContinue = resolveContinueCandidates(
      candidates = selectContinueCandidatesForStaging(mergedContinue, LiveDataRules.WATCH_NEXT_MAX_IN_NOW),
      region = session.region,
      language = session.summaryTmdbLanguage,
      logoLanguage = session.choices.logoLanguage,
      summaryLanguage = session.choices.summaryLanguage,
      titleTmdbLanguage = session.titleTmdbLanguage,
      todayStr = session.todayStr,
      dockOrder = session.dockAppOrder,
      installedIds = session.installedIds,
      regionPriorities = session.regionPriorities,
      detailCache = session.detailCache,
      newDetails = session.newDetails,
      semaphore = session.semaphore,
      tmdbEnabled = session.tmdbEnabled,
      selectedPlatformIds = session.selectedPlatformIds,
    )
    replanWithPinnedHead(session, pinExistingHead = false)
    historyStore.saveMatchCache(session.matchCache, session.nowMs)
  }

  if (session.backgroundPlanCompleted && newTvData.freshChannelProgramsByAppId.isNotEmpty()) {
    session.backgroundPlanCompleted = false
  }

  val newHeadKeys = session.nowHeadSpecs.map { it.tmdbKey ?: it.canonicalTitleKey }
  return newHeadKeys != prevHeadKeys
}

/**
 * Updates [session] when Trakt connects during setup Step 4 without re-fetching discover lists.
 * Returns true if Now 1–3 changed and needs detail/frame verification.
 */
internal suspend fun LiveCatalogBuilder.applyTraktConnected(
  session: LiveCatalogBuilder.StagedCatalogSession,
  newTraktData: TraktUserData,
): Boolean {
  val prevHeadKeys = session.nowHeadSpecs.map { it.tmdbKey ?: it.canonicalTitleKey }
  session.traktData = newTraktData
  session.alreadyWatchedKeys = buildAlreadyWatchedKeysImpl(newTraktData)
  session.fullyWatchedKeys = buildFullyWatchedKeysImpl(newTraktData)
  session.userWatchedSeriesKeys = buildUserWatchedSeriesKeysImpl(newTraktData, session.matchedWatchNext)

  val activeEntriesById = session.activeEntries.associateBy { it.id }
  val updatedPools = buildPlatformCandidatePools(
    activeEntriesById = activeEntriesById,
    rawPools = session.rawPools,
    alreadyWatchedKeys = session.alreadyWatchedKeys,
    userWatchedSeriesKeys = session.userWatchedSeriesKeys,
    region = session.region,
    todayDate = session.todayDate,
    detailCache = session.detailCache,
    seasonConfirmDetails = session.seasonConfirmDetails,
  )
  session.platformPools.clear()
  session.platformPools.putAll(updatedPools)

  val continueAllowedIds = resolveContinueWatchNextAllowedIds(session.selectedPlatformIds, session.dockAppOrder)
  val mergedContinue = mergeContinueCandidatesImpl(
    watchNext = session.matchedWatchNext.filter { rec ->
      val recKey = if (rec.mediaType != null && rec.tmdbId != null) "${rec.mediaType}:${rec.tmdbId}" else null
      rec.record.appId != null &&
        rec.record.appId in continueAllowedIds &&
        (recKey == null || recKey !in session.fullyWatchedKeys)
    },
    traktPlayback = if (newTraktData.connected) newTraktData.playback else emptyList(),
    traktShowProgress = if (newTraktData.connected) newTraktData.showProgress else emptyMap(),
    nowMs = session.nowMs,
    allowedWatchNextAppIds = continueAllowedIds,
  )
  session.resolvedContinue = resolveContinueCandidates(
    candidates = selectContinueCandidatesForStaging(mergedContinue, LiveDataRules.WATCH_NEXT_MAX_IN_NOW),
    region = session.region,
    language = session.summaryTmdbLanguage,
    logoLanguage = session.choices.logoLanguage,
    summaryLanguage = session.choices.summaryLanguage,
    titleTmdbLanguage = session.titleTmdbLanguage,
    todayStr = session.todayStr,
    dockOrder = session.dockAppOrder,
    installedIds = session.installedIds,
    regionPriorities = session.regionPriorities,
    detailCache = session.detailCache,
    newDetails = session.newDetails,
    semaphore = session.semaphore,
    tmdbEnabled = session.tmdbEnabled,
    selectedPlatformIds = session.selectedPlatformIds,
  )
  if (newTraktData.connected && newTraktData.watchlist.isNotEmpty() && session.resolvedContinue.size < 3) {
    val seenHistory = historyStore.readSeenHistory()
    session.watchlistCandidates = resolveWatchlistCandidates(
      watchlist = newTraktData.watchlist.take((3 - session.resolvedContinue.size).coerceAtLeast(1)),
      region = session.region,
      language = session.summaryTmdbLanguage,
      logoLanguage = session.choices.logoLanguage,
      summaryLanguage = session.choices.summaryLanguage,
      titleTmdbLanguage = session.titleTmdbLanguage,
      todayStr = session.todayStr,
      dockOrder = session.dockAppOrder,
      installedIds = session.installedIds,
      regionPriorities = session.regionPriorities,
      detailCache = session.detailCache,
      newDetails = session.newDetails,
      seenHistory = seenHistory,
      todayEpochDay = session.todayEpochDay,
      semaphore = session.semaphore,
      tmdbEnabled = session.tmdbEnabled,
    )
  }
  replanWithPinnedHead(session, pinExistingHead = false)
  if (session.backgroundPlanCompleted) {
    session.backgroundPlanCompleted = false
  }
  val newHeadKeys = session.nowHeadSpecs.map { it.tmdbKey ?: it.canonicalTitleKey }
  return newHeadKeys != prevHeadKeys
}

/**
 * §11.9 Resolves details (skipping titles already in the 7-day detail cache) and clean clearlogos
 * only for [specs].
 */
internal suspend fun LiveCatalogBuilder.resolveSpecsSlice(
  session: LiveCatalogBuilder.StagedCatalogSession,
  specs: List<SelectedSpec>,
  needEnglishFallbackForNonLatinOrig: Boolean = true,
) = coroutineScope {
  val keys = specs.mapNotNull { it.tmdbKey }.distinct()
  if (keys.isEmpty()) return@coroutineScope
  val origLangByKey = specs.mapNotNull { spec ->
    val k = spec.tmdbKey ?: return@mapNotNull null
    val ol = spec.originalLanguage?.trim()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
    k to ol
  }.toMap()

  val beforeNewCount = synchronized(session.newDetails) { session.newDetails.size }
  if (session.tmdbEnabled) {
    keys.map { key ->
      async {
        val parts = key.split(':')
        val mt = parts[0]
        val id = parts[1].toIntOrNull() ?: return@async
        fetchOrGetDetail(
          mediaType = mt,
          tmdbId = id,
          language = session.summaryTmdbLanguage,
          logoLanguage = session.choices.logoLanguage,
          originalLanguage = origLangByKey[key],
          summaryLanguage = session.choices.summaryLanguage,
          titleTmdbLanguage = session.titleTmdbLanguage,
          region = session.region,
          needEnglishFallbackForNonLatinOrig = needEnglishFallbackForNonLatinOrig || session.titleTmdbLanguage == null,
          detailCache = session.detailCache,
          newDetails = session.newDetails,
          semaphore = session.semaphore,
          tmdbEnabled = true,
          keptRegions = session.keptRegions,
          keptOverviewLangs = session.keptOverviewLangs,
        )
      }
    }.awaitAll()
  }

  val unresolvedLogos = keys.filter { it !in session.cleanLogosByKey }
  if (unresolvedLogos.isNotEmpty()) {
    val clean = resolveCleanLogos(
      keys = unresolvedLogos,
      detailCache = session.detailCache,
      logoLanguage = session.choices.logoLanguage,
      uiLanguage = session.choices.uiLanguage,
      semaphore = session.semaphore,
    )
    synchronized(session.cleanLogosByKey) {
      session.cleanLogosByKey.putAll(clean)
    }
  }

  val snapshotToSave = synchronized(session.newDetails) {
    if (session.newDetails.size > beforeNewCount) session.newDetails.toMap() else emptyMap()
  }
  if (snapshotToSave.isNotEmpty()) {
    historyStore.saveDetailCache(
      entries = snapshotToSave,
      nowMs = session.nowMs,
      languageTag = session.detailLanguageSignature,
      keptRegions = session.keptRegions,
      keptOverviewLangs = session.keptOverviewLangs,
    )
  }
}

/**
 * §11.9 Scenario A / D: re-fetches ONLY language-dependent fields (title, summary, logo)
 * for [specs] when language settings change. Never re-fetches lists, credits, videos, or providers.
 */
internal suspend fun LiveCatalogBuilder.refetchLanguageFieldsForSpecs(
  session: LiveCatalogBuilder.StagedCatalogSession,
  specs: List<SelectedSpec>,
  newChoices: SetupLanguageChoices,
  titleChanged: Boolean,
  summaryChanged: Boolean,
  logoChanged: Boolean,
) = coroutineScope {
  val newSummaryLang = resolveSummaryTmdbLanguage(newChoices)
  val newTitleLang = resolveTitleTmdbLanguage(newChoices)
  session.choices = newChoices
  session.language = tmdbClient.bcp47ForTmdb(newChoices.uiLanguage)
  session.summaryTmdbLanguage = newSummaryLang
  session.titleTmdbLanguage = newTitleLang
  session.detailLanguageSignature = detailLanguageSignatureImpl(newChoices)
  session.catalogSignature = catalogSignatureImpl(newChoices, session.hasTvListingsPermission)

  val keys = specs.mapNotNull { it.tmdbKey }.distinct()
  if (keys.isEmpty()) return@coroutineScope

  if (session.tmdbEnabled && (titleChanged || summaryChanged || logoChanged)) {
    keys.map { key ->
      async {
        val parts = key.split(':')
        val mt = parts[0]
        val id = parts[1].toIntOrNull() ?: return@async
        val existing = synchronized(session.newDetails) { session.detailCache[key] } ?: return@async
        var updated = existing
        val origTitle = (updated.originalTitle ?: updated.originalName)?.trim()
        val origLang = updated.originalLanguage?.trim()?.takeIf { it.isNotBlank() }

        if (summaryChanged) {
          val baseSummary = session.semaphore.withPermit {
            tmdbClient.fetchBaseDetails(mt, id, newSummaryLang)
          }
          if (baseSummary != null) {
            val sumPrimary = TmdbClient.normalizePrimaryCode(newChoices.summaryLanguage)
            val enFallbackOv = if (baseSummary.overview.isNullOrBlank() && !newSummaryLang.equals("en-US", ignoreCase = true)) {
              session.semaphore.withPermit { tmdbClient.fetchBaseDetails(mt, id, "en-US") }?.overview?.trim()?.takeIf { it.isNotBlank() }
            } else null
            updated = updated.copy(
              title = baseSummary.title ?: updated.title,
              name = baseSummary.name ?: updated.name,
              overview = baseSummary.overview ?: updated.overview,
              summaryLang = sumPrimary,
              resolvedEnglishOverview = enFallbackOv ?: updated.resolvedEnglishOverview,
            )
          }
        }

        if (titleChanged) {
          if (newTitleLang != null && !newTitleLang.equals(newSummaryLang, ignoreCase = true)) {
            val baseTitle = session.semaphore.withPermit {
              tmdbClient.fetchBaseDetails(mt, id, newTitleLang)
            }
            val fetchedTitle = (baseTitle?.title ?: baseTitle?.name)?.trim()?.takeIf { it.isNotBlank() }
            if (fetchedTitle != null && isLatinScriptTitle(fetchedTitle)) {
              val targetPrimary = newTitleLang.substringBefore('-').lowercase(Locale.US)
              val sameAsNonTargetOrig = !origLang.isNullOrBlank() &&
                !origLang.equals(targetPrimary, ignoreCase = true) &&
                fetchedTitle.equals(origTitle, ignoreCase = true)
              val actualTag = if (sameAsNonTargetOrig) origLang.lowercase(Locale.US) else targetPrimary
              updated = updated.copy(
                resolvedTitle = fetchedTitle,
                resolvedTitleLang = actualTag,
                resolvedEnglishTitle = if (newTitleLang.equals("en-US", ignoreCase = true) && !sameAsNonTargetOrig) fetchedTitle else updated.resolvedEnglishTitle,
              )
            }
          } else if (newTitleLang == null && !origTitle.isNullOrBlank() && !isLatinScriptTitle(origTitle) && updated.resolvedEnglishTitle == null) {
            val enBase = session.semaphore.withPermit { tmdbClient.fetchBaseDetails(mt, id, "en-US") }
            val enName = (enBase?.title ?: enBase?.name)?.trim()?.takeIf { it.isNotBlank() && isLatinScriptTitle(it) }
            if (enName != null) {
              updated = updated.copy(resolvedEnglishTitle = enName)
            }
          }
        }

        if (logoChanged) {
          val extraImages = session.semaphore.withPermit {
            tmdbClient.fetchImages(
              mt,
              id,
              tmdbClient.buildIncludeImageLanguage(newChoices.logoLanguage, origLang),
            )
          }
          if (extraImages != null) {
            val trimmed = TmdbClient.trimDetailAtParse(
              detail = updated.copy(
                images = TmdbImagesDto(
                  backdrops = updated.images?.backdrops.orEmpty(),
                  logos = extraImages.logos,
                ),
              ),
              region = session.region,
              summaryLanguage = newChoices.summaryLanguage,
              logoLanguage = newChoices.logoLanguage,
              uiLanguage = newChoices.uiLanguage,
            )
            updated = trimmed
          }
        }

        val pruned = CatalogHistoryStore.pruneDetailForCache(updated, session.keptRegions, session.keptOverviewLangs)
        synchronized(session.newDetails) {
          session.detailCache[key] = pruned
          session.newDetails[key] = pruned
        }
      }
    }.awaitAll()
  }

  if (logoChanged) {
    val clean = resolveCleanLogos(
      keys = keys,
      detailCache = session.detailCache,
      logoLanguage = newChoices.logoLanguage,
      uiLanguage = newChoices.uiLanguage,
      semaphore = session.semaphore,
    )
    synchronized(session.cleanLogosByKey) {
      session.cleanLogosByKey.putAll(clean)
    }
  }

  val snapshotToSave = synchronized(session.newDetails) { session.newDetails.toMap() }
  if (snapshotToSave.isNotEmpty()) {
    historyStore.saveDetailCache(
      entries = snapshotToSave,
      nowMs = session.nowMs,
      languageTag = session.detailLanguageSignature,
      keptRegions = session.keptRegions,
      keptOverviewLangs = session.keptOverviewLangs,
    )
  }
}

/**
 * §11.9 Scenario E (remove): drops removed platforms and exclusive items immediately without network.
 */
internal fun LiveCatalogBuilder.removePlatformsFromCatalog(
  catalog: LiveCatalog,
  removedPlatformIds: Set<String>,
): LiveCatalog {
  if (removedPlatformIds.isEmpty()) return catalog
  val keptApps = catalog.apps.filterNot { it.id in removedPlatformIds }
  val keptAppIds = keptApps.mapTo(mutableSetOf()) { it.id }
  val updatedItems = catalog.items.mapNotNull { item ->
    val remainingAlso = item.alsoAppIds.filter { it in keptAppIds }
    val nextPrimary = if (item.primaryAppId != null && item.primaryAppId in keptAppIds) {
      item.primaryAppId
    } else {
      remainingAlso.firstOrNull()
    }
    if (nextPrimary == null && remainingAlso.isEmpty()) {
      null
    } else {
      item.copy(
        primaryAppId = nextPrimary,
        alsoAppIds = remainingAlso,
      )
    }
  }
  val keptItemIds = updatedItems.mapTo(mutableSetOf()) { it.id }
  val finalApps = keptApps.map { app ->
    app.copy(itemIds = app.itemIds.filter { it in keptItemIds })
  }
  val finalHomeIds = catalog.homeItemIds.filter { it in keptItemIds }
  return catalog.copy(
    apps = finalApps,
    items = updatedItems,
    homeItemIds = finalHomeIds,
  )
}

/**
 * §11.9 Scenario D: refreshes only language-dependent fields (title, summary, logo) for a slice of
 * existing catalog items [targetItemIds] without re-fetching lists or non-language detail fields.
 */
internal suspend fun LiveCatalogBuilder.refreshCatalogLanguageFieldsSlice(
  catalog: LiveCatalog,
  targetItemIds: Set<String>,
  newChoices: SetupLanguageChoices,
  titleChanged: Boolean,
  summaryChanged: Boolean,
  logoChanged: Boolean,
  nowMs: Long = System.currentTimeMillis(),
): LiveCatalog = coroutineScope {
  val summaryTmdbLang = resolveSummaryTmdbLanguage(newChoices)
  val titleTmdbLang = resolveTitleTmdbLanguage(newChoices)
  val region = catalog.region.ifBlank { tmdbClient.systemRegion() }
  val keptRegions = setOf(region.uppercase(Locale.US))
  val keptOverviewLangs = setOfNotNull(
    "en",
    newChoices.uiLanguage.substringBefore('-').lowercase(Locale.US),
    newChoices.summaryLanguage.substringBefore('-').lowercase(Locale.US),
    newChoices.titleLanguage.substringBefore('-').lowercase(Locale.US),
  )
  val detailSig = detailLanguageSignatureImpl(newChoices)
  val detailCache = historyStore.loadDetailCache(nowMs)
  val updatedDetails = mutableMapOf<String, TmdbDetailResponse>()
  val semaphore = Semaphore(LiveDataRules.TMDB_CONCURRENCY_LIMIT)
  val cleanLogosByKey = mutableMapOf<String, String?>()

  val targetItems = catalog.items.filter { it.id in targetItemIds && it.tmdbMatched && it.tmdbId != null && it.mediaType != null }
  if (tmdbClient.isConfigured && targetItems.isNotEmpty()) {
    targetItems.map { item ->
      async {
        val mt = item.mediaType!!
        val id = item.tmdbId!!
        val key = "$mt:$id"
        var detail = synchronized(updatedDetails) { detailCache[key] }
          ?: semaphore.withPermit {
            tmdbClient.fetchDetails(
              mediaType = mt,
              tmdbId = id,
              language = summaryTmdbLang,
              logoLanguage = newChoices.logoLanguage,
              originalLanguage = item.originalLanguage.ifBlank { null },
              summaryLanguage = newChoices.summaryLanguage,
              region = region,
            )
          }
          ?: return@async
        val origTitle = (detail.originalTitle ?: detail.originalName)?.trim()
        val origLang = detail.originalLanguage?.trim()?.takeIf { it.isNotBlank() }

        if (summaryChanged) {
          val baseSum = semaphore.withPermit { tmdbClient.fetchBaseDetails(mt, id, summaryTmdbLang) }
          if (baseSum != null) {
            val sumPrimary = TmdbClient.normalizePrimaryCode(newChoices.summaryLanguage)
            val enOv = if (baseSum.overview.isNullOrBlank() && !summaryTmdbLang.equals("en-US", ignoreCase = true)) {
              semaphore.withPermit { tmdbClient.fetchBaseDetails(mt, id, "en-US") }?.overview?.trim()?.takeIf { it.isNotBlank() }
            } else null
            detail = detail.copy(
              title = baseSum.title ?: detail.title,
              name = baseSum.name ?: detail.name,
              overview = baseSum.overview ?: detail.overview,
              summaryLang = sumPrimary,
              resolvedEnglishOverview = enOv ?: detail.resolvedEnglishOverview,
            )
          }
        }
        if (titleChanged && titleTmdbLang != null && !titleTmdbLang.equals(summaryTmdbLang, ignoreCase = true)) {
          val baseTitle = semaphore.withPermit { tmdbClient.fetchBaseDetails(mt, id, titleTmdbLang) }
          val fetchedTitle = (baseTitle?.title ?: baseTitle?.name)?.trim()?.takeIf { it.isNotBlank() && isLatinScriptTitle(it) }
          if (fetchedTitle != null) {
            val targetPrimary = titleTmdbLang.substringBefore('-').lowercase(Locale.US)
            val sameAsNonTargetOrig = !origLang.isNullOrBlank() &&
              !origLang.equals(targetPrimary, ignoreCase = true) &&
              fetchedTitle.equals(origTitle, ignoreCase = true)
            detail = detail.copy(
              resolvedTitle = fetchedTitle,
              resolvedTitleLang = if (sameAsNonTargetOrig) origLang.lowercase(Locale.US) else targetPrimary,
              resolvedEnglishTitle = if (titleTmdbLang.equals("en-US", ignoreCase = true) && !sameAsNonTargetOrig) fetchedTitle else detail.resolvedEnglishTitle,
            )
          }
        }
        if (logoChanged) {
          val imgs = semaphore.withPermit {
            tmdbClient.fetchImages(mt, id, tmdbClient.buildIncludeImageLanguage(newChoices.logoLanguage, origLang))
          }
          if (imgs != null) {
            detail = TmdbClient.trimDetailAtParse(
              detail = detail.copy(
                images = TmdbImagesDto(
                  backdrops = detail.images?.backdrops.orEmpty(),
                  logos = imgs.logos,
                ),
              ),
              region = region,
              summaryLanguage = newChoices.summaryLanguage,
              logoLanguage = newChoices.logoLanguage,
              uiLanguage = newChoices.uiLanguage,
            )
          }
        }
        val pruned = CatalogHistoryStore.pruneDetailForCache(detail, keptRegions, keptOverviewLangs)
        synchronized(updatedDetails) {
          detailCache[key] = pruned
          updatedDetails[key] = pruned
        }
      }
    }.awaitAll()
  }

  if (logoChanged && targetItems.isNotEmpty()) {
    val keys = targetItems.map { "${it.mediaType}:${it.tmdbId}" }.distinct()
    cleanLogosByKey += resolveCleanLogos(
      keys = keys,
      detailCache = detailCache,
      logoLanguage = newChoices.logoLanguage,
      uiLanguage = newChoices.uiLanguage,
      semaphore = semaphore,
    )
  }

  if (updatedDetails.isNotEmpty()) {
    historyStore.saveDetailCache(
      entries = updatedDetails,
      nowMs = nowMs,
      languageTag = detailSig,
      keptRegions = keptRegions,
      keptOverviewLangs = keptOverviewLangs,
    )
  }

  val updatedItems = catalog.items.map { item ->
    if (item.id !in targetItemIds || !item.tmdbMatched || item.tmdbId == null || item.mediaType == null) {
      item
    } else {
      val detail = detailCache["${item.mediaType}:${item.tmdbId}"]
      if (detail == null) {
        item
      } else {
        val origTitle = detail.originalTitle ?: detail.originalName
        val enTitle = resolveEnglishTitleImpl(detail, origTitle, summaryTmdbLang) ?: item.englishTitle
        val resolvedTitle = resolveLocalizedTitleImpl(
          detail = detail,
          titleLanguage = newChoices.titleLanguage,
          uiLanguage = newChoices.uiLanguage,
          fallbackTitle = item.title,
        )
        val resolvedSummary = resolveLocalizedSummaryImpl(
          detail = detail,
          summaryLanguage = newChoices.summaryLanguage,
          uiLanguage = newChoices.uiLanguage,
          fallbackSummary = item.line,
        )
        val newLogo = if (logoChanged) cleanLogosByKey["${item.mediaType}:${item.tmdbId}"] else item.logoPath
        val resolvedGenreIds = item.genreIds.ifEmpty { detail.genres.map { it.id } }
        val fallbackGenre = detail.genres
          .take(2)
          .joinToString(" · ") { LiveDataRules.normalizeGenreName(it.name, newChoices.uiLanguage) }
          .ifBlank { item.genre }
        val resolvedGenre = genreTable.resolveGenreString(
          genreIds = resolvedGenreIds,
          mediaType = item.mediaType,
          uiLanguage = newChoices.uiLanguage,
          fallbackGenre = fallbackGenre,
        )
        item.copy(
          title = resolvedTitle.text,
          englishTitle = enTitle,
          genre = resolvedGenre,
          genreIds = resolvedGenreIds,
          line = resolvedSummary.text,
          logoPath = newLogo,
          titleLanguageTag = resolvedTitle.languageTag,
          lineLanguageTag = resolvedSummary.languageTag,
        )
      }
    }
  }
  val hasPerm = catalog.languageSignature.endsWith("perm=1")
  catalog.copy(
    languageTag = tmdbClient.bcp47ForTmdb(newChoices.uiLanguage),
    languageSignature = catalogSignatureImpl(newChoices, hasPerm),
    items = updatedItems,
  )
}

/**
 * §11.9 Scenario E (add): fetches lists ONLY for [addedEntries] and resolves its channel head first,
 * then remaining items 2–10.
 */
internal suspend fun LiveCatalogBuilder.fetchAndMaterializeAddedPlatforms(
  existingCatalog: LiveCatalog,
  addedEntries: List<ProviderMapEntry>,
  installedPackages: Set<String>,
  choices: SetupLanguageChoices,
  @Suppress("UNUSED_PARAMETER") tvData: TvReadResult,
  traktData: TraktUserData,
  nowMs: Long = System.currentTimeMillis(),
  onHeadReady: (suspend (LiveCatalog) -> Unit)? = null,
): LiveCatalog = coroutineScope {
  if (addedEntries.isEmpty()) return@coroutineScope existingCatalog
  val region = existingCatalog.region.ifBlank { tmdbClient.systemRegion() }
  val summaryTmdbLang = resolveSummaryTmdbLanguage(choices)
  val titleTmdbLang = resolveTitleTmdbLanguage(choices)
  val todayDate = Instant.ofEpochMilli(nowMs).atZone(ZoneId.systemDefault()).toLocalDate()
  val todayStr = todayDate.format(isoDateFormatter)
  val recentSinceStr = todayDate.minusYears(LiveDataRules.POPULAR_RECENT_YEARS).format(isoDateFormatter)
  val movieDigitalSinceStr = todayDate.minusDays(LiveDataRules.NEW_MOVIE_DIGITAL_WINDOW_DAYS).format(isoDateFormatter)
  val moviePrimarySinceStr = todayDate.minusDays(LiveDataRules.NEW_MOVIE_PRIMARY_WINDOW_DAYS).format(isoDateFormatter)
  val seriesSinceStr = todayDate.minusDays(LiveDataRules.NEW_SERIES_WINDOW_DAYS).format(isoDateFormatter)
  val alreadyWatchedKeys = buildAlreadyWatchedKeysImpl(traktData)
  val userWatchedSeriesKeys = buildUserWatchedSeriesKeysImpl(traktData, emptyList())
  val tmdbEnabled = tmdbClient.isConfigured
  val semaphore = Semaphore(LiveDataRules.TMDB_CONCURRENCY_LIMIT)
  val detailCache = historyStore.loadDetailCache(nowMs, requiredLanguageTag = detailLanguageSignatureImpl(choices))
  val newDetails = mutableMapOf<String, TmdbDetailResponse>()
  val keptRegions = setOf(region.uppercase(Locale.US))
  val keptOverviewLangs = setOfNotNull("en", choices.summaryLanguage.substringBefore('-').lowercase(Locale.US))

  val rawPools = fetchAllPlatformPools(
    entries = addedEntries,
    region = region,
    language = summaryTmdbLang,
    movieDigitalSinceStr = movieDigitalSinceStr,
    moviePrimarySinceStr = moviePrimarySinceStr,
    seriesSinceStr = seriesSinceStr,
    recentSinceStr = recentSinceStr,
    todayStr = todayStr,
    tmdbEnabled = tmdbEnabled,
    alreadyWatchedKeys = alreadyWatchedKeys,
  )

  val builtPools = buildPlatformCandidatePools(
    activeEntriesById = addedEntries.associateBy { it.id },
    rawPools = rawPools,
    alreadyWatchedKeys = alreadyWatchedKeys,
    userWatchedSeriesKeys = userWatchedSeriesKeys,
    region = region,
    todayDate = todayDate,
    detailCache = detailCache,
    seasonConfirmDetails = emptyMap(),
  )
  val existingItemsById = existingCatalog.items.associateBy { it.id }
  val existingClaimedKeys = existingCatalog.apps.flatMapTo(mutableSetOf()) { app ->
    app.itemIds.mapNotNull { id ->
      val it = existingItemsById[id] ?: return@mapNotNull null
      if (it.mediaType != null && it.tmdbId != null) "${it.mediaType}:${it.tmdbId}" else null
    }
  }
  val addedSpecsByApp = linkedMapOf<String, List<SelectedSpec>>()
  addedEntries.forEach { entry ->
    val ownKeys = rawPools[entry.id]?.ownProductionKeys.orEmpty()
    addedSpecsByApp[entry.id] = selectChannelSpecs(
      appId = entry.id,
      continueItems = emptyList(),
      tvFresh = emptyList(),
      pools = builtPools[entry.id],
      nowHeadKeys = emptySet(),
      claimedKeys = existingClaimedKeys,
      forcedOwnerByKey = ownKeys.associateWith { entry.id },
    )
  }

  val headSpecs = addedSpecsByApp.values.mapNotNull { it.firstOrNull() }
  val tailSpecs = addedSpecsByApp.values.flatMap {
    it.drop(1).take(LiveDataRules.CHANNEL_EAGER_DETAIL_LIMIT - 1)
  }
  val dockOrder = (existingCatalog.apps.map { it.id } + addedEntries.map { it.id }).distinct()
  val cleanLogos = mutableMapOf<String, String?>()

  suspend fun resolveAndMerge(specs: List<SelectedSpec>, currentCat: LiveCatalog, limitPerApp: Int): LiveCatalog {
    val keys = specs.mapNotNull { it.tmdbKey }.distinct()
    if (tmdbEnabled && keys.isNotEmpty()) {
      keys.map { key ->
        async {
          val parts = key.split(':')
          val mt = parts[0]
          val id = parts[1].toIntOrNull() ?: return@async
          fetchOrGetDetail(
            mediaType = mt,
            tmdbId = id,
            language = summaryTmdbLang,
            logoLanguage = choices.logoLanguage,
            summaryLanguage = choices.summaryLanguage,
            titleTmdbLanguage = titleTmdbLang,
            region = region,
            detailCache = detailCache,
            newDetails = newDetails,
            semaphore = semaphore,
            tmdbEnabled = true,
            keptRegions = keptRegions,
            keptOverviewLangs = keptOverviewLangs,
          )
        }
      }.awaitAll()
      cleanLogos += resolveCleanLogos(keys, detailCache, choices.logoLanguage, choices.uiLanguage, semaphore)
    }
    val itemsById = currentCat.items.associateByTo(linkedMapOf()) { it.id }
    val updatedApps = currentCat.apps.toMutableList()
    addedEntries.forEach { entry ->
      val specsForApp = addedSpecsByApp[entry.id].orEmpty().take(limitPerApp)
      val chIds = mutableListOf<String>()
      val chCats = linkedMapOf<String, String>()
      specsForApp.forEach { spec ->
        val item = materializeItem(
          spec = spec,
          detailCache = detailCache,
          cleanLogosByKey = cleanLogos,
          region = region,
          language = summaryTmdbLang,
          choices = choices,
          installedPackages = installedPackages,
          dockOrder = dockOrder,
          regionPriorities = currentCat.regionProviderPriorities,
          channelOwnerAppId = entry.id,
        ) ?: return@forEach
        itemsById.putIfAbsent(item.id, item)
        chIds += item.id
        chCats[item.id] = resolveChannelItemCategory(spec.homeReason, spec.tmdbKey?.let { detailCache[it] }, region, entry)
      }
      val pkg = entry.packageNameForRegion(region)
      val appEntry = AppEntry(
        id = entry.id,
        name = entry.name,
        role = if (entry.aggregator) LiveDataRules.ROLE_AGGREGATOR else LiveDataRules.ROLE_CHANNEL,
        packageName = pkg,
        logoPath = entry.logoPath,
        aggregator = entry.aggregator,
        itemIds = chIds,
        installed = pkg in installedPackages,
        displayPriority = entry.listingPriority(currentCat.regionProviderPriorities) ?: Int.MAX_VALUE,
        itemCategories = chCats,
      )
      val idx = updatedApps.indexOfFirst { it.id == entry.id }
      if (idx >= 0) updatedApps[idx] = appEntry else updatedApps += appEntry
    }
    return currentCat.copy(apps = updatedApps, items = itemsById.values.toList())
  }

  val afterHeads = resolveAndMerge(headSpecs, existingCatalog, limitPerApp = 1)
  onHeadReady?.invoke(afterHeads)
  val afterAll = resolveAndMerge(tailSpecs, afterHeads, limitPerApp = LiveDataRules.CHANNEL_TARGET_COUNT)
  if (newDetails.isNotEmpty()) {
    historyStore.saveDetailCache(newDetails, nowMs, detailLanguageSignatureImpl(choices), keptRegions, keptOverviewLangs)
  }
  afterAll
}

private fun selectContinueCandidatesForStaging(
  candidates: List<ContinueWatchCandidate>,
  nowLimit: Int,
): List<ContinueWatchCandidate> {
  val (videoLive, regular) = candidates.partition {
    LiveDataRules.isVideoOrLivePlatform(it.preferredAppId ?: it.tvRecord?.appId)
  }
  return regular.take(nowLimit) + videoLive
}
