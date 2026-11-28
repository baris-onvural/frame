package app.frame.launcher.domain.rules

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import android.util.LruCache
import app.frame.launcher.data.LocalImageSource
import app.frame.launcher.data.model.MediaItem
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.get
import java.io.File
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private const val TAG = "CinemaZoneAnalyzer"
private const val CACHE_VERSION = 2

@Serializable
data class ZoneCandidate(
  val key: String,
  val label: String,
  val xFraction: Float,
  val yFraction: Float,
  val wFraction: Float,
  val hFraction: Float,
  val lum: Float,
  val contrast: Float,
  val score: Float,
)

@Serializable
data class CinemaZonePlacement(
  val itemId: String,
  val best: ZoneCandidate,
  val candidates: List<ZoneCandidate>,
  val analyzed: Boolean,
  val coverage: Float,
  val cacheVersion: Int = 1,
) {
  val horizontalFractionAlign: String get() = best.key.substring(1, 2) // 'l', 'c', 'r'
  val verticalFractionAlign: String get() = best.key.substring(0, 1) // 't', 'm', 'b'
}

/**
 * §9.2 Cinema logo placement:
 * Downscales backdrop to 96×54 and scores 8 candidate zones using edge density, luma variance,
 * contrast penalty, brightness penalty, and zone bias to pick the calmest placement zone.
 */
class CinemaZoneAnalyzer(
  private val context: Context,
  private val httpClient: HttpClient,
) {
  private val cacheDir = File(context.cacheDir, CACHE_DIR_NAME).apply { mkdirs() }
  private val memoryCache = LruCache<String, CinemaZonePlacement>(96)

  fun trimMemory(action: CacheBudgetRules.RamTrimAction) {
    if (action == CacheBudgetRules.RamTrimAction.AGGRESSIVE_CLEAR_ALL) {
      memoryCache.evictAll()
    }
  }
  private val mutex = Mutex()
  private val json = Json { ignoreUnknownKeys = true }

  private val zoneLabels = mapOf(
    "bl" to "bottom left",
    "bc" to "bottom center",
    "br" to "bottom right",
    "tl" to "top left",
    "tr" to "top right",
    "ml" to "middle left",
    "mr" to "middle right",
    "tc" to "top center",
  )

  private val zoneBias = mapOf(
    "bl" to 0.000f,
    "bc" to 0.012f,
    "br" to 0.020f,
    "tl" to 0.025f,
    "tr" to 0.030f,
    "ml" to 0.035f,
    "mr" to 0.040f,
    "tc" to 0.045f,
  )

  suspend fun getOrAnalyze(
    item: MediaItem,
    backdropSmallBitmap: Bitmap? = null,
    allowNetwork: Boolean = true,
  ): CinemaZonePlacement {
    memoryCache.get(item.id)?.let { return it }

    return mutex.withLock {
      memoryCache.get(item.id)?.let { return@withLock it }

      val hasImageSource = item.backdropPath.isNotBlank() || !item.ownImageUrl.isNullOrBlank()
      val disk = withContext(Dispatchers.IO) { readFromDisk(item.id) }
      if (disk != null && (disk.analyzed || !hasImageSource)) {
        memoryCache.put(item.id, disk)
        return@withLock disk
      }

      val logoBitmap = if (!item.logoPath.isNullOrBlank()) {
        fetchBitmap("https://image.tmdb.org/t/p/w300/${item.logoPath.trimStart('/')}", allowNetwork = allowNetwork)
      } else {
        null
      }

      val bdBitmap = backdropSmallBitmap
        ?: when {
          item.backdropPath.isNotBlank() ->
            fetchBitmap("https://image.tmdb.org/t/p/w300/${item.backdropPath.trimStart('/')}", allowNetwork = allowNetwork)
          !item.ownImageUrl.isNullOrBlank() -> fetchBitmap(item.ownImageUrl, allowNetwork = allowNetwork)
          else -> null
        }

      val result = withContext(Dispatchers.Default) {
        computePlacement(item.id, logoBitmap, bdBitmap)
      }

      if (backdropSmallBitmap == null) bdBitmap?.recycle()
      logoBitmap?.recycle()

      if (result.analyzed || allowNetwork) {
        memoryCache.put(item.id, result)
        withContext(Dispatchers.IO) { writeToDisk(item.id, result) }
      }
      result
    }
  }

  private fun computePlacement(
    itemId: String,
    logoBitmap: Bitmap?,
    bdBitmap: Bitmap?,
  ): CinemaZonePlacement {
    var ar = 4.2f
    var lcR = 245f
    var lcG = 242f
    var lcB = 236f
    var cov = 0.45f

    if (logoBitmap != null && logoBitmap.width > 0 && logoBitmap.height > 0) {
      ar = logoBitmap.width.toFloat() / logoBitmap.height.toFloat()
      val sw = 160
      val sh = max(1, (160f / ar).roundToInt())
      val scaledLogo = Bitmap.createScaledBitmap(logoBitmap, sw, sh, true)
      val lp = IntArray(sw * sh)
      scaledLogo.getPixels(lp, 0, sw, 0, 0, sw, sh)
      if (scaledLogo !== logoBitmap) scaledLogo.recycle()

      var rSum = 0f
      var gSum = 0f
      var bSum = 0f
      var wSum = 0f
      var awSum = 0f
      for (argb in lp) {
        val a = ((argb ushr 24) and 0xFF) / 255f
        awSum += a
        if (a > 0.5f) {
          rSum += ((argb ushr 16) and 0xFF) * a
          gSum += ((argb ushr 8) and 0xFF) * a
          bSum += (argb and 0xFF) * a
          wSum += a
        }
      }
      if (wSum > 0f) {
        lcR = rSum / wSum
        lcG = gSum / wSum
        lcB = bSum / wSum
      }
      cov = awSum / lp.size.toFloat()
    }

    val logoLum = (0.2126f * lcR + 0.7152f * lcG + 0.0722f * lcB) / 255f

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
    val fw = wpx / 1920f
    val fh = hpx / 1080f

    val mx = 0.06f
    val my = 0.085f
    val xs = mapOf('l' to mx, 'c' to (1f - fw) / 2f, 'r' to 1f - mx - fw)
    val ys = mapOf('t' to my, 'm' to (1f - fh) / 2f, 'b' to 1f - my - fh)

    var analyzed = false
    val w = 96
    val h = 54
    val lumaGrid = FloatArray(w * h)
    val bdPixels = IntArray(w * h)

    if (bdBitmap != null && bdBitmap.width > 0 && bdBitmap.height > 0) {
      val smallBd = Bitmap.createScaledBitmap(bdBitmap, w, h, true)
      smallBd.getPixels(bdPixels, 0, w, 0, 0, w, h)
      if (smallBd !== bdBitmap) smallBd.recycle()
      for (i in bdPixels.indices) {
        val c = bdPixels[i]
        val r = (c ushr 16) and 0xFF
        val g = (c ushr 8) and 0xFF
        val b = c and 0xFF
        lumaGrid[i] = (0.2126f * r + 0.7152f * g + 0.0722f * b) / 255f
      }
      analyzed = true
    }

    val candidates = zoneBias.entries.map { (k, bias) ->
      val xFrac = xs.getValue(k[1])
      val yFrac = ys.getValue(k[0])
      if (!analyzed) {
        ZoneCandidate(
          key = k,
          label = zoneLabels.getValue(k),
          xFraction = xFrac,
          yFraction = yFrac,
          wFraction = fw,
          hFraction = fh,
          lum = 0.3f,
          contrast = 0f,
          score = bias,
        )
      } else {
        val x0 = max(1, floor(xFrac * w).toInt() - 1)
        val x1 = min(w - 2, ceil((xFrac + fw) * w).toInt() + 1)
        val y0 = max(1, floor(yFrac * h).toInt() - 1)
        val y1 = min(h - 2, ceil((yFrac + fh) * h).toInt() + 1)

        var n = 0
        var s1 = 0f
        var s2 = 0f
        var ge = 0f
        var rAcc = 0f
        var gAcc = 0f
        var bAcc = 0f
        for (y in y0..y1) {
          for (x in x0..x1) {
            val idx = y * w + x
            val l = lumaGrid[idx]
            s1 += l
            s2 += l * l
            ge += abs(lumaGrid[idx + 1] - lumaGrid[idx - 1]) + abs(lumaGrid[idx + w] - lumaGrid[idx - w])
            val c = bdPixels[idx]
            rAcc += (c ushr 16) and 0xFF
            gAcc += (c ushr 8) and 0xFF
            bAcc += c and 0xFF
            n++
          }
        }
        val safeN = max(1, n)
        val meanLum = s1 / safeN
        val stdDev = sqrt(max(0f, s2 / safeN - meanLum * meanLum))
        val dR = (rAcc / safeN) - lcR
        val dG = (gAcc / safeN) - lcG
        val dB = (bAcc / safeN) - lcB
        val colorDist = sqrt(dR * dR + dG * dG + dB * dB) / 441f
        val contrast = max(abs(logoLum - meanLum), 0.7f * colorDist)
        val penalty = max(0f, 0.35f - contrast) * 2.2f
        val brightPenalty = if (meanLum > 0.55f) (meanLum - 0.55f) * 1.5f else 0f
        val score = (ge / safeN) + 0.6f * stdDev + penalty + brightPenalty + bias

        ZoneCandidate(
          key = k,
          label = zoneLabels.getValue(k),
          xFraction = xFrac,
          yFraction = yFrac,
          wFraction = fw,
          hFraction = fh,
          lum = meanLum,
          contrast = contrast,
          score = score,
        )
      }
    }.sortedBy { it.score }

    return CinemaZonePlacement(
      itemId = itemId,
      best = candidates.first(),
      candidates = candidates,
      analyzed = analyzed,
      coverage = cov,
      cacheVersion = CACHE_VERSION,
    )
  }

  private suspend fun fetchBitmap(url: String, allowNetwork: Boolean = true): Bitmap? = withContext(Dispatchers.IO) {
    runCatching {
      val bytes: ByteArray? = when {
        LocalImageUriRules.isLocalUri(url) ->
          LocalImageSource.readBytes(context, url)
        allowNetwork ->
          httpClient.get(url).body<ByteArray>()
        else -> null
      }
      if (bytes == null) return@runCatching null
      val opts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
      BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }.onFailure {
      Log.w(TAG, "Fetch failed ($url): ${it.message}")
    }.getOrNull()
  }

  private fun safeName(id: String): String = id.replace(Regex("[^a-zA-Z0-9._-]"), "_")

  private fun readFromDisk(itemId: String): CinemaZonePlacement? {
    return runCatching {
      val f = File(cacheDir, "${safeName(itemId)}.json")
      if (!f.exists()) return null
      json.decodeFromString<CinemaZonePlacement>(f.readText()).takeIf { it.cacheVersion == CACHE_VERSION }
    }.getOrNull()
  }

  private fun writeToDisk(itemId: String, placement: CinemaZonePlacement) {
    runCatching {
      File(cacheDir, "${safeName(itemId)}.json").writeText(json.encodeToString(placement))
    }
  }

  companion object {
    const val CACHE_DIR_NAME = "cinema_zones_v$CACHE_VERSION"
  }
}
