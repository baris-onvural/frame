package app.frame.launcher.ui.backdrop

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Shader
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import app.frame.launcher.ui.theme.FrameMotion
import app.frame.launcher.ui.theme.rememberReducedMotion
import kotlin.math.roundToInt
import kotlin.random.Random
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

private const val GRAIN_TILE_PX = 256
private const val GRAIN_OPACITY = 0.036f

// §2.4 5 Hz shift (200 ms × 6 steps, single 256×256 bitmap with 6 prebuilt offset paints)
private val GRAIN_SHIFT_OFFSETS = arrayOf(
  0f to 0f,
  58f to 43f,
  19f to 137f,
  211f to 89f,
  113f to 179f,
  167f to 29f,
)

private object GrainPaintCache {
  @Volatile
  private var paints: Array<Paint>? = null

  suspend fun prewarm() {
    if (paints != null) return
    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
      getPaints()
    }
  }

  fun getPaints(): Array<Paint> {
    paints?.let { return it }
    synchronized(this) {
      paints?.let { return it }
      val t0 = android.os.SystemClock.elapsedRealtime()
      val pixels = IntArray(GRAIN_TILE_PX * GRAIN_TILE_PX)
      val rng = Random(1337)
      for (i in pixels.indices) {
        val luma = rng.nextInt(0, 256)
        pixels[i] = (0xFF shl 24) or (luma shl 16) or (luma shl 8) or luma
      }
      val bmp = Bitmap.createBitmap(pixels, GRAIN_TILE_PX, GRAIN_TILE_PX, Bitmap.Config.ARGB_8888)
      bmp.prepareToDraw()

      val built = Array(GRAIN_SHIFT_OFFSETS.size) { idx ->
        val (dx, dy) = GRAIN_SHIFT_OFFSETS[idx]
        val shader = BitmapShader(bmp, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
        if (dx != 0f || dy != 0f) {
          shader.setLocalMatrix(Matrix().apply { setTranslate(dx, dy) })
        }
        Paint().apply {
          isFilterBitmap = false
          isDither = false
          alpha = (GRAIN_OPACITY * 255f).roundToInt()
          xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_OVER)
          this.shader = shader
        }
      }
      paints = built
      if (app.frame.launcher.BuildConfig.DEBUG) {
        android.util.Log.i("FramePerf", "GrainPaintCache tookMs=${android.os.SystemClock.elapsedRealtime() - t0}")
      }
      return built
    }
  }
}

internal object FilmGrainWarmup {
  suspend fun prewarm() = GrainPaintCache.prewarm()
}

/**
 * §2.4 Film grain layer:
 * - Tiled separately from the shade texture as a 256×256 monochrome pattern at **1:1 screen pixel scale**.
 * - Uses `BlendMode.SrcOver` (`PorterDuff.Mode.SRC_OVER`) and low opacity (`0.036f`).
 * - When [animateGrain] && [shiftEnabled], cycles prebuilt texture offsets at 5 Hz (200 ms) without bitmap allocations.
 */
@Composable
fun FilmGrainLayer(
  animateGrain: Boolean,
  shiftEnabled: Boolean = true,
  modifier: Modifier = Modifier,
) {
  val reducedMotion = rememberReducedMotion()
  val stepState = remember { mutableIntStateOf(0) }

  LaunchedEffect(animateGrain, shiftEnabled, reducedMotion) {
    if (!animateGrain || !shiftEnabled || reducedMotion) {
      return@LaunchedEffect
    }
    while (isActive) {
      delay(FrameMotion.GRAIN_STEP_MS)
      stepState.intValue = (stepState.intValue + 1) % GRAIN_SHIFT_OFFSETS.size
    }
  }

  val stepPaints = remember { GrainPaintCache.getPaints() }

  Canvas(modifier = modifier.fillMaxSize()) {
    val step = if (shiftEnabled && !reducedMotion) stepState.intValue else 0
    val paint = stepPaints[step % stepPaints.size]
    drawIntoCanvas { canvas ->
      canvas.nativeCanvas.drawRect(0f, 0f, size.width, size.height, paint)
    }
  }
}
