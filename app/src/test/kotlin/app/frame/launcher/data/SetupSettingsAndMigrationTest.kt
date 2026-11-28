package app.frame.launcher.data

import app.frame.launcher.data.model.ProviderMapEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SetupSettingsAndMigrationTest {

  @Test
  fun supportedLanguagesIncludeEnAndTrDerivedFromResources() {
    val supported = LanguagePreferencesRules.supportedUiLanguages
    assertTrue("Supported languages should contain en: $supported", "en" in supported)
    assertTrue("Supported languages should contain tr: $supported", "tr" in supported)
  }

  @Test
  fun defaultLanguagePreferencesFollowSection8123() {
    val supported = listOf("en", "tr")

    val trTv = LanguagePreferencesRules.defaultPreferences("tr-TR", supported)
    assertEquals("tr", trTv.uiLanguage)
    assertEquals("original", trTv.titleLanguage)
    assertEquals("original", trTv.logoLanguage)
    assertEquals("tr", trTv.summaryLanguage)

    val enTv = LanguagePreferencesRules.defaultPreferences("en-US", supported)
    assertEquals("en", enTv.uiLanguage)
    assertEquals("original", enTv.titleLanguage)
    assertEquals("original", enTv.logoLanguage)
    assertEquals("global", enTv.summaryLanguage)

    val deTv = LanguagePreferencesRules.defaultPreferences("de-DE", supported)
    assertEquals("en", deTv.uiLanguage)
    assertEquals("original", deTv.titleLanguage)
    assertEquals("original", deTv.logoLanguage)
    assertEquals("global", deTv.summaryLanguage)
  }

  @Test
  fun languageOptionListsIncludeAllNonEnglishTranslationsAutomatically() {
    val supported = listOf("en", "de", "tr")
    assertEquals(listOf("en", "de", "tr"), LanguagePreferencesRules.interfaceOptions(supported))
    assertEquals(listOf("original", "global", "de", "tr"), LanguagePreferencesRules.titleOptions(supported))
    assertEquals(listOf("original", "global", "de", "tr"), LanguagePreferencesRules.logoOptions(supported))
    assertEquals(listOf("global", "de", "tr"), LanguagePreferencesRules.summaryOptions(supported))
    assertEquals("English", LanguagePreferencesRules.languageEndonym("en"))
    assertEquals("Türkçe", LanguagePreferencesRules.languageEndonym("tr"))
  }

  @Test
  fun existingOnboardedUserMigratesDockPlatformsAndDefaultLanguages() {
    val entries = listOf(
      ProviderMapEntry(id = "netflix", packageName = "com.netflix.ninja", name = "Netflix", logoPath = "/logo.png"),
      ProviderMapEntry(id = "prime", packageName = "com.amazon.amazonvideo.livingroom", name = "Prime Video", logoPath = "/logo.png"),
      ProviderMapEntry(id = "mubi", packageName = "com.mubi", name = "MUBI", logoPath = "/logo.png"),
      ProviderMapEntry(id = "max", packageName = "com.wbd.stream", name = "HBO Max", logoPath = "/logo.png"),
      ProviderMapEntry(id = "youtube", packageName = "com.google.android.youtube.tv", name = "YouTube", logoPath = "/logo.png"),
      ProviderMapEntry(id = "nuvio", packageName = "com.nuvio.app", name = "Nuvio", aggregator = true),
    )
    val visibleAppIds = listOf("netflix", "youtube", "prime", "mubi", "max")
    val appLocations = mapOf(
      "com.netflix.ninja" to AppLocation.DOCK,
      "com.wbd.stream" to AppLocation.DRAWER,
    )
    val installedPackages = setOf(
      "com.netflix.ninja",
      "com.amazon.amazonvideo.livingroom",
      "com.wbd.stream",
      "com.google.android.youtube.tv",
    )

    val migratedSelected = computeMigratedSelectedPlatformIds(
      providerEntries = entries,
      visibleAppIds = visibleAppIds,
      appLocations = appLocations,
      installedPackages = installedPackages,
    )

    // Non-tier YouTube excluded; uninstalled MUBI excluded; drawer-moved Max excluded; order preserved.
    assertEquals(listOf("netflix", "prime"), migratedSelected)

    val persisted = PersistedFrameState(
      loaded = true,
      visibleAppIds = visibleAppIds,
      selectedPlatformIds = migratedSelected,
      appLocations = appLocations,
      onboarded = true,
    )
    assertTrue(persisted.onboarded)
    val langs = persisted.resolvedLanguageChoices("tr-TR", listOf("en", "tr"))
    assertEquals("tr", langs.uiLanguage)
    assertEquals("original", langs.titleLanguage)
    assertEquals("original", langs.logoLanguage)
    assertEquals("tr", langs.summaryLanguage)
  }

  @Test
  fun migrationFallsBackToInstalledTieredPlatformsAndNeverSelectsUninstalledLocalPlatforms() {
    val entries = listOf(
      ProviderMapEntry(id = "netflix", packageName = "com.netflix.ninja", name = "Netflix", logoPath = "/logo.png"),
      ProviderMapEntry(id = "prime", packageName = "com.amazon.amazonvideo.livingroom", name = "Prime Video", logoPath = "/logo.png"),
      ProviderMapEntry(id = "tabii", packageName = "com.trt.tabii.android", name = "tabii", logoPath = "/logo.png"),
      ProviderMapEntry(id = "tvplus", packageName = "com.turkcell.ott", name = "TV+", logoPath = "/logo.png"),
      ProviderMapEntry(id = "puhutv", packageName = "com.puhutv", name = "puhutv", logoPath = "/logo.png"),
      ProviderMapEntry(id = "youtube", packageName = "com.google.android.youtube.tv", name = "YouTube", logoPath = "/logo.png"),
    )

    // Dock only has YouTube and uninstalled local showcase apps -> falls back to installed tiered (prime in drawer).
    val fallbackMigrated = computeMigratedSelectedPlatformIds(
      providerEntries = entries,
      visibleAppIds = listOf("youtube", "tabii", "tvplus"),
      appLocations = mapOf("com.amazon.amazonvideo.livingroom" to AppLocation.DRAWER),
      installedPackages = setOf("com.google.android.youtube.tv", "com.amazon.amazonvideo.livingroom"),
    )
    assertEquals(listOf("prime"), fallbackMigrated)

    // User has no tiered platforms installed at all -> never selects local platforms they never had.
    val noneInstalled = computeMigratedSelectedPlatformIds(
      providerEntries = entries,
      visibleAppIds = listOf("youtube", "tabii", "tvplus", "puhutv"),
      appLocations = emptyMap(),
      installedPackages = setOf("com.google.android.youtube.tv"),
    )
    assertTrue(noneInstalled.isEmpty())
  }

  @Test
  fun storedLanguageSettingsArePreservedForAllFourRows() {
    val persisted = PersistedFrameState(
      loaded = true,
      onboarded = true,
      selectedPlatformIds = listOf("netflix", "mubi"),
      uiLanguage = "en",
      titleLanguage = "tr",
      logoLanguage = "global",
      summaryLanguage = "tr",
    )
    val resolved = persisted.resolvedLanguageChoices("tr-TR", listOf("en", "tr"))
    assertEquals("en", resolved.uiLanguage)
    assertEquals("tr", resolved.titleLanguage)
    assertEquals("global", resolved.logoLanguage)
    assertEquals("tr", resolved.summaryLanguage)
  }
}
