package app.frame.launcher.data

import app.frame.launcher.data.live.CatalogHistoryStore
import app.frame.launcher.data.live.LiveCatalogBuilder
import app.frame.launcher.data.model.MediaItem
import app.frame.launcher.data.model.ProviderMapEntry
import app.frame.launcher.data.tmdb.TmdbClient
import app.frame.launcher.data.tmdb.TmdbCountryWatchProviders
import app.frame.launcher.data.tmdb.TmdbCreditsDto
import app.frame.launcher.data.tmdb.TmdbDetailResponse
import app.frame.launcher.data.tmdb.TmdbGenreDto
import app.frame.launcher.data.tmdb.TmdbImageAsset
import app.frame.launcher.data.tmdb.TmdbImagesDto
import app.frame.launcher.data.tmdb.TmdbProviderRef
import app.frame.launcher.data.tmdb.TmdbWatchProvidersSection
import app.frame.launcher.domain.rules.CinemaSlateRules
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
import java.util.Locale
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GenreTableAndLanguageRulesTest {

  private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

  private fun loadCommittedGenresAsset(): GenreTable {
    val candidates = listOf(
      File("app/src/main/assets/genres.json"),
      File("src/main/assets/genres.json"),
    )
    val file = candidates.firstOrNull { it.isFile }
      ?: error("Bundled genres.json not found in ${candidates.map { it.absolutePath }}")
    return GenreTable.parse(file.readText(Charsets.UTF_8))
  }

  @Test
  fun bundledGenresAssetContainsEnglishAndTurkishWithTdkNormalization() {
    val table = loadCommittedGenresAsset()
    assertTrue(table.hasLanguage("en"))
    assertTrue(table.hasLanguage("tr"))
    assertEquals("Drama · Thriller", table.resolveGenreString(listOf(18, 53), "movie", "en"))
    assertEquals("Dram · Gerilim", table.resolveGenreString(listOf(18, 53), "movie", "tr"))
    assertEquals("Bilim Kurgu", table.resolveGenreString(listOf(878), "movie", "tr"))
    assertEquals("Bilim Kurgu ve Fantastik", table.resolveGenreString(listOf(10765), "tv", "tr"))
  }

  @Test
  fun genresAndSlateFollowInterfaceLanguageWhileSummaryFollowsSummarySetting() = runBlocking {
    val dir = Files.createTempDirectory("genre-interface-lang-test").toFile()
    val prevLocale = Locale.getDefault()
    Locale.setDefault(Locale.forLanguageTag("tr-TR"))
    try {
      val genreTable = loadCommittedGenresAsset()
      val providers = listOf(
        ProviderMapEntry("netflix", "com.netflix.ninja", name = "Netflix", tmdbProviderIds = listOf(8), logoPath = "/logo.png"),
      )
      val engine = object : HttpClientEngineBase("fake-tmdb-genres") {
        override val dispatcher: CoroutineDispatcher = Dispatchers.Unconfined
        override val config: HttpClientEngineConfig = HttpClientEngineConfig()

        @OptIn(io.ktor.utils.io.InternalAPI::class)
        override suspend fun execute(data: HttpRequestData): HttpResponseData {
          val path = data.url.encodedPath
          val lang = data.url.parameters["language"].orEmpty()
          val body = when {
            path == "/3/movie/101" -> json.encodeToString(
              TmdbDetailResponse(
                id = 101,
                title = if (lang.startsWith("tr")) "Başlık TR" else "Title EN",
                originalTitle = "Original FI",
                originalLanguage = "fi",
                overview = if (lang.startsWith("tr")) "Türkçe özet" else "English overview",
                // TMDB returns genres in the Summary language (Turkish!), which Interface=en must ignore.
                genres = listOf(TmdbGenreDto(18, "Dram"), TmdbGenreDto(53, "Gerilim")),
                credits = TmdbCreditsDto(),
                images = TmdbImagesDto(
                  backdrops = listOf(TmdbImageAsset("/bg.jpg", iso6391 = null, aspectRatio = 1.778, width = 1920)),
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

      val builder = LiveCatalogBuilder(
        providerMapRepository = ProviderMapRepository(providers),
        tmdbClient = TmdbClient(HttpClient(engine), apiKey = "test-key"),
        clearLogoManager = null,
        historyStore = CatalogHistoryStore(dir),
        genreTable = genreTable,
      )

      val item = MediaItem(
        id = "movie_101",
        title = "Title EN",
        kind = "movie",
        year = "2025",
        genre = "Dram · Gerilim", // Stale Summary-language genre fallback
        genreIds = listOf(18, 53),
        dur = "100 min",
        backdropPath = "/bg.jpg",
        line = "",
        logoPath = null,
        link = "",
        primaryAppId = "netflix",
        alsoAppIds = listOf("netflix"),
        tmdbMatched = true,
        tmdbId = 101,
        mediaType = "movie",
        originalLanguage = "fi",
      )

      // Slate resolves genres by ID in Interface language even when item.genre held Turkish text.
      val enSlate = CinemaSlateRules.kindAndGenres(
        resolveString = { "Movie" },
        item = item,
        uiLanguageTag = "en",
        genreTable = genreTable,
      )
      assertEquals("MOVIE · DRAMA · THRILLER", enSlate)

      val trSlate = CinemaSlateRules.kindAndGenres(
        resolveString = { "Film" },
        item = item,
        uiLanguageTag = "tr",
        genreTable = genreTable,
      )
      assertEquals("FİLM · DRAM · GERİLİM", trSlate)

      // Person search enrichment fetches overview in Summary ("tr-TR"), title in Title ("en-US"),
      // and resolves genres by ID in Interface ("en").
      val choices = SetupLanguageChoices(
        uiLanguage = "en",
        titleLanguage = "global",
        logoLanguage = "original",
        summaryLanguage = "tr",
      )
      val (enriched, _) = builder.enrichPersonResultItems(
        items = listOf(item.copy(line = "", title = "Old")),
        installedPackages = setOf("com.netflix.ninja"),
        dockAppOrder = listOf("netflix"),
        choices = choices,
        regionPriorities = mapOf(8 to 1),
        nowMs = Instant.parse("2026-11-18T12:00:00Z").toEpochMilli(),
      )
      val enrichedItem = enriched.single()
      assertEquals("Title EN", enrichedItem.title)
      assertEquals("Türkçe özet", enrichedItem.line)
      assertEquals("Drama · Thriller", enrichedItem.genre)
      assertEquals(listOf(18, 53), enrichedItem.genreIds)
    } finally {
      Locale.setDefault(prevLocale)
      dir.deleteRecursively()
    }
  }
}
