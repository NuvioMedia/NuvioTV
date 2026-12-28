package com.nuvio.tv.core.plugin

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderBytecodeTest {
    @Test
    fun compressionCanGrowPastTheInitialBufferWithoutLosingData() {
        val script = kotlin.random.Random(123).nextBytes(150_000) + ByteArray(100_000)
        val entry = ProviderBytecode(script, maxStoredSize = 190_000)
        assertTrue(entry.storedSize in 150_000..190_000)
        assertArrayEquals(script, entry.read())
    }

    @Test
    fun roundTripRepeatedScriptsWithinCacheBudget() {
        val script = ByteArray(115000) { (it % 197).toByte() }
        val cache = List(129) { ProviderBytecode(script) }
        assertTrue(cache.sumOf { 256 + it.storedSize } <= 4 * 1024 * 1024)
        cache.forEach { assertArrayEquals(script, it.read()) }
    }

    @Test
    fun boundedCompressionNeverExposesAPartialStream() {
        val script = ByteArray(512 * 1024) { (it % 197).toByte() }
        val tooSmall = ProviderBytecode(script, maxStoredSize = 512)
        assertEquals(script.size, tooSmall.storedSize)
        assertArrayEquals(script, tooSmall.read())
        val fits = ProviderBytecode(script, maxStoredSize = 16 * 1024)
        assertTrue(fits.storedSize <= 16 * 1024)
        assertArrayEquals(script, fits.read())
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
