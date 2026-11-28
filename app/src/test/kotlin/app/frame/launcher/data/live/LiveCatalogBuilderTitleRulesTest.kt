package app.frame.launcher.data.live

import app.frame.launcher.data.tmdb.TmdbDetailResponse
import app.frame.launcher.data.tmdb.TmdbImageAsset
import app.frame.launcher.data.tmdb.TmdbImagesDto
import app.frame.launcher.data.tmdb.TmdbTranslationData
import app.frame.launcher.data.tmdb.TmdbTranslationEntry
import app.frame.launcher.data.tmdb.TmdbTranslationsSection
import app.frame.launcher.domain.rules.displayOriginalTitle
import app.frame.launcher.domain.rules.isLatinScriptTitle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveCatalogBuilderTitleRulesTest {

  @Test
  fun translationsPreferUsEnglishOverOtherEnEntries() {
    val detail = TmdbDetailResponse(
      id = 100,
      originalLanguage = "ja",
      originalName = "進撃の巨人",
      translations = TmdbTranslationsSection(
        translations = listOf(
          TmdbTranslationEntry(iso6391 = "en", iso31661 = "GB", data = TmdbTranslationData(name = "Attack on Titan UK")),
          TmdbTranslationEntry(iso6391 = "en", iso31661 = "US", data = TmdbTranslationData(name = "Attack on Titan")),
        ),
      ),
    )

    val enTitle = LiveCatalogBuilder.resolveEnglishTitle(detail, detail.originalName, "tr-TR")
    assertEquals("Attack on Titan", enTitle)
    val hudTitle = displayOriginalTitle(detail.originalName, enTitle, "Titana Saldırı")
    assertEquals("Attack on Titan", hudTitle)
    assertTrue(isLatinScriptTitle(hudTitle))
  }

  @Test
  fun koJaZhWithoutEnTranslationUsesCachedEnUsFallbackAndNeverShowsNonLatinHud() {
    val cases = listOf(
      Triple("ko", "닥터X: 하얀 마피아의 시대", "Doctor X: Mafia in White"),
      Triple("ja", "千と千尋の神隠し", "Spirited Away"),
      Triple("zh", "卧虎藏龙", "Crouching Tiger, Hidden Dragon"),
    )

    for ((lang, orig, enUs) in cases) {
      val detail = TmdbDetailResponse(
        id = 293610,
        name = orig,
        originalName = orig,
        originalLanguage = lang,
        translations = TmdbTranslationsSection(translations = emptyList()),
        resolvedEnglishTitle = enUs,
      )

      val enTitle = LiveCatalogBuilder.resolveEnglishTitle(detail, orig, "tr-TR")
      assertEquals("englishTitle should be populated for $lang", enUs, enTitle)

      val hudTitle = displayOriginalTitle(orig, enTitle, "TV Language Title")
      assertEquals(enUs, hudTitle)
      assertTrue("HUD title must be Latin for $lang: $hudTitle", isLatinScriptTitle(hudTitle))
      assertFalse(isLatinScriptTitle(orig))
    }
  }

  @Test
  fun latinOriginalTitleIsPreservedAndMissingEnglishFallsBackToTvLanguage() {
    val frenchHud = displayOriginalTitle("Intouchables", "The Intouchables", "Can Dostum")
    assertEquals("Intouchables", frenchHud)

    val noEnFallback = displayOriginalTitle("닥터X: 하얀 마피아의 시대", null, "Doktor X")
    assertEquals("Doktor X", noEnFallback)
    assertTrue(isLatinScriptTitle(noEnFallback))
  }

  @Test
  fun logoSelectionSkipsNonLatinLogosWhenTvLanguageIsLatin() {
    val onlyKoreanLogo = TmdbDetailResponse(
      id = 293610,
      originalLanguage = "ko",
      images = TmdbImagesDto(
        logos = listOf(
          TmdbImageAsset(filePath = "/ko_logo.png", iso6391 = "ko", aspectRatio = 2.5, width = 800),
          TmdbImageAsset(filePath = "/ja_logo.png", iso6391 = "ja", aspectRatio = 2.5, width = 800),
        ),
      ),
    )
    assertTrue(LiveCatalogBuilder.pickLogoCandidates(onlyKoreanLogo, "tr-TR").isEmpty())

    val mixedLogos = TmdbDetailResponse(
      id = 293611,
      originalLanguage = "ko",
      images = TmdbImagesDto(
        logos = listOf(
          TmdbImageAsset(filePath = "/ko_logo.png", iso6391 = "ko", aspectRatio = 2.5, width = 1200, voteAverage = 9.0),
          TmdbImageAsset(filePath = "/untagged.png", iso6391 = null, aspectRatio = 2.5, width = 600),
          TmdbImageAsset(filePath = "/en_logo.png", iso6391 = "en", aspectRatio = 2.5, width = 700),
          TmdbImageAsset(filePath = "/tr_logo.png", iso6391 = "tr", aspectRatio = 2.5, width = 500),
        ),
      ),
    )
    assertEquals(
      listOf("/tr_logo.png", "/en_logo.png", "/untagged.png"),
      LiveCatalogBuilder.pickLogoCandidates(mixedLogos, "tr-TR"),
    )
  }
}
