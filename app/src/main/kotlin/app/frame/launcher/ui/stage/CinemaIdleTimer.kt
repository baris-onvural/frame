package app.frame.launcher.ui.stage

import android.os.SystemClock
import app.frame.launcher.ui.onboarding.SetupStepId
import app.frame.launcher.ui.theme.FrameMotion
import kotlinx.coroutines.delay

/**
 * Inputs that govern §10.3 automatic Cinema Mode idle timing.
 */
data class CinemaIdleContext(
  val prefsHydrated: Boolean,
  val firstHomeFrameSettled: Boolean,
  val activityResumed: Boolean,
  val onboardingOpen: Boolean,
  val cinemaMode: Boolean,
  val trailerOpen: Boolean,
  val isPanelOpen: Boolean,
  val isEmptyFrameActive: Boolean,
  val editModeOpen: Boolean = false,
)

sealed interface CinemaIdleDecision {
  data object Disabled : CinemaIdleDecision
  data class Wait(val remainingMs: Long) : CinemaIdleDecision
  data class EnterCinema(val closePanels: Boolean, val timeoutMs: Long) : CinemaIdleDecision
}

object CinemaIdlePolicy {
  fun fromStageState(
    prefsHydrated: Boolean,
    firstHomeFrameSettled: Boolean,
    activityResumed: Boolean,
    onboardingOpen: Boolean,
    editStep: SetupStepId?,
    homeRiseComplete: Boolean,
    cinemaMode: Boolean,
    trailerOpen: Boolean,
    isPanelOpen: Boolean,
    isEmptyFrameActive: Boolean,
  ): CinemaIdleContext {
    // The Data notice gates any use of Frame (accept-or-don't-use), so even when it is shown on its
    // own after an update it blocks cinema like first-launch setup instead of closing as a panel.
    val isBlockingStep = editStep == null || editStep == SetupStepId.DATA
    val isEditMode = onboardingOpen && !isBlockingStep
    val isSetupOrIntroOpen = (onboardingOpen && isBlockingStep) || !homeRiseComplete
    return CinemaIdleContext(
      prefsHydrated = prefsHydrated,
      firstHomeFrameSettled = firstHomeFrameSettled,
      activityResumed = activityResumed,
      onboardingOpen = isSetupOrIntroOpen,
      cinemaMode = cinemaMode,
      trailerOpen = trailerOpen,
      isPanelOpen = isPanelOpen || isEditMode,
      isEmptyFrameActive = isEmptyFrameActive,
      editModeOpen = isEditMode,
    )
  }

  private fun effectivePanelOpen(context: CinemaIdleContext): Boolean =
    context.isPanelOpen || context.editModeOpen

  fun isSuppressed(context: CinemaIdleContext): Boolean {
    if (!context.prefsHydrated ||
      !context.activityResumed ||
      (context.onboardingOpen && !context.editModeOpen) ||
      context.cinemaMode ||
      context.trailerOpen
    ) {
      return true
    }
    if (!effectivePanelOpen(context) && !context.firstHomeFrameSettled) {
      return true
    }
    return false
  }

  fun timeoutMsFor(context: CinemaIdleContext): Long =
    if (effectivePanelOpen(context)) FrameMotion.IDLE_PANEL_CINEMA_MS else FrameMotion.IDLE_CINEMA_MS

  fun evaluate(
    context: CinemaIdleContext,
    lastInteractionElapsedMs: Long,
    nowElapsedMs: Long,
  ): CinemaIdleDecision {
    if (isSuppressed(context)) return CinemaIdleDecision.Disabled
    val timeoutMs = timeoutMsFor(context)
    val elapsed = (nowElapsedMs - lastInteractionElapsedMs).coerceAtLeast(0L)
    val remaining = timeoutMs - elapsed
    return if (remaining > 0L) {
      CinemaIdleDecision.Wait(remaining)
    } else {
      CinemaIdleDecision.EnterCinema(closePanels = effectivePanelOpen(context), timeoutMs = timeoutMs)
    }
  }
}

/**
 * Stateful monotonic tracker for §10.3 idle timing using elapsedRealtime (immune to wall-clock jumps)
 * and a monotonic interaction sequence so rapid events in the same ms still restart the timer.
 */
class CinemaIdleTracker(
  private val nowMs: () -> Long = { SystemClock.elapsedRealtime() },
) {
  var lastInteractionElapsedMs: Long = nowMs()
    private set
  var interactionSeq: Long = 0L
    private set
  private var wasSuppressed: Boolean = true

  private var firstFrameBaselineSet = false

  /**
   * Item 21: the 14 s idle count starts when the first real home frame is drawn. The black launch (and an
   * empty frame shown while the catalog loads) does not count: the baseline moves to now, once.
   * Returns true when the baseline moved.
   */
  fun onFirstFrameDrawn(): Boolean {
    if (firstFrameBaselineSet) return false
    firstFrameBaselineSet = true
    markInteraction()
    return true
  }

  fun markInteraction(): Long {
    lastInteractionElapsedMs = nowMs()
    interactionSeq++
    return interactionSeq
  }

  /**
   * Resets the idle baseline whenever the UI transitions from a suppressed state (boot loading,
   * onboarding, trailer, backgrounded activity, or Cinema Mode itself) into an eligible state.
   */
  fun syncEligibility(context: CinemaIdleContext): Boolean {
    val suppressed = CinemaIdlePolicy.isSuppressed(context)
    val becameEligible = wasSuppressed && !suppressed
    wasSuppressed = suppressed
    if (becameEligible) {
      markInteraction()
    }
    return becameEligible
  }

  fun evaluate(context: CinemaIdleContext): CinemaIdleDecision =
    CinemaIdlePolicy.evaluate(
      context = context,
      lastInteractionElapsedMs = lastInteractionElapsedMs,
      nowElapsedMs = nowMs(),
    )
}

/**
 * Runs the idle loop until either suppressed or the full idle timeout elapses after the latest interaction.
 */
suspend fun awaitCinemaIdleTrigger(
  tracker: CinemaIdleTracker,
  context: CinemaIdleContext,
  delayFn: suspend (Long) -> Unit = { ms -> delay(ms) },
): CinemaIdleDecision.EnterCinema? {
  while (true) {
    when (val decision = tracker.evaluate(context)) {
      CinemaIdleDecision.Disabled -> return null
      is CinemaIdleDecision.Wait -> delayFn(decision.remainingMs)
      is CinemaIdleDecision.EnterCinema -> return decision
    }
  }
}
