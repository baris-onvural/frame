package app.frame.launcher.domain.rules

import android.graphics.Bitmap
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import kotlin.math.roundToInt

/**
 * §10.1 Display-resolution sizing rules for pre-generated 8-bit luminance (`ALPHA_8`) gray copies.
 */
object GraySizeRules {
  const val FULLSCREEN_WIDTH = 1920
  const val FULLSCREEN_HEIGHT = 1080
  const val OWN_IMAGE_MAX_WIDTH = 1520
  const val OWN_IMAGE_MAX_HEIGHT = 1240
  const val DRAWER_BANNER_WIDTH = 298
  const val DRAWER_BANNER_HEIGHT = 167
  const val DRAWER_ICON_SIZE = 168

  fun backdropGraySize(): Pair<Int, Int> = FULLSCREEN_WIDTH to FULLSCREEN_HEIGHT

  fun ownImageGraySize(fittedWidth: Int, fittedHeight: Int): Pair<Int, Int> =
    fittedWidth.coerceIn(1, OWN_IMAGE_MAX_WIDTH) to fittedHeight.coerceIn(1, OWN_IMAGE_MAX_HEIGHT)

  fun drawerCardGraySize(
    isBanner: Boolean,
    assetWidth: Int = 0,
    assetHeight: Int = 0,
  ): Pair<Int, Int> = when {
    isBanner -> DRAWER_BANNER_WIDTH to DRAWER_BANNER_HEIGHT
    assetWidth > 0 && assetHeight > 0 -> assetWidth to assetHeight
    else -> DRAWER_ICON_SIZE to DRAWER_ICON_SIZE
  }

  fun logoOrPortraitGraySize(sourceWidth: Int, sourceHeight: Int): Pair<Int, Int> =
    sourceWidth.coerceAtLeast(1) to sourceHeight.coerceAtLeast(1)
}

data class L8Image(
  val width: Int,
  val height: Int,
  val pixels: ByteArray,
)

/**
 * §10.1 8-bit luminance conversion and `.l8` disk cache codec for `Bitmap.Config.ALPHA_8` gray copies.
 */
object GrayLuminance {
  private const val L8_MAGIC_0 = 'F'.code.toByte()
  private const val L8_MAGIC_1 = 'L'.code.toByte()
  private const val L8_MAGIC_2 = '8'.code.toByte()
  private const val L8_VERSION: Byte = 1
  const val L8_HEADER_BYTES = 12

  /**
   * Converts one ARGB_8888 pixel to an 8-bit Rec.709 luminance mask byte for `Bitmap.Config.ALPHA_8`.
   * Applies optional [contrast] around 127.5 and [brightness], and modulates by source alpha when
   * [preserveAlpha] is true so transparent areas remain transparent in mask rendering.
   */
  fun argbPixelToLuminanceByte(
    argb: Int,
    brightness: Float = 1f,
    contrast: Float = 1f,
    preserveAlpha: Boolean = true,
  ): Byte {
    val a = (argb ushr 24) and 0xFF
    if (preserveAlpha && a == 0) return 0
    val r = (argb ushr 16) and 0xFF
    val g = (argb ushr 8) and 0xFF
    val b = argb and 0xFF
    val luma = 0.2126f * r + 0.7152f * g + 0.0722f * b
    val adjusted = if (contrast == 1f) {
      luma * brightness
    } else {
      val t = (1f - contrast) * 0.5f * 255f
      (luma * contrast + t) * brightness
    }
    val clamped = adjusted.coerceIn(0f, 255f)
    val modulated = if (preserveAlpha && a < 255) {
      clamped * (a / 255f)
    } else {
      clamped
    }
    return modulated.roundToInt().coerceIn(0, 255).toByte()
  }

  fun argbToLuminanceBytes(
    argbPixels: IntArray,
    brightness: Float = 1f,
    contrast: Float = 1f,
    preserveAlpha: Boolean = true,
  ): ByteArray {
    val out = ByteArray(argbPixels.size)
    for (i in argbPixels.indices) {
      out[i] = argbPixelToLuminanceByte(
        argb = argbPixels[i],
        brightness = brightness,
        contrast = contrast,
        preserveAlpha = preserveAlpha,
      )
    }
    return out
  }

  fun bitmapToLuminanceBytes(
    src: Bitmap,
    brightness: Float = 1f,
    contrast: Float = 1f,
    preserveAlpha: Boolean = true,
  ): ByteArray {
    val w = src.width.coerceAtLeast(1)
    val h = src.height.coerceAtLeast(1)
    val row = IntArray(w)
    val out = ByteArray(w * h)
    var offset = 0
    for (y in 0 until h) {
      src.getPixels(row, 0, w, 0, y, w, 1)
      for (x in 0 until w) {
        out[offset++] = argbPixelToLuminanceByte(
          argb = row[x],
          brightness = brightness,
          contrast = contrast,
          preserveAlpha = preserveAlpha,
        )
      }
    }
    return out
  }

  fun l8PixelsToAlpha8Bitmap(width: Int, height: Int, l8Pixels: ByteArray): Bitmap {
    require(width > 0 && height > 0) { "Invalid ALPHA_8 dimensions: ${width}x$height" }
    require(l8Pixels.size == width * height) {
      "Pixel buffer size ${l8Pixels.size} does not match ${width}x$height"
    }
    val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ALPHA_8)
    bmp.copyPixelsFromBuffer(ByteBuffer.wrap(l8Pixels))
    bmp.prepareToDraw()
    return bmp
  }

  fun bitmapToAlpha8AndL8(
    src: Bitmap,
    brightness: Float = 1f,
    contrast: Float = 1f,
    preserveAlpha: Boolean = true,
  ): Pair<Bitmap, ByteArray> {
    val l8 = bitmapToLuminanceBytes(
      src = src,
      brightness = brightness,
      contrast = contrast,
      preserveAlpha = preserveAlpha,
    )
    val bmp = l8PixelsToAlpha8Bitmap(src.width, src.height, l8)
    return bmp to l8
  }

  fun encodeL8(width: Int, height: Int, pixels: ByteArray): ByteArray {
    require(width > 0 && height > 0) { "Invalid L8 dimensions: ${width}x$height" }
    require(pixels.size == width * height) {
      "L8 payload size ${pixels.size} does not match ${width}x$height"
    }
    val out = ByteArray(L8_HEADER_BYTES + pixels.size)
    out[0] = L8_MAGIC_0
    out[1] = L8_MAGIC_1
    out[2] = L8_MAGIC_2
    out[3] = L8_VERSION
    out[4] = (width ushr 24).toByte()
    out[5] = (width ushr 16).toByte()
    out[6] = (width ushr 8).toByte()
    out[7] = width.toByte()
    out[8] = (height ushr 24).toByte()
    out[9] = (height ushr 16).toByte()
    out[10] = (height ushr 8).toByte()
    out[11] = height.toByte()
    System.arraycopy(pixels, 0, out, L8_HEADER_BYTES, pixels.size)
    return out
  }

  fun decodeL8(bytes: ByteArray): L8Image? {
    if (bytes.size < L8_HEADER_BYTES) return null
    if (bytes[0] != L8_MAGIC_0 || bytes[1] != L8_MAGIC_1 ||
      bytes[2] != L8_MAGIC_2 || bytes[3] != L8_VERSION
    ) {
      return null
    }
    val width = ((bytes[4].toInt() and 0xFF) shl 24) or
      ((bytes[5].toInt() and 0xFF) shl 16) or
      ((bytes[6].toInt() and 0xFF) shl 8) or
      (bytes[7].toInt() and 0xFF)
    val height = ((bytes[8].toInt() and 0xFF) shl 24) or
      ((bytes[9].toInt() and 0xFF) shl 16) or
      ((bytes[10].toInt() and 0xFF) shl 8) or
      (bytes[11].toInt() and 0xFF)
    if (width <= 0 || height <= 0) return null
    val expectedPayload = width.toLong() * height.toLong()
    if (expectedPayload > Int.MAX_VALUE - L8_HEADER_BYTES) return null
    if (bytes.size != L8_HEADER_BYTES + expectedPayload.toInt()) return null
    val pixels = bytes.copyOfRange(L8_HEADER_BYTES, bytes.size)
    return L8Image(width = width, height = height, pixels = pixels)
  }

  fun writeL8Atomic(file: File, width: Int, height: Int, pixels: ByteArray): Boolean {
    return runCatching {
      require(width > 0 && height > 0) { "Invalid L8 dimensions: ${width}x$height" }
      require(pixels.size == width * height) {
        "L8 payload size ${pixels.size} does not match ${width}x$height"
      }
      val header = ByteArray(L8_HEADER_BYTES).apply {
        this[0] = L8_MAGIC_0
        this[1] = L8_MAGIC_1
        this[2] = L8_MAGIC_2
        this[3] = L8_VERSION
        this[4] = (width ushr 24).toByte()
        this[5] = (width ushr 16).toByte()
        this[6] = (width ushr 8).toByte()
        this[7] = width.toByte()
        this[8] = (height ushr 24).toByte()
        this[9] = (height ushr 16).toByte()
        this[10] = (height ushr 8).toByte()
        this[11] = height.toByte()
      }
      file.parentFile?.mkdirs()
      val tmp = File(file.parentFile, "${file.name}.${Thread.currentThread().id}.tmp")
      FileOutputStream(tmp).use { out ->
        out.write(header)
        out.write(pixels)
      }
      if (!tmp.renameTo(file)) {
        tmp.copyTo(file, overwrite = true)
        tmp.delete()
      }
      true
    }.getOrDefault(false)
  }

  fun readL8File(file: File): L8Image? {
    val fileLength = file.length()
    if (!file.isFile || fileLength < L8_HEADER_BYTES) return null
    return runCatching {
      FileInputStream(file).use { input ->
        val header = ByteArray(L8_HEADER_BYTES)
        if (!readFully(input, header)) return null
        if (header[0] != L8_MAGIC_0 || header[1] != L8_MAGIC_1 ||
          header[2] != L8_MAGIC_2 || header[3] != L8_VERSION
        ) {
          return null
        }
        val width = ((header[4].toInt() and 0xFF) shl 24) or
          ((header[5].toInt() and 0xFF) shl 16) or
          ((header[6].toInt() and 0xFF) shl 8) or
          (header[7].toInt() and 0xFF)
        val height = ((header[8].toInt() and 0xFF) shl 24) or
          ((header[9].toInt() and 0xFF) shl 16) or
          ((header[10].toInt() and 0xFF) shl 8) or
          (header[11].toInt() and 0xFF)
        if (width <= 0 || height <= 0) return null
        val expectedPayload = width.toLong() * height.toLong()
        if (expectedPayload > Int.MAX_VALUE - L8_HEADER_BYTES) return null
        if (fileLength != L8_HEADER_BYTES + expectedPayload) return null
        val pixels = ByteArray(expectedPayload.toInt())
        if (!readFully(input, pixels)) return null
        L8Image(width = width, height = height, pixels = pixels)
      }
    }.getOrNull()
  }

  private fun readFully(input: FileInputStream, dest: ByteArray): Boolean {
    var offset = 0
    while (offset < dest.size) {
      val read = input.read(dest, offset, dest.size - offset)
      if (read <= 0) return false
      offset += read
    }
    return true
  }

  fun readL8Bitmap(file: File): Bitmap? {
    val l8 = readL8File(file) ?: return null
    return runCatching { l8PixelsToAlpha8Bitmap(l8.width, l8.height, l8.pixels) }.getOrNull()
  }
}
