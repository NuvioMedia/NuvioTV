package com.nuvio.tv.ui.components

import com.nuvio.tv.ui.pointer.PointerInputMode
import com.nuvio.tv.ui.pointer.pointerTapFallback
import android.os.Build
import android.view.KeyEvent as AndroidKeyEvent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusEventModifierNode
import androidx.compose.ui.focus.FocusState
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyInputModifierNode
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.SemanticsModifierNode
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.node.invalidatePlacement
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Border
import androidx.tv.material3.Glow
import androidx.tv.material3.LocalContentColor
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.contentColorFor
import androidx.tv.material3.surfaceColorAtElevation
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Drop-in replacement for tv-material `Card` as the home rows configure it: one [shape] and
 * [containerColor] for every state, [focusedBorder] while focused or pressed, [focusedGlow]
 * while focused, and optional [focusedScale].
 *
 * Focus, D-pad select, and semantics live in a lightweight node before `.focusable()`, while
 * z-index, scale layer, glow, and border live in a single [LayoutModifierNode] / [DrawModifierNode]
 * after `.focusable()` linked via a minimal [LightweightCardFocusBridge]. Keeping `.focusable()`
 * outside the scale layer ensures bringIntoView and focus rects use unscaled layout coordinates,
 * while preserving a single layout coordinator and zero recompositions on focus/unfocus/press.
 */
@Composable
fun LightweightCard(
    onClick: () -> Unit,
    shape: Shape,
    containerColor: Color,
    modifier: Modifier = Modifier,
    onPointerLongClick: (() -> Unit)? = null,
    focusedBorder: Border = Border.None,
    focusedGlow: Glow = Glow.None,
    focusedScale: Float = 1f,
    suppressFocusChrome: State<Boolean>? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val currentOnClick by rememberUpdatedState(onClick)
    val currentOnLongClick by rememberUpdatedState(onPointerLongClick)
    val cardModifier = buildLightweightCardModifier(
        onClick = onClick,
        shape = shape,
        containerColor = containerColor,
        modifier = modifier.pointerTapFallback(onLongPress = currentOnLongClick, onTap = { currentOnClick() }),
        focusedBorder = focusedBorder,
        focusedGlow = focusedGlow,
        focusedScale = focusedScale,
        suppressFocusChrome = suppressFocusChrome
    )
    CompositionLocalProvider(LocalContentColor provides contentColorFor(containerColor)) {
        Column(modifier = cardModifier, content = content)
    }
}

@Composable
fun LightweightBoxCard(
    onClick: () -> Unit,
    shape: Shape,
    containerColor: Color,
    modifier: Modifier = Modifier,
    onPointerLongClick: (() -> Unit)? = null,
    focusedBorder: Border = Border.None,
    focusedGlow: Glow = Glow.None,
    focusedScale: Float = 1f,
    suppressFocusChrome: State<Boolean>? = null,
    contentModifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit
) {
    val currentOnClick by rememberUpdatedState(onClick)
    val currentOnLongClick by rememberUpdatedState(onPointerLongClick)
    val cardModifier = buildLightweightCardModifier(
        onClick = onClick,
        shape = shape,
        containerColor = containerColor,
        modifier = modifier.pointerTapFallback(onLongPress = currentOnLongClick, onTap = { currentOnClick() }),
        focusedBorder = focusedBorder,
        focusedGlow = focusedGlow,
        focusedScale = focusedScale,
        suppressFocusChrome = suppressFocusChrome,
        contentModifier = contentModifier
    )
    CompositionLocalProvider(LocalContentColor provides contentColorFor(containerColor)) {
        Box(modifier = cardModifier, content = content)
    }
}

@Composable
private fun buildLightweightCardModifier(
    onClick: () -> Unit,
    shape: Shape,
    containerColor: Color,
    modifier: Modifier,
    focusedBorder: Border,
    focusedGlow: Glow,
    focusedScale: Float,
    suppressFocusChrome: State<Boolean>?,
    contentModifier: Modifier = Modifier
): Modifier {
    val hasEligibleGlow = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
        focusedGlow != Glow.None &&
        focusedGlow.elevation > 0.dp
    val glowColor: Color
    val glowBlurRadiusPx: Float
    if (hasEligibleGlow) {
        glowColor = if (focusedGlow.elevationColor == MaterialTheme.colorScheme.surface) {
            MaterialTheme.colorScheme.surfaceColorAtElevation(focusedGlow.elevation)
        } else {
            focusedGlow.elevationColor
        }
        glowBlurRadiusPx = with(LocalDensity.current) { focusedGlow.elevation.toPx() }
    } else {
        glowColor = Color.Transparent
        glowBlurRadiusPx = 0f
    }

    val bridge = remember { LightweightCardFocusBridge() }

    return modifier
        .pointerInput(bridge) {
            // Hover only drives the visual chrome; it never moves focus.
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    when (event.type) {
                        PointerEventType.Enter -> {
                            PointerInputMode.onPointerEvent()
                            bridge.updateHovered(true)
                        }
                        PointerEventType.Exit -> bridge.updateHovered(false)
                        else -> Unit
                    }
                }
            }
        }
        .then(
            LightweightCardFocusElement(
                bridge = bridge,
                onClick = onClick
            )
        )
        .focusable(interactionSource = null)
        .then(
            LightweightCardVisualElement(
                bridge = bridge,
                shape = shape,
                focusedBorder = focusedBorder,
                hasEligibleGlow = hasEligibleGlow,
                glowBlurRadiusPx = glowBlurRadiusPx,
                glowColor = glowColor,
                focusedScale = focusedScale,
                suppressFocusChrome = suppressFocusChrome
            )
        )
        .background(containerColor, shape)
        .graphicsLayer {
            this.shape = shape
            clip = true
        }
        .then(contentModifier)
}

private const val FOCUSED_Z_INDEX = 0.5f
private val Z_INDEX_SPRING = spring(visibilityThreshold = 0.01f)
private const val FOCUS_SCALE_DURATION_MS = 300
private const val UNFOCUS_SCALE_DURATION_MS = 150
private val SCALE_EASING = CubicBezierEasing(0f, 0f, 0.2f, 1f)
private const val NON_FOCUSED_Z_INDEX = 0f

private val SELECT_KEY_CODES = intArrayOf(
    AndroidKeyEvent.KEYCODE_DPAD_CENTER,
    AndroidKeyEvent.KEYCODE_ENTER,
    AndroidKeyEvent.KEYCODE_NUMPAD_ENTER
)

// The shape a Border gets when none is passed; it means "use the card's shape".
private val DefaultBorderShape = Border(Border.None.border).shape

private class OutlineCache {
    private var outline: Outline? = null
    private var shape: Shape? = null
    private var size = Size.Unspecified
    private var layoutDirection: LayoutDirection? = null
    private var density: Density? = null

    fun get(shape: Shape, size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val cached = outline
        if (cached != null && shape == this.shape && size == this.size &&
            layoutDirection == this.layoutDirection && density == this.density
        ) {
            return cached
        }
        this.shape = shape
        this.size = size
        this.layoutDirection = layoutDirection
        this.density = density
        return shape.createOutline(size, layoutDirection, density).also { outline = it }
    }
}

private class LightweightCardFocusBridge {
    var focused: Boolean = false
        private set
    var pressed: Boolean = false
        private set
    var hovered: Boolean = false
        private set
    var visualNode: LightweightCardVisualNode? = null

    fun updateHovered(nowHovered: Boolean) {
        if (hovered == nowHovered) return
        hovered = nowHovered
        visualNode?.onHoverChanged(nowHovered)
    }

    fun updateFocused(nowFocused: Boolean) {
        if (focused == nowFocused) return
        focused = nowFocused
        if (!nowFocused && pressed) {
            pressed = false
        }
        visualNode?.onFocusChanged(nowFocused)
    }

    fun updatePressed(nowPressed: Boolean) {
        if (pressed == nowPressed) return
        pressed = nowPressed
        visualNode?.onPressChanged(nowPressed)
    }

    fun clearInteractionState() {
        focused = false
        pressed = false
        hovered = false
    }
}

private data class LightweightCardFocusElement(
    val bridge: LightweightCardFocusBridge,
    val onClick: () -> Unit
) : ModifierNodeElement<LightweightCardFocusNode>() {
    override fun create() = LightweightCardFocusNode(
        bridge = bridge,
        onClick = onClick
    )

    override fun update(node: LightweightCardFocusNode) {
        node.update(
            bridge = bridge,
            onClick = onClick
        )
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "lightweightCardFocus"
    }
}

private class LightweightCardFocusNode(
    private var bridge: LightweightCardFocusBridge,
    private var onClick: () -> Unit
) : FocusEventModifierNode,
    KeyInputModifierNode,
    SemanticsModifierNode,
    Modifier.Node() {

    override val shouldAutoInvalidate: Boolean = false
    override val shouldMergeDescendantSemantics: Boolean = true

    fun update(
        bridge: LightweightCardFocusBridge,
        onClick: () -> Unit
    ) {
        if (this.bridge !== bridge) {
            this.bridge.clearInteractionState()
            this.bridge = bridge
        }
        this.onClick = onClick
    }

    override fun onDetach() {
        bridge.clearInteractionState()
    }

    override fun onReset() {
        bridge.clearInteractionState()
    }

    override fun onFocusEvent(focusState: FocusState) {
        bridge.updateFocused(focusState.isFocused)
    }

    override fun onPreKeyEvent(event: KeyEvent): Boolean = false

    override fun onKeyEvent(event: KeyEvent): Boolean {
        val native = event.nativeKeyEvent
        if (native.keyCode !in SELECT_KEY_CODES) return false
        when (native.action) {
            AndroidKeyEvent.ACTION_DOWN -> if (native.repeatCount == 0) {
                bridge.updatePressed(true)
            }
            AndroidKeyEvent.ACTION_UP -> {
                bridge.updatePressed(false)
                onClick()
            }
        }
        return true
    }

    override fun SemanticsPropertyReceiver.applySemantics() {
        onClick {
            onClick()
            true
        }
        onLongClick { false }
    }
}

private data class LightweightCardVisualElement(
    val bridge: LightweightCardFocusBridge,
    val shape: Shape,
    val focusedBorder: Border,
    val hasEligibleGlow: Boolean,
    val glowBlurRadiusPx: Float,
    val glowColor: Color,
    val focusedScale: Float,
    val suppressFocusChrome: State<Boolean>?
) : ModifierNodeElement<LightweightCardVisualNode>() {
    override fun create() = LightweightCardVisualNode(
        bridge = bridge,
        shape = shape,
        focusedBorder = focusedBorder,
        hasEligibleGlow = hasEligibleGlow,
        glowBlurRadiusPx = glowBlurRadiusPx,
        glowColor = glowColor,
        focusedScale = focusedScale,
        suppressFocusChrome = suppressFocusChrome
    )

    override fun update(node: LightweightCardVisualNode) {
        node.update(
            bridge = bridge,
            shape = shape,
            focusedBorder = focusedBorder,
            hasEligibleGlow = hasEligibleGlow,
            glowBlurRadiusPx = glowBlurRadiusPx,
            glowColor = glowColor,
            focusedScale = focusedScale,
            suppressFocusChrome = suppressFocusChrome
        )
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "lightweightCardVisual"
    }
}

private class LightweightCardVisualNode(
    private var bridge: LightweightCardFocusBridge,
    private var shape: Shape,
    private var focusedBorder: Border,
    private var hasEligibleGlow: Boolean,
    private var glowBlurRadiusPx: Float,
    private var glowColor: Color,
    private var focusedScale: Float,
    private var suppressFocusChrome: State<Boolean>?
) : LayoutModifierNode,
    DrawModifierNode,
    Modifier.Node() {

    private var focused: Boolean = false
    private var pressed: Boolean = false
    private var hovered: Boolean = false
    private var chromeEpoch: Int = 0
    private val chromeVersion = mutableIntStateOf(0)
    private var directZIndex: Float = NON_FOCUSED_Z_INDEX
    private var zIndexAnimatable: Animatable<Float, AnimationVector1D>? = null
    private var zIndexJob: Job? = null
    private var scaleAnimatable: Animatable<Float, AnimationVector1D>? = null
    private var scaleJob: Job? = null

    private var glowPaint: Paint? = null
    private val glowOutlineCache = OutlineCache()
    private val borderOutlineCache = OutlineCache()
    private var borderStroke: Stroke? = null

    override val shouldAutoInvalidate: Boolean = false

    init {
        if (hasEligibleGlow) {
            applyGlowShadowLayer()
        }
    }

    fun update(
        bridge: LightweightCardFocusBridge,
        shape: Shape,
        focusedBorder: Border,
        hasEligibleGlow: Boolean,
        glowBlurRadiusPx: Float,
        glowColor: Color,
        focusedScale: Float,
        suppressFocusChrome: State<Boolean>?
    ) {
        val prevBorder = this.focusedBorder
        val prevShape = this.shape
        val prevHasGlow = this.hasEligibleGlow
        val prevGlowBlur = this.glowBlurRadiusPx
        val prevGlowColor = this.glowColor
        val prevScale = this.focusedScale
        val prevSuppress = this.suppressFocusChrome

        val bridgeChanged = this.bridge !== bridge
        if (bridgeChanged) {
            if (this.bridge.visualNode === this) this.bridge.visualNode = null
            this.bridge = bridge
            if (isAttached) bridge.visualNode = this
        }
        this.shape = shape
        this.focusedBorder = focusedBorder
        this.hasEligibleGlow = hasEligibleGlow
        this.glowBlurRadiusPx = glowBlurRadiusPx
        this.glowColor = glowColor
        this.focusedScale = focusedScale
        this.suppressFocusChrome = suppressFocusChrome

        if (hasEligibleGlow && (!prevHasGlow || prevGlowBlur != glowBlurRadiusPx || prevGlowColor != glowColor)) {
            applyGlowShadowLayer()
        }
        if (bridgeChanged) {
            reconcileFromBridge(invalidateChromeAlways = true)
            return
        }
        if (prevScale != focusedScale && focused && !pressed && isAttached && (focusedScale != 1f || scaleAnimatable != null)) {
            animateScaleTo(focusedScale, if (focusedScale != 1f) FOCUS_SCALE_DURATION_MS else UNFOCUS_SCALE_DURATION_MS)
        }
        if (isAttached && (focused || pressed)) {
            if (prevBorder != focusedBorder || prevShape != shape || prevHasGlow != hasEligibleGlow ||
                prevGlowBlur != glowBlurRadiusPx || prevGlowColor != glowColor || prevSuppress != suppressFocusChrome
            ) {
                invalidateChrome()
            }
        }
    }

    private fun invalidateChrome() {
        if (!isAttached) return
        chromeVersion.intValue = ++chromeEpoch
        invalidateDraw()
    }

    private fun applyGlowShadowLayer() {
        val paint = glowPaint ?: Paint().also { glowPaint = it }
        val frameworkPaint = paint.asFrameworkPaint()
        frameworkPaint.color = glowColor.copy(alpha = 0f).toArgb()
        frameworkPaint.setShadowLayer(glowBlurRadiusPx, 0f, 0f, glowColor.toArgb())
    }

    private fun applyZIndexTarget(nowFocused: Boolean) {
        val zTarget = if (nowFocused) FOCUSED_Z_INDEX else NON_FOCUSED_Z_INDEX
        val needsZSpring = focusedScale != 1f || hasEligibleGlow || zIndexAnimatable != null
        if (needsZSpring) {
            if (isAttached) {
                val anim = zIndexAnimatable ?: Animatable(directZIndex).also {
                    zIndexAnimatable = it
                    invalidatePlacement()
                }
                zIndexJob?.cancel()
                zIndexJob = coroutineScope.launch {
                    anim.animateTo(zTarget, Z_INDEX_SPRING)
                }
            } else {
                zIndexJob?.cancel()
                zIndexJob = null
                zIndexAnimatable = null
                directZIndex = zTarget
            }
        } else {
            directZIndex = zTarget
            if (isAttached) invalidatePlacement()
        }
    }

    private fun animateScaleTo(target: Float, durationMs: Int) {
        val anim = scaleAnimatable ?: Animatable(1f).also {
            scaleAnimatable = it
            if (isAttached) {
                invalidatePlacement()
                invalidateChrome()
            }
        }
        if (anim.targetValue == target && scaleJob?.isActive == true) return
        scaleJob?.cancel()
        scaleJob = coroutineScope.launch {
            anim.animateTo(
                targetValue = target,
                animationSpec = tween(durationMillis = durationMs, easing = SCALE_EASING)
            )
        }
    }

    private fun reconcileFromBridge(invalidateChromeAlways: Boolean) {
        val targetFocused = bridge.focused
        val targetPressed = bridge.pressed
        val targetHovered = bridge.hovered
        val stateChanged = focused != targetFocused || pressed != targetPressed
        val hoverChanged = hovered != targetHovered
        focused = targetFocused
        pressed = targetPressed
        hovered = targetHovered
        if (stateChanged || targetFocused || targetPressed) {
            applyZIndexTarget(targetFocused)
            if (isAttached && (focusedScale != 1f || scaleAnimatable != null)) {
                val scaleTarget = if (targetFocused && !targetPressed) focusedScale else 1f
                val durationMs = if (targetFocused && !targetPressed) FOCUS_SCALE_DURATION_MS else UNFOCUS_SCALE_DURATION_MS
                animateScaleTo(scaleTarget, durationMs)
            }
        }
        if (invalidateChromeAlways || stateChanged || hoverChanged || targetFocused || targetPressed || targetHovered) {
            invalidateChrome()
        }
    }

    private fun clearTransientState() {
        zIndexJob?.cancel()
        zIndexJob = null
        scaleJob?.cancel()
        scaleJob = null
        focused = false
        pressed = false
        hovered = false
        bridge.clearInteractionState()
        directZIndex = NON_FOCUSED_Z_INDEX
        zIndexAnimatable = null
        scaleAnimatable = null
    }

    override fun onAttach() {
        bridge.visualNode = this
        if (bridge.focused || bridge.pressed || bridge.hovered) {
            reconcileFromBridge(invalidateChromeAlways = true)
        }
    }

    override fun onDetach() {
        if (bridge.visualNode === this) bridge.visualNode = null
        clearTransientState()
    }

    override fun onReset() {
        val hadChrome = focused || pressed || hovered
        clearTransientState()
        if (isAttached) {
            invalidatePlacement()
            if (hadChrome) {
                invalidateChrome()
            }
        }
    }

    fun onFocusChanged(nowFocused: Boolean) {
        if (focused == nowFocused) return
        focused = nowFocused
        if (!nowFocused && pressed) {
            pressed = false
        }

        applyZIndexTarget(nowFocused)

        if (isAttached && (focusedScale != 1f || scaleAnimatable != null)) {
            val scaleTarget = if (nowFocused && !pressed) focusedScale else 1f
            val durationMs = if (nowFocused && !pressed) FOCUS_SCALE_DURATION_MS else UNFOCUS_SCALE_DURATION_MS
            animateScaleTo(scaleTarget, durationMs)
        }

        invalidateChrome()
    }

    fun onHoverChanged(nowHovered: Boolean) {
        if (hovered == nowHovered) return
        hovered = nowHovered
        invalidateChrome()
    }

    fun onPressChanged(nowPressed: Boolean) {
        if (pressed == nowPressed) return
        pressed = nowPressed
        if (isAttached && (focusedScale != 1f || scaleAnimatable != null)) {
            val scaleTarget = if (!nowPressed && focused) focusedScale else 1f
            val durationMs = if (!nowPressed && focused) FOCUS_SCALE_DURATION_MS else UNFOCUS_SCALE_DURATION_MS
            animateScaleTo(scaleTarget, durationMs)
        }
        invalidateChrome()
    }

    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        val placeable = measurable.measure(constraints)
        return layout(placeable.width, placeable.height) {
            val z = zIndexAnimatable?.value ?: directZIndex
            val scaleAnim = scaleAnimatable
            if (scaleAnim != null) {
                placeable.placeWithLayer(0, 0, zIndex = z) {
                    val s = scaleAnim.value
                    scaleX = s
                    scaleY = s
                }
            } else {
                placeable.place(0, 0, zIndex = z)
            }
        }
    }

    override fun ContentDrawScope.draw() {
        // Intentional read: draw() records inside the child scale layer placed by
        // placeWithLayer, which invalidateDraw() cannot reach; reading this state
        // subscribes that layer so chrome/focus changes re-record it.
        chromeVersion.intValue
        // Focus chrome only while navigating with keys, like NuvioDesktop; the pointer
        // gets its own hover layer instead.
        val keyNav = PointerInputMode.keyNavigationActive.value
        val hasChrome = focused || pressed
        val suppressed = hasChrome && suppressFocusChrome?.value == true
        val showGlow = focused && keyNav && !pressed && !suppressed && hasEligibleGlow
        val showBorder = hasChrome && keyNav && !suppressed && focusedBorder != Border.None
        // Hover is only a hint: a faint state layer, never the focus border/glow/scale.
        val showHoverLayer = hovered && !keyNav && !pressed && !suppressed

        if (showGlow) {
            glowPaint?.let { drawGlowOutline(it) }
        }

        drawContent()

        if (showHoverLayer) {
            drawHoverStateLayer()
        }
        if (showBorder) {
            drawBorderOutline()
        }
    }

    private fun DrawScope.drawHoverStateLayer() {
        val outline = borderOutlineCache.get(shape, size, layoutDirection, this)
        drawOutline(outline, color = Color(0xFF808080).copy(alpha = 0.20f))
    }

    private fun DrawScope.drawGlowOutline(paint: Paint) {
        drawIntoCanvas { canvas ->
            when (val outline = glowOutlineCache.get(shape, size, layoutDirection, this)) {
                is Outline.Rectangle -> canvas.drawRect(outline.rect, paint)
                is Outline.Rounded -> canvas.drawRoundRect(
                    left = 0f,
                    top = 0f,
                    right = size.width,
                    bottom = size.height,
                    radiusX = outline.roundRect.topLeftCornerRadius.x,
                    radiusY = outline.roundRect.topLeftCornerRadius.y,
                    paint = paint
                )
                is Outline.Generic -> canvas.drawPath(outline.path, paint)
            }
        }
    }

    private fun DrawScope.drawBorderOutline() {
        val border = focusedBorder
        val borderShape = if (border.shape == DefaultBorderShape) shape else border.shape
        val strokeWidthPx = border.border.width.toPx()
        val outlineStroke = borderStroke?.takeIf { it.width == strokeWidthPx }
            ?: Stroke(width = strokeWidthPx, cap = StrokeCap.Round).also { borderStroke = it }
        inset(inset = -border.inset.toPx()) {
            drawOutline(
                outline = borderOutlineCache.get(borderShape, size, layoutDirection, this),
                brush = border.border.brush,
                alpha = 1f,
                style = outlineStroke
            )
        }
    }
}
