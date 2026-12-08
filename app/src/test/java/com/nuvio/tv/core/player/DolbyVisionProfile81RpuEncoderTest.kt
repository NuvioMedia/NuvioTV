package com.nuvio.tv.core.player

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DolbyVisionProfile81RpuEncoderTest {

    private val controlL1 = DolbyVisionL1(minPq = 0, maxPq = 3079, avgPq = 1500)
    private val controlL6 = DolbyVisionL6(1000, 50, 1000, 400)

    private fun unescape(nal: ByteArray): ByteArray {
        val out = ArrayList<Byte>()
        var zeros = 0
        for (i in 2 until nal.size) {
            val b = nal[i].toInt() and 0xFF
            if (zeros >= 2 && b == 3) {
                zeros = 0
                continue
            }
            out += b.toByte()
            zeros = if (b == 0) zeros + 1 else 0
        }
        return out.toByteArray()
    }

    private fun crcOf(payload: ByteArray): Long {
        val crcBytes = payload.copyOfRange(payload.size - 5, payload.size - 1)
        return crcBytes.fold(0L) { acc, b -> (acc shl 8) or (b.toLong() and 0xFF) }
    }

    @Test
    fun `control vector matches dolby_vision 3_3_2 without scene refresh`() {
        val nal = DolbyVisionProfile81RpuEncoder().encode(controlL1, controlL6, 62, 3079, sceneRefresh = false)
        assertEquals(147, nal.size)
        assertEquals(0xf93441f6L, crcOf(unescape(nal)))
    }

    @Test
    fun `control vector matches dolby_vision 3_3_2 with scene refresh`() {
        val nal = DolbyVisionProfile81RpuEncoder().encode(controlL1, controlL6, 62, 3079, sceneRefresh = true)
        assertEquals(146, nal.size)
        assertEquals(0x31268220L, crcOf(unescape(nal)))
    }

    @Test
    fun `RPU is 135 bytes before emulation prevention with header prefix and stop byte`() {
        val nal = DolbyVisionProfile81RpuEncoder().encode(controlL1, controlL6, 62, 3079, sceneRefresh = true)
        assertEquals(0x7C, nal[0].toInt() and 0xFF)
        assertEquals(0x01, nal[1].toInt() and 0xFF)
        val payload = unescape(nal)
        assertEquals(135, payload.size + 2)
        assertEquals(0x19, payload[0].toInt() and 0xFF)
        assertEquals(0x80, payload.last().toInt() and 0xFF)
        val computed = DolbyVisionProfile81RpuEncoder.crc32Mpeg2(payload, 1, payload.size - 6)
        assertEquals(computed, crcOf(payload))
    }

    @Test
    fun `output never contains a start code emulation`() {
        val encoder = DolbyVisionProfile81RpuEncoder()
        for (maxPq in listOf(2081, 3079, 4095)) {
            val nal = encoder.encode(DolbyVisionL1(0, maxPq, 819), DolbyVisionL6(0, 0, 0, 0), 0, maxPq, true)
            for (i in 2 until nal.size) {
                val emulation = nal[i - 2].toInt() == 0 && nal[i - 1].toInt() == 0 && (nal[i].toInt() and 0xFF) <= 2
                assertFalse("Start code emulation at $i", emulation)
            }
        }
    }

    @Test
    fun `L1 L5 and L6 extension blocks carry the requested values`() {
        val l1 = DolbyVisionL1(0, 3388, 1234)
        val l6 = DolbyVisionL6(4000, 50, 1500, 400)
        val payload = unescape(DolbyVisionProfile81RpuEncoder().encode(l1, l6, 62, 3696, sceneRefresh = true))
        val reader = BoundedBitReader(payload, 0, payload.size)
        reader.skipBits(8 + 60 + 227) // prefix, header, mapping
        assertEquals(0, reader.readUe())
        assertEquals(0, reader.readUe())
        assertEquals(1, reader.readUe()) // scene_refresh_flag
        reader.skipBits(9 * 16 + 3 * 32 + 9 * 16 + 80 + 11)
        assertEquals(62, reader.readBits(12))
        assertEquals(3696, reader.readBits(12))
        assertEquals(42, reader.readBits(10))
        assertEquals(3, reader.readUe()) // num_ext_blocks
        while (reader.bitsLeft() % 8 != 0L) assertFalse(reader.readBit())
        assertEquals(5, reader.readUe())
        assertEquals(1, reader.readBits(8))
        assertEquals(0, reader.readBits(12))
        assertEquals(3388, reader.readBits(12))
        assertEquals(1234, reader.readBits(12))
        assertEquals(0, reader.readBits(4))
        assertEquals(7, reader.readUe())
        assertEquals(5, reader.readBits(8))
        repeat(4) { assertEquals(0, reader.readBits(13)) }
        assertEquals(0, reader.readBits(4))
        assertEquals(8, reader.readUe())
        assertEquals(6, reader.readBits(8))
        assertEquals(4000, reader.readBits(16))
        assertEquals(50, reader.readBits(16))
        assertEquals(1500, reader.readBits(16))
        assertEquals(400, reader.readBits(16))
    }

    @Test
    fun `reusable buffer encoding matches allocating encoding`() {
        val encoder = DolbyVisionProfile81RpuEncoder()
        val a = encoder.encode(controlL1, controlL6, 62, 3079, true)
        val length = encoder.encodeInto(DolbyVisionL1(0, 4095, 4000), DolbyVisionL6(10_000, 0, 10_000, 10_000), 0, 4095, false)
        assertTrue(length in 140..160)
        val lengthAgain = encoder.encodeInto(controlL1, controlL6, 62, 3079, true)
        assertArrayEquals(a, encoder.buffer().copyOf(lengthAgain))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `out of range PQ values are rejected`() {
        DolbyVisionProfile81RpuEncoder().encode(DolbyVisionL1(0, 4096, 100), controlL6, 62, 3079, true)
    }
}
