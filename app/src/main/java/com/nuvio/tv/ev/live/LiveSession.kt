package com.nuvio.tv.ev.live

import android.content.Context
import java.util.Locale

/** One playable choice for a channel, best first. */
data class PlayCandidate(val stream: LiveStream, val url: String, val probe: ProbeResult?)

/**
 * In-memory state shared by the channel list and the player (so CH+/CH- can zap without
 * reloading 14k channels), plus favourites and recently watched.
 */
object LiveSession {
    var account: XtreamAccount? = null
    var categories: List<LiveCategory> = emptyList()
    var groups: List<ChannelGroup> = emptyList()
    /** Every channel once, numbered like a TV (index + 1). */
    var allChannels: List<ChannelGroup> = emptyList()
    var sections: List<ChannelSection> = emptyList()
    var numbers: Map<String, Int> = emptyMap()

    fun setDirectory(all: List<ChannelGroup>, secs: List<ChannelSection>) {
        allChannels = all
        sections = secs
        numbers = all.withIndex().associate { (i, g) -> g.key to i + 1 }
    }
    /** The list the player zaps through (the category the user opened the channel from). */
    var zapList: List<ChannelGroup> = emptyList()

    private const val PREFS = "ev_live_prefs"

    fun favorites(context: Context): Set<String> =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getStringSet("fav", emptySet()).orEmpty()

    fun toggleFavorite(context: Context, key: String): Boolean {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val set = p.getStringSet("fav", emptySet()).orEmpty().toMutableSet()
        val nowFav = if (key in set) { set.remove(key); false } else { set.add(key); true }
        p.edit().putStringSet("fav", set).apply()
        return nowFav
    }

    fun clearRecents(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove("recent").apply()
    }

    fun recents(context: Context): List<String> =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("recent", "").orEmpty()
            .split('\n').filter { it.isNotBlank() }

    fun markWatched(context: Context, key: String) {
        val list = (listOf(key) + recents(context).filter { it != key }).take(30)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("recent", list.joinToString("\n")).apply()
    }

    /** User-picked variant for a channel; wins over measurements until cleared. */
    fun pinnedVariant(context: Context, key: String): Long? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong("pin_$key", -1L).takeIf { it > 0 }

    fun setPinnedVariant(context: Context, key: String, streamId: Long?) {
        val e = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        if (streamId == null) e.remove("pin_$key") else e.putLong("pin_$key", streamId)
        e.apply()
    }

    /**
     * Best-first playback order without touching the network: measured streams by their real
     * score, unmeasured ones by what their name suggests, known-broken ones last.
     */
    fun candidates(context: Context, group: ChannelGroup): List<PlayCandidate> {
        val acc = account ?: return emptyList()
        val cache = ProbeCache(context)
        val pinned = pinnedVariant(context, group.key)
        val scored = group.variants.map { v -> v to cache.get(v.streamId) }
        val sorted = scored.sortedWith(
            compareByDescending<Pair<LiveStream, ProbeResult?>> { it.first.streamId == pinned }
                .thenByDescending { (_, r) -> if (r == null) 1 else if (r.ok) 2 else 0 }
                .thenByDescending { (v, r) -> r?.takeIf { it.ok }?.score ?: nameGuessScore(v.name).toLong() }
        )
        // A measured stream only beats an unmeasured one when it is really good (>= 1080p),
        // otherwise an unmeasured "4K" link deserves the first try.
        val measuredBest = sorted.firstOrNull { it.second?.ok == true }
        val unmeasuredBest = sorted.firstOrNull { it.second == null }
        val ordered = if (measuredBest != null && unmeasuredBest != null && pinned == null &&
            measuredBest.second!!.height < 1000 && nameGuessScore(unmeasuredBest.first.name) >= 40
        ) listOf(unmeasuredBest) + (sorted - unmeasuredBest) else sorted
        return ordered.map { (v, r) -> PlayCandidate(v, acc.liveUrl(v.streamId), r) }
    }

    /** Rough guess from the name, only used until a stream has been measured. */
    fun nameGuessScore(name: String): Int {
        val n = name.uppercase(Locale.ROOT)
        var s = 0
        if (Regex("\\b(4K|2160P?|UHD)\\b").containsMatchIn(n)) s += 40
        else if (Regex("\\b(FHD|1080[PI]?|FULL ?HD)\\b").containsMatchIn(n)) s += 30
        else if (Regex("\\b(HD|720P?)\\b").containsMatchIn(n)) s += 20
        else if (Regex("\\b(SD|576P?|480P?|LOW)\\b").containsMatchIn(n)) s += 5
        else s += 15
        if (Regex("\\b(50|60) ?FPS\\b").containsMatchIn(n)) s += 5
        if (Regex("\\bHEVC|H\\.?265\\b").containsMatchIn(n)) s += 2
        if (Regex("YEDEK|BACKUP|TEST|FEED").containsMatchIn(n)) s -= 3
        return s
    }
}
