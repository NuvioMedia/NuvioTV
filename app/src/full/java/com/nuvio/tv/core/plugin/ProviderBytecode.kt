package com.nuvio.tv.core.plugin

import java.util.zip.DataFormatException
import java.util.zip.Deflater
import java.util.zip.Inflater

/** Only stores bytecode produced in this process. Each reader owns its inflater. */
internal class ProviderBytecode(bytes: ByteArray, maxStoredSize: Int = bytes.size) {
    private val originalSize = bytes.size
    private val stored = if (bytes.size < 4096) bytes else compress(bytes, maxStoredSize)
    val storedSize: Int get() = stored.size

    fun read(): ByteArray? {
        if (stored.size == originalSize) return stored
        val inflater = Inflater()
        return try {
            inflater.setInput(stored)
            val result = ByteArray(originalSize)
            val count = inflater.inflate(result)
            result.takeIf { count == originalSize && inflater.finished() && inflater.remaining == 0 }
        } catch (_: DataFormatException) {
            null
        } finally {
            inflater.end()
        }
    }

    private fun compress(input: ByteArray, maxStoredSize: Int): ByteArray {
        val encoder = Deflater(Deflater.BEST_SPEED)
        return try {
            encoder.setInput(input)
            encoder.finish()
            val buffer = ByteArray(minOf(input.size - 1, maxStoredSize))
            val count = encoder.deflate(buffer)
            if (encoder.finished()) buffer.copyOf(count) else input
        } finally {
            encoder.end()
        }
    }
}
