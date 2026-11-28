package app.frame.launcher.data.live

import app.frame.launcher.data.tmdb.TmdbDiscoverItem
import app.frame.launcher.data.tv.TvProgramRecord
import app.frame.launcher.domain.rules.LiveDataRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CatalogTvMatchingAndChannelTest {

  @Test
  fun buildFallbackTvSearchQueries_stripsColonAndApostropheAndExtractsSubtitle() {
    val fallbacks = buildFallbackTvSearchQueriesImpl("Fantastik Canavarlar: Dumbledore'un Sırları")
    assertEquals(
      listOf(
        "Fantastik Canavarlar Dumbledore un Sırları",
        "Dumbledore un Sırları",
      ),
      fallbacks,
    )
  }

  @Test
  fun selectChannelSpecs_skipsUnmatchedTvRecordsForTmdbAppsAndFillsTo20() {
    val unmatchedTv = LiveCatalogBuilder.MatchedTvRecord(
      record = tvRec(
        rowId = 1L,
        packageName = "com.amazon.amazonvideo.livingroom",
        appId = "prime",
        title = "Fantastik Canavarlar: Dumbledore'un Sırları",
        description = "TR özet",
        imageUrl = "https://example.com/tr.jpg",
      ),
      mediaType = null,
      tmdbId = null,
    )
    val matchedTv = LiveCatalogBuilder.MatchedTvRecord(
      record = tvRec(
        rowId = 2L,
        packageName = "com.amazon.amazonvideo.livingroom",
        appId = "prime",
        title = "The Rings of Power",
        programType = 1,
        releaseDate = "2022",
      ),
      mediaType = "tv",
      tmdbId = 84773,
    )

    val poolItems = (1..25).map { idx ->
      val id = 1000 + idx
      PoolCandidate(
        key = "movie:$id",
        mediaType = "movie",
        tmdbId = id,
        sourceAppId = "prime",
        isNew = idx <= 10,
        summary = TmdbDiscoverItem(
          id = id,
          title = "Movie $idx",
          backdropPath = "/m$idx.jpg",
          popularity = (100 - idx).toDouble(),
        ),
        isLocalOrigin = false,
        reason = if (idx <= 10) LiveDataRules.REASON_NEW else LiveDataRules.REASON_POPULAR,
        availableAppIds = listOf("prime"),
      )
    }
    val pools = PlatformCandidatePools(
      newItems = poolItems.take(10),
      popularItems = poolItems.drop(10),
    )

    val selected = selectChannelSpecs(
      appId = "prime",
      continueItems = emptyList(),
      tvFresh = listOf(unmatchedTv, matchedTv),
      pools = pools,
      nowHeadKeys = emptySet(),
    )

    assertEquals(LiveDataRules.CHANNEL_TARGET_COUNT, selected.size)
    assertTrue(selected.none { it.tmdbId == null })
    assertTrue(selected.any { it.tmdbId == 84773 })
  }

  @Test
  fun selectChannelSpecs_keepsUnmatchedTvRecordsForVideoPlatformsLikeYouTube() {
    val ytRec = LiveCatalogBuilder.MatchedTvRecord(
      record = tvRec(
        rowId = 10L,
        packageName = "com.google.android.youtube.tv",
        appId = "youtube",
        title = "Some YouTube Video",
        imageUrl = "https://example.com/yt.jpg",
      ),
      mediaType = null,
      tmdbId = null,
    )

    val selected = selectChannelSpecs(
      appId = "youtube",
      continueItems = emptyList(),
      tvFresh = listOf(ytRec),
      pools = null,
      nowHeadKeys = emptySet(),
    )

    assertEquals(1, selected.size)
    assertEquals("Some YouTube Video", selected.first().fallbackTitle)
  }

  private fun tvRec(
    rowId: Long,
    packageName: String,
    appId: String,
    title: String,
    description: String = "",
    imageUrl: String? = null,
    programType: Int = 4,
    releaseDate: String? = null,
  ) = TvProgramRecord(
    rowId = rowId,
    packageName = packageName,
    appId = appId,
    title = title,
    description = description,
    imageUrl = imageUrl,
    imageAspectRatio = 16f / 9f,
    intentUri = "intent://$appId/$rowId",
    programType = programType,
    releaseDate = releaseDate,
    genre = null,
    durationMillis = 0L,
    lastPlaybackPositionMillis = 0L,
    lastEngagementTimeUtcMillis = 0L,
    live = false,
    isWatchNext = false,
  )
}
