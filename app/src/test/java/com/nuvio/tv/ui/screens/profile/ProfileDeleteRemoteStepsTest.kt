package com.nuvio.tv.ui.screens.profile

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nuvio.tv.MainDispatcherRule
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.core.sync.ProfileSyncService
import com.nuvio.tv.data.local.ProfileLockStateDataStore
import com.nuvio.tv.data.local.ThemeDataStore
import com.nuvio.tv.data.remote.supabase.ProfileBackgroundRepository
import com.nuvio.tv.data.repository.MemberAccessRepository
import com.nuvio.tv.domain.model.MemberAccess
import com.nuvio.tv.domain.model.UserProfile
import com.nuvio.tv.ui.screens.settings.ProfileSettingsViewModel
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ProfileDeleteRemoteStepsTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val localDeleteStarted = CompletableDeferred<Unit>()
    private val finishLocalDelete = CompletableDeferred<Unit>()
    private val profileManager = mockk<ProfileManager>(relaxed = true) {
        every { activeProfileId } returns MutableStateFlow(1)
        every { profiles } returns MutableStateFlow((1..2).map { UserProfile(it, "Profile $it", "#1E88E5") })
        every { activeProfile } returns null
        coEvery { deleteProfile(2) } coAnswers { localDeleteStarted.complete(Unit); finishLocalDelete.await(); true }
    }
    private val profileSyncService = mockk<ProfileSyncService>(relaxed = true) {
        coEvery { pullProfileLockStates() } returns Result.success(emptyMap())
        coEvery { deleteProfileData(any()) } returns Result.success(Unit)
        coEvery { pushToRemote() } returns Result.success(Unit)
    }

    @Test
    fun `Back during a delete on the profile screen still deletes the profile on the server`() =
        runTest(mainDispatcherRule.dispatcher) {
            val viewModel = ProfileSelectionViewModel(
                profileManager, profileSyncService, mockk(relaxed = true), mockk(relaxed = true),
                mockk<ProfileBackgroundRepository>(relaxed = true) { every { catalog } returns MutableStateFlow(emptyList()) },
                mockk<MemberAccessRepository>(relaxed = true) { every { access } returns MutableStateFlow(MemberAccess.None) },
                mockk<ProfileLockStateDataStore>(relaxed = true) { every { pinEnabled } returns flowOf(emptyMap()) },
                mockk<ThemeDataStore>(relaxed = true) { every { observeThemeForProfile(any()) } returns flowOf(null) }
            )
            assertRemoteDeleteSurvivesBack(viewModel, viewModel::deleteProfile)
        }

    @Test
    fun `Back during a delete in profile settings still deletes the profile on the server`() =
        runTest(mainDispatcherRule.dispatcher) {
            val viewModel = ProfileSettingsViewModel(profileManager, profileSyncService)
            assertRemoteDeleteSurvivesBack(viewModel, viewModel::deleteProfile)
        }

    private fun TestScope.assertRemoteDeleteSurvivesBack(viewModel: ViewModel, delete: (Int) -> Unit) {
        delete(2)
        runCurrent()
        assertTrue("the local delete is running", localDeleteStarted.isCompleted)

        viewModel.viewModelScope.cancel()
        finishLocalDelete.complete(Unit)
        runCurrent()

        coVerify(exactly = 1) { profileSyncService.deleteProfileData(2) }
        coVerify(exactly = 1) { profileSyncService.pushToRemote() }
    }
}
