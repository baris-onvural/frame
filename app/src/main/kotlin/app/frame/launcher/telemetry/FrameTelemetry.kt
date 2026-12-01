package app.frame.launcher.telemetry

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.os.Bundle
import app.frame.launcher.data.FramePreferences
import app.frame.launcher.domain.rules.TelemetryConsentRules
import app.frame.launcher.domain.rules.TelemetrySanitizer
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.analytics.FirebaseAnalytics
import com.google.firebase.crashlytics.FirebaseCrashlytics
import com.google.firebase.perf.FirebasePerformance
import com.google.firebase.perf.metrics.Trace
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Process-wide Firebase telemetry facade (Crashlytics, Performance, Analytics).
 *
 * Completely inert until:
 * 1) the user accepts the Data notice ([TelemetryConsentRules.CURRENT_NOTICE_VERSION]), and
 * 2) `app/google-services.json` is present in the build ([FirebaseOptions.fromResource]).
 */
class FrameTelemetry(
  private val appContext: Context,
  private val framePreferences: FramePreferences,
) {
  class TraceHandle internal constructor(
    internal val trace: Trace,
    internal val name: String,
  )

  private class HistoricalProcessExitException(message: String) : Exception(message)

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

  @Volatile
  private var active = false

  @Volatile
  private var initStarted = false

  @Volatile
  private var analytics: FirebaseAnalytics? = null

  @Volatile
  private var crashlytics: FirebaseCrashlytics? = null

  @Volatile
  private var performance: FirebasePerformance? = null

  private val activeNamedTraces = ConcurrentHashMap<String, TraceHandle>()

  val isActive: Boolean get() = active

  /**
   * Initializes and enables Firebase off the main thread if the user has accepted the current
   * notice version and `google-services.json` was compiled into the APK.
   */
  fun initializeIfAccepted(acceptedNoticeVersion: Int) {
    if (active || initStarted) return
    if (!TelemetryConsentRules.isCollectionAllowed(acceptedNoticeVersion)) return
    initStarted = true
    scope.launch {
      runCatching {
        if (FirebaseOptions.fromResource(appContext) == null) return@launch
        val app = FirebaseApp.getApps(appContext).firstOrNull()
          ?: FirebaseApp.initializeApp(appContext)
          ?: return@launch

        val cl = FirebaseCrashlytics.getInstance().apply {
          isCrashlyticsCollectionEnabled = true
        }
        val fa = FirebaseAnalytics.getInstance(appContext).apply {
          setAnalyticsCollectionEnabled(true)
        }
        val fp = FirebasePerformance.getInstance().apply {
          isPerformanceCollectionEnabled = true
        }

        crashlytics = cl
        analytics = fa
        performance = fp
        active = true

        applyDeviceFacts(cl, fa)
        reportHistoricalExitReasons(cl)
        // Reference app to avoid unused warning if needed
        app.name
      }
    }
  }

  private fun applyDeviceFacts(cl: FirebaseCrashlytics, fa: FirebaseAnalytics) {
    val am = appContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
    val memClassMb = am?.memoryClass ?: 0
    val model = Build.MODEL.orEmpty()
    val sdkInt = Build.VERSION.SDK_INT.toString()
    val region = Locale.getDefault().country.ifBlank { "unknown" }

    setCrashlyticsKeyInternal(cl, "device_model", model)
    setCrashlyticsKeyInternal(cl, "android_version", sdkInt)
    setCrashlyticsKeyInternal(cl, "ram_class_mb", memClassMb.toString())
    setCrashlyticsKeyInternal(cl, "region", region)

    fa.setUserProperty("device_model", model.take(36))
    fa.setUserProperty("android_version", sdkInt)
    fa.setUserProperty("ram_class_mb", memClassMb.toString())
    fa.setUserProperty("region", region.take(36))
  }

  private suspend fun reportHistoricalExitReasons(cl: FirebaseCrashlytics) {
    val am = appContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return
    val exits = runCatching {
      am.getHistoricalProcessExitReasons(appContext.packageName, 0, 10)
    }.getOrNull().orEmpty()
    if (exits.isEmpty()) return

    val lastReportedMs = framePreferences.getLastExitReasonTimestampMs()
    val newExits = exits
      .filter { it.timestamp > lastReportedMs }
      .sortedBy { it.timestamp }
    if (newExits.isEmpty()) return

    var newestTimestamp = lastReportedMs
    for (info in newExits) {
      val reasonName = exitReasonName(info.reason)
      val pssBucket = TelemetrySanitizer.pssMbBucket(info.pss)
      val inBackground = info.importance > ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE
      logEvent(
        name = "process_exit",
        params = mapOf(
          "reason" to reasonName,
          "pss_mb_bucket" to pssBucket,
          "in_background" to inBackground,
        ),
      )
      if (TelemetrySanitizer.isProblemExitReason(reasonName)) {
        setCrashlyticsKeyInternal(cl, "exit_reason", reasonName)
        setCrashlyticsKeyInternal(cl, "exit_pss_kb", info.pss.toString())
        setCrashlyticsKeyInternal(cl, "exit_rss_kb", info.rss.toString())
        setCrashlyticsKeyInternal(cl, "exit_timestamp_ms", info.timestamp.toString())
        val issueTitle = TelemetrySanitizer.crashlyticsExitIssueTitle(reasonName)
        val desc = info.description?.trim()?.takeIf { it.isNotEmpty() }?.take(80) ?: "none"
        cl.recordException(
          HistoricalProcessExitException(
            "$issueTitle status=${info.status} desc=$desc pssKb=${info.pss} rssKb=${info.rss} importance=${info.importance}",
          ),
        )
      }
      if (info.timestamp > newestTimestamp) {
        newestTimestamp = info.timestamp
      }
    }
    if (newestTimestamp > lastReportedMs) {
      framePreferences.setLastExitReasonTimestampMs(newestTimestamp)
    }
  }

  fun setCustomKey(key: String, value: String) {
    val cl = crashlytics ?: return
    if (!active) return
    setCrashlyticsKeyInternal(cl, key, value)
  }

  fun logScreenView(screenName: String) {
    logEvent(
      name = TelemetrySanitizer.SCREEN_VIEW_EVENT,
      params = mapOf("screen_name" to screenName, "screen_class" to screenName),
    )
  }

  fun logEvent(name: String, params: Map<String, Any?> = emptyMap()) {
    val fa = analytics ?: return
    if (!active) return
    val clean = TelemetrySanitizer.sanitizeEvent(name, params) ?: return
    val bundle = Bundle()
    for ((k, v) in clean) {
      when (v) {
        is String -> bundle.putString(k, v)
        is Boolean -> bundle.putBoolean(k, v)
        is Int -> bundle.putLong(k, v.toLong())
        is Long -> bundle.putLong(k, v)
        is Double -> bundle.putDouble(k, v)
      }
    }
    fa.logEvent(name, bundle)
  }

  fun startTrace(
    name: String,
    attributes: Map<String, String> = emptyMap(),
  ): TraceHandle? {
    val fp = performance ?: return null
    if (!active) return null
    val cleanAttrs = TelemetrySanitizer.sanitizeTraceAttributes(name, attributes) ?: return null
    return runCatching {
      val trace = fp.newTrace(name)
      for ((k, v) in cleanAttrs) {
        trace.putAttribute(k, v)
      }
      trace.start()
      TraceHandle(trace, name)
    }.getOrNull()
  }

  fun stopTrace(
    handle: TraceHandle?,
    attributes: Map<String, String> = emptyMap(),
    metrics: Map<String, Long> = emptyMap(),
  ) {
    if (handle == null || !active) return
    val cleanAttrs = TelemetrySanitizer.sanitizeTraceAttributes(handle.name, attributes) ?: return
    runCatching {
      for ((k, v) in cleanAttrs) {
        handle.trace.putAttribute(k, v)
      }
      for ((k, v) in metrics) {
        if (!TelemetrySanitizer.isForbiddenKey(k)) {
          handle.trace.putMetric(k, v)
        }
      }
      handle.trace.stop()
    }
  }

  fun startNamedTrace(
    name: String,
    attributes: Map<String, String> = emptyMap(),
  ) {
    if (!active) return
    val handle = startTrace(name, attributes) ?: return
    activeNamedTraces.put(name, handle)
  }

  fun stopNamedTrace(
    name: String,
    attributes: Map<String, String> = emptyMap(),
    metrics: Map<String, Long> = emptyMap(),
  ) {
    val handle = activeNamedTraces.remove(name) ?: return
    stopTrace(handle, attributes, metrics)
  }

  fun cancelNamedTrace(name: String) {
    activeNamedTraces.remove(name)
  }

  fun recordTrimMemory(level: Int, inForeground: Boolean) {
    if (!active) return
    val attrs = mapOf(
      "trim_level" to level.toString(),
      "foreground" to inForeground.toString(),
    )
    setCustomKey("trim_level", level.toString())
    setCustomKey("trim_foreground", inForeground.toString())
    val handle = startTrace("memory_trim", attrs)
    stopTrace(handle)
  }

  private fun setCrashlyticsKeyInternal(cl: FirebaseCrashlytics, key: String, value: String) {
    val clean = TelemetrySanitizer.sanitizeCrashlyticsKey(key, value) ?: return
    cl.setCustomKey(clean.first, clean.second)
  }

  private fun exitReasonName(reason: Int): String = when (reason) {
    ApplicationExitInfo.REASON_EXIT_SELF -> "EXIT_SELF"
    ApplicationExitInfo.REASON_SIGNALED -> "SIGNALED"
    ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW_MEMORY"
    ApplicationExitInfo.REASON_CRASH -> "CRASH"
    ApplicationExitInfo.REASON_CRASH_NATIVE -> "CRASH_NATIVE"
    ApplicationExitInfo.REASON_ANR -> "ANR"
    ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "INITIALIZATION_FAILURE"
    ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "PERMISSION_CHANGE"
    ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "EXCESSIVE_RESOURCE_USAGE"
    ApplicationExitInfo.REASON_USER_REQUESTED -> "USER_REQUESTED"
    ApplicationExitInfo.REASON_USER_STOPPED -> "USER_STOPPED"
    ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "DEPENDENCY_DIED"
    ApplicationExitInfo.REASON_PACKAGE_STATE_CHANGE -> "PACKAGE_STATE_CHANGE"
    ApplicationExitInfo.REASON_OTHER -> "OTHER"
    else -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && reason == ApplicationExitInfo.REASON_PACKAGE_UPDATED) {
      "PACKAGE_UPDATED"
    } else {
      "UNKNOWN_$reason"
    }
  }
}
