package app.frame.launcher.ui.stage

import android.content.Context
import android.content.Intent
import android.content.res.Resources
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import app.frame.launcher.FrameAppGraph
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateSetOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.frame.launcher.R
import app.frame.launcher.data.AppLocation
import app.frame.launcher.data.FramePreferences
import app.frame.launcher.data.NetworkMonitor
import app.frame.launcher.data.PersistedFrameState
import app.frame.launcher.data.ProviderMapRepository
import app.frame.launcher.data.SetupLanguageChoices
import app.frame.launcher.data.SystemBandAction
import app.frame.launcher.data.SystemBandItem
import app.frame.launcher.data.SystemTarget
import app.frame.launcher.data.SystemTargetResolver
import app.frame.launcher.data.TmdbImages
import app.frame.launcher.data.live.LiveCatalogRepository
import app.frame.launcher.data.model.AppEntry
import app.frame.launcher.data.model.LiveCatalog
import app.frame.launcher.data.model.MediaItem
import app.frame.launcher.data.trakt.TraktCacheSnapshot
import app.frame.launcher.data.trakt.TraktClient
import app.frame.launcher.domain.rules.SearchKeyToken
import app.frame.launcher.domain.rules.ButtonWidthMeasurer
import app.frame.launcher.domain.rules.CinemaDriftTracker
import app.frame.launcher.domain.rules.CinemaSequenceRules
import app.frame.launcher.domain.rules.CinemaZoneAnalyzer
import app.frame.launcher.domain.rules.CinemaZonePlacement
import app.frame.launcher.domain.rules.ContentMenuAction
import app.frame.launcher.domain.rules.ContentMenuOption
import app.frame.launcher.domain.rules.ContentMenuRules
import app.frame.launcher.domain.rules.DesignRect
import app.frame.launcher.domain.rules.DockFrameHoldRules
import app.frame.launcher.domain.rules.DockFrameTarget
import app.frame.launcher.domain.rules.DockOrderRules
import app.frame.launcher.domain.rules.DriftOffset
import app.frame.launcher.domain.rules.FramePanelRules
import app.frame.launcher.domain.rules.FramePanelSection
import app.frame.launcher.domain.rules.LiveDataRules
import app.frame.launcher.domain.rules.LocalUiLanguage
import app.frame.launcher.domain.rules.LogoAnalyzer
import app.frame.launcher.domain.rules.LogoProfile
import app.frame.launcher.domain.rules.OwnImageCinemaRules
import app.frame.launcher.domain.rules.OwnImageDipRules
import app.frame.launcher.domain.rules.WatchedSequenceTracker
import app.frame.launcher.domain.rules.localeForLanguageTag
import app.frame.launcher.ui.backdrop.BackdropDipObserver
import app.frame.launcher.ui.backdrop.BackdropManager
import app.frame.launcher.ui.backdrop.BackdropWindowRules
import app.frame.launcher.ui.backdrop.OwnImageAssets
import app.frame.launcher.ui.components.CastPanelPerson
import app.frame.launcher.ui.components.MenuAnchorRect
import app.frame.launcher.ui.components.NoticeData
import app.frame.launcher.ui.components.buildCastPanelPeople
import app.frame.launcher.ui.onboarding.SetupStepId
import app.frame.launcher.ui.theme.FrameMotion
import app.frame.launcher.ui.theme.pxToDp
import app.frame.launcher.ui.theme.rememberReducedMotion
import app.frame.launcher.ui.theme.runtimeSub12ScaleMultiplier
import app.frame.launcher.ui.theme.runtimeTypeScaleMultiplier
import app.frame.launcher.ui.trailer.TrailerExitRules
import app.frame.launcher.ui.trailer.TrailerPlayerController
import java.text.Collator
import java.time.Instant
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Stable
internal class StageStateHolder(
  initialContext: Context,
  initialResources: Resources,
  val coroutineScope: CoroutineScope,
  val textMeasurer: TextMeasurer,
  val density: Density,
  val fontFamilyResolver: FontFamily.Resolver,
  val layoutDirection: LayoutDirection,
  val framePreferences: FramePreferences,
  val networkMonitor: NetworkMonitor,
  val providerMapRepository: ProviderMapRepository,
  val systemTargetResolver: SystemTargetResolver,
  val logoAnalyzer: LogoAnalyzer,
  val cinemaZoneAnalyzer: CinemaZoneAnalyzer,
  val backdropManager: BackdropManager,
  val clearLogoManager: ClearLogoManager,
  val liveCatalogRepository: LiveCatalogRepository,
  val traktClient: TraktClient,
  val hasTvListingsPermission: () -> Boolean,
  val onRequestVoiceSearch: (Locale, (String) -> Unit) -> Unit = { _, _ -> },
  val onboardingHostState: OnboardingHostState,
  val rootFocusRequester: FocusRequester,
  val drawerArtManager: DrawerArtManager,
  val trailerPlayerController: TrailerPlayerController,
  initialHasCachedContent: Boolean,
  initialLiveCatalog: LiveCatalog,
  initialActivityResumed: Boolean,
) {
  var context: Context by mutableStateOf(initialContext)
  var resources: Resources by mutableStateOf(initialResources)
  var uiLanguage: String by mutableStateOf("en")
  var currentLocale: Locale = Locale.ENGLISH
  var reducedMotion: Boolean = false
  var runtimeScale: Float = 1f
  var runtimeSub12: Float = 1f
  var bump12Px: Float = 12f
  var windowFocusToken: Int = 0
  var fallbackMenuKeyToken: Int = 0
  var activityInteractionSeq: Int = 0
  var liveCatalog: LiveCatalog = initialLiveCatalog
  var persistedState: PersistedFrameState = PersistedFrameState()
  var isDeviceOnline: Boolean = true
  var backdropCacheVersion: Int = 0

  var hasCachedContent by mutableStateOf(initialHasCachedContent)
  var debugErrState by mutableStateOf(DebugErrState.NONE)
  var debugTempKodiAdded by mutableStateOf(false)
  var debugErrSavedView by mutableStateOf<SavedPreErrView?>(null)
  var networkRefreshToken by mutableIntStateOf(0)
  var debugRegionRevision by mutableIntStateOf(0)
  val appsById = mutableStateMapOf<String, AppEntry>()
  var appsCatalogVersion by mutableIntStateOf(0)

  var traktSnapshot by mutableStateOf(liveCatalogRepository.readTraktSnapshot())
  val watchlistOverrides = mutableStateMapOf<String, Boolean>()
  val episodeOverrides = mutableStateMapOf<Int, Pair<Int, Int>>()
  val reasonOverrides = mutableStateMapOf<String, String>()
  val watchedOverlayIds = mutableStateMapOf<String, Boolean>()
  val watchedTracker = WatchedSequenceTracker()
  var homeOrderIds by mutableStateOf(initialLiveCatalog.homeItemIds)
  val channelOrderMap = mutableStateMapOf<String, List<String>>()
  var orderRevision by mutableIntStateOf(0)
  var syncedCatalogGenMs by mutableLongStateOf(-1L)
  var syncedCatalogLangSig by mutableStateOf("")
  var syncedCatalogRevision by mutableLongStateOf(-1L)

  var prefsHydrated by mutableStateOf(false)
  var holdDevelopForHomeRise by mutableStateOf(onboardingHostState.homeRisePending)
  val homeRiseAlpha = Animatable(if (onboardingHostState.homeRisePending) 0f else 1f)
  var visibleAppIds by mutableStateOf<List<String>>(emptyList())
  val appLocationsByPkg = mutableStateMapOf<String, AppLocation>()
  val savedDockPositionsByPkg = mutableStateMapOf<String, Int>()
  var discoveredLeanbackIds by mutableStateOf<Set<String>>(emptySet())
  val hidingAppIds = mutableStateMapOf<String, Boolean>()
  val restoringAppIds = mutableStateMapOf<String, Boolean>()
  val newlyAddedAppIds = mutableStateMapOf<String, Boolean>()
  var demoAppCursor by mutableIntStateOf(0)

  val infoBump = BumpDriver()
  val dockBarBump = BumpDriver()
  val dockItemBump = BumpDriver()
  val contextMenuBump = BumpDriver()
  val contentMenuBump = BumpDriver()
  val castBump = BumpDriver()
  val drawerMenuBump = BumpDriver()
  val systemBandBump = BumpDriver()
  val systemItemBump = BumpDriver()
  val appsTileBump = BumpDriver()
  val searchKeyboardRowBump = BumpDriver()
  val searchKeyBump = BumpDriver()
  val searchEmptyBump = BumpDriver()
  val searchRailBump = BumpDriver()
  val searchCardBump = BumpDriver()

  var systemItems by mutableStateOf(emptyList<SystemBandItem>())

  var browseArea by mutableStateOf(BrowseArea.HOME)
  var homeIndex by mutableIntStateOf(0)
  var channelApp by mutableStateOf<AppEntry?>(null)
  var channelIndex by mutableIntStateOf(0)

  var dockOpen by mutableStateOf(false)
  var dockIndex by mutableIntStateOf(0)
  var dockPreviewSubIndex by mutableIntStateOf(0)
  var dockMoving by mutableStateOf(false)
  var preMoveVisibleAppIds by mutableStateOf<List<String>?>(null)
  var dockHoldActive by mutableStateOf(false)

  var contextMenuApp by mutableStateOf<AppEntry?>(null)
  var contextMenuIndex by mutableIntStateOf(0)

  var systemBandOpen by mutableStateOf(false)
  var framePanelOpen by mutableStateOf(false)
  var framePanelIndex by mutableIntStateOf(0)
  var frameAboutOpen by mutableStateOf(false)
  var frameHiddenAppsOpen by mutableStateOf(false)
  var frameHiddenAppsIndex by mutableIntStateOf(0)
  var hasTvPermission by mutableStateOf(hasTvListingsPermission())
  var hasHomeOverride by mutableStateOf(
    app.frame.launcher.home.FrameHomeAccessibilityService.isHomeOverrideActive(context),
  )
  var systemIndex by mutableIntStateOf(0)

  var appsModalOpen by mutableStateOf(false)
  var appsModalIndex by mutableIntStateOf(0)
  var appsOpenedFromDock by mutableStateOf(false)
  var appsIntroToken by mutableIntStateOf(0)
  var appsHoldActive by mutableStateOf(false)
  var drawerMenuApp by mutableStateOf<AppEntry?>(null)
  var drawerMenuIndex by mutableIntStateOf(0)
  val drawerCardBoundsMap = mutableStateMapOf<Int, DrawerCardBounds>()

  var searchOpen by mutableStateOf(false)
  var searchScopeApp by mutableStateOf<AppEntry?>(null)
  var searchQuery by mutableStateOf("")
  var searchZone by mutableStateOf(SearchZone.KEYBOARD)
  var searchKeyIndex by mutableIntStateOf(0)
  var searchResultIndex by mutableIntStateOf(0)
  var searchResultHoldActive by mutableStateOf(false)

  var contentMenuItem by mutableStateOf<MediaItem?>(null)
  var contentMenuIndex by mutableIntStateOf(0)
  var actionButtonAnchor by mutableStateOf<MenuAnchorRect?>(null)

  var castPanelItem by mutableStateOf<MediaItem?>(null)
  var castSelectedIndex by mutableIntStateOf(0)
  var savedCastItemForSearch by mutableStateOf<MediaItem?>(null)
  var savedCastIndexForSearch by mutableIntStateOf(0)

  var searchPersonId by mutableStateOf<Int?>(null)
  var searchPersonName by mutableStateOf<String?>(null)
  var searchPersonLoading by mutableStateOf(false)
  var searchPersonResults by mutableStateOf<List<MediaItem>>(emptyList())
  var searchPersonNotInApps by mutableStateOf<Set<String>>(emptySet())
  var searchPersonHasMoreMovies by mutableStateOf(false)
  var searchPersonNextMoviePage by mutableIntStateOf(2)
  var searchPersonLoadingMoreMovies by mutableStateOf(false)
  var searchPersonJob by mutableStateOf<Job?>(null)
  val searchPersonEnrichedIds = mutableStateMapOf<String, Boolean>()
  var returnToCastOnSearchClose by mutableStateOf(false)
  var returnToTextSearchOnPersonBack by mutableStateOf(false)
  var savedSearchForCinemaReturn by mutableStateOf(false)
  var skipNextTextSearchRefresh by mutableStateOf(false)
  var lastTextSearchQuery: String = ""
  var lastTextSearchScopeId: String? = null
  var lastTextSearchLanguage: String = ""

  var searchTmdbEntries by mutableStateOf<List<app.frame.launcher.domain.rules.SearchRules.TmdbSearchEntry>>(emptyList())
  var searchTmdbNotInApps by mutableStateOf<Set<String>>(emptySet())
  var searchTmdbLoading by mutableStateOf(false)
  val searchTmdbEnrichedIds = mutableStateMapOf<String, Boolean>()

  var cinemaMode by mutableStateOf(false)
  /** §8.16 cinema layer composed invisibly under the playing trailer; loops stay off (see CinemaPrecomposeRules). */
  var cinemaPrecomposed by mutableStateOf(false)
  val cinemaLayerOn: Boolean get() = CinemaPrecomposeRules.layerOn(cinemaMode, cinemaPrecomposed)
  val cinemaSnapped: Boolean get() = CinemaPrecomposeRules.snapped(trailerExitSnap, cinemaPrecomposed)
  var cinemaOnNowRedirect by mutableStateOf(false)
  val cinemaDriftTracker = CinemaDriftTracker()
  var cinemaDriftOffset by mutableStateOf(DriftOffset(0f, 0f))
  var zoneDebug by mutableStateOf(false)
  var dockLogoMode by mutableStateOf(DockLogoMode.COLOR_AUTO)

  var activeNotice by mutableStateOf<NoticeData?>(null)
  var nextNoticeSeq by mutableLongStateOf(0L)
  var debugToastMessage by mutableStateOf<String?>(null)
  var brandMarkReplayKey by mutableIntStateOf(1)
  var buttonCornerReplayKey by mutableIntStateOf(1)
  val cinemaIdleTracker = CinemaIdleTracker()
  var idleInteractionSeq by mutableLongStateOf(0L)

  var homeTrailerHoldActive by mutableStateOf(false)
  var homeTrailerPlaying by mutableStateOf(false)
  var searchTrailerPlaying by mutableStateOf(false)
  var trailerPlayerItem by mutableStateOf<MediaItem?>(null)
  var trailerPlayerFromSearch by mutableStateOf(false)
  var activityResumed by mutableStateOf(initialActivityResumed)

  var cinemaReturning by mutableStateOf(false)
  var trailerExitSnap by mutableStateOf(false)
  var suppressReturnHold by mutableStateOf(false)
  var readyBackdropPath by mutableStateOf("")
  var sessionFirstInfoSettled by mutableStateOf(false)
  val backdropDip = BackdropDipObserver()
  var firstFrameDrawn by mutableStateOf(false)

  var cinemaReady by mutableStateOf(false)
  var displayedCinemaFrame by mutableStateOf<DisplayedCinemaFrame?>(null)
  val dockItemBoundsMap = mutableStateMapOf<String, MenuAnchorRect>()

  var holdJob by mutableStateOf<Job?>(null)
  var longPressJob by mutableStateOf<Job?>(null)
  var trailerExitJob by mutableStateOf<Job?>(null)
  var isScrubbing by mutableStateOf(false)

  val logoProfiles = mutableStateMapOf<String, LogoProfile>()
  /** §9.1: ids whose logo analysis concluded with no logo; text is drawn only for these. */
  val logoNoneIds = mutableStateSetOf<String>()
  var priorityLogosReady by mutableStateOf(false)
  val cinemaPlacements = mutableStateMapOf<String, CinemaZonePlacement>()

  var clockText by mutableStateOf("")
  var dateText by mutableStateOf("")
  var settledBackdropPath by mutableStateOf("")
  var activeClearLogoPair by mutableStateOf<ClearLogoPair?>(null)
  var syncTriggered by mutableStateOf(false)
  var prevEffectiveOffline by mutableStateOf(false)
  val bToNormalAnim = Animatable(1f)
  var isBToNormalTransitioning by mutableStateOf(false)
  var prevBInternetForTransition by mutableStateOf(false)
  var prevCinemaMode by mutableStateOf(false)
  var rootHasFocus by mutableStateOf(false)
  var activeOwnImageAssets by mutableStateOf<OwnImageAssets?>(null)
  var displayedOwn by mutableStateOf<Pair<String, OwnImageAssets>?>(null)
  var committedDockFrame by mutableStateOf<DockFrameTarget?>(null)
  var dockPreloadVersion by mutableIntStateOf(0)
  var failedDockTargetKey by mutableStateOf<String?>(null)
  var onLockedButtonWidthMeasured: (Dp) -> Unit = {}

  val traktConnected: Boolean
    get() = persistedState.hasTraktSession && traktClient.isConfigured

  fun isDockEligibleByRule(
    packageName: String,
    selectedPlatforms: Set<String>? = persistedState.selectedPlatformIds?.toSet(),
  ): Boolean {
    val entry = providerMapRepository.byPackage[packageName] ?: return false
    if (!entry.hasLogo && !entry.aggregator) return false
    if (entry.isSetupPlatform && selectedPlatforms != null) {
      return entry.id in selectedPlatforms
    }
    return entry.isListedIn(liveCatalog.regionProviderPriorities) ||
      entry.hasLogo
  }

  fun persistAppOrder(
    newVisibleIds: List<String> = visibleAppIds,
    newLocations: Map<String, AppLocation> = appLocationsByPkg.toMap(),
    newSavedPos: Map<String, Int> = savedDockPositionsByPkg.toMap(),
  ) {
    coroutineScope.launch {
      framePreferences.saveAppState(
        visibleIds = newVisibleIds,
        appLocations = newLocations,
        savedDockPositions = newSavedPos,
      )
    }
  }

  fun traktMediaTypeFor(item: MediaItem): String =
    if (LiveDataRules.normalizeKind(item.kind) == LiveDataRules.KIND_SERIES) "tv" else "movie"

  fun watchlistKeyFor(item: MediaItem): String? {
    val tmdbId = item.tmdbId ?: return null
    return "${traktMediaTypeFor(item)}:$tmdbId"
  }

  fun isItemWatchlisted(item: MediaItem): Boolean {
    val key = watchlistKeyFor(item) ?: return false
    watchlistOverrides[key]?.let { return it }
    val normType = traktMediaTypeFor(item)
    val tmdbId = item.tmdbId ?: return false
    return traktSnapshot.watchlist.any { it.mediaType == normType && it.tmdbId == tmdbId }
  }

  fun nextEpisodeFor(item: MediaItem): Pair<Int, Int> {
    val tmdbId = item.tmdbId
    if (tmdbId != null) {
      episodeOverrides[tmdbId]?.let { return it }
      traktSnapshot.showProgress[tmdbId]?.let { prog ->
        return (prog.nextSeason ?: 1).coerceAtLeast(1) to (prog.nextEpisode ?: 1).coerceAtLeast(1)
      }
    }
    return (item.nextSeason ?: 1).coerceAtLeast(1) to (item.nextEpisode ?: 1).coerceAtLeast(1)
  }

  fun resolveEffectiveItem(item: MediaItem?, netflixThirdItemId: String?): MediaItem? {
    if (item == null) return null
    if ((debugErrState == DebugErrState.C || debugErrState == DebugErrState.CPOSTER) &&
      item.id == netflixThirdItemId
    ) {
      return item.copy(
        tmdbMatched = false,
        ownImageUrl = if (item.backdropPath.isNotBlank()) TmdbImages.url(item.backdropPath, "w1280") else item.ownImageUrl,
        ownImageCropAspectRatio = if (debugErrState == DebugErrState.CPOSTER) 2f / 3f else null,
        logoPath = null,
        englishTitle = null,
        genre = "",
        dur = "",
        progress = null,
        leftText = null,
        live = false,
      )
    }
    val epOverride = item.tmdbId?.let { episodeOverrides[it] }
    val reasonOverride = reasonOverrides[item.id]
    return if (epOverride != null || reasonOverride != null) {
      item.copy(
        nextSeason = epOverride?.first ?: item.nextSeason,
        nextEpisode = epOverride?.second ?: item.nextEpisode,
        homeReason = reasonOverride ?: item.homeReason,
      )
    } else {
      item
    }
  }

  fun showNotice(message: String) {
    nextNoticeSeq += 1L
    activeNotice = NoticeData.Info(id = nextNoticeSeq, message = message)
  }

  fun showUndoNotice(message: String, onUndo: () -> Unit) {
    nextNoticeSeq += 1L
    activeNotice = NoticeData.Undo(
      id = nextNoticeSeq,
      message = message,
      onUndo = onUndo,
    )
  }

  fun recordUserInteraction() {
    idleInteractionSeq = cinemaIdleTracker.markInteraction()
  }

  fun prioritizeDockApp(appId: String?) {
    if (!appId.isNullOrBlank()) {
      liveCatalogRepository.prepQueue.prioritize(appId)
    }
  }

  fun prioritizeRowItems(itemIds: List<String>, startIndex: Int = 0) {
    if (itemIds.isEmpty()) return
    val idx = startIndex.coerceIn(0, itemIds.lastIndex)
    val ordered = if (idx == 0) itemIds else itemIds.drop(idx) + itemIds.take(idx)
    liveCatalogRepository.prepQueue.prioritize(ordered)
  }

  fun redirectActiveSequenceToNow() {
    cinemaOnNowRedirect = true
    browseArea = BrowseArea.HOME
    channelApp = null
    dockOpen = false
  }

  fun openStoreForPackage(packageName: String, appName: String) {
    val marketIntent = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$packageName"))
      .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    if (runCatching { context.startActivity(marketIntent); true }.getOrDefault(false)) return
    val webIntent = Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$packageName"))
      .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    if (runCatching { context.startActivity(webIntent); true }.getOrDefault(false)) return
    showNotice(resources.getString(R.string.status_store_open_failed, appName))
  }

  fun launchAppPackage(app: AppEntry) {
    if (!app.installed && !isPackageInstalled(context, app.packageName)) {
      openStoreForPackage(app.packageName, app.name)
      return
    }
    val intent = context.packageManager.getLeanbackLaunchIntentForPackage(app.packageName)
      ?: context.packageManager.getLaunchIntentForPackage(app.packageName)
    if (intent != null) {
      val ok = runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true }.getOrDefault(false)
      if (ok) {
        FrameAppGraph.getIfInitialized()?.telemetry?.logEvent(
          "app_launched",
          mapOf("platform_id" to app.id),
        )
        return
      }
    }
    openStoreForPackage(app.packageName, app.name)
  }

  fun launchTrailer(item: MediaItem, fromSearch: Boolean = searchOpen): Boolean {
    val key = item.trailerKey?.trim()
    if (key.isNullOrEmpty()) return false
    trailerPlayerFromSearch = fromSearch
    if (fromSearch) {
      searchTrailerPlaying = true
    } else {
      homeTrailerPlaying = true
    }
    trailerPlayerItem = item
    return true
  }

  fun closeTrailerPlayer() {
    trailerExitJob?.cancel()
    trailerExitJob = null
    trailerPlayerController.finishExit()
    cinemaPrecomposed = false
    trailerExitSnap = false
    trailerPlayerItem = null
    homeTrailerPlaying = false
    searchTrailerPlaying = false
    trailerPlayerFromSearch = false
    runCatching { rootFocusRequester.requestFocus() }
  }

  fun trailerUnavailable(@Suppress("UNUSED_PARAMETER") item: MediaItem) {
    closeTrailerPlayer()
    showNotice(resources.getString(R.string.notice_trailer_unavailable))
  }

  fun launchMediaItem(
    item: MediaItem,
    visibleApps: List<AppEntry>,
    overrideApp: AppEntry? = null,
  ) {
    val targetApp = overrideApp ?: resolvePrimaryApp(item, visibleApps)
    val installed = targetApp != null && (targetApp.installed || isPackageInstalled(context, targetApp.packageName))
    if (targetApp != null && !installed) {
      openStoreForPackage(targetApp.packageName, targetApp.name)
      return
    }
    val link = item.link
    if (link.startsWith("intent:", ignoreCase = true)) {
      val parsed = runCatching { Intent.parseUri(link, Intent.URI_INTENT_SCHEME) }.getOrNull()
      if (parsed != null) {
        val forbiddenUriFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION or
          Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
          Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
          Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
        parsed.flags = (parsed.flags and forbiddenUriFlags.inv()) or Intent.FLAG_ACTIVITY_NEW_TASK
        parsed.selector = null
        val ownPkg = context.packageName
        if (parsed.component?.packageName != ownPkg && parsed.`package` != ownPkg) {
          if (parsed.`package`.isNullOrBlank() && parsed.component == null && targetApp != null && installed) {
            parsed.setPackage(targetApp.packageName)
          }
          val resolved = runCatching { parsed.resolveActivity(context.packageManager) }.getOrNull()
          if (resolved != null && resolved.packageName != ownPkg) {
            if (runCatching { context.startActivity(parsed); true }.getOrDefault(false)) {
              targetApp?.id?.let { platformId ->
                FrameAppGraph.getIfInitialized()?.telemetry?.logEvent(
                  "app_launched",
                  mapOf("platform_id" to platformId),
                )
              }
              return
            }
          }
        }
      }
    } else if (link.isNotBlank() && !link.contains("themoviedb.org", ignoreCase = true)) {
      val viewIntent = Intent(Intent.ACTION_VIEW, Uri.parse(link)).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (targetApp != null && installed) {
          setPackage(targetApp.packageName)
        }
      }
      if (runCatching { context.startActivity(viewIntent); true }.getOrDefault(false)) return
    }
    if (targetApp != null && installed) {
      val launchIntent = context.packageManager.getLeanbackLaunchIntentForPackage(targetApp.packageName)
        ?: context.packageManager.getLaunchIntentForPackage(targetApp.packageName)
      if (launchIntent != null && runCatching {
          context.startActivity(launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
          true
        }.getOrDefault(false)
      ) {
        return
      }
    }
    if (link.isNotBlank()) {
      val fallbackView = Intent(Intent.ACTION_VIEW, Uri.parse(link)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      if (runCatching { context.startActivity(fallbackView); true }.getOrDefault(false)) return
    }
    showNotice(resources.getString(R.string.status_app_open_failed, targetApp?.name ?: item.title))
  }

  fun flushPendingWatchedRemoval() {
    if (watchedTracker.pendingItemId == null) return
    val visibleId = if (browseArea == BrowseArea.CHANNEL && channelApp != null) {
      val list = channelOrderMap[channelApp!!.id] ?: channelApp!!.itemIds
      list.getOrNull(channelIndex.coerceIn(0, (list.size - 1).coerceAtLeast(0)))
    } else {
      homeOrderIds.getOrNull(homeIndex.coerceIn(0, (homeOrderIds.size - 1).coerceAtLeast(0)))
    }
    if (visibleId == watchedTracker.pendingItemId) return
    val hList = homeOrderIds.toMutableList()
    val cMap = linkedMapOf<String, MutableList<String>>()
    channelOrderMap.forEach { (k, v) -> cMap[k] = v.toMutableList() }
    val (newHome, newChan) = watchedTracker.flushIfLeft(
      currentVisibleItemId = visibleId,
      homeIds = hList,
      homeIndex = homeIndex,
      channelsByApp = cMap,
      activeChannelAppId = channelApp?.id,
      channelIndex = channelIndex,
    )
    homeOrderIds = hList
    cMap.forEach { (k, v) -> channelOrderMap[k] = v }
    homeIndex = newHome
    channelIndex = newChan
    orderRevision++
  }

  fun buildContentMenuOptions(item: MediaItem?): List<ContentMenuOption> {
    if (item == null || !ContentMenuRules.isFilmOrSeries(item)) return emptyList()
    val (nextSeason, nextEpisode) = nextEpisodeFor(item)
    return ContentMenuRules.buildOptions(
      item = item,
      traktConnected = traktConnected,
      isWatchlisted = isItemWatchlisted(item),
      nextSeason = nextSeason,
      nextEpisode = nextEpisode,
      labels = ContentMenuRules.labelsFromResources(resources),
    )
  }

  fun castPeopleFor(item: MediaItem?): List<CastPanelPerson> {
    if (item == null) return emptyList()
    return buildCastPanelPeople(
      item = item,
      directorRole = resources.getString(R.string.cast_role_director),
      creatorRole = resources.getString(R.string.cast_role_creator),
      castRole = resources.getString(R.string.cast_role_cast),
    )
  }

  fun executeContentMenuAction(
    item: MediaItem,
    action: ContentMenuAction,
  ) {
    contentMenuItem = null
    when (action) {
      ContentMenuAction.TRAILER -> launchTrailer(item)
      ContentMenuAction.CAST_CREW -> {
        castPanelItem = item
        castSelectedIndex = 0
        FrameAppGraph.getIfInitialized()?.telemetry?.logEvent("cast_panel_opened")
      }
      ContentMenuAction.WATCHLIST_ADD, ContentMenuAction.WATCHLIST_REMOVE ->
        executeWatchlistAction(item, add = action == ContentMenuAction.WATCHLIST_ADD)
      ContentMenuAction.MARK_WATCHED, ContentMenuAction.WHOLE_SERIES_WATCHED ->
        executeMarkWatchedAction(item, isSeries = action == ContentMenuAction.WHOLE_SERIES_WATCHED)
      ContentMenuAction.EPISODE_WATCHED ->
        executeEpisodeWatchedAction(item)
    }
  }

  private fun executeWatchlistAction(item: MediaItem, add: Boolean) {
    val tmdbId = item.tmdbId ?: return
    val normType = traktMediaTypeFor(item)
    val wlKey = "$normType:$tmdbId"
    val nowIso = Instant.now().toString()
    val prevSnap = liveCatalogRepository.readTraktSnapshot()
    val prevCatalog = liveCatalogRepository.catalogFlow.value
    val prevWlOverride = watchlistOverrides[wlKey]
    val prevReasonOverride = reasonOverrides[item.id]

    watchlistOverrides[wlKey] = add
    if (add && item.progress == null) {
      reasonOverrides[item.id] = LiveDataRules.REASON_WATCHLIST
    } else if (!add && (reasonOverrides[item.id] ?: item.homeReason) == LiveDataRules.REASON_WATCHLIST) {
      reasonOverrides[item.id] = LiveDataRules.REASON_PICK
    }
    traktSnapshot = liveCatalogRepository.markTraktWatchlistCache(
      mediaType = normType,
      tmdbId = tmdbId,
      title = item.title,
      watchlisted = add,
      nowIso = nowIso,
    )
    liveCatalogRepository.applyLocalCatalogMutation { cat ->
      val nextReason = if (add && item.progress == null) {
        LiveDataRules.REASON_WATCHLIST
      } else if (!add && item.homeReason == LiveDataRules.REASON_WATCHLIST) {
        LiveDataRules.REASON_PICK
      } else {
        item.homeReason
      }
      cat.copy(
        items = cat.items.map { existing ->
          if (existing.id == item.id) existing.copy(homeReason = nextReason) else existing
        },
      )
    }
    showNotice(resources.getString(if (add) R.string.notice_watchlist_added else R.string.notice_watchlist_removed))

    coroutineScope.launch {
      val ok = liveCatalogRepository.executeTraktWrite { token ->
        if (add) {
          traktClient.addToWatchlist(token, normType, tmdbId)
        } else {
          traktClient.removeFromWatchlist(token, normType, tmdbId)
        }
      }
      if (!ok) {
        if (prevWlOverride == null) watchlistOverrides.remove(wlKey) else watchlistOverrides[wlKey] = prevWlOverride
        if (prevReasonOverride == null) reasonOverrides.remove(item.id) else reasonOverrides[item.id] = prevReasonOverride
        liveCatalogRepository.restoreTraktSnapshot(prevSnap)
        traktSnapshot = prevSnap
        liveCatalogRepository.applyLocalCatalogMutation { prevCatalog }
        showNotice(resources.getString(R.string.notice_trakt_error))
      }
    }
  }

  private fun executeMarkWatchedAction(item: MediaItem, isSeries: Boolean) {
    val tmdbId = item.tmdbId ?: return
    val nowIso = Instant.now().toString()
    val prevSnap = liveCatalogRepository.readTraktSnapshot()
    val prevCatalog = liveCatalogRepository.catalogFlow.value

    watchedOverlayIds[item.id] = true
    watchedTracker.markPending(item.id)
    traktSnapshot = if (isSeries) {
      liveCatalogRepository.markTraktShowWholeWatchedCache(tmdbId, item.title, nowIso)
    } else {
      liveCatalogRepository.markTraktMovieWatchedCache(tmdbId, item.title, nowIso)
    }
    liveCatalogRepository.applyLocalCatalogMutation { cat ->
      val watchNextMatches = cat.items
        .filter { it.tmdbId == tmdbId && LiveDataRules.normalizeReason(it.homeReason) == LiveDataRules.REASON_WATCH_NEXT }
        .map { it.id }
        .toSet()
      val removedIds = watchNextMatches + item.id
      cat.copy(
        homeItemIds = cat.homeItemIds.filterNot { it in removedIds },
        apps = cat.apps.map { app -> app.copy(itemIds = app.itemIds.filterNot { it in removedIds }) },
      )
    }

    val undoMsg = resources.getString(
      if (isSeries) R.string.notice_whole_series_watched else R.string.notice_marked_watched,
    )
    fun revertUiAndLocal() {
      watchedOverlayIds.remove(item.id)
      val hList = homeOrderIds.toMutableList()
      val cMap = linkedMapOf<String, MutableList<String>>()
      channelOrderMap.forEach { (k, v) -> cMap[k] = v.toMutableList() }
      val (newHome, newChan) = watchedTracker.undo(
        itemId = item.id,
        homeIds = hList,
        homeIndex = homeIndex,
        channelsByApp = cMap,
        activeChannelAppId = channelApp?.id,
        channelIndex = channelIndex,
      )
      homeOrderIds = hList
      cMap.forEach { (k, v) -> channelOrderMap[k] = v }
      homeIndex = newHome
      channelIndex = newChan
      orderRevision++
      liveCatalogRepository.restoreTraktSnapshot(prevSnap)
      traktSnapshot = prevSnap
      liveCatalogRepository.applyLocalCatalogMutation { prevCatalog }
    }

    showUndoNotice(undoMsg) {
      revertUiAndLocal()
      coroutineScope.launch {
        val undoOk = liveCatalogRepository.executeTraktWrite { token ->
          if (isSeries) {
            traktClient.removeShowFromHistory(token, tmdbId)
          } else {
            traktClient.removeMovieFromHistory(token, tmdbId)
          }
        }
        if (!undoOk) {
          showNotice(resources.getString(R.string.notice_trakt_error))
        }
      }
    }

    coroutineScope.launch {
      val ok = liveCatalogRepository.executeTraktWrite { token ->
        if (isSeries) {
          traktClient.addShowToHistory(token, tmdbId, nowIso)
        } else {
          traktClient.addMovieToHistory(token, tmdbId, nowIso)
        }
      }
      if (!ok) {
        activeNotice = null
        revertUiAndLocal()
        showNotice(resources.getString(R.string.notice_trakt_error))
      }
    }
  }

  private fun executeEpisodeWatchedAction(item: MediaItem) {
    val tmdbId = item.tmdbId ?: return
    val (s, e) = nextEpisodeFor(item)
    val nextEp = e + 1
    val nowIso = Instant.now().toString()
    val prevSnap = liveCatalogRepository.readTraktSnapshot()
    val prevCatalog = liveCatalogRepository.catalogFlow.value
    val prevEpOverride = episodeOverrides[tmdbId]

    episodeOverrides[tmdbId] = s to nextEp
    traktSnapshot = liveCatalogRepository.markTraktEpisodeWatchedCache(
      tmdbId = tmdbId,
      nextSeason = s,
      nextEpisode = nextEp,
      nowIso = nowIso,
    )
    liveCatalogRepository.applyLocalCatalogMutation { cat ->
      cat.copy(
        items = cat.items.map { existing ->
          if (existing.tmdbId == tmdbId) {
            existing.copy(nextSeason = s, nextEpisode = nextEp)
          } else {
            existing
          }
        },
      )
    }

    fun revertEpisodeUiAndLocal() {
      if (prevEpOverride == null) {
        episodeOverrides.remove(tmdbId)
      } else {
        episodeOverrides[tmdbId] = prevEpOverride
      }
      liveCatalogRepository.restoreTraktSnapshot(prevSnap)
      traktSnapshot = prevSnap
      liveCatalogRepository.applyLocalCatalogMutation { prevCatalog }
    }

    val undoMsg = resources.getString(R.string.menu_episode_watched, s, e)
    showUndoNotice(undoMsg) {
      revertEpisodeUiAndLocal()
      coroutineScope.launch {
        val undoOk = liveCatalogRepository.executeTraktWrite { token ->
          traktClient.removeEpisodeFromHistory(token, tmdbId, s, e)
        }
        if (!undoOk) {
          showNotice(resources.getString(R.string.notice_trakt_error))
        }
      }
    }

    coroutineScope.launch {
      val ok = liveCatalogRepository.executeTraktWrite { token ->
        traktClient.addEpisodeToHistory(token, tmdbId, s, e, nowIso)
      }
      if (!ok) {
        activeNotice = null
        revertEpisodeUiAndLocal()
        showNotice(resources.getString(R.string.notice_trakt_error))
      }
    }
  }

  fun openChannelFromDock(app: AppEntry, itemsById: Map<String, MediaItem>) {
    channelApp = app
    val itemIds = channelOrderMap[app.id] ?: app.itemIds
    val items = itemIds.mapNotNull { itemsById[it] }
    channelIndex = if (items.isNotEmpty()) dockPreviewSubIndex % items.size else 0
    browseArea = BrowseArea.CHANNEL
    dockOpen = false
    flushPendingWatchedRemoval()
    buttonCornerReplayKey++
    prioritizeRowItems(items.map { it.id }, channelIndex)
    Log.i(STAGE_TAG, "Morph §10.2 Dock->Channel app=${app.id} idx=$channelIndex")
  }

  fun enterCinemaMode(
    activeReelItems: List<MediaItem>,
    currentReelItem: MediaItem?,
    homeItems: List<MediaItem> = activeReelItems,
  ) {
    if (activeReelItems.isEmpty() || currentReelItem == null) return
    val tmdbPlatformIds = CinemaSequenceRules.tmdbPlatformIds(providerMapRepository.entries)
    val activeApp = channelApp.takeIf { browseArea == BrowseArea.CHANNEL }
    if (CinemaSequenceRules.idleCinemaSource(activeApp, activeReelItems, tmdbPlatformIds) ==
      CinemaSequenceRules.IdleCinemaSource.NOW
    ) {
      val nowIdx = CinemaSequenceRules.firstCinemaFrameIndex(homeIndex, homeItems) ?: return
      redirectActiveSequenceToNow()
      homeIndex = nowIdx
    } else if (activeApp != null) {
      val chIdx = CinemaSequenceRules.firstCinemaFrameIndex(channelIndex, activeReelItems) ?: return
      channelIndex = chIdx
    } else {
      val nowIdx = CinemaSequenceRules.firstCinemaFrameIndex(homeIndex, activeReelItems) ?: return
      homeIndex = nowIdx
    }
    suppressReturnHold = false
    cinemaReturning = false
    cinemaMode = true
  }

  fun exitCinemaMode(immediate: Boolean = false) {
    if (!cinemaMode && !cinemaReturning) return
    suppressReturnHold = immediate || reducedMotion
    cinemaReturning = !suppressReturnHold
    cinemaMode = false
  }

  /**
   * §10.5 Screen-off cleanup: immediately stop any active trailer playback and leave cinema.
   */
  fun handleScreenOff() {
    trailerExitJob?.cancel()
    trailerExitJob = null
    if (trailerPlayerItem != null || homeTrailerPlaying || searchTrailerPlaying) {
      trailerPlayerController.requestClose(TrailerExitRules.CloseSource.ON_STOP) { }
      closeTrailerPlayer()
    }
    // Screen off during a Back/End exit: destroy the parked player at once.
    trailerPlayerController.finishExit()
    cinemaPrecomposed = false
    trailerExitSnap = false
    cinemaOnNowRedirect = false
    exitCinemaMode(immediate = true)
  }

  fun endTrailerWithCinemaExit(activeReelItems: List<MediaItem>, currentReelItem: MediaItem?) {
    val canExit = TrailerExitRules.runsCinemaExit(trailerPlayerFromSearch, activeReelItems.isNotEmpty(), currentReelItem != null)
    Log.i(
      STAGE_TAG,
      "Trailer end: canExit=$canExit fromSearch=$trailerPlayerFromSearch reel=${activeReelItems.size} " +
        "current=${currentReelItem?.id} stillShown=${trailerPlayerController.stillShown}",
    )
    if (!canExit) {
      Log.i(STAGE_TAG, "Trailer end -> plain close (no cinema exit)")
      closeTrailerPlayer()
      return
    }
    trailerExitJob?.cancel()
    trailerExitJob = coroutineScope.launch {
      try {
        Log.i(STAGE_TAG, "Trailer end step 1: snap cinema under the still")
        trailerExitSnap = true
        suppressReturnHold = false
        cinemaReturning = false
        cinemaMode = true
        // Already composed while the trailer played: the visual state is identical, nothing new is composed.
        cinemaPrecomposed = false
        withFrameNanos { }
        withFrameNanos { }
        trailerPlayerController.noteSnapDone()
        Log.i(STAGE_TAG, "Trailer end step 2: drop overlay, animate cinema exit")
        trailerPlayerItem = null
        homeTrailerPlaying = false
        searchTrailerPlaying = false
        trailerPlayerFromSearch = false
        trailerExitSnap = false
        exitCinemaMode()
        Log.i(STAGE_TAG, "Trailer end -> cinema exit from still")
        runCatching { rootFocusRequester.requestFocus() }
        // §8.16 Nothing heavy at the cut: the WebView is destroyed only once the cinema exit has finished.
        delay(FrameMotion.CINEMA_MS.toLong())
      } finally {
        trailerPlayerController.finishExit()
        trailerExitJob = null
      }
    }
  }

  fun openSearch(scope: AppEntry?) {
    exitCinemaMode(immediate = true)
    contentMenuItem = null
    castPanelItem = null
    savedCastItemForSearch = null
    returnToCastOnSearchClose = false
    returnToTextSearchOnPersonBack = false
    savedSearchForCinemaReturn = false
    skipNextTextSearchRefresh = false
    lastTextSearchQuery = ""
    lastTextSearchScopeId = null
    lastTextSearchLanguage = ""
    searchPersonJob?.cancel()
    searchPersonJob = null
    searchPersonId = null
    searchPersonName = null
    searchPersonLoading = false
    searchPersonResults = emptyList()
    searchPersonNotInApps = emptySet()
    searchPersonHasMoreMovies = false
    searchPersonNextMoviePage = 2
    searchPersonLoadingMoreMovies = false
    searchPersonEnrichedIds.clear()
    searchTmdbEntries = emptyList()
    searchTmdbNotInApps = emptySet()
    searchTmdbLoading = false
    searchTmdbEnrichedIds.clear()
    searchScopeApp = scope
    searchQuery = ""
    lastTextSearchQuery = ""
    lastTextSearchScopeId = scope?.id
    lastTextSearchLanguage = uiLanguage
    searchZone = SearchZone.KEYBOARD
    searchKeyIndex = 0
    searchResultIndex = 0
    contextMenuApp = null
    dockMoving = false
    searchOpen = true
  }

  fun launchVoiceSearch() {
    val intent = android.content.Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
    if (intent.resolveActivity(context.packageManager) == null) return
    onRequestVoiceSearch(currentLocale) { spoken ->
      val trimmed = spoken.trim()
      if (trimmed.isNotEmpty()) {
        searchQuery = trimmed
        searchResultIndex = 0
        searchZone = SearchZone.KEYBOARD
        app.frame.launcher.FrameAppGraph.getIfInitialized()?.telemetry?.logEvent("voice_search_performed")
      }
    }
  }

  fun openPersonSearchFromSearch(
    personId: Int,
    personName: String,
    preferDirectorFirst: Boolean,
    visibleApps: List<AppEntry>,
  ) {
    exitCinemaMode(immediate = true)
    contentMenuItem = null
    castPanelItem = null
    returnToCastOnSearchClose = false
    returnToTextSearchOnPersonBack = true
    searchPersonJob?.cancel()
    searchPersonId = personId
    searchPersonName = personName
    searchPersonLoading = true
    searchPersonResults = emptyList()
    searchPersonNotInApps = emptySet()
    searchPersonHasMoreMovies = false
    searchPersonNextMoviePage = 2
    searchPersonLoadingMoreMovies = false
    searchPersonEnrichedIds.clear()
    searchZone = SearchZone.RESULTS
    searchResultIndex = 0
    contextMenuApp = null
    dockMoving = false
    searchOpen = true
    startPersonSearchStream(
      requestedId = personId,
      preferDirectorFirst = preferDirectorFirst,
      dockOrder = visibleApps.map { it.id },
    )
  }

  fun exitPersonSearchToTextSearch() {
    searchPersonJob?.cancel()
    searchPersonJob = null
    searchPersonId = null
    searchPersonName = null
    searchPersonLoading = false
    searchPersonResults = emptyList()
    searchPersonNotInApps = emptySet()
    searchPersonHasMoreMovies = false
    searchPersonNextMoviePage = 2
    searchPersonLoadingMoreMovies = false
    searchPersonEnrichedIds.clear()
    returnToTextSearchOnPersonBack = false
    searchZone = SearchZone.RESULTS
    searchResultIndex = 0
  }

  fun openPersonSearch(
    person: CastPanelPerson,
    fromItem: MediaItem,
    fromCastIndex: Int,
    visibleApps: List<AppEntry>,
  ) {
    exitCinemaMode(immediate = true)
    contentMenuItem = null
    savedCastItemForSearch = fromItem
    savedCastIndexForSearch = fromCastIndex
    returnToCastOnSearchClose = true
    savedSearchForCinemaReturn = false
    skipNextTextSearchRefresh = false
    lastTextSearchQuery = ""
    lastTextSearchScopeId = null
    lastTextSearchLanguage = ""
    castPanelItem = null
    searchScopeApp = null
    searchQuery = ""
    searchPersonJob?.cancel()
    searchPersonId = person.id
    searchPersonName = person.name
    searchPersonLoading = true
    searchPersonResults = emptyList()
    searchPersonNotInApps = emptySet()
    searchPersonHasMoreMovies = false
    searchPersonNextMoviePage = 2
    searchPersonLoadingMoreMovies = false
    searchPersonEnrichedIds.clear()
    searchZone = SearchZone.RESULTS
    searchResultIndex = 0
    contextMenuApp = null
    dockMoving = false
    searchOpen = true

    val directorRole = resources.getString(R.string.cast_role_director)
    val creatorRole = resources.getString(R.string.cast_role_creator)
    val preferDirectorFirst = person.roleLabel.equals(directorRole, ignoreCase = true) ||
      person.roleLabel.equals(creatorRole, ignoreCase = true)
    returnToTextSearchOnPersonBack = false
    startPersonSearchStream(
      requestedId = person.id,
      preferDirectorFirst = preferDirectorFirst,
      dockOrder = visibleApps.map { it.id },
    )
  }

  private fun startPersonSearchStream(
    requestedId: Int,
    preferDirectorFirst: Boolean,
    dockOrder: List<String>,
  ) {
    val startMs = SystemClock.elapsedRealtime()
    var firstResultMs: Long? = null

    searchPersonJob = coroutineScope.launch {
      runCatching {
        liveCatalogRepository.streamPersonDockTitles(
          personId = requestedId,
          dockAppOrder = dockOrder,
          preferDirectorFirst = preferDirectorFirst,
        ).collect { progress ->
          if (!searchOpen || searchPersonId != requestedId) return@collect
          val prevFocusedId = searchPersonResults.getOrNull(searchResultIndex)?.id
          if (progress.items.isNotEmpty() && firstResultMs == null) {
            firstResultMs = SystemClock.elapsedRealtime() - startMs
            Log.i(
              LiveDataRules.LOG_TAG_SEARCH,
              "stage=ui_first_render elapsedMs=$firstResultMs personId=$requestedId count=${progress.items.size} cached=${progress.fromCache}",
            )
          }
          searchPersonResults = progress.items
          searchPersonNotInApps = progress.notInAppsIds
          searchPersonHasMoreMovies = progress.hasMoreMoviePages
          searchPersonNextMoviePage = progress.nextMoviePage
          if (prevFocusedId != null && searchResultIndex > 0) {
            val newIdx = progress.items.indexOfFirst { it.id == prevFocusedId }
            if (newIdx >= 0) searchResultIndex = newIdx
          } else if (progress.items.isNotEmpty() && searchResultIndex !in progress.items.indices) {
            searchResultIndex = 0
          }
          if (progress.items.isNotEmpty() || progress.isFinal) {
            searchPersonLoading = false
          }
          if (progress.isFinal) {
            val allMs = SystemClock.elapsedRealtime() - startMs
            val reportedFirst = firstResultMs ?: allMs
            Log.i(
              LiveDataRules.LOG_TAG_SEARCH,
              "person firstResultMs=$reportedFirst allMs=$allMs personId=$requestedId count=${progress.items.size} cached=${progress.fromCache}",
            )
          }
        }
      }.onFailure {
        if (searchOpen && searchPersonId == requestedId) {
          searchPersonLoading = false
        }
      }
    }
  }

  fun closeSearch() {
    val restoreCast = returnToCastOnSearchClose
    val savedItem = savedCastItemForSearch
    val savedIdx = savedCastIndexForSearch
    searchOpen = false
    searchScopeApp = null
    searchPersonJob?.cancel()
    searchPersonJob = null
    searchPersonId = null
    searchPersonName = null
    searchPersonLoading = false
    searchPersonResults = emptyList()
    searchPersonNotInApps = emptySet()
    searchPersonHasMoreMovies = false
    searchPersonNextMoviePage = 2
    searchPersonLoadingMoreMovies = false
    searchPersonEnrichedIds.clear()
    searchTmdbEntries = emptyList()
    searchTmdbNotInApps = emptySet()
    searchTmdbLoading = false
    searchTmdbEnrichedIds.clear()
    returnToCastOnSearchClose = false
    returnToTextSearchOnPersonBack = false
    savedSearchForCinemaReturn = false
    skipNextTextSearchRefresh = false
    lastTextSearchQuery = ""
    lastTextSearchScopeId = null
    lastTextSearchLanguage = ""
    savedCastItemForSearch = null
    searchResultHoldActive = false
    if (restoreCast && savedItem != null) {
      castPanelItem = savedItem
      castSelectedIndex = savedIdx
    }
  }

  fun restoreSearchFromCinema() {
    savedSearchForCinemaReturn = false
    skipNextTextSearchRefresh = searchPersonId == null && searchQuery.isNotBlank() && searchTmdbEntries.isNotEmpty()
    searchOpen = true
  }

  fun openAppsModal(fromDock: Boolean = false) {
    exitCinemaMode(immediate = true)
    contextMenuApp = null
    drawerMenuApp = null
    appsHoldActive = false
    systemBandOpen = false
    framePanelOpen = false
    dockMoving = false
    appsOpenedFromDock = fromDock
    appsModalIndex = 0
    appsIntroToken++
    appsModalOpen = true
  }

  fun closeAppsModal(visibleAppsSize: Int) {
    drawerMenuApp = null
    appsHoldActive = false
    appsModalOpen = false
    if (appsOpenedFromDock) {
      dockOpen = true
      dockIndex = visibleAppsSize
    } else {
      buttonCornerReplayKey++
    }
  }

  fun moveDrawerAppToDock(app: AppEntry, drawerAppsSize: Int) {
    if (restoringAppIds.containsKey(app.id)) return
    restoringAppIds[app.id] = true
    coroutineScope.launch {
      try {
        if (!reducedMotion) kotlinx.coroutines.delay(400L)
        appLocationsByPkg[app.packageName] = AppLocation.DOCK
        val savedPos = savedDockPositionsByPkg.remove(app.packageName)
        val newVisible = if (app.id !in visibleAppIds) {
          val pos = (savedPos ?: visibleAppIds.size).coerceIn(0, visibleAppIds.size)
          val wasOnDrawerIcon = dockOpen && dockIndex >= visibleAppIds.size
          val updated = visibleAppIds.toMutableList().apply { add(pos, app.id) }
          if (dockOpen) {
            if (wasOnDrawerIcon) {
              dockIndex = updated.size
            } else if (dockIndex >= pos) {
              dockIndex++
            }
          }
          updated
        } else {
          visibleAppIds
        }
        visibleAppIds = newVisible
        val remainingCount = (drawerAppsSize - 1).coerceAtLeast(0)
        appsModalIndex = appsModalIndex.coerceIn(0, remainingCount)
        showNotice(resources.getString(R.string.status_moved_to_dock, app.name))
        persistAppOrder(newVisible, appLocationsByPkg.toMap(), savedDockPositionsByPkg.toMap())
        val mapEntry = providerMapRepository.byPackage[app.packageName]
        val currentSel = persistedState.selectedPlatformIds
        if (mapEntry?.isSetupPlatform == true && currentSel != null && mapEntry.id !in currentSel) {
          framePreferences.saveSelectedPlatforms(currentSel + mapEntry.id)
          launch(Dispatchers.IO) {
            liveCatalogRepository.onPlatformAddedOrRemoved(addedPlatformIds = listOf(mapEntry.id))
          }
        }
      } finally {
        restoringAppIds.remove(app.id)
      }
    }
  }

  fun hideDrawerApp(app: AppEntry, drawerAppsSize: Int) {
    if (restoringAppIds.containsKey(app.id)) return
    restoringAppIds[app.id] = true
    coroutineScope.launch {
      try {
        if (!reducedMotion) kotlinx.coroutines.delay(400L)
        appLocationsByPkg[app.packageName] = AppLocation.HIDDEN
        savedDockPositionsByPkg.remove(app.packageName)
        appsCatalogVersion++
        val remainingCount = (drawerAppsSize - 1).coerceAtLeast(0)
        appsModalIndex = appsModalIndex.coerceIn(0, remainingCount)
        showNotice(resources.getString(R.string.status_app_hidden, app.name))
        persistAppOrder(visibleAppIds, appLocationsByPkg.toMap(), savedDockPositionsByPkg.toMap())
      } finally {
        restoringAppIds.remove(app.id)
      }
    }
  }

  fun hiddenDrawerApps(): List<AppEntry> {
    @Suppress("UNUSED_VARIABLE")
    val version = appsCatalogVersion
    val visibleIdSet = visibleAppIds.toSet()
    val collator = Collator.getInstance(currentLocale).apply {
      strength = Collator.PRIMARY
    }
    return discoveredLeanbackIds
      .filter { id -> id !in visibleIdSet }
      .mapNotNull { appsById[it] }
      .filter { app ->
        app.packageName != context.packageName &&
          app.packageName != PLAY_STORE_PACKAGE &&
          appLocationsByPkg[app.packageName] == AppLocation.HIDDEN
      }
      .sortedWith { a, b -> collator.compare(a.name, b.name) }
  }

  fun unhideDrawerApp(app: AppEntry) {
    appLocationsByPkg[app.packageName] = AppLocation.DRAWER
    appsCatalogVersion++
    showNotice(resources.getString(R.string.status_app_unhidden, app.name))
    persistAppOrder(visibleAppIds, appLocationsByPkg.toMap(), savedDockPositionsByPkg.toMap())
    val remaining = hiddenDrawerApps()
    if (remaining.isEmpty()) {
      frameHiddenAppsOpen = false
      frameHiddenAppsIndex = 0
      framePanelIndex = FramePanelRules.clampRowIndex(framePanelIndex, framePanelRows())
    } else {
      frameHiddenAppsIndex = frameHiddenAppsIndex.coerceIn(0, remaining.lastIndex)
    }
  }

  fun moveDockAppToDrawer(app: AppEntry) {
    if (hidingAppIds.containsKey(app.id)) return
    if (app.id !in visibleAppIds) return
    hidingAppIds[app.id] = true
    coroutineScope.launch {
      try {
        if (!reducedMotion) kotlinx.coroutines.delay(350L)
        val curIdx = visibleAppIds.indexOf(app.id)
        if (curIdx >= 0) {
          val isInstalled = app.installed && isPackageInstalled(context, app.packageName)
          if (isInstalled) {
            savedDockPositionsByPkg[app.packageName] = curIdx
            appLocationsByPkg[app.packageName] = AppLocation.DRAWER
          } else {
            savedDockPositionsByPkg.remove(app.packageName)
            appLocationsByPkg[app.packageName] = AppLocation.HIDDEN
          }
          val newVisible = visibleAppIds.toMutableList().apply { removeAt(curIdx) }
          visibleAppIds = newVisible
          if (channelApp?.id == app.id) {
            browseArea = BrowseArea.HOME
            channelApp = null
          }
          dockIndex = dockIndex.coerceAtMost(newVisible.lastIndex).coerceAtLeast(-1)
          showNotice(
            if (isInstalled) {
              resources.getString(R.string.status_moved_to_drawer, app.name)
            } else {
              resources.getString(R.string.status_hidden_from_dock, app.name)
            },
          )
          persistAppOrder(newVisible, appLocationsByPkg.toMap(), savedDockPositionsByPkg.toMap())
          val mapEntry = providerMapRepository.byPackage[app.packageName]
          val currentSel = persistedState.selectedPlatformIds
          if (mapEntry?.isSetupPlatform == true && currentSel != null && mapEntry.id in currentSel) {
            framePreferences.saveSelectedPlatforms(currentSel.filterNot { it == mapEntry.id })
            launch(Dispatchers.IO) {
              liveCatalogRepository.onPlatformAddedOrRemoved(removedPlatformIds = listOf(mapEntry.id))
            }
          } else if (!isInstalled) {
            launch(Dispatchers.IO) { liveCatalogRepository.syncNow(force = true) }
          }
        }
      } finally {
        hidingAppIds.remove(app.id)
      }
    }
  }

  fun triggerDockAppInstall(entry: AppEntry) {
    exitCinemaMode(immediate = true)
    systemBandOpen = false
    framePanelOpen = false
    appsModalOpen = false
    drawerMenuApp = null
    searchOpen = false
    contextMenuApp = null
    dockMoving = false
    if (entry.id in visibleAppIds) {
      dockOpen = true
      dockIndex = visibleAppIds.indexOf(entry.id)
      dockPreviewSubIndex = 0
      return
    }
    if (appsById[entry.id] != entry) {
      appsById[entry.id] = entry
      appsCatalogVersion++
    }
    appLocationsByPkg[entry.packageName] = AppLocation.DOCK
    savedDockPositionsByPkg.remove(entry.packageName)
    val newVisible = visibleAppIds + entry.id
    visibleAppIds = newVisible
    newlyAddedAppIds[entry.id] = true
    dockOpen = true
    dockIndex = newVisible.lastIndex
    dockPreviewSubIndex = 0
    prioritizeDockApp(entry.id)
    showNotice(resources.getString(R.string.status_installed_added_to_dock, entry.name))
    persistAppOrder(newVisible, appLocationsByPkg.toMap(), savedDockPositionsByPkg.toMap())
    coroutineScope.launch {
      kotlinx.coroutines.delay(if (reducedMotion) 50L else 850L)
      newlyAddedAppIds.remove(entry.id)
    }
  }

  fun handleInstalledPackage(entry: AppEntry) {
    if (entry.packageName == context.packageName || entry.packageName == PLAY_STORE_PACKAGE) return
    val installedEntry = entry.copy(installed = true)
    if (appsById[installedEntry.id] != installedEntry) {
      appsById[installedEntry.id] = installedEntry
    }
    discoveredLeanbackIds = discoveredLeanbackIds + installedEntry.id
    appsCatalogVersion++
    drawerArtManager.preparePackage(installedEntry.packageName, installedEntry.logoPath)
    val prevLoc = appLocationsByPkg[installedEntry.packageName]
    val mapEntry = providerMapRepository.byPackage[installedEntry.packageName]
    val targetLoc = when (prevLoc) {
      AppLocation.HIDDEN -> if (mapEntry != null && !mapEntry.hasLogo && !mapEntry.aggregator) {
        AppLocation.DRAWER
      } else {
        AppLocation.DOCK
      }
      null -> if (mapEntry != null && !mapEntry.hasLogo && !mapEntry.aggregator) {
        AppLocation.DRAWER
      } else if (mapEntry?.isSetupPlatform == true ||
        isDockEligibleByRule(installedEntry.packageName) ||
        installedEntry.id in persistedState.visibleAppIds.orEmpty()
      ) {
        AppLocation.DOCK
      } else {
        AppLocation.DRAWER
      }
      else -> prevLoc
    }
    if (targetLoc == AppLocation.DOCK) {
      if (mapEntry?.isSetupPlatform == true) {
        val currentSel = persistedState.selectedPlatformIds
        if (currentSel != null && mapEntry.id !in currentSel) {
          coroutineScope.launch {
            framePreferences.saveSelectedPlatforms(currentSel + mapEntry.id)
          }
        }
      }
      triggerDockAppInstall(installedEntry)
    } else {
      if (appLocationsByPkg.containsKey(installedEntry.packageName) || installedEntry.id in visibleAppIds) {
        val newVisible = visibleAppIds.filterNot { it == installedEntry.id }
        visibleAppIds = newVisible
        persistAppOrder(newVisible, appLocationsByPkg.toMap(), savedDockPositionsByPkg.toMap())
      }
    }
    if (persistedState.onboarded) {
      coroutineScope.launch(Dispatchers.IO) {
        liveCatalogRepository.syncNow(force = true)
      }
    }
  }

  fun installNextDemoApp() {
    val candidate = DEMO_INSTALLED_APPS.firstOrNull { it.id !in appsById }
      ?: DEMO_INSTALLED_APPS[demoAppCursor % DEMO_INSTALLED_APPS.size].also { demoAppCursor++ }
    handleInstalledPackage(candidate)
  }

  fun onExternalPackageRemoved(packageName: String, drawerAppsCountAfter: (Set<String>) -> Int) {
    drawerArtManager.removePackage(packageName)
    val matchingIds = appsById.values.filter { it.packageName == packageName }.map { it.id }
    if (matchingIds.isEmpty()) return
    val idSet = matchingIds.toSet()
    val newVisible = visibleAppIds.filterNot { it in idSet }
    discoveredLeanbackIds = discoveredLeanbackIds - idSet
    appLocationsByPkg.remove(packageName)
    savedDockPositionsByPkg.remove(packageName)
    matchingIds.forEach { id ->
      if (id.startsWith("pkg:")) {
        appsById.remove(id)
        appsCatalogVersion++
      }
    }
    visibleAppIds = newVisible
    if (channelApp?.id in idSet) {
      browseArea = BrowseArea.HOME
      channelApp = null
    }
    if (drawerMenuApp?.id in idSet) {
      drawerMenuApp = null
    }
    dockIndex = dockIndex.coerceAtMost(newVisible.size).coerceAtLeast(-1)
    appsModalIndex = appsModalIndex.coerceIn(0, drawerAppsCountAfter(idSet))
    persistAppOrder(newVisible, appLocationsByPkg.toMap(), savedDockPositionsByPkg.toMap())
  }

  fun launchNetworkSettings() {
    val netItem = systemItems.firstOrNull { it.action == SystemBandAction.NETWORK }
    if (netItem != null && systemTargetResolver.launch(netItem)) {
      return
    }
    val fallback = Intent(Settings.ACTION_WIFI_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    if (!runCatching { context.startActivity(fallback); true }.getOrDefault(false)) {
      showNotice(resources.getString(R.string.status_network_settings_failed))
    }
  }

  fun removeDebugKodiIfNeeded() {
    if (!debugTempKodiAdded) return
    visibleAppIds = visibleAppIds.filterNot { it == "es-kodi" }
    appsById.remove("es-kodi")
    appsCatalogVersion++
    dockIndex = dockIndex.coerceAtMost(visibleAppIds.size).coerceAtLeast(-1)
    debugTempKodiAdded = false
  }

  fun applyDebugErrState(next: DebugErrState, homeItemsSize: Int) {
    if (debugErrState == DebugErrState.NONE && next != DebugErrState.NONE) {
      debugErrSavedView = SavedPreErrView(
        browseArea = browseArea,
        channelAppId = channelApp?.id,
        homeIndex = homeIndex,
        channelIndex = channelIndex,
        dockOpen = dockOpen,
        dockIndex = dockIndex,
      )
    }
    exitCinemaMode(immediate = true)
    systemBandOpen = false
    framePanelOpen = false
    appsModalOpen = false
    searchOpen = false
    contextMenuApp = null
    contentMenuItem = null
    castPanelItem = null
    dockMoving = false

    if (next != DebugErrState.B2) {
      removeDebugKodiIfNeeded()
    }

    when (next) {
      DebugErrState.NONE -> {
        debugErrState = DebugErrState.NONE
        val saved = debugErrSavedView
        debugErrSavedView = null
        if (saved != null) {
          val restoredChApp = saved.channelAppId?.let { appsById[it] }
          if (saved.browseArea == BrowseArea.CHANNEL && restoredChApp != null) {
            browseArea = BrowseArea.CHANNEL
            channelApp = restoredChApp
            channelIndex = saved.channelIndex.coerceIn(0, (restoredChApp.itemIds.size - 1).coerceAtLeast(0))
          } else {
            browseArea = BrowseArea.HOME
            channelApp = null
            homeIndex = saved.homeIndex.coerceIn(0, (homeItemsSize - 1).coerceAtLeast(0))
          }
          dockOpen = saved.dockOpen
          dockIndex = saved.dockIndex.coerceIn(-1, visibleAppIds.size)
        } else {
          dockOpen = false
        }
        dockPreviewSubIndex = 0
        buttonCornerReplayKey++
      }
      DebugErrState.A, DebugErrState.B -> {
        debugErrState = next
        dockOpen = false
        dockPreviewSubIndex = 0
      }
      DebugErrState.B2 -> {
        debugErrState = DebugErrState.B2
        if (!debugTempKodiAdded) {
          val kodi = AppEntry(
            id = "es-kodi",
            name = "Kodi",
            role = "",
            packageName = "org.xbmc.kodi",
            logoPath = null,
            itemIds = emptyList(),
          )
          appsById[kodi.id] = kodi
          if (kodi.id !in visibleAppIds) {
            visibleAppIds = visibleAppIds + kodi.id
          }
          appsCatalogVersion++
          debugTempKodiAdded = true
        }
        dockOpen = true
        dockIndex = visibleAppIds.indexOf("es-kodi").coerceAtLeast(0)
        dockPreviewSubIndex = 0
      }
      DebugErrState.C, DebugErrState.CPOSTER -> {
        debugErrState = next
        dockOpen = false
        dockPreviewSubIndex = 0
        val nf = appsById["netflix"]
        if (nf != null) {
          browseArea = BrowseArea.CHANNEL
          channelApp = nf
          channelIndex = 2.coerceIn(0, (nf.itemIds.size - 1).coerceAtLeast(0))
        }
        buttonCornerReplayKey++
      }
    }
  }

  fun commitDockMove() {
    dockMoving = false
    preMoveVisibleAppIds = null
    persistAppOrder(visibleAppIds, appLocationsByPkg.toMap(), savedDockPositionsByPkg.toMap())
    showNotice(resources.getString(R.string.status_order_saved))
  }

  fun openAppDetails(packageName: String) {
    val detailsIntent = Intent(
      Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
      Uri.parse("package:$packageName"),
    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    if (!runCatching { context.startActivity(detailsIntent); true }.getOrDefault(false)) {
      showNotice(resources.getString(R.string.status_app_info_unavailable, packageName))
    }
  }

  fun handleStageMenuKey(
    currentReelItem: MediaItem?,
    drawerApps: List<AppEntry>,
    visibleApps: List<AppEntry>,
    hoveredDockApp: AppEntry?,
    isEmptyFrameActive: Boolean,
  ): Boolean {
    val filmOrSeries = ContentMenuRules.isFilmOrSeries(currentReelItem)
    val options = if (filmOrSeries) buildContentMenuOptions(currentReelItem) else emptyList()
    val action = resolveMenuKeyAction(
      appsModalOpen = appsModalOpen,
      drawerMenuOpen = drawerMenuApp != null,
      hasFocusedDrawerApp = appsModalIndex in drawerApps.indices,
      dockOpen = dockOpen,
      contextMenuOpen = contextMenuApp != null,
      hasFocusedDockApp = dockIndex in visibleApps.indices && hoveredDockApp != null,
      dockMoving = dockMoving,
      searchOpen = searchOpen,
      systemBandOpen = systemBandOpen,
      isEmptyFrameActive = isEmptyFrameActive,
      contentMenuOpen = contentMenuItem != null,
      castPanelOpen = castPanelItem != null,
      isFilmOrSeries = filmOrSeries,
      hasContentMenuOptions = options.isNotEmpty(),
    )
    Log.i(
      STAGE_TAG,
      "MenuKey resolved=$action dock=$dockOpen apps=$appsModalOpen search=$searchOpen " +
        "sys=$systemBandOpen empty=$isEmptyFrameActive contentMenu=${contentMenuItem?.id} " +
        "cast=${castPanelItem?.id} reelItem=${currentReelItem?.id} filmOrSeries=$filmOrSeries " +
        "options=${options.size}",
    )
    return when (action) {
      MenuKeyAction.OPEN_DRAWER_MENU -> {
        drawerMenuApp = drawerApps[appsModalIndex]
        drawerMenuIndex = 0
        true
      }
      MenuKeyAction.CLOSE_DRAWER_MENU -> {
        drawerMenuApp = null
        true
      }
      MenuKeyAction.OPEN_DOCK_CONTEXT_MENU -> {
        contextMenuApp = hoveredDockApp
        contextMenuIndex = 0
        true
      }
      MenuKeyAction.CLOSE_DOCK_CONTEXT_MENU -> {
        contextMenuApp = null
        true
      }
      MenuKeyAction.OPEN_CONTENT_MENU -> {
        contentMenuItem = currentReelItem
        contentMenuIndex = 0
        true
      }
      MenuKeyAction.CLOSE_CONTENT_MENU -> {
        contentMenuItem = null
        true
      }
      MenuKeyAction.NONE -> false
    }
  }

  fun framePanelRows(): List<FramePanelSection> = FramePanelRules.rows(
    hasTvPermission = hasTvPermission,
    hasHomeOverride = hasHomeOverride,
    hasHiddenApps = hiddenDrawerApps().isNotEmpty(),
  )

  fun refreshTvPermission() {
    val granted = hasTvListingsPermission()
    if (hasTvPermission != granted) {
      hasTvPermission = granted
    }
    val homeActive = app.frame.launcher.home.FrameHomeAccessibilityService.isHomeOverrideActive(context)
    if (hasHomeOverride != homeActive) {
      hasHomeOverride = homeActive
    }
    framePanelIndex = FramePanelRules.clampRowIndex(framePanelIndex, framePanelRows())
  }

  fun activeSetupDockPlatformIds(): List<String> =
    visibleAppIds.filter { id -> providerMapRepository.byId[id]?.isSetupPlatform == true }

  fun openAccessibilitySettings() {
    val intent = Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)
      .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    val launched = runCatching {
      context.startActivity(intent)
      true
    }.getOrDefault(false) || runCatching {
      context.startActivity(
        Intent(android.provider.Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
      )
      true
    }.getOrDefault(false)
    if (!launched) {
      showNotice(resources.getString(R.string.status_accessibility_settings_failed))
    }
  }

  fun openFramePanelRow(row: FramePanelSection) {
    when (row) {
      FramePanelSection.ABOUT -> {
        frameHiddenAppsOpen = false
        frameAboutOpen = true
      }
      FramePanelSection.HOME_BUTTON -> openAccessibilitySettings()
      FramePanelSection.HIDDEN_APPS -> {
        if (hiddenDrawerApps().isNotEmpty()) {
          frameAboutOpen = false
          frameHiddenAppsIndex = 0
          frameHiddenAppsOpen = true
        }
      }
      FramePanelSection.PLATFORMS -> onboardingHostState.openEditStep(
        step = SetupStepId.PLATFORMS,
        fallbackPlatformIds = activeSetupDockPlatformIds(),
      )
      FramePanelSection.LANGUAGES -> onboardingHostState.openEditStep(SetupStepId.LANGUAGES)
      FramePanelSection.TRAKT -> onboardingHostState.openEditStep(SetupStepId.ACCOUNT)
      FramePanelSection.PERMISSION -> onboardingHostState.openEditStep(SetupStepId.PERMISSION)
    }
  }

  fun applyPlatformsEdit(newSelectedIds: List<String>) {
    val region = liveCatalogRepository.systemRegionCode()
    val cleanNew = newSelectedIds.map { it.trim() }.filter { it.isNotBlank() }.distinct()
    val prevIds = persistedState.selectedPlatformIds ?: activeSetupDockPlatformIds()
    val prevSet = prevIds.toSet()
    val newSet = cleanNew.toSet()
    val addedIds = cleanNew.filter { it !in prevSet }
    val removedIds = prevIds.filter { it !in newSet }
    onboardingHostState.closeEditMode()
    if (cleanNew.isEmpty()) return

    if (addedIds.isNotEmpty() || removedIds.isNotEmpty() || persistedState.selectedPlatformIds == null) {
      val updatedVisible = visibleAppIds.toMutableList()
      var catalogEntriesChanged = false
      for (remId in removedIds) {
        updatedVisible.remove(remId)
        val pkg = appsById[remId]?.packageName ?: providerMapRepository.byId[remId]?.packageNameForRegion(region)
        if (!pkg.isNullOrBlank()) {
          val installed = remId in discoveredLeanbackIds || isPackageInstalled(context, pkg)
          if (installed) {
            appLocationsByPkg[pkg] = AppLocation.DRAWER
          } else {
            savedDockPositionsByPkg.remove(pkg)
            appLocationsByPkg[pkg] = AppLocation.HIDDEN
          }
        }
        if (channelApp?.id == remId) {
          browseArea = BrowseArea.HOME
          channelApp = null
        }
      }
      for (addId in addedIds) {
        val mapEntry = providerMapRepository.byId[addId]
        if (mapEntry != null) {
          val pkg = mapEntry.packageNameForRegion(region)
          val installed = addId in discoveredLeanbackIds || isPackageInstalled(context, pkg)
          if (appsById[addId] == null) {
            appsById[addId] = AppEntry(
              id = mapEntry.id,
              name = mapEntry.name,
              role = if (mapEntry.aggregator) LiveDataRules.ROLE_AGGREGATOR else LiveDataRules.ROLE_CHANNEL,
              packageName = pkg,
              logoPath = mapEntry.logoPath,
              aggregator = mapEntry.aggregator,
              itemIds = emptyList(),
              installed = installed,
            )
            catalogEntriesChanged = true
          }
          appLocationsByPkg[pkg] = AppLocation.DOCK
          val savedPos = savedDockPositionsByPkg.remove(pkg)
          if (addId !in updatedVisible) {
            val pos = (savedPos ?: updatedVisible.size).coerceIn(0, updatedVisible.size)
            updatedVisible.add(pos, addId)
          }
        } else if (addId !in updatedVisible) {
          updatedVisible.add(addId)
        }
      }
      if (catalogEntriesChanged) {
        appsCatalogVersion++
      }
      visibleAppIds = updatedVisible
      dockIndex = dockIndex.coerceIn(-1, updatedVisible.size)
      persistAppOrder(updatedVisible, appLocationsByPkg.toMap(), savedDockPositionsByPkg.toMap())

      coroutineScope.launch {
        framePreferences.saveSelectedPlatforms(cleanNew)
        if (addedIds.isNotEmpty() || removedIds.isNotEmpty()) {
          withContext(Dispatchers.IO) {
            liveCatalogRepository.onPlatformAddedOrRemoved(
              addedPlatformIds = addedIds,
              removedPlatformIds = removedIds,
            )
          }
        }
      }
    }
  }

  fun applyLanguagesEdit(newChoices: SetupLanguageChoices) {
    val prevChoices = persistedState.resolvedLanguageChoices(liveCatalogRepository.systemLanguageTag())
    onboardingHostState.closeEditMode()
    coroutineScope.launch {
      framePreferences.saveLanguages(newChoices)
      if (newChoices != prevChoices) {
        withContext(Dispatchers.IO) {
          liveCatalogRepository.onLanguagesChanged(prevChoices, newChoices)
        }
      }
    }
  }

  fun onTraktConnectedInEdit() {
    coroutineScope.launch(Dispatchers.IO) {
      liveCatalogRepository.syncNow(force = true)
    }
  }

  fun onTraktDisconnectedInEdit() {
    watchlistOverrides.clear()
    episodeOverrides.clear()
    reasonOverrides.clear()
    traktSnapshot = TraktCacheSnapshot()
    coroutineScope.launch {
      framePreferences.clearTraktSession()
      withContext(Dispatchers.IO) {
        liveCatalogRepository.clearTraktCache()
      }
    }
  }

  fun onPermissionEditComplete(newlyGranted: Boolean) {
    refreshTvPermission()
    onboardingHostState.closeEditMode()
    if (newlyGranted) {
      coroutineScope.launch(Dispatchers.IO) {
        liveCatalogRepository.syncNow(force = true)
      }
    }
  }
}

@Stable
internal class StageDerivedState(
  val searchKeyboardTokens: List<SearchKeyToken>,
  val searchKeyboardFocusable: List<SearchKeyToken>,
  val allCatalogItems: List<MediaItem>,
  val itemsById: Map<String, MediaItem>,
  val visibleApps: List<AppEntry>,
  val drawerApps: List<AppEntry>,
  val netflixThirdItemId: String?,
  val homeItems: List<MediaItem>,
  val channelItems: List<MediaItem>,
  val activeReelItems: List<MediaItem>,
  val safeReelIndex: Int,
  val currentReelItem: MediaItem?,
  val hoveredDockApp: AppEntry?,
  val hoveredDockItemIds: List<String>,
  val hoveredDockPreviewItem: MediaItem?,
  val effectiveOffline: Boolean,
  val effectiveCacheEmpty: Boolean,
  val isBAppActive: Boolean,
  val isBInternetActive: Boolean,
  val isEmptyFrameActive: Boolean,
  val focusedDockFrame: DockFrameTarget?,
  val committedDockFrame: DockFrameTarget?,
  val displayedEmptyFrameActive: Boolean,
  val displayedEmptyIsAppVariant: Boolean,
  val displayedEmptyApp: AppEntry?,
  val notInAppsById: Map<String, MediaItem>,
  val searchResults: List<MediaItem>,
  val searchAvailCount: Int,
  val searchDividerIndex: Int,
  val focusedSearchItem: MediaItem?,
  val lockedButtonWidthDp: Dp,
  val backdropItem: MediaItem?,
  val targetBackdropPath: String,
  val memoryWindowBackdropPaths: List<String>,
  val activeContentItem: MediaItem?,
  val firstHomeFrameSettled: Boolean,
  val presentation: ActivePresentation,
  val sceneScaleState: State<Float>,
  val cinemaBarFractionState: State<Float>,
  val grayscaleLocked: Boolean,
  val backdropDimAlpha: Float,
  val activeOwnImageItem: MediaItem?,
  val isCOwnImageActive: Boolean,
  val activeOwnPath: String?,
  val resolvedOwn: Pair<String, OwnImageAssets>?,
  val ownImageRectActive: Boolean,
  val ownImageCoverActive: Boolean,
  val ownImageZoomPivot: Pair<Float, Float>,
  val ownImageCinemaProgress: State<Float>,
  val ownImageLayerAlpha: State<Float>,
)

@Composable
internal fun rememberStageStateHolder(
  framePreferences: FramePreferences,
  networkMonitor: NetworkMonitor,
  providerMapRepository: ProviderMapRepository,
  systemTargetResolver: SystemTargetResolver,
  logoAnalyzer: LogoAnalyzer,
  cinemaZoneAnalyzer: CinemaZoneAnalyzer,
  backdropManager: BackdropManager,
  clearLogoManager: ClearLogoManager,
  drawerArtManager: DrawerArtManager? = null,
  liveCatalogRepository: LiveCatalogRepository,
  traktClient: TraktClient,
  hasTvListingsPermission: () -> Boolean = { false },
  onRequestVoiceSearch: (Locale, (String) -> Unit) -> Unit = { _, _ -> },
  windowFocusToken: Int,
  fallbackMenuKeyToken: Int,
  activityInteractionSeq: Int,
  onboardingHostState: OnboardingHostState,
): StageStateHolder {
  val context = LocalContext.current
  val resources = LocalResources.current
  val uiLanguage = LocalUiLanguage.current
  val currentLocale = remember(uiLanguage) { localeForLanguageTag(uiLanguage) }
  val density = LocalDensity.current
  val textMeasurer = rememberTextMeasurer()
  val reducedMotion = rememberReducedMotion()
  val coroutineScope = rememberCoroutineScope()
  val rootFocusRequester = remember { FocusRequester() }
  val fontFamilyResolver = LocalFontFamilyResolver.current
  val layoutDirection = LocalLayoutDirection.current
  val resolvedDrawerArtManager = drawerArtManager ?: remember(context) { DrawerArtManager(context) }
  val trailerPlayerController = remember { TrailerPlayerController() }
  val lifecycleOwner = LocalLifecycleOwner.current

  val liveCatalog by liveCatalogRepository.catalogFlow.collectAsState()
  val persistedState by framePreferences.stateFlow.collectAsState(initial = PersistedFrameState())
  val isDeviceOnline by networkMonitor.isOnline.collectAsState()
  val backdropCacheVersion by backdropManager.cacheVersion.collectAsState()

  val state = remember(
    framePreferences,
    networkMonitor,
    providerMapRepository,
    systemTargetResolver,
    logoAnalyzer,
    cinemaZoneAnalyzer,
    backdropManager,
    clearLogoManager,
    resolvedDrawerArtManager,
    liveCatalogRepository,
    traktClient,
    onboardingHostState,
  ) {
    StageStateHolder(
      initialContext = context,
      initialResources = resources,
      coroutineScope = coroutineScope,
      textMeasurer = textMeasurer,
      density = density,
      fontFamilyResolver = fontFamilyResolver,
      layoutDirection = layoutDirection,
      framePreferences = framePreferences,
      networkMonitor = networkMonitor,
      providerMapRepository = providerMapRepository,
      systemTargetResolver = systemTargetResolver,
      logoAnalyzer = logoAnalyzer,
      cinemaZoneAnalyzer = cinemaZoneAnalyzer,
      backdropManager = backdropManager,
      clearLogoManager = clearLogoManager,
      liveCatalogRepository = liveCatalogRepository,
      traktClient = traktClient,
      hasTvListingsPermission = hasTvListingsPermission,
      onRequestVoiceSearch = onRequestVoiceSearch,
      onboardingHostState = onboardingHostState,
      rootFocusRequester = rootFocusRequester,
      drawerArtManager = resolvedDrawerArtManager,
      trailerPlayerController = trailerPlayerController,
      initialHasCachedContent = backdropManager.hasAnyCachedBackdropFast(),
      initialLiveCatalog = liveCatalog,
      initialActivityResumed = lifecycleOwner.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED),
    )
  }

  state.context = context
  state.resources = resources
  state.uiLanguage = uiLanguage
  state.currentLocale = currentLocale
  state.reducedMotion = reducedMotion
  state.runtimeScale = runtimeTypeScaleMultiplier
  state.runtimeSub12 = runtimeSub12ScaleMultiplier
  state.bump12Px = with(density) { pxToDp(12f).toPx() }
  state.windowFocusToken = windowFocusToken
  state.fallbackMenuKeyToken = fallbackMenuKeyToken
  state.activityInteractionSeq = activityInteractionSeq
  state.liveCatalog = liveCatalog
  state.persistedState = persistedState
  state.isDeviceOnline = isDeviceOnline
  state.backdropCacheVersion = backdropCacheVersion

  return state
}

private class StageCatalogDerivedPart(
  val allCatalogItems: List<MediaItem>,
  val itemsById: Map<String, MediaItem>,
  val visibleApps: List<AppEntry>,
  val drawerApps: List<AppEntry>,
  val netflixThirdItemId: String?,
  val homeItems: List<MediaItem>,
  val channelItems: List<MediaItem>,
  val activeReelItems: List<MediaItem>,
  val safeReelIndex: Int,
  val currentReelItem: MediaItem?,
  val hoveredDockApp: AppEntry?,
  val hoveredDockItemIds: List<String>,
  val hoveredDockPreviewItem: MediaItem?,
  val effectiveOffline: Boolean,
  val effectiveCacheEmpty: Boolean,
  val isBAppActive: Boolean,
  val isBInternetActive: Boolean,
  val isEmptyFrameActive: Boolean,
)

private class StageSearchDerivedPart(
  val searchKeyboardTokens: List<SearchKeyToken>,
  val searchKeyboardFocusable: List<SearchKeyToken>,
  val notInAppsById: Map<String, MediaItem>,
  val searchResults: List<MediaItem>,
  val searchAvailCount: Int,
  val searchDividerIndex: Int,
  val focusedSearchItem: MediaItem?,
  val lockedButtonWidthDp: Dp,
)

@Composable
internal fun rememberStageDerivedState(state: StageStateHolder): StageDerivedState {
  val cat = rememberCatalogDerivedPart(state)
  val search = rememberSearchDerivedPart(state, cat)
  return rememberSceneDerivedState(state, cat, search)
}

@Composable
private fun rememberCatalogDerivedPart(state: StageStateHolder): StageCatalogDerivedPart {
  val allCatalogItems = remember(state.liveCatalog) { state.liveCatalog.items }
  val itemsById = remember(allCatalogItems) { allCatalogItems.associateBy { it.id } }

  val localeCollator = remember(state.currentLocale) {
    Collator.getInstance(state.currentLocale).apply {
      strength = Collator.PRIMARY
    }
  }
  val visibleApps = remember(state.visibleAppIds, state.discoveredLeanbackIds, state.appsCatalogVersion) {
    state.visibleAppIds
      .mapNotNull { id -> state.appsById[id] }
      .filter { app ->
        app.id in state.discoveredLeanbackIds ||
          (state.appLocationsByPkg[app.packageName] != AppLocation.HIDDEN && !app.aggregator)
      }
  }
  val drawerApps = remember(
    state.visibleAppIds,
    state.discoveredLeanbackIds,
    state.appsCatalogVersion,
    localeCollator,
  ) {
    val visibleIdSet = state.visibleAppIds.toSet()
    val visiblePkgSet = state.visibleAppIds
      .filter { it in state.discoveredLeanbackIds }
      .mapNotNull { state.appsById[it]?.packageName }
      .toSet()
    state.discoveredLeanbackIds
      .filter { id -> id !in visibleIdSet }
      .mapNotNull { state.appsById[it] }
      .filter { app ->
        app.packageName != state.context.packageName &&
          app.packageName != PLAY_STORE_PACKAGE &&
          app.packageName !in visiblePkgSet &&
          state.appLocationsByPkg[app.packageName] != AppLocation.HIDDEN
      }
      .sortedWith { a, b -> localeCollator.compare(a.name, b.name) }
  }

  val netflixThirdItemId = remember(state.appsCatalogVersion) {
    state.appsById["netflix"]?.itemIds?.getOrNull(2)
  }
  val homeItems = remember(
    state.homeOrderIds,
    state.orderRevision,
    itemsById,
    visibleApps,
    state.episodeOverrides.toMap(),
    state.reasonOverrides.toMap(),
    state.debugErrState,
  ) {
    state.homeOrderIds.mapNotNull { state.resolveEffectiveItem(itemsById[it], netflixThirdItemId) }
  }
  val channelItems = remember(
    state.channelApp,
    state.orderRevision,
    itemsById,
    state.debugErrState,
    netflixThirdItemId,
    state.episodeOverrides.toMap(),
    state.reasonOverrides.toMap(),
  ) {
    val ids = state.channelApp?.let { app -> state.channelOrderMap[app.id] ?: app.itemIds }.orEmpty()
    ids.mapNotNull { state.resolveEffectiveItem(itemsById[it], netflixThirdItemId) }
  }

  val activeReelItems = CinemaSequenceRules.activeSequenceItems(
    inChannel = state.browseArea == BrowseArea.CHANNEL && state.channelApp != null,
    homeItems = homeItems,
    channelItems = channelItems,
  )
  val safeReelIndex = when {
    activeReelItems.isEmpty() -> 0
    state.browseArea == BrowseArea.CHANNEL -> state.channelIndex.coerceIn(0, activeReelItems.lastIndex)
    else -> state.homeIndex.coerceIn(0, activeReelItems.lastIndex)
  }
  val currentReelItem = state.resolveEffectiveItem(activeReelItems.getOrNull(safeReelIndex), netflixThirdItemId)

  val hoveredDockApp = if (state.dockOpen && state.dockIndex >= 0) visibleApps.getOrNull(state.dockIndex) else null
  val hoveredDockItemIds = hoveredDockApp?.let { state.channelOrderMap[it.id] ?: it.itemIds }.orEmpty()
  val hoveredDockPreviewItem = remember(
    hoveredDockApp,
    hoveredDockItemIds,
    state.dockPreviewSubIndex,
    itemsById,
    state.debugErrState,
    netflixThirdItemId,
  ) {
    if (hoveredDockItemIds.isEmpty()) {
      null
    } else {
      state.resolveEffectiveItem(itemsById[hoveredDockItemIds[state.dockPreviewSubIndex % hoveredDockItemIds.size]], netflixThirdItemId)
    }
  }

  val effectiveOffline = when (state.debugErrState) {
    DebugErrState.A, DebugErrState.B -> true
    DebugErrState.NONE -> !state.isDeviceOnline
    else -> false
  }
  val effectiveCacheEmpty = when (state.debugErrState) {
    DebugErrState.B -> true
    DebugErrState.A -> false
    else -> !state.hasCachedContent
  }
  val isBAppActive = state.dockOpen && hoveredDockApp != null && hoveredDockItemIds.isEmpty()
  val isBInternetActive = effectiveOffline && effectiveCacheEmpty && !isBAppActive
  val isEmptyFrameActive = isBInternetActive || isBAppActive

  return StageCatalogDerivedPart(
    allCatalogItems = allCatalogItems,
    itemsById = itemsById,
    visibleApps = visibleApps,
    drawerApps = drawerApps,
    netflixThirdItemId = netflixThirdItemId,
    homeItems = homeItems,
    channelItems = channelItems,
    activeReelItems = activeReelItems,
    safeReelIndex = safeReelIndex,
    currentReelItem = currentReelItem,
    hoveredDockApp = hoveredDockApp,
    hoveredDockItemIds = hoveredDockItemIds,
    hoveredDockPreviewItem = hoveredDockPreviewItem,
    effectiveOffline = effectiveOffline,
    effectiveCacheEmpty = effectiveCacheEmpty,
    isBAppActive = isBAppActive,
    isBInternetActive = isBInternetActive,
    isEmptyFrameActive = isEmptyFrameActive,
  )
}

@Composable
private fun rememberSearchDerivedPart(
  state: StageStateHolder,
  cat: StageCatalogDerivedPart,
): StageSearchDerivedPart {
  val searchKeyboardAlphabet = stringResource(R.string.search_keyboard_alphabet)
  val speechRecognizerAvailable = remember(state.context) {
    android.content.Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
      .resolveActivity(state.context.packageManager) != null
  }
  val searchKeyboardTokens = remember(searchKeyboardAlphabet, state.currentLocale, speechRecognizerAvailable) {
    app.frame.launcher.domain.rules.SearchKeyboardRules.buildGridTokens(
      alphabet = searchKeyboardAlphabet,
      locale = state.currentLocale,
      micAvailable = speechRecognizerAvailable,
    )
  }
  val searchKeyboardFocusable = searchKeyboardTokens

  val searchResultsState = remember(
    state.searchOpen,
    state.searchPersonId,
    state.searchPersonResults,
    state.searchPersonNotInApps,
    state.searchScopeApp,
    state.searchQuery,
    cat.visibleApps,
    cat.itemsById,
    state.searchTmdbEntries,
    state.searchTmdbNotInApps,
    state.currentLocale,
  ) {
    computeSearchResults(
      searchOpen = state.searchOpen,
      searchPersonId = state.searchPersonId,
      searchPersonResults = state.searchPersonResults,
      searchPersonNotInApps = state.searchPersonNotInApps,
      searchScopeApp = state.searchScopeApp,
      searchQuery = state.searchQuery,
      visibleApps = cat.visibleApps,
      itemsById = cat.itemsById,
      tmdbEntries = state.searchTmdbEntries,
      tmdbNotInApps = state.searchTmdbNotInApps,
      currentLocale = state.currentLocale,
    )
  }
  val searchResults = searchResultsState.items
  val searchAvailCount = searchResultsState.inAppsCount
  val searchDividerIndex = searchResultsState.dividerIndex
  val notInAppsById = remember(state.searchOpen, searchResults, searchResultsState.notInAppsIds) {
    if (state.searchOpen && searchResultsState.notInAppsIds.isNotEmpty()) {
      searchResults.filter { it.id in searchResultsState.notInAppsIds }.associateBy { it.id }
    } else {
      emptyMap()
    }
  }
  val focusedSearchItem = if (state.searchOpen && state.searchZone == SearchZone.RESULTS) {
    searchResults.getOrNull(state.searchResultIndex.coerceIn(0, (searchResults.size - 1).coerceAtLeast(0)))
  } else {
    null
  }

  val initialQuickButtonWidthDp = remember(
    state.density.density,
    state.runtimeScale,
    state.runtimeSub12,
    state.uiLanguage,
  ) {
    ButtonWidthMeasurer.measureMaxWidthDp(
      resources = state.resources,
      items = cat.homeItems.take(1),
      textMeasurer = state.textMeasurer,
      densityScale = state.density.density,
      uiLanguageTag = state.uiLanguage,
      appsById = state.appsById,
      includeStaticBaseline = true,
    )
  }
  val lockedButtonWidthState = remember(
    state.density.density,
    state.runtimeScale,
    state.runtimeSub12,
    state.uiLanguage,
  ) { mutableStateOf(initialQuickButtonWidthDp) }
  state.onLockedButtonWidthMeasured = { measured ->
    if (measured > lockedButtonWidthState.value) {
      lockedButtonWidthState.value = measured
    }
  }

  return StageSearchDerivedPart(
    searchKeyboardTokens = searchKeyboardTokens,
    searchKeyboardFocusable = searchKeyboardFocusable,
    notInAppsById = notInAppsById,
    searchResults = searchResults,
    searchAvailCount = searchAvailCount,
    searchDividerIndex = searchDividerIndex,
    focusedSearchItem = focusedSearchItem,
    lockedButtonWidthDp = lockedButtonWidthState.value,
  )
}

@Composable
private fun rememberSceneDerivedState(
  state: StageStateHolder,
  cat: StageCatalogDerivedPart,
  search: StageSearchDerivedPart,
): StageDerivedState {
  val dockFrameGateActive = state.dockOpen && !state.searchOpen && !state.appsModalOpen && !state.cinemaMode
  val focusedDockFrame: DockFrameTarget? = if (dockFrameGateActive) {
    when {
      cat.isBAppActive -> DockFrameTarget.Empty(cat.hoveredDockApp)
      cat.isBInternetActive -> DockFrameTarget.Empty(null)
      else -> {
        val targetItem = if (state.dockIndex == -1 || cat.hoveredDockApp == null) {
          cat.currentReelItem
        } else {
          cat.hoveredDockPreviewItem
        }
        val path = CinemaSequenceRules.resolveBackdropPath(targetItem)
        if (targetItem != null && path.isNotBlank()) {
          DockFrameTarget.Preview(
            item = targetItem,
            backdropPath = path,
            isOwnImage = !targetItem.tmdbMatched && !targetItem.ownImageUrl.isNullOrBlank(),
          )
        } else {
          DockFrameTarget.None
        }
      }
    }
  } else {
    null
  }
  @Suppress("UNUSED_VARIABLE")
  val dockPreloadTick = state.dockPreloadVersion
  val focusedDockFrameReady = when (focusedDockFrame) {
    null -> true
    is DockFrameTarget.Empty, DockFrameTarget.None -> true
    is DockFrameTarget.Preview -> {
      val scrubHoldingEmpty = state.committedDockFrame is DockFrameTarget.Empty && state.isScrubbing
      !scrubHoldingEmpty &&
        state.backdropManager.isBackdropInMemory(focusedDockFrame.backdropPath, requireGrayscale = true) &&
        (!focusedDockFrame.isOwnImage || state.backdropManager.isOwnImageInMemory(
          url = focusedDockFrame.backdropPath,
          centerCropAspectRatio = focusedDockFrame.item.ownImageCropAspectRatio,
          requireGrayscale = true,
        ))
    }
  }
  val baseCommittedDockFrame = if (dockFrameGateActive) {
    state.committedDockFrame ?: when {
      cat.isBInternetActive -> DockFrameTarget.Empty(null)
      state.backdropDip.shownPath != null &&
        cat.currentReelItem != null &&
        CinemaSequenceRules.resolveBackdropPath(cat.currentReelItem) == state.backdropDip.shownPath ->
        DockFrameTarget.Preview(
          item = cat.currentReelItem,
          backdropPath = state.backdropDip.shownPath!!,
          isOwnImage = !cat.currentReelItem.tmdbMatched && !cat.currentReelItem.ownImageUrl.isNullOrBlank(),
        )
      else -> null
    }
  } else {
    null
  }
  val resolvedDockFrame = if (focusedDockFrame != null) {
    DockFrameHoldRules.resolve(
      current = baseCommittedDockFrame,
      focused = focusedDockFrame,
      isTargetReady = focusedDockFrameReady,
      targetLoadFailed = state.failedDockTargetKey == DockFrameHoldRules.targetKey(focusedDockFrame),
      displayedBackdropPath = state.backdropDip.shownPath,
    )
  } else {
    null
  }
  SideEffect {
    if (state.committedDockFrame != resolvedDockFrame) {
      state.committedDockFrame = resolvedDockFrame
    }
  }

  val displayedEmptyFrameActive = if (resolvedDockFrame != null) {
    resolvedDockFrame is DockFrameTarget.Empty
  } else {
    cat.isEmptyFrameActive
  }
  val displayedEmptyIsAppVariant = if (resolvedDockFrame != null) {
    (resolvedDockFrame as? DockFrameTarget.Empty)?.app != null
  } else {
    cat.isBAppActive
  }
  val displayedEmptyApp = if (resolvedDockFrame != null) {
    (resolvedDockFrame as? DockFrameTarget.Empty)?.app
  } else {
    cat.hoveredDockApp
  }

  val backdropItem: MediaItem? = when {
    state.searchOpen -> {
      if (state.searchZone == SearchZone.RESULTS && search.focusedSearchItem != null) {
        search.focusedSearchItem
      } else {
        search.searchResults.firstOrNull() ?: cat.currentReelItem
      }
    }
    displayedEmptyFrameActive -> null
    resolvedDockFrame is DockFrameTarget.Preview -> resolvedDockFrame.item
    resolvedDockFrame is DockFrameTarget.None -> null
    else -> cat.currentReelItem
  }
  val targetBackdropPath = CinemaSequenceRules.resolveBackdropPath(backdropItem)
  val leftNeighborItemIds = if (state.dockOpen && cat.hoveredDockApp != null) {
    cat.visibleApps.getOrNull(state.dockIndex - 1)
      ?.let { state.channelOrderMap[it.id] ?: it.itemIds }
      .orEmpty()
  } else {
    emptyList()
  }
  val rightNeighborItemIds = if (state.dockOpen && cat.hoveredDockApp != null) {
    cat.visibleApps.getOrNull(state.dockIndex + 1)
      ?.let { state.channelOrderMap[it.id] ?: it.itemIds }
      .orEmpty()
  } else {
    emptyList()
  }
  val memoryWindowBackdropPaths = remember(
    state.searchOpen,
    state.searchZone,
    search.searchResults,
    state.searchResultIndex,
    state.dockOpen,
    cat.hoveredDockApp,
    cat.hoveredDockItemIds,
    leftNeighborItemIds,
    rightNeighborItemIds,
    state.dockPreviewSubIndex,
    cat.activeReelItems,
    cat.safeReelIndex,
    state.cinemaMode,
    cat.itemsById,
    backdropItem,
  ) {
    when {
      state.searchOpen && state.searchZone == SearchZone.RESULTS && search.searchResults.isNotEmpty() ->
        BackdropWindowRules.computeRowWindowPaths(
          items = search.searchResults,
          focusedIndex = state.searchResultIndex,
          wrap = false,
        )
      state.searchOpen ->
        listOfNotNull(CinemaSequenceRules.resolveBackdropPath(backdropItem).takeIf { it.isNotBlank() })
      state.dockOpen && cat.hoveredDockApp != null ->
        BackdropWindowRules.computeDockWindowPaths(
          appItemIds = cat.hoveredDockItemIds,
          itemsById = cat.itemsById,
          previewSubIndex = state.dockPreviewSubIndex,
          leftNeighborItemIds = leftNeighborItemIds,
          rightNeighborItemIds = rightNeighborItemIds,
        )
      else ->
        BackdropWindowRules.computeRowWindowPaths(
          items = cat.activeReelItems,
          focusedIndex = cat.safeReelIndex,
          wrap = state.cinemaMode,
        )
    }
  }
  val activeContentItem = when {
    state.searchOpen -> search.focusedSearchItem
    state.dockOpen -> cat.hoveredDockPreviewItem ?: cat.currentReelItem
    else -> cat.currentReelItem
  }
  val firstHomeFrameSettled = state.sessionFirstInfoSettled || state.readyBackdropPath.isNotBlank() || cat.isEmptyFrameActive

  val presentation = remember(
    state.dockOpen,
    state.dockIndex,
    cat.hoveredDockApp,
    cat.hoveredDockPreviewItem,
    state.dockPreviewSubIndex,
    cat.drawerApps.size,
    cat.currentReelItem,
    state.browseArea,
    state.channelApp,
    cat.safeReelIndex,
    cat.activeReelItems.size,
    cat.visibleApps,
    state.uiLanguage,
    state.watchedOverlayIds.toMap(),
    state.watchlistOverrides.toMap(),
    state.episodeOverrides.toMap(),
    state.traktConnected,
    state.traktSnapshot,
  ) {
    buildActivePresentation(
      state = state,
      visibleApps = cat.visibleApps,
      drawerAppsSize = cat.drawerApps.size,
      channelItemsSize = cat.channelItems.size,
      hoveredDockApp = cat.hoveredDockApp,
      hoveredDockPreviewItem = cat.hoveredDockPreviewItem,
      activeReelItemsSize = cat.activeReelItems.size,
      safeReelIndex = cat.safeReelIndex,
      currentReelItem = cat.currentReelItem,
    )
  }

  val snapCinemaExit = !state.cinemaMode && (
    state.reducedMotion || state.suppressReturnHold || state.searchOpen ||
      state.appsModalOpen || state.dockOpen || state.systemBandOpen
    )
  val sceneScaleState = animateFloatAsState(
    targetValue = if (state.cinemaLayerOn) 0.78f else 1.0f,
    animationSpec = tween(
      durationMillis = if (snapCinemaExit || state.cinemaSnapped) 0 else FrameMotion.CINEMA_MS,
      easing = FrameMotion.Slow,
    ),
    label = "cinemaSceneScale",
  )
  val cinemaBarFractionState = animateFloatAsState(
    targetValue = if (state.cinemaLayerOn) 0.11f else 0f,
    animationSpec = tween(
      durationMillis = if (snapCinemaExit || state.cinemaSnapped) 0 else FrameMotion.CINEMA_MS,
      easing = FrameMotion.Slow,
    ),
    label = "cinemaBars",
  )
  val grayscaleLocked = when {
    state.searchOpen -> state.searchZone == SearchZone.KEYBOARD
    state.appsModalOpen -> true
    else -> state.dockOpen || state.systemBandOpen
  }
  val backdropDimAlpha = when {
    state.appsModalOpen -> 0.68f
    state.searchOpen && state.searchZone == SearchZone.KEYBOARD -> 0.50f
    state.searchOpen -> 0f
    state.systemBandOpen -> 0.50f
    state.dockOpen -> 0.50f
    else -> 0f
  }

  val activeOwnImageItem = backdropItem?.takeIf {
    !it.tmdbMatched && !it.ownImageUrl.isNullOrBlank() && !displayedEmptyFrameActive
  }
  val isCOwnImageActive = activeOwnImageItem != null &&
    !state.searchOpen && !state.appsModalOpen && !state.cinemaLayerOn && !state.cinemaReturning
  val activeOwnPath = activeOwnImageItem?.let { CinemaSequenceRules.resolveBackdropPath(it) }
  val effectiveOwnAssets = activeOwnImageItem?.let { item ->
    val url = item.ownImageUrl ?: return@let null
    state.backdropManager.peekOwnImageInMemory(
      url = url,
      centerCropAspectRatio = item.ownImageCropAspectRatio,
      requireGrayscale = true,
    ) ?: state.activeOwnImageAssets?.takeIf {
      state.backdropManager.isOwnImageAssetsFor(it, url, item.ownImageCropAspectRatio)
    }
  }
  val resolvedOwn = if (displayedEmptyFrameActive) {
    null
  } else {
    OwnImageDipRules.resolve(
      state.backdropDip.shownPath,
      state.displayedOwn,
      activeOwnPath,
      effectiveOwnAssets,
    )
  }
  SideEffect { if (state.displayedOwn != resolvedOwn) state.displayedOwn = resolvedOwn }
  val ownImageRectActive = resolvedOwn != null && !state.searchOpen && !state.appsModalOpen
  val ownImageCoverActive = !state.searchOpen && !state.appsModalOpen &&
    (resolvedOwn != null || (activeOwnPath != null && state.backdropDip.shownPath == activeOwnPath))
  val ownImageZoomPivot: Pair<Float, Float> = remember(resolvedOwn?.first, state.cinemaPlacements.size) {
    val path = resolvedOwn?.first
    val placement = path?.let { p ->
      (cat.channelItems.asSequence() + cat.homeItems.asSequence())
        .firstOrNull { CinemaSequenceRules.resolveBackdropPath(it) == p }
        ?.let { state.cinemaPlacements[it.id] }
    }
    val best = placement?.best
    OwnImageCinemaRules.zoomPivot(
      best?.let { DesignRect(it.xFraction, it.yFraction, it.wFraction, it.hFraction) },
    )
  }
  val ownImageCinemaProgress = animateFloatAsState(
    targetValue = if (state.cinemaLayerOn && !state.cinemaOnNowRedirect) 1f else 0f,
    animationSpec = tween(
      durationMillis = if (snapCinemaExit || state.cinemaSnapped) 0 else FrameMotion.CINEMA_MS,
      easing = FrameMotion.Slow,
    ),
    label = "ownImageCinemaProgress",
  )
  val ownImageLayerAlpha = animateFloatAsState(
    targetValue = when {
      state.castPanelItem != null -> 0f
      state.systemBandOpen -> 0.25f
      else -> 1f
    },
    animationSpec = tween(durationMillis = if (state.reducedMotion) 0 else 600, easing = FrameMotion.Ease),
    label = "ownImageLayerAlpha",
  )

  return StageDerivedState(
    searchKeyboardTokens = search.searchKeyboardTokens,
    searchKeyboardFocusable = search.searchKeyboardFocusable,
    allCatalogItems = cat.allCatalogItems,
    itemsById = cat.itemsById,
    visibleApps = cat.visibleApps,
    drawerApps = cat.drawerApps,
    netflixThirdItemId = cat.netflixThirdItemId,
    homeItems = cat.homeItems,
    channelItems = cat.channelItems,
    activeReelItems = cat.activeReelItems,
    safeReelIndex = cat.safeReelIndex,
    currentReelItem = cat.currentReelItem,
    hoveredDockApp = cat.hoveredDockApp,
    hoveredDockItemIds = cat.hoveredDockItemIds,
    hoveredDockPreviewItem = cat.hoveredDockPreviewItem,
    effectiveOffline = cat.effectiveOffline,
    effectiveCacheEmpty = cat.effectiveCacheEmpty,
    isBAppActive = cat.isBAppActive,
    isBInternetActive = cat.isBInternetActive,
    isEmptyFrameActive = cat.isEmptyFrameActive,
    focusedDockFrame = focusedDockFrame,
    committedDockFrame = resolvedDockFrame,
    displayedEmptyFrameActive = displayedEmptyFrameActive,
    displayedEmptyIsAppVariant = displayedEmptyIsAppVariant,
    displayedEmptyApp = displayedEmptyApp,
    notInAppsById = search.notInAppsById,
    searchResults = search.searchResults,
    searchAvailCount = search.searchAvailCount,
    searchDividerIndex = search.searchDividerIndex,
    focusedSearchItem = search.focusedSearchItem,
    lockedButtonWidthDp = search.lockedButtonWidthDp,
    backdropItem = backdropItem,
    targetBackdropPath = targetBackdropPath,
    memoryWindowBackdropPaths = memoryWindowBackdropPaths,
    activeContentItem = activeContentItem,
    firstHomeFrameSettled = firstHomeFrameSettled,
    presentation = presentation,
    sceneScaleState = sceneScaleState,
    cinemaBarFractionState = cinemaBarFractionState,
    grayscaleLocked = grayscaleLocked,
    backdropDimAlpha = backdropDimAlpha,
    activeOwnImageItem = activeOwnImageItem,
    isCOwnImageActive = isCOwnImageActive,
    activeOwnPath = activeOwnPath,
    resolvedOwn = resolvedOwn,
    ownImageRectActive = ownImageRectActive,
    ownImageCoverActive = ownImageCoverActive,
    ownImageZoomPivot = ownImageZoomPivot,
    ownImageCinemaProgress = ownImageCinemaProgress,
    ownImageLayerAlpha = ownImageLayerAlpha,
  )
}
