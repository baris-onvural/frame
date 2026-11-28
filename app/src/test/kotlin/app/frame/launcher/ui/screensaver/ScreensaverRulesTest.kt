package app.frame.launcher.ui.screensaver

import app.frame.launcher.data.model.AppEntry
import app.frame.launcher.data.model.LiveCatalog
import app.frame.launcher.data.model.MediaItem
import app.frame.launcher.domain.rules.LiveDataRules
import app.frame.launcher.ui.theme.FrameMotion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreensaverRulesTest {

  private fun movie(
    id: String,
    backdropPath: String = "/$id.jpg",
    tmdbMatched: Boolean = true,
    tmdbId: Int? = 100,
    kind: String = LiveDataRules.KIND_MOVIE,
    primaryAppId: String? = "netflix",
  ) = MediaItem(
    id = id,
    title = id,
    year = "2024",
    kind = kind,
    genre = "Drama",
    dur = "120 min",
    backdropPath = backdropPath,
    line = "",
    logoPath = null,
    link = "https://example.com/$id",
    tmdbId = tmdbId,
    tmdbMatched = tmdbMatched,
    primaryAppId = primaryAppId,
  )

  private val netflix = AppEntry(
    id = "netflix",
    name = "Netflix",
    role = "series",
    packageName = "com.netflix.ninja",
    logoPath = null,
    itemIds = emptyList(),
  )

  private val disney = AppEntry(
    id = "disney",
    name = "Disney+",
    role = "family",
    packageName = "com.disney.disneyplus",
    logoPath = null,
    itemIds = emptyList(),
  )

  @Test
  fun selectsOnlyNowCinemaFramesWithCachedOnDiskImages() {
    val cachedMovie = movie("m1", "/m1.jpg")
    val uncachedMovie = movie("m2", "/m2.jpg")
    val videoItem = movie("v1", "/v1.jpg", tmdbMatched = false, tmdbId = null, kind = LiveDataRules.KIND_VIDEO)
    val channelOnlyMovie = movie("c1", "/c1.jpg")

    val catalog = LiveCatalog(
      homeItemIds = listOf("m1", "m2", "v1"),
      items = listOf(cachedMovie, uncachedMovie, videoItem, channelOnlyMovie),
      apps = listOf(netflix, disney),
    )

    val selected = ScreensaverRules.selectCachedNowFrames(catalog) { path ->
      path == "/m1.jpg" || path == "/v1.jpg" || path == "/c1.jpg"
    }
    assertEquals(listOf("m1"), selected.map { it.id })
  }

  @Test
  fun emptyCacheReturnsNoFrames() {
    val catalog = LiveCatalog(
      homeItemIds = listOf("m1"),
      items = listOf(movie("m1")),
      apps = listOf(netflix),
    )
    val selected = ScreensaverRules.selectCachedNowFrames(catalog) { false }
    assertTrue(selected.isEmpty())
  }

  @Test
  fun resolvesVisibleAppsInPersistedOrderAndBuildsTarget() {
    val m1 = movie("m1", primaryAppId = "disney")
    val catalog = LiveCatalog(
      homeItemIds = listOf("m1"),
      items = listOf(m1),
      apps = listOf(netflix, disney),
    )
    val visibleApps = ScreensaverRules.resolveVisibleApps(catalog, listOf("disney", "netflix"))
    assertEquals(listOf("disney", "netflix"), visibleApps.map { it.id })

    val target = ScreensaverRules.resolveFrameTarget(
      nowItems = listOf(m1),
      index = 0,
      visibleApps = visibleApps,
      appsById = catalog.apps.associateBy { it.id },
    )
    assertNotNull(target)
    assertEquals(listOf("Disney+"), target!!.providerNames)
  }

  @Test
  fun restTimeoutAndFadeMatchSpec() {
    assertEquals(3_600_000L, FrameMotion.SCREENSAVER_REST_AFTER_MS)
    assertEquals(3_000, FrameMotion.SCREENSAVER_REST_FADE_MS)
  }

  @Test
  fun debugRestOverrideResolvesPositiveSecondsAndClearsOnZero() {
    assertEquals(5_000L, ScreensaverRules.DebugRestOverride.resolveAfterMs(5))
    assertEquals(FrameMotion.SCREENSAVER_REST_AFTER_MS, ScreensaverRules.DebugRestOverride.resolveAfterMs(0))
    assertEquals(FrameMotion.SCREENSAVER_REST_AFTER_MS, ScreensaverRules.DebugRestOverride.resolveAfterMs(-3))
    assertEquals(FrameMotion.SCREENSAVER_REST_AFTER_MS, ScreensaverRules.DebugRestOverride.resolveAfterMs(null))
  }
}
