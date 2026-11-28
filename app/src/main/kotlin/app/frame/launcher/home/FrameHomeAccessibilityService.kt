package app.frame.launcher.home

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import app.frame.launcher.BuildConfig
import app.frame.launcher.MainActivity
import app.frame.launcher.domain.rules.HomeOverrideRules
import app.frame.launcher.ui.screensaver.FrameDreamService

/**
 * Optional ADB-less Home button override.
 *
 * When enabled in Android TV's Accessibility settings, redirects back to Frame whenever another
 * `CATEGORY_HOME` launcher package takes the foreground or when `KEYCODE_HOME` is delivered,
 * leaving screensaver (`FrameDreamService`), Google Assistant, and Cast untouched.
 */
class FrameHomeAccessibilityService : AccessibilityService() {

  @Volatile
  private var otherHomePackages: Set<String> = emptySet()

  @Volatile
  private var lastRedirectMs: Long = 0L

  override fun onServiceConnected() {
    super.onServiceConnected()
    refreshOtherHomePackages()
    if (BuildConfig.DEBUG) Log.i(TAG, "connected otherHomePackages=$otherHomePackages")
  }

  override fun onAccessibilityEvent(event: AccessibilityEvent?) {
    if (event == null || event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
    val pkg = event.packageName?.toString() ?: return
    if (otherHomePackages.isEmpty()) {
      refreshOtherHomePackages()
    }
    val now = SystemClock.elapsedRealtime()
    if (!HomeOverrideRules.shouldRedirectToFrame(
        eventPackage = pkg,
        otherHomePackages = otherHomePackages,
        ownPackage = packageName,
        isDreaming = FrameDreamService.isDreaming,
        nowMs = now,
        lastRedirectMs = lastRedirectMs,
      )
    ) {
      return
    }
    lastRedirectMs = now
    launchFrameHome("window:$pkg")
  }

  override fun onKeyEvent(event: KeyEvent?): Boolean {
    if (event == null) return false
    if (event.keyCode != KeyEvent.KEYCODE_HOME) return false
    if (FrameDreamService.isDreaming) return false
    if (event.action == KeyEvent.ACTION_UP) {
      val now = SystemClock.elapsedRealtime()
      if (lastRedirectMs == 0L || now - lastRedirectMs >= HomeOverrideRules.REDIRECT_DEBOUNCE_MS) {
        lastRedirectMs = now
        launchFrameHome("key:HOME")
      }
      return true
    }
    return event.action == KeyEvent.ACTION_DOWN
  }

  override fun onInterrupt() = Unit

  private fun refreshOtherHomePackages() {
    otherHomePackages = resolveOtherHomePackages(this)
  }

  private fun launchFrameHome(reason: String) {
    val intent = Intent(this, MainActivity::class.java).apply {
      action = Intent.ACTION_MAIN
      addCategory(Intent.CATEGORY_HOME)
      addFlags(
        Intent.FLAG_ACTIVITY_NEW_TASK or
          Intent.FLAG_ACTIVITY_SINGLE_TOP or
          Intent.FLAG_ACTIVITY_REORDER_TO_FRONT,
      )
    }
    runCatching {
      startActivity(intent)
      if (BuildConfig.DEBUG) Log.i(TAG, "redirected to Frame ($reason)")
    }.onFailure { err ->
      // Release keeps the failure but not the foreground package name.
      Log.w(TAG, if (BuildConfig.DEBUG) "failed to launch Frame ($reason): ${err.message}" else "failed to launch Frame")
    }
  }

  companion object {
    private const val TAG = "FrameHomeA11y"

    fun resolveOtherHomePackages(context: Context): Set<String> {
      val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
      val resolved = runCatching {
        context.packageManager.queryIntentActivities(homeIntent, PackageManager.MATCH_DEFAULT_ONLY)
      }.getOrNull().orEmpty()
      val ownPkg = context.packageName
      return resolved
        .mapNotNull { it.activityInfo?.packageName }
        .filter { it.isNotBlank() && it != ownPkg }
        .toSet()
    }

    fun isDefaultHomeLauncher(context: Context): Boolean {
      val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
      val resolved = runCatching {
        context.packageManager.resolveActivity(homeIntent, PackageManager.MATCH_DEFAULT_ONLY)
      }.getOrNull()
      return resolved?.activityInfo?.packageName == context.packageName
    }

    fun isEnabled(context: Context): Boolean {
      val setting = runCatching {
        Settings.Secure.getString(
          context.contentResolver,
          Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
        )
      }.getOrNull()
      return HomeOverrideRules.isAccessibilityServiceEnabled(
        enabledServicesSetting = setting,
        ownPackage = context.packageName,
        serviceClassName = FrameHomeAccessibilityService::class.java.name,
      )
    }

    fun isHomeOverrideActive(context: Context): Boolean =
      HomeOverrideRules.isHomeOverrideActive(
        isDefaultLauncher = isDefaultHomeLauncher(context),
        isAccessibilityEnabled = isEnabled(context),
      )
  }
}
