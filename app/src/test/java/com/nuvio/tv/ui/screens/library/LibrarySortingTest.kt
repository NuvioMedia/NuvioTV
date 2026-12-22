package com.nuvio.tv.ui.screens.library

import com.nuvio.tv.MainDispatcherRule
import com.nuvio.tv.core.tracking.TrackingLibrarySorter
import com.nuvio.tv.data.mdblist.MdbListLibraryProjection
import com.nuvio.tv.data.mdblist.MdbListLibrarySnapshot
import com.nuvio.tv.data.mdblist.decodeMdbListLibraryPage
import com.nuvio.tv.domain.model.LibraryEntry
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class LibrarySortingTest {
    @get:Rule
    val mainDispatcher = MainDispatcherRule()

    @Test
    fun `MDBList provider order follows the order MDBList returns rather than item ranks`() = runTest {
        val f = LibraryViewModelTestFixture()
        val items = decodeMdbListLibraryPage("""[
            {"id":1,"mediatype":"movie","title":"Zulu","rank":5},
            {"id":2,"mediatype":"movie","title":"Alpha","rank":1}
        ]""").items
        f.items.value = MdbListLibraryProjection(MdbListLibrarySnapshot(itemsByList = mapOf(f.tab.key to items))).entries
        runCurrent()
        assertEquals(listOf("Zulu", "Alpha"), f.viewModel.uiState.value.visibleItems.map { it.name })
    }

    @Test
    fun `provider added orders override missing dates and remain valid after filtering`() = runTest {
        val requested = mutableListOf<Pair<String, Boolean>>()
        val sorter = object : TrackingLibrarySorter {
            override fun observeAddedOrder(listKey: String, descending: Boolean) = flowOf(
                listOf("movie:tmdb:2", "series:tmdb:1", "movie:tmdb:1").let { if (descending) it else it.reversed() }
            ).also { requested += listKey to descending }
        }
        val f = populatedFixture(sorter)
        runCurrent()
        f.viewModel.onSelectSortOption(LibrarySortOption.ADDED_DESC)
        runCurrent()
        assertEquals(listOf("Bravo", "Alpha", "Zulu"), f.viewModel.uiState.value.visibleItems.map { it.name })
        f.viewModel.onSelectTypeTab(LibraryTypeTab("movie", "Movies"))
        runCurrent()
        assertEquals(listOf("Bravo", "Zulu"), f.viewModel.uiState.value.visibleItems.map { it.name })
        f.viewModel.onSelectSortOption(LibrarySortOption.ADDED_ASC)
        runCurrent()
        assertEquals(listOf("Zulu", "Bravo"), f.viewModel.uiState.value.visibleItems.map { it.name })
        assertEquals(listOf(f.tab.key to true, f.tab.key to false), requested)
        f.viewModel.onSelectSortOption(LibrarySortOption.TITLE_ASC)
        runCurrent()
        assertEquals(listOf("Bravo", "Zulu"), f.viewModel.uiState.value.visibleItems.map { it.name })
        assertEquals(2, requested.size)
    }

    @Test
    fun `release sorts use the provider release order in both directions`() = runTest {
        val requested = mutableListOf<Boolean>()
        val sorter = object : TrackingLibrarySorter {
            override fun observeAddedOrder(listKey: String, descending: Boolean) = flowOf<List<String>?>(null)
            override fun observeReleaseOrder(listKey: String, descending: Boolean) = flowOf(
                listOf("series:tmdb:1", "movie:tmdb:1", "movie:tmdb:2").let { if (descending) it.reversed() else it }
            ).also { requested += descending }
        }
        val f = populatedFixture(sorter)
        runCurrent()
        f.viewModel.onSelectSortOption(LibrarySortOption.RELEASED_DESC)
        runCurrent()
        assertEquals(listOf("Bravo", "Zulu", "Alpha"), f.viewModel.uiState.value.visibleItems.map { it.name })
        f.viewModel.onSelectSortOption(LibrarySortOption.RELEASED_ASC)
        runCurrent()
        assertEquals(listOf("Alpha", "Zulu", "Bravo"), f.viewModel.uiState.value.visibleItems.map { it.name })
        assertEquals(listOf(true, false), requested)
    }

    @Test
    fun `late provider order cannot replace a newly selected title sort`() = runTest {
        val order = MutableStateFlow<List<String>?>(null)
        val sorter = object : TrackingLibrarySorter {
            override fun observeAddedOrder(listKey: String, descending: Boolean) = order
        }
        val f = populatedFixture(sorter)
        runCurrent()
        f.viewModel.onSelectSortOption(LibrarySortOption.ADDED_DESC)
        runCurrent()
        f.viewModel.onSelectSortOption(LibrarySortOption.TITLE_ASC)
        runCurrent()
        order.value = listOf("movie:tmdb:1", "movie:tmdb:2", "series:tmdb:1")
        runCurrent()
        assertEquals(listOf("Alpha", "Bravo", "Zulu"), f.viewModel.uiState.value.visibleItems.map { it.name })
        assertNull(f.viewModel.uiState.value.providerSortOrder)
    }

    @Test
    fun `switching lists subscribes to that list added order`() = runTest {
        val first = MutableStateFlow<List<String>?>(null)
        val second = MutableStateFlow<List<String>?>(listOf("movie:tmdb:2", "series:tmdb:1", "movie:tmdb:1"))
        val sorter = object : TrackingLibrarySorter {
            override fun observeAddedOrder(listKey: String, descending: Boolean) = if (listKey.endsWith(":8")) second else first
        }
        val f = populatedFixture(sorter)
        val other = f.tab.copy(key = "mdblist:list:8")
        f.tabs.value += other
        f.items.value = f.items.value.map { it.copy(listKeys = it.listKeys + other.key) }
        runCurrent()
        f.viewModel.onSelectSortOption(LibrarySortOption.ADDED_DESC)
        runCurrent()
        f.viewModel.onSelectListTab(other.key)
        runCurrent()
        first.value = listOf("movie:tmdb:1", "movie:tmdb:2", "series:tmdb:1")
        runCurrent()
        assertEquals(listOf("Bravo", "Alpha", "Zulu"), f.viewModel.uiState.value.visibleItems.map { it.name })
        assertEquals(other.key, f.viewModel.uiState.value.providerSortOrder!!.listKey)
    }

    @Test
    fun `failed provider sort returns to provider order and can be retried`() = runTest {
        var attempts = 0
        val sorter = object : TrackingLibrarySorter {
            override fun observeAddedOrder(listKey: String, descending: Boolean) = flow {
                if (++attempts == 1) throw java.io.IOException("Offline")
                emit(listOf("movie:tmdb:2", "series:tmdb:1", "movie:tmdb:1"))
            }
        }
        val f = populatedFixture(sorter)
        runCurrent()
        f.viewModel.onSelectSortOption(LibrarySortOption.ADDED_DESC)
        runCurrent()
        assertEquals(LibrarySortOption.DEFAULT, f.viewModel.uiState.value.selectedSortOption)
        assertEquals(listOf("Zulu", "Alpha", "Bravo"), f.viewModel.uiState.value.visibleItems.map { it.name })
        f.viewModel.onSelectSortOption(LibrarySortOption.ADDED_DESC)
        runCurrent()
        assertEquals(listOf("Bravo", "Alpha", "Zulu"), f.viewModel.uiState.value.visibleItems.map { it.name })
        assertEquals(2, attempts)
    }

    @Test
    fun `persisted added sort restores provider ordering and observes refreshed orders`() = runTest {
        val order = MutableStateFlow<List<String>?>(listOf("movie:tmdb:2", "series:tmdb:1", "movie:tmdb:1"))
        val sorter = object : TrackingLibrarySorter {
            override fun observeAddedOrder(listKey: String, descending: Boolean) = order
        }
        val f = populatedFixture(sorter)
        f.persistedSort.value = LibrarySortOption.ADDED_DESC.key
        runCurrent()
        assertEquals(LibrarySortOption.ADDED_DESC, f.viewModel.uiState.value.selectedSortOption)
        assertEquals(listOf("Bravo", "Alpha", "Zulu"), f.viewModel.uiState.value.visibleItems.map { it.name })
        order.value = order.value!!.reversed()
        runCurrent()
        assertEquals(listOf("Zulu", "Alpha", "Bravo"), f.viewModel.uiState.value.visibleItems.map { it.name })
        assertEquals(LibrarySortOption.ADDED_DESC, f.viewModel.uiState.value.selectedSortOption)
    }

    private fun populatedFixture(sorter: TrackingLibrarySorter): LibraryViewModelTestFixture {
        val f = LibraryViewModelTestFixture(sorter)
        val items = decodeMdbListLibraryPage("""[
            {"id":1,"mediatype":"movie","title":"Zulu","rank":0},
            {"id":1,"mediatype":"show","title":"Alpha","rank":1},
            {"id":2,"mediatype":"movie","title":"Bravo","rank":2}
        ]""").items
        f.items.value = MdbListLibraryProjection(MdbListLibrarySnapshot(itemsByList = mapOf(f.tab.key to items))).entries
        return f
    }

    @Test
    fun `all MDBList sort options reorder decoded entries when rank and added dates exist`() = runTest {
        val f = LibraryViewModelTestFixture()
        val items = decodeMdbListLibraryPage("""{"items":[
            {"id":1,"mediatype":"movie","title":"Zulu","rank":2,"added_at":"2026-09-01T00:00:00Z","release_year":1999},
            {"id":2,"mediatype":"show","title":"The Alpha","rank":3,"added_at":"2026-09-03T00:00:00Z","release_year":2024},
            {"id":3,"mediatype":"movie","title":"Bravo","rank":1,"added_at":"2026-09-02T00:00:00Z","release_year":2010}
        ]}""").items
        f.items.value = MdbListLibraryProjection(MdbListLibrarySnapshot(
            itemsByList = mapOf(f.tab.key to items)
        )).entries
        runCurrent()
        val expected = mapOf(
            LibrarySortOption.DEFAULT to listOf("Zulu", "The Alpha", "Bravo"),
            LibrarySortOption.ADDED_DESC to listOf("The Alpha", "Bravo", "Zulu"),
            LibrarySortOption.ADDED_ASC to listOf("Zulu", "Bravo", "The Alpha"),
            LibrarySortOption.RELEASED_DESC to listOf("The Alpha", "Bravo", "Zulu"),
            LibrarySortOption.RELEASED_ASC to listOf("Zulu", "Bravo", "The Alpha"),
            LibrarySortOption.TITLE_ASC to listOf("The Alpha", "Bravo", "Zulu"),
            LibrarySortOption.TITLE_DESC to listOf("Zulu", "Bravo", "The Alpha")
        )
        assertEquals(expected.keys.toList(), f.viewModel.uiState.value.availableSortOptions)
        for ((option, names) in expected) {
            f.viewModel.onSelectSortOption(option)
            runCurrent()
            assertEquals(option.name, names, f.viewModel.uiState.value.visibleItems.map { it.name })
            assertEquals(option, f.viewModel.uiState.value.selectedSortOption)
        }
    }

    @Test
    fun `MDBList response without added dates makes both added sorts identical while title and rank work`() = runTest {
        val f = LibraryViewModelTestFixture()
        val items = decodeMdbListLibraryPage("""{
            "movies":[{"id":278,"mediatype":"movie","title":"The Shawshank Redemption","rank":1}],
            "shows":[{"id":1396,"mediatype":"show","title":"Breaking Bad","rank":2}]
        }""").items
        f.items.value = MdbListLibraryProjection(MdbListLibrarySnapshot(
            itemsByList = mapOf(f.tab.key to items)
        )).entries
        runCurrent()
        assertTrue(f.items.value.all { it.listedAt == 0L })
        val providerOrder = listOf("The Shawshank Redemption", "Breaking Bad")
        val alphabetical = providerOrder.reversed()
        for ((option, names) in mapOf(
            LibrarySortOption.DEFAULT to providerOrder,
            LibrarySortOption.ADDED_DESC to alphabetical,
            LibrarySortOption.ADDED_ASC to alphabetical,
            LibrarySortOption.TITLE_ASC to alphabetical,
            LibrarySortOption.TITLE_DESC to providerOrder
        )) {
            f.viewModel.onSelectSortOption(option)
            runCurrent()
            assertEquals(option.name, names, f.viewModel.uiState.value.visibleItems.map { it.name })
        }
    }

    @Test
    fun `MDBList provider order preserves response order when rank and added date are absent`() = runTest {
        val f = LibraryViewModelTestFixture()
        val items = decodeMdbListLibraryPage("""{"items":[
            {"id":1,"mediatype":"movie","title":"Zulu"},
            {"id":2,"mediatype":"show","title":"Alpha"},
            {"id":3,"mediatype":"movie","title":"Bravo"}
        ]}""").items
        f.items.value = MdbListLibraryProjection(MdbListLibrarySnapshot(
            itemsByList = mapOf(f.tab.key to items)
        )).entries
        runCurrent()
        assertEquals(LibrarySortOption.DEFAULT, f.viewModel.uiState.value.selectedSortOption)
        assertEquals(listOf("Zulu", "Alpha", "Bravo"), f.viewModel.uiState.value.visibleItems.map { it.name })
    }

    private fun LibraryViewModelTestFixture.item(
        id: String, type: String, year: String?, vararg genres: String, name: String = id
    ) = LibraryEntry(
        id = id, type = type, name = name, poster = null, background = null, logo = null,
        description = null, releaseInfo = year, imdbRating = null, genres = genres.toList(),
        addonBaseUrl = null, listKeys = setOf(tab.key)
    )

    @Test
    fun `each facet ignores its own filter and respects the other two`() = runTest {
        val f = LibraryViewModelTestFixture()
        f.items.value = listOf(
            f.item("m1", "movie", "2020-03-01", "Drama"),
            f.item("m2", "movie", "2020", "Comedy"),
            f.item("m3", "movie", "2021", "Drama"),
            f.item("s1", "series", "2020–2023", "Drama"),
            f.item("s2", "series", "2022", "Drama")
        )
        runCurrent()
        val state = f.viewModel.uiState
        f.viewModel.onSelectTypeTab(state.value.availableTypeTabs.first { it.key == "movie" })
        f.viewModel.onSelectGenre("Drama")
        assertEquals(listOf("2021", "2020"), state.value.availableYears.map { it.key })
        f.viewModel.onSelectYear("2020")
        assertEquals(listOf("m1"), state.value.visibleItems.map { it.id })
        assertEquals(listOf("Comedy", "Drama"), state.value.availableGenres.map { it.key })
        assertEquals("Series (1)", state.value.availableTypeTabs.first { it.key == "series" }.label)
    }

    @Test
    fun `single-pass filter and faceted counts match release year, genre, title, and watched filters`() = runTest {
        val f = LibraryViewModelTestFixture()
        f.items.value = listOf(
            f.item("m1", "movie", "1999", "Sci-Fi", "Action", name = "The Matrix"),
            f.item("m2", "movie", "2001-12-21", "Drama", name = "A Beautiful Mind"),
            f.item("s1", "series", null, "Drama", "Sci-Fi", name = "An Orphan")
        )
        runCurrent()

        f.viewModel.onSelectSortOption(LibrarySortOption.RELEASED_ASC)
        runCurrent()
        assertEquals(listOf("m1", "m2", "s1"), f.viewModel.uiState.value.visibleItems.map { it.id })

        f.viewModel.onSelectSortOption(LibrarySortOption.RELEASED_DESC)
        runCurrent()
        assertEquals(listOf("m2", "m1", "s1"), f.viewModel.uiState.value.visibleItems.map { it.id })

        f.viewModel.onSelectSortOption(LibrarySortOption.TITLE_ASC)
        runCurrent()
        assertEquals(listOf("m2", "m1", "s1"), f.viewModel.uiState.value.visibleItems.map { it.id })

        f.viewModel.onSelectGenre("Sci-Fi")
        runCurrent()
        assertEquals(listOf("m1", "s1"), f.viewModel.uiState.value.visibleItems.map { it.id })
        assertEquals(mapOf("1999" to 1), f.viewModel.uiState.value.availableYears.associate { it.key to it.count })
        assertEquals(
            mapOf("Action" to 1, "Drama" to 2, "Sci-Fi" to 2),
            f.viewModel.uiState.value.availableGenres.associate { it.key to it.count }
        )

        f.viewModel.onSelectGenre(null)
        runCurrent()
        f.watchedMovies.value = setOf("m1")
        f.watchedSeries.value = setOf("s1")
        runCurrent()
        assertEquals(3, f.viewModel.uiState.value.visibleItems.size)

        f.viewModel.onSelectWatchedFilter(LibraryWatchedFilter.WATCHED)
        runCurrent()
        assertEquals(listOf("m1", "s1"), f.viewModel.uiState.value.visibleItems.map { it.id })

        f.viewModel.onSelectWatchedFilter(LibraryWatchedFilter.UNWATCHED)
        runCurrent()
        assertEquals(listOf("m2"), f.viewModel.uiState.value.visibleItems.map { it.id })
        f.watchedMovies.value = setOf("m2")
        f.watchedSeries.value = emptySet()
        runCurrent()
        assertEquals(listOf("m1", "s1"), f.viewModel.uiState.value.visibleItems.map { it.id })
    }

}
