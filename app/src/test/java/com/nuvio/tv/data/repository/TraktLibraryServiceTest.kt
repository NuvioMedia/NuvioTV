package com.nuvio.tv.data.repository

import android.content.Context
import com.nuvio.tv.R
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.data.local.TraktAuthDataStore
import com.nuvio.tv.data.local.TraktAuthState
import com.nuvio.tv.data.local.TraktLibraryStore
import com.nuvio.tv.data.remote.api.TraktApi
import com.nuvio.tv.data.remote.dto.trakt.TraktIdsDto
import com.nuvio.tv.data.remote.dto.trakt.TraktListItemDto
import com.nuvio.tv.data.remote.dto.trakt.TraktListSummaryDto
import com.nuvio.tv.data.remote.dto.trakt.TraktShowDto
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import retrofit2.Response

class TraktLibraryServiceTest {

    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun `observe flows emit immediately while initial Trakt fetch is still pending`() = runBlocking {
        val releaseNetwork = CompletableDeferred<Unit>()
        val fetchStarted = CompletableDeferred<Unit>()
        val traktApi = mockk<TraktApi>()
        val traktAuthService = mockk<TraktAuthService>()
        val appContext = mockk<Context>(relaxed = true) {
            every { getString(R.string.library_watchlist) } returns "Watchlist"
            every { filesDir } returns folder.root
        }
        val profileManager = mockk<ProfileManager> {
            every { activeProfileId } returns MutableStateFlow(1)
        }
        val traktAuthDataStore = mockk<TraktAuthDataStore> {
            every { stateForProfile(any()) } returns MutableStateFlow(
                TraktAuthState(accessToken = "access", refreshToken = "refresh", userSlug = "test-user")
            )
        }

        coEvery {
            traktApi.getUserWatchlist(
                authorization = any(),
                id = any(),
                type = "movies",
                sort = any(),
                extended = any(),
                page = any(),
                limit = any()
            )
        } coAnswers {
            fetchStarted.complete(Unit)
            releaseNetwork.await()
            Response.success(emptyList())
        }
        coEvery {
            traktApi.getUserWatchlist(
                authorization = any(),
                id = any(),
                type = "shows",
                sort = any(),
                extended = any(),
                page = any(),
                limit = any()
            )
        } returns Response.success(
            listOf(
                TraktListItemDto(
                    rank = 1,
                    listedAt = "2026-12-01T10:00:00.000Z",
                    type = "show",
                    show = TraktShowDto(
                        title = "Test Series",
                        year = 2026,
                        ids = TraktIdsDto(trakt = 42, imdb = "tt1234567", tmdb = 99)
                    )
                )
            )
        )
        coEvery {
            traktApi.getUserLists(authorization = any(), id = any())
        } returns Response.success(emptyList<TraktListSummaryDto>())
        coEvery {
            traktAuthService.executeAuthorizedRequest<Any>(any())
        } coAnswers {
            val call = firstArg<suspend (String) -> Response<Any>>()
            call("Bearer test-token")
        }

        val service = TraktLibraryService(
            appContext = appContext,
            traktApi = traktApi,
            traktAuthService = traktAuthService,
            profileManager = profileManager,
            traktAuthDataStore = traktAuthDataStore,
            libraryStore = TraktLibraryStore(appContext)
        )
        try {
            withTimeout(2_000) { fetchStarted.await() }

            assertTrue(withTimeout(1_000) { service.observeAllItems().first() }.isEmpty())
            assertTrue(withTimeout(1_000) { service.observeListTabs().first() }.isEmpty())
            assertTrue(withTimeout(1_000) { service.observeMembership("tt1234567", "series").first() }.isEmpty())

            releaseNetwork.complete(Unit)

            val loadedItems = withTimeout(2_000) {
                service.observeAllItems().first { it.isNotEmpty() }
            }
            assertEquals(listOf("tt1234567"), loadedItems.map { it.id })
            assertEquals(
                listOf(TraktLibraryService.WATCHLIST_KEY),
                withTimeout(2_000) { service.observeListTabs().first { it.isNotEmpty() } }.map { it.key }
            )
            assertEquals(
                setOf(TraktLibraryService.WATCHLIST_KEY),
                withTimeout(2_000) { service.observeMembership("tt1234567", "series").first { it.isNotEmpty() } }
            )
        } finally {
            service.shutdownForTest()
        }
    }
}
