package app.frame.launcher.data.live

import app.frame.launcher.data.SetupLanguageChoices
import app.frame.launcher.data.model.MediaItem
import app.frame.launcher.domain.rules.LiveDataRules
import app.frame.launcher.domain.rules.SearchRules

internal data class TextSearchQueryResult(
  val entries: List<SearchRules.TmdbSearchEntry>,
  val fromNetwork: Boolean,
)

internal suspend fun LiveCatalogBuilder.searchTmdbMultiImpl(
  query: String,
  choices: SetupLanguageChoices,
): TextSearchQueryResult {
  val trimmed = query.trim()
  if (!tmdbClient.isConfigured || trimmed.isBlank()) {
    return TextSearchQueryResult(entries = emptyList(), fromNetwork = false)
  }
  val language = resolveSummaryTmdbLanguage(choices)
  val raw = runCatching {
    tmdbClient.searchMulti(
      query = trimmed,
      language = language,
      includePeople = true,
    )
  }.getOrNull() ?: return TextSearchQueryResult(entries = emptyList(), fromNetwork = false)

  val entries = mutableListOf<SearchRules.TmdbSearchEntry>()
  raw.forEachIndexed { idx, disc ->
    if (disc.adult) return@forEachIndexed
    when (disc.mediaType) {
      "movie", "tv" -> {
        val item = buildLightweightPersonMediaItem(
          disc = disc,
          mediaType = disc.mediaType,
          language = language,
          choices = choices,
          matchedProviders = emptyList(),
        ) ?: return@forEachIndexed
        entries += SearchRules.TmdbSearchEntry(
          item = item,
          popularity = disc.popularity,
          tmdbOrder = idx,
        )
      }
      "person" -> {
        if (!SearchRules.isSearchPersonEligible(disc.knownForDepartment)) return@forEachIndexed
        val name = disc.name?.trim().orEmpty()
        if (name.isBlank()) return@forEachIndexed
        val item = MediaItem(
          id = "person_${disc.id}",
          title = name,
          kind = LiveDataRules.KIND_PERSON,
          year = "",
          genre = "",
          dur = "",
          backdropPath = "",
          line = disc.knownForDepartment.orEmpty(),
          logoPath = null,
          link = "https://www.themoviedb.org/person/${disc.id}",
          tmdbMatched = true,
          tmdbId = disc.id,
          mediaType = "person",
          ownImageUrl = disc.profilePath,
          isLocalOrigin = false,
        )
        entries += SearchRules.TmdbSearchEntry(
          item = item,
          popularity = disc.popularity,
          tmdbOrder = idx,
        )
      }
    }
  }
  return TextSearchQueryResult(entries = entries, fromNetwork = true)
}
