package app.frame.launcher.data.trakt

import android.util.Log
import app.frame.launcher.BuildConfig
import app.frame.launcher.domain.rules.LiveDataRules
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * §8.12.4, §11.3, §8.14 Trakt API client (device-code OAuth, token refresh, user profile,
 * watchlist, last_activities, playback progress, watched history, show progress, ratings,
 * recommendations, and explicit user-initiated watchlist/history writes).
 * Automatic scrobbling stays off. Never logs client credentials or user tokens.
 */
class TraktClient(
  private val httpClient: HttpClient,
  clientId: String = BuildConfig.TRAKT_CLIENT_ID,
  clientSecret: String = BuildConfig.TRAKT_CLIENT_SECRET,
  private val logWarn: (String) -> Unit = { msg ->
    if (BuildConfig.DEBUG) runCatching { Log.w(TAG, msg) }
  },
  private val delayMs: suspend (Long) -> Unit = { kotlinx.coroutines.delay(it) },
) {
  private val clientId: String = clientId.trim()
  private val clientSecret: String = clientSecret.trim()
  private val optionalClientSecret: String?
    get() = clientSecret.takeIf { it.isNotBlank() }
  private val json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = false
  }

  val isConfigured: Boolean
    get() = clientId.isNotBlank()

  val hasClientSecret: Boolean
    get() = clientSecret.isNotBlank()

  suspend fun requestDeviceCode(): TraktDeviceCodeResponse? {
    if (!isConfigured) return null
    return try {
      val response = httpClient.post("$BASE_URL/oauth/device/code") {
        header("trakt-api-version", API_VERSION)
        header("trakt-api-key", clientId)
        contentType(ContentType.Application.Json)
        setBody(json.encodeToString(TraktDeviceCodeRequest(clientId = clientId)))
      }
      if (!response.status.isSuccess()) {
        logWarn("Trakt device code HTTP ${response.status.value}")
        return null
      }
      json.decodeFromString<TraktDeviceCodeResponse>(response.bodyAsText())
    } catch (t: Throwable) {
      logWarn("Trakt device code failed: ${t::class.simpleName}")
      null
    }
  }

  suspend fun pollDeviceToken(deviceCode: String): TraktTokenPollResult {
    if (!isConfigured || deviceCode.isBlank()) return TraktTokenPollResult.ExpiredOrDenied
    return try {
      val response = httpClient.post("$BASE_URL/oauth/device/token") {
        header("trakt-api-version", API_VERSION)
        header("trakt-api-key", clientId)
        contentType(ContentType.Application.Json)
        setBody(
          json.encodeToString(
            TraktDeviceTokenRequest(
              code = deviceCode,
              clientId = clientId,
              clientSecret = optionalClientSecret,
            ),
          ),
        )
      }
      when (response.status.value) {
        200 -> {
          val token = json.decodeFromString<TraktTokenResponse>(response.bodyAsText())
          TraktTokenPollResult.Authorized(token)
        }
        400 -> TraktTokenPollResult.Pending
        429 -> TraktTokenPollResult.SlowDown
        404, 409, 410, 418 -> TraktTokenPollResult.ExpiredOrDenied
        else -> TraktTokenPollResult.TransientError
      }
    } catch (t: Throwable) {
      logWarn("Trakt token poll failed: ${t::class.simpleName}")
      TraktTokenPollResult.TransientError
    }
  }

  suspend fun refreshToken(refreshToken: String): TraktRefreshResult {
    if (!isConfigured || refreshToken.isBlank()) return TraktRefreshResult.InvalidGrant
    return try {
      val response = httpClient.post("$BASE_URL/oauth/token") {
        header("trakt-api-version", API_VERSION)
        header("trakt-api-key", clientId)
        contentType(ContentType.Application.Json)
        setBody(
          json.encodeToString(
            TraktRefreshTokenRequest(
              refreshToken = refreshToken,
              clientId = clientId,
              clientSecret = optionalClientSecret,
            ),
          ),
        )
      }
      when (response.status.value) {
        200 -> TraktRefreshResult.Refreshed(
          json.decodeFromString<TraktTokenResponse>(response.bodyAsText()),
        )
        400, 401 -> {
          logWarn("Trakt token refresh HTTP ${response.status.value}")
          TraktRefreshResult.InvalidGrant
        }
        else -> {
          logWarn("Trakt token refresh HTTP ${response.status.value}")
          TraktRefreshResult.TransientError
        }
      }
    } catch (t: Throwable) {
      logWarn("Trakt token refresh failed: ${t::class.simpleName}")
      TraktRefreshResult.TransientError
    }
  }

  suspend fun fetchUsername(accessToken: String): String? {
    if (!isConfigured || accessToken.isBlank()) return null
    return try {
      val response = httpClient.get("$BASE_URL/users/settings") {
        header("trakt-api-version", API_VERSION)
        header("trakt-api-key", clientId)
        header("Authorization", "Bearer $accessToken")
      }
      if (!response.status.isSuccess()) return null
      val settings = json.decodeFromString<TraktUserSettingsResponse>(response.bodyAsText())
      settings.user?.username?.takeIf { it.isNotBlank() }
        ?: settings.user?.ids?.slug?.takeIf { it.isNotBlank() }
    } catch (_: Throwable) {
      null
    }
  }

  suspend fun fetchLastActivities(accessToken: String): TraktFetchResult<TraktLastActivitiesResponse> =
    getJsonWithRateLimit(
      path = "/sync/last_activities",
      accessToken = accessToken,
      label = "last_activities",
    )

  suspend fun fetchWatchlist(accessToken: String): List<TraktWatchlistEntry> {
    return when (val res = fetchWatchlistResult(accessToken)) {
      is TraktFetchResult.Success -> res.value
      else -> emptyList()
    }
  }

  suspend fun fetchWatchlistResult(accessToken: String): TraktFetchResult<List<TraktWatchlistEntry>> {
    return when (val res = getJsonWithRateLimit<List<TraktWatchlistItemDto>>(
      path = "/sync/watchlist",
      accessToken = accessToken,
      label = "watchlist",
    )) {
      is TraktFetchResult.Success -> TraktFetchResult.Success(mapWatchlistDtos(res.value))
      is TraktFetchResult.RateLimited -> res
      TraktFetchResult.Unauthorized -> TraktFetchResult.Unauthorized
      TraktFetchResult.Error -> TraktFetchResult.Error
    }
  }

  suspend fun fetchPlaybackProgress(accessToken: String): TraktFetchResult<List<TraktPlaybackEntry>> {
    return when (val res = getJsonWithRateLimit<List<TraktPlaybackItemDto>>(
      path = "/sync/playback",
      accessToken = accessToken,
      label = "playback",
    )) {
      is TraktFetchResult.Success -> TraktFetchResult.Success(mapPlaybackDtos(res.value))
      is TraktFetchResult.RateLimited -> res
      TraktFetchResult.Unauthorized -> TraktFetchResult.Unauthorized
      TraktFetchResult.Error -> TraktFetchResult.Error
    }
  }

  suspend fun fetchWatchedMovies(accessToken: String): TraktFetchResult<List<TraktWatchedMovieEntry>> {
    return when (val res = getJsonWithRateLimit<List<TraktWatchedMovieDto>>(
      path = "/sync/watched/movies",
      accessToken = accessToken,
      label = "watched/movies",
    )) {
      is TraktFetchResult.Success -> TraktFetchResult.Success(mapWatchedMovieDtos(res.value))
      is TraktFetchResult.RateLimited -> res
      TraktFetchResult.Unauthorized -> TraktFetchResult.Unauthorized
      TraktFetchResult.Error -> TraktFetchResult.Error
    }
  }

  suspend fun fetchWatchedShows(accessToken: String): TraktFetchResult<List<TraktWatchedShowEntry>> {
    return when (val res = getJsonWithRateLimit<List<TraktWatchedShowDto>>(
      path = "/sync/watched/shows",
      accessToken = accessToken,
      params = mapOf("extended" to "noseasons"),
      label = "watched/shows",
    )) {
      is TraktFetchResult.Success -> TraktFetchResult.Success(mapWatchedShowDtos(res.value))
      is TraktFetchResult.RateLimited -> res
      TraktFetchResult.Unauthorized -> TraktFetchResult.Unauthorized
      TraktFetchResult.Error -> TraktFetchResult.Error
    }
  }

  suspend fun fetchShowProgress(
    accessToken: String,
    traktShowId: Int,
    tmdbId: Int,
  ): TraktFetchResult<TraktShowProgressEntry> {
    return when (val res = getJsonWithRateLimit<TraktShowProgressResponse>(
      path = "/shows/$traktShowId/progress/watched",
      accessToken = accessToken,
      params = mapOf(
        "hidden" to "false",
        "specials" to "false",
        "count_specials" to "false",
      ),
      label = "shows/progress",
    )) {
      is TraktFetchResult.Success -> {
        val dto = res.value
        val nextEp = dto.nextEpisode?.takeIf { it.season > 0 || it.number > 0 }
        TraktFetchResult.Success(
          TraktShowProgressEntry(
            traktId = traktShowId,
            tmdbId = tmdbId,
            aired = dto.aired,
            completed = dto.completed,
            lastWatchedAt = dto.lastWatchedAt,
            nextSeason = nextEp?.season,
            nextEpisode = nextEp?.number,
            nextEpisodeTitle = nextEp?.title,
          ),
        )
      }
      is TraktFetchResult.RateLimited -> res
      TraktFetchResult.Unauthorized -> TraktFetchResult.Unauthorized
      TraktFetchResult.Error -> TraktFetchResult.Error
    }
  }

  suspend fun fetchRatings(accessToken: String): TraktFetchResult<List<TraktRatingEntry>> {
    return when (val res = getJsonWithRateLimit<List<TraktRatingItemDto>>(
      path = "/sync/ratings",
      accessToken = accessToken,
      label = "ratings",
    )) {
      is TraktFetchResult.Success -> TraktFetchResult.Success(mapRatingDtos(res.value))
      is TraktFetchResult.RateLimited -> res
      TraktFetchResult.Unauthorized -> TraktFetchResult.Unauthorized
      TraktFetchResult.Error -> TraktFetchResult.Error
    }
  }

  suspend fun fetchRecommendations(
    accessToken: String,
    traktType: String,
    limit: Int = LiveDataRules.TRAKT_RECOMMENDATIONS_LIMIT,
  ): TraktFetchResult<List<TraktRecommendationEntry>> {
    val normType = traktType.lowercase()
    val mediaType = when (normType) {
      "movies" -> "movie"
      "shows" -> "tv"
      else -> return TraktFetchResult.Error
    }
    return when (val res = getJsonWithRateLimit<List<TraktMediaObjectDto>>(
      path = "/recommendations/$normType",
      accessToken = accessToken,
      params = mapOf(
        "ignore_watchlisted" to "true",
        "limit" to limit.toString(),
      ),
      label = "recommendations/$normType",
    )) {
      is TraktFetchResult.Success -> TraktFetchResult.Success(
        mapRecommendationDtos(res.value, mediaType),
      )
      is TraktFetchResult.RateLimited -> res
      TraktFetchResult.Unauthorized -> TraktFetchResult.Unauthorized
      TraktFetchResult.Error -> TraktFetchResult.Error
    }
  }

  suspend fun addToWatchlist(
    accessToken: String,
    mediaType: String,
    tmdbId: Int,
  ): TraktWriteResult = postSync(
    path = "/sync/watchlist",
    accessToken = accessToken,
    payload = buildWatchlistPayload(mediaType, tmdbId),
    label = "sync/watchlist",
  )

  suspend fun removeFromWatchlist(
    accessToken: String,
    mediaType: String,
    tmdbId: Int,
  ): TraktWriteResult = postSync(
    path = "/sync/watchlist/remove",
    accessToken = accessToken,
    payload = buildWatchlistPayload(mediaType, tmdbId),
    label = "sync/watchlist/remove",
  )

  suspend fun addMovieToHistory(
    accessToken: String,
    tmdbId: Int,
    watchedAtIso: String,
  ): TraktWriteResult = postSync(
    path = "/sync/history",
    accessToken = accessToken,
    payload = buildMovieWatchedPayload(tmdbId, watchedAtIso),
    label = "sync/history",
  )

  suspend fun removeMovieFromHistory(
    accessToken: String,
    tmdbId: Int,
  ): TraktWriteResult = postSync(
    path = "/sync/history/remove",
    accessToken = accessToken,
    payload = buildMovieWatchedPayload(tmdbId, watchedAtIso = null),
    label = "sync/history/remove",
  )

  suspend fun addShowToHistory(
    accessToken: String,
    tmdbId: Int,
    watchedAtIso: String,
  ): TraktWriteResult = postSync(
    path = "/sync/history",
    accessToken = accessToken,
    payload = buildShowWatchedPayload(tmdbId, watchedAtIso),
    label = "sync/history",
  )

  suspend fun removeShowFromHistory(
    accessToken: String,
    tmdbId: Int,
  ): TraktWriteResult = postSync(
    path = "/sync/history/remove",
    accessToken = accessToken,
    payload = buildShowWatchedPayload(tmdbId, watchedAtIso = null),
    label = "sync/history/remove",
  )

  suspend fun addEpisodeToHistory(
    accessToken: String,
    tmdbId: Int,
    season: Int,
    episode: Int,
    watchedAtIso: String,
  ): TraktWriteResult = postSync(
    path = "/sync/history",
    accessToken = accessToken,
    payload = buildEpisodeWatchedPayload(tmdbId, season, episode, watchedAtIso),
    label = "sync/history",
  )

  suspend fun removeEpisodeFromHistory(
    accessToken: String,
    tmdbId: Int,
    season: Int,
    episode: Int,
  ): TraktWriteResult = postSync(
    path = "/sync/history/remove",
    accessToken = accessToken,
    payload = buildEpisodeWatchedPayload(tmdbId, season, episode, watchedAtIso = null),
    label = "sync/history/remove",
  )

  private suspend fun postSync(
    path: String,
    accessToken: String,
    payload: TraktSyncRequest,
    label: String,
  ): TraktWriteResult {
    if (!isConfigured || accessToken.isBlank()) return TraktWriteResult.Error
    var attempt = 0
    while (attempt < 2) {
      attempt++
      try {
        val response = httpClient.post("$BASE_URL$path") {
          header("trakt-api-version", API_VERSION)
          header("trakt-api-key", clientId)
          header("Authorization", "Bearer $accessToken")
          contentType(ContentType.Application.Json)
          setBody(json.encodeToString(payload))
        }
        val statusCode = response.status.value
        if (statusCode == 429) {
          val retryAfterSec = response.headers["Retry-After"]?.trim()?.toLongOrNull() ?: DEFAULT_RETRY_AFTER_SEC
          if (attempt == 1 && retryAfterSec in 1L..MAX_INLINE_RETRY_AFTER_SEC) {
            logWarn("Trakt $label HTTP 429; waiting ${retryAfterSec}s")
            delayMs(retryAfterSec * 1000L)
            continue
          }
          logWarn("Trakt $label HTTP 429 (Retry-After=${retryAfterSec}s)")
          return TraktWriteResult.RateLimited(retryAfterSec.coerceAtLeast(1L))
        }
        if (statusCode == 401) {
          logWarn("Trakt $label HTTP 401")
          return TraktWriteResult.Unauthorized
        }
        if (!response.status.isSuccess()) {
          logWarn("Trakt $label HTTP $statusCode")
          return TraktWriteResult.Error
        }
        return TraktWriteResult.Success
      } catch (t: Throwable) {
        logWarn("Trakt $label failed: ${t::class.simpleName}")
        return TraktWriteResult.Error
      }
    }
    return TraktWriteResult.Error
  }

  private suspend inline fun <reified T> getJsonWithRateLimit(
    path: String,
    accessToken: String,
    params: Map<String, String> = emptyMap(),
    label: String,
  ): TraktFetchResult<T> {
    if (!isConfigured || accessToken.isBlank()) return TraktFetchResult.Error
    var attempt = 0
    while (attempt < 2) {
      attempt++
      try {
        val response = httpClient.get("$BASE_URL$path") {
          header("trakt-api-version", API_VERSION)
          header("trakt-api-key", clientId)
          header("Authorization", "Bearer $accessToken")
          params.forEach { (k, v) -> parameter(k, v) }
        }
        val statusCode = response.status.value
        if (statusCode == 429) {
          val retryAfterSec = response.headers["Retry-After"]?.trim()?.toLongOrNull()
          val waitSec = retryAfterSec ?: DEFAULT_RETRY_AFTER_SEC
          if (attempt == 1 && waitSec in 1L..MAX_INLINE_RETRY_AFTER_SEC) {
            logWarn("Trakt $label HTTP 429; waiting ${waitSec}s")
            delayMs(waitSec * 1000L)
            continue
          }
          logWarn("Trakt $label HTTP 429 (Retry-After=${waitSec}s)")
          return TraktFetchResult.RateLimited(waitSec.coerceAtLeast(1L))
        }
        if (statusCode == 401) {
          logWarn("Trakt $label HTTP 401")
          return TraktFetchResult.Unauthorized
        }
        if (!response.status.isSuccess()) {
          logWarn("Trakt $label HTTP $statusCode")
          return TraktFetchResult.Error
        }
        return TraktFetchResult.Success(json.decodeFromString<T>(response.bodyAsText()))
      } catch (t: Throwable) {
        logWarn("Trakt $label failed: ${t::class.simpleName}")
        return TraktFetchResult.Error
      }
    }
    return TraktFetchResult.Error
  }

  companion object {
    private const val TAG = "FrameTrakt"
    private const val BASE_URL = "https://api.trakt.tv"
    private const val API_VERSION = "2"
    private const val DEFAULT_RETRY_AFTER_SEC = 1L
    private const val MAX_INLINE_RETRY_AFTER_SEC = 30L
    const val ACTIVATE_URL_DISPLAY = "auth.trakt.tv/activate"
    const val ACTIVATE_URL_QR = "https://auth.trakt.tv/activate"

    fun formatUserCode(code: String): String {
      val clean = code.trim()
      return if (clean.length == 8 && !clean.contains(' ')) {
        "${clean.substring(0, 4)} ${clean.substring(4)}"
      } else {
        clean
      }
    }

    fun buildWatchlistPayload(mediaType: String, tmdbId: Int): TraktSyncRequest {
      val ids = TraktMediaIdsDto(tmdb = tmdbId)
      return if (mediaType.equals("tv", ignoreCase = true) || mediaType.equals("series", ignoreCase = true)) {
        TraktSyncRequest(shows = listOf(TraktSyncShowItem(ids = ids)))
      } else {
        TraktSyncRequest(movies = listOf(TraktSyncMovieItem(ids = ids)))
      }
    }

    fun buildMovieWatchedPayload(tmdbId: Int, watchedAtIso: String?): TraktSyncRequest =
      TraktSyncRequest(movies = listOf(TraktSyncMovieItem(ids = TraktMediaIdsDto(tmdb = tmdbId), watchedAt = watchedAtIso)))

    fun buildShowWatchedPayload(tmdbId: Int, watchedAtIso: String?): TraktSyncRequest =
      TraktSyncRequest(shows = listOf(TraktSyncShowItem(ids = TraktMediaIdsDto(tmdb = tmdbId), watchedAt = watchedAtIso)))

    fun buildEpisodeWatchedPayload(
      tmdbId: Int,
      season: Int,
      episode: Int,
      watchedAtIso: String?,
    ): TraktSyncRequest = TraktSyncRequest(
      shows = listOf(
        TraktSyncShowItem(
          ids = TraktMediaIdsDto(tmdb = tmdbId),
          seasons = listOf(
            TraktSyncSeasonRef(
              number = season,
              episodes = listOf(TraktSyncEpisodeRef(number = episode, watchedAt = watchedAtIso)),
            ),
          ),
        ),
      ),
    )

    internal fun mapWatchlistDtos(items: List<TraktWatchlistItemDto>): List<TraktWatchlistEntry> {
      return items.mapNotNull { dto ->
        when (dto.type.lowercase()) {
          "movie" -> {
            val tmdbId = dto.movie?.ids?.tmdb ?: return@mapNotNull null
            TraktWatchlistEntry(
              mediaType = "movie",
              tmdbId = tmdbId,
              title = dto.movie.title,
              listedAt = dto.listedAt,
            )
          }
          "show" -> {
            val tmdbId = dto.show?.ids?.tmdb ?: return@mapNotNull null
            TraktWatchlistEntry(
              mediaType = "tv",
              tmdbId = tmdbId,
              title = dto.show.title,
              listedAt = dto.listedAt,
            )
          }
          else -> null
        }
      }
    }

    internal fun mapPlaybackDtos(items: List<TraktPlaybackItemDto>): List<TraktPlaybackEntry> {
      return items.mapNotNull { dto ->
        when (dto.type.lowercase()) {
          "movie" -> {
            val tmdbId = dto.movie?.ids?.tmdb ?: return@mapNotNull null
            TraktPlaybackEntry(
              mediaType = "movie",
              tmdbId = tmdbId,
              title = dto.movie.title,
              progressPercent = dto.progress,
              pausedAt = dto.pausedAt,
            )
          }
          "episode" -> {
            val tmdbId = dto.show?.ids?.tmdb ?: return@mapNotNull null
            val ep = dto.episode
            TraktPlaybackEntry(
              mediaType = "tv",
              tmdbId = tmdbId,
              title = dto.show.title,
              progressPercent = dto.progress,
              pausedAt = dto.pausedAt,
              season = ep?.season,
              episode = ep?.number,
            )
          }
          else -> null
        }
      }
    }

    internal fun mapWatchedMovieDtos(items: List<TraktWatchedMovieDto>): List<TraktWatchedMovieEntry> {
      return items.mapNotNull { dto ->
        val tmdbId = dto.movie?.ids?.tmdb ?: return@mapNotNull null
        TraktWatchedMovieEntry(
          tmdbId = tmdbId,
          title = dto.movie.title,
          lastWatchedAt = dto.lastWatchedAt,
        )
      }
    }

    internal fun mapWatchedShowDtos(items: List<TraktWatchedShowDto>): List<TraktWatchedShowEntry> {
      return items.mapNotNull { dto ->
        val ids = dto.show?.ids ?: return@mapNotNull null
        val tmdbId = ids.tmdb ?: return@mapNotNull null
        val traktId = ids.trakt ?: return@mapNotNull null
        TraktWatchedShowEntry(
          traktId = traktId,
          tmdbId = tmdbId,
          title = dto.show.title,
          lastWatchedAt = dto.lastWatchedAt,
        )
      }
    }

    internal fun mapRatingDtos(items: List<TraktRatingItemDto>): List<TraktRatingEntry> {
      return items.mapNotNull { dto ->
        when (dto.type.lowercase()) {
          "movie" -> {
            val tmdbId = dto.movie?.ids?.tmdb ?: return@mapNotNull null
            TraktRatingEntry(
              mediaType = "movie",
              tmdbId = tmdbId,
              title = dto.movie.title,
              rating = dto.rating,
              ratedAt = dto.ratedAt,
            )
          }
          "show" -> {
            val tmdbId = dto.show?.ids?.tmdb ?: return@mapNotNull null
            TraktRatingEntry(
              mediaType = "tv",
              tmdbId = tmdbId,
              title = dto.show.title,
              rating = dto.rating,
              ratedAt = dto.ratedAt,
            )
          }
          else -> null
        }
      }
    }

    internal fun mapRecommendationDtos(
      items: List<TraktMediaObjectDto>,
      mediaType: String,
    ): List<TraktRecommendationEntry> {
      return items.mapNotNull { dto ->
        val tmdbId = dto.ids?.tmdb ?: return@mapNotNull null
        TraktRecommendationEntry(
          mediaType = mediaType,
          tmdbId = tmdbId,
          title = dto.title,
        )
      }
    }
  }
}
