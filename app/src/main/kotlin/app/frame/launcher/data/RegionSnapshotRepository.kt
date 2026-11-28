package app.frame.launcher.data

import android.content.Context
import app.frame.launcher.data.model.ProviderMapEntry
import java.io.File
import java.util.Locale
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class RegionSnapshotProvider(
  val id: Int,
  val priority: Int,
  val name: String = "",
)

@Serializable
internal data class RegionPriorityCacheEntry(
  val updatedAtMs: Long,
  val priorities: Map<Int, Int>,
)

@Serializable
internal data class RegionPriorityCacheFile(
  val regions: Map<String, RegionPriorityCacheEntry> = emptyMap(),
)

/**
 * Loads the bundled TMDB watch/provider priority snapshot (`assets/regions.json`) for supported
 * regions (TR, US, GB, DE) and persists weekly background refreshes to internal storage.
 *
 * Regions outside the bundled snapshot return an empty snapshot so live TMDB fetches continue
 * unchanged.
 */
class RegionSnapshotRepository private constructor(
  private val context: Context?,
  private val snapshotOverride: Map<String, List<RegionSnapshotProvider>>?,
  private val cacheDir: File?,
) {
  constructor(context: Context) : this(
    context = context,
    snapshotOverride = null,
    cacheDir = context.filesDir,
  )

  internal constructor(
    snapshot: Map<String, List<RegionSnapshotProvider>>,
    cacheDir: File? = null,
  ) : this(
    context = null,
    snapshotOverride = snapshot.entries.associate { (k, v) -> k.uppercase(Locale.US) to v },
    cacheDir = cacheDir,
  )

  private val json = Json { ignoreUnknownKeys = true }
  private val cacheLock = Any()

  @Volatile
  private var cacheLoaded = false

  private var diskCache: MutableMap<String, RegionPriorityCacheEntry> = linkedMapOf()

  val snapshotByRegion: Map<String, List<RegionSnapshotProvider>> by lazy {
    snapshotOverride ?: run {
      val raw = runCatching {
        requireNotNull(context).assets.open(ASSET_NAME).bufferedReader().use { it.readText() }
      }.getOrNull() ?: return@run emptyMap()
      runCatching {
        json.decodeFromString<Map<String, List<RegionSnapshotProvider>>>(raw)
          .entries
          .associate { (k, v) -> k.uppercase(Locale.US) to v }
      }.getOrDefault(emptyMap())
    }
  }

  private val snapshotProviderIdsByRegion: Map<String, Set<Int>> by lazy {
    snapshotByRegion.mapValues { (_, list) -> list.mapTo(HashSet()) { it.id } }
  }

  fun isBundledRegion(region: String?): Boolean {
    val norm = normalizeRegion(region) ?: return false
    return norm in snapshotByRegion
  }

  /**
   * Returns immediate priorities for [region] if [region] is in the bundled snapshot:
   * weekly-refreshed cached priorities if present, else the bundled snapshot priorities.
   * Returns an empty map for regions outside the bundled snapshot.
   */
  fun prioritiesForRegion(region: String?): Map<Int, Int> {
    val norm = normalizeRegion(region) ?: return emptyMap()
    val bundled = snapshotByRegion[norm] ?: return emptyMap()
    ensureCacheLoaded()
    val cached = synchronized(cacheLock) { diskCache[norm]?.priorities }
    if (!cached.isNullOrEmpty()) return cached
    return bundled.associate { it.id to it.priority }
  }

  fun isRefreshDue(
    region: String?,
    nowMs: Long = System.currentTimeMillis(),
  ): Boolean {
    val norm = normalizeRegion(region) ?: return false
    if (norm !in snapshotByRegion) return false
    ensureCacheLoaded()
    val updatedAt = synchronized(cacheLock) { diskCache[norm]?.updatedAtMs } ?: return true
    return nowMs - updatedAt >= REFRESH_INTERVAL_MS
  }

  fun recordRefreshedPriorities(
    region: String,
    priorities: Map<Int, Int>,
    nowMs: Long = System.currentTimeMillis(),
  ) {
    val norm = normalizeRegion(region) ?: return
    if (norm !in snapshotByRegion || priorities.isEmpty()) return
    ensureCacheLoaded()
    synchronized(cacheLock) {
      diskCache[norm] = RegionPriorityCacheEntry(updatedAtMs = nowMs, priorities = priorities)
      persistCacheLocked()
    }
  }

  fun isGlobalPlatform(entry: ProviderMapEntry): Boolean {
    val regionCount = snapshotProviderIdsByRegion.size
    if (regionCount == 0 || (entry.tmdbProviderIds.isEmpty() && entry.listingFallbackIds.isEmpty())) return false
    val matches = snapshotProviderIdsByRegion.values.count { ids ->
      entry.isListedIn(ids)
    }
    return isGlobalPresenceCount(matches, regionCount)
  }

  fun globalPlatformIds(entries: Collection<ProviderMapEntry>): Set<String> =
    entries.asSequence()
      .filter { isGlobalPlatform(it) }
      .mapTo(HashSet()) { it.id }

  private fun ensureCacheLoaded() {
    if (cacheLoaded) return
    synchronized(cacheLock) {
      if (cacheLoaded) return
      val file = cacheDir?.let { File(it, CACHE_FILE_NAME) }
      if (file != null && file.isFile) {
        val parsed = runCatching {
          json.decodeFromString<RegionPriorityCacheFile>(file.readText())
        }.getOrNull()
        if (parsed != null) {
          parsed.regions.forEach { (k, v) ->
            diskCache[k.uppercase(Locale.US)] = v
          }
        }
      }
      cacheLoaded = true
    }
  }

  private fun persistCacheLocked() {
    val dir = cacheDir ?: return
    runCatching {
      dir.mkdirs()
      File(dir, CACHE_FILE_NAME).writeText(
        json.encodeToString(RegionPriorityCacheFile(diskCache.toMap())),
      )
    }
  }

  companion object {
    const val ASSET_NAME = "regions.json"
    const val CACHE_FILE_NAME = "region_snapshot_cache.json"
    const val REFRESH_INTERVAL_MS = 7L * 24 * 60 * 60 * 1000

    fun normalizeRegion(region: String?): String? =
      region?.trim()?.uppercase(Locale.US)?.takeIf { it.length == 2 }

    fun isGlobalPresenceCount(regionsPresent: Int, totalBundledRegions: Int): Boolean =
      totalBundledRegions > 0 && regionsPresent * 2 >= totalBundledRegions

    /**
     * Merges movie and TV watch-provider lists for one region keeping the lowest (best)
     * `display_priority` per provider ID and sorting ascending by `(priority, id)`.
     */
    fun mergeProviderPriorities(
      movieProviders: List<RegionSnapshotProvider>,
      tvProviders: List<RegionSnapshotProvider>,
    ): List<RegionSnapshotProvider> {
      val merged = linkedMapOf<Int, RegionSnapshotProvider>()
      for (p in movieProviders + tvProviders) {
        val prev = merged[p.id]
        if (prev == null || p.priority < prev.priority) {
          val resolvedName = p.name.ifBlank { prev?.name.orEmpty() }
          merged[p.id] = RegionSnapshotProvider(id = p.id, priority = p.priority, name = resolvedName)
        } else if (prev.name.isBlank() && p.name.isNotBlank()) {
          merged[p.id] = prev.copy(name = p.name)
        }
      }
      return merged.values.sortedWith(compareBy<RegionSnapshotProvider> { it.priority }.thenBy { it.id })
    }
  }
}
