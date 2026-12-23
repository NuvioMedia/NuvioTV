package com.nuvio.tv

import com.nuvio.tv.domain.model.AuthState
import com.nuvio.tv.domain.model.ExperienceMode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class StartupProfileSettingsTest {
    private val account = AuthState.FullAccount("user", "test@example.org")

    @Test
    fun `first navigation snapshot uses the restored secondary mode even with a slow pull`() = runTest {
        val mode = MutableStateFlow<ExperienceMode?>(null)
        val ready = CompletableDeferred<Unit>()
        val firstMode = async {
            mode.restoreBeforeProfileSetup(2, flowOf(AuthState.Loading, account), flowOf(false), mode) { user, id ->
                assertEquals(account.session, user)
                assertEquals(2, id)
                ready.await()
                mode.value = ExperienceMode.ADVANCED
            }.first()
        }
        runCurrent()
        assertFalse(firstMode.isCompleted)
        ready.complete(Unit)
        assertEquals(ExperienceMode.ADVANCED, firstMode.await())
    }

    @Test
    fun `primary signed out and previously configured profiles do not wait for network`() = runTest {
        suspend fun checkLocal(id: Int, auth: AuthState, layout: Boolean, mode: ExperienceMode?) {
            val result = flowOf(mode).restoreBeforeProfileSetup(id, flowOf(auth), flowOf(layout), flowOf(mode)) { _, _ ->
                error("unexpected startup pull")
            }.first()
            assertEquals(mode, result)
        }
        checkLocal(1, account, false, null)
        checkLocal(2, AuthState.SignedOut, false, null)
        checkLocal(2, account, true, null)
        checkLocal(2, account, false, ExperienceMode.ESSENTIAL)
    }

    @Test
    fun `a new profile without remote preferences can choose a mode immediately`() = runTest {
        var requests = 0
        val mode = flowOf<ExperienceMode?>(null)
        assertNull(mode.restoreBeforeProfileSetup(2, flowOf(account), flowOf(false), mode) { _, _ ->
            requests++
        }.first())
        assertEquals(1, requests)
        assertEquals(0L, testScheduler.currentTime)
    }

    @Test
    fun `an unresponsive server cannot block startup indefinitely`() = runTest {
        val mode = flowOf<ExperienceMode?>(null)
        assertNull(mode.restoreBeforeProfileSetup(2, flowOf(account), flowOf(false), mode) { _, _ ->
            awaitCancellation()
        }.first())
        assertEquals(5_000L, testScheduler.currentTime)
    }
}
