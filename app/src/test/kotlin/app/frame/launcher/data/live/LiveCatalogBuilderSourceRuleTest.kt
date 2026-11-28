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
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.time.Instant
import java.util.Locale

class LiveCatalogBuilderSourceRuleTest {

  private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

  private fun discItem(
    id: Int,
    mt: String = "movie",
    pop: Double = 100.0,
    origin: List<String> = listOf("US"),
  ) = TmdbDiscoverItem(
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

  private fun detailFor(
    id: Int,
    mt: String = "movie",
    origin: List<String> = listOf("US"),
    watchProviders: Map<String, TmdbCountryWatchProviders>,
  ) = TmdbDetailResponse(
    id = id,
    title = "Title $id",
    name = "Title $id",
    originalTitle = "Title $id",
    originalName = "Title $id",
    originalLanguage = if ("TR" in origin) "tr" else "en",
    releaseDate = "2026-11-01",
    firstAirDate = if (mt == "tv") "2026-11-01" else null,
    runtime = if (mt == "movie") 110 else null,
    numberOfSeasons = if (mt == "tv") 2 else null,
    popularity = 100.0,
    genres = listOf(TmdbGenreDto(18, "Drama")),
    originCountry = origin,
    images = TmdbImagesDto(
      backdrops = listOf(TmdbImageAsset("/bg_$id.jpg", iso6391 = null, aspectRatio = 1.778, width = 1920)),
    ),
    watchProviders = TmdbWatchProvidersSection(watchProviders),
  )

  private fun fakeTmdbClient(handler: (path: String, params: Map<String, String>) -> String): TmdbClient {
    val engine = object : HttpClientEngineBase("fake-tmdb-source-rule") {
      override val dispatcher: CoroutineDispatcher = Dispatchers.Unconfined
      override val config: HttpClientEngineConfig = HttpClientEngineConfig()

      @OptIn(io.ktor.utils.io.InternalAPI::class)
      override suspend fun execute(data: HttpRequestData): HttpResponseData {
        val params = data.url.parameters.entries().associate { (k, v) -> k to v.firstOrNull().orEmpty() }
        val body = handler(data.url.encodedPath, params)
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
    return TmdbClient(HttpClient(engine), apiKey = "test-tmdb-key")
  }

  @Test
  fun resolveActiveDockExcludesUnselectedTieredAppsEvenWhenInPreferredDockIdsWhileKeepingUntiered() = runBlocking {
    val dir = Files.createTempDirectory("source-rule-dock-test").toFile()
    try {
      val nowMs = Instant.parse("2026-11-16T12:00:00Z").toEpochMilli()
      val entries = listOf(
        ProviderMapEntry("nuvio", "com.nuvio.app", name = "Nuvio", tmdbProviderIds = emptyList(), aggregator = true),
        ProviderMapEntry("netflix", "com.netflix.ninja", name = "Netflix", tmdbProviderIds = listOf(8), logoPath = "/logo.png"),
        ProviderMapEntry("prime", "com.amazon.amazonvideo.livingroom", name = "Prime Video", tmdbProviderIds = listOf(119), logoPath = "/logo.png"),
        ProviderMapEntry("disney", "com.disney.disneyplus", name = "Disney+", tmdbProviderIds = listOf(337), logoPath = "/logo.png"),
        ProviderMapEntry("youtube", "com.google.android.youtube.tv", name = "YouTube", tmdbProviderIds = listOf(188, 192), logoPath = "/logo.png"),
        ProviderMapEntry("twitch", "tv.twitch.android.app", name = "Twitch", tmdbProviderIds = emptyList(), logoPath = "/logo.png"),
      )
      val netflixMovies = (101..110).map { discItem(it, pop = 200.0 - it) }
      val primeMovies = (201..210).map { discItem(it, pop = 300.0 - it) }
      val disneyMovies = (301..310).map { discItem(it, pop = 150.0 - it) }

      val tmdbClient = fakeTmdbClient { path, params ->
        when {
          path == "/3/watch/providers/movie" || path == "/3/watch/providers/tv" -> json.encodeToString(
            TmdbWatchProvidersListResponse(
              listOf(
                TmdbWatchProviderListItem(8, "Netflix", displayPriority = 1),
                TmdbWatchProviderListItem(119, "Prime Video", displayPriority = 2),
                TmdbWatchProviderListItem(337, "Disney+", displayPriority = 3),
              ),
            ),
          )
          path == "/3/discover/movie" -> {
            val wp = params["with_watch_providers"].orEmpty()
            val results = when {
              params["with_origin_country"] == "TR" -> emptyList()
              wp == "8" -> netflixMovies
              wp == "119" -> primeMovies
              wp == "337" -> disneyMovies
              else -> emptyList()
            }
            json.encodeToString(TmdbDiscoverResponse(results = results))
          }
          path == "/3/discover/tv" || path == "/3/trending/all/day" ->
            json.encodeToString(TmdbDiscoverResponse(results = emptyList()))
          path.startsWith("/3/movie/") -> {
            val id = path.split('/')[3].toInt()
            val pid = when (id) {
              in 201..210 -> 119
              in 301..310 -> 337
              else -> 8
            }
            json.encodeToString(
              detailFor(
                id = id,
                watchProviders = mapOf("TR" to TmdbCountryWatchProviders(flatrate = listOf(TmdbProviderRef(pid)))),
              ),
            )
          }
          else -> "{}"
        }
      }

      val builder = LiveCatalogBuilder(
        providerMapRepository = ProviderMapRepository(entries),
        tmdbClient = tmdbClient,
        clearLogoManager = null,
        historyStore = CatalogHistoryStore(dir),
      )

      val prevLocale = Locale.getDefault()
      Locale.setDefault(Locale.forLanguageTag("tr-TR"))
      try {
        val output = builder.build(
          installedPackages = setOf(
            "com.netflix.ninja",
            "com.amazon.amazonvideo.livingroom", // installed AND in preferredDockIds, NOT in selectedPlatformIds
            "com.google.android.youtube.tv",
            "tv.twitch.android.app",
            "com.nuvio.app",
          ),
          preferredDockIds = listOf("netflix", "prime", "youtube", "nuvio"),
          hiddenAppIds = emptySet(),
          tvData = TvReadResult(),
          selectedPlatformIds = listOf("netflix", "disney"),
          nowMs = nowMs,
        )

        val appIds = output.catalog.apps.map { it.id }
        assertFalse("Unselected tiered app 'prime' must not enter active dock", "prime" in appIds)
        assertTrue("Selected installed tiered app 'netflix' must be present", "netflix" in appIds)
        assertTrue("Selected uninstalled tiered app 'disney' must be present as showcase", "disney" in appIds)
        assertTrue("Untiered installed app 'youtube' must keep current behavior", "youtube" in appIds)
        assertTrue("Untiered installed app 'twitch' must keep current behavior", "twitch" in appIds)
        assertTrue("Untiered installed app 'nuvio' must keep current behavior", "nuvio" in appIds)

        // Prime must not contribute any content anywhere in catalog
        assertTrue(output.catalog.items.none { it.primaryAppId == "prime" })
        assertTrue(output.catalog.items.none { it.id.removePrefix("movie_").toIntOrNull() in 201..210 })

        // Legacy null selectedPlatformIds still falls back to installed entries
        val legacyDir = Files.createTempDirectory("source-rule-legacy-test").toFile()
        try {
          val legacyBuilder = LiveCatalogBuilder(
            providerMapRepository = ProviderMapRepository(entries),
            tmdbClient = tmdbClient,
            clearLogoManager = null,
            historyStore = CatalogHistoryStore(legacyDir),
          )
          val legacyOutput = legacyBuilder.build(
            installedPackages = setOf("com.netflix.ninja", "com.amazon.amazonvideo.livingroom"),
            preferredDockIds = listOf("netflix", "prime"),
            hiddenAppIds = emptySet(),
            tvData = TvReadResult(),
            selectedPlatformIds = null,
            nowMs = nowMs,
          )
          assertTrue("Null selectedPlatformIds keeps legacy installed prime", "prime" in legacyOutput.catalog.apps.map { it.id })
        } finally {
          legacyDir.deleteRecursively()
        }
      } finally {
        Locale.setDefault(prevLocale)
      }
    } finally {
      dir.deleteRecursively()
    }
  }

  @Test
  fun localBoostAttributesToSelectedRegionProviderInstalledFirstThenDockOrderAndDropsUnmatched() = runBlocking {
    val dir = Files.createTempDirectory("source-rule-local-test").toFile()
    try {
      val nowMs = Instant.parse("2026-11-16T12:00:00Z").toEpochMilli()
      val entries = listOf(
        ProviderMapEntry("netflix", "com.netflix.ninja", name = "Netflix", tmdbProviderIds = listOf(8), logoPath = "/logo.png"),
        ProviderMapEntry("tabii", "com.trt.tabii.android", name = "tabii", tmdbProviderIds = listOf(2235), logoPath = "/logo.png"),
        ProviderMapEntry("tvplus", "com.turkcell.ott", name = "TV+", tmdbProviderIds = listOf(1904), logoPath = "/logo.png"),
        ProviderMapEntry("puhutv", "com.dogusdigital.puhutv", name = "puhutv", tmdbProviderIds = listOf(342), logoPath = "/logo.png"),
        ProviderMapEntry("disney", "com.disney.disneyplus", name = "Disney+", tmdbProviderIds = listOf(337), logoPath = "/logo.png"),
      )

      // Foreign-only pools on netflix/tvplus so Now needs localBoost to meet the 20% local floor
      val foreignPool = (101..115).map { discItem(it, pop = 200.0 - it, origin = listOf("US")) }
      // Local boost candidates returned by TMDB discover with_origin_country=TR
      val localBoostRaw = listOf(
        discItem(701, pop = 190.0, origin = listOf("TR")), // tabii (uninstalled) + tvplus (installed) -> tvplus
        discItem(702, pop = 180.0, origin = listOf("TR")), // tabii (free) + puhutv (ads), neither installed -> tabii (dock order)
        discItem(703, pop = 170.0, origin = listOf("TR")), // unselected disney (337) only -> DROPPED
        discItem(704, pop = 160.0, origin = listOf("TR")), // netflix only in US, missing in TR -> DROPPED
        discItem(705, pop = 150.0, origin = listOf("TR")), // puhutv (ads) -> puhutv
      )

      val tmdbClient = fakeTmdbClient { path, params ->
        when {
          path == "/3/watch/providers/movie" || path == "/3/watch/providers/tv" -> json.encodeToString(
            TmdbWatchProvidersListResponse(
              listOf(
                TmdbWatchProviderListItem(8, "Netflix", displayPriority = 1),
                TmdbWatchProviderListItem(2235, "tabii", displayPriority = 2),
                TmdbWatchProviderListItem(1904, "TV+", displayPriority = 3),
                TmdbWatchProviderListItem(342, "puhutv", displayPriority = 4),
                TmdbWatchProviderListItem(337, "Disney+", displayPriority = 5),
              ),
            ),
          )
          path == "/3/discover/movie" -> {
            val results = when {
              params["with_origin_country"] == "TR" -> localBoostRaw
              params["with_watch_providers"] == "8" -> foreignPool
              else -> emptyList()
            }
            json.encodeToString(TmdbDiscoverResponse(results = results))
          }
          path == "/3/discover/tv" || path == "/3/trending/all/day" ->
            json.encodeToString(TmdbDiscoverResponse(results = emptyList()))
          path.startsWith("/3/movie/") -> {
            val id = path.split('/')[3].toInt()
            val wp = when (id) {
              701 -> mapOf(
                "TR" to TmdbCountryWatchProviders(
                  flatrate = listOf(TmdbProviderRef(2235), TmdbProviderRef(1904)),
                ),
              )
              702 -> mapOf(
                "TR" to TmdbCountryWatchProviders(
                  free = listOf(TmdbProviderRef(2235)),
                  ads = listOf(TmdbProviderRef(342)),
                ),
              )
              703 -> mapOf(
                "TR" to TmdbCountryWatchProviders(
                  flatrate = listOf(TmdbProviderRef(337)),
                ),
              )
              704 -> mapOf(
                "US" to TmdbCountryWatchProviders(
                  flatrate = listOf(TmdbProviderRef(8)),
                ),
              )
              705 -> mapOf(
                "TR" to TmdbCountryWatchProviders(
                  ads = listOf(TmdbProviderRef(342)),
                ),
              )
              else -> mapOf(
                "TR" to TmdbCountryWatchProviders(
                  flatrate = listOf(TmdbProviderRef(8)),
                ),
              )
            }
            json.encodeToString(
              detailFor(
                id = id,
                origin = if (id in 701..705) listOf("TR") else listOf("US"),
                watchProviders = wp,
              ),
            )
          }
          else -> "{}"
        }
      }

      val builder = LiveCatalogBuilder(
        providerMapRepository = ProviderMapRepository(entries),
        tmdbClient = tmdbClient,
        clearLogoManager = null,
        historyStore = CatalogHistoryStore(dir),
      )

      val prevLocale = Locale.getDefault()
      Locale.setDefault(Locale.forLanguageTag("tr-TR"))
      try {
        val output = builder.build(
          installedPackages = setOf("com.netflix.ninja", "com.turkcell.ott"), // netflix + tvplus installed
          preferredDockIds = listOf("netflix", "tabii", "tvplus", "puhutv"),
          hiddenAppIds = emptySet(),
          tvData = TvReadResult(),
          selectedPlatformIds = listOf("netflix", "tabii", "tvplus", "puhutv"), // disney NOT selected
          nowMs = nowMs,
        )

        val itemsById = output.catalog.items.associateBy { it.id }

        // 701: available on uninstalled tabii & installed tvplus -> installed tvplus wins (not netflix fallbackOwner)
        assertEquals("tvplus", itemsById["movie_701"]?.primaryAppId)
        assertEquals(listOf("tvplus", "tabii"), itemsById["movie_701"]?.alsoAppIds)

        // 702: available on tabii (free) & puhutv (ads), neither installed -> dock order tabii wins
        assertEquals("tabii", itemsById["movie_702"]?.primaryAppId)
        assertEquals(listOf("tabii", "puhutv"), itemsById["movie_702"]?.alsoAppIds)

        // 703 (unselected disney only) & 704 (wrong region US only) must be dropped
        assertFalse("movie_703 on unselected platform must be dropped", "movie_703" in itemsById)
        assertFalse("movie_704 not available in region TR must be dropped", "movie_704" in itemsById)

        // 705: available on puhutv (ads) -> puhutv
        assertEquals("puhutv", itemsById["movie_705"]?.primaryAppId)
      } finally {
        Locale.setDefault(prevLocale)
      }
    } finally {
      dir.deleteRecursively()
    }
  }
}
