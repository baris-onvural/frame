package app.frame.launcher.ui.onboarding

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SetupEditModeRulesTest {

  @Test
  fun editModeFlagsHideCounterPrepAndIntroAndRestrictToSingleStep() {
    val flags = SetupEditModeRules.resolveModeFlags(
      editStep = SetupStepId.LANGUAGES,
      traktConfigured = false,
      hasPreGrantedPermission = true,
    )
    assertTrue(flags.isEditMode)
    assertFalse(flags.showStepCounter)
    assertFalse(flags.showPrepBar)
    assertFalse(flags.allowIntroAndFinalTouches)
    assertTrue(flags.backMeansDone)
    assertEquals(listOf(SetupStepId.LANGUAGES), flags.shownSteps)

    val traktEdit = SetupEditModeRules.resolveModeFlags(
      editStep = SetupStepId.ACCOUNT,
      traktConfigured = false,
      hasPreGrantedPermission = true,
    )
    assertEquals(listOf(SetupStepId.ACCOUNT), traktEdit.shownSteps)
  }

  @Test
  fun setupModeFlagsKeepCounterPrepIntroAndSkipGrantedPermission() {
    val setupWithPermNeeded = SetupEditModeRules.resolveModeFlags(
      editStep = null,
      traktConfigured = true,
      hasPreGrantedPermission = false,
    )
    assertFalse(setupWithPermNeeded.isEditMode)
    assertTrue(setupWithPermNeeded.showStepCounter)
    assertTrue(setupWithPermNeeded.showPrepBar)
    assertTrue(setupWithPermNeeded.allowIntroAndFinalTouches)
    assertFalse(setupWithPermNeeded.backMeansDone)
    assertEquals(
      listOf(
        SetupStepId.WELCOME,
        SetupStepId.DATA,
        SetupStepId.PLATFORMS,
        SetupStepId.LANGUAGES,
        SetupStepId.ACCOUNT,
        SetupStepId.PERMISSION,
      ),
      setupWithPermNeeded.shownSteps,
    )

    val setupWithoutTraktOrPerm = SetupEditModeRules.resolveModeFlags(
      editStep = null,
      traktConfigured = false,
      hasPreGrantedPermission = true,
    )
    assertEquals(
      listOf(SetupStepId.WELCOME, SetupStepId.DATA, SetupStepId.PLATFORMS, SetupStepId.LANGUAGES),
      setupWithoutTraktOrPerm.shownSteps,
    )
  }

  @Test
  fun editEyebrowAndButtonsMatchSpec() {
    assertEquals("Frame · Platforms", SetupEditModeRules.formatEditEyebrow("Frame · %1\$s", "Platforms"))
    assertEquals("Frame · Diller", SetupEditModeRules.formatEditEyebrow("Frame · %1\$s", "Diller"))

    assertEquals(
      SetupStepButtonKind.DONE,
      SetupEditModeRules.resolveButtonKind(
        step = SetupStepId.PLATFORMS,
        isEditMode = true,
        isLastStep = true,
        traktConnected = false,
        showDisconnectWhenConnected = false,
      ),
    )
    assertEquals(
      SetupStepButtonKind.DONE,
      SetupEditModeRules.resolveButtonKind(
        step = SetupStepId.LANGUAGES,
        isEditMode = true,
        isLastStep = true,
        traktConnected = false,
        showDisconnectWhenConnected = false,
      ),
    )
    assertEquals(
      SetupStepButtonKind.DISCONNECT,
      SetupEditModeRules.resolveButtonKind(
        step = SetupStepId.ACCOUNT,
        isEditMode = true,
        isLastStep = true,
        traktConnected = true,
        showDisconnectWhenConnected = true,
      ),
    )
    assertEquals(
      SetupStepButtonKind.DONE,
      SetupEditModeRules.resolveButtonKind(
        step = SetupStepId.ACCOUNT,
        isEditMode = true,
        isLastStep = true,
        traktConnected = false,
        showDisconnectWhenConnected = false,
      ),
    )
    assertEquals(
      SetupStepButtonKind.DONE,
      SetupEditModeRules.resolveButtonKind(
        step = SetupStepId.ACCOUNT,
        isEditMode = true,
        isLastStep = true,
        traktConnected = true,
        showDisconnectWhenConnected = false,
      ),
    )
    assertEquals(
      SetupStepButtonKind.ALLOW,
      SetupEditModeRules.resolveButtonKind(
        step = SetupStepId.PERMISSION,
        isEditMode = true,
        isLastStep = true,
        traktConnected = false,
        showDisconnectWhenConnected = false,
      ),
    )
  }

  @Test
  fun zeroPlatformGuardBlocksBothBackAndDoneInEditMode() {
    assertEquals(
      PlatformsLeaveDecision.SHOW_ZERO_PLATFORM_NOTICE,
      SetupEditModeRules.resolvePlatformsLeave(
        isEditMode = true,
        isBack = true,
        selectedCount = 0,
        hasOptions = true,
      ),
    )
    assertEquals(
      PlatformsLeaveDecision.SHOW_ZERO_PLATFORM_NOTICE,
      SetupEditModeRules.resolvePlatformsLeave(
        isEditMode = true,
        isBack = false,
        selectedCount = 0,
        hasOptions = true,
      ),
    )
    assertEquals(
      PlatformsLeaveDecision.COMPLETE_EDIT,
      SetupEditModeRules.resolvePlatformsLeave(
        isEditMode = true,
        isBack = true,
        selectedCount = 2,
        hasOptions = true,
      ),
    )
    assertEquals(
      PlatformsLeaveDecision.COMPLETE_EDIT,
      SetupEditModeRules.resolvePlatformsLeave(
        isEditMode = true,
        isBack = false,
        selectedCount = 0,
        hasOptions = false,
      ),
    )
    assertEquals(
      PlatformsLeaveDecision.GO_PREV,
      SetupEditModeRules.resolvePlatformsLeave(
        isEditMode = false,
        isBack = true,
        selectedCount = 0,
        hasOptions = true,
      ),
    )
  }
}
