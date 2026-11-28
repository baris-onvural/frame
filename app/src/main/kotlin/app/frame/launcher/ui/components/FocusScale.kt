package app.frame.launcher.ui.components

/**
 * §8.15 Focus scale rules:
 * - Cards grow by a fixed 12 px (6 dp) in width: `scale = 1 + 12 / widthPx`.
 * - Text items (system band) scale to 1.12x.
 * - Glyphs (dock logos, keyboard keys) keep their own equal-visual-weight / key scales.
 */
object FocusScale {
  const val CARD_GROW_PX = 12f
  const val TEXT_ITEM = 1.12f

  fun forCard(widthPx: Float): Float {
    return if (widthPx > 0f) 1f + CARD_GROW_PX / widthPx else 1f
  }
}
