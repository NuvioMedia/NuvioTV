package com.nuvio.tv.core.auth

import android.content.Context
import com.nuvio.tv.core.profile.ProfileScopedCredentialStore
import com.nuvio.tv.core.sync.androidtv.AndroidTvChannelManager
import com.nuvio.tv.data.local.CalendarStore
import com.nuvio.tv.data.local.ProfileDataStore
import com.nuvio.tv.data.local.ProfileDataStoreFactory
import com.nuvio.tv.data.local.ProfileLockStateDataStore
import com.nuvio.tv.data.local.TraktLibraryStore
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AccountLocalDataResetServiceTest {

    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun `clearAfterSignOut deletes Trakt library disk cache directory along with account caches`() = runTest {
        val traktFile = File(folder.root, "${TraktLibraryStore.DIRECTORY}/${TraktLibraryStore.fileName(1)}").apply {
            parentFile?.mkdirs()
            writeText("{}")
        }
        val calendarFile = File(folder.root, "${CalendarStore.DIRECTORY}/user_p1.json").apply {
            parentFile?.mkdirs()
            writeText("{}")
        }
        val unrelatedFile = File(folder.root, "keep_me.txt").apply {
            writeText("ok")
        }
        val context = mockk<Context> {
            every { filesDir } returns folder.root
        }
        val service = AccountLocalDataResetService(
            context = context,
            profileDataStoreFactory = mockk<ProfileDataStoreFactory>(relaxed = true),
            profileDataStore = mockk<ProfileDataStore>(relaxed = true),
            profileLockStateDataStore = mockk<ProfileLockStateDataStore>(relaxed = true),
            credentialStores = emptySet<ProfileScopedCredentialStore>(),
            androidTvChannelManager = mockk<AndroidTvChannelManager>(relaxed = true)
        )

        service.clearAfterSignOut()

        assertFalse(traktFile.exists())
        assertFalse(File(folder.root, TraktLibraryStore.DIRECTORY).exists())
        assertFalse(calendarFile.exists())
        assertTrue(unrelatedFile.exists())
    }
}
