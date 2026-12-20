package com.nuvio.tv.ui.screens.home

import com.nuvio.tv.domain.model.Addon
import com.nuvio.tv.domain.model.CatalogDescriptor
import com.nuvio.tv.domain.model.CatalogExtra
import com.nuvio.tv.domain.model.ContentType
import com.nuvio.tv.domain.model.catalogRowLegacyKey
import org.junit.Assert.assertEquals
import org.junit.Test

class HomeCatalogVisibilityTest {

    @Test
    fun `required non-search extras use explicit showInHome value`() {
        val catalogs = listOf(
            CatalogDescriptor(
                type = ContentType.MOVIE,
                id = "required-no-default",
                name = "Required without default",
                extra = listOf(CatalogExtra(name = "genre", isRequired = true))
            ),
            CatalogDescriptor(
                type = ContentType.MOVIE,
                id = "explicit-home",
                name = "Explicitly shown",
                extra = listOf(CatalogExtra(name = "genre", isRequired = true)),
                showInHome = true,
                hasExplicitShowInHome = true
            ),
            CatalogDescriptor(
                type = ContentType.MOVIE,
                id = "explicit-hidden",
                name = "Explicitly hidden",
                extra = listOf(CatalogExtra(name = "genre", isRequired = true)),
                showInHome = false,
                hasExplicitShowInHome = true
            ),
            CatalogDescriptor(
                type = ContentType.MOVIE,
                id = "required-with-default",
                name = "Required with default",
                extra = listOf(
                    CatalogExtra(
                        name = "genre",
                        isRequired = true,
                        defaultValue = "action"
                    )
                )
            ),
            CatalogDescriptor(
                type = ContentType.MOVIE,
                id = "explicit-search-home",
                name = "Explicit search catalog",
                extra = listOf(CatalogExtra(name = "search", isRequired = true)),
                showInHome = true,
                hasExplicitShowInHome = true
            )
        )

        assertEquals(
            listOf(false, true, false, true, false),
            catalogs.map { it.shouldShowOnHome() }
        )
    }

    @Test
    fun `home and hero loads skip catalogs with unsatisfied required extras`() {
        val requiredGenre = CatalogDescriptor(
            type = ContentType.MOVIE,
            id = "required-no-default",
            name = "Required without default",
            extra = listOf(CatalogExtra(name = "genre", isRequired = true))
        )
        val heroRequiredHidden = CatalogDescriptor(
            type = ContentType.MOVIE,
            id = "hero-required-hidden",
            name = "Hero required, hidden from rows",
            extra = listOf(CatalogExtra(name = "genre", isRequired = true)),
            showInHome = false,
            hasExplicitShowInHome = true
        )
        val heroDefaultHidden = CatalogDescriptor(
            type = ContentType.MOVIE,
            id = "hero-default-hidden",
            name = "Hero with default, hidden from rows",
            extra = listOf(CatalogExtra(name = "genre", isRequired = true, defaultValue = "action")),
            showInHome = false,
            hasExplicitShowInHome = true
        )
        val plain = CatalogDescriptor(type = ContentType.MOVIE, id = "plain", name = "Plain")
        val addon = Addon(
            id = "addon",
            name = "Addon",
            version = "1.0.0",
            description = null,
            logo = null,
            baseUrl = "https://example.invalid",
            catalogs = listOf(requiredGenre, heroRequiredHidden, heroDefaultHidden, plain),
            types = listOf(ContentType.MOVIE),
            resources = emptyList()
        )
        val heroKeys = listOf(requiredGenre, heroRequiredHidden, heroDefaultHidden)
            .map { catalogRowLegacyKey(addonId = addon.id, type = it.apiType, catalogId = it.id) }
            .toSet()

        val (homeCatalogs, heroOnlyCatalogs) = collectHomeCatalogsToLoad(
            addons = listOf(addon),
            disabledHomeCatalogKeys = emptySet(),
            heroCatalogKeys = heroKeys
        )

        assertEquals(listOf("plain"), homeCatalogs.map { it.second.id })
        assertEquals(listOf("hero-default-hidden"), heroOnlyCatalogs.map { it.second.id })
    }
}
