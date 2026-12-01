package app.frame.launcher.domain.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TelemetryConsentRulesTest {

  @Test
  fun `new install always enters full setup`() {
    assertEquals(
      TelemetryConsentRules.GateDecision.FULL_SETUP,
      TelemetryConsentRules.decideGate(
        onboarded = false,
        acceptedNoticeVersion = 0,
        currentNoticeVersion = 1,
      ),
    )
    assertEquals(
      TelemetryConsentRules.GateDecision.FULL_SETUP,
      TelemetryConsentRules.decideGate(
        onboarded = false,
        acceptedNoticeVersion = 1,
        currentNoticeVersion = 1,
      ),
    )
  }

  @Test
  fun `updating onboarded 1_0_x user sees standalone data notice once`() {
    assertEquals(
      TelemetryConsentRules.GateDecision.STANDALONE_NOTICE,
      TelemetryConsentRules.decideGate(
        onboarded = true,
        acceptedNoticeVersion = 0,
        currentNoticeVersion = 1,
      ),
    )
  }

  @Test
  fun `notice version bump re-prompts onboarded user`() {
    assertEquals(
      TelemetryConsentRules.GateDecision.STANDALONE_NOTICE,
      TelemetryConsentRules.decideGate(
        onboarded = true,
        acceptedNoticeVersion = 1,
        currentNoticeVersion = 2,
      ),
    )
  }

  @Test
  fun `accepted current notice proceeds directly`() {
    assertEquals(
      TelemetryConsentRules.GateDecision.ACCEPTED,
      TelemetryConsentRules.decideGate(
        onboarded = true,
        acceptedNoticeVersion = 1,
        currentNoticeVersion = 1,
      ),
    )
    assertTrue(TelemetryConsentRules.isCollectionAllowed(acceptedNoticeVersion = 1, currentNoticeVersion = 1))
    assertFalse(TelemetryConsentRules.isCollectionAllowed(acceptedNoticeVersion = 0, currentNoticeVersion = 1))
  }

  @Test
  fun `another enabled category home app allows one-press uninstall`() {
    assertTrue(
      TelemetryConsentRules.hasEnabledOtherHomeApp(
        framePackageName = "app.frame.launcher",
        enabledHomePackages = setOf("app.frame.launcher", "com.google.android.apps.tv.launcherx"),
        stockLauncherEnabledStates = mapOf(
          "com.google.android.apps.tv.launcherx" to true,
          "com.google.android.tungsten.setupwraith" to true,
        ),
      ),
    )
    // Non-Google TV device where stock launcherx isn't installed, but another home app is enabled.
    assertTrue(
      TelemetryConsentRules.hasEnabledOtherHomeApp(
        framePackageName = "app.frame.launcher",
        enabledHomePackages = setOf("app.frame.launcher", "com.tcl.launcher"),
        stockLauncherEnabledStates = emptyMap(),
      ),
    )
  }

  @Test
  fun `disabled stock launchers and no other home app requires restore guide`() {
    assertFalse(
      TelemetryConsentRules.hasEnabledOtherHomeApp(
        framePackageName = "app.frame.launcher",
        enabledHomePackages = setOf("app.frame.launcher"),
        stockLauncherEnabledStates = mapOf(
          "com.google.android.apps.tv.launcherx" to false,
          "com.google.android.tungsten.setupwraith" to false,
        ),
      ),
    )
    assertFalse(
      TelemetryConsentRules.hasEnabledOtherHomeApp(
        framePackageName = "app.frame.launcher",
        enabledHomePackages = emptySet(),
        stockLauncherEnabledStates = emptyMap(),
      ),
    )
  }

  @Test
  fun `enabled stock launcher package still counts even if missing from home query`() {
    assertTrue(
      TelemetryConsentRules.hasEnabledOtherHomeApp(
        framePackageName = "app.frame.launcher",
        enabledHomePackages = setOf("app.frame.launcher"),
        stockLauncherEnabledStates = mapOf(
          "com.google.android.apps.tv.launcherx" to true,
          "com.google.android.tungsten.setupwraith" to false,
        ),
      ),
    )
  }
  @Test
  fun `system fallback home with negative priority is not a real home screen`() {
    // Measured on the target TV: Frame (0) + com.android.tv.settings/.system.FallbackHome (-1000).
    val homes = TelemetryConsentRules.realHomePackages(
      listOf("app.frame.launcher" to 0, "com.android.tv.settings" to -1000),
    )
    assertEquals(setOf("app.frame.launcher"), homes)
    assertFalse(
      TelemetryConsentRules.hasEnabledOtherHomeApp(
        framePackageName = "app.frame.launcher",
        enabledHomePackages = homes,
        stockLauncherEnabledStates = mapOf("com.google.android.apps.tv.launcherx" to false),
      ),
    )
  }

  @Test
  fun `enabled setup interceptor alone is not a home screen`() {
    assertFalse(
      TelemetryConsentRules.hasEnabledOtherHomeApp(
        framePackageName = "app.frame.launcher",
        enabledHomePackages = setOf("app.frame.launcher"),
        stockLauncherEnabledStates = mapOf("com.google.android.apps.tv.launcherx" to false),
      ),
    )
  }
}
