package app.frame.launcher.ui.screensaver

import androidx.lifecycle.Lifecycle
import org.junit.Assert.assertEquals
import org.junit.Test

class DreamLifecycleCoordinatorTest {

  private class StrictLifecycleHarness {
    var state: Lifecycle.State = Lifecycle.State.INITIALIZED
      private set
    val events = mutableListOf<Lifecycle.Event>()
    var releaseCount: Int = 0
      private set

    val coordinator = DreamLifecycleCoordinator(
      currentState = { state },
      dispatchEvent = ::handleEvent,
      onReleaseResources = { releaseCount++ },
    )

    private fun handleEvent(event: Lifecycle.Event) {
      check(state != Lifecycle.State.DESTROYED) {
        "State is 'DESTROYED' and cannot handle $event"
      }
      val next = when (event) {
        Lifecycle.Event.ON_CREATE -> {
          check(state == Lifecycle.State.INITIALIZED) { "Invalid ON_CREATE from $state" }
          Lifecycle.State.CREATED
        }
        Lifecycle.Event.ON_START -> {
          check(state == Lifecycle.State.CREATED) { "Invalid ON_START from $state" }
          Lifecycle.State.STARTED
        }
        Lifecycle.Event.ON_RESUME -> {
          check(state == Lifecycle.State.STARTED) { "Invalid ON_RESUME from $state" }
          Lifecycle.State.RESUMED
        }
        Lifecycle.Event.ON_PAUSE -> {
          check(state == Lifecycle.State.RESUMED) { "Invalid ON_PAUSE from $state" }
          Lifecycle.State.STARTED
        }
        Lifecycle.Event.ON_STOP -> {
          check(state == Lifecycle.State.STARTED) { "Invalid ON_STOP from $state" }
          Lifecycle.State.CREATED
        }
        Lifecycle.Event.ON_DESTROY -> {
          check(state == Lifecycle.State.CREATED) { "Invalid ON_DESTROY from $state" }
          Lifecycle.State.DESTROYED
        }
        Lifecycle.Event.ON_ANY -> error("Unexpected ON_ANY")
      }
      events += event
      state = next
    }
  }

  @Test
  fun stoppedBeforeDetached_followsLifecycleAndReleasesOnce() {
    val h = StrictLifecycleHarness()

    h.coordinator.onCreate()
    h.coordinator.onAttachedToWindow()
    h.coordinator.onDreamingStarted()
    h.coordinator.onDreamingStopped()
    assertEquals(Lifecycle.State.CREATED, h.state)
    assertEquals(1, h.releaseCount)

    h.coordinator.onDetachedFromWindow()
    assertEquals(Lifecycle.State.CREATED, h.state)
    assertEquals(1, h.releaseCount)

    h.coordinator.onDestroy()
    assertEquals(Lifecycle.State.DESTROYED, h.state)
    assertEquals(1, h.releaseCount)
    assertEquals(
      listOf(
        Lifecycle.Event.ON_CREATE,
        Lifecycle.Event.ON_START,
        Lifecycle.Event.ON_RESUME,
        Lifecycle.Event.ON_PAUSE,
        Lifecycle.Event.ON_STOP,
        Lifecycle.Event.ON_DESTROY,
      ),
      h.events,
    )
  }

  @Test
  fun detachedBeforeStopped_api30Order_doesNotCrashAndReleasesOnce() {
    val h = StrictLifecycleHarness()

    h.coordinator.onCreate()
    h.coordinator.onAttachedToWindow()
    h.coordinator.onDreamingStarted()
    h.coordinator.onDetachedFromWindow()
    assertEquals(Lifecycle.State.CREATED, h.state)
    assertEquals(1, h.releaseCount)

    h.coordinator.onDreamingStopped()
    assertEquals(Lifecycle.State.CREATED, h.state)
    assertEquals(1, h.releaseCount)

    h.coordinator.onDestroy()
    assertEquals(Lifecycle.State.DESTROYED, h.state)
    assertEquals(1, h.releaseCount)
    assertEquals(
      listOf(
        Lifecycle.Event.ON_CREATE,
        Lifecycle.Event.ON_START,
        Lifecycle.Event.ON_RESUME,
        Lifecycle.Event.ON_PAUSE,
        Lifecycle.Event.ON_STOP,
        Lifecycle.Event.ON_DESTROY,
      ),
      h.events,
    )
  }

  @Test
  fun earlyDetachAndEventsAfterDestroyAreIgnoredSafely() {
    val h = StrictLifecycleHarness()

    h.coordinator.onCreate()
    h.coordinator.onAttachedToWindow()
    h.coordinator.onDetachedFromWindow()
    h.coordinator.onDreamingStopped()
    h.coordinator.onDestroy()

    // Duplicate/out-of-order calls after DESTROYED are ignored.
    h.coordinator.onCreate()
    h.coordinator.onAttachedToWindow()
    h.coordinator.onDreamingStarted()
    h.coordinator.onDreamingStopped()
    h.coordinator.onDetachedFromWindow()
    h.coordinator.onDestroy()

    assertEquals(Lifecycle.State.DESTROYED, h.state)
    assertEquals(1, h.releaseCount)
    assertEquals(listOf(Lifecycle.Event.ON_CREATE, Lifecycle.Event.ON_DESTROY), h.events)
  }

  @Test
  fun destroyDirectlyFromResumed_stepsDownAndReleasesBeforeDestroy() {
    val h = StrictLifecycleHarness()

    h.coordinator.onCreate()
    h.coordinator.onAttachedToWindow()
    h.coordinator.onDreamingStarted()
    h.coordinator.onDestroy()

    assertEquals(Lifecycle.State.DESTROYED, h.state)
    assertEquals(1, h.releaseCount)
    assertEquals(
      listOf(
        Lifecycle.Event.ON_CREATE,
        Lifecycle.Event.ON_START,
        Lifecycle.Event.ON_RESUME,
        Lifecycle.Event.ON_PAUSE,
        Lifecycle.Event.ON_STOP,
        Lifecycle.Event.ON_DESTROY,
      ),
      h.events,
    )
  }
}
