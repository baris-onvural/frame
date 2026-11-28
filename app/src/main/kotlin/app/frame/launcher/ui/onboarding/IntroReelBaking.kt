package app.frame.launcher.ui.onboarding

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas as AndroidCanvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt

internal val REEL_CUTS_SEC = floatArrayOf(
  0.5f, 1.0f, 1.5f, 2.0f, 2.5f, 3.0f, 3.5f,
  3.75f, 4.0f, 4.125f, 4.25f, 4.375f,
)
internal const val REEL_HIT_SEC = 4.5f
internal const val REEL_DEFAULT_HUD_HEIGHT_DESIGN_PX = 16f
internal const val REEL_BAKED_JPEG_QUALITY = 92

internal data class FramingSpec(
  val wPx: Float,
  val hPx: Float,
  val centerYFrac: Float,
)

internal data class DesignRectPx(
  val left: Float,
  val top: Float,
  val width: Float,
  val height: Float,
)

internal fun designUnitPx(density: Float): Float = (0.5f * density).coerceAtLeast(0.5f)

internal fun computeCutRectPx(
  spec: FramingSpec,
  canvasWidthPx: Float,
  canvasHeightPx: Float,
  unitPx: Float,
): DesignRectPx {
  val wPx = spec.wPx * unitPx
  val hPx = spec.hPx * unitPx
  val left = (canvasWidthPx - wPx) * 0.5f
  val top = (1080f * spec.centerYFrac - spec.hPx * 0.5f) * unitPx
  return DesignRectPx(left = left, top = top, width = wPx, height = hPx)
}

/**
 * Returns the active cut timestamps for [readyCount] distinct reel titles,
 * dropping cuts from the fast acceleration tail when fewer than 12 ready images exist (§8.12.1).
 */
internal fun activeReelCutTimes(readyCount: Int): FloatArray {
  val count = readyCount.coerceIn(0, REEL_CUTS_SEC.size)
  return REEL_CUTS_SEC.copyOfRange(0, count)
}

internal fun cutColorDevelopP(cutIndex: Int, cutTimes: FloatArray = REEL_CUTS_SEC): Float {
  if (cutIndex !in cutTimes.indices) return 1f
  val cutSec = cutTimes[cutIndex]
  val nextCutSec = if (cutIndex + 1 < cutTimes.size) cutTimes[cutIndex + 1] else REEL_HIT_SEC
  val midSec = (cutSec + nextCutSec) * 0.5f
  return ((midSec - 0.5f) / 4.0f).coerceIn(0f, 1f)
}

internal fun computeIntroReelCutSize(
  cutIndex: Int,
  cutCount: Int,
  hudHeightDesignPx: Float = REEL_DEFAULT_HUD_HEIGHT_DESIGN_PX,
): Pair<Int, Int> {
  val spec = computeFramingSpec(cutIndex, hudHeightDesignPx, cutCount)
  return spec.wPx.roundToInt().coerceAtLeast(1) to spec.hPx.roundToInt().coerceAtLeast(1)
}

internal fun computeFramingSpec(
  cutIndex: Int,
  hudHeightDesignPx: Float,
  cutCount: Int = REEL_CUTS_SEC.size,
): FramingSpec {
  val safeX = 120f
  val safeY = 54f
  val g = hudHeightDesignPx + 16f
  val w0 = 1920f - 2f * safeX
  val h0 = 1080f - 2f * safeY - 2f * g
  val w1 = 1000f
  val h1 = w1 / 2.39f
  val denom = (cutCount - 1).coerceAtLeast(1)
  val k = (cutIndex.toFloat() / denom).coerceIn(0f, 1f)
  val e = 1f - (1f - k).pow(1.6f)
  return FramingSpec(
    wPx = w0 + (w1 - w0) * e,
    hPx = h0 + (h1 - h0) * e,
    centerYFrac = (50f - 4f * e) / 100f,
  )
}

internal fun bakeCutBitmapArgb8888(
  src: Bitmap,
  targetW: Int,
  targetH: Int,
  colorDevelopP: Float,
): Bitmap {
  val out = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
  val canvas = AndroidCanvas(out)
  val scale = max(targetW.toFloat() / src.width, targetH.toFloat() / src.height)
  val sw = src.width * scale
  val sh = src.height * scale
  val left = (targetW - sw) * 0.5f
  val top = (targetH - sh) * 0.5f
  val dst = android.graphics.RectF(left, top, left + sw, top + sh)
  val brightness = 0.45f + 0.55f * colorDevelopP
  val colorMatrix = ColorMatrix().apply {
    setSaturation(colorDevelopP)
    postConcat(ColorMatrix().apply { setScale(brightness, brightness, brightness, 1f) })
  }
  val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
    colorFilter = ColorMatrixColorFilter(colorMatrix)
  }
  canvas.drawBitmap(src, null, dst, paint)
  return out
}

/**
 * Decodes [sourceBytes] at the smallest power-of-2 sample size covering [targetW] × [targetH],
 * center-crops and color-grades in `ARGB_8888` via [bakeCutBitmapArgb8888], and writes a
 * quality-92 JPEG to [destFile].
 */
internal fun bakeIntroReelCutJpeg(
  sourceBytes: ByteArray,
  targetW: Int,
  targetH: Int,
  colorDevelopP: Float,
  destFile: File,
): Boolean {
  if (sourceBytes.isEmpty() || targetW <= 0 || targetH <= 0) return false
  val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
  BitmapFactory.decodeByteArray(sourceBytes, 0, sourceBytes.size, bounds)
  if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return false

  var sample = 1
  while (bounds.outWidth / (sample * 2) >= targetW && bounds.outHeight / (sample * 2) >= targetH) {
    sample *= 2
  }
  val opts = BitmapFactory.Options().apply {
    inSampleSize = sample
    inPreferredConfig = Bitmap.Config.ARGB_8888
  }
  val src = BitmapFactory.decodeByteArray(sourceBytes, 0, sourceBytes.size, opts) ?: return false
  val baked = try {
    bakeCutBitmapArgb8888(
      src = src,
      targetW = targetW,
      targetH = targetH,
      colorDevelopP = colorDevelopP,
    )
  } finally {
    src.recycle()
  }
  return try {
    destFile.parentFile?.mkdirs()
    val ok = FileOutputStream(destFile).use { out ->
      baked.compress(Bitmap.CompressFormat.JPEG, REEL_BAKED_JPEG_QUALITY, out)
    }
    ok && destFile.isFile && destFile.length() > 0L
  } finally {
    baked.recycle()
  }
}

internal fun isValidImageHeader(file: File): Boolean {
  if (!file.isFile || file.length() <= 0L) return false
  val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
  BitmapFactory.decodeFile(file.absolutePath, bounds)
  return bounds.outWidth > 0 && bounds.outHeight > 0
}

internal fun decodeBakedCutArgb8888(file: File): Bitmap? {
  if (!file.isFile || file.length() <= 0L) return null
  val opts = BitmapFactory.Options().apply {
    inPreferredConfig = Bitmap.Config.ARGB_8888
  }
  return BitmapFactory.decodeFile(file.absolutePath, opts)?.apply { prepareToDraw() }
}
