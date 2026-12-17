package com.nuvio.tv.data.local

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class ProfileDataStoreFactoryStartupIoTest {

    @Test
    fun `get defers datastore directory and file creation until first IO access`() = runBlocking {
        val tempDir = Files.createTempDirectory("profile_ds_lazy_io_test").toFile()
        try {
            val context = mockk<Context>(relaxed = true) {
                every { applicationContext } returns this
                every { filesDir } returns tempDir
            }
            val factory = ProfileDataStoreFactory(context)

            val store = factory.get(1, "startup_lazy_test")

            val dataStoreDir = File(tempDir, "datastore")
            val targetFile = File(dataStoreDir, "startup_lazy_test.preferences_pb")
            assertFalse("factory.get() should not synchronously create datastore dir", dataStoreDir.exists())
            assertFalse("factory.get() should not synchronously create preferences file", targetFile.exists())

            val key = stringPreferencesKey("theme")
            store.edit { it[key] = "amoled" }

            assertTrue("DataStore file should exist after first IO access", targetFile.exists())
            assertEquals("amoled", store.data.first()[key])
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `syncShadowCopy skips redundant startup copy when backup matches source`() {
        val tempDir = Files.createTempDirectory("profile_ds_shadow_skip_test").toFile()
        try {
            val source = File(tempDir, "settings.preferences_pb").apply {
                writeText("initial-content")
                setLastModified(1_700_000_000_000L)
            }
            val backup = File(tempDir, "settings.preferences_pb.bak")

            assertTrue("First sync should create backup", syncShadowCopy(source, backup, skipIfUpToDate = true))
            assertTrue(backup.exists())
            assertEquals("initial-content", backup.readText())
            assertFalse("Temp file should not remain after sync", File(tempDir, "settings.preferences_pb.bak.tmp").exists())

            assertFalse(
                "Startup sync should skip copy when backup size and mtime match source",
                syncShadowCopy(source, backup, skipIfUpToDate = true)
            )

            source.writeText("updated-content-longer")
            source.setLastModified(1_700_000_005_000L)
            assertTrue(
                "Startup sync should refresh backup after source changes",
                syncShadowCopy(source, backup, skipIfUpToDate = true)
            )
            assertEquals("updated-content-longer", backup.readText())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `syncShadowCopy always refreshes backup on explicit edit even with same length and mtime`() {
        val tempDir = Files.createTempDirectory("profile_ds_shadow_edit_test").toFile()
        try {
            val fixedMtime = 1_700_000_000_000L
            val source = File(tempDir, "flags.preferences_pb").apply {
                writeText("flag=0")
                setLastModified(fixedMtime)
            }
            val backup = File(tempDir, "flags.preferences_pb.bak")

            assertTrue(syncShadowCopy(source, backup, skipIfUpToDate = false))
            assertEquals("flag=0", backup.readText())

            source.writeText("flag=1")
            source.setLastModified(fixedMtime)
            assertTrue(
                "Explicit edit sync must overwrite backup even if length and mtime match",
                syncShadowCopy(source, backup, skipIfUpToDate = false)
            )
            assertEquals("flag=1", backup.readText())
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
