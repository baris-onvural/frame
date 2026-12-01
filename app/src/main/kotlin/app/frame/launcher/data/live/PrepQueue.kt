package app.frame.launcher.data.live

import android.os.Process
import android.os.SystemClock
import android.util.Log
import app.frame.launcher.BuildConfig
import app.frame.launcher.data.model.LiveCatalog
import app.frame.launcher.data.model.MediaItem
import app.frame.launcher.domain.rules.CacheBudgetRules
import app.frame.launcher.domain.rules.LiveDataRules
import app.frame.launcher.domain.rules.MemoryPressureRules
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit

data class PrepOutcome(
  val prepared: Boolean,
  val usedNetwork: Boolean,
)

interface PrepQueueOps {
  suspend fun isDetailOnDisk(item: MediaItem): Boolean
  suspend fun prepareDetailOnDisk(item: MediaItem, downloadSemaphore: Semaphore): Boolean
  suspend fun prepareDetailAndEnrich(
    item: MediaItem,
    downloadSemaphore: Semaphore,
  ): Pair<Boolean, MediaItem?> = prepareDetailOnDisk(item, downloadSemaphore) to null
  /**
   * §11.10 Writes [items] (rebuilt from cached details) into the published catalog as one new revision.
   * [prepareDetailAndEnrich] itself never publishes; [PrepQueue] batches and calls this.
   */
  fun publishEnrichedItems(items: List<MediaItem>) {}
  /** §11.10 True when [item] has no logo yet but its cached detail offers a logo that was not rejected. */
  suspend fun hasPendingLogo(item: MediaItem): Boolean = false
  fun isBackdropOnDisk(path: String): Boolean
  fun isBackdropOnDisk(path: String, includeGray: Boolean): Boolean = isBackdropOnDisk(path)
  suspend fun prepareBackdropOnDisk(
    path: String,
    withDownloadPermit: suspend (suspend () -> ByteArray?) -> ByteArray?,
    withDecodePermit: suspend (suspend () -> Boolean) -> Boolean,
  ): PrepOutcome
  suspend fun prepareBackdropOnDisk(
    path: String,
    includeGray: Boolean,
    withDownloadPermit: suspend (suspend () -> ByteArray?) -> ByteArray?,
    withDecodePermit: suspend (suspend () -> Boolean) -> Boolean,
  ): PrepOutcome = prepareBackdropOnDisk(path, withDownloadPermit, withDecodePermit)
  fun isOwnImageOnDisk(url: String, centerCropAspectRatio: Float?): Boolean
  fun isOwnImageOnDisk(url: String, centerCropAspectRatio: Float?, includeGray: Boolean): Boolean =
    isOwnImageOnDisk(url, centerCropAspectRatio)
  suspend fun prepareOwnImageOnDisk(
    url: String,
    centerCropAspectRatio: Float?,
    withDownloadPermit: suspend (suspend () -> ByteArray?) -> ByteArray?,
    withDecodePermit: suspend (suspend () -> Boolean) -> Boolean,
  ): PrepOutcome
  suspend fun prepareOwnImageOnDisk(
    url: String,
    centerCropAspectRatio: Float?,
    includeGray: Boolean,
    withDownloadPermit: suspend (suspend () -> ByteArray?) -> ByteArray?,
    withDecodePermit: suspend (suspend () -> Boolean) -> Boolean,
  ): PrepOutcome = prepareOwnImageOnDisk(url, centerCropAspectRatio, withDownloadPermit, withDecodePermit)
  fun isLogoOnDisk(logoPath: String): Boolean
  suspend fun prepareLogoOnDisk(
    logoPath: String,
    withDownloadPermit: suspend (suspend () -> ByteArray?) -> ByteArray?,
    withDecodePermit: suspend (suspend () -> Boolean) -> Boolean,
  ): PrepOutcome
  fun isDrawerArtPrepared(packageName: String): Boolean
  fun ensureDrawerCapacity(count: Int) {}
  fun prepareDrawerArt(packageName: String, assetFallbackPath: String?): Boolean
}

/**
 * §11.10 A channel item that was published without details (items 11–20): no runtime line and no clearlogo yet.
 * Rebuilding it from the detail cache gives the same result as an eagerly detailed item.
 */
internal fun MediaItem.isLightweightChannelEntry(): Boolean =
  tmdbMatched && tmdbId != null && mediaType != null && dur.isBlank() && logoPath.isNullOrBlank()

/**
 * §11.10 A matched item without a logo is still "to prepare" when its detail has a logo candidate that was
 * not rejected by the plate rule ([isRejected] is remembered per logo path, so rejected logos are not retried).
 */
internal fun MediaItem.needsLogoRetry(candidates: List<String>, isRejected: (String) -> Boolean): Boolean =
  tmdbMatched && tmdbId != null && mediaType != null && logoPath.isNullOrBlank() &&
    candidates.any { !isRejected(it) }

sealed interface PrepTask {
  val taskKey: String

  data class ContentItem(
    val item: MediaItem,
    val appIds: Set<String>,
    val grayTier: CacheBudgetRules.PrepGrayTier = CacheBudgetRules.PrepGrayTier.PRIORITY_WITH_GRAY,
  ) : PrepTask {
    override val taskKey: String = "item:${item.id}"
  }

  data class DrawerArt(
    val packageName: String,
    val assetFallbackPath: String?,
  ) : PrepTask {
    override val taskKey: String = "drawer:$packageName"
  }
}

/**
 * §11.10 Background disk preparation queue:
 * - One ordered queue rebuilt from the catalog on publish:
 *   Now 1–20 -> each dock app's items 1–3 round-robin in dock order ->
 *   rest of each channel (<= 20) round-robin -> drawer card art.
 * - Focus reorders via [prioritize].
 * - Idle-gated: pauses on any key input, intro/signature hold, cinema enter/exit transitions,
 *   and trailer playback; resumes 1.5 s after input stops.
 * - Low-priority background dispatcher, max 2 concurrent downloads, max 1 decode at a time.
 * - Skips items already prepared on disk (no network, no decode).
 */
class PrepQueue(
  private val ops: PrepQueueOps,
  dispatcher: CoroutineDispatcher = defaultDispatcher(),
  private val clockMs: () -> Long = { monotonicElapsedMs() },
  private val delayFn: suspend (Long) -> Unit = { ms -> delay(ms) },
  private val inputResumeDelayMs: Long = INPUT_RESUME_DELAY_MS,
  private val isMemoryPressure: () -> Boolean = { false },
  private val pressurePollDelayMs: Long = MemoryPressureRules.PRESSURE_POLL_MS,
  private val debugLoggingEnabled: Boolean = BuildConfig.DEBUG,
  private val logger: (String) -> Unit = { msg -> Log.i(TAG, msg) },
  private val onPassStarted: () -> Unit = {},
  private val onPassFinished: (durationMs: Long) -> Unit = {},
) {
  private val scope = CoroutineScope(SupervisorJob() + dispatcher)
  private val downloadSemaphore = Semaphore(MAX_CONCURRENT_DOWNLOADS)
  private val decodeSemaphore = Semaphore(MAX_CONCURRENT_DECODES)
  private val gateRevision = MutableStateFlow(0L)
  private val idleMutex = Mutex()
  private val queueLock = Any()

  private var latestCatalog: LiveCatalog = LiveCatalog()
  private var latestDockOrder: List<String> = emptyList()
  private var latestDrawerTargets: List<Pair<String, String?>> = emptyList()
  private var lastBuildSignature: List<String> = emptyList()

  private val pendingTasks = ArrayDeque<PrepTask>()
  private var channelOrderByApp: Map<String, List<String>> = emptyMap()

  @Volatile private var firstHomeFrameReady = false
  @Volatile private var introOrHoldActive = false
  @Volatile private var cinemaTransitioningActive = false
  @Volatile private var trailerPlayingActive = false
  @Volatile private var lastInputElapsedMs = Long.MIN_VALUE
  @Volatile private var pausedReason: String? = null

  private var activePassJob: Job? = null

  /** Counts passes that ran to the end and prepared at least one item (cache sweep trigger, §11.6). */
  val completedPassCount = MutableStateFlow(0L)

  private val enrichedBatch = ArrayList<MediaItem>()
  private val enrichedBatchLock = Any()

  fun onFirstHomeFrameReady() {
    val shouldStart = synchronized(queueLock) {
      if (firstHomeFrameReady) return@synchronized false
      firstHomeFrameReady = true
      pendingTasks.isNotEmpty()
    }
    if (shouldStart) {
      restartPass()
    }
  }

  fun onCatalogUpdated(catalog: LiveCatalog) {
    val changed = synchronized(queueLock) {
      latestCatalog = catalog
      rebuildLocked()
    }
    if (changed && firstHomeFrameReady) {
      restartPass()
    }
  }

  /**
   * Records the catalog the repository just published after an enrichment batch, without rebuilding
   * or restarting the queue (the queue already prepared those items' images itself).
   */
  fun onCatalogEnriched(catalog: LiveCatalog) {
    synchronized(queueLock) { latestCatalog = catalog }
  }

  fun updateDockAndDrawerTargets(
    dockOrder: List<String>,
    drawerTargets: List<Pair<String, String?>>,
  ) {
    val cleanDock = dockOrder.filter { it.isNotBlank() }.distinct()
    val cleanDrawer = drawerTargets.filter { it.first.isNotBlank() }.distinctBy { it.first }
    val changed = synchronized(queueLock) {
      if (cleanDock == latestDockOrder && cleanDrawer == latestDrawerTargets) {
        return@synchronized false
      }
      latestDockOrder = cleanDock
      latestDrawerTargets = cleanDrawer
      rebuildLocked()
    }
    if (cleanDrawer.isNotEmpty()) {
      ops.ensureDrawerCapacity(cleanDrawer.size)
    }
    if (changed && firstHomeFrameReady) {
      restartPass()
    }
  }

  /**
   * Moves all remaining queue items belonging to [appId] to the front in channel order.
   */
  fun prioritize(appId: String) {
    if (appId.isBlank()) return
    synchronized(queueLock) {
      if (pendingTasks.isEmpty()) return
      val appItemOrder = channelOrderByApp[appId].orEmpty()
      val posById = appItemOrder.withIndex().associate { it.value to it.index }
      val matching = mutableListOf<PrepTask.ContentItem>()
      val remaining = ArrayList<PrepTask>(pendingTasks.size)
      for (task in pendingTasks) {
        if (task is PrepTask.ContentItem && appId in task.appIds) {
          matching += task
        } else {
          remaining += task
        }
      }
      if (matching.isEmpty()) return
      matching.sortBy { posById[it.item.id] ?: Int.MAX_VALUE }
      pendingTasks.clear()
      pendingTasks.addAll(matching)
      pendingTasks.addAll(remaining)
    }
  }

  /**
   * Moves all remaining queue items matching [rowItemIds] to the front in [rowItemIds] order.
   */
  fun prioritize(rowItemIds: List<String>) {
    if (rowItemIds.isEmpty()) return
    synchronized(queueLock) {
      if (pendingTasks.isEmpty()) return
      val posById = LinkedHashMap<String, Int>(rowItemIds.size)
      rowItemIds.forEachIndexed { index, id ->
        if (id.isNotBlank() && id !in posById) posById[id] = index
      }
      if (posById.isEmpty()) return
      val matching = mutableListOf<PrepTask.ContentItem>()
      val remaining = ArrayList<PrepTask>(pendingTasks.size)
      for (task in pendingTasks) {
        if (task is PrepTask.ContentItem && task.item.id in posById) {
          matching += task
        } else {
          remaining += task
        }
      }
      if (matching.isEmpty()) return
      matching.sortBy { posById[it.item.id] ?: Int.MAX_VALUE }
      pendingTasks.clear()
      pendingTasks.addAll(matching)
      pendingTasks.addAll(remaining)
    }
  }

  fun onKeyInput() {
    lastInputElapsedMs = clockMs()
    gateRevision.update { it + 1L }
  }

  fun setGateState(
    introOrHold: Boolean = introOrHoldActive,
    cinemaTransitioning: Boolean = cinemaTransitioningActive,
    trailerPlaying: Boolean = trailerPlayingActive,
  ) {
    val changed = introOrHold != introOrHoldActive ||
      cinemaTransitioning != cinemaTransitioningActive ||
      trailerPlaying != trailerPlayingActive
    introOrHoldActive = introOrHold
    cinemaTransitioningActive = cinemaTransitioning
    trailerPlayingActive = trailerPlaying
    if (changed) {
      gateRevision.update { it + 1L }
    }
  }

  /** §8.16 True when no gate (input, intro, cinema transition, trailer) currently pauses background work. */
  fun isIdle(): Boolean = firstHomeFrameReady && currentPauseReason(clockMs()) == null

  /** Suspends until [isIdle]'s gates are all open (same gate the preparation queue waits on). */
  suspend fun awaitIdleGate() = awaitIdle()

  fun pendingTaskKeysSnapshot(): List<String> = synchronized(queueLock) {
    pendingTasks.map { it.taskKey }
  }

  fun cancel() {
    activePassJob?.cancel()
    activePassJob = null
  }

  internal suspend fun awaitPassCompletion() {
    activePassJob?.join()
  }

  private fun rebuildLocked(): Boolean {
    val built = buildOrderedTasks(latestCatalog, latestDockOrder, latestDrawerTargets)
    val signature = built.tasks.map { task ->
      when (task) {
        is PrepTask.ContentItem ->
          "${task.item.id}|${task.item.backdropPath}|${task.item.ownImageUrl.orEmpty()}|${task.item.logoPath.orEmpty()}"
        is PrepTask.DrawerArt -> task.taskKey
      }
    }
    if (signature == lastBuildSignature && pendingTasks.isNotEmpty()) {
      channelOrderByApp = built.channelOrderByApp
      return false
    }
    if (signature == lastBuildSignature && signature.isEmpty()) {
      return false
    }
    lastBuildSignature = signature
    channelOrderByApp = built.channelOrderByApp
    pendingTasks.clear()
    pendingTasks.addAll(built.tasks)
    return built.tasks.isNotEmpty()
  }

  private fun restartPass() {
    val prev = activePassJob
    prev?.cancel()
    val size = synchronized(queueLock) { pendingTasks.size }
    if (size == 0) {
      activePassJob = null
      return
    }
    pausedReason = null
    activePassJob = scope.launch {
      prev?.join()
      runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND) }
      val currentSize = synchronized(queueLock) { pendingTasks.size }
      if (currentSize > 0) {
        runPass(currentSize)
      }
    }
  }

  private suspend fun runPass(initialSize: Int) {
    logDebug("queue start size=$initialSize")
    onPassStarted()
    val passStartMs = clockMs()
    val preparedCount = AtomicInteger(0)
    val networkCount = AtomicInteger(0)
    var completed = false
    try {
      coroutineScope {
        repeat(MAX_CONCURRENT_DOWNLOADS) {
          launch {
            runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND) }
            while (isActive) {
              awaitIdle()
              val task = synchronized(queueLock) {
                if (pendingTasks.isEmpty()) null else pendingTasks.removeFirst()
              } ?: break
              processTask(task, preparedCount, networkCount)
            }
          }
        }
      }
      completed = true
    } finally {
      flushEnriched()
      val totalMs = (clockMs() - passStartMs).coerceAtLeast(0L)
      logDebug("queue end prepared=${preparedCount.get()} network=${networkCount.get()} ms=$totalMs")
      onPassFinished(totalMs)
      if (completed && preparedCount.get() > 0) {
        completedPassCount.update { it + 1 }
      }
    }
  }

  private suspend fun processTask(
    task: PrepTask,
    preparedCount: AtomicInteger,
    networkCount: AtomicInteger,
  ) {
    when (task) {
      is PrepTask.ContentItem -> processContentItem(task.item, task.grayTier, preparedCount, networkCount)
      is PrepTask.DrawerArt -> processDrawerArt(task, preparedCount)
    }
  }

  private suspend fun processContentItem(
    item: MediaItem,
    grayTier: CacheBudgetRules.PrepGrayTier,
    preparedCount: AtomicInteger,
    networkCount: AtomicInteger,
  ) {
    val includeGray = CacheBudgetRules.shouldPrebuildGrayOnDisk(grayTier)
    var activeItem = item
    val needsDetail = item.tmdbMatched && item.tmdbId != null && item.mediaType != null &&
      !ops.isDetailOnDisk(item)
    // §11.10 A lightweight catalog entry is rebuilt from its (cached or just fetched) details.
    val needsEnrich = item.isLightweightChannelEntry() ||
      (item.tmdbMatched && item.logoPath.isNullOrBlank() && ops.hasPendingLogo(item))
    var activeMs = 0L
    var didWork = false
    var usedNetwork = false

    if (needsDetail || needsEnrich) {
      awaitIdle()
      val t0 = clockMs()
      val (fetched, enrichedItem) = ops.prepareDetailAndEnrich(item, downloadSemaphore)
      activeMs += (clockMs() - t0).coerceAtLeast(0L)
      if (fetched) {
        didWork = true
        usedNetwork = true
      }
      if (enrichedItem != null) {
        activeItem = enrichedItem
        if (enrichedItem != item) queueEnriched(enrichedItem)
      }
    }

    val ownUrl = activeItem.ownImageUrl?.takeIf { !activeItem.tmdbMatched && it.isNotBlank() }
    val needsBackdrop = when {
      activeItem.backdropPath.isNotBlank() -> !ops.isBackdropOnDisk(activeItem.backdropPath, includeGray)
      ownUrl != null -> !ops.isOwnImageOnDisk(ownUrl, activeItem.ownImageCropAspectRatio, includeGray)
      else -> false
    }
    val logoPath = activeItem.logoPath?.takeIf { it.isNotBlank() }
    val needsLogo = logoPath != null && !ops.isLogoOnDisk(logoPath)

    if (!didWork && !needsBackdrop && !needsLogo) {
      return
    }

    if (needsBackdrop) {
      awaitIdle()
      val t0 = clockMs()
      val outcome = if (activeItem.backdropPath.isNotBlank()) {
        ops.prepareBackdropOnDisk(
          path = activeItem.backdropPath,
          includeGray = includeGray,
          withDownloadPermit = { block -> downloadSemaphore.withPermit { block() } },
          withDecodePermit = { block -> decodeSemaphore.withPermit { block() } },
        )
      } else if (ownUrl != null) {
        ops.prepareOwnImageOnDisk(
          url = ownUrl,
          centerCropAspectRatio = activeItem.ownImageCropAspectRatio,
          includeGray = includeGray,
          withDownloadPermit = { block -> downloadSemaphore.withPermit { block() } },
          withDecodePermit = { block -> decodeSemaphore.withPermit { block() } },
        )
      } else {
        PrepOutcome(prepared = false, usedNetwork = false)
      }
      activeMs += (clockMs() - t0).coerceAtLeast(0L)
      if (outcome.prepared) didWork = true
      if (outcome.usedNetwork) usedNetwork = true
    }

    if (logoPath != null && needsLogo) {
      awaitIdle()
      val t0 = clockMs()
      val outcome = ops.prepareLogoOnDisk(
        logoPath = logoPath,
        withDownloadPermit = { block -> downloadSemaphore.withPermit { block() } },
        withDecodePermit = { block -> decodeSemaphore.withPermit { block() } },
      )
      activeMs += (clockMs() - t0).coerceAtLeast(0L)
      if (outcome.prepared) didWork = true
      if (outcome.usedNetwork) usedNetwork = true
    }

    if (didWork) {
      preparedCount.incrementAndGet()
      if (usedNetwork) networkCount.incrementAndGet()
      val src = if (usedNetwork) "network" else "disk"
      logDebug("prepared id=${activeItem.id} src=$src ms=$activeMs")
    }
  }

  private suspend fun processDrawerArt(
    task: PrepTask.DrawerArt,
    preparedCount: AtomicInteger,
  ) {
    if (ops.isDrawerArtPrepared(task.packageName)) return
    awaitIdle()
    val t0 = clockMs()
    val built = decodeSemaphore.withPermit {
      if (ops.isDrawerArtPrepared(task.packageName)) {
        false
      } else {
        ops.prepareDrawerArt(task.packageName, task.assetFallbackPath)
      }
    }
    val elapsed = (clockMs() - t0).coerceAtLeast(0L)
    if (built) {
      preparedCount.incrementAndGet()
      logDebug("prepared id=${task.taskKey} src=disk ms=$elapsed")
    }
  }

  private fun queueEnriched(item: MediaItem) {
    val full = synchronized(enrichedBatchLock) {
      enrichedBatch += item
      if (enrichedBatch.size >= ENRICH_BATCH_SIZE) {
        ArrayList(enrichedBatch).also { enrichedBatch.clear() }
      } else {
        null
      }
    }
    if (full != null) publishEnriched(full)
  }

  private fun flushEnriched() {
    val rest = synchronized(enrichedBatchLock) {
      if (enrichedBatch.isEmpty()) null else ArrayList(enrichedBatch).also { enrichedBatch.clear() }
    }
    if (rest != null) publishEnriched(rest)
  }

  private fun publishEnriched(items: List<MediaItem>) {
    runCatching { ops.publishEnrichedItems(items) }
    logDebug("enriched published count=${items.size}")
  }

  private suspend fun awaitIdle() {
    while (coroutineContext.isActive) {
      val now = clockMs()
      val reason = currentPauseReason(now)
      if (reason == null) {
        idleMutex.withLock {
          if (pausedReason != null && currentPauseReason(clockMs()) == null) {
            pausedReason = null
            logDebug("resumed")
          }
        }
        return
      }
      flushEnriched()
      idleMutex.withLock {
        if (pausedReason != reason) {
          pausedReason = reason
          logDebug("paused reason=$reason")
        }
      }
      if (reason == PAUSE_REASON_INPUT || reason == PAUSE_REASON_MEMORY) {
        val revBefore = gateRevision.value
        val waitMs = if (reason == PAUSE_REASON_INPUT) {
          (inputResumeDelayMs - (clockMs() - lastInputElapsedMs)).coerceAtLeast(1L)
        } else {
          pressurePollDelayMs.coerceAtLeast(1L)
        }
        coroutineScope {
          val timer = launch { delayFn(waitMs) }
          val wake = launch {
            gateRevision.first { it != revBefore }
            timer.cancel()
          }
          timer.join()
          wake.cancel()
        }
      } else {
        val revBefore = gateRevision.value
        if (currentPauseReason(clockMs()) == reason) {
          gateRevision.first { it != revBefore || currentPauseReason(clockMs()) == null }
        }
      }
    }
  }

  private fun currentPauseReason(nowMs: Long): String? = when {
    introOrHoldActive -> PAUSE_REASON_INTRO
    trailerPlayingActive -> PAUSE_REASON_TRAILER
    cinemaTransitioningActive -> PAUSE_REASON_CINEMA
    lastInputElapsedMs != Long.MIN_VALUE && (nowMs - lastInputElapsedMs) < inputResumeDelayMs ->
      PAUSE_REASON_INPUT
    isMemoryPressure() -> PAUSE_REASON_MEMORY
    else -> null
  }

  private fun logDebug(message: String) {
    if (debugLoggingEnabled) {
      runCatching { logger(message) }
    }
  }

  data class BuiltQueue(
    val tasks: List<PrepTask>,
    val channelOrderByApp: Map<String, List<String>>,
  )

  companion object {
    const val TAG = "FramePrep"
    const val INPUT_RESUME_DELAY_MS = LiveDataRules.INPUT_RESUME_DELAY_MS
    const val MAX_CONCURRENT_DOWNLOADS = 2
    const val MAX_CONCURRENT_DECODES = 1
    const val CHANNEL_HEAD_ROUND_ROBIN_COUNT = 3

    /** §11.10 Enriched items are published to the catalog in batches of this many (and at the end of a pass). */
    const val ENRICH_BATCH_SIZE = 5
    const val PAUSE_REASON_INPUT = "input"
    const val PAUSE_REASON_INTRO = "intro"
    const val PAUSE_REASON_CINEMA = "cinema_transition"
    const val PAUSE_REASON_TRAILER = "trailer"
    const val PAUSE_REASON_MEMORY = "memory"

    private fun monotonicElapsedMs(): Long = try {
      SystemClock.elapsedRealtime()
    } catch (_: Throwable) {
      System.nanoTime() / 1_000_000L
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private fun defaultDispatcher(): CoroutineDispatcher =
      kotlinx.coroutines.Dispatchers.IO.limitedParallelism(2)

    /**
     * Builds the single ordered preparation queue (§11.10):
     * 1. Now 1–20
     * 2. Each dock app's items 1–3 round-robin in dock order
     * 3. Rest of each channel (<= 10) round-robin in dock order
     * 4. Drawer card art
     */
    fun buildOrderedTasks(
      catalog: LiveCatalog,
      dockOrder: List<String>,
      drawerTargets: List<Pair<String, String?>>,
    ): BuiltQueue {
      val itemsById = catalog.items.associateBy { it.id }
      val appsById = catalog.apps.associateBy { it.id }
      val orderedAppIds = if (dockOrder.isNotEmpty()) {
        dockOrder.filter { it in appsById }
      } else {
        catalog.apps.map { it.id }
      }

      val channelOrderByApp = LinkedHashMap<String, List<String>>(orderedAppIds.size)
      val appIdsByItemId = HashMap<String, MutableSet<String>>()
      for (appId in orderedAppIds) {
        val chIds = appsById[appId]?.itemIds.orEmpty().take(LiveDataRules.CHANNEL_TARGET_COUNT)
        channelOrderByApp[appId] = chIds
        for (itemId in chIds) {
          appIdsByItemId.getOrPut(itemId) { LinkedHashSet() }.add(appId)
        }
      }

      val addedItemIds = HashSet<String>()
      val tasks = mutableListOf<PrepTask>()

      fun addContentItem(itemId: String, grayTier: CacheBudgetRules.PrepGrayTier) {
        if (!addedItemIds.add(itemId)) return
        val item = itemsById[itemId] ?: return
        tasks += PrepTask.ContentItem(
          item = item,
          appIds = appIdsByItemId[itemId]?.toSet().orEmpty(),
          grayTier = grayTier,
        )
      }

      // 1. Now 1–20
      for (itemId in catalog.homeItemIds.take(LiveDataRules.NOW_TARGET_COUNT)) {
        addContentItem(itemId, CacheBudgetRules.PrepGrayTier.PRIORITY_WITH_GRAY)
      }

      // 2. Each dock app's items 1–3 round-robin in dock order
      for (slot in 0 until CHANNEL_HEAD_ROUND_ROBIN_COUNT) {
        for (appId in orderedAppIds) {
          val itemId = channelOrderByApp[appId]?.getOrNull(slot) ?: continue
          addContentItem(itemId, CacheBudgetRules.PrepGrayTier.PRIORITY_WITH_GRAY)
        }
      }

      // 3. Rest of each channel (items 4..20) round-robin in dock order (color JPEG on disk; .l8 on demand)
      for (slot in CHANNEL_HEAD_ROUND_ROBIN_COUNT until LiveDataRules.CHANNEL_TARGET_COUNT) {
        for (appId in orderedAppIds) {
          val itemId = channelOrderByApp[appId]?.getOrNull(slot) ?: continue
          addContentItem(itemId, CacheBudgetRules.PrepGrayTier.COLOR_ONLY_ON_DISK)
        }
      }

      // 4. Drawer card art
      val seenPackages = HashSet<String>()
      for ((pkg, fallbackPath) in drawerTargets) {
        if (pkg.isNotBlank() && seenPackages.add(pkg)) {
          tasks += PrepTask.DrawerArt(packageName = pkg, assetFallbackPath = fallbackPath)
        }
      }

      return BuiltQueue(tasks = tasks, channelOrderByApp = channelOrderByApp)
    }
  }
}
