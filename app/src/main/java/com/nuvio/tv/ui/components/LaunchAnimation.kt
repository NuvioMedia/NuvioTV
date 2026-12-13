package com.nuvio.tv.ui.components

import android.graphics.PixelFormat
import android.view.SurfaceView
import androidx.annotation.DrawableRes
import androidx.annotation.RawRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.nuvio.tv.R
import com.nuvio.tv.ui.theme.NuvioTheme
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
    val context = LocalContext.current
    val background = colorResource(R.color.splash_background)
    val sizePx = with(LocalDensity.current) { WordmarkSize.roundToPx() }
    val player = remember(state) {
        LaunchAnimationPlayer(
            context = context,
            resource = state.resource,
            background = background.toArgb(),
            sizePx = sizePx,
            openingScale = OpeningSize / WordmarkSize,
            revealFraction = WORDMARK_REVEAL
        )
    }
    DisposableEffect(player) { onDispose { player.release() } }

    var finalFrame by remember { mutableStateOf<ImageBitmap?>(null) }
    var surfaceAttached by remember { mutableStateOf(true) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(state, lifecycle) {
        lifecycle.currentStateFlow.first { it == Lifecycle.State.RESUMED }
        val opening = launch {
            withFrameNanos { }
            delay(OPENING_HOLD_MS)
        }
        withTimeoutOrNull(500) { state.windowEntered.await() }
        val duration = player.prepared.await()
        opening.join()
        if (duration != null) {
            val finished = CompletableDeferred<Unit>()
            player.play(duration) { finished.complete(Unit) }
            finished.await()
            finalFrame = player.finalFrame?.asImageBitmap()
        }
        state.playing = false
        // Let Compose draw the final frame under the surface before removing it, so there is no gap.
        withFrameNanos { }
        withFrameNanos { }
        surfaceAttached = false
    }

    Box(
        modifier = modifier.fillMaxSize().background(background),
        contentAlignment = Alignment.Center
    ) {
        val frame = finalFrame
        if (frame == null) {
            Image(
                painter = painterResource(state.icon),
                contentDescription = stringResource(R.string.cd_nuvio_logo),
                modifier = Modifier.size(IconSize)
            )
        } else {
            Image(
                bitmap = frame,
                contentDescription = stringResource(R.string.cd_nuvio_logo),
                modifier = Modifier.size(WordmarkSize)
            )
        }
        if (surfaceAttached) {
            AndroidView(
                factory = { viewContext ->
                    SurfaceView(viewContext).apply {
                        setZOrderOnTop(true)
                        holder.setFormat(PixelFormat.TRANSLUCENT)
                        holder.addCallback(player)
                    }
                },
                modifier = Modifier.size(WordmarkSize)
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
