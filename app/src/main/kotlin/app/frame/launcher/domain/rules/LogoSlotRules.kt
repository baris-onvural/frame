package app.frame.launcher.domain.rules

import androidx.compose.runtime.compositionLocalOf

/**
 * §9.1 Source order, item 3 / §8.15: the three states of an app logo slot.
 * The name is written as text only for [None]; [Loading] draws an empty slot of the expected size.
 */
sealed interface LogoSlotState {
  data object Loading : LogoSlotState
  data class Ready(val profile: LogoProfile) : LogoSlotState
  data object None : LogoSlotState
}

object LogoSlotRules {
  /**
   * [profile] is the analysed logo (if any); [concluded] is true once the analysis finished for this app
   * (the `.ad` marker or a failed extraction counts as concluded). A cache miss that is not concluded yet is loading.
   */
  fun resolve(profile: LogoProfile?, concluded: Boolean): LogoSlotState = when {
    profile != null -> LogoSlotState.Ready(profile)
    concluded -> LogoSlotState.None
    else -> LogoSlotState.Loading
  }

  /** Text stands in for a logo only when the analysis concluded there is none. */
  fun drawsName(state: LogoSlotState): Boolean = state == LogoSlotState.None

  /** Dock apps first, then the first frame's provider row, then the rest; each id once, order kept. */
  fun analysisOrder(dockIds: List<String>, firstFrameProviderIds: List<String>, allIds: List<String>): List<String> =
    (dockIds + firstFrameProviderIds + allIds).distinct()

  /** Number of ids in the priority head of [analysisOrder] (dock + first-frame providers). */
  fun priorityCount(dockIds: List<String>, firstFrameProviderIds: List<String>): Int =
    (dockIds + firstFrameProviderIds).distinct().size

  /** Upper bound the first home frame waits for the priority profiles. */
  const val PRIORITY_WAIT_MS = 300L

  /** Bounded parallelism of the background analysis. */
  const val BACKGROUND_PARALLELISM = 4
}

/** App ids whose logo analysis concluded with no logo (text may be drawn for these). */
val LocalLogoNoneIds = compositionLocalOf<Set<String>> { emptySet() }
