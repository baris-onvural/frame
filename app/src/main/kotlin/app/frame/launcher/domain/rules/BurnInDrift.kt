package app.frame.launcher.domain.rules

import kotlin.math.floor

data class DriftOffset(
  val xPx: Float,
  val yPx: Float,
)

/**
 * §10.5 Burn-in safety drift math using the 2D R2 low-discrepancy sequence (plastic constant φ₂).
 * - Cinema composition offsets stay within ±[maxOffsetPx] (32 px in 1920 × 1080 design units).
 * - Consecutive steps never produce the same offset and cover the box evenly without clumping.
 * - Rest / empty-cache brand mark is born at R2 positions, one per cycle (see [restMarkFractionForCycle]).
 */
object BurnInDrift {
  const val CINEMA_MAX_OFFSET_PX = 32f

  // 2D R2 constants: φ₂ ≈ 1.324717957244746, α₁ = 1/φ₂, α₂ = 1/φ₂²
  private const val ALPHA_1 = 0.7548776662466927
  private const val ALPHA_2 = 0.5698402909980532
  private const val SEED = 0.5

  /** Returns normalized coordinates in [0, 1) × [0, 1) for [step] (>= 0). */
  fun r2UnitAt(step: Int): Pair<Float, Float> {
    val n = (step.coerceAtLeast(0) + 1).toDouble()
    val u = frac(SEED + n * ALPHA_1)
    val v = frac(SEED + n * ALPHA_2)
    return u.toFloat() to v.toFloat()
  }

  /**
   * Returns the cinema composition offset for [step] inside [-maxOffsetPx, +maxOffsetPx]
   * in 1920 × 1080 design units.
   */
  fun cinemaOffsetAt(
    step: Int,
    maxOffsetPx: Float = CINEMA_MAX_OFFSET_PX,
  ): DriftOffset {
    val bound = maxOffsetPx.coerceAtLeast(0f)
    if (bound == 0f) return DriftOffset(0f, 0f)
    val (u, v) = r2UnitAt(step)
    val x = ((u * 2f) - 1f) * bound
    val y = ((v * 2f) - 1f) * bound
    return DriftOffset(
      xPx = x.coerceIn(-bound, bound),
      yPx = y.coerceIn(-bound, bound),
    )
  }

  /**
   * §10.5 "Rest after an hour": the brand mark is born (opening motion) at a new position each cycle
   * (its F corner is the anchor and never moves),
   * holds [REST_MARK_HOLD_MS], fades out over [REST_MARK_FADE_MS], then the screen stays black for
   * [REST_MARK_BLACK_MS] before the next cycle.
   */
  const val REST_MARK_HOLD_MS = 6_000L
  const val REST_MARK_FADE_MS = 1_000L
  const val REST_MARK_BLACK_MS = 2_000L
  const val REST_MARK_CYCLE_MS = REST_MARK_HOLD_MS + REST_MARK_FADE_MS + REST_MARK_BLACK_MS

  /** Index of the rest cycle that [elapsedMs] falls in (0-based). */
  fun restMarkCycleAt(elapsedMs: Long): Int =
    (elapsedMs.coerceAtLeast(0L) / REST_MARK_CYCLE_MS).toInt()

  /**
   * Mark opacity at [elapsedMs]: 1 while born and holding, linear fade to 0 over the fade, 0 during the black.
   * With [smoothFade] false (reduced motion) the fade is a cut at the end of the fade window.
   */
  fun restMarkAlphaAt(elapsedMs: Long, smoothFade: Boolean = true): Float {
    val t = elapsedMs.coerceAtLeast(0L) % REST_MARK_CYCLE_MS
    return when {
      t < REST_MARK_HOLD_MS -> 1f
      t < REST_MARK_HOLD_MS + REST_MARK_FADE_MS ->
        if (smoothFade) 1f - (t - REST_MARK_HOLD_MS).toFloat() / REST_MARK_FADE_MS.toFloat() else 1f
      else -> 0f
    }
  }

  /**
   * Normalized [0, 1] × [0, 1] position (inside the safe-area travel box) of the mark born in [cycle],
   * taken from the R2 sequence so consecutive cycles never share a place and the box is covered evenly.
   */
  fun restMarkFractionForCycle(cycle: Int): Pair<Float, Float> = r2UnitAt(cycle)

  private fun frac(x: Double): Double = x - floor(x)
}

/**
 * Tracks cinema frame transitions and advances [offset] from [BurnInDrift.cinemaOffsetAt]
 * during the dip to black (`shownPath == null`), never mid-fade or twice for the same dip.
 */
class CinemaDriftTracker(
  private val maxOffsetPx: Float = BurnInDrift.CINEMA_MAX_OFFSET_PX,
) {
  var step: Int = 0
    private set
  var offset: DriftOffset = DriftOffset(0f, 0f)
    private set

  private var armed = false
  private var lastNonNullPath: String? = null
  private var shiftedInCurrentDip = false

  fun reset() {
    armed = false
    lastNonNullPath = null
    shiftedInCurrentDip = false
    offset = DriftOffset(0f, 0f)
  }

  fun onState(
    cinemaMode: Boolean,
    shownPath: String?,
    isTransparent: Boolean = true,
  ): DriftOffset {
    if (!cinemaMode) {
      reset()
      return offset
    }
    if (!armed) {
      if (shownPath == null) {
        if (!isTransparent) return offset
        armed = true
        advance()
        shiftedInCurrentDip = true
      } else {
        armed = true
        shiftedInCurrentDip = false
        offset = DriftOffset(0f, 0f)
        lastNonNullPath = shownPath
      }
      return offset
    }
    if (shownPath == null) {
      if (!shiftedInCurrentDip && isTransparent && lastNonNullPath != null) {
        advance()
        shiftedInCurrentDip = true
      }
    } else {
      if (!shiftedInCurrentDip && isTransparent && lastNonNullPath != null && shownPath != lastNonNullPath) {
        advance()
      }
      lastNonNullPath = shownPath
      shiftedInCurrentDip = false
    }
    return offset
  }

  private fun advance() {
    offset = BurnInDrift.cinemaOffsetAt(step, maxOffsetPx)
    step += 1
  }
}
