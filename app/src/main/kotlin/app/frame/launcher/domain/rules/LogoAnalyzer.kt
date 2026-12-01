package app.frame.launcher.domain.rules

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.util.Log
import android.util.LruCache
import androidx.compose.ui.graphics.Color
import app.frame.launcher.data.PlatformLogoBundle
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import app.frame.launcher.ui.theme.FrameColors
import app.frame.launcher.ui.theme.pxToDp
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.readRawBytes
import io.ktor.http.isSuccess
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private const val TAG = "LogoAnalyzer"
private const val DOCK_MIN_PX = 24f
private const val DOCK_MAX_PX = 58f
private const val MAX_DISPLAY_SCALE = 1.6f
private const val MAX_INK_DENSITY_MULTIPLIER = 1.45f
private const val MAX_OPTICAL_OFFSET_FRACTION = 0.15f
private const val BANNER_WIDTH_PX = 640
private const val BANNER_DEFAULT_HEIGHT_PX = 360

enum class LogoSource {
  TMDB,
  BANNER,
  AD,
}

data class LogoProfile(
  val key: String,
  val aspectRatio: Float,
  val coverage: Float,
  val dockHeightPx: Float,
  val colorBitmap: ImageBitmap,
  val grayBitmap: ImageBitmap,
  val monoBitmap: ImageBitmap,
  val glowColor: Color,
  val twoTone: Boolean,
  val source: LogoSource = LogoSource.TMDB,
  val opticalYOffsetFraction: Float = 0f,
) {
  val dockHeightDp: Dp get() = pxToDp(dockHeightPx)
  val dockWidthDp: Dp get() = (dockHeightDp.value * aspectRatio).dp

  /** Dock box at the §9.1 size times the row's equal-ink [inkFactor] (§9.1 item 4b). */
  fun dockSizeDp(inkFactor: Float = 1f): DpSize = weightedSizeDp(scale = inkFactor)

  /** Provider-row box: "one size everywhere" (§9.1 item 4b) - exactly the dock size, ratio 1.0. */
  fun providerSizeDp(inkFactor: Float = 1f): DpSize = dockSizeDp(inkFactor)

  /**
   * §9.1 item 4b: ink area (coverage x drawn width x drawn height, design px squared) of this logo when
   * drawn at [scale] times its weighted dock height.
   */
  fun inkAreaPx(scale: Float = 1f): Float {
    val h = (dockHeightPx * scale).coerceAtLeast(1f)
    return LogoInkEqualizer.inkArea(coverage, h * aspectRatio, h)
  }

  /**
   * §9.1 item 4b: vertical offset to align the ink-weighted vertical centroid with the box centre,
   * clamped to ±15 % of [drawnHeight].
   */
  fun opticalOffsetYDp(drawnHeight: Dp): Dp =
    drawnHeight * opticalYOffsetFraction.coerceIn(-MAX_OPTICAL_OFFSET_FRACTION, MAX_OPTICAL_OFFSET_FRACTION)

  /**
   * §9.1 equal-visual-weight box dimensions, scaled by [scale] from [dockHeightPx] and
   * uniformly fitted inside optional [maxWidthPx] × [maxHeightPx] design-pixel bounds.
   */
  fun weightedSizeDp(
    scale: Float = 1f,
    maxWidthPx: Float = Float.POSITIVE_INFINITY,
    maxHeightPx: Float = Float.POSITIVE_INFINITY,
  ): DpSize {
    val rawH = (dockHeightPx * scale).coerceAtLeast(1f)
    val rawW = (rawH * aspectRatio).coerceAtLeast(1f)
    val clampScale = minOf(1f, maxWidthPx / rawW, maxHeightPx / rawH)
    return DpSize(
      width = pxToDp(rawW * clampScale),
      height = pxToDp(rawH * clampScale),
    )
  }
}

/**
 * §9.1 item 4b "Equal ink within a row": logos shown side by side are scaled so their ink area approaches
 * the row's median ink area, factor `clamp(sqrt(median / own), 0.85, 1.4)`.
 */
object LogoInkEqualizer {
  const val MIN_FACTOR = 0.85f
  const val MAX_FACTOR = 1.4f

  fun inkArea(coverage: Float, drawnWidth: Float, drawnHeight: Float): Float = coverage * drawnWidth * drawnHeight

  fun median(values: Collection<Float>): Float {
    if (values.isEmpty()) return 0f
    val sorted = values.sorted()
    val mid = sorted.size / 2
    return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2f
  }

  fun factor(median: Float, own: Float): Float {
    if (own <= 0f || median <= 0f) return 1f
    return sqrt(median / own).coerceIn(MIN_FACTOR, MAX_FACTOR)
  }

  /** Factor per key for one row of ink areas. */
  fun <K> factors(areas: Map<K, Float>): Map<K, Float> {
    val m = median(areas.values)
    return areas.mapValues { (_, own) -> factor(m, own) }
  }

  /** Factors for one row of [profiles] drawn at [scale] times their weighted dock height. */
  fun <K> rowFactors(profiles: Map<K, LogoProfile>, scale: Float = 1f): Map<K, Float> =
    factors(profiles.mapValues { (_, p) -> p.inkAreaPx(scale) })
}

/**
 * §9.1 item 4b "One size everywhere": the setup / Platforms grid draws every logo at its dock size
 * (after equal ink) times ONE grid factor, so the dock ratios between logos are kept.
 */
object LogoGridScale {
  /** Preferred card logo box ÷ dock box. */
  const val PREFERRED = 1.25f
  const val MAX_WIDTH_FRACTION = 0.74f
  const val MAX_HEIGHT_FRACTION = 0.54f

  /**
   * The single factor for the whole grid: [PREFERRED], lowered only as far as needed so the largest
   * logo (dock box sizes in design px as width to height pairs) still fits the card logo area.
   */
  fun factor(dockBoxesPx: Collection<Pair<Float, Float>>, cardWidthPx: Float, cardHeightPx: Float): Float {
    var f = PREFERRED
    for ((w, h) in dockBoxesPx) {
      if (w > 0f) f = min(f, cardWidthPx * MAX_WIDTH_FRACTION / w)
      if (h > 0f) f = min(f, cardHeightPx * MAX_HEIGHT_FRACTION / h)
    }
    return f
  }
}

@Serializable
private data class CachedLogoMeta(
  val aspectRatio: Float,
  val coverage: Float,
  val dockHeightPx: Float,
  val glowArgb: Int,
  val twoTone: Boolean,
  val sourcePath: String,
  val source: LogoSource = LogoSource.TMDB,
  val opticalYOffsetFraction: Float = 0f,
)

private sealed interface BannerExtractionResult {
  data class Success(val bitmap: Bitmap, val info: String) : BannerExtractionResult
  data class Rejected(val reason: String) : BannerExtractionResult
}

/**
 * §9.1 Logo profile (app logos):
 * - Source priority: 1. TMDB mapping → 2. Banner extraction → 3. Text name
 * - Ink bounding box (alpha > 10%) + ink-weighted vertical centroid offset (clamped ±15 %)
 * - Perceptual weight height (`clamp(51.2 * k * ar^(-0.4), 24, 58)`, `k = clamp(sqrt(0.42 / cov), 0.95, 1.45)`)
 * - Dark-surface color adaptation (high-res for `1.36×` focus scale)
 * - Monochrome version (cuts out light neutral interior on two-tone logos while preserving edge antialiasing)
 * - Dominant glow color (`glow/55%` or neutral `ink/28%`) for card lighting
 */
class LogoAnalyzer(
  private val context: Context,
  private val httpClient: HttpClient,
) {
  private val cacheDir = File(context.cacheDir, "logo_profiles_v12").apply { mkdirs() }
  private val memoryCache = LruCache<String, LogoProfile>(48)
  private val setupCardCache = ConcurrentHashMap<String, LogoProfile>()
  private val inFlight = ConcurrentHashMap<String, Deferred<LogoProfile?>>()
  private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private val json = Json { ignoreUnknownKeys = true }

  fun peekSetupCardLogo(key: String): LogoProfile? = memoryCache.get(key) ?: setupCardCache[key]

  fun clearSetupCardCache() {
    setupCardCache.clear()
  }

  fun trimMemory(action: CacheBudgetRules.RamTrimAction) {
    when (action) {
      CacheBudgetRules.RamTrimAction.NONE -> Unit
      CacheBudgetRules.RamTrimAction.FOREGROUND_TRIM_TO_WINDOW,
      CacheBudgetRules.RamTrimAction.BACKGROUND_LIGHT -> setupCardCache.clear()
      CacheBudgetRules.RamTrimAction.AGGRESSIVE_CLEAR_ALL -> {
        setupCardCache.clear()
        memoryCache.evictAll()
      }
    }
  }

  /**
   * §8.12 / §11.9 / Polish 40: decodes bundled platform logos at card size during Welcome
   * (monochrome `#F5F2EC` only, no glow blur or disk writes) so Platforms opens without a Loading flash.
   */
  suspend fun getOrDecodeBundledCardLogo(
    key: String,
    logoPath: String,
    maxCardWidthPx: Int = 240,
    maxCardHeightPx: Int = 128,
  ): LogoProfile? {
    peekSetupCardLogo(key)?.let { return it }
    val bundledBytes = PlatformLogoBundle.read(context, logoPath) ?: return null
    return withContext(Dispatchers.Default) {
      peekSetupCardLogo(key)?.let { return@withContext it }
      val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
      BitmapFactory.decodeByteArray(bundledBytes, 0, bundledBytes.size, bounds)
      var sample = 1
      while (bounds.outWidth / (sample * 2) >= maxCardWidthPx && bounds.outHeight / (sample * 2) >= maxCardHeightPx) {
        sample *= 2
      }
      val opts = BitmapFactory.Options().apply {
        inSampleSize = sample
        inPreferredConfig = Bitmap.Config.ARGB_8888
      }
      val rawBmp = BitmapFactory.decodeByteArray(bundledBytes, 0, bundledBytes.size, opts)
        ?: return@withContext null
      val bmp = if (rawBmp.config == Bitmap.Config.ARGB_8888) rawBmp else rawBmp.copy(Bitmap.Config.ARGB_8888, false)
      try {
        buildSetupCardProfile(
          key = key,
          bmp = bmp,
          maxCardWidthPx = maxCardWidthPx,
          maxCardHeightPx = maxCardHeightPx,
        )?.also { setupCardCache[key] = it }
      } finally {
        if (bmp !== rawBmp) bmp.recycle()
        rawBmp.recycle()
      }
    }
  }

  suspend fun prewarmSetupCardLogos(
    entries: List<app.frame.launcher.data.model.ProviderMapEntry>,
  ): Map<String, LogoProfile> {
    val result = linkedMapOf<String, LogoProfile>()
    for (entry in entries) {
      val lp = entry.logoPath
      if (!lp.isNullOrBlank() && PlatformLogoBundle.contains(context, lp)) {
        val profile = getOrDecodeBundledCardLogo(entry.id, lp)
        if (profile != null) {
          result[entry.id] = profile
        }
      }
    }
    return result
  }

  private fun buildSetupCardProfile(
    key: String,
    bmp: Bitmap,
    maxCardWidthPx: Int,
    maxCardHeightPx: Int,
  ): LogoProfile? {
    val w = bmp.width
    val h = bmp.height
    if (w <= 0 || h <= 0) return null
    val pixels = IntArray(w * h)
    bmp.getPixels(pixels, 0, w, 0, 0, w, h)
    val metrics = measureInkMetrics(pixels, w, h) ?: return null

    val croppedPixels = IntArray(metrics.iw * metrics.ih)
    for (y in 0 until metrics.ih) {
      System.arraycopy(pixels, (y + metrics.y0) * w + metrics.x0, croppedPixels, y * metrics.iw, metrics.iw)
    }
    val croppedSrc = Bitmap.createBitmap(croppedPixels, metrics.iw, metrics.ih, Bitmap.Config.ARGB_8888)
    val (targetW, targetH) = fitCardLogoBitmapSize(
      inkWidth = metrics.iw,
      inkHeight = metrics.ih,
      maxBoxWidthPx = maxCardWidthPx,
      maxBoxHeightPx = maxCardHeightPx,
    )
    val workingBmp = if (targetW != metrics.iw || targetH != metrics.ih) {
      downscaleStepwise(croppedSrc, targetW, targetH).also {
        if (it !== croppedSrc) croppedSrc.recycle()
      }
    } else {
      croppedSrc
    }
    val outW = workingBmp.width
    val outH = workingBmp.height
    val outPixels = IntArray(outW * outH)
    workingBmp.getPixels(outPixels, 0, outW, 0, 0, outW, outH)
    if (workingBmp !== croppedSrc) workingBmp.recycle() else if (!croppedSrc.isRecycled) croppedSrc.recycle()

    val monoPixels = IntArray(outW * outH)
    val enclosedLight = if (metrics.twoTone) enclosedLightMask(outPixels, outW, outH) else BooleanArray(0)
    for (i in outPixels.indices) {
      val argb = outPixels[i]
      val a = (argb ushr 24) and 0xFF
      val r0 = (argb ushr 16) and 0xFF
      val g0 = (argb ushr 8) and 0xFF
      val b0 = argb and 0xFF
      val luma = (0.2126f * r0 + 0.7152f * g0 + 0.0722f * b0) / 255f
      val cm = max(r0, max(g0, b0)) - min(r0, min(g0, b0))
      var monoAlpha = a.toFloat()
      if (metrics.twoTone && enclosedLight[i] && cm < 40 && luma > 0.72f) {
        monoAlpha *= (1f - (luma - 0.72f) / 0.12f).coerceIn(0f, 1f)
      }
      val maInt = monoAlpha.roundToInt().coerceIn(0, 255)
      monoPixels[i] = (maInt shl 24) or (245 shl 16) or (242 shl 8) or 236
    }
    val monoBmp = Bitmap.createBitmap(monoPixels, outW, outH, Bitmap.Config.ARGB_8888)
    monoBmp.setHasMipMap(true)
    monoBmp.prepareToDraw()
    val monoImg = monoBmp.asImageBitmap()
    return LogoProfile(
      key = key,
      aspectRatio = metrics.aspect,
      coverage = metrics.cov,
      dockHeightPx = metrics.dockHeightPx,
      colorBitmap = monoImg,
      grayBitmap = monoImg,
      monoBitmap = monoImg,
      glowColor = FrameColors.Ink,
      twoTone = metrics.twoTone,
      source = LogoSource.TMDB,
      opticalYOffsetFraction = metrics.opticalYOffsetFraction,
    )
  }

  private fun measureInkMetrics(pixels: IntArray, w: Int, h: Int): LogoInkMetrics? =
    measureLogoInkMetrics(pixels, w, h)

  suspend fun getOrAnalyze(
    key: String,
    logoPath: String?,
    packageName: String? = null,
  ): LogoProfile? {
    if (!logoPath.isNullOrBlank()) {
      return getOrAnalyzeTmdb(key, logoPath)
    }
    if (!packageName.isNullOrBlank()) {
      return getOrAnalyzeBanner(key, packageName)
    }
    return null
  }

  private suspend fun withInFlightKey(
    inFlightKey: String,
    block: suspend () -> LogoProfile?,
  ): LogoProfile? = runInFlightKey(inFlight, ioScope, inFlightKey, block)

  private suspend fun getOrAnalyzeTmdb(
    key: String,
    logoPath: String,
  ): LogoProfile? {
    memoryCache.get(key)?.let { return it }

    return withInFlightKey("tmdb:$key:$logoPath") {
      memoryCache.get(key)?.let { return@withInFlightKey it }

      val fromDisk = withContext(Dispatchers.IO) {
        readFromDisk(diskKey = key, expectedSourcePath = logoPath, profileKey = key)
      }
      if (fromDisk != null) {
        memoryCache.put(key, fromDisk)
        return@withInFlightKey fromDisk
      }

      val bundledBytes = PlatformLogoBundle.read(context, logoPath)
      val rawBytes = bundledBytes ?: withContext(Dispatchers.IO) {
        val cleanPath = logoPath.trimStart('/')
        var downloaded: ByteArray? = null
        for (size in listOf("original", "w500", "w300")) {
          val url = "https://image.tmdb.org/t/p/$size/$cleanPath"
          downloaded = runCatching {
            val response = httpClient.get(url)
            if (response.status.isSuccess()) response.readRawBytes() else null
          }.getOrNull()?.takeIf { it.isNotEmpty() }
          if (downloaded != null) break
        }
        if (downloaded == null) {
          Log.w(TAG, "Logo download failed for $key ($cleanPath)")
        }
        downloaded
      } ?: return@withInFlightKey null

      val profile = withContext(Dispatchers.Default) {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, bounds)
        var sample = 1
        while (bounds.outWidth / sample > 640 || bounds.outHeight / sample > 360) {
          sample *= 2
        }
        val opts = BitmapFactory.Options().apply {
          inSampleSize = sample
          inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val rawBmp = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, opts)
          ?: return@withContext null
        val bmp = if (rawBmp.config == Bitmap.Config.ARGB_8888) rawBmp else rawBmp.copy(Bitmap.Config.ARGB_8888, false)
        analyzeBitmap(
          key = key,
          diskKey = key,
          sourcePath = logoPath,
          bmp = bmp,
          source = LogoSource.TMDB,
        ).also {
          if (bmp !== rawBmp) bmp.recycle()
          rawBmp.recycle()
        }
      } ?: return@withInFlightKey null

      memoryCache.put(key, profile)
      profile
    }
  }

  private suspend fun getOrAnalyzeBanner(
    key: String,
    packageName: String,
  ): LogoProfile? {
    val versionCode = withContext(Dispatchers.IO) {
      runCatching {
        context.packageManager.getPackageInfo(packageName, 0).longVersionCode
      }.getOrNull()
    } ?: return null

    val diskKey = "${packageName}_$versionCode"
    val sourcePath = "banner:$packageName:$versionCode"
    val memKey = "$key@$diskKey"

    memoryCache.get(memKey)?.let { return it }

    return withInFlightKey("banner:$memKey") {
      memoryCache.get(memKey)?.let { return@withInFlightKey it }

      val adMarker = adMarkerFile(diskKey)
      val cachedCheck = withContext(Dispatchers.IO) {
        if (adMarker.exists()) return@withContext Pair(true, null)
        Pair(false, readFromDisk(diskKey = diskKey, expectedSourcePath = sourcePath, profileKey = key))
      }
      if (cachedCheck.first) {
        return@withInFlightKey null
      }
      cachedCheck.second?.let { profile ->
        memoryCache.put(memKey, profile)
        return@withInFlightKey profile
      }

      val rawBannerBmp = withContext(Dispatchers.IO) {
        val drawable = loadBannerDrawable(context.packageManager, packageName) ?: return@withContext null
        renderBannerToBitmap(drawable)
      }
      if (rawBannerBmp == null) {
        withContext(Dispatchers.IO) { writeAdMarker(adMarker, "no banner") }
        Log.i(TAG, "Banner extract [$packageName v$versionCode] -> AD (no banner)")
        return@withInFlightKey null
      }

      val extracted = withContext(Dispatchers.Default) {
        try {
          extractBannerLogo(rawBannerBmp)
        } finally {
          rawBannerBmp.recycle()
        }
      }

      when (extracted) {
        is BannerExtractionResult.Rejected -> {
          withContext(Dispatchers.IO) { writeAdMarker(adMarker, extracted.reason) }
          Log.i(TAG, "Banner extract [$packageName v$versionCode] -> AD (${extracted.reason})")
          null
        }
        is BannerExtractionResult.Success -> {
          val profile = withContext(Dispatchers.Default) {
            try {
              analyzeBitmap(
                key = key,
                diskKey = diskKey,
                sourcePath = sourcePath,
                bmp = extracted.bitmap,
                source = LogoSource.BANNER,
              )
            } finally {
              extracted.bitmap.recycle()
            }
          }
          if (profile == null) {
            withContext(Dispatchers.IO) { writeAdMarker(adMarker, "empty analysis") }
            Log.i(TAG, "Banner extract [$packageName v$versionCode] -> AD (empty analysis)")
            return@withInFlightKey null
          }
          memoryCache.put(memKey, profile)
          Log.i(TAG, "Banner extract [$packageName v$versionCode] -> BANNER (${extracted.info})")
          profile
        }
      }
    }
  }

  private fun loadBannerDrawable(pm: PackageManager, packageName: String): Drawable? {
    runCatching { pm.getApplicationBanner(packageName) }.getOrNull()?.let { return it }
    val leanbackIntent = Intent(Intent.ACTION_MAIN)
      .addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
      .setPackage(packageName)
    val resolved = runCatching { pm.queryIntentActivities(leanbackIntent, 0) }.getOrNull().orEmpty()
    for (ri in resolved) {
      val ai = ri.activityInfo ?: continue
      val comp = ComponentName(ai.packageName, ai.name)
      runCatching { pm.getActivityBanner(comp) }.getOrNull()?.let { return it }
    }
    return null
  }

  private fun renderBannerToBitmap(drawable: Drawable): Bitmap {
    val iw = drawable.intrinsicWidth
    val ih = drawable.intrinsicHeight
    val nw = BANNER_WIDTH_PX
    val nh = if (iw > 0 && ih > 0) {
      max(1, (ih.toFloat() * nw / iw.toFloat()).roundToInt())
    } else {
      BANNER_DEFAULT_HEIGHT_PX
    }
    val bmp = Bitmap.createBitmap(nw, nh, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    drawable.setBounds(0, 0, nw, nh)
    drawable.draw(canvas)
    return bmp
  }

  private fun extractBannerLogo(bmp: Bitmap): BannerExtractionResult {
    val nw = bmp.width
    val nh = bmp.height
    if (nw <= 0 || nh <= 0) return BannerExtractionResult.Rejected("empty bitmap")

    val pixels = IntArray(nw * nh)
    bmp.getPixels(pixels, 0, nw, 0, 0, nw, nh)

    return when (val core = extractBannerInk(pixels, nw, nh)) {
      is BannerInkResult.Rejected -> BannerExtractionResult.Rejected(core.reason)
      is BannerInkResult.Ink -> {
        val bw = core.x1 - core.x0 + 1
        val bh = core.y1 - core.y0 + 1
        val croppedPixels = IntArray(bw * bh)
        for (y in 0 until bh) {
          System.arraycopy(core.outPixels, (y + core.y0) * nw + core.x0, croppedPixels, y * bw, bw)
        }
        val croppedBmp = Bitmap.createBitmap(croppedPixels, bw, bh, Bitmap.Config.ARGB_8888)
        BannerExtractionResult.Success(bitmap = croppedBmp, info = core.info)
      }
    }
  }

  private fun analyzeBitmap(
    key: String,
    diskKey: String,
    sourcePath: String,
    bmp: Bitmap,
    source: LogoSource,
  ): LogoProfile? {
    val w = bmp.width
    val h = bmp.height
    if (w <= 0 || h <= 0) return null

    val pixels = IntArray(w * h)
    bmp.getPixels(pixels, 0, w, 0, 0, w, h)
    val m = measureInkMetrics(pixels, w, h) ?: return null
    val x0 = m.x0
    val y0 = m.y0
    val iw = m.iw
    val ih = m.ih
    val aspect = m.aspect
    val cov = m.cov
    val dockHeightPx = m.dockHeightPx
    val twoTone = m.twoTone
    val ink = m.ink
    val cr = m.cr
    val cg = m.cg
    val cb = m.cb
    val cw = m.cw

    val croppedPixels = IntArray(iw * ih)
    for (y in 0 until ih) {
      System.arraycopy(pixels, (y + y0) * w + x0, croppedPixels, y * iw, iw)
    }
    val croppedSrc = Bitmap.createBitmap(croppedPixels, iw, ih, Bitmap.Config.ARGB_8888)

    val minOutH = ceil(dockHeightPx * MAX_DISPLAY_SCALE).toInt().coerceAtLeast(1) * 2
    val minOutW = (minOutH * aspect).roundToInt().coerceAtLeast(1)
    // §9.1 Never upscale: keep native dimensions when source is already <= target size.
    val (outW, outH) = if (ih <= minOutH && iw <= minOutW) {
      iw to ih
    } else {
      min(iw, minOutW).coerceAtLeast(1) to min(ih, minOutH).coerceAtLeast(1)
    }

    val workingBmp = if (outW != iw || outH != ih) {
      downscaleStepwise(croppedSrc, outW, outH).also {
        if (it !== croppedSrc) croppedSrc.recycle()
      }
    } else {
      croppedSrc
    }

    val outPixels = IntArray(outW * outH)
    workingBmp.getPixels(outPixels, 0, outW, 0, 0, outW, outH)
    if (workingBmp !== croppedSrc) workingBmp.recycle() else if (!croppedSrc.isRecycled) croppedSrc.recycle()

    val colorPixels = IntArray(outW * outH)
    val grayL8Bytes = ByteArray(outW * outH)
    val monoPixels = IntArray(outW * outH)
    val enclosedLight = if (twoTone) enclosedLightMask(outPixels, outW, outH) else BooleanArray(0)

    for (i in outPixels.indices) {
      val argb = outPixels[i]
      val a = (argb ushr 24) and 0xFF
      val r0 = (argb ushr 16) and 0xFF
      val g0 = (argb ushr 8) and 0xFF
      val b0 = argb and 0xFF
      val luma = (0.2126f * r0 + 0.7152f * g0 + 0.0722f * b0) / 255f
      val cm = max(r0, max(g0, b0)) - min(r0, min(g0, b0))

      // Color variant (dark-surface adaptation rule)
      var r = r0.toFloat()
      var g = g0.toFloat()
      var b = b0.toFloat()
      if (cm < 48 && luma < 0.4f) {
        val q = 1f - luma / 0.4f
        r += (245f - r) * q
        g += (242f - g) * q
        b += (236f - b) * q
      } else if (cm >= 48 && luma < 0.5f) {
        val f = min(4f, 0.55f / max(0.04f, luma))
        r = min(255f, r * f)
        g = min(255f, g * f)
        b = min(255f, b * f)
      }
      val crInt = r.roundToInt().coerceIn(0, 255)
      val cgInt = g.roundToInt().coerceIn(0, 255)
      val cbInt = b.roundToInt().coerceIn(0, 255)
      val colorArgb = (a shl 24) or (crInt shl 16) or (cgInt shl 8) or cbInt
      colorPixels[i] = colorArgb

      // Grayscale copy (§10.1 provider logo starts monochrome in B/W state, ALPHA_8)
      grayL8Bytes[i] = GrayLuminance.argbPixelToLuminanceByte(colorArgb, preserveAlpha = true)

      // Monochrome variant (#F5F2EC; carves light neutral interior on two-tone logos with soft-edge alpha preserved)
      var monoAlpha = a.toFloat()
      if (twoTone && enclosedLight[i] && cm < 40 && luma > 0.72f) {
        monoAlpha *= (1f - (luma - 0.72f) / 0.12f).coerceIn(0f, 1f)
      }
      val maInt = monoAlpha.roundToInt().coerceIn(0, 255)
      monoPixels[i] = (maInt shl 24) or (245 shl 16) or (242 shl 8) or 236
    }

    val colorBmp = Bitmap.createBitmap(colorPixels, outW, outH, Bitmap.Config.ARGB_8888)
    val grayBmp = GrayLuminance.l8PixelsToAlpha8Bitmap(outW, outH, grayL8Bytes)
    val monoBmp = Bitmap.createBitmap(monoPixels, outW, outH, Bitmap.Config.ARGB_8888)

    val glowArgb: Int = if (cw > 0.05f * ink) {
      val rAvg = cr / cw
      val gAvg = cg / cw
      val bAvg = cb / cw
      val m = max(rAvg, max(gAvg, bAvg)).coerceAtLeast(1f)
      val gr = (rAvg / m * 255f).toInt().coerceIn(0, 255)
      val gg = (gAvg / m * 255f).toInt().coerceIn(0, 255)
      val gb = (bAvg / m * 255f).toInt().coerceIn(0, 255)
      val ga = (0.55f * 255f).roundToInt()
      (ga shl 24) or (gr shl 16) or (gg shl 8) or gb
    } else {
      val ga = (0.28f * 255f).roundToInt()
      (ga shl 24) or (245 shl 16) or (242 shl 8) or 236
    }

    colorBmp.setHasMipMap(true)
    grayBmp.setHasMipMap(true)
    monoBmp.setHasMipMap(true)
    colorBmp.prepareToDraw()
    grayBmp.prepareToDraw()
    monoBmp.prepareToDraw()

    val meta = CachedLogoMeta(
      aspectRatio = aspect,
      coverage = cov,
      dockHeightPx = dockHeightPx,
      glowArgb = glowArgb,
      twoTone = twoTone,
      sourcePath = sourcePath,
      source = source,
      opticalYOffsetFraction = m.opticalYOffsetFraction,
    )
    ioScope.launch {
      writeToDisk(
        diskKey = diskKey,
        sourcePath = sourcePath,
        colorBmp = colorBmp,
        grayW = outW,
        grayH = outH,
        grayL8Bytes = grayL8Bytes,
        monoBmp = monoBmp,
        meta = meta,
      )
    }

    return LogoProfile(
      key = key,
      aspectRatio = aspect,
      coverage = cov,
      dockHeightPx = dockHeightPx,
      colorBitmap = colorBmp.asImageBitmap(),
      grayBitmap = grayBmp.asImageBitmap(),
      monoBitmap = monoBmp.asImageBitmap(),
      glowColor = Color(glowArgb),
      twoTone = twoTone,
      source = source,
      opticalYOffsetFraction = m.opticalYOffsetFraction,
    )
  }

  private fun safeName(key: String): String = key.replace(Regex("[^a-zA-Z0-9._-]"), "_")

  private fun adMarkerFile(diskKey: String): File = File(cacheDir, "${safeName(diskKey)}.ad")

  private fun writeAdMarker(file: File, reason: String) {
    runCatching { file.writeText(reason) }
  }

  private fun readFromDisk(
    diskKey: String,
    expectedSourcePath: String,
    profileKey: String = diskKey,
  ): LogoProfile? {
    return runCatching {
      val safe = safeName(diskKey)
      val metaFile = File(cacheDir, "$safe.json")
      val colorFile = File(cacheDir, "${safe}_color.png")
      val grayFile = File(cacheDir, "${safe}_gray.l8")
      val monoFile = File(cacheDir, "${safe}_mono.png")
      if (!metaFile.exists() || !colorFile.exists() || !grayFile.exists() || !monoFile.exists()) {
        return null
      }

      val meta = json.decodeFromString<CachedLogoMeta>(metaFile.readText())
      if (meta.sourcePath != expectedSourcePath) return null

      val opts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
      val cBmp = BitmapFactory.decodeFile(colorFile.absolutePath, opts) ?: return null
      val grBmp = GrayLuminance.readL8Bitmap(grayFile) ?: return null
      val mBmp = BitmapFactory.decodeFile(monoFile.absolutePath, opts) ?: return null
      cBmp.setHasMipMap(true)
      grBmp.setHasMipMap(true)
      mBmp.setHasMipMap(true)
      cBmp.prepareToDraw()
      grBmp.prepareToDraw()
      mBmp.prepareToDraw()

      LogoProfile(
        key = profileKey,
        aspectRatio = meta.aspectRatio,
        coverage = meta.coverage,
        dockHeightPx = meta.dockHeightPx,
        colorBitmap = cBmp.asImageBitmap(),
        grayBitmap = grBmp.asImageBitmap(),
        monoBitmap = mBmp.asImageBitmap(),
        glowColor = Color(meta.glowArgb),
        twoTone = meta.twoTone,
        source = meta.source,
        opticalYOffsetFraction = meta.opticalYOffsetFraction,
      )
    }.getOrNull()
  }

  private fun writeToDisk(
    diskKey: String,
    sourcePath: String,
    colorBmp: Bitmap,
    grayW: Int,
    grayH: Int,
    grayL8Bytes: ByteArray,
    monoBmp: Bitmap,
    meta: CachedLogoMeta,
  ) {
    runCatching {
      val safe = safeName(diskKey)
      val metaFile = File(cacheDir, "$safe.json")
      val colorFile = File(cacheDir, "${safe}_color.png")
      val grayFile = File(cacheDir, "${safe}_gray.l8")
      val monoFile = File(cacheDir, "${safe}_mono.png")
      fun writePngAtomic(file: File, bmp: Bitmap) {
        val tmp = File(cacheDir, "${file.name}.tmp")
        FileOutputStream(tmp).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        if (!tmp.renameTo(file)) {
          tmp.delete()
        }
      }
      writePngAtomic(colorFile, colorBmp)
      GrayLuminance.writeL8Atomic(grayFile, grayW, grayH, grayL8Bytes)
      writePngAtomic(monoFile, monoBmp)
      val metaTmp = File(cacheDir, "${metaFile.name}.tmp")
      metaTmp.writeText(json.encodeToString(meta.copy(sourcePath = sourcePath)))
      if (!metaTmp.renameTo(metaFile)) {
        metaTmp.delete()
      }
    }.onFailure {
      Log.w(TAG, "Disk cache write failed for $diskKey: ${it.message}")
    }
  }
}

internal fun boxBlurSeparable(
  data: FloatArray,
  temp: FloatArray,
  w: Int,
  h: Int,
  radius: Int,
) {
  val window = radius * 2 + 1
  val inv = 1f / window.toFloat()

  for (y in 0 until h) {
    val row = y * w
    var acc = 0f
    for (dx in -radius..radius) {
      val sx = dx.coerceIn(0, w - 1)
      acc += data[row + sx]
    }
    for (x in 0 until w) {
      temp[row + x] = acc * inv
      val remX = (x - radius).coerceIn(0, w - 1)
      val addX = (x + radius + 1).coerceIn(0, w - 1)
      acc += data[row + addX] - data[row + remX]
    }
  }

  for (x in 0 until w) {
    var acc = 0f
    for (dy in -radius..radius) {
      val sy = dy.coerceIn(0, h - 1)
      acc += temp[sy * w + x]
    }
    for (y in 0 until h) {
      data[y * w + x] = acc * inv
      val remY = (y - radius).coerceIn(0, h - 1)
      val addY = (y + radius + 1).coerceIn(0, h - 1)
      acc += temp[addY * w + x] - temp[remY * w + x]
    }
  }
}

/**
 * §9.1 Computes progressive downscale steps so every step shrinks by at most 2×
 * before one final filtered step to `(dstW, dstH)`. Returns empty if no downscaling
 * is needed (`srcW <= dstW && srcH <= dstH` — never upscales).
 */
internal fun fitCardLogoBitmapSize(
  inkWidth: Int,
  inkHeight: Int,
  maxBoxWidthPx: Int,
  maxBoxHeightPx: Int,
): Pair<Int, Int> {
  val w = inkWidth.coerceAtLeast(1)
  val h = inkHeight.coerceAtLeast(1)
  val maxW = maxBoxWidthPx.coerceAtLeast(1)
  val maxH = maxBoxHeightPx.coerceAtLeast(1)
  val scale = minOf(1f, maxW.toFloat() / w.toFloat(), maxH.toFloat() / h.toFloat())
  val targetW = (w * scale).roundToInt().coerceIn(1, maxW)
  val targetH = (h * scale).roundToInt().coerceIn(1, maxH)
  return targetW to targetH
}

internal fun computeDownscaleSteps(
  srcW: Int,
  srcH: Int,
  dstW: Int,
  dstH: Int,
): List<Pair<Int, Int>> {
  if (srcW <= 0 || srcH <= 0 || dstW <= 0 || dstH <= 0) return emptyList()
  if (srcW <= dstW && srcH <= dstH) return emptyList()
  val targetW = min(srcW, dstW).coerceAtLeast(1)
  val targetH = min(srcH, dstH).coerceAtLeast(1)
  if (srcW == targetW && srcH == targetH) return emptyList()

  val steps = mutableListOf<Pair<Int, Int>>()
  var curW = srcW
  var curH = srcH
  while (curW > targetW * 2 || curH > targetH * 2) {
    curW = max(targetW, (curW + 1) / 2)
    curH = max(targetH, (curH + 1) / 2)
    steps += curW to curH
  }
  if (curW != targetW || curH != targetH) {
    steps += targetW to targetH
  }
  return steps
}

internal fun downscaleStepwise(
  src: Bitmap,
  dstW: Int,
  dstH: Int,
): Bitmap {
  val steps = computeDownscaleSteps(src.width, src.height, dstW, dstH)
  if (steps.isEmpty()) return src
  var cur = src
  for ((stepW, stepH) in steps) {
    val next = Bitmap.createScaledBitmap(cur, stepW, stepH, true)
    if (cur !== src && cur !== next) {
      cur.recycle()
    }
    cur = next
  }
  return cur
}

internal data class LogoInkMetrics(
  val x0: Int,
  val y0: Int,
  val iw: Int,
  val ih: Int,
  val aspect: Float,
  val cov: Float,
  val dockHeightPx: Float,
  val twoTone: Boolean,
  val ink: Float,
  val cr: Float,
  val cg: Float,
  val cb: Float,
  val cw: Float,
  val opticalYOffsetFraction: Float,
)

/**
 * §9.1 & §9.1 item 4b: scans ARGB pixels for the ink bounding box, coverage-weighted height,
 * and alpha-weighted vertical centroid offset (positive shifts down when ink sits high).
 */
internal fun measureLogoInkMetrics(pixels: IntArray, w: Int, h: Int): LogoInkMetrics? {
  if (w <= 0 || h <= 0 || pixels.size < w * h) return null
  var x0 = w
  var y0 = h
  var x1 = -1
  var y1 = -1
  var ink = 0f
  var inkY = 0f
  var cr = 0f
  var cg = 0f
  var cb = 0f
  var cw = 0f
  var light = 0f
  var other = 0f

  for (y in 0 until h) {
    val rowOffset = y * w
    for (x in 0 until w) {
      val argb = pixels[rowOffset + x]
      val a = (argb ushr 24) and 0xFF
      val al = a / 255f
      if (al < 0.1f) continue

      if (x < x0) x0 = x
      if (x > x1) x1 = x
      if (y < y0) y0 = y
      if (y > y1) y1 = y
      ink += al
      inkY += (y + 0.5f) * al

      val r = (argb ushr 16) and 0xFF
      val g = (argb ushr 8) and 0xFF
      val b = argb and 0xFF
      val luma = (0.2126f * r + 0.7152f * g + 0.0722f * b) / 255f
      val cm = max(r, max(g, b)) - min(r, min(g, b))
      if (cm > 60) {
        cr += r * al
        cg += g * al
        cb += b * al
        cw += al
      }
      if (cm < 40 && luma > 0.8f) {
        light += al
      } else {
        other += al
      }
    }
  }

  if (ink <= 0f || x1 < x0 || y1 < y0) return null
  val iw = x1 - x0 + 1
  val ih = y1 - y0 + 1
  val aspect = iw.toFloat() / ih.toFloat()
  val cov = ink / (iw * ih).toFloat()
  val k = sqrt(0.42f / max(0.05f, cov)).coerceIn(0.95f, MAX_INK_DENSITY_MULTIPLIER)
  val dockHeightPx = (51.2f * k * aspect.pow(-0.4f)).coerceIn(DOCK_MIN_PX, DOCK_MAX_PX)
  val twoTone = light > 0.08f * ink && other > 0.25f * ink
  val centroidInBox = (inkY / ink) - y0.toFloat()
  val centroidFraction = centroidInBox / ih.toFloat()
  val opticalYOffsetFraction = (0.5f - centroidFraction).coerceIn(
    -MAX_OPTICAL_OFFSET_FRACTION,
    MAX_OPTICAL_OFFSET_FRACTION,
  )
  return LogoInkMetrics(
    x0 = x0,
    y0 = y0,
    iw = iw,
    ih = ih,
    aspect = aspect,
    cov = cov,
    dockHeightPx = dockHeightPx,
    twoTone = twoTone,
    ink = ink,
    cr = cr,
    cg = cg,
    cb = cb,
    cw = cw,
    opticalYOffsetFraction = opticalYOffsetFraction,
  )
}

/**
 * §9.1 item 4: marks the light-neutral pixels (`cm < 40`, `luma > 0.72`) that belong to an **enclosed** light
 * region — a 4-connected component of such pixels that touches neither the image border nor a transparent
 * pixel (alpha < 10 %). Only these are cut out of the single-colour logo; light parts that reach the outside
 * (Disney+'s arc top) are part of the shape and stay ink.
 */
internal fun enclosedLightMask(pixels: IntArray, w: Int, h: Int): BooleanArray {
  val n = w * h
  val result = BooleanArray(n)
  if (w <= 0 || h <= 0 || pixels.size < n) return result
  val isLight = BooleanArray(n)
  val isTransparent = BooleanArray(n)
  for (i in 0 until n) {
    val argb = pixels[i]
    val a = (argb ushr 24) and 0xFF
    if (a < 26) {
      isTransparent[i] = true
      continue
    }
    val r = (argb ushr 16) and 0xFF
    val g = (argb ushr 8) and 0xFF
    val b = argb and 0xFF
    val luma = (0.2126f * r + 0.7152f * g + 0.0722f * b) / 255f
    val cm = max(r, max(g, b)) - min(r, min(g, b))
    isLight[i] = cm < 40 && luma > 0.72f
  }
  val visited = BooleanArray(n)
  val stack = IntArray(n)
  val component = IntArray(n)
  for (start in 0 until n) {
    if (!isLight[start] || visited[start]) continue
    var sp = 0
    var count = 0
    var touchesOutside = false
    stack[sp++] = start
    visited[start] = true
    while (sp > 0) {
      val p = stack[--sp]
      component[count++] = p
      val x = p % w
      val y = p / w
      if (x == 0 || y == 0 || x == w - 1 || y == h - 1) touchesOutside = true
      // 4-neighbours
      if (x > 0) {
        val q = p - 1
        if (isTransparent[q]) touchesOutside = true else if (isLight[q] && !visited[q]) { visited[q] = true; stack[sp++] = q }
      }
      if (x < w - 1) {
        val q = p + 1
        if (isTransparent[q]) touchesOutside = true else if (isLight[q] && !visited[q]) { visited[q] = true; stack[sp++] = q }
      }
      if (y > 0) {
        val q = p - w
        if (isTransparent[q]) touchesOutside = true else if (isLight[q] && !visited[q]) { visited[q] = true; stack[sp++] = q }
      }
      if (y < h - 1) {
        val q = p + w
        if (isTransparent[q]) touchesOutside = true else if (isLight[q] && !visited[q]) { visited[q] = true; stack[sp++] = q }
      }
    }
    if (!touchesOutside) {
      for (k in 0 until count) result[component[k]] = true
    }
  }
  return result
}

internal sealed interface BannerInkResult {
  class Ink(
    val outPixels: IntArray,
    val x0: Int,
    val y0: Int,
    val x1: Int,
    val y1: Int,
    val info: String,
  ) : BannerInkResult

  data class Rejected(val reason: String) : BannerInkResult
}

private fun medianOfSorted(values: IntArray, count: Int): Float {
  if (count <= 0) return 0f
  java.util.Arrays.sort(values, 0, count)
  return (values[(count - 1) / 2] + values[count / 2]) * 0.5f
}

/** Truncated-window box blur of a profile (3 channels interleaved: n * 3 floats). */
private fun blurProfile(profile: FloatArray, n: Int, radius: Int): FloatArray {
  if (radius <= 0 || n <= 1) return profile
  val out = FloatArray(profile.size)
  for (c in 0 until 3) {
    val prefix = DoubleArray(n + 1)
    for (i in 0 until n) prefix[i + 1] = prefix[i] + profile[i * 3 + c]
    for (i in 0 until n) {
      val lo = max(0, i - radius)
      val hi = min(n - 1, i + radius)
      out[i * 3 + c] = ((prefix[hi + 1] - prefix[lo]) / (hi - lo + 1)).toFloat()
    }
  }
  return out
}

/**
 * Per-position colour profile of one edge strip: for every position along the side, the per-channel median of the
 * strip pixels across its depth (opaque pixels only when most of them are opaque), then smoothed along the side.
 * [alongIsX] true = top/bottom strip (position = x); [fromStart] true = top/left strip.
 */
private fun edgeProfile(
  pixels: IntArray,
  w: Int,
  h: Int,
  depth: Int,
  alongIsX: Boolean,
  fromStart: Boolean,
): FloatArray {
  val n = if (alongIsX) w else h
  val profile = FloatArray(n * 3)
  val rs = IntArray(depth)
  val gs = IntArray(depth)
  val bs = IntArray(depth)
  val ra = IntArray(depth)
  val ga = IntArray(depth)
  val ba = IntArray(depth)
  for (i in 0 until n) {
    var cAll = 0
    var cOpaque = 0
    for (d in 0 until depth) {
      val across = if (fromStart) d else (if (alongIsX) h else w) - 1 - d
      val x = if (alongIsX) i else across
      val y = if (alongIsX) across else i
      val argb = pixels[y * w + x]
      val r = (argb ushr 16) and 0xFF
      val g = (argb ushr 8) and 0xFF
      val b = argb and 0xFF
      ra[cAll] = r
      ga[cAll] = g
      ba[cAll] = b
      cAll++
      if (((argb ushr 24) and 0xFF) / 255f > 0.5f) {
        rs[cOpaque] = r
        gs[cOpaque] = g
        bs[cOpaque] = b
        cOpaque++
      }
    }
    if (cOpaque * 2 > cAll) {
      profile[i * 3] = medianOfSorted(rs, cOpaque)
      profile[i * 3 + 1] = medianOfSorted(gs, cOpaque)
      profile[i * 3 + 2] = medianOfSorted(bs, cOpaque)
    } else {
      profile[i * 3] = medianOfSorted(ra, cAll)
      profile[i * 3 + 1] = medianOfSorted(ga, cAll)
      profile[i * 3 + 2] = medianOfSorted(ba, cAll)
    }
  }
  return blurProfile(profile, n, max(1, (n * 0.02f).roundToInt()))
}

/**
 * The banner's ground as a smooth surface (3 floats per pixel): the four edge-strip profiles are blended with a
 * bilinear Coons patch. A flat ground yields that flat colour everywhere.
 */
internal fun bannerGroundSurface(pixels: IntArray, w: Int, h: Int, bx: Int, by: Int): FloatArray {
  val top = edgeProfile(pixels, w, h, by, alongIsX = true, fromStart = true)
  val bottom = edgeProfile(pixels, w, h, by, alongIsX = true, fromStart = false)
  val left = edgeProfile(pixels, w, h, bx, alongIsX = false, fromStart = true)
  val right = edgeProfile(pixels, w, h, bx, alongIsX = false, fromStart = false)

  fun corner(a: FloatArray, ia: Int, b: FloatArray, ib: Int, c: Int): Float =
    (a[ia * 3 + c] + b[ib * 3 + c]) * 0.5f

  val tl = FloatArray(3) { corner(top, 0, left, 0, it) }
  val tr = FloatArray(3) { corner(top, w - 1, right, 0, it) }
  val bl = FloatArray(3) { corner(bottom, 0, left, h - 1, it) }
  val br = FloatArray(3) { corner(bottom, w - 1, right, h - 1, it) }

  val surface = FloatArray(w * h * 3)
  val du = if (w > 1) 1f / (w - 1) else 0f
  val dv = if (h > 1) 1f / (h - 1) else 0f
  for (y in 0 until h) {
    val v = y * dv
    for (x in 0 until w) {
      val u = x * du
      val o = (y * w + x) * 3
      for (c in 0 until 3) {
        val coons = (1f - v) * top[x * 3 + c] + v * bottom[x * 3 + c] +
          (1f - u) * left[y * 3 + c] + u * right[y * 3 + c] -
          ((1f - u) * (1f - v) * tl[c] + u * (1f - v) * tr[c] + (1f - u) * v * bl[c] + u * v * br[c])
        surface[o + c] = coons
      }
    }
  }
  return surface
}

/** Pure core of the banner extraction (design 9.1, source order 2): ground surface, calm test, alpha, quality checks. */
internal fun extractBannerInk(pixels: IntArray, nw: Int, nh: Int): BannerInkResult {
  if (nw <= 0 || nh <= 0) return BannerInkResult.Rejected("empty bitmap")

  val bx = max(1, (nw * 0.04f).roundToInt())
  val by = max(1, (nh * 0.04f).roundToInt())
  if (bx * 2 > nw || by * 2 > nh) return BannerInkResult.Rejected("no border")

  val ground = bannerGroundSurface(pixels, nw, nh, bx, by)

  var borderCount = 0
  var calmCount = 0
  for (y in 0 until nh) {
    val isRowBorder = y < by || y >= nh - by
    val rowOffset = y * nw
    for (x in 0 until nw) {
      if (!isRowBorder && x >= bx && x < nw - bx) continue
      val argb = pixels[rowOffset + x]
      val own = ((argb ushr 24) and 0xFF) / 255f
      val o = (rowOffset + x) * 3
      val dr = ((argb ushr 16) and 0xFF) - ground[o]
      val dg = ((argb ushr 8) and 0xFF) - ground[o + 1]
      val db = (argb and 0xFF) - ground[o + 2]
      val dist = sqrt(dr * dr + dg * dg + db * db)
      borderCount++
      if (dist < 40f || own < 0.1f) calmCount++
    }
  }
  if (borderCount == 0) return BannerInkResult.Rejected("no border")
  val calm = calmCount.toFloat() / borderCount.toFloat()
  if (calm < 0.85f) {
    return BannerInkResult.Rejected("border not calm (${(calm * 100f).toInt()}%)")
  }

  val outPixels = IntArray(nw * nh)
  var x0 = nw
  var y0 = nh
  var x1 = -1
  var y1 = -1
  var inkPixels = 0

  for (y in 0 until nh) {
    val rowOffset = y * nw
    for (x in 0 until nw) {
      val idx = rowOffset + x
      val argb = pixels[idx]
      val own = ((argb ushr 24) and 0xFF) / 255f
      val r = (argb ushr 16) and 0xFF
      val g = (argb ushr 8) and 0xFF
      val b = argb and 0xFF
      val o = idx * 3
      val dr = r - ground[o]
      val dg = g - ground[o + 1]
      val db = b - ground[o + 2]
      val dist = sqrt(dr * dr + dg * dg + db * db)
      val t = ((dist - 30f) / 60f).coerceIn(0f, 1f)
      val alpha = t * t * (3f - 2f * t) * own
      val aInt = (alpha * 255f).toInt().coerceIn(0, 255)
      outPixels[idx] = (aInt shl 24) or (r shl 16) or (g shl 8) or b
      if (alpha > 0.1f) {
        inkPixels++
        if (x < x0) x0 = x
        if (x > x1) x1 = x
        if (y < y0) y0 = y
        if (y > y1) y1 = y
      }
    }
  }

  if (inkPixels == 0 || x1 < x0 || y1 < y0) {
    return BannerInkResult.Rejected("no ink")
  }
  if (x0 < 2 || y0 < 2 || x1 > nw - 3 || y1 > nh - 3) {
    return BannerInkResult.Rejected("bounds touch edge")
  }
  val bw = x1 - x0 + 1
  val bh = y1 - y0 + 1
  val cov = inkPixels.toFloat() / (bw * bh).toFloat()
  val area = (bw * bh).toFloat() / (nw * nh).toFloat()
  if (cov < 0.08f || cov > 0.70f) {
    return BannerInkResult.Rejected("coverage ${(cov * 100f).toInt()}%")
  }
  if (area < 0.03f || area > 0.70f) {
    return BannerInkResult.Rejected("bounds area ${(area * 100f).toInt()}%")
  }
  return BannerInkResult.Ink(
    outPixels = outPixels,
    x0 = x0,
    y0 = y0,
    x1 = x1,
    y1 = y1,
    info = "coverage ${(cov * 100f).toInt()}% area ${(area * 100f).toInt()}%",
  )
}

/**
 * Deduplicates in-flight work by [inFlightKey] on [scope] without registering
 * `invokeOnCompletion` inside `ConcurrentHashMap.computeIfAbsent` (which throws
 * `IllegalStateException: Recursive update` if the job completes synchronously).
 */
internal suspend fun <V> runInFlightKey(
  inFlight: ConcurrentHashMap<String, Deferred<V?>>,
  scope: CoroutineScope,
  inFlightKey: String,
  block: suspend () -> V?,
): V? {
  // Polish 68: run analysis on the singleton ioScope so cancelling one caller's LaunchedEffect
  // never aborts an in-flight decode or poisons concurrent waiters with null (-> logoNoneIds).
  var created: Deferred<V?>? = null
  val deferred = inFlight.computeIfAbsent(inFlightKey) {
    scope.async(start = CoroutineStart.LAZY) {
      try {
        block()
      } catch (ce: kotlinx.coroutines.CancellationException) {
        throw ce
      } catch (_: Throwable) {
        null
      }
    }.also { created = it }
  }
  val job = created
  if (job != null && job === deferred) {
    job.invokeOnCompletion { inFlight.remove(inFlightKey, job) }
    job.start()
  }
  return deferred.await()
}
