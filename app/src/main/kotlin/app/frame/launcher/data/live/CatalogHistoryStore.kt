package app.frame.launcher.data.live

import app.frame.launcher.data.tmdb.TmdbClient
import app.frame.launcher.data.tmdb.TmdbDetailResponse
import app.frame.launcher.data.tmdb.TmdbWatchProvidersSection
import app.frame.launcher.domain.rules.LiveDataRules
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.lang.ref.SoftReference
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

@Serializable
data class SeenHistoryStore(
  val epochDaysByKey: Map<String, List<Long>> = emptyMap(),
)

@Serializable
data class CachedTmdbDetail(
  val cachedAtMs: Long,
  val detail: TmdbDetailResponse,
  val languageTag: String = "",
  val schemaVersion: Int = 1,
)

private const val DETAIL_CACHE_SCHEMA_VERSION = 6
private const val MAX_DETAIL_CACHE_ENTRIES = 480

@Serializable
data class TmdbDetailCacheStore(
  val entries: Map<String, CachedTmdbDetail> = emptyMap(),
)

@Serializable
data class CachedTmdbMatch(
  val cachedAtMs: Long,
  val mediaType: String?,
  val tmdbId: Int?,
)

@Serializable
data class TmdbMatchCacheStore(
  val entries: Map<String, CachedTmdbMatch> = emptyMap(),
)

@Serializable
data class CachedPersonSearchItem(
  val mediaType: String,
  val tmdbId: Int,
  val title: String,
  val englishTitle: String? = null,
  val originalTitle: String? = null,
  val originalLanguage: String = "",
  val backdropPath: String = "",
  val posterPath: String? = null,
  val overview: String = "",
  val year: String = "",
  val matchedAppIds: List<String> = emptyList(),
  val notInApps: Boolean = false,
  val popularity: Double = 0.0,
  val isDirectorOrCreator: Boolean = false,
  val titleLanguageTag: String = "",
  val logoPath: String? = null,
  val genreIds: List<Int> = emptyList(),
)

@Serializable
data class CachedPersonSearchResult(
  val epochDay: Long,
  val items: List<CachedPersonSearchItem> = emptyList(),
  val nextMoviePage: Int = 2,
  val totalMoviePages: Int = 1,
  val schemaVersion: Int = 1,
)

@Serializable
data class PersonSearchCacheStore(
  val entries: Map<String, CachedPersonSearchResult> = emptyMap(),
)

/**
 * Disk-backed impression decay (`seen_history`), TMDB detail cache, TV title match cache,
 * and per-day person search cache (§8.14, §11.3, §11.5).
 */
class CatalogHistoryStore(private val filesDir: File) {
  private val json = Json {
    ignoreUnknownKeys = true
    prettyPrint = false
  }

  private val seenFile = File(filesDir, LiveDataRules.FILE_SEEN_HISTORY)
  private val detailCacheFile = File(filesDir, LiveDataRules.FILE_TMDB_DETAIL_CACHE)
  private val matchCacheFile = File(filesDir, LiveDataRules.FILE_TMDB_MATCH_CACHE)
  private val personSearchCacheFile = File(filesDir, LiveDataRules.FILE_PERSON_SEARCH_CACHE)
  private val personSearchLock = Any()
  private var personSearchMemDay: Long = Long.MIN_VALUE
  private var personSearchMemEntries: MutableMap<String, CachedPersonSearchResult>? = null
  private val detailLock = Any()
  private var detailMemRef: SoftReference<MutableMap<String, CachedTmdbDetail>>? = null

  fun epochDayFor(epochMs: Long): Long =
    Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()).toLocalDate().toEpochDay()

  fun readSeenHistory(): SeenHistoryStore = readJson(seenFile, SeenHistoryStore())

  fun isBlockedByConsecutiveCap(
    seen: SeenHistoryStore,
    key: String,
    todayEpochDay: Long,
  ): Boolean {
    val days = seen.epochDaysByKey[key].orEmpty().toSet()
    if (days.isEmpty()) return false
    var streak = 0
    for (offset in 1..LiveDataRules.MAX_CONSECUTIVE_SEEN_DAYS) {
      if ((todayEpochDay - offset) in days) {
        streak++
      } else {
        break
      }
    }
    return streak >= LiveDataRules.MAX_CONSECUTIVE_SEEN_DAYS
  }

  fun impressionDecayPenalty(
    seen: SeenHistoryStore,
    key: String,
    todayEpochDay: Long,
  ): Double {
    val recentCount = seen.epochDaysByKey[key].orEmpty().count { day ->
      day in (todayEpochDay - 6)..(todayEpochDay - 1)
    }
    return 1.0 / (1.0 + recentCount * 0.65)
  }

  fun recordNowSeen(keys: List<String>, todayEpochDay: Long) {
    val store = readJson(seenFile, SeenHistoryStore())
    val cutoff = todayEpochDay - LiveDataRules.SEEN_HISTORY_RETENTION_DAYS
    val updated = store.epochDaysByKey
      .mapValues { (_, days) -> days.filter { it >= cutoff } }
      .filterValues { it.isNotEmpty() }
      .toMutableMap()

    keys.distinct().forEach { key ->
      val list = (updated[key].orEmpty() + todayEpochDay).distinct().sorted()
      updated[key] = list
    }
    writeJson(seenFile, SeenHistoryStore(updated))
  }

  private fun detailStoreKey(itemKey: String, languageSignature: String): String =
    if (languageSignature.isBlank()) itemKey else "$itemKey|$languageSignature"

  private fun filterDetailEntries(
    entries: Map<String, CachedTmdbDetail>,
    nowMs: Long,
    requiredLanguageTag: String,
  ): MutableMap<String, TmdbDetailResponse> {
    val out = linkedMapOf<String, TmdbDetailResponse>()
    entries.forEach { (storeKey, cached) ->
      val langMatches = requiredLanguageTag.isBlank() ||
        cached.languageTag.equals(requiredLanguageTag, ignoreCase = true)
      if (langMatches &&
        cached.schemaVersion >= DETAIL_CACHE_SCHEMA_VERSION &&
        nowMs - cached.cachedAtMs <= LiveDataRules.DETAIL_CACHE_TTL_MS
      ) {
        val sep = storeKey.indexOf('|')
        val itemKey = if (sep > 0) storeKey.substring(0, sep) else storeKey
        out[itemKey] = cached.detail
      }
    }
    return out
  }

  private fun readDetailStoreFromDisk(): Map<String, CachedTmdbDetail> {
    if (!detailCacheFile.isFile) return emptyMap()
    // Guard against unpruned legacy v4 caches (e.g. 32 MB) causing an OOM spike on read.
    if (detailCacheFile.length() > 4L * 1024L * 1024L) {
      runCatching { detailCacheFile.delete() }
      return emptyMap()
    }
    return readJson(detailCacheFile, TmdbDetailCacheStore()).entries
  }

  fun peekDetailCacheInMemory(nowMs: Long, requiredLanguageTag: String = ""): MutableMap<String, TmdbDetailResponse>? =
    synchronized(detailLock) {
      val mem = detailMemRef?.get() ?: return@synchronized null
      filterDetailEntries(mem, nowMs, requiredLanguageTag)
    }

  fun hasDetail(itemKey: String, nowMs: Long, requiredLanguageTag: String = ""): Boolean {
    if (itemKey.isBlank()) return false
    val loaded = loadDetailCache(nowMs, requiredLanguageTag)
    return itemKey in loaded
  }

  fun loadDetailCache(nowMs: Long, requiredLanguageTag: String = ""): MutableMap<String, TmdbDetailResponse> =
    synchronized(detailLock) {
      val mem = detailMemRef?.get() ?: readDetailStoreFromDisk()
        .filterValues {
          it.schemaVersion >= DETAIL_CACHE_SCHEMA_VERSION &&
            nowMs - it.cachedAtMs <= LiveDataRules.DETAIL_CACHE_TTL_MS
        }
        .toMutableMap()
        .also { detailMemRef = SoftReference(it) }
      filterDetailEntries(mem, nowMs, requiredLanguageTag)
    }

  fun saveDetailCache(
    entries: Map<String, TmdbDetailResponse>,
    nowMs: Long,
    languageTag: String = "",
    keptRegions: Set<String> = emptySet(),
    keptOverviewLangs: Set<String> = setOf("en"),
  ) =
    synchronized(detailLock) {
      val old = detailMemRef?.get() ?: readDetailStoreFromDisk()
      val merged = linkedMapOf<String, CachedTmdbDetail>()
      old.forEach { (k, v) ->
        if (v.schemaVersion >= DETAIL_CACHE_SCHEMA_VERSION &&
          nowMs - v.cachedAtMs <= LiveDataRules.DETAIL_CACHE_TTL_MS &&
          v.languageTag.isNotBlank()
        ) {
          val sep = k.indexOf('|')
          val itemKey = if (sep > 0) k.substring(0, sep) else k
          merged[detailStoreKey(itemKey, v.languageTag)] = v
        }
      }
      entries.forEach { (k, detail) ->
        val pruned = pruneDetailForCache(detail, keptRegions = keptRegions, keptOverviewLangs = keptOverviewLangs)
        merged[detailStoreKey(k, languageTag)] = CachedTmdbDetail(
          cachedAtMs = nowMs,
          detail = pruned,
          languageTag = languageTag,
          schemaVersion = DETAIL_CACHE_SCHEMA_VERSION,
        )
      }
      val bounded = if (merged.size > MAX_DETAIL_CACHE_ENTRIES) {
        merged.entries
          .sortedByDescending { it.value.cachedAtMs }
          .take(MAX_DETAIL_CACHE_ENTRIES)
          .associateTo(linkedMapOf()) { it.key to it.value }
      } else {
        merged
      }
      detailMemRef = SoftReference(bounded)
      writeJson(detailCacheFile, TmdbDetailCacheStore(bounded))
    }

  companion object {
    /**
     * Strips unused countries, overviews, full cast/crew lists, and excess images/videos from
     * [TmdbDetailResponse] before storing in memory or disk cache (§11.9).
     */
    fun pruneDetailForCache(
      detail: TmdbDetailResponse,
      keptRegions: Set<String> = emptySet(),
      keptOverviewLangs: Set<String> = setOf("en"),
    ): TmdbDetailResponse {
      val normRegions = keptRegions.map { it.trim().uppercase(Locale.US) }.filter { it.isNotBlank() }.toSet()
      val baseTrimmed = TmdbClient.trimDetailAtParse(
        detail = detail,
        region = normRegions.firstOrNull().orEmpty(),
        summaryLanguage = detail.summaryLang ?: keptOverviewLangs.firstOrNull() ?: "en-US",
      )
      if (normRegions.size <= 1) return baseTrimmed
      val multiRegionWatch = detail.watchProviders?.let { wp ->
        TmdbWatchProvidersSection(
          results = wp.results.filterKeys { it.uppercase(Locale.US) in normRegions },
        )
      }
      return baseTrimmed.copy(watchProviders = multiRegionWatch)
    }
  }

  fun loadMatchCache(nowMs: Long): MutableMap<String, CachedTmdbMatch> {
    val store = readJson(matchCacheFile, TmdbMatchCacheStore())
    val out = linkedMapOf<String, CachedTmdbMatch>()
    store.entries.forEach { (key, cached) ->
      if (nowMs - cached.cachedAtMs <= LiveDataRules.MATCH_CACHE_TTL_MS) {
        out[key] = cached
      }
    }
    return out
  }

  fun saveMatchCache(entries: Map<String, CachedTmdbMatch>, nowMs: Long) {
    val filtered = entries.filterValues { nowMs - it.cachedAtMs <= LiveDataRules.MATCH_CACHE_TTL_MS }
    writeJson(matchCacheFile, TmdbMatchCacheStore(filtered))
  }

  fun loadPersonSearchCache(cacheKey: String, todayEpochDay: Long): CachedPersonSearchResult? = synchronized(personSearchLock) {
    val currentVersion = LiveDataRules.PERSON_SEARCH_CACHE_VERSION
    val mem = personSearchMemEntries
    if (mem != null && personSearchMemDay == todayEpochDay) {
      return mem[cacheKey]?.takeIf { it.epochDay == todayEpochDay && it.schemaVersion == currentVersion }
    }
    val disk = readJson(personSearchCacheFile, PersonSearchCacheStore())
    val todayEntries = disk.entries
      .filterValues { it.epochDay == todayEpochDay && it.schemaVersion == currentVersion }
      .toMutableMap()
    personSearchMemDay = todayEpochDay
    personSearchMemEntries = todayEntries
    return todayEntries[cacheKey]
  }

  fun savePersonSearchCache(cacheKey: String, result: CachedPersonSearchResult) = synchronized(personSearchLock) {
    val currentDay = result.epochDay
    val currentVersion = LiveDataRules.PERSON_SEARCH_CACHE_VERSION
    val base = if (personSearchMemEntries != null && personSearchMemDay == currentDay) {
      personSearchMemEntries!!
    } else {
      readJson(personSearchCacheFile, PersonSearchCacheStore())
        .entries
        .filterValues { it.epochDay == currentDay && it.schemaVersion == currentVersion }
        .toMutableMap()
    }
    base.entries.removeIf { it.value.epochDay != currentDay || it.value.schemaVersion != currentVersion }
    base[cacheKey] = result
    personSearchMemDay = currentDay
    personSearchMemEntries = base
    writeJson(personSearchCacheFile, PersonSearchCacheStore(base))
  }

  private inline fun <reified T> readJson(file: File, default: T): T {
    if (!file.isFile) return default
    return runCatching {
      json.decodeFromString<T>(file.readText(Charsets.UTF_8))
    }.getOrDefault(default)
  }

  private inline fun <reified T> writeJson(file: File, value: T) {
    runCatching {
      filesDir.mkdirs()
      val tmp = File(filesDir, "${file.name}.tmp")
      tmp.writeText(json.encodeToString(value), Charsets.UTF_8)
      if (!tmp.renameTo(file)) {
        file.writeText(tmp.readText(Charsets.UTF_8), Charsets.UTF_8)
        tmp.delete()
      }
    }
  }
}
