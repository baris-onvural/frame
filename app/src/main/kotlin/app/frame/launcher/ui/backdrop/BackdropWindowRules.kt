package app.frame.launcher.ui.backdrop

import app.frame.launcher.data.model.MediaItem
import app.frame.launcher.domain.rules.CinemaSequenceRules

/**
 * §11.6 & §11.10 Memory window policy for backdrop images:
 * - Active row (Now or channel): focused item ± 1 (focused first, then +1, then -1).
 * - Dock open on a dock app: focused app items 1–2 (keeping the displayed preview item if
 *   `previewSubIndex >= 2`), then the first item of the dock apps on both sides (right neighbour
 *   first, then left neighbour), then item 3 of the focused app if slots remain.
 *   (Budget choice: §11.6 caps memory at 3 color + 3 gray; when both focused items 1–2 and two
 *   populated neighbours exist, items 1–2 take 2 slots and the right neighbour takes the 3rd,
 *   while empty/1-item apps give 1–2 slots to neighbours.)
 * - Strictly bounded to [MAX_WINDOW_SLOTS] (3 color + 3 gray in memory).
 */
object BackdropWindowRules {
  const val MAX_WINDOW_SLOTS = 3
  private const val DOCK_FOCUSED_PRIORITY_SLOTS = 2

  fun computeRowWindowPaths(
    items: List<MediaItem>,
    focusedIndex: Int,
    wrap: Boolean,
  ): List<String> {
    if (items.isEmpty()) return emptyList()
    val n = items.size
    val idx = focusedIndex.coerceIn(0, n - 1)
    val orderedIndices = buildList {
      add(idx)
      if (n > 1) {
        if (wrap) {
          add((idx + 1) % n)
          add((idx - 1 + n) % n)
        } else {
          if (idx + 1 < n) add(idx + 1)
          if (idx - 1 >= 0) add(idx - 1)
        }
      }
    }
    return orderedIndices
      .map { CinemaSequenceRules.resolveBackdropPath(items[it]) }
      .filter { it.isNotBlank() }
      .distinct()
      .take(MAX_WINDOW_SLOTS)
  }

  fun computeDockWindowPaths(
    appItemIds: List<String>,
    itemsById: Map<String, MediaItem>,
    previewSubIndex: Int = 0,
    leftNeighborItemIds: List<String> = emptyList(),
    rightNeighborItemIds: List<String> = emptyList(),
  ): List<String> {
    fun pathOf(id: String): String? =
      itemsById[id]?.let(CinemaSequenceRules::resolveBackdropPath)?.takeIf { it.isNotBlank() }

    val focusedOrderedPaths = if (appItemIds.isEmpty()) {
      emptyList()
    } else {
      val focusedId = appItemIds[previewSubIndex.coerceAtLeast(0) % appItemIds.size]
      (listOf(focusedId) + appItemIds.take(MAX_WINDOW_SLOTS))
        .mapNotNull(::pathOf)
        .distinct()
    }
    val focusedPriorityPaths = focusedOrderedPaths.take(DOCK_FOCUSED_PRIORITY_SLOTS)
    val neighborFirstPaths = listOfNotNull(
      rightNeighborItemIds.firstOrNull()?.let(::pathOf),
      leftNeighborItemIds.firstOrNull()?.let(::pathOf),
    )
    return (focusedPriorityPaths + neighborFirstPaths + focusedOrderedPaths)
      .distinct()
      .take(MAX_WINDOW_SLOTS)
  }
}

/**
 * Tracks a bounded [maxSlots]-slot memory cache (mirroring `LruCache<String, V>(3)`) and supports
 * explicit eviction of entries outside the current focus window (§11.6 / §11.10).
 */
class BoundedWindowSlots<V : Any>(
  private val maxSlots: Int = BackdropWindowRules.MAX_WINDOW_SLOTS,
) {
  private val map = LinkedHashMap<String, V>(maxSlots + 1, 0.75f, true)

  @Synchronized
  fun get(key: String): V? = map[key]

  @Synchronized
  fun put(key: String, value: V) {
    map[key] = value
    trimToMax()
  }

  @Synchronized
  fun evictOutside(keepKeys: Set<String>): List<String> {
    if (map.isEmpty()) return emptyList()
    val evicted = mutableListOf<String>()
    val iter = map.entries.iterator()
    while (iter.hasNext()) {
      val entry = iter.next()
      if (entry.key !in keepKeys) {
        evicted += entry.key
        iter.remove()
      }
    }
    return evicted
  }

  @Synchronized
  fun clear() {
    map.clear()
  }

  @Synchronized
  fun keys(): Set<String> = map.keys.toSet()

  @Synchronized
  fun size(): Int = map.size

  private fun trimToMax() {
    val iter = map.entries.iterator()
    while (map.size > maxSlots && iter.hasNext()) {
      iter.next()
      iter.remove()
    }
  }
}
