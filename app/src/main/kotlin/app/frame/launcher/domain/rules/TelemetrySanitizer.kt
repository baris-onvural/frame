package app.frame.launcher.domain.rules

import java.util.Locale

/**
 * Strict allowlist + denylist sanitizer for telemetry events, Crashlytics custom keys, and
 * performance traces so titles, TMDB ids, search/voice text, Watch Next / channel records,
 * Trakt history, account ids, or precise location can never slip into any report.
 */
object TelemetrySanitizer {

  const val MAX_PARAM_STRING_LENGTH = 100

  val ALLOWED_SCREEN_NAMES: Set<String> = setOf(
    "home",
    "dock",
    "channel",
    "search",
    "drawer",
    "settings",
    "cinema",
    "screensaver",
  )

  const val SCREEN_VIEW_EVENT = "frame_screen_view"

  val ALLOWED_EVENTS: Map<String, Set<String>> = mapOf(
    SCREEN_VIEW_EVENT to setOf("screen_name", "screen_class"),
    "trailer_opened" to emptySet(),
    "cast_panel_opened" to emptySet(),
    "search_performed" to emptySet(),
    "voice_search_performed" to emptySet(),
    "app_launched" to setOf("platform_id"),
    "setup_completed" to setOf("platform_ids", "ui_language", "trakt_connected"),
    "setup_platforms_updated" to setOf("platform_ids"),
    "setup_languages_updated" to setOf("ui_language"),
    "setup_trakt_updated" to setOf("trakt_connected"),
    "tmdb_requests_daily" to setOf(
      "search",
      "discover",
      "details",
      "images",
      "watch_providers",
      "people",
      "other",
      "total",
    ),
    "process_exit" to setOf("reason", "pss_mb_bucket", "in_background"),
  )

  /** Exit reasons that represent real app/system failures and warrant a Crashlytics non-fatal. */
  val PROBLEM_EXIT_REASONS: Set<String> = setOf(
    "CRASH",
    "CRASH_NATIVE",
    "ANR",
    "LOW_MEMORY",
    "SIGNALED",
    "INITIALIZATION_FAILURE",
    "EXCESSIVE_RESOURCE_USAGE",
  )

  fun isProblemExitReason(reasonName: String): Boolean = reasonName in PROBLEM_EXIT_REASONS

  fun crashlyticsExitIssueTitle(reasonName: String): String = "ProcessExit_$reasonName"

  fun pssMbBucket(pssKb: Long): String {
    if (pssKb <= 0L) return "unknown"
    val mb = pssKb / 1024L
    return when {
      mb < 64L -> "<64"
      mb < 128L -> "64-127"
      mb < 256L -> "128-255"
      mb < 512L -> "256-511"
      else -> "512+"
    }
  }

  val ALLOWED_CRASHLYTICS_KEYS: Set<String> = setOf(
    "ui_language",
    "region",
    "device_model",
    "android_version",
    "ram_class_mb",
    "trakt_connected",
    "exit_reason",
    "exit_pss_kb",
    "exit_rss_kb",
    "exit_timestamp_ms",
    "mem_gate_reason",
    "trim_level",
    "trim_foreground",
  )

  val ALLOWED_TRACES: Map<String, Set<String>> = mapOf(
    "wake_to_first_intro_frame" to setOf("reason"),
    "home_press_to_home_frame" to emptySet(),
    "trailer_first_frame" to setOf("warm"),
    "trailer_prewarm" to setOf("api_ready", "reason"),
    "prep_queue_pass" to emptySet(),
    "frame_mem_gate_block" to setOf("reason"),
    "memory_trim" to setOf("trim_level", "foreground"),
  )

  private val FORBIDDEN_KEY_TOKENS: Set<String> = setOf(
    "title",
    "tmdb",
    "imdb",
    "trakt_id",
    "trakt_history",
    "trakt_user",
    "tvdb",
    "media_id",
    "item_id",
    "content_id",
    "episode",
    "season",
    "person",
    "actor",
    "director",
    "query",
    "search_text",
    "voice_text",
    "transcript",
    "watch_next",
    "channel_record",
    "username",
    "account",
    "user_id",
    "email",
    "token",
    "ip_address",
    "latitude",
    "longitude",
    "location",
    "city",
    "postal",
    "package_name",
  )

  fun isForbiddenKey(key: String): Boolean {
    val normalized = key.trim().lowercase(Locale.US)
    if (normalized.isEmpty()) return true
    if (normalized == "ip" || normalized == "lat" || normalized == "lng") return true
    return FORBIDDEN_KEY_TOKENS.any { token -> normalized.contains(token) }
  }

  fun sanitizeEvent(
    name: String,
    params: Map<String, Any?> = emptyMap(),
  ): Map<String, Any>? {
    val allowedParams = ALLOWED_EVENTS[name] ?: return null
    val result = linkedMapOf<String, Any>()
    for ((rawKey, rawValue) in params) {
      if (rawKey !in allowedParams || isForbiddenKey(rawKey)) continue
      val cleanValue = sanitizePrimitive(rawValue) ?: continue
      if (name == SCREEN_VIEW_EVENT && rawKey == "screen_name") {
        val screen = cleanValue as? String ?: return null
        if (screen !in ALLOWED_SCREEN_NAMES) return null
      }
      result[rawKey] = cleanValue
    }
    if (name == SCREEN_VIEW_EVENT && !result.containsKey("screen_name")) return null
    if (name == "app_launched" && !result.containsKey("platform_id")) return null
    if (name == "process_exit" && !result.containsKey("reason")) return null
    return result
  }

  fun sanitizeCrashlyticsKey(key: String, value: String): Pair<String, String>? {
    if (key !in ALLOWED_CRASHLYTICS_KEYS || isForbiddenKey(key)) return null
    val trimmed = value.trim()
    if (trimmed.isEmpty()) return null
    return key to trimmed.take(MAX_PARAM_STRING_LENGTH)
  }

  fun sanitizeTraceAttributes(
    traceName: String,
    attributes: Map<String, String> = emptyMap(),
  ): Map<String, String>? {
    val allowedAttrs = ALLOWED_TRACES[traceName] ?: return null
    val result = linkedMapOf<String, String>()
    for ((k, v) in attributes) {
      if (k !in allowedAttrs || isForbiddenKey(k)) continue
      val trimmed = v.trim()
      if (trimmed.isNotEmpty()) {
        result[k] = trimmed.take(MAX_PARAM_STRING_LENGTH)
      }
    }
    return result
  }

  private fun sanitizePrimitive(value: Any?): Any? = when (value) {
    null -> null
    is String -> value.trim().takeIf { it.isNotEmpty() }?.take(MAX_PARAM_STRING_LENGTH)
    is Boolean -> value
    is Int -> value
    is Long -> value
    is Double -> if (value.isFinite()) value else null
    is Float -> if (value.isFinite()) value.toDouble() else null
    else -> null
  }
}
