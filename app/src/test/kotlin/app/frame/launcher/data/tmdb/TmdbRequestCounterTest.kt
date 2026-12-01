package app.frame.launcher.data.tmdb

import java.nio.file.Files
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TmdbRequestCounterTest {

  @Test
  fun `classifies endpoint families accurately`() {
    assertEquals(TmdbEndpointFamily.SEARCH, TmdbRequestCounter.classifyEndpointFamily("search/multi"))
    assertEquals(TmdbEndpointFamily.DISCOVER, TmdbRequestCounter.classifyEndpointFamily("discover/movie"))
    assertEquals(TmdbEndpointFamily.DISCOVER, TmdbRequestCounter.classifyEndpointFamily("discover/tv"))
    assertEquals(TmdbEndpointFamily.DETAILS, TmdbRequestCounter.classifyEndpointFamily("movie/550"))
    assertEquals(TmdbEndpointFamily.DETAILS, TmdbRequestCounter.classifyEndpointFamily("tv/1920"))
    assertEquals(TmdbEndpointFamily.IMAGES, TmdbRequestCounter.classifyEndpointFamily("movie/550/images"))
    assertEquals(TmdbEndpointFamily.WATCH_PROVIDERS, TmdbRequestCounter.classifyEndpointFamily("tv/1920/watch/providers"))
    assertEquals(TmdbEndpointFamily.PERSON, TmdbRequestCounter.classifyEndpointFamily("person/5602/combined_credits"))
    assertEquals(TmdbEndpointFamily.OTHER, TmdbRequestCounter.classifyEndpointFamily("trending/all/day"))
  }

  @Test
  fun `aggregates per day and emits once on day rollover`() {
    val dir = Files.createTempDirectory("tmdb-counter-test").toFile()
    try {
      val logs = mutableListOf<String>()
      val reports = mutableListOf<Map<String, Int>>()
      val day1Ms = Instant.parse("2026-12-01T10:00:00Z").toEpochMilli()
      val day2Ms = Instant.parse("2026-12-02T09:00:00Z").toEpochMilli()

      val counter1 = TmdbRequestCounter(
        filesDir = dir,
        logSink = { logs += it },
        onDailyReport = { reports += it },
      )
      counter1.recordRequest("search/multi", nowMs = day1Ms)
      counter1.recordRequest("discover/movie", nowMs = day1Ms + 1000)
      counter1.recordRequest("movie/550", nowMs = day1Ms + 2000)
      counter1.recordRequest("movie/550/images", nowMs = day1Ms + 3000)
      counter1.recordRequest("tv/1920/watch/providers", nowMs = day1Ms + 4000)
      counter1.recordRequest("person/5602/combined_credits", nowMs = day1Ms + 5000)
      counter1.recordRequest("trending/all/day", nowMs = day1Ms + 6000)

      // Same day: no daily report emitted yet.
      assertTrue(reports.isEmpty())
      assertTrue(logs.isEmpty())

      // New instance (simulates process restart) on day 2: flushes day 1 exactly once.
      val counter2 = TmdbRequestCounter(
        filesDir = dir,
        logSink = { logs += it },
        onDailyReport = { reports += it },
      )
      counter2.flushIfNewDay(nowMs = day2Ms)
      counter2.flushIfNewDay(nowMs = day2Ms + 60_000)

      assertEquals(1, reports.size)
      assertEquals(1, logs.size)
      assertEquals(
        mapOf(
          "search" to 1,
          "discover" to 1,
          "details" to 1,
          "images" to 1,
          "watch_providers" to 1,
          "people" to 1,
          "other" to 1,
          "total" to 7,
        ),
        reports.single(),
      )
      assertTrue(logs.single().startsWith("DAILY_REQUESTS "))
      assertTrue(logs.single().contains("total=7"))
    } finally {
      dir.deleteRecursively()
    }
  }
}
