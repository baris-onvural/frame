package app.frame.launcher.domain.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LogoSlotRulesTest {
  @Test
  fun noProfileAndNotConcludedIsLoading() {
    assertEquals(LogoSlotState.Loading, LogoSlotRules.resolve(null, concluded = false))
  }

  @Test
  fun concludedWithoutProfileIsNone() {
    // `.ad` marker / rejected extraction: analysis finished, there is no logo.
    assertEquals(LogoSlotState.None, LogoSlotRules.resolve(null, concluded = true))
  }

  @Test
  fun nameIsDrawnOnlyForNone() {
    assertFalse(LogoSlotRules.drawsName(LogoSlotRules.resolve(null, concluded = false)))
    assertTrue(LogoSlotRules.drawsName(LogoSlotRules.resolve(null, concluded = true)))
  }

  @Test
  fun priorityOrderIsDockThenProvidersThenRestWithoutDuplicates() {
    val order = LogoSlotRules.analysisOrder(
      dockIds = listOf("a", "b"),
      firstFrameProviderIds = listOf("c", "a"),
      allIds = listOf("z", "b", "c", "y", "a"),
    )
    assertEquals(listOf("a", "b", "c", "z", "y"), order)
    assertEquals(3, LogoSlotRules.priorityCount(listOf("a", "b"), listOf("c", "a")))
  }

  @Test
  fun priorityWaitIsBoundedAt300Ms() {
    assertEquals(300L, LogoSlotRules.PRIORITY_WAIT_MS)
  }
}
