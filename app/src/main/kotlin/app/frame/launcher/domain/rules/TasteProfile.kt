package app.frame.launcher.domain.rules

import java.util.Locale
import kotlin.math.abs
import kotlin.math.pow

enum class TasteFeatureType {
  GENRE,
  ORIGIN_COUNTRY,
  DECADE,
  DIRECTOR,
  CAST,
}

data class TasteFeature(
  val type: TasteFeatureType,
  val key: String,
)

data class TasteSignal(
  val id: String,
  val baseWeight: Double,
  val timestampMs: Long,
  val features: List<TasteFeature>,
)

data class TasteCandidate(
  val key: String,
  val popularity: Double,
  val isTraktRecommended: Boolean,
  val features: List<TasteFeature>,
)

data class ScoredTasteCandidate(
  val key: String,
  val score: Double,
  val popularityRank: Double,
  val meanAffinity: Double,
)

/**
 * §11.3 On-device, explainable taste profile (no ML).
 *
 * - Signals: Trakt ratings (rating - 5.5), Trakt watch history (+1), Watch Next (+1).
 * - Half-life decay: 180 days.
 * - Feature affinity: sum of decayed signal weights, normalized to -1..1 per feature type.
 * - Candidate score: 0.4 * popularityRank(0..1] + 0.6 * affinity01(0..1] + (0.25 if Trakt recommended),
 *   where affinity01 = (meanAffinity + 1) / 2.
 * - [rankCandidates] reorders only (for channels); [rankSuggestedCandidates] returns empty when
 *   there is no taste signal and excludes negative-affinity candidates from `suggested` slots.
 */
object TasteProfile {
  const val HALF_LIFE_DAYS = 180.0
  const val RATING_NEUTRAL_POINT = 5.5
  const val WATCH_HISTORY_WEIGHT = 1.0
  const val WATCH_NEXT_WEIGHT = 1.0
  const val POPULARITY_WEIGHT = 0.4
  const val AFFINITY_WEIGHT = 0.6
  const val TRAKT_RECOMMENDATION_BONUS = 0.25
  const val TOP_CAST_LIMIT = 3

  private const val MILLIS_PER_DAY = 86_400_000.0
  private val YEAR_REGEX = Regex("(19|20)\\d{2}")

  fun ratingWeight(rating: Int): Double = rating.toDouble() - RATING_NEUTRAL_POINT

  fun decayFactor(timestampMs: Long, nowMs: Long): Double {
    if (timestampMs <= 0L || timestampMs >= nowMs) return 1.0
    val ageDays = (nowMs - timestampMs).toDouble() / MILLIS_PER_DAY
    return 0.5.pow(ageDays / HALF_LIFE_DAYS)
  }

  fun buildAffinities(
    signals: List<TasteSignal>,
    nowMs: Long,
  ): Map<TasteFeatureType, Map<String, Double>> {
    if (signals.isEmpty()) return emptyMap()

    val rawSums = mutableMapOf<TasteFeatureType, MutableMap<String, Double>>()
    for (signal in signals) {
      val distinctFeatures = signal.features.distinct()
      if (distinctFeatures.isEmpty()) continue
      val weight = signal.baseWeight * decayFactor(signal.timestampMs, nowMs)
      if (weight == 0.0) continue
      for (feature in distinctFeatures) {
        val bucket = rawSums.getOrPut(feature.type) { linkedMapOf() }
        bucket[feature.key] = (bucket[feature.key] ?: 0.0) + weight
      }
    }

    val normalized = linkedMapOf<TasteFeatureType, Map<String, Double>>()
    rawSums.forEach { (type, sums) ->
      val maxAbs = sums.values.maxOfOrNull { abs(it) } ?: 0.0
      if (maxAbs > 0.0) {
        normalized[type] = sums.mapValues { (_, v) -> (v / maxAbs).coerceIn(-1.0, 1.0) }
      }
    }
    return normalized
  }

  fun meanAffinity(
    affinities: Map<TasteFeatureType, Map<String, Double>>,
    features: List<TasteFeature>,
  ): Double {
    val distinct = features.distinct()
    if (distinct.isEmpty() || affinities.isEmpty()) return 0.0
    var sum = 0.0
    for (feature in distinct) {
      sum += affinities[feature.type]?.get(feature.key) ?: 0.0
    }
    return (sum / distinct.size.toDouble()).coerceIn(-1.0, 1.0)
  }

  fun rankCandidates(
    candidates: List<TasteCandidate>,
    affinities: Map<TasteFeatureType, Map<String, Double>>,
  ): List<ScoredTasteCandidate> {
    if (candidates.isEmpty()) return emptyList()
    val byPopularity = candidates
      .withIndex()
      .sortedWith(
        compareByDescending<IndexedValue<TasteCandidate>> { it.value.popularity }
          .thenBy { it.index },
      )
    val count = byPopularity.size.toDouble()
    return byPopularity
      .mapIndexed { popIdx, indexed ->
        val cand = indexed.value
        val popRank = (byPopularity.size - popIdx).toDouble() / count
        val meanAff = meanAffinity(affinities, cand.features)
        val affinity01 = ((meanAff + 1.0) / 2.0).coerceIn(0.0, 1.0)
        val bonus = if (cand.isTraktRecommended) TRAKT_RECOMMENDATION_BONUS else 0.0
        val score = POPULARITY_WEIGHT * popRank + AFFINITY_WEIGHT * affinity01 + bonus
        ScoredTasteCandidate(
          key = cand.key,
          score = score,
          popularityRank = popRank,
          meanAffinity = meanAff,
        )
      }
      .sortedWith(
        compareByDescending<ScoredTasteCandidate> { it.score }
          .thenByDescending { it.popularityRank },
      )
  }

  /**
   * §11.3 Suggested slot ranking:
   * - Without any taste signal ([affinities] empty), Suggested is empty.
   * - Any candidate with negative [ScoredTasteCandidate.meanAffinity] never takes a `suggested` slot.
   */
  fun rankSuggestedCandidates(
    candidates: List<TasteCandidate>,
    affinities: Map<TasteFeatureType, Map<String, Double>>,
  ): List<ScoredTasteCandidate> {
    if (candidates.isEmpty() || affinities.isEmpty()) return emptyList()
    return rankCandidates(candidates, affinities).filter { it.meanAffinity >= 0.0 }
  }

  fun extractFeatures(
    genreIds: List<Int>,
    originCountries: List<String>,
    productionCountries: List<String> = emptyList(),
    releaseDate: String? = null,
    directorKeys: List<String> = emptyList(),
    topCastKeys: List<String> = emptyList(),
  ): List<TasteFeature> {
    val out = mutableListOf<TasteFeature>()
    genreIds.distinct().forEach { id ->
      out += TasteFeature(TasteFeatureType.GENRE, id.toString())
    }
    val countries = originCountries
      .ifEmpty { productionCountries }
      .map { it.trim().uppercase(Locale.US) }
      .filter { it.isNotBlank() }
      .distinct()
    countries.forEach { code ->
      out += TasteFeature(TasteFeatureType.ORIGIN_COUNTRY, code)
    }
    extractDecade(releaseDate)?.let { decade ->
      out += TasteFeature(TasteFeatureType.DECADE, decade)
    }
    directorKeys
      .map { it.trim() }
      .filter { it.isNotBlank() }
      .distinct()
      .forEach { dir ->
        out += TasteFeature(TasteFeatureType.DIRECTOR, dir)
      }
    topCastKeys
      .map { it.trim() }
      .filter { it.isNotBlank() }
      .distinct()
      .take(TOP_CAST_LIMIT)
      .forEach { actor ->
        out += TasteFeature(TasteFeatureType.CAST, actor)
      }
    return out
  }

  internal fun extractDecade(releaseDate: String?): String? {
    if (releaseDate.isNullOrBlank()) return null
    val year = YEAR_REGEX.find(releaseDate)?.value?.toIntOrNull() ?: return null
    return ((year / 10) * 10).toString()
  }
}
