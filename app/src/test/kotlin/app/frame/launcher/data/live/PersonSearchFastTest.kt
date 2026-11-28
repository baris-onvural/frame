package app.frame.launcher.data.live

import app.frame.launcher.data.ProviderMapRepository
import app.frame.launcher.data.SetupLanguageChoices
import app.frame.launcher.data.model.ProviderMapEntry
import app.frame.launcher.data.tmdb.TmdbClient
import app.frame.launcher.data.tmdb.TmdbCountryWatchProviders
import app.frame.launcher.data.tmdb.TmdbDetailResponse
import app.frame.launcher.data.tmdb.TmdbDiscoverItem
import app.frame.launcher.data.tmdb.TmdbDiscoverResponse
import app.frame.launcher.data.tmdb.TmdbGenreDto
import app.frame.launcher.data.tmdb.TmdbImageAsset
import app.frame.launcher.data.tmdb.TmdbImagesDto
import app.frame.launcher.data.tmdb.TmdbPersonCombinedCreditsResponse
import app.frame.launcher.data.tmdb.TmdbPersonCrewCreditItem
import app.frame.launcher.data.tmdb.TmdbProviderRef
import app.frame.launcher.data.tmdb.TmdbWatchProvidersSection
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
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
import java.util.concurrent.CopyOnWriteArrayList

class PersonSearchFastTest {

  private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

  private val trEntries = listOf(
    ProviderMapEntry("nuvio", "com.nuvio.app", name = "Nuvio", tmdbProviderIds = emptyList(), aggregator = true),
    ProviderMapEntry("netflix", "com.netflix.ninja", name = "Netflix", tmdbProviderIds = listOf(8), logoPath = "/logo.png"),
    ProviderMapEntry("disney", "com.disney.disneyplus", name = "Disney+", tmdbProviderIds = listOf(337), logoPath = "/logo.png"),
    ProviderMapEntry("prime", "com.amazon.amazonvideo.livingroom", name = "Prime Video", tmdbProviderIds = listOf(119), logoPath = "/logo.png"),
    ProviderMapEntry("appletv", "com.apple.atve.androidtv.appletv", name = "Apple TV+", tmdbProviderIds = listOf(2, 350), fallbackRegion = "US", logoPath = "/logo.png"),
    ProviderMapEntry("max", "com.wbd.stream", name = "HBO Max", tmdbProviderIds = listOf(1899), logoPath = "/logo.png"),
    ProviderMapEntry("tvplus", "com.turkcell.ott", name = "TV+", tmdbProviderIds = listOf(1904), logoPath = "/logo.png"),
  )

  private val defaultChoices = SetupLanguageChoices(
    uiLanguage = "tr",
    titleLanguage = "original",
    logoLanguage = "original",
    summaryLanguage = "tr",
  )

  private fun fakeTmdbClient(
    handler: suspend (path: String, params: Map<String, String>) -> String,
  ): TmdbClient {
    val engine = object : HttpClientEngineBase("fake-tmdb-person-search") {
      override val dispatcher: CoroutineDispatcher = Dispatchers.Default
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
  fun discoverRequestBuildingIncludesExpectedParams() {
    val client = fakeTmdbClient { _, _ -> "{}" }
    val params = client.buildPersonDiscoverMovieParams(
      personId = 287,
      region = "TR",
      language = "tr-TR",
      providerIds = listOf(8, 337, 8, 119),
      page = 1,
    )
    assertEquals("287", params["with_people"])
    assertEquals("8|337|119", params["with_watch_providers"])
    assertEquals("TR", params["watch_region"])
    assertEquals("flatrate|free|ads", params["with_watch_monetization_types"])
    assertEquals("popularity.desc", params["sort_by"])
    assertEquals("false", params["include_adult"])
    assertEquals("tr-TR", params["language"])
    assertEquals("1", params["page"])
  }

  @Test
  fun selfGuestTalkNewsRealityTvCreditsAreFilteredAndCappedAt20() {
    val castCredits = buildList {
      // Dropped: Self / Himself / Herself
      add(TmdbDiscoverItem(id = 1001, mediaType = "tv", name = "Jimmy Fallon", character = "Self - Guest", episodeCount = 5, popularity = 500.0))
      add(TmdbDiscoverItem(id = 1002, mediaType = "tv", name = "Graham Norton", character = "Himself", episodeCount = 4, popularity = 490.0))
      add(TmdbDiscoverItem(id = 1003, mediaType = "tv", name = "Ellen", character = "Herself (archive footage)", episodeCount = 10, popularity = 480.0))
      // Dropped: Talk / News / Reality genres (10767, 10763, 10764)
      add(TmdbDiscoverItem(id = 1004, mediaType = "tv", name = "Late Night", character = "Host", genreIds = listOf(10767), episodeCount = 20, popularity = 470.0))
      add(TmdbDiscoverItem(id = 1005, mediaType = "tv", name = "News Hour", character = "Anchor", genreIds = listOf(10763), episodeCount = 20, popularity = 460.0))
      add(TmdbDiscoverItem(id = 1006, mediaType = "tv", name = "Reality Show", character = "Judge", genreIds = listOf(10764), episodeCount = 20, popularity = 450.0))
      // Dropped: guest appearance (episode_count <= 2)
      add(TmdbDiscoverItem(id = 1007, mediaType = "tv", name = "Friends", character = "Will Colbert", episodeCount = 1, popularity = 440.0))
      add(TmdbDiscoverItem(id = 1008, mediaType = "tv", name = "Dave", character = "Brad", episodeCount = 2, popularity = 430.0))
      // Kept: valid cast TV (>= 3 episodes or null, non-self character)
      add(TmdbDiscoverItem(id = 2001, mediaType = "tv", name = "Selfless Hero Show", character = "Selfless Hero", episodeCount = 12, popularity = 300.0))
      for (i in 2002..2025) {
        add(TmdbDiscoverItem(id = i, mediaType = "tv", name = "Series $i", character = "Lead", episodeCount = 8, popularity = (300 - (i - 2000)).toDouble()))
      }
      // Ignored: movie
      add(TmdbDiscoverItem(id = 9001, mediaType = "movie", title = "Fight Club", popularity = 999.0))
    }
    val crewCredits = listOf(
      // Crew creator credit with episodeCount <= 2 is still kept (rule applies to cast)
      TmdbPersonCrewCreditItem(id = 2050, mediaType = "tv", name = "Created Series", job = "Creator", department = "Writing", episodeCount = 1, popularity = 350.0),
      // Crew on Talk show is dropped by genre 10767
      TmdbPersonCrewCreditItem(id = 2051, mediaType = "tv", name = "Talk Producer", genreIds = listOf(10767), job = "Producer", popularity = 600.0),
    )

    val filtered = LiveCatalogBuilder.filterPersonTvCredits(
      TmdbPersonCombinedCreditsResponse(cast = castCredits, crew = crewCredits),
      cap = LiveDataRules.PERSON_TV_CANDIDATE_CAP,
    )

    assertEquals(20, filtered.size)
    val ids = filtered.map { it.item.id }
    assertTrue(2050 in ids)
    assertTrue(filtered.first().isDirectorOrCreator)
    assertEquals(2050, filtered.first().item.id)
    assertTrue(2001 in ids) // "Selfless Hero" is NOT matched by \b(self|himself|herself)\b
    for (droppedId in listOf(1001, 1002, 1003, 1004, 1005, 1006, 1007, 1008, 2051, 9001)) {
      assertFalse("Expected $droppedId to be filtered out", droppedId in ids)
    }
    // Sorted by popularity descending
    assertTrue(filtered.zipWithNext().all { (a, b) -> a.item.popularity >= b.item.popularity })
  }

  @Test
  fun progressiveEmissionShowsMoviesFirstThenMergesTvByPopularityAndEnrichesOnlyFocusedPlus2() = runBlocking {
    val prevLocale = Locale.getDefault()
    Locale.setDefault(Locale.forLanguageTag("tr-TR"))
    val dir = Files.createTempDirectory("person-progressive-test").toFile()
    try {
      val requestedPaths = CopyOnWriteArrayList<String>()
      val tvGate = CompletableDeferred<Unit>()
      val tmdb = fakeTmdbClient { path, _ ->
        requestedPaths += path
        when {
          path.endsWith("/discover/movie") -> {
            json.encodeToString(
              TmdbDiscoverResponse(
                page = 1,
                totalPages = 1,
                results = listOf(
                  TmdbDiscoverItem(id = 550, title = "Fight Club", originalTitle = "Fight Club", originalLanguage = "en", backdropPath = "/fc.jpg", overview = "Overview FC", releaseDate = "1999-10-15", popularity = 80.0),
                  TmdbDiscoverItem(id = 807, title = "Se7en", originalTitle = "Se7en", originalLanguage = "en", backdropPath = "/se7en.jpg", overview = "Overview Se7en", releaseDate = "1995-09-22", popularity = 60.0),
                  TmdbDiscoverItem(id = 16869, title = "Inglourious Basterds", originalTitle = "Inglourious Basterds", originalLanguage = "en", backdropPath = "/ib.jpg", overview = "Overview IB", releaseDate = "2009-08-21", popularity = 40.0),
                  TmdbDiscoverItem(id = 228150, title = "Fury", originalTitle = "Fury", originalLanguage = "en", backdropPath = "/fury.jpg", overview = "Overview Fury", releaseDate = "2014-10-17", popularity = 30.0),
                ),
              ),
            )
          }
          path.endsWith("/person/287/combined_credits") -> {
            json.encodeToString(
              TmdbPersonCombinedCreditsResponse(
                cast = listOf(
                  TmdbDiscoverItem(id = 1434, mediaType = "tv", name = "King of the Hill", originalName = "King of the Hill", originalLanguage = "en", backdropPath = "/koth.jpg", character = "Boomhauer's Brother", episodeCount = 5, popularity = 95.0),
                  TmdbDiscoverItem(id = 1668, mediaType = "tv", name = "Friends", originalName = "Friends", originalLanguage = "en", backdropPath = "/friends.jpg", character = "Will Colbert", episodeCount = 1, popularity = 200.0),
                ),
              ),
            )
          }
          path.endsWith("/tv/1434/watch/providers") -> {
            tvGate.await()
            json.encodeToString(
              TmdbWatchProvidersSection(
                results = mapOf(
                  "TR" to TmdbCountryWatchProviders(
                    flatrate = listOf(TmdbProviderRef(337, "Disney Plus", 3)),
                  ),
                ),
              ),
            )
          }
          path.endsWith("/movie/550") -> json.encodeToString(
            TmdbDetailResponse(
              id = 550,
              title = "Fight Club",
              originalTitle = "Fight Club",
              originalLanguage = "en",
              runtime = 139,
              genres = listOf(TmdbGenreDto(18, "Dram")),
              images = TmdbImagesDto(backdrops = listOf(TmdbImageAsset("/fc.jpg", aspectRatio = 1.778, width = 1920))),
              watchProviders = TmdbWatchProvidersSection(
                mapOf("TR" to TmdbCountryWatchProviders(flatrate = listOf(TmdbProviderRef(8, "Netflix", 1), TmdbProviderRef(337, "Disney Plus", 3)))),
              ),
            ),
          )
          path.endsWith("/movie/807") -> json.encodeToString(
            TmdbDetailResponse(
              id = 807,
              title = "Se7en",
              originalTitle = "Se7en",
              originalLanguage = "en",
              runtime = 127,
              images = TmdbImagesDto(backdrops = listOf(TmdbImageAsset("/se7en.jpg", aspectRatio = 1.778, width = 1920))),
              watchProviders = TmdbWatchProvidersSection(
                mapOf("TR" to TmdbCountryWatchProviders(flatrate = listOf(TmdbProviderRef(8, "Netflix", 1)))),
              ),
            ),
          )
          path.endsWith("/tv/1434") -> json.encodeToString(
            TmdbDetailResponse(
              id = 1434,
              name = "King of the Hill",
              originalName = "King of the Hill",
              originalLanguage = "en",
              numberOfSeasons = 13,
              images = TmdbImagesDto(backdrops = listOf(TmdbImageAsset("/koth.jpg", aspectRatio = 1.778, width = 1920))),
              watchProviders = TmdbWatchProvidersSection(
                mapOf("TR" to TmdbCountryWatchProviders(flatrate = listOf(TmdbProviderRef(337, "Disney Plus", 3)))),
              ),
            ),
          )
          else -> "{}"
        }
      }

      val repo = ProviderMapRepository(trEntries)
      val store = CatalogHistoryStore(dir)
      val builder = LiveCatalogBuilder(repo, tmdb, null, store)
      val nowMs = Instant.parse("2026-11-16T12:00:00Z").toEpochMilli()

      val emissions = mutableListOf<PersonSearchProgress>()
      val job = launch {
        builder.streamPersonDockTitles(
          personId = 287,
          installedPackages = setOf("com.netflix.ninja", "com.disney.disneyplus"),
          dockAppOrder = listOf("netflix", "disney"),
          choices = defaultChoices,
          regionPriorities = mapOf(8 to 1, 337 to 3),
          preferDirectorFirst = false,
          nowMs = nowMs,
        ).toList(emissions)
      }

      // Wait until discover/movie emission arrives while tvGate is still closed
      val deadline = System.currentTimeMillis() + 3000L
      while (emissions.isEmpty() && System.currentTimeMillis() < deadline) {
        kotlinx.coroutines.delay(15L)
      }
      assertTrue("Movies must emit immediately before TV provider checks finish", emissions.isNotEmpty())
      assertEquals(
        listOf("movie_550", "movie_807", "movie_16869", "movie_228150"),
        emissions.first().items.map { it.id },
      )
      assertTrue(emissions.first().isLoading)
      // Ensure NO full detail requests were made during streamPersonDockTitles
      assertFalse(requestedPaths.any { it.endsWith("/movie/550") || it.endsWith("/tv/1434") })

      // Release TV provider check
      tvGate.complete(Unit)
      job.join()

      val finalProgress = emissions.last()
      assertTrue(finalProgress.isFinal)
      assertFalse(finalProgress.isLoading)
      // King of the Hill (pop 95) merges ahead of Fight Club (80); Friends (1 episode) was dropped
      assertEquals(
        listOf("tv_1434", "movie_550", "movie_807", "movie_16869", "movie_228150"),
        finalProgress.items.map { it.id },
      )

      // Now enrich ONLY focused (0) + next 2 = 3 items
      val (enriched, _) = builder.enrichPersonResultItems(
        items = finalProgress.items.take(3),
        installedPackages = setOf("com.netflix.ninja", "com.disney.disneyplus"),
        dockAppOrder = listOf("netflix", "disney"),
        choices = defaultChoices,
        regionPriorities = mapOf(8 to 1, 337 to 3),
        nowMs = nowMs,
      )
      assertEquals(3, enriched.size)
      assertEquals("139 min", enriched[1].dur)
      assertEquals(listOf("netflix", "disney"), enriched[1].alsoAppIds)
      assertFalse(requestedPaths.any { it.endsWith("/movie/16869") || it.endsWith("/movie/228150") })
    } finally {
      Locale.setDefault(prevLocale)
      dir.deleteRecursively()
    }
  }

  @Test
  fun directorCreditsComeFirstWhenPreferDirectorFirstIsEnabled() = runBlocking {
    val prevLocale = Locale.getDefault()
    Locale.setDefault(Locale.forLanguageTag("tr-TR"))
    val dir = Files.createTempDirectory("person-director-order-test").toFile()
    try {
      val tmdb = fakeTmdbClient { path, _ ->
        when {
          path.endsWith("/discover/movie") -> json.encodeToString(
            TmdbDiscoverResponse(
              page = 1,
              totalPages = 1,
              results = listOf(
                TmdbDiscoverItem(id = 10, title = "Cameo Film", backdropPath = "/c.jpg", popularity = 200.0),
                TmdbDiscoverItem(id = 20, title = "Directed Film", backdropPath = "/d.jpg", popularity = 50.0),
              ),
            ),
          )
          path.endsWith("/person/138/combined_credits") -> json.encodeToString(
            TmdbPersonCombinedCreditsResponse(
              cast = listOf(
                TmdbDiscoverItem(id = 10, mediaType = "movie", title = "Cameo Film", popularity = 200.0),
              ),
              crew = listOf(
                TmdbPersonCrewCreditItem(id = 20, mediaType = "movie", title = "Directed Film", job = "Director", department = "Directing", popularity = 50.0),
                TmdbPersonCrewCreditItem(id = 30, mediaType = "tv", name = "Created Show", backdropPath = "/cs.jpg", job = "Creator", department = "Writing", popularity = 75.0),
              ),
            ),
          )
          path.endsWith("/tv/30/watch/providers") -> json.encodeToString(
            TmdbWatchProvidersSection(
              mapOf("TR" to TmdbCountryWatchProviders(flatrate = listOf(TmdbProviderRef(8, "Netflix", 1)))),
            ),
          )
          else -> "{}"
        }
      }
      val builder = LiveCatalogBuilder(ProviderMapRepository(trEntries), tmdb, null, CatalogHistoryStore(dir))
      val (items, _) = builder.buildPersonDockTitles(
        personId = 138,
        installedPackages = setOf("com.netflix.ninja"),
        dockAppOrder = listOf("netflix"),
        choices = defaultChoices,
        regionPriorities = mapOf(8 to 1),
        preferDirectorFirst = true,
      )
      assertEquals(listOf("tv_30", "movie_20", "movie_10"), items.map { it.id })
    } finally {
      Locale.setDefault(prevLocale)
      dir.deleteRecursively()
    }
  }

  @Test
  fun personSearchHitsPerDayMemoryAndDiskCacheWithoutNetwork() = runBlocking {
    val dir = Files.createTempDirectory("person-cache-test").toFile()
    try {
      var networkCalls = 0
      val tmdb = fakeTmdbClient { path, _ ->
        networkCalls++
        when {
          path.endsWith("/discover/movie") -> json.encodeToString(
            TmdbDiscoverResponse(
              page = 1,
              totalPages = 1,
              results = listOf(
                TmdbDiscoverItem(id = 550, title = "Fight Club", backdropPath = "/fc.jpg", popularity = 90.0),
              ),
            ),
          )
          path.endsWith("/person/287/combined_credits") -> json.encodeToString(
            TmdbPersonCombinedCreditsResponse(),
          )
          else -> "{}"
        }
      }
      val repo = ProviderMapRepository(trEntries)
      val store1 = CatalogHistoryStore(dir)
      val builder1 = LiveCatalogBuilder(repo, tmdb, null, store1)
      val day1Ms = Instant.parse("2026-11-16T12:00:00Z").toEpochMilli()

      val firstEmissions = builder1.streamPersonDockTitles(
        personId = 287,
        installedPackages = setOf("com.netflix.ninja"),
        dockAppOrder = listOf("netflix"),
        choices = defaultChoices,
        regionPriorities = mapOf(8 to 1),
        nowMs = day1Ms,
      ).toList()
      assertEquals(1, firstEmissions.last().items.size)
      assertFalse(firstEmissions.last().fromCache)
      val initialNetworkCalls = networkCalls
      assertEquals(3, initialNetworkCalls)

      // 2. Reopen same day: hits memory cache (0 network calls)
      val memEmissions = builder1.streamPersonDockTitles(
        personId = 287,
        installedPackages = setOf("com.netflix.ninja"),
        dockAppOrder = listOf("netflix"),
        choices = defaultChoices,
        regionPriorities = mapOf(8 to 1),
        nowMs = day1Ms + 60_000L,
      ).toList()
      assertEquals(1, memEmissions.size)
      assertTrue(memEmissions.single().fromCache)
      assertEquals("movie_550", memEmissions.single().items.single().id)
      assertEquals(initialNetworkCalls, networkCalls)

      // 3. New CatalogHistoryStore (cold restart) same day: hits disk cache (0 network calls)
      val store2 = CatalogHistoryStore(dir)
      val builder2 = LiveCatalogBuilder(repo, tmdb, null, store2)
      val diskEmissions = builder2.streamPersonDockTitles(
        personId = 287,
        installedPackages = setOf("com.netflix.ninja"),
        dockAppOrder = listOf("netflix"),
        choices = defaultChoices,
        regionPriorities = mapOf(8 to 1),
        nowMs = day1Ms + 120_000L,
      ).toList()
      assertEquals(1, diskEmissions.size)
      assertTrue(diskEmissions.single().fromCache)
      assertEquals(initialNetworkCalls, networkCalls)

      // 4. Next day: per-day cache expires and re-fetches
      val day2Ms = Instant.parse("2026-11-17T12:00:00Z").toEpochMilli()
      val nextDayEmissions = builder2.streamPersonDockTitles(
        personId = 287,
        installedPackages = setOf("com.netflix.ninja"),
        dockAppOrder = listOf("netflix"),
        choices = defaultChoices,
        regionPriorities = mapOf(8 to 1),
        nowMs = day2Ms,
      ).toList()
      assertFalse(nextDayEmissions.last().fromCache)
      assertEquals(initialNetworkCalls * 2, networkCalls)
    } finally {
      dir.deleteRecursively()
    }
  }

  @Test
  fun movieWatchProvidersStreamedInAndDetailCacheLoadsOffCriticalPathWithStageLogs() = runBlocking {
    val prevLocale = Locale.getDefault()
    Locale.setDefault(Locale.forLanguageTag("tr-TR"))
    val dir = Files.createTempDirectory("person-stages-test").toFile()
    try {
      val nowMs = Instant.parse("2026-11-16T12:00:00Z").toEpochMilli()
      val storeSeed = CatalogHistoryStore(dir)
      // Write a detail cache entry on disk so loadDetailCache has work to do lazily.
      storeSeed.saveDetailCache(
        entries = mapOf(
          "movie:999" to TmdbDetailResponse(id = 999, title = "Seeded", originalLanguage = "en"),
        ),
        nowMs = nowMs,
        languageTag = "tr|original|original|tr",
      )
      // Use a fresh store whose in-memory detail cache is initially null (cold start)
      val store = CatalogHistoryStore(dir)
      val providerGate = CompletableDeferred<Unit>()
      val stageLogs = CopyOnWriteArrayList<String>()

      val tmdb = fakeTmdbClient { path, _ ->
        when {
          path.endsWith("/discover/movie") -> json.encodeToString(
            TmdbDiscoverResponse(
              page = 1,
              totalPages = 1,
              results = listOf(
                TmdbDiscoverItem(
                  id = 550,
                  title = "Fight Club",
                  originalTitle = "Fight Club",
                  originalLanguage = "en",
                  backdropPath = "/fc.jpg",
                  popularity = 90.0,
                ),
              ),
            ),
          )
          path.endsWith("/movie/550/watch/providers") -> {
            providerGate.await()
            json.encodeToString(
              TmdbWatchProvidersSection(
                results = mapOf(
                  "TR" to TmdbCountryWatchProviders(
                    flatrate = listOf(
                      TmdbProviderRef(8, "Netflix", 1),
                      TmdbProviderRef(337, "Disney Plus", 3),
                    ),
                  ),
                ),
              ),
            )
          }
          path.endsWith("/person/287/combined_credits") -> json.encodeToString(
            TmdbPersonCombinedCreditsResponse(),
          )
          else -> "{}"
        }
      }

      val builder = LiveCatalogBuilder(ProviderMapRepository(trEntries), tmdb, null, store)
      val emissions = CopyOnWriteArrayList<PersonSearchProgress>()
      val job = launch {
        builder.streamPersonDockTitles(
          personId = 287,
          installedPackages = setOf("com.netflix.ninja", "com.disney.disneyplus"),
          dockAppOrder = listOf("netflix", "disney"),
          choices = defaultChoices,
          regionPriorities = mapOf(8 to 1, 337 to 3),
          nowMs = nowMs,
          searchLogger = { stageLogs += it },
        ).collect { emissions += it }
      }

      val deadline = System.currentTimeMillis() + 3000L
      while (emissions.isEmpty() && System.currentTimeMillis() < deadline) {
        kotlinx.coroutines.delay(10L)
      }
      assertTrue("First emission must arrive before movie watch/providers resolves", emissions.isNotEmpty())
      assertEquals("/fc.jpg", emissions.first().items.single().backdropPath)
      assertTrue(emissions.first().items.single().alsoAppIds.isEmpty())

      providerGate.complete(Unit)
      job.join()

      val finalItem = emissions.last().items.single()
      assertEquals("netflix", finalItem.primaryAppId)
      assertEquals(listOf("netflix", "disney"), finalItem.alsoAppIds)

      val firstEmitIdx = stageLogs.indexOfFirst { it.startsWith("stage=first_emission") }
      val detailLoadIdx = stageLogs.indexOfFirst { it.startsWith("stage=detail_cache_load") }
      assertTrue("Expected stage=first_emission in $stageLogs", firstEmitIdx >= 0)
      assertTrue("Expected stage=detail_cache_load in $stageLogs", detailLoadIdx >= 0)
      assertTrue(
        "first_emission ($firstEmitIdx) must happen BEFORE detail_cache_load ($detailLoadIdx): $stageLogs",
        firstEmitIdx < detailLoadIdx,
      )
      assertTrue(stageLogs.any { it.startsWith("stage=discover_primary") })
      assertTrue(stageLogs.any { it.startsWith("stage=credits_fetch") })
      assertTrue(stageLogs.any { it.startsWith("stage=provider_checks mediaType=movie") })
    } finally {
      Locale.setDefault(prevLocale)
      dir.deleteRecursively()
    }
  }

  @Test
  fun resolveProvidersMatchesTrAndFallbackRegionWhileExcludingAggregators() {
    val dir = Files.createTempDirectory("provider-match-test").toFile()
    try {
      val builder = LiveCatalogBuilder(
        ProviderMapRepository(trEntries),
        fakeTmdbClient { _, _ -> "{}" },
        null,
        CatalogHistoryStore(dir),
      )
      val section = TmdbWatchProvidersSection(
        results = mapOf(
          "TR" to TmdbCountryWatchProviders(
            flatrate = listOf(
              TmdbProviderRef(8, "Netflix", 1),
              TmdbProviderRef(337, "Disney Plus", 3),
            ),
          ),
          "US" to TmdbCountryWatchProviders(
            flatrate = listOf(
              TmdbProviderRef(350, "Apple TV", 6),
            ),
          ),
        ),
      )
      val matched = builder.resolveProvidersForWatchSection(
        watchProviders = section,
        region = "TR",
        dockOrder = listOf("nuvio", "appletv", "netflix", "disney"),
        installedIds = setOf("nuvio", "appletv", "netflix", "disney"),
        regionPriorities = mapOf(8 to 1, 337 to 3),
        excludeAggregators = true,
      )
      assertEquals(listOf("appletv", "netflix", "disney"), matched)
      assertFalse("nuvio" in matched)
    } finally {
      dir.deleteRecursively()
    }
  }
}
