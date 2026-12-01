package app.frame.launcher.ui.stage

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import android.text.format.DateFormat
import android.util.Log
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.text.TextMeasurer
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.frame.launcher.BuildConfig
import app.frame.launcher.FrameAppGraph
import app.frame.launcher.R
import app.frame.launcher.data.AppLocation
import app.frame.launcher.data.model.AppEntry
import app.frame.launcher.data.model.MediaItem
import app.frame.launcher.domain.rules.ButtonWidthMeasurer
import app.frame.launcher.domain.rules.CatalogStageSync
import app.frame.launcher.domain.rules.CinemaSequenceRules
import app.frame.launcher.domain.rules.DockFrameHoldRules
import app.frame.launcher.domain.rules.DockFrameTarget
import app.frame.launcher.domain.rules.DockOrderRules
import app.frame.launcher.domain.rules.LiveDataRules
import app.frame.launcher.domain.rules.LogoSlotRules
import app.frame.launcher.domain.rules.LogoSource
import app.frame.launcher.domain.rules.MemoryPressureRules
import app.frame.launcher.domain.rules.UpdateCheckRules
import app.frame.launcher.domain.rules.uppercaseUiText
import app.frame.launcher.domain.rules.warmMediaTitleLocales
import app.frame.launcher.ui.backdrop.FilmGrainWarmup
import app.frame.launcher.ui.backdrop.ShadeOverlayWarmup
import app.frame.launcher.ui.theme.FrameMotion
import app.frame.launcher.ui.trailer.TrailerEnginePrewarm
import java.text.SimpleDateFormat
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext

@Composable
internal fun StageCatalogAndAppEffects(
  state: StageStateHolder,
  derived: StageDerivedState,
) {
  if (BuildConfig.DEBUG) {
    LaunchedEffect(state.textMeasurer) {
      withContext(Dispatchers.IO) {
        verifyArchivoWidthAxisAndSignature(state.context, state.textMeasurer)
      }
    }
  }
  LaunchedEffect(Unit) {
    ShadeOverlayWarmup.prewarm()
    FilmGrainWarmup.prewarm()
  }

  LaunchedEffect(state.persistedState.hasTraktSession, state.liveCatalog.generatedAtEpochMs) {
    state.traktSnapshot = state.liveCatalogRepository.readTraktSnapshot()
  }

  LaunchedEffect(
    state.liveCatalog.revision,
    state.liveCatalog.generatedAtEpochMs,
    state.liveCatalog.languageSignature,
  ) {
    val syncResult = CatalogStageSync.sync(
      syncedGenMs = state.syncedCatalogGenMs,
      syncedLangSig = state.syncedCatalogLangSig,
      syncedRevision = state.syncedCatalogRevision,
      currentHomeOrderIds = state.homeOrderIds,
      currentChannelOrderMap = state.channelOrderMap,
      incoming = state.liveCatalog,
      watchedExcludedIds = state.watchedOverlayIds.keys,
    )
    if (syncResult != null) {
      state.syncedCatalogGenMs = state.liveCatalog.generatedAtEpochMs
      state.syncedCatalogLangSig = state.liveCatalog.languageSignature
      state.syncedCatalogRevision = state.liveCatalog.revision
      state.homeOrderIds = syncResult.homeOrderIds
      state.channelOrderMap.clear()
      state.channelOrderMap.putAll(syncResult.channelOrderMap)
      if (syncResult.clearUserOverrides) {
        state.watchlistOverrides.clear()
        state.episodeOverrides.clear()
        state.reasonOverrides.clear()
        state.watchedOverlayIds.clear()
      }
      state.orderRevision++
    }
  }

  LaunchedEffect(state.onboardingHostState.open, state.onboardingHostState.homeRisePending) {
    if (state.onboardingHostState.homeRisePending) {
      state.holdDevelopForHomeRise = true
      state.homeRiseAlpha.snapTo(0f)
    }
  }

  LaunchedEffect(state.persistedState.loaded, state.liveCatalog) {
    if (!state.persistedState.loaded) return@LaunchedEffect
    runBootIntroCheckIfNeeded(state)
    hydrateInstalledAndCatalogApps(state)
  }

  LaunchedEffect(derived.allCatalogItems) {
    val missingEnglishTitles = derived.allCatalogItems
      .filter { it.englishTitle.isNullOrBlank() }
      .map { it.title }
    if (missingEnglishTitles.isNotEmpty()) {
      warmMediaTitleLocales(missingEnglishTitles)
    }
  }

  LaunchedEffect(derived.homeItems, state.backdropCacheVersion) {
    state.hasCachedContent = withContext(Dispatchers.IO) {
      derived.homeItems.any {
        val path = CinemaSequenceRules.resolveBackdropPath(it)
        path.isNotBlank() && state.backdropManager.isColorCached(path)
      }
    }
  }

  DisposableEffect(state.systemTargetResolver, state.coroutineScope) {
    fun refreshSystem() {
      state.coroutineScope.launch(Dispatchers.IO) {
        val t0 = SystemClock.elapsedRealtime()
        val resolved = state.systemTargetResolver.resolveAll()
        withContext(Dispatchers.Main.immediate) {
          state.systemItems = resolved
        }
        Log.i(
          STAGE_TAG,
          "Rule §8.7 SystemTargetResolver resolved ${resolved.size} targets tookMs=${SystemClock.elapsedRealtime() - t0}: " +
            resolved.joinToString { "${it.action}->${it.debugDescription}" },
        )
      }
    }
    refreshSystem()
    val unregister = state.systemTargetResolver.registerPackageObserver { refreshSystem() }
    onDispose { unregister() }
  }

  StageLogoAndPrewarmEffects(state, derived)
}

@Composable
private fun StageLogoAndPrewarmEffects(
  state: StageStateHolder,
  derived: StageDerivedState,
) {
  LaunchedEffect(state.activityInteractionSeq) {
    if (state.activityInteractionSeq > 0) {
      state.recordUserInteraction()
    }
  }

  val lifecycleOwner = LocalLifecycleOwner.current
  DisposableEffect(lifecycleOwner) {
    val observer = LifecycleEventObserver { _, event ->
      when (event) {
        Lifecycle.Event.ON_RESUME -> {
          state.activityResumed = true
          state.recordUserInteraction()
          if (state.trailerPlayerItem == null) {
            state.homeTrailerPlaying = false
            state.searchTrailerPlaying = false
          }
        }
        Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> {
          state.activityResumed = false
        }
        else -> Unit
      }
    }
    lifecycleOwner.lifecycle.addObserver(observer)
    onDispose {
      lifecycleOwner.lifecycle.removeObserver(observer)
    }
  }

  if (BuildConfig.DEBUG) {
    var loggedBackdropReady by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
      snapshotFlow { state.backdropDip.shownPath != null && state.backdropDip.alpha > 0f }.first { it }
      if (!loggedBackdropReady) {
        loggedBackdropReady = true
        Log.i(
          "FramePerf",
          "firstHomeBackdropReady sinceProcStartMs=${SystemClock.elapsedRealtime() - android.os.Process.getStartElapsedRealtime()} " +
            "path=${state.backdropDip.shownPath}",
        )
      }
    }
  }
  LaunchedEffect(
    state.onboardingHostState.handledBootIntroCheck,
    state.onboardingHostState.open,
    state.onboardingHostState.introFinished,
  ) {
    if (!state.onboardingHostState.handledBootIntroCheck ||
      (state.onboardingHostState.open && !state.onboardingHostState.introFinished)
    ) {
      return@LaunchedEffect
    }
    snapshotFlow { state.backdropDip.shownPath != null && state.backdropDip.alpha > 0f }.first { it }
    // §9.1: dock and first-row logos are read before the first frame is settled - bounded, never blocks launch.
    withTimeoutOrNull(LogoSlotRules.PRIORITY_WAIT_MS) { snapshotFlow { state.priorityLogosReady }.first { it } }
    state.firstFrameDrawn = true
    app.frame.launcher.FrameAppGraph.getIfInitialized()?.telemetry?.stopNamedTrace("home_press_to_home_frame")
    if (BuildConfig.DEBUG) {
      Log.i(
        "FramePerf",
        "firstHomeFrameDrawn sinceProcStartMs=${SystemClock.elapsedRealtime() - android.os.Process.getStartElapsedRealtime()} " +
          "path=${state.backdropDip.shownPath}",
      )
    }
  }

  val activeScreenName = when {
    state.cinemaMode -> "cinema"
    state.searchOpen -> "search"
    state.appsModalOpen -> "drawer"
    state.systemBandOpen -> "settings"
    state.channelApp != null -> "channel"
    state.dockOpen -> "dock"
    else -> "home"
  }
  LaunchedEffect(activeScreenName, state.firstFrameDrawn) {
    if (state.firstFrameDrawn) {
      app.frame.launcher.FrameAppGraph.getIfInitialized()?.telemetry?.logScreenView(activeScreenName)
    }
  }
  LaunchedEffect(state.searchOpen) {
    if (state.searchOpen) {
      app.frame.launcher.FrameAppGraph.getIfInitialized()?.telemetry?.logEvent("search_performed")
    }
  }

  val missingProviderIds = derived.presentation.providers
    .map { it.id }
    .filter { !state.logoProfiles.containsKey(it) && it !in state.logoNoneIds }
  LaunchedEffect(state.providerMapRepository, state.appsCatalogVersion, state.prefsHydrated, state.visibleAppIds, missingProviderIds) {
    analyzeStageLogoProfiles(state, derived.visibleApps, missingProviderIds)
  }

  LaunchedEffect(state.debugToastMessage) {
    if (state.debugToastMessage != null) {
      delay(FrameMotion.NOTICE_INFO_MS)
      state.debugToastMessage = null
    }
  }

  LaunchedEffect(state.uiLanguage, state.currentLocale, state.context) {
    val timeFmt = DateFormat.getTimeFormat(state.context)
    val datePattern = DateFormat.getBestDateTimePattern(state.currentLocale, "dMMMMEEEE")
    val dateFmt = SimpleDateFormat(datePattern, state.currentLocale)
    while (isActive) {
      val now = Date()
      state.clockText = timeFmt.format(now)
      state.dateText = uppercaseUiText(dateFmt.format(now), state.uiLanguage)
      delay(10_000L)
    }
  }

  LaunchedEffect(Unit) {
    withFrameNanos { }
    if (!state.onboardingHostState.open && state.trailerPlayerItem == null) {
      runCatching { state.rootFocusRequester.requestFocus() }
    }
  }

  val buttonPairWidthCache = remember(
    state.density.density,
    state.runtimeScale,
    state.runtimeSub12,
    state.uiLanguage,
  ) { HashMap<Pair<String, String>, Float>() }
  LaunchedEffect(
    derived.allCatalogItems,
    derived.searchResults,
    state.appsCatalogVersion,
    state.fontFamilyResolver,
    state.density,
    state.layoutDirection,
    state.runtimeScale,
    state.runtimeSub12,
    state.uiLanguage,
  ) {
    val measuredItems = if (derived.searchResults.isEmpty()) {
      derived.allCatalogItems
    } else {
      derived.allCatalogItems + derived.searchResults
    }
    if (measuredItems.isEmpty()) return@LaunchedEffect
    val appsSnapshot = state.appsById.toMap()
    val bgMeasurer = TextMeasurer(
      defaultFontFamilyResolver = state.fontFamilyResolver,
      defaultDensity = state.density,
      defaultLayoutDirection = state.layoutDirection,
      cacheSize = 512,
    )
    val tStart = SystemClock.elapsedRealtime()
    val measured = withContext(Dispatchers.Default) {
      ButtonWidthMeasurer.measureMaxWidthDp(
        resources = state.resources,
        items = measuredItems,
        textMeasurer = bgMeasurer,
        densityScale = state.density.density,
        uiLanguageTag = state.uiLanguage,
        appsById = appsSnapshot,
        includeStaticBaseline = true,
        pairWidthCache = buttonPairWidthCache,
      )
    }
    state.onLockedButtonWidthMeasured(measured)
    val dt = SystemClock.elapsedRealtime() - tStart
    Log.i(
      STAGE_TAG,
      "Rule §9.3 ButtonWidthMeasurer locked minWidth=${derived.lockedButtonWidthDp} items=${measuredItems.size} tookMs=$dt",
    )
  }

  StageSearchAndBackdropEffects(state, derived)
}

@Composable
private fun StageSearchAndBackdropEffects(
  state: StageStateHolder,
  derived: StageDerivedState,
) {
  val latestSearchResults by rememberUpdatedState(derived.searchResults)
  val latestSearchIndex by rememberUpdatedState(state.searchResultIndex)
  val latestSearchDockOrder by rememberUpdatedState(derived.visibleApps.map { it.id })
  val latestCatalogIds by rememberUpdatedState(derived.allCatalogItems.mapTo(mutableSetOf()) { it.id })

  // §8.10 Text search: debounced TMDB search/multi + session memory cache (cancelled on query change).
  LaunchedEffect(
    state.searchOpen,
    state.searchPersonId,
    state.searchQuery,
    state.searchScopeApp?.id,
    state.uiLanguage,
  ) {
    if (!state.searchOpen || state.searchPersonId != null) return@LaunchedEffect
    if (state.skipNextTextSearchRefresh) {
      state.skipNextTextSearchRefresh = false
      state.lastTextSearchQuery = state.searchQuery
      state.lastTextSearchScopeId = state.searchScopeApp?.id
      state.lastTextSearchLanguage = state.uiLanguage
      return@LaunchedEffect
    }
    val locale = state.currentLocale
    val scopeId = state.searchScopeApp?.id
    val scopeOrLangChanged = state.lastTextSearchScopeId != scopeId || state.lastTextSearchLanguage != state.uiLanguage
    val prevQuery = if (scopeOrLangChanged) "" else state.lastTextSearchQuery
    state.lastTextSearchQuery = state.searchQuery
    state.lastTextSearchScopeId = scopeId
    state.lastTextSearchLanguage = state.uiLanguage

    val query = state.searchQuery.trim()
    val cached = state.liveCatalogRepository.peekTextSearchCache(query)
    val action = app.frame.launcher.domain.rules.SearchRules.decideTextSearchAction(
      previousQuery = prevQuery,
      newQuery = query,
      locale = locale,
      hasCachedResult = cached != null,
    )
    val entries = when (action) {
      app.frame.launcher.domain.rules.SearchRules.TextSearchAction.TOO_SHORT -> {
        state.searchTmdbEntries = emptyList()
        state.searchTmdbNotInApps = emptySet()
        state.searchTmdbLoading = false
        return@LaunchedEffect
      }
      app.frame.launcher.domain.rules.SearchRules.TextSearchAction.UNCHANGED -> {
        state.searchTmdbLoading = false
        return@LaunchedEffect
      }
      app.frame.launcher.domain.rules.SearchRules.TextSearchAction.USE_CACHE -> {
        state.searchTmdbLoading = false
        val qLen = app.frame.launcher.domain.rules.SearchRules.foldSearchText(query, locale).length
        runCatching {
          Log.i(LiveDataRules.LOG_TAG_SEARCH, "search_multi reason=cache_hit queryLen=$qLen count=${cached!!.size}")
        }
        cached
      }
      app.frame.launcher.domain.rules.SearchRules.TextSearchAction.FILTER_LOCAL_DELETE -> {
        state.searchTmdbLoading = false
        app.frame.launcher.domain.rules.SearchRules.filterTmdbEntriesForQuery(
          entries = state.searchTmdbEntries,
          query = query,
          locale = locale,
        )
      }
      app.frame.launcher.domain.rules.SearchRules.TextSearchAction.FETCH_AFTER_PAUSE -> {
        state.searchTmdbLoading = true
        delay(app.frame.launcher.domain.rules.SearchRules.SEARCH_TYPING_PAUSE_MS)
        state.liveCatalogRepository.searchTmdbMulti(query, reason = "typed_pause")
      }
    }
    if (!state.searchOpen || state.searchPersonId != null || state.searchQuery.trim() != query) {
      return@LaunchedEffect
    }
    state.searchTmdbLoading = false
    if (entries == null) {
      state.searchTmdbEntries = emptyList()
      state.searchTmdbNotInApps = emptySet()
      return@LaunchedEffect
    }

    val scopeApp = state.searchScopeApp
    if (scopeApp != null) {
      val dockOrder = latestSearchDockOrder
      val titlesToEnrich = entries.map { it.item }.filter { it.mediaType == "movie" || it.mediaType == "tv" }
      val enrichedById = if (titlesToEnrich.isNotEmpty()) {
        runCatching {
          state.liveCatalogRepository.enrichSearchItems(titlesToEnrich, dockOrder).first.associateBy { it.id }
        }.getOrDefault(emptyMap())
      } else {
        emptyMap()
      }
      if (!state.searchOpen || state.searchPersonId != null || state.searchQuery.trim() != query) {
        return@LaunchedEffect
      }
      state.searchTmdbEntries = entries.mapNotNull { entry ->
        val enriched = enrichedById[entry.item.id] ?: return@mapNotNull null
        entry.copy(item = enriched)
      }
      state.searchTmdbNotInApps = emptySet()
    } else {
      val hydratedEntries = mutableListOf<app.frame.launcher.domain.rules.SearchRules.TmdbSearchEntry>()
      val notInApps = mutableSetOf<String>()
      for (entry in entries) {
        val cachedEnriched = state.liveCatalogRepository.peekEnrichedSearchItem(entry.item)
        if (cachedEnriched != null) {
          val (hydratedItem, isNotInApps) = cachedEnriched
          state.searchTmdbEnrichedIds[hydratedItem.id] = true
          hydratedEntries += entry.copy(item = hydratedItem)
          if (isNotInApps && hydratedItem.mediaType != "person") {
            notInApps += hydratedItem.id
          }
        } else {
          hydratedEntries += entry
          if (entry.item.mediaType != "person") {
            notInApps += entry.item.id
          }
        }
      }
      state.searchTmdbEntries = hydratedEntries
      state.searchTmdbNotInApps = notInApps
    }
  }

  // §8.10 Lazy watch/providers + logo enrichment for visible TMDB search cards and next neighbours.
  LaunchedEffect(state.searchOpen, state.searchPersonId, state.searchScopeApp?.id) {
    if (!state.searchOpen || state.searchPersonId != null || state.searchScopeApp != null) return@LaunchedEffect
    val inFlightIds = mutableSetOf<String>()
    val enrichSemaphore = Semaphore(LiveDataRules.TMDB_CONCURRENCY_LIMIT)
    snapshotFlow {
      val results = latestSearchResults
      if (results.isEmpty()) {
        emptyList()
      } else {
        val idx = latestSearchIndex.coerceIn(0, results.lastIndex)
        val end = (idx + 1 + LiveDataRules.PERSON_DETAIL_PREFETCH_AHEAD).coerceAtMost(results.size)
        results.subList(idx, end).toList()
      }
    }.collect { window ->
      val dockOrder = latestSearchDockOrder
      val localIds = latestCatalogIds
      val tmdbIdsSet = state.searchTmdbEntries.mapTo(mutableSetOf()) { it.item.id }
      window.forEach { item ->
        if (item.mediaType == "person") return@forEach
        if (item.id !in tmdbIdsSet || item.id in localIds) return@forEach
        if (state.searchTmdbEnrichedIds.containsKey(item.id) || !inFlightIds.add(item.id)) {
          return@forEach
        }
        launch {
          try {
            val (enriched, enrichedNotInApps) = enrichSemaphore.withPermit {
              runCatching {
                state.liveCatalogRepository.enrichSearchItems(listOf(item), dockOrder)
              }.getOrNull()
            } ?: return@launch
            if (!state.searchOpen || state.searchPersonId != null) return@launch
            val updated = enriched.firstOrNull() ?: return@launch
            val prevFocusedId = if (state.searchZone == SearchZone.RESULTS) {
              latestSearchResults.getOrNull(state.searchResultIndex)?.id
            } else {
              null
            }
            state.searchTmdbEnrichedIds[item.id] = true
            state.searchTmdbEntries = state.searchTmdbEntries.map { entry ->
              if (entry.item.id == updated.id) entry.copy(item = updated) else entry
            }
            state.searchTmdbNotInApps = (state.searchTmdbNotInApps - updated.id) + enrichedNotInApps
            if (prevFocusedId != null && state.searchZone == SearchZone.RESULTS) {
              val newIdx = latestSearchResults.indexOfFirst { it.id == prevFocusedId }
              if (newIdx >= 0) state.searchResultIndex = newIdx
            }
            val logoPath = updated.logoPath
            if (!logoPath.isNullOrBlank()) {
              launch { state.clearLogoManager.prefetch(logoPath) }
            }
          } finally {
            inFlightIds.remove(item.id)
          }
        }
      }
    }
  }

  val latestPersonResults by rememberUpdatedState(derived.searchResults)
  val latestPersonIndex by rememberUpdatedState(state.searchResultIndex)
  val latestPersonDockOrder by rememberUpdatedState(derived.visibleApps.map { it.id })
  LaunchedEffect(state.searchOpen, state.searchPersonId) {
    val requestedId = state.searchPersonId ?: return@LaunchedEffect
    if (!state.searchOpen) return@LaunchedEffect
    val inFlightIds = mutableSetOf<String>()
    val enrichSemaphore = Semaphore(LiveDataRules.TMDB_CONCURRENCY_LIMIT)
    snapshotFlow {
      val results = latestPersonResults
      if (results.isEmpty()) {
        emptyList()
      } else {
        val idx = latestPersonIndex.coerceIn(0, results.lastIndex)
        val end = (idx + 1 + LiveDataRules.PERSON_DETAIL_PREFETCH_AHEAD).coerceAtMost(results.size)
        results.subList(idx, end).toList()
      }
    }.collect { window ->
      val dockOrder = latestPersonDockOrder
      window.forEach { item ->
        if (state.searchPersonEnrichedIds.containsKey(item.id) || !inFlightIds.add(item.id)) {
          return@forEach
        }
        launch {
          try {
            val (enriched, enrichedNotInApps) = enrichSemaphore.withPermit {
              runCatching {
                state.liveCatalogRepository.enrichPersonItems(listOf(item), dockOrder)
              }.getOrNull()
            } ?: return@launch
            if (!state.searchOpen || state.searchPersonId != requestedId) return@launch
            val updated = enriched.firstOrNull() ?: return@launch
            state.searchPersonEnrichedIds[item.id] = true
            state.searchPersonResults = state.searchPersonResults.map { cur ->
              if (cur.id == updated.id) updated else cur
            }
            state.searchPersonNotInApps = (state.searchPersonNotInApps - updated.id) + enrichedNotInApps
            val logoPath = updated.logoPath
            if (!logoPath.isNullOrBlank()) {
              launch { state.clearLogoManager.prefetch(logoPath) }
            }
          } finally {
            inFlightIds.remove(item.id)
          }
        }
      }
    }
  }

  LaunchedEffect(
    state.searchOpen,
    state.searchPersonId,
    state.searchResultIndex,
    derived.searchResults.size,
    state.searchPersonHasMoreMovies,
  ) {
    val requestedId = state.searchPersonId ?: return@LaunchedEffect
    if (!state.searchOpen || !state.searchPersonHasMoreMovies || state.searchPersonLoadingMoreMovies) return@LaunchedEffect
    if (derived.searchResults.isEmpty() || state.searchResultIndex < derived.searchResults.size - 4) return@LaunchedEffect
    state.searchPersonLoadingMoreMovies = true
    val pageToLoad = state.searchPersonNextMoviePage
    val dockOrder = derived.visibleApps.map { it.id }
    val (moreItems, moreNotInApps, totalPages) = runCatching {
      state.liveCatalogRepository.loadMorePersonMovies(requestedId, pageToLoad, dockOrder)
    }.getOrElse { Triple(emptyList(), emptySet(), pageToLoad) }
    if (state.searchOpen && state.searchPersonId == requestedId) {
      val existingIds = state.searchPersonResults.mapTo(mutableSetOf()) { it.id }
      val fresh = moreItems.filter { it.id !in existingIds }
      if (fresh.isNotEmpty()) {
        state.searchPersonResults = state.searchPersonResults + fresh
        state.searchPersonNotInApps = state.searchPersonNotInApps + moreNotInApps
      }
      state.searchPersonNextMoviePage = pageToLoad + 1
      state.searchPersonHasMoreMovies = (pageToLoad + 1) <= totalPages && moreItems.isNotEmpty()
      state.searchPersonLoadingMoreMovies = false
    }
  }

  LaunchedEffect(derived.targetBackdropPath, state.isScrubbing) {
    if (derived.targetBackdropPath.isBlank()) {
      state.readyBackdropPath = ""
      state.settledBackdropPath = ""
    } else if (!state.isScrubbing) {
      state.settledBackdropPath = derived.targetBackdropPath
    } else {
      delay(300L)
      state.settledBackdropPath = derived.targetBackdropPath
    }
  }

  LaunchedEffect(
    derived.activeContentItem?.id,
    derived.activeContentItem?.logoPath,
    state.isScrubbing,
    state.networkRefreshToken,
  ) {
    val item = derived.activeContentItem
    if (item == null) {
      state.activeClearLogoPair = null
      return@LaunchedEffect
    }
    state.activeClearLogoPair = state.clearLogoManager.getCached(item.logoPath)
    if (state.isScrubbing) delay(80L)
    state.activeClearLogoPair = if (!item.logoPath.isNullOrBlank()) {
      state.clearLogoManager.load(item.logoPath)
    } else {
      null
    }
    if (!state.dockOpen && !state.searchOpen && derived.activeReelItems.size > 1) {
      val nextItem = derived.activeReelItems[(derived.safeReelIndex + 1) % derived.activeReelItems.size]
      state.clearLogoManager.prefetch(nextItem.logoPath)
    }
    if (!state.cinemaPlacements.containsKey(item.id)) {
      val placement = state.cinemaZoneAnalyzer.getOrAnalyze(item)
      state.cinemaPlacements[item.id] = placement
      Log.i(
        STAGE_TAG,
        "Rule §9.2 CinemaZone[${item.id}] best=${placement.best.key}(${placement.best.label}) " +
          "lum=${"%.2f".format(placement.best.lum)} score=${"%.3f".format(placement.best.score)}",
      )
    }
  }

  val canPrewarmLogos = state.prefsHydrated &&
    state.firstFrameDrawn &&
    state.onboardingHostState.handledBootIntroCheck &&
    (!state.onboardingHostState.open || state.onboardingHostState.introFinished)
  LaunchedEffect(derived.homeItems, canPrewarmLogos) {
    if (!canPrewarmLogos) return@LaunchedEffect
    state.liveCatalogRepository.prepQueue.awaitIdleGate()
    for (item in derived.homeItems) {
      if (!state.cinemaPlacements.containsKey(item.id)) {
        state.cinemaPlacements[item.id] = state.cinemaZoneAnalyzer.getOrAnalyze(item)
      }
    }
  }

  LaunchedEffect(state.prefsHydrated, derived.visibleApps, derived.drawerApps) {
    if (!state.prefsHydrated) return@LaunchedEffect
    val dockOrder = derived.visibleApps.map { it.id }
    val drawerTargets = buildList {
      for (app in derived.drawerApps) {
        add(app.packageName to app.logoPath)
      }
      for (app in derived.visibleApps) {
        if (app.packageName != state.context.packageName && app.packageName != PLAY_STORE_PACKAGE) {
          add(app.packageName to app.logoPath)
        }
      }
    }.distinctBy { it.first }
    state.liveCatalogRepository.prepQueue.updateDockAndDrawerTargets(
      dockOrder = dockOrder,
      drawerTargets = drawerTargets,
    )
  }

  var cinemaTransitioningForPrep by remember { mutableStateOf(false) }
  var prevCinemaModeForPrep by remember { mutableStateOf(state.cinemaMode) }
  LaunchedEffect(state.cinemaMode, state.cinemaReturning, state.reducedMotion) {
    val modeChanged = state.cinemaMode != prevCinemaModeForPrep
    prevCinemaModeForPrep = state.cinemaMode
    if (state.cinemaMode) {
      if (modeChanged && !state.reducedMotion) {
        cinemaTransitioningForPrep = true
        delay(FrameMotion.CINEMA_MS.toLong())
      }
      cinemaTransitioningForPrep = false
    } else if (state.cinemaReturning || (modeChanged && !state.reducedMotion)) {
      cinemaTransitioningForPrep = true
      if (!state.cinemaReturning && !state.reducedMotion) {
        delay(FrameMotion.CINEMA_MS.toLong())
        cinemaTransitioningForPrep = false
      }
    } else {
      cinemaTransitioningForPrep = false
    }
  }

  val introOrHoldForPrep = !state.onboardingHostState.handledBootIntroCheck ||
    state.onboardingHostState.open ||
    !state.onboardingHostState.introFinished ||
    state.onboardingHostState.homeRisePending ||
    !state.onboardingHostState.homeRiseComplete
  val trailerPlayingForPrep = state.trailerPlayerItem != null ||
    state.homeTrailerPlaying ||
    state.searchTrailerPlaying
  LaunchedEffect(introOrHoldForPrep, cinemaTransitioningForPrep, trailerPlayingForPrep) {
    state.liveCatalogRepository.prepQueue.setGateState(
      introOrHold = introOrHoldForPrep,
      cinemaTransitioning = cinemaTransitioningForPrep,
      trailerPlaying = trailerPlayingForPrep,
    )
  }

  LaunchedEffect(
    state.prefsHydrated,
    state.firstFrameDrawn,
    state.onboardingHostState.homeRiseComplete,
    state.onboardingHostState.open,
  ) {
    if (!state.prefsHydrated ||
      !state.firstFrameDrawn ||
      !state.onboardingHostState.homeRiseComplete ||
      state.onboardingHostState.open
    ) {
      return@LaunchedEffect
    }
    withFrameNanos { }
    state.liveCatalogRepository.prepQueue.onFirstHomeFrameReady()
    // §8.7 Daily GitHub release check: at most once every 24 h when idle and online.
    val prepQueue = state.liveCatalogRepository.prepQueue
    if (state.isDeviceOnline &&
      UpdateCheckRules.shouldRunDailyCheck(
        repoUrl = BuildConfig.REPO_URL,
        lastCheckEpochMs = state.persistedState.lastUpdateCheckEpochMs,
        nowEpochMs = System.currentTimeMillis(),
      )
    ) {
      prepQueue.awaitIdleGate()
      val nowMs = System.currentTimeMillis()
      val latestTag = withContext(Dispatchers.IO) {
        FrameAppGraph.get(state.context).updateReleaseClient.fetchLatestStableTag()
      }
      state.framePreferences.saveUpdateCheckResult(latestTag, nowMs)
    }
  }

  // §11.6 Automatic on-disk cache maintenance when idle (after catalog refresh, a finished prep
  // pass, or once per 24 h).
  val prepPassCount by state.liveCatalogRepository.prepQueue.completedPassCount.collectAsState()
  LaunchedEffect(
    state.firstFrameDrawn,
    state.onboardingHostState.homeRiseComplete,
    state.onboardingHostState.open,
    state.liveCatalog.generatedAtEpochMs,
    prepPassCount,
  ) {
    if (!state.firstFrameDrawn ||
      !state.onboardingHostState.homeRiseComplete ||
      state.onboardingHostState.open ||
      state.liveCatalog.items.isEmpty()
    ) {
      return@LaunchedEffect
    }
    val prepQueue = state.liveCatalogRepository.prepQueue
    val maintainer = FrameAppGraph.get(state.context).cacheMaintainer
    maintainer.notePrepPassCount(prepPassCount)
    if (!maintainer.isSweepDue(state.liveCatalog.generatedAtEpochMs)) return@LaunchedEffect
    prepQueue.awaitIdleGate()
    maintainer.runMaintenanceIfDue(
      catalog = state.liveCatalog,
      isTrailerActive = { state.trailerPlayerItem != null || state.trailerPlayerController.destroyDeferred },
    )
  }

  // §11.6 Release Search thumbnail RAM cache immediately when Search closes.
  LaunchedEffect(state.searchOpen) {
    if (!state.searchOpen) {
      state.backdropManager.clearSearchTiles()
    }
  }

  LaunchedEffect(
    state.prefsHydrated,
    state.firstFrameDrawn,
    state.onboardingHostState.homeRiseComplete,
    state.onboardingHostState.open,
    state.persistedState.latestReleaseTag,
    state.persistedState.notifiedUpdateTag,
  ) {
    if (!state.prefsHydrated ||
      !state.firstFrameDrawn ||
      !state.onboardingHostState.homeRiseComplete ||
      state.onboardingHostState.open
    ) {
      return@LaunchedEffect
    }
    val available = UpdateCheckRules.resolveAvailableUpdate(
      currentVersion = BuildConfig.VERSION_NAME,
      cachedLatestVersion = state.persistedState.latestReleaseTag,
    ) ?: return@LaunchedEffect
    if (UpdateCheckRules.shouldShowQuietNotice(
        currentVersion = BuildConfig.VERSION_NAME,
        availableUpdateVersion = available,
        lastNotifiedVersion = state.persistedState.notifiedUpdateTag,
      )
    ) {
      state.framePreferences.markUpdateNoticeShown(available)
      state.showNotice(state.resources.getString(R.string.notice_update_available, available))
    }
  }

  // §8.16 Engine prewarm: runs in settled cinema mode (after IDLE_CINEMA_MS idle and CINEMA_MS
  // transition) when memory is healthy; re-arms once after a screen-on wake.
  LaunchedEffect(
    state.firstFrameDrawn,
    state.onboardingHostState.homeRiseComplete,
    state.onboardingHostState.open,
    state.cinemaMode,
    cinemaTransitioningForPrep,
  ) {
    if (!state.firstFrameDrawn ||
      !state.onboardingHostState.homeRiseComplete ||
      state.onboardingHostState.open ||
      !state.cinemaMode ||
      cinemaTransitioningForPrep
    ) {
      return@LaunchedEffect
    }
    val prepQueue = state.liveCatalogRepository.prepQueue
    val memoryMonitor = FrameAppGraph.get(state.context).memoryMonitor
    while (isActive && TrailerEnginePrewarm.gate.needsPrewarm(memoryMonitor.lastWakeOrStartMs)) {
      prepQueue.awaitIdleGate()
      TrailerEnginePrewarm.runOnce(
        context = state.context,
        isIdle = { prepQueue.isIdle() && state.cinemaMode && !cinemaTransitioningForPrep },
        isMemoryHealthy = { !memoryMonitor.isUnderPressure() },
        lastWakeOrStartMs = memoryMonitor.lastWakeOrStartMs,
      )
      if (TrailerEnginePrewarm.gate.needsPrewarm(memoryMonitor.lastWakeOrStartMs)) {
        delay(MemoryPressureRules.PRESSURE_POLL_MS)
      }
    }
  }

  val memoryWindowReady = !state.onboardingHostState.open && !state.isScrubbing && state.activityResumed
  LaunchedEffect(
    memoryWindowReady,
    derived.memoryWindowBackdropPaths,
    state.networkRefreshToken,
  ) {
    if (memoryWindowReady) {
      state.backdropManager.updateMemoryWindow(
        windowPaths = derived.memoryWindowBackdropPaths,
        requireGrayscale = true,
      )
    }
  }

  LaunchedEffect(
    state.dockOpen,
    state.isScrubbing,
    derived.focusedDockFrame,
    state.networkRefreshToken,
  ) {
    val target = derived.focusedDockFrame
    if (!state.dockOpen || target !is DockFrameTarget.Preview) {
      if (state.failedDockTargetKey != null) state.failedDockTargetKey = null
      return@LaunchedEffect
    }
    val key = DockFrameHoldRules.targetKey(target)
    if (state.failedDockTargetKey != null && state.failedDockTargetKey != key) {
      state.failedDockTargetKey = null
    }
    if (state.isScrubbing) return@LaunchedEffect
    val hasBackdrop = state.backdropManager.isBackdropInMemory(target.backdropPath, requireGrayscale = true)
    val hasOwn = !target.isOwnImage || state.backdropManager.isOwnImageInMemory(
      url = target.backdropPath,
      centerCropAspectRatio = target.item.ownImageCropAspectRatio,
      requireGrayscale = true,
    )
    if (hasBackdrop && hasOwn) {
      if (derived.committedDockFrame != target) {
        state.dockPreloadVersion++
      }
      return@LaunchedEffect
    }
    val backdropAssets = if (hasBackdrop) {
      Unit
    } else {
      state.backdropManager.loadBackdrop(path = target.backdropPath, requireGrayscale = true)
    }
    val ownAssets = if (!target.isOwnImage || hasOwn) {
      Unit
    } else {
      state.backdropManager.loadOwnImage(
        url = target.backdropPath,
        centerCropAspectRatio = target.item.ownImageCropAspectRatio,
        requireGrayscale = true,
      )
    }
    if (backdropAssets != null && ownAssets != null) {
      state.failedDockTargetKey = null
      state.dockPreloadVersion++
    } else {
      state.failedDockTargetKey = key
    }
  }

  LaunchedEffect(
    state.onboardingHostState.handledBootIntroCheck,
    state.onboardingHostState.open,
    state.onboardingHostState.introFinished,
  ) {
    if (!state.onboardingHostState.handledBootIntroCheck ||
      (state.onboardingHostState.open && !state.onboardingHostState.introFinished)
    ) {
      return@LaunchedEffect
    }
    if (!state.syncTriggered) {
      state.syncTriggered = true
      if (state.liveCatalog.items.isNotEmpty()) {
        state.liveCatalogRepository.prepQueue.awaitIdleGate()
      }
      state.liveCatalogRepository.syncIfEmptyOrStale()
    }
  }
}

@Composable
internal fun StagePlaybackAndIdleEffects(
  state: StageStateHolder,
  derived: StageDerivedState,
) {
  LaunchedEffect(derived.effectiveOffline) {
    if (state.prevEffectiveOffline && !derived.effectiveOffline) {
      state.failedDockTargetKey = null
      state.networkRefreshToken++
    }
    state.prevEffectiveOffline = derived.effectiveOffline
  }

  LaunchedEffect(derived.isBInternetActive, state.reducedMotion) {
    if (state.prevBInternetForTransition && !derived.isBInternetActive &&
      !derived.isBAppActive && !state.searchOpen && !state.appsModalOpen && !state.cinemaMode
    ) {
      if (state.reducedMotion) {
        state.isBToNormalTransitioning = false
        state.bToNormalAnim.snapTo(1f)
      } else {
        state.isBToNormalTransitioning = true
        state.bToNormalAnim.snapTo(0f)
        state.bToNormalAnim.animateTo(
          targetValue = 1f,
          animationSpec = tween(durationMillis = FrameMotion.CINEMA_MS, easing = FrameMotion.Slow),
        )
        state.isBToNormalTransitioning = false
        state.buttonCornerReplayKey++
      }
    } else if (derived.isBInternetActive) {
      state.isBToNormalTransitioning = false
      state.bToNormalAnim.snapTo(0f)
    }
    state.prevBInternetForTransition = derived.isBInternetActive
  }

  StageCinemaEffects(state, derived)
  StageSystemAndRiseEffects(state, derived)
}

@Composable
private fun StageCinemaEffects(
  state: StageStateHolder,
  derived: StageDerivedState,
) {
  val isIdlePanelOpen = state.systemBandOpen || state.framePanelOpen || state.frameAboutOpen ||
    state.frameHiddenAppsOpen || state.appsModalOpen || state.drawerMenuApp != null ||
    state.searchOpen || state.contextMenuApp != null || state.contentMenuItem != null ||
    state.castPanelItem != null || state.dockMoving
  val idleContext = CinemaIdlePolicy.fromStageState(
    prefsHydrated = state.prefsHydrated,
    firstHomeFrameSettled = derived.firstHomeFrameSettled,
    activityResumed = state.activityResumed,
    onboardingOpen = state.onboardingHostState.open,
    editStep = state.onboardingHostState.editStep,
    homeRiseComplete = state.onboardingHostState.homeRiseComplete,
    cinemaMode = state.cinemaMode,
    trailerOpen = state.trailerPlayerItem != null,
    isPanelOpen = isIdlePanelOpen,
    isEmptyFrameActive = derived.isEmptyFrameActive,
  )
  LaunchedEffect(state.firstFrameDrawn, state.onboardingHostState.homeRiseComplete) {
    if (state.firstFrameDrawn && state.onboardingHostState.homeRiseComplete && state.cinemaIdleTracker.onFirstFrameDrawn()) {
      state.idleInteractionSeq = state.cinemaIdleTracker.interactionSeq
    }
  }
  LaunchedEffect(idleContext, state.idleInteractionSeq) {
    val becameEligible = state.cinemaIdleTracker.syncEligibility(idleContext)
    if (becameEligible) {
      state.idleInteractionSeq = state.cinemaIdleTracker.interactionSeq
      Log.i(
        "FrameCinema",
        "idle timer armed delayMs=${CinemaIdlePolicy.timeoutMsFor(idleContext)} panel=${idleContext.isPanelOpen}",
      )
    }
    val trigger = awaitCinemaIdleTrigger(state.cinemaIdleTracker, idleContext) ?: return@LaunchedEffect
    val elapsedMs = SystemClock.elapsedRealtime() - state.cinemaIdleTracker.lastInteractionElapsedMs
    Log.i(
      "FrameCinema",
      "idle timer triggered elapsedMs=$elapsedMs timeoutMs=${trigger.timeoutMs} closePanels=${trigger.closePanels}",
    )
    triggerCinemaFromIdle(state, derived, trigger)
  }

  LaunchedEffect(state.cinemaMode, state.cinemaReturning) {
    if (!state.cinemaMode && !state.cinemaReturning) state.cinemaOnNowRedirect = false
  }

  // §8.16 Nothing heavy at the cut: while the trailer plays, prepare what snapping the cinema under the still
  // needs (zone placement analysis of the backdrop, clear-logo decode) so the cut itself only composes.
  val trailerFromHomeOpen = state.trailerPlayerItem != null && !state.trailerPlayerFromSearch
  LaunchedEffect(trailerFromHomeOpen, derived.currentReelItem?.id) {
    if (!trailerFromHomeOpen) return@LaunchedEffect
    val item = derived.currentReelItem?.takeIf(CinemaSequenceRules::isCinemaFrameItem) ?: return@LaunchedEffect
    var firstFrameAtMs = -1L
    while (true) {
      val played = state.trailerPlayerController.hasFirstFramePlayed
      if (played && firstFrameAtMs < 0L) firstFrameAtMs = SystemClock.elapsedRealtime()
      val since = if (firstFrameAtMs < 0L) 0L else SystemClock.elapsedRealtime() - firstFrameAtMs
      if (CinemaPrecomposeRules.canStart(true, played, since, true)) break
      delay(100L)
    }
    if (!state.cinemaPlacements.containsKey(item.id)) {
      state.cinemaPlacements[item.id] = state.cinemaZoneAnalyzer.getOrAnalyze(item)
    }
    item.logoPath?.takeIf { it.isNotBlank() }?.let { path ->
      if (state.clearLogoManager.getCached(path) == null) state.clearLogoManager.load(path)
    }
    // Compose the cinema layer for the current item, frozen (no loops, item unchanged), under the opaque player.
    if (state.cinemaMode || state.trailerPlayerController.stillShown) return@LaunchedEffect
    try {
      state.cinemaPrecomposed = true
      awaitCancellation()
    } finally {
      state.cinemaPrecomposed = false
    }
  }

  LaunchedEffect(state.cinemaMode, state.backdropDip.shownPath, state.backdropDip.alpha <= 0.001f) {
    if (state.cinemaMode) {
      state.cinemaDriftOffset = state.cinemaDriftTracker.onState(
        cinemaMode = true,
        shownPath = state.backdropDip.shownPath,
        isTransparent = state.backdropDip.alpha <= 0.001f,
      )
    } else {
      state.cinemaDriftTracker.reset()
    }
  }

  val latestCinemaInChannel by rememberUpdatedState(state.browseArea == BrowseArea.CHANNEL && state.channelApp != null)
  val latestChannelItems by rememberUpdatedState(derived.channelItems)
  val latestHomeItems by rememberUpdatedState(derived.homeItems)
  val latestChannelIndex by rememberUpdatedState(state.channelIndex)
  val latestHomeIndex by rememberUpdatedState(state.homeIndex)

  LaunchedEffect(state.cinemaMode) {
    if (!state.cinemaMode) return@LaunchedEffect
    while (isActive) {
      val leadMs = 1200L
      delay((FrameMotion.CINEMA_ADVANCE_MS - leadMs).coerceAtLeast(1000L))
      val inCh = latestCinemaInChannel
      val seq = CinemaSequenceRules.activeSequenceItems(inCh, latestHomeItems, latestChannelItems)
      if (seq.isEmpty()) break
      val curIdx = if (inCh) latestChannelIndex else latestHomeIndex
      val nextIdx = CinemaSequenceRules.nextCinemaFrameIndex(curIdx, seq) ?: break
      val nextItem = seq.getOrNull(nextIdx)
      if (nextItem != null) {
        if (!state.cinemaPlacements.containsKey(nextItem.id)) {
          state.cinemaPlacements[nextItem.id] = state.cinemaZoneAnalyzer.getOrAnalyze(nextItem)
        }
        state.clearLogoManager.prefetch(nextItem.logoPath)
      }
      delay(leadMs)
      if (!state.cinemaMode) break
      if (latestCinemaInChannel) {
        state.channelIndex = nextIdx
      } else if (latestHomeItems.isNotEmpty()) {
        state.homeIndex = nextIdx
      }
    }
  }

  LaunchedEffect(state.cinemaMode, state.reducedMotion) {
    if (state.cinemaMode) {
      state.prevCinemaMode = true
      state.cinemaReturning = false
      derived.currentReelItem?.takeIf(CinemaSequenceRules::isCinemaFrameItem)?.let { item ->
        if (!state.cinemaPlacements.containsKey(item.id)) {
          state.cinemaPlacements[item.id] = state.cinemaZoneAnalyzer.getOrAnalyze(item)
        }
        state.clearLogoManager.prefetch(item.logoPath)
      }
      return@LaunchedEffect
    }
    if (state.prevCinemaMode) {
      state.prevCinemaMode = false
      val immediate = state.suppressReturnHold || state.reducedMotion
      state.suppressReturnHold = false
      if (immediate) {
        state.cinemaReturning = false
      } else {
        state.cinemaReturning = true
        delay(FrameMotion.CINEMA_RETURN_UI_DELAY_MS)
        if (!state.cinemaMode && state.cinemaReturning) {
          state.cinemaReturning = false
          state.brandMarkReplayKey++
        }
      }
    }
  }

  val cinemaTargetPresentation = if (state.dockOpen) null else derived.presentation
  val cinemaTargetItem = cinemaTargetPresentation?.item?.takeIf(CinemaSequenceRules::isCinemaFrameItem)
  val cinemaTargetInChannel = state.browseArea == BrowseArea.CHANNEL && state.channelApp != null
  val cinemaTargetProviderNames = cinemaTargetPresentation?.providers?.map { it.name }
    ?.takeIf { it.isNotEmpty() }
    ?: if (cinemaTargetInChannel) listOfNotNull(state.channelApp?.name) else emptyList()
  val cinemaTargetWatched = cinemaTargetItem?.let { state.watchedOverlayIds[it.id] == true } ?: false

  LaunchedEffect(
    state.cinemaMode,
    state.cinemaPrecomposed,
    cinemaTargetItem,
    cinemaTargetProviderNames,
    cinemaTargetInChannel,
    state.channelApp,
    cinemaTargetWatched,
    derived.safeReelIndex,
    derived.activeReelItems.size,
    state.uiLanguage,
    state.reducedMotion,
  ) {
    updateDisplayedCinemaFrame(
      state = state,
      cinemaTargetItem = cinemaTargetItem,
      cinemaTargetProviderNames = cinemaTargetProviderNames,
      cinemaTargetInChannel = cinemaTargetInChannel,
      cinemaTargetWatched = cinemaTargetWatched,
    )
  }
}

@Composable
private fun StageSystemAndRiseEffects(
  state: StageStateHolder,
  derived: StageDerivedState,
) {
  val latestItemsById = rememberUpdatedState(derived.itemsById)
  val latestDrawerApps = rememberUpdatedState(derived.drawerApps)
  DisposableEffect(state.context) {
    val pkgReceiver = object : BroadcastReceiver() {
      override fun onReceive(ctx: Context?, intent: Intent?) {
        handleExternalPackageBroadcast(state, intent, latestDrawerApps.value)
      }
    }
    val filter = IntentFilter().apply {
      addAction(Intent.ACTION_PACKAGE_ADDED)
      addAction(Intent.ACTION_PACKAGE_REMOVED)
      addDataScheme("package")
    }
    state.context.registerReceiver(pkgReceiver, filter)
    onDispose {
      runCatching { state.context.unregisterReceiver(pkgReceiver) }
    }
  }

  StageDebugCmdEffect(state, derived)

  LaunchedEffect(state.onboardingHostState.open, state.trailerPlayerItem == null, state.windowFocusToken) {
    state.refreshTvPermission()
    if (!state.onboardingHostState.open && state.trailerPlayerItem == null) {
      delay(50L)
      withFrameNanos { }
      runCatching { state.rootFocusRequester.requestFocus() }
    }
  }

  DisposableEffect(state, state.onboardingHostState) {
    val host = state.onboardingHostState
    host.onEditPlatformsComplete = state::applyPlatformsEdit
    host.onEditLanguagesComplete = state::applyLanguagesEdit
    host.onEditTraktConnected = state::onTraktConnectedInEdit
    host.onEditTraktDisconnected = state::onTraktDisconnectedInEdit
    host.onEditPermissionComplete = state::onPermissionEditComplete
    onDispose {
      host.onEditPlatformsComplete = null
      host.onEditLanguagesComplete = null
      host.onEditTraktConnected = null
      host.onEditTraktDisconnected = null
      host.onEditPermissionComplete = null
    }
  }

  LaunchedEffect(state.fallbackMenuKeyToken) {
    if (state.fallbackMenuKeyToken <= 0) return@LaunchedEffect
    if (state.onboardingHostState.open || state.trailerPlayerItem != null) return@LaunchedEffect
    state.recordUserInteraction()
    if (state.cinemaMode) {
      state.exitCinemaMode()
    } else {
      state.handleStageMenuKey(
        currentReelItem = derived.currentReelItem,
        drawerApps = derived.drawerApps,
        visibleApps = derived.visibleApps,
        hoveredDockApp = derived.hoveredDockApp,
        isEmptyFrameActive = derived.isEmptyFrameActive,
      )
    }
    withFrameNanos { }
    runCatching { state.rootFocusRequester.requestFocus() }
  }

  LaunchedEffect(
    derived.activeOwnImageItem?.id,
    derived.activeOwnImageItem?.ownImageUrl,
    derived.activeOwnImageItem?.ownImageCropAspectRatio,
    state.networkRefreshToken,
  ) {
    val item = derived.activeOwnImageItem
    if (item == null || item.ownImageUrl.isNullOrBlank()) {
      state.activeOwnImageAssets = null
      return@LaunchedEffect
    }
    state.activeOwnImageAssets = state.backdropManager.loadOwnImage(
      url = item.ownImageUrl,
      centerCropAspectRatio = item.ownImageCropAspectRatio,
      requireGrayscale = true,
    )
  }

  val latestEmptyFrameActive by rememberUpdatedState(derived.isEmptyFrameActive)
  val latestCOwnImageActive by rememberUpdatedState(derived.isCOwnImageActive)
  val latestSettledBackdropPath by rememberUpdatedState(state.settledBackdropPath)
  LaunchedEffect(
    state.onboardingHostState.homeRisePending,
    state.onboardingHostState.introFinished,
  ) {
    if (!state.onboardingHostState.homeRisePending ||
      !state.onboardingHostState.introFinished ||
      state.onboardingHostState.homeReadyForRise
    ) {
      return@LaunchedEffect
    }
    state.holdDevelopForHomeRise = true
    state.homeRiseAlpha.snapTo(0f)
    snapshotFlow { state.prefsHydrated }.first { it }
    snapshotFlow {
      val emptyReady = latestEmptyFrameActive
      val ownReady = latestCOwnImageActive && state.activeOwnImageAssets != null
      val path = latestSettledBackdropPath
      val backdropReady = path.isNotBlank() &&
        state.readyBackdropPath == path &&
        (state.backdropDip.shownPath == null || (state.backdropDip.shownPath == path && state.backdropDip.alpha > 0f))
      emptyReady || ownReady || backdropReady
    }.first { it }
    withFrameNanos { }
    if (BuildConfig.DEBUG) {
      Log.i(
        "FrameIntro",
        "homeFirstFrame sinceProcStartMs=${SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime()}",
      )
    }
    state.onboardingHostState.homeReadyForRise = true
  }

  LaunchedEffect(
    state.onboardingHostState.homeRisePending,
    state.onboardingHostState.open,
    state.onboardingHostState.homeReadyForRise,
    state.reducedMotion,
  ) {
    if (!state.onboardingHostState.homeRisePending) {
      state.holdDevelopForHomeRise = false
      state.homeRiseAlpha.snapTo(1f)
      return@LaunchedEffect
    }
    if (state.onboardingHostState.open || !state.onboardingHostState.homeReadyForRise) {
      return@LaunchedEffect
    }
    if (BuildConfig.DEBUG) {
      Log.i(
        "FrameIntro",
        "homeRiseStart sinceProcStartMs=${SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime()}",
      )
    }
    state.holdDevelopForHomeRise = false
    if (state.reducedMotion) {
      state.homeRiseAlpha.snapTo(1f)
    } else {
      state.homeRiseAlpha.animateTo(
        targetValue = 1f,
        animationSpec = tween(
          durationMillis = FrameMotion.HOME_RISE_MS,
          easing = FrameMotion.Ease,
        ),
      )
    }
    state.onboardingHostState.homeRisePending = false
    state.onboardingHostState.homeRiseComplete = true
  }

  LaunchedEffect(derived.ownImageRectActive, state.cinemaMode) {
    if (derived.ownImageRectActive) {
      Log.i(STAGE_TAG, "Own image rect mode active cinema=${state.cinemaMode} (home<->cinema frame rect)")
    }
  }
  @Suppress("UNUSED_VARIABLE")
  val keepRef = latestItemsById
}

private fun runBootIntroCheckIfNeeded(state: StageStateHolder) {
  if (state.onboardingHostState.handledBootIntroCheck) return
  if (!state.persistedState.onboarded) {
    state.onboardingHostState.introOnly = false
    state.onboardingHostState.open = true
    state.onboardingHostState.handledBootIntroCheck = true
    return
  }
  val currentBootCount = runCatching {
    Settings.Global.getInt(state.context.contentResolver, Settings.Global.BOOT_COUNT, -1)
  }.getOrDefault(-1)
  val currentBootEpochMs = System.currentTimeMillis() - SystemClock.elapsedRealtime()
  val shouldPlay = shouldPlayIntroOnColdStart(
    IntroBootDecisionInput(
      onboarded = true,
      currentBootCount = currentBootCount,
      currentBootEpochMs = currentBootEpochMs,
      lastIntroBootCount = state.persistedState.lastIntroBootCount,
      lastIntroBootEpochMs = state.persistedState.lastIntroBootEpochMs,
    ),
  )
  if (shouldPlay) {
    if (!state.onboardingHostState.open) {
      Log.i("FrameIntro", "play reason=boot")
      state.coroutineScope.launch {
        state.framePreferences.markIntroPlayedForBoot(currentBootCount, currentBootEpochMs)
      }
      state.onboardingHostState.introOnly = true
      state.onboardingHostState.debugStepOverride = null
      state.onboardingHostState.debugGrantedOverride = null
      state.onboardingHostState.debugTimeOverrideSec = null
      state.onboardingHostState.debugReplayToken++
      state.onboardingHostState.open = true
    } else {
      state.onboardingHostState.introFinished = true
    }
  } else {
    state.onboardingHostState.introFinished = true
  }
  state.onboardingHostState.handledBootIntroCheck = true
}

private suspend fun hydrateInstalledAndCatalogApps(state: StageStateHolder) {
  val catalogAppsByPkg = state.liveCatalog.apps.associateBy { it.packageName }
  val (scannedLeanback, resolvedCatalogApps) = withContext(Dispatchers.IO) {
    val scanned = queryInstalledLeanbackApps(state.context, state.providerMapRepository, catalogAppsByPkg)
    val scannedIdSet = scanned.mapTo(mutableSetOf()) { it.id }
    val resolved = state.liveCatalog.apps.map { catApp ->
      val installed = catApp.id in scannedIdSet || isPackageInstalled(state.context, catApp.packageName)
      catApp.copy(installed = installed)
    }
    scanned to resolved
  }
  scannedLeanback.forEach { entry -> state.appsById[entry.id] = entry }
  val scannedIds = scannedLeanback.map { it.id }.toSet()
  resolvedCatalogApps.forEach { resolvedApp -> state.appsById[resolvedApp.id] = resolvedApp }

  if (!state.prefsHydrated) {
    state.appLocationsByPkg.clear()
    state.appLocationsByPkg.putAll(state.persistedState.appLocations)
    state.savedDockPositionsByPkg.clear()
    state.savedDockPositionsByPkg.putAll(state.persistedState.savedDockPositions)

    fun resolvePkgForId(id: String): String? =
      state.appsById[id]?.packageName ?: id.removePrefix("pkg:").takeIf { id.startsWith("pkg:") }

    val hadLegacyData = state.persistedState.legacyHiddenAppIdsOrder.isNotEmpty() ||
      state.persistedState.legacySavedHiddenPositions.isNotEmpty()
    state.persistedState.legacyHiddenAppIdsOrder.forEach { legacyId ->
      resolvePkgForId(legacyId)?.let { pkg -> state.appLocationsByPkg.putIfAbsent(pkg, AppLocation.DRAWER) }
    }
    state.persistedState.legacySavedHiddenPositions.forEach { (legacyId, pos) ->
      resolvePkgForId(legacyId)?.let { pkg -> state.savedDockPositionsByPkg.putIfAbsent(pkg, pos) }
    }
    if (hadLegacyData) {
      state.persistAppOrder(
        state.visibleAppIds,
        state.appLocationsByPkg.toMap(),
        state.savedDockPositionsByPkg.toMap(),
      )
    }
  }

  val selectedPlatforms = state.persistedState.selectedPlatformIds?.toSet()
  val savedVisible = if (!state.prefsHydrated) {
    state.persistedState.visibleAppIds
  } else {
    state.visibleAppIds.takeIf { it.isNotEmpty() }
  }
  val resolvedInstalledIds = resolveInstalledDockAppIds(state, scannedIds, scannedLeanback, savedVisible, selectedPlatforms)
  val uninstalledShowcaseIds = resolveUninstalledShowcaseIds(
    state,
    scannedIds,
    resolvedInstalledIds,
    savedVisible,
    selectedPlatforms,
  )

  val resolvedDockIds = (resolvedInstalledIds + uninstalledShowcaseIds).let { ids ->
    if (state.persistedState.visibleAppIds.isNullOrEmpty()) {
      DockOrderRules.initialOrder(ids, state.persistedState.selectedPlatformIds)
    } else {
      ids
    }
  }
  state.discoveredLeanbackIds = scannedIds
  state.visibleAppIds = resolvedDockIds
  state.appsCatalogVersion++

  if (!state.prefsHydrated) {
    state.prefsHydrated = true
  }
}

private fun resolveInstalledDockAppIds(
  state: StageStateHolder,
  scannedIds: Set<String>,
  scannedLeanback: List<AppEntry>,
  savedVisible: List<String>?,
  selectedPlatforms: Set<String>?,
): MutableList<String> {
  val resolvedInstalledIds = mutableListOf<String>()
  if (savedVisible != null) {
    for (id in savedVisible) {
      if (id !in scannedIds) continue
      val app = state.appsById[id] ?: continue
      val loc = state.appLocationsByPkg[app.packageName]
      if (loc == AppLocation.DRAWER || loc == AppLocation.HIDDEN) continue
      val mapEntry = state.providerMapRepository.byPackage[app.packageName]
      if (mapEntry != null && !mapEntry.hasLogo && !mapEntry.aggregator) continue
      if (mapEntry?.isSetupPlatform == true && selectedPlatforms != null &&
        mapEntry.id !in selectedPlatforms && loc != AppLocation.DOCK
      ) {
        continue
      }
      if (id !in resolvedInstalledIds) resolvedInstalledIds += id
    }
  } else {
    for (app in state.liveCatalog.apps) {
      if (app.id !in scannedIds) continue
      val loc = state.appLocationsByPkg[app.packageName]
      if (loc == AppLocation.DRAWER || loc == AppLocation.HIDDEN) continue
      if (state.isDockEligibleByRule(app.packageName, selectedPlatforms) && app.id !in resolvedInstalledIds) {
        resolvedInstalledIds += app.id
      }
    }
  }
  for (app in scannedLeanback) {
    if (app.id in resolvedInstalledIds) continue
    val loc = state.appLocationsByPkg[app.packageName]
    if (loc == AppLocation.HIDDEN) continue
    val effectiveLoc = loc
      ?: if (state.isDockEligibleByRule(app.packageName, selectedPlatforms)) AppLocation.DOCK else AppLocation.DRAWER
    if (effectiveLoc == AppLocation.DOCK) {
      resolvedInstalledIds += app.id
    }
  }
  return resolvedInstalledIds
}

private fun resolveUninstalledShowcaseIds(
  state: StageStateHolder,
  scannedIds: Set<String>,
  resolvedInstalledIds: List<String>,
  savedVisible: List<String>?,
  selectedPlatforms: Set<String>?,
): MutableList<String> {
  val uninstalledShowcaseIds = mutableListOf<String>()
  if (savedVisible != null) {
    for (id in savedVisible) {
      if (id in scannedIds || id in resolvedInstalledIds) continue
      val app = state.appsById[id] ?: continue
      val mapEntry = state.providerMapRepository.byPackage[app.packageName]
      if (mapEntry?.isSetupPlatform == true && selectedPlatforms != null && mapEntry.id !in selectedPlatforms) {
        continue
      }
      if (mapEntry != null && (mapEntry.operator || !mapEntry.hasLogo)) {
        continue
      }
      if (app.aggregator || state.appLocationsByPkg[app.packageName] == AppLocation.HIDDEN ||
        state.appLocationsByPkg[app.packageName] == AppLocation.DRAWER
      ) {
        continue
      }
      uninstalledShowcaseIds += id
    }
  }
  state.liveCatalog.apps
    .filter { catApp ->
      val mapEntry = state.providerMapRepository.byPackage[catApp.packageName]
      val allowedBySelection = mapEntry?.isSetupPlatform != true || selectedPlatforms == null || catApp.id in selectedPlatforms
      val allowedUninstalled = mapEntry == null || (!mapEntry.operator && mapEntry.hasLogo)
      catApp.id !in scannedIds &&
        !catApp.aggregator &&
        allowedBySelection &&
        allowedUninstalled &&
        catApp.id !in uninstalledShowcaseIds &&
        state.appLocationsByPkg[catApp.packageName] != AppLocation.HIDDEN &&
        state.appLocationsByPkg[catApp.packageName] != AppLocation.DRAWER
    }
    .sortedBy { it.displayPriority }
    .forEach { uninstalledShowcaseIds += it.id }
  return uninstalledShowcaseIds
}

private suspend fun analyzeStageLogoProfiles(
  state: StageStateHolder,
  visibleApps: List<AppEntry>,
  firstFrameProviderIds: List<String>,
) {
  val allTargets = buildList {
    for (app in state.appsById.values) {
      val resolvedLogoPath = app.logoPath ?: state.providerMapRepository.byPackage[app.packageName]?.logoPath
      add(Triple(app.id, resolvedLogoPath, app.packageName))
    }
    val region = state.liveCatalogRepository.systemRegionCode()
    for (entry in state.providerMapRepository.entries) {
      if (none { it.first == entry.id }) {
        add(Triple(entry.id, entry.logoPath, entry.packageNameForRegion(region)))
      }
    }
  }
  val byId = allTargets.associateBy { it.first }
  val dockIds = visibleApps.map { it.id }
  val order = LogoSlotRules.analysisOrder(dockIds, firstFrameProviderIds, allTargets.map { it.first })
  val priorityIds = order.take(LogoSlotRules.priorityCount(dockIds, firstFrameProviderIds))
  val limiter = Semaphore(LogoSlotRules.BACKGROUND_PARALLELISM)

  suspend fun analyzeOne(id: String) {
    val (_, path, packageName) = byId[id] ?: run {
      // Not an app or a provider-map entry: nothing to analyse, so no logo exists.
      if (state.appsById.isNotEmpty()) state.logoNoneIds.add(id)
      return
    }
    if (state.logoProfiles.containsKey(id) || id in state.logoNoneIds) return
    val profile = limiter.withPermit { state.logoAnalyzer.getOrAnalyze(id, path, packageName) }
    if (profile != null) {
      state.logoProfiles[id] = profile
      Log.i(
        STAGE_TAG,
        "Rule §9.1 LogoProfile[$id]: src=${profile.source} ar=${"%.2f".format(profile.aspectRatio)} " +
          "dockH=${"%.1f".format(profile.dockHeightPx)}px cov=${"%.2f".format(profile.coverage)} twoTone=${profile.twoTone}",
      )
    } else {
      state.logoNoneIds.add(id)
    }
  }

  coroutineScope {
    // Dock apps and the first frame's provider row first, so the first home frame never shows names for logos.
    priorityIds.map { id -> async { analyzeOne(id) } }.awaitAll()
    state.priorityLogosReady = true
    state.liveCatalogRepository.prepQueue.awaitIdleGate()
    order.drop(priorityIds.size).map { id -> async { analyzeOne(id) } }.awaitAll()
  }
  val analyzedIds = state.logoProfiles.keys.sorted().joinToString()
  Log.i(STAGE_TAG, "Rule §9.1 analyzed ${state.logoProfiles.size} logo profiles: [$analyzedIds]")
  if (state.prefsHydrated) {
    val dockSummary = visibleApps.joinToString(", ") { app ->
      val src = state.logoProfiles[app.id]?.source ?: LogoSource.AD
      "${app.name}->$src"
    }
    Log.i(STAGE_TAG, "Rule §9.1 dock logo sources: $dockSummary")
  }
}

private fun triggerCinemaFromIdle(
  state: StageStateHolder,
  derived: StageDerivedState,
  trigger: CinemaIdleDecision.EnterCinema,
) {
  if (trigger.closePanels) {
    if (state.onboardingHostState.open && state.onboardingHostState.editStep != null) {
      state.onboardingHostState.onEditIdleClose?.invoke()
      if (state.onboardingHostState.open && state.onboardingHostState.editStep != null) {
        state.onboardingHostState.closeEditMode()
      }
    }
    if (state.dockMoving) {
      state.preMoveVisibleAppIds?.let { state.visibleAppIds = it }
      state.preMoveVisibleAppIds = null
      state.dockMoving = false
    }
    state.contextMenuApp = null
    state.contentMenuItem = null
    state.castPanelItem = null
    state.savedCastItemForSearch = null
    if (app.frame.launcher.domain.rules.CinemaReturnRules.shouldPreserveSearchOnCinemaStart(
        closePanels = true,
        searchOpen = state.searchOpen,
      )
    ) {
      state.savedSearchForCinemaReturn = true
      state.searchOpen = false
      state.searchResultHoldActive = false
    }
    state.appsModalOpen = false
    state.drawerMenuApp = null
    state.appsHoldActive = false
    state.systemBandOpen = false
    state.framePanelOpen = false
    state.frameAboutOpen = false
    state.frameHiddenAppsOpen = false
    state.dockOpen = false
  }
  val target = if (state.dockOpen) derived.hoveredDockApp else null
  val targetChannelItems = if (target != null) {
    (state.channelOrderMap[target.id] ?: target.itemIds)
      .mapNotNull { state.resolveEffectiveItem(derived.itemsById[it], derived.netflixThirdItemId) }
  } else {
    emptyList()
  }
  val tmdbPlatformIds = CinemaSequenceRules.tmdbPlatformIds(state.providerMapRepository.entries)
  val activeApp = target ?: state.channelApp.takeIf { state.browseArea == BrowseArea.CHANNEL }
  val activeItems = if (target != null) targetChannelItems else derived.channelItems
  val usesNow = CinemaSequenceRules.idleCinemaSource(activeApp, activeItems, tmdbPlatformIds) ==
    CinemaSequenceRules.IdleCinemaSource.NOW
  val nowStartIndex = CinemaSequenceRules.firstCinemaFrameIndex(state.homeIndex, derived.homeItems)
  val nowAvailable = !derived.isBInternetActive && nowStartIndex != null
  val channelStartIndex = when {
    usesNow -> null
    target != null && targetChannelItems.isNotEmpty() ->
      CinemaSequenceRules.firstCinemaFrameIndex(state.dockPreviewSubIndex % targetChannelItems.size, targetChannelItems)
    state.browseArea == BrowseArea.CHANNEL && state.channelApp != null ->
      CinemaSequenceRules.firstCinemaFrameIndex(state.channelIndex, derived.channelItems)
    else -> null
  }
  val canStart = when {
    state.dockOpen && target != null ->
      !derived.isBInternetActive &&
        CinemaSequenceRules.canStartCinemaFromDock(
          target,
          targetChannelItems,
          derived.activeReelItems,
          derived.homeItems,
          tmdbPlatformIds,
        )
    usesNow -> nowAvailable
    state.browseArea == BrowseArea.CHANNEL && state.channelApp != null ->
      !derived.isBInternetActive && channelStartIndex != null
    else -> nowAvailable
  }
  if (canStart) {
    if (!usesNow && state.dockOpen && target != null && channelStartIndex != null) {
      state.channelApp = target
      state.channelIndex = channelStartIndex
      state.browseArea = BrowseArea.CHANNEL
    } else if (!usesNow && state.browseArea == BrowseArea.CHANNEL && state.channelApp != null && channelStartIndex != null) {
      state.channelIndex = channelStartIndex
    } else if (!usesNow && nowStartIndex != null) {
      state.homeIndex = nowStartIndex
    }
    if (state.dockOpen) {
      state.dockOpen = false
    }
    if (usesNow) {
      state.redirectActiveSequenceToNow()
      if (nowStartIndex != null) state.homeIndex = nowStartIndex
    }
    state.suppressReturnHold = false
    state.cinemaReturning = false
    state.cinemaMode = true
  } else {
    Log.i("FrameCinema", "idle: no frames (rest not implemented)")
  }
}

private suspend fun updateDisplayedCinemaFrame(
  state: StageStateHolder,
  cinemaTargetItem: MediaItem?,
  cinemaTargetProviderNames: List<String>,
  cinemaTargetInChannel: Boolean,
  cinemaTargetWatched: Boolean,
) {
  if (!state.cinemaMode && state.cinemaPrecomposed && cinemaTargetItem != null) {
    // §8.16 frozen layer: slate and logo of the current item are composed, hidden (cinemaReady stays false).
    state.cinemaReady = false
    state.displayedCinemaFrame = DisplayedCinemaFrame(
      item = cinemaTargetItem,
      providerNames = cinemaTargetProviderNames,
      inChannel = cinemaTargetInChannel,
      channelApp = state.channelApp,
      isWatched = cinemaTargetWatched,
      placement = state.cinemaPlacements[cinemaTargetItem.id],
      logoPair = cinemaTargetItem.logoPath?.takeIf { it.isNotBlank() }?.let { state.clearLogoManager.getCached(it) },
    )
    return
  }
  if (!state.cinemaMode || cinemaTargetItem == null) {
    state.cinemaReady = false
    if (!state.cinemaMode) {
      delay(if (state.reducedMotion) 0L else 420L)
      if (!state.cinemaMode) state.displayedCinemaFrame = null
    }
    return
  }
  val item = cinemaTargetItem
  val hadPreviousReady = state.cinemaReady && state.displayedCinemaFrame != null
  state.cinemaReady = false
  if (!hadPreviousReady) {
    state.displayedCinemaFrame = DisplayedCinemaFrame(
      item = item,
      providerNames = cinemaTargetProviderNames,
      inChannel = cinemaTargetInChannel,
      channelApp = state.channelApp,
      isWatched = cinemaTargetWatched,
      placement = state.cinemaPlacements[item.id],
      logoPair = item.logoPath?.takeIf { it.isNotBlank() }?.let { state.clearLogoManager.getCached(it) },
    )
  }
  val minSwapWaitMs = when {
    state.reducedMotion -> 0L
    hadPreviousReady -> 620L
    else -> 0L
  }
  val startMs = SystemClock.uptimeMillis()
  val placement = state.cinemaPlacements[item.id] ?: state.cinemaZoneAnalyzer.getOrAnalyze(item).also {
    state.cinemaPlacements[item.id] = it
  }
  val logoPair = if (!item.logoPath.isNullOrBlank()) {
    state.clearLogoManager.getCached(item.logoPath) ?: state.clearLogoManager.load(item.logoPath)
  } else {
    null
  }
  val remain = minSwapWaitMs - (SystemClock.uptimeMillis() - startMs)
  if (remain > 0L) delay(remain)
  if (!state.cinemaMode) return

  state.displayedCinemaFrame = DisplayedCinemaFrame(
    item = item,
    providerNames = cinemaTargetProviderNames,
    inChannel = cinemaTargetInChannel,
    channelApp = state.channelApp,
    isWatched = cinemaTargetWatched,
    placement = placement,
    logoPair = logoPair,
  )
  withFrameNanos { }
  if (state.cinemaMode) {
    state.cinemaReady = true
  }
}

private fun handleExternalPackageBroadcast(
  state: StageStateHolder,
  intent: Intent?,
  currentDrawerApps: List<AppEntry>,
) {
  val action = intent?.action ?: return
  val pkgName = intent.data?.schemeSpecificPart ?: return
  if (pkgName == state.context.packageName || pkgName == PLAY_STORE_PACKAGE) return
  if (intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)) return
  when (action) {
    Intent.ACTION_PACKAGE_ADDED -> {
      val pm = state.context.packageManager
      val hasLeanback = pm.getLeanbackLaunchIntentForPackage(pkgName) != null
      val isSideloadedLauncher = !hasLeanback &&
        pm.getLaunchIntentForPackage(pkgName) != null &&
        runCatching {
          isUserInstalledAppFlags(pm.getApplicationInfo(pkgName, 0).flags)
        }.getOrDefault(false)
      if (!hasLeanback && !isSideloadedLauncher) return
      val known = state.appsById.values.firstOrNull { it.packageName == pkgName }
      val entry = known ?: run {
        val provider = state.providerMapRepository.byPackage[pkgName]
        val label = runCatching {
          val appInfo = pm.getApplicationInfo(pkgName, 0)
          pm.getApplicationLabel(appInfo).toString()
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: provider?.name ?: pkgName
        AppEntry(
          id = "pkg:$pkgName",
          name = label,
          role = LiveDataRules.ROLE_APP,
          packageName = pkgName,
          logoPath = provider?.logoPath,
          aggregator = provider?.aggregator ?: false,
          itemIds = emptyList(),
        )
      }
      state.handleInstalledPackage(entry)
    }
    Intent.ACTION_PACKAGE_REMOVED -> {
      state.onExternalPackageRemoved(pkgName) { idSet ->
        currentDrawerApps.count { it.id !in idSet }
      }
    }
  }
}
