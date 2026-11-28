package app.frame.launcher.domain.rules

/**
 * Pure decision rules for the ADB-less Home button override via AccessibilityService.
 *
 * Frame never hardcodes vendor launcher package names: `otherHomePackages` is resolved
 * dynamically from PackageManager (`ACTION_MAIN` + `CATEGORY_HOME`, excluding Frame).
 */
object HomeOverrideRules {
  const val REDIRECT_DEBOUNCE_MS = 400L

  fun shouldRedirectToFrame(
    eventPackage: String?,
    otherHomePackages: Set<String>,
    ownPackage: String,
    isDreaming: Boolean,
    nowMs: Long,
    lastRedirectMs: Long,
  ): Boolean {
    if (isDreaming) return false
    val pkg = eventPackage?.trim().orEmpty()
    if (pkg.isEmpty() || pkg == ownPackage) return false
    if (pkg !in otherHomePackages) return false
    if (lastRedirectMs > 0L && (nowMs - lastRedirectMs) in 0L until REDIRECT_DEBOUNCE_MS) {
      return false
    }
    return true
  }

  /**
   * Checks whether Frame's accessibility service is listed in
   * `Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES` (colon-separated `pkg/class` or `pkg/.ShortClass`).
   */
  fun isAccessibilityServiceEnabled(
    enabledServicesSetting: String?,
    ownPackage: String,
    serviceClassName: String,
  ): Boolean {
    if (enabledServicesSetting.isNullOrBlank()) return false
    val shortClass = if (serviceClassName.startsWith(ownPackage)) {
      serviceClassName.removePrefix(ownPackage)
    } else {
      serviceClassName
    }
    val fullTarget = "$ownPackage/$serviceClassName"
    val shortTarget = "$ownPackage/$shortClass"
    return enabledServicesSetting
      .split(':')
      .map { it.trim() }
      .any { entry ->
        entry.equals(fullTarget, ignoreCase = false) ||
          entry.equals(shortTarget, ignoreCase = false)
      }
  }

  fun isHomeOverrideActive(
    isDefaultLauncher: Boolean,
    isAccessibilityEnabled: Boolean,
  ): Boolean = isDefaultLauncher || isAccessibilityEnabled
}
