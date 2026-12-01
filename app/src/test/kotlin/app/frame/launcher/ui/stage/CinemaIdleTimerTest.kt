package app.frame.launcher.ui.stage

import app.frame.launcher.ui.onboarding.SetupStepId
import app.frame.launcher.ui.theme.FrameMotion
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CinemaIdleTimerTest {

  private fun normalContext(
    prefsHydrated: Boolean = true,
    firstHomeFrameSettled: Boolean = true,
    activityResumed: Boolean = true,
    onboardingOpen: Boolean = false,
    cinemaMode: Boolean = false,
    trailerOpen: Boolean = false,
    isPanelOpen: Boolean = false,
    isEmptyFrameActive: Boolean = false,
  ) = CinemaIdleContext(
    prefsHydrated = prefsHydrated,
    firstHomeFrameSettled = firstHomeFrameSettled,
    activityResumed = activityResumed,
    onboardingOpen = onboardingOpen,
    cinemaMode = cinemaMode,
    trailerOpen = trailerOpen,
    isPanelOpen = isPanelOpen,
    isEmptyFrameActive = isEmptyFrameActive,
  )

  @Test
  fun normalIdleRequiresFullFourteenSecondsNotThreeToFiveSeconds() = runBlocking {
    var now = 1_000L
    val tracker = CinemaIdleTracker(nowMs = { now })
    val ctx = normalContext()
    tracker.syncEligibility(ctx)

    // 3s, 5s, (IDLE_CINEMA_MS - 1ms) must still wait
    now = 4_000L
    assertEquals(CinemaIdleDecision.Wait(FrameMotion.IDLE_CINEMA_MS - 3_000L), tracker.evaluate(ctx))
    now = 6_000L
    assertEquals(CinemaIdleDecision.Wait(FrameMotion.IDLE_CINEMA_MS - 5_000L), tracker.evaluate(ctx))
    now = 1_000L + FrameMotion.IDLE_CINEMA_MS - 1L
    assertEquals(CinemaIdleDecision.Wait(1L), tracker.evaluate(ctx))

    // Full IDLE_CINEMA_MS triggers cinema mode
    now = 1_000L + FrameMotion.IDLE_CINEMA_MS
    assertEquals(
      CinemaIdleDecision.EnterCinema(closePanels = false, timeoutMs = FrameMotion.IDLE_CINEMA_MS),
      tracker.evaluate(ctx),
    )

    // awaitCinemaIdleTrigger loops accurately with virtual clock
    tracker.markInteraction()
    val waits = mutableListOf<Long>()
    val decision = awaitCinemaIdleTrigger(tracker, ctx) { ms ->
      waits += ms
      now += ms
    }
    assertEquals(listOf(FrameMotion.IDLE_CINEMA_MS), waits)
    assertEquals(CinemaIdleDecision.EnterCinema(closePanels = false, timeoutMs = FrameMotion.IDLE_CINEMA_MS), decision)
  }

  @Test
  fun keyInputMidCountdownResetsFullIdleTimer() = runBlocking {
    var now = 0L
    val tracker = CinemaIdleTracker(nowMs = { now })
    val ctx = normalContext()
    tracker.syncEligibility(ctx)

    // Simulate user pressing a key at 10s (and releasing at 10.2s)
    var step = 0
    val decision = awaitCinemaIdleTrigger(tracker, ctx) { ms ->
      step++
      if (step == 1) {
        // After 10s, user presses a key
        now += 10_000L
        tracker.markInteraction()
        now += 200L
        tracker.markInteraction()
      } else {
        now += ms
      }
    }
    assertEquals(10_200L + FrameMotion.IDLE_CINEMA_MS, now)
    assertEquals(CinemaIdleDecision.EnterCinema(closePanels = false, timeoutMs = FrameMotion.IDLE_CINEMA_MS), decision)
  }

  @Test
  fun coldStartLoadingDoesNotBurnIdleBudgetBeforeFirstFrameSettles() {
    var now = 0L
    val tracker = CinemaIdleTracker(nowMs = { now })

    // Boot takes 10 seconds before prefsHydrated & firstHomeFrameSettled become true
    val loadingCtx = normalContext(prefsHydrated = false, firstHomeFrameSettled = false)
    assertFalse(tracker.syncEligibility(loadingCtx))
    assertEquals(CinemaIdleDecision.Disabled, tracker.evaluate(loadingCtx))

    now = 10_000L
    val stillWaitingBackdrop = normalContext(prefsHydrated = true, firstHomeFrameSettled = false)
    assertFalse(tracker.syncEligibility(stillWaitingBackdrop))
    assertEquals(CinemaIdleDecision.Disabled, tracker.evaluate(stillWaitingBackdrop))

    // At t=11_000ms the first home frame settles -> eligibility resets baseline to 11_000ms
    now = 11_000L
    val settledCtx = normalContext(prefsHydrated = true, firstHomeFrameSettled = true)
    assertTrue(tracker.syncEligibility(settledCtx))

    // 4 seconds after settling (t=15_000ms), IDLE_CINEMA_MS - 4s must still remain
    now = 15_000L
    assertEquals(CinemaIdleDecision.Wait(FrameMotion.IDLE_CINEMA_MS - 4_000L), tracker.evaluate(settledCtx))

    // Only at t=11_000ms + IDLE_CINEMA_MS does cinema mode trigger
    now = 11_000L + FrameMotion.IDLE_CINEMA_MS
    assertEquals(
      CinemaIdleDecision.EnterCinema(closePanels = false, timeoutMs = FrameMotion.IDLE_CINEMA_MS),
      tracker.evaluate(settledCtx),
    )
  }

  @Test
  fun pauseResumeOnboardingAndTrailerSuppressAndResetOnReturn() = runBlocking {
    var now = 0L
    val tracker = CinemaIdleTracker(nowMs = { now })
    val normal = normalContext()
    tracker.syncEligibility(normal)

    // User leaves for another app at t=12s, returns at t=60s -> must NOT trigger immediately on resume
    now = 12_000L
    val paused = normalContext(activityResumed = false)
    assertFalse(tracker.syncEligibility(paused))
    assertNull(awaitCinemaIdleTrigger(tracker, paused) { now += it })

    now = 60_000L
    assertTrue(tracker.syncEligibility(normal))
    assertEquals(CinemaIdleDecision.Wait(FrameMotion.IDLE_CINEMA_MS), tracker.evaluate(normal))

    // Onboarding or trailer open suppresses and resets baseline when closed
    now = 70_000L
    val inTrailer = normalContext(trailerOpen = true)
    assertFalse(tracker.syncEligibility(inTrailer))
    assertEquals(CinemaIdleDecision.Disabled, tracker.evaluate(inTrailer))

    now = 95_000L
    assertTrue(tracker.syncEligibility(normal))
    assertEquals(CinemaIdleDecision.Wait(FrameMotion.IDLE_CINEMA_MS), tracker.evaluate(normal))
  }

  @Test
  fun openPanelUsesSixtySecondsAndEmptyFrameArmsFourteenSeconds() = runBlocking {
    var now = 0L
    val tracker = CinemaIdleTracker(nowMs = { now })
    val panelCtx = normalContext(isPanelOpen = true)
    assertTrue(tracker.syncEligibility(panelCtx))

    now = 14_000L
    assertEquals(CinemaIdleDecision.Wait(46_000L), tracker.evaluate(panelCtx))

    now = 60_000L
    assertEquals(
      CinemaIdleDecision.EnterCinema(closePanels = true, timeoutMs = FrameMotion.IDLE_PANEL_CINEMA_MS),
      tracker.evaluate(panelCtx),
    )

    // Empty frame no longer suppresses the idle timer: transitioning into an empty frame arms 14 s
    val emptyTracker = CinemaIdleTracker(nowMs = { now })
    val emptyCtx = normalContext(isPanelOpen = false, isEmptyFrameActive = true)
    assertTrue(emptyTracker.syncEligibility(emptyCtx))
    assertEquals(CinemaIdleDecision.Wait(FrameMotion.IDLE_CINEMA_MS), emptyTracker.evaluate(emptyCtx))

    val decision = awaitCinemaIdleTrigger(emptyTracker, emptyCtx) { ms -> now += ms }
    assertEquals(
      CinemaIdleDecision.EnterCinema(closePanels = false, timeoutMs = FrameMotion.IDLE_CINEMA_MS),
      decision,
    )

    // Other suppressions remain active even on an empty frame
    assertEquals(CinemaIdleDecision.Disabled, emptyTracker.evaluate(emptyCtx.copy(cinemaMode = true)))
    assertEquals(CinemaIdleDecision.Disabled, emptyTracker.evaluate(emptyCtx.copy(trailerOpen = true)))
    assertEquals(CinemaIdleDecision.Disabled, emptyTracker.evaluate(emptyCtx.copy(onboardingOpen = true)))
    assertEquals(CinemaIdleDecision.Disabled, emptyTracker.evaluate(emptyCtx.copy(activityResumed = false)))
    assertEquals(CinemaIdleDecision.Disabled, emptyTracker.evaluate(emptyCtx.copy(prefsHydrated = false)))
  }

  @Test
  fun framePanelEditScreensUseSixtySecondPanelIdleAndAreNotSuppressed() = runBlocking {
    val editSteps = listOf(
      SetupStepId.PLATFORMS,
      SetupStepId.LANGUAGES,
      SetupStepId.ACCOUNT,
      SetupStepId.PERMISSION,
    )
    for (step in editSteps) {
      var now = 1_000L
      val tracker = CinemaIdleTracker(nowMs = { now })
      val editCtx = CinemaIdlePolicy.fromStageState(
        prefsHydrated = true,
        firstHomeFrameSettled = true,
        activityResumed = true,
        onboardingOpen = true,
        editStep = step,
        homeRiseComplete = true,
        cinemaMode = false,
        trailerOpen = false,
        isPanelOpen = true,
        isEmptyFrameActive = false,
      )
      assertFalse(editCtx.onboardingOpen)
      assertTrue(editCtx.isPanelOpen)
      assertTrue(editCtx.editModeOpen)
      assertTrue(tracker.syncEligibility(editCtx))
      assertEquals(CinemaIdleDecision.Wait(FrameMotion.IDLE_PANEL_CINEMA_MS), tracker.evaluate(editCtx))

      now += 14_000L
      assertEquals(CinemaIdleDecision.Wait(46_000L), tracker.evaluate(editCtx))

      val decision = awaitCinemaIdleTrigger(tracker, editCtx) { ms -> now += ms }
      assertEquals(
        CinemaIdleDecision.EnterCinema(closePanels = true, timeoutMs = FrameMotion.IDLE_PANEL_CINEMA_MS),
        decision,
      )
    }

    // First-launch setup (editStep == null) and pre-home-rise remain suppressed
    val firstLaunchCtx = CinemaIdlePolicy.fromStageState(
      prefsHydrated = true,
      firstHomeFrameSettled = true,
      activityResumed = true,
      onboardingOpen = true,
      editStep = null,
      homeRiseComplete = true,
      cinemaMode = false,
      trailerOpen = false,
      isPanelOpen = false,
      isEmptyFrameActive = false,
    )
    assertTrue(firstLaunchCtx.onboardingOpen)
    assertEquals(CinemaIdleDecision.Disabled, CinemaIdlePolicy.evaluate(firstLaunchCtx, 0L, 120_000L))

    val preRiseCtx = CinemaIdlePolicy.fromStageState(
      prefsHydrated = true,
      firstHomeFrameSettled = true,
      activityResumed = true,
      onboardingOpen = false,
      editStep = null,
      homeRiseComplete = false,
      cinemaMode = false,
      trailerOpen = false,
      isPanelOpen = false,
      isEmptyFrameActive = false,
    )
    assertEquals(CinemaIdleDecision.Disabled, CinemaIdlePolicy.evaluate(preRiseCtx, 0L, 120_000L))

    // The standalone Data notice after an update (TV, 2026-12-01: cinema closed it after 60 s) is blocking.
    val dataNoticeCtx = CinemaIdlePolicy.fromStageState(
      prefsHydrated = true,
      firstHomeFrameSettled = true,
      activityResumed = true,
      onboardingOpen = true,
      editStep = SetupStepId.DATA,
      homeRiseComplete = true,
      cinemaMode = false,
      trailerOpen = false,
      isPanelOpen = false,
      isEmptyFrameActive = false,
    )
    assertTrue(dataNoticeCtx.onboardingOpen)
    assertEquals(CinemaIdleDecision.Disabled, CinemaIdlePolicy.evaluate(dataNoticeCtx, 0L, 600_000L))
  }
}
