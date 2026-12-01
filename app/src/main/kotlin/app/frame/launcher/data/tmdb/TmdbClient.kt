package app.frame.launcher.data.tmdb

import android.content.res.Resources
import android.util.Log
import app.frame.launcher.BuildConfig
import app.frame.launcher.data.LanguagePreferencesRules
import app.frame.launcher.domain.rules.LiveDataRules
import app.frame.launcher.domain.rules.isLatinScriptLanguage
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.isSuccess
import io.ktor.utils.io.jvm.javaio.toInputStream
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream

/**
 * TMDB v3 client built with Ktor 3 + `kotlinx.serialization`.
 * Never logs `BuildConfig.TMDB_API_KEY` or the `api_key` query parameter.
 */
class TmdbClient(
  private val httpClient: HttpClient,
  apiKey: String = BuildConfig.TMDB_API_KEY,
  private val debugLogSink: (String) -> Unit = { msg -> runCatching { Log.i(LiveDataRules.LOG_TAG_TMDB, msg) } },
  filesDir: File? = null,
  onDailyReport: (Map<String, Int>) -> Unit = {},
  clockMs: () -> Long = { System.currentTimeMillis() },
) {
  private val apiKey: String = apiKey.trim()
  private val json = Json { ignoreUnknownKeys = true }
  private val redactRegex = Regex("api_key=[^&\\s]+")
  private val syncMetricsLock = Any()
  private var activeSyncMetrics: SyncMetrics? = null
  private val requestCounter = TmdbRequestCounter(
    filesDir = filesDir,
    logSink = debugLogSink,
    onDailyReport = onDailyReport,
    clockMs = clockMs,
  )

  fun flushDailyRequestReport() {
    requestCounter.flushIfNewDay()
  }

  private class SyncMetrics(val label: String) {
    val startNs: Long = System.nanoTime()
    var totalRequests: Int = 0
    var totalBytes: Long = 0L
    val countByEndpoint = linkedMapOf<String, Int>()
    val bytesByEndpoint = linkedMapOf<String, Long>()
  }

  suspend fun <T> withSyncLogging(label: String, block: suspend () -> T): T {
    if (!BuildConfig.DEBUG) return block()
    val metrics = SyncMetrics(label)
    synchronized(syncMetricsLock) {
      activeSyncMetrics = metrics
    }
    try {
      return block()
    } finally {
      val summary = synchronized(syncMetricsLock) {
        if (activeSyncMetrics === metrics) activeSyncMetrics = null
        val wallMs = ((System.nanoTime() - metrics.startNs) / 1_000_000L).coerceAtLeast(0L)
        val breakdown = metrics.countByEndpoint.entries
          .sortedBy { it.key }
          .joinToString(", ") { (ep, cnt) ->
            val b = metrics.bytesByEndpoint[ep] ?: 0L
            "$ep=$cnt(${b}B)"
          }
        "SYNC_SUMMARY label=${metrics.label} requests=${metrics.totalRequests} totalBytes=${metrics.totalBytes} wallMs=$wallMs endpoints=[$breakdown]"
      }
      debugLogSink(summary)
    }
  }

  private fun recordDebugRequest(
    path: String,
    params: Map<String, String>,
    status: Int,
    ms: Long,
    bytes: Int,
  ) {
    if (!BuildConfig.DEBUG) return
    val paramNames = params.keys
      .filter { !it.equals("api_key", ignoreCase = true) }
      .joinToString(",")
    debugLogSink("path=$path params=[$paramNames] status=$status ms=$ms bytes=$bytes")
    val endpoint = normalizeEndpointPath(path)
    synchronized(syncMetricsLock) {
      val m = activeSyncMetrics ?: return
      m.totalRequests += 1
      m.totalBytes += bytes.toLong()
      m.countByEndpoint[endpoint] = (m.countByEndpoint[endpoint] ?: 0) + 1
      m.bytesByEndpoint[endpoint] = (m.bytesByEndpoint[endpoint] ?: 0L) + bytes.toLong()
    }
  }

  val isConfigured: Boolean
    get() = apiKey.isNotBlank()

  fun systemLocale(): Locale {
    val sysLocale = runCatching {
      Resources.getSystem()?.configuration?.locales?.get(0)
    }.getOrNull()
    return sysLocale ?: Locale.getDefault()
  }

  fun systemRegion(locale: Locale = systemLocale()): String =
    DebugRegionOverride.get()
      ?: locale.country.takeIf { it.length == 2 }?.uppercase(Locale.US)
      ?: LiveDataRules.DEFAULT_REGION

  object DebugRegionOverride {
    @Volatile
    private var overrideCode: String? = null

    fun get(): String? = if (BuildConfig.DEBUG) overrideCode else null

    fun set(code: String?): String? {
      if (!BuildConfig.DEBUG) return null
      val clean = code?.trim()?.uppercase(Locale.US)?.takeIf { it.length == 2 && it.all { c -> c in 'A'..'Z' } }
      overrideCode = clean
      return clean
    }
  }

  fun systemLanguageTag(locale: Locale = systemLocale()): String {
    val lang = locale.language.takeIf { it.length in 2..3 }?.lowercase(Locale.US) ?: return LiveDataRules.DEFAULT_LANGUAGE
    val country = locale.country.takeIf { it.length == 2 }?.uppercase(Locale.US)
      ?: when (lang) {
        "tr" -> "TR"
        "en" -> "US"
        else -> lang.uppercase(Locale.US)
      }
    return "$lang-$country"
  }

  fun bcp47ForTmdb(language: String): String {
    val clean = language.trim()
    if (clean.contains('-')) return clean
    return when (clean.lowercase(Locale.US)) {
      "en", "global" -> "en-US"
      "tr" -> "tr-TR"
      "" -> LiveDataRules.DEFAULT_ENGLISH_LANGUAGE
      else -> "$clean-${clean.uppercase(Locale.US)}"
    }
  }

  suspend fun fetchWatchProviders(
    mediaType: String,
    region: String,
    language: String,
  ): Map<Int, Int> {
    if (!isConfigured) return emptyMap()
    val payload = getJson<TmdbWatchProvidersListResponse>(
      path = "watch/providers/$mediaType",
      params = mapOf(
        "watch_region" to region,
        "language" to language,
      ),
    ) ?: return emptyMap()
    return buildMap {
      payload.results.forEach { item ->
        val prio = item.displayPriorities[region] ?: item.displayPriority
        put(item.providerId, prio)
      }
    }
  }

  suspend fun discoverPage(
    mediaType: String,
    region: String,
    language: String,
    providerIds: List<Int>,
    monetizationTypes: String,
    sortBy: String = "popularity.desc",
    withoutGenres: Set<Int> = emptySet(),
    releaseDateGte: String? = null,
    releaseDateLte: String? = null,
    dateFieldOverride: String? = null,
    releaseRegion: String? = null,
    withReleaseType: String? = null,
    originCountry: String? = null,
    withNetworks: List<Int> = emptyList(),
    withCompanies: List<Int> = emptyList(),
    page: Int = 1,
  ): TmdbDiscoverResponse? {
    if (!isConfigured || providerIds.isEmpty()) return null
    val dateField = dateFieldOverride ?: if (mediaType == "tv") "first_air_date" else "primary_release_date"
    val params = linkedMapOf(
      "language" to language,
      "watch_region" to region,
      "with_watch_providers" to providerIds.joinToString("|"),
      "with_watch_monetization_types" to monetizationTypes,
      "sort_by" to sortBy,
      "include_adult" to "false",
      "page" to page.toString(),
    )
    if (withoutGenres.isNotEmpty()) {
      params["without_genres"] = withoutGenres.joinToString(",")
    }
    if (!releaseDateGte.isNullOrBlank()) {
      params["$dateField.gte"] = releaseDateGte
    }
    if (!releaseDateLte.isNullOrBlank()) {
      params["$dateField.lte"] = releaseDateLte
    }
    if (!releaseRegion.isNullOrBlank()) {
      params["region"] = releaseRegion
    }
    if (!withReleaseType.isNullOrBlank()) {
      params["with_release_type"] = withReleaseType
    }
    if (!originCountry.isNullOrBlank()) {
      params["with_origin_country"] = originCountry
    }
    if (withNetworks.isNotEmpty()) {
      params["with_networks"] = withNetworks.joinToString("|")
    }
    if (withCompanies.isNotEmpty()) {
      params["with_companies"] = withCompanies.joinToString("|")
    }
    val payload = getJson<TmdbDiscoverResponse>(
      path = "discover/$mediaType",
      params = params,
    ) ?: return null
    return payload.copy(
      results = payload.results.filter { !it.adult }.map { it.copy(mediaType = mediaType) },
    )
  }

  suspend fun discover(
    mediaType: String,
    region: String,
    language: String,
    providerIds: List<Int>,
    monetizationTypes: String,
    sortBy: String = "popularity.desc",
    withoutGenres: Set<Int> = emptySet(),
    releaseDateGte: String? = null,
    releaseDateLte: String? = null,
    dateFieldOverride: String? = null,
    releaseRegion: String? = null,
    withReleaseType: String? = null,
    originCountry: String? = null,
    withNetworks: List<Int> = emptyList(),
    withCompanies: List<Int> = emptyList(),
    page: Int = 1,
  ): List<TmdbDiscoverItem> = discoverPage(
    mediaType = mediaType,
    region = region,
    language = language,
    providerIds = providerIds,
    monetizationTypes = monetizationTypes,
    sortBy = sortBy,
    withoutGenres = withoutGenres,
    releaseDateGte = releaseDateGte,
    releaseDateLte = releaseDateLte,
    dateFieldOverride = dateFieldOverride,
    releaseRegion = releaseRegion,
    withReleaseType = withReleaseType,
    originCountry = originCountry,
    withNetworks = withNetworks,
    withCompanies = withCompanies,
    page = page,
  )?.results.orEmpty()

  suspend fun fetchTrendingDay(
    language: String,
    page: Int = 1,
  ): List<TmdbDiscoverItem> {
    if (!isConfigured) return emptyList()
    val payload = getJson<TmdbDiscoverResponse>(
      path = "trending/all/day",
      params = mapOf(
        "language" to language,
        "include_adult" to "false",
        "page" to page.toString(),
      ),
    ) ?: return emptyList()
    return payload.results.filter { !it.adult && (it.mediaType == "movie" || it.mediaType == "tv") }
  }

  fun buildIncludeImageLanguage(
    logoLanguage: String,
    originalLanguage: String? = null,
  ): String {
    val primaryCode = when {
      logoLanguage.equals("original", ignoreCase = true) ->
        originalLanguage?.substringBefore('-')?.trim()?.lowercase(Locale.US)?.takeIf { it.isNotBlank() }
      logoLanguage.equals("global", ignoreCase = true) -> "en"
      else -> logoLanguage.substringBefore('-').trim().lowercase(Locale.US).takeIf { it.isNotBlank() }
    }
    return listOfNotNull(primaryCode, "en", "null")
      .distinct()
      .joinToString(",")
  }

  /**
   * §11.1 `include_video_language = {summary language},{original_language},en,null`
   * so TMDB returns videos in all candidate languages instead of only the request language.
   */
  fun buildIncludeVideoLanguage(
    summaryLanguage: String,
    originalLanguage: String? = null,
  ): String {
    fun normalizeCode(raw: String?): String? {
      val clean = raw?.trim().orEmpty()
      if (clean.isEmpty() || clean.equals("original", ignoreCase = true)) return null
      if (clean.equals("global", ignoreCase = true)) return "en"
      return clean.substringBefore('-').substringBefore('_').lowercase(Locale.US).takeIf { it.isNotBlank() }
    }
    return listOfNotNull(normalizeCode(summaryLanguage), normalizeCode(originalLanguage), "en", "null")
      .distinct()
      .joinToString(",")
  }

  suspend fun fetchDetails(
    mediaType: String,
    tmdbId: Int,
    language: String,
    logoLanguage: String = "original",
    originalLanguage: String? = null,
    summaryLanguage: String = language,
    region: String = systemRegion(),
  ): TmdbDetailResponse? {
    if (!isConfigured) return null
    val params = linkedMapOf(
      "language" to language,
      "append_to_response" to "images,videos,watch/providers,credits",
      "include_image_language" to buildIncludeImageLanguage(logoLanguage, originalLanguage),
      "include_video_language" to buildIncludeVideoLanguage(summaryLanguage, originalLanguage),
    )
    val raw = getJson<TmdbDetailResponse>(
      path = "$mediaType/$tmdbId",
      params = params,
    ) ?: return null
    return trimDetailAtParse(
      detail = raw,
      region = region,
      summaryLanguage = summaryLanguage,
      logoLanguage = logoLanguage,
      uiLanguage = language,
    )
  }

  /** §11.9 Base call without appends — used only when Title language != Summary language or overview is empty. */
  suspend fun fetchBaseDetails(
    mediaType: String,
    tmdbId: Int,
    language: String,
  ): TmdbDetailResponse? {
    if (!isConfigured) return null
    return getJson<TmdbDetailResponse>(
      path = "$mediaType/$tmdbId",
      params = mapOf("language" to language),
    )
  }

  fun buildPersonDiscoverMovieParams(
    personId: Int,
    region: String,
    language: String,
    providerIds: List<Int>,
    page: Int = 1,
  ): Map<String, String> = linkedMapOf(
    "with_people" to personId.toString(),
    "with_watch_providers" to providerIds.distinct().joinToString("|"),
    "watch_region" to region,
    "with_watch_monetization_types" to LiveDataRules.DISCOVER_MONETIZATION_ALL,
    "sort_by" to "popularity.desc",
    "include_adult" to "false",
    "language" to language,
    "page" to page.coerceAtLeast(1).toString(),
  )

  suspend fun discoverMoviesForPerson(
    personId: Int,
    region: String,
    language: String,
    providerIds: List<Int>,
    page: Int = 1,
  ): TmdbDiscoverResponse? {
    if (!isConfigured || personId <= 0 || providerIds.isEmpty()) return null
    val params = buildPersonDiscoverMovieParams(
      personId = personId,
      region = region,
      language = language,
      providerIds = providerIds,
      page = page,
    )
    val payload = getJson<TmdbDiscoverResponse>(
      path = "discover/movie",
      params = params,
    ) ?: return null
    return payload.copy(
      results = payload.results.filter { !it.adult }.map { it.copy(mediaType = "movie") },
    )
  }

  suspend fun fetchTvWatchProviders(seriesId: Int): TmdbWatchProvidersSection? {
    if (!isConfigured || seriesId <= 0) return null
    return getJson<TmdbWatchProvidersSection>(
      path = "tv/$seriesId/watch/providers",
      params = emptyMap(),
    )
  }

  suspend fun fetchMovieWatchProviders(movieId: Int): TmdbWatchProvidersSection? {
    if (!isConfigured || movieId <= 0) return null
    return getJson<TmdbWatchProvidersSection>(
      path = "movie/$movieId/watch/providers",
      params = emptyMap(),
    )
  }

  suspend fun fetchPersonCombinedCredits(
    personId: Int,
    language: String,
  ): TmdbPersonCombinedCreditsResponse? {
    if (!isConfigured || personId <= 0) return null
    return getJson<TmdbPersonCombinedCreditsResponse>(
      path = "person/$personId/combined_credits",
      params = mapOf("language" to language),
    )
  }

  suspend fun fetchImages(
    mediaType: String,
    tmdbId: Int,
    includeImageLanguage: String,
  ): TmdbImagesDto? {
    if (!isConfigured) return null
    return getJson<TmdbImagesDto>(
      path = "$mediaType/$tmdbId/images",
      params = mapOf("include_image_language" to includeImageLanguage),
    )
  }

  suspend fun fetchTitle(
    mediaType: String,
    tmdbId: Int,
    language: String,
  ): String? {
    if (!isConfigured) return null
    val detail = getJson<TmdbDetailResponse>(
      path = "$mediaType/$tmdbId",
      params = mapOf("language" to language),
    ) ?: return null
    return (detail.title ?: detail.name)?.trim().orEmpty()
  }

  suspend fun searchMulti(
    query: String,
    language: String,
    includePeople: Boolean = false,
  ): List<TmdbDiscoverItem> {
    if (!isConfigured || query.isBlank()) return emptyList()
    val payload = getJson<TmdbDiscoverResponse>(
      path = "search/multi",
      params = mapOf(
        "query" to query,
        "language" to language,
        "include_adult" to "false",
        "page" to "1",
      ),
    ) ?: return emptyList()
    return payload.results.filter {
      !it.adult && (it.mediaType == "movie" || it.mediaType == "tv" || (includePeople && it.mediaType == "person"))
    }
  }

  private class CountingInputStream(input: InputStream) : FilterInputStream(input) {
    var bytesRead: Int = 0
      private set

    override fun read(): Int {
      val b = super.read()
      if (b >= 0) bytesRead++
      return b
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
      val n = super.read(b, off, len)
      if (n > 0) bytesRead += n
      return n
    }
  }

  @OptIn(ExperimentalSerializationApi::class)
  private suspend inline fun <reified T> getJson(
    path: String,
    params: Map<String, String>,
  ): T? {
    val startNs = if (BuildConfig.DEBUG) System.nanoTime() else 0L
    requestCounter.recordRequest(path)
    return try {
      val response = httpClient.get("${LiveDataRules.TMDB_BASE_URL}/$path") {
        parameter("api_key", apiKey)
        params.forEach { (k, v) -> parameter(k, v) }
      }
      if (!response.status.isSuccess()) {
        val contentLength = response.headers["Content-Length"]?.toIntOrNull() ?: 0
        if (BuildConfig.DEBUG) {
          val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(0L)
          recordDebugRequest(
            path = path,
            params = params,
            status = response.status.value,
            ms = elapsedMs,
            bytes = contentLength,
          )
          runCatching { Log.w(LiveDataRules.LOG_TAG_LIVE, "TMDB $path HTTP ${response.status.value}") }
        }
        runCatching { response.bodyAsChannel().toInputStream().close() }
        return null
      }
      val (decoded, byteCount) = withContext(Dispatchers.IO) {
        CountingInputStream(response.bodyAsChannel().toInputStream()).use { stream ->
          val value = json.decodeFromStream<T>(stream)
          value to stream.bytesRead
        }
      }
      if (BuildConfig.DEBUG) {
        val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(0L)
        recordDebugRequest(
          path = path,
          params = params,
          status = response.status.value,
          ms = elapsedMs,
          bytes = byteCount,
        )
      }
      decoded
    } catch (t: Throwable) {
      if (BuildConfig.DEBUG) {
        val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(0L)
        recordDebugRequest(
          path = path,
          params = params,
          status = -1,
          ms = elapsedMs,
          bytes = 0,
        )
        val safeMsg = t.message?.let { redactRegex.replace(it, "api_key=***") } ?: t::class.simpleName
        runCatching { Log.w(LiveDataRules.LOG_TAG_LIVE, "TMDB $path failed: $safeMsg") }
      }
      null
    }
  }

  companion object {
    const val TRIM_CAST_LIMIT = 5
    const val TRIM_LOGO_LIMIT = 3
    const val TRIM_BACKDROP_LIMIT = 3
    const val TRIM_VIDEO_LIMIT = 1

    internal fun normalizeEndpointPath(path: String): String {
      val clean = path.trimStart('/')
      return clean
        .replace(Regex("^(movie|tv)/\\d+/"), "$1/{id}/")
        .replace(Regex("^(movie|tv)/\\d+$"), "$1/{id}")
        .replace(Regex("^person/\\d+/"), "person/{id}/")
        .replace(Regex("^person/\\d+$"), "person/{id}")
        .replace(Regex("^network/\\d+"), "network/{id}")
    }

    internal fun normalizePrimaryCode(language: String?): String? {
      val clean = language?.trim().orEmpty()
      if (clean.isEmpty() || clean.equals(LanguagePreferencesRules.LANG_ORIGINAL, ignoreCase = true)) return null
      if (clean.equals(LanguagePreferencesRules.LANG_GLOBAL, ignoreCase = true)) return "en"
      return clean.substringBefore('-').substringBefore('_').lowercase(Locale.US).takeIf { it.isNotBlank() }
    }

    /**
     * §11.9 Parse-time trimming:
     * - credits -> director(s) / created_by + top 5 cast by order
     * - images -> 3 best logos + 3 best textless backdrops
     * - videos -> 1 best trailer key
     * - watch/providers -> system region only
     * - aggregate_credits, translations, release_dates -> dropped (null)
     */
    fun trimDetailAtParse(
      detail: TmdbDetailResponse,
      region: String = "",
      summaryLanguage: String = "en-US",
      logoLanguage: String = "original",
      uiLanguage: String = summaryLanguage,
    ): TmdbDetailResponse {
      val summaryCode = normalizePrimaryCode(summaryLanguage) ?: detail.summaryLang
      val origCode = normalizePrimaryCode(detail.originalLanguage)
      val uiCode = normalizePrimaryCode(uiLanguage) ?: "en"
      val desiredLogoCode = when {
        logoLanguage.equals(LanguagePreferencesRules.LANG_GLOBAL, ignoreCase = true) -> "en"
        logoLanguage.equals(LanguagePreferencesRules.LANG_ORIGINAL, ignoreCase = true) ->
          origCode?.takeIf { isLatinScriptLanguage(it) } ?: "en"
        else -> normalizePrimaryCode(logoLanguage) ?: "en"
      }
      val requireLatinLogo = isLatinScriptLanguage(uiCode) || isLatinScriptLanguage(desiredLogoCode)

      val trimmedCredits = detail.credits?.let { c ->
        val cast = c.cast
          .asSequence()
          .filter { it.name.isNotBlank() }
          .sortedBy { it.order }
          .distinctBy { if (it.id > 0) "id:${it.id}" else "nm:${it.name.trim()}" }
          .take(TRIM_CAST_LIMIT)
          .toList()
        val crew = c.crew
          .asSequence()
          .filter { it.job.equals("Director", ignoreCase = true) && it.name.isNotBlank() }
          .distinctBy { if (it.id > 0) "id:${it.id}" else "nm:${it.name.trim()}" }
          .take(6)
          .toList()
        TmdbCreditsDto(cast = cast, crew = crew)
      }

      val trimmedCreatedBy = detail.createdBy
        .asSequence()
        .filter { it.name.isNotBlank() }
        .distinctBy { if (it.id > 0) "id:${it.id}" else "nm:${it.name.trim()}" }
        .toList()

      val trimmedWatchProviders = detail.watchProviders?.let { wp ->
        val normRegion = region.trim().uppercase(Locale.US)
        if (normRegion.isBlank()) {
          wp
        } else {
          TmdbWatchProvidersSection(
            results = wp.results.filterKeys { it.equals(normRegion, ignoreCase = true) },
          )
        }
      }

      val trimmedImages = detail.images?.let { img ->
        val textlessBackdrops = img.backdrops
          .asSequence()
          .filter {
            it.filePath.isNotBlank() &&
              it.iso6391.isNullOrBlank() &&
              (it.aspectRatio > LiveDataRules.BACKDROP_MIN_ASPECT_RATIO ||
                (it.aspectRatio == 0.0 && (it.height <= 0 || it.width >= it.height)))
          }
          .sortedWith(compareByDescending<TmdbImageAsset> { it.voteAverage }.thenByDescending { it.width })
          .take(TRIM_BACKDROP_LIMIT)
          .toList()

        val trimmedLogos = img.logos
          .asSequence()
          .filter { logo ->
            val iso = logo.iso6391?.trim()?.lowercase(Locale.US)
            val latinOk = !requireLatinLogo || iso.isNullOrEmpty() || iso == desiredLogoCode || iso == "en"
            logo.filePath.isNotBlank() &&
              !logo.filePath.endsWith(".svg", ignoreCase = true) &&
              (logo.aspectRatio == 0.0 || logo.aspectRatio >= LiveDataRules.CLEARLOGO_MIN_ASPECT_RATIO) &&
              latinOk
          }
          .sortedWith(
            compareBy<TmdbImageAsset> { logo ->
              when (logo.iso6391?.trim()?.lowercase(Locale.US)) {
                desiredLogoCode -> 0
                "en" -> 1
                null, "" -> 2
                else -> 3
              }
            }.thenByDescending { it.voteAverage }.thenByDescending { it.width },
          )
          .take(TRIM_LOGO_LIMIT)
          .toList()

        val textlessPosters = img.posters
          .asSequence()
          .filter {
            it.filePath.isNotBlank() &&
              it.iso6391.isNullOrBlank() &&
              (it.aspectRatio == 0.0 || it.aspectRatio < 1.0)
          }
          .sortedWith(compareByDescending<TmdbImageAsset> { it.voteAverage }.thenByDescending { it.width })
          .take(TRIM_BACKDROP_LIMIT)
          .toList()

        TmdbImagesDto(
          backdrops = textlessBackdrops,
          posters = textlessPosters,
          logos = trimmedLogos,
        )
      }

      val trimmedVideos = detail.videos?.let { vid ->
        val best = vid.results
          .asSequence()
          .filter {
            it.site.equals("YouTube", ignoreCase = true) &&
              it.key.isNotBlank() &&
              (it.type.equals("Trailer", ignoreCase = true) || it.type.equals("Teaser", ignoreCase = true))
          }
          .sortedWith(
            compareBy<TmdbVideoDto> { video ->
              val vLang = video.iso6391?.trim()?.lowercase(Locale.US)
              when {
                summaryCode != null && vLang == summaryCode -> 0
                origCode != null && vLang == origCode -> 1
                vLang == "en" -> 2
                else -> 3
              }
            }.thenBy { video ->
              when {
                video.type.equals("Trailer", ignoreCase = true) && video.official -> 0
                video.type.equals("Trailer", ignoreCase = true) -> 1
                video.type.equals("Teaser", ignoreCase = true) && video.official -> 2
                else -> 3
              }
            },
          )
          .take(TRIM_VIDEO_LIMIT)
          .toList()
        TmdbVideosDto(results = best)
      }

      return detail.copy(
        createdBy = trimmedCreatedBy,
        credits = trimmedCredits,
        aggregateCredits = null,
        watchProviders = trimmedWatchProviders,
        releaseDates = null,
        translations = null,
        images = trimmedImages,
        videos = trimmedVideos,
        summaryLang = summaryCode,
      )
    }
  }
}
