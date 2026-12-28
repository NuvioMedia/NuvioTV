package com.nuvio.tv.core.hue

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HuePlaybackPolicyTest {

    @Test
    fun `first play pause resume stop yields three distinct effects`() {
        val policy = HuePlaybackPolicy()
        val key = huePlaybackKey("movie", "tt1")

        assertEquals(HuePlaybackEffect.PLAYING, policy.onStart(key, firstFrameReady = true))
        assertEquals(HuePlaybackEffect.PAUSED, policy.onPause(key))
        assertEquals(HuePlaybackEffect.PLAYING, policy.onStart(key, firstFrameReady = true))
        assertEquals(HuePlaybackEffect.STOPPED, policy.onStop(key))
        assertNull(policy.onStop(key))
    }

    @Test
    fun `duplicate play pause and seek-resend style calls are ignored`() {
        val policy = HuePlaybackPolicy()
        val key = huePlaybackKey("series", "tt1:1:1")

        assertEquals(HuePlaybackEffect.PLAYING, policy.onStart(key, firstFrameReady = true))
        assertNull(policy.onStart(key, firstFrameReady = true))
        assertEquals(HuePlaybackEffect.PAUSED, policy.onPause(key))
        assertNull(policy.onPause(key))
        assertEquals(HuePlaybackEffect.PLAYING, policy.onStart(key, firstFrameReady = true))
        assertNull(policy.onStart(key, firstFrameReady = true))
    }

    @Test
    fun `start before first frame stays pending until the first frame`() {
        val policy = HuePlaybackPolicy()
        val key = huePlaybackKey("movie", "tt2")

        assertNull(policy.onStart(key, firstFrameReady = false))
        assertEquals(HuePlaybackPhase.PENDING_START, policy.state.phase)
        assertNull(policy.onStart(key, firstFrameReady = false))
        assertEquals(HuePlaybackEffect.PLAYING, policy.onFirstFrame())
        assertEquals(HuePlaybackPhase.PLAYING, policy.state.phase)
        assertNull(policy.onFirstFrame())
    }

    @Test
    fun `a duplicate start that arrives with a frame ready flushes a pending start once`() {
        val policy = HuePlaybackPolicy()
        val key = huePlaybackKey("movie", "tt3")

        assertNull(policy.onStart(key, firstFrameReady = false))
        assertEquals(HuePlaybackEffect.PLAYING, policy.onStart(key, firstFrameReady = true))
        assertNull(policy.onStart(key, firstFrameReady = true))
    }

    @Test
    fun `pause before the first frame cancels the pending start without recalling pause`() {
        val policy = HuePlaybackPolicy()
        val key = huePlaybackKey("movie", "tt4")

        assertNull(policy.onStart(key, firstFrameReady = false))
        assertNull(policy.onPause(key))
        assertEquals(HuePlaybackPhase.IDLE, policy.state.phase)
        assertNull(policy.onFirstFrame())
        // The next play is a fresh first play, not a resume from a scene that never fired.
        assertEquals(HuePlaybackEffect.PLAYING, policy.onStart(key, firstFrameReady = true))
    }

    @Test
    fun `stop before the first frame clears the pending start silently`() {
        val policy = HuePlaybackPolicy()
        val key = huePlaybackKey("movie", "tt5")

        assertNull(policy.onStart(key, firstFrameReady = false))
        assertNull(policy.onStop(key))
        assertNull(policy.onFirstFrame())
        assertEquals(HuePlaybackPhase.IDLE, policy.state.phase)
    }

    @Test
    fun `a new title after an explicit stop fires start rather than resume`() {
        val policy = HuePlaybackPolicy()
        val first = huePlaybackKey("series", "tt1:1:1")
        val second = huePlaybackKey("series", "tt1:1:2")

        assertEquals(HuePlaybackEffect.PLAYING, policy.onStart(first, firstFrameReady = true))
        assertEquals(HuePlaybackEffect.STOPPED, policy.onStop(first))
        assertEquals(HuePlaybackEffect.PLAYING, policy.onStart(second, firstFrameReady = true))
    }

    @Test
    fun `a new title without an explicit stop starts the new title`() {
        val policy = HuePlaybackPolicy()
        val first = huePlaybackKey("movie", "tt1")
        val second = huePlaybackKey("movie", "tt9")

        assertEquals(HuePlaybackEffect.PLAYING, policy.onStart(first, firstFrameReady = true))
        assertEquals(HuePlaybackEffect.PLAYING, policy.onStart(second, firstFrameReady = true))
        assertEquals(second, policy.state.activeKey)
        assertNull(policy.onStop(first))
        assertEquals(HuePlaybackPhase.PLAYING, policy.state.phase)
        assertEquals(HuePlaybackEffect.STOPPED, policy.onStop(second))
    }

    @Test
    fun `pause stop and first frame events for a stale target are ignored`() {
        val policy = HuePlaybackPolicy()
        val current = huePlaybackKey("movie", "current")
        val stale = huePlaybackKey("movie", "stale")

        assertNull(policy.onStart(current, firstFrameReady = false))
        assertNull(policy.onPause(stale))
        assertNull(policy.onStop(stale))
        assertNull(policy.onFirstFrame(stale))
        assertEquals(HuePlaybackPhase.PENDING_START, policy.state.phase)
        assertEquals(HuePlaybackEffect.PLAYING, policy.onFirstFrame(current))
        assertNull(policy.onPause(stale))
        assertNull(policy.onStop(stale))
        assertEquals(HuePlaybackPhase.PLAYING, policy.state.phase)
    }

    @Test
    fun `first frame notification is not gated on mpv buffering flags`() {
        assertTrue(shouldNotifyHueFirstFrame(firstFrameJustReady = true, isInBackground = false))
        assertFalse(shouldNotifyHueFirstFrame(firstFrameJustReady = true, isInBackground = true))
        assertFalse(shouldNotifyHueFirstFrame(firstFrameJustReady = false, isInBackground = false))
    }

    @Test
    fun `playback key separates type and id unambiguously`() {
        assertNotEquals(
            huePlaybackKey("ab", "c"),
            huePlaybackKey("a", "bc")
        )
        assertEquals("movie\u0000tt1", huePlaybackKey("movie", "tt1"))
    }
}
