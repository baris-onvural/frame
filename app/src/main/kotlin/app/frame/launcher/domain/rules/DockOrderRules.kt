package app.frame.launcher.domain.rules

/**
 * §8.5 / §8.12 initial dock order (only used while the user has not saved an order of their own):
 * 1. the platforms chosen in setup, in setup order;
 * 2. the other dock-eligible apps, in their existing order;
 * 3. video and live apps (YouTube, Twitch, Kick; §11.8) last.
 * An app that was not chosen in setup never comes before a chosen one. A saved user order is never touched.
 */
object DockOrderRules {
  fun initialOrder(
    dockIds: List<String>,
    selectedPlatformIds: List<String>?,
    isVideoOrLive: (String) -> Boolean = LiveDataRules::isVideoOrLivePlatform,
  ): List<String> {
    val present = dockIds.toSet()
    val chosen = selectedPlatformIds
      .orEmpty()
      .filter { it in present && !isVideoOrLive(it) }
      .distinct()
    val chosenSet = chosen.toSet()
    val others = dockIds.filter { it !in chosenSet && !isVideoOrLive(it) }
    val video = dockIds.filter { it !in chosenSet && isVideoOrLive(it) }
    return chosen + others + video
  }
}
