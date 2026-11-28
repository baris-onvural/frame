package app.frame.launcher.domain.rules

import app.frame.launcher.data.model.AppEntry
import app.frame.launcher.data.model.MediaItem
import app.frame.launcher.data.model.ProviderMapEntry
import app.frame.launcher.data.model.ProviderMapFile
import app.frame.launcher.domain.rules.CinemaSequenceRules.IdleCinemaSource
import java.io.File
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** §10.3 "Who can be a cinema frame" + item 24 develop bath / zoom for framed own images. */
class VideoPlatformCinemaRulesTest {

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

  private fun app(id: String, name: String) = AppEntry(
    id = id,
    name = name,
    role = LiveDataRules.ROLE_CHANNEL,
    packageName = "pkg.$id",
    logoPath = null,
  )

  private fun ownImageItem(id: String, appId: String, openAppOnly: Boolean) = MediaItem(
    id = id,
    title = id,
    kind = LiveDataRules.KIND_VIDEO,
    year = "",
    genre = "",
    dur = "",
    backdropPath = "",
    line = "",
    logoPath = null,
    link = "",
    primaryAppId = appId,
    alsoAppIds = listOf(appId),
    tmdbMatched = false,
    tmdbId = null,
    ownImageUrl = "https://img.example/$id.jpg",
    openAppOnly = openAppOnly,
  )

  private fun nowItem(id: String, tmdbId: Int = 1000 + (id.hashCode() and 0x7FFF)) = MediaItem(
    id = id,
    title = id,
    kind = LiveDataRules.KIND_MOVIE,
    year = "2024",
    genre = "Drama",
    dur = "",
    backdropPath = "/$id.jpg",
    line = "",
    logoPath = null,
    link = "",
    tmdbMatched = true,
    tmdbId = tmdbId,
  )

  private val youtube = app("youtube", "YouTube")
  private val twitch = app("twitch", "Twitch")
  private val kick = app("kick", "Kick")
  private val nuvio = app("nuvio", "Nuvio")
  private val spotify = app("pkg:com.spotify.tv", "Spotify")
  private val netflix = app("netflix", "Netflix")

  @Test
  fun youtubeActiveAndIdleUsesNowSequence() {
    val items = listOf(ownImageItem("yt1", "youtube", openAppOnly = true))
    assertEquals(IdleCinemaSource.NOW, CinemaSequenceRules.idleCinemaSource(youtube, items, tmdbPlatformIds))
    assertFalse(CinemaSequenceRules.isChannelCinemaEligible(youtube, items, tmdbPlatformIds))
  }

  @Test
  fun twitchAndKickActiveAndIdleUseNowSequence() {
    val twItems = listOf(ownImageItem("tw1", "twitch", openAppOnly = true))
    val kickItems = listOf(ownImageItem("kk1", "kick", openAppOnly = true))
    assertEquals(IdleCinemaSource.NOW, CinemaSequenceRules.idleCinemaSource(twitch, twItems, tmdbPlatformIds))
    assertEquals(IdleCinemaSource.NOW, CinemaSequenceRules.idleCinemaSource(kick, kickItems, tmdbPlatformIds))
  }

  @Test
  fun youtubeFallingBackToTvProviderItemsStillUsesNow() {
    // no API key: the app's own TV-channel items are shown, but YouTube is not a setup-offerable TMDB platform
    val items = listOf(ownImageItem("tv_1", "youtube", openAppOnly = false))
    assertEquals(IdleCinemaSource.NOW, CinemaSequenceRules.idleCinemaSource(youtube, items, tmdbPlatformIds))
  }

  @Test
  fun spotifyAndNuvioOwnImageChannelsUseNowSequence() {
    val spotifyItems = listOf(
      ownImageItem("sp1", "pkg:com.spotify.tv", openAppOnly = false).copy(ownImageCropAspectRatio = 1f),
    )
    val nuvioItems = listOf(ownImageItem("nv1", "nuvio", openAppOnly = false))
    assertEquals(IdleCinemaSource.NOW, CinemaSequenceRules.idleCinemaSource(spotify, spotifyItems, tmdbPlatformIds))
    assertEquals(IdleCinemaSource.NOW, CinemaSequenceRules.idleCinemaSource(nuvio, nuvioItems, tmdbPlatformIds))
    // Even if a non-TMDB app's channel contains a TMDB-shaped item, it is not a TMDB platform of provider_map
    assertEquals(IdleCinemaSource.NOW, CinemaSequenceRules.idleCinemaSource(spotify, listOf(nowItem("sp_tmdb")), tmdbPlatformIds))
  }

  @Test
  fun nowAndTmdbChannelsWithEligibleItemsKeepTheirOwnSequence() {
    assertEquals(
      IdleCinemaSource.ACTIVE_SEQUENCE,
      CinemaSequenceRules.idleCinemaSource(null, listOf(nowItem("a")), tmdbPlatformIds),
    )
    assertEquals(
      IdleCinemaSource.ACTIVE_SEQUENCE,
      CinemaSequenceRules.idleCinemaSource(netflix, listOf(nowItem("a")), tmdbPlatformIds),
    )
    // TMDB platform whose channel only has non-TMDB items falls back to Now
    val nonTmdbItems = listOf(ownImageItem("nf_tv", "netflix", openAppOnly = false))
    assertEquals(
      IdleCinemaSource.NOW,
      CinemaSequenceRules.idleCinemaSource(netflix, nonTmdbItems, tmdbPlatformIds),
    )
  }

  @Test
  fun dockCanStartCinemaOnNowFramesFromNonTmdbAppsEvenWithoutOwnItems() {
    val now = listOf(nowItem("a"), nowItem("b"))
    // YouTube focused in the dock, its preview items present: cinema starts on Now's frames
    assertTrue(
      CinemaSequenceRules.canStartCinemaFromDock(
        youtube,
        listOf(ownImageItem("yt1", "youtube", true)),
        activeSequence = emptyList(),
        nowItems = now,
        tmdbPlatformIds = tmdbPlatformIds,
      ),
    )
    // ... and needs Now's frames, not YouTube's
    assertFalse(
      CinemaSequenceRules.canStartCinemaFromDock(
        youtube,
        listOf(ownImageItem("yt1", "youtube", true)),
        activeSequence = emptyList(),
        nowItems = emptyList(),
        tmdbPlatformIds = tmdbPlatformIds,
      ),
    )
  }

  @Test
  fun dockOnSpotifyUsesNowAndTmdbPlatformUsesOwnItemsOrFallsBackToNowWhenEmpty() {
    val spotifyItems = listOf(ownImageItem("sp1", "pkg:com.spotify.tv", false))
    val netflixItems = listOf(nowItem("nf1"))
    // Spotify own-image items never enter cinema; needs Now's frames
    assertFalse(
      CinemaSequenceRules.canStartCinemaFromDock(
        spotify,
        spotifyItems,
        emptyList(),
        nowItems = emptyList(),
        tmdbPlatformIds = tmdbPlatformIds,
      ),
    )
    assertTrue(
      CinemaSequenceRules.canStartCinemaFromDock(
        spotify,
        spotifyItems,
        emptyList(),
        nowItems = listOf(nowItem("a")),
        tmdbPlatformIds = tmdbPlatformIds,
      ),
    )
    assertEquals(IdleCinemaSource.NOW, CinemaSequenceRules.idleCinemaSource(spotify, emptyList(), tmdbPlatformIds))
    assertTrue(
      CinemaSequenceRules.canStartCinemaFromDock(
        spotify,
        emptyList(),
        emptyList(),
        nowItems = listOf(nowItem("a")),
        tmdbPlatformIds = tmdbPlatformIds,
      ),
    )
    assertFalse(
      CinemaSequenceRules.canStartCinemaFromDock(
        spotify,
        emptyList(),
        listOf(nowItem("a")),
        nowItems = emptyList(),
        tmdbPlatformIds = tmdbPlatformIds,
      ),
    )
    // TMDB platform starts on its own eligible items even if Now is empty; falls back to Now when empty
    assertTrue(
      CinemaSequenceRules.canStartCinemaFromDock(
        netflix,
        netflixItems,
        emptyList(),
        nowItems = emptyList(),
        tmdbPlatformIds = tmdbPlatformIds,
      ),
    )
    assertTrue(
      CinemaSequenceRules.canStartCinemaFromDock(
        netflix,
        emptyList(),
        emptyList(),
        nowItems = listOf(nowItem("a")),
        tmdbPlatformIds = tmdbPlatformIds,
      ),
    )
    assertTrue(
      CinemaSequenceRules.canStartCinemaFromDock(
        null,
        emptyList(),
        listOf(nowItem("a")),
        tmdbPlatformIds = tmdbPlatformIds,
      ),
    )
  }

  // --- Item 24 ---

  @Test
  fun cinemaDevelopAndZoomMatchTheFullBleedFrames() {
    assertEquals(3450, OwnImageCinemaRules.CINEMA_DEVELOP_MS)
    assertEquals(11_300, OwnImageCinemaRules.zoomDurationMs(frameAlreadyShownOnEntry = false))
    assertEquals(10_000, OwnImageCinemaRules.zoomDurationMs(frameAlreadyShownOnEntry = true))
    assertEquals(1.00f, OwnImageCinemaRules.zoomScale(1f, 0f), 1e-5f)
    assertEquals(1.04f, OwnImageCinemaRules.zoomScale(1f, 0.5f), 1e-5f)
    assertEquals(1.08f, OwnImageCinemaRules.zoomScale(1f, 1f), 1e-5f)
    assertEquals(1.08f, OwnImageCinemaRules.zoomScale(1f, 7f), 1e-5f)
  }

  @Test
  fun zoomCentersOnTheLogoRegionOrTheImageCenter() {
    val (x, y) = OwnImageCinemaRules.zoomPivot(DesignRect(0.5f, 0.6f, 0.3f, 0.2f))
    assertEquals(0.65f, x, 1e-5f)
    assertEquals(0.70f, y, 1e-5f)
    assertEquals(0.5f to 0.5f, OwnImageCinemaRules.zoomPivot(null))
    assertEquals(0.5f to 0.5f, OwnImageCinemaRules.zoomPivot(DesignRect(0.1f, 0.1f, 0f, 0f)))
  }
}
