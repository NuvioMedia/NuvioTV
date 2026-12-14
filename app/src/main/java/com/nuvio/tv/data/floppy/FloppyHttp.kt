// Adapted from the Floppy tracker by ysosrs123 (Nuvio Arc, ysosrs123/NuvioTV-Fork, GPL-3.0),
// shared with permission: https://github.com/NuvioMedia/NuvioTV/pull/3811#issuecomment-6727730811
package com.nuvio.tv.data.floppy

import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.Buffer

enum class FloppyHttpMethod { GET, POST, DELETE }

class FloppyHttpRequest(
    val serverUrl: String,
    val method: FloppyHttpMethod,
    val path: String,
    val accessToken: String? = null,
    val form: Map<String, String>? = null,
    val json: String? = null,
    val query: Map<String, String> = emptyMap()
) {
    override fun toString(): String = "FloppyHttpRequest($method $path)"
}

class FloppyHttpResponse(val status: Int, val body: String)

fun interface FloppyHttpEngine {
    suspend fun execute(request: FloppyHttpRequest): FloppyHttpResponse
}

/**
 * Turns what the user typed into a server root, or null when it cannot be one.
 *
 * An explicit http or https scheme and any reverse-proxy base path are kept. A trailing `/api/v1`
 * (a pasted API URL) is dropped. With no scheme, a private or local address (LAN IP, `.local`,
 * a single-label host such as `floppy`) gets http, because a home server rarely has a certificate,
 * and anything else gets https.
 */
fun normalizeFloppyServerUrl(input: String): String? {
    val trimmed = input.trim().trimEnd('/')
    if (trimmed.isEmpty() || trimmed.any(Char::isWhitespace)) return null
    val explicit = "://" in trimmed
    val parsed = (if (explicit) trimmed else "http://$trimmed").toHttpUrlOrNull() ?: return null
    if (parsed.scheme != "http" && parsed.scheme != "https") return null
    if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty() || parsed.query != null || parsed.fragment != null) return null
    val url = if (!explicit && !isPrivateFloppyHost(parsed.host)) parsed.newBuilder().scheme("https").build() else parsed
    val segments = url.pathSegments.filter(String::isNotEmpty).let { parts ->
        when {
            parts.takeLast(2) == listOf("api", "v1") -> parts.dropLast(2)
            else -> parts
        }
    }
    val path = if (segments.isEmpty()) "" else segments.joinToString("/", prefix = "/")
    val host = if (':' in url.host) "[${url.host}]" else url.host
    val port = if (url.port != HttpUrl.defaultPort(url.scheme)) ":${url.port}" else ""
    return "${url.scheme}://$host$port$path"
}

/** True when the address sends traffic unencrypted, so the UI can say so. */
fun isPlainHttpFloppyUrl(serverUrl: String): Boolean = serverUrl.startsWith("http://", ignoreCase = true)

internal fun isPrivateFloppyHost(host: String): Boolean {
    val name = host.lowercase().trim('[', ']')
    if (name == "localhost" || name.endsWith(".local") || name.endsWith(".lan") ||
        name.endsWith(".home.arpa") || name.endsWith(".internal") || name.endsWith(".localdomain")
    ) return true
    val octets = name.split('.')
    if (octets.size == 4 && octets.all { part -> part.isNotEmpty() && part.all(Char::isDigit) && part.toIntOrNull()?.let { it in 0..255 } == true }) {
        val (a, b) = octets[0].toInt() to octets[1].toInt()
        return a == 10 || a == 127 || (a == 169 && b == 254) || (a == 172 && b in 16..31) ||
            (a == 192 && b == 168) || (a == 100 && b in 64..127)
    }
    if (':' in name) {
        return name == "::1" || name.startsWith("fe80:") || name.startsWith("fc") || name.startsWith("fd")
    }
    // A bare hostname with no dot cannot be a public DNS name.
    return '.' !in name
}

internal fun floppyUrl(
    serverUrl: String,
    path: String,
    query: Map<String, String> = emptyMap()
): HttpUrl {
    require(path.startsWith('/') && !path.startsWith("//") && path.none { it == '?' || it == '#' })
    val base = requireNotNull(serverUrl.toHttpUrlOrNull())
    val builder = base.newBuilder().encodedPath(base.encodedPath.trimEnd('/') + path).query(null).fragment(null)
    query.forEach { (key, value) -> builder.addQueryParameter(key, value) }
    return builder.build()
}

class OkHttpFloppyEngine(
    client: OkHttpClient,
    private val appVersion: String
) : FloppyHttpEngine {
    private val client = client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .build()

    override suspend fun execute(request: FloppyHttpRequest): FloppyHttpResponse =
        suspendCancellableCoroutine { continuation ->
            val call = client.newCall(buildRequest(request))
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) continuation.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    response.use {
                        try {
                            val body = response.body?.let { readBody(it.source()) }.orEmpty()
                            if (continuation.isActive) continuation.resume(FloppyHttpResponse(response.code, body))
                        } catch (error: IOException) {
                            if (continuation.isActive) continuation.resumeWithException(error)
                        }
                    }
                }
            })
        }

    internal fun buildRequest(request: FloppyHttpRequest): Request =
        Request.Builder()
            .url(floppyUrl(request.serverUrl, request.path, request.query))
            .header("Accept", "application/json")
            .header("User-Agent", "NuvioTV/$appVersion")
            .apply {
                request.accessToken?.let { header("Authorization", "Bearer $it") }
                when (request.method) {
                    FloppyHttpMethod.GET -> get()
                    FloppyHttpMethod.POST -> post(
                        request.form?.let { fields ->
                            FormBody.Builder().apply { fields.forEach { (key, value) -> add(key, value) } }.build()
                        } ?: request.json.orEmpty().toRequestBody(JSON)
                    )
                    FloppyHttpMethod.DELETE -> delete(request.json.orEmpty().toRequestBody(JSON))
                }
            }
            .build()

    private fun readBody(source: okio.BufferedSource): String {
        val buffer = Buffer()
        while (true) {
            val count = source.read(buffer, 8_192L)
            if (count == -1L) return buffer.readUtf8()
            if (buffer.size > MAX_BODY_BYTES) throw IOException("Floppy response too large")
        }
    }

    private companion object {
        val JSON = "application/json".toMediaType()
        const val MAX_BODY_BYTES = 2L * 1024L * 1024L
    }
}
