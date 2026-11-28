package app.frame.launcher.ui.screensaver

import android.content.Context
import app.frame.launcher.BuildConfig
import app.frame.launcher.data.model.AppEntry
import app.frame.launcher.data.model.LiveCatalog
import app.frame.launcher.data.model.MediaItem
import app.frame.launcher.domain.rules.CinemaFrameTarget
import app.frame.launcher.domain.rules.CinemaSequenceRules
import app.frame.launcher.ui.theme.FrameMotion

/**
 * Pure selection rules for the system screensaver (§10.3 & §10.5):
 * - Reads Now's frames from the cached [LiveCatalog] only.
 * - Filters to cinema-eligible items (§10.3) whose backdrop image is cached on disk / in memory.
 */
object ScreensaverRules {

  fun selectCachedNowFrames(
    catalog: LiveCatalog,
    isImageCached: (String) -> Boolean,
  ): List<MediaItem> {
    if (catalog.homeItemIds.isEmpty() || catalog.items.isEmpty()) return emptyList()
    val itemsById = catalog.items.associateBy { it.id }
    return catalog.homeItemIds
      .mapNotNull { itemsById[it] }
      .filter { item ->
        CinemaSequenceRules.isCinemaFrameItem(item) && isImageCached(item.backdropPath)
      }
  }

  fun resolveVisibleApps(
    catalog: LiveCatalog,
    persistedVisibleAppIds: List<String>?,
  ): List<AppEntry> {
    if (persistedVisibleAppIds.isNullOrEmpty()) return catalog.apps
    val appsById = catalog.apps.associateBy { it.id }
    return persistedVisibleAppIds.mapNotNull { appsById[it] }.ifEmpty { catalog.apps }
  }

  fun resolveFrameTarget(
    nowItems: List<MediaItem>,
    index: Int,
    visibleApps: List<AppEntry>,
    appsById: Map<String, AppEntry>,
  ): CinemaFrameTarget? {
    if (nowItems.isEmpty()) return null
    return CinemaSequenceRules.resolveFrameTarget(
      inChannel = false,
      channelApp = null,
      homeItems = nowItems,
      channelItems = emptyList(),
      homeIndex = index.coerceIn(0, nowItems.lastIndex),
      channelIndex = 0,
      visibleApps = visibleApps,
      appsById = appsById,
    )
  }

  /**
   * Debug-only override for [FrameMotion.SCREENSAVER_REST_AFTER_MS], set via `cmd=dreamrest --ei sec N`
   * and cleared with `--ei sec 0`. Release builds ignore it.
   */
  object DebugRestOverride {
    private const val PREFS_NAME = "frame_debug_dream_rest"
    private const val KEY_SEC = "rest_after_sec"

    fun setSeconds(context: Context, sec: Int): Long? {
      if (!BuildConfig.DEBUG) return null
      val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
      return if (sec > 0) {
        prefs.edit().putInt(KEY_SEC, sec).apply()
        sec * 1000L
      } else {
        prefs.edit().remove(KEY_SEC).apply()
        null
      }
    }

    fun getAfterMs(context: Context): Long? {
      if (!BuildConfig.DEBUG) return null
      val sec = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        .getInt(KEY_SEC, 0)
      return if (sec > 0) sec * 1000L else null
    }

    internal fun resolveAfterMs(
      overrideSec: Int?,
      defaultMs: Long = FrameMotion.SCREENSAVER_REST_AFTER_MS,
    ): Long =
      if (BuildConfig.DEBUG && overrideSec != null && overrideSec > 0) {
        overrideSec * 1000L
      } else {
        defaultMs
      }
  }
}
