package com.nuvio.tv.domain.model

import java.util.Locale

/**
 * Playback moments that can recall a Philips Hue scene.
 *
 * [PLAY] covers both the first play of a title and resuming after a pause, [PAUSE] is pausing
 * playback, [CREDITS] fires when end credits or an outro starts, and [STOP] is leaving playback
 * or reaching the end of a title.
 */
enum class HueTrigger(val storageKey: String) {
    PLAY("play"),
    PAUSE("pause"),
    CREDITS("credits"),
    STOP("stop")
}

enum class HueTriggerAction(val storageKey: String) {
    SCENE("scene"),
    TURN_OFF("turn_off");

    companion object {
        fun fromStorage(value: String?): HueTriggerAction =
            entries.firstOrNull { it.storageKey == value?.trim()?.lowercase(Locale.ROOT) } ?: SCENE
    }
}

data class HueTriggerSettings(
    val enabled: Boolean = false,
    val action: HueTriggerAction = HueTriggerAction.SCENE,
    val sceneId: String? = null,
    val sceneName: String? = null,
    val targetGroupId: String? = null,
    val targetGroupName: String? = null,
    val transitionMs: Int = HueSettings.DEFAULT_TRANSITION_MS
) {
    val hasTarget: Boolean
        get() = when (action) {
            HueTriggerAction.SCENE -> !sceneId.isNullOrBlank()
            HueTriggerAction.TURN_OFF -> !targetGroupId.isNullOrBlank()
        }
}

enum class HueScheduleMode(val storageKey: String) {
    OFF("off"),
    FIXED("fixed"),
    SUNSET("sunset");

    companion object {
        fun fromStorage(value: String?): HueScheduleMode =
            entries.firstOrNull { it.storageKey == value?.trim()?.lowercase(Locale.ROOT) } ?: OFF
    }
}

/**
 * When scenes may be applied.
 *
 * [FIXED] uses [startMinutes] until [endMinutes] (wrapping past midnight when start > end; equal
 * times mean all day). [SUNSET] starts at Hue's sunset plus [sunsetOffsetMinutes] and ends at
 * [morningMinutes], mirroring the Kodi add-on's daytime disable with a configurable morning stop.
 */
data class HueScheduleSettings(
    val mode: HueScheduleMode = HueScheduleMode.OFF,
    val startMinutes: Int = DEFAULT_START_MINUTES,
    val endMinutes: Int = DEFAULT_END_MINUTES,
    val morningMinutes: Int = DEFAULT_MORNING_MINUTES,
    val sunsetOffsetMinutes: Int = DEFAULT_SUNSET_OFFSET_MINUTES,
    val activateDuringPlayback: Boolean = true,
    val skipWindowWhenLightOn: Boolean = false
) {
    fun normalized(): HueScheduleSettings = copy(
        startMinutes = Math.floorMod(startMinutes, MINUTES_PER_DAY),
        endMinutes = Math.floorMod(endMinutes, MINUTES_PER_DAY),
        morningMinutes = Math.floorMod(morningMinutes, MINUTES_PER_DAY),
        sunsetOffsetMinutes = sunsetOffsetMinutes.coerceIn(
            MIN_SUNSET_OFFSET_MINUTES,
            MAX_SUNSET_OFFSET_MINUTES
        )
    )

    companion object {
        const val MINUTES_PER_DAY = 24 * 60
        const val DEFAULT_START_MINUTES = 18 * 60
        const val DEFAULT_END_MINUTES = 22 * 60
        const val DEFAULT_MORNING_MINUTES = 8 * 60
        const val DEFAULT_SUNSET_OFFSET_MINUTES = -30
        const val MIN_SUNSET_OFFSET_MINUTES = -120
        const val MAX_SUNSET_OFFSET_MINUTES = 120
        const val SUNSET_OFFSET_STEP_MINUTES = 5
        const val DEFAULT_SUNSET_MINUTES = 19 * 60
    }
}

/**
 * Media filters applied before any scene is recalled.
 *
 * Durations and types mirror the Kodi add-on: the playback must be one of the enabled media kinds
 * and at least [minDurationMinutes] long (0 disables the length check).
 */
data class HueMediaSettings(
    val moviesEnabled: Boolean = true,
    val showsEnabled: Boolean = true,
    val otherEnabled: Boolean = true,
    val minDurationMinutes: Int = 0
) {
    fun normalized(): HueMediaSettings = copy(
        minDurationMinutes = minDurationMinutes.coerceIn(0, MAX_MIN_DURATION_MINUTES)
    )

    companion object {
        const val MAX_MIN_DURATION_MINUTES = 300
        const val DURATION_STEP_MINUTES = 1
    }
}

enum class HueMediaCategory {
    MOVIE,
    SHOW,
    OTHER
}

/** Playback facts available when a Hue trigger fires. */
data class HuePlaybackContext(
    val type: String,
    val durationMs: Long = 0L,
    val season: Int? = null,
    val episode: Int? = null
) {
    fun category(): HueMediaCategory {
        val normalized = type.trim().lowercase(Locale.ROOT)
        return when {
            normalized == "movie" -> HueMediaCategory.MOVIE
            season != null || episode != null || isSeriesLikeType(normalized) -> HueMediaCategory.SHOW
            else -> HueMediaCategory.OTHER
        }
    }
}

/**
 * Device-local Hue configuration. The bridge key and scene choices never leave this device.
 */
data class HueSettings(
    val bridgeIp: String = "",
    val appKey: String = "",
    val triggers: Map<HueTrigger, HueTriggerSettings> = defaultTriggers(),
    val schedule: HueScheduleSettings = HueScheduleSettings(),
    val media: HueMediaSettings = HueMediaSettings()
) {
    val isPaired: Boolean
        get() = bridgeIp.isNotBlank() && appKey.isNotBlank()

    fun trigger(trigger: HueTrigger): HueTriggerSettings =
        triggers[trigger] ?: HueTriggerSettings(transitionMs = defaultTransitionMs(trigger))

    companion object {
        const val DEFAULT_TRANSITION_MS = 3_000
        const val PAUSE_TRANSITION_MS = 2_000
        const val MIN_TRANSITION_MS = 0
        const val MAX_TRANSITION_MS = 60_000
        const val TRANSITION_STEP_MS = 500

        fun defaultTransitionMs(trigger: HueTrigger): Int = when (trigger) {
            HueTrigger.PLAY, HueTrigger.CREDITS, HueTrigger.STOP -> DEFAULT_TRANSITION_MS
            HueTrigger.PAUSE -> PAUSE_TRANSITION_MS
        }

        fun defaultTriggers(): Map<HueTrigger, HueTriggerSettings> =
            HueTrigger.entries.associateWith { HueTriggerSettings(transitionMs = defaultTransitionMs(it)) }
    }
}

data class HueScene(
    val id: String,
    val name: String,
    val areaName: String,
    val areaType: String = "",
    val areaId: String = "",
    val targetLightIds: List<String> = emptyList()
)

/** A Hue room or zone that can be faded off when it has a grouped light. */
data class HueArea(
    val id: String,
    val name: String,
    val groupedLightId: String? = null,
    val type: String = ""
)

/** Bridge snapshot loaded together so the settings UI can offer scenes and room/zone off actions. */
data class HueSnapshot(
    val scenes: List<HueScene>,
    val areas: List<HueArea> = emptyList()
)

data class HueDiscoveredBridge(
    val id: String,
    val ipAddress: String
)

enum class HueBridgeStatus {
    UNPAIRED,
    LOADING,
    CONNECTED,
    UNAUTHORIZED,
    UNREACHABLE
}
