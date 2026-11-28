package app.frame.launcher.ui.stage

import app.frame.launcher.ui.theme.FrameMotion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Polish item 21: the 14 s idle count starts when the first frame is drawn, not at process start. */
class CinemaIdleFirstFrameTest {

  private fun eligibleWhileEmptyFrame() = CinemaIdleContext(
    prefsHydrated = true,
    firstHomeFrameSettled = true, // an empty frame counts as settled while the catalog loads
    activityResumed = true,
    onboardingOpen = false,
    cinemaMode = false,
    trailerOpen = false,
    isPanelOpen = false,
    isEmptyFrameActive = false,
  )

  @Test
  fun blackLaunchTimeDoesNotCount() {
    var now = 0L
    val tracker = CinemaIdleTracker(nowMs = { now })
    val ctx = eligibleWhileEmptyFrame()
    tracker.syncEligibility(ctx)

    // 12 s of black launch / loading, then the first frame is drawn
    now = 12_000L
    assertTrue(tracker.onFirstFrameDrawn())

    // 13 s after the process started is only 1 s of idle: cinema must not start
    now = 13_000L
    assertEquals(CinemaIdleDecision.Wait(FrameMotion.IDLE_CINEMA_MS - 1_000L), tracker.evaluate(ctx))

    now = 12_000L + FrameMotion.IDLE_CINEMA_MS - 1L
    assertEquals(CinemaIdleDecision.Wait(1L), tracker.evaluate(ctx))
    now = 12_000L + FrameMotion.IDLE_CINEMA_MS
    assertEquals(
      CinemaIdleDecision.EnterCinema(closePanels = false, timeoutMs = FrameMotion.IDLE_CINEMA_MS),
      tracker.evaluate(ctx),
    )
  }

  @Test
  fun firstFrameBaselineMovesOnlyOnce() {
    var now = 1_000L
    val tracker = CinemaIdleTracker(nowMs = { now })
    assertTrue(tracker.onFirstFrameDrawn())
    val seq = tracker.interactionSeq
    now = 5_000L
    assertFalse(tracker.onFirstFrameDrawn())
    assertEquals(seq, tracker.interactionSeq)
    assertEquals(1_000L, tracker.lastInteractionElapsedMs)
  }

  @Test
  fun homeRiseDoesNotCountTowardIdleUntilFullyVisible() {
    var now = 0L
    val tracker = CinemaIdleTracker(nowMs = { now })
    val risingCtx = eligibleWhileEmptyFrame().copy(onboardingOpen = true)
    tracker.syncEligibility(risingCtx)
    assertEquals(CinemaIdleDecision.Disabled, tracker.evaluate(risingCtx))

    // 900 ms home rise completes -> home screen is fully visible at t = 900 ms
    now = 900L
    val visibleCtx = eligibleWhileEmptyFrame().copy(onboardingOpen = false)
    assertTrue(tracker.syncEligibility(visibleCtx))
    assertEquals(CinemaIdleDecision.Wait(FrameMotion.IDLE_CINEMA_MS), tracker.evaluate(visibleCtx))

    now = 900L + FrameMotion.IDLE_CINEMA_MS - 1L
    assertEquals(CinemaIdleDecision.Wait(1L), tracker.evaluate(visibleCtx))

    now = 900L + FrameMotion.IDLE_CINEMA_MS
    assertEquals(
      CinemaIdleDecision.EnterCinema(closePanels = false, timeoutMs = FrameMotion.IDLE_CINEMA_MS),
      tracker.evaluate(visibleCtx),
    )
  }
}
