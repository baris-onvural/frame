package app.frame.launcher.domain.rules

/**
 * Live TMDB + TvProvider data layer and curation rules (§11.1, §11.3, §11.5).
 * All thresholds and constants live here as named constants.
 */
object LiveDataRules {
  // Log tag (§11.4 / §11.9 / Live Data Brief: never log API key)
  const val LOG_TAG_LIVE = "FrameLive"
  const val LOG_TAG_SEARCH = "FrameSearch"
  const val LOG_TAG_TMDB = "FrameTmdb"

  // WorkManager & cache files
  const val WORK_NAME_CATALOG_SYNC = "frame_live_catalog_sync"
  const val SYNC_INTERVAL_HOURS = 24L
  const val SYNC_FRESHNESS_MAX_AGE_MS = 23L * 60 * 60 * 1000
  const val FILE_LIVE_CATALOG = "live_catalog.json"
  const val FILE_SEEN_HISTORY = "seen_history.json"
  const val FILE_TV_FRESHNESS = "tv_freshness_state.json"
  const val FILE_TMDB_DETAIL_CACHE = "tmdb_detail_cache.json"
  const val FILE_TMDB_MATCH_CACHE = "tmdb_match_cache.json"
  const val FILE_PERSON_SEARCH_CACHE = "person_search_cache.json"
  const val PERSON_SEARCH_CACHE_VERSION = 2
  const val DETAIL_CACHE_TTL_MS = 7L * 24 * 60 * 60 * 1000
  const val MATCH_CACHE_TTL_MS = 30L * 24 * 60 * 60 * 1000

  // TMDB API & default region/language
  const val TMDB_BASE_URL = "https://api.themoviedb.org/3"
  const val DEFAULT_REGION = "TR"
  const val DEFAULT_LANGUAGE = "tr-TR"
  const val DEFAULT_ENGLISH_LANGUAGE = "en-US"
  const val TMDB_NETWORK_TIMEOUT_MS = 12_000L
  const val TMDB_CONCURRENCY_LIMIT = 4
  /** PrepQueue input pause delay (ms); search typing pause derives from this. */
  const val INPUT_RESUME_DELAY_MS = 1500L

  // TV provider freshness (§11.5) & filtering
  const val TV_FRESHNESS_STALE_DAYS = 7L
  const val TV_FRESHNESS_STALE_MS = TV_FRESHNESS_STALE_DAYS * 24 * 60 * 60 * 1000
  const val TV_DAY1_TOP_RATIO = 0.10
  const val TV_DAY1_MIN_SLICE_COUNT = 1
  const val TV_CHANNEL_HEAD_EXCLUSION_COUNT = 5
  const val WATCH_NEXT_COMPLETE_THRESHOLD = 0.98f
  const val YOUTUBE_APP_ID = "youtube"
  const val TWITCH_APP_ID = "twitch"
  const val KICK_APP_ID = "kick"
  val VIDEO_LIVE_APP_IDS = setOf(YOUTUBE_APP_ID, TWITCH_APP_ID, KICK_APP_ID)
  val NON_CONTENT_EXEMPT_APP_IDS = setOf(YOUTUBE_APP_ID, TWITCH_APP_ID, KICK_APP_ID)

  fun isVideoOrLivePlatform(appId: String?): Boolean =
    appId != null && (appId in VIDEO_LIVE_APP_IDS || appId.startsWith("pkg:com.kick."))

  fun isNonContentExempt(appId: String?): Boolean =
    appId != null && (appId in NON_CONTENT_EXEMPT_APP_IDS || appId.startsWith("pkg:"))

  // Documented token list: English and Turkish non-content row keywords emitted by TV provider apps.
  val NON_CONTENT_TITLE_KEYWORDS = listOf(
    "ayarlar", "settings", "abone", "subscribe", "üyelik", "membership",
    "oturum", "giriş yap", "sign in", "log in", "yükselt", "upgrade",
    "kampanya", "reklam", "promo", "hakkında", "about", "yardım", "help",
  )

  // Curation quotas (§11.3)
  const val NOW_TARGET_COUNT = 20
  const val CHANNEL_TARGET_COUNT = 20
  const val CHANNEL_EAGER_DETAIL_LIMIT = 10
  const val CHANNEL_APP_LIST_MAX = 4
  const val WATCH_NEXT_MAX_IN_NOW = 3
  const val WATCHLIST_MAX_IN_NOW = 2
  const val SUGGESTED_MAX_IN_NOW = 4
  const val TRENDING_MIN_COUNT_IN_NOW = 2
  const val TRENDING_MAX_COUNT_IN_NOW = 3
  const val TRENDING_INTERVAL_ITEMS = 6
  const val MAX_CONSECUTIVE_SEEN_DAYS = 3
  const val SEEN_HISTORY_RETENTION_DAYS = 30
  const val MIN_LOCAL_ORIGIN_SHARE = 0.20
  const val TRAKT_APP_START_INTERVAL_MS = 6L * 60 * 60 * 1000
  const val TRAKT_SHOW_PROGRESS_WINDOW_DAYS = 60L
  const val TRAKT_SHOW_PROGRESS_WINDOW_MS = TRAKT_SHOW_PROGRESS_WINDOW_DAYS * 24 * 60 * 60 * 1000
  const val TRAKT_RECOMMENDATIONS_LIMIT = 50
  const val FILE_TRAKT_CACHE = "trakt_cache.json"
  const val NEW_MOVIE_DIGITAL_WINDOW_DAYS = 60L
  const val NEW_MOVIE_PRIMARY_WINDOW_DAYS = 90L
  const val NEW_SERIES_WINDOW_DAYS = 60L
  const val NEW_SEASON_MAX_UNWATCHED_SEASONS = 3
  const val POPULAR_RECENT_YEARS = 3L
  const val NOW_BALANCE_MIN_SHARE = 0.40
  const val NOW_BALANCE_MAX_SHARE = 0.60
  const val THIN_POOL_THRESHOLD = 20
  const val DISCOVER_PAGES_PER_POOL = 2
  const val DETAILS_CANDIDATES_PER_PLATFORM = 10
  const val PREWARM_NOW_BACKDROP_COUNT = 6

  // Genres & quality thresholds (§11.3, §11.1)
  const val GENRE_FAMILY = 10751
  const val GENRE_KIDS = 10762
  const val GENRE_NEWS = 10763
  const val GENRE_REALITY = 10764
  const val GENRE_TALK = 10767
  val EXCLUDED_GENRES_NOW = setOf(GENRE_FAMILY, GENRE_KIDS, GENRE_NEWS, GENRE_REALITY, GENRE_TALK)
  val EXCLUDED_GENRES_NEW = setOf(GENRE_FAMILY, GENRE_KIDS, GENRE_NEWS, GENRE_REALITY, GENRE_TALK)
  val EXCLUDED_GENRES_SERIES_NOISE = setOf(GENRE_NEWS, GENRE_REALITY, GENRE_TALK)
  const val DISCOVER_MONETIZATION_PRIMARY = "flatrate"
  const val DISCOVER_MONETIZATION_FREE = "free|ads"
  const val DISCOVER_MONETIZATION_ALL = "flatrate|free|ads"
  const val PERSON_TV_CANDIDATE_CAP = 20
  const val PERSON_TV_PROVIDER_CONCURRENCY = 6
  const val PERSON_MAX_EPISODE_GUEST_COUNT = 2
  const val PERSON_DETAIL_PREFETCH_AHEAD = 5
  const val BACKDROP_MIN_ASPECT_RATIO = 1.7
  const val CLEARLOGO_MIN_ASPECT_RATIO = 1.05
  const val TMDB_MATCH_MIN_SCORE = 0.62

  // Turkish-locale genre TDK normalization table (§11.1), applied only when content language is "tr".
  val GENRE_TDK_REPLACEMENTS: List<Pair<String, String>> = listOf(
    "Bilim-Kurgu" to "Bilim Kurgu",
    "Fantazi" to "Fantastik",
    "&" to " ve ",
  )
  private val MULTI_SPACE_REGEX = Regex("\\s+")

  fun normalizeGenreName(raw: String, language: String = DEFAULT_LANGUAGE): String {
    var result = raw.trim()
    if (result.isEmpty()) return ""
    val primaryLang = language.substringBefore('-').substringBefore('_')
    if (primaryLang.equals("tr", ignoreCase = true)) {
      for ((from, to) in GENRE_TDK_REPLACEMENTS) {
        result = result.replace(from, to, ignoreCase = true)
      }
    }
    return MULTI_SPACE_REGEX.replace(result, " ").trim()
  }

  // Canonical internal item kinds
  const val KIND_MOVIE = "movie"
  const val KIND_SERIES = "series"
  const val KIND_PERSON = "person"
  const val KIND_LIVE = "live"
  const val KIND_VIDEO = "video"
  const val KIND_TRAILER = "trailer"

  // Canonical internal app roles
  const val ROLE_AGGREGATOR = "aggregator"
  const val ROLE_CHANNEL = "channel"
  const val ROLE_APP = "app"

  // Canonical internal homeReason keys (§8.3, §11.3)
  const val REASON_WATCH_NEXT = "continue"
  const val REASON_WATCHLIST = "watchlist"
  const val REASON_SUGGESTED = "suggested"
  const val REASON_NEW = "new"
  const val REASON_NEW_SEASON = "new_season"
  const val REASON_TRENDING = "trending"
  const val REASON_PICK = "pick"
  const val REASON_LOCAL = "local"
  const val REASON_LIVE = "live"
  const val REASON_UPCOMING = "upcoming"
  const val REASON_FEATURED = "featured"
  const val REASON_POPULAR = "popular"
  const val REASON_FREE = "free"

  // Canonical internal sync error token
  const val ERROR_SYNC_KEEPING_CACHE = "sync_failed_keeping_cache"

  // Legacy Turkish persisted tokens mapped on read for backwards compatibility.
  private const val LEGACY_KIND_LIVE = "canl\u0131"
  private const val LEGACY_ROLE_AGGREGATOR = "toplay\u0131c\u0131"
  private const val LEGACY_REASON_WATCH_NEXT = "kald\u0131\u011f\u0131n yerden"
  private const val LEGACY_REASON_PICK = "\u00f6neri"
  private const val LEGACY_REASON_LIVE = "\u015fu an canl\u0131"
  private const val LEGACY_REASON_UPCOMING = "yak\u0131nda"

  fun normalizeKind(raw: String): String = when (raw.trim().lowercase()) {
    KIND_MOVIE, "film" -> KIND_MOVIE
    KIND_SERIES, "dizi" -> KIND_SERIES
    KIND_LIVE, LEGACY_KIND_LIVE -> KIND_LIVE
    KIND_VIDEO -> KIND_VIDEO
    KIND_TRAILER, "fragman" -> KIND_TRAILER
    else -> raw.trim()
  }

  fun normalizeRole(raw: String): String = when (raw.trim().lowercase()) {
    ROLE_AGGREGATOR, LEGACY_ROLE_AGGREGATOR -> ROLE_AGGREGATOR
    ROLE_CHANNEL, "kanal" -> ROLE_CHANNEL
    ROLE_APP, "uygulama" -> ROLE_APP
    else -> raw.trim()
  }

  fun normalizeReason(raw: String?): String? = when (raw?.trim()?.lowercase()) {
    null, "" -> null
    REASON_WATCH_NEXT, LEGACY_REASON_WATCH_NEXT -> REASON_WATCH_NEXT
    REASON_WATCHLIST, "on your watchlist", "izleme listende" -> REASON_WATCHLIST
    REASON_SUGGESTED -> REASON_SUGGESTED
    REASON_NEW, "yeni" -> REASON_NEW
    REASON_NEW_SEASON, "new season", "yeni sezon" -> REASON_NEW_SEASON
    REASON_TRENDING, "trend" -> REASON_TRENDING
    REASON_PICK, LEGACY_REASON_PICK -> REASON_PICK
    REASON_LOCAL, "yerli" -> REASON_LOCAL
    REASON_LIVE, LEGACY_REASON_LIVE -> REASON_LIVE
    REASON_UPCOMING, LEGACY_REASON_UPCOMING -> REASON_UPCOMING
    REASON_FEATURED, "\u00f6ne \u00e7\u0131kan" -> REASON_FEATURED
    REASON_POPULAR, "pop\u00fcler" -> REASON_POPULAR
    REASON_FREE, "\u00fccretsiz" -> REASON_FREE
    else -> raw.trim()
  }
}
