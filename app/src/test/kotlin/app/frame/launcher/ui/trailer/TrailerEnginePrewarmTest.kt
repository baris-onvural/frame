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
  fun prewarmHtmlDefinesCallbackBeforeScriptTagAndUsesPlayerApiUrl() {
    val html = buildTrailerPrewarmHtml()
    val callback = html.indexOf("function onYouTubeIframeAPIReady")
    val tag = html.indexOf("<script src=")
    assertTrue(callback in 0 until tag)
    assertTrue(html.contains("""<script src="${TrailerPlayerSpec.IFRAME_API_URL}">"""))
    assertTrue(html.contains("${TrailerPlayerSpec.PREWARM_BRIDGE_NAME}.onApiReady()"))
  }
}
