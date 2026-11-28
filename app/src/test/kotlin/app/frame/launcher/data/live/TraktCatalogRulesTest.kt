package app.frame.launcher.data.live

import app.frame.launcher.data.ProviderMapRepository
import app.frame.launcher.data.model.ProviderMapEntry
import app.frame.launcher.data.tmdb.TmdbClient
import app.frame.launcher.data.tmdb.TmdbCountryWatchProviders
import app.frame.launcher.data.tmdb.TmdbDetailResponse
import app.frame.launcher.data.tmdb.TmdbDiscoverItem
import app.frame.launcher.data.tmdb.TmdbDiscoverResponse
import app.frame.launcher.data.tmdb.TmdbGenreDto
import app.frame.launcher.data.tmdb.TmdbImageAsset
import app.frame.launcher.data.tmdb.TmdbImagesDto
import app.frame.launcher.data.tmdb.TmdbProviderRef
import app.frame.launcher.data.tmdb.TmdbWatchProviderListItem
import app.frame.launcher.data.tmdb.TmdbWatchProvidersListResponse
import app.frame.launcher.data.tmdb.TmdbWatchProvidersSection
import app.frame.launcher.data.trakt.TraktPlaybackEntry
import app.frame.launcher.data.trakt.TraktRatingEntry
import app.frame.launcher.data.trakt.TraktRecommendationEntry
import app.frame.launcher.data.trakt.TraktShowProgressEntry
import app.frame.launcher.data.trakt.TraktUserData
import app.frame.launcher.data.trakt.TraktWatchedMovieEntry
import app.frame.launcher.data.trakt.TraktWatchedShowEntry
import app.frame.launcher.data.tv.TvProgramRecord
import app.frame.launcher.data.tv.TvReadResult
import app.frame.launcher.domain.rules.LiveDataRules
import app.frame.launcher.ui.stage.ClearLogoManager
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngineBase
import io.ktor.client.engine.HttpClientEngineConfig
import io.ktor.client.engine.callContext
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpProtocolVersion
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.util.date.GMTDate
import io.ktor.utils.io.ByteReadChannel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.time.Instant
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.ceil

class TraktCatalogRulesTest {

  private fun wnRecord(
    title: String,
    appId: String = "netflix",
    pkg: String = "com.netflix.ninja",
    engagementMs: Long,
    durationMs: Long = 6_000_000L,
    posMs: Long = 1_500_000L,
    rowId: Long = 1L,
  ) = TvProgramRecord(
    rowId = rowId,
    packageName = pkg,
    appId = appId,
    title = title,
    description = "",
    imageUrl = null,
    imageAspectRatio = null,
    intentUri = "app://$pkg/$rowId",
    programType = 0,
    releaseDate = "2024",
    genre = "Drama",
    durationMillis = durationMs,
    lastPlaybackPositionMillis = posMs,
    lastEngagementTimeUtcMillis = engagementMs,
    live = false,
    isWatchNext = true,
  )

  @Test
  fun localShareRuleIs20Percent() {
    assertEquals(0.20, LiveDataRules.MIN_LOCAL_ORIGIN_SHARE, 1e-9)
    assertEquals(4, ceil(LiveDataRules.NOW_TARGET_COUNT * LiveDataRules.MIN_LOCAL_ORIGIN_SHARE).toInt())
  }

  @Test
  fun episodeCodeStringResourcesExistInEnglishAndTurkish() {
    val resCandidates = listOf(File("src/main/res"), File("app/src/main/res"))
    val resDir = resCandidates.first { it.isDirectory }
    fun readString(file: File, name: String): String {
      val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
      val nodes = doc.documentElement.getElementsByTagName("string")
      for (i in 0 until nodes.length) {
        val el = nodes.item(i) as org.w3c.dom.Element
        if (el.getAttribute("name") == name) return el.textContent
      }
      error("Missing $name in $file")
    }
    val enEp = readString(File(resDir, "values/strings.xml"), "episode_code")
    val trEp = readString(File(resDir, "values-tr/strings.xml"), "episode_code")
    assertEquals("S2 · E3", String.format(Locale.US, enEp, 2, 3))
    assertEquals("S2 · B3", String.format(Locale.forLanguageTag("tr-TR"), trEp, 2, 3))

    assertEquals("Suggested", readString(File(resDir, "values/strings.xml"), "eyebrow_suggested"))
    assertEquals("Öneri", readString(File(resDir, "values-tr/strings.xml"), "eyebrow_suggested"))
  }

  @Test
  fun continueMergePicksMostRecentAndShowsNextEpisodeAndRespects60DayWindow() {
    val nowMs = Instant.parse("2026-11-16T12:00:00Z").toEpochMilli()
    val wnNewerMs = Instant.parse("2026-11-16T10:00:00Z").toEpochMilli()
    val traktOlderIso = "2026-11-15T10:00:00.000Z"
    val wnOlderMs = Instant.parse("2026-11-14T10:00:00Z").toEpochMilli()
    val traktNewerIso = "2026-11-16T11:00:00.000Z"
    val oldShowIso = "2026-08-01T10:00:00.000Z" // > 60 days

    val watchNext = listOf(
      LiveCatalogBuilder.MatchedTvRecord(wnRecord("Film A", engagementMs = wnNewerMs, rowId = 1), "movie", 101),
      LiveCatalogBuilder.MatchedTvRecord(wnRecord("Show B", engagementMs = wnOlderMs, rowId = 2), "tv", 202),
    )
    val playback = listOf(
      // Older than Watch Next for Film A -> Watch Next wins
      TraktPlaybackEntry("movie", 101, "Film A", progressPercent = 80.0, pausedAt = traktOlderIso),
      // Trakt-only paused episode
      TraktPlaybackEntry("tv", 303, "Show C", progressPercent = 55.0, pausedAt = "2026-11-16T09:00:00.000Z", season = 1, episode = 4),
    )
    val showProgress = mapOf(
      // Newer than Watch Next for Show B -> Trakt next_episode wins (S2 E3), clears stale WN progress
      202 to TraktShowProgressEntry(20, 202, aired = 20, completed = 12, lastWatchedAt = traktNewerIso, nextSeason = 2, nextEpisode = 3),
      // All aired episodes watched -> must NOT enter Continue watching
      404 to TraktShowProgressEntry(40, 404, aired = 10, completed = 10, lastWatchedAt = traktNewerIso, nextSeason = null, nextEpisode = null),
      // Outside 60-day window -> must NOT enter Continue watching
      505 to TraktShowProgressEntry(50, 505, aired = 10, completed = 3, lastWatchedAt = oldShowIso, nextSeason = 1, nextEpisode = 4),
    )

    val merged = LiveCatalogBuilder.mergeContinueCandidates(
      watchNext = watchNext,
      traktPlayback = playback,
      traktShowProgress = showProgress,
      nowMs = nowMs,
    )

    // Expect 3 items ordered by recency: Show B (11:00) -> Film A (10:00) -> Show C (09:00)
    assertEquals(listOf("tv:202", "movie:101", "tv:303"), merged.map { it.key })

    // Show B: Trakt next_episode won over older Watch Next
    assertTrue(merged[0].hasProgressOverride)
    assertNull(merged[0].progressOverride)
    assertEquals(2, merged[0].nextSeason)
    assertEquals(3, merged[0].nextEpisode)

    // Film A: Watch Next won over older Trakt playback
    assertFalse(merged[1].hasProgressOverride)

    // Show C: Trakt playback progress & episode
    assertTrue(merged[2].hasProgressOverride)
    assertEquals(0.55f, merged[2].progressOverride!!, 0.001f)
    assertEquals(1, merged[2].nextSeason)
    assertEquals(4, merged[2].nextEpisode)
  }

  @Test
  fun alreadyWatchedKeysCoverMoviesAndShowsOnlyWhenTraktConnected() {
    val disconnected = LiveCatalogBuilder.buildAlreadyWatchedKeys(
      TraktUserData(
        connected = false,
        watchedMovies = listOf(TraktWatchedMovieEntry(101)),
        watchedShows = listOf(TraktWatchedShowEntry(1, 202)),
      ),
    )
    assertTrue(disconnected.isEmpty())

    val connected = LiveCatalogBuilder.buildAlreadyWatchedKeys(
      TraktUserData(
        connected = true,
        watchedMovies = listOf(TraktWatchedMovieEntry(101)),
        watchedShows = listOf(TraktWatchedShowEntry(1, 202)),
      ),
    )
    assertEquals(setOf("movie:101", "tv:202"), connected)
  }

  @Test
  fun fullCatalogBuildEnforcesWatchedExclusionSuggestedCap4AndLocalShare20Percent() = runBlocking {
    val dir = Files.createTempDirectory("live-builder-test").toFile()
    try {
      val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
      val nowMs = Instant.parse("2026-11-16T12:00:00Z").toEpochMilli()

      val providers = listOf(
        ProviderMapEntry("netflix", "com.netflix.ninja", name = "Netflix", tmdbProviderIds = listOf(8), logoPath = "/logo.png"),
        ProviderMapEntry("prime", "com.amazon.amazonvideo.livingroom", name = "Prime Video", tmdbProviderIds = listOf(119), logoPath = "/logo.png"),
        ProviderMapEntry("tabii", "com.trt.tabii.android", name = "tabii", tmdbProviderIds = listOf(2235), logoPath = "/logo.png"),
      )
      val providerRepo = ProviderMapRepository(providers)

      // Build synthetic catalog items:
      // - movie 101: already watched on Trakt (appears in Netflix New/Pop & Trending -> MUST BE EXCLUDED everywhere)
      // - tv 202: Trakt watched show with next_episode S2 E3 (appears in Prime Pop -> MUST BE EXCLUDED from Pop/New/Suggested, enters ONLY Continue watching)
      // - movies 301..315: Netflix/Prime intl items
      // - movies 401..406: Local TR items on tabii/netflix
      // - movies 501..506: Trakt recommendations available on Netflix/Prime
      fun discItem(id: Int, mt: String = "movie", pop: Double = 100.0 - id % 50, origin: List<String> = listOf("US")) =
        TmdbDiscoverItem(
          id = id,
          mediaType = mt,
          title = "Title $id",
          name = "Title $id",
          originalLanguage = if ("TR" in origin) "tr" else "en",
          releaseDate = "2026-11-01",
          firstAirDate = if (mt == "tv") "2026-11-01" else null,
          genreIds = listOf(18),
          voteCount = 500,
          popularity = pop,
          originCountry = origin,
        )

      val netflixItems = listOf(discItem(101, pop = 999.0)) + (301..310).map { discItem(it, pop = 200.0 - (it - 300)) }
      val primeItems = listOf(discItem(202, mt = "tv", pop = 998.0)) + (311..320).map { discItem(it, pop = 190.0 - (it - 310)) }
      val tabiiItems = (401..408).map { discItem(it, pop = 150.0 - (it - 400), origin = listOf("TR")) }

      val engine = object : HttpClientEngineBase("fake-tmdb") {
        override val dispatcher: CoroutineDispatcher = Dispatchers.Unconfined
        override val config: HttpClientEngineConfig = HttpClientEngineConfig()

        @OptIn(io.ktor.utils.io.InternalAPI::class)
        override suspend fun execute(data: HttpRequestData): HttpResponseData {
          val path = data.url.encodedPath
          val q = data.url.parameters
          val body = when {
            path == "/3/watch/providers/movie" || path == "/3/watch/providers/tv" -> {
              json.encodeToString(
                TmdbWatchProvidersListResponse(
                  listOf(
                    TmdbWatchProviderListItem(8, "Netflix", displayPriority = 1),
                    TmdbWatchProviderListItem(119, "Prime Video", displayPriority = 2),
                    TmdbWatchProviderListItem(2235, "tabii", displayPriority = 3),
                  ),
                ),
              )
            }
            path == "/3/discover/movie" -> {
              val wp = q["with_watch_providers"].orEmpty()
              val results = when {
                wp == "8" -> netflixItems
                wp == "119" -> primeItems.filter { it.mediaType == "movie" }
                wp == "2235" -> tabiiItems
                else -> tabiiItems
              }
              json.encodeToString(TmdbDiscoverResponse(results = results))
            }
            path == "/3/discover/tv" -> {
              val wp = q["with_watch_providers"].orEmpty()
              val results = if (wp == "119") primeItems.filter { it.mediaType == "tv" } else emptyList()
              json.encodeToString(TmdbDiscoverResponse(results = results))
            }
            path == "/3/trending/all/day" -> {
              json.encodeToString(TmdbDiscoverResponse(results = listOf(discItem(101, pop = 999.0), discItem(301), discItem(311), discItem(401, origin = listOf("TR")))))
            }
            path.startsWith("/3/movie/") || path.startsWith("/3/tv/") -> {
              val parts = path.split('/')
              val mt = parts[2]
              val id = parts[3].toInt()
              val isTr = id in 401..410
              val providerId = when {
                id in 401..410 -> 2235
                id in 311..320 || id == 202 -> 119
                else -> 8
              }
              json.encodeToString(
                TmdbDetailResponse(
                  id = id,
                  title = "Title $id",
                  name = "Title $id",
                  originalTitle = "Title $id",
                  originalName = "Title $id",
                  originalLanguage = if (isTr) "tr" else "en",
                  releaseDate = "2026-11-01",
                  firstAirDate = if (mt == "tv") "2026-11-01" else null,
                  runtime = if (mt == "movie") 110 else null,
                  numberOfSeasons = if (mt == "tv") 3 else null,
                  popularity = 100.0,
                  genres = listOf(TmdbGenreDto(18, "Drama")),
                  originCountry = if (isTr) listOf("TR") else listOf("US"),
                  images = TmdbImagesDto(
                    backdrops = listOf(TmdbImageAsset("/bg_$id.jpg", iso6391 = null, aspectRatio = 1.778, width = 1920)),
                  ),
                  watchProviders = TmdbWatchProvidersSection(
                    mapOf("TR" to TmdbCountryWatchProviders(flatrate = listOf(TmdbProviderRef(providerId)))),
                  ),
                ),
              )
            }
            else -> "{}"
          }
          return HttpResponseData(
            statusCode = HttpStatusCode.OK,
            requestTime = GMTDate(),
            headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
            version = HttpProtocolVersion.HTTP_1_1,
            body = ByteReadChannel(body.encodeToByteArray()),
            callContext = callContext(),
          )
        }
      }

      val historyStore = CatalogHistoryStore(dir)
      val tmdbClient = TmdbClient(HttpClient(engine), apiKey = "test-tmdb-key")

      val builder = LiveCatalogBuilder(
        providerMapRepository = providerRepo,
        tmdbClient = tmdbClient,
        clearLogoManager = null,
        historyStore = historyStore,
      )

      val traktData = TraktUserData(
        connected = true,
        watchedMovies = listOf(TraktWatchedMovieEntry(101, "Watched Movie 101", "2026-11-14T10:00:00.000Z")),
        watchedShows = listOf(TraktWatchedShowEntry(20, 202, "Continue Show 202", "2026-11-16T10:00:00.000Z")),
        showProgress = mapOf(
          202 to TraktShowProgressEntry(20, 202, aired = 12, completed = 5, lastWatchedAt = "2026-11-16T10:00:00.000Z", nextSeason = 2, nextEpisode = 3),
        ),
        ratings = listOf(TraktRatingEntry("movie", 401, "Liked Local", rating = 10, ratedAt = "2026-11-15T10:00:00.000Z")),
        recommendations = (501..508).map { TraktRecommendationEntry("movie", it, "Rec $it") },
      )

      val prevLocale = Locale.getDefault()
      Locale.setDefault(Locale.forLanguageTag("tr-TR"))
      try {
        val output = builder.build(
          installedPackages = setOf("com.netflix.ninja", "com.amazon.amazonvideo.livingroom", "com.trt.tabii.android"),
          preferredDockIds = listOf("netflix", "prime", "tabii"),
          hiddenAppIds = emptySet(),
          tvData = TvReadResult(),
          selectedPlatformIds = listOf("netflix", "prime", "tabii"),
          traktData = traktData,
          nowMs = nowMs,
        )

        val catalog = output.catalog
        val itemsById = catalog.items.associateBy { it.id }
        val nowItems = catalog.homeItemIds.mapNotNull { itemsById[it] }

        // 1. Movie 101 (already watched) must not appear in Now OR in any channel
        assertFalse("Watched movie_101 must not enter Now", "movie_101" in catalog.homeItemIds)
        catalog.apps.forEach { app ->
          assertFalse("Watched movie_101 must not enter channel ${app.id}", "movie_101" in app.itemIds)
        }

        // 2. Show 202 (unwatched episodes) enters ONLY Continue watching (S2 · E3), never New/Popular/Suggested
        val show202 = itemsById["tv_202"]!!
        assertEquals(LiveDataRules.REASON_WATCH_NEXT, show202.homeReason)
        assertEquals(2, show202.nextSeason)
        assertEquals(3, show202.nextEpisode)
        assertEquals(1, nowItems.count { it.id == "tv_202" })

        // 3. Suggested count in Now is capped at 4
        val suggestedInNow = nowItems.count { it.homeReason == LiveDataRules.REASON_SUGGESTED }
        assertTrue("Expected <= 4 suggested items in Now, got $suggestedInNow", suggestedInNow in 1..4)
        assertEquals(suggestedInNow, output.suggestedCount)

        // 4. Local share in Now >= 20%
        val localInNow = nowItems.count { it.isLocalOrigin }
        assertTrue(
          "Expected >= 20% local share in Now (${nowItems.size} items), got $localInNow",
          localInNow.toDouble() / nowItems.size.toDouble() >= 0.20,
        )
      } finally {
        Locale.setDefault(prevLocale)
      }
    } finally {
      dir.deleteRecursively()
    }
  }

  @Test
  fun buildFullyWatchedKeysHidesWatchedMoviesAndCompletedShowsButKeepsUnwatchedProgress() {
    val traktData = TraktUserData(
      connected = true,
      watchedMovies = listOf(TraktWatchedMovieEntry(tmdbId = 101, title = "Watched Film")),
      watchedShows = listOf(
        TraktWatchedShowEntry(traktId = 1, tmdbId = 201, title = "Completed Series"),
        TraktWatchedShowEntry(traktId = 2, tmdbId = 202, title = "In Progress Series"),
      ),
      showProgress = mapOf(
        202 to TraktShowProgressEntry(
          traktId = 2,
          tmdbId = 202,
          aired = 10,
          completed = 3,
          nextSeason = 1,
          nextEpisode = 4,
        ),
      ),
    )
    val fullyWatched = LiveCatalogBuilder.buildFullyWatchedKeys(traktData)
    assertTrue("movie:101" in fullyWatched)
    assertTrue("tv:201" in fullyWatched)
    assertFalse("Show 202 still has next unwatched episode so Watch Next stays visible", "tv:202" in fullyWatched)
  }
}
