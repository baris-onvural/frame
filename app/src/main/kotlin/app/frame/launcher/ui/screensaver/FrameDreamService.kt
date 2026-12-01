package app.frame.launcher.ui.screensaver

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.SystemClock
import android.service.dreams.DreamService
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.key
import androidx.compose.runtime.withFrameMillis
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.em
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import app.frame.launcher.FrameAppGraph
import app.frame.launcher.data.FramePreferences
import app.frame.launcher.data.GenreTable
import app.frame.launcher.data.LanguagePreferencesRules
import app.frame.launcher.data.PersistedFrameState
import app.frame.launcher.data.model.AppEntry
import app.frame.launcher.data.model.MediaItem
import app.frame.launcher.domain.rules.BurnInDrift
import app.frame.launcher.domain.rules.CinemaDriftTracker
import app.frame.launcher.domain.rules.CinemaSlateRules
import app.frame.launcher.domain.rules.CinemaZonePlacement
import app.frame.launcher.domain.rules.DriftOffset
import app.frame.launcher.domain.rules.LocalUiLanguage
import app.frame.launcher.domain.rules.localeForLanguageTag
import app.frame.launcher.ui.backdrop.BackdropDipObserver
import app.frame.launcher.ui.backdrop.BackdropLayer
import app.frame.launcher.ui.backdrop.BackdropWindowRules
import app.frame.launcher.ui.backdrop.FilmGrainLayer
import app.frame.launcher.ui.backdrop.FilmGrainWarmup
import app.frame.launcher.ui.backdrop.ShadeOverlay
import app.frame.launcher.ui.backdrop.ShadeOverlayWarmup
import app.frame.launcher.ui.components.FrameBrandMark
import app.frame.launcher.ui.stage.CinemaBarsOverlay
import app.frame.launcher.ui.stage.CinemaHudOverlay
import app.frame.launcher.ui.stage.CinemaLogoAndDebugOverlay
import app.frame.launcher.ui.stage.DisplayedCinemaFrame
import app.frame.launcher.ui.components.BRAND_MARK_SETTLED_SPACING_EM
import app.frame.launcher.ui.theme.FrameMotion
import app.frame.launcher.ui.theme.FrameTypography
import app.frame.launcher.ui.theme.pxToDp
import app.frame.launcher.ui.theme.rememberReducedMotion
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

/**
 * §10.5 System screensaver (`DreamService`):
 * - Reuses Frame's §10.3 cinema composables with cached Now frames and on-disk images only.
 * - No interface bands, no hints; any key ends the dream via system behaviour (`isInteractive = false`).
 * - Applies R2 burn-in drift on every frame change during the dip to black.
 * - Empty cache or 60-minute rest shows the small brand mark on black drifting slowly across the screen.
 */
class FrameDreamService : DreamService(), LifecycleOwner, SavedStateRegistryOwner {

  private val lifecycleRegistry = LifecycleRegistry(this)
  private val savedStateRegistryController = SavedStateRegistryController.create(this)
  private val graph by lazy { FrameAppGraph.get(applicationContext) }
  private val lifecycleCoordinator by lazy(LazyThreadSafetyMode.NONE) {
    DreamLifecycleCoordinator(
      currentState = { lifecycleRegistry.currentState },
      dispatchEvent = { lifecycleRegistry.handleLifecycleEvent(it) },
      onReleaseResources = {
        graph.backdropManager.updateMemoryWindow(emptyList(), allowNetwork = false)
      },
    )
  }

  override val lifecycle: Lifecycle
    get() = lifecycleRegistry

  override val savedStateRegistry: SavedStateRegistry
    get() = savedStateRegistryController.savedStateRegistry

  override fun attachBaseContext(newBase: Context) {
    val mirroredLang = FramePreferences.readMirroredUiLanguage(newBase)
    if (mirroredLang != null) {
      val config = Configuration(newBase.resources.configuration).apply {
        setLocale(localeForLanguageTag(mirroredLang))
      }
      super.attachBaseContext(newBase.createConfigurationContext(config))
    } else {
      super.attachBaseContext(newBase)
    }
  }

  override fun onCreate() {
    super.onCreate()
    savedStateRegistryController.performRestore(null)
    lifecycleCoordinator.onCreate()
  }

  override fun onAttachedToWindow() {
    super.onAttachedToWindow()
    lifecycleCoordinator.onAttachedToWindow()
    isInteractive = false
    isFullscreen = true
    isScreenBright = true

    val decorView = window?.decorView ?: return
    decorView.setViewTreeLifecycleOwner(this)
    decorView.setViewTreeSavedStateRegistryOwner(this)

    val composeView = ComposeView(this).apply {
      setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
      setContent {
        ScreensaverRoot(serviceContext = this@FrameDreamService, graph = graph)
      }
    }
    setContentView(composeView)
  }

  override fun onDreamingStarted() {
    isDreaming = true
    super.onDreamingStarted()
    lifecycleCoordinator.onDreamingStarted()
    graph.telemetry.logScreenView("screensaver")
  }

  override fun onDreamingStopped() {
    isDreaming = false
    lifecycleCoordinator.onDreamingStopped()
    super.onDreamingStopped()
  }

  override fun onDetachedFromWindow() {
    isDreaming = false
    lifecycleCoordinator.onDetachedFromWindow()
    super.onDetachedFromWindow()
  }

  override fun onDestroy() {
    isDreaming = false
    lifecycleCoordinator.onDestroy()
    super.onDestroy()
  }

  companion object {
    @Volatile
    var isDreaming: Boolean = false
      private set
  }
}

@Composable
private fun ScreensaverRoot(
  serviceContext: Context,
  graph: FrameAppGraph,
) {
  val systemLocale = remember {
    runCatching { Resources.getSystem()?.configuration?.locales?.get(0) }.getOrNull()
      ?: Locale.getDefault()
  }
  val mirroredUiLanguage = remember(serviceContext) { FramePreferences.readMirroredUiLanguage(serviceContext) }
  val persistedState by graph.framePreferences.stateFlow.collectAsState(initial = PersistedFrameState())
  val activeUiLanguage = if (persistedState.loaded) {
    persistedState.resolvedUiLanguage(systemLocale.toLanguageTag())
  } else {
    mirroredUiLanguage ?: LanguagePreferencesRules.defaultUiLanguage(systemLocale.toLanguageTag())
  }
  val uiLocale = remember(activeUiLanguage) { localeForLanguageTag(activeUiLanguage) }
  val baseConfiguration = LocalConfiguration.current
  val localizedConfiguration = remember(baseConfiguration, uiLocale) {
    Configuration(baseConfiguration).apply { setLocale(uiLocale) }
  }
  val localizedContext = remember(serviceContext, localizedConfiguration) {
    serviceContext.createConfigurationContext(localizedConfiguration)
  }

  CompositionLocalProvider(
    LocalContext provides localizedContext,
    LocalConfiguration provides localizedConfiguration,
    LocalResources provides localizedContext.resources,
    LocalUiLanguage provides activeUiLanguage,
  ) {
    ScreensaverContent(graph = graph, uiLanguage = activeUiLanguage)
  }
}

@Composable
private fun ScreensaverContent(
  graph: FrameAppGraph,
  uiLanguage: String,
) {
  val context = LocalContext.current
  val resources = context.resources
  val reducedMotion = rememberReducedMotion()
  val genreTable = remember(context) { GenreTable.fromContext(context) }

  var cacheLoaded by remember { mutableStateOf(false) }
  var nowItems by remember { mutableStateOf<List<MediaItem>>(emptyList()) }
  var visibleApps by remember { mutableStateOf<List<AppEntry>>(emptyList()) }
  var appsById by remember { mutableStateOf<Map<String, AppEntry>>(emptyMap()) }
  var currentIndex by remember { mutableIntStateOf(0) }
  var cinemaActive by remember { mutableStateOf(false) }
  var cinemaReady by remember { mutableStateOf(false) }
  var displayedCinemaFrame by remember { mutableStateOf<DisplayedCinemaFrame?>(null) }
  val cinemaPlacements = remember { mutableStateMapOf<String, CinemaZonePlacement>() }
  val backdropDip = remember { BackdropDipObserver() }
  val driftTracker = remember { CinemaDriftTracker() }
  var driftOffset by remember { mutableStateOf(DriftOffset(0f, 0f)) }
  val restFadeAlpha = remember { Animatable(1f) }
  var inRestMode by remember { mutableStateOf(false) }
  val restAfterMs = remember(context) {
    ScreensaverRules.DebugRestOverride.getAfterMs(context) ?: FrameMotion.SCREENSAVER_REST_AFTER_MS
  }

  LaunchedEffect(Unit) {
    val persisted = graph.framePreferences.stateFlow.first { it.loaded }
    val catalog = graph.liveCatalogRepository.awaitCachedCatalog()
    val cachedFrames = withContext(Dispatchers.IO) {
      ScreensaverRules.selectCachedNowFrames(catalog) { path ->
        graph.backdropManager.isColorCached(path)
      }
    }
    if (cachedFrames.isNotEmpty()) {
      ShadeOverlayWarmup.prewarm()
      FilmGrainWarmup.prewarm()
    }
    appsById = catalog.apps.associateBy { it.id }
    visibleApps = ScreensaverRules.resolveVisibleApps(catalog, persisted.visibleAppIds)
    nowItems = cachedFrames
    cacheLoaded = true
    if (cachedFrames.isNotEmpty()) {
      withFrameNanos { }
      cinemaActive = true
    }
  }

  val showCinema = cacheLoaded && nowItems.isNotEmpty() && !inRestMode

  LaunchedEffect(showCinema, currentIndex, nowItems) {
    if (!showCinema || nowItems.isEmpty()) return@LaunchedEffect
    val windowPaths = BackdropWindowRules.computeRowWindowPaths(
      items = nowItems,
      focusedIndex = currentIndex,
      wrap = true,
    )
    graph.backdropManager.updateMemoryWindow(
      windowPaths = windowPaths,
      requireGrayscale = true,
      allowNetwork = false,
    )
  }

  val latestIndex by rememberUpdatedState(currentIndex)
  LaunchedEffect(showCinema, nowItems) {
    if (!showCinema || nowItems.size <= 1) return@LaunchedEffect
    while (isActive) {
      val leadMs = 1200L
      delay((FrameMotion.CINEMA_ADVANCE_MS - leadMs).coerceAtLeast(1000L))
      val nextIdx = (latestIndex + 1) % nowItems.size
      val nextItem = nowItems[nextIdx]
      if (!cinemaPlacements.containsKey(nextItem.id)) {
        cinemaPlacements[nextItem.id] = graph.cinemaZoneAnalyzer.getOrAnalyze(nextItem, allowNetwork = false)
      }
      graph.clearLogoManager.prefetch(nextItem.logoPath, allowNetwork = false)
      delay(leadMs)
      if (!isActive) break
      currentIndex = nextIdx
    }
  }

  LaunchedEffect(showCinema, cinemaActive, backdropDip.shownPath, backdropDip.alpha <= 0.001f) {
    if (!showCinema || !cinemaActive) {
      driftTracker.reset()
      driftOffset = DriftOffset(0f, 0f)
    } else {
      driftOffset = driftTracker.onState(
        cinemaMode = true,
        shownPath = backdropDip.shownPath,
        isTransparent = backdropDip.alpha <= 0.001f,
      )
    }
  }

  LaunchedEffect(showCinema, cinemaActive, currentIndex, nowItems, uiLanguage, reducedMotion) {
    if (!showCinema || !cinemaActive || nowItems.isEmpty()) {
      cinemaReady = false
      if (!showCinema) displayedCinemaFrame = null
      return@LaunchedEffect
    }
    val target = ScreensaverRules.resolveFrameTarget(
      nowItems = nowItems,
      index = currentIndex,
      visibleApps = visibleApps,
      appsById = appsById,
    ) ?: return@LaunchedEffect
    val item = target.item
    val hadPreviousReady = cinemaReady && displayedCinemaFrame != null
    cinemaReady = false
    if (!hadPreviousReady) {
      displayedCinemaFrame = DisplayedCinemaFrame(
        item = item,
        providerNames = target.providerNames,
        inChannel = false,
        channelApp = null,
        isWatched = false,
        placement = cinemaPlacements[item.id],
        logoPair = item.logoPath?.takeIf { it.isNotBlank() }?.let { graph.clearLogoManager.getCached(it) },
      )
    }
    val minSwapWaitMs = when {
      reducedMotion -> 0L
      hadPreviousReady -> 620L
      else -> 0L
    }
    val startMs = SystemClock.uptimeMillis()
    val placement = cinemaPlacements[item.id]
      ?: graph.cinemaZoneAnalyzer.getOrAnalyze(item, allowNetwork = false).also {
        cinemaPlacements[item.id] = it
      }
    val logoPair = if (!item.logoPath.isNullOrBlank()) {
      graph.clearLogoManager.getCached(item.logoPath)
        ?: graph.clearLogoManager.load(item.logoPath, allowNetwork = false)
    } else {
      null
    }
    val remain = minSwapWaitMs - (SystemClock.uptimeMillis() - startMs)
    if (remain > 0L) delay(remain)
    if (!isActive) return@LaunchedEffect

    displayedCinemaFrame = DisplayedCinemaFrame(
      item = item,
      providerNames = target.providerNames,
      inChannel = false,
      channelApp = null,
      isWatched = false,
      placement = placement,
      logoPair = logoPair,
    )
    withFrameNanos { }
    cinemaReady = true
  }

  LaunchedEffect(showCinema, reducedMotion, restAfterMs) {
    if (!showCinema) return@LaunchedEffect
    delay(restAfterMs)
    if (reducedMotion) {
      restFadeAlpha.snapTo(0f)
    } else {
      restFadeAlpha.animateTo(
        targetValue = 0f,
        animationSpec = tween(
          durationMillis = FrameMotion.SCREENSAVER_REST_FADE_MS,
          easing = FrameMotion.Ease,
        ),
      )
    }
    inRestMode = true
    graph.backdropManager.updateMemoryWindow(emptyList(), allowNetwork = false)
  }

  Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
    if (!cacheLoaded) return@Box

    if (nowItems.isEmpty() || inRestMode) {
      RestBrandMarkOnBlack(modifier = Modifier.fillMaxSize())
      return@Box
    }

    val safeIndex = currentIndex.coerceIn(0, nowItems.lastIndex)
    val currentItem = nowItems[safeIndex]
    val incomingCinemaPivot = (cinemaPlacements[currentItem.id] ?: displayedCinemaFrame?.placement)
      ?.best
      ?.let { (it.xFraction + it.wFraction * 0.5f) to (it.yFraction + it.hFraction * 0.5f) }
      ?: (0.5f to 0.5f)
    val unitPx = with(LocalDensity.current) { pxToDp(1f).toPx() }.coerceAtLeast(0.5f)
    val cinemaBarFractionState = remember { mutableFloatStateOf(0.11f) }
    val slateData = displayedCinemaFrame?.let { frame ->
      CinemaSlateRules.buildSlate(
        resources = resources,
        item = frame.item,
        providerNames = frame.providerNames,
        inChannel = false,
        channelApp = null,
        uiLanguageTag = uiLanguage,
        isWatched = false,
        genreTable = genreTable,
      )
    }

    Box(
      modifier = Modifier
        .fillMaxSize()
        .graphicsLayer {
          translationX = driftOffset.xPx * unitPx
          translationY = driftOffset.yPx * unitPx
          scaleX = 0.78f
          scaleY = 0.78f
          transformOrigin = TransformOrigin.Center
        },
    ) {
      BackdropLayer(
        backdropPath = currentItem.backdropPath,
        nextPrefetchPath = null,
        backdropManager = graph.backdropManager,
        grayscaleLocked = false,
        dimAlpha = 0f,
        cinemaMode = true,
        incomingCinemaPivot = incomingCinemaPivot,
        useCinemaDip = true,
        allowNetwork = false,
        dipObserver = backdropDip,
        modifier = Modifier.fillMaxSize(),
      )
      ShadeOverlay(
        cinemaMode = true,
        dipAlpha = { backdropDip.alpha },
        modifier = Modifier.fillMaxSize(),
      )
      CinemaLogoAndDebugOverlay(
        cinemaMode = cinemaActive,
        cinemaReady = cinemaReady,
        zoneDebug = false,
        item = displayedCinemaFrame?.item ?: currentItem,
        clearLogoPair = displayedCinemaFrame?.logoPair,
        placement = displayedCinemaFrame?.placement,
        dipAlpha = { backdropDip.alpha },
      )
    }

    CinemaBarsOverlay(
      fractionState = cinemaBarFractionState,
      driftOffset = driftOffset,
      dipAlpha = { backdropDip.alpha },
    )

    CinemaHudOverlay(
      cinemaMode = cinemaActive,
      cinemaReady = cinemaReady,
      slate = slateData,
      driftOffset = driftOffset,
      dipAlpha = { backdropDip.alpha },
    )

    FilmGrainLayer(
      animateGrain = true,
      shiftEnabled = true,
      modifier = Modifier.fillMaxSize(),
    )

    val fadeAlpha = restFadeAlpha.value
    if (fadeAlpha < 0.999f) {
      Canvas(modifier = Modifier.fillMaxSize()) {
        drawRect(Color.Black, alpha = (1f - fadeAlpha).coerceIn(0f, 1f))
      }
    }
  }
}

/**
 * §10.5 rest / empty cache: the brand mark is born with its opening motion at a new safe-area position
 * each cycle (born -> hold 6 s -> fade 1 s -> black 2 s -> next), positions from R2, never twice in a row. The
 * F corner is the anchor: it is drawn at the chosen point and never moves.
 */
@Composable
private fun RestBrandMarkOnBlack(
  modifier: Modifier = Modifier,
) {
  val reducedMotion = rememberReducedMotion()
  val density = LocalDensity.current
  val textMeasurer = rememberTextMeasurer()
  // The signature's settled size (F corner + gap + FRAME at its final letter spacing). The F corner is the
  // anchor: positions are chosen against this fixed size, so the F never moves while FRAME appears.
  val markSize = remember(density, textMeasurer) {
    val text = textMeasurer.measure(
      text = AnnotatedString("FRAME"),
      style = FrameTypography.fmark.copy(letterSpacing = BRAND_MARK_SETTLED_SPACING_EM.em),
      maxLines = 1,
    )
    with(density) {
      val f = pxToDp(20f).toPx()
      val gap = pxToDp(16f).toPx()
      IntSize((f + gap + text.size.width).toInt() + 1, maxOf(f.toInt(), text.size.height))
    }
  }
  var elapsedMs by remember { mutableLongStateOf(0L) }

  LaunchedEffect(reducedMotion) {
    val startMs = SystemClock.uptimeMillis()
    if (reducedMotion) {
      while (isActive) {
        elapsedMs = SystemClock.uptimeMillis() - startMs
        delay(250L)
      }
    } else {
      while (isActive) {
        withFrameMillis {
          elapsedMs = SystemClock.uptimeMillis() - startMs
        }
      }
    }
  }

  BoxWithConstraints(modifier = modifier.background(Color.Black)) {
    val fullW = constraints.maxWidth.toFloat()
    val fullH = constraints.maxHeight.toFloat()
    val safeX = with(density) { pxToDp(120f).toPx() }
    val safeY = with(density) { pxToDp(90f).toPx() }
    val travelW = (fullW - 2f * safeX - markSize.width).coerceAtLeast(0f)
    val travelH = (fullH - 2f * safeY - markSize.height).coerceAtLeast(0f)

    val cycle = BurnInDrift.restMarkCycleAt(elapsedMs)
    val markAlpha = BurnInDrift.restMarkAlphaAt(elapsedMs, smoothFade = !reducedMotion)
    if (markAlpha > 0f) {
      // A fresh composition per cycle restarts the opening motion at the new position.
      key(cycle) {
        val (fx, fy) = BurnInDrift.restMarkFractionForCycle(cycle)
        FrameBrandMark(
          replayKey = 1,
          modifier = Modifier
            .graphicsLayer {
              translationX = safeX + travelW * fx
              translationY = safeY + travelH * fy
              alpha = markAlpha
            },
        )
      }
    }
  }
}
