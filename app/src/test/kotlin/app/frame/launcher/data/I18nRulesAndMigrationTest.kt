package app.frame.launcher.data

import app.frame.launcher.data.live.LiveCatalogRepository
import app.frame.launcher.data.model.AppEntry
import app.frame.launcher.data.model.LiveCatalog
import app.frame.launcher.data.model.MediaItem
import app.frame.launcher.domain.rules.LiveDataRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class I18nRulesAndMigrationTest {

  @Test
  fun genreNormalizationAppliesTdkRulesOnlyForTurkish() {
    assertEquals("Bilim Kurgu", LiveDataRules.normalizeGenreName("Bilim-Kurgu", "tr-TR"))
    assertEquals("Fantastik ve Macera", LiveDataRules.normalizeGenreName("Fantazi & Macera", "tr"))
    assertEquals("Sci-Fi & Fantasy", LiveDataRules.normalizeGenreName("Sci-Fi & Fantasy", "en-US"))
    assertEquals("Drama", LiveDataRules.normalizeGenreName("  Drama  ", "en"))
  }

  @Test
  fun legacyKindsRolesAndReasonsNormalizeToCanonicalEnglishKeys() {
    assertEquals(LiveDataRules.KIND_MOVIE, LiveDataRules.normalizeKind("Film"))
    assertEquals(LiveDataRules.KIND_SERIES, LiveDataRules.normalizeKind("Dizi"))
    assertEquals(LiveDataRules.KIND_LIVE, LiveDataRules.normalizeKind("Canl\u0131"))
    assertEquals(LiveDataRules.KIND_TRAILER, LiveDataRules.normalizeKind("Fragman"))
    assertEquals(LiveDataRules.KIND_MOVIE, LiveDataRules.normalizeKind("movie"))

    assertEquals(LiveDataRules.ROLE_AGGREGATOR, LiveDataRules.normalizeRole("toplay\u0131c\u0131"))
    assertEquals(LiveDataRules.ROLE_CHANNEL, LiveDataRules.normalizeRole("kanal"))
    assertEquals(LiveDataRules.ROLE_APP, LiveDataRules.normalizeRole("uygulama"))

    assertEquals(LiveDataRules.REASON_WATCH_NEXT, LiveDataRules.normalizeReason("kald\u0131\u011f\u0131n yerden"))
    assertEquals(LiveDataRules.REASON_NEW, LiveDataRules.normalizeReason("yeni"))
    assertEquals(LiveDataRules.REASON_TRENDING, LiveDataRules.normalizeReason("trend"))
    assertEquals(LiveDataRules.REASON_PICK, LiveDataRules.normalizeReason("\u00f6neri"))
    assertEquals(LiveDataRules.REASON_LIVE, LiveDataRules.normalizeReason("\u015fu an canl\u0131"))
    assertEquals(LiveDataRules.REASON_UPCOMING, LiveDataRules.normalizeReason("yak\u0131nda"))
    assertNull(LiveDataRules.normalizeReason("  "))
  }

  @Test
  fun legacyAppLocationsMigrateOnceFromTurkishTokens() {
    val legacy = mapOf(
      "com.netflix.ninja" to "dock",
      "com.spotify.tv.android" to "\u00e7ekmece",
      "com.example.hidden" to "gizli",
    )
    val (migrated, changed) = migrateLegacyAppLocationsMap(legacy)
    assertTrue(changed)
    assertEquals(
      mapOf(
        "com.netflix.ninja" to "dock",
        "com.spotify.tv.android" to "drawer",
        "com.example.hidden" to "hidden",
      ),
      migrated,
    )

    val (secondPass, changedAgain) = migrateLegacyAppLocationsMap(migrated)
    assertFalse(changedAgain)
    assertEquals(migrated, secondPass)
    assertEquals(AppLocation.DRAWER, AppLocation.fromSerialized("\u00e7ekmece"))
    assertEquals(AppLocation.HIDDEN, AppLocation.fromSerialized("gizli"))
  }

  @Test
  fun legacyCatalogMigratesTurkishMetadataAndReturnsSameInstanceWhenCanonical() {
    val legacyCatalog = LiveCatalog(
      apps = listOf(
        AppEntry(
          id = "netflix",
          name = "Netflix",
          role = "uygulama",
          packageName = "com.netflix.ninja",
          logoPath = null,
          itemIds = listOf("m1", "s1"),
        ),
      ),
      items = listOf(
        MediaItem(
          id = "m1",
          title = "Test Movie",
          kind = "Film",
          year = "2024",
          genre = "Dram",
          dur = "118 dk",
          backdropPath = "/m1.jpg",
          line = "",
          logoPath = null,
          link = "",
          homeReason = "kald\u0131\u011f\u0131n yerden",
          leftText = "42 dk kald\u0131",
        ),
        MediaItem(
          id = "s1",
          title = "Test Series",
          kind = "Dizi",
          year = "2025",
          genre = "Dram",
          dur = "3 sezon",
          backdropPath = "/s1.jpg",
          line = "",
          logoPath = null,
          link = "",
          homeReason = "yeni",
        ),
      ),
      lastError = "Katalog g\u00fcncellenemedi, \u00f6nbellek g\u00f6steriliyor",
    )

    val migrated = LiveCatalogRepository.migrateLegacyCatalog(legacyCatalog)
    assertEquals(LiveDataRules.ROLE_APP, migrated.apps.first().role)
    assertEquals(LiveDataRules.KIND_MOVIE, migrated.items[0].kind)
    assertEquals(LiveDataRules.REASON_WATCH_NEXT, migrated.items[0].homeReason)
    assertEquals(118, migrated.items[0].durationMinutes)
    assertEquals(42, migrated.items[0].remainingMinutes)
    assertEquals(LiveDataRules.KIND_SERIES, migrated.items[1].kind)
    assertEquals(LiveDataRules.REASON_NEW, migrated.items[1].homeReason)
    assertEquals(3, migrated.items[1].seasonCount)
    assertEquals(LiveDataRules.ERROR_SYNC_KEEPING_CACHE, migrated.lastError)

    val idempotent = LiveCatalogRepository.migrateLegacyCatalog(migrated)
    assertSame(migrated, idempotent)
  }
}
