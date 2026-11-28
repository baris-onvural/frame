package app.frame.launcher.data.trakt

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class TraktDeviceCodeRequest(
  @SerialName("client_id") val clientId: String,
)

@Serializable
data class TraktDeviceCodeResponse(
  @SerialName("device_code") val deviceCode: String,
  @SerialName("user_code") val userCode: String,
  @SerialName("verification_url") val verificationUrl: String,
  @SerialName("expires_in") val expiresIn: Int,
  val interval: Int,
)

@Serializable
data class TraktDeviceTokenRequest(
  val code: String,
  @SerialName("client_id") val clientId: String,
  @SerialName("client_secret") val clientSecret: String? = null,
)

@Serializable
data class TraktRefreshTokenRequest(
  @SerialName("refresh_token") val refreshToken: String,
  @SerialName("client_id") val clientId: String,
  @SerialName("client_secret") val clientSecret: String? = null,
  @SerialName("redirect_uri") val redirectUri: String = "urn:ietf:wg:oauth:2.0:oob",
  @SerialName("grant_type") val grantType: String = "refresh_token",
)

@Serializable
data class TraktTokenResponse(
  @SerialName("access_token") val accessToken: String,
  @SerialName("token_type") val tokenType: String = "Bearer",
  @SerialName("expires_in") val expiresIn: Long = 0L,
  @SerialName("refresh_token") val refreshToken: String = "",
  val scope: String = "public",
  @SerialName("created_at") val createdAt: Long = 0L,
) {
  val expiresAtEpochSec: Long
    get() = (if (createdAt > 0L) createdAt else System.currentTimeMillis() / 1000L) + expiresIn
}

@Serializable
data class TraktUserIdsDto(
  val slug: String? = null,
)

@Serializable
data class TraktUserDto(
  val username: String? = null,
  val ids: TraktUserIdsDto? = null,
)

@Serializable
data class TraktUserSettingsResponse(
  val user: TraktUserDto? = null,
)

@Serializable
data class TraktMediaIdsDto(
  val trakt: Int? = null,
  val tmdb: Int? = null,
  val imdb: String? = null,
  val slug: String? = null,
)

@Serializable
data class TraktMediaObjectDto(
  val title: String? = null,
  val year: Int? = null,
  val ids: TraktMediaIdsDto? = null,
)

@Serializable
data class TraktEpisodeDto(
  val season: Int = 0,
  val number: Int = 0,
  val title: String? = null,
)

@Serializable
data class TraktActivitySectionDto(
  @SerialName("watched_at") val watchedAt: String? = null,
  @SerialName("collected_at") val collectedAt: String? = null,
  @SerialName("rated_at") val ratedAt: String? = null,
  @SerialName("watchlisted_at") val watchlistedAt: String? = null,
  @SerialName("recommendations_at") val recommendationsAt: String? = null,
  @SerialName("paused_at") val pausedAt: String? = null,
  @SerialName("hidden_at") val hiddenAt: String? = null,
  @SerialName("updated_at") val updatedAt: String? = null,
)

@Serializable
data class TraktLastActivitiesResponse(
  val all: String? = null,
  val movies: TraktActivitySectionDto? = null,
  val episodes: TraktActivitySectionDto? = null,
  val shows: TraktActivitySectionDto? = null,
  val seasons: TraktActivitySectionDto? = null,
  val watchlist: TraktActivitySectionDto? = null,
  val recommendations: TraktActivitySectionDto? = null,
)

@Serializable
data class TraktWatchlistItemDto(
  val rank: Int = 0,
  @SerialName("listed_at") val listedAt: String? = null,
  val type: String = "",
  val movie: TraktMediaObjectDto? = null,
  val show: TraktMediaObjectDto? = null,
)

@Serializable
data class TraktPlaybackItemDto(
  val progress: Double = 0.0,
  @SerialName("paused_at") val pausedAt: String? = null,
  val type: String = "",
  val episode: TraktEpisodeDto? = null,
  val movie: TraktMediaObjectDto? = null,
  val show: TraktMediaObjectDto? = null,
)

@Serializable
data class TraktWatchedMovieDto(
  val plays: Int = 0,
  @SerialName("last_watched_at") val lastWatchedAt: String? = null,
  val movie: TraktMediaObjectDto? = null,
)

@Serializable
data class TraktWatchedShowDto(
  val plays: Int = 0,
  @SerialName("last_watched_at") val lastWatchedAt: String? = null,
  val show: TraktMediaObjectDto? = null,
)

@Serializable
data class TraktShowProgressResponse(
  val aired: Int = 0,
  val completed: Int = 0,
  @SerialName("last_watched_at") val lastWatchedAt: String? = null,
  @SerialName("next_episode") val nextEpisode: TraktEpisodeDto? = null,
)

@Serializable
data class TraktRatingItemDto(
  @SerialName("rated_at") val ratedAt: String? = null,
  val rating: Int = 0,
  val type: String = "",
  val movie: TraktMediaObjectDto? = null,
  val show: TraktMediaObjectDto? = null,
)

@Serializable
data class TraktWatchlistEntry(
  val mediaType: String,
  val tmdbId: Int,
  val title: String? = null,
  val listedAt: String? = null,
)

@Serializable
data class TraktPlaybackEntry(
  val mediaType: String,
  val tmdbId: Int,
  val title: String? = null,
  val progressPercent: Double,
  val pausedAt: String? = null,
  val season: Int? = null,
  val episode: Int? = null,
)

@Serializable
data class TraktWatchedMovieEntry(
  val tmdbId: Int,
  val title: String? = null,
  val lastWatchedAt: String? = null,
)

@Serializable
data class TraktWatchedShowEntry(
  val traktId: Int,
  val tmdbId: Int,
  val title: String? = null,
  val lastWatchedAt: String? = null,
)

@Serializable
data class TraktShowProgressEntry(
  val traktId: Int,
  val tmdbId: Int,
  val aired: Int,
  val completed: Int,
  val lastWatchedAt: String? = null,
  val nextSeason: Int? = null,
  val nextEpisode: Int? = null,
  val nextEpisodeTitle: String? = null,
)

@Serializable
data class TraktRatingEntry(
  val mediaType: String,
  val tmdbId: Int,
  val title: String? = null,
  val rating: Int,
  val ratedAt: String? = null,
)

@Serializable
data class TraktRecommendationEntry(
  val mediaType: String,
  val tmdbId: Int,
  val title: String? = null,
)

@Serializable
data class TraktUserData(
  val connected: Boolean = false,
  val watchlist: List<TraktWatchlistEntry> = emptyList(),
  val playback: List<TraktPlaybackEntry> = emptyList(),
  val watchedMovies: List<TraktWatchedMovieEntry> = emptyList(),
  val watchedShows: List<TraktWatchedShowEntry> = emptyList(),
  val showProgress: Map<Int, TraktShowProgressEntry> = emptyMap(),
  val ratings: List<TraktRatingEntry> = emptyList(),
  val recommendations: List<TraktRecommendationEntry> = emptyList(),
)

sealed interface TraktFetchResult<out T> {
  data class Success<T>(val value: T) : TraktFetchResult<T>
  data class RateLimited(val retryAfterSec: Long) : TraktFetchResult<Nothing>
  data object Unauthorized : TraktFetchResult<Nothing>
  data object Error : TraktFetchResult<Nothing>
}

sealed interface TraktTokenPollResult {
  data class Authorized(val token: TraktTokenResponse) : TraktTokenPollResult
  data object Pending : TraktTokenPollResult
  data object SlowDown : TraktTokenPollResult
  data object ExpiredOrDenied : TraktTokenPollResult
  data object TransientError : TraktTokenPollResult
}

sealed interface TraktRefreshResult {
  data class Refreshed(val token: TraktTokenResponse) : TraktRefreshResult
  data object InvalidGrant : TraktRefreshResult
  data object TransientError : TraktRefreshResult
}

@Serializable
data class TraktSyncEpisodeRef(
  val number: Int,
  @SerialName("watched_at") val watchedAt: String? = null,
)

@Serializable
data class TraktSyncSeasonRef(
  val number: Int,
  val episodes: List<TraktSyncEpisodeRef>,
)

@Serializable
data class TraktSyncMovieItem(
  val ids: TraktMediaIdsDto,
  @SerialName("watched_at") val watchedAt: String? = null,
)

@Serializable
data class TraktSyncShowItem(
  val ids: TraktMediaIdsDto,
  @SerialName("watched_at") val watchedAt: String? = null,
  val seasons: List<TraktSyncSeasonRef>? = null,
)

@Serializable
data class TraktSyncRequest(
  val movies: List<TraktSyncMovieItem>? = null,
  val shows: List<TraktSyncShowItem>? = null,
)

sealed interface TraktWriteResult {
  data object Success : TraktWriteResult
  data object Unauthorized : TraktWriteResult
  data class RateLimited(val retryAfterSec: Long) : TraktWriteResult
  data object Error : TraktWriteResult
}
