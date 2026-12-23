package com.nuvio.tv.core.sync

import com.nuvio.tv.TestPreferencesStore
import com.nuvio.tv.core.auth.AuthManager
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.data.local.AddonPreferences
import com.nuvio.tv.data.local.CollectionsDataStore
import com.nuvio.tv.data.local.LayoutPreferenceDataStore
import com.nuvio.tv.data.local.ProfileDataStoreFactory
import com.nuvio.tv.data.repository.AddonRepositoryImpl
import com.nuvio.tv.domain.model.AuthState
import com.nuvio.tv.domain.model.Collection
import com.nuvio.tv.domain.model.UserProfile
import io.github.jan.supabase.postgrest.Postgrest
import io.github.jan.supabase.postgrest.result.PostgrestResult
import io.github.jan.supabase.serializer.KotlinXSerializer
import io.ktor.http.Headers
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap

class ProfileSyncIsolationTest {
    private val account = AuthState.FullAccount("user", "user@example.org")
    private val session = MutableStateFlow<AuthState>(account)
    private val active = MutableStateFlow(1)
    private val entries = MutableStateFlow(listOf(
        UserProfile(1, "Primary", "#000000"),
        UserProfile(2, "Secondary", "#000000"),
        UserProfile(3, "Shared", "#000000", usesPrimaryAddons = true)
    ))
    private val manager = mockk<ProfileManager> {
        every { activeProfileId } returns active
        every { profiles } returns entries
        every { activeProfile } answers { entries.value.first { it.id == active.value } }
        every { isProfileDeleted(any()) } returns false
    }
    private val stores = ConcurrentHashMap<Pair<Int, String>, TestPreferencesStore>()
    private val factory = mockk<ProfileDataStoreFactory> {
        every { get(any(), any()) } answers {
            stores.computeIfAbsent(firstArg<Int>() to secondArg<String>()) { TestPreferencesStore() }
        }
    }

    @Test
    fun `a collection response arriving after a switch cannot replace primary collections`() = runTest {
        val prefs = CollectionsDataStore(mockk(relaxed = true), factory, manager)
        prefs.setCollections(listOf(Collection("local", "Primary")))
        val remote = prefs.exportToJson(listOf(Collection("remote", "Secondary")))
        val auth = mockk<AuthManager> { every { authState } returns session }
        val client = mockk<Postgrest> { every { serializer } returns KotlinXSerializer() }
        var switch = true
        coEvery { client.rpc("sync_pull_collections", any<JsonObject>()) } answers {
            assertEquals("2", secondArg<JsonObject>()["p_profile_id"].toString())
            if (switch) active.value = 1
            PostgrestResult("""[{"profile_id":2,"collections_json":$remote}]""", Headers.Empty, client)
        }
        val sync = CollectionSyncService(client, auth, prefs, manager, mockk())
        active.value = 2
        assertFalse(sync.pullFromRemote(2).getOrThrow())
        assertEquals("Primary", prefs.getCurrentCollections().single().title)
        switch = false
        active.value = 2
        assertTrue(sync.pullFromRemote(2).getOrThrow())
        assertEquals("Secondary", prefs.getCurrentCollections().single().title)
        assertFalse(sync.pullFromRemote(2).getOrThrow())
    }

    @Test
    fun `addon names states and order are committed only for the requested profile and session`() = runTest {
        val prefs = AddonPreferences(factory, manager)
        val url = "https://example.org"
        val primary = RemoteAddons(account.session, 1, 1, prefs.snapshotFor(1), listOf(url), mapOf(url to "Primary"), mapOf(url to true))
        val secondary = RemoteAddons(account.session, 2, 2, prefs.snapshotFor(2), listOf(url), mapOf(url to "Secondary"), mapOf(url to false))
        assertNotNull(prefs.applyRemoteAddons(primary) { true })
        assertNull(prefs.applyRemoteAddons(secondary) { true })
        assertEquals("Primary", prefs.userSetNames.first()[url])
        assertEquals(true, prefs.addonEnabledStates.first()[url])
        active.value = 2
        assertNull(prefs.applyRemoteAddons(secondary) { false })
        assertTrue(prefs.userSetNames.first().isEmpty())
        assertNotNull(prefs.applyRemoteAddons(secondary) { true })
        assertEquals("Secondary", prefs.userSetNames.first()[url])
        assertEquals(false, prefs.addonEnabledStates.first()[url])
        active.value = 3
        val shared = secondary.copy(requestedProfileId = 3, profileId = 1, localAtRequest = prefs.snapshotFor(1))
        assertEquals(emptyList<String>(), prefs.applyRemoteAddons(shared) { true }?.removedUrls)
        assertEquals(true, prefs.addonEnabledStates.first()[url])
        assertEquals(listOf(url), prefs.installedAddonUrls.first())
    }

    @Test
    fun `addon URLs with trailing slashes or a manifest suffix only appear once`() = runTest {
        val prefs = AddonPreferences(factory, manager)
        val url = "https://example.org/addon"
        val variants = listOf("$url/", url, "$url/manifest.json", "${url.uppercase()}/")
        val remote = RemoteAddons(account.session, 1, 1, prefs.snapshotFor(1), variants, emptyMap(), emptyMap())
        assertEquals(true, prefs.applyRemoteAddons(remote) { true }?.applied)
        assertEquals(listOf(url), prefs.snapshotFor(1).urls)
    }

    @Test
    fun `an addon installed during a fetch survives and only committed removals invalidate manifests`() = runTest {
        val prefs = AddonPreferences(factory, manager)
        val initial = prefs.snapshotFor(1).urls
        val url = "https://example.org/new"
        val remote = RemoteAddons(account.session, 1, 1, prefs.snapshotFor(1), listOf(initial.first()), emptyMap(), emptyMap())
        assertTrue(prefs.addAddon(url))
        val skipped = requireNotNull(prefs.applyRemoteAddons(remote) { true })
        assertFalse(skipped.applied)
        assertTrue(skipped.removedUrls.isEmpty())
        assertEquals(initial + url, prefs.snapshotFor(1).urls)
        val fresh = remote.copy(localAtRequest = prefs.snapshotFor(1), urls = listOf(url, initial.first()))
        assertEquals(initial.drop(1), prefs.applyRemoteAddons(fresh) { true }?.removedUrls)
        assertEquals(fresh.urls, prefs.snapshotFor(1).urls)
    }

    @Test
    fun `toggling an addon during a pull preserves the new state even when URLs did not change`() = runTest {
        val prefs = AddonPreferences(factory, manager)
        val before = prefs.snapshotFor(1)
        val url = before.urls.first()
        val remote = RemoteAddons(account.session, 1, 1, before, before.urls, emptyMap(), emptyMap())
        assertTrue(prefs.setAddonEnabled(url, false))
        assertEquals(false, prefs.applyRemoteAddons(remote) { true }?.applied)
        assertEquals(false, prefs.snapshotFor(1).enabled[url])
        assertEquals(1, prefs.effectiveProfileId(3))
        assertEquals(2, prefs.effectiveProfileId(2))
    }

    @Test
    fun `a switch to primary and back during catalog assembly preserves secondary defaults`() = runTest {
        val layout = LayoutPreferenceDataStore(factory, manager)
        val collections = CollectionsDataStore(mockk(relaxed = true), factory, manager)
        collections.setCollections(listOf(Collection("a", "Primary")))
        active.value = 2
        collections.setCollections(listOf(Collection("b", "Secondary")))
        layout.setHideUnreleasedContent(true)
        val addons = mockk<AddonRepositoryImpl>()
        coEvery { addons.catalogAddonsFor(2) } answers {
            active.value = 1
            emptyList()
        }
        val auth = mockk<AuthManager> { every { authState } returns session }
        val client = mockk<Postgrest> { every { serializer } returns KotlinXSerializer() }
        coEvery { client.rpc("sync_pull_home_catalog_settings", any<JsonObject>()) } answers {
            active.value = 2
            val remote = """[{"profile_id":2,"settings_json":{"items":[{"addon_id":"test","type":"movie","catalog_id":"top"}]}}]"""
            PostgrestResult(remote, Headers.Empty, client)
        }
        val sync = HomeCatalogSettingsSyncService(client, auth, layout, manager, addons, collections, mockk())
        assertTrue(sync.pullFromRemote(2).getOrThrow())
        assertTrue(layout.getHomeCatalogSettingsState(2).hideUnreleasedContent)
        assertFalse(layout.getHomeCatalogSettingsState(1).hideUnreleasedContent)
        assertEquals("Primary", collections.getCurrentCollections(1).single().title)
        assertEquals("Secondary", collections.getCurrentCollections(2).single().title)
    }

    @Test
    fun `catalog changes check the request inside the target store edit`() = runTest {
        val layout = LayoutPreferenceDataStore(factory, manager)
        val before = layout.getHomeCatalogSettingsState(1)
        val payload = SyncHomeCatalogPayload(items = listOf(SyncCatalogItem("addon", "movie", "popular")))
        assertFalse(layout.applyCatalogSettingsFromRemote(2, payload) { active.value == 2 })
        active.value = 2
        assertTrue(layout.applyCatalogSettingsFromRemote(2, payload) { active.value == 2 })
        assertEquals(1, layout.getHomeCatalogSettingsState(2).orderKeys.size)
        assertEquals(before, layout.getHomeCatalogSettingsState(1))
    }

    @Test
    fun `an empty remote collection list does not report a change to an empty store`() = runTest {
        val prefs = CollectionsDataStore(mockk(relaxed = true), factory, manager)
        assertFalse(prefs.applyRemoteCollections(1, "[]", emptyList()) { true })
    }
}
