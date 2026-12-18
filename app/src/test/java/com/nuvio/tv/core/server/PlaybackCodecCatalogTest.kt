package com.nuvio.tv.core.server

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlaybackCodecCatalogTest {

    private fun catalog(
        label: String?,
        profiles: List<String> = emptyList(),
        hints: List<String> = emptyList()
    ) = PlaybackCodecCatalog.catalogCodec(label, profiles, hints)

    @Test
    fun dtsXMapping() {
        assertEquals("DTS-X", catalog("DTS:X"))
        assertEquals("DTS-X", catalog("audio/vnd.dts.uhd"))
        assertEquals("DTS-X", catalog("DTS", profiles = listOf("DTS:X")))
        // Core DTS decode of a DTS:X master, identified by the filename.
        assertEquals("DTS-X", catalog("DTS", hints = listOf("Movie.1993.2160p.DTS-X.5.1.mkv")))
    }

    @Test
    fun dtsHdMaMapping() {
        assertEquals("DTS-HD MA", catalog("DTS-HD"))
        assertEquals("DTS-HD MA", catalog("dts-hd"))
        assertEquals("DTS-HD MA", catalog("DTS-HD MA"))
        assertEquals("DTS-HD MA", catalog(null, profiles = listOf("DTS-HD MA")))
        // An undecorated plain DTS core stays core.
        assertEquals("DTS", catalog("DTS"))
        assertEquals("DTS", catalog("dts"))
        assertEquals("DTS", catalog("DTS Express"))
    }

    @Test
    fun atmosMapping() {
        assertEquals("Atmos", catalog("E-AC-3-JOC"))
        assertEquals("Atmos", catalog("eac3-joc"))
        assertEquals("Atmos", catalog("TrueHD", profiles = listOf("Atmos")))
        assertEquals("Atmos", catalog("E-AC-3", hints = listOf("Show S01E01 DD.Atmos.mkv")))
        assertEquals("Atmos", catalog("TrueHD", hints = listOf("Movie TrueHD.Atmos.7.1.mkv")))
        // Without an Atmos signal the plain cores keep their catalog entry.
        assertEquals("EAC3", catalog("E-AC-3"))
        assertEquals("TrueHD", catalog("TrueHD"))
    }

    @Test
    fun dolbyAndPcmMapping() {
        assertEquals("AC3", catalog("AC-3"))
        assertEquals("AC3", catalog("ac3"))
        assertEquals("EAC3", catalog("audio/eac3"))
        assertEquals("PCM", catalog("PCM"))
        assertEquals("PCM", catalog("pcm_s24le"))
    }

    @Test
    fun nonCatalogCodecsReturnNull() {
        assertNull(catalog("AAC"))
        assertNull(catalog("Opus"))
        assertNull(catalog("AC-4"))
        assertNull(catalog(null))
        assertNull(catalog(""))
    }

    @Test
    fun dtsHintDoesNotFireOnAdjacentText() {
        // "DTS 5.1" in a release name is not a DTS:X claim.
        assertEquals("DTS", catalog("DTS", hints = listOf("Show DTS 5.1 1080p.mkv")))
        assertEquals("DTS-X", catalog("DTS", hints = listOf("Show DTS-X 5.1 1080p.mkv")))
        assertEquals("DTS-X", catalog("DTS", hints = listOf("Show DTS.X 5.1 1080p.mkv")))
    }
}
