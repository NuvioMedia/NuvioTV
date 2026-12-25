package com.nuvio.tv.ui.screens.player

import androidx.media3.common.C
import com.nuvio.tv.core.player.AudioPassthroughPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Forced passthrough pins the receiver bitstream set and respects Manual policy blocks. */
class ForcedPassthroughCapabilitiesTest {

    @Test
    fun `pins the receiver bitstream set plus 16 bit pcm`() {
        val encodings = ForcedPassthroughCapabilities.encodingsFor().toList()

        assertTrue(encodings.contains(C.ENCODING_PCM_16BIT))
        assertTrue(encodings.contains(C.ENCODING_AC3))
        assertTrue(encodings.contains(C.ENCODING_E_AC3))
        assertTrue(encodings.contains(C.ENCODING_E_AC3_JOC))
        assertTrue(encodings.contains(C.ENCODING_DTS))
        assertTrue(encodings.contains(C.ENCODING_DTS_HD))
        assertTrue(encodings.contains(C.ENCODING_DOLBY_TRUEHD))
        assertEquals(7, encodings.size)
        assertFalse(encodings.contains(C.ENCODING_AC4))
    }

    @Test
    fun `omits formats blocked by manual passthrough policy`() {
        val policy = AudioPassthroughPolicy(
            allowAc3 = true,
            allowEac3 = false,
            allowTrueHd = true,
            allowDts = true,
            allowDtsHd = false
        )
        val encodings = ForcedPassthroughCapabilities.encodingsFor(policy).toList()

        assertTrue(encodings.contains(C.ENCODING_PCM_16BIT))
        assertTrue(encodings.contains(C.ENCODING_AC3))
        assertFalse(encodings.contains(C.ENCODING_E_AC3))
        assertFalse(encodings.contains(C.ENCODING_E_AC3_JOC))
        assertTrue(encodings.contains(C.ENCODING_DTS))
        assertFalse(encodings.contains(C.ENCODING_DTS_HD))
        assertTrue(encodings.contains(C.ENCODING_DOLBY_TRUEHD))
        assertEquals(4, encodings.size)
    }
}
