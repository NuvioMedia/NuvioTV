package com.nuvio.tv.core.sync

import com.nuvio.tv.core.usenet.UsenetIndexer
import com.nuvio.tv.core.usenet.UsenetProvider
import com.nuvio.tv.core.usenet.UsenetSearchMode
import com.nuvio.tv.core.usenet.UsenetSourceConfiguration
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class UsenetSyncTest {
    private val local = UsenetSourceConfiguration(
        firstUseAccepted = true,
        enabled = true,
        providers = listOf(UsenetProvider("p1", "Test", "news.test", username = "me", password = " secret ")),
        indexers = listOf(UsenetIndexer("i1", "Indexer", "https://index.test/?key=test", apiKey = "test-key",
            searchMode = UsenetSearchMode.BOTH, timeoutSeconds = 12)),
        addonsAbove = listOf("https://addon.test/key"),
        customAddonName = "News"
    )
    private val fresh = UsenetSyncLink("owner")
    private val link = UsenetSyncLink("owner", "profile", 3, local.forSync())
    private val empty = UsenetSourceConfiguration()

    private fun remote(revision: Long = 3, settings: JsonObject? = local.forSync()) =
        RemoteUsenetSettings("profile", revision, settings)

    @Test fun syncIncludesCredentialsButExcludesDeviceSettingsAndConsent() {
        val upload = planUsenetSync(fresh, local, remote(0, null)) as UsenetSyncPlan.Upload
        val json = upload.settings
        assertEquals(JsonPrimitive(1), json["schemaVersion"])
        assertFalse(json.keys.any { it in setOf("addonsAbove", "firstUseAccepted", "engine") })
        assertFalse(json.toString().contains("addon.test"))
        assertEquals(JsonPrimitive(" secret "), json.getValue("providers").jsonArray.single().jsonObject["password"])
        assertFalse(link.toString().contains("secret"))
        val other = empty.copy(addonsAbove = listOf("other"))
        val restored = planUsenetSync(fresh, other, remote()) as UsenetSyncPlan.Accept
        assertEquals(local.copy(addonsAbove = other.addonsAbove, firstUseAccepted = false, enabled = false), restored.sources)
        assertFalse(restored.sources.ready)
        val edit = restored.sources.copy(maxResults = 12)
        val edited = planUsenetSync(link, edit, remote()) as UsenetSyncPlan.Upload
        assertEquals(JsonPrimitive(true), edited.settings["enabled"])
    }

    @Test fun unknownFieldsFollowTheirSourceAcrossReorderingAndDeletion() {
        val json = local.forSync()
        val indexer = json.getValue("indexers").jsonArray.single().jsonObject
        val another = local.indexers.single().copy(id = "i2", apiKey = "different")
        val previous = JsonObject(json + mapOf(
            "future" to JsonPrimitive(7),
            "indexers" to JsonArray(listOf(JsonObject(indexer + ("futureOption" to JsonPrimitive(true)))))
        ))
        val changed = local.copy(indexers = listOf(another) + local.indexers).forSync(previous)
        val sources = changed.getValue("indexers").jsonArray
        assertEquals(JsonPrimitive(7), changed["future"])
        assertFalse("futureOption" in sources[0].jsonObject)
        assertEquals(JsonPrimitive(true), sources[1].jsonObject["futureOption"])
        assertTrue(empty.forSync(previous).getValue("indexers").jsonArray.isEmpty())
    }

    @Test fun twoDifferentSetupsAndSimultaneousEditsRequireAChoice() {
        val edit = local.copy(maxResults = 20)
        val other = local.copy(maxResults = 30)
        val updated = remote(4, other.forSync())
        assertEquals(UsenetSyncPlan.Conflict, planUsenetSync(fresh, local, updated))
        assertEquals(UsenetSyncPlan.Conflict, planUsenetSync(link, edit, updated))
        val keep = planUsenetSync(link, edit, updated, UsenetResolution.LOCAL) as UsenetSyncPlan.Upload
        assertEquals(edit.forSync(), keep.settings)
        val replace = planUsenetSync(link, edit, updated, UsenetResolution.CLOUD) as UsenetSyncPlan.Accept
        assertEquals(other, replace.sources)
        val same = planUsenetSync(link, other, updated) as UsenetSyncPlan.Accept
        assertEquals(other, same.sources)
    }

    @Test fun avoidsBlankSeedsAndHonorsOfflineChangesAndDeletion() {
        assertTrue(planUsenetSync(fresh, empty, remote(0, null)) is UsenetSyncPlan.Accept)
        assertTrue(planUsenetSync(link, empty, remote()) is UsenetSyncPlan.Upload)
        val changed = remote(4, local.copy(indexers = emptyList()).forSync())
        assertTrue((planUsenetSync(link, local, changed) as UsenetSyncPlan.Accept).sources.indexers.isEmpty())
        assertEquals(UsenetSyncPlan.Disconnect, planUsenetSync(link, local.copy(maxResults = 8), remote(4, null)))
        assertEquals(UsenetSyncPlan.Disconnect, planUsenetSync(link, local, RemoteUsenetSettings("other", 0, null)))
    }

    @Test fun rejectsInvalidDataBeforeReplacingTheLocalSetup() {
        val json = local.forSync()
        val bad = listOf(
            json - "indexers",
            json + ("schemaVersion" to JsonPrimitive(2)),
            json + ("maxResults" to JsonPrimitive(10000)),
            json + ("firstUseAccepted" to JsonPrimitive(true)),
            json + ("providers" to JsonArray(listOf(JsonObject(json.getValue("providers").jsonArray.single().jsonObject - "id"))))
        )
        bad.forEach { row ->
            assertThrows(Exception::class.java) { planUsenetSync(fresh, empty, remote(5, JsonObject(row))) }
        }
        assertThrows(IllegalArgumentException::class.java) { planUsenetSync(link, local, remote(2)) }
    }
}
