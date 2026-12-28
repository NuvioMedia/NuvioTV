package com.nuvio.tv.core.plugin

import okhttp3.Headers
import org.junit.Assert.assertEquals
import org.junit.Test

class FetchResponseHeadersTest {

    @Test
    fun mixedCaseDuplicatesAreJoinedBeforeApplyingTheLengthLimit() {
        val full = "x".repeat(8192)
        val headers = Headers.Builder()
            .add("X-Long", full)
            .add("x-long", "more")
            .add("X-LONG", "last")
            .add("X-Full", full)
            .add("X-Short", "")
            .add("x-short", "end")
            .build().toPluginResponseHeaders()
        assertEquals(truncateString("$full,more,last", 8192), headers["x-long"])
        assertEquals(full, headers["x-full"])
        assertEquals(",end", headers["x-short"])
    }

    @Test
    fun `response headers preserve duplicate values`() {
        val headers = Headers.Builder()
            .add("X-Test", "Hello")
            .add("X-Test", "World")
            .build()

        assertEquals("Hello,World", headers.toPluginResponseHeaders()["x-test"])
    }
}
