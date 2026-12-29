package com.nuvio.tv.data.local

import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import com.nuvio.tv.domain.model.HueMediaSettings
import com.nuvio.tv.domain.model.HueScheduleMode
import com.nuvio.tv.domain.model.HueScheduleSettings
import com.nuvio.tv.domain.model.HueSettings
import com.nuvio.tv.domain.model.HueTrigger
import com.nuvio.tv.domain.model.HueTriggerAction
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Test

class HueSettingsDataStoreTest {

    @Test
    fun `empty preferences produce an unpaired config with per-trigger defaults`() {
        val settings = hueSettingsFromPreferences(emptyPreferences())

        assertFalse(settings.isPaired)
        assertEquals(HueSettings.defaultTriggers(), settings.triggers)
        assertTrue(HueTrigger.entries.all { !settings.trigger(it).enabled })
        assertEquals(3_000, settings.trigger(HueTrigger.PLAY).transitionMs)
        assertEquals(2_000, settings.trigger(HueTrigger.PAUSE).transitionMs)
        assertEquals(3_000, settings.trigger(HueTrigger.CREDITS).transitionMs)
        assertEquals(3_000, settings.trigger(HueTrigger.STOP).transitionMs)
        assertEquals(HueScheduleMode.OFF, settings.schedule.mode)
        assertTrue(settings.schedule.activateDuringPlayback)
        assertFalse(settings.schedule.skipWindowWhenLightOn)
        assertEquals(HueMediaSettings(), settings.media)
    }

    @Test
    fun `stored bridge and trigger choices round-trip through preferences`() {
        val preferences = testPreferences {
            this[hueBridgeIpKey] = " 192.168.1.50 "
            this[hueAppKeyKey] = " app-key "
            this[hueTriggerEnabledKey(HueTrigger.PLAY)] = true
            this[hueTriggerSceneIdKey(HueTrigger.PLAY)] = "scene-play"
            this[hueTriggerSceneNameKey(HueTrigger.PLAY)] = "Movie Night"
            this[hueTriggerTransitionKey(HueTrigger.PLAY)] = 2_500
        }

        val settings = hueSettingsFromPreferences(preferences)

        assertTrue(settings.isPaired)
        assertEquals("192.168.1.50", settings.bridgeIp)
        assertEquals("app-key", settings.appKey)
        val play = settings.trigger(HueTrigger.PLAY)
        assertTrue(play.enabled)
        assertEquals("scene-play", play.sceneId)
        assertEquals("Movie Night", play.sceneName)
        assertEquals(2_500, play.transitionMs)
    }

    @Test
    fun `a trigger without a scene is never enabled and out of range durations are clamped`() {
        val preferences = testPreferences {
            this[hueTriggerEnabledKey(HueTrigger.PLAY)] = true
            this[hueTriggerSceneIdKey(HueTrigger.PLAY)] = " "
            this[hueTriggerTransitionKey(HueTrigger.PLAY)] = 999_999
            this[hueTriggerTransitionKey(HueTrigger.STOP)] = -50
        }

        val settings = hueSettingsFromPreferences(preferences)

        assertFalse(settings.trigger(HueTrigger.PLAY).enabled)
        assertEquals(HueSettings.MAX_TRANSITION_MS, settings.trigger(HueTrigger.PLAY).transitionMs)
        assertEquals(HueSettings.MIN_TRANSITION_MS, settings.trigger(HueTrigger.STOP).transitionMs)
    }

    @Test
    fun `legacy start trigger supplies the merged play trigger when play is not configured`() {
        val preferences = testPreferences {
            this[hueTriggerEnabledKey("start")] = true
            this[hueTriggerActionKey("start")] = HueTriggerAction.SCENE.storageKey
            this[hueTriggerSceneIdKey("start")] = "scene-start"
            this[hueTriggerSceneNameKey("start")] = "Movie Night"
            this[hueTriggerTransitionKey("start")] = 4_500
        }

        val play = hueSettingsFromPreferences(preferences).trigger(HueTrigger.PLAY)

        assertTrue(play.enabled)
        assertEquals(HueTriggerAction.SCENE, play.action)
        assertEquals("scene-start", play.sceneId)
        assertEquals("Movie Night", play.sceneName)
        assertEquals(4_500, play.transitionMs)
    }

    @Test
    fun `configured play trigger takes precedence over legacy start trigger`() {
        val preferences = testPreferences {
            this[hueTriggerEnabledKey("start")] = true
            this[hueTriggerSceneIdKey("start")] = "scene-start"
            this[hueTriggerEnabledKey(HueTrigger.PLAY)] = true
            this[hueTriggerSceneIdKey(HueTrigger.PLAY)] = "scene-play"
            this[hueTriggerTransitionKey(HueTrigger.PLAY)] = 2_500
        }

        val play = hueSettingsFromPreferences(preferences).trigger(HueTrigger.PLAY)

        assertTrue(play.enabled)
        assertEquals("scene-play", play.sceneId)
        assertEquals(2_500, play.transitionMs)
    }

    @Test
    fun `migrating legacy start into play copies settings and removes legacy keys`() {
        val preferences = emptyPreferences().toMutablePreferences().apply {
            this[hueTriggerEnabledKey("start")] = true
            this[hueTriggerActionKey("start")] = HueTriggerAction.TURN_OFF.storageKey
            this[hueTriggerGroupIdKey("start")] = "gl-living"
            this[hueTriggerGroupNameKey("start")] = "Living room"
            this[hueTriggerTransitionKey("start")] = 6_000
        }

        preferences.migrateLegacyHueStartTrigger()

        val play = hueSettingsFromPreferences(preferences).trigger(HueTrigger.PLAY)
        assertTrue(play.enabled)
        assertEquals(HueTriggerAction.TURN_OFF, play.action)
        assertEquals("gl-living", play.targetGroupId)
        assertEquals("Living room", play.targetGroupName)
        assertEquals(6_000, play.transitionMs)
        assertFalse(preferences.contains(hueTriggerEnabledKey("start")))
        assertFalse(preferences.contains(hueTriggerSceneIdKey("start")))
        assertFalse(preferences.contains(hueTriggerGroupIdKey("start")))
        assertFalse(preferences.contains(hueTriggerTransitionKey("start")))
    }

    @Test
    fun `turn off trigger action and skip window flag round-trip through preferences`() {
        val preferences = testPreferences {
            this[hueTriggerEnabledKey(HueTrigger.PAUSE)] = true
            this[hueTriggerActionKey(HueTrigger.PAUSE)] = HueTriggerAction.TURN_OFF.storageKey
            this[hueTriggerGroupIdKey(HueTrigger.PAUSE)] = "gl-living"
            this[hueTriggerGroupNameKey(HueTrigger.PAUSE)] = "Living room"
            this[hueTriggerTransitionKey(HueTrigger.PAUSE)] = 7_000
            this[hueTriggerEnabledKey(HueTrigger.STOP)] = true
            this[hueTriggerActionKey(HueTrigger.STOP)] = HueTriggerAction.TURN_OFF.storageKey
            this[hueScheduleSkipWindowWhenLightOnKey] = true
        }

        val settings = hueSettingsFromPreferences(preferences)

        val pause = settings.trigger(HueTrigger.PAUSE)
        assertTrue(pause.enabled)
        assertEquals(HueTriggerAction.TURN_OFF, pause.action)
        assertEquals("gl-living", pause.targetGroupId)
        assertEquals("Living room", pause.targetGroupName)
        assertEquals(7_000, pause.transitionMs)
        assertFalse(settings.trigger(HueTrigger.STOP).enabled)
        assertTrue(settings.schedule.skipWindowWhenLightOn)
    }

    @Test
    fun `stored schedule and media filters round-trip through preferences`() {
        val preferences = testPreferences {
            this[hueScheduleModeKey] = "sunset"
            this[hueScheduleStartMinutesKey] = 18 * 60 + 15
            this[hueScheduleEndMinutesKey] = 23 * 60 + 45
            this[hueScheduleMorningMinutesKey] = 7 * 60 + 30
            this[hueScheduleSunsetOffsetMinutesKey] = 45
            this[hueScheduleActivateDuringPlaybackKey] = false
            this[hueScheduleSkipWindowWhenLightOnKey] = true
            this[hueMediaMoviesEnabledKey] = false
            this[hueMediaShowsEnabledKey] = true
            this[hueMediaOtherEnabledKey] = false
            this[hueMediaMinDurationMinutesKey] = 25
        }

        val settings = hueSettingsFromPreferences(preferences)

        assertEquals(
            HueScheduleSettings(
                mode = HueScheduleMode.SUNSET,
                startMinutes = 1_095,
                endMinutes = 1_425,
                morningMinutes = 450,
                sunsetOffsetMinutes = 45,
                activateDuringPlayback = false,
                skipWindowWhenLightOn = true
            ),
            settings.schedule
        )
        assertEquals(
            HueMediaSettings(
                moviesEnabled = false,
                showsEnabled = true,
                otherEnabled = false,
                minDurationMinutes = 25
            ),
            settings.media
        )
    }

    @Test
    fun `unknown schedule mode and out of range filters normalize to safe values`() {
        val preferences = testPreferences {
            this[hueScheduleModeKey] = "unknown"
            this[hueScheduleStartMinutesKey] = 24 * 60 + 30
            this[hueScheduleEndMinutesKey] = -30
            this[hueScheduleMorningMinutesKey] = 48 * 60 + 15
            this[hueScheduleSunsetOffsetMinutesKey] = 999
            this[hueMediaMinDurationMinutesKey] = 99_999
        }

        val settings = hueSettingsFromPreferences(preferences)

        assertEquals(HueScheduleMode.OFF, settings.schedule.mode)
        assertEquals(30, settings.schedule.startMinutes)
        assertEquals(23 * 60 + 30, settings.schedule.endMinutes)
        assertEquals(15, settings.schedule.morningMinutes)
        assertEquals(HueScheduleSettings.MAX_SUNSET_OFFSET_MINUTES, settings.schedule.sunsetOffsetMinutes)
        assertEquals(HueMediaSettings.MAX_MIN_DURATION_MINUTES, settings.media.minDurationMinutes)
        assertTrue(settings.schedule.activateDuringPlayback)
        assertTrue(settings.media.moviesEnabled)
        assertTrue(settings.media.showsEnabled)
        assertTrue(settings.media.otherEnabled)

        val negativeOffset = hueSettingsFromPreferences(
            testPreferences {
                this[hueScheduleSunsetOffsetMinutesKey] = -999
                this[hueMediaMinDurationMinutesKey] = -10
            }
        )
        assertEquals(
            HueScheduleSettings.MIN_SUNSET_OFFSET_MINUTES,
            negativeOffset.schedule.sunsetOffsetMinutes
        )
        assertEquals(0, negativeOffset.media.minDurationMinutes)
    }

    private fun testPreferences(block: MutablePreferences.() -> Unit): Preferences =
        emptyPreferences().toMutablePreferences().apply(block).toPreferences()
}
