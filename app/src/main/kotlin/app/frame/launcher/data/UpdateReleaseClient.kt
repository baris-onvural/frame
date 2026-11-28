package app.frame.launcher.data

import app.frame.launcher.BuildConfig
import app.frame.launcher.domain.rules.UpdateCheckRules
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.isSuccess
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
internal data class GitHubLatestReleaseDto(
  @SerialName("tag_name")
  val tagName: String? = null,
  val draft: Boolean = false,
  val prerelease: Boolean = false,
)

/**
 * §8.7 Daily GitHub release checker.
 * Queries `https://api.github.com/repos/{owner}/{repo}/releases/latest` at most once per 24 h
 * when `REPO_URL` points to a GitHub repository. Never downloads or installs APKs.
 */
class UpdateReleaseClient(
  private val httpClient: HttpClient,
  private val repoUrlProvider: () -> String = { BuildConfig.REPO_URL },
) {
  private val json = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
  }

  suspend fun fetchLatestStableTag(repoUrl: String = repoUrlProvider()): String? {
    val apiUrl = UpdateCheckRules.latestReleaseApiUrl(repoUrl) ?: return null
    return try {
      val response = httpClient.get(apiUrl) {
        header(HttpHeaders.Accept, "application/vnd.github+json")
        header(HttpHeaders.UserAgent, "FrameLauncher/${BuildConfig.VERSION_NAME}")
      }
      if (!response.status.isSuccess()) return null
      val dto = json.decodeFromString<GitHubLatestReleaseDto>(response.bodyAsText())
      if (dto.draft || dto.prerelease) return null
      UpdateCheckRules.normalizeVersion(dto.tagName)
    } catch (_: Throwable) {
      null
    }
  }
}
