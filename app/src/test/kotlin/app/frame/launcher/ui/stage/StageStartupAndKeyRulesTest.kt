package app.frame.launcher.ui.stage

import app.frame.launcher.ui.theme.FrameMotion
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StageStartupAndKeyRulesTest {

  private data class FakePresentation(
    val key: String,
    val itemId: String?,
    val providers: List<String> = emptyList(),
    val logoPath: String? = null,
    val isDockSearch: Boolean = false,
    val isDockDrawer: Boolean = false,
    val isEmptyApp: Boolean = false,
  )

  private class FakeHost(
    initialPresentation: FakePresentation,
  ) : InfoBlockTransitionHost<FakePresentation, String> {
    override var displayedPresentation: FakePresentation = initialPresentation
    override var displayedLogo: String? = null
    override var initialLogoSettled: Boolean = false
    override var currentBlockAlpha: Float = 0f

    var firstSessionSettledCount: Int = 0
    var lastLogoWaitMs: Long? = null
    var morphOutCount: Int = 0
    var morphInCount: Int = 0
    var blockOutCount: Int = 0
    var blockInCount: Int = 0

    var awaitBackdropHook: suspend (FakePresentation) -> Unit = {}
    var resolveLogoHook: suspend (FakePresentation, Long) -> String? = { pres, _ -> pres.logoPath }

    override fun identityOf(presentation: FakePresentation) = InfoBlockTargetIdentity(
      key = presentation.key,
      itemId = presentation.itemId,
      isDockSearch = presentation.isDockSearch,
      isDockDrawer = presentation.isDockDrawer,
      isEmptyApp = presentation.isEmptyApp,
    )

    override fun hasLogoPath(presentation: FakePresentation): Boolean = !presentation.logoPath.isNullOrBlank()

    override fun getCachedLogo(presentation: FakePresentation): String? = null

    override suspend fun awaitBackdropReady(presentation: FakePresentation) {
      awaitBackdropHook(presentation)
    }

    override suspend fun resolveLogoAfterBackdrop(presentation: FakePresentation, timeoutMs: Long): String? {
      lastLogoWaitMs = timeoutMs
      return resolveLogoHook(presentation, timeoutMs)
    }

    override fun commitDisplay(presentation: FakePresentation, logo: String?, logoSettled: Boolean) {
      displayedPresentation = presentation
      displayedLogo = logo
      initialLogoSettled = logoSettled
    }

    override fun onFirstSessionContentSettled() {
      firstSessionSettledCount++
    }

    override fun onSettledLog(presentation: FakePresentation, logo: String?) = Unit

    override suspend fun animateBlockIn() {
      blockInCount++
      currentBlockAlpha = 1f
    }

    override suspend fun animateBlockOut() {
      blockOutCount++
      currentBlockAlpha = 0f
    }

    override suspend fun snapBlockVisible() {
      currentBlockAlpha = 1f
    }

    override suspend fun snapBlockHidden() {
      currentBlockAlpha = 0f
    }

    override suspend fun animateMorphOut() {
      morphOutCount++
    }

    override suspend fun animateMorphIn() {
      morphInCount++
    }

    override suspend fun resetMorphVisible() = Unit
  }

  @Test
  fun coldStart_interruptedBeforeBackdropReadyByProvidersUpdate_stillSettlesFirstPresentationVisible() = runBlocking {
    val moblandInitial = FakePresentation(
      key = "item_mobland_home",
      itemId = "mobland",
      providers = emptyList(),
      logoPath = "/mobland_logo.png",
    )
    val moblandWithProviders = moblandInitial.copy(providers = listOf("paramount"))

    val tracker = InfoBlockSettlementTracker()
    val host = FakeHost(initialPresentation = moblandInitial)
    val backdropGate = CompletableDeferred<Unit>()
    val enteredAwait = CompletableDeferred<Unit>()
    var firstRun = true
    host.awaitBackdropHook = {
      if (firstRun) {
        firstRun = false
        enteredAwait.complete(Unit)
        backdropGate.await()
      }
    }

    // First cold-start run starts and suspends waiting for backdrop before providers arrive
    val firstJob = launch {
      executeInfoBlockTransition(
        tracker = tracker,
        host = host,
        target = moblandInitial,
        isScrubbing = false,
        isFirstSessionContent = true,
        reducedMotion = false,
      )
    }
    enteredAwait.await()

    // Providers arrive -> LaunchedEffect cancels first run and restarts with updated presentation (same itemId!)
    firstJob.cancel()
    firstJob.join()
    assertFalse(tracker.hasSettledContent)
    assertEquals(0f, host.currentBlockAlpha, 0.0001f)

    executeInfoBlockTransition(
      tracker = tracker,
      host = host,
      target = moblandWithProviders,
      isScrubbing = false,
      isFirstSessionContent = true,
      reducedMotion = false,
    )

    assertTrue(tracker.hasSettledContent)
    assertEquals(1, host.firstSessionSettledCount)
    assertEquals(FrameMotion.LOGO_WAIT_INITIAL_MS, host.lastLogoWaitMs)
    assertEquals(moblandWithProviders, host.displayedPresentation)
    assertEquals("/mobland_logo.png", host.displayedLogo)
    assertTrue(host.initialLogoSettled)
    assertEquals(1f, host.currentBlockAlpha, 0.0001f)
    assertEquals(0, host.morphOutCount)
  }

  @Test
  fun coldStart_emptyPlaceholderBeforeCatalogArrives_doesNotConsumeFirstPresentationOrHideMobland() = runBlocking {
    val emptyPlaceholder = FakePresentation(key = "empty", itemId = null)
    val mobland = FakePresentation(
      key = "item_mobland_home",
      itemId = "mobland",
      providers = listOf("paramount"),
      logoPath = "/mobland_logo.png",
    )

    val tracker = InfoBlockSettlementTracker()
    val host = FakeHost(initialPresentation = emptyPlaceholder)

    // First composition runs before catalog loads
    executeInfoBlockTransition(
      tracker = tracker,
      host = host,
      target = emptyPlaceholder,
      isScrubbing = false,
      isFirstSessionContent = true,
      reducedMotion = false,
    )

    assertFalse(tracker.hasSettledContent)
    assertEquals(0, host.firstSessionSettledCount)
    assertEquals(0f, host.currentBlockAlpha, 0.0001f)

    // Catalog arrives with MobLand
    executeInfoBlockTransition(
      tracker = tracker,
      host = host,
      target = mobland,
      isScrubbing = false,
      isFirstSessionContent = host.firstSessionSettledCount == 0,
      reducedMotion = false,
    )

    assertTrue(tracker.hasSettledContent)
    assertEquals(1, host.firstSessionSettledCount)
    assertEquals(FrameMotion.LOGO_WAIT_INITIAL_MS, host.lastLogoWaitMs)
    assertEquals(0, host.blockOutCount)
    assertEquals(1, host.blockInCount)
    assertEquals(mobland, host.displayedPresentation)
    assertEquals("/mobland_logo.png", host.displayedLogo)
    assertEquals(1f, host.currentBlockAlpha, 0.0001f)
  }

  @Test
  fun settledSwapAndMorph_useSwapLogoWaitAndRecoverAlphaIfInterrupted() = runBlocking {
    val first = FakePresentation(key = "item_a_home", itemId = "a", logoPath = "/a.png")
    val second = FakePresentation(key = "item_b_home", itemId = "b", logoPath = "/b.png")
    val secondMorphed = second.copy(providers = listOf("mubi"))

    val tracker = InfoBlockSettlementTracker()
    val host = FakeHost(initialPresentation = first)

    executeInfoBlockTransition(
      tracker = tracker,
      host = host,
      target = first,
      isScrubbing = false,
      isFirstSessionContent = true,
      reducedMotion = false,
    )
    assertEquals(1f, host.currentBlockAlpha, 0.0001f)

    // Normal swap to second item uses LOGO_WAIT_SWAP_MS
    executeInfoBlockTransition(
      tracker = tracker,
      host = host,
      target = second,
      isScrubbing = false,
      isFirstSessionContent = false,
      reducedMotion = false,
    )
    assertEquals(FrameMotion.LOGO_WAIT_SWAP_MS, host.lastLogoWaitMs)
    assertEquals(1, host.blockOutCount)
    assertEquals(second, host.displayedPresentation)
    assertEquals(1f, host.currentBlockAlpha, 0.0001f)

    // Even if alpha were < 1f when a morph happens, morph restores alpha to 1f
    host.currentBlockAlpha = 0f
    executeInfoBlockTransition(
      tracker = tracker,
      host = host,
      target = secondMorphed,
      isScrubbing = false,
      isFirstSessionContent = false,
      reducedMotion = false,
    )
    assertEquals(1, host.morphOutCount)
    assertEquals(1, host.morphInCount)
    assertEquals(secondMorphed, host.displayedPresentation)
    assertEquals(1f, host.currentBlockAlpha, 0.0001f)
  }

  @Test
  fun menuKey_opensAndClosesContentMenuOnFilmOrSeriesFrame() {
    assertEquals(
      MenuKeyAction.OPEN_CONTENT_MENU,
      resolveMenuKeyAction(
        appsModalOpen = false,
        drawerMenuOpen = false,
        hasFocusedDrawerApp = false,
        dockOpen = false,
        contextMenuOpen = false,
        hasFocusedDockApp = false,
        dockMoving = false,
        searchOpen = false,
        systemBandOpen = false,
        isEmptyFrameActive = false,
        contentMenuOpen = false,
        castPanelOpen = false,
        isFilmOrSeries = true,
        hasContentMenuOptions = true,
      ),
    )

    assertEquals(
      MenuKeyAction.CLOSE_CONTENT_MENU,
      resolveMenuKeyAction(
        appsModalOpen = false,
        drawerMenuOpen = false,
        hasFocusedDrawerApp = false,
        dockOpen = false,
        contextMenuOpen = false,
        hasFocusedDockApp = false,
        dockMoving = false,
        searchOpen = false,
        systemBandOpen = false,
        isEmptyFrameActive = false,
        contentMenuOpen = true,
        castPanelOpen = false,
        isFilmOrSeries = true,
        hasContentMenuOptions = true,
      ),
    )

    assertEquals(
      MenuKeyAction.NONE,
      resolveMenuKeyAction(
        appsModalOpen = false,
        drawerMenuOpen = false,
        hasFocusedDrawerApp = false,
        dockOpen = false,
        contextMenuOpen = false,
        hasFocusedDockApp = false,
        dockMoving = false,
        searchOpen = false,
        systemBandOpen = false,
        isEmptyFrameActive = false,
        contentMenuOpen = false,
        castPanelOpen = false,
        isFilmOrSeries = false,
        hasContentMenuOptions = true,
      ),
    )

    assertEquals(
      MenuKeyAction.OPEN_DOCK_CONTEXT_MENU,
      resolveMenuKeyAction(
        appsModalOpen = false,
        drawerMenuOpen = false,
        hasFocusedDrawerApp = false,
        dockOpen = true,
        contextMenuOpen = false,
        hasFocusedDockApp = true,
        dockMoving = false,
        searchOpen = false,
        systemBandOpen = false,
        isEmptyFrameActive = false,
        contentMenuOpen = false,
        castPanelOpen = false,
        isFilmOrSeries = true,
        hasContentMenuOptions = true,
      ),
    )
  }

  @Test
  fun shouldPlayIntroOnColdStart_matchesBootAndSetupAndForceRules() {
    assertFalse(
      shouldPlayIntroOnColdStart(
        IntroBootDecisionInput(
          onboarded = false,
          currentBootCount = 10,
          currentBootEpochMs = 1_000_000L,
          lastIntroBootCount = 9,
          lastIntroBootEpochMs = 500_000L,
          debugForceIntro = true,
        ),
      ),
    )
    assertTrue(
      shouldPlayIntroOnColdStart(
        IntroBootDecisionInput(
          onboarded = true,
          currentBootCount = 10,
          currentBootEpochMs = 1_000_000L,
          lastIntroBootCount = 9,
          lastIntroBootEpochMs = 1_000_000L,
        ),
      ),
    )
    assertFalse(
      shouldPlayIntroOnColdStart(
        IntroBootDecisionInput(
          onboarded = true,
          currentBootCount = 10,
          currentBootEpochMs = 1_000_000L,
          lastIntroBootCount = 10,
          lastIntroBootEpochMs = 1_000_000L,
        ),
      ),
    )
    assertTrue(
      shouldPlayIntroOnColdStart(
        IntroBootDecisionInput(
          onboarded = true,
          currentBootCount = 10,
          currentBootEpochMs = 1_000_000L,
          lastIntroBootCount = 10,
          lastIntroBootEpochMs = 1_000_000L,
          debugForceIntro = true,
        ),
      ),
    )
  }

  @Test
  fun onboardingHostState_introLaunchStartsWithoutHomeComposedAndPendingRise() {
    val introHost = OnboardingHostState(
      initialOpen = true,
      initialIntroOnly = true,
      initialIntroFinished = false,
      initialHandledBootIntroCheck = true,
      initialHomeComposed = false,
      initialHomeRisePending = true,
    )
    assertFalse(introHost.homeComposed)
    assertTrue(introHost.homeRisePending)
    assertFalse(introHost.homeReadyForRise)
    assertFalse(introHost.homeRiseComplete)

    val directHomeHost = OnboardingHostState()
    assertTrue(directHomeHost.homeComposed)
    assertFalse(directHomeHost.homeRisePending)
    assertTrue(directHomeHost.homeReadyForRise)
    assertTrue(directHomeHost.homeRiseComplete)
  }
}
