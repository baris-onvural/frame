package app.frame.launcher.data.live

import app.frame.launcher.data.ProviderMapRepository
import app.frame.launcher.data.model.ProviderMapEntry
import app.frame.launcher.data.tmdb.TmdbClient
import app.frame.launcher.data.tmdb.TmdbCountryReleaseDatesDto
import app.frame.launcher.data.tmdb.TmdbCountryWatchProviders
import app.frame.launcher.data.tmdb.TmdbDetailResponse
import app.frame.launcher.data.tmdb.TmdbDiscoverItem
import app.frame.launcher.data.tmdb.TmdbDiscoverResponse
import app.frame.launcher.data.tmdb.TmdbGenreDto
import app.frame.launcher.data.tmdb.TmdbImageAsset
import app.frame.launcher.data.tmdb.TmdbImagesDto
import app.frame.launcher.data.tmdb.TmdbProviderRef
import app.frame.launcher.data.tmdb.TmdbReleaseDateEntryDto
import app.frame.launcher.data.tmdb.TmdbReleaseDatesSection
import app.frame.launcher.data.tmdb.TmdbSeasonDto
import app.frame.launcher.data.tmdb.TmdbWatchProviderListItem
import app.frame.launcher.data.tmdb.TmdbWatchProvidersListResponse
import app.frame.launcher.data.tmdb.TmdbWatchProvidersSection
import app.frame.launcher.data.tv.TvReadResult
import app.frame.launcher.domain.rules.LiveDataRules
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.time.Instant
import java.time.LocalDate
import java.util.Locale

class NewPoolRulesTest {

  private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
  private val today: LocalDate = LocalDate.of(2026, 11, 16)

  private fun movieDetail(
    id: Int,
    primaryReleaseDate: String?,
    releaseDates: Map<String, List<Pair<Int, String>>> = emptyMap(),
    genreIds: List<Int> = listOf(18),
    popularity: Double = 100.0,
  ) = TmdbDetailResponse(
    id = id,
    title = "Movie $id",
    originalTitle = "Movie $id",
    originalLanguage = "en",
    releaseDate = primaryReleaseDate,
    runtime = 110,
    popularity = popularity,
    genres = genreIds.map { TmdbGenreDto(it, "Genre $it") },
    originCountry = listOf("US"),
    images = TmdbImagesDto(
      backdrops = listOf(TmdbImageAsset("/bg_$id.jpg", iso6391 = null, aspectRatio = 1.778, width = 1920)),
    ),
    watchProviders = TmdbWatchProvidersSection(
      mapOf("TR" to TmdbCountryWatchProviders(flatrate = listOf(TmdbProviderRef(8)))),
    ),
    releaseDates = TmdbReleaseDatesSection(
      results = releaseDates.map { (cc, entries) ->
        TmdbCountryReleaseDatesDto(
          iso31661 = cc,
          releaseDates = entries.map { (type, dateStr) ->
            TmdbReleaseDateEntryDto(releaseDate = dateStr, type = type)
          },
        )
      },
    ),
  )

  private fun tvDetail(
    id: Int,
    firstAirDate: String?,
    seasons: List<Pair<Int, String?>>,
    genreIds: List<Int> = listOf(18),
  ) = TmdbDetailResponse(
    id = id,
    name = "Series $id",
    originalName = "Series $id",
    originalLanguage = "en",
    firstAirDate = firstAirDate,
    numberOfSeasons = seasons.count { it.first > 0 }.coerceAtLeast(1),
    popularity = 100.0,
    genres = genreIds.map { TmdbGenreDto(it, "Genre $it") },
    originCountry = listOf("US"),
    seasons = seasons.map { (num, air) ->
      TmdbSeasonDto(id = id * 100 + num, seasonNumber = num, airDate = air, episodeCount = 8, name = "Season $num")
    },
    images = TmdbImagesDto(
      backdrops = listOf(TmdbImageAsset("/bg_$id.jpg", iso6391 = null, aspectRatio = 1.778, width = 1920)),
    ),
    watchProviders = TmdbWatchProvidersSection(
      mapOf("TR" to TmdbCountryWatchProviders(flatrate = listOf(TmdbProviderRef(8)))),
    ),
  )

  @Test
  fun detailConfirmationAppliesExactFilmAndSeriesWindows() {
    // 1. Peacemaker-like (S1 2022, S2 2025) -> NOT new
    val peacemaker = tvDetail(
      id = 101,
      firstAirDate = "2022-01-13",
      seasons = listOf(0 to "2022-01-13", 1 to "2022-01-13", 2 to "2025-08-21"),
    )
    assertNull(LiveCatalogBuilder.resolveNewReasonForDetail(peacemaker, "tv", "TR", today))

    // 2. Series premiered 30 days ago -> new
    val newSeries = tvDetail(
      id = 102,
      firstAirDate = today.minusDays(30).toString(),
      seasons = listOf(1 to today.minusDays(30).toString()),
    )
    assertEquals(LiveDataRules.REASON_NEW, LiveCatalogBuilder.resolveNewReasonForDetail(newSeries, "tv", "TR", today))

    // 3. Season 3 started 20 days ago -> new_season (season 0 special ignored)
    val season3Series = tvDetail(
      id = 103,
      firstAirDate = "2023-02-01",
      seasons = listOf(
        0 to today.minusDays(5).toString(),
        1 to "2023-02-01",
        2 to "2024-04-10",
        3 to today.minusDays(20).toString(),
      ),
    )
    assertEquals(
      LiveDataRules.REASON_NEW_SEASON,
      LiveCatalogBuilder.resolveNewReasonForDetail(season3Series, "tv", "TR", today),
    )

    // 3b. Series with only Season 0 special in last 60 days -> NOT new
    val specialOnlySeries = tvDetail(
      id = 104,
      firstAirDate = "2022-01-13",
      seasons = listOf(
        0 to today.minusDays(10).toString(),
        1 to "2022-01-13",
      ),
    )
    assertNull(LiveCatalogBuilder.resolveNewReasonForDetail(specialOnlySeries, "tv", "TR", today))

    // 4. Film digital release 40 days ago (even with older theatrical 130d ago) -> new
    val digitalFilm = movieDetail(
      id = 201,
      primaryReleaseDate = today.minusDays(130).toString(),
      releaseDates = mapOf(
        "TR" to listOf(
          3 to "${today.minusDays(120)}T00:00:00.000Z",
          4 to "${today.minusDays(40)}T00:00:00.000Z",
        ),
      ),
    )
    assertEquals(LiveDataRules.REASON_NEW, LiveCatalogBuilder.resolveNewReasonForDetail(digitalFilm, "movie", "TR", today))

    // 5. Film with only theatrical release 100 days ago -> NOT new
    val theatricalOldFilm = movieDetail(
      id = 202,
      primaryReleaseDate = today.minusDays(100).toString(),
      releaseDates = mapOf(
        "TR" to listOf(3 to "${today.minusDays(100)}T00:00:00.000Z"),
      ),
    )
    assertNull(LiveCatalogBuilder.resolveNewReasonForDetail(theatricalOldFilm, "movie", "TR", today))

    // 6. Film without digital date but primary_release_date 75 days ago (<= 90d fallback) -> new
    val primaryFallbackFilm = movieDetail(
      id = 203,
      primaryReleaseDate = today.minusDays(75).toString(),
    )
    assertEquals(
      LiveDataRules.REASON_NEW,
      LiveCatalogBuilder.resolveNewReasonForDetail(primaryFallbackFilm, "movie", "TR", today),
    )

    // 7. News/Talk/Reality remain excluded
    val talkSeries = tvDetail(
      id = 105,
      firstAirDate = today.minusDays(15).toString(),
      seasons = listOf(1 to today.minusDays(15).toString()),
      genreIds = listOf(LiveDataRules.GENRE_TALK),
    )
    assertNull(LiveCatalogBuilder.resolveNewReasonForDetail(talkSeries, "tv", "TR", today))
  }

  @Test
  fun normalizeReasonRecognizesNewSeasonInEnglishAndTurkish() {
    assertEquals(LiveDataRules.REASON_NEW_SEASON, LiveDataRules.normalizeReason("new_season"))
    assertEquals(LiveDataRules.REASON_NEW_SEASON, LiveDataRules.normalizeReason("new season"))
    assertEquals(LiveDataRules.REASON_NEW_SEASON, LiveDataRules.normalizeReason("New season"))
    assertEquals(LiveDataRules.REASON_NEW_SEASON, LiveDataRules.normalizeReason("yeni sezon"))
    assertEquals(LiveDataRules.REASON_NEW_SEASON, LiveDataRules.normalizeReason("Yeni sezon"))
  }

  @Test
  fun liveCatalogBuilderConfirmsNewPoolAndRemovesPoolDiffChurn() = runBlocking {
    val dir = Files.createTempDirectory("new-pool-rules-test").toFile()
    try {
      val nowMs = Instant.parse("2026-11-16T12:00:00Z").toEpochMilli()
      val entries = listOf(
        ProviderMapEntry("netflix", "com.netflix.ninja", name = "Netflix", tmdbProviderIds = listOf(8), logoPath = "/logo.png"),
      )

      val peacemakerDisc = TmdbDiscoverItem(
        id = 101,
        mediaType = "tv",
        name = "Peacemaker",
        originalName = "Peacemaker",
        originalLanguage = "en",
        firstAirDate = "2022-01-13",
        genreIds = listOf(18),
        voteCount = 2000,
        popularity = 950.0,
        originCountry = listOf("US"),
      )
      val premieredSeriesDisc = TmdbDiscoverItem(
        id = 102,
        mediaType = "tv",
        name = "Fresh Premiere",
        originalName = "Fresh Premiere",
        originalLanguage = "en",
        firstAirDate = today.minusDays(30).toString(),
        genreIds = listOf(18),
        voteCount = 600,
        popularity = 500.0,
        originCountry = listOf("US"),
      )
      val season3SeriesDisc = TmdbDiscoverItem(
        id = 103,
        mediaType = "tv",
        name = "Returning Hit",
        originalName = "Returning Hit",
        originalLanguage = "en",
        firstAirDate = "2023-02-01",
        genreIds = listOf(18),
        voteCount = 800,
        popularity = 600.0,
        originCountry = listOf("US"),
      )
      val digitalFilmDisc = TmdbDiscoverItem(
        id = 201,
        mediaType = "movie",
        title = "Digital Hit",
        originalTitle = "Digital Hit",
        originalLanguage = "en",
        releaseDate = today.minusDays(130).toString(),
        genreIds = listOf(18),
        voteCount = 900,
        popularity = 700.0,
        originCountry = listOf("US"),
      )
      val oldTheatricalFilmDisc = TmdbDiscoverItem(
        id = 202,
        mediaType = "movie",
        title = "Old Theatrical",
        originalTitle = "Old Theatrical",
        originalLanguage = "en",
        releaseDate = today.minusDays(100).toString(),
        genreIds = listOf(18),
        voteCount = 2000,
        popularity = 850.0,
        originCountry = listOf("US"),
      )
      val popularFillers = (301..304).map { id ->
        TmdbDiscoverItem(
          id = id,
          mediaType = "movie",
          title = "Popular Filler $id",
          originalTitle = "Popular Filler $id",
          originalLanguage = "en",
          releaseDate = "2024-01-15",
          genreIds = listOf(18),
          voteCount = 2000,
          popularity = 2000.0 - (id - 300),
          originCountry = listOf("US"),
        )
      }

      var sawTvAirDateGte = false
      var sawMovieDigitalQuery = false

      val engine = object : HttpClientEngineBase("fake-tmdb-new-pool") {
        override val dispatcher: CoroutineDispatcher = Dispatchers.Unconfined
        override val config: HttpClientEngineConfig = HttpClientEngineConfig()

        @OptIn(io.ktor.utils.io.InternalAPI::class)
        override suspend fun execute(data: HttpRequestData): HttpResponseData {
          val path = data.url.encodedPath
          val q = data.url.parameters
          val body = when {
            path == "/3/watch/providers/movie" || path == "/3/watch/providers/tv" -> json.encodeToString(
              TmdbWatchProvidersListResponse(
                listOf(TmdbWatchProviderListItem(8, "Netflix", displayPriority = 1)),
              ),
            )
            path == "/3/discover/movie" -> {
              val results = when {
                q["with_origin_country"] == "TR" -> emptyList()
                q["with_release_type"] == "4" && q["release_date.gte"] != null -> {
                  sawMovieDigitalQuery = true
                  listOf(digitalFilmDisc)
                }
                q["primary_release_date.gte"] != null -> listOf(oldTheatricalFilmDisc)
                else -> popularFillers + oldTheatricalFilmDisc
              }
              json.encodeToString(TmdbDiscoverResponse(results = results))
            }
            path == "/3/discover/tv" -> {
              val results = when {
                q["with_origin_country"] == "TR" -> emptyList()
                q["air_date.gte"] != null -> {
                  sawTvAirDateGte = true
                  // Even if discover/tv returns Peacemaker alongside genuinely new series, details decide
                  listOf(peacemakerDisc, premieredSeriesDisc, season3SeriesDisc)
                }
                else -> listOf(peacemakerDisc)
              }
              json.encodeToString(TmdbDiscoverResponse(results = results))
            }
            path == "/3/trending/all/day" -> json.encodeToString(TmdbDiscoverResponse(results = emptyList()))
            path == "/3/tv/101" -> json.encodeToString(
              tvDetail(
                id = 101,
                firstAirDate = "2022-01-13",
                seasons = listOf(0 to "2022-01-13", 1 to "2022-01-13", 2 to "2025-08-21"),
              ),
            )
            path == "/3/tv/102" -> json.encodeToString(
              tvDetail(
                id = 102,
                firstAirDate = today.minusDays(30).toString(),
                seasons = listOf(1 to today.minusDays(30).toString()),
              ),
            )
            path == "/3/tv/103" -> json.encodeToString(
              tvDetail(
                id = 103,
                firstAirDate = "2023-02-01",
                seasons = listOf(1 to "2023-02-01", 2 to "2024-04-10", 3 to today.minusDays(20).toString()),
              ),
            )
            path == "/3/movie/201" -> json.encodeToString(
              movieDetail(
                id = 201,
                primaryReleaseDate = today.minusDays(130).toString(),
                releaseDates = mapOf("TR" to listOf(4 to "${today.minusDays(40)}T00:00:00.000Z")),
              ),
            )
            path == "/3/movie/202" -> json.encodeToString(
              movieDetail(
                id = 202,
                primaryReleaseDate = today.minusDays(100).toString(),
                releaseDates = mapOf("TR" to listOf(3 to "${today.minusDays(100)}T00:00:00.000Z")),
              ),
            )
            path.startsWith("/3/movie/30") -> {
              val id = path.split('/')[3].toInt()
              json.encodeToString(
                movieDetail(
                  id = id,
                  primaryReleaseDate = "2024-01-15",
                  popularity = 500.0,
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

      val builder = LiveCatalogBuilder(
        providerMapRepository = ProviderMapRepository(entries),
        tmdbClient = TmdbClient(HttpClient(engine), apiKey = "test-tmdb-key"),
        clearLogoManager = null,
        historyStore = CatalogHistoryStore(dir),
      )

      val prevLocale = Locale.getDefault()
      Locale.setDefault(Locale.forLanguageTag("tr-TR"))
      try {
        val output = builder.build(
          installedPackages = setOf("com.netflix.ninja"),
          preferredDockIds = listOf("netflix"),
          hiddenAppIds = emptySet(),
          tvData = TvReadResult(),
          selectedPlatformIds = listOf("netflix"),
          nowMs = nowMs,
        )

        assertTrue("Expected discover/tv to pass air_date.gte", sawTvAirDateGte)
        assertTrue("Expected discover/movie to query digital release_dates (type 4)", sawMovieDigitalQuery)

        val itemsById = output.catalog.items.associateBy { it.id }
        val netflixStats = output.stats.first { it.appId == "netflix" }
        assertEquals(3, netflixStats.newCount)

        val peacemaker = itemsById["tv_101"]
        assertNotNull(peacemaker)
        assertEquals(LiveDataRules.REASON_PICK, peacemaker?.homeReason)

        assertEquals(LiveDataRules.REASON_NEW, itemsById["tv_102"]?.homeReason)
        assertEquals(LiveDataRules.REASON_NEW_SEASON, itemsById["tv_103"]?.homeReason)
        assertEquals(LiveDataRules.REASON_NEW, itemsById["movie_201"]?.homeReason)
        assertEquals(LiveDataRules.REASON_PICK, itemsById["movie_202"]?.homeReason)

        // Channel categories: Peacemaker & old theatrical are popular; new_season stays 'new' in channel
        val netflixChannel = output.catalog.apps.first { it.id == "netflix" }
        assertEquals(LiveDataRules.REASON_POPULAR, netflixChannel.itemCategories["tv_101"])
        assertEquals(LiveDataRules.REASON_NEW, netflixChannel.itemCategories["tv_103"])
        assertEquals(LiveDataRules.REASON_POPULAR, netflixChannel.itemCategories["movie_202"])
      } finally {
        Locale.setDefault(prevLocale)
      }
    } finally {
      dir.deleteRecursively()
    }
  }
}
