package com.nuvio.tv.core.plugin

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import java.net.SocketTimeoutException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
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
