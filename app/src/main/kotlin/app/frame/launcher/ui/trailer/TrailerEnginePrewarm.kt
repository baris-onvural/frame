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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * §8.16 Engine prewarm gate: the hidden prewarm runs at most once per process and only while the home screen is
 * idle (the PrepQueue idle gate: no input, intro, cinema transition or trailer).
 */
class TrailerPrewarmGate {
  private var started = false

  @get:Synchronized
  val hasStarted: Boolean get() = started

  /** True exactly once: the first call made while [idle]. */
  @Synchronized
  fun tryStart(idle: Boolean): Boolean {
    if (started || !idle) return false
    started = true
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

  /** Call when the home screen is idle; no-op after the first run. Must be called from a coroutine on any thread. */
  @SuppressLint("SetJavaScriptEnabled")
  suspend fun runOnce(context: Context, isIdle: () -> Boolean) {
    if (!gate.tryStart(isIdle())) return
    val startMs = SystemClock.elapsedRealtime()
    val startSinceProcMs = (startMs - android.os.Process.getStartElapsedRealtime()).coerceAtLeast(0L)
    Log.i(TrailerPlayerSpec.TAG, "prewarm start sinceProcessStartMs=$startSinceProcMs")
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
      Log.i(
        TrailerPlayerSpec.TAG,
        "prewarm done startSinceProcMs=$startSinceProcMs ms=${SystemClock.elapsedRealtime() - startMs} apiReady=$apiReady reason=$reason",
      )
    }
  }
}
