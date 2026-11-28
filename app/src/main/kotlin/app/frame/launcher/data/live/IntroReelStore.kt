package app.frame.launcher.data.live

import app.frame.launcher.domain.rules.LiveDataRules
import app.frame.launcher.domain.rules.SetupReadinessRules
import app.frame.launcher.ui.onboarding.activeReelCutTimes
import app.frame.launcher.ui.onboarding.bakeIntroReelCutJpeg
import app.frame.launcher.ui.onboarding.computeIntroReelCutSize
import app.frame.launcher.ui.onboarding.cutColorDevelopP
import app.frame.launcher.ui.onboarding.isValidImageHeader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

@Serializable
data class IntroReelManifest(
  val version: Int = 1,
  val cutCount: Int = 0,
  val cuts: List<IntroReelCut> = emptyList(),
)

@Serializable
data class IntroReelCut(
  val mediaType: String,
  val tmdbId: Int,
  val slateTitle: String,
  val slateTitleLanguageTag: String = "en",
  val year: String = "",
  val fileName: String,
  val backdropPath: String = "",
  val width: Int = 0,
  val height: Int = 0,
  val colorDevelopP: Float = 0f,
) {
  val tmdbKey: String get() = "$mediaType:$tmdbId"
}

data class IntroReelInput(
  val mediaType: String,
  val tmdbId: Int,
  val slateTitle: String,
  val slateTitleLanguageTag: String,
  val year: String,
  val backdropPath: String,
) {
  val tmdbKey: String get() = "$mediaType:$tmdbId"
}

enum class IntroReelPlaybackSource(val logValue: String) {
  PACKAGE("package"),
  NONE("none"),
}

data class IntroReelPlaybackPlan<T>(
  val version: Int,
  val cuts: List<IntroReelCut>,
  val preDecoded: Map<Int, T>,
  val dropped: List<String>,
  val source: IntroReelPlaybackSource,
)

/**
 * §8.12.1 Persistent intro reel package stored in `filesDir/intro_reel/`.
 *
 * Separates selection/baking from playback:
 * - Builds in `intro_reel.tmp/`, writes `manifest.json` last, and atomically swaps into `intro_reel/`.
 * - Reuses existing baked cut JPEGs when `(slateTitle, backdropPath, width, height, p)` match.
 * - Playback reads only the current `manifest.json`, dropping missing/undecodable cuts before `t0`.
 */
class IntroReelStore(
  filesDir: File,
  private val cacheDir: File? = null,
  private val cutBaker: (sourceBytes: ByteArray, targetW: Int, targetH: Int, colorDevelopP: Float, destFile: File) -> Boolean =
    ::bakeIntroReelCutJpeg,
  private val imageHeaderValid: (file: File) -> Boolean = ::isValidImageHeader,
) {
  val packageDir: File = File(filesDir, PACKAGE_DIR_NAME)
  private val tmpDir: File = File(filesDir, TMP_DIR_NAME)
  private val oldDir: File = File(filesDir, OLD_DIR_NAME)
  val manifestFile: File = File(packageDir, MANIFEST_FILE_NAME)

  private val json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    prettyPrint = false
  }
  private val buildMutex = Mutex()
  private val swapLock = Any()
  @Volatile private var activePlaybacks = 0
  @Volatile private var legacyCleaned = false

  fun cutFile(fileName: String): File = File(packageDir, fileName)

  fun hasManifest(): Boolean = readManifest() != null

  fun beginPlayback() {
    synchronized(swapLock) {
      activePlaybacks++
    }
  }

  fun endPlayback() {
    synchronized(swapLock) {
      if (activePlaybacks > 0) activePlaybacks--
    }
  }

  fun cleanupLegacyCachesOnce() {
    if (legacyCleaned || cacheDir == null) return
    legacyCleaned = true
    for (dirName in LEGACY_CACHE_DIRS) {
      val dir = File(cacheDir, dirName)
      if (dir.exists()) {
        runCatching { dir.deleteRecursively() }
      }
    }
  }

  fun readManifest(): IntroReelManifest? {
    cleanupLegacyCachesOnce()
    synchronized(swapLock) {
      val oldManifest = File(oldDir, MANIFEST_FILE_NAME)
      if (!manifestFile.isFile && oldManifest.isFile) {
        if (!packageDir.exists() || packageDir.listFiles().isNullOrEmpty()) {
          if (packageDir.exists()) packageDir.deleteRecursively()
          oldDir.renameTo(packageDir)
        }
      }
      if (!manifestFile.isFile) return null
      return runCatching {
        json.decodeFromString<IntroReelManifest>(manifestFile.readText(Charsets.UTF_8))
      }.getOrNull()
    }
  }

  /**
   * Builds a new intro reel package from [inputs] into `intro_reel.tmp/`, writes `manifest.json` last,
   * and atomically swaps it into `intro_reel/`.
   *
   * Returns:
   * - the current [IntroReelManifest] untouched when [inputs] matches the current manifest and all cut files exist,
   * - the newly swapped [IntroReelManifest] on success, or
   * - `null` if no cuts could be prepared or an incomplete build aborted (old package left intact).
   */
  suspend fun buildPackage(
    inputs: List<IntroReelInput>,
    fetchSourceBytes: suspend (backdropPath: String) -> ByteArray?,
    onCutProgress: ((done: Int, total: Int) -> Unit)? = null,
  ): IntroReelManifest? {
    val normalized = normalizeInputs(inputs)
    if (normalized.isEmpty()) return null

    return buildMutex.withLock {
      cleanupLegacyCachesOnce()
      val existing = readManifest()
      if (existing != null && matchesManifest(existing, normalized)) {
        onCutProgress?.invoke(normalized.size, normalized.size)
        return@withLock existing
      }

      if (tmpDir.exists()) tmpDir.deleteRecursively()
      if (!tmpDir.mkdirs() && !tmpDir.isDirectory) return@withLock null

      try {
        val tentativeCount = normalized.size
        val tentativeCutTimes = activeReelCutTimes(tentativeCount)
        val completed = AtomicInteger(0)
        val downloadSemaphore = Semaphore(LiveDataRules.TMDB_CONCURRENCY_LIMIT)
        val bytesByBackdrop = HashMap<String, ByteArray>()
        val bytesLock = Any()

        data class PreparedCut(
          val input: IntroReelInput,
          val initialBytes: ByteArray?,
          val hadReusable: Boolean,
        )

        val fetched = coroutineScope {
          normalized.mapIndexed { idx, inp ->
            async {
              currentCoroutineContext().ensureActive()
              val (tentW, tentH) = computeIntroReelCutSize(idx, tentativeCount)
              val tentP = cutColorDevelopP(idx, tentativeCutTimes)
              val reusable = findReusableCut(existing, inp, tentW, tentH, tentP)
              val bytes = if (reusable != null) {
                null
              } else {
                val cachedBytes = synchronized(bytesLock) { bytesByBackdrop[inp.backdropPath] }
                cachedBytes ?: run {
                  var fetchedBytes = downloadSemaphore.withPermit {
                    fetchSourceBytes(inp.backdropPath)
                  }
                  if (fetchedBytes == null || fetchedBytes.isEmpty()) {
                    delay(SetupReadinessRules.retryDelayMs(0))
                    currentCoroutineContext().ensureActive()
                    fetchedBytes = downloadSemaphore.withPermit {
                      fetchSourceBytes(inp.backdropPath)
                    }
                  }
                  if (fetchedBytes != null && fetchedBytes.isNotEmpty()) {
                    synchronized(bytesLock) { bytesByBackdrop[inp.backdropPath] = fetchedBytes }
                  }
                  fetchedBytes
                }
              }
              val doneNow = completed.incrementAndGet()
              onCutProgress?.invoke(doneNow, tentativeCount)
              if (reusable != null || (bytes != null && bytes.isNotEmpty())) {
                PreparedCut(inp, bytes, reusable != null)
              } else {
                null
              }
            }
          }.awaitAll().filterNotNull()
        }

        if (fetched.isEmpty()) return@withLock null

        val finalCount = fetched.size
        val finalCutTimes = activeReelCutTimes(finalCount)
        val builtCuts = ArrayList<IntroReelCut>(finalCount)

        for ((idx, item) in fetched.withIndex()) {
          currentCoroutineContext().ensureActive()
          val inp = item.input
          val (targetW, targetH) = computeIntroReelCutSize(idx, finalCount)
          val p = cutColorDevelopP(idx, finalCutTimes)
          val fileName = cutFileName(idx, inp.mediaType, inp.tmdbId)
          val destFile = File(tmpDir, fileName)

          val reusable = findReusableCut(existing, inp, targetW, targetH, p)
          val ok = if (reusable != null) {
            runCatching {
              reusable.copyTo(destFile, overwrite = true)
              destFile.isFile && destFile.length() > 0L
            }.getOrDefault(false)
          } else {
            val bytes = item.initialBytes
              ?: synchronized(bytesLock) { bytesByBackdrop[inp.backdropPath] }
              ?: fetchSourceBytes(inp.backdropPath)?.also {
                if (it.isNotEmpty()) synchronized(bytesLock) { bytesByBackdrop[inp.backdropPath] = it }
              }
            if (bytes == null || bytes.isEmpty()) {
              false
            } else {
              runCatching {
                cutBaker(bytes, targetW, targetH, p, destFile)
              }.getOrDefault(false)
            }
          }

          if (!ok || !destFile.isFile || destFile.length() <= 0L) {
            // Incomplete build: abort before writing manifest and keep old package untouched.
            return@withLock null
          }

          builtCuts += IntroReelCut(
            mediaType = inp.mediaType,
            tmdbId = inp.tmdbId,
            slateTitle = inp.slateTitle,
            slateTitleLanguageTag = inp.slateTitleLanguageTag,
            year = inp.year,
            fileName = fileName,
            backdropPath = inp.backdropPath,
            width = targetW,
            height = targetH,
            colorDevelopP = p,
          )
        }

        // Write manifest LAST into tmpDir.
        val nextVersion = (existing?.version ?: 0) + 1
        val manifest = IntroReelManifest(
          version = nextVersion,
          cutCount = builtCuts.size,
          cuts = builtCuts,
        )
        val tmpManifest = File(tmpDir, "$MANIFEST_FILE_NAME.tmp")
        val finalTmpManifest = File(tmpDir, MANIFEST_FILE_NAME)
        tmpManifest.writeText(json.encodeToString(manifest), Charsets.UTF_8)
        if (!tmpManifest.renameTo(finalTmpManifest)) {
          finalTmpManifest.writeText(tmpManifest.readText(Charsets.UTF_8), Charsets.UTF_8)
          tmpManifest.delete()
        }
        if (!finalTmpManifest.isFile) return@withLock null

        // Wait briefly if playback is currently reading files from packageDir.
        var waitedMs = 0L
        while (activePlaybacks > 0 && waitedMs < MAX_PLAYBACK_WAIT_MS) {
          delay(PLAYBACK_POLL_MS)
          waitedMs += PLAYBACK_POLL_MS
        }

        val swapped = synchronized(swapLock) {
          if (oldDir.exists()) oldDir.deleteRecursively()
          val hadExisting = packageDir.exists()
          if (hadExisting && !packageDir.renameTo(oldDir)) {
            return@synchronized false
          }
          if (!tmpDir.renameTo(packageDir)) {
            if (hadExisting && oldDir.exists() && !packageDir.exists()) {
              oldDir.renameTo(packageDir)
            }
            return@synchronized false
          }
          if (oldDir.exists()) oldDir.deleteRecursively()
          true
        }
        if (swapped) manifest else null
      } finally {
        if (tmpDir.exists()) {
          runCatching { tmpDir.deleteRecursively() }
        }
      }
    }
  }

  /**
   * Prepares playback cuts before `t0`:
   * - Reads only the current `manifest.json` (no catalog dependency, no network).
   * - Drops cuts whose file is missing, duplicated, or undecodable before `t0`.
   * - Decodes in cut order, gating on the first [gateCount] (4) cuts up to [gateTimeoutMs] (1.5 s).
   */
  suspend fun <T> prepareBeforeT0(
    gateCount: Int = PLAYBACK_GATE_COUNT,
    gateTimeoutMs: Long = PLAYBACK_GATE_TIMEOUT_MS,
    decodeBitmap: suspend (File) -> T?,
    recycleBitmap: (T) -> Unit = {},
  ): IntroReelPlaybackPlan<T> {
    val manifest = readManifest() ?: return IntroReelPlaybackPlan(
      version = 0,
      cuts = emptyList(),
      preDecoded = emptyMap(),
      dropped = emptyList(),
      source = IntroReelPlaybackSource.NONE,
    )

    val dropped = mutableListOf<String>()
    val validCuts = mutableListOf<IntroReelCut>()
    val seenKeys = HashSet<String>()

    for (cut in manifest.cuts) {
      val key = cut.tmdbKey
      if (key in seenKeys) {
        dropped += cut.fileName
        continue
      }
      val file = cutFile(cut.fileName)
      if (file.isFile && file.length() > 0L && imageHeaderValid(file)) {
        seenKeys += key
        validCuts += cut
      } else {
        dropped += cut.fileName
      }
    }

    if (validCuts.isEmpty()) {
      return IntroReelPlaybackPlan(
        version = manifest.version,
        cuts = emptyList(),
        preDecoded = emptyMap(),
        dropped = dropped,
        source = IntroReelPlaybackSource.PACKAGE,
      )
    }

    val survivingCuts = mutableListOf<IntroReelCut>()
    val preDecoded = LinkedHashMap<Int, T>()
    val attemptedIndices = HashSet<Int>()

    try {
      withTimeoutOrNull(gateTimeoutMs) {
        for (i in validCuts.indices) {
          currentCoroutineContext().ensureActive()
          val cut = validCuts[i]
          attemptedIndices += i
          val bmp = decodeBitmap(cutFile(cut.fileName))
          if (bmp != null) {
            val survivingIdx = survivingCuts.size
            survivingCuts += cut
            preDecoded[survivingIdx] = bmp
            if (preDecoded.size >= gateCount) break
          } else {
            dropped += cut.fileName
          }
        }
      }
      // Append remaining unattempted valid cuts in order for post-t0 background decoding.
      for (i in validCuts.indices) {
        if (i !in attemptedIndices) {
          survivingCuts += validCuts[i]
        }
      }
    } catch (ce: CancellationException) {
      preDecoded.values.forEach(recycleBitmap)
      throw ce
    }

    return IntroReelPlaybackPlan(
      version = manifest.version,
      cuts = survivingCuts,
      preDecoded = preDecoded,
      dropped = dropped,
      source = IntroReelPlaybackSource.PACKAGE,
    )
  }

  private fun normalizeInputs(inputs: List<IntroReelInput>): List<IntroReelInput> {
    if (inputs.isEmpty()) return emptyList()
    val out = ArrayList<IntroReelInput>(minOf(inputs.size, SetupReadinessRules.REEL_IMAGE_COUNT))
    val seen = HashSet<String>()
    for (inp in inputs) {
      if (inp.mediaType != "movie" && inp.mediaType != "tv") continue
      if (inp.tmdbId <= 0 || inp.backdropPath.isBlank() || inp.slateTitle.isBlank()) continue
      if (seen.add(inp.tmdbKey)) {
        out += inp
        if (out.size >= SetupReadinessRules.REEL_IMAGE_COUNT) break
      }
    }
    return out
  }

  private fun matchesManifest(
    manifest: IntroReelManifest,
    normalized: List<IntroReelInput>,
  ): Boolean {
    if (manifest.cuts.size != normalized.size || normalized.isEmpty()) return false
    val cutTimes = activeReelCutTimes(normalized.size)
    for (i in normalized.indices) {
      val cut = manifest.cuts[i]
      val inp = normalized[i]
      if (cut.mediaType != inp.mediaType ||
        cut.tmdbId != inp.tmdbId ||
        cut.slateTitle != inp.slateTitle ||
        cut.slateTitleLanguageTag != inp.slateTitleLanguageTag ||
        cut.year != inp.year ||
        cut.backdropPath != inp.backdropPath
      ) {
        return false
      }
      val (expectedW, expectedH) = computeIntroReelCutSize(i, normalized.size)
      val expectedP = cutColorDevelopP(i, cutTimes)
      if (cut.width != expectedW || cut.height != expectedH || abs(cut.colorDevelopP - expectedP) >= 1e-4f) {
        return false
      }
      val file = cutFile(cut.fileName)
      if (!file.isFile || file.length() <= 0L) return false
    }
    return true
  }

  private fun findReusableCut(
    manifest: IntroReelManifest?,
    input: IntroReelInput,
    targetW: Int,
    targetH: Int,
    colorDevelopP: Float,
  ): File? {
    if (manifest == null) return null
    for (cut in manifest.cuts) {
      if (cut.slateTitle == input.slateTitle &&
        cut.backdropPath == input.backdropPath &&
        cut.width == targetW &&
        cut.height == targetH &&
        abs(cut.colorDevelopP - colorDevelopP) < 1e-4f
      ) {
        val f = cutFile(cut.fileName)
        if (f.isFile && f.length() > 0L) return f
      }
    }
    return null
  }

  private fun cutFileName(index: Int, mediaType: String, tmdbId: Int): String =
    "cut_${"%02d".format(Locale.ROOT, index)}_${mediaType}_$tmdbId.jpg"

  companion object {
    const val PACKAGE_DIR_NAME = "intro_reel"
    const val TMP_DIR_NAME = "intro_reel.tmp"
    const val OLD_DIR_NAME = "intro_reel.old"
    const val MANIFEST_FILE_NAME = "manifest.json"
    const val PLAYBACK_GATE_COUNT = 4
    const val PLAYBACK_GATE_TIMEOUT_MS = 1_500L
    private const val MAX_PLAYBACK_WAIT_MS = 5_000L
    private const val PLAYBACK_POLL_MS = 50L
    private val LEGACY_CACHE_DIRS = listOf("onboarding_reel_v1", "onboarding_reel_src")
  }
}
