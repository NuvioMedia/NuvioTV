package com.nuvio.tv.ui.screens.home

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.nuvio.tv.SplashBackground
import com.nuvio.tv.StartupSplashOverlay
import com.nuvio.tv.ui.components.StartupDestination
import com.nuvio.tv.ui.theme.NuvioTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StartupSplashOverlayInstrumentedTest {

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun startupSplashOverlayFadeOutDoesNotRecomposeSiblingContent() {
        var showSplash by mutableStateOf(true)
        var rootCompositions = 0
        var siblingCompositions = 0
        var hiddenCalled = false

        compose.setContent {
            NuvioTheme {
                SideEffect { rootCompositions++ }
                val onSiblingComposed: () -> Unit = remember { { siblingCompositions++ } }
                Box(Modifier.fillMaxSize()) {
                    SiblingProbe(onComposed = onSiblingComposed)
                    StartupSplashOverlay(
                        showSplash = showSplash,
                        startupDestination = StartupDestination.Content,
                        splashBackground = SplashBackground(
                            profileColorHex = "#3B82F6",
                            backgroundUrl = null,
                            backgroundCacheKey = null,
                            skipGradient = false,
                            brandWordmarkRes = null
                        ),
                        onSplashHidden = { hiddenCalled = true }
                    )
                }
            }
        }

        compose.waitForIdle()
        val initialRootCompositions = rootCompositions
        val initialSiblingCompositions = siblingCompositions

        compose.runOnIdle { showSplash = false }
        compose.waitForIdle()

        assertTrue("onSplashHidden should fire once splash fade completes", hiddenCalled)
        assertEquals(
            "Root should recompose only once for the showSplash flip, not per fade frame",
            initialRootCompositions + 1,
            rootCompositions
        )
        assertEquals(
            "Skippable sibling content must not recompose while splash fades out",
            initialSiblingCompositions,
            siblingCompositions
        )
    }
}

@Composable
private fun SiblingProbe(
    onComposed: () -> Unit
) {
    SideEffect { onComposed() }
    Box(Modifier.fillMaxSize())
}
