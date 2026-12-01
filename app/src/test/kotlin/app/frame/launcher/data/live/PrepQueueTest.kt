package app.frame.launcher.data.live

import app.frame.launcher.data.model.AppEntry
import app.frame.launcher.data.model.LiveCatalog
import app.frame.launcher.data.model.MediaItem
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrepQueueTest {

  private fun item(
    id: String,
    backdrop: String = "/bd_$id.jpg",
    logo: String? = "/logo_$id.png",
    tmdbId: Int = id.hashCode().let { if (it < 0) -it else it }.coerceAtLeast(1),
  ) = MediaItem(
    id = id,
    title = "Title $id",
    kind = "movie",
    year = "2026",
    genre = "Drama",
    dur = "120 min",
    backdropPath = backdrop,
    line = "Synopsis $id",
    logoPath = logo,
    link = "https://example.com/$id",
    tmdbMatched = true,
    tmdbId = tmdbId,
    mediaType = "movie",
  )

  private fun app(id: String, pkg: String, itemIds: List<String>) = AppEntry(
    id = id,
    name = id,
    role = "channel",
    packageName = pkg,
    logoPath = null,
    itemIds = itemIds,
  )

  private class FakePrepOps(
    private val alreadyPreparedIds: Set<String> = emptySet(),
    private val detailNeedsNetworkIds: Set<String> = emptySet(),
    private val backdropNeedsNetworkIds: Set<String> = emptySet(),
    private val logoNeedsNetworkIds: Set<String> = emptySet(),
    private val downloadDelayMs: Long = 0L,
    private val decodeDelayMs: Long = 0L,
  ) : PrepQueueOps {
    val preparedOrder = Collections.synchronizedList(mutableListOf<String>())
    val networkCalls = Collections.synchronizedList(mutableListOf<String>())
    val decodeCalls = Collections.synchronizedList(mutableListOf<String>())
    val activeDownloads = AtomicInteger(0)
    val maxConcurrentDownloads = AtomicInteger(0)
    val activeDecodes = AtomicInteger(0)
    val maxConcurrentDecodes = AtomicInteger(0)
    private val preparedItems = Collections.synchronizedSet(alreadyPreparedIds.toMutableSet())

    private fun idFromBackdrop(path: String) = path.removePrefix("/bd_").removeSuffix(".jpg")
    private fun idFromLogo(path: String) = path.removePrefix("/logo_").removeSuffix(".png")

    override suspend fun isDetailOnDisk(item: MediaItem): Boolean =
      item.id in preparedItems || item.id !in detailNeedsNetworkIds

    override suspend fun prepareDetailOnDisk(item: MediaItem, downloadSemaphore: Semaphore): Boolean {
      if (item.id in preparedItems || item.id !in detailNeedsNetworkIds) return false
      networkCalls += "detail:${item.id}"
      return true
    }

    override fun isBackdropOnDisk(path: String): Boolean =
      idFromBackdrop(path) in preparedItems

    override suspend fun prepareBackdropOnDisk(
      path: String,
      withDownloadPermit: suspend (suspend () -> ByteArray?) -> ByteArray?,
      withDecodePermit: suspend (suspend () -> Boolean) -> Boolean,
    ): PrepOutcome {
      val id = idFromBackdrop(path)
      if (id in preparedItems) return PrepOutcome(prepared = false, usedNetwork = false)
      val needNet = id in backdropNeedsNetworkIds
      if (needNet) {
        withDownloadPermit {
          val cur = activeDownloads.incrementAndGet()
          maxConcurrentDownloads.updateAndGet { maxOf(it, cur) }
          networkCalls += "backdrop:$id"
          if (downloadDelayMs > 0L) delay(downloadDelayMs)
          activeDownloads.decrementAndGet()
          byteArrayOf(1, 2, 3)
        }
      }
      withDecodePermit {
        val cur = activeDecodes.incrementAndGet()
        maxConcurrentDecodes.updateAndGet { maxOf(it, cur) }
        decodeCalls += "backdrop:$id"
        if (decodeDelayMs > 0L) delay(decodeDelayMs)
        activeDecodes.decrementAndGet()
        true
      }
      preparedItems += id
      preparedOrder += id
      return PrepOutcome(prepared = true, usedNetwork = needNet)
    }

    override fun isOwnImageOnDisk(url: String, centerCropAspectRatio: Float?): Boolean = true

    override suspend fun prepareOwnImageOnDisk(
      url: String,
      centerCropAspectRatio: Float?,
      withDownloadPermit: suspend (suspend () -> ByteArray?) -> ByteArray?,
      withDecodePermit: suspend (suspend () -> Boolean) -> Boolean,
    ): PrepOutcome = PrepOutcome(prepared = false, usedNetwork = false)

    override fun isLogoOnDisk(logoPath: String): Boolean =
      idFromLogo(logoPath) in preparedItems || idFromLogo(logoPath) !in logoNeedsNetworkIds

    override suspend fun prepareLogoOnDisk(
      logoPath: String,
      withDownloadPermit: suspend (suspend () -> ByteArray?) -> ByteArray?,
      withDecodePermit: suspend (suspend () -> Boolean) -> Boolean,
    ): PrepOutcome {
      val id = idFromLogo(logoPath)
      if (id !in logoNeedsNetworkIds) return PrepOutcome(prepared = false, usedNetwork = false)
      withDownloadPermit {
        val cur = activeDownloads.incrementAndGet()
        maxConcurrentDownloads.updateAndGet { maxOf(it, cur) }
        networkCalls += "logo:$id"
        if (downloadDelayMs > 0L) delay(downloadDelayMs)
        activeDownloads.decrementAndGet()
        byteArrayOf(1)
      }
      withDecodePermit {
        val cur = activeDecodes.incrementAndGet()
        maxConcurrentDecodes.updateAndGet { maxOf(it, cur) }
        decodeCalls += "logo:$id"
        activeDecodes.decrementAndGet()
        true
      }
      return PrepOutcome(prepared = true, usedNetwork = true)
    }

    override fun isDrawerArtPrepared(packageName: String): Boolean =
      "drawer:$packageName" in preparedItems

    override fun prepareDrawerArt(packageName: String, assetFallbackPath: String?): Boolean {
      if ("drawer:$packageName" in preparedItems) return false
      val cur = activeDecodes.incrementAndGet()
      maxConcurrentDecodes.updateAndGet { maxOf(it, cur) }
      decodeCalls += "drawer:$packageName"
      activeDecodes.decrementAndGet()
      preparedItems += "drawer:$packageName"
      preparedOrder += "drawer:$packageName"
      return true
    }
  }

  private fun sampleCatalog(): LiveCatalog {
    val nowItems = (1..20).map { item("now$it") }
    val appAItems = (1..5).map { item("a$it") }
    val appBItems = (1..4).map { item("b$it") }
    val appCItems = (1..10).map { item("c$it") }
    return LiveCatalog(
      homeItemIds = nowItems.map { it.id },
      apps = listOf(
        app("appC", "pkg.c", appCItems.map { it.id }),
        app("appA", "pkg.a", appAItems.map { it.id }),
        app("appB", "pkg.b", appBItems.map { it.id }),
      ),
      items = nowItems + appAItems + appBItems + appCItems,
    )
  }

  @Test
  fun queueOrder_nowThenDockApps1To3RoundRobinInDockOrderThenRestOfChannelsThenDrawerArt() {
    val catalog = sampleCatalog()
    val built = PrepQueue.buildOrderedTasks(
      catalog = catalog,
      dockOrder = listOf("appA", "appB", "appC"),
      drawerTargets = listOf("com.game" to null, "com.music" to null),
    )

    val keys = built.tasks.map { it.taskKey }
    val expectedNow = (1..20).map { "item:now$it" }
    val expectedRoundRobinHeads = listOf(
      "item:a1", "item:b1", "item:c1",
      "item:a2", "item:b2", "item:c2",
      "item:a3", "item:b3", "item:c3",
    )
    val expectedRest = listOf(
      "item:a4", "item:b4", "item:c4",
      "item:a5", "item:c5",
      "item:c6", "item:c7", "item:c8", "item:c9", "item:c10",
    )
    val expectedDrawer = listOf("drawer:com.game", "drawer:com.music")
    assertEquals(expectedNow + expectedRoundRobinHeads + expectedRest + expectedDrawer, keys)
  }

  @Test
  fun prioritizeAppId_movesAllRemainingAppItemsToFrontInChannelOrder() {
    val ops = FakePrepOps()
    val queue = PrepQueue(ops = ops, dispatcher = Dispatchers.Unconfined, debugLoggingEnabled = false)
    queue.onCatalogUpdated(sampleCatalog())
    queue.updateDockAndDrawerTargets(
      dockOrder = listOf("appA", "appB", "appC"),
      drawerTargets = listOf("com.game" to null),
    )

    queue.prioritize("appB")
    val keys = queue.pendingTaskKeysSnapshot()
    assertEquals(listOf("item:b1", "item:b2", "item:b3", "item:b4"), keys.take(4))
    assertEquals("item:now1", keys[4])
  }

  @Test
  fun prioritizeRowItems_movesNextItemsToFrontInOrder() {
    val ops = FakePrepOps()
    val queue = PrepQueue(ops = ops, dispatcher = Dispatchers.Unconfined, debugLoggingEnabled = false)
    queue.onCatalogUpdated(sampleCatalog())
    queue.updateDockAndDrawerTargets(
      dockOrder = listOf("appA", "appB", "appC"),
      drawerTargets = emptyList(),
    )

    queue.prioritize(listOf("now5", "now6", "now7", "now1"))
    val keys = queue.pendingTaskKeysSnapshot()
    assertEquals(listOf("item:now5", "item:now6", "item:now7", "item:now1"), keys.take(4))
    assertEquals("item:now2", keys[4])
  }

  @Test
  fun skipAlreadyPrepared_diskCheckSkipsWithoutNetworkOrDecode() = runBlocking {
    val catalog = LiveCatalog(
      homeItemIds = listOf("now1", "now2"),
      apps = listOf(app("appA", "pkg.a", listOf("a1"))),
      items = listOf(item("now1"), item("now2"), item("a1")),
    )
    val ops = FakePrepOps(
      alreadyPreparedIds = setOf("now1", "a1", "drawer:com.game"),
      backdropNeedsNetworkIds = setOf("now2"),
    )
    val logs = Collections.synchronizedList(mutableListOf<String>())
    val queue = PrepQueue(
      ops = ops,
      dispatcher = Dispatchers.Default,
      debugLoggingEnabled = true,
      logger = { logs += it },
    )
    queue.onCatalogUpdated(catalog)
    queue.updateDockAndDrawerTargets(listOf("appA"), listOf("com.game" to null))
    queue.onFirstHomeFrameReady()
    withTimeout(5_000L) { queue.awaitPassCompletion() }

    assertEquals(listOf("now2"), ops.preparedOrder)
    assertEquals(listOf("backdrop:now2"), ops.networkCalls)
    assertEquals(listOf("backdrop:now2"), ops.decodeCalls)
    assertTrue(logs.first() == "queue start size=4")
    assertTrue(logs.any { it.startsWith("prepared id=now2 src=network ") })
    assertTrue(logs.last().startsWith("queue end prepared=1 network=1 "))
  }

  @Test
  fun idleGating_pausesOnKeyInputIntroCinemaAndTrailerAndResumesAfter1500ms() = runBlocking {
    val nowMs = AtomicLong(10_000L)
    val logs = Collections.synchronizedList(mutableListOf<String>())
    val catalog = LiveCatalog(
      homeItemIds = listOf("now1", "now2"),
      items = listOf(item("now1"), item("now2")),
    )
    val ops = FakePrepOps(backdropNeedsNetworkIds = setOf("now1", "now2"))
    val queue = PrepQueue(
      ops = ops,
      dispatcher = Dispatchers.Default,
      clockMs = { nowMs.get() },
      delayFn = { ms ->
        nowMs.addAndGet(ms)
      },
      inputResumeDelayMs = 1500L,
      debugLoggingEnabled = true,
      logger = { logs += it },
    )

    // Key input just happened -> must pause with reason=input, wait 1500ms, then resume
    queue.onKeyInput()
    queue.onCatalogUpdated(catalog)
    queue.onFirstHomeFrameReady()
    withTimeout(5_000L) { queue.awaitPassCompletion() }

    assertTrue("Expected paused reason=input in $logs", logs.contains("paused reason=input"))
    assertTrue("Expected resumed in $logs", logs.contains("resumed"))
    assertTrue("Expected elapsed >= 1500ms", nowMs.get() >= 11_500L)

    // Now test intro, cinema transition, and trailer gating
    val logs2 = Collections.synchronizedList(mutableListOf<String>())
    val ops2 = FakePrepOps()
    val queue2 = PrepQueue(
      ops = ops2,
      dispatcher = Dispatchers.Default,
      clockMs = { nowMs.get() },
      delayFn = { ms -> nowMs.addAndGet(ms) },
      debugLoggingEnabled = true,
      logger = { logs2 += it },
    )
    queue2.setGateState(introOrHold = true, cinemaTransitioning = false, trailerPlaying = false)
    queue2.onCatalogUpdated(catalog)
    queue2.onFirstHomeFrameReady()
    delay(40L)
    assertEquals(emptyList<String>(), ops2.preparedOrder)
    assertTrue(logs2.contains("paused reason=intro"))

    queue2.setGateState(introOrHold = false, cinemaTransitioning = true, trailerPlaying = false)
    delay(40L)
    assertEquals(emptyList<String>(), ops2.preparedOrder)
    assertTrue(logs2.contains("paused reason=cinema_transition"))

    queue2.setGateState(introOrHold = false, cinemaTransitioning = false, trailerPlaying = true)
    delay(40L)
    assertEquals(emptyList<String>(), ops2.preparedOrder)
    assertTrue(logs2.contains("paused reason=trailer"))

    queue2.setGateState(introOrHold = false, cinemaTransitioning = false, trailerPlaying = false)
    withTimeout(5_000L) { queue2.awaitPassCompletion() }
    assertTrue(logs2.contains("resumed"))
    assertEquals(setOf("now1", "now2"), ops2.preparedOrder.toSet())
  }

  @Test
  fun concurrencyLimits_neverExceedTwoDownloadsOrOneDecodeAndReleaseBuildLogsNothing() = runBlocking {
    val items = (1..8).map { item("m$it") }
    val catalog = LiveCatalog(homeItemIds = items.map { it.id }, items = items)
    val ops = FakePrepOps(
      backdropNeedsNetworkIds = items.map { it.id }.toSet(),
      downloadDelayMs = 20L,
      decodeDelayMs = 15L,
    )
    val releaseLogs = Collections.synchronizedList(mutableListOf<String>())
    val queue = PrepQueue(
      ops = ops,
      dispatcher = Dispatchers.Default,
      debugLoggingEnabled = false,
      logger = { releaseLogs += it },
    )
    queue.onCatalogUpdated(catalog)
    queue.onFirstHomeFrameReady()
    withTimeout(5_000L) { queue.awaitPassCompletion() }

    assertTrue(ops.maxConcurrentDownloads.get() <= 2)
    assertTrue(ops.maxConcurrentDecodes.get() <= 1)
    assertEquals(8, ops.preparedOrder.size)
    assertFalse(releaseLogs.isNotEmpty())
  }

  @Test
  fun channel20ItemsQueuedAndItems11To20EnrichInBackground() = runBlocking {
    val chIds = (1..20).map { "ch$it" }
    val enrichedIds = Collections.synchronizedSet(mutableSetOf<String>())
    val items = chIds.mapIndexed { idx, id ->
      // Items 11..20 start lightweight (empty backdrop, null logo) awaiting PrepQueue detail enrichment
      if (idx >= 10) {
        item(id, backdrop = "", logo = null)
      } else {
        item(id)
      }
    }
    val catalog = LiveCatalog(
      homeItemIds = listOf("now1"),
      apps = listOf(app("netflix", "com.netflix.ninja", chIds)),
      items = listOf(item("now1")) + items,
    )
    val built = PrepQueue.buildOrderedTasks(
      catalog = catalog,
      dockOrder = listOf("netflix"),
      drawerTargets = emptyList(),
    )
    val queuedChannelIds = built.tasks
      .filterIsInstance<PrepTask.ContentItem>()
      .filter { it.item.id.startsWith("ch") }
      .map { it.item.id }
    assertEquals(20, queuedChannelIds.size)
    assertEquals(chIds, queuedChannelIds)

    val ops = object : PrepQueueOps {
      private val inner = FakePrepOps(
        alreadyPreparedIds = setOf("now1") + (1..10).map { "ch$it" }.toSet(),
        backdropNeedsNetworkIds = (11..20).map { "ch$it" }.toSet(),
        logoNeedsNetworkIds = (11..20).map { "ch$it" }.toSet(),
      )

      override suspend fun isDetailOnDisk(item: MediaItem): Boolean = item.id !in (11..20).map { "ch$it" }
      override suspend fun prepareDetailOnDisk(item: MediaItem, downloadSemaphore: Semaphore): Boolean =
        prepareDetailAndEnrich(item, downloadSemaphore).first

      override suspend fun prepareDetailAndEnrich(
        item: MediaItem,
        downloadSemaphore: Semaphore,
      ): Pair<Boolean, MediaItem?> {
        enrichedIds += item.id
        inner.networkCalls += "detail:${item.id}"
        val enriched = item.copy(backdropPath = "/bd_${item.id}.jpg", logoPath = "/logo_${item.id}.png")
        return true to enriched
      }

      override fun isBackdropOnDisk(path: String): Boolean = inner.isBackdropOnDisk(path)
      override suspend fun prepareBackdropOnDisk(
        path: String,
        withDownloadPermit: suspend (suspend () -> ByteArray?) -> ByteArray?,
        withDecodePermit: suspend (suspend () -> Boolean) -> Boolean,
      ): PrepOutcome = inner.prepareBackdropOnDisk(path, withDownloadPermit, withDecodePermit)

      override fun isOwnImageOnDisk(url: String, centerCropAspectRatio: Float?): Boolean = true
      override suspend fun prepareOwnImageOnDisk(
        url: String,
        centerCropAspectRatio: Float?,
        withDownloadPermit: suspend (suspend () -> ByteArray?) -> ByteArray?,
        withDecodePermit: suspend (suspend () -> Boolean) -> Boolean,
      ): PrepOutcome = PrepOutcome(prepared = false, usedNetwork = false)

      override fun isLogoOnDisk(logoPath: String): Boolean = inner.isLogoOnDisk(logoPath)
      override suspend fun prepareLogoOnDisk(
        logoPath: String,
        withDownloadPermit: suspend (suspend () -> ByteArray?) -> ByteArray?,
        withDecodePermit: suspend (suspend () -> Boolean) -> Boolean,
      ): PrepOutcome = inner.prepareLogoOnDisk(logoPath, withDownloadPermit, withDecodePermit)

      override fun isDrawerArtPrepared(packageName: String): Boolean = true
      override fun prepareDrawerArt(packageName: String, assetFallbackPath: String?): Boolean = false
    }

    val queue = PrepQueue(ops = ops, dispatcher = Dispatchers.Default, debugLoggingEnabled = false)
    queue.onCatalogUpdated(catalog)
    queue.updateDockAndDrawerTargets(listOf("netflix"), emptyList())
    queue.onFirstHomeFrameReady()
    withTimeout(5_000L) { queue.awaitPassCompletion() }

    assertEquals((11..20).map { "ch$it" }.toSet(), enrichedIds)
  }

  /** Ops whose details are already cached on disk: only the rebuild from cache is exercised. */
  private class CachedDetailOps(private val inner: FakePrepOps) : PrepQueueOps by inner {
    val published = Collections.synchronizedList(mutableListOf<List<MediaItem>>())

    override suspend fun isDetailOnDisk(item: MediaItem): Boolean = true

    override suspend fun prepareDetailAndEnrich(
      item: MediaItem,
      downloadSemaphore: Semaphore,
    ): Pair<Boolean, MediaItem?> =
      false to item.copy(dur = "120 min", logoPath = "/logo_${item.id}.png")

    override fun publishEnrichedItems(items: List<MediaItem>) {
      published.add(items)
    }
  }

  private fun lightweight(id: String) = item(id, logo = null).copy(dur = "")

  private fun runEnrichPass(ids: List<String>): CachedDetailOps {
    val catalog = LiveCatalog(
      homeItemIds = emptyList(),
      apps = listOf(app("netflix", "com.netflix.ninja", ids)),
      items = ids.map { lightweight(it) },
    )
    val ops = CachedDetailOps(FakePrepOps(alreadyPreparedIds = ids.toSet()))
    val queue = PrepQueue(ops = ops, dispatcher = Dispatchers.Default, debugLoggingEnabled = false)
    queue.onCatalogUpdated(catalog)
    queue.updateDockAndDrawerTargets(listOf("netflix"), emptyList())
    queue.onFirstHomeFrameReady()
    runBlocking { withTimeout(5_000L) { queue.awaitPassCompletion() } }
    return ops
  }

  @Test
  fun lightweightItemWithCachedDetailIsEnrichedWithLogoWithoutNetwork() {
    val ops = runEnrichPass(listOf("ch1"))
    val enriched = ops.published.flatMap { it }
    assertEquals(1, enriched.size)
    assertEquals("/logo_ch1.png", enriched.single().logoPath)
    assertEquals("120 min", enriched.single().dur)
    assertFalse(enriched.single().isLightweightChannelEntry())
  }

  @Test
  fun enrichedItemsArePublishedOneRevisionPerBatchOfFive() {
    val ids = (1..12).map { "ch$it" }
    val ops = runEnrichPass(ids)
    val sizes = ops.published.map { it.size }
    assertEquals(ids.toSet(), ops.published.flatMap { it }.map { it.id }.toSet())
    assertEquals(listOf(2, 5, 5), sizes.sorted())
  }

  @Test
  fun enrichedItemWithoutLogoIsStillToPrepareWhenDetailHasUnrejectedCandidate() {
    val noLogo = item("a", logo = null)
    assertTrue(noLogo.needsLogoRetry(listOf("/x.png")) { false })
    assertTrue(noLogo.needsLogoRetry(listOf("/x.png", "/y.png")) { it == "/x.png" })
  }

  @Test
  fun logoRetryStopsWhenNoCandidatesOrAllRejectedOrLogoPresent() {
    val noLogo = item("a", logo = null)
    assertFalse(noLogo.needsLogoRetry(emptyList()) { false })
    assertFalse(noLogo.needsLogoRetry(listOf("/x.png", "/y.png")) { true })
    assertFalse(item("a", logo = "/x.png").needsLogoRetry(listOf("/x.png")) { false })
    assertFalse(item("a", logo = null).copy(tmdbMatched = false).needsLogoRetry(listOf("/x.png")) { false })
  }

  @Test
  fun enrichedItemMissingLogoIsRetriedOnceAndRejectedLogoIsNotRetried() = runBlocking {
    val retried = Collections.synchronizedList(mutableListOf<String>())
    val rejected = mutableSetOf<String>()
    val ops = object : PrepQueueOps by FakePrepOps() {
      override suspend fun hasPendingLogo(item: MediaItem): Boolean =
        item.needsLogoRetry(listOf("/logo_${item.id}.png")) { it in rejected }
      override suspend fun prepareDetailAndEnrich(item: MediaItem, downloadSemaphore: Semaphore): Pair<Boolean, MediaItem?> {
        retried += item.id
        rejected += "/logo_${item.id}.png"
        return false to null
      }
    }
    val catalog = LiveCatalog(
      items = listOf(item("a", logo = null)),
      apps = listOf(app("x", "pkg.x", listOf("a"))),
      homeItemIds = listOf("a"),
    )
    repeat(2) {
      val queue = PrepQueue(ops = ops, dispatcher = Dispatchers.Default, debugLoggingEnabled = false)
      queue.onFirstHomeFrameReady()
      queue.onCatalogUpdated(catalog)
      withTimeout(5_000) { queue.awaitPassCompletion() }
    }
    assertEquals(listOf("a"), retried.toList())
  }

  @Test
  fun pausesWhileUnderMemoryPressureAndResumesWhenHealthy() = runBlocking {
    val ops = FakePrepOps()
    var underPressure = true
    val queue = PrepQueue(
      ops = ops,
      dispatcher = Dispatchers.Default,
      isMemoryPressure = { underPressure },
      pressurePollDelayMs = 20L,
      debugLoggingEnabled = false,
    )
    val catalog = LiveCatalog(
      items = listOf(item("a")),
      apps = listOf(app("x", "pkg.x", listOf("a"))),
      homeItemIds = listOf("a"),
    )
    queue.onFirstHomeFrameReady()
    queue.onCatalogUpdated(catalog)
    delay(60L)
    assertFalse(queue.isIdle())
    assertTrue(ops.preparedOrder.isEmpty())

    underPressure = false
    withTimeout(5_000) { queue.awaitPassCompletion() }
    assertTrue(queue.isIdle())
    assertTrue(ops.preparedOrder.isNotEmpty())
  }
}
