package app.frame.launcher.ui.trailer

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TrailerWarmBufferTest {
  @Test
  fun warmPlayerBuffersMutedOnlyWhileMenuOpenAndNotYetActive() {
    assertTrue(shouldBufferWarmPlayer(trailerOpen = false, ytState = TrailerPlayerSpec.YT_STATE_NONE))
    assertTrue(shouldBufferWarmPlayer(trailerOpen = false, ytState = TrailerPlayerSpec.YT_STATE_UNSTARTED))
    assertFalse(shouldBufferWarmPlayer(trailerOpen = false, ytState = TrailerPlayerSpec.YT_STATE_PLAYING))
    assertFalse(shouldBufferWarmPlayer(trailerOpen = false, ytState = TrailerPlayerSpec.YT_STATE_BUFFERING))
    assertFalse(shouldBufferWarmPlayer(trailerOpen = true, ytState = TrailerPlayerSpec.YT_STATE_NONE))
  }
}
