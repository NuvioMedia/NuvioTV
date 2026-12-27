package com.nuvio.tv.data.mapper

import com.nuvio.tv.data.remote.dto.CatalogResponseDto
import com.squareup.moshi.Moshi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CatalogMapperTest {

    private val adapter = Moshi.Builder().build().adapter(CatalogResponseDto::class.java)

    @Test
    fun `catalog item maps localized certification, status, and language`() {
        val items = parse(
            """
            {
              "metas": [
                {
                  "id": "tt0926084",
                  "type": "movie",
                  "name": "Harry Potter and the Deathly Hallows: Part 1",
                  "status": "Released",
                  "ageRating": "+10",
                  "language": " en ",
                  "app_extras": {
                    "certificationLocal": "+10",
                    "certification": "10",
                    "ignoredExtra": { "nested": [1, 2, 3] }
                  }
                }
              ]
            }
            """.trimIndent()
        )

        assertEquals(1, items.size)
        val preview = items.single()
        assertEquals("Released", preview.status)
        assertEquals("+10", preview.ageRating)
        assertEquals("en", preview.language)
    }

    @Test
    fun `catalog item falls back from certificationLocal to certification to top-level ageRating`() {
        val items = parse(
            """
            {
              "metas": [
                {
                  "id": "m1",
                  "type": "movie",
                  "name": "Local wins",
                  "ageRating": "12",
                  "app_extras": { "certificationLocal": " +10 ", "certification": "PG-13" }
                },
                {
                  "id": "m2",
                  "type": "movie",
                  "name": "Cert fallback",
                  "ageRating": "12",
                  "app_extras": { "certificationLocal": " ", "certification": " PG-13 " }
                },
                {
                  "id": "m3",
                  "type": "movie",
                  "name": "Top level fallback",
                  "ageRating": " +12 ",
                  "language": "   "
                },
                {
                  "id": "m4",
                  "type": "movie",
                  "name": "Unrated"
                }
              ]
            }
            """.trimIndent()
        )

        assertEquals(listOf("+10", "PG-13", "+12", null), items.map { it.ageRating })
        assertNull(items[2].language)
        assertNull(items[3].language)
    }

    private fun parse(json: String) = requireNotNull(adapter.fromJson(json))
        .metas
        .mapNotNull { it?.toDomainOrNull(catalogType = "movie") }
}
