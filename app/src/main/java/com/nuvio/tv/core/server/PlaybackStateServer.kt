package com.nuvio.tv.core.server

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import fi.iki.elonen.NanoHTTPD
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Serves the currently playing item as JSON over LAN HTTP so external
 * automation (Home Assistant, EQ switchers) can react to the exact audio and
 * subtitle tracks selected in the player - details the MediaSession does not
 * carry (codec, subtitle language, engine).
 *
 * Lifecycle: the full-screen player acquires the server on open and releases
 * it on close (see PlayerViewModel), so it only listens while something plays.
 *
 * GET http://<tv-ip>:<port>/playback?token=<token>
 *   {"playing":true,"engine":"exo","title":"Jurassic Park","year":"1993",
 *    "filename":"...mkv","audio":{"raw_codec":"DTS","codec":"DTS-X",
 *    "language":"en","channels":8,"profiles":["DTS:X"]},
 *    "subtitles":{"language":"de","name":"German","source":"container"}}
 *
 * The token is generated once per install, persisted in SharedPreferences and
 * printed to logcat when the server starts (adb logcat -s PlaybackStateServer).
 * Codec labels in "audio.codec" follow the fixed catalogue in
 * [PlaybackCodecCatalog]; "audio.raw_codec" is what the player itself reports.
 */
class PlaybackStateServer(
    private val token: String,
    private val snapshotProvider: () -> String,
    bindAddress: String,
    port: Int
) : NanoHTTPD(bindAddress, port) {

    override fun serve(session: IHTTPSession): Response {
        if (session.method != Method.GET || session.uri != "/playback") {
            return newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "Not found")
        }
        val provided = session.parameters["token"]?.firstOrNull() ?: tokenHeader(session)
        if (!tokenMatches(token, provided)) {
            return newFixedLengthResponse(Response.Status.FORBIDDEN, MIME_PLAINTEXT, "Invalid token")
        }
        val json = snapshotOnMain()
            ?: return newFixedLengthResponse(
                Response.Status.SERVICE_UNAVAILABLE,
                MIME_PLAINTEXT,
                "Player did not respond in time"
            )
        return newFixedLengthResponse(Response.Status.OK, "application/json; charset=utf-8", json)
    }

    /**
     * Media3 players are single-threaded and the snapshot reads their current
     * tracks, so it must be built on the application thread, while HTTP
     * handling runs on NanoHTTPD worker threads. The hop is bounded by
     * [MAIN_THREAD_TIMEOUT_MS] so a stuck player answers 503 instead of
     * hanging the request.
     */
    private fun snapshotOnMain(): String? {
        if (Looper.myLooper() == Looper.getMainLooper()) return runCatching(snapshotProvider).getOrNull()
        val latch = CountDownLatch(1)
        var result: String? = null
        val posted = Handler(Looper.getMainLooper()).post {
            result = runCatching(snapshotProvider).getOrNull()
            latch.countDown()
        }
        if (!posted || !latch.await(MAIN_THREAD_TIMEOUT_MS, TimeUnit.MILLISECONDS)) return null
        return result
    }

    private fun tokenHeader(session: IHTTPSession): String? =
        session.headers.entries.firstOrNull { it.key.equals("x-nuvio-token", ignoreCase = true) }?.value

    companion object {
        const val DEFAULT_PORT = 8095
        private const val MAIN_THREAD_TIMEOUT_MS = 2000L
        private const val TAG = "PlaybackStateServer"
        private const val PREFS_NAME = "playback_state_server"
        private const val PREF_TOKEN = "token"
        private const val MAX_PORT_ATTEMPTS = 10
        private const val ALL_INTERFACES = "0.0.0.0"

        @Volatile
        private var running: PlaybackStateServer? = null

        @Volatile
        private var clients = 0

        /**
         * Constant-time token compare over equal-length strings.
         */
        fun tokenMatches(expected: String, provided: String?): Boolean =
            provided != null && provided.length == expected.length &&
                expected.indices.all { expected[it] == provided[it] }

        /** Reads or lazily creates the per-install token. */
        fun token(context: Context): String {
            val prefs = context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs.getString(PREF_TOKEN, null)?.let { return it }
            return UUID.randomUUID().toString().replace("-", "").take(16).also {
                prefs.edit().putString(PREF_TOKEN, it).apply()
            }
        }

        /**
         * Starts the server once if it is not running and registers this client.
         * The snapshot is pulled from [snapshotProvider] per request, so track
         * or selection changes never restart anything.
         */
        @Synchronized
        fun acquire(context: Context, snapshotProvider: () -> String) {
            clients++
            if (running != null) return
            val token = token(context)
            val lanAddress = runCatching { DeviceIpAddress.get(context) }.getOrNull()?.takeIf { it.isNotBlank() }
            // Prefer the LAN interface; fall back to all interfaces (still token-gated)
            // when the address is unknown or already taken.
            val bindOrder = listOfNotNull(lanAddress, ALL_INTERFACES)
            for (bind in bindOrder) {
                for (port in DEFAULT_PORT until DEFAULT_PORT + MAX_PORT_ATTEMPTS) {
                    val server = PlaybackStateServer(token, snapshotProvider, bind, port)
                    if (runCatching { server.start(SOCKET_READ_TIMEOUT, false) }.isFailure) continue
                    running = server
                    Log.i(TAG, "Playback state server on http://${bind ?: ALL_INTERFACES}:$port/playback?token=$token")
                    return
                }
            }
            Log.w(TAG, "Could not start playback state server on ports $DEFAULT_PORT..${DEFAULT_PORT + MAX_PORT_ATTEMPTS - 1}")
        }

        /** Stops the server when the last player client releases it. */
        @Synchronized
        fun release() {
            clients = (clients - 1).coerceAtLeast(0)
            if (clients > 0) return
            val server = running ?: return
            running = null
            runCatching { server.stop() }
        }
    }
}

/**
 * Pure JSON snapshot builder, separated from the Android wiring so it is
 * unit-testable. All display strings are engine-agnostic.
 */
object PlaybackStateSnapshot {

    /**
     * @param subtitleSource "container", "addon", "external" or null when no subtitle is active.
     */
    fun buildJson(
        playing: Boolean,
        buffering: Boolean,
        engine: String,
        title: String?,
        contentName: String?,
        year: String?,
        contentType: String?,
        season: Int?,
        episode: Int?,
        episodeTitle: String?,
        filename: String?,
        streamName: String?,
        audioCodecLabel: String?,
        audioProfiles: List<String>,
        audioLanguage: String?,
        audioChannelCount: Int?,
        subtitleLanguage: String?,
        subtitleName: String?,
        subtitleSource: String?,
        nowMs: Long
    ): String {
        val audio = linkedMapOf<String, Any?>(
            "raw_codec" to audioCodecLabel,
            "codec" to PlaybackCodecCatalog.catalogCodec(
                audioCodecLabel,
                audioProfiles,
                listOfNotNull(filename, streamName)
            ),
            "language" to audioLanguage,
            "channels" to audioChannelCount,
            "profiles" to audioProfiles
        )
        val subtitles = subtitleSource?.let {
            linkedMapOf<String, Any?>("language" to subtitleLanguage, "name" to subtitleName, "source" to it)
        }
        val root = linkedMapOf<String, Any?>(
            "playing" to playing,
            "buffering" to buffering,
            "engine" to engine,
            "title" to title,
            "content_name" to contentName,
            "year" to year,
            "content_type" to contentType,
            "season" to season,
            "episode" to episode,
            "episode_title" to episodeTitle,
            "filename" to filename,
            "stream_name" to streamName,
            "audio" to audio,
            "subtitles" to subtitles,
            "updated_at_ms" to nowMs
        )
        return GSON.toJson(root)
    }

    // serializeNulls keeps the JSON schema stable: consumers see explicit
    // nulls (e.g. "subtitles": null when no subtitle is on) instead of
    // missing keys.
    private val GSON = GsonBuilder().serializeNulls().create()
}
