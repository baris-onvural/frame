package app.frame.launcher.data.trakt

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
import io.ktor.http.content.OutgoingContent
import io.ktor.http.headersOf
import io.ktor.util.date.GMTDate
import io.ktor.utils.io.ByteReadChannel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TraktClientTest {

  private data class RecordedRequest(
    val path: String,
    val bodyText: String,
  )

  private class FakeHttpEngine(
    private val responder: (RecordedRequest) -> Pair<HttpStatusCode, String>,
  ) : HttpClientEngineBase("fake-trakt") {
    val requests = mutableListOf<RecordedRequest>()
    override val dispatcher: CoroutineDispatcher = Dispatchers.Unconfined
    override val config: HttpClientEngineConfig = HttpClientEngineConfig()

    @OptIn(io.ktor.utils.io.InternalAPI::class)
    override suspend fun execute(data: HttpRequestData): HttpResponseData {
      val bodyText = when (val content = data.body) {
        is OutgoingContent.ByteArrayContent -> content.bytes().decodeToString()
        else -> ""
      }
      val recorded = RecordedRequest(path = data.url.encodedPath, bodyText = bodyText)
      requests += recorded
      val (status, responseBody) = responder(recorded)
      return HttpResponseData(
        statusCode = status,
        requestTime = GMTDate(),
        headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
        version = HttpProtocolVersion.HTTP_1_1,
        body = ByteReadChannel(responseBody.encodeToByteArray()),
        callContext = callContext(),
      )
    }
  }

  private fun clientWithEngine(
    clientId: String,
    clientSecret: String,
    logs: MutableList<String> = mutableListOf(),
    responder: (RecordedRequest) -> Pair<HttpStatusCode, String> = {
      HttpStatusCode.OK to "{}"
    },
  ): Pair<TraktClient, FakeHttpEngine> {
    val engine = FakeHttpEngine(responder)
    val client = TraktClient(
      httpClient = HttpClient(engine),
      clientId = clientId,
      clientSecret = clientSecret,
      logWarn = { logs += it },
    )
    return client to engine
  }

  @Test
  fun isConfiguredRequiresClientIdAndMakesSecretOptional() {
    val (emptyAll, _) = clientWithEngine(clientId = "", clientSecret = "")
    assertFalse(emptyAll.isConfigured)
    assertFalse(emptyAll.hasClientSecret)

    val (blankIdWithSecret, _) = clientWithEngine(clientId = "   ", clientSecret = "secret")
    assertFalse(blankIdWithSecret.isConfigured)
    assertTrue(blankIdWithSecret.hasClientSecret)

    val (idOnly, _) = clientWithEngine(clientId = "trakt-id", clientSecret = "")
    assertTrue(idOnly.isConfigured)
    assertFalse(idOnly.hasClientSecret)

    val (idAndWhitespaceSecret, _) = clientWithEngine(clientId = "trakt-id", clientSecret = "   ")
    assertTrue(idAndWhitespaceSecret.isConfigured)
    assertFalse(idAndWhitespaceSecret.hasClientSecret)

    val (both, _) = clientWithEngine(clientId = "trakt-id", clientSecret = "trakt-secret")
    assertTrue(both.isConfigured)
    assertTrue(both.hasClientSecret)
  }

  @Test
  fun pollDeviceTokenOmitsClientSecretWhenBlankAndSendsWhenPresent() = runBlocking {
    val (idOnlyClient, idOnlyEngine) = clientWithEngine(
      clientId = "cid-1",
      clientSecret = "  ",
    ) {
      HttpStatusCode.BadRequest to """{"error":"authorization_pending"}"""
    }

    val pendingResult = idOnlyClient.pollDeviceToken("dev-code-1")
    assertEquals(TraktTokenPollResult.Pending, pendingResult)
    assertEquals(1, idOnlyEngine.requests.size)
    assertEquals("/oauth/device/token", idOnlyEngine.requests[0].path)
    val noSecretJson = Json.parseToJsonElement(idOnlyEngine.requests[0].bodyText).jsonObject
    assertEquals("dev-code-1", noSecretJson["code"]?.jsonPrimitive?.content)
    assertEquals("cid-1", noSecretJson["client_id"]?.jsonPrimitive?.content)
    assertFalse("client_secret must be omitted when blank", "client_secret" in noSecretJson)

    val (secretClient, secretEngine) = clientWithEngine(
      clientId = "cid-2",
      clientSecret = "sec-2",
    ) {
      HttpStatusCode.OK to """{"access_token":"tok-a","refresh_token":"tok-r","expires_in":7200}"""
    }

    val authResult = secretClient.pollDeviceToken("dev-code-2")
    assertTrue(authResult is TraktTokenPollResult.Authorized)
    assertEquals(1, secretEngine.requests.size)
    val withSecretJson = Json.parseToJsonElement(secretEngine.requests[0].bodyText).jsonObject
    assertEquals("dev-code-2", withSecretJson["code"]?.jsonPrimitive?.content)
    assertEquals("cid-2", withSecretJson["client_id"]?.jsonPrimitive?.content)
    assertEquals("sec-2", withSecretJson["client_secret"]?.jsonPrimitive?.content)
  }

  @Test
  fun refreshTokenOmitsClientSecretWhenBlankAndSendsWhenPresent() = runBlocking {
    val (idOnlyClient, idOnlyEngine) = clientWithEngine(
      clientId = "cid-1",
      clientSecret = "",
    ) {
      HttpStatusCode.OK to """{"access_token":"new-a","refresh_token":"new-r","expires_in":7200}"""
    }

    val refreshedNoSecret = idOnlyClient.refreshToken("rt-1")
    assertTrue(refreshedNoSecret is TraktRefreshResult.Refreshed)
    assertEquals(1, idOnlyEngine.requests.size)
    assertEquals("/oauth/token", idOnlyEngine.requests[0].path)
    val noSecretJson = Json.parseToJsonElement(idOnlyEngine.requests[0].bodyText).jsonObject
    assertEquals("rt-1", noSecretJson["refresh_token"]?.jsonPrimitive?.content)
    assertEquals("cid-1", noSecretJson["client_id"]?.jsonPrimitive?.content)
    assertEquals("refresh_token", noSecretJson["grant_type"]?.jsonPrimitive?.content)
    assertFalse("client_secret must be omitted when blank", "client_secret" in noSecretJson)

    val (secretClient, secretEngine) = clientWithEngine(
      clientId = "cid-2",
      clientSecret = "sec-2",
    ) {
      HttpStatusCode.OK to """{"access_token":"new-a2","refresh_token":"new-r2","expires_in":7200}"""
    }

    val refreshedWithSecret = secretClient.refreshToken("rt-2")
    assertTrue(refreshedWithSecret is TraktRefreshResult.Refreshed)
    val withSecretJson = Json.parseToJsonElement(secretEngine.requests[0].bodyText).jsonObject
    assertEquals("sec-2", withSecretJson["client_secret"]?.jsonPrimitive?.content)
  }

  @Test
  fun refreshTokenRejectedWith401Or400ReturnsInvalidGrantAndLogsOnlyStatusCode() = runBlocking {
    for (status in listOf(HttpStatusCode.Unauthorized, HttpStatusCode.BadRequest)) {
      val logs = mutableListOf<String>()
      val (client, _) = clientWithEngine(
        clientId = "cid-secret-leak-check",
        clientSecret = "",
        logs = logs,
      ) {
        status to """{"error":"invalid_client","error_description":"sensitive details"}"""
      }

      val result = client.refreshToken("refresh-token-leak-check")
      assertEquals(TraktRefreshResult.InvalidGrant, result)
      assertEquals(listOf("Trakt token refresh HTTP ${status.value}"), logs)
      assertFalse(logs.single().contains("invalid_client"))
      assertFalse(logs.single().contains("sensitive"))
      assertFalse(logs.single().contains("cid-secret-leak-check"))
      assertFalse(logs.single().contains("refresh-token-leak-check"))
    }
  }

  @Test
  fun activateUrlFallbacksUseAuthTraktTvLowercase() {
    assertEquals("https://auth.trakt.tv/activate", TraktClient.ACTIVATE_URL_QR)
    assertEquals("auth.trakt.tv/activate", TraktClient.ACTIVATE_URL_DISPLAY)
  }

  @Test
  fun writeEndpointsSendExactPayloadsForWatchlistWatchedEpisodeAndUndo() = runBlocking {
    val (client, engine) = clientWithEngine(
      clientId = "cid-write",
      clientSecret = "",
    ) {
      HttpStatusCode.Created to """{"added":{"movies":1}}"""
    }

    assertEquals(TraktWriteResult.Success, client.addToWatchlist("tok-1", "movie", 550))
    assertEquals(TraktWriteResult.Success, client.removeFromWatchlist("tok-1", "tv", 1396))
    assertEquals(TraktWriteResult.Success, client.addMovieToHistory("tok-1", 550, "2026-11-16T12:00:00Z"))
    assertEquals(TraktWriteResult.Success, client.removeMovieFromHistory("tok-1", 550))
    assertEquals(TraktWriteResult.Success, client.addShowToHistory("tok-1", 1396, "2026-11-16T12:00:00Z"))
    assertEquals(TraktWriteResult.Success, client.removeShowFromHistory("tok-1", 1396))
    assertEquals(TraktWriteResult.Success, client.addEpisodeToHistory("tok-1", 1396, 2, 5, "2026-11-16T12:00:00Z"))
    assertEquals(TraktWriteResult.Success, client.removeEpisodeFromHistory("tok-1", 1396, 2, 5))

    assertEquals(
      listOf(
        "/sync/watchlist",
        "/sync/watchlist/remove",
        "/sync/history",
        "/sync/history/remove",
        "/sync/history",
        "/sync/history/remove",
        "/sync/history",
        "/sync/history/remove",
      ),
      engine.requests.map { it.path },
    )
    val wlAddJson = Json.parseToJsonElement(engine.requests[0].bodyText).jsonObject
    assertTrue("movies" in wlAddJson)
    val epJson = Json.parseToJsonElement(engine.requests[6].bodyText).jsonObject
    assertTrue("shows" in epJson)
    assertTrue(engine.requests[6].bodyText.contains(""""number":5"""))
  }

  @Test
  fun traktCacheStoreMutationsPersistAndRestoreCleanly() {
    val tmpDir = java.nio.file.Files.createTempDirectory("trakt-cache-test").toFile()
    try {
      val (client, _) = clientWithEngine(clientId = "cid", clientSecret = "")
      val store = TraktCacheStore(tmpDir, client)

      val snap1 = store.setWatchlisted("movie", 550, "Fight Club", true, "2026-11-16T12:00:00Z")
      assertTrue(snap1.watchlist.any { it.mediaType == "movie" && it.tmdbId == 550 })

      store.setMovieWatched(550, "Fight Club", "2026-11-16T12:05:00Z")
      val afterMovieWatched = store.readSnapshot()
      assertTrue(afterMovieWatched.watchedMovies.any { it.tmdbId == 550 })
      assertFalse(afterMovieWatched.watchlist.any { it.mediaType == "movie" && it.tmdbId == 550 })

      // Restore reverts trakt_cache.json completely
      store.restoreSnapshot(snap1)
      val restored = store.readSnapshot()
      assertFalse(restored.watchedMovies.any { it.tmdbId == 550 })
      assertTrue(restored.watchlist.any { it.mediaType == "movie" && it.tmdbId == 550 })

      store.setEpisodeWatched(1396, nextSeason = 2, nextEpisode = 6, nowIso = "2026-11-16T12:10:00Z")
      assertEquals(6, store.readSnapshot().showProgress[1396]?.nextEpisode)

      store.setShowWholeWatched(1396, "Breaking Bad", "2026-11-16T12:15:00Z")
      val afterShowWatched = store.readSnapshot()
      assertTrue(afterShowWatched.watchedShows.any { it.tmdbId == 1396 })
      assertFalse(1396 in afterShowWatched.showProgress)
    } finally {
      tmpDir.deleteRecursively()
    }
  }
}
