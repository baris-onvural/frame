package app.frame.launcher.data.model

import app.frame.launcher.domain.rules.LiveDataRules
import app.frame.launcher.domain.rules.LocalizedText
import java.util.Locale
import kotlinx.serialization.Serializable

@Serializable
data class ProviderMapFile(
  val providers: List<ProviderMapEntry>,
)

@Serializable
data class ProviderMapEntry(
  val id: String,
  val packageName: String,
  val packagesByRegion: Map<String, String> = emptyMap(),
  val name: String,
  val tmdbProviderIds: List<Int> = emptyList(),
  val listingFallbackIds: List<Int> = emptyList(),
  val ownNetworkIds: List<Int> = emptyList(),
  val ownCompanyIds: List<Int> = emptyList(),
  val fallbackRegion: String? = null,
  val logoPath: String? = null,
  val aggregator: Boolean = false,
  val operator: Boolean = false,
  val tvBuildUnconfirmed: Boolean = false,
) {
  val hasLogo: Boolean
    get() = !logoPath.isNullOrBlank()

  /**
   * True for streaming services offerable in Setup Platforms and controlled by
   * `selectedPlatformIds` (excludes aggregators like Nuvio and video/live apps like YouTube/Twitch).
   */
  val isSetupPlatform: Boolean
    get() = !aggregator && !LiveDataRules.isVideoOrLivePlatform(id)

  fun packageNameForRegion(region: String?): String {
    val norm = region?.trim()?.uppercase(Locale.US)?.takeIf { it.length == 2 } ?: return packageName
    return packagesByRegion[norm]
      ?: packagesByRegion.entries.firstOrNull { it.key.equals(norm, ignoreCase = true) }?.value
      ?: packageName
  }

  fun allPackageNames(): Set<String> =
    buildSet {
      if (packageName.isNotBlank()) add(packageName)
      packagesByRegion.values.filterTo(this) { it.isNotBlank() }
    }

  /**
   * Priority used only for deciding regional Platforms list membership and ordering.
   * Uses [tmdbProviderIds] when any is present in [regionPriorities], otherwise falls back to
   * [listingFallbackIds]. Content requests always use [tmdbProviderIds] directly.
   */
  fun listingPriority(regionPriorities: Map<Int, Int>): Int? {
    val primary = tmdbProviderIds.mapNotNull { regionPriorities[it] }.minOrNull()
    if (primary != null) return primary
    return listingFallbackIds.mapNotNull { regionPriorities[it] }.minOrNull()
  }

  fun isListedIn(providerIds: Set<Int>): Boolean =
    tmdbProviderIds.any { it in providerIds } || listingFallbackIds.any { it in providerIds }

  fun isListedIn(regionPriorities: Map<Int, Int>): Boolean =
    isListedIn(regionPriorities.keys)
}

@Serializable
data class MediaCreditPerson(
  val id: Int,
  val name: String,
  val profilePath: String? = null,
)

@Serializable
data class MediaItem(
  val id: String,
  val title: String,
  val englishTitle: String? = null,
  val originalTitle: String? = null,
  val kind: String,
  val year: String,
  val genre: String,
  val genreIds: List<Int> = emptyList(),
  val dur: String,
  val backdropPath: String,
  val posterPath: String? = null,
  val line: String,
  val logoPath: String?,
  val link: String,
  val progress: Float? = null,
  val leftText: String? = null,
  val remainingMinutes: Int? = null,
  val seasonCount: Int? = null,
  val durationMinutes: Int? = null,
  val nextSeason: Int? = null,
  val nextEpisode: Int? = null,
  val live: Boolean = false,
  val primaryAppId: String? = null,
  val alsoAppIds: List<String> = emptyList(),
  val tmdbMatched: Boolean = true,
  val tmdbId: Int? = null,
  val mediaType: String? = null,
  val homeReason: String? = null,
  val trailerKey: String? = null,
  val isLocalOrigin: Boolean = false,
  val ownImageUrl: String? = null,
  val ownImageCropAspectRatio: Float? = null,
  val titleLanguageTag: String = "",
  val originalTitleLanguageTag: String = "",
  val lineLanguageTag: String = "",
  val originalLanguage: String = "",
  val directors: List<MediaCreditPerson> = emptyList(),
  val cast: List<MediaCreditPerson> = emptyList(),
  /** §11.8 Video/live platform items: button is `Open app` and OK opens the record's intent if present, else the app. */
  val openAppOnly: Boolean = false,
) {
  fun localizedTitle(fallbackUiLanguage: String): LocalizedText =
    LocalizedText(title, titleLanguageTag.ifBlank { fallbackUiLanguage })

  fun localizedLine(fallbackUiLanguage: String): LocalizedText =
    LocalizedText(line, lineLanguageTag.ifBlank { fallbackUiLanguage })
}

@Serializable
data class AppEntry(
  val id: String,
  val name: String,
  val role: String,
  val packageName: String,
  val logoPath: String?,
  val aggregator: Boolean = false,
  val itemIds: List<String> = emptyList(),
  val installed: Boolean = true,
  val displayPriority: Int = Int.MAX_VALUE,
  val itemCategories: Map<String, String> = emptyMap(),
)

@Serializable
data class LiveCatalog(
  val generatedAtEpochMs: Long = 0L,
  val revision: Long = 0L,
  val region: String = "",
  val languageTag: String = "",
  val languageSignature: String = "",
  val apps: List<AppEntry> = emptyList(),
  val items: List<MediaItem> = emptyList(),
  val homeItemIds: List<String> = emptyList(),
  val regionProviderPriorities: Map<Int, Int> = emptyMap(),
  val tmdbEnabled: Boolean = true,
  val lastError: String? = null,
)
