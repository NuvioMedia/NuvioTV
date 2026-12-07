@file:OptIn(androidx.media3.common.util.UnstableApi::class)

package com.nuvio.tv.ui.screens.player

import android.text.BidiFormatter
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextDirectionHeuristics
import androidx.media3.common.C
import androidx.media3.common.text.Cue
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.text.CuesWithTiming

/**
 * Repairs RTL subtitle files whose edge characters (punctuation, dashes, quotes, numbers, Latin
 * names) were stored in visual order and therefore sit on the wrong side of the line.
 *
 * Every repair function returns its input instance when it changes nothing, so "was it changed" is an
 * identity check.
 */
internal object PlayerSubtitleRtlFix {

    private val bidi = BidiFormatter.getInstance(/* rtlContext = */ false)

    /** What a track needs; derived once per track by [fixTimedCues]. */
    internal data class Flags(
        val swapped: Boolean = false,
        val numbersMoved: Boolean = false,
        val numbersReversed: Boolean = false,
        val dashesIntact: Boolean = false,
        val quotesIntact: Boolean = false
    )

    internal enum class TrackKind { CORRECT, PARTIALLY_SWAPPED, SWAPPED }

    fun fixCueText(
        cue: Cue,
        boundarySwapped: Boolean = false,
        numbersMoved: Boolean = false,
        numbersReversed: Boolean = false,
        dialogueDashesIntact: Boolean = false,
        quoteEdgesIntact: Boolean = false
    ): Cue = fixCue(cue, Flags(boundarySwapped, numbersMoved, numbersReversed, dialogueDashesIntact, quoteEdgesIntact))

    fun fixTimedCues(cues: List<CuesWithTiming>): List<CuesWithTiming> {
        if (cues.isEmpty()) return cues
        val kind = classifyTrack(cues.texts)
        val swapped = kind != TrackKind.CORRECT
        val intact = kind == TrackKind.PARTIALLY_SWAPPED
        val flags = Flags(
            swapped = swapped,
            numbersMoved = swapped && cues.texts.any { t -> t.lines().any(::startsWithHyphenatedNumber) },
            numbersReversed = swapped && looksLikeReversedNumbers(cues.texts),
            dashesIntact = intact,
            quotesIntact = intact && quoteEdgesBalanced(cues.texts)
        )
        val fixed = cues.map { fixEntry(it, flags) }
        return if (fixed.indices.any { fixed[it] !== cues[it] }) fixed else cues
    }

    private val List<CuesWithTiming>.texts: Sequence<CharSequence>
        get() = asSequence().flatMap { it.cues.asSequence() }.mapNotNull { it.text }

    private fun fixCue(cue: Cue, flags: Flags): Cue {
        val fixed = fixText(cue.text ?: return cue, flags) ?: return cue
        return cue.buildUpon().setText(fixed).build()
    }

    private fun fixEntry(entry: CuesWithTiming, flags: Flags): CuesWithTiming {
        val fixed = entry.cues.map { fixCue(it, flags) }
        if (fixed.indices.all { fixed[it] === entry.cues[it] }) return entry
        val duration = when {
            entry.durationUs != C.TIME_UNSET -> entry.durationUs
            entry.endTimeUs != C.TIME_UNSET && entry.startTimeUs != C.TIME_UNSET ->
                (entry.endTimeUs - entry.startTimeUs).coerceAtLeast(1L)
            else -> 5_000_000L
        }
        return CuesWithTiming(fixed, entry.startTimeUs, duration)
    }

    // --- Track detection ---

    /**
     * Detects corrupted tracks by two signs a correct file practically never has: an RTL line
     * starting with sentence punctuation, or a line ending with an LRM and a number. Needs at
     * least 5 such lines and 1% of the RTL lines. From 20% on the whole track is corrupted;
     * below that only a few lines are, and the other lines (such as dialogue dashes) are correct.
     */
    internal fun classifyTrack(texts: Sequence<CharSequence>): TrackKind {
        var rtlLines = 0
        var telltale = 0
        for (line in texts.flatMap { it.lines() }) {
            if (!containsStrongRtl(line)) continue
            rtlLines++
            if (startsWithSentencePunctuation(line) || endsWithLrmNumber(line)) telltale++
        }
        return when {
            telltale < 5 || telltale * 100 < rtlLines -> TrackKind.CORRECT
            telltale * 5 >= rtlLines -> TrackKind.SWAPPED
            else -> TrackKind.PARTIALLY_SWAPPED
        }
    }

    internal fun looksLikeSwappedBoundaries(texts: Sequence<CharSequence>) = classifyTrack(texts) != TrackKind.CORRECT

    /**
     * In a correct track a quotation spanning several lines opens on one line and closes on a
     * later one, so lines with a lone opening quote and lines with a lone closing quote are about
     * equally many. A mirrored track has far more of one kind.
     */
    internal fun quoteEdgesBalanced(texts: Sequence<CharSequence>): Boolean {
        var opening = 0
        var closing = 0
        for (line in texts.flatMap { it.lines() }) {
            if (!containsStrongRtl(line)) continue
            val quotes = line.indices.filter { isQuote(line[it]) && !isInsideWord(line, it) }
            if (quotes.size != 1) continue
            if (looksLikeOpeningQuote(line, quotes[0])) opening++ else if (looksLikeClosingQuote(line, quotes[0])) closing++
        }
        return Math.abs(opening - closing) <= maxOf(2, (opening + closing) / 5)
    }

    /** Detects digit-reversed numbers ("9102" for 2019): reversed years clearly outnumber ordinary ones. */
    internal fun looksLikeReversedNumbers(texts: Sequence<CharSequence>): Boolean {
        var reversed = 0
        var forward = 0
        for (text in texts) for (match in FOUR_DIGITS.findAll(text)) {
            val digits = match.value
            if (isYear(digits)) forward++ else if (isYear(digits.reversed())) reversed++
        }
        return reversed >= 3 && reversed > 2 * forward
    }

    private val FOUR_DIGITS = Regex("(?<!\\d)\\d{4}(?!\\d)")

    private fun isYear(d: String) = d[0] == '1' && (d[1] == '8' || d[1] == '9') || d.startsWith("20")

    private fun startsWithSentencePunctuation(line: CharSequence): Boolean {
        val i = line.skip(0, line.length) { it.isBlankOrBidi() }
        return i < line.length && isSentencePunctuation(line[i]) && !(line[i] == '.' && line.getOrNull(i + 1) == '.')
    }

    private fun endsWithLrmNumber(line: CharSequence): Boolean {
        val end = line.skipBack(line.contentEnd(), 0) { it.isWhitespace() || it == RLM }
        val start = line.skipBack(end, 0) { it.isDigit() || isNumberSeparator(it) }
        return start < end && start > 0 && line[start - 1] == LRM
    }

    private fun startsWithHyphenatedNumber(line: CharSequence): Boolean {
        val end = leadingNumberEnd(line)
        return end != -1 && end + 1 < line.length && isDash(line[end]) && isHebrewOrArabicLetter(line[end + 1])
    }

    /** A line that starts with a dialogue dash followed by text, and does not end with a dash. */
    private fun isDialogueLine(line: CharSequence): Boolean {
        val end = line.contentEnd()
        val dash = line.skip(0, end) { it.isBlankOrBidi() }
        if (dash + 1 >= end || !isDash(line[dash])) return false
        val next = line.skip(dash + 1, end) { it.isBlankOrBidi() }
        if (next >= end) return false
        val last = line.skipBack(end, next + 1) { it.isBlankOrBidi() } - 1
        val c = line[next]
        val startsWithText = c.isLetterOrDigit() || isQuote(c) || isApostrophe(c) || c == '(' || c == '[' ||
            c == ELLIPSIS || (c == '.' && next + 1 < end && line[next + 1] == '.')
        return startsWithText && !isDash(line[last])
    }

    /**
     * A line with a single quote at one edge: the opening or closing quote of a quotation that
     * spans several lines. Lines with punctuation in front of the quote are not matched.
     */
    private fun isMultiLineQuoteEdge(line: CharSequence): Boolean {
        val end = line.contentEnd()
        val first = line.skip(0, end) { it.isBlankOrBidi() }
        val last = line.skipBack(end, first + 1) { it.isBlankOrBidi() } - 1
        if (first >= last) return false
        val quotes = (first..last).filter { isQuote(line[it]) && !isInsideWord(line, it) }
        if (quotes.size != 1) return false
        return when (quotes[0]) {
            first -> (line[first + 1].isLetterOrDigit() || line[first + 1] == '(') && !isDash(line[last])
            last -> !isSentencePunctuation(line[first]) && !isDash(line[first])
            else -> false
        }
    }

    // --- Per-cue processing ---

    private fun fixText(text: CharSequence, flags: Flags): CharSequence? {
        val out = newBuilder(text, 8)
        var changed = false
        text.lines().forEachIndexed { i, original ->
            if (i > 0) out.append('\n')
            if (original.isEmpty()) return@forEachIndexed
            var line = original
            if (flags.swapped) line = repairLine(original, flags)
            if (containsStrongRtl(line)) {
                val wrapped = bidi.unicodeWrap(line, TextDirectionHeuristics.ANYRTL_LTR, true) ?: line
                line = wrapped
            }
            if (line !== original) changed = true
            out.append(line)
        }
        return if (changed) finish(out) else null
    }

    internal fun repairLine(
        line: CharSequence,
        numbersMoved: Boolean,
        numbersReversed: Boolean = false,
        dialogueDashesIntact: Boolean = false,
        quoteEdgesIntact: Boolean = false
    ): CharSequence = repairLine(line, Flags(true, numbersMoved, numbersReversed, dialogueDashesIntact, quoteEdgesIntact))

    /** Applies the repair rules to one line; lines without RTL letters are returned unchanged. */
    private fun repairLine(line: CharSequence, f: Flags): CharSequence {
        if (!containsStrongRtl(line)) return line
        // Bidi marks and a trailing CR are set aside so they don't hide the real line edges.
        val start = line.skip(0, line.length) { isBidiControl(it) }
        val end = line.skipBack(line.length, start) { isBidiControl(it) || it == CR }
        if (start == end) return line

        val core = if (start == 0 && end == line.length) line else line.subSequence(start, end)
        if (f.dashesIntact && isDialogueLine(core)) return line
        if (f.quotesIntact && isMultiLineQuoteEdge(core)) return line
        var fixed = applyRules(core, f.numbersMoved)
        if (f.numbersReversed) fixed = reverseNumbers(fixed)
        fixed = removeSpaceBeforePunctuation(fixed)
        if (fixed === core) return line
        if (core === line) return fixed
        return buildLike(line) { put(line, 0, start); append(fixed); put(line, end, line.length) }
    }

    private fun applyRules(line: CharSequence, nm: Boolean): CharSequence =
        restoreLeadingNumber(line, nm) ?: restoreLeadingQuote(line, nm) ?: restoreTrailingLatinSegment(line, nm)
            ?: reorderMixedRuns(line) ?: restoreDoubleDash(line) ?: (if (nm) restoreLeadingRun(line) else null)
            ?: repairPunctuation(line)

    // --- Rule: digit-reversed numbers ---

    private fun reverseNumbers(text: CharSequence): CharSequence {
        var out: Appendable? = null
        var copied = 0
        var i = 0
        while (i < text.length) {
            if (!text[i].isDigit()) { i++; continue }
            val start = i++
            while (i < text.length && (text[i].isDigit() || (isNumberSeparator(text[i]) && text.getOrNull(i + 1)?.isDigit() == true))) i++
            val end = spacedNumberEnd(text, start, i) ?: i
            i = end
            if (end - start < 2) continue
            val original = text.subSequence(start, end).toString().replace(" ", "")
            val reversed = original.reversed()
            if (reversed == original) continue
            val target = out ?: newBuilder(text).also { out = it }
            target.put(text, copied, start)
            target.append(reversed)
            copied = end
        }
        val target = out ?: return text
        target.put(text, copied, text.length)
        return finish(target)
    }

    /**
     * Reversed numbers with a separator carry a stray space ("213, 12" is "21,312", "31 :22" is
     * "22:13"). Returns the end of such a number starting at [start] whose first group ends at
     * [groupEnd], or null.
     */
    private fun spacedNumberEnd(text: CharSequence, start: Int, groupEnd: Int): Int? {
        val length = groupEnd - start
        if (!(start until groupEnd).all { text[it].isDigit() }) return null
        val (maxAfter, minAfter) = when {
            length == 3 && text.startsWith(", ", groupEnd) -> 3 to 1
            length == 2 && text.startsWith(" :", groupEnd) -> 2 to 2
            else -> return null
        }
        val digitsStart = groupEnd + 2
        val digitsEnd = text.skip(digitsStart, text.length) { it.isDigit() }
        return if (digitsEnd - digitsStart in minAfter..maxAfter) digitsEnd else null
    }

    // --- Rule: space before sentence punctuation ---

    private fun removeSpaceBeforePunctuation(text: CharSequence): CharSequence {
        var out: Appendable? = null
        var copied = 0
        var i = 0
        while (i < text.length) {
            if (!text[i].isWhitespace()) { i++; continue }
            val spaceStart = i
            i = text.skip(i, text.length) { it.isWhitespace() }
            val punctuationEnd = text.skip(i, text.length) { isSentencePunctuation(it) && it != ':' && it != ';' }
            if (punctuationEnd == i || spaceStart == 0) continue
            val before = text[spaceStart - 1]
            if (!(before.isLetterOrDigit() || isQuote(before) || isApostrophe(before) || before == ')' || before == ']' ||
                    (isSentencePunctuation(before) && before != ':' && before != ';'))
            ) continue
            if (punctuationEnd < text.length) {
                val after = text[punctuationEnd]
                if (!(after.isWhitespace() || isQuote(after) || isApostrophe(after) || after == ')' || after == ']' || isDash(after))) continue
            }
            val target = out ?: newBuilder(text).also { out = it }
            target.put(text, copied, spaceStart)
            copied = i
            i = punctuationEnd
        }
        val target = out ?: return text
        target.put(text, copied, text.length)
        return finish(target)
    }

    // --- Rule: leading number stored at the end behind an LRM ---

    /** "<text> LRM<number>" becomes "<number> <text>". */
    private fun restoreLeadingNumber(line: CharSequence, numbersMoved: Boolean): CharSequence? {
        val end = line.contentEnd()
        var numberStart = end
        while (numberStart > 0 && isNumberCharBefore(line, numberStart, end)) numberStart--
        if (numberStart == end || numberStart == 0 || line[numberStart - 1] != LRM) return null
        val bodyEnd = line.skipBack(numberStart - 1, 0) { it.isBlankOrBidi() }
        if (bodyEnd == 0) return null

        val body = applyRules(line.subSequence(0, bodyEnd), numbersMoved)
        return buildLike(line, cr = true) {
            put(line, numberStart, end)
            append(' ')
            append(body)
        }
    }

    private fun isNumberCharBefore(line: CharSequence, index: Int, end: Int): Boolean {
        val c = line[index - 1]
        return c.isDigit() || (isNumberSeparator(c) && index < end && line[index].isDigit() &&
            index >= 2 && line[index - 2].isDigit())
    }

    // --- Rule: opening quote stored at the end ---

    private fun restoreLeadingQuote(line: CharSequence, numbersMoved: Boolean): CharSequence? {
        val quoteIndex = displacedOpeningQuoteIndex(line)
        if (quoteIndex < 0) return null
        val body = applyRules(line.subSequence(0, quoteIndex), numbersMoved)
        return buildLike(line, cr = true) {
            put(line, quoteIndex, quoteIndex + 1)
            append(body)
        }
    }

    /**
     * Index of the final quote when it is really the opening one: the other quotes contain a
     * closing quote without an opener, or there are none. Otherwise -1.
     */
    private fun displacedOpeningQuoteIndex(line: CharSequence): Int {
        val index = line.contentEnd() - 1
        if (index <= 0 || !isQuote(line[index]) || isInsideWord(line, index)) return -1
        val others = quoteBalance(line, index, -1)
        return if (others.count == 0 || (others.unmatchedClosers > 0 && others.unclosedOpeners == 0)) index else -1
    }

    /**
     * True if the first quote after any leading punctuation is really the closing one: the other
     * quotes leave an opener unclosed, or there are none. A lone apostrophe or geresh counts the same way.
     */
    private fun leadingQuoteIsDisplacedClosing(line: CharSequence): Boolean {
        val end = line.contentEnd()
        val index = line.skip(0, end) { isBoundaryPunctuation(it) || it.isBlankOrBidi() }
        if (index >= end || isInsideWord(line, index)) return false
        if (isApostrophe(line[index])) return countApostrophesOutsideWords(line, end) == 1
        if (!isQuote(line[index])) return false
        val others = quoteBalance(line, end, index)
        return others.count == 0 || (others.unclosedOpeners > 0 && others.unmatchedClosers == 0)
    }

    private fun countApostrophesOutsideWords(line: CharSequence, end: Int) =
        (0 until end).count { isApostrophe(line[it]) && !isInsideWord(line, it) }

    private class QuoteBalance(val count: Int, val unmatchedClosers: Int, val unclosedOpeners: Int)

    /** Pairs the quotes in [0, end), ignoring [skip] and in-word marks. */
    private fun quoteBalance(line: CharSequence, end: Int, skip: Int): QuoteBalance {
        var count = 0
        var unmatched = 0
        var openers = 0
        for (i in 0 until end) {
            if (i == skip || !isQuote(line[i]) || isInsideWord(line, i)) continue
            count++
            when {
                looksLikeOpeningQuote(line, i) -> openers++
                looksLikeClosingQuote(line, i) -> if (openers > 0) openers-- else unmatched++
            }
        }
        return QuoteBalance(count, unmatched, openers)
    }

    /** A quote between two letters is an in-word mark (gershayim), not a quote. */
    private fun isInsideWord(line: CharSequence, i: Int) =
        i > 0 && i + 1 < line.length && line[i - 1].isLetter() && line[i + 1].isLetter()

    private fun looksLikeOpeningQuote(line: CharSequence, i: Int) =
        i + 1 < line.length && line[i + 1].isLetterOrDigit() && (i == 0 || !line[i - 1].isLetterOrDigit())

    private fun looksLikeClosingQuote(line: CharSequence, i: Int) = i > 0 && !line[i - 1].isWhitespace()

    // --- Rule: name or site stored at the front ---

    private fun restoreTrailingLatinSegment(line: CharSequence, numbersMoved: Boolean): CharSequence? {
        findDecorationFrame(line)?.let { frame ->
            val repaired = restoreTrailingLatinSegment(line.subSequence(frame.first, frame.last + 1), numbersMoved) ?: return null
            return buildLike(line) { put(line, 0, frame.first); append(repaired); put(line, frame.last + 1, line.length) }
        }
        // Non-RTL text, whitespace, an optional dash, then RTL text. Lines starting with a dash (dialogue)
        // and text without a letter (numbers) never match.
        val restStart = line.skip(0, line.length) { !isStrongRtl(it.code) }
        if (restStart == 0 || restStart >= line.length) return null
        val segmentEnd = line.skipBack(restStart, 0) { it.isWhitespace() || isDash(it) }
        if (segmentEnd == 0 || (segmentEnd until restStart).none { line[it].isWhitespace() }) return null
        if (isDash(line[0]) || (0 until segmentEnd).none { line[it].isLetter() }) return null

        val rest = applyRules(line.subSequence(restStart, line.length), numbersMoved)
        // Sentence punctuation before the segment moves behind it.
        val punctuationEnd = line.skip(0, segmentEnd) { isSentencePunctuation(it) }
        return buildLike(line) {
            append(rest)
            put(line, segmentEnd, restStart)
            put(line, punctuationEnd, segmentEnd)
            put(line, 0, punctuationEnd)
        }
    }

    /** Range of the text inside symbol decoration on both sides ("--==< text >==--"), or null. */
    private fun findDecorationFrame(line: CharSequence): IntRange? {
        fun decoration(c: Char) = c.isWhitespace() || isDash(c) || c in "=<>*~_|#"
        val end = line.contentEnd()
        val start = line.skip(0, end) { decoration(it) }
        val last = line.skipBack(end, start) { decoration(it) } - 1
        if (start >= last + 1) return null
        val hasPrefix = (0 until start).any { !line[it].isWhitespace() }
        val hasSuffix = (last + 1 until end).any { !line[it].isWhitespace() }
        return if (hasPrefix && hasSuffix) start..last else null
    }

    // --- Rule: RTL and Latin runs stored in visual order ---

    private class Run(val start: Int, val end: Int, val isRtl: Boolean)

    /**
     * Reverses the order of the runs in "RTL Latin RTL" text stored in visual order. Each RTL run
     * also gets its leading punctuation moved to its end. Edge dashes stay in place; the rule
     * applies only when both edges have a dash or neither has one.
     */
    private fun reorderMixedRuns(line: CharSequence): CharSequence? {
        val end = line.contentEnd()
        val coreStart = line.skip(0, end) { it.isWhitespace() || isDash(it) }
        val coreEnd = line.skipBack(end, coreStart) { it.isWhitespace() || isDash(it) }
        if (coreStart == coreEnd) return null
        if ((0 until coreStart).any { isDash(line[it]) } != (coreEnd until end).any { isDash(line[it]) }) return null

        val runs = splitIntoRuns(line, coreStart, coreEnd)
        if (runs.size < 3 || !runs.first().isRtl || !runs.last().isRtl) return null
        return buildLike(line) {
            put(line, 0, coreStart)
            for (i in runs.indices.reversed()) {
                val part = line.subSequence(runs[i].start, runs[i].end)
                append(if (runs[i].isRtl) moveLeadingPunctuationToEnd(part) else part)
                if (i > 0) put(line, runs[i - 1].end, runs[i].start)
            }
            put(line, coreEnd, line.length)
        }
    }

    /** Groups words into alternating RTL and Latin runs; words without letters join the previous run. */
    private fun splitIntoRuns(line: CharSequence, start: Int, end: Int): List<Run> {
        val runs = ArrayList<Run>()
        var i = start
        while (i < end) {
            if (line[i].isWhitespace()) { i++; continue }
            val wordStart = i
            i = line.skip(i, end) { !it.isWhitespace() }
            val word = line.subSequence(wordStart, i)
            val isRtl = containsStrongRtl(word)
            val isLatin = !isRtl && word.any { it.isLetter() }
            val last = runs.lastOrNull()
            when {
                last != null && (!isRtl && !isLatin || last.isRtl == isRtl) -> runs[runs.size - 1] = Run(last.start, i, last.isRtl)
                else -> runs.add(Run(wordStart, i, isRtl))
            }
        }
        return runs
    }

    // --- Rule: punctuation and dashes at the wrong edge ---

    private fun repairPunctuation(line: CharSequence): CharSequence {
        var source = line
        if (hasDashAtBothEnds(line)) {
            // A symmetric "- text -" stays unless punctuation follows the opening dash.
            source = swapDashWithFollowingPunctuation(line)
            if (source === line) return line
        }
        return moveTrailingDashToFront(source) ?: moveLeadingPunctuationToEnd(source)
    }

    /** Reorders "- ...text -" to "... -text -" (also with a lone apostrophe); otherwise returns [line]. */
    private fun swapDashWithFollowingPunctuation(line: CharSequence): CharSequence {
        val end = line.contentEnd()
        val dash = line.skip(0, end) { it.isBlankOrBidi() }
        if (dash >= end || !isDash(line[dash])) return line
        val punctuationStart = line.skip(dash + 1, end) { it.isWhitespace() }
        val loneApostrophe = countApostrophesOutsideWords(line, end) == 1
        val punctuationEnd = line.skip(punctuationStart, end) { isSentencePunctuation(it) || (loneApostrophe && isApostrophe(it)) }
        if (punctuationEnd == punctuationStart) return line
        return buildLike(line) {
            put(line, 0, dash)
            put(line, punctuationStart, punctuationEnd)
            put(line, dash + 1, punctuationStart)
            put(line, dash, dash + 1)
            put(line, punctuationEnd, line.length)
        }
    }

    /** Moves a trailing dash to the front and the leading punctuation to the end (".text-" -> "-text."). */
    private fun moveTrailingDashToFront(line: CharSequence): CharSequence? {
        val end = line.contentEnd()
        if (end <= 1 || !isDash(line[end - 1]) || isDash(line[0])) return null
        val dash = end - 1
        val bodyEnd = line.skipBack(dash, 0) { it.isWhitespace() }
        return buildLike(line, cr = true) {
            put(line, dash, dash + 1)
            put(line, bodyEnd, dash)
            append(moveLeadingPunctuationToEnd(line.subSequence(0, bodyEnd)))
        }
    }

    /**
     * True if an opening bracket in the leading run is really the closing one, stored mirrored at
     * the front: the rest of the line leaves a bracket unclosed, or has no brackets.
     */
    private fun leadingBracketIsDisplacedClosing(line: CharSequence, end: Int): Boolean {
        val runEnd = line.skip(0, end) { isBoundaryPunctuation(it) || it.isBlankOrBidi() }
        if ((0 until runEnd).none { line[it] == '(' }) return false
        var openers = 0
        var unmatched = 0
        for (i in 0 until end) when {
            line[i] == '(' && i >= runEnd -> openers++
            line[i] == ')' -> if (openers > 0) openers-- else unmatched++
        }
        val restHasBrackets = (runEnd until end).any { line[it] == '(' || line[it] == ')' }
        return unmatched == 0 && (openers > 0 || !restHasBrackets)
    }

    /** Reorders '"?text"' to '"text?"': a "?" or "!" after the opening quote belongs inside the pair. */
    private fun swapQuotePair(line: CharSequence, end: Int): CharSequence? {
        if (end < 4 || !isQuote(line[0]) || !isQuote(line[end - 1])) return null
        val marksEnd = line.skip(1, end - 1) { it == '?' || it == '!' }
        if (marksEnd == 1 || marksEnd >= end - 1) return null
        if (isInsideWord(line, end - 1) || quoteBalance(line, end - 1, 0).count != 0) return null
        return buildLike(line) {
            put(line, 0, 1)
            put(line, marksEnd, end - 1)
            put(line, 1, marksEnd)
            put(line, end - 1, line.length)
        }
    }

    /**
     * Moves leading punctuation to the end (".text" -> "text."). Whitespace and bidi marks in
     * the run are dropped, spaces next to the moved text stay with it. A lone quote counts as
     * punctuation, paired quotes stay. Returns [line] if the run has no punctuation.
     */
    private fun moveLeadingPunctuationToEnd(line: CharSequence): CharSequence {
        val end = line.contentEnd()
        if (end == 0) return line
        swapQuotePair(line, end)?.let { return it }

        val quotesMovable = leadingQuoteIsDisplacedClosing(line)
        val bracketMovable = leadingBracketIsDisplacedClosing(line, end)
        fun movableQuote(c: Char) = quotesMovable && (isQuote(c) || isApostrophe(c))
        fun movable(c: Char) = if (c == '(') bracketMovable else isBoundaryPunctuation(c) || movableQuote(c)

        var runEnd = 0
        var hasPunctuation = false
        while (runEnd < end) {
            val c = line[runEnd]
            if (movable(c)) hasPunctuation = true else if (!c.isBlankOrBidi()) break
            runEnd++
        }
        if (!hasPunctuation || runEnd >= end) return line

        val spaceStart = line.skipBack(runEnd, 0) { it.isWhitespace() }
        return buildLike(line, cr = true) {
            put(line, runEnd, end)
            // Quotes, geresh and closing brackets attach to the word first, then the other punctuation.
            for (i in 0 until runEnd) {
                if (movableQuote(line[i])) put(line, i, i + 1) else if (line[i] == '(' && bracketMovable) append(')')
            }
            put(line, spaceStart, runEnd)
            for (i in 0 until runEnd) if (line[i] != '(' && movable(line[i]) && !movableQuote(line[i])) put(line, i, i + 1)
        }
    }

    // --- Rule: displaced closing dash ---

    /** "- - text" -> "- text -": the closing dash was stored at the front, next to the opening one. */
    private fun restoreDoubleDash(line: CharSequence): CharSequence? {
        val end = line.contentEnd()
        if (end < 3 || !isDash(line[0])) return null
        val second = line.skip(1, end) { it.isBlankOrBidi() }
        if (second >= end || !isDash(line[second]) || hasDashAtBothEnds(line)) return null
        return buildLike(line, cr = true) {
            put(line, second, end)
            append(' ')
            put(line, 0, 1)
        }
    }

    // --- Rule: leading run of punctuation and numbers ---

    /**
     * Moves a leading number (with its punctuation) to the end of the text. A line that already
     * ends with a number keeps its leading one. Edge dashes of a "- text -" line stay in place.
     */
    private fun restoreLeadingRun(line: CharSequence): CharSequence? {
        val end = line.contentEnd()
        fun edge(c: Char) = c.isWhitespace() || isDash(c) || isBidiControl(c)
        val coreStart = line.skip(0, end) { edge(it) }
        val coreEnd = line.skipBack(end, coreStart) { edge(it) }
        if (coreStart == coreEnd || line[coreEnd - 1].isDigit()) return null

        val framed = hasDashAtBothEnds(line)
        val core = if (framed) line.subSequence(coreStart, coreEnd) else line
        if (leadingNumberEnd(core) == -1 || isPhoneLikeNumber(core)) return null
        val moved = moveLeadingRunToEnd(core)
        if (moved === core) return line
        return if (framed) buildLike(line) { put(line, 0, coreStart); append(moved); put(line, coreEnd, line.length) } else moved
    }

    /** Moves the leading run of punctuation and numbers to the end; each number stays intact ("?12-text" -> "text-12?"). */
    private fun moveLeadingRunToEnd(line: CharSequence): CharSequence {
        val end = line.contentEnd()
        val runEnd = line.skip(0, end) { isBoundaryPunctuation(it) || it.isDigit() || it.isBlankOrBidi() || it in "\u066B\u066C" }
        if (runEnd == 0 || runEnd >= end) return line

        // Chunks: single characters, or a whole number ("1,000") as one chunk; bidi marks are dropped.
        val chunks = ArrayList<IntRange>()
        var i = 0
        while (i < runEnd) {
            val c = line[i]
            when {
                isBidiControl(c) -> i++
                c.isDigit() -> {
                    val start = i++
                    while (i < runEnd && (line[i].isDigit() || (isNumberSeparator(line[i]) && i + 1 < runEnd && line[i + 1].isDigit()))) i++
                    chunks.add(start until i)
                }
                else -> chunks.add(i until ++i)
            }
        }
        if (chunks.isEmpty()) return line

        return buildLike(line, cr = true) {
            put(line, runEnd, end)
            for (chunk in chunks.asReversed()) {
                val c = line[chunk.first]
                when {
                    chunk.last > chunk.first -> put(line, chunk.first, chunk.last + 1)
                    c == '(' -> append(')')
                    c == ')' -> append('(')
                    else -> put(line, chunk.first, chunk.first + 1)
                }
            }
        }
    }

    // --- Line inspection ---

    /** End index of the number after any leading non-alphanumerics, or -1. */
    private fun leadingNumberEnd(line: CharSequence): Int {
        val start = line.skip(0, line.length) { !it.isLetterOrDigit() }
        var i = start
        while (i < line.length && (line[i].isDigit() || (isNumberSeparator(line[i]) && i > start && line.getOrNull(i + 1)?.isDigit() == true))) i++
        return if (i > start) i else -1
    }

    /** A phone-style number: a dash inside and another hyphen right after it ("1-800-word"). */
    private fun isPhoneLikeNumber(line: CharSequence): Boolean {
        val start = line.skip(0, line.length) { !it.isLetterOrDigit() }
        val end = leadingNumberEnd(line)
        return (start until end).any { isDash(line[it]) } && end < line.length && isDash(line[end])
    }

    private fun isHebrewOrArabicLetter(c: Char) = c.code in 0x0590..0x06FF || c.code in 0x0750..0x077F ||
        c.code in 0x08A0..0x08FF || c.code in 0xFB1D..0xFDFF || c.code in 0xFE70..0xFEFF

    private fun hasDashAtBothEnds(line: CharSequence): Boolean {
        val start = line.skip(0, line.length) { it.isBlankOrBidi() }
        val end = line.skipBack(line.length, start) { it.isBlankOrBidi() } - 1
        return start < end && isDash(line[start]) && isDash(line[end])
    }

    private fun containsStrongRtl(text: CharSequence): Boolean {
        var i = 0
        while (i < text.length) {
            val cp = Character.codePointAt(text, i)
            if (isStrongRtl(cp)) return true
            i += Character.charCount(cp)
        }
        return false
    }

    private fun isStrongRtl(cp: Int): Boolean = cp >= 0x0590 && (cp in 0x0590..0x08FF || cp in 0xFB1D..0xFEFF ||
        Character.getDirectionality(cp).let {
            it == Character.DIRECTIONALITY_RIGHT_TO_LEFT || it == Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC ||
                it == Character.DIRECTIONALITY_ARABIC_NUMBER
        })

    // --- Character classes ---

    private const val CR = '\r'
    private const val LRM = '\u200E'
    private const val RLM = '\u200F'
    private const val ELLIPSIS = '\u2026'
    private const val DASHES = "-\u05BE\u2010\u2011"
    /** Sentence punctuation: . , ? ! : ; … and the Hebrew/Arabic/Urdu equivalents. */
    private const val SENTENCE = ".,?!:;\u2026\u05C3\u060C\u061B\u061F\u06D4"

    private fun isSentencePunctuation(c: Char) = c in SENTENCE
    private fun isBoundaryPunctuation(c: Char) = c in SENTENCE || c == '-' || c == '(' || c == ')'
    private fun isDash(c: Char) = c in DASHES
    private fun isQuote(c: Char) = c in "\"\u05F4\u201C\u201D"
    /** Apostrophe and geresh. */
    private fun isApostrophe(c: Char) = c in "'\u05F3\u2019"
    /** Characters allowed inside a number ("1,000", "12:30", "1990-2000"). */
    private fun isNumberSeparator(c: Char) = c in ",.:/\u066B\u066C" || isDash(c)
    private fun isBidiControl(c: Char) =
        c in "\u200E\u200F\u061C\uFEFF" || c in '\u202A'..'\u202E' || c in '\u2066'..'\u2069'
    private fun Char.isBlankOrBidi() = isWhitespace() || isBidiControl(this)

    // --- Text utilities ---

    /** First index in [from, to) whose char fails [keep]. */
    private inline fun CharSequence.skip(from: Int, to: Int, keep: (Char) -> Boolean): Int {
        var i = from
        while (i < to && keep(this[i])) i++
        return i
    }

    /** Lowest index in [floor, from] such that every char before [from] and from it satisfies [keep]. */
    private inline fun CharSequence.skipBack(from: Int, floor: Int, keep: (Char) -> Boolean): Int {
        var i = from
        while (i > floor && keep(this[i - 1])) i--
        return i
    }

    private fun CharSequence.startsWith(prefix: String, offset: Int) =
        offset + prefix.length <= length && prefix.indices.all { this[offset + it] == prefix[it] }

    private fun CharSequence.hasCr() = lastOrNull() == CR

    /** End index of the line content, excluding a trailing CR. */
    private fun CharSequence.contentEnd() = if (hasCr()) length - 1 else length

    /** Splits at '\n' with [CharSequence.subSequence], so styling spans survive. */
    private fun CharSequence.lines(): List<CharSequence> {
        val parts = ArrayList<CharSequence>()
        var start = 0
        for (i in indices) if (this[i] == '\n') { parts.add(subSequence(start, i)); start = i + 1 }
        parts.add(subSequence(start, length))
        return parts
    }

    /** Span-preserving builder for Spanned input, StringBuilder otherwise. */
    private fun newBuilder(source: CharSequence, extra: Int = 0): Appendable =
        if (source is Spanned) SpannableStringBuilder() else StringBuilder(source.length + extra)

    private fun finish(builder: Appendable): CharSequence = if (builder is SpannableStringBuilder) builder else builder.toString()

    /** Builds a result shaped like [source]; [cr] re-appends its trailing CR. */
    private inline fun buildLike(source: CharSequence, cr: Boolean = false, block: Appendable.() -> Unit): CharSequence {
        val out = newBuilder(source)
        out.block()
        if (cr && source.hasCr()) out.append(CR)
        return finish(out)
    }

    private fun Appendable.put(source: CharSequence, start: Int, end: Int) { append(source.subSequence(start, end)) }
}