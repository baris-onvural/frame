package app.frame.launcher.data

import app.frame.launcher.BuildConfig
import app.frame.launcher.data.live.CatalogHistoryStore
import app.frame.launcher.data.live.LiveCatalogBuilder
import app.frame.launcher.data.live.resolveActiveDockEntries
import app.frame.launcher.data.model.ProviderMapEntry
import app.frame.launcher.data.model.ProviderMapFile
import app.frame.launcher.data.tmdb.TmdbClient
import app.frame.launcher.domain.rules.SetupPlatformRules
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngineBase
import io.ktor.client.engine.HttpClientEngineConfig
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import java.io.File
import java.nio.file.Files
import java.util.Locale
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class RegionSnapshotAndDockRulesTest {

  private val json = Json { ignoreUnknownKeys = true }

  private fun assetFile(relative: String): File {
    val candidates = listOf(
      File("src/main/assets/$relative"),
      File("app/src/main/assets/$relative"),
    )
    return candidates.firstOrNull { it.isFile }
      ?: error("Could not locate $relative from ${File(".").absolutePath}")
  }

  private fun noopTmdbClient(): TmdbClient =
    TmdbClient(
      HttpClient(
        object : HttpClientEngineBase("noop") {
          override val dispatcher: CoroutineDispatcher = Dispatchers.Unconfined
          override val config: HttpClientEngineConfig = HttpClientEngineConfig()

          @OptIn(io.ktor.utils.io.InternalAPI::class)
          override suspend fun execute(data: HttpRequestData): HttpResponseData {
            error("Unexpected network call in test")
          }
        },
      ),
    )

  @Test
  fun mergeProviderPrioritiesKeepsLowestPriorityAndSortsAscending() {
    val movie = listOf(
      RegionSnapshotProvider(id = 8, priority = 3, name = "Netflix"),
      RegionSnapshotProvider(id = 119, priority = 10, name = "Prime Video"),
      RegionSnapshotProvider(id = 337, priority = 8, name = "Disney Plus"),
    )
    val tv = listOf(
      RegionSnapshotProvider(id = 8, priority = 1, name = "Netflix"),
      RegionSnapshotProvider(id = 119, priority = 12, name = "Prime Video"),
      RegionSnapshotProvider(id = 453, priority = 4, name = "Hulu"),
    )

    val merged = RegionSnapshotRepository.mergeProviderPriorities(movie, tv)
    assertEquals(listOf(8, 453, 337, 119), merged.map { it.id })
    assertEquals(1, merged.first { it.id == 8 }.priority)
    assertEquals(10, merged.first { it.id == 119 }.priority)
  }

  @Test
  fun bundledRegionsAssetContainsSortedUniqueSnapshotsAndWeeklyRefreshLifecycle() {
    val dir = Files.createTempDirectory("region-snapshot-test").toFile()
    try {
      val parsed = json.decodeFromString<Map<String, List<RegionSnapshotProvider>>>(
        assetFile("regions.json").readText(),
      )
      assertEquals(setOf("TR", "US", "GB", "DE"), parsed.keys)
      parsed.forEach { (region, providers) ->
        assertTrue("$region snapshot should be non-empty", providers.isNotEmpty())
        assertEquals(providers.size, providers.map { it.id }.distinct().size)
        for (i in 1 until providers.size) {
          assertTrue("$region snapshot must be sorted", providers[i - 1].priority <= providers[i].priority)
        }
      }

      val repo = RegionSnapshotRepository(parsed, cacheDir = dir)
      assertTrue(repo.isBundledRegion("us"))
      assertFalse(repo.isBundledRegion("FR"))
      assertTrue(repo.prioritiesForRegion("FR").isEmpty())

      val usImmediate = repo.prioritiesForRegion("US")
      assertEquals(parsed.getValue("US").associate { it.id to it.priority }, usImmediate)
      assertTrue(repo.isRefreshDue("US", nowMs = 1_000L))

      repo.recordRefreshedPriorities("US", mapOf(8 to 99), nowMs = 10_000L)
      assertEquals(mapOf(8 to 99), repo.prioritiesForRegion("US"))
      assertFalse(repo.isRefreshDue("US", nowMs = 10_000L + 6L * 24 * 60 * 60 * 1000))
      assertTrue(repo.isRefreshDue("US", nowMs = 10_000L + RegionSnapshotRepository.REFRESH_INTERVAL_MS))
    } finally {
      dir.deleteRecursively()
    }
  }

  @Test
  fun operatorRuleExcludesUninstalledOperatorAppsFromSetupAndDockButAllowsWhenInstalled() {
    val entries = listOf(
      ProviderMapEntry(
        id = "skygo",
        packageName = "com.bskyb.skygo",
        packagesByRegion = mapOf("GB" to "com.bskyb.skygo", "DE" to "de.sky.bw"),
        name = "Sky Go",
        tmdbProviderIds = listOf(29),
        logoPath = "/sky.png",
        operator = true,
      ),
      ProviderMapEntry(
        id = "wow",
        packageName = "de.sky.online",
        name = "WOW",
        tmdbProviderIds = listOf(30),
        logoPath = "/wow.png",
        operator = false,
      ),
      ProviderMapEntry(
        id = "fubo",
        packageName = "com.fubo.firetv.screen",
        name = "fuboTV",
        tmdbProviderIds = listOf(257),
        logoPath = null, // No logo -> excluded from both setup and dock even if installed
      ),
    )
    val priorities = mapOf(29 to 1, 30 to 2, 257 to 3)

    // Nothing installed: WOW is offered, operator Sky Go & no-logo fubo are excluded.
    val planUninstalled = SetupPlatformRules.buildPlan(
      entries = entries,
      regionPriorities = priorities,
      installedPackages = setOf("com.fubo.firetv.screen"),
      regionCode = "DE",
    )
    assertEquals(listOf("wow"), planUninstalled.allOptions.map { it.entry.id })

    // DE package installed for Sky Go -> Sky Go enters Setup; UK package does NOT count in DE!
    val planWrongCountryPkg = SetupPlatformRules.buildPlan(
      entries = entries,
      regionPriorities = priorities,
      installedPackages = setOf("com.bskyb.skygo"),
      regionCode = "DE",
    )
    assertEquals(listOf("wow"), planWrongCountryPkg.allOptions.map { it.entry.id })

    val planDeInstalled = SetupPlatformRules.buildPlan(
      entries = entries,
      regionPriorities = priorities,
      installedPackages = setOf("de.sky.bw"),
      regionCode = "DE",
    )
    assertEquals(listOf("skygo", "wow"), planDeInstalled.allOptions.map { it.entry.id })
    assertTrue(planDeInstalled.allOptions.first { it.entry.id == "skygo" }.installed)

    val dir = Files.createTempDirectory("operator-dock-test").toFile()
    try {
      val builder = LiveCatalogBuilder(
        providerMapRepository = ProviderMapRepository(entries),
        tmdbClient = noopTmdbClient(),
        clearLogoManager = null,
        historyStore = CatalogHistoryStore(dir),
      )

      val dockWithoutSky = builder.resolveActiveDockEntries(
        installedPackages = setOf("com.fubo.firetv.screen"),
        preferredDockIds = listOf("skygo", "wow", "fubo"),
        hiddenAppIds = emptySet(),
        selectedPlatformIds = listOf("skygo", "wow", "fubo"),
        regionPriorities = priorities,
        tmdbEnabled = true,
        region = "DE",
      )
      assertEquals(listOf("wow"), dockWithoutSky.map { it.id })

      val dockWithDeSky = builder.resolveActiveDockEntries(
        installedPackages = setOf("de.sky.bw", "com.fubo.firetv.screen"),
        preferredDockIds = emptyList(),
        hiddenAppIds = emptySet(),
        selectedPlatformIds = listOf("skygo", "wow"),
        regionPriorities = priorities,
        tmdbEnabled = true,
        region = "DE",
      )
      assertEquals(listOf("skygo", "wow"), dockWithDeSky.map { it.id })
      assertEquals("de.sky.bw", dockWithDeSky.first { it.id == "skygo" }.packageNameForRegion("DE"))
      assertEquals("com.bskyb.skygo", dockWithDeSky.first { it.id == "skygo" }.packageNameForRegion("GB"))
    } finally {
      dir.deleteRecursively()
    }
  }

  @Test
  fun packagesByRegionResolvesInProviderMapRepositoryAndTmdbDebugOverride() {
    val sky = ProviderMapEntry(
      id = "skygo",
      packageName = "com.bskyb.skygo",
      packagesByRegion = mapOf("GB" to "com.bskyb.skygo", "DE" to "de.sky.bw"),
      name = "Sky Go",
      tmdbProviderIds = listOf(29),
      logoPath = "/sky.png",
      operator = true,
    )
    val repo = ProviderMapRepository(listOf(sky))
    assertSame(sky, repo.byPackage["com.bskyb.skygo"])
    assertSame(sky, repo.byPackage["de.sky.bw"])
    assertEquals("com.bskyb.skygo", sky.packageNameForRegion("GB"))
    assertEquals("de.sky.bw", sky.packageNameForRegion("DE"))
    assertEquals("com.bskyb.skygo", sky.packageNameForRegion("FR"))

    val client = noopTmdbClient()
    val localeTr = Locale.forLanguageTag("tr-TR")
    try {
      TmdbClient.DebugRegionOverride.set("us")
      if (BuildConfig.DEBUG) {
        assertEquals("US", client.systemRegion(localeTr))
      } else {
        assertEquals("TR", client.systemRegion(localeTr))
      }
      TmdbClient.DebugRegionOverride.set("")
      assertEquals("TR", client.systemRegion(localeTr))
    } finally {
      TmdbClient.DebugRegionOverride.set("")
    }
  }
}
