package com.nuvio.tv.core.plugin

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PluginFetchLimiterTest {
    @Test
    fun `the next free slot favors a first request then a light provider over a busy one`() = runTest {
        val limiter = PluginFetchLimiter()
        val light = limiter.Provider()
        light.withPermit { }
        val busy = List(4) { limiter.Provider() }
        val gate = CompletableDeferred<Unit>()
        val order = mutableListOf<String>()
        val running = busy.flatMap { provider ->
            List(4) { launch { provider.withPermit { gate.await() } } }
        }
        launch { busy.first().withPermit { order += "busy" } }
        launch { light.withPermit { order += "light" } }
        launch { limiter.Provider().withPermit { order += "new" } }
        runCurrent()
        assertEquals(emptyList<String>(), order)

        running.first().cancelAndJoin()
        runCurrent()
        assertEquals(listOf("new", "light", "busy"), order)
        gate.complete(Unit)
    }

    @Test
    fun `cancellation before and after a handoff leaves all eight idle provider slots usable`() = runTest {
        val provider = PluginFetchLimiter().Provider()
        val gate = CompletableDeferred<Unit>()
        val started = mutableListOf<Int>()
        fun request(id: Int) = launch(start = CoroutineStart.UNDISPATCHED) {
            provider.withPermit {
                started += id
                gate.await()
            }
        }
        lateinit var handoff: Job
        provider.withPermit {
            repeat(7) { request(it) }
            request(7).cancelAndJoin()
            handoff = request(8)
            request(9)
            assertEquals((0..6).toList(), started)
        }
        // The permit has been reserved for 8 but its continuation has not run.
        handoff.cancelAndJoin()
        runCurrent()
        assertEquals((0..6).toList() + 9, started)
        gate.complete(Unit)
    }

    @Test
    fun `a waiting fifth request starts when traffic falls below the threshold`() = runTest {
        val limiter = PluginFetchLimiter()
        val gate = CompletableDeferred<Unit>()
        val providers = List(3) { limiter.Provider() }
        val running = providers.flatMap { source ->
            List(4) { launch { source.withPermit { gate.await() } } }
        }
        runCurrent()
        var entered = false
        launch { providers.last().withPermit { entered = true } }
        runCurrent()
        assertEquals(false, entered)
        running.first().cancelAndJoin()
        runCurrent()
        assertEquals(true, entered)
        gate.complete(Unit)
    }
}
