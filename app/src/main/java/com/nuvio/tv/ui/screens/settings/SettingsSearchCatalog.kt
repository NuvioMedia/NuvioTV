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
        hiddenDescription: String = "",
        technicalAliases: String = "",
        categoryLabel: String,
        sectionLabel: String = "",
        icon: ImageVector,
        target: SettingsSearchTarget,
        isQuickSuggestion: Boolean = false
    ) {
        entries += SettingsSearchEntry(
            key = key,
            title = title,
            visibleSubtitle = visibleSubtitle,
            hiddenDescription = hiddenDescription,
            technicalAliases = technicalAliases,
            categoryLabel = categoryLabel,
            sectionLabel = sectionLabel,
            icon = icon,
            target = target,
            isQuickSuggestion = isQuickSuggestion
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
                hiddenDescription = str(R.string.settings_search_desc_account_signin),
                technicalAliases = "login qr code supabase cloud sync account sign in",
                categoryLabel = categoryLabel,
                icon = Icons.Default.Person,
                target = SettingsSearchTarget.CategoryItem(
                    category = SettingsCategory.ACCOUNT,
                    targetKey = SettingsSearchKeys.ACCOUNT_SIGN_IN
                )
            )
        } else {
            addEntry(
                key = SettingsSearchKeys.ACCOUNT_SIGN_OUT,
                title = str(R.string.account_sign_out),
                hiddenDescription = str(R.string.settings_search_desc_account_signout),
                technicalAliases = "logout sign out disconnect account",
                categoryLabel = categoryLabel,
                icon = Icons.Default.Person,
                target = SettingsSearchTarget.CategoryItem(
                    category = SettingsCategory.ACCOUNT,
                    targetKey = SettingsSearchKeys.ACCOUNT_SIGN_OUT
                )
            )
        }
    }

    // ── Profiles ─────────────────────────────────────────────────────────
    if (SettingsCategory.PROFILES in visibleCategories) {
        val categoryLabel = str(R.string.settings_profiles)
        addEntry(
            key = SettingsSearchKeys.PROFILES_MANAGE,
            title = str(R.string.profile_manage_button),
            visibleSubtitle = str(R.string.profile_subtitle),
            hiddenDescription = str(R.string.settings_search_desc_manage_profiles),
            technicalAliases = "profiles switch user kids pin lock avatar create edit delete",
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
            hiddenDescription = str(R.string.settings_search_desc_watch_party),
            technicalAliases = "watch party together sync room code friends",
            categoryLabel = categoryLabel,
            icon = Icons.Rounded.Groups,
            target = SettingsSearchTarget.WatchParty
        )
    }

    // ── Appearance ───────────────────────────────────────────────────────
    if (SettingsCategory.APPEARANCE in visibleCategories) {
        val categoryLabel = str(R.string.appearance_title)
        addEntry(
            key = SettingsSearchKeys.APPEARANCE_COLOR_THEME,
            title = str(R.string.appearance_color_theme),
            visibleSubtitle = str(R.string.appearance_color_theme_subtitle),
            hiddenDescription = str(R.string.settings_search_desc_color_theme),
            technicalAliases = "theme colors accent palette custom theme crimson ocean emerald",
            categoryLabel = categoryLabel,
            icon = Icons.Default.Palette,
            target = SettingsSearchTarget.CategoryItem(
                category = SettingsCategory.APPEARANCE,
                targetKey = SettingsSearchKeys.APPEARANCE_COLOR_THEME
            ),
            isQuickSuggestion = true
        )
        addEntry(
            key = SettingsSearchKeys.APPEARANCE_AMOLED,
            title = str(R.string.appearance_amoled_mode),
            visibleSubtitle = str(R.string.appearance_amoled_mode_subtitle),
            hiddenDescription = str(R.string.settings_search_desc_amoled),
            technicalAliases = "oled dark pure black background contrast",
            categoryLabel = categoryLabel,
            sectionLabel = str(R.string.appearance_color_theme),
            icon = Icons.Default.Palette,
            target = SettingsSearchTarget.CategoryItem(
                category = SettingsCategory.APPEARANCE,
                targetKey = SettingsSearchKeys.APPEARANCE_AMOLED
            )
        )
        if (visibility.amoledMode) {
            addEntry(
                key = SettingsSearchKeys.APPEARANCE_AMOLED_SURFACES,
                title = str(R.string.appearance_amoled_surfaces_mode),
                visibleSubtitle = str(R.string.appearance_amoled_surfaces_mode_subtitle),
                hiddenDescription = str(R.string.settings_search_desc_amoled_surfaces),
                technicalAliases = "oled black cards containers panels",
                categoryLabel = categoryLabel,
                sectionLabel = str(R.string.appearance_color_theme),
                icon = Icons.Default.Palette,
                target = SettingsSearchTarget.CategoryItem(
                    category = SettingsCategory.APPEARANCE,
                    targetKey = SettingsSearchKeys.APPEARANCE_AMOLED_SURFACES,
                    fallbackTargetKey = SettingsSearchKeys.APPEARANCE_AMOLED
                )
            )
        }
        addEntry(
            key = SettingsSearchKeys.APPEARANCE_SETTINGS_STYLE,
            title = str(R.string.appearance_settings_style),
            visibleSubtitle = str(R.string.appearance_settings_style_subtitle),
            hiddenDescription = str(R.string.settings_search_desc_settings_style),
            technicalAliases = "classic zen horizon rail top bar menu style ui",
            categoryLabel = categoryLabel,
            icon = Icons.Default.Palette,
            target = SettingsSearchTarget.CategoryItem(
                category = SettingsCategory.APPEARANCE,
                targetKey = SettingsSearchKeys.APPEARANCE_SETTINGS_STYLE
            )
        )
        addEntry(
            key = SettingsSearchKeys.APPEARANCE_APP_ICON,
            title = str(R.string.appearance_app_icon_and_banner),
            visibleSubtitle = str(R.string.appearance_app_icon_and_banner_subtitle),
            hiddenDescription = str(R.string.settings_search_desc_app_icon),
            technicalAliases = "launcher icon banner logo shortcut",
            categoryLabel = categoryLabel,
            sectionLabel = str(R.string.appearance_launcher_artwork),
            icon = Icons.Default.Palette,
            target = SettingsSearchTarget.CategoryItem(
                category = SettingsCategory.APPEARANCE,
                targetKey = SettingsSearchKeys.APPEARANCE_APP_ICON
            )
        )
        addEntry(
            key = SettingsSearchKeys.APPEARANCE_AMBIENT_MODE,
            title = str(R.string.ambient_mode_title),
            visibleSubtitle = str(R.string.ambient_mode_enabled_subtitle),
            hiddenDescription = str(R.string.settings_search_desc_ambient_mode),
            technicalAliases = "screensaver slideshow backdrops idle wallpaper",
            categoryLabel = categoryLabel,
            sectionLabel = str(R.string.ambient_mode_title),
            icon = Icons.Default.Palette,
            target = SettingsSearchTarget.CategoryItem(
                category = SettingsCategory.APPEARANCE,
                targetKey = SettingsSearchKeys.APPEARANCE_AMBIENT_MODE
            )
        )
        if (visibility.ambientModeEnabled) {
            addEntry(
                key = SettingsSearchKeys.APPEARANCE_AMBIENT_TIMEOUT,
                title = str(R.string.ambient_mode_timeout),
                visibleSubtitle = str(R.string.ambient_mode_timeout_subtitle),
                hiddenDescription = str(R.string.settings_search_desc_ambient_timeout),
                technicalAliases = "screensaver delay timer minutes",
                categoryLabel = categoryLabel,
                sectionLabel = str(R.string.ambient_mode_title),
                icon = Icons.Default.Palette,
                target = SettingsSearchTarget.CategoryItem(
                    category = SettingsCategory.APPEARANCE,
                    targetKey = SettingsSearchKeys.APPEARANCE_AMBIENT_TIMEOUT,
                    fallbackTargetKey = SettingsSearchKeys.APPEARANCE_AMBIENT_MODE
                )
            )
            addEntry(
                key = SettingsSearchKeys.APPEARANCE_AMBIENT_CATALOGS,
                title = str(R.string.ambient_mode_catalogs),
                visibleSubtitle = str(R.string.ambient_mode_catalogs_subtitle),
                hiddenDescription = str(R.string.settings_search_desc_ambient_catalogs),
                technicalAliases = "screensaver artwork posters backdrops sources",
                categoryLabel = categoryLabel,
                sectionLabel = str(R.string.ambient_mode_title),
                icon = Icons.Default.Palette,
                target = SettingsSearchTarget.CategoryItem(
                    category = SettingsCategory.APPEARANCE,
                    targetKey = SettingsSearchKeys.APPEARANCE_AMBIENT_CATALOGS,
                    fallbackTargetKey = SettingsSearchKeys.APPEARANCE_AMBIENT_MODE
                )
            )
        }
        addEntry(
            key = SettingsSearchKeys.APPEARANCE_FONT,
            title = str(R.string.appearance_font),
            visibleSubtitle = str(R.string.appearance_font_subtitle),
            hiddenDescription = str(R.string.settings_search_desc_app_font),
            technicalAliases = "typeface typography inter roboto font family",
            categoryLabel = categoryLabel,
            sectionLabel = str(R.string.appearance_font_and_language),
            icon = Icons.Default.Palette,
            target = SettingsSearchTarget.CategoryItem(
                category = SettingsCategory.APPEARANCE,
                targetKey = SettingsSearchKeys.APPEARANCE_FONT
            )
        )
        addEntry(
            key = SettingsSearchKeys.APPEARANCE_LANGUAGE,
            title = str(R.string.appearance_language),
            visibleSubtitle = str(R.string.appearance_language_subtitle),
            hiddenDescription = str(R.string.settings_search_desc_app_language),
            technicalAliases = "locale translation portuguese english spanish french german idioma",
            categoryLabel = categoryLabel,
            sectionLabel = str(R.string.appearance_font_and_language),
            icon = Icons.Default.Palette,
            target = SettingsSearchTarget.CategoryItem(
                category = SettingsCategory.APPEARANCE,
                targetKey = SettingsSearchKeys.APPEARANCE_LANGUAGE
            ),
            isQuickSuggestion = true
        )
    }

    // ── Layout ───────────────────────────────────────────────────────────
    if (SettingsCategory.LAYOUT in visibleCategories) {
        val categoryLabel = str(R.string.settings_layout)
        val visibleLayoutSections = visibility.visibleLayoutSections.toSet()

        fun addLayoutEntry(
            key: String,
            section: LayoutSection,
            title: String,
            visibleSubtitle: String = "",
            hiddenDescription: String = "",
            technicalAliases: String = "",
            isQuickSuggestion: Boolean = false
        ) {
            if (section !in visibleLayoutSections) return
            addEntry(
                key = key,
                title = title,
                visibleSubtitle = visibleSubtitle,
                hiddenDescription = hiddenDescription,
                technicalAliases = technicalAliases,
                categoryLabel = categoryLabel,
                sectionLabel = str(section.title),
                icon = Icons.Default.GridView,
                target = SettingsSearchTarget.CategoryItem(
                    category = SettingsCategory.LAYOUT,
                    targetKey = key,
                    layoutSection = section
                ),
                isQuickSuggestion = isQuickSuggestion
            )
        }

        // Home Layout
        addLayoutEntry(
            key = SettingsSearchKeys.LAYOUT_HOME_STYLE,
            section = LayoutSection.HOME_LAYOUT,
            title = str(LayoutSection.HOME_LAYOUT.title),
            visibleSubtitle = str(LayoutSection.HOME_LAYOUT.description),
            hiddenDescription = str(R.string.settings_search_desc_home_layout),
            technicalAliases = "modern classic grid home screen view layout",
            isQuickSuggestion = true
        )
        if (visibility.selectedHomeLayout == HomeLayout.MODERN) {
            addLayoutEntry(
                key = SettingsSearchKeys.LAYOUT_FULLSCREEN_HERO,
                section = LayoutSection.HOME_LAYOUT,
                title = str(R.string.layout_fullscreen_hero_backdrop),
                visibleSubtitle = str(R.string.layout_fullscreen_hero_backdrop_sub),
                technicalAliases = "hero banner full screen background"
            )
        }
        if (visibility.selectedHomeLayout == HomeLayout.CLASSIC) {
            addLayoutEntry(
                key = SettingsSearchKeys.LAYOUT_CLASSIC_GRADIENT,
                section = LayoutSection.HOME_LAYOUT,
                title = str(R.string.layout_classic_focus_gradient),
                visibleSubtitle = str(R.string.layout_classic_focus_gradient_sub),
                technicalAliases = "gradient artwork blend tint classic"
            )
        }
        if (visibility.selectedHomeLayout != HomeLayout.MODERN) {
            addLayoutEntry(
                key = SettingsSearchKeys.LAYOUT_SHOW_HERO,
                section = LayoutSection.HOME_LAYOUT,
                title = str(R.string.layout_show_hero),
                visibleSubtitle = str(R.string.layout_show_hero_sub),
                technicalAliases = "hero carousel top banner featured"
            )
            if (visibility.heroSectionEnabled) {
                addEntry(
                    key = SettingsSearchKeys.LAYOUT_HERO_CATALOGS,
                    title = str(R.string.layout_hero_catalogs),
                    visibleSubtitle = str(R.string.layout_hero_catalogs_sub),
                    hiddenDescription = str(R.string.settings_search_desc_hero_catalogs),
                    technicalAliases = "hero sources featured lists",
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
            ),
            technicalAliases = "titles year under posters labels"
        )
        if (visibility.selectedHomeLayout != HomeLayout.MODERN) {
            addLayoutEntry(
                key = SettingsSearchKeys.LAYOUT_ADDON_NAME,
                section = LayoutSection.HOME_CONTENT,
                title = str(R.string.layout_addon_name),
                visibleSubtitle = str(R.string.layout_addon_name_sub),
                technicalAliases = "catalog source addon label"
            )
        }
        addLayoutEntry(
            key = SettingsSearchKeys.LAYOUT_CATALOG_TYPE,
            section = LayoutSection.HOME_CONTENT,
            title = str(R.string.layout_catalog_type),
            visibleSubtitle = str(R.string.layout_catalog_type_sub),
            technicalAliases = "movie series suffix catalog name"
        )
        addLayoutEntry(
            key = SettingsSearchKeys.LAYOUT_HIDE_UNRELEASED,
            section = LayoutSection.HOME_CONTENT,
            title = str(R.string.layout_hide_unreleased),
            visibleSubtitle = str(R.string.layout_hide_unreleased_sub),
            technicalAliases = "upcoming unaired future movies shows hide"
        )
        addLayoutEntry(
            key = SettingsSearchKeys.LAYOUT_OVERALL_RATINGS,
            section = LayoutSection.HOME_CONTENT,
            title = str(R.string.layout_overall_ratings),
            hiddenDescription = str(R.string.settings_search_desc_overall_ratings),
            technicalAliases = "imdb rating badges stars score home"
        )
        if (
            visibility.selectedHomeLayout == HomeLayout.MODERN ||
            visibility.heroSectionEnabled ||
            (visibility.selectedHomeLayout == HomeLayout.CLASSIC && visibility.focusedPosterBackdropExpandEnabled)
        ) {
            addLayoutEntry(
                key = SettingsSearchKeys.LAYOUT_HERO_AUTO_SCROLL,
                section = LayoutSection.HOME_CONTENT,
                title = str(R.string.layout_hero_description_auto_scroll),
                visibleSubtitle = str(R.string.layout_hero_description_auto_scroll_sub),
                technicalAliases = "marquee synopsis overview scroll"
            )
        }

        // Sidebar
        addLayoutEntry(
            key = SettingsSearchKeys.LAYOUT_MODERN_SIDEBAR,
            section = LayoutSection.SIDEBAR,
            title = str(R.string.layout_modern_sidebar),
            visibleSubtitle = str(R.string.layout_modern_sidebar_sub),
            technicalAliases = "navigation drawer floating menu sidebar"
        )
        if (visibility.modernSidebarEnabled) {
            if (visibility.isAndroidSPlus) {
                addLayoutEntry(
                    key = SettingsSearchKeys.LAYOUT_MODERN_SIDEBAR_BLUR,
                    section = LayoutSection.SIDEBAR,
                    title = str(R.string.layout_modern_sidebar_blur),
                    visibleSubtitle = str(R.string.layout_modern_sidebar_blur_sub),
                    technicalAliases = "glass blur frosted sidebar"
                )
            }
            addLayoutEntry(
                key = SettingsSearchKeys.LAYOUT_HIDE_FLOATING_PILL,
                section = LayoutSection.SIDEBAR,
                title = str(R.string.layout_hide_floating_pill),
                visibleSubtitle = str(R.string.layout_hide_floating_pill_sub),
                technicalAliases = "navigation pill indicator dock"
            )
        } else {
            addLayoutEntry(
                key = SettingsSearchKeys.LAYOUT_COLLAPSE_SIDEBAR,
                section = LayoutSection.SIDEBAR,
                title = str(R.string.layout_collapse_sidebar),
                visibleSubtitle = str(R.string.layout_collapse_sidebar_sub),
                technicalAliases = "auto hide drawer sidebar"
            )
        }
        addLayoutEntry(
            key = SettingsSearchKeys.LAYOUT_SHOW_DISCOVER,
            section = LayoutSection.SIDEBAR,
            title = str(R.string.layout_show_discover),
            visibleSubtitle = str(R.string.layout_show_discover_sub),
            technicalAliases = "browse catalog explore discover"
        )
        if (visibility.discoverLocation != DiscoverLocation.OFF) {
            addLayoutEntry(
                key = SettingsSearchKeys.LAYOUT_DISCOVER_LOCATION,
                section = LayoutSection.SIDEBAR,
                title = str(R.string.layout_discover_location_action),
                hiddenDescription = str(R.string.settings_search_desc_discover_location),
                technicalAliases = "discover search sidebar placement"
            )
        }
        addLayoutEntry(
            key = SettingsSearchKeys.LAYOUT_HIDE_CALENDAR,
            section = LayoutSection.SIDEBAR,
            title = str(R.string.layout_hide_calendar),
            visibleSubtitle = str(R.string.layout_hide_calendar_sub),
            technicalAliases = "schedule upcoming episodes calendar sidebar"
        )

        // Continue Watching
        addLayoutEntry(
            key = SettingsSearchKeys.LAYOUT_CW_ENABLED,
            section = LayoutSection.CONTINUE_WATCHING,
            title = str(R.string.layout_cw_enabled),
            visibleSubtitle = str(R.string.layout_cw_enabled_sub),
            technicalAliases = "continue watching resume row home",
            isQuickSuggestion = !visibility.isEssentialMode
        )
        if (visibility.continueWatchingEnabled) {
            addLayoutEntry(
                key = SettingsSearchKeys.LAYOUT_CW_CARD_STYLE,
                section = LayoutSection.CONTINUE_WATCHING,
                title = str(LayoutSection.CONTINUE_WATCHING.title),
                visibleSubtitle = str(LayoutSection.CONTINUE_WATCHING.description),
                hiddenDescription = str(R.string.settings_search_desc_cw_card_style),
                technicalAliases = "card wide poster thumbnail style continue watching"
            )
            addLayoutEntry(
                key = SettingsSearchKeys.LAYOUT_CW_EPISODE_THUMBNAILS,
                section = LayoutSection.CONTINUE_WATCHING,
                title = str(R.string.layout_use_episode_thumbnails_cw),
                visibleSubtitle = str(R.string.layout_use_episode_thumbnails_cw_sub),
                technicalAliases = "still frame screenshot thumbnail episode"
            )
            if (visibility.useEpisodeThumbnailsInCw) {
                addLayoutEntry(
                    key = SettingsSearchKeys.LAYOUT_CW_BLUR_NEXT_UP,
                    section = LayoutSection.CONTINUE_WATCHING,
                    title = str(R.string.layout_blur_cw_next_up),
                    visibleSubtitle = str(R.string.layout_blur_cw_next_up_sub),
                    technicalAliases = "spoiler protection blur thumbnail"
                )
            }
            addLayoutEntry(
                key = SettingsSearchKeys.LAYOUT_CW_FURTHEST_EPISODE,
                section = LayoutSection.CONTINUE_WATCHING,
                title = str(R.string.layout_next_up_furthest_episode),
                visibleSubtitle = str(R.string.layout_next_up_furthest_episode_sub),
                technicalAliases = "rewatch progress next episode order"
            )
            addLayoutEntry(
                key = SettingsSearchKeys.LAYOUT_CW_SHOW_UNAIRED,
                section = LayoutSection.CONTINUE_WATCHING,
                title = str(R.string.layout_show_unaired_next_up),
                visibleSubtitle = str(R.string.layout_show_unaired_next_up_sub),
                technicalAliases = "upcoming air date future episode"
            )
            addLayoutEntry(
                key = SettingsSearchKeys.LAYOUT_CW_SHOW_PREMIERES,
                section = LayoutSection.CONTINUE_WATCHING,
                title = str(R.string.layout_show_premieres_in_cw),
                visibleSubtitle = str(R.string.layout_show_premieres_in_cw_sub),
                technicalAliases = "new series first episode pilot"
            )
            addLayoutEntry(
                key = SettingsSearchKeys.LAYOUT_CW_CLICK_ACTION,
                section = LayoutSection.CONTINUE_WATCHING,
                title = str(R.string.layout_cw_click_action),
                visibleSubtitle = str(R.string.layout_cw_click_action_sub),
                technicalAliases = "play stream details click select action"
            )
            addLayoutEntry(
                key = SettingsSearchKeys.LAYOUT_CW_SORT_MODE,
                section = LayoutSection.CONTINUE_WATCHING,
                title = str(R.string.layout_cw_sort_mode),
                visibleSubtitle = str(R.string.layout_cw_sort_mode_sub),
                technicalAliases = "sort order recent upcoming air date"
            )
        }

        // Focused Poster
        if (!visibility.isModernLandscape) {
            addLayoutEntry(
                key = SettingsSearchKeys.LAYOUT_FOCUSED_EXPAND,
                section = LayoutSection.FOCUSED_POSTER,
                title = str(R.string.layout_expand_poster),
                visibleSubtitle = str(R.string.layout_expand_poster_sub),
                technicalAliases = "backdrop zoom preview hover focus"
            )
            if (visibility.focusedPosterBackdropExpandEnabled) {
                addLayoutEntry(
                    key = SettingsSearchKeys.LAYOUT_FOCUSED_EXPAND_DELAY,
                    section = LayoutSection.FOCUSED_POSTER,
                    title = str(R.string.layout_expand_delay),
                    visibleSubtitle = str(R.string.layout_expand_delay_sub),
                    technicalAliases = "hover delay seconds expand"
                )
            }
        }
        val showFocusedAutoplayRow = visibility.inAppTrailerPlaybackEnabled &&
            (visibility.focusedPosterBackdropExpandEnabled || visibility.isModernLandscape)
        if (showFocusedAutoplayRow) {
            val isModern = visibility.selectedHomeLayout == HomeLayout.MODERN
            addLayoutEntry(
                key = SettingsSearchKeys.LAYOUT_FOCUSED_AUTOPLAY_TRAILER,
                section = LayoutSection.FOCUSED_POSTER,
                title = str(if (isModern) R.string.layout_autoplay_trailer else R.string.layout_autoplay_trailer_expanded),
                hiddenDescription = str(R.string.settings_search_desc_focused_trailer),
                technicalAliases = "preview video trailer hover autoplay"
            )
            if (visibility.focusedPosterBackdropTrailerEnabled) {
                addLayoutEntry(
                    key = SettingsSearchKeys.LAYOUT_FOCUSED_TRAILER_MUTED,
                    section = LayoutSection.FOCUSED_POSTER,
                    title = str(R.string.layout_trailer_muted),
                    hiddenDescription = str(R.string.settings_search_desc_trailer_muted),
                    technicalAliases = "sound audio mute trailer"
                )
                addLayoutEntry(
                    key = SettingsSearchKeys.LAYOUT_FOCUSED_TRAILER_CONTINUE,
                    section = LayoutSection.FOCUSED_POSTER,
                    title = str(R.string.layout_trailer_continue_in_details),
                    visibleSubtitle = str(R.string.layout_trailer_continue_in_details_sub),
                    technicalAliases = "seamless trailer playback details"
                )
                if (isModern) {
                    addLayoutEntry(
                        key = SettingsSearchKeys.LAYOUT_FOCUSED_TRAILER_TARGET,
                        section = LayoutSection.FOCUSED_POSTER,
                        title = str(R.string.layout_trailer_location),
                        visibleSubtitle = str(R.string.layout_trailer_location_sub),
                        hiddenDescription = str(R.string.settings_search_desc_trailer_target),
                        technicalAliases = "hero card trailer location"
                    )
                }
            }
        }

        // Poster Card Style
        addLayoutEntry(
            key = SettingsSearchKeys.LAYOUT_CARD_WIDTH,
            section = LayoutSection.POSTER_CARD,
            title = str(R.string.layout_card_width),
            hiddenDescription = str(R.string.settings_search_desc_card_width),
            technicalAliases = "poster size dimensions width compact large"
        )
        addLayoutEntry(
            key = SettingsSearchKeys.LAYOUT_CARD_RADIUS,
            section = LayoutSection.POSTER_CARD,
            title = str(R.string.layout_card_radius),
            hiddenDescription = str(R.string.settings_search_desc_card_radius),
            technicalAliases = "rounded corners sharp pill border radius"
        )
        addLayoutEntry(
            key = SettingsSearchKeys.LAYOUT_LANDSCAPE_POSTERS,
            section = LayoutSection.POSTER_CARD,
            title = str(R.string.layout_landscape_posters),
            visibleSubtitle = str(R.string.layout_landscape_posters_sub),
            technicalAliases = "horizontal wide thumbnails 16:9 posters"
        )
        addLayoutEntry(
            key = SettingsSearchKeys.LAYOUT_LANDSCAPE_CLEARLOGO,
            section = LayoutSection.POSTER_CARD,
            title = str(R.string.layout_always_show_landscape_clearlogo),
            visibleSubtitle = str(R.string.layout_always_show_landscape_clearlogo_sub),
            technicalAliases = "backdrop clearlogo artwork overlay"
        )
        addLayoutEntry(
            key = SettingsSearchKeys.LAYOUT_SHOW_LIBRARY_BADGE,
            section = LayoutSection.POSTER_CARD,
            title = str(R.string.layout_show_library_badge),
            visibleSubtitle = str(R.string.layout_show_library_badge_sub),
            technicalAliases = "bookmark icon saved collection badge"
        )

        // Card Depth
        addLayoutEntry(
            key = SettingsSearchKeys.LAYOUT_CARD_DEPTH_ENABLED,
            section = LayoutSection.CARD_DEPTH,
            title = str(R.string.settings_card_depth_enabled),
            visibleSubtitle = str(R.string.settings_card_depth_description),
            hiddenDescription = str(R.string.settings_search_desc_card_depth),
            technicalAliases = "3d glass sheen glow highlight border depth"
        )
        if (visibility.cardDepthEnabled) {
            addLayoutEntry(
                key = SettingsSearchKeys.LAYOUT_CARD_DEPTH_EDGE,
                section = LayoutSection.CARD_DEPTH,
                title = str(R.string.settings_card_depth_edge),
                hiddenDescription = str(R.string.settings_search_desc_card_depth_edge),
                technicalAliases = "rim highlight edge light"
            )
            addLayoutEntry(
                key = SettingsSearchKeys.LAYOUT_CARD_DEPTH_SHEEN,
                section = LayoutSection.CARD_DEPTH,
                title = str(R.string.settings_card_depth_sheen),
                hiddenDescription = str(R.string.settings_search_desc_card_depth_sheen),
                technicalAliases = "gloss reflection shine top sheen"
            )
            addLayoutEntry(
                key = SettingsSearchKeys.LAYOUT_CARD_DEPTH_COVERAGE,
                section = LayoutSection.CARD_DEPTH,
                title = str(R.string.settings_card_depth_edge_coverage),
                hiddenDescription = str(R.string.settings_search_desc_card_depth_coverage),
                technicalAliases = "border edge length coverage"
            )
            addLayoutEntry(
                key = SettingsSearchKeys.LAYOUT_CARD_DEPTH_FINE_TUNE,
                section = LayoutSection.CARD_DEPTH,
                title = str(R.string.settings_card_depth_fine_tune),
                visibleSubtitle = str(R.string.settings_card_depth_fine_tune_hint_tv),
                technicalAliases = "sliders custom fine tune depth"
            )
        }

        // Custom Posters
        addLayoutEntry(
            key = SettingsSearchKeys.LAYOUT_CUSTOM_POSTER_QR,
            section = LayoutSection.CUSTOM_POSTERS,
            title = str(R.string.layout_custom_poster_qr),
            hiddenDescription = str(R.string.settings_search_desc_custom_poster),
            technicalAliases = "rpdb top posters custom artwork url qr phone"
        )
        if (visibility.customPosterActive) {
            addLayoutEntry(
                key = SettingsSearchKeys.LAYOUT_CUSTOM_POSTER_CLEAR,
                section = LayoutSection.CUSTOM_POSTERS,
                title = str(R.string.layout_custom_poster_clear),
                hiddenDescription = str(R.string.settings_search_desc_custom_poster_clear),
                technicalAliases = "reset remove custom poster url"
            )
        }

        // Detail Page
        addLayoutEntry(
            key = SettingsSearchKeys.LAYOUT_DETAIL_OVERLAY_STYLE,
            section = LayoutSection.DETAIL_PAGE,
            title = str(R.string.layout_episode_options_overlay),
            visibleSubtitle = str(R.string.layout_episode_options_overlay_sub),
            technicalAliases = "blur dark context menu episode hold"
        )
        addLayoutEntry(
            key = SettingsSearchKeys.LAYOUT_DETAIL_SHUFFLE,
            section = LayoutSection.DETAIL_PAGE,
            title = str(R.string.random_episode_title),
            visibleSubtitle = str(R.string.layout_random_episode_sub),
            technicalAliases = "random episode shuffle series"
        )
        addLayoutEntry(
            key = SettingsSearchKeys.LAYOUT_DETAIL_SEASON_POSTERS,
            section = LayoutSection.DETAIL_PAGE,
            title = str(R.string.layout_season_posters),
            visibleSubtitle = str(R.string.layout_season_posters_sub),
            technicalAliases = "season artwork poster tabs"
        )
        addLayoutEntry(
            key = SettingsSearchKeys.LAYOUT_DETAIL_BLUR_EPISODES,
            section = LayoutSection.DETAIL_PAGE,
            title = str(R.string.layout_blur_unwatched),
            visibleSubtitle = str(R.string.layout_blur_unwatched_sub),
            technicalAliases = "spoiler blur unwatched episode thumbnails"
        )
        addLayoutEntry(
            key = SettingsSearchKeys.LAYOUT_DETAIL_EPISODE_RATINGS,
            section = LayoutSection.DETAIL_PAGE,
            title = str(R.string.layout_episode_ratings),
            visibleSubtitle = str(R.string.layout_episode_ratings_sub),
            technicalAliases = "imdb scores episode ratings"
        )
        if (visibility.inAppTrailerPlaybackEnabled) {
            addLayoutEntry(
                key = SettingsSearchKeys.LAYOUT_DETAIL_AUTOPLAY_TRAILERS,
                section = LayoutSection.DETAIL_PAGE,
                title = str(R.string.audio_autoplay_trailers),
                hiddenDescription = str(R.string.settings_search_desc_detail_autoplay_trailers),
                technicalAliases = "detail page video trailer preview"
            )
            if (visibility.detailPageTrailerAutoplayEnabled) {
                addLayoutEntry(
                    key = SettingsSearchKeys.LAYOUT_DETAIL_TRAILER_BG,
                    section = LayoutSection.DETAIL_PAGE,
                    title = str(R.string.layout_trailer_play_in_background),
                    visibleSubtitle = str(R.string.layout_trailer_play_in_background_sub)
                )
                if (visibility.detailPageTrailerPlayInBackground) {
                    addLayoutEntry(
                        key = SettingsSearchKeys.LAYOUT_DETAIL_TRAILER_PAUSE_SCROLL,
                        section = LayoutSection.DETAIL_PAGE,
                        title = str(R.string.layout_trailer_pause_on_scroll),
                        visibleSubtitle = str(R.string.layout_trailer_pause_on_scroll_sub)
                    )
                }
                addLayoutEntry(
                    key = SettingsSearchKeys.LAYOUT_DETAIL_TRAILER_DELAY,
                    section = LayoutSection.DETAIL_PAGE,
                    title = str(R.string.audio_trailer_delay),
                    hiddenDescription = str(R.string.settings_search_desc_trailer_delay),
                    technicalAliases = "trailer countdown delay seconds"
                )
            }
            if (visibility.youTubeTrailerPlaybackEnabled) {
                addLayoutEntry(
                    key = SettingsSearchKeys.LAYOUT_DETAIL_TRAILER_4K,
                    section = LayoutSection.DETAIL_PAGE,
                    title = str(R.string.layout_trailer_4k),
                    visibleSubtitle = str(R.string.layout_trailer_4k_sub),
                    technicalAliases = "uhd 4k youtube trailer quality"
                )
                addLayoutEntry(
                    key = SettingsSearchKeys.LAYOUT_DETAIL_TRAILER_SUBTITLES,
                    section = LayoutSection.DETAIL_PAGE,
                    title = str(R.string.layout_trailer_subtitles),
                    visibleSubtitle = str(R.string.layout_trailer_subtitles_sub),
                    technicalAliases = "captions cc trailer subtitles"
                )
            }
        }
        addLayoutEntry(
            key = SettingsSearchKeys.LAYOUT_DETAIL_TRAILER_BUTTON,
            section = LayoutSection.DETAIL_PAGE,
            title = str(R.string.layout_trailer_button),
            visibleSubtitle = str(R.string.layout_trailer_button_sub),
            technicalAliases = "watch trailer button details"
        )
        addLayoutEntry(
            key = SettingsSearchKeys.LAYOUT_DETAIL_PREFER_EXTERNAL_META,
            section = LayoutSection.DETAIL_PAGE,
            title = str(R.string.layout_prefer_external_meta),
            visibleSubtitle = str(R.string.layout_prefer_external_meta_sub),
            technicalAliases = "cinemeta tmdb addon metadata priority"
        )
        addLayoutEntry(
            key = SettingsSearchKeys.LAYOUT_DETAIL_FULL_RELEASE_DATE,
            section = LayoutSection.DETAIL_PAGE,
            title = str(R.string.layout_show_full_release_date),
            visibleSubtitle = str(R.string.layout_show_full_release_date_sub),
            technicalAliases = "release date year day month"
        )

        // Streams
        addLayoutEntry(
            key = SettingsSearchKeys.LAYOUT_STREAMS_SIZE_BADGES,
            section = LayoutSection.STREAMS,
            title = str(R.string.settings_stream_size_badges_title),
            visibleSubtitle = str(R.string.settings_stream_size_badges_description),
            technicalAliases = "gb mb file size badge stream card"
        )
        addLayoutEntry(
            key = SettingsSearchKeys.LAYOUT_STREAMS_BADGE_POSITION,
            section = LayoutSection.STREAMS,
            title = str(R.string.settings_stream_badge_position_title),
            hiddenDescription = str(R.string.settings_search_desc_stream_badge_position),
            technicalAliases = "stream badge placement corner top bottom"
        )
        addLayoutEntry(
            key = SettingsSearchKeys.LAYOUT_STREAMS_FUSION_URLS,
            section = LayoutSection.STREAMS,
            title = str(R.string.settings_stream_badge_urls_title),
            hiddenDescription = str(R.string.settings_search_desc_fusion_badges),
            technicalAliases = "fusion badges rules qr custom icons"
        )
        addLayoutEntry(
            key = SettingsSearchKeys.LAYOUT_STREAMS_BADGES_IN_PLAYER,
            section = LayoutSection.STREAMS,
            title = str(R.string.settings_stream_badges_in_player_title),
            visibleSubtitle = str(R.string.settings_stream_badges_in_player_description),
            technicalAliases = "osd player stream badges 2160p atmos"
        )
        if (visibility.streamBadgeShowInPlayer && visibility.streamBadgeHasImport) {
            addLayoutEntry(
                key = SettingsSearchKeys.LAYOUT_STREAMS_PLAYER_BADGES,
                section = LayoutSection.STREAMS,
                title = str(R.string.settings_stream_player_badges_title),
                hiddenDescription = str(R.string.settings_search_desc_player_badges),
                technicalAliases = "player badge source selection"
            )
        }
        addLayoutEntry(
            key = SettingsSearchKeys.LAYOUT_STREAMS_ADDON_LOGO,
            section = LayoutSection.STREAMS,
            title = str(R.string.settings_stream_addon_logo_title),
            visibleSubtitle = str(R.string.settings_stream_addon_logo_description),
            technicalAliases = "source addon icon logo streams"
        )
    }

    // ── Content Discovery ────────────────────────────────────────────────
    if (SettingsCategory.CONTENT_DISCOVERY in visibleCategories) {
        val categoryLabel = str(R.string.settings_content_discovery)
        addEntry(
            key = SettingsSearchKeys.DISCOVERY_ADDONS,
            title = str(R.string.addon_title),
            visibleSubtitle = str(R.string.settings_content_discovery_addons_list_subtitle),
            hiddenDescription = str(R.string.settings_search_desc_addons),
            technicalAliases = "stremio addons extensions install manifest torrentio",
            categoryLabel = categoryLabel,
            icon = Icons.Default.Explore,
            target = SettingsSearchTarget.Addons,
            isQuickSuggestion = true
        )
        addEntry(
            key = SettingsSearchKeys.DISCOVERY_MEDIA_SERVERS,
            title = str(R.string.settings_media_servers),
            hiddenDescription = str(R.string.settings_search_desc_media_servers),
            technicalAliases = "plex jellyfin emby silo local server media server",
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
                hiddenDescription = str(R.string.settings_search_desc_plugins),
                technicalAliases = "local scrapers providers repositories plugins",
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
                hiddenDescription = str(R.string.settings_search_desc_catalog_order),
                technicalAliases = "home rows order hide rename catalogs reorder",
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
                hiddenDescription = str(R.string.settings_search_desc_collections),
                technicalAliases = "custom folders collections home rows",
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
            addEntry(
                key = SettingsSearchKeys.ESSENTIAL_STREAM_SELECTION,
                title = str(R.string.essential_stream_selection),
                visibleSubtitle = str(R.string.essential_stream_selection_subtitle),
                technicalAliases = "autoplay manual first stream",
                categoryLabel = categoryLabel,
                icon = Icons.Rounded.PlayArrow,
                target = SettingsSearchTarget.CategoryItem(
                    category = SettingsCategory.PLAYBACK,
                    targetKey = SettingsSearchKeys.ESSENTIAL_STREAM_SELECTION,
                    lazyItemKey = "playback_basics"
                )
            )
            addEntry(
                key = SettingsSearchKeys.ESSENTIAL_AUTOPLAY_NEXT,
                title = str(R.string.essential_autoplay_next_episode),
                visibleSubtitle = str(R.string.essential_autoplay_next_episode_subtitle),
                technicalAliases = "next episode up next",
                categoryLabel = categoryLabel,
                icon = Icons.Rounded.PlayArrow,
                target = SettingsSearchTarget.CategoryItem(
                    category = SettingsCategory.PLAYBACK,
                    targetKey = SettingsSearchKeys.ESSENTIAL_AUTOPLAY_NEXT,
                    lazyItemKey = "playback_basics"
                )
            )
            addEntry(
                key = SettingsSearchKeys.ESSENTIAL_POST_PLAY,
                title = str(R.string.autoplay_post_play_recommendations),
                visibleSubtitle = str(R.string.autoplay_post_play_recommendations_sub),
                technicalAliases = "similar movies shows recommendations",
                categoryLabel = categoryLabel,
                icon = Icons.Rounded.PlayArrow,
                target = SettingsSearchTarget.CategoryItem(
                    category = SettingsCategory.PLAYBACK,
                    targetKey = SettingsSearchKeys.ESSENTIAL_POST_PLAY,
                    lazyItemKey = "playback_basics"
                )
            )
            addEntry(
                key = SettingsSearchKeys.ESSENTIAL_P2P,
                title = str(R.string.essential_p2p_streams),
                visibleSubtitle = str(R.string.essential_p2p_streams_subtitle),
                technicalAliases = "torrent magnet peer to peer",
                categoryLabel = categoryLabel,
                icon = Icons.Rounded.PlayArrow,
                target = SettingsSearchTarget.CategoryItem(
                    category = SettingsCategory.PLAYBACK,
                    targetKey = SettingsSearchKeys.ESSENTIAL_P2P,
                    lazyItemKey = "playback_basics"
                )
            )
            addEntry(
                key = SettingsSearchKeys.ESSENTIAL_SUBTITLE_LANG,
                title = str(R.string.essential_subtitle_language),
                visibleSubtitle = str(R.string.essential_subtitle_language_subtitle),
                technicalAliases = "subtitles cc language",
                categoryLabel = categoryLabel,
                icon = Icons.Rounded.PlayArrow,
                target = SettingsSearchTarget.CategoryItem(
                    category = SettingsCategory.PLAYBACK,
                    targetKey = SettingsSearchKeys.ESSENTIAL_SUBTITLE_LANG,
                    lazyItemKey = "subtitles_audio"
                ),
                isQuickSuggestion = true
            )
            addEntry(
                key = SettingsSearchKeys.ESSENTIAL_FORCED_SUBS,
                title = str(R.string.sub_use_forced_subtitles),
                visibleSubtitle = str(R.string.sub_use_forced_subtitles_desc),
                technicalAliases = "forced signs songs subtitles",
                categoryLabel = categoryLabel,
                icon = Icons.Rounded.PlayArrow,
                target = SettingsSearchTarget.CategoryItem(
                    category = SettingsCategory.PLAYBACK,
                    targetKey = SettingsSearchKeys.ESSENTIAL_FORCED_SUBS,
                    lazyItemKey = "subtitles_audio"
                )
            )
            addEntry(
                key = SettingsSearchKeys.ESSENTIAL_AUDIO_LANG,
                title = str(R.string.essential_audio_language),
                visibleSubtitle = str(R.string.essential_audio_language_subtitle),
                technicalAliases = "audio track dubbing language",
                categoryLabel = categoryLabel,
                icon = Icons.Rounded.PlayArrow,
                target = SettingsSearchTarget.CategoryItem(
                    category = SettingsCategory.PLAYBACK,
                    targetKey = SettingsSearchKeys.ESSENTIAL_AUDIO_LANG,
                    lazyItemKey = "subtitles_audio"
                ),
                isQuickSuggestion = true
            )
            addEntry(
                key = SettingsSearchKeys.ESSENTIAL_DECODER_PRIORITY,
                title = str(R.string.audio_decoder_priority),
                visibleSubtitle = str(R.string.audio_decoder_controls),
                technicalAliases = "hardware software ffmpeg decoder",
                categoryLabel = categoryLabel,
                icon = Icons.Rounded.PlayArrow,
                target = SettingsSearchTarget.CategoryItem(
                    category = SettingsCategory.PLAYBACK,
                    targetKey = SettingsSearchKeys.ESSENTIAL_DECODER_PRIORITY,
                    lazyItemKey = "subtitles_audio"
                )
            )
        } else {
            val ps = visibility.playerSettings
            val visiblePlaybackSections = visibility.visiblePlaybackSections.toSet()
            val usesExternalPlayer = ps.playerPreference == PlayerPreference.EXTERNAL

            fun addPlaybackEntry(
                key: String,
                section: PlaybackSection,
                title: String,
                visibleSubtitle: String = "",
                hiddenDescription: String = "",
                technicalAliases: String = "",
                fallbackTargetKey: String? = null,
                isQuickSuggestion: Boolean = false
            ) {
                if (section !in visiblePlaybackSections) return
                addEntry(
                    key = key,
                    title = title,
                    visibleSubtitle = visibleSubtitle,
                    hiddenDescription = hiddenDescription,
                    technicalAliases = technicalAliases,
                    categoryLabel = categoryLabel,
                    sectionLabel = str(section.title),
                    icon = Icons.Rounded.PlayArrow,
                    target = SettingsSearchTarget.CategoryItem(
                        category = SettingsCategory.PLAYBACK,
                        targetKey = key,
                        fallbackTargetKey = fallbackTargetKey,
                        playbackSection = section
                    ),
                    isQuickSuggestion = isQuickSuggestion
                )
            }

            // Player section
            addPlaybackEntry(
                key = SettingsSearchKeys.PLAYBACK_DEFAULT_PLAYER,
                section = PlaybackSection.PLAYER,
                title = str(R.string.playback_default_player),
                hiddenDescription = str(R.string.settings_search_desc_default_player),
                technicalAliases = "internal external vlc mx player kodi ask"
            )
            addPlaybackEntry(
                key = SettingsSearchKeys.PLAYBACK_INTERNAL_ENGINE,
                section = PlaybackSection.PLAYER,
                title = str(R.string.playback_internal_player_engine),
                hiddenDescription = str(R.string.settings_search_desc_internal_engine),
                technicalAliases = "exoplayer media3 mpv libmpv auto player engine",
                fallbackTargetKey = SettingsSearchKeys.PLAYBACK_DEFAULT_PLAYER,
                isQuickSuggestion = true
            )
            addPlaybackEntry(
                key = SettingsSearchKeys.PLAYBACK_AUTO_SWITCH_ENGINE,
                section = PlaybackSection.PLAYER,
                title = str(R.string.playback_auto_switch_internal_player_on_error),
                visibleSubtitle = str(R.string.playback_auto_switch_internal_player_on_error_sub),
                hiddenDescription = str(R.string.settings_search_desc_auto_switch_engine),
                technicalAliases = "failover fallback exoplayer mpv error switch",
                fallbackTargetKey = SettingsSearchKeys.PLAYBACK_DEFAULT_PLAYER
            )
            if (!usesExternalPlayer) {
                addPlaybackEntry(
                    key = SettingsSearchKeys.PLAYBACK_RELEASE_DECODER,
                    section = PlaybackSection.PLAYER,
                    title = str(R.string.playback_release_decoder_on_background),
                    visibleSubtitle = str(R.string.playback_release_decoder_on_background_sub),
                    technicalAliases = "codec memory background screensaver decoder error"
                )
            }
            if (ps.playerPreference != PlayerPreference.INTERNAL) {
                addPlaybackEntry(
                    key = SettingsSearchKeys.PLAYBACK_EXTERNAL_FORWARD_SUBS,
                    section = PlaybackSection.PLAYER,
                    title = str(R.string.playback_external_forward_subtitles),
                    visibleSubtitle = str(R.string.playback_external_forward_subtitles_sub),
                    technicalAliases = "external player captions subtitles"
                )
                addPlaybackEntry(
                    key = SettingsSearchKeys.PLAYBACK_EXTERNAL_SEND_SKIP,
                    section = PlaybackSection.PLAYER,
                    title = str(R.string.playback_external_send_skip_segments),
                    visibleSubtitle = str(R.string.playback_external_send_skip_segments_sub),
                    technicalAliases = "intro outro timestamps external player"
                )
            }

            // Stream Selection section
            addPlaybackEntry(
                key = SettingsSearchKeys.PLAYBACK_STREAM_AUTO_PLAY,
                section = PlaybackSection.STREAM_SELECTION,
                title = str(R.string.autoplay_stream_selection),
                hiddenDescription = str(R.string.settings_search_desc_stream_selection),
                technicalAliases = "auto play manual first stream regex smart match"
            )
            if (ps.streamAutoPlayMode == StreamAutoPlayMode.REGEX_MATCH) {
                addPlaybackEntry(
                    key = SettingsSearchKeys.PLAYBACK_STREAM_REGEX,
                    section = PlaybackSection.STREAM_SELECTION,
                    title = str(R.string.autoplay_regex_title),
                    hiddenDescription = str(R.string.settings_search_desc_stream_regex),
                    technicalAliases = "regular expression filter 4k 2160p remux hdr dv"
                )
            }
            if (ps.streamAutoPlayMode != StreamAutoPlayMode.MANUAL) {
                val blockedByEngineSwitch =
                    ps.autoSwitchInternalPlayerOnError && !ps.streamAutoPlayFallbackOnFailure
                addPlaybackEntry(
                    key = SettingsSearchKeys.PLAYBACK_FALLBACK_NEXT_SOURCE,
                    section = PlaybackSection.STREAM_SELECTION,
                    title = str(R.string.autoplay_fallback_next_source),
                    visibleSubtitle = str(R.string.autoplay_fallback_next_source_sub),
                    technicalAliases = "retry failover backup stream source",
                    fallbackTargetKey = SettingsSearchKeys.PLAYBACK_STREAM_AUTO_PLAY
                )
                if (ps.streamAutoPlayFallbackOnFailure && !blockedByEngineSwitch) {
                    addPlaybackEntry(
                        key = SettingsSearchKeys.PLAYBACK_FALLBACK_MAX_SOURCES,
                        section = PlaybackSection.STREAM_SELECTION,
                        title = str(R.string.autoplay_fallback_max_sources),
                        visibleSubtitle = str(R.string.autoplay_fallback_max_sources_sub)
                    )
                    addPlaybackEntry(
                        key = SettingsSearchKeys.PLAYBACK_FALLBACK_STARTUP_TIMEOUT,
                        section = PlaybackSection.STREAM_SELECTION,
                        title = str(R.string.autoplay_fallback_startup_timeout),
                        visibleSubtitle = str(R.string.autoplay_fallback_startup_timeout_sub)
                    )
                }
                val effectiveAutoPlaySource = if (
                    !visibility.pluginsEnabled &&
                    ps.streamAutoPlaySource == StreamAutoPlaySource.ENABLED_PLUGINS_ONLY
                ) {
                    StreamAutoPlaySource.INSTALLED_ADDONS_ONLY
                } else {
                    ps.streamAutoPlaySource
                }
                addPlaybackEntry(
                    key = SettingsSearchKeys.PLAYBACK_AUTOPLAY_SCOPE,
                    section = PlaybackSection.STREAM_SELECTION,
                    title = str(R.string.autoplay_scope),
                    hiddenDescription = str(R.string.settings_search_desc_autoplay_scope),
                    technicalAliases = "addons plugins source filter scope"
                )
                if (effectiveAutoPlaySource != StreamAutoPlaySource.ENABLED_PLUGINS_ONLY) {
                    addPlaybackEntry(
                        key = SettingsSearchKeys.PLAYBACK_ALLOWED_ADDONS,
                        section = PlaybackSection.STREAM_SELECTION,
                        title = str(R.string.autoplay_allowed_addons),
                        hiddenDescription = str(R.string.settings_search_desc_allowed_addons),
                        technicalAliases = "whitelist addons auto play"
                    )
                }
                if (visibility.pluginsEnabled && effectiveAutoPlaySource != StreamAutoPlaySource.INSTALLED_ADDONS_ONLY) {
                    addPlaybackEntry(
                        key = SettingsSearchKeys.PLAYBACK_ALLOWED_PLUGINS,
                        section = PlaybackSection.STREAM_SELECTION,
                        title = str(R.string.autoplay_allowed_plugins),
                        hiddenDescription = str(R.string.settings_search_desc_allowed_plugins),
                        technicalAliases = "whitelist plugins auto play"
                    )
                }
            }
            addPlaybackEntry(
                key = SettingsSearchKeys.PLAYBACK_STREAM_TIMEOUT,
                section = PlaybackSection.STREAM_SELECTION,
                title = str(R.string.autoplay_timeout_title),
                visibleSubtitle = str(R.string.autoplay_timeout_sub),
                technicalAliases = "addon wait timeout seconds"
            )
            addPlaybackEntry(
                key = SettingsSearchKeys.PLAYBACK_PRELOAD_NEXT_EPISODE,
                section = PlaybackSection.STREAM_SELECTION,
                title = str(R.string.autoplay_preload_next_episode),
                visibleSubtitle = str(R.string.autoplay_preload_next_episode_sub),
                technicalAliases = "prefetch background next episode streams"
            )
            addPlaybackEntry(
                key = SettingsSearchKeys.PLAYBACK_REUSE_LAST_LINK,
                section = PlaybackSection.STREAM_SELECTION,
                title = str(R.string.autoplay_reuse_last_link),
                visibleSubtitle = str(R.string.autoplay_reuse_last_link_sub),
                technicalAliases = "remember stream cache link"
            )
            if (ps.streamReuseLastLinkEnabled) {
                addPlaybackEntry(
                    key = SettingsSearchKeys.PLAYBACK_LAST_LINK_CACHE,
                    section = PlaybackSection.STREAM_SELECTION,
                    title = str(R.string.autoplay_last_link_cache),
                    hiddenDescription = str(R.string.settings_search_desc_last_link_cache),
                    technicalAliases = "cache duration hours minutes reuse link"
                )
            }

            // Up Next section
            addPlaybackEntry(
                key = SettingsSearchKeys.PLAYBACK_AUTO_PLAY_NEXT,
                section = PlaybackSection.UP_NEXT,
                title = str(R.string.autoplay_next_episode),
                visibleSubtitle = str(R.string.autoplay_next_episode_sub),
                technicalAliases = "binge auto play next episode"
            )
            if (ps.streamAutoPlayNextEpisodeEnabled && ps.streamAutoPlayMode == StreamAutoPlayMode.MANUAL) {
                addPlaybackEntry(
                    key = SettingsSearchKeys.PLAYBACK_NEXT_EPISODE_FALLBACK,
                    section = PlaybackSection.UP_NEXT,
                    title = str(R.string.autoplay_next_episode_fallback),
                    visibleSubtitle = str(R.string.autoplay_next_episode_fallback_sub)
                )
            }
            addPlaybackEntry(
                key = SettingsSearchKeys.PLAYBACK_THRESHOLD_MODE,
                section = PlaybackSection.UP_NEXT,
                title = str(R.string.autoplay_threshold_mode),
                hiddenDescription = str(R.string.settings_search_desc_threshold_mode),
                technicalAliases = "next episode popup timing percentage minutes"
            )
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
                addPlaybackEntry(
                    key = SettingsSearchKeys.PLAYBACK_STILL_WATCHING,
                    section = PlaybackSection.UP_NEXT,
                    title = str(R.string.still_watching_setting_title),
                    visibleSubtitle = str(R.string.still_watching_setting_sub),
                    technicalAliases = "binge idle prompt confirm"
                )
                if (ps.stillWatchingEnabled) {
                    addPlaybackEntry(
                        key = SettingsSearchKeys.PLAYBACK_STILL_WATCHING_THRESHOLD,
                        section = PlaybackSection.UP_NEXT,
                        title = str(R.string.still_watching_threshold_title),
                        visibleSubtitle = str(R.string.still_watching_threshold_sub)
                    )
                }
            }
            addPlaybackEntry(
                key = SettingsSearchKeys.PLAYBACK_PREFER_BINGE_GROUP,
                section = PlaybackSection.UP_NEXT,
                title = str(R.string.autoplay_prefer_binge_group),
                visibleSubtitle = str(R.string.autoplay_prefer_binge_group_sub),
                technicalAliases = "binge group quality match episode"
            )
            if (ps.streamAutoPlayPreferBingeGroupForNextEpisode) {
                addPlaybackEntry(
                    key = SettingsSearchKeys.PLAYBACK_REUSE_BINGE_GROUP,
                    section = PlaybackSection.UP_NEXT,
                    title = str(R.string.autoplay_reuse_binge_group),
                    visibleSubtitle = str(R.string.autoplay_reuse_binge_group_sub)
                )
            }
            addPlaybackEntry(
                key = SettingsSearchKeys.PLAYBACK_POST_PLAY_RECOMMENDATIONS,
                section = PlaybackSection.UP_NEXT,
                title = str(R.string.autoplay_post_play_recommendations),
                visibleSubtitle = str(R.string.autoplay_post_play_recommendations_sub),
                technicalAliases = "similar movies shows up next"
            )
            if (ps.postPlayRecommendationsEnabled) {
                addPlaybackEntry(
                    key = SettingsSearchKeys.PLAYBACK_POST_PLAY_MOVIE_THRESHOLD,
                    section = PlaybackSection.UP_NEXT,
                    title = str(R.string.autoplay_post_play_movie_threshold),
                    visibleSubtitle = str(R.string.autoplay_post_play_movie_threshold_sub)
                )
            }

            // Skip Segments section
            addPlaybackEntry(
                key = SettingsSearchKeys.PLAYBACK_SKIP_INTRO,
                section = PlaybackSection.SKIP_SEGMENTS,
                title = str(R.string.playback_skip_intro),
                visibleSubtitle = str(R.string.playback_skip_intro_sub),
                technicalAliases = "introdb skip intro button"
            )
            addPlaybackEntry(
                key = SettingsSearchKeys.PLAYBACK_AUTO_SKIP_INTRO,
                section = PlaybackSection.SKIP_SEGMENTS,
                title = str(R.string.auto_skip_intro),
                visibleSubtitle = str(R.string.auto_skip_intro_sub),
                technicalAliases = "opening theme op skip automatically",
                fallbackTargetKey = SettingsSearchKeys.PLAYBACK_SKIP_INTRO
            )
            addPlaybackEntry(
                key = SettingsSearchKeys.PLAYBACK_AUTO_SKIP_RECAP,
                section = PlaybackSection.SKIP_SEGMENTS,
                title = str(R.string.auto_skip_recap),
                visibleSubtitle = str(R.string.auto_skip_recap_sub),
                technicalAliases = "previously on recap skip",
                fallbackTargetKey = SettingsSearchKeys.PLAYBACK_SKIP_INTRO
            )
            addPlaybackEntry(
                key = SettingsSearchKeys.PLAYBACK_AUTO_SKIP_OUTRO,
                section = PlaybackSection.SKIP_SEGMENTS,
                title = str(R.string.auto_skip_outro),
                visibleSubtitle = str(R.string.auto_skip_outro_sub),
                technicalAliases = "ending theme ed outro skip",
                fallbackTargetKey = SettingsSearchKeys.PLAYBACK_SKIP_INTRO
            )
            addPlaybackEntry(
                key = SettingsSearchKeys.PLAYBACK_AUTO_SKIP_CREDITS,
                section = PlaybackSection.SKIP_SEGMENTS,
                title = str(R.string.auto_skip_movie_credits),
                visibleSubtitle = str(R.string.auto_skip_movie_credits_sub),
                technicalAliases = "end credits post credits scene skip",
                fallbackTargetKey = SettingsSearchKeys.PLAYBACK_SKIP_INTRO
            )

            // Player Interface section
            addPlaybackEntry(
                key = SettingsSearchKeys.PLAYBACK_LOADING_OVERLAY,
                section = PlaybackSection.PLAYER_INTERFACE,
                title = str(R.string.playback_loading_overlay),
                visibleSubtitle = str(R.string.playback_loading_overlay_sub)
            )
            addPlaybackEntry(
                key = SettingsSearchKeys.PLAYBACK_SHOW_LOADING_STATUS,
                section = PlaybackSection.PLAYER_INTERFACE,
                title = str(R.string.playback_show_loading_status),
                visibleSubtitle = str(R.string.playback_show_loading_status_sub)
            )
            addPlaybackEntry(
                key = SettingsSearchKeys.PLAYBACK_PAUSE_OVERLAY,
                section = PlaybackSection.PLAYER_INTERFACE,
                title = str(R.string.playback_pause_overlay),
                visibleSubtitle = str(R.string.playback_pause_overlay_sub),
                technicalAliases = "idle pause details overlay"
            )
            addPlaybackEntry(
                key = SettingsSearchKeys.PLAYBACK_OSD_CLOCK,
                section = PlaybackSection.PLAYER_INTERFACE,
                title = str(R.string.playback_osd_clock),
                visibleSubtitle = str(R.string.playback_show_clock_sub),
                technicalAliases = "time clock end time osd controls"
            )
            addPlaybackEntry(
                key = SettingsSearchKeys.PLAYBACK_PARENTAL_GUIDE,
                section = PlaybackSection.PLAYER_INTERFACE,
                title = str(R.string.playback_parental_guide),
                visibleSubtitle = str(R.string.playback_parental_guide_sub),
                technicalAliases = "age rating content advisory warnings"
            )
            addPlaybackEntry(
                key = SettingsSearchKeys.PLAYBACK_SHOW_CHAPTERS,
                section = PlaybackSection.PLAYER_INTERFACE,
                title = str(R.string.playback_exo_chapters_title),
                visibleSubtitle = str(R.string.playback_exo_chapters_sub),
                technicalAliases = "mkv chapters seek bar marks"
            )
            addPlaybackEntry(
                key = SettingsSearchKeys.PLAYBACK_SHOW_CHAPTER_TITLE,
                section = PlaybackSection.PLAYER_INTERFACE,
                title = str(R.string.playback_chapter_title_title),
                visibleSubtitle = str(R.string.playback_chapter_title_sub),
                technicalAliases = "chapter name progress bar",
                fallbackTargetKey = SettingsSearchKeys.PLAYBACK_SHOW_CHAPTERS
            )

            // Audio section
            addPlaybackEntry(
                key = SettingsSearchKeys.PLAYBACK_AUDIO_PREFERRED,
                section = PlaybackSection.AUDIO,
                title = str(R.string.audio_preferred_lang),
                hiddenDescription = str(R.string.settings_search_desc_audio_preferred),
                technicalAliases = "audio track dubbing language default original",
                isQuickSuggestion = true
            )
            addPlaybackEntry(
                key = SettingsSearchKeys.PLAYBACK_AUDIO_SECONDARY,
                section = PlaybackSection.AUDIO,
                title = str(R.string.sub_secondary_lang),
                hiddenDescription = str(R.string.settings_search_desc_audio_secondary),
                technicalAliases = "backup secondary audio language"
            )
            if (ps.usesExoPlayerEngine) {
                addPlaybackEntry(
                    key = SettingsSearchKeys.PLAYBACK_AUDIO_SKIP_SILENCE,
                    section = PlaybackSection.AUDIO,
                    title = str(R.string.audio_skip_silence),
                    visibleSubtitle = str(R.string.audio_skip_silence_sub),
                    technicalAliases = "silence trim audio"
                )
                addPlaybackEntry(
                    key = SettingsSearchKeys.PLAYBACK_AUDIO_NIGHT_MODE,
                    section = PlaybackSection.AUDIO,
                    title = str(R.string.audio_night_mode),
                    visibleSubtitle = str(R.string.audio_night_mode_sub),
                    hiddenDescription = str(R.string.settings_search_desc_night_mode),
                    technicalAliases = "drc dynamic range compression dialogue boost loudness"
                )
            }
            addPlaybackEntry(
                key = SettingsSearchKeys.PLAYBACK_AUDIO_REMEMBER_DELAY,
                section = PlaybackSection.AUDIO,
                title = str(R.string.audio_remember_delay_per_device),
                visibleSubtitle = str(R.string.audio_remember_delay_per_device_sub),
                technicalAliases = "bluetooth lip sync audio offset delay ms"
            )
            if (ps.usesExoPlayerEngine) {
                addPlaybackEntry(
                    key = SettingsSearchKeys.PLAYBACK_AUDIO_DECODER_PRIORITY,
                    section = PlaybackSection.AUDIO,
                    title = str(R.string.audio_decoder_priority),
                    hiddenDescription = str(R.string.settings_search_desc_decoder_priority),
                    technicalAliases = "ffmpeg hardware software decoder codec"
                )
                addPlaybackEntry(
                    key = SettingsSearchKeys.PLAYBACK_AUDIO_DOWNMIX,
                    section = PlaybackSection.AUDIO,
                    title = str(R.string.audio_enable_downmix_title),
                    visibleSubtitle = str(R.string.audio_enable_downmix_subtitle),
                    technicalAliases = "stereo surround 5.1 7.1 downmix ffmpeg",
                    fallbackTargetKey = SettingsSearchKeys.PLAYBACK_AUDIO_DECODER_PRIORITY
                )
                if (ps.effectiveDownmixEnabled) {
                    addPlaybackEntry(
                        key = SettingsSearchKeys.PLAYBACK_AUDIO_CHANNELS,
                        section = PlaybackSection.AUDIO,
                        title = str(R.string.audio_number_of_channels),
                        hiddenDescription = str(R.string.settings_search_desc_audio_channels),
                        technicalAliases = "stereo 2.0 5.1 7.1 speaker layout"
                    )
                    addPlaybackEntry(
                        key = SettingsSearchKeys.PLAYBACK_AUDIO_MAINTAIN_ORIGINAL,
                        section = PlaybackSection.AUDIO,
                        title = str(R.string.audio_maintain_original_audio_on_downmix_title),
                        visibleSubtitle = str(R.string.audio_maintain_original_audio_on_downmix_subtitle)
                    )
                    addPlaybackEntry(
                        key = SettingsSearchKeys.PLAYBACK_AUDIO_LFE_LEVEL,
                        section = PlaybackSection.AUDIO,
                        title = str(R.string.audio_downmix_lfe_level),
                        visibleSubtitle = str(R.string.audio_downmix_lfe_level_sub),
                        technicalAliases = "bass subwoofer lfe downmix",
                        fallbackTargetKey = SettingsSearchKeys.PLAYBACK_AUDIO_CHANNELS
                    )
                }
                addPlaybackEntry(
                    key = SettingsSearchKeys.PLAYBACK_AUDIO_TUNNELED,
                    section = PlaybackSection.AUDIO,
                    title = str(R.string.audio_tunneled),
                    visibleSubtitle = str(R.string.audio_tunneled_sub),
                    hiddenDescription = str(R.string.settings_search_desc_tunneled),
                    technicalAliases = "tunneling hardware av sync exoplayer"
                )
                addPlaybackEntry(
                    key = SettingsSearchKeys.PLAYBACK_AUDIO_OPTICAL_AC3,
                    section = PlaybackSection.AUDIO,
                    title = str(R.string.audio_force_optical_passthrough),
                    visibleSubtitle = str(R.string.audio_force_optical_passthrough_sub),
                    hiddenDescription = str(R.string.settings_search_desc_optical_ac3),
                    technicalAliases = "spdif optical toslink dolby digital ac3 transcode",
                    fallbackTargetKey = SettingsSearchKeys.PLAYBACK_AUDIO_DECODER_PRIORITY
                )
            }

            // Subtitles section
            addPlaybackEntry(
                key = SettingsSearchKeys.PLAYBACK_SUB_PREFERRED,
                section = PlaybackSection.SUBTITLES,
                title = str(R.string.sub_preferred_lang),
                hiddenDescription = str(R.string.settings_search_desc_sub_preferred),
                technicalAliases = "subtitle captions cc language default",
                isQuickSuggestion = true
            )
            addPlaybackEntry(
                key = SettingsSearchKeys.PLAYBACK_SUB_SECONDARY,
                section = PlaybackSection.SUBTITLES,
                title = str(R.string.sub_secondary_lang),
                hiddenDescription = str(R.string.settings_search_desc_sub_secondary),
                technicalAliases = "backup secondary subtitle language"
            )
            addPlaybackEntry(
                key = SettingsSearchKeys.PLAYBACK_SUB_AUTO_SYNC,
                section = PlaybackSection.SUBTITLES,
                title = str(R.string.autosync_setting_title),
                visibleSubtitle = str(R.string.autosync_setting_description),
                hiddenDescription = str(R.string.settings_search_desc_auto_sync),
                technicalAliases = "subtitle timing offset auto sync align"
            )
            if (visibility.autoSyncEnabled) {
                addPlaybackEntry(
                    key = SettingsSearchKeys.PLAYBACK_SUB_AUTO_SYNC_TOLERANCE,
                    section = PlaybackSection.SUBTITLES,
                    title = str(R.string.autosync_tolerance_title),
                    visibleSubtitle = str(R.string.autosync_tolerance_description)
                )
                addPlaybackEntry(
                    key = SettingsSearchKeys.PLAYBACK_SUB_AUTO_SYNC_THOROUGH,
                    section = PlaybackSection.SUBTITLES,
                    title = str(R.string.autosync_thorough_title),
                    visibleSubtitle = str(R.string.autosync_thorough_description)
                )
            }
            addPlaybackEntry(
                key = SettingsSearchKeys.PLAYBACK_SUB_AUDIO_SYNC,
                section = PlaybackSection.SUBTITLES,
                title = str(R.string.audio_sync_setting_title),
                visibleSubtitle = str(R.string.audio_sync_setting_description),
                hiddenDescription = str(R.string.settings_search_desc_audio_sync),
                technicalAliases = "speech recognition asr audio subtitle sync dialogue",
                fallbackTargetKey = SettingsSearchKeys.PLAYBACK_SUB_AUTO_SYNC
            )
            if (visibility.autoSyncEnabled && visibility.audioSyncFallbackEnabled) {
                addPlaybackEntry(
                    key = SettingsSearchKeys.PLAYBACK_SUB_AUDIO_SYNC_MODEL,
                    section = PlaybackSection.SUBTITLES,
                    title = str(R.string.audio_sync_model_title, visibility.audioSyncModelSizeMb),
                    hiddenDescription = str(R.string.settings_search_desc_audio_sync_model),
                    technicalAliases = "speech model offline english asr download"
                )
                addPlaybackEntry(
                    key = SettingsSearchKeys.PLAYBACK_SUB_AUDIO_SYNC_SAMPLING,
                    section = PlaybackSection.SUBTITLES,
                    title = str(R.string.audio_sync_sampling_title),
                    visibleSubtitle = str(R.string.audio_sync_sampling_description)
                )
            }
            addPlaybackEntry(
                key = SettingsSearchKeys.PLAYBACK_SUB_FORCED,
                section = PlaybackSection.SUBTITLES,
                title = str(R.string.sub_use_forced_subtitles),
                visibleSubtitle = str(R.string.sub_use_forced_subtitles_desc),
                technicalAliases = "forced signs songs foreign parts"
            )
            addPlaybackEntry(
                key = SettingsSearchKeys.PLAYBACK_SUB_ONLY_PREFERRED,
                section = PlaybackSection.SUBTITLES,
                title = str(R.string.sub_show_only_preferred_languages),
                visibleSubtitle = str(R.string.sub_show_only_preferred_languages_desc),
                technicalAliases = "filter hide other subtitle languages",
                fallbackTargetKey = SettingsSearchKeys.PLAYBACK_SUB_PREFERRED
            )
            addPlaybackEntry(
                key = SettingsSearchKeys.PLAYBACK_SUB_STRIP_SDH,
                section = PlaybackSection.SUBTITLES,
                title = str(R.string.sub_strip_sdh),
                visibleSubtitle = str(R.string.sub_strip_sdh_desc),
                technicalAliases = "hearing impaired brackets sound effects sdh"
            )
            addPlaybackEntry(
                key = SettingsSearchKeys.PLAYBACK_SUB_APPEARANCE,
                section = PlaybackSection.SUBTITLES,
                title = str(R.string.sub_appearance),
                visibleSubtitle = str(R.string.sub_appearance_desc),
                hiddenDescription = str(R.string.settings_search_desc_sub_appearance),
                technicalAliases = "font size bold text color opacity background corner roundness outline stroke drop shadow vertical offset position subtitles",
                isQuickSuggestion = true
            )
            addPlaybackEntry(
                key = SettingsSearchKeys.PLAYBACK_SUB_HDR_STYLE,
                section = PlaybackSection.SUBTITLES,
                title = str(R.string.sub_hdr_style),
                visibleSubtitle = str(R.string.sub_hdr_style_sub),
                technicalAliases = "hdr dolby vision subtitle brightness color"
            )
            if (ps.subtitleStyle.hdrStyleEnabled) {
                addPlaybackEntry(
                    key = SettingsSearchKeys.PLAYBACK_SUB_HDR_COLOR,
                    section = PlaybackSection.SUBTITLES,
                    title = str(R.string.sub_hdr_text_color),
                    hiddenDescription = str(R.string.settings_search_desc_sub_hdr_color),
                    technicalAliases = "hdr subtitle color white yellow gray"
                )
                addPlaybackEntry(
                    key = SettingsSearchKeys.PLAYBACK_SUB_HDR_BRIGHTNESS,
                    section = PlaybackSection.SUBTITLES,
                    title = str(R.string.sub_hdr_brightness),
                    hiddenDescription = str(R.string.settings_search_desc_sub_hdr_brightness),
                    technicalAliases = "hdr subtitle brightness dim nits"
                )
                addPlaybackEntry(
                    key = SettingsSearchKeys.PLAYBACK_SUB_HDR_DIM_CONTROLS,
                    section = PlaybackSection.SUBTITLES,
                    title = str(R.string.sub_hdr_dim_player_controls),
                    visibleSubtitle = str(R.string.sub_hdr_dim_player_controls_sub)
                )
            }
            addPlaybackEntry(
                key = SettingsSearchKeys.PLAYBACK_SUB_LIBASS,
                section = PlaybackSection.SUBTITLES,
                title = str(R.string.sub_libass),
                visibleSubtitle = str(R.string.sub_libass_sub),
                hiddenDescription = str(R.string.settings_search_desc_libass),
                technicalAliases = "ass ssa anime styled subtitles libass"
            )
            if (ps.useLibass) {
                addPlaybackEntry(
                    key = SettingsSearchKeys.PLAYBACK_SUB_LIBASS_MODE,
                    section = PlaybackSection.SUBTITLES,
                    title = str(R.string.sub_libass_render_mode),
                    visibleSubtitle = str(R.string.sub_libass_render_mode_sub),
                    technicalAliases = "cues overlay libass render mode",
                    fallbackTargetKey = SettingsSearchKeys.PLAYBACK_SUB_LIBASS
                )
                addPlaybackEntry(
                    key = SettingsSearchKeys.PLAYBACK_SUB_LIBASS_SCALE,
                    section = PlaybackSection.SUBTITLES,
                    title = str(R.string.sub_libass_render_scale),
                    visibleSubtitle = str(R.string.sub_libass_render_scale_sub),
                    technicalAliases = "libass resolution sharpness performance"
                )
            }

            // Video section
            addPlaybackEntry(
                key = SettingsSearchKeys.PLAYBACK_VIDEO_AFR,
                section = PlaybackSection.VIDEO,
                title = str(R.string.playback_afr_mode),
                hiddenDescription = str(R.string.settings_search_desc_afr),
                technicalAliases = "afr auto frame rate 24p 23.976 match refresh rate hz judder",
                isQuickSuggestion = true
            )
            addPlaybackEntry(
                key = SettingsSearchKeys.PLAYBACK_VIDEO_RES_MATCH,
                section = PlaybackSection.VIDEO,
                title = str(R.string.playback_resolution_matching),
                visibleSubtitle = str(R.string.playback_resolution_matching_sub),
                technicalAliases = "auto resolution upscaling display mode 4k 1080p"
            )
            if (ps.usesExoPlayerEngine) {
                addPlaybackEntry(
                    key = SettingsSearchKeys.PLAYBACK_VIDEO_DV7,
                    section = PlaybackSection.VIDEO,
                    title = str(R.string.dv7_handling_title),
                    hiddenDescription = str(R.string.settings_search_desc_dv7),
                    technicalAliases = "dolby vision profile 7 dv7 dv8.1 libdovi fel hevc fallback",
                    isQuickSuggestion = true
                )
                addPlaybackEntry(
                    key = SettingsSearchKeys.PLAYBACK_VIDEO_DV7_PRESERVE,
                    section = PlaybackSection.VIDEO,
                    title = str(R.string.audio_dv7_preserve_mapping_title),
                    visibleSubtitle = str(R.string.audio_dv7_preserve_mapping_sub),
                    technicalAliases = "rpu tone mapping dv7 dv8.1",
                    fallbackTargetKey = SettingsSearchKeys.PLAYBACK_VIDEO_DV7
                )
                addPlaybackEntry(
                    key = SettingsSearchKeys.PLAYBACK_VIDEO_DV5,
                    section = PlaybackSection.VIDEO,
                    title = str(R.string.audio_dv5_to_dv81_title),
                    visibleSubtitle = str(R.string.audio_dv5_to_dv81_sub),
                    technicalAliases = "dolby vision profile 5 dv5 hdr10",
                    fallbackTargetKey = SettingsSearchKeys.PLAYBACK_VIDEO_DV7
                )
                addPlaybackEntry(
                    key = SettingsSearchKeys.PLAYBACK_VIDEO_L5,
                    section = PlaybackSection.VIDEO,
                    title = str(R.string.audio_zero_dovi_l5_title),
                    visibleSubtitle = str(R.string.audio_zero_dovi_l5_sub),
                    technicalAliases = "letterbox black bars active area l5 dolby vision"
                )
                addPlaybackEntry(
                    key = SettingsSearchKeys.PLAYBACK_VIDEO_STRIP_HDR10PLUS,
                    section = PlaybackSection.VIDEO,
                    title = str(R.string.audio_strip_hdr10plus_title),
                    visibleSubtitle = str(R.string.audio_strip_hdr10plus_sub),
                    technicalAliases = "hdr10+ hdr10plus sei dynamic metadata"
                )
                addPlaybackEntry(
                    key = SettingsSearchKeys.PLAYBACK_VIDEO_TRUE_BLACK,
                    section = PlaybackSection.VIDEO,
                    title = str(R.string.playback_true_black_letterbox),
                    visibleSubtitle = str(R.string.playback_true_black_letterbox_sub),
                    technicalAliases = "letterbox black bars gray line hdr oled"
                )
            }
            if (ps.usesMpvEngine) {
                addPlaybackEntry(
                    key = SettingsSearchKeys.PLAYBACK_VIDEO_MPV_HWDEC,
                    section = PlaybackSection.VIDEO,
                    title = str(R.string.audio_mpv_hwdec_title),
                    hiddenDescription = str(R.string.settings_search_desc_mpv_hwdec),
                    technicalAliases = "mpv hardware decoding mediacodec copy auto"
                )
                addPlaybackEntry(
                    key = SettingsSearchKeys.PLAYBACK_VIDEO_MPV_HI10P,
                    section = PlaybackSection.VIDEO,
                    title = str(R.string.audio_mpv_hi10p_gnext_sw_title),
                    visibleSubtitle = str(R.string.audio_mpv_hi10p_gnext_sw_subtitle),
                    technicalAliases = "h264 10bit anime hi10p software decoding mpv"
                )
            }

            // Buffer & Network section (only when ExoPlayer engine is active)
            if (PlaybackSection.BUFFER_NETWORK in visiblePlaybackSections) {
                addPlaybackEntry(
                    key = SettingsSearchKeys.PLAYBACK_BUF_NATIVE_MEMORY,
                    section = PlaybackSection.BUFFER_NETWORK,
                    title = str(R.string.playback_net_nuvio_performance_mode),
                    visibleSubtitle = str(R.string.playback_net_nuvio_performance_mode_sub),
                    hiddenDescription = str(R.string.settings_search_desc_buffer_network),
                    technicalAliases = "native memory off heap allocator performance exoplayer"
                )
                addPlaybackEntry(
                    key = SettingsSearchKeys.PLAYBACK_BUF_CUSTOM,
                    section = PlaybackSection.BUFFER_NETWORK,
                    title = str(R.string.playback_buffer_custom),
                    visibleSubtitle = str(R.string.playback_buffer_custom_sub),
                    hiddenDescription = str(R.string.settings_search_desc_buffer_network),
                    technicalAliases = "buffering cache stuttering media3 buffer"
                )
                if (ps.bufferEngineEnabled) {
                    addPlaybackEntry(
                        key = SettingsSearchKeys.PLAYBACK_BUF_MIN,
                        section = PlaybackSection.BUFFER_NETWORK,
                        title = str(R.string.playback_buffer_min),
                        visibleSubtitle = str(R.string.playback_buffer_min_sub)
                    )
                    addPlaybackEntry(
                        key = SettingsSearchKeys.PLAYBACK_BUF_MAX,
                        section = PlaybackSection.BUFFER_NETWORK,
                        title = str(R.string.playback_buffer_max),
                        visibleSubtitle = str(R.string.playback_buffer_max_sub)
                    )
                    addPlaybackEntry(
                        key = SettingsSearchKeys.PLAYBACK_BUF_INITIAL,
                        section = PlaybackSection.BUFFER_NETWORK,
                        title = str(R.string.playback_buffer_initial),
                        visibleSubtitle = str(R.string.playback_buffer_initial_sub)
                    )
                    addPlaybackEntry(
                        key = SettingsSearchKeys.PLAYBACK_BUF_REBUFFER,
                        section = PlaybackSection.BUFFER_NETWORK,
                        title = str(R.string.playback_buffer_after_rebuffer),
                        visibleSubtitle = str(R.string.playback_buffer_after_rebuffer_sub)
                    )
                    addPlaybackEntry(
                        key = SettingsSearchKeys.PLAYBACK_BUF_BACK,
                        section = PlaybackSection.BUFFER_NETWORK,
                        title = str(R.string.playback_buffer_back),
                        visibleSubtitle = str(R.string.playback_buffer_back_sub)
                    )
                    addPlaybackEntry(
                        key = SettingsSearchKeys.PLAYBACK_BUF_MANAGED,
                        section = PlaybackSection.BUFFER_NETWORK,
                        title = str(R.string.playback_buffer_managed),
                        visibleSubtitle = str(R.string.playback_buffer_managed_sub)
                    )
                    addPlaybackEntry(
                        key = SettingsSearchKeys.PLAYBACK_BUF_TARGET,
                        section = PlaybackSection.BUFFER_NETWORK,
                        title = str(R.string.playback_buffer_target),
                        visibleSubtitle = str(R.string.playback_buffer_target_sub),
                        fallbackTargetKey = SettingsSearchKeys.PLAYBACK_BUF_MANAGED
                    )
                    addPlaybackEntry(
                        key = SettingsSearchKeys.PLAYBACK_BUF_ALLOW_LARGE,
                        section = PlaybackSection.BUFFER_NETWORK,
                        title = str(R.string.playback_buffer_allow_large),
                        visibleSubtitle = str(R.string.playback_buffer_allow_large_sub),
                        fallbackTargetKey = SettingsSearchKeys.PLAYBACK_BUF_MANAGED
                    )
                }
                addPlaybackEntry(
                    key = SettingsSearchKeys.PLAYBACK_CACHE_VOD,
                    section = PlaybackSection.BUFFER_NETWORK,
                    title = str(R.string.playback_cache_vod),
                    visibleSubtitle = str(R.string.playback_cache_vod_sub),
                    technicalAliases = "disk cache progressive vod seek"
                )
                if (ps.vodCacheEnabled) {
                    addPlaybackEntry(
                        key = SettingsSearchKeys.PLAYBACK_CACHE_AUTO_SIZE,
                        section = PlaybackSection.BUFFER_NETWORK,
                        title = str(R.string.playback_cache_auto_size),
                        visibleSubtitle = str(R.string.playback_cache_auto_size_sub)
                    )
                    if (ps.vodCacheSizeMode != VodCacheSizeMode.AUTO) {
                        addPlaybackEntry(
                            key = SettingsSearchKeys.PLAYBACK_CACHE_VOD_SIZE,
                            section = PlaybackSection.BUFFER_NETWORK,
                            title = str(R.string.playback_cache_vod_size),
                            visibleSubtitle = str(R.string.playback_cache_vod_size_sub)
                        )
                    }
                }
                addPlaybackEntry(
                    key = SettingsSearchKeys.PLAYBACK_NET_CUSTOM,
                    section = PlaybackSection.BUFFER_NETWORK,
                    title = str(R.string.playback_net_custom),
                    visibleSubtitle = str(R.string.playback_net_custom_sub),
                    technicalAliases = "multi connection download speed buffering"
                )
                if (ps.parallelNetworkEnabled) {
                    addPlaybackEntry(
                        key = SettingsSearchKeys.PLAYBACK_NET_PARALLEL,
                        section = PlaybackSection.BUFFER_NETWORK,
                        title = str(R.string.playback_net_parallel),
                        visibleSubtitle = str(R.string.playback_net_parallel_sub)
                    )
                    if (ps.useParallelConnections) {
                        addPlaybackEntry(
                            key = SettingsSearchKeys.PLAYBACK_NET_CONNECTIONS,
                            section = PlaybackSection.BUFFER_NETWORK,
                            title = str(R.string.playback_net_connection_count),
                            visibleSubtitle = str(R.string.playback_net_connection_count_sub)
                        )
                        addPlaybackEntry(
                            key = SettingsSearchKeys.PLAYBACK_NET_CHUNK_SIZE,
                            section = PlaybackSection.BUFFER_NETWORK,
                            title = str(R.string.playback_net_chunk_size),
                            visibleSubtitle = str(R.string.playback_net_chunk_size_sub)
                        )
                    }
                }
            }

            // P2P section
            addPlaybackEntry(
                key = SettingsSearchKeys.PLAYBACK_P2P_ENABLE,
                section = PlaybackSection.P2P,
                title = str(R.string.p2p_consent_enable),
                hiddenDescription = str(R.string.settings_search_desc_p2p_enable),
                technicalAliases = "torrent magnet peer to peer torrserver"
            )
            addPlaybackEntry(
                key = SettingsSearchKeys.PLAYBACK_P2P_HIDE_STATS,
                section = PlaybackSection.P2P,
                title = str(R.string.settings_p2p_hide_stats_title),
                visibleSubtitle = str(R.string.settings_p2p_hide_stats_subtitle)
            )
            addPlaybackEntry(
                key = SettingsSearchKeys.PLAYBACK_P2P_PROFILE,
                section = PlaybackSection.P2P,
                title = str(R.string.settings_p2p_profile_title),
                hiddenDescription = str(R.string.settings_search_desc_p2p_profile),
                technicalAliases = "torrent speed bandwidth balanced aggressive low memory"
            )
            addPlaybackEntry(
                key = SettingsSearchKeys.PLAYBACK_P2P_CACHE_SIZE,
                section = PlaybackSection.P2P,
                title = str(R.string.settings_p2p_cache_size_title),
                visibleSubtitle = str(R.string.settings_p2p_cache_size_description)
            )
            addPlaybackEntry(
                key = SettingsSearchKeys.PLAYBACK_P2P_CLEAR_CACHE,
                section = PlaybackSection.P2P,
                title = str(R.string.settings_p2p_clear_cache_title),
                hiddenDescription = str(R.string.settings_search_desc_p2p_clear_cache),
                technicalAliases = "delete free space torrent cache"
            )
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
            hiddenDescription: String = "",
            technicalAliases: String = "",
            fallbackTargetKey: String? = null,
            lazyItemKey: String? = null
        ) {
            addEntry(
                key = key,
                title = title,
                visibleSubtitle = visibleSubtitle,
                hiddenDescription = hiddenDescription,
                technicalAliases = technicalAliases,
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
            hiddenDescription = str(R.string.settings_search_desc_debrid_hub),
            technicalAliases = "torbox premiumize real debrid rd tb pm cache streams",
            categoryLabel = categoryLabel,
            icon = Icons.Default.CloudDownload,
            target = SettingsSearchTarget.CategoryItem(
                category = SettingsCategory.INTEGRATION,
                integrationSection = IntegrationSettingsSection.Debrid
            ),
            isQuickSuggestion = true
        )
        addDebridEntry(
            key = SettingsSearchKeys.DEBRID_CLOUD_LIBRARY,
            title = str(R.string.debrid_cloud_library),
            visibleSubtitle = str(R.string.debrid_cloud_library_description),
            technicalAliases = "torbox premiumize cloud files",
            fallbackTargetKey = firstProviderKey,
            lazyItemKey = "debrid_cloud_library"
        )
        addDebridEntry(
            key = SettingsSearchKeys.DEBRID_ENABLED,
            title = str(R.string.debrid_enable_title),
            visibleSubtitle = str(R.string.debrid_enable_subtitle),
            fallbackTargetKey = firstProviderKey,
            lazyItemKey = "debrid_enabled"
        )
        if (visibility.debridCanResolvePlayableLinks && visibility.debridHasMultipleResolvers) {
            addDebridEntry(
                key = SettingsSearchKeys.DEBRID_RESOLVE_WITH,
                title = str(R.string.debrid_resolve_with),
                visibleSubtitle = str(R.string.debrid_resolve_with_description),
                lazyItemKey = "debrid_resolve_with"
            )
        }
        DebridProviders.visible().forEach { provider ->
            addDebridEntry(
                key = SettingsSearchKeys.debridProvider(provider.id),
                title = provider.displayName,
                hiddenDescription = str(R.string.settings_search_desc_debrid_provider),
                technicalAliases = "debrid account api key authorize ${provider.shortName}",
                lazyItemKey = "debrid_${provider.id}_api_key"
            )
        }
        if (visibility.debridCanResolvePlayableLinks) {
            addDebridEntry(
                key = SettingsSearchKeys.DEBRID_PREPARE_LINKS,
                title = str(R.string.debrid_prepare_instant_playback),
                visibleSubtitle = str(R.string.debrid_prepare_instant_playback_description),
                lazyItemKey = "debrid_prepare_links"
            )
            if (visibility.debridInstantPlaybackLimit > 0) {
                addDebridEntry(
                    key = SettingsSearchKeys.DEBRID_PREPARE_COUNT,
                    title = str(R.string.debrid_prepare_stream_count),
                    hiddenDescription = str(R.string.settings_search_desc_debrid_prepare_count),
                    lazyItemKey = "debrid_prepare_count"
                )
            }
        }
        addDebridEntry(
            key = SettingsSearchKeys.DEBRID_FORMATTER,
            title = str(R.string.debrid_formatter_title),
            visibleSubtitle = str(R.string.debrid_formatter_subtitle),
            technicalAliases = "templates web editor stream format",
            lazyItemKey = "debrid_formatter"
        )
        addDebridEntry(
            key = SettingsSearchKeys.DEBRID_FORMAT_SERVERS,
            title = str(R.string.debrid_format_server_results),
            visibleSubtitle = str(R.string.debrid_format_server_results_description),
            lazyItemKey = "debrid_format_server_results"
        )
        addDebridEntry(
            key = SettingsSearchKeys.DEBRID_FORMATTER_RESET,
            title = str(R.string.debrid_formatter_reset_title),
            visibleSubtitle = str(R.string.debrid_formatter_reset_subtitle),
            lazyItemKey = "debrid_formatter_reset"
        )
        if (visibility.debridCanResolvePlayableLinks) {
            addDebridEntry(
                key = SettingsSearchKeys.DEBRID_MAX_RESULTS,
                title = str(R.string.debrid_stream_max_results_title),
                visibleSubtitle = str(R.string.debrid_stream_max_results_subtitle),
                lazyItemKey = "debrid_max_results"
            )
            addDebridEntry(
                key = SettingsSearchKeys.DEBRID_SORT_MODE,
                title = str(R.string.debrid_stream_sort_title),
                visibleSubtitle = str(R.string.debrid_stream_sort_subtitle),
                lazyItemKey = "debrid_sort_mode"
            )
            addDebridEntry(
                key = SettingsSearchKeys.DEBRID_PER_RES_LIMIT,
                title = str(R.string.debrid_stream_per_resolution_limit_title),
                visibleSubtitle = str(R.string.debrid_stream_per_resolution_limit_subtitle),
                lazyItemKey = "debrid_per_resolution_limit"
            )
            addDebridEntry(
                key = SettingsSearchKeys.DEBRID_PER_QUALITY_LIMIT,
                title = str(R.string.debrid_stream_per_quality_limit_title),
                visibleSubtitle = str(R.string.debrid_stream_per_quality_limit_subtitle),
                lazyItemKey = "debrid_per_quality_limit"
            )
            addDebridEntry(
                key = SettingsSearchKeys.DEBRID_SIZE_RANGE,
                title = str(R.string.debrid_stream_size_range_title),
                visibleSubtitle = str(R.string.debrid_stream_size_range_subtitle),
                lazyItemKey = "debrid_size_range"
            )
            debridRuleCatalogSpecs().forEach { rule ->
                addDebridEntry(
                    key = SettingsSearchKeys.debridRule(rule.pickerName),
                    title = str(rule.titleRes),
                    visibleSubtitle = str(rule.subtitleRes),
                    hiddenDescription = str(R.string.settings_search_desc_debrid_rules),
                    technicalAliases = rule.aliases,
                    lazyItemKey = "debrid_rule_${rule.pickerName}"
                )
            }
        }

        // Usenet
        val usenetTitle = str(R.string.usenet_title)
        fun addUsenetEntry(
            key: String,
            title: String,
            visibleSubtitle: String = "",
            hiddenDescription: String = "",
            technicalAliases: String = "",
            usenetSection: UsenetSettingsSection? = null,
            lazyItemKey: String = "usenet_sources"
        ) {
            addEntry(
                key = key,
                title = title,
                visibleSubtitle = visibleSubtitle,
                hiddenDescription = hiddenDescription,
                technicalAliases = technicalAliases,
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
            hiddenDescription = str(R.string.settings_search_desc_usenet_hub),
            technicalAliases = "nzb newznab nntp sabnzbd prowlarr nzbhydra",
            categoryLabel = categoryLabel,
            icon = Icons.Default.Dns,
            target = SettingsSearchTarget.CategoryItem(
                category = SettingsCategory.INTEGRATION,
                integrationSection = IntegrationSettingsSection.Usenet
            )
        )
        addUsenetEntry(
            key = SettingsSearchKeys.USENET_BUILTIN_ENABLED,
            title = str(R.string.usenet_builtin_enabled),
            visibleSubtitle = str(R.string.usenet_builtin_description),
            technicalAliases = "nzb built-in indexers providers usenet"
        )
        addUsenetEntry(
            key = SettingsSearchKeys.USENET_PHONE_SETUP,
            title = str(R.string.usenet_phone_setup),
            visibleSubtitle = str(R.string.usenet_phone_setup_description),
            technicalAliases = "qr web phone setup usenet"
        )
        addUsenetEntry(
            key = SettingsSearchKeys.USENET_ADD_PROVIDER,
            title = str(R.string.usenet_add_provider),
            visibleSubtitle = str(R.string.usenet_provider_priority_hint),
            hiddenDescription = str(R.string.settings_search_desc_usenet_add_provider),
            technicalAliases = "nntp newsgroup server host port tls ssl",
            usenetSection = UsenetSettingsSection.PROVIDERS
        )
        addUsenetEntry(
            key = SettingsSearchKeys.USENET_ADD_INDEXER,
            title = str(R.string.usenet_add_indexer),
            visibleSubtitle = str(R.string.usenet_indexer_hint),
            hiddenDescription = str(R.string.settings_search_desc_usenet_indexers),
            technicalAliases = "newznab prowlarr nzbhydra api key indexer",
            usenetSection = UsenetSettingsSection.INDEXERS
        )
        addUsenetEntry(
            key = SettingsSearchKeys.USENET_INDEXER_FALLBACK,
            title = str(R.string.usenet_indexer_fallback),
            visibleSubtitle = str(R.string.usenet_indexer_fallback_description),
            usenetSection = UsenetSettingsSection.INDEXERS
        )
        addUsenetEntry(
            key = SettingsSearchKeys.USENET_HIDE_DUPLICATES,
            title = str(R.string.usenet_hide_duplicates),
            visibleSubtitle = str(R.string.usenet_hide_duplicates_description),
            usenetSection = UsenetSettingsSection.INDEXERS
        )
        addUsenetEntry(
            key = SettingsSearchKeys.USENET_CUSTOM_ADDON_NAME,
            title = str(R.string.usenet_custom_addon_name),
            visibleSubtitle = str(R.string.usenet_custom_addon_name_hint),
            usenetSection = UsenetSettingsSection.SEARCH
        )
        addUsenetEntry(
            key = SettingsSearchKeys.USENET_ADDON_NAME_FORMAT,
            title = str(R.string.usenet_addon_name_format),
            hiddenDescription = str(R.string.settings_search_desc_usenet_search),
            usenetSection = UsenetSettingsSection.SEARCH
        )
        addUsenetEntry(
            key = SettingsSearchKeys.USENET_FILTERS,
            title = str(R.string.usenet_filters),
            visibleSubtitle = str(R.string.usenet_filters_hint),
            usenetSection = UsenetSettingsSection.SEARCH
        )
        addUsenetEntry(
            key = SettingsSearchKeys.USENET_SORT_PRIORITY,
            title = str(R.string.usenet_sort_priority),
            visibleSubtitle = str(R.string.usenet_sort_priority_hint),
            hiddenDescription = str(R.string.settings_search_desc_usenet_sort_results),
            usenetSection = UsenetSettingsSection.SEARCH
        )
        addUsenetEntry(
            key = SettingsSearchKeys.USENET_RANKING_PHONE,
            title = str(R.string.usenet_ranking_phone),
            visibleSubtitle = str(R.string.usenet_ranking_phone_desc),
            usenetSection = UsenetSettingsSection.SEARCH
        )
        addUsenetEntry(
            key = SettingsSearchKeys.USENET_RESULT_LIMIT,
            title = str(R.string.usenet_result_limit),
            visibleSubtitle = str(R.string.usenet_result_limit_description),
            usenetSection = UsenetSettingsSection.SEARCH
        )
        addUsenetEntry(
            key = SettingsSearchKeys.USENET_INDEXER_LIMIT,
            title = str(R.string.usenet_indexer_results),
            visibleSubtitle = str(R.string.usenet_indexer_results_description),
            usenetSection = UsenetSettingsSection.SEARCH
        )
        addUsenetEntry(
            key = SettingsSearchKeys.USENET_PROGRESSIVE_RESULTS,
            title = str(R.string.usenet_progressive_results),
            visibleSubtitle = str(R.string.usenet_progressive_results_description),
            usenetSection = UsenetSettingsSection.SEARCH
        )
        addUsenetEntry(
            key = SettingsSearchKeys.USENET_AVAILABLE_FIRST,
            title = str(R.string.usenet_available_first),
            visibleSubtitle = str(R.string.usenet_available_first_description),
            usenetSection = UsenetSettingsSection.SEARCH
        )
        addUsenetEntry(
            key = SettingsSearchKeys.USENET_STREAM_FORMATTER,
            title = str(R.string.usenet_stream_formatter),
            visibleSubtitle = str(R.string.usenet_stream_formatter_description),
            usenetSection = UsenetSettingsSection.SEARCH
        )
        addUsenetEntry(
            key = SettingsSearchKeys.USENET_SHOW_RELEASE_NAMES,
            title = str(R.string.usenet_show_release_names),
            visibleSubtitle = str(R.string.usenet_show_release_names_description),
            usenetSection = UsenetSettingsSection.SEARCH
        )
        // Usenet Playback section
        addUsenetEntry(
            key = SettingsSearchKeys.USENET_SELF_HOSTED,
            title = str(R.string.usenet_self_hosted),
            visibleSubtitle = str(R.string.usenet_self_hosted_description),
            usenetSection = UsenetSettingsSection.PLAYBACK,
            lazyItemKey = "usenet_settings"
        )
        addUsenetEntry(
            key = SettingsSearchKeys.USENET_SEARCH_UA,
            title = str(R.string.usenet_search_user_agent),
            visibleSubtitle = str(R.string.usenet_search_user_agent_description),
            usenetSection = UsenetSettingsSection.PLAYBACK,
            lazyItemKey = "usenet_settings"
        )
        addUsenetEntry(
            key = SettingsSearchKeys.USENET_DOWNLOAD_UA,
            title = str(R.string.usenet_download_user_agent),
            visibleSubtitle = str(R.string.usenet_download_user_agent_description),
            usenetSection = UsenetSettingsSection.PLAYBACK,
            lazyItemKey = "usenet_settings"
        )
        addUsenetEntry(
            key = SettingsSearchKeys.USENET_FALLBACK,
            title = str(R.string.usenet_fallback),
            visibleSubtitle = str(R.string.usenet_fallback_description),
            usenetSection = UsenetSettingsSection.PLAYBACK,
            lazyItemKey = "usenet_settings"
        )
        addUsenetEntry(
            key = SettingsSearchKeys.USENET_FALLBACK_ATTEMPTS,
            title = str(R.string.usenet_fallback_max_attempts),
            visibleSubtitle = str(R.string.usenet_fallback_max_attempts_description),
            usenetSection = UsenetSettingsSection.PLAYBACK,
            lazyItemKey = "usenet_settings"
        )
        addUsenetEntry(
            key = SettingsSearchKeys.USENET_HOLE_FILLING,
            title = str(R.string.usenet_hole_filling),
            visibleSubtitle = str(R.string.usenet_hole_filling_description),
            usenetSection = UsenetSettingsSection.PLAYBACK,
            lazyItemKey = "usenet_settings"
        )
        if (visibility.usenetHoleFilling) {
            addUsenetEntry(
                key = SettingsSearchKeys.USENET_MAX_MISSING,
                title = str(R.string.usenet_max_missing_articles),
                visibleSubtitle = str(R.string.usenet_max_missing_articles_description),
                usenetSection = UsenetSettingsSection.PLAYBACK,
                lazyItemKey = "usenet_settings"
            )
            addUsenetEntry(
                key = SettingsSearchKeys.USENET_MAX_CONSECUTIVE,
                title = str(R.string.usenet_max_consecutive_missing),
                visibleSubtitle = str(R.string.usenet_max_consecutive_missing_description),
                usenetSection = UsenetSettingsSection.PLAYBACK,
                lazyItemKey = "usenet_settings"
            )
        }
        addUsenetEntry(
            key = SettingsSearchKeys.USENET_PREFETCH,
            title = str(R.string.usenet_prefetch_results),
            visibleSubtitle = str(R.string.usenet_prefetch_results_description),
            usenetSection = UsenetSettingsSection.PLAYBACK,
            lazyItemKey = "usenet_settings"
        )
        addUsenetEntry(
            key = SettingsSearchKeys.USENET_CACHE_NZB,
            title = str(R.string.usenet_cache_nzb),
            visibleSubtitle = str(R.string.usenet_cache_nzb_description),
            usenetSection = UsenetSettingsSection.PLAYBACK,
            lazyItemKey = "usenet_settings"
        )
        addUsenetEntry(
            key = SettingsSearchKeys.USENET_FAST_MKV,
            title = str(R.string.usenet_fast_mkv),
            visibleSubtitle = str(R.string.usenet_fast_mkv_description),
            usenetSection = UsenetSettingsSection.PLAYBACK,
            lazyItemKey = "usenet_settings"
        )
        addUsenetEntry(
            key = SettingsSearchKeys.USENET_FAST_NZB,
            title = str(R.string.usenet_fast_nzb),
            visibleSubtitle = str(R.string.usenet_fast_nzb_description),
            usenetSection = UsenetSettingsSection.PLAYBACK,
            lazyItemKey = "usenet_settings"
        )
        addUsenetEntry(
            key = SettingsSearchKeys.USENET_PREWARM,
            title = str(R.string.usenet_prewarm),
            visibleSubtitle = str(R.string.usenet_prewarm_description),
            usenetSection = UsenetSettingsSection.PLAYBACK,
            lazyItemKey = "usenet_settings"
        )
        addUsenetEntry(
            key = SettingsSearchKeys.USENET_PROFILE,
            title = str(R.string.usenet_profile),
            visibleSubtitle = str(R.string.usenet_profile_description),
            usenetSection = UsenetSettingsSection.PLAYBACK,
            lazyItemKey = "usenet_settings"
        )
        addUsenetEntry(
            key = SettingsSearchKeys.USENET_READ_AHEAD,
            title = str(R.string.usenet_read_ahead),
            visibleSubtitle = str(R.string.usenet_read_ahead_description),
            usenetSection = UsenetSettingsSection.PLAYBACK,
            lazyItemKey = "usenet_settings"
        )
        addUsenetEntry(
            key = SettingsSearchKeys.USENET_CONNECTIONS,
            title = str(R.string.usenet_connections),
            visibleSubtitle = str(R.string.usenet_connections_description),
            hiddenDescription = str(R.string.settings_search_desc_usenet_playback),
            usenetSection = UsenetSettingsSection.PLAYBACK,
            lazyItemKey = "usenet_settings"
        )
        addUsenetEntry(
            key = SettingsSearchKeys.USENET_DIAGNOSTICS,
            title = str(UsenetSettingsSection.DIAGNOSTICS.title),
            visibleSubtitle = str(UsenetSettingsSection.DIAGNOSTICS.description),
            hiddenDescription = str(R.string.settings_search_desc_usenet_diagnostics),
            usenetSection = UsenetSettingsSection.DIAGNOSTICS,
            lazyItemKey = "usenet_diagnostics"
        )

        // TMDB
        val tmdbTitle = "TMDB"
        fun addTmdbEntry(
            key: String,
            titleRes: Int,
            subtitleRes: Int,
            lazyItemKey: String,
            aliases: String = ""
        ) {
            addEntry(
                key = key,
                title = str(titleRes),
                visibleSubtitle = str(subtitleRes),
                technicalAliases = "tmdb $aliases",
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
            hiddenDescription = str(R.string.settings_search_desc_tmdb_hub),
            technicalAliases = "the movie database metadata artwork cast episodes",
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
        addTmdbEntry(SettingsSearchKeys.TMDB_LANGUAGE, R.string.tmdb_language_title, R.string.tmdb_language_subtitle, "tmdb_language", "metadata language")
        addTmdbEntry(SettingsSearchKeys.TMDB_ARTWORK, R.string.tmdb_artwork_title, R.string.tmdb_artwork_subtitle, "tmdb_artwork", "logo backdrop")
        addTmdbEntry(SettingsSearchKeys.TMDB_BASIC_INFO, R.string.tmdb_basic_info_title, R.string.tmdb_basic_info_subtitle, "tmdb_basic_info")
        addTmdbEntry(SettingsSearchKeys.TMDB_DETAILS, R.string.tmdb_details_title, R.string.tmdb_details_subtitle, "tmdb_details")
        addTmdbEntry(SettingsSearchKeys.TMDB_CREDITS, R.string.tmdb_credits_title, R.string.tmdb_credits_subtitle, "tmdb_credits", "cast actors director")
        addTmdbEntry(SettingsSearchKeys.TMDB_PRODUCTIONS, R.string.tmdb_productions_title, R.string.tmdb_productions_subtitle, "tmdb_productions")
        addTmdbEntry(SettingsSearchKeys.TMDB_NETWORKS, R.string.tmdb_networks_title, R.string.tmdb_networks_subtitle, "tmdb_networks")
        addTmdbEntry(SettingsSearchKeys.TMDB_EPISODES, R.string.tmdb_episodes_title, R.string.tmdb_episodes_subtitle, "tmdb_episodes")
        addTmdbEntry(SettingsSearchKeys.TMDB_SEASON_POSTERS, R.string.tmdb_season_posters_title, R.string.tmdb_season_posters_subtitle, "tmdb_season_posters")
        if (visibility.inAppTrailerPlaybackEnabled) {
            addTmdbEntry(SettingsSearchKeys.TMDB_TRAILERS, R.string.tmdb_trailers_title, R.string.tmdb_trailers_subtitle, "tmdb_trailers")
        }
        addTmdbEntry(SettingsSearchKeys.TMDB_MORE_LIKE_THIS, R.string.tmdb_more_like_this_title, R.string.tmdb_more_like_this_subtitle, "tmdb_more_like_this", "recommendations")
        addTmdbEntry(SettingsSearchKeys.TMDB_COLLECTIONS, R.string.tmdb_collections_title, R.string.tmdb_collections_subtitle, "tmdb_collections")

        // MDBList
        val mdbTitle = str(R.string.mdblist_title)
        addEntry(
            key = SettingsSearchKeys.INTEGRATION_HUB_MDBLIST,
            title = mdbTitle,
            visibleSubtitle = str(R.string.settings_mdblist_subtitle),
            hiddenDescription = str(R.string.settings_search_desc_mdblist_hub),
            technicalAliases = "ratings rotten tomatoes metacritic imdb letterboxd mal audience score",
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
            technicalAliases = "mdblist ratings",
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
            technicalAliases = "mdblist api key token",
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
            technicalAliases = "mdblist hero carousel ratings",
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
                hiddenDescription = str(R.string.settings_search_desc_mdblist_provider_row),
                technicalAliases = "mdblist rating score provider $provider",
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
            hiddenDescription = str(R.string.settings_search_desc_animeskip_hub),
            technicalAliases = "anime opening ending op ed skip timestamps",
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
            technicalAliases = "anime skip op ed",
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
            technicalAliases = "anime skip client id key",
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
            hiddenDescription: String = "",
            technicalAliases: String = "",
            sectionLabel: String,
            lazyItemKey: String,
            fallbackTargetKey: String? = null,
            isQuickSuggestion: Boolean = false
        ) {
            addEntry(
                key = key,
                title = title,
                visibleSubtitle = visibleSubtitle,
                hiddenDescription = hiddenDescription,
                technicalAliases = technicalAliases,
                categoryLabel = categoryLabel,
                sectionLabel = sectionLabel,
                icon = Icons.Default.Sync,
                target = SettingsSearchTarget.CategoryItem(
                    category = SettingsCategory.TRACKING,
                    targetKey = key,
                    fallbackTargetKey = fallbackTargetKey,
                    lazyItemKey = lazyItemKey
                ),
                isQuickSuggestion = isQuickSuggestion
            )
        }

        addTrackingEntry(
            key = SettingsSearchKeys.TRACKING_TRAKT,
            title = str(R.string.trakt_name),
            hiddenDescription = str(R.string.settings_search_desc_trakt),
            technicalAliases = "trakt scrobble sync watchlist history",
            sectionLabel = accountsSection,
            lazyItemKey = "tracking_accounts",
            isQuickSuggestion = true
        )
        addTrackingEntry(
            key = SettingsSearchKeys.TRACKING_SIMKL,
            title = str(R.string.simkl_name),
            hiddenDescription = str(R.string.settings_search_desc_simkl),
            technicalAliases = "simkl anime scrobble sync watchlist",
            sectionLabel = accountsSection,
            lazyItemKey = "tracking_accounts"
        )
        addTrackingEntry(
            key = SettingsSearchKeys.TRACKING_MDBLIST,
            title = str(R.string.mdblist_name),
            hiddenDescription = str(R.string.settings_search_desc_tracking_mdblist),
            technicalAliases = "mdblist account lists sync",
            sectionLabel = accountsSection,
            lazyItemKey = "tracking_accounts"
        )
        addTrackingEntry(
            key = SettingsSearchKeys.TRACKING_LIBRARY_SOURCE,
            title = str(R.string.trakt_library_source_title),
            visibleSubtitle = str(R.string.trakt_library_source_subtitle),
            sectionLabel = sourcesSection,
            lazyItemKey = "tracking_sources"
        )
        addTrackingEntry(
            key = SettingsSearchKeys.TRACKING_WATCH_PROGRESS,
            title = str(R.string.trakt_watch_progress_title),
            visibleSubtitle = str(R.string.trakt_watch_progress_subtitle),
            sectionLabel = sourcesSection,
            lazyItemKey = "tracking_sources"
        )
        if (visibility.traktConnected || visibility.simklConnected) {
            addTrackingEntry(
                key = SettingsSearchKeys.TRACKING_MORE_LIKE_THIS,
                title = str(R.string.trakt_more_like_this_source_title),
                visibleSubtitle = str(R.string.trakt_more_like_this_source_subtitle),
                sectionLabel = sourcesSection,
                lazyItemKey = "tracking_sources"
            )
        }
        if (visibility.hasAvailableRatingSources) {
            addTrackingEntry(
                key = SettingsSearchKeys.TRACKING_RATINGS,
                title = str(R.string.tracking_ratings_title),
                visibleSubtitle = str(R.string.tracking_ratings_subtitle),
                sectionLabel = sourcesSection,
                lazyItemKey = "tracking_sources"
            )
        }
        if (visibility.traktConnected) {
            val traktSection = str(R.string.tracking_trakt_features_title)
            addTrackingEntry(
                key = SettingsSearchKeys.TRACKING_CW_WINDOW,
                title = str(R.string.trakt_continue_watching_window),
                visibleSubtitle = str(R.string.trakt_continue_watching_subtitle),
                hiddenDescription = str(R.string.settings_search_desc_cw_window),
                sectionLabel = traktSection,
                lazyItemKey = "tracking_trakt_features",
                fallbackTargetKey = if (visibility.traktWatchProgressActive) null else SettingsSearchKeys.TRACKING_WATCH_PROGRESS
            )
            addTrackingEntry(
                key = SettingsSearchKeys.TRACKING_COMMENTS,
                title = str(R.string.trakt_comments_title),
                visibleSubtitle = str(R.string.trakt_comments_subtitle),
                technicalAliases = "reviews comments trakt",
                sectionLabel = traktSection,
                lazyItemKey = "tracking_trakt_features"
            )
        }
        if (visibility.simklConnected) {
            val simklSection = str(R.string.tracking_simkl_features_title)
            addTrackingEntry(
                key = SettingsSearchKeys.TRACKING_SIMKL_ANIME_ID,
                title = str(R.string.tracking_simkl_anime_id_title),
                visibleSubtitle = str(R.string.tracking_simkl_anime_id_subtitle),
                technicalAliases = "mal myanimelist kitsu imdb anime id",
                sectionLabel = simklSection,
                lazyItemKey = "tracking_simkl_features"
            )
            addTrackingEntry(
                key = SettingsSearchKeys.TRACKING_WATCHED_THRESHOLD,
                title = str(R.string.settings_tracking_completion_title),
                visibleSubtitle = str(R.string.settings_tracking_completion_subtitle),
                technicalAliases = "scrobble percentage mark watched",
                sectionLabel = simklSection,
                lazyItemKey = "tracking_simkl_features"
            )
            addTrackingEntry(
                key = SettingsSearchKeys.TRACKING_REWATCH_MODE,
                title = str(R.string.settings_tracking_rewatch_title),
                visibleSubtitle = str(R.string.settings_tracking_rewatch_subtitle),
                sectionLabel = simklSection,
                lazyItemKey = "tracking_simkl_features"
            )
        }
        if (visibility.mdbListConnected) {
            addTrackingEntry(
                key = SettingsSearchKeys.TRACKING_MDBLIST_LIBRARY_LISTS,
                title = str(R.string.mdblist_library_lists),
                visibleSubtitle = str(R.string.mdblist_library_lists_description),
                sectionLabel = str(R.string.tracking_mdblist_features_title),
                lazyItemKey = "tracking_mdblist_features"
            )
        }
    }

    // ── Advanced ─────────────────────────────────────────────────────────
    if (SettingsCategory.ADVANCED in visibleCategories) {
        val categoryLabel = str(R.string.settings_advanced)
        fun addAdvancedEntry(
            key: String,
            title: String,
            visibleSubtitle: String = "",
            hiddenDescription: String = "",
            technicalAliases: String = "",
            sectionLabel: String = "",
            lazyItemKey: String? = null,
            fallbackTargetKey: String? = null,
            isQuickSuggestion: Boolean = false
        ) {
            addEntry(
                key = key,
                title = title,
                visibleSubtitle = visibleSubtitle,
                hiddenDescription = hiddenDescription,
                technicalAliases = technicalAliases,
                categoryLabel = categoryLabel,
                sectionLabel = sectionLabel,
                icon = Icons.Default.Build,
                target = SettingsSearchTarget.CategoryItem(
                    category = SettingsCategory.ADVANCED,
                    targetKey = key,
                    fallbackTargetKey = fallbackTargetKey,
                    lazyItemKey = lazyItemKey
                ),
                isQuickSuggestion = isQuickSuggestion
            )
        }

        if (visibility.isEssentialMode) {
            addAdvancedEntry(
                key = SettingsSearchKeys.ADVANCED_SWITCH_TO_ADVANCED,
                title = str(R.string.experience_mode_switch_to_advanced),
                visibleSubtitle = str(R.string.experience_mode_switch_to_advanced_subtitle),
                hiddenDescription = str(R.string.settings_search_desc_experience_mode),
                technicalAliases = "full settings advanced mode unlock",
                isQuickSuggestion = true
            )
        } else {
            val expSection = str(R.string.experience_mode_group_title)
            val perfSection = str(R.string.advanced_section_performance)
            val startupSection = str(R.string.advanced_section_startup)
            val diagSection = str(R.string.advanced_section_diagnostics)
            val netSection = str(R.string.advanced_section_network_tests)
            val cacheSection = str(R.string.advanced_section_cache)

            addAdvancedEntry(
                key = SettingsSearchKeys.ADVANCED_SWITCH_TO_ESSENTIAL,
                title = str(R.string.experience_mode_switch_to_essential),
                visibleSubtitle = str(R.string.experience_mode_switch_to_essential_subtitle),
                hiddenDescription = str(R.string.settings_search_desc_experience_mode),
                technicalAliases = "simple basic experience mode essential",
                sectionLabel = expSection,
                lazyItemKey = "experience_mode_settings"
            )
            addAdvancedEntry(
                key = SettingsSearchKeys.ADVANCED_FAST_HORIZONTAL,
                title = str(R.string.advanced_fast_horizontal_navigation),
                visibleSubtitle = str(R.string.advanced_fast_horizontal_navigation_subtitle),
                technicalAliases = "dpad remote repeat speed scroll",
                sectionLabel = perfSection,
                lazyItemKey = "performance_settings"
            )
            addAdvancedEntry(
                key = SettingsSearchKeys.ADVANCED_FOCUS_SCROLL,
                title = str(R.string.advanced_nuvio_focus_scroll),
                visibleSubtitle = str(R.string.advanced_nuvio_focus_scroll_subtitle),
                technicalAliases = "smooth animation focus scroll",
                sectionLabel = perfSection,
                lazyItemKey = "performance_settings"
            )
            addAdvancedEntry(
                key = SettingsSearchKeys.ADVANCED_RGB565,
                title = str(R.string.advanced_rgb565),
                visibleSubtitle = str(R.string.advanced_rgb565_subtitle),
                technicalAliases = "ram memory 16-bit images coil",
                sectionLabel = perfSection,
                lazyItemKey = "performance_settings"
            )
            addAdvancedEntry(
                key = SettingsSearchKeys.ADVANCED_HARDWARE_BITMAPS,
                title = str(R.string.advanced_hardware_bitmaps),
                visibleSubtitle = str(R.string.advanced_hardware_bitmaps_subtitle),
                technicalAliases = "gpu graphics memory coil stutter",
                sectionLabel = perfSection,
                lazyItemKey = "performance_settings"
            )
            addAdvancedEntry(
                key = SettingsSearchKeys.ADVANCED_STARTUP_SPLASH,
                title = str(R.string.appearance_startup_splash),
                visibleSubtitle = str(R.string.appearance_startup_splash_subtitle),
                technicalAliases = "boot splash screen logo",
                sectionLabel = startupSection,
                lazyItemKey = "startup_settings"
            )
            addAdvancedEntry(
                key = SettingsSearchKeys.ADVANCED_REMEMBER_LAST_PROFILE,
                title = str(R.string.advanced_remember_last_profile),
                visibleSubtitle = str(R.string.advanced_remember_last_profile_subtitle),
                technicalAliases = "auto select profile launch startup",
                sectionLabel = startupSection,
                lazyItemKey = "startup_settings"
            )
            addAdvancedEntry(
                key = SettingsSearchKeys.ADVANCED_CONFIRM_EXIT,
                title = str(R.string.advanced_confirm_exit),
                visibleSubtitle = str(R.string.advanced_confirm_exit_subtitle),
                technicalAliases = "back twice quit kill process exit",
                sectionLabel = startupSection,
                lazyItemKey = "startup_settings"
            )
            addAdvancedEntry(
                key = SettingsSearchKeys.ADVANCED_SENTRY_REPORTS,
                title = str(R.string.advanced_sentry_reports),
                visibleSubtitle = str(R.string.advanced_sentry_reports_subtitle),
                technicalAliases = "telemetry crash logs anr",
                sectionLabel = diagSection,
                lazyItemKey = "playback_issue_reports"
            )
            addAdvancedEntry(
                key = SettingsSearchKeys.ADVANCED_PLAYBACK_ISSUE_REPORTS,
                title = str(R.string.advanced_playback_issue_reports),
                visibleSubtitle = str(R.string.advanced_playback_issue_reports_subtitle),
                sectionLabel = diagSection,
                lazyItemKey = "playback_issue_reports"
            )
            addAdvancedEntry(
                key = SettingsSearchKeys.ADVANCED_PLAYER_STATS_HUD,
                title = str(R.string.advanced_player_stats_hud),
                visibleSubtitle = str(R.string.advanced_player_stats_hud_subtitle),
                technicalAliases = "hud debug cpu memory bitrate thermal stats",
                sectionLabel = diagSection,
                lazyItemKey = "playback_issue_reports"
            )
            addAdvancedEntry(
                key = SettingsSearchKeys.ADVANCED_SPEED_TEST,
                title = str(R.string.network_speed_test_run),
                visibleSubtitle = str(R.string.network_speed_test_subtitle),
                hiddenDescription = str(R.string.settings_search_desc_speed_test),
                technicalAliases = "bandwidth latency fast.com internet speed test",
                sectionLabel = netSection,
                lazyItemKey = "network_tests",
                isQuickSuggestion = true
            )
            addAdvancedEntry(
                key = SettingsSearchKeys.ADVANCED_STREAM_SPEED_TEST,
                title = str(R.string.stream_test_card_title),
                hiddenDescription = str(R.string.settings_search_desc_stream_speed_test),
                technicalAliases = "parallel connections throughput stream speed test",
                sectionLabel = netSection,
                lazyItemKey = "network_tests"
            )
            addAdvancedEntry(
                key = SettingsSearchKeys.ADVANCED_CLEAR_CW_CACHE,
                title = str(R.string.advanced_clear_cw_cache),
                visibleSubtitle = str(R.string.advanced_clear_cw_cache_subtitle),
                hiddenDescription = str(R.string.settings_search_desc_clear_cw_cache),
                technicalAliases = "reset continue watching metadata cache",
                sectionLabel = cacheSection,
                lazyItemKey = "clear_cw_cache"
            )
            if (visibility.playerSettings.usesExoPlayerEngine) {
                addAdvancedEntry(
                    key = SettingsSearchKeys.ADVANCED_DV7_CONVERSION_MODE,
                    title = str(R.string.dv7_libdovi_mode_row_title),
                    visibleSubtitle = str(R.string.dv7_libdovi_mode_caption),
                    hiddenDescription = str(R.string.settings_search_desc_dv7_libdovi),
                    technicalAliases = "libdovi dolby vision conversion mode diagnostics",
                    sectionLabel = str(R.string.advanced_section_dv_diagnostics),
                    lazyItemKey = "dv_conversion_mode"
                )
            }
        }
    }

    // ── About ────────────────────────────────────────────────────────────
    if (SettingsCategory.ABOUT in visibleCategories) {
        val categoryLabel = str(R.string.about_title)
        if (visibility.inAppUpdatesEnabled) {
            addEntry(
                key = SettingsSearchKeys.ABOUT_UPDATE_CHANNEL,
                title = str(R.string.about_update_channel_title),
                visibleSubtitle = str(R.string.about_update_channel_subtitle),
                hiddenDescription = str(R.string.settings_search_desc_about_updates),
                technicalAliases = "stable beta release channel",
                categoryLabel = categoryLabel,
                icon = Icons.Default.Info,
                target = SettingsSearchTarget.CategoryItem(
                    category = SettingsCategory.ABOUT,
                    targetKey = SettingsSearchKeys.ABOUT_UPDATE_CHANNEL
                )
            )
            addEntry(
                key = SettingsSearchKeys.ABOUT_UPDATE_BANNER,
                title = str(R.string.about_update_banner_title),
                visibleSubtitle = str(R.string.about_update_banner_subtitle),
                categoryLabel = categoryLabel,
                icon = Icons.Default.Info,
                target = SettingsSearchTarget.CategoryItem(
                    category = SettingsCategory.ABOUT,
                    targetKey = SettingsSearchKeys.ABOUT_UPDATE_BANNER
                )
            )
            if (visibility.optimizeDuringInstallSupported) {
                addEntry(
                    key = SettingsSearchKeys.ABOUT_UPDATE_OPTIMIZE,
                    title = str(R.string.about_update_optimize_install_title),
                    visibleSubtitle = str(R.string.about_update_optimize_install_subtitle),
                    categoryLabel = categoryLabel,
                    icon = Icons.Default.Info,
                    target = SettingsSearchTarget.CategoryItem(
                        category = SettingsCategory.ABOUT,
                        targetKey = SettingsSearchKeys.ABOUT_UPDATE_OPTIMIZE
                    )
                )
            }
            if (visibility.autoInstallSupported) {
                addEntry(
                    key = SettingsSearchKeys.ABOUT_UPDATE_AUTO_INSTALL,
                    title = str(R.string.about_update_auto_install_title),
                    visibleSubtitle = str(R.string.about_update_auto_install_subtitle),
                    categoryLabel = categoryLabel,
                    icon = Icons.Default.Info,
                    target = SettingsSearchTarget.CategoryItem(
                        category = SettingsCategory.ABOUT,
                        targetKey = SettingsSearchKeys.ABOUT_UPDATE_AUTO_INSTALL
                    )
                )
                if (visibility.autoInstallEnabled) {
                    addEntry(
                        key = SettingsSearchKeys.ABOUT_UPDATE_AUTO_INSTALL_NOTICE,
                        title = str(R.string.about_update_auto_install_notice_title),
                        visibleSubtitle = str(R.string.about_update_auto_install_notice_subtitle),
                        categoryLabel = categoryLabel,
                        icon = Icons.Default.Info,
                        target = SettingsSearchTarget.CategoryItem(
                            category = SettingsCategory.ABOUT,
                            targetKey = SettingsSearchKeys.ABOUT_UPDATE_AUTO_INSTALL_NOTICE
                        )
                    )
                }
            }
            addEntry(
                key = SettingsSearchKeys.ABOUT_CHECK_UPDATES,
                title = str(R.string.about_check_updates),
                visibleSubtitle = str(R.string.about_check_updates_subtitle),
                hiddenDescription = str(R.string.settings_search_desc_about_updates),
                technicalAliases = "new version apk download update",
                categoryLabel = categoryLabel,
                icon = Icons.Default.Info,
                target = SettingsSearchTarget.CategoryItem(
                    category = SettingsCategory.ABOUT,
                    targetKey = SettingsSearchKeys.ABOUT_CHECK_UPDATES
                )
            )
        }
        addEntry(
            key = SettingsSearchKeys.ABOUT_PRIVACY_POLICY,
            title = str(R.string.about_privacy_policy),
            visibleSubtitle = str(R.string.about_privacy_policy_subtitle),
            hiddenDescription = str(R.string.settings_search_desc_about_privacy),
            categoryLabel = categoryLabel,
            icon = Icons.Default.Info,
            target = SettingsSearchTarget.CategoryItem(
                category = SettingsCategory.ABOUT,
                targetKey = SettingsSearchKeys.ABOUT_PRIVACY_POLICY
            )
        )
        if (visibility.supportNuvioEnabled) {
            addEntry(
                key = SettingsSearchKeys.ABOUT_SUPPORT_NUVIO,
                title = str(R.string.support_nuvio_name),
                visibleSubtitle = str(R.string.about_supporters_contributors_subtitle),
                hiddenDescription = str(R.string.settings_search_desc_about_supporters),
                technicalAliases = "donate sponsor supporters contributors membership",
                categoryLabel = categoryLabel,
                icon = Icons.Default.Info,
                target = SettingsSearchTarget.SupportersContributors
            )
        }
        addEntry(
            key = SettingsSearchKeys.ABOUT_LICENSES,
            title = str(R.string.about_licenses_attributions),
            visibleSubtitle = str(R.string.about_licenses_attributions_subtitle),
            hiddenDescription = str(R.string.settings_search_desc_about_licenses),
            technicalAliases = "open source credits attributions licenses",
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
                hiddenDescription = str(R.string.settings_search_desc_debug),
                technicalAliases = "debug developer",
                categoryLabel = categoryLabel,
                icon = Icons.Default.BugReport,
                target = SettingsSearchTarget.CategoryItem(
                    category = SettingsCategory.DEBUG,
                    targetKey = key,
                    lazyItemKey = lazyItemKey
                )
            )
        }

        addDebugEntry(
            key = SettingsSearchKeys.DEBUG_PLAYBACK_ERROR,
            titleRes = R.string.debug_playback_error_title,
            subtitleRes = R.string.debug_playback_error_subtitle,
            lazyItemKey = "debug_playback_error"
        )
        addDebugEntry(
            key = SettingsSearchKeys.DEBUG_ACCOUNT_TAB,
            titleRes = R.string.debug_account_tab_title,
            subtitleRes = R.string.debug_account_tab_subtitle,
            lazyItemKey = "debug_toggle_account_tab"
        )
        addDebugEntry(
            key = SettingsSearchKeys.DEBUG_SYNC_CODE,
            titleRes = R.string.debug_sync_code_title,
            subtitleRes = R.string.debug_sync_code_subtitle,
            lazyItemKey = "debug_toggle_sync_code"
        )
        addDebugEntry(
            key = SettingsSearchKeys.DEBUG_COMPOSE_HIGHLIGHTER,
            titleRes = R.string.advanced_compose_highlighter,
            subtitleRes = R.string.advanced_compose_highlighter_subtitle,
            lazyItemKey = "debug_toggle_compose_highlighter"
        )
        addDebugEntry(
            key = SettingsSearchKeys.DEBUG_BUFFER_LOGS,
            titleRes = R.string.debug_buffer_logs_title,
            subtitleRes = R.string.debug_buffer_logs_subtitle,
            lazyItemKey = "debug_toggle_buffer_logs"
        )
    }

    return entries
}

private data class DebridRuleCatalogSpec(
    val pickerName: String,
    val titleRes: Int,
    val subtitleRes: Int,
    val aliases: String
)

private fun debridRuleCatalogSpecs(): List<DebridRuleCatalogSpec> = listOf(
    DebridRuleCatalogSpec("PREFERRED_RESOLUTIONS", R.string.debrid_picker_preferred_resolutions_title, R.string.debrid_picker_preferred_resolutions_subtitle, "4k 2160p 1080p 720p"),
    DebridRuleCatalogSpec("REQUIRED_RESOLUTIONS", R.string.debrid_picker_required_resolutions_title, R.string.debrid_picker_required_resolutions_subtitle, "4k 2160p 1080p 720p"),
    DebridRuleCatalogSpec("EXCLUDED_RESOLUTIONS", R.string.debrid_picker_excluded_resolutions_title, R.string.debrid_picker_excluded_resolutions_subtitle, "480p 720p cam"),
    DebridRuleCatalogSpec("PREFERRED_QUALITIES", R.string.debrid_picker_preferred_qualities_title, R.string.debrid_picker_preferred_qualities_subtitle, "remux bluray web-dl"),
    DebridRuleCatalogSpec("REQUIRED_QUALITIES", R.string.debrid_picker_required_qualities_title, R.string.debrid_picker_required_qualities_subtitle, "remux bluray web-dl"),
    DebridRuleCatalogSpec("EXCLUDED_QUALITIES", R.string.debrid_picker_excluded_qualities_title, R.string.debrid_picker_excluded_qualities_subtitle, "cam ts screener"),
    DebridRuleCatalogSpec("PREFERRED_VISUAL_TAGS", R.string.debrid_picker_preferred_visual_tags_title, R.string.debrid_picker_preferred_visual_tags_subtitle, "dolby vision dv hdr hdr10+"),
    DebridRuleCatalogSpec("REQUIRED_VISUAL_TAGS", R.string.debrid_picker_required_visual_tags_title, R.string.debrid_picker_required_visual_tags_subtitle, "dolby vision dv hdr hdr10+"),
    DebridRuleCatalogSpec("EXCLUDED_VISUAL_TAGS", R.string.debrid_picker_excluded_visual_tags_title, R.string.debrid_picker_excluded_visual_tags_subtitle, "dolby vision dv 3d"),
    DebridRuleCatalogSpec("PREFERRED_AUDIO_TAGS", R.string.debrid_picker_preferred_audio_tags_title, R.string.debrid_picker_preferred_audio_tags_subtitle, "atmos truehd dts-hd"),
    DebridRuleCatalogSpec("REQUIRED_AUDIO_TAGS", R.string.debrid_picker_required_audio_tags_title, R.string.debrid_picker_required_audio_tags_subtitle, "atmos truehd dts-hd"),
    DebridRuleCatalogSpec("EXCLUDED_AUDIO_TAGS", R.string.debrid_picker_excluded_audio_tags_title, R.string.debrid_picker_excluded_audio_tags_subtitle, "atmos dts"),
    DebridRuleCatalogSpec("PREFERRED_AUDIO_CHANNELS", R.string.debrid_picker_preferred_audio_channels_title, R.string.debrid_picker_preferred_audio_channels_subtitle, "5.1 7.1 2.0"),
    DebridRuleCatalogSpec("REQUIRED_AUDIO_CHANNELS", R.string.debrid_picker_required_audio_channels_title, R.string.debrid_picker_required_audio_channels_subtitle, "5.1 7.1 2.0"),
    DebridRuleCatalogSpec("EXCLUDED_AUDIO_CHANNELS", R.string.debrid_picker_excluded_audio_channels_title, R.string.debrid_picker_excluded_audio_channels_subtitle, "5.1 7.1 2.0"),
    DebridRuleCatalogSpec("PREFERRED_ENCODES", R.string.debrid_picker_preferred_encodes_title, R.string.debrid_picker_preferred_encodes_subtitle, "hevc x265 av1 h264"),
    DebridRuleCatalogSpec("REQUIRED_ENCODES", R.string.debrid_picker_required_encodes_title, R.string.debrid_picker_required_encodes_subtitle, "hevc x265 av1 h264"),
    DebridRuleCatalogSpec("EXCLUDED_ENCODES", R.string.debrid_picker_excluded_encodes_title, R.string.debrid_picker_excluded_encodes_subtitle, "av1 x264"),
    DebridRuleCatalogSpec("PREFERRED_LANGUAGES", R.string.debrid_picker_preferred_languages_title, R.string.debrid_picker_preferred_languages_subtitle, "multi dual audio"),
    DebridRuleCatalogSpec("REQUIRED_LANGUAGES", R.string.debrid_picker_required_languages_title, R.string.debrid_picker_required_languages_subtitle, "multi dual audio"),
    DebridRuleCatalogSpec("EXCLUDED_LANGUAGES", R.string.debrid_picker_excluded_languages_title, R.string.debrid_picker_excluded_languages_subtitle, "multi dub"),
    DebridRuleCatalogSpec("REQUIRED_RELEASE_GROUPS", R.string.debrid_picker_required_release_groups_title, R.string.debrid_picker_required_release_groups_subtitle, "framestor flux"),
    DebridRuleCatalogSpec("EXCLUDED_RELEASE_GROUPS", R.string.debrid_picker_excluded_release_groups_title, R.string.debrid_picker_excluded_release_groups_subtitle, "yts rarbg")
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
