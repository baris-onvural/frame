package app.frame.launcher.data.live

import app.frame.launcher.data.ProviderMapRepository
import app.frame.launcher.data.SetupLanguageChoices
import app.frame.launcher.data.model.AppEntry
import app.frame.launcher.data.model.LiveCatalog
import app.frame.launcher.data.model.MediaItem
import app.frame.launcher.data.model.ProviderMapEntry
import app.frame.launcher.data.tmdb.TmdbClient
import app.frame.launcher.data.tmdb.TmdbDiscoverItem
import app.frame.launcher.data.tmdb.TmdbDiscoverResponse
import app.frame.launcher.data.tmdb.TmdbImageAsset
import app.frame.launcher.data.tmdb.TmdbImagesDto
import app.frame.launcher.data.tmdb.TmdbDetailResponse
import app.frame.launcher.data.tv.TvReadResult
import app.frame.launcher.domain.rules.LiveDataRules
import app.frame.launcher.ui.onboarding.activeReelCutTimes
import app.frame.launcher.ui.onboarding.computeIntroReelCutSize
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
import io.ktor.utils.io.ByteReadChannel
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
import java.io.File
import java.nio.file.Files

class IntroReelPackageTest {

  private fun input(
    id: Int,
    mediaType: String = "movie",
    title: String = "Title $id",
    lang: String = "en",
    year: String = "2024",
    backdropPath: String = "/bg_$id.jpg",
  ) = IntroReelInput(
    mediaType = mediaType,
    tmdbId = id,
    slateTitle = title,
    slateTitleLanguageTag = lang,
    year = year,
    backdropPath = backdropPath,
  )

  private fun writeMarkerJpeg(destFile: File, marker: String): Boolean {
    destFile.parentFile?.mkdirs()
    destFile.writeBytes("BAKED:$marker".toByteArray(Charsets.UTF_8))
    return true
  }

  private fun isMarkerValid(file: File): Boolean =
    file.isFile && file.length() > 0L && file.readText(Charsets.UTF_8).startsWith("BAKED:")

  @Test
  fun builderEnforcesDistinctnessOrderAndOriginalTitleRule() = runBlocking {
    val root = Files.createTempDirectory("intro-reel-pkg-order").toFile()
    val filesDir = File(root, "files").apply { mkdirs() }
    val cacheDir = File(root, "cache").apply { mkdirs() }
    // Legacy dirs that should be cleaned up once
    val legacySrc = File(cacheDir, "onboarding_reel_src").apply { mkdirs() }
    File(legacySrc, "old.jpg").writeText("stale")
    val legacyV1 = File(cacheDir, "onboarding_reel_v1").apply { mkdirs() }
    File(legacyV1, "old.jpg").writeText("stale")

    try {
      val store = IntroReelStore(
        filesDir = filesDir,
        cacheDir = cacheDir,
        cutBaker = { bytes, w, h, p, dest ->
          writeMarkerJpeg(dest, "${bytes.decodeToString()}:$w:$h:$p")
        },
        imageHeaderValid = ::isMarkerValid,
      )

      val inputs = listOf(
        input(101, "movie", "Masum", "tr", "2017", "/bg101.jpg"),
        // Duplicate (movie, 101) should be skipped
        input(101, "movie", "Masum Dup", "tr", "2017", "/bg101_dup.jpg"),
        // Same numeric ID but TV series -> distinct!
        input(101, "tv", "Series 101", "en", "2020", "/bg101_tv.jpg"),
        // Invalid mediaType / blank backdrop -> skipped
        IntroReelInput("video", 999, "YT Clip", "en", "2024", "/bg999.jpg"),
        input(102, "movie", "Blank Backdrop", "en", "2024", ""),
      ) + (103..120).map { id -> input(id, "movie", "Film $id") }

      val manifest = store.buildPackage(
        inputs = inputs,
        fetchSourceBytes = { path -> "SRC:$path".toByteArray(Charsets.UTF_8) },
      )

      assertNotNull(manifest)
      manifest!!
      assertEquals(1, manifest.version)
      assertEquals(12, manifest.cutCount)
      assertEquals(12, manifest.cuts.size)
      assertEquals(listOf("movie:101", "tv:101") + (103..112).map { "movie:$it" }, manifest.cuts.map { it.tmdbKey })
      assertEquals("Masum", manifest.cuts[0].slateTitle)
      assertEquals("2017", manifest.cuts[0].year)
      assertTrue(store.manifestFile.isFile)
      assertFalse("Legacy onboarding_reel_src must be deleted", legacySrc.exists())
      assertFalse("Legacy onboarding_reel_v1 must be deleted", legacyV1.exists())
      for (cut in manifest.cuts) {
        assertTrue("Baked JPEG missing: ${cut.fileName}", store.cutFile(cut.fileName).isFile)
      }
    } finally {
      root.deleteRecursively()
    }
  }

  @Test
  fun catalogSelectionPreservesDistinctnessRoundRobinAndOriginalTitleRule() {
    val items = listOf(
      MediaItem(
        id = "wn_1",
        title = "Parazit",
        englishTitle = "Parasite",
        originalTitle = "기생충",
        originalLanguage = "ko",
        kind = LiveDataRules.KIND_MOVIE,
        year = "2019",
        genre = "Drama",
        dur = "2h 12m",
        backdropPath = "/wn1.jpg",
        line = "",
        logoPath = null,
        link = "",
        progress = 0.4f,
        primaryAppId = "netflix",
        tmdbId = 496243,
        mediaType = "movie",
        homeReason = LiveDataRules.REASON_WATCH_NEXT,
      ),
      MediaItem(
        id = "tr_dup",
        title = "Parasite",
        originalTitle = "기생충",
        originalLanguage = "ko",
        kind = LiveDataRules.KIND_MOVIE,
        year = "2019",
        genre = "Drama",
        dur = "2h 12m",
        backdropPath = "/wn1.jpg",
        line = "",
        logoPath = null,
        link = "",
        primaryAppId = "prime",
        tmdbId = 496243,
        mediaType = "movie",
        homeReason = LiveDataRules.REASON_TRENDING,
      ),
      MediaItem(
        id = "tr_2",
        title = "Fallen Leaves",
        originalTitle = "Kuolleet lehdet",
        originalLanguage = "fi",
        originalTitleLanguageTag = "fi",
        kind = LiveDataRules.KIND_MOVIE,
        year = "2023",
        genre = "Drama",
        dur = "1h 21m",
        backdropPath = "/tr2.jpg",
        line = "",
        logoPath = null,
        link = "",
        primaryAppId = "prime",
        tmdbId = 986280,
        mediaType = "movie",
        homeReason = LiveDataRules.REASON_TRENDING,
      ),
      MediaItem(
        id = "yt_clip",
        title = "YT Video",
        kind = LiveDataRules.KIND_TRAILER,
        year = "2026",
        genre = "",
        dur = "10m",
        backdropPath = "/yt.jpg",
        line = "",
        logoPath = null,
        link = "",
        primaryAppId = "youtube",
        tmdbMatched = false,
      ),
    ) + (1..4).flatMap { i ->
      listOf(
        MediaItem(
          id = "nf_new_$i",
          title = "NF New $i",
          originalTitle = "NF New $i",
          originalLanguage = "en",
          kind = LiveDataRules.KIND_MOVIE,
          year = "2026",
          genre = "Drama",
          dur = "1h 40m",
          backdropPath = "/nf_$i.jpg",
          line = "",
          logoPath = null,
          link = "",
          primaryAppId = "netflix",
          tmdbId = 3000 + i,
          mediaType = "movie",
          homeReason = LiveDataRules.REASON_NEW,
        ),
        MediaItem(
          id = "pv_new_$i",
          title = "PV New $i",
          originalTitle = "PV New $i",
          originalLanguage = "en",
          kind = LiveDataRules.KIND_SERIES,
          year = "2026",
          genre = "Drama",
          dur = "1 season",
          backdropPath = "/pv_$i.jpg",
          line = "",
          logoPath = null,
          link = "",
          primaryAppId = "prime",
          tmdbId = 4000 + i,
          mediaType = "tv",
          homeReason = LiveDataRules.REASON_NEW,
        ),
      )
    }

    val catalog = LiveCatalog(
      languageTag = "tr-TR",
      apps = listOf(
        AppEntry("netflix", "Netflix", "Streaming", "com.netflix.ninja", null, itemIds = items.filter { it.primaryAppId == "netflix" }.map { it.id }),
        AppEntry("prime", "Prime Video", "Streaming", "com.amazon.amazonvideo.livingroom", null, itemIds = items.filter { it.primaryAppId == "prime" }.map { it.id }),
        AppEntry("youtube", "YouTube", "Video", "com.google.android.youtube.tv", null, itemIds = listOf("yt_clip")),
      ),
      items = items,
      homeItemIds = listOf("wn_1", "tr_dup", "tr_2"),
    )

    val dir = Files.createTempDirectory("catalog-reel-select").toFile()
    try {
      val builder = LiveCatalogBuilder(
        providerMapRepository = ProviderMapRepository(
          listOf(
            ProviderMapEntry("netflix", "com.netflix.ninja", name = "Netflix", tmdbProviderIds = listOf(8), logoPath = "/logo.png"),
            ProviderMapEntry("prime", "com.amazon.amazonvideo.livingroom", name = "Prime Video", tmdbProviderIds = listOf(119), logoPath = "/logo.png"),
          ),
        ),
        tmdbClient = TmdbClient(HttpClient(object : HttpClientEngineBase("noop") {
          override val dispatcher: CoroutineDispatcher = Dispatchers.Unconfined
          override val config: HttpClientEngineConfig = HttpClientEngineConfig()
          @OptIn(io.ktor.utils.io.InternalAPI::class)
          override suspend fun execute(data: HttpRequestData): HttpResponseData {
            error("No network expected")
          }
        })),
        clearLogoManager = null,
        historyStore = CatalogHistoryStore(dir),
      )

      val selected = builder.selectCatalogReelInputs(catalog, includeInProgress = true, limit = 12)
      // 1 Watch Next + 1 Trending (dup skipped) + 8 New = 10 distinct
      assertEquals(10, selected.size)
      assertEquals(10, selected.map { it.tmdbKey }.distinct().size)
      assertEquals("Parasite", selected[0].slateTitle)
      assertEquals("en", selected[0].slateTitleLanguageTag)
      assertEquals("Kuolleet lehdet", selected[1].slateTitle)
      assertEquals("fi", selected[1].slateTitleLanguageTag)
    } finally {
      dir.deleteRecursively()
    }
  }

  @Test
  fun resolveSetupReelInputsFetchesEnglishTitleForNonLatinOriginalTitle() = runBlocking {
    val dir = Files.createTempDirectory("setup-reel-nonlatin").toFile()
    val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    try {
      val engine = object : HttpClientEngineBase("fake-nonlatin") {
        override val dispatcher: CoroutineDispatcher = Dispatchers.Unconfined
        override val config: HttpClientEngineConfig = HttpClientEngineConfig()

        @OptIn(io.ktor.utils.io.InternalAPI::class)
        override suspend fun execute(data: HttpRequestData): HttpResponseData {
          val path = data.url.encodedPath
          val q = data.url.parameters
          val body = when {
            path == "/3/trending/all/day" -> json.encodeToString(
              TmdbDiscoverResponse(
                page = 1,
                results = listOf(
                  TmdbDiscoverItem(
                    id = 496243,
                    mediaType = "movie",
                    title = "Parazit",
                    originalTitle = "기생충",
                    originalLanguage = "ko",
                    releaseDate = "2019-05-30",
                    voteCount = 5000,
                    popularity = 100.0,
                  ),
                ),
                totalPages = 1,
              ),
            )
            path.startsWith("/3/discover/") -> json.encodeToString(TmdbDiscoverResponse(page = 1, results = emptyList(), totalPages = 1))
            path == "/3/movie/496243/images" -> json.encodeToString(
              TmdbImagesDto(backdrops = listOf(TmdbImageAsset("/parasite_textless.jpg", null, 1.78, 1920, 1080))),
            )
            path == "/3/movie/496243" && q["language"] == "en-US" -> json.encodeToString(
              TmdbDetailResponse(
                id = 496243,
                title = "Parasite",
                originalTitle = "기생충",
                originalLanguage = "ko",
                releaseDate = "2019-05-30",
              ),
            )
            else -> "{}"
          }
          return HttpResponseData(
            statusCode = HttpStatusCode.OK,
            requestTime = io.ktor.util.date.GMTDate(),
            headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
            version = HttpProtocolVersion.HTTP_1_1,
            body = ByteReadChannel(body.encodeToByteArray()),
            callContext = callContext(),
          )
        }
      }

      val builder = LiveCatalogBuilder(
        providerMapRepository = ProviderMapRepository(listOf(ProviderMapEntry("netflix", "com.netflix.ninja", name = "Netflix", tmdbProviderIds = listOf(8), logoPath = "/logo.png"))),
        tmdbClient = TmdbClient(HttpClient(engine), apiKey = "key"),
        clearLogoManager = null,
        historyStore = CatalogHistoryStore(dir),
      )
      val session = builder.prepareListsAndPlan(
        installedPackages = setOf("com.netflix.ninja"),
        preferredDockIds = listOf("netflix"),
        hiddenAppIds = emptySet(),
        tvData = TvReadResult(),
        selectedPlatformIds = listOf("netflix"),
        languageChoices = SetupLanguageChoices("tr", "original", "original", "tr"),
        hasTvListingsPermission = false,
        regionPrioritiesOverride = mapOf(8 to 1),
        forSetupReady = true,
      )
      val inputs = builder.resolveSetupReelInputs(session)
      assertEquals(1, inputs.size)
      assertEquals("Parasite", inputs[0].slateTitle)
      assertEquals("en", inputs[0].slateTitleLanguageTag)
    } finally {
      dir.deleteRecursively()
    }
  }

  @Test
  fun atomicSwapLeavesOldManifestOnIncompleteBuild() = runBlocking {
    val root = Files.createTempDirectory("intro-reel-atomic").toFile()
    val filesDir = File(root, "files").apply { mkdirs() }
    try {
      val v1Store = IntroReelStore(
        filesDir = filesDir,
        cutBaker = { bytes, w, h, p, dest ->
          writeMarkerJpeg(dest, "${bytes.decodeToString()}:$w:$h:$p")
        },
        imageHeaderValid = ::isMarkerValid,
      )
      val v1 = v1Store.buildPackage(
        inputs = (1..4).map { input(it, title = "V1 Film $it") },
        fetchSourceBytes = { path -> "SRC:$path".toByteArray(Charsets.UTF_8) },
      )
      assertNotNull(v1)
      assertEquals(1, v1!!.version)
      val v1ManifestBytes = v1Store.manifestFile.readText(Charsets.UTF_8)

      var failOnThird = 0
      val failingStore = IntroReelStore(
        filesDir = filesDir,
        cutBaker = { bytes, w, h, p, dest ->
          failOnThird++
          if (failOnThird == 3) {
            false
          } else {
            writeMarkerJpeg(dest, "${bytes.decodeToString()}:$w:$h:$p")
          }
        },
        imageHeaderValid = ::isMarkerValid,
      )
      val v2 = failingStore.buildPackage(
        inputs = (10..13).map { input(it, title = "V2 Film $it") },
        fetchSourceBytes = { path -> "SRC:$path".toByteArray(Charsets.UTF_8) },
      )
      assertNull("Incomplete build must return null", v2)
      assertFalse("Staging dir must be cleaned up", File(filesDir, IntroReelStore.TMP_DIR_NAME).exists())

      val after = failingStore.readManifest()
      assertNotNull(after)
      assertEquals(1, after!!.version)
      assertEquals(v1ManifestBytes, failingStore.manifestFile.readText(Charsets.UTF_8))
      for (cut in after.cuts) {
        assertTrue("Old cut file must stay intact", failingStore.cutFile(cut.fileName).isFile)
      }
    } finally {
      root.deleteRecursively()
    }
  }

  @Test
  fun reusesMatchingBakedFilesAndSkipsUnchangedSelection() = runBlocking {
    val root = Files.createTempDirectory("intro-reel-reuse").toFile()
    val filesDir = File(root, "files").apply { mkdirs() }
    try {
      val fetchedPaths = mutableListOf<String>()
      val bakedIds = mutableListOf<String>()
      val store = IntroReelStore(
        filesDir = filesDir,
        cutBaker = { bytes, w, h, p, dest ->
          bakedIds += bytes.decodeToString()
          writeMarkerJpeg(dest, "${bytes.decodeToString()}:$w:$h:$p")
        },
        imageHeaderValid = ::isMarkerValid,
      )

      val initialInputs = (1..4).map { input(it, title = "Film $it", backdropPath = "/bg_$it.jpg") }
      val v1 = store.buildPackage(
        inputs = initialInputs,
        fetchSourceBytes = { path ->
          fetchedPaths += path
          "SRC:$path".toByteArray(Charsets.UTF_8)
        },
      )
      assertNotNull(v1)
      assertEquals(1, v1!!.version)
      assertEquals(4, fetchedPaths.size)
      assertEquals(4, bakedIds.size)

      // 1. Unchanged selection -> complete no-op
      fetchedPaths.clear()
      bakedIds.clear()
      val same = store.buildPackage(
        inputs = initialInputs,
        fetchSourceBytes = { path ->
          fetchedPaths += path
          "SRC:$path".toByteArray(Charsets.UTF_8)
        },
      )
      assertEquals(1, same?.version)
      assertTrue("Unchanged selection must not fetch", fetchedPaths.isEmpty())
      assertTrue("Unchanged selection must not bake", bakedIds.isEmpty())

      // 2. Replace only cut 0 while cuts 1..3 keep same (title, backdropPath, size, p)
      fetchedPaths.clear()
      bakedIds.clear()
      val updatedInputs = listOf(input(99, title = "New Film 99", backdropPath = "/bg_99.jpg")) + initialInputs.drop(1)
      val v2 = store.buildPackage(
        inputs = updatedInputs,
        fetchSourceBytes = { path ->
          fetchedPaths += path
          "SRC:$path".toByteArray(Charsets.UTF_8)
        },
      )
      assertNotNull(v2)
      assertEquals(2, v2!!.version)
      assertEquals(listOf("/bg_99.jpg"), fetchedPaths)
      assertEquals(listOf("SRC:/bg_99.jpg"), bakedIds)

      // 3. Changing cut count from 4 -> 3 changes oSize(1) & oSize(2) and p_1/p_2,
      // while cut 0 (k=0, p=0) keeps the same size and p -> only cuts 1..2 re-bake!
      fetchedPaths.clear()
      bakedIds.clear()
      val (w0For4, h0For4) = computeIntroReelCutSize(0, 4)
      val (w0For3, h0For3) = computeIntroReelCutSize(0, 3)
      assertEquals(w0For4 to h0For4, w0For3 to h0For3)
      val v3 = store.buildPackage(
        inputs = updatedInputs.take(3),
        fetchSourceBytes = { path ->
          fetchedPaths += path
          "SRC:$path".toByteArray(Charsets.UTF_8)
        },
      )
      assertNotNull(v3)
      assertEquals(3, v3!!.version)
      assertEquals(listOf("/bg_2.jpg", "/bg_3.jpg"), fetchedPaths)
    } finally {
      root.deleteRecursively()
    }
  }

  @Test
  fun playbackDropsMissingAndUndecodableCutsWithoutRepeating() = runBlocking {
    val root = Files.createTempDirectory("intro-reel-playback").toFile()
    val filesDir = File(root, "files").apply { mkdirs() }
    try {
      val store = IntroReelStore(
        filesDir = filesDir,
        cutBaker = { bytes, w, h, p, dest ->
          writeMarkerJpeg(dest, "${bytes.decodeToString()}:$w:$h:$p")
        },
        imageHeaderValid = ::isMarkerValid,
      )
      val manifest = store.buildPackage(
        inputs = (1..8).map { input(it, title = "Cut $it") },
        fetchSourceBytes = { path -> "SRC:$path".toByteArray(Charsets.UTF_8) },
      )!!

      // Delete cut 1 (missing file) and corrupt cut 5 (header invalid)
      val missingFileName = manifest.cuts[1].fileName
      val corruptFileName = manifest.cuts[5].fileName
      assertTrue(store.cutFile(missingFileName).delete())
      store.cutFile(corruptFileName).writeText("NOT_A_JPEG")

      val plan = store.prepareBeforeT0(
        gateCount = 4,
        decodeBitmap = { file -> if (isMarkerValid(file)) file.name else null },
      )

      assertEquals(IntroReelPlaybackSource.PACKAGE, plan.source)
      assertEquals(manifest.version, plan.version)
      assertEquals(listOf(missingFileName, corruptFileName), plan.dropped)
      assertEquals(6, plan.cuts.size)
      assertEquals(listOf("movie:1", "movie:3", "movie:4", "movie:5", "movie:7", "movie:8"), plan.cuts.map { it.tmdbKey })
      assertEquals(plan.cuts.size, plan.cuts.map { it.tmdbKey }.distinct().size)
      assertEquals(4, plan.preDecoded.size)
      assertEquals(listOf(0, 1, 2, 3), plan.preDecoded.keys.toList())
      assertEquals(6, activeReelCutTimes(plan.cuts.size).size)
    } finally {
      root.deleteRecursively()
    }
  }

  @Test
  fun playbackWithoutManifestEntersImagelessMode() = runBlocking {
    val root = Files.createTempDirectory("intro-reel-empty").toFile()
    val filesDir = File(root, "files").apply { mkdirs() }
    try {
      val store = IntroReelStore(
        filesDir = filesDir,
        imageHeaderValid = ::isMarkerValid,
      )
      val plan = store.prepareBeforeT0(
        decodeBitmap = { it.name },
      )
      assertEquals(IntroReelPlaybackSource.NONE, plan.source)
      assertEquals(0, plan.version)
      assertTrue(plan.cuts.isEmpty())
      assertTrue(plan.preDecoded.isEmpty())
      assertTrue(plan.dropped.isEmpty())
      assertEquals(0, activeReelCutTimes(plan.cuts.size).size)
    } finally {
      root.deleteRecursively()
    }
  }
}
