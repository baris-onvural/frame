package app.frame.launcher.domain.rules

import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LogoAnalyzerInFlightTest {

  @Test
  fun immediateCompletion_doesNotThrowRecursiveUpdateAndCleansUpMap() = runBlocking {
    val inFlight = ConcurrentHashMap<String, Deferred<String?>>()
    // Unconfined executes up to the first suspension synchronously, so a non-suspending block
    // finishes before computeIfAbsent returns — reproducing the Recursive update crash on old code.
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    val result = runInFlightKey(inFlight, scope, "banner:com.example") { "ok" }

    assertEquals("ok", result)
    assertTrue(inFlight.isEmpty())
  }

  @Test
  fun cachedPath_secondCallAfterImmediateCompletionReRunsOrReturnsCleanly() = runBlocking {
    val inFlight = ConcurrentHashMap<String, Deferred<String?>>()
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    val cache = ConcurrentHashMap<String, String>()

    suspend fun getOrCompute(key: String): String? {
      cache[key]?.let { return it }
      return runInFlightKey(inFlight, scope, "tmdb:$key") {
        cache[key]?.let { return@runInFlightKey it }
        "profile-$key".also { cache[key] = it }
      }
    }

    assertEquals("profile-1", getOrCompute("1"))
    assertEquals("profile-1", getOrCompute("1"))
    assertTrue(inFlight.isEmpty())
  }

  @Test
  fun cancelledCaller_doesNotAbortSharedWorkOrPoisonWaiters() = runBlocking {
    val inFlight = ConcurrentHashMap<String, Deferred<String?>>()
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val gate = CompletableDeferred<Unit>()

    val callerA = async {
      runInFlightKey(inFlight, scope, "shared") {
        gate.await()
        "decoded"
      }
    }
    val callerB = async {
      runInFlightKey(inFlight, scope, "shared") {
        gate.await()
        "decoded"
      }
    }

    // Wait until the shared deferred is registered in inFlight.
    while (!inFlight.containsKey("shared")) {
      kotlinx.coroutines.yield()
    }

    callerA.cancelAndJoin()
    gate.complete(Unit)

    assertEquals("decoded", callerB.await())
    assertTrue(inFlight.isEmpty())
  }
}
