package com.nuvio.tv.ui.screens.player.autosync

import com.nuvio.tv.core.player.SubtitleArchiveException
import com.nuvio.tv.core.player.SubtitleDownloadBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.charset.Charset
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class AutoSyncSubtitleHttpTest {

    private val srt = "1\n00:00:01,000 --> 00:00:02,000\nNão sei se é verdade, coração.\n"

    @Test
    fun decodesWindows1252PortugueseServedWithoutCharset() {
        // Subscene-style download: legacy encoding, generic content type, no charset parameter.
        val body = srt.toByteArray(Charset.forName("windows-1252"))
            .toResponseBody("application/octet-stream".toMediaType())

        val decoded = AutoSyncSubtitleHttp.readResponseBodyLimited(body, maxBytes = 1 shl 20, languageHint = "pt")

        assertEquals(srt, decoded)
        assertFalse(decoded.contains('\uFFFD'))
    }

    @Test
    fun decodesWindows1252PortugueseWithoutLanguageHint() {
        val body = srt.toByteArray(Charset.forName("windows-1252")).toResponseBody(null)

        assertEquals(srt, AutoSyncSubtitleHttp.readResponseBodyLimited(body, maxBytes = 1 shl 20, languageHint = null))
    }

    @Test
    fun keepsUtf8SubtitlesUnchanged() {
        val body = srt.toByteArray(Charsets.UTF_8).toResponseBody("text/plain".toMediaType())

        assertEquals(srt, AutoSyncSubtitleHttp.readResponseBodyLimited(body, maxBytes = 1 shl 20, languageHint = "pt"))
    }

    @Test
    fun playerAndAutoSyncReadTheSameSubtitleFromAMislabeledZip() {
        val bytes = srt.toByteArray(Charset.forName("windows-1252"))
        val archive = zip("notes.nfo" to byteArrayOf(1), "__MACOSX/._movie.srt" to byteArrayOf(2), "subs/movie.SRT" to bytes)
        val mime = "application/x-subrip".toMediaType()
        val plain = SubtitleDownloadBody.decode(bytes.toResponseBody(mime), "pt")
        val player = SubtitleDownloadBody.decode(archive.toResponseBody(mime), "pt")
        val sync = AutoSyncSubtitleHttp.readResponseBodyLimited(archive.toResponseBody(mime), 4096, "pt")
        assertEquals(srt, player)
        assertEquals(plain, sync)
        val cue = AutoSyncSubtitleCueParser.parse(sync, "subtitle.srt").single()
        assertEquals(1000L, cue.startTimeMs)
        assertEquals(2000L, cue.endTimeMs)
    }

    @Test
    fun usesTheLargestOfSeveralSubtitlesAndTheFirstOfEqualOnes() {
        val forced = "1\n00:00:05,000 --> 00:00:06,000\nForced\n"
        val full = srt + "\n2\n00:00:03,000 --> 00:00:04,000\nFull\n"
        val other = full.replace("Full", "Same")
        val archive = zip("forced.srt" to forced.toByteArray(), "full.srt" to full.toByteArray(), "other.srt" to other.toByteArray())

        assertEquals(full, SubtitleDownloadBody.decode(archive.toResponseBody(null), "pt"))
        assertEquals(full, AutoSyncSubtitleHttp.readResponseBodyLimited(archive.toResponseBody(null), 4096, "pt"))
    }

    @Test
    fun reportsArchivesWithoutAReadableSubtitle() {
        val rar = byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1a, 0x07, 0x01, 0x00)
        val sevenZip = byteArrayOf(0x37, 0x7a, 0xbc.toByte(), 0xaf.toByte(), 0x27, 0x1c, 0x00, 0x04)
        val cases = listOf(
            rar to SubtitleArchiveException.Reason.UNSUPPORTED_FORMAT,
            sevenZip to SubtitleArchiveException.Reason.UNSUPPORTED_FORMAT,
            zip() to SubtitleArchiveException.Reason.NO_SUBTITLE,
            zip("notes.nfo" to byteArrayOf(1), "movie.sub" to byteArrayOf(2)) to SubtitleArchiveException.Reason.NO_SUBTITLE,
        )
        for ((bytes, reason) in cases) {
            val error = assertThrows(SubtitleArchiveException::class.java) {
                SubtitleDownloadBody.decode(bytes.toResponseBody(null), "pt")
            }
            assertEquals(reason, error.reason)
        }
    }

    @Test
    fun enforcesAutoSyncLimitOnBothDownloadedAndExtractedBytes() {
        val plain = ByteArray(4097)
        for (bytes in listOf(plain, zip("movie.srt" to plain))) {
            assertThrows(IOException::class.java) {
                AutoSyncSubtitleHttp.readResponseBodyLimited(bytes.toResponseBody(null), 4096, "pt")
            }
        }
    }

    private fun zip(vararg entries: Pair<String, ByteArray>): ByteArray {
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            for ((name, bytes) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return output.toByteArray()
    }
}
