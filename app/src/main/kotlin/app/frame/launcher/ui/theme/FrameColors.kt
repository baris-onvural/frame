package app.frame.launcher.ui.theme

import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter

/**
 * §2 Color palette — single ink tone and opacity steps.
 */
object FrameColors {
  val Bg = Color(0xFF050505)
  val Band = Color(0xFF000000)
  val Ink = Color(0xFFF5F2EC)
  val GrayInkTint: ColorFilter = ColorFilter.tint(Ink, BlendMode.SrcIn)

  // §8.15 Canonical ink scale (100 / 75 / 60 / 45 / 30, disabled 35)
  val Ink100 = Ink
  val Ink86 = Ink.copy(alpha = 0.86f)
  val Ink85 = Ink.copy(alpha = 0.85f)
  val Ink75 = Ink.copy(alpha = 0.75f)
  val Ink72 = Ink.copy(alpha = 0.72f)
  val Ink60 = Ink.copy(alpha = 0.60f)
  val Ink55 = Ink.copy(alpha = 0.55f)
  val Ink45 = Ink.copy(alpha = 0.45f)
  val Ink42 = Ink.copy(alpha = 0.42f)
  val Ink40 = Ink.copy(alpha = 0.40f)
  val Ink35 = Ink.copy(alpha = 0.35f)
  val InkDisabled = Ink35
  val Ink32 = Ink.copy(alpha = 0.32f)
  val Ink30 = Ink.copy(alpha = 0.30f)
  val Ink28 = Ink.copy(alpha = 0.28f)
  val Ink20 = Ink.copy(alpha = 0.20f)
  val Ink18 = Ink.copy(alpha = 0.18f)
  val Ink16 = Ink.copy(alpha = 0.16f)
  val Ink11 = Ink.copy(alpha = 0.11f)
  val Ink08 = Ink.copy(alpha = 0.08f)
  val Ink07 = Ink.copy(alpha = 0.07f)

  val NoticePlate = Color.Black.copy(alpha = 0.85f)
  const val MENU_OWNER_DIM_ALPHA = 0.55f

  val ProgressTrack = Ink16
  val ProgressFill = Ink
}
