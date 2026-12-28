package com.nuvio.tv.ui.screens.settings

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import com.nuvio.tv.R
import com.nuvio.tv.core.debrid.DebridProviders
import com.nuvio.tv.data.local.InternalPlayerEngine
import com.nuvio.tv.data.local.NextEpisodeThresholdMode
import com.nuvio.tv.data.local.PlayerPreference
import com.nuvio.tv.data.local.StreamAutoPlayMode
import com.nuvio.tv.data.local.StreamAutoPlaySource
import com.nuvio.tv.data.local.VodCacheSizeMode
import com.nuvio.tv.domain.model.DiscoverLocation
import com.nuvio.tv.domain.model.HomeLayout

internal fun interface SettingsStringResolver {
    fun get(resId: Int, vararg formatArgs: Any): String
}

@Composable
internal fun rememberSettingsSearchEntries(
    visibility: SettingsSearchVisibility
): List<SettingsSearchEntry> {
    val context = LocalContext.current
    val resources = context.resources
    val configuration = LocalConfiguration.current
    val strings = remember(resources, configuration) {
        SettingsStringResolver { resId, args ->
            if (args.isEmpty()) resources.getString(resId)
            else resources.getString(resId, *args)
        }
    }
    return remember(visibility, strings) {
        buildSettingsSearchEntries(visibility = visibility, strings = strings)
    }
}

internal fun buildSettingsSearchEntries(
    visibility: SettingsSearchVisibility,
    strings: SettingsStringResolver
): List<SettingsSearchEntry> {
    val entries = ArrayList<SettingsSearchEntry>(180)
    val visibleCategories = visibility.visibleCategories.toSet()

    fun str(resId: Int, vararg formatArgs: Any): String = strings.get(resId, *formatArgs)

    fun addEntry(
        key: String,
        title: String,
        visibleSubtitle: String = "",
        categoryLabel: String,
        sectionLabel: String = "",
        icon: ImageVector,
        target: SettingsSearchTarget
    ) {
        entries += SettingsSearchEntry(
            key = key,
            title = title,
            visibleSubtitle = visibleSubtitle,
            categoryLabel = categoryLabel,
            sectionLabel = sectionLabel,
            icon = icon,
            target = target
        )
    }

    fun addCategoryItem(
        category: SettingsCategory,
        categoryLabel: String,
        icon: ImageVector,
        key: String,
        title: String,
        visibleSubtitle: String = "",
        sectionLabel: String = "",
        fallbackTargetKey: String? = null,
        lazyItemKey: String? = null
    ) {
        addEntry(
            key = key,
            title = title,
            visibleSubtitle = visibleSubtitle,
            categoryLabel = categoryLabel,
            sectionLabel = sectionLabel,
            icon = icon,
            target = SettingsSearchTarget.CategoryItem(
                category = category,
                targetKey = key,
                fallbackTargetKey = fallbackTargetKey,
                lazyItemKey = lazyItemKey
            )
        )
    }

    // ── Account ──────────────────────────────────────────────────────────
    if (SettingsCategory.ACCOUNT in visibleCategories) {
        val categoryLabel = str(R.string.settings_account)
        if (!visibility.isSignedIn) {
            addEntry(
                key = SettingsSearchKeys.ACCOUNT_SIGN_IN,
                title = str(
                    if (visibility.usesEmailPasswordLogin) R.string.account_signin_email_title
                    else R.string.account_signin_qr_title
                ),
                visibleSubtitle = str(
                    if (visibility.usesEmailPasswordLogin) R.string.account_signin_email_subtitle
                    else R.string.account_signin_qr_subtitle
                ),
                categoryLabel = categoryLabel,
                icon = Icons.Default.Person,
                target = SettingsSearchTarget.CategoryItem(
                    category = SettingsCategory.ACCOUNT,
                    targetKey = SettingsSearchKeys.ACCOUNT_SIGN_IN
                )
            )
        } else {
            addCategoryItem(SettingsCategory.ACCOUNT, categoryLabel, Icons.Default.Person, SettingsSearchKeys.ACCOUNT_SIGN_OUT, str(R.string.account_sign_out))
        }
    }

    // ── Profiles ─────────────────────────────────────────────────────────
    if (SettingsCategory.PROFILES in visibleCategories) {
        val categoryLabel = str(R.string.settings_profiles)
        addEntry(
            key = SettingsSearchKeys.PROFILES_MANAGE,
            title = str(R.string.profile_manage_button),
            visibleSubtitle = str(R.string.profile_subtitle),
            categoryLabel = categoryLabel,
            icon = Icons.Default.People,
            target = SettingsSearchTarget.ManageProfiles
        )
    }

    // ── Watch Party ──────────────────────────────────────────────────────
    if (SettingsCategory.WATCH_PARTY in visibleCategories) {
        val categoryLabel = str(R.string.party_title)
        addEntry(
            key = SettingsSearchKeys.WATCH_PARTY_OPEN,
            title = str(R.string.party_join_title),
            visibleSubtitle = str(R.string.party_settings_description),
            categoryLabel = categoryLabel,
            icon = Icons.Rounded.Groups,
            target = SettingsSearchTarget.WatchParty
        )
    }

    // ── Appearance ───────────────────────────────────────────────────────
    if (SettingsCategory.APPEARANCE in visibleCategories) {
        val categoryLabel = str(R.string.appearance_title)
        addCategoryItem(SettingsCategory.APPEARANCE, categoryLabel, Icons.Default.Palette, SettingsSearchKeys.APPEARANCE_COLOR_THEME, str(R.string.appearance_color_theme), str(R.string.appearance_color_theme_subtitle))
        addCategoryItem(SettingsCategory.APPEARANCE, categoryLabel, Icons.Default.Palette, SettingsSearchKeys.APPEARANCE_AMOLED, str(R.string.appearance_amoled_mode), str(R.string.appearance_amoled_mode_subtitle), sectionLabel = str(R.string.appearance_color_theme))
        if (visibility.amoledMode) {
            addCategoryItem(SettingsCategory.APPEARANCE, categoryLabel, Icons.Default.Palette, SettingsSearchKeys.APPEARANCE_AMOLED_SURFACES, str(R.string.appearance_amoled_surfaces_mode), str(R.string.appearance_amoled_surfaces_mode_subtitle), sectionLabel = str(R.string.appearance_color_theme), fallbackTargetKey = SettingsSearchKeys.APPEARANCE_AMOLED)
        }
        addCategoryItem(SettingsCategory.APPEARANCE, categoryLabel, Icons.Default.Palette, SettingsSearchKeys.APPEARANCE_SETTINGS_STYLE, str(R.string.appearance_settings_style), str(R.string.appearance_settings_style_subtitle))
        addCategoryItem(SettingsCategory.APPEARANCE, categoryLabel, Icons.Default.Palette, SettingsSearchKeys.APPEARANCE_APP_ICON, str(R.string.appearance_app_icon_and_banner), str(R.string.appearance_app_icon_and_banner_subtitle), sectionLabel = str(R.string.appearance_launcher_artwork))
        addCategoryItem(SettingsCategory.APPEARANCE, categoryLabel, Icons.Default.Palette, SettingsSearchKeys.APPEARANCE_AMBIENT_MODE, str(R.string.ambient_mode_title), str(R.string.ambient_mode_enabled_subtitle), sectionLabel = str(R.string.ambient_mode_title))
        if (visibility.ambientModeEnabled) {
            addCategoryItem(SettingsCategory.APPEARANCE, categoryLabel, Icons.Default.Palette, SettingsSearchKeys.APPEARANCE_AMBIENT_TIMEOUT, str(R.string.ambient_mode_timeout), str(R.string.ambient_mode_timeout_subtitle), sectionLabel = str(R.string.ambient_mode_title), fallbackTargetKey = SettingsSearchKeys.APPEARANCE_AMBIENT_MODE)
            addCategoryItem(SettingsCategory.APPEARANCE, categoryLabel, Icons.Default.Palette, SettingsSearchKeys.APPEARANCE_AMBIENT_CATALOGS, str(R.string.ambient_mode_catalogs), str(R.string.ambient_mode_catalogs_subtitle), sectionLabel = str(R.string.ambient_mode_title), fallbackTargetKey = SettingsSearchKeys.APPEARANCE_AMBIENT_MODE)
        }
        addCategoryItem(SettingsCategory.APPEARANCE, categoryLabel, Icons.Default.Palette, SettingsSearchKeys.APPEARANCE_FONT, str(R.string.appearance_font), str(R.string.appearance_font_subtitle), sectionLabel = str(R.string.appearance_font_and_language))
        addCategoryItem(SettingsCategory.APPEARANCE, categoryLabel, Icons.Default.Palette, SettingsSearchKeys.APPEARANCE_LANGUAGE, str(R.string.appearance_language), str(R.string.appearance_language_subtitle), sectionLabel = str(R.string.appearance_font_and_language))
    }

    // ── Layout ───────────────────────────────────────────────────────────
    if (SettingsCategory.LAYOUT in visibleCategories) {
        val categoryLabel = str(R.string.settings_layout)
        val visibleLayoutSections = visibility.visibleLayoutSections.toSet()

        fun addLayoutEntry(
            key: String,
            section: LayoutSection,
            title: String,
            visibleSubtitle: String = ""
        ) {
            if (section !in visibleLayoutSections) return
            addEntry(
                key = key,
                title = title,
                visibleSubtitle = visibleSubtitle,
                categoryLabel = categoryLabel,
                sectionLabel = str(section.title),
                icon = Icons.Default.GridView,
                target = SettingsSearchTarget.CategoryItem(
                    category = SettingsCategory.LAYOUT,
                    targetKey = key,
                    layoutSection = section
                )
            )
        }

        // Home Layout
        addLayoutEntry(SettingsSearchKeys.LAYOUT_HOME_STYLE, LayoutSection.HOME_LAYOUT, str(LayoutSection.HOME_LAYOUT.title), str(LayoutSection.HOME_LAYOUT.description))
        if (visibility.selectedHomeLayout == HomeLayout.MODERN) {
            addLayoutEntry(SettingsSearchKeys.LAYOUT_FULLSCREEN_HERO, LayoutSection.HOME_LAYOUT, str(R.string.layout_fullscreen_hero_backdrop), str(R.string.layout_fullscreen_hero_backdrop_sub))
        }
        if (visibility.selectedHomeLayout == HomeLayout.CLASSIC) {
            addLayoutEntry(SettingsSearchKeys.LAYOUT_CLASSIC_GRADIENT, LayoutSection.HOME_LAYOUT, str(R.string.layout_classic_focus_gradient), str(R.string.layout_classic_focus_gradient_sub))
        }
        if (visibility.selectedHomeLayout != HomeLayout.MODERN) {
            addLayoutEntry(SettingsSearchKeys.LAYOUT_SHOW_HERO, LayoutSection.HOME_LAYOUT, str(R.string.layout_show_hero), str(R.string.layout_show_hero_sub))
            if (visibility.heroSectionEnabled) {
                addEntry(
                    key = SettingsSearchKeys.LAYOUT_HERO_CATALOGS,
                    title = str(R.string.layout_hero_catalogs),
                    visibleSubtitle = str(R.string.layout_hero_catalogs_sub),
                    categoryLabel = categoryLabel,
                    sectionLabel = str(LayoutSection.HOME_LAYOUT.title),
                    icon = Icons.Default.GridView,
                    target = SettingsSearchTarget.CategoryItem(
                        category = SettingsCategory.LAYOUT,
                        targetKey = SettingsSearchKeys.LAYOUT_HERO_CATALOGS,
                        fallbackTargetKey = SettingsSearchKeys.LAYOUT_SHOW_HERO,
                        layoutSection = LayoutSection.HOME_LAYOUT
                    )
                )
            }
        }

        // Home Content
        addLayoutEntry(
            key = SettingsSearchKeys.LAYOUT_POSTER_LABELS,
            section = LayoutSection.HOME_CONTENT,
            title = str(R.string.layout_poster_labels),
            visibleSubtitle = str(
                if (visibility.selectedHomeLayout == HomeLayout.MODERN) R.string.layout_modern_poster_labels_sub
                else R.string.layout_poster_labels_sub
            )
        )
        if (visibility.selectedHomeLayout != HomeLayout.MODERN) {
            addLayoutEntry(SettingsSearchKeys.LAYOUT_ADDON_NAME, LayoutSection.HOME_CONTENT, str(R.string.layout_addon_name), str(R.string.layout_addon_name_sub))
        }
        addLayoutEntry(SettingsSearchKeys.LAYOUT_CATALOG_TYPE, LayoutSection.HOME_CONTENT, str(R.string.layout_catalog_type), str(R.string.layout_catalog_type_sub))
        addLayoutEntry(SettingsSearchKeys.LAYOUT_HIDE_UNRELEASED, LayoutSection.HOME_CONTENT, str(R.string.layout_hide_unreleased), str(R.string.layout_hide_unreleased_sub))
        addLayoutEntry(SettingsSearchKeys.LAYOUT_OVERALL_RATINGS, LayoutSection.HOME_CONTENT, str(R.string.layout_overall_ratings))
        if (
            visibility.selectedHomeLayout == HomeLayout.MODERN ||
            visibility.heroSectionEnabled ||
            (visibility.selectedHomeLayout == HomeLayout.CLASSIC && visibility.focusedPosterBackdropExpandEnabled)
        ) {
            addLayoutEntry(SettingsSearchKeys.LAYOUT_HERO_AUTO_SCROLL, LayoutSection.HOME_CONTENT, str(R.string.layout_hero_description_auto_scroll), str(R.string.layout_hero_description_auto_scroll_sub))
        }

        // Sidebar
        addLayoutEntry(SettingsSearchKeys.LAYOUT_MODERN_SIDEBAR, LayoutSection.SIDEBAR, str(R.string.layout_modern_sidebar), str(R.string.layout_modern_sidebar_sub))
        if (visibility.modernSidebarEnabled) {
            if (visibility.isAndroidSPlus) {
                addLayoutEntry(SettingsSearchKeys.LAYOUT_MODERN_SIDEBAR_BLUR, LayoutSection.SIDEBAR, str(R.string.layout_modern_sidebar_blur), str(R.string.layout_modern_sidebar_blur_sub))
            }
            addLayoutEntry(SettingsSearchKeys.LAYOUT_HIDE_FLOATING_PILL, LayoutSection.SIDEBAR, str(R.string.layout_hide_floating_pill), str(R.string.layout_hide_floating_pill_sub))
        } else {
            addLayoutEntry(SettingsSearchKeys.LAYOUT_COLLAPSE_SIDEBAR, LayoutSection.SIDEBAR, str(R.string.layout_collapse_sidebar), str(R.string.layout_collapse_sidebar_sub))
        }
        addLayoutEntry(SettingsSearchKeys.LAYOUT_SHOW_DISCOVER, LayoutSection.SIDEBAR, str(R.string.layout_show_discover), str(R.string.layout_show_discover_sub))
        if (visibility.discoverLocation != DiscoverLocation.OFF) {
            addLayoutEntry(SettingsSearchKeys.LAYOUT_DISCOVER_LOCATION, LayoutSection.SIDEBAR, str(R.string.layout_discover_location_action))
        }
        addLayoutEntry(SettingsSearchKeys.LAYOUT_HIDE_CALENDAR, LayoutSection.SIDEBAR, str(R.string.layout_hide_calendar), str(R.string.layout_hide_calendar_sub))

        // Continue Watching
        addLayoutEntry(SettingsSearchKeys.LAYOUT_CW_ENABLED, LayoutSection.CONTINUE_WATCHING, str(R.string.layout_cw_enabled), str(R.string.layout_cw_enabled_sub))
        if (visibility.continueWatchingEnabled) {
            addLayoutEntry(SettingsSearchKeys.LAYOUT_CW_CARD_STYLE, LayoutSection.CONTINUE_WATCHING, str(LayoutSection.CONTINUE_WATCHING.title), str(LayoutSection.CONTINUE_WATCHING.description))
            addLayoutEntry(SettingsSearchKeys.LAYOUT_CW_EPISODE_THUMBNAILS, LayoutSection.CONTINUE_WATCHING, str(R.string.layout_use_episode_thumbnails_cw), str(R.string.layout_use_episode_thumbnails_cw_sub))
            if (visibility.useEpisodeThumbnailsInCw) {
                addLayoutEntry(SettingsSearchKeys.LAYOUT_CW_BLUR_NEXT_UP, LayoutSection.CONTINUE_WATCHING, str(R.string.layout_blur_cw_next_up), str(R.string.layout_blur_cw_next_up_sub))
            }
            addLayoutEntry(SettingsSearchKeys.LAYOUT_CW_FURTHEST_EPISODE, LayoutSection.CONTINUE_WATCHING, str(R.string.layout_next_up_furthest_episode), str(R.string.layout_next_up_furthest_episode_sub))
            addLayoutEntry(SettingsSearchKeys.LAYOUT_CW_SHOW_UNAIRED, LayoutSection.CONTINUE_WATCHING, str(R.string.layout_show_unaired_next_up), str(R.string.layout_show_unaired_next_up_sub))
            addLayoutEntry(SettingsSearchKeys.LAYOUT_CW_SHOW_PREMIERES, LayoutSection.CONTINUE_WATCHING, str(R.string.layout_show_premieres_in_cw), str(R.string.layout_show_premieres_in_cw_sub))
            addLayoutEntry(SettingsSearchKeys.LAYOUT_CW_CLICK_ACTION, LayoutSection.CONTINUE_WATCHING, str(R.string.layout_cw_click_action), str(R.string.layout_cw_click_action_sub))
            addLayoutEntry(SettingsSearchKeys.LAYOUT_CW_SORT_MODE, LayoutSection.CONTINUE_WATCHING, str(R.string.layout_cw_sort_mode), str(R.string.layout_cw_sort_mode_sub))
        }

        // Focused Poster
        if (!visibility.isModernLandscape) {
            addLayoutEntry(SettingsSearchKeys.LAYOUT_FOCUSED_EXPAND, LayoutSection.FOCUSED_POSTER, str(R.string.layout_expand_poster), str(R.string.layout_expand_poster_sub))
            if (visibility.focusedPosterBackdropExpandEnabled) {
                addLayoutEntry(SettingsSearchKeys.LAYOUT_FOCUSED_EXPAND_DELAY, LayoutSection.FOCUSED_POSTER, str(R.string.layout_expand_delay), str(R.string.layout_expand_delay_sub))
            }
        }
        val showFocusedAutoplayRow = visibility.inAppTrailerPlaybackEnabled &&
            (visibility.focusedPosterBackdropExpandEnabled || visibility.isModernLandscape)
        if (showFocusedAutoplayRow) {
            val isModern = visibility.selectedHomeLayout == HomeLayout.MODERN
            addLayoutEntry(SettingsSearchKeys.LAYOUT_FOCUSED_AUTOPLAY_TRAILER, LayoutSection.FOCUSED_POSTER, str(if (isModern) R.string.layout_autoplay_trailer else R.string.layout_autoplay_trailer_expanded))
            if (visibility.focusedPosterBackdropTrailerEnabled) {
                addLayoutEntry(SettingsSearchKeys.LAYOUT_FOCUSED_TRAILER_MUTED, LayoutSection.FOCUSED_POSTER, str(R.string.layout_trailer_muted))
                addLayoutEntry(SettingsSearchKeys.LAYOUT_FOCUSED_TRAILER_CONTINUE, LayoutSection.FOCUSED_POSTER, str(R.string.layout_trailer_continue_in_details), str(R.string.layout_trailer_continue_in_details_sub))
                if (isModern) {
                    addLayoutEntry(SettingsSearchKeys.LAYOUT_FOCUSED_TRAILER_TARGET, LayoutSection.FOCUSED_POSTER, str(R.string.layout_trailer_location), str(R.string.layout_trailer_location_sub))
                }
            }
        }

        // Poster Card Style
        addLayoutEntry(SettingsSearchKeys.LAYOUT_CARD_WIDTH, LayoutSection.POSTER_CARD, str(R.string.layout_card_width))
        addLayoutEntry(SettingsSearchKeys.LAYOUT_CARD_RADIUS, LayoutSection.POSTER_CARD, str(R.string.layout_card_radius))
        addLayoutEntry(SettingsSearchKeys.LAYOUT_LANDSCAPE_POSTERS, LayoutSection.POSTER_CARD, str(R.string.layout_landscape_posters), str(R.string.layout_landscape_posters_sub))
        addLayoutEntry(SettingsSearchKeys.LAYOUT_LANDSCAPE_CLEARLOGO, LayoutSection.POSTER_CARD, str(R.string.layout_always_show_landscape_clearlogo), str(R.string.layout_always_show_landscape_clearlogo_sub))
        addLayoutEntry(SettingsSearchKeys.LAYOUT_SHOW_LIBRARY_BADGE, LayoutSection.POSTER_CARD, str(R.string.layout_show_library_badge), str(R.string.layout_show_library_badge_sub))

        // Card Depth
        addLayoutEntry(SettingsSearchKeys.LAYOUT_CARD_DEPTH_ENABLED, LayoutSection.CARD_DEPTH, str(R.string.settings_card_depth_enabled), str(R.string.settings_card_depth_description))
        if (visibility.cardDepthEnabled) {
            addLayoutEntry(SettingsSearchKeys.LAYOUT_CARD_DEPTH_EDGE, LayoutSection.CARD_DEPTH, str(R.string.settings_card_depth_edge))
            addLayoutEntry(SettingsSearchKeys.LAYOUT_CARD_DEPTH_SHEEN, LayoutSection.CARD_DEPTH, str(R.string.settings_card_depth_sheen))
            addLayoutEntry(SettingsSearchKeys.LAYOUT_CARD_DEPTH_COVERAGE, LayoutSection.CARD_DEPTH, str(R.string.settings_card_depth_edge_coverage))
            addLayoutEntry(SettingsSearchKeys.LAYOUT_CARD_DEPTH_FINE_TUNE, LayoutSection.CARD_DEPTH, str(R.string.settings_card_depth_fine_tune), str(R.string.settings_card_depth_fine_tune_hint_tv))
        }

        // Custom Posters
        addLayoutEntry(SettingsSearchKeys.LAYOUT_CUSTOM_POSTER_QR, LayoutSection.CUSTOM_POSTERS, str(R.string.layout_custom_poster_qr))
        if (visibility.customPosterActive) {
            addLayoutEntry(SettingsSearchKeys.LAYOUT_CUSTOM_POSTER_CLEAR, LayoutSection.CUSTOM_POSTERS, str(R.string.layout_custom_poster_clear))
        }

        // Detail Page
        addLayoutEntry(SettingsSearchKeys.LAYOUT_DETAIL_OVERLAY_STYLE, LayoutSection.DETAIL_PAGE, str(R.string.layout_episode_options_overlay), str(R.string.layout_episode_options_overlay_sub))
        addLayoutEntry(SettingsSearchKeys.LAYOUT_DETAIL_SHUFFLE, LayoutSection.DETAIL_PAGE, str(R.string.random_episode_title), str(R.string.layout_random_episode_sub))
        addLayoutEntry(SettingsSearchKeys.LAYOUT_DETAIL_SEASON_POSTERS, LayoutSection.DETAIL_PAGE, str(R.string.layout_season_posters), str(R.string.layout_season_posters_sub))
        addLayoutEntry(SettingsSearchKeys.LAYOUT_DETAIL_BLUR_EPISODES, LayoutSection.DETAIL_PAGE, str(R.string.layout_blur_unwatched), str(R.string.layout_blur_unwatched_sub))
        addLayoutEntry(SettingsSearchKeys.LAYOUT_DETAIL_EPISODE_RATINGS, LayoutSection.DETAIL_PAGE, str(R.string.layout_episode_ratings), str(R.string.layout_episode_ratings_sub))
        if (visibility.inAppTrailerPlaybackEnabled) {
            addLayoutEntry(SettingsSearchKeys.LAYOUT_DETAIL_AUTOPLAY_TRAILERS, LayoutSection.DETAIL_PAGE, str(R.string.audio_autoplay_trailers))
            if (visibility.detailPageTrailerAutoplayEnabled) {
                addLayoutEntry(SettingsSearchKeys.LAYOUT_DETAIL_TRAILER_BG, LayoutSection.DETAIL_PAGE, str(R.string.layout_trailer_play_in_background), str(R.string.layout_trailer_play_in_background_sub))
                if (visibility.detailPageTrailerPlayInBackground) {
                    addLayoutEntry(SettingsSearchKeys.LAYOUT_DETAIL_TRAILER_PAUSE_SCROLL, LayoutSection.DETAIL_PAGE, str(R.string.layout_trailer_pause_on_scroll), str(R.string.layout_trailer_pause_on_scroll_sub))
                }
                addLayoutEntry(SettingsSearchKeys.LAYOUT_DETAIL_TRAILER_DELAY, LayoutSection.DETAIL_PAGE, str(R.string.audio_trailer_delay))
            }
            if (visibility.youTubeTrailerPlaybackEnabled) {
                addLayoutEntry(SettingsSearchKeys.LAYOUT_DETAIL_TRAILER_4K, LayoutSection.DETAIL_PAGE, str(R.string.layout_trailer_4k), str(R.string.layout_trailer_4k_sub))
                addLayoutEntry(SettingsSearchKeys.LAYOUT_DETAIL_TRAILER_SUBTITLES, LayoutSection.DETAIL_PAGE, str(R.string.layout_trailer_subtitles), str(R.string.layout_trailer_subtitles_sub))
            }
        }
        addLayoutEntry(SettingsSearchKeys.LAYOUT_DETAIL_TRAILER_BUTTON, LayoutSection.DETAIL_PAGE, str(R.string.layout_trailer_button), str(R.string.layout_trailer_button_sub))
        addLayoutEntry(SettingsSearchKeys.LAYOUT_DETAIL_PREFER_EXTERNAL_META, LayoutSection.DETAIL_PAGE, str(R.string.layout_prefer_external_meta), str(R.string.layout_prefer_external_meta_sub))
        addLayoutEntry(SettingsSearchKeys.LAYOUT_DETAIL_FULL_RELEASE_DATE, LayoutSection.DETAIL_PAGE, str(R.string.layout_show_full_release_date), str(R.string.layout_show_full_release_date_sub))

        // Streams
        addLayoutEntry(SettingsSearchKeys.LAYOUT_STREAMS_SIZE_BADGES, LayoutSection.STREAMS, str(R.string.settings_stream_size_badges_title), str(R.string.settings_stream_size_badges_description))
        addLayoutEntry(SettingsSearchKeys.LAYOUT_STREAMS_BADGE_POSITION, LayoutSection.STREAMS, str(R.string.settings_stream_badge_position_title))
        addLayoutEntry(SettingsSearchKeys.LAYOUT_STREAMS_FUSION_URLS, LayoutSection.STREAMS, str(R.string.settings_stream_badge_urls_title))
        addLayoutEntry(SettingsSearchKeys.LAYOUT_STREAMS_BADGES_IN_PLAYER, LayoutSection.STREAMS, str(R.string.settings_stream_badges_in_player_title), str(R.string.settings_stream_badges_in_player_description))
        if (visibility.streamBadgeShowInPlayer && visibility.streamBadgeHasImport) {
            addLayoutEntry(SettingsSearchKeys.LAYOUT_STREAMS_PLAYER_BADGES, LayoutSection.STREAMS, str(R.string.settings_stream_player_badges_title))
        }
        addLayoutEntry(SettingsSearchKeys.LAYOUT_STREAMS_ADDON_LOGO, LayoutSection.STREAMS, str(R.string.settings_stream_addon_logo_title), str(R.string.settings_stream_addon_logo_description))
    }

    // ── Content Discovery ────────────────────────────────────────────────
    if (SettingsCategory.CONTENT_DISCOVERY in visibleCategories) {
        val categoryLabel = str(R.string.settings_content_discovery)
        addEntry(
            key = SettingsSearchKeys.DISCOVERY_ADDONS,
            title = str(R.string.addon_title),
            visibleSubtitle = str(R.string.settings_content_discovery_addons_list_subtitle),
            categoryLabel = categoryLabel,
            icon = Icons.Default.Explore,
            target = SettingsSearchTarget.Addons
        )
        addEntry(
            key = SettingsSearchKeys.DISCOVERY_MEDIA_SERVERS,
            title = str(R.string.settings_media_servers),
            categoryLabel = categoryLabel,
            icon = Icons.Default.Dns,
            target = SettingsSearchTarget.CategoryItem(
                category = SettingsCategory.CONTENT_DISCOVERY,
                openMediaServers = true
            )
        )
        if (visibility.pluginsEnabled && !visibility.isEssentialMode) {
            addEntry(
                key = SettingsSearchKeys.DISCOVERY_PLUGINS,
                title = str(R.string.plugin_title),
                visibleSubtitle = str(R.string.settings_content_discovery_plugins_subtitle),
                categoryLabel = categoryLabel,
                icon = Icons.Default.Explore,
                target = SettingsSearchTarget.Plugins
            )
        }
        if (!visibility.isAddonManagementReadOnly && !visibility.isEssentialMode) {
            addEntry(
                key = SettingsSearchKeys.DISCOVERY_CATALOG_ORDER,
                title = str(R.string.addon_reorder_title),
                visibleSubtitle = str(R.string.addon_reorder_subtitle),
                categoryLabel = categoryLabel,
                icon = Icons.Default.Explore,
                target = SettingsSearchTarget.CatalogOrder
            )
        }
        if (!visibility.isEssentialMode) {
            addEntry(
                key = SettingsSearchKeys.DISCOVERY_COLLECTIONS,
                title = str(R.string.collections_card_title),
                visibleSubtitle = str(R.string.collections_card_subtitle),
                categoryLabel = categoryLabel,
                icon = Icons.Default.Explore,
                target = SettingsSearchTarget.Collections
            )
        }
    }

    // ── Playback ─────────────────────────────────────────────────────────
    if (SettingsCategory.PLAYBACK in visibleCategories) {
        val categoryLabel = str(R.string.settings_playback)
        if (visibility.isEssentialMode) {
            addCategoryItem(SettingsCategory.PLAYBACK, categoryLabel, Icons.Rounded.PlayArrow, SettingsSearchKeys.ESSENTIAL_STREAM_SELECTION, str(R.string.essential_stream_selection), str(R.string.essential_stream_selection_subtitle), lazyItemKey = "playback_basics")
            addCategoryItem(SettingsCategory.PLAYBACK, categoryLabel, Icons.Rounded.PlayArrow, SettingsSearchKeys.ESSENTIAL_AUTOPLAY_NEXT, str(R.string.essential_autoplay_next_episode), str(R.string.essential_autoplay_next_episode_subtitle), lazyItemKey = "playback_basics")
            addCategoryItem(SettingsCategory.PLAYBACK, categoryLabel, Icons.Rounded.PlayArrow, SettingsSearchKeys.ESSENTIAL_POST_PLAY, str(R.string.autoplay_post_play_recommendations), str(R.string.autoplay_post_play_recommendations_sub), lazyItemKey = "playback_basics")
            addCategoryItem(SettingsCategory.PLAYBACK, categoryLabel, Icons.Rounded.PlayArrow, SettingsSearchKeys.ESSENTIAL_P2P, str(R.string.essential_p2p_streams), str(R.string.essential_p2p_streams_subtitle), lazyItemKey = "playback_basics")
            addCategoryItem(SettingsCategory.PLAYBACK, categoryLabel, Icons.Rounded.PlayArrow, SettingsSearchKeys.ESSENTIAL_SUBTITLE_LANG, str(R.string.essential_subtitle_language), str(R.string.essential_subtitle_language_subtitle), lazyItemKey = "subtitles_audio")
            addCategoryItem(SettingsCategory.PLAYBACK, categoryLabel, Icons.Rounded.PlayArrow, SettingsSearchKeys.ESSENTIAL_FORCED_SUBS, str(R.string.sub_use_forced_subtitles), str(R.string.sub_use_forced_subtitles_desc), lazyItemKey = "subtitles_audio")
            addCategoryItem(SettingsCategory.PLAYBACK, categoryLabel, Icons.Rounded.PlayArrow, SettingsSearchKeys.ESSENTIAL_AUDIO_LANG, str(R.string.essential_audio_language), str(R.string.essential_audio_language_subtitle), lazyItemKey = "subtitles_audio")
            addCategoryItem(SettingsCategory.PLAYBACK, categoryLabel, Icons.Rounded.PlayArrow, SettingsSearchKeys.ESSENTIAL_DECODER_PRIORITY, str(R.string.audio_decoder_priority), str(R.string.audio_decoder_controls), lazyItemKey = "subtitles_audio")
        } else {
            val ps = visibility.playerSettings
            val visiblePlaybackSections = visibility.visiblePlaybackSections.toSet()
            val usesExternalPlayer = ps.playerPreference == PlayerPreference.EXTERNAL

            fun addPlaybackEntry(
                key: String,
                section: PlaybackSection,
                title: String,
                visibleSubtitle: String = "",
                fallbackTargetKey: String? = null
            ) {
                if (section !in visiblePlaybackSections) return
                addEntry(
                    key = key,
                    title = title,
                    visibleSubtitle = visibleSubtitle,
                    categoryLabel = categoryLabel,
                    sectionLabel = str(section.title),
                    icon = Icons.Rounded.PlayArrow,
                    target = SettingsSearchTarget.CategoryItem(
                        category = SettingsCategory.PLAYBACK,
                        targetKey = key,
                        fallbackTargetKey = fallbackTargetKey,
                        playbackSection = section
                    )
                )
            }

            // Player section
            addPlaybackEntry(SettingsSearchKeys.PLAYBACK_DEFAULT_PLAYER, PlaybackSection.PLAYER, str(R.string.playback_default_player))
            addPlaybackEntry(SettingsSearchKeys.PLAYBACK_INTERNAL_ENGINE, PlaybackSection.PLAYER, str(R.string.playback_internal_player_engine), fallbackTargetKey = SettingsSearchKeys.PLAYBACK_DEFAULT_PLAYER)
            addPlaybackEntry(SettingsSearchKeys.PLAYBACK_AUTO_SWITCH_ENGINE, PlaybackSection.PLAYER, str(R.string.playback_auto_switch_internal_player_on_error), str(R.string.playback_auto_switch_internal_player_on_error_sub), fallbackTargetKey = SettingsSearchKeys.PLAYBACK_DEFAULT_PLAYER)
            if (!usesExternalPlayer) {
                addPlaybackEntry(SettingsSearchKeys.PLAYBACK_RELEASE_DECODER, PlaybackSection.PLAYER, str(R.string.playback_release_decoder_on_background), str(R.string.playback_release_decoder_on_background_sub))
            }
            if (ps.playerPreference != PlayerPreference.INTERNAL) {
                addPlaybackEntry(SettingsSearchKeys.PLAYBACK_EXTERNAL_FORWARD_SUBS, PlaybackSection.PLAYER, str(R.string.playback_external_forward_subtitles), str(R.string.playback_external_forward_subtitles_sub))
                addPlaybackEntry(SettingsSearchKeys.PLAYBACK_EXTERNAL_SEND_SKIP, PlaybackSection.PLAYER, str(R.string.playback_external_send_skip_segments), str(R.string.playback_external_send_skip_segments_sub))
            }

            // Stream Selection section
            addPlaybackEntry(SettingsSearchKeys.PLAYBACK_STREAM_AUTO_PLAY, PlaybackSection.STREAM_SELECTION, str(R.string.autoplay_stream_selection))
            if (ps.streamAutoPlayMode == StreamAutoPlayMode.REGEX_MATCH) {
                addPlaybackEntry(SettingsSearchKeys.PLAYBACK_STREAM_REGEX, PlaybackSection.STREAM_SELECTION, str(R.string.autoplay_regex_title))
            }
            if (ps.streamAutoPlayMode != StreamAutoPlayMode.MANUAL) {
                val blockedByEngineSwitch =
                    ps.autoSwitchInternalPlayerOnError && !ps.streamAutoPlayFallbackOnFailure
                addPlaybackEntry(SettingsSearchKeys.PLAYBACK_FALLBACK_NEXT_SOURCE, PlaybackSection.STREAM_SELECTION, str(R.string.autoplay_fallback_next_source), str(R.string.autoplay_fallback_next_source_sub), fallbackTargetKey = SettingsSearchKeys.PLAYBACK_STREAM_AUTO_PLAY)
                if (ps.streamAutoPlayFallbackOnFailure && !blockedByEngineSwitch) {
                    addPlaybackEntry(SettingsSearchKeys.PLAYBACK_FALLBACK_MAX_SOURCES, PlaybackSection.STREAM_SELECTION, str(R.string.autoplay_fallback_max_sources), str(R.string.autoplay_fallback_max_sources_sub))
                    addPlaybackEntry(SettingsSearchKeys.PLAYBACK_FALLBACK_STARTUP_TIMEOUT, PlaybackSection.STREAM_SELECTION, str(R.string.autoplay_fallback_startup_timeout), str(R.string.autoplay_fallback_startup_timeout_sub))
                }
                val effectiveAutoPlaySource = if (
                    !visibility.pluginsEnabled &&
                    ps.streamAutoPlaySource == StreamAutoPlaySource.ENABLED_PLUGINS_ONLY
                ) {
                    StreamAutoPlaySource.INSTALLED_ADDONS_ONLY
                } else {
                    ps.streamAutoPlaySource
                }
                addPlaybackEntry(SettingsSearchKeys.PLAYBACK_AUTOPLAY_SCOPE, PlaybackSection.STREAM_SELECTION, str(R.string.autoplay_scope))
                if (effectiveAutoPlaySource != StreamAutoPlaySource.ENABLED_PLUGINS_ONLY) {
                    addPlaybackEntry(SettingsSearchKeys.PLAYBACK_ALLOWED_ADDONS, PlaybackSection.STREAM_SELECTION, str(R.string.autoplay_allowed_addons))
                }
                if (visibility.pluginsEnabled && effectiveAutoPlaySource != StreamAutoPlaySource.INSTALLED_ADDONS_ONLY) {
                    addPlaybackEntry(SettingsSearchKeys.PLAYBACK_ALLOWED_PLUGINS, PlaybackSection.STREAM_SELECTION, str(R.string.autoplay_allowed_plugins))
                }
            }
            addPlaybackEntry(SettingsSearchKeys.PLAYBACK_STREAM_TIMEOUT, PlaybackSection.STREAM_SELECTION, str(R.string.autoplay_timeout_title), str(R.string.autoplay_timeout_sub))
            addPlaybackEntry(SettingsSearchKeys.PLAYBACK_PRELOAD_NEXT_EPISODE, PlaybackSection.STREAM_SELECTION, str(R.string.autoplay_preload_next_episode), str(R.string.autoplay_preload_next_episode_sub))
            addPlaybackEntry(SettingsSearchKeys.PLAYBACK_REUSE_LAST_LINK, PlaybackSection.STREAM_SELECTION, str(R.string.autoplay_reuse_last_link), str(R.string.autoplay_reuse_last_link_sub))
            if (ps.streamReuseLastLinkEnabled) {
                addPlaybackEntry(SettingsSearchKeys.PLAYBACK_LAST_LINK_CACHE, PlaybackSection.STREAM_SELECTION, str(R.string.autoplay_last_link_cache))
            }

            // Up Next section
            addPlaybackEntry(SettingsSearchKeys.PLAYBACK_AUTO_PLAY_NEXT, PlaybackSection.UP_NEXT, str(R.string.autoplay_next_episode), str(R.string.autoplay_next_episode_sub))
            if (ps.streamAutoPlayNextEpisodeEnabled && ps.streamAutoPlayMode == StreamAutoPlayMode.MANUAL) {
                addPlaybackEntry(SettingsSearchKeys.PLAYBACK_NEXT_EPISODE_FALLBACK, PlaybackSection.UP_NEXT, str(R.string.autoplay_next_episode_fallback), str(R.string.autoplay_next_episode_fallback_sub))
            }
            addPlaybackEntry(SettingsSearchKeys.PLAYBACK_THRESHOLD_MODE, PlaybackSection.UP_NEXT, str(R.string.autoplay_threshold_mode))
            when (ps.nextEpisodeThresholdMode) {
                NextEpisodeThresholdMode.PERCENTAGE -> addPlaybackEntry(
                    key = SettingsSearchKeys.PLAYBACK_THRESHOLD_PERCENT,
                    section = PlaybackSection.UP_NEXT,
                    title = str(R.string.autoplay_threshold_pct_title),
                    visibleSubtitle = str(R.string.autoplay_threshold_pct_sub)
                )
                NextEpisodeThresholdMode.MINUTES_BEFORE_END -> addPlaybackEntry(
                    key = SettingsSearchKeys.PLAYBACK_THRESHOLD_MINUTES,
                    section = PlaybackSection.UP_NEXT,
                    title = str(R.string.autoplay_threshold_min_title),
                    visibleSubtitle = str(R.string.autoplay_threshold_pct_sub)
                )
            }
            if (ps.streamAutoPlayNextEpisodeEnabled) {
                addPlaybackEntry(SettingsSearchKeys.PLAYBACK_STILL_WATCHING, PlaybackSection.UP_NEXT, str(R.string.still_watching_setting_title), str(R.string.still_watching_setting_sub))
                if (ps.stillWatchingEnabled) {
                    addPlaybackEntry(SettingsSearchKeys.PLAYBACK_STILL_WATCHING_THRESHOLD, PlaybackSection.UP_NEXT, str(R.string.still_watching_threshold_title), str(R.string.still_watching_threshold_sub))
                }
            }
            addPlaybackEntry(SettingsSearchKeys.PLAYBACK_PREFER_BINGE_GROUP, PlaybackSection.UP_NEXT, str(R.string.autoplay_prefer_binge_group), str(R.string.autoplay_prefer_binge_group_sub))
            if (ps.streamAutoPlayPreferBingeGroupForNextEpisode) {
                addPlaybackEntry(SettingsSearchKeys.PLAYBACK_REUSE_BINGE_GROUP, PlaybackSection.UP_NEXT, str(R.string.autoplay_reuse_binge_group), str(R.string.autoplay_reuse_binge_group_sub))
            }
            addPlaybackEntry(SettingsSearchKeys.PLAYBACK_POST_PLAY_RECOMMENDATIONS, PlaybackSection.UP_NEXT, str(R.string.autoplay_post_play_recommendations), str(R.string.autoplay_post_play_recommendations_sub))
            if (ps.postPlayRecommendationsEnabled) {
                addPlaybackEntry(SettingsSearchKeys.PLAYBACK_POST_PLAY_MOVIE_THRESHOLD, PlaybackSection.UP_NEXT, str(R.string.autoplay_post_play_movie_threshold), str(R.string.autoplay_post_play_movie_threshold_sub))
            }

            // Skip Segments section
            addPlaybackEntry(SettingsSearchKeys.PLAYBACK_SKIP_INTRO, PlaybackSection.SKIP_SEGMENTS, str(R.string.playback_skip_intro), str(R.string.playback_skip_intro_sub))
            addPlaybackEntry(SettingsSearchKeys.PLAYBACK_AUTO_SKIP_INTRO, PlaybackSection.SKIP_SEGMENTS, str(R.string.auto_skip_intro), str(R.string.auto_skip_intro_sub), fallbackTargetKey = SettingsSearchKeys.PLAYBACK_SKIP_INTRO)
            addPlaybackEntry(SettingsSearchKeys.PLAYBACK_AUTO_SKIP_RECAP, PlaybackSection.SKIP_SEGMENTS, str(R.string.auto_skip_recap), str(R.string.auto_skip_recap_sub), fallbackTargetKey = SettingsSearchKeys.PLAYBACK_SKIP_INTRO)
            addPlaybackEntry(SettingsSearchKeys.PLAYBACK_AUTO_SKIP_OUTRO, PlaybackSection.SKIP_SEGMENTS, str(R.string.auto_skip_outro), str(R.string.auto_skip_outro_sub), fallbackTargetKey = SettingsSearchKeys.PLAYBACK_SKIP_INTRO)
            addPlaybackEntry(SettingsSearchKeys.PLAYBACK_AUTO_SKIP_CREDITS, PlaybackSection.SKIP_SEGMENTS, str(R.string.auto_skip_movie_credits), str(R.string.auto_skip_movie_credits_sub), fallbackTargetKey = SettingsSearchKeys.PLAYBACK_SKIP_INTRO)

            // Player Interface section
            addPlaybackEntry(SettingsSearchKeys.PLAYBACK_LOADING_OVERLAY, PlaybackSection.PLAYER_INTERFACE, str(R.string.playback_loading_overlay), str(R.string.playback_loading_overlay_sub))
            addPlaybackEntry(SettingsSearchKeys.PLAYBACK_SHOW_LOADING_STATUS, PlaybackSection.PLAYER_INTERFACE, str(R.string.playback_show_loading_status), str(R.string.playback_show_loading_status_sub))
            addPlaybackEntry(SettingsSearchKeys.PLAYBACK_PAUSE_OVERLAY, PlaybackSection.PLAYER_INTERFACE, str(R.string.playback_pause_overlay), str(R.string.playback_pause_overlay_sub))
            addPlaybackEntry(SettingsSearchKeys.PLAYBACK_OSD_CLOCK, PlaybackSection.PLAYER_INTERFACE, str(R.string.playback_osd_clock), str(R.string.playback_show_clock_sub))
            addPlaybackEntry(SettingsSearchKeys.PLAYBACK_PARENTAL_GUIDE, PlaybackSection.PLAYER_INTERFACE, str(R.string.playback_parental_guide), str(R.string.playback_parental_guide_sub))
            addPlaybackEntry(SettingsSearchKeys.PLAYBACK_SHOW_CHAPTERS, PlaybackSection.PLAYER_INTERFACE, str(R.string.playback_exo_chapters_title), str(R.string.playback_exo_chapters_sub))
            addPlaybackEntry(SettingsSearchKeys.PLAYBACK_SHOW_CHAPTER_TITLE, PlaybackSection.PLAYER_INTERFACE, str(R.string.playback_chapter_title_title), str(R.string.playback_chapter_title_sub), fallbackTargetKey = SettingsSearchKeys.PLAYBACK_SHOW_CHAPTERS)

            // Audio section
            addPlaybackEntry(SettingsSearchKeys.PLAYBACK_AUDIO_PREFERRED, PlaybackSection.AUDIO, str(R.string.audio_preferred_lang))
            addPlaybackEntry(SettingsSearchKeys.PLAYBACK_AUDIO_SECONDARY, PlaybackSection.AUDIO, str(R.string.sub_secondary_lang))
            if (ps.usesExoPlayerEngine) {
                addPlaybackEntry(SettingsSearchKeys.PLAYBACK_AUDIO_SKIP_SILENCE, PlaybackSection.AUDIO, str(R.string.audio_skip_silence), str(R.string.audio_skip_silence_sub))
                addPlaybackEntry(SettingsSearchKeys.PLAYBACK_AUDIO_NIGHT_MODE, PlaybackSection.AUDIO, str(R.string.audio_night_mode), str(R.string.audio_night_mode_sub))
            }
            addPlaybackEntry(SettingsSearchKeys.PLAYBACK_AUDIO_REMEMBER_DELAY, PlaybackSection.AUDIO, str(R.string.audio_remember_delay_per_device), str(R.string.audio_remember_delay_per_device_sub))
            if (ps.usesExoPlayerEngine) {
                addPlaybackEntry(SettingsSearchKeys.PLAYBACK_AUDIO_DECODER_PRIORITY, PlaybackSection.AUDIO, str(R.string.audio_decoder_priority))
                addPlaybackEntry(SettingsSearchKeys.PLAYBACK_AUDIO_DOWNMIX, PlaybackSection.AUDIO, str(R.string.audio_enable_downmix_title), str(R.string.audio_enable_downmix_subtitle), fallbackTargetKey = SettingsSearchKeys.PLAYBACK_AUDIO_DECODER_PRIORITY)
                if (ps.effectiveDownmixEnabled) {
                    addPlaybackEntry(SettingsSearchKeys.PLAYBACK_AUDIO_CHANNELS, PlaybackSection.AUDIO, str(R.string.audio_number_of_channels))
                    addPlaybackEntry(SettingsSearchKeys.PLAYBACK_AUDIO_MAINTAIN_ORIGINAL, PlaybackSection.AUDIO, str(R.string.audio_maintain_original_audio_on_downmix_title), str(R.string.audio_maintain_original_audio_on_downmix_subtitle))
                    addPlaybackEntry(SettingsSearchKeys.PLAYBACK_AUDIO_LFE_LEVEL, PlaybackSection.AUDIO, str(R.string.audio_downmix_lfe_level), str(R.string.audio_downmix_lfe_level_sub), fallbackTargetKey = SettingsSearchKeys.PLAYBACK_AUDIO_CHANNELS)
                }
                addPlaybackEntry(SettingsSearchKeys.PLAYBACK_AUDIO_TUNNELED, PlaybackSection.AUDIO, str(R.string.audio_tunneled), str(R.string.audio_tunneled_sub))
                addPlaybackEntry(SettingsSearchKeys.PLAYBACK_AUDIO_OPTICAL_AC3, PlaybackSection.AUDIO, str(R.string.audio_force_optical_passthrough), str(R.string.audio_force_optical_passthrough_sub), fallbackTargetKey = SettingsSearchKeys.PLAYBACK_AUDIO_DECODER_PRIORITY)
            }

            // Subtitles section
            addPlaybackEntry(SettingsSearchKeys.PLAYBACK_SUB_PREFERRED, PlaybackSection.SUBTITLES, str(R.string.sub_preferred_lang))
            addPlaybackEntry(SettingsSearchKeys.PLAYBACK_SUB_SECONDARY, PlaybackSection.SUBTITLES, str(R.string.sub_secondary_lang))
            addPlaybackEntry(SettingsSearchKeys.PLAYBACK_SUB_AUTO_SYNC, PlaybackSection.SUBTITLES, str(R.string.autosync_setting_title), str(R.string.autosync_setting_description))
            if (visibility.autoSyncEnabled) {
                addPlaybackEntry(SettingsSearchKeys.PLAYBACK_SUB_AUTO_SYNC_TOLERANCE, PlaybackSection.SUBTITLES, str(R.string.autosync_tolerance_title), str(R.string.autosync_tolerance_description))
            }
            addPlaybackEntry(SettingsSearchKeys.PLAYBACK_SUB_AUDIO_SYNC, PlaybackSection.SUBTITLES, str(R.string.audio_sync_setting_title), str(R.string.audio_sync_setting_description), fallbackTargetKey = SettingsSearchKeys.PLAYBACK_SUB_AUTO_SYNC)
            if (visibility.autoSyncEnabled && visibility.audioSyncFallbackEnabled) {
                addPlaybackEntry(SettingsSearchKeys.PLAYBACK_SUB_AUDIO_SYNC_MODEL, PlaybackSection.SUBTITLES, str(R.string.audio_sync_model_title, visibility.audioSyncModelSizeMb))
                addPlaybackEntry(SettingsSearchKeys.PLAYBACK_SUB_AUDIO_SYNC_SAMPLING, PlaybackSection.SUBTITLES, str(R.string.audio_sync_sampling_title), str(R.string.audio_sync_sampling_description))
            }
            addPlaybackEntry(SettingsSearchKeys.PLAYBACK_SUB_FORCED, PlaybackSection.SUBTITLES, str(R.string.sub_use_forced_subtitles), str(R.string.sub_use_forced_subtitles_desc))
            addPlaybackEntry(SettingsSearchKeys.PLAYBACK_SUB_ONLY_PREFERRED, PlaybackSection.SUBTITLES, str(R.string.sub_show_only_preferred_languages), str(R.string.sub_show_only_preferred_languages_desc), fallbackTargetKey = SettingsSearchKeys.PLAYBACK_SUB_PREFERRED)
            addPlaybackEntry(SettingsSearchKeys.PLAYBACK_SUB_STRIP_SDH, PlaybackSection.SUBTITLES, str(R.string.sub_strip_sdh), str(R.string.sub_strip_sdh_desc))
            addPlaybackEntry(SettingsSearchKeys.PLAYBACK_SUB_APPEARANCE, PlaybackSection.SUBTITLES, str(R.string.sub_appearance), str(R.string.sub_appearance_desc))
            addPlaybackEntry(SettingsSearchKeys.PLAYBACK_SUB_HDR_STYLE, PlaybackSection.SUBTITLES, str(R.string.sub_hdr_style), str(R.string.sub_hdr_style_sub))
            if (ps.subtitleStyle.hdrStyleEnabled) {
                addPlaybackEntry(SettingsSearchKeys.PLAYBACK_SUB_HDR_COLOR, PlaybackSection.SUBTITLES, str(R.string.sub_hdr_text_color))
                addPlaybackEntry(SettingsSearchKeys.PLAYBACK_SUB_HDR_BRIGHTNESS, PlaybackSection.SUBTITLES, str(R.string.sub_hdr_brightness))
                addPlaybackEntry(SettingsSearchKeys.PLAYBACK_SUB_HDR_DIM_CONTROLS, PlaybackSection.SUBTITLES, str(R.string.sub_hdr_dim_player_controls), str(R.string.sub_hdr_dim_player_controls_sub))
            }
            addPlaybackEntry(SettingsSearchKeys.PLAYBACK_SUB_LIBASS, PlaybackSection.SUBTITLES, str(R.string.sub_libass), str(R.string.sub_libass_sub))
            if (ps.useLibass) {
                addPlaybackEntry(SettingsSearchKeys.PLAYBACK_SUB_LIBASS_MODE, PlaybackSection.SUBTITLES, str(R.string.sub_libass_render_mode), str(R.string.sub_libass_render_mode_sub), fallbackTargetKey = SettingsSearchKeys.PLAYBACK_SUB_LIBASS)
                addPlaybackEntry(SettingsSearchKeys.PLAYBACK_SUB_LIBASS_SCALE, PlaybackSection.SUBTITLES, str(R.string.sub_libass_render_scale), str(R.string.sub_libass_render_scale_sub))
            }

            // Video section
            addPlaybackEntry(SettingsSearchKeys.PLAYBACK_VIDEO_AFR, PlaybackSection.VIDEO, str(R.string.playback_afr_mode))
            addPlaybackEntry(SettingsSearchKeys.PLAYBACK_VIDEO_RES_MATCH, PlaybackSection.VIDEO, str(R.string.playback_resolution_matching), str(R.string.playback_resolution_matching_sub))
            if (ps.usesExoPlayerEngine) {
                addPlaybackEntry(SettingsSearchKeys.PLAYBACK_VIDEO_DV7, PlaybackSection.VIDEO, str(R.string.dv7_handling_title))
                addPlaybackEntry(SettingsSearchKeys.PLAYBACK_VIDEO_DV7_PRESERVE, PlaybackSection.VIDEO, str(R.string.audio_dv7_preserve_mapping_title), str(R.string.audio_dv7_preserve_mapping_sub), fallbackTargetKey = SettingsSearchKeys.PLAYBACK_VIDEO_DV7)
                addPlaybackEntry(SettingsSearchKeys.PLAYBACK_VIDEO_DV5, PlaybackSection.VIDEO, str(R.string.audio_dv5_to_dv81_title), str(R.string.audio_dv5_to_dv81_sub), fallbackTargetKey = SettingsSearchKeys.PLAYBACK_VIDEO_DV7)
                addPlaybackEntry(SettingsSearchKeys.PLAYBACK_VIDEO_L5, PlaybackSection.VIDEO, str(R.string.audio_zero_dovi_l5_title), str(R.string.audio_zero_dovi_l5_sub))
                addPlaybackEntry(SettingsSearchKeys.PLAYBACK_VIDEO_STRIP_HDR10PLUS, PlaybackSection.VIDEO, str(R.string.audio_strip_hdr10plus_title), str(R.string.audio_strip_hdr10plus_sub))
                addPlaybackEntry(SettingsSearchKeys.PLAYBACK_VIDEO_TRUE_BLACK, PlaybackSection.VIDEO, str(R.string.playback_true_black_letterbox), str(R.string.playback_true_black_letterbox_sub))
            }
            if (ps.usesMpvEngine) {
                addPlaybackEntry(SettingsSearchKeys.PLAYBACK_VIDEO_MPV_HWDEC, PlaybackSection.VIDEO, str(R.string.audio_mpv_hwdec_title))
                addPlaybackEntry(SettingsSearchKeys.PLAYBACK_VIDEO_MPV_HI10P, PlaybackSection.VIDEO, str(R.string.audio_mpv_hi10p_gnext_sw_title), str(R.string.audio_mpv_hi10p_gnext_sw_subtitle))
            }

            // Buffer & Network section (only when ExoPlayer engine is active)
            if (PlaybackSection.BUFFER_NETWORK in visiblePlaybackSections) {
                addPlaybackEntry(SettingsSearchKeys.PLAYBACK_BUF_NATIVE_MEMORY, PlaybackSection.BUFFER_NETWORK, str(R.string.playback_net_nuvio_performance_mode), str(R.string.playback_net_nuvio_performance_mode_sub))
                addPlaybackEntry(SettingsSearchKeys.PLAYBACK_BUF_CUSTOM, PlaybackSection.BUFFER_NETWORK, str(R.string.playback_buffer_custom), str(R.string.playback_buffer_custom_sub))
                if (ps.bufferEngineEnabled) {
                    addPlaybackEntry(SettingsSearchKeys.PLAYBACK_BUF_MIN, PlaybackSection.BUFFER_NETWORK, str(R.string.playback_buffer_min), str(R.string.playback_buffer_min_sub))
                    addPlaybackEntry(SettingsSearchKeys.PLAYBACK_BUF_MAX, PlaybackSection.BUFFER_NETWORK, str(R.string.playback_buffer_max), str(R.string.playback_buffer_max_sub))
                    addPlaybackEntry(SettingsSearchKeys.PLAYBACK_BUF_INITIAL, PlaybackSection.BUFFER_NETWORK, str(R.string.playback_buffer_initial), str(R.string.playback_buffer_initial_sub))
                    addPlaybackEntry(SettingsSearchKeys.PLAYBACK_BUF_REBUFFER, PlaybackSection.BUFFER_NETWORK, str(R.string.playback_buffer_after_rebuffer), str(R.string.playback_buffer_after_rebuffer_sub))
                    addPlaybackEntry(SettingsSearchKeys.PLAYBACK_BUF_BACK, PlaybackSection.BUFFER_NETWORK, str(R.string.playback_buffer_back), str(R.string.playback_buffer_back_sub))
                    addPlaybackEntry(SettingsSearchKeys.PLAYBACK_BUF_MANAGED, PlaybackSection.BUFFER_NETWORK, str(R.string.playback_buffer_managed), str(R.string.playback_buffer_managed_sub))
                    addPlaybackEntry(SettingsSearchKeys.PLAYBACK_BUF_TARGET, PlaybackSection.BUFFER_NETWORK, str(R.string.playback_buffer_target), str(R.string.playback_buffer_target_sub), fallbackTargetKey = SettingsSearchKeys.PLAYBACK_BUF_MANAGED)
                    addPlaybackEntry(SettingsSearchKeys.PLAYBACK_BUF_ALLOW_LARGE, PlaybackSection.BUFFER_NETWORK, str(R.string.playback_buffer_allow_large), str(R.string.playback_buffer_allow_large_sub), fallbackTargetKey = SettingsSearchKeys.PLAYBACK_BUF_MANAGED)
                }
                addPlaybackEntry(SettingsSearchKeys.PLAYBACK_CACHE_VOD, PlaybackSection.BUFFER_NETWORK, str(R.string.playback_cache_vod), str(R.string.playback_cache_vod_sub))
                if (ps.vodCacheEnabled) {
                    addPlaybackEntry(SettingsSearchKeys.PLAYBACK_CACHE_AUTO_SIZE, PlaybackSection.BUFFER_NETWORK, str(R.string.playback_cache_auto_size), str(R.string.playback_cache_auto_size_sub))
                    if (ps.vodCacheSizeMode != VodCacheSizeMode.AUTO) {
                        addPlaybackEntry(SettingsSearchKeys.PLAYBACK_CACHE_VOD_SIZE, PlaybackSection.BUFFER_NETWORK, str(R.string.playback_cache_vod_size), str(R.string.playback_cache_vod_size_sub))
                    }
                }
                addPlaybackEntry(SettingsSearchKeys.PLAYBACK_NET_CUSTOM, PlaybackSection.BUFFER_NETWORK, str(R.string.playback_net_custom), str(R.string.playback_net_custom_sub))
                if (ps.parallelNetworkEnabled) {
                    addPlaybackEntry(SettingsSearchKeys.PLAYBACK_NET_PARALLEL, PlaybackSection.BUFFER_NETWORK, str(R.string.playback_net_parallel), str(R.string.playback_net_parallel_sub))
                    if (ps.useParallelConnections) {
                        addPlaybackEntry(SettingsSearchKeys.PLAYBACK_NET_CONNECTIONS, PlaybackSection.BUFFER_NETWORK, str(R.string.playback_net_connection_count), str(R.string.playback_net_connection_count_sub))
                        addPlaybackEntry(SettingsSearchKeys.PLAYBACK_NET_CHUNK_SIZE, PlaybackSection.BUFFER_NETWORK, str(R.string.playback_net_chunk_size), str(R.string.playback_net_chunk_size_sub))
                    }
                }
            }

            // P2P section
            addPlaybackEntry(SettingsSearchKeys.PLAYBACK_P2P_ENABLE, PlaybackSection.P2P, str(R.string.p2p_consent_enable))
            addPlaybackEntry(SettingsSearchKeys.PLAYBACK_P2P_HIDE_STATS, PlaybackSection.P2P, str(R.string.settings_p2p_hide_stats_title), str(R.string.settings_p2p_hide_stats_subtitle))
            addPlaybackEntry(SettingsSearchKeys.PLAYBACK_P2P_PROFILE, PlaybackSection.P2P, str(R.string.settings_p2p_profile_title))
            addPlaybackEntry(SettingsSearchKeys.PLAYBACK_P2P_CACHE_SIZE, PlaybackSection.P2P, str(R.string.settings_p2p_cache_size_title), str(R.string.settings_p2p_cache_size_description))
            addPlaybackEntry(SettingsSearchKeys.PLAYBACK_P2P_CLEAR_CACHE, PlaybackSection.P2P, str(R.string.settings_p2p_clear_cache_title))
        }
    }

    // ── Integrations ─────────────────────────────────────────────────────
    if (SettingsCategory.INTEGRATION in visibleCategories) {
        val categoryLabel = str(R.string.settings_integration)

        // Debrid
        val debridTitle = str(R.string.debrid_title)
        val firstProviderKey = SettingsSearchKeys.debridProvider(visibility.debridFirstVisibleProviderId)
        fun addDebridEntry(
            key: String,
            title: String,
            visibleSubtitle: String = "",
            fallbackTargetKey: String? = null,
            lazyItemKey: String? = null
        ) {
            addEntry(
                key = key,
                title = title,
                visibleSubtitle = visibleSubtitle,
                categoryLabel = categoryLabel,
                sectionLabel = debridTitle,
                icon = Icons.Default.CloudDownload,
                target = SettingsSearchTarget.CategoryItem(
                    category = SettingsCategory.INTEGRATION,
                    targetKey = key,
                    fallbackTargetKey = fallbackTargetKey,
                    integrationSection = IntegrationSettingsSection.Debrid,
                    lazyItemKey = lazyItemKey
                )
            )
        }

        addEntry(
            key = SettingsSearchKeys.INTEGRATION_HUB_DEBRID,
            title = debridTitle,
            visibleSubtitle = str(R.string.settings_debrid_subtitle),
            categoryLabel = categoryLabel,
            icon = Icons.Default.CloudDownload,
            target = SettingsSearchTarget.CategoryItem(
                category = SettingsCategory.INTEGRATION,
                integrationSection = IntegrationSettingsSection.Debrid
            )
        )
        addDebridEntry(SettingsSearchKeys.DEBRID_CLOUD_LIBRARY, str(R.string.debrid_cloud_library), str(R.string.debrid_cloud_library_description), fallbackTargetKey = firstProviderKey, lazyItemKey = "debrid_cloud_library")
        addDebridEntry(SettingsSearchKeys.DEBRID_ENABLED, str(R.string.debrid_enable_title), str(R.string.debrid_enable_subtitle), fallbackTargetKey = firstProviderKey, lazyItemKey = "debrid_enabled")
        if (visibility.debridCanResolvePlayableLinks && visibility.debridHasMultipleResolvers) {
            addDebridEntry(SettingsSearchKeys.DEBRID_RESOLVE_WITH, str(R.string.debrid_resolve_with), str(R.string.debrid_resolve_with_description), lazyItemKey = "debrid_resolve_with")
        }
        DebridProviders.visible().forEach { provider ->
            addDebridEntry(SettingsSearchKeys.debridProvider(provider.id), provider.displayName, lazyItemKey = "debrid_${provider.id}_api_key")
        }
        if (visibility.debridCanResolvePlayableLinks) {
            addDebridEntry(SettingsSearchKeys.DEBRID_PREPARE_LINKS, str(R.string.debrid_prepare_instant_playback), str(R.string.debrid_prepare_instant_playback_description), lazyItemKey = "debrid_prepare_links")
            if (visibility.debridInstantPlaybackLimit > 0) {
                addDebridEntry(SettingsSearchKeys.DEBRID_PREPARE_COUNT, str(R.string.debrid_prepare_stream_count), lazyItemKey = "debrid_prepare_count")
            }
        }
        addDebridEntry(SettingsSearchKeys.DEBRID_FORMATTER, str(R.string.debrid_formatter_title), str(R.string.debrid_formatter_subtitle), lazyItemKey = "debrid_formatter")
        addDebridEntry(SettingsSearchKeys.DEBRID_FORMAT_SERVERS, str(R.string.debrid_format_server_results), str(R.string.debrid_format_server_results_description), lazyItemKey = "debrid_format_server_results")
        addDebridEntry(SettingsSearchKeys.DEBRID_FORMATTER_RESET, str(R.string.debrid_formatter_reset_title), str(R.string.debrid_formatter_reset_subtitle), lazyItemKey = "debrid_formatter_reset")
        if (visibility.debridCanResolvePlayableLinks) {
            addDebridEntry(SettingsSearchKeys.DEBRID_MAX_RESULTS, str(R.string.debrid_stream_max_results_title), str(R.string.debrid_stream_max_results_subtitle), lazyItemKey = "debrid_max_results")
            addDebridEntry(SettingsSearchKeys.DEBRID_SORT_MODE, str(R.string.debrid_stream_sort_title), str(R.string.debrid_stream_sort_subtitle), lazyItemKey = "debrid_sort_mode")
            addDebridEntry(SettingsSearchKeys.DEBRID_PER_RES_LIMIT, str(R.string.debrid_stream_per_resolution_limit_title), str(R.string.debrid_stream_per_resolution_limit_subtitle), lazyItemKey = "debrid_per_resolution_limit")
            addDebridEntry(SettingsSearchKeys.DEBRID_PER_QUALITY_LIMIT, str(R.string.debrid_stream_per_quality_limit_title), str(R.string.debrid_stream_per_quality_limit_subtitle), lazyItemKey = "debrid_per_quality_limit")
            addDebridEntry(SettingsSearchKeys.DEBRID_SIZE_RANGE, str(R.string.debrid_stream_size_range_title), str(R.string.debrid_stream_size_range_subtitle), lazyItemKey = "debrid_size_range")
            debridRuleCatalogSpecs().forEach { rule ->
                addDebridEntry(SettingsSearchKeys.debridRule(rule.pickerName), str(rule.titleRes), str(rule.subtitleRes), lazyItemKey = "debrid_rule_${rule.pickerName}")
            }
        }

        // Usenet
        val usenetTitle = str(R.string.usenet_title)
        fun addUsenetEntry(
            key: String,
            title: String,
            visibleSubtitle: String = "",
            usenetSection: UsenetSettingsSection? = null,
            lazyItemKey: String = "usenet_sources"
        ) {
            addEntry(
                key = key,
                title = title,
                visibleSubtitle = visibleSubtitle,
                categoryLabel = categoryLabel,
                sectionLabel = usenetTitle,
                icon = Icons.Default.Dns,
                target = SettingsSearchTarget.CategoryItem(
                    category = SettingsCategory.INTEGRATION,
                    targetKey = key,
                    integrationSection = IntegrationSettingsSection.Usenet,
                    usenetSection = usenetSection,
                    lazyItemKey = lazyItemKey
                )
            )
        }

        addEntry(
            key = SettingsSearchKeys.INTEGRATION_HUB_USENET,
            title = usenetTitle,
            visibleSubtitle = str(R.string.settings_usenet_subtitle),
            categoryLabel = categoryLabel,
            icon = Icons.Default.Dns,
            target = SettingsSearchTarget.CategoryItem(
                category = SettingsCategory.INTEGRATION,
                integrationSection = IntegrationSettingsSection.Usenet
            )
        )
        addUsenetEntry(SettingsSearchKeys.USENET_BUILTIN_ENABLED, str(R.string.usenet_builtin_enabled), str(R.string.usenet_builtin_description))
        addUsenetEntry(SettingsSearchKeys.USENET_PHONE_SETUP, str(R.string.usenet_phone_setup), str(R.string.usenet_phone_setup_description))
        addUsenetEntry(SettingsSearchKeys.USENET_ADD_PROVIDER, str(R.string.usenet_add_provider), str(R.string.usenet_provider_priority_hint), usenetSection = UsenetSettingsSection.PROVIDERS)
        addUsenetEntry(SettingsSearchKeys.USENET_ADD_INDEXER, str(R.string.usenet_add_indexer), str(R.string.usenet_indexer_hint), usenetSection = UsenetSettingsSection.INDEXERS)
        addUsenetEntry(SettingsSearchKeys.USENET_INDEXER_FALLBACK, str(R.string.usenet_indexer_fallback), str(R.string.usenet_indexer_fallback_description), usenetSection = UsenetSettingsSection.INDEXERS)
        addUsenetEntry(SettingsSearchKeys.USENET_HIDE_DUPLICATES, str(R.string.usenet_hide_duplicates), str(R.string.usenet_hide_duplicates_description), usenetSection = UsenetSettingsSection.INDEXERS)
        addUsenetEntry(SettingsSearchKeys.USENET_CUSTOM_ADDON_NAME, str(R.string.usenet_custom_addon_name), str(R.string.usenet_custom_addon_name_hint), usenetSection = UsenetSettingsSection.SEARCH)
        addUsenetEntry(SettingsSearchKeys.USENET_ADDON_NAME_FORMAT, str(R.string.usenet_addon_name_format), usenetSection = UsenetSettingsSection.SEARCH)
        addUsenetEntry(SettingsSearchKeys.USENET_FILTERS, str(R.string.usenet_filters), str(R.string.usenet_filters_hint), usenetSection = UsenetSettingsSection.SEARCH)
        addUsenetEntry(SettingsSearchKeys.USENET_SORT_PRIORITY, str(R.string.usenet_sort_priority), str(R.string.usenet_sort_priority_hint), usenetSection = UsenetSettingsSection.SEARCH)
        addUsenetEntry(SettingsSearchKeys.USENET_RANKING_PHONE, str(R.string.usenet_ranking_phone), str(R.string.usenet_ranking_phone_desc), usenetSection = UsenetSettingsSection.SEARCH)
        addUsenetEntry(SettingsSearchKeys.USENET_RESULT_LIMIT, str(R.string.usenet_result_limit), str(R.string.usenet_result_limit_description), usenetSection = UsenetSettingsSection.SEARCH)
        addUsenetEntry(SettingsSearchKeys.USENET_INDEXER_LIMIT, str(R.string.usenet_indexer_results), str(R.string.usenet_indexer_results_description), usenetSection = UsenetSettingsSection.SEARCH)
        addUsenetEntry(SettingsSearchKeys.USENET_PROGRESSIVE_RESULTS, str(R.string.usenet_progressive_results), str(R.string.usenet_progressive_results_description), usenetSection = UsenetSettingsSection.SEARCH)
        addUsenetEntry(SettingsSearchKeys.USENET_AVAILABLE_FIRST, str(R.string.usenet_available_first), str(R.string.usenet_available_first_description), usenetSection = UsenetSettingsSection.SEARCH)
        addUsenetEntry(SettingsSearchKeys.USENET_STREAM_FORMATTER, str(R.string.usenet_stream_formatter), str(R.string.usenet_stream_formatter_description), usenetSection = UsenetSettingsSection.SEARCH)
        addUsenetEntry(SettingsSearchKeys.USENET_SHOW_RELEASE_NAMES, str(R.string.usenet_show_release_names), str(R.string.usenet_show_release_names_description), usenetSection = UsenetSettingsSection.SEARCH)
        // Usenet Playback section
        addUsenetEntry(SettingsSearchKeys.USENET_SELF_HOSTED, str(R.string.usenet_self_hosted), str(R.string.usenet_self_hosted_description), usenetSection = UsenetSettingsSection.PLAYBACK, lazyItemKey = "usenet_settings")
        addUsenetEntry(SettingsSearchKeys.USENET_SEARCH_UA, str(R.string.usenet_search_user_agent), str(R.string.usenet_search_user_agent_description), usenetSection = UsenetSettingsSection.PLAYBACK, lazyItemKey = "usenet_settings")
        addUsenetEntry(SettingsSearchKeys.USENET_DOWNLOAD_UA, str(R.string.usenet_download_user_agent), str(R.string.usenet_download_user_agent_description), usenetSection = UsenetSettingsSection.PLAYBACK, lazyItemKey = "usenet_settings")
        addUsenetEntry(SettingsSearchKeys.USENET_FALLBACK, str(R.string.usenet_fallback), str(R.string.usenet_fallback_description), usenetSection = UsenetSettingsSection.PLAYBACK, lazyItemKey = "usenet_settings")
        addUsenetEntry(SettingsSearchKeys.USENET_FALLBACK_ATTEMPTS, str(R.string.usenet_fallback_max_attempts), str(R.string.usenet_fallback_max_attempts_description), usenetSection = UsenetSettingsSection.PLAYBACK, lazyItemKey = "usenet_settings")
        addUsenetEntry(SettingsSearchKeys.USENET_HOLE_FILLING, str(R.string.usenet_hole_filling), str(R.string.usenet_hole_filling_description), usenetSection = UsenetSettingsSection.PLAYBACK, lazyItemKey = "usenet_settings")
        if (visibility.usenetHoleFilling) {
            addUsenetEntry(SettingsSearchKeys.USENET_MAX_MISSING, str(R.string.usenet_max_missing_articles), str(R.string.usenet_max_missing_articles_description), usenetSection = UsenetSettingsSection.PLAYBACK, lazyItemKey = "usenet_settings")
            addUsenetEntry(SettingsSearchKeys.USENET_MAX_CONSECUTIVE, str(R.string.usenet_max_consecutive_missing), str(R.string.usenet_max_consecutive_missing_description), usenetSection = UsenetSettingsSection.PLAYBACK, lazyItemKey = "usenet_settings")
        }
        addUsenetEntry(SettingsSearchKeys.USENET_PREFETCH, str(R.string.usenet_prefetch_results), str(R.string.usenet_prefetch_results_description), usenetSection = UsenetSettingsSection.PLAYBACK, lazyItemKey = "usenet_settings")
        addUsenetEntry(SettingsSearchKeys.USENET_CACHE_NZB, str(R.string.usenet_cache_nzb), str(R.string.usenet_cache_nzb_description), usenetSection = UsenetSettingsSection.PLAYBACK, lazyItemKey = "usenet_settings")
        addUsenetEntry(SettingsSearchKeys.USENET_FAST_MKV, str(R.string.usenet_fast_mkv), str(R.string.usenet_fast_mkv_description), usenetSection = UsenetSettingsSection.PLAYBACK, lazyItemKey = "usenet_settings")
        addUsenetEntry(SettingsSearchKeys.USENET_FAST_NZB, str(R.string.usenet_fast_nzb), str(R.string.usenet_fast_nzb_description), usenetSection = UsenetSettingsSection.PLAYBACK, lazyItemKey = "usenet_settings")
        addUsenetEntry(SettingsSearchKeys.USENET_PREWARM, str(R.string.usenet_prewarm), str(R.string.usenet_prewarm_description), usenetSection = UsenetSettingsSection.PLAYBACK, lazyItemKey = "usenet_settings")
        addUsenetEntry(SettingsSearchKeys.USENET_PROFILE, str(R.string.usenet_profile), str(R.string.usenet_profile_description), usenetSection = UsenetSettingsSection.PLAYBACK, lazyItemKey = "usenet_settings")
        addUsenetEntry(SettingsSearchKeys.USENET_READ_AHEAD, str(R.string.usenet_read_ahead), str(R.string.usenet_read_ahead_description), usenetSection = UsenetSettingsSection.PLAYBACK, lazyItemKey = "usenet_settings")
        addUsenetEntry(SettingsSearchKeys.USENET_CONNECTIONS, str(R.string.usenet_connections), str(R.string.usenet_connections_description), usenetSection = UsenetSettingsSection.PLAYBACK, lazyItemKey = "usenet_settings")
        addUsenetEntry(SettingsSearchKeys.USENET_DIAGNOSTICS, str(UsenetSettingsSection.DIAGNOSTICS.title), str(UsenetSettingsSection.DIAGNOSTICS.description), usenetSection = UsenetSettingsSection.DIAGNOSTICS, lazyItemKey = "usenet_diagnostics")

        // TMDB
        val tmdbTitle = "TMDB"
        fun addTmdbEntry(
            key: String,
            titleRes: Int,
            subtitleRes: Int,
            lazyItemKey: String
        ) {
            addEntry(
                key = key,
                title = str(titleRes),
                visibleSubtitle = str(subtitleRes),
                categoryLabel = categoryLabel,
                sectionLabel = tmdbTitle,
                icon = Icons.Default.Link,
                target = SettingsSearchTarget.CategoryItem(
                    category = SettingsCategory.INTEGRATION,
                    targetKey = key,
                    fallbackTargetKey = if (key == SettingsSearchKeys.TMDB_ENABLED) null else SettingsSearchKeys.TMDB_ENABLED,
                    integrationSection = IntegrationSettingsSection.Tmdb,
                    lazyItemKey = lazyItemKey
                )
            )
        }

        addEntry(
            key = SettingsSearchKeys.INTEGRATION_HUB_TMDB,
            title = tmdbTitle,
            visibleSubtitle = str(R.string.settings_tmdb_subtitle),
            categoryLabel = categoryLabel,
            icon = Icons.Default.Link,
            target = SettingsSearchTarget.CategoryItem(
                category = SettingsCategory.INTEGRATION,
                integrationSection = IntegrationSettingsSection.Tmdb
            )
        )
        addTmdbEntry(SettingsSearchKeys.TMDB_ENABLED, R.string.tmdb_enable_title, R.string.tmdb_enable_subtitle, "tmdb_enabled")
        addTmdbEntry(SettingsSearchKeys.TMDB_MODERN_HOME, R.string.tmdb_modern_home_title, R.string.tmdb_modern_home_subtitle, "tmdb_modern_home_enabled")
        addTmdbEntry(SettingsSearchKeys.TMDB_ENRICH_CW, R.string.tmdb_enrich_continue_watching_title, R.string.tmdb_enrich_continue_watching_subtitle, "tmdb_enrich_continue_watching")
        addTmdbEntry(SettingsSearchKeys.TMDB_LANGUAGE, R.string.tmdb_language_title, R.string.tmdb_language_subtitle, "tmdb_language")
        addTmdbEntry(SettingsSearchKeys.TMDB_ARTWORK, R.string.tmdb_artwork_title, R.string.tmdb_artwork_subtitle, "tmdb_artwork")
        addTmdbEntry(SettingsSearchKeys.TMDB_BASIC_INFO, R.string.tmdb_basic_info_title, R.string.tmdb_basic_info_subtitle, "tmdb_basic_info")
        addTmdbEntry(SettingsSearchKeys.TMDB_DETAILS, R.string.tmdb_details_title, R.string.tmdb_details_subtitle, "tmdb_details")
        addTmdbEntry(SettingsSearchKeys.TMDB_CREDITS, R.string.tmdb_credits_title, R.string.tmdb_credits_subtitle, "tmdb_credits")
        addTmdbEntry(SettingsSearchKeys.TMDB_PRODUCTIONS, R.string.tmdb_productions_title, R.string.tmdb_productions_subtitle, "tmdb_productions")
        addTmdbEntry(SettingsSearchKeys.TMDB_NETWORKS, R.string.tmdb_networks_title, R.string.tmdb_networks_subtitle, "tmdb_networks")
        addTmdbEntry(SettingsSearchKeys.TMDB_EPISODES, R.string.tmdb_episodes_title, R.string.tmdb_episodes_subtitle, "tmdb_episodes")
        addTmdbEntry(SettingsSearchKeys.TMDB_SEASON_POSTERS, R.string.tmdb_season_posters_title, R.string.tmdb_season_posters_subtitle, "tmdb_season_posters")
        if (visibility.inAppTrailerPlaybackEnabled) {
            addTmdbEntry(SettingsSearchKeys.TMDB_TRAILERS, R.string.tmdb_trailers_title, R.string.tmdb_trailers_subtitle, "tmdb_trailers")
        }
        addTmdbEntry(SettingsSearchKeys.TMDB_MORE_LIKE_THIS, R.string.tmdb_more_like_this_title, R.string.tmdb_more_like_this_subtitle, "tmdb_more_like_this")
        addTmdbEntry(SettingsSearchKeys.TMDB_COLLECTIONS, R.string.tmdb_collections_title, R.string.tmdb_collections_subtitle, "tmdb_collections")

        // MDBList
        val mdbTitle = str(R.string.mdblist_title)
        addEntry(
            key = SettingsSearchKeys.INTEGRATION_HUB_MDBLIST,
            title = mdbTitle,
            visibleSubtitle = str(R.string.settings_mdblist_subtitle),
            categoryLabel = categoryLabel,
            icon = Icons.Default.Link,
            target = SettingsSearchTarget.CategoryItem(
                category = SettingsCategory.INTEGRATION,
                integrationSection = IntegrationSettingsSection.MdbList
            )
        )
        addEntry(
            key = SettingsSearchKeys.MDBLIST_ENABLED,
            title = str(R.string.mdblist_enable_title),
            visibleSubtitle = str(R.string.mdblist_enable_subtitle),
            categoryLabel = categoryLabel,
            sectionLabel = mdbTitle,
            icon = Icons.Default.Link,
            target = SettingsSearchTarget.CategoryItem(
                category = SettingsCategory.INTEGRATION,
                targetKey = SettingsSearchKeys.MDBLIST_ENABLED,
                integrationSection = IntegrationSettingsSection.MdbList
            )
        )
        addEntry(
            key = SettingsSearchKeys.MDBLIST_API_KEY,
            title = str(R.string.mdblist_api_key_title),
            visibleSubtitle = str(R.string.mdblist_ratings_credentials_subtitle),
            categoryLabel = categoryLabel,
            sectionLabel = mdbTitle,
            icon = Icons.Default.Link,
            target = SettingsSearchTarget.CategoryItem(
                category = SettingsCategory.INTEGRATION,
                targetKey = SettingsSearchKeys.MDBLIST_API_KEY,
                fallbackTargetKey = SettingsSearchKeys.MDBLIST_ENABLED,
                integrationSection = IntegrationSettingsSection.MdbList
            )
        )
        addEntry(
            key = SettingsSearchKeys.MDBLIST_HERO_RATINGS,
            title = str(R.string.mdblist_show_on_hero_title),
            visibleSubtitle = str(R.string.mdblist_show_on_hero_subtitle),
            categoryLabel = categoryLabel,
            sectionLabel = mdbTitle,
            icon = Icons.Default.Link,
            target = SettingsSearchTarget.CategoryItem(
                category = SettingsCategory.INTEGRATION,
                targetKey = SettingsSearchKeys.MDBLIST_HERO_RATINGS,
                fallbackTargetKey = SettingsSearchKeys.MDBLIST_ENABLED,
                integrationSection = IntegrationSettingsSection.MdbList
            )
        )
        visibility.mdbListRatingOrder.forEach { provider ->
            addEntry(
                key = SettingsSearchKeys.mdbListProvider(provider),
                title = mdbListProviderDisplayName(provider),
                categoryLabel = categoryLabel,
                sectionLabel = mdbTitle,
                icon = Icons.Default.Link,
                target = SettingsSearchTarget.CategoryItem(
                    category = SettingsCategory.INTEGRATION,
                    targetKey = SettingsSearchKeys.mdbListProvider(provider),
                    fallbackTargetKey = SettingsSearchKeys.MDBLIST_ENABLED,
                    integrationSection = IntegrationSettingsSection.MdbList
                )
            )
        }

        // Anime-Skip
        val animeSkipTitle = "Anime-Skip"
        addEntry(
            key = SettingsSearchKeys.INTEGRATION_HUB_ANIMESKIP,
            title = animeSkipTitle,
            visibleSubtitle = str(R.string.settings_animeskip_subtitle),
            categoryLabel = categoryLabel,
            icon = Icons.Default.FastForward,
            target = SettingsSearchTarget.CategoryItem(
                category = SettingsCategory.INTEGRATION,
                integrationSection = IntegrationSettingsSection.AnimeSkip
            )
        )
        addEntry(
            key = SettingsSearchKeys.ANIMESKIP_ENABLED,
            title = str(R.string.animeskip_enable_title),
            visibleSubtitle = str(R.string.animeskip_enable_subtitle),
            categoryLabel = categoryLabel,
            sectionLabel = animeSkipTitle,
            icon = Icons.Default.FastForward,
            target = SettingsSearchTarget.CategoryItem(
                category = SettingsCategory.INTEGRATION,
                targetKey = SettingsSearchKeys.ANIMESKIP_ENABLED,
                integrationSection = IntegrationSettingsSection.AnimeSkip
            )
        )
        addEntry(
            key = SettingsSearchKeys.ANIMESKIP_CLIENT_ID,
            title = str(R.string.animeskip_client_id_title),
            visibleSubtitle = str(R.string.animeskip_client_id_subtitle),
            categoryLabel = categoryLabel,
            sectionLabel = animeSkipTitle,
            icon = Icons.Default.FastForward,
            target = SettingsSearchTarget.CategoryItem(
                category = SettingsCategory.INTEGRATION,
                targetKey = SettingsSearchKeys.ANIMESKIP_CLIENT_ID,
                fallbackTargetKey = SettingsSearchKeys.ANIMESKIP_ENABLED,
                integrationSection = IntegrationSettingsSection.AnimeSkip
            )
        )
    }

    // ── Tracking ─────────────────────────────────────────────────────────
    if (SettingsCategory.TRACKING in visibleCategories) {
        val categoryLabel = str(R.string.settings_tracking_title)
        val accountsSection = str(R.string.tracking_accounts_title)
        val sourcesSection = str(R.string.tracking_sources_title)

        fun addTrackingEntry(
            key: String,
            title: String,
            visibleSubtitle: String = "",
            sectionLabel: String,
            lazyItemKey: String,
            fallbackTargetKey: String? = null
        ) {
            addEntry(
                key = key,
                title = title,
                visibleSubtitle = visibleSubtitle,
                categoryLabel = categoryLabel,
                sectionLabel = sectionLabel,
                icon = Icons.Default.Sync,
                target = SettingsSearchTarget.CategoryItem(
                    category = SettingsCategory.TRACKING,
                    targetKey = key,
                    fallbackTargetKey = fallbackTargetKey,
                    lazyItemKey = lazyItemKey
                )
            )
        }

        addTrackingEntry(SettingsSearchKeys.TRACKING_TRAKT, str(R.string.trakt_name), sectionLabel = accountsSection, lazyItemKey = "tracking_accounts")
        addTrackingEntry(SettingsSearchKeys.TRACKING_SIMKL, str(R.string.simkl_name), sectionLabel = accountsSection, lazyItemKey = "tracking_accounts")
        addTrackingEntry(SettingsSearchKeys.TRACKING_MDBLIST, str(R.string.mdblist_name), sectionLabel = accountsSection, lazyItemKey = "tracking_accounts")
        addTrackingEntry(SettingsSearchKeys.TRACKING_LIBRARY_SOURCE, str(R.string.trakt_library_source_title), str(R.string.trakt_library_source_subtitle), sourcesSection, "tracking_sources")
        addTrackingEntry(SettingsSearchKeys.TRACKING_WATCH_PROGRESS, str(R.string.trakt_watch_progress_title), str(R.string.trakt_watch_progress_subtitle), sourcesSection, "tracking_sources")
        if (visibility.traktConnected || visibility.simklConnected) {
            addTrackingEntry(SettingsSearchKeys.TRACKING_MORE_LIKE_THIS, str(R.string.trakt_more_like_this_source_title), str(R.string.trakt_more_like_this_source_subtitle), sourcesSection, "tracking_sources")
        }
        if (visibility.hasAvailableRatingSources) {
            addTrackingEntry(SettingsSearchKeys.TRACKING_RATINGS, str(R.string.tracking_ratings_title), str(R.string.tracking_ratings_subtitle), sourcesSection, "tracking_sources")
        }
        if (visibility.traktConnected) {
            val traktSection = str(R.string.tracking_trakt_features_title)
            addTrackingEntry(SettingsSearchKeys.TRACKING_CW_WINDOW, str(R.string.trakt_continue_watching_window), str(R.string.trakt_continue_watching_subtitle), traktSection, "tracking_trakt_features", fallbackTargetKey = if (visibility.traktWatchProgressActive) null else SettingsSearchKeys.TRACKING_WATCH_PROGRESS)
            addTrackingEntry(SettingsSearchKeys.TRACKING_COMMENTS, str(R.string.trakt_comments_title), str(R.string.trakt_comments_subtitle), traktSection, "tracking_trakt_features")
        }
        if (visibility.simklConnected) {
            val simklSection = str(R.string.tracking_simkl_features_title)
            addTrackingEntry(SettingsSearchKeys.TRACKING_SIMKL_ANIME_ID, str(R.string.tracking_simkl_anime_id_title), str(R.string.tracking_simkl_anime_id_subtitle), simklSection, "tracking_simkl_features")
            addTrackingEntry(SettingsSearchKeys.TRACKING_WATCHED_THRESHOLD, str(R.string.settings_tracking_completion_title), str(R.string.settings_tracking_completion_subtitle), simklSection, "tracking_simkl_features")
            addTrackingEntry(SettingsSearchKeys.TRACKING_REWATCH_MODE, str(R.string.settings_tracking_rewatch_title), str(R.string.settings_tracking_rewatch_subtitle), simklSection, "tracking_simkl_features")
        }
        if (visibility.mdbListConnected) {
            addTrackingEntry(SettingsSearchKeys.TRACKING_MDBLIST_LIBRARY_LISTS, str(R.string.mdblist_library_lists), str(R.string.mdblist_library_lists_description), str(R.string.tracking_mdblist_features_title), "tracking_mdblist_features")
            addTrackingEntry(SettingsSearchKeys.TRACKING_MDBLIST_WATCHED_THRESHOLD, str(R.string.settings_tracking_completion_title), str(R.string.settings_tracking_completion_subtitle), str(R.string.tracking_mdblist_features_title), "tracking_mdblist_features")
        }
    }

    // ── Advanced ─────────────────────────────────────────────────────────
    if (SettingsCategory.ADVANCED in visibleCategories) {
        val categoryLabel = str(R.string.settings_advanced)
        fun addAdvancedEntry(
            key: String,
            title: String,
            visibleSubtitle: String = "",
            sectionLabel: String = "",
            lazyItemKey: String? = null,
            fallbackTargetKey: String? = null
        ) {
            addEntry(
                key = key,
                title = title,
                visibleSubtitle = visibleSubtitle,
                categoryLabel = categoryLabel,
                sectionLabel = sectionLabel,
                icon = Icons.Default.Build,
                target = SettingsSearchTarget.CategoryItem(
                    category = SettingsCategory.ADVANCED,
                    targetKey = key,
                    fallbackTargetKey = fallbackTargetKey,
                    lazyItemKey = lazyItemKey
                )
            )
        }

        if (visibility.isEssentialMode) {
            addAdvancedEntry(SettingsSearchKeys.ADVANCED_SWITCH_TO_ADVANCED, str(R.string.experience_mode_switch_to_advanced), str(R.string.experience_mode_switch_to_advanced_subtitle))
        } else {
            val expSection = str(R.string.experience_mode_group_title)
            val perfSection = str(R.string.advanced_section_performance)
            val startupSection = str(R.string.advanced_section_startup)
            val diagSection = str(R.string.advanced_section_diagnostics)
            val netSection = str(R.string.advanced_section_network_tests)
            val cacheSection = str(R.string.advanced_section_cache)

            addAdvancedEntry(SettingsSearchKeys.ADVANCED_SWITCH_TO_ESSENTIAL, str(R.string.experience_mode_switch_to_essential), str(R.string.experience_mode_switch_to_essential_subtitle), sectionLabel = expSection, lazyItemKey = "experience_mode_settings")
            addAdvancedEntry(SettingsSearchKeys.ADVANCED_FAST_HORIZONTAL, str(R.string.advanced_fast_horizontal_navigation), str(R.string.advanced_fast_horizontal_navigation_subtitle), sectionLabel = perfSection, lazyItemKey = "performance_settings")
            addAdvancedEntry(SettingsSearchKeys.ADVANCED_FOCUS_SCROLL, str(R.string.advanced_nuvio_focus_scroll), str(R.string.advanced_nuvio_focus_scroll_subtitle), sectionLabel = perfSection, lazyItemKey = "performance_settings")
            addAdvancedEntry(SettingsSearchKeys.ADVANCED_RGB565, str(R.string.advanced_rgb565), str(R.string.advanced_rgb565_subtitle), sectionLabel = perfSection, lazyItemKey = "performance_settings")
            addAdvancedEntry(SettingsSearchKeys.ADVANCED_HARDWARE_BITMAPS, str(R.string.advanced_hardware_bitmaps), str(R.string.advanced_hardware_bitmaps_subtitle), sectionLabel = perfSection, lazyItemKey = "performance_settings")
            addAdvancedEntry(SettingsSearchKeys.ADVANCED_STARTUP_SPLASH, str(R.string.appearance_startup_splash), str(R.string.appearance_startup_splash_subtitle), sectionLabel = startupSection, lazyItemKey = "startup_settings")
            addAdvancedEntry(SettingsSearchKeys.ADVANCED_REMEMBER_LAST_PROFILE, str(R.string.advanced_remember_last_profile), str(R.string.advanced_remember_last_profile_subtitle), sectionLabel = startupSection, lazyItemKey = "startup_settings")
            addAdvancedEntry(SettingsSearchKeys.ADVANCED_CONFIRM_EXIT, str(R.string.advanced_confirm_exit), str(R.string.advanced_confirm_exit_subtitle), sectionLabel = startupSection, lazyItemKey = "startup_settings")
            addAdvancedEntry(SettingsSearchKeys.ADVANCED_SENTRY_REPORTS, str(R.string.advanced_sentry_reports), str(R.string.advanced_sentry_reports_subtitle), sectionLabel = diagSection, lazyItemKey = "playback_issue_reports")
            addAdvancedEntry(SettingsSearchKeys.ADVANCED_PLAYBACK_ISSUE_REPORTS, str(R.string.advanced_playback_issue_reports), str(R.string.advanced_playback_issue_reports_subtitle), sectionLabel = diagSection, lazyItemKey = "playback_issue_reports")
            addAdvancedEntry(SettingsSearchKeys.ADVANCED_PLAYER_STATS_HUD, str(R.string.advanced_player_stats_hud), str(R.string.advanced_player_stats_hud_subtitle), sectionLabel = diagSection, lazyItemKey = "playback_issue_reports")
            addAdvancedEntry(SettingsSearchKeys.ADVANCED_SPEED_TEST, str(R.string.network_speed_test_run), str(R.string.network_speed_test_subtitle), sectionLabel = netSection, lazyItemKey = "network_tests")
            addAdvancedEntry(SettingsSearchKeys.ADVANCED_STREAM_SPEED_TEST, str(R.string.stream_test_card_title), sectionLabel = netSection, lazyItemKey = "network_tests")
            addAdvancedEntry(SettingsSearchKeys.ADVANCED_CLEAR_CW_CACHE, str(R.string.advanced_clear_cw_cache), str(R.string.advanced_clear_cw_cache_subtitle), sectionLabel = cacheSection, lazyItemKey = "clear_cw_cache")
            if (visibility.playerSettings.usesExoPlayerEngine) {
                addAdvancedEntry(SettingsSearchKeys.ADVANCED_DV7_CONVERSION_MODE, str(R.string.dv7_libdovi_mode_row_title), str(R.string.dv7_libdovi_mode_caption), sectionLabel = str(R.string.advanced_section_dv_diagnostics), lazyItemKey = "dv_conversion_mode")
            }
        }
    }

    // ── About ────────────────────────────────────────────────────────────
    if (SettingsCategory.ABOUT in visibleCategories) {
        val categoryLabel = str(R.string.about_title)
        if (visibility.inAppUpdatesEnabled) {
            addCategoryItem(SettingsCategory.ABOUT, categoryLabel, Icons.Default.Info, SettingsSearchKeys.ABOUT_UPDATE_CHANNEL, str(R.string.about_update_channel_title), str(R.string.about_update_channel_subtitle))
            addCategoryItem(SettingsCategory.ABOUT, categoryLabel, Icons.Default.Info, SettingsSearchKeys.ABOUT_UPDATE_BANNER, str(R.string.about_update_banner_title), str(R.string.about_update_banner_subtitle))
            if (visibility.optimizeDuringInstallSupported) {
                addCategoryItem(SettingsCategory.ABOUT, categoryLabel, Icons.Default.Info, SettingsSearchKeys.ABOUT_UPDATE_OPTIMIZE, str(R.string.about_update_optimize_install_title), str(R.string.about_update_optimize_install_subtitle))
            }
            if (visibility.autoInstallSupported) {
                addCategoryItem(SettingsCategory.ABOUT, categoryLabel, Icons.Default.Info, SettingsSearchKeys.ABOUT_UPDATE_AUTO_INSTALL, str(R.string.about_update_auto_install_title), str(R.string.about_update_auto_install_subtitle))
                if (visibility.autoInstallEnabled) {
                    addCategoryItem(SettingsCategory.ABOUT, categoryLabel, Icons.Default.Info, SettingsSearchKeys.ABOUT_UPDATE_AUTO_INSTALL_NOTICE, str(R.string.about_update_auto_install_notice_title), str(R.string.about_update_auto_install_notice_subtitle))
                }
            }
            addCategoryItem(SettingsCategory.ABOUT, categoryLabel, Icons.Default.Info, SettingsSearchKeys.ABOUT_CHECK_UPDATES, str(R.string.about_check_updates), str(R.string.about_check_updates_subtitle))
        }
        addCategoryItem(SettingsCategory.ABOUT, categoryLabel, Icons.Default.Info, SettingsSearchKeys.ABOUT_PRIVACY_POLICY, str(R.string.about_privacy_policy), str(R.string.about_privacy_policy_subtitle))
        if (visibility.supportNuvioEnabled) {
            addEntry(
                key = SettingsSearchKeys.ABOUT_SUPPORT_NUVIO,
                title = str(R.string.support_nuvio_name),
                visibleSubtitle = str(R.string.about_supporters_contributors_subtitle),
                categoryLabel = categoryLabel,
                icon = Icons.Default.Info,
                target = SettingsSearchTarget.SupportersContributors
            )
        }
        addEntry(
            key = SettingsSearchKeys.ABOUT_LICENSES,
            title = str(R.string.about_licenses_attributions),
            visibleSubtitle = str(R.string.about_licenses_attributions_subtitle),
            categoryLabel = categoryLabel,
            icon = Icons.Default.Info,
            target = SettingsSearchTarget.LicensesAttributions
        )
    }

    // ── Debug ────────────────────────────────────────────────────────────
    if (SettingsCategory.DEBUG in visibleCategories) {
        val categoryLabel = str(R.string.settings_debug)
        fun addDebugEntry(
            key: String,
            titleRes: Int,
            subtitleRes: Int,
            lazyItemKey: String
        ) {
            addEntry(
                key = key,
                title = str(titleRes),
                visibleSubtitle = str(subtitleRes),
                categoryLabel = categoryLabel,
                icon = Icons.Default.BugReport,
                target = SettingsSearchTarget.CategoryItem(
                    category = SettingsCategory.DEBUG,
                    targetKey = key,
                    lazyItemKey = lazyItemKey
                )
            )
        }

        addDebugEntry(SettingsSearchKeys.DEBUG_PLAYBACK_ERROR, R.string.debug_playback_error_title, R.string.debug_playback_error_subtitle, "debug_playback_error")
        addDebugEntry(SettingsSearchKeys.DEBUG_ACCOUNT_TAB, R.string.debug_account_tab_title, R.string.debug_account_tab_subtitle, "debug_toggle_account_tab")
        addDebugEntry(SettingsSearchKeys.DEBUG_SYNC_CODE, R.string.debug_sync_code_title, R.string.debug_sync_code_subtitle, "debug_toggle_sync_code")
        addDebugEntry(SettingsSearchKeys.DEBUG_COMPOSE_HIGHLIGHTER, R.string.advanced_compose_highlighter, R.string.advanced_compose_highlighter_subtitle, "debug_toggle_compose_highlighter")
        addDebugEntry(SettingsSearchKeys.DEBUG_BUFFER_LOGS, R.string.debug_buffer_logs_title, R.string.debug_buffer_logs_subtitle, "debug_toggle_buffer_logs")
    }

    return entries
}

private data class DebridRuleCatalogSpec(
    val pickerName: String,
    val titleRes: Int,
    val subtitleRes: Int
)

private fun debridRuleCatalogSpecs(): List<DebridRuleCatalogSpec> = listOf(
    DebridRuleCatalogSpec("PREFERRED_RESOLUTIONS", R.string.debrid_picker_preferred_resolutions_title, R.string.debrid_picker_preferred_resolutions_subtitle),
    DebridRuleCatalogSpec("REQUIRED_RESOLUTIONS", R.string.debrid_picker_required_resolutions_title, R.string.debrid_picker_required_resolutions_subtitle),
    DebridRuleCatalogSpec("EXCLUDED_RESOLUTIONS", R.string.debrid_picker_excluded_resolutions_title, R.string.debrid_picker_excluded_resolutions_subtitle),
    DebridRuleCatalogSpec("PREFERRED_QUALITIES", R.string.debrid_picker_preferred_qualities_title, R.string.debrid_picker_preferred_qualities_subtitle),
    DebridRuleCatalogSpec("REQUIRED_QUALITIES", R.string.debrid_picker_required_qualities_title, R.string.debrid_picker_required_qualities_subtitle),
    DebridRuleCatalogSpec("EXCLUDED_QUALITIES", R.string.debrid_picker_excluded_qualities_title, R.string.debrid_picker_excluded_qualities_subtitle),
    DebridRuleCatalogSpec("PREFERRED_VISUAL_TAGS", R.string.debrid_picker_preferred_visual_tags_title, R.string.debrid_picker_preferred_visual_tags_subtitle),
    DebridRuleCatalogSpec("REQUIRED_VISUAL_TAGS", R.string.debrid_picker_required_visual_tags_title, R.string.debrid_picker_required_visual_tags_subtitle),
    DebridRuleCatalogSpec("EXCLUDED_VISUAL_TAGS", R.string.debrid_picker_excluded_visual_tags_title, R.string.debrid_picker_excluded_visual_tags_subtitle),
    DebridRuleCatalogSpec("PREFERRED_AUDIO_TAGS", R.string.debrid_picker_preferred_audio_tags_title, R.string.debrid_picker_preferred_audio_tags_subtitle),
    DebridRuleCatalogSpec("REQUIRED_AUDIO_TAGS", R.string.debrid_picker_required_audio_tags_title, R.string.debrid_picker_required_audio_tags_subtitle),
    DebridRuleCatalogSpec("EXCLUDED_AUDIO_TAGS", R.string.debrid_picker_excluded_audio_tags_title, R.string.debrid_picker_excluded_audio_tags_subtitle),
    DebridRuleCatalogSpec("PREFERRED_AUDIO_CHANNELS", R.string.debrid_picker_preferred_audio_channels_title, R.string.debrid_picker_preferred_audio_channels_subtitle),
    DebridRuleCatalogSpec("REQUIRED_AUDIO_CHANNELS", R.string.debrid_picker_required_audio_channels_title, R.string.debrid_picker_required_audio_channels_subtitle),
    DebridRuleCatalogSpec("EXCLUDED_AUDIO_CHANNELS", R.string.debrid_picker_excluded_audio_channels_title, R.string.debrid_picker_excluded_audio_channels_subtitle),
    DebridRuleCatalogSpec("PREFERRED_ENCODES", R.string.debrid_picker_preferred_encodes_title, R.string.debrid_picker_preferred_encodes_subtitle),
    DebridRuleCatalogSpec("REQUIRED_ENCODES", R.string.debrid_picker_required_encodes_title, R.string.debrid_picker_required_encodes_subtitle),
    DebridRuleCatalogSpec("EXCLUDED_ENCODES", R.string.debrid_picker_excluded_encodes_title, R.string.debrid_picker_excluded_encodes_subtitle),
    DebridRuleCatalogSpec("PREFERRED_LANGUAGES", R.string.debrid_picker_preferred_languages_title, R.string.debrid_picker_preferred_languages_subtitle),
    DebridRuleCatalogSpec("REQUIRED_LANGUAGES", R.string.debrid_picker_required_languages_title, R.string.debrid_picker_required_languages_subtitle),
    DebridRuleCatalogSpec("EXCLUDED_LANGUAGES", R.string.debrid_picker_excluded_languages_title, R.string.debrid_picker_excluded_languages_subtitle),
    DebridRuleCatalogSpec("REQUIRED_RELEASE_GROUPS", R.string.debrid_picker_required_release_groups_title, R.string.debrid_picker_required_release_groups_subtitle),
    DebridRuleCatalogSpec("EXCLUDED_RELEASE_GROUPS", R.string.debrid_picker_excluded_release_groups_title, R.string.debrid_picker_excluded_release_groups_subtitle)
)

private fun mdbListProviderDisplayName(provider: String): String = when (provider) {
    "trakt" -> "Trakt"
    "imdb" -> "IMDb"
    "tmdb" -> "TMDB"
    "tomatoes" -> "Rotten Tomatoes"
    "audience" -> "Audience Score"
    "letterboxd" -> "Letterboxd"
    "metacritic" -> "Metacritic"
    "mal" -> "MyAnimeList"
    else -> provider.replaceFirstChar { it.uppercase() }
}
