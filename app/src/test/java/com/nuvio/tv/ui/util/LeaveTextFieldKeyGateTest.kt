package com.nuvio.tv.ui.util

import android.view.KeyEvent
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LeaveTextFieldKeyGateTest {

    private val down = KeyEvent.KEYCODE_DPAD_DOWN
    private val right = KeyEvent.KEYCODE_DPAD_RIGHT

    @Test
    fun `other devices leave on every press, as before`() {
        val gate = LeaveTextFieldKeyGate(moveOnRelease = false)

        assertTrue(gate.shouldLeave(down, KeyEvent.ACTION_DOWN, 0))
        assertTrue(gate.shouldLeave(down, KeyEvent.ACTION_DOWN, 1))
        assertFalse(gate.shouldLeave(down, KeyEvent.ACTION_UP, 0))
    }

    @Test
    fun `affected devices leave on the release of a press made in the field`() {
        val gate = LeaveTextFieldKeyGate(moveOnRelease = true)

        assertFalse(gate.shouldLeave(down, KeyEvent.ACTION_DOWN, 0))
        assertFalse(gate.shouldLeave(down, KeyEvent.ACTION_DOWN, 1))
        assertTrue(gate.shouldLeave(down, KeyEvent.ACTION_UP, 0))
        // The press is consumed: a second release does nothing.
        assertFalse(gate.shouldLeave(down, KeyEvent.ACTION_UP, 0))
    }

    @Test
    fun `a release without its press in the field does not leave`() {
        val gate = LeaveTextFieldKeyGate(moveOnRelease = true)

        // Focus arrived in the field on this key's press, so only its release is seen here.
        assertFalse(gate.shouldLeave(down, KeyEvent.ACTION_UP, 0))

        gate.shouldLeave(right, KeyEvent.ACTION_DOWN, 0)
        assertFalse(gate.shouldLeave(down, KeyEvent.ACTION_UP, 0))
    }

    @Test
    fun `reset forgets a pending press`() {
        val gate = LeaveTextFieldKeyGate(moveOnRelease = true)

        gate.shouldLeave(down, KeyEvent.ACTION_DOWN, 0)
        gate.reset()

        assertFalse(gate.shouldLeave(down, KeyEvent.ACTION_UP, 0))
    }

    @Test
    fun `only the listed devices are affected`() {
        assertTrue(LeaveTextFieldKeyGate.isAffectedDevice("sabrina"))
        assertFalse(LeaveTextFieldKeyGate.isAffectedDevice("boreal"))
        assertFalse(LeaveTextFieldKeyGate.isAffectedDevice("generic_x86_64"))
        assertFalse(LeaveTextFieldKeyGate.isAffectedDevice(null))
    }
}
