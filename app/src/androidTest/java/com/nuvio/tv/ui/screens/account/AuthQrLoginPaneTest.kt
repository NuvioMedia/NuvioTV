package com.nuvio.tv.ui.screens.account

import android.content.res.Configuration
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.nuvio.tv.R
import com.nuvio.tv.core.qr.QrCodeGenerator
import com.nuvio.tv.ui.theme.NuvioTheme
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test

class AuthQrLoginPaneTest {
    @get:Rule val compose = createComposeRule()

    @Test fun hungarianOnboardingKeepsBothActionsVisible() = checkActions("hu", 1f)

    @Test fun largerTextKeepsBothActionsVisible() = checkActions("hu", 1.15f)

    @Test fun longButtonLabelsStayVisible() = checkActions("de", 1.15f)

    @Test fun turkishOnboardingKeepsBothActionsVisible() = checkActions("tr", 1f)

    private fun checkActions(language: String, fontScale: Float) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val config = Configuration(context.resources.configuration).apply { setLocale(Locale.forLanguageTag(language)) }
        val localized = context.createConfigurationContext(config)
        val state = AccountUiState(
            qrLoginBitmap = QrCodeGenerator.generate("https://example.org/qr-demo", 420, 1),
            qrLoginUserCode = "ABC123",
            qrLoginVerificationUri = "https://nuvio.tv/link",
            qrLoginStatus = localized.getString(R.string.qr_login_scan_prompt),
            qrLoginExpiresAtMillis = System.currentTimeMillis() + 300_000,
        )
        compose.setContent {
            CompositionLocalProvider(
                LocalContext provides localized,
                LocalConfiguration provides config,
                LocalResources provides localized.resources,
                LocalDensity provides Density(LocalDensity.current.density, fontScale),
            ) {
                NuvioTheme {
                    AuthQrLoginPane(
                        modifier = Modifier.size(460.dp, 540.dp),
                        uiState = state,
                        isSignedIn = false,
                        isOnboardingMode = true,
                        useEmailLogin = false,
                        onSignIn = { _, _ -> },
                        onRefreshOrSignOut = {},
                        onBackOrContinue = {},
                        initialFocusRequester = remember { FocusRequester() },
                    )
                }
            }
        }
        val refresh = localized.getString(R.string.auth_qr_refresh)
        val proceed = localized.getString(R.string.auth_qr_continue_without_account)
        for (label in listOf(refresh, proceed)) {
            compose.onNodeWithText(label)
                .assertIsDisplayed()
                .assertHasClickAction()
                .assertHeightIsAtLeast(32.dp)
            checkLabel(label)
        }
        checkLabel(localized.getString(R.string.auth_qr_terms_link))

        val first = compose.onNodeWithText(refresh)
        val second = compose.onNodeWithText(proceed)
        val stacked = second.fetchSemanticsNode().boundsInRoot.top >= first.fetchSemanticsNode().boundsInRoot.bottom
        first.performSemanticsAction(SemanticsActions.RequestFocus)
            .assertIsFocused()
            .performKeyInput { pressKey(if (stacked) Key.DirectionDown else Key.DirectionRight) }
        second.assertIsFocused()
    }

    private fun checkLabel(text: String) {
        val results = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(text, useUnmergedTree = true)
            .assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
        val layout = results.single()
        assertFalse(text, layout.hasVisualOverflow)
        assertEquals(text, 1, layout.lineCount)
    }
}
