package com.nuvio.tv.core.plugin

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderBytecodeTest {
    @Test
    fun roundTripRepeatedScriptsWithinCacheBudget() {
        val script = ByteArray(115000) { (it % 197).toByte() }
        val cache = List(129) { ProviderBytecode(script) }
        assertTrue(cache.sumOf { 256 + it.storedSize } <= 4 * 1024 * 1024)
        cache.forEach { assertArrayEquals(script, it.read()) }
    }

    @Test
    fun tinyAndIncompressibleScriptsStayRaw() {
        for (size in listOf(0, 130, 100000)) {
            val script = kotlin.random.Random(10).nextBytes(size)
            val entry = ProviderBytecode(script)
            assertEquals(size, entry.storedSize)
            assertArrayEquals(script, entry.read())
        }
    }
}
