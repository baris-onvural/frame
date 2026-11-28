package app.frame.launcher.data.tv

import app.frame.launcher.domain.rules.LiveDataRules
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest

@Serializable
data class PackageFreshnessRecord(
  val firstSeenAtMs: Long = 0L,
  val lastChangedAtMs: Long = 0L,
  val lastDigest: String = "",
  val baselineCompleted: Boolean = false,
)

@Serializable
data class TvFreshnessStore(
  val packages: Map<String, PackageFreshnessRecord> = emptyMap(),
)

data class FreshnessEvaluation(
  val freshPrograms: List<TvProgramRecord>,
  val isStale: Boolean,
  val isDay1Baseline: Boolean,
)

/**
 * §11.5 — Persists daily freshness and staleness (7-day) tracking for Android TV channel lists on disk.
 * On day 1, computes the lower bound of the newest 10% slice across all `preview_program` `_id` values;
 * any package whose newest row falls below this cutoff is marked stale.
 * On subsequent days, tracks 7-day changes via `(title + id)` hashes.
 */
class TvFreshnessTracker(private val filesDir: File) {
  private val json = Json {
    ignoreUnknownKeys = true
    prettyPrint = false
  }
  private val stateFile = File(filesDir, LiveDataRules.FILE_TV_FRESHNESS)

  fun evaluate(
    programsByPackage: Map<String, List<TvProgramRecord>>,
    allTableRowIds: List<Long> = programsByPackage.values.flatten().map { it.rowId },
    nowMs: Long = System.currentTimeMillis(),
  ): Map<String, FreshnessEvaluation> {
    val previous = readStore()
    val updated = previous.packages.toMutableMap()
    val result = linkedMapOf<String, FreshnessEvaluation>()

    val day1ThresholdRowId: Double? = if (allTableRowIds.isNotEmpty()) {
      val minId = allTableRowIds.min()
      val maxId = allTableRowIds.max()
      maxId - (maxId - minId) * LiveDataRules.TV_DAY1_TOP_RATIO
    } else {
      null
    }

    programsByPackage.forEach { (packageName, rawList) ->
      if (rawList.isEmpty()) return@forEach
      val sorted = rawList.sortedByDescending { it.rowId }
      val digest = computeDigest(sorted)
      val prev = updated[packageName]

      if (prev == null || !prev.baselineCompleted) {
        val newestRowId = sorted.first().rowId
        val day1Stale = day1ThresholdRowId != null && newestRowId.toDouble() < day1ThresholdRowId
        updated[packageName] = PackageFreshnessRecord(
          firstSeenAtMs = nowMs,
          lastChangedAtMs = if (day1Stale) nowMs - LiveDataRules.TV_FRESHNESS_STALE_MS else nowMs,
          lastDigest = digest,
          baselineCompleted = true,
        )
        result[packageName] = FreshnessEvaluation(
          freshPrograms = if (day1Stale) emptyList() else sorted,
          isStale = day1Stale,
          isDay1Baseline = true,
        )
      } else if (digest != prev.lastDigest) {
        updated[packageName] = prev.copy(
          lastChangedAtMs = nowMs,
          lastDigest = digest,
        )
        result[packageName] = FreshnessEvaluation(
          freshPrograms = sorted,
          isStale = false,
          isDay1Baseline = false,
        )
      } else {
        val elapsedMs = nowMs - prev.lastChangedAtMs
        val stale = elapsedMs >= LiveDataRules.TV_FRESHNESS_STALE_MS
        result[packageName] = FreshnessEvaluation(
          freshPrograms = if (stale) emptyList() else sorted,
          isStale = stale,
          isDay1Baseline = false,
        )
      }
    }

    writeStore(TvFreshnessStore(updated))
    return result
  }

  private fun computeDigest(programs: List<TvProgramRecord>): String {
    val canonical = programs
      .sortedBy { it.rowId }
      .joinToString("\n") { "${it.rowId}:${it.title.trim().lowercase()}" }
    val bytes = MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray(Charsets.UTF_8))
    return bytes.joinToString("") { "%02x".format(it) }
  }

  private fun readStore(): TvFreshnessStore {
    if (!stateFile.isFile) return TvFreshnessStore()
    return runCatching {
      json.decodeFromString<TvFreshnessStore>(stateFile.readText(Charsets.UTF_8))
    }.getOrDefault(TvFreshnessStore())
  }

  private fun writeStore(store: TvFreshnessStore) {
    runCatching {
      filesDir.mkdirs()
      val tmp = File(filesDir, "${stateFile.name}.tmp")
      tmp.writeText(json.encodeToString(store), Charsets.UTF_8)
      if (!tmp.renameTo(stateFile)) {
        stateFile.writeText(tmp.readText(Charsets.UTF_8), Charsets.UTF_8)
        tmp.delete()
      }
    }
  }
}
