package com.nuvio.tv.core.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitleFontIdTest {

    @Test
    fun `id comes from the file content and matches the mobile app`() {
        val id = SubtitleFonts.contentId("abc".encodeToByteArray())
        assertEquals("custom-ba7816bf-8f01-8fea-8141-40de5dae2223", id)
        assertTrue(SubtitleFonts.isCustom(id))
        assertTrue(SubtitleFonts.isContentId(id))
        assertFalse(SubtitleFonts.isContentId("custom-0b7c2f1e-5a3d-4c6b-9e8f-1a2b3c4d5e6f"))
    }
}
