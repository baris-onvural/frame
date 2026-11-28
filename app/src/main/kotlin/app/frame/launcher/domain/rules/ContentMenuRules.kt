package app.frame.launcher.domain.rules

import android.content.res.Resources
import app.frame.launcher.R
import app.frame.launcher.data.model.MediaItem

enum class ContentMenuAction {
  TRAILER,
  WATCHLIST_ADD,
  WATCHLIST_REMOVE,
  MARK_WATCHED,
  EPISODE_WATCHED,
  WHOLE_SERIES_WATCHED,
  CAST_CREW,
}

data class ContentMenuOption(
  val action: ContentMenuAction,
  val label: String,
)

data class ContentMenuLabels(
  val trailer: String,
  val watchlistAdd: String,
  val watchlistRemove: String,
  val markWatched: String,
  val episodeWatched: (season: Int, episode: Int) -> String,
  val wholeSeriesWatched: String,
  val castAndCrew: String,
)

/**
 * §8.14 Content menu options and visibility:
 * - Trailer: shown when a trailer exists; always the LAST option (the first option takes focus)
 * - Watchlist add/remove: shown when Trakt is connected (and item has TMDB id)
 * - Series: `S%d · E%d watched` + `I watched the whole series` (when Trakt connected)
 * - Film: `Mark as watched` (when Trakt connected)
 * - Cast and crew: shown when credits exist
 */
object ContentMenuRules {

  fun isFilmOrSeries(item: MediaItem?): Boolean {
    if (item == null) return false
    val norm = LiveDataRules.normalizeKind(item.kind)
    return norm == LiveDataRules.KIND_MOVIE || norm == LiveDataRules.KIND_SERIES
  }

  fun labelsFromResources(resources: Resources): ContentMenuLabels = ContentMenuLabels(
    trailer = resources.getString(R.string.menu_trailer),
    watchlistAdd = resources.getString(R.string.menu_watchlist_add),
    watchlistRemove = resources.getString(R.string.menu_watchlist_remove),
    markWatched = resources.getString(R.string.menu_mark_watched),
    episodeWatched = { s, e -> resources.getString(R.string.menu_episode_watched, s, e) },
    wholeSeriesWatched = resources.getString(R.string.menu_whole_series_watched),
    castAndCrew = resources.getString(R.string.menu_cast_crew),
  )

  fun buildOptions(
    item: MediaItem,
    traktConnected: Boolean,
    isWatchlisted: Boolean,
    nextSeason: Int,
    nextEpisode: Int,
    labels: ContentMenuLabels,
  ): List<ContentMenuOption> {
    if (!isFilmOrSeries(item)) return emptyList()
    val normKind = LiveDataRules.normalizeKind(item.kind)
    val isSeries = normKind == LiveDataRules.KIND_SERIES
    val hasCredits = item.directors.isNotEmpty() || item.cast.isNotEmpty()
    val canUseTrakt = traktConnected && item.tmdbId != null

    return buildList {
      if (canUseTrakt) {
        if (isWatchlisted) {
          add(ContentMenuOption(ContentMenuAction.WATCHLIST_REMOVE, labels.watchlistRemove))
        } else {
          add(ContentMenuOption(ContentMenuAction.WATCHLIST_ADD, labels.watchlistAdd))
        }
        if (isSeries) {
          add(
            ContentMenuOption(
              ContentMenuAction.EPISODE_WATCHED,
              labels.episodeWatched(nextSeason.coerceAtLeast(1), nextEpisode.coerceAtLeast(1)),
            ),
          )
          add(ContentMenuOption(ContentMenuAction.WHOLE_SERIES_WATCHED, labels.wholeSeriesWatched))
        } else {
          add(ContentMenuOption(ContentMenuAction.MARK_WATCHED, labels.markWatched))
        }
      }
      if (hasCredits) {
        add(ContentMenuOption(ContentMenuAction.CAST_CREW, labels.castAndCrew))
      }
      if (!item.trailerKey.isNullOrBlank()) {
        add(ContentMenuOption(ContentMenuAction.TRAILER, labels.trailer))
      }
    }
  }
}
