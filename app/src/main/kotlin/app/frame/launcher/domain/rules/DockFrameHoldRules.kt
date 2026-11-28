package app.frame.launcher.domain.rules

import app.frame.launcher.data.model.AppEntry
import app.frame.launcher.data.model.MediaItem

/**
 * Target frame content when the dock is open (§8.5):
 * - [Empty]: empty frame overlay (`app != null` for a content-less dock app; `app == null` for no-internet).
 * - [Preview]: backdrop / own-image preview for [item] at [backdropPath].
 * - [None]: no content available.
 */
sealed interface DockFrameTarget {
  data class Empty(val app: AppEntry?) : DockFrameTarget

  data class Preview(
    val item: MediaItem,
    val backdropPath: String,
    val isOwnImage: Boolean,
  ) : DockFrameTarget

  data object None : DockFrameTarget
}

/**
 * §8.5 Moving between apps never shows a frame that belongs to something else:
 * - While [focused] is a [DockFrameTarget.Preview] whose image is not decoded in memory yet
 *   ([isTargetReady] == false and [targetLoadFailed] == false), keep [current] (the previous empty
 *   overlay or previous app's preview) until the new image is decoded, then let the normal dip
 *   change it.
 * - If [current] is a [DockFrameTarget.Preview] whose image has not even become visible on screen
 *   yet ([displayedBackdropPath] != `current.backdropPath`, e.g. mid-dip fast navigation), advance
 *   to [focused] so the dip machine replaces its pending target and never reveals the skipped
 *   intermediate image.
 * - [DockFrameTarget.Empty] has no image to decode and takes effect immediately.
 */
object DockFrameHoldRules {
  fun targetKey(target: DockFrameTarget): String = when (target) {
    is DockFrameTarget.Empty -> "empty:${target.app?.id ?: "_internet"}"
    is DockFrameTarget.Preview ->
      "preview:${target.item.id}:${target.backdropPath}:${target.isOwnImage}:${target.item.ownImageCropAspectRatio}"
    DockFrameTarget.None -> "none"
  }

  fun resolve(
    current: DockFrameTarget?,
    focused: DockFrameTarget,
    isTargetReady: Boolean,
    targetLoadFailed: Boolean = false,
    displayedBackdropPath: String? = null,
  ): DockFrameTarget {
    if (current == null || current == focused) return focused
    return when (focused) {
      is DockFrameTarget.Empty,
      DockFrameTarget.None,
      -> focused

      is DockFrameTarget.Preview -> {
        if (isTargetReady || targetLoadFailed) {
          focused
        } else {
          val currentIsOnScreen = when (current) {
            is DockFrameTarget.Empty -> true
            is DockFrameTarget.Preview ->
              current.backdropPath == focused.backdropPath ||
                displayedBackdropPath == current.backdropPath
            DockFrameTarget.None -> false
          }
          if (currentIsOnScreen) current else focused
        }
      }
    }
  }
}
