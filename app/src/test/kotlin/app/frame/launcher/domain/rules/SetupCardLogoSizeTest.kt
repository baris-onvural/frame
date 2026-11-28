package app.frame.launcher.domain.rules

import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SetupCardLogoSizeTest {
  @Test
  fun wideLogoScalesUniformlyInsideCardBoxWithoutStretching() {
    val srcW = 600
    val srcH = 160
    val srcAspect = srcW.toFloat() / srcH.toFloat()

    val (w, h) = fitCardLogoBitmapSize(
      inkWidth = srcW,
      inkHeight = srcH,
      maxBoxWidthPx = 240,
      maxBoxHeightPx = 128,
    )

    assertEquals(240, w)
    assertEquals(64, h)
    val dstAspect = w.toFloat() / h.toFloat()
    assertTrue(
      "Expected aspect ~$srcAspect, got $dstAspect ($w x $h)",
      abs(srcAspect - dstAspect) < 0.05f,
    )
  }

  @Test
  fun tallOrSquareLogoFitsHeightAndPreservesAspect() {
    val srcW = 220
    val srcH = 220

    val (w, h) = fitCardLogoBitmapSize(
      inkWidth = srcW,
      inkHeight = srcH,
      maxBoxWidthPx = 240,
      maxBoxHeightPx = 128,
    )

    assertEquals(128, w)
    assertEquals(128, h)
  }

  @Test
  fun smallLogoIsNotUpscaled() {
    val (w, h) = fitCardLogoBitmapSize(
      inkWidth = 120,
      inkHeight = 40,
      maxBoxWidthPx = 240,
      maxBoxHeightPx = 128,
    )

    assertEquals(120, w)
    assertEquals(40, h)
  }
}
