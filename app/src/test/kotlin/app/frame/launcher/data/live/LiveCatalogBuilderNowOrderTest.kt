package app.frame.launcher.data.live

import app.frame.launcher.data.ProviderMapRepository
import app.frame.launcher.data.model.MediaItem
import app.frame.launcher.data.tmdb.TmdbCastMemberDto
import app.frame.launcher.data.tmdb.TmdbClient
import app.frame.launcher.data.tmdb.TmdbCountryWatchProviders
import app.frame.launcher.data.tmdb.TmdbCreditsDto
import app.frame.launcher.data.tmdb.TmdbCrewMemberDto
import app.frame.launcher.data.tmdb.TmdbDetailResponse
import app.frame.launcher.data.tmdb.TmdbDiscoverItem
import app.frame.launcher.data.tmdb.TmdbDiscoverResponse
import app.frame.launcher.data.tmdb.TmdbProviderRef
import app.frame.launcher.data.tmdb.TmdbTranslationData
import app.frame.launcher.data.tmdb.TmdbTranslationEntry
import app.frame.launcher.data.tmdb.TmdbTranslationsSection
import app.frame.launcher.data.tmdb.TmdbWatchProvidersSection
import app.frame.launcher.data.tv.TvProgramRecord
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
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveCatalogBuilderNowOrderTest {

  private fun fakeItem(
    id: String,
    appId: String,
    isLocal: Boolean = false,
    reason: String = LiveDataRules.REASON_NEW,
  ): MediaItem = MediaItem(
    id = id,
    title = id,
    kind = LiveDataRules.KIND_MOVIE,
    year = "2025",
    genre = "Drama",
    dur = "110 min",
    backdropPath = "/$id.jpg",
    line = "",
    logoPath = null,
    link = "",
    primaryAppId = appId,
    homeReason = reason,
    isLocalOrigin = isLocal,
  )

  @Test
  fun noConsecutiveSamePlatformAndLocalOriginIsDistributed() {
    // 15 international (trailing #13-#14 share netflix) + 5 local stacked at the end
    val input = listOf(
      fakeItem("1", "netflix"),
      fakeItem("2", "prime"),
      fakeItem("3", "disney"),
      fakeItem("4", "max"),
      fakeItem("5", "mubi"),
      fakeItem("6", "netflix"),
      fakeItem("7", "prime"),
      fakeItem("8", "disney"),
      fakeItem("9", "max"),
      fakeItem("10", "mubi"),
      fakeItem("11", "prime"),
      fakeItem("12", "disney"),
      fakeItem("13", "netflix"),
      fakeItem("14", "netflix"),
      fakeItem("15", "max"),
      fakeItem("16", "netflix", isLocal = true),
      fakeItem("17", "prime", isLocal = true),
      fakeItem("18", "tabii", isLocal = true),
      fakeItem("19", "gain", isLocal = true),
      fakeItem("20", "blutv", isLocal = true),
    )

    val result = LiveCatalogBuilder.arrangeNowOrder(input)

    // Share and total count are preserved
    assertEquals(20, result.size)
    assertEquals(5, result.count { it.isLocalOrigin })
    assertTrue(result.count { it.isLocalOrigin }.toDouble() / result.size >= LiveDataRules.MIN_LOCAL_ORIGIN_SHARE)

    // No consecutive items from the same platform
    for (i in 1 until result.size) {
      assertNotEquals(
        "Index ${i - 1} and $i share platform ${result[i].primaryAppId}",
        result[i - 1].primaryAppId,
        result[i].primaryAppId,
      )
    }

    // Local items are spread across the list rather than stacked at the tail
    val localIndices = result.mapIndexedNotNull { idx, item -> if (item.isLocalOrigin) idx else null }
    assertEquals(5, localIndices.size)
    assertTrue("First local should be in first half: $localIndices", localIndices.first() <= 4)
    for (i in 1 until localIndices.size) {
      val gap = localIndices[i] - localIndices[i - 1]
      assertTrue("Local gap should be >= 2, got $gap in $localIndices", gap >= 2)
    }
  }

  @Test
  fun watchNextHeadIsExemptFromSamePlatformRule() {
    val input = listOf(
      fakeItem("wn1", "netflix", reason = LiveDataRules.REASON_WATCH_NEXT),
      fakeItem("wn2", "netflix", reason = LiveDataRules.REASON_WATCH_NEXT),
      fakeItem("wn3", "netflix", reason = LiveDataRules.REASON_LIVE),
      fakeItem("4", "netflix"),
      fakeItem("5", "prime"),
      fakeItem("6", "disney"),
      fakeItem("7", "max"),
      fakeItem("8", "tabii", isLocal = true),
      fakeItem("9", "gain", isLocal = true),
      fakeItem("10", "mubi"),
    )

    val result = LiveCatalogBuilder.arrangeNowOrder(input)

    // Leading continue-watching items stay pinned at the front
    assertEquals(listOf("wn1", "wn2", "wn3"), result.take(3).map { it.id })
    assertEquals(2, result.count { it.isLocalOrigin })

    // After the pinned block, no consecutive items share a platform
    for (i in 3 until result.size) {
      assertNotEquals(
        "Index ${i - 1} and $i share platform ${result[i].primaryAppId}",
        result[i - 1].primaryAppId,
        result[i].primaryAppId,
      )
    }
  }

  @Test
  fun lastItemSamePlatformIsResolvedViaBackwardSwap() {
    val input = listOf(
      fakeItem("1", "prime"),
      fakeItem("2", "disney"),
      fakeItem("3", "max"),
      fakeItem("4", "mubi"),
      fakeItem("5", "netflix"),
      fakeItem("6", "netflix"),
    )

    val result = LiveCatalogBuilder.arrangeNowOrder(input)

    assertEquals(6, result.size)
    for (i in 1 until result.size) {
      assertNotEquals(
        "Index ${i - 1} and $i share platform ${result[i].primaryAppId}",
        result[i - 1].primaryAppId,
        result[i].primaryAppId,
      )
    }
  }

  @Test
  fun cleanTvTitleForSearchStripsTurkishSeasonAndEpisodeSuffixes() {
    val regex = LiveCatalogBuilder.EPISODE_SUFFIX_REGEX
    fun clean(raw: String) = raw.replace(regex, "").replace(Regex("\\(\\d{4}\\)"), "").replace(Regex("\\s+"), " ").trim()

    assertEquals("Güç Yüzükleri", clean("Güç Yüzükleri 2. Sezon"))
    assertEquals("Güç Yüzükleri", clean("Güç Yüzükleri 1. Bölüm"))
    assertEquals("Güç Yüzükleri", clean("Güç Yüzükleri: 2. Sezon 1. Bölüm"))
    assertEquals("The Lord of the Rings: The Rings of Power", clean("The Lord of the Rings: The Rings of Power · 2. Sezon 1. Bölüm"))
    assertEquals("The Rings of Power", clean("The Rings of Power - 2. Sezon"))
    assertEquals("The Rings of Power", clean("The Rings of Power: Season 2"))
    assertEquals("The Rings of Power", clean("The Rings of Power S02E01"))
  }

  @Test
  fun scoreTitleMatchCalculatesTokenOverlapCorrectly() {
    val candidate = TmdbDiscoverItem(
      id = 84773,
      name = "The Lord of the Rings: The Rings of Power",
      originalName = "The Lord of the Rings: The Rings of Power",
      firstAirDate = "2022-09-01",
      mediaType = "tv",
    )
    val score = LiveCatalogBuilder.scoreTitleMatch("The Rings of Power", 2022, candidate)
    assertTrue("Score should be > 0.7 for partial title match, got $score", score >= 0.7)
  }

  @Test
  fun nowDeduplicationDropsDuplicateTmdbId() {
    val item1 = fakeItem("tmdb:tv:84773", "prime").copy(
      title = "The Lord of the Rings: The Rings of Power",
      tmdbMatched = true,
      mediaType = "tv",
      tmdbId = 84773,
    )
    val item2 = fakeItem("tmdb:tv:84773_dup", "prime").copy(
      title = "The Lord of the Rings: The Rings of Power",
      tmdbMatched = true,
      mediaType = "tv",
      tmdbId = 84773,
    )
    val item3 = fakeItem("tmdb:movie:123", "netflix").copy(
      title = "Other Movie",
      tmdbMatched = true,
      mediaType = "movie",
      tmdbId = 123,
    )

    val deduped = LiveCatalogBuilder.deduplicateNowItems(listOf(item1, item2, item3))
    assertEquals(2, deduped.size)
    assertEquals(listOf("tmdb:tv:84773", "tmdb:movie:123"), deduped.map { it.id })
  }

  @Test
  fun nowDeduplicationDropsUnmatchedItemWhenMatchedItemHasSameTitle() {
    val matched = fakeItem("tmdb:tv:84773", "prime").copy(
      title = "The Lord of the Rings: The Rings of Power",
      originalTitle = "The Lord of the Rings: The Rings of Power",
      tmdbMatched = true,
      mediaType = "tv",
      tmdbId = 84773,
    )
    val unmatched = fakeItem("tv:com.amazon.amazonvideo.livingroom:42", "prime").copy(
      title = "The Lord of the Rings: The Rings of Power",
      tmdbMatched = false,
      tmdbId = null,
      mediaType = null,
    )

    val deduped = LiveCatalogBuilder.deduplicateNowItems(listOf(matched, unmatched))
    assertEquals(1, deduped.size)
    assertEquals("tmdb:tv:84773", deduped.first().id)
  }

  @Test
  fun nowDeduplicationDropsUnmatchedItemWhenLocalizedTitleMatches() {
    val matched = fakeItem("tmdb:tv:84773", "prime").copy(
      title = "The Lord of the Rings: The Rings of Power",
      originalTitle = "The Lord of the Rings: The Rings of Power",
      tmdbMatched = true,
      mediaType = "tv",
      tmdbId = 84773,
    )
    val unmatched = fakeItem("tv:com.amazon.amazonvideo.livingroom:42", "prime").copy(
      title = "Güç Yüzükleri",
      tmdbMatched = false,
      tmdbId = null,
      mediaType = null,
    )

    val deduped = LiveCatalogBuilder.deduplicateNowItems(
      listOf(matched, unmatched),
      additionalMatchedTitles = setOf(LiveCatalogBuilder.normalizeTitle("Güç Yüzükleri")),
    )
    assertEquals(1, deduped.size)
    assertEquals("tmdb:tv:84773", deduped.first().id)
  }

  @Test
  fun mergeContinueCandidatesDeduplicatesUnmatchedWatchNextWhenTitleMatches() {
    val wn = LiveCatalogBuilder.MatchedTvRecord(
      record = TvProgramRecord(
        rowId = 42,
        packageName = "com.amazon.amazonvideo.livingroom",
        appId = "prime",
        title = "Güç Yüzükleri",
        description = "",
        imageUrl = null,
        imageAspectRatio = null,
        intentUri = "https://primevideo.com",
        programType = 1,
        releaseDate = null,
        genre = null,
        durationMillis = 3600000L,
        lastPlaybackPositionMillis = 1800000L,
        lastEngagementTimeUtcMillis = 1000L,
        live = false,
        isWatchNext = true,
      ),
      mediaType = null,
      tmdbId = null,
    )
    val traktPb = app.frame.launcher.data.trakt.TraktPlaybackEntry(
      mediaType = "tv",
      tmdbId = 84773,
      progressPercent = 50.0,
      pausedAt = "2026-11-18T12:00:00.000Z",
      season = 2,
      episode = 3,
      title = "Güç Yüzükleri",
    )

    val merged = LiveCatalogBuilder.mergeContinueCandidates(
      watchNext = listOf(wn),
      traktPlayback = listOf(traktPb),
      traktShowProgress = emptyMap(),
      nowMs = System.currentTimeMillis(),
    )

    // Should only have 1 candidate, keyed to the TMDB show
    assertEquals(1, merged.size)
    assertEquals("tv:84773", merged.first().key)
    assertEquals("prime", merged.first().preferredAppId)
  }

  @Test
  fun matchTvRecordsMatchesTurkishWatchNextTitleUsingSystemLanguageAndIgnoresEarlierNullCache() = runBlocking {
    val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    val engine = object : HttpClientEngineBase("fake-tmdb-tv-match") {
      override val dispatcher: CoroutineDispatcher = Dispatchers.Default
      override val config: HttpClientEngineConfig = HttpClientEngineConfig()

      @OptIn(io.ktor.utils.io.InternalAPI::class)
      override suspend fun execute(data: HttpRequestData): HttpResponseData {
        val lang = data.url.parameters["language"].orEmpty()
        val item = if (lang.equals("tr-TR", ignoreCase = true)) {
          TmdbDiscoverItem(
            id = 84773,
            mediaType = "tv",
            name = "Yüzüklerin Efendisi: Güç Yüzükleri",
            originalName = "The Lord of the Rings: The Rings of Power",
            firstAirDate = "2022-09-01",
          )
        } else {
          TmdbDiscoverItem(
            id = 84773,
            mediaType = "tv",
            name = "The Lord of the Rings: The Rings of Power",
            originalName = "The Lord of the Rings: The Rings of Power",
            firstAirDate = "2022-09-01",
          )
        }
        val body = json.encodeToString(TmdbDiscoverResponse(page = 1, results = listOf(item), totalPages = 1, totalResults = 1))
        return HttpResponseData(
          statusCode = HttpStatusCode.OK,
          requestTime = GMTDate(),
          headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
          version = HttpProtocolVersion.HTTP_1_1,
          body = ByteReadChannel(body.toByteArray(Charsets.UTF_8)),
          callContext = callContext(),
        )
      }
    }
    val tmpDir = Files.createTempDirectory("tv_match_test").toFile()
    try {
      val builder = LiveCatalogBuilder(
        providerMapRepository = ProviderMapRepository(emptyList()),
        tmdbClient = TmdbClient(HttpClient(engine), apiKey = "test-key"),
        clearLogoManager = null,
        historyStore = CatalogHistoryStore(tmpDir),
      )
      val rec = TvProgramRecord(
        rowId = 7382,
        packageName = "com.amazon.amazonvideo.livingroom",
        appId = "prime",
        title = "Yüzüklerin Efendisi: Güç Yüzükleri",
        description = "",
        imageUrl = null,
        imageAspectRatio = null,
        intentUri = "https://primevideo.com",
        programType = androidx.tvprovider.media.tv.TvContractCompat.PreviewPrograms.TYPE_TV_SERIES,
        releaseDate = null,
        genre = null,
        durationMillis = 3600000L,
        lastPlaybackPositionMillis = 1800000L,
        lastEngagementTimeUtcMillis = 2000L,
        live = false,
        isWatchNext = true,
      )
      val nowMs = 10_000L
      val matchCache = mutableMapOf(
        "yüzüklerin efendisi: güç yüzükleri|${rec.programType}|en-us" to CachedTmdbMatch(
          cachedAtMs = nowMs,
          mediaType = null,
          tmdbId = null,
        ),
      )

      val matched = builder.matchTvRecords(
        records = listOf(rec),
        searchLanguages = listOf("en-US", "tr-TR"),
        matchCache = matchCache,
        semaphore = Semaphore(2),
        nowMs = nowMs,
        tmdbEnabled = true,
      )

      assertEquals(1, matched.size)
      assertEquals("tv", matched.first().mediaType)
      assertEquals(84773, matched.first().tmdbId)
    } finally {
      tmpDir.deleteRecursively()
    }
  }

  @Test
  fun nowDeduplicationDropsUnmatchedTurkishContinueCopyFromSamePackageEvenIfMatchingFails() {
    val matched = fakeItem("tmdb:tv:84773", "prime", reason = LiveDataRules.REASON_WATCH_NEXT).copy(
      title = "The Lord of the Rings: The Rings of Power",
      originalTitle = "The Lord of the Rings: The Rings of Power",
      tmdbMatched = true,
      mediaType = "tv",
      tmdbId = 84773,
    )
    val unmatched = fakeItem(
      "tv_com.amazon.amazonvideo.livingroom_7382",
      "prime",
      reason = LiveDataRules.REASON_WATCH_NEXT,
    ).copy(
      title = "Yüzüklerin Efendisi: Güç Yüzükleri",
      tmdbMatched = false,
      tmdbId = null,
      mediaType = null,
    )
    val localizedMap = mapOf(
      matched.id to setOf(
        LiveCatalogBuilder.normalizeTitle("The Lord of the Rings: The Rings of Power"),
        LiveCatalogBuilder.normalizeTitle("Yüzüklerin Efendisi: Güç Yüzükleri"),
      ),
    )

    val dedupedForward = LiveCatalogBuilder.deduplicateNowItems(
      items = listOf(matched, unmatched),
      localizedTitlesByMatchedId = localizedMap,
    )
    assertEquals(listOf("tmdb:tv:84773"), dedupedForward.map { it.id })

    val dedupedReversed = LiveCatalogBuilder.deduplicateNowItems(
      items = listOf(unmatched, matched),
      localizedTitlesByMatchedId = localizedMap,
    )
    assertEquals(listOf("tmdb:tv:84773"), dedupedReversed.map { it.id })
  }

  @Test
  fun pruneDetailForCacheTrimsToSection119LimitsAndDropsUnusedBloat() {
    val detail = TmdbDetailResponse(
      id = 84773,
      name = "The Lord of the Rings: The Rings of Power",
      watchProviders = TmdbWatchProvidersSection(
        results = mapOf(
          "TR" to TmdbCountryWatchProviders(flatrate = listOf(TmdbProviderRef(119, "Amazon Prime Video"))),
          "BR" to TmdbCountryWatchProviders(flatrate = listOf(TmdbProviderRef(119, "Amazon Prime Video"))),
          "US" to TmdbCountryWatchProviders(flatrate = listOf(TmdbProviderRef(119, "Amazon Prime Video"))),
        ),
      ),
      translations = TmdbTranslationsSection(
        translations = listOf(
          TmdbTranslationEntry("tr", "TR", TmdbTranslationData(name = "Yüzüklerin Efendisi: Güç Yüzükleri", overview = "Türkçe özet")),
        ),
      ),
      credits = TmdbCreditsDto(
        cast = (0 until 30).reversed().map { TmdbCastMemberDto(id = it + 1, name = "Actor $it", order = it) },
        crew = listOf(
          TmdbCrewMemberDto(id = 1, name = "Dir", job = "Director"),
          TmdbCrewMemberDto(id = 2, name = "Gaffer", job = "Gaffer"),
        ),
      ),
      aggregateCredits = TmdbCreditsDto(
        cast = (0 until 10).map { TmdbCastMemberDto(id = it + 1, name = "Agg $it", order = it) },
      ),
    )

    val pruned = CatalogHistoryStore.pruneDetailForCache(
      detail = detail,
      keptRegions = setOf("TR"),
      keptOverviewLangs = setOf("en"),
    )

    assertEquals(setOf("TR"), pruned.watchProviders?.results?.keys)
    assertEquals(5, pruned.credits?.cast?.size)
    assertEquals(listOf("Actor 0", "Actor 1", "Actor 2", "Actor 3", "Actor 4"), pruned.credits?.cast?.map { it.name })
    assertEquals(1, pruned.credits?.crew?.size)
    assertNull(pruned.aggregateCredits)
    assertNull(pruned.translations)
    assertNull(pruned.releaseDates)
  }

  @Test
  fun nowDeduplicationWithoutTranslationsUsesSetLanguageTitles() {
    val matched = fakeItem("tmdb:tv:84773", "prime", reason = LiveDataRules.REASON_WATCH_NEXT).copy(
      title = "Yüzüklerin Efendisi: Güç Yüzükleri",
      englishTitle = "The Lord of the Rings: The Rings of Power",
      originalTitle = "The Lord of the Rings: The Rings of Power",
      tmdbMatched = true,
      mediaType = "tv",
      tmdbId = 84773,
    )
    val unmatchedCopy = fakeItem("tv_com.amazon.amazonvideo.livingroom_999", "prime", reason = LiveDataRules.REASON_WATCH_NEXT).copy(
      title = "Yüzüklerin Efendisi: Güç Yüzükleri",
      tmdbMatched = false,
      tmdbId = null,
      mediaType = null,
    )
    val deduped = LiveCatalogBuilder.deduplicateNowItems(
      items = listOf(matched, unmatchedCopy),
    )
    assertEquals(listOf("tmdb:tv:84773"), deduped.map { it.id })
  }
}
