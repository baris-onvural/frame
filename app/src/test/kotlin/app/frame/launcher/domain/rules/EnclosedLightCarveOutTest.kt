package app.frame.launcher.domain.rules

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EnclosedLightCarveOutTest {
  private val dark = (255 shl 24) or (20 shl 16) or (30 shl 8) or 120
  private val light = (255 shl 24) or (250 shl 16) or (250 shl 8) or 250

  @Test
  fun ringWithLightTopSegmentTouchingOutsideKeepsIt() {
    val w = 20
    val h = 20
    val px = IntArray(w * h) // transparent
    // Dark ring rows 2..17, cols 2..17 with 3 px thick wall
    for (y in 2..17) for (x in 2..17) px[y * w + x] = dark
    // Light top segment of the wall (rows 2..4, cols 6..13) touches the transparent row 1.
    for (y in 2..4) for (x in 6..13) px[y * w + x] = light
    val mask = enclosedLightMask(px, w, h)
    assertFalse(mask[3 * w + 8])
    assertFalse(mask.any { it })
  }

  @Test
  fun enclosedLightTriangleIsCut() {
    val w = 20
    val h = 20
    val px = IntArray(w * h)
    for (y in 2..17) for (x in 2..17) px[y * w + x] = dark
    for (y in 7..11) for (x in 7..(7 + (y - 7))) px[y * w + x] = light
    val mask = enclosedLightMask(px, w, h)
    assertTrue(mask[9 * w + 8])
    assertFalse(mask[3 * w + 3])
  }

  @Test
  fun lightRegionTouchingImageBorderIsKept() {
    val w = 10
    val h = 10
    val px = IntArray(w * h) { dark }
    for (x in 0 until w) px[x] = light
    assertFalse(enclosedLightMask(px, w, h).any { it })
  }
}
