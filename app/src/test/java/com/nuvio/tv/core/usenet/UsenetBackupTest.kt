package com.nuvio.tv.core.usenet

import com.nuvio.tv.core.streams.StreamRankingPreset
import com.nuvio.tv.core.streams.StreamRankingProfile
import com.nuvio.tv.core.streams.StreamRankingSettings
import java.io.ByteArrayInputStream
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Test

class UsenetBackupTest {
    private val phrase = "synthetic-only backup".toCharArray()
    private val provider = UsenetProvider(
        id = "test-provider-id", name = "test-provider-name", host = "news.provider.invalid",
        username = "test-login", password = "test-password", connections = 12, priority = 2
    )
    private val indexer = UsenetIndexer(
        id = "test-indexer-id", name = "test-indexer-name", apiUrl = "https://index.invalid/root?token=test-token",
        apiPath = "/test-private-path/api", apiKey = "test-api-key", searchUserAgent = "test-indexer-agent",
        movieCategories = "2000,2030", timeoutSeconds = 15, strictTitleMatching = true, fetchResultsLimit = 200
    )
    private val source = UsenetSourceConfiguration(
        enabled = true, firstUseAccepted = true, providers = listOf(provider), indexers = listOf(indexer),
        minResolution = 1080, maxAgeDays = 30, excludeFullDisc = true, indexerFallback = true,
        audioLanguageFilters = UsenetFilterRules(preferred = listOf("nl", "en")),
        categoryFilters = mapOf(
            UsenetCriterion.INDEXER to UsenetFilterRules(required = listOf(indexer.id)),
            UsenetCriterion.ENCODE to UsenetFilterRules(preferred = listOf("HEVC"))
        ),
        sortPriority = listOf(UsenetCriterion.AUDIO_LANGUAGE, UsenetCriterion.SIZE),
        ranking = StreamRankingSettings(StreamRankingPreset.CUSTOM, StreamRankingProfile(name = "Cinema")),
        addonNameFormat = "test-custom-format", customAddonName = "test-custom-name",
        addonsAbove = listOf("https://addon.invalid/test-addon-secret")
    )
    private val tuning = UsenetConfiguration(
        profile = "throughput", readAhead = 128, maxConnections = 42, holeFilling = true,
        fallbackEnabled = true, searchUserAgent = "test-search-agent", downloadUserAgent = "test-download-agent"
    )

    @Test fun settingsOnlyFileExcludesAllCredentialBearingObjects() {
        val bytes = UsenetBackup.export(tuning, source, null)
        assertFalse(UsenetBackup.isEncrypted(bytes))
        val text = bytes.decodeToString()
        listOf("test-", ".invalid", "providers", "indexers", "apiKey", "username", "password",
            "firstUseAccepted", "addonsAbove", "UserAgent", "customAddonName").forEach {
            assertFalse("Unexpected private field in settings export", text.contains(it))
        }
        val plan = UsenetBackup.prepare(bytes, null, UsenetConfiguration(), UsenetSourceConfiguration())
        assertFalse(plan.includesCredentials)
        assertFalse(plan.sources.enabled)
        assertFalse(plan.sources.firstUseAccepted)
        assertTrue(plan.sources.providers.isEmpty() && plan.sources.indexers.isEmpty())
        assertEquals(source.ranking, plan.sources.ranking)
        assertEquals(source.audioLanguageFilters, plan.sources.audioLanguageFilters)
        assertEquals(source.categoryFilters - UsenetCriterion.INDEXER, plan.sources.categoryFilters)
        assertEquals(tuning.copy(searchUserAgent = "", downloadUserAgent = ""), plan.playback)
    }

    @Test fun settingsOnlyImportPreservesDestinationCredentialsEndpointsAndSourceSpecificRules() {
        val destination = source.copy(
            providers = listOf(provider.copy(host = "elsewhere.invalid", password = "different")),
            indexers = listOf(indexer.copy(id = "local-id", apiKey = "different")),
            minResolution = 0, maxAgeDays = 5, customAddonName = "Local", addonNameFormat = "Local format",
            categoryFilters = mapOf(UsenetCriterion.INDEXER to UsenetFilterRules(excluded = listOf("local-id")))
        )
        val local = UsenetConfiguration(searchUserAgent = "Local/1.0", downloadUserAgent = "Local/2.0")
        val plan = UsenetBackup.prepare(UsenetBackup.export(tuning, source, null), null, local, destination)
        assertEquals(destination.providers, plan.sources.providers)
        assertEquals(destination.indexers, plan.sources.indexers)
        assertEquals(destination.customAddonName, plan.sources.customAddonName)
        assertEquals(destination.addonNameFormat, plan.sources.addonNameFormat)
        assertEquals(destination.rules(UsenetCriterion.INDEXER), plan.sources.rules(UsenetCriterion.INDEXER))
        assertEquals(local.searchAgent, plan.playback.searchAgent)
        assertEquals(local.downloadAgent, plan.playback.downloadAgent)
        assertEquals(30, plan.sources.maxAgeDays)
        assertEquals(1080, plan.sources.minResolution)
    }

    @Test fun encryptedFileRestoresSourcesWithoutAddonUrlsOrConsent() {
        val bytes = UsenetBackup.export(tuning, source, phrase)
        assertTrue(UsenetBackup.isEncrypted(bytes))
        assertFalse(bytes.decodeToString().contains("test-"))
        val encrypted = Json.parseToJsonElement(bytes.decodeToString()).jsonObject.getValue("encrypted").jsonPrimitive.content
        val plain = UsenetBackupCipher.decrypt(encrypted, phrase).decodeToString()
        assertFalse(plain.contains("test-addon-secret"))
        assertFalse(plain.contains("firstUseAccepted"))

        val local = UsenetSourceConfiguration(firstUseAccepted = true, addonsAbove = listOf("https://local.invalid"))
        val plan = UsenetBackup.prepare(bytes, phrase, UsenetConfiguration(), local)
        assertTrue(plan.includesCredentials)
        assertEquals(tuning, plan.playback)
        assertEquals(source.copy(addonsAbove = local.addonsAbove), plan.sources)
        assertFalse(plan.needsActivation)
        val withoutCredentials = plan.settingsOnly()
        assertFalse(withoutCredentials.includesCredentials)
        assertTrue(withoutCredentials.sources.providers.isEmpty())
        assertTrue(withoutCredentials.sources.indexers.isEmpty())
        assertFalse(UsenetCriterion.INDEXER in withoutCredentials.sources.categoryFilters)
        assertEquals("", withoutCredentials.playback.searchUserAgent)
        assertEquals(1080, withoutCredentials.sources.minResolution)
        val fresh = UsenetBackup.prepare(bytes, phrase, UsenetConfiguration(), UsenetSourceConfiguration())
        assertTrue(fresh.needsActivation)
        assertFalse(fresh.sources.enabled)
        assertFalse(fresh.sources.firstUseAccepted)
        assertNull(fresh.sources.addonsAbove)
        assertThrows(Exception::class.java) {
            UsenetBackup.prepare(bytes, "another synthetic phrase".toCharArray(), tuning, source)
        }
    }

    @Test fun untrustedFileCannotInjectSourcesOrPartiallyOverrideSettings() {
        val original = UsenetBackup.export(tuning, source, null).decodeToString()
        val cases = listOf(
            original.replace("nuvio.usenet", "some-other-app"),
            original.replaceFirst("\"version\":1", "\"version\":2"),
            original.replaceFirst("\"version\":1", "\"version\":\"1\""),
            original.replaceFirst("\"version\":1", "\"version\":1,\"version\":1"),
            original.replace("\"encrypted\":null", "\"encrypted\":\"mixed\""),
            original.replace("\"search\":{", "\"search\":{\"providers\":[],"),
            original.replace("\"search\":{", "\"search\":{\"firstUseAccepted\":true,"),
            original.replace("\"search\":{", "\"search\":{\"unknown\":42,"),
            original.replace("\"maxAgeDays\":30,", ""),
            original.replace("\"maxAgeDays\":30", "\"maxAgeDays\":-1"),
            original.replace("\"readAhead\":128", "\"readAhead\":513"),
            original.replace("\"readAhead\":128", "\"readAhead\":\"128\""),
            original.replace("\"HEVC\"", "\"not-a-codec\""),
            original.replace("\"categoryFilters\":{", "\"categoryFilters\":{\"INDEXER\":{},"),
            original.dropLast(10), original + "{}", "[]", "[".repeat(5000) + "]".repeat(5000)
        )
        for (invalid in cases) {
            assertNotEquals(original, invalid)
            assertThrows(Exception::class.java) {
                UsenetBackup.prepare(invalid.encodeToByteArray(), null, tuning, source)
            }
        }
    }

    @Test fun boundsReadsAndRejectsInvalidSourceLists() {
        val bytes = ByteArray(UsenetBackup.MAX_FILE_BYTES)
        assertArrayEquals(bytes, UsenetBackup.read(ByteArrayInputStream(bytes)))
        assertThrows(IllegalArgumentException::class.java) {
            UsenetBackup.read(ByteArrayInputStream(bytes + 0.toByte()))
        }
        assertThrows(IllegalArgumentException::class.java) {
            UsenetBackup.export(tuning, source.copy(providers = listOf(provider, provider)), phrase)
        }
        assertThrows(IllegalArgumentException::class.java) {
            UsenetBackup.export(tuning, source.copy(indexers = listOf(indexer.copy(apiUrl = "file:///tmp/other"))), phrase)
        }
    }
}
