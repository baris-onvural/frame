package app.frame.launcher.ui.trailer

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.webkit.JavascriptInterface
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.annotation.Keep
import app.frame.launcher.FrameAppGraph
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * §8.16 Engine prewarm gate: the hidden prewarm runs once per process (and once again after a
 * screen-on wake) in settled cinema mode while the PrepQueue idle gate and system memory are healthy.
 */
class TrailerPrewarmGate {
  private var lastStartedAtMs: Long = Long.MIN_VALUE

  @get:Synchronized
  val hasStarted: Boolean get() = lastStartedAtMs != Long.MIN_VALUE

  @Synchronized
  fun needsPrewarm(lastWakeOrStartMs: Long = Long.MIN_VALUE): Boolean =
    lastStartedAtMs == Long.MIN_VALUE || lastWakeOrStartMs > lastStartedAtMs

  /**
   * True on the first call while [idle] and [memoryHealthy], or once again after a screen-on
   * wake (`lastWakeOrStartMs > lastStartedAtMs`).
   */
  @Synchronized
  fun tryStart(
    idle: Boolean,
    memoryHealthy: Boolean = true,
    nowMs: Long = 0L,
    lastWakeOrStartMs: Long = Long.MIN_VALUE,
  ): Boolean {
    if (!needsPrewarm(lastWakeOrStartMs) || !idle || !memoryHealthy) return false
    lastStartedAtMs = maxOf(nowMs, lastWakeOrStartMs)
    return true
  }
}

fun buildTrailerPrewarmHtml(): String = """
<!DOCTYPE html>
<html>
<head>
<meta charset="utf-8">
<meta name="referrer" content="strict-origin-when-cross-origin">
<link rel="preconnect" href="https://www.youtube.com">
<link rel="preconnect" href="https://www.youtube-nocookie.com">
</head>
<body>
<script>
  function onYouTubeIframeAPIReady() {
    if (window.${TrailerPlayerSpec.PREWARM_BRIDGE_NAME}) { window.${TrailerPlayerSpec.PREWARM_BRIDGE_NAME}.onApiReady(); }
  }
  window.onYouTubeIframeAPIReady = onYouTubeIframeAPIReady;
  window.addEventListener('error', function(e) {
    if (e && e.target && e.target.tagName === 'SCRIPT' && window.${TrailerPlayerSpec.PREWARM_BRIDGE_NAME}) {
      window.${TrailerPlayerSpec.PREWARM_BRIDGE_NAME}.onApiError();
    }
  }, true);
</script>
<script src="${TrailerPlayerSpec.IFRAME_API_URL}"></script>
</body>
</html>
""".trimIndent()

object TrailerEnginePrewarm {
  val gate = TrailerPrewarmGate()

  @Keep
  private class Bridge(private val ready: CompletableDeferred<Boolean>) {
    @Keep
    @JavascriptInterface
    fun onApiReady() {
      ready.complete(true)
    }

    @Keep
    @JavascriptInterface
    fun onApiError() {
      ready.complete(false)
    }
  }

  /** Call in settled cinema mode when memory is healthy; re-arms after a screen-on wake. */
  @SuppressLint("SetJavaScriptEnabled")
  suspend fun runOnce(
    context: Context,
    isIdle: () -> Boolean,
    isMemoryHealthy: () -> Boolean = { true },
    lastWakeOrStartMs: Long = Long.MIN_VALUE,
  ) {
    val startMs = SystemClock.elapsedRealtime()
    if (!gate.tryStart(idle = isIdle(), memoryHealthy = isMemoryHealthy(), nowMs = startMs, lastWakeOrStartMs = lastWakeOrStartMs)) return
    val startSinceProcMs = (startMs - android.os.Process.getStartElapsedRealtime()).coerceAtLeast(0L)
    Log.i(TrailerPlayerSpec.TAG, "prewarm start sinceProcessStartMs=$startSinceProcMs")
    val telemetry = FrameAppGraph.getIfInitialized()?.telemetry
    telemetry?.startNamedTrace("trailer_prewarm")
    withContext(Dispatchers.Main) {
      val ready = CompletableDeferred<Boolean>()
      val wv = runCatching {
        WebView(context.applicationContext).apply {
          settings.javaScriptEnabled = true
          settings.domStorageEnabled = true
          settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
          settings.allowFileAccess = false
          settings.allowContentAccess = false
          webViewClient = object : WebViewClient() {
            override fun onReceivedError(
              view: WebView?,
              request: WebResourceRequest?,
              error: WebResourceError?,
            ) {
              if (request?.url?.toString()?.contains("youtube.com") == true) {
                ready.complete(false)
              }
            }
          }
          addJavascriptInterface(Bridge(ready), TrailerPlayerSpec.PREWARM_BRIDGE_NAME)
          onResume()
          resumeTimers()
          loadDataWithBaseURL(TrailerPlayerSpec.BASE_URL, buildTrailerPrewarmHtml(), "text/html", "utf-8", null)
        }
      }.getOrNull()
      if (wv == null) {
        Log.w(TrailerPlayerSpec.TAG, "prewarm failed: WebView creation")
        telemetry?.cancelNamedTrace("trailer_prewarm")
        return@withContext
      }
      val result = withTimeoutOrNull(TrailerPlayerSpec.PREWARM_TIMEOUT_MS) { ready.await() }
      val apiReady = result == true
      val reason = when (result) {
        true -> "ready"
        false -> "error"
        null -> "timeout"
      }
      runCatching { wv.onPause() }
      runCatching { wv.stopLoading() }
      runCatching { wv.loadUrl("about:blank") }
      runCatching { wv.removeJavascriptInterface(TrailerPlayerSpec.PREWARM_BRIDGE_NAME) }
      runCatching { wv.destroy() }
      val durationMs = SystemClock.elapsedRealtime() - startMs
      Log.i(
        TrailerPlayerSpec.TAG,
        "prewarm done startSinceProcMs=$startSinceProcMs ms=$durationMs apiReady=$apiReady reason=$reason",
      )
      telemetry?.stopNamedTrace(
        name = "trailer_prewarm",
        attributes = mapOf("api_ready" to apiReady.toString(), "reason" to reason),
        metrics = mapOf("duration_ms" to durationMs),
      )
    }
  }
}
