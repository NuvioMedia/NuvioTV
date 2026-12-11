package com.nuvio.tv.core.profile

import android.content.Context
import com.nuvio.tv.data.local.ProfileDataStore
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.util.Collections

class ProfileManagerActiveProfileReadyTest {

    @Test
    fun `the active profile is ready only once activeProfileId holds the persisted profile`() = runBlocking {
        // ProfileManager's flows each collect the persisted active profile on their own. Each
        // subscription gets its own flow here, in the order ProfileManager subscribes. The second one
        // feeds activeProfileId and is held, as on a cold start where its collector runs last.
        val persisted = 3
        val activeProfileIdSubscription = 1
        val released = CompletableDeferred<Unit>()
        val delivered: MutableList<CompletableDeferred<Unit>> = Collections.synchronizedList(mutableListOf())
        val profileDataStore = mockk<ProfileDataStore>(relaxed = true) {
            every { activeProfileId } answers {
                val index = delivered.size
                val done = CompletableDeferred<Unit>().also { delivered += it }
                flow {
                    if (index == activeProfileIdSubscription) released.await()
                    emit(persisted)
                    done.complete(Unit)
                }
            }
            every { profilesList } returns flowOf(emptyList())
            every { hasEverSelectedProfile } returns flowOf(true)
            every { rememberLastProfileEnabled } returns flowOf(true)
            every { confirmExitEnabled } returns flowOf(false)
            every { startupSplashEnabled } returns flowOf(true)
        }
        val manager = ProfileManager(profileDataStore, mockk(relaxed = true), emptySet(), mockk<Context>(relaxed = true))

        // Every subscription but the held one has delivered the persisted profile.
        withTimeout(5_000) {
            delivered.toList().filterIndexed { index, _ -> index != activeProfileIdSubscription }.awaitAll()
        }
        assertEquals(persisted, manager.resolvedActiveProfileId.value)
        assertEquals(1, manager.activeProfileId.value)
        assertFalse(
            "a reader that waits for readiness would capture the default profile 1",
            manager.activeProfileReady.value
        )

        released.complete(Unit)
        withTimeout(5_000) { manager.activeProfileReady.first { it } }
        assertEquals(persisted, manager.activeProfileId.value)
    }
}
