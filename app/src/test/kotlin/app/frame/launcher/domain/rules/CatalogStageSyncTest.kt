package app.frame.launcher.domain.rules

import app.frame.launcher.data.model.AppEntry
import app.frame.launcher.data.model.LiveCatalog
import app.frame.launcher.data.model.MediaItem
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CatalogStageSyncTest {

  private fun item(id: String, appId: String = "netflix") = MediaItem(
    id = id,
    title = "Title $id",
    kind = LiveDataRules.KIND_MOVIE,
    year = "2026",
    genre = "Drama",
    dur = "100 min",
    backdropPath = "/$id.jpg",
    line = "",
    logoPath = null,
    link = "",
    primaryAppId = appId,
  )

  private fun app(id: String, itemIds: List<String>) = AppEntry(
    id = id,
    name = id.replaceFirstChar { it.uppercase() },
    role = LiveDataRules.ROLE_CHANNEL,
    packageName = "com.$id.tv",
    logoPath = null,
    itemIds = itemIds,
  )

  @Test
  fun stagedMergeExpands3To20NowAndEmptyTo10ChannelWhileFocusedFrameStays() {
    val genMs = 1_700_000_000_000L
    val langSig = "ui=en-US|sum=en-US|tit=en-US|log=original|perm=1"

    val now3 = listOf("n1", "n2", "n3")
    val stage0 = LiveCatalog(
      generatedAtEpochMs = genMs,
      revision = 1L,
      languageSignature = langSig,
      apps = listOf(app("netflix", emptyList()), app("prime", emptyList())),
      items = now3.map { item(it) },
      homeItemIds = now3,
    )

    val initial = CatalogStageSync.sync(
      syncedGenMs = -1L,
      syncedLangSig = "",
      syncedRevision = -1L,
      currentHomeOrderIds = stage0.homeItemIds,
      currentChannelOrderMap = emptyMap(),
      incoming = stage0,
    )!!
    assertTrue(initial.clearUserOverrides)
    assertEquals(now3, initial.homeOrderIds)
    assertEquals(emptyList<String>(), initial.channelOrderMap["netflix"])
    assertEquals(emptyList<String>(), initial.channelOrderMap["prime"])

    // User focuses on frame index 1 ("n2") while background stages run.
    val focusedHomeIndex = 1
    assertEquals("n2", initial.homeOrderIds[focusedHomeIndex])

    // Stage 2: Now grows to 20 (even with a new item "n0" placed ahead of "n1" in catalog order),
    // while channels are still empty.
    val now20CatalogOrder = listOf("n0") + now3 + (4..19).map { "n$it" }
    val stage2 = LiveCatalog(
      generatedAtEpochMs = genMs,
      revision = 2L,
      languageSignature = langSig,
      apps = listOf(app("netflix", emptyList()), app("prime", emptyList())),
      items = now20CatalogOrder.map { item(it) },
      homeItemIds = now20CatalogOrder,
    )

    val afterNow20 = CatalogStageSync.sync(
      syncedGenMs = genMs,
      syncedLangSig = langSig,
      syncedRevision = 1L,
      currentHomeOrderIds = initial.homeOrderIds,
      currentChannelOrderMap = initial.channelOrderMap,
      incoming = stage2,
    )!!
    assertFalse(afterNow20.clearUserOverrides)
    assertEquals(20, afterNow20.homeOrderIds.size)
    assertEquals(listOf("n1", "n2", "n3"), afterNow20.homeOrderIds.take(3))
    assertEquals(listOf("n0") + (4..19).map { "n$it" }, afterNow20.homeOrderIds.drop(3))
    assertEquals("n2", afterNow20.homeOrderIds[focusedHomeIndex])

    // Stage 3: channel head (1 item per dock app), then Stage 4: full 10 items per dock app.
    val nf10 = (1..10).map { "nf$it" }
    val pr10 = (1..10).map { "pr$it" }
    val stage3 = stage2.copy(
      revision = 3L,
      apps = listOf(app("netflix", listOf("nf1")), app("prime", listOf("pr1"))),
      items = (now20CatalogOrder.map { item(it) } + item("nf1", "netflix") + item("pr1", "prime")),
    )
    val afterHeads = CatalogStageSync.sync(
      syncedGenMs = genMs,
      syncedLangSig = langSig,
      syncedRevision = 2L,
      currentHomeOrderIds = afterNow20.homeOrderIds,
      currentChannelOrderMap = afterNow20.channelOrderMap,
      incoming = stage3,
    )!!
    assertFalse(afterHeads.clearUserOverrides)
    assertEquals(listOf("nf1"), afterHeads.channelOrderMap["netflix"])
    assertEquals(listOf("pr1"), afterHeads.channelOrderMap["prime"])

    val stage4 = stage2.copy(
      revision = 4L,
      apps = listOf(app("netflix", nf10), app("prime", pr10)),
      items = now20CatalogOrder.map { item(it) } + nf10.map { item(it, "netflix") } + pr10.map { item(it, "prime") },
    )
    val afterFull = CatalogStageSync.sync(
      syncedGenMs = genMs,
      syncedLangSig = langSig,
      syncedRevision = 3L,
      currentHomeOrderIds = afterHeads.homeOrderIds,
      currentChannelOrderMap = afterHeads.channelOrderMap,
      incoming = stage4,
    )!!
    assertFalse(afterFull.clearUserOverrides)
    assertEquals(20, afterFull.homeOrderIds.size)
    assertEquals("n2", afterFull.homeOrderIds[focusedHomeIndex])
    assertEquals(nf10, afterFull.channelOrderMap["netflix"])
    assertEquals(pr10, afterFull.channelOrderMap["prime"])
  }

  @Test
  fun userOverridesClearOnlyOnNewSyncOrLanguageChange() {
    val genMs = 1_700_000_000_000L
    val langSig = "ui=en-US|sum=en-US|tit=en-US|log=original|perm=1"
    val base = LiveCatalog(
      generatedAtEpochMs = genMs,
      revision = 1L,
      languageSignature = langSig,
      apps = listOf(app("netflix", listOf("nf1"))),
      items = listOf(item("n1"), item("n2"), item("nf1", "netflix")),
      homeItemIds = listOf("n1", "n2"),
    )

    // Same genMs + same langSig + same revision -> no-op
    val noop = CatalogStageSync.sync(
      syncedGenMs = genMs,
      syncedLangSig = langSig,
      syncedRevision = 1L,
      currentHomeOrderIds = base.homeItemIds,
      currentChannelOrderMap = mapOf("netflix" to listOf("nf1")),
      incoming = base,
    )
    assertNull(noop)

    // Real new sync (generatedAtEpochMs changed) -> resets and clears overrides
    val newSync = CatalogStageSync.sync(
      syncedGenMs = genMs,
      syncedLangSig = langSig,
      syncedRevision = 1L,
      currentHomeOrderIds = base.homeItemIds,
      currentChannelOrderMap = mapOf("netflix" to listOf("nf1")),
      incoming = base.copy(generatedAtEpochMs = genMs + 60_000L, revision = 2L),
    )!!
    assertTrue(newSync.clearUserOverrides)

    // Language change (languageSignature changed) -> resets and clears overrides
    val langChange = CatalogStageSync.sync(
      syncedGenMs = genMs,
      syncedLangSig = langSig,
      syncedRevision = 1L,
      currentHomeOrderIds = base.homeItemIds,
      currentChannelOrderMap = mapOf("netflix" to listOf("nf1")),
      incoming = base.copy(languageSignature = "ui=tr-TR|sum=tr-TR|tit=tr-TR|log=original|perm=1", revision = 3L),
    )!!
    assertTrue(langChange.clearUserOverrides)
  }

  @Test
  fun watchedItemsAndRemovedPlatformsHandledCleanlyDuringMerge() {
    val genMs = 1_700_000_000_000L
    val langSig = "sig"
    val stage = LiveCatalog(
      generatedAtEpochMs = genMs,
      revision = 2L,
      languageSignature = langSig,
      apps = listOf(app("netflix", listOf("n1", "n2", "nf1"))),
      items = listOf(item("n1"), item("n2"), item("n3"), item("nf1", "netflix")),
      homeItemIds = listOf("n1", "n2", "n3"),
    )

    // n1 is still pending on screen; n2 was already flushed after being watched.
    // "prime_only" was removed when prime was removed from catalog items/apps.
    val res = CatalogStageSync.sync(
      syncedGenMs = genMs,
      syncedLangSig = langSig,
      syncedRevision = 1L,
      currentHomeOrderIds = listOf("n1", "prime_only"),
      currentChannelOrderMap = mapOf("netflix" to emptyList(), "prime" to listOf("prime_only")),
      incoming = stage,
      watchedExcludedIds = setOf("n1", "n2"),
    )!!

    assertFalse(res.clearUserOverrides)
    // n1 stays because it was still in homeOrderIds; n2 is not re-added; prime_only was dropped; n3 is appended.
    assertEquals(listOf("n1", "n3"), res.homeOrderIds)
    // netflix channel excludes already-watched n1 and n2, keeping nf1; prime channel is removed.
    assertEquals(listOf("nf1"), res.channelOrderMap["netflix"])
    assertNull(res.channelOrderMap["prime"])
  }

  @Test
  fun liveCatalogRevisionDefaultsToZeroAndRoundTrips() {
    val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    val legacyJson = """{"generatedAtEpochMs":12345,"homeItemIds":["a"]}"""
    val decodedLegacy = json.decodeFromString<LiveCatalog>(legacyJson)
    assertEquals(0L, decodedLegacy.revision)

    val stamped = decodedLegacy.copy(revision = 7L)
    val encoded = json.encodeToString(stamped)
    val roundTripped = json.decodeFromString<LiveCatalog>(encoded)
    assertNotNull(roundTripped)
    assertEquals(7L, roundTripped.revision)
  }

  @Test
  fun enrichmentRevisionKeepsEveryOnScreenPosition() {
    val genMs = 1_700_000_000_000L
    val langSig = "ui=en-US|sum=en-US|tit=en-US|log=original|perm=1"
    val ids = listOf("c1", "c2", "c3", "c4")
    val lightweight = ids.map { item(it).copy(dur = "", logoPath = null) }
    val enriched = ids.map { item(it).copy(dur = "100 min", logoPath = "/logo_$it.png") }
    fun catalog(items: List<MediaItem>, revision: Long) = LiveCatalog(
      generatedAtEpochMs = genMs,
      revision = revision,
      languageSignature = langSig,
      apps = listOf(app("netflix", ids)),
      items = items,
      homeItemIds = emptyList(),
    )
    // The user already moved the frame on screen: the UI order differs from the catalog order.
    val onScreen = listOf("c3", "c1", "c4", "c2")
    val merged = CatalogStageSync.sync(
      syncedGenMs = genMs,
      syncedLangSig = langSig,
      syncedRevision = 1L,
      currentHomeOrderIds = listOf("c3"),
      currentChannelOrderMap = mapOf("netflix" to onScreen),
      incoming = catalog(enriched, revision = 2L),
    )
    assertNotNull(merged)
    assertEquals(onScreen, merged!!.channelOrderMap.getValue("netflix"))
    assertFalse(merged.clearUserOverrides)
    assertEquals(lightweight.map { it.id }, enriched.map { it.id })
  }
}
