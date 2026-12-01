package app.frame.launcher.domain.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TelemetrySanitizerTest {

  @Test
  fun `unknown event is rejected`() {
    assertNull(TelemetrySanitizer.sanitizeEvent("media_watched", mapOf("title" to "Inception")))
    assertNull(TelemetrySanitizer.sanitizeEvent("search_query", mapOf("query" to "batman")))
  }

  @Test
  fun `forbidden params cannot slip into allowed events`() {
    val clean = TelemetrySanitizer.sanitizeEvent(
      name = "app_launched",
      params = mapOf(
        "platform_id" to "netflix",
        "title" to "Severance",
        "tmdb_id" to 95396,
        "watch_next_id" to "abc",
        "search_text" to "severance",
        "voice_text" to "play severance",
        "trakt_history" to "true",
        "account_id" to "user123",
        "ip_address" to "1.2.3.4",
        "latitude" to 41.0,
      ),
    )
    assertNotNull(clean)
    assertEquals(mapOf("platform_id" to "netflix"), clean)
  }

  @Test
  fun `frame_screen_view only accepts known screen names`() {
    assertNotNull(TelemetrySanitizer.sanitizeEvent(TelemetrySanitizer.SCREEN_VIEW_EVENT, mapOf("screen_name" to "home")))
    assertNotNull(TelemetrySanitizer.sanitizeEvent(TelemetrySanitizer.SCREEN_VIEW_EVENT, mapOf("screen_name" to "screensaver")))
    assertNull(TelemetrySanitizer.sanitizeEvent(TelemetrySanitizer.SCREEN_VIEW_EVENT, mapOf("screen_name" to "Severance")))
    assertNull(TelemetrySanitizer.sanitizeEvent(TelemetrySanitizer.SCREEN_VIEW_EVENT, emptyMap()))
    assertNull(TelemetrySanitizer.sanitizeEvent("screen_view", mapOf("screen_name" to "home")))
  }

  @Test
  fun `app_launched requires platform_id`() {
    assertNull(TelemetrySanitizer.sanitizeEvent("app_launched", emptyMap()))
    assertNull(TelemetrySanitizer.sanitizeEvent("app_launched", mapOf("title" to "Matrix")))
    assertEquals(
      mapOf("platform_id" to "prime"),
      TelemetrySanitizer.sanitizeEvent("app_launched", mapOf("platform_id" to "prime")),
    )
  }

  @Test
  fun `crashlytics custom keys reject titles tmdb ids and pii`() {
    assertNull(TelemetrySanitizer.sanitizeCrashlyticsKey("title", "Dune"))
    assertNull(TelemetrySanitizer.sanitizeCrashlyticsKey("tmdb_id", "438631"))
    assertNull(TelemetrySanitizer.sanitizeCrashlyticsKey("search_query", "dune"))
    assertNull(TelemetrySanitizer.sanitizeCrashlyticsKey("trakt_username", "baris"))
    assertNull(TelemetrySanitizer.sanitizeCrashlyticsKey("ip", "192.168.1.1"))

    assertEquals(
      "ui_language" to "en",
      TelemetrySanitizer.sanitizeCrashlyticsKey("ui_language", "en"),
    )
    assertEquals(
      "exit_reason" to "LOW_MEMORY",
      TelemetrySanitizer.sanitizeCrashlyticsKey("exit_reason", "LOW_MEMORY"),
    )
  }

  @Test
  fun `forbidden key detector catches sensitive substrings`() {
    assertTrue(TelemetrySanitizer.isForbiddenKey("movie_title"))
    assertTrue(TelemetrySanitizer.isForbiddenKey("tmdbId"))
    assertTrue(TelemetrySanitizer.isForbiddenKey("voice_transcript"))
    assertTrue(TelemetrySanitizer.isForbiddenKey("ip"))
    assertFalse(TelemetrySanitizer.isForbiddenKey("platform_id"))
    assertFalse(TelemetrySanitizer.isForbiddenKey("ui_language"))
  }

  @Test
  fun `search telemetry events carry no query or result id`() {
    val searchEvent = TelemetrySanitizer.sanitizeEvent(
      name = "search_performed",
      params = mapOf(
        "query" to "dune",
        "search_text" to "dune",
        "tmdb_id" to 438631,
        "result_id" to "movie_438631",
      ),
    )
    assertEquals(emptyMap<String, Any>(), searchEvent)

    val voiceEvent = TelemetrySanitizer.sanitizeEvent(
      name = "voice_search_performed",
      params = mapOf(
        "voice_text" to "play dune",
        "query" to "dune",
        "id" to "123",
      ),
    )
    assertEquals(emptyMap<String, Any>(), voiceEvent)
  }

  @Test
  fun `tmdb_requests_daily allows endpoint family counts and strips identifiers`() {
    val clean = TelemetrySanitizer.sanitizeEvent(
      name = "tmdb_requests_daily",
      params = mapOf(
        "search" to 4,
        "discover" to 12,
        "details" to 30,
        "images" to 15,
        "watch_providers" to 8,
        "people" to 2,
        "other" to 1,
        "total" to 72,
        "path" to "search/multi",
        "query" to "twin peaks",
        "tmdb_id" to 1920,
        "person" to "David Lynch",
      ),
    )
    assertEquals(
      mapOf(
        "search" to 4,
        "discover" to 12,
        "details" to 30,
        "images" to 15,
        "watch_providers" to 8,
        "people" to 2,
        "other" to 1,
        "total" to 72,
      ),
      clean,
    )
  }

  @Test
  fun `process_exit allows reason pss_mb_bucket in_background and requires reason`() {
    assertNull(TelemetrySanitizer.sanitizeEvent("process_exit", emptyMap()))
    assertNull(TelemetrySanitizer.sanitizeEvent("process_exit", mapOf("pss_mb_bucket" to "128-255")))

    val clean = TelemetrySanitizer.sanitizeEvent(
      name = "process_exit",
      params = mapOf(
        "reason" to "USER_REQUESTED",
        "pss_mb_bucket" to "128-255",
        "in_background" to true,
        "title" to "Dune",
        "package_name" to "app.frame.launcher",
      ),
    )
    assertEquals(
      mapOf(
        "reason" to "USER_REQUESTED",
        "pss_mb_bucket" to "128-255",
        "in_background" to true,
      ),
      clean,
    )
  }

  @Test
  fun `problem exit reasons and crashlytics issue titles classify benign vs crash exits`() {
    for (problem in listOf(
      "CRASH",
      "CRASH_NATIVE",
      "ANR",
      "LOW_MEMORY",
      "SIGNALED",
      "INITIALIZATION_FAILURE",
      "EXCESSIVE_RESOURCE_USAGE",
    )) {
      assertTrue(TelemetrySanitizer.isProblemExitReason(problem))
      assertEquals("ProcessExit_$problem", TelemetrySanitizer.crashlyticsExitIssueTitle(problem))
    }
    for (benign in listOf("USER_REQUESTED", "PACKAGE_UPDATED", "USER_STOPPED", "EXIT_SELF", "OTHER")) {
      assertFalse(TelemetrySanitizer.isProblemExitReason(benign))
    }
    assertEquals("unknown", TelemetrySanitizer.pssMbBucket(0L))
    assertEquals("<64", TelemetrySanitizer.pssMbBucket(32L * 1024L))
    assertEquals("128-255", TelemetrySanitizer.pssMbBucket(180L * 1024L))
    assertEquals("512+", TelemetrySanitizer.pssMbBucket(600L * 1024L))
  }
}
