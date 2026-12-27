package com.nuvio.tv.ui.components

import com.nuvio.tv.ui.theme.NuvioTheme
import com.nuvio.tv.ui.pointer.pointerHoverHighlight
import com.nuvio.tv.ui.pointer.pointerVerticalDragScroll

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.floor
import kotlin.math.max
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.nuvio.tv.R
import com.nuvio.tv.data.remote.supabase.AvatarCatalogItem

private val PinnedAvatarCategories = listOf("anime", "animation", "tv", "movie", "gaming")

@Composable
fun AvatarPickerGrid(
    avatars: List<AvatarCatalogItem>,
    selectedAvatarId: String?,
    onAvatarSelected: (AvatarCatalogItem) -> Unit,
    onAvatarFocused: ((AvatarCatalogItem?) -> Unit)? = null,
    entryFocusRequester: FocusRequester? = null,
    leftFocusRequester: FocusRequester? = null,
    modifier: Modifier = Modifier
) {
    val categories = remember(avatars) {
        buildList {
            add("all")
            if (avatars.any { it.memberOnly }) add("supporter")

            val normalizedCategories = avatars
                .filterNot { it.memberOnly }
                .mapNotNull { avatar -> avatar.category.trim().takeIf { it.isNotEmpty() } }
                .distinct()

            PinnedAvatarCategories.forEach { category ->
                if (normalizedCategories.any { it.equals(category, ignoreCase = true) }) {
                    add(category)
                }
            }

            normalizedCategories
                .filterNot { category ->
                    PinnedAvatarCategories.any { it.equals(category, ignoreCase = true) }
                }
                .sortedBy { it.lowercase() }
                .forEach(::add)
        }
    }
    var selectedCategory by remember { mutableStateOf("all") }
    val categoryRequesters = remember(categories) {
        categories.associateWith { FocusRequester() }
    }

    LaunchedEffect(categories) {
        if (selectedCategory !in categories) {
            selectedCategory = "all"
        }
    }

    val filteredAvatars = remember(avatars, selectedCategory) {
        when (selectedCategory) {
            "all" -> avatars
            "supporter" -> avatars.filter { it.memberOnly }
            else -> avatars.filter {
                !it.memberOnly && it.category.equals(selectedCategory, ignoreCase = true)
            }
        }
    }
    val avatarRequesters = remember(filteredAvatars) {
        filteredAvatars.associate { it.id to FocusRequester() }
    }
    var lastFocusedAvatarId by remember(filteredAvatars) { mutableStateOf<String?>(null) }
    val entryAvatarId = lastFocusedAvatarId?.takeIf { it in avatarRequesters }
        ?: filteredAvatars.firstOrNull()?.id
    val selectedCategoryRequester = categoryRequesters.getValue(selectedCategory)
    val firstAvatarRequester = filteredAvatars.firstOrNull()?.let { avatarRequesters[it.id] }

    Column(modifier = modifier) {
        // Category tabs
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = NuvioTheme.spacing.lg),
            horizontalArrangement = Arrangement.Center,
            verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm)
        ) {
            categories.forEach { category ->
                CategoryTab(
                    label = categoryLabel(category),
                    isSelected = selectedCategory == category,
                    focusRequester = categoryRequesters.getValue(category),
                    downFocusRequester = if (selectedCategory == category) firstAvatarRequester else null,
                    leftFocusRequester = if (category == categories.first()) leftFocusRequester else null,
                    onClick = { selectedCategory = category }
                )
                if (category != categories.last()) {
                    Spacer(modifier = Modifier.width(NuvioTheme.spacing.sm))
                }
            }
        }

        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .wrapContentHeight()
        ) {
            val minCellWidth = 88.dp
            val horizontalSpacing = NuvioTheme.spacing.md
            val horizontalPadding = NuvioTheme.spacing.lg
            val availableWidth = maxWidth - horizontalPadding
            val columnCount = max(
                1,
                floor(
                    (availableWidth.value + horizontalSpacing.value) /
                        (minCellWidth.value + horizontalSpacing.value)
                ).toInt()
            )

            key(filteredAvatars) {
                val gridState = rememberLazyGridState()
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = minCellWidth),
                    state = gridState,
                    contentPadding = PaddingValues(horizontal = NuvioTheme.spacing.sm, vertical = NuvioTheme.spacing.xs),
                    horizontalArrangement = Arrangement.spacedBy(horizontalSpacing),
                    verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.md),
                    modifier = Modifier.fillMaxWidth().pointerVerticalDragScroll(gridState)
                ) {
                    itemsIndexed(filteredAvatars, key = { _, avatar -> avatar.id }) { index, avatar ->
                        AvatarGridItem(
                            avatar = avatar,
                            isSelected = avatar.id == selectedAvatarId,
                            focusRequester = avatarRequesters.getValue(avatar.id),
                            entryFocusRequester = entryFocusRequester.takeIf { avatar.id == entryAvatarId },
                            upFocusRequester = if (index < columnCount) selectedCategoryRequester else null,
                            leftFocusRequester = if (index % columnCount == 0) leftFocusRequester else null,
                            onFocused = { focused ->
                                if (focused) {
                                    lastFocusedAvatarId = filteredAvatars[index - index % columnCount].id
                                    onAvatarFocused?.invoke(avatar)
                                }
                            },
                            onClick = { onAvatarSelected(avatar) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CategoryTab(
    label: String,
    isSelected: Boolean,
    focusRequester: FocusRequester,
    downFocusRequester: FocusRequester?,
    leftFocusRequester: FocusRequester?,
    onClick: () -> Unit
) {
    var isFocused by remember { mutableStateOf(false) }
    val interactionSource = remember { MutableInteractionSource() }

    val bgColor by animateColorAsState(
        targetValue = when {
            isSelected && isFocused -> NuvioTheme.colors.FocusBackground
            isSelected -> NuvioTheme.colors.Secondary.copy(alpha = 0.22f)
            isFocused -> NuvioTheme.colors.FocusBackground
            else -> Color.White.copy(alpha = 0.06f)
        },
        animationSpec = tween(150),
        label = "categoryBg"
    )
    val borderColor by animateColorAsState(
        targetValue = when {
            isSelected && isFocused -> NuvioTheme.colors.FocusRing
            isFocused -> NuvioTheme.colors.FocusRing
            isSelected -> NuvioTheme.colors.Secondary
            else -> NuvioTheme.colors.Border
        },
        animationSpec = tween(150),
        label = "categoryBorder"
    )
    val borderWidth by animateDpAsState(
        targetValue = when {
            isSelected && isFocused -> NuvioTheme.spacing.xxs
            isFocused -> NuvioTheme.spacing.xxs
            isSelected -> NuvioTheme.spacing.hairline
            else -> NuvioTheme.spacing.hairline
        },
        animationSpec = tween(150),
        label = "categoryBorderWidth"
    )
    val textColor by animateColorAsState(
        targetValue = if (isSelected || isFocused) Color.White else NuvioTheme.colors.TextSecondary,
        animationSpec = tween(150),
        label = "categoryText"
    )

    Box(
        modifier = Modifier
            .focusRequester(focusRequester)
            .focusProperties {
                if (downFocusRequester != null) down = downFocusRequester
                if (leftFocusRequester != null) start = leftFocusRequester
            }
            .clip(RoundedCornerShape(20.dp))
            .background(bgColor)
            .border(
                border = if (isFocused) {
                    NuvioTheme.focusRing.border(borderWidth)
                } else {
                    BorderStroke(borderWidth, borderColor)
                },
                shape = RoundedCornerShape(20.dp)
            )
            .onFocusChanged { isFocused = it.isFocused }
            .pointerHoverHighlight(shape = RoundedCornerShape(20.dp), surfaceColor = bgColor)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick
            )
            .semantics {
                role = Role.Tab
                selected = isSelected
            }
            .padding(horizontal = 18.dp, vertical = NuvioTheme.spacing.sm),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = textColor,
            fontSize = 13.sp,
            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium
        )
    }
}

@Composable
private fun AvatarGridItem(
    avatar: AvatarCatalogItem,
    isSelected: Boolean,
    focusRequester: FocusRequester,
    entryFocusRequester: FocusRequester?,
    upFocusRequester: FocusRequester?,
    leftFocusRequester: FocusRequester?,
    onFocused: (Boolean) -> Unit,
    onClick: () -> Unit
) {
    var isFocused by remember { mutableStateOf(false) }
    val interactionSource = remember { MutableInteractionSource() }

    val scale by animateFloatAsState(
        targetValue = if (isFocused) 1.1f else 1f,
        animationSpec = tween(150),
        label = "avatarScale"
    )
    val borderWidth by animateDpAsState(
        targetValue = when {
            isSelected -> 3.dp
            isFocused -> NuvioTheme.spacing.xxs
            else -> NuvioTheme.spacing.none
        },
        animationSpec = tween(120),
        label = "avatarBorder"
    )
    Box(
        modifier = Modifier
            .requiredSize(80.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .focusRequester(focusRequester)
            .then(if (entryFocusRequester != null) Modifier.focusRequester(entryFocusRequester) else Modifier)
            .focusProperties {
                if (upFocusRequester != null) up = upFocusRequester
                if (leftFocusRequester != null) start = leftFocusRequester
            }
            .onFocusChanged {
                isFocused = it.isFocused
                onFocused(it.isFocused)
            }
            .clip(CircleShape)
            .pointerHoverHighlight(shape = CircleShape)
            .border(
                border = if (isSelected || isFocused) {
                    NuvioTheme.focusRing.border(borderWidth)
                } else {
                    BorderStroke(borderWidth, Color.Transparent)
                },
                shape = CircleShape
            )
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick
            )
            .semantics {
                role = Role.Button
                selected = isSelected
            },
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clip(CircleShape)
        ) {
            AsyncImage(
                model = ImageRequest.Builder(LocalContext.current)
                    .data(avatar.imageUrl)
                    .crossfade(true)
                    .build(),
                contentDescription = avatar.displayName,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop
            )
        }
    }
}

@Composable
private fun categoryLabel(category: String): String {
    return when (category.lowercase()) {
        "all" -> stringResource(R.string.profile_avatar_category_all)
        "supporter" -> stringResource(R.string.profile_avatar_category_supporter)
        "anime" -> stringResource(R.string.profile_avatar_category_anime)
        "animation" -> stringResource(R.string.profile_avatar_category_animation)
        "movie" -> stringResource(R.string.profile_avatar_category_movie)
        "tv" -> stringResource(R.string.profile_avatar_category_tv)
        "gaming" -> stringResource(R.string.profile_avatar_category_gaming)
        else -> category.replaceFirstChar { it.uppercase() }
    }
}
