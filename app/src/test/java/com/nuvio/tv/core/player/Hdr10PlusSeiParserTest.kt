package com.nuvio.tv.core.player

import com.nuvio.tv.core.player.Dv81TestBitstreams.St2094Window
import com.nuvio.tv.core.player.Dv81TestBitstreams.VECTOR_122_PERCENTAGES
import com.nuvio.tv.core.player.Dv81TestBitstreams.VECTOR_122_PERCENTILES
import com.nuvio.tv.core.player.Dv81TestBitstreams.atcMessage
import com.nuvio.tv.core.player.Dv81TestBitstreams.captionMessage
import com.nuvio.tv.core.player.Dv81TestBitstreams.cllMessage
import com.nuvio.tv.core.player.Dv81TestBitstreams.mdcvMessage
import com.nuvio.tv.core.player.Dv81TestBitstreams.nal
import com.nuvio.tv.core.player.Dv81TestBitstreams.prefixSeiNal
import com.nuvio.tv.core.player.Dv81TestBitstreams.seiMessage
import com.nuvio.tv.core.player.Dv81TestBitstreams.seiRbsp
import com.nuvio.tv.core.player.Dv81TestBitstreams.st2094Message
import com.nuvio.tv.core.player.Dv81TestBitstreams.st2094Payload
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Hdr10PlusSeiParserTest {

    private val window122 = St2094Window(
        maxScl = intArrayOf(70_000, 65_000, 60_000),
        averageMaxRgb = 1_200,
        percentages = VECTOR_122_PERCENTAGES,
        percentiles = VECTOR_122_PERCENTILES,
        fractionBrightPixels = 3,
    )

    private fun scan(nal: ByteArray): Pair<Boolean, SeiEnvelopeScan> {
        val rbsp = ByteArray(nal.size)
        val len = Hdr10PlusSeiParser.unescapeNal(nal, 0, nal.size, rbsp)
        val out = SeiEnvelopeScan()
        return Hdr10PlusSeiParser.scanSeiRbsp(rbsp, len, out) to out
    }

    @Test
    fun `parses a v1 payload with every optional block`() {
        val payload = st2094Payload(
            window122.let {
                St2094Window(it.maxScl, it.averageMaxRgb, it.percentages, it.percentiles, 3, toneMapping = true, colorSaturation = true)
            },
            targetedPeakFlag = true,
            masteringPeakFlag = true,
        )
        val meta = Hdr10PlusSeiParser.parseSt2094_40Payload(payload, 0, payload.size)!!
        assertEquals(1, meta.applicationVersion)
        assertEquals(1, meta.numWindows)
        assertArrayEquals(intArrayOf(70_000, 65_000, 60_000), meta.maxScl)
        assertEquals(1_200, meta.averageMaxRgb)
        assertArrayEquals(VECTOR_122_PERCENTILES, meta.distributionPercentiles)
        assertEquals(3, meta.fractionBrightPixels)
    }

    @Test
    fun `extra windows skip exactly 153 geometry bits and window 0 is used`() {
        for (windows in 2..3) {
            val payload = st2094Payload(window122, numWindows = windows)
            val meta = Hdr10PlusSeiParser.parseSt2094_40Payload(payload, 0, payload.size)
            assertNotNull("windows=$windows", meta)
            assertEquals(windows, meta!!.numWindows)
            assertArrayEquals(VECTOR_122_PERCENTILES, meta.distributionPercentiles)
        }
    }

    @Test
    fun `invalid payloads are rejected`() {
        assertNull(parse(st2094Payload(window122, applicationVersion = 2)))
        assertNull(parse(st2094Payload(window122, numWindows = 0)))
        assertNull(parse(st2094Payload(St2094Window(percentages = intArrayOf(10, 10), percentiles = intArrayOf(1, 2)))))
        assertNull(parse(st2094Payload(St2094Window(percentages = intArrayOf(10, 5), percentiles = intArrayOf(1, 2)))))
        assertNull(parse(st2094Payload(St2094Window(percentages = intArrayOf(101), percentiles = intArrayOf(1)))))
        // Reading past payloadSize.
        assertNull(parse(st2094Payload(window122, truncateBits = 16)))
    }

    @Test
    fun `v0 payload and empty distribution are accepted`() {
        val v0 = parse(st2094Payload(window122, applicationVersion = 0))!!
        assertEquals(0, v0.applicationVersion)
        val empty = parse(st2094Payload(St2094Window(maxScl = intArrayOf(1, 2, 3))))!!
        assertEquals(0, empty.distributionCount)
    }

    @Test
    fun `luminance values saturate at 100000`() {
        val meta = parse(
            st2094Payload(
                St2094Window(
                    maxScl = intArrayOf(131_071, 1, 1),
                    averageMaxRgb = 120_000,
                    percentages = intArrayOf(50),
                    percentiles = intArrayOf(131_071)
                )
            )
        )!!
        assertEquals(100_000, meta.maxScl[0])
        assertEquals(100_000, meta.averageMaxRgb)
        assertEquals(100_000, meta.distributionPercentiles[0])
    }

    private fun parse(payload: ByteArray) = Hdr10PlusSeiParser.parseSt2094_40Payload(payload, 0, payload.size)

    @Test
    fun `payloadType 0xFF 0x05 is 260 and is never mistaken for T35`() {
        val payload = st2094Payload(window122)
        val message = byteArrayOf(0xFF.toByte(), 0x05, payload.size.toByte()) + payload
        val (ok, result) = scan(nal(39, seiRbsp(message)))
        assertTrue(ok)
        assertEquals(1, result.messageCount)
        assertEquals(0, result.st2094MessageCount)
    }

    @Test
    fun `unterminated 0xFF payloadType or payloadSize is malformed`() {
        assertFalse(scan(nal(39, byteArrayOf(0xFF.toByte(), 0xFF.toByte()))).first)
        assertFalse(scan(nal(39, byteArrayOf(0x04, 0xFF.toByte(), 0xFF.toByte()))).first)
    }

    @Test
    fun `emulation prevention inside the SEI header is removed before parsing`() {
        // payloadType 0, payloadSize 0 then payloadType 0, size 3 with an escaped 00 00 03 01 payload.
        val rbspPayload = byteArrayOf(0x00, 0x00, 0x00, 0x03, 0x00, 0x00, 0x01, 0x80.toByte())
        val escaped = Dv81TestBitstreams.escapePayload(rbspPayload)
        assertTrue(escaped.size > rbspPayload.size)
        val (ok, result) = scan(Dv81TestBitstreams.nalHeader(39) + escaped)
        assertTrue(ok)
        assertEquals(2, result.messageCount)
    }

    @Test
    fun `trailing 0x80 00 is rbsp_trailing_bits but payloadType 128 followed by a message is parsed`() {
        val trailing = scan(nal(39, seiRbsp(captionMessage()) + byteArrayOf(0x00, 0x00)))
        assertTrue(trailing.first)
        assertEquals(1, trailing.second.messageCount)

        val type128 = seiMessage(128, byteArrayOf(0x01, 0x02))
        val st = st2094Message(st2094Payload(window122))
        val (ok, result) = scan(nal(39, seiRbsp(type128, st)))
        assertTrue(ok)
        assertEquals(2, result.messageCount)
        assertEquals(1, result.validDynamicCount)

        // 0x80 followed by non-zero junk that is not a valid message.
        assertFalse(scan(nal(39, seiRbsp(captionMessage(), trailing = false) + byteArrayOf(0x80.toByte(), 0x7F))).first)
    }

    @Test
    fun `64 KiB envelope limit accepts a 2309 byte x265 SEI and rejects larger NALs`() {
        val x265Info = seiMessage(5, ByteArray(2309) { (it % 200 + 1).toByte() })
        val (ok, result) = scan(nal(39, seiRbsp(x265Info, st2094Message(st2094Payload(window122)))))
        assertTrue(ok)
        assertNotNull(result.dynamic)

        val rbsp = ByteArray(Hdr10PlusSeiParser.MAX_SEI_NAL_BYTES + 1)
        assertFalse(Hdr10PlusSeiParser.scanSeiRbsp(rbsp, rbsp.size, SeiEnvelopeScan()))
    }

    @Test
    fun `alternative transfer SEI must be PQ and complete`() {
        val st = st2094Message(st2094Payload(window122))
        assertTrue(scan(nal(39, seiRbsp(st, atcMessage(18)))).second.alternativeTransferIncompatible)
        assertFalse(scan(nal(39, seiRbsp(st, atcMessage(16)))).second.alternativeTransferIncompatible)
        assertTrue(scan(nal(39, seiRbsp(st, atcMessage(null)))).second.alternativeTransferIncompatible)
    }

    @Test
    fun `ST 2094-40 followed by a truncated message is malformed`() {
        val st = st2094Message(st2094Payload(window122))
        val truncated = byteArrayOf(0x05, 0x10, 0x01, 0x02)
        val (ok, result) = scan(nal(39, seiRbsp(st, truncated, trailing = false)))
        assertFalse(ok)
        assertTrue(result.malformed)
        assertNull(result.dynamic)
    }

    @Test
    fun `valid ST 2094-40 after an invalid one is still found and every message is walked`() {
        val invalid = st2094Message(st2094Payload(window122, applicationVersion = 3))
        val valid = st2094Message(st2094Payload(window122))
        val (ok, result) = scan(nal(39, seiRbsp(invalid, captionMessage(), valid, mdcvMessage(10_000_000, 50), cllMessage(900, 300))))
        assertTrue(ok)
        assertEquals(5, result.messageCount)
        assertEquals(2, result.st2094MessageCount)
        assertEquals(1, result.invalidDynamicCount)
        assertEquals(1, result.validDynamicCount)
        assertNotNull(result.dynamic)
        assertEquals(Hdr10MasteringDisplayLuminance(10_000_000, 50), result.masteringDisplay)
        assertEquals(Hdr10ContentLightLevel(900, 300), result.contentLightLevel)
    }

    @Test
    fun `different valid ST 2094-40 payloads in one envelope are an invalid payload, not fatal`() {
        val a = st2094Message(st2094Payload(window122))
        val b = st2094Message(st2094Payload(St2094Window(maxScl = intArrayOf(1, 2, 3))))
        val (ok, result) = scan(nal(39, seiRbsp(a, b)))
        assertTrue(ok)
        assertTrue(result.conflictingDynamic)
        assertNull(result.dynamic)

        val (sameOk, same) = scan(nal(39, seiRbsp(a, a)))
        assertTrue(sameOk)
        assertFalse(same.conflictingDynamic)
        assertNotNull(same.dynamic)
    }

    @Test
    fun `Samsung T35 with a different application identifier is not ST 2094-40`() {
        val other = st2094Message(st2094Payload(window122, applicationIdentifier = 5))
        val (ok, result) = scan(prefixSeiNal(other))
        assertTrue(ok)
        assertEquals(0, result.st2094MessageCount)
    }
}
