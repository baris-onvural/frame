package app.frame.launcher.ui.trailer

import app.frame.launcher.ui.trailer.TrailerExitRules.CloseSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TrailerViewHolderTest {
  private val destroyed = mutableListOf<String>()
  private fun holder() = TrailerViewHolder<String> { destroyed += it }

  @Test
  fun backAndEndDestroyOnlyAfterTheExitFinished() {
    for (source in listOf(CloseSource.BACK_KEY, CloseSource.BACK_HANDLER, CloseSource.ENDED)) {
      destroyed.clear()
      val h = holder()
      h.attach("wv")
      assertTrue(h.beginClose(source))
      h.release("wv")
      assertTrue("not destroyed while the exit animates ($source)", destroyed.isEmpty())
      assertTrue(h.hasParked)
      assertTrue(h.finishExit())
      assertEquals(listOf("wv"), destroyed)
      assertFalse(h.hasParked)
    }
  }

  @Test
  fun screenOffAndUnavailableDestroyAtOnce() {
    for (source in listOf(CloseSource.ON_STOP, CloseSource.UNAVAILABLE)) {
      destroyed.clear()
      val h = holder()
      h.attach("wv")
      assertFalse(h.beginClose(source))
      h.release("wv")
      assertEquals(listOf("wv"), destroyed)
    }
  }

  @Test
  fun screenOffDuringTheExitDestroysTheParkedViewAndFinishIsIdempotent() {
    val h = holder()
    h.attach("wv")
    h.beginClose(CloseSource.BACK_KEY)
    h.release("wv")
    assertTrue(destroyed.isEmpty())
    h.finishExit()
    h.finishExit()
    assertEquals(listOf("wv"), destroyed)
  }

  @Test
  fun finishBeforeTheViewLeavesCompositionLetsTheNormalReleaseDestroyIt() {
    val h = holder()
    h.attach("wv")
    h.beginClose(CloseSource.ENDED)
    h.finishExit()
    assertTrue(destroyed.isEmpty())
    h.release("wv")
    assertEquals(listOf("wv"), destroyed)
  }

  @Test
  fun destroyTimingByCloseSource() {
    assertEquals(TrailerExitRules.DestroyTiming.NOW, TrailerExitRules.destroyTiming(CloseSource.ON_STOP))
    assertEquals(TrailerExitRules.DestroyTiming.AFTER_EXIT, TrailerExitRules.destroyTiming(CloseSource.BACK_KEY))
  }
}
