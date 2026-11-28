package app.frame.launcher

import android.app.Application
import app.frame.launcher.domain.rules.CacheBudgetRules

/**
 * Process-wide application entry point that keeps the screen on/off broadcast receiver registered
 * for the entire lifetime of Frame's process (§10.5) and forwards system memory trim callbacks
 * to [FrameAppGraph] (§11.6).
 */
class FrameApplication : Application() {
  override fun onCreate() {
    super.onCreate()
    FrameAppGraph.get(this).wakeController.register()
  }

  override fun onTrimMemory(level: Int) {
    super.onTrimMemory(level)
    FrameAppGraph.getIfInitialized()?.trimMemory(level)
  }

  @Deprecated("Deprecated in Java")
  override fun onLowMemory() {
    super.onLowMemory()
    FrameAppGraph.getIfInitialized()?.trimMemory(CacheBudgetRules.TRIM_BACKGROUND)
  }
}
