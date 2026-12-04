package com.nuvio.tv.ui.screens.calendar

import androidx.compose.foundation.focusGroup
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged

internal class FocusMemory {
    var target: FocusRequester? = null
}

internal fun Modifier.reportFocus(requester: FocusRequester, onFocused: (FocusRequester) -> Unit): Modifier =
    focusRequester(requester).onFocusChanged { if (it.isFocused) onFocused(requester) }

internal fun Modifier.restoreFocus(memory: FocusMemory, fallback: () -> FocusRequester? = { null }): Modifier =
    focusProperties {
        onEnter = {
            if (requestedFocusDirection != FocusDirection.Enter) {
                val restored = memory.target?.requestFocus(FocusDirection.Enter) == true
                if (!restored) fallback()?.requestFocus(FocusDirection.Enter)
            }
        }
    }.focusGroup()
