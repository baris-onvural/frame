package app.frame.launcher.domain.rules

import app.frame.launcher.data.model.LiveCatalog
import java.security.MessageDigest
import java.util.Locale

/**
 * §11.6 & §11.10 Pure disk-cache and RAM-trim budget rules.
 *
 * Keeps Frame's on-disk cache within a predictable ~200 MiB ceiling (plus a 40 MiB WebView
 * threshold) while protecting active catalog assets and prioritizing `.l8` grayscale files for
 * Now (1–20) and dock preview items (1–3 per app).
 */
object CacheBudgetRules {
  const val TAG = "FrameCache"

  // Per-bucket on-disk byte ceilings (Frame own cache total ≈ 205 MiB)
  const val BACKDROP_COLOR_MAX_BYTES = 55L * 1024L * 1024L
  const val BACKDROP_GRAY_MAX_BYTES = 125L * 1024L * 1024L
  const val CLEARLOGO_MAX_BYTES = 12L * 1024L * 1024L
  const val TRANSIENT_MEDIA_MAX_BYTES = 8L * 1024L * 1024L // tile_w780 + cast_portraits_w342
  const val METADATA_DIR_MAX_BYTES = 5L * 1024L * 1024L // cinema_zones_v* + logo_profiles_v*

  // WebView HTTP/code cache threshold
  const val WEBVIEW_CACHE_THRESHOLD_BYTES = 40L * 1024L * 1024L

  // Orphan .tmp file age before deletion
  const val STALE_TMP_AGE_MS = 10L * 60L * 1000L

  // Minimum interval between routine daily sweeps when catalog has not changed
  const val ROUTINE_SWEEP_INTERVAL_MS = 24L * 60L * 60L * 1000L

  // Delay & minimum cooldown for hide-triggered sweeps so app-launch I/O is never contended (§11.6)
  const val HIDE_SWEEP_DELAY_MS = 8_000L
  const val HIDE_SWEEP_MIN_INTERVAL_MS = 5L * 60L * 1000L

  // Throttle lastModified updates on cache hit so disk reads don't write inode metadata every frame
  const val TOUCH_THROTTLE_MS = 60L * 60L * 1000L

  // RAM budgets
  const val DRAWER_ART_MAX_RAM_BYTES = 16 * 1024 * 1024
  const val CLEARLOGO_UI_HIDDEN_RAM_BYTES = 4 * 1024 * 1024

  // Android ComponentCallbacks2 trim level constants (mirrored here for pure JVM unit tests)
  const val TRIM_UI_HIDDEN = 20
  const val TRIM_RUNNING_LOW = 10
  const val TRIM_RUNNING_CRITICAL = 15
  const val TRIM_BACKGROUND = 40

  // Current versioned cache directory names
  const val DIR_BACKDROP_COLOR = "backdrop_color"
  const val DIR_BACKDROP_GRAY = "backdrop_bw_v2"
  const val DIR_OWN_IMAGES = "own_images"
  const val DIR_OWN_GRAY = "own_images_bw_v2"
  const val DIR_TILES = "tile_w780"
  const val DIR_CAST_PORTRAITS = "cast_portraits_w342"
  const val DIR_CLEARLOGOS = "clearlogos_v2"
  const val DIR_LOGO_PROFILES_CURRENT = "logo_profiles_v12"

  private val VERSIONED_PREFIXES = listOf(
    "logo_profiles_v",
    "cinema_zones_v",
    "backdrop_bw_v",
    "own_images_bw_v",
    "clearlogos_v",
  )

  enum class PrepGrayTier {
    /** Now 1–20 and each dock app's items 1–3: prepare both color JPEG and `.l8` gray on disk. */
    PRIORITY_WITH_GRAY,
    /** Channel items 4–20: prepare color JPEG on disk; `.l8` generated on demand in the memory window. */
    COLOR_ONLY_ON_DISK,
  }

  enum class RamTrimAction {
    NONE,
    /** Foreground memory pressure (`RUNNING_LOW` / `RUNNING_CRITICAL`): keep the focus window, drop transient caches. */
    FOREGROUND_TRIM_TO_WINDOW,
    /** App moved to background (`TRIM_MEMORY_UI_HIDDEN`): drop secondary caches, keep focused frame. */
    BACKGROUND_LIGHT,
    /** Background memory pressure (`RUNNING_LOW`+ in background, `BACKGROUND` / `COMPLETE` / `onLowMemory`): drop all bitmap caches. */
    AGGRESSIVE_CLEAR_ALL,
  }

  data class CacheFileEntry(
    val id: String,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
    val protected: Boolean,
  )

  data class ProtectedCatalogKeys(
    val colorFileNames: Set<String>,
    val ownRawFileNames: Set<String>,
    val priorityGrayFileNames: Set<String>,
    val priorityOwnGrayFileNames: Set<String>,
    val clearLogoHashes: Set<String>,
  )

  fun shouldPrebuildGrayOnDisk(tier: PrepGrayTier): Boolean =
    tier == PrepGrayTier.PRIORITY_WITH_GRAY

  fun resolveRamTrimAction(level: Int, inForeground: Boolean = false): RamTrimAction = when {
    level >= TRIM_BACKGROUND -> RamTrimAction.AGGRESSIVE_CLEAR_ALL
    level == TRIM_RUNNING_LOW || level == TRIM_RUNNING_CRITICAL ->
      if (inForeground) RamTrimAction.FOREGROUND_TRIM_TO_WINDOW else RamTrimAction.AGGRESSIVE_CLEAR_ALL
    level == TRIM_UI_HIDDEN -> RamTrimAction.BACKGROUND_LIGHT
    else -> RamTrimAction.NONE
  }

  fun shouldTouchFile(lastModifiedMs: Long, nowMs: Long): Boolean =
    lastModifiedMs <= 0L || (nowMs - lastModifiedMs) >= TOUCH_THROTTLE_MS

  fun shouldRequestHideSweep(lastSweepEpochMs: Long, nowMs: Long): Boolean =
    lastSweepEpochMs <= 0L || (nowMs - lastSweepEpochMs) >= HIDE_SWEEP_MIN_INTERVAL_MS

  fun shouldClearWebViewCache(totalBytes: Long, trailerActive: Boolean): Boolean =
    !trailerActive && totalBytes > WEBVIEW_CACHE_THRESHOLD_BYTES

  fun isStaleVersionedDir(dirName: String, currentDirs: Set<String>): Boolean {
    if (dirName in currentDirs) return false
    return VERSIONED_PREFIXES.any { prefix ->
      dirName.startsWith(prefix) && dirName.length > prefix.length &&
        dirName.substring(prefix.length).all { it.isDigit() }
    }
  }

  /**
   * Selects entry IDs to delete for a cache bucket:
   * 1. If [sweepUnprotected] is true, all entries with `protected == false` are selected first.
   * 2. If remaining bytes still exceed [maxBytes], remaining entries are evicted oldest-first
   *    (`lastModifiedMs` ascending, tie-breaking by `id` for determinism) until `<= maxBytes`.
   */
  fun selectEntriesToEvict(
    entries: List<CacheFileEntry>,
    maxBytes: Long,
    sweepUnprotected: Boolean,
  ): List<String> {
    if (entries.isEmpty()) return emptyList()
    val toDelete = mutableListOf<String>()
    val survivors = mutableListOf<CacheFileEntry>()

    for (entry in entries) {
      if (sweepUnprotected && !entry.protected) {
        toDelete += entry.id
      } else {
        survivors += entry
      }
    }

    var totalBytes = survivors.sumOf { it.sizeBytes.coerceAtLeast(0L) }
    if (totalBytes <= maxBytes) return toDelete

    // Evict unprotected survivors first (when sweepUnprotected == false), then protected if still over cap.
    val ordered = survivors.sortedWith(
      compareBy<CacheFileEntry> { it.protected }
        .thenBy { it.lastModifiedMs }
        .thenBy { it.id },
    )
    for (entry in ordered) {
      if (totalBytes <= maxBytes) break
      toDelete += entry.id
      totalBytes -= entry.sizeBytes.coerceAtLeast(0L)
    }
    return toDelete
  }

  /**
   * Computes the set of disk cache filenames belonging to the active [catalog], plus the subset
   * eligible for priority `.l8` retention (Now 1–20 + each dock app's first [channelHeadCount] items).
   */
  fun extractProtectedKeys(
    catalog: LiveCatalog,
    channelHeadCount: Int = 3,
  ): ProtectedCatalogKeys {
    val colorNames = HashSet<String>()
    val ownRawNames = HashSet<String>()
    val priorityGrayNames = HashSet<String>()
    val priorityOwnGrayNames = HashSet<String>()
    val clearLogoHashes = HashSet<String>()

    val priorityItemIds = HashSet<String>()
    catalog.homeItemIds.take(LiveDataRules.NOW_TARGET_COUNT).forEach { priorityItemIds += it }
    for (app in catalog.apps) {
      app.itemIds.take(channelHeadCount).forEach { priorityItemIds += it }
    }

    for (item in catalog.items) {
      val isPriority = item.id in priorityItemIds
      val bp = item.backdropPath.trim()
      if (bp.isNotEmpty()) {
        colorNames += backdropColorFileName(bp)
        if (isPriority) {
          priorityGrayNames += backdropGrayFileName(bp)
        }
      }
      val ownUrl = item.ownImageUrl?.takeIf { !item.tmdbMatched && it.isNotBlank() }
      if (ownUrl != null) {
        ownRawNames += ownRawFileName(ownUrl)
        if (isPriority) {
          priorityOwnGrayNames += ownGrayFileName(ownUrl, item.ownImageCropAspectRatio)
        }
      }
      val logo = item.logoPath?.takeIf { it.isNotBlank() }
      if (logo != null) {
        clearLogoHashes += sha256Hex(logo)
      }
    }

    return ProtectedCatalogKeys(
      colorFileNames = colorNames,
      ownRawFileNames = ownRawNames,
      priorityGrayFileNames = priorityGrayNames,
      priorityOwnGrayFileNames = priorityOwnGrayNames,
      clearLogoHashes = clearLogoHashes,
    )
  }

  fun sha256Hex(raw: String): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray())
    return digest.joinToString("") { "%02x".format(it) }
  }

  fun safeBackdropName(path: String): String =
    if (path.startsWith("http://") || path.startsWith("https://") ||
      path.startsWith("content://") || path.startsWith("file://")
    ) {
      "url_${sha256Hex(path)}"
    } else {
      path.trimStart('/').replace(Regex("[^a-zA-Z0-9._-]"), "_")
    }

  fun backdropColorFileName(path: String): String = "${safeBackdropName(path)}.jpg"

  fun backdropGrayFileName(path: String): String = "${safeBackdropName(path)}_bw1080.l8"

  fun tileFileName(path: String): String = "${safeBackdropName(path)}_w780.jpg"

  fun ownImageCacheKey(url: String, centerCropAspectRatio: Float?): String =
    if (centerCropAspectRatio != null) "$url|crop=${"%.4f".format(Locale.ROOT, centerCropAspectRatio)}" else url

  fun ownRawFileName(url: String): String = "${sha256Hex(url)}_raw.bin"

  fun ownGrayFileName(url: String, centerCropAspectRatio: Float?): String =
    "${sha256Hex(ownImageCacheKey(url, centerCropAspectRatio))}.l8"
}
