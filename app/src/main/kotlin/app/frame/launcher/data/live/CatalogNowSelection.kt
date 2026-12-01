package app.frame.launcher.data.live

import app.frame.launcher.data.model.MediaItem
import app.frame.launcher.data.tmdb.TmdbDiscoverItem
import app.frame.launcher.data.tv.TvProgramRecord
import app.frame.launcher.domain.rules.LiveDataRules
import java.time.LocalDate
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.min

internal data class SelectedSpec(
  val mediaType: String?,
  val tmdbId: Int?,
  val tvRecord: TvProgramRecord?,
  val preferredAppId: String?,
  val homeReason: String,
  val isLocalOrigin: Boolean,
  val fallbackTitle: String,
  val originalLanguage: String? = null,
  val progressOverride: Float? = null,
  val hasProgressOverride: Boolean = false,
  val nextSeason: Int? = null,
  val nextEpisode: Int? = null,
  val availableAppIds: List<String> = emptyList(),
  val discoverItem: TmdbDiscoverItem? = null,
) {
  val tmdbKey: String?
    get() = if (mediaType != null && tmdbId != null) "$mediaType:$tmdbId" else null

  val canonicalTitleKey: String
    get() = normalizeTitleImpl(fallbackTitle)
}

internal fun LiveCatalogBuilder.selectNowSpecs(
  continueCandidates: List<ContinueWatchCandidate>,
  watchlistCandidates: List<PoolCandidate>,
  suggestedCandidates: List<PoolCandidate>,
  installedIds: Set<String>,
  dockOrder: List<String>,
  platformPools: Map<String, PlatformCandidatePools>,
  trendingCandidates: List<PoolCandidate>,
  localBoost: List<PoolCandidate>,
  seenHistory: SeenHistoryStore,
  todayEpochDay: Long,
  todayDate: LocalDate? = null,
  selectedPlatformIds: List<String>? = null,
): List<SelectedSpec> {
  val selected = mutableListOf<SelectedSpec>()
  val usedKeys = mutableSetOf<String>()

  fun tryAdd(spec: SelectedSpec): Boolean {
    val tk = spec.tmdbKey
    val key = tk ?: "tv:${spec.tvRecord?.packageName}:${spec.tvRecord?.rowId}"
    if (key in usedKeys) return false
    if (tk != null && historyStore.isBlockedByConsecutiveCap(seenHistory, tk, todayEpochDay)) {
      return false
    }
    usedKeys += key
    selected += spec
    return true
  }

  // 1. Continue watching (Watch Next merged with Trakt, up to 3, most recent first).
  // Only platforms selected in setup can contribute Continue/Live frames to Now.
  val continueAllowedIds = resolveContinueSelectedPlatformIds(selectedPlatformIds, dockOrder)
  var addedContinue = 0
  for (cont in continueCandidates) {
    if (addedContinue >= LiveDataRules.WATCH_NEXT_MAX_IN_NOW) break
    val appId = cont.preferredAppId ?: cont.tvRecord?.appId
    val recordAppId = cont.tvRecord?.appId
    if (appId == null ||
      appId !in continueAllowedIds ||
      (recordAppId != null && recordAppId !in continueAllowedIds) ||
      LiveDataRules.isVideoOrLivePlatform(appId)
    ) continue
    val added = tryAdd(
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
    )
    if (added) addedContinue++
  }
  val continueCount = selected.size

  var nonContinueMovieCount = 0
  var nonContinueTvCount = 0
  fun recordNonContinueKind(mediaType: String?) {
    when (mediaType) {
      "movie" -> nonContinueMovieCount++
      "tv" -> nonContinueTvCount++
    }
  }

  // 2. Trakt Watchlist (§11.3: in Now after Continue watching, at most 2, only dock-available titles)
  var addedWatchlist = 0
  for (cand in watchlistCandidates) {
    if (addedWatchlist >= LiveDataRules.WATCHLIST_MAX_IN_NOW) break
    val added = tryAdd(
      SelectedSpec(
        mediaType = cand.mediaType,
        tmdbId = cand.tmdbId,
        tvRecord = null,
        preferredAppId = cand.sourceAppId,
        homeReason = LiveDataRules.REASON_WATCHLIST,
        isLocalOrigin = cand.isLocalOrigin,
        fallbackTitle = cand.summary.title ?: cand.summary.name.orEmpty(),
        originalLanguage = cand.summary.originalLanguage,
      ),
    )
    if (added) {
      addedWatchlist++
      recordNonContinueKind(cand.mediaType)
    }
  }

  // Installed-first round-robin list for dock platforms
  val orderedPlatformIds = buildList {
    dockOrder.filter { it in installedIds }.forEach { add(it) }
    dockOrder.filter { it !in installedIds }.forEach { add(it) }
  }

  fun rankNewCandidates(list: List<PoolCandidate>): List<PoolCandidate> {
    return list
      .filter { LiveDataRules.EXCLUDED_GENRES_NOW.none { g -> g in it.summary.genreIds } }
      .sortedByDescending { cand ->
        val decay = historyStore.impressionDecayPenalty(seenHistory, cand.key, todayEpochDay)
        cand.summary.popularity * decay
      }
  }

  fun rankPopularCandidates(list: List<PoolCandidate>): List<PoolCandidate> {
    return list
      .filter { LiveDataRules.EXCLUDED_GENRES_NOW.none { g -> g in it.summary.genreIds } }
      .sortedWith(
        compareBy<PoolCandidate> { it.popularTier }
          .thenByDescending { cand ->
            val decay = historyStore.impressionDecayPenalty(seenHistory, cand.key, todayEpochDay)
            cand.summary.popularity * decay
          },
      )
  }

  val newQueues = orderedPlatformIds.mapNotNull { id ->
    val q = rankNewCandidates(platformPools[id]?.newItems.orEmpty()).toMutableList()
    if (q.isEmpty()) null else id to q
  }
  val popularQueues = orderedPlatformIds.mapNotNull { id ->
    val q = rankPopularCandidates(platformPools[id]?.popularItems.orEmpty()).toMutableList()
    if (q.isEmpty()) null else id to q
  }

  val recentCutoffDate = todayDate?.minusYears(LiveDataRules.POPULAR_RECENT_YEARS)
  fun isCandidateRecent(cand: PoolCandidate): Boolean {
    if (cand.isRecent) return true
    if (todayDate == null || recentCutoffDate == null) return false
    return isRecentReleaseItemImpl(cand.summary, todayDate, recentCutoffDate)
  }

  fun localPriorityBucket(cand: PoolCandidate): Int {
    val recent = isCandidateRecent(cand)
    return when {
      recent && cand.isNew -> 0
      recent && cand.reason == LiveDataRules.REASON_TRENDING -> 1
      recent && cand.reason != LiveDataRules.REASON_LOCAL -> 2
      recent -> 3
      cand.isNew -> 4
      cand.reason == LiveDataRules.REASON_TRENDING -> 5
      cand.reason != LiveDataRules.REASON_LOCAL -> 6
      else -> 7
    }
  }

  // At least 20% local-origin target (4 / 20), filled from last 3 years first (New, trend, Popular).
  val minLocalCount = ceil(LiveDataRules.NOW_TARGET_COUNT * LiveDataRules.MIN_LOCAL_ORIGIN_SHARE).toInt()
  val allLocalPool = (
    newQueues.flatMap { it.second } +
      trendingCandidates +
      popularQueues.flatMap { it.second } +
      localBoost
    )
    .filter { it.isLocalOrigin && LiveDataRules.EXCLUDED_GENRES_NOW.none { g -> g in it.summary.genreIds } }
    .sortedWith(
      compareBy<PoolCandidate> { localPriorityBucket(it) }
        .thenBy { it.popularTier }
        .thenByDescending { cand ->
          cand.summary.popularity * historyStore.impressionDecayPenalty(seenHistory, cand.key, todayEpochDay)
        },
    )
    .distinctBy { it.key }
    .toMutableList()

  val bodyTarget = LiveDataRules.NOW_TARGET_COUNT
  val bodyList = mutableListOf<SelectedSpec>()

  fun addFromCandidate(
    cand: PoolCandidate,
    list: MutableList<SelectedSpec>,
    reasonOverride: String? = null,
  ): Boolean {
    if (cand.key in usedKeys) return false
    if (historyStore.isBlockedByConsecutiveCap(seenHistory, cand.key, todayEpochDay)) return false
    usedKeys += cand.key
    list += SelectedSpec(
      mediaType = cand.mediaType,
      tmdbId = cand.tmdbId,
      tvRecord = null,
      preferredAppId = cand.sourceAppId,
      homeReason = reasonOverride ?: cand.reason,
      isLocalOrigin = cand.isLocalOrigin,
      fallbackTitle = cand.summary.title ?: cand.summary.name.orEmpty(),
      originalLanguage = cand.summary.originalLanguage,
      availableAppIds = cand.availableAppIds,
    )
    recordNonContinueKind(cand.mediaType)
    return true
  }

  // Prepare Trending items (up to 3; remains short if unavailable)
  val trendingSpecs = trendingCandidates
    .withIndex()
    .filter { (_, cand) ->
      cand.key !in usedKeys && !historyStore.isBlockedByConsecutiveCap(seenHistory, cand.key, todayEpochDay)
    }
    .sortedWith(
      compareByDescending<IndexedValue<PoolCandidate>> { (_, cand) ->
        historyStore.impressionDecayPenalty(seenHistory, cand.key, todayEpochDay)
      }.thenBy { it.index },
    )
    .take(LiveDataRules.TRENDING_MAX_COUNT_IN_NOW)
    .map { (_, cand) ->
      usedKeys += cand.key
      recordNonContinueKind(cand.mediaType)
      SelectedSpec(
        mediaType = cand.mediaType,
        tmdbId = cand.tmdbId,
        tvRecord = null,
        preferredAppId = cand.sourceAppId,
        homeReason = LiveDataRules.REASON_TRENDING,
        isLocalOrigin = cand.isLocalOrigin,
        fallbackTitle = cand.summary.title ?: cand.summary.name.orEmpty(),
        originalLanguage = cand.summary.originalLanguage,
      )
    }

  // §11.3 Film/series balance: films are 40-60% of non-Continue frames in Now.
  val poolUniqueCount = buildSet {
    suggestedCandidates.forEach { if (it.key !in usedKeys) add(it.key) }
    newQueues.forEach { (_, q) -> q.forEach { if (it.key !in usedKeys) add(it.key) } }
    allLocalPool.forEach { if (it.key !in usedKeys) add(it.key) }
    popularQueues.forEach { (_, q) -> q.forEach { if (it.key !in usedKeys) add(it.key) } }
  }.size
  val projectedNonContinueTotal = min(
    bodyTarget - continueCount,
    nonContinueMovieCount + nonContinueTvCount + poolUniqueCount,
  ).coerceAtLeast(1)
  val maxNonContinuePerKind = floor(projectedNonContinueTotal * LiveDataRules.NOW_BALANCE_MAX_SHARE)
    .toInt()
    .coerceAtLeast(1)

  fun hasUnusedCandidateOfKind(targetMediaType: String): Boolean {
    fun matches(cand: PoolCandidate): Boolean =
      cand.mediaType == targetMediaType &&
        cand.key !in usedKeys &&
        !historyStore.isBlockedByConsecutiveCap(seenHistory, cand.key, todayEpochDay)

    return suggestedCandidates.any(::matches) ||
      newQueues.any { (_, q) -> q.any(::matches) } ||
      allLocalPool.any(::matches) ||
      popularQueues.any { (_, q) -> q.any(::matches) }
  }

  fun wouldBreakKindBalance(mediaType: String): Boolean {
    if (mediaType != "movie" && mediaType != "tv") return false
    val currentCount = if (mediaType == "movie") nonContinueMovieCount else nonContinueTvCount
    if (currentCount < maxNonContinuePerKind) return false
    val otherType = if (mediaType == "movie") "tv" else "movie"
    return hasUnusedCandidateOfKind(otherType)
  }

  // 3. Suggested (at most 4 frames ranked by TasteProfile, status 'suggested')
  var currentLocalCount = selected.count { it.isLocalOrigin } + trendingSpecs.count { it.isLocalOrigin }
  var addedSuggested = 0
  for (cand in suggestedCandidates) {
    if (addedSuggested >= LiveDataRules.SUGGESTED_MAX_IN_NOW) break
    val totalUsed = selected.size + bodyList.size + trendingSpecs.size
    if (totalUsed >= bodyTarget) break
    val remainingTotalSlots = bodyTarget - totalUsed
    val remainingLocalNeeded = (minLocalCount - currentLocalCount).coerceAtLeast(0)
    if (!cand.isLocalOrigin && remainingTotalSlots <= remainingLocalNeeded && allLocalPool.isNotEmpty()) {
      continue
    }
    if (wouldBreakKindBalance(cand.mediaType)) continue
    if (addFromCandidate(cand, bodyList, reasonOverride = LiveDataRules.REASON_SUGGESTED)) {
      addedSuggested++
      if (cand.isLocalOrigin) currentLocalCount++
    }
  }

  // 4. Local quota guarantee (20%, 4 / 20): fill BEFORE New round-robin so TV-heavy local catalogs
  // (e.g. TR) consume their TV budget upfront instead of pushing non-Continue TV past the 60% cap
  // and starving Popular movies (§11.3 Film/series balance).
  for (localCand in allLocalPool) {
    if (currentLocalCount >= minLocalCount) break
    if (selected.size + bodyList.size + trendingSpecs.size >= bodyTarget) break
    if (wouldBreakKindBalance(localCand.mediaType)) continue
    val reasonOverride = if (localCand.isNew) null else LiveDataRules.REASON_LOCAL
    if (addFromCandidate(localCand, bodyList, reasonOverride = reasonOverride)) {
      currentLocalCount++
    }
  }
  if (currentLocalCount < minLocalCount) {
    for (localCand in allLocalPool) {
      if (currentLocalCount >= minLocalCount) break
      if (selected.size + bodyList.size + trendingSpecs.size >= bodyTarget) break
      val reasonOverride = if (localCand.isNew) null else LiveDataRules.REASON_LOCAL
      if (addFromCandidate(localCand, bodyList, reasonOverride = reasonOverride)) {
        currentLocalCount++
      }
    }
  }

  // 5. New round-robin (respects 40-60% film/series balance with Local TV already accounted for)
  drainRoundRobin(newQueues, bodyTarget) { cand ->
    val totalUsed = selected.size + bodyList.size + trendingSpecs.size
    if (totalUsed >= bodyTarget) return@drainRoundRobin false
    if (cand.key in usedKeys || historyStore.isBlockedByConsecutiveCap(seenHistory, cand.key, todayEpochDay)) {
      return@drainRoundRobin false
    }
    if (wouldBreakKindBalance(cand.mediaType)) return@drainRoundRobin false
    addFromCandidate(cand, bodyList).also { added ->
      if (added && cand.isLocalOrigin) currentLocalCount++
    }
  }

  // Fill remaining slots with Popular round-robin (tiers 0 -> 1 -> 2, respecting film/series balance)
  drainRoundRobin(popularQueues, bodyTarget) { cand ->
    if (selected.size + bodyList.size + trendingSpecs.size >= bodyTarget) return@drainRoundRobin false
    if (wouldBreakKindBalance(cand.mediaType)) return@drainRoundRobin false
    addFromCandidate(cand, bodyList)
  }

  // If balance deferred earlier New/Popular candidates and the other kind later ran out, drain leftovers first
  if (selected.size + bodyList.size + trendingSpecs.size < bodyTarget) {
    drainRoundRobin(newQueues + popularQueues, bodyTarget) { cand ->
      if (selected.size + bodyList.size + trendingSpecs.size >= bodyTarget) return@drainRoundRobin false
      addFromCandidate(cand, bodyList)
    }
  }

  // Last resort: relax the 3-day cap if total still hasn't reached 20
  if (selected.size + bodyList.size + trendingSpecs.size < bodyTarget) {
    val fallbackCands = (newQueues + popularQueues).flatMap { it.second }
    for (cand in fallbackCands) {
      if (selected.size + bodyList.size + trendingSpecs.size >= bodyTarget) break
      if (cand.key !in usedKeys) {
        usedKeys += cand.key
        bodyList += SelectedSpec(
          mediaType = cand.mediaType,
          tmdbId = cand.tmdbId,
          tvRecord = null,
          preferredAppId = cand.sourceAppId,
          homeReason = cand.reason,
          isLocalOrigin = cand.isLocalOrigin,
          fallbackTitle = cand.summary.title ?: cand.summary.name.orEmpty(),
          originalLanguage = cand.summary.originalLanguage,
        )
      }
    }
  }

  // Interleave Trending items roughly every 6-7 slots
  val merged = selected.toMutableList()
  var trendIdx = 0
  bodyList.forEach { spec ->
    merged += spec
    if (trendIdx < trendingSpecs.size && merged.size % LiveDataRules.TRENDING_INTERVAL_ITEMS == 0) {
      merged += trendingSpecs[trendIdx++]
    }
  }
  while (trendIdx < trendingSpecs.size && merged.size < LiveDataRules.NOW_TARGET_COUNT) {
    merged += trendingSpecs[trendIdx++]
  }

  return merged.take(LiveDataRules.NOW_TARGET_COUNT)
}

internal fun drainRoundRobin(
  queues: List<Pair<String, MutableList<PoolCandidate>>>,
  hardCap: Int,
  accept: (PoolCandidate) -> Boolean,
) {
  var added = 0
  var progress = true
  while (progress && added < hardCap) {
    progress = false
    for ((_, q) in queues) {
      var idx = 0
      while (idx < q.size) {
        val cand = q[idx]
        if (accept(cand)) {
          q.removeAt(idx)
          added++
          progress = true
          break
        }
        idx++
      }
      if (added >= hardCap) break
    }
  }
}

internal fun deduplicateNowItemsImpl(
  items: List<MediaItem>,
  additionalMatchedTitles: Set<String> = emptySet(),
  localizedTitlesByMatchedId: Map<String, Set<String>> = emptyMap(),
): List<MediaItem> {
  val matchedTitles = additionalMatchedTitles.toMutableSet()
  val matchedContinueBySource = mutableMapOf<String, MutableSet<String>>()

  fun continueSourceKey(item: MediaItem): String? {
    if (!item.primaryAppId.isNullOrBlank()) return "app:${item.primaryAppId}"
    val tvPkg = Regex("^tv_(.+)_\\d+$").find(item.id)?.groupValues?.getOrNull(1)
      ?: Regex("^tv:([^:]+):").find(item.id)?.groupValues?.getOrNull(1)
    return tvPkg?.let { "pkg:$it" }
  }

  items.forEach { item ->
    if (item.tmdbMatched && item.tmdbId != null) {
      val itemTitles = mutableSetOf<String>()
      listOfNotNull(item.title, item.englishTitle, item.originalTitle).forEach { t ->
        val n = normalizeTitleImpl(t)
        if (n.isNotBlank()) itemTitles += n
      }
      localizedTitlesByMatchedId[item.id]?.forEach { n ->
        if (n.isNotBlank()) itemTitles += n
      }
      matchedTitles += itemTitles
      if (LiveDataRules.normalizeReason(item.homeReason) == LiveDataRules.REASON_WATCH_NEXT) {
        continueSourceKey(item)?.let { src ->
          matchedContinueBySource.getOrPut(src) { mutableSetOf() } += itemTitles
        }
      }
    }
  }

  val seenTmdb = mutableSetOf<Pair<String, Int>>()
  val seenIds = mutableSetOf<String>()
  val result = mutableListOf<MediaItem>()

  for (item in items) {
    if (item.id in seenIds) continue
    if (item.tmdbMatched && item.tmdbId != null && item.mediaType != null) {
      val tmdbKey = item.mediaType to item.tmdbId
      if (tmdbKey in seenTmdb) continue
      seenTmdb += tmdbKey
      seenIds += item.id
      result += item
    } else {
      val nTitle = normalizeTitleImpl(item.title)
      val samePackageContinueMatch = LiveDataRules.normalizeReason(item.homeReason) == LiveDataRules.REASON_WATCH_NEXT &&
        continueSourceKey(item)?.let { src -> nTitle in matchedContinueBySource[src].orEmpty() } == true
      if (nTitle.isNotBlank() && (nTitle in matchedTitles || samePackageContinueMatch)) {
        continue
      }
      seenIds += item.id
      result += item
    }
  }
  return result
}

internal fun arrangeNowOrderImpl(items: List<MediaItem>): List<MediaItem> =
  arrangeOrderByPlatformAndLocalImpl(
    items = items,
    appIdOf = { it.primaryAppId },
    reasonOf = { it.homeReason },
    isLocalOf = { it.isLocalOrigin },
  )

internal fun <T> arrangeOrderByPlatformAndLocalImpl(
  items: List<T>,
  appIdOf: (T) -> String?,
  reasonOf: (T) -> String?,
  isLocalOf: (T) -> Boolean,
): List<T> {
  if (items.size <= 1) return items

  val headCount = items
    .take(LiveDataRules.WATCH_NEXT_MAX_IN_NOW + LiveDataRules.WATCHLIST_MAX_IN_NOW)
    .takeWhile {
      val reason = LiveDataRules.normalizeReason(reasonOf(it))
      reason == LiveDataRules.REASON_WATCH_NEXT ||
        reason == LiveDataRules.REASON_LIVE ||
        reason == LiveDataRules.REASON_WATCHLIST
    }
    .size

  val head = items.take(headCount)
  val tail = items.drop(headCount)
  if (tail.size <= 1) return items

  // 1. Distribute local-origin titles approximately evenly across the remaining list
  val distributedTail = distributeLocalOriginImpl(tail, isLocalOf).toMutableList()

  // 2. Final pass so consecutive frames do not belong to the same platform
  for (i in distributedTail.indices) {
    val prevAppId = if (i == 0) head.lastOrNull()?.let(appIdOf) else appIdOf(distributedTail[i - 1])
    val curAppId = appIdOf(distributedTail[i])
    if (prevAppId == null || curAppId == null || curAppId != prevAppId) continue

    // First search forward within the same local/non-local group (to preserve local distribution)
    val curLocal = isLocalOf(distributedTail[i])
    val swapIdx = ((i + 1) until distributedTail.size).firstOrNull { j ->
      val cand = distributedTail[j]
      appIdOf(cand) != prevAppId && isLocalOf(cand) == curLocal
    } ?: ((i + 1) until distributedTail.size).firstOrNull { j ->
      appIdOf(distributedTail[j]) != prevAppId
    }

    if (swapIdx != null) {
      val tmp = distributedTail[i]
      distributedTail[i] = distributedTail[swapIdx]
      distributedTail[swapIdx] = tmp
    } else if (i >= 2) {
      // If no forward candidate remains near the end, find a safe swap with an earlier frame
      val backIdx = (0 until i - 1).lastOrNull { k ->
        val leftApp = if (k == 0) head.lastOrNull()?.let(appIdOf) else appIdOf(distributedTail[k - 1])
        val rightApp = appIdOf(distributedTail[k + 1])
        val candAtK = distributedTail[k]
        appIdOf(candAtK) != prevAppId &&
          curAppId != leftApp &&
          curAppId != rightApp
      }
      if (backIdx != null) {
        val tmp = distributedTail[i]
        distributedTail[i] = distributedTail[backIdx]
        distributedTail[backIdx] = tmp
      }
    }
  }

  return head + distributedTail
}

private fun <T> distributeLocalOriginImpl(
  tail: List<T>,
  isLocalOf: (T) -> Boolean,
): List<T> {
  val localItems = tail.filter(isLocalOf)
  val nonLocalItems = tail.filter { !isLocalOf(it) }
  if (localItems.isEmpty() || nonLocalItems.isEmpty()) return tail

  val n = tail.size
  val l = localItems.size
  val step = n.toDouble() / l
  val targetSlots = BooleanArray(n)
  var prevSlot = -1
  for (i in 0 until l) {
    val ideal = (i * step + step / 2.0).toInt()
    val minSlot = prevSlot + 1
    val maxSlot = n - (l - i)
    val slot = ideal.coerceIn(minSlot, maxSlot)
    targetSlots[slot] = true
    prevSlot = slot
  }

  val result = ArrayList<T>(n)
  var localIdx = 0
  var nonLocalIdx = 0
  for (slot in 0 until n) {
    if (targetSlots[slot]) {
      result += localItems[localIdx++]
    } else {
      result += nonLocalItems[nonLocalIdx++]
    }
  }
  return result
}
