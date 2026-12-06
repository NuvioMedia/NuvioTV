package com.nuvio.tv.core.debrid

import com.nuvio.tv.data.remote.dto.TorboxTorrentFileDto
import com.nuvio.tv.domain.model.StreamClientResolve
import com.nuvio.tv.domain.model.StreamClientResolveRaw
import com.nuvio.tv.domain.model.StreamClientResolveStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TorboxFileSelectorTest {
    private val selector = TorboxFileSelector()

    @Test
    fun `does not treat torrent index as torbox file id`() {
        val selected = selector.selectFile(
            files = listOf(
                file(id = 1, name = "wrong.mkv", size = 20),
                file(id = 9, name = "right.mkv", size = 10)
            ),
            resolve = resolve(fileIdx = 9),
            season = null,
            episode = null
        )

        assertNull(selected)
    }

    @Test
    fun `falls back to filename match`() {
        val selected = selector.selectFile(
            files = listOf(
                file(id = 1, name = "sample.mkv", size = 300),
                file(id = 2, name = "show.s01e02.1080p.mkv", size = 200)
            ),
            resolve = resolve(fileIdx = 88, filename = "show.s01e02.1080p.mkv"),
            season = null,
            episode = null
        )

        assertEquals(2, selected?.id)
    }

    @Test
    fun `falls back to episode pattern before largest video`() {
        val selected = selector.selectFile(
            files = listOf(
                file(id = 1, name = "show.s01e01.mkv", size = 800),
                file(id = 2, name = "show.s01e02.mkv", size = 300)
            ),
            resolve = resolve(fileIdx = null),
            season = 1,
            episode = 2
        )

        assertEquals(2, selected?.id)
    }

    @Test
    fun `falls back to largest playable video`() {
        val selected = selector.selectFile(
            files = listOf(
                file(id = 1, name = "small.txt", size = 900),
                file(id = 2, name = "small.mkv", size = 200),
                file(id = 3, name = "large.mp4", size = 500)
            ),
            resolve = resolve(fileIdx = null),
            season = null,
            episode = null
        )

        assertEquals(3, selected?.id)
    }

    @Test
    fun `matches absolute path when full name is missing`() {
        val files = listOf(
            TorboxTorrentFileDto(id = 1, absolutePath = "/Show/Season 1/Episode.mkv", shortName = "Episode.mkv"),
            TorboxTorrentFileDto(id = 2, absolutePath = "/Show/Season 2/Episode.mkv", shortName = "Episode.mkv"),
        )

        assertEquals(
            2,
            selector.selectFile(files, resolve(null, "Season 2/Episode.mkv"), null, null)?.id,
        )
    }

    @Test
    fun `supports short name only and video mime without extension`() {
        val files = listOf(
            TorboxTorrentFileDto(id = 1, shortName = "Show.S01E01.mkv"),
            TorboxTorrentFileDto(id = 2, name = "Show.S01E02", mimeType = "VIDEO/MATROSKA"),
        )

        assertEquals(1, selector.selectFile(files, resolve(null, "Show.S01E01.mkv"), null, null)?.id)
        assertEquals(2, selector.selectFile(files, resolve(null), 1, 2)?.id)
    }

    @Test
    fun `folder name hint without extension selects nested video`() {
        val release = "Movie 2026 4K 2160p WEB DL DUAL DDP5.1 H 265-GRP"
        val files = listOf(
            TorboxTorrentFileDto(id = 0, name = "$release/$release.mkv", shortName = null, absolutePath = null, mimeType = "video/x-matroska", size = 19_000),
        )

        assertEquals(0, selector.selectFile(files, resolve(null, release), null, null)?.id)
    }

    @Test
    fun `extensionless release hint picks main video over sample`() {
        val release = "Movie.2026.2160p.WEB-DL.DDP5.1.H.265-GRP"
        val files = listOf(
            file(id = 0, name = "$release/Sample/$release.sample.mkv", size = 50),
            file(id = 1, name = "$release/$release.mkv", size = 19_000),
        )

        assertEquals(1, selector.selectFile(files, resolve(null, release), null, null)?.id)
    }

    @Test
    fun `missed hint does not fall back to a lone playable sample`() {
        val files = listOf(
            file(id = 0, name = "Movie.2026/Movie.2026.rar", size = 19_000),
            file(id = 1, name = "Movie.2026/Sample/Movie.2026.sample.mkv", size = 50),
        )

        assertNull(selector.selectFile(files, resolve(null, "Movie.2026.mkv"), null, null))
    }

    @Test
    fun `missed hint does not select another episode when season is unknown`() {
        val files = listOf(file(id = 0, name = "Show.S01E04.mkv", size = 900))

        assertNull(selector.selectFile(files, resolve(null, "Show.S01E05.mkv"), null, 5))
    }

    @Test
    fun `strict match on any hint wins over extensionless match`() {
        val files = listOf(
            file(id = 0, name = "Rel/Rel.mkv", size = 900),
            file(id = 1, name = "Rel/Sample/Rel.mkv", size = 50),
        )
        val metadata = resolve(null, "Rel").copy(
            stream = StreamClientResolveStream(raw = rawFilename("Rel/Rel.mkv")),
        )

        assertEquals(0, selector.selectFile(files, metadata, null, null)?.id)
    }

    @Test
    fun `extensionless hint with folder matches only that folder`() {
        val files = listOf(
            file(id = 1, name = "Show/Season 1/Episode 02.mkv", size = 900),
            file(id = 2, name = "Show/Season 2/Episode 02.mkv", size = 900),
        )

        assertEquals(2, selector.selectFile(files, resolve(null, "Season 2/Episode 02"), null, null)?.id)
    }

    @Test
    fun `extensionless hint matches ampersand renamed file`() {
        val files = listOf(
            file(id = 0, name = "Tom and Jerry 2021 1080p/Tom and Jerry 2021 1080p.mkv", size = 900),
        )

        assertEquals(0, selector.selectFile(files, resolve(null, "Tom & Jerry 2021 1080p"), null, null)?.id)
    }

    @Test
    fun `release hint ending in a video-like token still matches`() {
        val release = "Movie.2026.720p.HD.TS"
        val files = listOf(file(id = 0, name = "$release/$release.mkv", size = 900))

        assertEquals(0, selector.selectFile(files, resolve(null, release), null, null)?.id)
    }

    @Test
    fun `extensionless hint ignores unknown suffixes on extensionless files`() {
        val files = listOf(
            TorboxTorrentFileDto(id = 0, name = "Movie.2026.1080p.Sample", shortName = null, absolutePath = null, mimeType = "video/x-matroska", size = 50),
            file(id = 1, name = "Pack/Movie.2026.1080p.mkv", size = 900),
        )

        assertEquals(1, selector.selectFile(files, resolve(null, "Movie.2026.1080p"), null, null)?.id)
    }

    private fun rawFilename(filename: String) = StreamClientResolveRaw(
        torrentName = null,
        filename = filename,
        size = null,
        folderSize = null,
        tracker = null,
        indexer = null,
        network = null,
        parsed = null,
    )

    private fun file(id: Int, name: String, size: Long): TorboxTorrentFileDto = TorboxTorrentFileDto(
        id = id,
        name = name,
        shortName = null,
        absolutePath = null,
        mimeType = null,
        size = size
    )

    private fun resolve(
        fileIdx: Int?,
        filename: String? = null
    ): StreamClientResolve = StreamClientResolve(
        type = "debrid",
        infoHash = "hash",
        fileIdx = fileIdx,
        magnetUri = "magnet:?xt=urn:btih:hash",
        sources = null,
        torrentName = "show",
        filename = filename,
        mediaType = "series",
        mediaId = "tt1:1:2",
        mediaOnlyId = "tt1",
        title = "show",
        season = null,
        episode = null,
        service = "torbox",
        serviceIndex = 0,
        serviceExtension = null,
        isCached = true
    )
}
