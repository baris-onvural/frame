package app.frame.launcher.ui.stage

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import app.frame.launcher.R
import app.frame.launcher.data.FramePreferences
import app.frame.launcher.data.GenreTable
import app.frame.launcher.data.NetworkMonitor
import app.frame.launcher.data.ProviderMapRepository
import app.frame.launcher.data.SystemTargetResolver
import app.frame.launcher.data.live.LiveCatalogRepository
import app.frame.launcher.data.trakt.TraktClient
import app.frame.launcher.domain.rules.CinemaSlateRules
import app.frame.launcher.domain.rules.CinemaZoneAnalyzer
import app.frame.launcher.domain.rules.LocalLogoNoneIds
import app.frame.launcher.domain.rules.LogoAnalyzer
import app.frame.launcher.ui.backdrop.BackdropManager
import app.frame.launcher.ui.theme.FrameColors
import app.frame.launcher.ui.theme.pxToDp

@Composable
fun FrameStage1Screen(
  framePreferences: FramePreferences,
  networkMonitor: NetworkMonitor,
  providerMapRepository: ProviderMapRepository,
  systemTargetResolver: SystemTargetResolver,
  logoAnalyzer: LogoAnalyzer,
  cinemaZoneAnalyzer: CinemaZoneAnalyzer,
  backdropManager: BackdropManager,
  clearLogoManager: ClearLogoManager,
  liveCatalogRepository: LiveCatalogRepository,
  traktClient: TraktClient,
  hasTvListingsPermission: () -> Boolean,
  @Suppress("UNUSED_PARAMETER") onRequestTvListingsPermission: ((Boolean) -> Unit) -> Unit,
  drawerArtManager: DrawerArtManager? = null,
  @Suppress("UNUSED_PARAMETER") onUiLanguageChange: (String) -> Unit = {},
  onRegisterScreenOffHandler: (((() -> Unit)?) -> Unit) = {},
  windowFocusToken: Int = 0,
  fallbackMenuKeyToken: Int = 0,
  activityInteractionSeq: Int = 0,
  onRequestVoiceSearch: (java.util.Locale, (String) -> Unit) -> Unit = { _, _ -> },
  onboardingHostState: OnboardingHostState = remember { OnboardingHostState() },
) {
  val state = rememberStageStateHolder(
    framePreferences = framePreferences,
    networkMonitor = networkMonitor,
    providerMapRepository = providerMapRepository,
    systemTargetResolver = systemTargetResolver,
    logoAnalyzer = logoAnalyzer,
    cinemaZoneAnalyzer = cinemaZoneAnalyzer,
    backdropManager = backdropManager,
    clearLogoManager = clearLogoManager,
    drawerArtManager = drawerArtManager,
    liveCatalogRepository = liveCatalogRepository,
    traktClient = traktClient,
    hasTvListingsPermission = hasTvListingsPermission,
    onRequestVoiceSearch = onRequestVoiceSearch,
    windowFocusToken = windowFocusToken,
    fallbackMenuKeyToken = fallbackMenuKeyToken,
    activityInteractionSeq = activityInteractionSeq,
    onboardingHostState = onboardingHostState,
  )
  val derived = rememberStageDerivedState(state)

  DisposableEffect(state, onRegisterScreenOffHandler) {
    onRegisterScreenOffHandler { state.handleScreenOff() }
    onDispose { onRegisterScreenOffHandler(null) }
  }

  StageCatalogAndAppEffects(state = state, derived = derived)
  StagePlaybackAndIdleEffects(state = state, derived = derived)

  val unitPx = with(state.density) { pxToDp(1f).toPx() }.coerceAtLeast(0.5f)

  val cinemaDipAlpha: () -> Float = {
    if (state.cinemaLayerOn && !state.cinemaSnapped) state.backdropDip.alpha else 1f
  }

  CompositionLocalProvider(LocalLogoNoneIds provides state.logoNoneIds) {
    Box(
      modifier = Modifier
        .fillMaxSize()
        .background(if (state.cinemaLayerOn) Color.Black else FrameColors.Bg)
        .focusRequester(state.rootFocusRequester)
        .onFocusChanged { state.rootHasFocus = it.hasFocus }
        .focusable()
        .stageKeyHandler(state = state, derived = derived),
    ) {
      StageScalableScene(
        sceneScaleState = derived.sceneScaleState,
        cinemaBarFractionState = derived.cinemaBarFractionState,
        cinemaDriftOffset = state.cinemaDriftOffset,
        backdropItem = derived.backdropItem,
        cinemaPlacements = state.cinemaPlacements,
        searchOpen = state.searchOpen,
        appsModalOpen = state.appsModalOpen,
        cinemaMode = state.cinemaLayerOn,
        isEmptyFrameActive = derived.displayedEmptyFrameActive,
        isBToNormalTransitioning = state.isBToNormalTransitioning,
        ownImageCoverActive = derived.ownImageCoverActive,
        bToNormalAnim = state.bToNormalAnim,
        dockOpen = state.dockOpen,
        settledBackdropPath = state.settledBackdropPath,
        backdropManager = state.backdropManager,
        grayscaleLocked = derived.grayscaleLocked,
        instantInitialDip = state.holdDevelopForHomeRise,
        holdDevelop = state.holdDevelopForHomeRise,
        backdropDimAlpha = derived.backdropDimAlpha,
        trailerExitSnap = state.cinemaSnapped,
        networkRefreshToken = state.networkRefreshToken,
        backdropDip = state.backdropDip,
        onBackdropReady = { state.readyBackdropPath = it },
        isCOwnImageActive = derived.isCOwnImageActive,
        currentReelItem = derived.currentReelItem,
        displayedCinemaFrame = state.displayedCinemaFrame,
        cinemaReady = state.cinemaReady,
        zoneDebug = state.zoneDebug,
      )

      if (derived.ownImageRectActive && !derived.displayedEmptyFrameActive) {
        OwnImageFrameView(
          assets = derived.resolvedOwn!!.second,
          dipAlpha = { state.backdropDip.alpha },
          grayscaleLocked = derived.grayscaleLocked || state.holdDevelopForHomeRise,
          dimAlpha = derived.backdropDimAlpha,
          cornersVisible = !state.dockOpen && !state.systemBandOpen && !state.appsModalOpen && !state.searchOpen,
          cornerReplayKey = state.buttonCornerReplayKey,
          cinemaProgress = derived.ownImageCinemaProgress,
          layerAlpha = derived.ownImageLayerAlpha,
          cinemaMode = state.cinemaLayerOn && !state.cinemaOnNowRedirect,
          zoomPivot = derived.ownImageZoomPivot,
          modifier = Modifier.fillMaxSize(),
        )
      }

      if (!state.searchOpen && !state.appsModalOpen) {
        CinemaBarsOverlay(
          fractionState = derived.cinemaBarFractionState,
          driftOffset = state.cinemaDriftOffset,
          dipAlpha = cinemaDipAlpha,
        )
        val cinemaFrame = state.displayedCinemaFrame
        val cinemaContext = LocalContext.current
        val cinemaGenreTable = remember(cinemaContext) { GenreTable.fromContext(cinemaContext) }
        val slateData = cinemaFrame?.let { frame ->
          CinemaSlateRules.buildSlate(
            resources = state.resources,
            item = frame.item,
            providerNames = frame.providerNames,
            inChannel = frame.inChannel,
            channelApp = frame.channelApp,
            uiLanguageTag = state.uiLanguage,
            isWatched = frame.isWatched,
            genreTable = cinemaGenreTable,
          )
        }
        CinemaHudOverlay(
          cinemaMode = state.cinemaLayerOn,
          frozen = state.cinemaPrecomposed,
          cinemaReady = state.cinemaReady && !state.cinemaSnapped,
          slate = slateData,
          driftOffset = state.cinemaDriftOffset,
          barFractionState = derived.cinemaBarFractionState,
          dipAlpha = cinemaDipAlpha,
        )
      }

      StageMainUiLayer(
        state = state,
        derived = derived,
        unitPx = unitPx,
      )

      StageSecondaryOverlays(
        state = state,
        derived = derived,
        unitPx = unitPx,
      )

      val showBootCurtain = !state.onboardingHostState.handledBootIntroCheck ||
        (state.onboardingHostState.open && !state.onboardingHostState.introFinished)
      if (showBootCurtain || state.onboardingHostState.homeRisePending) {
        Canvas(modifier = Modifier.fillMaxSize()) {
          val a = if (showBootCurtain) 1f else (1f - state.homeRiseAlpha.value).coerceIn(0f, 1f)
          if (a > 0.001f) {
            drawRect(Color.Black, alpha = a)
          }
        }
      }
    }
  }
}
