package app.frame.launcher.ui.backdrop

import androidx.compose.animation.core.Easing
import app.frame.launcher.ui.theme.FrameMotion
import kotlin.math.roundToInt

/**
 * Phases of the §5.2 / §10.1 dip-to-black backdrop transition.
 * Only one image ([BackdropDipStateMachine.displayedPath]) is ever active at a time.
 */
enum class DipPhase {
  IDLE,
  FADING_OUT,
  HOLD,
  LOADING,
  FADING_IN,
}

data class DipTiming(
  val outMs: Int,
  val holdMs: Int,
  val inMs: Int,
) {
  companion object {
    val Cinema = DipTiming(
      outMs = FrameMotion.DIP_CINEMA_OUT_MS,
      holdMs = FrameMotion.DIP_CINEMA_HOLD_MS,
      inMs = FrameMotion.DIP_CINEMA_IN_MS,
    )
    val Manual = DipTiming(
      outMs = FrameMotion.DIP_MANUAL_OUT_MS,
      holdMs = FrameMotion.DIP_MANUAL_HOLD_MS,
      inMs = FrameMotion.DIP_MANUAL_IN_MS,
    )
    val Instant = DipTiming(outMs = 0, holdMs = 0, inMs = 0)
  }
}

/**
 * Pure timing state machine for §10.1 dip-to-black full-screen image changes:
 * - Outgoing image fades to 0 before the incoming image starts loading/fading in (never both visible).
 * - Fast presses during [FADING_OUT], [HOLD], or [LOADING] replace [pendingPath] without restarting
 *   the dip timer; intermediate images are neither decoded nor shown.
 */
class BackdropDipStateMachine(
  private val outEasing: Easing = FrameMotion.DipOut,
  private val inEasing: Easing = FrameMotion.DipIn,
) {
  var phase: DipPhase = DipPhase.IDLE
    private set

  var displayedPath: String? = null
    private set

  var pendingPath: String? = null
    private set

  private var activeTiming: DipTiming = DipTiming.Manual
  private var phaseStartMs: Long = 0L
  private var phaseDurationMs: Int = 0
  private var startAlpha: Float = 0f

  fun alphaAt(nowMs: Long): Float {
    return when (phase) {
      DipPhase.IDLE -> if (displayedPath != null) 1f else 0f
      DipPhase.HOLD, DipPhase.LOADING -> 0f
      DipPhase.FADING_OUT -> {
        if (phaseDurationMs <= 0) {
          0f
        } else {
          val t = ((nowMs - phaseStartMs).toFloat() / phaseDurationMs.toFloat()).coerceIn(0f, 1f)
          (startAlpha * (1f - outEasing.transform(t))).coerceIn(0f, 1f)
        }
      }
      DipPhase.FADING_IN -> {
        if (phaseDurationMs <= 0) {
          1f
        } else {
          val t = ((nowMs - phaseStartMs).toFloat() / phaseDurationMs.toFloat()).coerceIn(0f, 1f)
          inEasing.transform(t).coerceIn(0f, 1f)
        }
      }
    }
  }

  /**
   * Advances time-driven phases ([FADING_OUT] -> [HOLD] -> [LOADING] and [FADING_IN] -> [IDLE]).
   */
  fun advance(nowMs: Long) {
    if (phase == DipPhase.FADING_OUT) {
      val outEndMs = phaseStartMs + phaseDurationMs
      if (nowMs >= outEndMs) {
        displayedPath = null
        startAlpha = 0f
        if (activeTiming.holdMs > 0) {
          phase = DipPhase.HOLD
          phaseStartMs = outEndMs
          phaseDurationMs = activeTiming.holdMs
        } else {
          phase = DipPhase.LOADING
          phaseStartMs = outEndMs
          phaseDurationMs = 0
        }
      }
    }

    if (phase == DipPhase.HOLD) {
      val holdEndMs = phaseStartMs + phaseDurationMs
      if (nowMs >= holdEndMs) {
        phase = DipPhase.LOADING
        phaseStartMs = holdEndMs
        phaseDurationMs = 0
      }
    }

    if (phase == DipPhase.FADING_IN) {
      val inEndMs = phaseStartMs + phaseDurationMs
      if (nowMs >= inEndMs) {
        phase = DipPhase.IDLE
        phaseStartMs = inEndMs
        phaseDurationMs = 0
      }
    }
  }

  /**
   * Requests a transition to [path]. Returns true if state changed.
   */
  fun request(
    path: String,
    nowMs: Long,
    timing: DipTiming,
    forceReload: Boolean = false,
  ): Boolean {
    if (path.isBlank()) return false
    advance(nowMs)

    return when (phase) {
      DipPhase.IDLE -> {
        if (displayedPath == path && !forceReload) {
          false
        } else if (displayedPath == null) {
          activeTiming = timing
          pendingPath = path
          phase = DipPhase.LOADING
          phaseStartMs = nowMs
          phaseDurationMs = 0
          startAlpha = 0f
          true
        } else {
          activeTiming = timing
          pendingPath = path
          if (timing.outMs <= 0) {
            displayedPath = null
            startAlpha = 0f
            if (timing.holdMs > 0) {
              phase = DipPhase.HOLD
              phaseStartMs = nowMs
              phaseDurationMs = timing.holdMs
            } else {
              phase = DipPhase.LOADING
              phaseStartMs = nowMs
              phaseDurationMs = 0
            }
          } else {
            phase = DipPhase.FADING_OUT
            startAlpha = 1f
            phaseStartMs = nowMs
            phaseDurationMs = timing.outMs
          }
          true
        }
      }

      DipPhase.FADING_OUT -> {
        if (pendingPath == path && !forceReload) {
          false
        } else {
          pendingPath = path
          activeTiming = timing
          if (timing.outMs <= 0) {
            displayedPath = null
            startAlpha = 0f
            if (timing.holdMs > 0) {
              phase = DipPhase.HOLD
              phaseStartMs = nowMs
              phaseDurationMs = timing.holdMs
            } else {
              phase = DipPhase.LOADING
              phaseStartMs = nowMs
              phaseDurationMs = 0
            }
          }
          // Timer (phaseStartMs / phaseDurationMs) intentionally NOT restarted during the dip.
          true
        }
      }

      DipPhase.HOLD -> {
        if (pendingPath == path && !forceReload) {
          false
        } else {
          pendingPath = path
          activeTiming = timing
          if (timing.holdMs <= 0) {
            phase = DipPhase.LOADING
            phaseStartMs = nowMs
            phaseDurationMs = 0
          }
          // Hold timer intentionally NOT restarted during fast replacement.
          true
        }
      }

      DipPhase.LOADING -> {
        if (pendingPath == path && !forceReload) {
          false
        } else {
          pendingPath = path
          activeTiming = timing
          true
        }
      }

      DipPhase.FADING_IN -> {
        if (displayedPath == path && !forceReload) {
          false
        } else {
          val curAlpha = alphaAt(nowMs)
          activeTiming = timing
          pendingPath = path
          if (curAlpha <= 0.001f || timing.outMs <= 0) {
            displayedPath = null
            startAlpha = 0f
            if (timing.holdMs > 0) {
              phase = DipPhase.HOLD
              phaseStartMs = nowMs
              phaseDurationMs = timing.holdMs
            } else {
              phase = DipPhase.LOADING
              phaseStartMs = nowMs
              phaseDurationMs = 0
            }
          } else {
            phase = DipPhase.FADING_OUT
            startAlpha = curAlpha
            phaseStartMs = nowMs
            phaseDurationMs = (timing.outMs * curAlpha).roundToInt().coerceAtLeast(1)
          }
          true
        }
      }
    }
  }

  /**
   * Notifies that [path] finished loading/decoding. Starts [FADING_IN] if [path] is still the
   * active [pendingPath] in [DipPhase.LOADING].
   */
  fun onImageLoaded(path: String, nowMs: Long): Boolean {
    advance(nowMs)
    if (phase != DipPhase.LOADING || pendingPath != path) return false
    displayedPath = path
    pendingPath = null
    startAlpha = 0f
    if (activeTiming.inMs <= 0) {
      phase = DipPhase.IDLE
      phaseStartMs = nowMs
      phaseDurationMs = 0
    } else {
      phase = DipPhase.FADING_IN
      phaseStartMs = nowMs
      phaseDurationMs = activeTiming.inMs
    }
    return true
  }

  /**
   * Notifies that loading [path] failed. Leaves the screen black in [DipPhase.IDLE].
   */
  fun onImageFailed(path: String): Boolean {
    if (phase != DipPhase.LOADING || pendingPath != path) return false
    displayedPath = null
    pendingPath = null
    startAlpha = 0f
    phase = DipPhase.IDLE
    phaseDurationMs = 0
    return true
  }

  fun clear() {
    displayedPath = null
    pendingPath = null
    startAlpha = 0f
    phase = DipPhase.IDLE
    phaseStartMs = 0L
    phaseDurationMs = 0
  }

  /**
   * Snaps any active dip when reduced-motion (`ANIMATOR_DURATION_SCALE == 0`) is enabled.
   */
  fun snapToInstant(nowMs: Long) {
    activeTiming = DipTiming.Instant
    when (phase) {
      DipPhase.FADING_OUT, DipPhase.HOLD -> {
        displayedPath = null
        startAlpha = 0f
        phase = DipPhase.LOADING
        phaseStartMs = nowMs
        phaseDurationMs = 0
      }
      DipPhase.FADING_IN -> {
        phase = DipPhase.IDLE
        phaseStartMs = nowMs
        phaseDurationMs = 0
      }
      DipPhase.IDLE, DipPhase.LOADING -> Unit
    }
  }
}
