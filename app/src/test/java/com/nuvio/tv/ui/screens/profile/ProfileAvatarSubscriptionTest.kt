package com.nuvio.tv.ui.screens.profile

import androidx.lifecycle.viewModelScope
import com.nuvio.tv.MainDispatcherRule
import com.nuvio.tv.data.remote.supabase.AvatarRepository
import com.nuvio.tv.domain.model.MemberAccess
import com.nuvio.tv.domain.model.UserProfile
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ProfileAvatarSubscriptionTest {
    @get:Rule val main = MainDispatcherRule()

    @Test
    fun `a short screen pause reuses resolved avatars and a long absence stops collection`() = runTest(main.dispatcher) {
        val profile = UserProfile(1, "Primary", "#000000", avatarId = "one")
        val avatars = mockk<AvatarRepository>(relaxUnitFun = true) {
            every { observeAvatarCatalog(false) } returns flowOf(emptyList())
            coEvery { getAvatarImageUrl("one", any()) } returns "https://example.org/one.png"
        }
        val vm = ProfileSelectionViewModel(
            profileManager = mockk {
                every { activeProfileId } returns MutableStateFlow(1)
                every { profiles } returns MutableStateFlow(listOf(profile))
            },
            profileSyncService = mockk { coEvery { pullProfileLockStates() } returns Result.success(emptyMap()) },
            profileSettingsSyncService = mockk(),
            avatarRepository = avatars,
            profileBackgroundRepository = mockk(relaxed = true) { every { catalog } returns MutableStateFlow(emptyList()) },
            memberAccessRepository = mockk { every { access } returns MutableStateFlow(MemberAccess.None) },
            profileLockStateDataStore = mockk(relaxed = true) { every { pinEnabled } returns flowOf(emptyMap()) },
            themeDataStore = mockk { every { observeThemeForProfile(any()) } returns flowOf(null) }
        )
        fun subscribe() = backgroundScope.launch { vm.avatarImageUrlsById.collect {} }
        try {
            val first = subscribe()
            runCurrent()
            first.cancelAndJoin()
            advanceTimeBy(4_999)
            val second = subscribe()
            runCurrent()
            coVerify(exactly = 1) { avatars.getAvatarImageUrl("one", any()) }
            second.cancelAndJoin()
            advanceTimeBy(5_001)
            val third = subscribe()
            runCurrent()
            coVerify(exactly = 2) { avatars.getAvatarImageUrl("one", any()) }
            third.cancelAndJoin()
        } finally {
            vm.viewModelScope.cancel()
        }
    }
}
