package app.frame.launcher.ui.stage

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.core.content.ContextCompat
import app.frame.launcher.BuildConfig
import app.frame.launcher.R
import app.frame.launcher.data.SystemBandAction
import app.frame.launcher.data.tmdb.TmdbClient
import app.frame.launcher.domain.rules.CinemaSequenceRules
import app.frame.launcher.domain.rules.ContentMenuRules
import app.frame.launcher.domain.rules.DockOrderRules
import app.frame.launcher.domain.rules.FramePanelRules
import app.frame.launcher.domain.rules.FramePanelSection
import app.frame.launcher.ui.screensaver.ScreensaverRules
import app.frame.launcher.ui.theme.SUB12_SCALE_MULTIPLIER
import app.frame.launcher.ui.theme.runtimeSub12ScaleMultiplier
import app.frame.launcher.ui.theme.runtimeTypeScaleMultiplier
import java.util.Locale
import kotlinx.coroutines.launch

@Composable
internal fun StageDebugCmdEffect(
  state: StageStateHolder,
  derived: StageDerivedState,
) {
  if (!BuildConfig.DEBUG && !BuildConfig.MEASURE_CMDS) return
  val latestDerived = rememberUpdatedState(derived)
  DisposableEffect(Unit) {
    val receiver = object : BroadcastReceiver() {
      override fun onReceive(ctx: Context?, intent: Intent?) {
        if (intent == null) return
        handleStageDebugCommand(state, latestDerived.value, intent)
      }
    }
    ContextCompat.registerReceiver(
      state.context,
      receiver,
      IntentFilter(ACTION_DEBUG_CMD),
      ContextCompat.RECEIVER_EXPORTED,
    )
    onDispose {
      runCatching { state.context.unregisterReceiver(receiver) }
    }
  }
}

private fun handleStageDebugCommand(
  state: StageStateHolder,
  derived: StageDerivedState,
  intent: Intent,
) {
  val cmd = intent.getStringExtra("cmd") ?: return
  if (!BuildConfig.DEBUG && cmd != "onb") return
  state.recordUserInteraction()
  when (cmd) {
    "home", "goto", "dock", "channel", "cinema", "system", "frame", "about", "menu", "apps", "search" ->
      handleNavigationDebugCmd(state, derived, cmd, intent)
    "hide", "restore", "dockmove", "newapp", "sync" ->
      handleAppDockDebugCmd(state, derived, cmd, intent)
    "grain", "onb", "typescale", "err", "trailer", "cmenu", "cast", "region", "dreamrest", "reset" ->
      handleSystemAndStateDebugCmd(state, derived, cmd, intent)
  }
}

private fun handleNavigationDebugCmd(
  state: StageStateHolder,
  derived: StageDerivedState,
  cmd: String,
  intent: Intent,
) {
  when (cmd) {
    "home" -> {
      state.exitCinemaMode(immediate = true)
      state.dockOpen = false
      state.systemBandOpen = false
      state.framePanelOpen = false
      state.appsModalOpen = false
      state.searchOpen = false
      state.contextMenuApp = null
      state.contentMenuItem = null
      state.castPanelItem = null
      state.dockMoving = false
      state.browseArea = BrowseArea.HOME
      state.channelApp = null
      state.homeIndex = 0
      state.buttonCornerReplayKey++
      Log.i(STAGE_TAG, "DEBUG_CMD home -> nuvio0")
    }
    "goto" -> {
      val id = intent.getStringExtra("id") ?: return
      val idx = derived.homeItems.indexOfFirst { it.id == id }
      state.exitCinemaMode(immediate = true)
      state.dockOpen = false
      state.systemBandOpen = false
      state.framePanelOpen = false
      state.appsModalOpen = false
      state.searchOpen = false
      state.contextMenuApp = null
      state.contentMenuItem = null
      state.castPanelItem = null
      state.dockMoving = false
      if (idx >= 0) {
        state.browseArea = BrowseArea.HOME
        state.channelApp = null
        state.homeIndex = idx
      } else {
        val app = resolvePrimaryApp(derived.itemsById[id], derived.visibleApps)
        if (app != null) {
          state.browseArea = BrowseArea.CHANNEL
          state.channelApp = app
          state.channelIndex = app.itemIds.indexOf(id).coerceAtLeast(0)
        }
      }
      state.buttonCornerReplayKey++
      Log.i(STAGE_TAG, "DEBUG_CMD goto id=$id")
    }
    "dock" -> {
      val appId = intent.getStringExtra("app") ?: "mubi"
      val idx = derived.visibleApps.indexOfFirst { it.id == appId }
      state.exitCinemaMode(immediate = true)
      state.systemBandOpen = false
      state.framePanelOpen = false
      state.appsModalOpen = false
      state.searchOpen = false
      state.contextMenuApp = null
      state.dockMoving = false
      state.dockPreviewSubIndex = 0
      state.dockOpen = true
      state.dockIndex = if (idx >= 0) idx else 0
      Log.i(STAGE_TAG, "DEBUG_CMD dock app=$appId idx=${state.dockIndex}")
    }
    "channel" -> {
      val appId = intent.getStringExtra("app") ?: "mubi"
      val itemIdx = intent.getIntExtra("index", 1)
      val app = state.appsById[appId] ?: return
      state.exitCinemaMode(immediate = true)
      state.dockOpen = false
      state.systemBandOpen = false
      state.framePanelOpen = false
      state.appsModalOpen = false
      state.searchOpen = false
      state.contextMenuApp = null
      state.browseArea = BrowseArea.CHANNEL
      state.channelApp = app
      state.channelIndex = itemIdx.coerceIn(0, (app.itemIds.size - 1).coerceAtLeast(0))
      state.buttonCornerReplayKey++
      Log.i(STAGE_TAG, "DEBUG_CMD channel app=$appId itemIdx=${state.channelIndex}")
    }
    "cinema" -> handleCinemaDebugCmd(state, derived, intent)
    "system" -> {
      state.exitCinemaMode(immediate = true)
      state.dockOpen = false
      state.appsModalOpen = false
      state.searchOpen = false
      state.contextMenuApp = null
      state.systemIndex = intent.getIntExtra("index", 0).coerceIn(0, (state.systemItems.size - 1).coerceAtLeast(0))
      state.framePanelOpen = false
      state.frameAboutOpen = false
      state.framePanelIndex = 0
      state.systemBandOpen = true
      Log.i(STAGE_TAG, "DEBUG_CMD system index=${state.systemIndex}")
    }
    "frame" -> {
      state.exitCinemaMode(immediate = true)
      state.dockOpen = false
      state.appsModalOpen = false
      state.searchOpen = false
      state.contextMenuApp = null
      state.contentMenuItem = null
      state.castPanelItem = null
      state.dockMoving = false
      state.refreshTvPermission()
      val frameIdx = state.systemItems.indexOfFirst { it.action == SystemBandAction.FRAME }
      state.systemIndex = if (frameIdx >= 0) {
        frameIdx
      } else {
        (state.systemItems.size - 1).coerceAtLeast(0)
      }
      val rows = state.framePanelRows()
      state.framePanelIndex = FramePanelRules.clampRowIndex(intent.getIntExtra("row", 0), rows)
      state.frameAboutOpen = intent.getBooleanExtra("about", false)
      state.systemBandOpen = true
      state.framePanelOpen = true
      Log.i(STAGE_TAG, "DEBUG_CMD frame index=${state.systemIndex} row=${state.framePanelIndex} about=${state.frameAboutOpen}")
    }
    "about" -> {
      state.exitCinemaMode(immediate = true)
      state.dockOpen = false
      state.appsModalOpen = false
      state.searchOpen = false
      state.contextMenuApp = null
      state.contentMenuItem = null
      state.castPanelItem = null
      state.dockMoving = false
      state.refreshTvPermission()
      val frameIdx = state.systemItems.indexOfFirst { it.action == SystemBandAction.FRAME }
      state.systemIndex = if (frameIdx >= 0) {
        frameIdx
      } else {
        (state.systemItems.size - 1).coerceAtLeast(0)
      }
      val rows = state.framePanelRows()
      state.framePanelIndex = rows.indexOf(FramePanelSection.ABOUT).coerceAtLeast(0)
      state.frameAboutOpen = true
      state.systemBandOpen = true
      state.framePanelOpen = true
      Log.i(STAGE_TAG, "DEBUG_CMD about index=${state.systemIndex}")
    }
    "menu" -> {
      val appId = intent.getStringExtra("app") ?: "mubi"
      val idx = derived.visibleApps.indexOfFirst { it.id == appId }
      val target = if (idx >= 0) derived.visibleApps[idx] else derived.visibleApps.firstOrNull()
      state.exitCinemaMode(immediate = true)
      state.systemBandOpen = false
      state.framePanelOpen = false
      state.appsModalOpen = false
      state.searchOpen = false
      state.dockOpen = true
      state.dockMoving = false
      state.dockPreviewSubIndex = 0
      state.dockIndex = if (idx >= 0) idx else 0
      state.contextMenuApp = target
      state.contextMenuIndex = intent.getIntExtra("row", 0).coerceIn(0, SEARCH_MENU_OPTIONS.lastIndex)
      Log.i(STAGE_TAG, "DEBUG_CMD menu app=$appId")
    }
    "apps" -> {
      state.exitCinemaMode(immediate = true)
      state.dockOpen = false
      state.searchOpen = false
      state.contextMenuApp = null
      state.openAppsModal(fromDock = false)
      if (intent.getBooleanExtra("add", false)) {
        state.appsModalIndex = derived.drawerApps.size
      }
      Log.i(STAGE_TAG, "DEBUG_CMD apps index=${state.appsModalIndex}")
    }
    "search" -> {
      val q = intent.getStringExtra("query") ?: ""
      val inRes = intent.getBooleanExtra("results", false)
      state.exitCinemaMode(immediate = true)
      state.systemBandOpen = false
      state.framePanelOpen = false
      state.appsModalOpen = false
      state.contextMenuApp = null
      state.dockOpen = true
      state.dockIndex = -1
      state.dockPreviewSubIndex = 0
      state.openSearch(null)
      state.searchQuery = q
      state.searchZone = if (inRes && q.isNotBlank()) SearchZone.RESULTS else SearchZone.KEYBOARD
      Log.i(STAGE_TAG, "DEBUG_CMD search query='$q' results=$inRes")
    }
  }
}

private fun handleCinemaDebugCmd(
  state: StageStateHolder,
  derived: StageDerivedState,
  intent: Intent,
) {
  val advance = intent.getBooleanExtra("advance", false)
  state.dockOpen = false
  state.systemBandOpen = false
  state.framePanelOpen = false
  state.frameAboutOpen = false
  state.framePanelIndex = 0
  state.appsModalOpen = false
  state.searchOpen = false
  state.contextMenuApp = null
  if (advance) {
    val tmdbPlatformIds = CinemaSequenceRules.tmdbPlatformIds(state.providerMapRepository.entries)
    val inEligibleChannel = state.browseArea == BrowseArea.CHANNEL &&
      CinemaSequenceRules.idleCinemaSource(state.channelApp, derived.channelItems, tmdbPlatformIds) ==
      CinemaSequenceRules.IdleCinemaSource.ACTIVE_SEQUENCE
    if (inEligibleChannel) {
      val nextIdx = CinemaSequenceRules.nextCinemaFrameIndex(state.channelIndex, derived.channelItems) ?: return
      val nextItem = derived.channelItems[nextIdx]
      state.coroutineScope.launch {
        if (!state.cinemaPlacements.containsKey(nextItem.id)) {
          state.cinemaPlacements[nextItem.id] = state.cinemaZoneAnalyzer.getOrAnalyze(nextItem)
        }
        state.clearLogoManager.prefetch(nextItem.logoPath)
        state.enterCinemaMode(derived.activeReelItems, derived.currentReelItem, derived.homeItems)
        state.channelIndex = nextIdx
      }
    } else if (derived.homeItems.isNotEmpty()) {
      val nextIdx = CinemaSequenceRules.nextCinemaFrameIndex(state.homeIndex, derived.homeItems) ?: return
      val nextItem = derived.homeItems[nextIdx]
      state.coroutineScope.launch {
        if (!state.cinemaPlacements.containsKey(nextItem.id)) {
          state.cinemaPlacements[nextItem.id] = state.cinemaZoneAnalyzer.getOrAnalyze(nextItem)
        }
        state.clearLogoManager.prefetch(nextItem.logoPath)
        state.enterCinemaMode(derived.activeReelItems, derived.currentReelItem, derived.homeItems)
        state.homeIndex = nextIdx
      }
    }
  } else {
    if (intent.getBooleanExtra("home", false)) {
      state.browseArea = BrowseArea.HOME
      state.channelApp = null
      state.homeIndex = 0
    }
    state.enterCinemaMode(derived.activeReelItems, derived.currentReelItem, derived.homeItems)
  }
  Log.i(STAGE_TAG, "DEBUG_CMD cinema=true advance=$advance")
}

private fun handleAppDockDebugCmd(
  state: StageStateHolder,
  derived: StageDerivedState,
  cmd: String,
  intent: Intent,
) {
  when (cmd) {
    "hide" -> {
      val appId = intent.getStringExtra("app") ?: state.visibleAppIds.firstOrNull()
      val app = appId?.let { state.appsById[it] }
      if (app != null) {
        state.exitCinemaMode(immediate = true)
        state.systemBandOpen = false
        state.framePanelOpen = false
        state.appsModalOpen = false
        state.drawerMenuApp = null
        state.searchOpen = false
        state.contextMenuApp = null
        state.dockMoving = false
        state.dockOpen = true
        state.dockIndex = state.visibleAppIds.indexOf(app.id).coerceAtLeast(0)
        state.moveDockAppToDrawer(app)
      }
      Log.i(STAGE_TAG, "DEBUG_CMD hide app=$appId")
    }
    "restore" -> {
      val appId = intent.getStringExtra("app")
      val app = appId?.let { state.appsById[it] } ?: derived.drawerApps.firstOrNull()
      if (app != null) {
        state.moveDrawerAppToDock(app, derived.drawerApps.size)
      }
      Log.i(STAGE_TAG, "DEBUG_CMD restore app=$appId")
    }
    "dockmove" -> {
      val appId = intent.getStringExtra("app")
      val idx = if (appId != null) state.visibleAppIds.indexOf(appId) else state.dockIndex.coerceAtLeast(0)
      if (idx in state.visibleAppIds.indices) {
        state.exitCinemaMode(immediate = true)
        state.systemBandOpen = false
        state.framePanelOpen = false
        state.appsModalOpen = false
        state.drawerMenuApp = null
        state.searchOpen = false
        state.contextMenuApp = null
        state.dockOpen = true
        state.dockIndex = idx
        val moving = intent.getBooleanExtra("moving", true)
        if (moving && !state.dockMoving) {
          state.preMoveVisibleAppIds = state.visibleAppIds
        }
        state.dockMoving = moving
        val d = intent.getIntExtra("delta", 0)
        if (d != 0) {
          val target = (idx + d).coerceIn(0, state.visibleAppIds.lastIndex)
          if (target != idx) {
            val mutable = state.visibleAppIds.toMutableList()
            val moved = mutable.removeAt(idx)
            mutable.add(target, moved)
            state.visibleAppIds = mutable
            state.dockIndex = target
            if (!moving) {
              state.persistAppOrder(mutable, state.appLocationsByPkg.toMap(), state.savedDockPositionsByPkg.toMap())
            }
          }
        }
      }
      Log.i(STAGE_TAG, "DEBUG_CMD dockmove app=$appId moving=${state.dockMoving} idx=${state.dockIndex}")
    }
    "newapp" -> state.installNextDemoApp()
    "sync" -> {
      state.coroutineScope.launch {
        state.liveCatalogRepository.syncNow(force = true)
      }
      Log.i(STAGE_TAG, "DEBUG_CMD sync triggered")
    }
  }
}

private fun handleSystemAndStateDebugCmd(
  state: StageStateHolder,
  derived: StageDerivedState,
  cmd: String,
  intent: Intent,
) {
  when (cmd) {
    "grain" -> {
      state.onboardingHostState.grainShiftEnabled = intent.getBooleanExtra("shift", true)
      Log.i(STAGE_TAG, "DEBUG_CMD grainShiftEnabled=${state.onboardingHostState.grainShiftEnabled}")
    }
    "onb" -> handleOnbDebugCmd(state, intent)
    "typescale" -> {
      if (intent.hasExtra("scale")) {
        runtimeTypeScaleMultiplier = intent.getFloatExtra("scale", 1.15f).coerceIn(0.8f, 1.8f)
      }
      if (intent.hasExtra("sub12")) {
        runtimeSub12ScaleMultiplier = intent.getFloatExtra("sub12", SUB12_SCALE_MULTIPLIER).coerceIn(0.8f, 1.8f)
      }
      state.debugToastMessage = state.resources.getString(
        R.string.debug_toast_type_scale,
        runtimeTypeScaleMultiplier,
        runtimeSub12ScaleMultiplier,
      )
      Log.i(STAGE_TAG, "DEBUG_CMD typescale scale=$runtimeTypeScaleMultiplier sub12=$runtimeSub12ScaleMultiplier")
    }
    "err" -> {
      val rawState = intent.getStringExtra("state")?.trim()?.lowercase(Locale.ENGLISH)
      val parsed = when (rawState) {
        "none", "normal" -> DebugErrState.NONE
        "a" -> DebugErrState.A
        "b" -> DebugErrState.B
        "b2" -> DebugErrState.B2
        "c" -> DebugErrState.C
        "cposter", "c-poster" -> DebugErrState.CPOSTER
        else -> null
      }
      if (parsed != null) {
        state.applyDebugErrState(parsed, derived.homeItems.size)
        Log.i(STAGE_TAG, "DEBUG_CMD err state=$parsed")
      } else {
        Log.w(STAGE_TAG, "DEBUG_CMD err unknown state='$rawState'")
      }
    }
    "trailer" -> {
      val fromSearch = state.searchOpen && state.searchZone == SearchZone.RESULTS
      val target = when {
        fromSearch -> derived.focusedSearchItem
        state.dockOpen -> derived.hoveredDockPreviewItem ?: derived.currentReelItem
        else -> derived.currentReelItem
      }
      state.exitCinemaMode(immediate = true)
      state.systemBandOpen = false
      state.framePanelOpen = false
      state.appsModalOpen = false
      state.contextMenuApp = null
      state.contentMenuItem = null
      state.castPanelItem = null
      state.dockMoving = false
      val launched = target?.let { state.launchTrailer(it, fromSearch = fromSearch) } == true
      Log.i(STAGE_TAG, "DEBUG_CMD trailer item=${target?.id} fromSearch=$fromSearch launched=$launched")
    }
    "cmenu" -> {
      val target = derived.currentReelItem
      state.exitCinemaMode(immediate = true)
      state.dockOpen = false
      state.systemBandOpen = false
      state.framePanelOpen = false
      state.appsModalOpen = false
      state.searchOpen = false
      state.contextMenuApp = null
      state.castPanelItem = null
      state.dockMoving = false
      if (target != null && ContentMenuRules.isFilmOrSeries(target) && state.buildContentMenuOptions(target).isNotEmpty()) {
        state.contentMenuItem = target
        state.contentMenuIndex = 0
      }
      Log.i(STAGE_TAG, "DEBUG_CMD cmenu item=${target?.id} opened=${state.contentMenuItem != null}")
    }
    "cast" -> {
      val target = derived.currentReelItem
      state.exitCinemaMode(immediate = true)
      state.dockOpen = false
      state.systemBandOpen = false
      state.framePanelOpen = false
      state.appsModalOpen = false
      state.searchOpen = false
      state.contextMenuApp = null
      state.contentMenuItem = null
      state.dockMoving = false
      if (target != null && state.castPeopleFor(target).isNotEmpty()) {
        state.castPanelItem = target
        state.castSelectedIndex = 0
      }
      Log.i(STAGE_TAG, "DEBUG_CMD cast item=${target?.id} opened=${state.castPanelItem != null}")
    }
    "region" -> {
      if (!BuildConfig.DEBUG) return
      val rawCode = intent.getStringExtra("code")
      val applied = TmdbClient.DebugRegionOverride.set(rawCode)
      state.liveCatalogRepository.onDebugRegionChanged()
      state.debugRegionRevision++
      Log.i(
        STAGE_TAG,
        "DEBUG_CMD region raw='$rawCode' applied=${applied ?: "CLEARED"} effective=${state.liveCatalogRepository.systemRegionCode()}",
      )
    }
    "dreamrest" -> {
      if (!BuildConfig.DEBUG) return
      val sec = intent.getIntExtra("sec", 0)
      val appliedMs = ScreensaverRules.DebugRestOverride.setSeconds(state.context, sec)
      Log.i(STAGE_TAG, "DEBUG_CMD dreamrest sec=$sec appliedMs=${appliedMs ?: "CLEARED"}")
    }
    "reset" -> handleResetDebugCmd(state, intent)
  }
}

private fun handleOnbDebugCmd(state: StageStateHolder, intent: Intent) {
  val stepExtra = intent.getIntExtra("step", -1)
  val closeOnb = intent.getBooleanExtra("close", false)
  if (closeOnb) {
    state.onboardingHostState.open = false
    state.onboardingHostState.editStep = null
    state.onboardingHostState.editFallbackPlatformIds = null
    state.onboardingHostState.homeRisePending = false
    state.onboardingHostState.homeRiseComplete = true
    state.onboardingHostState.debugStepOverride = null
    state.onboardingHostState.debugGrantedOverride = null
    state.onboardingHostState.debugTimeOverrideSec = null
    state.coroutineScope.launch { state.framePreferences.setOnboarded(true) }
  } else {
    state.exitCinemaMode(immediate = true)
    state.dockOpen = false
    state.systemBandOpen = false
    state.framePanelOpen = false
    state.appsModalOpen = false
    state.searchOpen = false
    state.contextMenuApp = null
    state.dockMoving = false
    if (stepExtra == 5) {
      state.onboardingHostState.homeRisePending = true
      state.onboardingHostState.homeRiseComplete = false
    }
    state.onboardingHostState.editStep = null
    state.onboardingHostState.editFallbackPlatformIds = null
    state.onboardingHostState.debugStepOverride = if (stepExtra in 0..5) stepExtra else null
    state.onboardingHostState.debugGrantedOverride = if (intent.hasExtra("granted")) {
      intent.getBooleanExtra("granted", true)
    } else {
      null
    }
    state.onboardingHostState.debugTimeOverrideSec = if (intent.hasExtra("time")) {
      intent.getFloatExtra("time", 0f)
    } else {
      null
    }
    state.onboardingHostState.debugReplayToken++
    state.onboardingHostState.introOnly = false
    state.onboardingHostState.open = true
  }
  Log.i(
    STAGE_TAG,
    "DEBUG_CMD onb close=$closeOnb step=$stepExtra granted=${state.onboardingHostState.debugGrantedOverride} " +
      "time=${state.onboardingHostState.debugTimeOverrideSec}",
  )
}

private fun handleResetDebugCmd(state: StageStateHolder, intent: Intent) {
  state.removeDebugKodiIfNeeded()
  state.debugErrState = DebugErrState.NONE
  state.debugErrSavedView = null
  state.coroutineScope.launch { state.framePreferences.resetAll() }
  state.appLocationsByPkg.clear()
  state.savedDockPositionsByPkg.clear()
  val defaultDock = mutableListOf<String>()
  state.liveCatalog.apps.forEach { app ->
    if (app.id in state.discoveredLeanbackIds && state.isDockEligibleByRule(app.packageName)) {
      defaultDock += app.id
    }
  }
  state.discoveredLeanbackIds.forEach { id ->
    val app = state.appsById[id]
    if (app != null && id !in defaultDock && state.isDockEligibleByRule(app.packageName)) {
      defaultDock += id
    }
  }
  state.liveCatalog.apps
    .filter { it.id !in state.discoveredLeanbackIds && !it.aggregator }
    .sortedBy { it.displayPriority }
    .forEach { app ->
      if (app.id !in defaultDock) defaultDock += app.id
    }
  state.visibleAppIds = DockOrderRules.initialOrder(defaultDock, state.persistedState.selectedPlatformIds)
  state.channelApp = null
  state.browseArea = BrowseArea.HOME
  state.homeIndex = 0
  state.dockIndex = 0
  state.dockOpen = false
  state.systemBandOpen = false
  state.framePanelOpen = false
  state.frameAboutOpen = false
  state.framePanelIndex = 0
  state.appsModalOpen = false
  state.drawerMenuApp = null
  state.appsHoldActive = false
  state.searchOpen = false
  state.contextMenuApp = null
  state.dockMoving = false
  state.preMoveVisibleAppIds = null
  if (intent.getBooleanExtra("onboarded", true)) {
    state.coroutineScope.launch { state.framePreferences.setOnboarded(true) }
    state.onboardingHostState.open = false
    state.onboardingHostState.homeRisePending = false
    state.onboardingHostState.homeRiseComplete = true
  } else {
    state.onboardingHostState.debugStepOverride = null
    state.onboardingHostState.debugGrantedOverride = null
    state.onboardingHostState.debugTimeOverrideSec = null
    state.onboardingHostState.debugReplayToken++
    state.onboardingHostState.introOnly = false
    state.onboardingHostState.open = true
  }
  Log.i(STAGE_TAG, "DEBUG_CMD reset complete")
}
