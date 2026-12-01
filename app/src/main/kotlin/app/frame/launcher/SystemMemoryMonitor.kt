package app.frame.launcher

import android.app.ActivityManager
import android.content.Context
import android.os.Process
import android.os.SystemClock
import android.util.Log
import app.frame.launcher.domain.rules.MemoryPressureRules

/**
 * §11.6 Process-wide system memory pressure and post-wake settle monitor.
 *
 * Combines `ActivityManager.getMemoryInfo()`, `onTrimMemory` pressure callbacks, and a short
 * settle window after process start or `ACTION_SCREEN_ON` so background work yields during
 * wake/cold-start memory storms.
 */
class SystemMemoryMonitor(
  context: Context,
  private val onGateTransition: (MemoryPressureRules.BlockReason?) -> Unit = {},
) {
  private val activityManager =
    context.applicationContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager

  @Volatile private var lastWakeOrStartElapsedMs: Long = Process.getStartElapsedRealtime()
  @Volatile private var lastPressureTrimElapsedMs: Long = Long.MIN_VALUE
  @Volatile private var lastLoggedReason: MemoryPressureRules.BlockReason? = null

  val lastWakeOrStartMs: Long get() = lastWakeOrStartElapsedMs

  fun onWakeOrScreenOn() {
    lastWakeOrStartElapsedMs = SystemClock.elapsedRealtime()
  }

  fun onTrimMemory(level: Int) {
    if (MemoryPressureRules.isPressureTrimLevel(level)) {
      lastPressureTrimElapsedMs = SystemClock.elapsedRealtime()
      Log.i(MemoryPressureRules.TAG, "pressure trim level=$level")
    }
  }

  fun currentBlockReason(): MemoryPressureRules.BlockReason? {
    val am = activityManager ?: return null
    val info = ActivityManager.MemoryInfo()
    am.getMemoryInfo(info)
    val snapshot = MemoryPressureRules.MemorySnapshot(
      lowMemory = info.lowMemory,
      availMemBytes = info.availMem,
      thresholdBytes = info.threshold,
      totalMemBytes = info.totalMem,
      nowElapsedMs = SystemClock.elapsedRealtime(),
      lastWakeOrStartElapsedMs = lastWakeOrStartElapsedMs,
      lastPressureTrimElapsedMs = lastPressureTrimElapsedMs,
    )
    val reason = MemoryPressureRules.blockReason(snapshot)
    if (reason != lastLoggedReason) {
      lastLoggedReason = reason
      val availMb = info.availMem / (1024L * 1024L)
      val threshMb = info.threshold / (1024L * 1024L)
      Log.i(
        MemoryPressureRules.TAG,
        if (reason != null) {
          "gate=blocked reason=$reason availMb=$availMb thresholdMb=$threshMb lowMem=${info.lowMemory}"
        } else {
          "gate=open availMb=$availMb thresholdMb=$threshMb"
        },
      )
      onGateTransition(reason)
    }
    return reason
  }

  fun isUnderPressure(): Boolean = currentBlockReason() != null
}
