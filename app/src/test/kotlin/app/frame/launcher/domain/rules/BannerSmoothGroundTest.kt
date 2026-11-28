package app.frame.launcher.domain.rules

import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BannerSmoothGroundTest {

  private val w = 640
  private val h = 360
  private val white = (255 shl 24) or (255 shl 16) or (255 shl 8) or 255

  private fun rgb(r: Int, g: Int, b: Int) = (255 shl 24) or (r shl 16) or (g shl 8) or b

  private fun banner(ground: (Int, Int) -> Int): IntArray {
    val px = IntArray(w * h)
    for (y in 0 until h) for (x in 0 until w) px[y * w + x] = ground(x, y)
    for (y in 150 until 210) for (x in 220 until 420) if ((x / 10) % 2 == 0) px[y * w + x] = white
    return px
  }

  private fun lerp(a: Int, b: Int, t: Float) = (a + (b - a) * t).toInt().coerceIn(0, 255)

  private fun assertLogoExtracted(px: IntArray) {
    val result = extractBannerInk(px, w, h)
    assertTrue("expected ink, got $result", result is BannerInkResult.Ink)
    val ink = result as BannerInkResult.Ink
    assertTrue("box ${ink.x0},${ink.y0},${ink.x1},${ink.y1}", ink.x0 in 215..225 && ink.x1 in 405..415)
    assertTrue(ink.y0 in 145..155 && ink.y1 in 205..215)
    assertEquals(0, ink.outPixels[40 * w + 40] ushr 24)
    assertEquals(0, ink.outPixels[(h - 40) * w + (w - 40)] ushr 24)
    assertEquals(255, ink.outPixels[180 * w + 325] ushr 24)
  }

  @Test
  fun verticalGradientGroundIsTransparent() {
    assertLogoExtracted(
      banner { _, y ->
        val t = y / (h - 1f)
        rgb(lerp(20, 110, t), lerp(30, 40, t), lerp(90, 160, t))
      },
    )
  }

  @Test
  fun diagonalGradientGroundIsTransparent() {
    assertLogoExtracted(
      banner { x, y ->
        val t = (x / (w - 1f) + y / (h - 1f)) / 2f
        rgb(lerp(15, 120, t), lerp(25, 50, t), lerp(80, 170, t))
      },
    )
  }

  @Test
  fun busyPhotoGroundIsRejected() {
    val rnd = java.util.Random(7)
    val px = banner { _, _ -> rgb(rnd.nextInt(256), rnd.nextInt(256), rnd.nextInt(256)) }
    val result = extractBannerInk(px, w, h)
    assertTrue("expected rejection, got $result", result is BannerInkResult.Rejected)
  }

  @Test
  fun flatGroundMatchesSingleColourReference() {
    val bg = rgb(30, 60, 120)
    val px = banner { _, _ -> bg }
    // soften the logo edge so the alpha map has intermediate values
    for (y in 150 until 210) for (x in 215 until 220) px[y * w + x] = rgb(30 + (x - 215) * 45, 60 + (x - 215) * 40, 120 + (x - 215) * 27)
    val result = extractBannerInk(px, w, h) as BannerInkResult.Ink
    for (i in px.indices) {
      val dr = ((px[i] ushr 16) and 0xFF) - 30
      val dg = ((px[i] ushr 8) and 0xFF) - 60
      val db = (px[i] and 0xFF) - 120
      val t = ((sqrt((dr * dr + dg * dg + db * db).toFloat()) - 30f) / 60f).coerceIn(0f, 1f)
      val expected = (t * t * (3f - 2f * t) * 255f).toInt().coerceIn(0, 255)
      val actual = result.outPixels[i] ushr 24
      assertTrue("pixel $i expected $expected got $actual", kotlin.math.abs(expected - actual) <= 1)
    }
  }
}
