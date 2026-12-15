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

    @Test fun failedCommitRestoresPriorPlaybackAndCredentialCiphertexts() {
        val playback = UsenetSettings(context)
        playback.update(playback.settings.value.copy(readAhead = 32))
        val store = sources()
        val provider = UsenetProvider(name = "Sample", host = "sample.invalid", password = "test-only-password")
        val current = UsenetSourceConfiguration(providers = listOf(provider), minResolution = 720)
        val other = UsenetSourceConfiguration(maxAgeDays = 90)
        store.update(current, 1)
        store.update(other, 2)

        val before = context.getSharedPreferences(UsenetSettings.SOURCE_STORE, Context.MODE_PRIVATE).all.toMap()
        val incoming = UsenetSourceConfiguration(minResolution = 1080)
        val key = "only for testing".toCharArray()
        val plan = try {
            val bytes = UsenetBackup.export(playback.settings.value.copy(readAhead = 128), incoming, key)
            UsenetBackup.prepare(bytes, key, playback.settings.value, current)
        } finally { key.fill('\u0000') }

        var attemptedWrite = false
        val error = assertThrows(IllegalStateException::class.java) {
            store.restore(plan, 1, playback, persistBackup = { editor ->
                // Reproduce a commit that changes the preferences, then reports failure.
                assertTrue(editor.commit())
                attemptedWrite = true
                false
            }) { true }
        }
        assertTrue(attemptedWrite)
        assertEquals("Could not save Usenet settings", error.message)
        assertEquals(before, context.getSharedPreferences(UsenetSettings.SOURCE_STORE, Context.MODE_PRIVATE).all)
        assertEquals(current, store.read(1))
        assertEquals(current, sources().read(1))
        assertEquals(other, sources().read(2))
        assertEquals(32, playback.settings.value.readAhead)
        assertEquals(32, UsenetSettings.read(context).readAhead)
    }
}
