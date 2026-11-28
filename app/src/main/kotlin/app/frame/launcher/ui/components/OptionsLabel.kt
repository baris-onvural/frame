package app.frame.launcher.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import app.frame.launcher.ui.theme.FrameColors
import app.frame.launcher.ui.theme.FrameMotion
import app.frame.launcher.ui.theme.FrameTypography
import app.frame.launcher.ui.theme.pxToDp
import app.frame.launcher.ui.theme.rememberReducedMotion
import kotlinx.coroutines.delay

/**
 * §8.4 / §8.15 Options & hold label (`[OK] hold · options` or `[OK] hold · trailer`).
 * Uses [HintLine] (with [KeyBox]) and [HoldIndicatorLine] underneath.
 */
@Composable
fun OptionsLabel(
  itemKey: String,
  keyLabel: String,
  actionLabel: String,
  holdActive: Boolean,
  modifier: Modifier = Modifier,
) {
  val reducedMotion = rememberReducedMotion()
  val alpha = remember(itemKey) { Animatable(if (reducedMotion) 1f else 0f) }

  LaunchedEffect(itemKey, reducedMotion) {
    if (reducedMotion) {
      alpha.snapTo(1f)
      return@LaunchedEffect
    }
    alpha.snapTo(0f)
    delay(FrameMotion.TRAILER_DELAY_MS.toLong())
    alpha.animateTo(
      targetValue = 1f,
      animationSpec = tween(durationMillis = FrameMotion.TRAILER_IN_MS, easing = FrameMotion.Ease),
    )
  }

  val textColor = if (holdActive) FrameColors.Ink100 else FrameColors.Ink55
  Column(
    modifier = modifier
      .width(IntrinsicSize.Max)
      .graphicsLayer {
        this.alpha = alpha.value
        translationY = (1f - alpha.value) * pxToDp(4f).toPx()
        compositingStrategy = CompositingStrategy.ModulateAlpha
      },
  ) {
    HintLine(
      items = listOf(keyLabel to actionLabel),
      style = FrameTypography.monoSlate,
      keyStyle = FrameTypography.keyBox,
      boxedKey = true,
      keyColor = textColor,
      actionColor = textColor,
      keyBoxBorderColor = FrameColors.Ink45,
      modifier = Modifier.padding(bottom = pxToDp(6f)),
    )
    HoldIndicatorLine(active = holdActive)
  }
}
