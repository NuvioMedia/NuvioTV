package com.nuvio.tv.core.usenet

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import com.nuvio.tv.R
import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.domain.model.Subtitle
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.KeyStore
import java.security.SecureRandom
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.coroutines.coroutineContext

/** Executes the APK-installed PIE binary using the same Android-supported
 * nativeLibraryDir mechanism as TorrServer. All media remains in the child.
 * Provider secrets only cross an authenticated loopback control request.
 */
class UsenetSidecar private constructor(private val context: Context) {
    init { UsenetStartupDiagnostics.initialize(context) }
    private val mutex = Mutex()
    private val cleanup = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val http = OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS).callTimeout(150, TimeUnit.SECONDS).build()
    private val liveStatsHttp = http.newBuilder().callTimeout(800, TimeUnit.MILLISECONDS).build()
    @Volatile private var process: Process? = null
    @Volatile private var processProfile: String? = null
    @Volatile private var enginePid = -1
    private var endpoint: String? = null
    @Volatile private var token: String? = null
    private var sessionId: String? = null
    @Volatile private var playbackUrl: String? = null
    @Volatile private var liveSession: Pair<String, List<String>>? = null
    private var idleStop: Job? = null
    private val retiredSessions = mutableSetOf<String>() // guarded by mutex
    /** A live session's servers, in the order its open sent them, and what it plays. */
    private class SessionStats(val servers: List<String>, val kind: ContentKind)
    /** By session id; the engine reports each session's providers when it closes. Guarded by mutex. */
    private val sessionStats = mutableMapOf<String, SessionStats>()
    private var retirementJob: Job? = null
    private val preparationGuard = Any()
    private var preparationJob: Job? = null
    private var preparationOwner: Any? = null
    private var preparationKey: PreparationKey? = null
    private var preparationGeneration: Any? = null
    // The existing session owns all parsed NZB metadata and cached article bytes.
    // These fields are protected by mutex; no second video cache is allocated.
    private var preparedStream: Stream? = null
    private var preparedKey: PreparationKey? = null
    private var preparedGeneration: Any? = null
    private var preparedExpiry: Job? = null

    private data class PreparationKey(
        val nzb: String?, val servers: List<String>?, val headers: Map<String, String>,
        val fileIdx: Int?, val selector: String?, val season: Int?, val episode: Int?,
        val configuration: UsenetConfiguration, val profileId: Int?
    )

    private fun preparationKey(stream: Stream, season: Int?, episode: Int?, profileId: Int?): PreparationKey {
        val configuration = UsenetSettings.read(context)
        val (engineSeason, engineEpisode) = engineEpisode(stream, season, episode)
        return PreparationKey(stream.nzbUrl, stream.servers?.toList(), nzbHeaders(stream, configuration), stream.fileIdx,
            stream.fileMustInclude, engineSeason, engineEpisode, configuration, profileId)
    }

    /**
     * The engine downloads the NZB with these. An addon's User-Agent, or a built-in indexer's own,
     * takes precedence over the download setting; searches have their own independent setting.
     */
    private fun nzbHeaders(stream: Stream, configuration: UsenetConfiguration): Map<String, String> {
        val headers = stream.behaviorHints?.proxyHeaders?.request.orEmpty().toMap()
        return if (headers.keys.any { it.equals(USER_AGENT, ignoreCase = true) }) headers
        else headers + (USER_AGENT to configuration.downloadAgent)
    }

    /** Start immediately. Only one candidate may own a prepared session. */
    fun prefetch(owner: Any, stream: Stream, season: Int?, episode: Int?, profileId: Int?): Job {
        val key = preparationKey(stream, season, episode, profileId)
        if (!key.configuration.prefetchResults) return Job().apply { complete() }
        return synchronized(preparationGuard) {
            if (preparationOwner === owner && preparationKey == key) return@synchronized preparationJob!!
            preparationJob?.cancel()
            preparationOwner = owner
            preparationKey = key
            val generation = Any()
            preparationGeneration = generation
            cleanup.launch {
                mutex.withLock {
                    if (!appForeground || !UsenetSettings.read(context).prefetchResults ||
                        (sessionId != null && preparedStream == null)) return@withLock
                    if (preparedStream != null) releaseSessionLocked()
                    try {
                        val resolved = openLocked(stream, season, episode, profileId)
                        preparedStream = resolved
                        preparedKey = key
                        preparedGeneration = generation
                        preparedExpiry = cleanup.launch {
                            delay(120_000)
                            mutex.withLock {
                                if (preparedGeneration === generation) {
                                    preparedExpiry = null
                                    releaseSessionLocked()
                                }
                            }
                        }
                    } catch (e: CancellationException) { throw e
                    } catch (_: Exception) {
                        // Optional preparation is silent; selecting it retries normally.
                    }
                }
            }.also { preparationJob = it }
        }
    }

    fun cancelPrefetch(owner: Any? = null): Job {
        val generation = synchronized(preparationGuard) {
            if (owner != null && preparationOwner !== owner) return Job().apply { complete() }
            preparationJob?.cancel()
            preparationJob = null; preparationOwner = null; preparationKey = null
            preparationGeneration.also { preparationGeneration = null }
        }
        return cleanup.launch { mutex.withLock {
            if (generation != null && preparedGeneration === generation) releaseSessionLocked()
        } }
    }
    private val startupReader = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "usenet-sidecar-io").apply { isDaemon = true }
    }

    /** Shares the resolve mutex so launch/Play cannot start duplicate children.
     * No NZB, provider credentials, or NNTP connections are needed to warm Go. */
    fun prewarm(): Job = cleanup.launch {
        mutex.withLock {
            if (sessionId != null) return@withLock
            if (!appForeground || !UsenetSettings.read(context).prewarmOnLaunch) {
                stopLocked()
                return@withLock
            }
            try {
                start()
                // Visibility can change while the blocking bootstrap runs.
                if (!appForeground) stopLocked()
            } catch (_: Exception) {
                // Optional startup must not crash browsing; Play can retry and
                // report its normal actionable error if the engine is missing.
                stopLocked()
            }
        }
    }

    /** Results have made Usenet relevant. Warm only Go/trust roots, bounded to
     * two idle minutes; full NZB/provider preparation remains opt-in. */
    fun prewarmForSources(): Job = cleanup.launch {
        mutex.withLock {
            if (!appForeground || sessionId != null) return@withLock
            try {
                start()
                if (!appForeground) { stopLocked(); return@withLock }
                if (!UsenetSettings.read(context).prewarmOnLaunch) {
                    idleStop = cleanup.launch {
                        delay(120_000)
                        mutex.withLock { if (sessionId == null) stopLocked() }
                    }
                }
            } catch (_: Exception) { stopLocked() }
        }
    }

    suspend fun resolve(stream: Stream, season: Int?, episode: Int?, profileId: Int? = null): Stream {
        var resolved: Stream? = null
        try {
            return withContext(Dispatchers.IO) {
                resolveLocked(stream, season, episode, profileId).also { resolved = it }
            }
        } catch (cancelled: CancellationException) {
            // withContext can discard a successful result when its caller is
            // cancelled during dispatcher handoff. No screen can own it then.
            release(resolved?.url)
            throw cancelled
        }
    }

    private suspend fun resolveLocked(stream: Stream, season: Int?, episode: Int?, profileId: Int?): Stream {
        val key = preparationKey(stream, season, episode, profileId)
        val selectionTrace = UsenetStartupDiagnostics.Trace(key.configuration.fastMkvStartup, key.configuration.fastNzbFetch)
        val pending = synchronized(preparationGuard) {
            if (preparationKey != key) preparationJob?.cancel()
            preparationJob
        }
        // Joining outside the session mutex lets a click share an in-flight open.
        pending?.join()
        return mutex.withLock {
            synchronized(preparationGuard) {
                if (preparationJob === pending) {
                    preparationJob = null; preparationOwner = null; preparationKey = null; preparationGeneration = null
                }
            }
            val cached = preparedStream
            if (cached != null && preparedKey == key && process?.let(::isRunning) == true) {
                clearPreparedLocked()
                selectionTrace.mark("prepared_session_reused")
                UsenetStartupDiagnostics.bind(requireNotNull(cached.url), selectionTrace, null)
                return@withLock cached
            }
            if (preparedStream != null) releaseSessionLocked()
            openLocked(stream, season, episode, profileId, selectionTrace)
        }
    }

    private suspend fun openLocked(stream: Stream, season: Int?, episode: Int?, profileId: Int?,
        selectionTrace: UsenetStartupDiagnostics.Trace? = null): Stream {
        val configuration = UsenetSettings.read(context)
        val trace = selectionTrace ?: UsenetStartupDiagnostics.Trace(configuration.fastMkvStartup, configuration.fastNzbFetch)
        var previousId = sessionId
        var openedId: String? = null
        return try {
            trace.mark("resolve_lock_acquired")
            start(trace)
            previousId = sessionId
            trace.mark("engine_ready")
            val request = JSONObject().apply {
                put("keepSessionId", previousId ?: "")
                // The NZB URL carries the indexer key, so profiles of one account share its cache
                // entry and a profile switch does not download it again (nzb.life refuses a repeat
                // download for 24 h). Profiles with their own keys still get their own entries.
                put("cacheScope", "unscoped")
                // Entries cached before that were scoped by profile; the engine adopts them instead
                // of downloading them again.
                put("legacyCacheScope", profileId?.toString() ?: "unscoped")
                put("nzbUrl", stream.nzbUrl)
                put("servers", JSONArray(stream.servers.orEmpty()))
                stream.fileIdx?.let { put("fileIdx", it) }
                stream.fileMustInclude?.let { put("fileMustInclude", it) }
                val (engineSeason, engineEpisode) = engineEpisode(stream, season, episode)
                engineSeason?.let { put("season", it) }
                engineEpisode?.let { put("episode", it) }
                put("headers", JSONObject(nzbHeaders(stream, configuration)))
                put("config", JSONObject().apply {
                    put("profile", configuration.profile)
                    put("readAhead", configuration.readAhead)
                    put("maxConnections", configuration.maxConnections)
                    put("fastMkvStartup", configuration.fastMkvStartup)
                    put("fastNzbFetch", configuration.fastNzbFetch)
                    put("cacheNzb", configuration.cacheNzb)
                    put("allowPrivateNetwork", configuration.allowPrivateNetwork)
                    put("holeFilling", configuration.holeFilling)
                    put("maxMissingArticles", configuration.maxMissingArticles)
                    put("maxConsecutiveMissing", configuration.maxConsecutiveMissing)
                })
            }
            trace.mark("session_request")
            val result = JSONObject(control("/sessions", request))
            trace.mark("session_response")
            val newId = result.getString("id")
            val newPath = result.getString("path")
            require(newId.matches(Regex("[0-9a-f]{48}")) && newPath.startsWith("/stream/$newId/"))
            openedId = newId
            // The engine reconciled abandoned sessions before this open.
            retiredSessions.clear()
            sessionStats.keys.retainAll(setOfNotNull(previousId))
            sessionStats[newId] = SessionStats(stream.servers.orEmpty(),
                if (episode != null) ContentKind.SHOW else ContentKind.MOVIE)
            val url = UsenetEngineUrls.stream(requireNotNull(endpoint), newId, newPath)
            val nativeSubtitles = result.optJSONArray("subtitles")?.let { items ->
                (0 until items.length()).map { index ->
                    val item = items.getJSONObject(index)
                    val subtitleId = item.getString("id")
                    require(subtitleId.toIntOrNull() != null)
                    Subtitle(id = "usenet-$newId-$subtitleId",
                        url = "$endpoint/subtitle/$newId/$subtitleId/${Uri.encode(item.getString("filename"))}",
                        lang = item.optString("lang", "und"), addonName = stream.addonName,
                        addonLogo = stream.addonLogo, isStreamProvided = true)
                }
            }.orEmpty()
            trace.mark("resolved")
            val resolved = stream.copy(
                url = url, nzbUrl = null, servers = null, externalUrl = null, infoHash = null,
                subtitles = stream.subtitles + nativeSubtitles,
                behaviorHints = (stream.behaviorHints ?: com.nuvio.tv.domain.model.StreamBehaviorHints(null, null, null, null)).copy(
                    proxyHeaders = null, filename = result.getString("filename"), videoSize = result.getLong("size")
                )
            )
            // Validate the entire response before replacing a working session.
            coroutineContext.ensureActive()
            sessionId = newId
            playbackUrl = url
            liveSession = url to stream.servers.orEmpty()
            UsenetStartupDiagnostics.bind(url, trace, result.optJSONObject("startup"))
            // Only an NZB the engine says it fetched counts as a download from the indexer.
            val nzbLookup = result.optJSONObject("startup")?.optJSONObject("nzbCache")?.optString("lookup")
            if (nzbLookup == "miss" || nzbLookup == "disabled") UsenetSourceStats.get(context).grabbed(stream.nzbUrl)
            previousId?.let(::retireSessionLocked)
            resolved
        } catch (e: Exception) {
            // Prefetches open here too, so a release found unplayable before it was chosen counts.
            (e as? UsenetPreparationException)?.failure?.let {
                UnplayableReleases.get(context).record(stream, it)
                if (it in UnplayableReleases.KINDS) UsenetSourceStats.get(context).unavailable(stream.nzbUrl)
            }
            // An open the engine refused never becomes a session to close: what its providers did,
            // such as the articles they lacked, came with the refusal.
            (e as? UsenetPreparationException)?.providers?.let { report ->
                runCatching {
                    UsenetSourceStats.get(context).providerSession(stream.servers.orEmpty(),
                        if (episode != null) ContentKind.SHOW else ContentKind.MOVIE, report,
                        refused = true, failure = (e as UsenetPreparationException).failure)
                }
            }
            if (e !is CancellationException) runCatching {
                Log.i("UsenetPrepare", "open failed source=\"${stream.name}\" release=\"${stream.title?.lineSequence()?.firstOrNull()}\" " +
                    "kind=${(e as? UsenetPreparationException)?.failure ?: "-"} error=${e.javaClass.simpleName}: " +
                    com.nuvio.tv.core.player.redacted(e.message.orEmpty()))
            }
            if (previousId != null && sessionId == previousId && process?.let(::isRunning) == true) {
                openedId?.let(::retireSessionLocked)
            } else {
                stopLocked()
            }
            throw e
        }
    }

    /** Retry bounded cleanup without delaying playback or swallowing ownership.
     * A later open also reconciles these IDs, including lost open responses. */
    private fun retireSessionLocked(id: String) {
        retiredSessions += id
        if (retirementJob?.isActive == true) return
        retirementJob = cleanup.launch {
            repeat(3) { attempt ->
                if (attempt > 0) delay(1_000L * attempt)
                mutex.withLock {
                    for (retired in retiredSessions.toList()) {
                        val answer = runCatching {
                            withTimeoutOrNull(2_000L) { control("/sessions/$retired", null, delete = true) }
                        }.getOrNull()
                        if (answer != null) {
                            retiredSessions.remove(retired)
                            reportSessionLocked(retired, answer)
                        }
                    }
                }
            }
        }
    }

    fun captureStartup(url: String) {
        cleanup.launch { mutex.withLock {
            if (url != playbackUrl) return@withLock
            val id = sessionId ?: return@withLock
            runCatching {
                val request = Request.Builder().url("$endpoint/sessions/$id/diagnostics")
                    .header("Authorization", "Bearer $token").get().build()
                // Diagnostics are optional and this holds the session lock: never wait long for them.
                http.newBuilder().callTimeout(5, TimeUnit.SECONDS).build().newCall(request).execute().use { response ->
                    if (response.isSuccessful) UsenetStartupDiagnostics.complete(url, JSONObject(response.body!!.string()))
                }
            }
        } }
    }

    fun liveStats(url: String): UsenetLiveStats? {
        if (url != playbackUrl) return null
        val diagnostics = UsenetEngineUrls.sessionDiagnostics(url) ?: return null
        val bearer = token ?: return null
        return runCatching {
            val request = Request.Builder().url(diagnostics).header("Authorization", "Bearer $bearer").get().build()
            liveStatsHttp.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use null
                val servers = liveSession?.takeIf { it.first == url }?.second.orEmpty()
                response.body?.string()?.let(UsenetLiveStats::parse)?.copy(servers = servers)
            }
        }.getOrNull()
    }

    /** Only release the session owned by the exiting player. An older screen must
     * not tear down a newer playback session during navigation. */
    fun release(url: String?) {
        cleanup.launch { mutex.withLock { if (url != null && url == playbackUrl) releaseSessionLocked() } }
    }

    fun releaseIfDifferent(nextUrl: String?) {
        if (nextUrl == null || !isSessionUrl(nextUrl)) cancelPrefetch()
        val previous = playbackUrl
        cleanup.launch { mutex.withLock { if (previous != null && playbackUrl == previous && previous != nextUrl) releaseSessionLocked() } }
    }

    private suspend fun releaseSessionLocked() {
        clearPreparedLocked()
        val id = sessionId
        sessionId = null; playbackUrl = null
        try {
            if (id != null) {
                val answer = withTimeoutOrNull(2_000L) { control("/sessions/$id", null, delete = true) }
                if (answer == null) { stopLocked(); return }
                reportSessionLocked(id, answer)
            }
        } catch (_: Exception) { stopLocked(); return }
        if (!appForeground) { stopLocked(); return }
        idleStop?.cancel()
        if (UsenetSettings.read(context).prewarmOnLaunch) { idleStop = null; return }
        // Keep the initialized Go runtime and trust roots across episode changes,
        // while dropping all provider sockets, credentials and article buffers.
        idleStop = cleanup.launch { delay(30_000); mutex.withLock { if (sessionId == null) stopLocked() } }
    }

    fun onAppBackgrounded() {
        cancelPrefetch()
        cleanup.launch { mutex.withLock { if (sessionId == null) stopLocked() } }
    }

    private fun clearPreparedLocked() {
        preparedExpiry?.cancel(); preparedExpiry = null
        preparedStream = null; preparedKey = null
        preparedGeneration = null
    }

    fun settingsChanged(): Job {
        // Invalidate unused sessions so a previously enabled warmer cannot bypass
        // a changed toggle. Playback that has already adopted its session continues.
        val invalidation = cancelPrefetch()
        return cleanup.launch {
            invalidation.join()
            mutex.withLock {
                if (!UsenetSettings.read(context).cacheNzb) {
                    File(context.cacheDir, "usenet-nzb").listFiles()?.forEach { it.delete() }
                }
            }
            prewarm().join()
        }
    }

    private fun start(trace: UsenetStartupDiagnostics.Trace? = null) {
        idleStop?.cancel(); idleStop = null
        val cfg = UsenetSettings.read(context)
        // A settings change must not restart the engine underneath the playing
        // source while its replacement is still being prepared. Apply the new
        // runtime memory target once no session owns this process.
        if (process?.let(::isRunning) == true && endpoint != null &&
            (processProfile == cfg.profile || sessionId != null)) {
            trace?.mark("sidecar_reused")
            return
        }
        trace?.mark("sidecar_starting")
        stopLocked()
        val binary = File(context.applicationInfo.nativeLibraryDir, ENGINE_BINARY)
        if (!binary.canExecute()) throw UsenetPreparationException(context.getString(R.string.usenet_engine_missing), UsenetPreparationException.Scope.ENGINE)
        val secret = ByteArray(32).also { SecureRandom().nextBytes(it) }
            .joinToString("") { "%02x".format(it) }
        // Go defaults to MADV_FREE on Android (MADV_DONTNEED only for GOOS=linux),
        // so memory the engine returns after a session stays in its RSS until the
        // kernel is under pressure. GODEBUG is read before main, hence set here.
        val child = ProcessBuilder(binary.absolutePath)
            .apply { environment()["GODEBUG"] = "madvdontneed=1" }
            .start()
        trace?.mark("sidecar_spawned")
        process = child
        processProfile = cfg.profile
        startupReader.execute { drainQuietly(child.errorStream) }
        val bootstrap = JSONObject().apply {
            put("token", secret)
            put("nzbCacheDir", File(context.cacheDir, "usenet-nzb").absolutePath)
            put("memoryMiB", memoryTargetMiB(cfg.profile))
            // Go cannot consistently locate Android's APEX trust store across
            // OS versions. Export the system trust manager's public CA certs.
            val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
            tmf.init(null as KeyStore?)
            val certs = (tmf.trustManagers.first { it is X509TrustManager } as X509TrustManager).acceptedIssuers
            put("certificates", JSONArray(certs.map { cert ->
                "-----BEGIN CERTIFICATE-----\n" + Base64.encodeToString(cert.encoded, Base64.NO_WRAP) + "\n-----END CERTIFICATE-----\n"
            }))
        }
        // Keep stdin open until stopLocked. Parent death closes the pipe and
        // causes the Go process to terminate even if onCleared never ran.
        child.outputStream.write((bootstrap.toString() + "\n").toByteArray())
        child.outputStream.flush()
        trace?.mark("sidecar_bootstrap_sent")
        val ready = startupReader.submit<String> { child.inputStream.bufferedReader().readLine() ?: throw IOException("Usenet engine exited before startup") }
        try {
            val record = JSONObject(ready.get(15, TimeUnit.SECONDS))
            require(record.getInt("protocol") == 1)
            val port = record.getInt("port"); require(port in 1..65535)
            endpoint = "http://127.0.0.1:$port"; token = secret
            UsenetEngineUrls.remember(port)
            trace?.mark("sidecar_ready")
        } catch (e: Exception) { ready.cancel(true); stopLocked(); throw UsenetPreparationException(context.getString(R.string.usenet_engine_start_failed), UsenetPreparationException.Scope.ENGINE) }
    }

    private suspend fun control(path: String, payload: JSONObject?, delete: Boolean = false): String {
        val request = Request.Builder().url("$endpoint$path").header("Authorization", "Bearer $token")
        if (delete) request.delete() else request.post(payload.toString().toRequestBody("application/json".toMediaType()))
        val call = http.newCall(request.build())
        return suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) { if (continuation.isActive) continuation.resumeWithException(UsenetPreparationException(context.getString(R.string.usenet_engine_connection_failed), UsenetPreparationException.Scope.ENGINE)) }
                override fun onResponse(call: Call, response: Response) {
                    try { response.use {
                        val text = it.body?.string().orEmpty()
                        if (!continuation.isActive) return
                        if (it.isSuccessful) continuation.resume(text)
                        else {
                            val failure = it.header("X-Usenet-Failure")
                            val scope = when (failure) {
                                "configuration" -> UsenetPreparationException.Scope.ENGINE
                                "provider" -> UsenetPreparationException.Scope.PROVIDER
                                // Busy can be the previous cancelled open still
                                // unwinding; it is not a permanent engine failure.
                                else -> UsenetPreparationException.Scope.SOURCE
                            }
                            continuation.resumeWithException(UsenetPreparationException(text.take(240).ifBlank { context.getString(R.string.usenet_engine_http_error, it.code) }, scope, failure,
                                providers = it.header("X-Usenet-Providers")))
                        }
                    } } catch (e: IOException) {
                        if (continuation.isActive) continuation.resumeWithException(IOException(context.getString(R.string.usenet_engine_interrupted)))
                    }
                }
            })
        }
    }

    /** Adds what a closed session's providers did, as the engine answered its close, to their statistics. */
    private fun reportSessionLocked(id: String, answer: String) {
        val session = sessionStats.remove(id) ?: return
        runCatching { UsenetSourceStats.get(context).providerSession(session.servers, session.kind, answer) }
    }

    private fun stopLocked() {
        retirementJob?.cancel(); retirementJob = null
        retiredSessions.clear()
        // A stopped engine reports nothing for its sessions.
        sessionStats.clear()
        clearPreparedLocked()
        idleStop?.cancel(); idleStop = null
        val child = process
        process = null; processProfile = null; endpoint = null; token = null; sessionId = null; playbackUrl = null
        if (child != null) {
            runCatching { child.outputStream.close() }
            // Process.isAlive / timed waitFor / destroyForcibly require API 26;
            // Nuvio also supports API 24 and 25 TVs. Android destroy sends SIGKILL.
            runCatching {
                val deadline = SystemClock.elapsedRealtime() + 2000
                while (isRunning(child) && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(20)
                if (isRunning(child)) child.destroy()
            }
            runCatching { child.inputStream.close() }; runCatching { child.errorStream.close() }
        }
    }

    internal fun engineMemory(): UsenetEngineMemory? {
        val profile = processProfile ?: return null
        if (process?.let(::isRunning) != true) return null
        val pid = enginePid.takeIf { it > 0 && isEngine(it) } ?: findEnginePid()?.also { enginePid = it } ?: return null
        val rssKb = runCatching { parseVmRssKb(File("/proc/$pid/status").readText()) }.getOrNull() ?: return null
        return UsenetEngineMemory(rssMiB = rssKb / 1024, targetMiB = memoryTargetMiB(profile), profile = profile)
    }

    companion object {
        private const val ENGINE_BINARY = "libnuvio_usenet.so"

        internal fun memoryTargetMiB(profile: String): Int = when (profile) {
            "low-memory" -> 96
            "throughput" -> 224
            else -> 144
        }

        internal fun parseVmRssKb(status: String): Long? = status.lineSequence()
            .firstOrNull { it.startsWith("VmRSS:") }
            ?.removePrefix("VmRSS:")?.trim()?.removeSuffix("kB")?.trim()?.toLongOrNull()

        private fun isEngine(pid: Int): Boolean =
            runCatching { File("/proc/$pid/cmdline").readText().contains(ENGINE_BINARY) }.getOrDefault(false)

        private fun findEnginePid(): Int? = File("/proc").list()?.asSequence()
            ?.mapNotNull { it.toIntOrNull() }
            ?.firstOrNull(::isEngine)

        private fun isRunning(child: Process): Boolean = try { child.exitValue(); false } catch (_: IllegalThreadStateException) { true }
        @Volatile private var instance: UsenetSidecar? = null
        @Volatile private var appForeground = true
        fun get(context: Context): UsenetSidecar = instance ?: synchronized(this) {
            instance ?: UsenetSidecar(context.applicationContext).also { instance = it }
        }
        fun peek(): UsenetSidecar? = instance
        fun onAppForegrounded() { appForeground = true }
        fun stopIdleOnBackground() { appForeground = false; instance?.onAppBackgrounded() }
        fun isSessionUrl(url: String): Boolean = UsenetEngineUrls.isSession(url)
        fun isSubtitleUrl(url: String): Boolean = UsenetEngineUrls.isSubtitle(url)

        /**
         * Reads the engine's stderr until it ends, keeping none of it: no credentials in Android logs.
         * Stopping the engine closes the stream under this read, which then throws; on an executor
         * thread an uncaught exception would kill the app.
         */
        internal fun drainQuietly(input: InputStream) {
            try {
                input.use { val bytes = ByteArray(4096); while (it.read(bytes) >= 0) Unit }
            } catch (_: IOException) {
            }
        }
    }
}

internal data class UsenetEngineMemory(val rssMiB: Long, val targetMiB: Int, val profile: String)
