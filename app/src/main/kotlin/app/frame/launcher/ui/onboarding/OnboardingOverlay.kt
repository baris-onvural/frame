package app.frame.launcher.ui.onboarding

import android.graphics.Bitmap
import android.graphics.drawable.AnimatedVectorDrawable
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.view.View
import android.view.animation.PathInterpolator
import android.widget.ImageView
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.tv.material3.Text
import app.frame.launcher.BuildConfig
import app.frame.launcher.R
import app.frame.launcher.data.FramePreferences
import app.frame.launcher.data.ProviderMapRepository
import app.frame.launcher.data.SetupLanguageChoices
import app.frame.launcher.data.live.IntroReelStore
import app.frame.launcher.data.live.LiveCatalogRepository
import app.frame.launcher.data.model.AppEntry
import app.frame.launcher.data.model.MediaItem
import app.frame.launcher.data.trakt.TraktClient
import app.frame.launcher.domain.rules.LiveDataRules
import app.frame.launcher.domain.rules.LocalUiLanguage
import app.frame.launcher.domain.rules.LogoAnalyzer
import app.frame.launcher.domain.rules.uppercaseForLanguage
import app.frame.launcher.ui.components.drawHintCanvas
import app.frame.launcher.ui.components.measureHintCanvas
import app.frame.launcher.ui.backdrop.BackdropLayer
import app.frame.launcher.ui.backdrop.BackdropManager
import app.frame.launcher.ui.backdrop.FilmGrainLayer
import app.frame.launcher.ui.backdrop.FilmGrainWarmup
import app.frame.launcher.ui.backdrop.ShadeOverlayWarmup
import app.frame.launcher.ui.components.FrameCorners
import app.frame.launcher.ui.components.LoadingTiming
import app.frame.launcher.ui.stage.VectorIcon
import app.frame.launcher.ui.icons.FrameIcons
import app.frame.launcher.ui.stage.SearchAppsShadeOverlay
import app.frame.launcher.ui.theme.ArchivoW400Wdth100
import app.frame.launcher.ui.theme.ArchivoW400Wdth112
import app.frame.launcher.ui.theme.ArchivoW600Wdth125
import app.frame.launcher.ui.theme.ArchivoW700Wdth125
import app.frame.launcher.ui.theme.ArchivoW800Wdth118
import app.frame.launcher.ui.theme.CapHeightTrimLineStyle
import app.frame.launcher.ui.theme.CapHeightTrimPlatformStyle
import app.frame.launcher.ui.theme.FrameColors
import app.frame.launcher.ui.theme.FrameMotion
import app.frame.launcher.ui.theme.FrameTypography
import app.frame.launcher.ui.theme.IBMPlexMonoFamily
import app.frame.launcher.ui.theme.InstrumentSansFamily
import app.frame.launcher.ui.theme.NaturalLineStyle
import app.frame.launcher.ui.theme.pxToDp
import app.frame.launcher.ui.theme.pxToSp
import app.frame.launcher.ui.theme.rememberReducedMotion
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val TAG = "OnboardingOverlay"
private const val REEL_LOG_TAG = "FrameReel"
private const val HOLD_LINE_WAITING = 0
private const val HOLD_LINE_SHOWN = 1
private const val HOLD_LINE_CANCELLED = 2

private val KD_STEP_EASE = CubicBezierEasing(0.3f, 0.0f, 0.1f, 1.0f)
private val KD_COLLAPSE_EASE = CubicBezierEasing(0.7f, 0.0f, 0.2f, 1.0f)
private val SLAM_EASE = CubicBezierEasing(0.2f, 0.9f, 0.25f, 1.15f)

private data class OnboardingCutFrame(
  val key: String,
  val slateTitle: String,
  val slateTitleLanguageTag: String,
  val year: String,
  val bitmap: ImageBitmap? = null,
)

data class OnboardingSetupDeps(
  val backdropManager: BackdropManager,
  val providerMapRepository: ProviderMapRepository,
  val logoAnalyzer: LogoAnalyzer,
  val clearLogoManager: app.frame.launcher.ui.stage.ClearLogoManager,
  val liveCatalogRepository: LiveCatalogRepository,
  val traktClient: TraktClient,
)

/**
 * §8.12 First-launch setup + §8.12.1 Intro reel:
 * - First launch (`introOnly = false`): Welcome -> Platforms -> Languages -> Account (Trakt) -> Permission -> Hold -> Intro reel -> Home.
 * - Boot / wake (`introOnly = true`): §8.12.1 intro montage from `IntroReelStore` + `frame_intro.ogg` + FRAME slam & slogan.
 */
@Composable
fun OnboardingOverlay(
  open: Boolean,
  hasPreGrantedPermission: Boolean,
  introReelStore: IntroReelStore,
  framePreferences: FramePreferences,
  setupDepsProvider: () -> OnboardingSetupDeps,
  initialSelectedPlatformIds: List<String>? = null,
  initialLanguages: SetupLanguageChoices,
  editStep: SetupStepId? = null,
  initialTraktConnected: Boolean = false,
  initialTraktUsername: String? = null,
  initialTraktWatchlistCount: Int = 0,
  introOnly: Boolean = false,
  homeReadyForRise: Boolean = true,
  debugStepOverride: Int?,
  debugGrantedOverride: Boolean?,
  debugTimeOverrideSec: Float?,
  debugReplayToken: Int,
  grainShiftEnabled: Boolean = true,
  onUiLanguageChange: (String) -> Unit = {},
  onAcceptDataNotice: () -> Unit = {},
  onStandaloneDataAccepted: () -> Unit = {},
  onIntroReelStarted: () -> Unit = {},
  onFirstCutShown: () -> Unit = {},
  onIntroFinished: () -> Unit = {},
  onStartHomeBuild: () -> Unit = {},
  onRequestPermission: ((Boolean) -> Unit) -> Unit,
  onEditPlatformsComplete: (selectedPlatformIds: List<String>) -> Unit = {},
  onEditLanguagesComplete: (languageChoices: SetupLanguageChoices) -> Unit = {},
  onEditTraktConnected: () -> Unit = {},
  onEditTraktDisconnected: () -> Unit = {},
  onEditAccountComplete: () -> Unit = {},
  onEditPermissionComplete: (newlyGranted: Boolean) -> Unit = {},
  onRegisterEditIdleClose: ((() -> Unit)?) -> Unit = {},
  onComplete: () -> Unit,
  onOpaqueLayerDrawn: () -> Unit = {},
  modifier: Modifier = Modifier,
) {
  val context = LocalContext.current
  val reducedMotion = rememberReducedMotion()
  val overlayFocusRequester = remember { FocusRequester() }

  var mounted by remember { mutableStateOf(open) }
  val isMounted = open || mounted
  val isEditMode = editStep != null
  val startInReel = !isEditMode && (introOnly || debugStepOverride == 5)
  val overlayAlpha = remember { Animatable(if (open) 1f else 0f) }
  var immediateCutOnClose by remember { mutableStateOf(false) }
  var skipRequested by remember { mutableStateOf(false) }
  var holdingForHome by remember { mutableStateOf(false) }
  var holdStartElapsedMs by remember { mutableLongStateOf(0L) }
  var holdLineState by remember { mutableStateOf(AtomicInteger(HOLD_LINE_WAITING)) }
  var holdLineShownAtElapsedMs by remember { mutableLongStateOf(0L) }
  var loadingLineView by remember { mutableStateOf<ImageView?>(null) }
  var loadingLineAvd by remember { mutableStateOf<AnimatedVectorDrawable?>(null) }
  val fadeToBlackAlpha = remember { Animatable(0f) }
  val activeMpRef = remember { AtomicReference<MediaPlayer?>(null) }
  val latestHomeReadyForRise by rememberUpdatedState(homeReadyForRise)

  var inSetupSteps by remember { mutableStateOf(!startInReel) }

  // External debug / replay commands
  LaunchedEffect(open, debugReplayToken, introOnly, debugStepOverride, editStep) {
    if (open) {
      inSetupSteps = !startInReel
      immediateCutOnClose = false
      skipRequested = false
      holdingForHome = false
      holdStartElapsedMs = 0L
      holdLineShownAtElapsedMs = 0L
      holdLineState = AtomicInteger(HOLD_LINE_WAITING)
      loadingLineAvd?.stop()
      loadingLineAvd = null
      loadingLineView = null
      fadeToBlackAlpha.snapTo(0f)
      mounted = true
      if (startInReel) {
        if (!introOnly) onIntroReelStarted()
        // §8.12.1: Cuts directly from black into the first film (no opening fade gap)
        overlayAlpha.snapTo(1f)
      } else {
        val inMs = if (reducedMotion) 0 else if (isEditMode) FrameMotion.OVERLAY_IN_MS else 600
        overlayAlpha.animateTo(
          targetValue = 1f,
          animationSpec = tween(durationMillis = inMs, easing = FrameMotion.Ease),
        )
      }
    } else if (mounted) {
      loadingLineAvd?.stop()
      loadingLineAvd = null
      loadingLineView = null
      if (immediateCutOnClose) {
        overlayAlpha.snapTo(0f)
      } else {
        val outMs = if (reducedMotion) 0 else if (isEditMode) FrameMotion.OVERLAY_OUT_MS else 800
        overlayAlpha.animateTo(
          targetValue = 0f,
          animationSpec = tween(durationMillis = outMs, easing = FrameMotion.Ease),
        )
      }
      mounted = false
      immediateCutOnClose = false
      skipRequested = false
      holdingForHome = false
      holdStartElapsedMs = 0L
      holdLineShownAtElapsedMs = 0L
      holdLineState = AtomicInteger(HOLD_LINE_WAITING)
      fadeToBlackAlpha.snapTo(0f)
      inSetupSteps = false
    }
  }

  LaunchedEffect(holdingForHome, open, reducedMotion, debugTimeOverrideSec) {
    if (!holdingForHome || !open) return@LaunchedEffect
    val stateRef = holdLineState
    val startMs = holdStartElapsedMs
    val timerJob = if (reducedMotion && debugTimeOverrideSec == null) {
      stateRef.compareAndSet(HOLD_LINE_WAITING, HOLD_LINE_CANCELLED)
      null
    } else {
      launch(Dispatchers.Default) {
        delay(LoadingTiming.SHOW_DELAY_MS)
        if (stateRef.compareAndSet(HOLD_LINE_WAITING, HOLD_LINE_SHOWN)) {
          val shownNow = SystemClock.elapsedRealtime()
          holdLineShownAtElapsedMs = shownNow
          if (BuildConfig.DEBUG) {
            Log.i(
              "FrameIntro",
              "loadingLineShown sinceProcStartMs=${shownNow - Process.getStartElapsedRealtime()}",
            )
          }
        }
      }
    }

    // Let the render-thread loading line view attach & sync to RenderThread before home build starts
    withFrameNanos { }
    withFrameNanos { }
    onStartHomeBuild()

    snapshotFlow { latestHomeReadyForRise }.first { it }

    val nowMs = SystemClock.elapsedRealtime()
    val elapsedHoldMs = nowMs - startMs
    if (elapsedHoldMs < LoadingTiming.SHOW_DELAY_MS &&
      stateRef.compareAndSet(HOLD_LINE_WAITING, HOLD_LINE_CANCELLED)
    ) {
      timerJob?.cancel()
      loadingLineAvd?.stop()
      loadingLineView?.visibility = View.GONE
    } else {
      if (stateRef.compareAndSet(HOLD_LINE_WAITING, HOLD_LINE_SHOWN)) {
        val shownAt = startMs + LoadingTiming.SHOW_DELAY_MS
        holdLineShownAtElapsedMs = shownAt
        if (BuildConfig.DEBUG) {
          Log.i(
            "FrameIntro",
            "loadingLineShown sinceProcStartMs=${shownAt - Process.getStartElapsedRealtime()}",
          )
        }
      }
      if (stateRef.get() == HOLD_LINE_SHOWN) {
        val shownAt = holdLineShownAtElapsedMs.takeIf { it > 0L }
          ?: (startMs + LoadingTiming.SHOW_DELAY_MS)
        val remainMinMs = LoadingTiming.hideDelayMs(shownAt, SystemClock.elapsedRealtime())
        if (remainMinMs > 0L) {
          delay(remainMinMs)
        }
      }
    }
    timerJob?.cancel()

    if (reducedMotion && debugTimeOverrideSec == null) {
      fadeToBlackAlpha.snapTo(1f)
      loadingLineAvd?.stop()
      loadingLineView?.visibility = View.GONE
    } else {
      if (stateRef.get() == HOLD_LINE_SHOWN) {
        loadingLineView?.animate()?.cancel()
        loadingLineView?.animate()
          ?.alpha(0f)
          ?.setDuration(FrameMotion.REEL_FADE_TO_BLACK_MS.toLong())
          ?.setInterpolator(PathInterpolator(0.2f, 0.8f, 0.2f, 1.0f))
          ?.start()
      }
      fadeToBlackAlpha.animateTo(
        targetValue = 1f,
        animationSpec = tween(
          durationMillis = FrameMotion.REEL_FADE_TO_BLACK_MS,
          easing = FrameMotion.Ease,
        ),
      )
      loadingLineAvd?.stop()
      loadingLineView?.visibility = View.GONE
    }
    immediateCutOnClose = true
    onComplete()
  }

  LaunchedEffect(isMounted, inSetupSteps) {
    if (isMounted && !inSetupSteps) {
      delay(60L)
      runCatching { overlayFocusRequester.requestFocus() }
    }
  }

  if (!isMounted) return

  // Step 0 cut frames + MediaPlayer (§8.12.1 reads only the prepared package, kept in RAM only during playback)
  val hudHeightDesignPx = rememberHudHeightDesignPx()
  var reelFrames by remember { mutableStateOf<List<OnboardingCutFrame>>(emptyList()) }
  var activeCutTimes by remember { mutableStateOf(FloatArray(0)) }
  var timelineElapsedSec by remember { mutableFloatStateOf(debugTimeOverrideSec ?: 0f) }
  var timelineRunning by remember { mutableStateOf(false) }

  fun enterSignatureHold(wasSkipped: Boolean) {
    if (holdingForHome) return
    if (BuildConfig.DEBUG) {
      Log.i(
        "FrameIntro",
        "reelEnd sinceProcStartMs=${SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime()} skipped=$wasSkipped",
      )
    }
    onFirstCutShown()
    timelineElapsedSec = 8.2f
    timelineRunning = false
    holdLineState = AtomicInteger(HOLD_LINE_WAITING)
    holdLineShownAtElapsedMs = 0L
    holdStartElapsedMs = SystemClock.elapsedRealtime()
    holdingForHome = true
    onIntroFinished()
  }

  LaunchedEffect(isMounted, open, inSetupSteps, editStep, debugReplayToken, debugTimeOverrideSec, hudHeightDesignPx, reducedMotion) {
    if (!isMounted || !open || inSetupSteps || editStep != null) {
      timelineRunning = false
      reelFrames = emptyList()
      activeCutTimes = FloatArray(0)
      return@LaunchedEffect
    }

    val store = introReelStore
    store.beginPlayback()
    var playbackSessionEnded = false
    fun finishPlaybackSession() {
      if (!playbackSessionEnded) {
        playbackSessionEnded = true
        store.endPlayback()
      }
    }

    val allocatedBitmaps = mutableListOf<Bitmap>()
    var released = false
    val mainHandler = Handler(Looper.getMainLooper())

    fun releaseBitmaps(immediateRecycle: Boolean) {
      if (released) return
      released = true
      reelFrames = emptyList()
      val snapshot = allocatedBitmaps.toList()
      allocatedBitmaps.clear()
      if (snapshot.isEmpty()) return
      if (immediateRecycle) {
        snapshot.forEach { if (!it.isRecycled) it.recycle() }
      } else {
        mainHandler.postDelayed({
          snapshot.forEach { if (!it.isRecycled) it.recycle() }
        }, 100L)
      }
    }

    var prepJob: Job? = null
    var mp: MediaPlayer? = null
    try {
      val mpDeferred = async(Dispatchers.IO) {
        if (reducedMotion && debugTimeOverrideSec == null) {
          null
        } else {
          runCatching { MediaPlayer.create(context, R.raw.frame_intro) }.getOrNull().also { created ->
            if (!activeMpRef.compareAndSet(null, created)) {
              runCatching { created?.release() }
            }
          }
        }
      }
      val plan = withContext(Dispatchers.IO) {
        FilmGrainWarmup.prewarm()
        ShadeOverlayWarmup.prewarm()
        store.prepareBeforeT0(
          gateCount = IntroReelStore.PLAYBACK_GATE_COUNT,
          gateTimeoutMs = IntroReelStore.PLAYBACK_GATE_TIMEOUT_MS,
          decodeBitmap = { file -> decodeBakedCutArgb8888(file) },
          recycleBitmap = { bmp -> if (!bmp.isRecycled) bmp.recycle() },
        )
      }

      val fixedDebugT = debugTimeOverrideSec
      if (reducedMotion && fixedDebugT == null) {
        plan.preDecoded.values.forEach { if (!it.isRecycled) it.recycle() }
        finishPlaybackSession()
        Log.i(
          REEL_LOG_TAG,
          "FrameReel play version=${plan.version} cuts=${plan.cuts.size} " +
            "decodedBeforeT0=${plan.preDecoded.size} " +
            "dropped=${plan.dropped.joinToString(prefix = "[", postfix = "]")} " +
            "source=${plan.source.logValue} " +
            "sinceProcStartMs=${SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime()}",
        )
        enterSignatureHold(wasSkipped = false)
        return@LaunchedEffect
      }

      plan.preDecoded.values.forEach { bmp -> allocatedBitmaps.add(bmp) }
      val workingFrames = plan.cuts.mapIndexed { idx, cut ->
        OnboardingCutFrame(
          key = cut.tmdbKey,
          slateTitle = cut.slateTitle,
          slateTitleLanguageTag = cut.slateTitleLanguageTag,
          year = cut.year,
          bitmap = plan.preDecoded[idx]?.asImageBitmap(),
        )
      }.toMutableList()

      activeCutTimes = activeReelCutTimes(plan.cuts.size)
      reelFrames = workingFrames.toList()

      Log.i(
        REEL_LOG_TAG,
        "FrameReel play version=${plan.version} cuts=${plan.cuts.size} " +
          "decodedBeforeT0=${plan.preDecoded.size} " +
          "dropped=${plan.dropped.joinToString(prefix = "[", postfix = "]")} " +
          "source=${plan.source.logValue} " +
          "sinceProcStartMs=${SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime()}",
      )

      val remainingIndices = plan.cuts.indices.filter { it !in plan.preDecoded }
      if (remainingIndices.isEmpty()) {
        finishPlaybackSession()
      } else {
        prepJob = launch(Dispatchers.IO) {
          try {
            for (i in remainingIndices) {
              if (!isActive) break
              val cut = plan.cuts[i]
              val bmp = decodeBakedCutArgb8888(store.cutFile(cut.fileName))
              withContext(Dispatchers.Main.immediate) {
                if (released || !isActive) {
                  bmp?.recycle()
                } else if (bmp != null) {
                  allocatedBitmaps.add(bmp)
                  workingFrames[i] = workingFrames[i].copy(bitmap = bmp.asImageBitmap())
                  reelFrames = workingFrames.toList()
                }
              }
            }
          } finally {
            finishPlaybackSession()
          }
        }
      }

      if (fixedDebugT != null) {
        timelineElapsedSec = fixedDebugT
        timelineRunning = false
        prepJob?.join()
        awaitCancellation()
      } else {
        // Wait at least 1-2 frames so the warmup Canvas renders before t0
        withFrameNanos { }
        withFrameNanos { }
        if (skipRequested || holdingForHome) {
          return@LaunchedEffect
        }
        mp = mpDeferred.await()
        if (mp != null) {
          activeMpRef.set(mp)
        }
        if (skipRequested || holdingForHome) {
          return@LaunchedEffect
        }
        timelineElapsedSec = 0f
        timelineRunning = true
        val t0Ns = System.nanoTime()
        runCatching { mp?.start() }
        var firstCutNotified = false
        while (true) {
          withFrameNanos { nowNs ->
            val audioPosMs = if (skipRequested) {
              null
            } else {
              runCatching {
                if (mp != null && mp.isPlaying) mp.currentPosition else null
              }.getOrNull()
            }
            val tSec = if (audioPosMs != null && audioPosMs >= 0) {
              audioPosMs / 1000f
            } else {
              (nowNs - t0Ns) / 1_000_000_000f
            }
            timelineElapsedSec = maxOf(timelineElapsedSec, tSec)
          }
          if (skipRequested || holdingForHome) {
            timelineRunning = false
            break
          }
          if (!firstCutNotified &&
            ((activeCutTimes.isNotEmpty() && timelineElapsedSec >= activeCutTimes[0]) ||
              timelineElapsedSec >= REEL_HIT_SEC)
          ) {
            firstCutNotified = true
            onFirstCutShown()
          }
          if (timelineElapsedSec >= 4.8f && prepJob?.isActive == true) {
            prepJob.cancel()
          }
          if (timelineElapsedSec >= 8.2f) {
            timelineRunning = false
            break
          }
        }
        // Intro finished or skipped: frames are no longer visible, release memory and hold signature
        releaseBitmaps(immediateRecycle = true)
        if (!skipRequested && !holdingForHome) {
          enterSignatureHold(wasSkipped = false)
        }
      }
    } finally {
      prepJob?.cancel()
      finishPlaybackSession()
      val remainingMp = activeMpRef.getAndSet(null)
      if (remainingMp != null) {
        releaseMediaPlayerAsync(remainingMp)
      }
      releaseBitmaps(immediateRecycle = timelineElapsedSec >= 4.9f)
      if (debugTimeOverrideSec == null) {
        FramePreferences.writeMeasuredSlateHeightDesignPx(context, hudHeightDesignPx)
      }
    }
  }

  val reelShowsBackdrop =
    inSetupSteps ||
      holdingForHome ||
      !introOnly ||
      debugTimeOverrideSec != null ||
      (activeCutTimes.isNotEmpty() && timelineElapsedSec >= activeCutTimes[0]) ||
      timelineElapsedSec >= REEL_HIT_SEC

  val effectiveAlpha = if (open && startInReel) 1f else overlayAlpha.value
  Box(
    modifier = modifier
      .fillMaxSize()
      .background(if (reelShowsBackdrop) FrameColors.Bg else Color.Transparent)
      .drawBehind {
        if ((reelShowsBackdrop || fadeToBlackAlpha.value >= 0.99f) && effectiveAlpha >= 0.99f && size.width > 0f && size.height > 0f) {
          onOpaqueLayerDrawn()
        }
      }
      .graphicsLayer {
        alpha = effectiveAlpha
        compositingStrategy = CompositingStrategy.ModulateAlpha
      },
  ) {
    if (inSetupSteps) {
      val setupDeps = remember { setupDepsProvider() }
      SetupFlowOverlay(
        hasPreGrantedPermission = hasPreGrantedPermission,
        providerMapRepository = setupDeps.providerMapRepository,
        logoAnalyzer = setupDeps.logoAnalyzer,
        backdropManager = setupDeps.backdropManager,
        clearLogoManager = setupDeps.clearLogoManager,
        liveCatalogRepository = setupDeps.liveCatalogRepository,
        framePreferences = framePreferences,
        traktClient = setupDeps.traktClient,
        initialSelectedPlatformIds = initialSelectedPlatformIds,
        initialLanguages = initialLanguages,
        editStep = editStep,
        initialTraktConnected = initialTraktConnected,
        initialTraktUsername = initialTraktUsername,
        initialTraktWatchlistCount = initialTraktWatchlistCount,
        debugStepOverride = debugStepOverride,
        debugGrantedOverride = debugGrantedOverride,
        debugReplayToken = debugReplayToken,
        grainShiftEnabled = grainShiftEnabled,
        onUiLanguageChange = onUiLanguageChange,
        onAcceptDataNotice = onAcceptDataNotice,
        onStandaloneDataAccepted = onStandaloneDataAccepted,
        onRequestPermission = onRequestPermission,
        onEnterIntroReel = { _, _ ->
          onIntroReelStarted()
          inSetupSteps = false
        },
        onEditPlatformsComplete = onEditPlatformsComplete,
        onEditLanguagesComplete = onEditLanguagesComplete,
        onEditTraktConnected = onEditTraktConnected,
        onEditTraktDisconnected = onEditTraktDisconnected,
        onEditAccountComplete = onEditAccountComplete,
        onEditPermissionComplete = onEditPermissionComplete,
        onRegisterEditIdleClose = onRegisterEditIdleClose,
        modifier = Modifier.fillMaxSize(),
      )
    } else {
      val density = LocalDensity.current
      val unitPx = designUnitPx(density.density)
      val sloganTextMeasurer = rememberTextMeasurer()
      val sloganStyle = remember {
        TextStyle(
          fontFamily = ArchivoW400Wdth112,
          fontWeight = FontWeight(400),
          fontSize = pxToSp(24f),
          lineHeight = pxToSp(24f),
          letterSpacing = 0.32.em,
          color = FrameColors.Ink72,
          platformStyle = CapHeightTrimPlatformStyle,
          lineHeightStyle = NaturalLineStyle,
        )
      }
      val sloganText = stringResource(R.string.onboarding_slogan)
      val sloganLayout = remember(sloganTextMeasurer, sloganStyle, sloganText) {
        sloganTextMeasurer.measure(
          text = AnnotatedString(sloganText.uppercase(Locale.ENGLISH)),
          style = sloganStyle,
          maxLines = 1,
        )
      }
      Box(
        modifier = Modifier
          .fillMaxSize()
          .focusRequester(overlayFocusRequester)
          .focusable()
          .onPreviewKeyEvent { keyEvent ->
            val native = keyEvent.nativeKeyEvent
            if (native.action != KeyEvent.ACTION_DOWN || native.repeatCount > 0) {
              return@onPreviewKeyEvent false
            }
            when (native.keyCode) {
              KeyEvent.KEYCODE_VOLUME_UP,
              KeyEvent.KEYCODE_VOLUME_DOWN,
              KeyEvent.KEYCODE_VOLUME_MUTE,
              KeyEvent.KEYCODE_POWER,
              KeyEvent.KEYCODE_SLEEP,
              KeyEvent.KEYCODE_SOFT_SLEEP,
              KeyEvent.KEYCODE_WAKEUP -> return@onPreviewKeyEvent false
            }
            if (!skipRequested && !holdingForHome) {
              skipRequested = true
              val mpToFade = activeMpRef.getAndSet(null)
              fadeOutAndReleaseMediaPlayer(mpToFade, durationMs = 200L)
              enterSignatureHold(wasSkipped = true)
            }
            true
          },
      ) {
        OnboardingStep0Montage(
          framesProvider = { reelFrames },
          cutTimes = activeCutTimes,
          elapsedSecProvider = { timelineElapsedSec },
          hudHeightDesignPx = hudHeightDesignPx,
          sloganLayout = sloganLayout,
          showHint = !holdingForHome,
          reducedMotion = reducedMotion || debugTimeOverrideSec != null,
          warmupActive = !timelineRunning && !holdingForHome && !reducedMotion && debugTimeOverrideSec == null,
          modifier = Modifier.fillMaxSize(),
        )

        // §8.12.1 & §2.4: App film grain draws on top of the intro montage too (same texture, 5 Hz)
        if (reelShowsBackdrop) {
          FilmGrainLayer(
            animateGrain = debugTimeOverrideSec == null,
            shiftEnabled = grainShiftEnabled,
            modifier = Modifier.fillMaxSize(),
          )
        }

        // §8.12.1: Fade signature + tagline to #000 (400 ms, FrameMotion.Ease) before home rises
        Canvas(modifier = Modifier.fillMaxSize()) {
          val a = fadeToBlackAlpha.value
          if (a > 0.001f) {
            drawRect(Color.Black, alpha = a.coerceIn(0f, 1f))
          }
        }

        // §8.12.1 / §8.15: Render-thread loading line (keeps moving while main thread is blocked)
        if (holdingForHome && !(reducedMotion && debugTimeOverrideSec == null)) {
          val loadingLineWidthDp = with(density) { sloganLayout.size.width.coerceAtLeast(1).toDp() }
          val loadingLineHeightDp = with(density) { (2f * unitPx).roundToInt().coerceAtLeast(1).toDp() }
          val loadingLineTopDp = with(density) {
            ((1080f * 0.46f + 96f) * unitPx + sloganLayout.size.height + 30f * unitPx).toDp()
          }
          AndroidView(
            factory = { ctx ->
              val avd = (ContextCompat.getDrawable(ctx, R.drawable.avd_signature_loading_line)?.mutate()
                as? AnimatedVectorDrawable)?.also { drawable ->
                loadingLineAvd = drawable
                drawable.start()
              }
              ImageView(ctx).apply {
                scaleType = ImageView.ScaleType.FIT_XY
                setImageDrawable(avd)
                alpha = 1f
                visibility = View.VISIBLE
                loadingLineView = this
              }
            },
            modifier = Modifier
              .align(Alignment.TopCenter)
              .padding(top = loadingLineTopDp)
              .width(loadingLineWidthDp)
              .height(loadingLineHeightDp),
            onRelease = { view ->
              (view.drawable as? AnimatedVectorDrawable)?.stop()
              loadingLineAvd = null
              loadingLineView = null
            },
          )
        }
      }
    }
  }
}

@Composable
private fun rememberHudHeightDesignPx(): Float {
  val density = LocalDensity.current
  val uiLanguage = LocalUiLanguage.current
  val unitPx = designUnitPx(density.density)
  val textMeasurer = rememberTextMeasurer()
  val hudSampleText = stringResource(R.string.onboarding_brand_fps)
  // §8.12.1 credit HUD line height measured once (HUD: IBM Plex Mono 14 px)
  return remember(density.density, hudSampleText) {
    val measured = textMeasurer.measure(
      text = AnnotatedString(hudSampleText),
      style = FrameTypography.cinemaHud,
      maxLines = 1,
    ).size.height.toFloat() / unitPx
    max(14f, measured)
  }
}

@Composable
private fun OnboardingStep0Montage(
  framesProvider: () -> List<OnboardingCutFrame>,
  cutTimes: FloatArray,
  elapsedSecProvider: () -> Float,
  hudHeightDesignPx: Float,
  sloganLayout: TextLayoutResult,
  showHint: Boolean,
  reducedMotion: Boolean,
  warmupActive: Boolean,
  modifier: Modifier = Modifier,
) {
  val density = LocalDensity.current
  val uiLanguage = LocalUiLanguage.current
  val unitPx = designUnitPx(density.density)
  val textMeasurer = rememberTextMeasurer()

  val initialSpec = remember(hudHeightDesignPx, cutTimes) {
    val t = elapsedSecProvider()
    val hit = t >= REEL_HIT_SEC
    var idx = -1
    for (i in cutTimes.indices) {
      if (t >= cutTimes[i]) idx = i
    }
    when {
      hit -> FramingSpec(wPx = 580f, hPx = 150f, centerYFrac = 0.46f)
      idx >= 0 -> computeFramingSpec(idx, hudHeightDesignPx, cutTimes.size)
      else -> computeFramingSpec(0, hudHeightDesignPx, cutTimes.size)
    }
  }

  val animW = remember { Animatable(initialSpec.wPx) }
  val animH = remember { Animatable(initialSpec.hPx) }
  val animCenterY = remember { Animatable(initialSpec.centerYFrac) }

  LaunchedEffect(elapsedSecProvider, hudHeightDesignPx, reducedMotion, cutTimes) {
    var prevCut = Int.MIN_VALUE
    var prevHit = false
    var wJob: Job? = null
    var hJob: Job? = null
    var cyJob: Job? = null
    snapshotFlow {
      val t = elapsedSecProvider()
      var idx = -1
      for (i in cutTimes.indices) {
        if (t >= cutTimes[i]) idx = i
      }
      idx to (t >= REEL_HIT_SEC)
    }.collect { (cut, hit) ->
      if (cut == prevCut && hit == prevHit) return@collect
      val isInitial = prevCut == Int.MIN_VALUE && cut < 0 && !hit
      val isReplayReset = prevCut != Int.MIN_VALUE && cut < 0 && !hit
      prevCut = cut
      prevHit = hit
      val target = when {
        hit -> FramingSpec(wPx = 580f, hPx = 150f, centerYFrac = 0.46f)
        cut >= 0 -> computeFramingSpec(cut, hudHeightDesignPx, cutTimes.size)
        else -> computeFramingSpec(0, hudHeightDesignPx, cutTimes.size)
      }
      wJob?.cancel()
      hJob?.cancel()
      cyJob?.cancel()
      if (reducedMotion || isInitial || isReplayReset) {
        animW.snapTo(target.wPx)
        animH.snapTo(target.hPx)
        animCenterY.snapTo(target.centerYFrac)
      } else {
        val dur = if (hit) 450 else 280
        val ease = if (hit) KD_COLLAPSE_EASE else KD_STEP_EASE
        wJob = launch { animW.animateTo(target.wPx, tween(dur, easing = ease)) }
        hJob = launch { animH.animateTo(target.hPx, tween(dur, easing = ease)) }
        cyJob = launch { animCenterY.animateTo(target.centerYFrac, tween(dur, easing = ease)) }
      }
    }
  }

  val hudStyle = remember { FrameTypography.cinemaHud }
  val tcStyle = remember(hudStyle) { hudStyle.copy(fontFeatureSettings = "tnum") }
  val recLayout = remember(textMeasurer, hudStyle) {
    textMeasurer.measure(AnnotatedString("REC"), style = hudStyle, maxLines = 1)
  }
  val brandFpsText = stringResource(R.string.onboarding_brand_fps)
  val fpsLayout = remember(textMeasurer, hudStyle, brandFpsText) {
    textMeasurer.measure(AnnotatedString(brandFpsText), style = hudStyle, maxLines = 1)
  }
  val cutTitleCache = remember(textMeasurer, hudStyle, uiLanguage) { HashMap<String, TextLayoutResult>(16) }
  val tcLayouts = remember(textMeasurer, tcStyle) {
    arrayOfNulls<TextLayoutResult>(121).apply {
      this[0] = textMeasurer.measure(AnnotatedString("00:00:00:00"), style = tcStyle, maxLines = 1)
    }
  }
  fun getTcLayout(f24: Int): TextLayoutResult {
    if (f24 in tcLayouts.indices) {
      tcLayouts[f24]?.let { return it }
    }
    val secPart = f24 / 24
    val frmPart = f24 % 24
    val tc = String.format(Locale.ROOT, "00:00:%02d:%02d", secPart, frmPart)
    val measured = textMeasurer.measure(AnnotatedString(tc), style = tcStyle, maxLines = 1)
    if (f24 in tcLayouts.indices) tcLayouts[f24] = measured
    return measured
  }
  val tcCache = remember(textMeasurer, tcStyle) {
    object {
      var lastFrame24 = -1
      var lastLayout: TextLayoutResult? = null
    }
  }
  val baseSlamStyle = remember {
    TextStyle(
      fontFamily = ArchivoW600Wdth125,
      fontWeight = FontWeight(600),
      fontSize = pxToSp(44f),
      lineHeight = pxToSp(44f),
      color = FrameColors.Ink,
      platformStyle = CapHeightTrimPlatformStyle,
      lineHeightStyle = CapHeightTrimLineStyle,
    )
  }
  val slamLayouts = remember(textMeasurer, baseSlamStyle) {
    arrayOfNulls<TextLayoutResult>(65).apply {
      this[0] = textMeasurer.measure(
        text = AnnotatedString("FRAME"),
        style = baseSlamStyle.copy(letterSpacing = 0.90f.em),
        maxLines = 1,
      )
    }
  }
  fun getSlamLayout(step: Int): TextLayoutResult {
    val idx = step.coerceIn(0, 64)
    slamLayouts[idx]?.let { return it }
    val raw = idx / 64f
    val letterSpacingEm = 0.90f + (0.42f - 0.90f) * raw
    return textMeasurer.measure(
      text = AnnotatedString("FRAME"),
      style = baseSlamStyle.copy(letterSpacing = letterSpacingEm.em),
      maxLines = 1,
    ).also { slamLayouts[idx] = it }
  }
  LaunchedEffect(tcLayouts, slamLayouts, reducedMotion) {
    if (reducedMotion) return@LaunchedEffect
    withFrameNanos { }
    // Pre-warm slam steps and remaining timecodes incrementally across idle montage frames before 4.5s
    for (step in 1..64) {
      if (slamLayouts[step] == null) {
        getSlamLayout(step)
        if (step % 2 == 0) withFrameNanos { }
      }
    }
    for (f24 in 1..120) {
      if (tcLayouts[f24] == null) {
        getTcLayout(f24)
        if (f24 % 4 == 0) withFrameNanos { }
      }
    }
  }
  val hintStyle = remember { FrameTypography.dockHint }
  val okKeyCap = stringResource(R.string.key_ok)
  val reelStartLabel = stringResource(R.string.onboarding_reel_start)
  val measuredHint = remember(textMeasurer, hintStyle, density, okKeyCap, reelStartLabel, uiLanguage) {
    measureHintCanvas(
      items = listOf(okKeyCap to reelStartLabel),
      style = hintStyle,
      textMeasurer = textMeasurer,
      density = density,
      uiLanguageTag = uiLanguage,
    )
  }

  // Invisible (alpha < 0.01) single-pass shader and text-measurement warmup while waiting
  if (warmupActive) {
    Canvas(
      modifier = modifier.graphicsLayer {
        alpha = 0.001f
        compositingStrategy = CompositingStrategy.Offscreen
      },
    ) {
      val frames = framesProvider()
      frames.firstOrNull()?.let { frame ->
        val cacheKey = "${frame.key}:${frame.slateTitle}:${frame.year}"
        cutTitleCache.getOrPut(cacheKey) {
          val upper = uppercaseForLanguage(
            text = frame.slateTitle,
            languageTag = frame.slateTitleLanguageTag.ifBlank { uiLanguage },
          )
          val ttlText = if (frame.year.isNotBlank()) "$upper · ${frame.year}" else upper
          textMeasurer.measure(AnnotatedString(ttlText), style = hudStyle, maxLines = 1)
        }
      }

      val cut0Rect = computeCutRectPx(
        spec = initialSpec,
        canvasWidthPx = size.width,
        canvasHeightPx = size.height,
        unitPx = unitPx,
      )
      val wPx = cut0Rect.width
      val hPx = cut0Rect.height
      val boxLeft = cut0Rect.left
      val boxTop = cut0Rect.top

      val warmupBitmap = frames.firstOrNull { it.bitmap != null }?.bitmap
      if (wPx > 0f && hPx > 0f && warmupBitmap != null) {
        clipRect(
          left = boxLeft,
          top = boxTop,
          right = boxLeft + wPx,
          bottom = boxTop + hPx,
        ) {
          translate(left = boxLeft, top = boxTop) {
            scale(
              scaleX = 1.03f,
              scaleY = 1.03f,
              pivot = Offset(wPx * 0.5f, hPx * 0.5f),
            ) {
              drawCenterCrop(warmupBitmap, alpha = 1f, cw = wPx, ch = hPx)
            }
          }
        }
      }

      val arm = 26f * unitPx
      val st = 2f * unitPx
      val cornerColor = FrameColors.Ink
      drawRect(cornerColor, Offset(boxLeft, boxTop), Size(arm, st))
      drawRect(cornerColor, Offset(boxLeft, boxTop), Size(st, arm))
      drawRect(cornerColor, Offset(boxLeft + wPx - arm, boxTop), Size(arm, st))
      drawRect(cornerColor, Offset(boxLeft + wPx - st, boxTop), Size(st, arm))
      drawRect(cornerColor, Offset(boxLeft, boxTop + hPx - st), Size(arm, st))
      drawRect(cornerColor, Offset(boxLeft, boxTop + hPx - arm), Size(st, arm))
      drawRect(cornerColor, Offset(boxLeft + wPx - arm, boxTop + hPx - st), Size(arm, st))
      drawRect(cornerColor, Offset(boxLeft + wPx - st, boxTop + hPx - arm), Size(st, arm))

      val topHudY = boxTop - (hudHeightDesignPx + 16f) * unitPx
      val topRowH = recLayout.size.height.toFloat()
      val firstFrame = frames.firstOrNull()
      if (firstFrame != null) {
        val ttlLayout = cutTitleCache["${firstFrame.key}:${firstFrame.slateTitle}:${firstFrame.year}"]
        if (ttlLayout != null) {
          drawText(
            textLayoutResult = ttlLayout,
            color = FrameColors.Ink55,
            topLeft = Offset(boxLeft, topHudY + (topRowH - ttlLayout.size.height) * 0.5f),
          )
        }
      }
      val recX = boxLeft + wPx - recLayout.size.width
      val recY = topHudY + (topRowH - recLayout.size.height) * 0.5f
      val dotRadius = 4f * unitPx
      drawCircle(
        color = FrameColors.Ink,
        radius = dotRadius,
        center = Offset(recX - 10f * unitPx - dotRadius, topHudY + topRowH * 0.5f),
      )
      drawText(textLayoutResult = recLayout, color = FrameColors.Ink, topLeft = Offset(recX, recY))

      val tcLayout = getTcLayout(0)
      val bottomRowH = fpsLayout.size.height.toFloat()
      val bottomHudTop = boxTop + hPx + (hudHeightDesignPx + 16f) * unitPx - bottomRowH
      drawText(textLayoutResult = fpsLayout, color = FrameColors.Ink55, topLeft = Offset(boxLeft, bottomHudTop))
      drawText(
        textLayoutResult = tcLayout,
        color = FrameColors.Ink55,
        topLeft = Offset(
          boxLeft + wPx - tcLayout.size.width,
          bottomHudTop + (bottomRowH - tcLayout.size.height) * 0.5f,
        ),
      )

      drawRect(Color(0xFFFFF4E2).copy(alpha = 0.14f))

      val frameLayout = getSlamLayout(0)
      val fSize = 72f * unitPx
      val gap = 30f * unitPx
      val textW = frameLayout.size.width.toFloat()
      val textH = frameLayout.size.height.toFloat()
      val rowW = fSize + gap + textW
      val rowH = max(fSize, textH)
      val rowLeft = (size.width - rowW) * 0.5f
      val rowTop = (1080f * 0.46f - 36f) * unitPx
      val fTop = rowTop + (rowH - fSize) * 0.5f
      val s = fSize / 100f
      val ink = FrameColors.Ink
      withTransform({
        translate(left = rowLeft, top = fTop)
        scale(scaleX = s, scaleY = s, pivot = Offset.Zero)
      }) {
        drawRect(ink, Offset(0f, 0f), Size(9f, 95.5f))
        drawRect(ink, Offset(4.5f, 0f), Size(57.5f, 9f))
        drawRect(ink, Offset(4.5f, 42.5f), Size(37.5f, 9f))
        drawRect(ink, Offset(70f, 91f), Size(30f, 9f))
        drawRect(ink, Offset(91f, 70f), Size(9f, 30f))
      }

      val textLeft = rowLeft + fSize + gap
      val textTop = rowTop + (rowH - textH) * 0.5f
      val textPivot = Offset(textLeft + textW * 0.5f, textTop + textH * 0.5f)
      fun drawWarmupSlam(txPx: Float, alpha: Float) {
        withTransform({
          if (txPx != 0f) translate(left = txPx * unitPx)
          scale(scaleX = 1.55f, scaleY = 1.55f, pivot = textPivot)
        }) {
          drawText(
            textLayoutResult = frameLayout,
            color = FrameColors.Ink.copy(alpha = alpha),
            topLeft = Offset(textLeft, textTop),
          )
        }
      }
      drawWarmupSlam(-26f, 0.35f)
      drawWarmupSlam(-52f, 0.18f)
      drawWarmupSlam(-78f, 0.08f)
      drawWarmupSlam(0f, 1f)

      drawText(
        textLayoutResult = sloganLayout,
        color = FrameColors.Ink72,
        topLeft = Offset(
          (size.width - sloganLayout.size.width) * 0.5f,
          (1080f * 0.46f + 96f) * unitPx,
        ),
      )

      drawHintCanvas(
        measured = measuredHint,
        topLeft = Offset(
          (size.width - measuredHint.totalWidthPx) * 0.5f,
          size.height - 54f * unitPx - measuredHint.maxHeightPx,
        ),
        alpha = 1f,
      )
    }
  }

  // Fixed full-screen Canvas — frame bounds, images, corners, HUD, flash, brand slam,
  // slogan, and hint are all computed in draw phase (zero per-frame composition or layout).
  Canvas(modifier = modifier) {
    val t = elapsedSecProvider()
    val frames = framesProvider()

    var cutIndex = -1
    for (i in cutTimes.indices) {
      if (t >= cutTimes[i]) cutIndex = i
    }
    val showFrameUi = cutTimes.isNotEmpty() && t >= cutTimes[0]

    val shotsOpacity = when {
      !showFrameUi -> 0f
      t < REEL_HIT_SEC -> 1f
      else -> (1f - (t - REEL_HIT_SEC) / 0.30f).coerceIn(0f, 1f)
    }
    val hudOpacity = when {
      !showFrameUi -> 0f
      t < REEL_HIT_SEC -> 1f
      else -> (1f - (t - REEL_HIT_SEC) / 0.15f).coerceIn(0f, 1f)
    }
    val cornersOpacity = when {
      !showFrameUi -> 0f
      t < 5.8f -> 1f
      else -> {
        val f = ((t - 5.8f) / 0.60f).coerceIn(0f, 1f)
        1f - FrameMotion.Ease.transform(f)
      }
    }
    val flashAlpha = if (t in REEL_HIT_SEC..(REEL_HIT_SEC + 0.5f)) {
      val f = ((t - REEL_HIT_SEC) / 0.5f).coerceIn(0f, 1f)
      0.14f * (1f - FrameMotion.Ease.transform(f))
    } else {
      0f
    }

    val rect = computeCutRectPx(
      spec = FramingSpec(wPx = animW.value, hPx = animH.value, centerYFrac = animCenterY.value),
      canvasWidthPx = size.width,
      canvasHeightPx = size.height,
      unitPx = unitPx,
    )
    val wPx = rect.width
    val hPx = rect.height
    val boxLeft = rect.left
    val boxTop = rect.top

    var activeIdx = cutIndex
    var activeBitmap: ImageBitmap? = null
    if (showFrameUi) {
      while (activeIdx >= 0) {
        val bmp = frames.getOrNull(activeIdx)?.bitmap
        if (bmp != null) {
          activeBitmap = bmp
          break
        }
        activeIdx--
      }
    }

    // 1a. Image aperture (.oshots) — never draws black for a missing/unready frame
    if (shotsOpacity > 0.001f && wPx > 0f && hPx > 0f && activeBitmap != null) {
      val cutStartSec = if (cutIndex in cutTimes.indices) cutTimes[cutIndex] else 0.5f
      val pushFrac = ((t - cutStartSec) / 0.60f).coerceIn(0f, 1f)
      val cutScale = 1.06f - 0.06f * pushFrac

      clipRect(
        left = boxLeft,
        top = boxTop,
        right = boxLeft + wPx,
        bottom = boxTop + hPx,
      ) {
        translate(left = boxLeft, top = boxTop) {
          scale(
            scaleX = cutScale,
            scaleY = cutScale,
            pivot = Offset(wPx * 0.5f, hPx * 0.5f),
          ) {
            drawCenterCrop(activeBitmap, alpha = shotsOpacity, cw = wPx, ch = hPx)
          }
        }
      }
    }

    // 1b. Corners (.ocn: 26 px, 2 px stroke, #F5F2EC)
    if (cornersOpacity > 0.001f) {
      val arm = 26f * unitPx
      val st = 2f * unitPx
      val c = FrameColors.Ink.copy(alpha = cornersOpacity)
      // Top-left
      drawRect(c, Offset(boxLeft, boxTop), Size(arm, st))
      drawRect(c, Offset(boxLeft, boxTop), Size(st, arm))
      // Top-right
      drawRect(c, Offset(boxLeft + wPx - arm, boxTop), Size(arm, st))
      drawRect(c, Offset(boxLeft + wPx - st, boxTop), Size(st, arm))
      // Bottom-left
      drawRect(c, Offset(boxLeft, boxTop + hPx - st), Size(arm, st))
      drawRect(c, Offset(boxLeft, boxTop + hPx - arm), Size(st, arm))
      // Bottom-right
      drawRect(c, Offset(boxLeft + wPx - arm, boxTop + hPx - st), Size(arm, st))
      drawRect(c, Offset(boxLeft + wPx - st, boxTop + hPx - arm), Size(st, arm))
    }

    // 1c. Top and bottom HUD (.ohud.t & .ohud.b — 16 px outside the frame)
    if (hudOpacity > 0.001f) {
      val hudColor55 = FrameColors.Ink55.copy(alpha = FrameColors.Ink55.alpha * hudOpacity)
      val hudColorInk = FrameColors.Ink.copy(alpha = FrameColors.Ink.alpha * hudOpacity)

      val topHudY = boxTop - (hudHeightDesignPx + 16f) * unitPx
      val topRowH = recLayout.size.height.toFloat()
      val curFrame = frames.getOrNull(activeIdx) ?: frames.getOrNull(cutIndex)
      if (curFrame != null) {
        val cacheKey = "${curFrame.key}:${curFrame.slateTitle}:${curFrame.year}"
        val ttlLayout = cutTitleCache.getOrPut(cacheKey) {
          val upper = uppercaseForLanguage(
            text = curFrame.slateTitle,
            languageTag = curFrame.slateTitleLanguageTag.ifBlank { uiLanguage },
          )
          val ttlText = if (curFrame.year.isNotBlank()) "$upper · ${curFrame.year}" else upper
          textMeasurer.measure(AnnotatedString(ttlText), style = hudStyle, maxLines = 1)
        }
        drawText(
          textLayoutResult = ttlLayout,
          color = hudColor55,
          topLeft = Offset(boxLeft, topHudY + (topRowH - ttlLayout.size.height) * 0.5f),
        )
      }

      val recX = boxLeft + wPx - recLayout.size.width
      val recY = topHudY + (topRowH - recLayout.size.height) * 0.5f
      val dotRadius = 4f * unitPx
      drawCircle(
        color = hudColorInk,
        radius = dotRadius,
        center = Offset(recX - 10f * unitPx - dotRadius, topHudY + topRowH * 0.5f),
      )
      drawText(
        textLayoutResult = recLayout,
        color = hudColorInk,
        topLeft = Offset(recX, recY),
      )

      val totalFrames24 = if (t >= 0.5f) ((t - 0.5f) * 24f).toInt().coerceAtLeast(0) else 0
      val tcLayout = if (totalFrames24 in tcLayouts.indices) {
        getTcLayout(totalFrames24)
      } else {
        if (totalFrames24 != tcCache.lastFrame24 || tcCache.lastLayout == null) {
          tcCache.lastFrame24 = totalFrames24
          tcCache.lastLayout = getTcLayout(totalFrames24)
        }
        tcCache.lastLayout!!
      }
      val bottomRowH = fpsLayout.size.height.toFloat()
      val bottomHudTop = boxTop + hPx + (hudHeightDesignPx + 16f) * unitPx - bottomRowH
      drawText(
        textLayoutResult = fpsLayout,
        color = hudColor55,
        topLeft = Offset(boxLeft, bottomHudTop),
      )
      drawText(
        textLayoutResult = tcLayout,
        color = hudColor55,
        topLeft = Offset(
          boxLeft + wPx - tcLayout.size.width,
          bottomHudTop + (bottomRowH - tcLayout.size.height) * 0.5f,
        ),
      )
    }

    // 2. Light flash (.oflash: #FFF4E2, .14 -> 0)
    if (flashAlpha > 0.001f) {
      drawRect(Color(0xFFFFF4E2).copy(alpha = flashAlpha))
    }

    // 3. Center brand mark (.omark: top = 46%, F-corner 72 px + 30 px + FRAME 44 px)
    if (t >= REEL_HIT_SEC) {
      val p1 = if (t <= 4.55f) 0f else FrameMotion.Slow.transform(((t - 4.55f) / 0.70f).coerceIn(0f, 1f))
      val p2 = if (t <= 4.80f) 0f else FrameMotion.Slow.transform(((t - 4.80f) / 0.45f).coerceIn(0f, 1f))
      val p3 = if (t <= 5.00f) 0f else FrameMotion.Ease.transform(((t - 5.00f) / 0.50f).coerceIn(0f, 1f))

      val slamRaw = ((t - REEL_HIT_SEC) / 0.32f).coerceIn(0f, 1f)
      val slamEased = if (slamRaw <= 0f) 0f else SLAM_EASE.transform(slamRaw)
      val frameTextAlpha = slamRaw.coerceIn(0f, 1f)
      val frameTextScale = 1.55f + (1.0f - 1.55f) * slamEased
      val slamStep = (slamRaw * 64f).roundToInt().coerceIn(0, 64)
      val frameLayout = getSlamLayout(slamStep)

      val fSize = 72f * unitPx
      val gap = 30f * unitPx
      val textW = frameLayout.size.width.toFloat()
      val textH = frameLayout.size.height.toFloat()
      val rowW = fSize + gap + textW
      val rowH = max(fSize, textH)
      val rowLeft = (size.width - rowW) * 0.5f
      val rowTop = (1080f * 0.46f - 36f) * unitPx

      val fTop = rowTop + (rowH - fSize) * 0.5f
      val s = fSize / 100f
      val ink = FrameColors.Ink
      withTransform({
        translate(left = rowLeft, top = fTop)
        scale(scaleX = s, scaleY = s, pivot = Offset.Zero)
      }) {
        if (p1 > 0.001f) {
          val vBreak = 91f / 148.5f
          val vFrac = (p1 / vBreak).coerceIn(0f, 1f)
          val vTop = 95.5f - (91f * vFrac)
          val topY = if (vFrac >= 0.999f) 0f else vTop
          drawRect(ink, Offset(0f, topY), Size(9f, 95.5f - topY))
          if (p1 > vBreak) {
            val hFrac = ((p1 - vBreak) / (1f - vBreak)).coerceIn(0f, 1f)
            drawRect(ink, Offset(4.5f, 0f), Size(57.5f * hFrac, 9f))
          }
        }
        if (p2 > 0.001f) {
          drawRect(ink, Offset(4.5f, 42.5f), Size(37.5f * p2, 9f))
        }
        if (p3 > 0.001f) {
          val c3 = ink.copy(alpha = p3)
          drawRect(c3, Offset(70f, 91f), Size(30f, 9f))
          drawRect(c3, Offset(91f, 70f), Size(9f, 30f))
        }
      }

      val textLeft = rowLeft + fSize + gap
      val textTop = rowTop + (rowH - textH) * 0.5f
      val textPivot = Offset(textLeft + textW * 0.5f, textTop + textH * 0.5f)

      fun drawSlamText(txPx: Float, alpha: Float) {
        if (alpha <= 0.001f) return
        withTransform({
          if (txPx != 0f) translate(left = txPx * unitPx)
          scale(scaleX = frameTextScale, scaleY = frameTextScale, pivot = textPivot)
        }) {
          drawText(
            textLayoutResult = frameLayout,
            color = FrameColors.Ink.copy(alpha = alpha.coerceIn(0f, 1f)),
            topLeft = Offset(textLeft, textTop),
          )
        }
      }

      if (slamRaw < 0.999f) {
        if (slamRaw <= 0.6f) {
          val f = slamRaw / 0.6f
          drawSlamText(-26f + 18f * f, (0.35f - 0.10f * f) * frameTextAlpha)
          drawSlamText(-52f + 36f * f, (0.18f - 0.08f * f) * frameTextAlpha)
          drawSlamText(-78f + 54f * f, (0.08f * (1f - f)) * frameTextAlpha)
        } else {
          val f = (slamRaw - 0.6f) / 0.4f
          drawSlamText(-8f * (1f - f), (0.25f * (1f - f)) * frameTextAlpha)
          drawSlamText(-16f * (1f - f), (0.10f * (1f - f)) * frameTextAlpha)
        }
      }
      drawSlamText(0f, frameTextAlpha)
    }

    // 4. Slogan (.otag: top 46% + 96 px, Archivo 400/112%, 24 px, .32 em, Ink72)
    if (t > 5.5f) {
      val sloganT = FrameMotion.Ease.transform(((t - 5.5f) / 1.2f).coerceIn(0f, 1f))
      if (sloganT > 0.001f) {
        drawText(
          textLayoutResult = sloganLayout,
          color = FrameColors.Ink72.copy(alpha = FrameColors.Ink72.alpha * sloganT),
          topLeft = Offset(
            (size.width - sloganLayout.size.width) * 0.5f,
            (1080f * 0.46f + 96f) * unitPx,
          ),
        )
      }
    }

    // 5. Hint (.ohint: bottom 54 px, §12 pattern; hidden during signature hold)
    if (showHint && t > 6.5f) {
      val hintT = FrameMotion.Ease.transform(((t - 6.5f) / 1.0f).coerceIn(0f, 1f))
      if (hintT > 0.001f) {
        drawHintCanvas(
          measured = measuredHint,
          topLeft = Offset(
            (size.width - measuredHint.totalWidthPx) * 0.5f,
            size.height - 54f * unitPx - measuredHint.maxHeightPx,
          ),
          alpha = hintT,
        )
      }
    }
  }
}

private fun fadeOutAndReleaseMediaPlayer(
  mp: MediaPlayer?,
  durationMs: Long = 200L,
) {
  if (mp == null) return
  val steps = 10
  val stepDelayMs = (durationMs / steps).coerceAtLeast(10L)
  CoroutineScope(Dispatchers.IO).launch {
    for (step in 1..steps) {
      delay(stepDelayMs)
      val vol = (1f - step.toFloat() / steps).coerceIn(0f, 1f)
      val stillPlaying = runCatching {
        if (mp.isPlaying) {
          mp.setVolume(vol, vol)
          true
        } else {
          false
        }
      }.getOrDefault(false)
      if (!stillPlaying) break
    }
    runCatching {
      if (mp.isPlaying) mp.stop()
      mp.release()
    }
  }
}

private fun releaseMediaPlayerAsync(mp: MediaPlayer) {
  CoroutineScope(Dispatchers.IO).launch {
    runCatching {
      if (mp.isPlaying) mp.stop()
      mp.release()
    }
  }
}

internal fun reelTitleKey(item: MediaItem): String {
  val tid = item.tmdbId
  if (tid != null) {
    val rawType = item.mediaType?.lowercase()?.trim().orEmpty()
    val normType = when {
      rawType == "tv" || rawType == "series" -> "tv"
      rawType == "movie" || rawType == "film" -> "movie"
      rawType.isNotEmpty() -> rawType
      LiveDataRules.normalizeKind(item.kind) == LiveDataRules.KIND_SERIES -> "tv"
      else -> "movie"
    }
    return "$normType:$tid"
  }
  return "id:${item.id}"
}

private fun appCandidateItems(
  app: AppEntry,
  itemsById: Map<String, MediaItem>,
): List<MediaItem> {
  val seenItemIds = HashSet<String>()
  val combined = ArrayList<MediaItem>(app.itemIds.size)
  for (id in app.itemIds) {
    val item = itemsById[id] ?: continue
    if (seenItemIds.add(item.id)) combined.add(item)
  }
  for (item in itemsById.values) {
    if (item.primaryAppId == app.id && seenItemIds.add(item.id)) {
      combined.add(item)
    }
  }
  return combined
}

internal fun pickOnboardingReelItems(
  visibleApps: List<AppEntry>,
  itemsById: Map<String, MediaItem>,
  includeInProgress: Boolean,
): List<MediaItem> {
  val out = mutableListOf<MediaItem>()
  val usedTitleKeys = HashSet<String>()
  val appItemsByApp = visibleApps.map { app -> appCandidateItems(app, itemsById) }

  if (includeInProgress) {
    for (candidates in appItemsByApp) {
      val ip = candidates.filter {
        if (it.progress == null || it.backdropPath.isBlank()) return@filter false
        val normKind = LiveDataRules.normalizeKind(it.kind)
        normKind == LiveDataRules.KIND_MOVIE || normKind == LiveDataRules.KIND_SERIES
      }
      for (item in ip) {
        if (out.size >= REEL_CUTS_SEC.size) break
        if (usedTitleKeys.add(reelTitleKey(item))) out.add(item)
      }
    }
  }

  val queues = appItemsByApp.map { candidates ->
    ArrayDeque(
      candidates.filter {
        if (it.backdropPath.isBlank() || reelTitleKey(it) in usedTitleKeys) return@filter false
        val normKind = LiveDataRules.normalizeKind(it.kind)
        normKind == LiveDataRules.KIND_MOVIE || normKind == LiveDataRules.KIND_SERIES
      },
    )
  }

  while (out.size < REEL_CUTS_SEC.size && queues.any { it.isNotEmpty() }) {
    for (q in queues) {
      if (out.size >= REEL_CUTS_SEC.size) break
      while (q.isNotEmpty()) {
        val next = q.removeFirst()
        if (usedTitleKeys.add(reelTitleKey(next))) {
          out.add(next)
          break
        }
      }
    }
  }

  return out.take(REEL_CUTS_SEC.size)
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawCenterCrop(
  image: ImageBitmap,
  alpha: Float,
  cw: Float = size.width,
  ch: Float = size.height,
) {
  val iw = image.width.toFloat()
  val ih = image.height.toFloat()
  if (iw <= 0f || ih <= 0f || cw <= 0f || ch <= 0f) return
  val scale = max(cw / iw, ch / ih)
  val dw = (iw * scale).roundToInt().coerceAtLeast(1)
  val dh = (ih * scale).roundToInt().coerceAtLeast(1)
  val ox = ((cw - dw) * 0.5f).roundToInt()
  val oy = ((ch - dh) * 0.5f).roundToInt()
  drawImage(
    image = image,
    srcOffset = IntOffset.Zero,
    srcSize = IntSize(image.width, image.height),
    dstOffset = IntOffset(ox, oy),
    dstSize = IntSize(dw, dh),
    alpha = alpha.coerceIn(0f, 1f),
    filterQuality = FilterQuality.Medium,
  )
}
