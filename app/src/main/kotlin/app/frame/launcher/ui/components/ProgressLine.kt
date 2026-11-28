package app.frame.launcher.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import app.frame.launcher.ui.theme.FrameColors
import app.frame.launcher.ui.theme.pxToDp

/**
 * §8.15 Progress line: 2 px height, track ink 16%, fill ink 100%, width from its context.
 */
@Composable
fun ProgressLine(
  progress: Float,
  modifier: Modifier = Modifier,
  showTrack: Boolean = true,
  trackColor: Color = FrameColors.ProgressTrack,
  fillColor: Color = FrameColors.ProgressFill,
) {
  val clamped = progress.coerceIn(0f, 1f)
  Box(
    modifier = modifier
      .height(pxToDp(2f))
      .then(if (showTrack) Modifier.background(trackColor) else Modifier),
  ) {
    if (clamped > 0f) {
      Box(
        modifier = Modifier
          .fillMaxHeight()
          .fillMaxWidth(clamped)
          .background(fillColor),
      )
    }
  }
}
