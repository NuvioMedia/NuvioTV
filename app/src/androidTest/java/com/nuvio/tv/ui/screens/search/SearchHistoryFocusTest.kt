package com.nuvio.tv.ui.screens.search

import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.tv.material3.Button
import androidx.tv.material3.Text
import com.nuvio.tv.ui.theme.NuvioTheme
import org.junit.Rule
import org.junit.Test

class SearchHistoryFocusTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun selectingHistoryDoesNotRefocusInputAndLaterEditsAppend() = selectHistory("")

    @Test
    fun selectingHistoryWithWhitespaceLeavesFieldEditableAtTheSameWidth() = selectHistory(" ")

    private fun selectHistory(initialQuery: String) {
        val recent = "dororo"
        compose.setContent {
            var query by remember { mutableStateOf(initialQuery) }
            val field = remember { FocusRequester() }
            NuvioTheme {
                LazyColumn {
                    item(key = "search_input") {
                        SearchInputField(
                            query = query,
                            canMoveToResults = false,
                            voiceFocusRequester = null,
                            searchFocusRequester = field,
                            onSearchFieldFocusChanged = {},
                            onVoiceFocusChanged = {},
                            onQueryChanged = { query = it },
                            onQueryCleared = { query = "" },
                            onSubmit = {},
                            showVoiceSearch = false,
                            isVoiceListening = false,
                            voiceRmsLevel = 0f,
                            onVoiceSearch = {},
                            onMoveToResults = {},
                            onOpenDiscover = {},
                            showDiscoverButton = false,
                            keyboardController = null,
                            clearHistoryFocusRequester = null
                        )
                    }
                    // Drop the focused button during recomposition, before the field is measured.
                    item {
                        if (query.isBlank()) {
                            Button(onClick = { query = recent }) { Text(recent) }
                        }
                    }
                }
            }
        }

        compose.onNodeWithText(recent)
            .performSemanticsAction(SemanticsActions.RequestFocus)
            .assertIsFocused()
            .performKeyInput { pressKey(Key.DirectionCenter) }
        val input = compose.onNode(hasSetTextAction())
        input.assertTextEquals(recent)
            .assertIsNotFocused()
            .performSemanticsAction(SemanticsActions.RequestFocus)
            .assertIsFocused()
            .performTextInput("2")
        input.assertTextEquals("${recent}2")
    }
}
