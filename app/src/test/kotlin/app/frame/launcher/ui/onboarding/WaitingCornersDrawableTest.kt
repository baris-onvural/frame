package app.frame.launcher.ui.onboarding

import androidx.compose.ui.graphics.toArgb
import app.frame.launcher.ui.theme.FrameColors
import org.junit.Assert.assertEquals
import org.junit.Test

class WaitingCornersDrawableTest {

  @Test
  fun waitingCornersSpec_cut0RectangleMatchesReelCut0Rectangle() {
    val densities = listOf(1.0f, 1.5f, 2.0f, 3.0f)
    val canvasSizes = listOf(
      1280f to 720f,
      1920f to 1080f,
      3840f to 2160f,
    )
    val slateHeights = listOf(14f, 16f, 18.5f)
    val cutCounts = listOf(7, 12)

    for (density in densities) {
      val unitPx = designUnitPx(density)
      for ((canvasW, canvasH) in canvasSizes) {
        for (hudHeightDesignPx in slateHeights) {
          val cornersSpec = WaitingCornersSpec(
            hudHeightDesignPx = hudHeightDesignPx,
            density = density,
          )
          val drawableRect = cornersSpec.computeCut0RectPx(canvasW, canvasH)
          for (cutCount in cutCounts) {
            val reelSpec = computeFramingSpec(
              cutIndex = 0,
              hudHeightDesignPx = hudHeightDesignPx,
              cutCount = cutCount,
            )
            val reelRect = computeCutRectPx(
              spec = reelSpec,
              canvasWidthPx = canvasW,
              canvasHeightPx = canvasH,
              unitPx = unitPx,
            )
            assertEquals(reelRect.left, drawableRect.left, 1e-4f)
            assertEquals(reelRect.top, drawableRect.top, 1e-4f)
            assertEquals(reelRect.width, drawableRect.width, 1e-4f)
            assertEquals(reelRect.height, drawableRect.height, 1e-4f)
          }
          assertEquals(26f * unitPx, cornersSpec.armPx, 1e-4f)
          assertEquals(2f * unitPx, cornersSpec.strokePx, 1e-4f)
          assertEquals(FrameColors.Ink30.toArgb(), cornersSpec.cornerColorArgb)
        }
      }
    }
  }
}
