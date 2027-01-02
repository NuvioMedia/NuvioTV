package com.nuvio.tv.ui.screens.player

import com.nuvio.tv.domain.model.MetaCastMember
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PauseCastMergeTest {

    @Test
    fun `a director who also acts gets one entry with both roles`() {
        val merged = mergePauseCast(
            listOf(
                MetaCastMember(name = "Olivia Wilde", character = "Director", tmdbId = 59174),
                MetaCastMember(name = "Seth Rogen", character = "Joe", tmdbId = 19274),
                MetaCastMember(name = "Olivia Wilde", character = "Angela", photo = "wilde.jpg", tmdbId = 59174)
            )
        )

        assertEquals(listOf("Olivia Wilde", "Seth Rogen"), merged.map { it.name })
        assertEquals("Director / Angela", merged[0].character)
        assertEquals("wilde.jpg", merged[0].photo)
    }

    @Test
    fun `people without a TMDB id are matched by name`() {
        val merged = mergePauseCast(
            listOf(
                MetaCastMember(name = "Jane Doe", character = "Director"),
                MetaCastMember(name = " jane doe ", character = "Writer")
            )
        )

        assertEquals(1, merged.size)
        assertEquals("Director / Writer", merged[0].character)
    }

    @Test
    fun `different people and repeated roles are left alone`() {
        val merged = mergePauseCast(
            listOf(
                MetaCastMember(name = "A", character = "Director", tmdbId = 1),
                MetaCastMember(name = "A", character = "director", tmdbId = 1),
                MetaCastMember(name = "B", tmdbId = 2)
            )
        )

        assertEquals(listOf("A", "B"), merged.map { it.name })
        assertEquals("Director", merged[0].character)
        assertNull(merged[1].character)
    }
}
