package com.nuvio.tv.ui.navigation

import java.net.URLDecoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DetailEntryEpisodeFocusRouteTest {
    @Test
    fun `Details route carries the exact episode ID and numbers`() {
        val target = DetailEntryEpisodeFocus("addon:episode/5?cut=A&B #2", 2, 5)

        assertEquals(target, parseEntryFocus(Screen.Detail.createRoute("series-id", "series", entryEpisodeFocus = target)))
    }

    @Test
    fun `the Details route can carry numbers without an episode ID`() {
        val target = DetailEntryEpisodeFocus("", 2, 5)

        assertEquals(target, parseEntryFocus(Screen.Detail.createRoute("series-id", "series", entryEpisodeFocus = target)))
    }

    @Test
    fun `ordinary and playback return routes have no entry episode focus`() {
        assertNull(parseEntryFocus(Screen.Detail.createRoute("series-id", "series")))
        assertNull(parseEntryFocus(Screen.Detail.createRoute("series-id", "series", returnFocusSeason = 2, returnFocusEpisode = 5)))
    }

    private fun parseEntryFocus(route: String): DetailEntryEpisodeFocus? {
        val args = route.substringAfter('?').split('&').associate { arg ->
            arg.substringBefore('=') to URLDecoder.decode(arg.substringAfter('='), "UTF-8")
        }
        return DetailEntryEpisodeFocus.fromRouteArgs(args["entryVideoId"], args["entrySeason"], args["entryEpisode"])
    }
}
