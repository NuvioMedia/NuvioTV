package com.nuvio.tv.ui.components

import androidx.annotation.DrawableRes
import androidx.annotation.RawRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.EaseInOut
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.nuvio.tv.R
import com.nuvio.tv.ui.theme.NuvioTheme
import io.github.alexzhirkevich.compottie.LottieCompositionSpec
import io.github.alexzhirkevich.compottie.rememberLottieComposition
import io.github.alexzhirkevich.compottie.rememberLottiePainter
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

private val IconSize = 288.dp
private val OpeningSize = 220.dp
private val WordmarkSize = 352.dp
private const val OPENING_HOLD_MS = 350L
private const val WORDMARK_REVEAL = 0.42f

internal class LaunchAnimationState(@param:RawRes val resource: Int, @param:DrawableRes val icon: Int) {
    val windowEntered = CompletableDeferred<Unit>()
    var playing by mutableStateOf(true)
}

@Composable
internal fun LaunchAnimation(state: LaunchAnimationState, modifier: Modifier = Modifier) {
    val resources = LocalContext.current.resources
    val result = rememberLottieComposition(cache = null) {
        val json = resources.openRawResource(state.resource).bufferedReader().use { it.readText() }
        LottieCompositionSpec.JsonString(json)
    }
    val progress = remember { Animatable(0f) }
    val started by remember { derivedStateOf { progress.value > 0f } }
    val painter = rememberLottiePainter(result.value, progress = { progress.value })
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(state, lifecycle) {
        lifecycle.currentStateFlow.first { it == Lifecycle.State.RESUMED }
        val opening = launch {
            withFrameNanos { }
            delay(OPENING_HOLD_MS)
        }
        withTimeoutOrNull(500) { state.windowEntered.await() }
        snapshotFlow { result.isComplete }.first { it }
        opening.join()
        result.value?.let { composition ->
            progress.animateTo(1f, tween(composition.duration.inWholeMilliseconds.toInt(), easing = LinearEasing))
        }
        state.playing = false
    }

    Box(
        modifier = modifier.fillMaxSize().background(colorResource(R.color.splash_background)),
        contentAlignment = Alignment.Center
    ) {
        if (!started) {
            Image(
                painter = painterResource(state.icon),
                contentDescription = stringResource(R.string.cd_nuvio_logo),
                modifier = Modifier.size(IconSize)
            )
        } else {
            Image(
                painter = painter,
                contentDescription = stringResource(R.string.cd_nuvio_logo),
                modifier = Modifier.size(WordmarkSize).graphicsLayer {
                    val reveal = (progress.value / WORDMARK_REVEAL).coerceIn(0f, 1f)
                    val scale = lerp(OpeningSize / WordmarkSize, 1f, EaseInOut.transform(reveal))
                    scaleX = scale
                    scaleY = scale
                }
            )
        }
        AnimatedVisibility(
            visible = !state.playing,
            modifier = Modifier.offset(y = 96.dp),
            enter = fadeIn(tween(delayMillis = 400))
        ) {
            LoadingIndicator(modifier = Modifier.size(NuvioTheme.spacing.xxxl))
        }
    }
}
