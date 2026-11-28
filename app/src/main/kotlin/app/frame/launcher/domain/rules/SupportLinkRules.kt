package app.frame.launcher.domain.rules

/**
 * About panel support line (§8.7).
 *
 * The source is the `github:` entry of `.github/FUNDING.yml`, read at build time into
 * `BuildConfig.FUNDING_GITHUB`, the same entry that shows the repository's Sponsor button. A fork
 * without that entry shows no line; nothing is written into the app by hand.
 */
object SupportLinkRules {
  // GitHub usernames: 1–39 alphanumerics or single hyphens, not starting or ending with a hyphen.
  private val GITHUB_USER = Regex("^[A-Za-z0-9](?:[A-Za-z0-9]|-(?=[A-Za-z0-9])){0,38}$")

  /** `github.com/sponsors/<user>` for the first valid user in [fundingGithub], or null. */
  fun sponsorsDisplayUrl(fundingGithub: String?): String? {
    val first = fundingGithub.orEmpty()
      .trim()
      .removePrefix("[").removeSuffix("]")
      .split(',')
      .firstOrNull()
      ?.trim()
      ?.trim('"', '\'')
      .orEmpty()
    if (!GITHUB_USER.matches(first)) return null
    return "github.com/sponsors/$first"
  }
}
