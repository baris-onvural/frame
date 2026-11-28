package app.frame.launcher.domain.rules

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageBitmapConfig
import androidx.compose.ui.graphics.colorspace.ColorSpace
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** §9.1 item 4b "One size everywhere". */
class LogoOneSizeEverywhereTest {

  private object NoBitmap : ImageBitmap {
    override val colorSpace: ColorSpace = ColorSpaces.Srgb
    override val config: ImageBitmapConfig = ImageBitmapConfig.Argb8888
    override val hasAlpha: Boolean = true
    override val height: Int = 1
    override val width: Int = 1
    override fun prepareToDraw() = Unit
    override fun readPixels(
      buffer: IntArray,
      startX: Int,
      startY: Int,
      width: Int,
      height: Int,
      bufferOffset: Int,
      stride: Int,
    ) = Unit
  }

  private fun profile(key: String, aspect: Float, coverage: Float, dockHeightPx: Float) = LogoProfile(
    key = key,
    aspectRatio = aspect,
    coverage = coverage,
    dockHeightPx = dockHeightPx,
    colorBitmap = NoBitmap,
    grayBitmap = NoBitmap,
    monoBitmap = NoBitmap,
    glowColor = Color.Gray,
    twoTone = false,
  )

  private val disney = profile("disney", aspect = 1.83f, coverage = 0.40f, dockHeightPx = 58f)
  private val crunchyroll = profile("crunchyroll", aspect = 1.1f, coverage = 0.55f, dockHeightPx = 40f)

  @Test
  fun providerSizeIsExactlyTheDockSize() {
    for (f in listOf(0.85f, 1f, 1.35f)) {
      assertEquals(disney.dockSizeDp(f), disney.providerSizeDp(f))
      assertEquals(crunchyroll.dockSizeDp(f), crunchyroll.providerSizeDp(f))
    }
  }

  @Test
  fun gridKeepsTheDockRatiosBetweenLogos() {
    val row = linkedMapOf("disney" to disney, "crunchyroll" to crunchyroll)
    val factors = LogoInkEqualizer.rowFactors(row)
    val boxes = row.map { (id, p) ->
      val f = factors.getValue(id)
      (p.dockHeightPx * f * p.aspectRatio) to (p.dockHeightPx * f)
    }
    val g = LogoGridScale.factor(boxes, cardWidthPx = 300f, cardHeightPx = 128f)
    val dockD = disney.dockSizeDp(factors.getValue("disney"))
    val dockC = crunchyroll.dockSizeDp(factors.getValue("crunchyroll"))
    // One factor for every card: the height ratio and width ratio between logos equal the dock's.
    assertEquals(dockD.height.value / dockC.height.value, (dockD.height.value * g) / (dockC.height.value * g), 0.0001f)
    assertEquals(dockD.width.value / dockC.width.value, (dockD.width.value * g) / (dockC.width.value * g), 0.0001f)
  }

  @Test
  fun gridFactorFitsEveryLogoInsideItsCardAndNeverExceedsPreferred() {
    val boxes = listOf(150f to 82f, 60f to 55f)
    val g = LogoGridScale.factor(boxes, cardWidthPx = 300f, cardHeightPx = 98f)
    assertTrue(g <= LogoGridScale.PREFERRED)
    for ((w, h) in boxes) {
      assertTrue(w * g <= 300f * LogoGridScale.MAX_WIDTH_FRACTION + 0.001f)
      assertTrue(h * g <= 98f * LogoGridScale.MAX_HEIGHT_FRACTION + 0.001f)
    }
    assertEquals(LogoGridScale.PREFERRED, LogoGridScale.factor(listOf(40f to 30f), 300f, 128f), 0f)
  }
}
