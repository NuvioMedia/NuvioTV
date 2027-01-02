package com.nuvio.tv.ui.screens.player

import com.nuvio.tv.core.plugin.ExpiringLink
import com.nuvio.tv.core.plugin.ExpiringLinks
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID

private const val MAX_REQUEST_HEAD_CHARS = 64 * 1024

/** The relay of the stream that plays now, if its link expires. */
internal class ExpiringLinkRelays {
    private var sourceUrl: String? = null
    private var relay: ExpiringLinkRelay? = null

    /** Called off the main thread when a link could not be renewed. */
    @Volatile
    var onFailed: () -> Unit = {}

    /** What the player opens for [url]: a relay when its link expires, otherwise [url] itself. */
    @Synchronized
    fun playbackUrl(url: String, headers: Map<String, String>): String {
        // A rebuilt player goes on with the links renewed so far.
        relay?.takeIf { sourceUrl == url && !it.failed }?.let { return it.url }
        release()
        val link = ExpiringLinks.find(url) ?: return url
        sourceUrl = url
        return ExpiringLinkRelay(link, headers) { onFailed() }.also { relay = it }.url
    }

    @Synchronized
    fun release() {
        relay?.close()
        relay = null
        sourceUrl = null
    }
}

/** Serves an [ExpiringHlsSession] to the player: playlists and redirects, never video. */
internal class ExpiringLinkRelay(
    private val link: ExpiringLink,
    headers: Map<String, String>,
    onFailed: () -> Unit
) : AutoCloseable {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val client by lazy { PlayerPlaybackNetworking.createHttpClient(headers) }
    private val session = ExpiringHlsSession(link, scope, onFailed = { onFailed() }) { fetchHlsDocument(client, it) }
    private val root = "/${UUID.randomUUID()}/"
    private val server = LoopbackServer(scope, ::respond)

    val failed: Boolean get() = session.failed

    val url = "http://127.0.0.1:${server.port}${root}p/0/stream.m3u8"

    private suspend fun respond(requestHead: String): ByteArray {
        val path = requestHead.substringBefore('\r').split(' ').getOrNull(1).orEmpty()
        val reply = try {
            when {
                !path.startsWith(root) -> ExpiringHlsReply.NotFound
                // Not an HLS stream: it plays as it is.
                path.startsWith("${root}p/0/") && !session.open() -> ExpiringHlsReply.Redirect(link.url)
                else -> session.reply(path.removePrefix(root))
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            ExpiringHlsReply.Unavailable
        }
        return when (reply) {
            is ExpiringHlsReply.Playlist ->
                httpResponse("200 OK", reply.text, "Content-Type: application/vnd.apple.mpegurl")
            is ExpiringHlsReply.Redirect -> httpResponse("302 Found", "", "Location: ${reply.url}")
            ExpiringHlsReply.NotFound -> httpResponse("404 Not Found")
            ExpiringHlsReply.Unavailable -> httpResponse("410 Gone")
        }
    }

    private fun httpResponse(status: String, text: String = "", vararg headers: String): ByteArray {
        val body = text.encodeToByteArray()
        val head = listOf("HTTP/1.1 $status", *headers, "Content-Length: ${body.size}", "Cache-Control: no-store", "Connection: close")
        return head.joinToString("\r\n", postfix = "\r\n\r\n").encodeToByteArray() + body
    }

    override fun close() {
        scope.cancel()
        server.close()
    }
}

/**
 * A small HTTP server on the loopback interface. [respond] gets the request head and returns the
 * whole response, after which the connection is closed. It stops with [scope] and [close].
 */
internal class LoopbackServer(
    scope: CoroutineScope,
    private val respond: suspend (requestHead: String) -> ByteArray,
) : AutoCloseable {
    private val socket = ServerSocket(0, 0, InetAddress.getByName("127.0.0.1"))

    val port: Int = socket.localPort

    init {
        scope.launch(Dispatchers.IO) {
            while (isActive) {
                val connection = try {
                    socket.accept()
                } catch (_: IOException) {
                    break
                }
                scope.launch(Dispatchers.IO) {
                    try {
                        connection.use { answer(it) }
                    } catch (_: IOException) {
                        // The player closed the connection.
                    }
                }
            }
        }
    }

    private suspend fun answer(connection: Socket) {
        val reader = connection.getInputStream().bufferedReader(Charsets.ISO_8859_1)
        val head = StringBuilder()
        while (!head.endsWith("\r\n\r\n")) {
            val next = reader.read()
            if (next < 0 || head.length >= MAX_REQUEST_HEAD_CHARS) return
            head.append(next.toChar())
        }
        connection.getOutputStream().write(respond(head.toString()))
    }

    override fun close() = socket.close()
}
