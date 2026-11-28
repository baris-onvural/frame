package app.frame.launcher.ui.backdrop

import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Color as AndroidColor
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.IntSize
import app.frame.launcher.ui.theme.FrameColors
import app.frame.launcher.ui.theme.FrameMotion
import app.frame.launcher.ui.theme.rememberReducedMotion
import kotlin.math.roundToInt

private const val SHADE_W = 960
private const val SHADE_H = 540

private object ShadeBitmapCache {
  @Volatile
  private var cached: ImageBitmap? = null

  suspend fun prewarm() {
    if (cached != null) return
    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
      getOrCreate()
    }
  }

  fun getOrCreate(): ImageBitmap {
    cached?.let { return it }
    synchronized(this) {
      cached?.let { return it }
      val t0 = android.os.SystemClock.elapsedRealtime()
      val built = renderStaticShade()
      if (app.frame.launcher.BuildConfig.DEBUG) {
        android.util.Log.i("FramePerf", "ShadeBitmapCache tookMs=${android.os.SystemClock.elapsedRealtime() - t0}")
      }
      cached = built
      return built
    }
  }

  private fun renderStaticShade(): ImageBitmap {
    val bmp = Bitmap.createBitmap(SHADE_W, SHADE_H, Bitmap.Config.ARGB_8888)
    val canvas = AndroidCanvas(bmp)
    val w = SHADE_W.toFloat()
    val h = SHADE_H.toFloat()
    val bgArgb = FrameColors.Bg.toArgb()

    // 1. Left-to-right readability scrim: bg/86% 0%, bg/42% 36%, bg/0% 62%
    val leftPaint = Paint(Paint.DITHER_FLAG).apply {
      shader = LinearGradient(
        0f,
        0f,
        w,
        0f,
        intArrayOf(
          withAlpha(bgArgb, 0.86f),
          withAlpha(bgArgb, 0.42f),
          AndroidColor.TRANSPARENT,
        ),
        floatArrayOf(0.00f, 0.36f, 0.62f),
        Shader.TileMode.CLAMP,
      )
    }
    canvas.drawRect(0f, 0f, w, h, leftPaint)

    // 2. Bottom-to-top scrim: bg/0% 54%, bg/92% 100%
    val bottomPaint = Paint(Paint.DITHER_FLAG).apply {
      shader = LinearGradient(
        0f,
        0f,
        0f,
        h,
        intArrayOf(
          AndroidColor.TRANSPARENT,
          withAlpha(bgArgb, 0.92f),
        ),
        floatArrayOf(0.54f, 1.00f),
        Shader.TileMode.CLAMP,
      )
    }
    canvas.drawRect(0f, 0f, w, h, bottomPaint)

    // 3. Elliptical vignette: radial-gradient(130% 95% at 55% 45%, transparent 55%, #000/60% 100%)
    val cx = w * 0.55f
    val cy = h * 0.45f
    val rx = w * 1.30f
    val ry = h * 0.95f
    val vignetteShader = RadialGradient(
      cx,
      cy,
      ry,
      intArrayOf(
        AndroidColor.TRANSPARENT,
        AndroidColor.TRANSPARENT,
        withAlpha(AndroidColor.BLACK, 0.60f),
      ),
      floatArrayOf(0.00f, 0.55f, 1.00f),
      Shader.TileMode.CLAMP,
    )
    vignetteShader.setLocalMatrix(
      Matrix().apply {
        setScale(rx / ry, 1f, cx, cy)
      },
    )
    val vignettePaint = Paint(Paint.DITHER_FLAG).apply { shader = vignetteShader }
    canvas.drawRect(0f, 0f, w, h, vignettePaint)

    bmp.prepareToDraw()
    return bmp.asImageBitmap()
  }

  private fun withAlpha(argb: Int, alpha: Float): Int {
    val a = (alpha.coerceIn(0f, 1f) * 255f).roundToInt() shl 24
    return a or (argb and 0x00FFFFFF)
  }
}

internal object ShadeOverlayWarmup {
  suspend fun prewarm() = ShadeBitmapCache.prewarm()
}

/**
 * §2.3 Shade overlay (soft gradients and vignette only, single 960×540 texture).
 * Film grain (§2.4) is rendered separately in its own 1:1 pixel-scale layer.
 */
@Composable
fun ShadeOverlay(
  cinemaMode: Boolean,
  dipAlpha: () -> Float = { 1f },
  modifier: Modifier = Modifier,
) {
  val reducedMotion = rememberReducedMotion()
  val shadeAlphaState = animateFloatAsState(
    targetValue = if (cinemaMode) 0.15f else 1.0f,
    animationSpec = tween(
      durationMillis = if (reducedMotion) 0 else 1400,
      easing = FrameMotion.Ease,
    ),
    label = "shadeAlpha",
  )
  val shadeBitmap = remember { ShadeBitmapCache.getOrCreate() }

  Canvas(modifier = modifier.fillMaxSize()) {
    val alpha = shadeAlphaState.value * (if (cinemaMode) dipAlpha().coerceIn(0f, 1f) else 1f)
    if (alpha <= 0.001f) return@Canvas
    drawImage(
      image = shadeBitmap,
      dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()),
      alpha = alpha.coerceIn(0f, 1f),
      filterQuality = FilterQuality.Low,
    )
  }
}
