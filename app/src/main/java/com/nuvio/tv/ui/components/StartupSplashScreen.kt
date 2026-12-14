package com.nuvio.tv.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.nuvio.tv.R
import com.nuvio.tv.ui.theme.NuvioPrimitives
import com.nuvio.tv.ui.theme.NuvioTheme

@Composable
fun StartupSplashScreen(
    profileColorHex: String?,
    profileBackgroundUrl: String?,
    backgroundCacheKey: String? = null,
    skipGradient: Boolean = false,
    brandWordmarkRes: Int? = null,
    modifier: Modifier = Modifier
) {
    val avatarColor = remember(profileColorHex) {
        profileColorHex?.let {
            runCatching { Color(android.graphics.Color.parseColor(it)) }.getOrNull()
        } ?: NuvioPrimitives.blue500
    }

    Box(modifier = modifier.fillMaxSize().background(Color.Black)) {
        if (!profileBackgroundUrl.isNullOrBlank()) {
            val context = LocalContext.current
            val imageRequest = remember(context, profileBackgroundUrl, backgroundCacheKey) {
                val imageData: Any = if (profileBackgroundUrl.startsWith("file:")) {
                    java.io.File(java.net.URI(profileBackgroundUrl))
                } else {
                    profileBackgroundUrl
                }
                val request = ImageRequest.Builder(context)
                    .data(imageData)
                    .crossfade(false)
                if (backgroundCacheKey != null) {
                    request.memoryCacheKey(backgroundCacheKey)
                        .diskCacheKey(backgroundCacheKey)
                        .placeholderMemoryCacheKey(backgroundCacheKey)
                }
                request.build()
            }
            AsyncImage(
                model = imageRequest,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop
            )
        } else if (!skipGradient) {
            val (verticalBrush, horizontalBrush) = remember(avatarColor) {
                val baseBg = Color(0xFF121212)
                val baseBgElevated = NuvioPrimitives.neutral875
                val gradientTop = lerp(baseBgElevated, avatarColor, 0.3f)
                val gradientMid = lerp(baseBg, avatarColor, 0.14f)
                val halfFadeStrong = avatarColor.copy(alpha = 0.26f)
                val halfFadeSoft = avatarColor.copy(alpha = 0.08f)
                Brush.verticalGradient(
                    colorStops = arrayOf(
                        0f to gradientTop,
                        0.42f to gradientMid,
                        1f to baseBg
                    )
                ) to Brush.horizontalGradient(
                    colorStops = arrayOf(
                        0f to halfFadeStrong,
                        0.45f to halfFadeSoft,
                        0.72f to Color.Transparent,
                        1f to Color.Transparent
                    )
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                    .background(brush = verticalBrush)
                    .background(brush = horizontalBrush)
            )
        }

        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            BrandWordmark(
                modifier = Modifier.height(48.dp),
                contentDescription = stringResource(R.string.cd_nuvio_logo),
                drawableOverride = brandWordmarkRes
            )
            Spacer(modifier = Modifier.height(NuvioTheme.spacing.xxl))
            LoadingIndicator(modifier = Modifier.size(NuvioTheme.spacing.xxxl))
        }
    }
}
