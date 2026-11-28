package app.frame.launcher.domain.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LogoInkEqualizerTest {

  // Measured on the TV, 2026-11-20 (Platforms step).
  private val measured = linkedMapOf(
    "prime" to 1626f,
    "disney" to 1332f,
    "apple" to 1838f,
    "mubi" to 3110f,
    "curiosity" to 2875f,
    "crunchyroll" to 1009f,
    "hbo" to 1917f,
  )

  @Test
  fun medianOfOddAndEvenCounts() {
    assertEquals(1838f, LogoInkEqualizer.median(measured.values), 0.001f)
    assertEquals(2.5f, LogoInkEqualizer.median(listOf(1f, 2f, 3f, 4f)), 0.001f)
    assertEquals(0f, LogoInkEqualizer.median(emptyList()), 0f)
  }

  @Test
  fun measuredRowGrowsCrunchyrollAndShrinksMubi() {
    val f = LogoInkEqualizer.factors(measured)
    assertEquals(1.35f, f.getValue("crunchyroll"), 0.01f)
    assertEquals(0.85f, f.getValue("mubi"), 0.0001f)
    assertEquals(1f, f.getValue("apple"), 0.0001f)
    assertEquals(1f, f.getValue("hbo"), 0.05f)
    assertEquals(1f, f.getValue("prime"), 0.1f)
  }

  @Test
  fun factorIsClampedAndNeutralOnDegenerateInput() {
    assertEquals(1.4f, LogoInkEqualizer.factor(median = 10_000f, own = 100f), 0f)
    assertEquals(0.85f, LogoInkEqualizer.factor(median = 100f, own = 10_000f), 0f)
    assertEquals(1f, LogoInkEqualizer.factor(median = 100f, own = 0f), 0f)
    assertEquals(1f, LogoInkEqualizer.factor(median = 0f, own = 100f), 0f)
  }

  @Test
  fun inkAreaIsCoverageTimesDrawnBox() {
    assertEquals(0.5f * 40f * 20f, LogoInkEqualizer.inkArea(0.5f, 40f, 20f), 0.001f)
    assertTrue(LogoInkEqualizer.factors(emptyMap<String, Float>()).isEmpty())
  }
}
