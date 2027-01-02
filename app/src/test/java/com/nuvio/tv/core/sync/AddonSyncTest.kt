package com.nuvio.tv.core.sync

import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.nuvio.tv.core.auth.AuthManager
import com.nuvio.tv.data.local.AddonPreferences
import com.nuvio.tv.data.repository.AddonRepositoryImpl
import com.nuvio.tv.domain.model.UserProfile
import com.nuvio.tv.inMemoryStoreFactory
import com.nuvio.tv.profileManagerMock
import io.github.jan.supabase.createSupabaseClient
import io.github.jan.supabase.postgrest.Postgrest
import io.github.jan.supabase.postgrest.postgrest
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.QueueDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AddonSyncTest {
    private val dispatcher = StandardTestDispatcher()
    private val factory = inMemoryStoreFactory()
    private val activeId = MutableStateFlow(1)
    private val manager = profileManagerMock(activeId)
    private val auth = mockk<AuthManager>(relaxed = true)
    private val server = MockWebServer().apply {
        dispatcher = QueueDispatcher().apply { setFailFast(true) }
    }
    private val client = createSupabaseClient(server.url("/").toString().trimEnd('/'), "test") {
        install(Postgrest)
    }
    private val preferences by lazy { AddonPreferences(factory, manager) }
    private val service by lazy {
        AddonSyncService(client.postgrest, auth, preferences, manager, mockk(relaxed = true))
    }
    private val repository by lazy {
        AddonRepositoryImpl(
            api = mockk(),
            preferences = preferences,
            addonSyncService = service,
            authManager = auth,
            context = mockk(),
            dispatcher = dispatcher,
            clock = { 0L },
            loadDiskManifests = { emptyMap() }
        )
    }
    private val url = "https://catalog.example"
    private val profile = """{"1":{"name":"Primary","color":"#000000"}}"""
    private val catalog = """[{"user_id":"owner","url":"$url/manifest.json","name":"Catalog","enabled":false}]"""

    @Before
    fun setUp() {
        val profiles = MutableStateFlow(listOf(
            UserProfile(1, "Primary", "#000000"),
            UserProfile(2, "Independent", "#000000"),
            UserProfile(3, "Shared", "#000000", usesPrimaryAddons = true)
        ))
        every { manager.profiles } returns profiles
        every { manager.activeProfile } answers { profiles.value.first { it.id == activeId.value } }
        every { auth.currentUserId } returns "account"
        coEvery { auth.getEffectiveUserId(false) } returns "owner"
    }

    @After
    fun tearDown() {
        runBlocking { client.close() }
        server.shutdown()
    }

    private fun respond(body: String) {
        server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody(body))
    }

    @Test
    fun `fresh profiles start empty and a first install adds only the selected URL`() = runTest(dispatcher) {
        preferences.ensureMigrated()
        assertTrue(preferences.installedAddonUrls.first().isEmpty())
        respond("[]")
        assertEquals(0, repository.pullFromRemote())
        assertEquals(1, server.requestCount)
        val query = server.takeRequest().requestUrl!!
        assertEquals("eq.owner", query.queryParameter("user_id"))
        assertEquals("eq.1", query.queryParameter("profile_id"))
        preferences.addAddon(url)
        assertEquals(listOf(url), preferences.installedAddonUrls.first())
        activeId.value = 2
        assertTrue(preferences.installedAddonUrls.first().isEmpty())
    }

    @Test
    fun `legacy installs survive migration and malformed storage never installs defaults`() = runTest(dispatcher) {
        val store = factory.get(1, "addon_preferences")
        store.edit { it[stringSetPreferencesKey("installed_addon_urls")] = setOf(url) }
        preferences.ensureMigrated()
        assertEquals(listOf(url), preferences.installedAddonUrls.first())
        store.edit { it[stringPreferencesKey("installed_addon_urls_ordered")] = "invalid" }
        assertTrue(preferences.installedAddonUrls.first().isEmpty())
    }

    @Test
    fun `server defaults are replaced by a verified empty list including names and enabled states`() = runTest(dispatcher) {
        respond(catalog)
        assertEquals(1, repository.pullFromRemote())
        assertEquals(listOf(url), preferences.installedAddonUrls.first())
        assertEquals(mapOf(url to "Catalog"), preferences.userSetNames.first())
        assertEquals(mapOf(url to false), preferences.addonEnabledStates.first())
        respond("[]")
        respond("""{"profiles":$profile,"addons":{}}""")
        assertEquals(0, repository.pullFromRemote())
        assertTrue(preferences.installedAddonUrls.first().isEmpty())
        assertTrue(preferences.userSetNames.first().isEmpty())
        assertTrue(preferences.addonEnabledStates.first().isEmpty())
    }

    @Test
    fun `inherited profiles sync the primary list without changing independent profiles`() = runTest(dispatcher) {
        activeId.value = 2
        preferences.addAddon(url)
        activeId.value = 3
        respond(catalog)
        repository.pullFromRemote()
        activeId.value = 1
        assertEquals(listOf(url), preferences.installedAddonUrls.first())
        activeId.value = 3
        respond("[]")
        respond("""{"profiles":$profile,"addons":{"1":0,"2":1}}""")
        repository.pullFromRemote()
        activeId.value = 1
        assertTrue(preferences.installedAddonUrls.first().isEmpty())
        activeId.value = 2
        assertEquals(listOf(url), preferences.installedAddonUrls.first())
    }

    @Test
    fun `a stale empty result cannot overwrite an edit or a different profile`() = runTest(dispatcher) {
        val empty = preferences.readForSync(1)
        preferences.addAddon(url)
        val original = preferences.readForSync(1)
        preferences.setAddonEnabled(url, false)
        assertTrue(runCatching { preferences.replaceFromRemote(1, original, empty) }.isFailure)
        val edited = preferences.readForSync(1)
        activeId.value = 2
        assertTrue(runCatching { preferences.replaceFromRemote(1, edited, empty) }.isFailure)
        assertEquals(listOf(url), preferences.readForSync(1).urls)
        assertEquals(mapOf(url to false), preferences.readForSync(1).enabledStates)
    }

    @Test
    fun `unconfirmed or incomplete results preserve saved add-ons and metadata`() = runTest(dispatcher) {
        respond(catalog)
        repository.pullFromRemote()
        val invalidOverviews = listOf(
            """{"profiles":{},"addons":{}}""",
            """{"profiles":$profile}""",
            """{"profiles":$profile,"addons":{"1":1}}"""
        )
        for (body in invalidOverviews) {
            respond("[]")
            respond(body)
            assertTrue(runCatching { repository.pullFromRemote() }.isFailure)
        }
        respond("[]")
        server.enqueue(MockResponse().setResponseCode(503))
        assertTrue(runCatching { repository.pullFromRemote() }.isFailure)
        server.enqueue(MockResponse().setHeader("Content-Range", "0-0/2").setBody(catalog))
        assertTrue(runCatching { repository.pullFromRemote() }.isFailure)
        respond(catalog.replace(url, ""))
        assertTrue(runCatching { repository.pullFromRemote() }.isFailure)
        assertEquals(listOf(url), preferences.installedAddonUrls.first())
        assertEquals(mapOf(url to "Catalog"), preferences.userSetNames.first())
        assertEquals(mapOf(url to false), preferences.addonEnabledStates.first())
    }

    @Test
    fun `bulk account setup skips empty uploads and removing the last add-on still syncs`() = runTest(dispatcher) {
        service.pushToRemote(1, allowEmpty = false).getOrThrow()
        assertEquals(0, server.requestCount)
        preferences.addAddon(url)
        respond("{}")
        respond("[]")
        repository.removeAddon(url)
        activeId.value = 2
        repository.pullFromRemote()
        assertEquals(2, server.requestCount)
        val request = server.takeRequest()
        assertTrue(request.path!!.endsWith("/rpc/sync_push_addons"))
        val params = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
        assertTrue(params.getValue("p_addons").jsonArray.isEmpty())
        assertEquals(1, params.getValue("p_profile_id").jsonPrimitive.int)
        assertEquals("eq.2", server.takeRequest().requestUrl!!.queryParameter("profile_id"))
    }
}
