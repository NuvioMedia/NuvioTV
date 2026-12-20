@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.nuvio.tv.ui.screens.search.tmdb

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Border
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.nuvio.tv.core.util.firstGraphemeOrNull
import com.nuvio.tv.ui.theme.NuvioTheme

/** How a chip is marked: off, selected (included), or excluded. */
internal enum class TmdbChipState {
    OFF,
    ON,
    EXCLUDED
}

/**
 * Pill chip following the focus and selection colours Nuvio uses elsewhere (refresh chip, Calendar view
 * switcher, Discover dropdowns), so it follows the profile theme:
 * - focused: filled with the theme colour, theme focus ring, slightly larger;
 * - selected: theme focus tint with a check mark and a soft theme outline;
 * - excluded: card colour with an error outline and a leading cross;
 * - off: card colour with the normal border.
 */
@Composable
internal fun TmdbDiscoverChip(
    label: String,
    state: TmdbChipState,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    focusRequester: FocusRequester? = null,
    onFocused: () -> Unit = {},
    leadingIcon: ImageVector? = null,
    showCheckWhenOn: Boolean = true,
    enabled: Boolean = true,
    role: Role = Role.Checkbox,
    avatar: TmdbChipAvatar? = null
) {
    var isFocused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(NuvioTheme.spacing.xl)
    val isOn = state == TmdbChipState.ON
    val isExcluded = state == TmdbChipState.EXCLUDED
    val contentAlpha = if (enabled) 1f else 0.4f
    val contentColor = when {
        isFocused -> NuvioTheme.colors.OnSecondary
        isExcluded -> NuvioTheme.colors.Error
        isOn -> NuvioTheme.colors.TextPrimary
        else -> NuvioTheme.extendedColors.textSecondary
    }.copy(alpha = contentAlpha)
    val icon = when {
        leadingIcon != null -> leadingIcon
        isOn && showCheckWhenOn -> Icons.Default.Check
        isExcluded -> Icons.Default.Close
        else -> null
    }

    Card(
        onClick = { if (enabled) onClick() },
        modifier = modifier
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .semantics {
                this.role = role
                selected = state != TmdbChipState.OFF
            }
            .onFocusChanged {
                isFocused = it.isFocused
                if (it.isFocused) onFocused()
            },
        shape = CardDefaults.shape(shape = shape),
        colors = CardDefaults.colors(
            containerColor = if (isOn) NuvioTheme.colors.FocusBackground else NuvioTheme.colors.BackgroundCard,
            focusedContainerColor = NuvioTheme.colors.Secondary
        ),
        // Like Nuvio's settings chips: only picked chips get an outline, so a long list stays calm.
        border = CardDefaults.border(
            border = when {
                isOn -> Border(NuvioTheme.focusRing.border(NuvioTheme.spacing.hairline, alpha = 0.7f), shape = shape)
                isExcluded -> Border(BorderStroke(NuvioTheme.spacing.hairline, NuvioTheme.colors.Error), shape = shape)
                else -> Border.None
            },
            focusedBorder = Border(
                border = NuvioTheme.focusRing.border(NuvioTheme.spacing.xxs),
                shape = shape
            )
        ),
        scale = CardDefaults.scale(focusedScale = ChipFocusedScale)
    ) {
        Row(
            modifier = Modifier.padding(
                start = when {
                    avatar != null -> 6.dp
                    icon != null -> 12.dp
                    else -> 16.dp
                },
                end = 16.dp,
                top = if (avatar != null) 6.dp else 8.dp,
                bottom = if (avatar != null) 6.dp else 8.dp
            ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (avatar != null) ChipAvatar(avatar)
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(18.dp)
                )
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = contentColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/** A round photo at the start of a chip, such as a person's TMDB profile picture. */
@Immutable
internal data class TmdbChipAvatar(val name: String, val imagePath: String?)

private val ChipAvatarSize = 26.dp

/** The photo when TMDB has one, otherwise the first letter of the name, like the cast row on the details page. */
@Composable
private fun ChipAvatar(avatar: TmdbChipAvatar) {
    val context = LocalContext.current
    val sizePx = with(LocalDensity.current) { ChipAvatarSize.roundToPx() }
    val background = NuvioTheme.colors.SurfaceVariant
    val placeholder = remember(background) { ColorPainter(background) }
    val model = remember(context, avatar.imagePath, sizePx) {
        avatar.imagePath?.takeIf { it.isNotBlank() }?.let { path ->
            ImageRequest.Builder(context)
                .data("https://image.tmdb.org/t/p/w185$path")
                .crossfade(false)
                .size(width = sizePx, height = sizePx)
                .build()
        }
    }
    Box(
        modifier = Modifier
            .size(ChipAvatarSize)
            .clip(CircleShape)
            .background(background),
        contentAlignment = Alignment.Center
    ) {
        if (model != null) {
            AsyncImage(
                model = model,
                contentDescription = null,
                modifier = Modifier.size(ChipAvatarSize),
                contentScale = ContentScale.Crop,
                placeholder = placeholder,
                error = placeholder,
                fallback = placeholder
            )
        } else {
            Text(
                text = avatar.name.firstGraphemeOrNull()?.uppercase() ?: "?",
                style = MaterialTheme.typography.labelMedium,
                color = NuvioTheme.colors.TextPrimary
            )
        }
    }
}

/** A plain action (Filters, Reset, Show results, Retry) with the same look as the chips. */
@Composable
internal fun TmdbDiscoverButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    highlighted: Boolean = false,
    enabled: Boolean = true,
    leadingIcon: ImageVector? = null,
    focusRequester: FocusRequester? = null
) {
    TmdbDiscoverChip(
        label = label,
        state = if (highlighted) TmdbChipState.ON else TmdbChipState.OFF,
        onClick = onClick,
        modifier = modifier,
        focusRequester = focusRequester,
        leadingIcon = leadingIcon,
        showCheckWhenOn = false,
        enabled = enabled,
        role = Role.Button
    )
}

private const val ChipFocusedScale = 1.06f

/** A collapsible filter row: title on the start side, the current value on the end side. */
@Composable
internal fun TmdbFilterSectionHeader(
    title: String,
    value: String,
    expanded: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    hint: String? = null,
    focusRequester: FocusRequester? = null
) {
    var isFocused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(NuvioTheme.radii.md)

    Card(
        onClick = onClick,
        modifier = modifier
            .fillMaxWidth()
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged { isFocused = it.isFocused },
        shape = CardDefaults.shape(shape = shape),
        colors = CardDefaults.colors(
            containerColor = if (expanded) NuvioTheme.colors.FocusBackground else NuvioTheme.colors.BackgroundCard,
            focusedContainerColor = NuvioTheme.colors.Secondary
        ),
        border = CardDefaults.border(
            border = Border(
                border = if (expanded) {
                    NuvioTheme.focusRing.border(NuvioTheme.spacing.hairline, alpha = 0.7f)
                } else {
                    BorderStroke(NuvioTheme.spacing.hairline, NuvioTheme.colors.Border)
                },
                shape = shape
            ),
            focusedBorder = Border(
                border = NuvioTheme.focusRing.border(NuvioTheme.spacing.xxs),
                shape = shape
            )
        ),
        scale = CardDefaults.scale(focusedScale = 1.0f, pressedScale = 1.0f)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = NuvioTheme.spacing.md, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm)
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = if (isFocused) NuvioTheme.colors.OnSecondary else NuvioTheme.colors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (hint != null) {
                    Spacer(modifier = Modifier.height(NuvioTheme.spacing.xs))
                    Text(
                        text = hint,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (isFocused) NuvioTheme.colors.OnSecondary.copy(alpha = 0.75f) else NuvioTheme.colors.TextTertiary,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Text(
                text = value,
                style = MaterialTheme.typography.bodyMedium,
                color = if (isFocused) NuvioTheme.colors.OnSecondary else NuvioTheme.colors.FocusRing,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                // Kept to the end and narrow, so the title and its hint get most of the row.
                modifier = Modifier.widthIn(max = SectionValueMaxWidth)
            )
            Icon(
                imageVector = if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
                tint = if (isFocused) NuvioTheme.colors.OnSecondary else NuvioTheme.colors.TextSecondary
            )
        }
    }
}

private val SectionValueMaxWidth = 200.dp

/**
 * A one-line slider for the Custom filter values: the title, a bar and the value, moved with Left and Right on
 * the remote. Uses the colours of the filter chips, so it reads as part of the same panel.
 */
@Composable
internal fun TmdbCompactSlider(
    title: String,
    values: List<Int>,
    selected: Int,
    valueText: String,
    onValueChange: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    var isFocused by remember { mutableStateOf(false) }
    val index = values.indexOf(selected).takeIf { it >= 0 }
        ?: values.indices.minByOrNull { kotlin.math.abs(values[it] - selected) } ?: 0
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val shape = RoundedCornerShape(NuvioTheme.radii.md)
    val contentColor = if (isFocused) NuvioTheme.colors.OnSecondary else NuvioTheme.colors.TextPrimary

    fun step(by: Int) {
        val next = (index + by).coerceIn(0, values.lastIndex)
        if (next != index) onValueChange(values[next])
    }

    Card(
        onClick = { },
        modifier = modifier
            .fillMaxWidth()
            .onFocusChanged { isFocused = it.isFocused }
            .onKeyEvent { event ->
                if (event.nativeKeyEvent.action != android.view.KeyEvent.ACTION_DOWN) return@onKeyEvent false
                when (event.nativeKeyEvent.keyCode) {
                    android.view.KeyEvent.KEYCODE_DPAD_LEFT -> {
                        step(if (isRtl) 1 else -1)
                        true
                    }
                    android.view.KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        step(if (isRtl) -1 else 1)
                        true
                    }
                    else -> false
                }
            },
        shape = CardDefaults.shape(shape = shape),
        colors = CardDefaults.colors(
            containerColor = NuvioTheme.colors.BackgroundCard,
            focusedContainerColor = NuvioTheme.colors.Secondary
        ),
        border = CardDefaults.border(
            border = Border(border = BorderStroke(NuvioTheme.spacing.hairline, NuvioTheme.colors.Border), shape = shape),
            focusedBorder = Border(border = NuvioTheme.focusRing.border(NuvioTheme.spacing.xxs), shape = shape)
        ),
        scale = CardDefaults.scale(focusedScale = 1.0f, pressedScale = 1.0f)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = NuvioTheme.spacing.md, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                color = contentColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 150.dp)
            )
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = contentColor.copy(alpha = if (index > 0) 0.8f else 0.25f)
            )
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(6.dp)
                    .clip(RoundedCornerShape(NuvioTheme.radii.xs))
                    .background(
                        if (isFocused) NuvioTheme.colors.OnSecondary.copy(alpha = 0.25f)
                        else NuvioTheme.colors.BackgroundElevated
                    )
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(if (values.size > 1) index / values.lastIndex.toFloat() else 0f)
                        .height(6.dp)
                        .clip(RoundedCornerShape(NuvioTheme.radii.xs))
                        .background(if (isFocused) NuvioTheme.colors.OnSecondary else NuvioTheme.colors.FocusRing)
                )
            }
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = contentColor.copy(alpha = if (index < values.lastIndex) 0.8f else 0.25f)
            )
            Text(
                text = valueText,
                style = MaterialTheme.typography.bodyMedium,
                color = if (isFocused) NuvioTheme.colors.OnSecondary else NuvioTheme.colors.FocusRing,
                maxLines = 1,
                textAlign = TextAlign.End,
                modifier = Modifier.widthIn(min = 72.dp)
            )
        }
    }
}

/** Read-only pill under the Discover title summarising one active filter. */
@Composable
internal fun TmdbActiveFilterPill(label: String) {
    Text(
        text = label,
        style = MaterialTheme.typography.labelMedium,
        color = NuvioTheme.colors.TextSecondary,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .widthIn(max = PillMaxWidth)
            .border(
                BorderStroke(NuvioTheme.spacing.hairline, NuvioTheme.colors.Border),
                RoundedCornerShape(NuvioTheme.spacing.xl)
            )
            .padding(horizontal = 12.dp, vertical = 4.dp)
    )
}

private val PillMaxWidth = 260.dp
