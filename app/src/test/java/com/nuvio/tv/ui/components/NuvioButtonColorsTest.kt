package com.nuvio.tv.ui.components

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NuvioButtonColorsTest {
    private val sources = File("src/main/java").also { assertTrue("run from the app module", it.isDirectory) }
        .walk().filter { it.extension == "kt" && it.name != "NuvioButtonDefaults.kt" }.toList()

    @Test fun `buttons take their colours from NuvioButtonDefaults`() {
        val direct = Regex("""(?<![\w.])ButtonDefaults\.colors\(""")
        val offenders = sources.flatMap { file ->
            file.readLines().mapIndexedNotNull { i, line ->
                "${file.invariantSeparatorsPath}:${i + 1}".takeIf { direct.containsMatchIn(line) }
            }
        }
        assertEquals(emptyList<String>(), offenders)
    }

    @Test fun `every tv Button passes its colours`() {
        val button = Regex("""(?<![\w.])Button\(""")
        val offenders = sources.filter { "import androidx.tv.material3.Button\n" in it.readText() }.flatMap { file ->
            val text = file.readText()
            button.findAll(text).filterNot { Regex("""\bcolors\s*=""").containsMatchIn(arguments(text, it.range.last + 1)) }
                .map { "${file.invariantSeparatorsPath}:${text.take(it.range.first).count { c -> c == '\n' } + 1}" }
                .toList()
        }
        assertEquals(emptyList<String>(), offenders)
    }

    private fun arguments(text: String, start: Int): String {
        var depth = 1
        var i = start
        while (depth > 0 && i < text.length) {
            when (text[i]) { '(' -> depth++; ')' -> depth-- }
            i++
        }
        return text.substring(start, i - 1)
    }
}
