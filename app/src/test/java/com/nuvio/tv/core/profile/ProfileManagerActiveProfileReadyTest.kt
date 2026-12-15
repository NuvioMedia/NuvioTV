package com.nuvio.tv.core.profile

import com.nuvio.tv.data.local.ProfileDataStore
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ProfileManagerActiveProfileReadyTest {

    @Test
    fun `the active profile is ready only once activeProfileId holds the persisted profile`() = runTest {
        val persisted = 3
        // Hold each of ProfileManager's two persisted-active-profile subscriptions in turn.
        for (heldSubscription in 0..1) {
            val released = CompletableDeferred<Unit>()
            var subscriptions = 0
            val store = mockk<ProfileDataStore>(relaxed = true) {
                every { activeProfileId } answers {
                    val idx = subscriptions++
                    flow { if (idx == heldSubscription) released.await(); emit(persisted) }
                }
                every { profilesList } returns flowOf(emptyList())
                every { hasEverSelectedProfile } returns flowOf(true)
                every { rememberLastProfileEnabled } returns flowOf(true)
                every { confirmExitEnabled } returns flowOf(false)
                every { startupSplashEnabled } returns flowOf(true)
            }
            val manager = ProfileManager(store, mockk(relaxed = true), emptySet(), mockk(relaxed = true), StandardTestDispatcher(testScheduler))
            assertEquals(2, subscriptions)

            advanceUntilIdle()
            val resolved = manager.resolvedActiveProfileId.value
            val active = manager.activeProfileId.value
            assertTrue("exactly one holds persisted (resolved=$resolved, active=$active)", (resolved == persisted) != (active == persisted))
            assertFalse("ready before both hold persisted (resolved=$resolved, active=$active)", manager.activeProfileReady.value)

            released.complete(Unit)
            advanceUntilIdle()
            assertTrue(manager.activeProfileReady.value)
            assertEquals(persisted, manager.activeProfileId.value)
            assertEquals(persisted, manager.resolvedActiveProfileId.value)
        }
    }
}
