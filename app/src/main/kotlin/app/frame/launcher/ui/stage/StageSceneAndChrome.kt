package app.frame.launcher.ui.stage

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import app.frame.launcher.BuildConfig
import app.frame.launcher.R
import app.frame.launcher.data.model.AppEntry
import app.frame.launcher.data.model.MediaItem
import app.frame.launcher.domain.rules.CinemaSlateData
import app.frame.launcher.domain.rules.CinemaZonePlacement
import app.frame.launcher.domain.rules.DriftOffset
import app.frame.launcher.domain.rules.ZoneCandidate
import app.frame.launcher.domain.rules.LocalUiLanguage
import app.frame.launcher.domain.rules.LocalLogoNoneIds
import app.frame.launcher.domain.rules.LogoProfile
import app.frame.launcher.domain.rules.LogoSlotRules
import app.frame.launcher.domain.rules.OwnImageCinemaRules
import app.frame.launcher.domain.rules.uppercaseMediaTitle
import app.frame.launcher.domain.rules.uppercaseUiText
import app.frame.launcher.ui.backdrop.BackdropDipObserver
import app.frame.launcher.ui.backdrop.BackdropLayer
import app.frame.launcher.ui.backdrop.BackdropManager
import app.frame.launcher.ui.backdrop.OwnImageAssets
import app.frame.launcher.ui.backdrop.ShadeOverlay
import app.frame.launcher.ui.components.ActionButton
import app.frame.launcher.ui.components.FrameBrandMark
import app.frame.launcher.ui.components.FrameCorners
import app.frame.launcher.ui.icons.FrameIcons
import app.frame.launcher.ui.theme.FrameColors
import app.frame.launcher.ui.theme.FrameMotion
import app.frame.launcher.ui.theme.FrameTypography
import app.frame.launcher.ui.theme.pxToDp
import app.frame.launcher.ui.theme.rememberReducedMotion
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

@Composable
internal fun StageScalableScene(
  sceneScaleState: State<Float>,
  cinemaBarFractionState: State<Float>,
  cinemaDriftOffset: DriftOffset,
  backdropItem: MediaItem?,
  cinemaPlacements: Map<String, CinemaZonePlacement>,
  searchOpen: Boolean,
  appsModalOpen: Boolean,
  cinemaMode: Boolean,
  isEmptyFrameActive: Boolean,
  isBToNormalTransitioning: Boolean,
  ownImageCoverActive: Boolean,
  bToNormalAnim: Animatable<Float, *>,
  dockOpen: Boolean,
  settledBackdropPath: String,
  backdropManager: BackdropManager,
  grayscaleLocked: Boolean,
  instantInitialDip: Boolean,
  holdDevelop: Boolean,
  backdropDimAlpha: Float,
  trailerExitSnap: Boolean,
  networkRefreshToken: Int,
  backdropDip: BackdropDipObserver,
  onBackdropReady: (String) -> Unit,
  isCOwnImageActive: Boolean,
  currentReelItem: MediaItem?,
  displayedCinemaFrame: DisplayedCinemaFrame?,
  cinemaReady: Boolean,
  zoneDebug: Boolean,
) {
  val driftUnitPx = with(LocalDensity.current) { pxToDp(1f).toPx() }.coerceAtLeast(0.5f)
  Box(
    modifier = Modifier
      .fillMaxSize()
      .graphicsLayer {
        val s = sceneScaleState.value
        val driftScale = (cinemaBarFractionState.value / 0.11f).coerceIn(0f, 1f)
        translationX = cinemaDriftOffset.xPx * driftUnitPx * driftScale
        translationY = cinemaDriftOffset.yPx * driftUnitPx * driftScale
        scaleX = s
        scaleY = s
        transformOrigin = TransformOrigin.Center
      },
  ) {
    val incomingCinemaPivot: Pair<Float, Float> = backdropItem
      ?.let { cinemaPlacements[it.id]?.best }
      ?.let { (it.xFraction + it.wFraction * 0.5f) to (it.yFraction + it.hFraction * 0.5f) }
      ?: (0.5f to 0.5f)

    val coverFullscreenBackdrop = !searchOpen && !appsModalOpen && !cinemaMode &&
      (isEmptyFrameActive && !isBToNormalTransitioning)
    val coverForOwnImageRect = ownImageCoverActive && !isEmptyFrameActive

    Box(modifier = Modifier.fillMaxSize().background(if (cinemaMode) Color.Black else FrameColors.Bg)) {
      Box(
        modifier = Modifier
          .fillMaxSize()
          .graphicsLayer {
            if (isBToNormalTransitioning) {
              val t = bToNormalAnim.value.coerceIn(0f, 1f)
              val startScale = 560f / 1920f
              val s = startScale + (1f - startScale) * t
              val centerYFrac = if (dockOpen) 0.40f else 0.44f
              scaleX = s
              scaleY = s
              translationY = (centerYFrac - 0.5f) * size.height * (1f - t)
              transformOrigin = TransformOrigin.Center
            }
          },
      ) {
        BackdropLayer(
          backdropPath = settledBackdropPath,
          nextPrefetchPath = null,
          backdropManager = backdropManager,
          grayscaleLocked = grayscaleLocked,
          dimAlpha = backdropDimAlpha,
          cinemaMode = cinemaMode && !trailerExitSnap,
          incomingCinemaPivot = incomingCinemaPivot,
          refreshToken = networkRefreshToken,
          instantInitialDip = instantInitialDip,
          holdDevelop = holdDevelop,
          dipObserver = backdropDip,
          onBackdropReady = onBackdropReady,
          modifier = Modifier.fillMaxSize(),
        )

        if (searchOpen || appsModalOpen) {
          SearchAppsShadeOverlay(modifier = Modifier.fillMaxSize())
        } else {
          ShadeOverlay(
            cinemaMode = cinemaMode && !trailerExitSnap,
            dipAlpha = { if (cinemaMode && !trailerExitSnap) backdropDip.alpha else 1f },
            modifier = Modifier.fillMaxSize(),
          )
        }
      }

      if (coverFullscreenBackdrop || coverForOwnImageRect) {
        Box(modifier = Modifier.fillMaxSize().background(if (cinemaMode) Color.Black else FrameColors.Bg))
      }
    }

    if (!searchOpen && !appsModalOpen && !isEmptyFrameActive && !isCOwnImageActive) {
      val activeItem = currentReelItem
      val cinemaFrame = displayedCinemaFrame
      val overlayItem = when {
        cinemaMode -> cinemaFrame?.item ?: activeItem
        zoneDebug -> activeItem
        else -> cinemaFrame?.item
      }
      val overlayPlacement = when {
        cinemaMode -> cinemaFrame?.placement ?: activeItem?.let { cinemaPlacements[it.id] }
        zoneDebug -> activeItem?.let { cinemaPlacements[it.id] }
        else -> cinemaFrame?.placement
      }
      CinemaLogoAndDebugOverlay(
        cinemaMode = cinemaMode,
        cinemaReady = cinemaReady && !trailerExitSnap,
        zoneDebug = zoneDebug && BuildConfig.DEBUG,
        item = overlayItem,
        clearLogoPair = cinemaFrame?.logoPair,
        placement = overlayPlacement,
        dipAlpha = { if (cinemaMode && !trailerExitSnap) backdropDip.alpha else 1f },
      )
    }
  }
}

@Composable
internal fun DirectionHint(
  label: String,
  icon: ImageVector,
  modifier: Modifier = Modifier,
) {
  Row(
    modifier = modifier,
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Text(
      text = uppercaseUiText(label),
      style = FrameTypography.shint,
      color = FrameColors.Ink55,
    )
    Spacer(modifier = Modifier.width(pxToDp(14f)))
    VectorIcon(
      imageVector = icon,
      tint = FrameColors.Ink55,
      width = pxToDp(16f),
      height = pxToDp(10f),
    )
  }
}

@Composable
internal fun TopChromeBar(
  visible: Boolean,
  brandMarkReplayKey: Int,
  holdingForReturn: Boolean = false,
  showSystemHint: Boolean,
  isOffline: Boolean = false,
  modifier: Modifier = Modifier,
) {
  val reducedMotion = rememberReducedMotion()
  val density = LocalDensity.current
  val alphaState = animateFloatAsState(
    targetValue = if (visible) 1f else 0f,
    animationSpec = tween(durationMillis = if (reducedMotion || holdingForReturn) 0 else 550, easing = FrameMotion.Ease),
    label = "topBarAlpha",
  )
  val hintAlphaState = animateFloatAsState(
    targetValue = if (showSystemHint) 1f else 0f,
    animationSpec = tween(durationMillis = if (reducedMotion) 0 else 400, easing = FrameMotion.Ease),
    label = "sysHintAlpha",
  )
  val offlineAlphaState = animateFloatAsState(
    targetValue = if (isOffline) 1f else 0f,
    animationSpec = tween(durationMillis = if (reducedMotion) 0 else 400, easing = FrameMotion.Ease),
    label = "offlineBadgeAlpha",
  )
  var systemHintWidthPx by remember { mutableIntStateOf(0) }
  val hintWidthDp = with(density) { systemHintWidthPx.toDp() }

  Box(
    modifier = modifier
      .padding(start = pxToDp(120f), end = pxToDp(120f), top = pxToDp(66f))
      .graphicsLayer {
        alpha = alphaState.value
        compositingStrategy = CompositingStrategy.ModulateAlpha
      },
  ) {
    FrameBrandMark(
      replayKey = brandMarkReplayKey,
      holdingForReturn = holdingForReturn,
      modifier = Modifier.align(Alignment.CenterStart),
    )

    Text(
      text = uppercaseUiText(stringResource(R.string.badge_offline)),
      style = FrameTypography.offlineBadge,
      color = FrameColors.Ink55,
      modifier = Modifier
        .align(Alignment.CenterEnd)
        .padding(end = hintWidthDp + pxToDp(40f))
        .graphicsLayer {
          alpha = offlineAlphaState.value
          compositingStrategy = CompositingStrategy.ModulateAlpha
        },
    )

    DirectionHint(
      label = stringResource(R.string.hint_system),
      icon = FrameIcons.ChevronUp,
      modifier = Modifier
        .align(Alignment.CenterEnd)
        .onSizeChanged { systemHintWidthPx = it.width }
        .graphicsLayer {
          alpha = hintAlphaState.value
          compositingStrategy = CompositingStrategy.ModulateAlpha
        },
    )
  }
}

@Composable
internal fun BottomReelBar(
  visible: Boolean,
  currentIndex: Int,
  totalCount: Int,
  areaTitle: String,
  modifier: Modifier = Modifier,
) {
  if (totalCount <= 0) return

  val reducedMotion = rememberReducedMotion()
  val alphaState = animateFloatAsState(
    targetValue = if (visible) 1f else 0f,
    animationSpec = tween(durationMillis = if (reducedMotion) 0 else 500, easing = FrameMotion.Ease),
    label = "bottomReelAlpha",
  )

  val activePosState = animateFloatAsState(
    targetValue = currentIndex.toFloat(),
    animationSpec = tween(durationMillis = if (reducedMotion) 0 else 500, easing = FrameMotion.Spring),
    label = "activeTickPos",
  )

  val ticksWidthDp = pxToDp(totalCount * 3f + (totalCount - 1).coerceAtLeast(0) * 12f)

  val counterAnnotated = remember(areaTitle, currentIndex, totalCount) {
    buildAnnotatedString {
      append(areaTitle)
      withStyle(SpanStyle(color = FrameColors.Ink45)) {
        append(" · ")
      }
      append("${"%02d".format(Locale.ROOT, currentIndex + 1)} / ${"%02d".format(Locale.ROOT, totalCount)}")
    }
  }

  Row(
    modifier = modifier
      .padding(start = pxToDp(120f), end = pxToDp(120f), bottom = pxToDp(100f))
      .graphicsLayer {
        alpha = alphaState.value
        translationY = (1f - alphaState.value) * pxToDp(30f).toPx()
        compositingStrategy = CompositingStrategy.ModulateAlpha
      },
    verticalAlignment = Alignment.Bottom,
  ) {
    Text(
      text = counterAnnotated,
      style = FrameTypography.reelCounter,
      color = FrameColors.Ink85,
      modifier = Modifier.alignByBaseline(),
    )

    Spacer(modifier = Modifier.width(pxToDp(30f)))

    Canvas(
      modifier = Modifier
        .width(ticksWidthDp)
        .height(pxToDp(38f))
        .alignBy { it.measuredHeight },
    ) {
      val pos = activePosState.value
      val barW = pxToDp(3f).toPx()
      val gap = pxToDp(12f).toPx()
      val hMin = pxToDp(14f).toPx()
      val hMax = pxToDp(38f).toPx()
      for (i in 0 until totalCount) {
        val t = (1f - abs(i - pos)).coerceIn(0f, 1f)
        val h = hMin + (hMax - hMin) * t
        val x = i * (barW + gap)
        drawRect(
          color = if (t > 0.5f) FrameColors.Ink else FrameColors.Ink28,
          topLeft = Offset(x, size.height - h),
          size = Size(barW, h),
        )
      }
    }

    Spacer(modifier = Modifier.weight(1f))

    Text(
      text = uppercaseUiText(stringResource(R.string.hint_apps)),
      style = FrameTypography.shint,
      color = FrameColors.Ink55,
      modifier = Modifier.alignByBaseline(),
    )
    Spacer(modifier = Modifier.width(pxToDp(14f)))
    VectorIcon(
      imageVector = FrameIcons.ChevronDown,
      tint = FrameColors.Ink55,
      width = pxToDp(16f),
      height = pxToDp(10f),
      modifier = Modifier.alignBy { it.measuredHeight },
    )
  }
}

@Composable
internal fun CinemaLogoAndDebugOverlay(
  cinemaMode: Boolean,
  cinemaReady: Boolean,
  zoneDebug: Boolean,
  item: MediaItem?,
  clearLogoPair: ClearLogoPair?,
  placement: CinemaZonePlacement?,
  dipAlpha: () -> Float = { 1f },
) {
  val reducedMotion = rememberReducedMotion()
  val visibleTarget = cinemaMode && cinemaReady
  val logoAlphaState = animateFloatAsState(
    targetValue = if (visibleTarget) 1f else 0f,
    animationSpec = tween(
      durationMillis = if (reducedMotion) 0 else if (visibleTarget) 1400 else 600,
      delayMillis = if (visibleTarget && !reducedMotion) 1600 else 0,
      easing = FrameMotion.Ease,
    ),
    label = "cinemaLogoAlpha",
  )

  if ((!cinemaMode && !zoneDebug && logoAlphaState.value <= 0.01f) || item == null) return

  BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
    val fullW = constraints.maxWidth.toFloat()
    val fullH = constraints.maxHeight.toFloat()
    val density = LocalDensity.current.density

    if (zoneDebug && placement != null) {
      CinemaZoneDebugBoxes(placement = placement, fullW = fullW, fullH = fullH, density = density)
    }

    if ((cinemaMode || logoAlphaState.value > 0.01f) && placement != null) {
      val best = placement.best
      val innerAlignment = when (best.key) {
        "bl" -> Alignment.BottomStart
        "bc" -> Alignment.BottomCenter
        "br" -> Alignment.BottomEnd
        "tl" -> Alignment.TopStart
        "tc" -> Alignment.TopCenter
        "tr" -> Alignment.TopEnd
        "ml" -> Alignment.CenterStart
        "mr" -> Alignment.CenterEnd
        else -> Alignment.BottomStart
      }
      val hasLogo = !item.logoPath.isNullOrBlank() && clearLogoPair != null
      if (hasLogo) {
        CinemaClearLogoBox(
          item = item,
          clearLogoPair = clearLogoPair,
          best = best,
          innerAlignment = innerAlignment,
          fullW = fullW,
          fullH = fullH,
          density = density,
          logoAlphaState = logoAlphaState,
          dipAlpha = dipAlpha,
        )
      } else {
        CinemaFallbackTitleBox(
          item = item,
          best = best,
          innerAlignment = innerAlignment,
          fullW = fullW,
          fullH = fullH,
          density = density,
          logoAlphaState = logoAlphaState,
          dipAlpha = dipAlpha,
        )
      }
    }
  }
}

@Composable
private fun CinemaZoneDebugBoxes(
  placement: CinemaZonePlacement,
  fullW: Float,
  fullH: Float,
  density: Float,
) {
  for (c in placement.candidates) {
    val isBest = c.key == placement.best.key
    val xPx = (c.xFraction * fullW).roundToInt()
    val yPx = (c.yFraction * fullH).roundToInt()
    val wDp = ((c.wFraction * fullW) / density).dp
    val hDp = ((c.hFraction * fullH) / density).dp

    Box(
      modifier = Modifier
        .offset { IntOffset(xPx, yPx) }
        .size(width = wDp, height = hDp)
        .border(
          width = if (isBest) 2.dp else 1.dp,
          color = if (isBest) Color(0xFFF5F2EC) else FrameColors.Ink35,
        )
        .background(if (isBest) Color(0x28F5F2EC) else Color(0x0CF5F2EC))
        .padding(6.dp),
    ) {
      Text(
        text = "${c.key} (${c.label}) lum=${"%.2f".format(c.lum)} sc=${"%.3f".format(c.score)}",
        style = FrameTypography.zoneDebug,
        color = if (isBest) FrameColors.Ink else FrameColors.Ink60,
      )
    }
  }
}

@Composable
private fun CinemaClearLogoBox(
  item: MediaItem,
  clearLogoPair: ClearLogoPair,
  best: ZoneCandidate,
  innerAlignment: Alignment,
  fullW: Float,
  fullH: Float,
  density: Float,
  logoAlphaState: State<Float>,
  dipAlpha: () -> Float,
) {
  val xPx = (best.xFraction * fullW).roundToInt()
  val wDp = ((best.wFraction * fullW) / density).dp
  val yPx = (best.yFraction * fullH).roundToInt()
  val hDp = ((best.hFraction * fullH) / density).dp
  Box(
    modifier = Modifier
      .offset { IntOffset(xPx, yPx) }
      .size(width = wDp, height = hDp)
      .graphicsLayer {
        alpha = logoAlphaState.value * dipAlpha().coerceIn(0f, 1f)
        compositingStrategy = CompositingStrategy.ModulateAlpha
      },
    contentAlignment = innerAlignment,
  ) {
    val shadowBmp = clearLogoPair.shadowNormal
    val shadowPad = clearLogoPair.shadowNormalPadPx
    val shadowOffsetYPx = with(LocalDensity.current) { pxToDp(2f).toPx() }
    Canvas(modifier = Modifier.fillMaxSize()) {
      val natW = clearLogoPair.widthPx.toFloat().coerceAtLeast(1f)
      val natH = clearLogoPair.heightPx.toFloat().coerceAtLeast(1f)
      val fitScale = minOf(size.width / natW, size.height / natH)
      val drawnW = natW * fitScale
      val drawnH = natH * fitScale
      val drawnX = when (innerAlignment) {
        Alignment.BottomCenter, Alignment.TopCenter -> (size.width - drawnW) * 0.5f
        Alignment.BottomEnd, Alignment.TopEnd, Alignment.CenterEnd -> size.width - drawnW
        else -> 0f
      }
      val drawnY = when (innerAlignment) {
        Alignment.CenterStart, Alignment.CenterEnd -> (size.height - drawnH) * 0.5f
        Alignment.BottomStart, Alignment.BottomCenter, Alignment.BottomEnd -> size.height - drawnH
        else -> 0f
      }
      val padScreenPx = shadowPad * fitScale
      val shadowW = ((natW + 2f * shadowPad) * fitScale).roundToInt().coerceAtLeast(1)
      val shadowH = ((natH + 2f * shadowPad) * fitScale).roundToInt().coerceAtLeast(1)
      val shadowX = (drawnX - padScreenPx).roundToInt()
      val shadowY = (drawnY - padScreenPx + shadowOffsetYPx).roundToInt()
      drawImage(
        image = shadowBmp,
        dstOffset = IntOffset(shadowX, shadowY),
        dstSize = IntSize(shadowW, shadowH),
        filterQuality = FilterQuality.High,
      )
    }

    Image(
      bitmap = clearLogoPair.color,
      contentDescription = item.title,
      contentScale = ContentScale.Fit,
      alignment = innerAlignment,
      filterQuality = FilterQuality.High,
      modifier = Modifier.fillMaxSize(),
    )
  }
}

@Composable
private fun CinemaFallbackTitleBox(
  item: MediaItem,
  best: ZoneCandidate,
  innerAlignment: Alignment,
  fullW: Float,
  fullH: Float,
  density: Float,
  logoAlphaState: State<Float>,
  dipAlpha: () -> Float,
) {
  val uiLanguage = LocalUiLanguage.current
  val unitPx = with(LocalDensity.current) { pxToDp(1f).toPx() }.coerceAtLeast(0.5f)
  val maxTextBoxWPx = (fullW * 0.42f).roundToInt().coerceAtLeast(1)
  val maxTextBoxHPx = (fullH * 0.30f).roundToInt().coerceAtLeast(1)
  val titleText = uppercaseMediaTitle(item.title, item.titleLanguageTag, item.englishTitle, uiLanguage)
  val textAlign = when (innerAlignment) {
    Alignment.BottomCenter, Alignment.TopCenter -> TextAlign.Center
    Alignment.BottomEnd, Alignment.TopEnd, Alignment.CenterEnd -> TextAlign.End
    else -> TextAlign.Start
  }
  val textMeasurer = rememberTextMeasurer()
  val fitted = remember(titleText, maxTextBoxWPx, maxTextBoxHPx) {
    fitCinemaFallbackTitle(textMeasurer, titleText, maxTextBoxWPx, maxTextBoxHPx)
  }
  val (fittedSpec, textBoxSize) = fitted
  val (fittedFontPx, displayTitle, allowedLines) = fittedSpec
  val textBoxWPx = textBoxSize.width
  val textBoxHPx = textBoxSize.height
  val wDp = (textBoxWPx / density).dp
  val hDp = (textBoxHPx / density).dp
  val xPx = when {
    best.key.endsWith("c") -> ((best.xFraction + best.wFraction * 0.5f) * fullW - textBoxWPx * 0.5f).roundToInt()
    best.key.endsWith("r") -> ((best.xFraction + best.wFraction) * fullW - textBoxWPx).roundToInt()
    else -> (best.xFraction * fullW).roundToInt()
  }
  val yPx = when {
    best.key.startsWith("t") -> (best.yFraction * fullH).roundToInt()
    best.key.startsWith("m") -> ((best.yFraction + best.hFraction * 0.5f) * fullH - textBoxHPx * 0.5f).roundToInt()
    else -> ((best.yFraction + best.hFraction) * fullH - textBoxHPx).roundToInt()
  }

  Box(
    modifier = Modifier
      .offset { IntOffset(xPx, yPx) }
      .size(width = wDp, height = hDp)
      .graphicsLayer {
        alpha = logoAlphaState.value * dipAlpha().coerceIn(0f, 1f)
        compositingStrategy = CompositingStrategy.ModulateAlpha
      },
    contentAlignment = innerAlignment,
  ) {
    Text(
      text = displayTitle,
      style = FrameTypography.logoTxt(fittedFontPx).copy(
        textAlign = textAlign,
        shadow = Shadow(
          color = Color.Black.copy(alpha = 0.45f),
          offset = Offset(0f, 2f * unitPx),
          blurRadius = 14f * unitPx,
        ),
      ),
      color = FrameColors.Ink,
      maxLines = allowedLines,
      softWrap = true,
      overflow = TextOverflow.Ellipsis,
    )
  }
}

private fun fitCinemaFallbackTitle(
  textMeasurer: TextMeasurer,
  titleText: String,
  maxTextBoxWPx: Int,
  maxTextBoxHPx: Int,
): Pair<Triple<Float, String, Int>, IntSize> {
  fun measureIfFits(px: Float, text: String, maxAllowedLines: Int): IntSize? {
    val measured = textMeasurer.measure(
      text = text,
      style = FrameTypography.logoTxt(px),
      constraints = Constraints(maxWidth = maxTextBoxWPx),
      softWrap = true,
      maxLines = Int.MAX_VALUE,
      overflow = TextOverflow.Clip,
    )
    for (line in 0 until (measured.lineCount - 1)) {
      val endIdx = measured.getLineEnd(line, visibleEnd = true)
      if (endIdx in 1 until text.length &&
        !text[endIdx - 1].isWhitespace() &&
        !text[endIdx].isWhitespace()
      ) {
        return null
      }
    }
    val fits = measured.lineCount <= maxAllowedLines &&
      measured.size.width <= maxTextBoxWPx &&
      measured.size.height <= maxTextBoxHPx
    return if (fits) {
      IntSize(
        width = measured.size.width.coerceIn(1, maxTextBoxWPx),
        height = measured.size.height.coerceIn(1, maxTextBoxHPx),
      )
    } else {
      null
    }
  }

  var px = 58f
  while (px >= 40f) {
    val size = measureIfFits(px, titleText, 2)
    if (size != null) return Triple(px, titleText, 2) to size
    px -= 2f
  }
  val size3 = measureIfFits(40f, titleText, 3)
  if (size3 != null) return Triple(40f, titleText, 3) to size3

  val words = titleText.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
  var bestText: String? = null
  var bestSize: IntSize? = null
  var lo = 1
  var hi = words.size
  while (lo <= hi) {
    val mid = (lo + hi) ushr 1
    val candidate = words.take(mid).joinToString(" ") + "…"
    val size = measureIfFits(40f, candidate, 3)
    if (size != null) {
      bestText = candidate
      bestSize = size
      lo = mid + 1
    } else {
      hi = mid - 1
    }
  }
  return Triple(40f, bestText ?: titleText, 3) to (bestSize ?: IntSize(maxTextBoxWPx, maxTextBoxHPx))
}

@Composable
internal fun CinemaHudOverlay(
  cinemaMode: Boolean,
  frozen: Boolean = false,
  cinemaReady: Boolean,
  slate: CinemaSlateData?,
  driftOffset: DriftOffset = DriftOffset(0f, 0f),
  barFractionState: State<Float>? = null,
  dipAlpha: () -> Float = { 1f },
) {
  val reducedMotion = rememberReducedMotion()
  val c4AlphaState = animateFloatAsState(
    targetValue = if (cinemaMode && !frozen) 1f else 0f,
    animationSpec = tween(
      durationMillis = if (reducedMotion) 0 else if (cinemaMode) 900 else 400,
      delayMillis = if (cinemaMode && !reducedMotion) 1500 else 0,
      easing = FrameMotion.Ease,
    ),
    label = "cinemaHudCorners",
  )
  val txVisible = cinemaMode && cinemaReady
  val txAlphaState = animateFloatAsState(
    targetValue = if (txVisible) 1f else 0f,
    animationSpec = tween(
      durationMillis = if (reducedMotion) 0 else if (txVisible) 1400 else 400,
      delayMillis = if (txVisible && !reducedMotion) 1600 else 0,
      easing = FrameMotion.Ease,
    ),
    label = "cinemaHudText",
  )

  if (!cinemaMode && c4AlphaState.value <= 0.01f && txAlphaState.value <= 0.01f) return

  val cs = 0.78f
  val chudLeft = 960f * (1f - cs)
  val chudTop = 540f * (1f - cs)
  val chudW = 1920f * cs
  val chudH = 1080f * cs
  val insetPx = 12f
  val outerLeft = chudLeft - insetPx
  val outerTop = chudTop - insetPx
  val outerW = chudW + insetPx * 2f
  val outerH = chudH + insetPx * 2f
  val bottomBarTop = chudTop + chudH + 30f
  val topBarBottomFromScreenBottom = 1080f - (chudTop - 30f)
  val unitPx = with(LocalDensity.current) { pxToDp(1f).toPx() }.coerceAtLeast(0.5f)

  Box(
    modifier = Modifier
      .fillMaxSize()
      .graphicsLayer {
        val driftScale = barFractionState?.let { (it.value / 0.11f).coerceIn(0f, 1f) } ?: 1f
        translationX = driftOffset.xPx * unitPx * driftScale
        translationY = driftOffset.yPx * unitPx * driftScale
      },
  ) {
    if (c4AlphaState.value > 0.005f) {
      Canvas(
        modifier = Modifier
          .align(Alignment.TopStart)
          .padding(start = pxToDp(outerLeft), top = pxToDp(outerTop))
          .size(width = pxToDp(outerW), height = pxToDp(outerH))
          .graphicsLayer { alpha = c4AlphaState.value * dipAlpha().coerceIn(0f, 1f) },
      ) {
        val arm = 26f * unitPx
        val stroke = 2f * unitPx
        val half = stroke * 0.5f
        val w = size.width
        val h = size.height
        val c = FrameColors.Ink55
        drawLine(c, Offset(half, arm), Offset(half, half), strokeWidth = stroke)
        drawLine(c, Offset(half, half), Offset(arm, half), strokeWidth = stroke)
        drawLine(c, Offset(w - arm, half), Offset(w - half, half), strokeWidth = stroke)
        drawLine(c, Offset(w - half, half), Offset(w - half, arm), strokeWidth = stroke)
        drawLine(c, Offset(half, h - arm), Offset(half, h - half), strokeWidth = stroke)
        drawLine(c, Offset(half, h - half), Offset(arm, h - half), strokeWidth = stroke)
        drawLine(c, Offset(w - arm, h - half), Offset(w - half, h - half), strokeWidth = stroke)
        drawLine(c, Offset(w - half, h - half), Offset(w - half, h - arm), strokeWidth = stroke)
      }
    }

    Row(
      modifier = Modifier
        .align(Alignment.BottomStart)
        .padding(start = pxToDp(outerLeft), bottom = pxToDp(topBarBottomFromScreenBottom))
        .width(pxToDp(outerW)),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.Bottom,
    ) {
      val ttlText = slate?.titleAndYear.orEmpty()
      Text(
        text = ttlText,
        style = FrameTypography.cinemaHud,
        color = FrameColors.Ink55,
        maxLines = 1,
        modifier = Modifier.graphicsLayer { alpha = txAlphaState.value * dipAlpha().coerceIn(0f, 1f) },
      )
      val statusText = slate?.kindAndGenres.orEmpty()
      if (statusText.isNotEmpty()) {
        Text(
          text = statusText,
          style = FrameTypography.cinemaHud,
          color = FrameColors.Ink55,
          maxLines = 1,
          modifier = Modifier.graphicsLayer { alpha = txAlphaState.value * dipAlpha().coerceIn(0f, 1f) },
        )
      }
    }

    Row(
      modifier = Modifier
        .align(Alignment.TopStart)
        .padding(start = pxToDp(outerLeft), top = pxToDp(bottomBarTop))
        .width(pxToDp(outerW)),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.Top,
    ) {
      Text(
        text = slate?.providerName.orEmpty(),
        style = FrameTypography.cinemaHud,
        color = FrameColors.Ink55,
        maxLines = 1,
        modifier = Modifier.graphicsLayer { alpha = txAlphaState.value * dipAlpha().coerceIn(0f, 1f) },
      )
      Text(
        text = slate?.reasonText.orEmpty(),
        style = FrameTypography.cinemaHud,
        color = FrameColors.Ink55,
        maxLines = 1,
        modifier = Modifier.graphicsLayer { alpha = txAlphaState.value * dipAlpha().coerceIn(0f, 1f) },
      )
    }
  }
}

@Composable
internal fun CinemaBarsOverlay(
  fractionState: State<Float>,
  driftOffset: DriftOffset = DriftOffset(0f, 0f),
  dipAlpha: () -> Float = { 1f },
) {
  val unitPx = with(LocalDensity.current) { pxToDp(1f).toPx() }.coerceAtLeast(0.5f)
  Canvas(modifier = Modifier.fillMaxSize()) {
    val f = fractionState.value
    if (f <= 0.001f) return@Canvas
    val barAlpha = dipAlpha().coerceIn(0f, 1f)
    if (barAlpha <= 0.001f) return@Canvas
    val driftScale = (f / 0.11f).coerceIn(0f, 1f)
    val dx = driftOffset.xPx * unitPx * driftScale
    val dy = driftOffset.yPx * unitPx * driftScale
    val barH = size.height * f
    val barW = size.width * f
    val topH = (barH + dy).coerceAtLeast(0f)
    val bottomH = (barH - dy).coerceAtLeast(0f)
    val leftW = (barW + dx).coerceAtLeast(0f)
    val rightW = (barW - dx).coerceAtLeast(0f)
    val c = Color.Black.copy(alpha = barAlpha)
    drawRect(c, topLeft = Offset.Zero, size = Size(size.width, topH))
    drawRect(c, topLeft = Offset(0f, size.height - bottomH), size = Size(size.width, bottomH))
    drawRect(c, topLeft = Offset.Zero, size = Size(leftW, size.height))
    drawRect(c, topLeft = Offset(size.width - rightW, 0f), size = Size(rightW, size.height))
  }
}

@Composable
internal fun EmptyFrameOverlay(
  isAppVariant: Boolean,
  app: AppEntry?,
  logoProfile: LogoProfile?,
  dockOpen: Boolean,
  systemBandOpen: Boolean,
  bToNormalState: State<Float>,
  isTransitioningToNormal: Boolean,
  cornerReplayKey: Any?,
  modifier: Modifier = Modifier,
) {
  val reducedMotion = rememberReducedMotion()
  val dockShiftState = animateFloatAsState(
    targetValue = if (dockOpen) 1f else 0f,
    animationSpec = tween(
      durationMillis = if (reducedMotion) 0 else FrameMotion.DOCK_OPEN_MS,
      easing = FrameMotion.Ease,
    ),
    label = "emptyFrameDockShift",
  )

  Box(
    modifier = modifier.fillMaxSize(),
    contentAlignment = Alignment.TopCenter,
  ) {
    Column(
      horizontalAlignment = Alignment.CenterHorizontally,
      modifier = Modifier
        .padding(top = pxToDp(0.44f * 1080f - 315f * 0.5f))
        .graphicsLayer {
          translationY = -pxToDp(0.04f * 1080f).toPx() * dockShiftState.value
        },
    ) {
      Box(
        modifier = Modifier
          .size(width = pxToDp(560f), height = pxToDp(315f))
          .graphicsLayer {
            if (isTransitioningToNormal) {
              val t = bToNormalState.value.coerceIn(0f, 1f)
              alpha = 1f - ((t - 0.72f) / 0.28f).coerceIn(0f, 1f)
            }
          },
        contentAlignment = Alignment.Center,
      ) {
        FrameCorners(
          visible = true,
          cornerLength = pxToDp(26f),
          strokeWidth = pxToDp(2f),
          entryOffset = pxToDp(12f),
          outsetHorizontal = 0.dp,
          outsetVertical = 0.dp,
          color = FrameColors.Ink55,
          replayKey = cornerReplayKey,
          modifier = Modifier.fillMaxSize(),
        )

        if (isAppVariant && app != null && !isTransitioningToNormal) {
          if (logoProfile != null) {
            val logoSize = logoProfile.weightedSizeDp(
              scale = 1.6f,
              maxWidthPx = 440f,
              maxHeightPx = 210f,
            )
            Image(
              bitmap = logoProfile.colorBitmap,
              contentDescription = app.name,
              contentScale = ContentScale.Fit,
              filterQuality = FilterQuality.High,
              modifier = Modifier
                .size(logoSize)
                .offset(y = logoProfile.opticalOffsetYDp(logoSize.height)),
            )
          } else if (LogoSlotRules.drawsName(LogoSlotRules.resolve(null, app.id in LocalLogoNoneIds.current))) {
            Text(
              text = app.name,
              style = FrameTypography.emptyAppName,
              color = FrameColors.Ink,
              maxLines = 2,
              overflow = TextOverflow.Ellipsis,
              textAlign = TextAlign.Center,
              modifier = Modifier.padding(horizontal = pxToDp(24f)),
            )
          }
        }
      }

      Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.graphicsLayer {
          if (isTransitioningToNormal) {
            val t = bToNormalState.value.coerceIn(0f, 1f)
            alpha = (1f - t * 4f).coerceIn(0f, 1f)
          }
        },
      ) {
        if (isAppVariant && app != null) {
          Spacer(modifier = Modifier.height(pxToDp(40f)))
          Text(
            text = stringResource(R.string.empty_app_not_sharing, app.name),
            style = FrameTypography.emptyBody,
            color = FrameColors.Ink60,
            textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(max = pxToDp(760f)),
          )
          Spacer(modifier = Modifier.height(pxToDp(32f)))
          ActionButton(
            icon = FrameIcons.Open,
            label = stringResource(R.string.action_open_app),
            focused = true,
            showCorners = !systemBandOpen && !isTransitioningToNormal,
            cornerReplayKey = cornerReplayKey,
          )
        } else {
          Spacer(modifier = Modifier.height(pxToDp(48f)))
          Text(
            text = stringResource(R.string.empty_offline_heading),
            style = FrameTypography.emptyHeading,
            color = FrameColors.Ink,
            textAlign = TextAlign.Center,
          )
          Spacer(modifier = Modifier.height(pxToDp(14f)))
          Text(
            text = stringResource(R.string.empty_offline_body),
            style = FrameTypography.emptyBody,
            color = FrameColors.Ink60,
            textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(max = pxToDp(760f)),
          )
          Spacer(modifier = Modifier.height(pxToDp(40f)))
          ActionButton(
            icon = null,
            label = stringResource(R.string.action_network_settings),
            focused = true,
            showCorners = !dockOpen && !systemBandOpen && !isTransitioningToNormal,
            cornerReplayKey = cornerReplayKey,
          )
        }
      }
    }
  }
}

@Composable
internal fun OwnImageFrameView(
  assets: OwnImageAssets,
  dipAlpha: () -> Float,
  grayscaleLocked: Boolean,
  dimAlpha: Float,
  cornersVisible: Boolean,
  cornerReplayKey: Any?,
  cinemaProgress: State<Float>,
  layerAlpha: State<Float>,
  cinemaMode: Boolean,
  zoomPivot: Pair<Float, Float>,
  modifier: Modifier = Modifier,
) {
  val reducedMotion = rememberReducedMotion()
  val natW = assets.color.width.toFloat().coerceAtLeast(1f)
  val natH = assets.color.height.toFloat().coerceAtLeast(1f)
  val homeRect = remember(natW, natH) { OwnImageCinemaRules.homeRect(natW, natH) }
  val cinemaRect = remember { OwnImageCinemaRules.cinemaRect() }
  val showCorners by remember { derivedStateOf { cinemaProgress.value < 0.999f } }

  val colorAlpha = remember { Animatable(if (grayscaleLocked) 0f else 1f) }
  var wasLocked by remember { mutableStateOf(grayscaleLocked) }
  LaunchedEffect(grayscaleLocked, reducedMotion) {
    if (grayscaleLocked) {
      wasLocked = true
      if (reducedMotion || colorAlpha.value <= 0.001f) {
        colorAlpha.snapTo(0f)
      } else {
        colorAlpha.animateTo(
          targetValue = 0f,
          animationSpec = tween(durationMillis = FrameMotion.DEVELOP_MS, easing = FrameMotion.Develop),
        )
      }
    } else if (wasLocked) {
      wasLocked = false
      if (reducedMotion) {
        colorAlpha.snapTo(1f)
      } else {
        colorAlpha.animateTo(
          targetValue = 1f,
          animationSpec = tween(durationMillis = FrameMotion.DEVELOP_MS, easing = FrameMotion.Develop),
        )
      }
    } else {
      colorAlpha.snapTo(1f)
    }
  }

  val zoomProgress = remember { Animatable(0f) }
  var lastCinemaKey by remember { mutableStateOf<String?>(null) }
  LaunchedEffect(cinemaMode, assets.key, reducedMotion) {
    if (!cinemaMode) {
      lastCinemaKey = null
      if (zoomProgress.value > 0f) {
        if (reducedMotion) {
          zoomProgress.snapTo(0f)
        } else {
          zoomProgress.animateTo(0f, tween(durationMillis = FrameMotion.CINEMA_MS, easing = FrameMotion.Slow))
        }
      }
      return@LaunchedEffect
    }
    val previous = lastCinemaKey
    lastCinemaKey = assets.key
    val frameAlreadyShown = previous == null
    if (!frameAlreadyShown && previous == assets.key) return@LaunchedEffect
    if (!frameAlreadyShown) {
      zoomProgress.snapTo(0f)
      if (reducedMotion) colorAlpha.snapTo(1f) else colorAlpha.snapTo(0f)
    }
    if (reducedMotion) {
      zoomProgress.snapTo(0f)
      return@LaunchedEffect
    }
    coroutineScope {
      if (!frameAlreadyShown) {
        launch {
          colorAlpha.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = OwnImageCinemaRules.CINEMA_DEVELOP_MS, easing = FrameMotion.Develop),
          )
        }
      }
      zoomProgress.animateTo(
        targetValue = 1f,
        animationSpec = tween(
          durationMillis = OwnImageCinemaRules.zoomDurationMs(frameAlreadyShown),
          easing = LinearEasing,
        ),
      )
    }
  }

  val containerAlphaState = animateFloatAsState(
    targetValue = (1f - dimAlpha * 0.65f).coerceIn(0.3f, 1f),
    animationSpec = tween(durationMillis = if (reducedMotion) 0 else 420, easing = FrameMotion.Ease),
    label = "ownImageDimAlpha",
  )

  Box(modifier = modifier.fillMaxSize()) {
    Box(
      modifier = Modifier
        .layout { measurable, constraints ->
          val k = constraints.maxWidth / OwnImageCinemaRules.DESIGN_W
          val r = OwnImageCinemaRules.lerp(homeRect, cinemaRect, cinemaProgress.value)
          val w = (r.width * k).roundToInt().coerceAtLeast(1)
          val h = (r.height * k).roundToInt().coerceAtLeast(1)
          val placeable = measurable.measure(Constraints.fixed(w, h))
          layout(constraints.maxWidth, constraints.maxHeight) {
            placeable.place((r.left * k).roundToInt(), (r.top * k).roundToInt())
          }
        }
        .graphicsLayer {
          alpha = containerAlphaState.value * layerAlpha.value * dipAlpha()
          compositingStrategy = CompositingStrategy.ModulateAlpha
        },
    ) {
      Box(
        modifier = Modifier
          .matchParentSize()
          .clipToBounds()
          .background(FrameColors.Bg)
          .graphicsLayer {
            val z = OwnImageCinemaRules.zoomScale(OwnImageCinemaRules.CINEMA_ZOOM_FROM, zoomProgress.value)
            scaleX = z
            scaleY = z
            transformOrigin = TransformOrigin(zoomPivot.first, zoomPivot.second)
          },
      ) {
        val grayBmp = assets.grayscale
        Image(
          bitmap = grayBmp ?: assets.color,
          contentDescription = null,
          contentScale = ContentScale.Crop,
          filterQuality = FilterQuality.High,
          colorFilter = if (grayBmp != null) FrameColors.GrayInkTint else null,
          modifier = Modifier.fillMaxSize(),
        )
        Image(
          bitmap = assets.color,
          contentDescription = null,
          contentScale = ContentScale.Crop,
          filterQuality = FilterQuality.High,
          modifier = Modifier
            .fillMaxSize()
            .graphicsLayer {
              alpha = colorAlpha.value
              compositingStrategy = CompositingStrategy.ModulateAlpha
            },
        )
      }
      FrameCorners(
        visible = cornersVisible && showCorners,
        cornerLength = pxToDp(26f),
        strokeWidth = pxToDp(2f),
        entryOffset = pxToDp(10f),
        outsetHorizontal = pxToDp(12f),
        outsetVertical = pxToDp(12f),
        color = FrameColors.Ink55,
        replayKey = cornerReplayKey,
        modifier = Modifier.matchParentSize(),
      )
    }
  }
}
