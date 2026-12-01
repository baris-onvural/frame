package app.frame.launcher.ui.stage

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Paint as AndroidPaint
import android.graphics.Typeface
import android.os.Build
import android.util.Log
import androidx.annotation.StringRes
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.keyframes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import app.frame.launcher.R
import app.frame.launcher.data.ProviderMapRepository
import app.frame.launcher.data.model.AppEntry
import app.frame.launcher.data.model.MediaItem
import app.frame.launcher.domain.rules.CinemaSlateRules
import app.frame.launcher.domain.rules.CinemaZonePlacement
import app.frame.launcher.domain.rules.ContentMenuRules
import app.frame.launcher.domain.rules.LiveDataRules
import app.frame.launcher.domain.rules.formatUppercaseWithProperName
import app.frame.launcher.domain.rules.uppercaseUiText
import app.frame.launcher.ui.theme.ArchivoW600Wdth100
import app.frame.launcher.ui.theme.FrameMotion
import app.frame.launcher.ui.theme.FrameTypography
import java.io.File
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

internal const val STAGE_TAG = "FrameStage1"
internal const val PROPER_NAME_SENTINEL = "\u0000__APP__\u0000"
const val ACTION_DEBUG_CMD = "app.frame.launcher.DEBUG_CMD"

internal enum class BrowseArea { HOME, CHANNEL }

internal enum class DockLogoMode(@param:StringRes val labelRes: Int) {
  COLOR_AUTO(R.string.dock_logo_mode_color_focus),
  FORCE_MONO(R.string.dock_logo_mode_mono),
  FORCE_TEXT(R.string.dock_logo_mode_text),
}

internal enum class SearchZone { KEYBOARD, RESULTS }

internal enum class DebugErrState { NONE, A, B, B2, C, CPOSTER }

internal data class SavedPreErrView(
  val browseArea: BrowseArea,
  val channelAppId: String?,
  val homeIndex: Int,
  val channelIndex: Int,
  val dockOpen: Boolean,
  val dockIndex: Int,
)

internal data class ActivePresentation(
  val key: String,
  val eyebrow: String,
  val isDockSearch: Boolean,
  val isDockDrawer: Boolean = false,
  val isEmptyApp: Boolean,
  val dockApp: AppEntry?,
  val item: MediaItem?,
  val providers: List<AppEntry>,
  val showTrailerBadge: Boolean,
  val showOptionsBadge: Boolean = false,
  @param:StringRes val optionsHoldLabelRes: Int = R.string.trailer_badge_hold,
  val buttonProgress: Float?,
)

internal data class DisplayedCinemaFrame(
  val item: MediaItem,
  val providerNames: List<String>,
  val inChannel: Boolean,
  val channelApp: AppEntry?,
  val isWatched: Boolean,
  val placement: CinemaZonePlacement?,
  val logoPair: ClearLogoPair?,
)

internal data class DrawerCardBounds(
  val leftPx: Float,
  val topPx: Float,
  val rightPx: Float,
  val bottomPx: Float,
) {
  val centerXPx: Float get() = (leftPx + rightPx) * 0.5f
}

internal const val PLAY_STORE_PACKAGE = "com.android.vending"
internal const val DRAWER_SAFE_PX = 120f
internal const val DRAWER_NAT_PX = 320f
internal const val DRAWER_GAP_PX = 48f
internal const val DRAWER_SW_PX = 1920f - 2f * DRAWER_SAFE_PX // 1680f
internal val DRAWER_COLS = ceil((DRAWER_SW_PX + DRAWER_GAP_PX) / (DRAWER_NAT_PX + DRAWER_GAP_PX)).toInt() // 5
internal val DRAWER_CW_PX = (DRAWER_SW_PX - (DRAWER_COLS - 1) * DRAWER_GAP_PX) / DRAWER_COLS // 297.6f
internal val DRAWER_CH_PX = DRAWER_CW_PX * 9f / 16f // 167.4f
internal val DRAWER_ROW_PX = DRAWER_CH_PX + DRAWER_GAP_PX // 215.4f
internal const val DRAWER_VIS_ROWS = 3

internal fun resolvePrimaryApp(
  item: MediaItem?,
  candidateApps: List<AppEntry>,
  appsById: Map<String, AppEntry> = emptyMap(),
): AppEntry? = CinemaSlateRules.resolvePrimaryApp(item, candidateApps, appsById)

internal fun resolveVisibleProviders(
  item: MediaItem,
  primaryApp: AppEntry?,
  candidateApps: List<AppEntry>,
  appsById: Map<String, AppEntry> = emptyMap(),
): List<AppEntry> = CinemaSlateRules.resolveVisibleProviders(item, primaryApp, candidateApps, appsById)

internal fun isUserInstalledAppFlags(applicationFlags: Int): Boolean =
  (applicationFlags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) == 0

internal fun queryInstalledLeanbackApps(
  context: Context,
  providerMapRepository: ProviderMapRepository,
  catalogAppsByPkg: Map<String, AppEntry>,
): List<AppEntry> {
  val pm = context.packageManager
  val ownPkg = context.packageName
  val seen = LinkedHashMap<String, AppEntry>()

  fun addResolved(ri: android.content.pm.ResolveInfo, requireUserInstalled: Boolean) {
    val ai = ri.activityInfo ?: return
    val pkg = ai.packageName ?: return
    if (pkg == ownPkg || pkg == PLAY_STORE_PACKAGE || seen.containsKey(pkg)) return
    if (requireUserInstalled) {
      val appFlags = ai.applicationInfo?.flags ?: return
      if (!isUserInstalledAppFlags(appFlags)) return
    }
    val catalogEntry = catalogAppsByPkg[pkg]
    if (catalogEntry != null) {
      seen[pkg] = catalogEntry.copy(installed = true)
      return
    }
    val provider = providerMapRepository.byPackage[pkg]
    val label = runCatching { ri.loadLabel(pm).toString() }.getOrNull()
      ?.takeIf { it.isNotBlank() }
      ?: runCatching {
        val appInfo = pm.getApplicationInfo(pkg, 0)
        pm.getApplicationLabel(appInfo).toString()
      }.getOrNull()
      ?.takeIf { it.isNotBlank() }
      ?: provider?.name
      ?: pkg
    seen[pkg] = AppEntry(
      id = provider?.id ?: "pkg:$pkg",
      name = label,
      role = LiveDataRules.ROLE_APP,
      packageName = pkg,
      logoPath = provider?.logoPath,
      aggregator = provider?.aggregator ?: false,
      itemIds = emptyList(),
      installed = true,
    )
  }

  val leanbackIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
  runCatching { pm.queryIntentActivities(leanbackIntent, 0) }.getOrNull().orEmpty()
    .forEach { addResolved(it, requireUserInstalled = false) }

  // §8.11 Include user-installed (sideloaded) non-Leanback apps without pulling in system clutter.
  val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
  runCatching { pm.queryIntentActivities(launcherIntent, 0) }.getOrNull().orEmpty()
    .forEach { addResolved(it, requireUserInstalled = true) }

  providerMapRepository.entries.forEach { provider ->
    provider.allPackageNames().forEach { pkg ->
      if (seen.containsKey(pkg) || pkg == ownPkg || pkg == PLAY_STORE_PACKAGE) return@forEach
      val hasIntent = pm.getLeanbackLaunchIntentForPackage(pkg) != null || pm.getLaunchIntentForPackage(pkg) != null
      if (!hasIntent) return@forEach
      val catalogEntry = catalogAppsByPkg[pkg]
      seen[pkg] = catalogEntry?.copy(installed = true) ?: AppEntry(
        id = provider.id,
        name = provider.name,
        role = LiveDataRules.ROLE_APP,
        packageName = pkg,
        logoPath = provider.logoPath,
        aggregator = provider.aggregator,
        itemIds = emptyList(),
        installed = true,
      )
    }
  }
  return seen.values.toList()
}

internal val SEARCH_MENU_OPTIONS = listOf(
  R.string.menu_search_in_app,
  R.string.menu_move,
  R.string.menu_move_to_drawer,
  R.string.menu_app_info,
)

internal val UNINSTALLED_DOCK_MENU_OPTIONS = listOf(
  R.string.menu_search_in_app,
  R.string.menu_move,
  R.string.menu_remove_from_dock,
  R.string.menu_open_in_play_store,
)

internal val DRAWER_MENU_OPTIONS = listOf(
  R.string.menu_move_to_dock,
  R.string.menu_hide_app,
  R.string.menu_app_info,
)

internal fun foldSearchText(raw: String, locale: Locale): String =
  app.frame.launcher.domain.rules.SearchRules.foldSearchText(raw, locale)

internal val DEMO_INSTALLED_APPS: List<AppEntry> = listOf(
  AppEntry(id = "demo_hbomax", name = "HBO Max", role = "series", packageName = "com.wbd.stream", logoPath = null, itemIds = emptyList()),
  AppEntry(id = "demo_spotify", name = "Spotify", role = "music", packageName = "com.spotify.tv.android", logoPath = null, itemIds = emptyList()),
  AppEntry(id = "demo_plex", name = "Plex", role = "media", packageName = "com.plexapp.android", logoPath = null, itemIds = emptyList()),
  AppEntry(id = "demo_tabii", name = "tabii", role = "local", packageName = "com.trt.tabii", logoPath = null, itemIds = emptyList()),
  AppEntry(id = "demo_exxen", name = "Exxen", role = "series", packageName = "com.exxen.android", logoPath = null, itemIds = emptyList()),
  AppEntry(id = "demo_gain", name = "Gain", role = "local", packageName = "com.gain.tv", logoPath = null, itemIds = emptyList()),
  AppEntry(id = "demo_kodi", name = "Kodi", role = "media", packageName = "org.xbmc.kodi", logoPath = null, itemIds = emptyList()),
  AppEntry(id = "demo_vlc", name = "VLC", role = "player", packageName = "org.videolan.vlc", logoPath = null, itemIds = emptyList()),
  AppEntry(id = "demo_trtizle", name = "TRT \u0130zle", role = "local", packageName = "com.trt.izle", logoPath = null, itemIds = emptyList()),
  AppEntry(id = "demo_applemusic", name = "Apple Music", role = "music", packageName = "com.apple.android.music", logoPath = null, itemIds = emptyList()),
)

internal class BumpDriver {
  val offsetX = Animatable(0f)
  val offsetY = Animatable(0f)
  private var job: Job? = null

  fun trigger(
    scope: CoroutineScope,
    dxPx: Float,
    dyPx: Float,
    reducedMotion: Boolean,
  ) {
    if (reducedMotion || (dxPx == 0f && dyPx == 0f)) return
    job?.cancel()
    job = scope.launch {
      offsetX.snapTo(0f)
      offsetY.snapTo(0f)
      coroutineScope {
        if (dxPx != 0f) {
          launch {
            offsetX.animateTo(
              targetValue = 0f,
              animationSpec = keyframes {
                durationMillis = 300
                0f at 0 using FrameMotion.Bump
                dxPx at 150 using FrameMotion.Bump
                0f at 300
              },
            )
          }
        }
        if (dyPx != 0f) {
          launch {
            offsetY.animateTo(
              targetValue = 0f,
              animationSpec = keyframes {
                durationMillis = 300
                0f at 0 using FrameMotion.Bump
                dyPx at 150 using FrameMotion.Bump
                0f at 300
              },
            )
          }
        }
      }
    }
  }
}

internal fun verifyArchivoWidthAxisAndSignature(
  context: Context,
  textMeasurer: TextMeasurer,
) {
  val compose125 = textMeasurer.measure(
    text = AnnotatedString("FRAME"),
    style = FrameTypography.fmark,
    constraints = Constraints(),
    maxLines = 1,
  )
  val compose100 = textMeasurer.measure(
    text = AnnotatedString("FRAME"),
    style = FrameTypography.fmark.copy(fontFamily = ArchivoW600Wdth100),
    constraints = Constraints(),
    maxLines = 1,
  )
  val inkRight125 = runCatching { compose125.getBoundingBox(4).right }.getOrDefault(compose125.size.width.toFloat())
  val fCornerPx = 20f
  val gapPx = 16f
  val totalBoxPx = fCornerPx + gapPx + compose125.size.width
  val totalInkPx = fCornerPx + gapPx + inkRight125

  var native100 = -1f
  var native125 = -1f
  if (Build.VERSION.SDK_INT >= 26) {
    runCatching {
      val fontFile = File(context.cacheDir, "archivo_verify.ttf").also { f ->
        if (!f.exists()) {
          context.resources.openRawResource(R.font.archivo_variable).use { input ->
            f.outputStream().use { out -> input.copyTo(out) }
          }
        }
      }
      val tf100 = Typeface.Builder(fontFile)
        .setFontVariationSettings("'wght' 600, 'wdth' 100")
        .build()
      val tf125 = Typeface.Builder(fontFile)
        .setFontVariationSettings("'wght' 600, 'wdth' 125")
        .build()
      val p = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        textSize = 19f
        letterSpacing = 0.42f
      }
      p.typeface = tf100
      native100 = p.measureText("FRAME")
      p.typeface = tf125
      native125 = p.measureText("FRAME")
    }
  }

  Log.i(
    STAGE_TAG,
    "Rule §3.1 Archivo check: compose_wdth100=${compose100.size.width}px " +
      "compose_wdth125=${compose125.size.width}px inkRight125=${"%.1f".format(inkRight125)}px | " +
      "native_wdth100=${"%.1f".format(native100)}px native_wdth125=${"%.1f".format(native125)}px | " +
      "FRAME_signature_box=${totalBoxPx.roundToInt()}px FRAME_signature_ink=${"%.1f".format(totalInkPx)}px",
  )
}

@Composable
internal fun SearchAppsShadeOverlay(modifier: Modifier = Modifier) {
  Canvas(modifier = modifier.fillMaxSize()) {
    drawRect(
      brush = Brush.horizontalGradient(
        0.00f to Color(0xE6050505),
        0.45f to Color(0x80050505),
        0.78f to Color(0x1F050505),
      ),
    )
    drawRect(
      brush = Brush.verticalGradient(
        0.00f to Color(0xCC050505),
        0.38f to Color.Transparent,
      ),
    )
    drawRect(
      brush = Brush.verticalGradient(
        0.45f to Color.Transparent,
        1.00f to Color(0xF2050505),
      ),
    )
  }
}

@Composable
internal fun VectorIcon(
  imageVector: ImageVector,
  tint: Color,
  width: Dp,
  height: Dp,
  modifier: Modifier = Modifier,
) {
  Image(
    painter = rememberVectorPainter(imageVector),
    contentDescription = null,
    colorFilter = ColorFilter.tint(tint),
    modifier = modifier.size(width = width, height = height),
  )
}

internal fun isPackageInstalled(context: Context, packageName: String): Boolean {
  return try {
    context.packageManager.getPackageInfo(packageName, PackageManager.MATCH_ALL)
    true
  } catch (_: Throwable) {
    false
  }
}

internal fun buildActivePresentation(
  state: StageStateHolder,
  visibleApps: List<AppEntry>,
  drawerAppsSize: Int,
  channelItemsSize: Int,
  hoveredDockApp: AppEntry?,
  hoveredDockPreviewItem: MediaItem?,
  activeReelItemsSize: Int,
  safeReelIndex: Int,
  currentReelItem: MediaItem?,
): ActivePresentation {
  val resources = state.resources
  val uiLanguage = state.uiLanguage
  return when {
    state.dockOpen && state.dockIndex == -1 -> ActivePresentation(
      key = "dock_search",
      eyebrow = uppercaseUiText(resources.getString(R.string.eyebrow_search), uiLanguage),
      isDockSearch = true,
      isEmptyApp = false,
      dockApp = null,
      item = null,
      providers = emptyList(),
      showTrailerBadge = false,
      buttonProgress = null,
    )
    state.dockOpen && state.dockIndex == visibleApps.size -> ActivePresentation(
      key = "dock_drawer_$drawerAppsSize",
      eyebrow = uppercaseUiText(resources.getString(R.string.eyebrow_apps), uiLanguage),
      isDockSearch = false,
      isDockDrawer = true,
      isEmptyApp = false,
      dockApp = null,
      item = null,
      providers = emptyList(),
      showTrailerBadge = false,
      buttonProgress = null,
    )
    state.dockOpen && hoveredDockApp != null -> buildDockPreviewPresentation(
      state = state,
      hoveredDockApp = hoveredDockApp,
      hoveredDockPreviewItem = hoveredDockPreviewItem,
    )
    state.browseArea == BrowseArea.CHANNEL && state.channelApp != null && currentReelItem != null ->
      buildChannelPresentation(
        state = state,
        channelApp = state.channelApp!!,
        currentReelItem = currentReelItem,
        safeReelIndex = safeReelIndex,
        channelItemsSize = channelItemsSize,
        visibleApps = visibleApps,
      )
    currentReelItem != null -> buildHomePresentation(
      state = state,
      currentReelItem = currentReelItem,
      visibleApps = visibleApps,
    )
    else -> ActivePresentation(
      key = "empty",
      eyebrow = "FRAME",
      isDockSearch = false,
      isEmptyApp = false,
      dockApp = null,
      item = null,
      providers = emptyList(),
      showTrailerBadge = false,
      buttonProgress = null,
    )
  }
}

private fun buildDockPreviewPresentation(
  state: StageStateHolder,
  hoveredDockApp: AppEntry,
  hoveredDockPreviewItem: MediaItem?,
): ActivePresentation {
  val resources = state.resources
  val uiLanguage = state.uiLanguage
  if (hoveredDockPreviewItem == null) {
    return ActivePresentation(
      key = "dock_empty_${hoveredDockApp.id}",
      eyebrow = formatUppercaseWithProperName(
        templateWithSentinel = resources.getString(R.string.eyebrow_newly_installed, PROPER_NAME_SENTINEL),
        sentinel = PROPER_NAME_SENTINEL,
        properName = hoveredDockApp.name,
        uiLanguageTag = uiLanguage,
      ),
      isDockSearch = false,
      isEmptyApp = true,
      dockApp = hoveredDockApp,
      item = null,
      providers = emptyList(),
      showTrailerBadge = false,
      buttonProgress = null,
    )
  }
  val total = hoveredDockApp.itemIds.size.coerceAtLeast(1)
  val rawPreviewEyebrow = String.format(
    Locale.ROOT,
    resources.getString(R.string.eyebrow_preview_counter),
    PROPER_NAME_SENTINEL,
    (state.dockPreviewSubIndex % total) + 1,
    total,
  )
  return ActivePresentation(
    key = "dock_${hoveredDockApp.id}_${hoveredDockPreviewItem.id}",
    eyebrow = formatUppercaseWithProperName(
      templateWithSentinel = rawPreviewEyebrow,
      sentinel = PROPER_NAME_SENTINEL,
      properName = hoveredDockApp.name,
      uiLanguageTag = uiLanguage,
    ),
    isDockSearch = false,
    isEmptyApp = false,
    dockApp = hoveredDockApp,
    item = hoveredDockPreviewItem,
    providers = emptyList(),
    showTrailerBadge = false,
    buttonProgress = null,
  )
}

private fun buildChannelPresentation(
  state: StageStateHolder,
  channelApp: AppEntry,
  currentReelItem: MediaItem,
  safeReelIndex: Int,
  channelItemsSize: Int,
  visibleApps: List<AppEntry>,
): ActivePresentation {
  val resources = state.resources
  val uiLanguage = state.uiLanguage
  val normKind = LiveDataRules.normalizeKind(currentReelItem.kind)
  val normReason = LiveDataRules.normalizeReason(currentReelItem.homeReason)
  val isWatched = state.watchedOverlayIds[currentReelItem.id] == true
  val statusTag = when {
    isWatched -> uppercaseUiText(resources.getString(R.string.eyebrow_watched), uiLanguage)
    currentReelItem.live || normReason == LiveDataRules.REASON_LIVE ->
      uppercaseUiText(resources.getString(R.string.eyebrow_live), uiLanguage)
    currentReelItem.progress != null || normReason == LiveDataRules.REASON_WATCH_NEXT ->
      uppercaseUiText(resources.getString(R.string.eyebrow_continue), uiLanguage)
    normReason == LiveDataRules.REASON_WATCHLIST ->
      uppercaseUiText(resources.getString(R.string.eyebrow_watchlist), uiLanguage)
    normKind == LiveDataRules.KIND_TRAILER || normReason == LiveDataRules.REASON_UPCOMING ->
      uppercaseUiText(resources.getString(R.string.eyebrow_upcoming), uiLanguage)
    else -> ""
  }
  val provs = resolveVisibleProviders(
    item = currentReelItem,
    primaryApp = channelApp,
    candidateApps = visibleApps,
    appsById = state.appsById,
  )
  val isFilmSeries = ContentMenuRules.isFilmOrSeries(currentReelItem)
  val showHoldBadge = if (isFilmSeries) {
    state.buildContentMenuOptions(currentReelItem).isNotEmpty()
  } else {
    !currentReelItem.trailerKey.isNullOrBlank()
  }
  return ActivePresentation(
    key = "item_${currentReelItem.id}_ch",
    eyebrow = statusTag,
    isDockSearch = false,
    isEmptyApp = false,
    dockApp = null,
    item = currentReelItem,
    providers = provs,
    showTrailerBadge = !currentReelItem.trailerKey.isNullOrBlank(),
    showOptionsBadge = showHoldBadge,
    optionsHoldLabelRes = if (isFilmSeries) R.string.options_badge_hold else R.string.trailer_badge_hold,
    buttonProgress = if (isWatched) null else currentReelItem.progress,
  )
}

private fun buildHomePresentation(
  state: StageStateHolder,
  currentReelItem: MediaItem,
  visibleApps: List<AppEntry>,
): ActivePresentation {
  val resources = state.resources
  val uiLanguage = state.uiLanguage
  val isWatched = state.watchedOverlayIds[currentReelItem.id] == true
  val statusTag = CinemaSlateRules.nowStatusText(resources, currentReelItem, uiLanguage, isWatched)
  val primary = resolvePrimaryApp(currentReelItem, visibleApps, state.appsById)
  val provs = resolveVisibleProviders(
    item = currentReelItem,
    primaryApp = primary,
    candidateApps = visibleApps,
    appsById = state.appsById,
  )
  val isFilmSeries = ContentMenuRules.isFilmOrSeries(currentReelItem)
  val showHoldBadge = if (isFilmSeries) {
    state.buildContentMenuOptions(currentReelItem).isNotEmpty()
  } else {
    !currentReelItem.trailerKey.isNullOrBlank()
  }
  return ActivePresentation(
    key = "item_${currentReelItem.id}_home",
    eyebrow = statusTag,
    isDockSearch = false,
    isEmptyApp = false,
    dockApp = null,
    item = currentReelItem,
    providers = provs,
    showTrailerBadge = !currentReelItem.trailerKey.isNullOrBlank(),
    showOptionsBadge = showHoldBadge,
    optionsHoldLabelRes = if (isFilmSeries) R.string.options_badge_hold else R.string.trailer_badge_hold,
    buttonProgress = if (isWatched) null else currentReelItem.progress,
  )
}

internal fun computeSearchResults(
  searchOpen: Boolean,
  searchPersonId: Int?,
  searchPersonResults: List<MediaItem>,
  searchPersonNotInApps: Set<String>,
  searchScopeApp: AppEntry?,
  searchQuery: String,
  visibleApps: List<AppEntry>,
  itemsById: Map<String, MediaItem>,
  tmdbEntries: List<app.frame.launcher.domain.rules.SearchRules.TmdbSearchEntry>,
  tmdbNotInApps: Set<String>,
  currentLocale: Locale,
): app.frame.launcher.domain.rules.SearchRules.MergeResult {
  if (!searchOpen) {
    return app.frame.launcher.domain.rules.SearchRules.MergeResult(emptyList(), 0, 0, emptySet())
  }
  if (searchPersonId != null) {
    val avail = searchPersonResults.count { it.id !in searchPersonNotInApps }
    val firstNotInApps = searchPersonResults.indexOfFirst { it.id in searchPersonNotInApps }
    val divider = if (firstNotInApps < 0) searchPersonResults.size else firstNotInApps
    return app.frame.launcher.domain.rules.SearchRules.MergeResult(
      items = searchPersonResults,
      inAppsCount = avail,
      dividerIndex = divider,
      notInAppsIds = searchPersonNotInApps,
    )
  }
  val q = foldSearchText(searchQuery.trim(), currentLocale)
  if (q.isEmpty()) {
    return app.frame.launcher.domain.rules.SearchRules.MergeResult(emptyList(), 0, 0, emptySet())
  }
  val isTitle: (MediaItem) -> Boolean = {
    val normKind = LiveDataRules.normalizeKind(it.kind)
    normKind == LiveDataRules.KIND_MOVIE || normKind == LiveDataRules.KIND_SERIES
  }
  val poolApps = searchScopeApp?.let { listOf(it) } ?: visibleApps
  val inAppsPool = poolApps.flatMap { app -> app.itemIds.mapNotNull { itemsById[it] } }
    .filter(isTitle)
    .distinctBy { it.id }

  val localMatches = inAppsPool.filter { foldSearchText(it.title, currentLocale).contains(q) }
  val installedDockAppIds = visibleApps.filter { it.installed }.mapTo(mutableSetOf()) { it.id }
  val allDockAppIds = visibleApps.mapTo(mutableSetOf()) { it.id }

  val merged = app.frame.launcher.domain.rules.SearchRules.mergeAndOrder(
    localMatches = localMatches,
    tmdbEntries = tmdbEntries,
    query = searchQuery,
    locale = currentLocale,
    installedDockAppIds = installedDockAppIds,
    allDockAppIds = allDockAppIds,
    scopedAppId = searchScopeApp?.id,
  )
  val effectiveNotInApps = if (searchScopeApp == null) {
    merged.notInAppsIds + tmdbNotInApps.filter { id -> merged.items.any { it.id == id && it.mediaType != "person" } }
  } else {
    merged.notInAppsIds
  }
  return merged.copy(notInAppsIds = effectiveNotInApps)
}
