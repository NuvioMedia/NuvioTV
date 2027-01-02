package com.nuvio.tv.core.hue

import com.nuvio.tv.domain.model.HueMediaCategory
import com.nuvio.tv.domain.model.HueMediaSettings
import com.nuvio.tv.domain.model.HuePlaybackContext
import com.nuvio.tv.domain.model.HueScheduleMode
import com.nuvio.tv.domain.model.HueScheduleSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HueActivationPolicyTest {

    @Test
    fun `fixed window uses half-open start and stop minutes`() {
        val schedule = HueScheduleSettings(
            mode = HueScheduleMode.FIXED,
            startMinutes = minutes(18, 0),
            endMinutes = minutes(22, 0)
        )

        assertFalse(active(schedule, minutes(17, 59)))
        assertTrue(active(schedule, minutes(18, 0)))
        assertTrue(active(schedule, minutes(21, 59)))
        assertFalse(active(schedule, minutes(22, 0)))
        assertFalse(active(schedule, minutes(23, 0)))
    }

    @Test
    fun `fixed window wraps overnight when start is after stop`() {
        val schedule = HueScheduleSettings(
            mode = HueScheduleMode.FIXED,
            startMinutes = minutes(22, 0),
            endMinutes = minutes(2, 0)
        )

        assertFalse(active(schedule, minutes(21, 59)))
        assertTrue(active(schedule, minutes(22, 0)))
        assertTrue(active(schedule, minutes(23, 59)))
        assertTrue(active(schedule, minutes(0, 0)))
        assertTrue(active(schedule, minutes(1, 59)))
        assertFalse(active(schedule, minutes(2, 0)))
        assertFalse(active(schedule, minutes(12, 0)))
    }

    @Test
    fun `equal start and stop means all day and off mode always allows`() {
        val allDay = HueScheduleSettings(
            mode = HueScheduleMode.FIXED,
            startMinutes = minutes(8, 0),
            endMinutes = minutes(8, 0)
        )
        assertTrue(active(allDay, minutes(0, 0)))
        assertTrue(active(allDay, minutes(8, 0)))
        assertTrue(active(allDay, minutes(15, 30)))

        assertTrue(active(HueScheduleSettings(mode = HueScheduleMode.OFF), minutes(3, 0)))
    }

    @Test
    fun `sunset window starts at sunset plus offset and ends at morning stop`() {
        val schedule = HueScheduleSettings(
            mode = HueScheduleMode.SUNSET,
            morningMinutes = minutes(8, 0),
            sunsetOffsetMinutes = -30
        )
        val sunset = minutes(19, 0)

        assertFalse(active(schedule, minutes(18, 29), sunset))
        assertTrue(active(schedule, minutes(18, 30), sunset))
        assertTrue(active(schedule, minutes(23, 0), sunset))
        assertTrue(active(schedule, minutes(2, 0), sunset))
        assertTrue(active(schedule, minutes(7, 59), sunset))
        assertFalse(active(schedule, minutes(8, 0), sunset))
        assertFalse(active(schedule, minutes(17, 0), sunset))
    }

    @Test
    fun `sunset offset crossing midnight shifts the start to the next day`() {
        val schedule = HueScheduleSettings(
            mode = HueScheduleMode.SUNSET,
            morningMinutes = minutes(8, 0),
            sunsetOffsetMinutes = 60
        )
        val sunset = minutes(23, 30)

        assertFalse(active(schedule, minutes(23, 45), sunset))
        assertFalse(active(schedule, minutes(0, 29), sunset))
        assertTrue(active(schedule, minutes(0, 30), sunset))
        assertTrue(active(schedule, minutes(7, 59), sunset))
        assertFalse(active(schedule, minutes(8, 0), sunset))
    }

    @Test
    fun `negative sunset offset before midnight wraps to the previous day`() {
        val schedule = HueScheduleSettings(
            mode = HueScheduleMode.SUNSET,
            morningMinutes = minutes(8, 0),
            sunsetOffsetMinutes = -30
        )
        val sunset = minutes(0, 15)

        assertTrue(active(schedule, minutes(23, 50), sunset))
        assertFalse(active(schedule, minutes(23, 20), sunset))
        assertTrue(active(schedule, minutes(0, 0), sunset))
        assertTrue(active(schedule, minutes(7, 59), sunset))
        assertFalse(active(schedule, minutes(8, 0), sunset))
    }

    @Test
    fun `sunset window becomes all day when offset start equals morning stop`() {
        val schedule = HueScheduleSettings(
            mode = HueScheduleMode.SUNSET,
            morningMinutes = minutes(8, 0),
            sunsetOffsetMinutes = 60
        )
        val sunset = minutes(7, 0)

        assertTrue(active(schedule, minutes(12, 0), sunset))
        assertTrue(active(schedule, minutes(8, 0), sunset))
    }

    @Test
    fun `playback contexts classify movies shows and other media`() {
        assertEquals(HueMediaCategory.MOVIE, HuePlaybackContext("movie").category())
        assertEquals(HueMediaCategory.SHOW, HuePlaybackContext("series").category())
        assertEquals(HueMediaCategory.SHOW, HuePlaybackContext("tv").category())
        assertEquals(HueMediaCategory.SHOW, HuePlaybackContext("anime").category())
        assertEquals(
            HueMediaCategory.SHOW,
            HuePlaybackContext("custom", season = 1, episode = 2).category()
        )
        assertEquals(HueMediaCategory.OTHER, HuePlaybackContext("channel").category())
        assertEquals(HueMediaCategory.OTHER, HuePlaybackContext("").category())
    }

    @Test
    fun `media switches disable one category without affecting the others`() {
        val movie = HuePlaybackContext("movie", durationMs = 60 * 60_000L)
        val show = HuePlaybackContext("series", durationMs = 60 * 60_000L)
        val other = HuePlaybackContext("channel", durationMs = 60 * 60_000L)

        assertTrue(HueActivationPolicy.isMediaAllowed(HueMediaSettings(), movie))
        assertTrue(HueActivationPolicy.isMediaAllowed(HueMediaSettings(), show))
        assertTrue(HueActivationPolicy.isMediaAllowed(HueMediaSettings(), other))

        val noMovies = HueMediaSettings(moviesEnabled = false)
        assertFalse(HueActivationPolicy.isMediaAllowed(noMovies, movie))
        assertTrue(HueActivationPolicy.isMediaAllowed(noMovies, show))
        assertTrue(HueActivationPolicy.isMediaAllowed(noMovies, other))

        val noShows = HueMediaSettings(showsEnabled = false)
        assertTrue(HueActivationPolicy.isMediaAllowed(noShows, movie))
        assertFalse(HueActivationPolicy.isMediaAllowed(noShows, show))
        assertTrue(HueActivationPolicy.isMediaAllowed(noShows, other))

        val noOther = HueMediaSettings(otherEnabled = false)
        assertTrue(HueActivationPolicy.isMediaAllowed(noOther, movie))
        assertTrue(HueActivationPolicy.isMediaAllowed(noOther, show))
        assertFalse(HueActivationPolicy.isMediaAllowed(noOther, other))
    }

    @Test
    fun `minimum duration threshold uses whole minutes and rejects unknown short durations`() {
        val media = HueMediaSettings(minDurationMinutes = 30)
        val under = HuePlaybackContext("movie", durationMs = 30 * 60_000L - 1)
        val exactly = HuePlaybackContext("movie", durationMs = 30 * 60_000L)
        val over = HuePlaybackContext("movie", durationMs = 90 * 60_000L)
        val unknown = HuePlaybackContext("movie", durationMs = 0L)

        assertFalse(HueActivationPolicy.isMediaAllowed(media, under))
        assertTrue(HueActivationPolicy.isMediaAllowed(media, exactly))
        assertTrue(HueActivationPolicy.isMediaAllowed(media, over))
        assertFalse(HueActivationPolicy.isMediaAllowed(media, unknown))
        assertTrue(
            HueActivationPolicy.isMediaAllowed(HueMediaSettings(minDurationMinutes = 0), unknown)
        )
    }

    @Test
    fun `activation requires both the active window and an allowed media context`() {
        val schedule = HueScheduleSettings(
            mode = HueScheduleMode.FIXED,
            startMinutes = minutes(18, 0),
            endMinutes = minutes(22, 0)
        )
        val media = HueMediaSettings(moviesEnabled = false, minDurationMinutes = 20)
        val movie = HuePlaybackContext("movie", durationMs = 120 * 60_000L)
        val shortShow = HuePlaybackContext("series", durationMs = 10 * 60_000L)
        val allowedShow = HuePlaybackContext("series", durationMs = 45 * 60_000L)

        assertFalse(
            HueActivationPolicy.isAllowed(schedule, media, allowedShow, minutes(17, 59), 0)
        )
        assertTrue(
            HueActivationPolicy.isAllowed(schedule, media, allowedShow, minutes(18, 0), 0)
        )
        assertFalse(
            HueActivationPolicy.isAllowed(schedule, media, movie, minutes(19, 0), 0)
        )
        assertFalse(
            HueActivationPolicy.isAllowed(schedule, media, shortShow, minutes(19, 0), 0)
        )
    }

    private fun active(
        schedule: HueScheduleSettings,
        nowMinutes: Int,
        sunsetMinutes: Int = minutes(19, 0)
    ): Boolean = HueActivationPolicy.isScheduleActive(schedule, nowMinutes, sunsetMinutes)

    private fun minutes(hour: Int, minute: Int): Int = hour * 60 + minute
}
