package com.nuvio.tv.core.profile

import com.nuvio.tv.data.local.ProfileDataStore
import com.nuvio.tv.domain.model.UserProfile
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ProfileManagerActiveProfileReadyTest {

    @Test
    fun `profile selection returns only after the new ID is visible to sync`() = runTest {
        val active = MutableStateFlow(1)
        val store = mockk<ProfileDataStore>(relaxed = true) {
            every { activeProfileId } returns active
            every { profilesList } returns flowOf(listOf(UserProfile(2, "Secondary", "#123456")))
            every { hasEverSelectedProfile } returns flowOf(true)
            every { rememberLastProfileEnabled } returns flowOf(false)
            every { confirmExitEnabled } returns flowOf(false)
            every { startupSplashEnabled } returns flowOf(true)
            coEvery { setActiveProfile(2) } returns Unit
        }
        val manager = ProfileManager(
            store, mockk(relaxed = true), emptySet(), mockk(relaxed = true), StandardTestDispatcher(testScheduler)
        )
        val selection = async {
            manager.setActiveProfile(2)
            manager.activeProfileId.value
        }
        runCurrent()
        assertFalse(selection.isCompleted)
        active.value = 2
        assertEquals(2, selection.await())
    }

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
