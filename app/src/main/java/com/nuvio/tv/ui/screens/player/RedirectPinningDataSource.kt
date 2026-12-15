package com.nuvio.tv.ui.screens.player

import android.net.Uri
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.ByteBufferDataReader
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicReference

/**
 * Pins the resolved HTTP(S) target after a progressive stream follows a redirect so subsequent
 * byte-range opens (e.g. MKV Cues, MP4 moov, resume/user seeks) go straight to the serving CDN
 * instead of repeating the redirector round-trip on every open.
 *
 * If a pinned open fails with a non-cancellation [IOException] (e.g. expired signed URL, 403/410,
 * CDN edge error, or socket timeout), the pin is cleared and the open transparently falls back to
 * [requestedUrl], re-pinning the fresh redirect target if one is returned.
 */
@OptIn(UnstableApi::class)
internal class RedirectPinningDataSource private constructor(
    private val upstream: DataSource,
    private val requestedUrl: String,
    private val requestedHttpUrl: HttpUrl?,
    private val hasSensitiveAuthHeaders: Boolean,
    private val pinnedUri: AtomicReference<Uri?>
) : DataSource by upstream, ByteBufferDataReader {

    // Interface delegation only covers DataSource, so forward ByteBufferDataReader explicitly
    // for downstream callers (e.g. VOD cache / buffered readers).
    override fun supportsByteBufferRead(): Boolean =
        upstream is ByteBufferDataReader && upstream.supportsByteBufferRead()

    override fun read(buffer: ByteBuffer, length: Int): Int =
        (upstream as ByteBufferDataReader).read(buffer, length)

    override fun open(dataSpec: DataSpec): Long {
        if (!matchesRequestedUrl(dataSpec.uri)) {
            return upstream.open(dataSpec)
        }

        val candidate = pinnedUri.get()
        if (candidate != null) {
            val pinnedSpec = dataSpec.buildUpon().setUri(candidate).build()
            try {
                val length = upstream.open(pinnedSpec)
                maybePinResolvedUri(upstream.uri)
                return length
            } catch (e: IOException) {
                if (isOpenCancellation(e)) throw e
                pinnedUri.compareAndSet(candidate, null)
                runCatching { upstream.close() }
                Log.w(TAG, "Pinned redirect open failed (${e.javaClass.simpleName}); falling back to requested URL")
            }
        }

        val length = upstream.open(dataSpec)
        maybePinResolvedUri(upstream.uri)
        return length
    }

    private fun matchesRequestedUrl(uri: Uri): Boolean {
        val uriString = uri.toString()
        if (uriString == requestedUrl) return true
        val canonicalRequested = requestedHttpUrl?.toString() ?: return false
        return uriString.toHttpUrlOrNull()?.toString() == canonicalRequested
    }

    private fun maybePinResolvedUri(resolvedUri: Uri?) {
        if (resolvedUri == null) return
        val resolvedHttpUrl = resolvedUri.toString().toHttpUrlOrNull() ?: return
        val canonicalRequested = requestedHttpUrl?.toString()
        if (canonicalRequested != null && resolvedHttpUrl.toString() == canonicalRequested) return
        if (resolvedUri.toString() == requestedUrl) return
        if (hasSensitiveAuthHeaders && !sameOrigin(requestedHttpUrl, resolvedHttpUrl)) return
        pinnedUri.set(resolvedUri)
    }

    class Factory(
        private val upstream: DataSource.Factory,
        private val requestedUrl: String,
        requestHeaders: Map<String, String> = emptyMap()
    ) : DataSource.Factory {
        private val requestedHttpUrl: HttpUrl? = requestedUrl.toHttpUrlOrNull()
        private val hasSensitiveAuthHeaders: Boolean = requestHeaders.keys.any { key ->
            key.equals("Authorization", ignoreCase = true) || key.equals("Cookie", ignoreCase = true)
        }
        private val pinnedUri = AtomicReference<Uri?>(null)

        override fun createDataSource(): DataSource =
            RedirectPinningDataSource(
                upstream = upstream.createDataSource(),
                requestedUrl = requestedUrl,
                requestedHttpUrl = requestedHttpUrl,
                hasSensitiveAuthHeaders = hasSensitiveAuthHeaders,
                pinnedUri = pinnedUri
            )
    }

    companion object {
        private const val TAG = "RedirectPinningDS"

        internal fun isHttpUrl(url: String): Boolean {
            val scheme = url.toHttpUrlOrNull()?.scheme ?: return false
            return scheme == "http" || scheme == "https"
        }

        private fun sameOrigin(a: HttpUrl?, b: HttpUrl): Boolean =
            a != null && a.scheme == b.scheme && a.host == b.host && a.port == b.port

        internal fun isOpenCancellation(throwable: Throwable): Boolean {
            if (Thread.currentThread().isInterrupted) return true
            var current: Throwable? = throwable
            var depth = 0
            while (current != null && depth < 16) {
                if (current is InterruptedException) return true
                if (current is InterruptedIOException && current !is SocketTimeoutException) return true
                if (current is IOException && current.message.equals("Canceled", ignoreCase = true)) return true
                current = current.cause
                depth++
            }
            return false
        }
    }
}
