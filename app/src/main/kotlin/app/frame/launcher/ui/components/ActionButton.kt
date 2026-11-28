package app.frame.launcher.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import app.frame.launcher.domain.rules.uppercaseUiText
import app.frame.launcher.ui.stage.VectorIcon
import app.frame.launcher.ui.theme.FrameColors
import app.frame.launcher.ui.theme.FrameTypography
import app.frame.launcher.ui.theme.pxToDp

/**
 * §8.1 / §8.15 ActionButton:
 * - Height 68 px, fill ink 7%, padding 0 34 0 30 (start 30 px, end 34 px).
 * - Icon 15 px, icon-label gap 14 px, label-subtext gap 28 px.
 * - Focused ink 100%, unfocused ink 60%, disabled alpha 35%.
 * - Corners L (16 px arm, 2 px stroke, 9 px travel, 750 ms).
 * - Optional bottom 2 px ProgressLine.
 */
@Composable
fun ActionButton(
  icon: ImageVector?,
  label: String,
  modifier: Modifier = Modifier,
  subLabel: String = "",
  progress: Float? = null,
  minWidthDp: Dp = 0.dp,
  focused: Boolean = true,
  enabled: Boolean = true,
  showCorners: Boolean = focused,
  cornerDelayMs: Int = 300,
  cornerReplayKey: Any? = Unit,
) {
  val contentColor = if (focused) FrameColors.Ink100 else FrameColors.Ink60
  val subColor = if (focused) FrameColors.Ink60 else FrameColors.Ink45

  Box(
    modifier = modifier
      .height(pxToDp(68f))
      .width(IntrinsicSize.Max)
      .widthIn(min = minWidthDp)
      .graphicsLayer { alpha = if (enabled) 1f else FrameColors.InkDisabled.alpha }
      .background(FrameColors.Ink07),
  ) {
    Corners(
      visible = showCorners && enabled,
      size = CornerSize.L,
      delayMs = cornerDelayMs,
      replayKey = cornerReplayKey,
      modifier = Modifier.matchParentSize(),
    )

    Row(
      modifier = Modifier
        .align(Alignment.CenterStart)
        .widthIn(min = minWidthDp)
        .padding(start = pxToDp(30f), end = pxToDp(34f)),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) {
          VectorIcon(
            imageVector = icon,
            tint = contentColor,
            width = pxToDp(15f),
            height = pxToDp(15f),
          )
          Spacer(modifier = Modifier.width(pxToDp(14f)))
        }
        Text(
          text = uppercaseUiText(label),
          style = FrameTypography.actLb,
          color = contentColor,
          maxLines = 1,
        )
      }

      if (subLabel.isNotBlank()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
          Spacer(modifier = Modifier.width(pxToDp(28f)))
          Text(
            text = uppercaseUiText(subLabel),
            style = FrameTypography.actSub,
            color = subColor,
            maxLines = 1,
          )
        }
      }
    }

    if (progress != null) {
      ProgressLine(
        progress = progress,
        modifier = Modifier
          .align(Alignment.BottomStart)
          .fillMaxWidth(),
      )
    }
  }
}
