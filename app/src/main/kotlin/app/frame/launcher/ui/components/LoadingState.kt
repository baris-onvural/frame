package app.frame.launcher.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import app.frame.launcher.domain.rules.uppercaseUiText
import app.frame.launcher.ui.backdrop.FilmGrainLayer
import app.frame.launcher.ui.theme.FrameColors
import app.frame.launcher.ui.theme.FrameMotion
import app.frame.launcher.ui.theme.FrameTypography
import app.frame.launcher.ui.theme.pxToDp
import app.frame.launcher.ui.theme.rememberReducedMotion
import androidx.tv.material3.Text
import kotlinx.coroutines.delay

/**
 * §8.15 **Loading** class: every wait in Frame is this one state, modelled on the approved
 * `Final touches` screen. Never a spinner, never plain names standing in for images.
 *
 * Timing is pure ([LoadingTiming]) so it can be tested: shown only if the wait is still running
 * after 300 ms, and once shown it stays at least 600 ms; fades 500 ms in / 350 ms out (Overlay timing).
 */
enum class LoadingVariant {
  /** `#000` plate (+ film grain), centered column: label, 30 px gap, 420 px progress line. */
  FULL_SCREEN,

  /** A region waiting inside a screen: same label + line, line width = region width up to 260 px, no plate. */
  INLINE,
}

object LoadingTiming {
  const val SHOW_DELAY_MS = 300L
  const val MIN_VISIBLE_MS = 600L
  const val FADE_IN_MS = 500
  const val FADE_OUT_MS = 350

  const val FULL_LINE_WIDTH_PX = 420f
  const val INLINE_LINE_MAX_WIDTH_PX = 260f
  const val LABEL_GAP_PX = 30f
  const val SEGMENT_FRACTION = 0.3f
  const val SEGMENT_PERIOD_MS = 1600

  /** How long to keep waiting before the state may appear. */
  fun showDelayMs(waitStartedAtMs: Long, nowMs: Long): Long =
    (waitStartedAtMs + SHOW_DELAY_MS - nowMs).coerceAtLeast(0L)

  /** How long the state must stay up after it was shown before it may leave. */
  fun hideDelayMs(shownAtMs: Long, nowMs: Long): Long =
    (shownAtMs + MIN_VISIBLE_MS - nowMs).coerceAtLeast(0L)

  /** Inline line width: the region's width up to 260 px. */
  fun inlineLineWidthPx(regionWidthPx: Float): Float =
    regionWidthPx.coerceAtLeast(0f).coerceAtMost(INLINE_LINE_MAX_WIDTH_PX)


  /** Indeterminate fill: a 30 % segment sliding left -> right; returns (startFraction, endFraction) of the track. */
  fun segment(phase: Float): Pair<Float, Float> {
    val p = phase.coerceIn(0f, 1f)
    val start = -SEGMENT_FRACTION + p * (1f + SEGMENT_FRACTION)
    return start.coerceAtLeast(0f) to (start + SEGMENT_FRACTION).coerceAtMost(1f)
  }
}

@Composable
fun LoadingState(
  active: Boolean,
  label: String,
  modifier: Modifier = Modifier,
  variant: LoadingVariant = LoadingVariant.INLINE,
  /** Determinate fill 0..1 when the steps are countable, otherwise null (sliding segment). */
  progress: Float? = null,
  /** INLINE only: the width of the waiting region; the line is that wide up to 260 px. */
  regionWidth: Dp? = null,
  horizontalAlignment: Alignment.Horizontal = Alignment.Start,
  labelStyle: TextStyle = FrameTypography.edge,
  labelColor: Color = FrameColors.Ink60,
  /** FULL_SCREEN only: draw the film grain over the plate (off where the screen already draws its own). */
  drawGrain: Boolean = true,
  grainShiftEnabled: Boolean = true,
  /** Whether [LoadingLabelAndLine] smoothly animates [progress] changes (disable when caller drives animated fill). */
  animateProgress: Boolean = true,
) {
  val reducedMotion = rememberReducedMotion()
  var shown by remember { mutableStateOf(false) }
  var shownAtMs by remember { mutableLongStateOf(0L) }

  LaunchedEffect(active) {
    if (active) {
      val waitStarted = System.currentTimeMillis()
      if (!shown) delay(LoadingTiming.showDelayMs(waitStarted, System.currentTimeMillis()))
      if (!shown) shownAtMs = System.currentTimeMillis()
      shown = true
    } else if (shown) {
      delay(LoadingTiming.hideDelayMs(shownAtMs, System.currentTimeMillis()))
      shown = false
    }
  }

  val alpha by animateFloatAsState(
    targetValue = if (shown) 1f else 0f,
    animationSpec = tween(
      durationMillis = when {
        reducedMotion -> 0
        shown -> LoadingTiming.FADE_IN_MS
        else -> LoadingTiming.FADE_OUT_MS
      },
      easing = FrameMotion.Ease,
    ),
    label = "loadingAlpha",
  )
  if (!shown && alpha < 0.01f) return

  when (variant) {
    LoadingVariant.FULL_SCREEN -> Box(
      modifier = modifier
        .fillMaxSize()
        .graphicsLayer {
          this.alpha = alpha
          compositingStrategy = CompositingStrategy.ModulateAlpha
        }
        .background(Color.Black),
      contentAlignment = Alignment.Center,
    ) {
      Column(horizontalAlignment = Alignment.CenterHorizontally) {
        LoadingLabelAndLine(
          label = label,
          progress = progress,
          lineWidth = pxToDp(LoadingTiming.FULL_LINE_WIDTH_PX),
          labelStyle = labelStyle,
          labelColor = labelColor,
          animateProgress = animateProgress,
          reducedMotion = reducedMotion,
        )
      }
      if (drawGrain) {
        FilmGrainLayer(animateGrain = true, shiftEnabled = grainShiftEnabled, modifier = Modifier.fillMaxSize())
      }
    }

    LoadingVariant.INLINE -> Column(
      modifier = modifier.graphicsLayer {
        this.alpha = alpha
        compositingStrategy = CompositingStrategy.ModulateAlpha
      },
      horizontalAlignment = horizontalAlignment,
    ) {
      val maxLine = pxToDp(LoadingTiming.INLINE_LINE_MAX_WIDTH_PX)
      val lineWidth = if (regionWidth != null && regionWidth < maxLine) regionWidth else maxLine
      LoadingLabelAndLine(
        label = label,
        progress = progress,
        lineWidth = lineWidth,
        labelStyle = labelStyle,
        labelColor = labelColor,
        gap = pxToDp(10f),
        animateProgress = animateProgress,
        reducedMotion = reducedMotion,
      )
    }
  }
}

@Composable
private fun LoadingLabelAndLine(
  label: String,
  progress: Float?,
  lineWidth: Dp,
  labelStyle: TextStyle,
  labelColor: Color,
  gap: Dp = pxToDp(LoadingTiming.LABEL_GAP_PX),
  animateProgress: Boolean = true,
  reducedMotion: Boolean = false,
) {
  Text(
    text = uppercaseUiText(label),
    style = labelStyle,
    color = labelColor,
    maxLines = 1,
  )
  Spacer(modifier = Modifier.height(gap))
  if (progress != null) {
    val clamped = progress.coerceIn(0f, 1f)
    val fill by animateFloatAsState(
      targetValue = clamped,
      animationSpec = tween(
        durationMillis = if (animateProgress && !reducedMotion) 300 else 0,
        easing = LinearEasing,
      ),
      label = "loadingFill",
    )
    ProgressLine(progress = if (animateProgress) fill else clamped, modifier = Modifier.width(lineWidth))
  } else {
    IndeterminateProgressLine(modifier = Modifier.width(lineWidth))
  }
}

/** §8.15 Progress line with an unknown end: a 30 % segment sliding left to right, 1.6 s linear, repeating. */
@Composable
private fun IndeterminateProgressLine(modifier: Modifier = Modifier) {
  val transition = rememberInfiniteTransition(label = "loadingSegment")
  val phase by transition.animateFloat(
    initialValue = 0f,
    targetValue = 1f,
    animationSpec = infiniteRepeatable(
      animation = tween(durationMillis = LoadingTiming.SEGMENT_PERIOD_MS, easing = LinearEasing),
      repeatMode = RepeatMode.Restart,
    ),
    label = "loadingSegmentPhase",
  )
  Canvas(modifier = modifier.height(pxToDp(2f))) {
    drawRect(color = FrameColors.ProgressTrack, size = size)
    val (start, end) = LoadingTiming.segment(phase)
    if (end > start) {
      drawRect(
        color = FrameColors.ProgressFill,
        topLeft = Offset(size.width * start, 0f),
        size = Size(size.width * (end - start), size.height),
      )
    }
  }
}
