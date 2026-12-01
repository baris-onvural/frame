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
import app.frame.launcher.data.tmdb.TmdbSeasonDto
import app.frame.launcher.data.tmdb.TmdbWatchProvidersSection
import app.frame.launcher.data.tv.TvProgramRecord
import app.frame.launcher.data.tv.TvReadResult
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
import kotlinx.coroutines.sync.Semaphore
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SetupPipelineAndMatchTest {

  private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

  private data class RecordedReq(
    val path: String,
    val query: String?,
    val lang: String?,
    val append: String?,
    val providers: String?,
  )

  @Test
  fun setupReadyStaysUnderTwentyRequestsAndBackgroundUsesBaseSeasonConfirmWithPinnedHead() = runBlocking {
    val dir = Files.createTempDirectory("setup-ready-budget-test").toFile()
    val requests = mutableListOf<RecordedReq>()
    val prevLocale = Locale.getDefault()
    Locale.setDefault(Locale.forLanguageTag("tr-TR"))
    try {
      val providers = listOf(
        ProviderMapEntry("appletv", "com.apple.atve.androidtv.appletv", name = "Apple TV+", tmdbProviderIds = listOf(350), fallbackRegion = "US", logoPath = "/logo.png"),
        ProviderMapEntry("netflix", "com.netflix.ninja", name = "Netflix", tmdbProviderIds = listOf(8), logoPath = "/logo.png"),
        ProviderMapEntry("disney", "com.disney.disneyplus", name = "Disney+", tmdbProviderIds = listOf(337), logoPath = "/logo.png"),
        ProviderMapEntry("prime", "com.amazon.amazonvideo.livingroom", name = "Prime Video", tmdbProviderIds = listOf(119), logoPath = "/logo.png"),
        ProviderMapEntry("max", "com.wbd.stream", name = "HBO Max", tmdbProviderIds = listOf(1899), logoPath = "/logo.png"),
        ProviderMapEntry("youtube", "com.google.android.youtube.tv", name = "YouTube", tmdbProviderIds = listOf(188, 192), logoPath = "/logo.png"),
      )

      val engine = object : HttpClientEngineBase("fake-tmdb-budget") {
        override val dispatcher: CoroutineDispatcher = Dispatchers.Unconfined
        override val config: HttpClientEngineConfig = HttpClientEngineConfig()

        @OptIn(io.ktor.utils.io.InternalAPI::class)
        override suspend fun execute(data: HttpRequestData): HttpResponseData {
          val path = data.url.encodedPath
          val q = data.url.parameters
          synchronized(requests) {
            requests += RecordedReq(
              path = path,
              query = q["query"],
              lang = q["language"],
              append = q["append_to_response"],
              providers = q["with_watch_providers"],
            )
          }
          val provId = q["with_watch_providers"]?.split('|')?.firstOrNull()?.toIntOrNull() ?: 8
          val body = when {
            path.startsWith("/3/discover/movie") -> {
              val isNew = q["release_date.gte"] != null || q["primary_release_date.gte"] != null
              val base = provId * 100
              val items = if (isNew) {
                listOf(
                  TmdbDiscoverItem(
                    id = base + 1,
                    title = "New Film $provId",
                    originalLanguage = "en",
                    releaseDate = "2026-11-10",
                    voteCount = 300,
                    popularity = 100.0,
                  ),
                )
              } else {
                listOf(
                  TmdbDiscoverItem(
                    id = base + 2,
                    title = "Pop Film $provId",
                    originalLanguage = "en",
                    releaseDate = "2024-05-01",
                    voteCount = 500,
                    popularity = 90.0,
                  ),
                )
              }
              json.encodeToString(TmdbDiscoverResponse(page = 1, results = items, totalPages = 1))
            }
            path.startsWith("/3/discover/tv") -> {
              val isNew = q["air_date.gte"] != null
              val base = provId * 100
              val items = if (isNew) {
                listOf(
                  TmdbDiscoverItem(
                    id = base + 50,
                    name = "Returning Series $provId",
                    originalLanguage = "en",
                    firstAirDate = "2022-01-10",
                    voteCount = 400,
                    popularity = 95.0,
                  ),
                )
              } else {
                listOf(
                  TmdbDiscoverItem(
                    id = base + 60,
                    name = "Pop Series $provId",
                    originalLanguage = "en",
                    firstAirDate = "2023-03-01",
                    voteCount = 400,
                    popularity = 85.0,
                  ),
                )
              }
              json.encodeToString(TmdbDiscoverResponse(page = 1, results = items, totalPages = 1))
            }
            path == "/3/trending/all/day" -> json.encodeToString(
              TmdbDiscoverResponse(
                page = 1,
                results = listOf(
                  TmdbDiscoverItem(id = 9001, mediaType = "movie", title = "Trend 1", originalLanguage = "en", voteCount = 1000, popularity = 500.0),
                ),
                totalPages = 1,
              ),
            )
            path.startsWith("/3/movie/") || path.startsWith("/3/tv/") -> {
              val mt = if (path.startsWith("/3/tv/")) "tv" else "movie"
              val id = path.split('/')[3].toInt()
              json.encodeToString(
                TmdbDetailResponse(
                  id = id,
                  title = "Title $id",
                  name = "Title $id",
                  originalTitle = "Title $id",
                  originalName = "Title $id",
                  originalLanguage = "en",
                  firstAirDate = if (mt == "tv") "2022-01-10" else null,
                  releaseDate = if (mt == "movie") "2026-11-10" else null,
                  seasons = if (mt == "tv") listOf(TmdbSeasonDto(1, 2, "2026-11-01", 8, "S2")) else emptyList(),
                  overview = "Overview $id",
                  genres = listOf(TmdbGenreDto(18, "Drama")),
                  credits = TmdbCreditsDto(),
                  images = TmdbImagesDto(
                    logos = listOf(TmdbImageAsset("/logo_$id.png", iso6391 = "en", aspectRatio = 2.0, width = 400)),
                    backdrops = listOf(TmdbImageAsset("/bg_$id.jpg", iso6391 = null, aspectRatio = 1.778, width = 1920)),
                  ),
                  watchProviders = TmdbWatchProvidersSection(
                    results = mapOf(
                      "TR" to TmdbCountryWatchProviders(
                        flatrate = listOf(
                          TmdbProviderRef(8, "Netflix"),
                          TmdbProviderRef(119, "Prime Video"),
                          TmdbProviderRef(337, "Disney+"),
                          TmdbProviderRef(1899, "HBO Max"),
                          TmdbProviderRef(350, "Apple TV+"),
                        ),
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

      val builder = LiveCatalogBuilder(
        providerMapRepository = ProviderMapRepository(providers),
        tmdbClient = TmdbClient(HttpClient(engine), apiKey = "test-key"),
        clearLogoManager = null,
        historyStore = CatalogHistoryStore(dir),
      )

      val session = builder.prepareListsAndPlan(
        installedPackages = setOf("com.netflix.ninja", "com.google.android.youtube.tv"),
        preferredDockIds = listOf("appletv", "netflix", "disney", "prime", "max"),
        hiddenAppIds = emptySet(),
        tvData = TvReadResult(),
        selectedPlatformIds = listOf("appletv", "netflix", "disney", "prime", "max"),
        languageChoices = SetupLanguageChoices("en", "original", "original", "global"),
        hasTvListingsPermission = false,
        regionPrioritiesOverride = mapOf(2 to 1, 350 to 1, 8 to 2, 337 to 3, 119 to 4, 1899 to 5),
        forSetupReady = true,
        nowMs = Instant.parse("2026-11-18T12:00:00Z").toEpochMilli(),
      )
      builder.resolveSpecsSlice(session, session.nowHeadSpecs)

      // Ready path: 5 * 3 (New) + 1 (trending) + 3 (Now 1-3 details) = 19 (< 20).
      // Must NOT query YouTube TMDB pools, Popular, fallbackRegion, or returning TV season details.
      assertTrue("Ready requests (${requests.size}) must be < 20: $requests", requests.size < 20)
      assertTrue(requests.none { it.providers?.contains("188") == true })
      assertEquals(3, requests.count { it.path.startsWith("/3/movie/") || it.path.startsWith("/3/tv/") })

      val pinnedHeadIds = session.nowHeadSpecs.map { it.tmdbKey }

      // Background plan completes Popular + season confirm (base calls without appends!) + Now 4-20 + channels.
      requests.clear()
      builder.completeBackgroundPlan(session)
      assertEquals(pinnedHeadIds, session.nowHeadSpecs.map { it.tmdbKey })

      val seasonBaseTvCalls = requests.filter { it.path.startsWith("/3/tv/") && it.append == null }
      assertTrue("Season confirmation must use base tv/{id} calls without appends", seasonBaseTvCalls.isNotEmpty())

      // Granting permission with empty Watch Next updates perm=1 signature without re-fetching discover lists.
      requests.clear()
      val headChanged = builder.applyTvPermissionGranted(session, TvReadResult())
      assertFalse(headChanged)
      assertTrue(session.catalogSignature.endsWith("|perm=1"))
      assertTrue(requests.none { it.path.startsWith("/3/discover/") })
    } finally {
      Locale.setDefault(prevLocale)
      dir.deleteRecursively()
    }
  }

  @Test
  fun matchTvRecordsDeduplicatesLanguagesStopsAtThresholdAndSkipsMatchedCache() = runBlocking {
    val dir = Files.createTempDirectory("match-tv-dedupe-test").toFile()
    val searchCalls = mutableListOf<Pair<String, String>>()
    try {
      val engine = object : HttpClientEngineBase("fake-tmdb-search") {
        override val dispatcher: CoroutineDispatcher = Dispatchers.Unconfined
        override val config: HttpClientEngineConfig = HttpClientEngineConfig()

        @OptIn(io.ktor.utils.io.InternalAPI::class)
        override suspend fun execute(data: HttpRequestData): HttpResponseData {
          val path = data.url.encodedPath
          val q = data.url.parameters
          val query = q["query"].orEmpty()
          val lang = q["language"].orEmpty()
          if (path == "/3/search/multi") {
            synchronized(searchCalls) {
              searchCalls += query to lang
            }
          }
          val results = if (query.equals("Severance", ignoreCase = true) && lang.startsWith("en")) {
            listOf(TmdbDiscoverItem(id = 95396, mediaType = "tv", name = "Severance", originalName = "Severance"))
          } else {
            emptyList()
          }
          val body = json.encodeToString(TmdbDiscoverResponse(page = 1, results = results, totalPages = 1))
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
        providerMapRepository = ProviderMapRepository(emptyList()),
        tmdbClient = TmdbClient(HttpClient(engine), apiKey = "test-key"),
        clearLogoManager = null,
        historyStore = CatalogHistoryStore(dir),
      )

      val matchCache = mutableMapOf<String, CachedTmdbMatch>()
      val semaphore = Semaphore(4)
      val nowMs = 1_000_000L
      val rec = TvProgramRecord(
        rowId = 1L,
        packageName = "com.apple.atve.androidtv.appletv",
        appId = "appletv",
        title = "Severance",
        genre = "",
        description = "",
        intentUri = "",
        imageUrl = null,
        imageAspectRatio = null,
        programType = androidx.tvprovider.media.tv.TvContractCompat.PreviewPrograms.TYPE_TV_SERIES,
        live = false,
        releaseDate = null,
        durationMillis = 0L,
        lastPlaybackPositionMillis = 0L,
        lastEngagementTimeUtcMillis = nowMs,
        isWatchNext = true,
      )

      // Pass duplicate languages ("tr-TR", "tr", "en-US", "en") and duplicate records:
      // Should try tr-TR once, then en-US once (stopping at threshold without trying "tr" or "en"),
      // and coalesce the duplicate record in the same batch.
      val first = builder.matchTvRecords(
        records = listOf(rec, rec.copy(rowId = 2L)),
        searchLanguages = listOf("tr-TR", "tr", "en-US", "en"),
        matchCache = matchCache,
        semaphore = semaphore,
        nowMs = nowMs,
        tmdbEnabled = true,
      )
      assertEquals(2, first.size)
      assertEquals(95396, first[0].tmdbId)
      assertEquals(95396, first[1].tmdbId)
      assertEquals(listOf("Severance" to "tr-TR", "Severance" to "en-US"), searchCalls)

      // Subsequent run even with a DIFFERENT language list ("de-DE" first) skips search completely
      // because "Severance" is already matched in matchCache.
      searchCalls.clear()
      val second = builder.matchTvRecords(
        records = listOf(rec),
        searchLanguages = listOf("de-DE", "fr-FR", "en-US"),
        matchCache = matchCache,
        semaphore = semaphore,
        nowMs = nowMs + 1000L,
        tmdbEnabled = true,
      )
      assertEquals(95396, second.single().tmdbId)
      assertTrue("Already-matched record must make 0 search/multi calls: $searchCalls", searchCalls.isEmpty())
    } finally {
      dir.deleteRecursively()
    }
  }

  @Test
  fun trContentRequestsNeverContainListingAliasProvider2() = runBlocking {
    val dir = Files.createTempDirectory("tr-listing-alias-test").toFile()
    val requests = mutableListOf<Triple<String, String?, String?>>()
    val prevLocale = Locale.getDefault()
    Locale.setDefault(Locale.forLanguageTag("tr-TR"))
    try {
      val providers = listOf(
        ProviderMapEntry(
          id = "appletv",
          packageName = "com.apple.atve.androidtv.appletv",
          name = "Apple TV+",
          tmdbProviderIds = listOf(350),
          listingFallbackIds = listOf(2),
          fallbackRegion = "US",
          logoPath = "/logo.png",
        ),
        ProviderMapEntry(
          id = "netflix",
          packageName = "com.netflix.ninja",
          name = "Netflix",
          tmdbProviderIds = listOf(8),
          logoPath = "/logo.png",
        ),
      )

      val engine = object : HttpClientEngineBase("fake-tmdb-tr-alias") {
        override val dispatcher: CoroutineDispatcher = Dispatchers.Unconfined
        override val config: HttpClientEngineConfig = HttpClientEngineConfig()

        @OptIn(io.ktor.utils.io.InternalAPI::class)
        override suspend fun execute(data: HttpRequestData): HttpResponseData {
          val path = data.url.encodedPath
          val q = data.url.parameters
          val watchRegion = q["watch_region"]
          val withProviders = q["with_watch_providers"]
          synchronized(requests) {
            requests += Triple(path, watchRegion, withProviders)
          }
          val body = when {
            path.startsWith("/3/discover/") -> {
              val provId = withProviders?.split('|', ',')?.firstOrNull()?.toIntOrNull()
              val emptyTrAppleTv = watchRegion == "TR" && provId == 350
              val items = if (emptyTrAppleTv || provId == null) {
                emptyList()
              } else {
                listOf(
                  TmdbDiscoverItem(
                    id = provId * 100 + 1,
                    title = "Title $provId",
                    name = "Title $provId",
                    originalLanguage = "en",
                    releaseDate = "2026-11-10",
                    firstAirDate = "2022-01-10",
                    voteCount = 400,
                    popularity = 100.0,
                  ),
                )
              }
              json.encodeToString(TmdbDiscoverResponse(page = 1, results = items, totalPages = 1))
            }
            path == "/3/trending/all/day" -> json.encodeToString(
              TmdbDiscoverResponse(page = 1, results = emptyList(), totalPages = 1),
            )
            path.startsWith("/3/movie/") || path.startsWith("/3/tv/") -> {
              val mt = if (path.startsWith("/3/tv/")) "tv" else "movie"
              val id = path.split('/')[3].toInt()
              json.encodeToString(
                TmdbDetailResponse(
                  id = id,
                  title = "Title $id",
                  name = "Title $id",
                  originalTitle = "Title $id",
                  originalName = "Title $id",
                  originalLanguage = "en",
                  firstAirDate = if (mt == "tv") "2022-01-10" else null,
                  releaseDate = if (mt == "movie") "2026-11-10" else null,
                  overview = "Overview $id",
                  genres = listOf(TmdbGenreDto(18, "Drama")),
                  credits = TmdbCreditsDto(),
                  images = TmdbImagesDto(
                    logos = listOf(TmdbImageAsset("/logo_$id.png", iso6391 = "en", aspectRatio = 2.0, width = 400)),
                    backdrops = listOf(TmdbImageAsset("/bg_$id.jpg", iso6391 = null, aspectRatio = 1.778, width = 1920)),
                  ),
                  watchProviders = TmdbWatchProvidersSection(
                    results = mapOf(
                      "TR" to TmdbCountryWatchProviders(
                        flatrate = listOf(TmdbProviderRef(8, "Netflix"), TmdbProviderRef(2, "Apple TV Store")),
                      ),
                      "US" to TmdbCountryWatchProviders(
                        flatrate = listOf(TmdbProviderRef(350, "Apple TV+")),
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

      val builder = LiveCatalogBuilder(
        providerMapRepository = ProviderMapRepository(providers),
        tmdbClient = TmdbClient(HttpClient(engine), apiKey = "test-key"),
        clearLogoManager = null,
        historyStore = CatalogHistoryStore(dir),
      )

      val trPriorities = mapOf(8 to 1, 2 to 7)
      val session = builder.prepareListsAndPlan(
        installedPackages = emptySet(),
        preferredDockIds = emptyList(),
        hiddenAppIds = emptySet(),
        tvData = TvReadResult(),
        selectedPlatformIds = null,
        languageChoices = SetupLanguageChoices("en", "original", "original", "global"),
        hasTvListingsPermission = false,
        regionPrioritiesOverride = trPriorities,
        forSetupReady = false,
        nowMs = Instant.parse("2026-11-18T12:00:00Z").toEpochMilli(),
      )
      assertEquals(listOf("netflix", "appletv"), session.activeEntries.map { it.id })
      builder.resolveSpecsSlice(session, session.nowHeadSpecs)
      builder.completeBackgroundPlan(session)
      val catalog = builder.materializeStagedOutput(session).catalog
      assertEquals(7, catalog.apps.first { it.id == "appletv" }.displayPriority)

      val requestedProviderTokens = requests.flatMap { (_, _, withProviders) ->
        withProviders?.split('|', ',').orEmpty()
      }
      assertFalse("Content requests for TR must never include listing alias provider 2: $requests", "2" in requestedProviderTokens)
      assertTrue("Apple TV+ content requests must still use provider 350", "350" in requestedProviderTokens)
      assertTrue(
        "Apple TV+ must use US fallbackRegion for TR content",
        requests.any { (path, region, provs) -> path.startsWith("/3/discover/") && region == "US" && provs == "350" },
      )

      // §11.2: TR Severance-style watch/providers payload (flatrate id 2 "Apple TV Store") -> appletv matched
      val trSeveranceProviders = TmdbWatchProvidersSection(
        results = mapOf(
          "TR" to TmdbCountryWatchProviders(flatrate = listOf(TmdbProviderRef(2, "Apple TV Store"))),
        ),
      )
      val mapped = builder.resolveProvidersForWatchSection(
        watchProviders = trSeveranceProviders,
        region = "TR",
        dockOrder = listOf("netflix", "appletv"),
        installedIds = setOf("appletv"),
        regionPriorities = trPriorities,
      )
      assertTrue("TR flatrate id 2 must map to appletv: $mapped", "appletv" in mapped)

      val trendingMapped = builder.resolveRegionDockProvidersForTrending(
        detail = TmdbDetailResponse(id = 95396, watchProviders = trSeveranceProviders),
        region = "TR",
        dockOrder = listOf("netflix", "appletv"),
        installedIds = setOf("appletv"),
        regionPriorities = trPriorities,
      )
      assertTrue("Trending provider mapping must also match TR flatrate id 2: $trendingMapped", "appletv" in trendingMapped)

      // §11.2: buy-only id 2 (deserialized from TMDB JSON) -> NOT matched
      val buyOnlyJson = """{"results":{"TR":{"link":"https://tmdb.org","buy":[{"provider_id":2,"provider_name":"Apple TV"}]}}}"""
      val buyOnlyProviders = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
        .decodeFromString<TmdbWatchProvidersSection>(buyOnlyJson)
      val buyMapped = builder.resolveProvidersForWatchSection(
        watchProviders = buyOnlyProviders,
        region = "TR",
        dockOrder = listOf("netflix", "appletv"),
        installedIds = setOf("appletv"),
        regionPriorities = trPriorities,
      )
      assertFalse("buy-only id 2 must not map to appletv: $buyMapped", "appletv" in buyMapped)

      // §11.2: free/ads id 2 -> NOT matched (listingFallbackIds is flatrate-only)
      val freeAdsProviders = TmdbWatchProvidersSection(
        results = mapOf(
          "TR" to TmdbCountryWatchProviders(
            free = listOf(TmdbProviderRef(2, "Apple TV Store")),
            ads = listOf(TmdbProviderRef(2, "Apple TV Store")),
          ),
        ),
      )
      val freeAdsMapped = builder.resolveProvidersForWatchSection(
        watchProviders = freeAdsProviders,
        region = "TR",
        dockOrder = listOf("netflix", "appletv"),
        installedIds = setOf("appletv"),
        regionPriorities = trPriorities,
      )
      assertFalse("free/ads id 2 must not map to appletv: $freeAdsMapped", "appletv" in freeAdsMapped)

      // US (has 350, and even if 2 has lower numeric priority) -> listed at 350's priority
      Locale.setDefault(Locale.forLanguageTag("en-US"))
      val usPriorities = mapOf(8 to 1, 2 to 2, 350 to 9)
      val usSession = builder.prepareListsAndPlan(
        installedPackages = emptySet(),
        preferredDockIds = emptyList(),
        hiddenAppIds = emptySet(),
        tvData = TvReadResult(),
        selectedPlatformIds = null,
        languageChoices = SetupLanguageChoices("en", "original", "original", "global"),
        hasTvListingsPermission = false,
        regionPrioritiesOverride = usPriorities,
        forSetupReady = false,
        nowMs = Instant.parse("2026-11-18T12:00:00Z").toEpochMilli(),
      )
      assertEquals(listOf("netflix", "appletv"), usSession.activeEntries.map { it.id })
      builder.resolveSpecsSlice(usSession, usSession.nowHeadSpecs)
      builder.completeBackgroundPlan(usSession)
      val usCatalog = builder.materializeStagedOutput(usSession).catalog
      assertEquals(9, usCatalog.apps.first { it.id == "appletv" }.displayPriority)

      // Region with neither 350 nor 2 -> appletv is not listed
      Locale.setDefault(Locale.forLanguageTag("en-XX"))
      val neitherSession = builder.prepareListsAndPlan(
        installedPackages = emptySet(),
        preferredDockIds = emptyList(),
        hiddenAppIds = emptySet(),
        tvData = TvReadResult(),
        selectedPlatformIds = null,
        languageChoices = SetupLanguageChoices("en", "original", "original", "global"),
        hasTvListingsPermission = false,
        regionPrioritiesOverride = mapOf(8 to 1),
        forSetupReady = false,
        nowMs = Instant.parse("2026-11-18T12:00:00Z").toEpochMilli(),
      )
      assertEquals(listOf("netflix"), neitherSession.activeEntries.map { it.id })
    } finally {
      Locale.setDefault(prevLocale)
      dir.deleteRecursively()
    }
  }
}
