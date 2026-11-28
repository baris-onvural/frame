package app.frame.launcher.data

import android.content.Context
import android.net.Uri
import app.frame.launcher.domain.rules.LocalImageUriRules

/** Reads a local (`content://`) image only when [LocalImageUriRules] allows it; otherwise null. */
object LocalImageSource {

  fun readBytes(context: Context, uri: String): ByteArray? {
    val parsed = Uri.parse(uri)
    val provider = parsed.authority?.let { authority ->
      runCatching { context.packageManager.resolveContentProvider(authority, 0) }.getOrNull()
    }?.let { info ->
      LocalImageUriRules.ResolvedProvider(
        packageName = info.packageName,
        exported = info.exported,
        readPermission = info.readPermission,
      )
    }
    if (!LocalImageUriRules.isContentUriAllowed(uri, provider, context.packageName)) return null
    return context.contentResolver.openInputStream(parsed)?.use { it.readBytes() }
  }
}
