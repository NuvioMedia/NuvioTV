package com.nuvio.tv.ui.pointer

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import kotlinx.coroutines.withTimeoutOrNull
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.FilterChipDefaults
import androidx.tv.material3.IconButtonDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api

/**
 * Sustitutos de androidx.tv.material3.Card y Button que, ademas de las teclas
 * (D-pad / Enter), responden a un toque o clic de puntero (rayo del mando de
 * Meta Quest, raton, pantalla tactil).
 *
 * El toque se evalua en la pasada FINAL: si el componente de TV Material (o un
 * hijo) ya ha consumido el evento y ha ejecutado su propio onClick, aqui NO se
 * vuelve a llamar. Asi no hay doble disparo.
 *
 * Uso: en los archivos, cambiar
 *     import androidx.tv.material3.Card    ->  import com.nuvio.tv.ui.pointer.Card
 *     import androidx.tv.material3.Button  ->  import com.nuvio.tv.ui.pointer.Button
 *
 * Limitacion: la pulsacion larga con puntero no esta soportada (sigue
 * funcionando con teclas).
 */
fun Modifier.pointerTapFallback(
    onLongPress: (() -> Unit)? = null,
    onTap: () -> Unit
): Modifier =
    pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Final)
            val slop = viewConfiguration.touchSlop * 3f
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
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                if (change.changedToUp()) {
                    if (!cancelled && !longFired) onTap()
                    break
                }
                if (change.isConsumed || (change.position - down.position).getDistance() > slop) cancelled = true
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
        modifier = modifier.pointerTapFallback(onPointerLongClick ?: onLongClick) { currentOnClick() },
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
        modifier = modifier.pointerTapFallback(onPointerLongClick ?: onLongClick) { if (currentEnabled) currentOnClick() },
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
        modifier = modifier.pointerTapFallback(onPointerLongClick ?: onLongClick) { if (currentEnabled) currentOnClick() },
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
        modifier = modifier.pointerTapFallback(onPointerLongClick ?: onLongClick) { if (currentEnabled) currentOnClick() },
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
        modifier = modifier.pointerTapFallback(onPointerLongClick ?: onLongClick) { if (currentEnabled) currentOnClick() },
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