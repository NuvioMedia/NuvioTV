package com.nuvio.tv.data.trailer

import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.Consumer
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.text.CuesWithTiming
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.text.SubtitleParser
import java.util.Locale
import kotlin.math.abs

private const val MAX_SENTENCE_CHARS = 120
private const val MIN_PART_CHARS = 20
private const val MAX_WORD_MS = 1_000L
private const val LINGER_MS = 1_500L

private const val TIME = """(\d+:\d\d:\d\d\.\d{3})"""
private val CUE_TIMES = Regex("$TIME --> $TIME")
private val WORD_TIME = Regex("<$TIME>")
private val CLASS_TAG = Regex("</?c[^>]*>")
// "[clears throat]" counts as one word.
private val WORD_BREAK = Regex("""\s+(?![^\[\]]*])""")
private val SENTENCE_END = Regex("""[.!?…]["'”’)\]]*$""")
private val ABBREVIATION = Regex("""(?i)^\W*(?:mr|mrs|ms|dr|prof|sr|jr|st|vs|lt|col|gen|sgt|capt|rev|[a-z]|\w+\.\w+)\.$""")

private class Word(val text: String, val startMs: Long, val endMs: Long) {
    val isSoundTag get() = text.startsWith("[")
    val endsSentence get() = SENTENCE_END.containsMatchIn(text) && !ABBREVIATION.matches(text)
}

/**
 * YouTube's auto-generated captions roll: each line is shown twice and stays up until the next one pushes it away, long
 * after it was said. This rebuilds them from their word times, one sentence at a time. Any other VTT is returned as is.
 */
internal fun autoCaptionsToSentences(vtt: String): String {
    if (!WORD_TIME.containsMatchIn(vtt)) return vtt
    val sentences = splitSentences(readWords(vtt))
    return "WEBVTT\n" + sentences.withIndex().joinToString("") { (index, words) ->
        val nextStartMs = sentences.getOrNull(index + 1)?.first()?.startMs ?: Long.MAX_VALUE
        val endMs = minOf(words.last().endMs + LINGER_MS, nextStartMs)
        "\n${formatTime(words.first().startMs)} --> ${formatTime(endMs)}\n${words.joinToString(" ") { it.text }}\n"
    }
}

/** The bottom line of a cue is the new one. Cues of 10 ms only move the finished line up. */
private fun readWords(vtt: String): List<Word> = vtt.replace("\r\n", "\n").split("\n\n").flatMap { block ->
    val (start, end) = CUE_TIMES.find(block)?.destructured ?: return@flatMap emptyList()
    if (parseTime(end) - parseTime(start) <= 10) return@flatMap emptyList()
    val line = block.trimEnd('\n').substringAfterLast('\n')
    val times = (listOf(start) + WORD_TIME.findAll(line).map { it.groupValues[1] } + end).map(::parseTime)
    line.split(WORD_TIME).flatMapIndexed { index, text ->
        val endMs = times[index + 1].coerceIn(times[index], times[index] + MAX_WORD_MS)
        text.replace(CLASS_TAG, "").split(WORD_BREAK).filter(String::isNotBlank).map { Word(it, times[index], endMs) }
    }
}

private fun splitSentences(words: List<Word>): List<List<Word>> {
    // Without punctuation (a sentence end every 300 characters) there are only the pauses to go by.
    val punctuated = words.count { SENTENCE_END.containsMatchIn(it.text) } * 300 >= words.sumOf { it.text.length + 1 }
    val pauseMs = if (punctuated) 3_000 else 1_000
    val sentences = mutableListOf<MutableList<Word>>()
    for (word in words) {
        val sentence = sentences.lastOrNull()
        // Words with the same start time can't be shown one after the other.
        val isNew = sentence == null || word.startMs > sentence.first().startMs &&
            (word.startMs - sentence.last().startMs >= pauseMs || startsSentence(word, sentence))
        if (isNew) sentences += mutableListOf(word) else sentences.last() += word
    }
    return sentences.flatMap(::cutLong)
}

private fun startsSentence(word: Word, sentence: List<Word>): Boolean {
    val lastSpoken = sentence.lastOrNull { !it.isSoundTag } ?: return !word.isSoundTag
    return word.text.startsWith("&gt;&gt;") ||
        lastSpoken.endsSentence && !word.isSoundTag && !word.text.first().isLowerCase()
}

/** Cuts a sentence that is too long to read at a glance near its middle, after a comma if there is one. */
private fun cutLong(words: List<Word>): List<List<Word>> {
    val lengths = words.runningFold(0) { length, word -> length + word.text.length + 1 }
    val total = lengths.last()
    if (total <= MAX_SENTENCE_CHARS) return listOf(words)
    val cuts = words.indices.filter {
        lengths[it] in MIN_PART_CHARS..total - MIN_PART_CHARS && words[it].startMs > words.first().startMs
    }
    val cut = cuts.filter { words[it - 1].text.last() in ",;:" }.ifEmpty { cuts }
        .minByOrNull { abs(lengths[it] - total / 2) } ?: return listOf(words)
    return cutLong(words.take(cut)) + cutLong(words.drop(cut))
}

private fun parseTime(time: String): Long {
    val (hours, minutes, seconds, millis) = time.split(':', '.').map(String::toLong)
    return ((hours * 60 + minutes) * 60 + seconds) * 1_000 + millis
}

private fun formatTime(ms: Long): String =
    String.format(Locale.ROOT, "%02d:%02d:%02d.%03d", ms / 3_600_000, ms / 60_000 % 60, ms / 1_000 % 60, ms % 1_000)

/** Runs trailer captions through [autoCaptionsToSentences] before Media3 parses them. */
@androidx.annotation.OptIn(UnstableApi::class)
internal class TrailerSubtitleParserFactory(
    private val delegate: SubtitleParser.Factory = DefaultSubtitleParserFactory()
) : SubtitleParser.Factory by delegate {
    override fun create(format: Format): SubtitleParser {
        val parser = delegate.create(format)
        if (format.sampleMimeType != MimeTypes.TEXT_VTT) return parser
        return object : SubtitleParser by parser {
            override fun parse(
                data: ByteArray,
                offset: Int,
                length: Int,
                outputOptions: SubtitleParser.OutputOptions,
                output: Consumer<CuesWithTiming>
            ) {
                val vtt = autoCaptionsToSentences(String(data, offset, length)).toByteArray()
                parser.parse(vtt, 0, vtt.size, outputOptions, output)
            }
        }
    }
}
