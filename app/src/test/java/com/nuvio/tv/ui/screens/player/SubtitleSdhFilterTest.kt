package com.nuvio.tv.ui.screens.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitleSdhFilterTest {

    private fun filter(text: String) = SubtitleSdhFilter.filterPlainText(text)

    @Test
    fun linesThatEndInAColonStay() {
        assertEquals("He said:", filter("He said:"))
        assertEquals("Here's what I think:", filter("Here's what I think:"))
        assertEquals("And the winner is:", filter("And the winner is:"))
        assertEquals("You know what he told me:\nnever again.", filter("You know what he told me:\nnever again."))
        assertEquals("John:", filter("John:"))
    }

    @Test
    fun aSentenceWithAColonInsideStaysWhole() {
        assertEquals("Remember this: run.", filter("Remember this: run."))
        assertEquals("He said: \"Get out.\"", filter("He said: \"Get out.\""))
        assertEquals("I'll tell you what: no.", filter("I'll tell you what: no."))
    }

    @Test
    fun capitalLabelsGo() {
        assertNull(filter("JOHN:"))
        assertEquals("Hello.", filter("JOHN: Hello."))
        assertEquals("Once upon a time", filter("NARRATOR: Once upon a time"))
        assertEquals("Get down!", filter("MAN #2: Get down!"))
        assertEquals("Come in.", filter("DR. HOUSE (V.O.): Come in."))
        assertEquals("Ready?", filter("JOHN:\nReady?"))
    }

    @Test
    fun aNameLabelGoesWhenSpeechFollows() {
        assertEquals("Hello", filter("John: Hello"))
        assertEquals("Yes, sir.", filter("Mr. Smith: Yes, sir."))
        assertEquals("Over here.", filter("Officer Brown: Over here."))
    }

    @Test
    fun aNameLabelAboveItsLineGoes() {
        assertEquals("Hello?", filter("Klara:\nHello?"))
        assertEquals("Good morning Artificial Friends!", filter("Store Manager:\nGood morning Artificial Friends!"))
        assertEquals("20% off.", filter("Store Manager:\n20% off."))
        assertEquals("GET YOUR HAND IN THE BOX!", filter("CHRISSIE:\nGET YOUR HAND IN THE BOX!"))
        assertEquals("He said:\nrun.", filter("He said:\nrun."))
    }

    @Test
    fun literalFormattingTagsGo() {
        assertEquals("He loves the limelight.", filter("<b>He loves the limelight.</b>"))
        assertEquals("Mr. Castro. \nHave you found a hotel?", filter("<b>Mr. Castro. \nHave you found a hotel?</b>"))
        assertEquals("Run!", filter("<font color=\"#ffffff\"><i>JOHN:</i></font> Run!"))
        assertEquals("One two", filter("<b>One</b><i> two</i>"))
        assertNull(filter("<i>[MUSIC]</i>"))
        assertEquals("1 < 2 and 3 > 2", filter("1 < 2 and 3 > 2"))
    }

    @Test
    fun onlyTheTagsGoWhenSdhStaysOn() {
        assertEquals("JOHN: [sighs] Hello.", SubtitleSdhFilter.stripFormattingTags("<b>JOHN: [sighs] Hello.</b>"))
    }

    @Test
    fun dialogueDashesKeepTheirDash() {
        assertEquals("- Where are you?\n- Outside.", filter("- JOHN: Where are you?\n- Mary: Outside."))
    }

    @Test
    fun bracketsAndChevronsStillGo() {
        assertNull(filter("[MUSIC]"))
        assertNull(filter("(door creaks)"))
        assertEquals("Hello.", filter("[John]: Hello."))
        assertEquals("Over here.", filter(">> ANNA: Over here."))
        assertEquals("Run!", filter("[EXPLOSION] Run!"))
    }

    @Test
    fun theLabelRule() {
        assertTrue(SubtitleSdhFilter.isSpeakerLabel("JOHN", textFollows = false))
        assertTrue(SubtitleSdhFilter.isSpeakerLabel("[john]", textFollows = false))
        assertTrue(SubtitleSdhFilter.isSpeakerLabel("John", textFollows = true))
        assertFalse(SubtitleSdhFilter.isSpeakerLabel("John", textFollows = false))
        assertFalse(SubtitleSdhFilter.isSpeakerLabel("He said", textFollows = true))
        assertFalse(SubtitleSdhFilter.isSpeakerLabel("The One Who Knocks Twice", textFollows = true))
        assertFalse(SubtitleSdhFilter.isSpeakerLabel("10", textFollows = true))
    }
}
