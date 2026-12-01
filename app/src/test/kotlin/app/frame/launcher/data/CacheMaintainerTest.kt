package app.frame.launcher.data

import app.frame.launcher.data.model.AppEntry
import app.frame.launcher.data.model.LiveCatalog
import app.frame.launcher.data.model.MediaItem
import app.frame.launcher.domain.rules.CacheBudgetRules
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CacheMaintainerTest {

  @Test
  fun sweep_removesStaleDirsOrphanTmpNonCatalogFilesAndOverThresholdWebView() = runBlocking {
    val root = Files.createTempDirectory("frame_cache_test").toFile()
    try {
      val cacheDir = File(root, "cache").apply { mkdirs() }
      val webViewDir = File(cacheDir, "WebView").apply { mkdirs() }

      // Stale versioned directory
      val oldLogosDir = File(cacheDir, "logo_profiles_v11").apply { mkdirs() }
      File(oldLogosDir, "old.png").writeBytes(ByteArray(1024))

      // Current color & gray dirs
      val colorDir = File(cacheDir, CacheBudgetRules.DIR_BACKDROP_COLOR).apply { mkdirs() }
      val grayDir = File(cacheDir, CacheBudgetRules.DIR_BACKDROP_GRAY).apply { mkdirs() }
      val clearLogoDir = File(cacheDir, CacheBudgetRules.DIR_CLEARLOGOS).apply { mkdirs() }

      val activeColor = File(colorDir, CacheBudgetRules.backdropColorFileName("/active.jpg")).apply {
        writeBytes(ByteArray(2048))
      }
      val staleColor = File(colorDir, CacheBudgetRules.backdropColorFileName("/stale.jpg")).apply {
        writeBytes(ByteArray(2048))
      }
      val orphanTmp = File(colorDir, "broken.jpg.12.tmp").apply {
        writeBytes(ByteArray(512))
        setLastModified(1_000L)
      }

      // Grouped clearlogos (active vs stale)
      val activeHash = CacheBudgetRules.sha256Hex("/active_logo.png")
      val staleHash = CacheBudgetRules.sha256Hex("/stale_logo.png")
      val activeLogoPng = File(clearLogoDir, "$activeHash.png").apply { writeBytes(ByteArray(512)) }
      val activeLogoMeta = File(clearLogoDir, "$activeHash.meta").apply { writeText("100,50,10") }
      val staleLogoPng = File(clearLogoDir, "$staleHash.png").apply { writeBytes(ByteArray(512)) }
      val staleLogoGray = File(clearLogoDir, "$staleHash.gray.l8").apply { writeBytes(ByteArray(512)) }

      // Active gray stays
      val activeGray = File(grayDir, CacheBudgetRules.backdropGrayFileName("/active.jpg")).apply {
        writeBytes(ByteArray(4096))
      }

      // WebView cache under threshold first (should NOT be cleared)
      val wvSmall = File(webViewDir, "small.bin").apply { writeBytes(ByteArray(1024)) }

      val catalog = LiveCatalog(
        generatedAtEpochMs = 1_000_000L,
        items = listOf(
          MediaItem(
            id = "a1",
            title = "Active",
            kind = "Film",
            year = "2024",
            genre = "Drama",
            dur = "120 min",
            backdropPath = "/active.jpg",
            line = "",
            logoPath = "/active_logo.png",
            link = "",
            tmdbMatched = true,
          ),
        ),
        homeItemIds = listOf("a1"),
        apps = listOf(
          AppEntry(
            id = "netflix",
            name = "Netflix",
            role = "streaming",
            packageName = "com.netflix.ninja",
            logoPath = null,
            itemIds = listOf("a1"),
          ),
        ),
      )

      var now = 20_000_000L
      val maintainer = CacheMaintainer(
        cacheDir = cacheDir,
        webViewDirs = listOf(webViewDir),
        currentCinemaZonesDirName = "cinema_zones_v2",
        clockMs = { now },
        logger = {},
      )

      val report = maintainer.runMaintenanceIfDue(catalog = catalog, isTrailerActive = { false })
      assertNotNull(report)
      assertFalse(oldLogosDir.exists())
      assertFalse(staleColor.exists())
      assertFalse(orphanTmp.exists())
      assertFalse(staleLogoPng.exists())
      assertFalse(staleLogoGray.exists())

      assertTrue(activeColor.exists())
      assertTrue(activeGray.exists())
      assertTrue(activeLogoPng.exists())
      assertTrue(activeLogoMeta.exists())
      assertTrue(wvSmall.exists())
      assertFalse(report!!.webViewCleared)

      // Immediate second call with same catalog should be skipped (not due)
      val skipped = maintainer.runMaintenanceIfDue(catalog = catalog, isTrailerActive = { false })
      assertTrue(skipped == null)

      // After 24h, if WebView exceeds threshold, it gets cleared when trailer is inactive
      File(webViewDir, "huge.bin").writeBytes(ByteArray((CacheBudgetRules.WEBVIEW_CACHE_THRESHOLD_BYTES + 1024L).toInt()))
      now += CacheBudgetRules.ROUTINE_SWEEP_INTERVAL_MS + 1L

      val blockedByTrailer = maintainer.runMaintenanceIfDue(
        catalog = catalog,
        isTrailerActive = { true },
        force = true,
      )
      assertFalse(blockedByTrailer!!.webViewCleared)
      assertTrue(File(webViewDir, "huge.bin").exists())

      val clearedReport = maintainer.runMaintenanceIfDue(
        catalog = catalog,
        isTrailerActive = { false },
        force = true,
      )
      assertTrue(clearedReport!!.webViewCleared)
      assertFalse(File(webViewDir, "huge.bin").exists())
    } finally {
      root.deleteRecursively()
    }
  }

  @Test
  fun extraSweepRequests_runOncePerRequestAndOncePerNewPrepPass() = runBlocking {
    val root = Files.createTempDirectory("frame_cache_extra").toFile()
    try {
      val cacheDir = File(root, "cache").apply { mkdirs() }
      val catalog = LiveCatalog(
        generatedAtEpochMs = 1_000_000L,
        items = listOf(
          MediaItem(
            id = "a1", title = "Active", kind = "Film", year = "2024", genre = "Drama",
            dur = "120 min", backdropPath = "/active.jpg", line = "", logoPath = null, link = "",
            tmdbMatched = true,
          ),
        ),
        homeItemIds = listOf("a1"),
      )
      var now = 20_000_000L
      val maintainer = CacheMaintainer(
        cacheDir = cacheDir,
        currentCinemaZonesDirName = "cinema_zones_v2",
        clockMs = { now },
        logger = {},
      )
      assertNotNull(maintainer.runMaintenanceIfDue(catalog, isTrailerActive = { false }))
      assertTrue(maintainer.runMaintenanceIfDue(catalog, isTrailerActive = { false }) == null)

      // Frame hidden right after a sweep: throttled by HIDE_SWEEP_MIN_INTERVAL_MS.
      assertFalse(maintainer.requestHideSweep())
      assertTrue(maintainer.runMaintenanceIfDue(catalog, isTrailerActive = { true }) == null)

      // Once the hide cooldown elapses, requestHideSweep triggers one pass.
      now += CacheBudgetRules.HIDE_SWEEP_MIN_INTERVAL_MS
      assertTrue(maintainer.requestHideSweep())
      assertNotNull(maintainer.runMaintenanceIfDue(catalog, isTrailerActive = { true }))
      assertTrue(maintainer.runMaintenanceIfDue(catalog, isTrailerActive = { false }) == null)

      // Prep pass counter: only a new count requests a pass; re-noting the same count does not.
      maintainer.notePrepPassCount(1L)
      assertNotNull(maintainer.runMaintenanceIfDue(catalog, isTrailerActive = { false }))
      maintainer.notePrepPassCount(1L)
      assertTrue(maintainer.runMaintenanceIfDue(catalog, isTrailerActive = { false }) == null)
      maintainer.notePrepPassCount(2L)
      assertNotNull(maintainer.runMaintenanceIfDue(catalog, isTrailerActive = { false }))
    } finally {
      root.deleteRecursively()
    }
  }
}
