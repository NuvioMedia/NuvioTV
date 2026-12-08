package com.nuvio.tv.data.local

import android.content.Context
import com.nuvio.tv.domain.model.LibraryEntry
import com.nuvio.tv.domain.model.LibraryListPrivacy
import com.nuvio.tv.domain.model.LibraryListTab
import com.nuvio.tv.domain.model.PosterShape
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class TraktLibraryStoreTest {

    @get:Rule
    val folder = TemporaryFolder()

    private fun store(): TraktLibraryStore {
        val context = mockk<Context> { every { filesDir } returns folder.root }
        return TraktLibraryStore(context)
    }

    @Test
    fun `snapshots round trip per profile with all Trakt fields preserved`() = runTest {
        val watchlistTab = LibraryListTab(
            key = "watchlist",
            title = "Watchlist",
            type = LibraryListTab.Type.WATCHLIST,
            sortBy = "rank",
            sortHow = "asc"
        )
        val personalTab = LibraryListTab(
            key = "personal:42",
            title = "Favorites",
            type = LibraryListTab.Type.PERSONAL,
            traktListId = 42L,
            slug = "favorites",
            description = "Top picks",
            privacy = LibraryListPrivacy.FRIENDS,
            sortBy = "added",
            sortHow = "desc"
        )
        val entry = LibraryEntry(
            id = "tt1234567",
            type = "series",
            name = "Test Series",
            poster = "https://img.example/poster.jpg",
            posterShape = PosterShape.LANDSCAPE,
            background = "https://img.example/bg.jpg",
            logo = "https://img.example/logo.png",
            description = "Overview",
            releaseInfo = "2026",
            imdbRating = 8.4f,
            genres = listOf("drama", "sci-fi"),
            addonBaseUrl = null,
            listedAt = 1_700_000_000_000L,
            traktRank = 3,
            imdbId = "tt1234567",
            tmdbId = 999,
            traktId = 123,
            rawPosterUrl = "https://img.example/poster.jpg",
            landscapePoster = "https://img.example/land.jpg"
        )
        val disk = TraktLibraryDiskSnapshot(
            version = TraktLibraryStore.CURRENT_VERSION,
            accountKey = "alice",
            updatedAtMs = 1_700_000_001_000L,
            listTabs = listOf(
                CachedTraktListTab.fromDomain(watchlistTab),
                CachedTraktListTab.fromDomain(personalTab)
            ),
            entriesByList = mapOf(
                "watchlist" to listOf(CachedTraktLibraryEntry.fromDomain(entry)),
                "personal:42" to listOf(CachedTraktLibraryEntry.fromDomain(entry))
            )
        )
        val store = store()

        store.write(profileId = 1, snapshot = disk)

        val rawJson = File(File(folder.root, TraktLibraryStore.DIRECTORY), TraktLibraryStore.fileName(1)).readText()
        assertTrue(rawJson.contains("\"version\":${TraktLibraryStore.CURRENT_VERSION}"))

        val restored = store.read(profileId = 1)
        assertEquals(disk, restored)
        assertEquals(
            watchlistTab.copy(title = "Localized Watchlist"),
            restored!!.listTabs[0].toDomain(watchlistTitleOverride = "Localized Watchlist")
        )
        assertEquals(personalTab, restored.listTabs[1].toDomain(watchlistTitleOverride = "Localized Watchlist"))
        assertEquals(entry, restored.entriesByList.getValue("watchlist").single().toDomain())
        assertNull(store.read(profileId = 2))
    }

    @Test
    fun `corrupt file, missing version, and incompatible version read as null`() = runTest {
        val dir = File(folder.root, TraktLibraryStore.DIRECTORY).apply { mkdirs() }
        File(dir, TraktLibraryStore.fileName(1)).writeText("{broken json")
        File(dir, TraktLibraryStore.fileName(2)).writeText("""{"version":999,"updatedAtMs":10}""")
        File(dir, TraktLibraryStore.fileName(3)).writeText("""{"updatedAtMs":10}""")

        val store = store()
        assertNull(store.read(1))
        assertNull(store.read(2))
        assertNull(store.read(3))
    }

    @Test
    fun `clear removes the profile snapshot and any leftover temp file`() = runTest {
        val store = store()
        store.write(1, TraktLibraryDiskSnapshot(version = TraktLibraryStore.CURRENT_VERSION, accountKey = "alice", updatedAtMs = 100L))
        store.write(2, TraktLibraryDiskSnapshot(version = TraktLibraryStore.CURRENT_VERSION, accountKey = "bob", updatedAtMs = 200L))
        val tmp = File(File(folder.root, TraktLibraryStore.DIRECTORY), "${TraktLibraryStore.fileName(1)}.tmp")
        tmp.writeText("partial")

        store.clear(1)

        assertNull(store.read(1))
        assertTrue(!tmp.exists())
        assertEquals("bob", store.read(2)?.accountKey)
    }
}
