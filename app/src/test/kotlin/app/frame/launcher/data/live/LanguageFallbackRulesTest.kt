package app.frame.launcher.data.live

import app.frame.launcher.data.ProviderMapRepository
import app.frame.launcher.data.SetupLanguageChoices
import app.frame.launcher.data.model.MediaItem
import app.frame.launcher.data.tmdb.TmdbClient
import app.frame.launcher.data.tmdb.TmdbDetailResponse
import app.frame.launcher.data.tmdb.TmdbDiscoverItem
import app.frame.launcher.data.tmdb.TmdbImageAsset
import app.frame.launcher.data.tmdb.TmdbImagesDto
import app.frame.launcher.data.tmdb.TmdbTranslationData
import app.frame.launcher.data.tmdb.TmdbTranslationEntry
import app.frame.launcher.data.tmdb.TmdbTranslationsSection
import app.frame.launcher.data.trakt.TraktClient
import app.frame.launcher.data.trakt.TraktMediaIdsDto
import app.frame.launcher.data.trakt.TraktMediaObjectDto
import app.frame.launcher.data.trakt.TraktWatchlistItemDto
import app.frame.launcher.domain.rules.LiveDataRules
import io.ktor.client.HttpClient
import java.nio.file.Files
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LanguageFallbackRulesTest {

  private fun fallenLeavesDetail(): TmdbDetailResponse = TmdbDetailResponse(
    id = 986280,
    title = "Sararmış Yapraklar",
    originalTitle = "Kuolleet lehdet",
    originalLanguage = "fi",
    overview = "Türkçe özet.",
    translations = TmdbTranslationsSection(
      translations = listOf(
        TmdbTranslationEntry(
          iso6391 = "en",
          iso31661 = "US",
          data = TmdbTranslationData(
            title = "Fallen Leaves",
            overview = "English overview.",
          ),
        ),
        TmdbTranslationEntry(
          iso6391 = "tr",
          iso31661 = "TR",
          data = TmdbTranslationData(
            title = "Sararmış Yapraklar",
            overview = "Türkçe özet.",
          ),
        ),
      ),
    ),
    images = TmdbImagesDto(
      logos = listOf(
        TmdbImageAsset(filePath = "/en_logo.png", iso6391 = "en", aspectRatio = 2.4, width = 800),
      ),
    ),
  )

  @Test
  fun titleResolutionRespectsOriginalGlobalLanguageAndEnglishFallbacks() {
    val fallenLeaves = fallenLeavesDetail()

    val orig = LiveCatalogBuilder.resolveLocalizedTitle(fallenLeaves, "original", "tr")
    assertEquals("Kuolleet lehdet", orig.text)
    assertEquals("fi", orig.languageTag)
    assertEquals("KUOLLEET LEHDET", orig.uppercase())

    val global = LiveCatalogBuilder.resolveLocalizedTitle(fallenLeaves, "global", "tr")
    assertEquals("Fallen Leaves", global.text)
    assertEquals("en", global.languageTag)

    val tr = LiveCatalogBuilder.resolveLocalizedTitle(fallenLeaves, "tr", "en")
    assertEquals("Sararmış Yapraklar", tr.text)
    assertEquals("tr", tr.languageTag)

    // Missing target translation falls back to English with languageTag "en"
    val missingDe = LiveCatalogBuilder.resolveLocalizedTitle(fallenLeaves, "de", "tr")
    assertEquals("Fallen Leaves", missingDe.text)
    assertEquals("en", missingDe.languageTag)

    // Non-Latin original with Title = original falls back to English with languageTag "en"
    val parasite = TmdbDetailResponse(
      id = 496243,
      originalTitle = "기생충",
      originalLanguage = "ko",
      translations = TmdbTranslationsSection(
        translations = listOf(
          TmdbTranslationEntry(iso6391 = "en", iso31661 = "US", data = TmdbTranslationData(title = "Parasite")),
          TmdbTranslationEntry(iso6391 = "tr", iso31661 = "TR", data = TmdbTranslationData(title = "Parazit")),
        ),
      ),
    )
    val parasiteOrig = LiveCatalogBuilder.resolveLocalizedTitle(parasite, "original", "tr")
    assertEquals("Parasite", parasiteOrig.text)
    assertEquals("en", parasiteOrig.languageTag)
    assertEquals("PARASITE", parasiteOrig.uppercase())
  }

  @Test
  fun summaryResolutionFallsBackToEnglishWithEnTag() {
    val detailNoTr = TmdbDetailResponse(
      id = 100,
      overview = "",
      translations = TmdbTranslationsSection(
        translations = listOf(
          TmdbTranslationEntry(
            iso6391 = "en",
            iso31661 = "US",
            data = TmdbTranslationData(overview = "English fallback summary."),
          ),
        ),
      ),
    )

    val res = LiveCatalogBuilder.resolveLocalizedSummary(detailNoTr, "tr", "tr")
    assertEquals("English fallback summary.", res.text)
    assertEquals("en", res.languageTag)
  }

  @Test
  fun logoCandidatesFollowOriginalGlobalAndTargetLanguageWithEnglishFallback() {
    val detail = TmdbDetailResponse(
      id = 200,
      originalLanguage = "fr",
      images = TmdbImagesDto(
        logos = listOf(
          TmdbImageAsset(filePath = "/ko_logo.png", iso6391 = "ko", aspectRatio = 2.0, width = 1000, voteAverage = 10.0),
          TmdbImageAsset(filePath = "/fr_logo.png", iso6391 = "fr", aspectRatio = 2.0, width = 700),
          TmdbImageAsset(filePath = "/en_logo.png", iso6391 = "en", aspectRatio = 2.0, width = 800),
          TmdbImageAsset(filePath = "/tr_logo.png", iso6391 = "tr", aspectRatio = 2.0, width = 600),
          TmdbImageAsset(filePath = "/null_logo.png", iso6391 = null, aspectRatio = 2.0, width = 500),
        ),
      ),
    )

    assertEquals(
      listOf("/fr_logo.png", "/en_logo.png", "/null_logo.png"),
      LiveCatalogBuilder.pickLogoCandidates(detail, logoLanguage = "original", uiLanguage = "tr"),
    )
    assertEquals(
      listOf("/en_logo.png", "/null_logo.png"),
      LiveCatalogBuilder.pickLogoCandidates(detail, logoLanguage = "global", uiLanguage = "tr"),
    )
    assertEquals(
      listOf("/tr_logo.png", "/en_logo.png", "/null_logo.png"),
      LiveCatalogBuilder.pickLogoCandidates(detail, logoLanguage = "tr", uiLanguage = "en"),
    )
  }

  @Test
  fun traktWatchlistMapsAndEntersAfterContinueWatching() {
    val mapped = TraktClient.mapWatchlistDtos(
      listOf(
        TraktWatchlistItemDto(
          type = "movie",
          movie = TraktMediaObjectDto(title = "Fallen Leaves", ids = TraktMediaIdsDto(tmdb = 986280)),
        ),
        TraktWatchlistItemDto(
          type = "show",
          show = TraktMediaObjectDto(title = "Severance", ids = TraktMediaIdsDto(tmdb = 95396)),
        ),
        TraktWatchlistItemDto(
          type = "movie",
          movie = TraktMediaObjectDto(title = "Missing TMDB", ids = TraktMediaIdsDto(tmdb = null)),
        ),
      ),
    )
    assertEquals(2, mapped.size)
    assertEquals("movie" to 986280, mapped[0].mediaType to mapped[0].tmdbId)
    assertEquals("tv" to 95396, mapped[1].mediaType to mapped[1].tmdbId)

    val items = listOf(
      MediaItem(id = "cw1", title = "CW", kind = "movie", year = "2024", genre = "Drama", dur = "100 min", backdropPath = "/1.jpg", line = "", logoPath = null, link = "", primaryAppId = "netflix", homeReason = LiveDataRules.REASON_WATCH_NEXT),
      MediaItem(id = "wl1", title = "WL1", kind = "movie", year = "2023", genre = "Drama", dur = "90 min", backdropPath = "/2.jpg", line = "", logoPath = null, link = "", primaryAppId = "mubi", homeReason = LiveDataRules.REASON_WATCHLIST),
      MediaItem(id = "wl2", title = "WL2", kind = "movie", year = "2023", genre = "Drama", dur = "90 min", backdropPath = "/3.jpg", line = "", logoPath = null, link = "", primaryAppId = "prime", homeReason = LiveDataRules.REASON_WATCHLIST),
      MediaItem(id = "new1", title = "New1", kind = "movie", year = "2025", genre = "Drama", dur = "95 min", backdropPath = "/4.jpg", line = "", logoPath = null, link = "", primaryAppId = "disney", homeReason = LiveDataRules.REASON_NEW),
      MediaItem(id = "pop1", title = "Pop1", kind = "movie", year = "2025", genre = "Drama", dur = "95 min", backdropPath = "/5.jpg", line = "", logoPath = null, link = "", primaryAppId = "max", homeReason = LiveDataRules.REASON_PICK),
    )
    val ordered = LiveCatalogBuilder.arrangeNowOrder(items)
    assertEquals(listOf("cw1", "wl1", "wl2"), ordered.take(3).map { it.id })
    assertTrue(LiveDataRules.normalizeReason("izleme listende") == LiveDataRules.REASON_WATCHLIST)
    assertTrue(LiveDataRules.normalizeReason("on your watchlist") == LiveDataRules.REASON_WATCHLIST)
  }

  @Test
  fun untranslatedFrenchOriginalWithTurkishTitleSettingUsesFrenchRulesWithoutDottedI() {
    val prevLocale = Locale.getDefault()
    Locale.setDefault(Locale.forLanguageTag("tr-TR"))
    try {
      // TMDB returns original French title in `title` when queried with language=tr-TR and no tr translation exists.
      val frenchNoEnNoTr = TmdbDetailResponse(
        id = 777001,
        title = "Il était une fois",
        originalTitle = "Il était une fois",
        originalLanguage = "fr",
        translations = TmdbTranslationsSection(
          translations = listOf(
            TmdbTranslationEntry(iso6391 = "fr", iso31661 = "FR", data = TmdbTranslationData(title = "Il était une fois")),
          ),
        ),
      )

      val resolvedNoEn = LiveCatalogBuilder.resolveLocalizedTitle(
        detail = frenchNoEnNoTr,
        titleLanguage = "tr",
        uiLanguage = "tr",
      )
      assertEquals("Il était une fois", resolvedNoEn.text)
      assertEquals("fr", resolvedNoEn.languageTag)
      val upperNoEn = resolvedNoEn.uppercase()
      assertEquals("IL ÉTAIT UNE FOIS", upperNoEn)
      assertFalse("French title must not contain Turkish dotted İ: $upperNoEn", upperNoEn.contains('\u0130'))

      // Same French original when UI=en and Title=tr (with no tr or en translation)
      val resolvedEnUi = LiveCatalogBuilder.resolveLocalizedTitle(
        detail = frenchNoEnNoTr,
        titleLanguage = "tr",
        uiLanguage = "en",
      )
      assertEquals("Il était une fois", resolvedEnUi.text)
      assertEquals("fr", resolvedEnUi.languageTag)
      assertEquals("IL ÉTAIT UNE FOIS", resolvedEnUi.uppercase())

      // When English translation exists (and no Turkish translation), falls back to English tagged "en"
      val frenchWithEn = frenchNoEnNoTr.copy(
        translations = TmdbTranslationsSection(
          translations = listOf(
            TmdbTranslationEntry(iso6391 = "en", iso31661 = "US", data = TmdbTranslationData(title = "Once Upon a Time")),
          ),
        ),
      )
      val resolvedWithEn = LiveCatalogBuilder.resolveLocalizedTitle(
        detail = frenchWithEn,
        titleLanguage = "tr",
        uiLanguage = "tr",
      )
      assertEquals("Once Upon a Time", resolvedWithEn.text)
      assertEquals("en", resolvedWithEn.languageTag)
      assertEquals("ONCE UPON A TIME", resolvedWithEn.uppercase())
    } finally {
      Locale.setDefault(prevLocale)
    }
  }

  @Test
  fun detailCacheIsKeyedByFullLanguageSignatureAcrossAllFourSettings() {
    val tmpDir = Files.createTempDirectory("frame-detail-cache-test").toFile()
    try {
      val store = CatalogHistoryStore(tmpDir)
      val nowMs = 1_000_000L
      val sigBase = "tr|original|original|tr"
      val detail = fallenLeavesDetail()
      store.saveDetailCache(
        entries = mapOf("movie:986280" to detail),
        nowMs = nowMs,
        languageTag = sigBase,
      )

      // Exact same 4-language signature hits cache
      assertTrue(store.loadDetailCache(nowMs, requiredLanguageTag = sigBase).containsKey("movie:986280"))

      // Changing any single language component misses cache
      assertFalse(store.loadDetailCache(nowMs, requiredLanguageTag = "en|original|original|tr").containsKey("movie:986280"))
      assertFalse(store.loadDetailCache(nowMs, requiredLanguageTag = "tr|tr|original|tr").containsKey("movie:986280"))
      assertFalse(store.loadDetailCache(nowMs, requiredLanguageTag = "tr|original|tr|tr").containsKey("movie:986280"))
      assertFalse(store.loadDetailCache(nowMs, requiredLanguageTag = "tr|original|original|global").containsKey("movie:986280"))

      // Saving a new signature preserves both signatures independently
      store.saveDetailCache(
        entries = mapOf("movie:986280" to detail.copy(title = "Fallen Leaves")),
        nowMs = nowMs + 1000L,
        languageTag = "tr|original|tr|tr",
      )
      assertEquals(
        "Sararmış Yapraklar",
        store.loadDetailCache(nowMs + 1000L, requiredLanguageTag = sigBase)["movie:986280"]?.title,
      )
      assertEquals(
        "Fallen Leaves",
        store.loadDetailCache(nowMs + 1000L, requiredLanguageTag = "tr|original|tr|tr")["movie:986280"]?.title,
      )
    } finally {
      tmpDir.deleteRecursively()
    }
  }

  @Test
  fun includeImageLanguageAlwaysSentForOriginalGlobalAndExplicitLogoLanguages() {
    val client = TmdbClient(HttpClient())
    assertEquals("fi,en,null", client.buildIncludeImageLanguage("original", "fi"))
    assertEquals("en,null", client.buildIncludeImageLanguage("original", null))
    assertEquals("en,null", client.buildIncludeImageLanguage("global", "fi"))
    assertEquals("tr,en,null", client.buildIncludeImageLanguage("tr-TR", "fi"))
  }

  @Test
  fun lightweightChannelItemTitleRespectsOriginalLatinRuleAndKeepsFallbackOtherwise() {
    val tmpDir = Files.createTempDirectory("frame-lightweight-title-test").toFile()
    try {
      val builder = LiveCatalogBuilder(
        providerMapRepository = ProviderMapRepository(emptyList()),
        tmdbClient = TmdbClient(HttpClient()),
        clearLogoManager = null,
        historyStore = CatalogHistoryStore(tmpDir),
      )

      fun materialize(spec: SelectedSpec, titleLanguage: String): MediaItem? = builder.materializeItem(
        spec = spec,
        detailCache = emptyMap(),
        cleanLogosByKey = emptyMap(),
        region = "TR",
        language = "tr-TR",
        choices = SetupLanguageChoices(
          uiLanguage = "en",
          titleLanguage = titleLanguage,
          logoLanguage = "global",
          summaryLanguage = "tr",
        ),
        installedPackages = emptySet(),
        dockOrder = listOf("netflix"),
        regionPriorities = emptyMap(),
        channelOwnerAppId = "netflix",
      )

      val brothersSpec = SelectedSpec(
        mediaType = "movie",
        tmdbId = 616446,
        tvRecord = null,
        preferredAppId = "netflix",
        homeReason = LiveDataRules.REASON_NEW,
        isLocalOrigin = false,
        fallbackTitle = "Kardeşten Öte",
        originalLanguage = "en",
        discoverItem = TmdbDiscoverItem(
          id = 616446,
          mediaType = "movie",
          title = "Kardeşten Öte",
          originalTitle = "Brothers",
          originalLanguage = "en",
        ),
      )
      val brothersOrig = materialize(brothersSpec, "original")!!
      assertEquals("Brothers", brothersOrig.title)
      assertEquals("en", brothersOrig.titleLanguageTag)

      val violaSpec = SelectedSpec(
        mediaType = "tv",
        tmdbId = 136988,
        tvRecord = null,
        preferredAppId = "netflix",
        homeReason = LiveDataRules.REASON_POPULAR,
        isLocalOrigin = false,
        fallbackTitle = "Menekşe Gibi Deniz",
        originalLanguage = "it",
        discoverItem = TmdbDiscoverItem(
          id = 136988,
          mediaType = "tv",
          name = "Menekşe Gibi Deniz",
          originalName = "Viola Come Il Mare",
          originalLanguage = "it",
        ),
      )
      val violaOrig = materialize(violaSpec, "original")!!
      assertEquals("Viola Come Il Mare", violaOrig.title)
      assertEquals("it", violaOrig.titleLanguageTag)

      val remarriedEmpressSpec = SelectedSpec(
        mediaType = "tv",
        tmdbId = 250001,
        tvRecord = null,
        preferredAppId = "netflix",
        homeReason = LiveDataRules.REASON_NEW,
        isLocalOrigin = false,
        fallbackTitle = "Yeniden Evlenen İmparatoriçe",
        originalLanguage = "ko",
        discoverItem = TmdbDiscoverItem(
          id = 250001,
          mediaType = "tv",
          name = "Yeniden Evlenen İmparatoriçe",
          originalName = "재혼 황후",
          originalLanguage = "ko",
        ),
      )
      val koreanOrig = materialize(remarriedEmpressSpec, "original")!!
      assertEquals("Yeniden Evlenen İmparatoriçe", koreanOrig.title)
      assertEquals("tr", koreanOrig.titleLanguageTag)

      val brothersTr = materialize(brothersSpec, "tr")!!
      assertEquals("Kardeşten Öte", brothersTr.title)
      assertEquals("tr", brothersTr.titleLanguageTag)

      val violaTr = materialize(violaSpec, "tr")!!
      assertEquals("Menekşe Gibi Deniz", violaTr.title)
      assertEquals("tr", violaTr.titleLanguageTag)
    } finally {
      tmpDir.deleteRecursively()
    }
  }
}
