package app.frame.launcher.ui.components

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import app.frame.launcher.domain.rules.uppercaseUiText
import app.frame.launcher.ui.theme.FrameColors
import app.frame.launcher.ui.theme.FrameTypography
import app.frame.launcher.ui.theme.pxToDp

/**
 * §8.15 KeyBox: `[OK]` key badge with 1 px ink 45% border, 4 px corner radius, Plex Mono 12 px .06 em.
 */
@Composable
fun KeyBox(
  label: String,
  modifier: Modifier = Modifier,
  style: TextStyle = FrameTypography.keyBox,
  textColor: Color = FrameColors.Ink100,
  borderColor: Color = FrameColors.Ink45,
) {
  Box(
    modifier = modifier
      .border(1.dp, borderColor, RoundedCornerShape(pxToDp(4f)))
      .padding(start = pxToDp(7f), end = pxToDp(7f), top = pxToDp(3f), bottom = pxToDp(2f)),
    contentAlignment = Alignment.Center,
  ) {
    Text(
      text = uppercaseUiText(label),
      style = style,
      color = textColor,
      maxLines = 1,
      softWrap = false,
    )
  }
}
