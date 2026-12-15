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
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nuvio.tv.R
import com.nuvio.tv.SplashBackground
import com.nuvio.tv.StartupSplashOverlay
import com.nuvio.tv.ui.components.LaunchAnimationState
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
    fun firstAppFrameShowsTheLauncherIconBeforeMotion() {
        val intro = LaunchAnimationState(R.raw.splash_copper, R.drawable.ic_splash_logo_copper)
        val logo = InstrumentationRegistry.getInstrumentation().targetContext.getString(R.string.cd_nuvio_logo)
        intro.windowEntered.complete(Unit)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            NuvioTheme {
                StartupSplashOverlay(
                    showSplash = intro.playing,
                    startupDestination = StartupDestination.ProfileSelection,
                    splashBackground = SplashBackground(),
                    intro = intro,
                    onSplashHidden = {}
                )
            }
        }

        compose.onNodeWithContentDescription(logo).assertHeightIsEqualTo(288.dp)
        compose.mainClock.advanceTimeBy(200)
        compose.onNodeWithContentDescription(logo).assertHeightIsEqualTo(288.dp)
        compose.mainClock.autoAdvance = true
        compose.waitUntil(timeoutMillis = 10_000) { !intro.playing }
        compose.waitForIdle()
        compose.onNodeWithContentDescription(logo).assertDoesNotExist()
    }

    @Test
    fun profileLoadingAfterLaunchUsesTheStaticWordmark() {
        val intro = LaunchAnimationState(R.raw.splash, R.drawable.ic_splash_logo)
        intro.windowEntered.complete(Unit)
        val logo = InstrumentationRegistry.getInstrumentation().targetContext.getString(R.string.cd_nuvio_logo)
        var loading by mutableStateOf(false)

        compose.setContent {
            NuvioTheme {
                StartupSplashOverlay(
                    showSplash = intro.playing || loading,
                    startupDestination = StartupDestination.ProfileSelection,
                    splashBackground = SplashBackground(),
                    intro = intro,
                    onSplashHidden = {}
                )
            }
        }

        compose.waitUntil(timeoutMillis = 10_000) { !intro.playing }
        compose.waitForIdle()
        compose.onNodeWithContentDescription(logo).assertDoesNotExist()
        compose.runOnIdle { loading = true }
        compose.onNodeWithContentDescription(logo).assertHeightIsEqualTo(48.dp)
    }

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
