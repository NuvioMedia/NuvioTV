package com.nuvio.tv.core.usenet

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dagger.Lazy
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class UsenetBackupStorageTest {
    private val context = object : ContextWrapper(InstrumentationRegistry.getInstrumentation().targetContext) {
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
            baseContext.getSharedPreferences(name + "_backup_test", mode)
    }

    private fun sources() = UsenetSourceSettings(context, Lazy { error("Only explicit test profiles") })

    @Before @After fun reset() {
        for (name in listOf("usenet_performance", UsenetSettings.SOURCE_STORE)) {
            context.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit()
        }
    }

    @Test fun importIsAtomicProfileScopedAndReencryptedByTheDevice() {
        context.getSharedPreferences("usenet_performance", Context.MODE_PRIVATE)
            .edit().putInt("readAhead", 32).commit()
        val playback = UsenetSettings(context)
        val store = sources()
        val original = UsenetSourceConfiguration(maxAgeDays = 30)
        store.update(original, 1)
        store.update(original.copy(maxAgeDays = 90), 2)
        val provider = UsenetProvider(name = "Sample", host = "sample.invalid", password = "test-only-password")
        val incoming = UsenetSourceConfiguration(providers = listOf(provider), minResolution = 1080)
        val phrase = "only for testing".toCharArray()
        val bytes = UsenetBackup.export(UsenetConfiguration(readAhead = 128, allowPrivateNetwork = true), incoming, phrase)
        val plan = UsenetBackup.prepare(bytes, phrase, playback.settings.value, store.read(1))

        assertEquals(32, UsenetSettings.read(context).readAhead)
        assertEquals(original, store.read(1))
        assertTrue(runCatching { store.restore(plan, 1, playback) { false } }.isFailure)
        assertEquals(original, sources().read(1))
        assertEquals(32, UsenetSettings.read(context).readAhead)
        store.restore(plan, 1, playback) { true }

        val reopened = sources()
        assertEquals(incoming, reopened.read(1))
        assertEquals(90, reopened.read(2).maxAgeDays)
        assertEquals(128, UsenetSettings(context).settings.value.readAhead)
        assertFalse(UsenetSettings.read(context).allowPrivateNetwork)
        val stored = context.getSharedPreferences(UsenetSettings.SOURCE_STORE, Context.MODE_PRIVATE)
        assertFalse(stored.all.values.any { it.toString().contains(provider.password) })
        assertTrue(runCatching { store.restore(plan, 1, playback) { true } }.isFailure)

        val second = UsenetBackup.prepare(bytes, phrase, playback.settings.value, store.read(1))
        store.restore(second, 1, playback, allowNewPrivateAccess = true) { true }
        assertTrue(UsenetSettings.read(context).allowPrivateNetwork)
        playback.update(playback.settings.value.copy(readAhead = 256))
        assertEquals(256, UsenetSettings.read(context).readAhead)
        store.clearAllProfiles()
        assertEquals(UsenetSourceConfiguration(), sources().read(1))
        assertEquals(UsenetSourceConfiguration(), sources().read(2))
        assertEquals(256, UsenetSettings.read(context).readAhead)
    }
}
