package app.frame.launcher.domain.rules

/**
 * Which local image URIs Frame will open.
 *
 * Poster and thumbnail URIs in Watch Next / preview channel records are written by other apps.
 * Opening them with Frame's own identity must never reach data the publishing app could not read
 * itself (confused deputy). The rule is computed from the resolved provider, never from a list of
 * package names:
 * - `file://` is never opened (other apps cannot share files that way on Android 11+).
 * - `content://` is opened only when the provider is exported, needs no read permission, and does
 *   not belong to Frame — i.e. any app on the device could read the same bytes.
 */
object LocalImageUriRules {

  /** True for URIs that must be read through [isContentUriAllowed] instead of HTTP. */
  fun isLocalUri(uri: String): Boolean =
    uri.startsWith("content://") || uri.startsWith("file://")

  fun isContentUriAllowed(
    uri: String,
    provider: ResolvedProvider?,
    ownPackage: String,
  ): Boolean {
    if (!uri.startsWith("content://")) return false
    if (provider == null) return false
    if (provider.packageName == ownPackage) return false
    if (!provider.exported) return false
    return provider.readPermission.isNullOrBlank()
  }

  data class ResolvedProvider(
    val packageName: String,
    val exported: Boolean,
    val readPermission: String?,
  )
}
