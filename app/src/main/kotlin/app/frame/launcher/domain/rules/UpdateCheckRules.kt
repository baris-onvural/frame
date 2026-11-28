package app.frame.launcher.domain.rules

/**
 * §8.7 Daily GitHub release update check rules:
 * - Parses owner/repo from `BuildConfig.REPO_URL` (`github.com/owner/repo` or full HTTPS URL).
 * - Cleans release tags (`v1.1.0` -> `1.1.0`) and compares semantic versions against the installed version.
 * - Enforces at-most-daily (24 h) checking and once-per-release quiet Notice eligibility.
 */
object UpdateCheckRules {
  const val CHECK_INTERVAL_MS: Long = 24L * 60L * 60L * 1000L

  private val GITHUB_REPO_REGEX = Regex(
    pattern = """^(?:https?://)?(?:www\.)?github\.com/([A-Za-z0-9_.-]+)/([A-Za-z0-9_.-]+?)(?:\.git)?/?$""",
    option = RegexOption.IGNORE_CASE,
  )

  fun parseGitHubOwnerRepo(repoUrl: String?): Pair<String, String>? {
    val clean = repoUrl?.trim().orEmpty()
    if (clean.isEmpty()) return null
    val match = GITHUB_REPO_REGEX.matchEntire(clean) ?: return null
    val owner = match.groupValues[1].trim()
    val repo = match.groupValues[2].trim()
    if (owner.isEmpty() || repo.isEmpty()) return null
    return owner to repo
  }

  fun latestReleaseApiUrl(repoUrl: String?): String? {
    val (owner, repo) = parseGitHubOwnerRepo(repoUrl) ?: return null
    return "https://api.github.com/repos/$owner/$repo/releases/latest"
  }

  fun normalizeVersion(raw: String?): String? {
    val trimmed = raw?.trim().orEmpty()
    if (trimmed.isEmpty()) return null
    val withoutPrefix = trimmed.removePrefix("v").removePrefix("V").trim()
    if (withoutPrefix.isEmpty() || !withoutPrefix[0].isDigit()) return null
    return withoutPrefix
  }

  data class ParsedVersion(
    val numbers: List<Int>,
    val preRelease: String?,
  ) : Comparable<ParsedVersion> {
    override fun compareTo(other: ParsedVersion): Int {
      val maxLen = maxOf(numbers.size, other.numbers.size)
      for (i in 0 until maxLen) {
        val a = numbers.getOrElse(i) { 0 }
        val b = other.numbers.getOrElse(i) { 0 }
        if (a != b) return a.compareTo(b)
      }
      // A final release (no pre-release suffix) is newer than a pre-release of the same version numbers.
      return when {
        preRelease == null && other.preRelease == null -> 0
        preRelease == null -> 1
        other.preRelease == null -> -1
        else -> preRelease.compareTo(other.preRelease, ignoreCase = true)
      }
    }
  }

  fun parseVersion(raw: String?): ParsedVersion? {
    val norm = normalizeVersion(raw) ?: return null
    val withoutBuildMeta = norm.substringBefore('+')
    val corePart = withoutBuildMeta.substringBefore('-')
    val preRelease = withoutBuildMeta.substringAfter('-', missingDelimiterValue = "").takeIf { it.isNotEmpty() }
    val parts = corePart.split('.')
    if (parts.isEmpty()) return null
    val numbers = parts.map { it.toIntOrNull() ?: return null }
    return ParsedVersion(numbers = numbers, preRelease = preRelease)
  }

  fun isNewerVersion(currentVersion: String?, candidateVersion: String?): Boolean {
    val current = parseVersion(currentVersion) ?: return false
    val candidate = parseVersion(candidateVersion) ?: return false
    // Pre-release tags from GitHub (e.g. 1.1.0-rc1) are not advertised as newer than a stable release unless configured.
    if (candidate.preRelease != null) return false
    return candidate > current
  }

  fun resolveAvailableUpdate(currentVersion: String?, cachedLatestVersion: String?): String? {
    val normalizedCandidate = normalizeVersion(cachedLatestVersion) ?: return null
    return normalizedCandidate.takeIf { isNewerVersion(currentVersion, it) }
  }

  fun shouldRunDailyCheck(
    repoUrl: String?,
    lastCheckEpochMs: Long,
    nowEpochMs: Long,
    intervalMs: Long = CHECK_INTERVAL_MS,
  ): Boolean {
    if (parseGitHubOwnerRepo(repoUrl) == null) return false
    if (lastCheckEpochMs <= 0L) return true
    if (nowEpochMs < lastCheckEpochMs) return true
    return (nowEpochMs - lastCheckEpochMs) >= intervalMs
  }

  fun shouldShowQuietNotice(
    currentVersion: String?,
    availableUpdateVersion: String?,
    lastNotifiedVersion: String?,
  ): Boolean {
    val available = resolveAvailableUpdate(currentVersion, availableUpdateVersion) ?: return false
    val notified = normalizeVersion(lastNotifiedVersion)
    return available != notified
  }
}
