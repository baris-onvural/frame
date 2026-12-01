package app.frame.launcher.domain.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CinemaReturnRulesTest {
  @Test
  fun idleCinemaPreservesSearchOnlyWhenClosingPanelsWithSearchOpen() {
    assertTrue(CinemaReturnRules.shouldPreserveSearchOnCinemaStart(closePanels = true, searchOpen = true))
    assertFalse(CinemaReturnRules.shouldPreserveSearchOnCinemaStart(closePanels = true, searchOpen = false))
    assertFalse(CinemaReturnRules.shouldPreserveSearchOnCinemaStart(closePanels = false, searchOpen = true))
  }

  @Test
  fun backInCinemaRestoresSearchOnlyWhenSearchWasSaved() {
    assertEquals(
      CinemaReturnRules.CinemaExitTarget.RESTORE_SEARCH,
      CinemaReturnRules.resolveCinemaKeyExit(isBackKey = true, hasSavedSearch = true),
    )
    assertEquals(
      CinemaReturnRules.CinemaExitTarget.HOME,
      CinemaReturnRules.resolveCinemaKeyExit(isBackKey = true, hasSavedSearch = false),
    )
  }

  @Test
  fun okOrOtherKeyInCinemaGoesToHomeEvenWhenSearchWasSaved() {
    assertEquals(
      CinemaReturnRules.CinemaExitTarget.HOME,
      CinemaReturnRules.resolveCinemaKeyExit(isBackKey = false, hasSavedSearch = true),
    )
    assertEquals(
      CinemaReturnRules.CinemaExitTarget.HOME,
      CinemaReturnRules.resolveCinemaKeyExit(isBackKey = false, hasSavedSearch = false),
    )
  }

  @Test
  fun backFromHomeRestoresSearchWhenSaved() {
    assertTrue(CinemaReturnRules.shouldRestoreSearchOnHomeBack(hasSavedSearch = true))
    assertFalse(CinemaReturnRules.shouldRestoreSearchOnHomeBack(hasSavedSearch = false))
  }
}
