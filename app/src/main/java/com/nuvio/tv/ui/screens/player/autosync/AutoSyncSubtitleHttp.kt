package com.nuvio.tv.ui.screens.player.autosync

import androidx.annotation.VisibleForTesting
import com.nuvio.tv.core.player.SubtitleDownloadBody
import com.nuvio.tv.core.player.SubtitleEpisode
import com.nuvio.tv.ui.screens.player.PlayerPlaybackNetworking
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import java.io.IOException

/**
 * AutoSync-only subtitle HTTP path.
 *
 * Reuses Nuvio's existing OkHttp client and connection pool, but uses OkHttp's
 * asynchronous API so cancelling an AutoSync coroutine immediately cancels the
 * underlying network call. This deliberately does not modify Nuvio's shared
 * httpRequestRaw() behavior used by plugins and other features.
 */
internal object AutoSyncSubtitleHttp {
    suspend fun get(
        url: String,
        headers: Map<String, String>,
        maxResponseBodyBytes: Int,
        languageHint: String? = null,
        episode: SubtitleEpisode? = null,
    ): AutoSyncRawHttpResponse {
        val requestBuilder = Request.Builder()
            .url(url)
            .get()

        headers.forEach { (name, value) ->
            // Preserve Nuvio's raw-HTTP behavior: let OkHttp negotiate transparent
            // compression instead of forwarding caller-provided Accept-Encoding.
            if (!name.equals("Accept-Encoding", ignoreCase = true)) {
                requestBuilder.header(name, value)
            }
        }

        val call = PlayerPlaybackNetworking.playbackHttpClient.newCall(requestBuilder.build())

        return suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation {
                call.cancel()
            }

            call.enqueue(
                object : Callback {
                    override fun onFailure(call: Call, error: IOException) {
                        if (!continuation.isActive) return

                        val failure =
                            if (call.isCanceled()) {
                                CancellationException(
                                    "Cancelled AutoSync subtitle HTTP request",
                                ).also { it.initCause(error) }
                            } else {
                                error
                            }
                        continuation.resumeWith(Result.failure(failure))
                    }

                    override fun onResponse(call: Call, response: Response) {
                        if (!continuation.isActive) {
                            response.close()
                            return
                        }

                        try {
                            val result = response.use { current ->
                                AutoSyncRawHttpResponse(
                                    status = current.code,
                                    statusText = current.message,
                                    url = current.request.url.toString(),
                                    body = readResponseBodyLimited(
                                        body = current.body.takeIf { current.isSuccessful },
                                        maxBytes = maxResponseBodyBytes,
                                        languageHint = languageHint,
                                        episode = episode,
                                    ),
                                    headers = current.headers
                                        .toMultimap()
                                        .mapValues { (_, values) -> values.joinToString(",") }
                                        .mapKeys { (name, _) -> name.lowercase() },
                                )
                            }

                            if (continuation.isActive) {
                                continuation.resumeWith(Result.success(result))
                            }
                        } catch (error: Throwable) {
                            if (!continuation.isActive) return

                            val failure =
                                if (call.isCanceled() && error !is CancellationException) {
                                    CancellationException(
                                        "Cancelled AutoSync subtitle HTTP request",
                                    ).also { it.initCause(error) }
                                } else {
                                    error
                                }
                            continuation.resumeWith(Result.failure(failure))
                        }
                    }
                },
            )
        }
    }

    @VisibleForTesting
    internal fun readResponseBodyLimited(
        body: ResponseBody?,
        maxBytes: Int,
        languageHint: String?,
        episode: SubtitleEpisode? = null,
    ): String = body?.let { SubtitleDownloadBody.decode(it, languageHint, maxBytes, episode) }.orEmpty()
}

internal data class AutoSyncRawHttpResponse(
    val status: Int,
    val statusText: String,
    val url: String,
    val body: String,
    val headers: Map<String, String>,
)

