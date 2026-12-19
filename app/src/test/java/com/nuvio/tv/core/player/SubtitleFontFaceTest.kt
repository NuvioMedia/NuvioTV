package com.nuvio.tv.core.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

class SubtitleFontFaceTest {

    @Test
    fun `reads family weight and italic style from font tables`() {
        val face = readSubtitleFontFace(
            fontBytes(
                names = mapOf(1 to "Gandhi Sans", 2 to "Italic"),
                weight = 400,
                fsSelection = 0x01
            )
        )!!
        assertEquals("Gandhi Sans", face.family)
        assertEquals(400, face.weight)
        assertTrue(face.italic)
    }

    @Test
    fun `prefers typographic family and subfamily names`() {
        val face = readSubtitleFontFace(
            fontBytes(
                names = mapOf(
                    1 to "Gandhi Sans SemiBold",
                    2 to "Regular",
                    16 to "Gandhi Sans",
                    17 to "SemiBold"
                ),
                weight = 600,
                fsSelection = 0x40
            )
        )!!
        assertEquals("Gandhi Sans", face.family)
        assertEquals(600, face.weight)
        assertFalse(face.italic)
    }

    @Test
    fun `falls back to head macStyle when OS2 is missing`() {
        val face = readSubtitleFontFace(fontBytes(names = mapOf(1 to "Gandhi Sans"), macStyle = 0x03))!!
        assertEquals("Gandhi Sans", face.family)
        assertEquals(700, face.weight)
        assertTrue(face.italic)
    }

    @Test
    fun `falls back to the subfamily name when style tables are missing`() {
        val face = readSubtitleFontFace(fontBytes(names = mapOf(1 to "Gandhi Sans", 2 to "Bold Italic")))!!
        assertEquals("Gandhi Sans", face.family)
        assertEquals(700, face.weight)
        assertTrue(face.italic)
    }

    @Test
    fun `returns null for invalid font data`() {
        assertNull(readSubtitleFontFace(ByteArray(4)))
        assertNull(readSubtitleFontFace(fontBytes(names = mapOf(1 to "Gandhi Sans")).copyOf(20)))
    }

    @Test
    fun `groups uploaded faces of the same family and keeps one face per style`() {
        val regular = SubtitleFont("custom-11111111-1111-8111-8111-111111111111", "GandhiSans-Regular")
        val italic = SubtitleFont("custom-22222222-2222-8222-8222-222222222222", "GandhiSans-Italic")
        val bold = SubtitleFont("custom-33333333-3333-8333-8333-333333333333", "GandhiSans-Bold")
        val duplicateRegular = SubtitleFont("custom-44444444-4444-8444-8444-444444444444", "GandhiSans-Regular.otf")
        val other = SubtitleFont("custom-55555555-5555-8555-8555-555555555555", "Inter-Regular")
        val fonts = listOf(regular, italic, bold, duplicateRegular, other)
        val faces = mapOf(
            regular.id to SubtitleFontFace("Gandhi Sans", 400, false),
            italic.id to SubtitleFontFace("gandhi sans", 400, true),
            bold.id to SubtitleFontFace("Gandhi Sans", 700, false),
            duplicateRegular.id to SubtitleFontFace("Gandhi Sans", 400, false),
            other.id to SubtitleFontFace("Inter", 400, false)
        )

        val members = subtitleFontFamilyFaces(regular.id, fonts) { faces[it] }

        assertEquals(listOf(regular.id, italic.id, bold.id), members.map { it.id })
        assertEquals(
            listOf(
                SubtitleFontFace("Gandhi Sans", 400, false),
                SubtitleFontFace("gandhi sans", 400, true),
                SubtitleFontFace("Gandhi Sans", 700, false)
            ),
            members.map { it.face }
        )
    }

    @Test
    fun `selecting a non-regular face keeps it as the base instead of mixing in the regular sibling`() {
        val regular = SubtitleFont("custom-11111111-1111-8111-8111-111111111111", "GandhiSans-Regular")
        val italic = SubtitleFont("custom-22222222-2222-8222-8222-222222222222", "GandhiSans-Italic")
        val bold = SubtitleFont("custom-33333333-3333-8333-8333-333333333333", "GandhiSans-Bold")
        val fonts = listOf(regular, italic, bold)
        val faces = mapOf(
            regular.id to SubtitleFontFace("Gandhi Sans", 400, false),
            italic.id to SubtitleFontFace("Gandhi Sans", 400, true),
            bold.id to SubtitleFontFace("Gandhi Sans", 700, false)
        )

        val boldMembers = subtitleFontFamilyFaces(bold.id, fonts) { faces[it] }
        val italicMembers = subtitleFontFamilyFaces(italic.id, fonts) { faces[it] }

        assertEquals(listOf(bold.id), boldMembers.map { it.id })
        assertEquals(listOf(italic.id), italicMembers.map { it.id })
    }

    @Test
    fun `reads metadata from a font file without loading the whole file`() {
        val file = java.io.File.createTempFile("subtitle-font-", ".ttf")
        try {
            val expected = readSubtitleFontFace(
                fontBytes(names = mapOf(1 to "Gandhi Sans", 2 to "Italic"), weight = 400, fsSelection = 0x01)
            )
            val bytes = fontBytes(names = mapOf(1 to "Gandhi Sans", 2 to "Italic"), weight = 400, fsSelection = 0x01)
            file.writeBytes(bytes)
            assertEquals(expected, subtitleFontFaceFromFile(file))
        } finally {
            file.delete()
        }
        val truncated = java.io.File.createTempFile("subtitle-font-", ".ttf")
        try {
            truncated.writeBytes(ByteArray(8))
            assertNull(subtitleFontFaceFromFile(truncated))
        } finally {
            truncated.delete()
        }
    }

    @Test
    fun `keeps an isolated face when the family name is unavailable`() {
        val selected = SubtitleFont("custom-11111111-1111-8111-8111-111111111111", "Unknown")
        val other = SubtitleFont("custom-22222222-2222-8222-8222-222222222222", "Other")
        val faces = mapOf(
            selected.id to SubtitleFontFace(null, 400, false),
            other.id to SubtitleFontFace(null, 700, false)
        )

        val members = subtitleFontFamilyFaces(selected.id, listOf(selected, other)) { faces[it] }

        assertEquals(listOf(selected.id), members.map { it.id })
    }

    private fun fontBytes(
        names: Map<Int, String> = emptyMap(),
        weight: Int? = null,
        fsSelection: Int? = null,
        macStyle: Int? = null
    ): ByteArray {
        val tables = buildList<Pair<String, ByteArray>> {
            if (names.isNotEmpty()) add("name" to nameTable(names))
            if (weight != null || fsSelection != null) add("OS/2" to ByteBuffer.allocate(64).apply {
                if (weight != null) putShort(4, weight.toShort())
                if (fsSelection != null) putShort(62, fsSelection.toShort())
            }.array())
            if (macStyle != null) add("head" to ByteBuffer.allocate(46).apply {
                putShort(44, macStyle.toShort())
            }.array())
        }
        val directorySize = 12 + tables.size * 16
        val buffer = ByteBuffer.allocate(directorySize + tables.sumOf { it.second.size })
        buffer.put("OTTO".encodeToByteArray())
        buffer.putShort(tables.size.toShort())
        buffer.putShort(0)
        buffer.putShort(0)
        buffer.putShort(0)
        var offset = directorySize
        tables.forEach { (tag, data) ->
            buffer.put(tag.encodeToByteArray())
            buffer.putInt(0)
            buffer.putInt(offset)
            buffer.putInt(data.size)
            offset += data.size
        }
        tables.forEach { (_, data) -> buffer.put(data) }
        return buffer.array()
    }

    private fun nameTable(names: Map<Int, String>): ByteArray {
        val entries = names.entries.toList()
        val stringOffset = 6 + entries.size * 12
        val records = ByteBuffer.allocate(stringOffset)
        records.putShort(0, 0)
        records.putShort(2, entries.size.toShort())
        records.putShort(4, stringOffset.toShort())
        val strings = ByteArrayOutputStream()
        entries.forEachIndexed { index, (nameId, value) ->
            val bytes = value.toByteArray(Charsets.UTF_16BE)
            val record = 6 + index * 12
            records.putShort(record, 3)
            records.putShort(record + 2, 1)
            records.putShort(record + 4, 0x0409)
            records.putShort(record + 6, nameId.toShort())
            records.putShort(record + 8, bytes.size.toShort())
            records.putShort(record + 10, strings.size().toShort())
            strings.write(bytes)
        }
        return records.array() + strings.toByteArray()
    }
}
