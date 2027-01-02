package com.nuvio.tv.ui.screens.player

import androidx.media3.common.text.Cue
import androidx.media3.common.text.CueGroup
import androidx.media3.exoplayer.text.TextOutput

internal object SubtitleSdhFilter {
    // Some uploads escape their markup ("&lt;b&gt;"), so the parser hands the tags over as plain text.
    private val formattingTags = Regex("</?(?:b|i|u|s|font)(?:\\s[^<>]*)?>", RegexOption.IGNORE_CASE)
    private val squareBrackets = Regex("\\[[^]]*][ \\t]*")
    // ">>" marks a speaker change and ">>>" a topic change in CEA-608 style
    // captions, which YouTube carries into its own caption tracks.
    private val speakerChevrons = Regex("[<>]{2,}[ \t]*")
    private val parentheses = Regex(
        "(?:\\((?=[A-Za-z0-9 '#.,\\\"\\\\\\-\\r\\n]*\\))(?![0-9]*\\))[^)]*\\)|" +
            "\uFF08(?=[A-Za-z0-9 '#.,\\\"\\\\\\-\\r\\n]*\uFF09)(?![0-9]*\uFF09)[^\uFF09]*\uFF09)[ \\t]*"
    )
    private val speakerLabel = Regex(
        "(?m)^([ \\t]*-[ \\t]*)?([A-Za-z0-9 ()'#.,]+|\\[[^]\\r\\n]*]):(?=\\s|$)[ \\t]*"
    )
    private val labelWords = Regex("[ \\t]+")

    /** Formatting tags always go; the SDH rules only apply when [stripSdh] is on. */
    fun filterCues(cues: List<Cue>, stripSdh: Boolean): List<Cue> = cues.mapNotNull { cue ->
        val text = cue.text?.toString() ?: return@mapNotNull cue
        val filtered = (if (stripSdh) filterPlainText(text) else stripFormattingTags(text)) ?: return@mapNotNull null
        if (filtered == text) cue else cue.buildUpon().setText(filtered).build()
    }

    internal fun stripFormattingTags(text: String): String = formattingTags.replace(text, "")

    internal fun filterPlainText(text: String): String? {
        // Runs before speakerLabel so that ">> NAME:" loses the chevrons first and
        // is then recognised as a speaker label.
        var filtered = speakerChevrons.replace(stripFormattingTags(text), "")
        val unlabelled = filtered
        filtered = speakerLabel.replace(unlabelled) { match ->
            val textFollows = unlabelled.substring(match.range.last + 1).isNotBlank()
            if (isSpeakerLabel(match.groupValues[2], textFollows)) match.groups[1]?.value.orEmpty() else match.value
        }
        filtered = squareBrackets.replace(filtered, "")
        filtered = parentheses.replace(filtered, "")
        return filtered.lines()
            .filter { line -> line.any { !it.isWhitespace() && it != '-' } }
            .joinToString("\n")
            .takeIf(String::isNotBlank)
    }

    /**
     * "JOHN:" and "[John]:" are always labels. A label in normal case only counts when it reads like a name and the
     * cue goes on after it, on the same line or the next ("John: Hello"), so a sentence that ends in a colon
     * ("He said:") stays.
     */
    internal fun isSpeakerLabel(label: String, textFollows: Boolean): Boolean {
        if (label.startsWith("[")) return true
        if (label.none(Char::isLetter)) return false
        if (label.none(Char::isLowerCase)) return true
        if (!textFollows) return false
        val words = label.trim().split(labelWords)
        return words.size <= 3 && words.none { it.first().isLowerCase() }
    }
}

internal class SdhFilteringTextOutput(
    private val delegate: TextOutput,
    private val enabled: () -> Boolean
) : TextOutput {
    override fun onCues(cueGroup: CueGroup) {
        delegate.onCues(
            CueGroup(SubtitleSdhFilter.filterCues(cueGroup.cues, enabled()), cueGroup.presentationTimeUs)
        )
    }

    @Suppress("DEPRECATION")
    @Deprecated("Uses the deprecated Media3 callback for text outputs.")
    override fun onCues(cues: List<Cue>) {
        delegate.onCues(SubtitleSdhFilter.filterCues(cues, enabled()))
    }
}
