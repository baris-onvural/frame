package app.frame.launcher.domain.rules

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeOverrideRulesTest {

  private val ownPkg = "app.frame.launcher"
  private val otherHomes = setOf("com.google.android.apps.tv.launcherx", "com.google.android.tvlauncher")

  @Test
  fun redirectsOnlyForOtherHomePackagesWhenNotDreaming() {
    assertTrue(
      HomeOverrideRules.shouldRedirectToFrame(
        eventPackage = "com.google.android.apps.tv.launcherx",
        otherHomePackages = otherHomes,
        ownPackage = ownPkg,
        isDreaming = false,
        nowMs = 10_000L,
        lastRedirectMs = 0L,
      ),
    )

    // Never redirect while Frame screensaver is active.
    assertFalse(
      HomeOverrideRules.shouldRedirectToFrame(
        eventPackage = "com.google.android.apps.tv.launcherx",
        otherHomePackages = otherHomes,
        ownPackage = ownPkg,
        isDreaming = true,
        nowMs = 10_000L,
        lastRedirectMs = 0L,
      ),
    )

    // Never redirect for non-home apps (e.g. Google Assistant, Settings, Cast, Netflix).
    assertFalse(
      HomeOverrideRules.shouldRedirectToFrame(
        eventPackage = "com.google.android.katniss",
        otherHomePackages = otherHomes,
        ownPackage = ownPkg,
        isDreaming = false,
        nowMs = 10_000L,
        lastRedirectMs = 0L,
      ),
    )

    // Never redirect for own package or blank package.
    assertFalse(
      HomeOverrideRules.shouldRedirectToFrame(
        eventPackage = ownPkg,
        otherHomePackages = otherHomes + ownPkg,
        ownPackage = ownPkg,
        isDreaming = false,
        nowMs = 10_000L,
        lastRedirectMs = 0L,
      ),
    )
    assertFalse(
      HomeOverrideRules.shouldRedirectToFrame(
        eventPackage = null,
        otherHomePackages = otherHomes,
        ownPackage = ownPkg,
        isDreaming = false,
        nowMs = 10_000L,
        lastRedirectMs = 0L,
      ),
    )
  }

  @Test
  fun debouncesRepeatedWindowStateEvents() {
    assertFalse(
      HomeOverrideRules.shouldRedirectToFrame(
        eventPackage = "com.google.android.apps.tv.launcherx",
        otherHomePackages = otherHomes,
        ownPackage = ownPkg,
        isDreaming = false,
        nowMs = 10_250L,
        lastRedirectMs = 10_000L,
      ),
    )
    assertTrue(
      HomeOverrideRules.shouldRedirectToFrame(
        eventPackage = "com.google.android.apps.tv.launcherx",
        otherHomePackages = otherHomes,
        ownPackage = ownPkg,
        isDreaming = false,
        nowMs = 10_400L,
        lastRedirectMs = 10_000L,
      ),
    )
  }

  @Test
  fun parsesEnabledAccessibilityServicesInFullAndShortForms() {
    val serviceClass = "app.frame.launcher.home.FrameHomeAccessibilityService"
    assertTrue(
      HomeOverrideRules.isAccessibilityServiceEnabled(
        enabledServicesSetting = "com.other/.Service:$ownPkg/$serviceClass",
        ownPackage = ownPkg,
        serviceClassName = serviceClass,
      ),
    )
    assertTrue(
      HomeOverrideRules.isAccessibilityServiceEnabled(
        enabledServicesSetting = "$ownPkg/.home.FrameHomeAccessibilityService",
        ownPackage = ownPkg,
        serviceClassName = serviceClass,
      ),
    )
    assertFalse(
      HomeOverrideRules.isAccessibilityServiceEnabled(
        enabledServicesSetting = "com.other/.Service",
        ownPackage = ownPkg,
        serviceClassName = serviceClass,
      ),
    )
    assertFalse(
      HomeOverrideRules.isAccessibilityServiceEnabled(
        enabledServicesSetting = null,
        ownPackage = ownPkg,
        serviceClassName = serviceClass,
      ),
    )
  }

  @Test
  fun homeOverrideActiveWhenEitherDefaultOrAccessibilityEnabled() {
    assertFalse(HomeOverrideRules.isHomeOverrideActive(isDefaultLauncher = false, isAccessibilityEnabled = false))
    assertTrue(HomeOverrideRules.isHomeOverrideActive(isDefaultLauncher = true, isAccessibilityEnabled = false))
    assertTrue(HomeOverrideRules.isHomeOverrideActive(isDefaultLauncher = false, isAccessibilityEnabled = true))
    assertTrue(HomeOverrideRules.isHomeOverrideActive(isDefaultLauncher = true, isAccessibilityEnabled = true))
  }
}
