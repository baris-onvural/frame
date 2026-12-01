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
import app.frame.launcher.data.trakt.TraktShowProgressEntry
import app.frame.launcher.data.trakt.TraktUserData
import app.frame.launcher.data.tv.TvProgramRecord
import app.frame.launcher.data.tv.TvReadResult
import app.frame.launcher.domain.rules.LiveDataRules
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngineBase
import io.ktor.client.engine.HttpClientEngineConfig
import io.ktor.client.engine.callContext
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpProtocolVersion
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.utils.io.ByteReadChannel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.time.Instant
import java.util.Locale

class NowContinueSelectedOnlyTest {

  private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

  private val providers = listOf(
    ProviderMapEntry("nuvio", "com.nuvio.app", name = "Nuvio", tmdbProviderIds = emptyList(), aggregator = true),
    ProviderMapEntry("netflix", "com.netflix.ninja", name = "Netflix", tmdbProviderIds = listOf(8), logoPath = "/logo.png"),
    ProviderMapEntry("disney", "com.disney.disneyplus", name = "Disney+", tmdbProviderIds = listOf(337), logoPath = "/logo.png"),
  )

  private fun fakeTmdbClient(handler: (path: String, params: Map<String, String>) -> String): TmdbClient {
    val engine = object : HttpClientEngineBase("fake-tmdb-continue-selected") {
      override val dispatcher: CoroutineDispatcher = Dispatchers.Default
      override val config: HttpClientEngineConfig = HttpClientEngineConfig()

      @OptIn(io.ktor.utils.io.InternalAPI::class)
      override suspend fun execute(data: HttpRequestData): HttpResponseData {
        val params = data.url.parameters.entries().associate { it.key to it.value.firstOrNull().orEmpty() }
        val body = handler(data.url.encodedPath, params)
        return HttpResponseData(
          statusCode = HttpStatusCode.OK,
          requestTime = io.ktor.util.date.GMTDate(),
          headers = headersOf(HttpHeaders.ContentType, "application/json"),
          version = HttpProtocolVersion.HTTP_1_1,
          body = ByteReadChannel(body.encodeToByteArray()),
          callContext = callContext(),
        )
      }
    }
    return TmdbClient(HttpClient(engine), apiKey = "test-tmdb-key")
  }

  private fun detailFor(
    id: Int,
    title: String,
    providerId: Int?,
    isTv: Boolean = false,
  ): TmdbDetailResponse = TmdbDetailResponse(
    id = id,
    title = if (isTv) null else title,
    name = if (isTv) title else null,
    overview = "Overview for $title",
    backdropPath = "/bg_$id.jpg",
    releaseDate = if (isTv) null else "2026-10-01",
    firstAirDate = if (isTv) "2026-10-01" else null,
    runtime = if (isTv) null else 110,
    episodeRunTime = if (isTv) listOf(45) else emptyList(),
    numberOfSeasons = if (isTv) 2 else null,
    genres = listOf(TmdbGenreDto(18, "Drama")),
    originCountry = listOf("US"),
    originalLanguage = "en",
    images = TmdbImagesDto(
      backdrops = listOf(TmdbImageAsset("/bg_$id.jpg", iso6391 = null, width = 1920, height = 1080, aspectRatio = 1.778)),
      logos = listOf(TmdbImageAsset("/logo_$id.png", iso6391 = "en", width = 400, height = 120, aspectRatio = 3.33)),
    ),
    watchProviders = TmdbWatchProvidersSection(
      results = if (providerId != null) {
        mapOf("TR" to TmdbCountryWatchProviders(flatrate = listOf(TmdbProviderRef(providerId))))
      } else {
        emptyMap()
      },
    ),
  )

  private fun wnRecord(
    rowId: Long,
    appId: String,
    pkg: String,
    title: String,
    engagementMs: Long,
  ): TvProgramRecord = TvProgramRecord(
    rowId = rowId,
    packageName = pkg,
    appId = appId,
    title = title,
    description = "",
    imageUrl = "https://example.com/$rowId.jpg",
    imageAspectRatio = null,
    intentUri = "intent:#Intent;package=$pkg;end",
    programType = 0,
    releaseDate = null,
    genre = null,
    durationMillis = 6000000L,
    lastPlaybackPositionMillis = 2000000L,
    lastEngagementTimeUtcMillis = engagementMs,
    live = false,
    isWatchNext = true,
  )

  private fun buildTestClient(fillerItems: List<TmdbDiscoverItem>): TmdbClient =
    fakeTmdbClient { path, params ->
      when {
        path == "/3/watch/providers/movie" || path == "/3/watch/providers/tv" -> json.encodeToString(
          TmdbWatchProvidersListResponse(
            listOf(
              TmdbWatchProviderListItem(8, "Netflix", displayPriority = 1),
              TmdbWatchProviderListItem(337, "Disney+", displayPriority = 2),
            ),
          ),
        )
        path == "/3/discover/movie" -> {
          val results = if (params["with_watch_providers"] == "8" && params["with_origin_country"].isNullOrEmpty()) {
            fillerItems
          } else {
            emptyList()
          }
          json.encodeToString(TmdbDiscoverResponse(results = results))
        }
        path == "/3/discover/tv" || path == "/3/trending/all/day" ->
          json.encodeToString(TmdbDiscoverResponse(results = emptyList()))
        path.startsWith("/3/search/") -> {
          val q = params["query"].orEmpty()
          val results = when {
            q.contains("Selected WN Film", ignoreCase = true) -> listOf(
              TmdbDiscoverItem(id = 101, mediaType = "movie", title = "Selected WN Film", releaseDate = "2026-10-01", voteCount = 100),
            )
            q.contains("Shared Nuvio Trakt Show", ignoreCase = true) -> listOf(
              TmdbDiscoverItem(id = 104, mediaType = "tv", name = "Shared Nuvio Trakt Show", firstAirDate = "2026-10-01", voteCount = 100),
            )
            q.contains("Matched Nuvio Only", ignoreCase = true) -> listOf(
              TmdbDiscoverItem(id = 105, mediaType = "movie", title = "Matched Nuvio Only", releaseDate = "2026-10-01", voteCount = 100),
            )
            else -> emptyList()
          }
          json.encodeToString(TmdbDiscoverResponse(results = results))
        }
        path == "/3/movie/101" -> json.encodeToString(detailFor(101, "Selected WN Film", providerId = 8))
        path == "/3/movie/102" -> json.encodeToString(detailFor(102, "Trakt Selected Film", providerId = 8))
        path == "/3/movie/103" -> json.encodeToString(detailFor(103, "Trakt Unselected Film", providerId = 337))
        path == "/3/tv/104" -> json.encodeToString(detailFor(104, "Shared Nuvio Trakt Show", providerId = 8, isTv = true))
        path == "/3/movie/105" -> json.encodeToString(detailFor(105, "Matched Nuvio Only", providerId = 8))
        path.startsWith("/3/movie/") -> {
          val id = path.split('/')[3].toInt()
          json.encodeToString(detailFor(id, "Filler $id", providerId = 8))
        }
        else -> "{}"
      }
    }

  @Test
  fun nowContinueDropsNuvioKeepsSelectedPlatformAndMapsTraktToSelectedPlatform() = runBlocking {
    val dir = Files.createTempDirectory("now-continue-selected-only").toFile()
    try {
      val nowMs = Instant.parse("2026-12-01T12:00:00Z").toEpochMilli()
      val filler = (201..220).map {
        TmdbDiscoverItem(
          id = it,
          mediaType = "movie",
          title = "Filler $it",
          overview = "Overview $it",
          backdropPath = "/bg_$it.jpg",
          releaseDate = "2026-10-01",
          popularity = 100.0 - (it - 200),
          voteCount = 100,
        )
      }
      val builder = LiveCatalogBuilder(
        providerMapRepository = ProviderMapRepository(providers),
        tmdbClient = buildTestClient(filler),
        clearLogoManager = null,
        historyStore = CatalogHistoryStore(dir),
      )

      val tvData = TvReadResult(
        watchNext = listOf(
          // 1. Unmatched Nuvio Watch Next record -> MUST be dropped
          wnRecord(1L, "nuvio", "com.nuvio.app", "Two Beauties Sharing One Lucky Senior", nowMs - 1000L),
          // 2. Matched Nuvio-only Watch Next record -> MUST be dropped
          wnRecord(2L, "nuvio", "com.nuvio.app", "Matched Nuvio Only", nowMs - 2000L),
          // 3. Nuvio Watch Next record for a title that ALSO has older Trakt progress -> Nuvio must be dropped, Trakt wins on Netflix
          wnRecord(3L, "nuvio", "com.nuvio.app", "Shared Nuvio Trakt Show", nowMs - 3000L),
          // 4. Selected platform (netflix) Watch Next record -> MUST be kept
          wnRecord(4L, "netflix", "com.netflix.ninja", "Selected WN Film", nowMs - 4000L),
        ),
      )

      val traktData = TraktUserData(
        connected = true,
        playback = listOf(
          // Trakt progress available on selected platform (netflix) -> MUST be kept
          TraktPlaybackEntry(
            mediaType = "movie",
            tmdbId = 102,
            title = "Trakt Selected Film",
            progressPercent = 45.0,
            pausedAt = "2026-12-01T10:00:00.000Z",
          ),
          // Trakt progress available ONLY on unselected platform (disney) -> MUST be dropped
          TraktPlaybackEntry(
            mediaType = "movie",
            tmdbId = 103,
            title = "Trakt Unselected Film",
            progressPercent = 60.0,
            pausedAt = "2026-12-01T11:00:00.000Z",
          ),
        ),
        showProgress = mapOf(
          // Older than Nuvio's WN record (3L), but Nuvio is dropped so Trakt wins on selected platform (netflix)
          104 to TraktShowProgressEntry(
            traktId = 104,
            tmdbId = 104,
            aired = 10,
            completed = 4,
            lastWatchedAt = "2026-11-30T10:00:00.000Z",
            nextSeason = 1,
            nextEpisode = 5,
          ),
        ),
      )

      val prevLocale = Locale.getDefault()
      Locale.setDefault(Locale.forLanguageTag("tr-TR"))
      try {
        val output = builder.build(
          installedPackages = setOf("com.netflix.ninja", "com.nuvio.app", "com.disney.disneyplus"),
          preferredDockIds = listOf("nuvio", "netflix", "disney"),
          hiddenAppIds = emptySet(),
          tvData = tvData,
          selectedPlatformIds = listOf("netflix"),
          traktData = traktData,
          nowMs = nowMs,
        )

        val nowIds = output.catalog.homeItemIds.toSet()
        val nowItems = output.catalog.items.filter { it.id in nowIds }
        val continueItems = nowItems.filter { it.homeReason == LiveDataRules.REASON_WATCH_NEXT }

        assertFalse("Unmatched Nuvio record must not enter Now", nowItems.any { it.title == "Two Beauties Sharing One Lucky Senior" })
        assertFalse("Matched Nuvio-only record must not enter Now", nowItems.any { it.id == "movie_105" })
        assertFalse("Trakt title with no selected platform must be dropped", nowItems.any { it.id == "movie_103" })
        assertTrue("No Now item may have Nuvio as primaryAppId", nowItems.none { it.primaryAppId == "nuvio" })
        assertTrue("No Continue item may list Nuvio in alsoAppIds", continueItems.none { "nuvio" in it.alsoAppIds })

        // Selected platform WN record kept
        val selectedWn = continueItems.firstOrNull { it.id == "movie_101" }
        assertNotNull("Selected platform Watch Next record must be kept", selectedWn)
        assertEquals("netflix", selectedWn!!.primaryAppId)

        // Trakt progress mapped to selected platform
        val traktSelected = continueItems.firstOrNull { it.id == "movie_102" }
        assertNotNull("Trakt progress on selected platform must be kept", traktSelected)
        assertEquals("netflix", traktSelected!!.primaryAppId)

        // Nuvio + Trakt for same title -> Trakt via selected platform (not Nuvio's intent)
        val shared = continueItems.firstOrNull { it.id == "tv_104" }
        assertNotNull("Shared Nuvio + Trakt title must survive via Trakt on selected platform", shared)
        assertEquals("netflix", shared!!.primaryAppId)
        assertEquals(listOf("netflix"), shared.alsoAppIds)
        assertFalse("Continue link must not open Nuvio", shared.link.contains("com.nuvio.app"))
        assertEquals(3, continueItems.size)
      } finally {
        Locale.setDefault(prevLocale)
      }
    } finally {
      dir.deleteRecursively()
    }
  }
}
