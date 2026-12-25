package com.nuvio.tv.ui.pointer

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.calculateTargetValue
import androidx.compose.animation.core.tween
import androidx.compose.animation.splineBasedDecay
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.changedToDown
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.ExperimentalVelocityTrackerApi
import androidx.compose.ui.input.pointer.util.VelocityTracker
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.FilterChipDefaults
import androidx.tv.material3.IconButtonDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api

/**
 * Pointer long-press (~400ms) fallback for TV Material components, plus an
 * optional tap fallback for components that have no native pointer click.
 *
 * The Card/Button/IconButton/Surface/FilterChip wrappers below pass their
 * onClick straight to TV Material, which already handles pointer clicks, so they
 * use this modifier for long-press only. HeroCarousel and LightweightCard use a
 * custom semantics/focus node instead and pass onTap here as their only click path.
 *
 * When neither handler is supplied the modifier is returned untouched, so no
 * gesture detector is attached to components that need no pointer fallback.
 *
 * Evaluated in the FINAL pass; a consumed event cancels the fallback so there is
 * no double firing with a native onClick.
 */
/**
 * Contrast-aware hover hint that stays visible on dark, white, bright, and custom
 * theme surfaces.
 *
 * When [surfaceColor] is known, luminance (> 0.179f, matching CustomThemePalette)
 * selects dark ink on light surfaces and light ink on dark surfaces. When null
 * (generic TV Material wrappers whose container color is internal), mid-gray @ 20%
 * visibly lifts dark surfaces (~+10%) and darkens white/bright surfaces (~-10%).
 *
 * When [shape] is provided, draws the outline directly with a subtle 1dp edge stroke
 * (no offscreen pass, visible even on transparent containers and near-mid-gray).
 * When [shape] is null, blends with SrcAtop inside an offscreen layer so rounded
 * corners stay intact.
 */
private val NeutralHoverTint = Color(0xFF808080).copy(alpha = 0.20f)
private const val LIGHT_SURFACE_LUMINANCE_THRESHOLD = 0.179f

@Composable
fun Modifier.pointerHoverHighlight(
    shape: Shape? = null,
    surfaceColor: Color? = null
): Modifier = composed {
    var hovered by remember { mutableStateOf(false) }
    var focused by remember { mutableStateOf(false) }
    val dragActive by PointerInputMode.pointerDragActiveState
    // Never paint over focused chrome: the focus border/glow already marks the item and
    // the blend layer would flatten its rounded shape. Suppress during pointer drag to
    // avoid recomposition/focus churn while the list is scrolling under the cursor.
    val active = hovered && !focused && !dragActive
    val isLight = surfaceColor?.let { it.alpha > 0.2f && it.luminance() > LIGHT_SURFACE_LUMINANCE_THRESHOLD }
    val fillColor = when (isLight) {
        true -> Color.Black.copy(alpha = 0.10f)
        false -> Color.White.copy(alpha = 0.10f)
        null -> NeutralHoverTint
    }
    val strokeColor = when (isLight) {
        true -> Color.Black.copy(alpha = 0.24f)
        false -> Color.White.copy(alpha = 0.24f)
        null -> Color.White.copy(alpha = 0.22f)
    }
    if (dragActive && hovered) hovered = false
    this
        .pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    when (event.type) {
                        PointerEventType.Enter -> if (!PointerInputMode.pointerDragActive) hovered = true
                        PointerEventType.Exit -> hovered = false
                        PointerEventType.Move -> if (PointerInputMode.pointerDragActive) hovered = false
                        else -> Unit
                    }
                }
            }
        }
        .onFocusChanged { focused = it.isFocused }
        .then(
            if (shape != null) {
                Modifier.drawWithContent {
                    drawContent()
                    if (active) {
                        val outline = shape.createOutline(size, layoutDirection, this)
                        drawOutline(outline, color = fillColor)
                        drawOutline(outline, color = strokeColor, style = Stroke(width = 1.dp.toPx()))
                    }
                }
            } else {
                Modifier
                    .graphicsLayer {
                        compositingStrategy = if (active) CompositingStrategy.Offscreen else CompositingStrategy.Auto
                    }
                    .drawWithContent {
                        drawContent()
                        if (active) {
                            drawRect(color = fillColor, blendMode = BlendMode.SrcAtop)
                        }
                    }
            }
        )
}

/**
 * Gate for the sidebar's start-edge dwell strip on Classic/Grid home. Classic and Grid
 * put the hero's own Prev/Next tap zones at the screen edge; while the pointer is in that
 * band the generic strip must stand down so those zones receive the hover.
 * Main-thread only (pointer events and composition).
 */
object HeroEdgeGate {
    var zoneLayoutActive by mutableStateOf(false)
    var atTop by mutableStateOf(false)
    var heroBottomPx by mutableStateOf(0f)
    /** 0-based active hero slide; 0 means the hero's start edge has no Prev target. */
    var heroActiveIndex by mutableIntStateOf(0)
    /** Root-space top of the sidebar scaffold content Box, for converting heroBottomPx to a padding. */
    var rootTopPx: Float = 0f

    /**
     * True once the hero moves past its first slide: the hero's own start-edge Prev zone
     * owns the screen edge, so the sidebar dwell strip must not overlap the hero band.
     */
    val heroOwnsStartEdge: Boolean
        get() = zoneLayoutActive && atTop && heroBottomPx > 0f && heroActiveIndex > 0

    fun clearHero() {
        atTop = false
        heroBottomPx = 0f
        heroActiveIndex = 0
    }
}

/**
 * Fires [onDwell] once per pointer entry after hovering inside the target for [dwellMs],
 * without consuming any pointer events (so underlying clicks remain untouched).
 * Moving out before the dwell elapses cancels the trigger cleanly. The dwell only starts
 * on real pointer movement, so content scrolling under a stationary pointer cannot
 * trigger it. Disabling the modifier cancels any pending dwell immediately.
 */
fun Modifier.pointerDwellHover(
    enabled: Boolean,
    dwellMs: Long = 500L,
    onDwell: () -> Unit
): Modifier = composed {
    if (!enabled) return@composed this
    val currentOnDwell by rememberUpdatedState(onDwell)
    val scope = rememberCoroutineScope()
    pointerInput(dwellMs) {
        var dwellJob: Job? = null
        var fired = false
        var lastPosition: Offset? = null
        try {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val position = event.changes.firstOrNull()?.position
                    when (event.type) {
                        PointerEventType.Enter, PointerEventType.Move -> {
                            val previous = lastPosition
                            val pointerMoved = previous == null || position == null ||
                                (position - previous).getDistance() > 1f
                            if (position != null) lastPosition = position
                            if (pointerMoved && !fired && dwellJob == null) {
                                dwellJob = scope.launch {
                                    delay(dwellMs)
                                    dwellJob = null
                                    fired = true
                                    currentOnDwell()
                                }
                            }
                        }
                        PointerEventType.Exit -> {
                            dwellJob?.cancel()
                            dwellJob = null
                            fired = false
                        }
                        else -> Unit
                    }
                }
            }
        } finally {
            dwellJob?.cancel()
        }
    }
}

/**
 * Opt-in hover-to-focus. Default off: hover is visual only. Areas where moving focus is
 * harmless and wanted (sidebar, player controls) use [PointerHoverFocusScope] so focus
 * follows the pointer without dragging scrollable lists.
 */
val LocalPointerHoverFocus = compositionLocalOf { false }

private const val HOVER_SCROLL_SUPPRESS_SAFETY_MS = 250L

/**
 * Scoped controller that suppresses bring-into-view scrolling after a hover-triggered
 * focus request. Yields immediately on any key event (via [PointerInputMode.keyEventSeq])
 * and self-expires after [HOVER_SCROLL_SUPPRESS_SAFETY_MS] as a safety net so it can
 * never get stuck if the hovered item leaves composition.
 * Main-thread only (pointer events, key events, and bring-into-view all run on main).
 */
internal class HoverFocusScrollController {
    private var armedKeySeq: Long = -1L
    private var suppressUntilMs: Long = 0L

    val suppressScroll: Boolean
        get() = PointerInputMode.keyEventSeq == armedKeySeq &&
            android.os.SystemClock.uptimeMillis() < suppressUntilMs

    fun arm() {
        armedKeySeq = PointerInputMode.keyEventSeq
        suppressUntilMs = android.os.SystemClock.uptimeMillis() + HOVER_SCROLL_SUPPRESS_SAFETY_MS
    }

    fun clear() {
        suppressUntilMs = 0L
    }
}

private val LocalHoverFocusScrollController = compositionLocalOf<HoverFocusScrollController?> { null }

@OptIn(ExperimentalFoundationApi::class)
private class HoverSuppressedBringIntoViewSpec(
    private val delegate: BringIntoViewSpec,
    private val controller: HoverFocusScrollController
) : BringIntoViewSpec {
    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override val scrollAnimationSpec = delegate.scrollAnimationSpec

    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
        if (controller.suppressScroll || PointerInputMode.pointerDragActive) return 0f
        return delegate.calculateScrollDistance(offset, size, containerSize)
    }
}

/**
 * Enables hover-to-focus for [content] while wrapping the subtree's [LocalBringIntoViewSpec]
 * so hover-triggered focus never scrolls lists under the pointer. D-pad key events immediately
 * cancel suppression.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PointerHoverFocusScope(
    exitFocusRequester: FocusRequester? = LocalPointerHoverExitFocus.current,
    content: @Composable () -> Unit
) {
    val parentSpec = LocalBringIntoViewSpec.current
    val controller = remember { HoverFocusScrollController() }
    val gatedSpec = remember(parentSpec, controller) {
        HoverSuppressedBringIntoViewSpec(parentSpec, controller)
    }
    CompositionLocalProvider(
        LocalPointerHoverFocus provides true,
        LocalPointerHoverExitFocus provides exitFocusRequester,
        LocalHoverFocusScrollController provides controller,
        LocalBringIntoViewSpec provides gatedSpec,
        content = content
    )
}

/** Where focus goes when the pointer leaves a hovered component. Null keeps focus put. */
val LocalPointerHoverExitFocus = compositionLocalOf<FocusRequester?> { null }

@Composable
private fun Modifier.pointerHoverFocusIfEnabled(): Modifier {
    if (!LocalPointerHoverFocus.current) return this
    val focusRequester = remember { FocusRequester() }
    val exitRequester = LocalPointerHoverExitFocus.current
    val scrollController = LocalHoverFocusScrollController.current
    var hasFocus by remember { mutableStateOf(false) }
    return this
        .focusRequester(focusRequester)
        .onFocusChanged { hasFocus = it.isFocused }
        .pointerInput(focusRequester, exitRequester, scrollController) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    when (event.type) {
                        PointerEventType.Enter -> {
                            if (PointerInputMode.pointerDragActive) continue
                            scrollController?.arm()
                            runCatching { focusRequester.requestFocus() }
                                .onFailure { scrollController?.clear() }
                        }
                        PointerEventType.Exit ->
                            if (!PointerInputMode.pointerDragActive && hasFocus && exitRequester != null) {
                                runCatching { exitRequester.requestFocus() }
                            }
                        PointerEventType.Move -> {
                            if (PointerInputMode.pointerDragActive) scrollController?.clear()
                        }
                        else -> Unit
                    }
                }
            }
        }
}

/**
 * Which input mode is active. Focus chrome is only drawn during key (D-pad/remote)
 * navigation, matching NuvioDesktop's `rememberIsControllerNavigationActive`; pointer
 * hover gets its own visual instead.
 */
object PointerInputMode {
    val keyNavigationActive = mutableStateOf(true)
    /** True while a mouse carousel drag/fling owns scrolling. Main thread only. */
    val pointerDragActiveState = mutableStateOf(false)
    var pointerDragActive: Boolean
        get() = pointerDragActiveState.value
        set(value) { pointerDragActiveState.value = value }
    /** Monotonic counter incremented on every key event so hover scroll gates yield instantly. */
    var keyEventSeq: Long = 0L
        private set

    fun onKeyEvent() {
        keyEventSeq++
        keyNavigationActive.value = true
    }

    fun onPointerEvent() {
        keyNavigationActive.value = false
    }
}

/**
 * BringIntoViewSpec with an edge margin, ported from NuvioDesktop's
 * EdgeMarginBringIntoViewSpec: focused items scroll to 48dp from the edge instead of
 * hugging it. Delegates to the platform default for the actual math.
 */
@OptIn(ExperimentalFoundationApi::class)
class EdgeMarginBringIntoViewSpec(
    private val margin: Float,
    private val delegate: BringIntoViewSpec
) : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
        val edge = if (size + margin * 2 <= containerSize) margin else 0f
        return delegate.calculateScrollDistance(offset - edge, size + edge * 2, containerSize)
    }
}

fun Modifier.pointerTapFallback(
    onLongPress: (() -> Unit)? = null,
    onTap: (() -> Unit)? = null
): Modifier =
    if (onLongPress == null && onTap == null) {
        this
    } else {
        pointerInput(Unit) {
            awaitEachGesture {
                var down: PointerInputChange? = null
                var secondaryButton = false
                while (down == null) {
                    val event = awaitPointerEvent(PointerEventPass.Final)
                    // TV Material's clickable consumes the down in the Main pass. A plain
                    // changedToDown() requires an unconsumed change and never sees it,
                    // which silently disabled every wrapped button's tap fallback.
                    val pressed = event.changes.firstOrNull { it.changedToDownIgnoreConsumed() }
                    if (pressed != null) {
                        down = pressed
                        // Right click acts like long press (context menu on cards).
                        secondaryButton = event.buttons.isSecondaryPressed
                    }
                }
                val downChange = down ?: return@awaitEachGesture
                PointerInputMode.onPointerEvent()
                val startMs = android.os.SystemClock.uptimeMillis()
                val longMs = viewConfiguration.longPressTimeoutMillis
                var cancelled = false
                var longFired = false
                while (true) {
                    val event = if (onLongPress != null && !longFired && !cancelled) {
                        val remaining = (longMs - (android.os.SystemClock.uptimeMillis() - startMs)).coerceAtLeast(1L)
                        withTimeoutOrNull(remaining) { awaitPointerEvent(PointerEventPass.Final) }
                    } else {
                        awaitPointerEvent(PointerEventPass.Final)
                    }
                    if (event == null) {
                        longFired = true
                        onLongPress?.invoke()
                        continue
                    }
                    val change = event.changes.firstOrNull { it.id == downChange.id } ?: break
                    if (change.changedToUpIgnoreConsumed()) {
                        // The raw clickable on cards like ProfileCard consumes the release
                        // in an earlier pass. changedToUp() would report false and silently
                        // drop both right-click and the tap fallback.
                        if (!cancelled && !longFired) {
                            if (secondaryButton) onLongPress?.invoke() else onTap?.invoke()
                        }
                        break
                    }
                    // Released but consumed by someone else: the gesture is over, do not wait for the next one.
                    if (!change.pressed) break
                    if (change.isConsumed ||
                        (change.position - downChange.position).getDistance() > viewConfiguration.touchSlop * 3f
                    ) cancelled = true
                }
            }
        }
    }

private const val MIN_FLING_VELOCITY_PX_PER_SEC = 150f

/** Per-screen drag-axis arbiter. When present, horizontal/vertical drag modifiers lock to the first axis past slop. */
class AxisArbiter {
    var axis: Int = 0 // 0 undecided, 1 horizontal, 2 vertical
}

/**
 * Mouse-only 1:1 horizontal drag for carousel LazyRows. Touch keeps Compose's native
 * scroll/fling. Past touchSlop the moves are consumed in the Initial pass, so the row's
 * own scroll handler never sees them; the list tracks the cursor pixel-for-pixel and a
 * quick release flings with the usual decay.
 */
@OptIn(ExperimentalVelocityTrackerApi::class)
private fun Modifier.pointerDragScrollCore(
    key: Any,
    horizontal: Boolean,
    arbiter: AxisArbiter?,
    onDelta: (Float) -> Unit,
    onFling: suspend (Float, Int) -> Unit
): Modifier =
    pointerInput(key, horizontal, arbiter) {
        val scope = CoroutineScope(coroutineContext)
        val tracker = VelocityTracker()
        val decay = splineBasedDecay<Float>(this)
        var flingJob: Job? = null
        try {
            awaitEachGesture {
                flingJob?.cancel()
                flingJob = null
                var down: PointerInputChange? = null
                var primary = false
                while (down == null) {
                    val downEvent = awaitPointerEvent(PointerEventPass.Initial)
                    val candidate = downEvent.changes.firstOrNull { it.changedToDownIgnoreConsumed() }
                    if (candidate != null) {
                        down = candidate
                        primary = downEvent.buttons.isPrimaryPressed
                    }
                }
                val downChange = down ?: return@awaitEachGesture
                if (downChange.type != PointerType.Mouse || !primary) return@awaitEachGesture
                if (PointerInputMode.pointerDragActive) return@awaitEachGesture
                tracker.resetTracking()
                tracker.addPosition(downChange.uptimeMillis, downChange.position)
                var totalMain = 0f
                var totalCross = 0f
                var dragging = false
                val keySeq = PointerInputMode.keyEventSeq
                val myAxis = if (horizontal) 1 else 2
                try {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val change = event.changes.firstOrNull { it.id == downChange.id } ?: break
                        val delta = change.position - change.previousPosition
                        val dMain = if (horizontal) delta.x else delta.y
                        val originCross = if (horizontal) downChange.position.y else downChange.position.x
                        val currentCross = if (horizontal) change.position.y else change.position.x
                        // total from origin for axis lock; dMain is per-frame (stable root-space delta)
                        totalMain += dMain
                        totalCross = currentCross - originCross
                        tracker.addPosition(change.uptimeMillis, change.position)
                        if (!dragging) {
                            if (PointerInputMode.pointerDragActive) break
                            val slop = viewConfiguration.touchSlop
                            val hitSlop = abs(totalMain) >= slop || abs(totalCross) >= slop
                            if (hitSlop) {
                                if (arbiter != null) {
                                    if (arbiter.axis == 0) {
                                        arbiter.axis = if (abs(totalCross) > abs(totalMain)) (if (horizontal) 2 else 1) else myAxis
                                    }
                                    if (arbiter.axis != myAxis) break
                                    if (abs(totalMain) >= slop) {
                                        dragging = true
                                        PointerInputMode.pointerDragActive = true
                                    }
                                } else {
                                    if (abs(totalCross) > abs(totalMain)) break
                                    if (abs(totalMain) >= slop) {
                                        dragging = true
                                        PointerInputMode.pointerDragActive = true
                                    }
                                }
                            }
                        }
                        if (dragging) {
                            change.consume()
                            onDelta(-dMain)
                        }
                        if (!change.pressed || !event.buttons.isPrimaryPressed) break
                    }
                } finally {
                    if (dragging) PointerInputMode.pointerDragActive = false
                    if (arbiter?.axis == myAxis) arbiter.axis = 0
                }
                if (!dragging) return@awaitEachGesture
                val v = tracker.calculateVelocity()
                val scrollVelocity = -(if (horizontal) v.x else v.y)
                if (PointerInputMode.keyEventSeq == keySeq &&
                    abs(scrollVelocity) > MIN_FLING_VELOCITY_PX_PER_SEC
                ) {
                    val target = decay.calculateTargetValue(0f, scrollVelocity)
                    val duration = (abs(scrollVelocity) / 3f).coerceIn(200f, 700f).toInt()
                    flingJob = scope.launch { onFling(target, duration) }
                }
            }
        } finally {
            flingJob?.cancel()
        }
    }

/** Mouse-only 1:1 horizontal drag for carousel LazyRows. */
fun Modifier.pointerHorizontalDragScroll(
    state: LazyListState,
    arbiter: AxisArbiter? = null
): Modifier =
    pointerDragScrollCore(
        key = state,
        horizontal = true,
        arbiter = arbiter,
        onDelta = { state.dispatchRawDelta(it) },
        onFling = { target, duration ->
            state.animateScrollBy(target, tween(duration, easing = FastOutSlowInEasing))
        }
    )

/** Same drag/fling behavior for horizontally scrollable tab strips. */
fun Modifier.pointerHorizontalDragScroll(
    state: ScrollState,
    arbiter: AxisArbiter? = null
): Modifier =
    pointerDragScrollCore(
        key = state,
        horizontal = true,
        arbiter = arbiter,
        onDelta = { state.dispatchRawDelta(it) },
        onFling = { target, duration ->
            state.animateScrollBy(target, tween(duration, easing = FastOutSlowInEasing))
        }
    )

/** Mouse-only 1:1 vertical drag for LazyColumn/LazyGrid/ScrollState. */
fun Modifier.pointerVerticalDragScroll(
    state: LazyListState,
    arbiter: AxisArbiter? = null
): Modifier =
    pointerDragScrollCore(
        key = state,
        horizontal = false,
        arbiter = arbiter,
        onDelta = { state.dispatchRawDelta(it) },
        onFling = { target, duration ->
            state.animateScrollBy(target, tween(duration, easing = FastOutSlowInEasing))
        }
    )

fun Modifier.pointerVerticalDragScroll(
    state: LazyGridState,
    arbiter: AxisArbiter? = null
): Modifier =
    pointerDragScrollCore(
        key = state,
        horizontal = false,
        arbiter = arbiter,
        onDelta = { state.dispatchRawDelta(it) },
        onFling = { target, duration ->
            state.animateScrollBy(target, tween(duration, easing = FastOutSlowInEasing))
        }
    )

fun Modifier.pointerVerticalDragScroll(
    state: ScrollState,
    arbiter: AxisArbiter? = null
): Modifier =
    pointerDragScrollCore(
        key = state,
        horizontal = false,
        arbiter = arbiter,
        onDelta = { state.dispatchRawDelta(it) },
        onFling = { target, duration ->
            state.animateScrollBy(target, tween(duration, easing = FastOutSlowInEasing))
        }
    )

private const val SCROLL_STEP_INTERVAL_MS = 200L

/**
 * Reports horizontal scroll (controller thumbstick or mouse wheel) as -1 (back) or 1 (forward),
 * at most once every [intervalMs]. Scroll already consumed by a child, such as a row, is ignored.
 */
fun Modifier.horizontalScrollSteps(
    intervalMs: Long = SCROLL_STEP_INTERVAL_MS,
    onStep: (Int) -> Unit
): Modifier =
    pointerInput(intervalMs) {
        var lastStepMs = 0L
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Final)
                if (event.type != PointerEventType.Scroll) continue
                val change = event.changes.firstOrNull() ?: continue
                if (change.isConsumed) continue
                val delta = change.scrollDelta
                val now = android.os.SystemClock.uptimeMillis()
                if (abs(delta.x) > abs(delta.y) && now - lastStepMs >= intervalMs) {
                    lastStepMs = now
                    onStep(if (delta.x > 0f) 1 else -1)
                }
            }
        }
    }

/**
 * Pointer controls for a full-screen video: tap, pointer movement, and horizontal scroll
 * (controller thumbstick or mouse wheel) reported as -1 (back) or 1 (forward).
 */
fun Modifier.videoPointerControls(
    onTap: () -> Unit,
    onPointerMove: () -> Unit,
    onScrollStep: (Int) -> Unit
): Modifier =
    pointerTapFallback(onTap = onTap)
        .horizontalScrollSteps(onStep = onScrollStep)
        .pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Final)
                    when (event.type) {
                        PointerEventType.Move, PointerEventType.Enter -> onPointerMove()
                        else -> Unit
                    }
                }
            }
        }

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun Card(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    onPointerLongClick: (() -> Unit)? = null,
    shape: androidx.tv.material3.CardShape = CardDefaults.shape(),
    colors: androidx.tv.material3.CardColors = CardDefaults.colors(),
    scale: androidx.tv.material3.CardScale = CardDefaults.scale(),
    border: androidx.tv.material3.CardBorder = CardDefaults.border(),
    glow: androidx.tv.material3.CardGlow = CardDefaults.glow(),
    interactionSource: MutableInteractionSource? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val currentOnClick by rememberUpdatedState(onClick)
    androidx.tv.material3.Card(
        onClick = onClick,
        modifier = modifier.pointerHoverFocusIfEnabled().pointerHoverHighlight().pointerTapFallback(onLongPress = onPointerLongClick ?: onLongClick, onTap = { currentOnClick() }),
        onLongClick = onLongClick,
        shape = shape,
        colors = colors,
        scale = scale,
        border = border,
        glow = glow,
        interactionSource = interactionSource,
        content = content
    )
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun Button(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    onPointerLongClick: (() -> Unit)? = null,
    enabled: Boolean = true,
    shape: androidx.tv.material3.ButtonShape = ButtonDefaults.shape(),
    colors: androidx.tv.material3.ButtonColors = ButtonDefaults.colors(),
    scale: androidx.tv.material3.ButtonScale = ButtonDefaults.scale(),
    border: androidx.tv.material3.ButtonBorder = ButtonDefaults.border(),
    glow: androidx.tv.material3.ButtonGlow = ButtonDefaults.glow(),
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
    interactionSource: MutableInteractionSource? = null,
    content: @Composable RowScope.() -> Unit
) {
    val currentOnClick by rememberUpdatedState(onClick)
    val currentEnabled by rememberUpdatedState(enabled)
    androidx.tv.material3.Button(
        onClick = onClick,
        modifier = modifier.pointerHoverFocusIfEnabled().pointerHoverHighlight().pointerTapFallback(onLongPress = onPointerLongClick ?: onLongClick, onTap = { if (currentEnabled) currentOnClick() }),
        onLongClick = onLongClick,
        enabled = enabled,
        shape = shape,
        colors = colors,
        scale = scale,
        border = border,
        glow = glow,
        contentPadding = contentPadding,
        interactionSource = interactionSource,
        content = content
    )
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun IconButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    onPointerLongClick: (() -> Unit)? = null,
    enabled: Boolean = true,
    scale: androidx.tv.material3.ButtonScale = IconButtonDefaults.scale(),
    glow: androidx.tv.material3.ButtonGlow = IconButtonDefaults.glow(),
    shape: androidx.tv.material3.ButtonShape = IconButtonDefaults.shape(),
    colors: androidx.tv.material3.ButtonColors = IconButtonDefaults.colors(),
    border: androidx.tv.material3.ButtonBorder = IconButtonDefaults.border(),
    interactionSource: MutableInteractionSource? = null,
    content: @Composable BoxScope.() -> Unit
) {
    val currentOnClick by rememberUpdatedState(onClick)
    val currentEnabled by rememberUpdatedState(enabled)
    androidx.tv.material3.IconButton(
        onClick = onClick,
        modifier = modifier.pointerHoverFocusIfEnabled().pointerHoverHighlight().pointerTapFallback(onLongPress = onPointerLongClick ?: onLongClick, onTap = { if (currentEnabled) currentOnClick() }),
        onLongClick = onLongClick,
        enabled = enabled,
        scale = scale,
        glow = glow,
        shape = shape,
        colors = colors,
        border = border,
        interactionSource = interactionSource,
        content = content
    )
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun Surface(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    onPointerLongClick: (() -> Unit)? = null,
    enabled: Boolean = true,
    tonalElevation: Dp = 0.dp,
    shape: androidx.tv.material3.ClickableSurfaceShape = ClickableSurfaceDefaults.shape(),
    colors: androidx.tv.material3.ClickableSurfaceColors = ClickableSurfaceDefaults.colors(),
    scale: androidx.tv.material3.ClickableSurfaceScale = ClickableSurfaceDefaults.scale(),
    border: androidx.tv.material3.ClickableSurfaceBorder = ClickableSurfaceDefaults.border(),
    glow: androidx.tv.material3.ClickableSurfaceGlow = ClickableSurfaceDefaults.glow(),
    interactionSource: MutableInteractionSource? = null,
    content: @Composable BoxScope.() -> Unit
) {
    val currentOnClick by rememberUpdatedState(onClick)
    val currentEnabled by rememberUpdatedState(enabled)
    androidx.tv.material3.Surface(
        onClick = onClick,
        modifier = modifier.pointerHoverFocusIfEnabled().pointerHoverHighlight().pointerTapFallback(onLongPress = onPointerLongClick ?: onLongClick, onTap = { if (currentEnabled) currentOnClick() }),
        onLongClick = onLongClick,
        enabled = enabled,
        tonalElevation = tonalElevation,
        shape = shape,
        colors = colors,
        scale = scale,
        border = border,
        glow = glow,
        interactionSource = interactionSource,
        content = content
    )
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun FilterChip(
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onLongClick: (() -> Unit)? = null,
    onPointerLongClick: (() -> Unit)? = null,
    leadingIcon: (@Composable () -> Unit)? = null,
    trailingIcon: (@Composable () -> Unit)? = null,
    shape: androidx.tv.material3.SelectableChipShape = FilterChipDefaults.shape(),
    colors: androidx.tv.material3.SelectableChipColors = FilterChipDefaults.colors(),
    scale: androidx.tv.material3.SelectableChipScale = FilterChipDefaults.scale(),
    border: androidx.tv.material3.SelectableChipBorder = FilterChipDefaults.border(),
    glow: androidx.tv.material3.SelectableChipGlow = FilterChipDefaults.glow(),
    interactionSource: MutableInteractionSource? = null,
    content: @Composable () -> Unit
) {
    val currentOnClick by rememberUpdatedState(onClick)
    val currentEnabled by rememberUpdatedState(enabled)
    androidx.tv.material3.FilterChip(
        selected = selected,
        onClick = onClick,
        modifier = modifier.pointerHoverFocusIfEnabled().pointerHoverHighlight().pointerTapFallback(onLongPress = onPointerLongClick ?: onLongClick, onTap = { if (currentEnabled) currentOnClick() }),
        enabled = enabled,
        onLongClick = onLongClick,
        leadingIcon = leadingIcon,
        trailingIcon = trailingIcon,
        shape = shape,
        colors = colors,
        scale = scale,
        border = border,
        glow = glow,
        interactionSource = interactionSource,
        content = content
    )
}
