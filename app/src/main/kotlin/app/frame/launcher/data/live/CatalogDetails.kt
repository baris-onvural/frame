package app.frame.launcher.data.live

import app.frame.launcher.data.LanguagePreferencesRules
import app.frame.launcher.data.SetupLanguageChoices
import app.frame.launcher.data.model.AppEntry
import app.frame.launcher.data.model.LiveCatalog
import app.frame.launcher.data.model.MediaItem
import app.frame.launcher.data.model.ProviderMapEntry
import app.frame.launcher.data.tmdb.TmdbClient
import app.frame.launcher.data.tmdb.TmdbCountryWatchProviders
import app.frame.launcher.data.tmdb.TmdbDetailResponse
import app.frame.launcher.data.tmdb.TmdbImageAsset
import app.frame.launcher.data.tmdb.TmdbVideoDto
import app.frame.launcher.data.tmdb.TmdbWatchProvidersSection
import app.frame.launcher.data.tv.TvProgramRecord
import app.frame.launcher.domain.rules.LiveDataRules
import app.frame.launcher.domain.rules.LocalizedText
import app.frame.launcher.domain.rules.SetupReadinessRules
import app.frame.launcher.domain.rules.isLatinScriptLanguage
import app.frame.launcher.domain.rules.isLatinScriptTitle
import app.frame.launcher.domain.rules.resolveOriginalTitle
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.Locale
import kotlin.math.max

internal fun LiveCatalogBuilder.resolveSummaryTmdbLanguage(choices: SetupLanguageChoices): String =
  when (choices.summaryLanguage.lowercase(Locale.US)) {
    LanguagePreferencesRules.LANG_GLOBAL,
    LanguagePreferencesRules.LANG_ORIGINAL,
    -> "en-US"
    else -> tmdbClient.bcp47ForTmdb(choices.summaryLanguage)
  }

internal fun LiveCatalogBuilder.resolveTitleTmdbLanguage(choices: SetupLanguageChoices): String? =
  when (choices.titleLanguage.lowercase(Locale.US)) {
    LanguagePreferencesRules.LANG_ORIGINAL -> null
    LanguagePreferencesRules.LANG_GLOBAL -> "en-US"
    else -> tmdbClient.bcp47ForTmdb(choices.titleLanguage)
  }

internal fun LiveCatalogBuilder.hasItemDetailOnDisk(
  mediaType: String,
  tmdbId: Int,
  choices: SetupLanguageChoices,
  nowMs: Long,
): Boolean {
  if (!tmdbClient.isConfigured) return true
  val sig = detailLanguageSignatureImpl(choices)
  return historyStore.hasDetail("$mediaType:$tmdbId", nowMs, requiredLanguageTag = sig)
}

/**
 * §11.10 Ensures a single TMDB item's trimmed detail entry (§11.9) is persisted on disk.
 * Returns `true` if a network fetch was performed and saved.
 */
internal suspend fun LiveCatalogBuilder.ensureItemDetailOnDisk(
  mediaType: String,
  tmdbId: Int,
  originalLanguage: String?,
  choices: SetupLanguageChoices,
  region: String,
  nowMs: Long,
  semaphore: Semaphore,
): Boolean {
  if (!tmdbClient.isConfigured) return false
  val sig = detailLanguageSignatureImpl(choices)
  val detailCache = historyStore.loadDetailCache(nowMs, requiredLanguageTag = sig)
  val key = "$mediaType:$tmdbId"
  val existing = detailCache[key]
  if (existing != null && hasDetailCreditsImpl(existing, mediaType)) return false

  val summaryTmdbLang = resolveSummaryTmdbLanguage(choices)
  val titleTmdbLang = resolveTitleTmdbLanguage(choices)
  val keptRegions = if (region.isNotBlank()) setOf(region.uppercase(Locale.US)) else emptySet()
  val keptOverviewLangs = setOfNotNull("en", choices.summaryLanguage.substringBefore('-').lowercase(Locale.US))
  val newDetails = mutableMapOf<String, TmdbDetailResponse>()
  fetchOrGetDetail(
    mediaType = mediaType,
    tmdbId = tmdbId,
    language = summaryTmdbLang,
    logoLanguage = choices.logoLanguage,
    originalLanguage = originalLanguage,
    summaryLanguage = choices.summaryLanguage,
    titleTmdbLanguage = titleTmdbLang,
    region = region,
    needEnglishFallbackForNonLatinOrig = false,
    detailCache = detailCache,
    newDetails = newDetails,
    semaphore = semaphore,
    tmdbEnabled = true,
    keptRegions = keptRegions,
    keptOverviewLangs = keptOverviewLangs,
  )
  if (newDetails.isNotEmpty()) {
    historyStore.saveDetailCache(
      entries = newDetails,
      nowMs = nowMs,
      languageTag = sig,
      keptRegions = keptRegions,
      keptOverviewLangs = keptOverviewLangs,
    )
    return true
  }
  return false
}

internal suspend fun LiveCatalogBuilder.fetchOrGetDetail(
  mediaType: String,
  tmdbId: Int,
  language: String,
  logoLanguage: String,
  originalLanguage: String? = null,
  summaryLanguage: String = language,
  titleTmdbLanguage: String? = null,
  region: String = "",
  needEnglishFallbackForNonLatinOrig: Boolean = false,
  detailCache: MutableMap<String, TmdbDetailResponse>,
  newDetails: MutableMap<String, TmdbDetailResponse>,
  semaphore: Semaphore,
  tmdbEnabled: Boolean,
  keptRegions: Set<String> = if (region.isNotBlank()) setOf(region.uppercase(Locale.US)) else emptySet(),
  keptOverviewLangs: Set<String> = setOf("en"),
): TmdbDetailResponse? {
  val key = "$mediaType:$tmdbId"
  val cached = synchronized(newDetails) { detailCache[key] }
  if (cached != null && (!tmdbEnabled || hasDetailCreditsImpl(cached, mediaType))) return cached
  if (!tmdbEnabled) return cached
  val rawFetched = semaphore.withPermit {
    tmdbClient.fetchDetails(
      mediaType = mediaType,
      tmdbId = tmdbId,
      language = language,
      logoLanguage = logoLanguage,
      originalLanguage = originalLanguage,
      summaryLanguage = summaryLanguage,
      region = region,
    )
  } ?: return cached

  var resolved = rawFetched
  val origTitle = (resolved.originalTitle ?: resolved.originalName)?.trim()
  val origLang = resolved.originalLanguage?.trim()?.takeIf { it.isNotBlank() }
  val summaryIsEn = language.equals("en-US", ignoreCase = true)
  val needEnForOverview = resolved.overview.isNullOrBlank() && !summaryIsEn
  val needEnForTitle = titleTmdbLanguage.equals("en-US", ignoreCase = true) && !summaryIsEn
  val needEnForNonLatinOrig = needEnglishFallbackForNonLatinOrig &&
    !summaryIsEn &&
    !origTitle.isNullOrBlank() &&
    !isLatinScriptTitle(origTitle) &&
    resolved.resolvedEnglishTitle == null

  if (needEnForOverview || needEnForTitle || needEnForNonLatinOrig) {
    val enBase = semaphore.withPermit { tmdbClient.fetchBaseDetails(mediaType, tmdbId, "en-US") }
    if (enBase != null) {
      val enOv = enBase.overview?.trim()?.takeIf { it.isNotBlank() }
      val enName = (enBase.title ?: enBase.name)?.trim()
      val matchesNonEnglishOrig = !origLang.equals("en", ignoreCase = true) &&
        !origTitle.isNullOrBlank() &&
        !enName.isNullOrBlank() &&
        enName.equals(origTitle, ignoreCase = true)
      val validEnName = if (matchesNonEnglishOrig) {
        null
      } else {
        enName?.takeIf { it.isNotBlank() && isLatinScriptTitle(it) }
      }
      resolved = resolved.copy(
        resolvedEnglishOverview = enOv ?: resolved.resolvedEnglishOverview,
        resolvedEnglishTitle = validEnName ?: resolved.resolvedEnglishTitle,
        resolvedTitle = if (needEnForTitle && validEnName != null) validEnName else resolved.resolvedTitle,
        resolvedTitleLang = if (needEnForTitle && validEnName != null) "en" else resolved.resolvedTitleLang,
      )
    }
  }

  if (titleTmdbLanguage != null &&
    !titleTmdbLanguage.equals("en-US", ignoreCase = true) &&
    !titleTmdbLanguage.equals(language, ignoreCase = true)
  ) {
    val titleBase = semaphore.withPermit { tmdbClient.fetchBaseDetails(mediaType, tmdbId, titleTmdbLanguage) }
    val fetchedTitle = (titleBase?.title ?: titleBase?.name)?.trim()?.takeIf { it.isNotBlank() }
    if (fetchedTitle != null && isLatinScriptTitle(fetchedTitle)) {
      val targetPrimary = titleTmdbLanguage.substringBefore('-').lowercase(Locale.US)
      val sameAsNonTargetOrig = !origLang.isNullOrBlank() &&
        !origLang.equals(targetPrimary, ignoreCase = true) &&
        fetchedTitle.equals(origTitle, ignoreCase = true)
      val actualTag = if (sameAsNonTargetOrig) origLang.lowercase(Locale.US) else targetPrimary
      resolved = resolved.copy(
        resolvedTitle = fetchedTitle,
        resolvedTitleLang = actualTag,
      )
    }
  }

  val pruned = CatalogHistoryStore.pruneDetailForCache(resolved, keptRegions, keptOverviewLangs)
  synchronized(newDetails) {
    detailCache[key] = pruned
    newDetails[key] = pruned
  }
  return pruned
}

internal suspend fun LiveCatalogBuilder.resolveCleanLogos(
  keys: List<String>,
  detailCache: Map<String, TmdbDetailResponse>,
  logoLanguage: String,
  uiLanguage: String,
  semaphore: Semaphore,
): Map<String, String?> = coroutineScope {
  keys.map { key ->
    async {
      val detail = detailCache[key] ?: return@async key to null
      val candidates = pickLogoCandidatesImpl(detail, logoLanguage = logoLanguage, uiLanguage = uiLanguage)
      if (candidates.isEmpty()) return@async key to null
      val won = semaphore.withPermit { clearLogoManager?.checkFirstClean(candidates) }
      key to won
    }
  }.awaitAll().toMap()
}

internal fun LiveCatalogBuilder.materializeItem(
  spec: SelectedSpec,
  detailCache: Map<String, TmdbDetailResponse>,
  cleanLogosByKey: Map<String, String?>,
  region: String,
  language: String,
  choices: SetupLanguageChoices,
  installedPackages: Set<String>,
  dockOrder: List<String>,
  regionPriorities: Map<Int, Int>,
  channelOwnerAppId: String? = null,
): MediaItem? {
  val key = spec.tmdbKey
  val detail = if (key != null) detailCache[key] else null
  val tv = spec.tvRecord

  // §8.13 C / §11.10: If detail isn't resolved yet (TV fallback or channel items 11–20 awaiting
  // PrepQueue enrichment), emit an Own Image or lightweight channel item instead of dropping it.
  if (detail == null) {
    if (tv == null && channelOwnerAppId != null && spec.mediaType != null && spec.tmdbId != null) {
      val disc = spec.discoverItem
      val fallbackTitleText = (disc?.title ?: disc?.name ?: spec.fallbackTitle).trim().ifBlank { return null }
      val origTitleText = disc?.originalTitle?.trim()?.takeIf { it.isNotBlank() }
        ?: disc?.originalName?.trim()?.takeIf { it.isNotBlank() }
      val origLang = (disc?.originalLanguage ?: spec.originalLanguage).orEmpty().trim()
      val resolvedTitle = if (
        choices.titleLanguage.equals(LanguagePreferencesRules.LANG_ORIGINAL, ignoreCase = true) &&
        origTitleText != null &&
        isLatinScriptTitle(origTitleText)
      ) {
        LocalizedText(origTitleText, origLang.ifBlank { "en" })
      } else {
        LocalizedText(fallbackTitleText, choices.summaryLanguage)
      }
      val genreIds = disc?.genreIds.orEmpty()
      return MediaItem(
        id = "${spec.mediaType}_${spec.tmdbId}",
        title = resolvedTitle.text,
        englishTitle = origTitleText,
        originalTitle = origTitleText,
        kind = if (spec.mediaType == "tv") LiveDataRules.KIND_SERIES else LiveDataRules.KIND_MOVIE,
        year = (disc?.releaseDate ?: disc?.firstAirDate)?.take(4).orEmpty(),
        genre = genreTable.resolveGenreString(
          genreIds = genreIds,
          mediaType = spec.mediaType,
          uiLanguage = choices.uiLanguage,
        ),
        genreIds = genreIds,
        dur = "",
        backdropPath = disc?.backdropPath.orEmpty(),
        line = disc?.overview.orEmpty(),
        logoPath = null,
        link = "https://www.themoviedb.org/${spec.mediaType}/${spec.tmdbId}",
        primaryAppId = channelOwnerAppId,
        alsoAppIds = (spec.availableAppIds.ifEmpty { listOf(channelOwnerAppId) }).distinct(),
        tmdbMatched = true,
        tmdbId = spec.tmdbId,
        mediaType = spec.mediaType,
        homeReason = spec.homeReason,
        isLocalOrigin = spec.isLocalOrigin,
        titleLanguageTag = resolvedTitle.languageTag,
        originalTitleLanguageTag = origLang,
        lineLanguageTag = choices.summaryLanguage,
        originalLanguage = origLang,
      )
    }
    val fallbackTv = tv ?: return null
    val owner = channelOwnerAppId ?: fallbackTv.appId ?: return null
    val isVideoOrLive = LiveDataRules.isVideoOrLivePlatform(owner)
    val durationMin = computeDurationMinutes(fallbackTv.durationMillis)
    val remainingMin = computeRemainingMinutes(fallbackTv)
    return MediaItem(
      id = "tv_${fallbackTv.packageName}_${fallbackTv.rowId}",
      title = fallbackTv.title,
      englishTitle = fallbackTv.title,
      originalTitle = fallbackTv.title,
      kind = if (fallbackTv.live) LiveDataRules.KIND_LIVE else LiveDataRules.KIND_VIDEO,
      year = if (isVideoOrLive) {
        fallbackTv.author?.trim()?.takeIf { it.isNotEmpty() }
          ?: extractYearImpl(fallbackTv.releaseDate)?.toString().orEmpty()
      } else {
        extractYearImpl(fallbackTv.releaseDate)?.toString().orEmpty()
      },
      genre = LiveDataRules.normalizeGenreName(fallbackTv.genre.orEmpty(), choices.uiLanguage),
      dur = formatMillisDuration(fallbackTv.durationMillis),
      backdropPath = "",
      line = if (isVideoOrLive) "" else fallbackTv.description,
      logoPath = null,
      link = fallbackTv.intentUri,
      progress = computeProgress(fallbackTv),
      leftText = remainingMin?.let { "$it min left" },
      seasonCount = null,
      durationMinutes = durationMin,
      remainingMinutes = remainingMin,
      live = fallbackTv.live,
      primaryAppId = owner,
      alsoAppIds = listOf(owner),
      tmdbMatched = false,
      tmdbId = null,
      mediaType = null,
      homeReason = spec.homeReason,
      trailerKey = null,
      isLocalOrigin = false,
      ownImageUrl = fallbackTv.imageUrl,
      ownImageCropAspectRatio = fallbackTv.imageAspectRatio,
      titleLanguageTag = "",
      originalTitleLanguageTag = "",
      lineLanguageTag = choices.uiLanguage,
      openAppOnly = isVideoOrLive,
    )
  }

  val mt = spec.mediaType ?: "movie"
  val tmdbId = spec.tmdbId ?: detail.id
  val rawTitle = (detail.title ?: detail.name ?: tv?.title ?: spec.fallbackTitle).trim()
  if (rawTitle.isBlank()) return null

  val origTitle = detail.originalTitle ?: detail.originalName
  val enTitle = resolveEnglishTitleImpl(detail, origTitle, language)
  val resolvedTitle = resolveLocalizedTitleImpl(
    detail = detail,
    titleLanguage = choices.titleLanguage,
    uiLanguage = choices.uiLanguage,
    fallbackTitle = rawTitle,
    tvTitle = tv?.title,
    specFallbackTitle = spec.fallbackTitle,
  )
  val resolvedOriginal = resolveOriginalTitle(
    originalTitle = origTitle,
    originalLanguage = detail.originalLanguage,
    englishTitle = enTitle,
    fallbackTitle = resolvedTitle.text,
    fallbackLanguageTag = resolvedTitle.languageTag,
  )
  val backdropPath = pickTextlessBackdrop(detail).orEmpty()
  if (backdropPath.isBlank() && tv?.imageUrl.isNullOrBlank()) return null

  val installedIds = providerMapRepository.entries
    .filter { it.packageNameForRegion(region) in installedPackages }
    .mapTo(mutableSetOf()) { it.id }

  val mappedDockAppIds = resolveProvidersForItem(
    detail = detail,
    region = region,
    fallbackRegions = providerMapRepository.entries.mapNotNull { it.fallbackRegion }.distinct(),
    dockOrder = dockOrder,
    installedIds = installedIds,
    regionPriorities = regionPriorities,
    seedAppId = channelOwnerAppId ?: spec.preferredAppId ?: tv?.appId,
  )

  val nonAggregators = mappedDockAppIds.filter { providerMapRepository.byId[it]?.aggregator != true }
  val visibleProviders = if (nonAggregators.isNotEmpty()) nonAggregators else mappedDockAppIds
  // §8.3: on a continue frame the app that wrote the record is the main app (aggregators included).
  val recordAppId = tv?.appId?.takeIf {
    LiveDataRules.normalizeReason(spec.homeReason) == LiveDataRules.REASON_WATCH_NEXT
  }
  val primaryAppId = when {
    recordAppId != null -> recordAppId
    !spec.hasProgressOverride && tv?.appId != null && tv.appId in visibleProviders -> tv.appId
    spec.preferredAppId != null && spec.preferredAppId in visibleProviders -> spec.preferredAppId
    else -> visibleProviders.firstOrNull() ?: spec.preferredAppId
  }
  val sortedProviders = if (primaryAppId != null) {
    listOf(primaryAppId) + visibleProviders.filter { it != primaryAppId }
  } else {
    visibleProviders
  }

  val releaseStr = detail.releaseDate ?: detail.firstAirDate
  val year = releaseStr?.take(4).orEmpty()
  val kind = if (mt == "tv") LiveDataRules.KIND_SERIES else LiveDataRules.KIND_MOVIE
  val genreIds = detail.genres.map { it.id }
  val fallbackGenre = detail.genres
    .take(2)
    .joinToString(" · ") { LiveDataRules.normalizeGenreName(it.name, choices.uiLanguage) }
  val genre = genreTable.resolveGenreString(
    genreIds = genreIds,
    mediaType = mt,
    uiLanguage = choices.uiLanguage,
    fallbackGenre = fallbackGenre,
  )
  val runtimeMin = detail.runtime ?: detail.episodeRunTime.firstOrNull()
  val seasons = detail.numberOfSeasons?.takeIf { mt == "tv" && it > 0 }
  val durationMin = runtimeMin?.takeIf { seasons == null && it > 0 }
  val resolvedProgress = if (spec.hasProgressOverride) spec.progressOverride else computeProgress(tv)
  val remainingMin = when {
    spec.hasProgressOverride && resolvedProgress != null && runtimeMin != null && runtimeMin > 0 ->
      max(1, ((1f - resolvedProgress) * runtimeMin).toInt())
    spec.hasProgressOverride -> null
    else -> computeRemainingMinutes(tv)
  }
  val dur = when {
    seasons != null -> "$seasons ${if (seasons == 1) "season" else "seasons"}"
    durationMin != null -> "$durationMin min"
    else -> ""
  }
  val resolvedSummary = resolveLocalizedSummaryImpl(
    detail = detail,
    summaryLanguage = choices.summaryLanguage,
    uiLanguage = choices.uiLanguage,
    fallbackSummary = tv?.description.orEmpty(),
  )

  val isLocal = isLocalOriginDetail(detail, region)

  val regionWatchLink = detail.watchProviders?.results?.get(region)?.link
    ?: detail.watchProviders?.results?.values?.firstOrNull()?.link
    ?: "https://www.themoviedb.org/$mt/$tmdbId"

  val trailerKey = pickTrailerKeyImpl(
    videos = detail.videos?.results.orEmpty(),
    summaryLanguage = choices.summaryLanguage,
    originalLanguage = detail.originalLanguage,
  )

  val effectiveLink = if (tv != null &&
    tv.intentUri.isNotBlank() &&
    (!spec.hasProgressOverride || tv.appId == primaryAppId)
  ) {
    tv.intentUri
  } else {
    regionWatchLink
  }

  return MediaItem(
    id = "${mt}_$tmdbId",
    title = resolvedTitle.text,
    englishTitle = enTitle,
    originalTitle = origTitle,
    kind = kind,
    year = year,
    genre = genre,
    genreIds = genreIds,
    dur = dur,
    backdropPath = backdropPath,
    posterPath = pickPreferredPoster(detail),
    line = resolvedSummary.text,
    logoPath = cleanLogosByKey["$mt:$tmdbId"],
    link = effectiveLink,
    progress = resolvedProgress,
    leftText = remainingMin?.let { "$it min left" },
    seasonCount = seasons,
    durationMinutes = durationMin,
    remainingMinutes = remainingMin,
    nextSeason = spec.nextSeason,
    nextEpisode = spec.nextEpisode,
    live = tv?.live ?: false,
    primaryAppId = primaryAppId,
    alsoAppIds = sortedProviders,
    tmdbMatched = true,
    tmdbId = tmdbId,
    mediaType = mt,
    homeReason = spec.homeReason,
    trailerKey = trailerKey,
    isLocalOrigin = isLocal,
    ownImageUrl = tv?.imageUrl,
    ownImageCropAspectRatio = tv?.imageAspectRatio,
    titleLanguageTag = resolvedTitle.languageTag,
    originalTitleLanguageTag = resolvedOriginal.languageTag,
    lineLanguageTag = resolvedSummary.languageTag,
    originalLanguage = detail.originalLanguage.orEmpty(),
    directors = extractDirectorsOrCreatorsImpl(detail, mt),
    cast = extractTopCastImpl(detail),
  )
}

/**
 * Materializes a [LiveBuildOutput] from whatever specs in [session] have their details resolved so far.
 */
internal suspend fun LiveCatalogBuilder.materializeStagedOutput(
  session: LiveCatalogBuilder.StagedCatalogSession,
  nowSpecsLimit: Int = session.nowSelectedSpecs.size,
  channelItemLimitPerApp: Int = LiveDataRules.CHANNEL_TARGET_COUNT,
  recordSeenHistory: Boolean = false,
): LiveBuildOutput {
  val detailSnap = synchronized(session.newDetails) { session.detailCache.toMap() }
  val logosSnap = synchronized(session.cleanLogosByKey) { session.cleanLogosByKey.toMap() }

  val itemsById = linkedMapOf<String, MediaItem>()
  val materializedNowItems = mutableListOf<MediaItem>()

  session.nowSelectedSpecs.take(nowSpecsLimit).forEach { spec ->
    val key = spec.tmdbKey
    if (key != null && !detailSnap.containsKey(key)) return@forEach
    val item = materializeItem(
      spec = spec,
      detailCache = detailSnap,
      cleanLogosByKey = logosSnap,
      region = session.region,
      language = session.summaryTmdbLanguage,
      choices = session.choices,
      installedPackages = session.installedPackages,
      dockOrder = session.dockAppOrder,
      regionPriorities = session.regionPriorities,
    )
    if (item != null) {
      val existing = itemsById.putIfAbsent(item.id, item)
      materializedNowItems += existing ?: item
    }
  }

  val matchedTvTitlesByKey = mutableMapOf<String, MutableSet<String>>()
  (session.matchedWatchNext + session.matchedTvByApp.values.flatten()).forEach { rec ->
    if (rec.mediaType != null && rec.tmdbId != null) {
      val k = "${rec.mediaType}:${rec.tmdbId}"
      val set = matchedTvTitlesByKey.getOrPut(k) { mutableSetOf() }
      listOfNotNull(rec.record.title, rec.matchedTitle).forEach { t ->
        val n = normalizeTitleImpl(t)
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
        val n = normalizeTitleImpl(t)
        if (n.isNotBlank()) titlesForItem += n
      }
      val detailKey = "${item.mediaType ?: "movie"}:${item.tmdbId}"
      detailSnap[detailKey]?.let { d ->
        listOfNotNull(
          d.title,
          d.name,
          d.originalTitle,
          d.originalName,
          d.resolvedEnglishTitle,
          d.resolvedTitle,
        ).forEach { t ->
          val n = normalizeTitleImpl(t)
          if (n.isNotBlank()) titlesForItem += n
        }
      }
      matchedTvTitlesByKey[detailKey]?.let { titlesForItem += it }
      extraMatchedTitles += titlesForItem
      localizedTitlesByMatchedId[item.id] = titlesForItem
    }
  }

  val nowRawItems = deduplicateNowItemsImpl(
    items = materializedNowItems,
    additionalMatchedTitles = extraMatchedTitles,
    localizedTitlesByMatchedId = localizedTitlesByMatchedId,
  )
  val nowIds = arrangeNowOrderImpl(nowRawItems).map { it.id }

  val appsList = mutableListOf<AppEntry>()
  val stats = mutableListOf<PlatformPoolStats>()
  session.activeEntries.forEach { entry ->
    val channelSpecs = session.channelSpecsByApp[entry.id].orEmpty().take(channelItemLimitPerApp)
    val channelItemIds = mutableListOf<String>()
    val channelItemCategories = linkedMapOf<String, String>()
    channelSpecs.forEach { spec ->
      val item = materializeItem(
        spec = spec,
        detailCache = detailSnap,
        cleanLogosByKey = logosSnap,
        region = session.region,
        language = session.summaryTmdbLanguage,
        choices = session.choices,
        installedPackages = session.installedPackages,
        dockOrder = session.dockAppOrder,
        regionPriorities = session.regionPriorities,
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
        val detail = spec.tmdbKey?.let { detailSnap[it] }
        channelItemCategories[item.id] = resolveChannelItemCategory(
          specReason = spec.homeReason,
          detail = detail,
          region = session.region,
          entry = entry,
        )
      }
    }

    val pkg = entry.packageNameForRegion(session.region)
    val installed = pkg in session.installedPackages
    val prio = entry.listingPriority(session.regionPriorities) ?: Int.MAX_VALUE
    val pools = session.platformPools[entry.id]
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
      tvFreshCount = session.tvData.freshChannelProgramsByAppId[entry.id]?.size ?: 0,
      channelCount = channelItemIds.size,
    )
  }

  if (recordSeenHistory) {
    val seenTodayKeys = nowIds.mapNotNull { id ->
      val item = itemsById[id] ?: return@mapNotNull null
      if (item.mediaType != null && item.tmdbId != null) "${item.mediaType}:${item.tmdbId}" else null
    }
    if (seenTodayKeys.isNotEmpty()) {
      historyStore.recordNowSeen(seenTodayKeys, session.todayEpochDay)
    }
  }

  val catalog = LiveCatalog(
    generatedAtEpochMs = session.nowMs,
    region = session.region,
    languageTag = session.language,
    languageSignature = session.catalogSignature,
    apps = appsList,
    items = itemsById.values.toList(),
    homeItemIds = nowIds,
    regionProviderPriorities = session.regionPriorities,
    tmdbEnabled = session.tmdbEnabled,
    lastError = null,
  )

  val suggestedCount = nowIds.count { id ->
    LiveDataRules.normalizeReason(itemsById[id]?.homeReason) == LiveDataRules.REASON_SUGGESTED
  }

  return LiveBuildOutput(
    catalog = catalog,
    stats = stats,
    staleTvPackages = session.tvData.stalePackages,
    watchNextCount = session.tvData.watchNext.size,
    traktPlaybackCount = if (session.traktData.connected) session.traktData.playback.size else 0,
    traktWatchedCount = if (session.traktData.connected) {
      session.traktData.watchedMovies.size + session.traktData.watchedShows.size
    } else {
      0
    },
    traktRecsCount = if (session.traktData.connected) session.traktData.recommendations.size else 0,
    suggestedCount = suggestedCount,
  )
}

internal fun LiveCatalogBuilder.resolveProvidersForItem(
  detail: TmdbDetailResponse,
  region: String,
  @Suppress("UNUSED_PARAMETER") fallbackRegions: List<String>,
  dockOrder: List<String>,
  installedIds: Set<String>,
  regionPriorities: Map<Int, Int>,
  seedAppId: String?,
): List<String> = resolveProvidersForWatchSection(
  watchProviders = detail.watchProviders,
  region = region,
  dockOrder = dockOrder,
  installedIds = installedIds,
  regionPriorities = regionPriorities,
  seedAppId = seedAppId,
  excludeAggregators = false,
)

internal fun LiveCatalogBuilder.resolveProvidersForWatchSection(
  watchProviders: TmdbWatchProvidersSection?,
  region: String,
  dockOrder: List<String>,
  installedIds: Set<String>,
  regionPriorities: Map<Int, Int>,
  seedAppId: String? = null,
  excludeAggregators: Boolean = true,
): List<String> {
  val regionMap = watchProviders?.results.orEmpty()
  val allowedAppIds = dockOrder.toSet() + installedIds
  val mapped = mutableListOf<String>()

  regionMap[region]?.let { countryBlock ->
    matchCountryWatchProviders(countryBlock, providerMapRepository.entries)
      .filter { (!excludeAggregators || !it.aggregator) && it.id in allowedAppIds }
      .forEach { mapped += it.id }
  }

  providerMapRepository.entries.forEach { entry ->
    if (entry.id in mapped || entry.id !in allowedAppIds) return@forEach
    if (excludeAggregators && entry.aggregator) return@forEach
    val fb = entry.fallbackRegion?.takeIf { it.isNotBlank() } ?: return@forEach
    if (entry.tmdbProviderIds.isEmpty() && entry.listingFallbackIds.isEmpty()) return@forEach
    if (entry.matchesCountryWatchProviders(regionMap[fb])) {
      mapped += entry.id
    }
  }

  if (!seedAppId.isNullOrBlank() && seedAppId in allowedAppIds) {
    val isAgg = providerMapRepository.byId[seedAppId]?.aggregator == true
    if (!excludeAggregators || !isAgg) {
      mapped += seedAppId
    }
  }

  return rankDockProviders(mapped.distinct(), dockOrder, installedIds, regionPriorities)
}

internal fun LiveCatalogBuilder.resolveRegionDockProvidersForTrending(
  detail: TmdbDetailResponse,
  region: String,
  dockOrder: List<String>,
  installedIds: Set<String>,
  regionPriorities: Map<Int, Int>,
  includeFallbackRegions: Boolean = false,
): List<String> {
  val results = detail.watchProviders?.results.orEmpty()
  val dockSet = dockOrder.toSet()
  val mapped = mutableListOf<String>()

  results[region]?.let { countryBlock ->
    matchCountryWatchProviders(countryBlock, providerMapRepository.entries)
      .filter { !it.aggregator && it.id in dockSet }
      .forEach { mapped += it.id }
  }

  if (includeFallbackRegions) {
    dockOrder.forEach { appId ->
      if (appId in mapped) return@forEach
      val entry = providerMapRepository.byId[appId] ?: return@forEach
      val fb = entry.fallbackRegion?.takeIf { it.isNotBlank() } ?: return@forEach
      if (entry.aggregator || (entry.tmdbProviderIds.isEmpty() && entry.listingFallbackIds.isEmpty())) return@forEach
      if (entry.matchesCountryWatchProviders(results[fb])) {
        mapped += appId
      }
    }
  }

  if (mapped.isEmpty()) return emptyList()
  return rankDockProviders(mapped.distinct(), dockOrder, installedIds, regionPriorities)
}

/**
 * §11.2 Matches a single TMDB country `watch/providers` block against [entries].
 * `tmdbProviderIds` match any streaming monetization (`flatrate`, `free`, `ads`), while
 * `listingFallbackIds` match **only** under `flatrate` (never `buy`/`rent`, `free`, or `ads`).
 */
internal fun matchCountryWatchProviders(
  countryBlock: TmdbCountryWatchProviders?,
  entries: Iterable<ProviderMapEntry>,
): List<ProviderMapEntry> {
  if (countryBlock == null) return emptyList()
  val flatrateIds = countryBlock.flatrate.mapTo(hashSetOf()) { it.providerId }
  val streamIds = buildSet(flatrateIds.size + countryBlock.free.size + countryBlock.ads.size) {
    addAll(flatrateIds)
    countryBlock.free.forEach { add(it.providerId) }
    countryBlock.ads.forEach { add(it.providerId) }
  }
  if (streamIds.isEmpty()) return emptyList()
  return entries.filter { entry ->
    entry.tmdbProviderIds.any { it in streamIds } ||
      entry.listingFallbackIds.any { it in flatrateIds }
  }
}

internal fun ProviderMapEntry.matchesCountryWatchProviders(
  countryBlock: TmdbCountryWatchProviders?,
): Boolean {
  if (countryBlock == null) return false
  val flatrateIds = countryBlock.flatrate.mapTo(hashSetOf()) { it.providerId }
  if (listingFallbackIds.any { it in flatrateIds }) return true
  if (tmdbProviderIds.isEmpty()) return false
  val streamIds = buildSet(flatrateIds.size + countryBlock.free.size + countryBlock.ads.size) {
    addAll(flatrateIds)
    countryBlock.free.forEach { add(it.providerId) }
    countryBlock.ads.forEach { add(it.providerId) }
  }
  return tmdbProviderIds.any { it in streamIds }
}

internal fun LiveCatalogBuilder.rankDockProviders(
  appIds: List<String>,
  dockOrder: List<String>,
  installedIds: Set<String>,
  regionPriorities: Map<Int, Int>,
): List<String> {
  val dockIndex = dockOrder.withIndex().associate { it.value to it.index }
  return appIds.sortedWith(
    compareBy<String> { if (it in installedIds) 0 else 1 }
      .thenBy { dockIndex[it] ?: Int.MAX_VALUE }
      .thenBy { id ->
        providerMapRepository.byId[id]?.listingPriority(regionPriorities)
          ?: Int.MAX_VALUE
      },
  )
}

internal fun isLocalOriginDetail(detail: TmdbDetailResponse, region: String): Boolean {
  return region in detail.originCountry ||
    detail.productionCountries.any { it.iso31661.equals(region, ignoreCase = true) } ||
    (region.equals("TR", ignoreCase = true) && detail.originalLanguage.equals("tr", ignoreCase = true))
}

internal fun hasTextlessHorizontalBackdrop(detail: TmdbDetailResponse): Boolean {
  return detail.images?.backdrops.orEmpty().any {
    it.filePath.isNotBlank() &&
      it.aspectRatio > LiveDataRules.BACKDROP_MIN_ASPECT_RATIO &&
      it.iso6391.isNullOrBlank()
  }
}

internal fun pickTextlessBackdrop(detail: TmdbDetailResponse): String? {
  val pool = detail.images?.backdrops.orEmpty()
    .filter { it.filePath.isNotBlank() && it.aspectRatio > LiveDataRules.BACKDROP_MIN_ASPECT_RATIO }
  val textless = pool
    .filter { it.iso6391.isNullOrBlank() }
    .maxWithOrNull(compareBy<TmdbImageAsset> { it.voteAverage }.thenBy { it.width })
  if (textless != null) return textless.filePath
  val wide = pool.maxWithOrNull(compareBy<TmdbImageAsset> { it.voteAverage }.thenBy { it.width })
  return wide?.filePath ?: detail.backdropPath
}

internal fun pickPreferredPoster(detail: TmdbDetailResponse): String? {
  val pool = detail.images?.posters.orEmpty()
  return SetupReadinessRules.pickTextlessPoster(pool)
    ?: detail.posterPath?.takeIf { it.isNotBlank() }
}

internal fun mergeProviderPriorities(
  movies: Map<Int, Int>,
  tv: Map<Int, Int>,
): Map<Int, Int> {
  val out = movies.toMutableMap()
  tv.forEach { (id, prio) ->
    val prev = out[id]
    if (prev == null || prio < prev) out[id] = prio
  }
  return out
}

internal fun computeProgress(tv: TvProgramRecord?): Float? {
  if (tv == null || !tv.isWatchNext || tv.durationMillis <= 0L || tv.lastPlaybackPositionMillis <= 0L) {
    return null
  }
  return (tv.lastPlaybackPositionMillis.toFloat() / tv.durationMillis.toFloat()).coerceIn(0.01f, 0.99f)
}

internal fun computeRemainingMinutes(tv: TvProgramRecord?): Int? {
  if (tv == null || !tv.isWatchNext) return null
  if (tv.durationMillis > 0L && tv.lastPlaybackPositionMillis > 0L) {
    return max(1L, (tv.durationMillis - tv.lastPlaybackPositionMillis) / 60_000L).toInt()
  }
  return null
}

internal fun computeDurationMinutes(ms: Long): Int? {
  if (ms <= 0L) return null
  return max(1L, ms / 60_000L).toInt()
}

internal fun formatMillisDuration(ms: Long): String {
  val min = computeDurationMinutes(ms) ?: return ""
  return "$min min"
}

internal fun detailLanguageSignatureImpl(choices: SetupLanguageChoices): String {
  val summaryCode = normalizeTrailerLanguageCodeImpl(choices.summaryLanguage) ?: "en"
  return "${choices.uiLanguage}|${choices.titleLanguage}|${choices.logoLanguage}|${choices.summaryLanguage}|ivl=$summaryCode,en,null"
}

internal fun normalizeTrailerLanguageCodeImpl(language: String?): String? {
  val clean = language?.trim().orEmpty()
  if (clean.isEmpty() || clean.equals("original", ignoreCase = true)) return null
  if (clean.equals("global", ignoreCase = true)) return "en"
  return clean.substringBefore('-').substringBefore('_').lowercase(Locale.US).takeIf { it.isNotBlank() }
}

internal fun pickTrailerKeyImpl(
  videos: List<TmdbVideoDto>,
  summaryLanguage: String,
  originalLanguage: String?,
): String? {
  val summaryCode = normalizeTrailerLanguageCodeImpl(summaryLanguage)
  val origCode = normalizeTrailerLanguageCodeImpl(originalLanguage)
  val candidates = videos.filter {
    it.site.equals("YouTube", ignoreCase = true) &&
      it.key.isNotBlank() &&
      (it.type.equals("Trailer", ignoreCase = true) || it.type.equals("Teaser", ignoreCase = true))
  }
  if (candidates.isEmpty()) return null
  return candidates
    .sortedWith(
      compareBy<TmdbVideoDto> { video ->
        val vLang = video.iso6391?.trim()?.lowercase(Locale.US)
        when {
          summaryCode != null && vLang == summaryCode -> 0
          origCode != null && vLang == origCode -> 1
          vLang == "en" -> 2
          else -> 3
        }
      }.thenBy { video ->
        when {
          video.type.equals("Trailer", ignoreCase = true) && video.official -> 0
          video.type.equals("Trailer", ignoreCase = true) -> 1
          video.type.equals("Teaser", ignoreCase = true) && video.official -> 2
          else -> 3
        }
      },
    )
    .firstOrNull()
    ?.key
}

internal fun catalogSignatureImpl(
  choices: SetupLanguageChoices,
  hasTvListingsPermission: Boolean,
): String = "${detailLanguageSignatureImpl(choices)}|perm=${if (hasTvListingsPermission) 1 else 0}"

internal fun resolveEnglishTitleFromDetailImpl(detail: TmdbDetailResponse): String? {
  val enEntries = detail.translations?.translations.orEmpty()
    .filter { it.iso6391.equals("en", ignoreCase = true) }
  val ordered = enEntries.sortedBy { if (it.iso31661.equals("US", ignoreCase = true)) 0 else 1 }
  for (entry in ordered) {
    val candidate = entry.data.title?.trim()?.takeIf { it.isNotBlank() }
      ?: entry.data.name?.trim()?.takeIf { it.isNotBlank() }
    if (candidate != null && isLatinScriptTitle(candidate)) {
      return candidate
    }
  }
  val cachedEn = detail.resolvedEnglishTitle?.trim()?.takeIf { it.isNotBlank() && isLatinScriptTitle(it) }
  if (cachedEn != null) return cachedEn
  val orig = (detail.originalTitle ?: detail.originalName)?.trim()
  if (detail.originalLanguage.equals("en", ignoreCase = true) && !orig.isNullOrBlank() && isLatinScriptTitle(orig)) {
    return orig
  }
  return null
}

internal fun resolveEnglishTitleImpl(
  detail: TmdbDetailResponse,
  originalTitle: String?,
  language: String = "tr-TR",
): String? {
  resolveEnglishTitleFromDetailImpl(detail)?.let { return it }
  if (language.equals("en-US", ignoreCase = true) || detail.summaryLang.equals("en", ignoreCase = true)) {
    val origTrim = originalTitle?.trim()
    val enName = (detail.title ?: detail.name)?.trim()?.takeIf { it.isNotBlank() && isLatinScriptTitle(it) }
    val isSameAsNonEnglishOrig = !detail.originalLanguage.equals("en", ignoreCase = true) &&
      !origTrim.isNullOrBlank() &&
      enName.equals(origTrim, ignoreCase = true)
    if (enName != null && !isSameAsNonEnglishOrig) return enName
  }
  val orig = originalTitle?.trim()
  if (detail.originalLanguage.equals("en", ignoreCase = true) && !orig.isNullOrBlank() && isLatinScriptTitle(orig)) {
    return orig
  }
  return null
}

internal fun findTranslationTitleImpl(detail: TmdbDetailResponse, langPrimary: String): String? {
  val entries = detail.translations?.translations.orEmpty()
    .filter { it.iso6391.equals(langPrimary, ignoreCase = true) }
  val ordered = if (langPrimary.equals("en", ignoreCase = true)) {
    entries.sortedBy { if (it.iso31661.equals("US", ignoreCase = true)) 0 else 1 }
  } else {
    entries
  }
  for (entry in ordered) {
    val candidate = entry.data.title?.trim()?.takeIf { it.isNotBlank() }
      ?: entry.data.name?.trim()?.takeIf { it.isNotBlank() }
    if (candidate != null && isLatinScriptTitle(candidate)) {
      return candidate
    }
  }
  return null
}

internal fun findTranslationOverviewImpl(detail: TmdbDetailResponse, langPrimary: String): String? {
  val entries = detail.translations?.translations.orEmpty()
    .filter { it.iso6391.equals(langPrimary, ignoreCase = true) }
  val ordered = if (langPrimary.equals("en", ignoreCase = true)) {
    entries.sortedBy { if (it.iso31661.equals("US", ignoreCase = true)) 0 else 1 }
  } else {
    entries
  }
  for (entry in ordered) {
    val candidate = entry.data.overview?.trim()?.takeIf { it.isNotBlank() }
    if (candidate != null) return candidate
  }
  return null
}

internal fun resolveLocalizedTitleImpl(
  detail: TmdbDetailResponse,
  titleLanguage: String,
  uiLanguage: String,
  fallbackTitle: String = "",
  tvTitle: String? = null,
  specFallbackTitle: String = "",
): LocalizedText {
  val orig = (detail.originalTitle ?: detail.originalName)?.trim()
  val origLang = detail.originalLanguage?.trim()?.takeIf { it.isNotBlank() }
  val uiPrimary = uiLanguage.substringBefore('-').lowercase(Locale.US)
  val enTitle = resolveEnglishTitleImpl(
    detail = detail,
    originalTitle = orig,
    language = if (uiPrimary == "en") "en-US" else uiLanguage,
  )

  fun fallbackToEnglishOrUi(): LocalizedText {
    if (!enTitle.isNullOrBlank() && isLatinScriptTitle(enTitle)) {
      return LocalizedText(enTitle, "en")
    }
    val uiTrans = uiPrimary.takeIf { it.isNotBlank() }?.let { findTranslationTitleImpl(detail, it) }
    if (!uiTrans.isNullOrBlank()) {
      return LocalizedText(uiTrans, uiPrimary)
    }
    if (!orig.isNullOrBlank() && isLatinScriptTitle(orig)) {
      return LocalizedText(orig, origLang ?: "en")
    }
    val raw = (detail.title ?: detail.name)?.trim()
    if (!raw.isNullOrBlank() && isLatinScriptTitle(raw)) {
      val tag = when {
        origLang.equals(uiPrimary, ignoreCase = true) -> uiPrimary
        !origLang.isNullOrBlank() && raw.equals(orig, ignoreCase = true) -> origLang
        else -> "en"
      }
      return LocalizedText(raw, tag)
    }
    val tvClean = tvTitle?.trim()
    if (!tvClean.isNullOrBlank() && isLatinScriptTitle(tvClean)) {
      return LocalizedText(tvClean, uiPrimary.ifBlank { "en" })
    }
    val specClean = specFallbackTitle.trim()
    if (specClean.isNotBlank() && isLatinScriptTitle(specClean)) {
      return LocalizedText(specClean, uiPrimary.ifBlank { "en" })
    }
    val fb = fallbackTitle.trim().ifBlank { raw ?: orig.orEmpty() }
    val fbTag = if (!origLang.isNullOrBlank() && fb.equals(orig, ignoreCase = true)) origLang else "en"
    return LocalizedText(fb, fbTag)
  }

  return when (titleLanguage.lowercase(Locale.US)) {
    LanguagePreferencesRules.LANG_ORIGINAL -> {
      if (!orig.isNullOrBlank() && isLatinScriptTitle(orig)) {
        LocalizedText(orig, origLang ?: "en")
      } else {
        fallbackToEnglishOrUi()
      }
    }
    LanguagePreferencesRules.LANG_GLOBAL -> {
      if (!enTitle.isNullOrBlank() && isLatinScriptTitle(enTitle)) {
        LocalizedText(enTitle, "en")
      } else if (!orig.isNullOrBlank() && isLatinScriptTitle(orig)) {
        LocalizedText(orig, origLang ?: "en")
      } else {
        fallbackToEnglishOrUi()
      }
    }
    else -> {
      val targetPrimary = titleLanguage.substringBefore('-').lowercase(Locale.US)
      val fromResolved = detail.resolvedTitle?.trim()?.takeIf {
        it.isNotBlank() &&
          detail.resolvedTitleLang.equals(targetPrimary, ignoreCase = true) &&
          isLatinScriptTitle(it)
      }
      val baseSummaryLang = detail.summaryLang ?: uiPrimary
      val fromBaseCall = if (baseSummaryLang.equals(targetPrimary, ignoreCase = true)) {
        val baseName = (detail.title ?: detail.name)?.trim()
        val untranslatedNonTarget = !origLang.isNullOrBlank() &&
          !origLang.equals(targetPrimary, ignoreCase = true) &&
          baseName.equals(orig, ignoreCase = true)
        baseName?.takeIf { !untranslatedNonTarget && it.isNotBlank() && isLatinScriptTitle(it) }
      } else {
        null
      }
      val fromTranslations = findTranslationTitleImpl(detail, targetPrimary)
      val fromOrig = if (origLang.equals(targetPrimary, ignoreCase = true) && !orig.isNullOrBlank() && isLatinScriptTitle(orig)) {
        orig
      } else {
        null
      }
      val chosen = fromResolved ?: fromBaseCall ?: fromTranslations ?: fromOrig
      if (chosen != null) {
        LocalizedText(chosen, targetPrimary)
      } else {
        fallbackToEnglishOrUi()
      }
    }
  }
}

internal fun resolveLocalizedSummaryImpl(
  detail: TmdbDetailResponse,
  summaryLanguage: String,
  uiLanguage: String,
  fallbackSummary: String = "",
): LocalizedText {
  val uiPrimary = uiLanguage.substringBefore('-').lowercase(Locale.US)
  val basePrimary = detail.summaryLang?.lowercase(Locale.US) ?: uiPrimary
  val targetPrimary = if (summaryLanguage.equals(LanguagePreferencesRules.LANG_GLOBAL, ignoreCase = true)) {
    "en"
  } else {
    summaryLanguage.substringBefore('-').lowercase(Locale.US)
  }

  val targetOverview = when {
    basePrimary == targetPrimary && !detail.overview.isNullOrBlank() -> detail.overview.trim()
    else -> findTranslationOverviewImpl(detail, targetPrimary)
  }
  if (!targetOverview.isNullOrBlank()) {
    return LocalizedText(targetOverview, targetPrimary)
  }

  // Documented fallback to English overview
  val enOverview = when {
    basePrimary == "en" && !detail.overview.isNullOrBlank() -> detail.overview.trim()
    else -> detail.resolvedEnglishOverview?.trim()?.takeIf { it.isNotBlank() }
      ?: findTranslationOverviewImpl(detail, "en")
  }
  if (!enOverview.isNullOrBlank()) {
    return LocalizedText(enOverview, "en")
  }

  val anyOverview = detail.overview?.trim()?.takeIf { it.isNotBlank() }
    ?: detail.tagline?.trim()?.takeIf { it.isNotBlank() }
  if (!anyOverview.isNullOrBlank()) {
    return LocalizedText(anyOverview, basePrimary.ifBlank { "en" })
  }
  return LocalizedText(fallbackSummary.trim(), uiPrimary.ifBlank { "en" })
}

internal fun pickLogoCandidatesImpl(
  detail: TmdbDetailResponse,
  logoLanguage: String,
  uiLanguage: String,
): List<String> {
  val uiCode = uiLanguage.substringBefore('-').lowercase(Locale.US)
  val desiredCode = when (logoLanguage.lowercase(Locale.US)) {
    LanguagePreferencesRules.LANG_GLOBAL -> "en"
    LanguagePreferencesRules.LANG_ORIGINAL -> {
      val origLang = detail.originalLanguage?.substringBefore('-')?.lowercase(Locale.US)
      if (!origLang.isNullOrBlank() && isLatinScriptLanguage(origLang)) origLang else "en"
    }
    else -> logoLanguage.substringBefore('-').lowercase(Locale.US)
  }
  val requireLatinLogo = isLatinScriptLanguage(uiCode) || isLatinScriptLanguage(desiredCode)
  return detail.images?.logos
    .orEmpty()
    .filter { logo ->
      logo.filePath.isNotBlank() &&
        !logo.filePath.endsWith(".svg", ignoreCase = true) &&
        logo.aspectRatio >= LiveDataRules.CLEARLOGO_MIN_ASPECT_RATIO &&
        (!requireLatinLogo || isAllowedLatinLogoLanguageImpl(logo.iso6391, desiredCode))
    }
    .sortedWith(
      compareBy<TmdbImageAsset> { logo ->
        when (logo.iso6391?.lowercase(Locale.US)) {
          desiredCode -> 0
          "en" -> 1
          null, "" -> 2
          else -> 3
        }
      }.thenByDescending { it.voteAverage }.thenByDescending { it.width },
    )
    .take(4)
    .map { it.filePath }
}

private fun isAllowedLatinLogoLanguageImpl(iso6391: String?, langCode: String): Boolean {
  val normalized = iso6391?.trim()?.lowercase(Locale.US)
  if (normalized.isNullOrEmpty()) return true
  return normalized == langCode || normalized == "en"
}
