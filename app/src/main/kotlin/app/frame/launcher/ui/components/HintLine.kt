package app.frame.launcher.ui.components

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.unit.Density
import androidx.tv.material3.Text
import app.frame.launcher.domain.rules.uppercaseUiText
import app.frame.launcher.ui.theme.FrameColors
import app.frame.launcher.ui.theme.FrameTypography
import app.frame.launcher.ui.theme.pxToDp
import kotlin.math.max

/**
 * §12 / §8.15 Hint pattern: `KEY action`, with multiple hints separated by ` · `.
 * Key ink 75%, action ink 45%, separator ink 30%; gap between key and action is 0.6 em.
 */
@Composable
fun HintLine(
  items: List<Pair<String, String>>,
  modifier: Modifier = Modifier,
  style: TextStyle = FrameTypography.monoHint,
  keyStyle: TextStyle = style,
  boxedKey: Boolean = false,
  keyColor: Color = FrameColors.Ink75,
  actionColor: Color = FrameColors.Ink45,
  separatorColor: Color = FrameColors.Ink30,
  keyBoxBorderColor: Color = FrameColors.Ink45,
) {
  if (items.isEmpty()) return
  val density = LocalDensity.current
  val keyActionGapDp = with(density) { (style.fontSize.toPx() * 0.6f).toDp() }

  Row(
    modifier = modifier,
    verticalAlignment = Alignment.CenterVertically,
  ) {
    items.forEachIndexed { index, (key, action) ->
      if (index > 0) {
        Text(
          text = " · ",
          style = style,
          color = separatorColor,
          maxLines = 1,
          softWrap = false,
        )
      }
      if (boxedKey) {
        KeyBox(
          label = key,
          style = keyStyle,
          textColor = keyColor,
          borderColor = keyBoxBorderColor,
        )
      } else {
        Text(
          text = uppercaseUiText(key),
          style = keyStyle,
          color = keyColor,
          maxLines = 1,
          softWrap = false,
        )
      }
      if (action.isNotBlank()) {
        Spacer(modifier = Modifier.width(keyActionGapDp))
        Text(
          text = uppercaseUiText(action),
          style = style,
          color = actionColor,
          maxLines = 1,
          softWrap = false,
        )
      }
    }
  }
}

/**
 * §8.15 Screen hint: bottom left at the safe area (120 px), 54 px from the bottom.
 */
@Composable
fun BoxScope.ScreenHint(
  items: List<Pair<String, String>>,
  modifier: Modifier = Modifier,
) {
  HintLine(
    items = items,
    style = FrameTypography.monoHint,
    modifier = modifier
      .align(Alignment.BottomStart)
      .padding(start = pxToDp(120f), bottom = pxToDp(54f)),
  )
}

/**
 * §8.15 Element hint (e.g. dock): centered under its element, 54 px from the bottom.
 */
@Composable
fun BoxScope.ElementHint(
  items: List<Pair<String, String>>,
  modifier: Modifier = Modifier,
) {
  HintLine(
    items = items,
    style = FrameTypography.monoHint,
    modifier = modifier
      .align(Alignment.BottomCenter)
      .padding(bottom = pxToDp(54f)),
  )
}

class MeasuredHintCanvasItem(
  val keyLayout: TextLayoutResult,
  val actionLayout: TextLayoutResult?,
)

class MeasuredHintCanvas(
  val items: List<MeasuredHintCanvasItem>,
  val sepLayout: TextLayoutResult,
  val keyActionGapPx: Float,
  val totalWidthPx: Float,
  val maxHeightPx: Float,
)

fun measureHintCanvas(
  items: List<Pair<String, String>>,
  style: TextStyle,
  textMeasurer: TextMeasurer,
  density: Density,
  uiLanguageTag: String = "en",
): MeasuredHintCanvas {
  val gapPx = with(density) { style.fontSize.toPx() * 0.6f }
  val sepLayout = textMeasurer.measure(
    text = AnnotatedString(" · "),
    style = style,
    maxLines = 1,
  )
  val measuredItems = items.map { (key, action) ->
    val keyLayout = textMeasurer.measure(
      text = AnnotatedString(uppercaseUiText(key, uiLanguageTag)),
      style = style,
      maxLines = 1,
    )
    val actionLayout = if (action.isNotBlank()) {
      textMeasurer.measure(
        text = AnnotatedString(uppercaseUiText(action, uiLanguageTag)),
        style = style,
        maxLines = 1,
      )
    } else {
      null
    }
    MeasuredHintCanvasItem(keyLayout = keyLayout, actionLayout = actionLayout)
  }
  var totalW = 0f
  var maxH = 0f
  measuredItems.forEachIndexed { idx, entry ->
    if (idx > 0) {
      totalW += sepLayout.size.width
      maxH = max(maxH, sepLayout.size.height.toFloat())
    }
    totalW += entry.keyLayout.size.width
    maxH = max(maxH, entry.keyLayout.size.height.toFloat())
    entry.actionLayout?.let { act ->
      totalW += gapPx + act.size.width
      maxH = max(maxH, act.size.height.toFloat())
    }
  }
  return MeasuredHintCanvas(
    items = measuredItems,
    sepLayout = sepLayout,
    keyActionGapPx = gapPx,
    totalWidthPx = totalW,
    maxHeightPx = maxH,
  )
}

fun DrawScope.drawHintCanvas(
  measured: MeasuredHintCanvas,
  topLeft: Offset,
  alpha: Float = 1f,
  keyColor: Color = FrameColors.Ink75,
  actionColor: Color = FrameColors.Ink45,
  separatorColor: Color = FrameColors.Ink30,
) {
  val a = alpha.coerceIn(0f, 1f)
  if (a <= 0.001f) return
  var cursorX = topLeft.x
  val kCol = keyColor.copy(alpha = keyColor.alpha * a)
  val aCol = actionColor.copy(alpha = actionColor.alpha * a)
  val sCol = separatorColor.copy(alpha = separatorColor.alpha * a)
  measured.items.forEachIndexed { idx, entry ->
    if (idx > 0) {
      val sepY = topLeft.y + (measured.maxHeightPx - measured.sepLayout.size.height) * 0.5f
      drawText(textLayoutResult = measured.sepLayout, color = sCol, topLeft = Offset(cursorX, sepY))
      cursorX += measured.sepLayout.size.width
    }
    val keyY = topLeft.y + (measured.maxHeightPx - entry.keyLayout.size.height) * 0.5f
    drawText(textLayoutResult = entry.keyLayout, color = kCol, topLeft = Offset(cursorX, keyY))
    cursorX += entry.keyLayout.size.width
    entry.actionLayout?.let { act ->
      cursorX += measured.keyActionGapPx
      val actY = topLeft.y + (measured.maxHeightPx - act.size.height) * 0.5f
      drawText(textLayoutResult = act, color = aCol, topLeft = Offset(cursorX, actY))
      cursorX += act.size.width
    }
  }
}
