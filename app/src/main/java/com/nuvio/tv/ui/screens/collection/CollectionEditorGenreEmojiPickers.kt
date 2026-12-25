package com.nuvio.tv.ui.screens.collection

import com.nuvio.tv.ui.theme.NuvioTheme

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Border
import com.nuvio.tv.ui.pointer.Button
import androidx.tv.material3.ButtonDefaults
import com.nuvio.tv.ui.pointer.Card
import com.nuvio.tv.ui.pointer.pointerHorizontalDragScroll
import com.nuvio.tv.ui.pointer.pointerVerticalDragScroll
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.SurfaceDefaults
import androidx.tv.material3.Switch
import androidx.tv.material3.SwitchDefaults
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import com.nuvio.tv.domain.model.AddonCatalogCollectionSource
import com.nuvio.tv.domain.model.CollectionFolder
import com.nuvio.tv.domain.model.CollectionSource
import com.nuvio.tv.domain.model.FolderViewMode
import com.nuvio.tv.domain.model.PosterShape
import com.nuvio.tv.domain.model.TmdbCollectionFilters
import com.nuvio.tv.domain.model.TmdbCollectionMediaType
import com.nuvio.tv.domain.model.TmdbCollectionSort
import com.nuvio.tv.domain.model.TmdbCollectionSource
import com.nuvio.tv.domain.model.TmdbCollectionSourceType
import com.nuvio.tv.ui.components.LoadingIndicator
import com.nuvio.tv.ui.screens.settings.SettingsVerticalScrollIndicators
import com.nuvio.tv.R
import androidx.compose.ui.res.stringResource

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun GenrePickerContent(
    title: String,
    selectedGenre: String?,
    genreOptions: List<String>,
    allowAll: Boolean,
    onSelect: (String?) -> Unit,
    onBack: () -> Unit
) {
    val initialOptionFocusRequester = remember { FocusRequester() }
    val backButtonFocusRequester = remember { FocusRequester() }
    val initialSelectedIndex = remember(selectedGenre, genreOptions, allowAll) {
        val optionOffset = if (allowAll) 1 else 0
        when {
            selectedGenre == null -> 0
            else -> genreOptions.indexOf(selectedGenre).takeIf { it >= 0 }?.plus(optionOffset) ?: 0
        }
    }
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = initialSelectedIndex)

    LaunchedEffect(title, genreOptions) {
        val hasOptions = allowAll || genreOptions.isNotEmpty()
        val target = if (hasOptions) initialOptionFocusRequester else backButtonFocusRequester
        if (!requestFocusWhenReady(target) && target !== backButtonFocusRequester) {
            requestFocusWhenReady(backButtonFocusRequester)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(top = NuvioTheme.spacing.xxxl, start = NuvioTheme.spacing.xxxl, end = NuvioTheme.spacing.xxxl)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.xs)) {
                Text(
                    text = stringResource(R.string.collections_editor_genre_filter),
                    style = MaterialTheme.typography.headlineMedium,
                    color = NuvioTheme.colors.TextPrimary
                )
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodySmall,
                    color = NuvioTheme.colors.TextSecondary
                )
            }
            NuvioButton(
                onClick = onBack,
                modifier = Modifier
                    .focusRequester(backButtonFocusRequester)
                    .focusProperties { canFocus = listState.firstVisibleItemIndex == 0 }
                    .blockHorizontalFocus()
            ) { Text(stringResource(R.string.collections_editor_back)) }
        }

        Spacer(modifier = Modifier.height(NuvioTheme.spacing.lg))

        Box(modifier = Modifier.fillMaxSize()) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize().pointerVerticalDragScroll(listState),
                contentPadding = PaddingValues(start = NuvioTheme.spacing.sm, end = NuvioTheme.spacing.sm, top = NuvioTheme.spacing.xs, bottom = NuvioTheme.spacing.xxxl),
                verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm)
            ) {
                val optionOffset = if (allowAll) 1 else 0
                if (allowAll) {
                    item(key = "genre_all") {
                        GenrePickerOptionCard(
                            title = stringResource(R.string.collections_editor_all_genres),
                            selected = selectedGenre == null,
                            onClick = { onSelect(null) },
                            modifier = if (initialSelectedIndex == 0) Modifier.focusRequester(initialOptionFocusRequester) else Modifier
                        )
                    }
                }

                itemsIndexed(
                    items = genreOptions,
                    key = { _, genre -> genre }
                ) { index, genre ->
                    val absoluteIndex = index + optionOffset
                    GenrePickerOptionCard(
                        title = genre,
                        selected = selectedGenre == genre,
                        onClick = { onSelect(genre) },
                        modifier = if (absoluteIndex == initialSelectedIndex) Modifier.focusRequester(initialOptionFocusRequester) else Modifier
                    )
                }
            }
            SettingsVerticalScrollIndicators(state = listState)
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun GenrePickerOptionCard(
    title: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Card(
        onClick = onClick,
        modifier = modifier
            .fillMaxWidth()
            .blockHorizontalFocus()
            .semantics(mergeDescendants = true) {
                contentDescription = title
                role = Role.RadioButton
                this.selected = selected
            },
        colors = CardDefaults.colors(
            containerColor = if (selected) NuvioTheme.colors.Secondary.copy(alpha = 0.15f) else NuvioTheme.colors.BackgroundCard,
            focusedContainerColor = NuvioTheme.colors.FocusBackground
        ),
        border = CardDefaults.border(
            border = if (selected) Border(
                border = BorderStroke(NuvioTheme.spacing.hairline, NuvioTheme.colors.Secondary.copy(alpha = 0.5f)),
                shape = RoundedCornerShape(NuvioTheme.radii.md)
            ) else Border.None,
            focusedBorder = Border(
                border = NuvioTheme.focusRing.border(NuvioTheme.spacing.xxs),
                shape = RoundedCornerShape(NuvioTheme.radii.md)
            )
        ),
        shape = CardDefaults.shape(RoundedCornerShape(NuvioTheme.radii.md)),
        scale = CardDefaults.scale(focusedScale = 1.01f)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(NuvioTheme.spacing.lg),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = NuvioTheme.colors.TextPrimary
            )
            if (selected) {
                Text(
                    text = stringResource(R.string.cd_selected),
                    style = MaterialTheme.typography.labelSmall,
                    color = NuvioTheme.colors.Secondary
                )
            }
        }
    }
}

@androidx.annotation.StringRes
private fun emojiCategoryLabel(key: String): Int = when (key) {
    "Streaming" -> R.string.collections_editor_emoji_category_streaming
    "Genres" -> R.string.collections_editor_emoji_category_genres
    "Sports" -> R.string.collections_editor_emoji_category_sports
    "Music" -> R.string.collections_editor_emoji_category_music
    "Nature" -> R.string.collections_editor_emoji_category_nature
    "Animals" -> R.string.collections_editor_emoji_category_animals
    "Food" -> R.string.collections_editor_emoji_category_food
    "Travel" -> R.string.collections_editor_emoji_category_travel
    "People" -> R.string.collections_editor_emoji_category_people
    "Objects" -> R.string.collections_editor_emoji_category_objects
    "Flags" -> R.string.collections_editor_emoji_category_flags
    "Symbols" -> R.string.collections_editor_emoji_category_symbols
    else -> R.string.collections_editor_emoji_category_symbols
}

private val emojiCategories = linkedMapOf(
    "Streaming" to listOf("🎬", "🎭", "🎥", "📺", "🍿", "🎞️", "📽️", "🎦", "📡", "📻"),
    "Genres" to listOf("💀", "👻", "🔪", "💣", "🚀", "🛸", "🧙", "🦸", "🧟", "🤖", "💘", "😂", "😱", "🤯", "🥺", "😈"),
    "Sports" to listOf("⚽", "🏀", "🏈", "⚾", "🎾", "🏐", "🏒", "🥊", "🏎️", "🏆", "🎯", "🏋️"),
    "Music" to listOf("🎵", "🎶", "🎤", "🎸", "🥁", "🎹", "🎷", "🎺", "🎻", "🪗"),
    "Nature" to listOf("🌍", "🌊", "🏔️", "🌋", "🌅", "🌙", "⭐", "🔥", "❄️", "🌈", "🌸", "🍀"),
    "Animals" to listOf("🐕", "🐈", "🦁", "🐻", "🦊", "🐺", "🦅", "🐉", "🦋", "🐬", "🦈", "🐙"),
    "Food" to listOf("🍕", "🍔", "🍣", "🍜", "🍩", "🍰", "🍷", "🍺", "☕", "🧁", "🌮", "🥗"),
    "Travel" to listOf("✈️", "🚂", "🚗", "⛵", "🏖️", "🗼", "🏰", "🗽", "🎡", "🏕️", "🌆", "🛣️"),
    "People" to listOf("👨‍👩‍👧‍👦", "👫", "👶", "🧒", "👩", "👨", "🧓", "💃", "🕺", "🥷", "🧑‍🚀", "🧑‍🎨"),
    "Objects" to listOf("📱", "💻", "🎮", "🕹️", "📷", "🔮", "💡", "🔑", "💎", "🎁", "📚", "✏️"),
    "Flags" to listOf(
        "🏳️‍🌈", "🏴‍☠️",
        "🇦🇫", "🇦🇱", "🇩🇿", "🇦🇸", "🇦🇩", "🇦🇴", "🇦🇮", "🇦🇬", "🇦🇷", "🇦🇲", "🇦🇼", "🇦🇺",
        "🇦🇹", "🇦🇿", "🇧🇸", "🇧🇭", "🇧🇩", "🇧🇧", "🇧🇾", "🇧🇪", "🇧🇿", "🇧🇯", "🇧🇲", "🇧🇹",
        "🇧🇴", "🇧🇦", "🇧🇼", "🇧🇷", "🇧🇳", "🇧🇬", "🇧🇫", "🇧🇮", "🇰🇭", "🇨🇲", "🇨🇦", "🇨🇻",
        "🇨🇫", "🇹🇩", "🇨🇱", "🇨🇳", "🇨🇴", "🇰🇲", "🇨🇬", "🇨🇩", "🇨🇷", "🇨🇮", "🇭🇷", "🇨🇺",
        "🇨🇼", "🇨🇾", "🇨🇿", "🇩🇰", "🇩🇯", "🇩🇲", "🇩🇴", "🇪🇨", "🇪🇬", "🇸🇻", "🇬🇶", "🇪🇷",
        "🇪🇪", "🇸🇿", "🇪🇹", "🇫🇯", "🇫🇮", "🇫🇷", "🇬🇦", "🇬🇲", "🇬🇪", "🇩🇪", "🇬🇭", "🇬🇷",
        "🇬🇩", "🇬🇹", "🇬🇳", "🇬🇼", "🇬🇾", "🇭🇹", "🇭🇳", "🇭🇰", "🇭🇺", "🇮🇸", "🇮🇳", "🇮🇩",
        "🇮🇷", "🇮🇶", "🇮🇪", "🇮🇱", "🇮🇹", "🇯🇲", "🇯🇵", "🇯🇴", "🇰🇿", "🇰🇪", "🇰🇮", "🇰🇼",
        "🇰🇬", "🇱🇦", "🇱🇻", "🇱🇧", "🇱🇸", "🇱🇷", "🇱🇾", "🇱🇮", "🇱🇹", "🇱🇺", "🇲🇴", "🇲🇬",
        "🇲🇼", "🇲🇾", "🇲🇻", "🇲🇱", "🇲🇹", "🇲🇷", "🇲🇺", "🇲🇽", "🇫🇲", "🇲🇩", "🇲🇨", "🇲🇳",
        "🇲🇪", "🇲🇦", "🇲🇿", "🇲🇲", "🇳🇦", "🇳🇷", "🇳🇵", "🇳🇱", "🇳🇿", "🇳🇮", "🇳🇪", "🇳🇬",
        "🇰🇵", "🇲🇰", "🇳🇴", "🇴🇲", "🇵🇰", "🇵🇼", "🇵🇸", "🇵🇦", "🇵🇬", "🇵🇾", "🇵🇪", "🇵🇭",
        "🇵🇱", "🇵🇹", "🇵🇷", "🇶🇦", "🇷🇴", "🇷🇺", "🇷🇼", "🇰🇳", "🇱🇨", "🇻🇨", "🇼🇸", "🇸🇲",
        "🇸🇹", "🇸🇦", "🇸🇳", "🇷🇸", "🇸🇨", "🇸🇱", "🇸🇬", "🇸🇰", "🇸🇮", "🇸🇧", "🇸🇴", "🇿🇦",
        "🇰🇷", "🇸🇸", "🇪🇸", "🇱🇰", "🇸🇩", "🇸🇷", "🇸🇪", "🇨🇭", "🇸🇾", "🇹🇼", "🇹🇯", "🇹🇿",
        "🇹🇭", "🇹🇱", "🇹🇬", "🇹🇴", "🇹🇹", "🇹🇳", "🇹🇷", "🇹🇲", "🇹🇻", "🇺🇬", "🇺🇦", "🇦🇪",
        "🇬🇧", "🇺🇸", "🇺🇾", "🇺🇿", "🇻🇺", "🇻🇪", "🇻🇳", "🇾🇪", "🇿🇲", "🇿🇼"
    ),
    "Symbols" to listOf("❤️", "💜", "💙", "💚", "💛", "🧡", "🖤", "🤍", "✅", "❌", "⚡", "💯")
)

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun EmojiPickerContent(
    selectedEmoji: String?,
    onSelect: (String) -> Unit,
    onBack: () -> Unit
) {
    val initialEmojiFocusRequester = remember { FocusRequester() }
    val categoryEntries = remember { emojiCategories.entries.toList() }
    val initialPosition = remember(selectedEmoji) {
        if (!selectedEmoji.isNullOrBlank()) {
            categoryEntries.forEachIndexed { catIndex, (_, emojis) ->
                val emojiIndex = emojis.indexOf(selectedEmoji)
                if (emojiIndex >= 0) return@remember catIndex to emojiIndex
            }
        }
        0 to 0
    }
    val (initialCategoryIndex, initialEmojiIndex) = initialPosition
    val columnState = rememberLazyListState(initialFirstVisibleItemIndex = initialCategoryIndex)

    LaunchedEffect(Unit) {
        requestFocusWhenReady(initialEmojiFocusRequester)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(top = NuvioTheme.spacing.xxxl, start = NuvioTheme.spacing.xxxl, end = NuvioTheme.spacing.xxxl)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = stringResource(R.string.collections_editor_choose_emoji),
                style = MaterialTheme.typography.headlineMedium,
                color = NuvioTheme.colors.TextPrimary
            )
            NuvioButton(
                onClick = onBack,
                modifier = Modifier
                    .focusProperties { canFocus = columnState.firstVisibleItemIndex == 0 }
                    .blockHorizontalFocus()
            ) { Text(stringResource(R.string.collections_editor_back)) }
        }

        Spacer(modifier = Modifier.height(NuvioTheme.spacing.lg))

        Box(modifier = Modifier.fillMaxSize()) {
            LazyColumn(
                state = columnState,
                modifier = Modifier.fillMaxSize().pointerVerticalDragScroll(columnState),
                contentPadding = PaddingValues(bottom = NuvioTheme.spacing.xxxl),
                verticalArrangement = Arrangement.spacedBy(20.dp)
            ) {
                categoryEntries.forEachIndexed { catIndex, (category, emojis) ->
                    item(key = "category_$category") {
                        val rowState = rememberLazyListState(
                            initialFirstVisibleItemIndex = if (catIndex == initialCategoryIndex) initialEmojiIndex else 0
                        )
                        Text(
                            text = stringResource(emojiCategoryLabel(category)),
                            style = MaterialTheme.typography.titleSmall,
                            color = NuvioTheme.colors.TextSecondary
                        )
                        Spacer(modifier = Modifier.height(NuvioTheme.spacing.sm))
                        LazyRow(
                            state = rowState,
                            modifier = Modifier.trapHorizontalFocus().pointerHorizontalDragScroll(rowState),
                            horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm),
                            contentPadding = PaddingValues(horizontal = NuvioTheme.spacing.xs)
                        ) {
                            items(
                                count = emojis.size,
                                key = { "${category}_${emojis[it]}" }
                            ) { index ->
                                val emoji = emojis[index]
                                val isSelected = emoji == selectedEmoji
                                val isInitialTarget = catIndex == initialCategoryIndex && index == initialEmojiIndex
                                val emojiDescription = stringResource(R.string.cd_emoji_option, emoji)
                                Card(
                                    onClick = { onSelect(emoji) },
                                    modifier = (if (isInitialTarget) Modifier.focusRequester(initialEmojiFocusRequester) else Modifier)
                                        .semantics(mergeDescendants = true) {
                                            contentDescription = emojiDescription
                                            role = Role.RadioButton
                                            selected = isSelected
                                        }
                                        .width(NuvioTheme.spacing.huge)
                                        .height(NuvioTheme.spacing.huge),
                                    colors = CardDefaults.colors(
                                        containerColor = if (isSelected) NuvioTheme.colors.Secondary.copy(alpha = 0.3f) else NuvioTheme.colors.BackgroundCard,
                                        focusedContainerColor = NuvioTheme.colors.FocusBackground
                                    ),
                                    border = CardDefaults.border(
                                        border = if (isSelected) Border(
                                            border = BorderStroke(NuvioTheme.spacing.xxs, NuvioTheme.colors.Secondary),
                                            shape = RoundedCornerShape(NuvioTheme.radii.md)
                                        ) else Border.None,
                                        focusedBorder = Border(
                                            border = NuvioTheme.focusRing.border(NuvioTheme.spacing.xxs),
                                            shape = RoundedCornerShape(NuvioTheme.radii.md)
                                        )
                                    ),
                                    shape = CardDefaults.shape(RoundedCornerShape(NuvioTheme.radii.md)),
                                    scale = CardDefaults.scale(focusedScale = 1.1f)
                                ) {
                                    Box(
                                        modifier = Modifier.fillMaxSize(),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = emoji,
                                            fontSize = 28.sp
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
            SettingsVerticalScrollIndicators(state = columnState)
        }
    }
}
