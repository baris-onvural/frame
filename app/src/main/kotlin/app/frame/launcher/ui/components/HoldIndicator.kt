package app.frame.launcher.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.Dp
import app.frame.launcher.ui.theme.FrameColors
import app.frame.launcher.ui.theme.FrameMotion
import app.frame.launcher.ui.theme.pxToDp
import app.frame.launcher.ui.theme.rememberReducedMotion

/**
 * Pure state machine for OK long-press hold indicator (§8.15, §10.4):
 * - While pressed before threshold: `isHoldActive = true`.
 * - When threshold fires and the triggered action continues (menu open, trailer playing):
 *   `isActionActive = true` keeps `isHoldActive = true` (line stays full).
 * - When the action ends (menu closed, returned from trailer) or key is released early:
 *   `isHoldActive = false` (line empties over 250 ms).
 */
class HoldIndicatorStateMachine {
  var isPressed: Boolean = false
    private set
  var isActionActive: Boolean = false
    private set

  val isHoldActive: Boolean
    get() = isPressed || isActionActive

  fun onPressStart(canLongPress: Boolean) {
    isPressed = canLongPress
  }

  fun onThresholdReached(actionContinues: Boolean) {
    isPressed = false
    isActionActive = actionContinues
  }

  /** Returns `true` when key was released before threshold (short-press should run). */
  fun onPressRelease(): Boolean {
    val wasPressed = isPressed
    isPressed = false
    return wasPressed
  }

  fun onActionEnded() {
    isActionActive = false
  }

  fun reset() {
    isPressed = false
    isActionActive = false
  }
}

@Composable
fun rememberHoldProgress(
  active: Boolean,
  reducedMotion: Boolean = rememberReducedMotion(),
): State<Float> {
  val anim = remember { Animatable(if (active) 1f else 0f) }
  LaunchedEffect(active, reducedMotion) {
    if (active) {
      if (reducedMotion) {
        anim.snapTo(1f)
      } else {
        if (anim.value < 0.01f) anim.snapTo(0f)
        anim.animateTo(
          targetValue = 1f,
          animationSpec = tween(durationMillis = FrameMotion.LONG_PRESS_MS.toInt(), easing = LinearEasing),
        )
      }
    } else {
      if (reducedMotion) {
        anim.snapTo(0f)
      } else {
        anim.animateTo(
          targetValue = 0f,
          animationSpec = tween(durationMillis = FrameMotion.HOLD_EMPTY_MS, easing = LinearEasing),
        )
      }
    }
  }
  return anim.asState()
}

/**
 * §8.15 HoldIndicator line: 2 px tall, ink 100%, flat ends, full width of its owner
 * (or [ownerWidthDp] when provided explicitly).
 */
@Composable
fun HoldIndicatorLine(
  active: Boolean,
  ownerWidthDp: Dp? = null,
  modifier: Modifier = Modifier,
) {
  val progressState = rememberHoldProgress(active = active)
  val widthModifier = if (ownerWidthDp != null) Modifier.width(ownerWidthDp) else Modifier.fillMaxWidth()
  Canvas(
    modifier = modifier
      .then(widthModifier)
      .height(pxToDp(2f)),
  ) {
    val f = progressState.value
    if (f > 0.001f) {
      drawRect(
        color = FrameColors.Ink100,
        topLeft = Offset.Zero,
        size = Size(size.width * f.coerceIn(0f, 1f), size.height),
      )
    }
  }
}

/**
 * §8.5 / §8.15 Dock HoldIndicator: rests as a 5x5 px focus dot, opens linearly over 650 ms
 * into a 2 px tall flat-ended line matching [ownerWidthDp], stays full while the menu is open,
 * and returns to the 5 px dot over 250 ms when closed.
 */
@Composable
fun HoldIndicatorDotOrLine(
  active: Boolean,
  ownerWidthDp: Dp,
  modifier: Modifier = Modifier,
) {
  val progressState = rememberHoldProgress(active = active)
  Box(
    modifier = modifier.size(width = ownerWidthDp, height = pxToDp(5f)),
    contentAlignment = Alignment.Center,
  ) {
    Canvas(modifier = Modifier.matchParentSize()) {
      val p = progressState.value.coerceIn(0f, 1f)
      val dotPx = pxToDp(5f).toPx()
      val lineHPx = pxToDp(2f).toPx()
      if (p <= 0.01f) {
        drawRoundRect(
          color = FrameColors.Ink100,
          topLeft = Offset((size.width - dotPx) * 0.5f, (size.height - dotPx) * 0.5f),
          size = Size(dotPx, dotPx),
          cornerRadius = CornerRadius(dotPx * 0.5f, dotPx * 0.5f),
        )
      } else {
        val w = dotPx + (size.width - dotPx) * p
        drawRect(
          color = FrameColors.Ink100,
          topLeft = Offset((size.width - w) * 0.5f, (size.height - lineHPx) * 0.5f),
          size = Size(w, lineHPx),
        )
      }
    }
  }
}
