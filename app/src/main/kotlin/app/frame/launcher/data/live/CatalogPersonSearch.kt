package app.frame.launcher.data.live

import android.util.Log
import app.frame.launcher.data.SetupLanguageChoices
import app.frame.launcher.data.model.MediaItem
import app.frame.launcher.data.tmdb.TmdbDetailResponse
import app.frame.launcher.data.tmdb.TmdbDiscoverItem
import app.frame.launcher.data.tmdb.TmdbPersonCombinedCreditsResponse
import app.frame.launcher.domain.rules.LiveDataRules
import app.frame.launcher.domain.rules.isLatinScriptLanguage
import app.frame.launcher.domain.rules.isLatinScriptTitle
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.max

data class PersonSearchProgress(
  val items: List<MediaItem>,
  val notInAppsIds: Set<String>,
  val isLoading: Boolean,
  val hasMoreMoviePages: Boolean = false,
  val nextMoviePage: Int = 2,
  val totalMoviePages: Int = 1,
  val fromCache: Boolean = false,
  val isFinal: Boolean = false,
)

internal data class PersonTvCandidate(
  val item: TmdbDiscoverItem,
  val isDirectorOrCreator: Boolean,
)

internal data class PersonSortableEntry(
  val mediaItem: MediaItem,
  val notInApps: Boolean,
  val isDirectorOrCreator: Boolean,
  val popularity: Double,
  val stableOrder: Int = 0,
)

internal fun LiveCatalogBuilder.streamPersonDockTitlesImpl(
  personId: Int,
  installedPackages: Set<String>,
  dockAppOrder: List<String>,
  choices: SetupLanguageChoices,
  regionPriorities: Map<Int, Int>,
  preferDirectorFirst: Boolean = false,
  nowMs: Long = System.currentTimeMillis(),
  searchLogger: (String) -> Unit = { msg -> runCatching { Log.i(LiveDataRules.LOG_TAG_SEARCH, msg) } },
): Flow<PersonSearchProgress> = channelFlow {
  val flowStartNs = System.nanoTime()
  fun elapsedMs(sinceNs: Long = flowStartNs): Long = ((System.nanoTime() - sinceNs) / 1_000_000L).coerceAtLeast(0L)

  if (!tmdbClient.isConfigured || personId <= 0 || dockAppOrder.isEmpty()) {
    send(PersonSearchProgress(items = emptyList(), notInAppsIds = emptySet(), isLoading = false, isFinal = true))
    return@channelFlow
  }

  val locale = tmdbClient.systemLocale()
  val region = tmdbClient.systemRegion(locale)
  val language = resolveSummaryTmdbLanguage(choices)
  val detailSig = detailLanguageSignatureImpl(choices)
  val todayEpochDay = historyStore.epochDayFor(nowMs)
  val cacheKey = buildPersonCacheKey(personId, region, dockAppOrder, detailSig, preferDirectorFirst)
  val installedIds = providerMapRepository.entries
    .filter { it.packageNameForRegion(region) in installedPackages }
    .mapTo(mutableSetOf()) { it.id }

  // Check only already-loaded in-memory detail cache; never touch detail_cache.json on disk before first emission.
  val memDetailCache = historyStore.peekDetailCacheInMemory(nowMs, requiredLanguageTag = detailSig)

  val cacheCheckStartNs = System.nanoTime()
  val cached = historyStore.loadPersonSearchCache(cacheKey, todayEpochDay)
  searchLogger("stage=person_cache_check elapsedMs=${elapsedMs(cacheCheckStartNs)} totalMs=${elapsedMs()} hit=${cached != null} personId=$personId")
  if (cached != null) {
    val restoredItems = mutableListOf<MediaItem>()
    val restoredNotInApps = mutableSetOf<String>()
    cached.items.forEach { entry ->
      val key = "${entry.mediaType}:${entry.tmdbId}"
      val detail = memDetailCache?.get(key)
      val item = if (detail != null) {
        val providers = resolveProvidersForWatchSection(
          watchProviders = detail.watchProviders,
          region = region,
          dockOrder = dockAppOrder,
          installedIds = installedIds,
          regionPriorities = regionPriorities,
          excludeAggregators = true,
        ).ifEmpty { entry.matchedAppIds }
        materializePersonDetailItem(
          mediaType = entry.mediaType,
          tmdbId = entry.tmdbId,
          detail = detail,
          providers = providers,
          logoPath = entry.logoPath,
          fallbackTitle = entry.title,
          region = region,
          language = language,
          choices = choices,
          installedPackages = installedPackages,
          dockOrder = dockAppOrder,
          regionPriorities = regionPriorities,
        )
      } else {
        MediaItem(
          id = "${entry.mediaType}_${entry.tmdbId}",
          title = entry.title,
          englishTitle = entry.englishTitle,
          originalTitle = entry.originalTitle,
          kind = if (entry.mediaType == "tv") LiveDataRules.KIND_SERIES else LiveDataRules.KIND_MOVIE,
          year = entry.year,
          genre = genreTable.resolveGenreString(entry.genreIds, entry.mediaType, choices.uiLanguage),
          genreIds = entry.genreIds,
          dur = "",
          backdropPath = entry.backdropPath,
          line = entry.overview,
          logoPath = entry.logoPath,
          link = "https://www.themoviedb.org/${entry.mediaType}/${entry.tmdbId}",
          primaryAppId = entry.matchedAppIds.firstOrNull(),
          alsoAppIds = entry.matchedAppIds,
          tmdbMatched = true,
          tmdbId = entry.tmdbId,
          mediaType = entry.mediaType,
          homeReason = LiveDataRules.REASON_PICK,
          trailerKey = null,
          isLocalOrigin = false,
          titleLanguageTag = entry.titleLanguageTag,
          originalTitleLanguageTag = entry.originalLanguage,
          lineLanguageTag = language,
          originalLanguage = entry.originalLanguage,
        )
      }
      if (item != null) {
        restoredItems += item
        val notInApps = if (detail != null && item.alsoAppIds.isNotEmpty()) {
          item.alsoAppIds.none { it in installedIds }
        } else {
          entry.notInApps
        }
        if (notInApps) restoredNotInApps += item.id
      }
    }
    send(
      PersonSearchProgress(
        items = restoredItems,
        notInAppsIds = restoredNotInApps,
        isLoading = false,
        hasMoreMoviePages = cached.nextMoviePage <= cached.totalMoviePages,
        nextMoviePage = cached.nextMoviePage,
        totalMoviePages = cached.totalMoviePages,
        fromCache = true,
        isFinal = true,
      ),
    )
    searchLogger("stage=first_emission elapsedMs=${elapsedMs()} count=${restoredItems.size} source=person_cache personId=$personId")
    return@channelFlow
  }

  val dockEntries = dockAppOrder.mapNotNull { providerMapRepository.byId[it] }
    .filter { !it.aggregator && it.tmdbProviderIds.isNotEmpty() }
  val dockProviderIds = dockEntries.flatMap { it.tmdbProviderIds }.distinct()
  val fallbackGroups = dockEntries
    .filter { !it.fallbackRegion.isNullOrBlank() && !it.fallbackRegion.equals(region, ignoreCase = true) }
    .groupBy { it.fallbackRegion!! }

  val stateMutex = Mutex()
  val entriesByKey = linkedMapOf<String, PersonSortableEntry>()
  val directorKeys = mutableSetOf<String>()
  var nextMoviePage = 2
  var totalMoviePages = 1
  var stableSeq = 0
  var anyNetworkSuccess = false
  var firstEmissionLogged = false
  val criticalGate = CompletableDeferred<Unit>()
  val providerSemaphore = Semaphore(LiveDataRules.PERSON_TV_PROVIDER_CONCURRENCY)

  fun buildProgressSnapshot(isFinal: Boolean): PersonSearchProgress {
    val sorted = sortPersonEntriesImpl(entriesByKey.values.toList(), preferDirectorFirst)
    val items = sorted.map { it.mediaItem }
    val notInApps = sorted.filter { it.notInApps }.mapTo(mutableSetOf()) { it.mediaItem.id }
    return PersonSearchProgress(
      items = items,
      notInAppsIds = notInApps,
      isLoading = !isFinal,
      hasMoreMoviePages = nextMoviePage <= totalMoviePages,
      nextMoviePage = nextMoviePage,
      totalMoviePages = totalMoviePages,
      fromCache = false,
      isFinal = isFinal,
    )
  }

  suspend fun emitSnapshot(snap: PersonSearchProgress, source: String) {
    send(snap)
    if (!firstEmissionLogged && snap.items.isNotEmpty()) {
      firstEmissionLogged = true
      searchLogger("stage=first_emission elapsedMs=${elapsedMs()} count=${snap.items.size} source=$source personId=$personId")
      criticalGate.complete(Unit)
    }
  }

  fun buildEntryFromDiscover(
    disc: TmdbDiscoverItem,
    mediaType: String,
    matchedProviders: List<String>,
    notInAppsDefault: Boolean,
    isDirector: Boolean,
    seq: Int,
  ): PersonSortableEntry? {
    val key = "$mediaType:${disc.id}"
    val detail = memDetailCache?.get(key)
    if (detail != null) {
      if (detail.adult) return null
      val providers = resolveProvidersForWatchSection(
        watchProviders = detail.watchProviders,
        region = region,
        dockOrder = dockAppOrder,
        installedIds = installedIds,
        regionPriorities = regionPriorities,
        excludeAggregators = true,
      ).ifEmpty { matchedProviders }
      val cachedLogoPath = clearLogoManager?.let { mgr ->
        pickLogoCandidatesImpl(
          detail = detail,
          logoLanguage = choices.logoLanguage,
          uiLanguage = choices.uiLanguage,
        ).firstOrNull { path -> mgr.getCached(path) != null }
      }
      val mat = materializePersonDetailItem(
        mediaType = mediaType,
        tmdbId = disc.id,
        detail = detail,
        providers = providers,
        logoPath = cachedLogoPath,
        fallbackTitle = (disc.title ?: disc.name).orEmpty(),
        region = region,
        language = language,
        choices = choices,
        installedPackages = installedPackages,
        dockOrder = dockAppOrder,
        regionPriorities = regionPriorities,
      ) ?: return null
      val notInApps = if (providers.isNotEmpty()) providers.none { it in installedIds } else notInAppsDefault
      return PersonSortableEntry(
        mediaItem = mat,
        notInApps = notInApps,
        isDirectorOrCreator = isDirector,
        popularity = max(disc.popularity, detail.popularity),
        stableOrder = seq,
      )
    }
    val lightweight = buildLightweightPersonMediaItem(
      disc = disc,
      mediaType = mediaType,
      language = language,
      choices = choices,
      matchedProviders = matchedProviders,
    ) ?: return null
    return PersonSortableEntry(
      mediaItem = lightweight,
      notInApps = notInAppsDefault,
      isDirectorOrCreator = isDirector,
      popularity = disc.popularity,
      stableOrder = seq,
    )
  }

  suspend fun resolveMovieProvidersInParallel(
    movies: List<TmdbDiscoverItem>,
    fallbackProviders: List<String>,
    stageLabel: String,
  ) = coroutineScope {
    if (movies.isEmpty()) return@coroutineScope
    val provStartNs = System.nanoTime()
    val matchedCount = AtomicInteger(0)
    movies.forEach { disc ->
      launch {
        val key = "movie:${disc.id}"
        val cachedWatch = memDetailCache?.get(key)?.watchProviders
        val watchSection = cachedWatch
          ?: providerSemaphore.withPermit { tmdbClient.fetchMovieWatchProviders(disc.id) }
          ?: return@launch
        val providers = resolveProvidersForWatchSection(
          watchProviders = watchSection,
          region = region,
          dockOrder = dockAppOrder,
          installedIds = installedIds,
          regionPriorities = regionPriorities,
          excludeAggregators = true,
        ).ifEmpty { fallbackProviders }
        if (providers.isEmpty()) return@launch
        matchedCount.incrementAndGet()
        val notInApps = providers.none { it in installedIds }
        val snap = stateMutex.withLock {
          val cur = entriesByKey[key] ?: return@withLock null
          if (cur.mediaItem.alsoAppIds == providers && cur.notInApps == notInApps) {
            return@withLock null
          }
          val updatedItem = cur.mediaItem.copy(
            primaryAppId = providers.firstOrNull(),
            alsoAppIds = providers,
          )
          entriesByKey[key] = cur.copy(mediaItem = updatedItem, notInApps = notInApps)
          buildProgressSnapshot(isFinal = false)
        }
        if (snap != null) emitSnapshot(snap, stageLabel)
      }
    }
    searchLogger(
      "stage=provider_checks mediaType=movie source=$stageLabel elapsedMs=${elapsedMs(provStartNs)} " +
        "totalMs=${elapsedMs()} checked=${movies.size} matched=${matchedCount.get()} personId=$personId",
    )
  }

  coroutineScope {
    // Lazily warm detail_cache.json off the critical path AFTER first emission or requests settle.
    if (memDetailCache == null) {
      launch(Dispatchers.IO) {
        criticalGate.await()
        val diskStartNs = System.nanoTime()
        val loaded = historyStore.loadDetailCache(nowMs, requiredLanguageTag = detailSig)
        searchLogger(
          "stage=detail_cache_load elapsedMs=${elapsedMs(diskStartNs)} totalMs=${elapsedMs()} " +
            "entries=${loaded.size} personId=$personId",
        )
      }
    }

    // 1. Primary films request in one discover/movie call -> emit immediately, then resolve providers (6)
    val primaryDiscoverJob = if (dockProviderIds.isNotEmpty()) {
      launch {
        val discStartNs = System.nanoTime()
        val discoverResp = tmdbClient.discoverMoviesForPerson(
          personId = personId,
          region = region,
          language = language,
          providerIds = dockProviderIds,
          page = 1,
        )
        searchLogger(
          "stage=discover_primary elapsedMs=${elapsedMs(discStartNs)} totalMs=${elapsedMs()} " +
            "count=${discoverResp?.results?.size ?: 0} personId=$personId",
        )
        if (discoverResp != null) {
          val newlyAdded = mutableListOf<TmdbDiscoverItem>()
          val snap = stateMutex.withLock {
            anyNetworkSuccess = true
            totalMoviePages = discoverResp.totalPages.coerceAtLeast(1)
            nextMoviePage = 2
            val hasAnyInstalledDock = dockEntries.any { it.id in installedIds }
            discoverResp.results.forEach { disc ->
              val key = "movie:${disc.id}"
              if (!entriesByKey.containsKey(key)) {
                val built = buildEntryFromDiscover(
                  disc = disc,
                  mediaType = "movie",
                  matchedProviders = emptyList(),
                  notInAppsDefault = !hasAnyInstalledDock,
                  isDirector = key in directorKeys,
                  seq = stableSeq++,
                )
                if (built != null) {
                  entriesByKey[key] = built
                  newlyAdded += disc
                }
              }
            }
            if (newlyAdded.isNotEmpty()) buildProgressSnapshot(isFinal = false) else null
          }
          if (snap != null) emitSnapshot(snap, "discover_primary")
          if (newlyAdded.isNotEmpty()) {
            resolveMovieProvidersInParallel(
              movies = newlyAdded,
              fallbackProviders = emptyList(),
              stageLabel = "movie_providers_primary",
            )
          }
        }
      }
    } else {
      null
    }

    // 1b. Optional fallbackRegion films (e.g. Apple TV+ 350 -> US) in parallel
    val fallbackJobs = fallbackGroups.map { (fbRegion, fbEntries) ->
      val fbProviderIds = fbEntries.flatMap { it.tmdbProviderIds }.distinct()
      if (fbProviderIds.isEmpty()) return@map null
      launch {
        val fbStartNs = System.nanoTime()
        val fbResp = tmdbClient.discoverMoviesForPerson(
          personId = personId,
          region = fbRegion,
          language = language,
          providerIds = fbProviderIds,
          page = 1,
        )
        searchLogger(
          "stage=discover_fallback region=$fbRegion elapsedMs=${elapsedMs(fbStartNs)} " +
            "totalMs=${elapsedMs()} count=${fbResp?.results?.size ?: 0} personId=$personId",
        )
        if (fbResp != null) {
          val fbAppIds = rankDockProviders(
            fbEntries.map { it.id },
            dockAppOrder,
            installedIds,
            regionPriorities,
          )
          val fbNotInApps = fbAppIds.none { it in installedIds }
          val newlyAdded = mutableListOf<TmdbDiscoverItem>()
          val snap = stateMutex.withLock {
            anyNetworkSuccess = true
            fbResp.results.forEach { disc ->
              val key = "movie:${disc.id}"
              if (!entriesByKey.containsKey(key)) {
                val built = buildEntryFromDiscover(
                  disc = disc,
                  mediaType = "movie",
                  matchedProviders = fbAppIds,
                  notInAppsDefault = fbNotInApps,
                  isDirector = key in directorKeys,
                  seq = stableSeq++,
                )
                if (built != null) {
                  entriesByKey[key] = built
                  newlyAdded += disc
                }
              }
            }
            if (newlyAdded.isNotEmpty()) buildProgressSnapshot(isFinal = false) else null
          }
          if (snap != null) emitSnapshot(snap, "discover_fallback_$fbRegion")
          if (newlyAdded.isNotEmpty()) {
            resolveMovieProvidersInParallel(
              movies = newlyAdded,
              fallbackProviders = fbAppIds,
              stageLabel = "movie_providers_$fbRegion",
            )
          }
        }
      }
    }

    // 2. Combined credits -> director/creator tags + filtered top-20 TV series -> light watch/providers (concurrency 6)
    val creditsJob = launch {
      val creditsStartNs = System.nanoTime()
      val creditsResp = tmdbClient.fetchPersonCombinedCredits(personId, language)
      if (creditsResp == null) {
        searchLogger("stage=credits_fetch elapsedMs=${elapsedMs(creditsStartNs)} totalMs=${elapsedMs()} failed=true personId=$personId")
        return@launch
      }
      val dirKeys = extractDirectorOrCreatorKeysImpl(creditsResp)
      val tvCandidates = filterPersonTvCreditsImpl(creditsResp, LiveDataRules.PERSON_TV_CANDIDATE_CAP)
      searchLogger(
        "stage=credits_fetch elapsedMs=${elapsedMs(creditsStartNs)} totalMs=${elapsedMs()} " +
          "cast=${creditsResp.cast.size} crew=${creditsResp.crew.size} tvCandidates=${tvCandidates.size} personId=$personId",
      )

      val updatedSnapshot = stateMutex.withLock {
        anyNetworkSuccess = true
        directorKeys.addAll(dirKeys)
        var reordered = false
        entriesByKey.forEach { (k, existing) ->
          if (k in directorKeys && !existing.isDirectorOrCreator) {
            entriesByKey[k] = existing.copy(isDirectorOrCreator = true)
            reordered = true
          }
        }
        if (reordered && preferDirectorFirst && entriesByKey.isNotEmpty()) {
          buildProgressSnapshot(isFinal = false)
        } else {
          null
        }
      }
      if (updatedSnapshot != null) emitSnapshot(updatedSnapshot, "credits_reorder")

      val tvProvStartNs = System.nanoTime()
      val tvMatchedCount = AtomicInteger(0)
      coroutineScope {
        tvCandidates.forEach { cand ->
          launch {
            val tvId = cand.item.id
            val key = "tv:$tvId"
            val cachedDetail = memDetailCache?.get(key)
            val watchSection = cachedDetail?.watchProviders
              ?: providerSemaphore.withPermit { tmdbClient.fetchTvWatchProviders(tvId) }
              ?: return@launch
            val providers = resolveProvidersForWatchSection(
              watchProviders = watchSection,
              region = region,
              dockOrder = dockAppOrder,
              installedIds = installedIds,
              regionPriorities = regionPriorities,
              excludeAggregators = true,
            )
            if (providers.isEmpty()) return@launch
            tvMatchedCount.incrementAndGet()
            val notInApps = providers.none { it in installedIds }
            val isDir = cand.isDirectorOrCreator || key in dirKeys
            val snap = stateMutex.withLock {
              if (entriesByKey.containsKey(key)) return@withLock null
              val built = buildEntryFromDiscover(
                disc = cand.item,
                mediaType = "tv",
                matchedProviders = providers,
                notInAppsDefault = notInApps,
                isDirector = isDir,
                seq = stableSeq++,
              ) ?: return@withLock null
              entriesByKey[key] = built
              buildProgressSnapshot(isFinal = false)
            }
            if (snap != null) emitSnapshot(snap, "tv_providers")
          }
        }
      }
      searchLogger(
        "stage=provider_checks mediaType=tv elapsedMs=${elapsedMs(tvProvStartNs)} totalMs=${elapsedMs()} " +
          "checked=${tvCandidates.size} matched=${tvMatchedCount.get()} personId=$personId",
      )
    }

    // Ensure criticalGate always completes even if all requests return 0 items so lazy loader doesn't hang.
    primaryDiscoverJob?.join()
    fallbackJobs.forEach { it?.join() }
    creditsJob.join()
    criticalGate.complete(Unit)
  }

  val finalSorted = sortPersonEntriesImpl(entriesByKey.values.toList(), preferDirectorFirst)
  if (anyNetworkSuccess) {
    val cachedEntries = finalSorted.mapNotNull { entry ->
      val item = entry.mediaItem
      val mt = item.mediaType ?: return@mapNotNull null
      val tmdbId = item.tmdbId ?: return@mapNotNull null
      CachedPersonSearchItem(
        mediaType = mt,
        tmdbId = tmdbId,
        title = item.title,
        englishTitle = item.englishTitle,
        originalTitle = item.originalTitle,
        originalLanguage = item.originalLanguage,
        backdropPath = item.backdropPath,
        overview = item.line,
        year = item.year,
        matchedAppIds = item.alsoAppIds,
        notInApps = entry.notInApps,
        popularity = entry.popularity,
        isDirectorOrCreator = entry.isDirectorOrCreator,
        titleLanguageTag = item.titleLanguageTag,
        logoPath = item.logoPath,
        genreIds = item.genreIds,
      )
    }
    historyStore.savePersonSearchCache(
      cacheKey = cacheKey,
      result = CachedPersonSearchResult(
        epochDay = todayEpochDay,
        items = cachedEntries,
        nextMoviePage = nextMoviePage,
        totalMoviePages = totalMoviePages,
      ),
    )
  }

  val finalSnap = PersonSearchProgress(
    items = finalSorted.map { it.mediaItem },
    notInAppsIds = finalSorted.filter { it.notInApps }.mapTo(mutableSetOf()) { it.mediaItem.id },
    isLoading = false,
    hasMoreMoviePages = nextMoviePage <= totalMoviePages,
    nextMoviePage = nextMoviePage,
    totalMoviePages = totalMoviePages,
    fromCache = false,
    isFinal = true,
  )
  send(finalSnap)
  searchLogger("stage=complete elapsedMs=${elapsedMs()} count=${finalSnap.items.size} personId=$personId")
}

internal suspend fun LiveCatalogBuilder.loadMorePersonMoviesImpl(
  personId: Int,
  page: Int,
  installedPackages: Set<String>,
  dockAppOrder: List<String>,
  choices: SetupLanguageChoices,
  regionPriorities: Map<Int, Int>,
  nowMs: Long = System.currentTimeMillis(),
): Triple<List<MediaItem>, Set<String>, Int> {
  if (!tmdbClient.isConfigured || personId <= 0 || dockAppOrder.isEmpty() || page < 2) {
    return Triple(emptyList(), emptySet(), page)
  }
  val locale = tmdbClient.systemLocale()
  val region = tmdbClient.systemRegion(locale)
  val language = resolveSummaryTmdbLanguage(choices)
  val detailSig = detailLanguageSignatureImpl(choices)
  val dockEntries = dockAppOrder.mapNotNull { providerMapRepository.byId[it] }
    .filter { !it.aggregator && it.tmdbProviderIds.isNotEmpty() }
  val dockProviderIds = dockEntries.flatMap { it.tmdbProviderIds }.distinct()
  if (dockProviderIds.isEmpty()) return Triple(emptyList(), emptySet(), page)

  val resp = tmdbClient.discoverMoviesForPerson(
    personId = personId,
    region = region,
    language = language,
    providerIds = dockProviderIds,
    page = page,
  ) ?: return Triple(emptyList(), emptySet(), page)

  val detailCache = historyStore.loadDetailCache(nowMs, requiredLanguageTag = detailSig)
  val installedIds = providerMapRepository.entries
    .filter { it.packageNameForRegion(region) in installedPackages }
    .mapTo(mutableSetOf()) { it.id }
  val hasAnyInstalledDock = dockEntries.any { it.id in installedIds }
  val items = mutableListOf<MediaItem>()
  val notInApps = mutableSetOf<String>()

  resp.results.forEach { disc ->
    val key = "movie:${disc.id}"
    val detail = detailCache[key]
    if (detail != null) {
      if (detail.adult) return@forEach
      val providers = resolveProvidersForWatchSection(
        watchProviders = detail.watchProviders,
        region = region,
        dockOrder = dockAppOrder,
        installedIds = installedIds,
        regionPriorities = regionPriorities,
        excludeAggregators = true,
      )
      val cachedLogoPath = clearLogoManager?.let { mgr ->
        pickLogoCandidatesImpl(
          detail = detail,
          logoLanguage = choices.logoLanguage,
          uiLanguage = choices.uiLanguage,
        ).firstOrNull { path -> mgr.getCached(path) != null }
      }
      val mat = materializePersonDetailItem(
        mediaType = "movie",
        tmdbId = disc.id,
        detail = detail,
        providers = providers,
        logoPath = cachedLogoPath,
        fallbackTitle = (disc.title ?: disc.name).orEmpty(),
        region = region,
        language = language,
        choices = choices,
        installedPackages = installedPackages,
        dockOrder = dockAppOrder,
        regionPriorities = regionPriorities,
      ) ?: return@forEach
      items += mat
      if (providers.isNotEmpty() && providers.none { it in installedIds }) {
        notInApps += mat.id
      }
    } else {
      val lw = buildLightweightPersonMediaItem(
        disc = disc,
        mediaType = "movie",
        language = language,
        choices = choices,
        matchedProviders = emptyList(),
      ) ?: return@forEach
      items += lw
      if (!hasAnyInstalledDock) notInApps += lw.id
    }
  }
  return Triple(items, notInApps, resp.totalPages.coerceAtLeast(page))
}

internal suspend fun LiveCatalogBuilder.enrichPersonResultItemsImpl(
  items: List<MediaItem>,
  installedPackages: Set<String>,
  dockAppOrder: List<String>,
  choices: SetupLanguageChoices,
  regionPriorities: Map<Int, Int>,
  nowMs: Long = System.currentTimeMillis(),
  searchLogger: (String) -> Unit = { msg -> runCatching { Log.i(LiveDataRules.LOG_TAG_SEARCH, msg) } },
): Pair<List<MediaItem>, Set<String>> = coroutineScope {
  if (!tmdbClient.isConfigured || items.isEmpty()) {
    return@coroutineScope items to emptySet()
  }
  val enrichStartNs = System.nanoTime()
  fun elapsedMs(sinceNs: Long): Long = ((System.nanoTime() - sinceNs) / 1_000_000L).coerceAtLeast(0L)

  val locale = tmdbClient.systemLocale()
  val region = tmdbClient.systemRegion(locale)
  val language = resolveSummaryTmdbLanguage(choices)
  val titleTmdbLanguage = resolveTitleTmdbLanguage(choices)
  val detailSig = detailLanguageSignatureImpl(choices)
  val cacheStartNs = System.nanoTime()
  val wasInMemory = historyStore.peekDetailCacheInMemory(nowMs, requiredLanguageTag = detailSig) != null
  val detailCache = historyStore.loadDetailCache(nowMs, requiredLanguageTag = detailSig)
  searchLogger("stage=detail_cache_load source=enrich elapsedMs=${elapsedMs(cacheStartNs)} inMemory=$wasInMemory entries=${detailCache.size}")
  val newDetails = mutableMapOf<String, TmdbDetailResponse>()
  val semaphore = Semaphore(LiveDataRules.TMDB_CONCURRENCY_LIMIT)
  val installedIds = providerMapRepository.entries
    .filter { it.packageNameForRegion(region) in installedPackages }
    .mapTo(mutableSetOf()) { it.id }

  val detailFetchStartNs = System.nanoTime()
  val fetchedDetails = items.map { item ->
    async {
      val mt = item.mediaType ?: return@async item to null
      val tmdbId = item.tmdbId ?: return@async item to null
      val detail = fetchOrGetDetail(
        mediaType = mt,
        tmdbId = tmdbId,
        language = language,
        logoLanguage = choices.logoLanguage,
        originalLanguage = item.originalLanguage.takeIf { it.isNotBlank() },
        summaryLanguage = choices.summaryLanguage,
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
  searchLogger(
    "stage=detail_enrich elapsedMs=${elapsedMs(detailFetchStartNs)} items=${items.size} " +
      "fetchedNew=${newDetails.size}",
  )

  if (newDetails.isNotEmpty()) {
    historyStore.saveDetailCache(newDetails, nowMs, languageTag = detailSig)
  }

  val keysForLogo = fetchedDetails.mapNotNull { (item, detail) ->
    if (detail != null && item.mediaType != null && item.tmdbId != null) {
      "${item.mediaType}:${item.tmdbId}"
    } else {
      null
    }
  }
  val logoStartNs = System.nanoTime()
  val cleanLogosByKey = if (keysForLogo.isNotEmpty()) {
    resolveCleanLogos(
      keys = keysForLogo,
      detailCache = detailCache,
      logoLanguage = choices.logoLanguage,
      uiLanguage = choices.uiLanguage,
      semaphore = semaphore,
    )
  } else {
    emptyMap()
  }
  searchLogger(
    "stage=logo_work elapsedMs=${elapsedMs(logoStartNs)} totalEnrichMs=${elapsedMs(enrichStartNs)} " +
      "keys=${keysForLogo.size} resolved=${cleanLogosByKey.size}",
  )

  val notInApps = mutableSetOf<String>()
  val enriched = fetchedDetails.map { (original, detail) ->
    val mt = original.mediaType
    val tmdbId = original.tmdbId
    if (detail == null || mt == null || tmdbId == null) {
      return@map original
    }
    val resolvedProviders = resolveProvidersForWatchSection(
      watchProviders = detail.watchProviders,
      region = region,
      dockOrder = dockAppOrder,
      installedIds = installedIds,
      regionPriorities = regionPriorities,
      excludeAggregators = true,
    )
    val effectiveProviders = resolvedProviders.ifEmpty { original.alsoAppIds }
    val mat = materializePersonDetailItem(
      mediaType = mt,
      tmdbId = tmdbId,
      detail = detail,
      providers = effectiveProviders,
      logoPath = cleanLogosByKey["$mt:$tmdbId"],
      fallbackTitle = original.title,
      region = region,
      language = language,
      choices = choices,
      installedPackages = installedPackages,
      dockOrder = dockAppOrder,
      regionPriorities = regionPriorities,
    ) ?: original

    if (resolvedProviders.isNotEmpty() && resolvedProviders.none { it in installedIds }) {
      notInApps += mat.id
    }
    mat
  }
  enriched to notInApps
}

private fun LiveCatalogBuilder.materializePersonDetailItem(
  mediaType: String,
  tmdbId: Int,
  detail: TmdbDetailResponse,
  providers: List<String>,
  logoPath: String?,
  fallbackTitle: String,
  region: String,
  language: String,
  choices: SetupLanguageChoices,
  installedPackages: Set<String>,
  dockOrder: List<String>,
  regionPriorities: Map<Int, Int>,
): MediaItem? {
  val key = "$mediaType:$tmdbId"
  val spec = SelectedSpec(
    mediaType = mediaType,
    tmdbId = tmdbId,
    tvRecord = null,
    preferredAppId = providers.firstOrNull(),
    homeReason = LiveDataRules.REASON_PICK,
    isLocalOrigin = isLocalOriginDetail(detail, region),
    fallbackTitle = (detail.title ?: detail.name ?: fallbackTitle).trim(),
    originalLanguage = detail.originalLanguage,
    availableAppIds = providers,
  )
  return materializeItem(
    spec = spec,
    detailCache = mapOf(key to detail),
    cleanLogosByKey = if (logoPath != null) mapOf(key to logoPath) else emptyMap(),
    region = region,
    language = language,
    choices = choices,
    installedPackages = installedPackages,
    dockOrder = dockOrder,
    regionPriorities = regionPriorities,
  )
}

private fun LiveCatalogBuilder.buildLightweightPersonMediaItem(
  disc: TmdbDiscoverItem,
  mediaType: String,
  language: String,
  choices: SetupLanguageChoices,
  matchedProviders: List<String>,
): MediaItem? {
  val rawTitle = (disc.title ?: disc.name ?: disc.originalTitle ?: disc.originalName).orEmpty().trim()
  if (rawTitle.isBlank()) return null
  val origTitle = (disc.originalTitle ?: disc.originalName)?.trim()?.takeIf { it.isNotBlank() }
  val origLang = disc.originalLanguage.orEmpty()
  val enTitle = when {
    origLang.equals("en", ignoreCase = true) && origTitle != null -> origTitle
    language.startsWith("en", ignoreCase = true) -> rawTitle
    else -> null
  }
  val titleTag = when {
    choices.titleLanguage.equals("original", ignoreCase = true) && origTitle != null && origLang.isNotBlank() ->
      if (isLatinScriptLanguage(origLang) || isLatinScriptTitle(origTitle)) origLang else "en"
    choices.titleLanguage.equals("global", ignoreCase = true) -> "en"
    else -> choices.titleLanguage.ifBlank { language }
  }
  val displayTitle = when {
    choices.titleLanguage.equals("original", ignoreCase = true) && origTitle != null && isLatinScriptTitle(origTitle) -> origTitle
    else -> rawTitle
  }
  val releaseStr = disc.releaseDate ?: disc.firstAirDate
  val year = releaseStr?.take(4).orEmpty()
  val kind = if (mediaType == "tv") LiveDataRules.KIND_SERIES else LiveDataRules.KIND_MOVIE
  return MediaItem(
    id = "${mediaType}_${disc.id}",
    title = displayTitle,
    englishTitle = enTitle,
    originalTitle = origTitle,
    kind = kind,
    year = year,
    genre = genreTable.resolveGenreString(disc.genreIds, mediaType, choices.uiLanguage),
    genreIds = disc.genreIds,
    dur = "",
    backdropPath = disc.backdropPath.orEmpty(),
    line = disc.overview.orEmpty(),
    logoPath = null,
    link = "https://www.themoviedb.org/$mediaType/${disc.id}",
    primaryAppId = matchedProviders.firstOrNull(),
    alsoAppIds = matchedProviders,
    tmdbMatched = true,
    tmdbId = disc.id,
    mediaType = mediaType,
    homeReason = LiveDataRules.REASON_PICK,
    trailerKey = null,
    isLocalOrigin = false,
    titleLanguageTag = titleTag,
    originalTitleLanguageTag = origLang,
    lineLanguageTag = language,
    originalLanguage = origLang,
  )
}

private fun buildPersonCacheKey(
  personId: Int,
  region: String,
  dockAppOrder: List<String>,
  detailSig: String,
  preferDirectorFirst: Boolean,
): String = "$personId|$region|${dockAppOrder.joinToString(",")}|$detailSig|dir=$preferDirectorFirst"

internal suspend fun LiveCatalogBuilder.buildPersonDockTitlesImpl(
  personId: Int,
  installedPackages: Set<String>,
  dockAppOrder: List<String>,
  choices: SetupLanguageChoices,
  regionPriorities: Map<Int, Int>,
  preferDirectorFirst: Boolean = false,
  nowMs: Long = System.currentTimeMillis(),
): Pair<List<MediaItem>, Set<String>> {
  var last = PersonSearchProgress(emptyList(), emptySet(), isLoading = false, isFinal = true)
  streamPersonDockTitlesImpl(
    personId = personId,
    installedPackages = installedPackages,
    dockAppOrder = dockAppOrder,
    choices = choices,
    regionPriorities = regionPriorities,
    preferDirectorFirst = preferDirectorFirst,
    nowMs = nowMs,
  ).collect { last = it }
  return last.items to last.notInAppsIds
}

private val SELF_OR_GUEST_CHARACTER_REGEX = Regex("\\b(self|himself|herself)\\b", RegexOption.IGNORE_CASE)

internal fun isSelfOrGuestCharacterImpl(character: String?): Boolean {
  if (character.isNullOrBlank()) return false
  return SELF_OR_GUEST_CHARACTER_REGEX.containsMatchIn(character)
}

internal fun extractDirectorOrCreatorKeysImpl(
  credits: TmdbPersonCombinedCreditsResponse,
): Set<String> = credits.crew
  .filter {
    it.job.equals("Director", ignoreCase = true) ||
      it.job.equals("Creator", ignoreCase = true) ||
      it.department.equals("Directing", ignoreCase = true)
  }
  .mapTo(mutableSetOf()) { "${it.mediaType ?: "movie"}:${it.id}" }

internal fun filterPersonTvCreditsImpl(
  credits: TmdbPersonCombinedCreditsResponse,
  cap: Int = LiveDataRules.PERSON_TV_CANDIDATE_CAP,
): List<PersonTvCandidate> {
  val byId = linkedMapOf<Int, PersonTvCandidate>()

  credits.cast.forEach { item ->
    if (item.adult || item.mediaType != "tv") return@forEach
    if (LiveDataRules.EXCLUDED_GENRES_SERIES_NOISE.any { g -> g in item.genreIds }) return@forEach
    if (isSelfOrGuestCharacterImpl(item.character)) return@forEach
    val epCount = item.episodeCount
    if (epCount != null && epCount <= LiveDataRules.PERSON_MAX_EPISODE_GUEST_COUNT) return@forEach
    val prev = byId[item.id]
    if (prev == null || item.popularity > prev.item.popularity) {
      byId[item.id] = PersonTvCandidate(item = item, isDirectorOrCreator = prev?.isDirectorOrCreator ?: false)
    }
  }

  credits.crew.forEach { crewItem ->
    if (crewItem.adult || crewItem.mediaType != "tv") return@forEach
    if (LiveDataRules.EXCLUDED_GENRES_SERIES_NOISE.any { g -> g in crewItem.genreIds }) return@forEach
    val isDir = crewItem.job.equals("Director", ignoreCase = true) ||
      crewItem.job.equals("Creator", ignoreCase = true) ||
      crewItem.department.equals("Directing", ignoreCase = true)
    val disc = crewItem.toDiscoverItem()
    val prev = byId[disc.id]
    if (prev == null) {
      byId[disc.id] = PersonTvCandidate(item = disc, isDirectorOrCreator = isDir)
    } else {
      byId[disc.id] = prev.copy(
        item = if (disc.popularity > prev.item.popularity) disc else prev.item,
        isDirectorOrCreator = prev.isDirectorOrCreator || isDir,
      )
    }
  }

  return byId.values
    .sortedWith(compareByDescending<PersonTvCandidate> { it.item.popularity }.thenBy { it.item.id })
    .take(cap.coerceAtLeast(0))
}

internal fun sortPersonEntriesImpl(
  entries: List<PersonSortableEntry>,
  preferDirectorFirst: Boolean,
): List<PersonSortableEntry> = entries.sortedWith(
  compareBy<PersonSortableEntry> { if (it.notInApps) 1 else 0 }
    .thenBy { if (preferDirectorFirst && !it.isDirectorOrCreator) 1 else 0 }
    .thenByDescending { it.popularity }
    .thenBy { it.stableOrder },
)
