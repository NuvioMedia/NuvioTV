package com.nuvio.tv.core.plugin

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.net.SocketTimeoutException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginRuntimeIntegrationTest {
    private val runtime = PluginRuntime()

    private suspend fun execute(code: String, scraper: String = "demo", id: String = "42"): String =
        runtime.executePlugin(
            code = code,
            tmdbId = id,
            mediaType = "tv",
            season = 1,
            episode = 2,
            scraperId = scraper,
            scraperSettings = mapOf("label" to "setting-$id")
        ).single().title

    @Test
    fun repeatedUrlsReuseParsedFieldsButKeepIndependentSearchParams() = runBlocking {
        val code = """
            const parse = __parse_url;
            let calls = 0;
            Object.defineProperty(globalThis, '__parse_url', {
                value(href) { calls++; return parse(href); }
            });
            exports.getStreams = () => {
                const base = 'https://example.invalid:8443/dir/page';
                const first = new URL('part?k=a%20b#top', base);
                first.searchParams.set('k', 'changed');
                first.pathname = 'changed';
                const second = new URL('/dir/part?k=a%20b#top', base);
                const next = new URL('next', second);
                return [{
                    url: second.href,
                    title: [calls, second.origin, second.pathname, second.searchParams.get('k'),
                            second.hash, next.pathname, next.searchParams.toString()].join('|')
                }];
            };
        """.trimIndent()
        assertEquals("2|https://example.invalid:8443|/dir/part|a b|#top|/dir/next|", execute(code))
    }

    @Test
    fun base64PaddingAndInvalidLengthMatchThePluginDecoder() = runBlocking {
        val code = """
            exports.getStreams = () => {
                const decoded = ['YQ==', 'YWI=', 'YWJj', 'YQ', ''].map(atob);
                try { atob('Y==='); } catch (error) { decoded.push(error.message); }
                return [{ url: 'https://example.invalid/test', title: decoded.join('|') }];
            };
        """.trimIndent()
        assertEquals("a|ab|abc|a||InvalidCharacterError", execute(code))
    }

    @Test
    fun sameScraperCanChangeSourceAndSwitchBackDespiteHashCollision() = runBlocking {
        fun source(tag: String) = """
            exports.getStreams = () => [{ title: '$tag', url: 'https://example.invalid/test' }];
        """.trimIndent()
        val first = source("Aa")
        val second = source("BB")
        assertEquals(first.hashCode(), second.hashCode())
        assertEquals("Aa", execute(first))
        assertEquals("BB", execute(second))
        assertEquals("Aa", execute(first))
    }

    @Test
    fun reclaimedSourceReusesBytecodeOnlyForMatchingContents() = runBlocking {
        val cache = PluginRuntime::class.java.getDeclaredField("providerBytecode").apply {
            isAccessible = true
        }.get(runtime) as android.util.LruCache<*, *>
        fun entry() = requireNotNull(cache.snapshot().values.single())
        fun forgetSource(item: Any) {
            val source = item.javaClass.getDeclaredField("source").apply { isAccessible = true }
            (source.get(item) as java.lang.ref.WeakReference<*>).clear()
        }

        // Both variants share the sampled prefix, length, and Java String hash.
        val code = "exports.getStreams = () => [{ url: 'https://example.invalid/test', title: 'Aa' }];"
        assertEquals("Aa", execute(code))
        val compiled = entry()
        forgetSource(compiled)
        assertEquals("Aa", execute(String(code.toCharArray())))
        org.junit.Assert.assertSame(compiled, entry())
        forgetSource(compiled)
        assertEquals("BB", execute(code.replace("Aa", "BB")))
    }

    @Test
    fun largeScriptUsesSeparateCacheAndKeepsMovieArgumentsUndefined() = runBlocking {
        val script = "/*" + "x".repeat(140000) + """*/
            exports.getStreams = (id, type, s, e) => [{
                title: [id, type, typeof s, typeof e].join('/'), url: 'https://example.invalid/test'
            }];
        """
        fun entries(name: String) = (PluginRuntime::class.java.getDeclaredField(name).apply {
            isAccessible = true
        }.get(runtime) as android.util.LruCache<*, *>).snapshot().values
        for (id in listOf("10", "11")) {
            val title = runtime.executePlugin(script, id, "movie", null, null, "bundle").single().title
            assertEquals("$id/movie/undefined/undefined", title)
        }
        assertEquals(1, entries("largeProviderBytecode").size)
        assertEquals(0, entries("providerBytecode").size)
    }

    @Test
    fun cachedCodeUsesIndependentGlobalsAndCurrentArgumentsInParallel() = runBlocking {
        val code = """
            globalThis.launches = (globalThis.launches || 0) + 1;
            const settings = SCRAPER_SETTINGS.label;
            module.exports.getStreams = async function(id, type, season, episode) {
                await Promise.resolve();
                return [{
                    title: [SCRAPER_ID, settings, id, type, season, episode, launches].join('/'),
                    url: 'https://example.invalid/test'
                }];
            };
        """.trimIndent()
        assertEquals("demo/setting-42/42/tv/1/2/1", execute(code))
        val results = (1..10).map { index ->
            async(Dispatchers.IO) { execute(code, "source-$index", index.toString()) }
        }.awaitAll()
        assertEquals((1..10).map { "source-$it/setting-$it/$it/tv/1/2/1" }, results)
    }

    @Test
    fun computedRequireInitializesOnceAndPreservesProviderExports() = runBlocking {
        val code = """
            const key = ['Crypto', 'JS'].join('');
            const deferred = typeof Object.getOwnPropertyDescriptor(globalThis, key).get;
            const provider = module.exports;
            module.exports.getStreams = function() {
                const name = ['crypto', 'js'].join('-');
                const lib = require(name);
                const same = lib === require(name) && lib === globalThis[key];
                const intact = module.exports === provider;
                return [{
                    title: [deferred, same, intact, lib.SHA256('abc').toString()].join('/'),
                    url: 'https://example.invalid/test'
                }];
            };
        """.trimIndent()
        val expected = "function/true/true/ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        assertEquals(expected, execute(code))
        assertEquals(expected, execute(code))
    }

    @Test
    fun explicitCryptoJsCanBeUsedAtProviderInitializationAndDuringInvocation() = runBlocking {
        val code = """
            const library = require('crypto-js');
            const tag = CryptoJS.enc.Utf8.parse('Nuvio');
            exports.getStreams = () => [{
                title: library.enc.Base64.stringify(tag),
                url: 'https://example.invalid/test'
            }];
        """.trimIndent()
        assertEquals("TnV2aW8=", execute(code))
        assertEquals("TnV2aW8=", execute(code))
    }

    private fun useClient(client: OkHttpClient) {
        PluginRuntime::class.java.getDeclaredField("httpClient").apply {
            isAccessible = true
            set(runtime, client)
        }
    }

    @Test
    fun timersFireOnTheJsLoopAndUnusedTimeoutsDoNotDelayCompletion() = runBlocking {
        val code = """
            exports.getStreams = async () => {
                let n = 0;
                const stale = setTimeout(() => { n = 200; }, 1);
                clearTimeout(stale);
                setTimeout(() => { n = 300; }, 30000);
                const x = await new Promise(resolve => {
                    const id = setInterval(arg => {
                        if (++n === 2) { clearInterval(id); resolve(arg); }
                    }, 30, 'ready');
                });
                return [{title:[x,n].join('/'), url:'https://example.invalid/test'}];
            };
        """.trimIndent()
        val start = System.nanoTime()
        assertEquals("ready/2", withTimeout(3000) { execute(code) })
        assertTrue(System.nanoTime() - start >= TimeUnit.MILLISECONDS.toNanos(50))
    }

    private fun useSlowAndFastCalls(started: CountDownLatch, cancelled: CountDownLatch) {
        useClient(OkHttpClient.Builder().eventListener(object : okhttp3.EventListener() {
            override fun canceled(call: okhttp3.Call) {
                if (call.request().url.encodedPath == "/slow") cancelled.countDown()
            }
        }).addInterceptor { chain ->
            if (chain.request().url.encodedPath == "/slow") {
                started.countDown()
                cancelled.await(3, TimeUnit.SECONDS)
                throw SocketTimeoutException("aborted")
            }
            started.await(2, TimeUnit.SECONDS)
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body("fast".toResponseBody()).build()
        }.build())
    }

    @Test
    fun clearingAnIntervalBetweenTicksPreservesIndependentTimeouts() = runBlocking {
        val code = """
            exports.getStreams = async () => {
                const events = [];
                const done = await new Promise(resolve => {
                    const handle = setInterval((label, number) => {
                        events.push(label + number);
                        if (events.length === 3) Promise.resolve().then(() => {
                            clearTimeout(handle);
                            clearInterval(handle);
                            setTimeout(resolve, 25, 'done');
                        });
                    }, 5, 'tick', 7);
                });
                return [{title: events.concat(done).join('/'), url: 'https://example.invalid/test'}];
            };
        """.trimIndent()
        assertEquals("tick7/tick7/tick7/done", withTimeout(3000) { execute(code) })
    }

    @Test
    fun returningEarlyCancelsUnfinishedFetchWithoutAnAbortSignal() = runBlocking {
        val started = CountDownLatch(1)
        val cancelled = CountDownLatch(1)
        useSlowAndFastCalls(started, cancelled)
        val code = """
            exports.getStreams = async () => {
                fetch('https://example.invalid/slow').catch(() => {});
                const fast = await (await fetch('https://example.invalid/fast')).text();
                return [{title:fast, url:'https://example.invalid/test'}];
            };
        """.trimIndent()
        assertEquals("fast", withTimeout(2500) { execute(code) })
        assertEquals(0L, started.count)
        assertEquals(0L, cancelled.count)
    }

    @Test
    fun abortInterruptsTheSelectedCallWhileAnotherFetchSucceeds() = runBlocking {
        val started = CountDownLatch(1)
        val cancelled = CountDownLatch(1)
        useSlowAndFastCalls(started, cancelled)
        val code = """
            exports.getStreams = async () => {
                const ctrl = new AbortController();
                const slow = fetch('https://example.invalid/slow', {signal: ctrl.signal}).catch(e => e.name);
                const fast = await (await fetch('https://example.invalid/fast')).text();
                ctrl.abort();
                return [{title:[fast,await slow].join('/'),url:'https://example.invalid/test'}];
            };
        """.trimIndent()
        assertEquals("fast/AbortError", withTimeout(2500) { execute(code) })
        assertEquals(0L, started.count)
        assertEquals(0L, cancelled.count)
    }

    @Test
    fun abortWorksBeforeDispatchAndWithATimeout() = runBlocking {
        val code = """
            exports.getStreams = async () => {
                const ctrl = new AbortController();
                let calls = 0;
                ctrl.signal.addEventListener('abort', () => calls++);
                const pending = fetch('https://example.invalid/never', {signal:ctrl.signal});
                ctrl.abort('same tick');
                ctrl.abort();
                const value = await pending.catch(e => e);
                const pre = await fetch('https://example.invalid/pre', {signal:AbortSignal.abort()})
                    .catch(e => e.name);
                const timed = await new Promise(resolve => {
                    const signal = AbortSignal.timeout(20);
                    signal.onabort = () => resolve(signal.reason.name);
                });
                return [{title:[value,pre,timed,calls].join('/'), url:'https://example.invalid/test'}];
            };
        """.trimIndent()
        assertEquals("same tick/AbortError/TimeoutError/1", withTimeout(3000) { execute(code) })
    }

    @Test
    fun fetchDeadlineLeavesTimeToReturnPartialResults() = runBlocking {
        var remaining = Long.MAX_VALUE
        useClient(OkHttpClient.Builder().addInterceptor { chain ->
            remaining = chain.call().timeout().deadlineNanoTime() - System.nanoTime()
            throw SocketTimeoutException("provider deadline")
        }.build())
        val code = """
            exports.getStreams = async function() {
                const found = [{title: 'partial', url: 'https://example.invalid/first'}];
                const response = await fetch('https://example.invalid/slow');
                if (response.ok || response.status !== 0 || await response.text() !== '') return [];
                return found;
            };
        """.trimIndent()
        assertEquals("partial", execute(code))
        assertTrue(remaining in 1L..TimeUnit.SECONDS.toNanos(59))
    }

    @Test
    fun onlyOneShortRateLimitedGetCanRetryPerExecution() = runBlocking {
        val attempts = java.util.concurrent.atomic.AtomicInteger()
        useClient(OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val ok = attempts.incrementAndGet() == 4
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(if (ok) 200 else 429).message("rate")
                .header("Retry-After", if (request.url.encodedPath == "/long") "120" else "0")
                .body("body".toResponseBody()).build()
        }.build())
        val code = """
            exports.getStreams = async () => {
                const url = 'https://example.invalid/';
                const codes = [];
                codes.push((await fetch(url, {method: 'POST'})).status);
                codes.push((await fetch(url + 'long')).status);
                codes.push((await fetch(url)).status);
                codes.push((await fetch(url)).status);
                return [{title: codes.join('/'), url}];
            };
        """.trimIndent()
        assertEquals("429/429/200/429", execute(code))
        assertEquals(5, attempts.get())
    }

    @Test
    fun headKeepsHeadersAndSkipsTheBodyWithEitherRedirectPolicy() = runBlocking {
        useClient(OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK")
                .header("X-Method", request.method)
                .header("Content-Length", "5")
                .body("hello".toResponseBody())
                .build()
        }.build())
        val code = """
            exports.getStreams = async function() {
                const url = 'https://example.invalid/test';
                const probes = [];
                for (const redirect of ['follow', 'manual']) {
                    const response = await fetch(url, {method: 'head', redirect});
                    probes.push(response.headers.get('X-Method'), response.headers.get('Content-Length'),
                        (await response.text()).length, (await response.arrayBuffer()).byteLength);
                }
                const get = await fetch(url);
                probes.push(get.headers.get('X-Method'), await get.text());
                return [{title: probes.join('/'), url}];
            };
        """.trimIndent()
        assertEquals("HEAD/5/0/0/HEAD/5/0/0/GET/hello", execute(code))
    }

    @Test
    fun fetchBodiesRemainIndependentAcrossRepeatedReads() = runBlocking {
        val json = """{"a":"ç🌐"}"""
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val bytes = when (request.url.encodedPath) {
                "/binary" -> byteArrayOf(0, 127, -128, -1)
                else -> json.toByteArray()
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(bytes.toResponseBody()).build()
        }.build()
        useClient(client)
        val code = """
            exports.getStreams = async function() {
                const text = await fetch('https://example.invalid/text');
                const binary = await fetch('https://example.invalid/binary');
                const json = await text.json();
                json.a = 'mutated';
                const first = new Uint8Array(await binary.arrayBuffer());
                first[0] = 42;
                const again = new Uint8Array(await binary.arrayBuffer());
                const utf8 = new Uint8Array(await text.arrayBuffer());
                const tag = [(await text.json()).a, await text.text(), again.join(','), utf8.join(',')].join('/');
                return [{title: tag, url: 'https://example.invalid/test'}];
            };
        """.trimIndent()
        val utf8 = json.toByteArray().joinToString(",") { (it.toInt() and 255).toString() }
        assertEquals("ç🌐/$json/0,127,128,255/$utf8", execute(code))
    }

    @Test
    fun unknownLengthResponsesDoNotExposeUnusedBufferCapacity() = runBlocking {
        useClient(OkHttpClient.Builder().addInterceptor { chain ->
            val bytes = when (chain.request().url.encodedPath) {
                "/text" -> "a".repeat(17_000).toByteArray()
                "/binary" -> byteArrayOf(0, -1, 3)
                else -> byteArrayOf()
            }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(okio.Buffer().write(bytes).asResponseBody()).build()
        }.build())
        val code = """
            exports.getStreams = async function() {
                const text = await fetch('https://example.invalid/text');
                const binary = await fetch('https://example.invalid/binary');
                const empty = await fetch('https://example.invalid/empty');
                const tag = [(await text.text()).length, (await text.arrayBuffer()).byteLength,
                    new Uint8Array(await binary.arrayBuffer()).join(','), (await empty.text()).length];
                return [{title: tag.join('/'), url: 'https://example.invalid/test'}];
            };
        """.trimIndent()
        assertEquals("17000/17000/0,255,3/0", execute(code))
    }

    @Test
    fun consoleWorksWithCachedProvidersAndTrailingComments() = runBlocking {
        val code = """
            exports.getStreams = function() {
                console.log("debug", 42);
                console.debug("trace");
                console.info("information");
                console.warn("warning");
                console.error("test");
                return [{title: "ok", url: "https://example.invalid/test"}];
            }; // end
        """.trimIndent()
        repeat(2) { assertEquals("ok", execute(code)) }
    }

    @Test
    fun parallelFetchStartsBothRequestsBeforeEitherFinishes() = runBlocking {
        val started = CountDownLatch(2)
        useClient(OkHttpClient.Builder().addInterceptor { chain ->
            started.countDown()
            val concurrent = started.await(3, TimeUnit.SECONDS)
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(concurrent.toString().toResponseBody()).build()
        }.build())
        val code = """
            exports.getStreams = async function() {
                const texts = await Promise.all(['one', 'two'].map(async path =>
                    (await fetch('https://example.invalid/' + path)).text()));
                return [{title: texts.join('/'), url:'https://example.invalid/test'}];
            };
        """.trimIndent()
        assertEquals("true/true", execute(code))
    }

    @Test
    fun partialBatchesAreCumulativeAndFinalListWins() = runBlocking {
        val code = """
            exports.getStreams = async function(id, type, s, e, options) {
                const a = {title:'A', url:'https://example.invalid/a'};
                const b = {title:'B', url:'https://example.invalid/b'};
                options.onProgress({streams:[a],done:false});
                await Promise.resolve();
                options.onBatch({streams:[a,b]});
                options.onBatch({streams:[b],allStreams:[a,b]});
                options.onProgress({streams:[],allStreams:[b],done:true});
                return [b];
            };
        """.trimIndent()
        val partials = mutableListOf<List<String>>()
        val result = runtime.executePlugin(code, "42", "movie", null, null, "demo") { list ->
            partials.add(list.map { it.title })
        }
        assertEquals(listOf(listOf("A"), listOf("A", "B")), partials)
        assertEquals("B", result.single().title)
    }

    @Test
    fun partialsSurviveProviderFailureButNotAnExplicitEmptyFinal() = runBlocking {
        suspend fun runWithEnding(ending: String) = runtime.executePlugin(
            """
                exports.getStreams = async function(id, type, s, e, options) {
                    options.onProgress({streams:[{title:'A', url:'https://example.invalid/a'}]});
                    $ending
                };
            """.trimIndent(), "42", "movie", null, null, "demo", onPartial = {}
        )
        assertEquals("A", runWithEnding("throw Error('failed');").single().title)
        assertTrue(runWithEnding("return [];").isEmpty())
    }
}
