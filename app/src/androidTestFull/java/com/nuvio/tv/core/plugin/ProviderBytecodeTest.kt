package com.nuvio.tv.core.plugin

import com.dokar.quickjs.quickJs
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderBytecodeTest {
    @Test
    fun compressedScriptFitsOnlyWhenTheCompletePayloadFits() = runBlocking {
        val text = "Türkiye 🌍".repeat(4096)
        val code = "globalThis.value = '$text'; globalThis.runs = (globalThis.runs || 0) + 1"
        val entry = quickJs {
            val script = requireNotNull(evaluateAndCache(code, "test.js"))
            assertTrue(script.storedSize in 1 until script.bytecodeSize)
            assertNull(evaluateAndCache(code, "test.js", maxStoredSize = script.storedSize - 1))
            assertNull(evaluateAndCache(code, "test.js", maxBytecodeSize = script.bytecodeSize - 1))
            val exact = requireNotNull(evaluateAndCache(code, "test.js", maxStoredSize = script.storedSize))
            assertEquals(4L, evaluate<Long>("runs"))
            exact
        }
        quickJs {
            evaluateCached(entry)
            assertEquals(text, evaluate<String>("value"))
            assertEquals(1L, evaluate<Long>("runs"))
        }
    }

    @Test
    fun smallScriptsStayRawAndCanBeReused() = runBlocking {
        val entry = quickJs {
            requireNotNull(evaluateAndCache("globalThis.n = 42", "small.js"))
        }
        assertEquals(entry.bytecodeSize, entry.storedSize)
        quickJs {
            evaluateCached(entry)
            assertEquals(42L, evaluate<Long>("n"))
        }
    }
}
