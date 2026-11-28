package app.frame.launcher.data.live

import app.frame.launcher.data.LanguagePreferencesRules
import app.frame.launcher.data.ProviderMapRepository
import app.frame.launcher.data.SetupLanguageChoices
import app.frame.launcher.data.model.AppEntry
import app.frame.launcher.data.model.LiveCatalog
import app.frame.launcher.data.model.MediaItem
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
import app.frame.launcher.data.tmdb.TmdbWatchProviderListItem
import app.frame.launcher.data.tmdb.TmdbWatchProvidersListResponse
import app.frame.launcher.data.tmdb.TmdbWatchProvidersSection
import app.frame.launcher.data.trakt.TraktUserData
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScenarioOrderTest {

  private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

  private data class RecordedRequest(
    val path: String,
    val lang: String?,
    val append: String?,
    val providers: String?,
  )

  private fun buildTestHarness(
    dir: File,
    requests: MutableList<RecordedRequest>,
    providers: List<ProviderMapEntry>,
    moviesByProvider: Map<String, List<TmdbDiscoverItem>>,
  ): LiveCatalogBuilder {
    val engine = object : HttpClientEngineBase("fake-tmdb-scenario") {
      override val dispatcher: CoroutineDispatcher = Dispatchers.Unconfined
      override val config: HttpClientEngineConfig = HttpClientEngineConfig()

      @OptIn(io.ktor.utils.io.InternalAPI::class)
      override suspend fun execute(data: HttpRequestData): HttpResponseData {
        val path = data.url.encodedPath
        val q = data.url.parameters
        val lang = q["language"]
        val append = q["append_to_response"]
        val provParam = q["with_watch_providers"]
        requests += RecordedRequest(path = path, lang = lang, append = append, providers = provParam)

        val body = when {
          path.startsWith("/3/watch/providers/") -> json.encodeToString(
            TmdbWatchProvidersListResponse(
              providers.flatMap { e -> e.tmdbProviderIds.map { pid -> TmdbWatchProviderListItem(pid, e.name, displayPriority = 1) } },
            ),
          )
          path.startsWith("/3/discover/movie") -> {
            val isNewOrLocal = q["release_date.gte"] != null ||
              q["primary_release_date.gte"] != null ||
              q["with_origin_country"] != null
            val provKey = provParam.orEmpty()
            val results = if (isNewOrLocal) emptyList() else moviesByProvider[provKey].orEmpty()
            json.encodeToString(TmdbDiscoverResponse(page = 1, results = results, totalPages = 1))
          }
          path.startsWith("/3/discover/tv") || path == "/3/trending/all/day" ->
            json.encodeToString(TmdbDiscoverResponse(page = 1, results = emptyList(), totalPages = 1))
          path.endsWith("/images") -> {
            json.encodeToString(
              TmdbImagesDto(
                logos = listOf(TmdbImageAsset("/logo_${lang ?: "en"}.png", iso6391 = "en", aspectRatio = 2.0, width = 400)),
                backdrops = listOf(TmdbImageAsset("/bg.jpg", iso6391 = null, aspectRatio = 1.778, width = 1920)),
              ),
            )
          }
          path.startsWith("/3/movie/") || path.startsWith("/3/tv/") -> {
            val id = path.split('/')[3].toInt()
            val prefix = when {
              lang?.startsWith("tr") == true -> "TR"
              lang?.startsWith("de") == true -> "DE"
              else -> "EN"
            }
            json.encodeToString(
              TmdbDetailResponse(
                id = id,
                title = "$prefix Title $id",
                name = "$prefix Title $id",
                originalTitle = "Original $id",
                originalName = "Original $id",
                originalLanguage = "en",
                overview = "$prefix Overview $id",
                genres = listOf(TmdbGenreDto(18, "Drama")),
                credits = TmdbCreditsDto(),
                images = TmdbImagesDto(
                  logos = listOf(TmdbImageAsset("/logo_$id.png", iso6391 = "en", aspectRatio = 2.0, width = 400)),
                  backdrops = listOf(TmdbImageAsset("/bg_$id.jpg", iso6391 = null, aspectRatio = 1.778, width = 1920)),
                ),
                watchProviders = TmdbWatchProvidersSection(
                  results = mapOf("TR" to TmdbCountryWatchProviders(flatrate = listOf(TmdbProviderRef(8, "Netflix"), TmdbProviderRef(119, "Prime Video")))),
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

    return LiveCatalogBuilder(
      providerMapRepository = ProviderMapRepository(providers),
      tmdbClient = TmdbClient(HttpClient(engine), apiKey = "test-key"),
      clearLogoManager = null,
      historyStore = CatalogHistoryStore(dir),
    )
  }

  private val sampleProviders = listOf(
    ProviderMapEntry("netflix", "com.netflix.ninja", name = "Netflix", tmdbProviderIds = listOf(8), logoPath = "/logo.png"),
    ProviderMapEntry("prime", "com.amazon.amazonvideo.livingroom", name = "Prime Video", tmdbProviderIds = listOf(119), logoPath = "/logo.png"),
  )

  private fun sampleMovies(): Map<String, List<TmdbDiscoverItem>> = mapOf(
    "8" to (1..12).map { i ->
      TmdbDiscoverItem(id = i, title = "M$i", originalLanguage = "en", voteCount = 200, popularity = 100.0 - i)
    },
    "119" to (101..112).map { i ->
      TmdbDiscoverItem(id = i, title = "P$i", originalLanguage = "en", voteCount = 200, popularity = 90.0 - (i - 100))
    },
  )

  @Test
  fun scenarioA_prepResolvesOnlyNow1To3BeforeReadyAndLanguageChangeOnlyRefetchesLanguageFields() = runBlocking {
    val dir = Files.createTempDirectory("scenario-a-test").toFile()
    val requests = mutableListOf<RecordedRequest>()
    val prevLocale = Locale.getDefault()
    Locale.setDefault(Locale.forLanguageTag("tr-TR"))
    try {
      val builder = buildTestHarness(dir, requests, sampleProviders, sampleMovies())
      val choicesEn = SetupLanguageChoices(
        uiLanguage = "en-US",
        logoLanguage = "en-US",
        titleLanguage = "en-US",
        summaryLanguage = "en-US",
      )
      val nowMs = Instant.parse("2026-11-18T12:00:00Z").toEpochMilli()

      val session = builder.prepareListsAndPlan(
        installedPackages = setOf("com.netflix.ninja"),
        preferredDockIds = listOf("netflix"),
        hiddenAppIds = emptySet(),
        tvData = TvReadResult(),
        selectedPlatformIds = listOf("netflix"),
        languageChoices = choicesEn,
        regionPrioritiesOverride = mapOf(8 to 1),
        nowMs = nowMs,
      )

      // Lists phase must not fetch any movie/tv details yet.
      assertTrue(requests.none { it.path.startsWith("/3/movie/") || it.path.startsWith("/3/tv/") })
      assertEquals(3, session.nowHeadSpecs.size)

      // Resolving Now 1–3 only touches those 3 TMDB IDs.
      builder.resolveSpecsSlice(session, session.nowHeadSpecs)
      val headIds = session.nowHeadSpecs.mapNotNull { it.tmdbId }.toSet()
      val fetchedDetailIds = requests
        .filter { it.path.startsWith("/3/movie/") }
        .map { it.path.split('/')[3].toInt() }
        .toSet()
      assertEquals(headIds, fetchedDetailIds)

      // Language change before Finish: re-fetches only language-dependent fields for Now 1–3 (no discover, no append).
      requests.clear()
      val choicesTr = SetupLanguageChoices(
        uiLanguage = "tr-TR",
        logoLanguage = "tr-TR",
        titleLanguage = "tr-TR",
        summaryLanguage = "tr-TR",
      )
      builder.refetchLanguageFieldsForSpecs(
        session = session,
        specs = session.nowHeadSpecs,
        newChoices = choicesTr,
        titleChanged = true,
        summaryChanged = true,
        logoChanged = true,
      )
      assertTrue("Discover must not run on language change", requests.none { it.path.startsWith("/3/discover/") })
      val baseDetailCalls = requests.filter { it.path.startsWith("/3/movie/") && !it.path.endsWith("/images") }
      assertEquals(3, baseDetailCalls.size)
      assertTrue("Language refresh must not request append_to_response", baseDetailCalls.all { it.append == null })
      assertEquals(3, requests.count { it.path.endsWith("/images") })

      val output = builder.materializeStagedOutput(session)
      val headItems = output.catalog.homeItemIds.take(3).map { id -> output.catalog.items.first { it.id == id } }
      assertTrue(headItems.all { it.title.startsWith("TR Title") && it.line.startsWith("TR Overview") })
    } finally {
      Locale.setDefault(prevLocale)
      dir.deleteRecursively()
    }
  }

  @Test
  fun scenarioC_staleRefreshSkipsSevenDayDetailCacheHits() = runBlocking {
    val dir = Files.createTempDirectory("scenario-c-test").toFile()
    val requests = mutableListOf<RecordedRequest>()
    val prevLocale = Locale.getDefault()
    Locale.setDefault(Locale.forLanguageTag("tr-TR"))
    try {
      val builder = buildTestHarness(dir, requests, sampleProviders.take(1), sampleMovies())
      val choices = LanguagePreferencesRules.defaultPreferences("en-US")
      val nowMs = Instant.parse("2026-11-18T12:00:00Z").toEpochMilli()

      val session1 = builder.prepareListsAndPlan(
        installedPackages = setOf("com.netflix.ninja"),
        preferredDockIds = listOf("netflix"),
        hiddenAppIds = emptySet(),
        tvData = TvReadResult(),
        selectedPlatformIds = listOf("netflix"),
        languageChoices = choices,
        regionPrioritiesOverride = mapOf(8 to 1),
        nowMs = nowMs,
      )
      builder.resolveSpecsSlice(session1, session1.nowHeadSpecs)
      val cachedCount = requests.count { it.path.startsWith("/3/movie/") }
      assertEquals(3, cachedCount)

      // Next sync within 7 days must skip cached details for Now 1–3 completely.
      requests.clear()
      val session2 = builder.prepareListsAndPlan(
        installedPackages = setOf("com.netflix.ninja"),
        preferredDockIds = listOf("netflix"),
        hiddenAppIds = emptySet(),
        tvData = TvReadResult(),
        selectedPlatformIds = listOf("netflix"),
        languageChoices = choices,
        regionPrioritiesOverride = mapOf(8 to 1),
        nowMs = nowMs + 60_000L,
      )
      builder.resolveSpecsSlice(session2, session2.nowHeadSpecs)
      assertEquals(0, requests.count { it.path.startsWith("/3/movie/") })
    } finally {
      Locale.setDefault(prevLocale)
      dir.deleteRecursively()
    }
  }

  @Test
  fun scenarioE_removeDropsImmediatelyAndAddFetchesOnlyAddedPlatform() = runBlocking {
    val dir = Files.createTempDirectory("scenario-e-test").toFile()
    val requests = mutableListOf<RecordedRequest>()
    val prevLocale = Locale.getDefault()
    Locale.setDefault(Locale.forLanguageTag("tr-TR"))
    try {
      val builder = buildTestHarness(dir, requests, sampleProviders, sampleMovies())
      val choices = SetupLanguageChoices("en-US", "en-US", "en-US", "en-US")
      val initialCatalog = LiveCatalog(
        region = "TR",
        languageTag = "en-US",
        languageSignature = LiveCatalogBuilder.catalogSignature(choices, hasTvListingsPermission = false),
        apps = listOf(
          AppEntry("netflix", "Netflix", "stream", "com.netflix.ninja", null, itemIds = listOf("n1", "shared")),
          AppEntry("prime", "Prime Video", "stream", "com.amazon.amazonvideo.livingroom", null, itemIds = listOf("p1", "shared")),
        ),
        items = listOf(
          MediaItem(id = "n1", title = "Netflix Only", kind = "Movie", year = "2025", genre = "Drama", dur = "100 min", backdropPath = "/n1.jpg", line = "", logoPath = null, link = "", primaryAppId = "netflix"),
          MediaItem(id = "p1", title = "Prime Only", kind = "Movie", year = "2025", genre = "Drama", dur = "100 min", backdropPath = "/p1.jpg", line = "", logoPath = null, link = "", primaryAppId = "prime"),
          MediaItem(id = "shared", title = "Both", kind = "Movie", year = "2025", genre = "Drama", dur = "100 min", backdropPath = "/s.jpg", line = "", logoPath = null, link = "", primaryAppId = "prime", alsoAppIds = listOf("netflix")),
        ),
        homeItemIds = listOf("p1", "n1", "shared"),
        regionProviderPriorities = mapOf(8 to 1, 119 to 2),
      )

      // Remove prime: zero network requests, prime channel gone, shared item reassigned to netflix.
      val afterRemove = builder.removePlatformsFromCatalog(initialCatalog, setOf("prime"))
      assertEquals(0, requests.size)
      assertEquals(listOf("netflix"), afterRemove.apps.map { it.id })
      assertEquals(listOf("n1", "shared"), afterRemove.items.map { it.id })
      assertEquals("netflix", afterRemove.items.first { it.id == "shared" }.primaryAppId)
      assertEquals(listOf("n1", "shared"), afterRemove.homeItemIds)

      // Add prime back: discover calls target ONLY prime provider id (119), never netflix (8),
      // and onHeadReady fires with channel head before tail completes.
      var headEmitted = false
      var headItemCount = 0
      val afterAdd = builder.fetchAndMaterializeAddedPlatforms(
        existingCatalog = afterRemove,
        addedEntries = listOf(sampleProviders[1]),
        installedPackages = setOf("com.netflix.ninja"),
        choices = choices,
        tvData = TvReadResult(),
        traktData = TraktUserData(),
        nowMs = Instant.parse("2026-11-18T12:00:00Z").toEpochMilli(),
        onHeadReady = { cat ->
          headEmitted = true
          headItemCount = cat.apps.first { it.id == "prime" }.itemIds.size
        },
      )
      assertTrue(headEmitted)
      assertEquals(1, headItemCount)
      val primeApp = afterAdd.apps.first { it.id == "prime" }
      assertTrue(primeApp.itemIds.size > 1)
      val discoverProviders = requests.filter { it.path.startsWith("/3/discover/") }.mapNotNull { it.providers }.toSet()
      assertEquals(setOf("119"), discoverProviders)
    } finally {
      Locale.setDefault(prevLocale)
      dir.deleteRecursively()
    }
  }
}
