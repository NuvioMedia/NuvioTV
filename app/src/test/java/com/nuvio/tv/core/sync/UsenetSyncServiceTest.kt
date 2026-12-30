package com.nuvio.tv.core.sync

import com.nuvio.tv.core.auth.AuthManager
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.core.usenet.UsenetProvider
import com.nuvio.tv.core.usenet.UsenetSourceConfiguration
import com.nuvio.tv.core.usenet.UsenetSourceSettings
import com.nuvio.tv.domain.model.AuthState
import io.github.jan.supabase.postgrest.Postgrest
import io.github.jan.supabase.postgrest.result.PostgrestResult
import io.github.jan.supabase.serializer.KotlinXSerializer
import io.ktor.http.Headers
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UsenetSyncServiceTest {
    private val account = MutableStateFlow<AuthState>(AuthState.FullAccount("owner", "test@example.org"))
    private val activeId = MutableStateFlow(1)
    private val edits = MutableSharedFlow<Int>()
    private val saved = mutableMapOf<Int, UsenetSyncLink>()
    private var local = UsenetSourceConfiguration(providers = listOf(UsenetProvider("p", "News", "news.test")))
    private var cloud: JsonObject? = null
    private var revision = 0L
    private var uuid = "profile"
    private var pulls = 0
    private var pushes = 0
    private var beforePull: suspend () -> Unit = {}
    private var beforePush: () -> Unit = {}
    private val settings = mockk<UsenetSourceSettings> {
        every { localChanges } returns edits
        every { read(any()) } answers { local }
        every { syncLink(any()) } answers { saved[firstArg()] }
        every { reconcileProfile(any(), any()) } answers {
            val id = firstArg<Int>()
            val replaced = saved[id]?.profileUuid?.let { it != secondArg<String>() } == true
            if (replaced) {
                saved.remove(id)
                local = UsenetSourceConfiguration()
            }
            replaced
        }
        every { saveSync(any(), any(), any()) } answers {
            val id = firstArg<Int>()
            val link = secondArg<UsenetSyncLink?>()
            if (link == null) saved.remove(id) else saved[id] = link
            thirdArg<UsenetSourceConfiguration?>()?.let { local = it }
        }
    }
    private val client = mockk<Postgrest> {
        every { serializer } returns KotlinXSerializer()
        coEvery { rpc(any(), any<JsonObject>()) } coAnswers {
            val params = secondArg<JsonObject>()
            check(params["p_profile_id"] == JsonPrimitive(1))
            val body = when (firstArg<String>()) {
                "sync_pull_usenet_settings" -> {
                    pulls++
                    beforePull()
                    """[{"profile_uuid":"$uuid","revision":$revision,"settings_json":$cloud}]"""
                }
                "sync_push_usenet_settings" -> {
                    pushes++
                    check(params["p_profile_uuid"] == JsonPrimitive("profile"))
                    check(params["p_origin_client_id"] == JsonPrimitive("tv-test"))
                    beforePush()
                    if (params["p_expected_revision"] != JsonPrimitive(revision)) "[]"
                    else {
                        cloud = params.getValue("p_settings").takeUnless { it == JsonNull } as JsonObject?
                        revision++
                        """[{"revision":$revision}]"""
                    }
                }
                else -> error("Unexpected sync request")
            }
            PostgrestResult(body, Headers.Empty, self as Postgrest)
        }
    }
    private val service = UsenetSyncService(
        mockk<AuthManager>(relaxed = true) { every { authState } returns account },
        mockk<ProfileManager> {
            every { activeProfileReady } returns MutableStateFlow(true)
            every { activeProfileId } returns activeId
            every { isProfileDeleted(any()) } returns false
        },
        settings, client, mockk { every { currentClientId() } returns "tv-test" },
        mockk(relaxed = true) { every { backendUrl } returns "https://api.test" }
    )

    private suspend fun awaitState(condition: (UsenetSyncState) -> Boolean) {
        withTimeout(5000) { service.state.first { it.available && !it.busy && condition(it) } }
    }

    @Test fun onlyOptedInProfilesSyncAndDisconnectKeepsTheCloudCopy() = runBlocking {
        awaitState { !it.enabled }
        assertEquals(0, pulls)
        service.enable()
        awaitState { it.enabled && it.hasCloudCopy }
        assertEquals(local.forSync(), cloud)
        local = local.copy(maxResults = 90)
        edits.emit(1)
        awaitState { saved[1]?.revision == 2L }
        assertEquals(local.forSync(), cloud)
        activeId.value = 2
        awaitState { !it.enabled }
        assertEquals(2, pushes)
        assertEquals(2, pulls)
        activeId.value = 1
        awaitState { it.enabled }
        service.disable()
        awaitState { !it.enabled }
        assertEquals(false, saved[1]?.connected)
        assertNull(saved[1]?.baseline)
        assertEquals(local.forSync(), cloud)
        assertEquals(2, pushes)
        service.deleteCloud()
        awaitState { !it.enabled && !it.hasCloudCopy }
        assertNull(cloud)
        assertNull(saved[1])
    }

    @Test fun cloudDeletionWhileChoosingBetweenTwoSetupsDoesNotReseed() = runBlocking {
        awaitState { !it.enabled }
        cloud = local.copy(maxResults = 70).forSync()
        revision = 3
        service.enable()
        awaitState { it.conflict }
        assertEquals(3L, saved[1]?.revision)
        cloud = null
        revision++
        service.keepLocal()
        awaitState { !it.enabled }
        assertEquals(0, pushes)
        assertNull(saved[1])
        assertEquals(50, local.maxResults)
    }

    @Test fun replacementProfileCannotInheritSyncedCredentialsFromTheSameSlot() = runBlocking {
        awaitState { !it.enabled }
        service.enable()
        awaitState { it.enabled && it.hasCloudCopy }
        uuid = "new-profile"
        revision = 0L
        cloud = null
        service.onForeground()
        awaitState { !it.enabled }
        assertEquals(UsenetSourceConfiguration(), local)
        assertEquals(1, pushes)
        assertNull(saved[1])
    }

    @Test fun staleUploadPullsAgainAndWaitsForAChoice() = runBlocking {
        awaitState { !it.enabled }
        beforePush = {
            cloud = local.copy(maxResults = 42).forSync()
            revision++
            beforePush = {}
        }
        service.enable()
        awaitState { it.conflict }
        assertEquals(50, local.maxResults)
        assertEquals(1, pushes)
        service.useCloud()
        awaitState { it.enabled && !it.conflict }
        assertEquals(42, local.maxResults)
        service.deleteCloud()
        awaitState { !it.enabled }
        assertEquals(42, local.maxResults)
        assertNull(cloud)
        assertEquals(2, pushes)
    }

    @Test fun editsMadeDuringAPullAreNeverReplaced() = runBlocking {
        awaitState { !it.enabled }
        local = UsenetSourceConfiguration()
        cloud = local.copy(maxResults = 70).forSync()
        revision = 3
        beforePull = { local = local.copy(maxResults = 45) }
        service.enable()
        awaitState { it.error }
        assertEquals(45, local.maxResults)
        assertEquals(0, pushes)
    }

    @Test fun signOutWhilePullingCannotApplyOrUploadCredentials() = runBlocking {
        awaitState { !it.enabled }
        val received = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        beforePull = { received.complete(Unit); release.await() }
        service.enable()
        withTimeout(5000) { received.await() }
        account.value = AuthState.SignedOut
        withTimeout(5000) { service.state.first { !it.available } }
        release.complete(Unit)
        account.value = AuthState.FullAccount("different", "other@example.org")
        awaitState { !it.enabled }
        assertEquals(0, pushes)
        assertTrue(cloud == null)
    }
}
