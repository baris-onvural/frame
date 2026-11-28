package app.frame.launcher.domain.rules

import app.frame.launcher.data.live.SetupPrepProgress
import app.frame.launcher.data.live.SetupPrepState
import app.frame.launcher.data.model.MediaItem
import app.frame.launcher.data.tmdb.TmdbImageAsset
import app.frame.launcher.domain.rules.SetupReadinessRules.FrameStatus
import app.frame.launcher.domain.rules.SetupReadinessRules.LogoDecision
import app.frame.launcher.domain.rules.SetupReadinessRules.Snapshot
import app.frame.launcher.domain.rules.SetupReadinessRules.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SetupReadinessRulesTest {

  private fun frame(
    id: String,
    backdrop: Boolean = true,
    logo: LogoDecision = LogoDecision.LOGO_READY,
    title: Boolean = true,
    slate: Boolean = true,
  ) = FrameStatus(id, backdrop, logo, title, slate)

  private fun snapshot(
    fetchDone: Boolean = true,
    fetchCompleted: Int = 3,
    fetchTotal: Int = 4,
    expected: Int = 3,
    frames: List<FrameStatus> = emptyList(),
  ) = Snapshot(fetchCompleted, fetchTotal, fetchDone, expected, frames)

  @Test
  fun fetchDoneButDetailsMissingIsNotReady() {
    val snap = snapshot(frames = listOf(frame("a"), frame("b", backdrop = false), frame("c", logo = LogoDecision.PENDING)))
    assertFalse(snap.ready)
    assertEquals(Verdict.WAITING, SetupReadinessRules.verdict(snap, lastProgressAtMs = 0, nowMs = 5_000))
    // 4 fetch steps + only one prepared frame: the counter is not at its end
    assertEquals(5, snap.completed)
    assertEquals(7, snap.total)
  }

  @Test
  fun counterReachesSevenOfSevenOnlyWhenEveryFrameDetailIsDone() {
    val partial = snapshot(frames = listOf(frame("a"), frame("b"), frame("c", slate = false)))
    assertEquals(6, partial.completed)
    assertEquals(7, partial.total)
    assertFalse(partial.ready)

    val full = snapshot(frames = listOf(frame("a"), frame("b"), frame("c", logo = LogoDecision.TEXT_TITLE)))
    assertEquals(7, full.completed)
    assertEquals(7, full.total)
    assertTrue(full.ready)
    assertEquals(Verdict.READY, SetupReadinessRules.verdict(full, lastProgressAtMs = 0, nowMs = 60_000))
  }

  @Test
  fun fetchStepsNeverReachTheirTotalBeforeTheFetchIsDone() {
    val building = snapshot(fetchDone = false, fetchCompleted = 4, fetchTotal = 4)
    assertEquals(3, building.completed)
    assertEquals(7, building.total)
    assertFalse(building.ready)
  }

  @Test
  fun textTitleDecisionCountsAsReadyButPendingLogoDoesNot() {
    assertTrue(frame("a", logo = LogoDecision.TEXT_TITLE).ready)
    assertTrue(frame("a", logo = LogoDecision.LOGO_READY).ready)
    assertFalse(frame("a", logo = LogoDecision.PENDING).ready)
    assertFalse(frame("a", backdrop = false).ready)
    assertFalse(frame("a", title = false).ready)
  }

  @Test
  fun stallOfTwentySecondsProceedsWithWhatIsReady() {
    val snap = snapshot(frames = listOf(frame("a"), frame("b", backdrop = false)))
    assertEquals(Verdict.WAITING, SetupReadinessRules.verdict(snap, lastProgressAtMs = 1_000, nowMs = 20_999))
    assertEquals(Verdict.STALLED, SetupReadinessRules.verdict(snap, lastProgressAtMs = 1_000, nowMs = 21_000))
  }

  @Test
  fun progressMovesTheStallClock() {
    assertEquals(500L, SetupReadinessRules.progressStamp(previousCompleted = 3, previousStampMs = 500, completed = 3, nowMs = 9_000))
    assertEquals(9_000L, SetupReadinessRules.progressStamp(previousCompleted = 3, previousStampMs = 500, completed = 4, nowMs = 9_000))
    // a slow but advancing prep never stalls: each step restarts the 20 s window
    var stamp = 0L
    var completed = 0
    for (second in 1..60) {
      val now = second * 1_000L
      val next = if (second % 10 == 0) completed + 1 else completed
      stamp = SetupReadinessRules.progressStamp(completed, stamp, next, now)
      completed = next
      val snap = snapshot(fetchDone = false, frames = emptyList())
      assertEquals(Verdict.WAITING, SetupReadinessRules.verdict(snap, stamp, now))
    }
  }

  @Test
  fun readyWinsOverStall() {
    val snap = snapshot(frames = listOf(frame("a"), frame("b"), frame("c")))
    assertEquals(Verdict.READY, SetupReadinessRules.verdict(snap, lastProgressAtMs = 0, nowMs = 99_000))
  }

  @Test
  fun fewerThanThreeNowItemsExpectOnlyThoseFrames() {
    val one = snapshot(expected = 1, frames = listOf(frame("a")))
    assertEquals(5, one.total)
    assertEquals(5, one.completed)
    assertTrue(one.ready)
    val none = snapshot(expected = 0, frames = emptyList())
    assertTrue(none.ready)
  }

  @Test
  fun textlessBackdropWinsOverTextOneEvenWithLowerVotes() {
    val backdrops = listOf(
      TmdbImageAsset("/tr_text.jpg", "tr", 1.78, 3840, 2160, 9.0),
      TmdbImageAsset("/plain_low.jpg", null, 1.78, 1920, 1080, 4.0),
      TmdbImageAsset("/plain_high.jpg", null, 1.78, 1920, 1080, 5.5),
      TmdbImageAsset("/poster_like.jpg", null, 0.67, 1000, 1500, 9.9),
    )
    assertEquals("/plain_high.jpg", SetupReadinessRules.pickTextlessBackdrop(backdrops))
    assertNull(SetupReadinessRules.pickTextlessBackdrop(backdrops.take(1)))
  }

  @Test
  fun slateNeedsTitleAndStatus() {
    assertTrue(SetupReadinessRules.slateReady(item(title = "Perfect Days", reason = "new")))
    assertFalse(SetupReadinessRules.slateReady(item(title = "Perfect Days", reason = null)))
    assertFalse(SetupReadinessRules.slateReady(item(title = " ", reason = "new")))
  }

  @Test
  fun retryDelayGrowsThenCaps() {
    assertEquals(listOf(500L, 1_000L, 2_000L, 2_000L), (0..3).map { SetupReadinessRules.retryDelayMs(it) })
  }

  @Test
  fun weightedFractionAllocatesThirtyPercentToListsTenToReelAndTwentyPerFrame() {
    val listsOnly = Snapshot(
      fetchCompleted = 4,
      fetchTotal = 4,
      fetchDone = true,
      expectedFrames = 3,
      frames = emptyList(),
      expectedReelImages = 12,
      reelImagesCompleted = 0,
      reelDone = false,
    )
    assertEquals(0.30f, listsOnly.weightedFraction, 1e-4f)
    assertFalse(listsOnly.ready)

    val halfReel = listsOnly.copy(reelImagesCompleted = 6)
    assertEquals(0.35f, halfReel.weightedFraction, 1e-4f)

    val reelDone = listsOnly.copy(reelImagesCompleted = 12, reelDone = true)
    assertEquals(0.40f, reelDone.weightedFraction, 1e-4f)

    val oneFrame = reelDone.copy(frames = listOf(frame("a")))
    assertEquals(0.60f, oneFrame.weightedFraction, 1e-4f)

    val twoFrames = reelDone.copy(frames = listOf(frame("a"), frame("b")))
    assertEquals(0.80f, twoFrames.weightedFraction, 1e-4f)

    val allThreeWithoutReel = listsOnly.copy(frames = listOf(frame("a"), frame("b"), frame("c")))
    assertFalse("Ready must wait for reel images", allThreeWithoutReel.ready)
    assertEquals(0.90f, allThreeWithoutReel.weightedFraction, 1e-4f)

    val allThree = reelDone.copy(frames = listOf(frame("a"), frame("b"), frame("c")))
    assertTrue(allThree.ready)
    assertEquals(1.00f, allThree.weightedFraction, 1e-4f)
  }

  @Test
  fun prepProgressIsMonotonicAcrossPlatformAndLanguageChangesAndFinalTouchesStartsAtCounterFill() {
    var nowMs = 1_000L
    val emitted = mutableListOf<SetupPrepState>()
    val progress = SetupPrepProgress(clock = { nowMs }) { emitted += it }

    // Initial Platforms -> prep reaches lists (0.30) + reel (0.10) + 1 frame (0.20) = 0.60
    progress.beginOrRestartWork(totalFetchSteps = 2)
    progress.onFetchDone(expected = 3, expectedReelImages = 12)
    assertFalse(emitted.last().ready)
    progress.onReelProgress(done = 6, total = 12)
    assertEquals(0.35f, emitted.last().fraction, 1e-4f)
    progress.onReelDone()
    assertEquals(0.40f, emitted.last().fraction, 1e-4f)
    progress.onFrame(frame("a"))
    val counterFillAtChange = emitted.last().fraction
    assertEquals(0.60f, counterFillAtChange, 1e-4f)

    // Platform changed: remaining 40% absorbs restarted fetch; fill NEVER drops below 0.60f.
    progress.beginOrRestartWork(totalFetchSteps = 2)
    assertEquals(0.60f, emitted.last().fraction, 1e-4f)
    assertFalse(emitted.last().ready)
    progress.onFetchDone(expected = 3, expectedReelImages = 12)
    // 0.60 + 0.40 * 0.30 = 0.72
    assertEquals(0.72f, emitted.last().fraction, 1e-4f)
    progress.onReelDone()
    // 0.60 + 0.40 * 0.40 = 0.76
    assertEquals(0.76f, emitted.last().fraction, 1e-4f)

    // Language changed mid-flight: fill STILL never drops below 0.76f; Final touches reads exact same state.
    progress.beginOrRestartWork(totalFetchSteps = 1)
    val finalTouchesInitialFill = emitted.last().fraction
    assertEquals(0.76f, finalTouchesInitialFill, 1e-4f)
    assertFalse(emitted.last().ready)

    // Remaining reel + frames finish -> monotonically reaches 1.0f and ready = true.
    progress.onFetchDone(expected = 3, expectedReelImages = 12)
    progress.onReelDone()
    progress.onFrame(frame("a"))
    progress.onFrame(frame("b"))
    progress.onFrame(frame("c"))
    assertTrue(emitted.last().ready)
    assertEquals(1.0f, emitted.last().fraction, 1e-4f)

    // Verify monotonicity across the entire sequence.
    for (i in 1 until emitted.size) {
      assertTrue(
        "Fill dropped at index $i: ${emitted[i - 1].fraction} -> ${emitted[i].fraction}",
        emitted[i].fraction >= emitted[i - 1].fraction - 1e-6f,
      )
    }
  }

  private fun item(title: String, reason: String?) = MediaItem(
    id = "movie_1",
    title = title,
    kind = "movie",
    year = "2023",
    genre = "Drama",
    dur = "",
    backdropPath = "/b.jpg",
    line = "",
    logoPath = null,
    link = "",
    homeReason = reason,
  )
}
