package com.nuvio.tv.data.local

import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import com.nuvio.tv.domain.model.HueSettings
import com.nuvio.tv.domain.model.HueTrigger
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
        assertEquals(3_000, settings.trigger(HueTrigger.START).transitionMs)
        assertEquals(2_000, settings.trigger(HueTrigger.PAUSE).transitionMs)
        assertEquals(2_000, settings.trigger(HueTrigger.PLAY).transitionMs)
        assertEquals(3_000, settings.trigger(HueTrigger.STOP).transitionMs)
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
            this[hueTriggerEnabledKey(HueTrigger.START)] = true
            this[hueTriggerSceneIdKey(HueTrigger.START)] = " "
            this[hueTriggerTransitionKey(HueTrigger.START)] = 999_999
            this[hueTriggerTransitionKey(HueTrigger.STOP)] = -50
        }

        val settings = hueSettingsFromPreferences(preferences)

        assertFalse(settings.trigger(HueTrigger.START).enabled)
        assertEquals(HueSettings.MAX_TRANSITION_MS, settings.trigger(HueTrigger.START).transitionMs)
        assertEquals(HueSettings.MIN_TRANSITION_MS, settings.trigger(HueTrigger.STOP).transitionMs)
    }

    private fun testPreferences(block: MutablePreferences.() -> Unit): Preferences =
        emptyPreferences().toMutablePreferences().apply(block).toPreferences()
}
