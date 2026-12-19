package com.nuvio.tv.core.player

import android.content.Context
import android.graphics.Typeface
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

@Serializable
data class SubtitleFont(val id: String, val name: String, val legacyIds: List<String> = emptyList())

internal data class SubtitleFontFace(
    val family: String?,
    val weight: Int = 400,
    val italic: Boolean = false
)

internal data class SubtitleFontMember(
    val id: String,
    val file: File,
    val weight: Int,
    val italic: Boolean
)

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
    private val fontFamilies = ConcurrentHashMap<String, FontFamily>()
    private val faces = ConcurrentHashMap<String, SubtitleFontFace>()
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

    fun cachedFontFamily(id: String): FontFamily? = when (id) {
        SubtitleFonts.SERIF -> FontFamily.Serif
        SubtitleFonts.MONO -> FontFamily.Monospace
        else -> fontFamilies[id] ?: fontFamilies[currentId(id)]
    }

    fun fontFamily(id: String): FontFamily? = cachedFontFamily(id) ?: if (SubtitleFonts.isCustom(id)) {
        val targetId = currentId(id)
        cachedFontFamily(targetId) ?: loadFontFamily(targetId)?.also { fontFamilies[targetId] = it }
    } else {
        null
    }

    fun cachedLineHeightEm(id: String): Float? = lineHeights[id]

    fun lineHeightEm(id: String): Float? = lineHeights[id] ?: fontFile(id)
        ?.let { runCatching { subtitleFontLineHeightEm(it.readBytes()) }.getOrNull() }
        ?.also { lineHeights[id] = it }

    fun fontFile(id: String): File? = if (SubtitleFonts.isCustom(id)) file(id).takeIf { it.isFile } else null

    internal fun fontFamilyMembers(id: String): List<SubtitleFontMember> =
        subtitleFontFamilyFaces(currentId(id), mutableFonts.value, ::fontFace).mapNotNull { member ->
            val fontFile = fontFile(member.id) ?: return@mapNotNull null
            SubtitleFontMember(member.id, fontFile, member.face.weight, member.face.italic)
        }

    private fun fontFace(id: String): SubtitleFontFace? {
        faces[id]?.let { return it }
        val face = fontFile(id)?.let(::subtitleFontFaceFromFile) ?: SubtitleFontFace(null)
        faces[id] = face
        return face
    }

    private fun loadFontFamily(id: String): FontFamily? {
        val members = fontFamilyMembers(id)
        if (members.isEmpty()) return null
        return FontFamily(members.map { member ->
            Font(
                member.file,
                FontWeight(member.weight),
                if (member.italic) FontStyle.Italic else FontStyle.Normal
            )
        })
    }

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
            faces[font.id] = readSubtitleFontFace(bytes) ?: SubtitleFontFace(null)
        } catch (error: Exception) {
            typefaces.remove(font.id)
            faces.remove(font.id)
            file(font.id).delete()
            throw error
        }
        fontFamilies.clear()
        mutableFonts.value = current + font
        return font
    }

    @Synchronized
    fun remove(id: String) {
        val remaining = mutableFonts.value.filterNot { it.id == id }
        writeIndex(remaining)
        typefaces.remove(id)
        faces.remove(id)
        lineHeights.remove(id)
        fontFamilies.clear()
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

internal data class SubtitleFontFaceRef(val id: String, val face: SubtitleFontFace)

private val fontFamilyWhitespace = Regex("\\s+")

private fun normalizeFontFamilyKey(family: String): String =
    family.trim().lowercase(Locale.ROOT).replace(fontFamilyWhitespace, " ")

/**
 * Selected face plus uploaded siblings when the regular face is selected, so Compose resolves
 * real italic/bold faces. Selecting a bold/italic/semibold file keeps that face as the base.
 */
internal fun subtitleFontFamilyFaces(
    selectedId: String,
    fonts: List<SubtitleFont>,
    faceOf: (String) -> SubtitleFontFace?
): List<SubtitleFontFaceRef> {
    val selected = fonts.firstOrNull { it.id == selectedId } ?: return emptyList()
    val selectedFace = faceOf(selected.id) ?: SubtitleFontFace(null)
    val familyKey = selectedFace.family
        ?.takeIf { selectedFace.weight == 400 && !selectedFace.italic }
        ?.let(::normalizeFontFamilyKey)
    val candidates = if (familyKey == null) {
        listOf(selected)
    } else {
        listOf(selected) + fonts.filter { font ->
            font.id != selected.id && faceOf(font.id)?.family?.let(::normalizeFontFamilyKey) == familyKey
        }
    }
    val seenFaces = mutableSetOf<Pair<Int, Boolean>>()
    return candidates.mapNotNull { font ->
        val face = if (font.id == selected.id) selectedFace else faceOf(font.id) ?: SubtitleFontFace(null)
        if (!seenFaces.add(face.weight to face.italic)) return@mapNotNull null
        SubtitleFontFaceRef(font.id, face)
    }
}

private data class SfntTable(val offset: Int, val length: Int)

private fun sfntTables(bytes: ByteArray): Map<String, SfntTable>? {
    if (bytes.size < 12) return null
    fun uint16(offset: Int) = ((bytes[offset].toInt() and 255) shl 8) or (bytes[offset + 1].toInt() and 255)
    fun uint32(offset: Int): Long = (0..3).fold(0L) { value, i -> (value shl 8) or (bytes[offset + i].toLong() and 255) }
    val count = uint16(4)
    if (count == 0 || 12L + count * 16L > bytes.size) return null
    val tables = HashMap<String, SfntTable>(count)
    for (index in 0 until count) {
        val record = 12 + index * 16
        val start = uint32(record + 8)
        val length = uint32(record + 12)
        if (start > bytes.size || length > bytes.size - start) continue
        tables[bytes.decodeToString(record, record + 4)] = SfntTable(start.toInt(), length.toInt())
    }
    return tables
}

private fun decodeFontName(bytes: ByteArray, offset: Int, length: Int, platformId: Int): String? {
    val decoded = when (platformId) {
        0, 3 -> if (length % 2 == 0) String(bytes, offset, length, Charsets.UTF_16BE) else return null
        1 -> String(bytes, offset, length, Charsets.ISO_8859_1)
        else -> return null
    }
    return decoded.replace("\u0000", "").trim().takeIf { it.isNotEmpty() }
}

private fun readFontNames(bytes: ByteArray, table: SfntTable): Map<Int, String> {
    if (table.length < 6) return emptyMap()
    fun uint16(offset: Int) = ((bytes[offset].toInt() and 255) shl 8) or (bytes[offset + 1].toInt() and 255)
    val count = uint16(table.offset + 2)
    val stringOffset = uint16(table.offset + 4)
    if (count == 0 || 6 + count * 12 > table.length) return emptyMap()
    val tableEnd = table.offset.toLong() + table.length
    val best = mutableMapOf<Int, Pair<Int, String>>()
    for (index in 0 until count) {
        val record = table.offset + 6 + index * 12
        val platform = uint16(record)
        val language = uint16(record + 4)
        val nameId = uint16(record + 6)
        if (nameId != 1 && nameId != 2 && nameId != 16 && nameId != 17) continue
        val length = uint16(record + 8)
        val offset = uint16(record + 10)
        val start = table.offset.toLong() + stringOffset + offset
        if (length <= 0 || start + length > tableEnd || start + length > bytes.size) continue
        val text = decodeFontName(bytes, start.toInt(), length, platform) ?: continue
        val score = when {
            platform == 3 && language == 0x0409 -> 3
            platform == 3 && (language and 0x3ff) == 0x09 -> 2
            platform == 0 -> 2
            platform == 3 -> 1
            platform == 1 && language == 0 -> 0
            else -> -1
        }
        if (score < 0) continue
        val existing = best[nameId]
        if (existing == null || score > existing.first) best[nameId] = score to text
    }
    return best.mapValues { it.value.second }
}

internal fun readSubtitleFontFace(bytes: ByteArray): SubtitleFontFace? {
    val tables = sfntTables(bytes) ?: return null
    fun uint16(offset: Int) = ((bytes[offset].toInt() and 255) shl 8) or (bytes[offset + 1].toInt() and 255)
    val names = tables["name"]?.let { readFontNames(bytes, it) }.orEmpty()
    val family = names[16] ?: names[1]
    val subfamily = names[17] ?: names[2]
    val os2 = tables["OS/2"]?.takeIf { it.length >= 6 }
    val fsSelection = os2?.takeIf { it.length >= 64 }?.let { uint16(it.offset + 62) }
    val macStyle = tables["head"]?.takeIf { it.length >= 46 }?.let { uint16(it.offset + 44) }
    val weightClass = os2?.let { uint16(it.offset + 4) }?.takeIf { it in 1..1000 }
    val bold = when {
        fsSelection != null -> fsSelection and 0x20 != 0
        macStyle != null -> macStyle and 0x01 != 0
        else -> subfamily?.contains("bold", ignoreCase = true) == true
    }
    val italic = when {
        fsSelection != null -> fsSelection and 0x01 != 0 || fsSelection and 0x200 != 0
        macStyle != null -> macStyle and 0x02 != 0
        else -> subfamily?.let { it.contains("italic", ignoreCase = true) || it.contains("oblique", ignoreCase = true) } == true
    }
    return SubtitleFontFace(
        family = family?.takeIf { it.isNotBlank() },
        weight = (weightClass ?: if (bold) 700 else 400).coerceIn(1, 1000),
        italic = italic
    )
}

/** Reads only the table directory and the name/OS2/head tables instead of the whole font file. */
internal fun subtitleFontFaceFromFile(file: File): SubtitleFontFace? {
    val input = runCatching { RandomAccessFile(file, "r") }.getOrNull() ?: return null
    return try {
        val fileLength = input.length()
        if (fileLength < 12) return null
        val header = ByteArray(12)
        input.readFully(header)
        val tableCount = readUInt16(header, 4)
        if (tableCount == 0 || 12L + tableCount * 16L > fileLength) return null
        val directory = ByteArray(tableCount * 16)
        input.readFully(directory)
        data class SourceTable(val tag: String, val offset: Long, val length: Int)
        val sourceTables = mutableListOf<SourceTable>()
        for (index in 0 until tableCount) {
            val record = index * 16
            val tag = directory.decodeToString(record, record + 4)
            val maxLength = when (tag) {
                "OS/2" -> 64L
                "head" -> 46L
                "name" -> 1024L * 1024L
                else -> null
            } ?: continue
            val offset = readUInt32(directory, record + 8)
            val length = readUInt32(directory, record + 12)
            if (offset > fileLength || length > fileLength - offset) continue
            val wantedLength = minOf(length, maxLength).toInt()
            if (wantedLength <= 0) continue
            sourceTables += SourceTable(tag, offset, wantedLength)
        }
        if (sourceTables.isEmpty()) return SubtitleFontFace(null)
        val directorySize = 12 + sourceTables.size * 16
        val dataSize = sourceTables.sumOf { it.length.toLong() }
        if (directorySize.toLong() + dataSize > Int.MAX_VALUE) return null
        val compact = ByteArray((directorySize + dataSize).toInt())
        header.copyInto(compact, 0, 0, 4)
        writeUInt16(compact, 4, sourceTables.size)
        var dataOffset = directorySize
        sourceTables.forEachIndexed { index, table ->
            val record = 12 + index * 16
            table.tag.encodeToByteArray().copyInto(compact, record)
            writeUInt32(compact, record + 8, dataOffset.toLong())
            writeUInt32(compact, record + 12, table.length.toLong())
            input.seek(table.offset)
            input.readFully(compact, dataOffset, table.length)
            dataOffset += table.length
        }
        readSubtitleFontFace(compact) ?: SubtitleFontFace(null)
    } catch (_: Exception) {
        null
    } finally {
        runCatching { input.close() }
    }
}

private fun readUInt16(bytes: ByteArray, offset: Int): Int =
    ((bytes[offset].toInt() and 255) shl 8) or (bytes[offset + 1].toInt() and 255)

private fun readUInt32(bytes: ByteArray, offset: Int): Long =
    (0..3).fold(0L) { value, i -> (value shl 8) or (bytes[offset + i].toLong() and 255) }

private fun writeUInt16(bytes: ByteArray, offset: Int, value: Int) {
    bytes[offset] = (value shr 8).toByte()
    bytes[offset + 1] = value.toByte()
}

private fun writeUInt32(bytes: ByteArray, offset: Int, value: Long) {
    bytes[offset] = (value shr 24).toByte()
    bytes[offset + 1] = (value shr 16).toByte()
    bytes[offset + 2] = (value shr 8).toByte()
    bytes[offset + 3] = value.toByte()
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
