package com.nuvio.tv.core.player

/** Where trailer subtitles sit in the visible trailer area. */
enum class TrailerSubtitlePlacement {
    BOTTOM,

    /**
     * Top centre, closer to the edge than the player's top subtitles. For screens that keep their own text
     * over the lower part of the trailer, such as the details page.
     */
    TOP
}
