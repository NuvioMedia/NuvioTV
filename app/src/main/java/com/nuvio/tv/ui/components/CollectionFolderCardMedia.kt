package com.nuvio.tv.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import com.nuvio.tv.core.image.collectionCover
import com.nuvio.tv.domain.model.CollectionFolder
import com.nuvio.tv.ui.theme.NuvioTheme

fun collectionFolderCardImageUrl(folder: CollectionFolder): String? =
    folder.coverImageUrl?.trim()?.takeIf { it.isNotEmpty() }

@Composable
internal fun rememberCollectionFolderCover(url: String?): ImageRequest? {
    val context = LocalContext.current
    return remember(context, url) {
        url?.let { ImageRequest.Builder(context).data(it).collectionCover().build() }
    }
}

@Composable
internal inline fun CollectionFolderMedia(
    focusGifModel: Any?,
    cover: @Composable (Modifier) -> Unit
) {
    // Keep the animated drawable at full opacity. Fade only the static cover above it.
    val coverModifier = if (focusGifModel == null) {
        Modifier
    } else key(focusGifModel) {
        var loaded by remember { mutableStateOf(false) }
        val coverAlpha by animateFloatAsState(
            targetValue = if (loaded) 0f else 1f,
            animationSpec = tween(durationMillis = 200),
            label = "coverFadeOut"
        )
        AsyncImage(
            model = focusGifModel,
            contentDescription = null,
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.FillBounds,
            onSuccess = { loaded = true },
            onError = { loaded = false }
        )
        Modifier
            .drawWithContent { if (coverAlpha > 0f) drawContent() }
            .graphicsLayer { alpha = coverAlpha }
            .background(NuvioTheme.colors.BackgroundCard)
    }
    // Keep the cover request and accessibility semantics alive while skipping its draw.
    cover(coverModifier)
}
