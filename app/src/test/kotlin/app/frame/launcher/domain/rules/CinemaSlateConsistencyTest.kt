package app.frame.launcher.domain.rules

import app.frame.launcher.R
import app.frame.launcher.data.model.AppEntry
import app.frame.launcher.data.model.MediaItem
import org.junit.Assert.assertEquals
import org.junit.Test

class CinemaSlateConsistencyTest {

  private fun enStrings(resId: Int): String = when (resId) {
    R.string.reel_now_title -> "Now"
    R.string.eyebrow_watched -> "Watched"
    R.string.eyebrow_live -> "Live now"
    R.string.eyebrow_continue -> "Continue watching"
    R.string.eyebrow_watchlist -> "On your watchlist"
    R.string.eyebrow_upcoming -> "Coming soon"
    R.string.eyebrow_new -> "New"
    R.string.eyebrow_new_season -> "New season"
    R.string.eyebrow_trending -> "Trending"
    R.string.eyebrow_local -> "Local"
    R.string.eyebrow_suggested -> "Suggested"
    R.string.eyebrow_pick -> "Pick"
    R.string.cinema_category_featured -> "Featured"
    R.string.cinema_category_popular -> "Popular"
    R.string.cinema_category_free -> "Free"
    R.string.kind_movie -> "Film"
    R.string.kind_series -> "Series"
    R.string.kind_live -> "Live"
    R.string.kind_live_stream -> "Live stream"
    R.string.kind_video -> "Video"
    R.string.kind_trailer -> "Trailer"
    else -> error("Unexpected resId: $resId")
  }

  private fun trStrings(resId: Int): String = when (resId) {
    R.string.reel_now_title -> "Şimdi"
    R.string.eyebrow_watched -> "İzlendi"
    R.string.eyebrow_live -> "Şu an canlı"
    R.string.eyebrow_continue -> "Kaldığın yerden"
    R.string.eyebrow_watchlist -> "İzleme listende"
    R.string.eyebrow_upcoming -> "Yakında"
    R.string.eyebrow_new -> "Yeni"
    R.string.eyebrow_new_season -> "Yeni sezon"
    R.string.eyebrow_trending -> "Trend"
    R.string.eyebrow_local -> "Yerli"
    R.string.eyebrow_suggested -> "Öneri"
    R.string.eyebrow_pick -> "Öneri"
    R.string.cinema_category_featured -> "Öne çıkan"
    R.string.cinema_category_popular -> "Popüler"
    R.string.cinema_category_free -> "Ücretsiz"
    R.string.kind_movie -> "Film"
    R.string.kind_series -> "Dizi"
    R.string.kind_live -> "Canlı"
    R.string.kind_live_stream -> "Canlı yayın"
    R.string.kind_video -> "Video"
    R.string.kind_trailer -> "Fragman"
    else -> error("Unexpected resId: $resId")
  }

  private fun buildHomeInfoFromItem(
    resolveString: (Int) -> String,
    item: MediaItem,
    providerNames: List<String>,
    uiLanguageTag: String,
    isWatched: Boolean = false,
  ): Map<String, String> {
    val statusLine = CinemaSlateRules.nowStatusText(resolveString, item, uiLanguageTag, isWatched)
    val title = uppercaseMediaTitle(
      title = item.title,
      titleLanguageTag = item.titleLanguageTag,
      englishTitle = item.englishTitle,
      fallbackUiLanguageTag = uiLanguageTag,
    )
    val year = uppercaseSpecialName(item.year)
    val kindLabel = CinemaSlateRules.kindLabelFor(resolveString, item.kind)
    val genres = CinemaSlateRules.sanitizedGenreParts(item, kindLabel)
    return mapOf(
      "status" to statusLine,
      "titleAndYear" to listOf(title, year).filter { it.isNotBlank() }.joinToString(" · "),
      "kindAndGenres" to (listOf(uppercaseUiText(kindLabel, uiLanguageTag)) + genres.map { uppercaseUiText(it, uiLanguageTag) }).joinToString(" · "),
      "provider" to CinemaSlateRules.formatProviders(providerNames),
    )
  }

  @Test
  fun cinemaSlateAndHomeInfoMatchEveryFieldInNowAndChannel() {
    val item = MediaItem(
      id = "tv_42",
      title = "İki Dünya",
      englishTitle = "Two Worlds",
      originalTitle = "İki Dünya",
      kind = LiveDataRules.KIND_SERIES,
      year = "2026",
      genre = "Dram · Bilim Kurgu · Aksiyon",
      dur = "3 seasons",
      backdropPath = "/bg.jpg",
      line = "Summary",
      logoPath = null,
      link = "",
      primaryAppId = "netflix",
      alsoAppIds = listOf("netflix", "disney"),
      homeReason = LiveDataRules.REASON_NEW_SEASON,
      titleLanguageTag = "tr",
      originalTitleLanguageTag = "tr",
    )
    val netflixApp = AppEntry(
      id = "netflix",
      name = "Netflix",
      role = LiveDataRules.ROLE_CHANNEL,
      packageName = "com.netflix.ninja",
      logoPath = null,
      installed = true,
      displayPriority = 1,
    )
    val disneyChannel = AppEntry(
      id = "disney",
      name = "Disney+",
      role = LiveDataRules.ROLE_CHANNEL,
      packageName = "com.disney.disneyplus",
      logoPath = null,
      itemIds = listOf("tv_42"),
      itemCategories = mapOf("tv_42" to LiveDataRules.REASON_NEW),
      installed = true,
      displayPriority = 2,
    )
    val dockApps = listOf(netflixApp, disneyChannel)
    val homeProviders = CinemaSlateRules.resolveVisibleProviders(
      item = item,
      primaryApp = CinemaSlateRules.resolvePrimaryApp(item, dockApps),
      candidateApps = dockApps,
    ).map { it.name }

    // 1. In Now (Turkish UI): every field matches the home info block, full provider list NETFLIX · DISNEY+
    val homeTr = buildHomeInfoFromItem(::trStrings, item, providerNames = homeProviders, uiLanguageTag = "tr")
    val slateNowTr = CinemaSlateRules.buildSlate(
      resolveString = ::trStrings,
      item = item,
      providerNames = homeProviders,
      inChannel = false,
      channelApp = null,
      uiLanguageTag = "tr",
    )
    assertEquals(homeTr["titleAndYear"], slateNowTr.titleAndYear)
    assertEquals("İKİ DÜNYA · 2026", slateNowTr.titleAndYear)
    assertEquals(homeTr["kindAndGenres"], slateNowTr.kindAndGenres)
    assertEquals("DİZİ · DRAM · BİLİM KURGU", slateNowTr.kindAndGenres)
    assertEquals(homeTr["provider"], slateNowTr.providerName)
    assertEquals("NETFLIX · DISNEY+", slateNowTr.providerName)
    assertEquals("ŞİMDİ · ${homeTr["status"]}", slateNowTr.reasonText)
    assertEquals("ŞİMDİ · YENİ SEZON", slateNowTr.reasonText)

    // 2. In Now (English UI), swapped dock order preserves home provider row order
    val reversedDockApps = listOf(disneyChannel, netflixApp)
    val reversedHomeProviders = CinemaSlateRules.resolveVisibleProviders(
      item = item,
      primaryApp = CinemaSlateRules.resolvePrimaryApp(item, reversedDockApps),
      candidateApps = reversedDockApps,
    ).map { it.name }
    val homeEn = buildHomeInfoFromItem(::enStrings, item, providerNames = reversedHomeProviders, uiLanguageTag = "en")
    val slateNowEn = CinemaSlateRules.buildSlate(
      resolveString = ::enStrings,
      item = item,
      providerNames = reversedHomeProviders,
      inChannel = false,
      channelApp = null,
      uiLanguageTag = "en",
    )
    assertEquals(homeEn["titleAndYear"], slateNowEn.titleAndYear)
    assertEquals(homeEn["kindAndGenres"], slateNowEn.kindAndGenres)
    assertEquals(homeEn["provider"], slateNowEn.providerName)
    assertEquals("DISNEY+ · NETFLIX", slateNowEn.providerName)
    assertEquals("NOW · ${homeEn["status"]}", slateNowEn.reasonText)
    assertEquals("NOW · NEW SEASON", slateNowEn.reasonText)

    // 3. In Channel (Disney+): provider list matches channel home provider row in same order, reason uses channel category
    val channelProviders = CinemaSlateRules.resolveVisibleProviders(
      item = item,
      primaryApp = disneyChannel,
      candidateApps = dockApps,
    ).map { it.name }
    val homeChannelEn = buildHomeInfoFromItem(::enStrings, item, providerNames = channelProviders, uiLanguageTag = "en")
    val slateChannelEn = CinemaSlateRules.buildSlate(
      resolveString = ::enStrings,
      item = item,
      providerNames = channelProviders,
      inChannel = true,
      channelApp = disneyChannel,
      uiLanguageTag = "en",
    )
    assertEquals(homeChannelEn["titleAndYear"], slateChannelEn.titleAndYear)
    assertEquals(homeChannelEn["kindAndGenres"], slateChannelEn.kindAndGenres)
    assertEquals(homeChannelEn["provider"], slateChannelEn.providerName)
    assertEquals("NETFLIX · DISNEY+", slateChannelEn.providerName)
    assertEquals("NEW", slateChannelEn.reasonText)
  }
}
