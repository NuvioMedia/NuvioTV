package com.nuvio.tv.data.local

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import io.mockk.every
import io.mockk.mockk
import io.mockk.verifySequence
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ProfileDataStoreFactoryStartupIoTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun `a failed edit backup is retried on the next read after startup`() = runTest {
        val key = stringPreferencesKey("theme")
        val delegate = HookedPreferencesStore(preferencesOf(key to "light"))
        val factory = mockk<ProfileDataStoreFactory>()
        every { factory.writeShadowCopy("settings", true) } returns true
        every { factory.writeShadowCopy("settings", false) } returns false
        val store = ShadowCopyDataStore(delegate, "settings", this, factory)

        assertEquals("light", store.data.first()[key])
        testScheduler.runCurrent()
        store.edit { it[key] = "dark" }
        testScheduler.runCurrent()
        assertEquals("dark", store.data.first()[key])
        testScheduler.runCurrent()
        verifySequence {
            factory.writeShadowCopy("settings", true)
            factory.writeShadowCopy("settings", false)
            factory.writeShadowCopy("settings", true)
        }
    }

    @Test
    fun `unchanged migration edits check the backup once without forcing a write`() = runTest {
        val key = stringPreferencesKey("version")
        val delegate = HookedPreferencesStore(preferencesOf(key to "1"))
        val factory = mockk<ProfileDataStoreFactory>()
        every { factory.writeShadowCopy("settings", any()) } returns true
        val store = ShadowCopyDataStore(delegate, "settings", this, factory)

        repeat(2) {
            store.edit { it[key] = "1" }
            testScheduler.runCurrent()
        }
        verifySequence { factory.writeShadowCopy("settings", true) }
    }

    private fun withFactory(block: suspend (ProfileDataStoreFactory) -> Unit) = runBlocking {
        val context = mockk<Context>(relaxed = true) {
            every { applicationContext } returns this
            every { filesDir } returns folder.root
        }
        val factory = ProfileDataStoreFactory(context)
        try {
            block(factory)
        } finally {
            factory.clearProfile(2)
        }
    }

    @Test
    fun `get defers datastore directory and file creation until first IO access`() = withFactory { factory ->
        val store = factory.get(2, "startup")
        val dir = File(folder.root, "datastore")
        val target = File(dir, "startup_p2.preferences_pb")
        assertFalse(dir.exists())

        dir.mkdirs()
        val interruptedCopy = File(dir, "${target.name}.bak.tmp")
        interruptedCopy.writeText("interrupted")
        assertTrue(store.data.first().asMap().isEmpty())
        assertFalse(interruptedCopy.exists())

        val key = stringPreferencesKey("theme")
        store.edit { it[key] = "amoled" }
        assertTrue(target.exists())
        assertEquals("amoled", store.data.first()[key])
    }

    @Test
    fun `sign out removes profile backups and interrupted copies but retains standalone stores`() = withFactory { factory ->
        val dir = File(folder.root, "datastore").apply { mkdirs() }
        val store = factory.get(2, "library")
        val key = stringPreferencesKey("test")
        store.edit { it[key] = "before" }
        val retained = listOf("debug_settings.preferences_pb", "debug_settings.preferences_pb.bak",
            "debug_settings.preferences_pb.bak.tmp", "other.tmp")
        val removed = listOf("library.preferences_pb", "library.preferences_pb.bak",
            "library.preferences_pb.bak.tmp", "library_p3.preferences_pb.bak.tmp")
        (retained + removed).forEach { File(dir, it).writeText("existing") }

        factory.clearProfileScopedData()

        removed.forEach { assertFalse(it, File(dir, it).exists()) }
        retained.forEach { assertEquals("existing", File(dir, it).readText()) }
        assertFalse(File(dir, "library_p2.preferences_pb.bak").exists())
        assertFalse(File(dir, "library_p2.preferences_pb.bak.tmp").exists())
        assertTrue(store.data.first().asMap().isEmpty())
    }

    private val source get() = File(folder.root, "settings.preferences_pb")
    private val backup get() = File(folder.root, "settings.preferences_pb.bak")

    @Test
    fun `startup creates missing backups, skips identical ones and refreshes changed files`() {
        source.writeText("initial-content")
        assertTrue(syncShadowCopy(source, backup, skipIfUpToDate = true))
        assertEquals("initial-content", backup.readText())
        assertFalse(File(folder.root, "${backup.name}.tmp").exists())
        assertFalse(syncShadowCopy(source, backup, skipIfUpToDate = true))

        source.writeText("updated-content-longer")
        assertTrue(syncShadowCopy(source, backup, skipIfUpToDate = true))
        assertEquals("updated-content-longer", backup.readText())
    }

    @Test
    fun `explicit edits force a backup even with matching bytes and metadata`() {
        checkMatchingMetadata(skipIfUpToDate = false)
    }

    @Test
    fun `startup compares bytes when metadata matches`() {
        checkMatchingMetadata(skipIfUpToDate = true)
    }

    private fun checkMatchingMetadata(skipIfUpToDate: Boolean) {
        val timestamp = 1_700_000_000_000L
        source.writeText("flag=0")
        assertTrue(source.setLastModified(timestamp))
        assertTrue(syncShadowCopy(source, backup, skipIfUpToDate))
        assertEquals(!skipIfUpToDate, syncShadowCopy(source, backup, skipIfUpToDate))

        source.writeText("flag=1")
        assertTrue(source.setLastModified(timestamp))
        assertEquals(backup.lastModified(), source.lastModified())
        assertTrue(syncShadowCopy(source, backup, skipIfUpToDate))
        assertEquals("flag=1", backup.readText())
    }
}
