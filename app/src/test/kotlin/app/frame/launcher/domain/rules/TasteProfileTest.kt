package app.frame.launcher.domain.rules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TasteProfileTest {

  private val dayMs = 24L * 60L * 60L * 1000L

  @Test
  fun signalDecayFollows180DayHalfLife() {
    val nowMs = 1_000L * dayMs
    assertEquals(1.0, TasteProfile.decayFactor(nowMs, nowMs), 1e-9)
    assertEquals(0.5, TasteProfile.decayFactor(nowMs - 180L * dayMs, nowMs), 1e-6)
    assertEquals(0.25, TasteProfile.decayFactor(nowMs - 360L * dayMs, nowMs), 1e-6)
    assertEquals(1.0, TasteProfile.decayFactor(0L, nowMs), 1e-9)
  }

  @Test
  fun affinitiesSumWeightsAndNormalizePerFeatureTypeToMinusOneToOne() {
    val nowMs = 1_000L * dayMs
    val signals = listOf(
      // Rating 10 -> +4.5, recent (decay = 1.0)
      TasteSignal(
        id = "m1",
        baseWeight = TasteProfile.ratingWeight(10),
        timestampMs = nowMs,
        features = listOf(
          TasteFeature(TasteFeatureType.GENRE, "18"),
          TasteFeature(TasteFeatureType.DIRECTOR, "dir_a"),
        ),
      ),
      // Rating 8 -> +2.5, 180 days ago (decay = 0.5 -> +1.25)
      TasteSignal(
        id = "m2",
        baseWeight = TasteProfile.ratingWeight(8),
        timestampMs = nowMs - 180L * dayMs,
        features = listOf(
          TasteFeature(TasteFeatureType.GENRE, "18"),
          TasteFeature(TasteFeatureType.GENRE, "35"),
        ),
      ),
      // Rating 1 -> -4.5, recent (decay = 1.0)
      TasteSignal(
        id = "m3",
        baseWeight = TasteProfile.ratingWeight(1),
        timestampMs = nowMs,
        features = listOf(
          TasteFeature(TasteFeatureType.GENRE, "27"),
          TasteFeature(TasteFeatureType.DIRECTOR, "dir_b"),
        ),
      ),
    )

    val affinities = TasteProfile.buildAffinities(signals, nowMs)
    val genreMap = affinities.getValue(TasteFeatureType.GENRE)
    // Genre 18 sum = 4.5 + 1.25 = 5.75 (maxAbs = 5.75) -> 1.0
    // Genre 35 sum = 1.25 -> 1.25 / 5.75
    // Genre 27 sum = -4.5 -> -4.5 / 5.75
    assertEquals(1.0, genreMap.getValue("18"), 1e-6)
    assertEquals(1.25 / 5.75, genreMap.getValue("35"), 1e-6)
    assertEquals(-4.5 / 5.75, genreMap.getValue("27"), 1e-6)

    // Director normalized independently: dir_a = +4.5 -> +1.0, dir_b = -4.5 -> -1.0
    val dirMap = affinities.getValue(TasteFeatureType.DIRECTOR)
    assertEquals(1.0, dirMap.getValue("dir_a"), 1e-6)
    assertEquals(-1.0, dirMap.getValue("dir_b"), 1e-6)
    assertTrue(genreMap.values.all { it in -1.0..1.0 })
    assertTrue(dirMap.values.all { it in -1.0..1.0 })
  }

  @Test
  fun rankingReordersByTasteAndTraktBonusWithoutFilteringLowAffinity() {
    val nowMs = 1_000L * dayMs
    val signals = listOf(
      TasteSignal(
        id = "liked",
        baseWeight = TasteProfile.ratingWeight(10),
        timestampMs = nowMs,
        features = listOf(
          TasteFeature(TasteFeatureType.GENRE, "18"),
          TasteFeature(TasteFeatureType.ORIGIN_COUNTRY, "TR"),
        ),
      ),
      TasteSignal(
        id = "disliked",
        baseWeight = TasteProfile.ratingWeight(1),
        timestampMs = nowMs,
        features = listOf(
          TasteFeature(TasteFeatureType.GENRE, "27"),
          TasteFeature(TasteFeatureType.ORIGIN_COUNTRY, "US"),
        ),
      ),
    )
    val affinities = TasteProfile.buildAffinities(signals, nowMs)

    val candidates = listOf(
      // Highest popularity (rank = 1.0), but disliked features (meanAffinity = -1.0 -> score = 1.0 * (1 - 0.6) = 0.40)
      TasteCandidate(
        key = "disliked_pop",
        popularity = 100.0,
        isTraktRecommended = false,
        features = listOf(
          TasteFeature(TasteFeatureType.GENRE, "27"),
          TasteFeature(TasteFeatureType.ORIGIN_COUNTRY, "US"),
        ),
      ),
      // Lower popularity (rank = 2/3), liked features (meanAffinity = +1.0 -> score = 0.6667 * 1.6 = 1.0667)
      TasteCandidate(
        key = "liked_mid",
        popularity = 80.0,
        isTraktRecommended = false,
        features = listOf(
          TasteFeature(TasteFeatureType.GENRE, "18"),
          TasteFeature(TasteFeatureType.ORIGIN_COUNTRY, "TR"),
        ),
      ),
      // Lowest popularity (rank = 1/3), neutral features + Trakt bonus (+0.15 -> score = 0.3333 + 0.15 = 0.4833)
      TasteCandidate(
        key = "trakt_rec",
        popularity = 50.0,
        isTraktRecommended = true,
        features = listOf(
          TasteFeature(TasteFeatureType.GENRE, "99"),
        ),
      ),
    )

    val ranked = TasteProfile.rankCandidates(candidates, affinities)
    // Reorder-only: all 3 remain present.
    // Score = 0.4 * popRank + 0.6 * affinity01 (+ 0.25 if traktRec), where affinity01 = (meanAff + 1) / 2.
    assertEquals(3, ranked.size)
    assertEquals(listOf("liked_mid", "trakt_rec", "disliked_pop"), ranked.map { it.key })
    assertEquals(0.4 * (2.0 / 3.0) + 0.6 * 1.0, ranked[0].score, 1e-6)
    assertEquals(0.4 * (1.0 / 3.0) + 0.6 * 0.5 + 0.25, ranked[1].score, 1e-6)
    assertEquals(0.4 * 1.0 + 0.6 * 0.0, ranked[2].score, 1e-6)
  }

  @Test
  fun suggestedRankingRejectsNegativeAffinityAndReturnsEmptyWithoutSignals() {
    val nowMs = 1_000L * dayMs
    val signals = listOf(
      TasteSignal(
        id = "liked",
        baseWeight = TasteProfile.ratingWeight(10),
        timestampMs = nowMs,
        features = listOf(TasteFeature(TasteFeatureType.GENRE, "18")),
      ),
      TasteSignal(
        id = "disliked",
        baseWeight = TasteProfile.ratingWeight(1),
        timestampMs = nowMs,
        features = listOf(TasteFeature(TasteFeatureType.GENRE, "27")),
      ),
    )
    val affinities = TasteProfile.buildAffinities(signals, nowMs)
    val candidates = listOf(
      TasteCandidate(
        key = "neg",
        popularity = 200.0,
        isTraktRecommended = true,
        features = listOf(TasteFeature(TasteFeatureType.GENRE, "27")),
      ),
      TasteCandidate(
        key = "pos",
        popularity = 50.0,
        isTraktRecommended = false,
        features = listOf(TasteFeature(TasteFeatureType.GENRE, "18")),
      ),
    )

    // Without taste signals -> Suggested stays empty.
    assertTrue(TasteProfile.rankSuggestedCandidates(candidates, emptyMap()).isEmpty())

    // Negative affinity never enters Suggested even if popularity and Trakt rec boost are high.
    val suggested = TasteProfile.rankSuggestedCandidates(candidates, affinities)
    assertEquals(listOf("pos"), suggested.map { it.key })
  }

  @Test
  fun featureExtractionCapsCastAtTop3AndComputesDecade() {
    val features = TasteProfile.extractFeatures(
      genreIds = listOf(18, 35),
      originCountries = emptyList(),
      productionCountries = listOf("fi", "de"),
      releaseDate = "2023-09-15",
      directorKeys = listOf("d1"),
      topCastKeys = listOf("a1", "a2", "a3", "a4"),
    )
    assertTrue(TasteFeature(TasteFeatureType.GENRE, "18") in features)
    assertTrue(TasteFeature(TasteFeatureType.GENRE, "35") in features)
    assertTrue(TasteFeature(TasteFeatureType.ORIGIN_COUNTRY, "FI") in features)
    assertTrue(TasteFeature(TasteFeatureType.ORIGIN_COUNTRY, "DE") in features)
    assertTrue(TasteFeature(TasteFeatureType.DECADE, "2020") in features)
    assertTrue(TasteFeature(TasteFeatureType.DIRECTOR, "d1") in features)
    assertEquals(3, features.count { it.type == TasteFeatureType.CAST })
    assertTrue(TasteFeature(TasteFeatureType.CAST, "a4") !in features)
  }
}
