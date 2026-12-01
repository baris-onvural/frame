package app.frame.launcher.domain.rules

/** Delay after `ACTION_SCREEN_ON` before inspecting foreground package via UsageStats (§10.5). */
const val WAKE_CHECK_DELAY_MS = 1_500L

/** Maximum time after wake resume before Frame gives up if no opaque frame was drawn (§10.5). */
const val WAKE_RESCUE_TIMEOUT_MS = 3_000L

/** Hard limit after `ACTION_SCREEN_ON` after which the wake cover overlay is always removed (§10.5). */
const val WAKE_COVER_TIMEOUT_MS = 4_000L

const val WAKE_COVER_REASON_USAGE_ACCESS = "usage_access"
const val WAKE_COVER_REASON_FRAME_IN_FRONT = "frame_in_front"
const val WAKE_COVER_REASON_INTRO_DRAWN = "intro_drawn"
const val WAKE_COVER_REASON_NO_OP = "no_op"
const val WAKE_COVER_REASON_NO_LAUNCH = "no_launch"
const val WAKE_COVER_REASON_INELIGIBLE = "ineligible"
const val WAKE_COVER_REASON_TIMEOUT = "timeout"
const val WAKE_COVER_REASON_SCREEN_OFF = "screen_off"
const val WAKE_COVER_REASON_RESCUE = "rescue"

/** Matches `android.app.usage.UsageEvents.Event.ACTIVITY_RESUMED`. */
const val USAGE_EVENT_ACTIVITY_RESUMED = 1

enum class WakeDecision {
  PLAY_INTRO,
  DO_NOTHING,
}

data class WakeDecisionInput(
  val framePackage: String,
  val hasUsageAccess: Boolean,
  val prevForegroundPackage: String?,
  val nowForegroundPackage: String?,
  val wasFrameInFront: Boolean,
)

data class UsageEventSnapshot(
  val eventType: Int,
  val packageName: String?,
  val timeStampMs: Long,
)

/**
 * Pure wake decision (§10.5 "Turning on = launching", with the cast exception):
 * - No `PACKAGE_USAGE_STATS` access: do nothing, except when Frame itself was in front.
 * - With access: play intro when the foreground package 1.5 s after screen-on is Frame itself
 *   or matches the foreground package remembered at screen-off (a plain resume).
 * - If a different package came to the front (cast, HDMI-CEC, another app's own wake): do nothing.
 */
fun decideWakeAction(input: WakeDecisionInput): WakeDecision {
  if (!input.hasUsageAccess) {
    return if (input.wasFrameInFront) WakeDecision.PLAY_INTRO else WakeDecision.DO_NOTHING
  }
  val prev = input.prevForegroundPackage?.trim()?.takeIf { it.isNotEmpty() }
  val now = input.nowForegroundPackage?.trim()?.takeIf { it.isNotEmpty() }
  return when {
    now == input.framePackage -> WakeDecision.PLAY_INTRO
    prev != null && now == prev -> WakeDecision.PLAY_INTRO
    else -> WakeDecision.DO_NOTHING
  }
}

/**
 * Pure gate for immediate self-wake intro (§10.5):
 * when Frame itself was in front at screen-off, there is no cast ambiguity,
 * so the intro starts immediately without the 1.5 s usage check.
 */
fun shouldSkipWakeCheckForFrameInFront(
  wasFrameInFrontAtScreenOff: Boolean,
  frameInFront: Boolean,
  isFrameResumed: Boolean,
): Boolean = (wasFrameInFrontAtScreenOff && frameInFront) || isFrameResumed

/**
 * Pure gate for starting the wake intro on `MainActivity.onResume()` when Frame was in front
 * at screen-off and resumes before `ACTION_SCREEN_ON` arrives.
 */
fun shouldStartSelfWakeIntroOnResume(
  pendingSelfWakeIntro: Boolean,
  onboarded: Boolean,
): Boolean = pendingSelfWakeIntro && onboarded

/**
 * Picks the package name of the most recent `ACTIVITY_RESUMED` event by timestamp.
 */
fun selectLatestForegroundPackage(events: Iterable<UsageEventSnapshot>): String? {
  var latestPackage: String? = null
  var latestTimeMs = Long.MIN_VALUE
  for (event in events) {
    if (event.eventType != USAGE_EVENT_ACTIVITY_RESUMED) continue
    val pkg = event.packageName?.trim()?.takeIf { it.isNotEmpty() } ?: continue
    if (event.timeStampMs >= latestTimeMs) {
      latestTimeMs = event.timeStampMs
      latestPackage = pkg
    }
  }
  return latestPackage
}

enum class WakeRescueDecision {
  NONE,
  WAIT,
  RESCUE,
}

data class WakeRescueInput(
  val awaitingOpaqueFrame: Boolean,
  val isResumed: Boolean,
  val hasDrawnOpaqueFrame: Boolean,
  val elapsedSinceResumeMs: Long,
  val timeoutMs: Long = WAKE_RESCUE_TIMEOUT_MS,
)

/**
 * An opaque wake frame counts only once an opaque layer has drawn and been committed.
 */
fun isWakeOpaqueFrameCommitted(opaqueLayerDrawn: Boolean, frameCommitted: Boolean): Boolean {
  return opaqueLayerDrawn && frameCommitted
}

/**
 * Pure wake self-rescue decision (§10.5):
 * If Frame was launched for wake, is currently resumed, and has not committed an opaque frame
 * within [WakeRescueInput.timeoutMs] (3 s), rescue by finishing intro state and moving task to back.
 */
fun decideWakeRescue(input: WakeRescueInput): WakeRescueDecision {
  if (!input.awaitingOpaqueFrame || input.hasDrawnOpaqueFrame || !input.isResumed) {
    return WakeRescueDecision.NONE
  }
  return if (input.elapsedSinceResumeMs >= input.timeoutMs) {
    WakeRescueDecision.RESCUE
  } else {
    WakeRescueDecision.WAIT
  }
}

data class WakeCoverShowInput(
  val canDrawOverlays: Boolean,
  val hasUsageAccess: Boolean,
  val wasFrameInFront: Boolean,
)

data class WakeCoverAtScreenOffInput(
  val canDrawOverlays: Boolean,
  val hasUsageAccess: Boolean,
  val isFrameInFront: Boolean,
)

/**
 * Pure gate for showing the wake cover on `ACTION_SCREEN_ON` (§10.5 "Cover while deciding"):
 * shown only when overlay permission is granted and taking over is still possible
 * (usage access is granted, or Frame itself was in front).
 */
fun shouldShowWakeCover(input: WakeCoverShowInput): Boolean {
  if (!input.canDrawOverlays) return false
  return input.hasUsageAccess || input.wasFrameInFront
}

/**
 * Pure gate for showing the `FrameWakeCover` system overlay at `ACTION_SCREEN_OFF` (§10.5):
 * only when another app is in front (`!isFrameInFront`) and wake takeover is possible
 * (same gate as [shouldShowWakeCover]: overlay permission + usage access).
 * When Frame itself is in front, Frame switches its own window to the intro waiting state instead.
 */
fun shouldShowWakeCoverAtScreenOff(input: WakeCoverAtScreenOffInput): Boolean {
  if (input.isFrameInFront) return false
  return shouldShowWakeCover(
    WakeCoverShowInput(
      canDrawOverlays = input.canDrawOverlays,
      hasUsageAccess = input.hasUsageAccess,
      wasFrameInFront = false,
    ),
  )
}

enum class WakeCoverPhase {
  IDLE,
  WAITING_DECISION,
  AWAITING_INTRO_FRAME,
}

enum class WakeCoverAction {
  NONE,
  SHOW,
  AWAIT_INTRO_FRAME,
  REMOVE,
}

data class WakeCoverTransition(
  val nextPhase: WakeCoverPhase,
  val action: WakeCoverAction,
  val reason: String? = null,
)

sealed interface WakeCoverEvent {
  data class ScreenOffCover(val showInput: WakeCoverAtScreenOffInput) : WakeCoverEvent
  data class ScreenOn(val showInput: WakeCoverShowInput) : WakeCoverEvent
  data class DecisionResolved(
    val decision: WakeDecision,
    val launchDispatched: Boolean,
  ) : WakeCoverEvent
  data object IntroFrameCommitted : WakeCoverEvent
  data object Timeout : WakeCoverEvent
  data object ScreenOff : WakeCoverEvent
  data object RescueTriggered : WakeCoverEvent
}

/**
 * Pure cover lifecycle reducer (§10.5 "Cover while deciding"):
 * - `ScreenOffCover`: show if another app is in front and takeover is possible; otherwise remove any active cover.
 * - `ScreenOn`: show if eligible; if ineligible while an old cover was still up, remove it.
 * - `DecisionResolved`: keep waiting for `IntroFrameCommitted` if taking over and launched;
 *   otherwise remove immediately (`no_op` / `no_launch`).
 * - `IntroFrameCommitted`: remove once `AWAITING_INTRO_FRAME` completes (`intro_drawn`).
 * - `Timeout` / `ScreenOff` / `RescueTriggered`: remove unconditionally if currently active.
 */
fun reduceWakeCover(phase: WakeCoverPhase, event: WakeCoverEvent): WakeCoverTransition {
  return when (event) {
    is WakeCoverEvent.ScreenOffCover -> {
      if (shouldShowWakeCoverAtScreenOff(event.showInput)) {
        WakeCoverTransition(
          nextPhase = WakeCoverPhase.WAITING_DECISION,
          action = WakeCoverAction.SHOW,
          reason = WAKE_COVER_REASON_USAGE_ACCESS,
        )
      } else {
        removeIfActive(phase, WAKE_COVER_REASON_SCREEN_OFF)
      }
    }
    is WakeCoverEvent.ScreenOn -> {
      if (shouldShowWakeCover(event.showInput)) {
        val reason = if (event.showInput.hasUsageAccess) {
          WAKE_COVER_REASON_USAGE_ACCESS
        } else {
          WAKE_COVER_REASON_FRAME_IN_FRONT
        }
        WakeCoverTransition(
          nextPhase = WakeCoverPhase.WAITING_DECISION,
          action = WakeCoverAction.SHOW,
          reason = reason,
        )
      } else if (phase != WakeCoverPhase.IDLE) {
        WakeCoverTransition(
          nextPhase = WakeCoverPhase.IDLE,
          action = WakeCoverAction.REMOVE,
          reason = WAKE_COVER_REASON_INELIGIBLE,
        )
      } else {
        WakeCoverTransition(nextPhase = WakeCoverPhase.IDLE, action = WakeCoverAction.NONE)
      }
    }
    is WakeCoverEvent.DecisionResolved -> {
      if (phase != WakeCoverPhase.WAITING_DECISION) {
        WakeCoverTransition(nextPhase = phase, action = WakeCoverAction.NONE)
      } else if (event.decision == WakeDecision.PLAY_INTRO && event.launchDispatched) {
        WakeCoverTransition(
          nextPhase = WakeCoverPhase.AWAITING_INTRO_FRAME,
          action = WakeCoverAction.AWAIT_INTRO_FRAME,
        )
      } else {
        val reason = if (event.decision == WakeDecision.DO_NOTHING) {
          WAKE_COVER_REASON_NO_OP
        } else {
          WAKE_COVER_REASON_NO_LAUNCH
        }
        WakeCoverTransition(
          nextPhase = WakeCoverPhase.IDLE,
          action = WakeCoverAction.REMOVE,
          reason = reason,
        )
      }
    }
    WakeCoverEvent.IntroFrameCommitted -> {
      if (phase == WakeCoverPhase.AWAITING_INTRO_FRAME) {
        WakeCoverTransition(
          nextPhase = WakeCoverPhase.IDLE,
          action = WakeCoverAction.REMOVE,
          reason = WAKE_COVER_REASON_INTRO_DRAWN,
        )
      } else {
        WakeCoverTransition(nextPhase = phase, action = WakeCoverAction.NONE)
      }
    }
    WakeCoverEvent.Timeout -> removeIfActive(phase, WAKE_COVER_REASON_TIMEOUT)
    WakeCoverEvent.ScreenOff -> removeIfActive(phase, WAKE_COVER_REASON_SCREEN_OFF)
    WakeCoverEvent.RescueTriggered -> removeIfActive(phase, WAKE_COVER_REASON_RESCUE)
  }
}

private fun removeIfActive(phase: WakeCoverPhase, reason: String): WakeCoverTransition {
  return if (phase != WakeCoverPhase.IDLE) {
    WakeCoverTransition(
      nextPhase = WakeCoverPhase.IDLE,
      action = WakeCoverAction.REMOVE,
      reason = reason,
    )
  } else {
    WakeCoverTransition(nextPhase = WakeCoverPhase.IDLE, action = WakeCoverAction.NONE)
  }
}
