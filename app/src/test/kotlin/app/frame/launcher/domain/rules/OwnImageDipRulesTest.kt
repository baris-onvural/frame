package app.frame.launcher.domain.rules

import app.frame.launcher.ui.backdrop.BackdropDipStateMachine
import app.frame.launcher.ui.backdrop.DipPhase
import app.frame.launcher.ui.backdrop.DipTiming
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OwnImageDipRulesTest {
  private fun r(shown: String?, cur: Pair<String, String>?, active: String?, assets: String?) =
    OwnImageDipRules.resolve(shown, cur, active, assets)

  @Test
  fun oldImageStaysWhileFadingOut() {
    val cur = "a" to "A"
    assertEquals(cur, r("a", cur, "b", "B"))
  }

  @Test
  fun blackKeepsCurrentThenNewOpensWhenShown() {
    val cur = "a" to "A"
    assertEquals(cur, r(null, cur, "b", "B"))
    assertEquals("b" to "B", r("b", cur, "b", "B"))
  }

  @Test
  fun ownToFullBleedSwitchesLayoutOnlyAfterBlack() {
    val cur = "a" to "A"
    assertEquals(cur, r("a", cur, null, null))
    assertEquals(cur, r(null, cur, null, null))
    assertNull(r("tmdb", cur, null, null))
  }

  @Test
  fun fullBleedToOwnWaitsForAssets() {
    assertNull(r("b", null, "b", null))
    assertEquals("b" to "B", r("b", null, "b", "B"))
  }

  @Test
  fun fastPressesNeverOpenIntermediateImages() {
    val sm = BackdropDipStateMachine()
    var cur: Pair<String, String>? = null
    val assets = mapOf("a" to "A", "b" to "B", "c" to "C")
    var active = "a"
    val opened = mutableListOf<String>()
    fun tick(now: Long) {
      sm.advance(now)
      cur = OwnImageDipRules.resolve(sm.displayedPath, cur, active, assets[active])
      cur?.let { if (it.first !in opened) opened += it.first }
    }
    sm.request("a", 0, DipTiming.Cinema)
    sm.onImageLoaded("a", 10)
    tick(10); tick(710)
    assertEquals(DipPhase.IDLE, sm.phase)
    // b then c pressed during the fade out
    active = "b"; sm.request("b", 1000, DipTiming.Cinema); tick(1100)
    active = "c"; sm.request("c", 1200, DipTiming.Cinema); tick(1300)
    // old image still rendered until black
    assertEquals("a", cur?.first)
    tick(1450); tick(1500)
    assertEquals(DipPhase.HOLD, sm.phase)
    tick(1600)
    // b was superseded: loading it is ignored, c opens
    assertEquals(false, sm.onImageLoaded("b", 1620))
    assertEquals(true, sm.onImageLoaded("c", 1650))
    tick(1650)
    assertEquals("c", cur?.first)
    assertEquals(listOf("a", "c"), opened)
  }
}
