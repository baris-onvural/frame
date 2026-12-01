package app.frame.launcher.ui.onboarding

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.view.KeyEvent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.tv.material3.Text
import app.frame.launcher.BuildConfig
import app.frame.launcher.R
import app.frame.launcher.data.FramePreferences
import app.frame.launcher.data.LanguagePreferencesRules
import app.frame.launcher.data.PlatformLogoBundle
import app.frame.launcher.data.ProviderMapRepository
import app.frame.launcher.data.SetupLanguageChoices
import app.frame.launcher.data.live.LiveCatalogRepository
import app.frame.launcher.data.live.SetupPrepState
import app.frame.launcher.data.tmdb.TmdbDetailResponse
import app.frame.launcher.data.trakt.TraktClient
import app.frame.launcher.data.trakt.TraktTokenPollResult
import app.frame.launcher.domain.rules.CountryNameRules
import app.frame.launcher.domain.rules.SetupReadinessRules
import app.frame.launcher.domain.rules.LocalUiLanguage
import app.frame.launcher.domain.rules.LogoAnalyzer
import app.frame.launcher.domain.rules.LogoGridScale
import app.frame.launcher.domain.rules.LogoInkEqualizer
import app.frame.launcher.domain.rules.LogoProfile
import app.frame.launcher.domain.rules.SetupPlatformOption
import app.frame.launcher.domain.rules.SetupPlatformRules
import app.frame.launcher.domain.rules.SetupPlatformsPlan
import app.frame.launcher.domain.rules.TelemetryConsentRules
import app.frame.launcher.domain.rules.localeForLanguageTag
import app.frame.launcher.domain.rules.uppercaseUiText
import app.frame.launcher.ui.backdrop.BackdropAssets
import app.frame.launcher.ui.backdrop.BackdropLayer
import app.frame.launcher.ui.backdrop.BackdropManager
import app.frame.launcher.ui.backdrop.FilmGrainLayer
import app.frame.launcher.ui.components.ActionButton
import app.frame.launcher.ui.components.CornerSize
import app.frame.launcher.ui.components.Corners
import app.frame.launcher.ui.components.FocusScale
import app.frame.launcher.ui.components.FrameCorners
import app.frame.launcher.ui.components.LoadingState
import app.frame.launcher.ui.components.LoadingVariant
import app.frame.launcher.ui.components.NoticeData
import app.frame.launcher.ui.components.NoticeHost
import app.frame.launcher.ui.components.ProgressLine
import app.frame.launcher.ui.components.ScreenHint
import app.frame.launcher.ui.icons.FrameIcons
import app.frame.launcher.ui.stage.ClearLogoManager
import app.frame.launcher.ui.stage.ClearLogoPair
import app.frame.launcher.ui.stage.VectorIcon
import app.frame.launcher.ui.theme.ArchivoW400Wdth100
import app.frame.launcher.ui.theme.ArchivoW400Wdth112
import app.frame.launcher.ui.theme.ArchivoW700Wdth118
import app.frame.launcher.ui.theme.ArchivoW700Wdth125
import app.frame.launcher.ui.theme.ArchivoW800Wdth118
import app.frame.launcher.ui.theme.CapHeightTrimLineStyle
import app.frame.launcher.ui.theme.CapHeightTrimPlatformStyle
import app.frame.launcher.ui.theme.FrameColors
import app.frame.launcher.ui.theme.FrameMotion
import app.frame.launcher.ui.theme.FrameTypography
import app.frame.launcher.ui.theme.IBMPlexMonoFamily
import app.frame.launcher.ui.theme.NaturalLineStyle
import app.frame.launcher.ui.theme.pxToDp
import app.frame.launcher.ui.theme.pxToSp
import app.frame.launcher.ui.theme.rememberReducedMotion
import java.net.URLEncoder
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun SetupFlowOverlay(
  hasPreGrantedPermission: Boolean,
  providerMapRepository: ProviderMapRepository,
  logoAnalyzer: LogoAnalyzer,
  backdropManager: BackdropManager,
  clearLogoManager: ClearLogoManager,
  liveCatalogRepository: LiveCatalogRepository,
  framePreferences: FramePreferences,
  traktClient: TraktClient,
  initialSelectedPlatformIds: List<String>? = null,
  initialLanguages: SetupLanguageChoices,
  editStep: SetupStepId? = null,
  initialTraktConnected: Boolean = false,
  initialTraktUsername: String? = null,
  initialTraktWatchlistCount: Int = 0,
  debugStepOverride: Int?,
  debugGrantedOverride: Boolean?,
  debugReplayToken: Int,
  grainShiftEnabled: Boolean,
  onUiLanguageChange: (String) -> Unit,
  onAcceptDataNotice: () -> Unit = {},
  onStandaloneDataAccepted: () -> Unit = {},
  onRequestPermission: ((Boolean) -> Unit) -> Unit,
  onEnterIntroReel: (selectedPlatformIds: List<String>, languageChoices: SetupLanguageChoices) -> Unit,
  onEditPlatformsComplete: (selectedPlatformIds: List<String>) -> Unit = {},
  onEditLanguagesComplete: (languageChoices: SetupLanguageChoices) -> Unit = {},
  onEditTraktConnected: () -> Unit = {},
  onEditTraktDisconnected: () -> Unit = {},
  onEditAccountComplete: () -> Unit = {},
  onEditPermissionComplete: (newlyGranted: Boolean) -> Unit = {},
  onRegisterEditIdleClose: ((() -> Unit)?) -> Unit = {},
  modifier: Modifier = Modifier,
) {
  val uiLanguage = LocalUiLanguage.current
  val reducedMotion = rememberReducedMotion()
  val coroutineScope = rememberCoroutineScope()
  val focusRequester = remember { FocusRequester() }

  DisposableEffect(logoAnalyzer) {
    onDispose { logoAnalyzer.clearSetupCardCache() }
  }

  val liveCatalog by liveCatalogRepository.catalogFlow.collectAsState()
  val prepState by liveCatalogRepository.setupPrepState.collectAsState()
  // §8.12 One animated fill shared by both inline counter and Final touches so Final touches begins
  // at the counter's exact fill and moves linearly over 300 ms without any drift or restart.
  val animatedPrepFill by animateFloatAsState(
    targetValue = prepState.fraction.coerceIn(0f, 1f),
    animationSpec = tween(
      durationMillis = if (reducedMotion) 0 else 300,
      easing = LinearEasing,
    ),
    label = "setupPrepFill",
  )
  val traktConfigured = traktClient.isConfigured
  val needsPermission = !(debugGrantedOverride ?: hasPreGrantedPermission)
  val modeFlags = remember(editStep, traktConfigured, needsPermission) {
    SetupEditModeRules.resolveModeFlags(
      editStep = editStep,
      traktConfigured = traktConfigured,
      hasPreGrantedPermission = !needsPermission,
    )
  }
  val isEditMode = modeFlags.isEditMode
  val shownSteps = modeFlags.shownSteps

  // Platforms plan (region snapshot/live priorities ∩ streaming provider_map entries, capped at 20, first 6 preselected)
  val activeRegion = remember(liveCatalog.region, liveCatalog.revision, debugReplayToken) {
    liveCatalogRepository.systemRegionCode()
  }
  var installedPackages by remember { mutableStateOf<Set<String>>(emptySet()) }
  var installedPackagesLoaded by remember { mutableStateOf(false) }
  var regionPriorities by remember(activeRegion) {
    mutableStateOf(liveCatalogRepository.immediateRegionPriorities(activeRegion))
  }
  LaunchedEffect(debugReplayToken, activeRegion) {
    installedPackagesLoaded = false
    installedPackages = withContext(Dispatchers.IO) { liveCatalogRepository.installedPackagesSnapshot() }
    installedPackagesLoaded = true
    if (regionPriorities.isEmpty()) {
      regionPriorities = withContext(Dispatchers.IO) {
        runCatching { liveCatalogRepository.fetchRegionPriorities() }.getOrDefault(emptyMap())
      }
    } else {
      launch(Dispatchers.IO) {
        liveCatalogRepository.refreshRegionSnapshotWeeklyIfDue(activeRegion)
      }
    }
  }
  LaunchedEffect(liveCatalog.regionProviderPriorities, liveCatalog.region, activeRegion) {
    if (liveCatalog.region.equals(activeRegion, ignoreCase = true) &&
      liveCatalog.regionProviderPriorities.isNotEmpty()
    ) {
      regionPriorities = liveCatalog.regionProviderPriorities
    }
  }

  val globalPlatformIds = remember(providerMapRepository.entries, liveCatalogRepository) {
    liveCatalogRepository.globalPlatformIds()
  }
  val platformsPlan: SetupPlatformsPlan = remember(
    providerMapRepository.entries,
    regionPriorities,
    installedPackages,
    activeRegion,
    globalPlatformIds,
  ) {
    SetupPlatformRules.buildPlan(
      entries = providerMapRepository.entries,
      regionPriorities = regionPriorities,
      installedPackages = installedPackages,
      regionCode = activeRegion,
      globalPlatformIds = globalPlatformIds,
    )
  }

  // §8.12 / §11.9 Scenario A (Polish 40): decode bundled platform logos at card size during Welcome
  // on Dispatchers.IO so the Platforms step never flashes a "Loading" label or waits on bitmaps.
  val setupContext = LocalContext.current
  val platformLogos = remember { mutableStateMapOf<String, LogoProfile?>() }
  LaunchedEffect(providerMapRepository.entries) {
    providerMapRepository.entries.forEach { entry ->
      val lp = entry.logoPath
      if (!lp.isNullOrBlank() && PlatformLogoBundle.contains(setupContext, lp) && !platformLogos.containsKey(entry.id)) {
        launch(Dispatchers.IO) {
          val profile = logoAnalyzer.getOrDecodeBundledCardLogo(entry.id, lp)
          platformLogos[entry.id] = profile
        }
      }
    }
  }
  LaunchedEffect(platformsPlan.allOptions, activeRegion) {
    platformsPlan.allOptions.forEach { option ->
      val entry = option.entry
      val isBundled = !entry.logoPath.isNullOrBlank() && PlatformLogoBundle.contains(setupContext, entry.logoPath)
      if (!isBundled && !platformLogos.containsKey(entry.id)) {
        launch(Dispatchers.IO) {
          val profile = logoAnalyzer.getOrAnalyze(entry.id, entry.logoPath, entry.packageNameForRegion(activeRegion))
          platformLogos[entry.id] = profile
        }
      }
    }
  }

  var stepIndex by remember { mutableIntStateOf(0) }
  var displayedStepIndex by remember { mutableIntStateOf(0) }
  var displayedDataDeclineScreenOpen by remember { mutableStateOf(false) }
  var holdActive by remember { mutableStateOf(false) }
  var permissionPending by remember { mutableStateOf(false) }

  var storedPlatformIds by remember {
    mutableStateOf(
      initialSelectedPlatformIds
        ?.map { it.trim() }
        ?.filter { it.isNotBlank() }
        ?.toSet()
        .orEmpty(),
    )
  }
  var selectedPlatformIds by remember { mutableStateOf(storedPlatformIds) }
  var userTouchedSelection by remember { mutableStateOf(false) }
  var prepRequested by remember { mutableStateOf(false) }
  var activePrepIds by remember { mutableStateOf<List<String>?>(null) }
  var activePrepLangs by remember { mutableStateOf<SetupLanguageChoices?>(null) }

  // Focus state per step
  var platFocusRow by remember { mutableIntStateOf(0) }
  var platFocusCol by remember { mutableIntStateOf(0) }
  var platOnContinueBtn by remember { mutableStateOf(false) }
  var langFocusRow by remember { mutableIntStateOf(0) }

  // Language state
  var languageChoices by remember { mutableStateOf(initialLanguages) }
  LaunchedEffect(uiLanguage) {
    if (languageChoices.uiLanguage != uiLanguage) {
      languageChoices = languageChoices.copy(uiLanguage = uiLanguage)
    }
  }

  // Live preview movie (986280)
  var previewLiveDetail by remember { mutableStateOf<TmdbDetailResponse?>(null) }
  var previewBackdropAssets by remember { mutableStateOf<BackdropAssets?>(null) }
  var previewLogoPair by remember { mutableStateOf<ClearLogoPair?>(null) }
  val previewLogoPath = SetupPreviewData.resolvePreviewLogoPath(languageChoices.logoLanguage, previewLiveDetail)

  LaunchedEffect(debugReplayToken) {
    launch(Dispatchers.IO) {
      previewLiveDetail = liveCatalogRepository.fetchSetupPreviewMovie(SetupPreviewData.TMDB_MOVIE_ID)
    }
    launch(Dispatchers.IO) {
      previewBackdropAssets = backdropManager.loadBackdrop(
        path = SetupPreviewData.BACKDROP_PATH,
        requireGrayscale = false,
      )
    }
  }
  LaunchedEffect(previewLogoPath) {
    val path = previewLogoPath
    previewLogoPair = if (!path.isNullOrBlank()) {
      withContext(Dispatchers.IO) { clearLogoManager.load(path) }
    } else {
      null
    }
  }

  // Trakt state (Step 4)
  var traktUserCode by remember { mutableStateOf<String?>(null) }
  var traktDeviceCode by remember { mutableStateOf<String?>(null) }
  var traktVerificationUrl by remember { mutableStateOf(TraktClient.ACTIVATE_URL_QR) }
  var traktExpiresAtMs by remember { mutableStateOf(0L) }
  var traktPollIntervalSec by remember { mutableIntStateOf(5) }
  var traktConnected by remember { mutableStateOf(isEditMode && editStep == SetupStepId.ACCOUNT && initialTraktConnected) }
  var traktOpenedConnected by remember { mutableStateOf(isEditMode && editStep == SetupStepId.ACCOUNT && initialTraktConnected) }
  var traktUsername by remember { mutableStateOf(if (isEditMode && editStep == SetupStepId.ACCOUNT && initialTraktConnected) (initialTraktUsername?.takeIf { it.isNotBlank() } ?: "trakt") else null) }
  var traktWatchlistCount by remember { mutableIntStateOf(if (isEditMode && editStep == SetupStepId.ACCOUNT && initialTraktConnected) initialTraktWatchlistCount else 0) }
  var activeNotice by remember { mutableStateOf<NoticeData?>(null) }
  var nextNoticeSeq by remember { mutableLongStateOf(0L) }
  val zeroPlatformNoticeText = stringResource(R.string.notice_choose_at_least_one_platform)
  val traktQrContent = remember(traktVerificationUrl, traktUserCode) {
    buildTraktActivateQrUrl(traktVerificationUrl, traktUserCode)
  }
  val traktQrBitmap = remember(traktQrContent) {
    generateQrImageBitmap(
      content = traktQrContent,
      sizePx = 256,
      inkArgb = 0xFFF5F2EC.toInt(),
    )
  }

  // Data notice & Decline state (Step 2 / standalone update gate)
  var dataFocusDecline by remember { mutableStateOf(false) }
  var dataDeclineScreenOpen by remember { mutableStateOf(false) }
  var declineFocusBack by remember { mutableStateOf(true) }
  var declineHasOtherHomeApp by remember { mutableStateOf(true) }
  val repoBaseUrl = remember {
    BuildConfig.REPO_URL
      .trim()
      .removePrefix("https://")
      .removePrefix("http://")
      .trimEnd('/')
      .ifBlank { "github.com/baris-onvural/frame" }
  }
  val privacyUrl = remember(repoBaseUrl) { "https://$repoBaseUrl/blob/main/PRIVACY.md" }
  val restoreGuideUrl = remember(repoBaseUrl) { "https://$repoBaseUrl#restoring-the-stock-launcher" }
  val privacyQrBitmap = remember(privacyUrl) {
    generateQrImageBitmap(content = privacyUrl, sizePx = 256, inkArgb = 0xFFF5F2EC.toInt())
  }
  val restoreQrBitmap = remember(restoreGuideUrl) {
    generateQrImageBitmap(content = restoreGuideUrl, sizePx = 256, inkArgb = 0xFFF5F2EC.toInt())
  }
  val context = LocalContext.current

  // Reset state when debugReplayToken or editStep changes
  LaunchedEffect(debugReplayToken, debugStepOverride, editStep, activeRegion) {
    val startIdx = if (isEditMode) 0 else (debugStepOverride ?: 0).coerceIn(0, shownSteps.lastIndex)
    stepIndex = startIdx
    displayedStepIndex = startIdx
    holdActive = false
    permissionPending = false
    activeNotice = null
    dataFocusDecline = false
    dataDeclineScreenOpen = false
    displayedDataDeclineScreenOpen = false
    declineFocusBack = true
    platFocusRow = 0
    platFocusCol = 0
    platOnContinueBtn = false
    langFocusRow = 0
    if (isEditMode && editStep == SetupStepId.ACCOUNT && initialTraktConnected) {
      traktConnected = true
      traktOpenedConnected = true
      traktUsername = initialTraktUsername?.takeIf { it.isNotBlank() } ?: "trakt"
      traktWatchlistCount = initialTraktWatchlistCount
    } else {
      traktConnected = false
      traktOpenedConnected = false
      traktUsername = null
      traktWatchlistCount = 0
    }
    traktUserCode = null
    traktDeviceCode = null
    traktVerificationUrl = TraktClient.ACTIVATE_URL_QR
    if (!isEditMode) {
      liveCatalogRepository.resetSetupPrep()
    }
    val storedIds = initialSelectedPlatformIds
      ?.map { it.trim() }
      ?.filter { it.isNotBlank() }
      ?.toSet()
      .orEmpty()
    storedPlatformIds = storedIds
    selectedPlatformIds = storedIds
    userTouchedSelection = false
    prepRequested = false
    activePrepIds = null
    activePrepLangs = null
    languageChoices = initialLanguages
  }

  // Step cross-fade (300 ms out -> 350 ms in + 16 px slide, §8.12.5)
  val stepAlpha = remember { Animatable(1f) }
  val stepSlideYPx = remember { Animatable(0f) }
  LaunchedEffect(stepIndex, dataDeclineScreenOpen) {
    if (stepIndex == displayedStepIndex && dataDeclineScreenOpen == displayedDataDeclineScreenOpen) return@LaunchedEffect
    if (reducedMotion) {
      displayedStepIndex = stepIndex
      displayedDataDeclineScreenOpen = dataDeclineScreenOpen
      stepAlpha.snapTo(1f)
      stepSlideYPx.snapTo(0f)
    } else {
      stepAlpha.animateTo(0f, tween(durationMillis = 300, easing = FrameMotion.Ease))
      displayedStepIndex = stepIndex
      displayedDataDeclineScreenOpen = dataDeclineScreenOpen
      stepSlideYPx.snapTo(16f)
      launch { stepAlpha.animateTo(1f, tween(durationMillis = 350, easing = FrameMotion.Ease)) }
      stepSlideYPx.animateTo(0f, tween(durationMillis = 350, easing = FrameMotion.Ease))
    }
  }

  // Request focus
  LaunchedEffect(Unit) {
    withFrameNanos { }
    runCatching { focusRequester.requestFocus() }
    delay(80L)
    runCatching { focusRequester.requestFocus() }
  }

  // Rotating setup background every 7 s
  val bgPaths = remember(liveCatalog.items) {
    val catalogBgs = liveCatalog.items.mapNotNull { it.backdropPath.takeIf { p -> p.isNotBlank() } }.distinct()
    if (catalogBgs.size >= 4) catalogBgs.take(6) else SetupPreviewData.SETUP_BACKGROUND_PATHS
  }
  var bgIndex by remember { mutableIntStateOf(0) }
  LaunchedEffect(bgPaths) {
    while (isActive) {
      delay(7000L)
      bgIndex = (bgIndex + 1) % bgPaths.size
    }
  }
  // §8.12 Platform step assets: the background images are fetched and decoded while the Welcome step is on screen.
  LaunchedEffect(bgPaths) {
    withContext(Dispatchers.IO) {
      bgPaths.take(3).forEach { path -> runCatching { backdropManager.loadBackdrop(path, requireGrayscale = true) } }
    }
  }
  val activeBgPath = bgPaths.getOrElse(bgIndex) { SetupPreviewData.BACKDROP_PATH }
  val nextBgPath = bgPaths.getOrNull((bgIndex + 1) % bgPaths.size)

  val displayedStep = shownSteps.getOrElse(displayedStepIndex) { SetupStepId.WELCOME }
  val currentStep = shownSteps.getOrElse(stepIndex) { SetupStepId.WELCOME }

  fun orderedSelectedIds(): List<String> {
    val ordered = platformsPlan.allOptions.map { it.entry.id }.filter { it in selectedPlatformIds }
    return if (ordered.isNotEmpty() || platformsPlan.allOptions.isNotEmpty()) ordered else selectedPlatformIds.toList()
  }

  fun startOrRestartPrep(
    ids: List<String> = orderedSelectedIds(),
    langs: SetupLanguageChoices = languageChoices,
    forceRestart: Boolean = false,
  ) {
    prepRequested = true
    if (!installedPackagesLoaded || ids.isEmpty()) return
    if (!forceRestart && ids == activePrepIds && langs == activePrepLangs && liveCatalogRepository.setupPrepState.value.started) {
      return
    }
    activePrepIds = ids
    activePrepLangs = langs
    liveCatalogRepository.prepareForSetup(ids, langs)
    coroutineScope.launch {
      if (userTouchedSelection || storedPlatformIds.isEmpty() || !platformsPlan.offlineOrKeylessFallback) {
        framePreferences.saveSelectedPlatforms(ids)
      }
      framePreferences.saveLanguages(langs)
    }
  }

  LaunchedEffect(isEditMode, installedPackagesLoaded, platformsPlan, storedPlatformIds, userTouchedSelection, prepRequested) {
    if (!installedPackagesLoaded) return@LaunchedEffect
    if (isEditMode && storedPlatformIds.isNotEmpty()) return@LaunchedEffect
    val (nextSelection, restartIds) = SetupPlatformRules.reconcilePrepSelection(
      planLoaded = installedPackagesLoaded,
      plan = platformsPlan,
      currentSelection = selectedPlatformIds,
      storedSelection = storedPlatformIds,
      userTouchedSelection = userTouchedSelection,
      prepRequested = prepRequested && !isEditMode,
      activePrepIds = activePrepIds,
    )
    if (selectedPlatformIds != nextSelection) {
      selectedPlatformIds = nextSelection
    }
    if (restartIds != null && !isEditMode) {
      startOrRestartPrep(ids = restartIds, langs = languageChoices, forceRestart = true)
    }
  }

  fun finishSetupOrHold() {
    val ordered = orderedSelectedIds()
    if (installedPackagesLoaded && ordered.isNotEmpty()) {
      coroutineScope.launch {
        if (userTouchedSelection || storedPlatformIds.isEmpty() || !platformsPlan.offlineOrKeylessFallback) {
          framePreferences.saveSelectedPlatforms(ordered)
        }
        framePreferences.saveLanguages(languageChoices)
      }
      if (!liveCatalogRepository.setupPrepState.value.started ||
        ordered != activePrepIds ||
        languageChoices != activePrepLangs
      ) {
        startOrRestartPrep(ordered, languageChoices)
      }
    }
    // §8.12 Finish: ready means the fetch and the first frames' details; the 20 s stall escape also proceeds.
    if (liveCatalogRepository.setupPrepState.value.canProceed) {
      onEnterIntroReel(ordered, languageChoices)
    } else {
      holdActive = true
    }
  }

  // Watch prepState when on the Final touches screen. The 20 s stall escape lives in the repository
  // (no progress for 20 s -> canProceed); the timer here only covers "prep never started".
  LaunchedEffect(holdActive, prepState.canProceed, prepState.started) {
    if (!holdActive) return@LaunchedEffect
    if (prepState.canProceed && liveCatalogRepository.setupPrepState.value.canProceed) {
      onEnterIntroReel(orderedSelectedIds(), languageChoices)
      return@LaunchedEffect
    }
    if (!prepState.started) {
      delay(SetupReadinessRules.STALL_LIMIT_MS)
      if (holdActive) onEnterIntroReel(orderedSelectedIds(), languageChoices)
    }
  }

  // Trakt device-code flow + silent polling when Account step is active
  LaunchedEffect(displayedStep, traktConfigured, traktConnected) {
    if (displayedStep != SetupStepId.ACCOUNT || !traktConfigured || traktConnected) return@LaunchedEffect
    var retryBackoffSec = 5L
    while (isActive && !traktConnected) {
      if (traktDeviceCode == null || System.currentTimeMillis() >= traktExpiresAtMs) {
        val dc = withContext(Dispatchers.IO) { traktClient.requestDeviceCode() }
        if (dc == null) {
          traktDeviceCode = null
          traktUserCode = null
          delay(retryBackoffSec * 1000L)
          retryBackoffSec = (retryBackoffSec * 2L).coerceAtMost(60L)
          continue
        }
        retryBackoffSec = 5L
        traktDeviceCode = dc.deviceCode
        traktUserCode = dc.userCode
        traktVerificationUrl = dc.verificationUrl.takeIf { it.isNotBlank() } ?: TraktClient.ACTIVATE_URL_QR
        traktExpiresAtMs = System.currentTimeMillis() + dc.expiresIn * 1000L
        traktPollIntervalSec = dc.interval.coerceAtLeast(3)
      }

      var intervalSec = traktPollIntervalSec
      val code = traktDeviceCode ?: continue
      while (isActive && !traktConnected && System.currentTimeMillis() < traktExpiresAtMs) {
        delay(intervalSec * 1000L)
        when (val res = withContext(Dispatchers.IO) { traktClient.pollDeviceToken(code) }) {
          is TraktTokenPollResult.Authorized -> {
            val tok = res.token
            val user = withContext(Dispatchers.IO) { traktClient.fetchUsername(tok.accessToken) }
            val wl = withContext(Dispatchers.IO) { traktClient.fetchWatchlist(tok.accessToken) }
            framePreferences.saveTraktSession(
              accessToken = tok.accessToken,
              refreshToken = tok.refreshToken,
              expiresAtSec = tok.expiresAtEpochSec,
              username = user,
            )
            traktUsername = user ?: "trakt"
            traktWatchlistCount = wl.size
            traktConnected = true
            if (isEditMode) {
              onEditTraktConnected()
            } else {
              liveCatalogRepository.onSetupTraktConnected()
            }
            break
          }
          TraktTokenPollResult.Pending -> Unit
          TraktTokenPollResult.SlowDown -> intervalSec = (intervalSec * 2).coerceAtMost(30)
          TraktTokenPollResult.ExpiredOrDenied -> {
            traktDeviceCode = null
            break
          }
          TraktTokenPollResult.TransientError -> Unit
        }
      }
      if (!traktConnected && System.currentTimeMillis() >= traktExpiresAtMs) {
        traktDeviceCode = null
      }
    }
  }

  fun showNotice(message: String) {
    nextNoticeSeq += 1L
    activeNotice = NoticeData.Info(id = nextNoticeSeq, message = message)
  }

  fun completeEditStep(isBack: Boolean) {
    when (currentStep) {
      SetupStepId.PLATFORMS -> {
        val decision = SetupEditModeRules.resolvePlatformsLeave(
          isEditMode = true,
          isBack = isBack,
          selectedCount = selectedPlatformIds.size,
          hasOptions = platformsPlan.allOptions.isNotEmpty(),
        )
        if (decision == PlatformsLeaveDecision.SHOW_ZERO_PLATFORM_NOTICE) {
          showNotice(zeroPlatformNoticeText)
          return
        }
        onEditPlatformsComplete(orderedSelectedIds())
      }
      SetupStepId.LANGUAGES -> onEditLanguagesComplete(languageChoices)
      SetupStepId.ACCOUNT -> onEditAccountComplete()
      SetupStepId.PERMISSION -> onEditPermissionComplete(false)
      SetupStepId.WELCOME, SetupStepId.DATA -> Unit
    }
  }

  val latestCompleteEditOnIdle by rememberUpdatedState {
    if (currentStep == SetupStepId.PLATFORMS &&
      selectedPlatformIds.isEmpty() &&
      platformsPlan.allOptions.isNotEmpty()
    ) {
      onEditPlatformsComplete(emptyList())
    } else {
      completeEditStep(isBack = true)
    }
  }
  DisposableEffect(isEditMode) {
    if (isEditMode) {
      onRegisterEditIdleClose { latestCompleteEditOnIdle() }
    }
    onDispose {
      onRegisterEditIdleClose(null)
    }
  }

  fun goNext() {
    if (isEditMode) {
      completeEditStep(isBack = false)
    } else if (stepIndex < shownSteps.lastIndex) {
      stepIndex++
    } else {
      finishSetupOrHold()
    }
  }

  fun goPrev() {
    if (isEditMode) {
      completeEditStep(isBack = true)
    } else if (stepIndex > 0) {
      stepIndex--
    }
  }

  val platformGroups: List<Pair<Int, List<SetupPlatformOption>>> = remember(platformsPlan) {
    buildList {
      if (platformsPlan.globalGroup.isNotEmpty()) add(R.string.setup_group_global to platformsPlan.globalGroup)
      if (platformsPlan.localGroup.isNotEmpty()) add(R.string.setup_group_local to platformsPlan.localGroup)
    }
  }
  val platformNavRows: List<List<SetupPlatformOption>> = remember(platformGroups, platformsPlan.columns) {
    val cols = platformsPlan.columns.coerceAtLeast(1)
    platformGroups.flatMap { (_, items) -> items.chunked(cols) }
  }

  Box(
    modifier = modifier
      .fillMaxSize()
      .background(FrameColors.Bg)
      .focusRequester(focusRequester)
      .focusable()
      .onPreviewKeyEvent { keyEvent ->
        val native = keyEvent.nativeKeyEvent
        if (native.action != KeyEvent.ACTION_DOWN || native.repeatCount > 0) {
          return@onPreviewKeyEvent false
        }
        if (holdActive || permissionPending) return@onPreviewKeyEvent true

        val code = native.keyCode
        if (code == KeyEvent.KEYCODE_BACK) {
          if (currentStep == SetupStepId.DATA && dataDeclineScreenOpen) {
            dataDeclineScreenOpen = false
            dataFocusDecline = false
          } else if (!(isEditMode && currentStep == SetupStepId.DATA)) {
            goPrev()
          }
          return@onPreviewKeyEvent true
        }

        when (currentStep) {
          SetupStepId.WELCOME -> {
            if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER) {
              startOrRestartPrep()
              goNext()
            }
            true
          }

          SetupStepId.DATA -> {
            if (dataDeclineScreenOpen) {
              when (code) {
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                  if (declineHasOtherHomeApp) {
                    declineFocusBack = !declineFocusBack
                  }
                }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                  if (declineFocusBack || !declineHasOtherHomeApp) {
                    dataDeclineScreenOpen = false
                    dataFocusDecline = false
                  } else {
                    runCatching {
                      context.startActivity(
                        Intent(Intent.ACTION_DELETE).apply {
                          data = Uri.fromParts("package", context.packageName, null)
                          addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        },
                      )
                    }
                  }
                }
              }
            } else {
              when (code) {
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                  dataFocusDecline = !dataFocusDecline
                }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                  if (dataFocusDecline) {
                    declineHasOtherHomeApp = queryHasEnabledOtherHomeApp(context)
                    declineFocusBack = true
                    dataDeclineScreenOpen = true
                  } else {
                    onAcceptDataNotice()
                    if (isEditMode) {
                      onStandaloneDataAccepted()
                    } else {
                      goNext()
                    }
                  }
                }
              }
            }
            true
          }

          SetupStepId.PLATFORMS -> {
            if (platformNavRows.isEmpty()) {
              if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER) {
                goNext()
              }
              return@onPreviewKeyEvent true
            }
            val safeRow = platFocusRow.coerceIn(0, platformNavRows.lastIndex)
            val rowItems = platformNavRows[safeRow]
            val safeCol = platFocusCol.coerceIn(0, (rowItems.size - 1).coerceAtLeast(0))

            when (code) {
              KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (!platOnContinueBtn && safeCol < rowItems.lastIndex) {
                  platFocusCol = safeCol + 1
                }
              }
              KeyEvent.KEYCODE_DPAD_LEFT -> {
                if (!platOnContinueBtn && safeCol > 0) {
                  platFocusCol = safeCol - 1
                }
              }
              KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (!platOnContinueBtn) {
                  if (safeRow < platformNavRows.lastIndex) {
                    platFocusRow = safeRow + 1
                    platFocusCol = safeCol.coerceAtMost(platformNavRows[safeRow + 1].lastIndex)
                  } else {
                    platOnContinueBtn = true
                  }
                }
              }
              KeyEvent.KEYCODE_DPAD_UP -> {
                if (platOnContinueBtn) {
                  platOnContinueBtn = false
                  platFocusRow = platformNavRows.lastIndex
                  platFocusCol = safeCol.coerceAtMost(platformNavRows.last().lastIndex)
                } else if (safeRow > 0) {
                  platFocusRow = safeRow - 1
                  platFocusCol = safeCol.coerceAtMost(platformNavRows[safeRow - 1].lastIndex)
                }
              }
              KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                if (platOnContinueBtn) {
                  if (isEditMode) {
                    completeEditStep(isBack = false)
                  } else if (selectedPlatformIds.isNotEmpty() || platformsPlan.allOptions.isEmpty()) {
                    goNext()
                  }
                } else {
                  val toggledId = rowItems[safeCol].entry.id
                  userTouchedSelection = true
                  selectedPlatformIds = if (toggledId in selectedPlatformIds) {
                    selectedPlatformIds - toggledId
                  } else {
                    selectedPlatformIds + toggledId
                  }
                  if (!isEditMode && selectedPlatformIds.isNotEmpty()) {
                    startOrRestartPrep()
                  }
                }
              }
            }
            true
          }

          SetupStepId.LANGUAGES -> {
            val supported = LanguagePreferencesRules.supportedUiLanguages
            when (code) {
              KeyEvent.KEYCODE_DPAD_DOWN -> {
                langFocusRow = (langFocusRow + 1).coerceAtMost(4)
              }
              KeyEvent.KEYCODE_DPAD_UP -> {
                langFocusRow = (langFocusRow - 1).coerceAtLeast(0)
              }
              KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (langFocusRow in 0..3) {
                  val delta = if (code == KeyEvent.KEYCODE_DPAD_RIGHT) 1 else -1
                  val opts = when (langFocusRow) {
                    0 -> LanguagePreferencesRules.interfaceOptions(supported)
                    1 -> LanguagePreferencesRules.titleOptions(supported)
                    2 -> LanguagePreferencesRules.logoOptions(supported)
                    else -> LanguagePreferencesRules.summaryOptions(supported)
                  }
                  val curVal = when (langFocusRow) {
                    0 -> languageChoices.uiLanguage
                    1 -> languageChoices.titleLanguage
                    2 -> languageChoices.logoLanguage
                    else -> languageChoices.summaryLanguage
                  }
                  val idx = opts.indexOfFirst { it.equals(curVal, ignoreCase = true) }.let { if (it < 0) 0 else it }
                  val nextVal = opts[(idx + delta + opts.size) % opts.size]
                  when (langFocusRow) {
                    0 -> {
                      languageChoices = languageChoices.copy(uiLanguage = nextVal)
                      onUiLanguageChange(nextVal)
                    }
                    1 -> languageChoices = languageChoices.copy(titleLanguage = nextVal)
                    2 -> languageChoices = languageChoices.copy(logoLanguage = nextVal)
                    3 -> languageChoices = languageChoices.copy(summaryLanguage = nextVal)
                  }
                }
              }
              KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                if (langFocusRow == 4) {
                  if (!isEditMode) {
                    startOrRestartPrep(orderedSelectedIds(), languageChoices)
                  }
                  goNext()
                } else {
                  langFocusRow = (langFocusRow + 1).coerceAtMost(4)
                }
              }
            }
            true
          }

          SetupStepId.ACCOUNT -> {
            when (code) {
              KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                if (isEditMode && traktConnected && traktOpenedConnected) {
                  traktOpenedConnected = false
                  traktConnected = false
                  traktUsername = null
                  traktWatchlistCount = 0
                  traktUserCode = null
                  traktDeviceCode = null
                  onEditTraktDisconnected()
                } else {
                  goNext()
                }
              }
              KeyEvent.KEYCODE_T -> {
                if (BuildConfig.DEBUG) {
                  traktUsername = traktUsername ?: "kullanici"
                  traktWatchlistCount = 42
                  traktConnected = true
                }
              }
            }
            true
          }

          SetupStepId.PERMISSION -> {
            if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER) {
              permissionPending = true
              onRequestPermission { newlyGranted ->
                permissionPending = false
                if (isEditMode) {
                  onEditPermissionComplete(newlyGranted)
                } else {
                  if (newlyGranted) {
                    liveCatalogRepository.onSetupTvPermissionGranted()
                  }
                  finishSetupOrHold()
                }
              }
            }
            true
          }
        }
      },
  ) {
    // 1. Dip-to-black grayscale background (§8.12 & §5.2 cinema dip timing)
    BackdropLayer(
      backdropPath = activeBgPath,
      nextPrefetchPath = nextBgPath,
      backdropManager = backdropManager,
      grayscaleLocked = true,
      dimAlpha = 0f,
      cinemaMode = false,
      useCinemaDip = true,
      incomingCinemaPivot = 0.5f to 0.5f,
      modifier = Modifier.fillMaxSize(),
    )
    SetupBackdropShade(modifier = Modifier.fillMaxSize())

    // 2. Top chrome: Brand mark + Step counter + Background preparation bar
    SetupBrandStatic(
      modifier = Modifier
        .align(Alignment.TopStart)
        .padding(start = pxToDp(120f), top = pxToDp(66f)),
    )

    if (modeFlags.showStepCounter) {
      Column(
        horizontalAlignment = Alignment.End,
        modifier = Modifier
          .align(Alignment.TopEnd)
          .padding(end = pxToDp(120f), top = pxToDp(68f)),
      ) {
        val stepNum = stepIndex + 1
        val stepTotal = shownSteps.size
        val setupLabel = uppercaseUiText(stringResource(R.string.setup_eyebrow))
        val counterText = buildAnnotatedString {
          withStyle(SpanStyle(color = FrameColors.Ink85)) {
            append("$setupLabel · ${"%02d".format(Locale.ROOT, stepNum)}")
          }
          withStyle(SpanStyle(color = FrameColors.Ink45)) {
            append(" / ${"%02d".format(Locale.ROOT, stepTotal)}")
          }
        }
        Text(
          text = counterText,
          style = FrameTypography.reelCounter,
          maxLines = 1,
        )

        if (modeFlags.showPrepBar) {
          // §8.15 Loading (inline): the prep counter is the same class as every other wait.
          val prepLabel = if (prepState.ready) {
            stringResource(R.string.setup_prep_ready)
          } else {
            stringResource(R.string.setup_prep_progress)
          }
          LoadingState(
            active = prepState.started,
            label = prepLabel,
            variant = LoadingVariant.INLINE,
            progress = animatedPrepFill,
            regionWidth = pxToDp(260f),
            horizontalAlignment = Alignment.End,
            labelStyle = SetupTypography.prep,
            labelColor = Color.Unspecified,
            animateProgress = false,
            modifier = Modifier.padding(top = pxToDp(12f)),
          )
        }
      }
    }

    // 3. Active step body (with 300ms -> 350ms fade + 16px slide)
    Box(
      modifier = Modifier
        .fillMaxSize()
        .graphicsLayer {
          alpha = stepAlpha.value
          translationY = pxToDp(stepSlideYPx.value).toPx()
          compositingStrategy = CompositingStrategy.ModulateAlpha
        },
    ) {
      val isDisplayedLast = displayedStepIndex == shownSteps.lastIndex
      when (displayedStep) {
        SetupStepId.WELCOME -> SetupWelcomeStep()

        SetupStepId.DATA -> if (displayedDataDeclineScreenOpen) {
          SetupDeclineStep(
            hasOtherHomeApp = declineHasOtherHomeApp,
            restoreGuideUrl = restoreGuideUrl,
            qrBitmap = restoreQrBitmap,
            focusBack = declineFocusBack,
          )
        } else {
          SetupDataStep(
            isEditMode = isEditMode,
            privacyUrl = privacyUrl,
            qrBitmap = privacyQrBitmap,
            focusDecline = dataFocusDecline,
          )
        }

        SetupStepId.PLATFORMS -> SetupPlatformsStep(
          isEditMode = isEditMode,
          regionCode = activeRegion,
          groups = platformGroups,
          columns = platformsPlan.columns,
          selectedIds = selectedPlatformIds,
          logoProfiles = platformLogos,
          peekCardLogo = logoAnalyzer::peekSetupCardLogo,
          focusedRow = platFocusRow,
          focusedCol = platFocusCol,
          onContinueButton = platOnContinueBtn,
        )

        SetupStepId.LANGUAGES -> SetupLanguagesStep(
          isEditMode = isEditMode,
          choices = languageChoices,
          focusedRow = langFocusRow,
          isLastStep = isDisplayedLast,
          previewBackdrop = previewBackdropAssets,
          previewLogoPair = previewLogoPair,
          previewLiveDetail = previewLiveDetail,
        )

        SetupStepId.ACCOUNT -> SetupAccountStep(
          isEditMode = isEditMode,
          showDisconnectButton = traktOpenedConnected,
          userCode = traktUserCode.orEmpty(),
          activateUrl = traktVerificationUrl,
          qrBitmap = traktQrBitmap,
          connected = traktConnected,
          username = traktUsername.orEmpty(),
          watchlistCount = traktWatchlistCount,
          isLastStep = isDisplayedLast,
        )

        SetupStepId.PERMISSION -> SetupPermissionStep(isEditMode = isEditMode)
      }
    }

    // 4. Bottom-left action hint (§8.12, §12)
    val hintItems = buildSetupHintItems(
      step = currentStep,
      isEditMode = isEditMode,
      isLastStep = stepIndex == shownSteps.lastIndex,
      platOnContinueBtn = platOnContinueBtn,
      platRows = platformNavRows,
      platFocusRow = platFocusRow,
      platFocusCol = platFocusCol,
      selectedIds = selectedPlatformIds,
      langFocusRow = langFocusRow,
      traktConnected = traktConnected,
      showDisconnectButton = traktOpenedConnected,
      dataDeclineScreenOpen = dataDeclineScreenOpen,
      declineHasOtherHomeApp = declineHasOtherHomeApp,
    )
    ScreenHint(items = hintItems)

    // 5. Final touches (§8.15 Loading, full screen): only shown if the first frames aren't ready when Finish is pressed
    if (modeFlags.allowIntroAndFinalTouches) {
      LoadingState(
        active = holdActive,
        label = stringResource(R.string.setup_hold_title),
        variant = LoadingVariant.FULL_SCREEN,
        progress = animatedPrepFill,
        drawGrain = false,
        animateProgress = false,
      )
    }

    NoticeHost(
      notice = activeNotice,
      onDismiss = { id -> if (activeNotice?.id == id) activeNotice = null },
    )

    // 6. Film grain on top (§8.12)
    FilmGrainLayer(
      animateGrain = true,
      shiftEnabled = grainShiftEnabled,
      modifier = Modifier.fillMaxSize(),
    )
  }
}

@Composable
private fun SetupWelcomeStep() {
  Column(
    modifier = Modifier
      .fillMaxSize()
      .padding(start = pxToDp(120f), top = pxToDp(250f), end = pxToDp(120f)),
  ) {
    Text(
      text = uppercaseUiText(stringResource(R.string.setup_eyebrow)),
      style = FrameTypography.edge,
      color = FrameColors.Ink60,
    )
    Spacer(modifier = Modifier.height(pxToDp(22f)))
    Text(
      text = stringResource(R.string.setup_welcome_title),
      style = SetupTypography.h1Large,
      modifier = Modifier.widthIn(max = pxToDp(1150f)),
    )
    Spacer(modifier = Modifier.height(pxToDp(26f)))
    Text(
      text = stringResource(R.string.setup_welcome_body),
      style = SetupTypography.lead,
      modifier = Modifier.widthIn(max = pxToDp(780f)),
    )
    Spacer(modifier = Modifier.height(pxToDp(56f)))
    ActionButton(
      icon = FrameIcons.Play,
      label = stringResource(R.string.setup_start),
      focused = true,
      enabled = true,
      cornerDelayMs = 0,
    )
  }
}

@Composable
private fun SetupDataStep(
  isEditMode: Boolean,
  privacyUrl: String,
  qrBitmap: androidx.compose.ui.graphics.ImageBitmap?,
  focusDecline: Boolean,
) {
  val eyebrowText = if (isEditMode) {
    SetupEditModeRules.formatEditEyebrow(
      stringResource(R.string.frame_edit_eyebrow),
      stringResource(R.string.setup_data_eyebrow),
    )
  } else {
    stringResource(R.string.setup_data_eyebrow)
  }
  Box(
    modifier = Modifier
      .fillMaxSize()
      .padding(start = pxToDp(120f), top = pxToDp(250f), end = pxToDp(120f)),
  ) {
    Column(modifier = Modifier.width(pxToDp(820f))) {
      Text(
        text = uppercaseUiText(eyebrowText),
        style = FrameTypography.edge,
        color = FrameColors.Ink60,
      )
      Spacer(modifier = Modifier.height(pxToDp(22f)))
      Text(
        text = stringResource(R.string.setup_data_title),
        style = SetupTypography.h1Large,
        modifier = Modifier.widthIn(max = pxToDp(820f)),
      )
      Spacer(modifier = Modifier.height(pxToDp(26f)))
      Text(
        text = stringResource(R.string.setup_data_body),
        style = SetupTypography.lead,
        modifier = Modifier.widthIn(max = pxToDp(780f)),
      )
      Spacer(modifier = Modifier.height(pxToDp(56f)))
      Row(horizontalArrangement = Arrangement.spacedBy(pxToDp(24f))) {
        ActionButton(
          icon = FrameIcons.Play,
          label = stringResource(R.string.setup_data_accept),
          focused = !focusDecline,
          enabled = true,
          cornerDelayMs = 0,
        )
        ActionButton(
          icon = null,
          label = stringResource(R.string.setup_data_decline),
          focused = focusDecline,
          enabled = true,
          cornerDelayMs = 0,
        )
      }
    }

    SetupQrRightColumn(
      qrBitmap = qrBitmap,
      displayUrl = privacyUrl
        .lowercase(Locale.ROOT)
        .removePrefix("https://")
        .removePrefix("http://"),
      subtitle = stringResource(R.string.setup_data_qr_label),
    )
  }
}

@Composable
private fun SetupDeclineStep(
  hasOtherHomeApp: Boolean,
  restoreGuideUrl: String,
  qrBitmap: androidx.compose.ui.graphics.ImageBitmap?,
  focusBack: Boolean,
) {
  Box(
    modifier = Modifier
      .fillMaxSize()
      .padding(start = pxToDp(120f), top = pxToDp(250f), end = pxToDp(120f)),
  ) {
    Column(modifier = Modifier.width(pxToDp(840f))) {
      Text(
        text = uppercaseUiText(stringResource(R.string.setup_decline_eyebrow)),
        style = FrameTypography.edge,
        color = FrameColors.Ink60,
      )
      Spacer(modifier = Modifier.height(pxToDp(22f)))
      Text(
        text = stringResource(R.string.setup_decline_title),
        style = SetupTypography.h1Large,
        modifier = Modifier.widthIn(max = pxToDp(840f)),
      )
      Spacer(modifier = Modifier.height(pxToDp(22f)))
      Text(
        text = stringResource(
          if (hasOtherHomeApp) R.string.setup_decline_body_uninstall else R.string.setup_decline_body_restore,
        ),
        style = SetupTypography.lead,
        modifier = Modifier.widthIn(max = pxToDp(780f)),
      )
      Spacer(modifier = Modifier.height(pxToDp(56f)))
      Row(horizontalArrangement = Arrangement.spacedBy(pxToDp(24f))) {
        if (hasOtherHomeApp) {
          ActionButton(
            icon = null,
            label = stringResource(R.string.setup_decline_remove),
            focused = !focusBack,
            enabled = true,
            cornerDelayMs = 0,
          )
        }
        ActionButton(
          icon = null,
          label = stringResource(R.string.setup_decline_back),
          focused = focusBack || !hasOtherHomeApp,
          enabled = true,
          cornerDelayMs = 0,
        )
      }
    }

    if (!hasOtherHomeApp) {
      SetupQrRightColumn(
        qrBitmap = qrBitmap,
        displayUrl = restoreGuideUrl
          .lowercase(Locale.ROOT)
          .removePrefix("https://")
          .removePrefix("http://"),
        subtitle = stringResource(R.string.setup_decline_qr_label),
      )
    }
  }
}

private fun queryHasEnabledOtherHomeApp(context: Context): Boolean {
  val pm = context.packageManager
  val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
  val enabledHomePackages = runCatching {
    TelemetryConsentRules.realHomePackages(
      pm.queryIntentActivities(homeIntent, 0)
        .mapNotNull { r -> r.activityInfo?.packageName?.let { it to r.priority } },
    )
  }.getOrDefault(emptySet())
  val stockStates = buildMap {
    for (pkg in TelemetryConsentRules.STOCK_LAUNCHER_PACKAGES) {
      val enabled = runCatching { pm.getApplicationInfo(pkg, 0).enabled }.getOrNull()
      if (enabled != null) put(pkg, enabled)
    }
  }
  return TelemetryConsentRules.hasEnabledOtherHomeApp(
    framePackageName = context.packageName,
    enabledHomePackages = enabledHomePackages,
    stockLauncherEnabledStates = stockStates,
  )
}

@Composable
private fun SetupQrBox(
  qrBitmap: androidx.compose.ui.graphics.ImageBitmap?,
  contentDescription: String,
) {
  val reducedMotion = rememberReducedMotion()
  val qrImageAlpha by animateFloatAsState(
    targetValue = if (qrBitmap != null) 1f else 0f,
    animationSpec = tween(durationMillis = if (reducedMotion) 0 else 250, easing = FrameMotion.Ease),
    label = "setupQrImageAlpha",
  )
  Box(
    modifier = Modifier
      .size(pxToDp(300f))
      // Item 23: a #000 70 % plate behind the code (the full box area) so the background never shows through.
      .background(Color.Black.copy(alpha = 0.70f))
      .padding(pxToDp(22f)),
    contentAlignment = Alignment.Center,
  ) {
    FrameCorners(
      visible = true,
      cornerLength = pxToDp(26f),
      strokeWidth = pxToDp(2f),
      entryOffset = 0.dp,
      outsetHorizontal = pxToDp(34f),
      outsetVertical = pxToDp(34f),
      color = FrameColors.Ink.copy(alpha = 0.70f),
      durationMs = 0,
      delayMs = 0,
      modifier = Modifier.matchParentSize(),
    )
    if (qrBitmap != null) {
      Image(
        bitmap = qrBitmap,
        contentDescription = contentDescription,
        filterQuality = FilterQuality.None,
        modifier = Modifier
          .size(pxToDp(256f))
          .graphicsLayer { alpha = qrImageAlpha },
      )
    }
  }
}

@Composable
private fun SetupQrRightColumn(
  qrBitmap: androidx.compose.ui.graphics.ImageBitmap?,
  displayUrl: String,
  subtitle: String,
) {
  Box(
    modifier = Modifier
      .offset(x = pxToDp(980f), y = pxToDp(-10f))
      .width(pxToDp(520f)),
    contentAlignment = Alignment.TopCenter,
  ) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
      SetupQrBox(
        qrBitmap = qrBitmap,
        contentDescription = subtitle,
      )
      Spacer(modifier = Modifier.height(pxToDp(36f)))
      Text(
        text = subtitle,
        style = FrameTypography.edge,
        color = FrameColors.Ink60,
        maxLines = 1,
      )
      Spacer(modifier = Modifier.height(pxToDp(10f)))
      Text(
        text = displayUrl,
        style = SetupTypography.traktUrl,
        color = FrameColors.Ink55,
        textAlign = TextAlign.Center,
        maxLines = 2,
      )
    }
  }
}

@Composable
private fun SetupPlatformsStep(
  isEditMode: Boolean,
  regionCode: String,
  groups: List<Pair<Int, List<SetupPlatformOption>>>,
  columns: Int,
  selectedIds: Set<String>,
  logoProfiles: Map<String, LogoProfile?>,
  peekCardLogo: (String) -> LogoProfile?,
  focusedRow: Int,
  focusedCol: Int,
  onContinueButton: Boolean,
) {
  val uiLanguage = LocalUiLanguage.current
  val countryName = remember(regionCode, uiLanguage) {
    // Item 20: names that changed after the device CLDR (TR -> Türkiye) come from one override table.
    CountryNameRules.displayName(regionCode, localeForLanguageTag(uiLanguage))
  }
  val reducedMotion = rememberReducedMotion()
  val eyebrowText = if (isEditMode) {
    SetupEditModeRules.formatEditEyebrow(
      stringResource(R.string.frame_edit_eyebrow),
      stringResource(R.string.frame_panel_platforms),
    )
  } else {
    stringResource(R.string.setup_platforms_eyebrow)
  }
  val slots = columns.coerceAtLeast(1)
  val totalRows = groups.sumOf { (_, items) -> (items.size + slots - 1) / slots }
  val topPadPx = when {
    totalRows >= 4 -> 128f
    totalRows == 3 -> 156f
    else -> 220f
  }
  val headerGapPx = when {
    totalRows >= 4 -> 20f
    totalRows == 3 -> 28f
    else -> 42f
  }
  val cardHeightPx = when {
    totalRows >= 4 -> 98f
    totalRows == 3 -> 114f
    else -> 128f
  }
  val labelGapPx = if (totalRows >= 3) 12f else 16f
  val intraGroupRowGapPx = if (totalRows >= 4) 12f else 16f
  val groupGapPx = when {
    totalRows >= 4 -> 18f
    totalRows == 3 -> 22f
    else -> 30f
  }

  BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
    // §9.1 item 4b "one size everywhere": equal-ink factors over the whole grid and ONE grid factor
    // (card logo box ÷ dock box), so every logo keeps its dock size ratio and fits its card.
    val unitPx = pxToDp(1f).value
    val gridWidthPx = maxWidth.value / unitPx
    val cardWidthPx = (gridWidthPx - 240f - 22f * (slots - 1)) / slots
    val gridProfiles = groups.flatMap { (_, items) -> items }
      .mapNotNull { o -> (logoProfiles[o.entry.id] ?: peekCardLogo(o.entry.id))?.let { o.entry.id to it } }
      .toMap()
    val gridInkFactors = LogoInkEqualizer.rowFactors(gridProfiles)
    val gridScale = LogoGridScale.factor(
      dockBoxesPx = gridProfiles.map { (id, p) ->
        val f = gridInkFactors[id] ?: 1f
        (p.dockHeightPx * f * p.aspectRatio) to (p.dockHeightPx * f)
      },
      cardWidthPx = cardWidthPx,
      cardHeightPx = cardHeightPx,
    )
    Column(
      modifier = Modifier
        .fillMaxSize()
        .padding(start = pxToDp(120f), top = pxToDp(topPadPx), end = pxToDp(120f)),
    ) {
      Text(
        text = uppercaseUiText(eyebrowText),
        style = FrameTypography.edge,
        color = FrameColors.Ink60,
      )
      Spacer(modifier = Modifier.height(pxToDp(22f)))
      Text(
        text = stringResource(R.string.setup_platforms_title),
        style = SetupTypography.h1Medium,
      )
      Spacer(modifier = Modifier.height(pxToDp(16f)))
      Text(
        text = stringResource(R.string.setup_platforms_body, countryName),
        style = SetupTypography.leadSmall,
        color = FrameColors.Ink60,
      )
      Spacer(modifier = Modifier.height(pxToDp(headerGapPx)))

      var runningRow = 0
      groups.forEach { (labelRes, items) ->
        Text(
          text = uppercaseUiText(stringResource(labelRes)),
          style = SetupTypography.groupLabel,
          color = FrameColors.Ink55,
        )
        Spacer(modifier = Modifier.height(pxToDp(labelGapPx)))
        val rowChunks = items.chunked(slots)
        rowChunks.forEachIndexed { chunkIdx, rowItems ->
          val visualRowIdx = runningRow
          runningRow++
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(pxToDp(22f)),
          ) {
            for (cIdx in 0 until slots) {
              val opt = rowItems.getOrNull(cIdx)
              if (opt == null) {
                Spacer(modifier = Modifier.weight(1f))
              } else {
                val focused = !onContinueButton && focusedRow == visualRowIdx && focusedCol == cIdx
                val selected = opt.entry.id in selectedIds
                SetupPlatformCard(
                  option = opt,
                  profile = logoProfiles[opt.entry.id] ?: peekCardLogo(opt.entry.id),
                  inkFactor = gridInkFactors[opt.entry.id] ?: 1f,
                  gridScale = gridScale,
                  selected = selected,
                  focused = focused,
                  reducedMotion = reducedMotion,
                  modifier = Modifier
                    .weight(1f)
                    .height(pxToDp(cardHeightPx)),
                )
              }
            }
          }
          if (chunkIdx < rowChunks.lastIndex) {
            Spacer(modifier = Modifier.height(pxToDp(intraGroupRowGapPx)))
          }
        }
        Spacer(modifier = Modifier.height(pxToDp(groupGapPx)))
      }

      Spacer(modifier = Modifier.height(pxToDp(4f)))
      Row(verticalAlignment = Alignment.CenterVertically) {
        val canContinue = selectedIds.isNotEmpty() || groups.isEmpty()
        ActionButton(
          icon = FrameIcons.Play,
          label = stringResource(if (isEditMode) R.string.frame_edit_done else R.string.setup_continue),
          focused = onContinueButton,
          enabled = canContinue,
          cornerDelayMs = 0,
        )
        Spacer(modifier = Modifier.width(pxToDp(32f)))
        Text(
          text = uppercaseUiText(
            pluralStringResource(R.plurals.setup_selected_count, selectedIds.size, selectedIds.size),
          ),
          style = FrameTypography.edge,
          color = FrameColors.Ink60,
        )
      }
    }
  }
}

@Composable
private fun SetupPlatformCard(
  option: SetupPlatformOption,
  profile: LogoProfile?,
  inkFactor: Float,
  gridScale: Float,
  selected: Boolean,
  focused: Boolean,
  reducedMotion: Boolean,
  modifier: Modifier = Modifier,
) {
  val logoAlpha by animateFloatAsState(
    targetValue = if (selected) 1.0f else 0.30f,
    animationSpec = tween(durationMillis = if (reducedMotion) 0 else 400, easing = FrameMotion.Ease),
    label = "pcLogo_${option.entry.id}",
  )
  val checkScale by animateFloatAsState(
    targetValue = if (selected) 1.0f else 0.6f,
    animationSpec = tween(durationMillis = if (reducedMotion) 0 else 400, easing = FrameMotion.Spring),
    label = "pcChkS_${option.entry.id}",
  )
  val checkAlpha by animateFloatAsState(
    targetValue = if (selected) 1.0f else 0.0f,
    animationSpec = tween(durationMillis = if (reducedMotion) 0 else 300, easing = FrameMotion.Ease),
    label = "pcChkA_${option.entry.id}",
  )

  BoxWithConstraints(
    modifier = modifier,
    contentAlignment = Alignment.Center,
  ) {
    val cardWidthPx = maxWidth.value / pxToDp(1f).value
    val cardHeightPx = maxHeight.value / pxToDp(1f).value
    val cardScale by animateFloatAsState(
      targetValue = if (focused) FocusScale.forCard(cardWidthPx) else 1.0f,
      animationSpec = tween(durationMillis = if (reducedMotion) 0 else 450, easing = FrameMotion.Spring),
      label = "pcScale_${option.entry.id}",
    )
    Box(
      modifier = Modifier
        .matchParentSize()
        .graphicsLayer {
          scaleX = cardScale
          scaleY = cardScale
        }
        .background(if (focused) FrameColors.Ink.copy(alpha = 0.09f) else FrameColors.Ink.copy(alpha = 0.05f)),
      contentAlignment = Alignment.Center,
    ) {
    if (profile != null) {
      val logoSize = profile.dockSizeDp(inkFactor).let { DpSize(it.width * gridScale, it.height * gridScale) }
      Image(
        bitmap = profile.monoBitmap,
        contentDescription = option.entry.name,
        contentScale = ContentScale.Fit,
        filterQuality = FilterQuality.High,
        modifier = Modifier
          .size(logoSize)
          .offset(y = profile.opticalOffsetYDp(logoSize.height))
          .graphicsLayer { alpha = logoAlpha },
      )
    } else {
      // §8.12 Platform step assets: a logo that is not there yet waits in the Loading state
      // (§8.15 inline) - never the platform name as text.
      LoadingState(
        active = true,
        label = stringResource(R.string.setup_loading),
        variant = LoadingVariant.INLINE,
        regionWidth = pxToDp(cardWidthPx * 0.6f),
        horizontalAlignment = Alignment.CenterHorizontally,
        labelStyle = SetupTypography.installedTag,
        labelColor = FrameColors.Ink60,
      )
    }

    if (option.installed) {
      Text(
        text = uppercaseUiText(stringResource(R.string.setup_installed)),
        style = SetupTypography.installedTag,
        color = FrameColors.Ink40,
        modifier = Modifier
          .align(Alignment.TopStart)
          .padding(start = pxToDp(14f), top = pxToDp(12f)),
      )
    }

    if (checkAlpha > 0.01f) {
      Canvas(
        modifier = Modifier
          .align(Alignment.TopEnd)
          .padding(end = pxToDp(14f), top = pxToDp(12f))
          .size(pxToDp(18f))
          .graphicsLayer {
            alpha = checkAlpha
            scaleX = checkScale
            scaleY = checkScale
          },
      ) {
        val w = size.width
        val h = size.height
        val path = Path().apply {
          moveTo(w * 0.20f, h * 0.52f)
          lineTo(w * 0.40f, h * 0.72f)
          lineTo(w * 0.80f, h * 0.28f)
        }
        drawPath(
          path = path,
          color = FrameColors.Ink,
          style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Square, join = StrokeJoin.Miter),
        )
      }
    }

    Corners(
      visible = focused,
      size = CornerSize.M,
      delayMs = 0,
      modifier = Modifier.matchParentSize(),
    )
    }
  }
}

@Composable
private fun SetupLanguagesStep(
  isEditMode: Boolean,
  choices: SetupLanguageChoices,
  focusedRow: Int,
  isLastStep: Boolean,
  previewBackdrop: BackdropAssets?,
  previewLogoPair: ClearLogoPair?,
  previewLiveDetail: TmdbDetailResponse?,
) {
  val originalLabel = stringResource(R.string.setup_lang_opt_original)
  val globalLabel = stringResource(R.string.setup_lang_opt_global)
  val eyebrowText = if (isEditMode) {
    SetupEditModeRules.formatEditEyebrow(
      stringResource(R.string.frame_edit_eyebrow),
      stringResource(R.string.frame_panel_languages),
    )
  } else {
    stringResource(R.string.setup_language_eyebrow)
  }

  fun formatOptionValue(raw: String): String = when (raw.lowercase(Locale.US)) {
    LanguagePreferencesRules.LANG_ORIGINAL -> originalLabel
    LanguagePreferencesRules.LANG_GLOBAL -> globalLabel
    else -> LanguagePreferencesRules.languageEndonym(raw)
  }

  val rows = listOf(
    Triple(R.string.setup_lang_row_ui, LanguagePreferencesRules.languageEndonym(choices.uiLanguage), choices.uiLanguage),
    Triple(R.string.setup_lang_row_title, formatOptionValue(choices.titleLanguage), choices.titleLanguage),
    Triple(R.string.setup_lang_row_logo, formatOptionValue(choices.logoLanguage), choices.logoLanguage),
    Triple(R.string.setup_lang_row_summary, formatOptionValue(choices.summaryLanguage), choices.summaryLanguage),
  )

  Box(
    modifier = Modifier
      .fillMaxSize()
      .padding(start = pxToDp(120f), top = pxToDp(250f), end = pxToDp(120f)),
  ) {
    Column(modifier = Modifier.width(pxToDp(640f))) {
      Text(
        text = uppercaseUiText(eyebrowText),
        style = FrameTypography.edge,
        color = FrameColors.Ink60,
      )
      Spacer(modifier = Modifier.height(pxToDp(22f)))
      Text(
        text = stringResource(R.string.setup_language_title),
        style = SetupTypography.h1Medium,
        modifier = Modifier.widthIn(max = pxToDp(640f)),
      )
      Spacer(modifier = Modifier.height(pxToDp(46f)))

      Column(verticalArrangement = Arrangement.spacedBy(pxToDp(6f))) {
        rows.forEachIndexed { idx, (labelRes, displayValue, valueTag) ->
          val focused = focusedRow == idx
          Box(
            modifier = Modifier
              .fillMaxWidth()
              .height(pxToDp(76f)),
            contentAlignment = Alignment.CenterStart,
          ) {
            Corners(
              visible = focused,
              size = CornerSize.L,
              delayMs = 0,
              modifier = Modifier.matchParentSize(),
            )
            Row(
              modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = pxToDp(26f)),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Text(
                text = uppercaseUiText(stringResource(labelRes)),
                style = SetupTypography.langRowKey,
                color = FrameColors.Ink55,
                modifier = Modifier.width(pxToDp(170f)),
              )
              Text(
                text = "◀",
                style = SetupTypography.langChevron,
                color = if (focused) FrameColors.Ink else FrameColors.Ink30,
                modifier = Modifier.width(pxToDp(30f)),
              )
              val valueUpper = if (idx == 0) {
                uppercaseUiText(displayValue, valueTag)
              } else if (valueTag == LanguagePreferencesRules.LANG_ORIGINAL || valueTag == LanguagePreferencesRules.LANG_GLOBAL) {
                uppercaseUiText(displayValue)
              } else {
                uppercaseUiText(displayValue, valueTag)
              }
              Text(
                text = valueUpper,
                style = SetupTypography.langRowValue,
                color = if (focused) FrameColors.Ink else FrameColors.Ink72,
                textAlign = TextAlign.Center,
                maxLines = 1,
                modifier = Modifier.weight(1f),
              )
              Text(
                text = "▶",
                style = SetupTypography.langChevron,
                color = if (focused) FrameColors.Ink else FrameColors.Ink30,
                textAlign = TextAlign.End,
                modifier = Modifier.width(pxToDp(30f)),
              )
            }
          }
        }
      }

      Spacer(modifier = Modifier.height(pxToDp(30f)))
      val langBtnKind = SetupEditModeRules.resolveButtonKind(
        step = SetupStepId.LANGUAGES,
        isEditMode = isEditMode,
        isLastStep = isLastStep,
        traktConnected = false,
        showDisconnectWhenConnected = false,
      )
      val langBtnLabelRes = when (langBtnKind) {
        SetupStepButtonKind.DONE -> R.string.frame_edit_done
        SetupStepButtonKind.FINISH -> R.string.setup_finish
        else -> R.string.setup_continue
      }
      ActionButton(
        icon = FrameIcons.Play,
        label = stringResource(langBtnLabelRes),
        focused = focusedRow == 4,
        enabled = true,
        cornerDelayMs = 0,
      )
    }

    // Live preview card on the right (left 820, top 30, 860x484)
    val previewTitle = SetupPreviewData.resolvePreviewTitle(choices.titleLanguage, previewLiveDetail)
    val previewLogoTitle = SetupPreviewData.resolvePreviewTitle(choices.logoLanguage, previewLiveDetail)
    val previewLogoPath = SetupPreviewData.resolvePreviewLogoPath(choices.logoLanguage, previewLiveDetail)
    val previewOverview = SetupPreviewData.resolvePreviewOverview(choices.summaryLanguage, previewLiveDetail)

    Box(
      modifier = Modifier
        .offset(x = pxToDp(820f), y = pxToDp(30f))
        .size(width = pxToDp(860f), height = pxToDp(484f)),
    ) {
      // Slate above frame (-14, -46)
      Text(
        text = buildAnnotatedString {
          withStyle(SpanStyle(color = FrameColors.Ink85)) {
            append(previewTitle.uppercase())
          }
          withStyle(SpanStyle(color = FrameColors.Ink55)) {
            append(" · ${SetupPreviewData.YEAR}")
          }
        },
        style = FrameTypography.cinemaHud,
        maxLines = 1,
        modifier = Modifier.offset(x = pxToDp(-14f), y = pxToDp(-46f)),
      )

      // Outer corner brackets (-14 outset, 26 px, 2 px, Ink70)
      FrameCorners(
        visible = true,
        cornerLength = pxToDp(26f),
        strokeWidth = pxToDp(2f),
        entryOffset = 0.dp,
        outsetHorizontal = pxToDp(14f),
        outsetVertical = pxToDp(14f),
        color = FrameColors.Ink.copy(alpha = 0.70f),
        durationMs = 0,
        delayMs = 0,
        modifier = Modifier.matchParentSize(),
      )

      // Preview frame backdrop + gradient shade + info block
      Box(
        modifier = Modifier
          .fillMaxSize()
          .background(Color(0xFF111111)),
      ) {
        if (previewBackdrop != null) {
          Image(
            bitmap = previewBackdrop.color,
            contentDescription = previewTitle.text,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
          )
        }
        SetupPreviewShade(modifier = Modifier.fillMaxSize())

        Column(
          modifier = Modifier
            .align(Alignment.BottomStart)
            .padding(start = pxToDp(44f), bottom = pxToDp(40f))
            .width(pxToDp(440f)),
        ) {
          Box(
            modifier = Modifier.height(pxToDp(96f)),
            contentAlignment = Alignment.BottomStart,
          ) {
            if (previewLogoPath != null && previewLogoPair != null) {
              val natW = previewLogoPair.widthPx.toFloat().coerceAtLeast(1f)
              val natH = previewLogoPair.heightPx.toFloat().coerceAtLeast(1f)
              val fit = minOf(1f, 360f / natW, 96f / natH)
              Image(
                bitmap = previewLogoPair.color,
                contentDescription = previewTitle.text,
                contentScale = ContentScale.Fit,
                filterQuality = FilterQuality.High,
                modifier = Modifier.size(width = pxToDp(natW * fit), height = pxToDp(natH * fit)),
              )
            } else {
              Text(
                text = previewLogoTitle.uppercase(),
                style = SetupTypography.previewTitleFallback,
                color = FrameColors.Ink,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
              )
            }
          }

          Spacer(modifier = Modifier.height(pxToDp(26f)))
          Text(
            text = uppercaseUiText(stringResource(R.string.setup_preview_info)),
            style = SetupTypography.previewMeta,
            color = FrameColors.Ink72,
            maxLines = 1,
          )
          Spacer(modifier = Modifier.height(pxToDp(14f)))
          Text(
            text = previewOverview.text,
            style = SetupTypography.previewOverview,
            color = FrameColors.Ink86,
            maxLines = 4,
            overflow = TextOverflow.Ellipsis,
          )
        }
      }
    }
  }
}

@Composable
private fun SetupAccountStep(
  isEditMode: Boolean,
  showDisconnectButton: Boolean,
  userCode: String,
  activateUrl: String,
  qrBitmap: androidx.compose.ui.graphics.ImageBitmap?,
  connected: Boolean,
  username: String,
  watchlistCount: Int,
  isLastStep: Boolean,
) {
  val reducedMotion = rememberReducedMotion()
  val qrBlockAlpha by animateFloatAsState(
    targetValue = if (connected) 0f else 1f,
    animationSpec = tween(durationMillis = if (reducedMotion) 0 else 600, easing = FrameMotion.Ease),
    label = "traktQrAlpha",
  )
  val doneAlpha by animateFloatAsState(
    targetValue = if (connected) 1f else 0f,
    animationSpec = tween(
      durationMillis = if (reducedMotion) 0 else 600,
      delayMillis = if (connected && !reducedMotion) 200 else 0,
      easing = FrameMotion.Ease,
    ),
    label = "traktDoneAlpha",
  )
  val eyebrowText = if (isEditMode) {
    SetupEditModeRules.formatEditEyebrow(
      stringResource(R.string.frame_edit_eyebrow),
      stringResource(R.string.frame_panel_trakt),
    )
  } else {
    stringResource(R.string.setup_account_eyebrow)
  }

  Box(
    modifier = Modifier
      .fillMaxSize()
      .padding(start = pxToDp(120f), top = pxToDp(250f), end = pxToDp(120f)),
  ) {
    Column(modifier = Modifier.width(pxToDp(780f))) {
      Text(
        text = uppercaseUiText(eyebrowText),
        style = FrameTypography.edge,
        color = FrameColors.Ink60,
      )
      Spacer(modifier = Modifier.height(pxToDp(22f)))
      Text(
        text = stringResource(R.string.setup_account_title),
        style = SetupTypography.h1Large,
        modifier = Modifier.widthIn(max = pxToDp(780f)),
      )
      Spacer(modifier = Modifier.height(pxToDp(26f)))
      Text(
        text = stringResource(R.string.setup_account_body),
        style = SetupTypography.lead,
        modifier = Modifier.widthIn(max = pxToDp(720f)),
      )
      Spacer(modifier = Modifier.height(pxToDp(56f)))
      val buttonKind = SetupEditModeRules.resolveButtonKind(
        step = SetupStepId.ACCOUNT,
        isEditMode = isEditMode,
        isLastStep = isLastStep,
        traktConnected = connected,
        showDisconnectWhenConnected = showDisconnectButton,
      )
      val buttonLabelRes = when (buttonKind) {
        SetupStepButtonKind.DISCONNECT -> R.string.frame_edit_disconnect
        SetupStepButtonKind.DONE -> R.string.frame_edit_done
        SetupStepButtonKind.FINISH -> R.string.setup_finish
        SetupStepButtonKind.CONTINUE -> R.string.setup_continue
        else -> R.string.setup_skip
      }
      ActionButton(
        icon = if (buttonKind == SetupStepButtonKind.DISCONNECT) null else FrameIcons.Play,
        label = stringResource(buttonLabelRes),
        focused = true,
        enabled = true,
        cornerDelayMs = 0,
      )
    }

    // Right QR + code / Connected status (left 980, top -10, width 520)
    Box(
      modifier = Modifier
        .offset(x = pxToDp(980f), y = pxToDp(-10f))
        .width(pxToDp(520f)),
      contentAlignment = Alignment.TopCenter,
    ) {
      Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.graphicsLayer { alpha = qrBlockAlpha },
      ) {
        SetupQrBox(
          qrBitmap = qrBitmap,
          contentDescription = TraktClient.ACTIVATE_URL_DISPLAY,
        )
        Spacer(modifier = Modifier.height(pxToDp(40f)))
        val displayUrl = activateUrl
          .trim()
          .lowercase(Locale.ROOT)
          .removePrefix("https://")
          .removePrefix("http://")
          .trimEnd('/')
          .ifBlank { TraktClient.ACTIVATE_URL_DISPLAY }
        Text(
          text = displayUrl,
          style = SetupTypography.traktUrl,
          color = FrameColors.Ink55,
          maxLines = 1,
        )
        if (userCode.isNotBlank()) {
          Spacer(modifier = Modifier.height(pxToDp(14f)))
          Text(
            text = TraktClient.formatUserCode(userCode),
            style = SetupTypography.traktCode,
            color = FrameColors.Ink,
            maxLines = 1,
          )
        }
      }

      if (connected || doneAlpha > 0.01f) {
        Column(
          horizontalAlignment = Alignment.CenterHorizontally,
          modifier = Modifier
            .padding(top = pxToDp(120f))
            .graphicsLayer { alpha = doneAlpha },
        ) {
          Text(
            text = "@$username",
            style = SetupTypography.traktUser,
            color = FrameColors.Ink,
            maxLines = 1,
          )
          Spacer(modifier = Modifier.height(pxToDp(12f)))
          Text(
            text = uppercaseUiText(
              pluralStringResource(R.plurals.setup_trakt_connected, watchlistCount, watchlistCount),
            ),
            style = SetupTypography.traktStatus,
            color = FrameColors.Ink60,
            textAlign = TextAlign.Center,
            // Item 22: one line; the box follows the text and never wraps (1920 or 1280 px).
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.wrapContentWidth(unbounded = true),
          )
        }
      }
    }
  }
}

@Composable
private fun SetupPermissionStep(isEditMode: Boolean) {
  val eyebrowText = if (isEditMode) {
    SetupEditModeRules.formatEditEyebrow(
      stringResource(R.string.frame_edit_eyebrow),
      stringResource(R.string.frame_panel_permission),
    )
  } else {
    stringResource(R.string.setup_permission_eyebrow)
  }
  Column(
    modifier = Modifier
      .fillMaxSize()
      .padding(start = pxToDp(120f), top = pxToDp(250f), end = pxToDp(120f)),
  ) {
    Text(
      text = uppercaseUiText(eyebrowText),
      style = FrameTypography.edge,
      color = FrameColors.Ink60,
    )
    Spacer(modifier = Modifier.height(pxToDp(22f)))
    Text(
      text = stringResource(R.string.setup_permission_title),
      style = SetupTypography.h1Large,
      modifier = Modifier.widthIn(max = pxToDp(1150f)),
    )
    Spacer(modifier = Modifier.height(pxToDp(26f)))
    Text(
      text = stringResource(R.string.setup_permission_body),
      style = SetupTypography.lead,
      modifier = Modifier.widthIn(max = pxToDp(780f)),
    )
    Spacer(modifier = Modifier.height(pxToDp(56f)))
    ActionButton(
      icon = FrameIcons.Play,
      label = stringResource(R.string.setup_permission_allow),
      focused = true,
      enabled = true,
      cornerDelayMs = 0,
    )
  }
}

@Composable
private fun SetupBrandStatic(modifier: Modifier = Modifier) {
  Row(
    modifier = modifier,
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Canvas(modifier = Modifier.size(pxToDp(20f))) {
      val s = size.width / 100f
      val color = FrameColors.Ink75
      scale(scaleX = s, scaleY = s, pivot = Offset.Zero) {
        drawRect(color = color, topLeft = Offset(0f, 0f), size = Size(9f, 95.5f))
        drawRect(color = color, topLeft = Offset(4.5f, 0f), size = Size(57.5f, 9f))
        drawRect(color = color, topLeft = Offset(4.5f, 42.5f), size = Size(37.5f, 9f))
        drawRect(color = color, topLeft = Offset(70f, 91f), size = Size(30f, 9f))
        drawRect(color = color, topLeft = Offset(91f, 70f), size = Size(9f, 30f))
      }
    }
    Spacer(modifier = Modifier.width(pxToDp(16f)))
    Text(
      text = "FRAME",
      style = FrameTypography.fmark,
      color = FrameColors.Ink75,
    )
  }
}

@Composable
private fun SetupBackdropShade(modifier: Modifier = Modifier) {
  Canvas(modifier = modifier) {
    drawRect(
      brush = Brush.horizontalGradient(
        0.00f to Color(0xF0050505),
        0.45f to Color(0xB3050505),
        0.80f to Color(0x59050505),
      ),
    )
    drawRect(
      brush = Brush.verticalGradient(
        0.54f to Color.Transparent,
        1.00f to Color(0xEB050505),
      ),
    )
  }
}

@Composable
private fun SetupPreviewShade(modifier: Modifier = Modifier) {
  Canvas(modifier = modifier) {
    drawRect(
      brush = Brush.horizontalGradient(
        0.00f to Color(0xE0050505),
        0.45f to Color(0x73050505),
        0.75f to Color(0x0D050505),
      ),
    )
    drawRect(
      brush = Brush.verticalGradient(
        0.45f to Color.Transparent,
        1.00f to Color(0xD9050505),
      ),
    )
  }
}

@Composable
private fun buildSetupHintItems(
  step: SetupStepId,
  isEditMode: Boolean,
  isLastStep: Boolean,
  platOnContinueBtn: Boolean,
  platRows: List<List<SetupPlatformOption>>,
  platFocusRow: Int,
  platFocusCol: Int,
  selectedIds: Set<String>,
  langFocusRow: Int,
  traktConnected: Boolean,
  showDisconnectButton: Boolean,
  dataDeclineScreenOpen: Boolean = false,
  declineHasOtherHomeApp: Boolean = true,
): List<Pair<String, String>> {
  val ok = stringResource(R.string.key_ok)
  val back = stringResource(R.string.key_back)
  val backAction = stringResource(if (isEditMode) R.string.hint_close else R.string.hint_previous)
  val nextAction = stringResource(
    when {
      isEditMode -> R.string.hint_done
      isLastStep -> R.string.hint_finish
      else -> R.string.hint_continue
    },
  )
  return when (step) {
    SetupStepId.WELCOME -> listOf(ok to stringResource(R.string.onboarding_reel_start))
    SetupStepId.DATA -> if (dataDeclineScreenOpen) {
      if (declineHasOtherHomeApp) {
        listOf(
          stringResource(R.string.key_arrows_lr) to stringResource(R.string.hint_change),
          ok to stringResource(R.string.hint_select),
          back to stringResource(R.string.setup_decline_back),
        )
      } else {
        listOf(
          ok to stringResource(R.string.hint_select),
          back to stringResource(R.string.setup_decline_back),
        )
      }
    } else if (isEditMode) {
      listOf(
        stringResource(R.string.key_arrows_lr) to stringResource(R.string.hint_change),
        ok to stringResource(R.string.hint_select),
      )
    } else {
      listOf(
        stringResource(R.string.key_arrows_lr) to stringResource(R.string.hint_change),
        ok to stringResource(R.string.hint_select),
        back to backAction,
      )
    }
    SetupStepId.PLATFORMS -> {
      if (platOnContinueBtn || platRows.isEmpty()) {
        listOf(
          ok to nextAction,
          "↑" to stringResource(R.string.hint_platforms),
          back to backAction,
        )
      } else {
        val r = platFocusRow.coerceIn(0, platRows.lastIndex)
        val items = platRows[r]
        val c = platFocusCol.coerceIn(0, (items.size - 1).coerceAtLeast(0))
        val isSel = items.getOrNull(c)?.entry?.id in selectedIds
        listOf(
          ok to stringResource(if (isSel) R.string.hint_remove else R.string.hint_add),
          "↓" to stringResource(R.string.hint_next),
          back to backAction,
        )
      }
    }
    SetupStepId.LANGUAGES -> {
      if (langFocusRow == 4) {
        listOf(
          ok to nextAction,
          "↑" to stringResource(R.string.hint_language),
          back to backAction,
        )
      } else {
        listOf(
          stringResource(R.string.key_arrows_lr) to stringResource(R.string.hint_change),
          "↓" to stringResource(R.string.hint_next),
          back to backAction,
        )
      }
    }
    SetupStepId.ACCOUNT -> {
      if (isEditMode) {
        val okAction = if (traktConnected && showDisconnectButton) {
          stringResource(R.string.hint_disconnect)
        } else {
          stringResource(R.string.hint_done)
        }
        listOf(ok to okAction, back to backAction)
      } else if (traktConnected) {
        listOf(ok to nextAction, back to backAction)
      } else {
        listOf(ok to stringResource(R.string.hint_skip), back to backAction)
      }
    }
    SetupStepId.PERMISSION -> {
      listOf(ok to stringResource(R.string.hint_allow), back to backAction)
    }
  }
}

private object SetupTypography {
  val h1Large: TextStyle
    get() = TextStyle(
      fontFamily = ArchivoW800Wdth118,
      fontWeight = FontWeight(800),
      fontSize = pxToSp(64f),
      lineHeight = pxToSp(65.3f),
      color = FrameColors.Ink,
      platformStyle = CapHeightTrimPlatformStyle,
      lineHeightStyle = NaturalLineStyle,
    )

  val h1Medium: TextStyle
    get() = TextStyle(
      fontFamily = ArchivoW800Wdth118,
      fontWeight = FontWeight(800),
      fontSize = pxToSp(52f),
      lineHeight = pxToSp(53f),
      color = FrameColors.Ink,
      platformStyle = CapHeightTrimPlatformStyle,
      lineHeightStyle = NaturalLineStyle,
    )

  val lead: TextStyle
    get() = TextStyle(
      fontFamily = ArchivoW400Wdth100,
      fontWeight = FontWeight(400),
      fontSize = pxToSp(25f),
      lineHeight = pxToSp(37.5f),
      color = FrameColors.Ink86,
      platformStyle = CapHeightTrimPlatformStyle,
      lineHeightStyle = NaturalLineStyle,
    )

  val leadSmall: TextStyle
    get() = TextStyle(
      fontFamily = ArchivoW400Wdth100,
      fontWeight = FontWeight(400),
      fontSize = pxToSp(21f),
      lineHeight = pxToSp(31.5f),
      color = FrameColors.Ink60,
      platformStyle = CapHeightTrimPlatformStyle,
      lineHeightStyle = NaturalLineStyle,
    )

  val prep: TextStyle
    get() = FrameTypography.monoSlate

  val groupLabel: TextStyle
    get() = FrameTypography.monoSlate

  val installedTag: TextStyle
    get() = FrameTypography.monoLabel

  val platformWordmarkFallback: TextStyle
    get() = TextStyle(
      fontFamily = ArchivoW700Wdth125,
      fontWeight = FontWeight(700),
      fontSize = pxToSp(30f),
      lineHeight = pxToSp(30f),
      letterSpacing = 0.03.em,
      color = FrameColors.Ink,
      platformStyle = CapHeightTrimPlatformStyle,
      lineHeightStyle = NaturalLineStyle,
    )

  val langRowKey: TextStyle
    get() = TextStyle(
      fontFamily = IBMPlexMonoFamily,
      fontWeight = FontWeight(400),
      fontSize = pxToSp(15f),
      lineHeight = pxToSp(15f),
      letterSpacing = 0.20.em,
      color = FrameColors.Ink55,
      platformStyle = CapHeightTrimPlatformStyle,
      lineHeightStyle = NaturalLineStyle,
    )

  val langChevron: TextStyle
    get() = TextStyle(
      fontFamily = IBMPlexMonoFamily,
      fontWeight = FontWeight(400),
      fontSize = pxToSp(18f),
      lineHeight = pxToSp(18f),
      color = FrameColors.Ink30,
      platformStyle = CapHeightTrimPlatformStyle,
      lineHeightStyle = NaturalLineStyle,
    )

  val langRowValue: TextStyle
    get() = TextStyle(
      fontFamily = ArchivoW700Wdth118,
      fontWeight = FontWeight(700),
      fontSize = pxToSp(21f),
      lineHeight = pxToSp(21f),
      letterSpacing = 0.16.em,
      color = FrameColors.Ink72,
      platformStyle = CapHeightTrimPlatformStyle,
      lineHeightStyle = NaturalLineStyle,
    )

  val previewTitleFallback: TextStyle
    get() = TextStyle(
      fontFamily = ArchivoW800Wdth118,
      fontWeight = FontWeight(800),
      fontSize = pxToSp(44f),
      lineHeight = pxToSp(41.8f),
      color = FrameColors.Ink,
      platformStyle = CapHeightTrimPlatformStyle,
      lineHeightStyle = NaturalLineStyle,
    )

  val previewMeta: TextStyle
    get() = TextStyle(
      fontFamily = ArchivoW400Wdth112,
      fontWeight = FontWeight(400),
      fontSize = pxToSp(14f),
      lineHeight = pxToSp(16.8f),
      letterSpacing = 0.12.em,
      color = FrameColors.Ink72,
      platformStyle = CapHeightTrimPlatformStyle,
      lineHeightStyle = NaturalLineStyle,
    )

  val previewOverview: TextStyle
    get() = TextStyle(
      fontFamily = ArchivoW400Wdth100,
      fontWeight = FontWeight(400),
      fontSize = pxToSp(17f),
      lineHeight = pxToSp(25.5f),
      color = FrameColors.Ink86,
      platformStyle = CapHeightTrimPlatformStyle,
      lineHeightStyle = NaturalLineStyle,
    )

  val traktUrl: TextStyle
    get() = TextStyle(
      fontFamily = IBMPlexMonoFamily,
      fontWeight = FontWeight(400),
      fontSize = pxToSp(17f),
      lineHeight = pxToSp(17f),
      letterSpacing = 0.14.em,
      color = FrameColors.Ink55,
      platformStyle = CapHeightTrimPlatformStyle,
      lineHeightStyle = NaturalLineStyle,
    )

  val traktCode: TextStyle
    get() = TextStyle(
      fontFamily = IBMPlexMonoFamily,
      fontWeight = FontWeight(500),
      fontSize = pxToSp(46f),
      lineHeight = pxToSp(46f),
      letterSpacing = 0.32.em,
      color = FrameColors.Ink,
      platformStyle = CapHeightTrimPlatformStyle,
      lineHeightStyle = NaturalLineStyle,
    )

  val traktUser: TextStyle
    get() = TextStyle(
      fontFamily = ArchivoW800Wdth118,
      fontWeight = FontWeight(800),
      fontSize = pxToSp(40f),
      lineHeight = pxToSp(42f),
      color = FrameColors.Ink,
      platformStyle = CapHeightTrimPlatformStyle,
      lineHeightStyle = NaturalLineStyle,
    )

  val traktStatus: TextStyle
    get() = TextStyle(
      fontFamily = IBMPlexMonoFamily,
      fontWeight = FontWeight(400),
      fontSize = pxToSp(15f),
      lineHeight = pxToSp(18f),
      letterSpacing = 0.20.em,
      color = FrameColors.Ink60,
      platformStyle = CapHeightTrimPlatformStyle,
      lineHeightStyle = NaturalLineStyle,
    )
}

internal fun buildTraktActivateQrUrl(
  verificationUrl: String,
  userCode: String?,
): String {
  val baseUrl = verificationUrl.trim().trimEnd('/').ifBlank { TraktClient.ACTIVATE_URL_QR }
  val compactCode = userCode.orEmpty().filterNot { it.isWhitespace() }
  if (compactCode.isEmpty()) return baseUrl
  val encodedCode = URLEncoder.encode(compactCode, Charsets.UTF_8.name())
  return "$baseUrl/$encodedCode"
}
