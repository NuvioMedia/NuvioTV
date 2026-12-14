package com.nuvio.tv.ui.screens.settings

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.vector.ImageVector
import com.nuvio.tv.data.local.PlayerSettings
import com.nuvio.tv.domain.model.DiscoverLocation
import com.nuvio.tv.domain.model.HomeLayout

@Immutable
internal sealed interface SettingsSearchBinding {
    @Immutable
    data class Key(val key: String) : SettingsSearchBinding {
        init {
            require(key.isNotBlank()) { "SettingsSearchBinding.Key must not be blank" }
        }
    }

    @Immutable
    data class Unsearchable(val reason: String) : SettingsSearchBinding {
        init {
            require(reason.isNotBlank()) { "SettingsSearchBinding.Unsearchable reason must not be blank" }
        }
    }
}

internal object SettingsSearchKeys {
    // Account & Profiles & Party
    const val ACCOUNT_SIGN_IN = "account_sign_in"
    const val ACCOUNT_SIGN_OUT = "account_sign_out"
    const val PROFILES_MANAGE = "profiles_manage"
    const val WATCH_PARTY_OPEN = "watch_party_open"

    // Appearance
    const val APPEARANCE_COLOR_THEME = "appearance_color_theme"
    const val APPEARANCE_AMOLED = "appearance_amoled"
    const val APPEARANCE_AMOLED_SURFACES = "appearance_amoled_surfaces"
    const val APPEARANCE_SETTINGS_STYLE = "appearance_settings_style"
    const val APPEARANCE_APP_ICON = "appearance_app_icon"
    const val APPEARANCE_AMBIENT_MODE = "appearance_ambient_mode"
    const val APPEARANCE_AMBIENT_TIMEOUT = "appearance_ambient_timeout"
    const val APPEARANCE_AMBIENT_CATALOGS = "appearance_ambient_catalogs"
    const val APPEARANCE_FONT = "appearance_font"
    const val APPEARANCE_LANGUAGE = "appearance_language"

    // Layout - Home
    const val LAYOUT_HOME_STYLE = "layout_home_style"
    const val LAYOUT_FULLSCREEN_HERO = "layout_fullscreen_hero"
    const val LAYOUT_CLASSIC_GRADIENT = "layout_classic_gradient"
    const val LAYOUT_SHOW_HERO = "layout_show_hero"
    const val LAYOUT_HERO_CATALOGS = "layout_hero_catalogs"

    // Layout - Home Content
    const val LAYOUT_POSTER_LABELS = "layout_poster_labels"
    const val LAYOUT_ADDON_NAME = "layout_addon_name"
    const val LAYOUT_CATALOG_TYPE = "layout_catalog_type"
    const val LAYOUT_HIDE_UNRELEASED = "layout_hide_unreleased"
    const val LAYOUT_OVERALL_RATINGS = "layout_overall_ratings"
    const val LAYOUT_HERO_AUTO_SCROLL = "layout_hero_auto_scroll"

    // Layout - Sidebar
    const val LAYOUT_MODERN_SIDEBAR = "layout_modern_sidebar"
    const val LAYOUT_MODERN_SIDEBAR_BLUR = "layout_modern_sidebar_blur"
    const val LAYOUT_HIDE_FLOATING_PILL = "layout_hide_floating_pill"
    const val LAYOUT_COLLAPSE_SIDEBAR = "layout_collapse_sidebar"
    const val LAYOUT_SHOW_DISCOVER = "layout_show_discover"
    const val LAYOUT_DISCOVER_LOCATION = "layout_discover_location"
    const val LAYOUT_HIDE_CALENDAR = "layout_hide_calendar"

    // Layout - Continue Watching
    const val LAYOUT_CW_ENABLED = "layout_cw_enabled"
    const val LAYOUT_CW_CARD_STYLE = "layout_cw_card_style"
    const val LAYOUT_CW_EPISODE_THUMBNAILS = "layout_cw_episode_thumbnails"
    const val LAYOUT_CW_BLUR_NEXT_UP = "layout_cw_blur_next_up"
    const val LAYOUT_CW_FURTHEST_EPISODE = "layout_cw_furthest_episode"
    const val LAYOUT_CW_SHOW_UNAIRED = "layout_cw_show_unaired"
    const val LAYOUT_CW_SHOW_PREMIERES = "layout_cw_show_premieres"
    const val LAYOUT_CW_CLICK_ACTION = "layout_cw_click_action"
    const val LAYOUT_CW_SORT_MODE = "layout_cw_sort_mode"

    // Layout - Focused Poster
    const val LAYOUT_FOCUSED_EXPAND = "layout_focused_expand"
    const val LAYOUT_FOCUSED_EXPAND_DELAY = "layout_focused_expand_delay"
    const val LAYOUT_FOCUSED_AUTOPLAY_TRAILER = "layout_focused_autoplay_trailer"
    const val LAYOUT_FOCUSED_TRAILER_MUTED = "layout_focused_trailer_muted"
    const val LAYOUT_FOCUSED_TRAILER_CONTINUE = "layout_focused_trailer_continue"
    const val LAYOUT_FOCUSED_TRAILER_TARGET = "layout_focused_trailer_target"

    // Layout - Poster Card Style
    const val LAYOUT_CARD_WIDTH = "layout_card_width"
    const val LAYOUT_CARD_RADIUS = "layout_card_radius"
    const val LAYOUT_LANDSCAPE_POSTERS = "layout_landscape_posters"
    const val LAYOUT_LANDSCAPE_CLEARLOGO = "layout_landscape_clearlogo"
    const val LAYOUT_SHOW_LIBRARY_BADGE = "layout_show_library_badge"

    // Layout - Card Depth
    const val LAYOUT_CARD_DEPTH_ENABLED = "layout_card_depth_enabled"
    const val LAYOUT_CARD_DEPTH_EDGE = "layout_card_depth_edge"
    const val LAYOUT_CARD_DEPTH_SHEEN = "layout_card_depth_sheen"
    const val LAYOUT_CARD_DEPTH_COVERAGE = "layout_card_depth_coverage"
    const val LAYOUT_CARD_DEPTH_FINE_TUNE = "layout_card_depth_fine_tune"

    // Layout - Custom Posters
    const val LAYOUT_CUSTOM_POSTER_QR = "layout_custom_poster_qr"
    const val LAYOUT_CUSTOM_POSTER_CLEAR = "layout_custom_poster_clear"

    // Layout - Detail Page
    const val LAYOUT_DETAIL_OVERLAY_STYLE = "layout_detail_overlay_style"
    const val LAYOUT_DETAIL_SHUFFLE = "layout_detail_shuffle"
    const val LAYOUT_DETAIL_SEASON_POSTERS = "layout_detail_season_posters"
    const val LAYOUT_DETAIL_BLUR_EPISODES = "layout_detail_blur_episodes"
    const val LAYOUT_DETAIL_EPISODE_RATINGS = "layout_detail_episode_ratings"
    const val LAYOUT_DETAIL_AUTOPLAY_TRAILERS = "layout_detail_autoplay_trailers"
    const val LAYOUT_DETAIL_TRAILER_BG = "layout_detail_trailer_bg"
    const val LAYOUT_DETAIL_TRAILER_PAUSE_SCROLL = "layout_detail_trailer_pause_scroll"
    const val LAYOUT_DETAIL_TRAILER_DELAY = "layout_detail_trailer_delay"
    const val LAYOUT_DETAIL_TRAILER_4K = "layout_detail_trailer_4k"
    const val LAYOUT_DETAIL_TRAILER_SUBTITLES = "layout_detail_trailer_subtitles"
    const val LAYOUT_DETAIL_TRAILER_BUTTON = "layout_detail_trailer_button"
    const val LAYOUT_DETAIL_PREFER_EXTERNAL_META = "layout_detail_prefer_external_meta"
    const val LAYOUT_DETAIL_FULL_RELEASE_DATE = "layout_detail_full_release_date"

    // Layout - Streams
    const val LAYOUT_STREAMS_SIZE_BADGES = "layout_streams_size_badges"
    const val LAYOUT_STREAMS_BADGE_POSITION = "layout_streams_badge_position"
    const val LAYOUT_STREAMS_FUSION_URLS = "layout_streams_fusion_urls"
    const val LAYOUT_STREAMS_BADGES_IN_PLAYER = "layout_streams_badges_in_player"
    const val LAYOUT_STREAMS_PLAYER_BADGES = "layout_streams_player_badges"
    const val LAYOUT_STREAMS_ADDON_LOGO = "layout_streams_addon_logo"

    // Content Discovery
    const val DISCOVERY_ADDONS = "discovery_addons"
    const val DISCOVERY_MEDIA_SERVERS = "discovery_media_servers"
    const val DISCOVERY_PLUGINS = "discovery_plugins"
    const val DISCOVERY_CATALOG_ORDER = "discovery_catalog_order"
    const val DISCOVERY_COLLECTIONS = "discovery_collections"

    // Playback - Essential Mode
    const val ESSENTIAL_STREAM_SELECTION = "essential_stream_selection"
    const val ESSENTIAL_AUTOPLAY_NEXT = "essential_autoplay_next"
    const val ESSENTIAL_POST_PLAY = "essential_post_play"
    const val ESSENTIAL_P2P = "essential_p2p"
    const val ESSENTIAL_SUBTITLE_LANG = "essential_subtitle_lang"
    const val ESSENTIAL_FORCED_SUBS = "essential_forced_subs"
    const val ESSENTIAL_AUDIO_LANG = "essential_audio_lang"
    const val ESSENTIAL_DECODER_PRIORITY = "essential_decoder_priority"

    // Playback - Player
    const val PLAYBACK_DEFAULT_PLAYER = "playback_default_player"
    const val PLAYBACK_INTERNAL_ENGINE = "playback_internal_engine"
    const val PLAYBACK_AUTO_SWITCH_ENGINE = "playback_auto_switch_engine"
    const val PLAYBACK_RELEASE_DECODER = "playback_release_decoder"
    const val PLAYBACK_EXTERNAL_FORWARD_SUBS = "playback_external_forward_subs"
    const val PLAYBACK_EXTERNAL_SEND_SKIP = "playback_external_send_skip"

    // Playback - Stream Selection
    const val PLAYBACK_STREAM_AUTO_PLAY = "playback_stream_auto_play"
    const val PLAYBACK_STREAM_REGEX = "playback_stream_regex"
    const val PLAYBACK_FALLBACK_NEXT_SOURCE = "playback_fallback_next_source"
    const val PLAYBACK_FALLBACK_MAX_SOURCES = "playback_fallback_max_sources"
    const val PLAYBACK_FALLBACK_STARTUP_TIMEOUT = "playback_fallback_startup_timeout"
    const val PLAYBACK_AUTOPLAY_SCOPE = "playback_autoplay_scope"
    const val PLAYBACK_ALLOWED_ADDONS = "playback_allowed_addons"
    const val PLAYBACK_ALLOWED_PLUGINS = "playback_allowed_plugins"
    const val PLAYBACK_STREAM_TIMEOUT = "playback_stream_timeout"
    const val PLAYBACK_PRELOAD_NEXT_EPISODE = "playback_preload_next_episode"
    const val PLAYBACK_REUSE_LAST_LINK = "playback_reuse_last_link"
    const val PLAYBACK_LAST_LINK_CACHE = "playback_last_link_cache"

    // Playback - Up Next
    const val PLAYBACK_AUTO_PLAY_NEXT = "playback_auto_play_next"
    const val PLAYBACK_NEXT_EPISODE_FALLBACK = "playback_next_episode_fallback"
    const val PLAYBACK_THRESHOLD_MODE = "playback_threshold_mode"
    const val PLAYBACK_THRESHOLD_PERCENT = "playback_threshold_percent"
    const val PLAYBACK_THRESHOLD_MINUTES = "playback_threshold_minutes"
    const val PLAYBACK_STILL_WATCHING = "playback_still_watching"
    const val PLAYBACK_STILL_WATCHING_THRESHOLD = "playback_still_watching_threshold"
    const val PLAYBACK_PREFER_BINGE_GROUP = "playback_prefer_binge_group"
    const val PLAYBACK_REUSE_BINGE_GROUP = "playback_reuse_binge_group"
    const val PLAYBACK_POST_PLAY_RECOMMENDATIONS = "playback_post_play_recommendations"
    const val PLAYBACK_POST_PLAY_MOVIE_THRESHOLD = "playback_post_play_movie_threshold"

    // Playback - Skip Segments
    const val PLAYBACK_SKIP_INTRO = "playback_skip_intro"
    const val PLAYBACK_AUTO_SKIP_INTRO = "playback_auto_skip_intro"
    const val PLAYBACK_AUTO_SKIP_RECAP = "playback_auto_skip_recap"
    const val PLAYBACK_AUTO_SKIP_OUTRO = "playback_auto_skip_outro"
    const val PLAYBACK_AUTO_SKIP_CREDITS = "playback_auto_skip_credits"

    // Playback - Player Interface
    const val PLAYBACK_LOADING_OVERLAY = "playback_loading_overlay"
    const val PLAYBACK_SHOW_LOADING_STATUS = "playback_show_loading_status"
    const val PLAYBACK_PAUSE_OVERLAY = "playback_pause_overlay"
    const val PLAYBACK_OSD_CLOCK = "playback_osd_clock"
    const val PLAYBACK_PARENTAL_GUIDE = "playback_parental_guide"
    const val PLAYBACK_SHOW_CHAPTERS = "playback_show_chapters"
    const val PLAYBACK_SHOW_CHAPTER_TITLE = "playback_show_chapter_title"

    // Playback - Audio
    const val PLAYBACK_AUDIO_PREFERRED = "playback_audio_preferred"
    const val PLAYBACK_AUDIO_SECONDARY = "playback_audio_secondary"
    const val PLAYBACK_AUDIO_SKIP_SILENCE = "playback_audio_skip_silence"
    const val PLAYBACK_AUDIO_NIGHT_MODE = "playback_audio_night_mode"
    const val PLAYBACK_AUDIO_REMEMBER_DELAY = "playback_audio_remember_delay"
    const val PLAYBACK_AUDIO_DECODER_PRIORITY = "playback_audio_decoder_priority"
    const val PLAYBACK_AUDIO_DOWNMIX = "playback_audio_downmix"
    const val PLAYBACK_AUDIO_CHANNELS = "playback_audio_channels"
    const val PLAYBACK_AUDIO_MAINTAIN_ORIGINAL = "playback_audio_maintain_original"
    const val PLAYBACK_AUDIO_LFE_LEVEL = "playback_audio_lfe_level"
    const val PLAYBACK_AUDIO_TUNNELED = "playback_audio_tunneled"
    const val PLAYBACK_AUDIO_OPTICAL_AC3 = "playback_audio_optical_ac3"

    // Playback - Subtitles
    const val PLAYBACK_SUB_PREFERRED = "playback_sub_preferred"
    const val PLAYBACK_SUB_SECONDARY = "playback_sub_secondary"
    const val PLAYBACK_SUB_AUTO_SYNC = "playback_sub_auto_sync"
    const val PLAYBACK_SUB_AUTO_SYNC_TOLERANCE = "playback_sub_auto_sync_tolerance"
    const val PLAYBACK_SUB_AUTO_SYNC_THOROUGH = "playback_sub_auto_sync_thorough"
    const val PLAYBACK_SUB_AUDIO_SYNC = "playback_sub_audio_sync"
    const val PLAYBACK_SUB_AUDIO_SYNC_MODEL = "playback_sub_audio_sync_model"
    const val PLAYBACK_SUB_AUDIO_SYNC_SAMPLING = "playback_sub_audio_sync_sampling"
    const val PLAYBACK_SUB_FORCED = "playback_sub_forced"
    const val PLAYBACK_SUB_ONLY_PREFERRED = "playback_sub_only_preferred"
    const val PLAYBACK_SUB_STRIP_SDH = "playback_sub_strip_sdh"
    const val PLAYBACK_SUB_APPEARANCE = "playback_sub_appearance"
    const val PLAYBACK_SUB_HDR_STYLE = "playback_sub_hdr_style"
    const val PLAYBACK_SUB_HDR_COLOR = "playback_sub_hdr_color"
    const val PLAYBACK_SUB_HDR_BRIGHTNESS = "playback_sub_hdr_brightness"
    const val PLAYBACK_SUB_HDR_DIM_CONTROLS = "playback_sub_hdr_dim_controls"
    const val PLAYBACK_SUB_LIBASS = "playback_sub_libass"
    const val PLAYBACK_SUB_LIBASS_MODE = "playback_sub_libass_mode"
    const val PLAYBACK_SUB_LIBASS_SCALE = "playback_sub_libass_scale"

    // Playback - Video
    const val PLAYBACK_VIDEO_AFR = "playback_video_afr"
    const val PLAYBACK_VIDEO_RES_MATCH = "playback_video_res_match"
    const val PLAYBACK_VIDEO_DV7 = "playback_video_dv7"
    const val PLAYBACK_VIDEO_DV7_PRESERVE = "playback_video_dv7_preserve"
    const val PLAYBACK_VIDEO_DV5 = "playback_video_dv5"
    const val PLAYBACK_VIDEO_L5 = "playback_video_l5"
    const val PLAYBACK_VIDEO_STRIP_HDR10PLUS = "playback_video_strip_hdr10plus"
    const val PLAYBACK_VIDEO_TRUE_BLACK = "playback_video_true_black"
    const val PLAYBACK_VIDEO_MPV_HWDEC = "playback_video_mpv_hwdec"
    const val PLAYBACK_VIDEO_MPV_HI10P = "playback_video_mpv_hi10p"

    // Playback - Buffer & Network
    const val PLAYBACK_BUF_NATIVE_MEMORY = "playback_buf_native_memory"
    const val PLAYBACK_BUF_CUSTOM = "playback_buf_custom"
    const val PLAYBACK_BUF_MIN = "playback_buf_min"
    const val PLAYBACK_BUF_MAX = "playback_buf_max"
    const val PLAYBACK_BUF_INITIAL = "playback_buf_initial"
    const val PLAYBACK_BUF_REBUFFER = "playback_buf_rebuffer"
    const val PLAYBACK_BUF_BACK = "playback_buf_back"
    const val PLAYBACK_BUF_MANAGED = "playback_buf_managed"
    const val PLAYBACK_BUF_TARGET = "playback_buf_target"
    const val PLAYBACK_BUF_ALLOW_LARGE = "playback_buf_allow_large"
    const val PLAYBACK_CACHE_VOD = "playback_cache_vod"
    const val PLAYBACK_CACHE_AUTO_SIZE = "playback_cache_auto_size"
    const val PLAYBACK_CACHE_VOD_SIZE = "playback_cache_vod_size"
    const val PLAYBACK_NET_CUSTOM = "playback_net_custom"
    const val PLAYBACK_NET_PARALLEL = "playback_net_parallel"
    const val PLAYBACK_NET_CONNECTIONS = "playback_net_connections"
    const val PLAYBACK_NET_CHUNK_SIZE = "playback_net_chunk_size"

    // Playback - P2P
    const val PLAYBACK_P2P_ENABLE = "playback_p2p_enable"
    const val PLAYBACK_P2P_HIDE_STATS = "playback_p2p_hide_stats"
    const val PLAYBACK_P2P_PROFILE = "playback_p2p_profile"
    const val PLAYBACK_P2P_CACHE_SIZE = "playback_p2p_cache_size"
    const val PLAYBACK_P2P_CLEAR_CACHE = "playback_p2p_clear_cache"

    // Integrations - Hub
    const val INTEGRATION_HUB_DEBRID = "integration_hub_debrid"
    const val INTEGRATION_HUB_USENET = "integration_hub_usenet"
    const val INTEGRATION_HUB_TMDB = "integration_hub_tmdb"
    const val INTEGRATION_HUB_MDBLIST = "integration_hub_mdblist"
    const val INTEGRATION_HUB_ANIMESKIP = "integration_hub_animeskip"

    // Debrid
    const val DEBRID_CLOUD_LIBRARY = "debrid_cloud_library"
    const val DEBRID_ENABLED = "debrid_enabled"
    const val DEBRID_RESOLVE_WITH = "debrid_resolve_with"
    fun debridProvider(id: String) = "debrid_provider_$id"
    const val DEBRID_PREPARE_LINKS = "debrid_prepare_links"
    const val DEBRID_PREPARE_COUNT = "debrid_prepare_count"
    const val DEBRID_FORMATTER = "debrid_formatter"
    const val DEBRID_FORMAT_SERVERS = "debrid_format_servers"
    const val DEBRID_FORMATTER_RESET = "debrid_formatter_reset"
    const val DEBRID_MAX_RESULTS = "debrid_max_results"
    const val DEBRID_SORT_MODE = "debrid_sort_mode"
    const val DEBRID_PER_RES_LIMIT = "debrid_per_res_limit"
    const val DEBRID_PER_QUALITY_LIMIT = "debrid_per_quality_limit"
    const val DEBRID_SIZE_RANGE = "debrid_size_range"
    fun debridRule(pickerName: String) = "debrid_rule_$pickerName"

    // Usenet
    const val USENET_BUILTIN_ENABLED = "usenet_builtin_enabled"
    const val USENET_PHONE_SETUP = "usenet_phone_setup"
    const val USENET_ADD_PROVIDER = "usenet_add_provider"
    const val USENET_ADD_INDEXER = "usenet_add_indexer"
    const val USENET_INDEXER_FALLBACK = "usenet_indexer_fallback"
    const val USENET_HIDE_DUPLICATES = "usenet_hide_duplicates"
    const val USENET_CUSTOM_ADDON_NAME = "usenet_custom_addon_name"
    const val USENET_ADDON_NAME_FORMAT = "usenet_addon_name_format"
    const val USENET_FILTERS = "usenet_filters"
    const val USENET_SORT_PRIORITY = "usenet_sort_priority"
    const val USENET_RANKING_PHONE = "usenet_ranking_phone"
    const val USENET_RESULT_LIMIT = "usenet_result_limit"
    const val USENET_INDEXER_LIMIT = "usenet_indexer_limit"
    const val USENET_PROGRESSIVE_RESULTS = "usenet_progressive_results"
    const val USENET_AVAILABLE_FIRST = "usenet_available_first"
    const val USENET_STREAM_FORMATTER = "usenet_stream_formatter"
    const val USENET_SHOW_RELEASE_NAMES = "usenet_show_release_names"
    const val USENET_SELF_HOSTED = "usenet_self_hosted"
    const val USENET_SEARCH_UA = "usenet_search_ua"
    const val USENET_DOWNLOAD_UA = "usenet_download_ua"
    const val USENET_FALLBACK = "usenet_fallback"
    const val USENET_FALLBACK_ATTEMPTS = "usenet_fallback_attempts"
    const val USENET_HOLE_FILLING = "usenet_hole_filling"
    const val USENET_MAX_MISSING = "usenet_max_missing"
    const val USENET_MAX_CONSECUTIVE = "usenet_max_consecutive"
    const val USENET_PREFETCH = "usenet_prefetch"
    const val USENET_CACHE_NZB = "usenet_cache_nzb"
    const val USENET_FAST_MKV = "usenet_fast_mkv"
    const val USENET_FAST_NZB = "usenet_fast_nzb"
    const val USENET_PREWARM = "usenet_prewarm"
    const val USENET_PROFILE = "usenet_profile"
    const val USENET_READ_AHEAD = "usenet_read_ahead"
    const val USENET_CONNECTIONS = "usenet_connections"
    const val USENET_DIAGNOSTICS = "usenet_diagnostics"

    // TMDB
    const val TMDB_ENABLED = "tmdb_enabled"
    const val TMDB_MODERN_HOME = "tmdb_modern_home"
    const val TMDB_ENRICH_CW = "tmdb_enrich_cw"
    const val TMDB_LANGUAGE = "tmdb_language"
    const val TMDB_ARTWORK = "tmdb_artwork"
    const val TMDB_BASIC_INFO = "tmdb_basic_info"
    const val TMDB_DETAILS = "tmdb_details"
    const val TMDB_CREDITS = "tmdb_credits"
    const val TMDB_PRODUCTIONS = "tmdb_productions"
    const val TMDB_NETWORKS = "tmdb_networks"
    const val TMDB_EPISODES = "tmdb_episodes"
    const val TMDB_SEASON_POSTERS = "tmdb_season_posters"
    const val TMDB_TRAILERS = "tmdb_trailers"
    const val TMDB_MORE_LIKE_THIS = "tmdb_more_like_this"
    const val TMDB_COLLECTIONS = "tmdb_collections"

    // MDBList
    const val MDBLIST_ENABLED = "mdblist_enabled"
    const val MDBLIST_API_KEY = "mdblist_api_key"
    const val MDBLIST_HERO_RATINGS = "mdblist_hero_ratings"
    fun mdbListProvider(provider: String) = "mdblist_provider_$provider"

    // Anime-Skip
    const val ANIMESKIP_ENABLED = "animeskip_enabled"
    const val ANIMESKIP_CLIENT_ID = "animeskip_client_id"

    // Tracking
    const val TRACKING_TRAKT = "tracking_trakt"
    const val TRACKING_SIMKL = "tracking_simkl"
    const val TRACKING_MDBLIST = "tracking_mdblist"
    const val TRACKING_LIBRARY_SOURCE = "tracking_library_source"
    const val TRACKING_WATCH_PROGRESS = "tracking_watch_progress"
    const val TRACKING_MORE_LIKE_THIS = "tracking_more_like_this"
    const val TRACKING_RATINGS = "tracking_ratings"
    const val TRACKING_CW_WINDOW = "tracking_cw_window"
    const val TRACKING_COMMENTS = "tracking_comments"
    const val TRACKING_SIMKL_ANIME_ID = "tracking_simkl_anime_id"
    const val TRACKING_WATCHED_THRESHOLD = "tracking_watched_threshold"
    const val TRACKING_REWATCH_MODE = "tracking_rewatch_mode"
    const val TRACKING_MDBLIST_LIBRARY_LISTS = "tracking_mdblist_library_lists"

    // Advanced
    const val ADVANCED_SWITCH_TO_ADVANCED = "advanced_switch_to_advanced"
    const val ADVANCED_SWITCH_TO_ESSENTIAL = "advanced_switch_to_essential"
    const val ADVANCED_FAST_HORIZONTAL = "advanced_fast_horizontal"
    const val ADVANCED_FOCUS_SCROLL = "advanced_focus_scroll"
    const val ADVANCED_RGB565 = "advanced_rgb565"
    const val ADVANCED_HARDWARE_BITMAPS = "advanced_hardware_bitmaps"
    const val ADVANCED_STARTUP_SPLASH = "advanced_startup_splash"
    const val ADVANCED_REMEMBER_LAST_PROFILE = "advanced_remember_last_profile"
    const val ADVANCED_CONFIRM_EXIT = "advanced_confirm_exit"
    const val ADVANCED_SENTRY_REPORTS = "advanced_sentry_reports"
    const val ADVANCED_PLAYBACK_ISSUE_REPORTS = "advanced_playback_issue_reports"
    const val ADVANCED_PLAYER_STATS_HUD = "advanced_player_stats_hud"
    const val ADVANCED_SPEED_TEST = "advanced_speed_test"
    const val ADVANCED_STREAM_SPEED_TEST = "advanced_stream_speed_test"
    const val ADVANCED_CLEAR_CW_CACHE = "advanced_clear_cw_cache"
    const val ADVANCED_DV7_CONVERSION_MODE = "advanced_dv7_conversion_mode"

    // About
    const val ABOUT_UPDATE_CHANNEL = "about_update_channel"
    const val ABOUT_UPDATE_BANNER = "about_update_banner"
    const val ABOUT_UPDATE_OPTIMIZE = "about_update_optimize"
    const val ABOUT_UPDATE_AUTO_INSTALL = "about_update_auto_install"
    const val ABOUT_UPDATE_AUTO_INSTALL_NOTICE = "about_update_auto_install_notice"
    const val ABOUT_CHECK_UPDATES = "about_check_updates"
    const val ABOUT_PRIVACY_POLICY = "about_privacy_policy"
    const val ABOUT_SUPPORT_NUVIO = "about_support_nuvio"
    const val ABOUT_LICENSES = "about_licenses"

    // Debug
    const val DEBUG_PLAYBACK_ERROR = "debug_playback_error"
    const val DEBUG_ACCOUNT_TAB = "debug_account_tab"
    const val DEBUG_SYNC_CODE = "debug_sync_code"
    const val DEBUG_COMPOSE_HIGHLIGHTER = "debug_compose_highlighter"
    const val DEBUG_BUFFER_LOGS = "debug_buffer_logs"
}

@Immutable
internal sealed interface SettingsSearchTarget {
    @Immutable
    data class CategoryItem(
        val category: SettingsCategory,
        val targetKey: String? = null,
        val fallbackTargetKey: String? = null,
        val layoutSection: LayoutSection? = null,
        val playbackSection: PlaybackSection? = null,
        val integrationSection: IntegrationSettingsSection? = null,
        val usenetSection: UsenetSettingsSection? = null,
        val openMediaServers: Boolean = false,
        val lazyItemKey: String? = null
    ) : SettingsSearchTarget

    data object Addons : SettingsSearchTarget
    data object Plugins : SettingsSearchTarget
    data object CatalogOrder : SettingsSearchTarget
    data object Collections : SettingsSearchTarget
    data object ManageProfiles : SettingsSearchTarget
    data object AuthQrSignIn : SettingsSearchTarget
    data object SupportersContributors : SettingsSearchTarget
    data object LicensesAttributions : SettingsSearchTarget
    data object WatchParty : SettingsSearchTarget
}

@Immutable
internal data class SettingsSearchEntry(
    val key: String,
    val title: String,
    val visibleSubtitle: String = "",
    val hiddenDescription: String = "",
    val technicalAliases: String = "",
    val categoryLabel: String,
    val sectionLabel: String = "",
    val icon: ImageVector,
    val target: SettingsSearchTarget,
    val isQuickSuggestion: Boolean = false
) {
    val breadcrumb: String = listOf(categoryLabel, sectionLabel)
        .filter { it.isNotBlank() && !it.equals(title, ignoreCase = true) }
        .distinct()
        .joinToString(separator = " › ")

    val isExternalTarget: Boolean
        get() = target !is SettingsSearchTarget.CategoryItem

    internal val normalizedTitle: String = normalizeForSearch(title)
    internal val normalizedBreadcrumb: String = normalizeForSearch("$categoryLabel $sectionLabel")
    internal val normalizedVisibleSubtitle: String = normalizeForSearch(visibleSubtitle)
    internal val normalizedHiddenText: String = normalizeForSearch("$hiddenDescription $technicalAliases")

    internal val titleTokens: List<String> = splitTokens(normalizedTitle)
    internal val breadcrumbTokens: List<String> = splitTokens(normalizedBreadcrumb)
    internal val subtitleTokens: List<String> = splitTokens(normalizedVisibleSubtitle)
    internal val hiddenTokens: List<String> = splitTokens(normalizedHiddenText)

    internal val normalizedCompact: String = compactForSearch(
        listOf(
            normalizedTitle,
            normalizedBreadcrumb,
            normalizedVisibleSubtitle,
            normalizedHiddenText
        ).filter { it.isNotBlank() }.joinToString(separator = " ")
    )

    private fun splitTokens(normalized: String): List<String> =
        if (normalized.isEmpty()) emptyList() else normalized.split(' ').filter { it.isNotBlank() }
}

@Immutable
internal data class SettingsSearchVisibility(
    val isPrimaryProfile: Boolean = true,
    val isEssentialMode: Boolean = false,
    val isDebugBuild: Boolean = false,
    val isWatchPartyAvailable: Boolean = false,
    val isAddonManagementReadOnly: Boolean = false,
    val pluginsEnabled: Boolean = true,
    val inAppUpdatesEnabled: Boolean = true,
    val supportNuvioEnabled: Boolean = true,
    val inAppTrailerPlaybackEnabled: Boolean = true,
    val youTubeTrailerPlaybackEnabled: Boolean = true,
    val isAndroidSPlus: Boolean = true,
    val usesEmailPasswordLogin: Boolean = false,
    val isSignedIn: Boolean = false,
    val amoledMode: Boolean = false,
    val ambientModeEnabled: Boolean = false,
    val selectedHomeLayout: HomeLayout = HomeLayout.MODERN,
    val heroSectionEnabled: Boolean = true,
    val hasAvailableCatalogs: Boolean = false,
    val modernSidebarEnabled: Boolean = false,
    val discoverLocation: DiscoverLocation = DiscoverLocation.IN_SEARCH,
    val continueWatchingEnabled: Boolean = true,
    val useEpisodeThumbnailsInCw: Boolean = true,
    val focusedPosterBackdropExpandEnabled: Boolean = true,
    val focusedPosterBackdropTrailerEnabled: Boolean = false,
    val modernLandscapePostersEnabled: Boolean = false,
    val cardDepthEnabled: Boolean = false,
    val customPosterActive: Boolean = false,
    val detailPageTrailerAutoplayEnabled: Boolean = true,
    val detailPageTrailerPlayInBackground: Boolean = false,
    val streamBadgeShowInPlayer: Boolean = false,
    val streamBadgeHasImport: Boolean = false,
    val playerSettings: PlayerSettings = PlayerSettings(),
    val autoSyncEnabled: Boolean = true,
    val audioSyncFallbackEnabled: Boolean = false,
    val audioSyncModelSizeMb: Int = 40,
    val p2pEnabled: Boolean = false,
    val debridHasResolverProvider: Boolean = false,
    val debridEnabled: Boolean = false,
    val debridHasMultipleResolvers: Boolean = false,
    val debridInstantPlaybackLimit: Int = 0,
    val debridFirstVisibleProviderId: String = "torbox",
    val usenetHoleFilling: Boolean = false,
    val tmdbEnabled: Boolean = false,
    val mdbListEnabled: Boolean = false,
    val mdbListRatingOrder: List<String> = DEFAULT_MDBLIST_RATING_ORDER,
    val animeSkipEnabled: Boolean = false,
    val traktConnected: Boolean = false,
    val simklConnected: Boolean = false,
    val mdbListConnected: Boolean = false,
    val traktWatchProgressActive: Boolean = false,
    val hasAvailableRatingSources: Boolean = false,
    val optimizeDuringInstallSupported: Boolean = false,
    val autoInstallSupported: Boolean = false,
    val autoInstallEnabled: Boolean = false
) {
    val visibleCategories: List<SettingsCategory>
        get() = visibleSettingsCategories(
            isPrimaryProfile = isPrimaryProfile,
            isEssentialMode = isEssentialMode,
            isDebugBuild = isDebugBuild,
            isWatchPartyAvailable = isWatchPartyAvailable
        )

    val isModernLandscape: Boolean
        get() = selectedHomeLayout == HomeLayout.MODERN && modernLandscapePostersEnabled

    val focusedPosterHasOptions: Boolean
        get() = selectedHomeLayout != HomeLayout.GRID && (!isModernLandscape || inAppTrailerPlaybackEnabled)

    val visibleLayoutSections: List<LayoutSection>
        get() = visibleLayoutSections(
            essentialMode = isEssentialMode,
            focusedPosterHasOptions = focusedPosterHasOptions
        )

    val visiblePlaybackSections: List<PlaybackSection>
        get() = visiblePlaybackSections(playerSettings)

    val debridCanResolvePlayableLinks: Boolean
        get() = debridEnabled && debridHasResolverProvider

    companion object {
        val DEFAULT_MDBLIST_RATING_ORDER = listOf(
            "trakt",
            "imdb",
            "tmdb",
            "tomatoes",
            "audience",
            "letterboxd",
            "metacritic",
            "mal"
        )
    }
}
