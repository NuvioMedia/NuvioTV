package com.nuvio.tv.ui.screens.player

import androidx.lifecycle.Lifecycle.Event
import androidx.lifecycle.Lifecycle.State
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppBackgroundStopTest {

    private fun transition(
        event: Event,
        state: State,
        userLeaving: Boolean = false,
        finishing: Boolean = false,
        recreating: Boolean = false
    ) = isAppBackgroundTransition(event, userLeaving, finishing, recreating, state)

    @Test
    fun `user leaving releases at host pause before the next app starts`() {
        assertTrue(transition(Event.ON_PAUSE, State.STARTED, userLeaving = true))
        assertFalse(transition(Event.ON_PAUSE, State.STARTED, userLeaving = false))
        assertFalse(transition(Event.ON_PAUSE, State.RESUMED, userLeaving = true))
    }

    @Test
    fun `activity stop still counts as background without a leave hint`() {
        assertTrue(transition(Event.ON_STOP, State.CREATED))
    }

    @Test
    fun `navigating away from the player inside a visible activity does not`() {
        assertFalse(transition(Event.ON_STOP, State.RESUMED))
        assertFalse(transition(Event.ON_STOP, State.STARTED))
    }

    @Test
    fun `finishing or recreating activity keeps the normal release path`() {
        assertFalse(transition(Event.ON_PAUSE, State.STARTED, userLeaving = true, finishing = true))
        assertFalse(transition(Event.ON_PAUSE, State.STARTED, userLeaving = true, recreating = true))
        assertFalse(transition(Event.ON_STOP, State.CREATED, finishing = true))
        assertFalse(transition(Event.ON_STOP, State.CREATED, recreating = true))
    }
}
