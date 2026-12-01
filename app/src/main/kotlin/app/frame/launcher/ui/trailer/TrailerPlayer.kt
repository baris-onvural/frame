package app.frame.launcher.ui.trailer

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.os.Debug
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.annotation.Keep
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import app.frame.launcher.ui.backdrop.BackdropManager
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.tv.material3.Text
import app.frame.launcher.R
import app.frame.launcher.data.LanguagePreferencesRules
import app.frame.launcher.data.model.MediaItem
import app.frame.launcher.domain.rules.CinemaSlateRules
import app.frame.launcher.domain.rules.LocalUiLanguage
import app.frame.launcher.ui.components.Overlay
import app.frame.launcher.ui.components.OverlayKind
import app.frame.launcher.ui.components.ScreenHint
import app.frame.launcher.ui.theme.FrameColors
import app.frame.launcher.ui.theme.FrameMotion
import app.frame.launcher.ui.theme.FrameTypography
import app.frame.launcher.ui.theme.pxToDp
import app.frame.launcher.ui.theme.rememberReducedMotion
import java.net.URLEncoder
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * §8.16 In-Frame YouTube IFrame trailer player constants and pure decision rules.
 */
object TrailerPlayerSpec {
  const val TAG = "FrameTrailer"
  const val HOST = "https://www.youtube-nocookie.com"
  const val ALT_HOST = "https://www.youtube.com"
  const val ORIGIN = "https://app.frame.launcher"
  const val BASE_URL = "https://app.frame.launcher/"
  const val IFRAME_API_URL = "https://www.youtube.com/iframe_api"
  /** No PLAYING state within this window after the player opens -> product Notice + close. */
  const val START_TIMEOUT_MS = 8_000L
  /** Absolute cap from open, covering a slow WebView/IFrame API load before onReady. */
  const val LOAD_CAP_MS = 40_000L
  /** Synthetic taps (ms after onReady) while the state is not PLAYING/BUFFERING. */
  val TAP_TIMES_AFTER_READY_MS = longArrayOf(800L, 2_500L)
  /** Still UNSTARTED this long after onReady -> loadVideoById instead of playVideo. */
  const val LOAD_BY_ID_AFTER_READY_MS = 1_500L
  /** All taps done and still not playing this long after onReady -> switch to the alternate embed host. */
  const val HOST_SWITCH_AFTER_READY_MS = 4_500L
  const val HINT_AUTO_HIDE_MS = 3_000L
  const val SEEK_STEP_SECONDS = 10
  const val JS_BRIDGE_NAME = "FrameTrailerBridge"
  const val PREWARM_BRIDGE_NAME = "FrameTrailerPrewarmBridge"
  /** Engine prewarm gives up waiting for `onYouTubeIframeAPIReady` after this long, then destroys its WebView. */
  const val PREWARM_TIMEOUT_MS = 10_000L

  const val YT_STATE_NONE = -2
  const val YT_STATE_UNSTARTED = -1
  const val YT_STATE_ENDED = 0
  const val YT_STATE_PLAYING = 1
  const val YT_STATE_PAUSED = 2
  const val YT_STATE_BUFFERING = 3
  const val YT_STATE_CUED = 5

  fun ytStateName(state: Int): String = when (state) {
    YT_STATE_UNSTARTED -> "UNSTARTED(-1)"
    YT_STATE_ENDED -> "ENDED(0)"
    YT_STATE_PLAYING -> "PLAYING(1)"
    YT_STATE_PAUSED -> "PAUSED(2)"
    YT_STATE_BUFFERING -> "BUFFERING(3)"
    YT_STATE_CUED -> "CUED(5)"
    else -> "UNKNOWN($state)"
  }
}

/**
 * §8.16 End and Back: still + player muted and paused -> regular cinema exit (§5.2) from the still ->
 * WebView destroyed once the exit has finished (nothing heavy at the cut).
 */
object TrailerExitRules {
  val SEQUENCE = listOf("still", "mutePause", "snapCinema", "dropOverlay", "exitCinema", "destroyWebView")

  /** Every way a trailer can close; all but UNAVAILABLE (error Notice) go through the still -> exit sequence. */
  enum class CloseSource { BACK_KEY, BACK_HANDLER, ENDED, ON_STOP, UNAVAILABLE }

  fun usesExitSequence(source: CloseSource): Boolean = source != CloseSource.UNAVAILABLE

  enum class DestroyTiming { NOW, AFTER_EXIT }

  /** Screen-off / activity stop (and the error Notice, nothing animates) destroy at once; the rest after the exit. */
  fun destroyTiming(source: CloseSource): DestroyTiming = when (source) {
    CloseSource.ON_STOP, CloseSource.UNAVAILABLE -> DestroyTiming.NOW
    CloseSource.BACK_KEY, CloseSource.BACK_HANDLER, CloseSource.ENDED -> DestroyTiming.AFTER_EXIT
  }

  fun runsCinemaExit(fromSearch: Boolean, hasReelItems: Boolean, hasCurrentItem: Boolean): Boolean =
    !fromSearch && hasReelItems && hasCurrentItem
}

data class TrailerFrameRect(val left: Float, val top: Float, val width: Float, val height: Float)

fun trailerFrameRect(screenWidth: Float, screenHeight: Float, frameScale: Float = 0.78f): TrailerFrameRect {
  val width = screenWidth * frameScale
  val height = width * 9f / 16f
  return TrailerFrameRect((screenWidth - width) / 2f, (screenHeight - height) / 2f, width, height)
}

fun formatTrailerTime(seconds: Double): String {
  val total = seconds.takeIf { it.isFinite() && it > 0.0 }?.toInt() ?: 0
  return String.format(Locale.US, "%02d:%02d", total / 60, total % 60)
}

enum class TrailerKeyAction {
  TOGGLE_PAUSE,
  SEEK_BACKWARD,
  SEEK_FORWARD,
  CLOSE,
  SHOW_HINT_ONLY,
}

data class TrailerPlayerParams(
  val videoId: String,
  val autoplay: Int = 1,
  val mute: Int = 1,
  val controls: Int = 0,
  val rel: Int = 0,
  val playsinline: Int = 1,
  val ivLoadPolicy: Int = 3,
  val hl: String,
  val ccLangPref: String,
  val origin: String = TrailerPlayerSpec.ORIGIN,
  val widgetReferrer: String = TrailerPlayerSpec.ORIGIN,
  val enableJsApi: Int = 1,
  val host: String = TrailerPlayerSpec.HOST,
) {
  fun toQueryParamsMap(): Map<String, String> = linkedMapOf(
    "autoplay" to autoplay.toString(),
    "mute" to mute.toString(),
    "controls" to controls.toString(),
    "rel" to rel.toString(),
    "playsinline" to playsinline.toString(),
    "iv_load_policy" to ivLoadPolicy.toString(),
    "hl" to hl,
    "cc_lang_pref" to ccLangPref,
    "origin" to origin,
    "widget_referrer" to widgetReferrer,
    "enablejsapi" to enableJsApi.toString(),
  )
}

/**
 * Resolves Frame's Summary language preference (§8.12.3) into a YouTube `hl` / `cc_lang_pref` tag.
 */
fun resolveSummaryLanguageCode(summaryLanguage: String?): String {
  val clean = summaryLanguage?.trim().orEmpty()
  if (clean.isEmpty() ||
    clean.equals(LanguagePreferencesRules.LANG_GLOBAL, ignoreCase = true) ||
    clean.equals(LanguagePreferencesRules.LANG_ORIGINAL, ignoreCase = true)
  ) {
    return "en"
  }
  val parts = clean.replace('_', '-').split('-').filter { it.isNotBlank() }
  if (parts.isEmpty()) return "en"
  val primary = parts[0].lowercase(Locale.US)
  return if (parts.size >= 2) {
    "$primary-${parts[1].uppercase(Locale.US)}"
  } else {
    primary
  }
}

fun buildTrailerPlayerParams(
  videoKey: String,
  summaryLanguage: String?,
): TrailerPlayerParams {
  val lang = resolveSummaryLanguageCode(summaryLanguage)
  return TrailerPlayerParams(
    videoId = videoKey.trim(),
    hl = lang,
    ccLangPref = lang,
  )
}

fun buildTrailerEmbedUrl(params: TrailerPlayerParams): String {
  val encodedId = URLEncoder.encode(params.videoId, Charsets.UTF_8.name())
  val query = params.toQueryParamsMap().entries.joinToString("&") { (k, v) ->
    "${URLEncoder.encode(k, Charsets.UTF_8.name())}=${URLEncoder.encode(v, Charsets.UTF_8.name())}"
  }
  return "${params.host}/embed/$encodedId?$query"
}

internal fun jsStringLiteral(raw: String): String {
  val sb = StringBuilder(raw.length + 2)
  sb.append('"')
  for (ch in raw) {
    when (ch) {
      '\\' -> sb.append("\\\\")
      '"' -> sb.append("\\\"")
      '\'' -> sb.append("\\'")
      '\n' -> sb.append("\\n")
      '\r' -> sb.append("\\r")
      '\t' -> sb.append("\\t")
      '<' -> sb.append("\\u003C")
      '>' -> sb.append("\\u003E")
      '&' -> sb.append("\\u0026")
      else -> sb.append(ch)
    }
  }
  sb.append('"')
  return sb.toString()
}

fun buildTrailerPlayerHtml(params: TrailerPlayerParams): String {
  val embedUrlJs = buildTrailerEmbedUrl(params)
    .replace("&", "&amp;")
    .replace("\"", "&quot;")
  val apiUrlJs = jsStringLiteral(TrailerPlayerSpec.IFRAME_API_URL)
  val bridgeName = TrailerPlayerSpec.JS_BRIDGE_NAME

  return """
<!DOCTYPE html>
<html>
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no">
<meta name="referrer" content="strict-origin-when-cross-origin">
<link rel="preconnect" href="https://www.youtube.com">
<link rel="preconnect" href="https://www.youtube-nocookie.com">
<style>
  html, body {
    margin: 0;
    padding: 0;
    width: 100%;
    height: 100%;
    background: #000000;
    overflow: hidden;
  }
  #player {
    position: fixed;
    inset: 0;
    width: 100%;
    height: 100%;
    border: 0;
    background: #000000;
  }
</style>
</head>
<body>
<iframe
  id="player"
  src="$embedUrlJs"
  allow="autoplay; encrypted-media; fullscreen"
  referrerpolicy="strict-origin-when-cross-origin"
  allowfullscreen></iframe>
<script>
  var player = null;
  function onYouTubeIframeAPIReady() {
    if (window.$bridgeName) {
      window.$bridgeName.onApiReady();
    }
    try {
      player = new YT.Player('player', {
        events: {
          onReady: function(event) {
            if (window.$bridgeName) {
              window.$bridgeName.onReady();
            }
            try { event.target.mute(); } catch (e) {}
          },
          onStateChange: function(event) {
            if (window.$bridgeName) {
              window.$bridgeName.onStateChange(event.data);
            }
          },
          onError: function(event) {
            if (window.$bridgeName) {
              window.$bridgeName.onError(event.data);
            }
          },
          onAutoplayBlocked: function(event) {
            if (window.$bridgeName) {
              window.$bridgeName.onAutoplayBlocked();
            }
          },
          onPlaybackQualityChange: function(event) {
            if (window.$bridgeName) {
              window.$bridgeName.onPlaybackQualityChange(String(event.data));
            }
          }
        }
      });
      window.setInterval(function() {
        if (!player || !window.$bridgeName) return;
        try {
          if (typeof player.getPlayerState === 'function') { window.$bridgeName.onPoll(player.getPlayerState()); }
        } catch (e) {}
        try { window.$bridgeName.onTime(player.getCurrentTime() || 0, player.getDuration() || 0); } catch (e) {}
      }, 500);
    } catch (e) {
      console.error('YT.Player init error: ' + e);
      if (window.$bridgeName) {
        window.$bridgeName.onApiLoadError();
      }
    }
  }
  function frameSetPlaying(shouldPlay) {
    if (!player) return;
    try {
      if (shouldPlay) {
        player.playVideo();
      } else {
        player.pauseVideo();
      }
    } catch (e) {}
  }
  function frameSeekBy(deltaSeconds) {
    if (!player || typeof player.getCurrentTime !== 'function') return;
    try {
      var current = Number(player.getCurrentTime()) || 0;
      var duration = (typeof player.getDuration === 'function') ? (Number(player.getDuration()) || 0) : 0;
      var target = Math.max(0, current + deltaSeconds);
      if (duration > 0) {
        target = Math.min(duration, target);
      }
      player.seekTo(target, true);
    } catch (e) {}
  }
  function frameActivate() {
    if (!player) return;
    try { player.playVideo(); } catch (e) {}
  }
  function frameLoadById(videoId) {
    if (!player) return;
    try { player.loadVideoById({videoId: videoId, startSeconds: 0}); } catch (e) {}
  }
  function frameUnmute() {
    if (!player) return;
    try { player.unMute(); player.setVolume(100); } catch (e) {}
  }
  function frameDeactivate() {
    if (!player) return;
    try { player.mute(); player.pauseVideo(); } catch (e) {}
  }
  (function loadApi() {
    var tag = document.createElement('script');
    tag.src = $apiUrlJs;
    tag.onerror = function() {
      console.error('Failed to load YouTube iframe_api script');
      if (window.$bridgeName) {
        window.$bridgeName.onApiLoadError();
      }
    };
    var firstScript = document.getElementsByTagName('script')[0];
    firstScript.parentNode.insertBefore(tag, firstScript);
  })();
</script>
</body>
</html>
""".trimIndent()
}

/**
 * Fail when PLAYING did not arrive [TrailerPlayerSpec.START_TIMEOUT_MS] after the player was both open
 * and ready (`sinceReadyMs` null = not ready yet), or [TrailerPlayerSpec.LOAD_CAP_MS] after open.
 */
fun shouldFailTrailerStart(hasStartedPlaying: Boolean, elapsedMs: Long, sinceReadyMs: Long? = elapsedMs): Boolean {
  if (hasStartedPlaying) return false
  if (elapsedMs >= TrailerPlayerSpec.LOAD_CAP_MS) return true
  return sinceReadyMs != null && sinceReadyMs >= TrailerPlayerSpec.START_TIMEOUT_MS
}

private fun isActiveYtState(ytState: Int) =
  ytState == TrailerPlayerSpec.YT_STATE_PLAYING || ytState == TrailerPlayerSpec.YT_STATE_BUFFERING

/** Taps fire at onReady+800 ms and +2.5 s while the player is neither PLAYING nor BUFFERING. */
fun shouldSendSyntheticTap(ytState: Int, sinceReadyMs: Long, tapsSent: Int): Boolean =
  tapsSent < TrailerPlayerSpec.TAP_TIMES_AFTER_READY_MS.size &&
    sinceReadyMs >= TrailerPlayerSpec.TAP_TIMES_AFTER_READY_MS[tapsSent] &&
    !isActiveYtState(ytState)

/** §8.16 Warm player buffering: a ready warm-up player (menu open, trailer not chosen) starts muted at once. */
fun shouldBufferWarmPlayer(trailerOpen: Boolean, ytState: Int): Boolean =
  !trailerOpen && ytState != TrailerPlayerSpec.YT_STATE_PLAYING && ytState != TrailerPlayerSpec.YT_STATE_BUFFERING

fun shouldLoadVideoById(ytState: Int, sinceReadyMs: Long, alreadyTried: Boolean): Boolean =
  !alreadyTried &&
    sinceReadyMs >= TrailerPlayerSpec.LOAD_BY_ID_AFTER_READY_MS &&
    (ytState == TrailerPlayerSpec.YT_STATE_NONE || ytState == TrailerPlayerSpec.YT_STATE_UNSTARTED)

fun shouldSwitchEmbedHost(ytState: Int, sinceReadyMs: Long, tapsSent: Int, alreadySwitched: Boolean): Boolean =
  !alreadySwitched &&
    tapsSent >= TrailerPlayerSpec.TAP_TIMES_AFTER_READY_MS.size &&
    sinceReadyMs >= TrailerPlayerSpec.HOST_SWITCH_AFTER_READY_MS &&
    !isActiveYtState(ytState)

fun mapTrailerKeyCode(keyCode: Int): TrailerKeyAction = when (keyCode) {
  KeyEvent.KEYCODE_DPAD_CENTER,
  KeyEvent.KEYCODE_ENTER,
  KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> TrailerKeyAction.TOGGLE_PAUSE

  KeyEvent.KEYCODE_DPAD_LEFT,
  KeyEvent.KEYCODE_MEDIA_REWIND -> TrailerKeyAction.SEEK_BACKWARD

  KeyEvent.KEYCODE_DPAD_RIGHT,
  KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> TrailerKeyAction.SEEK_FORWARD

  KeyEvent.KEYCODE_BACK,
  KeyEvent.KEYCODE_ESCAPE -> TrailerKeyAction.CLOSE

  else -> TrailerKeyAction.SHOW_HINT_ONLY
}

fun isTrailerSystemPassthroughKey(keyCode: Int): Boolean =
  keyCode == KeyEvent.KEYCODE_VOLUME_UP ||
    keyCode == KeyEvent.KEYCODE_VOLUME_DOWN ||
    keyCode == KeyEvent.KEYCODE_VOLUME_MUTE ||
    keyCode == KeyEvent.KEYCODE_POWER ||
    keyCode == KeyEvent.KEYCODE_HOME

/**
 * Owns the player view's destruction order (§8.16): after a close from Back/End the view is only parked
 * (muted, paused, hidden) and destroyed by [finishExit] when the cinema exit is over; screen-off destroys at once.
 */
internal class TrailerViewHolder<T : Any>(private val destroyView: (T) -> Unit) {
  var current: T? = null
    private set
  private var parked: T? = null
  var destroyDeferred: Boolean = false
    private set

  fun attach(view: T) {
    current = view
  }

  /** Called when a close starts; returns true when the destroy waits for [finishExit]. */
  fun beginClose(source: TrailerExitRules.CloseSource): Boolean {
    destroyDeferred = TrailerExitRules.destroyTiming(source) == TrailerExitRules.DestroyTiming.AFTER_EXIT
    return destroyDeferred
  }

  /** The view leaves composition: park it while a deferred close is running, destroy it otherwise. */
  fun release(view: T? = current) {
    val target = view ?: return
    if (current !== target) return
    current = null
    if (destroyDeferred) parked = target else destroyView(target)
  }

  /** The exit is over (or aborted): destroy the parked view. Returns true when a deferred close was pending. */
  fun finishExit(): Boolean {
    val wasDeferred = destroyDeferred
    destroyDeferred = false
    parked?.let {
      parked = null
      destroyView(it)
    }
    return wasDeferred
  }

  fun reset() {
    finishExit()
  }

  val hasParked: Boolean get() = parked != null
}

@Stable
class TrailerPlayerController {
  var isPlaying: Boolean by mutableStateOf(false)
    internal set
  var hasPlayerReady: Boolean by mutableStateOf(false)
    internal set
  var hasPlaybackActivity: Boolean by mutableStateOf(false)
    internal set
  var hasFirstFramePlayed: Boolean by mutableStateOf(false)
    internal set
  var hintVisible: Boolean by mutableStateOf(true)
    internal set
  /** §8.16 End and Back: the content's still replaces the video at once and the WebView is destroyed. */
  var stillShown: Boolean by mutableStateOf(false)
    internal set
  var hintRevealToken: Int by mutableIntStateOf(0)
    internal set
  var currentTimeSeconds by mutableIntStateOf(0)
    internal set
  var durationSeconds by mutableIntStateOf(0)
    internal set

  /** True while a Back/End close keeps the (hidden, muted, paused) player alive until the exit has finished. */
  var destroyDeferred: Boolean by mutableStateOf(false)
    internal set

  private val viewHolder = TrailerViewHolder<WebView> { destroyNow(it) }
  internal val webView: WebView? get() = viewHolder.current
  private var closeRequestedAtMs: Long = 0L
  private var cutMs: Long = -1L
  private var snapMs: Long = -1L
  private var terminalHandled: Boolean = false
  internal var sessionStartedAtMs: Long = 0L
  internal var sessionWasWarm: Boolean = false
  internal var openedAtMs: Long = 0L
  internal var readyAtMs: Long = 0L
  internal var lastYtState: Int = TrailerPlayerSpec.YT_STATE_NONE
  internal var tapsSent: Int = 0
  internal var loadByIdTried: Boolean = false
  internal var hostSwitched: Boolean = false
  internal var host: String = TrailerPlayerSpec.HOST

  internal fun firstFrameElapsedMs(): Long =
    (SystemClock.elapsedRealtime() - openedAtMs).coerceAtLeast(0L)

  /** Called when the overlay becomes visible (cold or from a warm player). Keeps `hasPlayerReady`. */
  internal fun markOpened() {
    openedAtMs = SystemClock.elapsedRealtime()
    app.frame.launcher.FrameAppGraph.getIfInitialized()?.telemetry?.let { t ->
      t.startNamedTrace("trailer_first_frame")
      t.logEvent("trailer_opened")
    }
    sessionWasWarm = hasPlayerReady
    isPlaying = false
    hasFirstFramePlayed = false
    hasPlaybackActivity = false
    tapsSent = 0
    loadByIdTried = false
    hostSwitched = false
    host = TrailerPlayerSpec.HOST
    terminalHandled = false
    hintVisible = true
    hintRevealToken++
  }

  /** Dispatches a DOWN/UP tap at the WebView center to satisfy any residual user-gesture gate. */
  internal fun sendSyntheticTap(): Boolean {
    val wv = webView ?: return false
    val x = wv.width / 2f
    val y = wv.height / 2f
    val downTime = SystemClock.uptimeMillis()
    val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, x, y, 0)
    val ok = runCatching { wv.dispatchTouchEvent(down) }.isSuccess
    down.recycle()
    Handler(Looper.getMainLooper()).postDelayed({
      val up = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, x, y, 0)
      runCatching { wv.dispatchTouchEvent(up) }
      up.recycle()
    }, 50L)
    return ok
  }

  fun resetForNewSession() {
    sessionStartedAtMs = SystemClock.elapsedRealtime()
    openedAtMs = sessionStartedAtMs
    lastYtState = TrailerPlayerSpec.YT_STATE_NONE
    tapsSent = 0
    loadByIdTried = false
    hostSwitched = false
    host = TrailerPlayerSpec.HOST
    isPlaying = false
    hasPlayerReady = false
    hasPlaybackActivity = false
    hasFirstFramePlayed = false
    hintVisible = true
    hintRevealToken++
    terminalHandled = false
    stillShown = false
    finishExit()
  }

  fun revealHint() {
    hintVisible = true
    hintRevealToken++
  }

  /**
   * The single close path (§8.16 End and Back): hard cut to the still with the player only muted and paused
   * (cheap), then [onClose] runs the caller's cinema exit; the WebView is destroyed by [finishExit] after the
   * exit. ON_STOP (screen off) destroys at once. Back key, BackHandler, ENDED and ON_STOP all come through here.
   */
  fun requestClose(source: TrailerExitRules.CloseSource, onClose: () -> Unit): Boolean {
    if (!markTerminalHandled()) {
      Log.i(TrailerPlayerSpec.TAG, "close ignored (already closing) source=$source")
      return false
    }
    closeRequestedAtMs = SystemClock.elapsedRealtime()
    cutMs = -1L
    snapMs = -1L
    val deferred = viewHolder.beginClose(source)
    destroyDeferred = deferred
    Log.i(
      TrailerPlayerSpec.TAG,
      "close requested source=$source -> still shown, " +
        if (deferred) "player muted+paused, WebView destroyed after the exit" else "WebView destroyed",
    )
    stillShown = true
    if (deferred) mutePause()
    if (deferred) cutMs = SystemClock.elapsedRealtime() - closeRequestedAtMs
    onClose()
    return true
  }

  private fun mutePause() {
    val wv = webView ?: return
    runCatching { wv.evaluateJavascript("frameDeactivate();", null) }
    runCatching { wv.onPause() }
  }

  /** Debug timing: the cinema is snapped under the still (step 1 of the exit done). */
  fun noteSnapDone() {
    if (closeRequestedAtMs == 0L) return
    snapMs = SystemClock.elapsedRealtime() - closeRequestedAtMs
  }

  /** The cinema exit is over (or aborted): destroy the parked WebView. Idempotent. */
  fun finishExit() {
    val hadParked = viewHolder.hasParked
    val wasDeferred = viewHolder.finishExit()
    destroyDeferred = false
    if (wasDeferred && closeRequestedAtMs != 0L) {
      if (app.frame.launcher.BuildConfig.DEBUG) {
        val destroyMs = SystemClock.elapsedRealtime() - closeRequestedAtMs
        Log.i(
          TrailerPlayerSpec.TAG,
          "exit cut=${cutMs}ms snap=${snapMs}ms destroy=${destroyMs}ms (parked=$hadParked, since the key)",
        )
      }
      closeRequestedAtMs = 0L
    }
  }

  internal fun markTerminalHandled(): Boolean {
    if (terminalHandled) return false
    terminalHandled = true
    return true
  }

  internal fun attachWebView(wv: WebView) {
    viewHolder.attach(wv)
  }

  /** The view leaves composition: destroyed at once, or parked while a Back/End exit is still running. */
  internal fun destroyWebView(wv: WebView? = webView) {
    viewHolder.release(wv)
  }

  private fun destroyNow(target: WebView) {
    runCatching { target.onPause() }
    runCatching { target.stopLoading() }
    runCatching { target.loadUrl("about:blank") }
    runCatching { target.clearHistory() }
    runCatching { target.removeJavascriptInterface(TrailerPlayerSpec.JS_BRIDGE_NAME) }
    runCatching { target.removeAllViews() }
    runCatching { (target.parent as? ViewGroup)?.removeView(target) }
    runCatching { target.destroy() }
  }

  fun togglePlayPause() {
    val nextPlaying = !isPlaying
    isPlaying = nextPlaying
    webView?.evaluateJavascript("frameSetPlaying($nextPlaying);", null)
  }

  fun seekBy(deltaSeconds: Int) {
    webView?.evaluateJavascript("frameSeekBy($deltaSeconds);", null)
  }

  fun handleKeyDown(
    keyCode: Int,
    repeatCount: Int,
    onClose: (TrailerExitRules.CloseSource) -> Unit,
  ): Boolean {
    if (isTrailerSystemPassthroughKey(keyCode)) return false
    revealHint()
    when (mapTrailerKeyCode(keyCode)) {
      TrailerKeyAction.TOGGLE_PAUSE -> if (repeatCount == 0) togglePlayPause()
      TrailerKeyAction.SEEK_BACKWARD -> seekBy(-TrailerPlayerSpec.SEEK_STEP_SECONDS)
      TrailerKeyAction.SEEK_FORWARD -> seekBy(TrailerPlayerSpec.SEEK_STEP_SECONDS)
      TrailerKeyAction.CLOSE -> if (repeatCount == 0) onClose(TrailerExitRules.CloseSource.BACK_KEY)
      TrailerKeyAction.SHOW_HINT_ONLY -> Unit
    }
    return true
  }
}

private class TrailerJsBridge(
  private val mainHandler: Handler,
  private val isDisposed: () -> Boolean,
  private val onApiReadyCallback: () -> Unit,
  private val onReadyCallback: () -> Unit,
  private val onStateChangeCallback: (Int) -> Unit,
  private val onErrorCallback: (Int) -> Unit,
  private val onAutoplayBlockedCallback: () -> Unit,
  private val onPlaybackQualityChangeCallback: (String) -> Unit,
  private val onTimeCallback: (Double, Double) -> Unit,
  private val onApiLoadErrorCallback: () -> Unit,
  private val onPollCallback: (Int) -> Unit,
) {
  @Keep
  @JavascriptInterface
  fun onPoll(state: Int) {
    mainHandler.post {
      if (!isDisposed()) onPollCallback(state)
    }
  }

  @Keep
  @JavascriptInterface
  fun onApiReady() {
    mainHandler.post {
      if (!isDisposed()) onApiReadyCallback()
    }
  }

  @Keep
  @JavascriptInterface
  fun onReady() {
    mainHandler.post {
      if (!isDisposed()) onReadyCallback()
    }
  }

  @Keep
  @JavascriptInterface
  fun onStateChange(state: Int) {
    mainHandler.post {
      if (!isDisposed()) onStateChangeCallback(state)
    }
  }

  @Keep
  @JavascriptInterface
  fun onError(code: Int) {
    mainHandler.post {
      if (!isDisposed()) onErrorCallback(code)
    }
  }

  @Keep
  @JavascriptInterface
  fun onAutoplayBlocked() {
    mainHandler.post {
      if (!isDisposed()) onAutoplayBlockedCallback()
    }
  }

  @Keep
  @JavascriptInterface
  fun onPlaybackQualityChange(quality: String) {
    mainHandler.post {
      if (!isDisposed()) onPlaybackQualityChangeCallback(quality)
    }
  }

  @Keep
  @JavascriptInterface
  fun onTime(current: Double, duration: Double) {
    mainHandler.post {
      if (!isDisposed()) onTimeCallback(current, duration)
    }
  }

  @Keep
  @JavascriptInterface
  fun onApiLoadError() {
    mainHandler.post {
      if (!isDisposed()) onApiLoadErrorCallback()
    }
  }
}

private data class ProcessPssSnapshot(
  val totalMb: Float,
  val dalvikMb: Float,
  val nativeMb: Float,
)

private suspend fun logProcessPss(phase: String, key: String) {
  val snap = withContext(Dispatchers.IO) {
    val info = Debug.MemoryInfo()
    Debug.getMemoryInfo(info)
    ProcessPssSnapshot(
      totalMb = info.totalPss / 1024f,
      dalvikMb = info.dalvikPss / 1024f,
      nativeMb = info.nativePss / 1024f,
    )
  }
  Log.i(
    TrailerPlayerSpec.TAG,
    String.format(
      Locale.US,
      "pss %s total=%.1fMB dalvik=%.1fMB native=%.1fMB key=%s",
      phase,
      snap.totalMb,
      snap.dalvikMb,
      snap.nativeMb,
      key,
    ),
  )
}

/**
 * §8.16 In-Frame trailer player overlay:
 * - Full-screen black overlay (`OverlayKind.MODE` fade) with 16:9 WebView created on open and
 *   destroyed on close (no retained instance).
 * - Before the first frame plays: solid black + cinema slate's top-left line (`{title} · {year}`).
 * - Film grain is disabled by the parent while open.
 * - Bottom-left `HintLine` (`OK pause · ← → seek · Back close`), fades out after 3 s, back on any key.
 * - Muted autoplay, unmuted once PLAYING. If playback does not start within 8 s or the player
 *   reports any error, the caller shows the "Trailer unavailable" Notice and closes the player.
 *   There is no external YouTube fallback.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun TrailerPlayer(
  item: MediaItem?,
  warmItem: MediaItem? = null,
  providers: List<String> = emptyList(),
  summaryLanguage: String,
  controller: TrailerPlayerController,
  stillBackdropPath: String = "",
  backdropManager: BackdropManager? = null,
  onClose: () -> Unit,
  onUnavailable: (MediaItem) -> Unit,
  modifier: Modifier = Modifier,
) {
  val activeKey = item?.trailerKey?.trim()?.takeIf { it.isNotEmpty() }
  val isOpen = item != null && activeKey != null
  val sessionItem = item ?: warmItem
  val sessionKey = activeKey ?: warmItem?.trailerKey?.trim()?.takeIf { it.isNotEmpty() }
  val uiLanguage = LocalUiLanguage.current
  val reducedMotion = rememberReducedMotion()
  val coroutineScope = rememberCoroutineScope()
  val lifecycleOwner = LocalLifecycleOwner.current
  val frameW = LocalConfiguration.current.screenWidthDp.dp * 0.78f

  val latestOnClose by rememberUpdatedState(onClose)
  val latestOnUnavailable by rememberUpdatedState(onUnavailable)
  val latestIsOpen by rememberUpdatedState(isOpen)

  fun triggerClose(source: TrailerExitRules.CloseSource) {
    // §8.16 End and Back: hard cut to the still, WebView destroyed, then the caller runs the exit.
    controller.requestClose(source) { latestOnClose() }
  }

  fun triggerUnavailable(target: MediaItem) {
    if (!controller.markTerminalHandled()) return
    latestOnUnavailable(target)
  }

  // The still (same backdrop the frame shows) is decoded while the trailer is open so the cut is instant.
  var stillBitmap by remember { mutableStateOf<ImageBitmap?>(null) }
  LaunchedEffect(stillBackdropPath, isOpen) {
    if (!isOpen || backdropManager == null || stillBackdropPath.isBlank()) {
      if (!isOpen) stillBitmap = null
      return@LaunchedEffect
    }
    stillBitmap = backdropManager.loadBackdrop(stillBackdropPath)?.color
  }

  // Auto-hide bottom-left hint 3 s after open or last key press.
  LaunchedEffect(isOpen, controller.hintRevealToken) {
    if (!isOpen) return@LaunchedEffect
    controller.hintVisible = true
    delay(TrailerPlayerSpec.HINT_AUTO_HIDE_MS)
    controller.hintVisible = false
  }

  // Session start: a cold open resets everything; a warm player (created while the content menu
  // was open) keeps `hasPlayerReady` and is activated by the isOpen effect below.
  LaunchedEffect(sessionItem?.id, sessionKey) {
    val key = sessionKey ?: return@LaunchedEffect
    if (sessionItem == null) return@LaunchedEffect
    controller.resetForNewSession()
    Log.i(TrailerPlayerSpec.TAG, "session start key=$key warmup=${!isOpen} origin=${TrailerPlayerSpec.ORIGIN}")
    coroutineScope.launch {
      logProcessPss("before", key)
    }
  }

  // Open: activate playback (muted autoplay), nudge with a synthetic tap if it does not start, and
  // give up with the product Notice after START_TIMEOUT_MS.
  LaunchedEffect(isOpen, sessionItem?.id, sessionKey) {
    if (!isOpen || sessionItem == null || sessionKey == null) return@LaunchedEffect
    val activeItem = sessionItem
    val key = sessionKey
    controller.markOpened()
    Log.i(TrailerPlayerSpec.TAG, "opened key=$key warm=${controller.sessionWasWarm} muted=true")
    if (controller.hasPlayerReady) {
      controller.webView?.evaluateJavascript("frameActivate();", null)
      Log.i(TrailerPlayerSpec.TAG, "playVideo (warm player attached) key=$key")
      if (controller.lastYtState == TrailerPlayerSpec.YT_STATE_PLAYING) {
        // The muted warm player is already running: restart from 0 and treat as first frame.
        controller.hasFirstFramePlayed = true
        controller.isPlaying = true
        controller.webView?.evaluateJavascript("player.seekTo(0, true); frameUnmute();", null)
        Log.i(
          TrailerPlayerSpec.TAG,
          "firstFrameMs=${controller.firstFrameElapsedMs()} warm=true host=${controller.host} (already playing)",
        )
        app.frame.launcher.FrameAppGraph.getIfInitialized()?.telemetry?.stopNamedTrace(
          name = "trailer_first_frame",
          attributes = mapOf("warm" to "true"),
          metrics = mapOf("first_frame_ms" to controller.firstFrameElapsedMs()),
        )
        Log.i(TrailerPlayerSpec.TAG, "muted->unmuted volume=100 key=$key")
      }
    }
    while (!controller.hasFirstFramePlayed) {
      val elapsed = SystemClock.elapsedRealtime() - controller.openedAtMs
      val sinceReady = if (controller.hasPlayerReady) {
        SystemClock.elapsedRealtime() - maxOf(controller.openedAtMs, controller.readyAtMs)
      } else {
        null
      }
      if (shouldFailTrailerStart(controller.hasFirstFramePlayed, elapsed, sinceReady)) {
        Log.w(TrailerPlayerSpec.TAG, "start timeout after ${elapsed}ms key=$key; trailer unavailable")
        triggerUnavailable(activeItem)
        return@LaunchedEffect
      }
      if (sinceReady != null) {
        val st = controller.lastYtState
        if (shouldSendSyntheticTap(st, sinceReady, controller.tapsSent)) {
          controller.tapsSent++
          val tapped = controller.sendSyntheticTap()
          controller.webView?.evaluateJavascript("frameActivate();", null)
          Log.i(
            TrailerPlayerSpec.TAG,
            "tap#${controller.tapsSent} sent=$tapped sinceReadyMs=$sinceReady state=${TrailerPlayerSpec.ytStateName(st)} key=$key",
          )
        }
        if (shouldLoadVideoById(st, sinceReady, controller.loadByIdTried)) {
          controller.loadByIdTried = true
          controller.webView?.evaluateJavascript("frameLoadById(${jsStringLiteral(key)});", null)
          Log.i(TrailerPlayerSpec.TAG, "loadVideoById sinceReadyMs=$sinceReady state=${TrailerPlayerSpec.ytStateName(st)} key=$key")
        }
        if (shouldSwitchEmbedHost(st, sinceReady, controller.tapsSent, controller.hostSwitched)) {
          controller.hostSwitched = true
          controller.host = TrailerPlayerSpec.ALT_HOST
          controller.hasPlayerReady = false
          controller.lastYtState = TrailerPlayerSpec.YT_STATE_NONE
          controller.tapsSent = 0
          controller.loadByIdTried = false
          val altHtml = buildTrailerPlayerHtml(
            buildTrailerPlayerParams(key, summaryLanguage).copy(host = TrailerPlayerSpec.ALT_HOST),
          )
          Log.i(TrailerPlayerSpec.TAG, "switching embed host to ${TrailerPlayerSpec.ALT_HOST} key=$key")
          controller.webView?.loadDataWithBaseURL(TrailerPlayerSpec.BASE_URL, altHtml, "text/html", "utf-8", null)
        }
      }
      delay(100L)
    }
  }

  DisposableEffect(lifecycleOwner, sessionKey) {
    if (sessionKey == null) {
      return@DisposableEffect onDispose {}
    }
    val observer = LifecycleEventObserver { _, event ->
      when (event) {
        Lifecycle.Event.ON_PAUSE -> controller.webView?.onPause()
        Lifecycle.Event.ON_RESUME -> if (!controller.stillShown) controller.webView?.onResume()
        Lifecycle.Event.ON_STOP -> triggerClose(TrailerExitRules.CloseSource.ON_STOP)
        else -> Unit
      }
    }
    lifecycleOwner.lifecycle.addObserver(observer)
    onDispose {
      lifecycleOwner.lifecycle.removeObserver(observer)
    }
  }

  Overlay(
    open = isOpen || sessionItem != null,
    kind = OverlayKind.MODE,
    drawBackground = false,
    modifier = modifier,
  ) {
    Box(
      modifier = Modifier
        .fillMaxSize()
        .background(if (isOpen) Color.Black else Color.Transparent),
    ) {
      if (item != null && activeKey != null) {
        BackHandler(enabled = true) {
          triggerClose(TrailerExitRules.CloseSource.BACK_HANDLER)
        }
      }

      if (sessionItem != null && sessionKey != null) {
        val playerParams = remember(sessionKey, summaryLanguage) {
          buildTrailerPlayerParams(sessionKey, summaryLanguage)
        }
        val playerHtml = remember(playerParams) {
          buildTrailerPlayerHtml(playerParams)
        }

        // 16:9 centered WebView surface, created on open. On Back/End it stays (hidden under the still, muted and
        // paused) until the cinema exit has finished; screen-off destroys it at once.
        if (!controller.stillShown || controller.destroyDeferred) key(sessionItem.id, sessionKey) {
          BoxWithConstraints(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
          ) {
            val videoW = minOf(maxWidth * 0.78f, maxHeight * (16f / 9f))
            val videoH = videoW * (9f / 16f)

            var sessionDisposed by remember { mutableStateOf(false) }

            DisposableEffect(sessionItem.id, sessionKey) {
              onDispose {
                sessionDisposed = true
                controller.destroyWebView()
                coroutineScope.launch {
                  logProcessPss("after_destroy", sessionKey)
                  delay(600L)
                  logProcessPss("after_settle", sessionKey)
                }
              }
            }

            AndroidView(
            modifier = Modifier.size(width = videoW, height = videoH).graphicsLayer {
              if (!isOpen) { translationX = -20_000f; alpha = 0.01f }
              if (controller.stillShown) alpha = 0f
            },
              factory = { ctx ->
                val mainHandler = Handler(Looper.getMainLooper())
                val handleState: (Int) -> Unit = { state ->
                  Log.i(
                    TrailerPlayerSpec.TAG,
                    "event=onStateChange state=${TrailerPlayerSpec.ytStateName(state)} key=$sessionKey",
                  )
                  controller.lastYtState = state
                  if (!latestIsOpen) {
                    // Warm-up: a muted hidden player may already be playing; handled when the overlay opens.
                  } else when (state) {
                    TrailerPlayerSpec.YT_STATE_BUFFERING -> {
                      controller.hasPlaybackActivity = true
                    }
                    TrailerPlayerSpec.YT_STATE_PLAYING -> {
                      val firstFrame = !controller.hasFirstFramePlayed
                      controller.hasFirstFramePlayed = true
                      controller.isPlaying = true
                      if (firstFrame) {
                        val firstFrameMs = controller.firstFrameElapsedMs()
                        Log.i(TrailerPlayerSpec.TAG, "firstFrameMs=$firstFrameMs warm=${controller.sessionWasWarm} host=${controller.host}")
                        app.frame.launcher.FrameAppGraph.getIfInitialized()?.telemetry?.stopNamedTrace(
                          name = "trailer_first_frame",
                          attributes = mapOf("warm" to controller.sessionWasWarm.toString()),
                          metrics = mapOf("first_frame_ms" to firstFrameMs),
                        )
                        Log.i(TrailerPlayerSpec.TAG, "playing first frame key=$sessionKey")
                        controller.webView?.evaluateJavascript("frameUnmute();", null)
                        Log.i(TrailerPlayerSpec.TAG, "muted->unmuted volume=100 key=$sessionKey")
                        coroutineScope.launch {
                          logProcessPss("while", sessionKey)
                        }
                      }
                    }
                    TrailerPlayerSpec.YT_STATE_PAUSED -> {
                      controller.isPlaying = false
                    }
                    TrailerPlayerSpec.YT_STATE_ENDED -> {
                      Log.i(TrailerPlayerSpec.TAG, "ended key=$sessionKey")
                      triggerClose(TrailerExitRules.CloseSource.ENDED)
                    }
                  }
                }
                val bridge = TrailerJsBridge(
                  mainHandler = mainHandler,
                  isDisposed = { sessionDisposed },
                  onApiReadyCallback = {
                    Log.i(TrailerPlayerSpec.TAG, "event=onApiReady key=$sessionKey")
                  },
                  onReadyCallback = {
                    controller.hasPlayerReady = true
                    controller.readyAtMs = SystemClock.elapsedRealtime()
                    Log.i(TrailerPlayerSpec.TAG, "event=onReady key=$sessionKey")
                    if (latestIsOpen) {
                      controller.webView?.evaluateJavascript("frameActivate();", null)
                      Log.i(TrailerPlayerSpec.TAG, "playVideo on ready key=$sessionKey")
                    } else if (shouldBufferWarmPlayer(trailerOpen = false, ytState = controller.lastYtState)) {
                      // §8.16 Warm-up: the menu is still open, so buffer muted now; choosing Trailer restarts + unmutes.
                      controller.webView?.evaluateJavascript("frameActivate();", null)
                      Log.i(TrailerPlayerSpec.TAG, "warm buffering: muted playVideo on ready key=$sessionKey")
                    }
                  },
                  onStateChangeCallback = handleState,
                  onErrorCallback = { code ->
                    Log.w(TrailerPlayerSpec.TAG, "event=onError code=$code key=$sessionKey")
                    if (latestIsOpen) triggerUnavailable(sessionItem)
                  },
                  onAutoplayBlockedCallback = {
                    Log.w(TrailerPlayerSpec.TAG, "event=onAutoplayBlocked key=$sessionKey")
                  },
                  onPlaybackQualityChangeCallback = { quality ->
                    controller.hasPlaybackActivity = true
                    Log.i(TrailerPlayerSpec.TAG, "event=onPlaybackQualityChange quality=$quality key=$sessionKey")
                  },
                  onTimeCallback = { current, duration ->
                    controller.currentTimeSeconds = current.toInt().coerceAtLeast(0)
                    controller.durationSeconds = duration.toInt().coerceAtLeast(0)
                  },
                  onPollCallback = { st ->
                    if (st != controller.lastYtState) {
                      Log.i(TrailerPlayerSpec.TAG, "poll state=${TrailerPlayerSpec.ytStateName(st)} key=$sessionKey")
                      handleState(st)
                    }
                  },
                  onApiLoadErrorCallback = {
                    Log.w(TrailerPlayerSpec.TAG, "event=onApiLoadError iframe_api script failed to load key=$sessionKey")
                    if (latestIsOpen) triggerUnavailable(sessionItem)
                  },
                )

                val webViewResult = runCatching {
                  WebView(ctx).apply {
                    layoutParams = ViewGroup.LayoutParams(
                      ViewGroup.LayoutParams.MATCH_PARENT,
                      ViewGroup.LayoutParams.MATCH_PARENT,
                    )
                    setBackgroundColor(AndroidColor.BLACK)
                    isFocusable = false
                    isFocusableInTouchMode = false
                    descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS

                    settings.apply {
                      javaScriptEnabled = true
                      domStorageEnabled = true
                      mediaPlaybackRequiresUserGesture = false
                      loadsImagesAutomatically = true
                      useWideViewPort = true
                      loadWithOverviewMode = true
                      setSupportZoom(false)
                      builtInZoomControls = false
                      displayZoomControls = false
                      mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                      // The player page is generated HTML on an https base; it never needs local files.
                      allowFileAccess = false
                      allowContentAccess = false
                    }

                    webViewClient = object : WebViewClient() {
                      override fun shouldOverrideUrlLoading(
                        view: WebView?,
                        request: WebResourceRequest?,
                      ): Boolean {
                        return request?.isForMainFrame == true
                      }

                      override fun onPageFinished(view: WebView?, url: String?) {
                        Log.i(TrailerPlayerSpec.TAG, "onPageFinished url=$url key=$sessionKey")
                      }

                      override fun onReceivedError(
                        view: WebView?,
                        request: WebResourceRequest?,
                        error: WebResourceError?,
                      ) {
                        Log.w(
                          TrailerPlayerSpec.TAG,
                          "WebView error mainFrame=${request?.isForMainFrame} url=${request?.url} " +
                            "code=${error?.errorCode} desc=${error?.description} key=$sessionKey",
                        )
                        if (request?.isForMainFrame == true) {
                          if (latestIsOpen) triggerUnavailable(sessionItem)
                        }
                      }

                      override fun onReceivedHttpError(
                        view: WebView?,
                        request: WebResourceRequest?,
                        errorResponse: WebResourceResponse?,
                      ) {
                        Log.w(
                          TrailerPlayerSpec.TAG,
                          "WebView HTTP error mainFrame=${request?.isForMainFrame} url=${request?.url} " +
                            "status=${errorResponse?.statusCode} key=$sessionKey",
                        )
                      }
                    }

                    webChromeClient = object : WebChromeClient() {
                      override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                        if (consoleMessage != null) {
                          val loc = "${consoleMessage.sourceId().orEmpty()}:${consoleMessage.lineNumber()}"
                          val msg = "console[${consoleMessage.messageLevel()}] ${consoleMessage.message()} ($loc) key=$sessionKey"
                          when (consoleMessage.messageLevel()) {
                            ConsoleMessage.MessageLevel.ERROR -> Log.e(TrailerPlayerSpec.TAG, msg)
                            ConsoleMessage.MessageLevel.WARNING -> Log.w(TrailerPlayerSpec.TAG, msg)
                            else -> Log.i(TrailerPlayerSpec.TAG, msg)
                          }
                        }
                        return true
                      }

                      override fun getDefaultVideoPoster(): Bitmap {
                        return Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).apply {
                          eraseColor(AndroidColor.BLACK)
                        }
                      }
                    }

                    addJavascriptInterface(bridge, TrailerPlayerSpec.JS_BRIDGE_NAME)
                    loadDataWithBaseURL(
                      TrailerPlayerSpec.BASE_URL,
                      playerHtml,
                      "text/html",
                      "utf-8",
                      null,
                    )
                  }
                }

                webViewResult.fold(
                  onSuccess = { wv ->
                    controller.attachWebView(wv)
                    wv
                  },
                  onFailure = { err ->
                    Log.e(TrailerPlayerSpec.TAG, "WebView creation failed; trailer unavailable", err)
                    mainHandler.post { if (latestIsOpen) triggerUnavailable(sessionItem) }
                    android.view.View(ctx).apply {
                      setBackgroundColor(AndroidColor.BLACK)
                      isFocusable = false
                    }
                  },
                )
              },
              onRelease = { view ->
                if (view is WebView) {
                  controller.destroyWebView(view)
                }
              },
            )
          }
        }

        if (controller.stillShown) {
          val still = stillBitmap
          if (still != null) {
            BoxWithConstraints(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
              val stillW = minOf(maxWidth * 0.78f, maxHeight * (16f / 9f))
              Image(
                bitmap = still,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.size(stillW, stillW * (9f / 16f)),
              )
            }
          }
        }

        // Before the first frame plays: black + cinema slate's top-left line ({title} · {year}, §10.3).
        val slateAlpha by animateFloatAsState(
          targetValue = if (isOpen) 1f else 0f,
          animationSpec = tween(
            durationMillis = if (reducedMotion) 0 else 200,
            easing = FrameMotion.Ease,
          ),
          label = "trailerSlateAlpha",
        )
        if (isOpen && !controller.stillShown && slateAlpha > 0.005f) {
          Box(
            modifier = Modifier.fillMaxSize().graphicsLayer { alpha = slateAlpha },
          ) {
            val frameH = frameW * (9f / 16f)
            Canvas(
              modifier = Modifier.align(Alignment.Center).size(frameW + pxToDp(24f), frameH + pxToDp(24f)),
            ) {
              val c = FrameColors.Ink55
              val stroke = pxToDp(2f).toPx()
              val arm = pxToDp(26f).toPx()
              val inset = pxToDp(12f).toPx()
              val w = size.width
              val h = size.height
              listOf(
                Triple(Offset(inset, inset + arm), Offset(inset, inset), Offset(inset + arm, inset)),
                Triple(Offset(w - inset - arm, inset), Offset(w - inset, inset), Offset(w - inset, inset + arm)),
                Triple(Offset(inset, h - inset - arm), Offset(inset, h - inset), Offset(inset + arm, h - inset)),
                Triple(Offset(w - inset - arm, h - inset), Offset(w - inset, h - inset), Offset(w - inset, h - inset - arm)),
              ).forEach { (a, b, c1) ->
                drawLine(c, a, b, strokeWidth = stroke)
                drawLine(c, b, c1, strokeWidth = stroke)
              }
            }
            val slateLine = remember(sessionItem.id, sessionItem.title, sessionItem.titleLanguageTag, sessionItem.englishTitle, sessionItem.year, uiLanguage) {
              CinemaSlateRules.titleAndYear(sessionItem, uiLanguage)
            }
            Row(
              modifier = Modifier.align(Alignment.TopCenter).padding(top = pxToDp(88.8f)).width(frameW + pxToDp(24f)),
              horizontalArrangement = Arrangement.SpaceBetween,
            ) {
              Text(
                text = slateLine,
                style = FrameTypography.cinemaHud,
                color = FrameColors.Ink55,
                maxLines = 1,
              )
              Text(text = stringResource(R.string.hint_trailer).uppercase(), style = FrameTypography.cinemaHud, color = FrameColors.Ink55, maxLines = 1)
            }
            Row(
              modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = pxToDp(88.8f)).width(frameW + pxToDp(24f)),
              horizontalArrangement = Arrangement.SpaceBetween,
            ) {
              Text(
                text = providers.joinToString(" · ") { it.uppercase(java.util.Locale.ROOT) },
                style = FrameTypography.cinemaHud,
                color = FrameColors.Ink55,
                maxLines = 1,
              )
              Text(
                text = "${formatTrailerTime(controller.currentTimeSeconds.toDouble())} / ${formatTrailerTime(controller.durationSeconds.toDouble())}",
                style = FrameTypography.cinemaHud,
                color = FrameColors.Ink55,
                maxLines = 1,
              )
            }
          }
        }

        // §8.16 Bottom-left HintLine: OK pause · ← → seek · Back close, fades after 3 s, back on any key.
        val hintAlpha by animateFloatAsState(
          targetValue = if (controller.hintVisible) 1f else 0f,
          animationSpec = tween(
            durationMillis = if (reducedMotion) 0 else 250,
            easing = FrameMotion.Ease,
          ),
          label = "trailerHintAlpha",
        )
        if (isOpen && !controller.stillShown && hintAlpha > 0.005f) {
          val playPauseAction = if (controller.hasFirstFramePlayed && !controller.isPlaying) {
            stringResource(R.string.hint_play)
          } else {
            stringResource(R.string.hint_pause)
          }
          ScreenHint(
            items = listOf(
              stringResource(R.string.key_ok) to playPauseAction,
              stringResource(R.string.key_arrows_lr) to stringResource(R.string.hint_seek),
              stringResource(R.string.key_back) to stringResource(R.string.hint_close),
            ),
            modifier = Modifier.graphicsLayer { alpha = hintAlpha },
          )
        }
      }
    }
  }
}
