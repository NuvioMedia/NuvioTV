package com.nuvio.tv.data.mdblist

import com.nuvio.tv.core.tracking.TrackingExternalIds
import com.nuvio.tv.core.tracking.TrackingMediaKind
import com.nuvio.tv.core.tracking.TrackingMediaReference
import com.nuvio.tv.core.tracking.TrackingScrobbleAction
import com.nuvio.tv.core.tracking.TrackingScrobbleEvent
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import com.nuvio.tv.data.local.TraktSettingsDataStore
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * What MDBList hears: a stop at or above the bar records a watch, and one playback must not record
 * it twice when it is interrupted and resumed.
 */
class MdbListTrackingScrobblerTest {

    @Test
    fun `a repeated completion of the same playback reaches the service once`() = runTest {
        val service = mockk<MdbListScrobbleService>(relaxed = true)
        val scrobbler = scrobbler(service)

        scrobbler.scrobble(TrackingScrobbleAction.STOP, event(85.0, playbackId = 7L))
        scrobbler.scrobble(TrackingScrobbleAction.STOP, event(100.0, playbackId = 7L))

        coVerify(exactly = 1) { service.scrobble(any(), TrackingScrobbleAction.STOP, any(), any()) }
    }

    @Test
    fun `a failed completion does not suppress the completion that ends the playback`() = runTest {
        val service = mockk<MdbListScrobbleService>(relaxed = true)
        val scrobbler = scrobbler(service)
        coEvery { service.scrobble(any(), TrackingScrobbleAction.STOP, any(), any()) } returnsMany listOf(false, true)

        scrobbler.scrobble(TrackingScrobbleAction.STOP, event(85.0, playbackId = 7L))
        scrobbler.scrobble(TrackingScrobbleAction.STOP, event(100.0, playbackId = 7L))

        coVerify(exactly = 2) { service.scrobble(any(), TrackingScrobbleAction.STOP, any(), any()) }
    }

    @Test
    fun `a later playback of the same item is recorded again`() = runTest {
        val service = mockk<MdbListScrobbleService>(relaxed = true)
        val scrobbler = scrobbler(service)

        scrobbler.scrobble(TrackingScrobbleAction.STOP, event(85.0, playbackId = 7L))
        scrobbler.scrobble(TrackingScrobbleAction.STOP, event(100.0, playbackId = 8L))

        coVerify(exactly = 2) { service.scrobble(any(), TrackingScrobbleAction.STOP, any(), any()) }
    }

    @Test
    fun `a stop below the bar is not a completion and is not collapsed`() = runTest {
        val service = mockk<MdbListScrobbleService>(relaxed = true)
        val scrobbler = scrobbler(service)

        scrobbler.scrobble(TrackingScrobbleAction.STOP, event(40.0, playbackId = 7L))
        scrobbler.scrobble(TrackingScrobbleAction.STOP, event(45.0, playbackId = 7L))

        coVerify(exactly = 2) { service.scrobble(any(), TrackingScrobbleAction.STOP, any(), any()) }
    }

    @Test
    fun `the stop carries the user threshold and a stop below it is not a completion`() = runTest {
        val service = mockk<MdbListScrobbleService>(relaxed = true)
        val scrobbler = scrobbler(service, thresholdPercent = 90)

        scrobbler.scrobble(TrackingScrobbleAction.STOP, event(85.0, playbackId = 7L))
        scrobbler.scrobble(TrackingScrobbleAction.STOP, event(86.0, playbackId = 7L))

        coVerify(exactly = 2) { service.scrobble(any(), TrackingScrobbleAction.STOP, any(), 90) }
    }

    @Test
    fun `the content end marker below the user threshold is the threshold the stop carries`() = runTest {
        val service = mockk<MdbListScrobbleService>(relaxed = true)
        val scrobbler = scrobbler(service, thresholdPercent = 95)

        scrobbler.scrobble(
            TrackingScrobbleAction.STOP,
            event(92.0, playbackId = 7L).copy(contentEndPercent = 91.6)
        )

        coVerify(exactly = 1) { service.scrobble(any(), TrackingScrobbleAction.STOP, any(), 91) }
    }

    @Test
    fun `a content end marker above the user threshold does not hold the stop back`() = runTest {
        val service = mockk<MdbListScrobbleService>(relaxed = true)
        val scrobbler = scrobbler(service, thresholdPercent = 80)

        scrobbler.scrobble(
            TrackingScrobbleAction.STOP,
            event(94.0, playbackId = 7L).copy(contentEndPercent = 99.6)
        )

        coVerify(exactly = 1) { service.scrobble(any(), TrackingScrobbleAction.STOP, any(), 80) }
    }

    @Test
    fun `a playback resumed below the threshold reaches MDBList without a session`() = runTest {
        val service = mockk<MdbListScrobbleService>(relaxed = true)
        val scrobbler = scrobbler(service, thresholdPercent = 95)
        val resumed = event(100.0, playbackId = 9L).copy(
            contentEndPercent = 94.0,
            sessionless = true,
            startProgressPercent = 86.0
        )

        scrobbler.scrobble(TrackingScrobbleAction.START, resumed.copy(progressPercent = 86.0))
        scrobbler.scrobble(TrackingScrobbleAction.STOP, resumed)

        coVerify(exactly = 1) { service.scrobble(any(), TrackingScrobbleAction.START, any(), any()) }
        coVerify(exactly = 1) { service.scrobble(any(), TrackingScrobbleAction.STOP, any(), 94) }
    }

    @Test
    fun `the tail of a playback MDBList already counted stays out`() = runTest {
        val service = mockk<MdbListScrobbleService>(relaxed = true)
        val scrobbler = scrobbler(service, thresholdPercent = 80)
        val tail = event(100.0, playbackId = 9L).copy(sessionless = true, startProgressPercent = 85.0)

        scrobbler.scrobble(TrackingScrobbleAction.START, tail.copy(progressPercent = 85.0))
        scrobbler.scrobble(TrackingScrobbleAction.STOP, tail)
        scrobbler.scrobble(TrackingScrobbleAction.STOP, tail.copy(startProgressPercent = null))

        coVerify(exactly = 0) { service.scrobble(any(), any(), any(), any()) }
    }

    private fun scrobbler(service: MdbListScrobbleService, thresholdPercent: Int = 80): MdbListTrackingScrobbler {
        val sync = mockk<MdbListSyncRepository>(relaxed = true)
        every { sync.currentScope() } returns MdbListAuthScope(profileId = 1, generation = 1L)
        coEvery { service.scrobble(any(), any(), any(), any()) } returns true
        // The adapter skips an unauthenticated account, so the mock has to report a signed-in one.
        val auth = mockk<MdbListAuthStore>()
        every { auth.state } returns MutableStateFlow(MdbListAuthState(isAuthenticated = true))
        // These cases are movies, so the dev numbering step has nothing to map and returns the
        // reference it was given.
        val episodeMappings = mockk<MdbListEpisodeMappingService>()
        coEvery { episodeMappings.toMdbListNumbering(any(), any()) } answers { firstArg() }
        return MdbListTrackingScrobbler(
            auth = auth,
            sync = sync,
            service = service,
            episodeMappings = episodeMappings,
            settings = mockk<TraktSettingsDataStore> {
                every { mdbListWatchedThresholdPercent } returns flowOf(thresholdPercent)
            }
        )
    }

    private fun event(progressPercent: Double, playbackId: Long) = TrackingScrobbleEvent(
        media = TrackingMediaReference(
            kind = TrackingMediaKind.MOVIE,
            ids = TrackingExternalIds(imdb = "tt0111161")
        ),
        progressPercent = progressPercent,
        playbackId = playbackId
    )
}
