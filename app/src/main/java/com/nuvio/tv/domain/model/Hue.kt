package com.nuvio.tv.domain.model

/**
 * Playback moments that can recall a Philips Hue scene.
 *
 * [START] is the first play of a title, [PLAY] is resuming after a pause, and [STOP] is leaving
 * playback or reaching the end of a title.
 */
enum class HueTrigger(val storageKey: String) {
    START("start"),
    PAUSE("pause"),
    PLAY("play"),
    STOP("stop")
}

data class HueTriggerSettings(
    val enabled: Boolean = false,
    val sceneId: String? = null,
    val sceneName: String? = null,
    val transitionMs: Int = HueSettings.DEFAULT_TRANSITION_MS
)

/**
 * Device-local Hue configuration. The bridge key and scene choices never leave this device.
 */
data class HueSettings(
    val bridgeIp: String = "",
    val appKey: String = "",
    val triggers: Map<HueTrigger, HueTriggerSettings> = defaultTriggers()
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
            HueTrigger.START, HueTrigger.STOP -> DEFAULT_TRANSITION_MS
            HueTrigger.PAUSE, HueTrigger.PLAY -> PAUSE_TRANSITION_MS
        }

        fun defaultTriggers(): Map<HueTrigger, HueTriggerSettings> =
            HueTrigger.entries.associateWith { HueTriggerSettings(transitionMs = defaultTransitionMs(it)) }
    }
}

data class HueScene(
    val id: String,
    val name: String,
    val areaName: String,
    val areaType: String = ""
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
