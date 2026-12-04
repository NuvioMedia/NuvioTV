package com.nuvio.tv.core.usenet

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class UsenetIndexerOverridesTest {
    private val indexer = UsenetIndexer(id = "i1", name = "A", apiUrl = "https://a.test", apiPath = "/api", apiKey = "key")

    @Test fun `categories are numbers separated by commas, and blank keeps the defaults`() {
        assertEquals("2000", indexer.categories(series = false))
        assertEquals("5000", indexer.categories(series = true))
        assertEquals("5000", indexer.copy(tvCategories = " , ").categories(series = true))
        assertEquals("2000,2100", UsenetIndexer.normalizedCategories(" 2000 ,2100,, 2000"))
        assertEquals("", UsenetIndexer.normalizedCategories(" , "))
        for (good in listOf("", "2000", "2000, 2100", "100042")) assertTrue(good, UsenetIndexer.isValidCategories(good))
        for (bad in listOf("Movies", "2000;2100", "-2000", "2000.5", "1".repeat(8), (1..33).joinToString(","))) {
            assertFalse(bad, UsenetIndexer.isValidCategories(bad))
        }
        indexer.copy(movieCategories = "2000,2100", tvCategories = "5000, 5100").validate()
        assertThrows(IllegalArgumentException::class.java) { indexer.copy(tvCategories = "TV").validate() }
    }

    @Test fun `an indexer's own user agents and timeout are checked like the global ones`() {
        indexer.copy(searchUserAgent = "Prowlarr/3.1.0.5799", downloadUserAgent = "SABnzbd/5.1.3", timeoutSeconds = 60).validate()
        assertEquals("Mine/1", indexer.copy(searchUserAgent = " Mine/1 ").searchAgent("Global/1"))
        assertEquals("Global/1", indexer.copy(searchUserAgent = "  ").searchAgent("Global/1"))
        for (invalid in listOf(indexer.copy(searchUserAgent = "A\r\nX-Injected: 1"), indexer.copy(downloadUserAgent = "x".repeat(257)),
            indexer.copy(timeoutSeconds = 0), indexer.copy(timeoutSeconds = 121))) {
            assertThrows(IllegalArgumentException::class.java) { invalid.validate() }
        }
        assertTrue(UsenetIndexer.TIMEOUT_CHOICES.all { it in UsenetIndexer.TIMEOUT_RANGE })
    }

    @Test fun `indexers saved before the overrides read without any`() {
        val json = Json { ignoreUnknownKeys = true }
        val old = json.decodeFromString<UsenetIndexer>("""{"id":"i1","name":"A","apiUrl":"https://a.test","apiKey":"key"}""")
        assertEquals("", old.searchUserAgent)
        assertEquals("", old.downloadUserAgent)
        assertEquals("2000", old.categories(series = false))
        assertNull(old.timeoutSeconds)
        val edited = old.copy(tvCategories = "5000,5100", timeoutSeconds = 45, downloadUserAgent = "nzbget/26.3")
        assertEquals(edited, json.decodeFromString<UsenetIndexer>(json.encodeToString(edited)))
    }

    @Test fun `client versions come only from a release's numeric tag`() {
        assertEquals("3.1.0.5799", UsenetClientAgents.releaseVersion("""{"tag_name":"v3.1.0.5799","name":"3.1"}"""))
        assertEquals("5.1.3", UsenetClientAgents.releaseVersion("""{"tag_name":"5.1.3"}"""))
        assertNull(UsenetClientAgents.releaseVersion("""{"tag_name":"testing"}"""))
        assertNull(UsenetClientAgents.releaseVersion("""{"message":"API rate limit exceeded"}"""))
        assertNull(UsenetClientAgents.releaseVersion("<html>"))
    }

    @Test fun `known clients are written as their own sources write them`() {
        val known = UsenetClientAgents.known
        assertEquals(listOf("Prowlarr", "Sonarr", "Radarr", "SABnzbd", "nzbget"), known.map { it.product })
        assertEquals(listOf(false, false, false, true, true), known.map { it.download })
        assertTrue(known.all { isValidUserAgent(it.userAgent) && it.userAgent == "${it.product}/${it.version}" })
        assertEquals(known, UsenetClientAgents.current)
    }
}
