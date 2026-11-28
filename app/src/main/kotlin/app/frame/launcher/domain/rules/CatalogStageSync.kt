package app.frame.launcher.domain.rules

import app.frame.launcher.data.model.LiveCatalog

/**
 * Coordinates syncing UI display order (`homeOrderIds`, `channelOrderMap`) with incoming
 * [LiveCatalog] emissions.
 *
 * - A real new sync (`generatedAtEpochMs` changed), a language/signature change
 *   (`languageSignature` changed), or an empty UI sequence resets order and clears user overrides.
 * - A same-sync, same-language stage update (`revision` changed) merges without resetting:
 *   frames already in `homeOrderIds` keep their positions so the focused frame never jumps,
 *   new Now items are appended in catalog order, empty or shorter channels are filled, and user
 *   overrides survive.
 */
object CatalogStageSync {

  data class SyncResult(
    val homeOrderIds: List<String>,
    val channelOrderMap: Map<String, List<String>>,
    val clearUserOverrides: Boolean,
  )

  fun sync(
    syncedGenMs: Long,
    syncedLangSig: String,
    syncedRevision: Long,
    currentHomeOrderIds: List<String>,
    currentChannelOrderMap: Map<String, List<String>>,
    incoming: LiveCatalog,
    watchedExcludedIds: Set<String> = emptySet(),
  ): SyncResult? {
    val isFullReset = syncedGenMs != incoming.generatedAtEpochMs ||
      syncedLangSig != incoming.languageSignature ||
      currentHomeOrderIds.isEmpty()

    if (isFullReset) {
      val channels = linkedMapOf<String, List<String>>()
      incoming.apps.forEach { app ->
        channels[app.id] = app.itemIds
      }
      return SyncResult(
        homeOrderIds = incoming.homeItemIds,
        channelOrderMap = channels,
        clearUserOverrides = true,
      )
    }

    if (syncedRevision == incoming.revision) {
      return null
    }

    val validItemIds = if (incoming.items.isNotEmpty()) {
      incoming.items.mapTo(mutableSetOf()) { it.id }
    } else {
      null
    }

    val mergedHome = mergeSequence(
      existing = currentHomeOrderIds,
      incoming = incoming.homeItemIds,
      validItemIds = validItemIds,
      excludedNewIds = watchedExcludedIds,
    )

    val mergedChannels = linkedMapOf<String, List<String>>()
    incoming.apps.forEach { app ->
      val existing = currentChannelOrderMap[app.id].orEmpty()
      mergedChannels[app.id] = mergeSequence(
        existing = existing,
        incoming = app.itemIds,
        validItemIds = validItemIds,
        excludedNewIds = watchedExcludedIds,
      )
    }

    return SyncResult(
      homeOrderIds = mergedHome,
      channelOrderMap = mergedChannels,
      clearUserOverrides = false,
    )
  }

  private fun mergeSequence(
    existing: List<String>,
    incoming: List<String>,
    validItemIds: Set<String>?,
    excludedNewIds: Set<String>,
  ): List<String> {
    val keptExisting = if (validItemIds != null) {
      existing.filter { it in validItemIds }
    } else {
      existing
    }
    val seen = keptExisting.toMutableSet()
    val merged = ArrayList<String>(keptExisting.size + incoming.size)
    merged.addAll(keptExisting)
    for (id in incoming) {
      if (id !in excludedNewIds && seen.add(id)) {
        merged.add(id)
      }
    }
    return merged
  }
}
