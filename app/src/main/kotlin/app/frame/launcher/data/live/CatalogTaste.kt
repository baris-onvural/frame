package app.frame.launcher.data.live

import app.frame.launcher.data.model.MediaCreditPerson
import app.frame.launcher.data.tmdb.TmdbClient
import app.frame.launcher.data.tmdb.TmdbDetailResponse
import app.frame.launcher.data.tmdb.TmdbDiscoverItem
import app.frame.launcher.data.trakt.TraktCacheStore
import app.frame.launcher.data.trakt.TraktPlaybackEntry
import app.frame.launcher.data.trakt.TraktRecommendationEntry
import app.frame.launcher.data.trakt.TraktShowProgressEntry
import app.frame.launcher.data.trakt.TraktUserData
import app.frame.launcher.data.trakt.TraktWatchlistEntry
import app.frame.launcher.data.tv.TvProgramRecord
import app.frame.launcher.domain.rules.LiveDataRules
import app.frame.launcher.domain.rules.TasteCandidate
import app.frame.launcher.domain.rules.TasteFeature
import app.frame.launcher.domain.rules.TasteFeatureType
import app.frame.launcher.domain.rules.TasteProfile
import app.frame.launcher.domain.rules.TasteSignal
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlin.math.abs

internal data class ContinueWatchCandidate(
  val key: String,
  val mediaType: String?,
  val tmdbId: Int?,
  val timestampMs: Long,
  val tvRecord: TvProgramRecord? = null,
  val preferredAppId: String? = null,
  val progressOverride: Float? = null,
  val hasProgressOverride: Boolean = false,
  val nextSeason: Int? = null,
  val nextEpisode: Int? = null,
  val isLocalOrigin: Boolean = false,
  val fallbackTitle: String = "",
  val originalLanguage: String? = null,
  val availableAppIds: List<String> = emptyList(),
)

internal fun LiveCatalogBuilder.resolveContinueSelectedPlatformIds(
  selectedPlatformIds: List<String>?,
  dockOrder: List<String>,
): Set<String> {
  if (selectedPlatformIds != null) {
    return selectedPlatformIds.toSet()
  }
  return dockOrder.filterTo(mutableSetOf()) { id ->
    providerMapRepository.byId[id]?.isSetupPlatform == true
  }
}

internal fun LiveCatalogBuilder.resolveContinueWatchNextAllowedIds(
  selectedPlatformIds: List<String>?,
  dockOrder: List<String>,
): Set<String> =
  resolveContinueSelectedPlatformIds(selectedPlatformIds, dockOrder) +
    dockOrder.filter { LiveDataRules.isVideoOrLivePlatform(it) }

internal suspend fun LiveCatalogBuilder.resolveContinueCandidates(
  candidates: List<ContinueWatchCandidate>,
  region: String,
  language: String,
  logoLanguage: String,
  summaryLanguage: String,
  titleTmdbLanguage: String? = null,
  todayStr: String,
  dockOrder: List<String>,
  installedIds: Set<String>,
  regionPriorities: Map<Int, Int>,
  detailCache: MutableMap<String, TmdbDetailResponse>,
  newDetails: MutableMap<String, TmdbDetailResponse>,
  semaphore: Semaphore,
  tmdbEnabled: Boolean,
  selectedPlatformIds: List<String>? = null,
): List<ContinueWatchCandidate> = coroutineScope {
  if (candidates.isEmpty()) return@coroutineScope emptyList()
  val continueAllowedIds = resolveContinueSelectedPlatformIds(selectedPlatformIds, dockOrder)
  val wnAllowedIds = resolveContinueWatchNextAllowedIds(selectedPlatformIds, dockOrder)

  candidates.take(15).map { cand ->
    async {
      val mt = cand.mediaType
      val id = cand.tmdbId
      if (mt == null || id == null) {
        return@async cand.takeIf { cand.tvRecord?.appId != null && cand.tvRecord.appId in wnAllowedIds }
      }
      val detail = fetchOrGetDetail(
        mediaType = mt,
        tmdbId = id,
        language = language,
        logoLanguage = logoLanguage,
        originalLanguage = cand.originalLanguage,
        summaryLanguage = summaryLanguage,
        titleTmdbLanguage = titleTmdbLanguage,
        region = region,
        detailCache = detailCache,
        newDetails = newDetails,
        semaphore = semaphore,
        tmdbEnabled = tmdbEnabled,
      )
      if (detail == null) {
        return@async cand.takeIf { cand.tvRecord?.appId != null && cand.tvRecord.appId in wnAllowedIds }
      }
      if (detail.adult) return@async null
      val releaseStr = detail.releaseDate ?: detail.firstAirDate
      if (!releaseStr.isNullOrBlank() && releaseStr > todayStr) return@async null
      if (!hasTextlessHorizontalBackdrop(detail) && cand.tvRecord?.imageUrl.isNullOrBlank()) {
        return@async null
      }

      val dockProviders = resolveRegionDockProvidersForTrending(
        detail = detail,
        region = region,
        dockOrder = dockOrder,
        installedIds = installedIds,
        regionPriorities = regionPriorities,
        includeFallbackRegions = true,
      ).filter { it in continueAllowedIds }
      // Continue watching in Now comes only from platforms selected in setup (video/live kept for their own channels only).
      val wnAppId = cand.tvRecord?.appId?.takeIf { it in wnAllowedIds }
      val primaryAppId = when {
        wnAppId != null -> wnAppId
        dockProviders.isNotEmpty() -> dockProviders.first()
        else -> return@async null
      }
      val availableApps = (dockProviders + listOfNotNull(wnAppId)).distinct()
      cand.copy(
        preferredAppId = primaryAppId,
        availableAppIds = availableApps,
        isLocalOrigin = isLocalOriginDetail(detail, region),
        fallbackTitle = (detail.title ?: detail.name ?: cand.fallbackTitle).trim(),
        originalLanguage = detail.originalLanguage ?: cand.originalLanguage,
      )
    }
  }.awaitAll().filterNotNull()
}

internal suspend fun LiveCatalogBuilder.computeTasteAffinities(
  traktData: TraktUserData,
  matchedWatchNext: List<LiveCatalogBuilder.MatchedTvRecord>,
  language: String,
  logoLanguage: String,
  summaryLanguage: String,
  titleTmdbLanguage: String? = null,
  region: String = "",
  detailCache: MutableMap<String, TmdbDetailResponse>,
  newDetails: MutableMap<String, TmdbDetailResponse>,
  semaphore: Semaphore,
  tmdbEnabled: Boolean,
  nowMs: Long,
): Map<TasteFeatureType, Map<String, Double>> = coroutineScope {
  data class RawSignal(val key: String, val mediaType: String, val tmdbId: Int, val weight: Double, val tsMs: Long)

  val rawSignals = mutableListOf<RawSignal>()
  if (traktData.connected) {
    traktData.ratings.forEach { r ->
      rawSignals += RawSignal(
        key = "${r.mediaType}:${r.tmdbId}",
        mediaType = r.mediaType,
        tmdbId = r.tmdbId,
        weight = TasteProfile.ratingWeight(r.rating),
        tsMs = TraktCacheStore.parseIsoEpochMs(r.ratedAt) ?: nowMs,
      )
    }
    traktData.watchedMovies.forEach { m ->
      rawSignals += RawSignal(
        key = "movie:${m.tmdbId}",
        mediaType = "movie",
        tmdbId = m.tmdbId,
        weight = TasteProfile.WATCH_HISTORY_WEIGHT,
        tsMs = TraktCacheStore.parseIsoEpochMs(m.lastWatchedAt) ?: nowMs,
      )
    }
    traktData.watchedShows.forEach { s ->
      rawSignals += RawSignal(
        key = "tv:${s.tmdbId}",
        mediaType = "tv",
        tmdbId = s.tmdbId,
        weight = TasteProfile.WATCH_HISTORY_WEIGHT,
        tsMs = TraktCacheStore.parseIsoEpochMs(s.lastWatchedAt) ?: nowMs,
      )
    }
  }
  matchedWatchNext.forEach { wn ->
    val mt = wn.mediaType ?: return@forEach
    val id = wn.tmdbId ?: return@forEach
    val ts = wn.record.lastEngagementTimeUtcMillis.takeIf { it > 0L } ?: nowMs
    rawSignals += RawSignal(
      key = "$mt:$id",
      mediaType = mt,
      tmdbId = id,
      weight = TasteProfile.WATCH_NEXT_WEIGHT,
      tsMs = ts,
    )
  }
  if (rawSignals.isEmpty()) return@coroutineScope emptyMap()

  // Ensure TMDB details for top missing signals (cached 7 days on disk)
  if (tmdbEnabled) {
    val missingSignals = rawSignals
      .sortedByDescending { abs(it.weight) * TasteProfile.decayFactor(it.tsMs, nowMs) }
      .distinctBy { it.key }
      .filter { sig ->
        val cached = synchronized(newDetails) { detailCache[sig.key] }
        cached == null || !hasDetailCreditsImpl(cached, sig.mediaType)
      }
      .take(25)

    missingSignals.map { sig ->
      async {
        fetchOrGetDetail(
          mediaType = sig.mediaType,
          tmdbId = sig.tmdbId,
          language = language,
          logoLanguage = logoLanguage,
          summaryLanguage = summaryLanguage,
          titleTmdbLanguage = titleTmdbLanguage,
          region = region,
          detailCache = detailCache,
          newDetails = newDetails,
          semaphore = semaphore,
          tmdbEnabled = true,
        )
      }
    }.awaitAll()
  }

  val tasteSignals = rawSignals.mapNotNull { sig ->
    val detail = synchronized(newDetails) { detailCache[sig.key] } ?: return@mapNotNull null
    val features = extractFeaturesFromDetailImpl(detail)
    if (features.isEmpty()) return@mapNotNull null
    TasteSignal(
      id = sig.key,
      baseWeight = sig.weight,
      timestampMs = sig.tsMs,
      features = features,
    )
  }
  TasteProfile.buildAffinities(tasteSignals, nowMs)
}

internal suspend fun LiveCatalogBuilder.resolveTraktRecommendations(
  recommendations: List<TraktRecommendationEntry>,
  alreadyWatchedKeys: Set<String>,
  region: String,
  language: String,
  logoLanguage: String,
  summaryLanguage: String,
  titleTmdbLanguage: String? = null,
  todayStr: String,
  dockOrder: List<String>,
  installedIds: Set<String>,
  regionPriorities: Map<Int, Int>,
  detailCache: MutableMap<String, TmdbDetailResponse>,
  newDetails: MutableMap<String, TmdbDetailResponse>,
  seenHistory: SeenHistoryStore,
  todayEpochDay: Long,
  semaphore: Semaphore,
  tmdbEnabled: Boolean,
): List<PoolCandidate> = coroutineScope {
  if (!tmdbEnabled || recommendations.isEmpty()) return@coroutineScope emptyList()

  val eligible = recommendations
    .distinctBy { "${it.mediaType}:${it.tmdbId}" }
    .filter { "${it.mediaType}:${it.tmdbId}" !in alreadyWatchedKeys }
    .filter { !historyStore.isBlockedByConsecutiveCap(seenHistory, "${it.mediaType}:${it.tmdbId}", todayEpochDay) }
    .take(40)
  if (eligible.isEmpty()) return@coroutineScope emptyList()

  val fetchedDetails = eligible.map { entry ->
    async {
      val detail = fetchOrGetDetail(
        mediaType = entry.mediaType,
        tmdbId = entry.tmdbId,
        language = language,
        logoLanguage = logoLanguage,
        summaryLanguage = summaryLanguage,
        titleTmdbLanguage = titleTmdbLanguage,
        region = region,
        detailCache = detailCache,
        newDetails = newDetails,
        semaphore = semaphore,
        tmdbEnabled = tmdbEnabled,
      )
      entry to detail
    }
  }.awaitAll()

  fetchedDetails.mapNotNull { (entry, detail) ->
    if (detail == null || detail.adult) return@mapNotNull null
    if (detail.genres.any { it.id in LiveDataRules.EXCLUDED_GENRES_NOW }) return@mapNotNull null
    val releaseStr = detail.releaseDate ?: detail.firstAirDate
    if (!releaseStr.isNullOrBlank() && releaseStr > todayStr) return@mapNotNull null
    if (!hasTextlessHorizontalBackdrop(detail)) return@mapNotNull null

    val dockProviders = resolveRegionDockProvidersForTrending(
      detail = detail,
      region = region,
      dockOrder = dockOrder,
      installedIds = installedIds,
      regionPriorities = regionPriorities,
      includeFallbackRegions = true,
    )
    val primaryProvider = dockProviders.firstOrNull() ?: return@mapNotNull null
    val summaryTitle = (detail.title ?: detail.name ?: entry.title).orEmpty().trim()
    if (summaryTitle.isBlank()) return@mapNotNull null

    PoolCandidate(
      key = "${entry.mediaType}:${entry.tmdbId}",
      mediaType = entry.mediaType,
      tmdbId = entry.tmdbId,
      sourceAppId = primaryProvider,
      isNew = false,
      summary = TmdbDiscoverItem(
        id = entry.tmdbId,
        mediaType = entry.mediaType,
        title = summaryTitle,
        name = summaryTitle,
        originalTitle = detail.originalTitle,
        originalName = detail.originalName,
        originalLanguage = detail.originalLanguage,
        genreIds = detail.genres.map { it.id },
        popularity = detail.popularity,
        originCountry = detail.originCountry,
      ),
      isLocalOrigin = isLocalOriginDetail(detail, region),
      reason = LiveDataRules.REASON_SUGGESTED,
      isTraktRecommended = true,
      availableAppIds = dockProviders,
    )
  }
}

internal suspend fun LiveCatalogBuilder.prewarmPoolCandidateDetails(
  platformPools: Map<String, PlatformCandidatePools>,
  language: String,
  logoLanguage: String,
  summaryLanguage: String,
  titleTmdbLanguage: String? = null,
  region: String = "",
  detailCache: MutableMap<String, TmdbDetailResponse>,
  newDetails: MutableMap<String, TmdbDetailResponse>,
  semaphore: Semaphore,
  tmdbEnabled: Boolean,
) = coroutineScope {
  if (!tmdbEnabled) return@coroutineScope
  val topCandidates = platformPools.values
    .flatMap { pool -> (pool.newItems.take(2) + pool.popularItems.take(2)) }
    .filter { LiveDataRules.EXCLUDED_GENRES_NOW.none { g -> g in it.summary.genreIds } }
    .distinctBy { it.key }
    .filter { cand ->
      val cached = synchronized(newDetails) { detailCache[cand.key] }
      cached == null || !hasDetailCreditsImpl(cached, cand.mediaType)
    }
    .take(24)

  topCandidates.map { cand ->
    async {
      fetchOrGetDetail(
        mediaType = cand.mediaType,
        tmdbId = cand.tmdbId,
        language = language,
        logoLanguage = logoLanguage,
        originalLanguage = cand.summary.originalLanguage,
        summaryLanguage = summaryLanguage,
        titleTmdbLanguage = titleTmdbLanguage,
        region = region,
        detailCache = detailCache,
        newDetails = newDetails,
        semaphore = semaphore,
        tmdbEnabled = true,
      )
    }
  }.awaitAll()
}

internal fun buildRankedSuggestedCandidates(
  traktRecs: List<PoolCandidate>,
  platformPools: Map<String, PlatformCandidatePools>,
  localBoost: List<PoolCandidate>,
  trendingCandidates: List<PoolCandidate>,
  alreadyWatchedKeys: Set<String>,
  affinities: Map<TasteFeatureType, Map<String, Double>>,
  detailCache: Map<String, TmdbDetailResponse>,
  region: String,
): List<PoolCandidate> {
  if (affinities.isEmpty()) return emptyList()
  val combinedByKey = linkedMapOf<String, PoolCandidate>()
  traktRecs.forEach { cand ->
    if (cand.key !in alreadyWatchedKeys) {
      combinedByKey[cand.key] = cand
    }
  }
  val otherCandidates = (
    platformPools.values.flatMap { it.newItems + it.popularItems } +
      localBoost +
      trendingCandidates
    ).filter { cand ->
      cand.key !in alreadyWatchedKeys &&
        LiveDataRules.EXCLUDED_GENRES_NOW.none { g -> g in cand.summary.genreIds }
    }
  otherCandidates.forEach { cand ->
    val existing = combinedByKey[cand.key]
    if (existing == null) {
      combinedByKey[cand.key] = cand.copy(reason = LiveDataRules.REASON_SUGGESTED)
    }
  }
  if (combinedByKey.isEmpty()) return emptyList()

  val tasteCandidates = combinedByKey.values.map { cand ->
    val detail = detailCache[cand.key]
    val features = if (detail != null) {
      extractFeaturesFromDetailImpl(detail)
    } else {
      TasteProfile.extractFeatures(
        genreIds = cand.summary.genreIds,
        originCountries = cand.summary.originCountry.ifEmpty {
          if (cand.isLocalOrigin) listOf(region) else emptyList()
        },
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

  val ranked = TasteProfile.rankSuggestedCandidates(tasteCandidates, affinities)
  return ranked.mapNotNull { scored -> combinedByKey[scored.key] }
}

internal suspend fun LiveCatalogBuilder.verifySuggestedCandidates(
  ranked: List<PoolCandidate>,
  affinities: Map<TasteFeatureType, Map<String, Double>> = emptyMap(),
  region: String,
  language: String,
  logoLanguage: String,
  summaryLanguage: String,
  titleTmdbLanguage: String? = null,
  todayStr: String,
  dockOrder: List<String>,
  installedIds: Set<String>,
  regionPriorities: Map<Int, Int>,
  detailCache: MutableMap<String, TmdbDetailResponse>,
  newDetails: MutableMap<String, TmdbDetailResponse>,
  semaphore: Semaphore,
  tmdbEnabled: Boolean,
): List<PoolCandidate> = coroutineScope {
  if (ranked.isEmpty() || affinities.isEmpty()) return@coroutineScope emptyList()
  if (!tmdbEnabled) return@coroutineScope ranked

  val topToVerify = ranked.take(16)
  val verified = topToVerify.map { cand ->
    async {
      val detail = fetchOrGetDetail(
        mediaType = cand.mediaType,
        tmdbId = cand.tmdbId,
        language = language,
        logoLanguage = logoLanguage,
        originalLanguage = cand.summary.originalLanguage,
        summaryLanguage = summaryLanguage,
        titleTmdbLanguage = titleTmdbLanguage,
        region = region,
        detailCache = detailCache,
        newDetails = newDetails,
        semaphore = semaphore,
        tmdbEnabled = true,
      ) ?: return@async null
      if (detail.adult) return@async null
      if (detail.genres.any { it.id in LiveDataRules.EXCLUDED_GENRES_NOW }) return@async null
      if (TasteProfile.meanAffinity(affinities, extractFeaturesFromDetailImpl(detail)) < 0.0) return@async null
      val releaseStr = detail.releaseDate ?: detail.firstAirDate
      if (!releaseStr.isNullOrBlank() && releaseStr > todayStr) return@async null
      if (!hasTextlessHorizontalBackdrop(detail)) return@async null

      val dockProviders = if (cand.availableAppIds.isNotEmpty()) {
        cand.availableAppIds
      } else {
        resolveRegionDockProvidersForTrending(
          detail = detail,
          region = region,
          dockOrder = dockOrder,
          installedIds = installedIds,
          regionPriorities = regionPriorities,
          includeFallbackRegions = true,
        )
      }
      val primary = dockProviders.firstOrNull() ?: cand.sourceAppId.takeIf { it in dockOrder } ?: return@async null
      cand.copy(
        sourceAppId = primary,
        isLocalOrigin = isLocalOriginDetail(detail, region),
        availableAppIds = dockProviders,
      )
    }
  }.awaitAll().filterNotNull()

  verified
}

internal suspend fun LiveCatalogBuilder.resolveWatchlistCandidates(
  watchlist: List<TraktWatchlistEntry>,
  region: String,
  language: String,
  logoLanguage: String,
  summaryLanguage: String,
  titleTmdbLanguage: String? = null,
  todayStr: String,
  dockOrder: List<String>,
  installedIds: Set<String>,
  regionPriorities: Map<Int, Int>,
  detailCache: MutableMap<String, TmdbDetailResponse>,
  newDetails: MutableMap<String, TmdbDetailResponse>,
  seenHistory: SeenHistoryStore,
  todayEpochDay: Long,
  semaphore: Semaphore,
  tmdbEnabled: Boolean,
): List<PoolCandidate> = coroutineScope {
  if (!tmdbEnabled || watchlist.isEmpty()) return@coroutineScope emptyList()

  val eligible = watchlist
    .distinctBy { "${it.mediaType}:${it.tmdbId}" }
    .filter { !historyStore.isBlockedByConsecutiveCap(seenHistory, "${it.mediaType}:${it.tmdbId}", todayEpochDay) }
    .take(15)
  if (eligible.isEmpty()) return@coroutineScope emptyList()

  val fetchedDetails = eligible.map { entry ->
    async {
      val detail = fetchOrGetDetail(
        mediaType = entry.mediaType,
        tmdbId = entry.tmdbId,
        language = language,
        logoLanguage = logoLanguage,
        summaryLanguage = summaryLanguage,
        titleTmdbLanguage = titleTmdbLanguage,
        region = region,
        detailCache = detailCache,
        newDetails = newDetails,
        semaphore = semaphore,
        tmdbEnabled = tmdbEnabled,
      )
      entry to detail
    }
  }.awaitAll()

  fetchedDetails.mapNotNull { (entry, detail) ->
    if (detail == null || detail.adult) return@mapNotNull null
    if (detail.genres.any { it.id in LiveDataRules.EXCLUDED_GENRES_NOW }) return@mapNotNull null
    val releaseStr = detail.releaseDate ?: detail.firstAirDate
    if (!releaseStr.isNullOrBlank() && releaseStr > todayStr) return@mapNotNull null
    if (!hasTextlessHorizontalBackdrop(detail)) return@mapNotNull null

    val dockProviders = resolveRegionDockProvidersForTrending(
      detail = detail,
      region = region,
      dockOrder = dockOrder,
      installedIds = installedIds,
      regionPriorities = regionPriorities,
      includeFallbackRegions = true,
    )
    val primaryProvider = dockProviders.firstOrNull() ?: return@mapNotNull null
    val summaryTitle = (detail.title ?: detail.name ?: entry.title).orEmpty().trim()
    if (summaryTitle.isBlank()) return@mapNotNull null

    PoolCandidate(
      key = "${entry.mediaType}:${entry.tmdbId}",
      mediaType = entry.mediaType,
      tmdbId = entry.tmdbId,
      sourceAppId = primaryProvider,
      isNew = false,
      summary = TmdbDiscoverItem(
        id = entry.tmdbId,
        mediaType = entry.mediaType,
        title = summaryTitle,
        name = summaryTitle,
        originalTitle = detail.originalTitle,
        originalName = detail.originalName,
        originalLanguage = detail.originalLanguage,
        genreIds = detail.genres.map { it.id },
        originCountry = detail.originCountry,
      ),
      isLocalOrigin = isLocalOriginDetail(detail, region),
      reason = LiveDataRules.REASON_WATCHLIST,
    )
  }
}

internal fun hasDetailCreditsImpl(detail: TmdbDetailResponse, @Suppress("UNUSED_PARAMETER") mediaType: String): Boolean {
  return detail.credits != null || detail.aggregateCredits != null
}

internal fun extractDirectorsOrCreatorsImpl(
  detail: TmdbDetailResponse,
  mediaType: String,
): List<MediaCreditPerson> {
  if (mediaType == "tv") {
    return detail.createdBy
      .filter { it.name.isNotBlank() }
      .distinctBy { if (it.id > 0) "id:${it.id}" else "nm:${it.name.trim()}" }
      .map {
        MediaCreditPerson(
          id = it.id,
          name = it.name.trim(),
          profilePath = it.profilePath,
        )
      }
  }
  val credits = detail.credits ?: detail.aggregateCredits
  return credits?.crew.orEmpty()
    .filter { it.job.equals("Director", ignoreCase = true) && it.name.isNotBlank() }
    .distinctBy { if (it.id > 0) "id:${it.id}" else "nm:${it.name.trim()}" }
    .map {
      MediaCreditPerson(
        id = it.id,
        name = it.name.trim(),
        profilePath = it.profilePath,
      )
    }
}

internal fun extractTopCastImpl(
  detail: TmdbDetailResponse,
  limit: Int = TmdbClient.TRIM_CAST_LIMIT,
): List<MediaCreditPerson> {
  val credits = detail.credits ?: detail.aggregateCredits
  return credits?.cast.orEmpty()
    .filter { it.name.isNotBlank() }
    .sortedBy { it.order }
    .distinctBy { if (it.id > 0) "id:${it.id}" else "nm:${it.name.trim()}" }
    .take(limit)
    .map {
      MediaCreditPerson(
        id = it.id,
        name = it.name.trim(),
        profilePath = it.profilePath,
      )
    }
}

internal fun buildAlreadyWatchedKeysImpl(traktData: TraktUserData): Set<String> {
  if (!traktData.connected) return emptySet()
  val keys = HashSet<String>()
  traktData.watchedMovies.forEach { keys += "movie:${it.tmdbId}" }
  traktData.watchedShows.forEach { keys += "tv:${it.tmdbId}" }
  traktData.showProgress.values.forEach { keys += "tv:${it.tmdbId}" }
  return keys
}

internal fun buildUserWatchedSeriesKeysImpl(
  traktData: TraktUserData,
  matchedWatchNext: List<LiveCatalogBuilder.MatchedTvRecord>,
): Set<String> {
  val keys = HashSet<String>()
  if (traktData.connected) {
    traktData.watchedShows.forEach { keys += "tv:${it.tmdbId}" }
    traktData.showProgress.values.forEach { keys += "tv:${it.tmdbId}" }
    traktData.playback.filter { it.mediaType == "tv" }.forEach { keys += "tv:${it.tmdbId}" }
  }
  matchedWatchNext.forEach { rec ->
    if (rec.mediaType == "tv" && rec.tmdbId != null) {
      keys += "tv:${rec.tmdbId}"
    }
  }
  return keys
}

internal fun buildFullyWatchedKeysImpl(traktData: TraktUserData): Set<String> {
  if (!traktData.connected) return emptySet()
  val keys = HashSet<String>()
  traktData.watchedMovies.forEach { keys += "movie:${it.tmdbId}" }
  traktData.watchedShows.forEach { show ->
    val prog = traktData.showProgress[show.tmdbId]
    val hasMore = prog != null && prog.nextEpisode != null && (prog.aired <= 0 || prog.completed < prog.aired)
    if (!hasMore) {
      keys += "tv:${show.tmdbId}"
    }
  }
  return keys
}

internal fun mergeContinueCandidatesImpl(
  watchNext: List<LiveCatalogBuilder.MatchedTvRecord>,
  traktPlayback: List<TraktPlaybackEntry>,
  traktShowProgress: Map<Int, TraktShowProgressEntry>,
  nowMs: Long,
  windowMs: Long = LiveDataRules.TRAKT_SHOW_PROGRESS_WINDOW_MS,
  allowedWatchNextAppIds: Set<String>? = null,
): List<ContinueWatchCandidate> {
  val byKey = linkedMapOf<String, ContinueWatchCandidate>()

  // 1. Watch Next entries (most recent per key)
  for (wn in watchNext) {
    val rec = wn.record
    val appId = rec.appId
    if (appId == null || (allowedWatchNextAppIds != null && appId !in allowedWatchNextAppIds)) {
      continue
    }
    val key = if (wn.mediaType != null && wn.tmdbId != null) {
      "${wn.mediaType}:${wn.tmdbId}"
    } else {
      "tv:${rec.packageName}:${rec.rowId}"
    }
    val cand = ContinueWatchCandidate(
      key = key,
      mediaType = wn.mediaType,
      tmdbId = wn.tmdbId,
      timestampMs = rec.lastEngagementTimeUtcMillis,
      tvRecord = rec,
      preferredAppId = rec.appId,
      fallbackTitle = rec.title,
    )
    val existing = byKey[key]
    if (existing == null || cand.timestampMs > existing.timestampMs) {
      byKey[key] = cand
    }
  }

  // 2. Trakt candidates (paused playback + 60-day show next_episode)
  val traktByKey = linkedMapOf<String, ContinueWatchCandidate>()
  for (pb in traktPlayback) {
    val fraction = (pb.progressPercent / 100.0).toFloat()
    if (fraction <= 0f || fraction >= LiveDataRules.WATCH_NEXT_COMPLETE_THRESHOLD) continue
    val ts = TraktCacheStore.parseIsoEpochMs(pb.pausedAt) ?: 0L
    val key = "${pb.mediaType}:${pb.tmdbId}"
    val cand = ContinueWatchCandidate(
      key = key,
      mediaType = pb.mediaType,
      tmdbId = pb.tmdbId,
      timestampMs = ts,
      progressOverride = fraction.coerceIn(0.01f, 0.99f),
      hasProgressOverride = true,
      nextSeason = pb.season?.takeIf { it > 0 },
      nextEpisode = pb.episode?.takeIf { it > 0 },
      fallbackTitle = pb.title.orEmpty(),
    )
    val existing = traktByKey[key]
    if (existing == null || cand.timestampMs > existing.timestampMs) {
      traktByKey[key] = cand
    }
  }

  val cutoffMs = nowMs - windowMs
  for (prog in traktShowProgress.values) {
    val nextSeason = prog.nextSeason?.takeIf { it > 0 } ?: continue
    val nextEpisode = prog.nextEpisode?.takeIf { it > 0 } ?: continue
    if (prog.aired > 0 && prog.completed >= prog.aired) continue
    val ts = TraktCacheStore.parseIsoEpochMs(prog.lastWatchedAt) ?: continue
    if (ts < cutoffMs) continue
    val key = "tv:${prog.tmdbId}"
    val cand = ContinueWatchCandidate(
      key = key,
      mediaType = "tv",
      tmdbId = prog.tmdbId,
      timestampMs = ts,
      progressOverride = null,
      hasProgressOverride = true,
      nextSeason = nextSeason,
      nextEpisode = nextEpisode,
    )
    val existing = traktByKey[key]
    if (existing == null || cand.timestampMs > existing.timestampMs) {
      traktByKey[key] = cand
    }
  }

  // 3. Merge Watch Next and Trakt: one frame per title, most recent wins (§8.12 & polish 32)
  for ((key, traktCand) in traktByKey) {
    val existingWn = byKey[key]
    if (existingWn == null) {
      val normTraktTitle = normalizeTitleImpl(traktCand.fallbackTitle)
      val unmatchedEntry = if (normTraktTitle.isNotBlank()) {
        byKey.entries.firstOrNull { (_, c) ->
          c.tmdbId == null && normalizeTitleImpl(c.fallbackTitle) == normTraktTitle
        }
      } else null
      if (unmatchedEntry != null) {
        val existingUnmatched = unmatchedEntry.value
        byKey.remove(unmatchedEntry.key)
        byKey[key] = traktCand.copy(
          tvRecord = existingUnmatched.tvRecord,
          preferredAppId = existingUnmatched.preferredAppId,
          fallbackTitle = traktCand.fallbackTitle.ifBlank { existingUnmatched.fallbackTitle },
        )
      } else {
        byKey[key] = traktCand
      }
    } else if (traktCand.timestampMs > existingWn.timestampMs) {
      byKey[key] = traktCand.copy(
        tvRecord = existingWn.tvRecord,
        preferredAppId = existingWn.preferredAppId,
        fallbackTitle = traktCand.fallbackTitle.ifBlank { existingWn.fallbackTitle },
      )
    }
  }

  val matchedTitles = byKey.values
    .filter { it.tmdbId != null && it.fallbackTitle.isNotBlank() }
    .map { normalizeTitleImpl(it.fallbackTitle) }
    .filter { it.isNotBlank() }
    .toSet()
  if (matchedTitles.isNotEmpty()) {
    val unmatchedKeysToRemove = byKey.filter { (_, cand) ->
      cand.tmdbId == null && normalizeTitleImpl(cand.fallbackTitle) in matchedTitles
    }.keys.toList()
    unmatchedKeysToRemove.forEach { byKey.remove(it) }
  }

  return byKey.values.sortedByDescending { it.timestampMs }
}

internal fun extractFeaturesFromDetailImpl(detail: TmdbDetailResponse): List<TasteFeature> {
  val effectiveCredits = detail.credits ?: detail.aggregateCredits
  val directors = effectiveCredits?.crew.orEmpty()
    .filter { it.job.equals("Director", ignoreCase = true) }
    .mapNotNull { member ->
      when {
        member.id > 0 -> "p:${member.id}"
        member.name.isNotBlank() -> member.name.trim()
        else -> null
      }
    }
    .ifEmpty {
      detail.createdBy.mapNotNull { creator ->
        when {
          creator.id > 0 -> "p:${creator.id}"
          creator.name.isNotBlank() -> creator.name.trim()
          else -> null
        }
      }
    }

  val topCast = effectiveCredits?.cast.orEmpty()
    .sortedBy { it.order }
    .take(TasteProfile.TOP_CAST_LIMIT)
    .mapNotNull { member ->
      when {
        member.id > 0 -> "p:${member.id}"
        member.name.isNotBlank() -> member.name.trim()
        else -> null
      }
    }

  return TasteProfile.extractFeatures(
    genreIds = detail.genres.map { it.id },
    originCountries = detail.originCountry,
    productionCountries = detail.productionCountries.map { it.iso31661 },
    releaseDate = detail.releaseDate ?: detail.firstAirDate,
    directorKeys = directors,
    topCastKeys = topCast,
  )
}
