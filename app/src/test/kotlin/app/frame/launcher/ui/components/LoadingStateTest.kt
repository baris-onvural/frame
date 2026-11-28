package app.frame.launcher.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

class LoadingStateTest {

  @Test
  fun appearsOnlyAfterThreeHundredMillisecondsOfWaiting() {
    assertEquals(300L, LoadingTiming.showDelayMs(waitStartedAtMs = 1_000, nowMs = 1_000))
    assertEquals(100L, LoadingTiming.showDelayMs(waitStartedAtMs = 1_000, nowMs = 1_200))
    assertEquals(0L, LoadingTiming.showDelayMs(waitStartedAtMs = 1_000, nowMs = 1_400))
  }

  @Test
  fun staysAtLeastSixHundredMillisecondsOnceShown() {
    assertEquals(600L, LoadingTiming.hideDelayMs(shownAtMs = 5_000, nowMs = 5_000))
    assertEquals(250L, LoadingTiming.hideDelayMs(shownAtMs = 5_000, nowMs = 5_350))
    assertEquals(0L, LoadingTiming.hideDelayMs(shownAtMs = 5_000, nowMs = 6_000))
  }

  @Test
  fun fadesMatchOverlayTiming() {
    assertEquals(500, LoadingTiming.FADE_IN_MS)
    assertEquals(350, LoadingTiming.FADE_OUT_MS)
  }

  @Test
  fun inlineLineIsRegionWideUpToTwoHundredSixtyPixels() {
    assertEquals(180f, LoadingTiming.inlineLineWidthPx(180f), 0f)
    assertEquals(260f, LoadingTiming.inlineLineWidthPx(900f), 0f)
    assertEquals(0f, LoadingTiming.inlineLineWidthPx(-5f), 0f)
  }

  @Test
  fun indeterminateSegmentIsThirtyPercentAndSlidesLeftToRight() {
    val (s0, e0) = LoadingTiming.segment(0f)
    assertEquals(0f, s0, 1e-4f)
    assertEquals(0f, e0, 1e-4f)
    val (sm, em) = LoadingTiming.segment(0.5f)
    assertEquals(0.3f, em - sm, 1e-3f)
    val (s1, e1) = LoadingTiming.segment(1f)
    assertEquals(1f, s1, 1e-4f)
    assertEquals(1f, e1, 1e-4f)
  }
}
