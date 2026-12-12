package com.nuvio.tv.data.mediaserver

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class ServerRepositoryProfileStateTest {

    @Test
    fun `a connection looked up for a profile is never another profile's while profiles load`() {
        val provider = FakeServerProvider()
        val persistence = MemoryServerPersistence()
        val connection = fakeServerRepository(provider, "cshared").second
        val scope = CoroutineScope(Dispatchers.Unconfined)
        // Both profiles share the connection id; only profile 2 imports watch state.
        for (pid in listOf(1, 2)) {
            ServerRepository(persistence, listOf(provider), scope, initialProfileId = pid)
                .store(connection.copy(importWatchState = pid == 2), token = "token")
        }
        val repository = ServerRepository(persistence, listOf(provider), scope, initialProfileId = 1).apply { ensureLoaded() }
        val switchesDone = AtomicBoolean(false)
        val wrongProfile = AtomicInteger()
        val lookups = AtomicInteger()

        val switcher = thread(name = "profile-switcher") {
            repeat(20_000) { repository.selectProfile(2); repository.selectProfile(1) }
            switchesDone.set(true)
        }
        while (!switchesDone.get() && wrongProfile.get() == 0) {
            val found = repository.connection(connection.id, profileId = 2)
            lookups.incrementAndGet()
            if (found != null && !found.importWatchState) wrongProfile.incrementAndGet()
        }
        switcher.join()

        assertEquals("wrong profile lookups (of ${lookups.get()})", 0, wrongProfile.get())
    }
}
