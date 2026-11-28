package app.frame.launcher.domain.rules

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class CountryNameRulesTest {

  @Test
  fun turkeyIsTurkiyeInEveryUiLanguage() {
    assertEquals("Türkiye", CountryNameRules.displayName("TR", Locale.ENGLISH))
    assertEquals("Türkiye", CountryNameRules.displayName("TR", Locale.forLanguageTag("tr")))
    assertEquals("Türkiye", CountryNameRules.displayName("TR", Locale.GERMAN))
    assertEquals("Türkiye", CountryNameRules.displayName(" tr ", Locale.FRENCH))
  }

  @Test
  fun otherCountriesUseTheDeviceNames() {
    assertEquals("Germany", CountryNameRules.displayName("DE", Locale.ENGLISH))
    assertEquals("Almanya", CountryNameRules.displayName("DE", Locale.forLanguageTag("tr")))
    assertNotEquals("Türkiye", CountryNameRules.displayName("JP", Locale.ENGLISH))
  }

  @Test
  fun anUnknownCodeFallsBackToTheCode() {
    assertEquals("ZZZZ", CountryNameRules.displayName("ZZZZ", Locale.ENGLISH))
  }
}
