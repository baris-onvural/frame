package app.frame.launcher.domain.rules

import app.frame.launcher.ui.trailer.TrailerExitRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OwnImageCinemaRulesTest {
  private fun assertRect(expected: DesignRect, actual: DesignRect) {
    assertEquals(expected.left, actual.left, 0.01f)
    assertEquals(expected.top, actual.top, 0.01f)
    assertEquals(expected.width, actual.width, 0.01f)
    assertEquals(expected.height, actual.height, 0.01f)
  }

  @Test
  fun endpointsAreTheHomeAndCinemaRects() {
    val home = OwnImageCinemaRules.homeRect(1280f, 720f)
    val cinema = OwnImageCinemaRules.cinemaRect()
    assertRect(home, OwnImageCinemaRules.rectAt(1280f, 720f, 0f))
    assertRect(cinema, OwnImageCinemaRules.rectAt(1280f, 720f, 1f))
    // Home rect: fitted into 760x620, 120 px from the right edge, centered at 46% height.
    assertEquals(760f, home.width, 0.01f)
    assertEquals(760f * 9f / 16f, home.height, 0.01f)
    assertEquals(1920f - 120f, home.right, 0.01f)
    assertEquals(0.46f * 1080f, home.top + home.height / 2f, 0.01f)
    // Cinema rect: the screen scaled by 0.78 about its center.
    assertEquals(1920f * 0.78f, cinema.width, 0.01f)
    assertEquals((1920f - cinema.width) / 2f, cinema.left, 0.01f)
    assertEquals((1080f - cinema.height) / 2f, cinema.top, 0.01f)
  }

  @Test
  fun interpolationIsMonotonicAndNeverFullScreen() {
    val from = OwnImageCinemaRules.homeRect(1280f, 720f)
    var prevWidth = from.width
    for (i in 0..100) {
      val t = i / 100f
      val r = OwnImageCinemaRules.rectAt(1280f, 720f, t)
      assertFalse("full screen at t=$t", OwnImageCinemaRules.isFullScreen(r))
      assertTrue(r.width >= prevWidth - 0.001f)
      prevWidth = r.width
      assertTrue(r.left >= 0f && r.top >= 0f && r.right <= 1920f && r.bottom <= 1080f)
    }
    val mid = OwnImageCinemaRules.rectAt(1280f, 720f, 0.5f)
    assertEquals((from.left + OwnImageCinemaRules.cinemaRect().left) / 2f, mid.left, 0.01f)
  }

  @Test
  fun tallImageStillFitsTheHomeBox() {
    val home = OwnImageCinemaRules.homeRect(500f, 1000f)
    assertEquals(620f, home.height, 0.01f)
    assertEquals(310f, home.width, 0.01f)
  }

  @Test
  fun everyHomeTrailerClosePathUsesTheStillExitSequence() {
    for (source in TrailerExitRules.CloseSource.values()) {
      assertEquals(
        "source=$source",
        source != TrailerExitRules.CloseSource.UNAVAILABLE,
        TrailerExitRules.usesExitSequence(source),
      )
    }
    assertTrue(TrailerExitRules.usesExitSequence(TrailerExitRules.CloseSource.BACK_KEY))
    assertTrue(TrailerExitRules.usesExitSequence(TrailerExitRules.CloseSource.BACK_HANDLER))
    assertTrue(TrailerExitRules.usesExitSequence(TrailerExitRules.CloseSource.ENDED))
    assertTrue(TrailerExitRules.usesExitSequence(TrailerExitRules.CloseSource.ON_STOP))
  }
}
