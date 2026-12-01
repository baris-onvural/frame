package app.frame.launcher.ui.stage

import android.content.Intent
import android.util.Log
import android.view.KeyEvent
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.onPreviewKeyEvent
import app.frame.launcher.BuildConfig
import app.frame.launcher.R
import app.frame.launcher.domain.rules.FramePanelRules
import app.frame.launcher.ui.components.NoticeData
import app.frame.launcher.ui.theme.FrameMotion
import app.frame.launcher.ui.trailer.isTrailerSystemPassthroughKey
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

internal fun Modifier.stageKeyHandler(
  state: StageStateHolder,
  derived: StageDerivedState,
): Modifier = onPreviewKeyEvent { keyEvent ->
  handleStagePreviewKeyEvent(state, derived, keyEvent.nativeKeyEvent)
}

private fun handleStagePreviewKeyEvent(
  state: StageStateHolder,
  derived: StageDerivedState,
  native: KeyEvent,
): Boolean {
  val code = native.keyCode
  if (state.searchOpen) {
    Log.i(
      STAGE_TAG,
      "searchKeyEvent key=${KeyEvent.keyCodeToString(code)} action=${native.action} repeat=${native.repeatCount}",
    )
  }
  if (code == KeyEvent.KEYCODE_MENU) {
    Log.i(
      STAGE_TAG,
      "onPreviewKeyEvent KEYCODE_MENU action=${native.action} repeat=${native.repeatCount} " +
        "rootHasFocus=${state.rootHasFocus} onboarding=${state.onboardingHostState.open} " +
        "trailer=${state.trailerPlayerItem != null} cinema=${state.cinemaMode}",
    )
  }

  if (native.action == KeyEvent.ACTION_DOWN || native.action == KeyEvent.ACTION_UP) {
    state.liveCatalogRepository.prepQueue.onKeyInput()
  }

  if (native.action == KeyEvent.ACTION_DOWN && native.repeatCount == 0 && BuildConfig.DEBUG) {
    if (handleDebugShortcutKey(state, derived, code)) return true
  }

  if (state.onboardingHostState.open) {
    return false
  }

  if (state.trailerPlayerItem != null) {
    return handleTrailerKeyEvent(state, derived, native, code)
  }

  if (native.action == KeyEvent.ACTION_UP) {
    return handleKeyUpEvent(state, derived, code)
  }

  if (native.action != KeyEvent.ACTION_DOWN) return false

  state.recordUserInteraction()

  if (state.cinemaMode) {
    val exitTarget = app.frame.launcher.domain.rules.CinemaReturnRules.resolveCinemaKeyExit(
      isBackKey = code == KeyEvent.KEYCODE_BACK,
      hasSavedSearch = state.savedSearchForCinemaReturn,
    )
    state.exitCinemaMode()
    if (exitTarget == app.frame.launcher.domain.rules.CinemaReturnRules.CinemaExitTarget.RESTORE_SEARCH) {
      state.restoreSearchFromCinema()
    }
    return true
  }

  if (native.repeatCount > 0) {
    return code == KeyEvent.KEYCODE_DPAD_LEFT ||
      code == KeyEvent.KEYCODE_DPAD_RIGHT ||
      code == KeyEvent.KEYCODE_DPAD_CENTER ||
      code == KeyEvent.KEYCODE_ENTER
  }

  return handleKeyDownAction(state, derived, code)
}

private fun handleDebugShortcutKey(
  state: StageStateHolder,
  derived: StageDerivedState,
  code: Int,
): Boolean {
  return when (code) {
    KeyEvent.KEYCODE_Z -> {
      state.recordUserInteraction()
      state.zoneDebug = !state.zoneDebug
      Log.i(STAGE_TAG, "Debug Z toggled -> zoneDebug=${state.zoneDebug}")
      true
    }
    KeyEvent.KEYCODE_L -> {
      state.recordUserInteraction()
      val nextIdx = (state.dockLogoMode.ordinal + 1) % DockLogoMode.entries.size
      state.dockLogoMode = DockLogoMode.entries[nextIdx]
      state.debugToastMessage = state.resources.getString(
        R.string.status_dock_logo_mode,
        state.resources.getString(state.dockLogoMode.labelRes),
      )
      if (!state.dockOpen) {
        state.dockPreviewSubIndex = 0
        state.dockOpen = true
        state.dockIndex = 0
      }
      true
    }
    KeyEvent.KEYCODE_C -> {
      state.recordUserInteraction()
      if (!state.searchOpen && !state.appsModalOpen && !state.systemBandOpen &&
        state.contextMenuApp == null && !state.dockMoving
      ) {
        if (state.cinemaMode) {
          state.exitCinemaMode()
        } else {
          state.enterCinemaMode(derived.activeReelItems, derived.currentReelItem, derived.homeItems)
        }
        Log.i(STAGE_TAG, "Debug C toggled -> cinemaMode=${state.cinemaMode}")
      }
      true
    }
    KeyEvent.KEYCODE_T -> {
      state.recordUserInteraction()
      derived.currentReelItem?.let { state.launchTrailer(it) }
      true
    }
    KeyEvent.KEYCODE_N -> {
      state.recordUserInteraction()
      state.installNextDemoApp()
      true
    }
    KeyEvent.KEYCODE_O -> {
      state.recordUserInteraction()
      state.onboardingHostState.editStep = null
      state.onboardingHostState.editFallbackPlatformIds = null
      state.onboardingHostState.debugStepOverride = null
      state.onboardingHostState.debugGrantedOverride = null
      state.onboardingHostState.debugTimeOverrideSec = null
      state.onboardingHostState.debugReplayToken++
      state.onboardingHostState.introOnly = false
      state.onboardingHostState.open = true
      true
    }
    KeyEvent.KEYCODE_E -> {
      state.recordUserInteraction()
      val nextErr = when (state.debugErrState) {
        DebugErrState.NONE -> DebugErrState.A
        DebugErrState.A -> DebugErrState.B
        DebugErrState.B -> DebugErrState.B2
        DebugErrState.B2 -> DebugErrState.C
        DebugErrState.C -> DebugErrState.CPOSTER
        DebugErrState.CPOSTER -> DebugErrState.NONE
      }
      state.applyDebugErrState(nextErr, derived.homeItems.size)
      true
    }
    else -> false
  }
}

private fun handleTrailerKeyEvent(
  state: StageStateHolder,
  derived: StageDerivedState,
  native: KeyEvent,
  code: Int,
): Boolean {
  if (isTrailerSystemPassthroughKey(code)) return false
  if (native.action == KeyEvent.ACTION_UP) {
    state.recordUserInteraction()
    if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER) {
      state.longPressJob?.cancel()
      state.longPressJob = null
      state.homeTrailerHoldActive = false
      state.searchResultHoldActive = false
    }
    if (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT) {
      state.holdJob?.cancel()
      state.holdJob = null
      state.isScrubbing = false
    }
    return true
  }
  if (native.action == KeyEvent.ACTION_DOWN) {
    state.recordUserInteraction()
    return state.trailerPlayerController.handleKeyDown(
      keyCode = code,
      repeatCount = native.repeatCount,
      onClose = { source ->
        state.trailerPlayerController.requestClose(source) {
          state.endTrailerWithCinemaExit(derived.activeReelItems, derived.currentReelItem)
        }
      },
    )
  }
  return true
}

private fun handleKeyUpEvent(
  state: StageStateHolder,
  derived: StageDerivedState,
  code: Int,
): Boolean {
  state.recordUserInteraction()
  if (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT) {
    state.holdJob?.cancel()
    state.holdJob = null
    state.isScrubbing = false
    return true
  }
  if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER) {
    val activeLongPress = state.longPressJob
    if (activeLongPress != null) {
      val stillPending = activeLongPress.isActive
      activeLongPress.cancel()
      state.longPressJob = null
      state.dockHoldActive = false
      state.appsHoldActive = false
      state.homeTrailerHoldActive = false
      state.searchResultHoldActive = false
      if (stillPending) {
        handleCenterPress(state, derived)
      }
      return true
    }
  }
  return code == KeyEvent.KEYCODE_MENU
}

private fun handleKeyDownAction(
  state: StageStateHolder,
  derived: StageDerivedState,
  code: Int,
): Boolean {
  return when (code) {
    KeyEvent.KEYCODE_SEARCH, KeyEvent.KEYCODE_VOICE_ASSIST -> {
      if (!state.searchOpen) {
        state.openSearch(null)
        if (code == KeyEvent.KEYCODE_VOICE_ASSIST) {
          state.launchVoiceSearch()
        }
        true
      } else {
        state.launchVoiceSearch()
        true
      }
    }
    KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> handleDpadLeftRight(state, derived, code)
    KeyEvent.KEYCODE_DPAD_DOWN -> handleDpadDown(state, derived)
    KeyEvent.KEYCODE_DPAD_UP -> handleDpadUp(state, derived)
    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> handleDpadCenterDown(state, derived)
    KeyEvent.KEYCODE_BACK -> handleBackKey(state, derived)
    KeyEvent.KEYCODE_MENU -> state.handleStageMenuKey(
      currentReelItem = derived.currentReelItem,
      drawerApps = derived.drawerApps,
      visibleApps = derived.visibleApps,
      hoveredDockApp = derived.hoveredDockApp,
      isEmptyFrameActive = derived.isEmptyFrameActive,
    )
    else -> false
  }
}

private fun handleDpadLeftRight(
  state: StageStateHolder,
  derived: StageDerivedState,
  code: Int,
): Boolean {
  if (state.contentMenuItem != null) {
    state.contentMenuItem = null
    return true
  }
  if (state.contextMenuApp != null) {
    state.contextMenuApp = null
    return true
  }
  if (state.drawerMenuApp != null) {
    state.drawerMenuApp = null
    return true
  }
  val delta = if (code == KeyEvent.KEYCODE_DPAD_RIGHT) 1 else -1
  stepHorizontal(state, derived, delta)
  state.holdJob?.cancel()
  val canScrub = !state.systemBandOpen && !state.appsModalOpen && !state.dockMoving && state.castPanelItem == null
  if (canScrub) {
    state.holdJob = state.coroutineScope.launch {
      delay(350L)
      state.isScrubbing = true
      var stepCount = 0
      while (isActive) {
        state.recordUserInteraction()
        state.liveCatalogRepository.prepQueue.onKeyInput()
        stepHorizontal(state, derived, delta)
        stepCount++
        val interval = when {
          stepCount < 4 -> 150L
          stepCount < 9 -> 90L
          else -> 55L
        }
        delay(interval)
      }
    }
  }
  return true
}

private fun handleDpadDown(state: StageStateHolder, derived: StageDerivedState): Boolean {
  val bump = state.bump12Px
  when {
    state.castPanelItem != null -> {
      state.castBump.trigger(state.coroutineScope, 0f, 0.4f * bump, state.reducedMotion)
    }
    state.contentMenuItem != null -> {
      val opts = state.buildContentMenuOptions(state.contentMenuItem)
      if (state.contentMenuIndex < opts.lastIndex) {
        state.contentMenuIndex++
      } else {
        state.contentMenuBump.trigger(state.coroutineScope, 0f, 0.4f * bump, state.reducedMotion)
      }
    }
    state.searchOpen && state.searchZone == SearchZone.KEYBOARD -> {
      when (
        val move = app.frame.launcher.domain.rules.SearchKeyboardRules.moveInGrid(
          tokens = derived.searchKeyboardFocusable,
          currentIndex = state.searchKeyIndex,
          direction = app.frame.launcher.domain.rules.SearchGridDirection.DOWN,
          hasResults = derived.searchResults.isNotEmpty(),
        )
      ) {
        is app.frame.launcher.domain.rules.SearchGridMoveResult.MoveToKey -> {
          state.searchKeyIndex = move.index
        }
        app.frame.launcher.domain.rules.SearchGridMoveResult.MoveToResults -> {
          state.searchZone = SearchZone.RESULTS
          state.searchResultIndex = 0
        }
        is app.frame.launcher.domain.rules.SearchGridMoveResult.Bump -> {
          state.searchEmptyBump.trigger(state.coroutineScope, 0f, move.dyFactor * bump, state.reducedMotion)
        }
      }
    }
    state.searchOpen && state.searchZone == SearchZone.RESULTS -> {
      state.searchRailBump.trigger(state.coroutineScope, 0f, 0.4f * bump, state.reducedMotion)
    }
    state.searchOpen -> Unit
    state.appsModalOpen -> {
      if (state.drawerMenuApp != null) {
        if (state.drawerMenuIndex < DRAWER_MENU_OPTIONS.lastIndex) {
          state.drawerMenuIndex++
        } else {
          state.drawerMenuBump.trigger(state.coroutineScope, 0f, 0.4f * bump, state.reducedMotion)
        }
      } else {
        val n = derived.drawerApps.size + 1
        when {
          state.appsModalIndex + DRAWER_COLS < n -> state.appsModalIndex += DRAWER_COLS
          state.appsModalIndex / DRAWER_COLS < (n - 1) / DRAWER_COLS -> state.appsModalIndex = n - 1
          else -> state.appsTileBump.trigger(state.coroutineScope, 0f, bump, state.reducedMotion)
        }
      }
    }
    state.contextMenuApp != null -> {
      if (state.contextMenuIndex < SEARCH_MENU_OPTIONS.lastIndex) {
        state.contextMenuIndex++
      } else {
        state.contextMenuBump.trigger(state.coroutineScope, 0f, 0.4f * bump, state.reducedMotion)
      }
    }
    state.dockMoving -> state.commitDockMove()
    state.systemBandOpen -> {
      if (state.framePanelOpen) {
        if (state.frameHiddenAppsOpen) {
          val hidden = state.hiddenDrawerApps()
          if (state.frameHiddenAppsIndex < hidden.lastIndex) {
            state.frameHiddenAppsIndex++
          } else {
            state.systemBandBump.trigger(state.coroutineScope, 0f, 0.4f * bump, state.reducedMotion)
          }
        } else {
          val rows = state.framePanelRows()
          if (!state.frameAboutOpen && state.framePanelIndex < rows.lastIndex) {
            state.framePanelIndex++
          } else {
            state.systemBandBump.trigger(state.coroutineScope, 0f, 0.4f * bump, state.reducedMotion)
          }
        }
      } else {
        state.systemBandOpen = false
      }
    }
    state.dockOpen -> {
      state.dockBarBump.trigger(state.coroutineScope, 0f, 0.4f * bump, state.reducedMotion)
    }
    else -> {
      val targetApp = state.channelApp ?: resolvePrimaryApp(derived.currentReelItem, derived.visibleApps)
      val targetIdx = derived.visibleApps.indexOfFirst { it.id == targetApp?.id }
      state.dockIndex = if (targetIdx >= 0) targetIdx else 0
      val resolvedApp = derived.visibleApps.getOrNull(state.dockIndex)
      val curId = derived.currentReelItem?.id
      val curSub = if (curId != null && resolvedApp != null) {
        (state.channelOrderMap[resolvedApp.id] ?: resolvedApp.itemIds).indexOf(curId)
      } else {
        -1
      }
      state.dockPreviewSubIndex = if (curSub >= 0) curSub else 0
      state.dockOpen = true
      state.prioritizeDockApp(resolvedApp?.id)
    }
  }
  return true
}

private fun handleDpadUp(state: StageStateHolder, derived: StageDerivedState): Boolean {
  val bump = state.bump12Px
  when {
    state.castPanelItem != null -> {
      state.castBump.trigger(state.coroutineScope, 0f, -0.4f * bump, state.reducedMotion)
    }
    state.contentMenuItem != null -> {
      if (state.contentMenuIndex > 0) {
        state.contentMenuIndex--
      } else {
        state.contentMenuBump.trigger(state.coroutineScope, 0f, -0.4f * bump, state.reducedMotion)
      }
    }
    state.searchOpen -> {
      if (state.searchZone == SearchZone.RESULTS && state.searchPersonId == null) {
        state.searchZone = SearchZone.KEYBOARD
      } else if (state.searchZone == SearchZone.KEYBOARD) {
        when (
          val move = app.frame.launcher.domain.rules.SearchKeyboardRules.moveInGrid(
            tokens = derived.searchKeyboardFocusable,
            currentIndex = state.searchKeyIndex,
            direction = app.frame.launcher.domain.rules.SearchGridDirection.UP,
            hasResults = derived.searchResults.isNotEmpty(),
          )
        ) {
          is app.frame.launcher.domain.rules.SearchGridMoveResult.MoveToKey -> {
            state.searchKeyIndex = move.index
          }
          app.frame.launcher.domain.rules.SearchGridMoveResult.MoveToResults -> Unit
          is app.frame.launcher.domain.rules.SearchGridMoveResult.Bump -> {
            state.searchKeyboardRowBump.trigger(state.coroutineScope, 0f, move.dyFactor * bump, state.reducedMotion)
          }
        }
      } else {
        state.searchRailBump.trigger(state.coroutineScope, 0f, -0.4f * bump, state.reducedMotion)
      }
    }
    state.appsModalOpen -> {
      if (state.drawerMenuApp != null) {
        if (state.drawerMenuIndex > 0) {
          state.drawerMenuIndex--
        } else {
          state.drawerMenuBump.trigger(state.coroutineScope, 0f, -0.4f * bump, state.reducedMotion)
        }
      } else if (state.appsModalIndex >= DRAWER_COLS) {
        state.appsModalIndex -= DRAWER_COLS
      } else {
        state.appsTileBump.trigger(state.coroutineScope, 0f, -bump, state.reducedMotion)
      }
    }
    state.contextMenuApp != null -> {
      if (state.contextMenuIndex > 0) {
        state.contextMenuIndex--
      } else {
        state.contextMenuBump.trigger(state.coroutineScope, 0f, -0.4f * bump, state.reducedMotion)
      }
    }
    state.dockMoving -> state.commitDockMove()
    state.dockOpen -> {
      if (state.dockIndex in derived.visibleApps.indices &&
        derived.hoveredDockApp != null &&
        derived.hoveredDockItemIds.isNotEmpty()
      ) {
        state.openChannelFromDock(derived.hoveredDockApp, derived.itemsById)
      } else {
        state.dockItemBump.trigger(state.coroutineScope, 0f, -0.5f * bump, state.reducedMotion)
      }
    }
    state.systemBandOpen -> {
      if (state.framePanelOpen && state.frameHiddenAppsOpen && state.frameHiddenAppsIndex > 0) {
        state.frameHiddenAppsIndex--
      } else if (state.framePanelOpen && !state.frameAboutOpen && !state.frameHiddenAppsOpen && state.framePanelIndex > 0) {
        state.framePanelIndex--
      } else {
        state.systemBandBump.trigger(state.coroutineScope, 0f, -0.5f * bump, state.reducedMotion)
      }
    }
    else -> {
      state.framePanelOpen = false
      state.frameAboutOpen = false
      state.frameHiddenAppsOpen = false
      state.framePanelIndex = 0
      state.systemIndex = 0
      state.systemBandOpen = true
    }
  }
  return true
}

private fun handleDpadCenterDown(state: StageStateHolder, derived: StageDerivedState): Boolean {
  val undoNoticeVisible = (state.activeNotice as? NoticeData.Undo) != null &&
    !state.searchOpen &&
    !state.appsModalOpen &&
    !state.dockOpen &&
    !state.systemBandOpen &&
    state.contextMenuApp == null &&
    state.contentMenuItem == null &&
    state.castPanelItem == null &&
    !state.dockMoving
  val longPressAvailable = when {
    undoNoticeVisible -> false
    state.castPanelItem != null || state.contentMenuItem != null -> false
    state.searchOpen && state.searchZone == SearchZone.RESULTS -> {
      val item = derived.focusedSearchItem
      item != null && item.mediaType != "person" && item.id !in derived.notInAppsById && !item.trailerKey.isNullOrBlank()
    }
    state.appsModalOpen -> state.drawerMenuApp == null && state.appsModalIndex in derived.drawerApps.indices
    state.systemBandOpen || state.contextMenuApp != null || state.dockMoving -> false
    state.dockOpen -> state.dockIndex in derived.visibleApps.indices
    else -> {
      val item = derived.currentReelItem
      !derived.isBInternetActive && item != null && (
        (app.frame.launcher.domain.rules.ContentMenuRules.isFilmOrSeries(item) &&
          state.buildContentMenuOptions(item).isNotEmpty()) ||
          (!app.frame.launcher.domain.rules.ContentMenuRules.isFilmOrSeries(item) &&
            !item.trailerKey.isNullOrBlank())
        )
    }
  }
  if (longPressAvailable) {
    state.longPressJob?.cancel()
    when {
      state.appsModalOpen -> state.appsHoldActive = true
      state.dockOpen -> state.dockHoldActive = true
      state.searchOpen -> state.searchResultHoldActive = true
      else -> state.homeTrailerHoldActive = true
    }
    state.longPressJob = state.coroutineScope.launch {
      delay(FrameMotion.LONG_PRESS_MS)
      state.dockHoldActive = false
      state.appsHoldActive = false
      when {
        state.appsModalOpen -> {
          state.homeTrailerHoldActive = false
          state.searchResultHoldActive = false
          state.drawerMenuApp = derived.drawerApps.getOrNull(state.appsModalIndex)
          state.drawerMenuIndex = 0
        }
        state.dockOpen -> {
          state.homeTrailerHoldActive = false
          state.searchResultHoldActive = false
          state.contextMenuApp = derived.hoveredDockApp
          state.contextMenuIndex = 0
        }
        state.searchOpen -> {
          state.homeTrailerHoldActive = false
          state.searchTrailerPlaying = derived.focusedSearchItem?.let { state.launchTrailer(it) } == true
          state.searchResultHoldActive = false
        }
        else -> {
          state.searchResultHoldActive = false
          val item = derived.currentReelItem
          if (item != null &&
            app.frame.launcher.domain.rules.ContentMenuRules.isFilmOrSeries(item) &&
            state.buildContentMenuOptions(item).isNotEmpty()
          ) {
            state.contentMenuItem = item
            state.contentMenuIndex = 0
            state.homeTrailerHoldActive = false
          } else {
            state.homeTrailerPlaying = item?.let { state.launchTrailer(it) } == true
            state.homeTrailerHoldActive = false
          }
        }
      }
    }
  } else {
    handleCenterPress(state, derived)
  }
  return true
}

private fun handleBackKey(state: StageStateHolder, derived: StageDerivedState): Boolean {
  return when {
    state.searchOpen && state.searchPersonId != null -> {
      if (state.returnToTextSearchOnPersonBack) {
        state.exitPersonSearchToTextSearch()
      } else {
        state.closeSearch()
      }
      true
    }
    state.searchOpen && state.searchZone == SearchZone.RESULTS -> {
      state.searchZone = SearchZone.KEYBOARD
      true
    }
    state.searchOpen -> {
      if (state.searchQuery.isNotEmpty()) {
        state.searchQuery = state.searchQuery.dropLast(1)
        state.searchResultIndex = 0
      } else {
        state.closeSearch()
      }
      true
    }
    state.castPanelItem != null -> {
      state.castPanelItem = null
      state.buttonCornerReplayKey++
      true
    }
    state.contentMenuItem != null -> {
      state.contentMenuItem = null
      true
    }
    state.appsModalOpen -> {
      if (state.drawerMenuApp != null) {
        state.drawerMenuApp = null
      } else {
        state.closeAppsModal(derived.visibleApps.size)
      }
      true
    }
    state.dockMoving -> {
      state.commitDockMove()
      true
    }
    state.contextMenuApp != null -> {
      state.contextMenuApp = null
      true
    }
    state.systemBandOpen -> {
      when {
        state.framePanelOpen && state.frameAboutOpen -> state.frameAboutOpen = false
        state.framePanelOpen && state.frameHiddenAppsOpen -> state.frameHiddenAppsOpen = false
        state.framePanelOpen -> state.framePanelOpen = false
        else -> state.systemBandOpen = false
      }
      true
    }
    state.dockOpen -> {
      state.dockOpen = false
      state.buttonCornerReplayKey++
      state.prioritizeRowItems(derived.activeReelItems.map { it.id }, derived.safeReelIndex)
      true
    }
    state.browseArea == BrowseArea.CHANNEL -> {
      state.browseArea = BrowseArea.HOME
      state.channelApp = null
      state.flushPendingWatchedRemoval()
      state.buttonCornerReplayKey++
      state.prioritizeRowItems(derived.homeItems.map { it.id }, state.homeIndex)
      true
    }
    app.frame.launcher.domain.rules.CinemaReturnRules.shouldRestoreSearchOnHomeBack(state.savedSearchForCinemaReturn) -> {
      state.restoreSearchFromCinema()
      true
    }
    else -> {
      state.infoBump.trigger(state.coroutineScope, 0f, 0.3f * state.bump12Px, state.reducedMotion)
      true
    }
  }
}

private fun stepHorizontal(
  state: StageStateHolder,
  derived: StageDerivedState,
  delta: Int,
) {
  val bump = state.bump12Px
  when {
    state.castPanelItem != null -> {
      val people = state.castPeopleFor(state.castPanelItem)
      if (people.isNotEmpty()) {
        val target = state.castSelectedIndex + delta
        if (target in 0..people.lastIndex) {
          state.castSelectedIndex = target
        } else {
          state.castBump.trigger(state.coroutineScope, delta * bump, 0f, state.reducedMotion)
        }
      }
    }
    state.searchOpen -> {
      if (state.searchZone == SearchZone.KEYBOARD) {
        val dir = if (delta > 0) {
          app.frame.launcher.domain.rules.SearchGridDirection.RIGHT
        } else {
          app.frame.launcher.domain.rules.SearchGridDirection.LEFT
        }
        when (
          val move = app.frame.launcher.domain.rules.SearchKeyboardRules.moveInGrid(
            tokens = derived.searchKeyboardFocusable,
            currentIndex = state.searchKeyIndex,
            direction = dir,
            hasResults = derived.searchResults.isNotEmpty(),
          )
        ) {
          is app.frame.launcher.domain.rules.SearchGridMoveResult.MoveToKey -> {
            state.searchKeyIndex = move.index
          }
          app.frame.launcher.domain.rules.SearchGridMoveResult.MoveToResults -> {
            state.searchZone = SearchZone.RESULTS
            state.searchResultIndex = 0
          }
          is app.frame.launcher.domain.rules.SearchGridMoveResult.Bump -> {
            state.searchKeyBump.trigger(state.coroutineScope, move.dxFactor * bump, 0f, state.reducedMotion)
          }
        }
      } else if (derived.searchResults.isNotEmpty()) {
        val target = state.searchResultIndex + delta
        if (target in 0..derived.searchResults.lastIndex) {
          state.searchResultIndex = target
        } else {
          state.searchCardBump.trigger(state.coroutineScope, delta * bump, 0f, state.reducedMotion)
        }
      }
    }
    state.appsModalOpen -> {
      val n = derived.drawerApps.size + 1
      val col = state.appsModalIndex % DRAWER_COLS
      when {
        delta < 0 && col > 0 -> state.appsModalIndex--
        delta > 0 && col < DRAWER_COLS - 1 && state.appsModalIndex < n - 1 -> state.appsModalIndex++
        else -> state.appsTileBump.trigger(state.coroutineScope, delta * bump, 0f, state.reducedMotion)
      }
    }
    state.systemBandOpen -> {
      if (state.framePanelOpen) {
        state.systemItemBump.trigger(state.coroutineScope, delta * 0.4f * bump, 0f, state.reducedMotion)
      } else if (state.systemItems.isNotEmpty()) {
        val target = state.systemIndex + delta
        if (target in 0..state.systemItems.lastIndex) {
          state.systemIndex = target
        } else {
          state.systemItemBump.trigger(state.coroutineScope, delta * bump, 0f, state.reducedMotion)
        }
      }
    }
    state.dockOpen && state.dockMoving && state.dockIndex >= 0 -> {
      val target = state.dockIndex + delta
      if (target in 0..state.visibleAppIds.lastIndex) {
        val mutable = state.visibleAppIds.toMutableList()
        val moved = mutable.removeAt(state.dockIndex)
        mutable.add(target, moved)
        state.visibleAppIds = mutable
        state.dockIndex = target
      } else {
        state.dockItemBump.trigger(state.coroutineScope, delta * bump, 0f, state.reducedMotion)
      }
    }
    state.dockOpen -> {
      val target = state.dockIndex + delta
      if (target in -1..derived.visibleApps.size) {
        state.dockIndex = target
        state.dockPreviewSubIndex = 0
        state.prioritizeDockApp(derived.visibleApps.getOrNull(target)?.id)
      } else {
        state.dockItemBump.trigger(state.coroutineScope, delta * bump, 0f, state.reducedMotion)
      }
    }
    derived.isBInternetActive -> Unit
    state.browseArea == BrowseArea.CHANNEL && derived.channelItems.isNotEmpty() -> {
      val target = state.channelIndex + delta
      if (target in 0..derived.channelItems.lastIndex) {
        state.channelIndex = target
        state.flushPendingWatchedRemoval()
        state.buttonCornerReplayKey++
        state.prioritizeRowItems(derived.channelItems.map { it.id }, target)
      } else {
        state.infoBump.trigger(state.coroutineScope, delta * bump, 0f, state.reducedMotion)
      }
    }
    derived.homeItems.isNotEmpty() -> {
      val target = state.homeIndex + delta
      if (target in 0..derived.homeItems.lastIndex) {
        state.homeIndex = target
        state.flushPendingWatchedRemoval()
        state.buttonCornerReplayKey++
        state.prioritizeRowItems(derived.homeItems.map { it.id }, target)
      } else {
        state.infoBump.trigger(state.coroutineScope, delta * bump, 0f, state.reducedMotion)
      }
    }
  }
}

private fun handleCenterPress(state: StageStateHolder, derived: StageDerivedState) {
  val undoNotice = state.activeNotice as? NoticeData.Undo
  if (undoNotice != null &&
    !state.searchOpen &&
    !state.appsModalOpen &&
    !state.dockOpen &&
    !state.systemBandOpen &&
    state.contextMenuApp == null &&
    state.contentMenuItem == null &&
    state.castPanelItem == null &&
    !state.dockMoving
  ) {
    state.activeNotice = null
    undoNotice.onUndo()
    return
  }
  when {
    state.castPanelItem != null -> {
      val item = state.castPanelItem ?: return
      val person = state.castPeopleFor(item).getOrNull(state.castSelectedIndex) ?: return
      state.openPersonSearch(
        person = person,
        fromItem = item,
        fromCastIndex = state.castSelectedIndex,
        visibleApps = derived.visibleApps,
      )
    }
    state.contentMenuItem != null -> {
      val item = state.contentMenuItem ?: return
      val option = state.buildContentMenuOptions(item).getOrNull(state.contentMenuIndex) ?: return
      state.executeContentMenuAction(item, option.action)
    }
    state.searchOpen -> {
      if (state.searchZone == SearchZone.KEYBOARD) {
        val tok = derived.searchKeyboardFocusable.getOrNull(state.searchKeyIndex) ?: return
        when (tok.kind) {
          app.frame.launcher.domain.rules.SearchKeyKind.MIC -> state.launchVoiceSearch()
          app.frame.launcher.domain.rules.SearchKeyKind.DELETE -> {
            if (state.searchQuery.isNotEmpty()) {
              state.searchQuery = state.searchQuery.dropLast(1)
              state.searchResultIndex = 0
            }
          }
          app.frame.launcher.domain.rules.SearchKeyKind.SPACE,
          app.frame.launcher.domain.rules.SearchKeyKind.CHAR -> {
            val ch = tok.value ?: return
            if (!(ch == " " && (state.searchQuery.isEmpty() || state.searchQuery.endsWith(" ")))) {
              state.searchQuery += ch
              state.searchResultIndex = 0
            }
          }
        }
      } else {
        val item = derived.focusedSearchItem ?: return
        if (item.mediaType == "person") {
          val pid = item.tmdbId ?: return
          state.openPersonSearchFromSearch(
            personId = pid,
            personName = item.title,
            preferDirectorFirst = item.line.equals("Directing", ignoreCase = true),
            visibleApps = derived.visibleApps,
          )
          return
        }
        val inApps = item.id !in derived.notInAppsById
        if (inApps) {
          state.launchMediaItem(item, derived.visibleApps)
        } else if (!item.trailerKey.isNullOrBlank()) {
          state.launchTrailer(item)
        }
      }
    }
    state.appsModalOpen -> {
      if (state.drawerMenuApp != null) {
        val app = state.drawerMenuApp!!
        state.drawerMenuApp = null
        when (state.drawerMenuIndex) {
          0 -> state.moveDrawerAppToDock(app, derived.drawerApps.size)
          1 -> state.hideDrawerApp(app, derived.drawerApps.size)
          2 -> state.openAppDetails(app.packageName)
        }
      } else if (state.appsModalIndex >= derived.drawerApps.size) {
        val play = state.context.packageManager.getLeanbackLaunchIntentForPackage(PLAY_STORE_PACKAGE)
          ?: state.context.packageManager.getLaunchIntentForPackage(PLAY_STORE_PACKAGE)
        if (play == null || !runCatching {
            state.context.startActivity(play.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
          }.getOrDefault(false)
        ) {
          state.showNotice("Google Play ($PLAY_STORE_PACKAGE)")
        }
      } else {
        derived.drawerApps.getOrNull(state.appsModalIndex)?.let { state.launchAppPackage(it) }
      }
    }
    state.dockMoving -> state.commitDockMove()
    state.contextMenuApp != null -> {
      val app = state.contextMenuApp!!
      state.contextMenuApp = null
      when (state.contextMenuIndex) {
        0 -> state.openSearch(app)
        1 -> if (state.dockIndex in derived.visibleApps.indices) {
          state.preMoveVisibleAppIds = state.visibleAppIds
          state.dockMoving = true
        }
        2 -> state.moveDockAppToDrawer(app)
        3 -> if (app.installed) {
          state.openAppDetails(app.packageName)
        } else {
          state.openStoreForPackage(app.packageName, app.name)
        }
      }
    }
    state.systemBandOpen -> {
      if (state.framePanelOpen) {
        if (state.frameHiddenAppsOpen) {
          val hidden = state.hiddenDrawerApps()
          hidden.getOrNull(state.frameHiddenAppsIndex)?.let { state.unhideDrawerApp(it) }
        } else if (!state.frameAboutOpen) {
          val rows = state.framePanelRows()
          val safeIdx = FramePanelRules.clampRowIndex(state.framePanelIndex, rows)
          rows.getOrNull(safeIdx)?.let { state.openFramePanelRow(it) }
        }
        return
      }
      val item = state.systemItems.getOrNull(state.systemIndex) ?: return
      when (item.target) {
        app.frame.launcher.data.SystemTarget.InternalApps -> {
          state.framePanelOpen = false
          state.frameAboutOpen = false
          state.frameHiddenAppsOpen = false
          state.openAppsModal(fromDock = false)
        }
        app.frame.launcher.data.SystemTarget.InternalFrame -> {
          state.refreshTvPermission()
          state.frameAboutOpen = false
          state.frameHiddenAppsOpen = false
          state.framePanelIndex = 0
          state.framePanelOpen = true
        }
        else -> {
          val ok = state.systemTargetResolver.launch(item)
          val labelText = state.resources.getString(item.labelRes)
          Log.i(STAGE_TAG, "System launch '${item.action}' ($labelText) -> ok=$ok (${item.debugDescription})")
          if (!ok) {
            state.showNotice(state.resources.getString(R.string.status_system_open_failed, labelText))
          } else {
            state.framePanelOpen = false
            state.systemBandOpen = false
          }
        }
      }
    }
    state.dockOpen -> {
      when (state.dockIndex) {
        -1 -> state.openSearch(null)
        derived.visibleApps.size -> state.openAppsModal(fromDock = true)
        else -> derived.hoveredDockApp?.let { state.launchAppPackage(it) }
      }
    }
    derived.isBInternetActive -> state.launchNetworkSettings()
    else -> {
      derived.currentReelItem?.let { state.launchMediaItem(it, derived.visibleApps) }
    }
  }
}
