package app.frame.launcher.ui.trailer

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TrailerPlayerTest {

  @Test
  fun summaryLanguageMapsToExpectedYouTubeLanguageCode() {
    assertEquals("en", resolveSummaryLanguageCode(null))
    assertEquals("en", resolveSummaryLanguageCode(""))
    assertEquals("en", resolveSummaryLanguageCode("global"))
    assertEquals("en", resolveSummaryLanguageCode("GLOBAL"))
    assertEquals("en", resolveSummaryLanguageCode("original"))
    assertEquals("tr", resolveSummaryLanguageCode("tr"))
    assertEquals("tr", resolveSummaryLanguageCode("TR"))
    assertEquals("de", resolveSummaryLanguageCode("de"))
    assertEquals("pt-BR", resolveSummaryLanguageCode("pt_br"))
  }

  @Test
  fun playerParamsAndEmbedUrlIncludeSection816Parameters() {
    val params = buildTrailerPlayerParams(videoKey = "dQw4w9WgXcQ", summaryLanguage = "tr")
    assertEquals("dQw4w9WgXcQ", params.videoId)
    assertEquals(1, params.autoplay)
    assertEquals(1, params.mute)
    assertEquals(0, params.controls)
    assertEquals(0, params.rel)
    assertEquals(1, params.playsinline)
    assertEquals(3, params.ivLoadPolicy)
    assertEquals("tr", params.hl)
    assertEquals("tr", params.ccLangPref)
    assertEquals("https://app.frame.launcher", params.origin)
    assertEquals("https://app.frame.launcher", params.widgetReferrer)

    val queryMap = params.toQueryParamsMap()
    assertEquals("1", queryMap["autoplay"])
    assertEquals("1", queryMap["mute"])
    assertEquals("0", queryMap["controls"])
    assertEquals("0", queryMap["rel"])
    assertEquals("1", queryMap["playsinline"])
    assertEquals("3", queryMap["iv_load_policy"])
    assertEquals("tr", queryMap["hl"])
    assertEquals("tr", queryMap["cc_lang_pref"])
    assertEquals("https://app.frame.launcher", queryMap["origin"])
    assertEquals("https://app.frame.launcher", queryMap["widget_referrer"])

    val url = buildTrailerEmbedUrl(params)
    assertTrue(url.startsWith("https://www.youtube-nocookie.com/embed/dQw4w9WgXcQ?"))
    assertTrue(url.contains("autoplay=1"))
    assertTrue(url.contains("mute=1"))
    assertTrue(url.contains("controls=0"))
    assertTrue(url.contains("rel=0"))
    assertTrue(url.contains("playsinline=1"))
    assertTrue(url.contains("iv_load_policy=3"))
    assertTrue(url.contains("hl=tr"))
    assertTrue(url.contains("cc_lang_pref=tr"))
    assertTrue(url.contains("origin=https%3A%2F%2Fapp.frame.launcher"))
    assertTrue(url.contains("widget_referrer=https%3A%2F%2Fapp.frame.launcher"))
  }

  @Test
  fun playerHtmlUsesNocookieHostApiAndJsBridgeWithEscaping() {
    val params = buildTrailerPlayerParams(videoKey = "bdJKm68_w1g", summaryLanguage = "global")
    val html = buildTrailerPlayerHtml(params)

    assertEquals("https://app.frame.launcher/", TrailerPlayerSpec.BASE_URL)
    assertEquals("https://app.frame.launcher", TrailerPlayerSpec.ORIGIN)
    assertTrue(html.contains("<meta name=\"referrer\" content=\"strict-origin-when-cross-origin\">"))
    assertTrue(html.contains("https://www.youtube.com/iframe_api"))
    assertTrue(html.contains("<iframe"))
    assertTrue(html.contains("https://www.youtube-nocookie.com/embed/bdJKm68_w1g?"))
    assertTrue(html.contains("autoplay=1"))
    assertTrue(html.contains("mute=1"))
    assertTrue(html.contains("controls=0"))
    assertTrue(html.contains("rel=0"))
    assertTrue(html.contains("playsinline=1"))
    assertTrue(html.contains("iv_load_policy=3"))
    assertTrue(html.contains("hl=en"))
    assertTrue(html.contains("cc_lang_pref=en"))
    assertTrue(html.contains("origin=https%3A%2F%2Fapp.frame.launcher"))
    assertTrue(html.contains("widget_referrer=https%3A%2F%2Fapp.frame.launcher"))
    assertTrue(html.contains("window.FrameTrailerBridge.onApiReady()"))
    assertTrue(html.contains("window.FrameTrailerBridge.onReady()"))
    assertTrue(html.contains("window.FrameTrailerBridge.onStateChange(event.data)"))
    assertTrue(html.contains("window.FrameTrailerBridge.onError(event.data)"))
    assertTrue(html.contains("window.FrameTrailerBridge.onAutoplayBlocked()"))
    assertTrue(html.contains("window.FrameTrailerBridge.onPlaybackQualityChange(String(event.data))"))
    assertTrue(html.contains("function frameSetPlaying(shouldPlay)"))
    assertTrue(html.contains("function frameSeekBy(deltaSeconds)"))
    assertTrue(html.contains("function frameUnmute()"))
    assertTrue(html.contains("player.unMute(); player.setVolume(100);"))

    val unsafeParams = buildTrailerPlayerParams(videoKey = "a\"b<script>", summaryLanguage = "tr")
    val safeHtml = buildTrailerPlayerHtml(unsafeParams)
    assertFalse(safeHtml.contains("a\"b<script>"))
    assertTrue(safeHtml.contains("a%22b%3Cscript%3E"))
  }

  @Test
  fun startTimeoutFailsOnlyWhenNotPlayingAfterEightSeconds() {
    assertEquals(8_000L, TrailerPlayerSpec.START_TIMEOUT_MS)
    assertFalse(shouldFailTrailerStart(hasStartedPlaying = false, elapsedMs = 0L))
    assertFalse(shouldFailTrailerStart(hasStartedPlaying = false, elapsedMs = 7_999L))
    assertTrue(shouldFailTrailerStart(hasStartedPlaying = false, elapsedMs = 8_000L))
    assertFalse(shouldFailTrailerStart(hasStartedPlaying = true, elapsedMs = 30_000L))
    // Not ready yet: the 8 s window has not started; absolute cap applies.
    assertFalse(shouldFailTrailerStart(false, elapsedMs = 39_999L, sinceReadyMs = null))
    assertTrue(shouldFailTrailerStart(false, elapsedMs = 40_000L, sinceReadyMs = null))
    // Ready late: window counts from ready.
    assertFalse(shouldFailTrailerStart(false, elapsedMs = 12_000L, sinceReadyMs = 7_999L))
    assertTrue(shouldFailTrailerStart(false, elapsedMs = 12_000L, sinceReadyMs = 8_000L))
  }

  @Test
  fun syntheticTapsFireAfterReadyAtEightHundredMsAndTwoPointFiveSeconds() {
    val none = TrailerPlayerSpec.YT_STATE_NONE
    assertFalse(shouldSendSyntheticTap(none, 799L, tapsSent = 0))
    assertTrue(shouldSendSyntheticTap(none, 800L, tapsSent = 0))
    assertFalse(shouldSendSyntheticTap(none, 2_499L, tapsSent = 1))
    assertTrue(shouldSendSyntheticTap(TrailerPlayerSpec.YT_STATE_UNSTARTED, 2_500L, tapsSent = 1))
    assertTrue(shouldSendSyntheticTap(TrailerPlayerSpec.YT_STATE_PAUSED, 2_500L, tapsSent = 1))
    assertFalse(shouldSendSyntheticTap(none, 9_000L, tapsSent = 2))
    assertFalse(shouldSendSyntheticTap(TrailerPlayerSpec.YT_STATE_PLAYING, 3_000L, tapsSent = 0))
    assertFalse(shouldSendSyntheticTap(TrailerPlayerSpec.YT_STATE_BUFFERING, 3_000L, tapsSent = 1))
  }

  @Test
  fun loadByIdOnlyWhenStillUnstartedAfterReady() {
    assertFalse(shouldLoadVideoById(TrailerPlayerSpec.YT_STATE_UNSTARTED, 1_499L, false))
    assertTrue(shouldLoadVideoById(TrailerPlayerSpec.YT_STATE_UNSTARTED, 1_500L, false))
    assertTrue(shouldLoadVideoById(TrailerPlayerSpec.YT_STATE_NONE, 1_500L, false))
    assertFalse(shouldLoadVideoById(TrailerPlayerSpec.YT_STATE_CUED, 5_000L, false))
    assertFalse(shouldLoadVideoById(TrailerPlayerSpec.YT_STATE_UNSTARTED, 5_000L, true))
  }

  @Test
  fun hostSwitchOnceAfterTapsAndStillNotPlaying() {
    val st = TrailerPlayerSpec.YT_STATE_UNSTARTED
    assertFalse(shouldSwitchEmbedHost(st, 4_499L, 2, false))
    assertTrue(shouldSwitchEmbedHost(st, 4_500L, 2, false))
    assertFalse(shouldSwitchEmbedHost(st, 9_000L, 1, false))
    assertFalse(shouldSwitchEmbedHost(st, 9_000L, 2, true))
    assertFalse(shouldSwitchEmbedHost(TrailerPlayerSpec.YT_STATE_BUFFERING, 9_000L, 2, false))
    val alt = buildTrailerEmbedUrl(buildTrailerPlayerParams("abc", "en").copy(host = TrailerPlayerSpec.ALT_HOST))
    assertTrue(alt.startsWith("https://www.youtube.com/embed/abc?"))
    assertTrue(alt.contains("origin=https%3A%2F%2Fapp.frame.launcher"))
  }

  @Test
  fun keyMappingMatchesSection816RemoteControls() {
    assertEquals(TrailerKeyAction.TOGGLE_PAUSE, mapTrailerKeyCode(KeyEvent.KEYCODE_DPAD_CENTER))
    assertEquals(TrailerKeyAction.TOGGLE_PAUSE, mapTrailerKeyCode(KeyEvent.KEYCODE_ENTER))
    assertEquals(TrailerKeyAction.TOGGLE_PAUSE, mapTrailerKeyCode(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE))

    assertEquals(TrailerKeyAction.SEEK_BACKWARD, mapTrailerKeyCode(KeyEvent.KEYCODE_DPAD_LEFT))
    assertEquals(TrailerKeyAction.SEEK_BACKWARD, mapTrailerKeyCode(KeyEvent.KEYCODE_MEDIA_REWIND))

    assertEquals(TrailerKeyAction.SEEK_FORWARD, mapTrailerKeyCode(KeyEvent.KEYCODE_DPAD_RIGHT))
    assertEquals(TrailerKeyAction.SEEK_FORWARD, mapTrailerKeyCode(KeyEvent.KEYCODE_MEDIA_FAST_FORWARD))

    assertEquals(TrailerKeyAction.CLOSE, mapTrailerKeyCode(KeyEvent.KEYCODE_BACK))
    assertEquals(TrailerKeyAction.CLOSE, mapTrailerKeyCode(KeyEvent.KEYCODE_ESCAPE))

    assertEquals(TrailerKeyAction.SHOW_HINT_ONLY, mapTrailerKeyCode(KeyEvent.KEYCODE_DPAD_UP))
    assertEquals(TrailerKeyAction.SHOW_HINT_ONLY, mapTrailerKeyCode(KeyEvent.KEYCODE_DPAD_DOWN))
    assertEquals(TrailerKeyAction.SHOW_HINT_ONLY, mapTrailerKeyCode(KeyEvent.KEYCODE_MENU))

    assertTrue(isTrailerSystemPassthroughKey(KeyEvent.KEYCODE_VOLUME_UP))
    assertTrue(isTrailerSystemPassthroughKey(KeyEvent.KEYCODE_VOLUME_DOWN))
    assertTrue(isTrailerSystemPassthroughKey(KeyEvent.KEYCODE_VOLUME_MUTE))
    assertFalse(isTrailerSystemPassthroughKey(KeyEvent.KEYCODE_DPAD_CENTER))
    assertFalse(isTrailerSystemPassthroughKey(KeyEvent.KEYCODE_BACK))
  }

  @Test
  fun trailerFrameGeometryUsesCenteredCinemaWidthAndSixteenByNineVideo() {
    val rect = trailerFrameRect(1920f, 1080f)
    assertEquals(211.2f, rect.left, 0.01f)
    assertEquals(118.8f, rect.top, 0.01f)
    assertEquals(1497.6f, rect.width, 0.01f)
    assertEquals(842.4f, rect.height, 0.01f)
  }

  @Test
  fun trailerTimeUsesElapsedDurationAsMmSs() {
    assertEquals("00:00", formatTrailerTime(0.0))
    assertEquals("00:42", formatTrailerTime(42.9))
    assertEquals("02:31", formatTrailerTime(151.0))
    assertEquals("00:00", formatTrailerTime(Double.NaN))
  }
}
