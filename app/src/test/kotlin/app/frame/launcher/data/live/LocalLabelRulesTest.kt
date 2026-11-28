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
import app.frame.launcher.data.trakt.TraktUserData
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
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.Instant
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.io.path.createTempDirectory

class LocalLabelRulesTest {

  private val json = Json { ignoreUnknownKeys = true }

  @Test
  fun localReasonConstantsAndStringsAreConfigured() {
    assertEquals("local", LiveDataRules.REASON_LOCAL)
    assertEquals(LiveDataRules.REASON_LOCAL, LiveDataRules.normalizeReason("local"))
    assertEquals(LiveDataRules.REASON_LOCAL, LiveDataRules.normalizeReason("yerli"))
    assertEquals(LiveDataRules.REASON_LOCAL, LiveDataRules.normalizeReason("Yerli"))

    val resDir = listOf(
      File("src/main/res"),
      File("app/src/main/res"),
    ).first { it.isDirectory }

    fun readString(file: File, name: String): String {
      val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
      val nodes = doc.getElementsByTagName("string")
      for (i in 0 until nodes.length) {
        val el = nodes.item(i) as org.w3c.dom.Element
        if (el.getAttribute("name") == name) return el.textContent
      }
      error("Missing $name in $file")
    }

    assertEquals("Local", readString(File(resDir, "values/strings.xml"), "eyebrow_local"))
    assertEquals("Yerli", readString(File(resDir, "values-tr/strings.xml"), "eyebrow_local"))
  }

  @Test
  fun localShareGetsReasonLocalWhileLocalNewKeepsReasonNew() = runBlocking {
    val dir = createTempDirectory("local_label_test_").toFile()
    try {
      val providerRepo = ProviderMapRepository(
        listOf(
          ProviderMapEntry("netflix", "com.netflix.ninja", name = "Netflix", tmdbProviderIds = listOf(8), logoPath = "/logo.png"),
        ),
      )

      val nowMs = Instant.parse("2026-11-16T12:00:00Z").toEpochMilli()

      fun discItem(
        id: Int,
        isLocal: Boolean,
        releaseDate: String,
        pop: Double = 80.0,
      ) = TmdbDiscoverItem(
        id = id,
        mediaType = "movie",
        title = "Movie $id",
        originalTitle = "Movie $id",
        originalLanguage = if (isLocal) "tr" else "en",
        releaseDate = releaseDate,
        popularity = pop,
        voteCount = 200,
        genreIds = listOf(18),
        originCountry = if (isLocal) listOf("TR") else listOf("US"),
        backdropPath = "/bg_$id.jpg",
      )

      val localNewItem = discItem(701, isLocal = true, releaseDate = "2026-11-10", pop = 85.0)
      val foreignNewItems = (301..306).map { discItem(it, isLocal = false, releaseDate = "2026-11-10", pop = 120.0) }
      val foreignPopItems = (311..330).map { discItem(it, isLocal = false, releaseDate = "2024-05-01", pop = 80.0) }
      val localBoostItems = (401..406).map { discItem(it, isLocal = true, releaseDate = "2024-05-01", pop = 70.0) }

      val engine = object : HttpClientEngineBase("mock-local-label") {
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
                  listOf(TmdbWatchProviderListItem(8, "Netflix", displayPriority = 1)),
                ),
              )
            }
            path == "/3/discover/movie" -> {
              val isLocalBoostQuery = q["with_origin_country"] == "TR"
              val isNewQuery = q["primary_release_date.gte"] != null
              val results = when {
                isLocalBoostQuery -> localBoostItems
                isNewQuery -> listOf(localNewItem) + foreignNewItems
                else -> foreignPopItems
              }
              json.encodeToString(TmdbDiscoverResponse(results = results))
            }
            path == "/3/discover/tv" || path == "/3/trending/all/day" -> {
              json.encodeToString(TmdbDiscoverResponse(results = emptyList()))
            }
            path.startsWith("/3/movie/") -> {
              val id = path.split('/')[3].toInt()
              val isTr = id == 701 || id in 401..406
              val releaseDate = if (id == 701 || id in 301..306) "2026-11-10" else "2024-05-01"
              json.encodeToString(
                TmdbDetailResponse(
                  id = id,
                  title = "Movie $id",
                  originalTitle = "Movie $id",
                  originalLanguage = if (isTr) "tr" else "en",
                  releaseDate = releaseDate,
                  runtime = 110,
                  popularity = 90.0,
                  genres = listOf(TmdbGenreDto(18, "Drama")),
                  originCountry = if (isTr) listOf("TR") else listOf("US"),
                  images = TmdbImagesDto(
                    backdrops = listOf(TmdbImageAsset("/bg_$id.jpg", iso6391 = null, aspectRatio = 1.778, width = 1920)),
                  ),
                  watchProviders = TmdbWatchProvidersSection(
                    mapOf("TR" to TmdbCountryWatchProviders(flatrate = listOf(TmdbProviderRef(8)))),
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
        providerMapRepository = providerRepo,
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
          traktData = TraktUserData(connected = false),
          nowMs = nowMs,
        )

        val itemsById = output.catalog.items.associateBy { it.id }
        val nowItems = output.catalog.homeItemIds.mapNotNull { itemsById[it] }

        val newLocalInNow = nowItems.firstOrNull { it.id == "movie_701" }
        assertEquals(LiveDataRules.REASON_NEW, newLocalInNow?.homeReason)

        val localBoostInNow = nowItems.filter { it.id.removePrefix("movie_").toIntOrNull() in 401..406 }
        assertTrue("Expected local-share frames in Now, got $localBoostInNow", localBoostInNow.isNotEmpty())
        localBoostInNow.forEach { item ->
          assertEquals(
            "Local-share item ${item.id} must have REASON_LOCAL",
            LiveDataRules.REASON_LOCAL,
            item.homeReason,
          )
        }
      } finally {
        Locale.setDefault(prevLocale)
      }
    } finally {
      dir.deleteRecursively()
    }
  }
}
