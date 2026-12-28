package com.nuvio.tv.core.plugin

import android.util.Log
import com.dokar.quickjs.binding.asyncFunction
import com.dokar.quickjs.binding.define
import com.dokar.quickjs.binding.function
import com.dokar.quickjs.quickJs
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.nuvio.tv.BuildConfig
import com.nuvio.tv.domain.model.LocalScraperResult
import com.nuvio.tv.domain.model.Subtitle
import com.nuvio.tv.domain.model.toStreamAudioDelayLanguage
import com.nuvio.tv.domain.model.toStreamAudioDelayMs
import com.nuvio.tv.domain.model.toStreamClearKeys
import java.io.IOException
import java.net.URL
import java.util.Base64
import java.util.IdentityHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream
import java.util.zip.InflaterInputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.text.Charsets
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Headers
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.buffer
import okio.source
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.select.QueryParser

private const val TAG = "PluginRuntime"
private const val PLUGIN_TIMEOUT_MS = 60_000L
// Allow pending JS jobs to return partial results before the coroutine is cancelled.
private const val RESULT_DRAIN_MS = 1_000L
private const val MAX_FETCH_RESPONSE_BYTES = 1024 * 1024
private const val MAX_FETCH_BODY_CHARS = 1024 * 1024
private const val MAX_PLUGIN_REQUESTS = 16

@Singleton
class PluginRuntime @Inject constructor() {

    // Register synchronously: abort() or clearTimeout() can run before the
    // corresponding async JNI binding has even been dispatched.
    private class PluginTasks {
        private val pending = HashMap<Int, Job?>()
        private var nextId = 0
        private var closed = false

        @Synchronized
        fun open(): Int {
            if (closed) return 0
            val id = ++nextId
            pending[id] = null
            return id
        }

        @Synchronized
        fun start(id: Int, job: Job) {
            if (!pending.containsKey(id)) throw CancellationException("Plugin task cancelled")
            pending[id] = job
            job.ensureActive()
        }

        fun cancel(id: Int) {
            synchronized(this) { pending.remove(id) }?.cancel()
        }

        fun close() {
            val active = synchronized(this) {
                closed = true
                if (pending.isEmpty()) return
                pending.values.filterNotNull().also { pending.clear() }
            }
            active.forEach { it.cancel() }
        }

        suspend fun waitForTimer(id: Int, millis: Long): Boolean = runTask(id) {
            coroutineScope {
                start(id, coroutineContext.job)
                delay(millis.coerceAtLeast(1))
                true
            }
        } ?: false

        suspend inline fun <T> runTask(id: Int, block: () -> T): T? {
            if (synchronized(this) { !pending.containsKey(id) }) return null
            try {
                return block()
            } catch (e: CancellationException) {
                coroutineContext.ensureActive()
                if (synchronized(this) { pending.containsKey(id) }) throw e
                return null
            } finally {
                synchronized(this) { pending.remove(id) }
            }
        }
    }

    private val gson: Gson = GsonBuilder().create()

    private val fetchLimiter = PluginFetchLimiter()
    private val connectBudget = PluginConnectBudget()
    private val httpClient = OkHttpClient.Builder()
        .dns(com.nuvio.tv.core.network.IPv4FirstDns())
        .eventListenerFactory { connectBudget.listener() }
        // Share recently used origins across the next provider batch. A short
        // idle lifetime bounds socket retention when browsing stops.
        .connectionPool(okhttp3.ConnectionPool(10, 65, TimeUnit.SECONDS))
        .addInterceptor { chain ->
            val callTimeout = chain.call().timeout()
            val remaining = if (callTimeout.hasDeadline()) callTimeout.deadlineNanoTime() - System.nanoTime() else Long.MAX_VALUE
            chain.withConnectTimeout(connectBudget.timeoutMs(remaining), TimeUnit.MILLISECONDS).proceed(chain.request())
        }
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .proxy(java.net.Proxy.NO_PROXY)
        .dispatcher(okhttp3.Dispatcher(
            java.util.concurrent.Executors.newCachedThreadPool { runnable ->
                Thread({
                    android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
                    runnable.run()
                }, "okhttp-plugin-worker").apply {
                    isDaemon = true
                }
            }
        ).apply {
            maxRequests = MAX_PLUGIN_REQUESTS
            // Avoid opening several TLS sessions before a multiplexed socket is ready.
            maxRequestsPerHost = 3
        })
        .build()

    private val manualRedirectClient by lazy {
        httpClient.newBuilder().followRedirects(false).followSslRedirects(false).build()
    }

    // Pre-compiled regex for :contains() selector conversion
    private val containsRegex = Regex(""":contains\(["']([^"']+)["']\)""")

    // JavaScript only reads these documents. Reuse one handle per DOM node.
    private inner class CheerioDocument(private val root: Document) {
        private val handles = IdentityHashMap<Element, Int>()
        private val nodes = ArrayList<Element>()

        private fun StringBuilder.appendHandle(element: Element) {
            if (isNotEmpty()) append(',')
            append(handles.getOrPut(element) {
                nodes.add(element)
                nodes.lastIndex
            })
        }

        private fun node(id: String): Element? = id.toIntOrNull()?.let(nodes::getOrNull)

        private inline fun forEachNode(ids: String, visit: (Element) -> Unit) {
            var start = 0
            while (start < ids.length) {
                val end = ids.indexOf(',', start)
                if (end < 0) {
                    node(if (start == 0) ids else ids.substring(start))?.let(visit)
                    break
                }
                node(ids.substring(start, end))?.let(visit)
                start = end + 1
            }
        }

        fun select(selector: String, parents: String? = null): String {
            if (selector.isBlank()) return ""
            return try {
                val query = if (":contains(" in selector) {
                    selector.replace(containsRegex, ":contains($1)")
                } else selector
                val evaluator = QueryParser.parse(query)
                buildString {
                    fun collect(parent: Element) {
                        for (element in parent.select(evaluator)) appendHandle(element)
                    }
                    // Preserve parent order and duplicates for overlapping selections.
                    if (parents == null) collect(root)
                    else forEachNode(parents) { collect(it) }
                }
            } catch (_: Exception) {
                ""
            }
        }

        fun text(ids: String): String {
            if (',' !in ids) return node(ids)?.text().orEmpty()
            return buildString {
                var first = true
                forEachNode(ids) {
                    if (!first) append(' ')
                    append(it.text())
                    first = false
                }
            }
        }

        fun html(id: String): String =
            if (id.isEmpty()) root.html() else node(id)?.html().orEmpty()

        fun attr(id: String, name: String): String? = node(id)?.attr(name)

        fun siblings(ids: String, next: Boolean): String = buildString {
            forEachNode(ids) { element ->
                val sibling = if (next) element.nextElementSibling() else element.previousElementSibling()
                if (sibling != null) appendHandle(sibling)
            }
        }
    }

    @Volatile
    private var cachedCryptoJsSource: String? = null

    @Volatile
    private var compiledCryptoJsBytecode: ByteArray? = null

    @Volatile
    private var compiledPolyfillBytecode: ByteArray? = null

    @Volatile
    private var compiledCallBytecode: ByteArray? = null

    // The sampled key only locates a candidate. Never execute it before validating the full source.
    private fun providerKey(code: String): Long {
        val step = code.length / 8
        if (step == 0) return code.hashCode().toLong()
        var key = code.length.toLong()
        repeat(8) { key = key * 31 + code[it * step].code }
        return key
    }

    private class CompiledProvider(code: String, val bytes: ProviderBytecode, val progress: Boolean, val crypto: Boolean) {
        private val digest = fingerprint(code)
        @Volatile private var source = java.lang.ref.WeakReference(code)

        fun matches(code: String): Boolean {
            source.get()?.let { return it == code }
            // GC can reclaim the provider text without forcing another JS compilation.
            if (!digest.contentEquals(fingerprint(code))) return false
            source = java.lang.ref.WeakReference(code)
            return true
        }

        private fun fingerprint(code: String): ByteArray =
            java.security.MessageDigest.getInstance("SHA-256").digest(code.toByteArray())
    }

    private val providerBytecode = object : android.util.LruCache<Long, CompiledProvider>(4 * 1024 * 1024) {
        override fun sizeOf(key: Long, value: CompiledProvider): Int = 256 + value.bytes.storedSize
    }

    private fun wrapProvider(code: String): String =
        "var module = { exports: {} };\nvar exports = module.exports;\n(function() {\n" + code + "\n})();"

    private fun getCompiledCryptoJsBytecode(qjs: com.dokar.quickjs.QuickJs): ByteArray? {
        compiledCryptoJsBytecode?.let { return it }
        synchronized(this) {
            compiledCryptoJsBytecode?.let { return it }
            val source = loadCryptoJsSourceOrNull() ?: return null
            try {
                val bytecode = qjs.compile(source, "crypto-js.js", false)
                compiledCryptoJsBytecode = bytecode
                return bytecode
            } catch (e: Exception) {
                Log.e(TAG, "Failed to compile crypto-js to bytecode: ${e.message}", e)
                return null
            }
        }
    }

    private fun getCompiledPolyfillBytecode(qjs: com.dokar.quickjs.QuickJs): ByteArray {
        compiledPolyfillBytecode?.let { return it }
        synchronized(this) {
            compiledPolyfillBytecode?.let { return it }
            try {
                val bytecode = qjs.compile(getStaticPolyfillCode(), "polyfill.js", false)
                compiledPolyfillBytecode = bytecode
                return bytecode
            } catch (e: Exception) {
                Log.e(TAG, "Failed to compile polyfill to bytecode: ${e.message}", e)
                throw e
            }
        }
    }

    private fun getCompiledCallBytecode(qjs: com.dokar.quickjs.QuickJs): ByteArray {
        compiledCallBytecode?.let { return it }
        synchronized(this) {
            compiledCallBytecode?.let { return it }
            try {
                val bytecode = qjs.compile(getStaticCallCode(), "call.js", false)
                compiledCallBytecode = bytecode
                return bytecode
            } catch (e: Exception) {
                Log.e(TAG, "Failed to compile call code to bytecode: ${e.message}", e)
                throw e
            }
        }
    }

    private fun getStaticCallCode(): String {
        return """
            (async function() {
                try {
                    var getStreams = module.exports.getStreams || globalThis.getStreams;
                    if (!getStreams) {
                        console.error("getStreams function not found on module.exports or globalThis");
                        __capture_result(JSON.stringify([]));
                        return;
                    }
                    var args = JSON.parse(__get_call_args());
                    var result;
                    if (args.progress) {
                        var publish = function(event) {
                            if (!event || event.done) return;
                            var snapshot = Array.isArray(event.allStreams);
                            var streams = snapshot ? event.allStreams : (Array.isArray(event) ? event : event.streams);
                            if (Array.isArray(streams) && streams.length) {
                                __capture_partial(JSON.stringify(streams), snapshot);
                            }
                        };
                        globalThis.onStreamsProgress = publish;
                        result = await getStreams(args.tmdbId, args.mediaType, args.season, args.episode,
                            {onProgress: publish, onBatch: publish});
                    } else {
                        result = await getStreams(args.tmdbId, args.mediaType, args.season, args.episode);
                    }
                    __capture_result(JSON.stringify(result || []));
                } catch (e) {
                    console.error("getStreams error:", e.message || e, e.stack || "");
                    // Keep the last published snapshot if the provider fails before returning.
                } finally {
                    __finish_tasks();
                }
            })();
        """.trimIndent()
    }

    private fun loadCryptoJsSourceOrNull(): String? {
        cachedCryptoJsSource?.let { return it }
        val cl = this::class.java.classLoader ?: return null

        // WebJars layout: META-INF/resources/webjars/crypto-js/<version>/...
        val candidatePaths = listOf(
            "META-INF/resources/webjars/crypto-js/4.2.0/crypto-js.min.js",
            "META-INF/resources/webjars/crypto-js/4.2.0/crypto-js.js",
            "META-INF/resources/webjars/crypto-js/4.2.0/crypto-js/crypto-js.min.js",
            "META-INF/resources/webjars/crypto-js/4.2.0/crypto-js/crypto-js.js",
        )

        for (path in candidatePaths) {
            try {
                cl.getResourceAsStream(path)?.use { input ->
                    val text = input.readBytes().toString(Charsets.UTF_8)
                    cachedCryptoJsSource = text
                    return text
                }
            } catch (_: Exception) {
                // Try next candidate
            }
        }
        return null
    }

    private fun normalizeBase64(input: String): String {
        var s = input.trim().replace("\n", "").replace("\r", "").replace(" ", "")
        s = s.replace('-', '+').replace('_', '/')
        val mod = s.length % 4
        if (mod != 0) {
            s += "=".repeat(4 - mod)
        }
        return s
    }

    private fun base64Decode(input: String): ByteArray {
        return Base64.getDecoder().decode(normalizeBase64(input))
    }

    private fun bytesToHex(bytes: ByteArray): String {
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            sb.append(((b.toInt() shr 4) and 0xF).toString(16))
            sb.append((b.toInt() and 0xF).toString(16))
        }
        return sb.toString()
    }

    /**
     * Execute a plugin and return its authoritative final list. [onPartial] receives
     * cumulative snapshots from providers supporting progress options. Do not block
     * the plugin thread in this callback.
     *
     * Note: this function intentionally does **not** wrap with
     * `withContext(Dispatchers.IO)`. The caller (`PluginManager`) supplies a
     * dedicated low-priority dispatcher (`pluginDispatcher`) so plugin CPU
     * work can't preempt ExoPlayer / UI threads. Forcing `Dispatchers.IO`
     * here would undo that isolation.
     */
    suspend fun executePlugin(
        code: String,
        tmdbId: String,
        mediaType: String,
        season: Int?,
        episode: Int?,
        scraperId: String,
        scraperSettings: Map<String, Any> = emptyMap(),
        onPartial: ((List<LocalScraperResult>) -> Unit)? = null
    ): List<LocalScraperResult> = withTimeout(PLUGIN_TIMEOUT_MS) {
        executePluginInternal(code, tmdbId, mediaType, season, episode, scraperId, scraperSettings, onPartial)
    }

    private suspend fun executePluginInternal(
        code: String,
        tmdbId: String,
        mediaType: String,
        season: Int?,
        episode: Int?,
        scraperId: String,
        scraperSettings: Map<String, Any>,
        onPartial: ((List<LocalScraperResult>) -> Unit)?
    ): List<LocalScraperResult> {
        val documents = LinkedHashMap<String, CheerioDocument>()
        var nextDocumentId = 0
        fun document(id: Any?) = documents[id?.toString().orEmpty()]
        val tasks = PluginTasks()
        val inFlightCalls = ConcurrentHashMap.newKeySet<Call>()
        val fetchSlots = fetchLimiter.Provider()
        val fetchDeadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(PLUGIN_TIMEOUT_MS - RESULT_DRAIN_MS)

        val job = coroutineContext[kotlinx.coroutines.Job]
        val cancellationRegistration = job?.invokeOnCompletion { cause ->
            if (cause is kotlinx.coroutines.CancellationException) {
                Log.d(TAG, "Scraper $scraperId coroutine cancelled! Cancelling ${inFlightCalls.size} in-flight HTTP calls.")
                inFlightCalls.forEach { call -> call.cancel() }
            }
        }

        var resultJson: String? = null
        var lastPartial = emptyList<LocalScraperResult>()
        val cacheKey = providerKey(code)
        val cached = providerBytecode[cacheKey]?.takeIf { it.matches(code) }
        val supportsProgress = cached?.progress ?: ("onProgress" in code || "onBatch" in code || "onStreamsProgress" in code)
        val needsCrypto = cached?.crypto ?: ("CryptoJS" in code || "crypto-js" in code)
        val progress = onPartial != null && supportsProgress

        // Inherit the caller's dispatcher (the low-priority
        // pluginDispatcher set up by PluginManager) instead of hard-coding
        // Dispatchers.IO, so QuickJS interpretation runs at MIN_PRIORITY too.
        // ContinuationInterceptor is the context key kotlinx-coroutines uses
        // to store the active CoroutineDispatcher.
        val parentDispatcher: CoroutineDispatcher =
            (coroutineContext[ContinuationInterceptor] as? CoroutineDispatcher) ?: Dispatchers.IO

        try {
            quickJs(parentDispatcher) {
                define("__pluginConsole") {
                    if (BuildConfig.DEBUG) {
                        function("log") { args ->
                            Log.d("Plugin:$scraperId", args.joinToString(" ") { it?.toString() ?: "null" })
                            null
                        }
                    }
                    function("error") { args ->
                        Log.e("Plugin:$scraperId", args.joinToString(" ") { it?.toString() ?: "null" })
                        null
                    }
                    function("warn") { args ->
                        Log.w("Plugin:$scraperId", args.joinToString(" ") { it?.toString() ?: "null" })
                        null
                    }
                    function("info") { args ->
                        Log.i("Plugin:$scraperId", args.joinToString(" ") { it?.toString() ?: "null" })
                        null
                    }
                }

                    function("__utf8_bytes") { args ->
                        (args[0] as String).toByteArray(Charsets.UTF_8)
                    }

                    function("__open_task") { tasks.open() }
                    function("__cancel_task") { args ->
                        tasks.cancel((args[0] as Number).toInt())
                        null
                    }
                    function("__finish_tasks") {
                        tasks.close()
                        null
                    }
                    asyncFunction("__timer_wait") { args ->
                        tasks.waitForTimer((args[0] as Number).toInt(), (args[1] as Number).toLong())
                    }

                    asyncFunction("__native_fetch") { args ->
                        val url = args.getOrNull(0)?.toString() ?: ""
                        val method = args.getOrNull(1)?.toString() ?: "GET"
                        val headersJson = args.getOrNull(2)?.toString() ?: "{}"
                        val bodyKind = args.getOrNull(3)?.toString() ?: "none"
                        val body = args.getOrNull(4)?.toString() ?: ""
                        val followRedirects = args.getOrNull(5)?.toString()?.let {
                            !it.equals("false", ignoreCase = true)
                        } ?: true
                        val id = (args[6] as Number).toInt()
                        tasks.runTask(id) {
                            // The deadline includes waiting for a permit and the OkHttp queue.
                            val remaining = TimeUnit.NANOSECONDS.toMillis(fetchDeadline - System.nanoTime())
                            withTimeoutOrNull(remaining) {
                                // Cancel the timeout child, never the JNI job that must resolve the promise.
                                tasks.start(id, coroutineContext.job)
                                fetchSlots.withPermit {
                                    performNativeFetch(
                                        url, method, headersJson, bodyKind, body, followRedirects, inFlightCalls, fetchDeadline
                                    )
                                }
                            } ?: fetchFailure(url, java.net.SocketTimeoutException("Plugin request deadline exceeded"))
                        }
                    }

                    // Define URL parser
                    function("__parse_url") { args ->
                        val urlString = args.getOrNull(0)?.toString() ?: ""
                        parseUrl(urlString)
                    }

                function("__cheerio_load") { args ->
                    val document = CheerioDocument(Jsoup.parse(args.getOrNull(0)?.toString().orEmpty()))
                    synchronized(documents) {
                        val id = (++nextDocumentId).toString()
                        documents[id] = document
                        if (documents.size > 8) documents.remove(documents.keys.first())
                        id
                    }
                }

                function("__cheerio_select") { args ->
                    synchronized(documents) {
                        document(args.getOrNull(0))?.select(args.getOrNull(1)?.toString().orEmpty()).orEmpty()
                    }
                }

                function("__cheerio_find") { args ->
                    synchronized(documents) {
                        document(args.getOrNull(0))?.select(
                            args.getOrNull(2)?.toString().orEmpty(),
                            args.getOrNull(1)?.toString().orEmpty()
                        ).orEmpty()
                    }
                }

                function("__cheerio_text") { args ->
                    synchronized(documents) {
                        document(args.getOrNull(0))?.text(args.getOrNull(1)?.toString().orEmpty()).orEmpty()
                    }
                }

                function("__cheerio_html") { args ->
                    synchronized(documents) {
                        document(args.getOrNull(0))?.html(args.getOrNull(1)?.toString().orEmpty()).orEmpty()
                    }
                }

                function("__cheerio_attr") { args ->
                    synchronized(documents) {
                        val value = document(args.getOrNull(0))?.attr(
                            args.getOrNull(1)?.toString().orEmpty(),
                            args.getOrNull(2)?.toString().orEmpty()
                        )
                        if (value.isNullOrEmpty()) "__UNDEFINED__" else value
                    }
                }

                function("__cheerio_next") { args ->
                    synchronized(documents) {
                        document(args.getOrNull(0))?.siblings(args.getOrNull(1)?.toString().orEmpty(), true).orEmpty()
                    }
                }

                function("__cheerio_prev") { args ->
                    synchronized(documents) {
                        document(args.getOrNull(0))?.siblings(args.getOrNull(1)?.toString().orEmpty(), false).orEmpty()
                    }
                }

                if (progress) {
                    function("__capture_partial") { args ->
                        val batch = parseJsonResults(args.getOrNull(0) as? String ?: "[]")
                        if (batch.isNotEmpty() && job?.isActive != false) {
                            val snapshot = if (args.getOrNull(1) == true) batch else lastPartial + batch
                            val next = snapshot.distinctBy { it.url }
                            if (next != lastPartial) {
                                lastPartial = next
                                onPartial(next)
                            }
                        }
                        null
                    }
                }

                // Function to capture results - must return null to avoid quickjs conversion issues
                function("__capture_result") { args ->
                    resultJson = args.getOrNull(0)?.toString() ?: "[]"
                    null
                }

                // Inject JavaScript polyfills
                val settingsJson = gson.toJson(scraperSettings)
                function("__get_scraper_id") { scraperId }
                function("__get_scraper_settings") { settingsJson }
                function("__get_tmdb_api_key") { BuildConfig.TMDB_API_KEY }

                function("__crypto_source") { loadCryptoJsSourceOrNull() }

                val polyfillBytecode = getCompiledPolyfillBytecode(this)
                evaluate<Any?>(polyfillBytecode)

                // Known consumers can reuse bytecode. Computed names use the lazy getter.
                if (needsCrypto) {
                    getCompiledCryptoJsBytecode(this)?.let { evaluate<Any?>(it) }
                }

                // Execute plugin code with module wrapper - wrapped in IIFE to avoid
                // redeclaration conflicts with polyfill vars (e.g. cheerio, URL, fetch).
                val cachedBytes = cached?.bytes?.read()
                if (cachedBytes != null) {
                    evaluate<Any?>(cachedBytes)
                } else {
                    val wrappedCode = wrapProvider(code)
                    // Avoid serializing large scripts that would displace many smaller providers.
                    val bytecode = if (code.length > 128 * 1024) null else try {
                        compile(wrappedCode, "main.js", false)
                    } catch (_: com.dokar.quickjs.QuickJsException) {
                        null
                    }
                    if (bytecode == null) {
                        evaluate<Any?>(wrappedCode)
                    } else {
                        evaluate<Any?>(bytecode)
                        if (bytecode.size <= 1024 * 1024) {
                            val stored = ProviderBytecode(bytecode)
                            providerBytecode.put(cacheKey, CompiledProvider(code, stored, supportsProgress, needsCrypto))
                        }
                    }
                }

                // Call getStreams and capture result
                function("__get_call_args") {
                    gson.toJson(
                        mapOf(
                            "tmdbId" to tmdbId,
                            "mediaType" to mediaType,
                            "season" to season,
                            "episode" to episode,
                            "progress" to progress
                        )
                    )
                }

                val callBytecode = getCompiledCallBytecode(this)
                evaluate<Any?>(callBytecode)
            }

            return resultJson?.let(::parseJsonResults) ?: lastPartial

        } catch (e: Exception) {
            Log.e(TAG, "Plugin execution failed: ${e.message}", e)
            throw e
        } finally {
            tasks.close()
            cancellationRegistration?.dispose()
            synchronized(documents) { documents.clear() }
            // Cancel any network calls still in progress when plugin execution exits.
            inFlightCalls.forEach { call -> call.cancel() }
            inFlightCalls.clear()
        }
    }

    private fun fetchFailure(url: String, cause: Throwable): List<Any?> {
        val metadata = mapOf(
            "ok" to false,
            "status" to 0,
            "statusText" to (cause.message ?: "Fetch failed"),
            "url" to url,
            "headers" to emptyMap<String, String>()
        )
        return listOf(gson.toJson(metadata), "", null)
    }

    internal suspend fun performNativeFetch(
        url: String,
        method: String,
        headersJson: String,
        bodyKind: String,
        body: String,
        followRedirects: Boolean,
        inFlightCalls: MutableSet<Call>,
        fetchDeadline: Long
    ): List<Any?> {
        if (BuildConfig.DEBUG) Log.d(TAG, "Fetch: $method $url bodyKind=$bodyKind")
        return try {
            val requestBytes = when (bodyKind) {
                "base64" -> base64Decode(body)
                "text" -> body.toByteArray(Charsets.UTF_8)
                "none" -> ByteArray(0)
                else -> error("Unsupported fetch body kind: $bodyKind")
            }
            val headers = Headers.Builder()
            try {
                val headersMap = if (headersJson == "{}") null else gson.fromJson(headersJson, Map::class.java)
                headersMap?.forEach { (k, v) ->
                    if (k != null && v != null) {
                        val key = k.toString()
                        // If callers set Accept-Encoding manually, OkHttp will not transparently decompress.
                        // Strip it so OkHttp can negotiate and decode automatically.
                        if (!key.equals("Accept-Encoding", ignoreCase = true)) {
                            headers.add(key, v.toString())
                        }
                    }
                }
            } catch (e: Exception) {
                // Ignore header parsing errors
            }

            // Default User-Agent
            if (headers["User-Agent"] == null) {
                headers["User-Agent"] = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36" +
                    " NuvioTV/${BuildConfig.VERSION_NAME.ifBlank { "dev" }}"
            }

            val requestBuilder = Request.Builder()
                .url(url)
                .headers(headers.build())

            when (method.uppercase()) {
                "HEAD" -> requestBuilder.head()
                "POST" -> {
                    val contentType = headers["Content-Type"] ?: "application/x-www-form-urlencoded"
                    // Use ByteArray.toRequestBody to prevent OkHttp from appending '; charset=utf-8'
                    // to Content-Type, which would break HMAC signature verification on servers
                    // that include Content-Type in their canonical string (e.g. MovieBox).
                    requestBuilder.post(requestBytes.toRequestBody(contentType.toMediaType()))
                }
                "PUT" -> {
                    val contentType = headers["Content-Type"] ?: "application/json"
                    requestBuilder.put(requestBytes.toRequestBody(contentType.toMediaType()))
                }
                "PATCH" -> {
                    val contentType = headers["Content-Type"] ?: "application/json"
                    requestBuilder.patch(requestBytes.toRequestBody(contentType.toMediaType()))
                }
                "DELETE" -> if (bodyKind == "none") requestBuilder.delete()
                    else requestBuilder.delete(requestBytes.toRequestBody((headers["Content-Type"] ?: "application/json").toMediaType()))
                else -> requestBuilder.get()
            }

            val request = requestBuilder.build()
            val client = if (followRedirects) httpClient else manualRedirectClient
            if (fetchDeadline - System.nanoTime() <= 0) {
                throw java.net.SocketTimeoutException("Plugin request deadline exceeded")
            }
            val call = client.newCall(request)
            call.timeout().deadlineNanoTime(fetchDeadline)
            inFlightCalls.add(call)

            try {
                suspendCancellableCoroutine { continuation ->
                    continuation.invokeOnCancellation { call.cancel() }
                    call.enqueue(object : Callback {
                        override fun onFailure(call: Call, e: IOException) {
                            continuation.resumeWithException(e)
                        }

                        override fun onResponse(call: Call, response: Response) {
                            // Consume and close the stream on OkHttp's worker, outside the JS dispatcher.
                            val result = try {
                                response.use { readFetchResponse(it, url) }
                            } catch (e: Exception) {
                                continuation.resumeWithException(e)
                                return
                            }
                            continuation.resume(result)
                        }
                    })
                }
            } finally {
                inFlightCalls.remove(call)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Fetch error: ${e.message}")
            fetchFailure(url, e)
        }
    }

    private fun readFetchResponse(httpResponse: Response, url: String): List<Any?> {
        val bodyContentType = httpResponse.body?.contentType()
        val contentEncoding = httpResponse.header("Content-Encoding")?.lowercase()?.trim()
        val decodedRead = try {
            val body = httpResponse.body
            if (httpResponse.request.method == "HEAD" || body == null) {
                BoundedReadResult(ByteArray(0), false)
            } else {
                val source = when (contentEncoding) {
                    "gzip" -> GZIPInputStream(body.byteStream()).source().buffer()
                    "deflate" -> InflaterInputStream(body.byteStream()).source().buffer()
                    else -> body.source()
                }
                // Okio already buffers the response in segments. Probe one byte
                // beyond the limit and allocate a single exact array, even for gzip.
                source.use {
                    val limit = MAX_FETCH_RESPONSE_BYTES.toLong()
                    val truncated = it.request(limit + 1)
                    BoundedReadResult(it.readByteArray(minOf(it.buffer.size, limit)), truncated)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to read/decode response body for $url: ${e.message}")
            BoundedReadResult(ByteArray(0), false)
        }

        val charset = bodyContentType?.charset(Charsets.UTF_8) ?: Charsets.UTF_8
        val responseBody = decodeBodyToSafeString(decodedRead.bytes, charset)
        val responseHeaders = httpResponse.headers.toPluginResponseHeaders()

        // Emit metadata directly. Avoid a second map and reflective adapters
        // for the individual header values on each response.
        val metadata = java.io.StringWriter(512)
        gson.newJsonWriter(metadata).apply {
            beginObject()
            name("ok").value(httpResponse.isSuccessful)
            name("status").value(httpResponse.code.toLong())
            name("statusText").value(httpResponse.message)
            name("url").value(httpResponse.request.url.toString())
            name("headers").beginObject()
            responseHeaders.forEach { (key, value) -> name(key).value(value) }
            endObject()
            name("truncated").value(decodedRead.truncated)
            endObject()
        }

        // Pass text outside JSON. Only retain raw bytes when UTF-8 cannot round-trip.
        val original = if (charset == Charsets.UTF_8 && '\uFFFD' !in responseBody) {
            null
        } else {
            decodedRead.bytes
        }
        return listOf(metadata.toString(), responseBody, original)
    }

    private data class BoundedReadResult(
        val bytes: ByteArray,
        val truncated: Boolean
    )

    private fun decodeBodyToSafeString(bytes: ByteArray, charset: java.nio.charset.Charset): String {
        val decoded = try {
            String(bytes, charset)
        } catch (e: Exception) {
            String(bytes, Charsets.UTF_8)
        }
        return truncateString(decoded, MAX_FETCH_BODY_CHARS)
    }

    private fun parseUrl(urlString: String): String {
        return try {
            val url = URL(urlString)
            gson.toJson(mapOf(
                "protocol" to "${url.protocol}:",
                "host" to if (url.port > 0) "${url.host}:${url.port}" else url.host,
                "hostname" to url.host,
                "port" to if (url.port > 0) url.port.toString() else "",
                "pathname" to (url.path ?: "/"),
                "search" to if (url.query != null) "?${url.query}" else "",
                "hash" to if (url.ref != null) "#${url.ref}" else ""
            ))
        } catch (e: Exception) {
            gson.toJson(mapOf(
                "protocol" to "",
                "host" to "",
                "hostname" to "",
                "port" to "",
                "pathname" to "/",
                "search" to "",
                "hash" to ""
            ))
        }
    }

    private fun getStaticPolyfillCode(): String {
        val runtimeUserAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36" +
            " NuvioTV/${BuildConfig.VERSION_NAME.ifBlank { "dev" }}"
        return """
            // Keep release log/debug calls inside JS, even for large objects.
            globalThis.console = {
                log: __pluginConsole.log || function() { return null; },
                debug: __pluginConsole.log || function() { return null; },
                info: function(...args) { return __pluginConsole.info(...args); },
                warn: function(...args) { return __pluginConsole.warn(...args); },
                error: function(...args) { return __pluginConsole.error(...args); }
            };
            // Global constants (using globalThis to avoid redeclaration errors)
            globalThis.SCRAPER_ID = __get_scraper_id();
            globalThis.SCRAPER_SETTINGS = JSON.parse(__get_scraper_settings());
            if (typeof TMDB_API_KEY === 'undefined') {
                globalThis.TMDB_API_KEY = __get_tmdb_api_key();
            }
            if (typeof globalThis.global === 'undefined') {
                globalThis.global = globalThis;
            }
            if (typeof globalThis.window === 'undefined') {
                globalThis.window = globalThis;
            }
            if (typeof globalThis.self === 'undefined') {
                globalThis.self = globalThis;
            }

            // Fetch implementation (async)
            function __fetch_bytes_to_base64(bytes) {
                var chars = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/';
                var out = '';
                for (var i = 0; i < bytes.length; i += 3) {
                    var a = bytes[i];
                    var hasB = i + 1 < bytes.length;
                    var hasC = i + 2 < bytes.length;
                    var b = hasB ? bytes[i + 1] : 0;
                    var c = hasC ? bytes[i + 2] : 0;
                    out += chars.charAt(a >> 2);
                    out += chars.charAt(((a & 3) << 4) | (b >> 4));
                    out += hasB ? chars.charAt(((b & 15) << 2) | (c >> 6)) : '=';
                    out += hasC ? chars.charAt(c & 63) : '=';
                }
                return out;
            }

            function __normalize_fetch_body(body) {
                if (body === undefined || body === null) return { kind: 'none', value: '' };
                if (typeof body === 'string') return { kind: 'text', value: body };

                var bytes = null;
                if (typeof ArrayBuffer !== 'undefined' && body instanceof ArrayBuffer) {
                    bytes = new Uint8Array(body);
                } else if (typeof ArrayBuffer !== 'undefined' &&
                           typeof ArrayBuffer.isView === 'function' && ArrayBuffer.isView(body)) {
                    bytes = new Uint8Array(body.buffer, body.byteOffset, body.byteLength);
                }
                if (bytes !== null) {
                    return { kind: 'base64', value: __fetch_bytes_to_base64(bytes) };
                }
                return { kind: 'text', value: String(body) };
            }

            var fetch = async function(url, options) {
                options = options || {};
                var method = (options.method || 'GET').toUpperCase();
                var headers = options.headers;
                var body = __normalize_fetch_body(options.body);
                var signal = options.signal || null;
                var followRedirects = options.redirect !== 'manual';

                if (signal && signal.aborted) throw signal.reason === undefined ? __abortError() : signal.reason;
                if (headers && !headers['User-Agent']) headers['User-Agent'] = '$runtimeUserAgent';
                var encodedHeaders = headers ? JSON.stringify(headers) : '{}';
                var id = __open_task();
                if (!id) throw __abortError();
                var cancel = signal ? function() { __cancel_task(id); } : null;
                var result;
                try {
                    if (signal && signal.addEventListener) signal.addEventListener('abort', cancel);
                    result = await __native_fetch(url, method, encodedHeaders, body.kind, body.value, followRedirects, id);
                } finally {
                    if (signal && signal.removeEventListener) signal.removeEventListener('abort', cancel);
                }
                if (signal && signal.aborted) throw signal.reason === undefined ? __abortError() : signal.reason;
                if (result == null) throw __abortError();
                var parsed = JSON.parse(result[0]);
                var responseText = result[1];
                var responseBytes = result[2];

                return {
                    ok: parsed.ok,
                    status: parsed.status,
                    statusText: parsed.statusText,
                    url: parsed.url,
                    headers: {
                        get: function(name) {
                            return parsed.headers[name.toLowerCase()] || null;
                        }
                    },
                    arrayBuffer: function() {
                        if (responseBytes == null) {
                            responseBytes = __utf8_bytes(responseText);
                        }
                        var start = responseBytes.byteOffset;
                        return Promise.resolve(responseBytes.buffer.slice(start, start + responseBytes.byteLength));
                    },
                    text: function() {
                        return Promise.resolve(responseText);
                    },
                    json: function() {
                        try {
                            return Promise.resolve(responseText ? JSON.parse(responseText) : null);
                        } catch (e) {
                            console.error('fetch.json parse error:', e && e.message ? e.message : e);
                            return Promise.resolve(null);
                        }
                    }
                };
            };

            // Only the JS event loop touches callback objects. Kotlin owns the cancellable waits.
            (function(root) {
                var timers = new Map();
                function schedule(fn, ms, args, repeat) {
                    if (typeof fn !== 'function') throw new TypeError('Expected timer callback');
                    var delay = Math.max(1, Math.min(2147483647, Math.trunc(Number(ms)) || 0));
                    var handle = __open_task();
                    if (!handle) return 0;
                    var tick = function(id) {
                        timers.set(handle, id);
                        __timer_wait(id, delay).then(function(fire) {
                            if (!fire || timers.get(handle) !== id) {
                                timers.delete(handle);
                                return;
                            }
                            if (!repeat) timers.delete(handle);
                            try { fn.apply(root, args); }
                            catch (error) { console.error('Timer callback failed', error); }
                            if (repeat && timers.has(handle)) {
                                var next = __open_task();
                                if (next) tick(next);
                                else timers.delete(handle);
                            }
                        });
                    };
                    tick(handle);
                    return handle;
                }
                root.setTimeout = function(fn, ms, ...args) { return schedule(fn, ms, args, false); };
                root.setInterval = function(fn, ms, ...args) { return schedule(fn, ms, args, true); };
                root.clearTimeout = root.clearInterval = function(handle) {
                    handle = Number(handle);
                    var id = timers.get(handle);
                    if (id !== undefined) {
                        timers.delete(handle);
                        __cancel_task(id);
                    }
                };
            })(globalThis);

            function __abortError() {
                var error = new Error('The operation was aborted.');
                error.name = 'AbortError';
                return error;
            }
            function AbortSignal() {
                this.aborted = false;
                this.reason = undefined;
                this.onabort = null;
                this._listeners = new Set();
            }
            AbortSignal.prototype.addEventListener = function(type, fn) {
                if (type === 'abort' && typeof fn === 'function') this._listeners.add(fn);
            };
            AbortSignal.prototype.removeEventListener = function(type, fn) {
                if (type === 'abort') this._listeners.delete(fn);
            };
            AbortSignal.prototype.dispatchEvent = function(event) {
                if (!event || event.type !== 'abort') return true;
                var signal = this;
                function notify(fn) {
                    try { fn.call(signal, event); } catch (e) { console.error('Abort listener failed', e); }
                }
                if (typeof signal.onabort === 'function') notify(signal.onabort);
                Array.from(signal._listeners).forEach(function(fn) {
                    if (signal._listeners.has(fn)) notify(fn);
                });
                return true;
            };
            AbortSignal.prototype.throwIfAborted = function() {
                if (this.aborted) throw this.reason;
            };
            function AbortController() {
                this.signal = new AbortSignal();
            }
            AbortController.prototype.abort = function(reason) {
                var signal = this.signal;
                if (signal.aborted) return;
                signal.aborted = true;
                signal.reason = reason === undefined ? __abortError() : reason;
                var event = {type: 'abort', target: signal, currentTarget: signal};
                signal.dispatchEvent(event);
                signal._listeners.clear();
            };
            AbortSignal.abort = function(reason) {
                var controller = new AbortController();
                controller.abort(reason);
                return controller.signal;
            };
            AbortSignal.timeout = function(ms) {
                var controller = new AbortController();
                setTimeout(function() {
                    var error = new Error('The operation timed out.');
                    error.name = 'TimeoutError';
                    controller.abort(error);
                }, ms);
                return controller.signal;
            };

            // atob/btoa polyfills
            if (typeof atob === 'undefined') {
                globalThis.atob = function(input) {
                    var chars = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/=';
                    var str = String(input).replace(/=+$/, '');
                    if (str.length % 4 === 1) {
                        throw new Error('InvalidCharacterError');
                    }
                    var output = '';
                    var bc = 0, bs, buffer, idx = 0;
                    while ((buffer = str.charAt(idx++))) {
                        buffer = chars.indexOf(buffer);
                        if (buffer === -1) continue;
                        bs = bc % 4 ? bs * 64 + buffer : buffer;
                        if (bc++ % 4) {
                            output += String.fromCharCode(255 & (bs >> ((-2 * bc) & 6)));
                        }
                    }
                    return output;
                };
            }
            if (typeof btoa === 'undefined') {
                globalThis.btoa = function(input) {
                    var chars = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/=';
                    var str = String(input);
                    var output = '';
                    for (
                        var block, charCode, idx = 0, map = chars;
                        str.charAt(idx | 0) || (map = '=', idx % 1);
                        output += map.charAt(63 & (block >> (8 - (idx % 1) * 8)))
                    ) {
                        charCode = str.charCodeAt(idx += 3 / 4);
                        if (charCode > 0xFF) {
                            throw new Error('InvalidCharacterError');
                        }
                        block = (block << 8) | charCode;
                    }
                    return output;
                };
            }

            // URL class
            var URL = function(urlString, base) {
                var fullUrl = urlString;
                if (base && !/^https?:\/\//i.test(urlString)) {
                    // Resolve relative URL against base
                    var b = typeof base === 'string' ? base : base.href;
                    if (urlString.charAt(0) === '/') {
                        var m = b.match(/^(https?:\/\/[^\/]+)/);
                        fullUrl = m ? m[1] + urlString : urlString;
                    } else {
                        fullUrl = b.replace(/\/[^\/]*$/, '/') + urlString;
                    }
                }
                var parsed = __parse_url(fullUrl);
                var data = JSON.parse(parsed);
                this.href = fullUrl;
                this.protocol = data.protocol;
                this.host = data.host;
                this.hostname = data.hostname;
                this.port = data.port;
                this.pathname = data.pathname;
                this.search = data.search;
                this.hash = data.hash;
                this.origin = data.protocol + '//' + data.host;
                // Build searchParams from search string
                this.searchParams = new URLSearchParams(data.search || '');
            };
            URL.prototype.toString = function() { return this.href; };

            // URLSearchParams class
            var URLSearchParams = function(init) {
                this._params = {};
                var self = this;
                if (init && typeof init === 'object' && !Array.isArray(init)) {
                    Object.keys(init).forEach(function(key) {
                        self._params[key] = String(init[key]);
                    });
                } else if (typeof init === 'string') {
                    init.replace(/^\?/, '').split('&').forEach(function(pair) {
                        var parts = pair.split('=');
                        if (parts[0]) {
                            self._params[decodeURIComponent(parts[0])] = decodeURIComponent(parts[1] || '');
                        }
                    });
                }
            };
            URLSearchParams.prototype.toString = function() {
                var self = this;
                return Object.keys(this._params).map(function(key) {
                    return encodeURIComponent(key) + '=' + encodeURIComponent(self._params[key]);
                }).join('&');
            };
            URLSearchParams.prototype.get = function(key) {
                return this._params.hasOwnProperty(key) ? this._params[key] : null;
            };
            URLSearchParams.prototype.set = function(key, value) {
                this._params[key] = String(value);
            };
            URLSearchParams.prototype.append = function(key, value) {
                this._params[key] = String(value);
            };
            URLSearchParams.prototype.has = function(key) {
                return this._params.hasOwnProperty(key);
            };
            URLSearchParams.prototype.delete = function(key) {
                delete this._params[key];
            };
            URLSearchParams.prototype.keys = function() {
                return Object.keys(this._params);
            };
            URLSearchParams.prototype.values = function() {
                var self = this;
                return Object.keys(this._params).map(function(k) { return self._params[k]; });
            };
            URLSearchParams.prototype.entries = function() {
                var self = this;
                return Object.keys(this._params).map(function(k) { return [k, self._params[k]]; });
            };
            URLSearchParams.prototype.forEach = function(callback) {
                var self = this;
                Object.keys(this._params).forEach(function(key) {
                    callback(self._params[key], key, self);
                });
            };
            URLSearchParams.prototype.getAll = function(key) {
                return this._params.hasOwnProperty(key) ? [this._params[key]] : [];
            };
            URLSearchParams.prototype.sort = function() {
                var sorted = {};
                var self = this;
                Object.keys(this._params).sort().forEach(function(k) { sorted[k] = self._params[k]; });
                this._params = sorted;
            };

            // Cheerio implementation
            var cheerio = {
                load: function(html) {
                    var docId = __cheerio_load(html);

                    var $ = function(selector, context) {
                        // Handle $(wrapper) - return wrapper as-is
                        if (selector && selector._elementIds) {
                            return selector;
                        }
                        // Handle $(selector, context) pattern
                        if (context && context._elementIds && context._elementIds.length > 0) {
                            return context.find(selector);
                        }
                        // Standard $(selector) call
                        return createCheerioWrapper(docId, selector);
                    };

                    $.html = function(el) {
                        if (el && el._elementIds && el._elementIds.length > 0) {
                            return __cheerio_html(el._docId || docId, el._elementIds[0]);
                        }
                        return __cheerio_html(docId, '');
                    };

                    return $;
                }
            };

            function createCheerioWrapper(docId, selector) {
                var ids = typeof selector === 'string' ? __cheerio_select(docId, selector) : '';
                return cheerioSelection(docId, ids);
            }

            // Handles are decimal indices, so no quoting or JSON parsing is needed.
            function cheerioSelection(docId, encoded) {
                var ids = !encoded ? [] : encoded.indexOf(',') < 0 ? [encoded] : encoded.split(',');
                return createCheerioWrapperFromIds(docId, ids);
            }

            function cheerioHandles(ids) {
                return ids.length === 1 ? ids[0] : ids.join(',');
            }

            function createCheerioWrapperFromIds(docId, ids) {
                var wrapper = {
                    _docId: docId,
                    _elementIds: ids,
                    length: ids.length,

                    each: function(callback) {
                        for (var i = 0; i < ids.length; i++) {
                            var elWrapper = createCheerioWrapperFromIds(docId, [ids[i]]);
                            callback.call(elWrapper, i, elWrapper);
                        }
                        return wrapper;
                    },

                    find: function(sel) {
                        return cheerioSelection(docId, ids.length && __cheerio_find(docId, cheerioHandles(ids), sel));
                    },

                    text: function() {
                        if (ids.length === 0) return '';
                        return __cheerio_text(docId, cheerioHandles(ids));
                    },

                    html: function() {
                        if (ids.length === 0) return '';
                        return __cheerio_html(docId, ids[0]);
                    },

                    attr: function(name) {
                        if (ids.length === 0) return undefined;
                        var val = __cheerio_attr(docId, ids[0], name);
                        return val === '__UNDEFINED__' ? undefined : val;
                    },

                    first: function() {
                        return createCheerioWrapperFromIds(docId, ids.length > 0 ? [ids[0]] : []);
                    },

                    last: function() {
                        return createCheerioWrapperFromIds(docId, ids.length > 0 ? [ids[ids.length - 1]] : []);
                    },

                    next: function() {
                        return cheerioSelection(docId, ids.length && __cheerio_next(docId, cheerioHandles(ids)));
                    },

                    prev: function() {
                        return cheerioSelection(docId, ids.length && __cheerio_prev(docId, cheerioHandles(ids)));
                    },

                    eq: function(index) {
                        if (index >= 0 && index < ids.length) {
                            return createCheerioWrapperFromIds(docId, [ids[index]]);
                        }
                        return createCheerioWrapperFromIds(docId, []);
                    },

                    get: function(index) {
                        if (typeof index === 'number') {
                            if (index >= 0 && index < ids.length) {
                                return createCheerioWrapperFromIds(docId, [ids[index]]);
                            }
                            return undefined;
                        }
                        return ids.map(function(id) {
                            return createCheerioWrapperFromIds(docId, [id]);
                        });
                    },

                    map: function(callback) {
                        var results = [];
                        for (var i = 0; i < ids.length; i++) {
                            var elWrapper = createCheerioWrapperFromIds(docId, [ids[i]]);
                            var result = callback.call(elWrapper, i, elWrapper);
                            if (result !== undefined && result !== null) {
                                results.push(result);
                            }
                        }
                        // Return object with get() for cheerio compatibility
                        return {
                            length: results.length,
                            get: function(index) {
                                if (typeof index === 'number') {
                                    return results[index];
                                }
                                return results;
                            },
                            toArray: function() {
                                return results;
                            }
                        };
                    },

                    filter: function(selectorOrCallback) {
                        if (typeof selectorOrCallback === 'function') {
                            var filteredIds = [];
                            for (var i = 0; i < ids.length; i++) {
                                var elWrapper = createCheerioWrapperFromIds(docId, [ids[i]]);
                                var result = selectorOrCallback.call(elWrapper, i, elWrapper);
                                if (result) {
                                    filteredIds.push(ids[i]);
                                }
                            }
                            return createCheerioWrapperFromIds(docId, filteredIds);
                        }
                        return wrapper;
                    },

                    children: function(sel) {
                        return this.find(sel || '*');
                    },

                    parent: function() {
                        return createCheerioWrapperFromIds(docId, []);
                    },

                    toArray: function() {
                        return ids.map(function(id) {
                            return createCheerioWrapperFromIds(docId, [id]);
                        });
                    }
                };

                return wrapper;
            }

            // Capture only the bundled source loader, before provider code runs.
            (function(root, load, compile, define) {
                function publish(value) {
                    define(root, 'CryptoJS', {
                        value: value, writable: true, configurable: true, enumerable: true
                    });
                }
                define(root, 'CryptoJS', {
                    configurable: true, enumerable: true, set: publish,
                    get: function() {
                        var source = load();
                        if (!source) return undefined;
                        var local = { exports: {} };
                        compile('module', 'exports', 'define', source)(local, local.exports, undefined);
                        publish(local.exports);
                        return local.exports;
                    }
                });
            })(globalThis, __crypto_source, Function, Object.defineProperty);

            // Require function for CommonJS modules
            var require = function(moduleName) {
                if (moduleName === 'cheerio' || moduleName === 'cheerio-without-node-native' || moduleName === 'react-native-cheerio') {
                    return cheerio;
                }
                if (moduleName === 'crypto-js') {
                    if (globalThis.CryptoJS) return globalThis.CryptoJS;
                    throw new Error("Module 'crypto-js' failed to load");
                }
                throw new Error("Module '" + moduleName + "' is not available");
            };

            // Array.prototype.flat polyfill
            if (!Array.prototype.flat) {
                Array.prototype.flat = function(depth) {
                    depth = depth === undefined ? 1 : Math.floor(depth);
                    if (depth < 1) return Array.prototype.slice.call(this);
                    return (function flatten(arr, d) {
                        return d > 0
                            ? arr.reduce(function(acc, val) {
                                return acc.concat(Array.isArray(val) ? flatten(val, d - 1) : val);
                            }, [])
                            : arr.slice();
                    })(this, depth);
                };
            }

            // Array.prototype.flatMap polyfill
            if (!Array.prototype.flatMap) {
                Array.prototype.flatMap = function(callback, thisArg) {
                    return this.map(callback, thisArg).flat();
                };
            }

            // Object.entries polyfill
            if (!Object.entries) {
                Object.entries = function(obj) {
                    var result = [];
                    for (var key in obj) {
                        if (obj.hasOwnProperty(key)) {
                            result.push([key, obj[key]]);
                        }
                    }
                    return result;
                };
            }

            // Object.fromEntries polyfill
            if (!Object.fromEntries) {
                Object.fromEntries = function(entries) {
                    var result = {};
                    for (var i = 0; i < entries.length; i++) {
                        result[entries[i][0]] = entries[i][1];
                    }
                    return result;
                };
            }

            // String.prototype.replaceAll polyfill
            if (!String.prototype.replaceAll) {
                String.prototype.replaceAll = function(search, replace) {
                    if (search instanceof RegExp) {
                        if (!search.global) {
                            throw new TypeError('replaceAll must be called with a global RegExp');
                        }
                        return this.replace(search, replace);
                    }
                    return this.split(search).join(replace);
                };
            }
        """.trimIndent()
    }

    private fun parseJsonResults(json: String): List<LocalScraperResult> {
        return try {
            val listType = object : com.google.gson.reflect.TypeToken<List<Map<String, Any?>>>() {}.type
            val results: List<Map<String, Any?>>? = gson.fromJson(json, listType)
            results?.mapNotNull { item ->
                // Handle URL - could be string or object with url property
                val urlValue = item["url"]
                val url = when (urlValue) {
                    is String -> urlValue.takeIf { it.isNotBlank() && !it.contains("[object") }
                    is Map<*, *> -> (urlValue["url"] as? String)?.takeIf { it.isNotBlank() }
                    else -> null
                } ?: return@mapNotNull null
                
                // Parse headers if present
                val headersValue = item["headers"]
                val headers: Map<String, String>? = when (headersValue) {
                    is Map<*, *> -> headersValue.entries
                        .filter { it.key is String && it.value is String }
                        .associate { (it.key as String) to (it.value as String) }
                        .takeIf { it.isNotEmpty() }
                    else -> null
                }
                
                LocalScraperResult(
                    title = item["title"]?.toString()?.takeIf { !it.contains("[object") } 
                        ?: item["name"]?.toString()?.takeIf { !it.contains("[object") } 
                        ?: "Unknown",
                    name = item["name"]?.toString()?.takeIf { !it.contains("[object") },
                    url = url,
                    quality = item["quality"]?.toString()?.takeIf { !it.contains("[object") },
                    size = item["size"]?.toString()?.takeIf { !it.contains("[object") },
                    language = item["language"]?.toString()?.takeIf { !it.contains("[object") },
                    provider = item["provider"]?.toString()?.takeIf { !it.contains("[object") },
                    type = item["type"]?.toString()?.takeIf { !it.contains("[object") },
                    seeders = (item["seeders"] as? Number)?.toInt(),
                    peers = (item["peers"] as? Number)?.toInt(),
                    infoHash = item["infoHash"]?.toString()?.takeIf { !it.contains("[object") },
                    headers = headers,
                    subtitles = parseSubtitles(item["subtitles"]),
                    audioDelayMs = ((item["behaviorHints"] as? Map<*, *>)?.get("audioDelayMs") as? Number)
                        .toStreamAudioDelayMs(),
                    audioDelayLanguage = ((item["behaviorHints"] as? Map<*, *>)?.get("audioDelayLanguage") as? String)
                        .toStreamAudioDelayLanguage(),
                    clearKeys = (item["behaviorHints"] as? Map<*, *>)?.get("clearKeys").toStreamClearKeys()
                )
            }?.filter { it.url.isNotBlank() } ?: emptyList()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to parse results: ${e.message}")
            emptyList()
        }
    }

    private fun parseSubtitles(raw: Any?): List<Subtitle> {
        val list = raw as? List<*> ?: return emptyList()
        return list.mapNotNull { entry ->
            val obj = entry as? Map<*, *> ?: return@mapNotNull null
            fun clean(value: Any?): String? =
                value?.toString()?.takeIf { it.isNotBlank() && !it.contains("[object") }
            val url = clean(obj["url"]) ?: return@mapNotNull null
            val rawHeaders = obj["headers"] as? Map<*, *>
            val headers = rawHeaders?.mapNotNull { (k, v) ->
                val kStr = clean(k) ?: return@mapNotNull null
                val vStr = clean(v) ?: return@mapNotNull null
                kStr to vStr
            }?.toMap()?.ifEmpty { null }

            Subtitle(
                id = clean(obj["id"]) ?: url,
                url = url,
                lang = clean(obj["language"]) ?: clean(obj["lang"]) ?: "Unknown",
                addonName = clean(obj["name"]) ?: "Plugin",
                addonLogo = null,
                isStreamProvided = true,
                headers = headers
            )
        }
    }
}

// Estimate TCP setup independently of DNS, TLS, server time and body size.
// Decay slow observations over subsequent successful connections. Reusing
// a pooled connection or cancelling a call must not teach a zero latency.
internal class PluginConnectBudget(private val clock: () -> Long = System::nanoTime) {
    @Volatile private var estimateMs = 1_000L
    @Volatile private var lastSuccess = clock()

    @Synchronized
    internal fun connected(elapsedNs: Long) {
        val ms = TimeUnit.NANOSECONDS.toMillis(elapsedNs).coerceIn(1, 5_000)
        val now = clock()
        estimateMs = maxOf(ms, estimateAt(now) * 7 / 8)
        lastSuccess = now
    }

    private fun estimateAt(now: Long): Long {
        // An idle TV may have changed networks since the previous search.
        return if (now - lastSuccess > TimeUnit.MINUTES.toNanos(1)) 1_000L else estimateMs
    }

    internal fun timeoutMs(remainingNs: Long): Int {
        // OkHttp applies this budget separately to each candidate address.
        val target = (estimateAt(clock()) * 6).coerceIn(1_500, 30_000)
        // Leave time for another address and response processing.
        val remaining = TimeUnit.NANOSECONDS.toMillis(remainingNs)
        return minOf(target, (remaining / 2).coerceAtLeast(1_000)).toInt()
    }

    fun listener(): okhttp3.EventListener = object : okhttp3.EventListener() {
        private var start: Long? = null

        override fun connectStart(call: Call, inetSocketAddress: java.net.InetSocketAddress, proxy: java.net.Proxy) {
            start = System.nanoTime()
        }

        override fun secureConnectStart(call: Call) = record(call)

        override fun connectEnd(
            call: Call, inetSocketAddress: java.net.InetSocketAddress, proxy: java.net.Proxy, protocol: okhttp3.Protocol?
        ) = record(call)

        private fun record(call: Call) {
            val since = start ?: return
            start = null
            if (!call.isCanceled()) connected(System.nanoTime() - since)
        }
    }
}

/** Share HTTP capacity across plugin invocations without blocking plugin workers. */
internal class PluginFetchLimiter(private val pressure: Pressure = Pressure()) {
    private val waiting = linkedSetOf<Provider>()
    private var running = 0

    class Sample(val cpuMs: Long, val gcMs: Long, val heapPct: Int, val availablePct: Int) {
        companion object {
            fun read(): Sample {
                val vm = Runtime.getRuntime()
                val heapPct = ((vm.totalMemory() - vm.freeMemory()) * 100 / vm.maxMemory()).toInt()
                val gcMs = android.os.Debug.getRuntimeStat("art.gc.gc-time")?.toLongOrNull() ?: 0L
                return Sample(android.os.Process.getElapsedCpuTime(), gcMs, heapPct, availableMemoryPct())
            }

            // MemAvailable includes reclaimable pages. A restricted /proc should not throttle work.
            private fun availableMemoryPct(): Int = try {
                java.io.File("/proc/meminfo").bufferedReader(bufferSize = 512).use { reader ->
                    var total = 0L
                    repeat(5) {
                        val line = reader.readLine() ?: return@use 100
                        val kb = line.substringAfter(':').trim().substringBefore(' ').toLongOrNull() ?: return@repeat
                        if (line.startsWith("MemTotal:")) total = kb
                        if (line.startsWith("MemAvailable:") && total > 0) return@use (kb * 100 / total).toInt()
                    }
                    100
                }
            } catch (_: java.io.IOException) {
                100
            } catch (_: SecurityException) {
                100
            }
        }
    }

    class Pressure(
        private val clock: () -> Long = { android.os.SystemClock.elapsedRealtime() },
        private val cores: Int = Runtime.getRuntime().availableProcessors(),
        private val read: () -> Sample = { Sample.read() }
    ) {
        private val sampling = java.util.concurrent.atomic.AtomicBoolean()
        @Volatile private var lastMs = -1_000L
        private var previous: Sample? = null
        private var consecutive = 0
        @Volatile var limit = MAX_PLUGIN_REQUESTS
            private set

        fun refresh() {
            val now = clock()
            if (now - lastMs < 1_000 || !sampling.compareAndSet(false, true)) return
            try {
                val elapsed = now - lastMs
                if (elapsed < 1_000) return
                lastMs = now
                val sample = try {
                    read()
                } catch (_: RuntimeException) {
                    // Optional counters must never prevent a queued request from resuming.
                    consecutive = 0
                    previous = null
                    return
                }
                val prior = previous
                previous = sample
                if (prior == null) return

                val cpu = (sample.cpuMs - prior.cpuMs) * 100 / elapsed / cores
                val gc = (sample.gcMs - prior.gcMs) * 100 / elapsed
                val hot = cpu >= 85 || gc >= 20 || sample.heapPct >= 85 || sample.availablePct <= 6
                val cool = cpu <= 65 && gc <= 10 && sample.heapPct <= 75 && sample.availablePct >= 10
                val normal = limit == MAX_PLUGIN_REQUESTS
                val switching = if (normal) hot else cool
                consecutive = if (switching) consecutive + 1 else 0
                if (consecutive == 2) {
                    limit = if (normal) 12 else MAX_PLUGIN_REQUESTS
                    consecutive = 0
                }
            } finally {
                sampling.set(false)
            }
        }
    }

    // Lend idle slots to a burst, while keeping the last quarter for light providers.
    // Once load rises only new admissions are throttled. Never cancel useful work.
    private fun providerLimit(limit: Int) = if (running < limit * 3 / 4) limit / 2 else 4

    inner class Provider {
        private val pending = ArrayDeque<CompletableDeferred<Unit>>()
        private var active = 0
        private var started = 0

        suspend fun <T> withPermit(block: suspend () -> T): T {
            pressure.refresh()
            val ticket = synchronized(this@PluginFetchLimiter) {
                val limit = pressure.limit
                if (waiting.isEmpty() && running < limit && active < providerLimit(limit)) {
                    reserve()
                    null
                } else {
                    waiting.add(this)
                    CompletableDeferred<Unit>().also(pending::addLast)
                }
            }
            try {
                if (ticket != null) {
                    drainQueue()
                    ticket.await()
                }
                coroutineContext.ensureActive()
                return block()
            } finally {
                // Removal fails if a permit was already reserved, even before await resumes.
                val queued = synchronized(this@PluginFetchLimiter) {
                    if (ticket != null && !ticket.isCompleted && pending.remove(ticket)) {
                        if (pending.isEmpty()) waiting.remove(this)
                    } else {
                        active--
                        running--
                    }
                    waiting.isNotEmpty()
                }
                if (queued) {
                    pressure.refresh()
                    drainQueue()
                }
            }
        }

        private fun reserve() {
            active++
            started++
            running++
        }

        private fun drainQueue() {
            // Recovery can reopen several slots at once. Resume waiters outside the lock.
            while (true) {
                val ticket = synchronized(this@PluginFetchLimiter) {
                    val limit = pressure.limit
                    if (running >= limit || waiting.isEmpty()) return
                    val perProvider = providerLimit(limit)
                    val next = waiting.asSequence().filter { it.active < perProvider }
                        .minWithOrNull(compareBy<Provider> { it.active }.thenBy { it.started }) ?: return
                    next.reserve()
                    val granted = next.pending.removeFirst()
                    if (next.pending.isEmpty()) waiting.remove(next)
                    granted
                }
                ticket.complete(Unit)
            }
        }
    }
}
