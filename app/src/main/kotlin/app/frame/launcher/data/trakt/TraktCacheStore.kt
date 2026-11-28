package app.frame.launcher.data.trakt

import app.frame.launcher.domain.rules.LiveDataRules
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.time.Instant

@Serializable
data class TraktCacheSnapshot(
  val lastCheckedAtMs: Long = 0L,
  val rateLimitedUntilMs: Long = 0L,
  val watchlistStamp: String? = null,
  val playbackStamp: String? = null,
  val watchedMoviesStamp: String? = null,
  val watchedShowsStamp: String? = null,
  val ratingsStamp: String? = null,
  val recommendationsStamp: String? = null,
  val watchlist: List<TraktWatchlistEntry> = emptyList(),
  val playback: List<TraktPlaybackEntry> = emptyList(),
  val watchedMovies: List<TraktWatchedMovieEntry> = emptyList(),
  val watchedShows: List<TraktWatchedShowEntry> = emptyList(),
  val showProgress: Map<Int, TraktShowProgressEntry> = emptyMap(),
  val ratings: List<TraktRatingEntry> = emptyList(),
  val recommendations: List<TraktRecommendationEntry> = emptyList(),
) {
  fun toUserData(connected: Boolean): TraktUserData = TraktUserData(
    connected = connected,
    watchlist = watchlist,
    playback = playback,
    watchedMovies = watchedMovies,
    watchedShows = watchedShows,
    showProgress = showProgress,
    ratings = ratings,
    recommendations = recommendations,
  )
}

data class TraktSyncOutcome(
  val userData: TraktUserData,
  val changed: Boolean,
  val unauthorized: Boolean = false,
)

/**
 * Disk-backed Trakt read cache (`trakt_cache.json` in the catalog cache folder) with
 * activity-timestamp diffing, 6h app-start budget, and HTTP 429 cooldown respect.
 */
class TraktCacheStore(
  private val filesDir: File,
  private val traktClient: TraktClient,
) {
  private val json = Json {
    ignoreUnknownKeys = true
    prettyPrint = false
  }
  private val cacheFile = File(filesDir, LiveDataRules.FILE_TRAKT_CACHE)

  fun readSnapshot(): TraktCacheSnapshot {
    if (!cacheFile.isFile) return TraktCacheSnapshot()
    return runCatching {
      json.decodeFromString<TraktCacheSnapshot>(cacheFile.readText(Charsets.UTF_8))
    }.getOrDefault(TraktCacheSnapshot())
  }

  fun clear() {
    runCatching {
      if (cacheFile.exists()) cacheFile.delete()
    }
  }

  fun updateSnapshot(transform: (TraktCacheSnapshot) -> TraktCacheSnapshot): TraktCacheSnapshot {
    val updated = transform(readSnapshot())
    writeSnapshot(updated)
    return updated
  }

  fun restoreSnapshot(snapshot: TraktCacheSnapshot) {
    writeSnapshot(snapshot)
  }

  fun setWatchlisted(
    mediaType: String,
    tmdbId: Int,
    title: String?,
    watchlisted: Boolean,
    nowIso: String,
  ): TraktCacheSnapshot = updateSnapshot { snap ->
    val normType = if (mediaType.equals("tv", ignoreCase = true) || mediaType.equals("series", ignoreCase = true)) {
      "tv"
    } else {
      "movie"
    }
    val filtered = snap.watchlist.filterNot { it.mediaType == normType && it.tmdbId == tmdbId }
    val next = if (watchlisted) {
      filtered + TraktWatchlistEntry(mediaType = normType, tmdbId = tmdbId, title = title, listedAt = nowIso)
    } else {
      filtered
    }
    snap.copy(watchlist = next)
  }

  fun setMovieWatched(
    tmdbId: Int,
    title: String?,
    nowIso: String,
  ): TraktCacheSnapshot = updateSnapshot { snap ->
    val watched = snap.watchedMovies.filterNot { it.tmdbId == tmdbId } +
      TraktWatchedMovieEntry(tmdbId = tmdbId, title = title, lastWatchedAt = nowIso)
    val wl = snap.watchlist.filterNot { it.mediaType == "movie" && it.tmdbId == tmdbId }
    val pb = snap.playback.filterNot { it.mediaType == "movie" && it.tmdbId == tmdbId }
    snap.copy(watchedMovies = watched, watchlist = wl, playback = pb)
  }

  fun setShowWholeWatched(
    tmdbId: Int,
    title: String?,
    nowIso: String,
  ): TraktCacheSnapshot = updateSnapshot { snap ->
    val existingTraktId = snap.watchedShows.firstOrNull { it.tmdbId == tmdbId }?.traktId
      ?: snap.showProgress[tmdbId]?.traktId
      ?: 0
    val shows = snap.watchedShows.filterNot { it.tmdbId == tmdbId } +
      TraktWatchedShowEntry(traktId = existingTraktId, tmdbId = tmdbId, title = title, lastWatchedAt = nowIso)
    val wl = snap.watchlist.filterNot { it.mediaType == "tv" && it.tmdbId == tmdbId }
    val pb = snap.playback.filterNot { it.mediaType == "tv" && it.tmdbId == tmdbId }
    val prog = snap.showProgress - tmdbId
    snap.copy(watchedShows = shows, watchlist = wl, playback = pb, showProgress = prog)
  }

  fun setEpisodeWatched(
    tmdbId: Int,
    nextSeason: Int,
    nextEpisode: Int,
    nowIso: String,
  ): TraktCacheSnapshot = updateSnapshot { snap ->
    val prev = snap.showProgress[tmdbId]
    val nextEntry = (prev ?: TraktShowProgressEntry(
      traktId = snap.watchedShows.firstOrNull { it.tmdbId == tmdbId }?.traktId ?: 0,
      tmdbId = tmdbId,
      aired = 0,
      completed = 0,
    )).copy(
      completed = (prev?.completed ?: 0) + 1,
      lastWatchedAt = nowIso,
      nextSeason = nextSeason,
      nextEpisode = nextEpisode,
    )
    snap.copy(showProgress = snap.showProgress + (tmdbId to nextEntry))
  }

  fun isDueForAppStartCheck(nowMs: Long): Boolean {
    val snap = readSnapshot()
    if (nowMs < snap.rateLimitedUntilMs) return false
    return snap.lastCheckedAtMs <= 0L ||
      (nowMs - snap.lastCheckedAtMs >= LiveDataRules.TRAKT_APP_START_INTERVAL_MS)
  }

  suspend fun sync(
    accessToken: String,
    nowMs: Long,
    force: Boolean,
  ): TraktSyncOutcome {
    val snap = readSnapshot()
    if (!traktClient.isConfigured || accessToken.isBlank()) {
      return TraktSyncOutcome(snap.toUserData(connected = false), changed = false)
    }
    if (nowMs < snap.rateLimitedUntilMs) {
      return TraktSyncOutcome(snap.toUserData(connected = true), changed = false)
    }
    if (!force && snap.lastCheckedAtMs > 0L &&
      nowMs - snap.lastCheckedAtMs < LiveDataRules.TRAKT_APP_START_INTERVAL_MS
    ) {
      return TraktSyncOutcome(snap.toUserData(connected = true), changed = false)
    }

    val actResult = traktClient.fetchLastActivities(accessToken)
    when (actResult) {
      is TraktFetchResult.RateLimited -> {
        val updated = snap.copy(rateLimitedUntilMs = nowMs + actResult.retryAfterSec * 1000L)
        writeSnapshot(updated)
        return TraktSyncOutcome(updated.toUserData(connected = true), changed = false)
      }
      TraktFetchResult.Unauthorized -> {
        return TraktSyncOutcome(snap.toUserData(connected = true), changed = false, unauthorized = true)
      }
      TraktFetchResult.Error -> {
        return TraktSyncOutcome(snap.toUserData(connected = true), changed = false)
      }
      is TraktFetchResult.Success -> Unit
    }

    val act = actResult.value
    val wlStamp = "${act.watchlist?.updatedAt.orEmpty()}|${act.movies?.watchlistedAt.orEmpty()}|${act.shows?.watchlistedAt.orEmpty()}"
    val pbStamp = "${act.movies?.pausedAt.orEmpty()}|${act.episodes?.pausedAt.orEmpty()}"
    val wmStamp = "${act.movies?.watchedAt.orEmpty()}|${act.movies?.hiddenAt.orEmpty()}"
    val wsStamp = "${act.episodes?.watchedAt.orEmpty()}|${act.shows?.hiddenAt.orEmpty()}"
    val rtStamp = "${act.movies?.ratedAt.orEmpty()}|${act.shows?.ratedAt.orEmpty()}"
    val rcStamp = "${act.recommendations?.updatedAt.orEmpty()}|${act.movies?.recommendationsAt.orEmpty()}|${act.shows?.recommendationsAt.orEmpty()}|$wmStamp|$wsStamp|$rtStamp|$wlStamp"

    var updated = snap.copy(lastCheckedAtMs = nowMs, rateLimitedUntilMs = 0L)
    var changed = false

    suspend fun <T> handleAbort(res: TraktFetchResult<T>): Boolean {
      return when (res) {
        is TraktFetchResult.RateLimited -> {
          updated = updated.copy(rateLimitedUntilMs = nowMs + res.retryAfterSec * 1000L)
          writeSnapshot(updated)
          true
        }
        TraktFetchResult.Unauthorized -> {
          writeSnapshot(updated)
          true
        }
        else -> false
      }
    }

    if (snap.watchlistStamp != wlStamp) {
      when (val res = traktClient.fetchWatchlistResult(accessToken)) {
        is TraktFetchResult.Success -> {
          updated = updated.copy(watchlist = res.value, watchlistStamp = wlStamp)
          changed = true
        }
        else -> if (handleAbort(res)) {
          return TraktSyncOutcome(
            updated.toUserData(connected = true),
            changed = changed,
            unauthorized = res is TraktFetchResult.Unauthorized,
          )
        }
      }
    }

    if (snap.playbackStamp != pbStamp) {
      when (val res = traktClient.fetchPlaybackProgress(accessToken)) {
        is TraktFetchResult.Success -> {
          updated = updated.copy(playback = res.value, playbackStamp = pbStamp)
          changed = true
        }
        else -> if (handleAbort(res)) {
          return TraktSyncOutcome(
            updated.toUserData(connected = true),
            changed = changed,
            unauthorized = res is TraktFetchResult.Unauthorized,
          )
        }
      }
    }

    if (snap.watchedMoviesStamp != wmStamp) {
      when (val res = traktClient.fetchWatchedMovies(accessToken)) {
        is TraktFetchResult.Success -> {
          updated = updated.copy(watchedMovies = res.value, watchedMoviesStamp = wmStamp)
          changed = true
        }
        else -> if (handleAbort(res)) {
          return TraktSyncOutcome(
            updated.toUserData(connected = true),
            changed = changed,
            unauthorized = res is TraktFetchResult.Unauthorized,
          )
        }
      }
    }

    if (snap.watchedShowsStamp != wsStamp) {
      when (val res = traktClient.fetchWatchedShows(accessToken)) {
        is TraktFetchResult.Success -> {
          val shows = res.value
          val cutoffMs = nowMs - LiveDataRules.TRAKT_SHOW_PROGRESS_WINDOW_MS
          val recentShows = shows.filter { show ->
            val ts = parseIsoEpochMs(show.lastWatchedAt)
            ts != null && ts >= cutoffMs
          }
          val nextProgress = linkedMapOf<Int, TraktShowProgressEntry>()
          var allShowProgressOk = true
          for (show in recentShows) {
            val existing = snap.showProgress[show.tmdbId]
            if (existing != null &&
              !show.lastWatchedAt.isNullOrBlank() &&
              existing.lastWatchedAt == show.lastWatchedAt
            ) {
              nextProgress[show.tmdbId] = existing
              continue
            }
            when (val progRes = traktClient.fetchShowProgress(accessToken, show.traktId, show.tmdbId)) {
              is TraktFetchResult.Success -> {
                nextProgress[show.tmdbId] = progRes.value
              }
              is TraktFetchResult.RateLimited -> {
                if (existing != null) nextProgress[show.tmdbId] = existing
                updated = updated.copy(
                  watchedShows = shows,
                  showProgress = nextProgress,
                  rateLimitedUntilMs = nowMs + progRes.retryAfterSec * 1000L,
                )
                writeSnapshot(updated)
                return TraktSyncOutcome(updated.toUserData(connected = true), changed = true)
              }
              TraktFetchResult.Unauthorized -> {
                writeSnapshot(updated)
                return TraktSyncOutcome(updated.toUserData(connected = true), changed = changed, unauthorized = true)
              }
              TraktFetchResult.Error -> {
                allShowProgressOk = false
                if (existing != null) nextProgress[show.tmdbId] = existing
              }
            }
          }
          updated = updated.copy(
            watchedShows = shows,
            showProgress = nextProgress,
            watchedShowsStamp = if (allShowProgressOk) wsStamp else snap.watchedShowsStamp,
          )
          changed = true
        }
        else -> if (handleAbort(res)) {
          return TraktSyncOutcome(
            updated.toUserData(connected = true),
            changed = changed,
            unauthorized = res is TraktFetchResult.Unauthorized,
          )
        }
      }
    }

    if (snap.ratingsStamp != rtStamp) {
      when (val res = traktClient.fetchRatings(accessToken)) {
        is TraktFetchResult.Success -> {
          updated = updated.copy(ratings = res.value, ratingsStamp = rtStamp)
          changed = true
        }
        else -> if (handleAbort(res)) {
          return TraktSyncOutcome(
            updated.toUserData(connected = true),
            changed = changed,
            unauthorized = res is TraktFetchResult.Unauthorized,
          )
        }
      }
    }

    if (snap.recommendationsStamp != rcStamp) {
      val moviesRes = traktClient.fetchRecommendations(accessToken, "movies")
      if (moviesRes !is TraktFetchResult.Success) {
        if (handleAbort(moviesRes)) {
          return TraktSyncOutcome(
            updated.toUserData(connected = true),
            changed = changed,
            unauthorized = moviesRes is TraktFetchResult.Unauthorized,
          )
        }
      } else {
        val showsRes = traktClient.fetchRecommendations(accessToken, "shows")
        if (showsRes !is TraktFetchResult.Success) {
          if (handleAbort(showsRes)) {
            return TraktSyncOutcome(
              updated.toUserData(connected = true),
              changed = changed,
              unauthorized = showsRes is TraktFetchResult.Unauthorized,
            )
          }
        } else {
          val interleaved = interleaveRecommendations(moviesRes.value, showsRes.value)
          updated = updated.copy(
            recommendations = interleaved,
            recommendationsStamp = rcStamp,
          )
          changed = true
        }
      }
    }

    writeSnapshot(updated)
    return TraktSyncOutcome(updated.toUserData(connected = true), changed = changed)
  }

  private fun writeSnapshot(snapshot: TraktCacheSnapshot) {
    runCatching {
      filesDir.mkdirs()
      val tmp = File(filesDir, "${cacheFile.name}.tmp")
      tmp.writeText(json.encodeToString(snapshot), Charsets.UTF_8)
      if (!tmp.renameTo(cacheFile)) {
        cacheFile.writeText(tmp.readText(Charsets.UTF_8), Charsets.UTF_8)
        tmp.delete()
      }
    }
  }

  companion object {
    internal fun parseIsoEpochMs(raw: String?): Long? {
      if (raw.isNullOrBlank()) return null
      return runCatching { Instant.parse(raw.trim()).toEpochMilli() }.getOrNull()
    }

    internal fun interleaveRecommendations(
      movies: List<TraktRecommendationEntry>,
      shows: List<TraktRecommendationEntry>,
    ): List<TraktRecommendationEntry> {
      val maxLen = maxOf(movies.size, shows.size)
      val out = ArrayList<TraktRecommendationEntry>(movies.size + shows.size)
      val seen = HashSet<String>()
      for (i in 0 until maxLen) {
        if (i < movies.size) {
          val m = movies[i]
          if (seen.add("${m.mediaType}:${m.tmdbId}")) out += m
        }
        if (i < shows.size) {
          val s = shows[i]
          if (seen.add("${s.mediaType}:${s.tmdbId}")) out += s
        }
      }
      return out
    }
  }
}
