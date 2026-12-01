package app.frame.launcher.domain.rules

/**
 * §11.6 & §8.16 Pure system memory-pressure and post-wake settle rules.
 *
 * Defers heavy background work (WebView prewarm, non-visible disk prep, cache sweeps,
 * stale catalog sync, update checks, and non-priority analysis) while the device is
 * recovering from a wake/cold-start storm or under LMK memory pressure.
 */
object MemoryPressureRules {
  const val TAG = "FrameMemGate"

  /** Minimum settle window after process start or ACTION_SCREEN_ON before heavy background work. */
  const val WAKE_SETTLE_MIN_MS = 10_000L

  /** Cooldown after an onTrimMemory pressure callback (RUNNING_LOW / RUNNING_CRITICAL / >= BACKGROUND). */
  const val TRIM_PRESSURE_COOLDOWN_MS = 15_000L

  /** Poll interval while waiting for memory pressure / settle window to clear. */
  const val PRESSURE_POLL_MS = 3_000L

  /**
   * Required headroom above Android's LMK [android.app.ActivityManager.MemoryInfo.threshold]
   * expressed as a fraction of total RAM (`totalMem / HEADROOM_DIVISOR`).
   */
  const val HEADROOM_DIVISOR = 12L

  data class MemorySnapshot(
    val lowMemory: Boolean,
    val availMemBytes: Long,
    val thresholdBytes: Long,
    val totalMemBytes: Long,
    val nowElapsedMs: Long,
    val lastWakeOrStartElapsedMs: Long,
    val lastPressureTrimElapsedMs: Long,
  )

  enum class BlockReason {
    SETTLE_WINDOW,
    LOW_MEMORY_FLAG,
    AVAIL_BELOW_HEADROOM,
    RECENT_TRIM_PRESSURE,
  }

  /**
   * True for trim levels that indicate actual memory pressure.
   * Excludes [CacheBudgetRules.TRIM_UI_HIDDEN] (20), which only signals backgrounding.
   */
  fun isPressureTrimLevel(level: Int): Boolean =
    level == CacheBudgetRules.TRIM_RUNNING_LOW ||
      level == CacheBudgetRules.TRIM_RUNNING_CRITICAL ||
      level >= CacheBudgetRules.TRIM_BACKGROUND

  fun requiredAvailMemBytes(thresholdBytes: Long, totalMemBytes: Long): Long {
    val safeThreshold = thresholdBytes.coerceAtLeast(0L)
    val headroom = if (totalMemBytes > 0L) totalMemBytes / HEADROOM_DIVISOR else 0L
    return safeThreshold + headroom
  }

  fun blockReason(snapshot: MemorySnapshot): BlockReason? {
    if (snapshot.lastWakeOrStartElapsedMs != Long.MIN_VALUE) {
      val sinceWake = snapshot.nowElapsedMs - snapshot.lastWakeOrStartElapsedMs
      if (sinceWake in 0L until WAKE_SETTLE_MIN_MS) {
        return BlockReason.SETTLE_WINDOW
      }
    }
    if (snapshot.lowMemory) {
      return BlockReason.LOW_MEMORY_FLAG
    }
    if (snapshot.availMemBytes <= requiredAvailMemBytes(snapshot.thresholdBytes, snapshot.totalMemBytes)) {
      return BlockReason.AVAIL_BELOW_HEADROOM
    }
    if (snapshot.lastPressureTrimElapsedMs != Long.MIN_VALUE) {
      val sinceTrim = snapshot.nowElapsedMs - snapshot.lastPressureTrimElapsedMs
      if (sinceTrim in 0L until TRIM_PRESSURE_COOLDOWN_MS) {
        return BlockReason.RECENT_TRIM_PRESSURE
      }
    }
    return null
  }

  fun isUnderPressure(snapshot: MemorySnapshot): Boolean = blockReason(snapshot) != null
}
