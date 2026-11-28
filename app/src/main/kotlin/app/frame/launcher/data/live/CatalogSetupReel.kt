package app.frame.launcher.data.live

import app.frame.launcher.data.model.LiveCatalog
import app.frame.launcher.data.model.MediaItem
import app.frame.launcher.domain.rules.LiveDataRules
import app.frame.launcher.domain.rules.SetupReadinessRules
import app.frame.launcher.domain.rules.isLatinScriptTitle
import app.frame.launcher.domain.rules.resolveOriginalTitle
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.withPermit
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

internal data class SetupReelCandidate(
  val mediaType: String,
  val tmdbId: Int,
  val appId: String?,
  val title: String,
  val originalTitle: String?,
  val originalLanguage: String,
  val englishTitle: String?,
  val year: String,
) {
  val tmdbKey: String get() = "$mediaType:$tmdbId"
}

/**
 * §8.12.1 Image selection from ready-time list results (not published Now):
 * 1) Watch Next if permission is granted, 2) `trending/all/day` already fetched,
 * 3) selected platforms' New pool (round-robin across dock providers), distinct by `(mediaType, tmdbId)`,
 * films/series only, up to [limit] titles.
 */
internal fun LiveCatalogBuilder.selectSetupReelCandidates(
  session: LiveCatalogBuilder.StagedCatalogSession,
  limit: Int = SetupReadinessRules.REEL_IMAGE_COUNT,
): List<SetupReelCandidate> {
  if (limit <= 0) return emptyList()
  val detailSnap = synchronized(session.newDetails) { session.detailCache.toMap() }
  val dockOrder = session.dockAppOrder.filter { !LiveDataRules.isNonContentExempt(it) }
  val dockSet = dockOrder.toSet()

  val poolAppsByKey = HashMap<String, MutableList<String>>()
  for (appId in dockOrder) {
    val pools = session.platformPools[appId] ?: continue
    (pools.newItems + pools.popularItems).forEach { cand ->
      val list = poolAppsByKey.getOrPut(cand.key) { mutableListOf() }
      if (appId !in list) list += appId
    }
  }

  val out = ArrayList<SetupReelCandidate>(limit.coerceAtMost(SetupReadinessRules.REEL_IMAGE_COUNT * 2))
  val usedKeys = HashSet<String>()
  var lastAppId: String? = null

  fun candidateFromDetailOrFallback(
    mediaType: String,
    tmdbId: Int,
    appId: String?,
    fallbackTitle: String,
    fallbackOrigLang: String?,
    fallbackReleaseDate: String?,
  ): SetupReelCandidate? {
    if (mediaType != "movie" && mediaType != "tv") return null
    if (tmdbId <= 0) return null
    val key = "$mediaType:$tmdbId"
    val detail = detailSnap[key]
    val title = (detail?.title ?: detail?.name ?: fallbackTitle).trim()
    val origTitle = (detail?.originalTitle ?: detail?.originalName)?.trim()?.takeIf { it.isNotBlank() }
    val origLang = (detail?.originalLanguage ?: fallbackOrigLang).orEmpty()
    val enTitle = detail?.let { resolveEnglishTitleImpl(it, origTitle, session.summaryTmdbLanguage) }
      ?: if (session.summaryTmdbLanguage.startsWith("en", ignoreCase = true)) title.takeIf { it.isNotBlank() } else null
    val year = (detail?.releaseDate ?: detail?.firstAirDate ?: fallbackReleaseDate)?.take(4).orEmpty()
    if (title.isBlank() && origTitle.isNullOrBlank()) return null
    return SetupReelCandidate(
      mediaType = mediaType,
      tmdbId = tmdbId,
      appId = appId,
      title = title.ifBlank { origTitle.orEmpty() },
      originalTitle = origTitle,
      originalLanguage = origLang,
      englishTitle = enTitle,
      year = year,
    )
  }

  fun drainAppQueuesRoundRobin(queues: List<Pair<String, ArrayDeque<SetupReelCandidate>>>) {
    val nonEmpty = queues.filter { it.second.isNotEmpty() }.toMutableList()
    while (out.size < limit && nonEmpty.isNotEmpty()) {
      val pickIdx = nonEmpty.indexOfFirst { (appId, _) -> appId != lastAppId }
        .let { idx -> if (idx >= 0) idx else 0 }
      val (appId, q) = nonEmpty[pickIdx]
      var added = false
      while (q.isNotEmpty() && !added) {
        val next = q.removeFirst()
        if (usedKeys.add(next.tmdbKey)) {
          out += next
          lastAppId = appId
          added = true
        }
      }
      if (q.isEmpty()) {
        nonEmpty.removeAt(pickIdx)
      } else if (added && nonEmpty.size > 1) {
        val rotated = nonEmpty.removeAt(pickIdx)
        nonEmpty.add(rotated)
      }
    }
  }

  // 1. Watch Next (only if READ_TV_LISTINGS is granted)
  if (session.hasTvListingsPermission) {
    val wnQueuesByApp = linkedMapOf<String, ArrayDeque<SetupReelCandidate>>()
    val seenWnKeys = HashSet<String>()
    for (cont in session.resolvedContinue) {
      val mt = cont.mediaType ?: continue
      val tid = cont.tmdbId ?: continue
      val appId = cont.preferredAppId ?: cont.tvRecord?.appId ?: continue
      if (appId !in dockSet) continue
      val cand = candidateFromDetailOrFallback(
        mediaType = mt,
        tmdbId = tid,
        appId = appId,
        fallbackTitle = cont.fallbackTitle.ifBlank { cont.tvRecord?.title.orEmpty() },
        fallbackOrigLang = cont.originalLanguage,
        fallbackReleaseDate = cont.tvRecord?.releaseDate,
      ) ?: continue
      if (seenWnKeys.add(cand.tmdbKey)) {
        wnQueuesByApp.getOrPut(appId) { ArrayDeque() }.addLast(cand)
      }
    }
    for (rec in session.matchedWatchNext) {
      val mt = rec.mediaType ?: continue
      val tid = rec.tmdbId ?: continue
      val appId = rec.record.appId ?: continue
      if (appId !in dockSet) continue
      val cand = candidateFromDetailOrFallback(
        mediaType = mt,
        tmdbId = tid,
        appId = appId,
        fallbackTitle = rec.matchedTitle ?: rec.record.title,
        fallbackOrigLang = null,
        fallbackReleaseDate = rec.record.releaseDate,
      ) ?: continue
      if (seenWnKeys.add(cand.tmdbKey)) {
        wnQueuesByApp.getOrPut(appId) { ArrayDeque() }.addLast(cand)
      }
    }
    if (wnQueuesByApp.isNotEmpty()) {
      drainAppQueuesRoundRobin(wnQueuesByApp.entries.map { it.key to it.value })
    }
  }

  // 2. Daily trend already fetched (`trending/all/day`, no extra list call)
  if (out.size < limit && session.rawTrending.isNotEmpty()) {
    val trendingQueue = ArrayDeque<SetupReelCandidate>()
    for (item in session.rawTrending) {
      val mt = item.mediaType ?: continue
      if (mt != "movie" && mt != "tv") continue
      if (item.id <= 0) continue
      val key = "$mt:${item.id}"
      if (key in usedKeys) continue
      val appChoices = poolAppsByKey[key].orEmpty()
      val appId = appChoices.firstOrNull { it != lastAppId } ?: appChoices.firstOrNull()
      val detail = detailSnap[key]
      val title = (detail?.title ?: detail?.name ?: item.title ?: item.name ?: item.originalTitle ?: item.originalName).orEmpty().trim()
      val origTitle = (detail?.originalTitle ?: detail?.originalName ?: item.originalTitle ?: item.originalName)?.trim()?.takeIf { it.isNotBlank() }
      if (title.isBlank() && origTitle.isNullOrBlank()) continue
      val origLang = (detail?.originalLanguage ?: item.originalLanguage).orEmpty()
      val enTitle = detail?.let { resolveEnglishTitleImpl(it, origTitle, session.summaryTmdbLanguage) }
        ?: if (session.summaryTmdbLanguage.startsWith("en", ignoreCase = true)) title.takeIf { it.isNotBlank() } else null
      val year = (detail?.releaseDate ?: detail?.firstAirDate ?: item.releaseDate ?: item.firstAirDate)?.take(4).orEmpty()
      trendingQueue.addLast(
        SetupReelCandidate(
          mediaType = mt,
          tmdbId = item.id,
          appId = appId,
          title = title.ifBlank { origTitle.orEmpty() },
          originalTitle = origTitle,
          originalLanguage = origLang,
          englishTitle = enTitle,
          year = year,
        ),
      )
    }
    while (out.size < limit && trendingQueue.isNotEmpty()) {
      val pickIdx = trendingQueue.indexOfFirst { it.tmdbKey !in usedKeys && (it.appId == null || it.appId != lastAppId) }
        .let { idx -> if (idx >= 0) idx else trendingQueue.indexOfFirst { it.tmdbKey !in usedKeys } }
      if (pickIdx < 0) break
      val chosen = trendingQueue.removeAt(pickIdx)
      if (usedKeys.add(chosen.tmdbKey)) {
        out += chosen
        if (chosen.appId != null) lastAppId = chosen.appId
      }
    }
  }

  // 3. Selected platforms' New pool, taken in turn across dock providers
  fun drainPoolQueues(selectList: (PlatformCandidatePools) -> List<PoolCandidate>) {
    if (out.size >= limit) return
    val queues = dockOrder.mapNotNull { appId ->
      val items = session.platformPools[appId]?.let(selectList).orEmpty()
        .mapNotNull { cand ->
          if ((cand.mediaType != "movie" && cand.mediaType != "tv") || cand.tmdbId <= 0) return@mapNotNull null
          if (cand.key in usedKeys) return@mapNotNull null
          candidateFromDetailOrFallback(
            mediaType = cand.mediaType,
            tmdbId = cand.tmdbId,
            appId = appId,
            fallbackTitle = (cand.summary.title ?: cand.summary.name ?: cand.summary.originalTitle ?: cand.summary.originalName).orEmpty(),
            fallbackOrigLang = cand.summary.originalLanguage,
            fallbackReleaseDate = cand.summary.releaseDate ?: cand.summary.firstAirDate,
          )
        }
      if (items.isEmpty()) null else appId to ArrayDeque(items)
    }
    if (queues.isNotEmpty()) {
      drainAppQueuesRoundRobin(queues)
    }
  }

  drainPoolQueues { it.newItems }
  if (out.size < limit && session.popularPoolsFetched) {
    drainPoolQueues { it.popularItems }
  }

  return out
}

/**
 * Resolves a textless horizontal backdrop for [candidate]:
 * reuses `detailCache` (or previous reel resolution) with zero network calls when already known,
 * otherwise fetches `{mediaType}/{id}/images?include_image_language=null` (§11.9 Scenario A).
 * Returns `(textlessBackdropPath, madeImagesRequest)`.
 */
internal suspend fun LiveCatalogBuilder.resolveSetupReelBackdrop(
  session: LiveCatalogBuilder.StagedCatalogSession,
  candidate: SetupReelCandidate,
): Pair<String?, Boolean> {
  val key = candidate.tmdbKey
  val cachedFromDetail = synchronized(session.newDetails) { session.detailCache[key] }
    ?.let { SetupReadinessRules.pickTextlessBackdrop(it.images?.backdrops.orEmpty()) }
  if (cachedFromDetail != null) return cachedFromDetail to false

  val cachedFromReel = synchronized(session.reelBackdropsByKey) { session.reelBackdropsByKey[key] }
  if (cachedFromReel != null) return cachedFromReel to false

  if (!session.tmdbEnabled) return null to false
  val images = session.semaphore.withPermit {
    tmdbClient.fetchImages(candidate.mediaType, candidate.tmdbId, "null")
  }
  val textless = images?.let { SetupReadinessRules.pickTextlessBackdrop(it.backdrops) }
  if (textless != null) {
    synchronized(session.reelBackdropsByKey) {
      session.reelBackdropsByKey[key] = textless
    }
  }
  return textless to true
}

internal fun LiveCatalogBuilder.buildSetupReelMediaItem(
  session: LiveCatalogBuilder.StagedCatalogSession,
  candidate: SetupReelCandidate,
  backdropPath: String,
): MediaItem {
  val detail = synchronized(session.newDetails) { session.detailCache[candidate.tmdbKey] }
  val origTitle = (detail?.originalTitle ?: detail?.originalName)?.trim()?.takeIf { it.isNotBlank() }
    ?: candidate.originalTitle
  val origLang = (detail?.originalLanguage ?: candidate.originalLanguage).trim()
  val enTitle = detail?.let { resolveEnglishTitleImpl(it, origTitle, session.summaryTmdbLanguage) }
    ?: candidate.englishTitle
  val title = (detail?.title ?: detail?.name)?.trim()?.takeIf { it.isNotBlank() }
    ?: candidate.title
  val year = (detail?.releaseDate ?: detail?.firstAirDate)?.take(4)?.takeIf { it.isNotBlank() }
    ?: candidate.year
  return MediaItem(
    id = "${candidate.mediaType}_${candidate.tmdbId}",
    title = title,
    englishTitle = enTitle,
    originalTitle = origTitle,
    kind = if (candidate.mediaType == "tv") LiveDataRules.KIND_SERIES else LiveDataRules.KIND_MOVIE,
    year = year,
    genre = "",
    dur = "",
    backdropPath = backdropPath,
    line = "",
    logoPath = null,
    link = "",
    primaryAppId = candidate.appId,
    tmdbMatched = true,
    tmdbId = candidate.tmdbId,
    mediaType = candidate.mediaType,
    titleLanguageTag = session.summaryTmdbLanguage,
    originalTitleLanguageTag = origLang,
    originalLanguage = origLang,
  )
}

internal suspend fun LiveCatalogBuilder.resolveSetupReelMediaItems(
  session: LiveCatalogBuilder.StagedCatalogSession,
  maxItems: Int = SetupReadinessRules.REEL_IMAGE_COUNT,
  maxImageCalls: Int = SetupReadinessRules.REEL_IMAGE_COUNT,
): List<MediaItem> {
  val candidates = selectSetupReelCandidates(session, limit = maxItems * 2)
  if (candidates.isEmpty()) return emptyList()
  val items = mutableListOf<MediaItem>()
  var imageCalls = 0
  for (cand in candidates) {
    if (items.size >= maxItems) break
    val hasCached = synchronized(session.newDetails) {
      session.detailCache[cand.tmdbKey]?.let { SetupReadinessRules.pickTextlessBackdrop(it.images?.backdrops.orEmpty()) != null } == true
    } || synchronized(session.reelBackdropsByKey) { session.reelBackdropsByKey.containsKey(cand.tmdbKey) }
    if (!hasCached && imageCalls >= maxImageCalls) break
    val (backdropPath, madeCall) = resolveSetupReelBackdrop(session, cand)
    if (madeCall) imageCalls++
    if (backdropPath != null) {
      items += buildSetupReelMediaItem(session, cand, backdropPath)
    }
  }
  return items
}

internal suspend fun LiveCatalogBuilder.resolveSetupReelCandidatesWithBackdrops(
  session: LiveCatalogBuilder.StagedCatalogSession,
  candidates: List<SetupReelCandidate>,
  targetCount: Int = SetupReadinessRules.REEL_IMAGE_COUNT,
  maxImageCalls: Int = SetupReadinessRules.REEL_IMAGE_COUNT,
): List<Pair<SetupReelCandidate, String>> = coroutineScope {
  if (targetCount <= 0 || candidates.isEmpty()) return@coroutineScope emptyList()
  val primaryBatch = candidates.take(targetCount)
  val callsMade = AtomicInteger(0)
  val primaryResults = primaryBatch.map { cand ->
    async {
      val (path, usedCall) = resolveSetupReelBackdrop(session, cand)
      if (usedCall) callsMade.incrementAndGet()
      cand to path
    }
  }.awaitAll()

  val resolved = mutableListOf<Pair<SetupReelCandidate, String>>()
  for ((cand, path) in primaryResults) {
    if (path != null) resolved += cand to path
  }
  if (resolved.size < targetCount && candidates.size > targetCount) {
    for (cand in candidates.drop(targetCount)) {
      if (resolved.size >= targetCount) break
      val hasCached = synchronized(session.newDetails) {
        session.detailCache[cand.tmdbKey]?.let {
          SetupReadinessRules.pickTextlessBackdrop(it.images?.backdrops.orEmpty()) != null
        } == true
      } || synchronized(session.reelBackdropsByKey) {
        session.reelBackdropsByKey.containsKey(cand.tmdbKey)
      }
      if (!hasCached && callsMade.get() >= maxImageCalls) break
      val (path, usedCall) = resolveSetupReelBackdrop(session, cand)
      if (usedCall) callsMade.incrementAndGet()
      if (path != null) resolved += cand to path
    }
  }
  resolved
}

internal suspend fun LiveCatalogBuilder.buildIntroReelInput(
  session: LiveCatalogBuilder.StagedCatalogSession,
  candidate: SetupReelCandidate,
  backdropPath: String,
): IntroReelInput {
  val detail = synchronized(session.newDetails) { session.detailCache[candidate.tmdbKey] }
  val origTitle = (detail?.originalTitle ?: detail?.originalName)?.trim()?.takeIf { it.isNotBlank() }
    ?: candidate.originalTitle
  val origLang = (detail?.originalLanguage ?: candidate.originalLanguage).trim()
  var enTitle = detail?.let { resolveEnglishTitleImpl(it, origTitle, session.summaryTmdbLanguage) }
    ?: candidate.englishTitle
  if (!origTitle.isNullOrBlank() && !isLatinScriptTitle(origTitle) && enTitle.isNullOrBlank() && session.tmdbEnabled) {
    enTitle = session.semaphore.withPermit {
      tmdbClient.fetchBaseDetails(candidate.mediaType, candidate.tmdbId, "en-US")
    }?.let { (it.title ?: it.name)?.trim()?.takeIf { t -> t.isNotBlank() } }
  }
  val title = (detail?.title ?: detail?.name)?.trim()?.takeIf { it.isNotBlank() }
    ?: candidate.title
  val year = (detail?.releaseDate ?: detail?.firstAirDate)?.take(4)?.takeIf { it.isNotBlank() }
    ?: candidate.year
  val resolvedSlate = resolveOriginalTitle(
    originalTitle = origTitle,
    originalLanguage = origLang.takeIf { it.isNotBlank() },
    englishTitle = enTitle,
    fallbackTitle = title,
    fallbackLanguageTag = session.summaryTmdbLanguage,
  )
  return IntroReelInput(
    mediaType = candidate.mediaType,
    tmdbId = candidate.tmdbId,
    slateTitle = resolvedSlate.text,
    slateTitleLanguageTag = resolvedSlate.languageTag,
    year = year,
    backdropPath = backdropPath,
  )
}

internal suspend fun LiveCatalogBuilder.resolveSetupReelInputs(
  session: LiveCatalogBuilder.StagedCatalogSession,
  maxItems: Int = SetupReadinessRules.REEL_IMAGE_COUNT,
  maxImageCalls: Int = SetupReadinessRules.REEL_IMAGE_COUNT,
): List<IntroReelInput> = coroutineScope {
  val candidates = selectSetupReelCandidates(session, limit = maxItems * 2)
  val resolved = resolveSetupReelCandidatesWithBackdrops(
    session = session,
    candidates = candidates,
    targetCount = maxItems,
    maxImageCalls = maxImageCalls,
  )
  resolved.map { (cand, path) ->
    async { buildIntroReelInput(session, cand, path) }
  }.awaitAll()
}

/**
 * §8.12.1 Image selection from a published [LiveCatalog] (when no [LiveCatalogBuilder.StagedCatalogSession] is in flight):
 * Watch Next (if permission) → trending → New pool round-robin across dock apps, distinct by `(mediaType, tmdbId)`,
 * films and series only.
 */
internal fun LiveCatalogBuilder.selectCatalogReelInputs(
  catalog: LiveCatalog,
  includeInProgress: Boolean,
  limit: Int = SetupReadinessRules.REEL_IMAGE_COUNT,
): List<IntroReelInput> {
  if (limit <= 0 || catalog.items.isEmpty()) return emptyList()
  val itemsById = catalog.items.associateBy { it.id }
  val dockApps = catalog.apps.filter { !LiveDataRules.isNonContentExempt(it.id) }
  val dockOrder = dockApps.map { it.id }
  val dockSet = dockOrder.toSet()

  fun isEligible(item: MediaItem): Boolean {
    if (item.backdropPath.isBlank()) return false
    val tid = item.tmdbId ?: return false
    if (tid <= 0) return false
    val normKind = LiveDataRules.normalizeKind(item.kind)
    return normKind == LiveDataRules.KIND_MOVIE || normKind == LiveDataRules.KIND_SERIES
  }

  fun mediaTypeOf(item: MediaItem): String {
    val raw = item.mediaType?.lowercase(Locale.ROOT)?.trim().orEmpty()
    return when {
      raw == "tv" || raw == "series" -> "tv"
      raw == "movie" || raw == "film" -> "movie"
      LiveDataRules.normalizeKind(item.kind) == LiveDataRules.KIND_SERIES -> "tv"
      else -> "movie"
    }
  }

  fun keyOf(item: MediaItem): String = "${mediaTypeOf(item)}:${item.tmdbId}"

  val out = ArrayList<IntroReelInput>(limit)
  val usedKeys = HashSet<String>()
  var lastAppId: String? = null

  fun addItem(item: MediaItem, appId: String?): Boolean {
    if (!isEligible(item)) return false
    val key = keyOf(item)
    if (!usedKeys.add(key)) return false
    val mt = mediaTypeOf(item)
    val tid = item.tmdbId ?: return false
    val resolvedSlate = resolveOriginalTitle(
      originalTitle = item.originalTitle,
      originalLanguage = item.originalTitleLanguageTag.takeIf { it.isNotBlank() }
        ?: item.originalLanguage.takeIf { it.isNotBlank() },
      englishTitle = item.englishTitle,
      fallbackTitle = item.title,
      fallbackLanguageTag = item.titleLanguageTag.ifBlank { catalog.languageTag.ifBlank { "en" } },
    )
    out += IntroReelInput(
      mediaType = mt,
      tmdbId = tid,
      slateTitle = resolvedSlate.text,
      slateTitleLanguageTag = resolvedSlate.languageTag,
      year = item.year,
      backdropPath = item.backdropPath,
    )
    if (appId != null) lastAppId = appId
    return true
  }

  fun drainQueuesRoundRobin(queues: List<Pair<String, ArrayDeque<MediaItem>>>) {
    val nonEmpty = queues.filter { it.second.isNotEmpty() }.toMutableList()
    while (out.size < limit && nonEmpty.isNotEmpty()) {
      val pickIdx = nonEmpty.indexOfFirst { (appId, _) -> appId != lastAppId }
        .let { idx -> if (idx >= 0) idx else 0 }
      val (appId, q) = nonEmpty[pickIdx]
      var added = false
      while (q.isNotEmpty() && !added) {
        val next = q.removeFirst()
        if (addItem(next, appId)) {
          added = true
        }
      }
      if (q.isEmpty()) {
        nonEmpty.removeAt(pickIdx)
      } else if (added && nonEmpty.size > 1) {
        val rotated = nonEmpty.removeAt(pickIdx)
        nonEmpty.add(rotated)
      }
    }
  }

  val allEligible = (catalog.homeItemIds.mapNotNull { itemsById[it] } + catalog.items)
    .distinctBy { it.id }
    .filter(::isEligible)

  if (includeInProgress) {
    val wnQueues = linkedMapOf<String, ArrayDeque<MediaItem>>()
    for (item in allEligible) {
      val reason = LiveDataRules.normalizeReason(item.homeReason)
      if (reason != LiveDataRules.REASON_WATCH_NEXT && item.progress == null) continue
      val appId = item.primaryAppId?.takeIf { it in dockSet } ?: continue
      wnQueues.getOrPut(appId) { ArrayDeque() }.addLast(item)
    }
    if (wnQueues.isNotEmpty()) {
      drainQueuesRoundRobin(wnQueues.entries.map { it.key to it.value })
    }
  }

  if (out.size < limit) {
    val trendingQueue = ArrayDeque<MediaItem>()
    for (item in allEligible) {
      if (LiveDataRules.normalizeReason(item.homeReason) == LiveDataRules.REASON_TRENDING) {
        trendingQueue.addLast(item)
      }
    }
    while (out.size < limit && trendingQueue.isNotEmpty()) {
      val pickIdx = trendingQueue.indexOfFirst {
        keyOf(it) !in usedKeys && (it.primaryAppId == null || it.primaryAppId != lastAppId)
      }.let { idx -> if (idx >= 0) idx else trendingQueue.indexOfFirst { keyOf(it) !in usedKeys } }
      if (pickIdx < 0) break
      val chosen = trendingQueue.removeAt(pickIdx)
      addItem(chosen, chosen.primaryAppId)
    }
  }

  if (out.size < limit) {
    val poolQueues = dockApps.mapNotNull { app ->
      val appItems = buildList {
        for (id in app.itemIds) {
          itemsById[id]?.let { if (isEligible(it)) add(it) }
        }
        for (item in allEligible) {
          if (item.primaryAppId == app.id && LiveDataRules.normalizeReason(item.homeReason) == LiveDataRules.REASON_NEW) {
            add(item)
          }
        }
      }.distinctBy { it.id }
      if (appItems.isEmpty()) null else app.id to ArrayDeque(appItems)
    }
    if (poolQueues.isNotEmpty()) {
      drainQueuesRoundRobin(poolQueues)
    }
  }

  return out
}
