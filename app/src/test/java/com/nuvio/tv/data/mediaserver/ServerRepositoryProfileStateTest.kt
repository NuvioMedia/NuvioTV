package com.nuvio.tv.data.mediaserver

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class ServerRepositoryProfileStateTest {

    /**
     * Two threads, no timing: one switches the loaded profile back and forth while the other looks the
     * shared connection id up for profile 2. Each lookup must get profile 2's own connection or nothing,
     * never profile 1's. A lookup that reads the connections and the loaded profile separately can pair
     * them across a load. The race has no hook to hold it open, so the switches are repeated.
     */
    @Test
    fun `a connection looked up for a profile is never another profile's while profiles load`() {
        val provider = FakeServerProvider()
        val persistence = MemoryServerPersistence()
        val connection = ServerConnection(
            id = "cshared",
            providerId = provider.id,
            name = "Box",
            address = "https://fake.example",
            remoteServerId = "server-1",
            remoteUserId = "user-1",
            userName = "viewer",
            credentialRef = "kcshared",
            libraries = listOf(FakeServerProvider.MOVIE_LIBRARY, FakeServerProvider.SERIES_LIBRARY)
        )
        // Both profiles store a server under the same id; only profile 2 imports its watch state.
        for (profileId in listOf(1, 2)) {
            ServerRepository(persistence, listOf(provider), CoroutineScope(Dispatchers.Unconfined), initialProfileId = profileId)
                .store(connection.copy(importWatchState = profileId == 2), token = "token")
        }
        val repository = ServerRepository(persistence, listOf(provider), CoroutineScope(Dispatchers.Unconfined), initialProfileId = 1)
        repository.ensureLoaded()
        val switchesDone = AtomicBoolean(false)
        val wrongProfile = AtomicInteger()
        val lookups = AtomicInteger()

        val switcher = thread(name = "profile-switcher") {
            repeat(SWITCHES) {
                repository.selectProfile(2)
                repository.selectProfile(1)
            }
            switchesDone.set(true)
        }
        while (!switchesDone.get() && wrongProfile.get() == 0) {
            val found = repository.connection(connection.id, profileId = 2)
            lookups.incrementAndGet()
            if (found != null && !found.importWatchState) wrongProfile.incrementAndGet()
        }
        switcher.join()

        assertEquals("lookups for profile 2 that returned profile 1's connection (of ${lookups.get()})", 0, wrongProfile.get())
    }

    private companion object {
        const val SWITCHES = 20_000
    }
}
