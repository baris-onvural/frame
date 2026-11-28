package app.frame.launcher.data.live

import app.frame.launcher.data.tmdb.TmdbDiscoverItem
import app.frame.launcher.data.tv.TvProgramRecord
import app.frame.launcher.domain.rules.LiveDataRules
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.Locale
import kotlin.math.abs

internal suspend fun LiveCatalogBuilder.matchTvRecords(
  records: List<TvProgramRecord>,
  searchLanguages: List<String>,
  matchCache: MutableMap<String, CachedTmdbMatch>,
  semaphore: Semaphore,
  nowMs: Long,
  tmdbEnabled: Boolean,
): List<LiveCatalogBuilder.MatchedTvRecord> = coroutineScope {
  val orderedLangs = deduplicateSearchLanguagesImpl(searchLanguages).ifEmpty { listOf("en-US") }
  val inFlight = java.util.concurrent.ConcurrentHashMap<String, CompletableDeferred<Pair<String, Int>?>>()
  records.map { rec ->
    async {
      if (!tmdbEnabled || LiveDataRules.isNonContentExempt(rec.appId)) {
        return@async LiveCatalogBuilder.MatchedTvRecord(rec, null, null)
      }
      val cleaned = cleanTvTitleForSearchImpl(rec.title)
      if (cleaned.isBlank()) {
        return@async LiveCatalogBuilder.MatchedTvRecord(rec, null, null)
      }
      val baseKey = "${cleaned.lowercase(Locale.US)}|${rec.programType}"
      val existingMatch = synchronized(matchCache) {
        matchCache[baseKey]?.takeIf { it.mediaType != null && it.tmdbId != null }
          ?: matchCache.entries.firstOrNull { (k, v) ->
            k.startsWith("$baseKey|") && v.mediaType != null && v.tmdbId != null
          }?.value
      }
      if (existingMatch != null) {
        return@async LiveCatalogBuilder.MatchedTvRecord(rec, existingMatch.mediaType, existingMatch.tmdbId)
      }

      val fresh = CompletableDeferred<Pair<String, Int>?>()
      val pending = inFlight.putIfAbsent(baseKey, fresh)
      if (pending != null) {
        val hit = pending.await()
        return@async LiveCatalogBuilder.MatchedTvRecord(rec, hit?.first, hit?.second)
      }

      val targetYear = extractYearImpl(rec.releaseDate)
      try {
        var matchedName: String? = null
        var matchedPair: Pair<String, Int>? = null
        for (lang in orderedLangs) {
          val cacheKey = "$baseKey|${lang.lowercase(Locale.US)}"
          val cached = synchronized(matchCache) { matchCache[cacheKey] }
          if (cached != null) {
            if (cached.mediaType != null && cached.tmdbId != null) {
              matchedPair = cached.mediaType to cached.tmdbId
              break
            }
            // Do not let a cached null from an earlier language block a later language match.
            continue
          }
          val queriesToTry = listOf(cleaned) + buildFallbackTvSearchQueriesImpl(cleaned)
          var matched: TmdbDiscoverItem? = null
          for (queryText in queriesToTry) {
            val results = semaphore.withPermit { tmdbClient.searchMulti(queryText, lang) }
            val best = results
              .filter { candidate ->
                when (rec.programType) {
                  androidx.tvprovider.media.tv.TvContractCompat.PreviewPrograms.TYPE_MOVIE -> candidate.mediaType == "movie"
                  androidx.tvprovider.media.tv.TvContractCompat.PreviewPrograms.TYPE_TV_SERIES,
                  androidx.tvprovider.media.tv.TvContractCompat.PreviewPrograms.TYPE_TV_SEASON,
                  androidx.tvprovider.media.tv.TvContractCompat.PreviewPrograms.TYPE_TV_EPISODE,
                  -> candidate.mediaType == "tv"
                  else -> true
                }
              }
              .maxByOrNull { scoreTitleMatchImpl(cleaned, targetYear, it) }

            val bestScore = if (best != null) scoreTitleMatchImpl(cleaned, targetYear, best) else 0.0
            if (best != null && bestScore >= LiveDataRules.TMDB_MATCH_MIN_SCORE) {
              matched = best
              break
            }
          }
          synchronized(matchCache) {
            val entry = CachedTmdbMatch(
              cachedAtMs = nowMs,
              mediaType = matched?.mediaType,
              tmdbId = matched?.id,
            )
            matchCache[cacheKey] = entry
            if (matched?.mediaType != null && matched.id != null) {
              matchCache[baseKey] = entry
            }
          }
          if (matched?.mediaType != null && matched.id != null) {
            matchedName = (matched.title ?: matched.name)?.trim()?.takeIf { it.isNotBlank() }
            matchedPair = matched.mediaType to matched.id
            break
          }
        }
        fresh.complete(matchedPair)
        LiveCatalogBuilder.MatchedTvRecord(rec, matchedPair?.first, matchedPair?.second, matchedTitle = matchedName)
      } catch (t: Throwable) {
        fresh.complete(null)
        throw t
      }
    }
  }.awaitAll()
}

internal fun deduplicateSearchLanguagesImpl(languages: List<String>): List<String> {
  val seenPrimary = HashSet<String>()
  val out = mutableListOf<String>()
  for (raw in languages) {
    val clean = raw.trim()
    if (clean.isBlank()) continue
    val primary = clean.substringBefore('-').substringBefore('_').lowercase(Locale.US)
    if (seenPrimary.add(primary)) {
      out += clean
    }
  }
  return out
}

internal fun normalizeTitleImpl(raw: String): String =
  raw.lowercase(Locale.US).replace("\u0307", "").replace(Regex("[^\\p{L}\\p{N}]"), "")

internal fun cleanTvTitleForSearchImpl(raw: String): String {
  return raw
    .replace(LiveCatalogBuilder.EPISODE_SUFFIX_REGEX, "")
    .replace(Regex("\\(\\d{4}\\)"), "")
    .replace(Regex("\\s+"), " ")
    .trim()
}

/**
 * Fallback queries for TMDB `search/multi` when the exact cleaned TV title misses due to
 * colons, apostrophes (`'` / `’`), or localized subtitles.
 */
internal fun buildFallbackTvSearchQueriesImpl(cleaned: String): List<String> {
  val out = LinkedHashSet<String>()
  val punctuationFree = cleaned
    .replace(Regex("['’`´]"), " ")
    .replace(Regex("[:\\-–—/]+"), " ")
    .replace(Regex("\\s+"), " ")
    .trim()
  if (punctuationFree.isNotBlank() && !punctuationFree.equals(cleaned, ignoreCase = true)) {
    out += punctuationFree
  }
  val colonIdx = cleaned.indexOf(':')
  if (colonIdx in 1 until cleaned.lastIndex) {
    val subtitle = cleaned.substring(colonIdx + 1)
      .replace(Regex("['’`´]"), " ")
      .replace(Regex("\\s+"), " ")
      .trim()
    if (subtitle.length >= 4 && !subtitle.equals(cleaned, ignoreCase = true)) {
      out += subtitle
    }
  }
  return out.toList()
}

internal fun extractYearImpl(dateStr: String?): Int? {
  if (dateStr.isNullOrBlank()) return null
  val match = Regex("(19|20)\\d{2}").find(dateStr) ?: return null
  return match.value.toIntOrNull()
}

internal fun scoreTitleMatchImpl(query: String, targetYear: Int?, candidate: TmdbDiscoverItem): Double {
  val nQuery = normalizeTitleImpl(query)
  val rawNames = listOfNotNull(candidate.title, candidate.name, candidate.originalTitle, candidate.originalName)
    .filter { it.isNotBlank() }
  if (nQuery.isBlank() || rawNames.isEmpty()) return 0.0
  val bestText = rawNames.maxOf { rawCand ->
    val nCand = normalizeTitleImpl(rawCand)
    when {
      nCand == nQuery -> 1.0
      nCand.contains(nQuery) || nQuery.contains(nCand) -> {
        val ratio = minOf(nCand.length, nQuery.length).toDouble() / maxOf(nCand.length, nQuery.length).toDouble()
        0.7 + 0.25 * ratio
      }
      else -> tokenJaccardImpl(query, rawCand)
    }
  }
  val candYear = extractYearImpl(candidate.releaseDate ?: candidate.firstAirDate)
  val yearBonus = when {
    targetYear == null || candYear == null -> 0.0
    abs(targetYear - candYear) == 0 -> 0.12
    abs(targetYear - candYear) == 1 -> 0.06
    else -> -0.25
  }
  return bestText + yearBonus
}

internal fun tokenJaccardImpl(a: String, b: String): Double {
  val ta = a.lowercase(Locale.US).replace(Regex("[^\\p{L}\\p{N}\\s]"), " ").split(Regex("\\s+")).filter { it.isNotBlank() }.toSet()
  val tb = b.lowercase(Locale.US).replace(Regex("[^\\p{L}\\p{N}\\s]"), " ").split(Regex("\\s+")).filter { it.isNotBlank() }.toSet()
  if (ta.isEmpty() || tb.isEmpty()) return 0.0
  val inter = ta.intersect(tb).size.toDouble()
  val union = ta.union(tb).size.toDouble()
  return if (union == 0.0) 0.0 else (inter / union) * 0.75
}
