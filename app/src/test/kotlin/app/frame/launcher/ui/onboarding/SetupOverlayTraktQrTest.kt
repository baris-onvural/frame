package app.frame.launcher.ui.onboarding

import app.frame.launcher.data.trakt.TraktClient
import org.junit.Assert.assertEquals
import org.junit.Test

class SetupOverlayTraktQrTest {

  @Test
  fun appendsUserCodeToVerificationUrl() {
    assertEquals(
      "https://auth.trakt.tv/activate/KT5B8GPD",
      buildTraktActivateQrUrl("https://auth.trakt.tv/activate", "KT5B8GPD"),
    )
  }

  @Test
  fun trimsTrailingSlashesAndRemovesSpacesFromUserCode() {
    assertEquals(
      "https://auth.trakt.tv/activate/KT5B8GPD",
      buildTraktActivateQrUrl("https://auth.trakt.tv/activate/", " KT5B 8GPD "),
    )
  }

  @Test
  fun urlEncodesSpecialCharactersInUserCode() {
    assertEquals(
      "https://auth.trakt.tv/activate/AB%2FCD%3FE",
      buildTraktActivateQrUrl("https://auth.trakt.tv/activate", "AB/CD?E"),
    )
  }

  @Test
  fun returnsBaseUrlWhenUserCodeIsNullOrBlank() {
    assertEquals(
      "https://auth.trakt.tv/activate",
      buildTraktActivateQrUrl("https://auth.trakt.tv/activate/", null),
    )
    assertEquals(
      "https://auth.trakt.tv/activate",
      buildTraktActivateQrUrl("https://auth.trakt.tv/activate", "   "),
    )
  }

  @Test
  fun fallsBackToDefaultActivateUrlWhenVerificationUrlIsBlank() {
    assertEquals(
      "${TraktClient.ACTIVATE_URL_QR}/KT5B8GPD",
      buildTraktActivateQrUrl("   ", "KT5B8GPD"),
    )
  }
}
