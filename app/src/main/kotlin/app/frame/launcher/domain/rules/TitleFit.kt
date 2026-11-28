package app.frame.launcher.domain.rules

import androidx.compose.ui.unit.TextUnit
import app.frame.launcher.ui.theme.pxToSp
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * §9.5 Fallback title size (when no clearlogo exists): `clamp(1500 / charCount, 46 px, 92 px)` (23–46 sp).
 */
fun titleFitPx(title: String): Float {
  val len = max(1, title.length)
  return (1500f / len).coerceIn(46f, 92f).roundToInt().toFloat()
}

fun titleFitSp(title: String): TextUnit = pxToSp(titleFitPx(title))
