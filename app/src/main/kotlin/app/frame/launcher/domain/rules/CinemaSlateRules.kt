package app.frame.launcher.domain.rules

import android.content.res.Resources
import androidx.annotation.StringRes
import app.frame.launcher.R
import app.frame.launcher.data.GenreTable
import app.frame.launcher.data.model.AppEntry
import app.frame.launcher.data.model.MediaItem

data class CinemaSlateData(
  val titleAndYear: String,
  val kindAndGenres: String,
  val providerName: String,
  val reasonText: String,
)

/**
 * §8.2 & §10.3 Status and cinema slate text rules (no position numbers in cinema):
 * - Now → `Now · {status}` (tr: `Şimdi · {durum}`), where `{status}` equals the home status line text.
 * - Channel → channel category only (`continue watching` / `featured` / `new` / `popular` / `free`, or `live` / `watched` when active).
 * - Title + year, kind/genres, provider, and reason all read from the same [MediaItem] & presentation used by the home info block.
 */
object CinemaSlateRules {

  @StringRes
  fun nowStatusStringRes(
    item: MediaItem,
    isWatched: Boolean = false,
  ): Int {
    val normKind = LiveDataRules.normalizeKind(item.kind)
    val normReason = LiveDataRules.normalizeReason(item.homeReason)
    return when {
      isWatched -> R.string.eyebrow_watched
      item.live || normReason == LiveDataRules.REASON_LIVE -> R.string.eyebrow_live
      item.progress != null || normReason == LiveDataRules.REASON_WATCH_NEXT -> R.string.eyebrow_continue
      normReason == LiveDataRules.REASON_WATCHLIST -> R.string.eyebrow_watchlist
      normKind == LiveDataRules.KIND_TRAILER || normReason == LiveDataRules.REASON_UPCOMING -> R.string.eyebrow_upcoming
      normReason == LiveDataRules.REASON_NEW -> R.string.eyebrow_new
      normReason == LiveDataRules.REASON_NEW_SEASON -> R.string.eyebrow_new_season
      normReason == LiveDataRules.REASON_TRENDING -> R.string.eyebrow_trending
      normReason == LiveDataRules.REASON_LOCAL -> R.string.eyebrow_local
      normReason == LiveDataRules.REASON_SUGGESTED -> R.string.eyebrow_suggested
      else -> R.string.eyebrow_pick
    }
  }

  fun nowStatusText(
    resolveString: (Int) -> String,
    item: MediaItem,
    uiLanguageTag: String,
    isWatched: Boolean = false,
  ): String = uppercaseUiText(
    resolveString(nowStatusStringRes(item, isWatched)),
    uiLanguageTag,
  )

  fun nowStatusText(
    resources: Resources,
    item: MediaItem,
    uiLanguageTag: String,
    isWatched: Boolean = false,
  ): String = nowStatusText(resources::getString, item, uiLanguageTag, isWatched)

  @StringRes
  fun channelCategoryStringRes(
    item: MediaItem,
    channelCategory: String?,
    isWatched: Boolean = false,
  ): Int {
    val normCat = LiveDataRules.normalizeReason(channelCategory)
    val normReason = LiveDataRules.normalizeReason(item.homeReason)
    return when {
      isWatched -> R.string.eyebrow_watched
      item.live || normCat == LiveDataRules.REASON_LIVE || normReason == LiveDataRules.REASON_LIVE ->
        R.string.eyebrow_live
      item.progress != null || normCat == LiveDataRules.REASON_WATCH_NEXT ->
        R.string.eyebrow_continue
      normCat == LiveDataRules.REASON_FEATURED ->
        R.string.cinema_category_featured
      normCat == LiveDataRules.REASON_NEW || normCat == LiveDataRules.REASON_NEW_SEASON ->
        R.string.eyebrow_new
      normCat == LiveDataRules.REASON_FREE ->
        R.string.cinema_category_free
      normCat == LiveDataRules.REASON_POPULAR ->
        R.string.cinema_category_popular
      normCat == LiveDataRules.REASON_TRENDING ->
        R.string.eyebrow_trending
      normReason == LiveDataRules.REASON_WATCH_NEXT ->
        R.string.eyebrow_continue
      normReason == LiveDataRules.REASON_NEW || normReason == LiveDataRules.REASON_NEW_SEASON ->
        R.string.eyebrow_new
      normReason == LiveDataRules.REASON_FREE ->
        R.string.cinema_category_free
      normReason == LiveDataRules.REASON_FEATURED ->
        R.string.cinema_category_featured
      else ->
        R.string.cinema_category_popular
    }
  }

  fun titleAndYear(
    item: MediaItem,
    uiLanguageTag: String,
  ): String {
    val titlePart = uppercaseMediaTitle(
      title = item.title,
      titleLanguageTag = item.titleLanguageTag,
      englishTitle = item.englishTitle,
      fallbackUiLanguageTag = uiLanguageTag,
    ).trim()
    val yearPart = uppercaseSpecialName(item.year).trim()
    return listOf(titlePart, yearPart)
      .filter { it.isNotEmpty() }
      .joinToString(" · ")
  }

  fun sanitizedGenreParts(
    item: MediaItem,
    kindLabel: String,
    uiLanguageTag: String = "",
    genreTable: GenreTable? = null,
  ): List<String> {
    val rawKind = item.kind.trim()
    val rawGenre = if (genreTable != null && uiLanguageTag.isNotBlank()) {
      genreTable.resolveForItem(item, uiLanguageTag)
    } else {
      item.genre
    }
    return rawGenre.split("·")
      .map { it.trim() }
      .filter { part ->
        part.isNotEmpty() &&
          !part.equals(kindLabel, ignoreCase = true) &&
          (rawKind.isEmpty() || !part.equals(rawKind, ignoreCase = true)) &&
          (!item.live || (!part.contains("izleyici", ignoreCase = true) && !part.contains("viewer", ignoreCase = true)))
      }
      .take(2)
  }

  fun kindLabelFor(
    resolveString: (Int) -> String,
    rawKind: String,
  ): String = when (LiveDataRules.normalizeKind(rawKind)) {
    LiveDataRules.KIND_MOVIE -> resolveString(R.string.kind_movie)
    LiveDataRules.KIND_SERIES -> resolveString(R.string.kind_series)
    LiveDataRules.KIND_LIVE -> resolveString(R.string.kind_live)
    LiveDataRules.KIND_VIDEO -> resolveString(R.string.kind_video)
    LiveDataRules.KIND_TRAILER -> resolveString(R.string.kind_trailer)
    else -> rawKind
  }

  fun kindAndGenres(
    resolveString: (Int) -> String,
    item: MediaItem,
    uiLanguageTag: String,
    genreTable: GenreTable? = null,
  ): String {
    val kindPart = when {
      item.kind.isNotBlank() -> kindLabelFor(resolveString, item.kind)
      item.live -> resolveString(R.string.kind_live_stream)
      else -> ""
    }
    val genreParts = sanitizedGenreParts(item, kindPart, uiLanguageTag = uiLanguageTag, genreTable = genreTable)
    return buildList {
      if (kindPart.isNotEmpty()) add(uppercaseUiText(kindPart, uiLanguageTag))
      genreParts.forEach { add(uppercaseUiText(it, uiLanguageTag)) }
    }.joinToString(" · ")
  }

  fun kindAndGenres(
    resources: Resources,
    item: MediaItem,
    uiLanguageTag: String,
    genreTable: GenreTable? = null,
  ): String = kindAndGenres(resources::getString, item, uiLanguageTag, genreTable)

  fun formatBottomRight(
    nowLabel: String,
    valueLabel: String,
    inChannel: Boolean,
    uiLanguageTag: String,
  ): String {
    val upperValue = uppercaseUiText(valueLabel, uiLanguageTag)
    return if (inChannel) {
      upperValue
    } else {
      "${uppercaseUiText(nowLabel, uiLanguageTag)} · $upperValue"
    }
  }

  fun bottomRightText(
    resolveString: (Int) -> String,
    item: MediaItem,
    inChannel: Boolean,
    channelApp: AppEntry?,
    uiLanguageTag: String,
    isWatched: Boolean = false,
  ): String {
    return if (inChannel && channelApp != null) {
      val catRes = channelCategoryStringRes(
        item = item,
        channelCategory = channelApp.itemCategories[item.id],
        isWatched = isWatched,
      )
      formatBottomRight(
        nowLabel = "",
        valueLabel = resolveString(catRes),
        inChannel = true,
        uiLanguageTag = uiLanguageTag,
      )
    } else {
      formatBottomRight(
        nowLabel = resolveString(R.string.reel_now_title),
        valueLabel = resolveString(nowStatusStringRes(item, isWatched)),
        inChannel = false,
        uiLanguageTag = uiLanguageTag,
      )
    }
  }

  fun bottomRightText(
    resources: Resources,
    item: MediaItem,
    inChannel: Boolean,
    channelApp: AppEntry?,
    uiLanguageTag: String,
    isWatched: Boolean = false,
  ): String = bottomRightText(resources::getString, item, inChannel, channelApp, uiLanguageTag, isWatched)

  fun resolvePrimaryApp(
    item: MediaItem?,
    candidateApps: List<AppEntry>,
    appsById: Map<String, AppEntry> = emptyMap(),
  ): AppEntry? {
    if (item == null) return null
    val ids = (listOfNotNull(item.primaryAppId) + item.alsoAppIds).distinct()
    val candidatesById = candidateApps.associateBy { it.id }
    // §8.3: a continue frame's main app is the one holding the progress, aggregator or not.
    if (isContinueFrame(item)) {
      item.primaryAppId?.let { id -> candidatesById[id] ?: appsById[id] }?.let { return it }
    }
    val matching = ids.mapNotNull { candidatesById[it] ?: appsById[it] }
      .filter { it.id in candidatesById || it.installed }
    if (matching.isEmpty()) return null
    val nonAggregators = matching.filterNot { it.aggregator }
    val pool = nonAggregators.ifEmpty { matching }
    return pool.firstOrNull { it.installed } ?: pool.firstOrNull()
  }

  fun resolveVisibleProviders(
    item: MediaItem,
    primaryApp: AppEntry?,
    candidateApps: List<AppEntry>,
    appsById: Map<String, AppEntry> = emptyMap(),
  ): List<AppEntry> {
    val dockIndexById = candidateApps.withIndex().associate { it.value.id to it.index }
    val ids = (listOfNotNull(primaryApp?.id) + item.alsoAppIds).distinct()
    val raw = ids.mapNotNull { id -> candidateApps.firstOrNull { it.id == id } ?: appsById[id] }
    val recordApp = if (isContinueFrame(item)) {
      raw.firstOrNull { it.id == item.primaryAppId }
    } else {
      null
    }
    val rest = raw.filter { it.id != recordApp?.id }
    val nonAggregators = rest.filterNot { it.aggregator }
    val filtered = nonAggregators.ifEmpty { if (recordApp != null) emptyList() else rest }
    val sorted = filtered.sortedWith(
      compareBy<AppEntry> { if (it.installed) 0 else 1 }
        .thenBy { dockIndexById[it.id] ?: Int.MAX_VALUE }
        .thenBy { it.displayPriority },
    )
    return listOfNotNull(recordApp) + sorted
  }

  /** §8.3: a frame whose main app holds the viewer's progress record. */
  private fun isContinueFrame(item: MediaItem): Boolean =
    LiveDataRules.normalizeReason(item.homeReason) == LiveDataRules.REASON_WATCH_NEXT &&
      !item.primaryAppId.isNullOrBlank()

  fun formatProviders(providerNames: List<String>): String =
    providerNames.asSequence()
      .map { uppercaseSpecialName(it.trim()) }
      .filter { it.isNotEmpty() }
      .distinct()
      .joinToString(" · ")

  fun buildSlate(
    resolveString: (Int) -> String,
    item: MediaItem,
    providerNames: List<String>,
    inChannel: Boolean,
    channelApp: AppEntry?,
    uiLanguageTag: String,
    isWatched: Boolean = false,
    genreTable: GenreTable? = null,
  ): CinemaSlateData = CinemaSlateData(
    titleAndYear = titleAndYear(item, uiLanguageTag),
    kindAndGenres = kindAndGenres(resolveString, item, uiLanguageTag, genreTable),
    providerName = formatProviders(providerNames),
    reasonText = bottomRightText(
      resolveString = resolveString,
      item = item,
      inChannel = inChannel,
      channelApp = channelApp,
      uiLanguageTag = uiLanguageTag,
      isWatched = isWatched,
    ),
  )

  fun buildSlate(
    resources: Resources,
    item: MediaItem,
    providerNames: List<String>,
    inChannel: Boolean,
    channelApp: AppEntry?,
    uiLanguageTag: String,
    isWatched: Boolean = false,
    genreTable: GenreTable? = null,
  ): CinemaSlateData = buildSlate(
    resolveString = resources::getString,
    item = item,
    providerNames = providerNames,
    inChannel = inChannel,
    channelApp = channelApp,
    uiLanguageTag = uiLanguageTag,
    isWatched = isWatched,
    genreTable = genreTable,
  )

  fun buildSlate(
    resolveString: (Int) -> String,
    item: MediaItem,
    primaryProviderName: String,
    inChannel: Boolean,
    channelApp: AppEntry?,
    uiLanguageTag: String,
    isWatched: Boolean = false,
  ): CinemaSlateData = buildSlate(
    resolveString = resolveString,
    item = item,
    providerNames = listOf(primaryProviderName),
    inChannel = inChannel,
    channelApp = channelApp,
    uiLanguageTag = uiLanguageTag,
    isWatched = isWatched,
  )

  fun buildSlate(
    resources: Resources,
    item: MediaItem,
    primaryProviderName: String,
    inChannel: Boolean,
    channelApp: AppEntry?,
    uiLanguageTag: String,
    isWatched: Boolean = false,
  ): CinemaSlateData = buildSlate(
    resolveString = resources::getString,
    item = item,
    providerNames = listOf(primaryProviderName),
    inChannel = inChannel,
    channelApp = channelApp,
    uiLanguageTag = uiLanguageTag,
    isWatched = isWatched,
  )
}
