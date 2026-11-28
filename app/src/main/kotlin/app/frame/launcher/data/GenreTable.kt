package app.frame.launcher.data

import android.content.Context
import app.frame.launcher.data.model.MediaItem
import app.frame.launcher.domain.rules.LiveDataRules
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.Locale

/**
 * §8.12.3 & §11.2 Bundled TMDB genre table (`assets/genres.json`), generated at build time by
 * `./gradlew bundleGenres` from `genre/movie/list` and `genre/tv/list` for every Interface
 * language in `values-*`. Genre names always follow the Interface language, never Summary.
 */
class GenreTable private constructor(
  private val byLanguage: Map<String, LanguageGenres>,
) {
  @Serializable
  private data class BundledGenresFile(
    val languages: Map<String, LanguageGenres> = emptyMap(),
  )

  @Serializable
  data class LanguageGenres(
    val movie: Map<Int, String> = emptyMap(),
    val tv: Map<Int, String> = emptyMap(),
  )

  fun hasLanguage(uiLanguage: String): Boolean {
    val norm = uiLanguage.trim().lowercase(Locale.US)
    val primary = norm.substringBefore('-').substringBefore('_')
    return norm in byLanguage || primary in byLanguage
  }

  private fun languageEntry(uiLanguage: String): LanguageGenres? {
    val norm = uiLanguage.trim().lowercase(Locale.US)
    val primary = norm.substringBefore('-').substringBefore('_')
    return byLanguage[norm] ?: byLanguage[primary] ?: byLanguage["en"]
  }

  fun lookupName(
    genreId: Int,
    mediaType: String?,
    uiLanguage: String,
  ): String? {
    val entry = languageEntry(uiLanguage) ?: return null
    val raw = when (mediaType?.lowercase(Locale.US)) {
      "tv", LiveDataRules.KIND_SERIES -> entry.tv[genreId] ?: entry.movie[genreId]
      else -> entry.movie[genreId] ?: entry.tv[genreId]
    }
    return raw?.let { LiveDataRules.normalizeGenreName(it, uiLanguage) }?.takeIf { it.isNotBlank() }
  }

  fun resolveGenreNames(
    genreIds: List<Int>,
    mediaType: String?,
    uiLanguage: String,
    fallbackGenre: String = "",
    limit: Int = 2,
  ): List<String> {
    if (genreIds.isNotEmpty()) {
      val resolved = genreIds
        .mapNotNull { id -> lookupName(id, mediaType, uiLanguage) }
        .distinct()
        .take(limit)
      if (resolved.isNotEmpty()) return resolved
    }
    if (fallbackGenre.isBlank()) return emptyList()
    return fallbackGenre.split("·")
      .map { LiveDataRules.normalizeGenreName(it, uiLanguage) }
      .filter { it.isNotEmpty() }
      .distinct()
      .take(limit)
  }

  fun resolveGenreString(
    genreIds: List<Int>,
    mediaType: String?,
    uiLanguage: String,
    fallbackGenre: String = "",
    limit: Int = 2,
  ): String = resolveGenreNames(
    genreIds = genreIds,
    mediaType = mediaType,
    uiLanguage = uiLanguage,
    fallbackGenre = fallbackGenre,
    limit = limit,
  ).joinToString(" · ")

  fun resolveForItem(
    item: MediaItem,
    uiLanguage: String,
    limit: Int = 2,
  ): String = resolveGenreString(
    genreIds = item.genreIds,
    mediaType = item.mediaType ?: LiveDataRules.normalizeKind(item.kind),
    uiLanguage = uiLanguage,
    fallbackGenre = item.genre,
    limit = limit,
  )

  companion object {
    const val ASSET_FILE = "genres.json"
    val EMPTY = GenreTable(emptyMap())
    private val json = Json { ignoreUnknownKeys = true }

    @Volatile
    private var cachedFromAssets: GenreTable? = null

    fun parse(rawJson: String): GenreTable {
      val file = runCatching { json.decodeFromString<BundledGenresFile>(rawJson) }.getOrNull()
        ?: return EMPTY
      val normalized = file.languages.entries.associate { (lang, maps) ->
        lang.trim().lowercase(Locale.US) to maps
      }
      return GenreTable(normalized)
    }

    fun fromMap(byLanguage: Map<String, LanguageGenres>): GenreTable =
      GenreTable(byLanguage.entries.associate { (k, v) -> k.trim().lowercase(Locale.US) to v })

    fun fromContext(context: Context): GenreTable {
      cachedFromAssets?.let { return it }
      val parsed = runCatching {
        context.assets.open(ASSET_FILE).bufferedReader().use { parse(it.readText()) }
      }.getOrDefault(EMPTY)
      if (parsed.byLanguage.isNotEmpty()) {
        cachedFromAssets = parsed
      }
      return parsed
    }
  }
}
