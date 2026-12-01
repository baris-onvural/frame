package app.frame.launcher.data.live

import app.frame.launcher.data.SetupLanguageChoices
import app.frame.launcher.data.model.MediaItem
import app.frame.launcher.data.model.ProviderMapEntry
import app.frame.launcher.data.tmdb.TmdbDetailResponse
import app.frame.launcher.domain.rules.LiveDataRules
import app.frame.launcher.domain.rules.TasteCandidate
import app.frame.launcher.domain.rules.TasteFeatureType
import app.frame.launcher.domain.rules.TasteProfile
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.Locale

internal fun buildAllChannelSpecs(
  activeEntries: List<ProviderMapEntry>,
  resolvedContinue: List<ContinueWatchCandidate>,
  matchedTvByApp: Map<String, List<LiveCatalogBuilder.MatchedTvRecord>>,
  rawPools: Map<String, RawPlatformPool>,
  platformPools: Map<String, PlatformCandidatePools>,
  nowHeadKeys: Set<String>,
  tasteAffinities: Map<TasteFeatureType, Map<String, Double>> = emptyMap(),
  detailCache: Map<String, TmdbDetailResponse> = emptyMap(),
  seasonConfirmDetails: Map<String, TmdbDetailResponse> = emptyMap(),
): Map<String, List<SelectedSpec>> {
  val forcedOwnerByKey = linkedMapOf<String, String>()
  activeEntries.forEach { entry ->
    rawPools[entry.id]?.ownProductionKeys?.forEach { key ->
      forcedOwnerByKey.putIfAbsent(key, entry.id)
    }
    val pools = platformPools[entry.id]
    (pools?.newItems.orEmpty() + pools?.popularItems.orEmpty()).forEach { cand ->
      if (!forcedOwnerByKey.containsKey(cand.key)) {
        val detail = detailCache[cand.key] ?: seasonConfirmDetails[cand.key]
        if (detail != null && isOwnProductionDetailImpl(detail, entry)) {
          forcedOwnerByKey[cand.key] = entry.id
        }
      }
    }
  }

  val claimedKeys = mutableSetOf<String>()
  val result = linkedMapOf<String, List<SelectedSpec>>()
  activeEntries.forEach { entry ->
    result[entry.id] = selectChannelSpecs(
      appId = entry.id,
      continueItems = resolvedContinue.filter { cont ->
        entry.id == (cont.preferredAppId ?: cont.tvRecord?.appId) || entry.id in cont.availableAppIds
      },
      tvFresh = matchedTvByApp[entry.id].orEmpty(),
      pools = platformPools[entry.id],
      nowHeadKeys = nowHeadKeys,
      claimedKeys = claimedKeys,
      forcedOwnerByKey = forcedOwnerByKey,
      tasteAffinities = tasteAffinities,
      detailCache = detailCache,
    )
  }
  return result
}

internal fun selectChannelSpecs(
  appId: String,
  continueItems: List<ContinueWatchCandidate>,
  tvFresh: List<LiveCatalogBuilder.MatchedTvRecord>,
  pools: PlatformCandidatePools?,
  nowHeadKeys: Set<String>,
  claimedKeys: MutableSet<String>? = null,
  forcedOwnerByKey: Map<String, String> = emptyMap(),
  tasteAffinities: Map<TasteFeatureType, Map<String, Double>> = emptyMap(),
  detailCache: Map<String, TmdbDetailResponse> = emptyMap(),
): List<SelectedSpec> {
  val result = mutableListOf<SelectedSpec>()
  val seen = mutableSetOf<String>()

  fun tryAdd(spec: SelectedSpec, isContinue: Boolean = false): Boolean {
    if (result.size >= LiveDataRules.CHANNEL_TARGET_COUNT) return false
    val tmdbKey = spec.tmdbKey
    if (tmdbKey != null) {
      if (claimedKeys != null && tmdbKey in claimedKeys) return false
      if (!isContinue) {
        val forcedOwner = forcedOwnerByKey[tmdbKey]
        if (forcedOwner != null && forcedOwner != appId) return false
      }
    }
    val key = tmdbKey ?: "tv:${spec.tvRecord?.packageName}:${spec.tvRecord?.rowId}"
    if (!seen.add(key)) return false
    if (tmdbKey != null) claimedKeys?.add(tmdbKey)
    result += spec
    return true
  }

  // 1. Continue watching (Watch Next merged with Trakt)
  continueItems.forEach { cont ->
    tryAdd(
      SelectedSpec(
        mediaType = cont.mediaType,
        tmdbId = cont.tmdbId,
        tvRecord = cont.tvRecord,
        preferredAppId = appId,
        homeReason = if (cont.tvRecord?.live == true) LiveDataRules.REASON_LIVE else LiveDataRules.REASON_WATCH_NEXT,
        isLocalOrigin = cont.isLocalOrigin,
        fallbackTitle = cont.fallbackTitle,
        originalLanguage = cont.originalLanguage,
        progressOverride = cont.progressOverride,
        hasProgressOverride = cont.hasProgressOverride,
        nextSeason = cont.nextSeason,
        nextEpisode = cont.nextEpisode,
        availableAppIds = cont.availableAppIds,
      ),
      isContinue = true,
    )
  }

  // 2. Fresh TV listing (excluding the first 5 items of Now) — capped at 4 for TMDB apps.
  // §11.5: For TMDB-backed streaming platforms, skip TV records that still fail TMDB matching
  // after fallback queries so the channel stays language-consistent and fills to 20 from TMDB pools.
  val isNonContentExempt = LiveDataRules.isNonContentExempt(appId)
  val requireTmdbMatch = !isNonContentExempt && pools != null
  val appListCap = if (isNonContentExempt) {
    LiveDataRules.CHANNEL_TARGET_COUNT
  } else {
    LiveDataRules.CHANNEL_APP_LIST_MAX
  }
  tvFresh
    .filter { tv ->
      normalizeTitleImpl(tv.record.title) !in nowHeadKeys &&
        (!requireTmdbMatch || (tv.mediaType != null && tv.tmdbId != null))
    }
    .take(appListCap)
    .forEach { tv ->
      tryAdd(
        SelectedSpec(
          mediaType = tv.mediaType,
          tmdbId = tv.tmdbId,
          tvRecord = tv.record,
          preferredAppId = appId,
          homeReason = if (tv.record.live) LiveDataRules.REASON_LIVE else LiveDataRules.REASON_FEATURED,
          isLocalOrigin = false,
          fallbackTitle = tv.record.title,
        ),
      )
    }

  fun rankWithinChannel(items: List<PoolCandidate>): List<PoolCandidate> {
    if (tasteAffinities.isEmpty() || items.size <= 1) return items
    val byKey = items.associateBy { it.key }
    val tasteCands = items.map { cand ->
      val detail = detailCache[cand.key]
      val features = if (detail != null) {
        extractFeaturesFromDetailImpl(detail)
      } else {
        TasteProfile.extractFeatures(
          genreIds = cand.summary.genreIds,
          originCountries = cand.summary.originCountry,
          releaseDate = cand.summary.releaseDate ?: cand.summary.firstAirDate,
        )
      }
      val pop = cand.summary.popularity.takeIf { it > 0.0 } ?: detail?.popularity ?: 0.0
      TasteCandidate(
        key = cand.key,
        popularity = pop,
        isTraktRecommended = cand.isTraktRecommended,
        features = features,
      )
    }
    return TasteProfile.rankCandidates(tasteCands, tasteAffinities)
      .mapNotNull { byKey[it.key] }
  }

  // 3. Alternating New and Popular (tiers 0 -> 1 -> 2; Family/Kids allowed in Popular, excluded in New)
  val newList = rankWithinChannel(pools?.newItems.orEmpty()).toMutableList()
  val popList = pools?.popularItems.orEmpty()
    .groupBy { it.popularTier }
    .let { byTier ->
      listOf(0, 1, 2).flatMap { tier -> rankWithinChannel(byTier[tier].orEmpty()) }
    }
    .toMutableList()

  fun pullNext(list: MutableList<PoolCandidate>, reasonOverride: String?): Boolean {
    while (list.isNotEmpty() && result.size < LiveDataRules.CHANNEL_TARGET_COUNT) {
      val c = list.removeAt(0)
      val added = tryAdd(
        SelectedSpec(
          mediaType = c.mediaType,
          tmdbId = c.tmdbId,
          tvRecord = null,
          preferredAppId = appId,
          homeReason = reasonOverride ?: c.reason,
          isLocalOrigin = c.isLocalOrigin,
          fallbackTitle = c.summary.title ?: c.summary.name.orEmpty(),
          originalLanguage = c.summary.originalLanguage,
          discoverItem = c.summary,
        ),
      )
      if (added) return true
    }
    return false
  }

  while (result.size < LiveDataRules.CHANNEL_TARGET_COUNT && (newList.isNotEmpty() || popList.isNotEmpty())) {
    if (newList.isNotEmpty()) {
      pullNext(newList, null)
    }
    if (popList.isNotEmpty() && result.size < LiveDataRules.CHANNEL_TARGET_COUNT) {
      pullNext(popList, LiveDataRules.REASON_POPULAR)
    }
  }

  return result
}

internal fun resolveChannelItemCategory(
  specReason: String,
  detail: TmdbDetailResponse?,
  region: String,
  entry: ProviderMapEntry,
): String {
  val norm = LiveDataRules.normalizeReason(specReason)
  return when (norm) {
    LiveDataRules.REASON_LIVE -> LiveDataRules.REASON_LIVE
    LiveDataRules.REASON_WATCH_NEXT -> LiveDataRules.REASON_WATCH_NEXT
    LiveDataRules.REASON_FEATURED -> LiveDataRules.REASON_FEATURED
    LiveDataRules.REASON_NEW,
    LiveDataRules.REASON_NEW_SEASON, -> LiveDataRules.REASON_NEW
    else -> {
      val regionMap = detail?.watchProviders?.results.orEmpty()
      val countryBlock = regionMap[region] ?: entry.fallbackRegion?.let { regionMap[it] }
      val providerIds = entry.tmdbProviderIds.toSet()
      val fallbackIds = entry.listingFallbackIds.toSet()
      val inFlatrate = countryBlock?.flatrate.orEmpty().any {
        it.providerId in providerIds || it.providerId in fallbackIds
      }
      val inFreeOrAds = countryBlock?.free.orEmpty().any { it.providerId in providerIds } ||
        countryBlock?.ads.orEmpty().any { it.providerId in providerIds }
      if (!inFlatrate && inFreeOrAds) LiveDataRules.REASON_FREE else LiveDataRules.REASON_POPULAR
    }
  }
}

/**
 * §11.10 Ensures TMDB details (and clean clearlogo) are fetched for a channel item (items 11–20
 * that skipped eager setup/sync resolution) and returns an enriched [MediaItem] to patch the catalog.
 */
internal suspend fun LiveCatalogBuilder.ensureAndEnrichChannelItem(
  item: MediaItem,
  installedPackages: Set<String>,
  dockOrder: List<String>,
  regionPriorities: Map<Int, Int>,
  choices: SetupLanguageChoices,
  region: String,
  nowMs: Long,
  semaphore: Semaphore,
  cachedDetailOnly: Boolean = false,
): Pair<Boolean, MediaItem?> {
  val mt = item.mediaType ?: return false to null
  val id = item.tmdbId ?: return false to null
  if (!tmdbClient.isConfigured) return false to null
  val sig = detailLanguageSignatureImpl(choices)
  val detailCache = historyStore.loadDetailCache(nowMs, requiredLanguageTag = sig)
  val key = "$mt:$id"
  val cachedBefore = detailCache[key]?.takeIf { hasDetailCreditsImpl(it, mt) }
  if (cachedDetailOnly && cachedBefore == null) return false to null
  val summaryTmdbLang = resolveSummaryTmdbLanguage(choices)
  val titleTmdbLang = resolveTitleTmdbLanguage(choices)
  val keptRegions = if (region.isNotBlank()) setOf(region.uppercase(Locale.US)) else emptySet()
  val keptOverviewLangs = setOfNotNull("en", choices.summaryLanguage.substringBefore('-').lowercase(Locale.US))
  val newDetails = mutableMapOf<String, TmdbDetailResponse>()

  val detail = cachedBefore ?: fetchOrGetDetail(
    mediaType = mt,
    tmdbId = id,
    language = summaryTmdbLang,
    logoLanguage = choices.logoLanguage,
    originalLanguage = item.originalLanguage.ifBlank { null },
    summaryLanguage = choices.summaryLanguage,
    titleTmdbLanguage = titleTmdbLang,
    region = region,
    needEnglishFallbackForNonLatinOrig = titleTmdbLang == null,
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
  }
  if (detail == null) return newDetails.isNotEmpty() to null

  val cleanLogos = if (item.logoPath.isNullOrBlank()) {
    val logoCandidates = pickLogoCandidatesImpl(detail, logoLanguage = choices.logoLanguage, uiLanguage = choices.uiLanguage)
    if (logoCandidates.isNotEmpty()) {
      val won = semaphore.withPermit { clearLogoManager?.checkFirstClean(logoCandidates, allowNetwork = !cachedDetailOnly) }
      mapOf(key to won)
    } else {
      emptyMap()
    }
  } else {
    mapOf(key to item.logoPath)
  }

  val spec = SelectedSpec(
    mediaType = mt,
    tmdbId = id,
    tvRecord = null,
    preferredAppId = item.primaryAppId,
    homeReason = item.homeReason.orEmpty(),
    isLocalOrigin = item.isLocalOrigin,
    fallbackTitle = item.title,
    originalLanguage = item.originalLanguage.ifBlank { null },
    progressOverride = item.progress,
    hasProgressOverride = item.progress != null,
    nextSeason = item.nextSeason,
    nextEpisode = item.nextEpisode,
    availableAppIds = item.alsoAppIds,
  )
  val enriched = materializeItem(
    spec = spec,
    detailCache = mapOf(key to detail),
    cleanLogosByKey = cleanLogos,
    region = region,
    language = summaryTmdbLang,
    choices = choices,
    installedPackages = installedPackages,
    dockOrder = dockOrder,
    regionPriorities = regionPriorities,
    channelOwnerAppId = item.primaryAppId,
  )
  return newDetails.isNotEmpty() to enriched
}

/**
 * §11.10 Logo candidates of an item's cached detail (no network), or empty when the detail is not cached.
 * Lets the prep queue tell "logo still to prepare" from "no usable logo exists".
 */
internal suspend fun LiveCatalogBuilder.cachedLogoCandidates(
  item: MediaItem,
  choices: SetupLanguageChoices,
  nowMs: Long,
): List<String> {
  val mt = item.mediaType ?: return emptyList()
  val id = item.tmdbId ?: return emptyList()
  val detail = historyStore.loadDetailCache(nowMs, requiredLanguageTag = detailLanguageSignatureImpl(choices))["$mt:$id"]
    ?: return emptyList()
  return pickLogoCandidatesImpl(detail, logoLanguage = choices.logoLanguage, uiLanguage = choices.uiLanguage)
}
