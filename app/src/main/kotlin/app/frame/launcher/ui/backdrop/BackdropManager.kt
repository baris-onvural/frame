package app.frame.launcher.ui.backdrop

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.util.Log
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import app.frame.launcher.data.LocalImageSource
import app.frame.launcher.data.TmdbImages
import app.frame.launcher.domain.rules.CacheBudgetRules
import app.frame.launcher.domain.rules.GrayLuminance
import app.frame.launcher.domain.rules.GraySizeRules
import app.frame.launcher.domain.rules.LocalImageUriRules
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.get
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private const val TAG = "BackdropManager"
private const val COLOR_MAX_W = GraySizeRules.FULLSCREEN_WIDTH
private const val COLOR_MAX_H = GraySizeRules.FULLSCREEN_HEIGHT
private const val GRAY_W = GraySizeRules.FULLSCREEN_WIDTH
private const val GRAY_H = GraySizeRules.FULLSCREEN_HEIGHT
private const val MAX_MEMORY_SLOTS = 3 // §11.6: At most 3 color (1920×1080) + 3 grayscale (1920×1080 ALPHA_8)

data class BackdropAssets(
  val path: String,
  val color: ImageBitmap,
  val grayscale: ImageBitmap?,
  val hadPrebuiltGrayOnLoad: Boolean,
)

data class OwnImageAssets(
  val key: String,
  val color: ImageBitmap,
  val grayscale: ImageBitmap?,
  val aspectRatio: Float,
  val hadPrebuiltGrayOnLoad: Boolean,
)

/**
 * §10.1 & §11.6 Backdrop image manager:
 * - Maintains both 1920×1080 color and 1920×1080 8-bit luminance (`ALPHA_8`) grayscale copies for
 *   dual-layer opacity develop.
 * - Grayscale copy is generated and disk-cached (`.l8`) in background; if not yet ready, the color
 *   image is returned immediately so the user never waits.
 * - Memory budget (§11.6): keeps at most 3 color + 3 grayscale images in memory.
 */
class BackdropManager(
  private val context: Context,
  private val httpClient: HttpClient,
) {
  private val colorDir = File(context.cacheDir, "backdrop_color").apply { mkdirs() }
  private val grayDir = File(context.cacheDir, "backdrop_bw_v2").apply { mkdirs() }
  private val ownImageDir = File(context.cacheDir, "own_images").apply { mkdirs() }
  private val ownGrayDir = File(context.cacheDir, "own_images_bw_v2").apply { mkdirs() }
  private val tileDir = File(context.cacheDir, "tile_w780").apply { mkdirs() }

  private val colorMemory = BoundedWindowSlots<ImageBitmap>(MAX_MEMORY_SLOTS)
  private val grayMemory = BoundedWindowSlots<ImageBitmap>(MAX_MEMORY_SLOTS)
  private val ownImageMemory = LruCache<String, OwnImageAssets>(2)
  private val tileMemory = LruCache<String, ImageBitmap>(16)

  private val loadMutex = Mutex()
  private val ownImageMutex = Mutex()
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private val _cacheVersion = MutableStateFlow(0)
  val cacheVersion: StateFlow<Int> = _cacheVersion.asStateFlow()
  private var windowJob: Job? = null
  @Volatile private var activeWindowSet: Set<String>? = null
  @Volatile private var primaryWindowPath: String? = null

  data class DiskPrepResult(
    val prepared: Boolean,
    val usedNetwork: Boolean,
  )

  fun isColorCached(path: String): Boolean {
    if (path.isBlank()) return false
    return colorMemory.get(path) != null || colorFile(path).let { it.isFile && it.length() > 0L }
  }

  fun hasAnyCachedBackdropFast(): Boolean {
    return colorMemory.size() > 0 || (colorDir.list()?.isNotEmpty() == true)
  }

  fun peekGrayscale(path: String): ImageBitmap? {
    grayMemory.get(path)?.let { return it }
    return null
  }

  fun isGrayscaleReady(path: String): Boolean {
    if (path.isBlank()) return false
    return grayMemory.get(path) != null || grayFile(path).exists()
  }

  fun isBackdropInMemory(path: String, requireGrayscale: Boolean = true): Boolean {
    if (path.isBlank()) return false
    return colorMemory.get(path) != null && (!requireGrayscale || grayMemory.get(path) != null)
  }

  fun peekOwnImageInMemory(
    url: String,
    centerCropAspectRatio: Float? = null,
    requireGrayscale: Boolean = true,
  ): OwnImageAssets? {
    if (url.isBlank()) return null
    val cached = ownImageMemory.get(ownImageCacheKey(url, centerCropAspectRatio)) ?: return null
    return if (!requireGrayscale || cached.grayscale != null) cached else null
  }

  fun isOwnImageInMemory(
    url: String,
    centerCropAspectRatio: Float? = null,
    requireGrayscale: Boolean = true,
  ): Boolean = peekOwnImageInMemory(url, centerCropAspectRatio, requireGrayscale) != null

  fun isOwnImageAssetsFor(
    assets: OwnImageAssets?,
    url: String?,
    centerCropAspectRatio: Float? = null,
  ): Boolean = assets != null && !url.isNullOrBlank() && assets.key == ownImageCacheKey(url, centerCropAspectRatio)

  private fun putColorInMemory(path: String, img: ImageBitmap) {
    val allowed = activeWindowSet
    if (allowed == null || path in allowed) {
      colorMemory.put(path, img)
    }
  }

  private fun putGrayInMemory(path: String, img: ImageBitmap) {
    val allowed = activeWindowSet
    if (allowed == null || path in allowed) {
      grayMemory.put(path, img)
    }
  }

  suspend fun loadBackdrop(
    path: String,
    requireGrayscale: Boolean = false,
    allowNetwork: Boolean = true,
    onGrayscaleReady: ((ImageBitmap) -> Unit)? = null,
  ): BackdropAssets? {
    if (path.isBlank()) return null

    val memColor = colorMemory.get(path)
    val memGray = grayMemory.get(path)
    if (memColor != null) {
      if (memGray != null) {
        return BackdropAssets(
          path = path,
          color = memColor,
          grayscale = memGray,
          hadPrebuiltGrayOnLoad = true,
        )
      }
      // If evicted from memory, read the grayscale copy quickly from disk
      val diskGray = withContext(Dispatchers.IO) { readGrayBitmap(grayFile(path)) }?.also {
        putGrayInMemory(path, it)
      }
      if (diskGray != null) {
        return BackdropAssets(
          path = path,
          color = memColor,
          grayscale = diskGray,
          hadPrebuiltGrayOnLoad = true,
        )
      }
    }

    return loadMutex.withLock {
      currentCoroutineContext().ensureActive()
      val existingColor = colorMemory.get(path)
      val existingGray = grayMemory.get(path) ?: withContext(Dispatchers.IO) {
        readGrayBitmap(grayFile(path))?.also { putGrayInMemory(path, it) }
      }
      if (existingColor != null) {
        if (existingGray == null) {
          if (requireGrayscale) {
            val syncGray = generateAndCacheGrayscaleFromDiskOrDownload(path, allowNetwork = allowNetwork)
            return@withLock BackdropAssets(
              path = path,
              color = existingColor,
              grayscale = syncGray,
              hadPrebuiltGrayOnLoad = syncGray != null,
            )
          }
          scheduleGrayGeneration(path, onGrayscaleReady)
        }
        return@withLock BackdropAssets(
          path = path,
          color = existingColor,
          grayscale = existingGray,
          hadPrebuiltGrayOnLoad = existingGray != null,
        )
      }

      val colorBmp = loadOrDownloadColorBitmap(path, allowNetwork = allowNetwork) ?: return@withLock null
      colorBmp.prepareToDraw()
      val colorImg = colorBmp.asImageBitmap()
      putColorInMemory(path, colorImg)

      val diskGray = existingGray ?: withContext(Dispatchers.IO) {
        readGrayBitmap(grayFile(path))?.also { putGrayInMemory(path, it) }
      }

      val resolvedGray = when {
        diskGray != null -> diskGray
        requireGrayscale -> withContext(Dispatchers.Default) {
          buildAndSaveGrayscale(path, colorBmp)?.also { putGrayInMemory(path, it) }
        }
        else -> {
          // Grayscale not ready yet -> do not block color mode; generate 1920×1080 ALPHA_8 grayscale in background
          scheduleGrayGenerationFromBitmap(path, colorBmp, onGrayscaleReady)
          null
        }
      }

      BackdropAssets(
        path = path,
        color = colorImg,
        grayscale = resolvedGray,
        hadPrebuiltGrayOnLoad = diskGray != null || (requireGrayscale && resolvedGray != null),
      )
    }
  }

  private suspend fun generateAndCacheGrayscaleFromDiskOrDownload(
    path: String,
    allowNetwork: Boolean = true,
  ): ImageBitmap? {
    val src = withContext(Dispatchers.IO) {
      val cFile = colorFile(path)
      val opts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
      (if (cFile.exists()) BitmapFactory.decodeFile(cFile.absolutePath, opts) else null)
        ?: if (allowNetwork) loadOrDownloadColorBitmap(path, allowNetwork = true) else null
    } ?: return null
    return try {
      withContext(Dispatchers.Default) {
        buildAndSaveGrayscale(path, src)?.also { putGrayInMemory(path, it) }
      }
    } finally {
      src.recycle()
    }
  }

  /**
   * §11.6 & §11.10 Memory window: holds at most 3 color (1920×1080) + 3 gray (1920×1080, ALPHA_8)
   * images around the current focus (focused ± 1 in row, or focused app items 1–2 + dock neighbours'
   * first items with dock open), evicting entries outside the window immediately.
   */
  fun updateMemoryWindow(
    windowPaths: List<String>,
    requireGrayscale: Boolean = true,
    allowNetwork: Boolean = true,
  ) {
    val targets = windowPaths.filter { it.isNotBlank() }.distinct().take(MAX_MEMORY_SLOTS)
    val keepSet = targets.toSet()
    activeWindowSet = keepSet
    primaryWindowPath = targets.firstOrNull()
    colorMemory.evictOutside(keepSet)
    grayMemory.evictOutside(keepSet)
    windowJob?.cancel()
    if (targets.isEmpty()) return
    windowJob = scope.launch {
      for (p in targets) {
        currentCoroutineContext().ensureActive()
        val hasColor = colorMemory.get(p) != null
        val hasGray = !requireGrayscale || grayMemory.get(p) != null
        if (!hasColor || !hasGray) {
          runCatching { loadBackdrop(path = p, requireGrayscale = requireGrayscale, allowNetwork = allowNetwork) }
        }
      }
    }
  }

  fun memoryWindowSnapshot(): Pair<Set<String>, Set<String>> =
    colorMemory.keys() to grayMemory.keys()

  fun clearSearchTiles() {
    tileMemory.evictAll()
  }

  /**
   * §11.6 Graduated RAM trim:
   * - [CacheBudgetRules.RamTrimAction.FOREGROUND_TRIM_TO_WINDOW]: drops transient tile cache and
   *   anything outside the active focus window (§11.10), keeping the active frame and neighbours.
   * - [CacheBudgetRules.RamTrimAction.BACKGROUND_LIGHT]: clears transient caches and neighbor slots,
   *   keeping only the focused frame so returning Home is instant.
   * - [CacheBudgetRules.RamTrimAction.AGGRESSIVE_CLEAR_ALL]: drops all in-memory bitmaps (reloaded from disk).
   */
  fun trimMemory(action: CacheBudgetRules.RamTrimAction) {
    when (action) {
      CacheBudgetRules.RamTrimAction.NONE -> Unit
      CacheBudgetRules.RamTrimAction.FOREGROUND_TRIM_TO_WINDOW -> {
        tileMemory.evictAll()
        val keep = activeWindowSet ?: primaryWindowPath?.let(::setOf).orEmpty()
        colorMemory.evictOutside(keep)
        grayMemory.evictOutside(keep)
      }
      CacheBudgetRules.RamTrimAction.BACKGROUND_LIGHT -> {
        windowJob?.cancel()
        tileMemory.evictAll()
        ownImageMemory.evictAll()
        val keep = primaryWindowPath?.let(::setOf).orEmpty()
        colorMemory.evictOutside(keep)
        grayMemory.evictOutside(keep)
      }
      CacheBudgetRules.RamTrimAction.AGGRESSIVE_CLEAR_ALL -> {
        windowJob?.cancel()
        colorMemory.clear()
        grayMemory.clear()
        ownImageMemory.evictAll()
        tileMemory.evictAll()
      }
    }
  }

  /**
   * §11.10 Disk check (no decode, no network): true when display-size color (1920×1080) and,
   * when [includeGray] is true, grayscale (1920×1080 `.l8`) files are present on disk.
   */
  fun isPreparedOnDisk(path: String, includeGray: Boolean = true): Boolean {
    if (path.isBlank()) return true
    val cFile = colorFile(path)
    if (!cFile.isFile || cFile.length() <= 0L) return false
    if (!includeGray) return true
    val gFile = grayFile(path)
    return gFile.isFile && gFile.length() > 0L
  }

  /**
   * §11.10 Background disk preparation without polluting the §11.6 memory window.
   * Never decodes full images into memory beyond scaling needs; recycles bitmaps immediately.
   */
  suspend fun prepareOnDisk(
    path: String,
    withDownloadPermit: suspend (suspend () -> ByteArray?) -> ByteArray?,
    withDecodePermit: suspend (suspend () -> Boolean) -> Boolean,
    includeGray: Boolean = true,
  ): DiskPrepResult {
    if (path.isBlank()) return DiskPrepResult(prepared = false, usedNetwork = false)
    val cFile = colorFile(path)
    val gFile = grayFile(path)
    val hasColor = cFile.isFile && cFile.length() > 0L
    val hasGray = !includeGray || (gFile.isFile && gFile.length() > 0L)
    if (hasColor && hasGray) {
      return DiskPrepResult(prepared = false, usedNetwork = false)
    }

    if (hasColor) {
      val ok = withDecodePermit {
        withContext(Dispatchers.Default) {
          val opts = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
          }
          val src = BitmapFactory.decodeFile(cFile.absolutePath, opts) ?: return@withContext false
          try {
            saveGrayscaleBitmapToDisk(gFile, src)
          } finally {
            src.recycle()
          }
        }
      }
      return DiskPrepResult(prepared = ok, usedNetwork = false)
    }

    val isLocalUri = path.startsWith("content://") || path.startsWith("file://")
    val bytes = if (isLocalUri) {
      fetchRawImageBytes(urlOrPath = path, httpUrl = path, logTag = "Prep backdrop local")
    } else {
      withDownloadPermit {
        fetchRawImageBytes(
          urlOrPath = path,
          httpUrl = TmdbImages.url(path, "original"),
          logTag = "Prep backdrop download",
        )
      }
    } ?: return DiskPrepResult(prepared = false, usedNetwork = !isLocalUri)

    val ok = withDecodePermit {
      withContext(Dispatchers.Default) {
        currentCoroutineContext().ensureActive()
        val fitted = decodeScaledColorBitmap(bytes) ?: return@withContext false
        try {
          val colorSaved = writeJpegAtomic(cFile, fitted, 90)
          if (colorSaved) {
            _cacheVersion.value++
          }
          val graySaved = if (includeGray) saveGrayscaleBitmapToDisk(gFile, fitted) else true
          colorSaved && graySaved
        } finally {
          fitted.recycle()
        }
      }
    }
    return DiskPrepResult(prepared = ok, usedNetwork = !isLocalUri)
  }

  fun isOwnImagePreparedOnDisk(
    url: String,
    centerCropAspectRatio: Float? = null,
    includeGray: Boolean = true,
  ): Boolean {
    if (url.isBlank()) return true
    val rawFile = ownRawFile(url)
    if (!rawFile.isFile || rawFile.length() <= 0L) return false
    if (!includeGray) return true
    val cacheKey = ownImageCacheKey(url, centerCropAspectRatio)
    val grayFile = ownGrayFile(cacheKey)
    return grayFile.isFile && grayFile.length() > 0L
  }

  suspend fun prepareOwnImageOnDisk(
    url: String,
    centerCropAspectRatio: Float? = null,
    withDownloadPermit: suspend (suspend () -> ByteArray?) -> ByteArray?,
    withDecodePermit: suspend (suspend () -> Boolean) -> Boolean,
    includeGray: Boolean = true,
  ): DiskPrepResult {
    if (url.isBlank()) return DiskPrepResult(prepared = false, usedNetwork = false)
    val cacheKey = ownImageCacheKey(url, centerCropAspectRatio)
    val rawFile = ownRawFile(url)
    val grayDiskFile = ownGrayFile(cacheKey)
    val hasRaw = rawFile.isFile && rawFile.length() > 0L
    val hasGray = !includeGray || (grayDiskFile.isFile && grayDiskFile.length() > 0L)
    if (hasRaw && hasGray) return DiskPrepResult(prepared = false, usedNetwork = false)

    var usedNetwork = false
    val bytes = if (hasRaw) {
      withContext(Dispatchers.IO) { runCatching { rawFile.readBytes() }.getOrNull() }
    } else {
      val isLocalUri = url.startsWith("content://") || url.startsWith("file://")
      val downloaded = if (isLocalUri) {
        fetchRawImageBytes(urlOrPath = url, httpUrl = url, logTag = "Prep own local")
      } else {
        usedNetwork = true
        withDownloadPermit {
          fetchRawImageBytes(urlOrPath = url, httpUrl = url, logTag = "Prep own download")
        }
      }
      if (downloaded != null && downloaded.isNotEmpty()) {
        withContext(Dispatchers.IO) { writeBytesAtomic(rawFile, downloaded) }
      }
      downloaded
    } ?: return DiskPrepResult(prepared = false, usedNetwork = usedNetwork)

    if (hasGray) return DiskPrepResult(prepared = true, usedNetwork = usedNetwork)

    val ok = withDecodePermit {
      withContext(Dispatchers.Default) {
        val fitted = decodeFittedOwnColorBitmap(bytes, centerCropAspectRatio) ?: return@withContext false
        try {
          saveOwnGrayscaleToDisk(grayDiskFile, fitted)
        } finally {
          fitted.recycle()
        }
      }
    }
    return DiskPrepResult(prepared = ok, usedNetwork = usedNetwork)
  }

  private fun scheduleGrayGeneration(path: String, onReady: ((ImageBitmap) -> Unit)?) {
    scope.launch {
      val colorFile = colorFile(path)
      val opts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
      val src = BitmapFactory.decodeFile(colorFile.absolutePath, opts) ?: return@launch
      val gray = try {
        buildAndSaveGrayscale(path, src)
      } finally {
        src.recycle()
      }
      if (gray != null) {
        putGrayInMemory(path, gray)
        withContext(Dispatchers.Main) { onReady?.invoke(gray) }
      }
    }
  }

  private fun scheduleGrayGenerationFromBitmap(
    path: String,
    sourceColor: Bitmap,
    onReady: ((ImageBitmap) -> Unit)?,
  ) {
    scope.launch(Dispatchers.Default) {
      val gray = buildAndSaveGrayscale(path, sourceColor) ?: return@launch
      putGrayInMemory(path, gray)
      withContext(Dispatchers.Main) { onReady?.invoke(gray) }
    }
  }

  private fun decodeScaledColorBitmap(bytes: ByteArray): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (bounds.outWidth / (sample * 2) >= COLOR_MAX_W && bounds.outHeight / (sample * 2) >= COLOR_MAX_H) {
      sample *= 2
    }
    val opts = BitmapFactory.Options().apply {
      inSampleSize = sample
      inPreferredConfig = Bitmap.Config.ARGB_8888
    }
    val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return null
    return if (decoded.width == COLOR_MAX_W && decoded.height == COLOR_MAX_H) {
      decoded
    } else {
      scaleCenterCrop(decoded, COLOR_MAX_W, COLOR_MAX_H).also {
        if (it !== decoded) decoded.recycle()
      }
    }
  }

  private fun decodeFittedOwnColorBitmap(
    bytes: ByteArray,
    centerCropAspectRatio: Float?,
  ): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (bounds.outWidth / (sample * 2) >= 1520 && bounds.outHeight / (sample * 2) >= 1240) {
      sample *= 2
    }
    val opts = BitmapFactory.Options().apply {
      inSampleSize = sample
      inPreferredConfig = Bitmap.Config.ARGB_8888
    }
    val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return null
    val cropped = if (centerCropAspectRatio != null && centerCropAspectRatio > 0f) {
      val curAr = decoded.width.toFloat() / decoded.height.toFloat()
      val (cropW, cropH) = if (curAr > centerCropAspectRatio) {
        (decoded.height * centerCropAspectRatio).roundToInt().coerceAtLeast(1) to decoded.height
      } else {
        decoded.width to (decoded.width / centerCropAspectRatio).roundToInt().coerceAtLeast(1)
      }
      scaleCenterCrop(decoded, cropW, cropH).also {
        if (it !== decoded) decoded.recycle()
      }
    } else {
      decoded
    }
    val fitted = scaleToFitMax(cropped, 1520, 1240)
    if (fitted !== cropped) cropped.recycle()
    return fitted
  }

  private fun saveGrayscaleBitmapToDisk(targetFile: File, src: Bitmap): Boolean {
    return runCatching {
      val l8 = renderBackdropLuminanceBytes(src) ?: return false
      GrayLuminance.writeL8Atomic(targetFile, GRAY_W, GRAY_H, l8)
    }.getOrDefault(false)
  }

  private fun renderBackdropLuminanceBytes(src: Bitmap): ByteArray? {
    return runCatching {
      val fitted = if (src.width == GRAY_W && src.height == GRAY_H) {
        src
      } else {
        scaleCenterCrop(src, GRAY_W, GRAY_H)
      }
      try {
        GrayLuminance.bitmapToLuminanceBytes(fitted, preserveAlpha = false)
      } finally {
        if (fitted !== src) fitted.recycle()
      }
    }.getOrNull()
  }

  private fun saveOwnGrayscaleToDisk(targetFile: File, src: Bitmap): Boolean {
    return runCatching {
      val (targetW, targetH) = GraySizeRules.ownImageGraySize(src.width, src.height)
      val fitted = if (src.width == targetW && src.height == targetH) {
        src
      } else {
        scaleToFitMax(src, targetW, targetH)
      }
      try {
        val l8 = GrayLuminance.bitmapToLuminanceBytes(fitted, preserveAlpha = true)
        GrayLuminance.writeL8Atomic(targetFile, targetW, targetH, l8)
      } finally {
        if (fitted !== src) fitted.recycle()
      }
    }.getOrDefault(false)
  }

  private fun writeJpegAtomic(target: File, bitmap: Bitmap, quality: Int): Boolean {
    return runCatching {
      target.parentFile?.mkdirs()
      val tmp = File(target.parentFile, "${target.name}.${Thread.currentThread().id}.tmp")
      FileOutputStream(tmp).use { bitmap.compress(Bitmap.CompressFormat.JPEG, quality, it) }
      if (!tmp.renameTo(target)) {
        tmp.copyTo(target, overwrite = true)
        tmp.delete()
      }
      true
    }.getOrDefault(false)
  }

  private fun writeBytesAtomic(target: File, bytes: ByteArray): Boolean {
    return runCatching {
      target.parentFile?.mkdirs()
      val tmp = File(target.parentFile, "${target.name}.${Thread.currentThread().id}.tmp")
      FileOutputStream(tmp).use { it.write(bytes) }
      if (!tmp.renameTo(target)) {
        tmp.copyTo(target, overwrite = true)
        tmp.delete()
      }
      true
    }.getOrDefault(false)
  }

  private fun ownImageCacheKey(url: String, centerCropAspectRatio: Float?): String =
    if (centerCropAspectRatio != null) "$url|crop=${"%.4f".format(Locale.ROOT, centerCropAspectRatio)}" else url

  private suspend fun loadOrDownloadColorBitmap(
    path: String,
    allowNetwork: Boolean = true,
  ): Bitmap? = withContext(Dispatchers.IO) {
    currentCoroutineContext().ensureActive()
    val cFile = colorFile(path)
    if (cFile.exists()) {
      touchIfStale(cFile)
      val opts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
      BitmapFactory.decodeFile(cFile.absolutePath, opts)?.let { cached ->
        if (cached.width == COLOR_MAX_W && cached.height == COLOR_MAX_H) {
          return@withContext cached
        }
        cached.recycle()
      }
    }

    if (!allowNetwork) return@withContext null

    // §11.1 & §11.6: Fetch TMDB "original" (or full URL / content URI for non-TMDB own images) and scale to 1920×1080.
    val bytes = fetchRawImageBytes(
      urlOrPath = path,
      httpUrl = TmdbImages.url(path, "original"),
      logTag = "Backdrop download",
    ) ?: return@withContext null

    withContext(Dispatchers.Default) {
      currentCoroutineContext().ensureActive()
      val fitted = decodeScaledColorBitmap(bytes) ?: return@withContext null
      if (writeJpegAtomic(cFile, fitted, 90)) {
        _cacheVersion.value++
      }
      fitted
    }
  }

  /**
   * §8.12.1 Returns raw JPEG/image bytes for [backdropPath] from local `backdrop_color` disk cache
   * when already downloaded, otherwise downloads the TMDB `"original"` backdrop.
   */
  suspend fun loadOrFetchBackdropBytes(backdropPath: String): ByteArray? = withContext(Dispatchers.IO) {
    if (backdropPath.isBlank()) return@withContext null
    val cachedFile = colorFile(backdropPath)
    if (cachedFile.isFile && cachedFile.length() > 0L) {
      val cached = runCatching { cachedFile.readBytes() }.getOrNull()
      if (cached != null && cached.isNotEmpty()) return@withContext cached
    }
    fetchRawImageBytes(
      urlOrPath = backdropPath,
      httpUrl = TmdbImages.url(backdropPath, "original"),
      logTag = "Intro reel download",
    )
  }

  private fun buildAndSaveGrayscale(path: String, src: Bitmap): ImageBitmap? {
    val l8 = renderBackdropLuminanceBytes(src) ?: return null
    GrayLuminance.writeL8Atomic(grayFile(path), GRAY_W, GRAY_H, l8)
    return runCatching {
      GrayLuminance.l8PixelsToAlpha8Bitmap(GRAY_W, GRAY_H, l8).asImageBitmap()
    }.getOrNull()
  }

  private fun scaleToFitMax(src: Bitmap, maxW: Int, maxH: Int): Bitmap {
    if (src.width <= maxW && src.height <= maxH) return src
    val scale = minOf(maxW.toFloat() / src.width, maxH.toFloat() / src.height)
    val w = max(1, (src.width * scale).roundToInt())
    val h = max(1, (src.height * scale).roundToInt())
    return Bitmap.createScaledBitmap(src, w, h, true)
  }

  private fun scaleCenterCrop(src: Bitmap, targetW: Int, targetH: Int): Bitmap {
    val bmp = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    val scale = max(targetW.toFloat() / src.width, targetH.toFloat() / src.height)
    val drawW = src.width * scale
    val drawH = src.height * scale
    val dx = (targetW - drawW) / 2f
    val dy = (targetH - drawH) / 2f
    canvas.translate(dx, dy)
    canvas.scale(scale, scale)
    canvas.drawBitmap(src, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG))
    return bmp
  }

  private fun readBitmap(file: File): ImageBitmap? {
    if (!file.exists()) return null
    val opts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
    val bmp = BitmapFactory.decodeFile(file.absolutePath, opts) ?: return null
    bmp.prepareToDraw()
    return bmp.asImageBitmap()
  }

  private fun readGrayBitmap(file: File): ImageBitmap? {
    val bmp = GrayLuminance.readL8Bitmap(file) ?: return null
    touchIfStale(file)
    return bmp.asImageBitmap()
  }

  private fun touchIfStale(file: File) {
    val now = System.currentTimeMillis()
    if (CacheBudgetRules.shouldTouchFile(file.lastModified(), now)) {
      runCatching { file.setLastModified(now) }
    }
  }

  /**
   * §8.13 C · Own image: loads non-TMDB content's own image in its native aspect ratio (uncropped,
   * up to 1520×1240 px; or center-cropped if [centerCropAspectRatio] is set)
   * and generates a grayscale copy for the §10.1 monochrome-to-color develop transition.
   */
  suspend fun loadOwnImage(
    url: String,
    centerCropAspectRatio: Float? = null,
    requireGrayscale: Boolean = false,
  ): OwnImageAssets? {
    if (url.isBlank()) return null
    val cacheKey = ownImageCacheKey(url, centerCropAspectRatio)
    ownImageMemory.get(cacheKey)?.let { cached ->
      if (!requireGrayscale || cached.grayscale != null) {
        return cached
      }
    }

    return ownImageMutex.withLock {
      ownImageMemory.get(cacheKey)?.let { cached ->
        if (!requireGrayscale || cached.grayscale != null) {
          return@withLock cached
        }
      }

      val rawFile = ownRawFile(url)
      val grayDiskFile = ownGrayFile(cacheKey)

      val rawBytes: ByteArray? = withContext(Dispatchers.IO) {
        if (rawFile.exists() && rawFile.length() > 0L) {
          touchIfStale(rawFile)
          runCatching { rawFile.readBytes() }.getOrNull()
        } else {
          val downloaded = fetchRawImageBytes(
            urlOrPath = url,
            httpUrl = url,
            logTag = "Own image download",
          )
          if (downloaded != null && downloaded.isNotEmpty()) {
            writeBytesAtomic(rawFile, downloaded)
          }
          downloaded
        }
      }
      val bytes = rawBytes ?: return@withLock null

      val colorBmp = withContext(Dispatchers.Default) {
        decodeFittedOwnColorBitmap(bytes, centerCropAspectRatio)
      } ?: return@withLock null

      val ar = colorBmp.width.toFloat() / colorBmp.height.toFloat().coerceAtLeast(1f)
      colorBmp.prepareToDraw()
      val colorImg = colorBmp.asImageBitmap()

      val diskGray = withContext(Dispatchers.IO) { readGrayBitmap(grayDiskFile) }
      val resolvedGray = diskGray ?: withContext(Dispatchers.Default) {
        buildOwnGrayscale(grayDiskFile, colorBmp)
      }

      val assets = OwnImageAssets(
        key = cacheKey,
        color = colorImg,
        grayscale = resolvedGray,
        aspectRatio = ar,
        hadPrebuiltGrayOnLoad = diskGray != null,
      )
      ownImageMemory.put(cacheKey, assets)
      assets
    }
  }

  private fun buildOwnGrayscale(targetFile: File, src: Bitmap): ImageBitmap? {
    return runCatching {
      val (targetW, targetH) = GraySizeRules.ownImageGraySize(src.width, src.height)
      val fitted = if (src.width == targetW && src.height == targetH) {
        src
      } else {
        scaleToFitMax(src, targetW, targetH)
      }
      try {
        val (grayBmp, l8) = GrayLuminance.bitmapToAlpha8AndL8(fitted, preserveAlpha = true)
        GrayLuminance.writeL8Atomic(targetFile, targetW, targetH, l8)
        grayBmp.asImageBitmap()
      } finally {
        if (fitted !== src) fitted.recycle()
      }
    }.getOrNull()
  }

  fun peekSearchTileBackdrop(path: String): ImageBitmap? {
    if (path.isBlank()) return null
    return tileMemory.get(path)
  }

  /**
   * Lightweight parallel-safe w342 poster/tile loader for Search portrait cards (176×264 px).
   * Decodes at card size (§11.6 budget) and never contends on [loadMutex].
   */
  suspend fun loadSearchTileBackdrop(path: String): ImageBitmap? {
    if (path.isBlank()) return null
    tileMemory.get(path)?.let { return it }

    val tFile = tileFile(path)
    val decoded = withContext(Dispatchers.IO) {
      currentCoroutineContext().ensureActive()
      if (tFile.exists() && tFile.length() > 0L) {
        touchIfStale(tFile)
        decodeSampledTileFile(tFile)?.let { return@withContext it }
      }
      val url = TmdbImages.url(path, "w342")
      val bytes = runCatching {
        httpClient.get(url).body<ByteArray>()
      }.getOrElse { e ->
        currentCoroutineContext().ensureActive()
        Log.w(TAG, "Tile w342 download failed ($url): ${e.message}")
        return@withContext null
      }
      if (bytes.isEmpty()) return@withContext null
      runCatching { FileOutputStream(tFile).use { it.write(bytes) } }
      decodeSampledTileBytes(bytes)
    } ?: return null

    tileMemory.put(path, decoded)
    return decoded
  }

  private fun decodeSampledTileFile(file: File): ImageBitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.absolutePath, bounds)
    val sample = calculateTileSampleSize(bounds.outWidth, bounds.outHeight, 176, 264)
    val opts = BitmapFactory.Options().apply {
      inSampleSize = sample
      inPreferredConfig = Bitmap.Config.ARGB_8888
    }
    val raw = BitmapFactory.decodeFile(file.absolutePath, opts) ?: return null
    return fitTileBitmap(raw)
  }

  private fun decodeSampledTileBytes(bytes: ByteArray): ImageBitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    val sample = calculateTileSampleSize(bounds.outWidth, bounds.outHeight, 176, 264)
    val opts = BitmapFactory.Options().apply {
      inSampleSize = sample
      inPreferredConfig = Bitmap.Config.ARGB_8888
    }
    val raw = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return null
    return fitTileBitmap(raw)
  }

  private fun calculateTileSampleSize(outW: Int, outH: Int, reqW: Int, reqH: Int): Int {
    var sample = 1
    if (outH > reqH || outW > reqW) {
      var halfH = outH / 2
      var halfW = outW / 2
      while (halfH / sample >= reqH && halfW / sample >= reqW) {
        sample *= 2
      }
    }
    return sample
  }

  private fun fitTileBitmap(raw: Bitmap): ImageBitmap {
    val fitted = scaleToFitMax(raw, 176, 264)
    if (fitted !== raw) raw.recycle()
    fitted.prepareToDraw()
    return fitted.asImageBitmap()
  }

  private suspend fun fetchRawImageBytes(
    urlOrPath: String,
    httpUrl: String,
    logTag: String,
  ): ByteArray? {
    if (LocalImageUriRules.isLocalUri(urlOrPath)) {
      return runCatching {
        LocalImageSource.readBytes(context, urlOrPath)
      }.getOrElse { e ->
        Log.w(TAG, "$logTag failed ($urlOrPath): ${e.message}")
        null
      }
    }
    return runCatching {
      httpClient.get(httpUrl).body<ByteArray>()
    }.getOrElse { e ->
      currentCoroutineContext().ensureActive()
      Log.w(TAG, "$logTag failed ($httpUrl): ${e.message}")
      null
    }
  }

  private fun sha256Hex(raw: String): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray())
    return digest.joinToString("") { "%02x".format(it) }
  }

  private fun ownRawFile(url: String): File = File(ownImageDir, "${sha256Hex(url)}_raw.bin")

  private fun ownGrayFile(cacheKey: String): File = File(ownGrayDir, "${sha256Hex(cacheKey)}.l8")

  private fun safeName(path: String): String =
    if (path.startsWith("http://") || path.startsWith("https://") ||
      path.startsWith("content://") || path.startsWith("file://")
    ) {
      "url_${sha256Hex(path)}"
    } else {
      path.trimStart('/').replace(Regex("[^a-zA-Z0-9._-]"), "_")
    }

  private fun colorFile(path: String): File = File(colorDir, "${safeName(path)}.jpg")

  private fun grayFile(path: String): File = File(grayDir, "${safeName(path)}_bw1080.l8")

  private fun tileFile(path: String): File = File(tileDir, "${safeName(path)}_w342.jpg")
}
