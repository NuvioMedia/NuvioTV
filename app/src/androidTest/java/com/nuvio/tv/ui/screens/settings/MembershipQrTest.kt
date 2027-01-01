package com.nuvio.tv.ui.screens.settings

import android.os.Build
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.nuvio.tv.R
import com.nuvio.tv.data.repository.MembershipLink
import com.nuvio.tv.domain.model.MembershipOverview
import com.nuvio.tv.domain.model.MembershipOverviewState
import com.nuvio.tv.ui.theme.NuvioTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@SdkSuppress(minSdkVersion = Build.VERSION_CODES.O)
@RunWith(AndroidJUnit4::class)
class MembershipQrTest {
    @get:Rule
    val compose = createComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun scanMatchesTvAccountReferenceAndBackReturnsToMembership() {
        val link = MembershipLink("https://nuvio.tv/support/tv#" + "a".repeat(43), "1248")
        var showing by mutableStateOf(false)
        compose.setContent {
            NuvioTheme {
                Box(Modifier.size(298.dp, 484.dp)) {
                    SupporterMembershipPanel(
                        state = MembershipOverviewState(overview = MembershipOverview(), isLoading = false),
                        checkoutLink = link.takeIf { showing },
                        actionFocusRequester = remember { FocusRequester() },
                        backFocusRequester = remember { FocusRequester() },
                        showQr = showing,
                        onShowQr = { showing = true },
                        onHideQr = { showing = false },
                        onRefresh = {}
                    )
                }
            }
        }
        val action = compose.onNodeWithText(context.getString(R.string.supporter_membership_view))
        action.performSemanticsAction(SemanticsActions.RequestFocus)
        action.assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        compose.waitForIdle()
        compose.onNodeWithText(context.getString(R.string.auth_qr_code_display, link.reference))
            .assertIsDisplayed()
        val qr = compose.onNodeWithContentDescription(context.getString(R.string.cd_membership_qr))
            .assertIsDisplayed().captureToImage().asAndroidBitmap()
        val pixels = IntArray(qr.width * qr.height)
        qr.getPixels(pixels, 0, qr.width, 0, 0, qr.width, qr.height)
        val source = RGBLuminanceSource(qr.width, qr.height, pixels)
        assertEquals(link.url, QRCodeReader().decode(BinaryBitmap(HybridBinarizer(source))).text)
        compose.onNodeWithText(context.getString(R.string.supporters_contributors_back_button))
            .assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        action.assertIsFocused()
        compose.onNodeWithText(context.getString(R.string.supporter_membership_refresh)).assertIsDisplayed()
    }
}
