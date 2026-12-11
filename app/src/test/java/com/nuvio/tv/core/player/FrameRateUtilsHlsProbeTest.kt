package com.nuvio.tv.core.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests for HLS frame-rate probing in [FrameRateUtils]: playlist parsing,
 * URI resolution, and MPEG-TS PES PTS frame-rate measurement.
 */
class FrameRateUtilsHlsProbeTest {

    // ─────────────────────────────────────────────────────────────────────────
    // isHlsSource
    // ─────────────────────────────────────────────────────────────────────────

    @Test
    fun `isHlsSource detects mime types and extensions`() {
        assertTrue(FrameRateUtils.isHlsSource("https://x/a", mimeType = "application/x-mpegURL"))
        assertTrue(FrameRateUtils.isHlsSource("https://x/a", mimeType = "application/vnd.apple.mpegurl"))
        assertTrue(FrameRateUtils.isHlsSource("https://x/a", mimeType = "audio/x-mpegurl"))
        assertTrue(FrameRateUtils.isHlsSource("https://x/a.m3u8"))
        assertTrue(FrameRateUtils.isHlsSource("https://x/a.m3u8?token=1"))
        assertTrue(FrameRateUtils.isHlsSource("https://x/a", filename = "stream.m3u8"))
        assertFalse(FrameRateUtils.isHlsSource("https://x/a.mp4", mimeType = "video/mp4"))
        assertFalse(FrameRateUtils.isHlsSource("https://x/a/793125", mimeType = "video/mp2t"))
    }

    @Test
    fun `isHlsSource detects inline data uri playlists`() {
        val dataUri = "data:application/vnd.apple.mpegurl;name=stream.m3u8-inline;base64," +
            "I0VYVE0zVQ==" // "#EXTM3U" in base64
        assertTrue(FrameRateUtils.isHlsSource(dataUri))
        assertTrue(
            FrameRateUtils.isHlsSource(
                "data:application/octet-stream;base64,AAAA",
                mimeType = "application/x-mpegURL"
            )
        )
        assertFalse(FrameRateUtils.isHlsSource("data:image/png;base64,iVBOR"))
    }

    @Test
    fun `decodeInlineHlsPlaylist decodes base64 m3u8`() {
        val playlist = "#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXTINF:6.0,\nseg1.ts\n#EXT-X-ENDLIST\n"
        val encoded = java.util.Base64.getEncoder().encodeToString(playlist.toByteArray())
        val dataUri = "data:application/vnd.apple.mpegurl;name=x.m3u8-inline;base64,$encoded"
        assertEquals(playlist, FrameRateUtils.decodeInlineHlsPlaylist(dataUri))
    }

    @Test
    fun `decodeInlineHlsPlaylist rejects non playlist payloads`() {
        val encoded = java.util.Base64.getEncoder().encodeToString("not a playlist".toByteArray())
        assertNull(
            FrameRateUtils.decodeInlineHlsPlaylist("data:text/plain;base64,$encoded")
        )
        assertNull(FrameRateUtils.decodeInlineHlsPlaylist("data:text/plain,hello"))
        assertNull(FrameRateUtils.decodeInlineHlsPlaylist("data:;base64,"))
        assertNull(FrameRateUtils.decodeInlineHlsPlaylist("https://x/a.m3u8"))
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Playlist parsing
    // ─────────────────────────────────────────────────────────────────────────

    @Test
    fun `parseHlsMasterVariantUri picks highest bandwidth`() {
        val playlist = """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="a",NAME="Italian"
            #EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=640x360,CODECS="avc1"
            low/index.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=2500000,RESOLUTION=1280x720,CODECS="avc1"
            mid/index.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=6000000,RESOLUTION=1920x1080,CODECS="avc1"
            high/index.m3u8
            #EXT-X-ENDLIST
        """.trimIndent()
        assertEquals("high/index.m3u8", FrameRateUtils.parseHlsMasterVariantUri(playlist))
    }

    @Test
    fun `parseHlsMasterVariantUri returns null for media playlist`() {
        val playlist = """
            #EXTM3U
            #EXT-X-TARGETDURATION:6
            #EXTINF:6.0,
            seg1.ts
            #EXT-X-ENDLIST
        """.trimIndent()
        assertNull(FrameRateUtils.parseHlsMasterVariantUri(playlist))
    }

    @Test
    fun `isHlsMasterPlaylist distinguishes master from media`() {
        assertTrue(
            FrameRateUtils.isHlsMasterPlaylist(
                "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1\nv.m3u8\n"
            )
        )
        assertFalse(
            FrameRateUtils.isHlsMasterPlaylist(
                "#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXTINF:6,\nseg.ts\n#EXT-X-ENDLIST\n"
            )
        )
    }

    @Test
    fun `parseHlsMediaPlaylist extracts segments init and encryption`() {
        val playlist = """
            #EXTM3U
            #EXT-X-TARGETDURATION:6
            #EXT-X-MAP:URI="init.mp4"
            #EXT-X-KEY:METHOD=SAMPLE-AES,URI="enc.key",KEYFORMAT="com.apple.streamingkeydelivery"
            #EXTINF:6.0,
            seg1.m4s
            #EXT-X-BYTERANGE:1000@2000
            #EXTINF:6.0,
            seg2.m4s
            #EXTINF:6.0,
            #EXT-X-KEY:METHOD=AES-128,URI="key.bin"
            seg3.ts
            #EXT-X-ENDLIST
        """.trimIndent()
        val media = FrameRateUtils.parseHlsMediaPlaylist(playlist)
        assertNotNull(media)
        assertEquals("init.mp4", media!!.initUri)
        assertEquals(3, media.segments.size)
        assertEquals("seg1.m4s", media.segments[0].uri)
        assertFalse(media.segments[0].aes128Encrypted)
        assertEquals(2000L, media.segments[1].byteRangeStart)
        assertEquals(1000L, media.segments[1].byteRangeLength)
        assertTrue(media.segments[2].aes128Encrypted)
    }

    @Test
    fun `parseHlsMediaPlaylist skips segments with unsupported byte ranges`() {
        val playlist = """
            #EXTM3U
            #EXT-X-TARGETDURATION:6
            #EXT-X-BYTERANGE:500
            #EXTINF:6.0,
            shared.bin
            #EXTINF:6.0,
            seg2.ts
            #EXT-X-ENDLIST
        """.trimIndent()
        val media = FrameRateUtils.parseHlsMediaPlaylist(playlist)
        assertNotNull(media)
        assertEquals(1, media!!.segments.size)
        assertEquals("seg2.ts", media.segments[0].uri)
    }

    @Test
    fun `parseHlsMediaPlaylist rejects iframe-only playlists`() {
        val playlist = """
            #EXTM3U
            #EXT-X-I-FRAMES-ONLY
            #EXTINF:6.0,
            iframe.ts
            #EXT-X-ENDLIST
        """.trimIndent()
        assertNull(FrameRateUtils.parseHlsMediaPlaylist(playlist))
    }

    @Test
    fun `hlsAes128Iv uses explicit IV or media sequence number`() {
        val explicit = FrameRateUtils.hlsAes128Iv("0x0000000000000000000000000000002A", 99)
        assertNotNull(explicit)
        assertEquals(16, explicit!!.size)
        assertEquals(0x2A.toByte(), explicit[15])

        val implicit = FrameRateUtils.hlsAes128Iv(null, 0x0102)
        assertNotNull(implicit)
        assertEquals(16, implicit!!.size)
        assertTrue(implicit.take(8).all { it == 0.toByte() })
        assertEquals(0x01.toByte(), implicit[14])
        assertEquals(0x02.toByte(), implicit[15])

        assertNull(FrameRateUtils.hlsAes128Iv("0x1234", 0))
    }

    @Test
    fun `parseHlsMediaPlaylist tracks key rotation and sequence numbers`() {
        val playlist = """
            #EXTM3U
            #EXT-X-MEDIA-SEQUENCE:100
            #EXT-X-TARGETDURATION:6
            #EXT-X-KEY:METHOD=AES-128,URI="key1.bin",IV=0x00000000000000000000000000000001
            #EXTINF:6.0,
            seg1.ts
            #EXT-X-KEY:METHOD=SAMPLE-AES,URI="enc.key"
            #EXTINF:6.0,
            seg2.ts
            #EXT-X-KEY:METHOD=NONE
            #EXTINF:6.0,
            seg3.ts
            #EXT-X-ENDLIST
        """.trimIndent()
        val media = FrameRateUtils.parseHlsMediaPlaylist(playlist)
        assertNotNull(media)
        val segs = media!!.segments
        assertEquals(3, segs.size)
        assertEquals(100L, segs[0].sequenceNumber)
        assertEquals(101L, segs[1].sequenceNumber)
        assertEquals(102L, segs[2].sequenceNumber)
        assertTrue(segs[0].aes128Encrypted)
        assertEquals("key1.bin", segs[0].keyUri)
        assertFalse(segs[1].aes128Encrypted)
        assertEquals("SAMPLE-AES", segs[1].keyMethod)
        assertEquals("NONE", segs[2].keyMethod)
        assertFalse(segs[2].aes128Encrypted)
    }

    // ─────────────────────────────────────────────────────────────────────────
    // resolvePlaylistUri
    // ─────────────────────────────────────────────────────────────────────────

    @Test
    fun `resolvePlaylistUri handles absolute relative and protocol-relative refs`() {
        val base = "https://cdn.example.com/hls/master.m3u8"
        assertEquals(
            "https://cdn.example.com/hls/variant/index.m3u8",
            FrameRateUtils.resolvePlaylistUri(base, "variant/index.m3u8")
        )
        assertEquals(
            "https://cdn.example.com/other.m3u8",
            FrameRateUtils.resolvePlaylistUri(base, "/other.m3u8")
        )
        assertEquals(
            "https://cdn.example.com/hls/seg.ts",
            FrameRateUtils.resolvePlaylistUri(base, "seg.ts")
        )
        assertEquals(
            "https://other.example.com/x.ts",
            FrameRateUtils.resolvePlaylistUri(base, "https://other.example.com/x.ts")
        )
        assertEquals(
            "https://other.example.com/x.ts",
            FrameRateUtils.resolvePlaylistUri(base, "//other.example.com/x.ts")
        )
        // Protocol-relative refs inside data: playlists have no scheme to inherit.
        assertEquals(
            "https://cdn.example.com/v.m3u8",
            FrameRateUtils.resolvePlaylistUri(
                "data:application/vnd.apple.mpegurl;base64,QUJD",
                "//cdn.example.com/v.m3u8"
            )
        )
        assertEquals(
            "http://cdn.example.com/v.m3u8",
            FrameRateUtils.resolvePlaylistUri("http://a.example.com/m.m3u8", "//cdn.example.com/v.m3u8")
        )
    }

    // ─────────────────────────────────────────────────────────────────────────
    // MPEG-TS PES PTS frame-rate measurement
    // ─────────────────────────────────────────────────────────────────────────

    private fun tsPacket(pid: Int, pusi: Boolean, payload: ByteArray): ByteArray {
        val packet = ByteArray(188) { 0xFF.toByte() }
        packet[0] = 0x47
        packet[1] = ((if (pusi) 0x40 else 0) or ((pid shr 8) and 0x1F)).toByte()
        packet[2] = (pid and 0xFF).toByte()
        packet[3] = 0x10 // payload only, continuity counter 0
        val copy = minOf(payload.size, 184)
        payload.copyInto(packet, 4, 0, copy)
        return packet
    }

    private fun patSection(pmtPid: Int): ByteArray {
        // table_id 0x00, section_length covers tsid(2)+ver(1)+sec(1)+last(1)+program(4)+crc(4)=13
        return byteArrayOf(
            0x00, 0xB0.toByte(), 0x0D,
            0x00, 0x01, 0xC1.toByte(), 0x00, 0x00,
            0x00, 0x01,
            (0xE0 or ((pmtPid shr 8) and 0x1F)).toByte(), (pmtPid and 0xFF).toByte(),
            0, 0, 0, 0
        )
    }

    private fun pmtSection(pcrPid: Int, videoPid: Int, audioPid: Int, videoStreamType: Int = 0x1B): ByteArray {
        // 9 fixed bytes + 2 streams * 5 + crc 4 = 23 = 0x17
        return byteArrayOf(
            0x02, 0xB0.toByte(), 0x17,
            0x00, 0x01, 0xC1.toByte(), 0x00, 0x00,
            (0xE0 or ((pcrPid shr 8) and 0x1F)).toByte(), (pcrPid and 0xFF).toByte(),
            0xF0.toByte(), 0x00,
            // video stream
            videoStreamType.toByte(), (0xE0 or ((videoPid shr 8) and 0x1F)).toByte(), (videoPid and 0xFF).toByte(),
            0xF0.toByte(), 0x00,
            // audio stream: AAC ADTS
            0x0F, (0xE0 or ((audioPid shr 8) and 0x1F)).toByte(), (audioPid and 0xFF).toByte(),
            0xF0.toByte(), 0x00,
            0, 0, 0, 0
        )
    }

    private fun pesPacketWithPts(videoPid: Int, pts90k: Long): ByteArray {
        val ptsBytes = byteArrayOf(
            (0x20 or (((pts90k shr 30) and 0x07).toInt() shl 1) or 1).toByte(),
            ((pts90k shr 22) and 0xFF).toByte(),
            ((((pts90k shr 15) and 0x7F).toInt() shl 1) or 1).toByte(),
            ((pts90k shr 7) and 0xFF).toByte(),
            (((pts90k and 0x7F).toInt() shl 1) or 1).toByte()
        )
        // 00 00 01 | stream_id E0 | pes_len(2)=0 | 0x80 | 0x80 (PTS only) | hdr_len=5 | PTS(5) | filler
        val pes = ByteArray(14 + 32) { 0 }
        pes[0] = 0; pes[1] = 0; pes[2] = 1; pes[3] = 0xE0.toByte()
        pes[4] = 0; pes[5] = 0
        pes[6] = 0x80.toByte()
        pes[7] = 0x80.toByte()
        pes[8] = 0x05
        ptsBytes.copyInto(pes, 9)
        return tsPacket(videoPid, pusi = true, pes)
    }

    private fun buildTsSegment(
        videoFrameCount: Int,
        ptsStep90k: Long,
        ptsStart90k: Long = 900_000L,
        videoStreamType: Int = 0x1B
    ): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        // PAT (pid 0) -> PMT pid 0x100 ; PMT -> video pid 0x101, audio pid 0x102
        out.write(tsPacket(0, pusi = true, byteArrayOf(0) + patSection(0x100)))
        out.write(tsPacket(0x100, pusi = true, byteArrayOf(0) + pmtSection(0x101, 0x101, 0x102, videoStreamType)))
        var pts = ptsStart90k
        repeat(videoFrameCount) {
            out.write(pesPacketWithPts(0x101, pts))
            pts += ptsStep90k
        }
        return out.toByteArray()
    }

    @Test
    fun `measureFrameRateFromTransportStream detects 25fps from PES PTS`() {
        val segment = buildTsSegment(videoFrameCount = 60, ptsStep90k = 3600)
        val detection = FrameRateUtils.measureFrameRateFromTransportStream(segment)
        assertNotNull(detection)
        assertEquals(25f, detection!!.snapped, 0.01f)
    }

    @Test
    fun `measureFrameRateFromTransportStream snaps NTSC film rate`() {
        // 24000/1001 fps -> 90kHz step = 3753.75 -> use alternating 3753/3754 approx via 3754
        val segment = buildTsSegment(videoFrameCount = 60, ptsStep90k = 3754)
        val detection = FrameRateUtils.measureFrameRateFromTransportStream(segment)
        assertNotNull(detection)
        assertEquals(24000f / 1001f, detection!!.snapped, 0.01f)
    }

    @Test
    fun `measureFrameRateFromTransportStream returns null for too few PES`() {
        val segment = buildTsSegment(videoFrameCount = 10, ptsStep90k = 3600)
        assertNull(FrameRateUtils.measureFrameRateFromTransportStream(segment))
    }

    @Test
    fun `measureFrameRateFromTransportStream returns null for non-TS data`() {
        assertNull(FrameRateUtils.measureFrameRateFromTransportStream(ByteArray(4096) { 0xAB.toByte() }))
        assertNull(FrameRateUtils.measureFrameRateFromTransportStream("#EXTM3U\n".toByteArray()))
    }

    @Test
    fun `measureFrameRateFromTransportStream handles PTS above 2^31`() {
        // 33-bit PTS crossing the Int sign boundary must not wrap negative.
        val segment = buildTsSegment(
            videoFrameCount = 60,
            ptsStep90k = 3600,
            ptsStart90k = 4_000_000_000L
        )
        val detection = FrameRateUtils.measureFrameRateFromTransportStream(segment)
        assertNotNull(detection)
        assertEquals(25f, detection!!.snapped, 0.01f)
    }

    @Test
    fun `measureFrameRateFromTransportStream accepts SAMPLE-AES stream type 0xDB`() {
        val segment = buildTsSegment(
            videoFrameCount = 60,
            ptsStep90k = 3600,
            videoStreamType = 0xDB
        )
        val detection = FrameRateUtils.measureFrameRateFromTransportStream(segment)
        assertNotNull(detection)
        assertEquals(25f, detection!!.snapped, 0.01f)
    }

    @Test
    fun `parseHlsMasterVariant reads frame rate and resolution attributes`() {
        val playlist = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=8000000,RESOLUTION=1920x1080,FRAME-RATE=23.976
            low.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=20000000,RESOLUTION=3840x2160,FRAME-RATE=24
            high.m3u8
            #EXT-X-ENDLIST
        """.trimIndent()
        val variant = FrameRateUtils.parseHlsMasterVariant(playlist)
        assertNotNull(variant)
        assertEquals("high.m3u8", variant!!.uri)
        assertEquals(24f, variant.frameRate!!, 0.001f)
        assertEquals(3840, variant.width)
        assertEquals(2160, variant.height)
    }

    @Test
    fun `HlsTsPesSampler detects fps across arbitrary chunk boundaries`() {
        val segment = buildTsSegment(videoFrameCount = 80, ptsStep90k = 3600)
        val sampler = FrameRateUtils.HlsTsPesSampler()
        // Feed in odd-sized chunks that split TS packets mid-way.
        var offset = 0
        val chunkSizes = intArrayOf(100, 188 * 3 + 17, 512, 187, 4096, 333)
        var i = 0
        while (offset < segment.size && sampler.result == null && !sampler.failed) {
            val size = minOf(chunkSizes[i++ % chunkSizes.size], segment.size - offset)
            sampler.feed(segment.copyOfRange(offset, offset + size))
            offset += size
        }
        val detection = sampler.finish()
        assertNotNull(detection)
        assertEquals(25f, detection!!.snapped, 0.01f)
    }

    @Test
    fun `HlsTsPesSampler stops early once enough PES collected`() {
        // 80 frames at 3600 ticks (25fps); sampler needs only 64 PES samples.
        val segment = buildTsSegment(videoFrameCount = 80, ptsStep90k = 3600)
        val sampler = FrameRateUtils.HlsTsPesSampler()
        sampler.feed(segment)
        assertNotNull(sampler.result)
        assertEquals(25f, sampler.result!!.snapped, 0.01f)
    }

    @Test
    fun `HlsTsPesSampler fails on non-TS data`() {
        val sampler = FrameRateUtils.HlsTsPesSampler()
        sampler.feed(ByteArray(4096) { 0xAB.toByte() })
        assertTrue(sampler.failed)
        assertNull(sampler.finish())
    }

    @Test
    fun `HlsTsPesSampler returns null for too few PES`() {
        val segment = buildTsSegment(videoFrameCount = 10, ptsStep90k = 3600)
        val sampler = FrameRateUtils.HlsTsPesSampler()
        sampler.feed(segment)
        assertNull(sampler.finish())
    }

    // ─────────────────────────────────────────────────────────────────────────
    // HlsTsPesSampler edge cases
    // ─────────────────────────────────────────────────────────────────────────

    private fun tsPacketNoPayload(pid: Int, pusi: Boolean, adaptationOnly: Boolean): ByteArray {
        val packet = ByteArray(188) { 0xFF.toByte() }
        packet[0] = 0x47
        packet[1] = ((if (pusi) 0x40 else 0) or ((pid shr 8) and 0x1F)).toByte()
        packet[2] = (pid and 0xFF).toByte()
        packet[3] = (if (adaptationOnly) 0x20 else 0x30).toByte() // adaptation field, no payload
        packet[4] = (if (adaptationOnly) 183 else 0).toByte() // stuffing fills the packet
        return packet
    }

    private fun tsPacketStuffedPayload(pid: Int, pusi: Boolean, payload: ByteArray, stuffBytes: Int): ByteArray {
        val packet = ByteArray(188) { 0xFF.toByte() }
        packet[0] = 0x47
        packet[1] = ((if (pusi) 0x40 else 0) or ((pid shr 8) and 0x1F)).toByte()
        packet[2] = (pid and 0xFF).toByte()
        packet[3] = 0x30 // adaptation + payload
        packet[4] = stuffBytes.toByte()
        val payloadOffset = 5 + stuffBytes
        val copy = minOf(payload.size, 188 - payloadOffset)
        if (copy > 0) payload.copyInto(packet, payloadOffset, 0, copy)
        return packet
    }

    private fun pesPacketNoPts(videoPid: Int): ByteArray {
        // PES header without PTS: flags 0x80|0x00, header length 0.
        val pes = ByteArray(9) { 0 }
        pes[0] = 0; pes[1] = 0; pes[2] = 1; pes[3] = 0xE0.toByte()
        pes[6] = 0x80.toByte()
        pes[7] = 0x00
        pes[8] = 0x00
        return tsPacket(videoPid, pusi = true, pes)
    }

    private fun pmtSectionWithStreams(pcrPid: Int, streams: List<Triple<Int, Int, Int>>): ByteArray {
        // streams: (streamType, pid, esInfoLength). section_length = 9 + sum(5+esInfo) + 4 crc.
        val esBytes = streams.sumOf { 5 + it.third }
        val sectionLength = 9 + esBytes + 4
        val out = java.io.ByteArrayOutputStream()
        out.write(byteArrayOf(
            0x02,
            (0xB0 or ((sectionLength shr 8) and 0x0F)).toByte(),
            (sectionLength and 0xFF).toByte(),
            0x00, 0x01, 0xC1.toByte(), 0x00, 0x00,
            (0xE0 or ((pcrPid shr 8) and 0x1F)).toByte(), (pcrPid and 0xFF).toByte(),
            0xF0.toByte(), 0x00
        ))
        for ((streamType, pid, esInfoLength) in streams) {
            out.write(byteArrayOf(
                streamType.toByte(),
                (0xE0 or ((pid shr 8) and 0x1F)).toByte(), (pid and 0xFF).toByte(),
                (0xF0 or ((esInfoLength shr 8) and 0x0F)).toByte(), (esInfoLength and 0xFF).toByte()
            ))
            repeat(esInfoLength) { out.write(0) }
        }
        repeat(4) { out.write(0) } // CRC
        return out.toByteArray()
    }

    private fun patSectionMultiProgram(vararg programs: Pair<Int, Int>): ByteArray {
        // programs: (programNumber, pmtPid). section_length = 5 + 4*n + 4 crc.
        val sectionLength = 5 + programs.size * 4 + 4
        val out = java.io.ByteArrayOutputStream()
        out.write(byteArrayOf(
            0x00,
            (0xB0 or ((sectionLength shr 8) and 0x0F)).toByte(),
            (sectionLength and 0xFF).toByte(),
            0x00, 0x01, 0xC1.toByte(), 0x00, 0x00
        ))
        for ((programNumber, pmtPid) in programs) {
            out.write(byteArrayOf(
                (programNumber shr 8).toByte(), (programNumber and 0xFF).toByte(),
                (0xE0 or ((pmtPid shr 8) and 0x1F)).toByte(), (pmtPid and 0xFF).toByte()
            ))
        }
        repeat(4) { out.write(0) }
        return out.toByteArray()
    }

    @Test
    fun `HlsTsPesSampler feed is a no-op after completion failure or empty input`() {
        val segment = buildTsSegment(videoFrameCount = 80, ptsStep90k = 3600)
        val sampler = FrameRateUtils.HlsTsPesSampler()
        sampler.feed(ByteArray(0))
        assertNull(sampler.result)
        assertFalse(sampler.failed)
        sampler.feed(segment)
        val first = sampler.result
        assertNotNull(first)
        // Feeding more data after completion must not change the result.
        sampler.feed(ByteArray(4096) { 0xAB.toByte() })
        assertEquals(first, sampler.result)

        val failed = FrameRateUtils.HlsTsPesSampler()
        failed.feed(ByteArray(4096) { 0xAB.toByte() })
        assertTrue(failed.failed)
        failed.feed(segment)
        assertNull(failed.finish())
    }

    @Test
    fun `HlsTsPesSampler tolerates leading garbage before first sync byte`() {
        val segment = buildTsSegment(videoFrameCount = 80, ptsStep90k = 3600)
        val prefixed = ByteArray(7) { 0x11 } + segment
        val sampler = FrameRateUtils.HlsTsPesSampler()
        sampler.feed(prefixed)
        val detection = sampler.finish()
        assertNotNull(detection)
        assertEquals(25f, detection!!.snapped, 0.01f)
    }

    @Test
    fun `HlsTsPesSampler survives packets split one byte at a time`() {
        val segment = buildTsSegment(videoFrameCount = 70, ptsStep90k = 3600)
        val sampler = FrameRateUtils.HlsTsPesSampler()
        // Byte-at-a-time for the PSI header region, then one big chunk.
        for (i in 0 until 188 * 3) {
            sampler.feed(byteArrayOf(segment[i]))
        }
        sampler.feed(segment.copyOfRange(188 * 3, segment.size))
        val detection = sampler.finish()
        assertNotNull(detection)
        assertEquals(25f, detection!!.snapped, 0.01f)
    }

    @Test
    fun `HlsTsPesSampler ignores adaptation-only and stuffing packets`() {
        val out = java.io.ByteArrayOutputStream()
        out.write(tsPacket(0, pusi = true, byteArrayOf(0) + patSection(0x100)))
        out.write(tsPacket(0x100, pusi = true, byteArrayOf(0) + pmtSection(0x101, 0x101, 0x102)))
        var pts = 900_000L
        repeat(70) { i ->
            when (i % 4) {
                0 -> out.write(tsPacketNoPayload(0x101, pusi = false, adaptationOnly = true))
                1 -> out.write(tsPacketNoPayload(0, pusi = false, adaptationOnly = false))
                2 -> out.write(tsPacketStuffedPayload(0x102, pusi = false, pesPacketWithPts(0x101, pts).copyOfRange(4, 30), 160))
            }
            out.write(pesPacketWithPts(0x101, pts))
            pts += 3600
        }
        val sampler = FrameRateUtils.HlsTsPesSampler()
        sampler.feed(out.toByteArray())
        val detection = sampler.finish()
        assertNotNull(detection)
        assertEquals(25f, detection!!.snapped, 0.01f)
    }

    @Test
    fun `HlsTsPesSampler skips PES packets without PTS`() {
        val out = java.io.ByteArrayOutputStream()
        out.write(tsPacket(0, pusi = true, byteArrayOf(0) + patSection(0x100)))
        out.write(tsPacket(0x100, pusi = true, byteArrayOf(0) + pmtSection(0x101, 0x101, 0x102)))
        var pts = 900_000L
        repeat(80) { i ->
            if (i % 2 == 0) {
                out.write(pesPacketWithPts(0x101, pts))
                pts += 3600
            } else {
                out.write(pesPacketNoPts(0x101))
            }
        }
        val sampler = FrameRateUtils.HlsTsPesSampler()
        sampler.feed(out.toByteArray())
        // 40 PTS-bearing PES == HLS_MIN_PES_SAMPLES exactly.
        val detection = sampler.finish()
        assertNotNull(detection)
        assertEquals(25f, detection!!.snapped, 0.01f)
    }

    @Test
    fun `HlsTsPesSampler returns null without failing when PMT never arrives`() {
        val out = java.io.ByteArrayOutputStream()
        out.write(tsPacket(0, pusi = true, byteArrayOf(0) + patSection(0x100)))
        var pts = 900_000L
        repeat(80) {
            out.write(pesPacketWithPts(0x101, pts))
            pts += 3600
        }
        val sampler = FrameRateUtils.HlsTsPesSampler()
        sampler.feed(out.toByteArray())
        assertFalse(sampler.failed)
        assertNull(sampler.finish())
    }

    @Test
    fun `HlsTsPesSampler follows video PID change on PMT update`() {
        val out = java.io.ByteArrayOutputStream()
        out.write(tsPacket(0, pusi = true, byteArrayOf(0) + patSection(0x100)))
        out.write(tsPacket(0x100, pusi = true, byteArrayOf(0) + pmtSection(0x101, 0x101, 0x102)))
        var pts = 900_000L
        repeat(10) {
            out.write(pesPacketWithPts(0x101, pts))
            pts += 3600
        }
        // PMT update moves video to pid 0x103.
        out.write(tsPacket(0x100, pusi = true, byteArrayOf(0) + pmtSection(0x101, 0x103, 0x102)))
        repeat(5) {
            // Stale PID traffic after the update must be ignored. Their PTS values are
            // never recorded, so keep them out of the timeline to avoid a fake gap.
            out.write(pesPacketWithPts(0x101, 1L))
        }
        repeat(70) {
            out.write(pesPacketWithPts(0x103, pts))
            pts += 3600
        }
        val sampler = FrameRateUtils.HlsTsPesSampler()
        sampler.feed(out.toByteArray())
        val detection = sampler.finish()
        assertNotNull(detection)
        assertEquals(25f, detection!!.snapped, 0.01f)
    }

    @Test
    fun `HlsTsPesSampler finds video PID when audio stream is listed first`() {
        val out = java.io.ByteArrayOutputStream()
        out.write(tsPacket(0, pusi = true, byteArrayOf(0) + patSection(0x100)))
        // Audio ES before video ES in the PMT.
        out.write(tsPacket(0x100, pusi = true, byteArrayOf(0) +
            pmtSectionWithStreams(0x101, listOf(
                Triple(0x0F, 0x102, 0),   // AAC audio
                Triple(0x1B, 0x101, 0)    // H.264 video
            ))))
        var pts = 900_000L
        repeat(70) {
            out.write(pesPacketWithPts(0x101, pts))
            pts += 3600
        }
        val sampler = FrameRateUtils.HlsTsPesSampler()
        sampler.feed(out.toByteArray())
        val detection = sampler.finish()
        assertNotNull(detection)
        assertEquals(25f, detection!!.snapped, 0.01f)
    }

    @Test
    fun `HlsTsPesSampler uses first non-zero program in multi-program PAT`() {
        val out = java.io.ByteArrayOutputStream()
        // Program 0 entry (skipped) then program 1 -> PMT 0x100.
        out.write(tsPacket(0, pusi = true, byteArrayOf(0) + patSectionMultiProgram(0 to 0x1FFF, 1 to 0x100)))
        out.write(tsPacket(0x100, pusi = true, byteArrayOf(0) + pmtSection(0x101, 0x101, 0x102)))
        var pts = 900_000L
        repeat(70) {
            out.write(pesPacketWithPts(0x101, pts))
            pts += 3600
        }
        val sampler = FrameRateUtils.HlsTsPesSampler()
        sampler.feed(out.toByteArray())
        val detection = sampler.finish()
        assertNotNull(detection)
        assertEquals(25f, detection!!.snapped, 0.01f)
    }

    @Test
    fun `HlsTsPesSampler completes before consuming the whole segment`() {
        // 200 frames but sampler only needs 64 PES: result must be set early.
        val segment = buildTsSegment(videoFrameCount = 200, ptsStep90k = 3600)
        val sampler = FrameRateUtils.HlsTsPesSampler()
        // PAT + PMT + 64 PES packets = 66 packets.
        sampler.feed(segment.copyOfRange(0, 66 * 188))
        assertNotNull(sampler.result)
        assertEquals(25f, sampler.result!!.snapped, 0.01f)
        // finish() must return the same early result without needing the tail.
        assertEquals(sampler.result, sampler.finish())
    }

    @Test
    fun `HlsTsPesSampler matches batch measurement on identical segment`() {
        val segment = buildTsSegment(videoFrameCount = 120, ptsStep90k = 3754)
        val batch = FrameRateUtils.measureFrameRateFromTransportStream(segment)
        val sampler = FrameRateUtils.HlsTsPesSampler()
        sampler.feed(segment)
        val streamed = sampler.finish()
        assertNotNull(batch)
        assertNotNull(streamed)
        assertEquals(batch!!.snapped, streamed!!.snapped, 0.01f)
    }

    @Test
    fun `HlsTsPesSampler fails on sync loss mid-stream`() {
        val segment = buildTsSegment(videoFrameCount = 80, ptsStep90k = 3600)
        val corrupted = segment.copyOf()
        // Break the sync byte of a packet well inside the stream.
        corrupted[50 * 188] = 0x00
        val sampler = FrameRateUtils.HlsTsPesSampler()
        sampler.feed(corrupted)
        assertTrue(sampler.failed)
        assertNull(sampler.finish())
    }

    @Test
    fun `HlsTsPesSampler handles PTS above 2^31 across chunk boundary`() {
        val segment = buildTsSegment(
            videoFrameCount = 80,
            ptsStep90k = 3600,
            ptsStart90k = 4_000_000_000L
        )
        val sampler = FrameRateUtils.HlsTsPesSampler()
        // Split inside the first PES packet region.
        sampler.feed(segment.copyOfRange(0, 188 * 2 + 100))
        sampler.feed(segment.copyOfRange(188 * 2 + 100, segment.size))
        val detection = sampler.finish()
        assertNotNull(detection)
        assertEquals(25f, detection!!.snapped, 0.01f)
    }

    @Test
    fun `parseHlsMasterVariant ignores AVERAGE-BANDWIDTH when picking bandwidth`() {
        val playlist = """
            #EXTM3U
            #EXT-X-STREAM-INF:AVERAGE-BANDWIDTH=1000000,BANDWIDTH=5000000
            a.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=3000000
            b.m3u8
        """.trimIndent()
        val variant = FrameRateUtils.parseHlsMasterVariant(playlist)
        assertNotNull(variant)
        assertEquals("a.m3u8", variant!!.uri)
        assertEquals(5_000_000L, variant.bandwidth)
    }

    // ─────────────────────────────────────────────────────────────────────────
    // fMP4 HLS segments (disguised extensions, EXT-X-MAP init)
    // ─────────────────────────────────────────────────────────────────────────

    private fun bmffBox(type: String): ByteArray {
        // 4-byte size + 4-byte type; content irrelevant for sniffing
        return byteArrayOf(0, 0, 0, 24) + type.toByteArray(Charsets.US_ASCII) + ByteArray(16)
    }

    @Test
    fun `looksLikeFragmentedMp4 accepts all common CMAF leading boxes`() {
        for (type in listOf("styp", "ftyp", "moof", "free", "skip", "sidx", "prft", "emsg")) {
            assertTrue("expected $type to sniff as fMP4", FrameRateUtils.looksLikeFragmentedMp4(bmffBox(type)))
        }
    }

    @Test
    fun `looksLikeFragmentedMp4 rejects TS playlists and random data`() {
        assertFalse(FrameRateUtils.looksLikeFragmentedMp4(buildTsSegment(5, 3600)))
        assertFalse(FrameRateUtils.looksLikeFragmentedMp4("#EXTM3U\n".toByteArray()))
        assertFalse(FrameRateUtils.looksLikeFragmentedMp4(ByteArray(4) { 0x47 }))
        assertFalse(FrameRateUtils.looksLikeFragmentedMp4(bmffBox("mdat")))
        assertFalse(FrameRateUtils.looksLikeFragmentedMp4(bmffBox("moov")))
    }

    @Test
    fun `parseHlsMediaPlaylist handles fMP4 map and disguised segment names`() {
        val playlist = """
            #EXTM3U
            #EXT-X-TARGETDURATION:6
            #EXT-X-MAP:URI="init.png"
            #EXTINF:6.0,
            seg-v6.png
            #EXTINF:6.0,
            seg-v7.png
            #EXT-X-ENDLIST
        """.trimIndent()
        val media = FrameRateUtils.parseHlsMediaPlaylist(playlist)
        assertNotNull(media)
        assertEquals("init.png", media!!.initUri)
        assertEquals(listOf("seg-v6.png", "seg-v7.png"), media.segments.map { it.uri })
        assertTrue(media.segments.none { it.aes128Encrypted })
    }

    @Test
    fun `data uri master playlist resolves to absolute variant url`() {
        val master = """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="a",NAME="Italian",DEFAULT=YES,URI="https://audio.example.com/pl.m3u8"
            #EXT-X-STREAM-INF:BANDWIDTH=23000000,CODECS="hvc1",RESOLUTION=3840x2160,AUDIO="a"
            https://video.example.com/playlist.m3u8
        """.trimIndent()
        val encoded = java.util.Base64.getEncoder().encodeToString(master.toByteArray())
        val dataUri = "data:application/vnd.apple.mpegurl;name=stream.m3u8-inline;base64,$encoded"

        val decoded = FrameRateUtils.decodeInlineHlsPlaylist(dataUri)
        assertNotNull(decoded)
        assertTrue(FrameRateUtils.isHlsMasterPlaylist(decoded!!))
        assertEquals(
            "https://video.example.com/playlist.m3u8",
            FrameRateUtils.parseHlsMasterVariantUri(decoded)
        )
        // data: base cannot resolve relatives; absolute refs pass through untouched
        assertEquals(
            "https://video.example.com/playlist.m3u8",
            FrameRateUtils.resolvePlaylistUri(dataUri, "https://video.example.com/playlist.m3u8")
        )
    }

    @Test
    fun `decodeInlineHlsPlaylist supports percent-encoded payloads and BOM`() {
        val playlist = "#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXTINF:6.0,\nseg1.ts\n#EXT-X-ENDLIST\n"
        val encoded = playlist.toByteArray().joinToString("") { b ->
            val v = b.toInt() and 0xFF
            if (v in 0x20..0x7E && v != '%'.code && v != '#'.code) {
                // keep printable ASCII readable but still percent-encode reserved chars
                if (v == '\n'.code || v == '#'.code || v == '%'.code || v == ','.code || v == ' '.code) {
                    "%%%02X".format(v)
                } else {
                    v.toChar().toString()
                }
            } else "%%%02X".format(v)
        }
        val dataUri = "data:application/vnd.apple.mpegurl,%EF%BB%BF$encoded"
        val decoded = FrameRateUtils.decodeInlineHlsPlaylist(dataUri)
        assertNotNull(decoded)
        assertTrue(decoded!!.startsWith("#EXTM3U"))
        assertTrue(decoded.contains("seg1.ts"))
    }

    @Test
    fun `parseHlsMediaPlaylist resolves offset-less byteranges per RFC 8216`() {
        val playlist = """
            #EXTM3U
            #EXT-X-TARGETDURATION:6
            #EXT-X-BYTERANGE:1000@0
            bigfile.ts
            #EXT-X-BYTERANGE:2000
            bigfile.ts
            #EXT-X-BYTERANGE:1500
            bigfile.ts
            #EXT-X-ENDLIST
        """.trimIndent()
        val media = FrameRateUtils.parseHlsMediaPlaylist(playlist)
        assertNotNull(media)
        val segs = media!!.segments
        assertEquals(3, segs.size)
        assertEquals(0L, segs[0].byteRangeStart)
        assertEquals(1000L, segs[0].byteRangeLength)
        assertEquals(1000L, segs[1].byteRangeStart)
        assertEquals(2000L, segs[1].byteRangeLength)
        assertEquals(3000L, segs[2].byteRangeStart)
        assertEquals(1500L, segs[2].byteRangeLength)
    }

    @Test
    fun `parseHlsMediaPlaylist skips offset-less byterange for unseen uri`() {
        val playlist = """
            #EXTM3U
            #EXT-X-TARGETDURATION:6
            #EXT-X-BYTERANGE:1000
            first.ts
            #EXTINF:6.0,
            plain.ts
            #EXT-X-ENDLIST
        """.trimIndent()
        val media = FrameRateUtils.parseHlsMediaPlaylist(playlist)
        assertNotNull(media)
        val segs = media!!.segments
        // first.ts had no prior byte-range end -> skipped; plain.ts has no byterange -> kept
        assertEquals(1, segs.size)
        assertEquals("plain.ts", segs[0].uri)
        assertNull(segs[0].byteRangeStart)
    }

    @Test
    fun `parseHlsMediaPlaylist captures EXT-X-MAP byte range`() {
        val playlist = """
            #EXTM3U
            #EXT-X-TARGETDURATION:6
            #EXT-X-MAP:URI="init.mp4",BYTERANGE="720@0"
            #EXTINF:6.0,
            seg1.m4s
            #EXT-X-ENDLIST
        """.trimIndent()
        val media = FrameRateUtils.parseHlsMediaPlaylist(playlist)
        assertNotNull(media)
        assertEquals("init.mp4", media!!.initUri)
        assertEquals(0L, media.initByteRangeStart)
        assertEquals(720L, media.initByteRangeLength)
    }

    @Test
    fun `decodeInlineHlsPlaylist decodes percent-encoded base64 payload`() {
        // Choose text whose standard base64 contains '+', '/', and '=' so all three
        // percent-escaped forms (%2B, %2F, %3D) are exercised.
        val playlist = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=23000000,RESOLUTION=3840x2160\nhttps://cdn.example.com/a?x=?>&\n"
        val rawBase64 = java.util.Base64.getEncoder().encodeToString(playlist.toByteArray(Charsets.UTF_8))
        assertTrue("expected base64 to contain '='", '=' in rawBase64)
        assertTrue("expected base64 to contain '/' or '+'", '/' in rawBase64 || '+' in rawBase64)

        val percentEncodedBase64 = rawBase64
            .replace("+", "%2B")
            .replace("/", "%2F")
            .replace("=", "%3D")

        val opaqueUri = "data:application/vnd.apple.mpegurl;base64,$percentEncodedBase64"
        val hierarchicalUri = "data://application/vnd.apple.mpegurl;base64,$percentEncodedBase64"

        for (uri in listOf(opaqueUri, hierarchicalUri)) {
            assertTrue("expected isHlsSource=true for $uri", FrameRateUtils.isHlsSource(uri))
            assertEquals("data", FrameRateUtils.parseUriScheme(uri))
            val decoded = FrameRateUtils.decodeInlineHlsPlaylist(uri)
            assertNotNull("expected decodeInlineHlsPlaylist to succeed for $uri", decoded)
            assertTrue(decoded!!.startsWith("#EXTM3U"))
            assertEquals(
                "https://cdn.example.com/a?x=?>&",
                FrameRateUtils.parseHlsMasterVariantUri(decoded)
            )
        }
    }

    @Test
    fun `decodeInlineHlsPlaylist preserves literal plus and handles spaced params and fragment`() {
        val playlist = "#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXTINF:6.0,\nhttps://cdn.example.com/seg?>1.m4s\n#EXT-X-ENDLIST\n"
        val rawBase64 = java.util.Base64.getEncoder().encodeToString(playlist.toByteArray(Charsets.UTF_8))
        // Keep '+' literal while percent-encoding '/' and '=' and appending a fragment.
        val mixedBase64 = rawBase64.replace("/", "%2F").replace("=", "%3D")
        val uri = "data://application/vnd.apple.mpegurl; charset=utf-8; base64,$mixedBase64#ignored"

        val decoded = FrameRateUtils.decodeInlineHlsPlaylist(uri)
        assertNotNull(decoded)
        assertTrue(decoded!!.contains("seg?>1.m4s"))
    }

    @Test
    fun `decodeInlineHlsPlaylist rejects malformed percent escape in base64 payload`() {
        val playlist = "#EXTM3U\n#EXT-X-TARGETDURATION:6\nseg1.ts\n"
        val rawBase64 = java.util.Base64.getEncoder().encodeToString(playlist.toByteArray(Charsets.UTF_8))
        assertNull(FrameRateUtils.decodeInlineHlsPlaylist("data:application/vnd.apple.mpegurl;base64,${rawBase64}%ZZ"))
        assertNull(FrameRateUtils.decodeInlineHlsPlaylist("data:application/vnd.apple.mpegurl;base64,${rawBase64}%"))
    }

    @Test
    fun `withFallbackVideoSize attaches master resolution when detection lacks dimensions`() {
        val tsDetection = FrameRateUtils.FrameRateDetection(raw = 23.976f, snapped = 23.976f)
        val enriched = with(FrameRateUtils) { tsDetection.withFallbackVideoSize(3840, 2160) }
        assertEquals(3840, enriched.videoWidth)
        assertEquals(2160, enriched.videoHeight)
        assertEquals(23.976f, enriched.snapped, 0.001f)

        // Existing valid dimensions from fMP4/NextLib must not be overwritten.
        val fmp4Detection = FrameRateUtils.FrameRateDetection(
            raw = 23.976f,
            snapped = 23.976f,
            videoWidth = 3840,
            videoHeight = 1600
        )
        val preserved = with(FrameRateUtils) { fmp4Detection.withFallbackVideoSize(3840, 2160) }
        assertEquals(3840, preserved.videoWidth)
        assertEquals(1600, preserved.videoHeight)

        // Invalid or incomplete fallback sizes leave detection untouched.
        val unchanged = with(FrameRateUtils) { tsDetection.withFallbackVideoSize(3840, null) }
        assertNull(unchanged.videoWidth)
        assertNull(unchanged.videoHeight)
    }

    @Test
    fun `parseHlsMasterVariant ignores prefixed RESOLUTION attributes`() {
        val playlist = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=8000000,MAX-RESOLUTION=7680x4320,RESOLUTION=3840x2160
            uhd.m3u8
        """.trimIndent()
        val variant = FrameRateUtils.parseHlsMasterVariant(playlist)
        assertNotNull(variant)
        assertEquals(3840, variant!!.width)
        assertEquals(2160, variant.height)
    }
}
