package app.frame.launcher.data.trakt

import app.frame.launcher.domain.rules.LiveDataRules
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngineBase
import io.ktor.client.engine.HttpClientEngineConfig
import io.ktor.client.engine.callContext
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.ContentType
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpProtocolVersion
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.util.date.GMTDate
import io.ktor.utils.io.ByteReadChannel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.time.Instant

class TraktSyncAndCacheTest {

  private data class RecordedGet(
    val method: HttpMethod,
    val path: String,
    val queryParams: Map<String, String>,
    val headers: Headers,
  )

  private data class MockResponse(
    val status: HttpStatusCode,
    val body: String,
    val headers: Headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
  )

  private class FakeTraktEngine(
    private val handler: (RecordedGet) -> MockResponse,
  ) : HttpClientEngineBase("fake-trakt-read") {
    val requests = mutableListOf<RecordedGet>()
    override val dispatcher: CoroutineDispatcher = Dispatchers.Unconfined
    override val config: HttpClientEngineConfig = HttpClientEngineConfig()

    @OptIn(io.ktor.utils.io.InternalAPI::class)
    override suspend fun execute(data: HttpRequestData): HttpResponseData {
      val params = data.url.parameters.entries().associate { it.key to it.value.firstOrNull().orEmpty() }
      val rec = RecordedGet(
        method = data.method,
        path = data.url.encodedPath,
        queryParams = params,
        headers = data.headers,
      )
      requests += rec
      val mock = handler(rec)
      return HttpResponseData(
        statusCode = mock.status,
        requestTime = GMTDate(),
        headers = mock.headers,
        version = HttpProtocolVersion.HTTP_1_1,
        body = ByteReadChannel(mock.body.encodeToByteArray()),
        callContext = callContext(),
      )
    }
  }

  @Test
  fun syncRespectsLastActivitiesTimestampsAnd60DayShowWindowAndReadOnlyGets() = runBlocking {
    val dir = Files.createTempDirectory("trakt-cache-test").toFile()
    try {
      val nowMs = Instant.parse("2026-11-16T12:00:00Z").toEpochMilli()
      val recentIso = "2026-11-10T12:00:00.000Z" // 6 days ago (within 60d)
      val oldIso = "2026-08-01T12:00:00.000Z" // > 100 days ago (outside 60d)
      var activitiesPausedAt = "2026-11-15T10:00:00.000Z"

      val engine = FakeTraktEngine { req ->
        when (req.path) {
          "/sync/last_activities" -> MockResponse(
            HttpStatusCode.OK,
            """
            {
              "movies": { "watched_at": "2026-11-10T00:00:00.000Z", "rated_at": "2026-11-05T00:00:00.000Z", "watchlisted_at": "2026-11-01T00:00:00.000Z", "paused_at": "$activitiesPausedAt" },
              "episodes": { "watched_at": "2026-11-10T12:00:00.000Z", "paused_at": "$activitiesPausedAt" },
              "shows": { "rated_at": "2026-11-05T00:00:00.000Z", "watchlisted_at": "2026-11-01T00:00:00.000Z" },
              "watchlist": { "updated_at": "2026-11-01T00:00:00.000Z" }
            }
            """.trimIndent(),
          )
          "/sync/watchlist" -> MockResponse(
            HttpStatusCode.OK,
            """[{"type":"movie","listed_at":"2026-11-01T00:00:00.000Z","movie":{"title":"WL Movie","ids":{"trakt":1,"tmdb":101}}},{"type":"movie","movie":{"title":"No TMDB","ids":{"trakt":2}}}]""",
          )
          "/sync/playback" -> MockResponse(
            HttpStatusCode.OK,
            """[{"type":"episode","progress":42.5,"paused_at":"$activitiesPausedAt","episode":{"season":2,"number":3},"show":{"title":"Paused Show","ids":{"trakt":10,"tmdb":202}}}]""",
          )
          "/sync/watched/movies" -> MockResponse(
            HttpStatusCode.OK,
            """[{"plays":1,"last_watched_at":"2026-11-08T00:00:00.000Z","movie":{"title":"Watched Film","ids":{"trakt":3,"tmdb":303}}}]""",
          )
          "/sync/watched/shows" -> {
            assertEquals("noseasons", req.queryParams["extended"])
            MockResponse(
              HttpStatusCode.OK,
              """
              [
                {"plays":5,"last_watched_at":"$recentIso","show":{"title":"Recent Show","ids":{"trakt":40,"tmdb":404}}},
                {"plays":10,"last_watched_at":"$oldIso","show":{"title":"Old Show","ids":{"trakt":50,"tmdb":505}}}
              ]
              """.trimIndent(),
            )
          }
          "/shows/40/progress/watched" -> MockResponse(
            HttpStatusCode.OK,
            """{"aired":10,"completed":4,"last_watched_at":"$recentIso","next_episode":{"season":2,"number":3,"title":"Ep3"}}""",
          )
          "/sync/ratings" -> MockResponse(
            HttpStatusCode.OK,
            """[{"rating":9,"rated_at":"2026-11-05T00:00:00.000Z","type":"movie","movie":{"title":"Rated","ids":{"trakt":6,"tmdb":606}}}]""",
          )
          "/recommendations/movies" -> {
            assertEquals("true", req.queryParams["ignore_watchlisted"])
            assertEquals(LiveDataRules.TRAKT_RECOMMENDATIONS_LIMIT.toString(), req.queryParams["limit"])
            MockResponse(HttpStatusCode.OK, """[{"title":"Rec Movie","ids":{"trakt":7,"tmdb":707}}]""")
          }
          "/recommendations/shows" -> {
            assertEquals("true", req.queryParams["ignore_watchlisted"])
            assertEquals(LiveDataRules.TRAKT_RECOMMENDATIONS_LIMIT.toString(), req.queryParams["limit"])
            MockResponse(HttpStatusCode.OK, """[{"title":"Rec Show","ids":{"trakt":8,"tmdb":808}}]""")
          }
          else -> error("Unexpected request: ${req.path}")
        }
      }

      val client = TraktClient(HttpClient(engine), clientId = "cid", clientSecret = "")
      val store = TraktCacheStore(dir, client)

      // First sync fetches all parts, skips items without ids.tmdb, and queries progress only for 60d show (trakt=40, not 50)
      val first = store.sync("tok-1", nowMs, force = true)
      assertTrue(first.changed)
      assertTrue(engine.requests.all { it.method == HttpMethod.Get })
      assertTrue(engine.requests.all {
        it.headers["trakt-api-version"] == "2" &&
          it.headers["trakt-api-key"] == "cid" &&
          it.headers["Authorization"] == "Bearer tok-1"
      })
      assertEquals(1, first.userData.watchlist.size)
      assertEquals(101, first.userData.watchlist.single().tmdbId)
      assertEquals(1, first.userData.playback.size)
      assertEquals(202, first.userData.playback.single().tmdbId)
      assertEquals(1, first.userData.watchedMovies.size)
      assertEquals(2, first.userData.watchedShows.size)
      assertEquals(setOf(404), first.userData.showProgress.keys)
      assertEquals(2, first.userData.showProgress.getValue(404).nextSeason)
      assertEquals(3, first.userData.showProgress.getValue(404).nextEpisode)
      assertEquals(1, first.userData.ratings.size)
      assertEquals(2, first.userData.recommendations.size)
      assertFalse(engine.requests.any { it.path == "/shows/50/progress/watched" })

      // App-start sync within 6h does zero requests
      engine.requests.clear()
      val within6h = store.sync("tok-1", nowMs + 2L * 60 * 60 * 1000, force = false)
      assertFalse(within6h.changed)
      assertTrue(engine.requests.isEmpty())

      // Forced sync when timestamps didn't change calls ONLY /sync/last_activities
      engine.requests.clear()
      val unchanged = store.sync("tok-1", nowMs + 7L * 60 * 60 * 1000, force = false)
      assertFalse(unchanged.changed)
      assertEquals(listOf("/sync/last_activities"), engine.requests.map { it.path })

      // Only paused_at changed -> calls /sync/last_activities and /sync/playback ONLY
      engine.requests.clear()
      activitiesPausedAt = "2026-11-16T11:00:00.000Z"
      val playbackOnly = store.sync("tok-1", nowMs + 14L * 60 * 60 * 1000, force = false)
      assertTrue(playbackOnly.changed)
      assertEquals(listOf("/sync/last_activities", "/sync/playback"), engine.requests.map { it.path })
    } finally {
      dir.deleteRecursively()
    }
  }

  @Test
  fun clientRespectsHttp429RetryAfterAndCooldown() = runBlocking {
    val delays = mutableListOf<Long>()
    var callCount = 0
    val engine = FakeTraktEngine { req ->
      callCount++
      if (callCount == 1) {
        MockResponse(
          status = HttpStatusCode.TooManyRequests,
          body = "",
          headers = headersOf("Retry-After", "2"),
        )
      } else {
        MockResponse(
          status = HttpStatusCode.OK,
          body = """[{"title":"Recovered","ids":{"trakt":1,"tmdb":99}}]""",
        )
      }
    }
    val client = TraktClient(
      httpClient = HttpClient(engine),
      clientId = "cid",
      clientSecret = "",
      delayMs = { ms -> delays += ms },
    )

    val result = client.fetchRecommendations("tok", "movies")
    assertTrue(result is TraktFetchResult.Success)
    assertEquals(listOf(2000L), delays)
    assertEquals(2, callCount)
    assertEquals(99, (result as TraktFetchResult.Success).value.single().tmdbId)
  }

  @Test
  fun largeRetryAfterSetsRateLimitCooldownInCacheStore() = runBlocking {
    val dir = Files.createTempDirectory("trakt-429-test").toFile()
    try {
      val nowMs = 1_000_000L
      val engine = FakeTraktEngine {
        MockResponse(
          status = HttpStatusCode.TooManyRequests,
          body = "",
          headers = headersOf("Retry-After", "120"),
        )
      }
      val client = TraktClient(HttpClient(engine), clientId = "cid", clientSecret = "")
      val store = TraktCacheStore(dir, client)

      val outcome = store.sync("tok", nowMs, force = true)
      assertFalse(outcome.changed)
      assertEquals(1, engine.requests.size)

      // Within the 120s Retry-After window, even forced sync respects cooldown and hits 0 endpoints
      engine.requests.clear()
      store.sync("tok", nowMs + 30_000L, force = true)
      assertTrue(engine.requests.isEmpty())
    } finally {
      dir.deleteRecursively()
    }
  }
}
