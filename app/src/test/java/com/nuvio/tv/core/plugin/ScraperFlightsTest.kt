package com.nuvio.tv.core.plugin

import com.nuvio.tv.domain.model.LocalScraperResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class ScraperFlightsTest {
    private val flights = ScraperFlights()
    private val batch = listOf(LocalScraperResult(title = "first", url = "https://example.invalid/one"))

    @Test
    fun publishesBeforeCompletionAndReplaysToLateSubscribersWithoutDuplicatingFinal() = runTest {
        val first = CompletableDeferred<Unit>()
        val late = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val a = mutableListOf<List<LocalScraperResult>>()
        val b = mutableListOf<List<LocalScraperResult>>()
        val owner = async {
            flights.run("key", { a.add(it); first.complete(Unit) }) { publish ->
                publish(batch)
                finish.await()
                batch
            }
        }
        first.await()
        val follower = async {
            flights.run("key", { b.add(it); late.complete(Unit) }) { error("second execution") }
        }
        late.await()
        assertFalse(owner.isCompleted)
        finish.complete(Unit)
        assertEquals(batch, owner.await())
        assertEquals(batch, follower.await())
        assertEquals(listOf(batch), a)
        assertEquals(a, b)
    }

    @Test
    fun emptyFinalRetractsTheSnapshotAndCancellationReleasesTheKey() = runTest {
        val received = CompletableDeferred<Unit>()
        val seen = mutableListOf<List<LocalScraperResult>>()
        flights.run("key", { seen.add(it); received.complete(Unit) }) { publish ->
            publish(batch)
            received.await()
            emptyList()
        }
        assertEquals(listOf(batch, emptyList()), seen)

        val started = CompletableDeferred<Unit>()
        val cancelled = async {
            flights.run("key", null) {
                started.complete(Unit)
                kotlinx.coroutines.awaitCancellation()
            }
        }
        started.await()
        cancelled.cancelAndJoin()
        assertEquals(batch, flights.run("key", null) { batch })
    }
}
