package app.frame.launcher.domain.rules

import app.frame.launcher.data.model.AppEntry
import app.frame.launcher.data.model.MediaItem
import app.frame.launcher.data.model.ProviderMapEntry

data class CinemaFrameTarget(
  val item: MediaItem,
  val index: Int,
  val providers: List<AppEntry>,
  val providerNames: List<String>,
  val backdropPath: String,
  val inChannel: Boolean,
  val channelApp: AppEntry?,
  val isWatched: Boolean,
)

/**
 * §10.3 "Who can be a cinema frame":
 * Only films and series of the TMDB platforms offered by setup (`provider_map.json` streaming
 * entries with TMDB provider IDs, non-aggregator), with their own TMDB textless landscape
 * backdrop, can be cinema frames. Any other app (video/live, music, own-channel apps,
 * content-less) goes to cinema with Now's frames.
 */
object CinemaSequenceRules {

  fun activeSequenceItems(
    inChannel: Boolean,
    homeItems: List<MediaItem>,
    channelItems: List<MediaItem>,
  ): List<MediaItem> = if (inChannel) channelItems else homeItems

  fun resolveBackdropPath(item: MediaItem?): String {
    if (item == null) return ""
    return item.backdropPath.takeIf { it.isNotBlank() } ?: item.ownImageUrl.orEmpty()
  }

  /** IDs of setup-offerable TMDB platforms in `provider_map.json` (§8.12.2 / §10.3). */
  fun tmdbPlatformIds(entries: List<ProviderMapEntry>): Set<String> =
    entries.asSequence()
      .filter { it.isSetupPlatform && it.tmdbProviderIds.isNotEmpty() }
      .mapTo(HashSet()) { it.id }

  /**
   * §10.3 An item without a TMDB id, film/series kind, or TMDB landscape backdrop is never a cinema
   * frame, even if it reaches a sequence another way.
   */
  fun isCinemaFrameItem(item: MediaItem?): Boolean {
    if (item == null) return false
    if (!item.tmdbMatched || (item.tmdbId ?: 0) <= 0 || item.openAppOnly) return false
    if (item.backdropPath.isBlank()) return false
    val kind = LiveDataRules.normalizeKind(item.kind)
    return kind == LiveDataRules.KIND_MOVIE || kind == LiveDataRules.KIND_SERIES
  }

  /** Only eligible cinema items in [items], preserving order. */
  fun cinemaSequenceItems(items: List<MediaItem>): List<MediaItem> =
    items.filter(::isCinemaFrameItem)

  fun firstCinemaFrameIndex(preferredIndex: Int, items: List<MediaItem>): Int? =
    findEligibleIndex(items, preferredIndex, 0 until items.size)

  fun nextCinemaFrameIndex(currentIndex: Int, items: List<MediaItem>): Int? =
    findEligibleIndex(items, currentIndex, 1..items.size)

  private fun findEligibleIndex(
    items: List<MediaItem>,
    startIndex: Int,
    offsetRange: IntRange,
  ): Int? {
    if (items.isEmpty()) return null
    val start = startIndex.coerceIn(0, items.lastIndex)
    for (offset in offsetRange) {
      val idx = (start + offset) % items.size
      if (isCinemaFrameItem(items[idx])) return idx
    }
    return null
  }

  fun isChannelCinemaEligible(
    app: AppEntry?,
    items: List<MediaItem>,
    tmdbPlatformIds: Set<String>,
  ): Boolean = app != null && app.id in tmdbPlatformIds && items.any(::isCinemaFrameItem)

  enum class IdleCinemaSource {
    /** The active sequence's own frames (Now, or an eligible TMDB platform channel). */
    ACTIVE_SEQUENCE,

    /**
     * §10.3: 14 s idle on any non-TMDB app (video/live, music, own-channel, content-less) or an
     * empty / non-TMDB channel starts cinema with Now's frames, from Now's current frame.
     */
    NOW,
  }

  /**
   * Where cinema's frames come from when the idle timer fires. [activeApp] / [activeItems] describe the
   * active sequence: the focused dock app and its preview items, or the open channel; null for Now.
   */
  fun idleCinemaSource(
    activeApp: AppEntry?,
    activeItems: List<MediaItem>,
    tmdbPlatformIds: Set<String>,
  ): IdleCinemaSource =
    if (activeApp != null && !isChannelCinemaEligible(activeApp, activeItems, tmdbPlatformIds)) {
      IdleCinemaSource.NOW
    } else {
      IdleCinemaSource.ACTIVE_SEQUENCE
    }

  fun canStartCinemaFromDock(
    dockApp: AppEntry?,
    dockChannelItems: List<MediaItem>,
    activeSequence: List<MediaItem>,
    nowItems: List<MediaItem> = emptyList(),
    tmdbPlatformIds: Set<String>,
  ): Boolean {
    return when {
      dockApp != null && idleCinemaSource(dockApp, dockChannelItems, tmdbPlatformIds) == IdleCinemaSource.NOW ->
        nowItems.any(::isCinemaFrameItem)
      dockApp != null -> dockChannelItems.any(::isCinemaFrameItem)
      else -> activeSequence.any(::isCinemaFrameItem)
    }
  }

  fun resolveFrameTarget(
    inChannel: Boolean,
    channelApp: AppEntry?,
    homeItems: List<MediaItem>,
    channelItems: List<MediaItem>,
    homeIndex: Int,
    channelIndex: Int,
    visibleApps: List<AppEntry>,
    appsById: Map<String, AppEntry> = emptyMap(),
    watchedIds: Set<String> = emptySet(),
    tmdbPlatformIds: Set<String>? = null,
  ): CinemaFrameTarget? {
    val activeInChannel = inChannel && channelApp != null
    if (activeInChannel && tmdbPlatformIds != null && channelApp.id !in tmdbPlatformIds) {
      return null
    }
    val sequence = activeSequenceItems(activeInChannel, homeItems, channelItems)
    if (sequence.isEmpty()) return null

    val rawIndex = if (activeInChannel) channelIndex else homeIndex
    val safeIndex = firstCinemaFrameIndex(rawIndex, sequence) ?: return null
    val item = sequence[safeIndex]

    val primary = if (activeInChannel) {
      channelApp
    } else {
      CinemaSlateRules.resolvePrimaryApp(item, visibleApps, appsById)
    }
    val providers = CinemaSlateRules.resolveVisibleProviders(
      item = item,
      primaryApp = primary,
      candidateApps = visibleApps,
      appsById = appsById,
    )
    val providerNames = providers.map { it.name }.takeIf { it.isNotEmpty() }
      ?: if (activeInChannel) listOf(channelApp.name) else emptyList()

    return CinemaFrameTarget(
      item = item,
      index = safeIndex,
      providers = providers,
      providerNames = providerNames,
      backdropPath = item.backdropPath,
      inChannel = activeInChannel,
      channelApp = if (activeInChannel) channelApp else null,
      isWatched = item.id in watchedIds,
    )
  }
}
