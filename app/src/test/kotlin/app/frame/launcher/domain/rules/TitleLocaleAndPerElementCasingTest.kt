package app.frame.launcher.domain.rules

import java.util.Locale
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

class TitleLocaleAndPerElementCasingTest {

  private lateinit var originalDefaultLocale: Locale

  @Before
  fun setUp() {
    originalDefaultLocale = Locale.getDefault()
  }

  @After
  fun tearDown() {
    Locale.setDefault(originalDefaultLocale)
  }

  @Test
  fun englishInterfaceOnTurkishTvNeverProducesDottedTurkishI() {
    Locale.setDefault(Locale.forLanguageTag("tr-TR"))

    assertEquals("SCIENCE FICTION", uppercaseUiText("Science Fiction", "en"))
    assertEquals("CONTINUE WATCHING", uppercaseUiText("Continue watching", "en"))
    assertEquals("INSTALL", uppercaseUiText("install", "en"))

    assertEquals("BİLİM KURGU", uppercaseUiText("Bilim Kurgu", "tr"))
    assertEquals("İZLEME LİSTENDE", uppercaseUiText("İzleme listende", "tr"))
  }

  @Test
  fun turkishInterfaceWithOriginalTitleUsesEachTitlesOwnLanguage() {
    Locale.setDefault(Locale.forLanguageTag("tr-TR"))

    assertEquals("KUOLLEET LEHDET", LocalizedText("Kuolleet lehdet", "fi").uppercase())
    assertEquals("IL POSTINO", LocalizedText("Il Postino", "it").uppercase())
    assertEquals("KIZIL GONCALAR", LocalizedText("Kızıl Goncalar", "tr").uppercase())
    assertEquals("İKİ YABANCI", LocalizedText("İki Yabancı", "tr").uppercase())

    val parasite = resolveOriginalTitle(
      originalTitle = "기생충",
      originalLanguage = "ko",
      englishTitle = "Parasite",
      fallbackTitle = "Parazit",
      fallbackLanguageTag = "tr",
    )
    assertEquals("Parasite", parasite.text)
    assertEquals("en", parasite.languageTag)
    assertEquals("PARASITE", parasite.uppercase())
  }

  @Test
  fun properNamesUseTurkishLetterRuleOtherwiseEnglish() {
    Locale.setDefault(Locale.forLanguageTag("tr-TR"))

    assertEquals("NUVIO", uppercaseSpecialName("Nuvio"))
    assertEquals("DISNEY+", uppercaseSpecialName("Disney+"))
    assertEquals("TRT İZLE", uppercaseSpecialName("TRT İzle"))
    assertEquals("ÇİFTLİK", uppercaseSpecialName("Çiftlik"))
  }

  @Test
  fun interfaceTextWithEmbeddedProperNameUppercasesPartsSeparately() {
    Locale.setDefault(Locale.forLanguageTag("tr-TR"))
    val sentinel = "\u0000__APP__\u0000"

    assertEquals(
      "IN NETFLIX",
      formatUppercaseWithProperName("in $sentinel", sentinel, "Netflix", "en"),
    )
    assertEquals(
      "NETFLIX İÇİNDE",
      formatUppercaseWithProperName("$sentinel içinde", sentinel, "Netflix", "tr"),
    )
    assertEquals(
      "TRT İZLE İÇİNDE",
      formatUppercaseWithProperName("$sentinel içinde", sentinel, "TRT İzle", "tr"),
    )
    assertEquals(
      "NETFLIX  ·  YENİ YÜKLENDİ",
      formatUppercaseWithProperName("$sentinel  ·  Yeni yüklendi", sentinel, "Netflix", "tr"),
    )
  }

  @Test
  fun missingExplicitTagFallsBackToEnglishMatchOrUiLanguage() {
    Locale.setDefault(Locale.forLanguageTag("tr-TR"))

    assertEquals(
      "INCEPTION",
      uppercaseMediaTitle(
        title = "Inception",
        titleLanguageTag = "",
        englishTitle = "Inception",
        fallbackUiLanguageTag = "tr",
      ),
    )

    assertEquals(
      "İNANILMAZ",
      uppercaseMediaTitle(
        title = "inanılmaz",
        titleLanguageTag = "",
        englishTitle = null,
        fallbackUiLanguageTag = "tr",
      ),
    )

    assertEquals(
      "INCREDIBLE",
      uppercaseMediaTitle(
        title = "incredible",
        titleLanguageTag = "",
        englishTitle = null,
        fallbackUiLanguageTag = "en",
      ),
    )
  }
}
