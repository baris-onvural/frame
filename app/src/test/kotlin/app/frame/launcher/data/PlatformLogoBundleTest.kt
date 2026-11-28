package app.frame.launcher.data

import app.frame.launcher.data.model.ProviderMapFile
import java.io.File
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlatformLogoBundleTest {

  private fun assetFile(relative: String): File {
    val candidates = listOf(File("src/main/assets/$relative"), File("app/src/main/assets/$relative"))
    return candidates.firstOrNull { it.isFile } ?: error("Could not locate $relative from ${File(".").absolutePath}")
  }

  @Test
  fun manifestMapsTmdbPathsWithOrWithoutLeadingSlash() {
    val raw = """{"logos":[{"id":"netflix","logoPath":"/abc.png","file":"abc.png","width":10,"height":5}]}"""
    val index = PlatformLogoBundle.parseManifest(raw)
    assertEquals("abc.png", index[PlatformLogoBundle.normalize("abc.png")])
    assertEquals("abc.png", index[PlatformLogoBundle.normalize("/abc.png")])
    assertNull(index[PlatformLogoBundle.normalize("other.png")])
  }

  @Test
  fun brokenManifestIsEmptyNotACrash() {
    assertTrue(PlatformLogoBundle.parseManifest("not json").isEmpty())
  }

  @Test
  fun everyPlatformTheSetupCanListIsBundled() {
    val providers = Json { ignoreUnknownKeys = true }
      .decodeFromString<ProviderMapFile>(assetFile("provider_map.json").readText())
      .providers
    val index = PlatformLogoBundle.parseManifest(assetFile("platform_logos/manifest.json").readText())
    val listable = providers.filter { it.isSetupPlatform && it.hasLogo }
    assertTrue(listable.isNotEmpty())
    for (entry in listable) {
      val file = index[PlatformLogoBundle.normalize(entry.logoPath!!)]
      assertTrue("${entry.id} is missing from platform_logos/manifest.json", file != null)
      assertTrue("${entry.id}: $file is not on disk", assetFile("platform_logos/$file").length() > 0L)
    }
  }
}
