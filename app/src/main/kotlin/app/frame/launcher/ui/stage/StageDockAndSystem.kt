package app.frame.launcher.ui.stage

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.tv.material3.Text
import app.frame.launcher.BuildConfig
import app.frame.launcher.R
import app.frame.launcher.data.SystemBandItem
import app.frame.launcher.data.model.AppEntry
import app.frame.launcher.data.model.MediaItem
import app.frame.launcher.domain.rules.ContentMenuOption
import app.frame.launcher.domain.rules.FramePanelRules
import app.frame.launcher.domain.rules.FramePanelSection
import app.frame.launcher.domain.rules.SupportLinkRules
import app.frame.launcher.domain.rules.LogoInkEqualizer
import app.frame.launcher.domain.rules.LocalLogoNoneIds
import app.frame.launcher.domain.rules.LogoProfile
import app.frame.launcher.domain.rules.LogoSlotRules
import app.frame.launcher.domain.rules.uppercaseMediaTitle
import app.frame.launcher.domain.rules.uppercaseSpecialName
import app.frame.launcher.domain.rules.uppercaseUiText
import app.frame.launcher.ui.components.CornerSize
import app.frame.launcher.ui.components.Corners
import app.frame.launcher.ui.components.ElementHint
import app.frame.launcher.ui.components.FocusScale
import app.frame.launcher.ui.components.FrameBrandMark
import app.frame.launcher.ui.components.FrameCorners
import app.frame.launcher.ui.components.FrameMenu
import app.frame.launcher.ui.components.FrameMenuModel
import app.frame.launcher.ui.components.HoldIndicatorDotOrLine
import app.frame.launcher.ui.components.MenuAnchorRect
import app.frame.launcher.ui.components.MenuPreferredSide
import app.frame.launcher.ui.icons.FrameIcons
import app.frame.launcher.ui.theme.FrameColors
import app.frame.launcher.ui.theme.FrameMotion
import app.frame.launcher.ui.theme.FrameTypography
import app.frame.launcher.ui.theme.pxToDp
import app.frame.launcher.ui.theme.rememberReducedMotion
import app.frame.launcher.ui.theme.runtimeSub12ScaleMultiplier
import app.frame.launcher.ui.theme.runtimeTypeScaleMultiplier
import kotlin.math.ceil
import kotlin.math.min
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
internal fun StageMainUiLayer(
  state: StageStateHolder,
  derived: StageDerivedState,
  unitPx: Float,
) {
  val cinemaMode = state.cinemaLayerOn
  val cinemaReturning = state.cinemaReturning
  val searchOpen = state.searchOpen
  val appsModalOpen = state.appsModalOpen
  val castPanelItem = state.castPanelItem
  val systemBandOpen = state.systemBandOpen
  val reducedMotion = state.reducedMotion
  val displayedEmptyFrameActive = derived.displayedEmptyFrameActive
  val displayedEmptyApp = derived.displayedEmptyApp
  val isBToNormalTransitioning = state.isBToNormalTransitioning
  val hoveredDockApp = derived.hoveredDockApp
  val dockOpen = state.dockOpen
  val contextMenuApp = state.contextMenuApp

  val uiLayerOpacityState = animateFloatAsState(
    targetValue = when {
      cinemaMode || cinemaReturning || searchOpen || appsModalOpen || castPanelItem != null -> 0f
      systemBandOpen -> 0.25f
      else -> 1f
    },
    animationSpec = tween(
      durationMillis = if (reducedMotion || cinemaReturning) 0 else 600,
      easing = FrameMotion.Ease,
    ),
    label = "uiLayerOpacity",
  )

  Box(
    modifier = Modifier
      .fillMaxSize()
      .graphicsLayer {
        alpha = uiLayerOpacityState.value
        compositingStrategy = CompositingStrategy.ModulateAlpha
      },
  ) {
    if ((displayedEmptyFrameActive || isBToNormalTransitioning) && !cinemaMode && !cinemaReturning) {
      EmptyFrameOverlay(
        isAppVariant = derived.displayedEmptyIsAppVariant,
        app = displayedEmptyApp,
        logoProfile = displayedEmptyApp?.let { state.logoProfiles[it.id] },
        dockOpen = dockOpen,
        systemBandOpen = systemBandOpen,
        bToNormalState = state.bToNormalAnim.asState(),
        isTransitioningToNormal = isBToNormalTransitioning,
        cornerReplayKey = state.buttonCornerReplayKey,
        modifier = Modifier.fillMaxSize(),
      )
    }

    TopChromeBar(
      visible = !cinemaMode && !cinemaReturning,
      brandMarkReplayKey = state.brandMarkReplayKey,
      holdingForReturn = cinemaReturning,
      showSystemHint = !dockOpen,
      isOffline = derived.effectiveOffline,
      modifier = Modifier
        .align(Alignment.TopCenter)
        .fillMaxWidth(),
    )

    StageLeftInfoContainer(
      dockOpen = dockOpen,
      reducedMotion = reducedMotion,
      isScrubbing = state.isScrubbing,
      isEmptyFrameActive = displayedEmptyFrameActive,
      isBToNormalTransitioning = isBToNormalTransitioning,
      contentMenuItem = state.contentMenuItem,
      presentation = derived.presentation,
      drawerAppsSize = derived.drawerApps.size,
      activeClearLogoPair = state.activeClearLogoPair,
      clearLogoManager = state.clearLogoManager,
      readyBackdropPath = state.readyBackdropPath,
      isCOwnImageActive = derived.isCOwnImageActive,
      grayscaleLocked = derived.grayscaleLocked || state.holdDevelopForHomeRise,
      lockedButtonWidthDp = derived.lockedButtonWidthDp,
      buttonCornerReplayKey = state.buttonCornerReplayKey,
      systemBandOpen = systemBandOpen,
      cinemaMode = cinemaMode,
      cinemaReturning = cinemaReturning,
      appsModalOpen = appsModalOpen,
      searchOpen = searchOpen,
      castPanelItem = castPanelItem,
      homeTrailerHoldActive = state.homeTrailerHoldActive,
      homeTrailerPlaying = state.homeTrailerPlaying,
      onActionButtonBounds = { rect -> state.actionButtonAnchor = rect },
      sessionFirstInfoSettled = state.sessionFirstInfoSettled,
      onFirstSessionContentSettled = { state.sessionFirstInfoSettled = true },
      logoProfiles = state.logoProfiles,
      textMeasurer = state.textMeasurer,
      densityScale = state.density.density,
      infoBump = state.infoBump,
      modifier = Modifier.align(Alignment.BottomStart),
    )

    BottomReelBar(
      visible = !dockOpen && !cinemaMode && !derived.isBInternetActive && !isBToNormalTransitioning,
      currentIndex = derived.safeReelIndex,
      totalCount = derived.activeReelItems.size,
      areaTitle = if (state.browseArea == BrowseArea.CHANNEL && state.channelApp != null) {
        state.channelApp!!.name.uppercase(java.util.Locale.ROOT)
      } else {
        uppercaseUiText(stringResource(R.string.reel_now_title), state.uiLanguage)
      },
      modifier = Modifier
        .align(Alignment.BottomCenter)
        .fillMaxWidth(),
    )

    StageContentMenuHost(
      contentMenuItem = state.contentMenuItem,
      buildContentMenuOptions = state::buildContentMenuOptions,
      lockedButtonWidthDp = derived.lockedButtonWidthDp,
      actionButtonAnchor = state.actionButtonAnchor,
      uiLanguage = state.uiLanguage,
      contentMenuIndex = state.contentMenuIndex,
      bumpOffsetYPx = state.contentMenuBump.offsetY.value,
    )

    DockBarOverlay(
      open = dockOpen && !systemBandOpen && !cinemaMode,
      dockIndex = state.dockIndex,
      visibleApps = derived.visibleApps,
      hoveredApp = hoveredDockApp,
      dockMoving = state.dockMoving,
      dockHoldActive = state.dockHoldActive || contextMenuApp != null,
      contextMenuAppId = contextMenuApp?.id,
      hidingAppIds = state.hidingAppIds,
      newlyAddedAppIds = state.newlyAddedAppIds,
      barBumpOffsetY = state.dockBarBump.offsetY.value,
      focusedItemBumpX = state.dockItemBump.offsetX.value,
      focusedItemBumpY = state.dockItemBump.offsetY.value,
      logoProfiles = state.logoProfiles,
      dockLogoMode = state.dockLogoMode,
      textMeasurer = state.textMeasurer,
      densityScale = state.density.density,
      unitPx = unitPx,
      onItemBounds = { id, rect -> state.dockItemBoundsMap[id] = rect },
      modifier = Modifier
        .align(Alignment.BottomCenter)
        .fillMaxWidth(),
    )

    StageDockContextMenuHost(
      contextMenuApp = contextMenuApp,
      dockItemBoundsMap = state.dockItemBoundsMap,
      contextMenuIndex = state.contextMenuIndex,
      bumpOffsetYPx = state.contextMenuBump.offsetY.value,
    )
  }
}

@Composable
private fun StageLeftInfoContainer(
  dockOpen: Boolean,
  reducedMotion: Boolean,
  isScrubbing: Boolean,
  isEmptyFrameActive: Boolean,
  isBToNormalTransitioning: Boolean,
  contentMenuItem: MediaItem?,
  presentation: ActivePresentation,
  drawerAppsSize: Int,
  activeClearLogoPair: ClearLogoPair?,
  clearLogoManager: ClearLogoManager,
  readyBackdropPath: String,
  isCOwnImageActive: Boolean,
  grayscaleLocked: Boolean,
  lockedButtonWidthDp: Dp,
  buttonCornerReplayKey: Int,
  systemBandOpen: Boolean,
  cinemaMode: Boolean,
  cinemaReturning: Boolean,
  appsModalOpen: Boolean,
  searchOpen: Boolean,
  castPanelItem: MediaItem?,
  homeTrailerHoldActive: Boolean,
  homeTrailerPlaying: Boolean,
  onActionButtonBounds: (MenuAnchorRect) -> Unit,
  sessionFirstInfoSettled: Boolean,
  onFirstSessionContentSettled: () -> Unit,
  logoProfiles: Map<String, LogoProfile>,
  textMeasurer: TextMeasurer,
  densityScale: Float,
  infoBump: BumpDriver,
  modifier: Modifier = Modifier,
) {
  val infoShiftFractionState = animateFloatAsState(
    targetValue = if (dockOpen) 1f else 0f,
    animationSpec = tween(
      durationMillis = if (reducedMotion) 0 else FrameMotion.DOCK_OPEN_MS,
      easing = FrameMotion.Ease,
    ),
    label = "infoDockShift",
  )
  val infoScrubAlphaState = animateFloatAsState(
    targetValue = if (isScrubbing) 0.30f else 1f,
    animationSpec = tween(durationMillis = if (reducedMotion) 0 else 220, easing = FrameMotion.Ease),
    label = "infoScrubAlpha",
  )
  val infoEmptyAlphaState = animateFloatAsState(
    targetValue = if (isEmptyFrameActive || isBToNormalTransitioning) 0f else 1f,
    animationSpec = tween(durationMillis = if (reducedMotion) 0 else 320, easing = FrameMotion.Ease),
    label = "infoEmptyAlpha",
  )

  if (!isEmptyFrameActive && !isBToNormalTransitioning) {
    val contentMenuOpenForItem = contentMenuItem != null && contentMenuItem.id == presentation.item?.id
    LeftInfoBlock(
      presentation = presentation,
      drawerCount = drawerAppsSize,
      clearLogoPair = activeClearLogoPair,
      clearLogoManager = clearLogoManager,
      readyBackdropPath = readyBackdropPath,
      isOwnImageActive = isCOwnImageActive,
      grayscaleLocked = grayscaleLocked,
      lockedButtonWidthDp = lockedButtonWidthDp,
      cornerReplayKey = buttonCornerReplayKey,
      cornersVisible = !dockOpen && !systemBandOpen && !cinemaMode && !cinemaReturning &&
        !appsModalOpen && !searchOpen && contentMenuItem == null && castPanelItem == null,
      trailerHoldActive = homeTrailerHoldActive || homeTrailerPlaying || contentMenuOpenForItem,
      contentMenuOpen = contentMenuOpenForItem,
      onActionButtonBounds = onActionButtonBounds,
      isScrubbing = isScrubbing,
      isFirstSessionContent = !sessionFirstInfoSettled,
      onFirstSessionContentSettled = onFirstSessionContentSettled,
      logoProfiles = logoProfiles,
      textMeasurer = textMeasurer,
      densityScale = densityScale,
      modifier = modifier
        .padding(start = pxToDp(120f), bottom = pxToDp(250f))
        .width(pxToDp(860f))
        .graphicsLayer {
          alpha = infoScrubAlphaState.value * infoEmptyAlphaState.value
          translationX = infoBump.offsetX.value
          translationY = -pxToDp(40f).toPx() * infoShiftFractionState.value + infoBump.offsetY.value
          compositingStrategy = CompositingStrategy.ModulateAlpha
        },
    )
  }
}

@Composable
private fun StageContentMenuHost(
  contentMenuItem: MediaItem?,
  buildContentMenuOptions: (MediaItem?) -> List<ContentMenuOption>,
  lockedButtonWidthDp: Dp,
  actionButtonAnchor: MenuAnchorRect?,
  uiLanguage: String,
  contentMenuIndex: Int,
  bumpOffsetYPx: Float,
) {
  val contentMenuModel = contentMenuItem?.let { menuItem ->
    val options = buildContentMenuOptions(menuItem)
    if (options.isEmpty()) {
      null
    } else {
      val fallbackAnchor = MenuAnchorRect(
        leftPx = 120f,
        topPx = 1080f - 300f - 68f,
        rightPx = 120f + lockedButtonWidthDp.value * 2f,
        bottomPx = 1080f - 300f,
      )
      val anchor = actionButtonAnchor ?: fallbackAnchor
      val menuTitle = uppercaseMediaTitle(
        menuItem.title,
        menuItem.titleLanguageTag,
        menuItem.englishTitle,
        uiLanguage,
      )
      FrameMenuModel(
        header = menuTitle,
        options = options.map { it.label },
        selectedIndex = contentMenuIndex.coerceIn(0, options.lastIndex),
        anchor = anchor,
        preferredSide = MenuPreferredSide.BELOW,
        centerHorizontally = false,
        gapPx = 22f,
        safeLeftPx = 60f,
        safeRightPx = 1860f,
        safeTopPx = 54f,
        safeBottomPx = 1026f,
      )
    }
  }
  FrameMenu(
    model = contentMenuModel,
    bumpOffsetYPx = bumpOffsetYPx,
  )
}

@Composable
private fun StageDockContextMenuHost(
  contextMenuApp: AppEntry?,
  dockItemBoundsMap: Map<String, MenuAnchorRect>,
  contextMenuIndex: Int,
  bumpOffsetYPx: Float,
) {
  val dockMenuModel = contextMenuApp?.let { app ->
    val optionRes = if (app.installed) SEARCH_MENU_OPTIONS else UNINSTALLED_DOCK_MENU_OPTIONS
    val anchor = dockItemBoundsMap[app.id] ?: MenuAnchorRect(
      leftPx = 1920f * 0.5f - 40f,
      topPx = 1080f - 210f,
      rightPx = 1920f * 0.5f + 40f,
      bottomPx = 1080f - 106f,
    )
    FrameMenuModel(
      header = uppercaseSpecialName(app.name),
      options = optionRes.map { stringResource(it) },
      selectedIndex = contextMenuIndex,
      anchor = anchor.copy(topPx = 1080f - 210f),
      preferredSide = MenuPreferredSide.ABOVE,
      centerHorizontally = true,
      gapPx = 22f,
      safeLeftPx = 60f,
      safeRightPx = 1860f,
      safeTopPx = 54f,
      safeBottomPx = 1026f,
    )
  }
  FrameMenu(
    model = dockMenuModel,
    bumpOffsetYPx = bumpOffsetYPx,
  )
}

@Composable
internal fun DockBarOverlay(
  open: Boolean,
  dockIndex: Int,
  visibleApps: List<AppEntry>,
  hoveredApp: AppEntry?,
  dockMoving: Boolean,
  dockHoldActive: Boolean,
  contextMenuAppId: String?,
  hidingAppIds: Map<String, Boolean>,
  newlyAddedAppIds: Map<String, Boolean>,
  barBumpOffsetY: Float,
  focusedItemBumpX: Float,
  focusedItemBumpY: Float,
  logoProfiles: Map<String, LogoProfile>,
  dockLogoMode: DockLogoMode,
  textMeasurer: TextMeasurer,
  densityScale: Float,
  unitPx: Float,
  onItemBounds: (String, MenuAnchorRect) -> Unit,
  modifier: Modifier = Modifier,
) {
  val reducedMotion = rememberReducedMotion()
  var mounted by remember { mutableStateOf(open) }
  val revealAnim = remember { Animatable(if (open) 1f else 0f) }

  LaunchedEffect(open, reducedMotion) {
    val dur = if (reducedMotion) 0 else FrameMotion.DOCK_OPEN_MS
    if (open) {
      mounted = true
      revealAnim.animateTo(1f, tween(dur, easing = FrameMotion.Ease))
    } else {
      revealAnim.animateTo(0f, tween(dur, easing = FrameMotion.Ease))
      mounted = false
    }
  }

  if (!mounted) return

  val edgePx = 56f
  val gapPx = 54f
  val maxRailPx = 1075f
  val railGeometry = rememberDockRailGeometry(
    open = open,
    dockIndex = dockIndex,
    visibleApps = visibleApps,
    logoProfiles = logoProfiles,
    dockLogoMode = dockLogoMode,
    textMeasurer = textMeasurer,
    densityScale = densityScale,
    reducedMotion = reducedMotion,
    edgePx = edgePx,
    gapPx = gapPx,
    maxRailPx = maxRailPx,
  )
  val slotWidthsPx = railGeometry.slotWidthsPx
  val totalTrackWidthPx = railGeometry.totalTrackWidthPx
  val curTxPx = railGeometry.curTxPx
  val curRwPx = railGeometry.curRwPx
  val overflows = totalTrackWidthPx + 2f * edgePx > maxRailPx
  val fadeLeft = overflows && curTxPx < edgePx - 1f
  val fadeRight = overflows && curTxPx > curRwPx - edgePx - totalTrackWidthPx + 1f

  val dhintItems = buildDockHintItems(dockIndex, visibleApps.size, dockMoving, hoveredApp)

  Box(
    modifier = modifier
      .height(pxToDp(276f))
      .graphicsLayer {
        val r = revealAnim.value
        translationY = (1f - r) * pxToDp(276f).toPx() + barBumpOffsetY
      },
  ) {
    Row(
      modifier = Modifier
        .align(Alignment.BottomCenter)
        .padding(bottom = pxToDp(82f))
        .height(pxToDp(160f)),
      verticalAlignment = Alignment.Bottom,
      horizontalArrangement = Arrangement.Center,
    ) {
      DockEdgeIconButton(
        icon = FrameIcons.SearchDock,
        focused = dockIndex == -1,
        reducedMotion = reducedMotion,
        focusedItemBumpX = focusedItemBumpX,
        focusedItemBumpY = focusedItemBumpY,
        label = "searchDockScale",
      )
      DockEdgeSeparator()
      DockTrackViewport(
        curRwPx = curRwPx,
        curTxPx = curTxPx,
        gapPx = gapPx,
        fadeLeft = fadeLeft,
        fadeRight = fadeRight,
        visibleApps = visibleApps,
        slotWidthsPx = slotWidthsPx,
        dockIndex = dockIndex,
        dockMoving = dockMoving,
        dockHoldActive = dockHoldActive,
        contextMenuAppId = contextMenuAppId,
        hidingAppIds = hidingAppIds,
        newlyAddedAppIds = newlyAddedAppIds,
        logoProfiles = logoProfiles,
        dockLogoMode = dockLogoMode,
        reducedMotion = reducedMotion,
        focusedItemBumpX = focusedItemBumpX,
        focusedItemBumpY = focusedItemBumpY,
        unitPx = railGeometry.localUnitPx,
        onItemBounds = onItemBounds,
      )
      DockEdgeSeparator()
      DockEdgeIconButton(
        icon = FrameIcons.AppsDock,
        focused = dockIndex == visibleApps.size,
        reducedMotion = reducedMotion,
        focusedItemBumpX = focusedItemBumpX,
        focusedItemBumpY = focusedItemBumpY,
        label = "drawerDockScale",
      )
    }
    ElementHint(items = dhintItems)
  }
}

@Composable
private fun buildDockHintItems(
  dockIndex: Int,
  visibleAppsCount: Int,
  dockMoving: Boolean,
  hoveredApp: AppEntry?,
): List<Pair<String, String>> {
  val keyOkCap = stringResource(R.string.key_ok)
  val keyHoldOkCap = stringResource(R.string.key_ok_hold)
  return when {
    dockIndex < 0 -> listOf(keyOkCap to stringResource(R.string.hint_search))
    dockIndex >= visibleAppsCount -> listOf(keyOkCap to stringResource(R.string.hint_open_drawer))
    dockMoving -> listOf("← →" to stringResource(R.string.hint_move), keyOkCap to stringResource(R.string.hint_drop))
    else -> buildList {
      if (hoveredApp != null && hoveredApp.itemIds.isNotEmpty()) {
        add("↑" to stringResource(R.string.hint_content))
      }
      if (hoveredApp != null && !hoveredApp.installed) {
        add(keyOkCap to stringResource(R.string.hint_install))
      } else {
        add(keyOkCap to stringResource(R.string.hint_open_app))
      }
      add(keyHoldOkCap to stringResource(R.string.hint_options))
    }
  }
}

private data class DockRailGeometry(
  val slotWidthsPx: List<Float>,
  val totalTrackWidthPx: Float,
  val curTxPx: Float,
  val curRwPx: Float,
  val localUnitPx: Float,
)

@Composable
private fun rememberDockRailGeometry(
  open: Boolean,
  dockIndex: Int,
  visibleApps: List<AppEntry>,
  logoProfiles: Map<String, LogoProfile>,
  dockLogoMode: DockLogoMode,
  textMeasurer: TextMeasurer,
  densityScale: Float,
  reducedMotion: Boolean,
  edgePx: Float,
  gapPx: Float,
  maxRailPx: Float,
): DockRailGeometry {
  val runtimeScale = runtimeTypeScaleMultiplier
  val runtimeSub12 = runtimeSub12ScaleMultiplier
  val density = LocalDensity.current
  val localUnitPx = with(density) { pxToDp(1f).toPx() }.coerceAtLeast(0.5f)
  val safePadPx = edgePx + 100f

  val slotWidthsPx = remember(visibleApps, logoProfiles.size, dockLogoMode, densityScale, runtimeScale, runtimeSub12) {
    val inkFactors = dockInkFactors(visibleApps, logoProfiles, dockLogoMode)
    visibleApps.map { app ->
      val profile = logoProfiles[app.id]
      if (profile != null && dockLogoMode != DockLogoMode.FORCE_TEXT) {
        with(density) { profile.dockSizeDp(inkFactors[app.id] ?: 1f).width.toPx() } / localUnitPx
      } else {
        val measured = textMeasurer.measure(
          text = AnnotatedString(app.name),
          style = FrameTypography.dockItemTx,
          maxLines = 1,
        ).size.width.toFloat() / localUnitPx
        ceil(measured).coerceAtLeast(24f)
      }
    }
  }

  val totalTrackWidthPx = remember(slotWidthsPx) {
    if (slotWidthsPx.isEmpty()) 0f else slotWidthsPx.sum() + (slotWidthsPx.size - 1) * gapPx
  }
  val targetRailWidthPx = min(totalTrackWidthPx + 2f * edgePx, maxRailPx).coerceAtLeast(2f * edgePx)

  var lastTxPx by remember { mutableFloatStateOf(Float.NaN) }
  val targetTxPx = remember(dockIndex, slotWidthsPx, totalTrackWidthPx, targetRailWidthPx) {
    val computed = if (totalTrackWidthPx + 2f * edgePx <= maxRailPx) {
      edgePx
    } else {
      var nextTx = if (lastTxPx.isNaN()) edgePx else lastTxPx
      if (dockIndex in slotWidthsPx.indices) {
        var left = 0f
        for (i in 0 until dockIndex) left += slotWidthsPx[i] + gapPx
        val right = left + slotWidthsPx[dockIndex]
        if (left + nextTx < safePadPx) nextTx = safePadPx - left
        if (right + nextTx > targetRailWidthPx - safePadPx) nextTx = targetRailWidthPx - safePadPx - right
      }
      nextTx.coerceIn(targetRailWidthPx - edgePx - totalTrackWidthPx, edgePx)
    }
    lastTxPx = computed
    computed
  }

  val animTxPx = remember { Animatable(targetTxPx) }
  val animRwPx = remember { Animatable(targetRailWidthPx) }
  var prevOpenForRail by remember { mutableStateOf(false) }

  LaunchedEffect(open, targetTxPx, targetRailWidthPx, reducedMotion) {
    if (!open) {
      prevOpenForRail = false
      return@LaunchedEffect
    }
    if (!prevOpenForRail || reducedMotion) {
      prevOpenForRail = true
      animTxPx.snapTo(targetTxPx)
      animRwPx.snapTo(targetRailWidthPx)
    } else {
      coroutineScope {
        launch {
          animTxPx.animateTo(
            targetValue = targetTxPx,
            animationSpec = tween(durationMillis = FrameMotion.RAIL_SLIDE_MS, easing = FrameMotion.Ease),
          )
        }
        launch {
          animRwPx.animateTo(
            targetValue = targetRailWidthPx,
            animationSpec = tween(durationMillis = FrameMotion.RAIL_SLIDE_MS, easing = FrameMotion.Ease),
          )
        }
      }
    }
  }

  return DockRailGeometry(
    slotWidthsPx = slotWidthsPx,
    totalTrackWidthPx = totalTrackWidthPx,
    curTxPx = animTxPx.value,
    curRwPx = animRwPx.value,
    localUnitPx = localUnitPx,
  )
}

@Composable
private fun DockEdgeSeparator() {
  Spacer(modifier = Modifier.width(pxToDp(34f)))
  Box(
    modifier = Modifier
      .padding(bottom = pxToDp(34f))
      .width(pxToDp(1f))
      .height(pxToDp(40f))
      .background(FrameColors.Ink18),
  )
  Spacer(modifier = Modifier.width(pxToDp(34f)))
}

@Composable
private fun DockTrackViewport(
  curRwPx: Float,
  curTxPx: Float,
  gapPx: Float,
  fadeLeft: Boolean,
  fadeRight: Boolean,
  visibleApps: List<AppEntry>,
  slotWidthsPx: List<Float>,
  dockIndex: Int,
  dockMoving: Boolean,
  dockHoldActive: Boolean,
  contextMenuAppId: String?,
  hidingAppIds: Map<String, Boolean>,
  newlyAddedAppIds: Map<String, Boolean>,
  logoProfiles: Map<String, LogoProfile>,
  dockLogoMode: DockLogoMode,
  reducedMotion: Boolean,
  focusedItemBumpX: Float,
  focusedItemBumpY: Float,
  unitPx: Float,
  onItemBounds: (String, MenuAnchorRect) -> Unit,
) {
  Box(
    modifier = Modifier
      .width(pxToDp(curRwPx))
      .height(pxToDp(160f))
      .clipToBounds()
      .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
      .drawWithContent {
        drawContent()
        val fadePx = pxToDp(120f).toPx().coerceAtMost(size.width * 0.4f)
        if (fadeLeft) {
          drawRect(
            brush = Brush.horizontalGradient(
              colors = listOf(Color.Transparent, Color.Black),
              startX = 0f,
              endX = fadePx,
            ),
            blendMode = BlendMode.DstIn,
          )
        }
        if (fadeRight) {
          drawRect(
            brush = Brush.horizontalGradient(
              colors = listOf(Color.Black, Color.Transparent),
              startX = size.width - fadePx,
              endX = size.width,
            ),
            blendMode = BlendMode.DstIn,
          )
        }
      },
  ) {
    Row(
      modifier = Modifier
        .align(Alignment.BottomStart)
        .padding(bottom = pxToDp(24f))
        .wrapContentWidth(align = Alignment.Start, unbounded = true)
        .graphicsLayer {
          translationX = curTxPx * unitPx
        },
      horizontalArrangement = Arrangement.spacedBy(pxToDp(gapPx)),
      verticalAlignment = Alignment.Bottom,
    ) {
      val inkFactors = dockInkFactors(visibleApps, logoProfiles, dockLogoMode)
      // The item's alpha layer is offscreen while passive, so it must reserve the tallest logo (§9.1 4b).
      val reservedLayerHeight = dockReservedLayerHeight(visibleApps, logoProfiles, inkFactors, dockLogoMode)
      visibleApps.forEachIndexed { idx, app ->
        key(app.id) {
          DockTrackAppItem(
            app = app,
            slotW = slotWidthsPx.getOrElse(idx) { 80f },
            focused = dockIndex == idx,
            isMovingThis = dockIndex == idx && dockMoving,
            isHiding = hidingAppIds.containsKey(app.id),
            isNewApp = newlyAddedAppIds.containsKey(app.id),
            dockHoldActive = dockHoldActive,
            isContextMenuOwner = contextMenuAppId == app.id,
            profile = logoProfiles[app.id],
            inkFactor = inkFactors[app.id] ?: 1f,
            reservedLayerHeight = reservedLayerHeight,
            dockLogoMode = dockLogoMode,
            reducedMotion = reducedMotion,
            focusedItemBumpX = focusedItemBumpX,
            focusedItemBumpY = focusedItemBumpY,
            unitPx = unitPx,
            onBounds = { rect -> onItemBounds(app.id, rect) },
          )
        }
      }
    }
  }
}

@Composable
private fun DockTrackAppItem(
  app: AppEntry,
  slotW: Float,
  focused: Boolean,
  isMovingThis: Boolean,
  isHiding: Boolean,
  isNewApp: Boolean,
  dockHoldActive: Boolean,
  isContextMenuOwner: Boolean,
  profile: LogoProfile?,
  inkFactor: Float,
  reservedLayerHeight: Dp,
  dockLogoMode: DockLogoMode,
  reducedMotion: Boolean,
  focusedItemBumpX: Float,
  focusedItemBumpY: Float,
  unitPx: Float,
  onBounds: (MenuAnchorRect) -> Unit,
) {
  val itemScaleState = animateFloatAsState(
    targetValue = if (focused) 1.36f else 1.0f,
    animationSpec = tween(durationMillis = if (reducedMotion) 0 else FrameMotion.DOCK_FOCUS_MS, easing = FrameMotion.Dock),
    label = "dockItemScale_${app.id}",
  )
  val colorAlphaState = animateFloatAsState(
    targetValue = if (focused && dockLogoMode == DockLogoMode.COLOR_AUTO) 1f else 0f,
    animationSpec = tween(durationMillis = if (reducedMotion) 0 else FrameMotion.DEVELOP_FOCUS_MS, easing = FrameMotion.Develop),
    label = "dockColor_${app.id}",
  )
  val hideProgState = animateFloatAsState(
    targetValue = if (isHiding) 1f else 0f,
    animationSpec = tween(durationMillis = if (reducedMotion) 0 else 350, easing = FrameMotion.Ease),
    label = "dockHide_${app.id}",
  )
  val appInAnim = remember(app.id) { Animatable(if (isNewApp && !reducedMotion) 0f else 1f) }
  LaunchedEffect(isNewApp, reducedMotion) {
    if (isNewApp && !reducedMotion) {
      appInAnim.snapTo(0f)
      appInAnim.animateTo(1f, tween(durationMillis = 800, easing = FrameMotion.Ease))
    } else if (!isNewApp) {
      appInAnim.snapTo(1f)
    }
  }

  Box(
    modifier = Modifier
      .size(width = pxToDp(slotW), height = pxToDp(60f))
      .onGloballyPositioned { coords ->
        val pos = coords.positionInRoot()
        onBounds(
          MenuAnchorRect(
            leftPx = pos.x / unitPx,
            topPx = pos.y / unitPx,
            rightPx = (pos.x + coords.size.width) / unitPx,
            bottomPx = (pos.y + coords.size.height) / unitPx,
          ),
        )
      },
    contentAlignment = Alignment.Center,
  ) {
    Box(
      modifier = Modifier
        .requiredSize(width = pxToDp(slotW), height = reservedLayerHeight)
        .graphicsLayer {
          val baseScale = itemScaleState.value
          val h = hideProgState.value
          val s = baseScale + (0.80f - baseScale) * h
          val appInProg = appInAnim.value
          scaleX = s
          scaleY = s
          translationX = if (focused) focusedItemBumpX else 0f
          translationY = (if (isMovingThis) -pxToDp(14f).toPx() else 0f) +
            (if (focused) focusedItemBumpY else 0f) +
            (1f - appInProg) * pxToDp(24f).toPx()
          val ownerDim = if (isContextMenuOwner) FrameColors.MENU_OWNER_DIM_ALPHA else 1f
          val baseAlpha = (if (focused) 1f else 0.5f) * ownerDim
          alpha = baseAlpha * (1f - h) * appInProg
          transformOrigin = TransformOrigin(0.5f, 0.5f)
        },
      contentAlignment = Alignment.Center,
    ) {
      if (isMovingThis) {
        FrameCorners(
          visible = true,
          cornerLength = pxToDp(10f),
          strokeWidth = pxToDp(1.5f),
          entryOffset = pxToDp(4f),
          outsetHorizontal = pxToDp(14f),
          outsetVertical = pxToDp(10f),
          durationMs = 250,
          delayMs = 0,
          modifier = Modifier.requiredSize(width = pxToDp(slotW), height = pxToDp(60f)),
        )
      }

      val slotState = LogoSlotRules.resolve(profile, app.id in LocalLogoNoneIds.current)
      val logoReveal by animateFloatAsState(
        targetValue = if (profile != null) 1f else 0f,
        animationSpec = tween(durationMillis = if (reducedMotion) 0 else FrameMotion.DEVELOP_FOCUS_MS, easing = FrameMotion.Develop),
        label = "dockLogoReveal_${app.id}",
      )
      if (profile != null && dockLogoMode != DockLogoMode.FORCE_TEXT) {
        Box(
          modifier = Modifier
            .requiredSize(profile.dockSizeDp(inkFactor))
            .offset(y = profile.opticalOffsetYDp(profile.dockSizeDp(inkFactor).height))
            .graphicsLayer { alpha = logoReveal },
          contentAlignment = Alignment.Center,
        ) {
          Image(
            bitmap = profile.monoBitmap,
            contentDescription = app.name,
            contentScale = ContentScale.Fit,
            filterQuality = FilterQuality.High,
            modifier = Modifier.fillMaxSize(),
          )
          if (dockLogoMode == DockLogoMode.COLOR_AUTO) {
            Image(
              bitmap = profile.colorBitmap,
              contentDescription = null,
              contentScale = ContentScale.Fit,
              filterQuality = FilterQuality.High,
              modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                  alpha = colorAlphaState.value
                  compositingStrategy = CompositingStrategy.ModulateAlpha
                },
            )
          }
        }
      } else if (LogoSlotRules.drawsName(slotState) || dockLogoMode == DockLogoMode.FORCE_TEXT) {
        Text(
          text = app.name,
          style = FrameTypography.dockItemTx,
          color = FrameColors.Ink,
          softWrap = false,
          maxLines = 1,
        )
      }
    }

    if (focused && !isHiding) {
      HoldIndicatorDotOrLine(
        active = dockHoldActive,
        ownerWidthDp = pxToDp(slotW),
        modifier = Modifier
          .align(Alignment.BottomCenter)
          .offset(y = pxToDp(15f)),
      )
    }
  }
}

@Composable
private fun DockEdgeIconButton(
  icon: ImageVector,
  focused: Boolean,
  reducedMotion: Boolean,
  focusedItemBumpX: Float,
  focusedItemBumpY: Float,
  label: String,
) {
  val scaleState = animateFloatAsState(
    targetValue = if (focused) 1.36f else 1.0f,
    animationSpec = tween(
      durationMillis = if (reducedMotion) 0 else FrameMotion.DOCK_FOCUS_MS,
      easing = FrameMotion.Dock,
    ),
    label = label,
  )
  Box(
    modifier = Modifier
      .padding(bottom = pxToDp(24f))
      .size(width = pxToDp(34f), height = pxToDp(60f)),
    contentAlignment = Alignment.Center,
  ) {
    Box(
      modifier = Modifier
        .matchParentSize()
        .graphicsLayer {
          val s = scaleState.value
          scaleX = s
          scaleY = s
          translationX = if (focused) focusedItemBumpX else 0f
          translationY = if (focused) focusedItemBumpY else 0f
          alpha = if (focused) 1f else 0.5f
          transformOrigin = TransformOrigin(0.5f, 0.5f)
        },
      contentAlignment = Alignment.Center,
    ) {
      VectorIcon(
        imageVector = icon,
        tint = FrameColors.Ink,
        width = pxToDp(34f),
        height = pxToDp(34f),
      )
    }
    if (focused) {
      Box(
        modifier = Modifier
          .align(Alignment.BottomCenter)
          .offset(y = pxToDp(15f))
          .size(pxToDp(5f))
          .clip(CircleShape)
          .background(FrameColors.Ink),
      )
    }
  }
}

internal data class FramePanelRowModel(
  val section: FramePanelSection,
  val label: String,
  val summary: String,
  val uppercaseSummary: Boolean = false,
)

@Composable
internal fun SystemBandOverlay(
  open: Boolean,
  framePanelOpen: Boolean,
  frameAboutOpen: Boolean,
  frameHiddenAppsOpen: Boolean,
  frameHiddenApps: List<AppEntry>,
  frameHiddenAppsIndex: Int,
  framePanelRows: List<FramePanelRowModel>,
  framePanelIndex: Int,
  availableUpdateVersion: String?,
  items: List<SystemBandItem>,
  selectedIndex: Int,
  clockText: String,
  dateText: String,
  bandBumpOffsetY: Float,
  focusedItemBumpX: Float,
  modifier: Modifier = Modifier,
) {
  val reducedMotion = rememberReducedMotion()
  val density = LocalDensity.current
  var mounted by remember { mutableStateOf(open) }
  val revealAnim = remember { Animatable(if (open) 1f else 0f) }
  val contentAlpha = remember { Animatable(if (open) 1f else 0f) }
  var bandHeightPx by remember { mutableFloatStateOf(with(density) { pxToDp(208f).toPx() }) }

  LaunchedEffect(open, reducedMotion) {
    if (open) {
      mounted = true
      val dur = if (reducedMotion) 0 else FrameMotion.SYSTEM_BAND_MS
      launch {
        revealAnim.animateTo(1f, tween(dur, easing = FrameMotion.Slow))
      }
      if (reducedMotion) {
        contentAlpha.snapTo(1f)
      } else {
        contentAlpha.snapTo(0f)
        delay(FrameMotion.SYSTEM_CONTENT_DELAY_MS.toLong())
        contentAlpha.animateTo(1f, tween(FrameMotion.SYSTEM_CONTENT_IN_MS, easing = FrameMotion.Ease))
      }
    } else {
      contentAlpha.snapTo(0f)
      val dur = if (reducedMotion) 0 else FrameMotion.SYSTEM_BAND_MS
      revealAnim.animateTo(0f, tween(dur, easing = FrameMotion.Slow))
      mounted = false
    }
  }

  if (!mounted) return

  val panelInMs = if (reducedMotion) 0 else FrameMotion.OVERLAY_IN_MS
  val panelOutMs = if (reducedMotion) 0 else FrameMotion.OVERLAY_OUT_MS

  Column(
    modifier = modifier
      .onSizeChanged { if (it.height > 0) bandHeightPx = it.height.toFloat() }
      .graphicsLayer {
        val r = revealAnim.value
        translationY = -(1f - r) * bandHeightPx + bandBumpOffsetY
      }
      .background(FrameColors.Band),
  ) {
    Box(
      modifier = Modifier
        .fillMaxWidth()
        .height(pxToDp(208f))
        .padding(horizontal = pxToDp(120f))
        .graphicsLayer {
          alpha = contentAlpha.value
          compositingStrategy = CompositingStrategy.ModulateAlpha
        },
    ) {
      DirectionHint(
        label = stringResource(R.string.hint_home),
        icon = FrameIcons.ChevronDown,
        modifier = Modifier.align(Alignment.CenterStart),
      )

      SystemBandItemsRow(
        items = items,
        selectedIndex = selectedIndex,
        reducedMotion = reducedMotion,
        focusedItemBumpX = focusedItemBumpX,
        modifier = Modifier.align(Alignment.Center),
      )

      Column(
        modifier = Modifier.align(Alignment.CenterEnd),
        horizontalAlignment = Alignment.End,
      ) {
        Text(
          text = clockText,
          style = FrameTypography.sysClock,
          color = FrameColors.Ink,
        )
        Spacer(modifier = Modifier.height(pxToDp(10f)))
        Text(
          text = dateText,
          style = FrameTypography.sysDate,
          color = FrameColors.Ink45,
        )
      }
    }

    AnimatedVisibility(
      visible = framePanelOpen,
      enter = fadeIn(tween(panelInMs, easing = FrameMotion.Ease)) +
        expandVertically(tween(panelInMs, easing = FrameMotion.Ease)),
      exit = fadeOut(tween(panelOutMs, easing = FrameMotion.Ease)) +
        shrinkVertically(tween(panelOutMs, easing = FrameMotion.Ease)),
    ) {
      SystemFramePanelBlock(
        frameAboutOpen = frameAboutOpen,
        frameHiddenAppsOpen = frameHiddenAppsOpen,
        hiddenApps = frameHiddenApps,
        hiddenAppsIndex = frameHiddenAppsIndex,
        rows = framePanelRows,
        selectedIndex = framePanelIndex,
        availableUpdateVersion = availableUpdateVersion,
        modifier = Modifier
          .fillMaxWidth()
          .graphicsLayer {
            alpha = contentAlpha.value
            compositingStrategy = CompositingStrategy.ModulateAlpha
          },
      )
    }
  }
}

@Composable
private fun SystemFramePanelBlock(
  frameAboutOpen: Boolean,
  frameHiddenAppsOpen: Boolean,
  hiddenApps: List<AppEntry>,
  hiddenAppsIndex: Int,
  rows: List<FramePanelRowModel>,
  selectedIndex: Int,
  availableUpdateVersion: String?,
  modifier: Modifier = Modifier,
) {
  Column(
    modifier = modifier.padding(horizontal = pxToDp(120f)),
  ) {
    Box(
      modifier = Modifier
        .fillMaxWidth()
        .height(pxToDp(1f))
        .background(FrameColors.Ink18),
    )
    Column(
      modifier = Modifier.padding(top = pxToDp(36f), bottom = pxToDp(44f)),
    ) {
      when {
        frameAboutOpen -> SystemAboutPanelSection(availableUpdateVersion = availableUpdateVersion)
        frameHiddenAppsOpen -> SystemHiddenAppsPanelSection(
          hiddenApps = hiddenApps,
          selectedIndex = hiddenAppsIndex,
        )
        else -> SystemFramePanelRows(
          rows = rows,
          selectedIndex = selectedIndex,
        )
      }
    }
  }
}

private const val HIDDEN_APPS_MAX_VISIBLE_ROWS = 6

@Composable
private fun SystemHiddenAppsPanelSection(
  hiddenApps: List<AppEntry>,
  selectedIndex: Int,
) {
  if (hiddenApps.isEmpty()) return
  val safeIndex = selectedIndex.coerceIn(0, hiddenApps.lastIndex)
  val windowStart = (safeIndex - 2).coerceIn(0, (hiddenApps.size - HIDDEN_APPS_MAX_VISIBLE_ROWS).coerceAtLeast(0))
  val windowEnd = (windowStart + HIDDEN_APPS_MAX_VISIBLE_ROWS).coerceAtMost(hiddenApps.size)
  val restoreLabel = uppercaseUiText(stringResource(R.string.frame_panel_restore_app))
  Column(
    modifier = Modifier.width(IntrinsicSize.Max),
    verticalArrangement = Arrangement.spacedBy(pxToDp(4f)),
  ) {
    for (idx in windowStart until windowEnd) {
      val app = hiddenApps[idx]
      val focused = idx == safeIndex
      Box(
        modifier = Modifier.fillMaxWidth(),
      ) {
        Corners(
          visible = focused,
          size = CornerSize.M,
          delayMs = 0,
          modifier = Modifier.matchParentSize(),
        )
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = pxToDp(26f), vertical = pxToDp(16f)),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Text(
            text = uppercaseSpecialName(app.name),
            style = FrameTypography.sysItem,
            color = if (focused) FrameColors.Ink else FrameColors.Ink55,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.width(pxToDp(340f)),
          )
          Spacer(modifier = Modifier.width(pxToDp(24f)))
          Text(
            text = if (focused) restoreLabel else "",
            style = FrameTypography.monoSlate,
            color = FrameColors.Ink55,
            maxLines = 1,
            softWrap = false,
          )
        }
      }
    }
  }
}

@Composable
private fun SystemFramePanelRows(
  rows: List<FramePanelRowModel>,
  selectedIndex: Int,
) {
  val safeIndex = FramePanelRules.clampRowIndex(selectedIndex, rows.map { it.section })
  Column(
    modifier = Modifier.width(IntrinsicSize.Max),
    verticalArrangement = Arrangement.spacedBy(pxToDp(4f)),
  ) {
    rows.forEachIndexed { index, row ->
      val focused = index == safeIndex
      Box(
        modifier = Modifier.fillMaxWidth(),
      ) {
        Corners(
          visible = focused,
          size = CornerSize.M,
          delayMs = 0,
          modifier = Modifier.matchParentSize(),
        )
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = pxToDp(26f), vertical = pxToDp(16f)),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Text(
            text = uppercaseUiText(row.label),
            style = FrameTypography.sysItem,
            color = if (focused) FrameColors.Ink else FrameColors.Ink55,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.width(pxToDp(230f)),
          )
          Spacer(modifier = Modifier.width(pxToDp(24f)))
          Text(
            text = if (row.uppercaseSummary) uppercaseUiText(row.summary) else row.summary,
            style = FrameTypography.monoSlate,
            color = FrameColors.Ink55,
            maxLines = 1,
            softWrap = false,
          )
        }
      }
    }
  }
}

@Composable
private fun SystemAboutPanelSection(
  availableUpdateVersion: String? = null,
) {
  val versionLine = if (!availableUpdateVersion.isNullOrBlank()) {
    uppercaseUiText(
      stringResource(R.string.about_version_update_available, BuildConfig.VERSION_NAME, availableUpdateVersion),
    )
  } else {
    BuildConfig.VERSION_NAME
  }
  Column {
    Row(verticalAlignment = Alignment.CenterVertically) {
      FrameBrandMark(
        replayKey = 1,
        animate = false,
      )
      Spacer(modifier = Modifier.width(pxToDp(20f)))
      Text(
        text = versionLine,
        style = FrameTypography.monoHint,
        color = FrameColors.Ink45,
        maxLines = 1,
      )
    }

    Spacer(modifier = Modifier.height(pxToDp(24f)))

    Row(verticalAlignment = Alignment.CenterVertically) {
      Text(
        text = stringResource(R.string.about_tmdb_info),
        style = FrameTypography.emptyBody,
      )
      Spacer(modifier = Modifier.width(pxToDp(20f)))
      Image(
        painter = painterResource(id = R.drawable.tmdb_logo),
        contentDescription = "TMDB",
        contentScale = ContentScale.Fit,
        modifier = Modifier
          .height(pxToDp(14f))
          .aspectRatio(273.42f / 35.52f),
      )
    }

    Spacer(modifier = Modifier.height(pxToDp(10f)))

    Text(
      text = stringResource(R.string.about_tmdb_disclaimer),
      style = FrameTypography.monoHint,
    )

    Spacer(modifier = Modifier.height(pxToDp(16f)))

    Text(
      text = stringResource(R.string.about_justwatch),
      style = FrameTypography.emptyBody,
    )

    if (BuildConfig.REPO_URL.isNotBlank()) {
      Spacer(modifier = Modifier.height(pxToDp(10f)))
      Text(
        text = stringResource(R.string.about_open_source, BuildConfig.REPO_URL),
        style = FrameTypography.emptyBody,
      )
    }

    val sponsorsUrl = SupportLinkRules.sponsorsDisplayUrl(BuildConfig.FUNDING_GITHUB)
    if (sponsorsUrl != null) {
      Spacer(modifier = Modifier.height(pxToDp(10f)))
      Text(
        text = stringResource(R.string.about_support, sponsorsUrl),
        style = FrameTypography.emptyBody,
      )
    }

    Spacer(modifier = Modifier.height(pxToDp(10f)))
    val privacyUrl = if (BuildConfig.REPO_URL.isNotBlank()) {
      "${BuildConfig.REPO_URL.trimEnd('/')}/blob/main/PRIVACY.md"
    } else {
      "github.com/baris-onvural/frame/blob/main/PRIVACY.md"
    }
    Text(
      text = stringResource(R.string.about_telemetry, privacyUrl),
      style = FrameTypography.emptyBody,
    )
  }
}

@Composable
private fun SystemBandItemsRow(
  items: List<SystemBandItem>,
  selectedIndex: Int,
  reducedMotion: Boolean,
  focusedItemBumpX: Float,
  modifier: Modifier = Modifier,
) {
  Row(
    modifier = modifier,
    horizontalArrangement = Arrangement.spacedBy(pxToDp(26f)),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    items.forEachIndexed { idx, item ->
      val focused = idx == selectedIndex
      val itemScaleState = animateFloatAsState(
        targetValue = if (focused) FocusScale.TEXT_ITEM else 1.0f,
        animationSpec = tween(
          durationMillis = if (reducedMotion) 0 else FrameMotion.DOCK_FOCUS_MS,
          easing = FrameMotion.Dock,
        ),
        label = "sysItemScale_${item.action}",
      )
      Box(
        modifier = Modifier.graphicsLayer {
          val s = itemScaleState.value
          scaleX = s
          scaleY = s
          transformOrigin = TransformOrigin.Center
          translationX = if (focused) focusedItemBumpX else 0f
        },
      ) {
        Corners(
          visible = focused,
          size = CornerSize.M,
          delayMs = 0,
          modifier = Modifier.matchParentSize(),
        )
        Text(
          text = uppercaseUiText(stringResource(item.labelRes)),
          style = FrameTypography.sysItem,
          color = if (focused) FrameColors.Ink else FrameColors.Ink55,
          modifier = Modifier.padding(horizontal = pxToDp(26f), vertical = pxToDp(20f)),
        )
      }
    }
  }
}

/**
 * §9.1 item 4b: height the dock item's alpha layer reserves so no logo is clipped (a layer with alpha < 1 is
 * rendered offscreen and clipped to its bounds): the tallest drawn logo plus its optical offset, never below
 * the 60 px item slot.
 */
private fun dockReservedLayerHeight(
  visibleApps: List<AppEntry>,
  logoProfiles: Map<String, LogoProfile>,
  inkFactors: Map<String, Float>,
  dockLogoMode: DockLogoMode,
): Dp {
  var tallest = pxToDp(60f)
  if (dockLogoMode == DockLogoMode.FORCE_TEXT) return tallest
  for (app in visibleApps) {
    val profile = logoProfiles[app.id] ?: continue
    val h = profile.dockSizeDp(inkFactors[app.id] ?: 1f).height
    val needed = h + kotlin.math.abs(profile.opticalOffsetYDp(h).value).let { Dp(it * 2f) }
    if (needed > tallest) tallest = needed
  }
  return tallest
}

/** §9.1 item 4b: equal ink within the dock row — factor per app that shows a logo. */
private fun dockInkFactors(
  visibleApps: List<AppEntry>,
  logoProfiles: Map<String, LogoProfile>,
  dockLogoMode: DockLogoMode,
): Map<String, Float> {
  if (dockLogoMode == DockLogoMode.FORCE_TEXT) return emptyMap()
  val row = LinkedHashMap<String, LogoProfile>()
  for (app in visibleApps) logoProfiles[app.id]?.let { row[app.id] = it }
  return LogoInkEqualizer.rowFactors(row)
}
