package app.frame.launcher.ui.onboarding

import app.frame.launcher.data.model.AppEntry
import app.frame.launcher.data.model.MediaItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class IntroReelSelectionTest {
  private fun item(
    id: String,
    tmdbId: Int,
    mediaType: String = "movie",
    kind: String = if (mediaType == "tv") "series" else "film",
    appId: String = "netflix",
    progress: Float? = null,
  ) = MediaItem(
    id = id,
    title = "Title $tmdbId",
    kind = kind,
    year = "2024",
    genre = "Drama",
    dur = "2h",
    backdropPath = "/bg_$tmdbId.jpg",
    line = "",
    logoPath = null,
    link = "",
    progress = progress,
    primaryAppId = appId,
    tmdbId = tmdbId,
    mediaType = mediaType,
  )

  @Test
  fun pickOnboardingReelItems_deduplicatesByMediaTypeAndTmdbIdWithoutRepeating() {
    val nfItems = listOf(
      item(id = "wn_101", tmdbId = 101, mediaType = "tv", kind = "series", appId = "netflix", progress = 0.5f),
      item(id = "nf_101", tmdbId = 101, mediaType = "tv", kind = "series", appId = "netflix"),
      item(id = "nf_102", tmdbId = 102, mediaType = "movie", appId = "netflix"),
      item(id = "nf_103", tmdbId = 103, mediaType = "movie", appId = "netflix"),
    )
    val pvItems = listOf(
      // Same TMDB TV series on Prime Video with a different item.id and omitted mediaType
      item(id = "pv_101_copy", tmdbId = 101, mediaType = "tv", kind = "series", appId = "prime"),
      MediaItem(
        id = "pv_101_null_type",
        title = "Title 101",
        kind = "series",
        year = "2024",
        genre = "Drama",
        dur = "45m",
        backdropPath = "/bg_101.jpg",
        line = "",
        logoPath = null,
        link = "",
        primaryAppId = "prime",
        tmdbId = 101,
        mediaType = null,
      ),
      // Movie 102 duplicated on Prime Video
      item(id = "pv_102", tmdbId = 102, mediaType = "movie", appId = "prime"),
      // Distinct TV series with same numeric TMDB ID as movie 102 must NOT collide!
      item(id = "pv_tv_102", tmdbId = 102, mediaType = "tv", kind = "series", appId = "prime"),
      item(id = "pv_104", tmdbId = 104, mediaType = "movie", appId = "prime"),
      item(id = "pv_105", tmdbId = 105, mediaType = "movie", appId = "prime"),
      item(id = "pv_106", tmdbId = 106, mediaType = "movie", appId = "prime"),
      item(id = "pv_107", tmdbId = 107, mediaType = "movie", appId = "prime"),
    )
    val allItems = (nfItems + pvItems).associateBy { it.id }
    val apps = listOf(
      AppEntry(
        id = "netflix",
        name = "Netflix",
        role = "Streaming",
        packageName = "com.netflix.ninja",
        logoPath = null,
        itemIds = nfItems.map { it.id },
      ),
      AppEntry(
        id = "prime",
        name = "Prime Video",
        role = "Streaming",
        packageName = "com.amazon.amazonvideo.livingroom",
        logoPath = null,
        itemIds = pvItems.map { it.id },
      ),
    )

    val picked = pickOnboardingReelItems(apps, allItems, includeInProgress = true)

    // 8 distinct (mediaType, tmdbId) pairs total: tv:101, movie:102, movie:103, tv:102, movie:104..107
    assertEquals(8, picked.size)
    val keys = picked.map { reelTitleKey(it) }
    assertEquals(keys.distinct().size, keys.size)
    assertTrue("tv:102" in keys)
    assertTrue("movie:102" in keys)
  }

  @Test
  fun activeReelCutTimes_dropsCutsFromAccelerationTailWhenFewerThan12Ready() {
    val cuts7 = activeReelCutTimes(7)
    assertEquals(7, cuts7.size)
    assertEquals(listOf(0.5f, 1.0f, 1.5f, 2.0f, 2.5f, 3.0f, 3.5f), cuts7.toList())

    val cuts9 = activeReelCutTimes(9)
    assertEquals(9, cuts9.size)
    assertEquals(listOf(0.5f, 1.0f, 1.5f, 2.0f, 2.5f, 3.0f, 3.5f, 3.75f, 4.0f), cuts9.toList())

    val cuts12 = activeReelCutTimes(15)
    assertEquals(REEL_CUTS_SEC.size, cuts12.size)
  }

  @Test
  fun pickOnboardingReelItems_usesPrimaryAppItemsWhenAppItemIdsEmpty() {
    val items = (1..7).map { i -> item(id = "early_$i", tmdbId = 500 + i, appId = "netflix") }
    val app = AppEntry(
      id = "netflix",
      name = "Netflix",
      role = "Streaming",
      packageName = "com.netflix.ninja",
      logoPath = null,
      itemIds = emptyList(),
    )

    val picked = pickOnboardingReelItems(
      visibleApps = listOf(app),
      itemsById = items.associateBy { it.id },
      includeInProgress = false,
    )

    assertEquals(7, picked.size)
    assertEquals(7, picked.map { reelTitleKey(it) }.distinct().size)
  }
}
