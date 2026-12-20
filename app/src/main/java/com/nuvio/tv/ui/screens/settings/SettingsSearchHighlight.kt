@file:OptIn(ExperimentalFoundationApi::class)

package com.nuvio.tv.ui.screens.settings

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import com.nuvio.tv.ui.theme.NuvioTheme

internal data class SettingsDeepLinkRequest(
    val requestId: Long = 0L,
    val targetKey: String? = null,
    val fallbackTargetKey: String? = null,
    val layoutSection: LayoutSection? = null,
    val playbackSection: PlaybackSection? = null,
    val integrationSection: IntegrationSettingsSection? = null,
    val usenetSection: UsenetSettingsSection? = null,
    val openMediaServers: Boolean = false,
    val lazyItemKey: String? = null
)

@Stable
internal class SettingsSearchDeepLinkController {
    private var nextRequestId = 0L
    private var nextHighlightToken = 0L

    var pendingRequest by mutableStateOf<SettingsDeepLinkRequest?>(null)
        private set

    var highlightedKey by mutableStateOf<String?>(null)
        private set

    var highlightToken by mutableLongStateOf(0L)
        private set

    var fallbackActiveRequestId by mutableLongStateOf(0L)
        private set

    fun dispatch(request: SettingsDeepLinkRequest) {
        nextRequestId += 1L
        fallbackActiveRequestId = 0L
        highlightedKey = null
        pendingRequest = request.copy(requestId = nextRequestId)
    }

    fun markLanded(key: String, requestId: Long) {
        val current = pendingRequest
        if (current?.requestId == requestId) {
            pendingRequest = null
            fallbackActiveRequestId = 0L
        }
        nextHighlightToken += 1L
        highlightedKey = key
        highlightToken = nextHighlightToken
    }

    fun triggerFallback(disabledTargetKey: String, requestId: Long) {
        val current = pendingRequest ?: return
        if (current.requestId != requestId) return
        nextHighlightToken += 1L
        highlightedKey = disabledTargetKey
        highlightToken = nextHighlightToken
        if (current.fallbackTargetKey != null) {
            fallbackActiveRequestId = requestId
        } else {
            pendingRequest = null
            fallbackActiveRequestId = 0L
        }
    }

    fun clearPending(requestId: Long) {
        if (pendingRequest?.requestId == requestId) {
            pendingRequest = null
            fallbackActiveRequestId = 0L
        }
    }

    fun clearHighlight(token: Long) {
        if (highlightToken == token) {
            highlightedKey = null
        }
    }

    fun clearAll() {
        pendingRequest = null
        fallbackActiveRequestId = 0L
        highlightedKey = null
    }
}

internal val LocalSettingsDeepLinkController =
    staticCompositionLocalOf<SettingsSearchDeepLinkController?> { null }

private const val ANCHOR_FOCUS_RETRY_WINDOW_NS = 450_000_000L
private const val FALLBACK_FOCUS_RETRY_WINDOW_NS = 350_000_000L

/**
 * Applies [settingsSearchAnchor] behavior when [binding] is [SettingsSearchBinding.Key],
 * or leaves the modifier unchanged for [SettingsSearchBinding.Unsearchable].
 */
internal fun Modifier.settingsSearchBinding(
    binding: SettingsSearchBinding,
    canFocus: Boolean = true,
    shape: Shape? = null
): Modifier = when (binding) {
    is SettingsSearchBinding.Key -> settingsSearchAnchor(
        key = binding.key,
        canFocus = canFocus,
        shape = shape
    )
    is SettingsSearchBinding.Unsearchable -> focusProperties { this.canFocus = canFocus }
}

/**
 * Registers this composable as a deep-link destination for Settings Search.
 *
 * When [SettingsSearchDeepLinkController.pendingRequest] targets [key], this modifier brings
 * the row into view, requests D-pad focus (falling back to `fallbackTargetKey` when [canFocus]
 * is false), and draws a brief accent highlight overlay.
 */
internal fun Modifier.settingsSearchAnchor(
    key: String,
    canFocus: Boolean = true,
    shape: Shape? = null
): Modifier = composed {
    val controller = LocalSettingsDeepLinkController.current
        ?: return@composed this.focusProperties { this.canFocus = canFocus }
    val anchorFocusRequester = remember(key) { FocusRequester() }
    val bringIntoViewRequester = remember(key) { BringIntoViewRequester() }
    val pending = controller.pendingRequest
    var holdsSearchFocus by remember(key) { mutableStateOf(false) }

    val isPrimaryTarget = pending?.targetKey == key
    LaunchedEffect(pending?.requestId, isPrimaryTarget, canFocus, key) {
        val activePending = pending ?: return@LaunchedEffect
        if (!isPrimaryTarget) return@LaunchedEffect
        withFrameNanos { }
        runCatching { bringIntoViewRequester.bringIntoView() }
        withFrameNanos { }

        if (!canFocus) {
            holdsSearchFocus = true
            val deadline = System.nanoTime() + ANCHOR_FOCUS_RETRY_WINDOW_NS
            var focused = false
            while (!focused && controller.pendingRequest?.requestId == activePending.requestId && System.nanoTime() < deadline) {
                focused = runCatching { anchorFocusRequester.requestFocus() }.getOrDefault(false)
                if (!focused) withFrameNanos { }
            }
            if (focused) {
                controller.markLanded(key = key, requestId = activePending.requestId)
            } else {
                holdsSearchFocus = false
                controller.triggerFallback(disabledTargetKey = key, requestId = activePending.requestId)
            }
            return@LaunchedEffect
        }

        val deadline = System.nanoTime() + ANCHOR_FOCUS_RETRY_WINDOW_NS
        var focused = false
        while (!focused && controller.pendingRequest?.requestId == activePending.requestId && System.nanoTime() < deadline) {
            focused = runCatching { anchorFocusRequester.requestFocus() }.getOrDefault(false)
            if (!focused) withFrameNanos { }
        }
        if (focused) {
            controller.markLanded(key = key, requestId = activePending.requestId)
        }
    }

    val isFallbackTarget = pending?.fallbackTargetKey == key &&
        controller.fallbackActiveRequestId == pending.requestId
    LaunchedEffect(pending?.requestId, controller.fallbackActiveRequestId, isFallbackTarget, canFocus, key) {
        val activePending = pending ?: return@LaunchedEffect
        if (!isFallbackTarget) return@LaunchedEffect
        withFrameNanos { }
        runCatching { bringIntoViewRequester.bringIntoView() }
        withFrameNanos { }

        if (canFocus) {
            val deadline = System.nanoTime() + FALLBACK_FOCUS_RETRY_WINDOW_NS
            var focused = false
            while (!focused && controller.pendingRequest?.requestId == activePending.requestId && System.nanoTime() < deadline) {
                focused = runCatching { anchorFocusRequester.requestFocus() }.getOrDefault(false)
                if (!focused) withFrameNanos { }
            }
        }
        controller.clearPending(activePending.requestId)
    }

    val isHighlighted = controller.highlightedKey == key
    val highlightAlpha by animateFloatAsState(
        targetValue = if (isHighlighted) 1f else 0f,
        animationSpec = tween(durationMillis = if (isHighlighted) 180 else 450),
        label = "settingsSearchHighlightAlpha"
    )
    val highlightColor = NuvioTheme.colors.Secondary
    val resolvedShape = shape ?: settingsRowShape()

    this
        .bringIntoViewRequester(bringIntoViewRequester)
        .focusProperties { this.canFocus = canFocus || holdsSearchFocus }
        .onFocusChanged { state ->
            if (holdsSearchFocus && !state.isFocused) holdsSearchFocus = false
        }
        .focusRequester(anchorFocusRequester)
        .drawWithContent {
            drawContent()
            if (highlightAlpha > 0.01f) {
                val outline = resolvedShape.createOutline(size, layoutDirection, this)
                drawOutline(
                    outline = outline,
                    color = highlightColor.copy(alpha = 0.16f * highlightAlpha)
                )
                drawOutline(
                    outline = outline,
                    color = highlightColor.copy(alpha = 0.85f * highlightAlpha),
                    style = Stroke(width = 2.dp.toPx())
                )
            }
        }
}

internal suspend fun LazyListState.scrollToSearchLazyKey(
    orderedKeys: List<String>,
    targetKey: String?
) {
    if (targetKey == null) return
    val index = orderedKeys.indexOf(targetKey)
    if (index >= 0) {
        runCatching { scrollToItem(index) }
    }
}
