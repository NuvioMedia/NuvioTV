package com.nuvio.tv.data.simkl

import com.nuvio.tv.core.tracking.TrackingRefreshIntent
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Test

class SimklLibraryServiceTest {

    @Test
    fun `items and membership flows emit cached projection and trigger async refresh`() = runBlocking {
        val snapshot = SimklSyncSnapshot(
            entries = listOf(
                SimklLibraryEntry(
                    mediaType = SimklMediaType.SHOWS,
                    status = SimklListStatus.PLAN_TO_WATCH,
                    show = SimklMedia(
                        title = "Cached Series",
                        year = 2026,
                        ids = buildJsonObject {
                            put("simkl", 100L)
                            put("imdb", "tt7654321")
                        }
                    )
                )
            )
        )
        val projection = MutableStateFlow(SimklSnapshotProjection.create(snapshot))
        val syncRepository = mockk<SimklSyncRepository> {
            every { this@mockk.projection } returns projection
            every { state } returns MutableStateFlow(SimklSyncState(hasLoaded = true, snapshot = snapshot))
            every { refreshAsync(any()) } just Runs
            coEvery { refresh(any()) } coAnswers { awaitCancellation() }
        }
        val authStorage = mockk<SimklAuthStorage> {
            every { state } returns MutableStateFlow(SimklAuthState())
        }
        val service = SimklLibraryService(
            syncRepository = syncRepository,
            mutationService = mockk(relaxed = true),
            authStorage = authStorage
        )

        val items = withTimeout(1_000) { service.items.first() }
        val membership = withTimeout(1_000) { service.observeMembership("tt7654321", "series").first() }

        assertEquals(listOf("tt7654321"), items.map { it.id })
        assertEquals(setOf("simkl:status:plantowatch"), membership)
        verify(exactly = 2) { syncRepository.refreshAsync(TrackingRefreshIntent.AUTOMATIC) }
        coVerify(exactly = 0) { syncRepository.refresh(any()) }
    }
}
