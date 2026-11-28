package app.frame.launcher.domain.rules

import java.util.Locale

/**
 * Display names for country codes (setup Platforms line, `Platforms available in {country}`).
 *
 * The device's CLDR data is as old as its Android version (Android 11 says `Turkey`), so names that
 * changed after that data was frozen are overridden here, in one place, before `getDisplayCountry`.
 */
object CountryNameRules {
  /**
   * Region code -> the current name, the same in every UI language (a proper name chosen by the country
   * itself, not a translation). `TR`: the country asked in 2022 to be called Türkiye.
   */
  private val currentNameOverrides: Map<String, String> = mapOf(
    "TR" to "Türkiye",
  )

  fun displayName(regionCode: String, uiLocale: Locale): String {
    val code = regionCode.trim().uppercase(Locale.ROOT)
    currentNameOverrides[code]?.let { return it }
    return runCatching { Locale.Builder().setRegion(code).build().getDisplayCountry(uiLocale) }
      .getOrNull()
      ?.takeIf { it.isNotBlank() }
      ?: regionCode
  }
}
