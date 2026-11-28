package app.frame.launcher.data.live

import app.frame.launcher.data.ProviderMapRepository
import app.frame.launcher.data.SetupLanguageChoices
import app.frame.launcher.data.model.ProviderMapEntry
import app.frame.launcher.data.tmdb.TmdbClient
import app.frame.launcher.data.tmdb.TmdbCountryWatchProviders
import app.frame.launcher.data.tmdb.TmdbCreditsDto
import app.frame.launcher.data.tmdb.TmdbDetailResponse
import app.frame.launcher.data.tmdb.TmdbDiscoverItem
import app.frame.launcher.data.tmdb.TmdbDiscoverResponse
import app.frame.launcher.data.tmdb.TmdbGenreDto
import app.frame.launcher.data.tmdb.TmdbImageAsset
import app.frame.launcher.data.tmdb.TmdbImagesDto
import app.frame.launcher.data.tmdb.TmdbProviderRef
import app.frame.launcher.data.tmdb.TmdbWatchProvidersSection
import app.frame.launcher.data.tv.TvProgramRecord
import app.frame.launcher.data.tv.TvReadResult
import app.frame.launcher.ui.onboarding.reelTitleKey
import androidx.tvprovider.media.tv.TvContractCompat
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
import java.nio.file.Files
import java.time.Instant
import java.util.Locale
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SetupReelReadyTest {

  private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

  private data class RecordedReq(
    val path: String,
    val includeImageLanguage: String?,
  )

  private val sampleProviders = listOf(
    ProviderMapEntry("netflix", "com.netflix.ninja", name = "Netflix", tmdbProviderIds = listOf(8), logoPath = "/logo.png"),
    ProviderMapEntry("prime", "com.amazon.amazonvideo.livingroom", name = "Prime Video", tmdbProviderIds = listOf(119), logoPath = "/logo.png"),
    ProviderMapEntry("disney", "com.disney.disneyplus", name = "Disney+", tmdbProviderIds = listOf(337), logoPath = "/logo.png"),
    ProviderMapEntry("youtube", "com.google.android.youtube.tv", name = "YouTube", tmdbProviderIds = listOf(188, 192), logoPath = "/logo.png"),
  )

  private fun tvRecord(
    rowId: Long,
    pkg: String,
    appId: String,
    title: String,
    engagementMs: Long,
    programType: Int = TvContractCompat.PreviewPrograms.TYPE_MOVIE,
  ) = TvProgramRecord(
    rowId = rowId,
    packageName = pkg,
    appId = appId,
    title = title,
    genre = "Drama",
    description = "",
    intentUri = "app://open/$rowId",
    imageUrl = "https://img.example/$rowId.jpg",
    imageAspectRatio = 1.78f,
    programType = programType,
    live = false,
    releaseDate = "2024",
    durationMillis = 5_400_000L,
    lastPlaybackPositionMillis = 1_200_000L,
    lastEngagementTimeUtcMillis = engagementMs,
    isWatchNext = true,
  )

  @Test
  fun readySnapshotWithThreeContinueAndTwentyTrendingProducesTwelveDistinctReelTitles() = runBlocking {
    val dir = Files.createTempDirectory("setup-reel-ready-test").toFile()
    val requests = mutableListOf<RecordedReq>()
    val tmdbLogs = mutableListOf<String>()
    val prevLocale = Locale.getDefault()
    Locale.setDefault(Locale.forLanguageTag("tr-TR"))
    try {
      val trendingItems = (1..20).map { i ->
        val mt = if (i % 2 == 0) "tv" else "movie"
        val id = 2000 + i
        TmdbDiscoverItem(
          id = id,
          mediaType = mt,
          title = if (mt == "movie") "Trend Movie $i" else null,
          name = if (mt == "tv") "Trend Series $i" else null,
          originalTitle = if (mt == "movie") "Trend Movie $i" else null,
          originalName = if (mt == "tv") "Trend Series $i" else null,
          originalLanguage = "en",
          releaseDate = if (mt == "movie") "2026-10-01" else null,
          firstAirDate = if (mt == "tv") "2025-05-01" else null,
          voteCount = 500 + i,
          popularity = 200.0 - i,
        )
      }

      val engine = object : HttpClientEngineBase("fake-tmdb-reel") {
        override val dispatcher: CoroutineDispatcher = Dispatchers.Unconfined
        override val config: HttpClientEngineConfig = HttpClientEngineConfig()

        @OptIn(io.ktor.utils.io.InternalAPI::class)
        override suspend fun execute(data: HttpRequestData): HttpResponseData {
          val path = data.url.encodedPath
          val q = data.url.parameters
          synchronized(requests) {
            requests += RecordedReq(path = path, includeImageLanguage = q["include_image_language"])
          }
          val body = when {
            path == "/3/trending/all/day" -> json.encodeToString(
              TmdbDiscoverResponse(page = 1, results = trendingItems, totalPages = 1),
            )
            path == "/3/search/multi" -> {
              val query = q["query"].orEmpty()
              val match = when (query) {
                "Continue One" -> listOf(TmdbDiscoverItem(id = 1001, mediaType = "movie", title = "Continue One", originalTitle = "Continue One", originalLanguage = "en"))
                "Continue Two" -> listOf(TmdbDiscoverItem(id = 1002, mediaType = "tv", name = "Continue Two", originalName = "Continue Two", originalLanguage = "en"))
                // Shares tmdbId + mediaType with trending #1 (movie:2001) to verify deduplication across Watch Next & trending
                "Trend Movie 1" -> listOf(TmdbDiscoverItem(id = 2001, mediaType = "movie", title = "Trend Movie 1", originalTitle = "Trend Movie 1", originalLanguage = "en"))
                else -> emptyList()
              }
              json.encodeToString(TmdbDiscoverResponse(page = 1, results = match, totalPages = 1))
            }
            path.startsWith("/3/discover/") -> json.encodeToString(
              TmdbDiscoverResponse(page = 1, results = emptyList(), totalPages = 1),
            )
            path.endsWith("/images") -> {
              val id = path.split('/')[3].toInt()
              json.encodeToString(
                TmdbImagesDto(
                  backdrops = listOf(
                    TmdbImageAsset("/texted_$id.jpg", iso6391 = "en", aspectRatio = 1.778, width = 3840, height = 2160, voteAverage = 9.0),
                    TmdbImageAsset("/textless_$id.jpg", iso6391 = null, aspectRatio = 1.778, width = 1920, height = 1080, voteAverage = 6.0),
                  ),
                ),
              )
            }
            path.startsWith("/3/movie/") || path.startsWith("/3/tv/") -> {
              val mt = if (path.startsWith("/3/tv/")) "tv" else "movie"
              val id = path.split('/')[3].toInt()
              json.encodeToString(
                TmdbDetailResponse(
                  id = id,
                  title = "Detail $id",
                  name = "Detail $id",
                  originalTitle = "Original $id",
                  originalName = "Original $id",
                  originalLanguage = "en",
                  releaseDate = if (mt == "movie") "2024-02-01" else null,
                  firstAirDate = if (mt == "tv") "2024-02-01" else null,
                  overview = "Overview $id",
                  genres = listOf(TmdbGenreDto(18, "Drama")),
                  credits = TmdbCreditsDto(),
                  images = TmdbImagesDto(
                    logos = listOf(TmdbImageAsset("/logo_$id.png", iso6391 = "en", aspectRatio = 2.0, width = 400)),
                    backdrops = listOf(TmdbImageAsset("/textless_$id.jpg", iso6391 = null, aspectRatio = 1.778, width = 1920, height = 1080)),
                  ),
                  watchProviders = TmdbWatchProvidersSection(
                    results = mapOf(
                      "TR" to TmdbCountryWatchProviders(
                        flatrate = listOf(TmdbProviderRef(8, "Netflix"), TmdbProviderRef(119, "Prime Video"), TmdbProviderRef(337, "Disney+")),
                      ),
                    ),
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

      val tmdbClient = TmdbClient(
        httpClient = HttpClient(engine),
        apiKey = "test-key",
        debugLogSink = { msg -> synchronized(tmdbLogs) { tmdbLogs += msg } },
      )
      val builder = LiveCatalogBuilder(
        providerMapRepository = ProviderMapRepository(sampleProviders),
        tmdbClient = tmdbClient,
        clearLogoManager = null,
        historyStore = CatalogHistoryStore(dir),
      )

      val nowMs = Instant.parse("2026-11-18T12:00:00Z").toEpochMilli()
      val tvData = TvReadResult(
        watchNext = listOf(
          tvRecord(1L, "com.netflix.ninja", "netflix", "Continue One", nowMs - 1_000L),
          tvRecord(2L, "com.amazon.amazonvideo.livingroom", "prime", "Continue Two", nowMs - 2_000L, TvContractCompat.PreviewPrograms.TYPE_TV_SERIES),
          tvRecord(3L, "com.disney.disneyplus", "disney", "Trend Movie 1", nowMs - 3_000L),
          // Non-TMDB YouTube video must not enter the reel
          tvRecord(4L, "com.google.android.youtube.tv", "youtube", "Random YouTube Clip", nowMs - 4_000L, TvContractCompat.PreviewPrograms.TYPE_CLIP),
        ),
      )

      val reelItems = tmdbClient.withSyncLogging("setup_ready") {
        val session = builder.prepareListsAndPlan(
          installedPackages = setOf("com.netflix.ninja", "com.amazon.amazonvideo.livingroom", "com.disney.disneyplus", "com.google.android.youtube.tv"),
          preferredDockIds = listOf("netflix", "prime", "disney", "youtube"),
          hiddenAppIds = emptySet(),
          tvData = tvData,
          selectedPlatformIds = listOf("netflix", "prime", "disney"),
          languageChoices = SetupLanguageChoices("en", "original", "original", "en"),
          hasTvListingsPermission = true,
          regionPrioritiesOverride = mapOf(8 to 1, 119 to 2, 337 to 3),
          forSetupReady = true,
          nowMs = nowMs,
        )
        builder.resolveSpecsSlice(session, session.nowHeadSpecs)

        // Note: published Now at ready time holds only 3 items, yet reel is built from list results (12 distinct titles).
        val headOnly = builder.materializeStagedOutput(session, nowSpecsLimit = 3, channelItemLimitPerApp = 0)
        assertEquals(3, headOnly.catalog.homeItemIds.size)

        builder.resolveSetupReelMediaItems(session)
      }

      assertEquals(12, reelItems.size)
      val keys = reelItems.map { reelTitleKey(it) }
      assertEquals("Reel titles must all be distinct by (mediaType, tmdbId): $keys", 12, keys.distinct().size)
      assertTrue(reelItems.none { it.primaryAppId == "youtube" })
      // Continue items come first (1001, 1002, 2001), followed by trending without repeating 2001.
      assertEquals(listOf("movie:1001", "tv:1002", "movie:2001"), keys.take(3))
      assertFalse("Trending duplicate movie:2001 must not appear twice", keys.drop(3).contains("movie:2001"))
      assertTrue(reelItems.all { it.backdropPath.startsWith("/textless_") })

      // 3 continue items already in detailCache skip /images; only the remaining 9 trending titles call /images?include_image_language=null.
      val imageCalls = requests.filter { it.path.endsWith("/images") }
      assertEquals(9, imageCalls.size)
      assertTrue(imageCalls.all { it.includeImageLanguage == "null" })
      assertTrue("Reel image calls must be <= 12", imageCalls.size <= 12)
      assertTrue(tmdbLogs.any { it.contains("SYNC_SUMMARY label=setup_ready") })
    } finally {
      Locale.setDefault(prevLocale)
      dir.deleteRecursively()
    }
  }

  @Test
  fun readyReelFallsBackToNewPoolRoundRobinAcrossProvidersAndDropsCutsWhenFewerThanTwelve() = runBlocking {
    val dir = Files.createTempDirectory("setup-reel-newpool-test").toFile()
    val prevLocale = Locale.getDefault()
    Locale.setDefault(Locale.forLanguageTag("tr-TR"))
    try {
      val engine = object : HttpClientEngineBase("fake-tmdb-newpool") {
        override val dispatcher: CoroutineDispatcher = Dispatchers.Unconfined
        override val config: HttpClientEngineConfig = HttpClientEngineConfig()

        @OptIn(io.ktor.utils.io.InternalAPI::class)
        override suspend fun execute(data: HttpRequestData): HttpResponseData {
          val path = data.url.encodedPath
          val q = data.url.parameters
          val prov = q["with_watch_providers"]?.toIntOrNull() ?: 8
          val body = when {
            path == "/3/trending/all/day" -> json.encodeToString(
              TmdbDiscoverResponse(
                page = 1,
                results = listOf(
                  TmdbDiscoverItem(id = 7001, mediaType = "movie", title = "Trend Only", originalTitle = "Trend Only", originalLanguage = "en", voteCount = 500),
                ),
                totalPages = 1,
              ),
            )
            path == "/3/discover/movie" -> {
              val items = (1..3).map { i ->
                TmdbDiscoverItem(
                  id = prov * 100 + i,
                  title = "New Film ${prov}_$i",
                  originalTitle = "New Film ${prov}_$i",
                  originalLanguage = "en",
                  releaseDate = "2026-11-01",
                  voteCount = 200,
                  popularity = 100.0 - i,
                )
              }
              json.encodeToString(TmdbDiscoverResponse(page = 1, results = items, totalPages = 1))
            }
            path == "/3/discover/tv" -> json.encodeToString(TmdbDiscoverResponse(page = 1, results = emptyList(), totalPages = 1))
            path.endsWith("/images") -> {
              val id = path.split('/')[3].toInt()
              json.encodeToString(
                TmdbImagesDto(
                  backdrops = listOf(TmdbImageAsset("/textless_$id.jpg", iso6391 = null, aspectRatio = 1.778, width = 1920, height = 1080)),
                ),
              )
            }
            path.startsWith("/3/movie/") || path.startsWith("/3/tv/") -> {
              val id = path.split('/')[3].toInt()
              json.encodeToString(
                TmdbDetailResponse(
                  id = id,
                  title = "Title $id",
                  originalTitle = "Title $id",
                  originalLanguage = "en",
                  releaseDate = "2026-11-01",
                  overview = "Overview",
                  genres = listOf(TmdbGenreDto(18, "Drama")),
                  credits = TmdbCreditsDto(),
                  images = TmdbImagesDto(
                    backdrops = listOf(TmdbImageAsset("/textless_$id.jpg", iso6391 = null, aspectRatio = 1.778, width = 1920, height = 1080)),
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

      val builder = LiveCatalogBuilder(
        providerMapRepository = ProviderMapRepository(sampleProviders),
        tmdbClient = TmdbClient(HttpClient(engine), apiKey = "test-key"),
        clearLogoManager = null,
        historyStore = CatalogHistoryStore(dir),
      )
      val session = builder.prepareListsAndPlan(
        installedPackages = setOf("com.netflix.ninja", "com.amazon.amazonvideo.livingroom"),
        preferredDockIds = listOf("netflix", "prime"),
        hiddenAppIds = emptySet(),
        tvData = TvReadResult(),
        selectedPlatformIds = listOf("netflix", "prime"),
        languageChoices = SetupLanguageChoices("en", "original", "original", "en"),
        hasTvListingsPermission = false,
        regionPrioritiesOverride = mapOf(8 to 1, 119 to 2),
        forSetupReady = true,
        nowMs = Instant.parse("2026-11-18T12:00:00Z").toEpochMilli(),
      )
      builder.resolveSpecsSlice(session, session.nowHeadSpecs)

      val reelItems = builder.resolveSetupReelMediaItems(session)
      // 1 trending + 3 netflix + 3 prime = 7 distinct titles (< 12 -> never repeats)
      assertEquals(7, reelItems.size)
      assertEquals(7, reelItems.map { reelTitleKey(it) }.distinct().size)

      // New pool items (indices 1..6) must alternate across netflix and prime (never same provider twice in a row)
      val newPoolSlice = reelItems.drop(1)
      for (i in 1 until newPoolSlice.size) {
        assertNotEquals(
          "Provider must alternate across dock apps at $i: ${newPoolSlice.map { it.primaryAppId }}",
          newPoolSlice[i - 1].primaryAppId,
          newPoolSlice[i].primaryAppId,
        )
      }
    } finally {
      Locale.setDefault(prevLocale)
      dir.deleteRecursively()
    }
  }
}
