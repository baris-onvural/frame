package app.frame.launcher.wake

import android.Manifest
import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.os.Looper
import android.os.Process
import android.provider.Settings
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import androidx.core.content.ContextCompat
import app.frame.launcher.MainActivity
import app.frame.launcher.data.FramePreferences
import app.frame.launcher.domain.rules.USAGE_EVENT_ACTIVITY_RESUMED
import app.frame.launcher.domain.rules.UsageEventSnapshot
import app.frame.launcher.domain.rules.WAKE_CHECK_DELAY_MS
import app.frame.launcher.domain.rules.WAKE_COVER_REASON_TIMEOUT
import app.frame.launcher.domain.rules.WAKE_COVER_TIMEOUT_MS
import app.frame.launcher.domain.rules.WakeCoverAction
import app.frame.launcher.domain.rules.WakeCoverAtScreenOffInput
import app.frame.launcher.domain.rules.WakeCoverEvent
import app.frame.launcher.domain.rules.WakeCoverPhase
import app.frame.launcher.domain.rules.WakeCoverShowInput
import app.frame.launcher.domain.rules.WakeDecision
import app.frame.launcher.domain.rules.WakeDecisionInput
import app.frame.launcher.domain.rules.decideWakeAction
import app.frame.launcher.domain.rules.reduceWakeCover
import app.frame.launcher.domain.rules.selectLatestForegroundPackage
import app.frame.launcher.domain.rules.shouldSkipWakeCheckForFrameInFront
import app.frame.launcher.domain.rules.shouldStartSelfWakeIntroOnResume
import app.frame.launcher.ui.onboarding.WaitingCornersDrawable
import app.frame.launcher.ui.onboarding.resolveWaitingCornersSlateHeightDesignPx
import app.frame.launcher.ui.screensaver.FrameDreamService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * §10.5 TV switch-on = launch, with the cast exception.
 *
 * Registered on the `Application` context so `ACTION_SCREEN_OFF` / `ACTION_SCREEN_ON` stay
 * active across the entire process lifetime even when another app is in front and `MainActivity`
 * is stopped or destroyed.
 */
class FrameWakeController(
  private val appContext: Context,
  private val onScreenOnCallback: () -> Unit = {},
  private val onWakeTraceStart: () -> Unit = {},
  private val onWakeTraceStop: (String) -> Unit = {},
  private val onWakeTraceCancel: () -> Unit = {},
) {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

  private var registered = false
  private var isFrameResumed = false
  private var frameInFront = false
  private var prevForegroundPackage: String? = null
  private var wasFrameInFrontAtScreenOff = false
  private var pendingSelfWakeIntro = false
  private var selfWakeHandled = false
  private var prevPackageJob: Job? = null
  private var wakeJob: Job? = null
  private var coverTimeoutJob: Job? = null
  private var screenOffListener: ((Boolean) -> Unit)? = null
  private var pendingWakeIntroRelaunch = false
  private var coverPhase = WakeCoverPhase.IDLE
  private var coverView: View? = null
  private var coverWindowManager: WindowManager? = null

  private val screenReceiver = object : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
      when (intent?.action) {
        Intent.ACTION_SCREEN_OFF -> onScreenOff()
        Intent.ACTION_SCREEN_ON -> onScreenOn()
      }
    }
  }

  fun register() {
    if (registered) return
    registered = true
    val filter = IntentFilter().apply {
      addAction(Intent.ACTION_SCREEN_OFF)
      addAction(Intent.ACTION_SCREEN_ON)
    }
    ContextCompat.registerReceiver(
      appContext,
      screenReceiver,
      filter,
      ContextCompat.RECEIVER_NOT_EXPORTED,
    )
  }

  fun setScreenOffListener(listener: ((Boolean) -> Unit)?) {
    screenOffListener = listener
  }

  fun clearScreenOffListener(expected: (Boolean) -> Unit) {
    if (screenOffListener === expected) {
      screenOffListener = null
    }
  }

  fun onFrameResumed() {
    isFrameResumed = true
    frameInFront = true
  }

  fun onFramePaused(isInteractive: Boolean) {
    isFrameResumed = false
    if (isInteractive) {
      frameInFront = false
      wasFrameInFrontAtScreenOff = false
      pendingSelfWakeIntro = false
      selfWakeHandled = false
    }
  }

  /**
   * Consumes a pending wake intro on `MainActivity.onResume()` when Frame itself was in front at
   * screen-off, so the first resumed frame draws the intro waiting state instead of the old stage.
   */
  fun consumePendingSelfWakeIntro(onboarded: Boolean): Boolean {
    if (!shouldStartSelfWakeIntroOnResume(pendingSelfWakeIntro, onboarded)) return false
    pendingSelfWakeIntro = false
    wasFrameInFrontAtScreenOff = false
    selfWakeHandled = true
    prevPackageJob?.cancel()
    prevPackageJob = null
    prevForegroundPackage = null
    return true
  }

  /** Marks an in-progress wake relaunch so `onCreate` after `recreate()` runs the wake intro. */
  fun markPendingWakeIntroRelaunch() {
    pendingWakeIntroRelaunch = true
  }

  /** Consumes the pending wake relaunch flag once during `MainActivity.onCreate`. */
  fun consumePendingWakeIntroRelaunch(): Boolean {
    if (!pendingWakeIntroRelaunch) return false
    pendingWakeIntroRelaunch = false
    return true
  }

  /** Called by `MainActivity` once its wake intro window has drawn and committed an opaque frame. */
  fun onWakeIntroFrameCommitted() {
    onWakeTraceStop("committed")
    if (Looper.myLooper() == Looper.getMainLooper()) {
      handleCoverEvent(WakeCoverEvent.IntroFrameCommitted)
    } else {
      scope.launch { handleCoverEvent(WakeCoverEvent.IntroFrameCommitted) }
    }
  }

  /** Called by `MainActivity` if the 3 s wake self-rescue fires before an opaque frame committed. */
  fun onWakeRescueTriggered() {
    onWakeTraceCancel()
    if (Looper.myLooper() == Looper.getMainLooper()) {
      handleCoverEvent(WakeCoverEvent.RescueTriggered)
    } else {
      scope.launch { handleCoverEvent(WakeCoverEvent.RescueTriggered) }
    }
  }

  private fun onScreenOff() {
    onWakeTraceCancel()
    pendingWakeIntroRelaunch = false
    wakeJob?.cancel()
    wakeJob = null
    prevPackageJob?.cancel()
    prevPackageJob = null

    val frameWasFront = (frameInFront || isFrameResumed) && !FrameDreamService.isDreaming
    wasFrameInFrontAtScreenOff = frameWasFront
    pendingSelfWakeIntro = frameWasFront
    selfWakeHandled = false
    val hasAccess = hasUsageStatsAccess(appContext)
    val canDrawOverlays = Settings.canDrawOverlays(appContext)

    handleCoverEvent(
      WakeCoverEvent.ScreenOffCover(
        WakeCoverAtScreenOffInput(
          canDrawOverlays = canDrawOverlays,
          hasUsageAccess = hasAccess,
          isFrameInFront = frameWasFront,
        ),
      ),
      // §10.5: no timer while the screen is off; ScreenOn re-shows the cover and starts WAKE_COVER_TIMEOUT_MS.
      timeoutMs = null,
    )

    screenOffListener?.invoke(frameWasFront)

    prevForegroundPackage = if (frameWasFront) appContext.packageName else null
    if (hasAccess) {
      val captureMs = System.currentTimeMillis()
      prevPackageJob = scope.launch {
        val found = withContext(Dispatchers.IO) {
          queryForegroundPackage(appContext, captureMs)
        }
        prevForegroundPackage = found ?: if (frameWasFront) appContext.packageName else null
      }
    }
  }

  private fun onScreenOn() {
    onScreenOnCallback()
    onWakeTraceStart()
    wakeJob?.cancel()
    if (selfWakeHandled) {
      selfWakeHandled = false
      handleCoverEvent(WakeCoverEvent.ScreenOff)
      return
    }
    val canDrawOverlays = Settings.canDrawOverlays(appContext)
    val hasAccessAtScreenOn = hasUsageStatsAccess(appContext)
    val wasFrameInFrontAtScreenOn =
      shouldSkipWakeCheckForFrameInFront(wasFrameInFrontAtScreenOff, frameInFront, isFrameResumed)
    pendingSelfWakeIntro = false
    handleCoverEvent(
      WakeCoverEvent.ScreenOn(
        WakeCoverShowInput(
          canDrawOverlays = canDrawOverlays,
          hasUsageAccess = hasAccessAtScreenOn,
          wasFrameInFront = wasFrameInFrontAtScreenOn,
        ),
      ),
    )

    wakeJob = scope.launch {
      if (!wasFrameInFrontAtScreenOn) {
        delay(WAKE_CHECK_DELAY_MS)
        prevPackageJob?.join()
      } else {
        prevPackageJob?.cancel()
        prevPackageJob = null
      }
      val decision = if (wasFrameInFrontAtScreenOn) {
        Log.i(WAKE_LOG_TAG, "screenOn frameInFront decision=PLAY_INTRO")
        WakeDecision.PLAY_INTRO
      } else {
        val hasAccess = hasUsageStatsAccess(appContext)
        val nowPkg = if (hasAccess) {
          val nowMs = System.currentTimeMillis()
          withContext(Dispatchers.IO) {
            queryForegroundPackage(appContext, nowMs)
          } ?: if (isFrameResumed) appContext.packageName else null
        } else {
          null
        }
        val prevPkg = prevForegroundPackage
        val stillFrameInFront = (wasFrameInFrontAtScreenOff && frameInFront) || isFrameResumed
        val resolved = decideWakeAction(
          WakeDecisionInput(
            framePackage = appContext.packageName,
            hasUsageAccess = hasAccess,
            prevForegroundPackage = prevPkg,
            nowForegroundPackage = nowPkg,
            wasFrameInFront = stillFrameInFront,
          ),
        )
        Log.i(
          WAKE_LOG_TAG,
          "screenOn prev=${prevPkg ?: "none"} now=${nowPkg ?: "none"} decision=$resolved",
        )
        resolved
      }
      prevForegroundPackage = null
      wasFrameInFrontAtScreenOff = false

      var launchDispatched = false
      if (decision == WakeDecision.PLAY_INTRO) {
        val onboarded = withContext(Dispatchers.IO) {
          FramePreferences.readOrPrimeIntroLaunchMirror(appContext).onboarded
        }
        if (onboarded) {
          val launchIntent = Intent(appContext, MainActivity::class.java).apply {
            action = Intent.ACTION_MAIN
            addCategory(Intent.CATEGORY_HOME)
            addFlags(
              Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_SINGLE_TOP or
                Intent.FLAG_ACTIVITY_CLEAR_TOP,
            )
            putExtra(MainActivity.EXTRA_WAKE_INTRO, true)
            if (wasFrameInFrontAtScreenOn) {
              putExtra(MainActivity.EXTRA_SELF_WAKE_INTRO, true)
            }
          }
          launchDispatched = runCatching { appContext.startActivity(launchIntent) }
            .onFailure { Log.w(WAKE_LOG_TAG, "Failed to bring Frame to front on wake", it) }
            .isSuccess
        }
      }
      handleCoverEvent(
        WakeCoverEvent.DecisionResolved(
          decision = decision,
          launchDispatched = launchDispatched,
        ),
      )
    }
  }

  private fun handleCoverEvent(
    event: WakeCoverEvent,
    timeoutMs: Long? = WAKE_COVER_TIMEOUT_MS,
  ) {
    val transition = reduceWakeCover(coverPhase, event)
    when (transition.action) {
      WakeCoverAction.NONE -> {
        coverPhase = transition.nextPhase
      }
      WakeCoverAction.SHOW -> {
        if (showCoverOverlay(transition.reason ?: "screen_on")) {
          coverPhase = transition.nextPhase
          if (timeoutMs != null) startCoverTimeout(timeoutMs) else cancelCoverTimeout()
        } else {
          coverPhase = WakeCoverPhase.IDLE
          cancelCoverTimeout()
        }
      }
      WakeCoverAction.AWAIT_INTRO_FRAME -> {
        coverPhase = transition.nextPhase
      }
      WakeCoverAction.REMOVE -> {
        coverPhase = transition.nextPhase
        cancelCoverTimeout()
        if (transition.reason == WAKE_COVER_REASON_TIMEOUT) {
          Log.w(WAKE_LOG_TAG, "FrameWake cover timeout")
        }
        removeCoverOverlay(transition.reason ?: "unknown")
      }
    }
  }

  private fun startCoverTimeout(timeoutMs: Long) {
    coverTimeoutJob?.cancel()
    coverTimeoutJob = scope.launch {
      delay(timeoutMs)
      handleCoverEvent(WakeCoverEvent.Timeout)
    }
  }

  private fun cancelCoverTimeout() {
    coverTimeoutJob?.cancel()
    coverTimeoutJob = null
  }

  private fun createOverlayContext(): Context {
    val dm = appContext.getSystemService(DisplayManager::class.java)
    val defaultDisplay = dm?.getDisplay(Display.DEFAULT_DISPLAY) ?: return appContext
    return runCatching {
      appContext
        .createDisplayContext(defaultDisplay)
        .createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
    }.getOrDefault(appContext)
  }

  private fun showCoverOverlay(reason: String): Boolean {
    if (coverView != null) return true
    val overlayContext = createOverlayContext()
    val wm = overlayContext.getSystemService(WindowManager::class.java)
      ?: appContext.getSystemService(WindowManager::class.java)
      ?: return false
    val view = View(overlayContext).apply {
      background = WaitingCornersDrawable(
        hudHeightDesignPx = resolveWaitingCornersSlateHeightDesignPx(appContext),
        density = overlayContext.resources.displayMetrics.density,
      )
    }
    val params = WindowManager.LayoutParams(
      WindowManager.LayoutParams.MATCH_PARENT,
      WindowManager.LayoutParams.MATCH_PARENT,
      WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
      WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
        WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
      PixelFormat.OPAQUE,
    ).apply {
      gravity = Gravity.TOP or Gravity.START
      fitInsetsTypes = 0
      layoutInDisplayCutoutMode =
        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
      windowAnimations = 0
      title = "FrameWakeCover"
    }
    return runCatching {
      wm.addView(view, params)
      coverView = view
      coverWindowManager = wm
      Log.i(WAKE_LOG_TAG, "FrameWake cover shown reason=$reason")
      true
    }.getOrElse {
      Log.w(WAKE_LOG_TAG, "Failed to show wake cover", it)
      coverView = null
      coverWindowManager = null
      false
    }
  }

  private fun removeCoverOverlay(reason: String) {
    val view = coverView ?: return
    val wm = coverWindowManager
    coverView = null
    coverWindowManager = null
    runCatching {
      wm?.removeViewImmediate(view)
    }.onFailure {
      Log.w(WAKE_LOG_TAG, "Failed to remove wake cover", it)
    }
    Log.i(WAKE_LOG_TAG, "FrameWake cover removed reason=$reason")
  }

  companion object {
    private const val WAKE_LOG_TAG = "FrameWake"
    private const val SHORT_LOOKBACK_MS = 24L * 60L * 60L * 1000L
    private const val WIDE_LOOKBACK_MS = 7L * 24L * 60L * 60L * 1000L

    fun hasUsageStatsAccess(context: Context): Boolean {
      val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager ?: return false
      @Suppress("DEPRECATION")
      val mode = appOps.unsafeCheckOpNoThrow(
        AppOpsManager.OPSTR_GET_USAGE_STATS,
        Process.myUid(),
        context.packageName,
      )
      return when (mode) {
        AppOpsManager.MODE_ALLOWED -> true
        AppOpsManager.MODE_DEFAULT ->
          context.checkCallingOrSelfPermission(Manifest.permission.PACKAGE_USAGE_STATS) ==
            PackageManager.PERMISSION_GRANTED
        else -> false
      }
    }

    private fun queryForegroundPackage(context: Context, endMs: Long): String? {
      val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager ?: return null
      return queryWindow(usm, (endMs - SHORT_LOOKBACK_MS).coerceAtLeast(0L), endMs)
        ?: queryWindow(usm, (endMs - WIDE_LOOKBACK_MS).coerceAtLeast(0L), endMs)
    }

    private fun queryWindow(usm: UsageStatsManager, beginMs: Long, endMs: Long): String? {
      val events = runCatching { usm.queryEvents(beginMs, endMs) }.getOrNull() ?: return null
      val event = UsageEvents.Event()
      val snapshots = ArrayList<UsageEventSnapshot>()
      while (events.hasNextEvent()) {
        if (!events.getNextEvent(event)) break
        if (event.eventType == UsageEvents.Event.ACTIVITY_RESUMED && !event.packageName.isNullOrBlank()) {
          snapshots.add(
            UsageEventSnapshot(
              eventType = USAGE_EVENT_ACTIVITY_RESUMED,
              packageName = event.packageName,
              timeStampMs = event.timeStamp,
            ),
          )
        }
      }
      return selectLatestForegroundPackage(snapshots)
    }
  }
}
