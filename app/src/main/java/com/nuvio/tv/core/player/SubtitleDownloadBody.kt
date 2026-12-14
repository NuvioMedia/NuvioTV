package com.nuvio.tv.core.player

import okhttp3.ResponseBody
import okio.Buffer
import okio.ByteString.Companion.decodeHex
import java.io.IOException
import java.util.zip.ZipInputStream

/** A subtitle archive that gives no usable subtitle. Downloading it again gives the same result. */
internal class SubtitleArchiveException(val reason: Reason, message: String) : IOException(message) {
    enum class Reason { UNSUPPORTED_FORMAT, NO_SUBTITLE, TOO_LARGE }
}

/** The episode being played, used to pick its subtitle from a season pack. [season] is null when unknown. */
data class SubtitleEpisode(val season: Int?, val episode: Int)

/**
 * Reads a downloaded subtitle as text. Some addons serve a ZIP under a subtitle URL and MIME type, so the body is
 * recognised by its signature and the subtitle is extracted in memory.
 *
 * A ZIP with one subtitle gives that subtitle. With several, entries named after an episode (`S01E02`, `1x02`,
 * `E02`) make it a pack: only the playing [SubtitleEpisode]'s entries count, and none means no subtitle rather than
 * another episode's. Otherwise the largest is used: forced-only files are small, and AutoSync can align one made
 * for another release. Equal sizes keep the first, so every caller picks the same file.
 */
internal object SubtitleDownloadBody {
    private val zipHeader = "504b0304".decodeHex()
    private val emptyZipHeader = "504b0506".decodeHex()
    private val unsupportedArchiveHeaders = listOf("526172211a07".decodeHex(), "377abcaf271c".decodeHex())
    private val textExtensions = setOf("srt", "vtt", "webvtt", "ass", "ssa", "ttml", "dfxp")
    private const val MAX_ARCHIVE_BYTES = 8 * 1024 * 1024
    private const val MAX_ARCHIVE_ENTRIES = 256

    fun decode(
        body: ResponseBody,
        languageHint: String?,
        maxBytes: Int? = null,
        episode: SubtitleEpisode? = null,
    ): String {
        val source = body.source()
        if (unsupportedArchiveHeaders.any { source.rangeEquals(0, it) }) {
            throw SubtitleArchiveException(SubtitleArchiveException.Reason.UNSUPPORTED_FORMAT, "Subtitle is in a RAR or 7z archive")
        }
        val zipped = source.rangeEquals(0, zipHeader) || source.rangeEquals(0, emptyZipHeader)
        val archiveLimit = minOf(maxBytes ?: MAX_ARCHIVE_BYTES, MAX_ARCHIVE_BYTES)
        val limit = if (zipped) archiveLimit else maxBytes
        if (limit != null && source.request(limit.toLong() + 1)) {
            if (zipped) tooLarge("Subtitle ZIP exceeds $limit bytes")
            throw IOException("Subtitle response exceeded $limit bytes")
        }
        val bytes = body.bytes()
        val subtitle = if (zipped) extractSubtitle(bytes, archiveLimit, episode) else bytes
        return SubtitleCharsetDetector.decode(subtitle, languageHint = languageHint)
    }

    private fun extractSubtitle(archive: ByteArray, limit: Int, episode: SubtitleEpisode?): ByteArray {
        var largest: ByteArray? = null
        var largestForEpisode: ByteArray? = null
        var subtitles = 0
        var episodeNamed = 0
        var entries = 0
        var expandedBytes = 0
        val chunk = ByteArray(DEFAULT_BUFFER_SIZE)
        // Legacy ZIP names may use a local code page. Only ASCII extensions and episode tags matter here.
        ZipInputStream(archive.inputStream(), Charsets.ISO_8859_1).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (++entries > MAX_ARCHIVE_ENTRIES) tooLarge("Too many entries in subtitle ZIP")
                val fileName = subtitleFileName(entry.name, entry.isDirectory)
                val output = if (fileName != null) Buffer() else null
                // Reading skipped entries explicitly also bounds work spent inflating attachments.
                while (true) {
                    val count = zip.read(chunk)
                    if (count < 0) break
                    expandedBytes += count
                    if (expandedBytes > MAX_ARCHIVE_BYTES) tooLarge("Subtitle ZIP exceeds expansion limit")
                    if (output != null) {
                        if (output.size + count > limit) tooLarge("Subtitle in ZIP exceeds $limit bytes")
                        output.write(chunk, 0, count)
                    }
                }
                if (fileName == null || output == null) continue
                val bytes = output.readByteArray()
                subtitles++
                if (bytes.size > (largest?.size ?: -1)) largest = bytes
                val named = episode?.let { SubtitleEpisodeTag.parse(fileName) } ?: continue
                episodeNamed++
                if (named.matches(episode) && bytes.size > (largestForEpisode?.size ?: -1)) largestForEpisode = bytes
            }
        }
        if (subtitles > 1 && episodeNamed > 0) {
            return largestForEpisode ?: throw SubtitleArchiveException(
                SubtitleArchiveException.Reason.NO_SUBTITLE,
                "No subtitle for the playing episode in ZIP"
            )
        }
        return largest ?: throw SubtitleArchiveException(
            SubtitleArchiveException.Reason.NO_SUBTITLE,
            "No supported subtitle in ZIP"
        )
    }

    /** The entry's file name when it is a subtitle, or null for folders, other files and macOS metadata. */
    private fun subtitleFileName(name: String, isDirectory: Boolean): String? {
        if (isDirectory) return null
        val path = name.replace('\\', '/')
        val fileName = path.substringAfterLast('/')
        if (fileName.startsWith("._") || "__MACOSX" in path.split('/')) return null
        return fileName.takeIf { it.substringAfterLast('.', "").lowercase() in textExtensions }
    }

    private fun tooLarge(message: String): Nothing =
        throw SubtitleArchiveException(SubtitleArchiveException.Reason.TOO_LARGE, message)
}

/** The season and episodes a subtitle file name is tagged with, e.g. `S01E02`, `S01E02E03`, `1x02` or `E02`. */
internal data class SubtitleEpisodeTag(val season: Int?, val episodes: Set<Int>) {

    fun matches(playing: SubtitleEpisode): Boolean =
        playing.episode in episodes && (season == null || playing.season == null || season == playing.season)

    companion object {
        private val seasonEpisode =
            Regex("""(?i)(?<![a-z0-9])s(\d{1,2})[ ._-]*e(\d{1,3})(?:[ ._-]*e(\d{1,3}))?(?![0-9])""")
        private val crossEpisode = Regex("""(?i)(?<![a-z0-9])(\d{1,2})x(\d{2,3})(?![0-9])""")
        private val episodeOnly = Regex("""(?i)(?<![a-z0-9])(?:episode|ep|e)[ ._-]?(\d{1,3})(?![0-9])""")

        fun parse(fileName: String): SubtitleEpisodeTag? {
            seasonEpisode.find(fileName)?.let { match ->
                val (season, first, second) = match.destructured
                val episodes = listOfNotNull(first.toInt(), second.toIntOrNull()).toSet()
                return SubtitleEpisodeTag(season.toInt(), episodes)
            }
            crossEpisode.find(fileName)?.let { match ->
                val (season, episode) = match.destructured
                return SubtitleEpisodeTag(season.toInt(), setOf(episode.toInt()))
            }
            episodeOnly.find(fileName)?.let { match ->
                return SubtitleEpisodeTag(null, setOf(match.groupValues[1].toInt()))
            }
            return null
        }
    }
}
