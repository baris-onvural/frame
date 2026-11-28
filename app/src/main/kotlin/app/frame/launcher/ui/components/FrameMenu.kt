package app.frame.launcher.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.tv.material3.Text
import app.frame.launcher.domain.rules.LocalUiLanguage
import app.frame.launcher.domain.rules.uppercaseUiText
import app.frame.launcher.ui.theme.FrameColors
import app.frame.launcher.ui.theme.FrameMotion
import app.frame.launcher.ui.theme.FrameTypography
import app.frame.launcher.ui.theme.pxToDp
import app.frame.launcher.ui.theme.rememberReducedMotion
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

const val MENU_MIN_WIDTH_PX = 320f
const val MENU_MAX_WIDTH_PX = 1680f
private const val MENU_ROW_CHROME_PX = 78f // 14 + 14 outer margin + 16 start + 34 end

enum class MenuPreferredSide {
  ABOVE,
  BELOW,
}

data class MenuAnchorRect(
  val leftPx: Float,
  val topPx: Float,
  val rightPx: Float,
  val bottomPx: Float,
) {
  val centerXPx: Float get() = (leftPx + rightPx) * 0.5f
}

data class MenuPlacement(
  val leftPx: Float,
  val topPx: Float,
  val flipped: Boolean,
)

data class FrameMenuModel(
  val header: String,
  val options: List<String>,
  val selectedIndex: Int,
  val anchor: MenuAnchorRect,
  val preferredSide: MenuPreferredSide,
  val centerHorizontally: Boolean = false,
  val gapPx: Float = 22f,
  val safeLeftPx: Float = 60f,
  val safeRightPx: Float = 1860f,
  val safeTopPx: Float = 54f,
  val safeBottomPx: Float = 1026f,
)

fun computeMenuWidthPx(
  optionTextWidthsPx: List<Float>,
  minWidthPx: Float = MENU_MIN_WIDTH_PX,
  horizontalChromePx: Float = MENU_ROW_CHROME_PX,
  maxWidthPx: Float = MENU_MAX_WIDTH_PX,
): Float {
  val widest = optionTextWidthsPx.maxOrNull() ?: 0f
  return max(minWidthPx, ceil(widest + horizontalChromePx)).coerceAtMost(maxWidthPx)
}

fun measureMenuWidthPx(
  options: List<String>,
  textMeasurer: TextMeasurer,
  densityScale: Float,
  uiLanguageTag: String,
): Float {
  val widthsPx = options.map { opt ->
    val result = textMeasurer.measure(
      text = AnnotatedString(uppercaseUiText(opt, uiLanguageTag)),
      style = FrameTypography.menuRow,
      constraints = Constraints(),
      maxLines = 1,
    )
    (result.size.width / densityScale) * 2f
  }
  return computeMenuWidthPx(widthsPx)
}

fun computeMenuPlacement(
  anchor: MenuAnchorRect,
  menuWidthPx: Float,
  menuHeightPx: Float,
  preferredSide: MenuPreferredSide,
  centerHorizontally: Boolean,
  gapPx: Float = 22f,
  safeLeftPx: Float = 60f,
  safeRightPx: Float = 1860f,
  safeTopPx: Float = 54f,
  safeBottomPx: Float = 1026f,
): MenuPlacement {
  val rawLeft = if (centerHorizontally) {
    anchor.centerXPx - menuWidthPx * 0.5f
  } else {
    anchor.leftPx - 14f
  }
  val maxLeft = (safeRightPx - menuWidthPx).coerceAtLeast(safeLeftPx)
  val leftPx = rawLeft.coerceIn(safeLeftPx, maxLeft)

  return when (preferredSide) {
    MenuPreferredSide.BELOW -> {
      val belowTop = anchor.bottomPx + gapPx
      if (belowTop + menuHeightPx <= safeBottomPx) {
        MenuPlacement(leftPx = leftPx, topPx = belowTop, flipped = false)
      } else {
        val aboveTop = (anchor.topPx - gapPx - menuHeightPx).coerceAtLeast(safeTopPx)
        MenuPlacement(leftPx = leftPx, topPx = aboveTop, flipped = true)
      }
    }
    MenuPreferredSide.ABOVE -> {
      val aboveTop = anchor.topPx - gapPx - menuHeightPx
      if (aboveTop >= safeTopPx) {
        MenuPlacement(leftPx = leftPx, topPx = aboveTop, flipped = false)
      } else {
        val maxTop = (safeBottomPx - menuHeightPx).coerceAtLeast(safeTopPx)
        val belowTop = (anchor.bottomPx + gapPx).coerceAtMost(maxTop)
        MenuPlacement(leftPx = leftPx, topPx = belowTop, flipped = true)
      }
    }
  }
}

/**
 * §8.15 FrameMenu:
 * - `#000` band surface; header Plex Mono 12 px .2 em ink 40%; option Instrument Sans 18 px .16 em,
 *   ink 45% / focused 100% + Corners S.
 * - Width = longest option, min 320 px (measured).
 * - Opens toward preferred side and flips using measured menu height when it does not fit safe area.
 * - Open: fade 250 ms + rise 10 px over 400 ms; close: fade 250 ms.
 */
@Composable
fun FrameMenu(
  model: FrameMenuModel?,
  bumpOffsetYPx: Float = 0f,
  modifier: Modifier = Modifier,
) {
  val reducedMotion = rememberReducedMotion()
  val density = LocalDensity.current
  val uiLanguage = LocalUiLanguage.current
  val textMeasurer = rememberTextMeasurer()
  val unitPx = with(density) { pxToDp(1f).toPx() }.coerceAtLeast(0.5f)

  var renderedModel by remember { mutableStateOf(model) }
  if (model != null) {
    renderedModel = model
  }
  var mounted by remember { mutableStateOf(model != null) }
  val alphaAnim = remember { Animatable(if (model != null) 1f else 0f) }
  val slideYPxAnim = remember { Animatable(if (model != null) 0f else 10f) }

  val isOpen = model != null
  LaunchedEffect(isOpen, reducedMotion) {
    if (isOpen) {
      mounted = true
      if (reducedMotion) {
        alphaAnim.snapTo(1f)
        slideYPxAnim.snapTo(0f)
      } else {
        if (alphaAnim.value < 0.01f) {
          slideYPxAnim.snapTo(10f)
        }
        coroutineScope {
          launch {
            alphaAnim.animateTo(1f, tween(FrameMotion.MENU_FADE_MS, easing = FrameMotion.Ease))
          }
          launch {
            slideYPxAnim.animateTo(0f, tween(FrameMotion.MENU_SLIDE_MS, easing = FrameMotion.Ease))
          }
        }
      }
    } else if (mounted) {
      if (reducedMotion) {
        alphaAnim.snapTo(0f)
      } else {
        alphaAnim.animateTo(0f, tween(FrameMotion.MENU_FADE_MS, easing = FrameMotion.Ease))
      }
      mounted = false
      renderedModel = null
    }
  }

  val active = renderedModel
  if (!mounted || active == null) return

  val menuWidthDesignPx = remember(active.options, uiLanguage, density.density) {
    measureMenuWidthPx(
      options = active.options,
      textMeasurer = textMeasurer,
      densityScale = density.density,
      uiLanguageTag = uiLanguage,
    )
  }

  Layout(
    modifier = modifier.fillMaxSize(),
    content = {
      Column(
        modifier = Modifier
          .width(pxToDp(menuWidthDesignPx))
          .graphicsLayer {
            alpha = alphaAnim.value
            translationY = slideYPxAnim.value * unitPx + bumpOffsetYPx
            compositingStrategy = CompositingStrategy.ModulateAlpha
          }
          .background(FrameColors.Band)
          .padding(top = pxToDp(16f), bottom = pxToDp(12f)),
      ) {
        Text(
          text = active.header,
          style = FrameTypography.monoLabel,
          color = FrameColors.Ink40,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier.padding(
            start = pxToDp(30f),
            end = pxToDp(30f),
            top = pxToDp(4f),
            bottom = pxToDp(12f),
          ),
        )
        active.options.forEachIndexed { idx, label ->
          val focused = idx == active.selectedIndex
          Box(
            modifier = Modifier
              .fillMaxWidth()
              .padding(horizontal = pxToDp(14f)),
          ) {
            Corners(
              visible = focused,
              size = CornerSize.S,
              delayMs = 0,
              modifier = Modifier.matchParentSize(),
            )
            Text(
              text = uppercaseUiText(label),
              style = FrameTypography.menuRow,
              color = if (focused) FrameColors.Ink100 else FrameColors.Ink45,
              maxLines = 1,
              softWrap = false,
              modifier = Modifier.padding(
                start = pxToDp(16f),
                end = pxToDp(34f),
                top = pxToDp(15f),
                bottom = pxToDp(15f),
              ),
            )
          }
        }
      }
    },
  ) { measurables, constraints ->
    val placeable = measurables.first().measure(
      constraints.copy(minWidth = 0, minHeight = 0),
    )
    val measuredHeightDesignPx = placeable.height / unitPx
    val placement = computeMenuPlacement(
      anchor = active.anchor,
      menuWidthPx = menuWidthDesignPx,
      menuHeightPx = measuredHeightDesignPx,
      preferredSide = active.preferredSide,
      centerHorizontally = active.centerHorizontally,
      gapPx = active.gapPx,
      safeLeftPx = active.safeLeftPx,
      safeRightPx = active.safeRightPx,
      safeTopPx = active.safeTopPx,
      safeBottomPx = active.safeBottomPx,
    )
    layout(constraints.maxWidth, constraints.maxHeight) {
      placeable.placeRelative(
        x = (placement.leftPx * unitPx).roundToInt(),
        y = (placement.topPx * unitPx).roundToInt(),
      )
    }
  }
}
