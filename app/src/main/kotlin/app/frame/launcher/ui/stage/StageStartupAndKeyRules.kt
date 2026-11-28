package app.frame.launcher.ui.stage

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.frame.launcher.data.SetupLanguageChoices
import app.frame.launcher.ui.onboarding.SetupStepId
import app.frame.launcher.ui.theme.FrameMotion
import kotlin.math.abs
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/**
 * Pure presentation-settlement classifier for [LeftInfoBlock] (§10.2).
 *
 * Ensures that:
 * - Pre-catalog empty placeholders never consume first-session settlement.
 * - First real content presentations (including when an earlier cold-start attempt was cancelled
 *   mid-load because dock apps / providers / Trakt state arrived) always run the full
 *   first-presentation path and animate `blockSwapAlpha` to `1f`.
 */
enum class InfoBlockTransitionMode {
  PLACEHOLDER,
  FIRST_PRESENTATION,
  SAME_PRESENTATION,
  SCRUBBING,
  MORPH,
  SWAP,
}

data class InfoBlockTargetIdentity(
  val key: String,
  val itemId: String?,
  val isDockSearch: Boolean,
  val isDockDrawer: Boolean,
  val isEmptyApp: Boolean,
) {
  val isPlaceholder: Boolean
    get() = itemId == null && !isDockSearch && !isDockDrawer && !isEmptyApp
}

fun classifyInfoBlockTransition(
  hasSettledContent: Boolean,
  displayed: InfoBlockTargetIdentity,
  target: InfoBlockTargetIdentity,
  samePresentation: Boolean,
  isScrubbing: Boolean,
): InfoBlockTransitionMode {
  if (target.isPlaceholder) return InfoBlockTransitionMode.PLACEHOLDER
  if (!hasSettledContent) return InfoBlockTransitionMode.FIRST_PRESENTATION
  if (samePresentation) return InfoBlockTransitionMode.SAME_PRESENTATION
  if (isScrubbing) return InfoBlockTransitionMode.SCRUBBING
  val isMorph = displayed.itemId != null &&
    target.itemId != null &&
    displayed.itemId == target.itemId &&
    !displayed.isDockSearch && !target.isDockSearch &&
    !displayed.isDockDrawer && !target.isDockDrawer &&
    !displayed.isEmptyApp && !target.isEmptyApp
  return if (isMorph) InfoBlockTransitionMode.MORPH else InfoBlockTransitionMode.SWAP
}

class InfoBlockSettlementTracker {
  var hasSettledContent: Boolean = false
  var wasScrubbing: Boolean = false
}

interface InfoBlockTransitionHost<P, L> {
  val displayedPresentation: P
  val displayedLogo: L?
  val initialLogoSettled: Boolean
  val currentBlockAlpha: Float

  fun identityOf(presentation: P): InfoBlockTargetIdentity
  fun hasLogoPath(presentation: P): Boolean
  fun getCachedLogo(presentation: P): L?
  suspend fun awaitBackdropReady(presentation: P)
  suspend fun resolveLogoAfterBackdrop(presentation: P, timeoutMs: Long): L?

  fun commitDisplay(presentation: P, logo: L?, logoSettled: Boolean)
  fun onFirstSessionContentSettled()
  fun onSettledLog(presentation: P, logo: L?)

  suspend fun animateBlockIn()
  suspend fun animateBlockOut()
  suspend fun snapBlockVisible()
  suspend fun snapBlockHidden()
  suspend fun animateMorphOut()
  suspend fun animateMorphIn()
  suspend fun resetMorphVisible()
}

suspend fun <P, L> executeInfoBlockTransition(
  tracker: InfoBlockSettlementTracker,
  host: InfoBlockTransitionHost<P, L>,
  target: P,
  isScrubbing: Boolean,
  isFirstSessionContent: Boolean,
  reducedMotion: Boolean,
) {
  val old = host.displayedPresentation
  val scrubbingEnded = tracker.wasScrubbing && !isScrubbing
  tracker.wasScrubbing = isScrubbing

  val mode = classifyInfoBlockTransition(
    hasSettledContent = tracker.hasSettledContent,
    displayed = host.identityOf(old),
    target = host.identityOf(target),
    samePresentation = old == target,
    isScrubbing = isScrubbing,
  )

  when (mode) {
    InfoBlockTransitionMode.PLACEHOLDER -> {
      host.commitDisplay(target, logo = null, logoSettled = false)
      host.snapBlockHidden()
    }

    InfoBlockTransitionMode.FIRST_PRESENTATION -> {
      host.awaitBackdropReady(target)
      val waitMs = if (isFirstSessionContent) FrameMotion.LOGO_WAIT_INITIAL_MS else FrameMotion.LOGO_WAIT_SWAP_MS
      val resolvedLogo = host.resolveLogoAfterBackdrop(target, waitMs)
      host.commitDisplay(target, resolvedLogo, logoSettled = true)
      tracker.hasSettledContent = true
      host.onFirstSessionContentSettled()
      host.onSettledLog(target, resolvedLogo)
      if (reducedMotion) {
        host.snapBlockVisible()
      } else {
        host.animateBlockIn()
      }
    }

    InfoBlockTransitionMode.SAME_PRESENTATION -> {
      val needsLogo = (!host.initialLogoSettled || scrubbingEnded) &&
        host.hasLogoPath(target) &&
        host.displayedLogo == null
      val updatedLogo = if (needsLogo) {
        host.awaitBackdropReady(target)
        host.resolveLogoAfterBackdrop(target, FrameMotion.LOGO_WAIT_SWAP_MS)
      } else {
        host.displayedLogo
      }
      host.commitDisplay(target, updatedLogo, logoSettled = true)
      if (!isScrubbing && host.currentBlockAlpha < 0.99f) {
        if (reducedMotion) {
          host.snapBlockVisible()
        } else {
          host.animateBlockIn()
        }
      }
    }

    InfoBlockTransitionMode.SCRUBBING -> {
      host.commitDisplay(target, host.getCachedLogo(target), logoSettled = true)
      host.snapBlockVisible()
      host.resetMorphVisible()
    }

    InfoBlockTransitionMode.MORPH -> {
      val logo = host.displayedLogo ?: host.getCachedLogo(target)
      host.commitDisplay(old, logo, logoSettled = true)
      if (!reducedMotion) {
        host.animateMorphOut()
      }
      host.commitDisplay(target, logo, logoSettled = true)
      if (reducedMotion) {
        host.resetMorphVisible()
        host.snapBlockVisible()
      } else {
        coroutineScope {
          launch { host.animateMorphIn() }
          if (host.currentBlockAlpha < 0.99f) {
            launch { host.animateBlockIn() }
          }
        }
      }
    }

    InfoBlockTransitionMode.SWAP -> {
      if (!reducedMotion && host.currentBlockAlpha > 0.01f) {
        host.animateBlockOut()
      } else {
        host.snapBlockHidden()
      }
      host.awaitBackdropReady(target)
      val resolvedLogo = host.resolveLogoAfterBackdrop(target, FrameMotion.LOGO_WAIT_SWAP_MS)
      host.commitDisplay(target, resolvedLogo, logoSettled = true)
      host.onSettledLog(target, resolvedLogo)
      host.resetMorphVisible()
      if (reducedMotion) {
        host.snapBlockVisible()
      } else {
        host.animateBlockIn()
      }
    }
  }
}

/**
 * Pure state-transition outcome for `KEYCODE_MENU` on the stage.
 */
enum class MenuKeyAction {
  NONE,
  OPEN_DRAWER_MENU,
  CLOSE_DRAWER_MENU,
  OPEN_DOCK_CONTEXT_MENU,
  CLOSE_DOCK_CONTEXT_MENU,
  OPEN_CONTENT_MENU,
  CLOSE_CONTENT_MENU,
}

fun resolveMenuKeyAction(
  appsModalOpen: Boolean,
  drawerMenuOpen: Boolean,
  hasFocusedDrawerApp: Boolean,
  dockOpen: Boolean,
  contextMenuOpen: Boolean,
  hasFocusedDockApp: Boolean,
  dockMoving: Boolean,
  searchOpen: Boolean,
  systemBandOpen: Boolean,
  isEmptyFrameActive: Boolean,
  contentMenuOpen: Boolean,
  castPanelOpen: Boolean,
  isFilmOrSeries: Boolean,
  hasContentMenuOptions: Boolean,
): MenuKeyAction {
  return when {
    appsModalOpen && drawerMenuOpen -> MenuKeyAction.CLOSE_DRAWER_MENU
    appsModalOpen && hasFocusedDrawerApp -> MenuKeyAction.OPEN_DRAWER_MENU
    dockOpen && !searchOpen && !appsModalOpen && !dockMoving && contextMenuOpen -> MenuKeyAction.CLOSE_DOCK_CONTEXT_MENU
    dockOpen && hasFocusedDockApp && !searchOpen && !appsModalOpen && !dockMoving -> MenuKeyAction.OPEN_DOCK_CONTEXT_MENU
    !dockOpen && !appsModalOpen && !searchOpen && !systemBandOpen && !isEmptyFrameActive && contentMenuOpen ->
      MenuKeyAction.CLOSE_CONTENT_MENU
    !dockOpen && !appsModalOpen && !searchOpen && !systemBandOpen && !isEmptyFrameActive &&
      !castPanelOpen && isFilmOrSeries && hasContentMenuOptions ->
      MenuKeyAction.OPEN_CONTENT_MENU
    else -> MenuKeyAction.NONE
  }
}

data class IntroBootDecisionInput(
  val onboarded: Boolean,
  val currentBootCount: Int,
  val currentBootEpochMs: Long,
  val lastIntroBootCount: Int,
  val lastIntroBootEpochMs: Long,
  val debugForceIntro: Boolean = false,
)

fun shouldPlayIntroOnColdStart(input: IntroBootDecisionInput): Boolean {
  if (!input.onboarded) return false
  if (input.debugForceIntro) return true
  val playedThisBoot = if (input.currentBootCount >= 0 && input.lastIntroBootCount >= 0) {
    input.currentBootCount == input.lastIntroBootCount
  } else if (input.currentBootCount >= 0 && input.lastIntroBootCount < 0) {
    false
  } else {
    input.lastIntroBootEpochMs > 0L &&
      abs(input.currentBootEpochMs - input.lastIntroBootEpochMs) < 60_000L
  }
  return !playedThisBoot
}

@Stable
class OnboardingHostState(
  initialOpen: Boolean = false,
  initialIntroOnly: Boolean = false,
  initialIntroFinished: Boolean = true,
  initialHandledBootIntroCheck: Boolean = false,
  initialHomeComposed: Boolean = true,
  initialHomeRisePending: Boolean = false,
  initialHomeReadyForRise: Boolean = !initialHomeRisePending,
) {
  var open by mutableStateOf(initialOpen)
  var introOnly by mutableStateOf(initialIntroOnly)
  var introFinished by mutableStateOf(initialIntroFinished)
  var handledBootIntroCheck by mutableStateOf(initialHandledBootIntroCheck)
  var homeComposed by mutableStateOf(initialHomeComposed)
  var homeRisePending by mutableStateOf(initialHomeRisePending)
  var homeReadyForRise by mutableStateOf(initialHomeReadyForRise)
  var homeRiseComplete by mutableStateOf(!initialHomeRisePending)
  var debugStepOverride by mutableStateOf<Int?>(null)
  var debugGrantedOverride by mutableStateOf<Boolean?>(null)
  var debugTimeOverrideSec by mutableStateOf<Float?>(null)
  var editStep by mutableStateOf<SetupStepId?>(null)
  var editFallbackPlatformIds by mutableStateOf<List<String>?>(null)
  var debugReplayToken by mutableIntStateOf(0)
  var grainShiftEnabled by mutableStateOf(true)

  var onEditPlatformsComplete: ((List<String>) -> Unit)? = null
  var onEditLanguagesComplete: ((SetupLanguageChoices) -> Unit)? = null
  var onEditTraktConnected: (() -> Unit)? = null
  var onEditTraktDisconnected: (() -> Unit)? = null
  var onEditPermissionComplete: ((Boolean) -> Unit)? = null
  var onEditIdleClose: (() -> Unit)? = null

  fun openEditStep(step: SetupStepId, fallbackPlatformIds: List<String>? = null) {
    editStep = step
    editFallbackPlatformIds = fallbackPlatformIds
    introOnly = false
    debugStepOverride = null
    debugGrantedOverride = null
    debugTimeOverrideSec = null
    debugReplayToken++
    open = true
  }

  fun closeEditMode() {
    open = false
    editStep = null
    editFallbackPlatformIds = null
    introOnly = false
    debugStepOverride = null
    debugGrantedOverride = null
    debugTimeOverrideSec = null
  }
}
