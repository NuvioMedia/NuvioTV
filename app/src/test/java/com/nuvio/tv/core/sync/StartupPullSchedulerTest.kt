package com.nuvio.tv.core.sync

import com.nuvio.tv.domain.model.AccountSession
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class StartupPullSchedulerTest {
    private val primary = StartupPull(AccountSession("user", 1), 1, force = true, includeProfileSettings = true)
    private val secondary = primary.copy(profileId = 2)

    @Test
    fun `a quick selection runs as soon as the primary pull finishes without another trigger`() = runTest {
        val release = CompletableDeferred<Unit>()
        val calls = mutableListOf<Int>()
        val scheduler = StartupPullScheduler(this) {
            calls += it.profileId
            if (it.profileId == 1) release.await()
            true
        }
        scheduler.enqueue(primary.copy(force = false))
        runCurrent()
        scheduler.enqueue(secondary)
        runCurrent()
        assertEquals(listOf(1), calls)
        assertTrue(scheduler.isBusy)
        release.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf(1, 2), calls)
        assertFalse(scheduler.isBusy)
    }

    @Test
    fun `repeat auth for the running account does not queue a stale profile`() = runTest {
        val calls = mutableListOf<StartupPull>()
        val scheduler = StartupPullScheduler(this, activeProfileIdFor = { 1 }) {
            calls += it
            true
        }
        scheduler.enqueue(primary)
        scheduler.enqueue(secondary.copy(force = false))
        advanceUntilIdle()
        assertEquals(listOf(primary), calls)
    }

    @Test
    fun `a refresh retries the same key only when the running pull could not finish`() = runTest {
        for (success in listOf(false, true)) {
            val calls = mutableListOf<StartupPull>()
            val scheduler = StartupPullScheduler(this) { calls += it; success }
            scheduler.enqueue(primary)
            scheduler.enqueue(primary.copy(force = false))
            advanceUntilIdle()
            assertEquals(if (success) 1 else 2, calls.size)
        }
    }

    @Test
    fun `a same-user login in a new session cannot be covered by the previous pull`() = runTest {
        val next = primary.copy(session = primary.session.copy(generation = 2), force = false)
        val calls = mutableListOf<StartupPull>()
        val scheduler = StartupPullScheduler(this) { calls.add(it) }
        scheduler.enqueue(primary)
        scheduler.enqueue(next)
        advanceUntilIdle()
        assertEquals(listOf(primary, next), calls)
    }

    @Test
    fun `a pending selection takes precedence over an automatic profile change`() = runTest {
        val selection = primary.copy(includeProfileSettings = false)
        val calls = mutableListOf<StartupPull>()
        val scheduler = StartupPullScheduler(this, activeProfileIdFor = { primary.profileId }) {
            calls += it
            it.profileId == primary.profileId
        }
        scheduler.enqueue(secondary)
        scheduler.enqueue(selection)
        advanceUntilIdle()
        assertEquals(listOf(secondary, selection), calls)
    }

    @Test
    fun `the last profile wins and a duplicate does not drop its settings request`() = runTest {
        val calls = mutableListOf<StartupPull>()
        val scheduler = StartupPullScheduler(this) { calls.add(it) }
        scheduler.enqueue(primary)
        scheduler.enqueue(secondary)
        scheduler.enqueue(primary.copy(profileId = 3))
        scheduler.enqueue(primary.copy(profileId = 3, includeProfileSettings = false))
        advanceUntilIdle()
        assertEquals(listOf(primary, primary.copy(profileId = 3)), calls)
    }

    @Test
    fun `a successful pull covers duplicate requests but a later switch still runs`() = runTest {
        val calls = mutableListOf<StartupPull>()
        val scheduler = StartupPullScheduler(this) { calls.add(it) }
        scheduler.enqueue(primary)
        scheduler.enqueue(primary)
        advanceUntilIdle()
        scheduler.enqueue(secondary)
        advanceUntilIdle()
        assertEquals(listOf(primary, secondary), calls)
    }

    @Test
    fun `a failed or incomplete pull does not swallow a pending settings request`() = runTest {
        for (first in listOf(primary, primary.copy(includeProfileSettings = false))) {
            val calls = mutableListOf<StartupPull>()
            val scheduler = StartupPullScheduler(this) {
                calls += it
                it != primary || calls.size > 1
            }
            scheduler.enqueue(first)
            scheduler.enqueue(primary)
            advanceUntilIdle()
            assertEquals(listOf(first, primary), calls)
        }
    }

    @Test
    fun `sign out discards queued work and old completion cannot clear the next session`() = runTest {
        val calls = mutableListOf<StartupPull>()
        val scheduler = StartupPullScheduler(this) {
            calls += it
            if (it == primary) awaitCancellation()
            true
        }
        scheduler.enqueue(primary)
        runCurrent()
        scheduler.enqueue(secondary)
        scheduler.cancel()
        val next = primary.copy(session = AccountSession("new", 2))
        scheduler.enqueue(next)
        scheduler.enqueue(next.copy(profileId = 2))
        advanceUntilIdle()
        assertEquals(listOf(primary, next, next.copy(profileId = 2)), calls)
        assertFalse(scheduler.isBusy)
    }
}
