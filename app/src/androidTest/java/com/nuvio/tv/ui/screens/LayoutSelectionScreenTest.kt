package com.nuvio.tv.ui.screens

import android.content.res.Configuration
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.FontScale
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.Locales
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.then
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.nuvio.tv.R
import com.nuvio.tv.domain.model.HomeLayout
import com.nuvio.tv.ui.theme.NuvioTheme
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test

class LayoutSelectionScreenTest {
    @get:Rule val compose = createComposeRule()

    @Test fun hebrewCardLabelsFit() = checkLayout("he", 1f)

    @Test fun hebrewCardLabelsFitOnSmallerScreens() =
        checkLayout("he", 1.15f, DpSize(854.dp, 480.dp))

    @Test fun turkishCardLabelsFit() = checkLayout("tr", 1f)

    @Test fun longLabelsFitWithLargerText() = checkLayout("de", 1.15f)

    @Test fun fourLineDescriptionsFitWithLargerText() = checkLayout("ru", 1.15f)

    @Test fun arabicContinueLabelFitsWithLargerText() = checkLayout("ar", 1.15f)

    private fun checkLayout(
        language: String,
        fontScale: Float,
        size: DpSize = DpSize(960.dp, 540.dp)
    ) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val config = Configuration(context.resources.configuration).apply {
            setLocale(Locale.forLanguageTag(language))
        }
        val localized = context.createConfigurationContext(config)
        var result: HomeLayout? = null
        compose.setContent {
            DeviceConfigurationOverride(
                DeviceConfigurationOverride.ForcedSize(size) then
                    DeviceConfigurationOverride.Locales(LocaleList(language)) then
                    DeviceConfigurationOverride.FontScale(fontScale)
            ) {
                NuvioTheme {
                    LayoutSelectionContent(initialLayout = HomeLayout.MODERN) { result = it }
                }
            }
        }

        val labels = listOf(
            R.string.layout_modern, R.string.layout_modern_desc,
            R.string.layout_grid, R.string.layout_grid_desc,
            R.string.layout_classic, R.string.layout_classic_desc,
            R.string.layout_selection_continue,
        )
        for (id in labels) {
            val label = localized.getString(id)
            val layouts = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText(label, useUnmergedTree = true)
                .assertIsDisplayed()
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            assertFalse(label, layouts.single().hasVisualOverflow)
        }

        val proceed = compose.onNodeWithText(localized.getString(R.string.layout_selection_continue))
        proceed.assertIsFocused().performKeyInput { pressKey(Key.DirectionUp) }
        compose.onNodeWithText(localized.getString(R.string.layout_grid))
            .assertIsFocused()
            .performKeyInput {
                pressKey(Key.DirectionCenter)
                pressKey(Key.DirectionDown)
            }
        proceed.assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        compose.runOnIdle { assertEquals(HomeLayout.GRID, result) }
    }
}
