import java.util.Properties

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.compose.compiler)
  alias(libs.plugins.kotlin.serialization)
}

val hasGoogleServicesJson: Boolean = file("google-services.json").isFile
if (hasGoogleServicesJson) {
  apply(plugin = libs.plugins.google.services.get().pluginId)
  apply(plugin = libs.plugins.firebase.crashlytics.get().pluginId)
  apply(plugin = libs.plugins.firebase.perf.get().pluginId)
}

val localProps = Properties().apply {
  val file = rootProject.file("local.properties")
  if (file.isFile) {
    file.inputStream().use { load(it) }
  }
}
fun escapeBuildConfigString(raw: String?): String = (raw ?: "")
  .trim()
  .trim('"')
  .replace("\\", "\\\\")
  .replace("\"", "\\\"")

val tmdbApiKey: String = escapeBuildConfigString(localProps.getProperty("TMDB_API_KEY"))
val releaseTmdbApiKey: String = escapeBuildConfigString(localProps.getProperty("RELEASE_TMDB_API_KEY"))
val traktClientId: String = escapeBuildConfigString(localProps.getProperty("TRAKT_CLIENT_ID"))
val traktClientSecret: String = escapeBuildConfigString(localProps.getProperty("TRAKT_CLIENT_SECRET"))
val frameRepoUrl: String = escapeBuildConfigString(providers.gradleProperty("frame.repoUrl").orNull)
// About panel support line: the `github:` entry of .github/FUNDING.yml (the same file that shows the
// repository's Sponsor button), so a fork without one shows no line. Parsed in SupportLinkRules.
val fundingGithub: String = escapeBuildConfigString(
  rootProject.file(".github/FUNDING.yml").takeIf { it.isFile }?.readLines()
    ?.firstOrNull { it.trimStart().startsWith("github:") }
    ?.substringAfter("github:")
    ?.substringBefore("#"),
)

val signingProps = Properties().apply {
  val defaultFile = File(System.getProperty("user.home"), ".android/frame-signing/keystore.properties")
  val customPath = localProps.getProperty("RELEASE_SIGNING_PROPERTIES")?.trim()
  val targetFile = if (!customPath.isNullOrEmpty()) File(customPath) else defaultFile
  if (targetFile.isFile) {
    targetFile.inputStream().use { load(it) }
  }
}
val releaseStoreFile: File? = (localProps.getProperty("RELEASE_STORE_FILE") ?: signingProps.getProperty("storeFile"))
  ?.trim()
  ?.takeIf { it.isNotEmpty() }
  ?.let(::File)
  ?.takeIf { it.isFile }
val releaseStorePassword: String? = (localProps.getProperty("RELEASE_STORE_PASSWORD") ?: signingProps.getProperty("storePassword"))?.trim()
val releaseKeyAlias: String? = (localProps.getProperty("RELEASE_KEY_ALIAS") ?: signingProps.getProperty("keyAlias"))?.trim()
val releaseKeyPassword: String? = (localProps.getProperty("RELEASE_KEY_PASSWORD") ?: signingProps.getProperty("keyPassword"))?.trim()
val hasReleaseSigning: Boolean = releaseStoreFile != null &&
  !releaseStorePassword.isNullOrEmpty() &&
  !releaseKeyAlias.isNullOrEmpty() &&
  !releaseKeyPassword.isNullOrEmpty()

val resDir = file("src/main/res")
val langFolderRegex = Regex("^values-([a-z]{2,3})(?:-r([A-Z]{2}))?$")
val discoveredExtraLangs = resDir.listFiles()
  ?.filter { it.isDirectory && file("${it.path}/strings.xml").isFile }
  ?.mapNotNull { dir ->
    val m = langFolderRegex.matchEntire(dir.name) ?: return@mapNotNull null
    val lang = m.groupValues[1]
    val region = m.groupValues[2]
    if (region.isNotEmpty()) "$lang-$region" else lang
  }
  ?.filter { it != "en" }
  ?.sorted()
  ?: emptyList()
val supportedLanguages: List<String> = buildList {
  if (file("${resDir.path}/values/strings.xml").isFile) add("en")
  addAll(discoveredExtraLangs)
}.ifEmpty { listOf("en") }

abstract class GenerateLocalesConfigTask : DefaultTask() {
  @get:Input
  abstract val locales: ListProperty<String>

  @get:OutputDirectory
  abstract val outputDir: DirectoryProperty

  @TaskAction
  fun generate() {
    val xmlDir = outputDir.get().asFile.resolve("xml")
    xmlDir.mkdirs()
    val entries = locales.get().joinToString("\n") { tag ->
      "    <locale android:name=\"$tag\" />"
    }
    xmlDir.resolve("locales_config.xml").writeText(
      "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n" +
        "<locale-config xmlns:android=\"http://schemas.android.com/apk/res/android\">\n" +
        "$entries\n" +
        "</locale-config>\n",
      Charsets.UTF_8,
    )
  }
}

val generateLocalesConfig = tasks.register<GenerateLocalesConfigTask>("generateLocalesConfig") {
  locales.set(supportedLanguages)
}

androidComponents {
  onVariants { variant ->
    variant.sources.res?.addGeneratedSourceDirectory(
      generateLocalesConfig,
      GenerateLocalesConfigTask::outputDir,
    )
  }
}

android {
  namespace = "app.frame.launcher"
  compileSdk = 37

  defaultConfig {
    applicationId = "app.frame.launcher"
    minSdk = 30
    targetSdk = 35
    versionCode = 5
    versionName = "1.1.0"

    ndk {
      abiFilters += listOf("armeabi-v7a", "arm64-v8a")
    }

    buildConfigField("Boolean", "MEASURE_CMDS", "false")
    buildConfigField("String", "TMDB_API_KEY", "\"$tmdbApiKey\"")
    buildConfigField("String", "TRAKT_CLIENT_ID", "\"$traktClientId\"")
    buildConfigField("String", "TRAKT_CLIENT_SECRET", "\"$traktClientSecret\"")
    buildConfigField("String", "REPO_URL", "\"$frameRepoUrl\"")
    buildConfigField("String", "FUNDING_GITHUB", "\"$fundingGithub\"")
    buildConfigField("String", "SUPPORTED_LANGUAGES", "\"${supportedLanguages.joinToString(",")}\"")
  }

  signingConfigs {
    if (hasReleaseSigning) {
      create("release") {
        storeFile = releaseStoreFile
        storePassword = releaseStorePassword
        keyAlias = releaseKeyAlias
        keyPassword = releaseKeyPassword
      }
    }
  }

  buildTypes {
    release {
      isMinifyEnabled = true
      isShrinkResources = true
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
      if (hasReleaseSigning) {
        signingConfig = signingConfigs.getByName("release")
      }
      // Public release builds use a dedicated TMDB key separate from local debug builds
      buildConfigField("String", "TMDB_API_KEY", "\"$releaseTmdbApiKey\"")
      // Section 8: disable measurement commands in release builds
      buildConfigField("Boolean", "MEASURE_CMDS", "false")
      // Device-code login needs no client secret, and a public APK cannot keep one: never ship it
      buildConfigField("String", "TRAKT_CLIENT_SECRET", "\"\"")
    }
  }

  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
  }

  buildFeatures {
    compose = true
    aidl = false
    buildConfig = true
    shaders = false
  }

  packaging {
    resources {
      excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
  }
}

kotlin {
  jvmToolchain(17)
}

dependencies {
  val composeBom = platform(libs.androidx.compose.bom)
  implementation(composeBom)

  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.fragment)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.viewmodel.compose)
  implementation(libs.androidx.activity.compose)

  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.foundation)
  implementation(libs.androidx.compose.ui.tooling.preview)
  implementation(libs.androidx.tv.material)
  implementation(libs.androidx.tvprovider)
  implementation(libs.androidx.datastore.preferences)
  implementation(libs.androidx.work.runtime.ktx)
  implementation(libs.kotlinx.coroutines.android)
  implementation(libs.kotlinx.serialization.json)
  implementation(libs.coil.compose)
  implementation(libs.coil.network.ktor3)
  implementation(libs.coil.svg)
  implementation(libs.ktor.client.android)
  implementation(libs.ktor.client.content.negotiation)
  implementation(libs.ktor.serialization.kotlinx.json)
  implementation(libs.zxing.core)

  implementation(platform(libs.firebase.bom))
  implementation(libs.firebase.crashlytics)
  implementation(libs.firebase.analytics)
  implementation(libs.firebase.perf)

  debugImplementation(libs.androidx.compose.ui.tooling)
  testImplementation("junit:junit:4.13.2")
}

val verifyReleaseConfig = tasks.register("verifyReleaseConfig") {
  // Plain values captured at configuration time: the configuration cache cannot serialize
  // references to the build script object from inside doLast.
  val signingConfigured = hasReleaseSigning
  val releaseKeyMissing = releaseTmdbApiKey.isEmpty()
  val googleServicesMissing = !hasGoogleServicesJson
  doLast {
    if (!signingConfigured) {
      throw GradleException(
        "Release signing keystore is missing. Configure ~/.android/frame-signing/keystore.properties " +
          "(or RELEASE_STORE_FILE, RELEASE_STORE_PASSWORD, RELEASE_KEY_ALIAS, RELEASE_KEY_PASSWORD in local.properties). " +
          "Release builds refuse to fall back to debug signing.",
      )
    }
    if (releaseKeyMissing) {
      throw GradleException(
        "RELEASE_TMDB_API_KEY is missing in local.properties. " +
          "Public release builds require a dedicated RELEASE_TMDB_API_KEY separate from debug TMDB_API_KEY.",
      )
    }
    if (googleServicesMissing) {
      throw GradleException(
        "app/google-services.json is missing. " +
          "Public release builds require Firebase configuration for Crashlytics, Performance, and Analytics.",
      )
    }
  }
}

tasks.matching {
  it.name in setOf("generateReleaseBuildConfig", "packageRelease", "assembleRelease", "bundleRelease")
}.configureEach {
  dependsOn(verifyReleaseConfig)
}

// Setup Platforms step assets (DESIGN_SYSTEM.md 8.12): ./gradlew bundlePlatformLogos regenerates app/src/main/assets/platform_logos
apply(from = rootProject.file("scripts/bundle-platform-logos.gradle.kts"))
// Bundled genre table (DESIGN_SYSTEM.md 8.12.3 & 11.2): ./gradlew bundleGenres regenerates app/src/main/assets/genres.json
apply(from = rootProject.file("scripts/bundle-genres.gradle.kts"))
// Bundled region provider snapshot (DESIGN_SYSTEM.md 8.12.2 & 11.2): ./gradlew bundleRegions regenerates app/src/main/assets/regions.json
apply(from = rootProject.file("scripts/bundle-regions.gradle.kts"))
