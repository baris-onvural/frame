package app.frame.launcher.data.live

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.util.Log
import androidx.core.content.ContextCompat
import app.frame.launcher.BuildConfig
import app.frame.launcher.data.AppLocation
import app.frame.launcher.data.FramePreferences
import app.frame.launcher.data.GenreTable
import app.frame.launcher.data.ProviderMapRepository
import app.frame.launcher.data.RegionSnapshotRepository
import app.frame.launcher.data.SetupLanguageChoices
import app.frame.launcher.data.model.LiveCatalog
import app.frame.launcher.data.model.MediaItem
import app.frame.launcher.data.model.ProviderMapEntry
import app.frame.launcher.data.tmdb.TmdbClient
import app.frame.launcher.data.tmdb.TmdbDetailResponse
import app.frame.launcher.data.trakt.TraktCacheSnapshot
import app.frame.launcher.data.trakt.TraktCacheStore
import app.frame.launcher.data.trakt.TraktClient
import app.frame.launcher.data.trakt.TraktRefreshResult
import app.frame.launcher.data.trakt.TraktUserData
import app.frame.launcher.data.trakt.TraktWriteResult
import app.frame.launcher.data.tv.TvFreshnessTracker
import app.frame.launcher.data.tv.TvProviderReader
import app.frame.launcher.domain.rules.LiveDataRules
import app.frame.launcher.domain.rules.SetupReadinessRules
import app.frame.launcher.domain.rules.displayOriginalTitle
import app.frame.launcher.domain.rules.isLatinScriptTitle
import app.frame.launcher.ui.backdrop.BackdropManager
import app.frame.launcher.ui.stage.ClearLogoManager
import app.frame.launcher.ui.stage.DrawerArtManager
import io.ktor.client.HttpClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

data class SetupPrepState(
  val started: Boolean = false,
  val completed: Int = 0,
  val total: Int = 1,
  /** §8.12 Weighted monotonic fill 0..1 shared by both inline counter and Final touches. */
  val fraction: Float = 0f,
  val ready: Boolean = false,
  /** §8.12 Finish: no progress for 20 s (network down) — continue with what is ready. */
  val stalled: Boolean = false,
) {
  /** Setup may start the intro reel: everything is ready, or the stall escape fired. */
  val canProceed: Boolean
    get() = started && (ready || stalled)
}

/**
 * Feeds [SetupReadinessRules] during setup prep: owns one monotonic progress fill across platform/language
 * changes so the inline counter and Final touches always share the exact same [SetupPrepState.fraction].
 */
internal class SetupPrepProgress(
  private val clock: () -> Long,
  private val publish: (SetupPrepState) -> Unit,
) {
  private var fetchCompleted = 0
  private var fetchTotal = 1
  private var fetchDone = false
  private var expectedFrames = SetupReadinessRules.FIRST_FRAME_COUNT
  private var frames: Map<String, SetupReadinessRules.FrameStatus> = emptyMap()
  private var expectedReelImages = SetupReadinessRules.REEL_IMAGE_COUNT
  private var reelImagesCompleted = 0
  private var reelDone = false
  private var lastCompleted = -1
  private var lastProgressAtMs = clock()
  private var stalled = false
  private var baseFill = 0f
  private var maxFill = 0f

  @Synchronized
  fun reset() {
    fetchCompleted = 0
    fetchTotal = 1
    fetchDone = false
    expectedFrames = SetupReadinessRules.FIRST_FRAME_COUNT
    frames = emptyMap()
    expectedReelImages = SetupReadinessRules.REEL_IMAGE_COUNT
    reelImagesCompleted = 0
    reelDone = false
    lastCompleted = -1
    lastProgressAtMs = clock()
    stalled = false
    baseFill = 0f
    maxFill = 0f
    publish(SetupPrepState())
  }

  /**
   * Starts a fresh prep pass (after a setting change) while preserving [maxFill] as `f0` so the
   * progress bar never moves backward (`fill = f0 + (1 - f0) * newWorkProgress`).
   */
  @Synchronized
  fun beginOrRestartWork(totalFetchSteps: Int = 1) {
    baseFill = maxFill
    fetchCompleted = 0
    fetchTotal = totalFetchSteps.coerceAtLeast(1)
    fetchDone = false
    expectedFrames = SetupReadinessRules.FIRST_FRAME_COUNT
    frames = emptyMap()
    expectedReelImages = SetupReadinessRules.REEL_IMAGE_COUNT
    reelImagesCompleted = 0
    reelDone = false
    lastCompleted = -1
    lastProgressAtMs = clock()
    stalled = false
    emit()
  }

  @Synchronized
  fun snapshot(): SetupReadinessRules.Snapshot = SetupReadinessRules.Snapshot(
    fetchCompleted = fetchCompleted,
    fetchTotal = fetchTotal,
    fetchDone = fetchDone,
    expectedFrames = expectedFrames,
    frames = frames.values.toList(),
    expectedReelImages = expectedReelImages,
    reelImagesCompleted = reelImagesCompleted,
    reelDone = reelDone,
  )

  @Synchronized
  fun onFetchProgress(done: Int, total: Int) {
    fetchTotal = total.coerceAtLeast(1)
    fetchCompleted = done.coerceIn(0, fetchTotal)
    emit()
  }

  @Synchronized
  fun onFetchDone(
    expected: Int,
    expectedReelImages: Int = 0,
  ) {
    fetchDone = true
    fetchCompleted = fetchTotal
    expectedFrames = expected.coerceIn(0, SetupReadinessRules.FIRST_FRAME_COUNT)
    this.expectedReelImages = expectedReelImages.coerceIn(0, SetupReadinessRules.REEL_IMAGE_COUNT)
    if (this.expectedReelImages == 0) {
      reelImagesCompleted = 0
      reelDone = true
    }
    emit()
  }

  @Synchronized
  fun onReelProgress(done: Int, total: Int) {
    expectedReelImages = total.coerceIn(0, SetupReadinessRules.REEL_IMAGE_COUNT)
    reelImagesCompleted = done.coerceIn(0, expectedReelImages)
    if (expectedReelImages == 0) {
      reelDone = true
    }
    emit()
  }

  @Synchronized
  fun onReelDone() {
    reelImagesCompleted = expectedReelImages
    reelDone = true
    emit()
  }

  @Synchronized
  fun onFrame(status: SetupReadinessRules.FrameStatus) {
    frames = frames + (status.itemId to status)
    emit()
  }

  /** Watchdog tick: flips [SetupPrepState.stalled] after 20 s without progress. */
  @Synchronized
  fun checkStall() {
    val verdict = SetupReadinessRules.verdict(snapshot(), lastProgressAtMs, clock())
    if (verdict == SetupReadinessRules.Verdict.STALLED && !stalled) {
      stalled = true
      emit()
    }
  }

  private fun emit() {
    val snap = snapshot()
    val now = clock()
    lastProgressAtMs = SetupReadinessRules.progressStamp(lastCompleted, lastProgressAtMs, snap.completed, now)
    lastCompleted = snap.completed
    val remapped = SetupReadinessRules.remapProgress(baseFill, snap.weightedFraction)
    if (remapped > maxFill) {
      maxFill = remapped
    }
    val publishedFraction = if (snap.ready) 1f else maxFill.coerceIn(0f, 1f)
    if (snap.ready) {
      maxFill = 1f
    }
    publish(
      SetupPrepState(
        started = true,
        completed = snap.completed,
        total = snap.total,
        fraction = publishedFraction,
        ready = snap.ready,
        stalled = stalled && !snap.ready,
      ),
    )
  }
}

/**
 * Serves the live catalog via a single disk cache (`live_catalog.json`) and
 * coordinates daily WorkManager / startup synchronization.
 */
class LiveCatalogRepository(
  private val context: Context,
  httpClient: HttpClient,
  private val providerMapRepository: ProviderMapRepository,
  private val framePreferences: FramePreferences,
  private val backdropManager: BackdropManager,
  private val clearLogoManager: ClearLogoManager,
  private val drawerArtManager: DrawerArtManager = DrawerArtManager(context),
  private val traktClient: TraktClient = TraktClient(httpClient),
  val introReelStore: IntroReelStore = IntroReelStore(
    filesDir = context.filesDir,
    cacheDir = context.cacheDir,
  ),
  private val regionSnapshotRepository: RegionSnapshotRepository = RegionSnapshotRepository(context),
  private val isMemoryPressure: () -> Boolean = { false },
  private val onPrepPassStarted: () -> Unit = {},
  private val onPrepPassFinished: (Long) -> Unit = {},
  private val onTmdbDailyReport: (Map<String, Int>) -> Unit = {},
) {
  private val json = Json {
    ignoreUnknownKeys = true
    prettyPrint = false
  }
  private val catalogFile = File(context.filesDir, LiveDataRules.FILE_LIVE_CATALOG)
  private val historyStore = CatalogHistoryStore(context.filesDir)
  private val freshnessTracker = TvFreshnessTracker(context.filesDir)
  private val tvReader = TvProviderReader(context, providerMapRepository, freshnessTracker)
  private val tmdbClient = TmdbClient(
    httpClient = httpClient,
    filesDir = context.filesDir,
    onDailyReport = onTmdbDailyReport,
  )
  private val traktCacheStore = TraktCacheStore(context.filesDir, traktClient)
  private val builder: LiveCatalogBuilder by lazy {
    LiveCatalogBuilder(
      providerMapRepository = providerMapRepository,
      tmdbClient = tmdbClient,
      clearLogoManager = clearLogoManager,
      historyStore = historyStore,
      genreTable = GenreTable.fromContext(context),
      regionSnapshotRepository = regionSnapshotRepository,
    )
  }

  private val syncMutex = Mutex()
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

  init {
    scope.launch { tmdbClient.flushDailyRequestReport() }
  }

  private val _catalogFlow = MutableStateFlow(LiveCatalog(tmdbEnabled = tmdbClient.isConfigured))
  val catalogFlow: StateFlow<LiveCatalog> = _catalogFlow.asStateFlow()
  private val catalogRevision = AtomicLong(0L)
  private val catalogPublishLock = Any()
  private val catalogDiskLock = Any()

  val prepQueue: PrepQueue = PrepQueue(
    isMemoryPressure = isMemoryPressure,
    onPassStarted = onPrepPassStarted,
    onPassFinished = onPrepPassFinished,
    ops = object : PrepQueueOps {
      override suspend fun isDetailOnDisk(item: MediaItem): Boolean {
        val mt = item.mediaType ?: return true
        val id = item.tmdbId ?: return true
        val choices = framePreferences.stateFlow.first()
          .resolvedLanguageChoices(tmdbClient.systemLocale().toLanguageTag())
        return builder.hasItemDetailOnDisk(
          mediaType = mt,
          tmdbId = id,
          choices = choices,
          nowMs = System.currentTimeMillis(),
        )
      }

      override suspend fun prepareDetailOnDisk(
        item: MediaItem,
        downloadSemaphore: Semaphore,
      ): Boolean = prepareDetailAndEnrich(item, downloadSemaphore).first

      override suspend fun prepareDetailAndEnrich(
        item: MediaItem,
        downloadSemaphore: Semaphore,
      ): Pair<Boolean, MediaItem?> {
        val mt = item.mediaType ?: return false to null
        val id = item.tmdbId ?: return false to null
        val prefs = framePreferences.stateFlow.first()
        val choices = prefs.resolvedLanguageChoices(tmdbClient.systemLocale().toLanguageTag())
        val current = _catalogFlow.value
        val region = current.region.ifBlank { tmdbClient.systemRegion() }
        val (fetched, enriched) = builder.ensureAndEnrichChannelItem(
          item = item,
          installedPackages = queryInstalledTvPackages(),
          dockOrder = current.apps.map { it.id },
          regionPriorities = current.regionProviderPriorities,
          choices = choices,
          region = region,
          nowMs = System.currentTimeMillis(),
          semaphore = downloadSemaphore,
        )
        return fetched to enriched
      }

      override fun publishEnrichedItems(items: List<MediaItem>) {
        publishEnrichedIntoCatalog(items)
      }

      override suspend fun hasPendingLogo(item: MediaItem): Boolean {
        val choices = framePreferences.stateFlow.first()
          .resolvedLanguageChoices(tmdbClient.systemLocale().toLanguageTag())
        val candidates = builder.cachedLogoCandidates(item, choices, System.currentTimeMillis())
        return item.needsLogoRetry(candidates) { clearLogoManager.isRejected(it) }
      }

      override fun isBackdropOnDisk(path: String): Boolean =
        backdropManager.isPreparedOnDisk(path, includeGray = true)

      override fun isBackdropOnDisk(path: String, includeGray: Boolean): Boolean =
        backdropManager.isPreparedOnDisk(path, includeGray = includeGray)

      override suspend fun prepareBackdropOnDisk(
        path: String,
        withDownloadPermit: suspend (suspend () -> ByteArray?) -> ByteArray?,
        withDecodePermit: suspend (suspend () -> Boolean) -> Boolean,
      ): PrepOutcome = prepareBackdropOnDisk(path, includeGray = true, withDownloadPermit, withDecodePermit)

      override suspend fun prepareBackdropOnDisk(
        path: String,
        includeGray: Boolean,
        withDownloadPermit: suspend (suspend () -> ByteArray?) -> ByteArray?,
        withDecodePermit: suspend (suspend () -> Boolean) -> Boolean,
      ): PrepOutcome {
        val res = backdropManager.prepareOnDisk(path, withDownloadPermit, withDecodePermit, includeGray = includeGray)
        return PrepOutcome(prepared = res.prepared, usedNetwork = res.usedNetwork)
      }

      override fun isOwnImageOnDisk(url: String, centerCropAspectRatio: Float?): Boolean =
        backdropManager.isOwnImagePreparedOnDisk(url, centerCropAspectRatio, includeGray = true)

      override fun isOwnImageOnDisk(url: String, centerCropAspectRatio: Float?, includeGray: Boolean): Boolean =
        backdropManager.isOwnImagePreparedOnDisk(url, centerCropAspectRatio, includeGray = includeGray)

      override suspend fun prepareOwnImageOnDisk(
        url: String,
        centerCropAspectRatio: Float?,
        withDownloadPermit: suspend (suspend () -> ByteArray?) -> ByteArray?,
        withDecodePermit: suspend (suspend () -> Boolean) -> Boolean,
      ): PrepOutcome = prepareOwnImageOnDisk(
        url = url,
        centerCropAspectRatio = centerCropAspectRatio,
        includeGray = true,
        withDownloadPermit = withDownloadPermit,
        withDecodePermit = withDecodePermit,
      )

      override suspend fun prepareOwnImageOnDisk(
        url: String,
        centerCropAspectRatio: Float?,
        includeGray: Boolean,
        withDownloadPermit: suspend (suspend () -> ByteArray?) -> ByteArray?,
        withDecodePermit: suspend (suspend () -> Boolean) -> Boolean,
      ): PrepOutcome {
        val res = backdropManager.prepareOwnImageOnDisk(
          url = url,
          centerCropAspectRatio = centerCropAspectRatio,
          withDownloadPermit = withDownloadPermit,
          withDecodePermit = withDecodePermit,
          includeGray = includeGray,
        )
        return PrepOutcome(prepared = res.prepared, usedNetwork = res.usedNetwork)
      }

      override fun isLogoOnDisk(logoPath: String): Boolean =
        clearLogoManager.isPreparedOnDisk(logoPath)

      override suspend fun prepareLogoOnDisk(
        logoPath: String,
        withDownloadPermit: suspend (suspend () -> ByteArray?) -> ByteArray?,
        withDecodePermit: suspend (suspend () -> Boolean) -> Boolean,
      ): PrepOutcome {
        val res = clearLogoManager.prepareOnDisk(logoPath, withDownloadPermit, withDecodePermit)
        return PrepOutcome(prepared = res.prepared, usedNetwork = res.usedNetwork)
      }

      override fun isDrawerArtPrepared(packageName: String): Boolean =
        drawerArtManager.isPrepared(packageName)

      override fun ensureDrawerCapacity(count: Int) {
        drawerArtManager.ensureCapacityForCount(count)
      }

      override fun prepareDrawerArt(packageName: String, assetFallbackPath: String?): Boolean =
        drawerArtManager.prepareForQueue(packageName, assetFallbackPath)
    },
  )

  private val diskLoadJob: Job = scope.launch {
    deleteLegacyPlatformApiCaches()
    val loaded = readCatalogFromDisk()
    if (loaded.items.isNotEmpty() || loaded.apps.isNotEmpty() || loaded.generatedAtEpochMs > 0L) {
      publishCatalog(persistToDisk = false) { current ->
        if (current.revision == 0L) loaded else current
      }
    }
  }

  /**
   * §11.10 Replaces still-lightweight catalog entries by their enriched versions as ONE new revision
   * (ids and order unchanged, so [CatalogStageSync] merges it without moving the frame on screen) and persists it.
   */
  internal fun publishEnrichedIntoCatalog(items: List<MediaItem>) {
    if (items.isEmpty()) return
    val byId = items.associateBy { it.id }
    val stamped = synchronized(catalogPublishLock) {
      val latest = _catalogFlow.value
      var changed = false
      val nextItems = latest.items.map { cur ->
        val enriched = byId[cur.id]
        if (enriched != null && enriched != cur &&
          (cur.isLightweightChannelEntry() || (cur.logoPath.isNullOrBlank() && !enriched.logoPath.isNullOrBlank()))
        ) {
          changed = true
          enriched
        } else {
          cur
        }
      }
      if (!changed) return
      val next = latest.copy(items = nextItems, revision = catalogRevision.incrementAndGet())
      _catalogFlow.value = next
      next
    }
    writeCatalogToDisk(stamped)
    prepQueue.onCatalogEnriched(stamped)
  }

  /** §11.10 On launch, lightweight entries whose details are already cached come out enriched at once. */
  private val launchEnrichJob: Job = scope.launch {
    diskLoadJob.join()
    runCatching { enrichCachedItems() }
  }

  private suspend fun enrichCachedItems() {
    val current = _catalogFlow.value
    val targets = current.items.filter { it.isLightweightChannelEntry() }
    if (targets.isEmpty()) return
    val prefs = framePreferences.stateFlow.first()
    val choices = prefs.resolvedLanguageChoices(tmdbClient.systemLocale().toLanguageTag())
    val region = current.region.ifBlank { tmdbClient.systemRegion() }
    val semaphore = Semaphore(2)
    val installed = queryInstalledTvPackages()
    val enriched = targets.mapNotNull { item ->
      builder.ensureAndEnrichChannelItem(
        item = item,
        installedPackages = installed,
        dockOrder = current.apps.map { it.id },
        regionPriorities = current.regionProviderPriorities,
        choices = choices,
        region = region,
        nowMs = System.currentTimeMillis(),
        semaphore = semaphore,
        cachedDetailOnly = true,
      ).second
    }
    publishEnrichedIntoCatalog(enriched)
  }

  /** Waits for the initial disk cache read without triggering any network request. */
  suspend fun awaitCachedCatalog(): LiveCatalog {
    diskLoadJob.join()
    return _catalogFlow.value
  }

  private fun deleteLegacyPlatformApiCaches() {
    runCatching {
      val legacyFile = File(context.filesDir, "youtube_trending_cache.json")
      if (legacyFile.exists()) legacyFile.delete()
    }
  }

  private fun publishCatalog(catalog: LiveCatalog, persistToDisk: Boolean): LiveCatalog =
    publishCatalog(persistToDisk) { catalog }

  private fun publishCatalog(
    persistToDisk: Boolean,
    transform: (LiveCatalog) -> LiveCatalog,
  ): LiveCatalog {
    val stamped = synchronized(catalogPublishLock) {
      val next = transform(_catalogFlow.value).copy(revision = catalogRevision.incrementAndGet())
      _catalogFlow.value = next
      next
    }
    if (persistToDisk) {
      writeCatalogToDisk(stamped)
    }
    prepQueue.onCatalogUpdated(stamped)
    return stamped
  }

  private val _isSyncing = MutableStateFlow(false)
  val isSyncing: StateFlow<Boolean> = _isSyncing.asStateFlow()

  private val _setupPrepState = MutableStateFlow(SetupPrepState())
  val setupPrepState: StateFlow<SetupPrepState> = _setupPrepState.asStateFlow()
  private val setupPrepProgress = SetupPrepProgress(clock = System::currentTimeMillis) { _setupPrepState.value = it }

  private var setupPrepJob: Job? = null
  private var backgroundSyncJob: Job? = null
  private var postPublishReelJob: Job? = null
  @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
  private val lowPriorityReelDispatcher = Dispatchers.IO.limitedParallelism(2)
  @Volatile private var activeSetupSession: LiveCatalogBuilder.StagedCatalogSession? = null
  @Volatile private var activeSetupPlatformIds: List<String>? = null
  @Volatile private var activeSetupLanguageChoices: SetupLanguageChoices? = null
  private var loggedThisProcess = false

  fun systemRegionCode(): String = tmdbClient.systemRegion()

  fun systemLanguageTag(): String = tmdbClient.systemLocale().toLanguageTag()

  fun immediateRegionPriorities(region: String = systemRegionCode()): Map<Int, Int> {
    if (regionSnapshotRepository.isBundledRegion(region)) {
      return regionSnapshotRepository.prioritiesForRegion(region)
    }
    val current = _catalogFlow.value
    return if (current.region.equals(region, ignoreCase = true)) {
      current.regionProviderPriorities
    } else {
      emptyMap()
    }
  }

  fun globalPlatformIds(): Set<String> =
    regionSnapshotRepository.globalPlatformIds(providerMapRepository.entries)

  fun onDebugRegionChanged() {
    if (!BuildConfig.DEBUG) return
    val newRegion = tmdbClient.systemRegion()
    val immediate = immediateRegionPriorities(newRegion)
    publishCatalog(persistToDisk = false) { cur ->
      cur.copy(
        region = newRegion,
        regionProviderPriorities = immediate,
      )
    }
    if (tmdbClient.isConfigured) {
      scope.launch {
        if (regionSnapshotRepository.isBundledRegion(newRegion)) {
          refreshRegionSnapshotWeeklyIfDue(newRegion)
        } else {
          val fetched = runCatching { fetchLiveRegionPriorities(newRegion) }.getOrDefault(emptyMap())
          if (fetched.isNotEmpty() && tmdbClient.systemRegion().equals(newRegion, ignoreCase = true)) {
            publishCatalog(persistToDisk = false) { cur ->
              cur.copy(region = newRegion, regionProviderPriorities = fetched)
            }
          }
        }
      }
    }
  }

  suspend fun fetchSetupPreviewMovie(tmdbId: Int = 986280): TmdbDetailResponse? {
    if (!tmdbClient.isConfigured) return null
    return tmdbClient.fetchDetails(
      mediaType = "movie",
      tmdbId = tmdbId,
      language = "en-US",
      logoLanguage = "original",
      originalLanguage = "fi",
    )
  }

  private fun hasTvListingsPermission(): Boolean {
    return ContextCompat.checkSelfPermission(
      context,
      "android.permission.READ_TV_LISTINGS",
    ) == PackageManager.PERMISSION_GRANTED
  }

  fun isSetupPipelineActive(): Boolean =
    setupPrepJob?.isActive == true || backgroundSyncJob?.isActive == true

  fun resetSetupPrep() {
    setupPrepJob?.cancel()
    setupPrepJob = null
    backgroundSyncJob?.cancel()
    backgroundSyncJob = null
    postPublishReelJob?.cancel()
    postPublishReelJob = null
    activeSetupSession = null
    activeSetupPlatformIds = null
    activeSetupLanguageChoices = null
    setupPrepProgress.reset()
  }

  fun prepareForSetup(
    selectedPlatformIds: List<String>,
    languageChoices: SetupLanguageChoices,
  ) {
    val cleanIds = selectedPlatformIds.map { it.trim() }.filter { it.isNotBlank() }.distinct()
    if (cleanIds.isEmpty()) return

    val existingSession = activeSetupSession
    val isLanguageOnlyChange = existingSession != null && activeSetupPlatformIds == cleanIds
    val prevChoices = activeSetupLanguageChoices
    val titleChanged = isLanguageOnlyChange && (prevChoices == null || !prevChoices.titleLanguage.equals(languageChoices.titleLanguage, ignoreCase = true))
    val summaryChanged = isLanguageOnlyChange && (prevChoices == null || !prevChoices.summaryLanguage.equals(languageChoices.summaryLanguage, ignoreCase = true))
    val logoChanged = isLanguageOnlyChange && (prevChoices == null || !prevChoices.logoLanguage.equals(languageChoices.logoLanguage, ignoreCase = true))
    val onlyUiLanguageChanged = isLanguageOnlyChange && !titleChanged && !summaryChanged && !logoChanged

    postPublishReelJob?.cancel()
    setupPrepJob?.cancel()
    if (!onlyUiLanguageChanged) {
      backgroundSyncJob?.cancel()
    }

    val progress = setupPrepProgress
    if (!onlyUiLanguageChanged) {
      progress.beginOrRestartWork(totalFetchSteps = (cleanIds.size + 1).coerceAtLeast(1))
    }
    setupPrepJob = scope.launch {
      val watchdog = launch {
        while (true) {
          delay(500L)
          progress.checkStall()
        }
      }
      try {
        syncMutex.withLock {
          _isSyncing.value = true
          try {
            val session = if (isLanguageOnlyChange && existingSession != null) {
              if (onlyUiLanguageChanged) {
                // Only Interface language changed: update choices & signature without TMDB calls or restarting setup_bg.
                existingSession.choices = languageChoices
                existingSession.language = tmdbClient.bcp47ForTmdb(languageChoices.uiLanguage)
                existingSession.catalogSignature = LiveCatalogBuilder.catalogSignature(
                  languageChoices,
                  existingSession.hasTvListingsPermission,
                )
              } else {
                // §11.9 Scenario A: Languages change re-fetches ONLY language-dependent fields of Now 1–3
                progress.onFetchProgress(1, 1)
                tmdbClient.withSyncLogging("setup_lang_change") {
                  builder.refetchLanguageFieldsForSpecs(
                    session = existingSession,
                    specs = existingSession.nowHeadSpecs,
                    newChoices = languageChoices,
                    titleChanged = titleChanged,
                    summaryChanged = summaryChanged,
                    logoChanged = logoChanged,
                  )
                }
              }
              activeSetupLanguageChoices = languageChoices
              val bgAlreadyActiveOrDone = onlyUiLanguageChanged &&
                (backgroundSyncJob?.isActive == true || existingSession.backgroundPlanCompleted)
              val headOutput = builder.materializeStagedOutput(
                session = existingSession,
                nowSpecsLimit = if (onlyUiLanguageChanged && existingSession.backgroundPlanCompleted) {
                  existingSession.nowSelectedSpecs.size
                } else {
                  SetupReadinessRules.FIRST_FRAME_COUNT
                },
                channelItemLimitPerApp = if (onlyUiLanguageChanged && existingSession.backgroundPlanCompleted) {
                  LiveDataRules.CHANNEL_TARGET_COUNT
                } else {
                  0
                },
                recordSeenHistory = false,
              )
              val built = headOutput.catalog
              if (built.items.isNotEmpty() || _catalogFlow.value.items.isEmpty()) {
                publishCatalog(built, persistToDisk = true)
              }
              if (!onlyUiLanguageChanged) {
                prepareReadyFramesAndIntroReel(existingSession, languageChoices, progress)
              }
              if (!bgAlreadyActiveOrDone) {
                launchSetupBackgroundWork(
                  session = existingSession,
                  languageChoices = languageChoices,
                  refreshTailLanguages = titleChanged || summaryChanged || logoChanged,
                  prevChoices = prevChoices,
                )
              }
              existingSession
            } else {
              val now = System.currentTimeMillis()
              val prefs = framePreferences.stateFlow.first()
              val traktData = syncTraktDataIfConnected(prefs, now, force = true).userData
              val installedPackages = withContext(Dispatchers.IO) { queryInstalledTvPackages() }
              val dockContext = withContext(Dispatchers.IO) {
                resolveDockTvContext(prefs, installedPackages, selectedPlatformIds = cleanIds)
              }
              val tvData = withContext(Dispatchers.IO) {
                tvReader.read(
                  nowMs = now,
                  dockPackages = dockContext.dockPackages,
                  dockAppIdByPackage = dockContext.dockAppIdByPackage,
                )
              }
              val hasPermission = hasTvListingsPermission()
              val hiddenAppIds = prefs.appLocations
                .filterValues { it == AppLocation.HIDDEN }
                .keys
                .mapNotNullTo(mutableSetOf()) { pkg -> providerMapRepository.byPackage[pkg]?.id ?: pkg }

              activeSetupLanguageChoices = languageChoices
              val staged = tmdbClient.withSyncLogging("setup_ready") {
                val plan = builder.prepareListsAndPlan(
                  installedPackages = installedPackages,
                  preferredDockIds = cleanIds,
                  hiddenAppIds = hiddenAppIds,
                  tvData = tvData,
                  selectedPlatformIds = cleanIds,
                  languageChoices = languageChoices,
                  traktData = traktData,
                  hasTvListingsPermission = hasPermission,
                  nowMs = now,
                  extraDockEntries = dockContext.extraDockEntries,
                  regionPrioritiesOverride = _catalogFlow.value.regionProviderPriorities.takeIf { it.isNotEmpty() },
                  forSetupReady = true,
                  onProgress = { done, total -> progress.onFetchProgress(done, total) },
                )
                // §11.9: details of Now 1–3 = ready
                builder.resolveSpecsSlice(plan, plan.nowHeadSpecs)
                activeSetupSession = plan
                activeSetupPlatformIds = cleanIds

                val headOutput = builder.materializeStagedOutput(
                  session = plan,
                  nowSpecsLimit = SetupReadinessRules.FIRST_FRAME_COUNT,
                  channelItemLimitPerApp = 0,
                  recordSeenHistory = false,
                )
                val built = headOutput.catalog
                if (built.items.isNotEmpty() || _catalogFlow.value.items.isEmpty()) {
                  publishCatalog(built, persistToDisk = true)
                }
                prepareReadyFramesAndIntroReel(plan, languageChoices, progress)
                plan
              }
              // §11.9 Step 3 (background, low priority): Now 4–20, dock-preview heads, channels 2–10
              launchSetupBackgroundWork(
                session = staged,
                languageChoices = languageChoices,
                refreshTailLanguages = false,
                prevChoices = null,
              )
              staged
            }
            @Suppress("UNUSED_VARIABLE")
            val completedSession = session
          } finally {
            _isSyncing.value = false
          }
        }
      } catch (ce: CancellationException) {
        throw ce
      } catch (t: Throwable) {
        if (BuildConfig.DEBUG) {
          Log.w(LiveDataRules.LOG_TAG_LIVE, "Setup prep failed: ${t::class.simpleName}")
        }
        // Prep failed outright (offline): continue with what exists, never hold forever.
        val finalTotal = _setupPrepState.value.total.coerceAtLeast(1)
        _setupPrepState.value = SetupPrepState(
          started = true,
          completed = finalTotal,
          total = finalTotal,
          ready = true,
        )
      } finally {
        watchdog.cancel()
      }
    }
  }

  /**
   * Updates the active setup session when `READ_TV_LISTINGS` is granted on Step 5 without
   * re-fetching discover lists or triggering a separate `sync_forced` after Finish.
   */
  fun onSetupTvPermissionGranted() {
    val session = activeSetupSession ?: return
    val choices = activeSetupLanguageChoices ?: session.choices
    setupPrepJob?.cancel()
    backgroundSyncJob?.cancel()
    setupPrepProgress.beginOrRestartWork(totalFetchSteps = 1)
    setupPrepJob = scope.launch {
      val watchdog = launch {
        while (true) {
          delay(500L)
          setupPrepProgress.checkStall()
        }
      }
      try {
        syncMutex.withLock {
          val now = System.currentTimeMillis()
          val prefs = framePreferences.stateFlow.first()
          val dockContext = withContext(Dispatchers.IO) {
            resolveDockTvContext(prefs, session.installedPackages, selectedPlatformIds = activeSetupPlatformIds)
          }
          val tvData = withContext(Dispatchers.IO) {
            tvReader.read(
              nowMs = now,
              dockPackages = dockContext.dockPackages,
              dockAppIdByPackage = dockContext.dockAppIdByPackage,
            )
          }
          tmdbClient.withSyncLogging("setup_perm_grant") {
            val headChanged = builder.applyTvPermissionGranted(session, tvData)
            if (headChanged) {
              builder.resolveSpecsSlice(session, session.nowHeadSpecs)
            }
            setupPrepProgress.onFetchProgress(1, 1)
            val snap = builder.materializeStagedOutput(
              session = session,
              nowSpecsLimit = if (session.backgroundPlanCompleted) session.nowSelectedSpecs.size else SetupReadinessRules.FIRST_FRAME_COUNT,
              channelItemLimitPerApp = if (session.backgroundPlanCompleted) LiveDataRules.CHANNEL_TARGET_COUNT else 0,
              recordSeenHistory = false,
            )
            if (snap.catalog.items.isNotEmpty() || _catalogFlow.value.items.isEmpty()) {
              publishCatalog(snap.catalog, persistToDisk = true)
            }
            prepareReadyFramesAndIntroReel(session, choices, setupPrepProgress)
          }
          if (!session.backgroundPlanCompleted) {
            launchSetupBackgroundWork(
              session = session,
              languageChoices = choices,
              refreshTailLanguages = false,
              prevChoices = null,
            )
          }
        }
      } finally {
        watchdog.cancel()
      }
    }
  }

  /**
   * Updates the active setup session when Trakt connects on Step 4 without re-fetching discover lists.
   */
  fun onSetupTraktConnected() {
    val session = activeSetupSession
    val ids = activeSetupPlatformIds
    val choices = activeSetupLanguageChoices
    if (session == null || ids == null || choices == null) {
      if (ids != null && choices != null) prepareForSetup(ids, choices)
      return
    }
    setupPrepJob?.cancel()
    backgroundSyncJob?.cancel()
    setupPrepProgress.beginOrRestartWork(totalFetchSteps = 1)
    setupPrepJob = scope.launch {
      val watchdog = launch {
        while (true) {
          delay(500L)
          setupPrepProgress.checkStall()
        }
      }
      try {
        syncMutex.withLock {
          val now = System.currentTimeMillis()
          val prefs = framePreferences.stateFlow.first()
          val traktData = syncTraktDataIfConnected(prefs, now, force = true).userData
          tmdbClient.withSyncLogging("setup_trakt_connect") {
            val headChanged = builder.applyTraktConnected(session, traktData)
            if (headChanged) {
              builder.resolveSpecsSlice(session, session.nowHeadSpecs)
            }
            setupPrepProgress.onFetchProgress(1, 1)
            val snap = builder.materializeStagedOutput(
              session = session,
              nowSpecsLimit = SetupReadinessRules.FIRST_FRAME_COUNT,
              channelItemLimitPerApp = 0,
              recordSeenHistory = false,
            )
            if (snap.catalog.items.isNotEmpty() || _catalogFlow.value.items.isEmpty()) {
              publishCatalog(snap.catalog, persistToDisk = true)
            }
            prepareReadyFramesAndIntroReel(session, choices, setupPrepProgress)
          }
          launchSetupBackgroundWork(
            session = session,
            languageChoices = choices,
            refreshTailLanguages = false,
            prevChoices = null,
          )
        }
      } finally {
        watchdog.cancel()
      }
    }
  }

  /**
   * Prepares Now 1–3 details/assets AND the ≤ 12 intro reel images (§8.12 / §8.12.1) as part of
   * setup readiness before "ready" is reported.
   */
  private suspend fun prepareReadyFramesAndIntroReel(
    session: LiveCatalogBuilder.StagedCatalogSession,
    choices: SetupLanguageChoices,
    progress: SetupPrepProgress,
  ) = coroutineScope {
    val preloadedImages = buildMap {
      synchronized(session.newDetails) {
        session.nowHeadSpecs.forEach { spec ->
          val key = spec.tmdbKey ?: return@forEach
          val imgs = session.detailCache[key]?.images ?: return@forEach
          val itemId = "${spec.mediaType ?: "movie"}_${spec.tmdbId}"
          put(itemId, imgs)
        }
      }
    }
    val live = _catalogFlow.value
    val expectedFrames = live.homeItemIds
      .take(SetupReadinessRules.FIRST_FRAME_COUNT)
      .count { id -> live.items.any { it.id == id } }
    val reelCandidates = builder.selectSetupReelCandidates(
      session = session,
      limit = SetupReadinessRules.REEL_IMAGE_COUNT * 2,
    )
    val expectedReel = minOf(SetupReadinessRules.REEL_IMAGE_COUNT, reelCandidates.size)
    progress.onFetchDone(expected = expectedFrames, expectedReelImages = expectedReel)

    val framesJob = async {
      if (live.items.isNotEmpty()) {
        verifyFirstFrames(live, choices, progress, preloadedImagesByItemId = preloadedImages)
      }
    }
    val reelJob = async {
      prepareSetupReelImages(session, reelCandidates, expectedReel, progress)
    }
    framesJob.await()
    reelJob.await()
  }

  private suspend fun prepareSetupReelImages(
    session: LiveCatalogBuilder.StagedCatalogSession,
    candidates: List<SetupReelCandidate>,
    targetCount: Int,
    progress: SetupPrepProgress,
  ) = coroutineScope {
    if (targetCount <= 0 || candidates.isEmpty()) {
      progress.onReelDone()
      return@coroutineScope
    }

    val resolved = builder.resolveSetupReelCandidatesWithBackdrops(
      session = session,
      candidates = candidates,
      targetCount = targetCount,
      maxImageCalls = SetupReadinessRules.REEL_IMAGE_COUNT,
    )
    if (resolved.isEmpty()) {
      progress.onReelDone()
      return@coroutineScope
    }

    val inputs = resolved.map { (cand, backdropPath) ->
      async { builder.buildIntroReelInput(session, cand, backdropPath) }
    }.awaitAll()

    val total = inputs.size
    introReelStore.buildPackage(
      inputs = inputs,
      fetchSourceBytes = { backdropPath ->
        backdropManager.loadOrFetchBackdropBytes(backdropPath)
      },
      onCutProgress = { done, _ ->
        progress.onReelProgress(done, total)
      },
    )
    progress.onReelDone()
  }

  private fun launchSetupBackgroundWork(
    session: LiveCatalogBuilder.StagedCatalogSession,
    languageChoices: SetupLanguageChoices,
    refreshTailLanguages: Boolean,
    prevChoices: SetupLanguageChoices?,
  ) {
    backgroundSyncJob?.cancel()
    backgroundSyncJob = scope.launch(Dispatchers.IO) {
      val titleChanged = refreshTailLanguages && (prevChoices == null || !prevChoices.titleLanguage.equals(languageChoices.titleLanguage, ignoreCase = true))
      val summaryChanged = refreshTailLanguages && (prevChoices == null || !prevChoices.summaryLanguage.equals(languageChoices.summaryLanguage, ignoreCase = true))
      val logoChanged = refreshTailLanguages && (prevChoices == null || !prevChoices.logoLanguage.equals(languageChoices.logoLanguage, ignoreCase = true))

      tmdbClient.withSyncLogging("setup_bg") {
        // 0. Complete Popular / season confirmation / Now 4–20 / channel planning (with Now 1–3 pinned)
        builder.completeBackgroundPlan(session)

        // 1. Intro reel images (Now 4–12 backdrops)
        val introTail = session.nowIntroTailSpecs
        if (introTail.isNotEmpty()) {
          builder.resolveSpecsSlice(session, introTail)
          if (titleChanged || summaryChanged || logoChanged) {
            builder.refetchLanguageFieldsForSpecs(session, introTail, languageChoices, titleChanged, summaryChanged, logoChanged)
          }
          val introSnap = builder.materializeStagedOutput(
            session = session,
            nowSpecsLimit = 12,
            channelItemLimitPerApp = 0,
            recordSeenHistory = false,
          )
          if (introSnap.catalog.items.isNotEmpty()) {
            publishCatalog(introSnap.catalog, persistToDisk = false)
          }
        }

        // 2. Details of Now 13–20 in screen order
        val nowRest = session.nowRestSpecs
        if (nowRest.isNotEmpty()) {
          builder.resolveSpecsSlice(session, nowRest)
          if (titleChanged || summaryChanged || logoChanged) {
            builder.refetchLanguageFieldsForSpecs(session, nowRest, languageChoices, titleChanged, summaryChanged, logoChanged)
          }
        }
        val nowFull = builder.materializeStagedOutput(
          session = session,
          nowSpecsLimit = session.nowSelectedSpecs.size,
          channelItemLimitPerApp = 0,
          recordSeenHistory = true,
        )
        if (nowFull.catalog.items.isNotEmpty()) {
          publishCatalog(nowFull.catalog, persistToDisk = true)
        }

        // 3. Each dock app's first channel item (dock preview)
        val chHeads = session.channelHeadSpecs
        if (chHeads.isNotEmpty()) {
          builder.resolveSpecsSlice(session, chHeads, needEnglishFallbackForNonLatinOrig = false)
          if (titleChanged || summaryChanged || logoChanged) {
            builder.refetchLanguageFieldsForSpecs(session, chHeads, languageChoices, titleChanged, summaryChanged, logoChanged)
          }
          val headsSnap = builder.materializeStagedOutput(
            session = session,
            nowSpecsLimit = session.nowSelectedSpecs.size,
            channelItemLimitPerApp = 1,
            recordSeenHistory = false,
          )
          if (headsSnap.catalog.items.isNotEmpty()) {
            publishCatalog(headsSnap.catalog, persistToDisk = false)
          }
        }

        // 4. Channels 2–10
        val chTail = session.channelTailSpecs
        if (chTail.isNotEmpty()) {
          builder.resolveSpecsSlice(session, chTail, needEnglishFallbackForNonLatinOrig = false)
          if (titleChanged || summaryChanged || logoChanged) {
            builder.refetchLanguageFieldsForSpecs(session, chTail, languageChoices, titleChanged, summaryChanged, logoChanged)
          }
        }
        val fullOutput = builder.materializeStagedOutput(
          session = session,
          nowSpecsLimit = session.nowSelectedSpecs.size,
          channelItemLimitPerApp = LiveDataRules.CHANNEL_TARGET_COUNT,
          recordSeenHistory = false,
        )
        if (fullOutput.catalog.items.isNotEmpty() || _catalogFlow.value.items.isEmpty()) {
          publishCatalog(fullOutput.catalog, persistToDisk = true)
          logSummaryOnce(fullOutput, forceLog = true)
          schedulePostPublishIntroReelFromSession(session)
        }
      }
    }
  }

  /**
   * §8.12 / §10.2 first frames: for each of Now's first three items make sure the textless backdrop
   * is decoded, the original logo passed the §9.1 plate check (or the text-title decision is made),
   * and the slate fields exist. Anything repaired (textless backdrop swap, a logo that only now
   * downloaded) is written back to the catalog, so the intro reel and the home screen use exactly
   * these prepared objects. Retries until ready; [SetupPrepProgress.checkStall] ends the wait.
   */
  private suspend fun verifyFirstFrames(
    built: LiveCatalog,
    choices: SetupLanguageChoices,
    progress: SetupPrepProgress,
    preloadedImagesByItemId: Map<String, app.frame.launcher.data.tmdb.TmdbImagesDto> = emptyMap(),
  ) = coroutineScope {
    val byId = built.items.associateBy { it.id }
    val heads = built.homeItemIds.take(SetupReadinessRules.FIRST_FRAME_COUNT).mapNotNull { byId[it] }
    val patched = heads.mapIndexed { index, item ->
      async {
        verifyFrame(
          item = item,
          first = index == 0,
          choices = choices,
          progress = progress,
          preloadedImages = preloadedImagesByItemId[item.id],
        )
      }
    }.awaitAll().associateBy { it.id }
    val changed = patched.filter { (id, item) -> item != byId[id] }
    if (changed.isNotEmpty()) {
      publishCatalog(persistToDisk = true) { cur ->
        cur.copy(items = cur.items.map { changed[it.id] ?: it })
      }
    }
  }

  private suspend fun verifyFrame(
    item: MediaItem,
    first: Boolean,
    choices: SetupLanguageChoices,
    progress: SetupPrepProgress,
    preloadedImages: app.frame.launcher.data.tmdb.TmdbImagesDto? = null,
  ): MediaItem {
    var current = item
    var images: app.frame.launcher.data.tmdb.TmdbImagesDto? = preloadedImages
    var backdropReady = false
    var logo = SetupReadinessRules.LogoDecision.PENDING
    val tmdbId = item.tmdbId
    val mediaType = item.mediaType
    val tmdbItem = item.tmdbMatched && tmdbId != null && mediaType != null && tmdbClient.isConfigured
    var attempt = 0
    while (true) {
      currentCoroutineContext().ensureActive()
      if (tmdbItem && images == null) {
        images = tmdbClient.fetchImages(
          mediaType,
          tmdbId,
          tmdbClient.buildIncludeImageLanguage(choices.logoLanguage, current.originalLanguage.ifBlank { null }),
        )
      }
      if (tmdbItem && images != null) {
        // include_image_language=null first (§11.1): a textless backdrop always wins over a text one.
        val textless = SetupReadinessRules.pickTextlessBackdrop(images.backdrops)
        if (textless != null && textless != current.backdropPath) current = current.copy(backdropPath = textless)
      }
      val imagesKnown = !tmdbItem || images != null

      if (!backdropReady && imagesKnown) {
        backdropReady = if (!item.tmdbMatched) {
          true // own-image items (§8.13 C) are decoded by their own loader when shown
        } else {
          current.backdropPath.isNotBlank() &&
            backdropManager.loadBackdrop(current.backdropPath, requireGrayscale = first) != null
        }
      }

      if (logo == SetupReadinessRules.LogoDecision.PENDING) {
        val currentPath = current.logoPath
        if (!currentPath.isNullOrBlank()) {
          if (clearLogoManager.isCleanOnly(currentPath)) {
            logo = SetupReadinessRules.LogoDecision.LOGO_READY
          } else if (clearLogoManager.isRejected(currentPath)) {
            current = current.copy(logoPath = null)
          }
        }
        if (current.logoPath.isNullOrBlank() && logo == SetupReadinessRules.LogoDecision.PENDING) {
          if (!tmdbItem) {
            logo = SetupReadinessRules.LogoDecision.TEXT_TITLE
          } else if (images != null) {
            val candidates = LiveCatalogBuilder.pickLogoCandidates(
              detail = TmdbDetailResponse(
                id = tmdbId,
                originalLanguage = current.originalLanguage.ifBlank { null },
                images = images,
              ),
              logoLanguage = choices.logoLanguage,
              uiLanguage = choices.uiLanguage,
            )
            if (candidates.isEmpty()) {
              logo = SetupReadinessRules.LogoDecision.TEXT_TITLE
            } else {
              val won = clearLogoManager.checkFirstClean(candidates)
              if (won != null) {
                current = current.copy(logoPath = won)
                logo = SetupReadinessRules.LogoDecision.LOGO_READY
              } else if (candidates.all { clearLogoManager.isRejected(it) }) {
                logo = SetupReadinessRules.LogoDecision.TEXT_TITLE
              }
            }
          }
        }
      }

      val status = SetupReadinessRules.FrameStatus(
        itemId = item.id,
        backdropReady = backdropReady,
        logo = logo,
        titleReady = current.title.isNotBlank(),
        slateReady = SetupReadinessRules.slateReady(current),
      )
      progress.onFrame(status)
      if (status.ready) return current
      delay(SetupReadinessRules.retryDelayMs(attempt++))
    }
  }

  fun syncIfEmptyOrStale() {
    scope.launch {
      diskLoadJob.join()
      if (isSetupPipelineActive()) return@launch
      val prefs = framePreferences.stateFlow.first()
      if (!prefs.onboarded) {
        // On first launch before setup starts, only fetch region provider priorities for Step 2.
        refreshRegionPrioritiesIfEmpty()
        return@launch
      }
      val current = _catalogFlow.value
      val now = System.currentTimeMillis()
      val choices = prefs.resolvedLanguageChoices(tmdbClient.systemLocale().toLanguageTag())
      val hasTvPerm = hasTvListingsPermission()
      val expectedSig = LiveCatalogBuilder.catalogSignature(choices, hasTvPerm)
      val permSuffix = "|perm=${if (hasTvPerm) 1 else 0}"
      val isFresh = current.items.isNotEmpty() &&
        current.generatedAtEpochMs > 0L &&
        (now - current.generatedAtEpochMs < LiveDataRules.SYNC_FRESHNESS_MAX_AGE_MS)
      val onlyLanguageChanged = isFresh &&
        current.languageSignature != expectedSig &&
        current.languageSignature.endsWith(permSuffix)
      val needsSync = !isFresh || (current.languageSignature != expectedSig && !onlyLanguageChanged)
      if (onlyLanguageChanged) {
        onLanguagesChanged(prevChoices = null, newChoices = choices)
      } else if (needsSync) {
        syncNow(force = current.languageSignature != expectedSig)
      } else if (traktClient.isConfigured && prefs.hasTraktSession && traktCacheStore.isDueForAppStartCheck(now)) {
        syncMutex.withLock {
          val freshNow = System.currentTimeMillis()
          val freshPrefs = framePreferences.stateFlow.first()
          val outcome = syncTraktDataIfConnected(freshPrefs, freshNow, force = false)
          if (outcome.changed) {
            syncNowLocked(
              force = true,
              traktDataOverride = outcome.userData,
            )
          } else if (!introReelStore.hasManifest() && current.items.isNotEmpty()) {
            schedulePostPublishIntroReelFromCatalog(current)
          }
        }
      } else if (!introReelStore.hasManifest() && current.items.isNotEmpty()) {
        schedulePostPublishIntroReelFromCatalog(current)
      }
    }
  }

  suspend fun fetchRegionPriorities(): Map<Int, Int> {
    val region = tmdbClient.systemRegion()
    if (regionSnapshotRepository.isBundledRegion(region)) {
      val snapshot = regionSnapshotRepository.prioritiesForRegion(region)
      scope.launch { refreshRegionSnapshotWeeklyIfDue(region) }
      return snapshot
    }
    return fetchLiveRegionPriorities(region)
  }

  suspend fun refreshRegionSnapshotWeeklyIfDue(region: String = systemRegionCode()) {
    if (!tmdbClient.isConfigured || !regionSnapshotRepository.isRefreshDue(region)) return
    val refreshed = runCatching { fetchLiveRegionPriorities(region) }.getOrDefault(emptyMap())
    if (refreshed.isNotEmpty()) {
      regionSnapshotRepository.recordRefreshedPriorities(region, refreshed)
      if (tmdbClient.systemRegion().equals(region, ignoreCase = true)) {
        publishCatalog(persistToDisk = false) { cur ->
          cur.copy(region = region, regionProviderPriorities = refreshed)
        }
      }
    }
  }

  private suspend fun fetchLiveRegionPriorities(region: String = tmdbClient.systemRegion()): Map<Int, Int> {
    if (!tmdbClient.isConfigured) return emptyMap()
    val language = tmdbClient.systemLanguageTag()
    return coroutineScope {
      val moviePrio = async { tmdbClient.fetchWatchProviders("movie", region, language) }
      val tvPrio = async { tmdbClient.fetchWatchProviders("tv", region, language) }
      val out = moviePrio.await().toMutableMap()
      tvPrio.await().forEach { (id, prio) ->
        val prev = out[id]
        if (prev == null || prio < prev) out[id] = prio
      }
      out
    }
  }

  private suspend fun refreshRegionPrioritiesIfEmpty() {
    diskLoadJob.join()
    val region = tmdbClient.systemRegion()
    val existing = _catalogFlow.value
    if (regionSnapshotRepository.isBundledRegion(region)) {
      val snapshot = regionSnapshotRepository.prioritiesForRegion(region)
      if (snapshot.isNotEmpty() &&
        (existing.regionProviderPriorities.isEmpty() || !existing.region.equals(region, ignoreCase = true))
      ) {
        publishCatalog(persistToDisk = false) { cur ->
          cur.copy(region = region, regionProviderPriorities = snapshot)
        }
      }
      refreshRegionSnapshotWeeklyIfDue(region)
      return
    }
    if (existing.regionProviderPriorities.isNotEmpty() || !tmdbClient.isConfigured) return
    val priorities = runCatching { fetchLiveRegionPriorities(region) }.getOrDefault(emptyMap())
    if (priorities.isNotEmpty()) {
      publishCatalog(persistToDisk = false) { cur ->
        cur.copy(
          region = region,
          regionProviderPriorities = priorities,
        )
      }
    }
  }

  fun installedPackagesSnapshot(): Set<String> = queryInstalledTvPackages()

  fun readTraktSnapshot(): TraktCacheSnapshot = traktCacheStore.readSnapshot()

  fun updateTraktSnapshot(transform: (TraktCacheSnapshot) -> TraktCacheSnapshot): TraktCacheSnapshot =
    traktCacheStore.updateSnapshot(transform)

  fun restoreTraktSnapshot(snapshot: TraktCacheSnapshot) {
    traktCacheStore.restoreSnapshot(snapshot)
  }

  fun clearTraktCache() {
    traktCacheStore.clear()
  }

  fun markTraktWatchlistCache(
    mediaType: String,
    tmdbId: Int,
    title: String?,
    watchlisted: Boolean,
    nowIso: String,
  ): TraktCacheSnapshot = traktCacheStore.setWatchlisted(mediaType, tmdbId, title, watchlisted, nowIso)

  fun markTraktMovieWatchedCache(
    tmdbId: Int,
    title: String?,
    nowIso: String,
  ): TraktCacheSnapshot = traktCacheStore.setMovieWatched(tmdbId, title, nowIso)

  fun markTraktShowWholeWatchedCache(
    tmdbId: Int,
    title: String?,
    nowIso: String,
  ): TraktCacheSnapshot = traktCacheStore.setShowWholeWatched(tmdbId, title, nowIso)

  fun markTraktEpisodeWatchedCache(
    tmdbId: Int,
    nextSeason: Int,
    nextEpisode: Int,
    nowIso: String,
  ): TraktCacheSnapshot = traktCacheStore.setEpisodeWatched(tmdbId, nextSeason, nextEpisode, nowIso)

  fun applyLocalCatalogMutation(transform: (LiveCatalog) -> LiveCatalog) {
    val stamped = publishCatalog(persistToDisk = true, transform = transform)
    if (!isSetupPipelineActive()) {
      schedulePostPublishIntroReelFromCatalog(stamped)
    }
  }

  suspend fun executeTraktWrite(
    block: suspend (accessToken: String) -> TraktWriteResult,
  ): Boolean = withContext(Dispatchers.IO) {
    if (!traktClient.isConfigured) return@withContext false
    val prefs = framePreferences.stateFlow.first()
    if (!prefs.hasTraktSession) return@withContext false
    var accessToken = prefs.traktAccessToken ?: return@withContext false
    val nowSec = System.currentTimeMillis() / 1000L
    if (prefs.traktExpiresAtSec > 0L && nowSec >= prefs.traktExpiresAtSec - 60L) {
      accessToken = refreshTraktAccessToken(prefs) ?: return@withContext false
    }
    var result = block(accessToken)
    if (result is TraktWriteResult.Unauthorized && !prefs.traktRefreshToken.isNullOrBlank()) {
      val refreshed = refreshTraktAccessToken(prefs)
      if (refreshed != null) {
        result = block(refreshed)
      }
    }
    result is TraktWriteResult.Success
  }

  fun streamPersonDockTitles(
    personId: Int,
    dockAppOrder: List<String>,
    preferDirectorFirst: Boolean = false,
  ): Flow<PersonSearchProgress> = flow {
    val prefs = framePreferences.stateFlow.first()
    val choices = prefs.resolvedLanguageChoices(tmdbClient.systemLocale().toLanguageTag())
    val installedPackages = queryInstalledTvPackages()
    val priorities = _catalogFlow.value.regionProviderPriorities
    builder.streamPersonDockTitles(
      personId = personId,
      installedPackages = installedPackages,
      dockAppOrder = dockAppOrder,
      choices = choices,
      regionPriorities = priorities,
      preferDirectorFirst = preferDirectorFirst,
    ).collect { emit(it) }
  }.flowOn(Dispatchers.IO)

  suspend fun loadMorePersonMovies(
    personId: Int,
    page: Int,
    dockAppOrder: List<String>,
  ): Triple<List<MediaItem>, Set<String>, Int> = withContext(Dispatchers.IO) {
    val prefs = framePreferences.stateFlow.first()
    val choices = prefs.resolvedLanguageChoices(tmdbClient.systemLocale().toLanguageTag())
    val installedPackages = queryInstalledTvPackages()
    val priorities = _catalogFlow.value.regionProviderPriorities
      .ifEmpty { runCatching { fetchRegionPriorities() }.getOrDefault(emptyMap()) }
    builder.loadMorePersonMovies(
      personId = personId,
      page = page,
      installedPackages = installedPackages,
      dockAppOrder = dockAppOrder,
      choices = choices,
      regionPriorities = priorities,
    )
  }

  private val textSearchCacheLock = Any()
  private val textSearchSessionCache = object : LinkedHashMap<String, List<app.frame.launcher.domain.rules.SearchRules.TmdbSearchEntry>>(
    32,
    0.75f,
    true,
  ) {
    override fun removeEldestEntry(
      eldest: MutableMap.MutableEntry<String, List<app.frame.launcher.domain.rules.SearchRules.TmdbSearchEntry>>?,
    ): Boolean = size > 32
  }

  private val searchEnrichedCacheLock = Any()
  private val searchEnrichedSessionCache = object : LinkedHashMap<String, Pair<MediaItem, Boolean>>(
    256,
    0.75f,
    true,
  ) {
    override fun removeEldestEntry(
      eldest: MutableMap.MutableEntry<String, Pair<MediaItem, Boolean>>?,
    ): Boolean = size > 256
  }
  @Volatile private var lastSearchEnrichedLanguageSig: String = ""

  @Volatile private var lastTextSearchLanguageSig: String = ""

  private fun textSearchCacheKey(query: String, languageSig: String): String {
    val folded = app.frame.launcher.domain.rules.SearchRules.foldSearchText(query.trim(), tmdbClient.systemLocale())
    return "$folded|$languageSig"
  }

  internal fun peekTextSearchCache(query: String): List<app.frame.launcher.domain.rules.SearchRules.TmdbSearchEntry>? {
    val sig = lastTextSearchLanguageSig
    if (query.isBlank() || sig.isEmpty()) return null
    val key = textSearchCacheKey(query, sig)
    return synchronized(textSearchCacheLock) { textSearchSessionCache[key] }
  }

  internal fun peekEnrichedSearchItem(item: MediaItem): Pair<MediaItem, Boolean>? {
    val dedupeKey = app.frame.launcher.domain.rules.SearchRules.tmdbDedupeKey(item) ?: return null
    val sig = lastSearchEnrichedLanguageSig
    if (sig.isEmpty()) return null
    return synchronized(searchEnrichedCacheLock) { searchEnrichedSessionCache["$dedupeKey|$sig"] }
  }

  internal suspend fun searchTmdbMulti(
    query: String,
    reason: String = "typed_pause",
  ): List<app.frame.launcher.domain.rules.SearchRules.TmdbSearchEntry>? = withContext(Dispatchers.IO) {
    val trimmed = query.trim()
    val locale = tmdbClient.systemLocale()
    val folded = app.frame.launcher.domain.rules.SearchRules.foldSearchText(trimmed, locale)
    if (folded.length < app.frame.launcher.domain.rules.SearchRules.MIN_TMDB_QUERY_LENGTH) {
      return@withContext emptyList()
    }
    val prefs = framePreferences.stateFlow.first()
    val choices = prefs.resolvedLanguageChoices(locale.toLanguageTag())
    val languageSig = "${choices.uiLanguage}|${choices.titleLanguage}|${choices.summaryLanguage}"
    lastTextSearchLanguageSig = languageSig
    val key = textSearchCacheKey(trimmed, languageSig)
    synchronized(textSearchCacheLock) { textSearchSessionCache[key] }?.let { cached ->
      runCatching {
        Log.i(LiveDataRules.LOG_TAG_SEARCH, "search_multi reason=cache_hit queryLen=${folded.length} count=${cached.size}")
      }
      return@withContext cached
    }

    runCatching {
      Log.i(LiveDataRules.LOG_TAG_SEARCH, "search_multi reason=$reason queryLen=${folded.length}")
    }
    val result = builder.searchTmdbMulti(query = trimmed, choices = choices)
    if (!result.fromNetwork) return@withContext null
    synchronized(textSearchCacheLock) {
      textSearchSessionCache[key] = result.entries
    }
    result.entries
  }

  suspend fun enrichSearchItems(
    items: List<MediaItem>,
    dockAppOrder: List<String>,
  ): Pair<List<MediaItem>, Set<String>> = withContext(Dispatchers.IO) {
    if (items.isEmpty()) return@withContext emptyList<MediaItem>() to emptySet()
    val prefs = framePreferences.stateFlow.first()
    val choices = prefs.resolvedLanguageChoices(tmdbClient.systemLocale().toLanguageTag())
    val languageSig = "${choices.uiLanguage}|${choices.titleLanguage}|${choices.summaryLanguage}|${dockAppOrder.joinToString(",")}"
    synchronized(searchEnrichedCacheLock) {
      if (lastSearchEnrichedLanguageSig != languageSig) {
        searchEnrichedSessionCache.clear()
        lastSearchEnrichedLanguageSig = languageSig
      }
    }

    val cachedByKey = mutableMapOf<String, Pair<MediaItem, Boolean>>()
    val toFetch = mutableListOf<MediaItem>()
    for (item in items) {
      val dedupeKey = app.frame.launcher.domain.rules.SearchRules.tmdbDedupeKey(item)
      val cached = dedupeKey?.let {
        synchronized(searchEnrichedCacheLock) { searchEnrichedSessionCache["$it|$languageSig"] }
      }
      if (cached != null) {
        cachedByKey[item.id] = cached
      } else {
        toFetch += item
      }
    }

    val fetchedById = mutableMapOf<String, MediaItem>()
    val fetchedNotInApps = mutableSetOf<String>()
    if (toFetch.isNotEmpty()) {
      val installedPackages = queryInstalledTvPackages()
      val priorities = _catalogFlow.value.regionProviderPriorities
        .ifEmpty { runCatching { fetchRegionPriorities() }.getOrDefault(emptyMap()) }
      val (enriched, notInApps) = builder.enrichPersonResultItems(
        items = toFetch,
        installedPackages = installedPackages,
        dockAppOrder = dockAppOrder,
        choices = choices,
        regionPriorities = priorities,
        markEmptyProvidersAsNotInApps = true,
      )
      synchronized(searchEnrichedCacheLock) {
        for (item in enriched) {
          val isNotInApps = item.id in notInApps
          fetchedById[item.id] = item
          if (isNotInApps) fetchedNotInApps += item.id
          val dedupeKey = app.frame.launcher.domain.rules.SearchRules.tmdbDedupeKey(item)
          if (dedupeKey != null) {
            searchEnrichedSessionCache["$dedupeKey|$languageSig"] = item to isNotInApps
          }
        }
      }
    }

    val outItems = items.map { item ->
      cachedByKey[item.id]?.first ?: fetchedById[item.id] ?: item
    }
    val outNotInApps = buildSet {
      for (item in items) {
        val cached = cachedByKey[item.id]
        if (cached != null) {
          if (cached.second) add(cached.first.id)
        } else if (item.id in fetchedNotInApps) {
          add(item.id)
        }
      }
    }
    outItems to outNotInApps
  }

  suspend fun enrichPersonItems(
    items: List<MediaItem>,
    dockAppOrder: List<String>,
  ): Pair<List<MediaItem>, Set<String>> = withContext(Dispatchers.IO) {
    val prefs = framePreferences.stateFlow.first()
    val choices = prefs.resolvedLanguageChoices(tmdbClient.systemLocale().toLanguageTag())
    val installedPackages = queryInstalledTvPackages()
    val priorities = _catalogFlow.value.regionProviderPriorities
      .ifEmpty { runCatching { fetchRegionPriorities() }.getOrDefault(emptyMap()) }
    builder.enrichPersonResultItems(
      items = items,
      installedPackages = installedPackages,
      dockAppOrder = dockAppOrder,
      choices = choices,
      regionPriorities = priorities,
      markEmptyProvidersAsNotInApps = true,
    )
  }

  suspend fun fetchPersonDockTitles(
    personId: Int,
    dockAppOrder: List<String>,
    preferDirectorFirst: Boolean = false,
  ): Pair<List<MediaItem>, Set<String>> = withContext(Dispatchers.IO) {
    val prefs = framePreferences.stateFlow.first()
    val choices = prefs.resolvedLanguageChoices(tmdbClient.systemLocale().toLanguageTag())
    val installedPackages = queryInstalledTvPackages()
    val priorities = _catalogFlow.value.regionProviderPriorities
      .ifEmpty { runCatching { fetchRegionPriorities() }.getOrDefault(emptyMap()) }
    builder.buildPersonDockTitles(
      personId = personId,
      installedPackages = installedPackages,
      dockAppOrder = dockAppOrder,
      choices = choices,
      regionPriorities = priorities,
      preferDirectorFirst = preferDirectorFirst,
    )
  }

  /**
   * §11.9 Scenario D (Settings: Languages changed):
   * 1) Now 1–3: only language-dependent fields (title, summary, logo), emitted immediately.
   * 2) Now 4–20: only language-dependent fields, emitted.
   * 3) Channels: only language-dependent fields, emitted and saved.
   */
  suspend fun onLanguagesChanged(
    prevChoices: SetupLanguageChoices?,
    newChoices: SetupLanguageChoices,
  ): LiveCatalog = syncMutex.withLock {
    diskLoadJob.join()
    backgroundSyncJob?.cancel()
    val current = _catalogFlow.value
    if (current.items.isEmpty()) return@withLock syncNowLocked(force = true)

    val titleChanged = prevChoices == null || !prevChoices.titleLanguage.equals(newChoices.titleLanguage, ignoreCase = true)
    val summaryChanged = prevChoices == null || !prevChoices.summaryLanguage.equals(newChoices.summaryLanguage, ignoreCase = true)
    val logoChanged = prevChoices == null || !prevChoices.logoLanguage.equals(newChoices.logoLanguage, ignoreCase = true)
    val now = System.currentTimeMillis()

    return@withLock tmdbClient.withSyncLogging("settings_lang_change") {
      val nowHeadIds = current.homeItemIds.take(SetupReadinessRules.FIRST_FRAME_COUNT).toSet()
      var updated = builder.refreshCatalogLanguageFieldsSlice(
        catalog = current,
        targetItemIds = nowHeadIds,
        newChoices = newChoices,
        titleChanged = titleChanged,
        summaryChanged = summaryChanged,
        logoChanged = logoChanged,
        nowMs = now,
      )
      updated = publishCatalog(updated, persistToDisk = false)

      val nowTailIds = current.homeItemIds.drop(SetupReadinessRules.FIRST_FRAME_COUNT).toSet()
      if (nowTailIds.isNotEmpty()) {
        updated = builder.refreshCatalogLanguageFieldsSlice(
          catalog = updated,
          targetItemIds = nowTailIds,
          newChoices = newChoices,
          titleChanged = titleChanged,
          summaryChanged = summaryChanged,
          logoChanged = logoChanged,
          nowMs = now,
        )
        updated = publishCatalog(updated, persistToDisk = false)
      }

      val channelIds = updated.apps.flatMapTo(mutableSetOf()) { it.itemIds } - current.homeItemIds.toSet()
      if (channelIds.isNotEmpty()) {
        updated = builder.refreshCatalogLanguageFieldsSlice(
          catalog = updated,
          targetItemIds = channelIds,
          newChoices = newChoices,
          titleChanged = titleChanged,
          summaryChanged = summaryChanged,
          logoChanged = logoChanged,
          nowMs = now,
        )
      }
      val stamped = publishCatalog(updated, persistToDisk = true)
      schedulePostPublishIntroReelFromCatalog(stamped)
      stamped
    }
  }

  /**
   * §11.9 Scenario E (Settings: platform added / removed):
   * - Removed -> immediately drops its items/channel with no network call.
   * - Added -> fetches lists for the added platform(s) only, resolves channel head(s) first, then channels 2–10.
   */
  suspend fun onPlatformAddedOrRemoved(
    addedPlatformIds: List<String> = emptyList(),
    removedPlatformIds: List<String> = emptyList(),
  ): LiveCatalog = syncMutex.withLock {
    diskLoadJob.join()
    val current = _catalogFlow.value
    val now = System.currentTimeMillis()
    var updated = if (removedPlatformIds.isNotEmpty()) {
      publishCatalog(
        builder.removePlatformsFromCatalog(current, removedPlatformIds.toSet()),
        persistToDisk = true,
      )
    } else {
      current
    }

    val cleanAdded = addedPlatformIds
      .map { it.trim() }
      .filter { it.isNotBlank() }
      .distinct()
      .mapNotNull { providerMapRepository.byId[it] }
      .filter { !it.aggregator && it.tmdbProviderIds.isNotEmpty() }
    if (cleanAdded.isEmpty()) {
      if (removedPlatformIds.isNotEmpty()) {
        schedulePostPublishIntroReelFromCatalog(updated)
      }
      return@withLock updated
    }

    val prefs = framePreferences.stateFlow.first()
    val choices = prefs.resolvedLanguageChoices(tmdbClient.systemLocale().toLanguageTag())
    val installedPackages = withContext(Dispatchers.IO) { queryInstalledTvPackages() }
    val dockContext = withContext(Dispatchers.IO) {
      resolveDockTvContext(prefs, installedPackages, selectedPlatformIds = prefs.selectedPlatformIds)
    }
    val tvData = withContext(Dispatchers.IO) {
      tvReader.read(nowMs = now, dockPackages = dockContext.dockPackages, dockAppIdByPackage = dockContext.dockAppIdByPackage)
    }
    val traktData = syncTraktDataIfConnected(prefs, now, force = false).userData

    return@withLock tmdbClient.withSyncLogging("settings_platform_change") {
      val finalCat = builder.fetchAndMaterializeAddedPlatforms(
        existingCatalog = updated,
        addedEntries = cleanAdded,
        installedPackages = installedPackages,
        choices = choices,
        tvData = tvData,
        traktData = traktData,
        nowMs = now,
        onHeadReady = { afterHead ->
          publishCatalog(afterHead, persistToDisk = false)
        },
      )
      val stamped = publishCatalog(finalCat, persistToDisk = true)
      schedulePostPublishIntroReelFromCatalog(stamped)
      stamped
    }
  }

  suspend fun syncNow(force: Boolean = false): LiveCatalog = syncMutex.withLock {
    syncNowLocked(force = force)
  }

  private suspend fun syncNowLocked(
    force: Boolean,
    traktDataOverride: TraktUserData? = null,
  ): LiveCatalog {
    diskLoadJob.join()
    val existing = _catalogFlow.value
    val now = System.currentTimeMillis()
    if (!force && existing.items.isNotEmpty() &&
      now - existing.generatedAtEpochMs < LiveDataRules.SYNC_FRESHNESS_MAX_AGE_MS
    ) {
      if (!introReelStore.hasManifest()) {
        schedulePostPublishIntroReelFromCatalog(existing)
      }
      return existing
    }

    backgroundSyncJob?.cancel()
    _isSyncing.value = true
    return try {
      val prefs = framePreferences.stateFlow.first()
      val languageChoices = prefs.resolvedLanguageChoices(tmdbClient.systemLocale().toLanguageTag())
      val traktData = traktDataOverride ?: syncTraktDataIfConnected(prefs, now, force = true).userData
      val installedPackages = withContext(Dispatchers.IO) { queryInstalledTvPackages() }
      val dockContext = withContext(Dispatchers.IO) {
        resolveDockTvContext(prefs, installedPackages, selectedPlatformIds = prefs.selectedPlatformIds)
      }
      val tvData = withContext(Dispatchers.IO) {
        tvReader.read(
          nowMs = now,
          dockPackages = dockContext.dockPackages,
          dockAppIdByPackage = dockContext.dockAppIdByPackage,
        )
      }
      val hasPermission = hasTvListingsPermission()

      val hiddenAppIds = prefs.appLocations
        .filterValues { it == AppLocation.HIDDEN }
        .keys
        .mapNotNullTo(mutableSetOf()) { pkg -> providerMapRepository.byPackage[pkg]?.id ?: pkg }

      // §11.9 Scenario C: lists refresh -> details only for titles missing from 7-day cache, Now order first -> channels
      var syncSession: LiveCatalogBuilder.StagedCatalogSession? = null
      val nowOutput = tmdbClient.withSyncLogging(if (force) "sync_forced" else "sync_stale") {
        val session = builder.prepareListsAndPlan(
          installedPackages = installedPackages,
          preferredDockIds = prefs.visibleAppIds.orEmpty(),
          hiddenAppIds = hiddenAppIds,
          tvData = tvData,
          selectedPlatformIds = prefs.selectedPlatformIds,
          languageChoices = languageChoices,
          traktData = traktData,
          hasTvListingsPermission = hasPermission,
          nowMs = now,
          extraDockEntries = dockContext.extraDockEntries,
          regionPrioritiesOverride = existing.regionProviderPriorities.takeIf { it.isNotEmpty() },
        )
        syncSession = session
        builder.resolveSpecsSlice(session, session.nowHeadSpecs)
        builder.resolveSpecsSlice(session, session.nowIntroTailSpecs + session.nowRestSpecs)
        val nowSnap = builder.materializeStagedOutput(
          session = session,
          nowSpecsLimit = session.nowSelectedSpecs.size,
          channelItemLimitPerApp = 0,
          recordSeenHistory = true,
        )
        if (nowSnap.catalog.items.isNotEmpty() || existing.items.isEmpty()) {
          publishCatalog(nowSnap.catalog, persistToDisk = true)
        }
        // Then dock-preview heads -> channels 2–10
        builder.resolveSpecsSlice(session, session.channelHeadSpecs, needEnglishFallbackForNonLatinOrig = false)
        builder.resolveSpecsSlice(session, session.channelTailSpecs, needEnglishFallbackForNonLatinOrig = false)
        builder.materializeStagedOutput(
          session = session,
          nowSpecsLimit = session.nowSelectedSpecs.size,
          channelItemLimitPerApp = LiveDataRules.CHANNEL_TARGET_COUNT,
          recordSeenHistory = false,
        )
      }

      val built = nowOutput.catalog
      if (built.items.isNotEmpty() || existing.items.isEmpty()) {
        val stamped = publishCatalog(built, persistToDisk = true)
        logSummaryOnce(nowOutput, forceLog = force)
        syncSession?.let { schedulePostPublishIntroReelFromSession(it) }
          ?: schedulePostPublishIntroReelFromCatalog(stamped)
        stamped
      } else {
        // Keep last working disk cache if a network error produced an empty sync
        val withErr = existing.copy(lastError = LiveDataRules.ERROR_SYNC_KEEPING_CACHE)
        _catalogFlow.value = withErr
        withErr
      }
    } catch (ce: CancellationException) {
      throw ce
    } catch (t: Throwable) {
      val msg = t.message ?: t::class.simpleName ?: "Unknown error"
      if (BuildConfig.DEBUG) {
        Log.e(LiveDataRules.LOG_TAG_LIVE, "Sync error: $msg")
      }
      val updated = existing.copy(lastError = msg)
      _catalogFlow.value = updated
      updated
    } finally {
      _isSyncing.value = false
    }
  }

  private suspend fun syncTraktDataIfConnected(
    prefs: app.frame.launcher.data.PersistedFrameState,
    nowMs: Long,
    force: Boolean,
  ): app.frame.launcher.data.trakt.TraktSyncOutcome {
    if (!traktClient.isConfigured || !prefs.hasTraktSession) {
      traktCacheStore.clear()
      return app.frame.launcher.data.trakt.TraktSyncOutcome(
        userData = TraktUserData(connected = false),
        changed = false,
      )
    }
    var accessToken = prefs.traktAccessToken ?: return app.frame.launcher.data.trakt.TraktSyncOutcome(
      userData = TraktUserData(connected = false),
      changed = false,
    )
    val nowSec = nowMs / 1000L
    if (prefs.traktExpiresAtSec > 0L && nowSec >= prefs.traktExpiresAtSec - 60L) {
      val refreshedToken = refreshTraktAccessToken(prefs) ?: return app.frame.launcher.data.trakt.TraktSyncOutcome(
        userData = TraktUserData(connected = false),
        changed = false,
      )
      accessToken = refreshedToken
    }
    val outcome = traktCacheStore.sync(accessToken = accessToken, nowMs = nowMs, force = force)
    if (outcome.unauthorized && !prefs.traktRefreshToken.isNullOrBlank()) {
      val refreshedToken = refreshTraktAccessToken(prefs)
      if (refreshedToken != null) {
        return traktCacheStore.sync(accessToken = refreshedToken, nowMs = nowMs, force = force)
      }
    }
    return outcome
  }

  private suspend fun refreshTraktAccessToken(
    prefs: app.frame.launcher.data.PersistedFrameState,
  ): String? {
    val refreshTok = prefs.traktRefreshToken
    if (refreshTok.isNullOrBlank()) return null
    return when (val refreshed = traktClient.refreshToken(refreshTok)) {
      is TraktRefreshResult.Refreshed -> {
        framePreferences.saveTraktSession(
          accessToken = refreshed.token.accessToken,
          refreshToken = refreshed.token.refreshToken.ifBlank { refreshTok },
          expiresAtSec = refreshed.token.expiresAtEpochSec,
          username = prefs.traktUsername,
        )
        refreshed.token.accessToken
      }
      TraktRefreshResult.InvalidGrant -> {
        framePreferences.clearTraktSession()
        traktCacheStore.clear()
        null
      }
      TraktRefreshResult.TransientError -> prefs.traktAccessToken
    }
  }

  private data class DockTvContext(
    val dockPackages: Set<String>,
    val dockAppIdByPackage: Map<String, String>,
    val extraDockEntries: List<ProviderMapEntry>,
  )

  private fun resolveDockTvContext(
    prefs: app.frame.launcher.data.PersistedFrameState,
    installedPackages: Set<String>,
    selectedPlatformIds: List<String>?,
  ): DockTvContext {
    val region = systemRegionCode()
    val selectedSet = selectedPlatformIds?.toSet()
    val dockPackages = linkedSetOf<String>()
    val dockAppIdByPackage = linkedMapOf<String, String>()
    val extraDockEntries = mutableListOf<ProviderMapEntry>()

    providerMapRepository.entries.forEach { entry ->
      val pkg = entry.packageNameForRegion(region)
      val installed = pkg in installedPackages
      if (!entry.hasLogo && !entry.aggregator) return@forEach
      val loc = prefs.appLocations[pkg]
      if (loc == AppLocation.HIDDEN || loc == AppLocation.DRAWER) return@forEach
      val allowedSelection = !entry.isSetupPlatform || selectedSet == null || entry.id in selectedSet || loc == AppLocation.DOCK
      val allowedPresence = installed || (entry.isSetupPlatform && !entry.operator)
      if (allowedSelection && allowedPresence) {
        dockPackages += pkg
      }
    }

    val extraPackages = linkedSetOf<String>()
    prefs.visibleAppIds.orEmpty().forEach { id ->
      if (id.startsWith("pkg:")) {
        val pkg = id.removePrefix("pkg:")
        if (pkg.isNotBlank() && pkg in installedPackages) extraPackages += pkg
      } else {
        providerMapRepository.byId[id]?.packageNameForRegion(region)?.let { pkg ->
          if (prefs.appLocations[pkg] != AppLocation.HIDDEN && prefs.appLocations[pkg] != AppLocation.DRAWER) {
            dockPackages += pkg
          }
        }
      }
    }
    prefs.appLocations.forEach { (pkg, loc) ->
      if (loc == AppLocation.DOCK && pkg in installedPackages && providerMapRepository.byPackage[pkg] == null) {
        extraPackages += pkg
      }
    }

    val pm = context.packageManager
    extraPackages.forEach { pkg ->
      if (providerMapRepository.byPackage[pkg] != null) return@forEach
      val id = "pkg:$pkg"
      val label = runCatching {
        val ai = pm.getApplicationInfo(pkg, 0)
        pm.getApplicationLabel(ai).toString()
      }.getOrNull()?.takeIf { it.isNotBlank() } ?: pkg
      dockPackages += pkg
      dockAppIdByPackage[pkg] = id
      extraDockEntries += ProviderMapEntry(
        id = id,
        packageName = pkg,
        name = label,
        tmdbProviderIds = emptyList(),
      )
    }

    return DockTvContext(
      dockPackages = dockPackages,
      dockAppIdByPackage = dockAppIdByPackage,
      extraDockEntries = extraDockEntries,
    )
  }

  private fun queryInstalledTvPackages(): Set<String> {
    val pm = context.packageManager
    val pkgs = mutableSetOf<String>()
    val leanbackIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
    runCatching {
      pm.queryIntentActivities(leanbackIntent, 0).forEach { ri ->
        ri.activityInfo?.packageName?.let { pkgs += it }
      }
    }
    val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    runCatching {
      pm.queryIntentActivities(launcherIntent, 0).forEach { ri ->
        val ai = ri.activityInfo ?: return@forEach
        val flags = ai.applicationInfo?.flags ?: return@forEach
        if ((flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) == 0) {
          ai.packageName?.let { pkgs += it }
        }
      }
    }
    providerMapRepository.entries.forEach { entry ->
      entry.allPackageNames().forEach { pkg ->
        val hasIntent = pm.getLeanbackLaunchIntentForPackage(pkg) != null ||
          pm.getLaunchIntentForPackage(pkg) != null
        if (hasIntent) pkgs += pkg
      }
    }
    return pkgs
  }

  /**
   * §8.12.1 Post-setup background package build (never in setup scenario A's ready path).
   * Runs at low priority; no-op when the selection equals the current manifest.
   */
  private fun schedulePostPublishIntroReelFromSession(
    session: LiveCatalogBuilder.StagedCatalogSession,
  ) {
    launchLowPriorityReelBuild {
      val inputs = builder.resolveSetupReelInputs(
        session = session,
        maxItems = SetupReadinessRules.REEL_IMAGE_COUNT,
        maxImageCalls = SetupReadinessRules.REEL_IMAGE_COUNT,
      )
      if (inputs.isNotEmpty()) {
        introReelStore.buildPackage(
          inputs = inputs,
          fetchSourceBytes = { path -> backdropManager.loadOrFetchBackdropBytes(path) },
        )
      }
    }
  }

  private fun schedulePostPublishIntroReelFromCatalog(catalog: LiveCatalog) {
    if (catalog.items.isEmpty()) return
    val includeInProgress = hasTvListingsPermission()
    launchLowPriorityReelBuild {
      val inputs = builder.selectCatalogReelInputs(
        catalog = catalog,
        includeInProgress = includeInProgress,
        limit = SetupReadinessRules.REEL_IMAGE_COUNT,
      )
      if (inputs.isNotEmpty()) {
        introReelStore.buildPackage(
          inputs = inputs,
          fetchSourceBytes = { path -> backdropManager.loadOrFetchBackdropBytes(path) },
        )
      }
    }
  }

  private fun launchLowPriorityReelBuild(block: suspend () -> Unit) {
    postPublishReelJob?.cancel()
    postPublishReelJob = scope.launch(lowPriorityReelDispatcher) {
      runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND) }
      val prefs = framePreferences.stateFlow.first()
      if (!prefs.onboarded) return@launch
      runCatching { block() }
    }
  }

  suspend fun awaitIntroReelBuild() {
    postPublishReelJob?.join()
  }

  private fun logSummaryOnce(output: LiveBuildOutput, forceLog: Boolean = false) {
    if (!BuildConfig.DEBUG) return
    Log.i(
      LiveDataRules.LOG_TAG_LIVE,
      "trakt playback=${output.traktPlaybackCount} watched=${output.traktWatchedCount} recs=${output.traktRecsCount} suggested=${output.suggestedCount}",
    )
    if (loggedThisProcess && !forceLog) return
    loggedThisProcess = true
    val cat = output.catalog
    val appsById = cat.apps.associateBy { it.id }
    val itemsById = cat.items.associateBy { it.id }
    Log.i(
      LiveDataRules.LOG_TAG_LIVE,
      "=== FrameLive Summary (${cat.region} / ${cat.languageTag} · TMDB=${cat.tmdbEnabled} · WatchNext=${output.watchNextCount} · Total=${cat.items.size}) ===",
    )
    output.stats.forEach { st ->
      val mode = if (st.installed) "installed" else "showcase"
      Log.i(
        LiveDataRules.LOG_TAG_LIVE,
        "  [${st.appId}] ${st.appName} ($mode): new=${st.newCount}, popular=${st.popularCount}, tvFresh=${st.tvFreshCount}, channel=${st.channelCount}",
      )
    }
    val staleText = if (output.staleTvPackages.isEmpty()) "none" else output.staleTvPackages.joinToString(", ")
    Log.i(LiveDataRules.LOG_TAG_LIVE, "  Stale TV lists: $staleText")
    val nonLatinCount = cat.items.count { item ->
      !isLatinScriptTitle(item.title) ||
        !isLatinScriptTitle(displayOriginalTitle(item.originalTitle, item.englishTitle, item.title))
    }
    Log.i(LiveDataRules.LOG_TAG_LIVE, "  Items with non-Latin title remaining: $nonLatinCount")
    val nowItems = cat.homeItemIds.mapNotNull { itemsById[it] }
    val reasonCounts = nowItems.groupingBy {
      LiveDataRules.normalizeReason(it.homeReason) ?: LiveDataRules.REASON_PICK
    }.eachCount()
    Log.i(
      LiveDataRules.LOG_TAG_LIVE,
      "reasons new=${reasonCounts[LiveDataRules.REASON_NEW] ?: 0} " +
        "newSeason=${reasonCounts[LiveDataRules.REASON_NEW_SEASON] ?: 0} " +
        "continue=${reasonCounts[LiveDataRules.REASON_WATCH_NEXT] ?: 0} " +
        "watchlist=${reasonCounts[LiveDataRules.REASON_WATCHLIST] ?: 0} " +
        "suggested=${reasonCounts[LiveDataRules.REASON_SUGGESTED] ?: 0} " +
        "trending=${reasonCounts[LiveDataRules.REASON_TRENDING] ?: 0} " +
        "local=${reasonCounts[LiveDataRules.REASON_LOCAL] ?: 0} " +
        "popular=${reasonCounts[LiveDataRules.REASON_POPULAR] ?: 0} " +
        "pick=${reasonCounts[LiveDataRules.REASON_PICK] ?: 0} " +
        "live=${reasonCounts[LiveDataRules.REASON_LIVE] ?: 0}",
    )
    Log.i(LiveDataRules.LOG_TAG_LIVE, "  Now (${cat.homeItemIds.size} items):")
    cat.homeItemIds.forEachIndexed { idx, id ->
      val item = itemsById[id] ?: return@forEachIndexed
      val platformName = item.primaryAppId?.let { appsById[it]?.name ?: it } ?: "Unknown"
      val status = item.homeReason ?: LiveDataRules.REASON_PICK
      val origin = if (item.isLocalOrigin) "local" else "intl"
      val ep = if (item.nextSeason != null && item.nextEpisode != null) " S${item.nextSeason}E${item.nextEpisode}" else ""
      Log.i(LiveDataRules.LOG_TAG_LIVE, "    #${"%02d".format(Locale.ROOT, idx + 1)} ${item.title}$ep · $platformName · $status · $origin")
    }
    Log.i(LiveDataRules.LOG_TAG_LIVE, "==========================================")
  }

  private fun readCatalogFromDisk(): LiveCatalog {
    if (!catalogFile.isFile) return LiveCatalog(tmdbEnabled = tmdbClient.isConfigured)
    return runCatching {
      val loaded = json.decodeFromString<LiveCatalog>(catalogFile.readText(Charsets.UTF_8))
      val migrated = migrateLegacyCatalog(loaded)
      if (migrated !== loaded) writeCatalogToDisk(migrated)
      migrated
    }.getOrDefault(LiveCatalog(tmdbEnabled = tmdbClient.isConfigured))
  }

  internal companion object {
    private val LEGACY_SEASONS_REGEX = Regex("(\\d+)\\s*(?:sezon|seasons?)\\b", RegexOption.IGNORE_CASE)
    private val LEGACY_MINUTES_REGEX = Regex("(\\d+)\\s*(?:dk|min)\\b", RegexOption.IGNORE_CASE)

    internal fun migrateLegacyCatalog(catalog: LiveCatalog): LiveCatalog {
      var changed = false
      val migratedApps = catalog.apps.map { app ->
        val normRole = LiveDataRules.normalizeRole(app.role)
        if (normRole != app.role) {
          changed = true
          app.copy(role = normRole)
        } else {
          app
        }
      }
      val migratedItems = catalog.items.map { item ->
        val normKind = LiveDataRules.normalizeKind(item.kind)
        val normReason = LiveDataRules.normalizeReason(item.homeReason)
        val parsedSeasons = item.seasonCount ?: LEGACY_SEASONS_REGEX.find(item.dur)?.groupValues?.getOrNull(1)?.toIntOrNull()
        val parsedDuration = item.durationMinutes ?: LEGACY_MINUTES_REGEX.find(item.dur)?.groupValues?.getOrNull(1)?.toIntOrNull()
        val parsedRemaining = item.remainingMinutes ?: item.leftText?.let { LEGACY_MINUTES_REGEX.find(it)?.groupValues?.getOrNull(1)?.toIntOrNull() }
        if (normKind != item.kind ||
          normReason != item.homeReason ||
          parsedSeasons != item.seasonCount ||
          parsedDuration != item.durationMinutes ||
          parsedRemaining != item.remainingMinutes
        ) {
          changed = true
          item.copy(
            kind = normKind,
            homeReason = normReason,
            seasonCount = parsedSeasons,
            durationMinutes = parsedDuration,
            remainingMinutes = parsedRemaining,
          )
        } else {
          item
        }
      }
      val migratedError = if (catalog.lastError != null &&
        catalog.lastError.contains("\u00f6nbellek", ignoreCase = true)
      ) {
        changed = true
        LiveDataRules.ERROR_SYNC_KEEPING_CACHE
      } else {
        catalog.lastError
      }
      if (!changed) return catalog
      return catalog.copy(apps = migratedApps, items = migratedItems, lastError = migratedError)
    }
  }

  private fun writeCatalogToDisk(catalog: LiveCatalog) {
    synchronized(catalogDiskLock) {
      runCatching {
        context.filesDir.mkdirs()
        val tmp = File(context.filesDir, "${catalogFile.name}.tmp")
        tmp.writeText(json.encodeToString(catalog), Charsets.UTF_8)
        if (!tmp.renameTo(catalogFile)) {
          catalogFile.writeText(tmp.readText(Charsets.UTF_8), Charsets.UTF_8)
          tmp.delete()
        }
      }
    }
  }
}
