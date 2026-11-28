package app.frame.launcher.data.live

import app.frame.launcher.data.model.ProviderMapEntry
import app.frame.launcher.data.tmdb.TmdbDetailResponse
import app.frame.launcher.data.tmdb.TmdbDiscoverItem
import app.frame.launcher.data.tmdb.TmdbDiscoverResponse
import app.frame.launcher.domain.rules.LiveDataRules
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.max

internal data class PoolCandidate(
  val key: String,
  val mediaType: String,
  val tmdbId: Int,
  val sourceAppId: String,
  val isNew: Boolean,
  val summary: TmdbDiscoverItem,
  val isLocalOrigin: Boolean,
  val reason: String,
  val isTraktRecommended: Boolean = false,
  val availableAppIds: List<String> = emptyList(),
  val popularTier: Int = 2,
  val isRecent: Boolean = false,
)

internal data class RawPlatformPool(
  val newItems: List<TmdbDiscoverItem>,
  val popularItems: List<TmdbDiscoverItem>,
  val digitalNewMovieIds: Set<Int> = emptySet(),
  val ownProductionKeys: Set<String> = emptySet(),
)

internal data class PlatformCandidatePools(
  val newItems: List<PoolCandidate>,
  val popularItems: List<PoolCandidate>,
)

private data class NewPoolDiscoverResult(
  val items: List<TmdbDiscoverItem>,
  val digitalMovieIds: Set<Int>,
)

private data class PopularPoolDiscoverResult(
  val items: List<TmdbDiscoverItem>,
  val ownProductionKeys: Set<String>,
)

internal fun LiveCatalogBuilder.resolveActiveDockEntries(
  installedPackages: Set<String>,
  preferredDockIds: List<String>,
  hiddenAppIds: Set<String>,
  selectedPlatformIds: List<String>?,
  regionPriorities: Map<Int, Int>,
  tmdbEnabled: Boolean,
  extraDockEntries: List<ProviderMapEntry> = emptyList(),
  region: String = LiveDataRules.DEFAULT_REGION,
): List<ProviderMapEntry> {
  val allEntries = (providerMapRepository.entries + extraDockEntries).distinctBy { it.id }
  val selectedSet = selectedPlatformIds?.toSet()
  val installedEntries = allEntries.filter { entry ->
    val pkg = entry.packageNameForRegion(region)
    pkg in installedPackages &&
      entry.id !in hiddenAppIds &&
      (entry.hasLogo || entry.aggregator || entry.id.startsWith("pkg:")) &&
      (!entry.isSetupPlatform || selectedSet == null || entry.id in selectedSet)
  }
  val installedById = installedEntries.associateBy { it.id }
  val seedOrder = (preferredDockIds + selectedPlatformIds.orEmpty()).distinct()

  // User's installed apps in dock order first, then remaining eligible installed provider_map apps
  val orderedInstalled = buildList {
    seedOrder.mapNotNull { installedById[it] }.forEach { add(it) }
    installedEntries.filter { it !in this }.forEach { add(it) }
  }

  // Uninstalled platforms: when selectedPlatformIds is set, only selected streaming platforms
  // with a logo (never operator apps when uninstalled).
  val uninstalledShowcase = allEntries
    .filter { entry ->
      val pkg = entry.packageNameForRegion(region)
      pkg !in installedPackages &&
        !entry.aggregator &&
        !entry.operator &&
        entry.hasLogo &&
        entry.id !in hiddenAppIds &&
        entry.isSetupPlatform &&
        (selectedSet == null || entry.id in selectedSet) &&
        (!tmdbEnabled ||
          entry.isListedIn(regionPriorities) ||
          (selectedSet != null && !entry.fallbackRegion.isNullOrBlank()))
    }
    .sortedBy { entry ->
      entry.listingPriority(regionPriorities) ?: Int.MAX_VALUE
    }

  return orderedInstalled + uninstalledShowcase
}

internal suspend fun LiveCatalogBuilder.fetchAllPlatformPools(
  entries: List<ProviderMapEntry>,
  region: String,
  language: String,
  movieDigitalSinceStr: String,
  moviePrimarySinceStr: String,
  seriesSinceStr: String,
  recentSinceStr: String,
  todayStr: String,
  tmdbEnabled: Boolean,
  alreadyWatchedKeys: Set<String> = emptySet(),
  includeNew: Boolean = true,
  includePopular: Boolean = true,
  allowPage2AndFallback: Boolean = true,
  onProgress: ((completed: Int, total: Int) -> Unit)? = null,
): Map<String, RawPlatformPool> = coroutineScope {
  val poolEntries = entries.filter {
    !it.aggregator &&
      !LiveDataRules.isNonContentExempt(it.id) &&
      it.tmdbProviderIds.isNotEmpty()
  }
  val total = (poolEntries.size + 1).coerceAtLeast(1)
  onProgress?.invoke(0, total)
  if (!tmdbEnabled || poolEntries.isEmpty()) return@coroutineScope emptyMap()
  val semaphore = Semaphore(LiveDataRules.TMDB_CONCURRENCY_LIMIT)
  val done = AtomicInteger(0)
  poolEntries
    .map { entry ->
      async {
        semaphore.withPermit {
          val res = entry.id to fetchSinglePlatformPool(
            entry = entry,
            region = region,
            language = language,
            movieDigitalSinceStr = movieDigitalSinceStr,
            moviePrimarySinceStr = moviePrimarySinceStr,
            seriesSinceStr = seriesSinceStr,
            recentSinceStr = recentSinceStr,
            todayStr = todayStr,
            alreadyWatchedKeys = alreadyWatchedKeys,
            includeNew = includeNew,
            includePopular = includePopular,
            allowPage2AndFallback = allowPage2AndFallback,
          )
          onProgress?.invoke(done.incrementAndGet(), total)
          res
        }
      }
    }
    .awaitAll()
    .toMap()
}

internal suspend fun LiveCatalogBuilder.fetchSinglePlatformPool(
  entry: ProviderMapEntry,
  region: String,
  language: String,
  movieDigitalSinceStr: String,
  moviePrimarySinceStr: String,
  seriesSinceStr: String,
  recentSinceStr: String,
  todayStr: String,
  alreadyWatchedKeys: Set<String> = emptySet(),
  includeNew: Boolean = true,
  includePopular: Boolean = true,
  allowPage2AndFallback: Boolean = true,
): RawPlatformPool = coroutineScope {
  val primaryNew = if (includeNew) {
    fetchNewPoolForRegion(
      providerIds = entry.tmdbProviderIds,
      region = region,
      language = language,
      movieDigitalSinceStr = movieDigitalSinceStr,
      moviePrimarySinceStr = moviePrimarySinceStr,
      seriesSinceStr = seriesSinceStr,
      untilDate = todayStr,
      alreadyWatchedKeys = alreadyWatchedKeys,
      allowPage2 = allowPage2AndFallback,
    )
  } else {
    NewPoolDiscoverResult(emptyList(), emptySet())
  }
  val primaryPop = if (includePopular) {
    fetchPopularPoolForRegion(
      providerIds = entry.tmdbProviderIds,
      ownNetworkIds = entry.ownNetworkIds,
      ownCompanyIds = entry.ownCompanyIds,
      region = region,
      language = language,
      recentSinceStr = recentSinceStr,
      untilDate = todayStr,
      alreadyWatchedKeys = alreadyWatchedKeys,
      allowPage2 = allowPage2AndFallback,
    )
  } else {
    PopularPoolDiscoverResult(emptyList(), emptySet())
  }

  val combinedCount = (primaryNew.items + primaryPop.items).distinctBy { "${it.mediaType}:${it.id}" }.size
  if (allowPage2AndFallback &&
    combinedCount < LiveDataRules.THIN_POOL_THRESHOLD &&
    !entry.fallbackRegion.isNullOrBlank()
  ) {
    val fbRegion = entry.fallbackRegion
    val fbNew = fetchNewPoolForRegion(
      providerIds = entry.tmdbProviderIds,
      region = fbRegion,
      language = language,
      movieDigitalSinceStr = movieDigitalSinceStr,
      moviePrimarySinceStr = moviePrimarySinceStr,
      seriesSinceStr = seriesSinceStr,
      untilDate = todayStr,
      alreadyWatchedKeys = alreadyWatchedKeys,
      allowPage2 = true,
    )
    val fbPop = fetchPopularPoolForRegion(
      providerIds = entry.tmdbProviderIds,
      ownNetworkIds = entry.ownNetworkIds,
      ownCompanyIds = entry.ownCompanyIds,
      region = fbRegion,
      language = language,
      recentSinceStr = recentSinceStr,
      untilDate = todayStr,
      alreadyWatchedKeys = alreadyWatchedKeys,
      allowPage2 = true,
    )
    RawPlatformPool(
      newItems = (primaryNew.items + fbNew.items).distinctBy { "${it.mediaType}:${it.id}" },
      popularItems = (primaryPop.items + fbPop.items).distinctBy { "${it.mediaType}:${it.id}" },
      digitalNewMovieIds = primaryNew.digitalMovieIds + fbNew.digitalMovieIds,
      ownProductionKeys = primaryPop.ownProductionKeys + fbPop.ownProductionKeys,
    )
  } else {
    RawPlatformPool(
      newItems = primaryNew.items.distinctBy { "${it.mediaType}:${it.id}" },
      popularItems = primaryPop.items.distinctBy { "${it.mediaType}:${it.id}" },
      digitalNewMovieIds = primaryNew.digitalMovieIds,
      ownProductionKeys = primaryPop.ownProductionKeys,
    )
  }
}

private fun hasMoreDiscoverPages(page1: TmdbDiscoverResponse?): Boolean {
  if (page1 == null || page1.results.isEmpty()) return false
  return page1.totalPages > 1 || page1.results.size >= LiveDataRules.THIN_POOL_THRESHOLD
}

private suspend fun LiveCatalogBuilder.fetchNewPoolForRegion(
  providerIds: List<Int>,
  region: String,
  language: String,
  movieDigitalSinceStr: String,
  moviePrimarySinceStr: String,
  seriesSinceStr: String,
  untilDate: String,
  alreadyWatchedKeys: Set<String> = emptySet(),
  allowPage2: Boolean = true,
): NewPoolDiscoverResult = coroutineScope {
  val moviePrimaryJob = async {
    tmdbClient.discoverPage(
      mediaType = "movie",
      region = region,
      language = language,
      providerIds = providerIds,
      monetizationTypes = LiveDataRules.DISCOVER_MONETIZATION_ALL,
      withoutGenres = LiveDataRules.EXCLUDED_GENRES_NEW,
      releaseDateGte = moviePrimarySinceStr,
      releaseDateLte = untilDate,
      dateFieldOverride = "primary_release_date",
      page = 1,
    )
  }
  val movieDigitalJob = async {
    tmdbClient.discoverPage(
      mediaType = "movie",
      region = region,
      language = language,
      providerIds = providerIds,
      monetizationTypes = LiveDataRules.DISCOVER_MONETIZATION_ALL,
      withoutGenres = LiveDataRules.EXCLUDED_GENRES_NEW,
      releaseDateGte = movieDigitalSinceStr,
      releaseDateLte = untilDate,
      dateFieldOverride = "release_date",
      releaseRegion = region,
      withReleaseType = "4",
      page = 1,
    )
  }
  val tvAirDateJob = async {
    tmdbClient.discoverPage(
      mediaType = "tv",
      region = region,
      language = language,
      providerIds = providerIds,
      monetizationTypes = LiveDataRules.DISCOVER_MONETIZATION_ALL,
      withoutGenres = LiveDataRules.EXCLUDED_GENRES_NEW,
      releaseDateGte = seriesSinceStr,
      releaseDateLte = untilDate,
      dateFieldOverride = "air_date",
      page = 1,
    )
  }
  val p1Primary = moviePrimaryJob.await()
  val p1Digital = movieDigitalJob.await()
  val p1Tv = tvAirDateJob.await()

  val page1Combined = (p1Primary?.results.orEmpty() + p1Digital?.results.orEmpty() + p1Tv?.results.orEmpty())
    .distinctBy { "${it.mediaType ?: "movie"}:${it.id}" }
  val usablePage1 = filterByMedianVote(
    page1Combined.filter {
      !it.adult &&
        LiveDataRules.EXCLUDED_GENRES_NEW.none { g -> g in it.genreIds } &&
        "${it.mediaType ?: "movie"}:${it.id}" !in alreadyWatchedKeys
    },
  )

  val needPage2 = allowPage2 && usablePage1.size < LiveDataRules.THIN_POOL_THRESHOLD
  val p2PrimaryDeferred = if (needPage2 && hasMoreDiscoverPages(p1Primary)) {
    async {
      tmdbClient.discover(
        mediaType = "movie",
        region = region,
        language = language,
        providerIds = providerIds,
        monetizationTypes = LiveDataRules.DISCOVER_MONETIZATION_ALL,
        withoutGenres = LiveDataRules.EXCLUDED_GENRES_NEW,
        releaseDateGte = moviePrimarySinceStr,
        releaseDateLte = untilDate,
        dateFieldOverride = "primary_release_date",
        page = 2,
      )
    }
  } else null
  val p2DigitalDeferred = if (needPage2 && hasMoreDiscoverPages(p1Digital)) {
    async {
      tmdbClient.discover(
        mediaType = "movie",
        region = region,
        language = language,
        providerIds = providerIds,
        monetizationTypes = LiveDataRules.DISCOVER_MONETIZATION_ALL,
        withoutGenres = LiveDataRules.EXCLUDED_GENRES_NEW,
        releaseDateGte = movieDigitalSinceStr,
        releaseDateLte = untilDate,
        dateFieldOverride = "release_date",
        releaseRegion = region,
        withReleaseType = "4",
        page = 2,
      )
    }
  } else null
  val p2TvDeferred = if (needPage2 && hasMoreDiscoverPages(p1Tv)) {
    async {
      tmdbClient.discover(
        mediaType = "tv",
        region = region,
        language = language,
        providerIds = providerIds,
        monetizationTypes = LiveDataRules.DISCOVER_MONETIZATION_ALL,
        withoutGenres = LiveDataRules.EXCLUDED_GENRES_NEW,
        releaseDateGte = seriesSinceStr,
        releaseDateLte = untilDate,
        dateFieldOverride = "air_date",
        page = 2,
      )
    }
  } else null

  val allPrimary = p1Primary?.results.orEmpty() + p2PrimaryDeferred?.await().orEmpty()
  val allDigital = p1Digital?.results.orEmpty() + p2DigitalDeferred?.await().orEmpty()
  val allTv = p1Tv?.results.orEmpty() + p2TvDeferred?.await().orEmpty()
  NewPoolDiscoverResult(
    items = (allPrimary + allDigital + allTv)
      .distinctBy { "${it.mediaType}:${it.id}" }
      .sortedByDescending { it.popularity },
    digitalMovieIds = allDigital.mapTo(mutableSetOf()) { it.id },
  )
}

private suspend fun LiveCatalogBuilder.fetchPopularPoolForRegion(
  providerIds: List<Int>,
  ownNetworkIds: List<Int>,
  ownCompanyIds: List<Int>,
  region: String,
  language: String,
  recentSinceStr: String,
  untilDate: String,
  alreadyWatchedKeys: Set<String> = emptySet(),
  allowPage2: Boolean = true,
): PopularPoolDiscoverResult = coroutineScope {
  val ownMovieP1Job = if (ownCompanyIds.isNotEmpty()) {
    async {
      tmdbClient.discoverPage(
        mediaType = "movie",
        region = region,
        language = language,
        providerIds = providerIds,
        monetizationTypes = LiveDataRules.DISCOVER_MONETIZATION_ALL,
        withoutGenres = emptySet(),
        releaseDateGte = recentSinceStr,
        releaseDateLte = untilDate,
        withCompanies = ownCompanyIds,
        page = 1,
      )
    }
  } else null
  val ownTvP1Job = if (ownNetworkIds.isNotEmpty()) {
    async {
      tmdbClient.discoverPage(
        mediaType = "tv",
        region = region,
        language = language,
        providerIds = providerIds,
        monetizationTypes = LiveDataRules.DISCOVER_MONETIZATION_ALL,
        withoutGenres = emptySet(),
        releaseDateGte = recentSinceStr,
        releaseDateLte = untilDate,
        withNetworks = ownNetworkIds,
        page = 1,
      )
    }
  } else null
  val movieP1Job = async {
    tmdbClient.discoverPage(
      mediaType = "movie",
      region = region,
      language = language,
      providerIds = providerIds,
      monetizationTypes = LiveDataRules.DISCOVER_MONETIZATION_ALL,
      withoutGenres = emptySet(),
      releaseDateGte = null,
      releaseDateLte = untilDate,
      page = 1,
    )
  }
  val tvP1Job = async {
    tmdbClient.discoverPage(
      mediaType = "tv",
      region = region,
      language = language,
      providerIds = providerIds,
      monetizationTypes = LiveDataRules.DISCOVER_MONETIZATION_ALL,
      withoutGenres = emptySet(),
      releaseDateGte = null,
      releaseDateLte = untilDate,
      page = 1,
    )
  }
  val ownMovieP1 = ownMovieP1Job?.await()?.results.orEmpty()
  val ownTvP1 = ownTvP1Job?.await()?.results.orEmpty()
  val movieP1 = movieP1Job.await()
  val tvP1 = tvP1Job.await()

  val ownProductionKeys = (ownMovieP1 + ownTvP1).mapTo(mutableSetOf()) { "${it.mediaType ?: "movie"}:${it.id}" }
  val ownUsable = filterByMedianVote(
    (ownMovieP1 + ownTvP1)
      .distinctBy { "${it.mediaType ?: "movie"}:${it.id}" }
      .filter { !it.adult && "${it.mediaType ?: "movie"}:${it.id}" !in alreadyWatchedKeys },
  )
  val page1Generic = (movieP1?.results.orEmpty() + tvP1?.results.orEmpty())
    .distinctBy { "${it.mediaType ?: "movie"}:${it.id}" }
  val genericUsable = filterByMedianVote(
    page1Generic.filter { !it.adult && "${it.mediaType ?: "movie"}:${it.id}" !in alreadyWatchedKeys },
  )
  val usablePage1 = (ownUsable + genericUsable).distinctBy { "${it.mediaType ?: "movie"}:${it.id}" }

  val needPage2 = allowPage2 && usablePage1.size < LiveDataRules.THIN_POOL_THRESHOLD
  val movieP2Deferred = if (needPage2 && hasMoreDiscoverPages(movieP1)) {
    async {
      tmdbClient.discover(
        mediaType = "movie",
        region = region,
        language = language,
        providerIds = providerIds,
        monetizationTypes = LiveDataRules.DISCOVER_MONETIZATION_ALL,
        withoutGenres = emptySet(),
        releaseDateGte = null,
        releaseDateLte = untilDate,
        page = 2,
      )
    }
  } else null
  val tvP2Deferred = if (needPage2 && hasMoreDiscoverPages(tvP1)) {
    async {
      tmdbClient.discover(
        mediaType = "tv",
        region = region,
        language = language,
        providerIds = providerIds,
        monetizationTypes = LiveDataRules.DISCOVER_MONETIZATION_ALL,
        withoutGenres = emptySet(),
        releaseDateGte = null,
        releaseDateLte = untilDate,
        page = 2,
      )
    }
  } else null

  val combined = (ownMovieP1 + ownTvP1 + page1Generic + movieP2Deferred?.await().orEmpty() + tvP2Deferred?.await().orEmpty())
    .distinctBy { "${it.mediaType ?: "movie"}:${it.id}" }
    .sortedByDescending { it.popularity }
  PopularPoolDiscoverResult(items = combined, ownProductionKeys = ownProductionKeys)
}

internal suspend fun LiveCatalogBuilder.fetchLocalBoostCandidates(
  entries: List<ProviderMapEntry>,
  region: String,
  language: String,
  logoLanguage: String,
  summaryLanguage: String,
  titleTmdbLanguage: String? = null,
  recentSinceStr: String,
  todayStr: String,
  todayDate: LocalDate,
  dockOrder: List<String>,
  installedIds: Set<String>,
  regionPriorities: Map<Int, Int>,
  alreadyWatchedKeys: Set<String>,
  detailCache: MutableMap<String, TmdbDetailResponse>,
  newDetails: MutableMap<String, TmdbDetailResponse>,
  semaphore: Semaphore,
  maxCandidates: Int = Int.MAX_VALUE,
): List<PoolCandidate> = coroutineScope {
  val allIds = entries.filter { !it.aggregator }.flatMap { it.tmdbProviderIds }.distinct()
  if (allIds.isEmpty()) return@coroutineScope emptyList()
  val recentCutoffDate = todayDate.minusYears(LiveDataRules.POPULAR_RECENT_YEARS)

  val recentMovieDeferred = async {
    tmdbClient.discover(
      mediaType = "movie",
      region = region,
      language = language,
      providerIds = allIds,
      monetizationTypes = LiveDataRules.DISCOVER_MONETIZATION_ALL,
      withoutGenres = LiveDataRules.EXCLUDED_GENRES_NOW,
      releaseDateGte = recentSinceStr,
      releaseDateLte = todayStr,
      originCountry = region,
      page = 1,
    )
  }
  val recentTvDeferred = async {
    tmdbClient.discover(
      mediaType = "tv",
      region = region,
      language = language,
      providerIds = allIds,
      monetizationTypes = LiveDataRules.DISCOVER_MONETIZATION_ALL,
      withoutGenres = LiveDataRules.EXCLUDED_GENRES_NOW,
      releaseDateGte = recentSinceStr,
      releaseDateLte = todayStr,
      originCountry = region,
      page = 1,
    )
  }
  val recentDiscovered = (recentMovieDeferred.await() + recentTvDeferred.await())
    .filter { !it.adult }
    .distinctBy { "${it.mediaType ?: "movie"}:${it.id}" }
    .filter { "${it.mediaType ?: "movie"}:${it.id}" !in alreadyWatchedKeys }
    .sortedByDescending { it.popularity }

  val olderDiscovered = if (recentDiscovered.size < maxCandidates) {
    val olderMovieDeferred = async {
      tmdbClient.discover(
        mediaType = "movie",
        region = region,
        language = language,
        providerIds = allIds,
        monetizationTypes = LiveDataRules.DISCOVER_MONETIZATION_ALL,
        withoutGenres = LiveDataRules.EXCLUDED_GENRES_NOW,
        releaseDateLte = todayStr,
        originCountry = region,
        page = 1,
      )
    }
    val olderTvDeferred = async {
      tmdbClient.discover(
        mediaType = "tv",
        region = region,
        language = language,
        providerIds = allIds,
        monetizationTypes = LiveDataRules.DISCOVER_MONETIZATION_ALL,
        withoutGenres = LiveDataRules.EXCLUDED_GENRES_NOW,
        releaseDateLte = todayStr,
        originCountry = region,
        page = 1,
      )
    }
    (olderMovieDeferred.await() + olderTvDeferred.await())
      .filter { !it.adult }
      .distinctBy { "${it.mediaType ?: "movie"}:${it.id}" }
      .filter { "${it.mediaType ?: "movie"}:${it.id}" !in alreadyWatchedKeys }
      .sortedByDescending { it.popularity }
  } else {
    emptyList()
  }

  val discovered = (recentDiscovered + olderDiscovered)
    .distinctBy { "${it.mediaType ?: "movie"}:${it.id}" }
    .sortedWith(
      compareByDescending<TmdbDiscoverItem> { isRecentReleaseItemImpl(it, todayDate, recentCutoffDate) }
        .thenByDescending { it.popularity },
    )
    .take(maxCandidates)
  if (discovered.isEmpty()) return@coroutineScope emptyList()

  val fetchedDetails = discovered.map { item ->
    async {
      val mt = item.mediaType ?: "movie"
      val detail = fetchOrGetDetail(
        mediaType = mt,
        tmdbId = item.id,
        language = language,
        logoLanguage = logoLanguage,
        originalLanguage = item.originalLanguage,
        summaryLanguage = summaryLanguage,
        titleTmdbLanguage = titleTmdbLanguage,
        region = region,
        detailCache = detailCache,
        newDetails = newDetails,
        semaphore = semaphore,
        tmdbEnabled = true,
      )
      item to detail
    }
  }.awaitAll()

  fetchedDetails.mapNotNull { (item, detail) ->
    if (detail == null || detail.adult) return@mapNotNull null
    if (detail.genres.any { it.id in LiveDataRules.EXCLUDED_GENRES_NOW }) return@mapNotNull null
    val releaseStr = detail.releaseDate ?: detail.firstAirDate ?: item.releaseDate ?: item.firstAirDate
    if (!releaseStr.isNullOrBlank() && releaseStr > todayStr) return@mapNotNull null
    if (!hasTextlessHorizontalBackdrop(detail)) return@mapNotNull null

    val dockProviders = resolveRegionDockProvidersForTrending(
      detail = detail,
      region = region,
      dockOrder = dockOrder,
      installedIds = installedIds,
      regionPriorities = regionPriorities,
    )
    val primaryProvider = dockProviders.firstOrNull() ?: return@mapNotNull null
    val mt = item.mediaType ?: "movie"
    val isRecent = isRecentReleaseStrImpl(releaseStr, todayDate, recentCutoffDate)
    PoolCandidate(
      key = "$mt:${item.id}",
      mediaType = mt,
      tmdbId = item.id,
      sourceAppId = primaryProvider,
      isNew = false,
      summary = item,
      isLocalOrigin = true,
      reason = LiveDataRules.REASON_LOCAL,
      availableAppIds = dockProviders,
      popularTier = if (isRecent) 1 else 2,
      isRecent = isRecent,
    )
  }
}

internal fun filterByMedianVote(items: List<TmdbDiscoverItem>): List<TmdbDiscoverItem> {
  if (items.size <= 3) return items
  val votes = items.map { it.voteCount }.sorted()
  val median = votes[votes.size / 2]
  val filtered = items.filter { it.voteCount >= median }
  return if (filtered.isNotEmpty()) filtered else items
}

internal fun toPoolCandidate(
  item: TmdbDiscoverItem,
  appId: String,
  isNew: Boolean,
  region: String,
  reasonOverride: String? = null,
  isLocalOverride: Boolean? = null,
  popularTier: Int = 2,
  isRecent: Boolean = false,
): PoolCandidate {
  val mt = item.mediaType ?: "movie"
  val isLocal = isLocalOverride ?: (
    region.equals("TR", ignoreCase = true) &&
      (region in item.originCountry || item.originalLanguage.equals("tr", ignoreCase = true))
    )
  return PoolCandidate(
    key = "$mt:${item.id}",
    mediaType = mt,
    tmdbId = item.id,
    sourceAppId = appId,
    isNew = isNew,
    summary = item,
    isLocalOrigin = isLocal,
    reason = reasonOverride ?: if (isNew) LiveDataRules.REASON_NEW else LiveDataRules.REASON_PICK,
    popularTier = popularTier,
    isRecent = isRecent,
  )
}

internal suspend fun LiveCatalogBuilder.confirmReturningTvSeasonsBase(
  rawPools: Map<String, RawPlatformPool>,
  alreadyWatchedKeys: Set<String>,
  todayDate: LocalDate,
  summaryTmdbLanguage: String,
  detailCache: Map<String, TmdbDetailResponse>,
  seasonConfirmDetails: MutableMap<String, TmdbDetailResponse>,
  semaphore: Semaphore,
  tmdbEnabled: Boolean,
) = coroutineScope {
  if (!tmdbEnabled) return@coroutineScope
  val seriesNeedingSeasonConfirm = rawPools.values
    .flatMap { pool ->
      pool.newItems
        .filter { !it.adult && (it.mediaType ?: "movie") == "tv" }
        .filter { LiveDataRules.EXCLUDED_GENRES_NEW.none { g -> g in it.genreIds } }
        .filter { "tv:${it.id}" !in alreadyWatchedKeys }
        .filter { !isDiscoverFirstAirRecentImpl(it.firstAirDate, todayDate) }
        .take(10)
    }
    .distinctBy { "tv:${it.id}" }

  seriesNeedingSeasonConfirm.map { item ->
    async {
      val key = "tv:${item.id}"
      if (seasonConfirmDetails.containsKey(key)) return@async
      val cached = synchronized(detailCache) { detailCache[key] }
      if (cached != null) {
        seasonConfirmDetails[key] = cached
      } else {
        semaphore.withPermit { tmdbClient.fetchBaseDetails("tv", item.id, summaryTmdbLanguage) }
          ?.let { seasonConfirmDetails[key] = it }
      }
    }
  }.awaitAll()
}

internal fun LiveCatalogBuilder.buildPlatformCandidatePools(
  activeEntriesById: Map<String, ProviderMapEntry>,
  rawPools: Map<String, RawPlatformPool>,
  alreadyWatchedKeys: Set<String>,
  userWatchedSeriesKeys: Set<String>,
  region: String,
  todayDate: LocalDate,
  detailCache: Map<String, TmdbDetailResponse>,
  seasonConfirmDetails: Map<String, TmdbDetailResponse>,
): MutableMap<String, PlatformCandidatePools> {
  val digitalNewMovieKeys = rawPools.values.flatMapTo(mutableSetOf()) { pool ->
    pool.digitalNewMovieIds.map { "movie:$it" }
  }
  val recentCutoffDate = todayDate.minusYears(LiveDataRules.POPULAR_RECENT_YEARS)
  val platformPools = linkedMapOf<String, PlatformCandidatePools>()
  rawPools.forEach { (appId, raw) ->
    val fallbackRegion = activeEntriesById[appId]?.fallbackRegion
    val confirmedNew = raw.newItems.mapNotNull { item ->
      if (item.adult) return@mapNotNull null
      if (LiveDataRules.EXCLUDED_GENRES_NEW.any { g -> g in item.genreIds }) return@mapNotNull null
      val mt = item.mediaType ?: "movie"
      val key = "$mt:${item.id}"
      if (key in alreadyWatchedKeys) return@mapNotNull null
      val confirmDetail = detailCache[key] ?: seasonConfirmDetails[key]
      val reason = if (confirmDetail != null) {
        resolveNewReasonForDetailImpl(
          detail = confirmDetail,
          mediaType = mt,
          region = region,
          todayDate = todayDate,
          fallbackRegion = fallbackRegion,
          fromDigitalDiscover = key in digitalNewMovieKeys,
          userWatchesSeries = key in userWatchedSeriesKeys,
        )
      } else {
        resolveNewReasonFromDiscoverImpl(
          item = item,
          mediaType = mt,
          todayDate = todayDate,
          fromDigitalDiscover = key in digitalNewMovieKeys,
        )
      } ?: return@mapNotNull null
      Triple(item, confirmDetail, reason)
    }
    val reasonAndDetailByKey = confirmedNew.associate { (item, detail, reason) ->
      "${item.mediaType ?: "movie"}:${item.id}" to (detail to reason)
    }
    val newFiltered = filterByMedianVote(
      confirmedNew.map { it.first }.distinctBy { "${it.mediaType ?: "movie"}:${it.id}" },
    )
    val confirmedNewKeys = newFiltered.mapTo(mutableSetOf()) { "${it.mediaType ?: "movie"}:${it.id}" }

    val popularBase = raw.popularItems
      .filter { !it.adult }
      .distinctBy { "${it.mediaType ?: "movie"}:${it.id}" }
      .filter { "${it.mediaType ?: "movie"}:${it.id}" !in alreadyWatchedKeys }
      .filter { "${it.mediaType ?: "movie"}:${it.id}" !in confirmedNewKeys }

    // §11.3 Popular tiers: (0) own productions <= 3y, (1) other <= 3y, (2) older.
    // Median vote filter runs per tier so older blockbusters don't evict recent originals.
    val byTier = popularBase.groupBy { item ->
      val mt = item.mediaType ?: "movie"
      val key = "$mt:${item.id}"
      val isOwn = key in raw.ownProductionKeys ||
        (activeEntriesById[appId]?.let { entry ->
          (detailCache[key] ?: seasonConfirmDetails[key])?.let { isOwnProductionDetailImpl(it, entry) }
        } == true)
      val isRecent = isRecentReleaseItemImpl(item, todayDate, recentCutoffDate)
      when {
        isOwn && isRecent -> 0
        isRecent -> 1
        else -> 2
      }
    }
    val popularCandidates = listOf(0, 1, 2).flatMap { tier ->
      filterByMedianVote(byTier[tier].orEmpty())
        .sortedByDescending { it.popularity }
        .map { item ->
          toPoolCandidate(
            item = item,
            appId = appId,
            isNew = false,
            region = region,
            popularTier = tier,
            isRecent = tier < 2,
          )
        }
    }

    platformPools[appId] = PlatformCandidatePools(
      newItems = newFiltered.map { item ->
        val key = "${item.mediaType ?: "movie"}:${item.id}"
        val (detail, reason) = reasonAndDetailByKey[key]!!
        toPoolCandidate(
          item = item,
          appId = appId,
          isNew = true,
          region = region,
          reasonOverride = reason,
          isLocalOverride = detail?.let { isLocalOriginDetail(it, region) },
          popularTier = 0,
          isRecent = true,
        )
      },
      popularItems = popularCandidates,
    )
  }
  return platformPools
}

internal suspend fun LiveCatalogBuilder.resolveTrendingCandidates(
  items: List<TmdbDiscoverItem>,
  region: String,
  language: String,
  logoLanguage: String,
  summaryLanguage: String,
  titleTmdbLanguage: String? = null,
  todayStr: String,
  dockOrder: List<String>,
  installedIds: Set<String>,
  regionPriorities: Map<Int, Int>,
  detailCache: MutableMap<String, TmdbDetailResponse>,
  newDetails: MutableMap<String, TmdbDetailResponse>,
  seenHistory: SeenHistoryStore,
  todayEpochDay: Long,
  semaphore: Semaphore,
  tmdbEnabled: Boolean,
): List<PoolCandidate> = coroutineScope {
  if (!tmdbEnabled || items.isEmpty()) return@coroutineScope emptyList()

  val eligibleItems = items.filter { item ->
    val mt = item.mediaType ?: return@filter false
    val key = "$mt:${item.id}"
    !historyStore.isBlockedByConsecutiveCap(seenHistory, key, todayEpochDay)
  }
  if (eligibleItems.isEmpty()) return@coroutineScope emptyList()

  val fetchedDetails = eligibleItems.map { item ->
    async {
      val mt = item.mediaType ?: return@async item to null
      val detail = fetchOrGetDetail(
        mediaType = mt,
        tmdbId = item.id,
        language = language,
        logoLanguage = logoLanguage,
        originalLanguage = item.originalLanguage,
        summaryLanguage = summaryLanguage,
        titleTmdbLanguage = titleTmdbLanguage,
        region = region,
        detailCache = detailCache,
        newDetails = newDetails,
        semaphore = semaphore,
        tmdbEnabled = tmdbEnabled,
      )
      item to detail
    }
  }.awaitAll()

  fetchedDetails.mapNotNull { (item, detail) ->
    if (detail == null || detail.adult) return@mapNotNull null
    if (detail.genres.any { it.id in LiveDataRules.EXCLUDED_GENRES_NOW }) return@mapNotNull null
    val releaseStr = detail.releaseDate ?: detail.firstAirDate
    if (!releaseStr.isNullOrBlank() && releaseStr > todayStr) return@mapNotNull null
    if (!hasTextlessHorizontalBackdrop(detail)) return@mapNotNull null

    val title = (detail.title ?: detail.name ?: item.title ?: item.name).orEmpty().trim()
    if (title.isBlank()) return@mapNotNull null

    val dockProviders = resolveRegionDockProvidersForTrending(
      detail = detail,
      region = region,
      dockOrder = dockOrder,
      installedIds = installedIds,
      regionPriorities = regionPriorities,
    )
    val primaryProvider = dockProviders.firstOrNull() ?: return@mapNotNull null

    val mt = item.mediaType ?: "movie"
    val todayDate = parseIsoLocalDateImpl(todayStr)
    val recentCutoff = todayDate?.minusYears(LiveDataRules.POPULAR_RECENT_YEARS)
    val isRecent = todayDate != null && recentCutoff != null && isRecentReleaseStrImpl(releaseStr, todayDate, recentCutoff)
    PoolCandidate(
      key = "$mt:${item.id}",
      mediaType = mt,
      tmdbId = item.id,
      sourceAppId = primaryProvider,
      isNew = false,
      summary = item,
      isLocalOrigin = isLocalOriginDetail(detail, region),
      reason = LiveDataRules.REASON_TRENDING,
      popularTier = if (isRecent) 1 else 2,
      isRecent = isRecent,
    )
  }
}

internal fun parseIsoLocalDateImpl(raw: String?): LocalDate? {
  val prefix = raw?.trim()?.take(10) ?: return null
  if (prefix.length < 10) return null
  return runCatching { LocalDate.parse(prefix) }.getOrNull()
}

internal fun isDiscoverFirstAirRecentImpl(firstAirDate: String?, todayDate: LocalDate): Boolean {
  val date = parseIsoLocalDateImpl(firstAirDate) ?: return false
  if (date.isAfter(todayDate)) return false
  return ChronoUnit.DAYS.between(date, todayDate) <= LiveDataRules.NEW_SERIES_WINDOW_DAYS
}

internal fun resolveNewReasonFromDiscoverImpl(
  item: TmdbDiscoverItem,
  mediaType: String,
  todayDate: LocalDate,
  fromDigitalDiscover: Boolean = false,
): String? {
  if (item.adult) return null
  if (LiveDataRules.EXCLUDED_GENRES_NEW.any { it in item.genreIds }) return null
  if (mediaType == "tv") {
    return if (isDiscoverFirstAirRecentImpl(item.firstAirDate, todayDate)) {
      LiveDataRules.REASON_NEW
    } else {
      null
    }
  }
  if (fromDigitalDiscover) return LiveDataRules.REASON_NEW
  val primaryDate = parseIsoLocalDateImpl(item.releaseDate) ?: return null
  if (primaryDate.isAfter(todayDate)) return null
  val primaryAgeDays = ChronoUnit.DAYS.between(primaryDate, todayDate)
  return if (primaryAgeDays <= LiveDataRules.NEW_MOVIE_PRIMARY_WINDOW_DAYS) {
    LiveDataRules.REASON_NEW
  } else {
    null
  }
}

internal fun resolveNewReasonForDetailImpl(
  detail: TmdbDetailResponse,
  mediaType: String,
  region: String,
  todayDate: LocalDate,
  fallbackRegion: String? = null,
  fromDigitalDiscover: Boolean = false,
  userWatchesSeries: Boolean = false,
): String? {
  if (detail.adult) return null
  if (detail.genres.any { it.id in LiveDataRules.EXCLUDED_GENRES_NEW }) return null

  if (mediaType == "tv") {
    val firstAir = parseIsoLocalDateImpl(detail.firstAirDate)
    if (firstAir != null && !firstAir.isAfter(todayDate)) {
      val ageDays = ChronoUnit.DAYS.between(firstAir, todayDate)
      if (ageDays <= LiveDataRules.NEW_SERIES_WINDOW_DAYS) {
        return LiveDataRules.REASON_NEW
      }
    }
    // §11.3 New-season gating: only if user watches the series OR total seasons <= 3
    val regularSeasons = detail.seasons.filter { it.seasonNumber > 0 }
    val totalSeasonCount = max(detail.numberOfSeasons ?: 0, regularSeasons.size)
    if (!userWatchesSeries && totalSeasonCount > LiveDataRules.NEW_SEASON_MAX_UNWATCHED_SEASONS) {
      return null
    }
    val latestSeasonDate = regularSeasons
      .asSequence()
      .mapNotNull { season ->
        val air = parseIsoLocalDateImpl(season.airDate) ?: return@mapNotNull null
        if (air.isAfter(todayDate)) return@mapNotNull null
        season.seasonNumber to air
      }
      .maxByOrNull { it.first }
      ?.second
    if (latestSeasonDate != null) {
      val seasonAgeDays = ChronoUnit.DAYS.between(latestSeasonDate, todayDate)
      if (seasonAgeDays <= LiveDataRules.NEW_SERIES_WINDOW_DAYS) {
        return LiveDataRules.REASON_NEW_SEASON
      }
    }
    return null
  }

  if (fromDigitalDiscover) {
    return LiveDataRules.REASON_NEW
  }

  val releaseResults = detail.releaseDates?.results.orEmpty()
  val regionBlock = releaseResults.firstOrNull { it.iso31661.equals(region, ignoreCase = true) }
    ?: if (!fallbackRegion.isNullOrBlank() &&
      detail.watchProviders?.results?.get(region) == null &&
      detail.watchProviders?.results?.get(fallbackRegion) != null
    ) {
      releaseResults.firstOrNull { it.iso31661.equals(fallbackRegion, ignoreCase = true) }
    } else {
      null
    }
  val digitalReleaseDate = regionBlock?.releaseDates.orEmpty()
    .asSequence()
    .filter { it.type == 4 }
    .mapNotNull { parseIsoLocalDateImpl(it.releaseDate) }
    .filter { !it.isAfter(todayDate) }
    .minOrNull()

  if (digitalReleaseDate != null) {
    val digitalAgeDays = ChronoUnit.DAYS.between(digitalReleaseDate, todayDate)
    return if (digitalAgeDays <= LiveDataRules.NEW_MOVIE_DIGITAL_WINDOW_DAYS) {
      LiveDataRules.REASON_NEW
    } else {
      null
    }
  }

  val primaryDate = parseIsoLocalDateImpl(detail.releaseDate) ?: return null
  if (primaryDate.isAfter(todayDate)) return null
  val primaryAgeDays = ChronoUnit.DAYS.between(primaryDate, todayDate)
  return if (primaryAgeDays <= LiveDataRules.NEW_MOVIE_PRIMARY_WINDOW_DAYS) {
    LiveDataRules.REASON_NEW
  } else {
    null
  }
}

internal fun isRecentReleaseStrImpl(
  dateStr: String?,
  todayDate: LocalDate,
  cutoffDate: LocalDate = todayDate.minusYears(LiveDataRules.POPULAR_RECENT_YEARS),
): Boolean {
  val parsed = parseIsoLocalDateImpl(dateStr) ?: return false
  return !parsed.isBefore(cutoffDate) && !parsed.isAfter(todayDate)
}

internal fun isRecentReleaseItemImpl(
  item: TmdbDiscoverItem,
  todayDate: LocalDate,
  cutoffDate: LocalDate = todayDate.minusYears(LiveDataRules.POPULAR_RECENT_YEARS),
): Boolean = isRecentReleaseStrImpl(item.releaseDate ?: item.firstAirDate, todayDate, cutoffDate)

internal fun isOwnProductionDetailImpl(
  detail: TmdbDetailResponse,
  entry: ProviderMapEntry,
): Boolean {
  val netIds = entry.ownNetworkIds
  val compIds = entry.ownCompanyIds
  if (netIds.isEmpty() && compIds.isEmpty()) return false
  return (netIds.isNotEmpty() && detail.networks.any { it.id in netIds }) ||
    (compIds.isNotEmpty() && detail.productionCompanies.any { it.id in compIds })
}
