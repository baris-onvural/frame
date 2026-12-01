package app.frame.launcher.data

import android.content.Context
import androidx.datastore.core.DataMigration
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import app.frame.launcher.BuildConfig
import app.frame.launcher.data.model.ProviderMapEntry
import app.frame.launcher.domain.rules.LiveDataRules
import java.io.File
import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

// Legacy Turkish persisted location tokens retained solely for one-time migration on read.
private const val LEGACY_LOCATION_DRAWER = "\u00e7ekmece"
private const val LEGACY_LOCATION_HIDDEN = "gizli"

private val PREF_KEY_VISIBLE_APP_IDS = stringPreferencesKey("visible_app_ids")
private val PREF_KEY_APP_LOCATIONS = stringPreferencesKey("app_locations")
private val PREF_KEY_ONBOARDED = booleanPreferencesKey("onboarded")
private val PREF_KEY_LEGACY_LOCATIONS_MIGRATED = booleanPreferencesKey("legacy_locations_migrated")
private val PREF_KEY_SELECTED_PLATFORM_IDS = stringPreferencesKey("selected_platform_ids")
private val PREF_KEY_UI_LANGUAGE = stringPreferencesKey("ui_language")
private val PREF_KEY_TITLE_LANGUAGE = stringPreferencesKey("title_language")
private val PREF_KEY_LOGO_LANGUAGE = stringPreferencesKey("logo_language")
private val PREF_KEY_SUMMARY_LANGUAGE = stringPreferencesKey("summary_language")
private val PREF_KEY_SETUP_SETTINGS_MIGRATED = booleanPreferencesKey("setup_settings_migrated")
private val legacyMigrationJson = Json { ignoreUnknownKeys = true }

/**
 * §8.12.3 Language preferences and defaults derived from the build's supported translations.
 */
object LanguagePreferencesRules {
  const val LANG_ORIGINAL = "original"
  const val LANG_GLOBAL = "global"

  val supportedUiLanguages: List<String> by lazy {
    BuildConfig.SUPPORTED_LANGUAGES
      .split(',')
      .map { it.trim() }
      .filter { it.isNotBlank() }
      .distinct()
      .ifEmpty { listOf("en") }
  }

  fun defaultUiLanguage(
    tvLanguageTag: String,
    supported: List<String> = supportedUiLanguages,
  ): String {
    val clean = tvLanguageTag.trim()
    supported.firstOrNull { it.equals(clean, ignoreCase = true) }?.let { return it }
    val primary = clean.substringBefore('-').substringBefore('_').lowercase(Locale.US)
    supported.firstOrNull { it.equals(primary, ignoreCase = true) }?.let { return it }
    return supported.firstOrNull { it == "en" } ?: supported.first()
  }

  fun defaultSummaryLanguage(uiLanguage: String): String {
    val primary = uiLanguage.substringBefore('-').substringBefore('_').lowercase(Locale.US)
    return if (primary == "en") LANG_GLOBAL else uiLanguage
  }

  fun defaultPreferences(
    tvLanguageTag: String,
    supported: List<String> = supportedUiLanguages,
  ): SetupLanguageChoices {
    val ui = defaultUiLanguage(tvLanguageTag, supported)
    return SetupLanguageChoices(
      uiLanguage = ui,
      titleLanguage = LANG_ORIGINAL,
      logoLanguage = LANG_ORIGINAL,
      summaryLanguage = defaultSummaryLanguage(ui),
    )
  }

  fun interfaceOptions(supported: List<String> = supportedUiLanguages): List<String> = supported

  fun titleOptions(supported: List<String> = supportedUiLanguages): List<String> =
    listOf(LANG_ORIGINAL, LANG_GLOBAL) + supported.filterNot { it.equals("en", ignoreCase = true) }

  fun logoOptions(supported: List<String> = supportedUiLanguages): List<String> =
    listOf(LANG_ORIGINAL, LANG_GLOBAL) + supported.filterNot { it.equals("en", ignoreCase = true) }

  fun summaryOptions(supported: List<String> = supportedUiLanguages): List<String> =
    listOf(LANG_GLOBAL) + supported.filterNot { it.equals("en", ignoreCase = true) }

  fun languageEndonym(tag: String): String {
    val locale = Locale.forLanguageTag(tag)
    val raw = locale.getDisplayLanguage(locale).ifBlank { tag }
    return raw.replaceFirstChar { ch ->
      if (ch.isLowerCase()) ch.titlecase(locale) else ch.toString()
    }
  }
}

data class SetupLanguageChoices(
  val uiLanguage: String,
  val titleLanguage: String,
  val logoLanguage: String,
  val summaryLanguage: String,
)

internal fun migrateLegacyAppLocationsMap(rawMap: Map<String, String>): Pair<Map<String, String>, Boolean> {
  var changed = false
  val migrated = rawMap.mapValues { (_, raw) ->
    val canonical = AppLocation.fromSerialized(raw)?.serialized ?: raw
    if (canonical != raw) changed = true
    canonical
  }
  return migrated to changed
}

/**
 * Migrates an existing already-onboarded user who has no `selectedPlatformIds` yet:
 * selected = tiered platforms currently in the dock and installed; if that is empty, fall back
 * to installed tiered platforms; never select local or uninstalled platforms the user never had.
 */
internal fun computeMigratedSelectedPlatformIds(
  providerEntries: List<ProviderMapEntry>,
  visibleAppIds: List<String>?,
  appLocations: Map<String, AppLocation>,
  installedPackages: Set<String>,
  region: String = LiveDataRules.DEFAULT_REGION,
): List<String> {
  val setupEntries = providerEntries.filter { it.isSetupPlatform && it.hasLogo }
  val setupById = setupEntries.associateBy { it.id }

  if (!visibleAppIds.isNullOrEmpty()) {
    val fromVisibleInstalled = visibleAppIds.filter { id ->
      val entry = setupById[id] ?: return@filter false
      val pkg = entry.packageNameForRegion(region)
      if (pkg !in installedPackages) return@filter false
      val loc = appLocations[pkg]
      loc != AppLocation.DRAWER && loc != AppLocation.HIDDEN
    }.distinct()
    if (fromVisibleInstalled.isNotEmpty()) {
      return fromVisibleInstalled
    }
  }

  return setupEntries
    .filter { entry ->
      val pkg = entry.packageNameForRegion(region)
      pkg in installedPackages &&
        appLocations[pkg] != AppLocation.HIDDEN
    }
    .map { it.id }
}

private fun queryInstalledProviderPackages(
  appContext: Context,
  entries: List<ProviderMapEntry>,
): Set<String> {
  val pm = appContext.packageManager ?: return emptySet()
  val installed = mutableSetOf<String>()
  entries.forEach { entry ->
    entry.allPackageNames().forEach { pkg ->
      val hasIntent = runCatching {
        pm.getLeanbackLaunchIntentForPackage(pkg) != null ||
          pm.getLaunchIntentForPackage(pkg) != null
      }.getOrDefault(false)
      if (hasIntent) installed += pkg
    }
  }
  return installed
}

private val Context.framePreferencesDataStore: DataStore<Preferences> by preferencesDataStore(
  name = "frame_prefs",
  produceMigrations = { appContext ->
    listOf(
      object : DataMigration<Preferences> {
        override suspend fun shouldMigrate(currentData: Preferences): Boolean {
          return currentData[PREF_KEY_LEGACY_LOCATIONS_MIGRATED] != true
        }

        override suspend fun migrate(currentData: Preferences): Preferences {
          val mutable = currentData.toMutablePreferences()
          val rawJson = currentData[PREF_KEY_APP_LOCATIONS]
          if (!rawJson.isNullOrBlank()) {
            val decoded = runCatching {
              legacyMigrationJson.decodeFromString<Map<String, String>>(rawJson)
            }.getOrNull()
            if (decoded != null) {
              val (migrated, changed) = migrateLegacyAppLocationsMap(decoded)
              if (changed) {
                mutable[PREF_KEY_APP_LOCATIONS] = legacyMigrationJson.encodeToString(migrated)
              }
            }
          }
          mutable[PREF_KEY_LEGACY_LOCATIONS_MIGRATED] = true
          return mutable.toPreferences()
        }

        override suspend fun cleanUp() = Unit
      },
      object : DataMigration<Preferences> {
        override suspend fun shouldMigrate(currentData: Preferences): Boolean {
          return currentData[PREF_KEY_SETUP_SETTINGS_MIGRATED] != true &&
            currentData[PREF_KEY_ONBOARDED] == true &&
            currentData[PREF_KEY_SELECTED_PLATFORM_IDS] == null
        }

        override suspend fun migrate(currentData: Preferences): Preferences {
          val mutable = currentData.toMutablePreferences()
          val providerEntries = runCatching { ProviderMapRepository(appContext).entries }.getOrDefault(emptyList())
          val visible = currentData[PREF_KEY_VISIBLE_APP_IDS]?.let { raw ->
            runCatching { legacyMigrationJson.decodeFromString<List<String>>(raw) }.getOrNull()
          }
          val locations = currentData[PREF_KEY_APP_LOCATIONS]?.let { raw ->
            runCatching { legacyMigrationJson.decodeFromString<Map<String, String>>(raw) }.getOrNull()
              ?.mapNotNull { (pkg, loc) -> AppLocation.fromSerialized(loc)?.let { pkg to it } }
              ?.toMap()
          } ?: emptyMap()

          val region = runCatching {
            android.content.res.Resources.getSystem()?.configuration?.locales?.get(0)?.country
          }.getOrNull()?.takeIf { it.length == 2 }?.uppercase(Locale.US) ?: LiveDataRules.DEFAULT_REGION
          val installedPackages = queryInstalledProviderPackages(appContext, providerEntries)
          val selected = computeMigratedSelectedPlatformIds(
            providerEntries = providerEntries,
            visibleAppIds = visible,
            appLocations = locations,
            installedPackages = installedPackages,
            region = region,
          )
          val defaults = LanguagePreferencesRules.defaultPreferences(
            tvLanguageTag = Locale.getDefault().toLanguageTag(),
          )
          if (selected.isNotEmpty()) {
            mutable[PREF_KEY_SELECTED_PLATFORM_IDS] = legacyMigrationJson.encodeToString(selected)
          }
          if (currentData[PREF_KEY_UI_LANGUAGE] == null) {
            mutable[PREF_KEY_UI_LANGUAGE] = defaults.uiLanguage
          }
          if (currentData[PREF_KEY_TITLE_LANGUAGE] == null) {
            mutable[PREF_KEY_TITLE_LANGUAGE] = defaults.titleLanguage
          }
          if (currentData[PREF_KEY_LOGO_LANGUAGE] == null) {
            mutable[PREF_KEY_LOGO_LANGUAGE] = defaults.logoLanguage
          }
          if (currentData[PREF_KEY_SUMMARY_LANGUAGE] == null) {
            mutable[PREF_KEY_SUMMARY_LANGUAGE] = defaults.summaryLanguage
          }
          FramePreferences.writeMirroredUiLanguage(appContext, mutable[PREF_KEY_UI_LANGUAGE], commit = true)
          mutable[PREF_KEY_SETUP_SETTINGS_MIGRATED] = true
          return mutable.toPreferences()
        }

        override suspend fun cleanUp() = Unit
      },
    )
  },
)

enum class AppLocation(val serialized: String) {
  DOCK("dock"),
  DRAWER("drawer"),
  HIDDEN("hidden");

  companion object {
    fun fromSerialized(raw: String?): AppLocation? = when (raw) {
      "dock" -> DOCK
      "drawer", LEGACY_LOCATION_DRAWER -> DRAWER
      "hidden", LEGACY_LOCATION_HIDDEN -> HIDDEN
      else -> null
    }
  }
}

data class PersistedFrameState(
  val loaded: Boolean = false,
  val visibleAppIds: List<String>? = null,
  val selectedPlatformIds: List<String>? = null,
  val appLocations: Map<String, AppLocation> = emptyMap(),
  val savedDockPositions: Map<String, Int> = emptyMap(),
  val legacyHiddenAppIdsOrder: List<String> = emptyList(),
  val legacySavedHiddenPositions: Map<String, Int> = emptyMap(),
  val onboarded: Boolean = false,
  val lastIntroBootCount: Int = -1,
  val lastIntroBootEpochMs: Long = -1L,
  val uiLanguage: String? = null,
  val titleLanguage: String = LanguagePreferencesRules.LANG_ORIGINAL,
  val logoLanguage: String = LanguagePreferencesRules.LANG_ORIGINAL,
  val summaryLanguage: String? = null,
  val traktAccessToken: String? = null,
  val traktRefreshToken: String? = null,
  val traktExpiresAtSec: Long = 0L,
  val traktUsername: String? = null,
  val latestReleaseTag: String? = null,
  val lastUpdateCheckEpochMs: Long = 0L,
  val notifiedUpdateTag: String? = null,
  val telemetryNoticeVersion: Int = 0,
) {
  fun resolvedUiLanguage(
    tvLanguageTag: String,
    supported: List<String> = LanguagePreferencesRules.supportedUiLanguages,
  ): String {
    val saved = uiLanguage?.takeIf { tag -> supported.any { it.equals(tag, ignoreCase = true) } }
    return saved ?: LanguagePreferencesRules.defaultUiLanguage(tvLanguageTag, supported)
  }

  fun resolvedSummaryLanguage(
    tvLanguageTag: String,
    supported: List<String> = LanguagePreferencesRules.supportedUiLanguages,
  ): String {
    val saved = summaryLanguage?.takeIf { it.isNotBlank() }
    return saved ?: LanguagePreferencesRules.defaultSummaryLanguage(resolvedUiLanguage(tvLanguageTag, supported))
  }

  fun resolvedLanguageChoices(
    tvLanguageTag: String,
    supported: List<String> = LanguagePreferencesRules.supportedUiLanguages,
  ): SetupLanguageChoices {
    val ui = resolvedUiLanguage(tvLanguageTag, supported)
    return SetupLanguageChoices(
      uiLanguage = ui,
      titleLanguage = titleLanguage.ifBlank { LanguagePreferencesRules.LANG_ORIGINAL },
      logoLanguage = logoLanguage.ifBlank { LanguagePreferencesRules.LANG_ORIGINAL },
      summaryLanguage = summaryLanguage?.ifBlank { null }
        ?: LanguagePreferencesRules.defaultSummaryLanguage(ui),
    )
  }

  val hasTraktSession: Boolean
    get() = !traktAccessToken.isNullOrBlank()
}

/**
 * §8.5, §8.11, §8.12 Persisted app layout, setup selections, language settings, Trakt session, and onboarding state.
 */
class FramePreferences(private val context: Context) {

  private object Keys {
    val VISIBLE_APP_IDS = PREF_KEY_VISIBLE_APP_IDS
    val SELECTED_PLATFORM_IDS = PREF_KEY_SELECTED_PLATFORM_IDS
    val APP_LOCATIONS = PREF_KEY_APP_LOCATIONS
    val SAVED_DOCK_POSITIONS = stringPreferencesKey("saved_dock_positions")
    val HIDDEN_APP_IDS_ORDER = stringPreferencesKey("hidden_app_ids_order")
    val SAVED_HIDDEN_POSITIONS = stringPreferencesKey("saved_hidden_positions")
    val ONBOARDED = PREF_KEY_ONBOARDED
    val LAST_INTRO_BOOT_COUNT = intPreferencesKey("last_intro_boot_count")
    val LAST_INTRO_BOOT_EPOCH_MS = longPreferencesKey("last_intro_boot_epoch_ms")
    val UI_LANGUAGE = PREF_KEY_UI_LANGUAGE
    val TITLE_LANGUAGE = PREF_KEY_TITLE_LANGUAGE
    val LOGO_LANGUAGE = PREF_KEY_LOGO_LANGUAGE
    val SUMMARY_LANGUAGE = PREF_KEY_SUMMARY_LANGUAGE
    val TRAKT_ACCESS_TOKEN = stringPreferencesKey("trakt_access_token")
    val TRAKT_REFRESH_TOKEN = stringPreferencesKey("trakt_refresh_token")
    val TRAKT_EXPIRES_AT_SEC = longPreferencesKey("trakt_expires_at_sec")
    val TRAKT_USERNAME = stringPreferencesKey("trakt_username")
    val LATEST_RELEASE_TAG = stringPreferencesKey("latest_release_tag")
    val LAST_UPDATE_CHECK_EPOCH_MS = longPreferencesKey("last_update_check_epoch_ms")
    val NOTIFIED_UPDATE_TAG = stringPreferencesKey("notified_update_tag")
    val TELEMETRY_NOTICE_VERSION = intPreferencesKey("telemetry_notice_version")
    val LAST_EXIT_REASON_TS = longPreferencesKey("last_exit_reason_ts")
    val SETUP_SETTINGS_MIGRATED = PREF_KEY_SETUP_SETTINGS_MIGRATED
  }

  private val json = Json { ignoreUnknownKeys = true }

  val stateFlow: Flow<PersistedFrameState> = context.framePreferencesDataStore.data
    .catch { e ->
      if (e is IOException) emit(emptyPreferences()) else throw e
    }
    .map { prefs ->
      val visible = prefs[Keys.VISIBLE_APP_IDS]?.let { raw ->
        runCatching { json.decodeFromString<List<String>>(raw) }.getOrNull()
      }
      val selectedPlatforms = prefs[Keys.SELECTED_PLATFORM_IDS]?.let { raw ->
        runCatching { json.decodeFromString<List<String>>(raw) }.getOrNull()
      }
      val locations = prefs[Keys.APP_LOCATIONS]?.let { raw ->
        runCatching { json.decodeFromString<Map<String, String>>(raw) }.getOrNull()
          ?.mapNotNull { (pkg, loc) -> AppLocation.fromSerialized(loc)?.let { pkg to it } }
          ?.toMap()
      } ?: emptyMap()
      val savedDockPositions = prefs[Keys.SAVED_DOCK_POSITIONS]?.let { raw ->
        runCatching { json.decodeFromString<Map<String, Int>>(raw) }.getOrNull()
      } ?: emptyMap()
      val legacyHidden = prefs[Keys.HIDDEN_APP_IDS_ORDER]?.let { raw ->
        runCatching { json.decodeFromString<List<String>>(raw) }.getOrNull()
      } ?: emptyList()
      val legacyPositions = prefs[Keys.SAVED_HIDDEN_POSITIONS]?.let { raw ->
        runCatching { json.decodeFromString<Map<String, Int>>(raw) }.getOrNull()
      } ?: emptyMap()
      val onboarded = prefs[Keys.ONBOARDED] ?: false
      val lastIntroBootCount = prefs[Keys.LAST_INTRO_BOOT_COUNT] ?: -1
      val lastIntroBootEpochMs = prefs[Keys.LAST_INTRO_BOOT_EPOCH_MS] ?: -1L
      writeMirroredIntroState(context, onboarded, lastIntroBootCount, lastIntroBootEpochMs, commit = false)
      val persistedUi = prefs[Keys.UI_LANGUAGE]
      if (!persistedUi.isNullOrBlank()) {
        writeMirroredUiLanguage(context, persistedUi, commit = false)
      }
      PersistedFrameState(
        loaded = true,
        visibleAppIds = visible,
        selectedPlatformIds = selectedPlatforms,
        appLocations = locations,
        savedDockPositions = savedDockPositions,
        legacyHiddenAppIdsOrder = legacyHidden,
        legacySavedHiddenPositions = legacyPositions,
        onboarded = onboarded,
        lastIntroBootCount = lastIntroBootCount,
        lastIntroBootEpochMs = lastIntroBootEpochMs,
        uiLanguage = persistedUi,
        titleLanguage = prefs[Keys.TITLE_LANGUAGE] ?: LanguagePreferencesRules.LANG_ORIGINAL,
        logoLanguage = prefs[Keys.LOGO_LANGUAGE] ?: LanguagePreferencesRules.LANG_ORIGINAL,
        summaryLanguage = prefs[Keys.SUMMARY_LANGUAGE],
        traktAccessToken = prefs[Keys.TRAKT_ACCESS_TOKEN],
        traktRefreshToken = prefs[Keys.TRAKT_REFRESH_TOKEN],
        traktExpiresAtSec = prefs[Keys.TRAKT_EXPIRES_AT_SEC] ?: 0L,
        traktUsername = prefs[Keys.TRAKT_USERNAME],
        latestReleaseTag = prefs[Keys.LATEST_RELEASE_TAG],
        lastUpdateCheckEpochMs = prefs[Keys.LAST_UPDATE_CHECK_EPOCH_MS] ?: 0L,
        notifiedUpdateTag = prefs[Keys.NOTIFIED_UPDATE_TAG],
        telemetryNoticeVersion = prefs[Keys.TELEMETRY_NOTICE_VERSION] ?: 0,
      )
    }

  suspend fun saveAppState(
    visibleIds: List<String>,
    appLocations: Map<String, AppLocation>,
    savedDockPositions: Map<String, Int>,
  ) {
    context.framePreferencesDataStore.edit { prefs ->
      prefs[Keys.VISIBLE_APP_IDS] = json.encodeToString(visibleIds)
      prefs[Keys.APP_LOCATIONS] = json.encodeToString(appLocations.mapValues { it.value.serialized })
      prefs[Keys.SAVED_DOCK_POSITIONS] = json.encodeToString(savedDockPositions)
      prefs.remove(Keys.HIDDEN_APP_IDS_ORDER)
      prefs.remove(Keys.SAVED_HIDDEN_POSITIONS)
    }
  }

  suspend fun saveSelectedPlatforms(platformIds: List<String>) {
    val clean = platformIds.map { it.trim() }.filter { it.isNotBlank() }.distinct()
    if (clean.isEmpty()) return
    context.framePreferencesDataStore.edit { prefs ->
      prefs[Keys.SELECTED_PLATFORM_IDS] = json.encodeToString(clean)
      prefs[Keys.SETUP_SETTINGS_MIGRATED] = true
    }
  }

  suspend fun saveLanguages(choices: SetupLanguageChoices) {
    writeMirroredUiLanguage(context, choices.uiLanguage, commit = false)
    context.framePreferencesDataStore.edit { prefs ->
      prefs[Keys.UI_LANGUAGE] = choices.uiLanguage
      prefs[Keys.TITLE_LANGUAGE] = choices.titleLanguage
      prefs[Keys.LOGO_LANGUAGE] = choices.logoLanguage
      prefs[Keys.SUMMARY_LANGUAGE] = choices.summaryLanguage
      writeMirroredUiLanguage(context, choices.uiLanguage, commit = true)
    }
  }

  suspend fun saveUiLanguage(uiLanguage: String) {
    writeMirroredUiLanguage(context, uiLanguage, commit = false)
    context.framePreferencesDataStore.edit { prefs ->
      prefs[Keys.UI_LANGUAGE] = uiLanguage
      writeMirroredUiLanguage(context, uiLanguage, commit = true)
    }
  }

  suspend fun saveTraktSession(
    accessToken: String,
    refreshToken: String,
    expiresAtSec: Long,
    username: String?,
  ) {
    context.framePreferencesDataStore.edit { prefs ->
      prefs[Keys.TRAKT_ACCESS_TOKEN] = accessToken
      prefs[Keys.TRAKT_REFRESH_TOKEN] = refreshToken
      prefs[Keys.TRAKT_EXPIRES_AT_SEC] = expiresAtSec
      if (!username.isNullOrBlank()) {
        prefs[Keys.TRAKT_USERNAME] = username
      } else {
        prefs.remove(Keys.TRAKT_USERNAME)
      }
    }
  }

  suspend fun clearTraktSession() {
    context.framePreferencesDataStore.edit { prefs ->
      prefs.remove(Keys.TRAKT_ACCESS_TOKEN)
      prefs.remove(Keys.TRAKT_REFRESH_TOKEN)
      prefs.remove(Keys.TRAKT_EXPIRES_AT_SEC)
      prefs.remove(Keys.TRAKT_USERNAME)
    }
  }

  suspend fun saveUpdateCheckResult(latestReleaseTag: String?, checkedAtEpochMs: Long) {
    context.framePreferencesDataStore.edit { prefs ->
      prefs[Keys.LAST_UPDATE_CHECK_EPOCH_MS] = checkedAtEpochMs
      val clean = latestReleaseTag?.trim()?.takeIf { it.isNotBlank() }
      if (clean != null) {
        prefs[Keys.LATEST_RELEASE_TAG] = clean
      }
    }
  }

  suspend fun markUpdateNoticeShown(releaseTag: String) {
    val clean = releaseTag.trim()
    if (clean.isEmpty()) return
    context.framePreferencesDataStore.edit { prefs ->
      prefs[Keys.NOTIFIED_UPDATE_TAG] = clean
    }
  }

  suspend fun setOnboarded(value: Boolean) {
    writeMirroredOnboarded(context, value, commit = false)
    context.framePreferencesDataStore.edit { prefs ->
      prefs[Keys.ONBOARDED] = value
      writeMirroredOnboarded(context, value, commit = true)
    }
  }

  suspend fun setTelemetryNoticeVersion(version: Int) {
    context.framePreferencesDataStore.edit { prefs ->
      prefs[Keys.TELEMETRY_NOTICE_VERSION] = version
    }
  }

  suspend fun getLastExitReasonTimestampMs(): Long {
    return context.framePreferencesDataStore.data
      .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
      .map { prefs -> prefs[Keys.LAST_EXIT_REASON_TS] ?: 0L }
      .first()
  }

  suspend fun setLastExitReasonTimestampMs(timestampMs: Long) {
    context.framePreferencesDataStore.edit { prefs ->
      prefs[Keys.LAST_EXIT_REASON_TS] = timestampMs
    }
  }

  suspend fun markIntroPlayedForBoot(bootCount: Int, bootEpochMs: Long) {
    writeMirroredIntroBoot(context, bootCount, bootEpochMs, commit = false)
    context.framePreferencesDataStore.edit { prefs ->
      prefs[Keys.LAST_INTRO_BOOT_COUNT] = bootCount
      prefs[Keys.LAST_INTRO_BOOT_EPOCH_MS] = bootEpochMs
      writeMirroredIntroBoot(context, bootCount, bootEpochMs, commit = true)
    }
  }

  suspend fun resetAll() {
    writeMirroredUiLanguage(context, null, commit = false)
    writeMirroredIntroState(context, onboarded = false, lastBootCount = -1, lastBootEpochMs = -1L, commit = false)
    context.framePreferencesDataStore.edit { prefs ->
      prefs.clear()
      writeMirroredUiLanguage(context, null, commit = true)
      writeMirroredIntroState(context, onboarded = false, lastBootCount = -1, lastBootEpochMs = -1L, commit = true)
    }
  }

  companion object {
    private const val UI_LOCALE_MIRROR_PREFS = "frame_ui_locale_mirror"
    private const val UI_LOCALE_MIRROR_KEY = "ui_language"
    private const val INTRO_MIRROR_PREFS = "frame_intro_mirror"
    private const val INTRO_MIRROR_INITIALIZED_KEY = "initialized"
    private const val INTRO_MIRROR_ONBOARDED_KEY = "onboarded"
    private const val INTRO_MIRROR_BOOT_COUNT_KEY = "last_intro_boot_count"
    private const val INTRO_MIRROR_BOOT_EPOCH_KEY = "last_intro_boot_epoch_ms"
    private const val INTRO_MIRROR_SLATE_HEIGHT_KEY = "measured_slate_height_design_px"

    fun readMeasuredSlateHeightDesignPx(context: Context): Float? {
      val prefs = context.getSharedPreferences(INTRO_MIRROR_PREFS, Context.MODE_PRIVATE)
      if (!prefs.contains(INTRO_MIRROR_SLATE_HEIGHT_KEY)) return null
      return prefs.getFloat(INTRO_MIRROR_SLATE_HEIGHT_KEY, -1f).takeIf { it >= 14f }
    }

    fun writeMeasuredSlateHeightDesignPx(context: Context, heightDesignPx: Float) {
      if (heightDesignPx < 14f || !heightDesignPx.isFinite()) return
      val prefs = context.getSharedPreferences(INTRO_MIRROR_PREFS, Context.MODE_PRIVATE)
      if (prefs.getFloat(INTRO_MIRROR_SLATE_HEIGHT_KEY, -1f) == heightDesignPx) return
      prefs.edit().putFloat(INTRO_MIRROR_SLATE_HEIGHT_KEY, heightDesignPx).apply()
    }

    data class IntroLaunchMirror(
      val onboarded: Boolean,
      val lastIntroBootCount: Int,
      val lastIntroBootEpochMs: Long,
    )

    fun readOrPrimeIntroLaunchMirror(context: Context): IntroLaunchMirror {
      val prefs = context.getSharedPreferences(INTRO_MIRROR_PREFS, Context.MODE_PRIVATE)
      if (prefs.getBoolean(INTRO_MIRROR_INITIALIZED_KEY, false)) {
        return IntroLaunchMirror(
          onboarded = prefs.getBoolean(INTRO_MIRROR_ONBOARDED_KEY, false),
          lastIntroBootCount = prefs.getInt(INTRO_MIRROR_BOOT_COUNT_KEY, -1),
          lastIntroBootEpochMs = prefs.getLong(INTRO_MIRROR_BOOT_EPOCH_KEY, -1L),
        )
      }
      val dsFile = File(context.filesDir, "datastore/frame_prefs.preferences_pb")
      if (!dsFile.isFile) {
        writeMirroredIntroState(context, onboarded = false, lastBootCount = -1, lastBootEpochMs = -1L, commit = false)
        return IntroLaunchMirror(onboarded = false, lastIntroBootCount = -1, lastIntroBootEpochMs = -1L)
      }
      val dsPrefs = runCatching {
        runBlocking { context.framePreferencesDataStore.data.first() }
      }.getOrNull()
      val onboarded = dsPrefs?.get(Keys.ONBOARDED) ?: false
      val bootCount = dsPrefs?.get(Keys.LAST_INTRO_BOOT_COUNT) ?: -1
      val bootEpoch = dsPrefs?.get(Keys.LAST_INTRO_BOOT_EPOCH_MS) ?: -1L
      writeMirroredIntroState(context, onboarded, bootCount, bootEpoch, commit = true)
      return IntroLaunchMirror(onboarded, bootCount, bootEpoch)
    }

    internal fun writeMirroredIntroState(
      context: Context,
      onboarded: Boolean,
      lastBootCount: Int,
      lastBootEpochMs: Long,
      commit: Boolean = false,
    ) {
      val prefs = context.getSharedPreferences(INTRO_MIRROR_PREFS, Context.MODE_PRIVATE)
      if (prefs.getBoolean(INTRO_MIRROR_INITIALIZED_KEY, false) &&
        prefs.getBoolean(INTRO_MIRROR_ONBOARDED_KEY, false) == onboarded &&
        prefs.getInt(INTRO_MIRROR_BOOT_COUNT_KEY, -1) == lastBootCount &&
        prefs.getLong(INTRO_MIRROR_BOOT_EPOCH_KEY, -1L) == lastBootEpochMs
      ) {
        return
      }
      val editor = prefs.edit()
        .putBoolean(INTRO_MIRROR_INITIALIZED_KEY, true)
        .putBoolean(INTRO_MIRROR_ONBOARDED_KEY, onboarded)
        .putInt(INTRO_MIRROR_BOOT_COUNT_KEY, lastBootCount)
        .putLong(INTRO_MIRROR_BOOT_EPOCH_KEY, lastBootEpochMs)
      if (commit) editor.commit() else editor.apply()
    }

    internal fun writeMirroredOnboarded(context: Context, onboarded: Boolean, commit: Boolean = false) {
      val prefs = context.getSharedPreferences(INTRO_MIRROR_PREFS, Context.MODE_PRIVATE)
      val editor = prefs.edit()
        .putBoolean(INTRO_MIRROR_INITIALIZED_KEY, true)
        .putBoolean(INTRO_MIRROR_ONBOARDED_KEY, onboarded)
      if (commit) editor.commit() else editor.apply()
    }

    internal fun writeMirroredIntroBoot(
      context: Context,
      lastBootCount: Int,
      lastBootEpochMs: Long,
      commit: Boolean = false,
    ) {
      val prefs = context.getSharedPreferences(INTRO_MIRROR_PREFS, Context.MODE_PRIVATE)
      val editor = prefs.edit()
        .putBoolean(INTRO_MIRROR_INITIALIZED_KEY, true)
        .putInt(INTRO_MIRROR_BOOT_COUNT_KEY, lastBootCount)
        .putLong(INTRO_MIRROR_BOOT_EPOCH_KEY, lastBootEpochMs)
      if (commit) editor.commit() else editor.apply()
    }

    fun readMirroredUiLanguage(context: Context): String? {
      val raw = context
        .getSharedPreferences(UI_LOCALE_MIRROR_PREFS, Context.MODE_PRIVATE)
        .getString(UI_LOCALE_MIRROR_KEY, null)
        ?.trim()
        ?.takeIf { it.isNotBlank() }
        ?: return null
      return LanguagePreferencesRules.supportedUiLanguages.firstOrNull {
        it.equals(raw, ignoreCase = true)
      }
    }

    internal fun writeMirroredUiLanguage(
      context: Context,
      uiLanguage: String?,
      commit: Boolean = false,
    ) {
      val prefs = context.getSharedPreferences(UI_LOCALE_MIRROR_PREFS, Context.MODE_PRIVATE)
      val clean = uiLanguage?.trim()?.takeIf { it.isNotBlank() }
      if (clean == null) {
        if (prefs.contains(UI_LOCALE_MIRROR_KEY)) {
          val editor = prefs.edit().remove(UI_LOCALE_MIRROR_KEY)
          if (commit) editor.commit() else editor.apply()
        }
      } else if (prefs.getString(UI_LOCALE_MIRROR_KEY, null) != clean) {
        val editor = prefs.edit().putString(UI_LOCALE_MIRROR_KEY, clean)
        if (commit) editor.commit() else editor.apply()
      }
    }
  }
}
