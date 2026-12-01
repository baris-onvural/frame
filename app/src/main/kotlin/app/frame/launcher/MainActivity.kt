package app.frame.launcher

import android.app.LocaleManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Color as AndroidColor
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.os.LocaleList
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ViewTreeObserver
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import app.frame.launcher.data.FramePreferences
import app.frame.launcher.data.LanguagePreferencesRules
import app.frame.launcher.data.PersistedFrameState
import app.frame.launcher.data.live.CatalogSyncScheduler
import app.frame.launcher.domain.rules.LocalUiLanguage
import app.frame.launcher.domain.rules.TelemetryConsentRules
import app.frame.launcher.domain.rules.WAKE_RESCUE_TIMEOUT_MS
import app.frame.launcher.domain.rules.WakeRescueDecision
import app.frame.launcher.domain.rules.WakeRescueInput
import app.frame.launcher.domain.rules.decideWakeRescue
import app.frame.launcher.domain.rules.isWakeOpaqueFrameCommitted
import app.frame.launcher.domain.rules.localeForLanguageTag
import app.frame.launcher.ui.onboarding.OnboardingOverlay
import app.frame.launcher.ui.onboarding.OnboardingSetupDeps
import app.frame.launcher.ui.onboarding.SetupStepId
import app.frame.launcher.ui.onboarding.WaitingCornersDrawable
import app.frame.launcher.ui.onboarding.resolveWaitingCornersSlateHeightDesignPx
import app.frame.launcher.ui.stage.FrameStage1Screen
import app.frame.launcher.ui.stage.IntroBootDecisionInput
import app.frame.launcher.ui.stage.OnboardingHostState
import app.frame.launcher.ui.stage.shouldPlayIntroOnColdStart
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {

  private val graph by lazy { FrameAppGraph.get(applicationContext) }
  private val framePreferences get() = graph.framePreferences
  private val introReelStore get() = graph.introReelStore
  private val networkMonitor get() = graph.networkMonitor
  private val providerMapRepository get() = graph.providerMapRepository
  private val systemTargetResolver get() = graph.systemTargetResolver
  private val logoAnalyzer get() = graph.logoAnalyzer
  private val cinemaZoneAnalyzer get() = graph.cinemaZoneAnalyzer
  private val backdropManager get() = graph.backdropManager
  private val clearLogoManager get() = graph.clearLogoManager
  private val drawerArtManager get() = graph.drawerArtManager
  private val traktClient get() = graph.traktClient
  private val liveCatalogRepository get() = graph.liveCatalogRepository

  private var onboardingHostState: OnboardingHostState? = null
  private var debugForceIntroToken by mutableIntStateOf(0)
  private var waitingCornersActive = false

  private var pendingTvPermissionCallback: ((Boolean) -> Unit)? = null
  private var pendingVoiceSearchCallback: ((String) -> Unit)? = null
  private var wakeIntroToken by mutableIntStateOf(0)
  private var stageScreenOffHandler: (() -> Unit)? = null
  private var registeredScreenOffListener: ((Boolean) -> Unit)? = null
  private var windowFocusToken by mutableIntStateOf(0)
  private var fallbackMenuKeyToken by mutableIntStateOf(0)
  private var fallbackMenuKeyConsumedDown = false
  private var activityInteractionSeq by mutableIntStateOf(0)
  private var isActivityResumed = false
  private var awaitingWakeOpaqueFrame = false
  private var wakeOpaqueLayerDrawn = false
  private var wakeOpaqueFrameCommitted = false
  private var wakeFrameCommitPending = false
  private var wakeResumedAtElapsedMs = 0L
  private var wakeDrawListener: ViewTreeObserver.OnDrawListener? = null
  private var wakeRescueJob: Job? = null

  private val requestTvListingsLauncher = registerForActivityResult(
    ActivityResultContracts.RequestPermission(),
  ) { granted ->
    val cb = pendingTvPermissionCallback
    pendingTvPermissionCallback = null
    cb?.invoke(granted)
  }

  private val voiceSearchLauncher = registerForActivityResult(
    ActivityResultContracts.StartActivityForResult(),
  ) { result ->
    val cb = pendingVoiceSearchCallback
    pendingVoiceSearchCallback = null
    if (result.resultCode == RESULT_OK) {
      val spoken = result.data
        ?.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS)
        ?.firstOrNull()
        ?.trim()
      if (!spoken.isNullOrEmpty()) {
        cb?.invoke(spoken)
      }
    }
  }

  private fun hasTvListingsPermission(): Boolean {
    return ContextCompat.checkSelfPermission(
      this,
      "android.permission.READ_TV_LISTINGS",
    ) == PackageManager.PERMISSION_GRANTED
  }

  override fun attachBaseContext(newBase: Context) {
    val mirroredLang = FramePreferences.readMirroredUiLanguage(newBase)
    if (mirroredLang != null) {
      val config = Configuration(newBase.resources.configuration).apply {
        setLocale(localeForLanguageTag(mirroredLang))
      }
      super.attachBaseContext(newBase.createConfigurationContext(config))
    } else {
      super.attachBaseContext(newBase)
    }
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    app.frame.launcher.domain.rules.initTitleLocaleDetector(applicationContext)
    applyFullscreenTvWindow()

    val introMirror = FramePreferences.readOrPrimeIntroLaunchMirror(this)
    val currentBootCount = runCatching {
      Settings.Global.getInt(contentResolver, Settings.Global.BOOT_COUNT, -1)
    }.getOrDefault(-1)
    val currentBootEpochMs = System.currentTimeMillis() - SystemClock.elapsedRealtime()
    val debugForceIntro = isDebugForceIntroIntent(intent)
    val wakeIntro =
      (consumeWakeIntroExtra(intent) || graph.wakeController.consumePendingWakeIntroRelaunch()) &&
        introMirror.onboarded
    val willPlayBootIntro = shouldPlayIntroOnColdStart(
      IntroBootDecisionInput(
        onboarded = introMirror.onboarded,
        currentBootCount = currentBootCount,
        currentBootEpochMs = currentBootEpochMs,
        lastIntroBootCount = introMirror.lastIntroBootCount,
        lastIntroBootEpochMs = introMirror.lastIntroBootEpochMs,
      ),
    )
    val willPlayColdStartIntro = willPlayBootIntro || debugForceIntro || wakeIntro
    val hostState = when {
      willPlayColdStartIntro -> OnboardingHostState(
        initialOpen = true,
        initialIntroOnly = true,
        initialIntroFinished = false,
        initialHandledBootIntroCheck = true,
        initialHomeComposed = false,
        initialHomeRisePending = true,
      )
      !introMirror.onboarded -> OnboardingHostState(
        initialOpen = true,
        initialIntroOnly = false,
        initialIntroFinished = false,
        initialHandledBootIntroCheck = true,
        initialHomeComposed = true,
        initialHomeRisePending = false,
      )
      else -> OnboardingHostState(
        initialOpen = false,
        initialIntroOnly = false,
        initialIntroFinished = true,
        initialHandledBootIntroCheck = true,
        initialHomeComposed = true,
        initialHomeRisePending = false,
      )
    }
    onboardingHostState = hostState
    if (wakeIntro) {
      awaitingWakeOpaqueFrame = true
      wakeOpaqueLayerDrawn = false
      wakeOpaqueFrameCommitted = false
      wakeFrameCommitPending = false
      wakeResumedAtElapsedMs = 0L
    }
    if (willPlayColdStartIntro) {
      applyWaitingCornersWindowBackground()
    } else {
      resetWindowBackgroundToBlack()
    }

    val screenOffListener: (Boolean) -> Unit = { frameWasFront ->
      stageScreenOffHandler?.invoke()
      awaitingWakeOpaqueFrame = false
      cancelWakeRescueWatchdog()
      detachWakeDrawObserver()
      val onboarded = FramePreferences.readOrPrimeIntroLaunchMirror(this).onboarded
      if (frameWasFront && onboarded) {
        enterWakeWaitingState(hostState)
      } else if (hostState.open && hostState.introOnly) {
        finishIntroState(hostState)
      }
    }
    registeredScreenOffListener = screenOffListener
    graph.wakeController.setScreenOffListener(screenOffListener)

    setContent {
      val systemLocale = remember {
        runCatching { Resources.getSystem()?.configuration?.locales?.get(0) }.getOrNull()
          ?: Locale.getDefault()
      }
      val mirroredUiLanguage = remember { FramePreferences.readMirroredUiLanguage(this@MainActivity) }
      val persistedState by framePreferences.stateFlow.collectAsState(initial = PersistedFrameState())
      var liveUiLanguageOverride by remember { mutableStateOf<String?>(null) }
      LaunchedEffect(persistedState.uiLanguage) {
        if (liveUiLanguageOverride != null && persistedState.uiLanguage == liveUiLanguageOverride) {
          liveUiLanguageOverride = null
        }
      }
      LaunchedEffect(persistedState.loaded, persistedState.onboarded, persistedState.telemetryNoticeVersion) {
        if (persistedState.loaded && persistedState.onboarded) {
          CatalogSyncScheduler.scheduleDaily(applicationContext)
          when (
            TelemetryConsentRules.decideGate(
              onboarded = persistedState.onboarded,
              acceptedNoticeVersion = persistedState.telemetryNoticeVersion,
            )
          ) {
            TelemetryConsentRules.GateDecision.STANDALONE_NOTICE -> {
              if (hostState.editStep != SetupStepId.DATA) {
                hostState.open = true
                hostState.introOnly = false
                hostState.editStep = SetupStepId.DATA
              }
            }
            TelemetryConsentRules.GateDecision.ACCEPTED -> {
              if (!hostState.open && hostState.homeComposed) {
                graph.telemetry.initializeIfAccepted(persistedState.telemetryNoticeVersion)
              }
            }
            TelemetryConsentRules.GateDecision.FULL_SETUP -> Unit
          }
        }
      }
      LaunchedEffect(willPlayBootIntro, debugForceIntro, wakeIntro, debugForceIntroToken, wakeIntroToken) {
        if (willPlayBootIntro || debugForceIntro || wakeIntro || debugForceIntroToken > 0 || wakeIntroToken > 0) {
          val reason = when {
            wakeIntroToken > 0 || (wakeIntro && !willPlayBootIntro && !debugForceIntro) -> "wake"
            willPlayBootIntro && !debugForceIntro && debugForceIntroToken == 0 -> "boot"
            else -> "debugForceIntro"
          }
          Log.i("FrameIntro", "play reason=$reason")
          if (willPlayBootIntro) {
            framePreferences.markIntroPlayedForBoot(currentBootCount, currentBootEpochMs)
          }
          // Pre-warm home singletons, bundled tables, and catalog cache off the main thread while the reel plays
          delay(250L)
          withContext(Dispatchers.IO) {
            graph.prewarmForHome()
          }
        }
      }
      val activeUiLanguage = liveUiLanguageOverride ?: if (persistedState.loaded) {
        persistedState.resolvedUiLanguage(systemLocale.toLanguageTag())
      } else {
        mirroredUiLanguage ?: LanguagePreferencesRules.defaultUiLanguage(systemLocale.toLanguageTag())
      }
      val uiLocale = remember(activeUiLanguage) { localeForLanguageTag(activeUiLanguage) }
      val baseConfiguration = LocalConfiguration.current
      val localizedConfiguration = remember(baseConfiguration, uiLocale) {
        Configuration(baseConfiguration).apply { setLocale(uiLocale) }
      }
      val localizedContext = remember(this@MainActivity, localizedConfiguration) {
        this@MainActivity.createConfigurationContext(localizedConfiguration)
      }
      val scope = rememberCoroutineScope()

      val handleUiLanguageChange: (String) -> Unit = { nextLang ->
        liveUiLanguageOverride = nextLang
        FramePreferences.writeMirroredUiLanguage(this@MainActivity, nextLang, commit = false)
        scope.launch { framePreferences.saveUiLanguage(nextLang) }
      }
      val handleRequestTvListingsPermission: ((Boolean) -> Unit) -> Unit = { onResult ->
        if (hasTvListingsPermission()) {
          onResult(true)
        } else {
          pendingTvPermissionCallback = onResult
          runCatching {
            requestTvListingsLauncher.launch("android.permission.READ_TV_LISTINGS")
          }.onFailure {
            pendingTvPermissionCallback = null
            onResult(hasTvListingsPermission())
          }
        }
      }

      LaunchedEffect(activeUiLanguage, localizedConfiguration) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
          val lm = getSystemService(LocaleManager::class.java)
          val desired = LocaleList.forLanguageTags(activeUiLanguage)
          if (lm != null && lm.applicationLocales != desired) {
            lm.applicationLocales = desired
          }
        } else {
          @Suppress("DEPRECATION")
          resources.updateConfiguration(localizedConfiguration, resources.displayMetrics)
          @Suppress("DEPRECATION")
          applicationContext.resources.updateConfiguration(
            localizedConfiguration,
            applicationContext.resources.displayMetrics,
          )
        }
      }

      CompositionLocalProvider(
        LocalContext provides localizedContext,
        LocalConfiguration provides localizedConfiguration,
        LocalResources provides localizedContext.resources,
        LocalUiLanguage provides activeUiLanguage,
      ) {
        Box(modifier = Modifier.fillMaxSize()) {
          if (hostState.homeComposed) {
            FrameStage1Screen(
              framePreferences = framePreferences,
              networkMonitor = networkMonitor,
              providerMapRepository = providerMapRepository,
              systemTargetResolver = systemTargetResolver,
              logoAnalyzer = logoAnalyzer,
              cinemaZoneAnalyzer = cinemaZoneAnalyzer,
              backdropManager = backdropManager,
              clearLogoManager = clearLogoManager,
              drawerArtManager = drawerArtManager,
              liveCatalogRepository = liveCatalogRepository,
              traktClient = traktClient,
              hasTvListingsPermission = ::hasTvListingsPermission,
              onRegisterScreenOffHandler = { stageScreenOffHandler = it },
              windowFocusToken = windowFocusToken,
              fallbackMenuKeyToken = fallbackMenuKeyToken,
              activityInteractionSeq = activityInteractionSeq,
              onUiLanguageChange = handleUiLanguageChange,
              onRequestTvListingsPermission = handleRequestTvListingsPermission,
              onRequestVoiceSearch = { locale, onResult ->
                pendingVoiceSearchCallback = onResult
                val intent = Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                  putExtra(
                    android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                    android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM,
                  )
                  val langTag = locale.toLanguageTag()
                  putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE, langTag)
                  putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, langTag)
                }
                runCatching { voiceSearchLauncher.launch(intent) }.onFailure {
                  pendingVoiceSearchCallback = null
                }
              },
              onboardingHostState = hostState,
            )
          }

          val setupInitialLanguages = remember(
            persistedState.loaded,
            persistedState.uiLanguage,
            persistedState.titleLanguage,
            persistedState.logoLanguage,
            persistedState.summaryLanguage,
            activeUiLanguage,
          ) {
            persistedState.resolvedLanguageChoices(systemLocale.toLanguageTag())
          }
          val editTraktWatchlistCount = remember(hostState.open, hostState.editStep, hostState.debugReplayToken) {
            if (hostState.editStep == SetupStepId.ACCOUNT) {
              liveCatalogRepository.readTraktSnapshot().watchlist.size
            } else {
              0
            }
          }
          OnboardingOverlay(
            open = hostState.open,
            hasPreGrantedPermission = hasTvListingsPermission(),
            introReelStore = introReelStore,
            framePreferences = framePreferences,
            setupDepsProvider = {
              OnboardingSetupDeps(
                backdropManager = backdropManager,
                providerMapRepository = providerMapRepository,
                logoAnalyzer = logoAnalyzer,
                clearLogoManager = clearLogoManager,
                liveCatalogRepository = liveCatalogRepository,
                traktClient = traktClient,
              )
            },
            initialSelectedPlatformIds = if (hostState.editStep == SetupStepId.PLATFORMS) {
              persistedState.selectedPlatformIds ?: hostState.editFallbackPlatformIds
            } else {
              persistedState.selectedPlatformIds
            },
            initialLanguages = setupInitialLanguages,
            editStep = hostState.editStep,
            initialTraktConnected = persistedState.hasTraktSession && traktClient.isConfigured,
            initialTraktUsername = persistedState.traktUsername,
            initialTraktWatchlistCount = editTraktWatchlistCount,
            introOnly = hostState.introOnly,
            homeReadyForRise = hostState.homeReadyForRise,
            debugStepOverride = hostState.debugStepOverride,
            debugGrantedOverride = hostState.debugGrantedOverride,
            debugTimeOverrideSec = hostState.debugTimeOverrideSec,
            debugReplayToken = hostState.debugReplayToken,
            grainShiftEnabled = hostState.grainShiftEnabled,
            onUiLanguageChange = handleUiLanguageChange,
            onAcceptDataNotice = {
              scope.launch {
                framePreferences.setTelemetryNoticeVersion(TelemetryConsentRules.CURRENT_NOTICE_VERSION)
              }
              graph.telemetry.initializeIfAccepted(TelemetryConsentRules.CURRENT_NOTICE_VERSION)
            },
            onStandaloneDataAccepted = {
              hostState.open = false
              hostState.editStep = null
              hostState.homeComposed = true
            },
            onIntroReelStarted = {
              hostState.homeRisePending = true
              hostState.homeReadyForRise = false
              hostState.homeRiseComplete = false
              hostState.introFinished = false
              val bootCountNow = runCatching {
                Settings.Global.getInt(contentResolver, Settings.Global.BOOT_COUNT, -1)
              }.getOrDefault(-1)
              val bootEpochNow = System.currentTimeMillis() - SystemClock.elapsedRealtime()
              scope.launch {
                framePreferences.setOnboarded(true)
                framePreferences.markIntroPlayedForBoot(bootCountNow, bootEpochNow)
              }
              if (!hostState.introOnly) {
                graph.telemetry.logEvent(
                  "setup_completed",
                  mapOf(
                    "platform_ids" to persistedState.selectedPlatformIds.orEmpty().joinToString(","),
                    "ui_language" to activeUiLanguage,
                    "trakt_connected" to (persistedState.hasTraktSession && traktClient.isConfigured),
                  ),
                )
              }
            },
            onFirstCutShown = { resetWindowBackgroundToBlack() },
            onIntroFinished = {
              resetWindowBackgroundToBlack()
              hostState.introFinished = true
            },
            onStartHomeBuild = {
              if (BuildConfig.DEBUG) {
                Log.i(
                  "FrameIntro",
                  "homeBuildStart sinceProcStartMs=${SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime()}",
                )
              }
              hostState.homeComposed = true
            },
            onRequestPermission = { cb ->
              handleRequestTvListingsPermission { granted -> cb(granted) }
            },
            onEditPlatformsComplete = { ids -> hostState.onEditPlatformsComplete?.invoke(ids) },
            onEditLanguagesComplete = { choices -> hostState.onEditLanguagesComplete?.invoke(choices) },
            onEditTraktConnected = { hostState.onEditTraktConnected?.invoke() },
            onEditTraktDisconnected = { hostState.onEditTraktDisconnected?.invoke() },
            onEditAccountComplete = { hostState.closeEditMode() },
            onEditPermissionComplete = { granted -> hostState.onEditPermissionComplete?.invoke(granted) },
            onRegisterEditIdleClose = { cb -> hostState.onEditIdleClose = cb },
            onComplete = {
              resetWindowBackgroundToBlack()
              hostState.homeComposed = true
              hostState.open = false
              hostState.editStep = null
              hostState.editFallbackPlatformIds = null
              hostState.introOnly = false
              hostState.debugStepOverride = null
              if (persistedState.loaded &&
                TelemetryConsentRules.isCollectionAllowed(persistedState.telemetryNoticeVersion)
              ) {
                graph.telemetry.initializeIfAccepted(persistedState.telemetryNoticeVersion)
              }
              hostState.debugGrantedOverride = null
              hostState.debugTimeOverrideSec = null
            },
            onOpaqueLayerDrawn = {
              if (awaitingWakeOpaqueFrame) {
                wakeOpaqueLayerDrawn = true
              }
            },
            modifier = Modifier.fillMaxSize(),
          )
        }
      }
    }
  }

  override fun onWindowFocusChanged(hasFocus: Boolean) {
    super.onWindowFocusChanged(hasFocus)
    if (hasFocus) {
      applyFullscreenTvWindow()
      windowFocusToken++
    }
  }

  override fun dispatchKeyEvent(event: KeyEvent): Boolean {
    if (event.action == KeyEvent.ACTION_DOWN || event.action == KeyEvent.ACTION_UP) {
      val code = event.keyCode
      val isVolumeOrPower = code == KeyEvent.KEYCODE_VOLUME_UP ||
        code == KeyEvent.KEYCODE_VOLUME_DOWN ||
        code == KeyEvent.KEYCODE_VOLUME_MUTE ||
        code == KeyEvent.KEYCODE_POWER
      if (!isVolumeOrPower) {
        activityInteractionSeq++
        liveCatalogRepository.prepQueue.onKeyInput()
      }
    }
    if (event.keyCode == KeyEvent.KEYCODE_MENU) {
      Log.i(
        "FrameActivity",
        "dispatchKeyEvent KEYCODE_MENU action=${event.action} repeat=${event.repeatCount} hasFocus=${window?.decorView?.hasFocus()}",
      )
    }
    if (super.dispatchKeyEvent(event)) {
      if (event.keyCode == KeyEvent.KEYCODE_MENU && event.action == KeyEvent.ACTION_DOWN) {
        fallbackMenuKeyConsumedDown = false
      }
      return true
    }
    if (event.keyCode == KeyEvent.KEYCODE_MENU) {
      if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
        fallbackMenuKeyConsumedDown = true
        fallbackMenuKeyToken++
        windowFocusToken++
        Log.i("FrameActivity", "dispatchKeyEvent KEYCODE_MENU fallback token=$fallbackMenuKeyToken")
        return true
      }
      if (event.action == KeyEvent.ACTION_UP && fallbackMenuKeyConsumedDown) {
        fallbackMenuKeyConsumedDown = false
        return true
      }
    }
    return false
  }

  override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
    if (ev.actionMasked == MotionEvent.ACTION_DOWN || ev.actionMasked == MotionEvent.ACTION_UP) {
      activityInteractionSeq++
    }
    return super.dispatchTouchEvent(ev)
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    if (intent.hasCategory(Intent.CATEGORY_HOME)) {
      graph.telemetry.startNamedTrace("home_press_to_home_frame")
    }
    val hostState = onboardingHostState ?: return
    val selfWake = consumeSelfWakeIntroExtra(intent)
    if (isDebugForceIntroIntent(intent)) {
      startIntroReplay(hostState)
      debugForceIntroToken++
    } else if (consumeWakeIntroExtra(intent) && FramePreferences.readOrPrimeIntroLaunchMirror(this).onboarded) {
      if (selfWake) {
        startWakeIntroInPlace(hostState)
        startWakeRescueWatchdogIfNeeded()
      } else {
        // Recreate so the wake launch builds a fresh Window/Surface/Compose tree via onCreate,
        // matching cold start and avoiding stale stopped ViewRootImpl/Stage state behind the previous app.
        applyFullscreenTvWindow()
        applyWaitingCornersWindowBackground()
        graph.wakeController.markPendingWakeIntroRelaunch()
        recreate()
      }
    }
  }

  private fun startWakeIntroInPlace(hostState: OnboardingHostState) {
    awaitingWakeOpaqueFrame = true
    wakeOpaqueLayerDrawn = false
    wakeOpaqueFrameCommitted = false
    wakeFrameCommitPending = false
    wakeResumedAtElapsedMs = 0L
    startIntroReplay(hostState)
    wakeIntroToken++
  }

  private fun startIntroReplay(hostState: OnboardingHostState) {
    applyFullscreenTvWindow()
    applyWaitingCornersWindowBackground()
    hostState.homeComposed = false
    hostState.homeRisePending = true
    hostState.homeReadyForRise = false
    hostState.homeRiseComplete = false
    hostState.introOnly = true
    hostState.introFinished = false
    hostState.handledBootIntroCheck = true
    hostState.editStep = null
    hostState.editFallbackPlatformIds = null
    hostState.debugStepOverride = null
    hostState.debugGrantedOverride = null
    hostState.debugTimeOverrideSec = null
    hostState.debugReplayToken++
    hostState.open = true
  }

  private fun enterWakeWaitingState(hostState: OnboardingHostState) {
    applyFullscreenTvWindow()
    applyWaitingCornersWindowBackground()
    hostState.homeComposed = false
    hostState.open = false
    hostState.introOnly = false
    hostState.introFinished = true
    hostState.homeRisePending = false
    hostState.homeReadyForRise = true
    hostState.homeRiseComplete = true
    hostState.editStep = null
    hostState.editFallbackPlatformIds = null
    Snapshot.sendApplyNotifications()
  }

  private fun finishIntroState(hostState: OnboardingHostState) {
    resetWindowBackgroundToBlack()
    hostState.open = false
    hostState.introOnly = false
    hostState.introFinished = true
    hostState.homeRisePending = false
    hostState.homeReadyForRise = true
    hostState.homeRiseComplete = true
    hostState.homeComposed = true
  }

  override fun onResume() {
    super.onResume()
    isActivityResumed = true
    graph.setForeground(true)
    windowFocusToken++
    graph.cancelPendingHideSweep()
    val hostState = onboardingHostState
    if (hostState != null &&
      graph.wakeController.consumePendingSelfWakeIntro(
        onboarded = FramePreferences.readOrPrimeIntroLaunchMirror(this).onboarded,
      )
    ) {
      startWakeIntroInPlace(hostState)
    }
    graph.wakeController.onFrameResumed()
    startWakeRescueWatchdogIfNeeded()
  }

  override fun onPause() {
    isActivityResumed = false
    graph.setForeground(false)
    cancelWakeRescueWatchdog()
    val interactive = getSystemService(PowerManager::class.java)?.isInteractive ?: true
    graph.wakeController.onFramePaused(interactive)
    super.onPause()
  }

  override fun onDestroy() {
    cancelWakeRescueWatchdog()
    detachWakeDrawObserver()
    registeredScreenOffListener?.let { graph.wakeController.clearScreenOffListener(it) }
    registeredScreenOffListener = null
    stageScreenOffHandler = null
    super.onDestroy()
  }

  private fun attachWakeDrawObserver() {
    if (!awaitingWakeOpaqueFrame || wakeOpaqueFrameCommitted || wakeDrawListener != null) return
    val decor = window.decorView
    val listener = ViewTreeObserver.OnDrawListener {
      if (!awaitingWakeOpaqueFrame || wakeOpaqueFrameCommitted || wakeFrameCommitPending) return@OnDrawListener
      wakeFrameCommitPending = true
      decor.viewTreeObserver.registerFrameCommitCallback {
        wakeFrameCommitPending = false
        if (!awaitingWakeOpaqueFrame || wakeOpaqueFrameCommitted) return@registerFrameCommitCallback
        if (isWakeOpaqueFrameCommitted(opaqueLayerDrawn = wakeOpaqueLayerDrawn, frameCommitted = true)) {
          wakeOpaqueFrameCommitted = true
          awaitingWakeOpaqueFrame = false
          cancelWakeRescueWatchdog()
          detachWakeDrawObserver()
          graph.wakeController.onWakeIntroFrameCommitted()
        }
      }
    }
    wakeDrawListener = listener
    decor.viewTreeObserver.addOnDrawListener(listener)
    decor.invalidate()
  }

  private fun detachWakeDrawObserver() {
    val listener = wakeDrawListener ?: return
    wakeDrawListener = null
    val decor = window.decorView
    decor.post {
      val vto = decor.viewTreeObserver
      if (vto.isAlive) {
        vto.removeOnDrawListener(listener)
      }
    }
  }

  private fun startWakeRescueWatchdogIfNeeded() {
    if (!awaitingWakeOpaqueFrame || wakeOpaqueFrameCommitted) return
    attachWakeDrawObserver()
    if (wakeResumedAtElapsedMs == 0L) {
      wakeResumedAtElapsedMs = SystemClock.elapsedRealtime()
    }
    wakeRescueJob?.cancel()
    wakeRescueJob = lifecycleScope.launch {
      while (true) {
        val elapsed = SystemClock.elapsedRealtime() - wakeResumedAtElapsedMs
        val decision = decideWakeRescue(
          WakeRescueInput(
            awaitingOpaqueFrame = awaitingWakeOpaqueFrame,
            isResumed = isActivityResumed,
            hasDrawnOpaqueFrame = wakeOpaqueFrameCommitted,
            elapsedSinceResumeMs = elapsed,
          ),
        )
        when (decision) {
          WakeRescueDecision.NONE -> return@launch
          WakeRescueDecision.WAIT -> delay((WAKE_RESCUE_TIMEOUT_MS - elapsed).coerceAtLeast(16L))
          WakeRescueDecision.RESCUE -> {
            executeWakeRescue()
            return@launch
          }
        }
      }
    }
  }

  private fun cancelWakeRescueWatchdog() {
    wakeRescueJob?.cancel()
    wakeRescueJob = null
  }

  private fun executeWakeRescue() {
    Log.w(WAKE_LOG_TAG, "FrameWake rescue: no opaque frame within ${WAKE_RESCUE_TIMEOUT_MS}ms; moving task to back")
    awaitingWakeOpaqueFrame = false
    wakeOpaqueFrameCommitted = false
    wakeResumedAtElapsedMs = 0L
    detachWakeDrawObserver()
    graph.wakeController.onWakeRescueTriggered()
    onboardingHostState?.let { finishIntroState(it) }
    moveTaskToBack(true)
  }

  private fun isDebugForceIntroIntent(intent: Intent?): Boolean {
    return BuildConfig.DEBUG && intent?.getBooleanExtra(EXTRA_DEBUG_FORCE_INTRO, false) == true
  }

  private fun consumeWakeIntroExtra(intent: Intent?): Boolean {
    if (intent?.getBooleanExtra(EXTRA_WAKE_INTRO, false) != true) return false
    intent.removeExtra(EXTRA_WAKE_INTRO)
    return true
  }

  private fun consumeSelfWakeIntroExtra(intent: Intent?): Boolean {
    if (intent?.getBooleanExtra(EXTRA_SELF_WAKE_INTRO, false) != true) return false
    intent.removeExtra(EXTRA_SELF_WAKE_INTRO)
    return true
  }

  private fun applyWaitingCornersWindowBackground() {
    val hudHeightDesignPx = resolveWaitingCornersSlateHeightDesignPx(this)
    window.setBackgroundDrawable(
      WaitingCornersDrawable(
        hudHeightDesignPx = hudHeightDesignPx,
        density = resources.displayMetrics.density,
        onOpaqueDraw = {
          if (awaitingWakeOpaqueFrame) {
            wakeOpaqueLayerDrawn = true
          }
        },
      ),
    )
    waitingCornersActive = true
    window.decorView.invalidate()
  }

  private fun resetWindowBackgroundToBlack() {
    if (waitingCornersActive || window.decorView.background !is ColorDrawable) {
      waitingCornersActive = false
      window.setBackgroundDrawable(ColorDrawable(AndroidColor.BLACK))
    }
  }

  private fun applyFullscreenTvWindow() {
    WindowCompat.setDecorFitsSystemWindows(window, false)
    val controller = WindowCompat.getInsetsController(window, window.decorView)
    controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    controller.hide(WindowInsetsCompat.Type.systemBars())
  }

  companion object {
    internal const val EXTRA_WAKE_INTRO = "wakeIntro"
    internal const val EXTRA_SELF_WAKE_INTRO = "selfWakeIntro"
    private const val EXTRA_DEBUG_FORCE_INTRO = "debugForceIntro"
    private const val WAKE_LOG_TAG = "FrameWake"
  }
}
