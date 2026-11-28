package app.frame.launcher.domain.rules

import app.frame.launcher.R
import app.frame.launcher.data.model.AppEntry
import app.frame.launcher.data.model.MediaItem
import app.frame.launcher.data.model.ProviderMapEntry
import app.frame.launcher.data.model.ProviderMapFile
import java.io.File
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CinemaSequenceRulesTest {

  private val json = Json { ignoreUnknownKeys = true }

  private val tmdbPlatformIds: Set<String> by lazy {
    val candidates = listOf(
      File("src/main/assets/provider_map.json"),
      File("app/src/main/assets/provider_map.json"),
    )
    val file = candidates.firstOrNull { it.isFile }
      ?: error("Could not locate provider_map.json from ${File(".").absolutePath}")
    val entries: List<ProviderMapEntry> = json.decodeFromString<ProviderMapFile>(file.readText()).providers
    CinemaSequenceRules.tmdbPlatformIds(entries)
  }

  private fun enStrings(resId: Int): String = when (resId) {
    R.string.reel_now_title -> "Now"
    R.string.eyebrow_live -> "Live now"
    R.string.eyebrow_continue -> "Continue watching"
    R.string.eyebrow_new -> "New"
    R.string.cinema_category_featured -> "Featured"
    R.string.cinema_category_popular -> "Popular"
    R.string.cinema_category_free -> "Free"
    R.string.kind_movie -> "Film"
    R.string.kind_series -> "Series"
    R.string.kind_live -> "Live"
    R.string.kind_live_stream -> "Live stream"
    R.string.kind_video -> "Video"
    else -> error("Unexpected resId: $resId")
  }

  @Test
  fun tmdbPlatformChannelDrivesCinemaAndMixedSequenceSkipsNonTmdbItems() {
    val homeTmdbItem = MediaItem(
      id = "movie_100",
      title = "Home Film",
      englishTitle = "Home Film",
      originalTitle = "Home Film",
      kind = LiveDataRules.KIND_MOVIE,
      year = "2025",
      genre = "Drama",
      dur = "120 min",
      backdropPath = "/home_netflix.jpg",
      line = "Home film",
      logoPath = "/logo.png",
      link = "",
      primaryAppId = "netflix",
      alsoAppIds = listOf("netflix"),
      tmdbMatched = true,
      tmdbId = 100,
      mediaType = "movie",
      homeReason = LiveDataRules.REASON_NEW,
    )
    val nfMovie0 = homeTmdbItem.copy(
      id = "movie_200",
      title = "Platform Film",
      englishTitle = "Platform Film",
      originalTitle = "Platform Film",
      backdropPath = "/nf_movie0.jpg",
      tmdbId = 200,
      homeReason = LiveDataRules.REASON_FEATURED,
    )
    val ownImageItem1 = MediaItem(
      id = "tv_netflix_101",
      title = "Unmatched Channel Video",
      kind = LiveDataRules.KIND_VIDEO,
      year = "2026",
      genre = "Music",
      dur = "18 min",
      backdropPath = "",
      line = "Own image item",
      logoPath = null,
      link = "",
      primaryAppId = "netflix",
      alsoAppIds = listOf("netflix"),
      tmdbMatched = false,
      tmdbId = null,
      ownImageUrl = "https://img.example/square.jpg",
      ownImageCropAspectRatio = 1f,
    )
    val noBackdropTmdb2 = nfMovie0.copy(
      id = "movie_202",
      title = "No Backdrop Film",
      backdropPath = "",
      tmdbId = 202,
      ownImageUrl = "https://img.example/poster.jpg",
    )
    val trailerItem3 = nfMovie0.copy(
      id = "movie_203",
      title = "Trailer Item",
      kind = LiveDataRules.KIND_TRAILER,
      backdropPath = "/nf_trailer3.jpg",
      tmdbId = 203,
    )
    val nfSeries4 = nfMovie0.copy(
      id = "tv_204",
      title = "Platform Series",
      englishTitle = "Platform Series",
      originalTitle = "Platform Series",
      kind = LiveDataRules.KIND_SERIES,
      backdropPath = "/nf_series4.jpg",
      tmdbId = 204,
      mediaType = "tv",
      homeReason = LiveDataRules.REASON_POPULAR,
    )

    val netflixApp = AppEntry(
      id = "netflix",
      name = "Netflix",
      role = LiveDataRules.ROLE_CHANNEL,
      packageName = "com.netflix.ninja",
      logoPath = null,
      itemIds = listOf(nfMovie0.id, ownImageItem1.id, noBackdropTmdb2.id, trailerItem3.id, nfSeries4.id),
      itemCategories = mapOf(
        nfMovie0.id to LiveDataRules.REASON_FEATURED,
        nfSeries4.id to LiveDataRules.REASON_POPULAR,
      ),
      installed = true,
    )
    val spotifyApp = AppEntry(
      id = "pkg:com.spotify.tv.music",
      name = "Spotify",
      role = LiveDataRules.ROLE_APP,
      packageName = "com.spotify.tv.music",
      logoPath = null,
      itemIds = listOf(ownImageItem1.id),
      installed = true,
    )
    val dockApps = listOf(netflixApp, spotifyApp)

    // 1. Before entering channel, cinema reads Now (filtering out any non-TMDB items in homeItems too)
    val mixedHome = listOf(ownImageItem1, homeTmdbItem)
    val nowTarget = CinemaSequenceRules.resolveFrameTarget(
      inChannel = false,
      channelApp = null,
      homeItems = mixedHome,
      channelItems = emptyList(),
      homeIndex = 0,
      channelIndex = 0,
      visibleApps = dockApps,
      tmdbPlatformIds = tmdbPlatformIds,
    )
    assertNotNull(nowTarget)
    assertEquals(1, nowTarget!!.index)
    assertEquals("/home_netflix.jpg", nowTarget.backdropPath)

    // 2. Inside Netflix channel, browsing keeps the full sequence while cinema skips non-TMDB items
    val mixedSeq = listOf(nfMovie0, ownImageItem1, noBackdropTmdb2, trailerItem3, nfSeries4)
    val seq = CinemaSequenceRules.activeSequenceItems(
      inChannel = true,
      homeItems = listOf(homeTmdbItem),
      channelItems = mixedSeq,
    )
    assertEquals(mixedSeq, seq)
    assertEquals(listOf(nfMovie0, nfSeries4), CinemaSequenceRules.cinemaSequenceItems(seq))

    val target0 = CinemaSequenceRules.resolveFrameTarget(
      inChannel = true,
      channelApp = netflixApp,
      homeItems = listOf(homeTmdbItem),
      channelItems = seq,
      homeIndex = 0,
      channelIndex = 0,
      visibleApps = dockApps,
      tmdbPlatformIds = tmdbPlatformIds,
    )!!
    assertEquals(nfMovie0.id, target0.item.id)
    assertEquals("/nf_movie0.jpg", target0.backdropPath)
    assertEquals(listOf("Netflix"), target0.providerNames)

    val slate0 = CinemaSlateRules.buildSlate(
      resolveString = ::enStrings,
      item = target0.item,
      providerNames = target0.providerNames,
      inChannel = target0.inChannel,
      channelApp = target0.channelApp,
      uiLanguageTag = "en",
    )
    assertEquals("PLATFORM FILM · 2025", slate0.titleAndYear)
    assertEquals("NETFLIX", slate0.providerName)
    assertEquals("FEATURED", slate0.reasonText)

    // 3. Advancing cinema skips non-TMDB / no-backdrop / non-film-or-series items and lands on nfSeries4 (index 4)
    val nextIdx = CinemaSequenceRules.nextCinemaFrameIndex(target0.index, seq)
    assertEquals(4, nextIdx)
    val target1 = CinemaSequenceRules.resolveFrameTarget(
      inChannel = true,
      channelApp = netflixApp,
      homeItems = listOf(homeTmdbItem),
      channelItems = seq,
      homeIndex = 0,
      channelIndex = nextIdx!!,
      visibleApps = dockApps,
      tmdbPlatformIds = tmdbPlatformIds,
    )!!
    assertEquals(nfSeries4.id, target1.item.id)
    assertEquals("/nf_series4.jpg", target1.backdropPath)
    assertEquals(0, CinemaSequenceRules.nextCinemaFrameIndex(target1.index, seq))

    // Focusing a non-TMDB item directly in a mixed sequence also skips ahead to the next eligible frame
    val skippedFromNonTmdb = CinemaSequenceRules.resolveFrameTarget(
      inChannel = true,
      channelApp = netflixApp,
      homeItems = listOf(homeTmdbItem),
      channelItems = seq,
      homeIndex = 0,
      channelIndex = 1,
      visibleApps = dockApps,
      tmdbPlatformIds = tmdbPlatformIds,
    )!!
    assertEquals(nfSeries4.id, skippedFromNonTmdb.item.id)
    assertEquals(4, skippedFromNonTmdb.index)

    // 4. Non-TMDB platform (e.g. Spotify) never produces cinema targets even if items are passed
    assertNull(
      CinemaSequenceRules.resolveFrameTarget(
        inChannel = true,
        channelApp = spotifyApp,
        homeItems = listOf(homeTmdbItem),
        channelItems = listOf(nfMovie0),
        homeIndex = 0,
        channelIndex = 0,
        visibleApps = dockApps,
        tmdbPlatformIds = tmdbPlatformIds,
      ),
    )
  }

  @Test
  fun contentLessAndOwnImageAppsFallBackToNowAndEmptyNowDoesNotCrash() {
    val homeItem = MediaItem(
      id = "movie_1",
      title = "Home Film",
      kind = LiveDataRules.KIND_MOVIE,
      year = "2026",
      genre = "Drama",
      dur = "100 min",
      backdropPath = "/home.jpg",
      line = "Summary",
      logoPath = null,
      link = "",
      primaryAppId = "netflix",
      alsoAppIds = listOf("netflix"),
      tmdbMatched = true,
      tmdbId = 1,
    )
    val spotifyOwnImage = MediaItem(
      id = "sp_1",
      title = "Album Cover",
      kind = LiveDataRules.KIND_VIDEO,
      year = "",
      genre = "",
      dur = "",
      backdropPath = "",
      line = "",
      logoPath = null,
      link = "",
      primaryAppId = "pkg:com.spotify.tv.music",
      alsoAppIds = listOf("pkg:com.spotify.tv.music"),
      tmdbMatched = false,
      tmdbId = null,
      ownImageUrl = "https://img.example/album.jpg",
      ownImageCropAspectRatio = 1f,
    )
    val spotifyApp = AppEntry(
      id = "pkg:com.spotify.tv.music",
      name = "Spotify",
      role = LiveDataRules.ROLE_APP,
      packageName = "com.spotify.tv.music",
      logoPath = null,
      itemIds = emptyList(),
      installed = true,
    )

    assertEquals(
      CinemaSequenceRules.IdleCinemaSource.NOW,
      CinemaSequenceRules.idleCinemaSource(spotifyApp, emptyList(), tmdbPlatformIds),
    )
    assertEquals(
      CinemaSequenceRules.IdleCinemaSource.NOW,
      CinemaSequenceRules.idleCinemaSource(spotifyApp, listOf(spotifyOwnImage), tmdbPlatformIds),
    )
    assertTrue(
      CinemaSequenceRules.canStartCinemaFromDock(
        dockApp = spotifyApp,
        dockChannelItems = emptyList(),
        activeSequence = listOf(homeItem),
        nowItems = listOf(homeItem),
        tmdbPlatformIds = tmdbPlatformIds,
      ),
    )
    assertTrue(
      CinemaSequenceRules.canStartCinemaFromDock(
        dockApp = spotifyApp,
        dockChannelItems = listOf(spotifyOwnImage),
        activeSequence = listOf(homeItem),
        nowItems = listOf(homeItem),
        tmdbPlatformIds = tmdbPlatformIds,
      ),
    )
    assertTrue(
      CinemaSequenceRules.canStartCinemaFromDock(
        dockApp = null,
        dockChannelItems = emptyList(),
        activeSequence = listOf(homeItem),
        tmdbPlatformIds = tmdbPlatformIds,
      ),
    )
    assertNull(
      CinemaSequenceRules.resolveFrameTarget(
        inChannel = true,
        channelApp = spotifyApp,
        homeItems = listOf(homeItem),
        channelItems = emptyList(),
        homeIndex = 0,
        channelIndex = 0,
        visibleApps = listOf(spotifyApp),
        tmdbPlatformIds = tmdbPlatformIds,
      ),
    )

    // When Now is also empty (or has no eligible items), cinema cannot start and helpers stay safe (no crash)
    assertFalse(
      CinemaSequenceRules.canStartCinemaFromDock(
        dockApp = spotifyApp,
        dockChannelItems = emptyList(),
        activeSequence = emptyList(),
        nowItems = emptyList(),
        tmdbPlatformIds = tmdbPlatformIds,
      ),
    )
    assertFalse(
      CinemaSequenceRules.canStartCinemaFromDock(
        dockApp = spotifyApp,
        dockChannelItems = listOf(spotifyOwnImage),
        activeSequence = emptyList(),
        nowItems = listOf(spotifyOwnImage),
        tmdbPlatformIds = tmdbPlatformIds,
      ),
    )
    assertFalse(
      CinemaSequenceRules.canStartCinemaFromDock(
        dockApp = null,
        dockChannelItems = emptyList(),
        activeSequence = emptyList(),
        nowItems = emptyList(),
        tmdbPlatformIds = tmdbPlatformIds,
      ),
    )
    assertNull(
      CinemaSequenceRules.resolveFrameTarget(
        inChannel = false,
        channelApp = null,
        homeItems = emptyList(),
        channelItems = emptyList(),
        homeIndex = 0,
        channelIndex = 0,
        visibleApps = listOf(spotifyApp),
        tmdbPlatformIds = tmdbPlatformIds,
      ),
    )
    assertNull(CinemaSequenceRules.nextCinemaFrameIndex(0, emptyList()))
    assertNull(CinemaSequenceRules.nextCinemaFrameIndex(0, listOf(spotifyOwnImage)))
  }
}
