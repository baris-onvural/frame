package app.frame.launcher.ui.stage

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import app.frame.launcher.data.TmdbImages
import app.frame.launcher.domain.rules.CacheBudgetRules
import app.frame.launcher.domain.rules.GrayLuminance
import app.frame.launcher.domain.rules.GraySizeRules
import app.frame.launcher.domain.rules.boxBlurSeparable
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.readRawBytes
import io.ktor.http.isSuccess
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

data class ClearLogoPair(
    val color: ImageBitmap,
    val gray: ImageBitmap,
    val shadowNormal: ImageBitmap,
    val shadowNormalPadPx: Int,
    val widthPx: Int,
    val heightPx: Int,
)

private data class ShadowBitmapResult(
    val bitmap: ImageBitmap,
    val rawBitmap: Bitmap,
    val padPx: Int,
)

private data class ProcessedLogoResult(
    val pair: ClearLogoPair,
    val colorBitmap: Bitmap,
    val grayBitmap: Bitmap,
    val grayL8Bytes: ByteArray,
    val shadowNormalBitmap: Bitmap,
)

/**
 * Loads TMDB content clearlogo PNGs (`w500`) with memory + disk caching and generates a
 * matching 8-bit luminance (`ALPHA_8`) grayscale mask so clearlogos can cross-fade B&W -> Color
 * via pure alpha compositing (matching BackdropLayer without animating ColorMatrix shaders on TV GPU).
 */
class ClearLogoManager(
    context: Context,
    private val httpClient: HttpClient,
) {
    private val cacheDir = File(context.cacheDir, "clearlogos_v2").apply { mkdirs() }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // Byte-bounded cache (8 MiB) keeps active + adjacent logos flicker-free within §11.6 budget
    private val memoryCache = object : LruCache<String, ClearLogoPair>(8 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ClearLogoPair): Int {
            val baseBytes = value.widthPx * value.heightPx * 4
            val grayBytes = value.widthPx * value.heightPx
            val shadowW = value.widthPx + value.shadowNormalPadPx * 2
            val shadowH = value.heightPx + value.shadowNormalPadPx * 2
            return (baseBytes + grayBytes + shadowW * shadowH * 4).coerceAtLeast(1)
        }
    }
    private val cleanPaths = ConcurrentHashMap.newKeySet<String>()
    private val rejectedPaths = ConcurrentHashMap.newKeySet<String>()
    private val inFlight = ConcurrentHashMap<String, CompletableDeferred<ClearLogoPair?>>()

    fun getCached(logoPath: String?): ClearLogoPair? {
        if (logoPath.isNullOrBlank() || logoPath in rejectedPaths) return null
        return memoryCache.get(logoPath)
    }

    fun trimMemory(action: CacheBudgetRules.RamTrimAction) {
        when (action) {
            CacheBudgetRules.RamTrimAction.NONE -> Unit
            CacheBudgetRules.RamTrimAction.FOREGROUND_TRIM_TO_WINDOW,
            CacheBudgetRules.RamTrimAction.BACKGROUND_LIGHT ->
                memoryCache.trimToSize(CacheBudgetRules.CLEARLOGO_UI_HIDDEN_RAM_BYTES)
            CacheBudgetRules.RamTrimAction.AGGRESSIVE_CLEAR_ALL ->
                memoryCache.evictAll()
        }
    }

    /** §11.1 plate check verdict: true once this logo was rejected (a decision, not a failure). */
    fun isRejected(logoPath: String?): Boolean =
        !logoPath.isNullOrBlank() && (logoPath in rejectedPaths || rejectedFileFor(sha256Hex(logoPath)).exists())

    fun prefetch(logoPath: String?, allowNetwork: Boolean = true) {
        if (logoPath.isNullOrBlank() || logoPath in rejectedPaths || memoryCache.get(logoPath) != null) return
        scope.launch {
            load(logoPath, allowNetwork = allowNetwork)
        }
    }

    data class DiskPrepResult(
        val prepared: Boolean,
        val usedNetwork: Boolean,
    )

    /**
     * §11.10 Disk check (no decode, no network): true when logo has a plaque-rejection marker
     * or all processed disk cache files (`raw`, `gray`, `shadow`, `meta`) are present.
     */
    fun isPreparedOnDisk(logoPath: String?): Boolean {
        if (logoPath.isNullOrBlank()) return true
        if (logoPath in rejectedPaths) return true
        val hex = sha256Hex(logoPath)
        if (rejectedFileFor(hex).exists()) {
            rejectedPaths.add(logoPath)
            return true
        }
        val rawFile = cacheFileFor(hex)
        val grayFile = grayFileFor(hex)
        val snFile = shadowNormalFileFor(hex)
        val metaFile = metaFileFor(hex)
        return rawFile.isFile && rawFile.length() > 0L &&
            grayFile.isFile && grayFile.length() > 0L &&
            snFile.isFile && snFile.length() > 0L &&
            metaFile.isFile && metaFile.length() > 0L
    }

    /**
     * §11.10 Background disk preparation without polluting the in-memory LRU cache.
     * Decodes only to process gray/shadow & check plaque, writes to disk, and recycles immediately.
     */
    suspend fun prepareOnDisk(
        logoPath: String?,
        withDownloadPermit: suspend (suspend () -> ByteArray?) -> ByteArray?,
        withDecodePermit: suspend (suspend () -> Boolean) -> Boolean,
    ): DiskPrepResult {
        if (logoPath.isNullOrBlank()) return DiskPrepResult(prepared = false, usedNetwork = false)
        if (isPreparedOnDisk(logoPath)) return DiskPrepResult(prepared = false, usedNetwork = false)

        val hex = sha256Hex(logoPath)
        val rawFile = cacheFileFor(hex)
        val rejectedFile = rejectedFileFor(hex)
        var usedNetwork = false
        val bytes = if (rawFile.isFile && rawFile.length() > 0L) {
            withContext(Dispatchers.IO) { runCatching { rawFile.readBytes() }.getOrNull() }
        } else {
            usedNetwork = true
            val url = TmdbImages.url(logoPath, size = "w500")
            val downloaded = withDownloadPermit {
                runCatching {
                    val response = httpClient.get(url)
                    if (response.status.isSuccess()) response.readRawBytes() else null
                }.getOrNull()
            }
            if (downloaded != null && downloaded.isNotEmpty()) {
                withContext(Dispatchers.IO) { writeBytesAtomic(rawFile, downloaded) }
            }
            downloaded
        } ?: return DiskPrepResult(prepared = false, usedNetwork = usedNetwork)

        val ok = withDecodePermit {
            withContext(Dispatchers.Default) {
                val processed = decodeAndCheckPair(logoPath, bytes)
                if (processed == null) {
                    if (logoPath in rejectedPaths) {
                        runCatching { rejectedFile.writeText("plaque") }
                        return@withContext true
                    }
                    return@withContext false
                }
                try {
                    writeProcessedToDisk(hex, processed)
                    cleanPaths.add(logoPath)
                    true
                } finally {
                    processed.colorBitmap.recycle()
                    processed.grayBitmap.recycle()
                    processed.shadowNormalBitmap.recycle()
                }
            }
        }
        return DiskPrepResult(prepared = ok, usedNetwork = usedNetwork)
    }

    suspend fun load(logoPath: String?, allowNetwork: Boolean = true): ClearLogoPair? {
        if (logoPath.isNullOrBlank() || logoPath in rejectedPaths) return null
        memoryCache.get(logoPath)?.let { return it }

        val fresh = CompletableDeferred<ClearLogoPair?>()
        val existing = inFlight.putIfAbsent(logoPath, fresh)
        if (existing != null) {
            return existing.await()
        }

        val deferred = scope.async {
            try {
                val result = loadInternal(logoPath, allowNetwork = allowNetwork)
                if (result != null) {
                    memoryCache.put(logoPath, result)
                }
                fresh.complete(result)
                result
            } catch (t: Throwable) {
                Log.w(TAG, "ClearLogo load failed [$logoPath]", t)
                fresh.complete(null)
                null
            } finally {
                inFlight.remove(logoPath, fresh)
            }
        }
        return deferred.await()
    }

    /**
     * §11.1 Check-only path: returns the first clean logo path without generating or caching
     * gray/shadow pairs in memory. Decoded bitmaps are recycled immediately to preserve §11.6 budget.
     */
    suspend fun checkFirstClean(logoPaths: List<String>, allowNetwork: Boolean = true): String? {
        for (path in logoPaths) {
            if (isCleanOnly(path, allowNetwork)) return path
        }
        return null
    }

    suspend fun isCleanOnly(logoPath: String?, allowNetwork: Boolean = true): Boolean = withContext(Dispatchers.IO) {
        if (logoPath.isNullOrBlank() || logoPath in rejectedPaths) return@withContext false
        if (logoPath in cleanPaths || memoryCache.get(logoPath) != null) return@withContext true

        val hex = sha256Hex(logoPath)
        val rejectedFile = rejectedFileFor(hex)
        if (rejectedFile.exists()) {
            rejectedPaths.add(logoPath)
            return@withContext false
        }
        val metaFile = metaFileFor(hex)
        if (metaFile.exists()) {
            cleanPaths.add(logoPath)
            return@withContext true
        }

        val rawFile = cacheFileFor(hex)
        var bytes: ByteArray? = if (rawFile.exists() && rawFile.length() > 0L) {
            runCatching { rawFile.readBytes() }.getOrNull()
        } else {
            null
        }

        var newlyDownloaded: ByteArray? = null
        if (bytes == null) {
            // Disk-only callers (launch enrichment) leave the file for the idle-gated prep queue; no verdict is stored.
            if (!allowNetwork) return@withContext false
            val url = TmdbImages.url(logoPath, size = "w500")
            val downloaded = runCatching {
                val response = httpClient.get(url)
                if (response.status.isSuccess()) response.readRawBytes() else null
            }.getOrNull()
            if (downloaded != null && downloaded.isNotEmpty()) {
                bytes = downloaded
                newlyDownloaded = downloaded
            }
        }

        val pngBytes = bytes ?: return@withContext false
        if (newlyDownloaded != null) {
            scope.launch { runCatching { rawFile.writeBytes(newlyDownloaded) } }
        }

        val clean = withContext(Dispatchers.Default) {
            val options = BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.ARGB_8888
                inMutable = false
            }
            val colorBitmap = BitmapFactory.decodeByteArray(pngBytes, 0, pngBytes.size, options)
                ?: return@withContext false
            val w = colorBitmap.width
            val h = colorBitmap.height
            if (w <= 0 || h <= 0) {
                colorBitmap.recycle()
                return@withContext false
            }
            val pixels = IntArray(w * h)
            colorBitmap.getPixels(pixels, 0, w, 0, 0, w, h)
            val hasPlaque = hasBackgroundPlaque(logoPath, pixels, w, h)
            colorBitmap.recycle()
            !hasPlaque
        }

        if (!clean) {
            rejectedPaths.add(logoPath)
            scope.launch { runCatching { rejectedFile.writeText("plaque") } }
            return@withContext false
        }
        cleanPaths.add(logoPath)
        return@withContext true
    }

    /**
     * §11.1 Returns the first logo without an opaque background plaque from multiple candidates.
     */
    suspend fun loadFirstClean(logoPaths: List<String>): Pair<String, ClearLogoPair>? {
        for (path in logoPaths) {
            if (isCleanOnly(path)) {
                val loaded = load(path)
                if (loaded != null) return path to loaded
            }
        }
        return null
    }

    private suspend fun loadInternal(logoPath: String, allowNetwork: Boolean = true): ClearLogoPair? = withContext(Dispatchers.IO) {
        val hex = sha256Hex(logoPath)
        val rejectedFile = rejectedFileFor(hex)
        if (rejectedFile.exists()) {
            rejectedPaths.add(logoPath)
            Log.i(TAG, "Rule §11.1 plaque cached-reject [$logoPath]")
            return@withContext null
        }

        val rawFile = cacheFileFor(hex)
        readProcessedFromDisk(logoPath, hex, rawFile)?.let { return@withContext it }

        var newlyDownloaded: ByteArray? = null
        var bytes: ByteArray? = if (rawFile.exists() && rawFile.length() > 0L) {
            runCatching { rawFile.readBytes() }.getOrNull()
        } else {
            null
        }

        if (bytes == null && allowNetwork) {
            val url = TmdbImages.url(logoPath, size = "w500")
            val downloaded = runCatching {
                val response = httpClient.get(url)
                if (response.status.isSuccess()) response.readRawBytes() else null
            }.getOrNull()
            if (downloaded != null && downloaded.isNotEmpty()) {
                bytes = downloaded
                newlyDownloaded = downloaded
            }
        }

        val pngBytes = bytes ?: return@withContext null
        val processed = withContext(Dispatchers.Default) {
            decodeAndCheckPair(logoPath, pngBytes)
        }
        if (processed == null) {
            if (logoPath in rejectedPaths) {
                scope.launch { runCatching { rejectedFile.writeText("plaque") } }
            }
            return@withContext null
        }

        scope.launch {
            if (newlyDownloaded != null) {
                runCatching { rawFile.writeBytes(newlyDownloaded) }
            }
            writeProcessedToDisk(hex, processed)
        }
        processed.pair
    }

    private fun decodeAndCheckPair(logoPath: String, bytes: ByteArray): ProcessedLogoResult? {
        val options = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inMutable = false
        }
        val colorBitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
            ?: return null

        val w = colorBitmap.width
        val h = colorBitmap.height
        if (w <= 0 || h <= 0) return null

        val pixels = IntArray(w * h)
        colorBitmap.getPixels(pixels, 0, w, 0, 0, w, h)

        if (hasBackgroundPlaque(logoPath, pixels, w, h)) {
            rejectedPaths.add(logoPath)
            colorBitmap.recycle()
            return null
        }

        val (grayW, grayH) = GraySizeRules.logoOrPortraitGraySize(w, h)
        val alphaMask = FloatArray(w * h)
        val grayL8Bytes = ByteArray(grayW * grayH)
        var awSum = 0f
        for (i in pixels.indices) {
            val px = pixels[i]
            val a = px ushr 24
            if (a == 0) continue
            val aNorm = a / 255f
            alphaMask[i] = aNorm
            awSum += aNorm
            grayL8Bytes[i] = GrayLuminance.argbPixelToLuminanceByte(px, preserveAlpha = true)
        }
        val grayBitmap = GrayLuminance.l8PixelsToAlpha8Bitmap(grayW, grayH, grayL8Bytes)

        val cov = awSum / pixels.size.toFloat()
        val ar = w.toFloat() / h.toFloat()
        val ink = sqrt(0.42f / max(0.05f, cov)).coerceIn(0.85f, 1.6f)
        val areaPx = 0.03f * 1920f * 1080f * ink * ink
        var wpx = sqrt(areaPx * ar)
        var hpx = wpx / ar
        if (wpx > 0.42f * 1920f) {
            wpx = 0.42f * 1920f
            hpx = wpx / ar
        }
        if (hpx > 0.24f * 1080f) {
            hpx = 0.24f * 1080f
            wpx = hpx * ar
        }
        val cinemaDrawScale = (wpx / w.toFloat()).coerceAtLeast(0.1f)

        val shadowNormal = buildLogoShadowBitmap(
            alphaMask = alphaMask,
            w = w,
            h = h,
            blurRadius1920Px = 14f,
            cinemaDrawScale = cinemaDrawScale,
            opacity = 0.45f,
        )

        val pair = ClearLogoPair(
            color = colorBitmap.asImageBitmap(),
            gray = grayBitmap.asImageBitmap(),
            shadowNormal = shadowNormal.bitmap,
            shadowNormalPadPx = shadowNormal.padPx,
            widthPx = w,
            heightPx = h,
        )
        return ProcessedLogoResult(
            pair = pair,
            colorBitmap = colorBitmap,
            grayBitmap = grayBitmap,
            grayL8Bytes = grayL8Bytes,
            shadowNormalBitmap = shadowNormal.rawBitmap,
        )
    }

    private fun buildLogoShadowBitmap(
        alphaMask: FloatArray,
        w: Int,
        h: Int,
        blurRadius1920Px: Float,
        cinemaDrawScale: Float,
        opacity: Float,
    ): ShadowBitmapResult {
        val scaledBlurPx = blurRadius1920Px / cinemaDrawScale
        val blurPassRadius = (scaledBlurPx * 0.5f).roundToInt().coerceAtLeast(1)
        val pad = blurPassRadius * 3 + 2
        val gw = w + pad * 2
        val gh = h + pad * 2

        val buf = FloatArray(gw * gh)
        for (y in 0 until h) {
            System.arraycopy(alphaMask, y * w, buf, (y + pad) * gw + pad, w)
        }

        val temp = FloatArray(gw * gh)
        repeat(3) { boxBlurSeparable(buf, temp, gw, gh, radius = blurPassRadius) }

        val outPixels = IntArray(gw * gh)
        for (i in outPixels.indices) {
            val aInt = (buf[i] * opacity * 255f).roundToInt().coerceIn(0, 255)
            outPixels[i] = aInt shl 24
        }
        val bmp = Bitmap.createBitmap(outPixels, gw, gh, Bitmap.Config.ARGB_8888)
        bmp.prepareToDraw()
        return ShadowBitmapResult(bitmap = bmp.asImageBitmap(), rawBitmap = bmp, padPx = pad)
    }

    /**
     * §11.1 Plaque rule: if more than 35% of pixels in the ink box (alpha > 10%) are dark (L < 0.25)
     * and semi-transparent (alpha 0.15–0.90), the logo carries a background plaque and is rejected.
     */
    private fun hasBackgroundPlaque(logoPath: String, pixels: IntArray, w: Int, h: Int): Boolean {
        var x0 = w
        var y0 = h
        var x1 = -1
        var y1 = -1
        for (y in 0 until h) {
            val rowOffset = y * w
            for (x in 0 until w) {
                val al = ((pixels[rowOffset + x] ushr 24) and 0xFF) / 255f
                if (al <= 0.10f) continue
                if (x < x0) x0 = x
                if (x > x1) x1 = x
                if (y < y0) y0 = y
                if (y > y1) y1 = y
            }
        }
        if (x1 < x0 || y1 < y0) return false

        val iw = x1 - x0 + 1
        val ih = y1 - y0 + 1
        val boxTotal = (iw * ih).coerceAtLeast(1)
        var plaqueCount = 0
        for (y in y0..y1) {
            val rowOffset = y * w
            for (x in x0..x1) {
                val px = pixels[rowOffset + x]
                val al = ((px ushr 24) and 0xFF) / 255f
                if (al < 0.15f || al > 0.90f) continue
                val r = (px ushr 16) and 0xFF
                val g = (px ushr 8) and 0xFF
                val b = px and 0xFF
                val luma = (0.2126f * r + 0.7152f * g + 0.0722f * b) / 255f
                if (luma < 0.25f) plaqueCount++
            }
        }
        val ratio = plaqueCount.toFloat() / boxTotal.toFloat()
        val hasPlaque = ratio > 0.35f
        Log.i(
            TAG,
            "Rule §11.1 plaque scan [$logoPath]: box=${iw}x${ih} ratio=${"%.3f".format(ratio)} -> ${if (hasPlaque) "REJECTED" else "ACCEPTED"}",
        )
        return hasPlaque
    }

    private fun readProcessedFromDisk(logoPath: String, hex: String, rawFile: File): ClearLogoPair? {
        val metaFile = metaFileFor(hex)
        val grayFile = grayFileFor(hex)
        val snFile = shadowNormalFileFor(hex)
        if (!rawFile.exists() || !metaFile.exists() || !grayFile.exists() || !snFile.exists()) {
            return null
        }
        return runCatching {
            val parts = metaFile.readText().trim().split(',')
            if (parts.size !in 3..4) return null
            val w = parts[0].toInt()
            val h = parts[1].toInt()
            val padN = parts[2].toInt()
            if (w <= 0 || h <= 0 || padN < 0) return null

            val opts = BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.ARGB_8888
                inMutable = false
            }
            val colorBmp = BitmapFactory.decodeFile(rawFile.absolutePath, opts) ?: return null
            val grayBmp = GrayLuminance.readL8Bitmap(grayFile) ?: return null
            val snBmp = BitmapFactory.decodeFile(snFile.absolutePath, opts) ?: return null

            if (colorBmp.width != w || colorBmp.height != h ||
                grayBmp.width != w || grayBmp.height != h ||
                snBmp.width != w + padN * 2 || snBmp.height != h + padN * 2
            ) {
                return null
            }

            colorBmp.prepareToDraw()
            snBmp.prepareToDraw()

            Log.i(TAG, "ClearLogo disk-cache hit [$logoPath]")
            ClearLogoPair(
                color = colorBmp.asImageBitmap(),
                gray = grayBmp.asImageBitmap(),
                shadowNormal = snBmp.asImageBitmap(),
                shadowNormalPadPx = padN,
                widthPx = w,
                heightPx = h,
            )
        }.getOrNull()
    }

    private fun writeProcessedToDisk(hex: String, processed: ProcessedLogoResult) {
        runCatching {
            GrayLuminance.writeL8Atomic(
                file = grayFileFor(hex),
                width = processed.pair.widthPx,
                height = processed.pair.heightPx,
                pixels = processed.grayL8Bytes,
            )
            writePngAtomic(shadowNormalFileFor(hex), processed.shadowNormalBitmap)
            val p = processed.pair
            val metaFile = metaFileFor(hex)
            val tmpMeta = File(metaFile.parentFile, "${metaFile.name}.${Thread.currentThread().id}.tmp")
            tmpMeta.writeText("${p.widthPx},${p.heightPx},${p.shadowNormalPadPx}")
            if (!tmpMeta.renameTo(metaFile)) {
                tmpMeta.copyTo(metaFile, overwrite = true)
                tmpMeta.delete()
            }
        }
    }

    private fun writePngAtomic(file: File, bitmap: Bitmap) {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, "${file.name}.${Thread.currentThread().id}.tmp")
        tmp.outputStream().use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
        if (!tmp.renameTo(file)) {
            tmp.copyTo(file, overwrite = true)
            tmp.delete()
        }
    }

    private fun writeBytesAtomic(file: File, bytes: ByteArray) {
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, "${file.name}.${Thread.currentThread().id}.tmp")
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(file)) {
                tmp.copyTo(file, overwrite = true)
                tmp.delete()
            }
        }
    }

    private fun sha256Hex(logoPath: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(logoPath.toByteArray())
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun cacheFileFor(hex: String): File = File(cacheDir, "$hex.png")

    private fun grayFileFor(hex: String): File = File(cacheDir, "$hex.gray.l8")

    private fun shadowNormalFileFor(hex: String): File = File(cacheDir, "$hex.sn.png")

    private fun metaFileFor(hex: String): File = File(cacheDir, "$hex.meta")

    private fun rejectedFileFor(hex: String): File = File(cacheDir, "$hex.rejected")

    private companion object {
        private const val TAG = "ClearLogoManager"
    }
}
