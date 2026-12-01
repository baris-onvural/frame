package app.frame.launcher.domain.rules

import app.frame.launcher.data.model.MediaItem
import java.text.Normalizer
import java.util.Locale

/**
 * Pure search matching, deduplication, availability grouping, and person-ranking rules (§8.10).
 */
object SearchRules {
  /** Minimum TMDB popularity for a top person result to be promoted ahead of titles. */
  const val PERSON_HIGH_POPULARITY_THRESHOLD = 10.0

  /** Minimum folded, trimmed query length before sending a TMDB search/multi request (§8.10). */
  const val MIN_TMDB_QUERY_LENGTH = 2

  /**
   * Typing pause before sending a TMDB search/multi request, derived from [LiveDataRules.INPUT_RESUME_DELAY_MS]
   * (1500 ms / 2 = 750 ms) so D-pad keyboard navigation between letters does not fire mid-word.
   */
  const val SEARCH_TYPING_PAUSE_MS = LiveDataRules.INPUT_RESUME_DELAY_MS / 2

  enum class TextSearchAction {
    TOO_SHORT,
    UNCHANGED,
    USE_CACHE,
    FILTER_LOCAL_DELETE,
    FETCH_AFTER_PAUSE,
  }

  private val COMBINING_MARKS_REGEX = Regex("\\p{Mn}+")
  private val WORD_SPLIT_REGEX = Regex("[\\s:.-]+")

  enum class AvailabilityGroup(val rank: Int) {
    IN_YOUR_APPS(0),
    ON_OTHER_PLATFORMS(1),
    ON_NO_PLATFORM(2),
  }

  data class TmdbSearchEntry(
    val item: MediaItem,
    val popularity: Double = 0.0,
    val tmdbOrder: Int = 0,
  )

  data class MergeResult(
    val items: List<MediaItem>,
    val inAppsCount: Int,
    val dividerIndex: Int,
    val notInAppsIds: Set<String>,
  )

  fun foldSearchText(raw: String, locale: Locale): String {
    val decomposed = Normalizer.normalize(raw.lowercase(locale), Normalizer.Form.NFD)
    return COMBINING_MARKS_REGEX
      .replace(decomposed, "")
      .replace('\u0131', 'i')
  }

  /** Returns true when the folded, trimmed query meets [MIN_TMDB_QUERY_LENGTH]. */
  fun isTmdbQueryEligible(query: String, locale: Locale): Boolean =
    foldSearchText(query.trim(), locale).length >= MIN_TMDB_QUERY_LENGTH

  /** Returns true when [newQuery] is a non-empty strict prefix of [previousQuery] (Back/delete). */
  fun isDeletingQuery(previousQuery: String, newQuery: String, locale: Locale): Boolean {
    val prev = foldSearchText(previousQuery.trim(), locale)
    val curr = foldSearchText(newQuery.trim(), locale)
    return curr.isNotEmpty() && curr.length < prev.length && prev.startsWith(curr)
  }

  /**
   * Decides how text search should handle a query change (§8.10):
   * - < 2 folded chars: local catalog only ([TextSearchAction.TOO_SHORT]).
   * - Same folded trimmed query as previous: no-op ([TextSearchAction.UNCHANGED]).
   * - In session cache: reuse cached TMDB results ([TextSearchAction.USE_CACHE]).
   * - Deleting (strict prefix of previous): filter last TMDB results locally ([TextSearchAction.FILTER_LOCAL_DELETE]).
   * - Typing new text not in cache: wait [SEARCH_TYPING_PAUSE_MS], then query TMDB ([TextSearchAction.FETCH_AFTER_PAUSE]).
   */
  fun decideTextSearchAction(
    previousQuery: String,
    newQuery: String,
    locale: Locale,
    hasCachedResult: Boolean,
  ): TextSearchAction {
    val prev = foldSearchText(previousQuery.trim(), locale)
    val curr = foldSearchText(newQuery.trim(), locale)
    if (curr.length < MIN_TMDB_QUERY_LENGTH) return TextSearchAction.TOO_SHORT
    if (curr == prev) return TextSearchAction.UNCHANGED
    if (hasCachedResult) return TextSearchAction.USE_CACHE
    if (prev.startsWith(curr)) return TextSearchAction.FILTER_LOCAL_DELETE
    return TextSearchAction.FETCH_AFTER_PAUSE
  }

  /**
   * Filters cached/previous TMDB entries locally when deleting without a cached hit,
   * using the folded §8.10 title substring rule.
   */
  fun filterTmdbEntriesForQuery(
    entries: List<TmdbSearchEntry>,
    query: String,
    locale: Locale,
  ): List<TmdbSearchEntry> {
    val q = foldSearchText(query.trim(), locale)
    if (q.length < MIN_TMDB_QUERY_LENGTH) return emptyList()
    return entries.filter { foldSearchText(it.item.title, locale).contains(q) }
  }

  fun isSearchPersonEligible(knownForDepartment: String?): Boolean {
    return knownForDepartment.equals("Acting", ignoreCase = true) ||
      knownForDepartment.equals("Directing", ignoreCase = true)
  }

  fun matchRank(title: String, foldedQuery: String, locale: Locale): Int {
    if (foldedQuery.isEmpty()) return 2
    val folded = foldSearchText(title, locale)
    val wordMatch = folded.split(WORD_SPLIT_REGEX).any { it.startsWith(foldedQuery) }
    return when {
      folded.startsWith(foldedQuery) -> 0
      wordMatch -> 1
      else -> 2
    }
  }

  fun availabilityGroupOf(
    item: MediaItem,
    installedDockAppIds: Set<String>,
    allDockAppIds: Set<String>,
  ): AvailabilityGroup {
    val inInstalled = item.alsoAppIds.any { it in installedDockAppIds } ||
      (item.primaryAppId != null && item.primaryAppId in installedDockAppIds)
    if (inInstalled) return AvailabilityGroup.IN_YOUR_APPS

    val inOtherDock = item.alsoAppIds.any { it in allDockAppIds } ||
      (item.primaryAppId != null && item.primaryAppId in allDockAppIds)
    if (inOtherDock) return AvailabilityGroup.ON_OTHER_PLATFORMS

    return AvailabilityGroup.ON_NO_PLATFORM
  }

  fun tmdbDedupeKey(item: MediaItem): String? {
    val mt = item.mediaType ?: return null
    val tid = item.tmdbId ?: return null
    return "$mt:$tid"
  }

  /**
   * Merges synchronous local catalog matches with asynchronous TMDB `search/multi` results,
   * deduplicating by `mediaType:tmdbId` (local wins) and ordering per §8.10.
   */
  fun mergeAndOrder(
    localMatches: List<MediaItem>,
    tmdbEntries: List<TmdbSearchEntry>,
    query: String,
    locale: Locale,
    installedDockAppIds: Set<String>,
    allDockAppIds: Set<String>,
    scopedAppId: String? = null,
  ): MergeResult {
    val q = foldSearchText(query.trim(), locale)
    if (q.isEmpty()) {
      return MergeResult(
        items = emptyList(),
        inAppsCount = 0,
        dividerIndex = 0,
        notInAppsIds = emptySet(),
      )
    }

    val seenKeys = mutableSetOf<String>()
    val seenIds = mutableSetOf<String>()
    localMatches.forEach { item ->
      seenIds += item.id
      tmdbDedupeKey(item)?.let { seenKeys += it }
    }

    if (scopedAppId != null) {
      val scopedTmdb = tmdbEntries.mapNotNull { entry ->
        val item = entry.item
        if (item.mediaType == "person") return@mapNotNull null
        val key = tmdbDedupeKey(item)
        if (item.id in seenIds || (key != null && key in seenKeys)) return@mapNotNull null
        val matchesScope = item.primaryAppId == scopedAppId || scopedAppId in item.alsoAppIds
        if (!matchesScope) return@mapNotNull null
        seenIds += item.id
        if (key != null) seenKeys += key
        item
      }
      val combined = (localMatches + scopedTmdb)
        .sortedWith(
          compareBy<MediaItem> { matchRank(it.title, q, locale) }
            .thenBy { if (it.id in seenIds && it in localMatches) 0 else 1 },
        )
      return MergeResult(
        items = combined,
        inAppsCount = combined.size,
        dividerIndex = combined.size,
        notInAppsIds = emptySet(),
      )
    }

    val dedupedTmdb = mutableListOf<TmdbSearchEntry>()
    for (entry in tmdbEntries) {
      val item = entry.item
      val key = tmdbDedupeKey(item)
      if (item.id in seenIds || (key != null && key in seenKeys)) continue
      seenIds += item.id
      if (key != null) seenKeys += key
      dedupedTmdb += entry
    }

    val topOriginalTmdb = tmdbEntries.minByOrNull { it.tmdbOrder }
    val promotedPersonEntry = if (
      topOriginalTmdb != null &&
      topOriginalTmdb.item.mediaType == "person" &&
      topOriginalTmdb.popularity >= PERSON_HIGH_POPULARITY_THRESHOLD
    ) {
      dedupedTmdb.firstOrNull { it.item.id == topOriginalTmdb.item.id }
    } else {
      null
    }

    val people = mutableListOf<TmdbSearchEntry>()
    val inYourApps = mutableListOf<Pair<MediaItem, Int>>()
    val onOtherPlatforms = mutableListOf<Pair<MediaItem, Int>>()
    val onNoPlatform = mutableListOf<Pair<MediaItem, Int>>()

    localMatches.forEachIndexed { idx, item ->
      val group = availabilityGroupOf(item, installedDockAppIds, allDockAppIds)
      when (group) {
        AvailabilityGroup.IN_YOUR_APPS -> inYourApps += item to idx
        AvailabilityGroup.ON_OTHER_PLATFORMS -> onOtherPlatforms += item to idx
        AvailabilityGroup.ON_NO_PLATFORM -> onNoPlatform += item to idx
      }
    }

    val localOffset = localMatches.size
    dedupedTmdb.forEachIndexed { idx, entry ->
      if (promotedPersonEntry != null && entry.item.id == promotedPersonEntry.item.id) {
        return@forEachIndexed
      }
      val item = entry.item
      if (item.mediaType == "person") {
        people += entry
      } else {
        val group = availabilityGroupOf(item, installedDockAppIds, allDockAppIds)
        when (group) {
          AvailabilityGroup.IN_YOUR_APPS -> inYourApps += item to (localOffset + idx)
          AvailabilityGroup.ON_OTHER_PLATFORMS -> onOtherPlatforms += item to (localOffset + idx)
          AvailabilityGroup.ON_NO_PLATFORM -> onNoPlatform += item to (localOffset + idx)
        }
      }
    }

    val titleComparator = compareBy<Pair<MediaItem, Int>> { matchRank(it.first.title, q, locale) }
      .thenBy { it.second }

    val sortedInApps = inYourApps.sortedWith(titleComparator).map { it.first }
    val sortedOtherPlatforms = onOtherPlatforms.sortedWith(titleComparator).map { it.first }
    val sortedNoPlatform = onNoPlatform.sortedWith(titleComparator).map { it.first }
    val sortedPeople = people
      .sortedWith(compareByDescending<TmdbSearchEntry> { it.popularity }.thenBy { it.tmdbOrder })
      .map { it.item }

    val ordered = buildList {
      if (promotedPersonEntry != null) add(promotedPersonEntry.item)
      addAll(sortedInApps)
      addAll(sortedOtherPlatforms)
      addAll(sortedPeople)
      addAll(sortedNoPlatform)
    }

    val notInAppsIds = buildSet {
      sortedOtherPlatforms.forEach { add(it.id) }
      sortedNoPlatform.forEach { add(it.id) }
    }
    val dividerIndex = if (sortedInApps.isNotEmpty()) {
      (if (promotedPersonEntry != null) 1 else 0) + sortedInApps.size
    } else {
      0
    }

    return MergeResult(
      items = ordered,
      inAppsCount = sortedInApps.size,
      dividerIndex = dividerIndex,
      notInAppsIds = notInAppsIds,
    )
  }

  /** §8.10: suppress the `OK HOLD` hint under the info button when search is open (the bottom hint line covers it). */
  fun shouldShowButtonHoldHint(searchOpen: Boolean): Boolean = !searchOpen
}
