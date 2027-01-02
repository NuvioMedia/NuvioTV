package com.nuvio.tv.ui.screens.home

import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import com.nuvio.tv.domain.model.MetaPreview
import kotlinx.coroutines.flow.first

@Immutable
internal data class CardEnrichedArt(
    val logo: String? = null,
    val backdropUrl: String? = null
)

@Stable
internal class EnrichedCardArtStore(
    initialMap: Map<String, MetaPreview> = emptyMap()
) {
    private var latestMap: Map<String, MetaPreview> = initialMap
    private val subscribers = HashMap<String, MutableList<MutableState<CardEnrichedArt>>>()

    fun currentArt(itemId: String): CardEnrichedArt {
        val meta = latestMap[itemId] ?: return CardEnrichedArt()
        return CardEnrichedArt(logo = meta.logo, backdropUrl = meta.backdropUrl)
    }

    fun register(itemId: String, state: MutableState<CardEnrichedArt>) {
        subscribers.getOrPut(itemId) { mutableListOf() }.add(state)
        val current = currentArt(itemId)
        if (state.value != current) {
            state.value = current
        }
    }

    fun unregister(itemId: String, state: MutableState<CardEnrichedArt>) {
        val list = subscribers[itemId] ?: return
        list.remove(state)
        if (list.isEmpty()) {
            subscribers.remove(itemId)
        }
    }

    fun publish(nextMap: Map<String, MetaPreview>) {
        latestMap = nextMap
        subscribers.forEach { (itemId, states) ->
            val next = currentArt(itemId)
            for (i in states.indices) {
                val st = states[i]
                if (st.value != next) {
                    st.value = next
                }
            }
        }
    }
}

@Stable
internal class TargetFocusStore {
    private var activeTargetA: String? = null
    private var activeTargetB: String? = null
    private val subscribers = HashMap<String, MutableList<MutableState<Boolean>>>()

    fun isTarget(slotKey: String): Boolean = slotKey == activeTargetA || slotKey == activeTargetB

    fun register(slotKey: String, state: MutableState<Boolean>) {
        subscribers.getOrPut(slotKey) { mutableListOf() }.add(state)
        val current = isTarget(slotKey)
        if (state.value != current) {
            state.value = current
        }
    }

    fun unregister(slotKey: String, state: MutableState<Boolean>) {
        val list = subscribers[slotKey] ?: return
        list.remove(state)
        if (list.isEmpty()) {
            subscribers.remove(slotKey)
        }
    }

    fun updateTargets(nextA: String?, nextB: String?) {
        val oldA = activeTargetA
        val oldB = activeTargetB
        if (oldA == nextA && oldB == nextB) return
        activeTargetA = nextA
        activeTargetB = nextB

        if (oldA != null && oldA != nextA && oldA != nextB) {
            notifySlot(oldA, false)
        }
        if (oldB != null && oldB != oldA && oldB != nextA && oldB != nextB) {
            notifySlot(oldB, false)
        }
        if (nextA != null && nextA != oldA && nextA != oldB) {
            notifySlot(nextA, true)
        }
        if (nextB != null && nextB != nextA && nextB != oldA && nextB != oldB) {
            notifySlot(nextB, true)
        }
    }

    private fun notifySlot(slotKey: String, isTarget: Boolean) {
        val states = subscribers[slotKey] ?: return
        for (i in states.indices) {
            val st = states[i]
            if (st.value != isTarget) {
                st.value = isTarget
            }
        }
    }

    companion object {
        fun slotKey(rowKey: String, index: Int): String = "$rowKey#$index"
    }
}

@Composable
internal fun FocusTargetClaimEffect(
    store: TargetFocusStore,
    rowKey: String,
    index: Int,
    requester: FocusRequester,
    isCardFocusedRef: BooleanArray
) {
    val slotKey = remember(rowKey, index) { TargetFocusStore.slotKey(rowKey, index) }
    val isTargetState = remember(store, slotKey) { mutableStateOf(store.isTarget(slotKey)) }
    DisposableEffect(store, slotKey) {
        store.register(slotKey, isTargetState)
        onDispose { store.unregister(slotKey, isTargetState) }
    }
    if (isTargetState.value) {
        LaunchedEffect(requester) {
            if (!isCardFocusedRef[0]) {
                runCatching { requester.requestFocus() }
            }
        }
    }
}

internal const val PLACEHOLDER_SHIMMER_DURATION_NANOS = 1_600_000_000L
internal const val PLACEHOLDER_SHIMMER_PARKED_OFFSET = 2f

internal fun computePlaceholderShimmerOffset(
    elapsedNanos: Long,
    durationScale: Float,
    durationNanos: Long = PLACEHOLDER_SHIMMER_DURATION_NANOS
): Float {
    if (!(durationScale > 0f) || durationNanos <= 0L) {
        return PLACEHOLDER_SHIMMER_PARKED_OFFSET
    }
    val elapsed = elapsedNanos.coerceAtLeast(0L)
    val scaledElapsed = elapsed.toDouble() / durationScale.toDouble()
    if (!scaledElapsed.isFinite()) return PLACEHOLDER_SHIMMER_PARKED_OFFSET
    val fraction = ((scaledElapsed % durationNanos.toDouble()) / durationNanos.toDouble()).toFloat()
    return -1f + 3f * fraction
}

internal class PlaceholderShimmerClock(
    private val durationNanos: Long = PLACEHOLDER_SHIMMER_DURATION_NANOS
) {
    private var startNanos: Long = Long.MIN_VALUE
    private var activeScale: Float = Float.NaN

    fun reset() {
        startNanos = Long.MIN_VALUE
        activeScale = Float.NaN
    }

    fun onFrame(frameNanos: Long, durationScale: Float): Float {
        if (!(durationScale > 0f) || durationNanos <= 0L) {
            reset()
            return PLACEHOLDER_SHIMMER_PARKED_OFFSET
        }
        if (startNanos == Long.MIN_VALUE || activeScale != durationScale) {
            startNanos = frameNanos
            activeScale = durationScale
        }
        return computePlaceholderShimmerOffset(
            elapsedNanos = frameNanos - startNanos,
            durationScale = durationScale,
            durationNanos = durationNanos
        )
    }
}

@Composable
internal fun SharedPlaceholderShimmerDriver(
    enabledState: State<Boolean>,
    targetOffset: MutableFloatState
) {
    if (!enabledState.value) return
    LaunchedEffect(targetOffset) {
        val motionScale = coroutineContext[MotionDurationScale]
        val clock = PlaceholderShimmerClock()
        while (true) {
            val scale = motionScale?.scaleFactor ?: 1f
            if (!(scale > 0f)) {
                targetOffset.floatValue = PLACEHOLDER_SHIMMER_PARKED_OFFSET
                clock.reset()
                if (motionScale == null) return@LaunchedEffect
                snapshotFlow { motionScale.scaleFactor }.first { it > 0f }
                continue
            }
            withInfiniteAnimationFrameNanos { frameNanos ->
                val currentScale = motionScale?.scaleFactor ?: 1f
                targetOffset.floatValue = clock.onFrame(frameNanos, currentScale)
            }
        }
    }
}

@Composable
internal fun NuvioFastText(
    text: String,
    style: TextStyle,
    color: Color,
    modifier: Modifier = Modifier,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip
) {
    val resolvedStyle = remember(style, color) {
        if (color != Color.Unspecified && style.color != color) style.copy(color = color) else style
    }
    BasicText(
        text = text,
        modifier = modifier,
        style = resolvedStyle,
        onTextLayout = null,
        overflow = overflow,
        maxLines = maxLines
    )
}
