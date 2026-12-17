package com.nuvio.tv.domain.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class CatalogDescriptorExtensionsTest {

    @Test
    fun `supportsExtra reads full extra list`() {
        val catalog = descriptor(
            extra = listOf(CatalogExtra(name = "skip"), CatalogExtra(name = "genre"))
        )
        assertTrue(catalog.supportsExtra("skip"))
        assertTrue(catalog.supportsExtra("genre"))
        assertFalse(catalog.supportsExtra("search"))
    }

    @Test
    fun `requiredExtraDefaults fills only required non-search non-skip extras`() {
        val catalog = descriptor(
            extra = listOf(
                CatalogExtra(name = " Genre ", isRequired = true, defaultValue = "action"),
                CatalogExtra(name = "year", isRequired = true, defaultValue = " "),
                CatalogExtra(name = "language", defaultValue = "en"),
                CatalogExtra(name = "search", isRequired = true, defaultValue = "x"),
                CatalogExtra(name = "skip", isRequired = true, defaultValue = "20")
            )
        )

        assertEquals(mapOf("Genre" to "action"), catalog.requiredExtraDefaults())
        assertEquals(emptyMap<String, String>(), descriptor().requiredExtraDefaults())
    }

    @Test
    fun `requiredExtraDefaults reads defaults for short-form required extras`() {
        val mixed = descriptor(
            extra = listOf(
                CatalogExtra(name = "Genre", defaultValue = "Drama"),
                CatalogExtra(name = "year", defaultValue = "2025")
            ),
            extraRequired = listOf(" genre ")
        )
        assertEquals(mapOf("Genre" to "Drama"), mixed.requiredExtraDefaults())
        assertTrue(mixed.isHomeRequestEligible())

        val preferRequired = descriptor(
            extra = listOf(
                CatalogExtra(name = "genre", defaultValue = "Drama"),
                CatalogExtra(name = "genre", isRequired = true, defaultValue = "Action")
            )
        )
        assertEquals(mapOf("genre" to "Action"), preferRequired.requiredExtraDefaults())
        assertEquals(
            emptyMap<String, String>(),
            descriptor(
                extra = listOf(CatalogExtra(name = "skip", defaultValue = "0")),
                extraRequired = listOf("skip")
            ).requiredExtraDefaults()
        )
    }

    @Test
    fun `every required extra needs a default Home can send`() {
        val partial = descriptor(
            extra = listOf(
                CatalogExtra(name = "genre", isRequired = true, defaultValue = "Action"),
                CatalogExtra(name = "year", isRequired = true)
            )
        )
        assertTrue(partial.hasRequiredExtraWithoutDefault())
        assertFalse(partial.isHomeRequestEligible())

        val requiredSkip = descriptor(
            extra = listOf(CatalogExtra(name = "skip", isRequired = true, defaultValue = "0"))
        )
        assertTrue(requiredSkip.hasRequiredExtraWithoutDefault())
        assertFalse(requiredSkip.isHomeRequestEligible())
    }

    @Test
    fun `required extra matching does not depend on the device locale`() {
        val previous = Locale.getDefault()
        Locale.setDefault(Locale.forLanguageTag("tr-TR"))
        try {
            val catalog = descriptor(
                extra = listOf(CatalogExtra(name = "filterid", defaultValue = "popular")),
                extraRequired = listOf("FILTERID")
            )
            assertEquals(mapOf("filterid" to "popular"), catalog.requiredExtraDefaults())
            assertTrue(catalog.isHomeRequestEligible())
            assertEquals(
                emptyMap<String, String>(),
                descriptor(
                    extra = listOf(CatalogExtra(name = "skip", defaultValue = "0")),
                    extraRequired = listOf("SKIP")
                ).requiredExtraDefaults()
            )
        } finally {
            Locale.setDefault(previous)
        }
    }

    @Test
    fun `home request eligibility preserves explicit showInHome`() {
        val required = CatalogExtra(name = "genre", isRequired = true)
        assertFalse(descriptor(extra = listOf(required)).isHomeRequestEligible())
        assertTrue(
            descriptor(
                extra = listOf(required),
                showInHome = true,
                hasExplicitShowInHome = true
            ).isHomeRequestEligible()
        )
        assertTrue(
            descriptor(hasExplicitShowInHome = true).isHomeRequestEligible()
        )
        assertFalse(
            descriptor(
                extra = listOf(required),
                hasExplicitShowInHome = true
            ).isHomeRequestEligible()
        )
    }

    @Test
    fun `supportsExtra reads short-form extraSupported`() {
        val catalog = descriptor(extraSupported = listOf("search", "skip"))
        assertTrue(catalog.supportsExtra("skip"))
        assertTrue(catalog.supportsExtra("SKIP"))
        assertFalse(catalog.supportsExtra("genre"))
    }

    @Test
    fun `supportsExtra reads short-form extraRequired`() {
        val catalog = descriptor(extraRequired = listOf("search"))
        assertTrue(catalog.supportsExtra("search"))
        assertFalse(catalog.supportsExtra("skip"))
    }

    @Test
    fun `required extra visibility reads short-form extraRequired`() {
        val catalog = descriptor(extraRequired = listOf("genre"))
        assertTrue(catalog.hasRequiredExtraWithoutDefault())
    }

    @Test
    fun `required extra defaults match trimmed names without case`() {
        val catalog = descriptor(
            extra = listOf(CatalogExtra(name = " Genre ", isRequired = true, defaultValue = "action")),
            extraRequired = listOf("  GENRE  ")
        )
        assertFalse(catalog.hasRequiredExtraWithoutDefault())
        assertFalse(descriptor(extraRequired = listOf(" ")).hasRequiredExtraWithoutDefault())
    }

    @Test
    fun `search-only detection reads short-form extraRequired`() {
        val catalog = descriptor(extraRequired = listOf("search"))
        assertTrue(catalog.isSearchOnlyCatalog())
        assertTrue(descriptor(extraRequired = listOf(" Search ")).isSearchOnlyCatalog())
    }

    @Test
    fun `skipStep prefers pageSize`() {
        val catalog = descriptor(pageSize = 20)
        assertEquals(20, catalog.skipStep())
    }

    @Test
    fun `skipStep infers step from skip options`() {
        val catalog = descriptor(
            extra = listOf(
                CatalogExtra(name = "skip", options = listOf("0", "50", "100", "150"))
            )
        )
        assertEquals(50, catalog.skipStep())
    }

    @Test
    fun `skipStep falls back to default when no pageSize or options`() {
        val catalog = descriptor()
        assertEquals(100, catalog.skipStep())
    }

    private fun descriptor(
        extra: List<CatalogExtra> = emptyList(),
        pageSize: Int? = null,
        extraSupported: List<String> = emptyList(),
        extraRequired: List<String> = emptyList(),
        showInHome: Boolean = false,
        hasExplicitShowInHome: Boolean = false
    ): CatalogDescriptor {
        return CatalogDescriptor(
            type = ContentType.MOVIE,
            id = "top",
            name = "Top",
            extra = extra,
            pageSize = pageSize,
            extraSupported = extraSupported,
            extraRequired = extraRequired,
            showInHome = showInHome,
            hasExplicitShowInHome = hasExplicitShowInHome
        )
    }
}
