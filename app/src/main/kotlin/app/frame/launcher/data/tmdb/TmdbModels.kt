package app.frame.launcher.data.tmdb

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class TmdbDiscoverResponse(
  val page: Int = 1,
  val results: List<TmdbDiscoverItem> = emptyList(),
  @SerialName("total_pages") val totalPages: Int = 1,
  @SerialName("total_results") val totalResults: Int = 0,
)

@Serializable
data class TmdbDiscoverItem(
  val id: Int,
  @SerialName("media_type") val mediaType: String? = null,
  val title: String? = null,
  val name: String? = null,
  @SerialName("original_title") val originalTitle: String? = null,
  @SerialName("original_name") val originalName: String? = null,
  @SerialName("original_language") val originalLanguage: String? = null,
  val overview: String? = null,
  @SerialName("release_date") val releaseDate: String? = null,
  @SerialName("first_air_date") val firstAirDate: String? = null,
  @SerialName("backdrop_path") val backdropPath: String? = null,
  @SerialName("poster_path") val posterPath: String? = null,
  @SerialName("profile_path") val profilePath: String? = null,
  @SerialName("known_for_department") val knownForDepartment: String? = null,
  @SerialName("genre_ids") val genreIds: List<Int> = emptyList(),
  @SerialName("vote_count") val voteCount: Int = 0,
  val popularity: Double = 0.0,
  @SerialName("origin_country") val originCountry: List<String> = emptyList(),
  val adult: Boolean = false,
  val character: String? = null,
  @SerialName("episode_count") val episodeCount: Int? = null,
)

@Serializable
data class TmdbWatchProvidersListResponse(
  val results: List<TmdbWatchProviderListItem> = emptyList(),
)

@Serializable
data class TmdbWatchProviderListItem(
  @SerialName("provider_id") val providerId: Int,
  @SerialName("provider_name") val providerName: String = "",
  @SerialName("logo_path") val logoPath: String? = null,
  @SerialName("display_priority") val displayPriority: Int = Int.MAX_VALUE,
  @SerialName("display_priorities") val displayPriorities: Map<String, Int> = emptyMap(),
)

@Serializable
data class TmdbGenreListResponse(
  val genres: List<TmdbGenreDto> = emptyList(),
)

@Serializable
data class TmdbGenreDto(
  val id: Int,
  val name: String = "",
)

@Serializable
data class TmdbCountryDto(
  @SerialName("iso_3166_1") val iso31661: String = "",
)

@Serializable
data class TmdbImageAsset(
  @SerialName("file_path") val filePath: String = "",
  @SerialName("iso_639_1") val iso6391: String? = null,
  @SerialName("aspect_ratio") val aspectRatio: Double = 0.0,
  val width: Int = 0,
  val height: Int = 0,
  @SerialName("vote_average") val voteAverage: Double = 0.0,
)

@Serializable
data class TmdbImagesDto(
  val backdrops: List<TmdbImageAsset> = emptyList(),
  val posters: List<TmdbImageAsset> = emptyList(),
  val logos: List<TmdbImageAsset> = emptyList(),
)

@Serializable
data class TmdbVideoDto(
  val key: String = "",
  val site: String = "",
  val type: String = "",
  val official: Boolean = false,
  @SerialName("iso_639_1") val iso6391: String? = null,
)

@Serializable
data class TmdbVideosDto(
  val results: List<TmdbVideoDto> = emptyList(),
)

@Serializable
data class TmdbProviderRef(
  @SerialName("provider_id") val providerId: Int,
  @SerialName("provider_name") val providerName: String = "",
  @SerialName("display_priority") val displayPriority: Int = Int.MAX_VALUE,
)

@Serializable
data class TmdbCountryWatchProviders(
  val link: String? = null,
  val flatrate: List<TmdbProviderRef> = emptyList(),
  val free: List<TmdbProviderRef> = emptyList(),
  val ads: List<TmdbProviderRef> = emptyList(),
)

@Serializable
data class TmdbWatchProvidersSection(
  val results: Map<String, TmdbCountryWatchProviders> = emptyMap(),
)

@Serializable
data class TmdbTranslationData(
  val title: String? = null,
  val name: String? = null,
  val overview: String? = null,
)

@Serializable
data class TmdbTranslationEntry(
  @SerialName("iso_639_1") val iso6391: String = "",
  @SerialName("iso_3166_1") val iso31661: String = "",
  val data: TmdbTranslationData = TmdbTranslationData(),
)

@Serializable
data class TmdbTranslationsSection(
  val translations: List<TmdbTranslationEntry> = emptyList(),
)

@Serializable
data class TmdbCastMemberDto(
  val id: Int = 0,
  val name: String = "",
  val order: Int = Int.MAX_VALUE,
  @SerialName("profile_path") val profilePath: String? = null,
)

@Serializable
data class TmdbCrewMemberDto(
  val id: Int = 0,
  val name: String = "",
  val job: String = "",
  val department: String = "",
  @SerialName("profile_path") val profilePath: String? = null,
)

@Serializable
data class TmdbCreditsDto(
  val cast: List<TmdbCastMemberDto> = emptyList(),
  val crew: List<TmdbCrewMemberDto> = emptyList(),
)

@Serializable
data class TmdbCreatorDto(
  val id: Int = 0,
  val name: String = "",
  @SerialName("profile_path") val profilePath: String? = null,
)

@Serializable
data class TmdbPersonCrewCreditItem(
  val id: Int,
  @SerialName("media_type") val mediaType: String? = null,
  val title: String? = null,
  val name: String? = null,
  @SerialName("original_title") val originalTitle: String? = null,
  @SerialName("original_name") val originalName: String? = null,
  @SerialName("original_language") val originalLanguage: String? = null,
  val overview: String? = null,
  @SerialName("release_date") val releaseDate: String? = null,
  @SerialName("first_air_date") val firstAirDate: String? = null,
  @SerialName("backdrop_path") val backdropPath: String? = null,
  @SerialName("poster_path") val posterPath: String? = null,
  @SerialName("profile_path") val profilePath: String? = null,
  @SerialName("known_for_department") val knownForDepartment: String? = null,
  @SerialName("genre_ids") val genreIds: List<Int> = emptyList(),
  @SerialName("vote_count") val voteCount: Int = 0,
  val popularity: Double = 0.0,
  @SerialName("origin_country") val originCountry: List<String> = emptyList(),
  val adult: Boolean = false,
  val job: String? = null,
  val department: String? = null,
  @SerialName("episode_count") val episodeCount: Int? = null,
) {
  fun toDiscoverItem(): TmdbDiscoverItem = TmdbDiscoverItem(
    id = id,
    mediaType = mediaType,
    title = title,
    name = name,
    originalTitle = originalTitle,
    originalName = originalName,
    originalLanguage = originalLanguage,
    overview = overview,
    releaseDate = releaseDate,
    firstAirDate = firstAirDate,
    backdropPath = backdropPath,
    posterPath = posterPath,
    genreIds = genreIds,
    voteCount = voteCount,
    popularity = popularity,
    originCountry = originCountry,
    adult = adult,
  )
}

@Serializable
data class TmdbPersonCombinedCreditsResponse(
  val cast: List<TmdbDiscoverItem> = emptyList(),
  val crew: List<TmdbPersonCrewCreditItem> = emptyList(),
)

@Serializable
data class TmdbReleaseDateEntryDto(
  @SerialName("release_date") val releaseDate: String = "",
  val type: Int = 0,
  @SerialName("iso_639_1") val iso6391: String? = null,
)

@Serializable
data class TmdbCountryReleaseDatesDto(
  @SerialName("iso_3166_1") val iso31661: String = "",
  @SerialName("release_dates") val releaseDates: List<TmdbReleaseDateEntryDto> = emptyList(),
)

@Serializable
data class TmdbReleaseDatesSection(
  val results: List<TmdbCountryReleaseDatesDto> = emptyList(),
)

@Serializable
data class TmdbSeasonDto(
  val id: Int = 0,
  @SerialName("season_number") val seasonNumber: Int = 0,
  @SerialName("air_date") val airDate: String? = null,
  @SerialName("episode_count") val episodeCount: Int = 0,
  val name: String = "",
)

@Serializable
data class TmdbNamedIdDto(
  val id: Int = 0,
  val name: String = "",
)

@Serializable
data class TmdbDetailResponse(
  val id: Int,
  val title: String? = null,
  val name: String? = null,
  @SerialName("original_title") val originalTitle: String? = null,
  @SerialName("original_name") val originalName: String? = null,
  @SerialName("original_language") val originalLanguage: String? = null,
  val overview: String? = null,
  val tagline: String? = null,
  @SerialName("release_date") val releaseDate: String? = null,
  @SerialName("first_air_date") val firstAirDate: String? = null,
  val runtime: Int? = null,
  @SerialName("episode_run_time") val episodeRunTime: List<Int> = emptyList(),
  @SerialName("number_of_seasons") val numberOfSeasons: Int? = null,
  @SerialName("number_of_episodes") val numberOfEpisodes: Int? = null,
  @SerialName("backdrop_path") val backdropPath: String? = null,
  @SerialName("poster_path") val posterPath: String? = null,
  val popularity: Double = 0.0,
  val genres: List<TmdbGenreDto> = emptyList(),
  val networks: List<TmdbNamedIdDto> = emptyList(),
  @SerialName("production_companies") val productionCompanies: List<TmdbNamedIdDto> = emptyList(),
  @SerialName("origin_country") val originCountry: List<String> = emptyList(),
  @SerialName("production_countries") val productionCountries: List<TmdbCountryDto> = emptyList(),
  @SerialName("created_by") val createdBy: List<TmdbCreatorDto> = emptyList(),
  val seasons: List<TmdbSeasonDto> = emptyList(),
  val adult: Boolean = false,
  val images: TmdbImagesDto? = null,
  val videos: TmdbVideosDto? = null,
  @SerialName("watch/providers") val watchProviders: TmdbWatchProvidersSection? = null,
  @SerialName("release_dates") val releaseDates: TmdbReleaseDatesSection? = null,
  val translations: TmdbTranslationsSection? = null,
  val credits: TmdbCreditsDto? = null,
  @SerialName("aggregate_credits") val aggregateCredits: TmdbCreditsDto? = null,
  @SerialName("resolved_english_title") val resolvedEnglishTitle: String? = null,
  @SerialName("resolved_english_overview") val resolvedEnglishOverview: String? = null,
  @SerialName("resolved_title") val resolvedTitle: String? = null,
  @SerialName("resolved_title_lang") val resolvedTitleLang: String? = null,
  @SerialName("summary_lang") val summaryLang: String? = null,
)
