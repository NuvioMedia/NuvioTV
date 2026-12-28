package com.nuvio.tv.core.plugin

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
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
}
