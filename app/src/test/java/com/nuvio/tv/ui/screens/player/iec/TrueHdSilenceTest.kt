package com.nuvio.tv.ui.screens.player.iec

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TrueHdSilenceTest {

    @Test
    fun allEighteenProfiles_buildValidMajorAndMinorAusAndPackCleanly() {
        val rates = listOf(
            0 to 40,   // 48 kHz
            1 to 80,   // 96 kHz
            2 to 160,  // 192 kHz
            8 to 40,   // 44.1 kHz
            9 to 80,   // 88.2 kHz
            10 to 160  // 176.4 kHz
        )
        val expectedSubInfo = mapOf(
            TrueHdSilence.Layout.STEREO to 0x14,
            TrueHdSilence.Layout.SURROUND_51 to 0x3C,
            TrueHdSilence.Layout.SURROUND_71 to 0x7C
        )

        for ((rb, expectedSamples) in rates) {
            for (layout in TrueHdSilence.Layout.entries) {
                val profile = TrueHdSilence.profileFor(rb, layout)
                assertEquals(rb, profile.ratebits)
                assertEquals(layout, profile.layout)
                assertEquals(expectedSamples, profile.auSamples)

                val maj = profile.majorTemplate
                val min = profile.minorTemplate
                assertTrue("rb=$rb layout=$layout major sync", TrueHdMatPacker.isMajorSync(maj, 0))
                assertEquals(maj.size, TrueHdMatPacker.trueHdAccessUnitSize(maj, 0))
                assertEquals(min.size, TrueHdMatPacker.trueHdAccessUnitSize(min, 0))
                assertEquals((rb shl 4).toByte(), maj[8])
                // Major sync signature 0xB752 sits at bytes 12..13 of the AU.
                assertEquals(0xB7.toByte(), maj[12])
                assertEquals(0x52.toByte(), maj[13])
                // num_substreams (top nibble of byte 20) & substream_info (byte 21).
                assertEquals(layout.substreamCount, (maj[20].toInt() and 0xFF) ushr 4)
                assertEquals(expectedSubInfo[layout]!!.toByte(), maj[21])

                // Verify TrueHdMatPacker accepts the generated AUs and produces valid MAT frames.
                val feeder = TrueHdSilenceFeeder(rb, layout)
                val f0 = feeder.nextFrame()
                val f1 = feeder.nextFrame()
                assertEquals(TrueHdMatPacker.MAT_BUFFER_SIZE, f0.size)
                assertEquals(TrueHdMatPacker.MAT_BUFFER_SIZE, f1.size)
                assertTrue(TrueHdMatPacker.isMajorSync(f0, TrueHdSilenceFeeder.FIRST_MAJOR_SYNC_OFFSET))
                feeder.recycleFrame(f0)
                feeder.recycleFrame(f1)
            }
        }
    }

    @Test
    fun surround71Profile_matchesFfmpegVerifiedVectorsFor48kAnd44k1() {
        // Exact AU 0 and AU 16 bytes verified by decoding 2,000 AUs through FFmpeg's `truehd` decoder.
        val p48 = TrueHdSilence.profileFor(sampleRate = 48_000, channelCount = 8)
        assertEquals(TrueHdSilence.Layout.SURROUND_71, p48.layout)
        val maj48 = p48.majorTemplate.copyOf()
        val min48 = p48.minorTemplate.copyOf()
        assertEquals(120, maj48.size)
        assertEquals(22, min48.size)
        assertEquals(0xA0.toByte(), maj48[0])
        assertEquals(0x1F.toByte(), maj48[30])
        assertEquals(0x12.toByte(), maj48[31])
        // 3rd substream uses 0x31eb (noise_type=1) required for 8-channel 7.1 TrueHD.
        assertEquals(0xF1.toByte(), maj48[92])
        assertEquals(0xEB.toByte(), maj48[93])

        val au16 = TrueHdSilence.patchAccessUnit(p48, 16L, maj48, min48)
        assertEquals(0x00.toByte(), au16[0])
        assertEquals(0x02.toByte(), au16[2])
        assertEquals(0x58.toByte(), au16[3])
        assertEquals(0x8D.toByte(), au16[60])
        assertEquals(0x6A.toByte(), au16[61])
        assertEquals(0x8B.toByte(), au16[90])
        assertEquals(0xFA.toByte(), au16[91])
        assertEquals(0x42.toByte(), au16[118])
        assertEquals(0xA7.toByte(), au16[119])

        val p44 = TrueHdSilence.profileFor(sampleRate = 44_100, channelCount = 8)
        assertEquals(0x80.toByte(), p44.majorTemplate[8])
        assertEquals(0x9C.toByte(), p44.majorTemplate[30])
        assertEquals(0xCD.toByte(), p44.majorTemplate[31])
    }

    @Test
    fun nextFrame_producesGuardPaddedFirstFrameThenFull24AuFramesAcrossWrap() {
        val feeder = TrueHdSilenceFeeder(sampleRate = 48_000, channelCount = 8)
        val dataStart = TrueHdMatPacker.BURST_HEADER_SIZE + TrueHdMatPacker.MAT_START_CODE.size
        val guardEnd = TrueHdSilenceFeeder.FIRST_MAJOR_SYNC_OFFSET
        val middlePos = 30708 + TrueHdMatPacker.BURST_HEADER_SIZE
        val endPos = TrueHdMatPacker.MAT_BUFFER_SIZE - TrueHdMatPacker.MAT_END_CODE.size

        val frame0 = feeder.nextFrame()
        assertEquals(TrueHdMatPacker.MAT_BUFFER_SIZE, frame0.size)
        assertArrayEquals(
            TrueHdMatPacker.MAT_START_CODE,
            frame0.copyOfRange(TrueHdMatPacker.BURST_HEADER_SIZE, dataStart)
        )
        assertArrayEquals(
            TrueHdMatPacker.MAT_MIDDLE_CODE,
            frame0.copyOfRange(middlePos, middlePos + TrueHdMatPacker.MAT_MIDDLE_CODE.size)
        )
        assertArrayEquals(
            TrueHdMatPacker.MAT_END_CODE,
            frame0.copyOfRange(endPos, TrueHdMatPacker.MAT_BUFFER_SIZE)
        )

        // Frame 0 leads with 5120 bytes of pure MAT zero padding (exceeds max 4094-byte TrueHD AU)
        // so a truncated content AU cannot swallow the first Major Sync AU at FIRST_MAJOR_SYNC_OFFSET.
        assertTrue(
            "leading guard before first Major Sync must be all zeros",
            frame0.copyOfRange(dataStart, guardEnd).all { it == 0.toByte() }
        )
        assertTrue("first Major Sync sits right after guard pad", TrueHdMatPacker.isMajorSync(frame0, guardEnd))
        val secondHalfStart = middlePos + TrueHdMatPacker.MAT_MIDDLE_CODE.size
        assertTrue(
            "second half of MAT frame must carry spaced silence AUs",
            frame0.copyOfRange(secondHalfStart, endPos).any { it != 0.toByte() }
        )

        // Frame 1 resumes normal alignment at byte 28 (AU 22 = +22*40 = +880 samples after AU 0).
        val frame1 = feeder.nextFrame()
        val t0 = readU16Be(frame0, guardEnd + 2)
        var prevTiming = readU16Be(frame1, dataStart + 2)
        assertEquals((t0 + 22 * 40) and 0xFFFF, prevTiming)
        feeder.recycleFrame(frame0)
        feeder.recycleFrame(frame1)

        // Subsequent frames advance cleanly by 24*40 = 960 samples across 65536 wraparound.
        repeat(75) { idx ->
            val frame = feeder.nextFrame()
            val timing = readU16Be(frame, dataStart + 2)
            assertEquals(
                "frame ${idx + 2} must advance input_timing by 24*40=960 samples mod 65536",
                (prevTiming + 24 * 40) and 0xFFFF,
                timing
            )
            prevTiming = timing
            feeder.recycleFrame(frame)
        }
    }

    @Test
    fun nextFrame_96kHzAdvancesTimingBy80SamplesPerAuAcrossWrap() {
        val feeder = TrueHdSilenceFeeder(sampleRate = 96_000, channelCount = 8)
        val dataStart = TrueHdMatPacker.BURST_HEADER_SIZE + TrueHdMatPacker.MAT_START_CODE.size
        val guardEnd = TrueHdSilenceFeeder.FIRST_MAJOR_SYNC_OFFSET

        val f0 = feeder.nextFrame()
        val f1 = feeder.nextFrame()
        assertTrue(TrueHdMatPacker.isMajorSync(f0, guardEnd))
        assertEquals(0x10.toByte(), f0[guardEnd + 8]) // ratebits=1 (96 kHz)
        val t0 = readU16Be(f0, guardEnd + 2)
        var prevTiming = readU16Be(f1, dataStart + 2)
        assertEquals((t0 + 22 * 80) and 0xFFFF, prevTiming)
        feeder.recycleFrame(f0)
        feeder.recycleFrame(f1)

        repeat(40) { idx ->
            val frame = feeder.nextFrame()
            val timing = readU16Be(frame, dataStart + 2)
            assertEquals(
                "96k frame ${idx + 2} advances by 24*80=1920 samples mod 65536",
                (prevTiming + 24 * 80) and 0xFFFF,
                timing
            )
            prevTiming = timing
            feeder.recycleFrame(frame)
        }
    }

    @Test
    fun resetToMajorSync_reappliesGuardPadAndMajorSyncWithoutRewindingTiming() {
        val feeder = TrueHdSilenceFeeder(sampleRate = 48_000, channelCount = 6)
        val dataStart = TrueHdMatPacker.BURST_HEADER_SIZE + TrueHdMatPacker.MAT_START_CODE.size
        val guardEnd = TrueHdSilenceFeeder.FIRST_MAJOR_SYNC_OFFSET

        val f0 = feeder.nextFrame() // AUs 0..21 (starts with guard + Major Sync AU 0)
        val f1 = feeder.nextFrame() // AUs 22..45 (starts at byte 28 on non-major AU 22)
        assertTrue(TrueHdMatPacker.isMajorSync(f0, guardEnd))
        assertFalse(TrueHdMatPacker.isMajorSync(f1, dataStart))
        val timingBeforeReset = readU16Be(f1, dataStart + 2)

        feeder.recycleFrame(f0)
        feeder.recycleFrame(f1)
        feeder.resetToMajorSync()

        val afterReset = feeder.nextFrame()
        assertTrue(
            "post-reset frame must keep leading zero guard",
            afterReset.copyOfRange(dataStart, guardEnd).all { it == 0.toByte() }
        )
        assertTrue("post-reset frame must begin with Major Sync after guard", TrueHdMatPacker.isMajorSync(afterReset, guardEnd))
        val timingAfterReset = readU16Be(afterReset, guardEnd + 2)
        assertNotEquals(timingBeforeReset, timingAfterReset)
        val delta = (timingAfterReset - timingBeforeReset) and 0xFFFF
        assertTrue("timing advanced forward after reset, delta=$delta", delta in 960..4096)
    }

    @Test
    fun copyFromFirstMajor_zeroesLeadingSplitTailAndMinorAusForMatAndIecBurst() {
        val dataStart = TrueHdMatPacker.BURST_HEADER_SIZE + TrueHdMatPacker.MAT_START_CODE.size
        val middlePos = 30708 + TrueHdMatPacker.BURST_HEADER_SIZE
        val endPos = TrueHdMatPacker.MAT_BUFFER_SIZE - TrueHdMatPacker.MAT_END_CODE.size
        val majorOffset = dataStart + 2560

        val majorAu = TrueHdSilence.profileFor(48_000, 8).majorTemplate
        val packer = TrueHdMatPacker()
        packer.reset(leadingPaddingBytes = majorOffset)
        packer.packAccessUnit(majorAu)
        packer.finish()
        val packet = packer.pollPacket()!!
        val raw = packet.bytes
        // A sync-like sequence inside a split tail must not override the actual AU boundary.
        majorAu.copyInto(raw, dataStart)
        for (i in dataStart + 500 until dataStart + 540) raw[i] = 0x3C
        raw[majorOffset + 2560] = 0x77

        val sanitizedMat = ByteArray(TrueHdMatPacker.MAT_BUFFER_SIZE)
        assertTrue(packet.copyFromFirstMajor(sanitizedMat))
        assertArrayEquals(
            TrueHdMatPacker.MAT_START_CODE,
            sanitizedMat.copyOfRange(TrueHdMatPacker.BURST_HEADER_SIZE, dataStart)
        )
        assertTrue(sanitizedMat.copyOfRange(dataStart, majorOffset).all { it == 0.toByte() })
        assertArrayEquals(majorAu, sanitizedMat.copyOfRange(majorOffset, majorOffset + majorAu.size))
        assertEquals(0x77.toByte(), sanitizedMat[majorOffset + 2560])

        val iec = Iec61937Packer.packTrueHdInPlace(raw)
        val sanitizedIec = ByteArray(TrueHdMatPacker.MAT_BUFFER_SIZE)
        assertTrue(packet.copyFromFirstMajor(sanitizedIec))
        assertArrayEquals(iec.copyOfRange(0, dataStart), sanitizedIec.copyOfRange(0, dataStart))
        assertArrayEquals(
            iec.copyOfRange(middlePos, middlePos + TrueHdMatPacker.MAT_MIDDLE_CODE.size),
            sanitizedIec.copyOfRange(middlePos, middlePos + TrueHdMatPacker.MAT_MIDDLE_CODE.size)
        )
        assertArrayEquals(
            iec.copyOfRange(endPos, TrueHdMatPacker.MAT_BUFFER_SIZE),
            sanitizedIec.copyOfRange(endPos, TrueHdMatPacker.MAT_BUFFER_SIZE)
        )
        assertTrue(sanitizedIec.copyOfRange(dataStart, majorOffset).all { it == 0.toByte() })
        assertArrayEquals(
            iec.copyOfRange(majorOffset, majorOffset + majorAu.size),
            sanitizedIec.copyOfRange(majorOffset, majorOffset + majorAu.size)
        )
    }

    @Test
    fun copyFromFirstMajor_handlesMajorSyncStraddlingMiddleCodeAndNoMajorSyncFrame() {
        val dataStart = TrueHdMatPacker.BURST_HEADER_SIZE + TrueHdMatPacker.MAT_START_CODE.size
        val middlePos = 30708 + TrueHdMatPacker.BURST_HEADER_SIZE
        val secondStart = middlePos + TrueHdMatPacker.MAT_MIDDLE_CODE.size
        val endPos = TrueHdMatPacker.MAT_BUFFER_SIZE - TrueHdMatPacker.MAT_END_CODE.size

        val packer = TrueHdMatPacker()
        packer.reset(leadingPaddingBytes = middlePos - 4)
        val majorAu = TrueHdSilence.profileFor(48_000, 8).majorTemplate
        packer.packAccessUnit(majorAu)
        packer.finish()
        val straddle = packer.pollPacket()!!
        straddle.bytes[dataStart] = 0x55

        val outStraddle = ByteArray(TrueHdMatPacker.MAT_BUFFER_SIZE)
        assertTrue(straddle.copyFromFirstMajor(outStraddle))
        assertTrue(outStraddle.copyOfRange(dataStart, middlePos - 4).all { it == 0.toByte() })
        assertArrayEquals(majorAu.copyOfRange(0, 4), outStraddle.copyOfRange(middlePos - 4, middlePos))
        assertArrayEquals(
            TrueHdMatPacker.MAT_MIDDLE_CODE,
            outStraddle.copyOfRange(middlePos, secondStart)
        )
        assertArrayEquals(
            majorAu.copyOfRange(4, majorAu.size),
            outStraddle.copyOfRange(secondStart, secondStart + majorAu.size - 4)
        )

        packer.reset()
        repeat(48) { packer.packAccessUnit(TrueHdMatPackerTest.trueHdAu(it * 40, major = it == 0)) }
        packer.finish()
        packer.pollPacket()
        val noMajor = packer.pollPacket()!!
        val outNoMajor = ByteArray(TrueHdMatPacker.MAT_BUFFER_SIZE)
        assertFalse(noMajor.copyFromFirstMajor(outNoMajor))
        assertArrayEquals(TrueHdMatPacker.paddingOnlyFrame(), outNoMajor)
        assertArrayEquals(
            TrueHdMatPacker.MAT_END_CODE,
            outNoMajor.copyOfRange(endPos, TrueHdMatPacker.MAT_BUFFER_SIZE)
        )
    }

    private fun readU16Be(data: ByteArray, offset: Int): Int =
        ((data[offset].toInt() and 0xFF) shl 8) or (data[offset + 1].toInt() and 0xFF)
}
