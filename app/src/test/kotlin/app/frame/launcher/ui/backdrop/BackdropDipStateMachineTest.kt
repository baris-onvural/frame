package app.frame.launcher.ui.backdrop

import app.frame.launcher.ui.theme.FrameMotion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BackdropDipStateMachineTest {

  @Test
  fun frameMotion_matchesSpec52DurationsAndEasings() {
    assertEquals(450, FrameMotion.DIP_CINEMA_OUT_MS)
    assertEquals(150, FrameMotion.DIP_CINEMA_HOLD_MS)
    assertEquals(700, FrameMotion.DIP_CINEMA_IN_MS)
    assertEquals(160, FrameMotion.DIP_MANUAL_OUT_MS)
    assertEquals(0, FrameMotion.DIP_MANUAL_HOLD_MS)
    assertEquals(320, FrameMotion.DIP_MANUAL_IN_MS)
    assertEquals(11_300, FrameMotion.CINEMA_ZOOM_MS)

    // Out easing (0.4, 0, 1, 1) starts slower than linear; In easing (0, 0, 0.2, 1) starts faster than linear
    assertTrue(FrameMotion.DipOut.transform(0.5f) < 0.5f)
    assertTrue(FrameMotion.DipIn.transform(0.5f) > 0.5f)
  }

  @Test
  fun initialLoad_skipsFadeOutAndFadesInFromBlack() {
    val sm = BackdropDipStateMachine()
    assertEquals(DipPhase.IDLE, sm.phase)
    assertNull(sm.displayedPath)
    assertEquals(0f, sm.alphaAt(0L), 0.0001f)

    assertTrue(sm.request("/a.jpg", nowMs = 100L, timing = DipTiming.Manual))
    assertEquals(DipPhase.LOADING, sm.phase)
    assertNull(sm.displayedPath)
    assertEquals("/a.jpg", sm.pendingPath)
    assertEquals(0f, sm.alphaAt(100L), 0.0001f)

    assertTrue(sm.onImageLoaded("/a.jpg", nowMs = 120L))
    assertEquals(DipPhase.FADING_IN, sm.phase)
    assertEquals("/a.jpg", sm.displayedPath)
    assertNull(sm.pendingPath)
    assertEquals(0f, sm.alphaAt(120L), 0.0001f)

    val midAlpha = sm.alphaAt(120L + 160L)
    assertTrue("Expected mid alpha between 0 and 1, got $midAlpha", midAlpha > 0f && midAlpha < 1f)

    sm.advance(120L + 320L)
    assertEquals(DipPhase.IDLE, sm.phase)
    assertEquals(1f, sm.alphaAt(120L + 320L), 0.0001f)
  }

  @Test
  fun cinemaDip_followsOut450_hold150_in700_neverBothVisible() {
    val sm = BackdropDipStateMachine()
    sm.request("/a.jpg", nowMs = 0L, timing = DipTiming.Cinema)
    sm.onImageLoaded("/a.jpg", nowMs = 0L)
    sm.advance(700L)
    assertEquals(DipPhase.IDLE, sm.phase)
    assertEquals("/a.jpg", sm.displayedPath)

    // Trigger transition /a.jpg -> /b.jpg at t = 1000
    assertTrue(sm.request("/b.jpg", nowMs = 1000L, timing = DipTiming.Cinema))
    assertEquals(DipPhase.FADING_OUT, sm.phase)
    assertEquals("/a.jpg", sm.displayedPath)
    assertEquals("/b.jpg", sm.pendingPath)
    assertEquals(1f, sm.alphaAt(1000L), 0.0001f)

    // Mid fade-out (225 ms elapsed of 450 ms)
    sm.advance(1225L)
    assertEquals(DipPhase.FADING_OUT, sm.phase)
    assertEquals("/a.jpg", sm.displayedPath)
    val outMid = sm.alphaAt(1225L)
    assertEquals(1f - FrameMotion.DipOut.transform(0.5f), outMid, 0.001f)

    // Fade-out completes at 1000 + 450 = 1450 -> enters 150 ms black HOLD, old image cleared
    sm.advance(1450L)
    assertEquals(DipPhase.HOLD, sm.phase)
    assertNull(sm.displayedPath)
    assertEquals("/b.jpg", sm.pendingPath)
    assertEquals(0f, sm.alphaAt(1450L), 0.0001f)

    // Still in HOLD at 1599 ms
    sm.advance(1599L)
    assertEquals(DipPhase.HOLD, sm.phase)
    assertNull(sm.displayedPath)
    assertEquals(0f, sm.alphaAt(1599L), 0.0001f)

    // Hold completes at 1450 + 150 = 1600 -> enters LOADING
    sm.advance(1600L)
    assertEquals(DipPhase.LOADING, sm.phase)
    assertNull(sm.displayedPath)
    assertEquals("/b.jpg", sm.pendingPath)
    assertEquals(0f, sm.alphaAt(1600L), 0.0001f)

    // Loaded at 1610 -> FADING_IN for 700 ms
    assertTrue(sm.onImageLoaded("/b.jpg", nowMs = 1610L))
    assertEquals(DipPhase.FADING_IN, sm.phase)
    assertEquals("/b.jpg", sm.displayedPath)
    assertNull(sm.pendingPath)
    assertEquals(0f, sm.alphaAt(1610L), 0.0001f)

    val inMid = sm.alphaAt(1610L + 350L)
    assertEquals(FrameMotion.DipIn.transform(0.5f), inMid, 0.001f)

    sm.advance(1610L + 700L)
    assertEquals(DipPhase.IDLE, sm.phase)
    assertEquals("/b.jpg", sm.displayedPath)
    assertEquals(1f, sm.alphaAt(1610L + 700L), 0.0001f)
  }

  @Test
  fun manualDip_followsOut160_noHold_in320() {
    val sm = BackdropDipStateMachine()
    sm.request("/a.jpg", nowMs = 0L, timing = DipTiming.Manual)
    sm.onImageLoaded("/a.jpg", nowMs = 0L)
    sm.advance(320L)

    assertTrue(sm.request("/b.jpg", nowMs = 1000L, timing = DipTiming.Manual))
    assertEquals(DipPhase.FADING_OUT, sm.phase)

    sm.advance(1159L)
    assertEquals(DipPhase.FADING_OUT, sm.phase)
    assertEquals("/a.jpg", sm.displayedPath)

    // No hold: jumps straight from FADING_OUT to LOADING at 1000 + 160 = 1160
    sm.advance(1160L)
    assertEquals(DipPhase.LOADING, sm.phase)
    assertNull(sm.displayedPath)
    assertEquals("/b.jpg", sm.pendingPath)

    assertTrue(sm.onImageLoaded("/b.jpg", nowMs = 1160L))
    assertEquals(DipPhase.FADING_IN, sm.phase)
    assertEquals("/b.jpg", sm.displayedPath)

    sm.advance(1480L)
    assertEquals(DipPhase.IDLE, sm.phase)
    assertEquals(1f, sm.alphaAt(1480L), 0.0001f)
  }

  @Test
  fun fastPressesDuringFadeOut_replacePendingWithoutRestartingTimer() {
    val sm = BackdropDipStateMachine()
    sm.request("/a.jpg", nowMs = 0L, timing = DipTiming.Manual)
    sm.onImageLoaded("/a.jpg", nowMs = 0L)
    sm.advance(320L)

    // Press 1 at t = 1000 -> /b.jpg
    assertTrue(sm.request("/b.jpg", nowMs = 1000L, timing = DipTiming.Manual))
    assertEquals(DipPhase.FADING_OUT, sm.phase)
    assertEquals("/b.jpg", sm.pendingPath)

    // Press 2 at t = 1050 -> /c.jpg (must NOT restart 160 ms timer)
    assertTrue(sm.request("/c.jpg", nowMs = 1050L, timing = DipTiming.Manual))
    assertEquals(DipPhase.FADING_OUT, sm.phase)
    assertEquals("/a.jpg", sm.displayedPath)
    assertEquals("/c.jpg", sm.pendingPath)

    // Press 3 at t = 1120 -> /d.jpg (must NOT restart 160 ms timer)
    assertTrue(sm.request("/d.jpg", nowMs = 1120L, timing = DipTiming.Manual))
    assertEquals(DipPhase.FADING_OUT, sm.phase)
    assertEquals("/a.jpg", sm.displayedPath)
    assertEquals("/d.jpg", sm.pendingPath)

    // Stale load callbacks for intermediate paths are never accepted
    assertFalse(sm.onImageLoaded("/b.jpg", nowMs = 1130L))
    assertFalse(sm.onImageLoaded("/c.jpg", nowMs = 1130L))

    // Original 160 ms timer finishes at t = 1160 (not 1120 + 160 = 1280)
    sm.advance(1160L)
    assertEquals(DipPhase.LOADING, sm.phase)
    assertNull(sm.displayedPath)
    assertEquals("/d.jpg", sm.pendingPath)

    // Intermediate paths still rejected in LOADING
    assertFalse(sm.onImageLoaded("/b.jpg", nowMs = 1165L))
    assertFalse(sm.onImageLoaded("/c.jpg", nowMs = 1165L))

    // Only /d.jpg opens
    assertTrue(sm.onImageLoaded("/d.jpg", nowMs = 1170L))
    assertEquals(DipPhase.FADING_IN, sm.phase)
    assertEquals("/d.jpg", sm.displayedPath)
  }

  @Test
  fun fastPressDuringCinemaHold_replacesPendingWithoutRestartingHoldTimer() {
    val sm = BackdropDipStateMachine()
    sm.request("/a.jpg", nowMs = 0L, timing = DipTiming.Cinema)
    sm.onImageLoaded("/a.jpg", nowMs = 0L)
    sm.advance(700L)

    sm.request("/b.jpg", nowMs = 1000L, timing = DipTiming.Cinema)
    sm.advance(1450L)
    assertEquals(DipPhase.HOLD, sm.phase)
    assertNull(sm.displayedPath)

    // Replace at t = 1520 (70 ms into the 150 ms hold)
    assertTrue(sm.request("/c.jpg", nowMs = 1520L, timing = DipTiming.Cinema))
    assertEquals(DipPhase.HOLD, sm.phase)
    assertEquals("/c.jpg", sm.pendingPath)

    // Still completes at 1450 + 150 = 1600, NOT 1520 + 150 = 1670
    sm.advance(1600L)
    assertEquals(DipPhase.LOADING, sm.phase)
    assertEquals("/c.jpg", sm.pendingPath)
    assertFalse(sm.onImageLoaded("/b.jpg", nowMs = 1600L))
    assertTrue(sm.onImageLoaded("/c.jpg", nowMs = 1605L))
    assertEquals("/c.jpg", sm.displayedPath)
  }

  @Test
  fun fastPressDuringLoading_replacesPendingAndIgnoresPreviousLoad() {
    val sm = BackdropDipStateMachine()
    sm.request("/a.jpg", nowMs = 0L, timing = DipTiming.Manual)
    sm.onImageLoaded("/a.jpg", nowMs = 0L)
    sm.advance(320L)

    sm.request("/b.jpg", nowMs = 1000L, timing = DipTiming.Manual)
    sm.advance(1160L)
    assertEquals(DipPhase.LOADING, sm.phase)

    assertTrue(sm.request("/c.jpg", nowMs = 1180L, timing = DipTiming.Manual))
    assertEquals(DipPhase.LOADING, sm.phase)
    assertEquals("/c.jpg", sm.pendingPath)

    assertFalse(sm.onImageLoaded("/b.jpg", nowMs = 1190L))
    assertTrue(sm.onImageLoaded("/c.jpg", nowMs = 1200L))
    assertEquals(DipPhase.FADING_IN, sm.phase)
    assertEquals("/c.jpg", sm.displayedPath)
  }

  @Test
  fun interruptingFadeIn_dipsOutCurrentImageBeforeLoadingNext() {
    val sm = BackdropDipStateMachine()
    sm.request("/a.jpg", nowMs = 0L, timing = DipTiming.Manual)
    sm.onImageLoaded("/a.jpg", nowMs = 0L)

    // Mid-way through fade-in at t = 100 (alpha > 0)
    val currentAlpha = sm.alphaAt(100L)
    assertTrue(currentAlpha > 0f)

    assertTrue(sm.request("/b.jpg", nowMs = 100L, timing = DipTiming.Manual))
    assertEquals(DipPhase.FADING_OUT, sm.phase)
    assertEquals("/a.jpg", sm.displayedPath)
    assertEquals("/b.jpg", sm.pendingPath)
    assertEquals(currentAlpha, sm.alphaAt(100L), 0.001f)

    // After fading out, /a.jpg is cleared before /b.jpg loads
    sm.advance(260L)
    assertEquals(DipPhase.LOADING, sm.phase)
    assertNull(sm.displayedPath)
    assertEquals(0f, sm.alphaAt(260L), 0.0001f)
  }

  @Test
  fun failedLoad_staysBlackInIdle() {
    val sm = BackdropDipStateMachine()
    sm.request("/a.jpg", nowMs = 0L, timing = DipTiming.Manual)
    assertTrue(sm.onImageFailed("/a.jpg"))
    assertEquals(DipPhase.IDLE, sm.phase)
    assertNull(sm.displayedPath)
    assertNull(sm.pendingPath)
    assertEquals(0f, sm.alphaAt(10L), 0.0001f)
  }

  @Test
  fun reducedMotion_snapsImmediatelyWithoutHold() {
    val sm = BackdropDipStateMachine()
    sm.request("/a.jpg", nowMs = 0L, timing = DipTiming.Instant)
    assertEquals(DipPhase.LOADING, sm.phase)
    assertTrue(sm.onImageLoaded("/a.jpg", nowMs = 0L))
    assertEquals(DipPhase.IDLE, sm.phase)
    assertEquals(1f, sm.alphaAt(0L), 0.0001f)

    sm.request("/b.jpg", nowMs = 50L, timing = DipTiming.Instant)
    assertEquals(DipPhase.LOADING, sm.phase)
    assertNull(sm.displayedPath)
    assertTrue(sm.onImageLoaded("/b.jpg", nowMs = 50L))
    assertEquals(DipPhase.IDLE, sm.phase)
    assertEquals("/b.jpg", sm.displayedPath)
  }
}
