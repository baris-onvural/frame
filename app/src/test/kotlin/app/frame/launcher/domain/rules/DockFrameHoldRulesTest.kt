package app.frame.launcher.domain.rules

import app.frame.launcher.data.model.AppEntry
import app.frame.launcher.data.model.MediaItem
import org.junit.Assert.assertEquals
import org.junit.Test

class DockFrameHoldRulesTest {

  private fun app(id: String) = AppEntry(
    id = id,
    name = id,
    role = "",
    packageName = "pkg.$id",
    logoPath = null,
    installed = true,
  )

  private fun item(id: String, ownUrl: String? = null) = MediaItem(
    id = id,
    title = id,
    kind = if (ownUrl != null) "live" else "movie",
    year = "2026",
    genre = "",
    dur = "",
    backdropPath = if (ownUrl == null) "/bd_$id.jpg" else "",
    line = "",
    logoPath = null,
    link = "",
    tmdbMatched = ownUrl == null,
    ownImageUrl = ownUrl,
  )

  private fun preview(id: String, ownUrl: String? = null): DockFrameTarget.Preview {
    val media = item(id, ownUrl)
    return DockFrameTarget.Preview(
      item = media,
      backdropPath = CinemaSequenceRules.resolveBackdropPath(media),
      isOwnImage = ownUrl != null,
    )
  }

  @Test
  fun emptyToPreview_keepsEmptyOverlayUntilNewAppsFirstImageDecoded() {
    val spotify = DockFrameTarget.Empty(app("spotify"))
    val twitch = preview("tw1", ownUrl = "https://twitch.tv/stream1.jpg")

    // Twitch image not yet decoded: Spotify's empty overlay must stay visible
    assertEquals(
      spotify,
      DockFrameHoldRules.resolve(
        current = spotify,
        focused = twitch,
        isTargetReady = false,
        displayedBackdropPath = null,
      ),
    )

    // Once Twitch's image is decoded: switches to Twitch so normal dip/develop reveals it
    assertEquals(
      twitch,
      DockFrameHoldRules.resolve(
        current = spotify,
        focused = twitch,
        isTargetReady = true,
        displayedBackdropPath = null,
      ),
    )
  }

  @Test
  fun emptyToPreview_advancesIfDecodeFailsSoEmptyOverlayDoesNotHang() {
    val spotify = DockFrameTarget.Empty(app("spotify"))
    val twitch = preview("tw1", ownUrl = "https://twitch.tv/stream1.jpg")

    assertEquals(
      twitch,
      DockFrameHoldRules.resolve(
        current = spotify,
        focused = twitch,
        isTargetReady = false,
        targetLoadFailed = true,
        displayedBackdropPath = null,
      ),
    )
  }

  @Test
  fun previewToPreview_keepsPreviousAppPreviewUntilNextImageDecoded() {
    val netflix = preview("nf1")
    val max = preview("max1")

    // Next app's image not yet decoded while previous preview is on screen -> keep previous
    assertEquals(
      netflix,
      DockFrameHoldRules.resolve(
        current = netflix,
        focused = max,
        isTargetReady = false,
        displayedBackdropPath = netflix.backdropPath,
      ),
    )

    // Next app's image decoded -> switch to next app for normal dip
    assertEquals(
      max,
      DockFrameHoldRules.resolve(
        current = netflix,
        focused = max,
        isTargetReady = true,
        displayedBackdropPath = netflix.backdropPath,
      ),
    )
  }

  @Test
  fun previewToEmpty_andEmptyToEmpty_switchImmediately() {
    val netflix = preview("nf1")
    val spotify = DockFrameTarget.Empty(app("spotify"))
    val tidal = DockFrameTarget.Empty(app("tidal"))

    assertEquals(
      spotify,
      DockFrameHoldRules.resolve(
        current = netflix,
        focused = spotify,
        isTargetReady = false,
        displayedBackdropPath = netflix.backdropPath,
      ),
    )

    assertEquals(
      tidal,
      DockFrameHoldRules.resolve(
        current = spotify,
        focused = tidal,
        isTargetReady = false,
        displayedBackdropPath = null,
      ),
    )
  }

  @Test
  fun fastPressMidDip_neverRevealsSkippedIntermediateApp() {
    val appA = preview("a1")
    val appB = preview("b1")
    val appC = preview("c1")

    // Moved A -> B (ready), dip started fading out A so displayedBackdropPath is still A (or null)
    // Before B is ever shown, user moves to C (not decoded yet): must advance to C so B is never revealed
    assertEquals(
      appC,
      DockFrameHoldRules.resolve(
        current = appB,
        focused = appC,
        isTargetReady = false,
        displayedBackdropPath = appA.backdropPath,
      ),
    )
    assertEquals(
      appC,
      DockFrameHoldRules.resolve(
        current = appB,
        focused = appC,
        isTargetReady = false,
        displayedBackdropPath = null,
      ),
    )
  }

  @Test
  fun fastPressFromEmpty_beforeDecodeCompletes_staysOnEmptyThenOpensFinalTarget() {
    val spotify = DockFrameTarget.Empty(app("spotify"))
    val appB = preview("b1")
    val appC = preview("c1")

    val afterB = DockFrameHoldRules.resolve(
      current = spotify,
      focused = appB,
      isTargetReady = false,
      displayedBackdropPath = null,
    )
    assertEquals(spotify, afterB)

    val afterC = DockFrameHoldRules.resolve(
      current = afterB,
      focused = appC,
      isTargetReady = false,
      displayedBackdropPath = null,
    )
    assertEquals(spotify, afterC)

    val afterCReady = DockFrameHoldRules.resolve(
      current = afterC,
      focused = appC,
      isTargetReady = true,
      displayedBackdropPath = null,
    )
    assertEquals(appC, afterCReady)
  }
}
