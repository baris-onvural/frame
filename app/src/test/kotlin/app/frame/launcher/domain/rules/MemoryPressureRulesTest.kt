package app.frame.launcher.domain.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryPressureRulesTest {
  private fun healthySnapshot(
    nowMs: Long = 30_000L,
    lastWakeMs: Long = 0L,
    lastTrimMs: Long = Long.MIN_VALUE,
    lowMemory: Boolean = false,
    availMemBytes: Long = 600L * 1024L * 1024L,
    thresholdBytes: Long = 160L * 1024L * 1024L,
    totalMemBytes: Long = 1_920L * 1024L * 1024L,
  ) = MemoryPressureRules.MemorySnapshot(
    lowMemory = lowMemory,
    availMemBytes = availMemBytes,
    thresholdBytes = thresholdBytes,
    totalMemBytes = totalMemBytes,
    nowElapsedMs = nowMs,
    lastWakeOrStartElapsedMs = lastWakeMs,
    lastPressureTrimElapsedMs = lastTrimMs,
  )

  @Test
  fun blocksDuringWakeOrStartSettleWindowAndOpensAfter() {
    val during = healthySnapshot(nowMs = MemoryPressureRules.WAKE_SETTLE_MIN_MS - 1L, lastWakeMs = 0L)
    assertEquals(MemoryPressureRules.BlockReason.SETTLE_WINDOW, MemoryPressureRules.blockReason(during))
    assertTrue(MemoryPressureRules.isUnderPressure(during))

    val after = healthySnapshot(nowMs = MemoryPressureRules.WAKE_SETTLE_MIN_MS, lastWakeMs = 0L)
    assertNull(MemoryPressureRules.blockReason(after))
    assertFalse(MemoryPressureRules.isUnderPressure(after))
  }

  @Test
  fun blocksWhenLowMemoryFlagIsSet() {
    val snap = healthySnapshot(lowMemory = true)
    assertEquals(MemoryPressureRules.BlockReason.LOW_MEMORY_FLAG, MemoryPressureRules.blockReason(snap))
    assertTrue(MemoryPressureRules.isUnderPressure(snap))
  }

  @Test
  fun blocksWhenAvailMemAtOrBelowThresholdPlusComputedHeadroom() {
    val total = 1_920L * 1024L * 1024L
    val threshold = 160L * 1024L * 1024L
    val required = MemoryPressureRules.requiredAvailMemBytes(threshold, total)
    assertEquals(threshold + total / MemoryPressureRules.HEADROOM_DIVISOR, required)

    val atLimit = healthySnapshot(availMemBytes = required, thresholdBytes = threshold, totalMemBytes = total)
    assertEquals(MemoryPressureRules.BlockReason.AVAIL_BELOW_HEADROOM, MemoryPressureRules.blockReason(atLimit))

    val aboveLimit = healthySnapshot(availMemBytes = required + 1L, thresholdBytes = threshold, totalMemBytes = total)
    assertNull(MemoryPressureRules.blockReason(aboveLimit))
  }

  @Test
  fun blocksDuringTrimPressureCooldownAndExpiresAfter() {
    val during = healthySnapshot(nowMs = 40_000L, lastTrimMs = 30_000L)
    assertEquals(MemoryPressureRules.BlockReason.RECENT_TRIM_PRESSURE, MemoryPressureRules.blockReason(during))

    val expired = healthySnapshot(
      nowMs = 30_000L + MemoryPressureRules.TRIM_PRESSURE_COOLDOWN_MS,
      lastTrimMs = 30_000L,
    )
    assertNull(MemoryPressureRules.blockReason(expired))
  }

  @Test
  fun uiHiddenIsNotTreatedAsMemoryPressureTrim() {
    assertFalse(MemoryPressureRules.isPressureTrimLevel(CacheBudgetRules.TRIM_UI_HIDDEN))
    assertTrue(MemoryPressureRules.isPressureTrimLevel(CacheBudgetRules.TRIM_RUNNING_LOW))
    assertTrue(MemoryPressureRules.isPressureTrimLevel(CacheBudgetRules.TRIM_RUNNING_CRITICAL))
    assertTrue(MemoryPressureRules.isPressureTrimLevel(CacheBudgetRules.TRIM_BACKGROUND))
    assertTrue(MemoryPressureRules.isPressureTrimLevel(80))
  }
}
