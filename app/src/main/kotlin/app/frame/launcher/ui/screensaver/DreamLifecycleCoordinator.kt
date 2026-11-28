package app.frame.launcher.ui.screensaver

import androidx.lifecycle.Lifecycle

/**
 * Order-safe lifecycle transition helper for [FrameDreamService].
 *
 * On API 30, `DreamService.detach()` calls `onDetachedFromWindow()` before `onDreamingStopped()`.
 * Dispatches only valid forward/downward [Lifecycle.Event]s from [currentState], ignores events
 * that are no longer valid, reserves `ON_DESTROY` for [onDestroy], and releases resources once in
 * either teardown order.
 */
internal class DreamLifecycleCoordinator(
  private val currentState: () -> Lifecycle.State,
  private val dispatchEvent: (Lifecycle.Event) -> Unit,
  private val onReleaseResources: () -> Unit,
) {
  private var resourcesReleased: Boolean = false

  fun onCreate() {
    if (currentState() == Lifecycle.State.INITIALIZED) {
      dispatchEvent(Lifecycle.Event.ON_CREATE)
    }
  }

  fun onAttachedToWindow() {
    if (currentState() == Lifecycle.State.DESTROYED) return
    resourcesReleased = false
  }

  fun onDreamingStarted() {
    when (currentState()) {
      Lifecycle.State.INITIALIZED -> Unit
      Lifecycle.State.CREATED -> {
        resourcesReleased = false
        dispatchEvent(Lifecycle.Event.ON_START)
        if (currentState() == Lifecycle.State.STARTED) {
          dispatchEvent(Lifecycle.Event.ON_RESUME)
        }
      }
      Lifecycle.State.STARTED -> {
        resourcesReleased = false
        dispatchEvent(Lifecycle.Event.ON_RESUME)
      }
      Lifecycle.State.RESUMED,
      Lifecycle.State.DESTROYED,
      -> Unit
    }
  }

  fun onDreamingStopped() {
    stepDownToCreated()
    releaseResourcesIfNeeded()
  }

  fun onDetachedFromWindow() {
    stepDownToCreated()
    releaseResourcesIfNeeded()
  }

  fun onDestroy() {
    stepDownToCreated()
    releaseResourcesIfNeeded()
    val state = currentState()
    if (state != Lifecycle.State.DESTROYED && state != Lifecycle.State.INITIALIZED) {
      dispatchEvent(Lifecycle.Event.ON_DESTROY)
    }
  }

  private fun stepDownToCreated() {
    if (currentState() == Lifecycle.State.RESUMED) {
      dispatchEvent(Lifecycle.Event.ON_PAUSE)
    }
    if (currentState() == Lifecycle.State.STARTED) {
      dispatchEvent(Lifecycle.Event.ON_STOP)
    }
  }

  private fun releaseResourcesIfNeeded() {
    if (!resourcesReleased) {
      resourcesReleased = true
      onReleaseResources()
    }
  }
}
