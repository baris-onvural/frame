package app.frame.launcher.data

import android.content.Context
import app.frame.launcher.data.model.ProviderMapEntry
import app.frame.launcher.data.model.ProviderMapFile
import kotlinx.serialization.json.Json

/**
 * §8.3 & §11.2 — Loads package name <-> TMDB transparent logo, provider IDs, and aggregator
 * mappings from `assets/provider_map.json`.
 */
class ProviderMapRepository private constructor(
  private val context: Context?,
  private val entriesOverride: List<ProviderMapEntry>?,
) {
  constructor(context: Context) : this(context = context, entriesOverride = null)

  internal constructor(entries: List<ProviderMapEntry>) : this(context = null, entriesOverride = entries)

  private val json = Json { ignoreUnknownKeys = true }

  val entries: List<ProviderMapEntry> by lazy {
    entriesOverride ?: run {
      val raw = requireNotNull(context).assets.open("provider_map.json").bufferedReader().use { it.readText() }
      json.decodeFromString<ProviderMapFile>(raw).providers
    }
  }

  val byPackage: Map<String, ProviderMapEntry> by lazy {
    buildMap {
      for (entry in this@ProviderMapRepository.entries) {
        for (pkg in entry.allPackageNames()) {
          put(pkg, entry)
        }
      }
    }
  }

  val byId: Map<String, ProviderMapEntry> by lazy {
    entries.associateBy { it.id }
  }

  val byTmdbProviderId: Map<Int, ProviderMapEntry> by lazy {
    buildMap {
      this@ProviderMapRepository.entries.forEach { provider ->
        provider.tmdbProviderIds.forEach { tmdbId ->
          putIfAbsent(tmdbId, provider)
        }
      }
    }
  }
}
