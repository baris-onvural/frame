package app.frame.launcher.domain.rules

import app.frame.launcher.ui.backdrop.BackdropDipStateMachine
import app.frame.launcher.ui.backdrop.DipTiming
import app.frame.launcher.ui.theme.FrameMotion
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BurnInDriftTest {

  @Test
  fun offsetsStayStrictlyWithin32PxBounds() {
    for (step in 0 until 1000) {
      val offset = BurnInDrift.cinemaOffsetAt(step)
      assertTrue("xPx out of bounds at step $step: ${offset.xPx}", offset.xPx in -32f..32f)
      assertTrue("yPx out of bounds at step $step: ${offset.yPx}", offset.yPx in -32f..32f)
    }
  }

  @Test
  fun consecutiveStepsNeverRepeat() {
    var prev = BurnInDrift.cinemaOffsetAt(0)
    for (step in 1 until 500) {
      val next = BurnInDrift.cinemaOffsetAt(step)
      assertNotEquals("Same exact offset at step $step", prev, next)
      val sameRounded = prev.xPx.roundToInt() == next.xPx.roundToInt() &&
        prev.yPx.roundToInt() == next.yPx.roundToInt()
      assertTrue("Consecutive rounded pixel offset repeated at step $step: $prev -> $next", !sameRounded)
      prev = next
    }
  }

  @Test
  fun sequenceEvenlyCoversBoxAfterNSteps() {
    val grid = 4
    val visited = HashSet<Pair<Int, Int>>()
    for (step in 0 until 48) {
      val offset = BurnInDrift.cinemaOffsetAt(step)
      val gx = (((offset.xPx + 32f) / 64f) * grid).toInt().coerceIn(0, grid - 1)
      val gy = (((offset.yPx + 32f) / 64f) * grid).toInt().coerceIn(0, grid - 1)
      visited += gx to gy
    }
    assertEquals("Expected all ${grid * grid} cells covered within 48 steps, got $visited", grid * grid, visited.size)

    val fineGrid = 8
    val fineVisited = HashSet<Pair<Int, Int>>()
    for (step in 0 until 160) {
      val offset = BurnInDrift.cinemaOffsetAt(step)
      val gx = (((offset.xPx + 32f) / 64f) * fineGrid).toInt().coerceIn(0, fineGrid - 1)
      val gy = (((offset.yPx + 32f) / 64f) * fineGrid).toInt().coerceIn(0, fineGrid - 1)
      fineVisited += gx to gy
    }
    assertEquals("Expected all ${fineGrid * fineGrid} fine cells covered within 160 steps", fineGrid * fineGrid, fineVisited.size)
  }

  @Test
  fun restMarkPositionsStayInUnitSquareAndNeverRepeatInARow() {
    var prev = BurnInDrift.restMarkFractionForCycle(0)
    for (cycle in 1..200) {
      val p = BurnInDrift.restMarkFractionForCycle(cycle)
      assertTrue(p.first in 0f..1f)
      assertTrue(p.second in 0f..1f)
      assertNotEquals(prev, p)
      prev = p
    }
  }

  @Test
  fun restMarkPositionsCoverTheBoxEvenly() {
    val grid = 4
    val visited = HashSet<Pair<Int, Int>>()
    for (cycle in 0 until 64) {
      val (x, y) = BurnInDrift.restMarkFractionForCycle(cycle)
      visited += (x * grid).toInt().coerceIn(0, grid - 1) to (y * grid).toInt().coerceIn(0, grid - 1)
    }
    assertEquals(grid * grid, visited.size)
  }

  @Test
  fun restMarkCycleTimings() {
    assertEquals(9_000L, BurnInDrift.REST_MARK_CYCLE_MS)
    assertEquals(2_000L, BurnInDrift.REST_MARK_BLACK_MS)
    assertEquals(0, BurnInDrift.restMarkCycleAt(0L))
    assertEquals(0, BurnInDrift.restMarkCycleAt(8_999L))
    assertEquals(1, BurnInDrift.restMarkCycleAt(9_000L))
    // born + hold 6 s
    assertEquals(1f, BurnInDrift.restMarkAlphaAt(0L), 0f)
    assertEquals(1f, BurnInDrift.restMarkAlphaAt(5_999L), 0f)
    // fade 1 s
    assertEquals(1f, BurnInDrift.restMarkAlphaAt(6_000L), 0f)
    assertEquals(0.5f, BurnInDrift.restMarkAlphaAt(6_500L), 0.001f)
    // black 2 s
    assertEquals(0f, BurnInDrift.restMarkAlphaAt(7_000L), 0f)
    assertEquals(0f, BurnInDrift.restMarkAlphaAt(8_999L), 0f)
    // next cycle is born again
    assertEquals(1f, BurnInDrift.restMarkAlphaAt(9_000L), 0f)
    // reduced motion cuts instead of fading
    assertEquals(1f, BurnInDrift.restMarkAlphaAt(6_500L, smoothFade = false), 0f)
    assertEquals(0f, BurnInDrift.restMarkAlphaAt(7_000L, smoothFade = false), 0f)
  }
  @Test
  fun cinemaDriftTrackerAdvancesOnlyDuringDipToBlack() {
    val tracker = CinemaDriftTracker()

    // Home entry from visible frame starts at (0, 0)
    assertEquals(DriftOffset(0f, 0f), tracker.onState(cinemaMode = true, shownPath = "/a.jpg"))
    // Dip to black advances to step 0
    val first = tracker.onState(cinemaMode = true, shownPath = null)
    assertEquals(BurnInDrift.cinemaOffsetAt(0), first)
    // Incoming frame does not advance again
    assertEquals(first, tracker.onState(cinemaMode = true, shownPath = "/b.jpg"))
    // Next dip advances to step 1
    val second = tracker.onState(cinemaMode = true, shownPath = null)
    assertEquals(BurnInDrift.cinemaOffsetAt(1), second)
    assertNotEquals(first, second)
    // Exit resets offset; next entry continues from step 2 without repeating 0 or 1
    assertEquals(DriftOffset(0f, 0f), tracker.onState(cinemaMode = false, shownPath = "/b.jpg"))
    assertEquals(BurnInDrift.cinemaOffsetAt(2), tracker.onState(cinemaMode = true, shownPath = null))
  }

  @Test
  fun driftOffsetNeverChangesWhileDipAlphaIsNonZero() {
    val dip = BackdropDipStateMachine()
    val tracker = CinemaDriftTracker()

    // Initial home frame settled at /a.jpg before cinema starts.
    dip.request("/a.jpg", nowMs = 0L, timing = DipTiming.Cinema)
    dip.onImageLoaded("/a.jpg", nowMs = 0L)
    dip.advance(FrameMotion.DIP_CINEMA_IN_MS.toLong())
    assertEquals(1f, dip.alphaAt(FrameMotion.DIP_CINEMA_IN_MS.toLong()), 0.0001f)

    var lastOffset = tracker.onState(
      cinemaMode = true,
      shownPath = dip.displayedPath,
      isTransparent = dip.alphaAt(700L) <= 0.001f,
    )
    assertEquals(DriftOffset(0f, 0f), lastOffset)

    // Frame change /a.jpg -> /b.jpg at t = 1000.
    dip.request("/b.jpg", nowMs = 1000L, timing = DipTiming.Cinema)
    for (t in 1000L..1449L step 16L) {
      dip.advance(t)
      val alpha = dip.alphaAt(t)
      assertTrue("Expected non-zero alpha during fade-out at $t", alpha > 0f)
      val offset = tracker.onState(
        cinemaMode = true,
        shownPath = dip.displayedPath,
        isTransparent = alpha <= 0.001f,
      )
      assertEquals("Offset changed while still visible at t=$t (alpha=$alpha)", lastOffset, offset)
    }

    // Fade-out ends at t = 1450: alpha is 0 and displayedPath is null -> offset shifts now.
    dip.advance(1450L)
    assertNull(dip.displayedPath)
    assertEquals(0f, dip.alphaAt(1450L), 0.0001f)
    lastOffset = tracker.onState(
      cinemaMode = true,
      shownPath = dip.displayedPath,
      isTransparent = dip.alphaAt(1450L) <= 0.001f,
    )
    assertEquals(BurnInDrift.cinemaOffsetAt(0), lastOffset)

    // Hold + loading + fade-in keep the new offset fixed.
    dip.advance(1600L)
    dip.onImageLoaded("/b.jpg", nowMs = 1620L)
    for (t in 1620L..2320L step 50L) {
      dip.advance(t)
      val offset = tracker.onState(
        cinemaMode = true,
        shownPath = dip.displayedPath,
        isTransparent = dip.alphaAt(t) <= 0.001f,
      )
      assertEquals("Offset changed during fade-in at t=$t", lastOffset, offset)
    }

    // Even if a stall skips shownPath == null, non-transparent state refuses to shift.
    val stalledTracker = CinemaDriftTracker()
    assertEquals(DriftOffset(0f, 0f), stalledTracker.onState(true, "/a.jpg", isTransparent = false))
    assertEquals(DriftOffset(0f, 0f), stalledTracker.onState(true, "/b.jpg", isTransparent = false))
  }
}
