package com.nuvio.tv.ui.screens.home

object HeroBackdropState {
    @Volatile
    var currentHeroBackdropUrl: String? = null
        private set

    /** Last backdrop URL that was actually displayed — survives navigation for seamless back transitions. */
    @Volatile
    var lastDisplayedUrl: String? = null

    fun update(url: String?) {
        currentHeroBackdropUrl = url
        if (!url.isNullOrBlank()) {
            lastDisplayedUrl = url
        }
    }

    /**
     * Forgets both URLs when a Home session ends or starts, and when the active profile changes
     * while Home lives. The Modern hero
     * seeds a newly composed Home with [lastDisplayedUrl] and keeps it until the focused item
     * resolves, so a URL left over from another profile would sit under that profile's rows.
     */
    fun reset() {
        currentHeroBackdropUrl = null
        lastDisplayedUrl = null
    }

    fun consumeAndClear(): String? {
        val url = currentHeroBackdropUrl
        currentHeroBackdropUrl = null
        return url
    }
}
