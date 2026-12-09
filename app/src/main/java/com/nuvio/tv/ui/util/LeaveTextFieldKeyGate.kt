package com.nuvio.tv.ui.util

import android.os.Build
import android.view.KeyEvent

/**
 * Decides on which event a D-pad key that leaves a text field moves focus.
 *
 * On some devices the system removes the on-screen keyboard as soon as focus leaves the text
 * field. A key event that reaches the app a few milliseconds later is still sent to the keyboard
 * being removed, and the app waits 2.5 s for an answer before it handles that key and every key
 * after it. That event is usually the release of the same key that moved focus. On those devices
 * focus moves when the key is released instead, so no key is on its way while the keyboard is
 * removed. Everywhere else focus moves when the key is pressed.
 */
class LeaveTextFieldKeyGate(
    private val moveOnRelease: Boolean = moveFocusOnRelease()
) {
    private var pressedKeyCode = KeyEvent.KEYCODE_UNKNOWN

    /** Returns true when [event] should move focus out of the text field. */
    fun shouldLeave(event: KeyEvent): Boolean =
        shouldLeave(event.keyCode, event.action, event.repeatCount)

    internal fun shouldLeave(keyCode: Int, action: Int, repeatCount: Int): Boolean {
        if (!moveOnRelease) return action == KeyEvent.ACTION_DOWN
        return when (action) {
            KeyEvent.ACTION_DOWN -> {
                if (repeatCount == 0) pressedKeyCode = keyCode
                false
            }
            KeyEvent.ACTION_UP -> {
                // Only a release whose press started in the field leaves it.
                val leave = keyCode == pressedKeyCode
                pressedKeyCode = KeyEvent.KEYCODE_UNKNOWN
                leave
            }
            else -> false
        }
    }

    /** Forgets a pending press, for example when the field loses focus before the release. */
    fun reset() {
        pressedKeyCode = KeyEvent.KEYCODE_UNKNOWN
    }

    companion object {
        /** `Build.DEVICE` values where the keyboard is removed when focus leaves the field. */
        private val affectedDevices = setOf(
            "sabrina", // Chromecast with Google TV 4K
        )

        internal fun isAffectedDevice(device: String?): Boolean = device in affectedDevices

        fun moveFocusOnRelease(): Boolean = isAffectedDevice(Build.DEVICE)
    }
}
