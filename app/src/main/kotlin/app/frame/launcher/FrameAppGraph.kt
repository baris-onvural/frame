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
import app.frame.launcher.ui.backdrop.BackdropManager
import app.frame.launcher.ui.stage.ClearLogoManager
import app.frame.launcher.ui.stage.DrawerArtManager
import app.frame.launcher.wake.FrameWakeController
import io.ktor.client.HttpClient
import io.ktor.client.engine.android.Android
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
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
  val wakeController: FrameWakeController by lazy { FrameWakeController(appContext) }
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

  /**
   * §11.6 Graduated RAM trim invoked from `FrameApplication.onTrimMemory` / `onLowMemory`.
   * Only touches already-initialized singletons so memory pressure never triggers lazy init.
   */
  fun trimMemory(level: Int) {
    val action = CacheBudgetRules.resolveRamTrimAction(level)
    if (action == CacheBudgetRules.RamTrimAction.NONE) return
    if (backdropManagerLazy.isInitialized()) backdropManagerLazy.value.trimMemory(action)
    if (clearLogoManagerLazy.isInitialized()) clearLogoManagerLazy.value.trimMemory(action)
    if (drawerArtManagerLazy.isInitialized()) drawerArtManagerLazy.value.trimMemory(action)
    if (logoAnalyzerLazy.isInitialized()) logoAnalyzerLazy.value.trimMemory(action)
    if (cinemaZoneAnalyzerLazy.isInitialized()) cinemaZoneAnalyzerLazy.value.trimMemory(action)
    Log.i(CacheBudgetRules.TAG, "trimMemory level=$level action=$action")
    if (level == CacheBudgetRules.TRIM_UI_HIDDEN) sweepDiskCacheOnHide()
  }

  /**
   * §11.6 Frame left the foreground (an app opened, or the screensaver started): bring the disk
   * cache back within budget while the user is away. WebView caches are left alone here because a
   * deferred trailer WebView may still exist.
   */
  private fun sweepDiskCacheOnHide() {
    if (!liveCatalogRepositoryLazy.isInitialized()) return
    val catalog = liveCatalogRepositoryLazy.value.catalogFlow.value
    if (catalog.items.isEmpty()) return
    cacheMaintainer.requestSweep()
    maintenanceScope.launch {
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
