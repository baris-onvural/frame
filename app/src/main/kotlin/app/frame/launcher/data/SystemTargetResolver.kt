package app.frame.launcher.data

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.annotation.StringRes
import androidx.compose.ui.graphics.vector.ImageVector
import app.frame.launcher.R
import app.frame.launcher.ui.icons.FrameIcons

enum class SystemBandAction {
  APPS,
  SETTINGS,
  NETWORK,
  INPUTS,
  FILES,
  FRAME,
}

sealed interface SystemTarget {
  data object InternalApps : SystemTarget
  data object InternalFrame : SystemTarget
  data class ActivityTarget(val intent: Intent) : SystemTarget
  data class ServiceTarget(val intent: Intent) : SystemTarget
}

data class SystemBandItem(
  val action: SystemBandAction,
  @param:StringRes val labelRes: Int,
  val icon: ImageVector,
  val target: SystemTarget,
  val debugDescription: String,
)

/**
 * §8.7 Resolves System Band items on the device.
 * Rule: "Never show a broken item" — items whose target cannot be resolved are omitted.
 */
class SystemTargetResolver(private val context: Context) {

  fun resolveAll(): List<SystemBandItem> {
    val pm = context.packageManager

    // 2. Settings
    val settings = resolveFirstActivity(
      pm,
      listOf(Intent(Settings.ACTION_SETTINGS)),
    )?.let { (intent, desc) ->
      SystemBandItem(
        action = SystemBandAction.SETTINGS,
        labelRes = R.string.system_settings,
        icon = FrameIcons.Settings,
        target = SystemTarget.ActivityTarget(intent),
        debugDescription = desc,
      )
    }

    // 3. Network
    val network = resolveFirstActivity(
      pm,
      listOf(
        Intent(Settings.ACTION_WIFI_SETTINGS),
        Intent(Settings.ACTION_WIRELESS_SETTINGS),
      ),
    )?.let { (intent, desc) ->
      SystemBandItem(
        action = SystemBandAction.NETWORK,
        labelRes = R.string.system_network,
        icon = FrameIcons.Network,
        target = SystemTarget.ActivityTarget(intent),
        debugDescription = desc,
      )
    }

    // 4. Inputs (order: TV_INPUT_SETTINGS -> known OEM input pickers -> HDMI-CEC)
    val inputs = resolveInputs(pm)?.let { (target, desc) ->
      SystemBandItem(
        action = SystemBandAction.INPUTS,
        labelRes = R.string.system_inputs,
        icon = FrameIcons.Inputs,
        target = target,
        debugDescription = desc,
      )
    }

    // 5. Files
    val files = resolveFileManager(pm)?.let { (intent, desc) ->
      SystemBandItem(
        action = SystemBandAction.FILES,
        labelRes = R.string.system_files,
        icon = FrameIcons.Files,
        target = SystemTarget.ActivityTarget(intent),
        debugDescription = desc,
      )
    }

    return assembleSystemBandItems(
      settings = settings,
      network = network,
      inputs = inputs,
      files = files,
    )
  }

  fun launch(item: SystemBandItem): Boolean {
    return when (val target = item.target) {
      SystemTarget.InternalApps, SystemTarget.InternalFrame -> true
      is SystemTarget.ActivityTarget -> runCatching {
        context.startActivity(target.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
      }.getOrDefault(false)
      is SystemTarget.ServiceTarget -> runCatching {
        context.startService(target.intent) != null
      }.getOrDefault(false)
    }
  }

  fun registerPackageObserver(onChanged: () -> Unit): () -> Unit {
    val filter = IntentFilter().apply {
      addAction(Intent.ACTION_PACKAGE_ADDED)
      addAction(Intent.ACTION_PACKAGE_REMOVED)
      addAction(Intent.ACTION_PACKAGE_REPLACED)
      addDataScheme("package")
    }
    val receiver = object : BroadcastReceiver() {
      override fun onReceive(context: Context?, intent: Intent?) {
        onChanged()
      }
    }
    context.registerReceiver(receiver, filter)
    return {
      runCatching { context.unregisterReceiver(receiver) }
    }
  }

  private fun resolveInputs(pm: PackageManager): Pair<SystemTarget, String>? {
    // 1) Standard Android TV Inputs settings
    resolveFirstActivity(pm, listOf(Intent("android.settings.TV_INPUT_SETTINGS")))?.let {
      return SystemTarget.ActivityTarget(it.first) to it.second
    }

    // 2) Known OEM input picker actions (e.g. TCL ShowWindowService)
    val knownInputActions = listOf(
      Intent("com.android.tv.action.INPUT_PICKER"),
      Intent("android.tv.action.INPUT_PICKER"),
    )
    resolveFirstActivity(pm, knownInputActions)?.let {
      return SystemTarget.ActivityTarget(it.first) to it.second
    }

    val knownInputServices = listOf(
      Intent("com.tcl.insrc.SHOW_WINDOW").setClassName(
        "com.tcl.tv",
        "com.tcl.sourcemenu.insrc.ShowWindowService",
      ),
    )
    for (svcIntent in knownInputServices) {
      val info = pm.resolveService(svcIntent, PackageManager.MATCH_DEFAULT_ONLY)
      if (info?.serviceInfo?.exported == true) {
        return SystemTarget.ServiceTarget(svcIntent) to "Service:${info.serviceInfo.packageName}/${info.serviceInfo.name}"
      }
    }

    // 3) HDMI-CEC input settings
    val cecCandidates = listOf(
      Intent().setComponent(
        ComponentName(
          "com.android.tv.settings",
          "com.android.tv.settings.accessories.InputControlActivity",
        ),
      ),
      Intent().setComponent(
        ComponentName(
          "com.android.tv.settings",
          "com.android.tv.settings.device.hdmi.HdmiActivity",
        ),
      ),
    )
    resolveFirstActivity(pm, cecCandidates)?.let {
      return SystemTarget.ActivityTarget(it.first) to it.second
    }

    return null
  }

  private fun resolveFileManager(pm: PackageManager): Pair<Intent, String>? {
    val preferredPackages = listOf(
      "com.alphainventor.filemanager",
      "com.lonelycatgames.Xplore",
      "com.estrongs.android.pop",
      "com.mixplorer",
      "dev.dworks.apps.anexplorer",
      "com.google.android.documentsui",
      "com.android.documentsui",
    )
    for (pkg in preferredPackages) {
      val launch = pm.getLeanbackLaunchIntentForPackage(pkg) ?: pm.getLaunchIntentForPackage(pkg)
      if (launch != null) {
        return launch to "Package:$pkg"
      }
    }

    // General fallback: look for a file manager among Leanback/Launcher apps
    val queries = listOf(
      Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER),
      Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),
    )
    for (q in queries) {
      val resolved = pm.queryIntentActivities(q, 0)
      for (r in resolved) {
        val pkg = r.activityInfo?.packageName ?: continue
        val lower = pkg.lowercase()
        if ("filemanager" in lower || "file_manager" in lower || "explorer" in lower) {
          val launch = pm.getLeanbackLaunchIntentForPackage(pkg) ?: pm.getLaunchIntentForPackage(pkg)
          if (launch != null) return launch to "Discovered:$pkg"
        }
      }
    }

    return null
  }

  private fun resolveFirstActivity(
    pm: PackageManager,
    candidates: List<Intent>,
  ): Pair<Intent, String>? {
    for (candidate in candidates) {
      val info = pm.resolveActivity(candidate, PackageManager.MATCH_DEFAULT_ONLY)
      val act = info?.activityInfo
      if (act != null && act.exported) {
        return candidate to "${act.packageName}/${act.name}"
      }
    }
    return null
  }

  internal companion object {
    internal fun assembleSystemBandItems(
      settings: SystemBandItem?,
      network: SystemBandItem?,
      inputs: SystemBandItem?,
      files: SystemBandItem?,
    ): List<SystemBandItem> {
      val out = ArrayList<SystemBandItem>(6)
      // 1. Apps (§8.11 in-Frame hidden apps drawer)
      out.add(
        SystemBandItem(
          action = SystemBandAction.APPS,
          labelRes = R.string.system_apps,
          icon = FrameIcons.AppsOutline,
          target = SystemTarget.InternalApps,
          debugDescription = "Frame::AppsScreen (§8.11)",
        ),
      )
      if (settings != null) out.add(settings)
      if (network != null) out.add(network)
      if (inputs != null) out.add(inputs)
      if (files != null) out.add(files)
      // 6. Frame (§8.7 internal Frame panel / About — always last and always resolvable)
      out.add(
        SystemBandItem(
          action = SystemBandAction.FRAME,
          labelRes = R.string.system_frame,
          icon = FrameIcons.Settings,
          target = SystemTarget.InternalFrame,
          debugDescription = "Frame::FramePanel (§8.7)",
        ),
      )
      return out
    }
  }
}
