package com.nuvio.tv.core.tracking

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackingRatingWriteTest {
    @Test
    fun `rating goes to the shown service and to every mirror`() = runTest {
        val trakt = FakeRatings(TrackingProviderId.TRAKT)
        val simkl = FakeRatings(TrackingProviderId.SIMKL)
        val mdbList = FakeRatings(TrackingProviderId.MDBLIST)

        val result = write(trakt, listOf(simkl, mdbList), rating = 8)

        assertEquals(TrackingRatingWrite(saved = true), result)
        assertEquals(listOf<Int?>(8), trakt.writes)
        assertEquals(listOf<Int?>(8), simkl.writes)
        assertEquals(listOf<Int?>(8), mdbList.writes)
    }

    @Test
    fun `mirror that already holds the value is not written`() = runTest {
        val trakt = FakeRatings(TrackingProviderId.TRAKT)
        val simkl = FakeRatings(TrackingProviderId.SIMKL, stored = 8.0)
        val mdbList = FakeRatings(TrackingProviderId.MDBLIST, stored = 6.0)

        write(trakt, listOf(simkl, mdbList), rating = 8)

        assertTrue(simkl.writes.isEmpty())
        assertEquals(listOf<Int?>(8), mdbList.writes)
    }

    @Test
    fun `removal reaches mirrors that show no rating`() = runTest {
        // A mirror can hold a rating it has not read yet, so showing none is no reason to skip it.
        val mdbList = FakeRatings(TrackingProviderId.MDBLIST, stored = 7.0)
        val trakt = FakeRatings(TrackingProviderId.TRAKT)

        val result = write(mdbList, listOf(trakt), rating = null)

        assertEquals(TrackingRatingWrite(saved = true), result)
        assertEquals(listOf<Int?>(null), mdbList.writes)
        assertEquals(listOf<Int?>(null), trakt.writes)
    }

    @Test
    fun `failed removal is reported only where a rating was known`() = runTest {
        val trakt = FakeRatings(TrackingProviderId.TRAKT, stored = 7.0)
        val simkl = FakeRatings(TrackingProviderId.SIMKL, outcome = { notFound() })
        val mdbList = FakeRatings(TrackingProviderId.MDBLIST, stored = 7.0, outcome = { notFound() })

        val result = write(trakt, listOf(simkl, mdbList), rating = null)

        assertTrue(result.saved)
        assertEquals(listOf<Int?>(null), simkl.writes)
        assertEquals(listOf(TrackingProviderId.MDBLIST), result.failed)
    }

    @Test
    fun `failed mirror is reported without failing the shown service`() = runTest {
        val trakt = FakeRatings(TrackingProviderId.TRAKT)
        val simkl = FakeRatings(TrackingProviderId.SIMKL, outcome = { error("offline") })
        val mdbList = FakeRatings(TrackingProviderId.MDBLIST, outcome = { notFound() })

        val result = write(trakt, listOf(simkl, mdbList), rating = 9)

        assertTrue(result.saved)
        assertEquals(listOf(TrackingProviderId.SIMKL, TrackingProviderId.MDBLIST), result.failed)
    }

    @Test
    fun `failed shown service is reported first`() = runTest {
        val trakt = FakeRatings(TrackingProviderId.TRAKT, outcome = { notFound() })
        val simkl = FakeRatings(TrackingProviderId.SIMKL, outcome = { notFound() })

        val result = write(trakt, listOf(simkl), rating = 5)

        assertFalse(result.saved)
        assertEquals(listOf(TrackingProviderId.TRAKT, TrackingProviderId.SIMKL), result.failed)
    }

    @Test
    fun `slow mirror finishes on its own without holding the write`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val trakt = FakeRatings(TrackingProviderId.TRAKT)
        val simkl = FakeRatings(TrackingProviderId.SIMKL, outcome = { gate.await(); notFound() })

        val result = writeTrackingRating(
            primary = trakt,
            mirrors = listOf(simkl),
            profileId = PROFILE,
            media = MEDIA,
            rating = 7,
            mirrorScope = backgroundScope,
            mirrorWaitMs = 1_000
        )

        assertEquals(TrackingRatingWrite(saved = true), result)
        assertEquals(listOf<Int?>(7), simkl.writes)
        gate.complete(Unit)
    }

    private suspend fun TestScope.write(
        primary: TrackingRatingProvider,
        mirrors: List<TrackingRatingProvider>,
        rating: Int?
    ) = writeTrackingRating(primary, mirrors, PROFILE, MEDIA, rating, backgroundScope, mirrorWaitMs = 1_000)

    private class FakeRatings(
        override val providerId: TrackingProviderId,
        private val stored: Double? = null,
        private val outcome: suspend () -> TrackingMutationResult = { TrackingMutationResult(attemptedCount = 1) }
    ) : TrackingRatingProvider {
        val writes = mutableListOf<Int?>()
        override val changes: Flow<Any?> = emptyFlow()

        override fun supports(media: TrackingMediaReference) = true

        override fun rating(media: TrackingMediaReference) = stored

        override suspend fun rate(profileId: Int, media: TrackingMediaReference, rating: Int?): TrackingMutationResult {
            writes += rating
            return outcome()
        }
    }

    private companion object {
        const val PROFILE = 1
        val MEDIA = TrackingMediaReference(
            kind = TrackingMediaKind.MOVIE,
            title = "Movie",
            year = 2024,
            ids = TrackingExternalIds(imdb = "tt1")
        )

        fun notFound() = TrackingMutationResult(attemptedCount = 1, notFoundCount = 1)
    }
}
