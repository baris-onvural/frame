package app.frame.launcher.ui.theme

import android.content.ContentResolver
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext

/**
 * §5 Motion curves and durations (matching DESIGN_SYSTEM.md §5.1–§5.2 and reference/index.html).
 */
object FrameMotion {
  val Ease: Easing = CubicBezierEasing(0.2f, 0.8f, 0.2f, 1.0f)
  val Slow: Easing = CubicBezierEasing(0.65f, 0.0f, 0.35f, 1.0f)
  val Spring: Easing = CubicBezierEasing(0.34f, 1.45f, 0.5f, 1.0f)
  val Dock: Easing = CubicBezierEasing(0.22f, 1.2f, 0.36f, 1.0f)
  val Develop: Easing = CubicBezierEasing(0.4f, 0.0f, 0.2f, 1.0f)
  val DipOut: Easing = CubicBezierEasing(0.4f, 0.0f, 1.0f, 1.0f)
  val DipIn: Easing = CubicBezierEasing(0.0f, 0.0f, 0.2f, 1.0f)
  val Bump: Easing = CubicBezierEasing(0.3f, 0.7f, 0.4f, 1.0f)

  const val INFO_SWAP_OUT_MS = 200
  const val MORPH_OUT_MS = 260
  const val MORPH_IN_MS = 520
  const val DIP_CINEMA_OUT_MS = 450
  const val DIP_CINEMA_HOLD_MS = 150
  const val DIP_CINEMA_IN_MS = 700
  const val DIP_MANUAL_OUT_MS = 160
  const val DIP_MANUAL_HOLD_MS = 0
  const val DIP_MANUAL_IN_MS = 320
  const val DEVELOP_MS = 2400
  const val DEVELOP_FOCUS_MS = 450
  const val CINEMA_DEVELOP_MS = 3450
  const val LOGO_WAIT_INITIAL_MS = 1500L
  const val LOGO_WAIT_SWAP_MS = 400L
  const val KEN_BURNS_MS = 30_000
  const val CINEMA_ZOOM_MS = 11_300
  const val DOCK_OPEN_MS = 750
  const val DOCK_FOCUS_MS = 650
  const val RAIL_SLIDE_MS = 550
  const val CORNERS_L_MS = 750
  const val CORNERS_M_MS = 550
  const val CORNERS_S_MS = 500
  const val CORNERS_BUTTON_MS = CORNERS_L_MS
  const val CORNERS_SYSTEM_MS = CORNERS_M_MS
  const val CORNERS_MENU_MS = CORNERS_S_MS
  const val OVERLAY_IN_MS = 500
  const val OVERLAY_OUT_MS = 350
  const val REEL_FADE_TO_BLACK_MS = 400
  const val HOME_RISE_MS = 900
  const val PROVIDER_DELAY_MS = 700
  const val PROVIDER_STAGGER_MS = 150
  const val PROVIDER_IN_MS = 900
  const val TRAILER_DELAY_MS = 1100
  const val TRAILER_IN_MS = 900
  const val SYSTEM_BAND_MS = 800
  const val SYSTEM_CONTENT_DELAY_MS = 350
  const val SYSTEM_CONTENT_IN_MS = 600
  const val MENU_FADE_MS = 250
  const val MENU_SLIDE_MS = 400
  const val LONG_PRESS_MS = 650L
  const val HOLD_EMPTY_MS = 250
  const val NOTICE_FADE_MS = 300
  const val NOTICE_RISE_MS = 400
  const val NOTICE_INFO_MS = 2400L
  const val NOTICE_UNDO_MS = 5000L
  const val CINEMA_MS = 1800
  const val CINEMA_RETURN_UI_DELAY_MS = 1750L
  const val IDLE_CINEMA_MS = 30_000L
  const val IDLE_PANEL_CINEMA_MS = 60_000L
  const val CINEMA_ADVANCE_MS = 10_000L
  const val SCREENSAVER_REST_AFTER_MS = 60L * 60L * 1000L
  const val SCREENSAVER_REST_FADE_MS = 3_000
  const val GRAIN_STEP_MS = 200L
}

private fun isAnimatorScaleZero(resolver: ContentResolver): Boolean {
  return Settings.Global.getFloat(
    resolver,
    Settings.Global.ANIMATOR_DURATION_SCALE,
    1.0f,
  ) == 0.0f
}

/**
 * Observes the system "Remove animations / animator scale = 0" (`prefers-reduced-motion`) setting.
 */
@Composable
fun rememberReducedMotion(): Boolean {
  val context = LocalContext.current
  val resolver = context.contentResolver
  var reduced by remember(resolver) { mutableStateOf(isAnimatorScaleZero(resolver)) }

  DisposableEffect(resolver) {
    val uri: Uri = Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE)
    val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
      override fun onChange(selfChange: Boolean) {
        reduced = isAnimatorScaleZero(resolver)
      }
    }
    resolver.registerContentObserver(uri, false, observer)
    onDispose {
      resolver.unregisterContentObserver(observer)
    }
  }
  return reduced
}
