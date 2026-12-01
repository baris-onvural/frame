package app.frame.launcher.domain.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WakeDecisionRulesTest {

  private val framePkg = "app.frame.launcher"
  private val youtubePkg = "com.google.android.youtube.tv"
  private val netflixPkg = "com.netflix.ninja"
  private val castPkg = "com.google.android.apps.mediashell"

  @Test
  fun wakeDelay_isOneAndHalfSeconds() {
    assertEquals(1_500L, WAKE_CHECK_DELAY_MS)
  }

  @Test
  fun plainResumeOfAnotherApp_playsIntro() {
    val decision = decideWakeAction(
      WakeDecisionInput(
        framePackage = framePkg,
        hasUsageAccess = true,
        prevForegroundPackage = youtubePkg,
        nowForegroundPackage = youtubePkg,
        wasFrameInFront = false,
      ),
    )
    assertEquals(WakeDecision.PLAY_INTRO, decision)
  }

  @Test
  fun frameItselfInFrontAtWake_playsIntro_whetherPrevWasFrameOrOtherOrUnknown() {
    assertEquals(
      WakeDecision.PLAY_INTRO,
      decideWakeAction(
        WakeDecisionInput(
          framePackage = framePkg,
          hasUsageAccess = true,
          prevForegroundPackage = framePkg,
          nowForegroundPackage = framePkg,
          wasFrameInFront = true,
        ),
      ),
    )
    assertEquals(
      WakeDecision.PLAY_INTRO,
      decideWakeAction(
        WakeDecisionInput(
          framePackage = framePkg,
          hasUsageAccess = true,
          prevForegroundPackage = youtubePkg,
          nowForegroundPackage = framePkg,
          wasFrameInFront = false,
        ),
      ),
    )
    assertEquals(
      WakeDecision.PLAY_INTRO,
      decideWakeAction(
        WakeDecisionInput(
          framePackage = framePkg,
          hasUsageAccess = true,
          prevForegroundPackage = null,
          nowForegroundPackage = framePkg,
          wasFrameInFront = false,
        ),
      ),
    )
  }

  @Test
  fun differentPackageCameToFront_doesNothing_evenIfFrameWasInFront() {
    assertEquals(
      WakeDecision.DO_NOTHING,
      decideWakeAction(
        WakeDecisionInput(
          framePackage = framePkg,
          hasUsageAccess = true,
          prevForegroundPackage = youtubePkg,
          nowForegroundPackage = netflixPkg,
          wasFrameInFront = false,
        ),
      ),
    )
    assertEquals(
      WakeDecision.DO_NOTHING,
      decideWakeAction(
        WakeDecisionInput(
          framePackage = framePkg,
          hasUsageAccess = true,
          prevForegroundPackage = framePkg,
          nowForegroundPackage = castPkg,
          wasFrameInFront = true,
        ),
      ),
    )
  }

  @Test
  fun withUsageAccess_missingPrevOrNowForNonFrame_doesNothing() {
    assertEquals(
      WakeDecision.DO_NOTHING,
      decideWakeAction(
        WakeDecisionInput(
          framePackage = framePkg,
          hasUsageAccess = true,
          prevForegroundPackage = null,
          nowForegroundPackage = youtubePkg,
          wasFrameInFront = false,
        ),
      ),
    )
    assertEquals(
      WakeDecision.DO_NOTHING,
      decideWakeAction(
        WakeDecisionInput(
          framePackage = framePkg,
          hasUsageAccess = true,
          prevForegroundPackage = youtubePkg,
          nowForegroundPackage = null,
          wasFrameInFront = false,
        ),
      ),
    )
    assertEquals(
      WakeDecision.DO_NOTHING,
      decideWakeAction(
        WakeDecisionInput(
          framePackage = framePkg,
          hasUsageAccess = true,
          prevForegroundPackage = "  ",
          nowForegroundPackage = "  ",
          wasFrameInFront = false,
        ),
      ),
    )
  }

  @Test
  fun withoutUsageAccess_doesNothingUnlessFrameWasInFront() {
    assertEquals(
      WakeDecision.DO_NOTHING,
      decideWakeAction(
        WakeDecisionInput(
          framePackage = framePkg,
          hasUsageAccess = false,
          prevForegroundPackage = null,
          nowForegroundPackage = null,
          wasFrameInFront = false,
        ),
      ),
    )
    assertEquals(
      WakeDecision.DO_NOTHING,
      decideWakeAction(
        WakeDecisionInput(
          framePackage = framePkg,
          hasUsageAccess = false,
          prevForegroundPackage = youtubePkg,
          nowForegroundPackage = youtubePkg,
          wasFrameInFront = false,
        ),
      ),
    )
    assertEquals(
      WakeDecision.PLAY_INTRO,
      decideWakeAction(
        WakeDecisionInput(
          framePackage = framePkg,
          hasUsageAccess = false,
          prevForegroundPackage = null,
          nowForegroundPackage = null,
          wasFrameInFront = true,
        ),
      ),
    )
  }

  @Test
  fun selectLatestForegroundPackage_picksLatestActivityResumedOnly() {
    assertNull(selectLatestForegroundPackage(emptyList()))
    assertNull(
      selectLatestForegroundPackage(
        listOf(
          UsageEventSnapshot(eventType = 2, packageName = youtubePkg, timeStampMs = 500L),
          UsageEventSnapshot(eventType = USAGE_EVENT_ACTIVITY_RESUMED, packageName = "  ", timeStampMs = 600L),
        ),
      ),
    )
    val picked = selectLatestForegroundPackage(
      listOf(
        UsageEventSnapshot(eventType = USAGE_EVENT_ACTIVITY_RESUMED, packageName = youtubePkg, timeStampMs = 100L),
        UsageEventSnapshot(eventType = 2, packageName = netflixPkg, timeStampMs = 400L),
        UsageEventSnapshot(eventType = USAGE_EVENT_ACTIVITY_RESUMED, packageName = castPkg, timeStampMs = 300L),
        UsageEventSnapshot(eventType = USAGE_EVENT_ACTIVITY_RESUMED, packageName = framePkg, timeStampMs = 200L),
      ),
    )
    assertEquals(castPkg, picked)
  }

  @Test
  fun wakeRescueTimeout_isThreeSeconds() {
    assertEquals(3_000L, WAKE_RESCUE_TIMEOUT_MS)
  }

  @Test
  fun wakeRescue_whenNotAwaitingOrAlreadyDrawnOrPaused_returnsNone() {
    assertEquals(
      WakeRescueDecision.NONE,
      decideWakeRescue(
        WakeRescueInput(
          awaitingOpaqueFrame = false,
          isResumed = true,
          hasDrawnOpaqueFrame = false,
          elapsedSinceResumeMs = 5_000L,
        ),
      ),
    )
    assertEquals(
      WakeRescueDecision.NONE,
      decideWakeRescue(
        WakeRescueInput(
          awaitingOpaqueFrame = true,
          isResumed = true,
          hasDrawnOpaqueFrame = true,
          elapsedSinceResumeMs = 5_000L,
        ),
      ),
    )
    assertEquals(
      WakeRescueDecision.NONE,
      decideWakeRescue(
        WakeRescueInput(
          awaitingOpaqueFrame = true,
          isResumed = false,
          hasDrawnOpaqueFrame = false,
          elapsedSinceResumeMs = 5_000L,
        ),
      ),
    )
  }

  @Test
  fun wakeRescue_beforeTimeoutWhileResumed_waits() {
    assertEquals(
      WakeRescueDecision.WAIT,
      decideWakeRescue(
        WakeRescueInput(
          awaitingOpaqueFrame = true,
          isResumed = true,
          hasDrawnOpaqueFrame = false,
          elapsedSinceResumeMs = 2_999L,
        ),
      ),
    )
  }

  @Test
  fun wakeRescue_atOrAfterTimeoutWhileResumedWithoutOpaqueFrame_rescues() {
    assertEquals(
      WakeRescueDecision.RESCUE,
      decideWakeRescue(
        WakeRescueInput(
          awaitingOpaqueFrame = true,
          isResumed = true,
          hasDrawnOpaqueFrame = false,
          elapsedSinceResumeMs = 3_000L,
        ),
      ),
    )
    assertEquals(
      WakeRescueDecision.RESCUE,
      decideWakeRescue(
        WakeRescueInput(
          awaitingOpaqueFrame = true,
          isResumed = true,
          hasDrawnOpaqueFrame = false,
          elapsedSinceResumeMs = 4_200L,
        ),
      ),
    )
  }

  @Test
  fun isWakeOpaqueFrameCommitted_requiresBothOpaqueDrawAndCommit() {
    assertEquals(false, isWakeOpaqueFrameCommitted(opaqueLayerDrawn = false, frameCommitted = false))
    assertEquals(false, isWakeOpaqueFrameCommitted(opaqueLayerDrawn = false, frameCommitted = true))
    assertEquals(false, isWakeOpaqueFrameCommitted(opaqueLayerDrawn = true, frameCommitted = false))
    assertEquals(true, isWakeOpaqueFrameCommitted(opaqueLayerDrawn = true, frameCommitted = true))
  }

  @Test
  fun wakeCoverTimeout_isFourSeconds() {
    assertEquals(4_000L, WAKE_COVER_TIMEOUT_MS)
  }

  @Test
  fun shouldShowWakeCover_requiresOverlayPermissionAndPossibleTakeOver() {
    assertFalse(
      shouldShowWakeCover(
        WakeCoverShowInput(canDrawOverlays = false, hasUsageAccess = true, wasFrameInFront = true),
      ),
    )
    assertFalse(
      shouldShowWakeCover(
        WakeCoverShowInput(canDrawOverlays = true, hasUsageAccess = false, wasFrameInFront = false),
      ),
    )
    assertTrue(
      shouldShowWakeCover(
        WakeCoverShowInput(canDrawOverlays = true, hasUsageAccess = true, wasFrameInFront = false),
      ),
    )
    assertTrue(
      shouldShowWakeCover(
        WakeCoverShowInput(canDrawOverlays = true, hasUsageAccess = false, wasFrameInFront = true),
      ),
    )
    assertTrue(
      shouldShowWakeCover(
        WakeCoverShowInput(canDrawOverlays = true, hasUsageAccess = true, wasFrameInFront = true),
      ),
    )
  }

  @Test
  fun wakeCoverLifecycle_showThenTakeOverAndRemoveWhenIntroDrawn() {
    val shown = reduceWakeCover(
      WakeCoverPhase.IDLE,
      WakeCoverEvent.ScreenOn(
        WakeCoverShowInput(canDrawOverlays = true, hasUsageAccess = true, wasFrameInFront = false),
      ),
    )
    assertEquals(WakeCoverPhase.WAITING_DECISION, shown.nextPhase)
    assertEquals(WakeCoverAction.SHOW, shown.action)
    assertEquals(WAKE_COVER_REASON_USAGE_ACCESS, shown.reason)

    val awaiting = reduceWakeCover(
      shown.nextPhase,
      WakeCoverEvent.DecisionResolved(decision = WakeDecision.PLAY_INTRO, launchDispatched = true),
    )
    assertEquals(WakeCoverPhase.AWAITING_INTRO_FRAME, awaiting.nextPhase)
    assertEquals(WakeCoverAction.AWAIT_INTRO_FRAME, awaiting.action)

    val removed = reduceWakeCover(awaiting.nextPhase, WakeCoverEvent.IntroFrameCommitted)
    assertEquals(WakeCoverPhase.IDLE, removed.nextPhase)
    assertEquals(WakeCoverAction.REMOVE, removed.action)
    assertEquals(WAKE_COVER_REASON_INTRO_DRAWN, removed.reason)
  }

  @Test
  fun wakeCoverLifecycle_removesImmediatelyOnNoOpOrSkippedLaunch() {
    val shown = reduceWakeCover(
      WakeCoverPhase.IDLE,
      WakeCoverEvent.ScreenOn(
        WakeCoverShowInput(canDrawOverlays = true, hasUsageAccess = false, wasFrameInFront = true),
      ),
    )
    assertEquals(WakeCoverPhase.WAITING_DECISION, shown.nextPhase)
    assertEquals(WakeCoverAction.SHOW, shown.action)
    assertEquals(WAKE_COVER_REASON_FRAME_IN_FRONT, shown.reason)

    val removedNoOp = reduceWakeCover(
      shown.nextPhase,
      WakeCoverEvent.DecisionResolved(decision = WakeDecision.DO_NOTHING, launchDispatched = false),
    )
    assertEquals(WakeCoverPhase.IDLE, removedNoOp.nextPhase)
    assertEquals(WakeCoverAction.REMOVE, removedNoOp.action)
    assertEquals(WAKE_COVER_REASON_NO_OP, removedNoOp.reason)

    val removedNoLaunch = reduceWakeCover(
      WakeCoverPhase.WAITING_DECISION,
      WakeCoverEvent.DecisionResolved(decision = WakeDecision.PLAY_INTRO, launchDispatched = false),
    )
    assertEquals(WakeCoverPhase.IDLE, removedNoLaunch.nextPhase)
    assertEquals(WakeCoverAction.REMOVE, removedNoLaunch.action)
    assertEquals(WAKE_COVER_REASON_NO_LAUNCH, removedNoLaunch.reason)
  }

  @Test
  fun wakeCoverLifecycle_timeoutScreenOffAndRescueRemoveActiveCover() {
    val timeoutFromWait = reduceWakeCover(WakeCoverPhase.WAITING_DECISION, WakeCoverEvent.Timeout)
    assertEquals(WakeCoverPhase.IDLE, timeoutFromWait.nextPhase)
    assertEquals(WakeCoverAction.REMOVE, timeoutFromWait.action)
    assertEquals(WAKE_COVER_REASON_TIMEOUT, timeoutFromWait.reason)

    val timeoutFromIntro = reduceWakeCover(WakeCoverPhase.AWAITING_INTRO_FRAME, WakeCoverEvent.Timeout)
    assertEquals(WakeCoverPhase.IDLE, timeoutFromIntro.nextPhase)
    assertEquals(WakeCoverAction.REMOVE, timeoutFromIntro.action)
    assertEquals(WAKE_COVER_REASON_TIMEOUT, timeoutFromIntro.reason)

    val screenOff = reduceWakeCover(WakeCoverPhase.AWAITING_INTRO_FRAME, WakeCoverEvent.ScreenOff)
    assertEquals(WakeCoverPhase.IDLE, screenOff.nextPhase)
    assertEquals(WakeCoverAction.REMOVE, screenOff.action)
    assertEquals(WAKE_COVER_REASON_SCREEN_OFF, screenOff.reason)

    val rescue = reduceWakeCover(WakeCoverPhase.AWAITING_INTRO_FRAME, WakeCoverEvent.RescueTriggered)
    assertEquals(WakeCoverPhase.IDLE, rescue.nextPhase)
    assertEquals(WakeCoverAction.REMOVE, rescue.action)
    assertEquals(WAKE_COVER_REASON_RESCUE, rescue.reason)

    assertEquals(
      WakeCoverTransition(WakeCoverPhase.IDLE, WakeCoverAction.NONE),
      reduceWakeCover(WakeCoverPhase.IDLE, WakeCoverEvent.Timeout),
    )
    assertEquals(
      WakeCoverTransition(WakeCoverPhase.WAITING_DECISION, WakeCoverAction.NONE),
      reduceWakeCover(WakeCoverPhase.WAITING_DECISION, WakeCoverEvent.IntroFrameCommitted),
    )
  }

  @Test
  fun selfWakeInFront_skipsUsageCheckAndStartsOnResumeWhenOnboarded() {
    assertTrue(
      shouldSkipWakeCheckForFrameInFront(
        wasFrameInFrontAtScreenOff = true,
        frameInFront = true,
        isFrameResumed = false,
      ),
    )
    assertTrue(
      shouldSkipWakeCheckForFrameInFront(
        wasFrameInFrontAtScreenOff = false,
        frameInFront = false,
        isFrameResumed = true,
      ),
    )
    assertFalse(
      shouldSkipWakeCheckForFrameInFront(
        wasFrameInFrontAtScreenOff = false,
        frameInFront = false,
        isFrameResumed = false,
      ),
    )
    assertFalse(
      shouldSkipWakeCheckForFrameInFront(
        wasFrameInFrontAtScreenOff = true,
        frameInFront = false,
        isFrameResumed = false,
      ),
    )

    assertTrue(shouldStartSelfWakeIntroOnResume(pendingSelfWakeIntro = true, onboarded = true))
    assertFalse(shouldStartSelfWakeIntroOnResume(pendingSelfWakeIntro = true, onboarded = false))
    assertFalse(shouldStartSelfWakeIntroOnResume(pendingSelfWakeIntro = false, onboarded = true))
  }

  @Test
  fun shouldShowWakeCoverAtScreenOff_requiresAnotherAppAndOverlayPlusUsageAccess() {
    assertTrue(
      shouldShowWakeCoverAtScreenOff(
        WakeCoverAtScreenOffInput(
          canDrawOverlays = true,
          hasUsageAccess = true,
          isFrameInFront = false,
        ),
      ),
    )
    assertFalse(
      shouldShowWakeCoverAtScreenOff(
        WakeCoverAtScreenOffInput(
          canDrawOverlays = true,
          hasUsageAccess = true,
          isFrameInFront = true,
        ),
      ),
    )
    assertFalse(
      shouldShowWakeCoverAtScreenOff(
        WakeCoverAtScreenOffInput(
          canDrawOverlays = false,
          hasUsageAccess = true,
          isFrameInFront = false,
        ),
      ),
    )
    assertFalse(
      shouldShowWakeCoverAtScreenOff(
        WakeCoverAtScreenOffInput(
          canDrawOverlays = true,
          hasUsageAccess = false,
          isFrameInFront = false,
        ),
      ),
    )
  }

  @Test
  fun wakeCoverAtScreenOff_showsUntilScreenOnDecisionOrRemovesWhenIneligible() {
    val shownAtOff = reduceWakeCover(
      WakeCoverPhase.IDLE,
      WakeCoverEvent.ScreenOffCover(
        WakeCoverAtScreenOffInput(
          canDrawOverlays = true,
          hasUsageAccess = true,
          isFrameInFront = false,
        ),
      ),
    )
    assertEquals(WakeCoverPhase.WAITING_DECISION, shownAtOff.nextPhase)
    assertEquals(WakeCoverAction.SHOW, shownAtOff.action)
    assertEquals(WAKE_COVER_REASON_USAGE_ACCESS, shownAtOff.reason)

    val keptAtOn = reduceWakeCover(
      shownAtOff.nextPhase,
      WakeCoverEvent.ScreenOn(
        WakeCoverShowInput(
          canDrawOverlays = true,
          hasUsageAccess = true,
          wasFrameInFront = false,
        ),
      ),
    )
    assertEquals(WakeCoverPhase.WAITING_DECISION, keptAtOn.nextPhase)
    assertEquals(WakeCoverAction.SHOW, keptAtOn.action)

    val awaitingIntro = reduceWakeCover(
      keptAtOn.nextPhase,
      WakeCoverEvent.DecisionResolved(decision = WakeDecision.PLAY_INTRO, launchDispatched = true),
    )
    assertEquals(WakeCoverPhase.AWAITING_INTRO_FRAME, awaitingIntro.nextPhase)
    assertEquals(WakeCoverAction.AWAIT_INTRO_FRAME, awaitingIntro.action)

    val removedOnNextOff = reduceWakeCover(
      awaitingIntro.nextPhase,
      WakeCoverEvent.ScreenOffCover(
        WakeCoverAtScreenOffInput(
          canDrawOverlays = true,
          hasUsageAccess = true,
          isFrameInFront = true,
        ),
      ),
    )
    assertEquals(WakeCoverPhase.IDLE, removedOnNextOff.nextPhase)
    assertEquals(WakeCoverAction.REMOVE, removedOnNextOff.action)
    assertEquals(WAKE_COVER_REASON_SCREEN_OFF, removedOnNextOff.reason)
  }
}
