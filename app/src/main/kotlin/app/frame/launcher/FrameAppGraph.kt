package app.frame.launcher

import android.content.Context
import android.os.SystemClock
import android.util.Log
import app.frame.launcher.data.CacheMaintainer
import app.frame.launcher.data.FramePreferences
import app.frame.launcher.data.GenreTable
import app.frame.launcher.data.NetworkMonitor
import app.frame.launcher.data.ProviderMapRepository
import app.frame.launcher.data.RegionSnapshotRepository
import app.frame.launcher.data.SystemTargetResolver
import app.frame.launcher.data.UpdateReleaseClient
import app.frame.launcher.data.live.IntroReelStore
import app.frame.launcher.data.live.LiveCatalogRepository
import app.frame.launcher.data.trakt.TraktClient
import app.frame.launcher.domain.rules.CacheBudgetRules
import app.frame.launcher.domain.rules.CinemaZoneAnalyzer
import app.frame.launcher.domain.rules.LogoAnalyzer
import app.frame.launcher.telemetry.FrameTelemetry
import app.frame.launcher.ui.backdrop.BackdropManager
import app.frame.launcher.ui.stage.ClearLogoManager
import app.frame.launcher.ui.stage.DrawerArtManager
import app.frame.launcher.wake.FrameWakeController
import io.ktor.client.HttpClient
import io.ktor.client.engine.android.Android
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * In-process dependency container shared by `MainActivity` and `CatalogSyncWorker`
 * for `LiveCatalogRepository` and network/cache singletons.
 */
class FrameAppGraph private constructor(private val appContext: Context) {
  val httpClient: HttpClient by lazy {
    HttpClient(Android) {
      engine {
        connectTimeout = 10_000
        socketTimeout = 15_000
      }
    }
  }

  val framePreferences: FramePreferences by lazy { FramePreferences(appContext) }
  private val telemetryLazy = lazy { FrameTelemetry(appContext, framePreferences) }
  val telemetry: FrameTelemetry get() = telemetryLazy.value
  val memoryMonitor: SystemMemoryMonitor by lazy {
    SystemMemoryMonitor(
      context = appContext,
      onGateTransition = { reason ->
        if (telemetryLazy.isInitialized()) {
          if (reason != null) {
            telemetry.setCustomKey("mem_gate_reason", reason.name)
            telemetry.startNamedTrace("frame_mem_gate_block", mapOf("reason" to reason.name))
          } else {
            telemetry.stopNamedTrace("frame_mem_gate_block")
          }
        }
      },
    )
  }
  val wakeController: FrameWakeController by lazy {
    FrameWakeController(
      appContext = appContext,
      onScreenOnCallback = { memoryMonitor.onWakeOrScreenOn() },
      onWakeTraceStart = {
        if (telemetryLazy.isInitialized()) {
          telemetry.startNamedTrace("wake_to_first_intro_frame")
        }
      },
      onWakeTraceStop = { reason ->
        if (telemetryLazy.isInitialized()) {
          telemetry.stopNamedTrace("wake_to_first_intro_frame", attributes = mapOf("reason" to reason))
        }
      },
      onWakeTraceCancel = {
        if (telemetryLazy.isInitialized()) {
          telemetry.cancelNamedTrace("wake_to_first_intro_frame")
        }
      },
    )
  }
  val introReelStore: IntroReelStore by lazy {
    IntroReelStore(filesDir = appContext.filesDir, cacheDir = appContext.cacheDir)
  }
  val networkMonitor: NetworkMonitor by lazy { NetworkMonitor(appContext) }
  val providerMapRepository: ProviderMapRepository by lazy { ProviderMapRepository(appContext) }
  val regionSnapshotRepository: RegionSnapshotRepository by lazy { RegionSnapshotRepository(appContext) }
  val systemTargetResolver: SystemTargetResolver by lazy { SystemTargetResolver(appContext) }
  private val logoAnalyzerLazy = lazy { LogoAnalyzer(appContext, httpClient) }
  private val cinemaZoneAnalyzerLazy = lazy { CinemaZoneAnalyzer(appContext, httpClient) }
  private val backdropManagerLazy = lazy { BackdropManager(appContext, httpClient) }
  private val clearLogoManagerLazy = lazy { ClearLogoManager(appContext, httpClient) }
  private val drawerArtManagerLazy = lazy { DrawerArtManager(appContext) }

  val logoAnalyzer: LogoAnalyzer get() = logoAnalyzerLazy.value
  val cinemaZoneAnalyzer: CinemaZoneAnalyzer get() = cinemaZoneAnalyzerLazy.value
  val backdropManager: BackdropManager get() = backdropManagerLazy.value
  val clearLogoManager: ClearLogoManager get() = clearLogoManagerLazy.value
  val drawerArtManager: DrawerArtManager get() = drawerArtManagerLazy.value
  val cacheMaintainer: CacheMaintainer by lazy {
    CacheMaintainer(
      cacheDir = appContext.cacheDir,
      webViewDirs = CacheMaintainer.defaultWebViewCacheDirs(
        cacheDir = appContext.cacheDir,
        dataDir = appContext.filesDir.parentFile,
      ),
      currentCinemaZonesDirName = CinemaZoneAnalyzer.CACHE_DIR_NAME,
    )
  }
  private val maintenanceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  @Volatile private var pendingHideSweepJob: Job? = null
  val traktClient: TraktClient by lazy { TraktClient(httpClient) }
  val updateReleaseClient: UpdateReleaseClient by lazy { UpdateReleaseClient(httpClient) }
  private val liveCatalogRepositoryLazy = lazy {
    LiveCatalogRepository(
      context = appContext,
      httpClient = httpClient,
      providerMapRepository = providerMapRepository,
      regionSnapshotRepository = regionSnapshotRepository,
      framePreferences = framePreferences,
      backdropManager = backdropManager,
      clearLogoManager = clearLogoManager,
      drawerArtManager = drawerArtManager,
      traktClient = traktClient,
      introReelStore = introReelStore,
      isMemoryPressure = { memoryMonitor.isUnderPressure() },
      onPrepPassStarted = {
        if (telemetryLazy.isInitialized()) {
          telemetry.startNamedTrace("prep_queue_pass")
        }
      },
      onPrepPassFinished = { durationMs ->
        if (telemetryLazy.isInitialized()) {
          telemetry.stopNamedTrace("prep_queue_pass", metrics = mapOf("duration_ms" to durationMs))
        }
      },
      onTmdbDailyReport = { counts ->
        telemetry.logEvent("tmdb_requests_daily", counts)
      },
    )
  }
  val liveCatalogRepository: LiveCatalogRepository get() = liveCatalogRepositoryLazy.value

  /**
   * Initializes home-screen singletons and bundled lookup tables off the main thread while the
   * intro reel plays, avoiding lazy init + Binder IPC stalls on the first home composition frame.
   */
  fun prewarmForHome() {
    networkMonitor
    providerMapRepository.entries
    regionSnapshotRepository.snapshotByRegion
    GenreTable.fromContext(appContext)
    systemTargetResolver
    logoAnalyzer
    cinemaZoneAnalyzer
    backdropManager
    clearLogoManager
    drawerArtManager
    traktClient
    liveCatalogRepository.catalogFlow.value
  }

  @Volatile
  private var inForeground: Boolean = false

  fun setForeground(active: Boolean) {
    inForeground = active
  }

  /**
   * §11.6 Graduated RAM trim invoked from `FrameApplication.onTrimMemory` / `onLowMemory`.
   * Only touches already-initialized singletons so memory pressure never triggers lazy init.
   */
  fun trimMemory(level: Int) {
    memoryMonitor.onTrimMemory(level)
    val foreground = inForeground
    val action = CacheBudgetRules.resolveRamTrimAction(level, inForeground = foreground)
    if (action == CacheBudgetRules.RamTrimAction.NONE) return
    if (backdropManagerLazy.isInitialized()) backdropManagerLazy.value.trimMemory(action)
    if (clearLogoManagerLazy.isInitialized()) clearLogoManagerLazy.value.trimMemory(action)
    if (drawerArtManagerLazy.isInitialized()) drawerArtManagerLazy.value.trimMemory(action)
    if (logoAnalyzerLazy.isInitialized()) logoAnalyzerLazy.value.trimMemory(action)
    if (cinemaZoneAnalyzerLazy.isInitialized()) cinemaZoneAnalyzerLazy.value.trimMemory(action)
    Log.i(CacheBudgetRules.TAG, "trimMemory level=$level fg=$foreground action=$action")
    if (telemetryLazy.isInitialized()) {
      telemetry.recordTrimMemory(level, foreground)
    }
    if (level == CacheBudgetRules.TRIM_UI_HIDDEN) sweepDiskCacheOnHide()
  }

  /**
   * Cancels a deferred hide sweep if Frame returns to the foreground before the launch-settle
   * window elapses (§11.6).
   */
  fun cancelPendingHideSweep() {
    pendingHideSweepJob?.cancel()
    pendingHideSweepJob = null
  }

  /**
   * §11.6 Frame left the foreground (an app opened, or the screensaver started): wait briefly so
   * the launching app does not contend for eMMC I/O, then bring the disk cache back within budget
   * if the hide-sweep cooldown has elapsed. WebView caches are left alone here because a deferred
   * trailer WebView may still exist.
   */
  private fun sweepDiskCacheOnHide() {
    if (!liveCatalogRepositoryLazy.isInitialized()) return
    val catalog = liveCatalogRepositoryLazy.value.catalogFlow.value
    if (catalog.items.isEmpty()) return
    pendingHideSweepJob?.cancel()
    pendingHideSweepJob = maintenanceScope.launch {
      delay(CacheBudgetRules.HIDE_SWEEP_DELAY_MS)
      cacheMaintainer.requestHideSweep()
      runCatching { cacheMaintainer.runMaintenanceIfDue(catalog = catalog, isTrailerActive = { true }) }
    }
  }

  companion object {
    @Volatile
    private var instance: FrameAppGraph? = null

    fun getIfInitialized(): FrameAppGraph? = instance

    fun get(context: Context): FrameAppGraph {
      return instance ?: synchronized(this) {
        instance ?: run {
          val t0 = SystemClock.elapsedRealtime()
          val built = FrameAppGraph(context.applicationContext)
          if (BuildConfig.DEBUG) {
            Log.i("FramePerf", "FrameAppGraph.init tookMs=${SystemClock.elapsedRealtime() - t0}")
          }
          built
        }.also { instance = it }
      }
    }
  }
}
