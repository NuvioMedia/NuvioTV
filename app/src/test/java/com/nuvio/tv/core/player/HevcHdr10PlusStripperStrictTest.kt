package com.nuvio.tv.core.player

import com.nuvio.tv.core.player.Dv81TestBitstreams.St2094Window
import com.nuvio.tv.core.player.Dv81TestBitstreams.annexB
import com.nuvio.tv.core.player.Dv81TestBitstreams.captionMessage
import com.nuvio.tv.core.player.Dv81TestBitstreams.lengthDelimited
import com.nuvio.tv.core.player.Dv81TestBitstreams.nal
import com.nuvio.tv.core.player.Dv81TestBitstreams.prefixSeiNal
import com.nuvio.tv.core.player.Dv81TestBitstreams.seiMessage
import com.nuvio.tv.core.player.Dv81TestBitstreams.seiRbsp
import com.nuvio.tv.core.player.Dv81TestBitstreams.spsNal
import com.nuvio.tv.core.player.Dv81TestBitstreams.st2094Message
import com.nuvio.tv.core.player.Dv81TestBitstreams.st2094Payload
import com.nuvio.tv.core.player.Dv81TestBitstreams.suffixSeiNal
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HevcHdr10PlusStripperStrictTest {

    private val st = st2094Message(
        st2094Payload(
            St2094Window(
                maxScl = intArrayOf(4000, 3000, 2000),
                averageMaxRgb = 500,
                percentages = intArrayOf(1, 50, 99),
                percentiles = intArrayOf(10, 500, 4000)
            )
        )
    )

    private fun filter(nal: ByteArray): Pair<Int, ByteArray> {
        val rbsp = ByteArray(nal.size)
        val out = ByteArray(HevcHdr10PlusStripper.strictFilterOutputCapacity(nal.size))
        val result = HevcHdr10PlusStripper.filterSeiNalStrictInto(nal, 0, nal.size, rbsp, out)
        return result to out.copyOf(maxOf(result, 0))
    }

    @Test
    fun `SEI with only ST 2094-40 is dropped`() {
        assertEquals(HevcHdr10PlusStripper.STRICT_FILTER_DROP, filter(prefixSeiNal(st)).first)
        assertEquals(HevcHdr10PlusStripper.STRICT_FILTER_DROP, filter(prefixSeiNal(st, st)).first)
    }

    @Test
    fun `SEI without ST 2094-40 is kept verbatim`() {
        assertEquals(HevcHdr10PlusStripper.STRICT_FILTER_KEEP, filter(prefixSeiNal(captionMessage())).first)
    }

    @Test
    fun `captions before and after ST 2094-40 are preserved in a prefix and a suffix SEI`() {
        val before = captionMessage(0x21)
        val after = captionMessage(0x42)
        for (sei in listOf(prefixSeiNal(before, st, after), suffixSeiNal(before, st, after))) {
            val (result, filtered) = filter(sei)
            assertTrue(result > 0)
            val expected = nal((sei[0].toInt() ushr 1) and 0x3F, seiRbsp(before, after))
            assertArrayEquals(expected, filtered)
        }
    }

    @Test
    fun `malformed envelope is reported`() {
        val truncated = nal(39, st + byteArrayOf(0x05, 0x40, 0x01))
        assertEquals(HevcHdr10PlusStripper.STRICT_FILTER_MALFORMED, filter(truncated).first)
    }

    @Test
    fun `re-escaping from the RBSP payload start may grow the NAL and stays valid`() {
        // A kept message full of zeros that only needs escaping once ST 2094-40 is gone.
        val zeros = seiMessage(5, ByteArray(40))
        val sei = prefixSeiNal(st, zeros)
        val (result, filtered) = filter(sei)
        assertTrue(result > 0)
        assertTrue(filtered.size <= HevcHdr10PlusStripper.strictFilterOutputCapacity(sei.size))
        assertArrayEquals(nal(39, seiRbsp(zeros)), filtered)
        for (i in 4 until filtered.size) {
            val emulation = filtered[i - 2].toInt() == 0 && filtered[i - 1].toInt() == 0 &&
                (filtered[i].toInt() and 0xFF) <= 2
            assertTrue("emulation at $i", !emulation)
        }
    }

    @Test
    fun `enhancement layer SEI is never touched`() {
        assertEquals(HevcHdr10PlusStripper.STRICT_FILTER_KEEP, filter(prefixSeiNal(st, layerId = 1)).first)
    }

    @Test
    fun `strict filter keeps a non-4 application identifier that the legacy filter strips`() {
        val samsungOther = st2094Message(st2094Payload(St2094Window(), applicationIdentifier = 5))
        val sei = prefixSeiNal(samsungOther)
        assertEquals(HevcHdr10PlusStripper.STRICT_FILTER_KEEP, filter(sei).first)
        // Legacy 5-byte filter (Off / strip_hdr10plus_sei) is unchanged and still strips it.
        val idr = nal(19, byteArrayOf(0x11, 0x22, 0x33))
        val legacy = HevcHdr10PlusStripper.stripHdr10PlusLengthDelimited(lengthDelimited(sei, idr), lengthDelimited(sei, idr).size, 4)
        assertArrayEquals(lengthDelimited(idr), legacy)
    }

    @Test
    fun `hvcC Annex-B cleanup removes only ST 2094-40 and keeps every other NAL and message`() {
        val vps = nal(32, byteArrayOf(0x0C, 0x01, 0xFF.toByte(), 0xFF.toByte()))
        val sps = spsNal()
        val pps = nal(34, byteArrayOf(0xC1.toByte(), 0x72, 0xB4.toByte()))
        val captions = captionMessage(0x33)
        val csd = annexB(vps, sps, pps, prefixSeiNal(captions, st), prefixSeiNal(st))
        val cleaned = HevcHdr10PlusStripper.stripSt2094_40AnnexBStrict(csd)
        assertNotNull(cleaned)
        assertArrayEquals(annexB(vps, sps, pps, prefixSeiNal(captions)), cleaned)
        assertNull(HevcHdr10PlusStripper.stripSt2094_40AnnexBStrict(annexB(vps, sps, pps)))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `hvcC Annex-B cleanup rejects a malformed SEI envelope`() {
        HevcHdr10PlusStripper.stripSt2094_40AnnexBStrict(annexB(nal(39, st + byteArrayOf(0x05, 0x40, 0x01))))
    }
}
