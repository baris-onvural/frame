package app.frame.launcher.data.live

import app.frame.launcher.data.ProviderMapRepository
import app.frame.launcher.data.model.ProviderMapEntry
import app.frame.launcher.data.tmdb.TmdbClient
import app.frame.launcher.data.tmdb.TmdbDiscoverResponse
import app.frame.launcher.data.tmdb.TmdbWatchProvidersListResponse
import app.frame.launcher.data.tv.TvProgramRecord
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.time.Instant
import java.util.Locale

class NonTmdbChannelCatalogTest {

  private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

  @Test
  fun twitchAndCustomDockAppsEmitNonTmdbItemsAndEmptyKickStaysEmpty() = runBlocking {
    val dir = Files.createTempDirectory("non-tmdb-channel-test").toFile()
    try {
      val nowMs = Instant.parse("2026-11-16T12:00:00Z").toEpochMilli()
      val entries = listOf(
        ProviderMapEntry("youtube", "com.google.android.youtube.tv", name = "YouTube", tmdbProviderIds = listOf(188, 192), logoPath = "/logo.png"),
        ProviderMapEntry("twitch", "tv.twitch.android.app", name = "Twitch", tmdbProviderIds = emptyList(), logoPath = "/logo.png"),
      )
      val kickExtra = ProviderMapEntry("pkg:com.kick.mobile", "com.kick.mobile", name = "Kick", tmdbProviderIds = emptyList())
      val tmdbCalls = mutableListOf<String>()

      val engine = object : HttpClientEngineBase("fake-non-tmdb") {
        override val dispatcher: CoroutineDispatcher = Dispatchers.Unconfined
        override val config: HttpClientEngineConfig = HttpClientEngineConfig()

        @OptIn(io.ktor.utils.io.InternalAPI::class)
        override suspend fun execute(data: HttpRequestData): HttpResponseData {
          val path = data.url.encodedPath
          tmdbCalls += path
          val body = when {
            path == "/3/watch/providers/movie" || path == "/3/watch/providers/tv" ->
              json.encodeToString(TmdbWatchProvidersListResponse(emptyList()))
            else -> json.encodeToString(TmdbDiscoverResponse(results = emptyList()))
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
      val tmdbClient = TmdbClient(HttpClient(engine), apiKey = "test-key")
      val builder = LiveCatalogBuilder(
        providerMapRepository = ProviderMapRepository(entries),
        tmdbClient = tmdbClient,
        clearLogoManager = null,
        historyStore = CatalogHistoryStore(dir),
      )

      val twitchRec = TvProgramRecord(
        rowId = 501L,
        packageName = "tv.twitch.android.app",
        appId = "twitch",
        title = "World Championship Finals",
        description = "Esports live",
        imageUrl = "https://static-cdn.jtvnw.net/previews-ttv/live_user_test-1280x720.jpg",
        imageAspectRatio = 16f / 9f,
        intentUri = "twitch://stream/test",
        programType = -1,
        releaseDate = "2026",
        genre = "Gaming",
        durationMillis = 0L,
        lastPlaybackPositionMillis = 0L,
        lastEngagementTimeUtcMillis = nowMs,
        live = true,
        isWatchNext = false,
        author = "ESL_CS",
      )
      val ytRec = TvProgramRecord(
        rowId = 502L,
        packageName = "com.google.android.youtube.tv",
        appId = "youtube",
        title = "Settings & Subscribe Showcase",
        description = "Video synopsis that must not be shown",
        imageUrl = "https://i.ytimg.com/vi/test/hqdefault.jpg",
        imageAspectRatio = 16f / 9f,
        intentUri = "vnd.youtube:test",
        programType = -1,
        releaseDate = "2026",
        genre = "Music",
        durationMillis = 600_000L,
        lastPlaybackPositionMillis = 0L,
        lastEngagementTimeUtcMillis = nowMs,
        live = false,
        isWatchNext = false,
        author = "Tiny Desk",
      )
      val ytWatchNext = TvProgramRecord(
        rowId = 503L,
        packageName = "com.google.android.youtube.tv",
        appId = "youtube",
        title = "Watch Next Video",
        description = "Should stay out of Now",
        imageUrl = "https://i.ytimg.com/vi/wn/hqdefault.jpg",
        imageAspectRatio = 16f / 9f,
        intentUri = "vnd.youtube:wn",
        programType = -1,
        releaseDate = null,
        genre = null,
        durationMillis = 300_000L,
        lastPlaybackPositionMillis = 60_000L,
        lastEngagementTimeUtcMillis = nowMs,
        live = false,
        isWatchNext = true,
        author = "Creator Channel",
      )

      val prevLocale = Locale.getDefault()
      Locale.setDefault(Locale.forLanguageTag("en-US"))
      try {
        val output = builder.build(
          installedPackages = setOf(
            "com.google.android.youtube.tv",
            "tv.twitch.android.app",
            "com.kick.mobile",
          ),
          preferredDockIds = listOf("youtube", "twitch", "pkg:com.kick.mobile"),
          hiddenAppIds = emptySet(),
          tvData = TvReadResult(
            watchNext = listOf(ytWatchNext),
            freshChannelProgramsByAppId = mapOf(
              "youtube" to listOf(ytRec),
              "twitch" to listOf(twitchRec),
            ),
          ),
          extraDockEntries = listOf(kickExtra),
          nowMs = nowMs,
        )

        val appsById = output.catalog.apps.associateBy { it.id }
        val itemsById = output.catalog.items.associateBy { it.id }

        // YouTube and Twitch both emit non-TMDB items without hitting TMDB search
        assertFalse(tmdbCalls.any { it.contains("/search/") })
        // §11.8 Video/live Watch Next items never enter Now
        assertTrue(output.catalog.homeItemIds.none { itemsById[it]?.primaryAppId in setOf("youtube", "twitch", "pkg:com.kick.mobile") })

        val ytApp = appsById.getValue("youtube")
        assertEquals(2, ytApp.itemIds.size)
        val ytWnItem = itemsById.getValue(ytApp.itemIds[0])
        assertEquals("Creator Channel", ytWnItem.year)
        assertEquals("", ytWnItem.line)
        assertEquals("vnd.youtube:wn", ytWnItem.link)
        assertTrue(ytWnItem.openAppOnly)
        val ytItem = itemsById.getValue(ytApp.itemIds[1])
        assertFalse(ytItem.tmdbMatched)
        assertEquals("https://i.ytimg.com/vi/test/hqdefault.jpg", ytItem.ownImageUrl)
        assertEquals("youtube", ytItem.primaryAppId)
        assertEquals("Tiny Desk", ytItem.year)
        assertEquals("", ytItem.line)
        assertEquals("vnd.youtube:test", ytItem.link)
        assertTrue(ytItem.openAppOnly)
        assertEquals(null, ytItem.logoPath)

        val twitchApp = appsById.getValue("twitch")
        assertEquals(1, twitchApp.itemIds.size)
        val twitchItem = itemsById.getValue(twitchApp.itemIds.first())
        assertFalse(twitchItem.tmdbMatched)
        assertEquals(
          "https://static-cdn.jtvnw.net/previews-ttv/live_user_test-1280x720.jpg",
          twitchItem.ownImageUrl,
        )
        assertEquals("twitch", twitchItem.primaryAppId)
        assertEquals("ESL_CS", twitchItem.year)
        assertEquals("", twitchItem.line)
        assertEquals("twitch://stream/test", twitchItem.link)
        assertTrue(twitchItem.openAppOnly)
        assertEquals(LiveDataRules.REASON_LIVE, twitchApp.itemCategories[twitchItem.id])

        // Kick published nothing -> empty itemIds -> dock uses "no content" state & cinema never starts
        val kickApp = appsById.getValue("pkg:com.kick.mobile")
        assertTrue(kickApp.itemIds.isEmpty())
      } finally {
        Locale.setDefault(prevLocale)
      }
    } finally {
      dir.deleteRecursively()
    }
  }
}
