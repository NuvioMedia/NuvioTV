package com.nuvio.tv.core.sync

import android.os.SystemClock
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.nuvio.tv.TestPreferencesStore
import com.nuvio.tv.core.auth.AuthManager
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.data.local.AmbientModeDataStore
import com.nuvio.tv.data.local.PluginDataStore
import com.nuvio.tv.data.local.ProfileDataStoreFactory
import com.nuvio.tv.domain.model.AmbientModeSettings
import com.nuvio.tv.domain.model.AccountSession
import com.nuvio.tv.domain.model.AuthState
import com.nuvio.tv.domain.model.UserProfile
import com.squareup.moshi.Moshi
import io.github.jan.supabase.postgrest.Postgrest
import io.github.jan.supabase.postgrest.result.PostgrestResult
import io.github.jan.supabase.serializer.KotlinXSerializer
import io.ktor.http.Headers
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ProfileSettingsPluginSyncTest {
    private val dispatcher = StandardTestDispatcher()
    private val services = mutableListOf<ProfileSettingsSyncService>()

    @Before
    fun setUp() {
        mockkStatic(Dispatchers::class)
        every { Dispatchers.IO } returns dispatcher
    }

    @After
    fun tearDown() {
        services.forEach { service ->
            val scope = ProfileSettingsSyncService::class.java.getDeclaredField("scope")
                .apply { isAccessible = true }.get(service) as CoroutineScope
            scope.cancel()
        }
        unmockkStatic(Dispatchers::class)
    }

    @Test
    fun `grouping uploads and restores after app data is cleared`() = runTest(dispatcher) {
        val harness = harness()
        harness.plugins.setGroupStreamsByRepository(true)
        harness.service.pushCurrentProfileToRemote().getOrThrow()
        harness.pluginStore(1).edit { it.clear() }
        assertFalse(harness.plugins.groupStreamsByRepository.first())

        assertTrue(harness.service.pullCurrentProfileFromRemote().getOrThrow())

        assertTrue(harness.plugins.groupStreamsByRepository.first())
    }

    @Test
    fun `ambient mode settings upload and restore after app data is cleared`() = runTest(dispatcher) {
        val harness = harness()
        val profileManager = mockk<ProfileManager>()
        every { profileManager.activeProfileId } returns harness.activeProfileId
        val ambient = AmbientModeDataStore(harness.factory, profileManager)
        ambient.setTimeoutMinutes(1)
        ambient.setEnabled(false)
        harness.service.pushCurrentProfileToRemote().getOrThrow()
        harness.factory.get(1, AmbientModeDataStore.FEATURE).edit { it.clear() }
        assertEquals(AmbientModeSettings.DEFAULT_TIMEOUT_MINUTES, ambient.settings.first().timeoutMinutes)

        assertTrue(harness.service.pullCurrentProfileFromRemote().getOrThrow())

        val restored = ambient.settings.first()
        assertEquals(1, restored.timeoutMinutes)
        assertFalse(restored.enabled)
    }

    @Test
    fun `explicitly disabled grouping restores over an enabled local setting`() = runTest(dispatcher) {
        val harness = harness()
        harness.plugins.setGroupStreamsByRepository(false)
        harness.service.pushCurrentProfileToRemote().getOrThrow()
        harness.plugins.setGroupStreamsByRepository(true)

        harness.service.pullCurrentProfileFromRemote().getOrThrow()

        assertFalse(harness.plugins.groupStreamsByRepository.first())
    }

    @Test
    fun `plugin repository and scraper state is excluded from uploads and preserved on restore`() = runTest(dispatcher) {
        val harness = harness()
        val localState = mapOf(
            "repositories" to "local repositories",
            "scrapers" to "local scrapers",
            "scraper_settings" to "local scraper settings",
            "future_plugin_setting" to "local future value"
        )
        harness.pluginStore(1).edit { prefs ->
            localState.forEach { (key, value) -> prefs[stringPreferencesKey(key)] = value }
            prefs[booleanPreferencesKey("plugins_enabled")] = false
        }
        harness.plugins.setGroupStreamsByRepository(true)
        harness.service.pushCurrentProfileToRemote().getOrThrow()
        val uploaded = harness.remote.getValue(1).getValue("features").jsonObject
            .getValue(PluginDataStore.FEATURE).jsonObject
        assertEquals(setOf(PluginDataStore.GROUP_STREAMS_BY_REPOSITORY), uploaded.keys)
        harness.remote[1] = settings(buildJsonObject {
            put(PluginDataStore.GROUP_STREAMS_BY_REPOSITORY, encodedBoolean(false))
            put("repositories", encodedString("remote repositories"))
            put("scrapers", encodedString("remote scrapers"))
            put("scraper_settings", encodedString("remote scraper settings"))
            put("future_plugin_setting", encodedString("remote future value"))
            put("plugins_enabled", encodedBoolean(true))
        })

        harness.service.pullCurrentProfileFromRemote().getOrThrow()

        assertFalse(harness.plugins.groupStreamsByRepository.first())
        assertFalse(harness.plugins.pluginsEnabled.first())
        localState.forEach { (key, value) ->
            assertEquals(value, harness.pluginStore(1).value[stringPreferencesKey(key)])
        }
    }

    @Test
    fun `older cloud settings without grouping preserve the local choice`() = runTest(dispatcher) {
        val harness = harness()
        harness.plugins.setGroupStreamsByRepository(true)

        listOf(settings(null), settings(JsonObject(emptyMap()))).forEach { oldSettings ->
            harness.remote[1] = oldSettings
            harness.service.pullCurrentProfileFromRemote().getOrThrow()
            assertTrue(harness.plugins.groupStreamsByRepository.first())
        }
    }

    @Test
    fun `malformed remote grouping does not replace a valid boolean`() = runTest(dispatcher) {
        val harness = harness()
        harness.plugins.setGroupStreamsByRepository(true)
        val invalidValues = listOf(
            encodedString("false"),
            buildJsonObject {
                put("type", "boolean")
                put("value", "invalid")
            },
            buildJsonObject {
                put("type", "boolean")
                put("value", JsonArray(emptyList()))
            }
        )

        invalidValues.forEach { invalid ->
            harness.remote[1] = settings(buildJsonObject {
                put(PluginDataStore.GROUP_STREAMS_BY_REPOSITORY, invalid)
            })
            harness.service.pullCurrentProfileFromRemote().getOrThrow()
            assertTrue(harness.plugins.groupStreamsByRepository.first())
        }
    }

    @Test
    fun `changing grouping automatically syncs and local plugin changes do not`() = runTest(dispatcher) {
        val harness = harness(authenticated = true)
        runCurrent()

        harness.pluginStore(1).edit { prefs ->
            prefs[stringPreferencesKey("repositories")] = "local repositories"
        }
        advanceTimeBy(2_000)
        runCurrent()
        assertTrue(harness.pushes.isEmpty())

        harness.plugins.setGroupStreamsByRepository(true)
        runCurrent()
        advanceTimeBy(2_000)
        runCurrent()

        assertEquals(listOf(1), harness.pushes)
        val remoteGrouping = harness.remote.getValue(1).getValue("features").jsonObject
            .getValue(PluginDataStore.FEATURE).jsonObject
            .getValue(PluginDataStore.GROUP_STREAMS_BY_REPOSITORY).jsonObject
        assertEquals("true", remoteGrouping.getValue("value").jsonPrimitive.content)
    }

    @Test
    fun `restoring grouping does not echo a push back to the cloud`() = runTest(dispatcher) {
        val harness = harness(authenticated = true)
        runCurrent()
        harness.remote[1] = settings(grouping(true))

        harness.service.pullCurrentProfileFromRemote().getOrThrow()
        runCurrent()
        advanceTimeBy(2_000)
        runCurrent()

        assertTrue(harness.plugins.groupStreamsByRepository.first())
        assertTrue(harness.pushes.isEmpty())
    }

    @Test
    fun `independent profiles restore their own grouping without altering the primary profile`() = runTest(dispatcher) {
        val harness = harness(profileId = 2)
        harness.remote[1] = settings(grouping(true))
        harness.remote[2] = settings(grouping(true))

        harness.service.pullCurrentProfileFromRemote().getOrThrow()

        assertTrue(harness.plugins.groupStreamsByRepository.first())
        assertEquals(listOf(2), harness.pulls)
        assertTrue(harness.pluginStore(1).value.asMap().isEmpty())
        harness.plugins.setGroupStreamsByRepository(false)
        harness.service.pushCurrentProfileToRemote().getOrThrow()
        assertEquals(listOf(2), harness.pushes)
        assertEquals(settings(grouping(true)), harness.remote[1])
    }

    @Test
    fun `shared profiles restore primary grouping even without their own cloud settings`() = runTest(dispatcher) {
        val harness = harness(profileId = 3)
        harness.remote[1] = settings(grouping(true))

        assertTrue(harness.service.pullCurrentProfileFromRemote().getOrThrow())

        assertTrue(harness.plugins.groupStreamsByRepository.first())
        assertEquals(listOf(1, 3), harness.pulls)
        assertTrue(harness.pluginStore(3).value.asMap().isEmpty())
        harness.plugins.setGroupStreamsByRepository(false)
        assertTrue(harness.plugins.groupStreamsByRepository.first())
    }

    @Test
    fun `shared profile settings never overwrite the primary grouping or other primary settings`() = runTest(dispatcher) {
        val harness = harness(profileId = 3, authenticated = true)
        harness.remote[1] = settings(grouping(true), theme = "cloud primary theme")
        harness.remote[3] = settings(grouping(false))
        val primaryTheme = harness.store(1, "theme_settings")
        primaryTheme.edit { it[stringPreferencesKey("theme")] = "primary theme" }
        runCurrent()

        harness.service.pullCurrentProfileFromRemote().getOrThrow()
        runCurrent()
        advanceTimeBy(2_000)
        runCurrent()

        assertTrue(harness.plugins.groupStreamsByRepository.first())
        assertEquals(false, harness.pluginStore(3).value[booleanPreferencesKey(PluginDataStore.GROUP_STREAMS_BY_REPOSITORY)])
        assertEquals("primary theme", primaryTheme.value[stringPreferencesKey("theme")])
        assertTrue(harness.pushes.isEmpty())
    }

    @Test
    fun `switching profiles does not push the newly active profile's local settings`() = runTest(dispatcher) {
        val harness = harness(authenticated = true)
        harness.store(2, "theme_settings").edit { it[stringPreferencesKey("theme")] = "stale local theme" }
        harness.remote[2] = settings(null, theme = "cloud theme")
        runCurrent()

        harness.activeProfileId.value = 2
        runCurrent()
        advanceTimeBy(2_000)
        runCurrent()

        assertTrue(harness.pushes.isEmpty())
        assertEquals(settings(null, theme = "cloud theme"), harness.remote[2])
    }

    @Test
    fun `a change made right before switching profiles is pushed for its own profile`() = runTest(dispatcher) {
        val harness = harness(authenticated = true)
        harness.store(2, "theme_settings").edit { it[stringPreferencesKey("theme")] = "secondary theme" }
        runCurrent()

        harness.store(1, "theme_settings").edit { it[stringPreferencesKey("theme")] = "new primary theme" }
        runCurrent()
        advanceTimeBy(500)
        harness.activeProfileId.value = 2
        runCurrent()
        advanceTimeBy(2_000)
        runCurrent()

        assertEquals(listOf(1), harness.pushes)
        val remoteTheme = harness.remote.getValue(1).getValue("features").jsonObject
            .getValue("theme_settings").jsonObject
            .getValue("theme").jsonObject
        assertEquals("new primary theme", remoteTheme.getValue("value").jsonPrimitive.content)
        assertTrue(harness.remote[2] == null)
    }

    @Test
    fun `intermediate signatures of a slow settings import never echo to the server`() = runTest(dispatcher) {
        val harness = harness(authenticated = true)
        val plugin = harness.pluginStore(1)
        every { harness.factory.get(1, PluginDataStore.FEATURE) } returns object : DataStore<Preferences> by plugin {
            override val data = plugin.data.onEach { prefs ->
                if (prefs.asMap().isNotEmpty()) delay(100)
            }
            override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
                delay(2_000)
                return plugin.updateData(transform)
            }
        }
        runCurrent()
        harness.remote[1] = settings(grouping(true), theme = "restored")
        assertTrue(harness.service.pullStartupSettings(AccountSession("user", 0), 1).getOrThrow())
        advanceTimeBy(3_000)
        assertTrue(harness.pushes.isEmpty())
    }

    @Test
    fun `restoring another profile does not cancel an edit still waiting to upload`() = runTest(dispatcher) {
        val harness = harness(authenticated = true)
        val theme = stringPreferencesKey("theme")
        harness.remote[1] = settings(null, theme = "old")
        harness.remote[2] = settings(null, theme = "secondary")
        runCurrent()
        harness.store(1, "theme_settings").edit { it[theme] = "new" }
        advanceTimeBy(500)
        harness.activeProfileId.value = 2
        runCurrent()
        harness.service.pullStartupSettings(AccountSession("user", 0), 2).getOrThrow()
        advanceTimeBy(2_000)
        assertEquals(listOf(1), harness.pushes)
        harness.activeProfileId.value = 1
        runCurrent()
        harness.service.pullStartupSettings(AccountSession("user", 0), 1).getOrThrow()
        assertEquals("new", harness.store(1, "theme_settings").value[theme])
    }

    @Test
    fun `changes on two profiles inside one debounce interval both upload`() = runTest(dispatcher) {
        val harness = harness(authenticated = true)
        val theme = stringPreferencesKey("theme")
        runCurrent()
        harness.store(1, "theme_settings").edit { it[theme] = "one" }
        advanceTimeBy(500)
        harness.activeProfileId.value = 2
        runCurrent()
        harness.store(2, "theme_settings").edit { it[theme] = "two" }
        advanceTimeBy(2_000)
        assertEquals(listOf(1, 2), harness.pushes)
    }

    @Test
    fun `a pending edit and sign out cleanup never upload under the next account`() = runTest(dispatcher) {
        val harness = harness(authenticated = true)
        val theme = harness.store(1, "theme_settings")
        runCurrent()
        theme.edit { it[stringPreferencesKey("theme")] = "one" }
        runCurrent()
        harness.auth.value = AuthState.SignedOut
        theme.edit { it.clear() }
        advanceTimeBy(500)
        harness.auth.value = AuthState.FullAccount("other", "other@example.org")
        advanceTimeBy(2_000)
        assertTrue(harness.pushes.isEmpty())
    }

    @Test
    fun `primary QR setup restores the saved mode once without uploading defaults`() = checkSetupRestore(1)

    @Test
    fun `secondary setup restores the saved mode once without uploading defaults`() = checkSetupRestore(2)

    private fun checkSetupRestore(profileId: Int) = runTest(dispatcher) {
        val harness = harness(profileId = profileId, authenticated = true)
        val saved = buildJsonObject {
            put("features", buildJsonObject {
                put("experience_settings", buildJsonObject { put("mode", encodedString("ADVANCED")) })
                put("layout_settings", buildJsonObject { put("has_chosen_layout", encodedBoolean(true)) })
            })
        }
        harness.remote[profileId] = saved
        runCurrent()
        mockkStatic(SystemClock::class)
        try {
            every { SystemClock.elapsedRealtime() } returns 10_000L
            assertTrue(harness.service.pullStartupSettings(AccountSession("user", 0), profileId).getOrThrow())
            assertFalse(harness.service.pullStartupSettings(AccountSession("user", 0), profileId).getOrThrow())
        } finally {
            unmockkStatic(SystemClock::class)
        }
        advanceTimeBy(2_000)
        runCurrent()
        assertEquals(listOf(profileId), harness.pulls)
        assertEquals("ADVANCED", harness.store(profileId, "experience_settings").data.first()[stringPreferencesKey("mode")])
        assertEquals(true, harness.store(profileId, "layout_settings").data.first()[booleanPreferencesKey("has_chosen_layout")])
        assertTrue(harness.pushes.isEmpty())
        assertEquals(saved, harness.remote[profileId])
    }

    @Test
    fun `an RPC timeout fails the pull without cancelling the startup preferences collector`() = runTest(dispatcher) {
        val harness = harness(profileId = 2, authenticated = true) {
            withTimeout(250L) { awaitCancellation() }
        }
        val result = harness.service.pullStartupSettings(AccountSession("user", 0), 2)
        assertTrue(result.isFailure)
        assertEquals(250L, testScheduler.currentTime)
    }

    @Test
    fun `the caller can still time out a stalled settings pull and release the sync lock`() = runTest(dispatcher) {
        var stalled = true
        val harness = harness(profileId = 2, authenticated = true) {
            if (stalled) awaitCancellation()
        }
        val result = withTimeoutOrNull(5_000L) { harness.service.pullStartupSettings(AccountSession("user", 0), 2) }
        assertEquals(null, result)
        stalled = false
        harness.remote[2] = settings(grouping(true))
        assertTrue(harness.service.pullStartupSettings(AccountSession("user", 0), 2).getOrThrow())
        assertEquals(listOf(2, 2), harness.pulls)
    }

    @Test
    fun `refresh during an edit finishes the local write without holding DataStore for auth`() = runTest(dispatcher) {
        val harness = harness(profileId = 2)
        val theme = harness.store(2, "theme_settings")
        every { harness.factory.get(2, "theme_settings") } returns object : DataStore<Preferences> by theme {
            override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
                harness.auth.value = AuthState.Loading
                return try {
                    theme.updateData(transform)
                } finally {
                    harness.auth.value = AuthState.FullAccount("user", "test@example.org")
                }
            }
        }
        harness.remote[2] = settings(grouping(true), theme = "new theme")
        val started = testScheduler.currentTime
        assertTrue(harness.service.pullStartupSettings(AccountSession("user", 0), 2).getOrThrow())
        assertEquals(started, testScheduler.currentTime)
        assertTrue(theme.value.asMap().isNotEmpty())
    }

    @Test
    fun `sign out during a settings import stops further writes from that account`() = runTest(dispatcher) {
        lateinit var session: MutableStateFlow<AuthState>
        val harness = harness(profileId = 2, authenticated = true) { session = it }
        val theme = harness.store(2, "theme_settings")
        every { harness.factory.get(2, "theme_settings") } returns object : DataStore<Preferences> by theme {
            override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
                val result = theme.updateData(transform)
                session.value = AuthState.SignedOut
                return result
            }
        }
        harness.remote[2] = settings(grouping(true), theme = "old account")
        harness.service.pullStartupSettings(AccountSession("user", 0), 2)
        assertEquals(AuthState.SignedOut, session.value)
        assertTrue(harness.pluginStore(2).value.asMap().isEmpty())
    }

    @Test
    fun `signing out while an edit waits for its turn prevents that edit from restoring cleared data`() = runTest(dispatcher) {
        lateinit var session: MutableStateFlow<AuthState>
        val harness = harness(profileId = 2, authenticated = true) { session = it }
        val theme = harness.store(2, "theme_settings")
        every { harness.factory.get(2, "theme_settings") } returns object : DataStore<Preferences> by theme {
            override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
                session.value = AuthState.SignedOut
                return theme.updateData(transform)
            }
        }
        harness.remote[2] = settings(grouping(true), theme = "old account")
        assertTrue(harness.service.pullStartupSettings(AccountSession("user", 0), 2).isFailure)
        assertTrue(theme.value.asMap().isEmpty())
        assertTrue(harness.pluginStore(2).value.asMap().isEmpty())
    }

    @Test
    fun `a late response for shared plugins cannot write the previous account's settings`() = runTest(dispatcher) {
        val harness = harness(profileId = 3, authenticated = true) { auth ->
            auth.value = AuthState.FullAccount("next", "next@example.org")
        }
        harness.remote[1] = settings(grouping(true))
        harness.service.pullStartupSettings(AccountSession("user", 0), 3)
        assertTrue(harness.pluginStore(1).value.asMap().isEmpty())
        assertEquals(listOf(1), harness.pulls)
    }

    @Test
    fun `stale startup requests cannot restore a different account or profile`() = runTest(dispatcher) {
        val harness = harness(profileId = 2, authenticated = true)
        assertTrue(harness.service.pullStartupSettings(AccountSession("previous", 0), 2).isFailure)
        assertTrue(harness.service.pullStartupSettings(AccountSession("user", 0), 1).isFailure)
        assertTrue(harness.service.pullStartupSettings(AccountSession("user", 1), 2).isFailure)
        assertTrue(harness.pulls.isEmpty())
    }

    @Test
    fun `refresh during startup waits for the original session and never caches a skipped pull`() = runTest(dispatcher) {
        val harness = harness(profileId = 2)
        val session = AccountSession("user", 0)
        harness.remote[2] = settings(grouping(true))
        harness.auth.value = AuthState.Loading
        val result = async { harness.service.pullStartupSettings(session, 2) }
        runCurrent()
        assertFalse(result.isCompleted)
        assertTrue(harness.pulls.isEmpty())
        harness.auth.value = AuthState.FullAccount("user", "test@example.org")
        assertTrue(result.await().getOrThrow())
        assertEquals(listOf(2), harness.pulls)
    }

    @Test
    fun `a stuck refresh fails startup and releases the settings mutex`() = runTest(dispatcher) {
        val harness = harness()
        harness.auth.value = AuthState.Loading
        assertTrue(harness.service.pullStartupSettings(AccountSession("user", 0), 1).isFailure)
        harness.auth.value = AuthState.FullAccount("user", "test@example.org")
        harness.service.pullStartupSettings(AccountSession("user", 0), 1).getOrThrow()
        assertEquals(listOf(1), harness.pulls)
    }

    @Test
    fun `foreground settings cannot cross a sign out and login to the same user`() = runTest(dispatcher) {
        val harness = harness(profileId = 2) {
            it.value = AuthState.FullAccount("user", "test@example.org", 1)
        }
        harness.remote[2] = settings(grouping(true))
        assertTrue(harness.service.pullCurrentProfileFromRemote().isFailure)
        assertTrue(harness.pluginStore(2).value.asMap().isEmpty())
    }

    @Test
    fun `a foreground pull discards settings after a profile switch or deletion`() = runTest(dispatcher) {
        val active = MutableStateFlow(2)
        var deleted = false
        val harness = harness(profileId = 2, activeProfileId = active, isDeleted = { deleted }) {
            active.value = 1
        }
        harness.remote[2] = settings(grouping(true))
        assertTrue(harness.service.pullCurrentProfileFromRemote().isFailure)
        active.value = 2
        deleted = true
        assertTrue(harness.service.pullCurrentProfileFromRemote().isFailure)
        assertEquals(listOf(2), harness.pulls)
        assertTrue(harness.pluginStore(2).value.asMap().isEmpty())
    }

    @Test
    fun `profile copy during refresh waits for the same account and does not echo the import`() = runTest(dispatcher) {
        val harness = harness(profileId = 2)
        harness.remote[1] = settings(grouping(true))
        runCurrent()
        harness.auth.value = AuthState.Loading
        val copy = async { harness.service.copyProfileSetup(1, 2) }
        runCurrent()
        assertFalse(copy.isCompleted)
        harness.auth.value = AuthState.FullAccount("user", "test@example.org")
        copy.await().getOrThrow()
        advanceTimeBy(2_000)
        runCurrent()
        assertEquals(listOf(1, 2), harness.pulls)
        assertTrue(harness.plugins.groupStreamsByRepository.first())
        assertTrue(harness.pushes.isEmpty())
    }

    @Test
    fun `a queued push resumes after the same session refreshes`() = runTest(dispatcher) {
        val harness = harness()
        runCurrent()
        harness.auth.value = AuthState.Loading
        val push = async { harness.service.pushCurrentProfileToRemote() }
        runCurrent()
        assertFalse(push.isCompleted)
        harness.auth.value = AuthState.FullAccount("user", "test@example.org")
        push.await().getOrThrow()
        assertEquals(listOf(1), harness.pushes)
    }

    private fun harness(
        profileId: Int = 1,
        authenticated: Boolean = true,
        activeProfileId: MutableStateFlow<Int> = MutableStateFlow(profileId),
        isDeleted: () -> Boolean = { false },
        onPull: suspend (MutableStateFlow<AuthState>) -> Unit = {}
    ): Harness {
        val stores = mutableMapOf<Pair<Int, String>, TestPreferencesStore>()
        val factory = mockk<ProfileDataStoreFactory>()
        every { factory.get(any(), any()) } answers {
            stores.getOrPut(firstArg<Int>() to secondArg<String>()) { TestPreferencesStore() }
        }
        every { factory.corruptedFileNames } returns mutableSetOf()
        val profiles = MutableStateFlow(listOf(
            UserProfile(1, "Primary", "#000000"),
            UserProfile(2, "Independent", "#000000"),
            UserProfile(3, "Shared", "#000000", usesPrimaryPlugins = true)
        ))
        val profileManager = mockk<ProfileManager>()
        every { profileManager.activeProfileId } returns activeProfileId
        every { profileManager.isProfileDeleted(any()) } answers { isDeleted() }
        every { profileManager.profiles } returns profiles
        every { profileManager.activeProfile } answers { profiles.value.first { it.id == activeProfileId.value } }
        val authManager = mockk<AuthManager>(relaxed = true)
        val auth = MutableStateFlow<AuthState>(
            if (authenticated) AuthState.FullAccount("user", "test@example.org") else AuthState.SignedOut
        )
        every { authManager.isAuthenticated } answers { auth.value is AuthState.FullAccount }
        every { authManager.authState } returns auth
        every { authManager.localSession } answers {
            if (auth.value is AuthState.Loading) AccountSession("user", 0) else auth.value.session
        }
        val identity = mockk<SyncClientIdentity>()
        every { identity.currentClientId() } returns "nuvio-tv-plugin-sync-test"
        val remote = mutableMapOf<Int, JsonObject>()
        val pulls = mutableListOf<Int>()
        val pushes = mutableListOf<Int>()
        val postgrest = mockk<Postgrest>()
        every { postgrest.serializer } returns KotlinXSerializer()
        coEvery { postgrest.rpc(any(), any<JsonObject>()) } coAnswers {
            val params = secondArg<JsonObject>()
            if (firstArg<String>() == "sync_copy_profile_setup") {
                val source = params.getValue("p_source_profile_id").jsonPrimitive.int
                val target = params.getValue("p_target_profile_id").jsonPrimitive.int
                remote[target] = remote.getValue(source)
                val result = """[{"source_profile_id":$source,"target_profile_id":$target,"tv_status":"copied","provider_credentials_status":"unchanged"}]"""
                return@coAnswers PostgrestResult(result, Headers.Empty, postgrest)
            }
            val requestedProfile = params.getValue("p_profile_id").jsonPrimitive.int
            val response = when (firstArg<String>()) {
                "sync_push_profile_settings_blob" -> {
                    pushes += requestedProfile
                    remote[requestedProfile] = params.getValue("p_settings_json").jsonObject
                    ""
                }
                "sync_pull_profile_settings_blob" -> {
                    pulls += requestedProfile
                    onPull(auth)
                    val blob = remote[requestedProfile]
                    JsonArray(if (blob == null) emptyList() else listOf(buildJsonObject {
                        put("profile_id", requestedProfile)
                        put("settings_json", blob)
                    })).toString()
                }
                else -> error("Unexpected RPC")
            }
            PostgrestResult(response, Headers.Empty, postgrest)
        }
        val service = ProfileSettingsSyncService(
            authManager, postgrest, profileManager, factory, identity,
            mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true)
        )
        services += service
        val plugins = PluginDataStore(mockk(relaxed = true), Moshi.Builder().build(), factory, profileManager)
        return Harness(service, plugins, factory, activeProfileId, remote, pulls, pushes, auth)
    }

    private fun grouping(enabled: Boolean) = buildJsonObject {
        put(PluginDataStore.GROUP_STREAMS_BY_REPOSITORY, encodedBoolean(enabled))
    }

    private fun encodedBoolean(value: Boolean) = buildJsonObject {
        put("type", "boolean")
        put("value", value)
    }

    private fun encodedString(value: String) = buildJsonObject {
        put("type", "string")
        put("value", value)
    }

    private fun settings(pluginSettings: JsonObject?, theme: String? = null) = buildJsonObject {
        put("version", 1)
        put("features", buildJsonObject {
            if (pluginSettings != null) put(PluginDataStore.FEATURE, pluginSettings)
            if (theme != null) put("theme_settings", buildJsonObject {
                put("theme", encodedString(theme))
            })
        })
    }

    private data class Harness(
        val service: ProfileSettingsSyncService,
        val plugins: PluginDataStore,
        val factory: ProfileDataStoreFactory,
        val activeProfileId: MutableStateFlow<Int>,
        val remote: MutableMap<Int, JsonObject>,
        val pulls: MutableList<Int>,
        val pushes: MutableList<Int>,
        val auth: MutableStateFlow<AuthState>
    ) {
        fun store(profileId: Int, feature: String) = factory.get(profileId, feature) as TestPreferencesStore
        fun pluginStore(profileId: Int) = store(profileId, PluginDataStore.FEATURE)
    }
}
