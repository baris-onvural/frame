package app.frame.launcher.ui.trailer

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TrailerEnginePrewarmTest {
  @Test
  fun prewarmNeverStartsWhileBusy() {
    val gate = TrailerPrewarmGate()
    assertFalse(gate.tryStart(idle = false))
    assertFalse(gate.hasStarted)
  }

  @Test
  fun prewarmStartsOncePerProcessWhenIdle() {
    val gate = TrailerPrewarmGate()
    assertTrue(gate.tryStart(idle = true))
    assertTrue(gate.hasStarted)
    assertFalse(gate.tryStart(idle = true))
  }

  @Test
  fun busyThenIdleStillStartsOnce() {
    val gate = TrailerPrewarmGate()
    assertFalse(gate.tryStart(idle = false))
    assertTrue(gate.tryStart(idle = true))
    assertFalse(gate.tryStart(idle = true))
  }

  @Test
  fun prewarmDefersUnderMemoryPressureAndRunsWhenHealthy() {
    val gate = TrailerPrewarmGate()
    assertFalse(gate.tryStart(idle = true, memoryHealthy = false))
    assertFalse(gate.hasStarted)
    assertTrue(gate.tryStart(idle = true, memoryHealthy = true))
    assertTrue(gate.hasStarted)
    assertFalse(gate.tryStart(idle = true, memoryHealthy = true))
  }

  @Test
  fun prewarmReArmsAfterScreenOnWake() {
    val gate = TrailerPrewarmGate()
    assertTrue(gate.needsPrewarm(lastWakeOrStartMs = 100L))
    assertTrue(gate.tryStart(idle = true, memoryHealthy = true, nowMs = 200L, lastWakeOrStartMs = 100L))
    assertFalse(gate.needsPrewarm(lastWakeOrStartMs = 100L))
    assertFalse(gate.tryStart(idle = true, memoryHealthy = true, nowMs = 300L, lastWakeOrStartMs = 100L))

    // Screen-on after previous prewarm re-arms once
    assertTrue(gate.needsPrewarm(lastWakeOrStartMs = 500L))
    assertTrue(gate.tryStart(idle = true, memoryHealthy = true, nowMs = 600L, lastWakeOrStartMs = 500L))
    assertFalse(gate.needsPrewarm(lastWakeOrStartMs = 500L))
    assertFalse(gate.tryStart(idle = true, memoryHealthy = true, nowMs = 700L, lastWakeOrStartMs = 500L))
  }

  @Test
  fun prewarmHtmlDefinesCallbackBeforeScriptTagAndUsesPlayerApiUrl() {
    val html = buildTrailerPrewarmHtml()
    val callback = html.indexOf("function onYouTubeIframeAPIReady")
    val tag = html.indexOf("<script src=")
    assertTrue(callback in 0 until tag)
    assertTrue(html.contains("""<script src="${TrailerPlayerSpec.IFRAME_API_URL}">"""))
    assertTrue(html.contains("${TrailerPlayerSpec.PREWARM_BRIDGE_NAME}.onApiReady()"))
  }
}
