package app.frame.launcher.domain.rules

/**
 * §10.1 / §10.3 own-image frames follow the backdrop dip-to-black (no timings or easings of their own).
 * The backdrop dip state machine decides which path is on screen ([shownPath]); this picks which own-image
 * asset set the frame view must render for it, so the old image stays until black and the new one is
 * only opened once it is the shown path (intermediate images of fast presses never open).
 */
object OwnImageDipRules {
  /**
   * @param shownPath path on screen right now (null while black)
   * @param current what the frame view renders right now (path to assets), null for full-bleed
   * @param activePath path of the focused own-image item (null when the focused item is not an own image)
   * @param activeAssets loaded assets of the focused own-image item (null while loading)
   * @return the (path, assets) to render, or null when the frame view must be hidden (full-bleed)
   */
  fun <T : Any> resolve(
    shownPath: String?,
    current: Pair<String, T>?,
    activePath: String?,
    activeAssets: T?,
  ): Pair<String, T>? = when {
    shownPath == null -> current
    shownPath == activePath -> activeAssets?.let { activePath to it }
    current != null && shownPath == current.first -> current
    else -> null
  }
}
