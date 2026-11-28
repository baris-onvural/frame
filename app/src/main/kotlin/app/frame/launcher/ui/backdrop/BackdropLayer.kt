package app.frame.launcher.ui.backdrop

import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import app.frame.launcher.ui.theme.FrameColors
import app.frame.launcher.ui.theme.FrameMotion
import app.frame.launcher.ui.theme.rememberReducedMotion
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select

private class BackdropSlotState(
  var path: String? = null,
  var color: ImageBitmap? = null,
  var grayscale: ImageBitmap? = null,
  var isCinemaZoom: Boolean = false,
  var loadedInCinemaMode: Boolean = false,
  var startScale: Float = 1.00f,
  var endScale: Float = 1.08f,
  var frozenTxFraction: Float = 0f,
  var frozenTyFraction: Float = 0f,
  var pivotXFraction: Float = 0.5f,
  var pivotYFraction: Float = 0.5f,
) {
  fun clear() {
    path = null
    color = null
    grayscale = null
    isCinemaZoom = false
    loadedInCinemaMode = false
    startScale = 1.00f
    endScale = 1.08f
    frozenTxFraction = 0f
    frozenTyFraction = 0f
    pivotXFraction = 0.5f
    pivotYFraction = 0.5f
  }
}

/**
 * Read-only view of the backdrop dip for layers that must follow the same dip-to-black
 * (the own-image frame): [shownPath] is the path currently on screen (null while black) and
 * [alpha] the dip alpha. Written by [BackdropLayer] from its [BackdropDipStateMachine]; no copy of timings.
 */
class BackdropDipObserver {
  var shownPath: String? by mutableStateOf(null)
    internal set
  var alpha: Float by mutableFloatStateOf(0f)
    internal set
}

private class BackdropLoadOutcome(
  val path: String,
  val assets: BackdropAssets?,
)

/**
 * §6, §10.1, §10.3 & §5.2 Single-layer dip-to-black backdrop engine (zero-recomposition Canvas rendering):
 * - Dip-to-black transition (cinema/setup: out 450 ms · black 150 ms · in 700 ms;
 *   manual: out 160 ms · in 320 ms): outgoing image fades completely to black before the incoming
 *   image loads and fades in; never two backdrop images visible together.
 * - Fast presses replace the pending target without restarting the dip timer; intermediate images
 *   are neither decoded nor shown.
 * - 30 s Ken Burns in normal mode (`1.03 → 1.13`, `translate -1.6% / -1%`)
 * - 11.3 s (`1.00 → 1.08×`) frame-aligned zoom per incoming slide in cinema mode;
 *   focus pivot (`pivotXFraction, pivotYFraction`) is stored on the active slot.
 * - 2400 ms (3450 ms in cinema) grayscale (1920×1080 ALPHA_8) → color (1920×1080) opacity develop without animated `ColorMatrix`.
 */
@Composable
fun BackdropLayer(
  backdropPath: String,
  nextPrefetchPath: String?,
  backdropManager: BackdropManager,
  grayscaleLocked: Boolean,
  dimAlpha: Float,
  cinemaMode: Boolean,
  incomingCinemaPivot: Pair<Float, Float>,
  refreshToken: Int = 0,
  useCinemaDip: Boolean = cinemaMode,
  instantInitialDip: Boolean = false,
  holdDevelop: Boolean = false,
  allowNetwork: Boolean = true,
  dipObserver: BackdropDipObserver? = null,
  onBackdropReady: (String) -> Unit = {},
  modifier: Modifier = Modifier,
) {
  val reducedMotion = rememberReducedMotion()
  val latestReducedMotion by rememberUpdatedState(reducedMotion)
  val latestGrayscaleLocked by rememberUpdatedState(grayscaleLocked)
  val latestHoldDevelop by rememberUpdatedState(holdDevelop)
  val latestInstantInitialDip by rememberUpdatedState(instantInitialDip)
  val latestAllowNetwork by rememberUpdatedState(allowNetwork)
  val latestCinemaMode by rememberUpdatedState(cinemaMode)
  val latestUseCinemaDip by rememberUpdatedState(useCinemaDip)
  val latestIncomingCinemaPivot by rememberUpdatedState(incomingCinemaPivot)
  val latestNextPrefetchPath by rememberUpdatedState(nextPrefetchPath)
  val latestOnBackdropReady by rememberUpdatedState(onBackdropReady)

  val dipMachine = remember { BackdropDipStateMachine() }
  val slot = remember { BackdropSlotState() }
  val slotAlphaState = remember { mutableFloatStateOf(0f) }
  val slotColorAlpha = remember { Animatable(if (grayscaleLocked) 0f else 1f) }
  val kbProgress = remember { Animatable(0f) }
  val kbScope = rememberCoroutineScope()
  val kbJobRef = remember { arrayOfNulls<Job>(1) }

  var assetVersion by remember { mutableIntStateOf(0) }
  var developToken by remember { mutableIntStateOf(0) }
  var lastHandledRefreshToken by remember { mutableIntStateOf(refreshToken) }

  fun publishDip(nowMs: Long) {
    dipObserver?.let {
      it.shownPath = dipMachine.displayedPath
      it.alpha = dipMachine.alphaAt(nowMs)
    }
  }

  val dipSignal = remember { Channel<Unit>(Channel.CONFLATED) }
  val loadResults = remember { Channel<BackdropLoadOutcome>(Channel.UNLIMITED) }

  // `.value` is read inside Canvas only; does not trigger UI recomposition.
  val dimOverlayAlphaState = animateFloatAsState(
    targetValue = dimAlpha.coerceIn(0f, 1f),
    animationSpec = tween(
      durationMillis = if (reducedMotion) 0 else 800,
      easing = FrameMotion.Ease,
    ),
    label = "backdropDim",
  )

  LaunchedEffect(backdropPath, refreshToken, reducedMotion) {
    val forceReload = refreshToken != lastHandledRefreshToken
    lastHandledRefreshToken = refreshToken
    if (backdropPath.isBlank()) {
      dipMachine.clear()
      dipSignal.trySend(Unit)
      return@LaunchedEffect
    }

    val nowMs = SystemClock.uptimeMillis()
    if (reducedMotion) {
      dipMachine.snapToInstant(nowMs)
    }

    val timing = when {
      reducedMotion || latestInstantInitialDip -> DipTiming.Instant
      latestUseCinemaDip -> DipTiming.Cinema
      else -> DipTiming.Manual
    }

    if (!forceReload &&
      dipMachine.phase == DipPhase.IDLE &&
      slot.path == backdropPath &&
      slot.color != null
    ) {
      onBackdropReady(backdropPath)
      return@LaunchedEffect
    }

    val retryOnReconnect = forceReload && slot.color == null
    if (dipMachine.request(
        path = backdropPath,
        nowMs = nowMs,
        timing = timing,
        forceReload = retryOnReconnect,
      )
    ) {
      dipSignal.trySend(Unit)
    } else if (reducedMotion) {
      dipSignal.trySend(Unit)
    } else if (dipMachine.phase == DipPhase.IDLE && slot.path == backdropPath && slot.color != null) {
      onBackdropReady(backdropPath)
    }
  }

  // Persistent dip-to-black coordinator: survives rapid backdropPath changes without restarting dip timers.
  LaunchedEffect(Unit) {
    var activeLoadJob: Job? = null
    var activeLoadPath: String? = null

    fun clearActiveSlot() {
      kbJobRef[0]?.cancel()
      kbJobRef[0] = null
      slot.clear()
      slotAlphaState.floatValue = 0f
      assetVersion++
    }

    fun startLoadIfNeeded() {
      if (dipMachine.phase != DipPhase.LOADING) {
        if (activeLoadJob != null) {
          activeLoadJob?.cancel()
          activeLoadJob = null
          activeLoadPath = null
        }
        return
      }
      val target = dipMachine.pendingPath ?: return
      if (activeLoadPath == target && activeLoadJob?.isActive == true) return

      activeLoadJob?.cancel()
      activeLoadPath = target
      val requireGray = latestGrayscaleLocked || latestHoldDevelop
      activeLoadJob = launch {
        var loaded = backdropManager.loadBackdrop(
          path = target,
          requireGrayscale = requireGray,
          allowNetwork = latestAllowNetwork,
          onGrayscaleReady = { readyGray ->
            if (slot.path == target) {
              slot.grayscale = readyGray
              assetVersion++
            }
          },
        )
        if (loaded != null && (latestGrayscaleLocked || latestHoldDevelop) && loaded.grayscale == null) {
          loaded = backdropManager.loadBackdrop(
            path = target,
            requireGrayscale = true,
            allowNetwork = latestAllowNetwork,
          ) ?: loaded
        }
        loadResults.trySend(BackdropLoadOutcome(target, loaded))
      }
    }

    suspend fun handleLoadOutcome(outcome: BackdropLoadOutcome) {
      if (activeLoadPath == outcome.path) {
        activeLoadJob = null
        activeLoadPath = null
      }
      if (dipMachine.phase != DipPhase.LOADING || dipMachine.pendingPath != outcome.path) {
        return
      }
      val loaded = outcome.assets
      if (loaded == null) {
        dipMachine.onImageFailed(outcome.path)
        clearActiveSlot()
        latestOnBackdropReady(outcome.path)
        return
      }

      slot.path = loaded.path
      slot.color = loaded.color
      slot.grayscale = loaded.grayscale
      if (latestCinemaMode) {
        slot.isCinemaZoom = true
        slot.loadedInCinemaMode = true
        slot.startScale = 1.00f
        slot.endScale = 1.08f
        slot.frozenTxFraction = 0f
        slot.frozenTyFraction = 0f
        slot.pivotXFraction = latestIncomingCinemaPivot.first.coerceIn(0f, 1f)
        slot.pivotYFraction = latestIncomingCinemaPivot.second.coerceIn(0f, 1f)
      } else {
        slot.isCinemaZoom = false
        slot.loadedInCinemaMode = false
        slot.startScale = 1.03f
        slot.endScale = 1.13f
        slot.frozenTxFraction = 0f
        slot.frozenTyFraction = 0f
        slot.pivotXFraction = 0.5f
        slot.pivotYFraction = 0.5f
      }
      assetVersion++

      if (latestGrayscaleLocked || latestHoldDevelop) {
        slotColorAlpha.snapTo(0f)
      } else if (loaded.hadPrebuiltGrayOnLoad && loaded.grayscale != null && !latestReducedMotion) {
        slotColorAlpha.snapTo(0f)
        developToken++
      } else {
        slotColorAlpha.snapTo(1f)
      }

      if (!latestGrayscaleLocked && !latestHoldDevelop) {
        latestNextPrefetchPath?.takeIf { it.isNotBlank() }?.let {
          backdropManager.updateMemoryWindow(
            windowPaths = listOf(loaded.path, it),
            allowNetwork = latestAllowNetwork,
          )
        }
      }

      val kbDurMs = if (slot.isCinemaZoom) FrameMotion.CINEMA_ZOOM_MS else FrameMotion.KEN_BURNS_MS
      kbJobRef[0]?.cancel()
      kbJobRef[0] = kbScope.launch {
        kbProgress.snapTo(0f)
        if (!latestReducedMotion) {
          kbProgress.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = kbDurMs, easing = LinearEasing),
          )
        }
      }

      val nowMs = SystemClock.uptimeMillis()
      dipMachine.onImageLoaded(loaded.path, nowMs)
      slotAlphaState.floatValue = dipMachine.alphaAt(nowMs)
      publishDip(nowMs)
      latestOnBackdropReady(loaded.path)
    }

    while (isActive) {
      while (true) {
        val res = loadResults.tryReceive().getOrNull() ?: break
        handleLoadOutcome(res)
      }

      val nowMs = SystemClock.uptimeMillis()
      dipMachine.advance(nowMs)
      if (dipMachine.displayedPath == null && slot.color != null) {
        clearActiveSlot()
      }
      slotAlphaState.floatValue = dipMachine.alphaAt(nowMs)
      publishDip(nowMs)

      when (dipMachine.phase) {
        DipPhase.FADING_OUT, DipPhase.HOLD, DipPhase.FADING_IN -> {
          startLoadIfNeeded()
          withFrameMillis {
            val frameNowMs = SystemClock.uptimeMillis()
            dipMachine.advance(frameNowMs)
            if (dipMachine.displayedPath == null && slot.color != null) {
              clearActiveSlot()
            }
            slotAlphaState.floatValue = dipMachine.alphaAt(frameNowMs)
            publishDip(frameNowMs)
          }
        }

        DipPhase.LOADING, DipPhase.IDLE -> {
          startLoadIfNeeded()
          select<Unit> {
            dipSignal.onReceive { }
            loadResults.onReceive { outcome ->
              handleLoadOutcome(outcome)
            }
          }
        }
      }
    }
  }

  // §10.3 Active frame on entering cinema mode: zooms +0.08 linearly from current scale, keeping its pivot fixed
  LaunchedEffect(cinemaMode, reducedMotion) {
    if (!cinemaMode) {
      slot.loadedInCinemaMode = false
      return@LaunchedEffect
    }
    if (slot.path != backdropPath || slot.color == null || slot.loadedInCinemaMode) {
      return@LaunchedEffect
    }
    val kbT = kbProgress.value.coerceIn(0f, 1f)
    val currentScale = if (slot.isCinemaZoom) {
      slot.startScale + (slot.endScale - slot.startScale) * kbT
    } else {
      slot.frozenTxFraction = -0.016f * kbT
      slot.frozenTyFraction = -0.010f * kbT
      1.03f + (0.10f * kbT)
    }
    slot.isCinemaZoom = true
    slot.startScale = currentScale
    slot.endScale = currentScale + 0.08f
    kbJobRef[0]?.cancel()
    kbJobRef[0] = kbScope.launch {
      kbProgress.snapTo(0f)
      if (!reducedMotion) {
        kbProgress.animateTo(
          targetValue = 1f,
          animationSpec = tween(durationMillis = FrameMotion.CINEMA_ADVANCE_MS.toInt(), easing = LinearEasing),
        )
      }
    }
  }

  LaunchedEffect(grayscaleLocked, holdDevelop, developToken, reducedMotion) {
    if (reducedMotion) {
      slotColorAlpha.snapTo(if (grayscaleLocked || holdDevelop) 0f else 1f)
      return@LaunchedEffect
    }
    if (holdDevelop) {
      slotColorAlpha.snapTo(0f)
      return@LaunchedEffect
    }
    if (grayscaleLocked) {
      if (slotColorAlpha.value > 0.001f) {
        slotColorAlpha.animateTo(
          targetValue = 0f,
          animationSpec = tween(durationMillis = FrameMotion.DEVELOP_MS, easing = FrameMotion.Develop),
        )
      } else {
        slotColorAlpha.snapTo(0f)
      }
    } else {
      val developDurationMs = if (slot.loadedInCinemaMode) {
        FrameMotion.CINEMA_DEVELOP_MS
      } else {
        FrameMotion.DEVELOP_MS
      }
      slotColorAlpha.animateTo(
        targetValue = 1f,
        animationSpec = tween(durationMillis = developDurationMs, easing = FrameMotion.Develop),
      )
    }
  }

  @Suppress("UNUSED_VARIABLE")
  val versionKey = assetVersion

  Canvas(
    modifier = modifier
      .fillMaxSize()
      .clipToBounds(),
  ) {
    val slotAlpha = slotAlphaState.floatValue
    if (cinemaMode) {
      drawRect(color = Color.Black)
      if (slotAlpha > 0.001f) {
        drawRect(color = FrameColors.Bg, alpha = slotAlpha)
      }
    } else {
      drawRect(color = FrameColors.Bg)
    }

    val colorImg = slot.color
    if (colorImg != null && slotAlpha > 0.001f) {
      val kbT = kbProgress.value
      val grayImg = slot.grayscale
      val devAlpha = slotColorAlpha.value

      withTransform({
        if (slot.isCinemaZoom) {
          val czScale = slot.startScale + ((slot.endScale - slot.startScale) * kbT)
          if (slot.frozenTxFraction != 0f || slot.frozenTyFraction != 0f) {
            translate(left = slot.frozenTxFraction * size.width, top = slot.frozenTyFraction * size.height)
          }
          scale(
            scaleX = czScale,
            scaleY = czScale,
            pivot = Offset(size.width * slot.pivotXFraction, size.height * slot.pivotYFraction),
          )
        } else {
          val kbScale = 1.03f + (0.10f * kbT)
          val kbTx = -0.016f * size.width * kbT
          val kbTy = -0.010f * size.height * kbT
          translate(left = kbTx, top = kbTy)
          scale(scaleX = kbScale, scaleY = kbScale, pivot = Offset(size.width * 0.5f, size.height * 0.5f))
        }
      }) {
        if (grayImg != null && (grayscaleLocked || holdDevelop || devAlpha < 0.999f)) {
          drawCroppedBitmap(
            image = grayImg,
            alpha = slotAlpha,
            colorFilter = FrameColors.GrayInkTint,
          )
        }

        val effectiveColorAlpha = when {
          holdDevelop -> 0f
          grayImg != null -> slotAlpha * devAlpha
          else -> slotAlpha
        }
        if (effectiveColorAlpha > 0.001f) {
          drawCroppedBitmap(
            image = colorImg,
            alpha = effectiveColorAlpha,
          )
        }
      }
    }

    val dim = dimOverlayAlphaState.value
    if (dim > 0.001f) {
      drawRect(color = Color.Black, alpha = dim)
    }
  }
}

private fun DrawScope.drawCroppedBitmap(
  image: ImageBitmap,
  alpha: Float,
  colorFilter: ColorFilter? = null,
) {
  val cw = size.width
  val ch = size.height
  val iw = image.width.toFloat()
  val ih = image.height.toFloat()
  if (iw <= 0f || ih <= 0f || cw <= 0f || ch <= 0f) return

  val scale = max(cw / iw, ch / ih)
  val dstW = (iw * scale).roundToInt()
  val dstH = (ih * scale).roundToInt()
  val dx = ((cw - dstW) * 0.5f).roundToInt()
  val dy = ((ch - dstH) * 0.5f).roundToInt()

  drawImage(
    image = image,
    dstOffset = IntOffset(dx, dy),
    dstSize = IntSize(dstW, dstH),
    alpha = alpha.coerceIn(0f, 1f),
    colorFilter = colorFilter,
    filterQuality = FilterQuality.Low,
  )
}
