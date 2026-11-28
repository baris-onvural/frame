package app.frame.launcher.ui.stage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CinemaPrecomposeRulesTest {
  @Test
  fun frozenLayerIsOnButNeverRunsTheLoops() {
    assertTrue(CinemaPrecomposeRules.layerOn(cinemaMode = false, precomposed = true))
    assertTrue(CinemaPrecomposeRules.snapped(trailerExitSnap = false, precomposed = true))
    // advance loop, drift, idle timers and slate updates are keyed on cinemaMode only
    assertFalse(CinemaPrecomposeRules.loopsRun(cinemaMode = false))
    assertTrue(CinemaPrecomposeRules.loopsRun(cinemaMode = true))
  }

  @Test
  fun neitherFlagMeansPlainHome() {
    assertFalse(CinemaPrecomposeRules.layerOn(cinemaMode = false, precomposed = false))
    assertFalse(CinemaPrecomposeRules.snapped(trailerExitSnap = false, precomposed = false))
  }

  @Test
  fun precomposeStartsOnlyAfterTheTrailersFirstFrameAndDelay() {
    val c = CinemaPrecomposeRules
    assertFalse(c.canStart(true, firstFramePlayed = false, sinceFirstFrameMs = 5_000L, isCinemaFrameItem = true))
    assertFalse(c.canStart(true, true, 0L, true))
    assertFalse(c.canStart(true, true, CinemaPrecomposeRules.AFTER_FIRST_FRAME_MS - 1, true))
    assertTrue(c.canStart(true, true, CinemaPrecomposeRules.AFTER_FIRST_FRAME_MS, true))
    assertFalse(c.canStart(trailerOpenFromHome = false, firstFramePlayed = true, sinceFirstFrameMs = 9_000L, isCinemaFrameItem = true))
    assertFalse(c.canStart(true, true, 9_000L, isCinemaFrameItem = false))
  }

  @Test
  fun backWithPrecomposedCinemaDoesNotComposeAnew() {
    assertFalse(CinemaPrecomposeRules.cutComposesAnew(precomposed = true))
    assertTrue(CinemaPrecomposeRules.cutComposesAnew(precomposed = false))
    assertEquals(
      CinemaPrecomposeRules.visual(cinemaMode = false, precomposed = true, trailerExitSnap = false),
      CinemaPrecomposeRules.visual(cinemaMode = true, precomposed = false, trailerExitSnap = true),
    )
  }
}
