package com.nuvio.tv.data.trailer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/** The captions are excerpts of real auto-generated tracks. */
class AutoCaptionSentencesTest {

    private fun cue(start: String, end: String, previous: String, line: String) =
        "00:$start --> 00:$end align:start position:0%\n$previous\n$line\n"

    private fun sentences(vararg cues: String) =
        autoCaptionsToSentences("WEBVTT\nKind: captions\nLanguage: en\n\n" + cues.joinToString("\n"))
            .removePrefix("WEBVTT\n\n").trim().split("\n\n")

    @Test
    fun aSentenceLeavesShortlyAfterItWasSaid() {
        assertEquals(
            listOf(
                "00:02:13.440 --> 00:02:14.240\nRace you to the end?",
                "00:02:14.240 --> 00:02:17.180\nLet's do it.",
                "00:02:29.440 --> 00:02:32.140\n&gt;&gt; I thought"
            ),
            sentences(
                cue(
                    "02:13.440", "02:16.231", " ",
                    "Race<00:02:13.600><c> you</c><00:02:13.680><c> to</c><00:02:13.760><c> the</c>" +
                        "<00:02:13.880><c> end?</c><00:02:14.240><c> Let's</c><00:02:14.440><c> do</c><00:02:14.680><c> it.</c>"
                ),
                cue("02:16.231", "02:16.241", "Race you to the end? Let's do it.", " "),
                cue("02:16.241", "02:29.430", "Race you to the end? Let's do it.", " "),
                cue("02:29.440", "02:30.640", " ", "&gt;&gt; I<00:02:29.640><c> thought</c>")
            )
        )
    }

    @Test
    fun aSentenceGoesOnAcrossLinesAndKeepsItsSoundTag() {
        assertEquals(
            listOf(
                "00:00:11.560 --> 00:00:13.520\nDo you love Henry Focker?",
                "00:00:13.520 --> 00:00:14.480\nVery much. [music]",
                "00:00:14.480 --> 00:00:18.740\nDo you have Henry's family?"
            ),
            sentences(
                cue("00:11.560", "00:13.520", "Yes.", "Do<00:00:11.600><c> you</c><00:00:11.720><c> love</c><00:00:11.920><c> Henry Focker?</c>"),
                cue("00:13.520", "00:14.480", "Do you love Henry Focker?", "Very<00:00:13.720><c> much.</c><00:00:13.755><c> [music]</c>"),
                cue("00:14.480", "00:15.960", "Very much. [music]", "Do<00:00:14.560><c> you</c><00:00:14.640><c> have</c>"),
                cue("00:15.960", "00:17.750", "Do you have", "Henry's<00:00:16.240><c> family?</c>")
            )
        )
    }

    @Test
    fun speechAfterALeadingSoundTagStartsWhenItIsSaid() {
        assertEquals(
            listOf("00:00:01.000 --> 00:00:03.500\n[music]", "00:00:04.000 --> 00:00:06.500\n&gt;&gt; Jack."),
            sentences(cue("00:01.000", "00:05.000", " ", "[music]<00:00:04.000><c> &gt;&gt; Jack.</c>"))
        )
    }

    @Test
    fun anAbbreviationDoesNotEndASentence() {
        assertEquals(
            listOf("00:00:18.800 --> 00:00:21.800\n&gt;&gt; Mr. Castro?"),
            sentences(cue("00:18.800", "00:20.490", " ", "&gt;&gt; Mr.<00:00:19.300><c> Castro?</c>"))
        )
    }

    @Test
    fun withoutPunctuationThePausesCut() {
        val words = (0 until 40).joinToString("") { "<00:01:%02d.%d00><c> word</c>".format(it / 5, it % 5 * 2) }
        val long = sentences(cue("01:00.000", "01:09.000", " ", "start$words"))
        assertEquals(2, long.size)
        assertEquals(
            listOf("so we went home", "and then"),
            sentences(
                cue("00:01.000", "00:04.000", " ", "so<00:00:01.200><c> we</c><00:00:01.400><c> went</c><00:00:01.600><c> home</c>"),
                cue("00:04.000", "00:05.000", "so we went home", "and<00:00:04.200><c> then</c>")
            ).map { it.substringAfter('\n') }
        )
    }

    @Test
    fun otherCaptionsStayAsTheyAre() {
        val manual = "WEBVTT\n\n00:00:01.000 --> 00:00:02.000\nKlara:\nHello?\n"
        assertSame(manual, autoCaptionsToSentences(manual))
    }
}
