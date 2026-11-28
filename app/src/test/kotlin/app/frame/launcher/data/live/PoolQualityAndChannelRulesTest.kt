package app.frame.launcher.data.live

import app.frame.launcher.data.ProviderMapRepository
import app.frame.launcher.data.SetupLanguageChoices
import app.frame.launcher.data.model.ProviderMapEntry
import app.frame.launcher.data.model.ProviderMapFile
import app.frame.launcher.data.tmdb.TmdbClient
import app.frame.launcher.data.tmdb.TmdbCountryWatchProviders
import app.frame.launcher.data.tmdb.TmdbCreditsDto
import app.frame.launcher.data.tmdb.TmdbDetailResponse
import app.frame.launcher.data.tmdb.TmdbDiscoverItem
import app.frame.launcher.data.tmdb.TmdbDiscoverResponse
import app.frame.launcher.data.tmdb.TmdbGenreDto
import app.frame.launcher.data.tmdb.TmdbImageAsset
import app.frame.launcher.data.tmdb.TmdbImagesDto
import app.frame.launcher.data.tmdb.TmdbNamedIdDto
import app.frame.launcher.data.tmdb.TmdbProviderRef
import app.frame.launcher.data.tmdb.TmdbSeasonDto
import app.frame.launcher.data.tmdb.TmdbWatchProviderListItem
import app.frame.launcher.data.tmdb.TmdbWatchProvidersListResponse
import app.frame.launcher.data.tmdb.TmdbWatchProvidersSection
import app.frame.launcher.data.trakt.TraktRatingEntry
import app.frame.launcher.data.trakt.TraktUserData
import app.frame.launcher.data.trakt.TraktWatchedShowEntry
import app.frame.launcher.data.tv.TvProgramRecord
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
import java.io.File
import java.nio.file.Files
import java.time.Instant
import java.time.LocalDate
import java.util.Locale
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PoolQualityAndChannelRulesTest {

  private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
  private val today: LocalDate = LocalDate.of(2026, 11, 16)
  private val nowMs: Long = Instant.parse("2026-11-16T12:00:00Z").toEpochMilli()

  private fun movieDisc(
    id: Int,
    title: String = "Movie $id",
    releaseDate: String = today.minusDays(20).toString(),
    genreIds: List<Int> = listOf(18),
    voteCount: Int = 500,
    popularity: Double = 100.0,
    originCountry: List<String> = listOf("US"),
    originalLanguage: String = "en",
  ) = TmdbDiscoverItem(
    id = id,
    mediaType = "movie",
    title = title,
    originalTitle = title,
    originalLanguage = originalLanguage,
    releaseDate = releaseDate,
    backdropPath = "/bd_m_$id.jpg",
    genreIds = genreIds,
    voteCount = voteCount,
    popularity = popularity,
    originCountry = originCountry,
  )

  private fun tvDisc(
    id: Int,
    name: String = "Series $id",
    firstAirDate: String = today.minusDays(20).toString(),
    genreIds: List<Int> = listOf(18),
    voteCount: Int = 500,
    popularity: Double = 100.0,
    originCountry: List<String> = listOf("US"),
    originalLanguage: String = "en",
  ) = TmdbDiscoverItem(
    id = id,
    mediaType = "tv",
    name = name,
    originalName = name,
    originalLanguage = originalLanguage,
    firstAirDate = firstAirDate,
    backdropPath = "/bd_tv_$id.jpg",
    genreIds = genreIds,
    voteCount = voteCount,
    popularity = popularity,
    originCountry = originCountry,
  )

  private fun movieDetail(
    id: Int,
    title: String = "Movie $id",
    releaseDate: String = today.minusDays(20).toString(),
    genreIds: List<Int> = listOf(18),
    popularity: Double = 100.0,
    originCountry: List<String> = listOf("US"),
    companyIds: List<Int> = emptyList(),
    providersByRegion: Map<String, List<Int>> = mapOf("TR" to listOf(8)),
  ) = TmdbDetailResponse(
    id = id,
    title = title,
    originalTitle = title,
    originalLanguage = if ("TR" in originCountry) "tr" else "en",
    overview = "Overview $id",
    releaseDate = releaseDate,
    runtime = 110,
    backdropPath = "/bd_m_$id.jpg",
    popularity = popularity,
    genres = genreIds.map { TmdbGenreDto(it, "Genre$it") },
    productionCompanies = companyIds.map { TmdbNamedIdDto(it, "Comp$it") },
    originCountry = originCountry,
    images = TmdbImagesDto(
      backdrops = listOf(TmdbImageAsset("/bd_m_$id.jpg", iso6391 = null, aspectRatio = 1.78, width = 1920, height = 1080)),
      logos = emptyList(),
    ),
    watchProviders = TmdbWatchProvidersSection(
      results = providersByRegion.mapValues { (_, pids) ->
        TmdbCountryWatchProviders(flatrate = pids.map { TmdbProviderRef(it, "P$it", displayPriority = 1) })
      },
    ),
    credits = TmdbCreditsDto(),
  )

  private fun tvDetail(
    id: Int,
    name: String = "Series $id",
    firstAirDate: String = today.minusDays(20).toString(),
    seasons: List<Pair<Int, String>> = listOf(1 to firstAirDate),
    genreIds: List<Int> = listOf(18),
    popularity: Double = 100.0,
    originCountry: List<String> = listOf("US"),
    networkIds: List<Int> = emptyList(),
    providersByRegion: Map<String, List<Int>> = mapOf("TR" to listOf(8)),
  ) = TmdbDetailResponse(
    id = id,
    name = name,
    originalName = name,
    originalLanguage = if ("TR" in originCountry) "tr" else "en",
    overview = "Overview $id",
    firstAirDate = firstAirDate,
    numberOfSeasons = seasons.count { it.first > 0 }.coerceAtLeast(1),
    backdropPath = "/bd_tv_$id.jpg",
    popularity = popularity,
    genres = genreIds.map { TmdbGenreDto(it, "Genre$it") },
    networks = networkIds.map { TmdbNamedIdDto(it, "Net$it") },
    originCountry = originCountry,
    seasons = seasons.map { (num, date) -> TmdbSeasonDto(id = num, seasonNumber = num, airDate = date, name = "Season $num") },
    images = TmdbImagesDto(
      backdrops = listOf(TmdbImageAsset("/bd_tv_$id.jpg", iso6391 = null, aspectRatio = 1.78, width = 1920, height = 1080)),
      logos = emptyList(),
    ),
    watchProviders = TmdbWatchProvidersSection(
      results = providersByRegion.mapValues { (_, pids) ->
        TmdbCountryWatchProviders(flatrate = pids.map { TmdbProviderRef(it, "P$it", displayPriority = 1) })
      },
    ),
    credits = TmdbCreditsDto(),
  )

  private fun fakeHttpClient(handler: (HttpRequestData) -> String): HttpClient {
    val engine = object : HttpClientEngineBase("fake-pool-quality") {
      override val dispatcher: CoroutineDispatcher = Dispatchers.Unconfined
      override val config: HttpClientEngineConfig = HttpClientEngineConfig()

      @OptIn(io.ktor.utils.io.InternalAPI::class)
      override suspend fun execute(data: HttpRequestData): HttpResponseData {
        val body = handler(data)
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
    return HttpClient(engine)
  }

  @Test
  fun providerMapJsonUsesSubscription350ForAppleTvAndIncludesRealOwnProductionIds() {
    val assetFile = listOf(
      File("app/src/main/assets/provider_map.json"),
      File("src/main/assets/provider_map.json"),
    ).first { it.exists() }
    val parsed = json.decodeFromString<ProviderMapFile>(assetFile.readText())
    val byId = parsed.providers.associateBy { it.id }

    val apple = byId["appletv"]!!
    assertEquals(listOf(350), apple.tmdbProviderIds)
    assertFalse(2 in apple.tmdbProviderIds)
    assertEquals("US", apple.fallbackRegion)
    assertTrue(2552 in apple.ownNetworkIds)
    assertTrue(194232 in apple.ownCompanyIds)

    assertTrue(213 in byId["netflix"]!!.ownNetworkIds)
    assertTrue(178464 in byId["netflix"]!!.ownCompanyIds)
    assertTrue(2739 in byId["disney"]!!.ownNetworkIds)
    assertTrue(2 in byId["disney"]!!.ownCompanyIds)
    assertTrue(1024 in byId["prime"]!!.ownNetworkIds)
    assertTrue(210099 in byId["prime"]!!.ownCompanyIds)
    assertTrue(49 in byId["max"]!!.ownNetworkIds)
    assertTrue(174 in byId["max"]!!.ownCompanyIds)
    assertTrue(204957 in byId["mubi"]!!.ownCompanyIds)
    assertTrue(6854 in byId["tabii"]!!.ownNetworkIds)
  }

  @Test
  fun appleTvUsesProvider350WithUsFallbackWhenTrIsEmpty() = runBlocking {
    val dir = Files.createTempDirectory("appletv-350-test").toFile()
    val queries = mutableListOf<String>()
    val prevLocale = Locale.getDefault()
    Locale.setDefault(Locale.forLanguageTag("tr-TR"))
    try {
      val entries = listOf(
        ProviderMapEntry(
          id = "appletv",
          packageName = "com.apple.atve.androidtv.appletv",
          name = "Apple TV",
          tmdbProviderIds = listOf(350),
          ownNetworkIds = listOf(2552),
          ownCompanyIds = listOf(194232),
          fallbackRegion = "US",
          logoPath = "/logo.png",
        ),
      )
      val usSeverance = tvDisc(id = 95396, name = "Severance", firstAirDate = today.minusDays(20).toString(), popularity = 400.0)
      val usWolfs = movieDisc(id = 877817, title = "Wolfs", releaseDate = today.minusDays(20).toString(), popularity = 350.0)

      val client = fakeHttpClient { req ->
        val path = req.url.encodedPath
        val q = req.url.parameters
        if (path.startsWith("/3/discover/")) {
          queries += "$path region=${q["watch_region"]} providers=${q["with_watch_providers"]} mon=${q["with_watch_monetization_types"]}"
          assertFalse("2" in (q["with_watch_providers"] ?: "").split("|"))
        }
        when {
          path == "/3/watch/providers/movie" -> json.encodeToString(TmdbWatchProvidersListResponse(emptyList()))
          path == "/3/watch/providers/tv" -> json.encodeToString(TmdbWatchProvidersListResponse(emptyList()))
          path == "/3/discover/movie" && q["watch_region"] == "TR" -> json.encodeToString(TmdbDiscoverResponse(results = emptyList()))
          path == "/3/discover/tv" && q["watch_region"] == "TR" -> json.encodeToString(TmdbDiscoverResponse(results = emptyList()))
          path == "/3/discover/movie" && q["watch_region"] == "US" -> json.encodeToString(TmdbDiscoverResponse(results = listOf(usWolfs)))
          path == "/3/discover/tv" && q["watch_region"] == "US" -> json.encodeToString(TmdbDiscoverResponse(results = listOf(usSeverance)))
          path == "/3/trending/all/day" -> json.encodeToString(TmdbDiscoverResponse(results = emptyList()))
          path == "/3/tv/95396" -> json.encodeToString(
            tvDetail(95396, "Severance", networkIds = listOf(2552), providersByRegion = mapOf("US" to listOf(350))),
          )
          path == "/3/movie/877817" -> json.encodeToString(
            movieDetail(877817, "Wolfs", companyIds = listOf(194232), providersByRegion = mapOf("US" to listOf(350))),
          )
          else -> "{}"
        }
      }

      val builder = LiveCatalogBuilder(
        providerMapRepository = ProviderMapRepository(entries),
        tmdbClient = TmdbClient(client, apiKey = "k"),
        clearLogoManager = null,
        historyStore = CatalogHistoryStore(dir),
      )
      val out = builder.build(
        installedPackages = setOf("com.apple.atve.androidtv.appletv"),
        preferredDockIds = listOf("appletv"),
        hiddenAppIds = emptySet(),
        tvData = TvReadResult(),
        selectedPlatformIds = listOf("appletv"),
        nowMs = nowMs,
      )
      assertTrue(queries.any { "region=US" in it && "providers=350" in it })
      assertTrue(queries.none { "providers=2" in it })
      val appleIds = out.catalog.apps.first { it.id == "appletv" }.itemIds
      assertTrue("tv_95396" in appleIds)
      assertTrue("movie_877817" in appleIds)
    } finally {
      Locale.setDefault(prevLocale)
      dir.deleteRecursively()
    }
  }

  @Test
  fun newSeasonGatingAllowsWatchedOrUpTo3SeasonsAndRejectsUnwatchedLongSeries() {
    val watched6Seasons = tvDetail(
      id = 501,
      firstAirDate = "2018-01-01",
      seasons = (1..6).map { it to if (it == 6) today.minusDays(15).toString() else "2018-01-01" },
    )
    assertNull(
      LiveCatalogBuilder.resolveNewReasonForDetail(watched6Seasons, "tv", "TR", today, userWatchesSeries = false),
    )
    assertEquals(
      LiveDataRules.REASON_NEW_SEASON,
      LiveCatalogBuilder.resolveNewReasonForDetail(watched6Seasons, "tv", "TR", today, userWatchesSeries = true),
    )

    val unwatched3Seasons = tvDetail(
      id = 502,
      firstAirDate = "2022-01-01",
      seasons = listOf(1 to "2022-01-01", 2 to "2024-01-01", 3 to today.minusDays(15).toString()),
    )
    assertEquals(
      LiveDataRules.REASON_NEW_SEASON,
      LiveCatalogBuilder.resolveNewReasonForDetail(unwatched3Seasons, "tv", "TR", today, userWatchesSeries = false),
    )

    // Watch Next or Trakt watched series populates buildUserWatchedSeriesKeys
    val watchedKeys = LiveCatalogBuilder.buildUserWatchedSeriesKeys(
      traktData = TraktUserData(
        connected = true,
        watchedShows = listOf(TraktWatchedShowEntry(traktId = 1, tmdbId = 501)),
      ),
      matchedWatchNext = listOf(
        LiveCatalogBuilder.MatchedTvRecord(
          record = TvProgramRecord(
            rowId = 1L,
            packageName = "com.netflix.ninja",
            appId = "netflix",
            title = "Show 509",
            description = "",
            imageUrl = null,
            imageAspectRatio = null,
            intentUri = "",
            programType = 1,
            releaseDate = null,
            genre = null,
            durationMillis = 0L,
            lastPlaybackPositionMillis = 0L,
            lastEngagementTimeUtcMillis = 0L,
            live = false,
            isWatchNext = true,
          ),
          mediaType = "tv",
          tmdbId = 509,
        ),
      ),
    )
    assertEquals(setOf("tv:501", "tv:509"), watchedKeys)
  }

  @Test
  fun popularTiersPutRecentOwnBeforeRecentOtherBeforeOlderRegardlessOfOldBlockbusterVotes() = runBlocking {
    val dir = Files.createTempDirectory("popular-tiers-test").toFile()
    val prevLocale = Locale.getDefault()
    Locale.setDefault(Locale.forLanguageTag("tr-TR"))
    try {
      val entries = listOf(
        ProviderMapEntry(
          id = "netflix",
          packageName = "com.netflix.ninja",
          name = "Netflix",
          tmdbProviderIds = listOf(8),
          ownNetworkIds = listOf(213),
          ownCompanyIds = listOf(178464),
          logoPath = "/logo.png",
        ),
      )
      val recentOwnLowVotes = movieDisc(
        id = 1001,
        title = "Netflix Recent Original",
        releaseDate = today.minusYears(1).toString(),
        voteCount = 120,
        popularity = 200.0,
      )
      val recentOtherMidPop = movieDisc(
        id = 1002,
        title = "Other Recent Licensed",
        releaseDate = today.minusYears(2).toString(),
        voteCount = 800,
        popularity = 500.0,
      )
      val olderBlockbusterHighVotes = movieDisc(
        id = 1003,
        title = "Old Blockbuster 2010",
        releaseDate = "2010-07-16",
        voteCount = 35_000,
        popularity = 900.0,
      )

      val client = fakeHttpClient { req ->
        val path = req.url.encodedPath
        val q = req.url.parameters
        when {
          path == "/3/watch/providers/movie" || path == "/3/watch/providers/tv" ->
            json.encodeToString(TmdbWatchProvidersListResponse(listOf(TmdbWatchProviderListItem(8, "Netflix", displayPriority = 1))))
          path == "/3/discover/movie" && q["with_companies"] == "178464" ->
            json.encodeToString(TmdbDiscoverResponse(results = listOf(recentOwnLowVotes)))
          path == "/3/discover/tv" && q["with_networks"] == "213" ->
            json.encodeToString(TmdbDiscoverResponse(results = emptyList()))
          path == "/3/discover/movie" && q["primary_release_date.gte"] == null && q["release_date.gte"] == null ->
            json.encodeToString(TmdbDiscoverResponse(results = listOf(olderBlockbusterHighVotes, recentOtherMidPop, recentOwnLowVotes)))
          path == "/3/discover/movie" || path == "/3/discover/tv" || path == "/3/trending/all/day" ->
            json.encodeToString(TmdbDiscoverResponse(results = emptyList()))
          path.startsWith("/3/movie/") -> {
            val id = path.split('/')[3].toInt()
            json.encodeToString(movieDetail(id, popularity = if (id == 1003) 900.0 else if (id == 1002) 500.0 else 200.0))
          }
          else -> "{}"
        }
      }

      val builder = LiveCatalogBuilder(
        providerMapRepository = ProviderMapRepository(entries),
        tmdbClient = TmdbClient(client, apiKey = "k"),
        clearLogoManager = null,
        historyStore = CatalogHistoryStore(dir),
      )
      val out = builder.build(
        installedPackages = setOf("com.netflix.ninja"),
        preferredDockIds = listOf("netflix"),
        hiddenAppIds = emptySet(),
        tvData = TvReadResult(),
        selectedPlatformIds = listOf("netflix"),
        nowMs = nowMs,
      )
      val netflixIds = out.catalog.apps.first { it.id == "netflix" }.itemIds
      // Channel order follows tier 0 (recent own 1001) -> tier 1 (recent other 1002) -> tier 2 (older 1003)
      assertEquals(listOf("movie_1001", "movie_1002", "movie_1003"), netflixIds)
    } finally {
      Locale.setDefault(prevLocale)
      dir.deleteRecursively()
    }
  }

  @Test
  fun suggestedStaysEmptyWithoutTasteSignalsAndExcludesNegativeAffinity() = runBlocking {
    val dir = Files.createTempDirectory("suggested-gate-test").toFile()
    val prevLocale = Locale.getDefault()
    Locale.setDefault(Locale.forLanguageTag("tr-TR"))
    try {
      val entries = listOf(
        ProviderMapEntry("netflix", "com.netflix.ninja", name = "Netflix", tmdbProviderIds = listOf(8), logoPath = "/logo.png"),
      )
      val horrorMovie = movieDisc(id = 2001, title = "Horror Hit", genreIds = listOf(27), voteCount = 1000, popularity = 800.0)
      val dramaMovie = movieDisc(id = 2002, title = "Drama Gem", genreIds = listOf(18), voteCount = 900, popularity = 400.0)

      val client = fakeHttpClient { req ->
        val path = req.url.encodedPath
        val q = req.url.parameters
        when {
          path == "/3/watch/providers/movie" || path == "/3/watch/providers/tv" ->
            json.encodeToString(TmdbWatchProvidersListResponse(listOf(TmdbWatchProviderListItem(8, "Netflix", displayPriority = 1))))
          path == "/3/discover/movie" && q["with_release_type"] == "4" ->
            json.encodeToString(TmdbDiscoverResponse(results = listOf(horrorMovie, dramaMovie)))
          path == "/3/discover/movie" || path == "/3/discover/tv" || path == "/3/trending/all/day" ->
            json.encodeToString(TmdbDiscoverResponse(results = emptyList()))
          path == "/3/movie/2001" -> json.encodeToString(movieDetail(2001, "Horror Hit", genreIds = listOf(27), popularity = 800.0))
          path == "/3/movie/2002" -> json.encodeToString(movieDetail(2002, "Drama Gem", genreIds = listOf(18), popularity = 400.0))
          path == "/3/movie/9001" -> json.encodeToString(movieDetail(9001, "Disliked Horror", genreIds = listOf(27), originCountry = listOf("JP")))
          path == "/3/movie/9002" -> json.encodeToString(movieDetail(9002, "Loved Drama", genreIds = listOf(18), originCountry = listOf("FR")))
          else -> "{}"
        }
      }

      val builder = LiveCatalogBuilder(
        providerMapRepository = ProviderMapRepository(entries),
        tmdbClient = TmdbClient(client, apiKey = "k"),
        clearLogoManager = null,
        historyStore = CatalogHistoryStore(dir),
      )

      // 1. No taste signals -> Suggested stays empty
      val noSignalOut = builder.build(
        installedPackages = setOf("com.netflix.ninja"),
        preferredDockIds = listOf("netflix"),
        hiddenAppIds = emptySet(),
        tvData = TvReadResult(),
        traktData = TraktUserData(connected = false),
        selectedPlatformIds = listOf("netflix"),
        nowMs = nowMs,
      )
      assertEquals(0, noSignalOut.suggestedCount)

      // 2. User rated Drama 10 and Horror 1 -> Drama enters Suggested, Horror never does
      val withSignalOut = builder.build(
        installedPackages = setOf("com.netflix.ninja"),
        preferredDockIds = listOf("netflix"),
        hiddenAppIds = emptySet(),
        tvData = TvReadResult(),
        traktData = TraktUserData(
          connected = true,
          ratings = listOf(
            TraktRatingEntry("movie", 9002, rating = 10, ratedAt = "2026-11-10T00:00:00Z"),
            TraktRatingEntry("movie", 9001, rating = 1, ratedAt = "2026-11-10T00:00:00Z"),
          ),
        ),
        selectedPlatformIds = listOf("netflix"),
        nowMs = nowMs,
      )
      val byId = withSignalOut.catalog.items.associateBy { it.id }
      assertEquals(LiveDataRules.REASON_SUGGESTED, byId["movie_2002"]?.homeReason)
      assertTrue(byId["movie_2001"]?.homeReason != LiveDataRules.REASON_SUGGESTED)
    } finally {
      Locale.setDefault(prevLocale)
      dir.deleteRecursively()
    }
  }

  @Test
  fun localSharePrefersRecent3YearsNewTrendPopularBeforeOlderLocal() = runBlocking {
    val dir = Files.createTempDirectory("local-recency-test").toFile()
    val prevLocale = Locale.getDefault()
    Locale.setDefault(Locale.forLanguageTag("tr-TR"))
    try {
      val entries = listOf(ProviderMapEntry("netflix", "com.netflix.ninja", name = "Netflix", tmdbProviderIds = listOf(8), logoPath = "/logo.png"))
      val oldLocalPop = movieDisc(
        id = 3001,
        title = "Old Turkish Classic",
        releaseDate = "2005-01-01",
        voteCount = 1500,
        popularity = 950.0,
        originCountry = listOf("TR"),
        originalLanguage = "tr",
      )
      val recentLocalPop = movieDisc(
        id = 3002,
        title = "Recent Turkish Hit",
        releaseDate = today.minusYears(1).toString(),
        voteCount = 700,
        popularity = 300.0,
        originCountry = listOf("TR"),
        originalLanguage = "tr",
      )
      val recentLocalNew = movieDisc(
        id = 3003,
        title = "Brand New Turkish Film",
        releaseDate = today.minusDays(15).toString(),
        voteCount = 700,
        popularity = 250.0,
        originCountry = listOf("TR"),
        originalLanguage = "tr",
      )
      val recentLocalPop2 = movieDisc(
        id = 3004,
        title = "Recent Turkish Hit 2",
        releaseDate = today.minusYears(2).toString(),
        voteCount = 700,
        popularity = 280.0,
        originCountry = listOf("TR"),
        originalLanguage = "tr",
      )
      val recentLocalPop3 = movieDisc(
        id = 3005,
        title = "Recent Turkish Hit 3",
        releaseDate = today.minusYears(1).toString(),
        voteCount = 700,
        popularity = 270.0,
        originCountry = listOf("TR"),
        originalLanguage = "tr",
      )
      val fillers = (1..20).map { i ->
        val mt = if (i % 2 == 0) "tv" else "movie"
        if (mt == "tv") {
          tvDisc(3100 + i, firstAirDate = today.minusYears(1).toString(), voteCount = 600, popularity = 400.0 - i)
        } else {
          movieDisc(3100 + i, releaseDate = today.minusYears(1).toString(), voteCount = 600, popularity = 400.0 - i)
        }
      }

      val client = fakeHttpClient { req ->
        val path = req.url.encodedPath
        val q = req.url.parameters
        when {
          path == "/3/watch/providers/movie" || path == "/3/watch/providers/tv" ->
            json.encodeToString(TmdbWatchProvidersListResponse(listOf(TmdbWatchProviderListItem(8, "Netflix", displayPriority = 1))))
          path == "/3/discover/movie" && q["with_release_type"] == "4" ->
            json.encodeToString(TmdbDiscoverResponse(results = listOf(recentLocalNew)))
          path == "/3/discover/movie" && q["with_origin_country"] == "TR" ->
            json.encodeToString(TmdbDiscoverResponse(results = emptyList()))
          path == "/3/discover/movie" && q["primary_release_date.gte"] == null && q["release_date.gte"] == null ->
            json.encodeToString(
              TmdbDiscoverResponse(
                results = listOf(oldLocalPop, recentLocalPop, recentLocalPop2, recentLocalPop3) + fillers.filter { it.mediaType == "movie" },
              ),
            )
          path == "/3/discover/tv" && q["air_date.gte"] == null ->
            json.encodeToString(TmdbDiscoverResponse(results = fillers.filter { it.mediaType == "tv" }))
          path == "/3/discover/movie" || path == "/3/discover/tv" || path == "/3/trending/all/day" ->
            json.encodeToString(TmdbDiscoverResponse(results = emptyList()))
          path.startsWith("/3/movie/") -> {
            val id = path.split('/')[3].toInt()
            val isTr = id in 3001..3005
            val rd = when (id) {
              3001 -> "2005-01-01"
              3003 -> today.minusDays(15).toString()
              3004 -> today.minusYears(2).toString()
              else -> today.minusYears(1).toString()
            }
            json.encodeToString(
              movieDetail(id, releaseDate = rd, originCountry = if (isTr) listOf("TR") else listOf("US")),
            )
          }
          path.startsWith("/3/tv/") -> {
            val id = path.split('/')[3].toInt()
            json.encodeToString(tvDetail(id, firstAirDate = today.minusYears(1).toString()))
          }
          else -> "{}"
        }
      }

      val builder = LiveCatalogBuilder(
        providerMapRepository = ProviderMapRepository(entries),
        tmdbClient = TmdbClient(client, apiKey = "k"),
        clearLogoManager = null,
        historyStore = CatalogHistoryStore(dir),
      )
      val out = builder.build(
        installedPackages = setOf("com.netflix.ninja"),
        preferredDockIds = listOf("netflix"),
        hiddenAppIds = emptySet(),
        tvData = TvReadResult(),
        selectedPlatformIds = listOf("netflix"),
        nowMs = nowMs,
      )
      val nowIds = out.catalog.homeItemIds
      assertTrue("Recent local New must enter Now", "movie_3003" in nowIds)
      assertTrue("Recent local Popular must enter Now", "movie_3002" in nowIds)
      assertTrue("Recent local share fills quota (3004)", "movie_3004" in nowIds)
      assertTrue("Recent local share fills quota (3005)", "movie_3005" in nowIds)
      assertFalse("Older local classic must not displace recent 3y local quota", "movie_3001" in nowIds)
    } finally {
      Locale.setDefault(prevLocale)
      dir.deleteRecursively()
    }
  }

  @Test
  fun nowBalancesFilmsBetween40And60PercentOfNonContinueAndFallsBackWhenOtherKindExhausted() = runBlocking {
    val dir = Files.createTempDirectory("now-balance-test").toFile()
    val prevLocale = Locale.getDefault()
    Locale.setDefault(Locale.forLanguageTag("tr-TR"))
    try {
      val entries = listOf(ProviderMapEntry("netflix", "com.netflix.ninja", name = "Netflix", tmdbProviderIds = listOf(8), logoPath = "/logo.png"))
      // Movies all have higher popularity than TV series, yet Now must keep films in 40..60% (8..12 out of 20).
      val movies = (1..18).map { i ->
        movieDisc(4000 + i, releaseDate = today.minusDays(10).toString(), voteCount = 1000, popularity = 900.0 - i)
      }
      val seriesFull = (1..10).map { i ->
        tvDisc(4100 + i, firstAirDate = today.minusDays(10).toString(), voteCount = 1000, popularity = 200.0 - i)
      }
      var seriesToServe = seriesFull

      val client = fakeHttpClient { req ->
        val path = req.url.encodedPath
        val q = req.url.parameters
        when {
          path == "/3/watch/providers/movie" || path == "/3/watch/providers/tv" ->
            json.encodeToString(TmdbWatchProvidersListResponse(listOf(TmdbWatchProviderListItem(8, "Netflix", displayPriority = 1))))
          path == "/3/discover/movie" && q["with_release_type"] == "4" ->
            json.encodeToString(TmdbDiscoverResponse(results = movies))
          path == "/3/discover/tv" && q["air_date.gte"] != null ->
            json.encodeToString(TmdbDiscoverResponse(results = seriesToServe))
          path == "/3/discover/movie" || path == "/3/discover/tv" || path == "/3/trending/all/day" ->
            json.encodeToString(TmdbDiscoverResponse(results = emptyList()))
          path.startsWith("/3/movie/") -> {
            val id = path.split('/')[3].toInt()
            json.encodeToString(movieDetail(id, releaseDate = today.minusDays(10).toString()))
          }
          path.startsWith("/3/tv/") -> {
            val id = path.split('/')[3].toInt()
            json.encodeToString(tvDetail(id, firstAirDate = today.minusDays(10).toString()))
          }
          else -> "{}"
        }
      }

      val builder = LiveCatalogBuilder(
        providerMapRepository = ProviderMapRepository(entries),
        tmdbClient = TmdbClient(client, apiKey = "k"),
        clearLogoManager = null,
        historyStore = CatalogHistoryStore(dir),
      )
      val out = builder.build(
        installedPackages = setOf("com.netflix.ninja"),
        preferredDockIds = listOf("netflix"),
        hiddenAppIds = emptySet(),
        tvData = TvReadResult(),
        selectedPlatformIds = listOf("netflix"),
        nowMs = nowMs,
      )
      val itemsById = out.catalog.items.associateBy { it.id }
      val nowKinds = out.catalog.homeItemIds.mapNotNull { itemsById[it]?.kind }
      assertEquals(20, nowKinds.size)
      val filmCount = nowKinds.count { it == LiveDataRules.KIND_MOVIE }
      assertTrue("Expected film count in 8..12 (40-60%), got $filmCount", filmCount in 8..12)

      // Fallback case: only 4 TV series exist -> takes all 4 TVs and falls back to remaining movies to reach 20.
      val dirFallback = Files.createTempDirectory("now-balance-fallback-test").toFile()
      try {
        seriesToServe = seriesFull.take(4)
        val fallbackBuilder = LiveCatalogBuilder(
          providerMapRepository = ProviderMapRepository(entries),
          tmdbClient = TmdbClient(client, apiKey = "k"),
          clearLogoManager = null,
          historyStore = CatalogHistoryStore(dirFallback),
        )
        val fbOut = fallbackBuilder.build(
          installedPackages = setOf("com.netflix.ninja"),
          preferredDockIds = listOf("netflix"),
          hiddenAppIds = emptySet(),
          tvData = TvReadResult(),
          selectedPlatformIds = listOf("netflix"),
          nowMs = nowMs,
        )
        assertEquals(20, fbOut.catalog.homeItemIds.size)
        val fbItems = fbOut.catalog.items.associateBy { it.id }
        assertEquals(4, fbOut.catalog.homeItemIds.count { fbItems[it]?.kind == LiveDataRules.KIND_SERIES })
      } finally {
        dirFallback.deleteRecursively()
      }
    } finally {
      Locale.setDefault(prevLocale)
      dir.deleteRecursively()
    }
  }

  @Test
  fun kidsAndFamilyExcludedFromNewInChannelsWhileStayingAllowedInPopular() = runBlocking {
    val dir = Files.createTempDirectory("kids-channel-new-test").toFile()
    val prevLocale = Locale.getDefault()
    Locale.setDefault(Locale.forLanguageTag("tr-TR"))
    try {
      val entries = listOf(ProviderMapEntry("disney", "com.disney.disneyplus", name = "Disney+", tmdbProviderIds = listOf(337), logoPath = "/logo.png"))
      val familyNewDisc = movieDisc(
        id = 5001,
        title = "Family Release",
        releaseDate = today.minusDays(10).toString(),
        genreIds = listOf(LiveDataRules.GENRE_FAMILY),
        voteCount = 1000,
        popularity = 800.0,
      )
      val kidsPopularDisc = tvDisc(
        id = 5002,
        name = "Kids Show",
        firstAirDate = today.minusYears(1).toString(),
        genreIds = listOf(LiveDataRules.GENRE_KIDS),
        voteCount = 900,
        popularity = 700.0,
      )

      val client = fakeHttpClient { req ->
        val path = req.url.encodedPath
        val q = req.url.parameters
        when {
          path == "/3/watch/providers/movie" || path == "/3/watch/providers/tv" ->
            json.encodeToString(TmdbWatchProvidersListResponse(listOf(TmdbWatchProviderListItem(337, "Disney+", displayPriority = 1))))
          path == "/3/discover/movie" && q["primary_release_date.gte"] == null && q["release_date.gte"] == null ->
            json.encodeToString(TmdbDiscoverResponse(results = listOf(familyNewDisc)))
          path == "/3/discover/tv" && q["air_date.gte"] == null ->
            json.encodeToString(TmdbDiscoverResponse(results = listOf(kidsPopularDisc)))
          path == "/3/discover/movie" || path == "/3/discover/tv" || path == "/3/trending/all/day" ->
            json.encodeToString(TmdbDiscoverResponse(results = emptyList()))
          path == "/3/movie/5001" -> json.encodeToString(
            movieDetail(5001, "Family Release", genreIds = listOf(LiveDataRules.GENRE_FAMILY), providersByRegion = mapOf("TR" to listOf(337))),
          )
          path == "/3/tv/5002" -> json.encodeToString(
            tvDetail(5002, "Kids Show", genreIds = listOf(LiveDataRules.GENRE_KIDS), providersByRegion = mapOf("TR" to listOf(337))),
          )
          else -> "{}"
        }
      }

      val builder = LiveCatalogBuilder(
        providerMapRepository = ProviderMapRepository(entries),
        tmdbClient = TmdbClient(client, apiKey = "k"),
        clearLogoManager = null,
        historyStore = CatalogHistoryStore(dir),
      )
      val out = builder.build(
        installedPackages = setOf("com.disney.disneyplus"),
        preferredDockIds = listOf("disney"),
        hiddenAppIds = emptySet(),
        tvData = TvReadResult(),
        selectedPlatformIds = listOf("disney"),
        nowMs = nowMs,
      )
      val disneyChannel = out.catalog.apps.first { it.id == "disney" }
      assertFalse("Family film must not enter New", disneyChannel.itemCategories["movie_5001"] == LiveDataRules.REASON_NEW)
      assertEquals(LiveDataRules.REASON_POPULAR, disneyChannel.itemCategories["movie_5001"])
      assertEquals(LiveDataRules.REASON_POPULAR, disneyChannel.itemCategories["tv_5002"])
    } finally {
      Locale.setDefault(prevLocale)
      dir.deleteRecursively()
    }
  }

  @Test
  fun oneChannelPerTitleAssignsOwnProductionFirstOtherwiseDockOrderAndKeepsAllAlsoAppIds() = runBlocking {
    val dir = Files.createTempDirectory("one-channel-title-test").toFile()
    val prevLocale = Locale.getDefault()
    Locale.setDefault(Locale.forLanguageTag("tr-TR"))
    try {
      val entries = listOf(
        ProviderMapEntry("netflix", "com.netflix.ninja", name = "Netflix", tmdbProviderIds = listOf(8), ownNetworkIds = listOf(213), ownCompanyIds = listOf(178464), logoPath = "/logo.png"),
        ProviderMapEntry("prime", "com.amazon.amazonvideo.livingroom", name = "Prime Video", tmdbProviderIds = listOf(119), ownNetworkIds = listOf(1024), ownCompanyIds = listOf(210099), logoPath = "/logo.png"),
      )
      // Shared non-original on both -> goes to Netflix (first in dock order)
      val sharedLicensed = movieDisc(6001, title = "Shared Licensed", popularity = 600.0)
      // Prime Original also returned on Netflix -> forced owner is Prime (second in dock order)
      val primeOriginal = movieDisc(6002, title = "Prime Original", popularity = 550.0)

      val client = fakeHttpClient { req ->
        val path = req.url.encodedPath
        val q = req.url.parameters
        when {
          path == "/3/watch/providers/movie" || path == "/3/watch/providers/tv" ->
            json.encodeToString(
              TmdbWatchProvidersListResponse(
                listOf(
                  TmdbWatchProviderListItem(8, "Netflix", displayPriority = 1),
                  TmdbWatchProviderListItem(119, "Prime Video", displayPriority = 2),
                ),
              ),
            )
          path == "/3/discover/movie" && q["with_companies"] == "210099" ->
            json.encodeToString(TmdbDiscoverResponse(results = listOf(primeOriginal)))
          path == "/3/discover/movie" && q["with_watch_providers"] == "8" && q["with_companies"] == null ->
            json.encodeToString(TmdbDiscoverResponse(results = listOf(sharedLicensed, primeOriginal)))
          path == "/3/discover/movie" && q["with_watch_providers"] == "119" && q["with_companies"] == null ->
            json.encodeToString(TmdbDiscoverResponse(results = listOf(sharedLicensed, primeOriginal)))
          path == "/3/discover/movie" || path == "/3/discover/tv" || path == "/3/trending/all/day" ->
            json.encodeToString(TmdbDiscoverResponse(results = emptyList()))
          path == "/3/movie/6001" -> json.encodeToString(
            movieDetail(6001, "Shared Licensed", providersByRegion = mapOf("TR" to listOf(8, 119))),
          )
          path == "/3/movie/6002" -> json.encodeToString(
            movieDetail(6002, "Prime Original", companyIds = listOf(210099), providersByRegion = mapOf("TR" to listOf(8, 119))),
          )
          else -> "{}"
        }
      }

      val builder = LiveCatalogBuilder(
        providerMapRepository = ProviderMapRepository(entries),
        tmdbClient = TmdbClient(client, apiKey = "k"),
        clearLogoManager = null,
        historyStore = CatalogHistoryStore(dir),
      )
      val out = builder.build(
        installedPackages = setOf("com.netflix.ninja", "com.amazon.amazonvideo.livingroom"),
        preferredDockIds = listOf("netflix", "prime"),
        hiddenAppIds = emptySet(),
        tvData = TvReadResult(),
        selectedPlatformIds = listOf("netflix", "prime"),
        nowMs = nowMs,
      )
      val appsById = out.catalog.apps.associateBy { it.id }
      val nfIds = appsById["netflix"]!!.itemIds
      val prIds = appsById["prime"]!!.itemIds

      assertTrue("Shared Licensed enters first dock app", "movie_6001" in nfIds)
      assertFalse("Shared Licensed must not duplicate in second app", "movie_6001" in prIds)
      assertTrue("Prime Original moves to Prime channel", "movie_6002" in prIds)
      assertFalse("Prime Original must not appear in Netflix channel", "movie_6002" in nfIds)

      val itemsById = out.catalog.items.associateBy { it.id }
      assertEquals(setOf("netflix", "prime"), itemsById["movie_6001"]!!.alsoAppIds.toSet())
      assertEquals(setOf("netflix", "prime"), itemsById["movie_6002"]!!.alsoAppIds.toSet())
    } finally {
      Locale.setDefault(prevLocale)
      dir.deleteRecursively()
    }
  }

  @Test
  fun tmdbAppOwnListCappedAtFourChannelsHold20AndItems11To20SkipEagerDetailFetch() = runBlocking {
    val dir = Files.createTempDirectory("channel-20-cap4-test").toFile()
    val detailRequests = mutableListOf<String>()
    val prevLocale = Locale.getDefault()
    Locale.setDefault(Locale.forLanguageTag("tr-TR"))
    try {
      val entries = listOf(ProviderMapEntry("netflix", "com.netflix.ninja", name = "Netflix", tmdbProviderIds = listOf(8), logoPath = "/logo.png"))
      val freshRecords = (1..10).map { i ->
        TvProgramRecord(
          rowId = i.toLong(),
          packageName = "com.netflix.ninja",
          appId = "netflix",
          title = "App Program $i",
          description = "Desc $i",
          imageUrl = "https://img/$i.jpg",
          imageAspectRatio = 1.78f,
          intentUri = "nflx://$i",
          programType = 1,
          releaseDate = "2026-01-01",
          genre = "Drama",
          durationMillis = 3600_000L,
          lastPlaybackPositionMillis = 0L,
          lastEngagementTimeUtcMillis = 0L,
          live = false,
          isWatchNext = false,
        )
      }
      val popularMovies = (1..25).map { i ->
        movieDisc(7000 + i, title = "Pool Film $i", releaseDate = today.minusDays(5).toString(), voteCount = 1000, popularity = 500.0 - i)
      }
      val popularTv = (1..20).map { i ->
        tvDisc(7100 + i, name = "Pool Series $i", firstAirDate = today.minusDays(5).toString(), voteCount = 1000, popularity = 480.0 - i)
      }

      val client = fakeHttpClient { req ->
        val path = req.url.encodedPath
        val q = req.url.parameters
        if (path.startsWith("/3/movie/") || path.startsWith("/3/tv/")) {
          synchronized(detailRequests) { detailRequests += path }
        }
        when {
          path == "/3/watch/providers/movie" || path == "/3/watch/providers/tv" ->
            json.encodeToString(TmdbWatchProvidersListResponse(listOf(TmdbWatchProviderListItem(8, "Netflix", displayPriority = 1))))
          path == "/3/search/multi" -> {
            val idx = q["query"]?.substringAfter("App Program ")?.toIntOrNull()
            val results = if (idx != null) {
              listOf(tvDisc(8000 + idx, name = "App Program $idx", firstAirDate = "2026-01-01", voteCount = 500, popularity = 100.0))
            } else {
              emptyList()
            }
            json.encodeToString(TmdbDiscoverResponse(results = results))
          }
          path == "/3/discover/movie" && q["primary_release_date.gte"] == null && q["release_date.gte"] == null ->
            json.encodeToString(TmdbDiscoverResponse(results = popularMovies))
          path == "/3/discover/tv" && q["air_date.gte"] == null ->
            json.encodeToString(TmdbDiscoverResponse(results = popularTv))
          path == "/3/discover/movie" || path == "/3/discover/tv" || path == "/3/trending/all/day" ->
            json.encodeToString(TmdbDiscoverResponse(results = emptyList()))
          path.startsWith("/3/movie/") -> {
            val id = path.split('/')[3].toInt()
            json.encodeToString(movieDetail(id, "Pool Film ${id - 7000}", providersByRegion = mapOf("TR" to listOf(8))))
          }
          path.startsWith("/3/tv/") -> {
            val id = path.split('/')[3].toInt()
            val title = if (id >= 8000) "App Program ${id - 8000}" else "Pool Series ${id - 7100}"
            json.encodeToString(tvDetail(id, title, providersByRegion = mapOf("TR" to listOf(8))))
          }
          else -> "{}"
        }
      }

      val builder = LiveCatalogBuilder(
        providerMapRepository = ProviderMapRepository(entries),
        tmdbClient = TmdbClient(client, apiKey = "k"),
        clearLogoManager = null,
        historyStore = CatalogHistoryStore(dir),
      )
      val session = builder.prepareListsAndPlan(
        installedPackages = setOf("com.netflix.ninja"),
        preferredDockIds = listOf("netflix"),
        hiddenAppIds = emptySet(),
        tvData = TvReadResult(freshChannelProgramsByAppId = mapOf("netflix" to freshRecords)),
        selectedPlatformIds = listOf("netflix"),
        forSetupReady = false,
        nowMs = nowMs,
      )
      builder.resolveSpecsSlice(session, session.nowSelectedSpecs)
      builder.resolveSpecsSlice(session, session.channelHeadSpecs, needEnglishFallbackForNonLatinOrig = false)
      builder.resolveSpecsSlice(session, session.channelTailSpecs, needEnglishFallbackForNonLatinOrig = false)
      val out = builder.materializeStagedOutput(session, channelItemLimitPerApp = LiveDataRules.CHANNEL_TARGET_COUNT)

      val nfChannelIds = out.catalog.apps.first { it.id == "netflix" }.itemIds
      assertEquals(20, nfChannelIds.size)
      // At most 4 from tvFresh (app's own list), leaving >= 16 TMDB channel items.
      val appOwnCount = nfChannelIds.count { it.startsWith("tv_800") }
      assertEquals(4, appOwnCount)

      // Items 11..20 of channel (slots 10..19) that weren't in Now must NOT have triggered eager detail fetches.
      val nowSet = out.catalog.homeItemIds.toSet()
      val channel11To20Paths = nfChannelIds.drop(10)
        .filter { it !in nowSet && (it.startsWith("movie_") || it.startsWith("tv_")) }
        .map { id ->
          if (id.startsWith("movie_")) "/3/movie/${id.removePrefix("movie_")}" else "/3/tv/${id.removePrefix("tv_")}"
        }
      assertTrue(channel11To20Paths.isNotEmpty())
      val leaked = channel11To20Paths.filter { it in detailRequests }
      assertEquals("Items 11..20 must not be fetched eagerly in setup/sync", emptyList<String>(), leaked)

      // In background, PrepQueue calls ensureAndEnrichChannelItem for items 11..20 and gets enriched details.
      val item11Id = nfChannelIds.drop(10).first { it !in nowSet && (it.startsWith("movie_") || it.startsWith("tv_")) }
      val item11 = out.catalog.items.first { it.id == item11Id }
      val (fetched, enriched) = builder.ensureAndEnrichChannelItem(
        item = item11,
        installedPackages = setOf("com.netflix.ninja"),
        dockOrder = listOf("netflix"),
        regionPriorities = out.catalog.regionProviderPriorities,
        choices = SetupLanguageChoices(
          uiLanguage = "en-US",
          titleLanguage = "en-US",
          logoLanguage = "original",
          summaryLanguage = "en-US",
        ),
        region = out.catalog.region,
        nowMs = nowMs,
        semaphore = Semaphore(2),
      )
      assertTrue(fetched)
      assertNotNull(enriched)
      assertEquals("Overview ${item11.tmdbId}", enriched?.line)
    } finally {
      Locale.setDefault(prevLocale)
      dir.deleteRecursively()
    }
  }
}
