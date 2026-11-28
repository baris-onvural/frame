package app.frame.launcher.domain.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateCheckRulesTest {

  @Test
  fun parseGitHubOwnerRepoAcceptsDisplayAndFullUrls() {
    assertEquals("owner" to "frame", UpdateCheckRules.parseGitHubOwnerRepo("github.com/owner/frame"))
    assertEquals("owner" to "frame", UpdateCheckRules.parseGitHubOwnerRepo("https://github.com/owner/frame/"))
    assertEquals("owner" to "frame", UpdateCheckRules.parseGitHubOwnerRepo("https://www.github.com/owner/frame.git"))
    assertNull(UpdateCheckRules.parseGitHubOwnerRepo(""))
    assertNull(UpdateCheckRules.parseGitHubOwnerRepo("   "))
    assertNull(UpdateCheckRules.parseGitHubOwnerRepo("gitlab.com/owner/frame"))
  }

  @Test
  fun latestReleaseApiUrlBuildsGitHubEndpoint() {
    assertEquals(
      "https://api.github.com/repos/baris/frame/releases/latest",
      UpdateCheckRules.latestReleaseApiUrl("github.com/baris/frame"),
    )
    assertNull(UpdateCheckRules.latestReleaseApiUrl(""))
  }

  @Test
  fun normalizeVersionStripsLeadingV() {
    assertEquals("1.1.0", UpdateCheckRules.normalizeVersion("v1.1.0"))
    assertEquals("1.0", UpdateCheckRules.normalizeVersion("V1.0"))
    assertEquals("1.2.3", UpdateCheckRules.normalizeVersion(" 1.2.3 "))
    assertNull(UpdateCheckRules.normalizeVersion(""))
    assertNull(UpdateCheckRules.normalizeVersion("v"))
    assertNull(UpdateCheckRules.normalizeVersion("latest"))
  }

  @Test
  fun isNewerVersionComparesSemanticVersionsAndIgnoresPrereleaseCandidates() {
    assertTrue(UpdateCheckRules.isNewerVersion("1.0.0", "1.0.1"))
    assertTrue(UpdateCheckRules.isNewerVersion("1.0", "1.1.0"))
    assertTrue(UpdateCheckRules.isNewerVersion("0.2.0-stage1", "1.0.0"))
    assertTrue(UpdateCheckRules.isNewerVersion("1.0.0-rc1", "1.0.0"))
    assertFalse(UpdateCheckRules.isNewerVersion("1.0.0", "1.0.0"))
    assertFalse(UpdateCheckRules.isNewerVersion("1.1.0", "1.0.9"))
    assertFalse(UpdateCheckRules.isNewerVersion("1.0.0", "1.1.0-beta1"))
  }

  @Test
  fun resolveAvailableUpdateReturnsCleanTagOnlyWhenNewer() {
    assertEquals("1.1.0", UpdateCheckRules.resolveAvailableUpdate("1.0.0", "v1.1.0"))
    assertNull(UpdateCheckRules.resolveAvailableUpdate("1.1.0", "v1.1.0"))
    assertNull(UpdateCheckRules.resolveAvailableUpdate("1.1.0", "v1.0.5"))
    assertNull(UpdateCheckRules.resolveAvailableUpdate("1.0.0", null))
  }

  @Test
  fun shouldRunDailyCheckEnforcesRepoAnd24hWindow() {
    val now = 200_000_000L
    assertFalse(UpdateCheckRules.shouldRunDailyCheck("", 0L, now))
    assertTrue(UpdateCheckRules.shouldRunDailyCheck("github.com/owner/frame", 0L, now))
    assertFalse(
      UpdateCheckRules.shouldRunDailyCheck(
        repoUrl = "github.com/owner/frame",
        lastCheckEpochMs = now - UpdateCheckRules.CHECK_INTERVAL_MS + 1L,
        nowEpochMs = now,
      ),
    )
    assertTrue(
      UpdateCheckRules.shouldRunDailyCheck(
        repoUrl = "github.com/owner/frame",
        lastCheckEpochMs = now - UpdateCheckRules.CHECK_INTERVAL_MS,
        nowEpochMs = now,
      ),
    )
  }

  @Test
  fun shouldShowQuietNoticeTriggersOncePerNewRelease() {
    assertTrue(
      UpdateCheckRules.shouldShowQuietNotice(
        currentVersion = "1.0.0",
        availableUpdateVersion = "1.1.0",
        lastNotifiedVersion = null,
      ),
    )
    assertFalse(
      UpdateCheckRules.shouldShowQuietNotice(
        currentVersion = "1.0.0",
        availableUpdateVersion = "1.1.0",
        lastNotifiedVersion = "1.1.0",
      ),
    )
    assertTrue(
      UpdateCheckRules.shouldShowQuietNotice(
        currentVersion = "1.0.0",
        availableUpdateVersion = "1.2.0",
        lastNotifiedVersion = "1.1.0",
      ),
    )
    assertFalse(
      UpdateCheckRules.shouldShowQuietNotice(
        currentVersion = "1.1.0",
        availableUpdateVersion = "1.1.0",
        lastNotifiedVersion = null,
      ),
    )
  }
}
