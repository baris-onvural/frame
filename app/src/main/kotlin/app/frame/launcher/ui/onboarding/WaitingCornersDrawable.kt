package app.frame.launcher.ui.onboarding

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.text.StaticLayout
import android.text.TextPaint
import android.util.TypedValue
import androidx.compose.ui.graphics.toArgb
import androidx.core.content.res.ResourcesCompat
import app.frame.launcher.R
import app.frame.launcher.data.FramePreferences
import app.frame.launcher.ui.theme.FrameColors
import app.frame.launcher.ui.theme.runtimeSub12ScaleMultiplier
import app.frame.launcher.ui.theme.runtimeTypeScaleMultiplier
import kotlin.math.ceil
import kotlin.math.max

internal data class WaitingCornersSpec(
  val hudHeightDesignPx: Float,
  val density: Float,
) {
  val unitPx: Float get() = designUnitPx(density)
  val armPx: Float get() = 26f * unitPx
  val strokePx: Float get() = 2f * unitPx
  val cornerColorArgb: Int get() = FrameColors.Ink30.toArgb()

  fun computeCut0RectPx(canvasWidthPx: Float, canvasHeightPx: Float): DesignRectPx {
    val spec = computeFramingSpec(
      cutIndex = 0,
      hudHeightDesignPx = hudHeightDesignPx,
    )
    return computeCutRectPx(
      spec = spec,
      canvasWidthPx = canvasWidthPx,
      canvasHeightPx = canvasHeightPx,
      unitPx = unitPx,
    )
  }
}

/**
 * §8.12.1 Waiting corners window background:
 * Draws the four corners of the reel's first frame rectangle on `#000` (`ink` 30%, 26 px corner,
 * 2 px stroke, no text, no motion) from the moment the window exists until the reel's first cut.
 */
internal class WaitingCornersDrawable(
  private val spec: WaitingCornersSpec,
  private val onOpaqueDraw: (() -> Unit)? = null,
) : Drawable() {

  constructor(
    hudHeightDesignPx: Float,
    density: Float,
    onOpaqueDraw: (() -> Unit)? = null,
  ) : this(
    spec = WaitingCornersSpec(hudHeightDesignPx = hudHeightDesignPx, density = density),
    onOpaqueDraw = onOpaqueDraw,
  )

  private val cornerPaint = Paint().apply {
    color = spec.cornerColorArgb
    style = Paint.Style.FILL
    isAntiAlias = false
  }

  fun computeCut0RectPx(canvasWidthPx: Float, canvasHeightPx: Float): DesignRectPx {
    return spec.computeCut0RectPx(canvasWidthPx, canvasHeightPx)
  }

  override fun draw(canvas: Canvas) {
    canvas.drawColor(AndroidColor.BLACK)
    val b = bounds
    val w = b.width().toFloat()
    val h = b.height().toFloat()
    if (w <= 0f || h <= 0f) return
    onOpaqueDraw?.invoke()

    val rect = spec.computeCut0RectPx(w, h)
    val boxLeft = b.left + rect.left
    val boxTop = b.top + rect.top
    val wPx = rect.width
    val hPx = rect.height
    val arm = spec.armPx
    val st = spec.strokePx

    // Top-left
    canvas.drawRect(boxLeft, boxTop, boxLeft + arm, boxTop + st, cornerPaint)
    canvas.drawRect(boxLeft, boxTop, boxLeft + st, boxTop + arm, cornerPaint)
    // Top-right
    canvas.drawRect(boxLeft + wPx - arm, boxTop, boxLeft + wPx, boxTop + st, cornerPaint)
    canvas.drawRect(boxLeft + wPx - st, boxTop, boxLeft + wPx, boxTop + arm, cornerPaint)
    // Bottom-left
    canvas.drawRect(boxLeft, boxTop + hPx - st, boxLeft + arm, boxTop + hPx, cornerPaint)
    canvas.drawRect(boxLeft, boxTop + hPx - arm, boxLeft + st, boxTop + hPx, cornerPaint)
    // Bottom-right
    canvas.drawRect(boxLeft + wPx - arm, boxTop + hPx - st, boxLeft + wPx, boxTop + hPx, cornerPaint)
    canvas.drawRect(boxLeft + wPx - st, boxTop + hPx - arm, boxLeft + wPx, boxTop + hPx, cornerPaint)
  }

  override fun setAlpha(alpha: Int) = Unit

  override fun setColorFilter(colorFilter: ColorFilter?) = Unit

  @Deprecated("Deprecated in Java")
  override fun getOpacity(): Int = PixelFormat.OPAQUE
}

internal fun computeSlateHeightDesignPxFromFontMetrics(context: Context): Float {
  val metrics = context.resources.displayMetrics
  val unitPx = designUnitPx(metrics.density)
  val typeface = runCatching {
    ResourcesCompat.getFont(context, R.font.ibm_plex_mono_regular)
  }.getOrNull() ?: Typeface.MONOSPACE
  val spSize = 7f * runtimeTypeScaleMultiplier * runtimeSub12ScaleMultiplier
  val textSizePx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, spSize, metrics)
  val paint = TextPaint().apply {
    this.typeface = typeface
    this.textSize = textSizePx
  }
  val measuredPx = runCatching {
    val sample = context.getString(R.string.onboarding_brand_fps)
    StaticLayout.Builder.obtain(sample, 0, sample.length, paint, Int.MAX_VALUE)
      .setIncludePad(false)
      .setMaxLines(1)
      .build()
      .height
      .toFloat()
  }.getOrElse {
    val fm = paint.fontMetrics
    ceil(fm.descent - fm.ascent)
  }
  return max(14f, measuredPx / unitPx)
}

internal fun resolveWaitingCornersSlateHeightDesignPx(context: Context): Float {
  return FramePreferences.readMeasuredSlateHeightDesignPx(context)
    ?: computeSlateHeightDesignPxFromFontMetrics(context)
}
