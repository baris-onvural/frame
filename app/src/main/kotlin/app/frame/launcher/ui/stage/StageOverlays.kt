package app.frame.launcher.ui.stage

import android.graphics.BlurMaskFilter
import android.graphics.Paint as AndroidPaint
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import app.frame.launcher.BuildConfig
import app.frame.launcher.R
import app.frame.launcher.data.GenreTable
import app.frame.launcher.data.PersistedFrameState
import app.frame.launcher.data.ProviderMapRepository
import app.frame.launcher.data.SystemBandItem
import app.frame.launcher.data.live.LiveCatalogRepository
import app.frame.launcher.data.model.AppEntry
import app.frame.launcher.data.model.MediaItem
import app.frame.launcher.domain.rules.ButtonWidthMeasurer
import app.frame.launcher.domain.rules.FramePanelRules
import app.frame.launcher.domain.rules.FramePanelSection
import app.frame.launcher.domain.rules.LiveDataRules
import app.frame.launcher.domain.rules.LocalUiLanguage
import app.frame.launcher.domain.rules.LogoProfile
import app.frame.launcher.domain.rules.MetaLineFitter
import app.frame.launcher.domain.rules.SearchKeyKind
import app.frame.launcher.domain.rules.SearchKeyToken
import app.frame.launcher.domain.rules.SearchKeyboardRules
import app.frame.launcher.domain.rules.UpdateCheckRules
import app.frame.launcher.domain.rules.formatUppercaseWithProperName
import app.frame.launcher.domain.rules.titleFitPx
import app.frame.launcher.domain.rules.uppercaseMediaTitle
import app.frame.launcher.domain.rules.uppercaseSpecialName
import app.frame.launcher.domain.rules.uppercaseUiText
import app.frame.launcher.ui.backdrop.BackdropManager
import app.frame.launcher.ui.backdrop.FilmGrainLayer
import app.frame.launcher.ui.components.ActionButton
import app.frame.launcher.ui.components.CastCrewOverlay
import app.frame.launcher.ui.components.CastPanelPerson
import app.frame.launcher.ui.components.CornerSize
import app.frame.launcher.ui.components.Corners
import app.frame.launcher.ui.components.FocusScale
import app.frame.launcher.ui.components.FrameMenu
import app.frame.launcher.ui.components.FrameMenuModel
import app.frame.launcher.ui.components.HintLine
import app.frame.launcher.ui.components.HoldIndicatorLine
import app.frame.launcher.ui.components.LoadingState
import app.frame.launcher.ui.components.LoadingVariant
import app.frame.launcher.ui.components.MenuAnchorRect
import app.frame.launcher.ui.components.MenuPreferredSide
import app.frame.launcher.ui.components.NoticeData
import app.frame.launcher.ui.components.NoticeHost
import app.frame.launcher.ui.components.OptionsLabel
import app.frame.launcher.ui.components.Overlay
import app.frame.launcher.ui.components.OverlayKind
import app.frame.launcher.ui.components.ScreenHint
import app.frame.launcher.ui.icons.FrameIcons
import app.frame.launcher.ui.theme.FrameColors
import app.frame.launcher.ui.theme.FrameMotion
import app.frame.launcher.ui.theme.FrameTypography
import app.frame.launcher.ui.theme.pxToDp
import app.frame.launcher.ui.theme.rememberReducedMotion
import app.frame.launcher.ui.theme.runtimeSub12ScaleMultiplier
import app.frame.launcher.ui.theme.runtimeTypeScaleMultiplier
import app.frame.launcher.ui.trailer.TrailerPlayer
import app.frame.launcher.ui.trailer.TrailerPlayerController
import java.util.Locale
import kotlin.math.ceil
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

private val DesaturatedCardColorFilter = ColorFilter.colorMatrix(
  ColorMatrix().apply { setToSaturation(0f) },
)

@Composable
internal fun BoxScope.StageSecondaryOverlays(
  state: StageStateHolder,
  derived: StageDerivedState,
  unitPx: Float,
) {
  val appsModalOpen = state.appsModalOpen
  val castPanelItem = state.castPanelItem
  val searchOpen = state.searchOpen
  val cinemaMode = state.cinemaMode
  val trailerPlayerItem = state.trailerPlayerItem
  val systemBandOpen = state.systemBandOpen
  val persistedState = state.persistedState

  AppsCatalogOverlay(
    open = appsModalOpen,
    introToken = state.appsIntroToken,
    drawerApps = derived.drawerApps,
    restoringAppIds = state.restoringAppIds,
    appsHoldActive = state.appsHoldActive,
    drawerMenuApp = state.drawerMenuApp,
    drawerMenuIndex = state.drawerMenuIndex,
    drawerMenuBumpOffsetY = state.drawerMenuBump.offsetY.value,
    focusedTileBumpX = state.appsTileBump.offsetX.value,
    focusedTileBumpY = state.appsTileBump.offsetY.value,
    selectedIndex = state.appsModalIndex,
    drawerArtManager = state.drawerArtManager,
    cardBounds = state.drawerCardBoundsMap,
    unitPx = unitPx,
    onCardBounds = { idx, bounds -> state.drawerCardBoundsMap[idx] = bounds },
    modifier = Modifier.fillMaxSize(),
  )

  CastCrewOverlay(
    open = castPanelItem != null && !searchOpen && !appsModalOpen && !cinemaMode,
    item = castPanelItem,
    people = state.castPeopleFor(castPanelItem),
    selectedIndex = state.castSelectedIndex,
    bumpOffsetX = state.castBump.offsetX.value,
    modifier = Modifier.fillMaxSize(),
  )

  SearchScreenOverlay(
    open = searchOpen,
    scopeApp = state.searchScopeApp,
    personName = state.searchPersonName,
    personLoading = state.searchPersonLoading,
    query = state.searchQuery,
    zone = state.searchZone,
    keyboardTokens = derived.searchKeyboardTokens,
    keyIndex = state.searchKeyIndex,
    results = derived.searchResults,
    availCount = derived.searchAvailCount,
    dividerIndex = derived.searchDividerIndex,
    notInAppsById = derived.notInAppsById,
    resultIndex = state.searchResultIndex,
    resultHoldActive = state.searchResultHoldActive || state.searchTrailerPlaying,
    clearLogoPair = state.activeClearLogoPair,
    clearLogoManager = state.clearLogoManager,
    backdropManager = state.backdropManager,
    visibleApps = derived.visibleApps,
    appsById = state.appsById,
    providerMapRepository = state.providerMapRepository,
    logoProfiles = state.logoProfiles,
    lockedButtonWidthDp = derived.lockedButtonWidthDp,
    keyboardRowBumpY = state.searchKeyboardRowBump.offsetY.value,
    focusedKeyBumpX = state.searchKeyBump.offsetX.value,
    emptyBumpY = state.searchEmptyBump.offsetY.value,
    railBumpY = state.searchRailBump.offsetY.value,
    focusedCardBumpX = state.searchCardBump.offsetX.value,
    textMeasurer = state.textMeasurer,
    densityScale = state.density.density,
    modifier = Modifier.fillMaxSize(),
  )

  if (trailerPlayerItem == null) {
    FilmGrainLayer(
      animateGrain = !state.onboardingHostState.open && !state.isScrubbing && !systemBandOpen && !appsModalOpen,
      shiftEnabled = state.onboardingHostState.grainShiftEnabled,
      modifier = Modifier.fillMaxSize(),
    )
  }

  val availableUpdateVersion = remember(persistedState.latestReleaseTag) {
    UpdateCheckRules.resolveAvailableUpdate(
      currentVersion = BuildConfig.VERSION_NAME,
      cachedLatestVersion = persistedState.latestReleaseTag,
    )
  }
  val hiddenApps = state.hiddenDrawerApps()
  val framePanelRows = buildFramePanelRows(
    state = state,
    persistedState = persistedState,
    availableUpdateVersion = availableUpdateVersion,
    hiddenAppsCount = hiddenApps.size,
  )
  SystemBandOverlay(
    open = systemBandOpen && !appsModalOpen,
    framePanelOpen = state.framePanelOpen,
    frameAboutOpen = state.frameAboutOpen,
    frameHiddenAppsOpen = state.frameHiddenAppsOpen,
    frameHiddenApps = hiddenApps,
    frameHiddenAppsIndex = state.frameHiddenAppsIndex,
    framePanelRows = framePanelRows,
    framePanelIndex = state.framePanelIndex,
    availableUpdateVersion = availableUpdateVersion,
    items = state.systemItems,
    selectedIndex = state.systemIndex,
    clockText = state.clockText,
    dateText = state.dateText,
    bandBumpOffsetY = state.systemBandBump.offsetY.value,
    focusedItemBumpX = state.systemItemBump.offsetX.value,
    modifier = Modifier
      .align(Alignment.TopCenter)
      .fillMaxWidth(),
  )

  val summaryLanguageForTrailer = remember(
    persistedState.loaded,
    persistedState.summaryLanguage,
    persistedState.uiLanguage,
  ) {
    persistedState.resolvedSummaryLanguage(state.liveCatalogRepository.systemLanguageTag())
  }
  TrailerPlayer(
    item = trailerPlayerItem,
    warmItem = state.contentMenuItem?.takeIf { trailerPlayerItem == null && !it.trailerKey.isNullOrBlank() },
    providers = derived.presentation.providers.map { it.name },
    summaryLanguage = summaryLanguageForTrailer,
    controller = state.trailerPlayerController,
    stillBackdropPath = state.settledBackdropPath,
    backdropManager = state.backdropManager,
    onClose = { state.endTrailerWithCinemaExit(derived.activeReelItems, derived.currentReelItem) },
    onUnavailable = state::trailerUnavailable,
    modifier = Modifier.fillMaxSize(),
  )

  StageDebugStatusOverlays(
    dockLogoMode = state.dockLogoMode,
    zoneDebug = state.zoneDebug,
    activeNotice = state.activeNotice,
    onDismissNotice = { id -> if (state.activeNotice?.id == id) state.activeNotice = null },
    debugToastMessage = state.debugToastMessage,
  )
}

@Composable
private fun buildFramePanelRows(
  state: StageStateHolder,
  persistedState: PersistedFrameState,
  availableUpdateVersion: String?,
  hiddenAppsCount: Int,
): List<FramePanelRowModel> {
  val selectedCount = persistedState.selectedPlatformIds?.size ?: state.activeSetupDockPlatformIds().size
  val langChoices = persistedState.resolvedLanguageChoices(state.liveCatalogRepository.systemLanguageTag())
  val originalLabel = stringResource(R.string.setup_lang_opt_original)
  val globalLabel = stringResource(R.string.setup_lang_opt_global)
  val platformsSummaryTemplate = stringResource(R.string.frame_panel_platforms_summary)
  val notConnectedLabel = uppercaseUiText(stringResource(R.string.frame_panel_trakt_not_connected))
  val notGrantedLabel = uppercaseUiText(stringResource(R.string.frame_panel_permission_not_granted))
  val homeNotSetLabel = uppercaseUiText(stringResource(R.string.frame_panel_home_button_not_set))
  val hiddenAppsSummaryTemplate = stringResource(R.string.frame_panel_hidden_apps_summary)
  val aboutUpdateTemplate = stringResource(R.string.about_version_update_available)

  return state.framePanelRows().map { section ->
    when (section) {
      FramePanelSection.PLATFORMS -> FramePanelRowModel(
        section = section,
        label = stringResource(R.string.frame_panel_platforms),
        summary = FramePanelRules.formatPlatformsSummary(selectedCount, platformsSummaryTemplate),
        uppercaseSummary = true,
      )
      FramePanelSection.LANGUAGES -> FramePanelRowModel(
        section = section,
        label = stringResource(R.string.frame_panel_languages),
        summary = FramePanelRules.formatLanguagesSummary(
          choices = langChoices,
          originalLabel = originalLabel,
          globalLabel = globalLabel,
          uppercase = true,
        ),
        uppercaseSummary = false,
      )
      FramePanelSection.TRAKT -> FramePanelRowModel(
        section = section,
        label = stringResource(R.string.frame_panel_trakt),
        summary = FramePanelRules.formatTraktSummary(
          connected = state.traktConnected,
          username = persistedState.traktUsername,
          notConnectedLabel = notConnectedLabel,
        ),
        uppercaseSummary = false,
      )
      FramePanelSection.PERMISSION -> FramePanelRowModel(
        section = section,
        label = stringResource(R.string.frame_panel_permission),
        summary = FramePanelRules.formatPermissionSummary(notGrantedLabel),
        uppercaseSummary = false,
      )
      FramePanelSection.HOME_BUTTON -> FramePanelRowModel(
        section = section,
        label = stringResource(R.string.frame_panel_home_button),
        summary = FramePanelRules.formatHomeButtonSummary(homeNotSetLabel),
        uppercaseSummary = false,
      )
      FramePanelSection.HIDDEN_APPS -> FramePanelRowModel(
        section = section,
        label = stringResource(R.string.frame_panel_hidden_apps),
        summary = FramePanelRules.formatHiddenAppsSummary(hiddenAppsCount, hiddenAppsSummaryTemplate),
        uppercaseSummary = true,
      )
      FramePanelSection.ABOUT -> FramePanelRowModel(
        section = section,
        label = stringResource(R.string.frame_panel_about),
        summary = FramePanelRules.formatAboutSummary(
          versionName = BuildConfig.VERSION_NAME,
          availableUpdateVersion = availableUpdateVersion,
          updateTemplate = aboutUpdateTemplate,
        ),
        uppercaseSummary = !availableUpdateVersion.isNullOrBlank(),
      )
    }
  }
}

@Composable
private fun BoxScope.StageDebugStatusOverlays(
  dockLogoMode: DockLogoMode,
  zoneDebug: Boolean,
  activeNotice: NoticeData?,
  onDismissNotice: (Long) -> Unit,
  debugToastMessage: String?,
) {
  if (BuildConfig.DEBUG && (dockLogoMode != DockLogoMode.COLOR_AUTO || zoneDebug)) {
    val badge = buildList {
      if (dockLogoMode != DockLogoMode.COLOR_AUTO) {
        add("DOCK[L]: ${stringResource(dockLogoMode.labelRes)}")
      }
      if (zoneDebug) add(stringResource(R.string.debug_badge_zone_on))
    }.joinToString("  ·  ")
    Text(
      text = badge,
      style = FrameTypography.zoneDebug,
      color = FrameColors.Ink75,
      modifier = Modifier
        .align(Alignment.TopCenter)
        .padding(top = pxToDp(62f))
        .background(Color.Black.copy(alpha = 0.65f))
        .border(1.dp, FrameColors.Ink28)
        .padding(horizontal = 10.dp, vertical = 4.dp),
    )
  }

  NoticeHost(
    notice = activeNotice,
    onDismiss = onDismissNotice,
  )

  if (BuildConfig.DEBUG) {
    debugToastMessage?.let { msg ->
      Text(
        text = msg,
        style = FrameTypography.zoneDebug.copy(color = FrameColors.Ink75),
        modifier = Modifier
          .align(Alignment.BottomEnd)
          .padding(end = pxToDp(60f), bottom = pxToDp(40f))
          .background(Color.Black.copy(alpha = 0.60f))
          .border(1.dp, FrameColors.Ink.copy(alpha = 0.12f))
          .padding(horizontal = pxToDp(18f), vertical = pxToDp(12f)),
      )
    }
  }
}

@Composable
private fun AppsCatalogOverlay(
  open: Boolean,
  introToken: Int,
  drawerApps: List<AppEntry>,
  restoringAppIds: Map<String, Boolean>,
  appsHoldActive: Boolean,
  drawerMenuApp: AppEntry?,
  drawerMenuIndex: Int,
  drawerMenuBumpOffsetY: Float,
  focusedTileBumpX: Float,
  focusedTileBumpY: Float,
  selectedIndex: Int,
  drawerArtManager: DrawerArtManager,
  cardBounds: Map<Int, DrawerCardBounds>,
  unitPx: Float,
  onCardBounds: (Int, DrawerCardBounds) -> Unit,
  modifier: Modifier = Modifier,
) {
  Overlay(
    open = open,
    kind = OverlayKind.MODE,
    drawBackground = false,
    modifier = modifier,
  ) {
    AppsCatalogContent(
      open = open,
      introToken = introToken,
      drawerApps = drawerApps,
      restoringAppIds = restoringAppIds,
      appsHoldActive = appsHoldActive,
      drawerMenuApp = drawerMenuApp,
      drawerMenuIndex = drawerMenuIndex,
      drawerMenuBumpOffsetY = drawerMenuBumpOffsetY,
      focusedTileBumpX = focusedTileBumpX,
      focusedTileBumpY = focusedTileBumpY,
      selectedIndex = selectedIndex,
      drawerArtManager = drawerArtManager,
      cardBounds = cardBounds,
      unitPx = unitPx,
      onCardBounds = onCardBounds,
    )
  }
}

@Composable
private fun AppsCatalogContent(
  open: Boolean,
  introToken: Int,
  drawerApps: List<AppEntry>,
  restoringAppIds: Map<String, Boolean>,
  appsHoldActive: Boolean,
  drawerMenuApp: AppEntry?,
  drawerMenuIndex: Int,
  drawerMenuBumpOffsetY: Float,
  focusedTileBumpX: Float,
  focusedTileBumpY: Float,
  selectedIndex: Int,
  drawerArtManager: DrawerArtManager,
  cardBounds: Map<Int, DrawerCardBounds>,
  unitPx: Float,
  onCardBounds: (Int, DrawerCardBounds) -> Unit,
) {
  val reducedMotion = rememberReducedMotion()
  val totalCards = drawerApps.size + 1
  val totalRows = ceil(totalCards / DRAWER_COLS.toFloat()).toInt().coerceAtLeast(1)
  val focusRow = (selectedIndex / DRAWER_COLS).coerceIn(0, totalRows - 1)
  val topRow = (focusRow - 1).coerceIn(0, (totalRows - DRAWER_VIS_ROWS).coerceAtLeast(0))
  val targetGridOffsetPx = -topRow * DRAWER_ROW_PX

  val gridOffsetAnim = remember { Animatable(targetGridOffsetPx) }
  var lastSnappedIntroToken by remember { mutableIntStateOf(-1) }
  LaunchedEffect(targetGridOffsetPx, introToken, open, reducedMotion) {
    if (!open) return@LaunchedEffect
    if (lastSnappedIntroToken != introToken || reducedMotion) {
      lastSnappedIntroToken = introToken
      gridOffsetAnim.snapTo(targetGridOffsetPx)
    } else {
      gridOffsetAnim.animateTo(
        targetValue = targetGridOffsetPx,
        animationSpec = tween(durationMillis = 600, easing = FrameMotion.Ease),
      )
    }
  }

  val cardArts = remember {
    mutableStateMapOf<String, DrawerCardArt>().apply {
      for (app in drawerApps) {
        drawerArtManager.getCached(app.packageName)?.let { put(app.packageName, it) }
      }
    }
  }
  LaunchedEffect(drawerApps) {
    for (app in drawerApps) {
      if (!cardArts.containsKey(app.packageName)) {
        cardArts[app.packageName] = drawerArtManager.getOrLoad(app.packageName, app.logoPath)
      }
    }
  }

  Box(modifier = Modifier.fillMaxSize()) {
    AppsCatalogTopBar(drawerAppsCount = drawerApps.size)

    AppsCatalogGrid(
      totalRows = totalRows,
      totalCards = totalCards,
      drawerApps = drawerApps,
      cardArts = cardArts,
      selectedIndex = selectedIndex,
      appsHoldActive = appsHoldActive,
      drawerMenuApp = drawerMenuApp,
      restoringAppIds = restoringAppIds,
      introToken = introToken,
      focusedTileBumpX = focusedTileBumpX,
      focusedTileBumpY = focusedTileBumpY,
      unitPx = unitPx,
      gridOffsetAnim = gridOffsetAnim,
      drawerArtManager = drawerArtManager,
      onCardBounds = onCardBounds,
    )

    AppsDrawerContextMenu(
      drawerMenuApp = drawerMenuApp,
      drawerApps = drawerApps,
      cardBounds = cardBounds,
      drawerMenuIndex = drawerMenuIndex,
      drawerMenuBumpOffsetY = drawerMenuBumpOffsetY,
    )

    val keyOkCap = stringResource(R.string.key_ok)
    val keyBackCap = stringResource(R.string.key_back)
    val keyCloseLabel = stringResource(R.string.hint_close)
    val khintItems = if (selectedIndex >= drawerApps.size) {
      listOf(keyOkCap to stringResource(R.string.hint_open_play_store), keyBackCap to keyCloseLabel)
    } else {
      listOf(
        keyOkCap to stringResource(R.string.hint_open),
        stringResource(R.string.key_ok_hold) to stringResource(R.string.hint_options),
        keyBackCap to keyCloseLabel,
      )
    }
    ScreenHint(items = khintItems)
  }
}

@Composable
private fun AppsCatalogTopBar(drawerAppsCount: Int) {
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .padding(start = pxToDp(120f), end = pxToDp(120f), top = pxToDp(66f)),
    horizontalArrangement = Arrangement.SpaceBetween,
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      VectorIcon(
        imageVector = FrameIcons.AppsOutline,
        tint = FrameColors.Ink55,
        width = pxToDp(18f),
        height = pxToDp(18f),
      )
      Spacer(modifier = Modifier.width(pxToDp(14f)))
      Text(
        text = uppercaseUiText(stringResource(R.string.drawer_title)),
        style = FrameTypography.shint,
        color = FrameColors.Ink55,
      )
      Spacer(modifier = Modifier.width(pxToDp(14f)))
      Text(
        text = "$drawerAppsCount",
        style = FrameTypography.shint,
        color = FrameColors.Ink35,
      )
    }
    HintLine(
      items = listOf(stringResource(R.string.key_back) to stringResource(R.string.hint_close)),
      style = FrameTypography.searchScope,
    )
  }
}

@Composable
private fun AppsCatalogGrid(
  totalRows: Int,
  totalCards: Int,
  drawerApps: List<AppEntry>,
  cardArts: Map<String, DrawerCardArt>,
  selectedIndex: Int,
  appsHoldActive: Boolean,
  drawerMenuApp: AppEntry?,
  restoringAppIds: Map<String, Boolean>,
  introToken: Int,
  focusedTileBumpX: Float,
  focusedTileBumpY: Float,
  unitPx: Float,
  gridOffsetAnim: Animatable<Float, *>,
  drawerArtManager: DrawerArtManager,
  onCardBounds: (Int, DrawerCardBounds) -> Unit,
) {
  Box(
    modifier = Modifier
      .fillMaxSize()
      .padding(top = pxToDp(118f))
      .clipToBounds()
      .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
      .drawWithContent {
        drawContent()
        val h = size.height.coerceAtLeast(1f)
        val topFadeEnd = (pxToDp(44f).toPx() / h).coerceIn(0f, 0.45f)
        val botFadeStart = ((h - pxToDp(230f).toPx()) / h).coerceIn(topFadeEnd, 1f)
        val botFadeEnd = ((h - pxToDp(110f).toPx()) / h).coerceIn(botFadeStart, 1f)
        drawRect(
          brush = Brush.verticalGradient(
            0f to Color.Transparent,
            topFadeEnd to Color.Black,
            botFadeStart to Color.Black,
            botFadeEnd to Color.Transparent,
            1f to Color.Transparent,
          ),
          blendMode = BlendMode.DstIn,
        )
      },
    contentAlignment = Alignment.TopCenter,
  ) {
    Column(
      modifier = Modifier
        .width(pxToDp(DRAWER_SW_PX))
        .wrapContentHeight(align = Alignment.Top, unbounded = true)
        .padding(top = pxToDp(56f))
        .graphicsLayer {
          translationY = pxToDp(gridOffsetAnim.value).toPx()
        },
      verticalArrangement = Arrangement.spacedBy(pxToDp(DRAWER_GAP_PX)),
    ) {
      for (row in 0 until totalRows) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(pxToDp(DRAWER_GAP_PX)),
        ) {
          for (col in 0 until DRAWER_COLS) {
            val idx = row * DRAWER_COLS + col
            if (idx < totalCards) {
              val isAddCard = idx == drawerApps.size
              val app = if (isAddCard) null else drawerApps[idx]
              key(app?.id ?: "__add_card__") {
                DrawerGridCard(
                  index = idx,
                  row = row,
                  col = col,
                  app = app,
                  art = app?.let { cardArts[it.packageName] ?: drawerArtManager.getCached(it.packageName) },
                  focused = selectedIndex == idx,
                  holdActive = !isAddCard && selectedIndex == idx && (appsHoldActive || drawerMenuApp?.id == app?.id),
                  menuOwner = !isAddCard && drawerMenuApp?.id == app?.id,
                  isRestoring = app != null && restoringAppIds.containsKey(app.id),
                  introToken = introToken,
                  focusedBumpX = focusedTileBumpX,
                  focusedBumpY = focusedTileBumpY,
                  unitPx = unitPx,
                  onBounds = { bounds -> onCardBounds(idx, bounds) },
                )
              }
            }
          }
        }
      }
    }
  }
}

@Composable
private fun AppsDrawerContextMenu(
  drawerMenuApp: AppEntry?,
  drawerApps: List<AppEntry>,
  cardBounds: Map<Int, DrawerCardBounds>,
  drawerMenuIndex: Int,
  drawerMenuBumpOffsetY: Float,
) {
  val drawerMenuModel = drawerMenuApp?.let { app ->
    val menuIdx = drawerApps.indexOfFirst { it.id == app.id }
    val bounds = cardBounds[menuIdx]
    val anchor = if (bounds != null) {
      MenuAnchorRect(
        leftPx = bounds.leftPx,
        topPx = bounds.topPx,
        rightPx = bounds.rightPx,
        bottomPx = bounds.bottomPx,
      )
    } else {
      MenuAnchorRect(leftPx = 800f, topPx = 450f, rightPx = 1120f, bottomPx = 620f)
    }
    FrameMenuModel(
      header = uppercaseSpecialName(app.name),
      options = DRAWER_MENU_OPTIONS.map { stringResource(it) },
      selectedIndex = drawerMenuIndex,
      anchor = anchor,
      preferredSide = MenuPreferredSide.BELOW,
      centerHorizontally = true,
      gapPx = 26f,
      safeLeftPx = DRAWER_SAFE_PX,
      safeRightPx = 1920f - DRAWER_SAFE_PX,
      safeTopPx = 118f,
      safeBottomPx = 1040f,
    )
  }
  FrameMenu(
    model = drawerMenuModel,
    bumpOffsetYPx = drawerMenuBumpOffsetY,
  )
}

@Composable
private fun DrawerGridCard(
  index: Int,
  row: Int,
  col: Int,
  app: AppEntry?,
  art: DrawerCardArt?,
  focused: Boolean,
  holdActive: Boolean,
  menuOwner: Boolean,
  isRestoring: Boolean,
  introToken: Int,
  focusedBumpX: Float,
  focusedBumpY: Float,
  unitPx: Float,
  onBounds: (DrawerCardBounds) -> Unit,
) {
  val reducedMotion = rememberReducedMotion()
  val isAddCard = app == null

  val entryProgress = remember(introToken) { Animatable(if (reducedMotion) 1f else 0f) }
  LaunchedEffect(introToken, reducedMotion) {
    if (reducedMotion) {
      entryProgress.snapTo(1f)
    } else {
      entryProgress.snapTo(0f)
      val delayMs = (row * 55 + col * 30).toLong()
      if (delayMs > 0L) delay(delayMs)
      entryProgress.animateTo(1f, tween(durationMillis = 520, easing = FrameMotion.Ease))
    }
  }

  val restoreProgress by animateFloatAsState(
    targetValue = if (isRestoring) 1f else 0f,
    animationSpec = tween(durationMillis = if (reducedMotion) 0 else 400, easing = FrameMotion.Ease),
    label = "drawerRestore_$index",
  )
  val focusScale by animateFloatAsState(
    targetValue = if (focused) FocusScale.forCard(DRAWER_CW_PX) else 1.0f,
    animationSpec = tween(durationMillis = if (reducedMotion) 0 else 550, easing = FrameMotion.Dock),
    label = "drawerScale_$index",
  )
  val focusColorAlpha by animateFloatAsState(
    targetValue = if (focused) 1f else 0f,
    animationSpec = tween(durationMillis = if (reducedMotion) 0 else FrameMotion.DEVELOP_FOCUS_MS, easing = FrameMotion.Develop),
    label = "drawerColor_$index",
  )
  val initiallyHasArt = remember(app?.packageName, introToken) { art != null }
  val hasLoadedBitmap = art?.grayBitmap != null && art.colorBitmap != null
  val artRevealAlpha by animateFloatAsState(
    targetValue = if (hasLoadedBitmap) 1f else 0f,
    animationSpec = tween(
      durationMillis = if (reducedMotion || initiallyHasArt) 0 else 400,
      easing = FrameMotion.Ease,
    ),
    label = "drawerArtReveal_$index",
  )

  val shadowBlurPx = with(LocalDensity.current) { pxToDp(26f).toPx() }
  val shadowOffsetYPx = with(LocalDensity.current) { pxToDp(18f).toPx() }
  val glowBlurPx = with(LocalDensity.current) { pxToDp(36f).toPx() }
  val entrySlidePx = with(LocalDensity.current) { pxToDp(36f).toPx() }
  val restoreSlidePx = with(LocalDensity.current) { pxToDp(60f).toPx() }
  val shadowPaint = remember { AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG) }
  val glowPaint = remember { AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG) }
  val glowColor = if (isAddCard) DrawerArtManager.NEUTRAL_GLOW else (art?.glowColor ?: DrawerArtManager.NEUTRAL_GLOW)

  val cardVisibilityAlpha = if (menuOwner) FrameColors.MENU_OWNER_DIM_ALPHA else if (isAddCard) (0.80f + 0.20f * focusColorAlpha) else 1f

  Box(
    modifier = Modifier
      .size(width = pxToDp(DRAWER_CW_PX), height = pxToDp(DRAWER_CH_PX))
      .onGloballyPositioned { coords ->
        val pos = coords.positionInRoot()
        onBounds(
          DrawerCardBounds(
            leftPx = pos.x / unitPx,
            topPx = pos.y / unitPx,
            rightPx = (pos.x + coords.size.width) / unitPx,
            bottomPx = (pos.y + coords.size.height) / unitPx,
          ),
        )
      }
      .graphicsLayer {
        val ep = entryProgress.value
        translationX = if (focused) focusedBumpX else 0f
        translationY = (1f - ep) * entrySlidePx + restoreSlidePx * restoreProgress +
          (if (focused) focusedBumpY else 0f)
        alpha = ep * (1f - restoreProgress)
        compositingStrategy = CompositingStrategy.ModulateAlpha
      },
  ) {
    Box(
      modifier = Modifier
        .matchParentSize()
        .graphicsLayer {
          scaleX = focusScale
          scaleY = focusScale
          alpha = cardVisibilityAlpha
          transformOrigin = TransformOrigin.Center
          compositingStrategy = CompositingStrategy.ModulateAlpha
        },
    ) {
      Box(
        modifier = Modifier
          .matchParentSize()
          .drawBehind {
            val a = focusColorAlpha
            if (a <= 0.01f) return@drawBehind
            val canvas = drawContext.canvas.nativeCanvas
            shadowPaint.color = Color(0f, 0f, 0f, 0.55f * a).toArgb()
            shadowPaint.maskFilter = BlurMaskFilter(shadowBlurPx, BlurMaskFilter.Blur.NORMAL)
            canvas.drawRect(0f, shadowOffsetYPx, size.width, size.height + shadowOffsetYPx, shadowPaint)

            glowPaint.color = glowColor.copy(alpha = glowColor.alpha * a).toArgb()
            glowPaint.maskFilter = BlurMaskFilter(glowBlurPx, BlurMaskFilter.Blur.NORMAL)
            canvas.drawRect(0f, 0f, size.width, size.height, glowPaint)
          },
      )

      if (isAddCard) {
        DrawerAddCardContent(focusColorAlpha = focusColorAlpha, modifier = Modifier.matchParentSize())
      } else if (art?.isBanner == true && art.grayBitmap != null && art.colorBitmap != null) {
        DrawerBannerCardContent(
          app = app,
          art = art,
          artRevealAlpha = artRevealAlpha,
          focusColorAlpha = focusColorAlpha,
          modifier = Modifier.matchParentSize(),
        )
      } else {
        DrawerIconCardContent(
          app = app,
          art = art,
          artRevealAlpha = artRevealAlpha,
          focusColorAlpha = focusColorAlpha,
          modifier = Modifier.matchParentSize(),
        )
      }

      Corners(
        visible = focused && !isRestoring,
        size = CornerSize.M,
        outsetHorizontal = pxToDp(14f),
        delayMs = 0,
        modifier = Modifier.matchParentSize(),
      )
    }

    if (focused && !isAddCard) {
      HoldIndicatorLine(
        active = holdActive,
        ownerWidthDp = pxToDp(DRAWER_CW_PX),
        modifier = Modifier
          .align(Alignment.BottomCenter)
          .offset(y = pxToDp(15f)),
      )
    }
  }
}

@Composable
private fun DrawerAddCardContent(
  focusColorAlpha: Float,
  modifier: Modifier = Modifier,
) {
  Box(
    modifier = modifier.border(
      width = pxToDp(1.5f),
      color = FrameColors.Ink.copy(alpha = 0.22f + 0.18f * focusColorAlpha),
    ),
    contentAlignment = Alignment.Center,
  ) {
    Column(
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.Center,
    ) {
      VectorIcon(
        imageVector = FrameIcons.Plus,
        tint = FrameColors.Ink,
        width = pxToDp(34f),
        height = pxToDp(34f),
      )
      Spacer(modifier = Modifier.height(pxToDp(20f)))
      Text(
        text = uppercaseUiText(stringResource(R.string.drawer_add_app)),
        style = FrameTypography.drawerAddTitle,
        color = FrameColors.Ink75,
        maxLines = 1,
      )
    }
  }
}

@Composable
private fun DrawerBannerCardContent(
  app: AppEntry,
  art: DrawerCardArt,
  artRevealAlpha: Float,
  focusColorAlpha: Float,
  modifier: Modifier = Modifier,
) {
  Box(modifier = modifier) {
    if (artRevealAlpha < 0.999f) {
      val cardContentAlpha = 0.80f + 0.20f * focusColorAlpha
      Box(
        modifier = Modifier
          .matchParentSize()
          .background(Color(0xFF161616).copy(alpha = cardContentAlpha)),
        contentAlignment = Alignment.Center,
      ) {
        Text(
          text = app.name,
          style = FrameTypography.drawerCardTitle,
          color = FrameColors.Ink.copy(alpha = cardContentAlpha),
          textAlign = TextAlign.Center,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier.fillMaxWidth(0.86f),
        )
      }
    }
    Box(
      modifier = Modifier
        .matchParentSize()
        .graphicsLayer { alpha = artRevealAlpha },
    ) {
      val grayLayerAlpha = (1f - focusColorAlpha) * 0.80f
      if (grayLayerAlpha > 0.001f) {
        Box(
          modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = grayLayerAlpha)),
        )
        Image(
          bitmap = art.grayBitmap!!,
          contentDescription = app.name,
          contentScale = ContentScale.Crop,
          filterQuality = FilterQuality.High,
          colorFilter = FrameColors.GrayInkTint,
          modifier = Modifier
            .fillMaxSize()
            .graphicsLayer { alpha = grayLayerAlpha },
        )
      }
      Image(
        bitmap = art.colorBitmap!!,
        contentDescription = null,
        contentScale = ContentScale.Crop,
        filterQuality = FilterQuality.High,
        modifier = Modifier
          .fillMaxSize()
          .graphicsLayer { alpha = focusColorAlpha },
      )
    }
  }
}

@Composable
private fun DrawerIconCardContent(
  app: AppEntry,
  art: DrawerCardArt?,
  artRevealAlpha: Float,
  focusColorAlpha: Float,
  modifier: Modifier = Modifier,
) {
  val cardContentAlpha = 0.80f + 0.20f * focusColorAlpha
  Box(
    modifier = modifier.background(Color(0xFF161616).copy(alpha = cardContentAlpha)),
    contentAlignment = Alignment.Center,
  ) {
    Column(
      modifier = Modifier.fillMaxWidth(0.86f),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.Center,
    ) {
      if (art?.grayBitmap != null && art.colorBitmap != null) {
        Box(
          modifier = Modifier
            .size(pxToDp(84f))
            .graphicsLayer { alpha = artRevealAlpha },
          contentAlignment = Alignment.Center,
        ) {
          Image(
            bitmap = art.grayBitmap,
            contentDescription = app.name,
            contentScale = ContentScale.Fit,
            filterQuality = FilterQuality.High,
            colorFilter = FrameColors.GrayInkTint,
            modifier = Modifier
              .fillMaxSize()
              .graphicsLayer { alpha = (1f - focusColorAlpha) * 0.80f },
          )
          Image(
            bitmap = art.colorBitmap,
            contentDescription = null,
            contentScale = ContentScale.Fit,
            filterQuality = FilterQuality.High,
            modifier = Modifier
              .fillMaxSize()
              .graphicsLayer { alpha = focusColorAlpha },
          )
        }
        Spacer(modifier = Modifier.height(pxToDp(18f)))
      }
      Text(
        text = app.name,
        style = FrameTypography.drawerCardTitle,
        color = FrameColors.Ink.copy(alpha = cardContentAlpha),
        textAlign = TextAlign.Center,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
    }
  }
}

@Composable
private fun SearchScreenOverlay(
  open: Boolean,
  scopeApp: AppEntry?,
  personName: String? = null,
  personLoading: Boolean = false,
  query: String,
  zone: SearchZone,
  keyboardTokens: List<SearchKeyToken>,
  keyIndex: Int,
  results: List<MediaItem>,
  availCount: Int,
  dividerIndex: Int,
  notInAppsById: Map<String, MediaItem>,
  resultIndex: Int,
  resultHoldActive: Boolean,
  clearLogoPair: ClearLogoPair?,
  clearLogoManager: ClearLogoManager,
  backdropManager: BackdropManager,
  visibleApps: List<AppEntry>,
  appsById: Map<String, AppEntry> = emptyMap(),
  providerMapRepository: ProviderMapRepository,
  logoProfiles: Map<String, LogoProfile>,
  lockedButtonWidthDp: Dp,
  keyboardRowBumpY: Float,
  focusedKeyBumpX: Float,
  emptyBumpY: Float,
  railBumpY: Float,
  focusedCardBumpX: Float,
  textMeasurer: TextMeasurer,
  densityScale: Float,
  modifier: Modifier = Modifier,
) {
  Overlay(
    open = open,
    kind = OverlayKind.MODE,
    drawBackground = false,
    modifier = modifier,
  ) {
    SearchScreenContent(
      open = open,
      scopeApp = scopeApp,
      personName = personName,
      personLoading = personLoading,
      query = query,
      zone = zone,
      keyboardTokens = keyboardTokens,
      keyIndex = keyIndex,
      results = results,
      availCount = availCount,
      dividerIndex = dividerIndex,
      notInAppsById = notInAppsById,
      resultIndex = resultIndex,
      resultHoldActive = resultHoldActive,
      clearLogoPair = clearLogoPair,
      clearLogoManager = clearLogoManager,
      backdropManager = backdropManager,
      visibleApps = visibleApps,
      appsById = appsById,
      providerMapRepository = providerMapRepository,
      logoProfiles = logoProfiles,
      lockedButtonWidthDp = lockedButtonWidthDp,
      keyboardRowBumpY = keyboardRowBumpY,
      focusedKeyBumpX = focusedKeyBumpX,
      emptyBumpY = emptyBumpY,
      railBumpY = railBumpY,
      focusedCardBumpX = focusedCardBumpX,
      textMeasurer = textMeasurer,
      densityScale = densityScale,
    )
  }
}

@Composable
private fun SearchScreenContent(
  open: Boolean,
  scopeApp: AppEntry?,
  personName: String?,
  personLoading: Boolean,
  query: String,
  zone: SearchZone,
  keyboardTokens: List<SearchKeyToken>,
  keyIndex: Int,
  results: List<MediaItem>,
  availCount: Int,
  dividerIndex: Int,
  notInAppsById: Map<String, MediaItem>,
  resultIndex: Int,
  resultHoldActive: Boolean,
  clearLogoPair: ClearLogoPair?,
  clearLogoManager: ClearLogoManager,
  backdropManager: BackdropManager,
  visibleApps: List<AppEntry>,
  appsById: Map<String, AppEntry>,
  providerMapRepository: ProviderMapRepository,
  logoProfiles: Map<String, LogoProfile>,
  lockedButtonWidthDp: Dp,
  keyboardRowBumpY: Float,
  focusedKeyBumpX: Float,
  emptyBumpY: Float,
  railBumpY: Float,
  focusedCardBumpX: Float,
  textMeasurer: TextMeasurer,
  densityScale: Float,
) {
  val reducedMotion = rememberReducedMotion()
  val focusedResult = if (zone == SearchZone.RESULTS) {
    results.getOrNull(resultIndex.coerceIn(0, (results.size - 1).coerceAtLeast(0)))
  } else {
    null
  }
  val inResults = zone == SearchZone.RESULTS && focusedResult != null

  val listState = rememberLazyListState()
  LaunchedEffect(zone, resultIndex, results.size) {
    if (zone == SearchZone.RESULTS && results.isNotEmpty()) {
      listState.animateScrollToItem((resultIndex - 1).coerceAtLeast(0))
    }
  }

  val cardBackdrops = remember { mutableStateMapOf<String, ImageBitmap>() }
  val cardLogos = remember { mutableStateMapOf<String, ClearLogoPair>() }
  val cardPortraits = remember { mutableStateMapOf<String, app.frame.launcher.ui.components.PortraitPair>() }
  SearchTileLoaderEffect(
    open = open,
    results = results,
    resultIndex = resultIndex,
    backdropManager = backdropManager,
    clearLogoManager = clearLogoManager,
    cardBackdrops = cardBackdrops,
    cardLogos = cardLogos,
    cardPortraits = cardPortraits,
  )

  Box(modifier = Modifier.fillMaxSize()) {
    SearchTopHeader(
      personName = personName,
      scopeApp = scopeApp,
      inResults = inResults,
      query = query,
    )

    if (personName != null) {
      if (personLoading || results.isEmpty()) {
        SearchPersonEmptyState(
          personName = personName,
          personLoading = personLoading,
          emptyBumpY = emptyBumpY,
        )
      }
    } else {
      SearchKeyboardSection(
        inResults = inResults,
        query = query,
        zone = zone,
        keyboardTokens = keyboardTokens,
        keyIndex = keyIndex,
        resultsEmpty = results.isEmpty(),
        scopeApp = scopeApp,
        keyboardRowBumpY = keyboardRowBumpY,
        focusedKeyBumpX = focusedKeyBumpX,
        emptyBumpY = emptyBumpY,
        reducedMotion = reducedMotion,
      )
    }

    if (inResults && focusedResult != null) {
      val isPerson = focusedResult.mediaType == "person"
      val inYourApps = !isPerson && focusedResult.id !in notInAppsById
      val primaryApp = if (inYourApps) resolvePrimaryApp(focusedResult, visibleApps, appsById) else null
      val provs = when {
        inYourApps && primaryApp != null -> resolveVisibleProviders(
          item = focusedResult,
          primaryApp = primaryApp,
          candidateApps = visibleApps,
          appsById = appsById,
        )
        !inYourApps && !isPerson && !focusedResult.trailerKey.isNullOrBlank() -> {
          val ytApp = appsById[LiveDataRules.YOUTUBE_APP_ID]
            ?: providerMapRepository.entries.firstOrNull { it.id == LiveDataRules.YOUTUBE_APP_ID }?.let { entry ->
              AppEntry(
                id = entry.id,
                name = entry.name,
                role = "video",
                packageName = entry.packageNameForRegion(java.util.Locale.getDefault().country),
                logoPath = entry.logoPath,
                installed = false,
              )
            }
          listOfNotNull(ytApp)
        }
        else -> emptyList()
      }
      val eyebrow = uppercaseUiText(
        when {
          isPerson -> if (focusedResult.line.equals("Directing", ignoreCase = true)) {
            stringResource(R.string.cast_role_director)
          } else {
            stringResource(R.string.search_person_role_actor)
          }
          !inYourApps -> stringResource(R.string.eyebrow_not_in_your_apps)
          focusedResult.progress != null -> stringResource(R.string.eyebrow_continue)
          else -> stringResource(R.string.eyebrow_in_your_apps)
        },
      )
      SearchResultInfoBlock(
        item = focusedResult,
        eyebrow = eyebrow,
        inYourApps = inYourApps,
        clearLogoPair = clearLogoPair,
        providers = provs,
        logoProfiles = logoProfiles,
        holdActive = resultHoldActive,
        lockedButtonWidthDp = lockedButtonWidthDp,
        textMeasurer = textMeasurer,
        densityScale = densityScale,
        modifier = Modifier
          .align(Alignment.BottomStart)
          .padding(start = pxToDp(120f), bottom = pxToDp(360f))
          .width(pxToDp(860f)),
      )
    }

    if (results.isNotEmpty()) {
      SearchResultsRail(
        results = results,
        availCount = availCount,
        dividerIndex = dividerIndex,
        notInAppsById = notInAppsById,
        inResults = inResults,
        keyboardVisible = personName == null && !inResults,
        zone = zone,
        resultIndex = resultIndex,
        listState = listState,
        cardBackdrops = cardBackdrops,
        cardLogos = cardLogos,
        cardPortraits = cardPortraits,
        backdropManager = backdropManager,
        clearLogoManager = clearLogoManager,
        railBumpY = railBumpY,
        focusedCardBumpX = focusedCardBumpX,
        reducedMotion = reducedMotion,
        modifier = Modifier.align(Alignment.BottomCenter),
      )
    }

    ScreenHint(
      items = buildSearchHintItems(
        personName = personName,
        zone = zone,
        resultsEmpty = results.isEmpty(),
        focusedResult = focusedResult,
        notInAppsById = notInAppsById,
      ),
    )
  }
}

@Composable
private fun SearchTileLoaderEffect(
  open: Boolean,
  results: List<MediaItem>,
  resultIndex: Int,
  backdropManager: BackdropManager,
  clearLogoManager: ClearLogoManager,
  cardBackdrops: MutableMap<String, ImageBitmap>,
  cardLogos: MutableMap<String, ClearLogoPair>,
  cardPortraits: MutableMap<String, app.frame.launcher.ui.components.PortraitPair>,
) {
  val context = LocalContext.current
  val httpClient = remember(context) { app.frame.launcher.FrameAppGraph.get(context).httpClient }
  val tileLoadScope = rememberCoroutineScope()
  val tileSemaphore = remember { Semaphore(6) }
  val inFlightBackdropPaths = remember { mutableSetOf<String>() }
  val inFlightLogoPaths = remember { mutableSetOf<String>() }
  val inFlightPortraitPaths = remember { mutableSetOf<String>() }
  DisposableEffect(open) {
    if (!open) {
      inFlightBackdropPaths.clear()
      inFlightLogoPaths.clear()
      inFlightPortraitPaths.clear()
    }
    onDispose {
      inFlightBackdropPaths.clear()
      inFlightLogoPaths.clear()
      inFlightPortraitPaths.clear()
    }
  }
  val tileWindow = if (open && results.isNotEmpty()) {
    val start = (resultIndex - 2).coerceAtLeast(0)
    val end = (resultIndex + 9).coerceAtMost(results.size)
    results.subList(start, end)
  } else {
    emptyList()
  }
  val tileWindowKey = tileWindow.joinToString("|") {
    val imgPath = it.posterPath?.takeIf { p -> p.isNotBlank() } ?: it.backdropPath
    "$imgPath:${it.logoPath.orEmpty()}:${it.ownImageUrl.orEmpty()}"
  }
  LaunchedEffect(open, tileWindowKey) {
    if (!open || tileWindow.isEmpty()) return@LaunchedEffect
    tileWindow.forEach { item ->
      if (item.mediaType == "person") {
        val pPath = item.ownImageUrl
        if (!pPath.isNullOrBlank() && !cardPortraits.containsKey(pPath) && inFlightPortraitPaths.add(pPath)) {
          tileLoadScope.launch {
            try {
              val loaded = tileSemaphore.withPermit {
                app.frame.launcher.ui.components.loadPortraitPair(context.cacheDir, httpClient, pPath)
              }
              if (loaded != null) cardPortraits[pPath] = loaded
            } finally {
              inFlightPortraitPaths.remove(pPath)
            }
          }
        }
        return@forEach
      }
      val bPath = item.posterPath?.takeIf { it.isNotBlank() } ?: item.backdropPath
      if (bPath.isNotBlank() && !cardBackdrops.containsKey(bPath) && inFlightBackdropPaths.add(bPath)) {
        val memHit = backdropManager.peekSearchTileBackdrop(bPath)
        if (memHit != null) {
          cardBackdrops[bPath] = memHit
          inFlightBackdropPaths.remove(bPath)
        } else {
          tileLoadScope.launch {
            try {
              val loaded = tileSemaphore.withPermit { backdropManager.loadSearchTileBackdrop(bPath) }
              if (loaded != null) cardBackdrops[bPath] = loaded
            } finally {
              inFlightBackdropPaths.remove(bPath)
            }
          }
        }
      }
      val logoPath = item.logoPath
      if (!logoPath.isNullOrBlank() && !cardLogos.containsKey(logoPath) && inFlightLogoPaths.add(logoPath)) {
        val cachedLogo = clearLogoManager.getCached(logoPath)
        if (cachedLogo != null) {
          cardLogos[logoPath] = cachedLogo
          inFlightLogoPaths.remove(logoPath)
        } else {
          tileLoadScope.launch {
            try {
              val loadedLogo = tileSemaphore.withPermit { clearLogoManager.load(logoPath) }
              if (loadedLogo != null) cardLogos[logoPath] = loadedLogo
            } finally {
              inFlightLogoPaths.remove(logoPath)
            }
          }
        }
      }
    }
  }
}

@Composable
private fun SearchTopHeader(
  personName: String?,
  scopeApp: AppEntry?,
  inResults: Boolean,
  query: String,
) {
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .padding(start = pxToDp(120f), end = pxToDp(120f), top = pxToDp(66f)),
    horizontalArrangement = Arrangement.SpaceBetween,
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      VectorIcon(
        imageVector = FrameIcons.SearchButton,
        tint = FrameColors.Ink55,
        width = pxToDp(18f),
        height = pxToDp(18f),
      )
      Spacer(modifier = Modifier.width(pxToDp(14f)))
      Text(
        text = uppercaseUiText(stringResource(R.string.search_title)),
        style = FrameTypography.searchScope,
        color = FrameColors.Ink55,
      )
      if (personName != null) {
        Text(
          text = " · ${uppercaseSpecialName(personName)}",
          style = FrameTypography.searchScope,
          color = FrameColors.Ink55,
        )
      } else if (scopeApp != null) {
        val scopeTemplate = stringResource(R.string.search_scope_in, PROPER_NAME_SENTINEL)
        val scopeDisplay = formatUppercaseWithProperName(
          templateWithSentinel = scopeTemplate,
          sentinel = PROPER_NAME_SENTINEL,
          properName = scopeApp.name,
          uiLanguageTag = LocalUiLanguage.current,
        )
        Text(
          text = " · $scopeDisplay",
          style = FrameTypography.searchScope,
          color = FrameColors.Ink55,
        )
      }
      if (personName == null && inResults && query.isNotBlank()) {
        Text(
          text = uppercaseUiText(" · ${stringResource(R.string.search_quoted, query)}"),
          style = FrameTypography.searchScope,
          color = FrameColors.Ink,
        )
      }
    }
    if (personName == null) {
      HintLine(
        items = listOf(stringResource(R.string.key_back) to stringResource(R.string.hint_delete)),
        style = FrameTypography.searchScope,
      )
    }
  }
}

@Composable
private fun SearchPersonEmptyState(
  personName: String,
  personLoading: Boolean,
  emptyBumpY: Float,
) {
  Column(
    modifier = Modifier
      .padding(start = pxToDp(120f), top = pxToDp(400f))
      .widthIn(max = pxToDp(900f))
      .graphicsLayer { translationY = emptyBumpY },
  ) {
    if (personLoading) {
      LoadingState(
        active = true,
        label = stringResource(R.string.search_person_loading),
        variant = LoadingVariant.INLINE,
        regionWidth = pxToDp(260f),
      )
    } else {
      Text(
        text = stringResource(R.string.search_person_empty, personName),
        style = FrameTypography.searchEmptyTitle,
        color = FrameColors.Ink86,
      )
    }
  }
}

@Composable
private fun SearchKeyboardSection(
  inResults: Boolean,
  query: String,
  zone: SearchZone,
  keyboardTokens: List<SearchKeyToken>,
  keyIndex: Int,
  resultsEmpty: Boolean,
  scopeApp: AppEntry?,
  keyboardRowBumpY: Float,
  focusedKeyBumpX: Float,
  emptyBumpY: Float,
  reducedMotion: Boolean,
) {
  val kbShiftState = animateFloatAsState(
    targetValue = if (inResults) 1f else 0f,
    animationSpec = tween(durationMillis = if (reducedMotion) 0 else 500, easing = FrameMotion.Ease),
    label = "searchKbShift",
  )
  val caretTransition = rememberInfiniteTransition(label = "caretBlink")
  val caretAlpha by caretTransition.animateFloat(
    initialValue = 1f,
    targetValue = 0f,
    animationSpec = infiniteRepeatable(
      animation = tween(durationMillis = 500, easing = LinearEasing),
      repeatMode = RepeatMode.Reverse,
    ),
    label = "caretAlpha",
  )

  Box(
    modifier = Modifier
      .fillMaxSize()
      .graphicsLayer {
        val k = kbShiftState.value
        alpha = 1f - k
        translationY = -pxToDp(24f).toPx() * k
        compositingStrategy = CompositingStrategy.ModulateAlpha
      },
  ) {
    Row(
      modifier = Modifier.padding(start = pxToDp(120f), end = pxToDp(120f), top = pxToDp(150f)),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      if (query.isEmpty()) {
        Text(
          text = stringResource(R.string.search_placeholder),
          style = FrameTypography.searchPlaceholder,
          color = FrameColors.Ink35,
          maxLines = 1,
        )
      } else {
        Text(
          text = uppercaseUiText(query),
          style = FrameTypography.searchQuery,
          color = FrameColors.Ink,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier.weight(1f, fill = false),
        )
      }
      Spacer(modifier = Modifier.width(pxToDp(10f)))
      Box(
        modifier = Modifier
          .width(pxToDp(4f))
          .height(pxToDp(56f))
          .graphicsLayer { alpha = caretAlpha }
          .background(FrameColors.Ink),
      )
    }

    SearchKeyboardGrid(
      keyboardTokens = keyboardTokens,
      zone = zone,
      keyIndex = keyIndex,
      keyboardRowBumpY = keyboardRowBumpY,
      focusedKeyBumpX = focusedKeyBumpX,
      reducedMotion = reducedMotion,
    )

    if (resultsEmpty) {
      SearchEmptyQueryState(
        query = query,
        scopeApp = scopeApp,
        emptyBumpY = emptyBumpY,
      )
    }
  }
}

@Composable
private fun SearchKeyboardGrid(
  keyboardTokens: List<SearchKeyToken>,
  zone: SearchZone,
  keyIndex: Int,
  keyboardRowBumpY: Float,
  focusedKeyBumpX: Float,
  reducedMotion: Boolean,
) {
  val rows = remember(keyboardTokens) { keyboardTokens.groupBy { it.row }.toSortedMap() }
  Column(
    modifier = Modifier
      .padding(
        start = pxToDp(SearchKeyboardRules.GRID_LEFT_PX),
        top = pxToDp(SearchKeyboardRules.GRID_TOP_PX),
      )
      .graphicsLayer { translationY = keyboardRowBumpY },
    verticalArrangement = Arrangement.spacedBy(pxToDp(SearchKeyboardRules.KEY_GAP_Y_PX)),
  ) {
    var flatIdx = 0
    for (rowTokens in rows.values) {
      Row(
        horizontalArrangement = Arrangement.spacedBy(pxToDp(SearchKeyboardRules.KEY_GAP_X_PX)),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        for (tok in rowTokens) {
          val myIdx = flatIdx++
          val focused = zone == SearchZone.KEYBOARD && myIdx == keyIndex
          val targetScale = if (focused) 1.3f else 1f
          val kScaleState = animateFloatAsState(
            targetValue = targetScale,
            animationSpec = tween(durationMillis = if (reducedMotion) 0 else 350, easing = FrameMotion.Spring),
            label = "sKey_$myIdx",
          )
          val keyTint = if (focused) FrameColors.Ink else FrameColors.Ink45
          Box(
            modifier = Modifier
              .size(
                width = pxToDp(SearchKeyboardRules.KEY_WIDTH_PX),
                height = pxToDp(SearchKeyboardRules.KEY_HEIGHT_PX),
              )
              .graphicsLayer {
                val s = kScaleState.value
                scaleX = s
                scaleY = s
                translationX = if (focused) focusedKeyBumpX else 0f
              },
            contentAlignment = Alignment.Center,
          ) {
            Corners(
              visible = focused,
              size = CornerSize.S,
              delayMs = 0,
              modifier = Modifier.matchParentSize(),
            )
            when (tok.kind) {
              SearchKeyKind.CHAR -> {
                Text(
                  text = tok.label,
                  style = FrameTypography.searchKey,
                  color = keyTint,
                )
              }
              SearchKeyKind.SPACE -> {
                VectorIcon(
                  imageVector = FrameIcons.Spacebar,
                  tint = keyTint,
                  width = pxToDp(22f),
                  height = pxToDp(22f),
                )
              }
              SearchKeyKind.DELETE -> {
                VectorIcon(
                  imageVector = FrameIcons.Backspace,
                  tint = keyTint,
                  width = pxToDp(22f),
                  height = pxToDp(22f),
                )
              }
              SearchKeyKind.MIC -> {
                VectorIcon(
                  imageVector = FrameIcons.Mic,
                  tint = keyTint,
                  width = pxToDp(22f),
                  height = pxToDp(22f),
                )
              }
            }
          }
        }
      }
    }
  }
}

@Composable
private fun SearchEmptyQueryState(
  query: String,
  scopeApp: AppEntry?,
  emptyBumpY: Float,
) {
  Column(
    modifier = Modifier
      .padding(
        start = pxToDp(app.frame.launcher.domain.rules.SearchKeyboardRules.rightAreaLeftPx()),
        top = pxToDp(app.frame.launcher.domain.rules.SearchKeyboardRules.GRID_TOP_PX),
        end = pxToDp(120f),
      )
      .widthIn(max = pxToDp(900f))
      .graphicsLayer { translationY = emptyBumpY },
  ) {
    val emptyTitle = if (query.isBlank()) {
      stringResource(R.string.search_empty_prompt)
    } else {
      stringResource(R.string.search_empty_no_results, query)
    }
    val emptySub = when {
      query.isBlank() && scopeApp != null -> stringResource(R.string.search_empty_sub_scoped, scopeApp.name)
      query.isBlank() -> stringResource(R.string.search_empty_sub_default)
      else -> stringResource(R.string.search_empty_sub_retry)
    }
    Text(text = emptyTitle, style = FrameTypography.searchEmptyTitle, color = FrameColors.Ink86)
    Spacer(modifier = Modifier.height(pxToDp(12f)))
    Text(text = emptySub, style = FrameTypography.searchEmptySub, color = FrameColors.Ink55)
  }
}

@Composable
private fun SearchResultsRail(
  results: List<MediaItem>,
  availCount: Int,
  dividerIndex: Int,
  notInAppsById: Map<String, MediaItem>,
  inResults: Boolean,
  keyboardVisible: Boolean,
  zone: SearchZone,
  resultIndex: Int,
  listState: LazyListState,
  cardBackdrops: Map<String, ImageBitmap>,
  cardLogos: Map<String, ClearLogoPair>,
  cardPortraits: Map<String, app.frame.launcher.ui.components.PortraitPair>,
  backdropManager: BackdropManager,
  clearLogoManager: ClearLogoManager,
  railBumpY: Float,
  focusedCardBumpX: Float,
  reducedMotion: Boolean,
  modifier: Modifier = Modifier,
) {
  val notAvailCount = results.count { it.id in notInAppsById }
  val slabelText = if (!inResults) {
    val leftPart = if (availCount > 0) {
      pluralStringResource(R.plurals.search_summary_in_apps, availCount, availCount)
    } else {
      stringResource(R.string.search_summary_none_in_apps)
    }
    if (notAvailCount > 0) {
      pluralStringResource(R.plurals.search_summary_elsewhere_suffix, notAvailCount, leftPart, notAvailCount)
    } else {
      leftPart
    }
  } else {
    null
  }

  val railStartPx by animateFloatAsState(
    targetValue = if (keyboardVisible) app.frame.launcher.domain.rules.SearchKeyboardRules.rightAreaLeftPx() else 120f,
    animationSpec = tween(durationMillis = if (reducedMotion) 0 else 500, easing = FrameMotion.Ease),
    label = "searchRailStart",
  )

  Column(
    modifier = modifier
      .fillMaxWidth()
      .padding(bottom = pxToDp(92f))
      .graphicsLayer { translationY = railBumpY },
  ) {
    if (slabelText != null) {
      Text(
        text = uppercaseUiText(slabelText),
        style = FrameTypography.appsCounter,
        color = FrameColors.Ink55,
        modifier = Modifier.padding(start = pxToDp(railStartPx), bottom = pxToDp(20f)),
      )
    }

    LazyRow(
      state = listState,
      modifier = Modifier
        .fillMaxWidth()
        .height(pxToDp(314f)),
      contentPadding = PaddingValues(
        start = pxToDp(railStartPx),
        end = pxToDp(120f),
        top = pxToDp(16f),
        bottom = pxToDp(16f),
      ),
      horizontalArrangement = Arrangement.spacedBy(pxToDp(28f)),
      verticalAlignment = Alignment.Bottom,
    ) {
      itemsIndexed(results, key = { _, it -> it.id }) { idx, cardItem ->
        Row(
          verticalAlignment = Alignment.Bottom,
          horizontalArrangement = Arrangement.spacedBy(pxToDp(28f)),
        ) {
          if (idx == dividerIndex && dividerIndex > 0 && dividerIndex < results.size) {
            Box(
              modifier = Modifier
                .height(pxToDp(app.frame.launcher.ui.components.PortraitCardTokens.HEIGHT_PX))
                .padding(horizontal = pxToDp(8f)),
              contentAlignment = Alignment.Center,
            ) {
              Box(
                modifier = Modifier
                  .width(pxToDp(1f))
                  .height(pxToDp(168f))
                  .background(FrameColors.Ink20),
              )
            }
          }
          val cardImgPath = cardItem.posterPath?.takeIf { it.isNotBlank() } ?: cardItem.backdropPath
          SearchResultCard(
            cardItem = cardItem,
            focused = zone == SearchZone.RESULTS && idx == resultIndex,
            notAvail = cardItem.id in notInAppsById,
            cardBmp = if (cardItem.mediaType == "person") {
              null
            } else {
              cardBackdrops[cardImgPath]
                ?: backdropManager.peekSearchTileBackdrop(cardImgPath)
            },
            cardLogoPair = if (cardItem.mediaType == "person") {
              null
            } else {
              cardItem.logoPath?.let { cardLogos[it] ?: clearLogoManager.getCached(it) }
            },
            cardPortrait = if (cardItem.mediaType == "person") {
              cardItem.ownImageUrl?.let { cardPortraits[it] }
            } else {
              null
            },
            focusedCardBumpX = focusedCardBumpX,
            reducedMotion = reducedMotion,
          )
        }
      }
    }
  }
}

@Composable
private fun SearchResultCard(
  cardItem: MediaItem,
  focused: Boolean,
  notAvail: Boolean,
  cardBmp: ImageBitmap?,
  cardLogoPair: ClearLogoPair?,
  cardPortrait: app.frame.launcher.ui.components.PortraitPair?,
  focusedCardBumpX: Float,
  reducedMotion: Boolean,
) {
  val isPerson = cardItem.mediaType == "person"
  val cardAlpha = when {
    focused && notAvail -> 0.80f
    focused -> 1.0f
    notAvail -> 0.32f
    else -> 0.60f
  }
  val cardWidthPx = app.frame.launcher.ui.components.PortraitCardTokens.WIDTH_PX
  val cardHeightPx = app.frame.launcher.ui.components.PortraitCardTokens.HEIGHT_PX
  val cScaleState = animateFloatAsState(
    targetValue = if (focused) FocusScale.forCard(cardWidthPx) else 1.0f,
    animationSpec = tween(durationMillis = if (reducedMotion) 0 else 450, easing = FrameMotion.Ease),
    label = "sCard_${cardItem.id}",
  )
  val hasImage = if (isPerson) cardPortrait != null else cardBmp != null
  val imageAlphaState = animateFloatAsState(
    targetValue = if (hasImage) 1f else 0f,
    animationSpec = tween(durationMillis = if (reducedMotion) 0 else FrameMotion.DEVELOP_FOCUS_MS, easing = FrameMotion.Develop),
    label = "sCardImg_${cardItem.id}",
  )

  Box(
    modifier = Modifier
      .size(width = pxToDp(cardWidthPx), height = pxToDp(cardHeightPx))
      .graphicsLayer {
        val s = cScaleState.value
        scaleX = s
        scaleY = s
        translationX = if (focused) focusedCardBumpX else 0f
        alpha = cardAlpha
        transformOrigin = TransformOrigin(0.5f, 1f)
      }
      .background(FrameColors.Ink11),
  ) {
    if (isPerson) {
      if (cardPortrait != null) {
        Image(
          bitmap = if (focused) cardPortrait.color else cardPortrait.gray,
          contentDescription = cardItem.title,
          contentScale = ContentScale.Crop,
          alignment = Alignment.TopCenter,
          colorFilter = if (focused) null else FrameColors.GrayInkTint,
          modifier = Modifier
            .fillMaxSize()
            .graphicsLayer { alpha = imageAlphaState.value },
        )
      }
      val roleText = if (cardItem.line.equals("Directing", ignoreCase = true)) {
        stringResource(R.string.cast_role_director)
      } else {
        stringResource(R.string.search_person_role_actor)
      }
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .align(Alignment.BottomCenter)
          .background(
            Brush.verticalGradient(
              colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.85f)),
            ),
          )
          .padding(start = pxToDp(14f), end = pxToDp(14f), top = pxToDp(28f), bottom = pxToDp(10f)),
      ) {
        Text(
          text = uppercaseUiText(cardItem.title),
          style = FrameTypography.searchCardTitle,
          color = FrameColors.Ink,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
        Text(
          text = uppercaseUiText(roleText),
          style = FrameTypography.appsCounter,
          color = FrameColors.Ink60,
          maxLines = 1,
        )
      }
    } else if (cardBmp != null) {
      Image(
        bitmap = cardBmp,
        contentDescription = cardItem.title,
        contentScale = ContentScale.Crop,
        colorFilter = if (notAvail) DesaturatedCardColorFilter else null,
        modifier = Modifier
          .fillMaxSize()
          .graphicsLayer { alpha = imageAlphaState.value },
      )
    }
    if (!isPerson && cardLogoPair != null) {
      Box(
        modifier = Modifier
          .fillMaxWidth()
          .fillMaxHeight(0.40f)
          .align(Alignment.BottomCenter)
          .background(
            Brush.verticalGradient(
              colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.65f * imageAlphaState.value)),
            ),
          ),
      )
      val maxLogoW = cardWidthPx * 0.72f
      val maxLogoH = 44f
      val natW = cardLogoPair.widthPx.toFloat().coerceAtLeast(1f)
      val natH = cardLogoPair.heightPx.toFloat().coerceAtLeast(1f)
      val logoScale = minOf(maxLogoW / natW, maxLogoH / natH)
      Image(
        bitmap = if (notAvail) cardLogoPair.gray else cardLogoPair.color,
        contentDescription = cardItem.title,
        contentScale = ContentScale.Fit,
        filterQuality = FilterQuality.High,
        colorFilter = if (notAvail) FrameColors.GrayInkTint else null,
        modifier = Modifier
          .align(Alignment.BottomStart)
          .padding(start = pxToDp(12f), bottom = pxToDp(12f))
          .size(width = pxToDp(natW * logoScale), height = pxToDp(natH * logoScale)),
      )
    } else if (!isPerson) {
      Box(
        modifier = Modifier
          .fillMaxWidth()
          .align(Alignment.BottomCenter)
          .background(
            Brush.verticalGradient(
              colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.85f * imageAlphaState.value)),
            ),
          )
          .padding(start = pxToDp(14f), end = pxToDp(14f), top = pxToDp(34f), bottom = pxToDp(10f)),
      ) {
        Text(
          text = uppercaseMediaTitle(cardItem.title, cardItem.titleLanguageTag, cardItem.englishTitle, LocalUiLanguage.current),
          style = FrameTypography.searchCardTitle,
          color = FrameColors.Ink,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }
    }

    Corners(
      visible = focused,
      size = CornerSize.M,
      outsetHorizontal = pxToDp(app.frame.launcher.ui.components.PortraitCardTokens.CORNER_OUTSET_PX),
      delayMs = 0,
      modifier = Modifier.matchParentSize(),
    )
  }
}

@Composable
private fun buildSearchHintItems(
  personName: String?,
  zone: SearchZone,
  resultsEmpty: Boolean,
  focusedResult: MediaItem?,
  notInAppsById: Map<String, MediaItem>,
): List<Pair<String, String>> {
  val keyOkCap = stringResource(R.string.key_ok)
  val keyBackCap = stringResource(R.string.key_back)
  val keyMicCap = stringResource(R.string.key_mic)
  val keyTypeLabel = stringResource(R.string.hint_type)
  val keyDeleteLabel = stringResource(R.string.hint_delete)
  val keyVoiceLabel = stringResource(R.string.hint_voice_search)
  val keySelectLabel = stringResource(R.string.hint_select)
  val keyTrailerLabel = stringResource(R.string.hint_trailer)
  val keyKeyboardLabel = stringResource(R.string.hint_keyboard)
  val hasFocusedTrailer = focusedResult != null && !focusedResult.trailerKey.isNullOrBlank()
  return when {
    personName != null && focusedResult != null && focusedResult.id !in notInAppsById -> buildList {
      add("← →" to keySelectLabel)
      add(keyOkCap to stringResource(R.string.hint_play))
      if (hasFocusedTrailer) add(stringResource(R.string.key_ok_hold) to keyTrailerLabel)
      add(keyBackCap to stringResource(R.string.hint_close))
    }
    personName != null && focusedResult != null -> buildList {
      add("← →" to keySelectLabel)
      if (hasFocusedTrailer) add(keyOkCap to keyTrailerLabel)
      add(keyBackCap to stringResource(R.string.hint_close))
    }
    personName != null -> listOf(keyBackCap to stringResource(R.string.hint_close))
    zone == SearchZone.KEYBOARD && !resultsEmpty -> listOf(
      keyOkCap to keyTypeLabel,
      keyBackCap to keyDeleteLabel,
      "↓" to stringResource(R.string.hint_results),
      keyMicCap to keyVoiceLabel,
    )
    zone == SearchZone.KEYBOARD -> listOf(
      keyOkCap to keyTypeLabel,
      keyBackCap to keyDeleteLabel,
      keyMicCap to keyVoiceLabel,
    )
    focusedResult != null && focusedResult.mediaType == "person" -> listOf(
      "← →" to keySelectLabel,
      keyOkCap to stringResource(R.string.hint_open),
      "↑" to keyKeyboardLabel,
    )
    focusedResult != null && focusedResult.id !in notInAppsById -> buildList {
      add("← →" to keySelectLabel)
      add(keyOkCap to stringResource(R.string.hint_play))
      if (hasFocusedTrailer) add(stringResource(R.string.key_ok_hold) to keyTrailerLabel)
      add("↑" to keyKeyboardLabel)
    }
    else -> buildList {
      add("← →" to keySelectLabel)
      if (hasFocusedTrailer) add(keyOkCap to keyTrailerLabel)
      add("↑" to keyKeyboardLabel)
    }
  }
}

@Composable
private fun SearchResultInfoBlock(
  item: MediaItem,
  eyebrow: String,
  inYourApps: Boolean,
  clearLogoPair: ClearLogoPair?,
  providers: List<AppEntry>,
  logoProfiles: Map<String, LogoProfile>,
  holdActive: Boolean,
  lockedButtonWidthDp: Dp,
  textMeasurer: TextMeasurer,
  densityScale: Float,
  modifier: Modifier = Modifier,
) {
  val reducedMotion = rememberReducedMotion()
  val entryAlpha = remember(item.id) { Animatable(if (reducedMotion) 1f else 0f) }
  val entryOffsetX = remember(item.id) { Animatable(if (reducedMotion) 0f else 18f * densityScale) }
  LaunchedEffect(item.id, reducedMotion) {
    if (reducedMotion) {
      entryAlpha.snapTo(1f)
      entryOffsetX.snapTo(0f)
    } else {
      coroutineScope {
        launch { entryAlpha.animateTo(1f, tween(250, easing = FrameMotion.Ease)) }
        launch { entryOffsetX.animateTo(0f, tween(700, easing = FrameMotion.Ease)) }
      }
    }
  }

  val isPerson = item.mediaType == "person"
  val hasTrailer = !item.trailerKey.isNullOrBlank()
  val showHoldBadge = app.frame.launcher.domain.rules.SearchRules.shouldShowButtonHoldHint(searchOpen = true)

  Box(
    modifier = modifier.graphicsLayer {
      alpha = entryAlpha.value
      translationX = entryOffsetX.value
      compositingStrategy = CompositingStrategy.ModulateAlpha
    },
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .padding(bottom = pxToDp(50f)),
      horizontalAlignment = Alignment.Start,
    ) {
      Text(text = eyebrow, style = FrameTypography.edge, color = FrameColors.Ink60)
      Spacer(modifier = Modifier.height(pxToDp(24f)))

      if (isPerson) {
        Text(
          text = uppercaseUiText(item.title),
          style = FrameTypography.logoTxt(titleFitPx(item.title)),
          color = FrameColors.Ink,
          maxLines = 2,
          overflow = TextOverflow.Ellipsis,
        )
        Spacer(modifier = Modifier.height(pxToDp(28f)))
        ActionButton(
          icon = FrameIcons.Play,
          label = stringResource(R.string.search_person_view_titles),
          subLabel = "",
          progress = null,
          minWidthDp = lockedButtonWidthDp,
          focused = true,
          showCorners = true,
          cornerReplayKey = item.id,
        )
        return@Column
      }

      when {
        !item.logoPath.isNullOrBlank() && clearLogoPair != null -> {
          val natW = clearLogoPair.widthPx.toFloat().coerceAtLeast(1f)
          val natH = clearLogoPair.heightPx.toFloat().coerceAtLeast(1f)
          val scale = minOf(1f, 520f / natW, 130f / natH)
          Image(
            bitmap = clearLogoPair.color,
            contentDescription = item.title,
            contentScale = ContentScale.Fit,
            modifier = Modifier.size(width = pxToDp(natW * scale), height = pxToDp(natH * scale)),
          )
        }
        !item.logoPath.isNullOrBlank() -> {
          Spacer(modifier = Modifier.height(pxToDp(120f)))
        }
        else -> {
          Text(
            text = uppercaseMediaTitle(item.title, item.titleLanguageTag, item.englishTitle, LocalUiLanguage.current),
            style = FrameTypography.logoTxt(titleFitPx(item.title)),
            color = FrameColors.Ink,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
          )
        }
      }

      Spacer(modifier = Modifier.height(pxToDp(22f)))
      val searchContext = LocalContext.current
      val resources = searchContext.resources
      val genreTable = remember(searchContext) { GenreTable.fromContext(searchContext) }
      val uiLanguage = LocalUiLanguage.current
      if (inYourApps) {
        val runtimeScale = runtimeTypeScaleMultiplier
        val runtimeSub12 = runtimeSub12ScaleMultiplier
        val resolvedGenre = remember(item.id, item.genreIds, item.genre, uiLanguage, genreTable) {
          genreTable.resolveForItem(item, uiLanguage)
        }
        val fitted = remember(item.id, resolvedGenre, densityScale, runtimeScale, runtimeSub12, uiLanguage) {
          MetaLineFitter.fit(
            kind = ButtonWidthMeasurer.kindLabelFor(resources, item.kind),
            yearOrChannel = item.year,
            rawGenre = resolvedGenre,
            dur = ButtonWidthMeasurer.durationLabelFor(resources, item),
            uiLanguageTag = uiLanguage,
            textMeasurer = textMeasurer,
            densityScale = densityScale,
          )
        }
        MetaRowRaw(fitted.leading, fitted.genreText, fitted.trailing, item.live, fitted.needsEllipsisOnSingleGenre)
      } else {
        MetaRowRaw(
          listOf(uppercaseUiText(ButtonWidthMeasurer.kindLabelFor(resources, item.kind))),
          null,
          null,
          false,
          false,
        )
      }

      Spacer(modifier = Modifier.height(pxToDp(14f)))
      Text(
        text = item.line,
        style = FrameTypography.line,
        color = FrameColors.Ink86,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.widthIn(max = pxToDp(740f)),
      )

      if (inYourApps || hasTrailer) {
        Spacer(modifier = Modifier.height(pxToDp(28f)))
        val primaryInstalled = providers.firstOrNull()?.installed ?: true
        Row(
          modifier = Modifier.wrapContentWidth(align = Alignment.Start, unbounded = true),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          ActionButton(
            icon = FrameIcons.Play,
            label = if (inYourApps) {
              ButtonWidthMeasurer.actionLabelFor(resources, item, installedPrimaryApp = primaryInstalled)
            } else {
              stringResource(R.string.action_watch_trailer)
            },
            subLabel = if (inYourApps) ButtonWidthMeasurer.actionSubFor(resources, item) else "",
            progress = if (inYourApps) item.progress else null,
            minWidthDp = lockedButtonWidthDp,
            focused = true,
            showCorners = true,
            cornerReplayKey = item.id,
          )
          if (providers.isNotEmpty()) {
            Spacer(modifier = Modifier.width(pxToDp(56f)))
            ProviderLogoRow(
              itemKey = "s_${item.id}",
              providers = providers,
              logoProfiles = logoProfiles,
              grayscaleLocked = false,
              startColored = true,
            )
          }
        }
      }
    }

    if (showHoldBadge) {
      OptionsLabel(
        itemKey = "s_${item.id}",
        keyLabel = stringResource(R.string.key_ok),
        actionLabel = stringResource(R.string.trailer_badge_hold),
        holdActive = holdActive,
        modifier = Modifier
          .align(Alignment.BottomStart)
          .padding(bottom = pxToDp(5f)),
      )
    }
  }
}
