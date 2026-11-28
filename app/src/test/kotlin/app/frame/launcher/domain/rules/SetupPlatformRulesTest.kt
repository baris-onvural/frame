package app.frame.launcher.domain.rules

import app.frame.launcher.data.RegionSnapshotProvider
import app.frame.launcher.data.RegionSnapshotRepository
import app.frame.launcher.data.model.ProviderMapEntry
import app.frame.launcher.data.model.ProviderMapFile
import java.io.File
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SetupPlatformRulesTest {

  private val json = Json { ignoreUnknownKeys = true }

  private fun assetFile(relative: String): File {
    val candidates = listOf(
      File("src/main/assets/$relative"),
      File("app/src/main/assets/$relative"),
    )
    return candidates.firstOrNull { it.isFile }
      ?: error("Could not locate $relative from ${File(".").absolutePath}")
  }

  private fun loadProviderMap(): List<ProviderMapEntry> =
    json.decodeFromString<ProviderMapFile>(assetFile("provider_map.json").readText()).providers

  private fun loadRegionSnapshot(): RegionSnapshotRepository =
    RegionSnapshotRepository(
      json.decodeFromString<Map<String, List<RegionSnapshotProvider>>>(assetFile("regions.json").readText()),
    )

  @Test
  fun providerMapExcludesNonStreamingFromSetupAndComputesGlobalFromSnapshot() {
    val entries = loadProviderMap()
    val byId = entries.associateBy { it.id }
    val snapshot = loadRegionSnapshot()
    val globalIds = snapshot.globalPlatformIds(entries)

    assertFalse(byId.getValue("nuvio").isSetupPlatform)
    assertFalse(byId.getValue("youtube").isSetupPlatform)
    assertFalse(byId.getValue("twitch").isSetupPlatform)
    assertTrue(byId.getValue("netflix").isSetupPlatform)
    assertTrue(byId.getValue("wow").isSetupPlatform)
    assertFalse(byId.getValue("wow").operator)
    assertTrue(byId.getValue("skygo").operator)
    assertTrue(byId.getValue("magenta").operator)

    // Present in >= 2 of 4 bundled regions (TR, US, GB, DE) -> Global
    assertTrue("netflix" in globalIds)
    assertTrue("prime" in globalIds)
    assertTrue("disney" in globalIds)
    assertTrue("appletv" in globalIds)
    assertTrue("max" in globalIds)
    assertTrue("mubi" in globalIds)
    assertTrue("paramount" in globalIds)

    // Single-region platforms -> Local
    assertFalse("hulu" in globalIds)
    assertFalse("bbc" in globalIds)
    assertFalse("ard" in globalIds)
    assertFalse("tabii" in globalIds)
  }

  @Test
  fun onlinePlanIntersectsRegionGroupsOrdersAndPreselectsFirstSix() {
    val entries = loadProviderMap()
    val snapshot = loadRegionSnapshot()
    val globalIds = snapshot.globalPlatformIds(entries)
    val regionPriorities = mapOf(
      8 to 2,     // netflix
      119 to 5,   // prime
      337 to 10,  // disney
      350 to 20,  // appletv
      1899 to 15, // max
      11 to 30,   // mubi
      1904 to 3,  // tvplus
      2235 to 12, // tabii
      342 to 25,  // puhutv
      1791 to 40, // exxen
      192 to 1,   // youtube (non-streaming -> must NOT appear in setup)
    )
    val installed = setOf("com.netflix.ninja", "com.google.android.youtube.tv", "com.nuvio.app")

    val plan = SetupPlatformRules.buildPlan(
      entries = entries,
      regionPriorities = regionPriorities,
      installedPackages = installed,
      regionCode = "TR",
      globalPlatformIds = globalIds,
    )

    assertFalse(plan.offlineOrKeylessFallback)
    assertEquals(
      listOf("netflix", "prime", "disney", "max", "appletv", "mubi"),
      plan.globalGroup.map { it.entry.id },
    )
    assertEquals(
      listOf("tvplus", "tabii", "puhutv", "exxen"),
      plan.localGroup.map { it.entry.id },
    )
    // First 6 by ascending priority: netflix(2), tvplus(3), prime(5), disney(10), tabii(12), max(15)
    assertEquals(setOf("netflix", "tvplus", "prime", "disney", "tabii", "max"), plan.preselectedIds)
    assertEquals(6, plan.columns)
    assertTrue(plan.allOptions.none { it.entry.id in setOf("youtube", "twitch", "nuvio") })
    assertTrue(plan.globalGroup.first { it.entry.id == "netflix" }.installed)
    assertFalse(plan.globalGroup.first { it.entry.id == "prime" }.installed)
  }

  @Test
  fun offlineOrKeylessPlanShowsInstalledStreamingEntriesWithLogoAllPreselected() {
    val entries = loadProviderMap()
    val globalIds = loadRegionSnapshot().globalPlatformIds(entries)
    val installed = setOf(
      "com.netflix.ninja",
      "com.mubi",
      "com.trt.tabii.android",
      "com.google.android.youtube.tv", // non-streaming -> excluded
      "com.nuvio.app",                 // aggregator -> excluded
      "com.fubo.firetv.screen",        // no logo -> excluded
    )

    val plan = SetupPlatformRules.buildPlan(
      entries = entries,
      regionPriorities = emptyMap(),
      installedPackages = installed,
      regionCode = "FR",
      globalPlatformIds = globalIds,
    )

    assertTrue(plan.offlineOrKeylessFallback)
    assertEquals(listOf("mubi", "netflix"), plan.globalGroup.map { it.entry.id })
    assertEquals(listOf("tabii"), plan.localGroup.map { it.entry.id })
    assertEquals(setOf("mubi", "netflix", "tabii"), plan.preselectedIds)
    assertEquals(2, plan.columns)
  }

  @Test
  fun columnsAreCappedAtEightAndTotalPlatformsAtTwentyWithFirstSixPreselected() {
    val manyProviders = (1..25).map { i ->
      ProviderMapEntry(
        id = "p$i",
        packageName = "pkg.p$i",
        name = "Platform $i",
        tmdbProviderIds = listOf(i),
        logoPath = "/p$i.png",
      )
    }
    val plan = SetupPlatformRules.buildPlan(
      entries = manyProviders,
      regionPriorities = (1..25).associateWith { it },
      installedPackages = emptySet(),
      globalPlatformIds = (1..12).mapTo(HashSet()) { "p$it" },
    )
    assertEquals(8, plan.columns)
    assertEquals(20, plan.allOptions.size)
    assertEquals(
      setOf("p1", "p2", "p3", "p4", "p5", "p6"),
      plan.preselectedIds,
    )
  }

  @Test
  fun offlineOrKeylessWithNoneInstalledShowsNonOperatorLogoEntriesAndPreselectsFirstSix() {
    val entries = loadProviderMap()
    val plan = SetupPlatformRules.buildPlan(
      entries = entries,
      regionPriorities = emptyMap(),
      installedPackages = emptySet(),
      regionCode = "BR",
      globalPlatformIds = loadRegionSnapshot().globalPlatformIds(entries),
    )

    assertTrue(plan.offlineOrKeylessFallback)
    assertEquals(6, plan.preselectedIds.size)
    assertTrue(plan.allOptions.size <= SetupPlatformRules.MAX_SETUP_PLATFORMS)
    assertTrue(plan.allOptions.none { it.entry.operator })
    assertTrue(plan.allOptions.all { it.entry.isSetupPlatform && it.entry.hasLogo })
  }

  @Test
  fun prepDoesNotStartBeforePlanLoadsAndRestartsWhenPreselectedIdsArriveUntouched() {
    val entries = loadProviderMap()
    val emptyPlan = SetupPlatformRules.buildPlan(
      entries = emptyList(),
      regionPriorities = emptyMap(),
      installedPackages = emptySet(),
    )

    val (selBefore, startBefore) = SetupPlatformRules.reconcilePrepSelection(
      planLoaded = false,
      plan = emptyPlan,
      currentSelection = emptySet(),
      userTouchedSelection = false,
      prepRequested = true,
      activePrepIds = null,
    )
    assertTrue(selBefore.isEmpty())
    assertNull(startBefore)

    val offlinePlan = SetupPlatformRules.buildPlan(
      entries = entries,
      regionPriorities = emptyMap(),
      installedPackages = setOf("com.netflix.ninja"),
    )
    val (selOffline, startOffline) = SetupPlatformRules.reconcilePrepSelection(
      planLoaded = true,
      plan = offlinePlan,
      currentSelection = selBefore,
      userTouchedSelection = false,
      prepRequested = true,
      activePrepIds = null,
    )
    assertEquals(setOf("netflix"), selOffline)
    assertEquals(listOf("netflix"), startOffline)

    val onlinePlan = SetupPlatformRules.buildPlan(
      entries = entries,
      regionPriorities = mapOf(8 to 1, 119 to 2, 337 to 3),
      installedPackages = setOf("com.netflix.ninja"),
    )
    val (selOnline, startOnline) = SetupPlatformRules.reconcilePrepSelection(
      planLoaded = true,
      plan = onlinePlan,
      currentSelection = selOffline,
      userTouchedSelection = false,
      prepRequested = true,
      activePrepIds = startOffline,
    )
    assertEquals(setOf("netflix", "prime", "disney"), selOnline)
    assertEquals(listOf("netflix", "prime", "disney"), startOnline)

    val (selTouched, startTouched) = SetupPlatformRules.reconcilePrepSelection(
      planLoaded = true,
      plan = onlinePlan,
      currentSelection = setOf("prime"),
      userTouchedSelection = true,
      prepRequested = true,
      activePrepIds = listOf("prime"),
    )
    assertEquals(setOf("prime"), selTouched)
    assertNull(startTouched)

    val (selEmpty, startEmpty) = SetupPlatformRules.reconcilePrepSelection(
      planLoaded = true,
      plan = onlinePlan,
      currentSelection = emptySet(),
      userTouchedSelection = true,
      prepRequested = true,
      activePrepIds = listOf("prime"),
    )
    assertTrue(selEmpty.isEmpty())
    assertNull(startEmpty)
  }

  @Test
  fun rerunSetupPreservesStoredPlatformSelectionInsteadOfResettingToPreselected() {
    val entries = loadProviderMap()
    val globalIds = loadRegionSnapshot().globalPlatformIds(entries)
    val stored = setOf("netflix", "prime", "disney", "appletv", "mubi", "max")

    val offlinePlan = SetupPlatformRules.buildPlan(
      entries = entries,
      regionPriorities = emptyMap(),
      installedPackages = setOf("com.netflix.ninja", "com.amazon.amazonvideo.livingroom"),
      regionCode = "US",
      globalPlatformIds = globalIds,
    )
    val (selOffline, startOffline) = SetupPlatformRules.reconcilePrepSelection(
      planLoaded = true,
      plan = offlinePlan,
      currentSelection = stored,
      storedSelection = stored,
      userTouchedSelection = false,
      prepRequested = true,
      activePrepIds = null,
    )
    assertEquals(stored, selOffline)
    assertEquals(listOf("netflix", "prime"), startOffline)

    // 7 platforms in region, with max pushed to 7th so fresh preselection excludes max,
    // while stored selection still preserves mubi + max.
    val onlinePlan = SetupPlatformRules.buildPlan(
      entries = entries,
      regionPriorities = mapOf(
        8 to 1,
        9 to 2,
        337 to 3,
        350 to 4,
        15 to 5,
        11 to 6,
        1899 to 7,
      ),
      installedPackages = setOf("com.netflix.ninja", "com.amazon.amazonvideo.livingroom"),
      regionCode = "US",
      globalPlatformIds = globalIds,
    )
    val (selOnline, startOnline) = SetupPlatformRules.reconcilePrepSelection(
      planLoaded = true,
      plan = onlinePlan,
      currentSelection = selOffline,
      storedSelection = stored,
      userTouchedSelection = false,
      prepRequested = true,
      activePrepIds = startOffline,
    )
    assertEquals(stored, selOnline)
    assertEquals(listOf("netflix", "prime", "disney", "appletv", "mubi", "max"), startOnline)

    val (selFresh, _) = SetupPlatformRules.reconcilePrepSelection(
      planLoaded = true,
      plan = onlinePlan,
      currentSelection = emptySet(),
      storedSelection = emptySet(),
      userTouchedSelection = false,
      prepRequested = true,
      activePrepIds = null,
    )
    assertEquals(setOf("netflix", "prime", "disney", "appletv", "hulu", "mubi"), selFresh)
  }

  @Test
  fun listingFallbackIdsAppliesInAnyRegionWithoutPrimaryIdAndGlobalComputationUsesIt() {
    val entries = loadProviderMap()
    val snapshot = loadRegionSnapshot()
    val globalIds = snapshot.globalPlatformIds(entries)
    assertTrue("appletv" in globalIds)

    // TR (no 350, has 2) -> listed at 2's priority
    val trPriorities = snapshot.prioritiesForRegion("TR")
    assertFalse(350 in trPriorities)
    val trFallbackPriority = trPriorities.getValue(2)
    val trPlan = SetupPlatformRules.buildPlan(
      entries = entries,
      regionPriorities = trPriorities,
      installedPackages = emptySet(),
      regionCode = "TR",
      globalPlatformIds = globalIds,
    )
    val trAppleTv = trPlan.globalGroup.firstOrNull { it.entry.id == "appletv" }
    assertTrue("appletv must appear in TR globalGroup", trAppleTv != null)
    assertEquals(trFallbackPriority, trAppleTv!!.displayPriority)

    // US (has 350, and also has 2) -> listed at 350's priority, never overridden by 2
    val usPriorities = snapshot.prioritiesForRegion("US")
    assertTrue(350 in usPriorities)
    val usPrimaryPriority = usPriorities.getValue(350)
    val usPlan = SetupPlatformRules.buildPlan(
      entries = entries,
      regionPriorities = usPriorities,
      installedPackages = emptySet(),
      regionCode = "US",
      globalPlatformIds = globalIds,
    )
    val usAppleTv = usPlan.globalGroup.firstOrNull { it.entry.id == "appletv" }
    assertTrue("appletv must appear in US globalGroup", usAppleTv != null)
    assertEquals(usPrimaryPriority, usAppleTv!!.displayPriority)

    // Synthetic region where 2 has a lower (higher-rank) priority than 350 still uses 350's priority
    val bothPlan = SetupPlatformRules.buildPlan(
      entries = entries,
      regionPriorities = mapOf(8 to 1, 2 to 2, 350 to 9),
      installedPackages = emptySet(),
      regionCode = "CA",
      globalPlatformIds = globalIds,
    )
    assertEquals(9, bothPlan.globalGroup.first { it.entry.id == "appletv" }.displayPriority)

    // Another region (e.g. FR) with no 350 but with 2 -> listed at 2's priority
    val otherFallbackPlan = SetupPlatformRules.buildPlan(
      entries = entries,
      regionPriorities = mapOf(8 to 1, 2 to 5),
      installedPackages = emptySet(),
      regionCode = "FR",
      globalPlatformIds = globalIds,
    )
    assertEquals(5, otherFallbackPlan.globalGroup.first { it.entry.id == "appletv" }.displayPriority)

    // Region with neither 350 nor 2 -> appletv not listed
    val neitherPlan = SetupPlatformRules.buildPlan(
      entries = entries,
      regionPriorities = mapOf(8 to 1),
      installedPackages = emptySet(),
      regionCode = "XX",
      globalPlatformIds = globalIds,
    )
    assertTrue(neitherPlan.globalGroup.none { it.entry.id == "appletv" })
    assertTrue(neitherPlan.localGroup.none { it.entry.id == "appletv" })

    // Global/Local computation counts listingFallbackIds across bundled regions
    val fallbackEntry = ProviderMapEntry(
      id = "alias_global",
      packageName = "com.example.alias",
      name = "Alias Platform",
      tmdbProviderIds = listOf(350),
      listingFallbackIds = listOf(2),
      logoPath = "/logo.png",
    )
    val syntheticSnapshot = RegionSnapshotRepository(
      mapOf(
        "TR" to listOf(RegionSnapshotProvider(id = 2, priority = 7, name = "Apple TV Store")),
        "US" to listOf(RegionSnapshotProvider(id = 350, priority = 4, name = "Apple TV+")),
        "GB" to listOf(RegionSnapshotProvider(id = 8, priority = 1, name = "Netflix")),
        "DE" to listOf(RegionSnapshotProvider(id = 8, priority = 1, name = "Netflix")),
      ),
    )
    assertTrue(syntheticSnapshot.isGlobalPlatform(fallbackEntry))
  }
}
