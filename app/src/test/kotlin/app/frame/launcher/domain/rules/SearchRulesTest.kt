package app.frame.launcher.domain.rules

import app.frame.launcher.data.model.MediaItem
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchRulesTest {

  private fun movie(
    id: String,
    title: String,
    tmdbId: Int? = null,
    alsoAppIds: List<String> = emptyList(),
  ): MediaItem = MediaItem(
    id = id,
    title = title,
    kind = LiveDataRules.KIND_MOVIE,
    year = "2024",
    genre = "Drama",
    dur = "2h",
    backdropPath = "/b.jpg",
    line = "Synopsis",
    logoPath = null,
    link = "https://example.com/$id",
    primaryAppId = alsoAppIds.firstOrNull(),
    alsoAppIds = alsoAppIds,
    tmdbId = tmdbId,
    mediaType = "movie",
  )

  private fun person(
    id: Int,
    name: String,
    department: String = "Acting",
  ): MediaItem = MediaItem(
    id = "person_$id",
    title = name,
    kind = LiveDataRules.KIND_PERSON,
    year = "",
    genre = "",
    dur = "",
    backdropPath = "",
    line = department,
    logoPath = null,
    link = "https://www.themoviedb.org/person/$id",
    tmdbId = id,
    mediaType = "person",
    ownImageUrl = "/p$id.jpg",
  )

  @Test
  fun `turkish folding matches ascii query to turkish title`() {
    val tr = Locale.forLanguageTag("tr-TR")
    assertEquals("ask zamani", SearchRules.foldSearchText("Aşk Zamanı", tr))
    assertEquals(0, SearchRules.matchRank("Aşk Zamanı", "ask", tr))
    assertEquals(1, SearchRules.matchRank("Bir Aşk Hikayesi", "ask", tr))
    assertEquals(2, SearchRules.matchRank("Karışık", "ris", tr))
  }

  @Test
  fun `merge deduplicates by mediaType and tmdbId keeping local item`() {
    val local = movie(id = "local_dune", title = "Dune", tmdbId = 438631, alsoAppIds = listOf("netflix"))
    val tmdbDup = movie(id = "movie_438631", title = "Dune", tmdbId = 438631, alsoAppIds = emptyList())
    val tmdbOther = movie(id = "movie_693134", title = "Dune: Part Two", tmdbId = 693134, alsoAppIds = listOf("prime"))

    val merged = SearchRules.mergeAndOrder(
      localMatches = listOf(local),
      tmdbEntries = listOf(
        SearchRules.TmdbSearchEntry(tmdbDup, popularity = 50.0, tmdbOrder = 0),
        SearchRules.TmdbSearchEntry(tmdbOther, popularity = 80.0, tmdbOrder = 1),
      ),
      query = "dune",
      locale = Locale.US,
      installedDockAppIds = setOf("netflix"),
      allDockAppIds = setOf("netflix", "prime"),
    )

    assertEquals(listOf("local_dune", "movie_693134"), merged.items.map { it.id })
    assertEquals(1, merged.inAppsCount)
    assertEquals(1, merged.dividerIndex)
    assertEquals(setOf("movie_693134"), merged.notInAppsIds)
  }

  @Test
  fun `orders in your apps then other dock platforms then no platform with match rank inside each group`() {
    val inAppsAnywhere = movie("m1", "Superbatman", tmdbId = 1, alsoAppIds = listOf("netflix"))
    val inAppsTitleStart = movie("m2", "Batman", tmdbId = 2, alsoAppIds = listOf("netflix"))
    val inAppsWordStart = movie("m3", "Lego Batman", tmdbId = 3, alsoAppIds = listOf("netflix"))
    val otherPlatform = movie("m4", "Batman Forever", tmdbId = 4, alsoAppIds = listOf("hbo"))
    val noPlatform = movie("m5", "Batman Returns", tmdbId = 5, alsoAppIds = emptyList())

    val merged = SearchRules.mergeAndOrder(
      localMatches = listOf(inAppsAnywhere, inAppsWordStart, inAppsTitleStart),
      tmdbEntries = listOf(
        SearchRules.TmdbSearchEntry(noPlatform, popularity = 40.0, tmdbOrder = 0),
        SearchRules.TmdbSearchEntry(otherPlatform, popularity = 30.0, tmdbOrder = 1),
      ),
      query = "batman",
      locale = Locale.US,
      installedDockAppIds = setOf("netflix"),
      allDockAppIds = setOf("netflix", "hbo"),
    )

    assertEquals(listOf("m2", "m3", "m1", "m4", "m5"), merged.items.map { it.id })
    assertEquals(3, merged.inAppsCount)
    assertEquals(3, merged.dividerIndex)
    assertEquals(setOf("m4", "m5"), merged.notInAppsIds)
  }

  @Test
  fun `top high popularity person is promoted first while lower popularity people rank by popularity`() {
    val nolan = person(525, "Christopher Nolan", "Directing")
    val otherPerson = person(999, "Nolan North", "Acting")
    val inAppsMovie = movie("m1", "Nolan Documentary", tmdbId = 10, alsoAppIds = listOf("netflix"))

    val merged = SearchRules.mergeAndOrder(
      localMatches = listOf(inAppsMovie),
      tmdbEntries = listOf(
        SearchRules.TmdbSearchEntry(nolan, popularity = 25.0, tmdbOrder = 0),
        SearchRules.TmdbSearchEntry(otherPerson, popularity = 8.0, tmdbOrder = 1),
      ),
      query = "nolan",
      locale = Locale.US,
      installedDockAppIds = setOf("netflix"),
      allDockAppIds = setOf("netflix"),
    )

    assertEquals(listOf("person_525", "m1", "person_999"), merged.items.map { it.id })
    assertEquals(1, merged.inAppsCount)
    assertEquals(2, merged.dividerIndex)
    assertFalse("person_525" in merged.notInAppsIds)
  }

  @Test
  fun `scoped search keeps only matching app titles and excludes people`() {
    val localNetflix = movie("m1", "Dune", tmdbId = 1, alsoAppIds = listOf("netflix"))
    val tmdbNetflix = movie("m2", "Dune: Part Two", tmdbId = 2, alsoAppIds = listOf("netflix"))
    val tmdbPrime = movie("m3", "Dune 1984", tmdbId = 3, alsoAppIds = listOf("prime"))
    val actor = person(500, "Timothee Chalamet", "Acting")

    val merged = SearchRules.mergeAndOrder(
      localMatches = listOf(localNetflix),
      tmdbEntries = listOf(
        SearchRules.TmdbSearchEntry(actor, popularity = 40.0, tmdbOrder = 0),
        SearchRules.TmdbSearchEntry(tmdbPrime, popularity = 30.0, tmdbOrder = 1),
        SearchRules.TmdbSearchEntry(tmdbNetflix, popularity = 50.0, tmdbOrder = 2),
      ),
      query = "dune",
      locale = Locale.US,
      installedDockAppIds = setOf("netflix", "prime"),
      allDockAppIds = setOf("netflix", "prime"),
      scopedAppId = "netflix",
    )

    assertEquals(listOf("m1", "m2"), merged.items.map { it.id })
    assertTrue(merged.notInAppsIds.isEmpty())
  }

  @Test
  fun `minimum tmdb query length requires at least 2 folded trimmed characters`() {
    val tr = Locale.forLanguageTag("tr-TR")
    assertFalse(SearchRules.isTmdbQueryEligible("", tr))
    assertFalse(SearchRules.isTmdbQueryEligible(" ", tr))
    assertFalse(SearchRules.isTmdbQueryEligible("a", tr))
    assertFalse(SearchRules.isTmdbQueryEligible(" ş ", tr))
    assertTrue(SearchRules.isTmdbQueryEligible("ab", tr))
    assertTrue(SearchRules.isTmdbQueryEligible("aş", tr))
  }

  @Test
  fun `typing pause derives from input resume delay`() {
    assertEquals(LiveDataRules.INPUT_RESUME_DELAY_MS / 2, SearchRules.SEARCH_TYPING_PAUSE_MS)
    assertEquals(750L, SearchRules.SEARCH_TYPING_PAUSE_MS)
  }

  @Test
  fun `deleting never asks tmdb and typing pauses before fetch`() {
    val tr = Locale.forLanguageTag("tr-TR")
    assertEquals(
      SearchRules.TextSearchAction.TOO_SHORT,
      SearchRules.decideTextSearchAction("du", "d", tr, hasCachedResult = true),
    )
    assertEquals(
      SearchRules.TextSearchAction.UNCHANGED,
      SearchRules.decideTextSearchAction("dune", "dune ", tr, hasCachedResult = false),
    )
    assertEquals(
      SearchRules.TextSearchAction.USE_CACHE,
      SearchRules.decideTextSearchAction("dune", "dun", tr, hasCachedResult = true),
    )
    assertEquals(
      SearchRules.TextSearchAction.FILTER_LOCAL_DELETE,
      SearchRules.decideTextSearchAction("dune", "dun", tr, hasCachedResult = false),
    )
    assertEquals(
      SearchRules.TextSearchAction.FETCH_AFTER_PAUSE,
      SearchRules.decideTextSearchAction("dun", "dune", tr, hasCachedResult = false),
    )
    assertTrue(SearchRules.isDeletingQuery("Aşk", "as", tr))
    assertFalse(SearchRules.isDeletingQuery("as", "ask", tr))
  }

  @Test
  fun `filterTmdbEntriesForQuery filters locally with folded matching`() {
    val tr = Locale.forLanguageTag("tr-TR")
    val entries = listOf(
      SearchRules.TmdbSearchEntry(movie("m1", "Aşk Zamanı", tmdbId = 1)),
      SearchRules.TmdbSearchEntry(movie("m2", "Dune", tmdbId = 2)),
    )
    val filtered = SearchRules.filterTmdbEntriesForQuery(entries, "as", tr)
    assertEquals(listOf("m1"), filtered.map { it.item.id })
    assertTrue(SearchRules.filterTmdbEntriesForQuery(entries, "a", tr).isEmpty())
  }
}
