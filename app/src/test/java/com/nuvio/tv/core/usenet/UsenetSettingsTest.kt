package com.nuvio.tv.core.usenet

import android.content.Context
import android.content.SharedPreferences
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import kotlinx.coroutines.Job
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class UsenetSettingsTest {
    private fun preferencesContext(values: MutableMap<String, Any>): Context {
        val context = mockk<Context>()
        val preferences = mockk<SharedPreferences>()
        val editor = mockk<SharedPreferences.Editor>()
        every { context.getSharedPreferences("usenet_performance", Context.MODE_PRIVATE) } returns preferences
        every { preferences.getString(any(), any()) } answers { values[firstArg()] as? String ?: secondArg() }
        every { preferences.getInt(any(), any()) } answers { values[firstArg()] as? Int ?: secondArg() }
        every { preferences.getBoolean(any(), any()) } answers { values[firstArg()] as? Boolean ?: secondArg() }
        every { preferences.edit() } returns editor
        every { editor.putString(any(), any()) } answers { values[firstArg()] = secondArg<String>(); editor }
        every { editor.putBoolean(any(), any()) } answers { values[firstArg()] = secondArg<Boolean>(); editor }
        every { editor.apply() } returns Unit
        return context
    }

    @Test fun `profile defaults to low memory on low ram devices and balanced elsewhere`() {
        assertEquals("low-memory", UsenetSettings.read(preferencesContext(mutableMapOf()), lowRamTier = true).profile)
        assertEquals("balanced", UsenetSettings.read(preferencesContext(mutableMapOf()), lowRamTier = false).profile)
    }

    @Test fun `a saved balanced profile moves to low memory once on low ram devices`() {
        val values = mutableMapOf<String, Any>("profile" to "balanced")
        val context = preferencesContext(values)
        assertEquals("low-memory", UsenetSettings.read(context, lowRamTier = true).profile)
        assertEquals("low-memory", values["profile"])
        assertEquals(true, values["lowRamProfileMigrated"])
        values["profile"] = "balanced"
        assertEquals("balanced", UsenetSettings.read(context, lowRamTier = true).profile)
    }

    @Test fun `a saved balanced profile stays on other devices`() {
        val values = mutableMapOf<String, Any>("profile" to "balanced")
        assertEquals("balanced", UsenetSettings.read(preferencesContext(values), lowRamTier = false).profile)
        assertFalse(values.containsKey("lowRamProfileMigrated"))
    }

    @Test fun `other saved profiles are kept`() {
        assertEquals("throughput", UsenetSettings.read(preferencesContext(mutableMapOf("profile" to "throughput")), lowRamTier = true).profile)
        assertEquals("low-memory", UsenetSettings.read(preferencesContext(mutableMapOf("profile" to "low-memory")), lowRamTier = false).profile)
    }

    @Test fun `an unknown saved profile falls back to the device default`() {
        assertEquals("low-memory", UsenetSettings.read(preferencesContext(mutableMapOf("profile" to "turbo")), lowRamTier = true).profile)
        assertEquals("balanced", UsenetSettings.read(preferencesContext(mutableMapOf("profile" to "turbo")), lowRamTier = false).profile)
    }

    @Test fun `fallback defaults off and toggle persists across settings instances`() {
        val values = mutableMapOf<String, Any>()
        val context = mockk<Context>()
        val preferences = mockk<SharedPreferences>()
        val editor = mockk<SharedPreferences.Editor>()
        every { context.getSharedPreferences("usenet_performance", Context.MODE_PRIVATE) } returns preferences
        every { preferences.getString(any(), any()) } answers { values[firstArg()] as? String ?: secondArg() }
        every { preferences.getInt(any(), any()) } answers { values[firstArg()] as? Int ?: secondArg() }
        every { preferences.getBoolean(any(), any()) } answers { values[firstArg()] as? Boolean ?: secondArg() }
        every { preferences.edit() } returns editor
        every { editor.putString(any(), any()) } answers { values[firstArg()] = secondArg<String>(); editor }
        every { editor.putInt(any(), any()) } answers { values[firstArg()] = secondArg<Int>(); editor }
        every { editor.putBoolean(any(), any()) } answers { values[firstArg()] = secondArg<Boolean>(); editor }
        every { editor.remove(any()) } answers { values.remove(firstArg<String>()); editor }
        every { editor.apply() } returns Unit

        mockkObject(UsenetSidecar.Companion)
        try {
            val sidecar = mockk<UsenetSidecar>()
            every { UsenetSidecar.get(context) } returns sidecar
            every { sidecar.settingsChanged() } returns Job()
            val settings = UsenetSettings(context)
            assertFalse(UsenetConfiguration().holeFilling)
            assertFalse(settings.settings.value.holeFilling)
            assertEquals(5, settings.settings.value.maxMissingArticles)
            assertEquals(2, settings.settings.value.maxConsecutiveMissing)
            settings.update(settings.settings.value.copy(holeFilling = true, maxMissingArticles = 50, maxConsecutiveMissing = 10))
            val restoredHoles = UsenetSettings(context).settings.value
            assertTrue(restoredHoles.holeFilling)
            assertEquals(50, restoredHoles.maxMissingArticles)
            assertEquals(10, restoredHoles.maxConsecutiveMissing)
            for (invalid in listOf(
                restoredHoles.copy(maxMissingArticles = 0),
                restoredHoles.copy(maxMissingArticles = 51),
                restoredHoles.copy(maxConsecutiveMissing = 0),
                restoredHoles.copy(maxConsecutiveMissing = 11),
                restoredHoles.copy(maxMissingArticles = 1, maxConsecutiveMissing = 2)
            )) {
                assertThrows(IllegalArgumentException::class.java) { settings.update(invalid) }
            }
            settings.update(restoredHoles.copy(holeFilling = false))
            assertFalse(UsenetSettings(context).settings.value.holeFilling)
            values["maxMissingArticles"] = -1
            values["maxConsecutiveMissing"] = 100
            assertEquals(1, UsenetSettings.read(context).maxMissingArticles)
            assertEquals(1, UsenetSettings.read(context).maxConsecutiveMissing)
            assertEquals(5, UsenetConfiguration().fallbackMaxAttempts)
            assertEquals(5, settings.settings.value.fallbackMaxAttempts)
            settings.update(settings.settings.value.copy(fallbackMaxAttempts = 50))
            assertEquals(50, settings.settings.value.fallbackMaxAttempts)
            assertEquals(50, UsenetSettings(context).settings.value.fallbackMaxAttempts)
            settings.update(settings.settings.value.copy(fallbackMaxAttempts = 1))
            assertEquals(1, UsenetSettings(context).settings.value.fallbackMaxAttempts)
            for (invalid in listOf(0, 51)) {
                assertThrows(IllegalArgumentException::class.java) {
                    settings.update(settings.settings.value.copy(fallbackMaxAttempts = invalid))
                }
            }
            values["fallbackMaxAttempts"] = 100
            assertEquals(50, UsenetSettings.read(context).fallbackMaxAttempts)
            values["fallbackMaxAttempts"] = -1
            assertEquals(1, UsenetSettings.read(context).fallbackMaxAttempts)
            assertFalse(UsenetConfiguration().fallbackEnabled)
            assertFalse(settings.settings.value.fallbackEnabled)
            assertFalse(UsenetConfiguration().prewarmOnLaunch)
            assertFalse(UsenetConfiguration().prefetchResults)
            assertFalse(UsenetConfiguration().allowPrivateNetwork)
            assertFalse(settings.settings.value.allowPrivateNetwork)
            settings.update(settings.settings.value.copy(allowPrivateNetwork = true))
            assertTrue(UsenetSettings(context).settings.value.allowPrivateNetwork)
            settings.update(settings.settings.value.copy(allowPrivateNetwork = false))
            assertFalse(UsenetSettings(context).settings.value.allowPrivateNetwork)
            assertFalse(settings.settings.value.prewarmOnLaunch)
            assertFalse(settings.settings.value.prefetchResults)
            settings.update(settings.settings.value.copy(prewarmOnLaunch = true, prefetchResults = true))
            assertTrue(UsenetSettings(context).settings.value.prewarmOnLaunch)
            assertTrue(UsenetSettings(context).settings.value.prefetchResults)
            settings.update(settings.settings.value.copy(fallbackEnabled = true))
            assertTrue(settings.settings.value.fallbackEnabled)
            assertTrue(UsenetSettings(context).settings.value.fallbackEnabled)
            settings.update(settings.settings.value.copy(fallbackEnabled = false))
            assertFalse(settings.settings.value.fallbackEnabled)
            assertFalse(UsenetSettings(context).settings.value.fallbackEnabled)

            // Only a User-Agent the user chose is stored: Nuvio's own stays automatic and follows app updates.
            assertEquals(NUVIO_USER_AGENT, settings.settings.value.searchAgent)
            assertEquals(NUVIO_USER_AGENT, settings.settings.value.downloadAgent)
            settings.update(settings.settings.value.copy(searchUserAgent = "MyClient/1.0", downloadUserAgent = "Downloader/2.0"))
            assertEquals("MyClient/1.0", UsenetSettings(context).settings.value.searchAgent)
            assertEquals("Downloader/2.0", UsenetSettings(context).settings.value.downloadAgent)
            settings.update(settings.settings.value.copy(searchUserAgent = " $NUVIO_USER_AGENT "))
            assertEquals("", UsenetSettings(context).settings.value.searchUserAgent)
            assertEquals("Downloader/2.0", UsenetSettings(context).settings.value.downloadAgent)
            assertThrows(IllegalArgumentException::class.java) {
                settings.update(settings.settings.value.copy(searchUserAgent = "a\r\nb: c"))
            }
            assertThrows(IllegalArgumentException::class.java) {
                settings.update(settings.settings.value.copy(downloadUserAgent = "a\r\nb: c"))
            }
            values["downloadUserAgent"] = "Nüvio"
            assertEquals(NUVIO_USER_AGENT, UsenetSettings.read(context).downloadAgent)
        } finally {
            unmockkObject(UsenetSidecar.Companion)
        }
    }
}
