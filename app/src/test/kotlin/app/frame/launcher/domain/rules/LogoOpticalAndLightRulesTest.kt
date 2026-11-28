package app.frame.launcher.domain.rules

import kotlin.math.pow
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LogoOpticalAndLightRulesTest {

  private fun solidArgb(alpha: Int = 255): Int =
    (alpha shl 24) or (245 shl 16) or (242 shl 8) or 236

  private fun fillRect(
    pixels: IntArray,
    w: Int,
    xStart: Int,
    xEndExclusive: Int,
    yStart: Int,
    yEndExclusive: Int,
    argb: Int = solidArgb(),
  ) {
    for (y in yStart until yEndExclusive) {
      val row = y * w
      for (x in xStart until xEndExclusive) {
        pixels[row + x] = argb
      }
    }
  }

  @Test
  fun primeLikeLogoWithThinBottomElementShiftsTextTowardCentreAndClampsAtFifteenPercent() {
    // Heavy upper wordmark block (rows 0..49) + thin smile arrow below (rows 96..99)
    val w = 200
    val h = 100
    val pixels = IntArray(w * h)
    fillRect(pixels, w, xStart = 0, xEndExclusive = 200, yStart = 0, yEndExclusive = 50)
    fillRect(pixels, w, xStart = 40, xEndExclusive = 160, yStart = 96, yEndExclusive = 100)

    val metrics = measureLogoInkMetrics(pixels, w, h)
    assertNotNull(metrics)
    metrics!!

    // Centroid sits near the upper block (around row 28 of 100), so positive offset shifts logo down.
    assertTrue("Expected positive Y offset, got ${metrics.opticalYOffsetFraction}", metrics.opticalYOffsetFraction > 0f)
    assertEquals(0.15f, metrics.opticalYOffsetFraction, 0.0001f)

    // Mildly top-heavy box should not hit the clamp and still shift downward proportionally.
    val mildPixels = IntArray(w * h)
    fillRect(mildPixels, w, xStart = 0, xEndExclusive = 200, yStart = 0, yEndExclusive = 60)
    fillRect(mildPixels, w, xStart = 20, xEndExclusive = 180, yStart = 90, yEndExclusive = 100)
    val mild = measureLogoInkMetrics(mildPixels, w, h)!!
    assertTrue("Expected mild offset in (0, 0.15), got ${mild.opticalYOffsetFraction}", mild.opticalYOffsetFraction > 0f && mild.opticalYOffsetFraction < 0.15f)

    // Symmetric box has zero optical offset.
    val symPixels = IntArray(w * h)
    fillRect(symPixels, w, xStart = 0, xEndExclusive = 200, yStart = 20, yEndExclusive = 80)
    val sym = measureLogoInkMetrics(symPixels, w, h)!!
    assertEquals(0f, sym.opticalYOffsetFraction, 0.0001f)
  }

  @Test
  fun wideThinLogoGetsLargerHeightWhileBoldLogoIsUnchanged() {
    // Wide thin logo (Crunchyroll-like): ar = 6.0, low coverage (~0.18 < 0.2688)
    val thinW = 600
    val thinH = 100
    val thinPixels = IntArray(thinW * thinH)
    // Thin horizontal strokes summing to ~18% coverage across the full 600x100 bounding box
    fillRect(thinPixels, thinW, xStart = 0, xEndExclusive = thinW, yStart = 0, yEndExclusive = 9)
    fillRect(thinPixels, thinW, xStart = 0, xEndExclusive = thinW, yStart = 91, yEndExclusive = 100)

    val thinMetrics = measureLogoInkMetrics(thinPixels, thinW, thinH)!!
    val oldThinHeight = (51.2f * sqrt(0.42f / thinMetrics.cov).coerceIn(0.95f, 1.25f) * thinMetrics.aspect.pow(-0.4f))
      .coerceIn(24f, 58f)
    assertTrue(
      "Expected thin wide logo height (${thinMetrics.dockHeightPx}) > old cap ($oldThinHeight)",
      thinMetrics.dockHeightPx > oldThinHeight + 3f,
    )

    // Bold wide logo (HBO Max-like): ar = 4.0, high coverage (~0.55)
    val boldW = 400
    val boldH = 100
    val boldPixels = IntArray(boldW * boldH)
    fillRect(boldPixels, boldW, xStart = 0, xEndExclusive = boldW, yStart = 0, yEndExclusive = 55)
    // Touch bottom edge with a small bar so bounding box is 400x100 while coverage stays high (~0.56)
    fillRect(boldPixels, boldW, xStart = 0, xEndExclusive = 40, yStart = 97, yEndExclusive = 100)

    val boldMetrics = measureLogoInkMetrics(boldPixels, boldW, boldH)!!
    val oldBoldHeight = (51.2f * sqrt(0.42f / boldMetrics.cov).coerceIn(0.95f, 1.25f) * boldMetrics.aspect.pow(-0.4f))
      .coerceIn(24f, 58f)
    assertEquals(oldBoldHeight, boldMetrics.dockHeightPx, 0.001f)
  }
}
