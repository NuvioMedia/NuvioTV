package com.nuvio.tv.data.local

import android.util.Log
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.core.player.LastPlaybackDiagnostics
import com.nuvio.tv.core.player.SubtitleFontStore
import com.nuvio.tv.core.player.SubtitleFonts
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import javax.inject.Inject
import javax.inject.Singleton
import com.nuvio.tv.ui.util.languageCodeToName
import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import com.nuvio.tv.ui.screens.player.NuvioExoPlayerPerformanceHelper
import com.nuvio.tv.ui.screens.settings.MemoryBudget
import java.io.IOException

/**
 * Available subtitle languages
 */
data class SubtitleLanguage(
    val code: String,
    val name: String
)

val SubtitleLanguage.displayName: String
    get() = languageCodeToName(code)

const val SUBTITLE_LANGUAGE_FORCED = "forced"

object SubtitleLanguageOption {
    const val DEVICE = "device"
}

val AVAILABLE_SUBTITLE_LANGUAGES = listOf(
    SubtitleLanguage("af", "Afrikaans"),
    SubtitleLanguage("sq", "Albanian"),
    SubtitleLanguage("am", "Amharic"),
    SubtitleLanguage("ar", "Arabic"),
    SubtitleLanguage("hy", "Armenian"),
    SubtitleLanguage("az", "Azerbaijani"),
    SubtitleLanguage("eu", "Basque"),
    SubtitleLanguage("be", "Belarusian"),
    SubtitleLanguage("bn", "Bengali"),
    SubtitleLanguage("bs", "Bosnian"),
    SubtitleLanguage("bg", "Bulgarian"),
    SubtitleLanguage("my", "Burmese"),
    SubtitleLanguage("ca", "Catalan"),
    SubtitleLanguage("zh", "Chinese"),
    SubtitleLanguage("zh-CN", "Chinese (Simplified)"),
    SubtitleLanguage("zh-TW", "Chinese (Traditional)"),
    SubtitleLanguage("hr", "Croatian"),
    SubtitleLanguage("cs", "Czech"),
    SubtitleLanguage("da", "Danish"),
    SubtitleLanguage("nl", "Dutch"),
    SubtitleLanguage("en", "English"),
    SubtitleLanguage("et", "Estonian"),
    SubtitleLanguage("tl", "Filipino"),
    SubtitleLanguage("fi", "Finnish"),
    SubtitleLanguage("fr", "French"),
    SubtitleLanguage("gl", "Galician"),
    SubtitleLanguage("ka", "Georgian"),
    SubtitleLanguage("de", "German"),
    SubtitleLanguage("el", "Greek"),
    SubtitleLanguage("gu", "Gujarati"),
    SubtitleLanguage("he", "Hebrew"),
    SubtitleLanguage("hi", "Hindi"),
    SubtitleLanguage("hu", "Hungarian"),
    SubtitleLanguage("is", "Icelandic"),
    SubtitleLanguage("id", "Indonesian"),
    SubtitleLanguage("ga", "Irish"),
    SubtitleLanguage("it", "Italian"),
    SubtitleLanguage("ja", "Japanese"),
    SubtitleLanguage("kn", "Kannada"),
    SubtitleLanguage("kk", "Kazakh"),
    SubtitleLanguage("km", "Khmer"),
    SubtitleLanguage("ko", "Korean"),
    SubtitleLanguage("lo", "Lao"),
    SubtitleLanguage("lv", "Latvian"),
    SubtitleLanguage("lt", "Lithuanian"),
    SubtitleLanguage("mk", "Macedonian"),
    SubtitleLanguage("ms", "Malay"),
    SubtitleLanguage("ml", "Malayalam"),
    SubtitleLanguage("mt", "Maltese"),
    SubtitleLanguage("mr", "Marathi"),
    SubtitleLanguage("mn", "Mongolian"),
    SubtitleLanguage("ne", "Nepali"),
    SubtitleLanguage("no", "Norwegian"),
    SubtitleLanguage("pa", "Punjabi"),
    SubtitleLanguage("fa", "Persian"),
    SubtitleLanguage("pl", "Polish"),
    SubtitleLanguage("pt", "Portuguese (Portugal)"),
    SubtitleLanguage("pt-br", "Portuguese (Brazil)"),
    SubtitleLanguage("ro", "Romanian"),
    SubtitleLanguage("ru", "Russian"),
    SubtitleLanguage("sr", "Serbian"),
    SubtitleLanguage("si", "Sinhala"),
    SubtitleLanguage("sk", "Slovak"),
    SubtitleLanguage("sl", "Slovenian"),
    SubtitleLanguage("es", "Spanish"),
    SubtitleLanguage("es-419", "Spanish (Latin America)"),
    SubtitleLanguage("sw", "Swahili"),
    SubtitleLanguage("sv", "Swedish"),
    SubtitleLanguage("ta", "Tamil"),
    SubtitleLanguage("te", "Telugu"),
    SubtitleLanguage("th", "Thai"),
    SubtitleLanguage("tr", "Turkish"),
    SubtitleLanguage("uk", "Ukrainian"),
    SubtitleLanguage("ur", "Urdu"),
    SubtitleLanguage("uz", "Uzbek"),
    SubtitleLanguage("vi", "Vietnamese"),
    SubtitleLanguage("cy", "Welsh"),
    SubtitleLanguage("zu", "Zulu")
)

val AVAILABLE_TMDB_LANGUAGES = AVAILABLE_SUBTITLE_LANGUAGES + listOf(
    SubtitleLanguage("en-AU", "English (Australia)"),
    SubtitleLanguage("en-CA", "English (Canada)"),
    SubtitleLanguage("en-GB", "English (United Kingdom)"),
)

private fun isSubtitleLanguageChoice(language: String?): Boolean {
    val normalized = language?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return false
    return normalized != "none" && normalized != SUBTITLE_LANGUAGE_FORCED
}

/**
 * Data class representing subtitle style settings
 */
data class SubtitleStyleSettings(
    val preferredLanguage: String = "en",
    val isPreferredLanguageSystemDefault: Boolean = true,
    val secondaryPreferredLanguage: String? = null,
    val useForcedSubtitles: Boolean = true,
    val showOnlyPreferredLanguages: Boolean = false,
    val stripSdh: Boolean = true,
    val size: Int = 120, // Percentage (50-200)
    val verticalOffset: Int = 5, // Percentage from bottom (-20 to 50)
    val bold: Boolean = false,
    val textColor: Int = Color.White.toArgb(),
    val backgroundColor: Int = Color.Transparent.toArgb(),
    val outlineEnabled: Boolean = true,
    val outlineColor: Int = Color.Black.toArgb(),
    val outlineWidth: Int = OUTLINE_WIDTH_DEFAULT, // 1-5
    val hdrStyleEnabled: Boolean = false,
    val hdrTextColor: Int = Color.White.toArgb(),
    val hdrBrightness: Int = HDR_BRIGHTNESS_DEFAULT, // 0-100, see hdrBrightnessFactor
    val hdrDimPlayerControls: Boolean = false,
    val fontId: String = SubtitleFonts.DEFAULT,
    val backgroundRadius: Int = 0,
    val shadowEnabled: Boolean = false,
    val shadowOpacity: Int = SHADOW_OPACITY_DEFAULT,
    val shadowSize: Int = SHADOW_SIZE_DEFAULT,
    val fileColorBrightness: Float = 1f,
    val customizeAss: Boolean = false
) {
    val hasPreferredSubtitleLanguage: Boolean
        get() = isSubtitleLanguageChoice(preferredLanguage) || isSubtitleLanguageChoice(secondaryPreferredLanguage)

    val filtersToPreferredLanguages: Boolean
        get() = showOnlyPreferredLanguages && hasPreferredSubtitleLanguage

    /**
     * The style to render with: on HDR/Dolby Vision video with the override enabled, the HDR text
     * color replaces the text color and every subtitle color is dimmed by the HDR brightness.
     */
    fun forVideo(isHdrVideo: Boolean): SubtitleStyleSettings {
        if (!isHdrVideo || !hdrStyleEnabled) return this
        val factor = hdrBrightnessFactor(hdrBrightness)
        return copy(
            textColor = scaleColorBrightness(hdrTextColor, factor),
            backgroundColor = scaleColorBrightness(backgroundColor, factor),
            outlineColor = scaleColorBrightness(outlineColor, factor),
            fileColorBrightness = factor
        )
    }

    /**
     * Brightness factor for the player controls and menus drawn over the video: the HDR brightness
     * on HDR/Dolby Vision video when both HDR options are enabled, otherwise full brightness.
     */
    fun playerControlsBrightness(isHdrVideo: Boolean): Float {
        if (!isHdrVideo || !hdrStyleEnabled || !hdrDimPlayerControls) return 1f
        return hdrBrightnessFactor(hdrBrightness)
    }

    /** The style the in-player editors show: on HDR video with the override enabled, its text color is the HDR one. */
    fun editableForVideo(isHdrVideo: Boolean): SubtitleStyleSettings {
        if (!isHdrVideo || !hdrStyleEnabled) return this
        return copy(textColor = hdrTextColor)
    }

    companion object {
        const val HDR_BRIGHTNESS_MIN = 0
        const val HDR_BRIGHTNESS_MAX = 100
        const val HDR_BRIGHTNESS_DEFAULT = 40
        const val BACKGROUND_RADIUS_MAX = 24
        const val OUTLINE_WIDTH_MIN = 1
        const val OUTLINE_WIDTH_MAX = 5
        const val OUTLINE_WIDTH_DEFAULT = 2
        const val SHADOW_OPACITY_DEFAULT = 75
        const val SHADOW_SIZE_MIN = 1
        const val SHADOW_SIZE_MAX = 8
        const val SHADOW_SIZE_DEFAULT = 2
        const val ASS_SIZE_DEFAULT = 100

        /** Maps the 0-100 setting onto 30%-100% of full brightness, so 0 still leaves readable text. */
        private fun hdrBrightnessFactor(brightness: Int): Float =
            (0.7f * brightness.coerceIn(HDR_BRIGHTNESS_MIN, HDR_BRIGHTNESS_MAX) + 30f) / 100f

        private fun scaleColorBrightness(color: Int, factor: Float): Int {
            val alpha = (color ushr 24) and 0xFF
            val red = (((color shr 16) and 0xFF) * factor).toInt()
            val green = (((color shr 8) and 0xFF) * factor).toInt()
            val blue = ((color and 0xFF) * factor).toInt()
            return (alpha shl 24) or (red shl 16) or (green shl 8) or blue
        }
    }
}

/**
 * Data class representing buffer settings
 */
data class BufferSettings(
    val minBufferMs: Int = DEFAULT_MIN_BUFFER_MS,
    val maxBufferMs: Int = DEFAULT_MAX_BUFFER_MS,
    val bufferForPlaybackMs: Int = DEFAULT_BUFFER_FOR_PLAYBACK_MS,
    val bufferForPlaybackAfterRebufferMs: Int = DEFAULT_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS,
    val targetBufferSizeMb: Int = DEFAULT_TARGET_BUFFER_SIZE_MB,
    val backBufferDurationMs: Int = DEFAULT_BACK_BUFFER_DURATION_MS,
    val retainBackBufferFromKeyframe: Boolean = false
) {
    companion object {
        const val DEFAULT_MIN_BUFFER_MS = 15_000
        const val DEFAULT_MAX_BUFFER_MS = 45_000
        const val DEFAULT_BUFFER_FOR_PLAYBACK_MS = 5_000
        const val DEFAULT_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS = 3_000
        const val DEFAULT_TARGET_BUFFER_SIZE_MB: Int = 50
        const val DEFAULT_BACK_BUFFER_DURATION_MS = 0
    }
}

/**
 * Available audio language options
 */
object AudioLanguageOption {
    const val DEFAULT = "default"  // Use media file default
    const val DEVICE = "device"    // Use device locale
    const val ORIGINAL = "original"  // Use content's original language (from TMDB)
}

enum class AudioOutputChannels(
    val settingValue: String,
    val displayLabel: String,
    val channelCount: Int,
    val ffmpegLayoutName: String
) {
    CHANNELS_2_0("2.0", "2.0", 2, "stereo"),
    CHANNELS_2_1("2.1", "2.1", 3, "2.1"),
    CHANNELS_3_0("3.0", "3.0", 3, "3.0"),
    CHANNELS_3_1("3.1", "3.1", 4, "3.1"),
    CHANNELS_4_0("4.0", "4.0", 4, "4.0"),
    CHANNELS_4_1("4.1", "4.1", 5, "4.1"),
    CHANNELS_5_0("5.0", "5.0", 5, "5.0"),
    CHANNELS_5_1("5.1", "5.1", 6, "5.1"),
    CHANNELS_7_0("7.0", "7.0", 7, "7.0"),
    CHANNELS_7_1("7.1", "7.1", 8, "7.1");

    val hasLfe: Boolean get() = settingValue.endsWith(".1")

    companion object {
        val default = CHANNELS_7_1

        fun fromSettingValue(value: String?): AudioOutputChannels {
            return entries.firstOrNull { it.settingValue == value } ?: default
        }
    }
}

enum class SurroundFormatMode {
    AUTO,
    MANUAL;

    companion object {
        fun fromStoredString(value: String?): SurroundFormatMode =
            entries.firstOrNull { it.name == value } ?: AUTO
    }
}

enum class SurroundChannelTarget {
    AUTO,
    CH_2_0,
    CH_5_1,
    CH_7_1;

    companion object {
        fun fromStoredString(value: String?): SurroundChannelTarget =
            entries.firstOrNull { it.name == value } ?: AUTO
    }
}

enum class DeniedCodecHandling {
    DECODE_PCM,
    TRANSCODE_AC3,
    TRANSCODE_EAC3;

    companion object {
        fun fromStoredString(value: String?): DeniedCodecHandling =
            entries.firstOrNull { it.name == value } ?: DECODE_PCM
    }
}

/** LFE share mixed into the other channels when the downmix layout has no LFE channel. */
enum class DownmixLfeLevel(val settingValue: String, val level: Float) {
    OFF("off", 0f),
    HALF("50", 0.5f),
    FULL("100", 1f);

    companion object {
        fun fromSettingValue(value: String?): DownmixLfeLevel {
            return entries.firstOrNull { it.settingValue == value } ?: OFF
        }
    }
}

enum class NightMode(val settingValue: String) {
    OFF("off"),
    LIGHT("light"),
    MEDIUM("medium"),
    STRONG("strong");

    companion object {
        fun fromSettingValue(value: String?): NightMode {
            return entries.firstOrNull { it.settingValue == value } ?: OFF
        }
    }
}

/**
 * Data class representing player settings
 */
data class PlayerSettings(
    val playerPreference: PlayerPreference = PlayerPreference.INTERNAL,
    val internalPlayerEngine: InternalPlayerEngine = InternalPlayerEngine.EXOPLAYER,
    val autoSwitchInternalPlayerOnError: Boolean = false,
    val useLibass: Boolean = true,
    val libassRenderType: LibassRenderType = LibassRenderType.OVERLAY_OPEN_GL,
    val libassRenderScale: LibassRenderScale = LibassRenderScale.FULL,
    val libassRenderMode: LibassRenderMode = LibassRenderMode.DEFAULT,
    val subtitleStyle: SubtitleStyleSettings = SubtitleStyleSettings(),
    val assSubtitleStyle: SubtitleStyleSettings = SubtitleStyleSettings(size = SubtitleStyleSettings.ASS_SIZE_DEFAULT),
    val bufferSettings: BufferSettings = BufferSettings(),
    // Audio settings
    val decoderPriority: Int = 1, // EXTENSION_RENDERER_MODE_ON (0=off, 1=on, 2=prefer)
    val downmixEnabled: Boolean = false,
    val audioOutputChannels: AudioOutputChannels = AudioOutputChannels.default,
    val maintainOriginalAudioOnDownmix: Boolean = true,
    val downmixLfeLevel: DownmixLfeLevel = DownmixLfeLevel.OFF,
    val tunnelingEnabled: Boolean = false,
    val tunnelLosslessAudio: Boolean = false,
    val forceOpticalPassthrough: Boolean = false,
    val forceAudioPassthrough: Boolean = false,
    val useSystemPassthrough: Boolean = false,
    val surroundFormatMode: SurroundFormatMode = SurroundFormatMode.AUTO,
    val surroundChannelTarget: SurroundChannelTarget = SurroundChannelTarget.AUTO,
    val allowAc3Passthrough: Boolean = true,
    val allowEac3Passthrough: Boolean = true,
    val allowTruehdPassthrough: Boolean = true,
    val allowDtsPassthrough: Boolean = true,
    val allowDtshdPassthrough: Boolean = true,
    val allowAacMultichannel: Boolean = true,
    val allowFlacMultichannel: Boolean = true,
    val allowOpusMultichannel: Boolean = true,
    val deniedCodecHandling: DeniedCodecHandling = DeniedCodecHandling.DECODE_PCM,
    val audioRejectionsSeen: Set<String> = emptySet(),
    val audioRejectionsConfirmed: Set<String> = emptySet(),
    val tunnelDeadAudioClasses: Set<String> = emptySet(),
    val tunnelDeadAudioSignature: String? = null,
    val skipSilence: Boolean = false,
    val nightMode: NightMode = NightMode.OFF,
    val audioAmplificationDb: Int = 0,
    val centerMixLevelDb: Int = 0,
    val persistAudioAmplification: Boolean = false,
    val rememberAudioDelayPerDevice: Boolean = true,
    val preferredAudioLanguage: String = AudioLanguageOption.DEVICE,
    val secondaryPreferredAudioLanguage: String? = null,
    val loadingOverlayEnabled: Boolean = true,
    val showPlayerLoadingStatus: Boolean = true,
    val playbackIssueReportsEnabled: Boolean = false,
    val pauseOverlayEnabled: Boolean = true,
    val osdClockEnabled: Boolean = true,
    val skipIntroEnabled: Boolean = true,
    val parentalGuideEnabled: Boolean = true,
    val autoSkipSegmentTypes: Set<AutoSkipSegmentType> = emptySet(),
    // Dolby Vision settings (libdovi conversion). dv7HandlingMode == HDR10_BASE_LAYER
    // replaces the legacy mapDV7ToHevc boolean (strip DV7, play HEVC base layer).
    val dv5ToDv81Enabled: Boolean = false,
    val dv7ToDv81PreserveMappingEnabled: Boolean = false,
    val dv7HandlingMode: Dv7HandlingMode = Dv7HandlingMode.AUTO,
    // Experimental libdovi conversion-mode override. -1 = auto (use the
    // profile-driven auto-pick); 0..4 = force that exact libdovi mode
    // (0 copy, 1 MEL, 2 8.1 no-op, 3 8.4 static, 4 8.1 preserve-mapping).
    // Only honored when dv7HandlingMode is OFF or DV81_LIBDOVI.
    val dv7LibdoviModeOverride: Int = -1,
    val stripHdr10PlusSei: Boolean = false,
    /**
     * Chapters on the progress bar and in the chapters panel, for both engines. ExoPlayer reads
     * Matroska chapters itself over HTTP; mpv lists them. Chapters still feed skip intro when off.
     */
    val exoChaptersEnabled: Boolean = false,
    /** The current chapter's title above the progress bar, when chapters are shown. */
    val chapterTitleEnabled: Boolean = true,
    val mpvHi10pGnextSoftwareFallbackEnabled: Boolean = false,
    val mpvHardwareDecodeMode: MpvHardwareDecodeMode = MpvHardwareDecodeMode.HARDWARE_DIRECT,
    // Display settings
    val frameRateMatchingMode: FrameRateMatchingMode = FrameRateMatchingMode.OFF,
    val resolutionMatchingEnabled: Boolean = false,
    // Stream selection settings
    val streamAutoPlayMode: StreamAutoPlayMode = StreamAutoPlayMode.MANUAL,
    val streamAutoPlaySource: StreamAutoPlaySource = StreamAutoPlaySource.ALL_SOURCES,
    val streamAutoPlaySelectedAddons: Set<String> = emptySet(),
    val streamAutoPlaySelectedPlugins: Set<String> = emptySet(),
    val streamAutoPlayRegex: String = "",
    val postPlayRecommendationsEnabled: Boolean = true,
    val postPlayMovieThresholdPercent: Int = DEFAULT_POST_PLAY_MOVIE_THRESHOLD_PERCENT,
    val streamAutoPlayNextEpisodeEnabled: Boolean = false,
    val streamAutoPlayNextEpisodeFallbackEnabled: Boolean = true,
    val streamAutoPlayFallbackOnFailure: Boolean = false,
    val streamAutoPlayFallbackMaxSources: Int = DEFAULT_SOURCE_FALLBACK_MAX_SOURCES,
    val streamAutoPlayFallbackStartupTimeoutSeconds: Int = DEFAULT_SOURCE_STARTUP_TIMEOUT_SECONDS,
    val streamAutoPlayPreferBingeGroupForNextEpisode: Boolean = true,
    val streamAutoPlayReuseBingeGroup: Boolean = false,
    val streamAutoPlayTimeoutSeconds: Int = 10,
    val preloadNextEpisodeSources: Boolean = false,
    val stillWatchingEnabled: Boolean = false,
    val stillWatchingEpisodeThreshold: Int = DEFAULT_STILL_WATCHING_EPISODE_THRESHOLD,
    val nextEpisodeThresholdMode: NextEpisodeThresholdMode = NextEpisodeThresholdMode.PERCENTAGE,
    val nextEpisodeThresholdPercent: Float = 99f,
    val nextEpisodeThresholdMinutesBeforeEnd: Float = 2f,
    val streamReuseLastLinkEnabled: Boolean = true,
    val streamReuseLastLinkCacheHours: Int = 1,
    val externalPlayerForwardSubtitles: Boolean = false,
    val externalPlayerSendSkipSegments: Boolean = false,
    val subtitleOrganizationMode: SubtitleOrganizationMode = SubtitleOrganizationMode.NONE,

    // Networking
    val bufferEngineEnabled: Boolean = false,
    val parallelNetworkEnabled: Boolean = false,
    /** When true the device memory budget caps the buffer; when false Target Buffer Size drives it. */
    val bufferBudgetManaged: Boolean = DEFAULT_BUFFER_BUDGET_MANAGED,
    /** When true, target buffer slider max is raised to 2GB regardless of device memory. */
    val allowLargeTargetBuffer: Boolean = DEFAULT_ALLOW_LARGE_TARGET_BUFFER,
    val vodCacheEnabled: Boolean = DEFAULT_VOD_CACHE_ENABLED,
    val vodCacheSizeMode: VodCacheSizeMode = DEFAULT_VOD_CACHE_SIZE_MODE,
    val vodCacheSizeMb: Int = DEFAULT_VOD_CACHE_SIZE_MB,
    val useParallelConnections: Boolean = DEFAULT_USE_PARALLEL_CONNECTIONS,
    val parallelConnectionCount: Int = DEFAULT_PARALLEL_CONNECTION_COUNT,
    val parallelChunkSizeKb: Int = DEFAULT_PARALLEL_CHUNK_SIZE_KB,
    val enableHttp2: Boolean = DEFAULT_ENABLE_HTTP2,
    val enableBufferLogs: Boolean = false,
    val resizeMode: Int = 0,
    // Nuvio ExoPlayer Performance Mode
    val nuvioPerformanceModeEnabled: Boolean = DEFAULT_NUVIO_PERFORMANCE_MODE_ENABLED
) {
    /** Prefer FFmpeg/extension audio decoder (EXTENSION_RENDERER_MODE_PREFER). */
    val isPreferAppDecoder: Boolean
        get() = decoderPriority == 2

    /**
     * Falling back to the next matching source applies only while auto source selection picks the
     * stream and the internal player plays it.
     */
    val streamAutoPlayFallbackActive: Boolean
        get() = streamAutoPlayFallbackOnFailure &&
            streamAutoPlayMode != StreamAutoPlayMode.MANUAL &&
            playerPreference != PlayerPreference.EXTERNAL

    /** FFmpeg downmix only runs when the app decoder is preferred. */
    val effectiveDownmixEnabled: Boolean
        get() = downmixEnabled && isPreferAppDecoder

    /**
     * Tunneled playback cannot share the FFmpeg audio path. Prefer-app decoder
     * (required for downmix) plus tunneling races at startup and playback never begins.
     */
    val isTunnelingCompatible: Boolean
        get() = !isPreferAppDecoder

    val effectiveTunnelingEnabled: Boolean
        get() = tunnelingEnabled && isTunnelingCompatible

    /** Skip silence runs in the PCM audio processor chain and requires the app decoder path. */
    val effectiveSkipSilence: Boolean
        get() = skipSilence && isPreferAppDecoder

    /** Tunneled playback bypasses ExoPlayer audio processors. */
    val effectiveNightMode: NightMode
        get() = if (effectiveTunnelingEnabled) NightMode.OFF else nightMode

    /** Tunneled playback bypasses the video effects pipeline, so overlay is the only option. */
    val effectiveLibassRenderMode: LibassRenderMode
        get() = if (effectiveTunnelingEnabled) LibassRenderMode.OVERLAY else libassRenderMode

    companion object {
        /** How many further sources falling back may try after the auto-selected one fails. */
        const val DEFAULT_SOURCE_FALLBACK_MAX_SOURCES = 3
        const val MIN_SOURCE_FALLBACK_MAX_SOURCES = 1
        const val MAX_SOURCE_FALLBACK_MAX_SOURCES = 10
        /** How long a source may take to start before falling back treats it as failed, in seconds. */
        const val DEFAULT_SOURCE_STARTUP_TIMEOUT_SECONDS = 15
        const val MIN_SOURCE_STARTUP_TIMEOUT_SECONDS = 5
        const val MAX_SOURCE_STARTUP_TIMEOUT_SECONDS = 45
        const val SOURCE_STARTUP_TIMEOUT_SECONDS_STEP = 5
        const val DEFAULT_STILL_WATCHING_EPISODE_THRESHOLD = 3
        const val MIN_STILL_WATCHING_EPISODE_THRESHOLD = 2
        const val MAX_STILL_WATCHING_EPISODE_THRESHOLD = 6
        const val DEFAULT_POST_PLAY_MOVIE_THRESHOLD_PERCENT = 96
        const val MIN_POST_PLAY_MOVIE_THRESHOLD_PERCENT = 80
        const val MAX_POST_PLAY_MOVIE_THRESHOLD_PERCENT = 100

        const val STREAM_AUTOPLAY_TIMEOUT_UNLIMITED = Int.MAX_VALUE

        val STREAM_AUTOPLAY_TIMEOUT_VALUES: List<Int> =
            listOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 15, 20, 25, 30, STREAM_AUTOPLAY_TIMEOUT_UNLIMITED)

        fun applyLegacyTimeoutSentinelMigration(stored: Int?): Int {
            val raw = stored ?: 3
            if (raw == 11) return STREAM_AUTOPLAY_TIMEOUT_UNLIMITED
            if (raw in STREAM_AUTOPLAY_TIMEOUT_VALUES) return raw
            return STREAM_AUTOPLAY_TIMEOUT_VALUES
                .filter { it != STREAM_AUTOPLAY_TIMEOUT_UNLIMITED }
                .minBy { kotlin.math.abs(it.toLong() - raw.toLong()) }
        }

        fun isBoundedTimeout(timeoutSeconds: Int): Boolean =
            timeoutSeconds > 0 && timeoutSeconds != STREAM_AUTOPLAY_TIMEOUT_UNLIMITED

        const val DEFAULT_BUFFER_BUDGET_MANAGED = false
        const val DEFAULT_ALLOW_LARGE_TARGET_BUFFER = false
        const val LARGE_TARGET_BUFFER_MAX_MB = 2048
        const val DEFAULT_VOD_CACHE_ENABLED = false
        const val DEFAULT_VOD_CACHE_SIZE_MB = 500
        const val MIN_VOD_CACHE_SIZE_MB = 100
        const val MAX_VOD_CACHE_SIZE_MB = 65_536
        val DEFAULT_VOD_CACHE_SIZE_MODE: VodCacheSizeMode = VodCacheSizeMode.AUTO
        const val DEFAULT_USE_PARALLEL_CONNECTIONS = false
        const val DEFAULT_PARALLEL_CONNECTION_COUNT = 2
        const val DEFAULT_PARALLEL_CHUNK_SIZE_KB = 16 * 1024
        const val MIN_PARALLEL_CONNECTION_COUNT = 2
        const val MAX_PARALLEL_CONNECTION_COUNT = 4
        const val MIN_PARALLEL_CHUNK_SIZE_KB = 256
        const val MAX_PARALLEL_CHUNK_SIZE_KB = 128 * 1024
        const val DEFAULT_ENABLE_HTTP2 = false
        const val DEFAULT_NUVIO_PERFORMANCE_MODE_ENABLED = false
    }
}

enum class StreamAutoPlayMode {
    MANUAL, FIRST_STREAM, REGEX_MATCH
}

enum class StreamAutoPlaySource {
    ALL_SOURCES, INSTALLED_ADDONS_ONLY, ENABLED_PLUGINS_ONLY
}

enum class VodCacheSizeMode {
    AUTO, MANUAL
}

enum class FrameRateMatchingMode {
    OFF, START, START_STOP
}

enum class NextEpisodeThresholdMode {
    PERCENTAGE, MINUTES_BEFORE_END
}

enum class SubtitleOrganizationMode {
    NONE, BY_LANGUAGE, BY_ADDON
}


enum class MpvHardwareDecodeMode {
    LEGACY_DIRECT_COPY, AUTO_SAFE, HARDWARE_COPY, HARDWARE_DIRECT, DISABLED
}

enum class AutoSkipSegmentType(val storedValue: String) {
    INTRO("intro"),
    RECAP("recap"),
    OUTRO("outro"),
    MOVIE_CREDITS("movie-credits");

    companion object {
        fun fromStoredValue(value: String): AutoSkipSegmentType? =
            values().firstOrNull { it.storedValue == value }

        fun fromSkipIntervalType(type: String): AutoSkipSegmentType? = when (type.trim().lowercase()) {
            "op", "opening", "mixed-op", "intro" -> INTRO
            "recap" -> RECAP
            "ed", "ending", "mixed-ed", "outro", "credits" -> OUTRO
            "movie-credits" -> MOVIE_CREDITS
            else -> null
        }
    }
}

enum class PlayerPreference {
    INTERNAL, EXTERNAL, ASK_EVERY_TIME
}

enum class InternalPlayerEngine {
    EXOPLAYER,
    MVP_PLAYER,
    AUTO
}

enum class LibassRenderType {
    // Legacy values kept for backward compatibility with persisted preferences.
    // The new libass module always uses the SurfaceView atlas pipeline.
    CUES, EFFECTS_CANVAS, EFFECTS_OPEN_GL, OVERLAY_CANVAS, OVERLAY_OPEN_GL;

    companion object {
        val DEFAULT = OVERLAY_OPEN_GL
    }
}

/**
 * Subtitle render resolution for the libass atlas pipeline. Lowering the scale
 * reduces rasterization cost (proportional to pixel area) at the expense of
 * sharpness - GL upscales the result to the full surface. Useful on weak TV
 * hardware where heavy typesetting exceeds the frame budget at full resolution.
 */
enum class LibassRenderScale(val scale: Float, val label: String) {
    FULL(1.0f, "1:1"),
    THREE_QUARTER(0.75f, "\u00BE"),
    HALF(0.5f, "\u00BD"),
    THIRD(0.33f, "\u2153"),
    QUARTER(0.25f, "\u00BC")
}

/**
 * How libass subtitles are rendered relative to the video surface.
 *
 * setVideoEffects forces DefaultVideoFrameProcessor into the ExoPlayer pipeline.
 * On devices that support HDR output (e.g. TCL MediaTek API 34), this processor
 * tone-maps HDR to SDR. Skipping setVideoEffects keeps the default video path
 * and preserves HDR passthrough.
 *
 * - VIDEO_EFFECT: subtitles drawn onto each video frame (frame-accurate timing).
 *   HDR content is tone-mapped to SDR because DefaultVideoFrameProcessor is active.
 * - OVERLAY: subtitles rendered on a separate SurfaceView layer. HDR passthrough
 *   is preserved but subtitle timing may not be perfectly accurate on some TVs.
 */
enum class LibassRenderMode {
    /** Preserves HDR output; subtitles may have a timing offset on TV hardware. */
    OVERLAY,
    /** Frame-accurate subtitles; HDR tone-mapped to SDR. */
    VIDEO_EFFECT;

    companion object {
        val DEFAULT = OVERLAY

        fun fromStoredString(value: String?): LibassRenderMode = when (value) {
            VIDEO_EFFECT.name -> VIDEO_EFFECT
            OVERLAY.name -> OVERLAY
            else -> DEFAULT
        }
    }
}
/**
 * How DV7 streams should be handled at playback time.
 *
 * AUTO is the recommended default; it queries display capabilities and
 * routes via [com.nuvio.tv.core.player.DolbyVisionBaseLayerPolicy].
 *
 * The other three values bypass the policy and apply unconditionally:
 * - HDR10_BASE_LAYER: ignore DV metadata, play HEVC base layer
 * - DV81_LIBDOVI: libdovi DV7 to DV8.1 conversion
 *   STRIP_DV: libdovi DV stripping
 * - OFF: pass DV7 through untouched (may glitch on hardware lacking DV7 support)
 */
enum class Dv7HandlingMode {
    AUTO,
    HDR10_BASE_LAYER,
    DV81_LIBDOVI,
    STRIP_DV,
    OFF;

    companion object {
        /** Tolerant string parser used by the DataStore. */
        fun fromStoredString(value: String?): Dv7HandlingMode = when (value) {
            AUTO.name -> AUTO
            HDR10_BASE_LAYER.name -> HDR10_BASE_LAYER
            DV81_LIBDOVI.name -> DV81_LIBDOVI
            STRIP_DV.name -> STRIP_DV
            OFF.name -> OFF
            else -> AUTO
        }
    }
}
@OptIn(ExperimentalCoroutinesApi::class)
@Singleton
class PlayerSettingsDataStore @Inject constructor(
    private val factory: ProfileDataStoreFactory,
    private val profileManager: ProfileManager,
    @ApplicationContext private val context: Context
) {
    companion object {
        private const val FEATURE = "player_settings"
        internal const val DIAGNOSTICS_FEATURE = "playback_diagnostics"
        private const val AUDIO_AMPLIFICATION_DB_MIN = 0
        private const val AUDIO_AMPLIFICATION_DB_MAX = 10
        private const val CENTER_MIX_LEVEL_DB_MIN = -10
        private const val CENTER_MIX_LEVEL_DB_MAX = 30
    }

    private fun store(profileId: Int = profileManager.activeProfileId.value) =
        factory.get(profileId, FEATURE)

    private fun diagnosticsStore(profileId: Int = profileManager.activeProfileId.value) =
        factory.get(profileId, DIAGNOSTICS_FEATURE)

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // Keys
    private val playerPreferenceKey = stringPreferencesKey("player_preference")
    private val internalPlayerEngineKey = stringPreferencesKey("internal_player_engine")
    private val autoSwitchInternalPlayerOnErrorKey = booleanPreferencesKey("auto_switch_internal_player_on_error")
    private val useLibassKey = booleanPreferencesKey("use_libass")
    private val libassRenderTypeKey = stringPreferencesKey("libass_render_type")
    private val libassRenderScaleKey = stringPreferencesKey("libass_render_scale")
    private val libassRenderModeKey = stringPreferencesKey("libass_render_mode")
    private val decoderPriorityKey = intPreferencesKey("decoder_priority")
    private val downmixEnabledKey = booleanPreferencesKey("downmix_enabled")
    private val audioOutputChannelsKey = stringPreferencesKey("audio_output_channels")
    private val maintainOriginalAudioOnDownmixKey =
        booleanPreferencesKey("maintain_original_audio_on_downmix")
    private val downmixLfeLevelKey = stringPreferencesKey("downmix_lfe_level")
    private val downmixNormalizationEnabledLegacyKey =
        booleanPreferencesKey("downmix_normalization_enabled")
    private val tunnelingEnabledKey = booleanPreferencesKey("tunneling_enabled")
    private val tunnelLosslessAudioKey = booleanPreferencesKey("tunnel_lossless_audio")
    private val forceOpticalPassthroughKey = booleanPreferencesKey("force_optical_passthrough")
    private val forceAudioPassthroughKey = booleanPreferencesKey("force_audio_passthrough")
    private val useSystemPassthroughKey = booleanPreferencesKey("use_system_passthrough")
    private val surroundFormatModeKey = stringPreferencesKey("surround_format_mode")
    private val surroundChannelTargetKey = stringPreferencesKey("surround_channel_target")
    private val allowAc3PassthroughKey = booleanPreferencesKey("allow_ac3_passthrough")
    private val allowEac3PassthroughKey = booleanPreferencesKey("allow_eac3_passthrough")
    private val allowTruehdPassthroughKey = booleanPreferencesKey("allow_truehd_passthrough")
    private val allowDtsPassthroughKey = booleanPreferencesKey("allow_dts_passthrough")
    private val allowDtshdPassthroughKey = booleanPreferencesKey("allow_dtshd_passthrough")
    private val allowAacMultichannelKey = booleanPreferencesKey("allow_aac_multichannel")
    private val allowFlacMultichannelKey = booleanPreferencesKey("allow_flac_multichannel")
    private val allowOpusMultichannelKey = booleanPreferencesKey("allow_opus_multichannel")
    private val deniedCodecHandlingKey = stringPreferencesKey("denied_codec_handling")
    private val audioRejectionsSeenKey = stringSetPreferencesKey("audio_rejections_seen")
    private val audioRejectionsConfirmedKey = stringSetPreferencesKey("audio_rejections_confirmed")
    private val tunnelDeadAudioClassesKey = stringSetPreferencesKey("tunnel_dead_audio_classes")
    private val tunnelDeadAudioSignatureKey = stringPreferencesKey("tunnel_dead_audio_signature")
    private val skipSilenceKey = booleanPreferencesKey("skip_silence")
    private val nightModeKey = stringPreferencesKey("night_mode")
    private val audioAmplificationDbKey = intPreferencesKey("audio_amplification_db")
    private val centerMixLevelDbKey = intPreferencesKey("center_mix_level_db")
    private val persistAudioAmplificationKey = booleanPreferencesKey("persist_audio_amplification")
    private val rememberAudioDelayPerDeviceKey = booleanPreferencesKey("remember_audio_delay_per_device")
    private val preferredAudioLanguageKey = stringPreferencesKey("preferred_audio_language")
    private val secondaryPreferredAudioLanguageKey = stringPreferencesKey("secondary_preferred_audio_language")
    private val loadingOverlayEnabledKey = booleanPreferencesKey("loading_overlay_enabled")
    private val showPlayerLoadingStatusKey = booleanPreferencesKey("show_player_loading_status")
    private val playbackIssueReportsEnabledKey = booleanPreferencesKey("playback_issue_reports_enabled")
    private val pauseOverlayEnabledKey = booleanPreferencesKey("pause_overlay_enabled")
    private val osdClockEnabledKey = booleanPreferencesKey("osd_clock_enabled")
    private val skipIntroEnabledKey = booleanPreferencesKey("skip_intro_enabled")
    private val parentalGuideEnabledKey = booleanPreferencesKey("parental_guide_enabled")
    private val autoSkipSegmentTypesKey = stringSetPreferencesKey("auto_skip_segment_types")

    // DV Keys
    // NOTE: pref-key STRINGS retain the legacy `experimental_*` names so users upgrading
    // from older versions don't lose their saved DV5/preserve-mapping toggle state. Only
    // the Kotlin var names here and the PlayerSettings field names were de-experimentalized.
    private val dv5ToDv81EnabledKey = booleanPreferencesKey("experimental_dv5_to_dv81_enabled")
    private val dv7ToDv81PreserveMappingEnabledKey = booleanPreferencesKey("experimental_dv7_to_dv81_preserve_mapping_enabled")
    private val dv7HandlingModeKey = stringPreferencesKey("dv7_handling_mode")
    // Legacy "DV7 - HEVC" boolean, read only to migrate existing users to HDR10_BASE_LAYER.
    private val legacyMapDv7ToHevcKey = booleanPreferencesKey("map_dv7_to_hevc")
    private val dv7LibdoviModeOverrideKey = intPreferencesKey("dv7_libdovi_mode_override")
    private val stripHdr10PlusSeiKey = booleanPreferencesKey("strip_hdr10plus_sei")
    private val exoChaptersEnabledKey = booleanPreferencesKey("exo_chapters_enabled")
    private val chapterTitleEnabledKey = booleanPreferencesKey("chapter_title_enabled")
    private val mpvHi10pGnextSoftwareFallbackEnabledKey =
        booleanPreferencesKey("mpv_hi10p_gnext_software_fallback_enabled")
    private val mpvHardwareDecodeModeKey = stringPreferencesKey("mpv_hardware_decode_mode")
    private val frameRateMatchingKey = booleanPreferencesKey("frame_rate_matching")
    private val frameRateMatchingModeKey = stringPreferencesKey("frame_rate_matching_mode")
    private val resolutionMatchingEnabledKey = booleanPreferencesKey("resolution_matching_enabled")
    private val streamAutoPlayModeKey = stringPreferencesKey("stream_auto_play_mode")
    private val streamAutoPlaySourceKey = stringPreferencesKey("stream_auto_play_source")
    private val streamAutoPlaySelectedAddonsKey = stringSetPreferencesKey("stream_auto_play_selected_addons")
    private val streamAutoPlaySelectedPluginsKey = stringSetPreferencesKey("stream_auto_play_selected_plugins")
    private val streamAutoPlayRegexKey = stringPreferencesKey("stream_auto_play_regex")
    private val postPlayRecommendationsEnabledKey = booleanPreferencesKey("post_play_recommendations_enabled")
    private val postPlayMovieThresholdPercentKey = intPreferencesKey("post_play_movie_threshold_percent")
    private val streamAutoPlayNextEpisodeEnabledKey = booleanPreferencesKey("stream_auto_play_next_episode_enabled")
    private val streamAutoPlayNextEpisodeFallbackEnabledKey = booleanPreferencesKey("stream_auto_play_next_episode_fallback_enabled")
    private val streamAutoPlayFallbackOnFailureKey = booleanPreferencesKey("stream_auto_play_fallback_on_failure")
    private val streamAutoPlayFallbackMaxSourcesKey = intPreferencesKey("stream_auto_play_fallback_max_sources")
    private val streamAutoPlayFallbackStartupTimeoutSecondsKey =
        intPreferencesKey("stream_auto_play_fallback_startup_timeout_seconds")
    private val streamAutoPlayPreferBingeGroupForNextEpisodeKey = booleanPreferencesKey("stream_auto_play_prefer_bingegroup_next_episode")
    private val streamAutoPlayReuseBingeGroupKey = booleanPreferencesKey("stream_auto_play_reuse_binge_group")
    private val streamAutoPlayTimeoutSecondsKey = intPreferencesKey("stream_auto_play_timeout_seconds")
    private val preloadNextEpisodeSourcesKey = booleanPreferencesKey("preload_next_episode_sources")
    private val stillWatchingEnabledKey = booleanPreferencesKey("still_watching_enabled")
    private val stillWatchingEpisodeThresholdKey = intPreferencesKey("still_watching_episode_threshold")
    private val nextEpisodeThresholdModeKey = stringPreferencesKey("next_episode_threshold_mode")
    private val nextEpisodeThresholdPercentLegacyKey = intPreferencesKey("next_episode_threshold_percent")
    private val nextEpisodeThresholdMinutesBeforeEndLegacyKey = intPreferencesKey("next_episode_threshold_minutes_before_end")
    private val nextEpisodeThresholdPercentKey = floatPreferencesKey("next_episode_threshold_percent_v2")
    private val nextEpisodeThresholdMinutesBeforeEndKey = floatPreferencesKey("next_episode_threshold_minutes_before_end_v2")
    private val streamReuseLastLinkEnabledKey = booleanPreferencesKey("stream_reuse_last_link_enabled")
    private val streamReuseLastLinkCacheHoursKey = intPreferencesKey("stream_reuse_last_link_cache_hours")
    private val externalPlayerForwardSubtitlesKey = booleanPreferencesKey("external_player_forward_subtitles")
    private val externalPlayerSendSkipSegmentsKey = booleanPreferencesKey("external_player_send_skip_segments")
    private val subtitleOrganizationModeKey = stringPreferencesKey("subtitle_organization_mode")

    // Network Keys
    private val vodCacheEnabledKey = booleanPreferencesKey("vod_cache_enabled")
    private val vodCacheSizeModeKey = stringPreferencesKey("vod_cache_size_mode")
    private val vodCacheSizeMbKey = intPreferencesKey("vod_cache_size_mb")
    private val useParallelConnectionsKey = booleanPreferencesKey("use_parallel_connections")
    private val bufferEngineEnabledKey = booleanPreferencesKey("buffer_engine_enabled")
    private val parallelNetworkEnabledKey = booleanPreferencesKey("parallel_network_enabled")
    private val allowLargeTargetBufferKey = booleanPreferencesKey("allow_large_target_buffer")
    private val bufferBudgetManagedKey = booleanPreferencesKey("buffer_budget_managed")
    private val parallelConnectionCountKey = intPreferencesKey("parallel_connection_count")
    private val parallelChunkSizeMbKey = intPreferencesKey("parallel_chunk_size_mb")
    private val parallelChunkSizeKbKey = intPreferencesKey("parallel_chunk_size_kb")
    private val enableHttp2Key = booleanPreferencesKey("enable_http2")
    private val lastPlaybackDiagnosticsKey = stringPreferencesKey("last_playback_diagnostics_json")

    private val enableBufferLogsKey = booleanPreferencesKey("enable_buffer_logs")
    private val resizeModeKey = intPreferencesKey("resize_mode")

    // Subtitle style keys
    private val subtitlePreferredLanguageKey = stringPreferencesKey("subtitle_preferred_language")
    private val subtitleSecondaryLanguageKey = stringPreferencesKey("subtitle_secondary_language")
    private val subtitleUseForcedSubtitlesKey = booleanPreferencesKey("subtitle_use_forced_subtitles")
    private val subtitleShowOnlyPreferredLanguagesKey = booleanPreferencesKey("subtitle_show_only_preferred_languages")
    private val subtitleStripSdhKey = booleanPreferencesKey("subtitle_strip_sdh")
    private val subtitleSizeKey = intPreferencesKey("subtitle_size")
    private val subtitleVerticalOffsetKey = intPreferencesKey("subtitle_vertical_offset")
    private val subtitleBoldKey = booleanPreferencesKey("subtitle_bold")
    private val subtitleTextColorKey = intPreferencesKey("subtitle_text_color")
    private val subtitleBackgroundColorKey = intPreferencesKey("subtitle_background_color")
    private val subtitleOutlineEnabledKey = booleanPreferencesKey("subtitle_outline_enabled")
    private val subtitleOutlineColorKey = intPreferencesKey("subtitle_outline_color")
    private val subtitleOutlineWidthKey = intPreferencesKey("subtitle_outline_width")
    private val subtitleHdrStyleEnabledKey = booleanPreferencesKey("subtitle_hdr_style_enabled")
    private val subtitleHdrTextColorKey = intPreferencesKey("subtitle_hdr_text_color")
    private val subtitleHdrBrightnessKey = intPreferencesKey("subtitle_hdr_brightness")
    private val subtitleHdrDimPlayerControlsKey = booleanPreferencesKey("subtitle_hdr_dim_player_controls")
    private val subtitleFontIdKey = stringPreferencesKey("subtitle_font_id")
    private val subtitleBackgroundRadiusKey = intPreferencesKey("subtitle_background_radius")
    private val subtitleShadowEnabledKey = booleanPreferencesKey("subtitle_shadow_enabled")
    private val subtitleShadowOpacityKey = intPreferencesKey("subtitle_shadow_opacity")
    private val subtitleShadowSizeKey = intPreferencesKey("subtitle_shadow_size")
    private val subtitleCustomizeAssKey = booleanPreferencesKey("subtitle_customize_ass")
    private val assSubtitleSizeKey = intPreferencesKey("ass_subtitle_size")
    private val assSubtitleVerticalOffsetKey = intPreferencesKey("ass_subtitle_vertical_offset")
    private val assSubtitleBoldKey = booleanPreferencesKey("ass_subtitle_bold")
    private val assSubtitleTextColorKey = intPreferencesKey("ass_subtitle_text_color")
    private val assSubtitleBackgroundColorKey = intPreferencesKey("ass_subtitle_background_color")
    private val assSubtitleOutlineEnabledKey = booleanPreferencesKey("ass_subtitle_outline_enabled")
    private val assSubtitleOutlineColorKey = intPreferencesKey("ass_subtitle_outline_color")
    private val assSubtitleOutlineWidthKey = intPreferencesKey("ass_subtitle_outline_width")
    private val assSubtitleFontIdKey = stringPreferencesKey("ass_subtitle_font_id")
    private val assSubtitleBackgroundRadiusKey = intPreferencesKey("ass_subtitle_background_radius")
    private val assSubtitleShadowEnabledKey = booleanPreferencesKey("ass_subtitle_shadow_enabled")
    private val assSubtitleShadowOpacityKey = intPreferencesKey("ass_subtitle_shadow_opacity")
    private val assSubtitleShadowSizeKey = intPreferencesKey("ass_subtitle_shadow_size")

    // Buffer settings keys
    private val minBufferMsKey = intPreferencesKey("min_buffer_ms")
    private val maxBufferMsKey = intPreferencesKey("max_buffer_ms")
    private val bufferForPlaybackMsKey = intPreferencesKey("buffer_for_playback_ms")
    private val bufferForPlaybackAfterRebufferMsKey = intPreferencesKey("buffer_for_playback_after_rebuffer_ms")
    private val targetBufferSizeMbKey = intPreferencesKey("target_buffer_size_mb")
    private val backBufferDurationMsKey = intPreferencesKey("back_buffer_duration_ms")
    private val retainBackBufferFromKeyframeKey = booleanPreferencesKey("retain_back_buffer_from_keyframe")
    private val nuvioPerformanceModeEnabledKey = booleanPreferencesKey("nuvio_performance_mode_enabled")

    private val migrationLoadControlDefaultsAlignedDoneKey = booleanPreferencesKey("migration_load_control_defaults_aligned_done")
    private val migrationLoadControlDefaultsRetunedDoneKey = booleanPreferencesKey("migration_load_control_defaults_retuned_done")
    private val migrationLoadControlMinBufferRetunedDoneKey = booleanPreferencesKey("migration_load_control_min_buffer_retuned_done")
    private val migrationVodCacheSplitDoneKey = booleanPreferencesKey("migration_vod_cache_split_done")
    private val migrationBackBufferDurationBumpedDoneKey = booleanPreferencesKey("migration_back_buffer_duration_bumped_done")
    private val migrationMaxBufferBumpedDoneKey = booleanPreferencesKey("migration_max_buffer_bumped_done")
    private val migrationTargetBufferSizeBumpedDoneKey = booleanPreferencesKey("migration_target_buffer_size_bumped_done")
    private val migrationAfterRebufferLoweredDoneKey = booleanPreferencesKey("migration_after_rebuffer_lowered_done")
    private val migrationBackBufferDurationReducedDoneKey = booleanPreferencesKey("migration_back_buffer_duration_reduced_done")
    private val migrationTargetBufferSizeReducedDoneKey = booleanPreferencesKey("migration_target_buffer_size_reduced_done")
    private val migrationAllowLargeTargetBufferOffDoneKey = booleanPreferencesKey("migration_allow_large_target_buffer_off_done")
    private val migrationBufferBudgetManagedExoDoneKey = booleanPreferencesKey("migration_buffer_budget_managed_exo_done")
    private val migrationVodCacheBackBufferZeroedDoneKey = booleanPreferencesKey("migration_vod_cache_back_buffer_zeroed_done")
    init {
        ioScope.launch {
            profileManager.activeProfileId.collect { pid ->
                migrateProfile(pid)
            }
        }
    }

    private suspend fun migrateProfile(profileId: Int) {
        factory.get(profileId, FEATURE).edit { prefs ->
                val loadControlMigrated = prefs[migrationLoadControlDefaultsAlignedDoneKey] ?: false
                if (!loadControlMigrated) {
                    val currentMin = prefs[minBufferMsKey]
                    val currentMax = prefs[maxBufferMsKey]
                    val legacyDefaultsDetected = (currentMin == null && currentMax == null) || (currentMin == 15_000 && currentMax == 25_000)
                    if (legacyDefaultsDetected) {
                        prefs[minBufferMsKey] = BufferSettings.DEFAULT_MIN_BUFFER_MS
                        prefs[maxBufferMsKey] = BufferSettings.DEFAULT_MAX_BUFFER_MS
                    }
                    prefs[migrationLoadControlDefaultsAlignedDoneKey] = true
                }

                val loadControlRetuned = prefs[migrationLoadControlDefaultsRetunedDoneKey] ?: false
                if (!loadControlRetuned) {
                    val currentMin = prefs[minBufferMsKey]
                    val currentMax = prefs[maxBufferMsKey]
                    val currentPlayback = prefs[bufferForPlaybackMsKey]
                    val currentPlaybackAfterRebuffer = prefs[bufferForPlaybackAfterRebufferMsKey]
                    val currentTargetBuffer = prefs[targetBufferSizeMbKey]

                    val previousDefaultsDetected = currentMin == 50_000 && currentMax == 50_000 && currentPlayback == 2_500 && currentPlaybackAfterRebuffer == 5_000 && currentTargetBuffer == 0
                    val olderDefaultsDetected = currentMin == 15_000 && currentMax == 25_000

                    if (previousDefaultsDetected || olderDefaultsDetected) {
                        prefs[minBufferMsKey] = BufferSettings.DEFAULT_MIN_BUFFER_MS
                        prefs[maxBufferMsKey] = BufferSettings.DEFAULT_MAX_BUFFER_MS
                        prefs[bufferForPlaybackMsKey] = BufferSettings.DEFAULT_BUFFER_FOR_PLAYBACK_MS
                        prefs[bufferForPlaybackAfterRebufferMsKey] = BufferSettings.DEFAULT_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS
                        prefs[targetBufferSizeMbKey] = BufferSettings.DEFAULT_TARGET_BUFFER_SIZE_MB
                    }
                    prefs[migrationLoadControlDefaultsRetunedDoneKey] = true
                }

                val minBufferRetuned = prefs[migrationLoadControlMinBufferRetunedDoneKey] ?: false
                if (!minBufferRetuned) {
                    val currentMin = prefs[minBufferMsKey]
                    val currentMax = prefs[maxBufferMsKey]
                    val currentPlayback = prefs[bufferForPlaybackMsKey]
                    val currentPlaybackAfterRebuffer = prefs[bufferForPlaybackAfterRebufferMsKey]
                    val currentTargetBuffer = prefs[targetBufferSizeMbKey]
                    val currentBackBuffer = prefs[backBufferDurationMsKey]
                    val currentRetainBackBuffer = prefs[retainBackBufferFromKeyframeKey]

                    val previousRetunedDefaultsDetected = currentMin == 50_000 && currentMax == 50_000 && currentPlayback == BufferSettings.DEFAULT_BUFFER_FOR_PLAYBACK_MS && currentPlaybackAfterRebuffer == BufferSettings.DEFAULT_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS && currentTargetBuffer == BufferSettings.DEFAULT_TARGET_BUFFER_SIZE_MB && (currentBackBuffer == null || currentBackBuffer == BufferSettings.DEFAULT_BACK_BUFFER_DURATION_MS) && (currentRetainBackBuffer == null || !currentRetainBackBuffer)

                    if (previousRetunedDefaultsDetected) prefs[minBufferMsKey] = BufferSettings.DEFAULT_MIN_BUFFER_MS
                    prefs[migrationLoadControlMinBufferRetunedDoneKey] = true
                }

                // VOD cache split: previously the disk cache was implicitly on with the
                // parallel-network section. Now it has its own toggle, defaulting to on.
                val vodCacheSplitMigrated = prefs[migrationVodCacheSplitDoneKey] ?: false
                if (!vodCacheSplitMigrated) {
                    if (prefs[vodCacheEnabledKey] == null) {
                        prefs[vodCacheEnabledKey] = PlayerSettings.DEFAULT_VOD_CACHE_ENABLED
                    }
                    prefs[migrationVodCacheSplitDoneKey] = true
                }

                // Back buffer bump from prior 10s default.
                val backBufferBumped = prefs[migrationBackBufferDurationBumpedDoneKey] ?: false
                if (!backBufferBumped) {
                    val currentBackBuffer = prefs[backBufferDurationMsKey]
                    if (currentBackBuffer == null || currentBackBuffer == 10_000) {
                        prefs[backBufferDurationMsKey] = BufferSettings.DEFAULT_BACK_BUFFER_DURATION_MS
                    }
                    prefs[migrationBackBufferDurationBumpedDoneKey] = true
                }

                // Max buffer bump from prior 30s default.
                val maxBufferBumped = prefs[migrationMaxBufferBumpedDoneKey] ?: false
                if (!maxBufferBumped) {
                    val currentMax = prefs[maxBufferMsKey]
                    if (currentMax == null || currentMax == 30_000) {
                        prefs[maxBufferMsKey] = BufferSettings.DEFAULT_MAX_BUFFER_MS
                    }
                    prefs[migrationMaxBufferBumpedDoneKey] = true
                }

                // Target buffer bump from prior 100MB default.
                val targetBufferBumped = prefs[migrationTargetBufferSizeBumpedDoneKey] ?: false
                if (!targetBufferBumped) {
                    val currentTarget = prefs[targetBufferSizeMbKey]
                    if (currentTarget == null || currentTarget == 100) {
                        prefs[targetBufferSizeMbKey] = BufferSettings.DEFAULT_TARGET_BUFFER_SIZE_MB
                    }
                    prefs[migrationTargetBufferSizeBumpedDoneKey] = true
                }

                // After-rebuffer threshold lowered from prior 5s default for faster resume.
                val afterRebufferLowered = prefs[migrationAfterRebufferLoweredDoneKey] ?: false
                if (!afterRebufferLowered) {
                    val currentAfter = prefs[bufferForPlaybackAfterRebufferMsKey]
                    if (currentAfter == null || currentAfter == 5_000) {
                        prefs[bufferForPlaybackAfterRebufferMsKey] = BufferSettings.DEFAULT_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS
                    }
                    prefs[migrationAfterRebufferLoweredDoneKey] = true
                }

                // Back buffer reduced from interim 30s due to heap pressure on high-bitrate content.
                val backBufferReduced = prefs[migrationBackBufferDurationReducedDoneKey] ?: false
                if (!backBufferReduced) {
                    val currentBack = prefs[backBufferDurationMsKey]
                    if (currentBack == null || currentBack == 30_000) {
                        prefs[backBufferDurationMsKey] = BufferSettings.DEFAULT_BACK_BUFFER_DURATION_MS
                    }
                    prefs[migrationBackBufferDurationReducedDoneKey] = true
                }

                // Corrects users from a 125 interim build back to the 150 default.
                val targetBufferCorrected = prefs[migrationTargetBufferSizeReducedDoneKey] ?: false
                if (!targetBufferCorrected) {
                    val currentTarget = prefs[targetBufferSizeMbKey]
                    if (currentTarget == 125) {
                        prefs[targetBufferSizeMbKey] = BufferSettings.DEFAULT_TARGET_BUFFER_SIZE_MB
                    }
                    prefs[migrationTargetBufferSizeReducedDoneKey] = true
                }

                val allowLargeOff = prefs[migrationAllowLargeTargetBufferOffDoneKey] ?: false
                if (!allowLargeOff) {
                    if (prefs[allowLargeTargetBufferKey] == true) {
                        val safeLimitMb =
                            NuvioExoPlayerPerformanceHelper.getSafeNativeMemoryLimitMb(context)
                        val storedTarget = prefs[targetBufferSizeMbKey]
                        if (storedTarget == null || storedTarget <= safeLimitMb) {
                            prefs[allowLargeTargetBufferKey] = false
                        }
                    }
                    prefs[migrationAllowLargeTargetBufferOffDoneKey] = true
                }

                val budgetManagedExo = prefs[migrationBufferBudgetManagedExoDoneKey] ?: false
                if (!budgetManagedExo) {
                    if (!isNativeMemoryActive(prefs) && prefs[bufferBudgetManagedKey] != true) {
                        prefs[bufferBudgetManagedKey] = true
                    }
                    prefs[migrationBufferBudgetManagedExoDoneKey] = true
                }

                val vodBackBufferZeroed = prefs[migrationVodCacheBackBufferZeroedDoneKey] ?: false
                if (!vodBackBufferZeroed) {
                    if (prefs[vodCacheEnabledKey] == true) prefs[backBufferDurationMsKey] = 0
                    prefs[migrationVodCacheBackBufferZeroedDoneKey] = true
                }

                val min = prefs[minBufferMsKey]
                val max = prefs[maxBufferMsKey]
                if (min != null && max != null && max < min) prefs[maxBufferMsKey] = min

                prefs[vodCacheSizeMbKey]?.let { current ->
                    val normalized = current.coerceIn(PlayerSettings.MIN_VOD_CACHE_SIZE_MB, PlayerSettings.MAX_VOD_CACHE_SIZE_MB)
                    if (normalized != current) prefs[vodCacheSizeMbKey] = normalized
                }
                prefs[vodCacheSizeModeKey]?.let { raw ->
                    val normalized = runCatching { VodCacheSizeMode.valueOf(raw) }.getOrDefault(PlayerSettings.DEFAULT_VOD_CACHE_SIZE_MODE).name
                    if (normalized != raw) prefs[vodCacheSizeModeKey] = normalized
                }

                val preferredAudioLanguage = prefs[preferredAudioLanguageKey]
                if (preferredAudioLanguage != null) {
                    val normalizedPreferredAudioLanguage = normalizeSelectableLanguageCode(preferredAudioLanguage)
                    if (normalizedPreferredAudioLanguage != preferredAudioLanguage) {
                        prefs[preferredAudioLanguageKey] = normalizedPreferredAudioLanguage
                    }
                }

                val secondaryPreferredAudioLanguage = prefs[secondaryPreferredAudioLanguageKey]
                if (secondaryPreferredAudioLanguage != null) {
                    val normalizedSecondaryPreferredAudioLanguage = normalizeSecondaryAudioLanguageCode(secondaryPreferredAudioLanguage)
                    if (normalizedSecondaryPreferredAudioLanguage != secondaryPreferredAudioLanguage) {
                        if (normalizedSecondaryPreferredAudioLanguage != null) prefs[secondaryPreferredAudioLanguageKey] = normalizedSecondaryPreferredAudioLanguage
                        else prefs.remove(secondaryPreferredAudioLanguageKey)
                    }
                }

            val preferredSubtitleLanguage = prefs[subtitlePreferredLanguageKey]
            if (preferredSubtitleLanguage != null) {
                val normalizedPreferredSubtitleLanguage =
                    normalizeSelectableLanguageCode(preferredSubtitleLanguage)
                if (normalizedPreferredSubtitleLanguage != preferredSubtitleLanguage) {
                    prefs[subtitlePreferredLanguageKey] = normalizedPreferredSubtitleLanguage
                }
            }

            val secondarySubtitleLanguage = prefs[subtitleSecondaryLanguageKey]
            if (secondarySubtitleLanguage != null) {
                val normalizedSecondarySubtitleLanguage =
                    normalizeSelectableLanguageCode(secondarySubtitleLanguage)
                if (normalizedSecondarySubtitleLanguage != secondarySubtitleLanguage) {
                    prefs[subtitleSecondaryLanguageKey] = normalizedSecondarySubtitleLanguage
                }
            }

            val normalizedPreferredSubtitleLanguage =
                preferredSubtitleLanguage?.let(::normalizeSelectableLanguageCode)
            val normalizedSecondarySubtitleLanguage =
                secondarySubtitleLanguage?.let(::normalizeSelectableLanguageCode)
            when {
                normalizedPreferredSubtitleLanguage == SUBTITLE_LANGUAGE_FORCED -> {
                    prefs[subtitleUseForcedSubtitlesKey] = true
                    val migratedPreferred = normalizedSecondarySubtitleLanguage
                        ?.takeUnless { it == SUBTITLE_LANGUAGE_FORCED || it == "none" }
                        ?: SubtitleLanguageOption.DEVICE
                    prefs[subtitlePreferredLanguageKey] = migratedPreferred
                    prefs.remove(subtitleSecondaryLanguageKey)
                }
                normalizedSecondarySubtitleLanguage == SUBTITLE_LANGUAGE_FORCED -> {
                    prefs[subtitleUseForcedSubtitlesKey] = true
                    prefs.remove(subtitleSecondaryLanguageKey)
                }
            }
        }
    }

    /**
     * Flow of current player settings
     */
    val playerSettings: Flow<PlayerSettings> = profileManager.activeProfileId.flatMapLatest { pid ->
        factory.get(pid, FEATURE).data.onStart { migrateProfile(pid) }
    }.map { prefs ->
        try {
            PlayerSettings(
                playerPreference = prefs[playerPreferenceKey]?.let {
                    runCatching { PlayerPreference.valueOf(it) }.getOrDefault(PlayerPreference.INTERNAL)
                } ?: PlayerPreference.INTERNAL,
                internalPlayerEngine = prefs[internalPlayerEngineKey]?.let {
                    runCatching { InternalPlayerEngine.valueOf(it) }.getOrDefault(InternalPlayerEngine.EXOPLAYER)
                } ?: InternalPlayerEngine.EXOPLAYER,
                autoSwitchInternalPlayerOnError = prefs[autoSwitchInternalPlayerOnErrorKey] ?: false,
                useLibass = prefs[useLibassKey] ?: true,
                libassRenderType = prefs[libassRenderTypeKey]?.let {
                    try { LibassRenderType.valueOf(it) } catch (e: Exception) { LibassRenderType.OVERLAY_OPEN_GL }
                } ?: LibassRenderType.OVERLAY_OPEN_GL,
                libassRenderScale = prefs[libassRenderScaleKey]?.let {
                    try { LibassRenderScale.valueOf(it) } catch (e: Exception) { LibassRenderScale.FULL }
                } ?: LibassRenderScale.FULL,
                libassRenderMode = LibassRenderMode.fromStoredString(prefs[libassRenderModeKey]),
                decoderPriority = prefs[decoderPriorityKey] ?: 1,
                downmixEnabled =
                    prefs[downmixEnabledKey]
                        ?: (
                            prefs[audioOutputChannelsKey] != null ||
                                prefs[maintainOriginalAudioOnDownmixKey] != null ||
                                prefs[downmixNormalizationEnabledLegacyKey] != null
                            ),
                audioOutputChannels = AudioOutputChannels.fromSettingValue(
                    prefs[audioOutputChannelsKey]
                ),
                maintainOriginalAudioOnDownmix =
                    prefs[maintainOriginalAudioOnDownmixKey]
                        ?: !(prefs[downmixNormalizationEnabledLegacyKey] ?: false),
                downmixLfeLevel = DownmixLfeLevel.fromSettingValue(prefs[downmixLfeLevelKey]),
                tunnelingEnabled = prefs[tunnelingEnabledKey] ?: false,
                tunnelLosslessAudio = prefs[tunnelLosslessAudioKey] ?: false,
                forceOpticalPassthrough = prefs[forceOpticalPassthroughKey] ?: false,
                forceAudioPassthrough = prefs[forceAudioPassthroughKey] ?: false,
                useSystemPassthrough = prefs[useSystemPassthroughKey] ?: false,
                surroundFormatMode = SurroundFormatMode.fromStoredString(prefs[surroundFormatModeKey]),
                surroundChannelTarget = SurroundChannelTarget.fromStoredString(prefs[surroundChannelTargetKey]),
                allowAc3Passthrough = prefs[allowAc3PassthroughKey] ?: true,
                allowEac3Passthrough = prefs[allowEac3PassthroughKey] ?: true,
                allowTruehdPassthrough = prefs[allowTruehdPassthroughKey] ?: true,
                allowDtsPassthrough = prefs[allowDtsPassthroughKey] ?: true,
                allowDtshdPassthrough = prefs[allowDtshdPassthroughKey] ?: true,
                allowAacMultichannel = prefs[allowAacMultichannelKey] ?: true,
                allowFlacMultichannel = prefs[allowFlacMultichannelKey] ?: true,
                allowOpusMultichannel = prefs[allowOpusMultichannelKey] ?: true,
                deniedCodecHandling = DeniedCodecHandling.fromStoredString(prefs[deniedCodecHandlingKey]),
                audioRejectionsSeen = prefs[audioRejectionsSeenKey] ?: emptySet(),
                audioRejectionsConfirmed = prefs[audioRejectionsConfirmedKey] ?: emptySet(),
                tunnelDeadAudioClasses = prefs[tunnelDeadAudioClassesKey] ?: emptySet(),
                tunnelDeadAudioSignature = prefs[tunnelDeadAudioSignatureKey],
                skipSilence = prefs[skipSilenceKey] ?: false,
                nightMode = NightMode.fromSettingValue(prefs[nightModeKey]),
                audioAmplificationDb = (prefs[audioAmplificationDbKey] ?: 0).coerceIn(
                    AUDIO_AMPLIFICATION_DB_MIN,
                    AUDIO_AMPLIFICATION_DB_MAX
                ),
                centerMixLevelDb = (prefs[centerMixLevelDbKey] ?: 0).coerceIn(
                    CENTER_MIX_LEVEL_DB_MIN,
                    CENTER_MIX_LEVEL_DB_MAX
                ),
                persistAudioAmplification = prefs[persistAudioAmplificationKey] ?: false,
                rememberAudioDelayPerDevice = prefs[rememberAudioDelayPerDeviceKey] ?: true,
                preferredAudioLanguage = normalizeSelectableLanguageCode(
                    prefs[preferredAudioLanguageKey] ?: AudioLanguageOption.DEVICE
                ),
                secondaryPreferredAudioLanguage = prefs[secondaryPreferredAudioLanguageKey]
                    ?.let(::normalizeSecondaryAudioLanguageCode),
                loadingOverlayEnabled = prefs[loadingOverlayEnabledKey] ?: true,
                showPlayerLoadingStatus = prefs[showPlayerLoadingStatusKey] ?: true,
                playbackIssueReportsEnabled = prefs[playbackIssueReportsEnabledKey] ?: false,
                pauseOverlayEnabled = prefs[pauseOverlayEnabledKey] ?: true,
                osdClockEnabled = prefs[osdClockEnabledKey] ?: true,
                skipIntroEnabled = prefs[skipIntroEnabledKey] ?: true,
                parentalGuideEnabled = prefs[parentalGuideEnabledKey] ?: true,
                autoSkipSegmentTypes = prefs[autoSkipSegmentTypesKey]
                    ?.mapNotNull(AutoSkipSegmentType::fromStoredValue)
                    ?.toSet()
                    ?: emptySet(),
                dv5ToDv81Enabled = prefs[dv5ToDv81EnabledKey] ?: false,
                dv7ToDv81PreserveMappingEnabled = prefs[dv7ToDv81PreserveMappingEnabledKey] ?: false,
                dv7HandlingMode = when {
                    prefs[dv7HandlingModeKey] != null ->
                        Dv7HandlingMode.fromStoredString(prefs[dv7HandlingModeKey])
                    prefs[legacyMapDv7ToHevcKey] == true -> Dv7HandlingMode.HDR10_BASE_LAYER
                    else -> Dv7HandlingMode.AUTO
                },
                dv7LibdoviModeOverride = (prefs[dv7LibdoviModeOverrideKey] ?: -1).coerceIn(-1, 4),
                stripHdr10PlusSei = prefs[stripHdr10PlusSeiKey] ?: false,
                exoChaptersEnabled = prefs[exoChaptersEnabledKey] ?: false,
                chapterTitleEnabled = prefs[chapterTitleEnabledKey] ?: true,
                mpvHi10pGnextSoftwareFallbackEnabled =
                    prefs[mpvHi10pGnextSoftwareFallbackEnabledKey] ?: false,
                mpvHardwareDecodeMode = parseMpvHardwareDecodeMode(prefs[mpvHardwareDecodeModeKey]),
                frameRateMatchingMode = prefs[frameRateMatchingModeKey]?.let {
                    runCatching { FrameRateMatchingMode.valueOf(it) }.getOrNull()
                } ?: if (prefs[frameRateMatchingKey] == true) FrameRateMatchingMode.START_STOP else FrameRateMatchingMode.OFF,
                resolutionMatchingEnabled = prefs[resolutionMatchingEnabledKey] ?: false,
                streamAutoPlayMode = prefs[streamAutoPlayModeKey]?.let {
                    runCatching { StreamAutoPlayMode.valueOf(it) }.getOrDefault(StreamAutoPlayMode.MANUAL)
                } ?: StreamAutoPlayMode.MANUAL,
                streamAutoPlaySource = prefs[streamAutoPlaySourceKey]?.let {
                    runCatching { StreamAutoPlaySource.valueOf(it) }.getOrDefault(StreamAutoPlaySource.ALL_SOURCES)
                } ?: StreamAutoPlaySource.ALL_SOURCES,
                streamAutoPlaySelectedAddons = prefs[streamAutoPlaySelectedAddonsKey] ?: emptySet(),
                streamAutoPlaySelectedPlugins = prefs[streamAutoPlaySelectedPluginsKey] ?: emptySet(),
                streamAutoPlayRegex = prefs[streamAutoPlayRegexKey] ?: "",
                postPlayRecommendationsEnabled = prefs[postPlayRecommendationsEnabledKey] ?: true,
                postPlayMovieThresholdPercent = (prefs[postPlayMovieThresholdPercentKey]
                    ?: PlayerSettings.DEFAULT_POST_PLAY_MOVIE_THRESHOLD_PERCENT).coerceIn(
                    PlayerSettings.MIN_POST_PLAY_MOVIE_THRESHOLD_PERCENT,
                    PlayerSettings.MAX_POST_PLAY_MOVIE_THRESHOLD_PERCENT
                ),
                streamAutoPlayNextEpisodeEnabled = prefs[streamAutoPlayNextEpisodeEnabledKey] ?: false,
                streamAutoPlayNextEpisodeFallbackEnabled = prefs[streamAutoPlayNextEpisodeFallbackEnabledKey] ?: true,
                streamAutoPlayFallbackOnFailure = prefs[streamAutoPlayFallbackOnFailureKey] ?: false,
                streamAutoPlayFallbackMaxSources = prefs[streamAutoPlayFallbackMaxSourcesKey]
                    ?.coerceIn(
                        PlayerSettings.MIN_SOURCE_FALLBACK_MAX_SOURCES,
                        PlayerSettings.MAX_SOURCE_FALLBACK_MAX_SOURCES
                    )
                    ?: PlayerSettings.DEFAULT_SOURCE_FALLBACK_MAX_SOURCES,
                streamAutoPlayFallbackStartupTimeoutSeconds = prefs[streamAutoPlayFallbackStartupTimeoutSecondsKey]
                    ?.coerceIn(
                        PlayerSettings.MIN_SOURCE_STARTUP_TIMEOUT_SECONDS,
                        PlayerSettings.MAX_SOURCE_STARTUP_TIMEOUT_SECONDS
                    )
                    ?: PlayerSettings.DEFAULT_SOURCE_STARTUP_TIMEOUT_SECONDS,
                streamAutoPlayPreferBingeGroupForNextEpisode =
                    prefs[streamAutoPlayPreferBingeGroupForNextEpisodeKey] ?: true,
                streamAutoPlayReuseBingeGroup =
                    prefs[streamAutoPlayReuseBingeGroupKey] ?: false,
                streamAutoPlayTimeoutSeconds = PlayerSettings.applyLegacyTimeoutSentinelMigration(
                    prefs[streamAutoPlayTimeoutSecondsKey]
                ),
                preloadNextEpisodeSources = prefs[preloadNextEpisodeSourcesKey] ?: false,
                stillWatchingEnabled = prefs[stillWatchingEnabledKey] ?: false,
                stillWatchingEpisodeThreshold = prefs[stillWatchingEpisodeThresholdKey]
                    ?.coerceIn(
                        PlayerSettings.MIN_STILL_WATCHING_EPISODE_THRESHOLD,
                        PlayerSettings.MAX_STILL_WATCHING_EPISODE_THRESHOLD
                    )
                    ?: PlayerSettings.DEFAULT_STILL_WATCHING_EPISODE_THRESHOLD,
                nextEpisodeThresholdMode = prefs[nextEpisodeThresholdModeKey]?.let {
                    runCatching { NextEpisodeThresholdMode.valueOf(it) }.getOrDefault(NextEpisodeThresholdMode.PERCENTAGE)
                } ?: NextEpisodeThresholdMode.PERCENTAGE,
                nextEpisodeThresholdPercent = normalizeHalfStep(
                    value = prefs[nextEpisodeThresholdPercentKey]
                        ?: prefs[nextEpisodeThresholdPercentLegacyKey]?.toFloat()
                        ?: 99f,
                    min = 97f,
                    max = 100f
                ),
                nextEpisodeThresholdMinutesBeforeEnd = normalizeHalfStep(
                    value = prefs[nextEpisodeThresholdMinutesBeforeEndKey]
                        ?: prefs[nextEpisodeThresholdMinutesBeforeEndLegacyKey]?.toFloat()
                        ?: 2f,
                    min = 0f,
                    max = 3.5f
                ),
                streamReuseLastLinkEnabled = prefs[streamReuseLastLinkEnabledKey] ?: false,
                streamReuseLastLinkCacheHours = (prefs[streamReuseLastLinkCacheHoursKey] ?: 24).coerceIn(1, 168),
                externalPlayerForwardSubtitles = prefs[externalPlayerForwardSubtitlesKey] ?: false,
                externalPlayerSendSkipSegments = prefs[externalPlayerSendSkipSegmentsKey] ?: false,
                subtitleOrganizationMode = parseSubtitleOrganizationMode(prefs[subtitleOrganizationModeKey]),
                vodCacheEnabled = prefs[vodCacheEnabledKey] ?: PlayerSettings.DEFAULT_VOD_CACHE_ENABLED,
                vodCacheSizeMode = prefs[vodCacheSizeModeKey]?.let {
                    runCatching { VodCacheSizeMode.valueOf(it) }.getOrDefault(PlayerSettings.DEFAULT_VOD_CACHE_SIZE_MODE)
                } ?: PlayerSettings.DEFAULT_VOD_CACHE_SIZE_MODE,
                vodCacheSizeMb = (prefs[vodCacheSizeMbKey] ?: PlayerSettings.DEFAULT_VOD_CACHE_SIZE_MB).coerceIn(PlayerSettings.MIN_VOD_CACHE_SIZE_MB, PlayerSettings.MAX_VOD_CACHE_SIZE_MB),
                useParallelConnections = prefs[useParallelConnectionsKey] ?: PlayerSettings.DEFAULT_USE_PARALLEL_CONNECTIONS,
                bufferEngineEnabled = prefs[bufferEngineEnabledKey] ?: false,
                parallelNetworkEnabled = prefs[parallelNetworkEnabledKey] ?: false,
                allowLargeTargetBuffer = prefs[allowLargeTargetBufferKey] ?: PlayerSettings.DEFAULT_ALLOW_LARGE_TARGET_BUFFER,
                bufferBudgetManaged = prefs[bufferBudgetManagedKey] ?: PlayerSettings.DEFAULT_BUFFER_BUDGET_MANAGED,
                parallelConnectionCount = run {
                    val isNativeMemory = isNativeMemoryActive(prefs)
                    val defaultConnectionCount = PlayerSettings.DEFAULT_PARALLEL_CONNECTION_COUNT
                    val maxConnectionCount = if (isNativeMemory) 16 else PlayerSettings.MAX_PARALLEL_CONNECTION_COUNT
                    (prefs[parallelConnectionCountKey] ?: defaultConnectionCount).coerceIn(PlayerSettings.MIN_PARALLEL_CONNECTION_COUNT, maxConnectionCount)
                },
                parallelChunkSizeKb = run {
                    val savedKb = prefs[parallelChunkSizeKbKey]
                    if (savedKb != null) {
                        savedKb.coerceIn(PlayerSettings.MIN_PARALLEL_CHUNK_SIZE_KB, PlayerSettings.MAX_PARALLEL_CHUNK_SIZE_KB)
                    } else {
                        val savedMb = (prefs[parallelChunkSizeMbKey] ?: 16).coerceIn(8, 128)
                        savedMb * 1024
                    }
                },
                enableBufferLogs = prefs[enableBufferLogsKey] ?: false,
                resizeMode = (prefs[resizeModeKey] ?: 0).coerceIn(0, 4),
                enableHttp2 = prefs[enableHttp2Key] ?: PlayerSettings.DEFAULT_ENABLE_HTTP2,
                nuvioPerformanceModeEnabled = (prefs[nuvioPerformanceModeEnabledKey] ?: PlayerSettings.DEFAULT_NUVIO_PERFORMANCE_MODE_ENABLED) &&
                        android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O,
                subtitleStyle = run {
                    val resolvedPreferredLanguage = resolveSubtitlePreferredLanguage(
                        prefs[subtitlePreferredLanguageKey],
                        prefs[subtitleSecondaryLanguageKey]
                    )
                    SubtitleStyleSettings(
                        preferredLanguage = resolvedPreferredLanguage.languageCode,
                        isPreferredLanguageSystemDefault = resolvedPreferredLanguage.isSystemDefault,
                        secondaryPreferredLanguage = prefs[subtitleSecondaryLanguageKey]
                            ?.let(::normalizeSelectableLanguageCode)
                            ?.takeUnless { it == SUBTITLE_LANGUAGE_FORCED },
                        useForcedSubtitles = (prefs[subtitleUseForcedSubtitlesKey] ?: true) ||
                            prefs[subtitlePreferredLanguageKey]?.let(::normalizeSelectableLanguageCode) == SUBTITLE_LANGUAGE_FORCED ||
                            prefs[subtitleSecondaryLanguageKey]?.let(::normalizeSelectableLanguageCode) == SUBTITLE_LANGUAGE_FORCED,
                        showOnlyPreferredLanguages = prefs[subtitleShowOnlyPreferredLanguagesKey] ?: false,
                        stripSdh = prefs[subtitleStripSdhKey] ?: false,
                        size = prefs[subtitleSizeKey] ?: 100,
                        verticalOffset = prefs[subtitleVerticalOffsetKey] ?: 5,
                        bold = prefs[subtitleBoldKey] ?: false,
                        textColor = prefs[subtitleTextColorKey] ?: Color.White.toArgb(),
                        backgroundColor = prefs[subtitleBackgroundColorKey] ?: Color.Transparent.toArgb(),
                        outlineEnabled = prefs[subtitleOutlineEnabledKey] ?: true,
                        outlineColor = prefs[subtitleOutlineColorKey] ?: Color.Black.toArgb(),
                        outlineWidth = (prefs[subtitleOutlineWidthKey] ?: SubtitleStyleSettings.OUTLINE_WIDTH_DEFAULT)
                            .coerceIn(SubtitleStyleSettings.OUTLINE_WIDTH_MIN, SubtitleStyleSettings.OUTLINE_WIDTH_MAX),
                        hdrStyleEnabled = prefs[subtitleHdrStyleEnabledKey] ?: false,
                        hdrTextColor = prefs[subtitleHdrTextColorKey] ?: Color.White.toArgb(),
                        hdrBrightness = prefs[subtitleHdrBrightnessKey] ?: SubtitleStyleSettings.HDR_BRIGHTNESS_DEFAULT,
                        hdrDimPlayerControls = prefs[subtitleHdrDimPlayerControlsKey] ?: false,
                        fontId = SubtitleFontStore.get(context).currentId(prefs[subtitleFontIdKey] ?: SubtitleFonts.DEFAULT),
                        backgroundRadius = (prefs[subtitleBackgroundRadiusKey] ?: 0)
                            .coerceIn(0, SubtitleStyleSettings.BACKGROUND_RADIUS_MAX),
                        shadowEnabled = prefs[subtitleShadowEnabledKey] ?: false,
                        shadowOpacity = (prefs[subtitleShadowOpacityKey] ?: SubtitleStyleSettings.SHADOW_OPACITY_DEFAULT)
                            .coerceIn(0, 100),
                        shadowSize = (prefs[subtitleShadowSizeKey] ?: SubtitleStyleSettings.SHADOW_SIZE_DEFAULT)
                            .coerceIn(SubtitleStyleSettings.SHADOW_SIZE_MIN, SubtitleStyleSettings.SHADOW_SIZE_MAX)
                    )
                },
                bufferSettings = BufferSettings(
                    minBufferMs = prefs[minBufferMsKey] ?: BufferSettings.DEFAULT_MIN_BUFFER_MS,
                    maxBufferMs = prefs[maxBufferMsKey] ?: BufferSettings.DEFAULT_MAX_BUFFER_MS,
                    bufferForPlaybackMs = prefs[bufferForPlaybackMsKey] ?: BufferSettings.DEFAULT_BUFFER_FOR_PLAYBACK_MS,
                    bufferForPlaybackAfterRebufferMs = prefs[bufferForPlaybackAfterRebufferMsKey] ?: BufferSettings.DEFAULT_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS,
                    targetBufferSizeMb = prefs[targetBufferSizeMbKey]?.coerceAtLeast(0) ?: BufferSettings.DEFAULT_TARGET_BUFFER_SIZE_MB,
                    backBufferDurationMs = prefs[backBufferDurationMsKey] ?: BufferSettings.DEFAULT_BACK_BUFFER_DURATION_MS,
                    retainBackBufferFromKeyframe = prefs[retainBackBufferFromKeyframeKey] ?: false
                )
            ).withAssSubtitleStyle(prefs)
        } catch (e: ClassCastException) {
            Log.w("PlayerSettingsDataStore", "Corrupt preference value, using defaults", e)
            PlayerSettings()
        }
        }

    val useLibass: Flow<Boolean> = profileManager.activeProfileId.flatMapLatest { pid ->
        factory.get(pid, FEATURE).data.onStart { migrateProfile(pid) }
    }.map { prefs ->
        prefs[useLibassKey] ?: true
    }

    val libassRenderType: Flow<LibassRenderType> = profileManager.activeProfileId.flatMapLatest { pid ->
        factory.get(pid, FEATURE).data.onStart { migrateProfile(pid) }
    }.map { prefs ->
        prefs[libassRenderTypeKey]?.let {
            try { LibassRenderType.valueOf(it) } catch (e: Exception) { LibassRenderType.OVERLAY_OPEN_GL }
        } ?: LibassRenderType.OVERLAY_OPEN_GL
    }
    val lastPlaybackDiagnostics: Flow<LastPlaybackDiagnostics> = profileManager.activeProfileId.flatMapLatest { pid ->
        factory.get(pid, DIAGNOSTICS_FEATURE).data
            .catch { e ->
                if (e is IOException) {
                    Log.w("PlayerSettingsDataStore", "Failed to read playback diagnostics, using EMPTY", e)
                    emit(emptyPreferences())
                } else {
                    throw e
                }
            }
            .map { prefs ->
                val json = try {
                    prefs[lastPlaybackDiagnosticsKey]
                } catch (e: ClassCastException) {
                    Log.w("PlayerSettingsDataStore", "Corrupt playback diagnostics preference value, using EMPTY", e)
                    null
                }
                if (json.isNullOrBlank()) LastPlaybackDiagnostics.EMPTY
                else LastPlaybackDiagnostics.fromJson(json)
            }
    }

    // Player preference setter

    suspend fun setPlayerPreference(preference: PlayerPreference) {
        store().edit { prefs ->
            prefs[playerPreferenceKey] = preference.name
        }
    }

    suspend fun setInternalPlayerEngine(engine: InternalPlayerEngine) {
        store().edit { prefs ->
            prefs[internalPlayerEngineKey] = engine.name
        }
    }

    suspend fun setAutoSwitchInternalPlayerOnError(enabled: Boolean) {
        store().edit { prefs ->
            prefs[autoSwitchInternalPlayerOnErrorKey] = enabled
        }
    }

    // Audio settings setters

    suspend fun setDecoderPriority(priority: Int) {
        store().edit { prefs ->
            prefs[decoderPriorityKey] = priority.coerceIn(0, 2)
        }
    }

    suspend fun setDownmixEnabled(enabled: Boolean) {
        store().edit { prefs ->
            prefs[downmixEnabledKey] = enabled
        }
    }

    suspend fun setAudioOutputChannels(channels: AudioOutputChannels) {
        store().edit { prefs ->
            prefs[downmixEnabledKey] = true
            prefs[audioOutputChannelsKey] = channels.settingValue
        }
    }

    suspend fun setMaintainOriginalAudioOnDownmix(enabled: Boolean) {
        store().edit { prefs ->
            prefs[downmixEnabledKey] = true
            prefs[maintainOriginalAudioOnDownmixKey] = enabled
        }
    }

    suspend fun setDownmixLfeLevel(level: DownmixLfeLevel) {
        store().edit { prefs ->
            prefs[downmixLfeLevelKey] = level.settingValue
        }
    }

    suspend fun setTunnelingEnabled(enabled: Boolean) {
        store().edit { prefs ->
            if ((prefs[tunnelingEnabledKey] ?: false) != enabled) {
                prefs.remove(tunnelDeadAudioClassesKey)
                prefs.remove(tunnelDeadAudioSignatureKey)
            }
            prefs[tunnelingEnabledKey] = enabled
        }
    }

    suspend fun setTunnelLosslessAudio(enabled: Boolean) {
        store().edit { prefs ->
            prefs[tunnelLosslessAudioKey] = enabled
        }
    }

    suspend fun recordTunnelDeadAudioClass(audioClass: String, signature: String) {
        store().edit { prefs ->
            val sameChain = prefs[tunnelDeadAudioSignatureKey] == signature
            val current = if (sameChain) prefs[tunnelDeadAudioClassesKey] ?: emptySet() else emptySet()
            prefs[tunnelDeadAudioClassesKey] = current + audioClass
            prefs[tunnelDeadAudioSignatureKey] = signature
        }
    }

    suspend fun clearTunnelDeadAudioClasses() {
        store().edit { prefs ->
            prefs.remove(tunnelDeadAudioClassesKey)
            prefs.remove(tunnelDeadAudioSignatureKey)
        }
    }

    suspend fun setForceOpticalPassthrough(enabled: Boolean) {
        store().edit { prefs ->
            prefs[forceOpticalPassthroughKey] = enabled
        }
    }

    suspend fun setForceAudioPassthrough(enabled: Boolean) {
        store().edit { prefs ->
            prefs[forceAudioPassthroughKey] = enabled
        }
    }

    suspend fun setUseSystemPassthrough(enabled: Boolean) {
        store().edit { prefs ->
            prefs[useSystemPassthroughKey] = enabled
        }
    }

    suspend fun setSurroundFormatMode(mode: SurroundFormatMode) {
        store().edit { prefs ->
            prefs[surroundFormatModeKey] = mode.name
        }
    }

    suspend fun setSurroundChannelTarget(target: SurroundChannelTarget) {
        store().edit { prefs ->
            prefs[surroundChannelTargetKey] = target.name
        }
    }

    suspend fun setAllowAc3Passthrough(enabled: Boolean) {
        store().edit { prefs ->
            prefs[allowAc3PassthroughKey] = enabled
        }
    }

    suspend fun setAllowEac3Passthrough(enabled: Boolean) {
        store().edit { prefs ->
            prefs[allowEac3PassthroughKey] = enabled
        }
    }

    suspend fun setAllowTruehdPassthrough(enabled: Boolean) {
        store().edit { prefs ->
            prefs[allowTruehdPassthroughKey] = enabled
        }
    }

    suspend fun setAllowDtsPassthrough(enabled: Boolean) {
        store().edit { prefs ->
            prefs[allowDtsPassthroughKey] = enabled
        }
    }

    suspend fun setAllowDtshdPassthrough(enabled: Boolean) {
        store().edit { prefs ->
            prefs[allowDtshdPassthroughKey] = enabled
        }
    }

    suspend fun setAllowAacMultichannel(enabled: Boolean) {
        store().edit { prefs ->
            prefs[allowAacMultichannelKey] = enabled
        }
    }

    suspend fun setAllowFlacMultichannel(enabled: Boolean) {
        store().edit { prefs ->
            prefs[allowFlacMultichannelKey] = enabled
        }
    }

    suspend fun setAllowOpusMultichannel(enabled: Boolean) {
        store().edit { prefs ->
            prefs[allowOpusMultichannelKey] = enabled
        }
    }

    suspend fun setDeniedCodecHandling(handling: DeniedCodecHandling) {
        store().edit { prefs ->
            prefs[deniedCodecHandlingKey] = handling.name
        }
    }

    suspend fun recordAudioRejection(routeKey: String, formatGroup: String) {
        val entry = "$routeKey::$formatGroup"
        store().edit { prefs ->
            val confirmed = prefs[audioRejectionsConfirmedKey] ?: emptySet()
            prefs[audioRejectionsConfirmedKey] = confirmed + entry
            prefs.remove(audioRejectionsSeenKey)
        }
    }

    suspend fun clearAudioRejection(entry: String) {
        store().edit { prefs ->
            val confirmed = prefs[audioRejectionsConfirmedKey] ?: emptySet()
            if (entry in confirmed) prefs[audioRejectionsConfirmedKey] = confirmed - entry
        }
    }

    suspend fun clearAudioRejections() {
        store().edit { prefs ->
            prefs.remove(audioRejectionsSeenKey)
            prefs.remove(audioRejectionsConfirmedKey)
        }
    }

    suspend fun setSkipSilence(enabled: Boolean) {
        store().edit { prefs ->
            prefs[skipSilenceKey] = enabled
        }
    }

    suspend fun setNightMode(mode: NightMode) {
        store().edit { prefs ->
            prefs[nightModeKey] = mode.settingValue
        }
    }

    suspend fun setAudioAmplificationDb(db: Int) {
        store().edit { prefs ->
            prefs[audioAmplificationDbKey] = db.coerceIn(
                AUDIO_AMPLIFICATION_DB_MIN,
                AUDIO_AMPLIFICATION_DB_MAX
            )
        }
    }

    suspend fun setCenterMixLevelDb(db: Int) {
        store().edit { prefs ->
            prefs[centerMixLevelDbKey] = db.coerceIn(
                CENTER_MIX_LEVEL_DB_MIN,
                CENTER_MIX_LEVEL_DB_MAX
            )
        }
    }

    suspend fun setPersistAudioAmplification(
        enabled: Boolean,
        dbToPersist: Int? = null,
        centerMixDbToPersist: Int? = null
    ) {
        store().edit { prefs ->
            prefs[persistAudioAmplificationKey] = enabled
            if (enabled && dbToPersist != null) {
                prefs[audioAmplificationDbKey] = dbToPersist.coerceIn(
                    AUDIO_AMPLIFICATION_DB_MIN,
                    AUDIO_AMPLIFICATION_DB_MAX
                )
            }
            if (enabled && centerMixDbToPersist != null) {
                prefs[centerMixLevelDbKey] = centerMixDbToPersist.coerceIn(
                    CENTER_MIX_LEVEL_DB_MIN,
                    CENTER_MIX_LEVEL_DB_MAX
                )
            }
        }
    }

    suspend fun setRememberAudioDelayPerDevice(enabled: Boolean) {
        store().edit { prefs ->
            prefs[rememberAudioDelayPerDeviceKey] = enabled
        }
    }

    suspend fun setPreferredAudioLanguage(language: String) {
        store().edit { it[preferredAudioLanguageKey] = normalizeSelectableLanguageCode(language.ifBlank { AudioLanguageOption.DEVICE }) }
    }

    suspend fun setSecondaryPreferredAudioLanguage(language: String?) {
        store().edit { prefs ->
            val normalizedLanguage = language?.takeIf { it.isNotBlank() }?.let(::normalizeSecondaryAudioLanguageCode)
            if (normalizedLanguage != null) prefs[secondaryPreferredAudioLanguageKey] = normalizedLanguage
            else prefs.remove(secondaryPreferredAudioLanguageKey)
        }
    }

    suspend fun setPauseOverlayEnabled(enabled: Boolean) {
        store().edit { prefs ->
            prefs[pauseOverlayEnabledKey] = enabled
        }
    }

    suspend fun setOsdClockEnabled(enabled: Boolean) {
        store().edit { prefs ->
            prefs[osdClockEnabledKey] = enabled
        }
    }

    suspend fun setSkipIntroEnabled(enabled: Boolean) {
        store().edit { prefs ->
            prefs[skipIntroEnabledKey] = enabled
        }
    }

    suspend fun setParentalGuideEnabled(enabled: Boolean) {
        store().edit { prefs ->
            prefs[parentalGuideEnabledKey] = enabled
        }
    }

    suspend fun setAutoSkipSegmentTypeEnabled(segmentType: AutoSkipSegmentType, enabled: Boolean) {
        store().edit { prefs ->
            val current = prefs[autoSkipSegmentTypesKey]
                ?.mapNotNull(AutoSkipSegmentType::fromStoredValue)
                ?.toSet()
                ?: emptySet()
            val updated = if (enabled) current + segmentType else current - segmentType
            prefs[autoSkipSegmentTypesKey] = updated.map { it.storedValue }.toSet()
        }
    }

    suspend fun setLoadingOverlayEnabled(enabled: Boolean) {
        store().edit { prefs ->
            prefs[loadingOverlayEnabledKey] = enabled
        }
    }

    suspend fun setShowPlayerLoadingStatus(enabled: Boolean) {
        store().edit { prefs ->
            prefs[showPlayerLoadingStatusKey] = enabled
        }
    }

    suspend fun setPlaybackIssueReportsEnabled(enabled: Boolean) {
        store().edit { prefs ->
            prefs[playbackIssueReportsEnabledKey] = enabled
        }
    }

    suspend fun setFrameRateMatchingMode(mode: FrameRateMatchingMode) {
        store().edit { prefs ->
            prefs[frameRateMatchingModeKey] = mode.name
            prefs[frameRateMatchingKey] = mode != FrameRateMatchingMode.OFF
        }
    }

    suspend fun setEnableBufferLogs(enabled: Boolean) {
        store().edit { prefs ->
            prefs[enableBufferLogsKey] = enabled
        }
    }

    suspend fun setResolutionMatchingEnabled(enabled: Boolean) {
        store().edit { prefs ->
            prefs[resolutionMatchingEnabledKey] = enabled
        }
    }

    suspend fun setFrameRateMatching(enabled: Boolean) {
        setFrameRateMatchingMode(
            if (enabled) FrameRateMatchingMode.START_STOP else FrameRateMatchingMode.OFF
        )
    }

    suspend fun setStreamAutoPlayMode(mode: StreamAutoPlayMode) {
        store().edit { prefs ->
            prefs[streamAutoPlayModeKey] = mode.name
        }
    }

    suspend fun setStreamAutoPlaySource(source: StreamAutoPlaySource) {
        store().edit { prefs ->
            prefs[streamAutoPlaySourceKey] = source.name
        }
    }

    suspend fun setStreamAutoPlaySelectedAddons(addons: Set<String>) {
        store().edit { prefs ->
            prefs[streamAutoPlaySelectedAddonsKey] = addons
        }
    }

    suspend fun setStreamAutoPlaySelectedPlugins(plugins: Set<String>) {
        store().edit { prefs ->
            prefs[streamAutoPlaySelectedPluginsKey] = plugins
        }
    }

    suspend fun setStreamAutoPlayRegex(regex: String) {
        store().edit { prefs ->
            prefs[streamAutoPlayRegexKey] = regex.trim()
        }
    }

    suspend fun setPostPlayRecommendationsEnabled(enabled: Boolean) {
        store().edit { prefs ->
            prefs[postPlayRecommendationsEnabledKey] = enabled
        }
    }

    suspend fun setPostPlayMovieThresholdPercent(percent: Int) {
        store().edit { prefs ->
            prefs[postPlayMovieThresholdPercentKey] = percent.coerceIn(
                PlayerSettings.MIN_POST_PLAY_MOVIE_THRESHOLD_PERCENT,
                PlayerSettings.MAX_POST_PLAY_MOVIE_THRESHOLD_PERCENT
            )
        }
    }

    suspend fun setStreamAutoPlayNextEpisodeEnabled(enabled: Boolean) {
        store().edit { prefs ->
            prefs[streamAutoPlayNextEpisodeEnabledKey] = enabled
        }
    }

    suspend fun setStreamAutoPlayNextEpisodeFallbackEnabled(enabled: Boolean) {
        store().edit { prefs ->
            prefs[streamAutoPlayNextEpisodeFallbackEnabledKey] = enabled
        }
    }

    suspend fun setStreamAutoPlayFallbackOnFailure(enabled: Boolean) {
        store().edit { prefs ->
            prefs[streamAutoPlayFallbackOnFailureKey] = enabled
        }
    }

    suspend fun setStreamAutoPlayFallbackMaxSources(count: Int) {
        store().edit { prefs ->
            prefs[streamAutoPlayFallbackMaxSourcesKey] = count.coerceIn(
                PlayerSettings.MIN_SOURCE_FALLBACK_MAX_SOURCES,
                PlayerSettings.MAX_SOURCE_FALLBACK_MAX_SOURCES
            )
        }
    }

    suspend fun setStreamAutoPlayFallbackStartupTimeoutSeconds(seconds: Int) {
        store().edit { prefs ->
            prefs[streamAutoPlayFallbackStartupTimeoutSecondsKey] = seconds.coerceIn(
                PlayerSettings.MIN_SOURCE_STARTUP_TIMEOUT_SECONDS,
                PlayerSettings.MAX_SOURCE_STARTUP_TIMEOUT_SECONDS
            )
        }
    }

    suspend fun setStreamAutoPlayPreferBingeGroupForNextEpisode(enabled: Boolean) {
        store().edit { prefs ->
            prefs[streamAutoPlayPreferBingeGroupForNextEpisodeKey] = enabled
        }
    }

    suspend fun setStreamAutoPlayReuseBingeGroup(enabled: Boolean) {
        store().edit { prefs ->
            prefs[streamAutoPlayReuseBingeGroupKey] = enabled
        }
    }

    suspend fun setStreamAutoPlayTimeoutSeconds(seconds: Int) {
        store().edit { prefs ->
            prefs[streamAutoPlayTimeoutSecondsKey] = PlayerSettings.applyLegacyTimeoutSentinelMigration(seconds)
        }
    }

    suspend fun setPreloadNextEpisodeSources(enabled: Boolean) {
        store().edit { prefs ->
            prefs[preloadNextEpisodeSourcesKey] = enabled
        }
    }

    suspend fun setStillWatchingEnabled(enabled: Boolean) {
        store().edit { prefs ->
            prefs[stillWatchingEnabledKey] = enabled
        }
    }

    suspend fun setStillWatchingEpisodeThreshold(threshold: Int) {
        store().edit { prefs ->
            prefs[stillWatchingEpisodeThresholdKey] = threshold.coerceIn(
                PlayerSettings.MIN_STILL_WATCHING_EPISODE_THRESHOLD,
                PlayerSettings.MAX_STILL_WATCHING_EPISODE_THRESHOLD
            )
        }
    }

    suspend fun setNextEpisodeThresholdMode(mode: NextEpisodeThresholdMode) {
        store().edit { prefs ->
            prefs[nextEpisodeThresholdModeKey] = mode.name
        }
    }

    suspend fun setNextEpisodeThresholdPercent(percent: Float) {
        store().edit { prefs ->
            prefs[nextEpisodeThresholdPercentKey] = normalizeHalfStep(
                value = percent,
                min = 97f,
                max = 100f
            )
        }
    }

    suspend fun setNextEpisodeThresholdMinutesBeforeEnd(minutes: Float) {
        store().edit { prefs ->
            prefs[nextEpisodeThresholdMinutesBeforeEndKey] = normalizeHalfStep(
                value = minutes,
                min = 0f,
                max = 3.5f
            )
        }
    }

    private fun normalizeHalfStep(value: Float, min: Float, max: Float): Float {
        return (value.coerceIn(min, max) * 2f).roundToInt() / 2f
    }

    suspend fun setStreamReuseLastLinkEnabled(enabled: Boolean) {
        store().edit { prefs ->
            prefs[streamReuseLastLinkEnabledKey] = enabled
        }
    }

    suspend fun setStreamReuseLastLinkCacheHours(hours: Int) {
        store().edit { prefs ->
            prefs[streamReuseLastLinkCacheHoursKey] = hours.coerceIn(1, 168)
        }
    }

    suspend fun setExternalPlayerForwardSubtitles(enabled: Boolean) {
        store().edit { prefs ->
            prefs[externalPlayerForwardSubtitlesKey] = enabled
        }
    }

    suspend fun setExternalPlayerSendSkipSegments(enabled: Boolean) {
        store().edit { prefs ->
            prefs[externalPlayerSendSkipSegmentsKey] = enabled
        }
    }

    suspend fun setSubtitleOrganizationMode(mode: SubtitleOrganizationMode) {
        store().edit { prefs ->
            prefs[subtitleOrganizationModeKey] = mode.name
        }
    }
    suspend fun setResizeMode(mode: Int) {
        store().edit { prefs ->
            prefs[resizeModeKey] = mode.coerceIn(0, 4)
        }
    }

    private fun parseSubtitleOrganizationMode(value: String?): SubtitleOrganizationMode {
        return when (value) { "BY_LANGUAGE" -> SubtitleOrganizationMode.BY_LANGUAGE; "BY_ADDON" -> SubtitleOrganizationMode.BY_ADDON; else -> SubtitleOrganizationMode.NONE }
    }
    private fun parseMpvHardwareDecodeMode(value: String?): MpvHardwareDecodeMode {
        return when (value) { "AUTO_SAFE" -> MpvHardwareDecodeMode.AUTO_SAFE; "HARDWARE_COPY" -> MpvHardwareDecodeMode.HARDWARE_COPY; "DISABLED" -> MpvHardwareDecodeMode.DISABLED; "LEGACY_DIRECT_COPY" -> MpvHardwareDecodeMode.LEGACY_DIRECT_COPY; else -> MpvHardwareDecodeMode.HARDWARE_DIRECT }
    }

    private fun normalizeSelectableLanguageCode(language: String): String {
        val code = language.trim().lowercase()
        return when (code) {
            "pt-br", "pt_br", "br", "pob" -> "pt-br"
            "pt-pt", "pt_pt", "por" -> "pt"
            "forced", "force", "forc" -> SUBTITLE_LANGUAGE_FORCED
            "iw", "heb", "hbo" -> "he"
            "zh-cn", "zh_cn" -> "zh-CN"
            "zh-tw", "zh_tw" -> "zh-TW"
            "en-au", "en_au" -> "en-AU"
            "en-ca", "en_ca" -> "en-CA"
            "en-gb", "en_gb" -> "en-GB"
            else -> code
        }
    }

    private fun normalizeSecondaryAudioLanguageCode(language: String): String? {
        val normalized = normalizeSelectableLanguageCode(language)
        return when (normalized) {
            AudioLanguageOption.DEFAULT,
            AudioLanguageOption.DEVICE,
            SUBTITLE_LANGUAGE_FORCED -> null
            else -> normalized
        }
    }

    private data class ResolvedSubtitlePreferredLanguage(
        val languageCode: String,
        val isSystemDefault: Boolean
    )

    private fun resolveDeviceSubtitleLanguage(): String {
        val locale = if (android.os.Build.VERSION.SDK_INT >= 24) {
            android.content.res.Resources.getSystem().configuration.locales[0]
        } else {
            @Suppress("DEPRECATION")
            android.content.res.Resources.getSystem().configuration.locale
        }
        
        val rawLanguage = locale?.language.orEmpty()
        val legacyMapped = when (rawLanguage) {
            "iw" -> "he"
            "in" -> "id"
            "ji" -> "yi"
            else -> rawLanguage
        }
        val country = locale?.country.orEmpty()

        if (country.isNotBlank()) {
            val regionSpecific = normalizeSelectableLanguageCode("$legacyMapped-$country")
            if (AVAILABLE_SUBTITLE_LANGUAGES.any { it.code == regionSpecific }) {
                return regionSpecific
            }
        }

        val candidate = normalizeSelectableLanguageCode(legacyMapped)
        val isSupported = candidate.isNotBlank() && AVAILABLE_SUBTITLE_LANGUAGES.any { it.code == candidate }
        return if (isSupported) candidate else "en"
    }

    private fun resolveSubtitlePreferredLanguage(
        preferredLanguage: String?,
        secondaryLanguage: String?
    ): ResolvedSubtitlePreferredLanguage {
        val preferred = preferredLanguage?.let(::normalizeSelectableLanguageCode)
        if (preferred == null || preferred == SubtitleLanguageOption.DEVICE) {
            return ResolvedSubtitlePreferredLanguage(resolveDeviceSubtitleLanguage(), isSystemDefault = true)
        }
        if (preferred != SUBTITLE_LANGUAGE_FORCED) {
            return ResolvedSubtitlePreferredLanguage(preferred, isSystemDefault = false)
        }

        val migratedFromForced = secondaryLanguage
            ?.let(::normalizeSelectableLanguageCode)
            ?.takeUnless { it == SUBTITLE_LANGUAGE_FORCED || it == "none" }
        return if (migratedFromForced != null) {
            ResolvedSubtitlePreferredLanguage(migratedFromForced, isSystemDefault = false)
        } else {
            ResolvedSubtitlePreferredLanguage(resolveDeviceSubtitleLanguage(), isSystemDefault = true)
        }
    }

    suspend fun setMpvHardwareDecodeMode(mode: MpvHardwareDecodeMode) {
        store().edit { prefs ->
            prefs[mpvHardwareDecodeModeKey] = mode.name
        }
    }

    suspend fun setMpvHi10pGnextSoftwareFallbackEnabled(enabled: Boolean) {
        store().edit { prefs ->
            prefs[mpvHi10pGnextSoftwareFallbackEnabledKey] = enabled
        }
    }

    /**
     * Set whether to use libass for ASS/SSA subtitle rendering
     */
    suspend fun setUseLibass(enabled: Boolean) {
        store().edit { prefs ->
            prefs[useLibassKey] = enabled
        }
    }

    /**
     * Set the libass render type
     */
    suspend fun setLibassRenderType(renderType: LibassRenderType) {
        store().edit { prefs ->
            prefs[libassRenderTypeKey] = renderType.name
        }
    }

    /**
     * Set the libass subtitle render scale (resolution reduction for performance).
     */
    suspend fun setLibassRenderScale(scale: LibassRenderScale) {
        store().edit { prefs ->
            prefs[libassRenderScaleKey] = scale.name
        }
    }

    /**
     * Set the libass subtitle render mode (video effect vs overlay).
     */
    suspend fun setLibassRenderMode(mode: LibassRenderMode) {
        store().edit { prefs ->
            prefs[libassRenderModeKey] = mode.name
        }
    }

    // Dolby Vision setters (libdovi conversion)
    suspend fun setDv5ToDv81Enabled(enabled: Boolean) { store().edit { it[dv5ToDv81EnabledKey] = enabled } }
    suspend fun setDv7ToDv81PreserveMappingEnabled(enabled: Boolean) { store().edit { it[dv7ToDv81PreserveMappingEnabledKey] = enabled } }
    suspend fun setDv7HandlingMode(mode: Dv7HandlingMode) { store().edit { it[dv7HandlingModeKey] = mode.name } }
    suspend fun setDv7LibdoviModeOverride(mode: Int) { store().edit { it[dv7LibdoviModeOverrideKey] = mode.coerceIn(-1, 4) } }
    suspend fun setStripHdr10PlusSei(enabled: Boolean) { store().edit { it[stripHdr10PlusSeiKey] = enabled } }
    suspend fun setExoChaptersEnabled(enabled: Boolean) { store().edit { it[exoChaptersEnabledKey] = enabled } }
    suspend fun setChapterTitleEnabled(enabled: Boolean) { store().edit { it[chapterTitleEnabledKey] = enabled } }

    // Subtitle styles
    suspend fun setSubtitlePreferredLanguage(language: String) {
        store().edit { prefs ->
            prefs[subtitlePreferredLanguageKey] = normalizeSelectableLanguageCode(language.ifBlank { SubtitleLanguageOption.DEVICE })
            clearShowOnlyPreferredWithoutLanguage(prefs)
        }
    }
    suspend fun setSubtitleSecondaryLanguage(language: String?) {
        store().edit { prefs ->
            val normalizedLanguage = language?.takeIf { it.isNotBlank() }?.let(::normalizeSelectableLanguageCode)
            if (normalizedLanguage != null) prefs[subtitleSecondaryLanguageKey] = normalizedLanguage
            else prefs.remove(subtitleSecondaryLanguageKey)
            clearShowOnlyPreferredWithoutLanguage(prefs)
        }
    }

    private fun clearShowOnlyPreferredWithoutLanguage(prefs: MutablePreferences) {
        if (!isSubtitleLanguageChoice(prefs[subtitlePreferredLanguageKey] ?: SubtitleLanguageOption.DEVICE) &&
            !isSubtitleLanguageChoice(prefs[subtitleSecondaryLanguageKey])
        ) {
            prefs[subtitleShowOnlyPreferredLanguagesKey] = false
        }
    }
    suspend fun setSubtitleSize(size: Int, ass: Boolean = false) {
        store().edit { it[if (ass) assSubtitleSizeKey else subtitleSizeKey] = size.coerceIn(50, 200) }
    }
    suspend fun setSubtitleVerticalOffset(offset: Int, ass: Boolean = false) {
        store().edit { it[if (ass) assSubtitleVerticalOffsetKey else subtitleVerticalOffsetKey] = offset.coerceIn(-20, 50) }
    }
    suspend fun setSubtitleBold(bold: Boolean, ass: Boolean = false) {
        store().edit { it[if (ass) assSubtitleBoldKey else subtitleBoldKey] = bold }
    }
    suspend fun setSubtitleTextColor(color: Int, ass: Boolean = false) {
        store().edit { it[if (ass) assSubtitleTextColorKey else subtitleTextColorKey] = color }
    }
    suspend fun setSubtitleBackgroundColor(color: Int, ass: Boolean = false) {
        store().edit { it[if (ass) assSubtitleBackgroundColorKey else subtitleBackgroundColorKey] = color }
    }
    suspend fun setSubtitleOutlineEnabled(enabled: Boolean, ass: Boolean = false) {
        store().edit { it[if (ass) assSubtitleOutlineEnabledKey else subtitleOutlineEnabledKey] = enabled }
    }
    suspend fun setSubtitleOutlineColor(color: Int, ass: Boolean = false) {
        store().edit { it[if (ass) assSubtitleOutlineColorKey else subtitleOutlineColorKey] = color }
    }
    suspend fun setSubtitleOutlineWidth(width: Int, ass: Boolean = false) {
        store().edit {
            it[if (ass) assSubtitleOutlineWidthKey else subtitleOutlineWidthKey] = width.coerceIn(
                SubtitleStyleSettings.OUTLINE_WIDTH_MIN,
                SubtitleStyleSettings.OUTLINE_WIDTH_MAX
            )
        }
    }
    suspend fun setSubtitleHdrStyleEnabled(enabled: Boolean) { store().edit { it[subtitleHdrStyleEnabledKey] = enabled } }
    suspend fun setSubtitleHdrTextColor(color: Int) { store().edit { it[subtitleHdrTextColorKey] = color } }
    suspend fun setSubtitleHdrDimPlayerControls(enabled: Boolean) {
        store().edit { it[subtitleHdrDimPlayerControlsKey] = enabled }
    }
    suspend fun setSubtitleHdrBrightness(brightness: Int) {
        store().edit {
            it[subtitleHdrBrightnessKey] = brightness.coerceIn(
                SubtitleStyleSettings.HDR_BRIGHTNESS_MIN,
                SubtitleStyleSettings.HDR_BRIGHTNESS_MAX
            )
        }
    }
    suspend fun setSubtitleFontId(fontId: String, ass: Boolean = false) {
        store().edit { it[if (ass) assSubtitleFontIdKey else subtitleFontIdKey] = fontId }
    }
    suspend fun setSubtitleBackgroundRadius(radius: Int, ass: Boolean = false) {
        store().edit {
            it[if (ass) assSubtitleBackgroundRadiusKey else subtitleBackgroundRadiusKey] =
                radius.coerceIn(0, SubtitleStyleSettings.BACKGROUND_RADIUS_MAX)
        }
    }
    suspend fun setSubtitleShadowEnabled(enabled: Boolean, ass: Boolean = false) {
        store().edit { it[if (ass) assSubtitleShadowEnabledKey else subtitleShadowEnabledKey] = enabled }
    }
    suspend fun setSubtitleShadowOpacity(opacity: Int, ass: Boolean = false) {
        store().edit { it[if (ass) assSubtitleShadowOpacityKey else subtitleShadowOpacityKey] = opacity.coerceIn(0, 100) }
    }
    suspend fun setSubtitleShadowSize(size: Int, ass: Boolean = false) {
        store().edit {
            it[if (ass) assSubtitleShadowSizeKey else subtitleShadowSizeKey] =
                size.coerceIn(SubtitleStyleSettings.SHADOW_SIZE_MIN, SubtitleStyleSettings.SHADOW_SIZE_MAX)
        }
    }
    suspend fun setSubtitleCustomizeAss(enabled: Boolean) {
        store().edit { it[subtitleCustomizeAssKey] = enabled }
    }
    suspend fun resetSubtitleAppearance(resetHdrText: Boolean = false) {
        val defaults = SubtitleStyleSettings()
        store().edit { prefs ->
            prefs[subtitleSizeKey] = defaults.size
            prefs[subtitleVerticalOffsetKey] = defaults.verticalOffset
            prefs[subtitleBoldKey] = defaults.bold
            if (resetHdrText) {
                prefs[subtitleHdrTextColorKey] = defaults.hdrTextColor
                prefs[subtitleHdrBrightnessKey] = defaults.hdrBrightness
            } else {
                prefs[subtitleTextColorKey] = defaults.textColor
            }
            prefs[subtitleBackgroundColorKey] = defaults.backgroundColor
            prefs[subtitleOutlineEnabledKey] = defaults.outlineEnabled
            prefs[subtitleOutlineColorKey] = defaults.outlineColor
            prefs[subtitleOutlineWidthKey] = defaults.outlineWidth
            prefs[subtitleFontIdKey] = defaults.fontId
            prefs[subtitleBackgroundRadiusKey] = defaults.backgroundRadius
            prefs[subtitleShadowEnabledKey] = defaults.shadowEnabled
            prefs[subtitleShadowOpacityKey] = defaults.shadowOpacity
            prefs[subtitleShadowSizeKey] = defaults.shadowSize
        }
    }

    suspend fun resetAssSubtitleAppearance() {
        store().edit { prefs ->
            prefs.remove(assSubtitleSizeKey)
            prefs.remove(assSubtitleVerticalOffsetKey)
            prefs.remove(assSubtitleBoldKey)
            prefs.remove(assSubtitleTextColorKey)
            prefs.remove(assSubtitleBackgroundColorKey)
            prefs.remove(assSubtitleOutlineEnabledKey)
            prefs.remove(assSubtitleOutlineColorKey)
            prefs.remove(assSubtitleOutlineWidthKey)
            prefs.remove(assSubtitleFontIdKey)
            prefs.remove(assSubtitleBackgroundRadiusKey)
            prefs.remove(assSubtitleShadowEnabledKey)
            prefs.remove(assSubtitleShadowOpacityKey)
            prefs.remove(assSubtitleShadowSizeKey)
            prefs.remove(subtitleCustomizeAssKey)
        }
    }

    private fun PlayerSettings.withAssSubtitleStyle(prefs: Preferences): PlayerSettings {
        val defaults = SubtitleStyleSettings()
        return copy(
            assSubtitleStyle = subtitleStyle.copy(
                size = prefs[assSubtitleSizeKey] ?: SubtitleStyleSettings.ASS_SIZE_DEFAULT,
                verticalOffset = prefs[assSubtitleVerticalOffsetKey] ?: defaults.verticalOffset,
                bold = prefs[assSubtitleBoldKey] ?: defaults.bold,
                textColor = prefs[assSubtitleTextColorKey] ?: defaults.textColor,
                backgroundColor = prefs[assSubtitleBackgroundColorKey] ?: defaults.backgroundColor,
                outlineEnabled = prefs[assSubtitleOutlineEnabledKey] ?: defaults.outlineEnabled,
                outlineColor = prefs[assSubtitleOutlineColorKey] ?: defaults.outlineColor,
                outlineWidth = (prefs[assSubtitleOutlineWidthKey] ?: defaults.outlineWidth)
                    .coerceIn(SubtitleStyleSettings.OUTLINE_WIDTH_MIN, SubtitleStyleSettings.OUTLINE_WIDTH_MAX),
                fontId = SubtitleFontStore.get(context).currentId(prefs[assSubtitleFontIdKey] ?: defaults.fontId),
                backgroundRadius = (prefs[assSubtitleBackgroundRadiusKey] ?: defaults.backgroundRadius)
                    .coerceIn(0, SubtitleStyleSettings.BACKGROUND_RADIUS_MAX),
                shadowEnabled = prefs[assSubtitleShadowEnabledKey] ?: defaults.shadowEnabled,
                shadowOpacity = (prefs[assSubtitleShadowOpacityKey] ?: defaults.shadowOpacity).coerceIn(0, 100),
                shadowSize = (prefs[assSubtitleShadowSizeKey] ?: defaults.shadowSize)
                    .coerceIn(SubtitleStyleSettings.SHADOW_SIZE_MIN, SubtitleStyleSettings.SHADOW_SIZE_MAX),
                customizeAss = prefs[subtitleCustomizeAssKey] ?: false
            )
        )
    }

    suspend fun setUseForcedSubtitles(enabled: Boolean) {
        store().edit { prefs ->
            prefs[subtitleUseForcedSubtitlesKey] = enabled
        }
    }

    suspend fun setSubtitleShowOnlyPreferredLanguages(enabled: Boolean) {
        store().edit { prefs ->
            prefs[subtitleShowOnlyPreferredLanguagesKey] = enabled &&
                (isSubtitleLanguageChoice(prefs[subtitlePreferredLanguageKey] ?: SubtitleLanguageOption.DEVICE) ||
                    isSubtitleLanguageChoice(prefs[subtitleSecondaryLanguageKey]))
        }
    }

    suspend fun setSubtitleStripSdh(enabled: Boolean) {
        store().edit { prefs ->
            prefs[subtitleStripSdhKey] = enabled
        }
    }

    // Buffer settings functions

    suspend fun setBufferMinBufferMs(ms: Int) {
        store().edit { prefs ->
            val isNativeMemory = isNativeMemoryActive(prefs)
            val maxLimit = if (isNativeMemory) 1_200_000 else 120_000
            val newMin = ms.coerceIn(5_000, maxLimit)
            prefs[minBufferMsKey] = newMin
            val currentMax = prefs[maxBufferMsKey] ?: BufferSettings.DEFAULT_MAX_BUFFER_MS
            if (currentMax < newMin) prefs[maxBufferMsKey] = newMin
        }
    }
    suspend fun setBufferMaxBufferMs(ms: Int) {
        store().edit { prefs ->
            val isNativeMemory = isNativeMemoryActive(prefs)
            val maxLimit = if (isNativeMemory) 1_200_000 else 120_000
            val currentMin = prefs[minBufferMsKey] ?: BufferSettings.DEFAULT_MIN_BUFFER_MS
            prefs[maxBufferMsKey] = ms.coerceIn(currentMin, maxLimit)
        }
    }
    suspend fun setBufferForPlaybackMs(ms: Int) { store().edit { it[bufferForPlaybackMsKey] = ms.coerceIn(1_000, 30_000) } }
    suspend fun setBufferForPlaybackAfterRebufferMs(ms: Int) { store().edit { it[bufferForPlaybackAfterRebufferMsKey] = ms.coerceIn(1_000, 60_000) } }
    suspend fun setBufferTargetSizeMb(mb: Int) { store().edit { it[targetBufferSizeMbKey] = mb.coerceAtLeast(0) } }
    suspend fun setBufferBackBufferDurationMs(ms: Int) {
        store().edit { prefs ->
            val isNativeMemory = isNativeMemoryActive(prefs)
            val maxLimit = if (isNativeMemory) 240_000 else 120_000
            prefs[backBufferDurationMsKey] = ms.coerceIn(0, maxLimit)
        }
    }
    suspend fun setBufferRetainBackBufferFromKeyframe(retain: Boolean) { store().edit { it[retainBackBufferFromKeyframeKey] = retain } }

    suspend fun resetBufferSettingsToDefaults() {
        store().edit { prefs ->
            // Native exo installs its own buffer profile when it is turned on, so resetting to the
            // exo custom values here would leave the mode running on settings it never chose.
            val nativeEnabled = prefs[nuvioPerformanceModeEnabledKey] ?: false
            prefs[minBufferMsKey] = BufferSettings.DEFAULT_MIN_BUFFER_MS
            prefs[maxBufferMsKey] = BufferSettings.DEFAULT_MAX_BUFFER_MS
            prefs[bufferForPlaybackMsKey] = BufferSettings.DEFAULT_BUFFER_FOR_PLAYBACK_MS
            prefs[bufferForPlaybackAfterRebufferMsKey] = BufferSettings.DEFAULT_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS
            if (nativeEnabled) {
                val safeLimitMb = NuvioExoPlayerPerformanceHelper.getSafeNativeMemoryLimitMb(context)
                prefs[targetBufferSizeMbKey] =
                    NuvioExoPlayerPerformanceHelper.DEFAULT_NUVIO_TARGET_BUFFER_MB
                        .coerceAtMost(safeLimitMb)
                prefs[backBufferDurationMsKey] =
                    NuvioExoPlayerPerformanceHelper.DEFAULT_NUVIO_BACK_BUFFER_MS
                prefs[allowLargeTargetBufferKey] = false
                prefs[bufferBudgetManagedKey] = false
            } else {
                prefs[targetBufferSizeMbKey] = BufferSettings.DEFAULT_TARGET_BUFFER_SIZE_MB
                prefs[backBufferDurationMsKey] = BufferSettings.DEFAULT_BACK_BUFFER_DURATION_MS
                prefs[allowLargeTargetBufferKey] = false
                prefs[bufferBudgetManagedKey] = true
            }
            prefs[retainBackBufferFromKeyframeKey] = false
            // VOD cache is grouped with the playback buffer section in the UI
            // (both extend seek-back smoothness), so reset its values here too.
            prefs[vodCacheEnabledKey] = PlayerSettings.DEFAULT_VOD_CACHE_ENABLED
            prefs[vodCacheSizeModeKey] = PlayerSettings.DEFAULT_VOD_CACHE_SIZE_MODE.name
            prefs[vodCacheSizeMbKey] = PlayerSettings.DEFAULT_VOD_CACHE_SIZE_MB
        }
    }

    suspend fun resetNetworkSettingsToDefaults() {
        store().edit { prefs ->
            prefs[useParallelConnectionsKey] = PlayerSettings.DEFAULT_USE_PARALLEL_CONNECTIONS
            prefs.remove(parallelConnectionCountKey)
            prefs[parallelChunkSizeKbKey] = PlayerSettings.DEFAULT_PARALLEL_CHUNK_SIZE_KB
            prefs.remove(parallelChunkSizeMbKey)
            prefs[enableHttp2Key] = PlayerSettings.DEFAULT_ENABLE_HTTP2
        }
    }

    suspend fun setVodCacheEnabled(enabled: Boolean) {
        store().edit { prefs ->
            prefs[vodCacheEnabledKey] = enabled
            if (enabled) prefs[backBufferDurationMsKey] = 0
        }
    }
    suspend fun setVodCacheSizeMode(mode: VodCacheSizeMode) { store().edit { it[vodCacheSizeModeKey] = mode.name } }
    suspend fun setVodCacheSizeMb(mb: Int) { store().edit { it[vodCacheSizeMbKey] = mb.coerceIn(PlayerSettings.MIN_VOD_CACHE_SIZE_MB, PlayerSettings.MAX_VOD_CACHE_SIZE_MB) } }
    suspend fun setUseParallelConnections(enabled: Boolean) { store().edit { it[useParallelConnectionsKey] = enabled } }
    suspend fun setBufferEngineEnabled(enabled: Boolean) {
        store().edit { it[bufferEngineEnabledKey] = enabled }
    }

    suspend fun setParallelNetworkEnabled(enabled: Boolean) {
        store().edit { it[parallelNetworkEnabledKey] = enabled }
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    suspend fun setAllowLargeTargetBuffer(enabled: Boolean) {
        store().edit { prefs ->
            prefs[allowLargeTargetBufferKey] = enabled
            if (!enabled) {
                val isNativeMemory = isNativeMemoryActive(prefs)
                val safeLimitMb = if (isNativeMemory) {
                    NuvioExoPlayerPerformanceHelper.getSafeNativeMemoryLimitMb(context)
                } else {
                    val parallelNetworkEnabled = prefs[parallelNetworkEnabledKey] ?: false
                    val useParallelConnections = prefs[useParallelConnectionsKey] ?: false
                    val connectionCount = prefs[parallelConnectionCountKey] ?: 2
                    val chunkSizeKb = prefs[parallelChunkSizeKbKey] ?: ((prefs[parallelChunkSizeMbKey] ?: 16) * 1024)
                    val chunkSizeMb = Math.ceil(chunkSizeKb / 1024.0).toInt()
                    val parallelOverheadMb = if (parallelNetworkEnabled && useParallelConnections) {
                        MemoryBudget.parallelOverheadMb(connectionCount, chunkSizeMb)
                    } else {
                        0
                    }
                    MemoryBudget.maxBufferMb(parallelOverheadMb)
                }
                val currentSize = prefs[targetBufferSizeMbKey] ?: BufferSettings.DEFAULT_TARGET_BUFFER_SIZE_MB
                if (currentSize > safeLimitMb) {
                    prefs[targetBufferSizeMbKey] = safeLimitMb
                }
            }
        }
    }
    suspend fun setBufferBudgetManaged(enabled: Boolean) {
        store().edit { it[bufferBudgetManagedKey] = enabled }
    }
    suspend fun setLastPlaybackDiagnostics(diagnostics: LastPlaybackDiagnostics) {
        diagnosticsStore().edit { it[lastPlaybackDiagnosticsKey] = diagnostics.toJson() }
    }
    suspend fun setParallelConnectionCount(count: Int) {
        store().edit { prefs ->
            val isNativeMemory = isNativeMemoryActive(prefs)
            val maxCount = if (isNativeMemory) 16 else PlayerSettings.MAX_PARALLEL_CONNECTION_COUNT
            prefs[parallelConnectionCountKey] = count.coerceIn(PlayerSettings.MIN_PARALLEL_CONNECTION_COUNT, maxCount)
        }
    }
    suspend fun setParallelChunkSizeKb(kb: Int) { store().edit { prefs -> prefs[parallelChunkSizeKbKey] = kb.coerceIn(PlayerSettings.MIN_PARALLEL_CHUNK_SIZE_KB, PlayerSettings.MAX_PARALLEL_CHUNK_SIZE_KB); prefs.remove(parallelChunkSizeMbKey) } }

    suspend fun updateMemorySettings(
        targetBufferSizeMb: Int? = null,
        useParallelConnections: Boolean? = null,
        parallelConnectionCount: Int? = null,
        parallelChunkSizeKb: Int? = null
    ) {
        store().edit { prefs ->
            targetBufferSizeMb?.let { prefs[targetBufferSizeMbKey] = it.coerceAtLeast(0) }
            useParallelConnections?.let { prefs[useParallelConnectionsKey] = it }
            parallelConnectionCount?.let {
                val isNativeMemory = isNativeMemoryActive(prefs)
                val maxCount = if (isNativeMemory) 16 else PlayerSettings.MAX_PARALLEL_CONNECTION_COUNT
                prefs[parallelConnectionCountKey] = it.coerceIn(PlayerSettings.MIN_PARALLEL_CONNECTION_COUNT, maxCount)
            }
            parallelChunkSizeKb?.let {
                prefs[parallelChunkSizeKbKey] = it.coerceIn(PlayerSettings.MIN_PARALLEL_CHUNK_SIZE_KB, PlayerSettings.MAX_PARALLEL_CHUNK_SIZE_KB)
                prefs.remove(parallelChunkSizeMbKey)
            }
        }
    }

    // Nuvio ExoPlayer Performance Mode

    val nuvioPerformanceModeEnabled: Flow<Boolean> = profileManager.activeProfileId.flatMapLatest { pid ->
        factory.get(pid, FEATURE).data.map { prefs ->
            (prefs[nuvioPerformanceModeEnabledKey] ?: PlayerSettings.DEFAULT_NUVIO_PERFORMANCE_MODE_ENABLED) &&
                    android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O
        }
    }

    suspend fun setNuvioPerformanceModeEnabled(enabled: Boolean) {
        val actualEnabled = enabled && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O
        store().edit { prefs ->
            prefs[nuvioPerformanceModeEnabledKey] = actualEnabled
            if (actualEnabled) {
                val safeLimitMb = NuvioExoPlayerPerformanceHelper.getSafeNativeMemoryLimitMb(context)
                prefs[minBufferMsKey] = BufferSettings.DEFAULT_MIN_BUFFER_MS
                prefs[maxBufferMsKey] = BufferSettings.DEFAULT_MAX_BUFFER_MS
                prefs[bufferForPlaybackMsKey] = BufferSettings.DEFAULT_BUFFER_FOR_PLAYBACK_MS
                prefs[bufferForPlaybackAfterRebufferMsKey] = BufferSettings.DEFAULT_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS
                // The tier limit is the ceiling, not the value to start at, so seed the native
                // default and let it be clamped on devices whose tier sits below it.
                prefs[targetBufferSizeMbKey] =
                    NuvioExoPlayerPerformanceHelper.DEFAULT_NUVIO_TARGET_BUFFER_MB
                        .coerceAtMost(safeLimitMb)
                prefs[backBufferDurationMsKey] =
                    NuvioExoPlayerPerformanceHelper.DEFAULT_NUVIO_BACK_BUFFER_MS
                prefs[allowLargeTargetBufferKey] = false
                prefs[bufferBudgetManagedKey] = false
                prefs[useParallelConnectionsKey] = PlayerSettings.DEFAULT_USE_PARALLEL_CONNECTIONS
                prefs[parallelConnectionCountKey] = PlayerSettings.DEFAULT_PARALLEL_CONNECTION_COUNT
                prefs[parallelChunkSizeKbKey] = PlayerSettings.DEFAULT_PARALLEL_CHUNK_SIZE_KB
                prefs.remove(parallelChunkSizeMbKey)
            } else {
                prefs[minBufferMsKey] = BufferSettings.DEFAULT_MIN_BUFFER_MS
                prefs[maxBufferMsKey] = BufferSettings.DEFAULT_MAX_BUFFER_MS
                prefs[bufferForPlaybackMsKey] = BufferSettings.DEFAULT_BUFFER_FOR_PLAYBACK_MS
                prefs[bufferForPlaybackAfterRebufferMsKey] = BufferSettings.DEFAULT_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS
                prefs[targetBufferSizeMbKey] = BufferSettings.DEFAULT_TARGET_BUFFER_SIZE_MB
                prefs[backBufferDurationMsKey] = BufferSettings.DEFAULT_BACK_BUFFER_DURATION_MS
                prefs[allowLargeTargetBufferKey] = false
                prefs[useParallelConnectionsKey] = false
                prefs[parallelConnectionCountKey] = PlayerSettings.DEFAULT_PARALLEL_CONNECTION_COUNT
                prefs[parallelChunkSizeKbKey] = PlayerSettings.DEFAULT_PARALLEL_CHUNK_SIZE_KB
                prefs.remove(parallelChunkSizeMbKey)
                prefs[bufferBudgetManagedKey] = true
            }
        }
    }

    private fun isNativeMemoryActive(prefs: androidx.datastore.preferences.core.Preferences): Boolean {
        val isEnabled = prefs[nuvioPerformanceModeEnabledKey] ?: PlayerSettings.DEFAULT_NUVIO_PERFORMANCE_MODE_ENABLED
        return isEnabled && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O
    }
}