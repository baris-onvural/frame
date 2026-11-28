package app.frame.launcher.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import app.frame.launcher.ui.theme.FrameColors
import app.frame.launcher.ui.theme.FrameMotion
import app.frame.launcher.ui.theme.rememberReducedMotion

/**
 * §8.15 Overlay classes:
 * - [MODE]: replaces the screen (`#050505` plate; Search, Drawer)
 * - [SHEET]: over the dimmed image (vertical gradient `55% -> 90% -> 97%`; Cast & crew panel)
 * Both animate in over 500 ms and out over 350 ms.
 */
enum class OverlayKind {
  MODE,
  SHEET,
}

@Composable
fun Overlay(
  open: Boolean,
  kind: OverlayKind,
  modifier: Modifier = Modifier,
  drawBackground: Boolean = true,
  content: @Composable BoxScope.() -> Unit,
) {
  val reducedMotion = rememberReducedMotion()
  var mounted by remember { mutableStateOf(open) }
  val alphaAnim = remember { Animatable(if (open) 1f else 0f) }

  LaunchedEffect(open, reducedMotion) {
    if (open) {
      mounted = true
      val dur = if (reducedMotion) 0 else FrameMotion.OVERLAY_IN_MS
      alphaAnim.animateTo(1f, tween(durationMillis = dur, easing = FrameMotion.Ease))
    } else if (mounted) {
      val dur = if (reducedMotion) 0 else FrameMotion.OVERLAY_OUT_MS
      alphaAnim.animateTo(0f, tween(durationMillis = dur, easing = FrameMotion.Ease))
      mounted = false
    }
  }

  if (!mounted) return

  val bgModifier = when {
    !drawBackground -> Modifier
    kind == OverlayKind.MODE -> Modifier.background(FrameColors.Bg)
    else -> Modifier.background(
      Brush.verticalGradient(
        0.00f to FrameColors.Bg.copy(alpha = 0.55f),
        0.45f to FrameColors.Bg.copy(alpha = 0.90f),
        1.00f to FrameColors.Bg.copy(alpha = 0.97f),
      ),
    )
  }

  Box(
    modifier = modifier
      .fillMaxSize()
      .graphicsLayer {
        alpha = alphaAnim.value
        compositingStrategy = CompositingStrategy.ModulateAlpha
      }
      .then(bgModifier),
    content = content,
  )
}
