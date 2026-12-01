package app.frame.launcher.domain.rules

import app.frame.launcher.data.model.AppEntry
import app.frame.launcher.data.model.LiveCatalog
import app.frame.launcher.data.model.MediaItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CacheBudgetRulesTest {

  @Test
  fun resolveRamTrimAction_graduatedLevels() {
    assertEquals(CacheBudgetRules.RamTrimAction.NONE, CacheBudgetRules.resolveRamTrimAction(5))
    assertEquals(CacheBudgetRules.RamTrimAction.NONE, CacheBudgetRules.resolveRamTrimAction(5, inForeground = true))
    assertEquals(
      CacheBudgetRules.RamTrimAction.BACKGROUND_LIGHT,
      CacheBudgetRules.resolveRamTrimAction(CacheBudgetRules.TRIM_UI_HIDDEN),
    )
    assertEquals(
      CacheBudgetRules.RamTrimAction.AGGRESSIVE_CLEAR_ALL,
      CacheBudgetRules.resolveRamTrimAction(CacheBudgetRules.TRIM_RUNNING_LOW, inForeground = false),
    )
    assertEquals(
      CacheBudgetRules.RamTrimAction.AGGRESSIVE_CLEAR_ALL,
      CacheBudgetRules.resolveRamTrimAction(CacheBudgetRules.TRIM_RUNNING_CRITICAL, inForeground = false),
    )
    assertEquals(
      CacheBudgetRules.RamTrimAction.FOREGROUND_TRIM_TO_WINDOW,
      CacheBudgetRules.resolveRamTrimAction(CacheBudgetRules.TRIM_RUNNING_LOW, inForeground = true),
    )
    assertEquals(
      CacheBudgetRules.RamTrimAction.FOREGROUND_TRIM_TO_WINDOW,
      CacheBudgetRules.resolveRamTrimAction(CacheBudgetRules.TRIM_RUNNING_CRITICAL, inForeground = true),
    )
    assertEquals(
      CacheBudgetRules.RamTrimAction.AGGRESSIVE_CLEAR_ALL,
      CacheBudgetRules.resolveRamTrimAction(CacheBudgetRules.TRIM_BACKGROUND, inForeground = true),
    )
    assertEquals(
      CacheBudgetRules.RamTrimAction.AGGRESSIVE_CLEAR_ALL,
      CacheBudgetRules.resolveRamTrimAction(80),
    )
  }

  @Test
  fun shouldPrebuildGrayOnDisk_matchesTier() {
    assertTrue(CacheBudgetRules.shouldPrebuildGrayOnDisk(CacheBudgetRules.PrepGrayTier.PRIORITY_WITH_GRAY))
    assertFalse(CacheBudgetRules.shouldPrebuildGrayOnDisk(CacheBudgetRules.PrepGrayTier.COLOR_ONLY_ON_DISK))
  }

  @Test
  fun isStaleVersionedDir_detectsOnlyOldNumericVersions() {
    val current = setOf("logo_profiles_v12", "cinema_zones_v2", "backdrop_bw_v2", "clearlogos_v2")
    assertTrue(CacheBudgetRules.isStaleVersionedDir("logo_profiles_v11", current))
    assertTrue(CacheBudgetRules.isStaleVersionedDir("cinema_zones_v1", current))
    assertTrue(CacheBudgetRules.isStaleVersionedDir("clearlogos_v1", current))
    assertFalse(CacheBudgetRules.isStaleVersionedDir("logo_profiles_v12", current))
    assertFalse(CacheBudgetRules.isStaleVersionedDir("cinema_zones_v2", current))
    assertFalse(CacheBudgetRules.isStaleVersionedDir("backdrop_color", current))
    assertFalse(CacheBudgetRules.isStaleVersionedDir("WebView", current))
  }

  @Test
  fun selectEntriesToEvict_sweepsUnprotectedAndEnforcesLruCap() {
    val entries = listOf(
      CacheBudgetRules.CacheFileEntry("old_unprotected", 40L, 100L, protected = false),
      CacheBudgetRules.CacheFileEntry("prot_old", 40L, 200L, protected = true),
      CacheBudgetRules.CacheFileEntry("prot_new", 40L, 300L, protected = true),
    )

    // With sweepUnprotected=true and cap=50, old_unprotected is swept, then prot_old evicted to fit <= 50
    val evicted = CacheBudgetRules.selectEntriesToEvict(entries, maxBytes = 50L, sweepUnprotected = true)
    assertEquals(listOf("old_unprotected", "prot_old"), evicted)

    // With sweepUnprotected=false and cap=90, unprotected is evicted first to fit <= 90
    val evictedNoSweep = CacheBudgetRules.selectEntriesToEvict(entries, maxBytes = 90L, sweepUnprotected = false)
    assertEquals(listOf("old_unprotected"), evictedNoSweep)
  }

  @Test
  fun extractProtectedKeys_prioritizesNowAndDockHeadsForGray() {
    val nowItem = testItem(id = "now1", backdrop = "/now1.jpg", logo = "/logo1.png")
    val headItem = testItem(id = "ch1", backdrop = "/ch1.jpg", logo = "/logo2.png")
    val tailItem = testItem(id = "ch4", backdrop = "/ch4.jpg", logo = "/logo4.png")
    val catalog = LiveCatalog(
      items = listOf(nowItem, headItem, tailItem),
      homeItemIds = listOf("now1"),
      apps = listOf(
        AppEntry(
          id = "netflix",
          name = "Netflix",
          role = "streaming",
          packageName = "com.netflix.ninja",
          logoPath = null,
          itemIds = listOf("ch1", "ch2", "ch3", "ch4"),
        ),
      ),
    )

    val keys = CacheBudgetRules.extractProtectedKeys(catalog, channelHeadCount = 3)
    // All 3 items protect their color JPEG and clearlogo
    assertTrue(CacheBudgetRules.backdropColorFileName("/now1.jpg") in keys.colorFileNames)
    assertTrue(CacheBudgetRules.backdropColorFileName("/ch1.jpg") in keys.colorFileNames)
    assertTrue(CacheBudgetRules.backdropColorFileName("/ch4.jpg") in keys.colorFileNames)
    assertTrue(CacheBudgetRules.sha256Hex("/logo4.png") in keys.clearLogoHashes)

    // Only Now + channel head (items 1-3) protect .l8 gray
    assertTrue(CacheBudgetRules.backdropGrayFileName("/now1.jpg") in keys.priorityGrayFileNames)
    assertTrue(CacheBudgetRules.backdropGrayFileName("/ch1.jpg") in keys.priorityGrayFileNames)
    assertFalse(CacheBudgetRules.backdropGrayFileName("/ch4.jpg") in keys.priorityGrayFileNames)
  }

  @Test
  fun shouldClearWebViewCache_respectsThresholdAndTrailerState() {
    val over = CacheBudgetRules.WEBVIEW_CACHE_THRESHOLD_BYTES + 1L
    assertTrue(CacheBudgetRules.shouldClearWebViewCache(over, trailerActive = false))
    assertFalse(CacheBudgetRules.shouldClearWebViewCache(over, trailerActive = true))
    assertFalse(
      CacheBudgetRules.shouldClearWebViewCache(CacheBudgetRules.WEBVIEW_CACHE_THRESHOLD_BYTES, trailerActive = false),
    )
  }

  @Test
  fun shouldRequestHideSweep_enforcesCooldownAfterLastSweep() {
    val t0 = 1_000_000L
    assertTrue(CacheBudgetRules.shouldRequestHideSweep(lastSweepEpochMs = 0L, nowMs = t0))
    assertFalse(
      CacheBudgetRules.shouldRequestHideSweep(
        lastSweepEpochMs = t0,
        nowMs = t0 + CacheBudgetRules.HIDE_SWEEP_MIN_INTERVAL_MS - 1L,
      ),
    )
    assertTrue(
      CacheBudgetRules.shouldRequestHideSweep(
        lastSweepEpochMs = t0,
        nowMs = t0 + CacheBudgetRules.HIDE_SWEEP_MIN_INTERVAL_MS,
      ),
    )
  }

  private fun testItem(id: String, backdrop: String, logo: String? = null) = MediaItem(
    id = id,
    title = id,
    kind = "Film",
    year = "2024",
    genre = "Drama",
    dur = "120 min",
    backdropPath = backdrop,
    line = "",
    logoPath = logo,
    link = "",
    tmdbMatched = true,
  )
}
