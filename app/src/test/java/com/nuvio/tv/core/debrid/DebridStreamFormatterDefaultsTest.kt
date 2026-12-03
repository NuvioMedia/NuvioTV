package com.nuvio.tv.core.debrid

import com.nuvio.tv.domain.model.DebridSettings
import org.junit.Assert.assertEquals
import org.junit.Test

class DebridStreamFormatterDefaultsTest {
    private val formatter = DebridStreamFormatter(DebridStreamTemplateEngine())
    private val defaults = DebridSettings(streamNameTemplate = DebridStreamFormatterDefaults.NAME_TEMPLATE,
        streamDescriptionTemplate = DebridStreamFormatterDefaults.DESCRIPTION_TEMPLATE)
    /** The default templates before they told built-in Usenet and media server results apart. */
    private val previous = DebridSettings(
        streamNameTemplate = "{stream.resolution::=2160p[\"4K \"||\"\"]}{stream.resolution::=1440p[\"QHD \"||\"\"]}{stream.resolution::=1080p[\"FHD \"||\"\"]}{stream.resolution::=720p[\"HD \"||\"\"]}{stream.resolution::exists[\"\"||\"Direct \"]}{service.shortName::exists[\"{service.shortName} \"||\"Debrid \"]}Instant",
        streamDescriptionTemplate = "{stream.title::exists[\"{stream.title::title} \"||\"\"]}{stream.year::exists[\"({stream.year})\"||\"\"]}\n{stream.quality::exists[\"{stream.quality} \"||\"\"]}{stream.visualTags::exists[\"{stream.visualTags::join(' | ')} \"||\"\"]}{stream.encode::exists[\"{stream.encode} \"||\"\"]}\n{stream.audioTags::exists[\"{stream.audioTags::join(' | ')}\"||\"\"]}{stream.audioTags::exists::and::stream.audioChannels::exists[\" | \"||\"\"]}{stream.audioChannels::exists[\"{stream.audioChannels::join(' | ')}\"||\"\"]}\n{stream.size::>0[\"{stream.size::bytes} \"||\"\"]}{stream.releaseGroup::exists[\"{stream.releaseGroup} \"||\"\"]}{stream.indexer::exists[\"{stream.indexer}\"||\"\"]}\n{service.cached::istrue[\"Ready\"||\"Not Ready\"]}{service.shortName::exists[\" ({service.shortName})\"||\"\"]}{stream.filename::exists[\"\n{stream.filename}\"||\"\"]}"
    )

    private fun values(type: String?, cached: Boolean?, service: String?, filename: String? = "Movie.2024.1080p.WEB-DL.mkv") =
        mapOf(
            "stream.title" to "movie", "stream.year" to 2024, "stream.resolution" to "1080p", "stream.quality" to "WEB-DL",
            "stream.visualTags" to listOf("HDR10"), "stream.encode" to "HEVC", "stream.audioTags" to listOf("DD+"),
            "stream.audioChannels" to listOf("5.1"), "stream.size" to DebridTemplateBytes(4L shl 30),
            "stream.releaseGroup" to "GRP", "stream.indexer" to null, "stream.filename" to filename,
            "stream.type" to type, "service.cached" to cached, "service.shortName" to service
        )

    @Test fun `the defaults show any other result exactly as before`() {
        listOf(
            values("Debrid", cached = true, service = "TB"),
            values("Debrid", cached = false, service = "RD"),
            values("Debrid", cached = null, service = null),
            values("p2p", cached = null, service = null, filename = null),
            values("", cached = true, service = "PM"),
            values(null, cached = true, service = "AD")
        ).forEach { values ->
            assertEquals(values.toString(), formatter.render(previous, values), formatter.render(defaults, values))
        }
    }

    @Test fun `the defaults show built-in Usenet and media server results without the debrid cache`() {
        val (usenetName, usenetDescription) = formatter.render(defaults, values("usenet", cached = false, service = "Usenet"))
        assertEquals("FHD Usenet", usenetName)
        assertEquals("Usenet", usenetDescription.lines()[4])
        val (serverName, serverDescription) = formatter.render(defaults, values("server", cached = true, service = "Plex"))
        assertEquals("FHD Plex", serverName)
        assertEquals("Plex", serverDescription.lines()[4])
    }
}
