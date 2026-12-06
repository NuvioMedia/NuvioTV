package com.nuvio.tv.core.sync.androidtv

import com.nuvio.tv.domain.model.Addon
import com.nuvio.tv.domain.model.AddonResource
import com.nuvio.tv.domain.model.CatalogDescriptor
import com.nuvio.tv.domain.model.CatalogExtra
import com.nuvio.tv.domain.model.ContentType
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.domain.model.PosterShape
import com.nuvio.tv.ui.screens.settings.launcherCatalogGroups
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LauncherCatalogChannelsTest {

    @Test
    fun `catalogs that need a search or filter without a default are not offered`() {
        val addon = addon(
            "a", "https://a.example/",
            CatalogDescriptor(ContentType.MOVIE, id = "top", name = "Top"),
            CatalogDescriptor(
                ContentType.MOVIE, id = "search", name = "Search",
                extra = listOf(CatalogExtra("search", isRequired = true))
            ),
            CatalogDescriptor(
                ContentType.SERIES, id = "genre", name = "Genre",
                extra = listOf(CatalogExtra("genre", isRequired = true, defaultValue = "Drama"))
            ),
            CatalogDescriptor(ContentType.SERIES, id = "paged", name = "Paged", extraRequired = listOf("skip"))
        )

        val choices = LauncherCatalogChannels.choices(listOf(addon, addon("off", "https://b.example").copy(enabled = false)))

        assertEquals(listOf("top", "genre", "paged"), choices.map { it.catalog.id })
        assertEquals(mapOf("genre" to "Drama"), choices[1].extraArgs)
        assertEquals(mapOf("skip" to "0"), choices[2].extraArgs)
    }

    @Test
    fun `catalog key ignores a trailing slash and separates types`() {
        val movie = CatalogDescriptor(ContentType.MOVIE, id = "top", name = "Top")
        val series = CatalogDescriptor(ContentType.SERIES, id = "top", name = "Top")
        val first = addon("a", "https://a.example/", movie)
        val second = addon("a", "https://a.example", movie)

        assertEquals(
            LauncherCatalogChannels.catalogKey(first, movie),
            LauncherCatalogChannels.catalogKey(second, movie)
        )
        assertNotEquals(
            LauncherCatalogChannels.catalogKey(first, movie),
            LauncherCatalogChannels.catalogKey(first, series)
        )
        assertTrue(LauncherCatalogChannels.catalogKey(first, movie).startsWith("catalog:"))
    }

    @Test
    fun `tiles drop placeholders and duplicates and keep at most 100`() {
        val items = listOf(meta("__placeholder_1"), meta("tt1"), meta("tt1"), meta("tt2", name = " ")) +
            (3..150).map { meta("tt$it") }

        val tiles = LauncherCatalogChannels.tiles(items)

        assertEquals(LauncherCatalogChannels.MAX_TILES, tiles.size)
        assertEquals("tt1", tiles.first().id)
        assertFalse(tiles.any { it.id == "tt2" || it.id.startsWith("__placeholder_") })
    }

    @Test
    fun `settings groups catalogs by addon in name order`() {
        val zed = addon("z", "https://z.example", CatalogDescriptor(ContentType.MOVIE, id = "b", name = "Beta"),
            CatalogDescriptor(ContentType.MOVIE, id = "a", name = "Alpha"))
        val alpha = addon("x", "https://x.example", CatalogDescriptor(ContentType.MOVIE, id = "c", name = "Gamma"))

        val groups = launcherCatalogGroups(LauncherCatalogChannels.choices(listOf(zed, alpha)))

        assertEquals(listOf("x", "z"), groups.map { it.title })
        assertEquals(listOf("Alpha", "Beta"), groups[1].catalogs.map { it.catalog.name })
    }

    private fun addon(id: String, baseUrl: String, vararg catalogs: CatalogDescriptor) = Addon(
        id = id,
        name = id,
        displayName = id,
        version = "1.0.0",
        description = null,
        logo = null,
        baseUrl = baseUrl,
        catalogs = catalogs.toList(),
        types = listOf(ContentType.MOVIE, ContentType.SERIES),
        resources = listOf(AddonResource(name = "catalog", types = emptyList(), idPrefixes = null))
    )

    private fun meta(id: String, name: String = "Title $id") = MetaPreview(
        id = id,
        type = ContentType.MOVIE,
        name = name,
        poster = null,
        posterShape = PosterShape.POSTER,
        background = null,
        logo = null,
        description = null,
        releaseInfo = null,
        imdbRating = null,
        genres = emptyList()
    )
}
