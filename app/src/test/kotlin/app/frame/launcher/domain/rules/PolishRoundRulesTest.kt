package app.frame.launcher.domain.rules

import app.frame.launcher.R
import app.frame.launcher.data.live.LiveCatalogBuilder
import app.frame.launcher.data.model.MediaItem
import app.frame.launcher.data.tmdb.TmdbClient
import app.frame.launcher.data.tmdb.TmdbVideoDto
import io.ktor.client.HttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PolishRoundRulesTest {

  private fun sampleItem(
    id: String = "movie_1",
    homeReason: String? = LiveDataRules.REASON_LOCAL,
    progress: Float? = null,
    live: Boolean = false,
  ) = MediaItem(
    id = id,
    title = "Sample",
    kind = LiveDataRules.KIND_MOVIE,
    year = "2024",
    genre = "Drama",
    dur = "120 min",
    backdropPath = "/bg.jpg",
    line = "Summary",
    logoPath = null,
    link = "",
    progress = progress,
    live = live,
    homeReason = homeReason,
  )

  @Test
  fun logoDownscaleUsesHalvingStepsAtMost2xAndNeverUpscales() {
    val steps = computeDownscaleSteps(srcW = 2000, srcH = 600, dstW = 600, dstH = 180)
    assertTrue("Expected multi-step halving downscale, got $steps", steps.size >= 2)
    var prevW = 2000
    var prevH = 600
    for ((w, h) in steps) {
      assertTrue("Width step $prevW -> $w exceeded 2x", prevW.toFloat() / w <= 2.0f)
      assertTrue("Height step $prevH -> $h exceeded 2x", prevH.toFloat() / h <= 2.0f)
      prevW = w
      prevH = h
    }
    assertEquals(600 to 180, steps.last())

    // Odd source dimensions still stay <= 2.0x per step
    val oddSteps = computeDownscaleSteps(srcW = 1999, srcH = 555, dstW = 301, dstH = 83)
    assertTrue("Expected multi-step halving for odd size, got $oddSteps", oddSteps.size >= 3)
    prevW = 1999
    prevH = 555
    for ((w, h) in oddSteps) {
      assertTrue("Odd width step $prevW -> $w exceeded 2x", prevW.toFloat() / w <= 2.0f)
      assertTrue("Odd height step $prevH -> $h exceeded 2x", prevH.toFloat() / h <= 2.0f)
      prevW = w
      prevH = h
    }
    assertEquals(301 to 83, oddSteps.last())

    // Never upscale when source <= destination
    assertTrue(computeDownscaleSteps(srcW = 120, srcH = 40, dstW = 450, dstH = 180).isEmpty())
    assertTrue(computeDownscaleSteps(srcW = 450, srcH = 180, dstW = 450, dstH = 180).isEmpty())
  }

  @Test
  fun cinemaSlateBottomRightShowsStatusInNowAndCategoryInChannelWithNoPositions() {
    val localItem = sampleItem(homeReason = LiveDataRules.REASON_LOCAL)
    assertEquals(R.string.eyebrow_local, CinemaSlateRules.nowStatusStringRes(localItem))
    val nowEn = CinemaSlateRules.formatBottomRight("Now", "Local", inChannel = false, uiLanguageTag = "en")
    val nowTr = CinemaSlateRules.formatBottomRight("Şimdi", "Yerli", inChannel = false, uiLanguageTag = "tr")
    assertEquals("NOW · LOCAL", nowEn)
    assertEquals("ŞİMDİ · YERLİ", nowTr)
    assertFalse(nowEn.contains("/"))

    assertEquals(
      R.string.eyebrow_watched,
      CinemaSlateRules.nowStatusStringRes(localItem, isWatched = true),
    )
    assertEquals(
      R.string.eyebrow_continue,
      CinemaSlateRules.channelCategoryStringRes(
        sampleItem(homeReason = LiveDataRules.REASON_WATCH_NEXT, progress = 0.4f),
        channelCategory = LiveDataRules.REASON_WATCH_NEXT,
      ),
    )
    assertEquals(
      R.string.cinema_category_featured,
      CinemaSlateRules.channelCategoryStringRes(
        sampleItem(homeReason = LiveDataRules.REASON_SUGGESTED),
        channelCategory = LiveDataRules.REASON_FEATURED,
      ),
    )
    assertEquals(
      R.string.eyebrow_new,
      CinemaSlateRules.channelCategoryStringRes(
        sampleItem(homeReason = LiveDataRules.REASON_LOCAL),
        channelCategory = LiveDataRules.REASON_NEW,
      ),
    )
    assertEquals(
      R.string.cinema_category_popular,
      CinemaSlateRules.channelCategoryStringRes(
        sampleItem(homeReason = LiveDataRules.REASON_LOCAL),
        channelCategory = LiveDataRules.REASON_POPULAR,
      ),
    )
    assertEquals(
      R.string.cinema_category_free,
      CinemaSlateRules.channelCategoryStringRes(
        sampleItem(homeReason = LiveDataRules.REASON_LOCAL),
        channelCategory = LiveDataRules.REASON_FREE,
      ),
    )

    val chTr = CinemaSlateRules.formatBottomRight("Şimdi", "Öne çıkan", inChannel = true, uiLanguageTag = "tr")
    assertEquals("ÖNE ÇIKAN", chTr)
    assertFalse(chTr.contains("/"))
  }

  @Test
  fun trailerIncludeParamAndLanguageOrderFollowSpec() {
    val client = TmdbClient(HttpClient(), apiKey = "test")
    assertEquals("tr,ko,en,null", client.buildIncludeVideoLanguage("tr", "ko"))
    assertEquals("en,tr,null", client.buildIncludeVideoLanguage("global", "tr"))
    assertEquals("tr,en,null", client.buildIncludeVideoLanguage("tr", "tr"))

    // 1. Summary language wins even if it's a Teaser and en has an official Trailer
    val summaryTeaser = TmdbVideoDto(key = "sum_teaser", site = "YouTube", type = "Teaser", official = false, iso6391 = "tr")
    val origOfficial = TmdbVideoDto(key = "orig_off", site = "YouTube", type = "Trailer", official = true, iso6391 = "ko")
    val enOfficial = TmdbVideoDto(key = "en_off", site = "YouTube", type = "Trailer", official = true, iso6391 = "en")
    val anyOfficial = TmdbVideoDto(key = "fr_off", site = "YouTube", type = "Trailer", official = true, iso6391 = "fr")

    assertEquals(
      "sum_teaser",
      LiveCatalogBuilder.pickTrailerKey(
        videos = listOf(anyOfficial, enOfficial, origOfficial, summaryTeaser),
        summaryLanguage = "tr",
        originalLanguage = "ko",
      ),
    )

    // 2. Without summary language, original language wins over en
    assertEquals(
      "orig_off",
      LiveCatalogBuilder.pickTrailerKey(
        videos = listOf(anyOfficial, enOfficial, origOfficial),
        summaryLanguage = "tr",
        originalLanguage = "ko",
      ),
    )

    // 3. Without summary or original, en wins over any
    assertEquals(
      "en_off",
      LiveCatalogBuilder.pickTrailerKey(
        videos = listOf(anyOfficial, enOfficial),
        summaryLanguage = "tr",
        originalLanguage = "ko",
      ),
    )

    // 4. Without summary/original/en, any language works
    assertEquals(
      "fr_off",
      LiveCatalogBuilder.pickTrailerKey(
        videos = listOf(anyOfficial),
        summaryLanguage = "tr",
        originalLanguage = "ko",
      ),
    )

    // 5. Within the same language: official Trailer > Trailer > Teaser
    val enTeaser = TmdbVideoDto(key = "en_teaser", site = "YouTube", type = "Teaser", official = true, iso6391 = "en")
    val enTrailer = TmdbVideoDto(key = "en_trl", site = "YouTube", type = "Trailer", official = false, iso6391 = "en")
    assertEquals(
      "en_trl",
      LiveCatalogBuilder.pickTrailerKey(
        videos = listOf(enTeaser, enTrailer),
        summaryLanguage = "global",
        originalLanguage = "en",
      ),
    )
    assertEquals(
      "en_off",
      LiveCatalogBuilder.pickTrailerKey(
        videos = listOf(enTeaser, enTrailer, enOfficial),
        summaryLanguage = "global",
        originalLanguage = "en",
      ),
    )

    // 6. Non-YouTube or non-Trailer/Teaser returns null
    val clip = TmdbVideoDto(key = "clip", site = "YouTube", type = "Clip", official = true, iso6391 = "en")
    val vimeo = TmdbVideoDto(key = "vim", site = "Vimeo", type = "Trailer", official = true, iso6391 = "en")
    assertNull(
      LiveCatalogBuilder.pickTrailerKey(
        videos = listOf(clip, vimeo),
        summaryLanguage = "global",
        originalLanguage = "en",
      ),
    )
  }
}
