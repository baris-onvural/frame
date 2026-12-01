package app.frame.launcher.data.tmdb

import java.io.File
import java.util.Locale
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

enum class TmdbEndpointFamily(
  val label: String,
  val telemetryParam: String,
) {
  SEARCH("search", "search"),
  DISCOVER("discover", "discover"),
  DETAILS("details", "details"),
  IMAGES("images", "images"),
  WATCH_PROVIDERS("watch_providers", "watch_providers"),
  PERSON("person", "people"),
  OTHER("other", "other"),
}

@Serializable
private data class TmdbDailyCounterState(
  val epochDay: Long = 0L,
  val counts: Map<String, Int> = emptyMap(),
)

/**
 * Counts TMDB API requests per endpoint family per UTC day, logs a once-daily summary under
 * `FrameTmdb`, and emits privacy-safe count-only telemetry (`tmdb_requests_daily`) when a day
 * completes.
 */
class TmdbRequestCounter(
  private val filesDir: File? = null,
  private val logSink: (String) -> Unit = {},
  private val onDailyReport: (Map<String, Int>) -> Unit = {},
  private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
  private val lock = Any()
  private val json = Json {
    ignoreUnknownKeys = true
    prettyPrint = false
  }
  private val stateFile = filesDir?.let { File(it, FILE_NAME) }
  private var loaded = false
  private var state = TmdbDailyCounterState()

  fun recordRequest(path: String, nowMs: Long = clockMs()) {
    val family = classifyEndpointFamily(path)
    val today = epochDayFor(nowMs)
    val completedReport: TmdbDailyCounterState?
    synchronized(lock) {
      ensureLoadedLocked()
      completedReport = rolloverIfNeededLocked(today)
      val updatedCounts = state.counts.toMutableMap()
      updatedCounts[family.label] = (updatedCounts[family.label] ?: 0) + 1
      state = state.copy(epochDay = today, counts = updatedCounts)
      persistLocked()
    }
    if (completedReport != null) {
      emitReport(completedReport)
    }
  }

  fun flushIfNewDay(nowMs: Long = clockMs()) {
    val today = epochDayFor(nowMs)
    val completedReport: TmdbDailyCounterState?
    synchronized(lock) {
      ensureLoadedLocked()
      completedReport = rolloverIfNeededLocked(today)
      if (completedReport != null) {
        persistLocked()
      }
    }
    if (completedReport != null) {
      emitReport(completedReport)
    }
  }

  private fun rolloverIfNeededLocked(today: Long): TmdbDailyCounterState? {
    if (state.epochDay == 0L) {
      state = TmdbDailyCounterState(epochDay = today)
      return null
    }
    if (state.epochDay < today) {
      val previous = state
      state = TmdbDailyCounterState(epochDay = today)
      return previous.takeIf { prev -> prev.counts.values.sum() > 0 }
    }
    return null
  }

  private fun emitReport(report: TmdbDailyCounterState) {
    val counts = TmdbEndpointFamily.entries.associateWith { family ->
      report.counts[family.label] ?: 0
    }
    val total = counts.values.sum()
    if (total <= 0) return

    val logLine = buildString {
      append("DAILY_REQUESTS day=").append(report.epochDay)
      append(" total=").append(total)
      TmdbEndpointFamily.entries.forEach { family ->
        append(' ').append(family.label).append('=').append(counts[family] ?: 0)
      }
    }
    runCatching { logSink(logLine) }

    val telemetryParams = linkedMapOf<String, Int>()
    TmdbEndpointFamily.entries.forEach { family ->
      telemetryParams[family.telemetryParam] = counts[family] ?: 0
    }
    telemetryParams["total"] = total
    runCatching { onDailyReport(telemetryParams) }
  }

  private fun ensureLoadedLocked() {
    if (loaded) return
    loaded = true
    val file = stateFile ?: return
    if (!file.isFile) return
    state = runCatching {
      json.decodeFromString<TmdbDailyCounterState>(file.readText(Charsets.UTF_8))
    }.getOrDefault(TmdbDailyCounterState())
  }

  private fun persistLocked() {
    val file = stateFile ?: return
    runCatching {
      file.parentFile?.mkdirs()
      val tmp = File(file.parentFile, "${file.name}.tmp")
      tmp.writeText(json.encodeToString(state), Charsets.UTF_8)
      if (!tmp.renameTo(file)) {
        file.writeText(tmp.readText(Charsets.UTF_8), Charsets.UTF_8)
        tmp.delete()
      }
    }
  }

  companion object {
    private const val FILE_NAME = "tmdb_request_counts.json"
    private const val MILLIS_PER_DAY = 86_400_000L
    private val DETAIL_PATH_REGEX = Regex("^(movie|tv)/\\d+(/.*)?$")

    fun epochDayFor(nowMs: Long): Long = nowMs / MILLIS_PER_DAY

    fun classifyEndpointFamily(path: String): TmdbEndpointFamily {
      val p = path.trim().trimStart('/').lowercase(Locale.US)
      return when {
        p.startsWith("search/") -> TmdbEndpointFamily.SEARCH
        p.startsWith("discover/") -> TmdbEndpointFamily.DISCOVER
        p.endsWith("/watch/providers") || p.contains("/watch/providers") -> TmdbEndpointFamily.WATCH_PROVIDERS
        p.endsWith("/images") -> TmdbEndpointFamily.IMAGES
        p.startsWith("person/") -> TmdbEndpointFamily.PERSON
        DETAIL_PATH_REGEX.matches(p) -> TmdbEndpointFamily.DETAILS
        else -> TmdbEndpointFamily.OTHER
      }
    }
  }
}
