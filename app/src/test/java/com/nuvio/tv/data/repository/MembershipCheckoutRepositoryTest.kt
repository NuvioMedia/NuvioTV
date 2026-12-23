package com.nuvio.tv.data.repository

import com.nuvio.tv.core.auth.AuthManager
import com.nuvio.tv.data.remote.api.SupportersApi
import com.nuvio.tv.data.remote.api.TvCheckoutResponse
import com.nuvio.tv.domain.model.AuthState
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import retrofit2.Response

@OptIn(ExperimentalCoroutinesApi::class)
class MembershipCheckoutRepositoryTest {
    private val account = AuthState.FullAccount("account", "user@example.com")
    private val state = MutableStateFlow<AuthState>(account)
    private val auth = mockk<AuthManager> {
        every { authState } returns state
        every { hostedAccessToken(account.userId) } returns "tv-session"
    }
    private val api = mockk<SupportersApi>()
    private val links = MembershipCheckoutRepository(auth, api).links
    private val fallback = MembershipLink("https://nuvio.tv/support")

    @Test
    fun `signed out and non-hosted sessions never send credentials`() = runTest {
        state.value = AuthState.SignedOut
        assertEquals(fallback, links.filterNotNull().first())
        state.value = account
        every { auth.hostedAccessToken(account.userId) } returns null
        assertEquals(fallback, links.filterNotNull().first())
        coVerify(exactly = 0) { api.createCheckout(any()) }
    }

    @Test
    fun `only the short-lived code goes in the URL and it rotates while visible`() = runTest {
        val code = "x".repeat(43)
        coEvery { api.createCheckout("Bearer tv-session") } returnsMany listOf(
            Response.success(TvCheckoutResponse(code, "4321", 120)),
            Response.success(TvCheckoutResponse("y".repeat(43), "5678", 120))
        )
        val results = mutableListOf<MembershipLink?>()
        val job = backgroundScope.launch { links.toList(results) }
        runCurrent()
        assertEquals(MembershipLink("https://nuvio.tv/support/tv#$code", "4321"), results.last())
        advanceTimeBy(115_000)
        assertEquals("5678", results.last()?.reference)
        job.cancel()
        advanceTimeBy(130_000)
        coVerify(exactly = 2) { api.createCheckout(any()) }
    }

    @Test
    fun `account changes clear the displayed code and cancel outstanding requests`() = runTest {
        coEvery { api.createCheckout("Bearer tv-session") } returns
            Response.success(TvCheckoutResponse("a".repeat(43), "1234", 120))
        every { auth.hostedAccessToken("other") } returns "second"
        coEvery { api.createCheckout("Bearer second") } coAnswers { awaitCancellation() }
        val results = mutableListOf<MembershipLink?>()
        backgroundScope.launch { links.toList(results) }
        runCurrent()
        assertEquals("1234", results.last()?.reference)
        state.value = AuthState.FullAccount("other", "other@example.com")
        runCurrent()
        assertNull(results.last())
        state.value = AuthState.SignedOut
        runCurrent()
        assertEquals(fallback, results.last())
    }

    @Test
    fun `invalid responses and timeouts fall back to public membership`() = runTest {
        coEvery { api.createCheckout(any()) } returns Response.success(TvCheckoutResponse("bad", "0000", 120))
        assertEquals(fallback, links.filterNotNull().first())
        coEvery { api.createCheckout(any()) } coAnswers { awaitCancellation() }
        assertEquals(fallback, links.filterNotNull().first())
    }
}
