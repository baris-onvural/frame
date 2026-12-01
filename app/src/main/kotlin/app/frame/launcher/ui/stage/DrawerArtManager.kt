package app.frame.launcher.ui.stage

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Paint
import android.graphics.drawable.Drawable
import android.os.Process
import android.util.Log
import android.util.LruCache
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import app.frame.launcher.domain.rules.CacheBudgetRules
import app.frame.launcher.domain.rules.GrayLuminance
import app.frame.launcher.domain.rules.GraySizeRules
import app.frame.launcher.ui.theme.FrameColors
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield

/**
 * §8.11 Drawer card art (prebuilt color/grayscale bitmaps and dominant glow color for dual-bitmap crossfade).
 *
 * Never animates `ColorMatrix` on focus/unfocus (§10.1 performance rule):
 * the grayscale bitmap (`brightness = clamp(0.24 / L, 0.28, 0.90)` baked in) sits below,
 * and the color bitmap above fades strictly via `alpha`.
 */
data class DrawerCardArt(
  val packageName: String,
  val isBanner: Boolean,
  val colorBitmap: ImageBitmap?,
  val grayBitmap: ImageBitmap?,
  val glowColor: Color,
  val byteCount: Int = 0,
)

class DrawerArtManager(context: Context) {
  data class CacheStats(
    val entryCount: Int,
    val totalBytes: Long,
  )

  private val appContext = context.applicationContext
  private val pm: PackageManager = appContext.packageManager
  private val cache = object : LruCache<String, DrawerCardArt>(MIN_SAFETY_APP_COUNT * SAFETY_BYTES_PER_APP) {
    override fun sizeOf(key: String, value: DrawerCardArt): Int = value.byteCount.coerceAtLeast(1)
  }
  private val cacheLock = Any()
  private var expectedAppCount = MIN_SAFETY_APP_COUNT
  private val packageEpochs = ConcurrentHashMap<String, Int>()
  private val inFlight = ConcurrentHashMap<String, CompletableDeferred<DrawerCardArt>>()
  private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
  private val prewarmScope = CoroutineScope(
    SupervisorJob() + Dispatchers.IO.limitedParallelism(1),
  )

  fun getCached(packageName: String): DrawerCardArt? = cache.get(packageName)

  fun isPrepared(packageName: String): Boolean =
    packageName.isBlank() || cache.get(packageName) != null

  fun ensureCapacityForCount(count: Int) {
    synchronized(cacheLock) {
      expectedAppCount = maxOf(expectedAppCount, count)
      val targetMaxBytes = (expectedAppCount * SAFETY_BYTES_PER_APP)
        .coerceAtMost(CacheBudgetRules.DRAWER_ART_MAX_RAM_BYTES)
      if (cache.maxSize() < targetMaxBytes) {
        cache.resize(targetMaxBytes)
      }
    }
  }

  fun trimMemory(action: CacheBudgetRules.RamTrimAction) {
    when (action) {
      CacheBudgetRules.RamTrimAction.NONE -> Unit
      CacheBudgetRules.RamTrimAction.FOREGROUND_TRIM_TO_WINDOW,
      CacheBudgetRules.RamTrimAction.BACKGROUND_LIGHT,
      CacheBudgetRules.RamTrimAction.AGGRESSIVE_CLEAR_ALL -> synchronized(cacheLock) {
        cache.evictAll()
      }
    }
  }

  /**
   * §11.10 Builds a single drawer card art entry on the caller's background thread if not cached.
   * Returns true if newly built, false if already cached.
   */
  fun prepareForQueue(packageName: String, assetFallbackPath: String?): Boolean {
    if (packageName.isBlank() || cache.get(packageName) != null) return false
    loadOnCurrentThread(packageName, assetFallbackPath)
    return cache.get(packageName) != null
  }

  fun getCacheStats(): CacheStats {
    val snapshot = cache.snapshot()
    var total = 0L
    for (art in snapshot.values) {
      total += art.byteCount
    }
    return CacheStats(entryCount = snapshot.size, totalBytes = total)
  }

  /**
   * Prepares only the installed package's drawer entry in the background on `ACTION_PACKAGE_ADDED`.
   */
  fun preparePackage(packageName: String, assetFallbackPath: String? = null) {
    if (packageName.isBlank()) return
    removePackage(packageName)
    prewarmScope.launch {
      runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND) }
      loadOnCurrentThread(packageName, assetFallbackPath)
      logCacheUsage("package_added:$packageName")
    }
  }

  /**
   * Evicts only the removed package's cache entry on `ACTION_PACKAGE_REMOVED`.
   */
  fun removePackage(packageName: String) {
    if (packageName.isBlank()) return
    synchronized(cacheLock) {
      packageEpochs.compute(packageName) { _, v -> (v ?: 0) + 1 }
      cache.remove(packageName)
    }
    inFlight.remove(packageName)
  }

  suspend fun getOrLoad(packageName: String, assetFallbackPath: String? = null): DrawerCardArt {
    cache.get(packageName)?.let { return it }
    val fresh = CompletableDeferred<DrawerCardArt>()
    val existing = inFlight.putIfAbsent(packageName, fresh)
    if (existing != null) {
      return existing.await()
    }
    val deferred = ioScope.async {
      try {
        val loaded = buildAndStore(packageName, assetFallbackPath)
        fresh.complete(loaded)
        loaded
      } catch (_: Throwable) {
        val fallback = emptyCardArt(packageName)
        fresh.complete(fallback)
        fallback
      } finally {
        inFlight.remove(packageName, fresh)
      }
    }
    return deferred.await()
  }

  private fun loadOnCurrentThread(packageName: String, assetFallbackPath: String?): DrawerCardArt {
    cache.get(packageName)?.let { return it }
    val fresh = CompletableDeferred<DrawerCardArt>()
    val existing = inFlight.putIfAbsent(packageName, fresh)
    if (existing != null) {
      return cache.get(packageName) ?: emptyCardArt(packageName)
    }
    return try {
      val loaded = buildAndStore(packageName, assetFallbackPath)
      fresh.complete(loaded)
      loaded
    } catch (_: Throwable) {
      val fallback = emptyCardArt(packageName)
      fresh.complete(fallback)
      fallback
    } finally {
      inFlight.remove(packageName, fresh)
    }
  }

  private fun buildAndStore(packageName: String, assetFallbackPath: String?): DrawerCardArt {
    val startEpoch = synchronized(cacheLock) { packageEpochs[packageName] ?: 0 }
    val art = buildCardArt(packageName, assetFallbackPath)
    synchronized(cacheLock) {
      val currentEpoch = packageEpochs[packageName] ?: 0
      if (currentEpoch == startEpoch) {
        val neededApps = maxOf(expectedAppCount, cache.size() + 1)
        val targetMaxBytes = (neededApps * SAFETY_BYTES_PER_APP)
          .coerceAtMost(CacheBudgetRules.DRAWER_ART_MAX_RAM_BYTES)
        if (cache.maxSize() < targetMaxBytes) {
          cache.resize(targetMaxBytes)
        }
        cache.put(packageName, art)
      }
    }
    return art
  }

  private fun logCacheUsage(reason: String) {
    val stats = getCacheStats()
    val mib = stats.totalBytes / (1024.0 * 1024.0)
    Log.i(
      TAG,
      "DrawerArtCache[$reason]: entries=${stats.entryCount}, bytes=${stats.totalBytes} (${"%.2f".format(mib)} MiB)",
    )
  }

  private fun emptyCardArt(packageName: String): DrawerCardArt = DrawerCardArt(
    packageName = packageName,
    isBanner = false,
    colorBitmap = null,
    grayBitmap = null,
    glowColor = NEUTRAL_GLOW,
    byteCount = 0,
  )

  private fun buildCardArt(packageName: String, assetFallbackPath: String?): DrawerCardArt {
    val bannerDrawable = loadBannerDrawable(packageName)
    if (bannerDrawable != null) {
      val colorBmp = renderBitmap(bannerDrawable, BANNER_W, BANNER_H)
      val analysis = analyzeBitmapForDrawer(colorBmp)
      val grayBmp = createGrayAdjustedBitmap(colorBmp, analysis.brightnessMultiplier)
      colorBmp.prepareToDraw()
      grayBmp.prepareToDraw()
      return DrawerCardArt(
        packageName = packageName,
        isBanner = true,
        colorBitmap = colorBmp.asImageBitmap(),
        grayBitmap = grayBmp.asImageBitmap(),
        glowColor = analysis.glowColor,
        byteCount = colorBmp.allocationByteCount + grayBmp.allocationByteCount,
      )
    }

    val iconDrawable = loadIconDrawable(packageName)
    if (iconDrawable != null) {
      val colorBmp = renderBitmap(iconDrawable, ICON_BMP_SIZE, ICON_BMP_SIZE)
      // Measure average luminance over the #161616 card background at 48×27; sample glow from icon pixels
      val compositeSample = renderIconCardSample(colorBmp)
      val compositeLum = measureAverageLuminance(compositeSample)
      compositeSample.recycle()
      val brightnessFactor = (TARGET_LUMINANCE / max(0.05f, compositeLum))
        .coerceIn(MIN_BRIGHTNESS, MAX_BRIGHTNESS)
      val glowColor = measureDominantGlow(colorBmp)
      val grayBmp = createGrayAdjustedBitmap(colorBmp, brightnessFactor)
      colorBmp.prepareToDraw()
      grayBmp.prepareToDraw()
      return DrawerCardArt(
        packageName = packageName,
        isBanner = false,
        colorBitmap = colorBmp.asImageBitmap(),
        grayBitmap = grayBmp.asImageBitmap(),
        glowColor = glowColor,
        byteCount = colorBmp.allocationByteCount + grayBmp.allocationByteCount,
      )
    }

    // Asset fallback icon if available for uninstalled featured apps
    val assetBmp = loadAssetBitmap(assetFallbackPath)
    if (assetBmp != null) {
      val glowColor = measureDominantGlow(assetBmp)
      val grayBmp = createGrayAdjustedBitmap(assetBmp, MAX_BRIGHTNESS)
      assetBmp.prepareToDraw()
      grayBmp.prepareToDraw()
      return DrawerCardArt(
        packageName = packageName,
        isBanner = false,
        colorBitmap = assetBmp.asImageBitmap(),
        grayBitmap = grayBmp.asImageBitmap(),
        glowColor = glowColor,
        byteCount = assetBmp.allocationByteCount + grayBmp.allocationByteCount,
      )
    }

    return emptyCardArt(packageName)
  }

  private fun loadBannerDrawable(packageName: String): Drawable? {
    runCatching { pm.getApplicationBanner(packageName) }.getOrNull()
      ?.takeIf(::isValidBanner)
      ?.let { return it }
    val leanbackIntent = Intent(Intent.ACTION_MAIN)
      .addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
      .setPackage(packageName)
    val resolved = runCatching { pm.queryIntentActivities(leanbackIntent, 0) }.getOrNull().orEmpty()
    for (ri in resolved) {
      val ai = ri.activityInfo ?: continue
      val comp = ComponentName(ai.packageName, ai.name)
      runCatching { pm.getActivityBanner(comp) }.getOrNull()
        ?.takeIf(::isValidBanner)
        ?.let { return it }
    }
    return null
  }

  private fun isValidBanner(drawable: Drawable): Boolean {
    val w = drawable.intrinsicWidth
    val h = drawable.intrinsicHeight
    if (w <= 0 || h <= 0) return true
    val ratio = w.toFloat() / h.toFloat()
    return ratio in BANNER_MIN_RATIO..BANNER_MAX_RATIO
  }

  private fun loadIconDrawable(packageName: String): Drawable? {
    val leanbackIntent = Intent(Intent.ACTION_MAIN)
      .addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
      .setPackage(packageName)
    val resolved = runCatching { pm.queryIntentActivities(leanbackIntent, 0) }.getOrNull().orEmpty()
    for (ri in resolved) {
      val ai = ri.activityInfo ?: continue
      val comp = ComponentName(ai.packageName, ai.name)
      runCatching { pm.getActivityIcon(comp) }.getOrNull()?.let { return it }
    }
    return runCatching { pm.getApplicationIcon(packageName) }.getOrNull()
  }

  private fun loadAssetBitmap(assetPath: String?): Bitmap? {
    if (assetPath.isNullOrBlank()) return null
    val normalized = assetPath.removePrefix("/")
    return try {
      appContext.assets.open(normalized).use { stream ->
        android.graphics.BitmapFactory.decodeStream(stream)
      }
    } catch (_: IOException) {
      null
    }
  }

  private fun renderBitmap(drawable: Drawable, width: Int, height: Int): Bitmap {
    val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val canvas = AndroidCanvas(bmp)
    drawable.setBounds(0, 0, width, height)
    drawable.draw(canvas)
    return bmp
  }

  private fun renderIconCardSample(iconBmp: Bitmap): Bitmap {
    val sample = Bitmap.createBitmap(SAMPLE_W, SAMPLE_H, Bitmap.Config.ARGB_8888)
    val canvas = AndroidCanvas(sample)
    canvas.drawColor(ICON_CARD_BG_ARGB)
    val iconDrawSize = 13f
    val left = (SAMPLE_W - iconDrawSize) * 0.5f
    val top = (SAMPLE_H - iconDrawSize) * 0.42f
    val dst = android.graphics.RectF(left, top, left + iconDrawSize, top + iconDrawSize)
    canvas.drawBitmap(iconBmp, null, dst, Paint(Paint.FILTER_BITMAP_FLAG))
    return sample
  }

  private data class DrawerMetrics(
    val brightnessMultiplier: Float,
    val glowColor: Color,
  )

  private fun analyzeBitmapForDrawer(src: Bitmap): DrawerMetrics {
    val sample = Bitmap.createScaledBitmap(src, SAMPLE_W, SAMPLE_H, true)
    val lum = measureAverageLuminance(sample)
    val glow = measureDominantGlow(sample)
    if (sample !== src) sample.recycle()
    val factor = (TARGET_LUMINANCE / max(0.05f, lum))
      .coerceIn(MIN_BRIGHTNESS, MAX_BRIGHTNESS)
    return DrawerMetrics(brightnessMultiplier = factor, glowColor = glow)
  }

  private fun measureAverageLuminance(sample: Bitmap): Float {
    val w = sample.width
    val h = sample.height
    val pixels = IntArray(w * h)
    sample.getPixels(pixels, 0, w, 0, 0, w, h)
    var lumSum = 0.0
    for (argb in pixels) {
      val r = (argb ushr 16) and 0xFF
      val g = (argb ushr 8) and 0xFF
      val b = argb and 0xFF
      lumSum += (0.2126 * r + 0.7152 * g + 0.0722 * b) / 255.0
    }
    return (lumSum / pixels.size.coerceAtLeast(1)).toFloat()
  }

  private fun measureDominantGlow(src: Bitmap): Color {
    val sample = if (src.width != SAMPLE_W || src.height != SAMPLE_H) {
      Bitmap.createScaledBitmap(src, SAMPLE_W, SAMPLE_H, true)
    } else {
      src
    }
    val w = sample.width
    val h = sample.height
    val pixels = IntArray(w * h)
    sample.getPixels(pixels, 0, w, 0, 0, w, h)
    if (sample !== src) sample.recycle()

    var rSum = 0L
    var gSum = 0L
    var bSum = 0L
    var satCount = 0
    for (argb in pixels) {
      val a = (argb ushr 24) and 0xFF
      if (a < 32) continue
      val r = (argb ushr 16) and 0xFF
      val g = (argb ushr 8) and 0xFF
      val b = argb and 0xFF
      val cm = max(r, max(g, b)) - min(r, min(g, b))
      if (cm > 60) {
        rSum += r
        gSum += g
        bSum += b
        satCount++
      }
    }
    return if (satCount > pixels.size * 0.04f) {
      val m = max(rSum, max(gSum, bSum)).coerceAtLeast(1L).toFloat()
      Color(
        red = (rSum / m).coerceIn(0f, 1f),
        green = (gSum / m).coerceIn(0f, 1f),
        blue = (bSum / m).coerceIn(0f, 1f),
        alpha = 0.32f,
      )
    } else {
      NEUTRAL_GLOW
    }
  }

  private fun createGrayAdjustedBitmap(src: Bitmap, brightnessMultiplier: Float): Bitmap {
    // Polish 37 & 59 (§8.11 & §10.1): card-resolution 8-bit luminance (ALPHA_8) copy.
    val outW = src.width.coerceAtLeast(1)
    val outH = src.height.coerceAtLeast(1)
    val l8 = GrayLuminance.bitmapToLuminanceBytes(
      src = src,
      brightness = brightnessMultiplier,
      preserveAlpha = true,
    )
    return GrayLuminance.l8PixelsToAlpha8Bitmap(outW, outH, l8)
  }

  companion object {
    private const val TAG = "DrawerArtManager"
    // §8.11 At 1080p card size (297.6 × 167.4 px); full card-res ALPHA_8 grayscale + ARGB color (~243 KiB/app)
    private const val BANNER_W = GraySizeRules.DRAWER_BANNER_WIDTH
    private const val BANNER_H = GraySizeRules.DRAWER_BANNER_HEIGHT
    private const val MIN_SAFETY_APP_COUNT = 32
    private const val SAFETY_BYTES_PER_APP = 420 * 1024
    private const val PREWARM_STEP_DELAY_MS = 30L
    private const val BANNER_MIN_RATIO = 1.6f
    private const val BANNER_MAX_RATIO = 2.0f
    private const val ICON_BMP_SIZE = GraySizeRules.DRAWER_ICON_SIZE
    private const val SAMPLE_W = 48
    private const val SAMPLE_H = 27
    private const val TARGET_LUMINANCE = 0.24f
    private const val MIN_BRIGHTNESS = 0.28f
    private const val MAX_BRIGHTNESS = 0.90f
    private const val ICON_CARD_BG_ARGB = 0xFF161616.toInt()
    val NEUTRAL_GLOW = FrameColors.Ink.copy(alpha = 0.12f)
  }
}
