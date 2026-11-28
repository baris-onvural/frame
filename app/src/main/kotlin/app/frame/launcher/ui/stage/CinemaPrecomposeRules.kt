package app.frame.launcher.ui.stage

/**
 * §8.16 Nothing heavy at the cut: while the trailer plays, the cinema layer for the current item is composed
 * invisibly under the opaque player ("frozen"), so the Back/End cut only switches it to the real cinema state.
 *
 * Frozen means: the layer is on and snapped (same visuals as the exit snap), but cinemaMode stays false, so the
 * advance loop, drift, idle timers and slate swaps (all keyed on cinemaMode) do not run and the current item
 * never changes.
 */
internal object CinemaPrecomposeRules {
  /** Compose starts this long after the trailer's first frame, so the trailer start is never slowed. */
  const val AFTER_FIRST_FRAME_MS = 1_500L

  fun canStart(
    trailerOpenFromHome: Boolean,
    firstFramePlayed: Boolean,
    sinceFirstFrameMs: Long,
    isCinemaFrameItem: Boolean,
  ): Boolean =
    trailerOpenFromHome && firstFramePlayed && sinceFirstFrameMs >= AFTER_FIRST_FRAME_MS && isCinemaFrameItem

  /** The cinema layer (scene scale, bars, HUD, logo, hidden UI) is composed. */
  fun layerOn(cinemaMode: Boolean, precomposed: Boolean): Boolean = cinemaMode || precomposed

  /** Layer drawn in its snapped form (no motion, no dip, no logo/slate). */
  fun snapped(trailerExitSnap: Boolean, precomposed: Boolean): Boolean = trailerExitSnap || precomposed

  /** Only the real cinema mode runs the advance loop, drift, idle timers and slate updates. */
  fun loopsRun(cinemaMode: Boolean): Boolean = cinemaMode

  /** What the composition sees: layer flag and snap flag. */
  data class Visual(val layerOn: Boolean, val snapped: Boolean)

  fun visual(cinemaMode: Boolean, precomposed: Boolean, trailerExitSnap: Boolean): Visual =
    Visual(layerOn(cinemaMode, precomposed), snapped(trailerExitSnap, precomposed))

  /** Back/End step 1 with a frozen layer: the visual is unchanged, so nothing is composed anew. */
  fun cutComposesAnew(precomposed: Boolean): Boolean {
    val before = visual(cinemaMode = false, precomposed = precomposed, trailerExitSnap = false)
    val after = visual(cinemaMode = true, precomposed = false, trailerExitSnap = true)
    return before != after
  }
}
