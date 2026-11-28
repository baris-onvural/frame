package app.frame.launcher.domain.rules

import app.frame.launcher.domain.rules.LocalImageUriRules.ResolvedProvider
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalImageUriRulesTest {

  private val own = "app.frame.launcher"
  private val publicProvider = ResolvedProvider("com.example.tvapp", exported = true, readPermission = null)

  @Test
  fun localUriDetection() {
    assertTrue(LocalImageUriRules.isLocalUri("content://com.example.tvapp.images/1"))
    assertTrue(LocalImageUriRules.isLocalUri("file:///sdcard/poster.jpg"))
    assertFalse(LocalImageUriRules.isLocalUri("https://image.tmdb.org/t/p/w780/x.jpg"))
  }

  @Test
  fun publicExportedProviderIsAllowed() {
    assertTrue(LocalImageUriRules.isContentUriAllowed("content://com.example.tvapp.images/1", publicProvider, own))
  }

  @Test
  fun fileUrisAreNeverOpened() {
    assertFalse(LocalImageUriRules.isContentUriAllowed("file:///data/data/x/poster.jpg", publicProvider, own))
  }

  @Test
  fun unresolvedNonExportedOrPermissionGuardedProvidersAreRejected() {
    val uri = "content://com.example.private/1"
    assertFalse(LocalImageUriRules.isContentUriAllowed(uri, null, own))
    assertFalse(LocalImageUriRules.isContentUriAllowed(uri, publicProvider.copy(exported = false), own))
    assertFalse(
      LocalImageUriRules.isContentUriAllowed(uri, publicProvider.copy(readPermission = "com.example.READ"), own),
    )
  }

  @Test
  fun framesOwnProvidersAreRejected() {
    assertFalse(
      LocalImageUriRules.isContentUriAllowed("content://app.frame.launcher.x/1", publicProvider.copy(packageName = own), own),
    )
  }
}
