package com.nuvio.tv.ui.screens.library

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nuvio.tv.R
import com.nuvio.tv.core.tracking.TrackingListStatus
import com.nuvio.tv.core.tracking.localLibraryMembership
import com.nuvio.tv.core.tracking.localLibraryStatusTabs
import com.nuvio.tv.core.tracking.TrackingListManagementCapabilities
import com.nuvio.tv.domain.model.LibraryListPrivacy
import com.nuvio.tv.domain.model.LibraryListTab
import com.nuvio.tv.ui.theme.NuvioTheme
import com.nuvio.tv.ui.components.posteroptions.PosterListPickerDialog
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LibraryListDialogsTest {
    @get:Rule
    val composeRule = createComposeRule()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val mdblist = TrackingListManagementCapabilities(listOf(LibraryListPrivacy.PRIVATE, LibraryListPrivacy.PUBLIC))

    @Test
    fun pickerSplitsSourcesAndSwitchesListsWithFocus() {
        var selected: String? = null
        val tabs = listOf(
            LibraryListTab("watchlist", "Watchlist", LibraryListTab.Type.WATCHLIST, trackingProviderId = "trakt"),
            LibraryListTab("mdblist:watchlist", "Watchlist", LibraryListTab.Type.WATCHLIST, trackingProviderId = "mdblist")
        )
        composeRule.setContent {
            NuvioTheme {
                PosterListPickerDialog("Lists", tabs, emptyMap(), false, null, { selected = it }, {}, {})
            }
        }
        composeRule.onNodeWithText(context.getString(R.string.trakt_name))
            .assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.onNodeWithText(context.getString(R.string.mdblist_name))
            .assertIsFocused().performKeyInput { pressKey(Key.DirectionRight) }
        composeRule.onNode(hasText(context.getString(R.string.library_watchlist)) and isToggleable())
            .assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        composeRule.runOnIdle { assertEquals("mdblist:watchlist", selected) }
    }

    @Test
    fun pickerShowsSavedChoicesForEverySource() {
        val library = context.getString(R.string.library_title)
        val trakt = context.getString(R.string.trakt_name)
        val planToWatch = context.getString(R.string.library_status_plan_to_watch)
        val tabs = localLibraryStatusTabs +
            LibraryListTab("favorites", "Favorites", LibraryListTab.Type.PERSONAL, trackingProviderId = "trakt")
        composeRule.setContent {
            NuvioTheme {
                PosterListPickerDialog(
                    "Lists",
                    tabs,
                    localLibraryMembership(TrackingListStatus.PLAN_TO_WATCH) + ("favorites" to true),
                    false,
                    null,
                    {},
                    {},
                    {}
                )
            }
        }
        composeRule.onNode(hasText(library) and hasText(planToWatch)).assertIsFocused()
        composeRule.onNode(hasText(trakt) and hasText("Favorites")).assertExists()
        composeRule.onNode(hasText(planToWatch) and isToggleable()).assertIsOn()
        composeRule.onNode(hasText(context.getString(R.string.library_status_watching)) and isToggleable()).assertIsOff()
        composeRule.onNode(hasText("Favorites") and isToggleable()).assertDoesNotExist()
        composeRule.onNode(hasText(library) and hasText(planToWatch)).performKeyInput { pressKey(Key.DirectionDown) }
        composeRule.onNode(hasText("Favorites") and isToggleable()).assertIsOn()
    }

    @Test
    fun singleSourcePickerListsPlainStatuses() {
        composeRule.setContent {
            NuvioTheme {
                PosterListPickerDialog("Lists", localLibraryStatusTabs, emptyMap(), false, null, {}, {}, {})
            }
        }
        composeRule.onNode(hasText(context.getString(R.string.library_status_watching)) and isToggleable()).assertIsFocused()
        composeRule.onAllNodes(isToggleable()).assertCountEquals(localLibraryStatusTabs.size)
        composeRule.onNodeWithText(context.getString(R.string.library_title)).assertDoesNotExist()
        composeRule.onNode(hasText("Nuvio", substring = true)).assertDoesNotExist()
    }

    @Test
    fun pickerOpensOnThePreferredSource() {
        val tabs = localLibraryStatusTabs + LibraryListTab(
            "simkl:status:watching",
            "watching",
            LibraryListTab.Type.STATUS,
            trackingProviderId = "simkl",
            selectionGroup = "simkl:status",
            status = TrackingListStatus.WATCHING
        )
        composeRule.setContent {
            NuvioTheme {
                PosterListPickerDialog("Lists", tabs, emptyMap(), false, null, {}, {}, {}, preferredSourceId = "simkl")
            }
        }
        composeRule.onNodeWithText(context.getString(R.string.simkl_name)).assertIsFocused()
        composeRule.onAllNodes(isToggleable()).assertCountEquals(1)
    }

    @Test
    fun mdbListEditorOnlyOffersSupportedPrivacyAndFields() {
        composeRule.setContent {
            NuvioTheme {
                ListEditorDialog(LibraryListEditorState(LibraryListEditorState.Mode.CREATE), mdblist, false, {}, {}, {}, {}, {})
            }
        }
        composeRule.onNodeWithText(context.getString(R.string.library_list_name_label)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.library_list_description_label)).assertDoesNotExist()
        composeRule.onNodeWithText("Private").assertIsDisplayed()
        composeRule.onNodeWithText("Public").assertIsDisplayed()
        composeRule.onNodeWithText("Friends").assertDoesNotExist()
        composeRule.onNodeWithText("Link").assertDoesNotExist()
    }

    @Test
    fun traktEditorRetainsDescriptionAndAllPrivacyChoices() {
        composeRule.setContent {
            NuvioTheme {
                ListEditorDialog(LibraryListEditorState(LibraryListEditorState.Mode.EDIT),
                    TrackingListManagementCapabilities(LibraryListPrivacy.entries, true, true), false, {}, {}, {}, {}, {})
            }
        }
        composeRule.onNodeWithText(context.getString(R.string.library_list_description_label)).assertIsDisplayed()
        composeRule.onNodeWithText("Friends").assertIsDisplayed()
        composeRule.onNodeWithText("Link").assertIsDisplayed()
    }

    @Test
    fun mdbListManagementHidesReorderingAndAcceptsRemoteSelection() {
        var selected: String? = null
        composeRule.setContent {
            NuvioTheme {
                ManageListsDialog(
                    tabs = listOf(LibraryListTab("mdblist:list:7", "Private favourites", LibraryListTab.Type.PERSONAL)),
                    capabilities = mdblist, selectedKey = "mdblist:list:7", errorMessage = null, pending = false,
                    onSelect = { selected = it }, onCreate = {}, onEdit = {}, onMoveUp = {}, onMoveDown = {}, onDelete = {}, onDismiss = {}
                )
            }
        }
        composeRule.onNodeWithText(context.getString(R.string.library_manage_lists)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.library_list_move_up)).assertDoesNotExist()
        composeRule.onNodeWithText(context.getString(R.string.library_list_move_down)).assertDoesNotExist()
        composeRule.onNodeWithText("Private favourites").assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        composeRule.runOnIdle { assertEquals("mdblist:list:7", selected) }
    }

    @Test
    fun pendingListOperationDisablesDuplicateManagementActions() {
        composeRule.setContent {
            NuvioTheme {
                ManageListsDialog(emptyList(), mdblist, null, null, true, {}, {}, {}, {}, {}, {}, {})
            }
        }
        composeRule.onNodeWithText(context.getString(R.string.library_list_create)).assertIsNotEnabled()
        composeRule.onNodeWithText(context.getString(R.string.library_list_edit)).assertIsNotEnabled()
        composeRule.onNodeWithText(context.getString(R.string.library_list_delete)).assertIsNotEnabled()
    }

    @Test
    fun emptyLibraryAllowsCreatingTheFirstListWithTheRemote() {
        var created = 0
        composeRule.setContent {
            NuvioTheme {
                ManageListsDialog(emptyList(), mdblist, null, null, false, {}, { created++ }, {}, {}, {}, {}, {})
            }
        }
        composeRule.onNodeWithText(context.getString(R.string.library_list_create))
            .assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        composeRule.runOnIdle { assertEquals(1, created) }
    }
}
