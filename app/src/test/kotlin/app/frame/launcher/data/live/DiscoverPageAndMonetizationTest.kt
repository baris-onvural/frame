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
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscoverPageAndMonetizationTest {

  private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

  private fun runDiscoverBuild(
    popularMoviePage1: List<TmdbDiscoverItem>,
    popularTvPage1: List<TmdbDiscoverItem>,
    popularMovieTotalPages: Int = 1,
  ): List<String> = runBlocking {
    val dir = Files.createTempDirectory("discover-page2-test").toFile()
    val discoverCalls = mutableListOf<String>()
    try {
      val engine = object : HttpClientEngineBase("fake-tmdb-discover-page2") {
        override val dispatcher: CoroutineDispatcher = Dispatchers.Unconfined
        override val config: HttpClientEngineConfig = HttpClientEngineConfig()

        @OptIn(io.ktor.utils.io.InternalAPI::class)
        override suspend fun execute(data: HttpRequestData): HttpResponseData {
          val path = data.url.encodedPath
          val q = data.url.parameters
          val body = when {
            path.startsWith("/3/watch/providers/") -> json.encodeToString(
              TmdbWatchProvidersListResponse(listOf(TmdbWatchProviderListItem(342, "puhutv", displayPriority = 1))),
            )
            path.startsWith("/3/discover/") -> {
              val isNewOrLocal = q["primary_release_date.gte"] != null ||
                q["release_date.gte"] != null ||
                q["air_date.gte"] != null ||
                q["with_origin_country"] != null
              val page = q["page"]?.toIntOrNull() ?: 1
              val mono = q["with_watch_monetization_types"].orEmpty()
              if (!isNewOrLocal) {
                discoverCalls += "$path|page=$page|mono=$mono"
              }
              val results = when {
                isNewOrLocal -> emptyList()
                path.endsWith("/movie") && page == 1 -> popularMoviePage1
                path.endsWith("/tv") && page == 1 -> popularTvPage1
                else -> emptyList()
              }
              val totalPages = if (!isNewOrLocal && path.endsWith("/movie")) popularMovieTotalPages else 1
              json.encodeToString(TmdbDiscoverResponse(page = page, results = results, totalPages = totalPages))
            }
            path == "/3/trending/all/day" -> json.encodeToString(TmdbDiscoverResponse())
            path.startsWith("/3/movie/") || path.startsWith("/3/tv/") -> {
              val id = path.split('/')[3].toInt()
              json.encodeToString(
                TmdbDetailResponse(
                  id = id,
                  title = "Title $id",
                  name = "Title $id",
                  originalTitle = "Title $id",
                  originalName = "Title $id",
                  originalLanguage = "tr",
                  overview = "Özet $id",
                  genres = listOf(TmdbGenreDto(18, "Dram")),
                  images = TmdbImagesDto(
                    backdrops = listOf(TmdbImageAsset("/bg_$id.jpg", iso6391 = null, aspectRatio = 1.778, width = 1920)),
                  ),
                  watchProviders = TmdbWatchProvidersSection(
                    results = mapOf("TR" to TmdbCountryWatchProviders(free = listOf(TmdbProviderRef(342, "puhutv")))),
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

      val prevLocale = Locale.getDefault()
      Locale.setDefault(Locale.forLanguageTag("tr-TR"))
      try {
        val builder = LiveCatalogBuilder(
          providerMapRepository = ProviderMapRepository(
            listOf(ProviderMapEntry("puhutv", "com.dogusdigital.puhutv", name = "puhutv", tmdbProviderIds = listOf(342), logoPath = "/logo.png")),
          ),
          tmdbClient = TmdbClient(HttpClient(engine), apiKey = "test-key"),
          clearLogoManager = null,
          historyStore = CatalogHistoryStore(dir),
        )
        builder.build(
          installedPackages = setOf("com.dogusdigital.puhutv"),
          preferredDockIds = listOf("puhutv"),
          hiddenAppIds = emptySet(),
          tvData = TvReadResult(),
          selectedPlatformIds = listOf("puhutv"),
          nowMs = Instant.parse("2026-11-18T12:00:00Z").toEpochMilli(),
        )
      } finally {
        Locale.setDefault(prevLocale)
      }
      discoverCalls
    } finally {
      dir.deleteRecursively()
    }
  }

  @Test
  fun singleDiscoverCallWithAllMonetizationAndNoPage2WhenEnoughUsableCandidates() {
    // 20 movies + 20 TV with uniform voteCount = 100 -> median vote keeps all 40 (>= 20 usable)
    val movies = (1..20).map { i ->
      TmdbDiscoverItem(id = i, title = "M$i", originalLanguage = "tr", voteCount = 100, popularity = 100.0 - i)
    }
    val tv = (101..120).map { i ->
      TmdbDiscoverItem(id = i, name = "S$i", originalLanguage = "tr", voteCount = 100, popularity = 100.0 - (i - 100))
    }

    val calls = runDiscoverBuild(
      popularMoviePage1 = movies,
      popularTvPage1 = tv,
      popularMovieTotalPages = 5,
    )

    // Exactly 1 movie call (page 1) and 1 tv call (page 1), both using flatrate|free|ads
    assertEquals(2, calls.size)
    assertTrue(calls.all { it.endsWith("mono=${LiveDataRules.DISCOVER_MONETIZATION_ALL}") })
    assertFalse("Page 2 must not be fetched when >= 20 usable candidates exist: $calls", calls.any { "page=2" in it })
  }

  @Test
  fun page2IsFetchedOnlyWhenUsableCandidatesAfterFilteringAreBelowTwenty() {
    // 20 movies where 9 have voteCount=1 (below median) and 11 have voteCount=500 -> after median filter, 11 (< 20) usable!
    val movies = (1..20).map { i ->
      TmdbDiscoverItem(
        id = i,
        title = "M$i",
        originalLanguage = "tr",
        voteCount = if (i <= 11) 500 else 1,
        popularity = 100.0 - i,
      )
    }

    val calls = runDiscoverBuild(
      popularMoviePage1 = movies,
      popularTvPage1 = emptyList(),
      popularMovieTotalPages = 3,
    )

    assertTrue("Page 2 must be fetched when < 20 usable candidates remain after filtering: $calls", calls.any { it.startsWith("/3/discover/movie|page=2") })
    assertFalse("TV had 0 results / totalPages=1 so TV page 2 should not be fetched: $calls", calls.any { it.startsWith("/3/discover/tv|page=2") })
  }
}
