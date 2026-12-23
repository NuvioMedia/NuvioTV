package com.nuvio.tv.ui.util

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class GridFocusRestorerTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun fallbackIsLazyAndReturningRestoresTheLastChild() {
        val outside = FocusRequester()
        val cards = List(2) { FocusRequester() }
        var lookups = 0
        compose.setContent {
            Column {
                Box(Modifier.size(64.dp).testTag("outside").focusRequester(outside).focusable())
                LazyVerticalGrid(
                    columns = GridCells.Fixed(1),
                    modifier = Modifier.restoreGridFocus {
                        lookups++
                        cards[1]
                    }
                ) {
                    items(2) { index ->
                        Box(Modifier.size(64.dp).testTag("card$index").focusRequester(cards[index]).focusable())
                    }
                }
            }
        }

        compose.runOnIdle {
            outside.requestFocus()
            assertEquals(0, lookups)
            cards[0].requestFocus()
        }
        compose.onNodeWithTag("card1").assertIsFocused().performKeyInput { pressKey(Key.DirectionUp) }
        compose.onNodeWithTag("card0").assertIsFocused()
        compose.runOnIdle { outside.requestFocus() }
        compose.onNodeWithTag("outside").assertIsFocused()
        compose.runOnIdle { cards[1].requestFocus() }
        compose.onNodeWithTag("card0").assertIsFocused()
        compose.runOnIdle { assertEquals(1, lookups) }
    }
}
