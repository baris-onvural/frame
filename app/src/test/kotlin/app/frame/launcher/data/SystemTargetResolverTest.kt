package app.frame.launcher.data

import app.frame.launcher.R
import app.frame.launcher.ui.icons.FrameIcons
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SystemTargetResolverTest {

  private fun stubItem(action: SystemBandAction, labelRes: Int): SystemBandItem = SystemBandItem(
    action = action,
    labelRes = labelRes,
    icon = FrameIcons.Settings,
    target = SystemTarget.InternalApps,
    debugDescription = "stub:$action",
  )

  @Test
  fun frameIsAlwaysPresentAndLastWhenExternalTargetsDoNotResolve() {
    val items = SystemTargetResolver.assembleSystemBandItems(
      settings = null,
      network = null,
      inputs = null,
      files = null,
    )

    assertEquals(listOf(SystemBandAction.APPS, SystemBandAction.FRAME), items.map { it.action })
    val frame = items.last()
    assertEquals(SystemBandAction.FRAME, frame.action)
    assertEquals(R.string.system_frame, frame.labelRes)
    assertEquals(SystemTarget.InternalFrame, frame.target)
  }

  @Test
  fun frameIsLastWhenAllExternalTargetsResolve() {
    val items = SystemTargetResolver.assembleSystemBandItems(
      settings = stubItem(SystemBandAction.SETTINGS, R.string.system_settings),
      network = stubItem(SystemBandAction.NETWORK, R.string.system_network),
      inputs = stubItem(SystemBandAction.INPUTS, R.string.system_inputs),
      files = stubItem(SystemBandAction.FILES, R.string.system_files),
    )

    assertEquals(
      listOf(
        SystemBandAction.APPS,
        SystemBandAction.SETTINGS,
        SystemBandAction.NETWORK,
        SystemBandAction.INPUTS,
        SystemBandAction.FILES,
        SystemBandAction.FRAME,
      ),
      items.map { it.action },
    )
    assertTrue(items.any { it.action == SystemBandAction.FRAME })
    assertEquals(SystemBandAction.FRAME, items.last().action)
    assertEquals(SystemTarget.InternalFrame, items.last().target)
  }
}
