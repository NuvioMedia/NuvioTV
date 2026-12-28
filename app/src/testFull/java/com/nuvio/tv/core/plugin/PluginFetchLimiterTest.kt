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
    fun headerWatchdogStopsAfterHeadersAndDoesNotCutOffTheBody() {
        okhttp3.mockwebserver.MockWebServer().use { server ->
            server.enqueue(okhttp3.mockwebserver.MockResponse().setBody("data")
                .setBodyDelay(600, java.util.concurrent.TimeUnit.MILLISECONDS))
            server.enqueue(okhttp3.mockwebserver.MockResponse()
                .setHeadersDelay(1, java.util.concurrent.TimeUnit.SECONDS).setBody("late"))
            val client = okhttp3.OkHttpClient.Builder()
                .addNetworkInterceptor { chain -> chain.awaitResponseHeaders(300) }.build()
            val request = okhttp3.Request.Builder().url(server.url("/")).build()
            client.newCall(request).execute().use { assertEquals("data", it.body.string()) }
            val late = client.newCall(request)
            org.junit.Assert.assertThrows(java.io.IOException::class.java) {
                late.execute().use { it.body.string() }
            }
            assertEquals(true, late.isCanceled())
        }
    }

    @Test
    fun busyScansShortenOnlySafeReadsOnFastNetworks() {
        val budget = PluginConnectBudget { 0L }
        val get = okhttp3.Request.Builder().url("https://a.invalid/").build()
        val head = get.newBuilder().head().build()
        val post = get.newBuilder().post(okhttp3.FormBody.Builder().build()).build()
        assertEquals(0, budget.headerWaitMs(get, 10))
        repeat(30) { budget.connected(80_000_000) }
        assertEquals(0, budget.headerWaitMs(get, 7))
        assertEquals(0, budget.headerWaitMs(post, 10))
        assertEquals(10_000, budget.headerWaitMs(get, 10))
        assertEquals(10_000, budget.headerWaitMs(head, 8))
        assertEquals(900, budget.timeoutMs(Long.MAX_VALUE, get, busy = true))
        assertEquals(1_500, budget.timeoutMs(Long.MAX_VALUE, get))
        budget.connected(800_000_000)
        assertEquals(0, budget.headerWaitMs(get, 10))
        assertEquals(4_800, budget.timeoutMs(Long.MAX_VALUE, get, busy = true))
    }

    @Test
    fun connectTimeoutOnlyShortensRetriesToTheSameOriginOnAFastNetwork() {
        var now = 0L
        val budget = PluginConnectBudget { now }
        val remaining = 60_000_000_000L
        repeat(30) { budget.connected(80_000_000) }
        val a = okhttp3.Request.Builder().url("https://a.invalid/path").build()
        val b = a.newBuilder().url("https://b.invalid/").build()
        val otherPort = a.newBuilder().url("https://a.invalid:8888/").build()
        val call = okhttp3.OkHttpClient().newCall(a)
        val address = java.net.InetSocketAddress.createUnresolved("a.invalid", 443)
        val timeout = java.net.SocketTimeoutException()
        val listener = budget.listener()
        listener.connectStart(call, address, java.net.Proxy.NO_PROXY)
        listener.callFailed(call, timeout)
        assertEquals(750, budget.timeoutMs(remaining, a))
        assertEquals(400, budget.timeoutMs(remaining, a, busy = true))
        assertEquals(1_500, budget.timeoutMs(remaining, b))
        assertEquals(1_500, budget.timeoutMs(remaining, otherPort))
        now += 46_000_000_000L
        assertEquals(1_500, budget.timeoutMs(remaining, a))
        listener.connectStart(call, address, java.net.Proxy.NO_PROXY)
        listener.callFailed(call, timeout)
        listener.connectStart(call, address, java.net.Proxy.NO_PROXY)
        listener.secureConnectStart(call)
        listener.callFailed(call, timeout)
        assertEquals(1_500, budget.timeoutMs(remaining, a))
    }

    @Test
    fun cancelledCallsAndSlowNetworksKeepTheNormalBudget() {
        val budget = PluginConnectBudget { 0L }
        val remaining = 60_000_000_000L
        repeat(30) { budget.connected(80_000_000) }
        val client = okhttp3.OkHttpClient()
        val request = okhttp3.Request.Builder().url("https://a.invalid/path").build()
        val address = java.net.InetSocketAddress.createUnresolved("a.invalid", 443)
        fun fail(cancelled: Boolean) {
            val call = client.newCall(request)
            val listener = budget.listener()
            listener.connectStart(call, address, java.net.Proxy.NO_PROXY)
            if (cancelled) call.cancel()
            listener.callFailed(call, java.net.SocketTimeoutException())
        }
        fail(cancelled = true)
        assertEquals(1_500, budget.timeoutMs(remaining, request))
        fail(cancelled = false)
        val sameOrigin = request.newBuilder().url("https://a.invalid/other").build()
        assertEquals(750, budget.timeoutMs(remaining, sameOrigin))
        budget.connected(500_000_000)
        assertEquals(3_000, budget.timeoutMs(remaining, sameOrigin))
    }

    @Test
    fun tcpBudgetRespondsToLatencyAndReservesTimeForFallback() {
        var now = 0L
        val budget = PluginConnectBudget { now }
        val minute = 60_000_000_000L
        assertEquals(6_000, budget.timeoutMs(minute))
        repeat(20) { budget.connected(80_000_000) }
        assertEquals(1_500, budget.timeoutMs(minute))
        budget.connected(1_500_000_000)
        assertEquals(9_000, budget.timeoutMs(minute))
        assertEquals(2_500, budget.timeoutMs(5_000_000_000L))
        assertEquals(1_000, budget.timeoutMs(-1))
        budget.connected(minute)
        assertEquals(30_000, budget.timeoutMs(minute))
        now = minute + 1
        assertEquals(6_000, budget.timeoutMs(minute))
    }

    @Test
    fun `each pressure signal needs sustained samples and two cool samples to recover`() {
        val signals = listOf(
            PluginFetchLimiter.Sample(3_600, 0, 40, 50),
            PluginFetchLimiter.Sample(0, 250, 40, 50),
            PluginFetchLimiter.Sample(0, 0, 90, 50),
            PluginFetchLimiter.Sample(0, 0, 40, 5)
        )
        for (signal in signals) {
            var now = 0L
            var reads = 0
            var sample = PluginFetchLimiter.Sample(0, 0, 40, 50)
            val pressure = PluginFetchLimiter.Pressure({ now }, 4) {
                reads++
                sample
            }
            fun tick(delta: PluginFetchLimiter.Sample): Int {
                now += 1_000
                sample = PluginFetchLimiter.Sample(
                    sample.cpuMs + delta.cpuMs, sample.gcMs + delta.gcMs, delta.heapPct, delta.availablePct
                )
                pressure.refresh()
                return pressure.limit
            }
            repeat(50) { pressure.refresh() }
            assertEquals(1, reads)
            val cool = PluginFetchLimiter.Sample(0, 0, 40, 50)
            assertEquals(16, tick(signal))
            assertEquals(16, tick(cool))
            assertEquals(16, tick(signal))
            assertEquals(12, tick(signal))
            assertEquals(12, tick(cool))
            assertEquals(12, tick(PluginFetchLimiter.Sample(0, 0, 80, 50)))
            assertEquals(12, tick(cool))
            assertEquals(16, tick(cool))
        }
    }

    @Test
    fun `lowering the quota preserves active work and recovery fills all free slots`() = runTest {
        var now = 0L
        val pressure = PluginFetchLimiter.Pressure({ now }, 4) {
            PluginFetchLimiter.Sample(0, 0, if (now <= 2_000) 90 else 40, 50)
        }
        val limiter = PluginFetchLimiter(pressure)
        val gate = CompletableDeferred<Unit>()
        val entered = mutableListOf<Int>()
        fun request(id: Int) = launch(start = CoroutineStart.UNDISPATCHED) {
            limiter.Provider().withPermit {
                entered += id
                gate.await()
            }
        }
        val running = List(16) { request(it) }
        now = 1_000
        request(16)
        now = 2_000
        (17..21).forEach { request(it) }
        assertEquals(12, pressure.limit)
        assertEquals(16, running.count { it.isActive })
        running.take(4).forEach { it.cancelAndJoin() }
        runCurrent()
        assertEquals((0..15).toList(), entered)
        now = 3_000
        running[4].cancelAndJoin()
        runCurrent()
        assertEquals((0..16).toList(), entered)
        now = 4_000
        running[5].cancelAndJoin()
        runCurrent()
        assertEquals(16, pressure.limit)
        assertEquals((0..21).toList(), entered)
        gate.complete(Unit)
    }

    @Test
    fun `pressure caps a lone burst at six and unavailable counters cannot stall a handoff`() = runTest {
        var now = 0L
        val pressure = PluginFetchLimiter.Pressure({ now }, 4) {
            check(now < 3_000)
            PluginFetchLimiter.Sample(0, 0, 90, 50)
        }
        repeat(3) {
            now = it * 1_000L
            pressure.refresh()
        }
        val provider = PluginFetchLimiter(pressure).Provider()
        val gate = CompletableDeferred<Unit>()
        val entered = mutableListOf<Int>()
        val requests = List(7) { id ->
            launch {
                provider.withPermit {
                    entered += id
                    gate.await()
                }
            }
        }
        runCurrent()
        assertEquals((0..5).toList(), entered)
        now = 3_000
        requests.first().cancelAndJoin()
        runCurrent()
        assertEquals((0..6).toList(), entered)
        gate.complete(Unit)
    }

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
