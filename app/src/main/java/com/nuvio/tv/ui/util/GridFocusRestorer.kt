package com.nuvio.tv.ui.util

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester

// The lambda overload of focusRestorer evaluates its fallback during composition.
// Read the saved poster only on entry, after trying Compose's saved child first.
@Composable
internal fun Modifier.restoreGridFocus(fallback: () -> FocusRequester?): Modifier {
    val grid = remember { FocusRequester() }
    return focusRequester(grid).focusProperties {
        onExit = { grid.saveFocusedChild() }
        onEnter = {
            if (!grid.restoreFocusedChild()) fallback()?.requestFocus()
        }
    }
}
