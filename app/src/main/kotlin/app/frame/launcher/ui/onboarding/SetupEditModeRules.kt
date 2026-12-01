package app.frame.launcher.ui.onboarding

enum class SetupStepId {
  WELCOME,
  DATA,
  PLATFORMS,
  LANGUAGES,
  ACCOUNT,
  PERMISSION,
}

enum class SetupStepButtonKind {
  START,
  ACCEPT,
  DECLINE,
  CONTINUE,
  FINISH,
  SKIP,
  ALLOW,
  DONE,
  DISCONNECT,
}

enum class PlatformsLeaveDecision {
  GO_NEXT,
  GO_PREV,
  COMPLETE_EDIT,
  SHOW_ZERO_PLATFORM_NOTICE,
}

data class SetupModeFlags(
  val isEditMode: Boolean,
  val showStepCounter: Boolean,
  val showPrepBar: Boolean,
  val allowIntroAndFinalTouches: Boolean,
  val backMeansDone: Boolean,
  val shownSteps: List<SetupStepId>,
)

/**
 * §8.7 & §8.12 Pure rules distinguishing first-launch setup from Frame settings edit mode.
 */
object SetupEditModeRules {

  fun resolveModeFlags(
    editStep: SetupStepId?,
    traktConfigured: Boolean,
    hasPreGrantedPermission: Boolean,
  ): SetupModeFlags {
    if (editStep != null) {
      return SetupModeFlags(
        isEditMode = true,
        showStepCounter = false,
        showPrepBar = false,
        allowIntroAndFinalTouches = false,
        backMeansDone = editStep != SetupStepId.DATA,
        shownSteps = listOf(editStep),
      )
    }
    val steps = buildList {
      add(SetupStepId.WELCOME)
      add(SetupStepId.DATA)
      add(SetupStepId.PLATFORMS)
      add(SetupStepId.LANGUAGES)
      if (traktConfigured) add(SetupStepId.ACCOUNT)
      if (!hasPreGrantedPermission) add(SetupStepId.PERMISSION)
    }
    return SetupModeFlags(
      isEditMode = false,
      showStepCounter = true,
      showPrepBar = true,
      allowIntroAndFinalTouches = true,
      backMeansDone = false,
      shownSteps = steps,
    )
  }

  fun formatEditEyebrow(template: String, stepLabel: String): String =
    String.format(template, stepLabel)

  fun resolveButtonKind(
    step: SetupStepId,
    isEditMode: Boolean,
    isLastStep: Boolean,
    traktConnected: Boolean,
    showDisconnectWhenConnected: Boolean,
  ): SetupStepButtonKind {
    if (isEditMode) {
      return when (step) {
        SetupStepId.WELCOME -> SetupStepButtonKind.START
        SetupStepId.DATA -> SetupStepButtonKind.ACCEPT
        SetupStepId.PLATFORMS, SetupStepId.LANGUAGES -> SetupStepButtonKind.DONE
        SetupStepId.ACCOUNT -> if (traktConnected && showDisconnectWhenConnected) {
          SetupStepButtonKind.DISCONNECT
        } else {
          SetupStepButtonKind.DONE
        }
        SetupStepId.PERMISSION -> SetupStepButtonKind.ALLOW
      }
    }
    return when (step) {
      SetupStepId.WELCOME -> SetupStepButtonKind.START
      SetupStepId.DATA -> SetupStepButtonKind.ACCEPT
      SetupStepId.PLATFORMS -> SetupStepButtonKind.CONTINUE
      SetupStepId.LANGUAGES -> if (isLastStep) SetupStepButtonKind.FINISH else SetupStepButtonKind.CONTINUE
      SetupStepId.ACCOUNT -> when {
        !traktConnected -> SetupStepButtonKind.SKIP
        isLastStep -> SetupStepButtonKind.FINISH
        else -> SetupStepButtonKind.CONTINUE
      }
      SetupStepId.PERMISSION -> SetupStepButtonKind.ALLOW
    }
  }

  fun resolvePlatformsLeave(
    isEditMode: Boolean,
    isBack: Boolean,
    selectedCount: Int,
    hasOptions: Boolean,
  ): PlatformsLeaveDecision {
    if (isEditMode) {
      return if (selectedCount <= 0 && hasOptions) {
        PlatformsLeaveDecision.SHOW_ZERO_PLATFORM_NOTICE
      } else {
        PlatformsLeaveDecision.COMPLETE_EDIT
      }
    }
    if (isBack) {
      return PlatformsLeaveDecision.GO_PREV
    }
    return if (selectedCount <= 0 && hasOptions) {
      PlatformsLeaveDecision.SHOW_ZERO_PLATFORM_NOTICE
    } else {
      PlatformsLeaveDecision.GO_NEXT
    }
  }
}
