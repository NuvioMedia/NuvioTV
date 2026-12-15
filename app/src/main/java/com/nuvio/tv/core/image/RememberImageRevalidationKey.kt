package com.nuvio.tv.core.image

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember

/**
 * Returns a key that increments when [imageUrl] gets a fresh version
 * via background revalidation. Use as part of memoryCacheKey to force reload.
 */
@Composable
fun rememberImageRevalidationKey(imageUrl: String?): Int {
    if (imageUrl == null) return 0
    val (counterState, baseline) = remember(imageUrl) {
        val state = ImageInvalidationBus.counterFor(imageUrl)
        state to state.intValue
    }
    return counterState.intValue - baseline
}
