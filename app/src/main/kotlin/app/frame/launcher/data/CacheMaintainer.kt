package app.frame.launcher.data

import android.os.Process
import android.os.SystemClock
import android.util.Log
import app.frame.launcher.data.model.LiveCatalog
import app.frame.launcher.domain.rules.CacheBudgetRules
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * §11.6 & §11.10 Automatic on-disk cache maintainer.
 *
 * Runs off the UI thread when the home screen is idle:
 * - Removes stale `.tmp` files and obsolete versioned cache directories (`*_v<old>`).
 * - Sweeps backdrop, own-image, and clearlogo entries that are no longer in the active catalog,
 *   then enforces per-bucket byte caps (LRU by `lastModified`).
 * - Enforces pure-LRU caps on transient search tiles, cast portraits, and analyzer metadata.
 * - Clears Chromium WebView cache directories when their combined size exceeds the threshold
 *   (only when no trailer is active).
 */
class CacheMaintainer(
  private val cacheDir: File,
  private val webViewDirs: List<File> = emptyList(),
  private val currentCinemaZonesDirName: String,
  private val clockMs: () -> Long = { System.currentTimeMillis() },
  private val logger: (String) -> Unit = { msg -> Log.i(CacheBudgetRules.TAG, msg) },
) {
  data class SweepReport(
    val beforeBytes: Long,
    val afterBytes: Long,
    val deletedFiles: Int,
    val deletedStaleDirs: Int,
    val webViewCleared: Boolean,
    val elapsedMs: Long,
  ) {
    val reclaimedBytes: Long get() = (beforeBytes - afterBytes).coerceAtLeast(0L)
  }

  private val sweepMutex = Mutex()
  @Volatile private var lastSweepEpochMs: Long = 0L
  @Volatile private var lastSweepCatalogGenMs: Long = Long.MIN_VALUE
  @Volatile private var extraSweepRequested = false

  /**
   * Asks for one more pass at the next opportunity, for moments the cache grows between the
   * catalog/24 h passes: a finished prep-queue pass and Frame leaving the foreground (§11.6).
   */
  fun requestSweep() {
    extraSweepRequested = true
  }

  /**
   * Requests a hide-triggered sweep only if at least [CacheBudgetRules.HIDE_SWEEP_MIN_INTERVAL_MS]
   * has elapsed since the last completed sweep, avoiding back-to-back eMMC scans when hopping
   * between Frame and another app (§11.6).
   */
  fun requestHideSweep(): Boolean {
    if (!CacheBudgetRules.shouldRequestHideSweep(lastSweepEpochMs, clockMs())) return false
    extraSweepRequested = true
    return true
  }

  @Volatile private var lastPrepPassSeen: Long = 0L

  /** Requests a pass once per newly finished prep pass ([count] only grows). */
  fun notePrepPassCount(count: Long) {
    if (count > lastPrepPassSeen) {
      lastPrepPassSeen = count
      requestSweep()
    }
  }

  fun isSweepDue(catalogGeneratedAtMs: Long): Boolean {
    val now = clockMs()
    val catalogChanged = catalogGeneratedAtMs > 0L && catalogGeneratedAtMs != lastSweepCatalogGenMs
    val routineDue = lastSweepEpochMs == 0L ||
      (now - lastSweepEpochMs) >= CacheBudgetRules.ROUTINE_SWEEP_INTERVAL_MS
    return catalogChanged || routineDue || extraSweepRequested
  }

  /**
   * Runs a full cache maintenance pass if the catalog refreshed or 24 h elapsed since the last pass.
   * Returns `null` if skipped (not due or catalog not yet loaded).
   */
  suspend fun runMaintenanceIfDue(
    catalog: LiveCatalog,
    isTrailerActive: () -> Boolean,
    force: Boolean = false,
  ): SweepReport? {
    if (!force && catalog.items.isEmpty()) return null
    if (!force && !isSweepDue(catalog.generatedAtEpochMs)) return null

    return sweepMutex.withLock {
      if (!force && !isSweepDue(catalog.generatedAtEpochMs)) return@withLock null
      withContext(Dispatchers.IO) {
        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND) }
        // Cleared before the pass so a request arriving mid-pass triggers one more.
        extraSweepRequested = false
        val report = runSweepInternal(catalog, isTrailerActive)
        lastSweepEpochMs = clockMs()
        if (catalog.generatedAtEpochMs > 0L) {
          lastSweepCatalogGenMs = catalog.generatedAtEpochMs
        }
        report
      }
    }
  }

  private fun runSweepInternal(
    catalog: LiveCatalog,
    isTrailerActive: () -> Boolean,
  ): SweepReport {
    val startMs = monotonicMs()
    val nowMs = clockMs()
    val beforeBytes = measureTotalCacheBytes()
    var deletedFiles = 0
    var deletedStaleDirs = 0

    // 1. Delete obsolete versioned directories (e.g. logo_profiles_v11, cinema_zones_v1)
    val currentVersionedDirs = setOf(
      CacheBudgetRules.DIR_LOGO_PROFILES_CURRENT,
      currentCinemaZonesDirName,
      CacheBudgetRules.DIR_BACKDROP_GRAY,
      CacheBudgetRules.DIR_OWN_GRAY,
      CacheBudgetRules.DIR_CLEARLOGOS,
    )
    cacheDir.listFiles()?.forEach { child ->
      if (child.isDirectory && CacheBudgetRules.isStaleVersionedDir(child.name, currentVersionedDirs)) {
        if (runCatching { child.deleteRecursively() }.getOrDefault(false)) {
          deletedStaleDirs++
        }
      }
    }

    // 2. Delete orphaned .tmp files across Frame's cache subdirectories
    val frameSubdirs = listOf(
      CacheBudgetRules.DIR_BACKDROP_COLOR,
      CacheBudgetRules.DIR_BACKDROP_GRAY,
      CacheBudgetRules.DIR_OWN_IMAGES,
      CacheBudgetRules.DIR_OWN_GRAY,
      CacheBudgetRules.DIR_TILES,
      CacheBudgetRules.DIR_CAST_PORTRAITS,
      CacheBudgetRules.DIR_CLEARLOGOS,
      CacheBudgetRules.DIR_LOGO_PROFILES_CURRENT,
      currentCinemaZonesDirName,
    ).map { File(cacheDir, it) }

    for (dir in frameSubdirs) {
      if (!dir.isDirectory) continue
      dir.listFiles()?.forEach { file ->
        if (file.isFile && file.name.endsWith(".tmp")) {
          val ageMs = (nowMs - file.lastModified()).coerceAtLeast(0L)
          if (ageMs >= CacheBudgetRules.STALE_TMP_AGE_MS && file.delete()) {
            deletedFiles++
          }
        }
      }
    }

    // 3. Catalog-aware mark-and-sweep + LRU caps for Frame's image buckets
    val hasCatalog = catalog.items.isNotEmpty()
    val protected = if (hasCatalog) CacheBudgetRules.extractProtectedKeys(catalog) else null

    // 3a. Color backdrops + own raw images (55 MiB cap; sweep non-catalog files when catalog is loaded)
    deletedFiles += pruneFlatDirs(
      dirs = listOf(
        File(cacheDir, CacheBudgetRules.DIR_BACKDROP_COLOR) to (protected?.colorFileNames ?: emptySet()),
        File(cacheDir, CacheBudgetRules.DIR_OWN_IMAGES) to (protected?.ownRawFileNames ?: emptySet()),
      ),
      maxBytes = CacheBudgetRules.BACKDROP_COLOR_MAX_BYTES,
      sweepUnprotected = hasCatalog,
    )

    // 3b. Grayscale .l8 backdrops + own gray .l8 (125 MiB cap; keep priority Now + dock 1–3 + LRU recent)
    // Note: sweepUnprotected=false so recently visited channel 4–20 .l8 files survive until the 125 MiB cap is reached,
    // while non-priority files are always evicted before priority ones.
    deletedFiles += pruneFlatDirs(
      dirs = listOf(
        File(cacheDir, CacheBudgetRules.DIR_BACKDROP_GRAY) to (protected?.priorityGrayFileNames ?: emptySet()),
        File(cacheDir, CacheBudgetRules.DIR_OWN_GRAY) to (protected?.priorityOwnGrayFileNames ?: emptySet()),
      ),
      maxBytes = CacheBudgetRules.BACKDROP_GRAY_MAX_BYTES,
      sweepUnprotected = false,
    )

    // 3c. Clearlogos (12 MiB cap; grouped by sha256 prefix so .png/.gray.l8/.sn.png/.meta delete together)
    deletedFiles += pruneGroupedClearLogos(
      dir = File(cacheDir, CacheBudgetRules.DIR_CLEARLOGOS),
      protectedHashes = protected?.clearLogoHashes ?: emptySet(),
      maxBytes = CacheBudgetRules.CLEARLOGO_MAX_BYTES,
      sweepUnprotected = hasCatalog,
    )

    // 3d. Transient search tiles + cast portraits (8 MiB pure LRU)
    deletedFiles += pruneFlatDirs(
      dirs = listOf(
        File(cacheDir, CacheBudgetRules.DIR_TILES) to emptySet(),
        File(cacheDir, CacheBudgetRules.DIR_CAST_PORTRAITS) to emptySet(),
      ),
      maxBytes = CacheBudgetRules.TRANSIENT_MEDIA_MAX_BYTES,
      sweepUnprotected = false,
    )

    // 3e. Cinema zones + logo profiles metadata (5 MiB pure LRU)
    deletedFiles += pruneFlatDirs(
      dirs = listOf(
        File(cacheDir, currentCinemaZonesDirName) to emptySet(),
        File(cacheDir, CacheBudgetRules.DIR_LOGO_PROFILES_CURRENT) to emptySet(),
      ),
      maxBytes = CacheBudgetRules.METADATA_DIR_MAX_BYTES,
      sweepUnprotected = false,
    )

    // 4. WebView cache threshold sweep (40 MiB, never while trailer is active)
    val webViewBytes = webViewDirs.sumOf { directorySizeBytes(it) }
    var webViewCleared = false
    if (CacheBudgetRules.shouldClearWebViewCache(webViewBytes, isTrailerActive())) {
      for (wvDir in webViewDirs) {
        if (wvDir.exists()) {
          runCatching {
            wvDir.listFiles()?.forEach { child ->
              if (child.deleteRecursively()) deletedFiles++
            }
          }
        }
      }
      webViewCleared = true
    }

    val afterBytes = measureTotalCacheBytes()
    val elapsedMs = (monotonicMs() - startMs).coerceAtLeast(0L)
    val report = SweepReport(
      beforeBytes = beforeBytes,
      afterBytes = afterBytes,
      deletedFiles = deletedFiles,
      deletedStaleDirs = deletedStaleDirs,
      webViewCleared = webViewCleared,
      elapsedMs = elapsedMs,
    )
    runCatching {
      logger(
        "sweep before=${formatMiB(beforeBytes)}MiB after=${formatMiB(afterBytes)}MiB " +
          "reclaimed=${formatMiB(report.reclaimedBytes)}MiB files=$deletedFiles " +
          "staleDirs=$deletedStaleDirs webViewCleared=$webViewCleared ms=$elapsedMs",
      )
    }
    return report
  }

  private fun pruneFlatDirs(
    dirs: List<Pair<File, Set<String>>>,
    maxBytes: Long,
    sweepUnprotected: Boolean,
  ): Int {
    val fileById = HashMap<String, File>()
    val entries = ArrayList<CacheBudgetRules.CacheFileEntry>()
    for ((dir, protectedNames) in dirs) {
      if (!dir.isDirectory) continue
      dir.listFiles()?.forEach { file ->
        if (!file.isFile || file.name.endsWith(".tmp")) return@forEach
        val id = "${dir.name}/${file.name}"
        fileById[id] = file
        entries += CacheBudgetRules.CacheFileEntry(
          id = id,
          sizeBytes = file.length().coerceAtLeast(0L),
          lastModifiedMs = file.lastModified(),
          protected = file.name in protectedNames,
        )
      }
    }
    if (entries.isEmpty()) return 0
    val toEvict = CacheBudgetRules.selectEntriesToEvict(
      entries = entries,
      maxBytes = maxBytes,
      sweepUnprotected = sweepUnprotected,
    )
    var deleted = 0
    for (id in toEvict) {
      if (fileById[id]?.delete() == true) deleted++
    }
    return deleted
  }

  private fun pruneGroupedClearLogos(
    dir: File,
    protectedHashes: Set<String>,
    maxBytes: Long,
    sweepUnprotected: Boolean,
  ): Int {
    if (!dir.isDirectory) return 0
    val filesByHash = HashMap<String, MutableList<File>>()
    dir.listFiles()?.forEach { file ->
      if (!file.isFile || file.name.endsWith(".tmp")) return@forEach
      val hash = file.name.substringBefore('.')
      if (hash.isNotBlank()) {
        filesByHash.getOrPut(hash) { mutableListOf() }.add(file)
      }
    }
    if (filesByHash.isEmpty()) return 0

    val entries = filesByHash.map { (hash, files) ->
      CacheBudgetRules.CacheFileEntry(
        id = hash,
        sizeBytes = files.sumOf { it.length().coerceAtLeast(0L) },
        lastModifiedMs = files.maxOf { it.lastModified() },
        protected = hash in protectedHashes,
      )
    }
    val toEvict = CacheBudgetRules.selectEntriesToEvict(
      entries = entries,
      maxBytes = maxBytes,
      sweepUnprotected = sweepUnprotected,
    )
    var deleted = 0
    for (hash in toEvict) {
      filesByHash[hash]?.forEach { file ->
        if (file.delete()) deleted++
      }
    }
    return deleted
  }

  private fun measureTotalCacheBytes(): Long {
    val cacheBytes = directorySizeBytes(cacheDir)
    val extraWebViewBytes = webViewDirs
      .filterNot { isInside(it, cacheDir) }
      .sumOf { directorySizeBytes(it) }
    return cacheBytes + extraWebViewBytes
  }

  private fun isInside(child: File, parent: File): Boolean {
    val parentPath = parent.absolutePath
    val childPath = child.absolutePath
    return childPath == parentPath || childPath.startsWith(parentPath + File.separator)
  }

  private fun directorySizeBytes(root: File): Long {
    if (!root.exists()) return 0L
    if (root.isFile) return root.length().coerceAtLeast(0L)
    var total = 0L
    val stack = ArrayDeque<File>()
    stack.add(root)
    while (stack.isNotEmpty()) {
      val cur = stack.removeLast()
      cur.listFiles()?.forEach { f ->
        if (f.isDirectory) stack.add(f) else total += f.length().coerceAtLeast(0L)
      }
    }
    return total
  }

  private fun monotonicMs(): Long = try {
    SystemClock.elapsedRealtime()
  } catch (_: Throwable) {
    System.nanoTime() / 1_000_000L
  }

  private fun formatMiB(bytes: Long): String = "%.1f".format(bytes / (1024.0 * 1024.0))

  companion object {
    fun defaultWebViewCacheDirs(cacheDir: File, dataDir: File?): List<File> = buildList {
      add(File(cacheDir, "WebView"))
      if (dataDir != null) {
        add(File(dataDir, "app_webview/Default/Cache"))
        add(File(dataDir, "app_webview/Default/Code Cache"))
        add(File(dataDir, "app_webview/Default/GPUCache"))
      }
    }
  }
}
