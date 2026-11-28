package app.frame.launcher.ui.components

import app.frame.launcher.ui.trailer.TrailerExitRules
import app.frame.launcher.data.model.MediaCreditPerson
import app.frame.launcher.data.model.MediaItem
import app.frame.launcher.domain.rules.ContentMenuAction
import app.frame.launcher.domain.rules.ContentMenuLabels
import app.frame.launcher.domain.rules.ContentMenuRules
import app.frame.launcher.domain.rules.CreditsLineFitter
import app.frame.launcher.domain.rules.LiveDataRules
import app.frame.launcher.domain.rules.WatchedSequenceTracker
import app.frame.launcher.ui.theme.FrameColors
import app.frame.launcher.ui.theme.FrameMotion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ComponentClassesAndSection814Test {

  private fun labels() = ContentMenuLabels(
    trailer = "Trailer",
    watchlistAdd = "Add to watchlist",
    watchlistRemove = "Remove from watchlist",
    markWatched = "Mark as watched",
    episodeWatched = { s, e -> "S$s · E$e watched" },
    wholeSeriesWatched = "I watched the whole series",
    castAndCrew = "Cast and crew",
  )

  private fun sampleMovie(
    id: String = "movie_1",
    tmdbId: Int? = 101,
    trailerKey: String? = "abc",
    directors: List<MediaCreditPerson> = listOf(MediaCreditPerson(1, "Nuri Bilge Ceylan", "/d.jpg")),
    cast: List<MediaCreditPerson> = listOf(MediaCreditPerson(2, "Haluk Bilginer", "/c1.jpg")),
  ) = MediaItem(
    id = id,
    title = "Winter Sleep",
    kind = LiveDataRules.KIND_MOVIE,
    year = "2014",
    genre = "Drama",
    dur = "196 min",
    backdropPath = "/bg.jpg",
    line = "A retired actor runs a small hotel in Anatolia.",
    logoPath = null,
    link = "",
    tmdbId = tmdbId,
    mediaType = "movie",
    trailerKey = trailerKey,
    originalLanguage = "tr",
    directors = directors,
    cast = cast,
  )

  private fun sampleSeries(
    id: String = "tv_1",
    tmdbId: Int? = 202,
    trailerKey: String? = "xyz",
    nextSeason: Int? = 2,
    nextEpisode: Int? = 5,
  ) = MediaItem(
    id = id,
    title = "Severance",
    kind = LiveDataRules.KIND_SERIES,
    year = "2022",
    genre = "Thriller",
    dur = "2 seasons",
    backdropPath = "/bg2.jpg",
    line = "Work and personal memories are surgically divided.",
    logoPath = null,
    link = "",
    tmdbId = tmdbId,
    mediaType = "tv",
    trailerKey = trailerKey,
    nextSeason = nextSeason,
    nextEpisode = nextEpisode,
    originalLanguage = "en",
    directors = listOf(MediaCreditPerson(10, "Dan Erickson", null)),
    cast = listOf(
      MediaCreditPerson(11, "Adam Scott", "/a.jpg"),
      MediaCreditPerson(12, "Britt Lower", "/b.jpg"),
    ),
  )

  @Test
  fun canonicalClassTokensMatchDesignSystem815() {
    assertEquals(16f, CornerSize.L.armPx, 0.01f)
    assertEquals(9f, CornerSize.L.travelPx, 0.01f)
    assertEquals(750, CornerSize.L.durationMs)

    assertEquals(12f, CornerSize.M.armPx, 0.01f)
    assertEquals(7f, CornerSize.M.travelPx, 0.01f)
    assertEquals(550, CornerSize.M.durationMs)

    assertEquals(10f, CornerSize.S.armPx, 0.01f)
    assertEquals(6f, CornerSize.S.travelPx, 0.01f)
    assertEquals(500, CornerSize.S.durationMs)

    assertEquals(12f, FocusScale.CARD_GROW_PX, 0.01f)
    assertEquals(1f + 12f / 320f, FocusScale.forCard(320f), 0.0001f)
    assertEquals(1f + 12f / 300f, FocusScale.forCard(300f), 0.0001f)
    assertEquals(1f + 12f / 176f, FocusScale.forCard(176f), 0.0001f)
    assertEquals(1.12f, FocusScale.TEXT_ITEM, 0.0001f)

    assertEquals(450, FrameMotion.DEVELOP_FOCUS_MS)
    assertEquals(500, FrameMotion.OVERLAY_IN_MS)
    assertEquals(350, FrameMotion.OVERLAY_OUT_MS)
    assertEquals(250, FrameMotion.HOLD_EMPTY_MS)
    assertEquals(300, FrameMotion.NOTICE_FADE_MS)
    assertEquals(400, FrameMotion.NOTICE_RISE_MS)
    assertEquals(2400L, FrameMotion.NOTICE_INFO_MS)
    assertEquals(5000L, FrameMotion.NOTICE_UNDO_MS)
    assertEquals(0.55f, FrameColors.MENU_OWNER_DIM_ALPHA, 0.0001f)
    assertEquals(FrameColors.Ink35.alpha, FrameColors.InkDisabled.alpha, 0.0001f)
    assertEquals(0.35f, FrameColors.InkDisabled.alpha, 0.005f)
    assertEquals(1f, FrameColors.Ink100.alpha, 0.0001f)
    assertEquals(0.85f, FrameColors.NoticePlate.alpha, 0.005f)
  }

  @Test
  fun frameMenuWidthUsesLongestOptionWith320PxFloor() {
    assertEquals(320f, computeMenuWidthPx(listOf(80f, 120f)), 0.01f)
    // Widest 310 px + 78 px chrome = 388 px
    assertEquals(388f, computeMenuWidthPx(listOf(150f, 310f, 220f)), 0.01f)
  }

  @Test
  fun frameMenuPlacementFlipsAboveAndBelowUsingMeasuredHeight() {
    val actionBtnAnchor = MenuAnchorRect(leftPx = 120f, topPx = 712f, rightPx = 360f, bottomPx = 780f)

    // Short menu (180 px): 780 + 22 + 180 = 982 <= 1026 -> stays below, left aligned with dx = -14
    val shortBelow = computeMenuPlacement(
      anchor = actionBtnAnchor,
      menuWidthPx = 320f,
      menuHeightPx = 180f,
      preferredSide = MenuPreferredSide.BELOW,
      centerHorizontally = false,
    )
    assertFalse(shortBelow.flipped)
    assertEquals(106f, shortBelow.leftPx, 0.01f)
    assertEquals(802f, shortBelow.topPx, 0.01f)

    // Tall menu (300 px): 780 + 22 + 300 = 1102 > 1026 -> flips ABOVE anchor: 712 - 22 - 300 = 390
    val tallFlipped = computeMenuPlacement(
      anchor = actionBtnAnchor,
      menuWidthPx = 420f,
      menuHeightPx = 300f,
      preferredSide = MenuPreferredSide.BELOW,
      centerHorizontally = false,
    )
    assertTrue(tallFlipped.flipped)
    assertEquals(106f, tallFlipped.leftPx, 0.01f)
    assertEquals(390f, tallFlipped.topPx, 0.01f)

    // Above preference with tight top flips BELOW
    val topTight = computeMenuPlacement(
      anchor = MenuAnchorRect(leftPx = 800f, topPx = 140f, rightPx = 920f, bottomPx = 220f),
      menuWidthPx = 320f,
      menuHeightPx = 200f,
      preferredSide = MenuPreferredSide.ABOVE,
      centerHorizontally = true,
    )
    assertTrue(topTight.flipped)
    assertEquals(700f, topTight.leftPx, 0.01f)
    assertEquals(242f, topTight.topPx, 0.01f)
  }

  @Test
  fun holdIndicatorStaysFullWhileActionContinuesAndEmptiesOnEnd() {
    val hold = HoldIndicatorStateMachine()
    assertFalse(hold.isHoldActive)

    // Short press & early release
    hold.onPressStart(canLongPress = true)
    assertTrue(hold.isHoldActive)
    assertTrue("Early release should trigger short press", hold.onPressRelease())
    assertFalse(hold.isHoldActive)

    // Long press reaching threshold where menu opens (action continues)
    hold.onPressStart(canLongPress = true)
    hold.onThresholdReached(actionContinues = true)
    assertTrue("Hold line stays full while menu is open", hold.isHoldActive)
    assertFalse("Release after threshold does not trigger short press", hold.onPressRelease())
    assertTrue("Hold line stays full until menu explicitly closes", hold.isHoldActive)

    hold.onActionEnded()
    assertFalse("Hold line empties when menu closes", hold.isHoldActive)
  }

  @Test
  fun creditsLineFitterDropsCastFromEndAndRespectsLanguageCasing() {
    val shortNames = CreditsLineFitter.fitWithMeasurer(
      crewLabel = "YÖNETMEN",
      crewNames = listOf(
        CreditsLineFitter.uppercasePersonName("İsmail Güneş", "tr"),
      ),
      castLabel = "OYUNCULAR",
      castNames = listOf(
        CreditsLineFitter.uppercasePersonName("Haluk Bilginer", "en"),
        CreditsLineFitter.uppercasePersonName("Melisa Sözen", "en"),
        CreditsLineFitter.uppercasePersonName("Demet Akbağ", "en"),
      ),
      fits = { it.toPlainString().length <= 68 },
    )
    assertNotNull(shortNames)
    assertEquals("İSMAİL GÜNEŞ", shortNames!!.crewNames)
    // En uppercase preserves dotted i as ascii I
    assertEquals("HALUK BILGINER, MELISA SÖZEN", shortNames.castNames)
    assertTrue(shortNames.toPlainString().length <= 68)
    assertFalse("Must drop cast members whole from end", shortNames.castNames.orEmpty().contains("DEMET"))

    // When even 1 cast name overflows, drops cast section completely and keeps crew
    val crewOnly = CreditsLineFitter.fitWithMeasurer(
      crewLabel = "DIRECTORS",
      crewNames = listOf("JOEL COEN", "ETHAN COEN"),
      castLabel = "CAST",
      castNames = listOf("FRANCES MCDORMAND", "WILLIAM H. MACY"),
      fits = { it.toPlainString().length <= 36 },
    )
    assertNotNull(crewOnly)
    assertEquals("DIRECTORS", crewOnly!!.crewLabel)
    assertEquals("JOEL COEN, ETHAN COEN", crewOnly.crewNames)
    assertNull(crewOnly.castLabel)
    assertNull(crewOnly.castNames)
  }

  @Test
  fun contentMenuOptionsReflectTraktAndMediaTypeAndAvailability() {
    val film = sampleMovie()
    val filmConnectedNotWl = ContentMenuRules.buildOptions(
      item = film,
      traktConnected = true,
      isWatchlisted = false,
      nextSeason = 1,
      nextEpisode = 1,
      labels = labels(),
    )
    assertEquals(
      listOf(
        ContentMenuAction.WATCHLIST_ADD,
        ContentMenuAction.MARK_WATCHED,
        ContentMenuAction.CAST_CREW,
        ContentMenuAction.TRAILER,
      ),
      filmConnectedNotWl.map { it.action },
    )

    val seriesConnectedWl = ContentMenuRules.buildOptions(
      item = sampleSeries(nextSeason = 3, nextEpisode = 4),
      traktConnected = true,
      isWatchlisted = true,
      nextSeason = 3,
      nextEpisode = 4,
      labels = labels(),
    )
    assertEquals(
      listOf(
        ContentMenuAction.WATCHLIST_REMOVE,
        ContentMenuAction.EPISODE_WATCHED,
        ContentMenuAction.WHOLE_SERIES_WATCHED,
        ContentMenuAction.CAST_CREW,
        ContentMenuAction.TRAILER,
      ),
      seriesConnectedWl.map { it.action },
    )
    assertEquals("S3 · E4 watched", seriesConnectedWl[1].label)

    // Without Trakt, trailer, or credits -> empty list; with only credits -> only CAST_CREW
    val filmNoTraktNoTrailer = sampleMovie(trailerKey = null)
    val offlineOptions = ContentMenuRules.buildOptions(
      item = filmNoTraktNoTrailer,
      traktConnected = false,
      isWatchlisted = false,
      nextSeason = 1,
      nextEpisode = 1,
      labels = labels(),
    )
    assertEquals(listOf(ContentMenuAction.CAST_CREW), offlineOptions.map { it.action })

    val liveItem = sampleMovie().copy(kind = LiveDataRules.KIND_LIVE)
    assertTrue(ContentMenuRules.buildOptions(liveItem, true, true, 1, 1, labels()).isEmpty())
  }

  @Test
  fun trailerIsLastOptionAndFirstOptionStaysFocusedOnOpen() {
    val options = ContentMenuRules.buildOptions(sampleMovie(), true, false, 1, 1, labels())
    assertEquals(ContentMenuAction.TRAILER, options.last().action)
    assertEquals(ContentMenuAction.WATCHLIST_ADD, options.first().action)
    val trailerOnly = ContentMenuRules.buildOptions(sampleMovie().copy(directors = emptyList(), cast = emptyList()), false, false, 1, 1, labels())
    assertEquals(listOf(ContentMenuAction.TRAILER), trailerOnly.map { it.action })
  }

  @Test
  fun trailerEndRunsCinemaExitOnlyOnHomeWithAFrame() {
    assertTrue(TrailerExitRules.runsCinemaExit(fromSearch = false, hasReelItems = true, hasCurrentItem = true))
    assertEquals(false, TrailerExitRules.runsCinemaExit(fromSearch = true, hasReelItems = true, hasCurrentItem = true))
    assertEquals(false, TrailerExitRules.runsCinemaExit(fromSearch = false, hasReelItems = false, hasCurrentItem = true))
    assertEquals(false, TrailerExitRules.runsCinemaExit(fromSearch = false, hasReelItems = true, hasCurrentItem = false))
    assertEquals(
      listOf("still", "mutePause", "snapCinema", "dropOverlay", "exitCinema", "destroyWebView"),
      TrailerExitRules.SEQUENCE,
    )
  }

  @Test
  fun watchedSequenceTrackerStaysUntilLeftThenDropsAndRestoresAtExactPosition() {
    val tracker = WatchedSequenceTracker()
    val home = mutableListOf("a", "b", "c", "d")
    val channels = linkedMapOf(
      "netflix" to mutableListOf("x", "b", "z"),
      "prime" to mutableListOf("p1", "p2"),
    )

    // Marking "b" at index 1 keeps it on screen
    tracker.markPending("b")
    assertEquals("b", tracker.pendingItemId)

    // Trying to flush while still on "b" does nothing
    val stayIdx = tracker.flushIfLeft("b", home, 1, channels, "netflix", 1)
    assertEquals(1 to 1, stayIdx)
    assertEquals(listOf("a", "b", "c", "d"), home)

    // Stepping right to "c" (homeIndex=2) drops "b" and shifts homeIndex from 2 back to 1
    val afterMoveRight = tracker.flushIfLeft("c", home, 2, channels, "netflix", 1)
    assertEquals(listOf("a", "c", "d"), home)
    assertEquals(listOf("x", "z"), channels["netflix"])
    assertEquals(1 to 1, afterMoveRight)
    assertEquals("c", home[afterMoveRight.first])

    // Undo restores "b" at exact index 1 in home and exact index 1 in netflix, adjusting active homeIndex back to 2 ("c")
    val afterUndo = tracker.undo("b", home, afterMoveRight.first, channels, "netflix", afterMoveRight.second)
    assertEquals(listOf("a", "b", "c", "d"), home)
    assertEquals(listOf("x", "b", "z"), channels["netflix"])
    assertEquals(2 to 2, afterUndo)
    assertEquals("c", home[afterUndo.first])
  }

  @Test
  fun castPanelPeopleCapsCastAtFiveAndPreservesMissingPhotosAsNull() {
    val manyCast = (1..9).map { idx ->
      MediaCreditPerson(
        id = 100 + idx,
        name = "Actor $idx",
        profilePath = if (idx == 2) null else "/p$idx.jpg",
      )
    }
    val item = sampleMovie(cast = manyCast)
    val people = buildCastPanelPeople(
      item = item,
      directorRole = "Director",
      creatorRole = "Created by",
      castRole = "Cast",
    )
    // 1 director + 5 cast = 6 (§8.14 / §11.9)
    assertEquals(6, people.size)
    assertEquals("Director", people[0].roleLabel)
    assertEquals("Nuri Bilge Ceylan", people[0].name)
    assertEquals("Cast", people[1].roleLabel)
    assertNull("Missing profilePath must remain null without placeholder", people[2].profilePath)
    assertEquals("Actor 5", people.last().name)
  }
}
