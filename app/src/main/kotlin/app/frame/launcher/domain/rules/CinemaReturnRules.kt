package app.frame.launcher.domain.rules

/**
 * Pure navigation rules for preserving search state when cinema mode starts from idle
 * while search is open, and returning to search on Back (§10.3).
 */
object CinemaReturnRules {
  enum class CinemaExitTarget {
    HOME,
    RESTORE_SEARCH,
  }

  fun shouldPreserveSearchOnCinemaStart(
    closePanels: Boolean,
    searchOpen: Boolean,
  ): Boolean = closePanels && searchOpen

  fun resolveCinemaKeyExit(
    isBackKey: Boolean,
    hasSavedSearch: Boolean,
  ): CinemaExitTarget =
    if (isBackKey && hasSavedSearch) CinemaExitTarget.RESTORE_SEARCH else CinemaExitTarget.HOME

  fun shouldRestoreSearchOnHomeBack(hasSavedSearch: Boolean): Boolean = hasSavedSearch
}
