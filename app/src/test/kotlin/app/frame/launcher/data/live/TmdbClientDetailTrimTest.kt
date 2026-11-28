package app.frame.launcher.data.live

import app.frame.launcher.data.ProviderMapRepository
import app.frame.launcher.data.SetupLanguageChoices
import app.frame.launcher.data.model.ProviderMapEntry
import app.frame.launcher.data.tmdb.TmdbCastMemberDto
import app.frame.launcher.data.tmdb.TmdbClient
import app.frame.launcher.data.tmdb.TmdbCountryWatchProviders
import app.frame.launcher.data.tmdb.TmdbCreatorDto
import app.frame.launcher.data.tmdb.TmdbCreditsDto
import app.frame.launcher.data.tmdb.TmdbCrewMemberDto
import app.frame.launcher.data.tmdb.TmdbDetailResponse
import app.frame.launcher.data.tmdb.TmdbDiscoverItem
import app.frame.launcher.data.tmdb.TmdbDiscoverResponse
import app.frame.launcher.data.tmdb.TmdbGenreDto
import app.frame.launcher.data.tmdb.TmdbImageAsset
import app.frame.launcher.data.tmdb.TmdbImagesDto
import app.frame.launcher.data.tmdb.TmdbProviderRef
import app.frame.launcher.data.tmdb.TmdbReleaseDatesSection
import app.frame.launcher.data.tmdb.TmdbTranslationsSection
import app.frame.launcher.data.tmdb.TmdbVideoDto
import app.frame.launcher.data.tmdb.TmdbVideosDto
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TmdbClientDetailTrimTest {

  private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

  @Test
  fun fetchDetailsRequestsOnlyAllowedAppendsAndTrimsAtParseTime() = runBlocking {
    var capturedAppend: String? = null
    var capturedLang: String? = null

    val hugeResponse = TmdbDetailResponse(
      id = 550,
      title = "Dövüş Kulübü",
      originalTitle = "Fight Club",
      originalLanguage = "en",
      overview = "Bir adam uykusuzlukla boğuşur.",
      createdBy = listOf(TmdbCreatorDto(id = 1, name = "Creator 1")),
      credits = TmdbCreditsDto(
        cast = (0 until 25).reversed().map { i ->
          TmdbCastMemberDto(id = 100 + i, name = "Cast $i", order = i, profilePath = "/c$i.jpg")
        },
        crew = listOf(
          TmdbCrewMemberDto(id = 10, name = "David Fincher", job = "Director", profilePath = "/df.jpg"),
          TmdbCrewMemberDto(id = 11, name = "Some Editor", job = "Editor"),
        ),
      ),
      aggregateCredits = TmdbCreditsDto(cast = listOf(TmdbCastMemberDto(id = 999, name = "ShouldBeDropped", order = 0))),
      images = TmdbImagesDto(
        backdrops = (1..8).map { i ->
          TmdbImageAsset(filePath = "/bg$i.jpg", iso6391 = null, aspectRatio = 1.778, width = 1920, height = 1080, voteAverage = i.toDouble())
        } + listOf(
          TmdbImageAsset(filePath = "/text_bg.jpg", iso6391 = "tr", aspectRatio = 1.778, width = 1920, height = 1080, voteAverage = 10.0),
        ),
        logos = (1..6).map { i ->
          TmdbImageAsset(filePath = "/logo$i.png", iso6391 = "en", aspectRatio = 2.5, width = 800, voteAverage = i.toDouble())
        },
      ),
      videos = TmdbVideosDto(
        results = listOf(
          TmdbVideoDto(key = "teaser_en", site = "YouTube", type = "Teaser", official = false, iso6391 = "en"),
          TmdbVideoDto(key = "trailer_tr", site = "YouTube", type = "Trailer", official = true, iso6391 = "tr"),
          TmdbVideoDto(key = "trailer_en", site = "YouTube", type = "Trailer", official = true, iso6391 = "en"),
        ),
      ),
      watchProviders = TmdbWatchProvidersSection(
        results = mapOf(
          "TR" to TmdbCountryWatchProviders(flatrate = listOf(TmdbProviderRef(8, "Netflix"))),
          "US" to TmdbCountryWatchProviders(flatrate = listOf(TmdbProviderRef(8, "Netflix"))),
          "DE" to TmdbCountryWatchProviders(flatrate = listOf(TmdbProviderRef(8, "Netflix"))),
        ),
      ),
      translations = TmdbTranslationsSection(),
      releaseDates = TmdbReleaseDatesSection(),
    )

    val engine = object : HttpClientEngineBase("fake-tmdb-trim") {
      override val dispatcher: CoroutineDispatcher = Dispatchers.Unconfined
      override val config: HttpClientEngineConfig = HttpClientEngineConfig()

      @OptIn(io.ktor.utils.io.InternalAPI::class)
      override suspend fun execute(data: HttpRequestData): HttpResponseData {
        capturedAppend = data.url.parameters["append_to_response"]
        capturedLang = data.url.parameters["language"]
        val body = json.encodeToString(hugeResponse)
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

    val client = TmdbClient(HttpClient(engine), apiKey = "test-key")
    val detail = client.fetchDetails(
      mediaType = "movie",
      tmdbId = 550,
      language = "tr-TR",
      logoLanguage = "original",
      originalLanguage = "en",
      summaryLanguage = "tr",
      region = "TR",
    )

    assertNotNull(detail)
    assertEquals("tr-TR", capturedLang)
    assertEquals("images,videos,watch/providers,credits", capturedAppend)
    assertFalse(capturedAppend!!.contains("translations"))
    assertFalse(capturedAppend!!.contains("aggregate_credits"))
    assertFalse(capturedAppend!!.contains("release_dates"))

    // Credits trimmed to directors + top 5 cast by order
    assertEquals(listOf("Cast 0", "Cast 1", "Cast 2", "Cast 3", "Cast 4"), detail!!.credits?.cast?.map { it.name })
    assertEquals(listOf("David Fincher"), detail.credits?.crew?.map { it.name })
    assertNull(detail.aggregateCredits)
    assertNull(detail.translations)
    assertNull(detail.releaseDates)

    // Images trimmed to 3 logos + 3 textless backdrops
    assertEquals(3, detail.images?.logos?.size)
    assertEquals(listOf("/bg8.jpg", "/bg7.jpg", "/bg6.jpg"), detail.images?.backdrops?.map { it.filePath })

    // Videos trimmed to 1 trailer (matching summary language 'tr' first)
    assertEquals(listOf("trailer_tr"), detail.videos?.results?.map { it.key })

    // Providers trimmed to system region only
    assertEquals(setOf("TR"), detail.watchProviders?.results?.keys)
  }

  @Test
  fun buildSkipsExtraEnglishTitleCallWhenTitleMatchesOriginalOrSummary() = runBlocking {
    val dir = Files.createTempDirectory("skip-en-title-test").toFile()
    try {
      val requestedUrls = mutableListOf<String>()
      val engine = object : HttpClientEngineBase("fake-tmdb-no-en-spam") {
        override val dispatcher: CoroutineDispatcher = Dispatchers.Unconfined
        override val config: HttpClientEngineConfig = HttpClientEngineConfig()

        @OptIn(io.ktor.utils.io.InternalAPI::class)
        override suspend fun execute(data: HttpRequestData): HttpResponseData {
          val path = data.url.encodedPath
          val lang = data.url.parameters["language"].orEmpty()
          val append = data.url.parameters["append_to_response"].orEmpty()
          requestedUrls += "$path?lang=$lang&append=$append"
          val body = when {
            path.startsWith("/3/watch/providers/") -> json.encodeToString(
              TmdbWatchProvidersListResponse(listOf(TmdbWatchProviderListItem(8, "Netflix", displayPriority = 1))),
            )
            path.startsWith("/3/discover/") -> json.encodeToString(
              TmdbDiscoverResponse(
                results = if (path.endsWith("/movie") && data.url.parameters["with_origin_country"] == null && data.url.parameters["with_release_type"] == null && data.url.parameters["primary_release_date.gte"] == null) {
                  listOf(
                    TmdbDiscoverItem(
                      id = 550,
                      mediaType = "movie",
                      title = "Dövüş Kulübü",
                      originalTitle = "Fight Club",
                      originalLanguage = "en",
                      releaseDate = "1999-10-15",
                      genreIds = listOf(18),
                      voteCount = 2000,
                      popularity = 100.0,
                    ),
                  )
                } else {
                  emptyList()
                },
              ),
            )
            path == "/3/trending/all/day" -> json.encodeToString(TmdbDiscoverResponse())
            path == "/3/movie/550" -> json.encodeToString(
              TmdbDetailResponse(
                id = 550,
                title = "Dövüş Kulübü",
                originalTitle = "Fight Club",
                originalLanguage = "en",
                overview = "Türkçe özet mevcut.",
                releaseDate = "1999-10-15",
                genres = listOf(TmdbGenreDto(18, "Dram")),
                credits = TmdbCreditsDto(
                  cast = listOf(TmdbCastMemberDto(id = 1, name = "Brad Pitt", order = 0)),
                  crew = listOf(TmdbCrewMemberDto(id = 2, name = "David Fincher", job = "Director")),
                ),
                images = TmdbImagesDto(
                  backdrops = listOf(TmdbImageAsset("/bg550.jpg", iso6391 = null, aspectRatio = 1.778, width = 1920)),
                ),
                watchProviders = TmdbWatchProvidersSection(
                  results = mapOf("TR" to TmdbCountryWatchProviders(flatrate = listOf(TmdbProviderRef(8, "Netflix")))),
                ),
              ),
            )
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
            listOf(ProviderMapEntry("netflix", "com.netflix.ninja", name = "Netflix", tmdbProviderIds = listOf(8), logoPath = "/logo.png")),
          ),
          tmdbClient = TmdbClient(HttpClient(engine), apiKey = "test-key"),
          clearLogoManager = null,
          historyStore = CatalogHistoryStore(dir),
        )
        builder.build(
          installedPackages = setOf("com.netflix.ninja"),
          preferredDockIds = listOf("netflix"),
          hiddenAppIds = emptySet(),
          tvData = TvReadResult(),
          selectedPlatformIds = listOf("netflix"),
          languageChoices = SetupLanguageChoices(
            uiLanguage = "tr",
            titleLanguage = "original",
            logoLanguage = "original",
            summaryLanguage = "tr",
          ),
          nowMs = Instant.parse("2026-11-18T12:00:00Z").toEpochMilli(),
        )

        val movie550Calls = requestedUrls.filter { it.startsWith("/3/movie/550?") }
        assertEquals(listOf("/3/movie/550?lang=tr-TR&append=images,videos,watch/providers,credits"), movie550Calls)
      } finally {
        Locale.setDefault(prevLocale)
      }
    } finally {
      dir.deleteRecursively()
    }
  }
}
