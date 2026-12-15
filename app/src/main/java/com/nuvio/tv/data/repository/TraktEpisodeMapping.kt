package com.nuvio.tv.data.repository

import com.nuvio.tv.core.util.normalizeForMatching

internal data class EpisodeMappingEntry(
    val season: Int,
    val episode: Int,
    val title: String? = null,
    val videoId: String? = null,
    val airedAtMs: Long? = null
)

internal fun parseEpisodeAiredAtMs(value: String?): Long? {
    val raw = value?.trim()?.takeIf(String::isNotEmpty) ?: return null
    return runCatching { java.time.Instant.parse(raw).toEpochMilli() }.getOrNull()
        ?: runCatching {
            java.time.LocalDate.parse(raw.take(10)).atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli()
        }.getOrNull()
}

internal fun remapEpisodeByTitleOrIndex(
    requestedSeason: Int,
    requestedEpisode: Int,
    requestedVideoId: String?,
    requestedTitle: String? = null,
    addonEpisodes: List<EpisodeMappingEntry>,
    traktEpisodes: List<EpisodeMappingEntry>,
    preferSameNumberOverIndex: Boolean = false
): EpisodeMappingEntry? {
    return remapEpisodeBetweenLists(
        requestedSeason = requestedSeason,
        requestedEpisode = requestedEpisode,
        requestedVideoId = requestedVideoId,
        requestedTitle = requestedTitle,
        sourceEpisodes = addonEpisodes,
        targetEpisodes = traktEpisodes,
        preferSameNumberOverIndex = preferSameNumberOverIndex
    )
}

internal fun reverseRemapEpisodeByTitleOrIndex(
    requestedSeason: Int,
    requestedEpisode: Int,
    requestedVideoId: String? = null,
    requestedTitle: String? = null,
    addonEpisodes: List<EpisodeMappingEntry>,
    traktEpisodes: List<EpisodeMappingEntry>
): EpisodeMappingEntry? {
    return remapEpisodeBetweenLists(
        requestedSeason = requestedSeason,
        requestedEpisode = requestedEpisode,
        requestedVideoId = requestedVideoId,
        requestedTitle = requestedTitle,
        sourceEpisodes = traktEpisodes,
        targetEpisodes = addonEpisodes
    )
}

internal fun hasSameSeasonStructure(
    addonEpisodes: List<EpisodeMappingEntry>,
    providerEpisodes: List<EpisodeMappingEntry>
): Boolean {
    // Compare per-season episode counts, not just the set of season numbers.
    // Anime often uses the same season numbers in both sources but with completely
    // different episode distributions.
    val addonPerSeason = addonEpisodes.groupBy { it.season }.mapValues { it.value.size }
    val providerPerSeason = providerEpisodes.groupBy { it.season }.mapValues { it.value.size }
    return addonPerSeason == providerPerSeason
}

internal fun hasSameSeasonNumbers(
    addonEpisodes: List<EpisodeMappingEntry>,
    providerEpisodes: List<EpisodeMappingEntry>
): Boolean = addonEpisodes.seasonNumbers() == providerEpisodes.seasonNumbers()

private fun List<EpisodeMappingEntry>.seasonNumbers(): Set<Int> =
    mapNotNullTo(HashSet()) { entry -> entry.season.takeIf { it > 0 } }

private fun remapEpisodeBetweenLists(
    requestedSeason: Int,
    requestedEpisode: Int,
    requestedVideoId: String?,
    requestedTitle: String?,
    sourceEpisodes: List<EpisodeMappingEntry>,
    targetEpisodes: List<EpisodeMappingEntry>,
    preferSameNumberOverIndex: Boolean = false
): EpisodeMappingEntry? {
    if (sourceEpisodes.isEmpty() || targetEpisodes.isEmpty()) return null

    val orderedSourceEpisodes = sourceEpisodes
        .sortedWith(compareBy(EpisodeMappingEntry::season, EpisodeMappingEntry::episode))
    val orderedTargetEpisodes = targetEpisodes
        .sortedWith(compareBy(EpisodeMappingEntry::season, EpisodeMappingEntry::episode))

    val currentSourceEpisode = requestedVideoId
        ?.takeIf { it.isNotBlank() }
        ?.let { videoId ->
            orderedSourceEpisodes.firstOrNull { it.videoId == videoId }
        }
        ?: orderedSourceEpisodes.firstOrNull {
            it.season == requestedSeason && it.episode == requestedEpisode
        }
        ?: return null

    // Cache normalized titles so each unique title is computed once, not once per
    // reverseRemap call. For large shows (One Piece: 1181 episodes × 100+ history
    // entries), this avoids ~236,000 redundant regex operations.
    val normalizedTitle = normalizeEpisodeTitle(requestedTitle ?: currentSourceEpisode.title, normalizedTitleCache)
    if (isUsefulEpisodeTitle(normalizedTitle)) {
        val titleMatches = orderedTargetEpisodes.filter {
            normalizeEpisodeTitle(it.title, normalizedTitleCache) == normalizedTitle
        }
        if (titleMatches.size == 1) {
            return titleMatches.first()
        }
    }

    val sourceIndex = orderedSourceEpisodes.indexOf(currentSourceEpisode)
    val airDates = AirDateMatcher(orderedSourceEpisodes, orderedTargetEpisodes)
    airDates.confirmed(sourceIndex)?.let { return orderedTargetEpisodes[it] }

    // The whole-show index below shifts every later episode when any earlier season's
    // count differs, so an episode the target also has keeps its number.
    if (preferSameNumberOverIndex) {
        orderedTargetEpisodes.firstOrNull {
            it.season == currentSourceEpisode.season && it.episode == currentSourceEpisode.episode
        }?.let { return it }
    }

    airDates.anchored(sourceIndex)?.let { return orderedTargetEpisodes.getOrNull(it) }

    if (sourceIndex !in orderedTargetEpisodes.indices) return null

    return orderedTargetEpisodes[sourceIndex]
}

private const val AIR_DATE_WINDOW_MS = 60L * 60L * 60L * 1000L

private const val AIR_DATE_ANCHOR_DISTANCE = 30

private class AirDateMatcher(
    private val sourceEpisodes: List<EpisodeMappingEntry>,
    private val targetEpisodes: List<EpisodeMappingEntry>
) {
    private val sourceTimes by lazy { AiredIndex(sourceEpisodes) }
    private val targetTimes by lazy { AiredIndex(targetEpisodes) }

    fun confirmed(index: Int): Int? {
        val target = candidate(index) ?: return null
        val consistent = candidate(index - 1) == target - 1 || candidate(index + 1) == target + 1
        return target.takeIf { consistent }
    }

    fun anchored(index: Int): Int? {
        for (distance in 1..AIR_DATE_ANCHOR_DISTANCE) {
            for (anchor in intArrayOf(index - distance, index + distance)) {
                val target = confirmed(anchor) ?: continue
                return target + (index - anchor)
            }
        }
        return null
    }

    private fun candidate(index: Int): Int? {
        val airedAtMs = sourceEpisodes.getOrNull(index)?.airedAtMs ?: return null
        val target = targetTimes.within(airedAtMs).singleOrNull() ?: return null
        val back = sourceTimes.within(targetEpisodes[target].airedAtMs ?: return null).singleOrNull()
        return target.takeIf { back == index }
    }
}

private class AiredIndex(episodes: List<EpisodeMappingEntry>) {
    private val sorted = episodes.indices
        .mapNotNull { index -> episodes[index].airedAtMs?.let { it to index } }
        .sortedBy { it.first }
    private val times = LongArray(sorted.size) { sorted[it].first }

    fun within(airedAtMs: Long): List<Int> {
        var from = lowerBound(airedAtMs - AIR_DATE_WINDOW_MS)
        val result = mutableListOf<Int>()
        while (from < times.size && times[from] <= airedAtMs + AIR_DATE_WINDOW_MS) {
            result += sorted[from].second
            from += 1
        }
        return result
    }

    private fun lowerBound(value: Long): Int {
        var low = 0
        var high = times.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (times[mid] < value) low = mid + 1 else high = mid
        }
        return low
    }
}

private val normalizedTitleCache = java.util.concurrent.ConcurrentHashMap<String, String>()

private fun normalizeEpisodeTitle(title: String?, cache: java.util.concurrent.ConcurrentHashMap<String, String>): String {
    if (title == null) return ""
    return cache.getOrPut(title) {
        title.normalizeForMatching()
    }
}

private fun isUsefulEpisodeTitle(normalizedTitle: String): Boolean {
    if (normalizedTitle.isBlank()) return false
    if (normalizedTitle.matches(Regex("episode \\d+"))) return false
    if (normalizedTitle.matches(Regex("ep \\d+"))) return false
    if (normalizedTitle.matches(Regex("e \\d+"))) return false
    return true
}
