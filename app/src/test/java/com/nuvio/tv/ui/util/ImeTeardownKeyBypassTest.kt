package com.nuvio.tv.ui.util

import android.view.KeyEvent
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ImeTeardownKeyBypassTest {

    private var now = 10_000L

    private fun bypass(enabled: Boolean = true) =
        ImeTeardownKeyBypass(enabled = enabled, windowMs = 1_500L, clock = { now })

    @Test
    fun `nothing is bypassed before a text field is left`() {
        val bypass = bypass()
        bypass.onTextFieldFocusChanged(false) // initial unfocused callback
        assertFalse(bypass.shouldBypass(KeyEvent.KEYCODE_DPAD_DOWN, editorActive = false))

        bypass.onTextFieldFocusChanged(true)
        assertFalse(bypass.shouldBypass(KeyEvent.KEYCODE_DPAD_DOWN, editorActive = false))
    }

    @Test
    fun `d-pad keys are bypassed for a short time after the field is left`() {
        val bypass = bypass()
        bypass.onTextFieldFocusChanged(true)
        bypass.onTextFieldFocusChanged(false)

        now += 80
        assertTrue(bypass.shouldBypass(KeyEvent.KEYCODE_DPAD_DOWN, editorActive = false))
        assertTrue(bypass.shouldBypass(KeyEvent.KEYCODE_DPAD_CENTER, editorActive = false))

        now += 1_500
        assertFalse(bypass.shouldBypass(KeyEvent.KEYCODE_DPAD_DOWN, editorActive = false))
    }

    @Test
    fun `other keys and active editors always go through the IME`() {
        val bypass = bypass()
        bypass.onTextFieldFocusChanged(true)
        bypass.onTextFieldFocusChanged(false)

        assertFalse(bypass.shouldBypass(KeyEvent.KEYCODE_BACK, editorActive = false))
        assertFalse(bypass.shouldBypass(KeyEvent.KEYCODE_A, editorActive = false))
        assertFalse(bypass.shouldBypass(KeyEvent.KEYCODE_DPAD_DOWN, editorActive = true))
    }

    @Test
    fun `refocusing the field closes the window`() {
        val bypass = bypass()
        bypass.onTextFieldFocusChanged(true)
        bypass.onTextFieldFocusChanged(false)
        bypass.onTextFieldFocusChanged(true)

        assertFalse(bypass.shouldBypass(KeyEvent.KEYCODE_DPAD_DOWN, editorActive = false))
    }

    @Test
    fun `a repeated unfocused callback does not restart the window`() {
        val bypass = bypass()
        bypass.onTextFieldFocusChanged(true)
        bypass.onTextFieldFocusChanged(false)
        now += 1_000
        bypass.onTextFieldFocusChanged(false)
        now += 600

        assertFalse(bypass.shouldBypass(KeyEvent.KEYCODE_DPAD_DOWN, editorActive = false))
    }

    @Test
    fun `unaffected devices never bypass`() {
        val bypass = bypass(enabled = false)
        bypass.onTextFieldFocusChanged(true)
        bypass.onTextFieldFocusChanged(false)

        assertFalse(bypass.shouldBypass(KeyEvent.KEYCODE_DPAD_DOWN, editorActive = false))
    }

    @Test
    fun `only the Chromecast with Google TV 4K is affected`() {
        assertTrue(ImeTeardownKeyBypass.isAffectedDevice("sabrina"))
        assertFalse(ImeTeardownKeyBypass.isAffectedDevice("boreal"))
        assertFalse(ImeTeardownKeyBypass.isAffectedDevice("generic_x86_64"))
        assertFalse(ImeTeardownKeyBypass.isAffectedDevice(null))
    }
}
