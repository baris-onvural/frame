package app.frame.launcher.domain.rules

import org.junit.Assert.assertEquals
import org.junit.Test

/** Polish item 30: chosen platforms first (setup order), the rest next, video/live apps last. */
class DockOrderRulesTest {

  @Test
  fun chosenPlatformsComeFirstInSetupOrderThenOthersThenVideoAndLive() {
    val dock = listOf("youtube", "twitch", "pkg:com.spotify.tv", "disney", "netflix", "mubi", "pkg:com.kodi")
    val setupOrder = listOf("netflix", "disney", "mubi")
    assertEquals(
      listOf("netflix", "disney", "mubi", "pkg:com.spotify.tv", "pkg:com.kodi", "youtube", "twitch"),
      DockOrderRules.initialOrder(dock, setupOrder),
    )
  }

  @Test
  fun appsNotChosenInSetupNeverComeBeforeChosenOnes() {
    val dock = listOf("tabii", "prime", "netflix", "tvplus")
    val order = DockOrderRules.initialOrder(dock, selectedPlatformIds = listOf("netflix", "tvplus"))
    assertEquals(listOf("netflix", "tvplus", "tabii", "prime"), order)
  }

  @Test
  fun chosenButNotInTheDockAreSkippedAndNothingIsInvented() {
    val order = DockOrderRules.initialOrder(listOf("netflix", "youtube"), listOf("disney", "netflix"))
    assertEquals(listOf("netflix", "youtube"), order)
  }

  @Test
  fun withoutASetupSelectionTheExistingOrderIsKeptAndVideoGoesLast() {
    val order = DockOrderRules.initialOrder(listOf("youtube", "netflix", "pkg:a", "twitch"), selectedPlatformIds = null)
    assertEquals(listOf("netflix", "pkg:a", "youtube", "twitch"), order)
  }

  @Test
  fun everyAppAppearsExactlyOnce() {
    val dock = listOf("a", "b", "youtube", "c", "twitch", "d")
    val order = DockOrderRules.initialOrder(dock, listOf("c", "a", "c"))
    assertEquals(dock.sorted(), order.sorted())
  }
}
