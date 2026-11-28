package app.frame.launcher.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.frame.launcher.ui.theme.FrameColors
import app.frame.launcher.ui.theme.FrameMotion
import app.frame.launcher.ui.theme.pxToDp
import app.frame.launcher.ui.theme.rememberReducedMotion
import kotlinx.coroutines.delay

/**
 * §8.15 Canonical focus corner sizes:
 * - [L]: 16 px arm · 2 px stroke · 9 px travel · 750 ms (action and setup buttons, setup rows)
 * - [M]: 12 px arm · 2 px stroke · 7 px travel · 550 ms (system items, cards: drawer, search, cast portrait, setup platform)
 * - [S]: 10 px arm · 2 px stroke · 6 px travel · 500 ms (menu options, keyboard keys)
 */
enum class CornerSize(
  val armPx: Float,
  val strokePx: Float,
  val travelPx: Float,
  val durationMs: Int,
) {
  L(armPx = 16f, strokePx = 2f, travelPx = 9f, durationMs = FrameMotion.CORNERS_L_MS),
  M(armPx = 12f, strokePx = 2f, travelPx = 7f, durationMs = FrameMotion.CORNERS_M_MS),
  S(armPx = 10f, strokePx = 2f, travelPx = 6f, durationMs = FrameMotion.CORNERS_S_MS),
}

/**
 * §8.15 Focus Corners component using the canonical [CornerSize] presets (`L` / `M` / `S`).
 */
@Composable
fun Corners(
  visible: Boolean,
  size: CornerSize,
  outsetHorizontal: Dp = 0.dp,
  outsetVertical: Dp = outsetHorizontal,
  delayMs: Int = 0,
  color: Color = FrameColors.Ink,
  replayKey: Any? = Unit,
  modifier: Modifier = Modifier,
) {
  FrameCorners(
    visible = visible,
    cornerLength = pxToDp(size.armPx),
    strokeWidth = pxToDp(size.strokePx),
    entryOffset = pxToDp(size.travelPx),
    outsetHorizontal = outsetHorizontal,
    outsetVertical = outsetVertical,
    durationMs = size.durationMs,
    delayMs = delayMs,
    color = color,
    replayKey = replayKey,
    modifier = modifier,
  )
}

/**
 * §8.1 & §5.2 Frame corners focus/aperture indicator:
 * L-shaped rectangles at all four corners (`drawRect` — avoids CPU SW path masks).
 * Animation values are read only inside the `Canvas` draw phase.
 */
@Composable
fun FrameCorners(
  visible: Boolean,
  cornerLength: Dp = pxToDp(16f),
  strokeWidth: Dp = pxToDp(2f),
  entryOffset: Dp = pxToDp(9f),
  outsetHorizontal: Dp = 0.dp,
  outsetVertical: Dp = outsetHorizontal,
  durationMs: Int = FrameMotion.CORNERS_BUTTON_MS,
  delayMs: Int = 300,
  color: Color = FrameColors.Ink,
  replayKey: Any? = Unit,
  modifier: Modifier = Modifier,
) {
  val reducedMotion = rememberReducedMotion()
  val anim = remember { Animatable(if (visible) 1f else 0f) }

  LaunchedEffect(visible, replayKey, reducedMotion) {
    if (!visible) {
      anim.snapTo(0f)
      return@LaunchedEffect
    }
    if (reducedMotion) {
      anim.snapTo(1f)
      return@LaunchedEffect
    }
    anim.snapTo(0f)
    if (delayMs > 0) delay(delayMs.toLong())
    anim.animateTo(
      targetValue = 1f,
      animationSpec = tween(durationMillis = durationMs, easing = FrameMotion.Ease),
    )
  }

  Canvas(modifier = modifier.fillMaxSize()) {
    val t = anim.value
    if (t <= 0.001f) return@Canvas

    val len = cornerLength.toPx()
    val sw = strokeWidth.toPx()
    val entrySpread = entryOffset.toPx() * (1f - t)
    val spreadX = entrySpread + outsetHorizontal.toPx()
    val spreadY = entrySpread + outsetVertical.toPx()
    val c = color.copy(alpha = color.alpha * t.coerceIn(0f, 1f))
    val w = size.width
    val h = size.height

    // Top-left (horizontal + vertical)
    drawRect(c, topLeft = Offset(-spreadX, -spreadY), size = Size(len, sw))
    drawRect(c, topLeft = Offset(-spreadX, -spreadY), size = Size(sw, len))

    // Top-right
    drawRect(c, topLeft = Offset(w - len + spreadX, -spreadY), size = Size(len, sw))
    drawRect(c, topLeft = Offset(w - sw + spreadX, -spreadY), size = Size(sw, len))

    // Bottom-left
    drawRect(c, topLeft = Offset(-spreadX, h - sw + spreadY), size = Size(len, sw))
    drawRect(c, topLeft = Offset(-spreadX, h - len + spreadY), size = Size(sw, len))

    // Bottom-right
    drawRect(c, topLeft = Offset(w - len + spreadX, h - sw + spreadY), size = Size(len, sw))
    drawRect(c, topLeft = Offset(w - sw + spreadX, h - len + spreadY), size = Size(sw, len))
  }
}
