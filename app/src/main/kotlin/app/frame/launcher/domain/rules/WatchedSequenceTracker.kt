package app.frame.launcher.domain.rules

/**
 * §8.14 Watched-frame lifecycle tracker:
 * - Marking a film or whole series watched keeps the frame on screen until the user leaves it.
 * - On leaving (`flushIfLeft`), the frame drops out of the sequence and the active index adjusts.
 * - Undo restores the frame at its exact previous position (both if still pending or already flushed).
 */
class WatchedSequenceTracker {

  data class RemovedEntry(
    val itemId: String,
    val homeIndex: Int?,
    val channelPositions: Map<String, Int>,
  )

  var pendingItemId: String? = null
    private set

  var removedEntry: RemovedEntry? = null
    private set

  fun markPending(itemId: String) {
    pendingItemId = itemId
    if (removedEntry?.itemId == itemId) {
      removedEntry = null
    }
  }

  /**
   * Flushes [pendingItemId] when the user has navigated away from it (`currentVisibleItemId != pendingItemId`).
   * Returns updated `(newHomeIndex, newChannelIndex)` for the active sequence.
   */
  fun flushIfLeft(
    currentVisibleItemId: String?,
    homeIds: MutableList<String>,
    homeIndex: Int,
    channelsByApp: MutableMap<String, MutableList<String>>,
    activeChannelAppId: String?,
    channelIndex: Int,
  ): Pair<Int, Int> {
    val targetId = pendingItemId ?: return homeIndex to channelIndex
    if (currentVisibleItemId == targetId) return homeIndex to channelIndex

    var nextHomeIdx = homeIndex
    val hIdx = homeIds.indexOf(targetId)
    val savedHomePos = if (hIdx >= 0) {
      homeIds.removeAt(hIdx)
      if (hIdx < nextHomeIdx) {
        nextHomeIdx = (nextHomeIdx - 1).coerceAtLeast(0)
      } else if (homeIds.isNotEmpty()) {
        nextHomeIdx = nextHomeIdx.coerceIn(0, homeIds.lastIndex)
      } else {
        nextHomeIdx = 0
      }
      hIdx
    } else {
      null
    }

    var nextChanIdx = channelIndex
    val savedChanPositions = linkedMapOf<String, Int>()
    channelsByApp.forEach { (appId, ids) ->
      val cIdx = ids.indexOf(targetId)
      if (cIdx >= 0) {
        savedChanPositions[appId] = cIdx
        ids.removeAt(cIdx)
        if (appId == activeChannelAppId) {
          if (cIdx < nextChanIdx) {
            nextChanIdx = (nextChanIdx - 1).coerceAtLeast(0)
          } else if (ids.isNotEmpty()) {
            nextChanIdx = nextChanIdx.coerceIn(0, ids.lastIndex)
          } else {
            nextChanIdx = 0
          }
        }
      }
    }

    if (savedHomePos != null || savedChanPositions.isNotEmpty()) {
      removedEntry = RemovedEntry(
        itemId = targetId,
        homeIndex = savedHomePos,
        channelPositions = savedChanPositions,
      )
    }
    pendingItemId = null
    return nextHomeIdx to nextChanIdx
  }

  /**
   * Restores [itemId] to its exact previous position in Now and channels if already flushed,
   * or clears [pendingItemId] if still on the frame.
   */
  fun undo(
    itemId: String,
    homeIds: MutableList<String>,
    homeIndex: Int,
    channelsByApp: MutableMap<String, MutableList<String>>,
    activeChannelAppId: String?,
    channelIndex: Int,
  ): Pair<Int, Int> {
    if (pendingItemId == itemId) {
      pendingItemId = null
    }
    val rem = removedEntry
    if (rem == null || rem.itemId != itemId) {
      return homeIndex to channelIndex
    }
    var nextHomeIdx = homeIndex
    rem.homeIndex?.let { pos ->
      if (itemId !in homeIds) {
        val insertAt = pos.coerceIn(0, homeIds.size)
        homeIds.add(insertAt, itemId)
        if (insertAt <= nextHomeIdx) {
          nextHomeIdx++
        }
      }
    }

    var nextChanIdx = channelIndex
    rem.channelPositions.forEach { (appId, pos) ->
      val list = channelsByApp[appId] ?: return@forEach
      if (itemId !in list) {
        val insertAt = pos.coerceIn(0, list.size)
        list.add(insertAt, itemId)
        if (appId == activeChannelAppId && insertAt <= nextChanIdx) {
          nextChanIdx++
        }
      }
    }

    removedEntry = null
    return nextHomeIdx to nextChanIdx
  }

  fun clear() {
    pendingItemId = null
    removedEntry = null
  }
}
