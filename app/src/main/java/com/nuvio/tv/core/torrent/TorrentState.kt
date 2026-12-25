package com.nuvio.tv.core.torrent

import androidx.compose.runtime.Immutable

@Immutable
sealed class TorrentState {
    data object Idle : TorrentState()

    data class Connecting(
        val phase: String = "starting_engine",
        val downloadSpeed: Long = 0L,
        val uploadSpeed: Long = 0L,
        val peers: Int = 0,
        val seeds: Int = 0
    ) : TorrentState()

    data class Streaming(
        val localUrl: String,
        val infoHash: String,
        val fileIndex: Int,
        val downloadSpeed: Long,
        val uploadSpeed: Long,
        val peers: Int,
        val seeds: Int,
        val bufferProgress: Float,
        val totalProgress: Float,
        val downloadedBytes: Long = 0L,
        val verifiedBytes: Long = 0L,
        val deliveredBytes: Long = 0L
    ) : TorrentState() {
        val loadedBytes: Long
            get() = maxOf(downloadedBytes, deliveredBytes)
    }

    data class Error(val message: String) : TorrentState()
}
