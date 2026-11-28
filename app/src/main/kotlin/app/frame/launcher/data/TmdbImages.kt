package app.frame.launcher.data

/**
 * TMDB image CDN URL builder.
 */
object TmdbImages {
  private const val BASE_URL = "https://image.tmdb.org/t/p"

  fun url(path: String, size: String = "original"): String {
    if (path.startsWith("http://") || path.startsWith("https://")) return path
    val cleanPath = if (path.startsWith('/')) path else "/$path"
    return "$BASE_URL/$size$cleanPath"
  }
}
