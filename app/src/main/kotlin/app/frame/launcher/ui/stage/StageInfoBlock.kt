package app.frame.launcher.ui.stage

import android.util.Log
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import app.frame.launcher.R
import app.frame.launcher.data.GenreTable
import app.frame.launcher.data.model.AppEntry
import app.frame.launcher.data.model.MediaItem
import app.frame.launcher.domain.rules.ButtonWidthMeasurer
import app.frame.launcher.domain.rules.CreditsLineFitter
import app.frame.launcher.domain.rules.LiveDataRules
import app.frame.launcher.domain.rules.LocalUiLanguage
import app.frame.launcher.domain.rules.LogoInkEqualizer
import app.frame.launcher.domain.rules.LocalLogoNoneIds
import app.frame.launcher.domain.rules.LogoProfile
import app.frame.launcher.domain.rules.LogoSlotRules
import app.frame.launcher.domain.rules.MetaLineFitter
import app.frame.launcher.domain.rules.titleFitPx
import app.frame.launcher.domain.rules.uppercaseMediaTitle
import app.frame.launcher.domain.rules.uppercaseSpecialName
import app.frame.launcher.domain.rules.uppercaseUiText
import app.frame.launcher.ui.components.ActionButton
import app.frame.launcher.ui.components.MenuAnchorRect
import app.frame.launcher.ui.components.OptionsLabel
import app.frame.launcher.ui.icons.FrameIcons
import app.frame.launcher.ui.theme.FrameColors
import app.frame.launcher.ui.theme.FrameMotion
import app.frame.launcher.ui.theme.FrameTypography
import app.frame.launcher.ui.theme.pxToDp
import app.frame.launcher.ui.theme.rememberReducedMotion
import app.frame.launcher.ui.theme.runtimeSub12ScaleMultiplier
import app.frame.launcher.ui.theme.runtimeTypeScaleMultiplier
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

@Composable
private fun InfoBlockTransitionEffect(
  presentation: ActivePresentation,
  isScrubbing: Boolean,
  isFirstSessionContent: Boolean,
  reducedMotion: Boolean,
  readyBackdropPath: String,
  isOwnImageActive: Boolean,
  clearLogoManager: ClearLogoManager,
  densityScale: Float,
  settlementTracker: InfoBlockSettlementTracker,
  displayedPresentationState: MutableState<ActivePresentation>,
  displayedLogoPairState: MutableState<ClearLogoPair?>,
  initialLogoSettledState: MutableState<Boolean>,
  blockSwapAlpha: Animatable<Float, AnimationVector1D>,
  blockSwapOffsetX: Animatable<Float, AnimationVector1D>,
  morphEdgeAlpha: Animatable<Float, AnimationVector1D>,
  morphEdgeOffsetY: Animatable<Float, AnimationVector1D>,
  morphBtnAlpha: Animatable<Float, AnimationVector1D>,
  morphBtnOffsetY: Animatable<Float, AnimationVector1D>,
  onFirstSessionContentSettled: () -> Unit,
) {
  val latestReadyBackdropPath by rememberUpdatedState(readyBackdropPath)
  val latestOwnImageActive by rememberUpdatedState(isOwnImageActive)

  suspend fun awaitBackdropReady(target: ActivePresentation) {
    val targetPath = target.item?.backdropPath.orEmpty()
    val needsBackdrop = targetPath.isNotBlank() &&
      !target.isDockSearch &&
      !target.isDockDrawer &&
      !target.isEmptyApp &&
      !latestOwnImageActive
    if (!needsBackdrop) return
    if (latestReadyBackdropPath != targetPath) {
      snapshotFlow { latestReadyBackdropPath == targetPath || latestOwnImageActive }
        .first { it }
    }
  }

  suspend fun resolveLogoAfterBackdrop(newItem: MediaItem?, timeoutMs: Long): ClearLogoPair? {
    if (newItem == null || newItem.logoPath.isNullOrBlank()) return null
    clearLogoManager.getCached(newItem.logoPath)?.let { return it }
    return withTimeoutOrNull(timeoutMs) { clearLogoManager.load(newItem.logoPath) }
  }

  val doAwaitBackdrop: suspend (ActivePresentation) -> Unit = ::awaitBackdropReady
  val doResolveLogo: suspend (MediaItem?, Long) -> ClearLogoPair? = ::resolveLogoAfterBackdrop
  val notifyFirstSessionSettled = onFirstSessionContentSettled

  LaunchedEffect(presentation, isScrubbing, reducedMotion) {
    val host = object : InfoBlockTransitionHost<ActivePresentation, ClearLogoPair> {
      override val displayedPresentation: ActivePresentation get() = displayedPresentationState.value
      override val displayedLogo: ClearLogoPair? get() = displayedLogoPairState.value
      override val initialLogoSettled: Boolean get() = initialLogoSettledState.value
      override val currentBlockAlpha: Float get() = blockSwapAlpha.value

      override fun identityOf(presentation: ActivePresentation) = InfoBlockTargetIdentity(
        key = presentation.key,
        itemId = presentation.item?.id,
        isDockSearch = presentation.isDockSearch,
        isDockDrawer = presentation.isDockDrawer,
        isEmptyApp = presentation.isEmptyApp,
      )

      override fun hasLogoPath(presentation: ActivePresentation): Boolean =
        !presentation.item?.logoPath.isNullOrBlank()

      override fun getCachedLogo(presentation: ActivePresentation): ClearLogoPair? =
        presentation.item?.logoPath?.takeIf { it.isNotBlank() }?.let { clearLogoManager.getCached(it) }

      override suspend fun awaitBackdropReady(presentation: ActivePresentation) {
        doAwaitBackdrop(presentation)
      }

      override suspend fun resolveLogoAfterBackdrop(
        presentation: ActivePresentation,
        timeoutMs: Long,
      ): ClearLogoPair? = doResolveLogo(presentation.item, timeoutMs)

      override fun commitDisplay(
        presentation: ActivePresentation,
        logo: ClearLogoPair?,
        logoSettled: Boolean,
      ) {
        displayedPresentationState.value = presentation
        displayedLogoPairState.value = logo
        initialLogoSettledState.value = logoSettled
      }

      override fun onFirstSessionContentSettled() {
        notifyFirstSessionSettled()
      }

      override fun onSettledLog(presentation: ActivePresentation, logo: ClearLogoPair?) {
        val newItem = presentation.item ?: return
        Log.i(
          STAGE_TAG,
          "Rule §10.2 InfoBlock settled[${newItem.id} '${newItem.title}']: ${if (logo != null) "LOGO" else "TEXT"}",
        )
      }

      override suspend fun animateBlockIn() {
        coroutineScope {
          launch { blockSwapAlpha.animateTo(1f, tween(250, easing = FrameMotion.Ease)) }
          launch { blockSwapOffsetX.animateTo(0f, tween(700, easing = FrameMotion.Ease)) }
        }
      }

      override suspend fun animateBlockOut() {
        coroutineScope {
          launch { blockSwapAlpha.animateTo(0f, tween(FrameMotion.INFO_SWAP_OUT_MS, easing = FrameMotion.Ease)) }
          launch { blockSwapOffsetX.animateTo(-18f * densityScale, tween(FrameMotion.INFO_SWAP_OUT_MS, easing = FrameMotion.Ease)) }
        }
      }

      override suspend fun snapBlockVisible() {
        blockSwapAlpha.snapTo(1f)
        blockSwapOffsetX.snapTo(0f)
      }

      override suspend fun snapBlockHidden() {
        blockSwapAlpha.snapTo(0f)
        blockSwapOffsetX.snapTo(0f)
      }

      override suspend fun animateMorphOut() {
        coroutineScope {
          launch { morphEdgeAlpha.animateTo(0f, tween(FrameMotion.MORPH_OUT_MS, easing = LinearEasing)) }
          launch { morphBtnAlpha.animateTo(0f, tween(FrameMotion.MORPH_OUT_MS, easing = LinearEasing)) }
        }
      }

      override suspend fun animateMorphIn() {
        morphEdgeOffsetY.snapTo(6f * densityScale)
        morphBtnOffsetY.snapTo(6f * densityScale)
        coroutineScope {
          launch { morphEdgeAlpha.animateTo(1f, tween(FrameMotion.MORPH_IN_MS, easing = FrameMotion.Ease)) }
          launch { morphEdgeOffsetY.animateTo(0f, tween(FrameMotion.MORPH_IN_MS, easing = FrameMotion.Ease)) }
          launch { morphBtnAlpha.animateTo(1f, tween(FrameMotion.MORPH_IN_MS, easing = FrameMotion.Ease)) }
          launch { morphBtnOffsetY.animateTo(0f, tween(FrameMotion.MORPH_IN_MS, easing = FrameMotion.Ease)) }
        }
      }

      override suspend fun resetMorphVisible() {
        morphEdgeAlpha.snapTo(1f)
        morphEdgeOffsetY.snapTo(0f)
        morphBtnAlpha.snapTo(1f)
        morphBtnOffsetY.snapTo(0f)
      }
    }
    executeInfoBlockTransition(
      tracker = settlementTracker,
      host = host,
      target = presentation,
      isScrubbing = isScrubbing,
      isFirstSessionContent = isFirstSessionContent,
      reducedMotion = reducedMotion,
    )
  }
}

@Composable
internal fun LeftInfoBlock(
  presentation: ActivePresentation,
  drawerCount: Int,
  clearLogoPair: ClearLogoPair?,
  clearLogoManager: ClearLogoManager,
  readyBackdropPath: String,
  isOwnImageActive: Boolean,
  grayscaleLocked: Boolean,
  lockedButtonWidthDp: Dp,
  cornerReplayKey: Int,
  cornersVisible: Boolean,
  trailerHoldActive: Boolean,
  contentMenuOpen: Boolean = false,
  onActionButtonBounds: (MenuAnchorRect) -> Unit = {},
  isScrubbing: Boolean,
  isFirstSessionContent: Boolean,
  onFirstSessionContentSettled: () -> Unit,
  logoProfiles: Map<String, LogoProfile>,
  textMeasurer: TextMeasurer,
  densityScale: Float,
  modifier: Modifier = Modifier,
) {
  val reducedMotion = rememberReducedMotion()
  val density = LocalDensity.current
  val designUnitPx = with(density) { pxToDp(1f).toPx() }.coerceAtLeast(0.5f)
  val ownerDimAlpha = animateFloatAsState(
    targetValue = if (contentMenuOpen) FrameColors.MENU_OWNER_DIM_ALPHA else 1f,
    animationSpec = tween(durationMillis = if (reducedMotion) 0 else 250, easing = FrameMotion.Ease),
    label = "contentMenuOwnerDim",
  )
  val displayedPresentationState = remember { mutableStateOf(presentation) }
  val displayedLogoPairState = remember {
    mutableStateOf(clearLogoPair ?: presentation.item?.logoPath?.let { clearLogoManager.getCached(it) })
  }
  val initialLogoSettledState = remember { mutableStateOf(false) }
  val settlementTracker = remember { InfoBlockSettlementTracker() }

  val blockSwapAlpha = remember { Animatable(if (reducedMotion) 1f else 0f) }
  val blockSwapOffsetX = remember { Animatable(0f) }
  val morphEdgeAlpha = remember { Animatable(1f) }
  val morphEdgeOffsetY = remember { Animatable(0f) }
  val morphBtnAlpha = remember { Animatable(1f) }
  val morphBtnOffsetY = remember { Animatable(0f) }

  InfoBlockTransitionEffect(
    presentation = presentation,
    isScrubbing = isScrubbing,
    isFirstSessionContent = isFirstSessionContent,
    reducedMotion = reducedMotion,
    readyBackdropPath = readyBackdropPath,
    isOwnImageActive = isOwnImageActive,
    clearLogoManager = clearLogoManager,
    densityScale = densityScale,
    settlementTracker = settlementTracker,
    displayedPresentationState = displayedPresentationState,
    displayedLogoPairState = displayedLogoPairState,
    initialLogoSettledState = initialLogoSettledState,
    blockSwapAlpha = blockSwapAlpha,
    blockSwapOffsetX = blockSwapOffsetX,
    morphEdgeAlpha = morphEdgeAlpha,
    morphEdgeOffsetY = morphEdgeOffsetY,
    morphBtnAlpha = morphBtnAlpha,
    morphBtnOffsetY = morphBtnOffsetY,
    onFirstSessionContentSettled = onFirstSessionContentSettled,
  )

  val activePres = displayedPresentationState.value
  val item = activePres.item
  val activePair = displayedLogoPairState.value

  val clearLogoColorAlpha = remember(item?.id) {
    Animatable(if (reducedMotion && !grayscaleLocked) 1f else 0f)
  }
  LaunchedEffect(item?.id, grayscaleLocked, activePair != null, reducedMotion) {
    if (grayscaleLocked) {
      clearLogoColorAlpha.snapTo(0f)
      return@LaunchedEffect
    }
    if (reducedMotion) {
      clearLogoColorAlpha.snapTo(1f)
      return@LaunchedEffect
    }
    if (activePair != null && clearLogoColorAlpha.value < 0.99f) {
      clearLogoColorAlpha.animateTo(
        targetValue = 1f,
        animationSpec = tween(durationMillis = FrameMotion.DEVELOP_MS, easing = FrameMotion.Develop),
      )
    }
  }

  Box(
    modifier = modifier.graphicsLayer {
      alpha = blockSwapAlpha.value
      translationX = blockSwapOffsetX.value
      compositingStrategy = CompositingStrategy.ModulateAlpha
    },
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .padding(bottom = pxToDp(50f)),
      horizontalAlignment = Alignment.Start,
    ) {
      Box(
        modifier = Modifier
          .height(pxToDp(30f))
          .graphicsLayer {
            alpha = morphEdgeAlpha.value
            translationY = morphEdgeOffsetY.value
            compositingStrategy = CompositingStrategy.ModulateAlpha
          },
        contentAlignment = Alignment.CenterStart,
      ) {
        Text(
          text = activePres.eyebrow,
          style = FrameTypography.edge,
          color = FrameColors.Ink60,
        )
      }

      Spacer(modifier = Modifier.height(pxToDp(32f)))

      InfoBlockLogoOrTitle(
        activePres = activePres,
        drawerCount = drawerCount,
        activePair = activePair,
        initialLogoSettled = initialLogoSettledState.value,
        clearLogoColorAlpha = clearLogoColorAlpha,
      )

      InfoBlockMetaSection(
        activePres = activePres,
        textMeasurer = textMeasurer,
        densityScale = densityScale,
      )

      InfoBlockSynopsisAndCredits(
        activePres = activePres,
        textMeasurer = textMeasurer,
        densityScale = densityScale,
      )

      Spacer(modifier = Modifier.height(pxToDp(38f)))

      InfoBlockActionRow(
        activePres = activePres,
        lockedButtonWidthDp = lockedButtonWidthDp,
        cornersVisible = cornersVisible,
        cornerReplayKey = cornerReplayKey,
        designUnitPx = designUnitPx,
        onActionButtonBounds = onActionButtonBounds,
        morphBtnAlpha = morphBtnAlpha,
        morphBtnOffsetY = morphBtnOffsetY,
        ownerDimAlpha = ownerDimAlpha,
        logoProfiles = logoProfiles,
        grayscaleLocked = grayscaleLocked,
      )
    }

    val showHoldBadge = activePres.dockApp == null && (activePres.showOptionsBadge || activePres.showTrailerBadge)
    if (showHoldBadge) {
      OptionsLabel(
        itemKey = activePres.key,
        keyLabel = stringResource(R.string.key_ok),
        actionLabel = stringResource(activePres.optionsHoldLabelRes),
        holdActive = trailerHoldActive,
        modifier = Modifier
          .align(Alignment.BottomStart)
          .padding(bottom = pxToDp(5f)),
      )
    }
  }
}

@Composable
private fun InfoBlockLogoOrTitle(
  activePres: ActivePresentation,
  drawerCount: Int,
  activePair: ClearLogoPair?,
  initialLogoSettled: Boolean,
  clearLogoColorAlpha: Animatable<Float, *>,
) {
  val item = activePres.item
  val dockApp = activePres.dockApp
  when {
    activePres.isDockSearch -> {
      Text(
        text = uppercaseUiText(stringResource(R.string.dock_search_title)),
        style = FrameTypography.logoTxt(76f),
        color = FrameColors.Ink,
        maxLines = 2,
      )
    }
    activePres.isDockDrawer -> {
      Text(
        text = uppercaseUiText(pluralStringResource(R.plurals.dock_drawer_count, drawerCount, drawerCount)),
        style = FrameTypography.logoTxt(76f),
        color = FrameColors.Ink,
        maxLines = 2,
      )
    }
    activePres.isEmptyApp && dockApp != null -> {
      Text(
        text = uppercaseSpecialName(dockApp.name),
        style = FrameTypography.logoTxt(titleFitPx(dockApp.name)),
        color = FrameColors.Ink,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
      )
    }
    item != null && !item.logoPath.isNullOrBlank() && activePair != null -> {
      val natW = activePair.widthPx.toFloat().coerceAtLeast(1f)
      val natH = activePair.heightPx.toFloat().coerceAtLeast(1f)
      val scale = minOf(1f, 600f / natW, 200f / natH)
      val targetW = pxToDp(natW * scale)
      val targetH = pxToDp(natH * scale)
      Box(
        modifier = Modifier.size(width = targetW, height = targetH),
        contentAlignment = Alignment.CenterStart,
      ) {
        Image(
          bitmap = activePair.gray,
          contentDescription = item.title,
          contentScale = ContentScale.Fit,
          filterQuality = FilterQuality.High,
          colorFilter = FrameColors.GrayInkTint,
          modifier = Modifier.fillMaxSize(),
        )
        Image(
          bitmap = activePair.color,
          contentDescription = null,
          contentScale = ContentScale.Fit,
          filterQuality = FilterQuality.High,
          modifier = Modifier
            .fillMaxSize()
            .graphicsLayer {
              alpha = clearLogoColorAlpha.value
              compositingStrategy = CompositingStrategy.ModulateAlpha
            },
        )
      }
    }
    item != null && !item.logoPath.isNullOrBlank() && !initialLogoSettled -> {
      Spacer(modifier = Modifier.height(pxToDp(120f)))
    }
    item != null -> {
      val uiLanguage = LocalUiLanguage.current
      Text(
        text = uppercaseMediaTitle(item.title, item.titleLanguageTag, item.englishTitle, uiLanguage),
        style = FrameTypography.logoTxt(titleFitPx(item.title)),
        color = FrameColors.Ink,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
      )
    }
  }
}

@Composable
private fun InfoBlockMetaSection(
  activePres: ActivePresentation,
  textMeasurer: TextMeasurer,
  densityScale: Float,
) {
  val item = activePres.item
  when {
    activePres.isDockSearch -> {
      Spacer(modifier = Modifier.height(pxToDp(30f)))
      MetaRowRaw(
        leading = listOf(
          uppercaseUiText(stringResource(R.string.dock_search_meta_movie)),
          uppercaseUiText(stringResource(R.string.dock_search_meta_series)),
          uppercaseUiText(stringResource(R.string.dock_search_meta_actor)),
          uppercaseUiText(stringResource(R.string.dock_search_meta_director)),
        ),
        genre = null,
        trailing = null,
        live = false,
        ellipsisGenre = false,
      )
    }
    !activePres.isDockDrawer && !activePres.isEmptyApp && item != null -> {
      Spacer(modifier = Modifier.height(pxToDp(30f)))
      val infoContext = LocalContext.current
      val resources = infoContext.resources
      val genreTable = remember(infoContext) { GenreTable.fromContext(infoContext) }
      val uiLanguage = LocalUiLanguage.current
      val runtimeScale = runtimeTypeScaleMultiplier
      val runtimeSub12 = runtimeSub12ScaleMultiplier
      val kindLabel = ButtonWidthMeasurer.kindLabelFor(resources, item.kind)
      val durLabel = ButtonWidthMeasurer.durationLabelFor(resources, item)
      val resolvedGenre = remember(item.id, item.genreIds, item.genre, uiLanguage, genreTable) {
        genreTable.resolveForItem(item, uiLanguage)
      }
      if (kindLabel.isNotEmpty() || item.year.isNotBlank() || resolvedGenre.isNotBlank() || durLabel.isNotBlank()) {
        val fitted = remember(
          item.id,
          kindLabel,
          item.year,
          resolvedGenre,
          durLabel,
          uiLanguage,
          densityScale,
          runtimeScale,
          runtimeSub12,
        ) {
          MetaLineFitter.fit(
            kind = kindLabel,
            yearOrChannel = item.year,
            rawGenre = resolvedGenre,
            dur = durLabel,
            uiLanguageTag = uiLanguage,
            textMeasurer = textMeasurer,
            densityScale = densityScale,
          )
        }
        MetaRowRaw(
          leading = fitted.leading,
          genre = fitted.genreText,
          trailing = fitted.trailing,
          live = item.live,
          ellipsisGenre = fitted.needsEllipsisOnSingleGenre,
        )
      }
    }
  }
}

@Composable
private fun InfoBlockSynopsisAndCredits(
  activePres: ActivePresentation,
  textMeasurer: TextMeasurer,
  densityScale: Float,
) {
  val item = activePres.item
  val lineText = when {
    activePres.isDockSearch -> stringResource(R.string.dock_search_line)
    activePres.isDockDrawer -> stringResource(R.string.dock_drawer_line)
    activePres.isEmptyApp -> stringResource(R.string.dock_empty_app_line)
    item != null -> item.line
    else -> ""
  }
  if (lineText.isNotBlank()) {
    Spacer(modifier = Modifier.height(pxToDp(18f)))
    Text(
      text = lineText,
      style = FrameTypography.line,
      color = FrameColors.Ink86,
      maxLines = 3,
      overflow = TextOverflow.Ellipsis,
      modifier = Modifier.widthIn(max = pxToDp(740f)),
    )
  }

  if (!activePres.isDockSearch && !activePres.isDockDrawer && !activePres.isEmptyApp && item != null) {
    val creditsResources = LocalContext.current.resources
    val creditsUiLanguage = LocalUiLanguage.current
    val runtimeScale = runtimeTypeScaleMultiplier
    val runtimeSub12 = runtimeSub12ScaleMultiplier
    val isSeriesCredits = LiveDataRules.normalizeKind(item.kind) == LiveDataRules.KIND_SERIES
    val fittedCredits = remember(
      item.id,
      item.directors,
      item.cast,
      item.originalLanguage,
      creditsUiLanguage,
      densityScale,
      runtimeScale,
      runtimeSub12,
    ) {
      CreditsLineFitter.fit(
        directors = item.directors,
        cast = item.cast,
        isSeries = isSeriesCredits,
        originalLanguage = item.originalLanguage,
        uiLanguageTag = creditsUiLanguage,
        resources = creditsResources,
        textMeasurer = textMeasurer,
        densityScale = densityScale,
      )
    }
    if (fittedCredits != null && !fittedCredits.isEmpty) {
      Spacer(modifier = Modifier.height(pxToDp(22f)))
      Text(
        text = fittedCredits.toAnnotatedString(),
        style = FrameTypography.monoSlate,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.widthIn(max = pxToDp(740f)),
      )
    }
  }
}

@Composable
private fun InfoBlockActionRow(
  activePres: ActivePresentation,
  lockedButtonWidthDp: Dp,
  cornersVisible: Boolean,
  cornerReplayKey: Int,
  designUnitPx: Float,
  onActionButtonBounds: (MenuAnchorRect) -> Unit,
  morphBtnAlpha: Animatable<Float, *>,
  morphBtnOffsetY: Animatable<Float, *>,
  ownerDimAlpha: State<Float>,
  logoProfiles: Map<String, LogoProfile>,
  grayscaleLocked: Boolean,
) {
  val item = activePres.item
  val dockApp = activePres.dockApp
  val resources = LocalContext.current.resources
  val primaryProviderInstalled = activePres.providers.firstOrNull()?.installed ?: true
  val btnLabel = when {
    activePres.isDockSearch -> stringResource(R.string.action_open_search)
    activePres.isDockDrawer -> stringResource(R.string.action_open_drawer)
    dockApp != null -> stringResource(if (dockApp.installed) R.string.action_open_app else R.string.action_install)
    item != null -> ButtonWidthMeasurer.actionLabelFor(resources, item, installedPrimaryApp = primaryProviderInstalled)
    else -> stringResource(R.string.action_play)
  }
  val btnSub = when {
    activePres.isDockSearch || activePres.isDockDrawer || dockApp != null -> ""
    item != null -> ButtonWidthMeasurer.actionSubFor(resources, item)
    else -> ""
  }
  val btnIcon = when {
    activePres.isDockSearch -> FrameIcons.SearchButton
    activePres.isDockDrawer -> FrameIcons.AppsButton
    dockApp != null || item?.openAppOnly == true -> FrameIcons.Open
    else -> FrameIcons.Play
  }

  Row(
    modifier = Modifier.wrapContentWidth(align = Alignment.Start, unbounded = true),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    ActionButton(
      icon = btnIcon,
      label = btnLabel,
      subLabel = btnSub,
      progress = activePres.buttonProgress,
      minWidthDp = lockedButtonWidthDp,
      focused = true,
      showCorners = cornersVisible,
      cornerReplayKey = cornerReplayKey,
      modifier = Modifier
        .onGloballyPositioned { coords ->
          val pos = coords.positionInRoot()
          val sz = coords.size
          onActionButtonBounds(
            MenuAnchorRect(
              leftPx = pos.x / designUnitPx,
              topPx = pos.y / designUnitPx,
              rightPx = (pos.x + sz.width) / designUnitPx,
              bottomPx = (pos.y + sz.height) / designUnitPx,
            ),
          )
        }
        .graphicsLayer {
          alpha = morphBtnAlpha.value * ownerDimAlpha.value
          translationY = morphBtnOffsetY.value
          compositingStrategy = CompositingStrategy.ModulateAlpha
        },
    )

    if (!activePres.isDockSearch &&
      !activePres.isDockDrawer &&
      !activePres.isEmptyApp &&
      activePres.dockApp == null &&
      item != null &&
      activePres.providers.isNotEmpty()
    ) {
      ProviderLogoRow(
        itemKey = activePres.key,
        providers = activePres.providers,
        logoProfiles = logoProfiles,
        grayscaleLocked = grayscaleLocked,
        leadingGapDp = pxToDp(56f),
      )
    }
  }
}

@Composable
internal fun MetaRowRaw(
  leading: List<String>,
  genre: String?,
  trailing: String?,
  live: Boolean,
  ellipsisGenre: Boolean,
) {
  Row(
    modifier = Modifier.widthIn(max = pxToDp(860f)),
    horizontalArrangement = Arrangement.spacedBy(pxToDp(30f)),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    leading.forEachIndexed { idx, part ->
      Row(verticalAlignment = Alignment.CenterVertically) {
        if (live && idx == 0) {
          Box(
            modifier = Modifier
              .size(pxToDp(8f))
              .clip(CircleShape)
              .background(FrameColors.Ink),
          )
          Spacer(modifier = Modifier.width(pxToDp(10f)))
        }
        Text(
          text = part,
          style = FrameTypography.meta,
          color = FrameColors.Ink72,
          maxLines = 1,
        )
      }
    }
    if (!genre.isNullOrBlank()) {
      Text(
        text = genre,
        style = FrameTypography.meta,
        color = FrameColors.Ink72,
        maxLines = 1,
        overflow = if (ellipsisGenre) TextOverflow.Ellipsis else TextOverflow.Clip,
        modifier = Modifier.weight(1f, fill = false),
      )
    }
    if (!trailing.isNullOrBlank()) {
      Text(
        text = trailing,
        style = FrameTypography.meta,
        color = FrameColors.Ink72,
        maxLines = 1,
      )
    }
  }
}

private class ProviderAnimSlot(
  var app: AppEntry,
  initialAlpha: Float,
) {
  val alpha = Animatable(initialAlpha)
  var fadeJob: Job? = null
}

@Composable
internal fun ProviderLogoRow(
  itemKey: String,
  providers: List<AppEntry>,
  logoProfiles: Map<String, LogoProfile>,
  grayscaleLocked: Boolean,
  startColored: Boolean = false,
  leadingGapDp: Dp = 0.dp,
) {
  val reducedMotion = rememberReducedMotion()
  val slots = remember(itemKey) { mutableStateMapOf<String, ProviderAnimSlot>() }
  var orderedIds by remember(itemKey) { mutableStateOf<List<String>>(emptyList()) }
  var hasSeeded by remember(itemKey) { mutableStateOf(false) }

  LaunchedEffect(itemKey, providers, reducedMotion) {
    val targetIds = providers.map { it.id }.toSet()
    if (!hasSeeded) {
      hasSeeded = true
      val newOrder = mutableListOf<String>()
      providers.forEachIndexed { idx, app ->
        val slot = ProviderAnimSlot(app, if (reducedMotion) 1f else 0f)
        slots[app.id] = slot
        newOrder.add(app.id)
        if (!reducedMotion) {
          slot.fadeJob = launch {
            delay((FrameMotion.PROVIDER_DELAY_MS + idx * FrameMotion.PROVIDER_STAGGER_MS).toLong())
            slot.alpha.animateTo(
              targetValue = 1f,
              animationSpec = tween(durationMillis = FrameMotion.PROVIDER_IN_MS, easing = FrameMotion.Ease),
            )
          }
        }
      }
      orderedIds = newOrder
      return@LaunchedEffect
    }

    val existingOrder = orderedIds.toMutableList()
    val enteringFromEmpty = existingOrder.isEmpty()
    for (existingId in existingOrder.toList()) {
      if (existingId !in targetIds) {
        val removingSlot = slots[existingId] ?: continue
        removingSlot.fadeJob?.cancel()
        if (reducedMotion) {
          orderedIds = orderedIds - existingId
          slots.remove(existingId)
        } else {
          removingSlot.fadeJob = launch {
            removingSlot.alpha.animateTo(0f, tween(durationMillis = 300, easing = FrameMotion.Ease))
            orderedIds = orderedIds - existingId
            slots.remove(existingId)
          }
        }
      }
    }

    var addedIndex = 0
    providers.forEach { app ->
      val currentSlot = slots[app.id]
      if (currentSlot != null) {
        currentSlot.app = app
        if (app.id !in orderedIds) orderedIds = orderedIds + app.id
        if (currentSlot.alpha.value < 0.99f && currentSlot.fadeJob?.isActive != true) {
          currentSlot.fadeJob?.cancel()
          currentSlot.fadeJob = launch {
            if (reducedMotion) {
              currentSlot.alpha.snapTo(1f)
            } else {
              currentSlot.alpha.animateTo(1f, tween(durationMillis = 520, easing = FrameMotion.Ease))
            }
          }
        }
      } else {
        val idxForDelay = addedIndex++
        val addedSlot = ProviderAnimSlot(app, if (reducedMotion) 1f else 0f)
        slots[app.id] = addedSlot
        orderedIds = orderedIds + app.id
        if (!reducedMotion) {
          addedSlot.fadeJob = launch {
            val delayMs = if (enteringFromEmpty) {
              (FrameMotion.PROVIDER_DELAY_MS + idxForDelay * FrameMotion.PROVIDER_STAGGER_MS).toLong()
            } else {
              200L
            }
            val durationMs = if (enteringFromEmpty) FrameMotion.PROVIDER_IN_MS else 520
            delay(delayMs)
            addedSlot.alpha.animateTo(1f, tween(durationMillis = durationMs, easing = FrameMotion.Ease))
          }
        }
      }
    }
  }

  if (orderedIds.isEmpty()) return

  Row(
    modifier = Modifier
      .padding(start = leadingGapDp)
      .height(pxToDp(68f)),
    horizontalArrangement = Arrangement.spacedBy(pxToDp(30f)),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    val inkFactors = LogoInkEqualizer.rowFactors(
      orderedIds.mapNotNull { id -> slots[id]?.app?.id?.let { aid -> logoProfiles[aid]?.let { aid to it } } }.toMap(),
    )
    orderedIds.forEach { appId ->
      val slot = slots[appId] ?: return@forEach
      ProviderLogoItem(
        itemKey = itemKey,
        appId = appId,
        slot = slot,
        profile = logoProfiles[slot.app.id],
        inkFactor = inkFactors[slot.app.id] ?: 1f,
        grayscaleLocked = grayscaleLocked,
        startColored = startColored,
        reducedMotion = reducedMotion,
      )
    }
  }
}

@Composable
private fun ProviderLogoItem(
  itemKey: String,
  appId: String,
  slot: ProviderAnimSlot,
  profile: LogoProfile?,
  inkFactor: Float,
  grayscaleLocked: Boolean,
  startColored: Boolean,
  reducedMotion: Boolean,
) {
  val app = slot.app
  val alphaVal = slot.alpha.value
  val logoColorAlpha = remember(itemKey, appId) {
    Animatable(if (!grayscaleLocked && (startColored || reducedMotion)) 1f else 0f)
  }
  LaunchedEffect(itemKey, appId, grayscaleLocked, reducedMotion, startColored) {
    when {
      grayscaleLocked -> {
        logoColorAlpha.animateTo(
          targetValue = 0f,
          animationSpec = tween(durationMillis = if (reducedMotion) 0 else 1000, easing = FrameMotion.Ease),
        )
      }
      startColored || reducedMotion -> {
        logoColorAlpha.snapTo(1f)
      }
      else -> {
        logoColorAlpha.animateTo(
          targetValue = 1f,
          animationSpec = tween(durationMillis = FrameMotion.DEVELOP_MS, easing = FrameMotion.Develop),
        )
      }
    }
  }
  Box(
    modifier = Modifier.graphicsLayer {
      this.alpha = alphaVal
      translationY = (1f - alphaVal) * pxToDp(4f).toPx()
      compositingStrategy = CompositingStrategy.ModulateAlpha
    },
    contentAlignment = Alignment.CenterStart,
  ) {
    val slotState = LogoSlotRules.resolve(profile, app.id in LocalLogoNoneIds.current)
    val logoReveal by animateFloatAsState(
      targetValue = if (profile != null) 1f else 0f,
      animationSpec = tween(durationMillis = if (reducedMotion) 0 else FrameMotion.DEVELOP_FOCUS_MS, easing = FrameMotion.Develop),
      label = "providerLogoReveal_$appId",
    )
    if (profile != null) {
      val colorA = if (grayscaleLocked) 0f else logoColorAlpha.value
      Box(
        modifier = Modifier
          .requiredSize(profile.providerSizeDp(inkFactor))
          .offset(y = profile.opticalOffsetYDp(profile.providerSizeDp(inkFactor).height))
          .graphicsLayer { alpha = logoReveal },
      ) {
        Image(
          bitmap = profile.grayBitmap,
          contentDescription = app.name,
          contentScale = ContentScale.Fit,
          filterQuality = FilterQuality.High,
          colorFilter = FrameColors.GrayInkTint,
          modifier = Modifier.fillMaxSize(),
        )
        if (colorA > 0.001f) {
          Image(
            bitmap = profile.colorBitmap,
            contentDescription = null,
            contentScale = ContentScale.Fit,
            filterQuality = FilterQuality.High,
            modifier = Modifier
              .fillMaxSize()
              .graphicsLayer {
                alpha = colorA
                compositingStrategy = CompositingStrategy.ModulateAlpha
              },
          )
        }
      }
    } else if (LogoSlotRules.drawsName(slotState)) {
      Text(
        text = app.name,
        style = FrameTypography.pvText,
        color = FrameColors.Ink,
      )
    }
  }
}
