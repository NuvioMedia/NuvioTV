package com.nuvio.tv.ui.screens.player

import java.net.URLEncoder

/** Cache inputs only. The probe always reads the original stream URL. */
internal data class AfrCacheIdentity(val url: String, val filename: String?)

internal fun afrCacheIdentity(
    isTorrentStream: Boolean,
    url: String,
    filename: String?,
    infoHash: String?,
    fileIdx: Int?
): AfrCacheIdentity {
    if (!isTorrentStream) return AfrCacheIdentity(url, filename)

    // All torrents share a loopback host and may have the same basename, even in one pack.
    val hash = infoHash?.trim()?.lowercase()
    val key = if (!hash.isNullOrBlank() && fileIdx != null && fileIdx >= 0) {
        "torrent://$hash/$fileIdx"
    } else {
        // FrameRateUtils drops the query on ordinary URLs. Here it may select the file.
        "torrent-proxy:${URLEncoder.encode(url, "UTF-8")}"
    }
    return AfrCacheIdentity(key, filename = null)
}
