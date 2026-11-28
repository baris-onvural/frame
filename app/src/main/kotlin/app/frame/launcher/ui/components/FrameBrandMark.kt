package app.frame.launcher.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.em
import androidx.tv.material3.Text
import app.frame.launcher.ui.theme.FrameColors
import app.frame.launcher.ui.theme.FrameMotion
import app.frame.launcher.ui.theme.FrameTypography
import app.frame.launcher.ui.theme.pxToDp
import app.frame.launcher.ui.theme.rememberReducedMotion
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Letter spacing (em) of FRAME once the opening motion has settled. */
const val BRAND_MARK_SETTLED_SPACING_EM = 0.42f

/**
 * §8.9 & §5.2 Brand mark: F-corner emblem + "FRAME" wordmark.
 * Drawn directly with axis-aligned `drawRect` primitives without CPU SW path masks.
 */
@Composable
fun FrameBrandMark(
  replayKey: Int,
  modifier: Modifier = Modifier,
  holdingForReturn: Boolean = false,
  animate: Boolean = true,
  color: Color = FrameColors.Ink75,
) {
  val reducedMotion = rememberReducedMotion()
  val settleImmediately = (reducedMotion || !animate) && !holdingForReturn

  val p1Progress = remember { Animatable(if (settleImmediately) 1f else 0f) }
  val p2Progress = remember { Animatable(if (settleImmediately) 1f else 0f) }
  val p3Alpha = remember { Animatable(if (settleImmediately) 1f else 0f) }
  val textAlpha = remember { Animatable(if (settleImmediately) 1f else 0f) }
  val textSpacingEm = remember { Animatable(if (settleImmediately) BRAND_MARK_SETTLED_SPACING_EM else 0.85f) }

  LaunchedEffect(replayKey, holdingForReturn, reducedMotion, animate) {
    if (holdingForReturn) {
      p1Progress.snapTo(0f)
      p2Progress.snapTo(0f)
      p3Alpha.snapTo(0f)
      textAlpha.snapTo(0f)
      textSpacingEm.snapTo(0.85f)
      return@LaunchedEffect
    }

    if (reducedMotion || !animate) {
      p1Progress.snapTo(1f)
      p2Progress.snapTo(1f)
      p3Alpha.snapTo(1f)
      textAlpha.snapTo(1f)
      textSpacingEm.snapTo(BRAND_MARK_SETTLED_SPACING_EM)
      return@LaunchedEffect
    }

    p1Progress.snapTo(0f)
    p2Progress.snapTo(0f)
    p3Alpha.snapTo(0f)
    textAlpha.snapTo(0f)
    textSpacingEm.snapTo(0.85f)

    if (replayKey <= 1) {
      delay(150L)
    }

    coroutineScope {
      launch {
        p1Progress.animateTo(
          targetValue = 1f,
          animationSpec = tween(durationMillis = 1100, easing = FrameMotion.Slow),
        )
      }
      launch {
        delay(500L)
        p2Progress.animateTo(
          targetValue = 1f,
          animationSpec = tween(durationMillis = 700, easing = FrameMotion.Slow),
        )
      }
      launch {
        delay(900L)
        p3Alpha.animateTo(
          targetValue = 1f,
          animationSpec = tween(durationMillis = 900, easing = FrameMotion.Ease),
        )
      }
      launch {
        delay(1300L)
        launch {
          textAlpha.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = 1100, easing = FrameMotion.Ease),
          )
        }
        launch {
          textSpacingEm.animateTo(
            targetValue = BRAND_MARK_SETTLED_SPACING_EM,
            animationSpec = tween(durationMillis = 1100, easing = FrameMotion.Ease),
          )
        }
      }
    }
  }

  Row(
    modifier = modifier,
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Canvas(modifier = Modifier.size(pxToDp(20f))) {
      val s = size.width / 100f
      val t1 = p1Progress.value
      val t2 = p2Progress.value
      val a3 = p3Alpha.value

      scale(scaleX = s, scaleY = s, pivot = Offset.Zero) {
        // Stroke 1: (4.5, 95.5) -> (4.5, 4.5) [length 91] -> (62, 4.5) [length 57.5], total 148.5
        if (t1 > 0.001f) {
          val vBreak = 91f / 148.5f
          val vFrac = (t1 / vBreak).coerceIn(0f, 1f)
          val vTop = 95.5f - (91f * vFrac)
          val vLen = (95.5f - vTop).coerceAtLeast(0f)
          if (vLen > 0f) {
            // Anchor at 0 when vertical stroke completes so the corner joins cleanly
            val topY = if (vFrac >= 0.999f) 0f else vTop
            drawRect(color = color, topLeft = Offset(0f, topY), size = Size(9f, 95.5f - topY))
          }
          if (t1 > vBreak) {
            val hFrac = ((t1 - vBreak) / (1f - vBreak)).coerceIn(0f, 1f)
            val hLen = 57.5f * hFrac
            drawRect(color = color, topLeft = Offset(4.5f, 0f), size = Size(hLen, 9f))
          }
        }

        // Stroke 2: middle bar (4.5, 47) -> (42, 47), thickness 9
        if (t2 > 0.001f) {
          drawRect(color = color, topLeft = Offset(4.5f, 42.5f), size = Size(37.5f * t2, 9f))
        }

        // Stroke 3: bottom-right L-corner (70, 95.5) -> (95.5, 95.5) -> (95.5, 70), thickness 9
        if (a3 > 0.001f) {
          val c3 = color.copy(alpha = color.alpha * a3)
          drawRect(color = c3, topLeft = Offset(70f, 91f), size = Size(30f, 9f))
          drawRect(color = c3, topLeft = Offset(91f, 70f), size = Size(9f, 30f))
        }
      }
    }
    Spacer(modifier = Modifier.width(pxToDp(16f)))
    Text(
      text = "FRAME",
      style = FrameTypography.fmark.copy(
        color = color,
        letterSpacing = textSpacingEm.value.em,
      ),
      modifier = Modifier.graphicsLayer {
        alpha = textAlpha.value
        compositingStrategy = CompositingStrategy.ModulateAlpha
      },
    )
  }
}
