package com.nuvio.tv.core.player

import android.content.Context
import android.graphics.Typeface
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

@Serializable
data class SubtitleFont(val id: String, val name: String, val legacyIds: List<String> = emptyList())

object SubtitleFonts {
    const val DEFAULT = "default"
    const val SERIF = "serif"
    const val MONO = "mono"
    const val MAX_BYTES = 10 * 1024 * 1024
    val builtIn = listOf(DEFAULT, SERIF, MONO)
    private val customId = Regex("custom-[a-f0-9-]{36}")

    fun isCustom(id: String): Boolean = customId.matches(id)

    /** Same file, same id on every device: a UUIDv8 built from the file's SHA-256. */
    fun contentId(bytes: ByteArray): String {
        val hash = MessageDigest.getInstance("SHA-256").digest(bytes)
        hash[6] = ((hash[6].toInt() and 0x0f) or 0x80).toByte()
        hash[8] = ((hash[8].toInt() and 0x3f) or 0x80).toByte()
        val buffer = ByteBuffer.wrap(hash)
        return "custom-${UUID(buffer.long, buffer.long)}"
    }

    fun isContentId(id: String): Boolean = id.getOrNull("custom-".length + 14) == '8'
}

class SubtitleFontStore private constructor(private val dir: File) {
    private val json = Json { ignoreUnknownKeys = true }
    private val typefaces = ConcurrentHashMap<String, Typeface>()
    private val lineHeights = ConcurrentHashMap<String, Float>()
    private val mutableFonts = MutableStateFlow(migrateLegacyIds(readIndex()))
    val fonts: StateFlow<List<SubtitleFont>> = mutableFonts.asStateFlow()

    /** Maps an id saved before ids were derived from the file to the id the same font has now. */
    fun currentId(id: String): String = mutableFonts.value.firstOrNull { id in it.legacyIds }?.id ?: id

    fun cachedTypeface(id: String): Typeface? = when (id) {
        SubtitleFonts.SERIF -> Typeface.SERIF
        SubtitleFonts.MONO -> Typeface.MONOSPACE
        else -> typefaces[id]
    }

    fun typeface(id: String): Typeface? =
        cachedTypeface(id) ?: if (SubtitleFonts.isCustom(id)) load(id) else null

    fun cachedLineHeightEm(id: String): Float? = lineHeights[id]

    fun lineHeightEm(id: String): Float? = lineHeights[id] ?: fontFile(id)
        ?.let { runCatching { subtitleFontLineHeightEm(it.readBytes()) }.getOrNull() }
        ?.also { lineHeights[id] = it }

    fun fontFile(id: String): File? = if (SubtitleFonts.isCustom(id)) file(id).takeIf { it.isFile } else null

    @Synchronized
    fun import(fileName: String, bytes: ByteArray): SubtitleFont {
        require(isSupportedSubtitleFont(fileName, bytes))
        val current = mutableFonts.value
        val id = SubtitleFonts.contentId(bytes)
        current.firstOrNull { it.id == id }?.let { return it }
        val name = fileName.substringBeforeLast('.').trim().take(80).ifBlank { fileName }
        val font = SubtitleFont(id, name)
        write(file(font.id), bytes)
        try {
            requireNotNull(load(font.id))
            writeIndex(current + font)
        } catch (error: Exception) {
            typefaces.remove(font.id)
            file(font.id).delete()
            throw error
        }
        mutableFonts.value = current + font
        return font
    }

    @Synchronized
    fun remove(id: String) {
        val remaining = mutableFonts.value.filterNot { it.id == id }
        writeIndex(remaining)
        typefaces.remove(id)
        file(id).delete()
        mutableFonts.value = remaining
    }

    // Random ids made the synced font choice point to a file missing on every other device.
    private fun migrateLegacyIds(fonts: List<SubtitleFont>): List<SubtitleFont> {
        if (fonts.all { SubtitleFonts.isContentId(it.id) }) return fonts
        val migrated = runCatching {
            fonts.map { font ->
                if (SubtitleFonts.isContentId(font.id)) return@map font
                val bytes = file(font.id).readBytes()
                val id = SubtitleFonts.contentId(bytes)
                write(file(id), bytes)
                file(font.id).delete()
                SubtitleFont(id, font.name, font.legacyIds + font.id)
            }.distinctBy { it.id }
        }.getOrElse { return fonts }
        writeIndex(migrated)
        return migrated
    }

    private fun load(id: String): Typeface? = file(id).takeIf { it.isFile }
        ?.let { runCatching { Typeface.createFromFile(it) }.getOrNull() }
        ?.also { typefaces[id] = it }

    private fun readIndex(): List<SubtitleFont> = runCatching {
        json.decodeFromString<List<SubtitleFont>>(indexFile().readText())
            .filter { SubtitleFonts.isCustom(it.id) && file(it.id).isFile }
    }.getOrDefault(emptyList())

    private fun writeIndex(fonts: List<SubtitleFont>) {
        write(indexFile(), json.encodeToString(fonts).encodeToByteArray())
    }

    private fun write(target: File, bytes: ByteArray) {
        target.parentFile?.mkdirs()
        val temporary = File(target.path + ".tmp")
        temporary.writeBytes(bytes)
        check(temporary.renameTo(target))
    }

    private fun indexFile() = File(dir, "fonts.json")

    private fun file(id: String): File {
        require(SubtitleFonts.isCustom(id))
        return File(dir, id)
    }

    companion object {
        @Volatile
        private var instance: SubtitleFontStore? = null

        fun get(context: Context): SubtitleFontStore = instance ?: synchronized(this) {
            instance ?: SubtitleFontStore(File(context.applicationContext.filesDir, "subtitle-fonts"))
                .also { instance = it }
        }
    }
}

fun isSupportedSubtitleFont(fileName: String, bytes: ByteArray): Boolean {
    if (fileName.substringAfterLast('.', "").lowercase() !in setOf("ttf", "otf")) return false
    if (bytes.size !in 12..SubtitleFonts.MAX_BYTES) return false
    val signature = bytes.take(4).map { it.toInt() and 255 }
    if (signature != listOf(0, 1, 0, 0) && bytes.decodeToString(0, 4) != "OTTO") return false
    fun uint16(offset: Int) = ((bytes[offset].toInt() and 255) shl 8) or (bytes[offset + 1].toInt() and 255)
    fun uint32(offset: Int): Long = (0..3).fold(0L) { value, i -> (value shl 8) or (bytes[offset + i].toLong() and 255) }
    val tables = uint16(4)
    if (tables == 0 || 12L + tables * 16L > bytes.size) return false
    return (0 until tables).all { index ->
        val offset = 12 + index * 16
        val start = uint32(offset + 8)
        val length = uint32(offset + 12)
        start <= bytes.size && length <= bytes.size - start
    }
}

fun subtitleFontLineHeightEm(bytes: ByteArray): Float? {
    if (bytes.size < 12) return null
    fun uint16(offset: Int) = ((bytes[offset].toInt() and 255) shl 8) or (bytes[offset + 1].toInt() and 255)
    fun int16(offset: Int) = uint16(offset).toShort().toInt()
    fun uint32(offset: Int): Long = (0..3).fold(0L) { value, i -> (value shl 8) or (bytes[offset + i].toLong() and 255) }
    fun table(tag: String, minLength: Int): Int? {
        val count = uint16(4)
        if (12L + count * 16L > bytes.size) return null
        return (0 until count).firstNotNullOfOrNull { index ->
            val record = 12 + index * 16
            val start = uint32(record + 8)
            if (bytes.decodeToString(record, record + 4) == tag && start + minLength <= bytes.size) start.toInt() else null
        }
    }
    val head = table("head", 20) ?: return null
    val unitsPerEm = uint16(head + 18).takeIf { it > 0 } ?: return null
    val os2 = table("OS/2", 78)
    val winHeight = os2?.let { int16(it + 74) + int16(it + 76) } ?: 0
    val height = if (winHeight != 0) {
        winHeight
    } else {
        val hhea = table("hhea", 8) ?: return null
        int16(hhea + 4) - int16(hhea + 6)
    }
    return (height.toFloat() / unitsPerEm).takeIf { it > 0f }
}
