package app.frame.launcher.domain.rules

import app.frame.launcher.data.LanguagePreferencesRules
import app.frame.launcher.data.SetupLanguageChoices
import java.util.Locale

/**
 * §8.7 System band › Frame settings panel rows (in display order).
 */
enum class FramePanelSection {
  PLATFORMS,
  LANGUAGES,
  TRAKT,
  PERMISSION,
  HOME_BUTTON,
  HIDDEN_APPS,
  ABOUT,
}

/**
 * §8.7 Frame panel row list and mono summary formatting rules.
 */
object FramePanelRules {

  fun rows(
    hasTvPermission: Boolean,
    hasHomeOverride: Boolean = true,
    hasHiddenApps: Boolean = false,
  ): List<FramePanelSection> = buildList {
    add(FramePanelSection.PLATFORMS)
    add(FramePanelSection.LANGUAGES)
    add(FramePanelSection.TRAKT)
    if (!hasTvPermission) {
      add(FramePanelSection.PERMISSION)
    }
    if (!hasHomeOverride) {
      add(FramePanelSection.HOME_BUTTON)
    }
    if (hasHiddenApps) {
      add(FramePanelSection.HIDDEN_APPS)
    }
    add(FramePanelSection.ABOUT)
  }

  fun clampRowIndex(index: Int, rows: List<FramePanelSection>): Int =
    if (rows.isEmpty()) 0 else index.coerceIn(0, rows.lastIndex)

  fun formatPlatformsSummary(selectedCount: Int, template: String): String =
    String.format(Locale.ROOT, template, selectedCount.coerceAtLeast(0))

  fun formatLanguageChoiceName(
    tag: String,
    originalLabel: String,
    globalLabel: String,
  ): String = when (tag.lowercase(Locale.US)) {
    LanguagePreferencesRules.LANG_ORIGINAL -> originalLabel
    LanguagePreferencesRules.LANG_GLOBAL -> globalLabel
    else -> LanguagePreferencesRules.languageEndonym(tag)
  }

  fun formatLanguagesSummary(
    choices: SetupLanguageChoices,
    originalLabel: String,
    globalLabel: String,
    uppercase: Boolean = false,
  ): String {
    val uiRaw = LanguagePreferencesRules.languageEndonym(choices.uiLanguage)
    val titleRaw = formatLanguageChoiceName(choices.titleLanguage, originalLabel, globalLabel)
    val summaryRaw = formatLanguageChoiceName(choices.summaryLanguage, originalLabel, globalLabel)
    if (!uppercase) {
      return "$uiRaw · $titleRaw · $summaryRaw"
    }
    fun upperOther(raw: String, tag: String): String {
      return if (tag.equals(LanguagePreferencesRules.LANG_ORIGINAL, ignoreCase = true) ||
        tag.equals(LanguagePreferencesRules.LANG_GLOBAL, ignoreCase = true)
      ) {
        uppercaseUiText(raw, choices.uiLanguage)
      } else {
        uppercaseUiText(raw, tag)
      }
    }
    val uiUpper = uppercaseUiText(uiRaw, choices.uiLanguage)
    val titleUpper = upperOther(titleRaw, choices.titleLanguage)
    val summaryUpper = upperOther(summaryRaw, choices.summaryLanguage)
    return "$uiUpper · $titleUpper · $summaryUpper"
  }

  fun formatTraktSummary(
    connected: Boolean,
    username: String?,
    notConnectedLabel: String,
  ): String {
    if (!connected) return notConnectedLabel
    val cleanUser = username?.trim()?.takeIf { it.isNotBlank() } ?: "trakt"
    return "@${cleanUser.removePrefix("@")}"
  }

  fun formatPermissionSummary(notGrantedLabel: String): String = notGrantedLabel

  fun formatHomeButtonSummary(notSetLabel: String): String = notSetLabel

  fun formatHiddenAppsSummary(hiddenCount: Int, template: String): String =
    String.format(Locale.ROOT, template, hiddenCount.coerceAtLeast(0))

  fun formatAboutSummary(
    versionName: String,
    availableUpdateVersion: String? = null,
    updateTemplate: String? = null,
  ): String {
    val cleanUpdate = availableUpdateVersion?.trim()?.takeIf { it.isNotEmpty() }
    if (cleanUpdate == null || updateTemplate.isNullOrBlank()) return versionName
    return String.format(Locale.ROOT, updateTemplate, versionName, cleanUpdate)
  }
}
