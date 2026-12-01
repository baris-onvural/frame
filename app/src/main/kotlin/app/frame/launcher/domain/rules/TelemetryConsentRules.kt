package app.frame.launcher.domain.rules

/**
 * Pure consent-gating rules for Frame's telemetry data notice.
 */
object TelemetryConsentRules {
  /**
   * Bump this version whenever the data notice changes in a way that requires re-consent
   * from existing users on update.
   */
  const val CURRENT_NOTICE_VERSION = 1

  enum class GateDecision {
    /** New install: Data step runs as step 2 inside the full setup flow. */
    FULL_SETUP,
    /** Existing user (1.0.x update or notice version bump): show Data step once before home. */
    STANDALONE_NOTICE,
    /** Current notice version already accepted: proceed directly. */
    ACCEPTED,
  }

  fun decideGate(
    onboarded: Boolean,
    acceptedNoticeVersion: Int,
    currentNoticeVersion: Int = CURRENT_NOTICE_VERSION,
  ): GateDecision {
    if (!onboarded) return GateDecision.FULL_SETUP
    if (acceptedNoticeVersion < currentNoticeVersion) return GateDecision.STANDALONE_NOTICE
    return GateDecision.ACCEPTED
  }

  fun isCollectionAllowed(
    acceptedNoticeVersion: Int,
    currentNoticeVersion: Int = CURRENT_NOTICE_VERSION,
  ): Boolean = acceptedNoticeVersion >= currentNoticeVersion

  /**
   * Stock launcher packages disabled by `scripts/setup-tv.sh` when Frame is installed as
   * the sole home screen. (`setupwraith`, also disabled by the script, is a setup interceptor,
   * not a home screen, so it does not count.)
   */
  val STOCK_LAUNCHER_PACKAGES: Set<String> = setOf(
    "com.google.android.apps.tv.launcherx",
  )

  /**
   * Real home screens among `CATEGORY_HOME` resolvers. System fallbacks such as
   * `com.android.tv.settings/.system.FallbackHome` register with a negative priority
   * (-1000 on the target TV) and only show a blank screen, so they never count.
   */
  fun realHomePackages(resolvers: List<Pair<String, Int>>): Set<String> =
    resolvers.filter { (_, priority) -> priority >= 0 }.map { it.first }.toSet()

  /**
   * Returns true if at least one home screen other than Frame is currently enabled on the
   * device (meaning uninstalling Frame will fall back to it rather than leaving no home app).
   */
  fun hasEnabledOtherHomeApp(
    framePackageName: String,
    enabledHomePackages: Set<String>,
    stockLauncherEnabledStates: Map<String, Boolean>,
  ): Boolean {
    val hasOtherCategoryHome = enabledHomePackages.any { pkg ->
      pkg != framePackageName && stockLauncherEnabledStates[pkg] != false
    }
    if (hasOtherCategoryHome) return true
    return stockLauncherEnabledStates.values.any { it }
  }
}
