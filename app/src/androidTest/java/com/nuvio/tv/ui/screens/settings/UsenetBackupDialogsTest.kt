package com.nuvio.tv.ui.screens.settings

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nuvio.tv.R
import com.nuvio.tv.ui.theme.NuvioTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class UsenetBackupDialogsTest {
    @get:Rule val compose = createComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun label(id: Int) = context.getString(id)

    @Test fun exportDefaultsToSettingsOnlyAndRemoteCanReachEncryptedOption() {
        var includeCredentials: Boolean? = null
        compose.setContent {
            NuvioTheme { UsenetBackupScopeDialog(false, { includeCredentials = it }, {}) }
        }

        val settingsOnly = compose.onNodeWithText(label(R.string.usenet_backup_settings_only)).assertIsFocused()
        settingsOnly.performKeyInput { pressKey(Key.DirectionCenter) }
        compose.runOnIdle { assertEquals(false, includeCredentials) }

        settingsOnly.performKeyInput { pressKey(Key.DirectionDown) }
        compose.onNodeWithText(label(R.string.usenet_backup_include_credentials))
            .assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        compose.runOnIdle { assertEquals(true, includeCredentials) }
    }

    @Test fun encryptedExportRequiresMatchingPassphrases() {
        var submitted: CharArray? = null
        val phrase = "synthetic example passphrase"
        compose.setContent {
            NuvioTheme { UsenetPassphraseDialog(true, false, { submitted = it }, {}) }
        }
        compose.onNodeWithText(label(R.string.action_cancel)).assertIsFocused()
        val primary = compose.onNodeWithText(label(R.string.usenet_backup_choose_location))
        val first = compose.onNodeWithTag(label(R.string.usenet_backup_passphrase))
        val confirm = compose.onNodeWithTag(label(R.string.usenet_backup_passphrase_confirm))
        first.performTextInput(phrase)
        confirm.performTextInput("different synthetic phrase")
        primary.pressRemote()
        compose.onNodeWithText(label(R.string.usenet_backup_passphrase_mismatch)).assertExists()
        compose.runOnIdle { assertNull(submitted) }

        confirm.performTextReplacement(phrase)
        primary.pressRemote()
        compose.runOnIdle {
            assertArrayEquals(phrase.toCharArray(), submitted)
            submitted?.fill('\u0000')
        }
    }

    @Test fun encryptedImportShowsImpactBeforeConfirmationAndDefaultsToCancel() {
        var confirmed = false
        var dismissed = false
        compose.setContent {
            NuvioTheme {
                UsenetImportDialog(
                    includesCredentials = true,
                    providerCount = 2,
                    indexerCount = 1,
                    allowsPrivateNetwork = true,
                    needsActivation = true,
                    onConfirm = { confirmed = true },
                    onDismiss = { dismissed = true }
                )
            }
        }
        val sources = context.getString(
            R.string.usenet_backup_import_credentials,
            context.resources.getQuantityString(R.plurals.usenet_providers_count, 2, 2),
            context.resources.getQuantityString(R.plurals.usenet_indexers_count, 1, 1)
        )
        compose.onNodeWithText(sources).assertExists()
        compose.onNodeWithText(label(R.string.usenet_backup_import_private_network)).assertExists()
        compose.onNodeWithText(label(R.string.usenet_backup_import_needs_activation)).assertExists()
        compose.onNodeWithText(label(R.string.action_cancel))
            .assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        compose.runOnIdle {
            assertTrue(dismissed)
            assertFalse(confirmed)
        }
    }

    private fun SemanticsNodeInteraction.pressRemote() {
        performSemanticsAction(SemanticsActions.RequestFocus)
        assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
    }
}
