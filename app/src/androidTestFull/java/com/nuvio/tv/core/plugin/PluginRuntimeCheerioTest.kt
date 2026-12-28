package com.nuvio.tv.core.plugin

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class PluginRuntimeCheerioTest {
    private fun execute(body: String): String = runBlocking {
        val code = """
            const cheerio = require('cheerio');
            exports.getStreams = () => {
                $body
                return [{title: values.join('|'), url: 'https://example.invalid/test'}];
            };
        """.trimIndent()
        PluginRuntime().executePlugin(code, "42", "movie", null, null, "dom").single().title
    }

    @Test
    fun batchedFindPreservesOverlappingParentsAndElementOrder() {
        val result = execute("""
            const q = cheerio.load('<div><a href="x">A</a><div><a>B</a></div></div><div><a>C</a></div>');
            const parents = q('div');
            const links = parents.find('a');
            const values = [
                links.text(), q('a', parents).text(), links.eq(0).attr('href'),
                links.first().next().text(), links.first().next().prev().text(),
                q('a:contains("C")').html(), parents.find('[').length
            ];
        """.trimIndent())
        assertEquals("A B B C|A B B C|x|B|A|C|0", result)
    }

    @Test
    fun siblingBatchesPreserveOrderAcrossMissingAndMultiDigitHandles() {
        val result = execute("""
            const q = cheerio.load(Array.from({length: 12}, (_, n) =>
                '<div><b>' + n + '</b>' + (n % 2 ? '<i>' + n + '</i>' : '') + '</div>'
            ).join(''));
            const labels = q('b');
            const siblings = labels.next();
            const values = [
                labels.first().text(), labels.last().text(), labels.prev().length,
                siblings.text(), siblings.prev().text(), siblings.next().length,
                siblings.filter((i) => i % 2 === 0).text()
            ];
        """.trimIndent())
        assertEquals("0|11|0|1 3 5 7 9 11|1 3 5 7 9 11|0|1 5 9", result)
    }

    @Test
    fun evictionReleasesOnlyTheOldestDocumentAndItsHandles() {
        val result = execute("""
            const oldest = cheerio.load('<b>oldest</b>');
            const stale = oldest('b');
            const second = cheerio.load('<b>second</b>');
            const kept = second('b');
            for (let i = 0; i < 6; i++) cheerio.load('<b>other</b>');
            const before = stale.text();
            const last = cheerio.load('<b>last</b>');
            const values = [
                before, stale.text(), oldest('b').length, kept.text(), last('b').text(), last.html(kept)
            ];
        """.trimIndent())
        assertEquals("oldest||0|second|last|second", result)
    }
}
