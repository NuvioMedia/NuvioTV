package com.nuvio.tv.ui.screens.player

/** Set for the whole player session, including episodes and sources switched in place. */
internal val PlayerRuntimeController.isIncognito: Boolean
    get() = navigationArgs.incognito
