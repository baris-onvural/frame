package app.frame.launcher.data.live

import app.frame.launcher.data.ProviderMapRepository
import app.frame.launcher.data.model.ProviderMapEntry
import app.frame.launcher.data.tmdb.TmdbClient
import app.frame.launcher.data.tmdb.TmdbDiscoverItem
import app.frame.launcher.domain.rules.LiveDataRules
import io.ktor.client.HttpClient
import io.ktor.client.engine.android.Android
import java.nio.file.Files
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CatalogNowSelectionBalanceTest {

  @Test
  fun selectNowSpecs_keepsFilmShareWithin40To60PercentEvenWhenLocalPoolIsAllSeries() {
    val tmpDir = Files.createTempDirectory("now-balance-test").toFile()
    try {
      val entries = listOf(
        ProviderMapEntry("netflix", "com.netflix.ninja", name = "Netflix", tmdbProviderIds = listOf(8)),
        ProviderMapEntry("prime", "com.amazon.amazonvideo.livingroom", name = "Prime", tmdbProviderIds = listOf(119)),
      )
      val builder = LiveCatalogBuilder(
        providerMapRepository = ProviderMapRepository(entries),
        tmdbClient = TmdbClient(HttpClient(Android), apiKey = "k"),
        clearLogoManager = null,
        historyStore = CatalogHistoryStore(tmpDir),
      )

      fun cand(mt: String, id: Int, appId: String, reason: String, local: Boolean = false, isNew: Boolean = false) =
        PoolCandidate(
          key = "$mt:$id",
          mediaType = mt,
          tmdbId = id,
          sourceAppId = appId,
          isNew = isNew,
          summary = TmdbDiscoverItem(
            id = id,
            title = if (mt == "movie") "Movie $id" else null,
            name = if (mt == "tv") "Series $id" else null,
            backdropPath = "/$id.jpg",
            popularity = 100.0 - (id % 50),
          ),
          isLocalOrigin = local,
          reason = reason,
          availableAppIds = listOf(appId),
        )

      val continueCands = listOf(
        ContinueWatchCandidate(
          key = "movie:1",
          mediaType = "movie",
          tmdbId = 1,
          timestampMs = 1000L,
          preferredAppId = "netflix",
          fallbackTitle = "Cont 1",
          availableAppIds = listOf("netflix"),
        ),
        ContinueWatchCandidate(
          key = "movie:2",
          mediaType = "movie",
          tmdbId = 2,
          timestampMs = 900L,
          preferredAppId = "prime",
          fallbackTitle = "Cont 2",
          availableAppIds = listOf("prime"),
        ),
      )
      val trending = listOf(
        cand("tv", 10, "netflix", LiveDataRules.REASON_TRENDING),
        cand("tv", 11, "prime", LiveDataRules.REASON_TRENDING),
      )
      val suggested = listOf(
        cand("movie", 20, "netflix", LiveDataRules.REASON_SUGGESTED),
        cand("movie", 21, "prime", LiveDataRules.REASON_SUGGESTED),
        cand("tv", 22, "netflix", LiveDataRules.REASON_SUGGESTED),
        cand("tv", 23, "prime", LiveDataRules.REASON_SUGGESTED),
      )
      // New pool is TV-heavy (only 2 movies, 8 TV), and local pool is 100% Turkish TV series
      val nfNew = listOf(cand("movie", 30, "netflix", LiveDataRules.REASON_NEW, isNew = true)) +
        (31..34).map { cand("tv", it, "netflix", LiveDataRules.REASON_NEW, isNew = true) }
      val prNew = listOf(cand("movie", 40, "prime", LiveDataRules.REASON_NEW, isNew = true)) +
        (41..44).map { cand("tv", it, "prime", LiveDataRules.REASON_NEW, isNew = true) }
      val localBoost = (50..55).map { cand("tv", it, "netflix", LiveDataRules.REASON_LOCAL, local = true) }
      val nfPopular = (60..69).map { cand("movie", it, "netflix", LiveDataRules.REASON_POPULAR) }
      val prPopular = (70..79).map { cand("movie", it, "prime", LiveDataRules.REASON_POPULAR) }

      val selected = builder.selectNowSpecs(
        continueCandidates = continueCands,
        watchlistCandidates = emptyList(),
        suggestedCandidates = suggested,
        installedIds = setOf("netflix", "prime"),
        dockOrder = listOf("netflix", "prime"),
        platformPools = mapOf(
          "netflix" to PlatformCandidatePools(newItems = nfNew, popularItems = nfPopular),
          "prime" to PlatformCandidatePools(newItems = prNew, popularItems = prPopular),
        ),
        trendingCandidates = trending,
        localBoost = localBoost,
        seenHistory = SeenHistoryStore(),
        todayEpochDay = 20_000L,
        todayDate = LocalDate.of(2026, 11, 28),
      )

      assertEquals(LiveDataRules.NOW_TARGET_COUNT, selected.size)
      val nonContinue = selected.filter { it.homeReason != LiveDataRules.REASON_WATCH_NEXT }
      assertEquals(18, nonContinue.size)
      val nonContinueMovies = nonContinue.count { it.mediaType == "movie" }
      val nonContinueTv = nonContinue.count { it.mediaType == "tv" }
      val localCount = selected.count { it.isLocalOrigin }

      assertTrue("Local quota (>= 4) preserved, got $localCount", localCount >= 4)
      assertTrue("Non-continue movies must be >= 40% (7..11), got $nonContinueMovies (tv=$nonContinueTv)", nonContinueMovies in 7..11)
    } finally {
      tmpDir.deleteRecursively()
    }
  }
}
