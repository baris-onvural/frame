package app.frame.launcher.domain.rules

import app.frame.launcher.data.LanguagePreferencesRules
import app.frame.launcher.data.SetupLanguageChoices
import org.junit.Assert.assertEquals
import org.junit.Test

class FramePanelRulesTest {

  @Test
  fun rowsIncludePermissionOnlyWhenNotGranted() {
    assertEquals(
      listOf(
        FramePanelSection.PLATFORMS,
        FramePanelSection.LANGUAGES,
        FramePanelSection.TRAKT,
        FramePanelSection.PERMISSION,
        FramePanelSection.ABOUT,
      ),
      FramePanelRules.rows(hasTvPermission = false),
    )

    assertEquals(
      listOf(
        FramePanelSection.PLATFORMS,
        FramePanelSection.LANGUAGES,
        FramePanelSection.TRAKT,
        FramePanelSection.ABOUT,
      ),
      FramePanelRules.rows(hasTvPermission = true),
    )
  }

  @Test
  fun rowsIncludeHomeButtonAndHiddenAppsConditionally() {
    assertEquals(
      listOf(
        FramePanelSection.PLATFORMS,
        FramePanelSection.LANGUAGES,
        FramePanelSection.TRAKT,
        FramePanelSection.HOME_BUTTON,
        FramePanelSection.HIDDEN_APPS,
        FramePanelSection.ABOUT,
      ),
      FramePanelRules.rows(
        hasTvPermission = true,
        hasHomeOverride = false,
        hasHiddenApps = true,
      ),
    )

    assertEquals("not set", FramePanelRules.formatHomeButtonSummary("not set"))
    assertEquals("3 hidden", FramePanelRules.formatHiddenAppsSummary(3, "%1\$d hidden"))
    assertEquals("0 gizli", FramePanelRules.formatHiddenAppsSummary(-2, "%1\$d gizli"))
  }

  @Test
  fun clampRowIndexHandlesShrinkingListWhenPermissionGranted() {
    val afterGrant = FramePanelRules.rows(hasTvPermission = true)
    assertEquals(3, FramePanelRules.clampRowIndex(4, afterGrant))
    assertEquals(0, FramePanelRules.clampRowIndex(-1, afterGrant))
    assertEquals(2, FramePanelRules.clampRowIndex(2, afterGrant))
  }

  @Test
  fun platformsSummaryUsesSelectedCount() {
    assertEquals("6 selected", FramePanelRules.formatPlatformsSummary(6, "%1\$d selected"))
    assertEquals("0 seçili", FramePanelRules.formatPlatformsSummary(0, "%1\$d seçili"))
    assertEquals("0 selected", FramePanelRules.formatPlatformsSummary(-3, "%1\$d selected"))
  }

  @Test
  fun languagesSummaryFormatsEachFieldInItsOwnNameAndRules() {
    val choices = SetupLanguageChoices(
      uiLanguage = "en",
      titleLanguage = LanguagePreferencesRules.LANG_ORIGINAL,
      logoLanguage = LanguagePreferencesRules.LANG_GLOBAL,
      summaryLanguage = "tr",
    )
    assertEquals(
      "English · Original · Türkçe",
      FramePanelRules.formatLanguagesSummary(
        choices = choices,
        originalLabel = "Original",
        globalLabel = "Global",
        uppercase = false,
      ),
    )
    assertEquals(
      "ENGLISH · ORIGINAL · TÜRKÇE",
      FramePanelRules.formatLanguagesSummary(
        choices = choices,
        originalLabel = "Original",
        globalLabel = "Global",
        uppercase = true,
      ),
    )

    val turkishUiChoices = SetupLanguageChoices(
      uiLanguage = "tr",
      titleLanguage = LanguagePreferencesRules.LANG_GLOBAL,
      logoLanguage = LanguagePreferencesRules.LANG_ORIGINAL,
      summaryLanguage = LanguagePreferencesRules.LANG_GLOBAL,
    )
    assertEquals(
      "TÜRKÇE · GLOBAL · GLOBAL",
      FramePanelRules.formatLanguagesSummary(
        choices = turkishUiChoices,
        originalLabel = "Orijinal",
        globalLabel = "Global",
        uppercase = true,
      ),
    )
  }

  @Test
  fun traktPermissionAndAboutSummariesMatchSpec() {
    assertEquals("@alice", FramePanelRules.formatTraktSummary(true, "alice", "not connected"))
    assertEquals("@bob", FramePanelRules.formatTraktSummary(true, "@bob", "not connected"))
    assertEquals("@trakt", FramePanelRules.formatTraktSummary(true, "  ", "not connected"))
    assertEquals("not connected", FramePanelRules.formatTraktSummary(false, "alice", "not connected"))
    assertEquals("bağlı değil", FramePanelRules.formatTraktSummary(false, null, "bağlı değil"))
    assertEquals("not granted", FramePanelRules.formatPermissionSummary("not granted"))
    assertEquals("0.2.0-stage1", FramePanelRules.formatAboutSummary("0.2.0-stage1"))
    assertEquals(
      "1.0.0 · 1.1.0 available",
      FramePanelRules.formatAboutSummary("1.0.0", "1.1.0", "%1\$s · %2\$s available"),
    )
    assertEquals(
      "1.0.0 · 1.1.0 çıktı",
      FramePanelRules.formatAboutSummary("1.0.0", "1.1.0", "%1\$s · %2\$s çıktı"),
    )
  }
}
