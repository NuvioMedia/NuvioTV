package com.nuvio.tv.ui.util

import android.os.Build
import android.os.SystemClock
import android.view.KeyEvent
import android.view.inputmethod.BaseInputConnection
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.input.key.onPreInterceptKeyBeforeSoftKeyboard
import androidx.compose.ui.platform.LocalView

/**
 * Keeps D-pad keys away from a keyboard (IME) that the system is tearing down.
 *
 * On some devices the system destroys the IME as soon as focus leaves a text field, and that
 * also happens on its own shortly after Back closes the keyboard. Every key goes to the IME
 * before the app sees it. A key that arrives while the IME is being destroyed gets no answer,
 * so the app waits 2.5 s for it and later keys queue behind it.
 *
 * For a short time after a text field loses focus, and only while no text field is active,
 * this hands D-pad keys straight to the app's own key handling. That is the same path an IME
 * uses to return keys it does not want, so focus moves exactly as before.
 */
class ImeTeardownKeyBypass internal constructor(
    private val enabled: Boolean,
    private val windowMs: Long,
    private val clock: () -> Long
) {
    constructor() : this(
        enabled = isAffectedDevice(Build.DEVICE),
        windowMs = BYPASS_WINDOW_MS,
        clock = SystemClock::uptimeMillis
    )

    private var textFieldFocused = false
    private var textFieldLeftAt = NOT_LEFT

    fun onTextFieldFocusChanged(focused: Boolean) {
        // The first callback reports the initial unfocused state; only a real exit opens the window.
        if (focused) {
            textFieldLeftAt = NOT_LEFT
        } else if (textFieldFocused) {
            textFieldLeftAt = clock()
        }
        textFieldFocused = focused
    }

    internal fun shouldBypass(keyCode: Int, editorActive: Boolean): Boolean {
        if (!enabled || editorActive || keyCode !in DPAD_KEYS) return false
        val leftAt = textFieldLeftAt
        return leftAt != NOT_LEFT && clock() - leftAt <= windowMs
    }

    companion object {
        internal const val BYPASS_WINDOW_MS = 1_500L
        private const val NOT_LEFT = Long.MIN_VALUE

        private val DPAD_KEYS = setOf(
            KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_CENTER
        )

        private val affectedDevices = setOf(
            "sabrina", // Chromecast with Google TV (4K)
        )

        internal fun isAffectedDevice(device: String?): Boolean = device in affectedDevices
    }
}

/**
 * Applies [bypass] to D-pad keys while focus is anywhere inside this modifier. Keys it takes are
 * consumed before the IME sees them and dispatched again past the IME stage.
 */
@OptIn(ExperimentalComposeUiApi::class)
fun Modifier.imeTeardownKeyBypass(bypass: ImeTeardownKeyBypass): Modifier = composed {
    val view = LocalView.current
    onPreInterceptKeyBeforeSoftKeyboard { event ->
        val native = event.nativeKeyEvent
        if (!bypass.shouldBypass(native.keyCode, editorActive = view.onCheckIsTextEditor())) {
            return@onPreInterceptKeyBeforeSoftKeyboard false
        }
        BaseInputConnection(view, false).sendKeyEvent(native)
        true
    }
}
