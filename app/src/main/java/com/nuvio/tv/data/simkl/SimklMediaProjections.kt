package com.nuvio.tv.data.simkl

import com.nuvio.tv.core.tracking.TrackingEpisode
import com.nuvio.tv.core.tracking.TrackingExternalIds
import com.nuvio.tv.core.tracking.TrackingMediaKind
import com.nuvio.tv.core.tracking.TrackingMediaReference
import com.nuvio.tv.core.tracking.TrackingProviderId
import com.nuvio.tv.core.tracking.extractTrackingYear
import com.nuvio.tv.core.tracking.parseTrackingExternalIds
import com.nuvio.tv.core.tracking.trackingMediaKind
import com.nuvio.tv.core.util.daysInMonth
import com.nuvio.tv.core.util.daysSinceEpoch
import com.nuvio.tv.core.util.decimalAt
import com.nuvio.tv.core.util.fractionMillisAt
import com.nuvio.tv.domain.model.WatchProgress
import com.nuvio.tv.domain.model.WatchedItem

data class SimklWatchedProjection(
    val items: List<WatchedItem>,
    val fullyWatchedSeriesKeys: Set<String>
)

fun SimklSyncSnapshot.toSimklWatchedProjection(): SimklWatchedProjection {
    val watchedItems = mutableListOf<WatchedItem>()
    val fullyWatched = linkedSetOf<String>()
    entries.forEach { entry ->
        val media = entry.media ?: return@forEach
        val contentId = media.canonicalContentId() ?: return@forEach
        val contentType = if (entry.isMovieEntry()) "movie" else "series"
        val title = media.title?.takeIf(String::isNotBlank) ?: contentId
        val watchedAt = parseSimklUtcEpochMs(entry.lastWatchedAt)
            ?: parseSimklUtcEpochMs(entry.addedToWatchlistAt)
            ?: 0L

        if (entry.isMovieEntry()) {
            if (entry.lastWatchedAt != null || entry.status == SimklListStatus.COMPLETED) {
                watchedItems += entry.toWatchedItem(contentId, contentType, title, media, watchedAt)
            }
            return@forEach
        }

        var hasEpisodeHistory = false
        entry.seasons.forEach { season ->
            season.episodes.forEach episodeLoop@ { episode ->
                val seasonNumber = episode.tvdb?.season ?: season.number ?: return@episodeLoop
                val episodeNumber = episode.tvdb?.episode ?: episode.number ?: return@episodeLoop
                val episodeWatchedAt = parseSimklUtcEpochMs(episode.watchedAt) ?: return@episodeLoop
                hasEpisodeHistory = true
                watchedItems += entry.toWatchedItem(
                    contentId,
                    contentType,
                    title,
                    media,
                    episodeWatchedAt,
                    seasonNumber,
                    episodeNumber
                )
            }
        }

        if (entry.status == SimklListStatus.COMPLETED) {
            fullyWatched += watchedKey(contentType, contentId)
            if (!hasEpisodeHistory) {
                watchedItems += entry.toWatchedItem(contentId, contentType, title, media, watchedAt)
            }
        }
    }
    return SimklWatchedProjection(
        items = watchedItems.groupBy { item ->
            watchedKey(item.contentType, item.contentId, item.season, item.episode)
        }.mapNotNull { (_, candidates) -> candidates.maxByOrNull(WatchedItem::watchedAt) }
            .sortedByDescending(WatchedItem::watchedAt),
        fullyWatchedSeriesKeys = fullyWatched
    )
}

fun SimklSyncSnapshot.toSimklProgressEntries(): List<WatchProgress> =
    toSimklProgressEntries(entryIndex = null)

internal fun SimklSyncSnapshot.toSimklProgressEntries(
    entryIndex: SimklEntryIndex?
): List<WatchProgress> = playback
    .mapNotNull { session -> session.toWatchProgress(entries, entryIndex) }
    .groupBy(::simklProgressKey)
    .mapNotNull { (_, candidates) -> candidates.maxByOrNull(WatchProgress::lastWatched) }
    .sortedByDescending(WatchProgress::lastWatched)

fun SimklSyncSnapshot.mediaReference(
    contentId: String,
    contentType: String,
    title: String? = null,
    releaseInfo: String? = null,
    season: Int? = null,
    episode: Int? = null,
    episodeTitle: String? = null,
    posterUrl: String? = null
): TrackingMediaReference = mediaReference(
    contentId = contentId,
    contentType = contentType,
    title = title,
    releaseInfo = releaseInfo,
    season = season,
    episode = episode,
    episodeTitle = episodeTitle,
    posterUrl = posterUrl,
    entryIndex = null
)

internal fun SimklSyncSnapshot.mediaReference(
    contentId: String,
    contentType: String,
    title: String? = null,
    releaseInfo: String? = null,
    season: Int? = null,
    episode: Int? = null,
    episodeTitle: String? = null,
    posterUrl: String? = null,
    entryIndex: SimklEntryIndex?
): TrackingMediaReference {
    val entry = if (entryIndex != null) {
        entryIndex.firstMatchingContentId(entries, contentId)
    } else {
        entries.firstOrNull { candidate -> candidate.matchesSimklContentId(contentId) }
    }
    val media = entry?.media
    val parsedIds = parseTrackingExternalIds(contentId)
    val ids = media?.toTrackingExternalIds()?.mergeMissing(parsedIds) ?: parsedIds
    val kind = when (entry?.mediaType) {
        SimklMediaType.MOVIES -> TrackingMediaKind.MOVIE
        SimklMediaType.ANIME -> TrackingMediaKind.ANIME
        SimklMediaType.SHOWS -> TrackingMediaKind.SHOW
        null -> trackingMediaKind(contentType, ids)
    }
    return TrackingMediaReference(
        kind = kind,
        title = media?.title?.takeIf(String::isNotBlank) ?: title?.takeIf(String::isNotBlank),
        year = media?.year ?: extractTrackingYear(releaseInfo),
        ids = ids,
        episode = episode?.let { number -> TrackingEpisode(season, number, episodeTitle) },
        posterUrl = posterUrl?.trim()?.takeIf(String::isNotBlank)
    )
}

fun SimklSyncSnapshot.enrichMediaReference(reference: TrackingMediaReference): TrackingMediaReference =
    enrichMediaReference(reference, entryIndex = null)

internal fun SimklSyncSnapshot.enrichMediaReference(
    reference: TrackingMediaReference,
    entryIndex: SimklEntryIndex?
): TrackingMediaReference {
    val entry = if (entryIndex != null) {
        entryIndex.firstSharingIdentityWith(entries, reference.ids)
    } else {
        entries.firstOrNull { candidate ->
            candidate.media?.toTrackingExternalIds()?.sharesIdentityWith(reference.ids) == true
        }
    } ?: return reference
    val media = entry.media ?: return reference
    val kind = when {
        entry.mediaType == SimklMediaType.MOVIES -> TrackingMediaKind.MOVIE
        entry.mediaType == SimklMediaType.ANIME && entry.animeType == "movie" -> TrackingMediaKind.MOVIE
        entry.mediaType == SimklMediaType.SHOWS -> TrackingMediaKind.SHOW
        entry.mediaType == SimklMediaType.ANIME -> TrackingMediaKind.ANIME
        else -> TrackingMediaKind.SHOW
    }
    return reference.copy(
        kind = kind,
        title = media.title?.takeIf(String::isNotBlank) ?: reference.title,
        year = media.year ?: reference.year,
        ids = media.toTrackingExternalIds().mergeMissing(reference.ids)
    )
}

fun SimklMedia.toTrackingExternalIds(): TrackingExternalIds = TrackingExternalIds(
    simkl = ids.simklIdValue()?.toLongOrNull(),
    imdb = ids.idValue("imdb"),
    tmdb = ids.idValue("tmdb")?.toLongOrNull(),
    tvdb = ids.idValue("tvdb"),
    mal = ids.idValue("mal")?.toLongOrNull(),
    anidb = ids.idValue("anidb")?.toLongOrNull(),
    anilist = ids.idValue("anilist")?.toLongOrNull(),
    kitsu = ids.idValue("kitsu")?.toLongOrNull()
)

fun SimklMedia.canonicalContentId(): String? =
    canonicalContentId(SimklAnimeIdPreferenceHolder.current)

/**
 * Resolves the canonical content ID for this media entry.
 * When the user prefers MAL or Kitsu, anime-specific IDs take priority over IMDB.
 */
fun SimklMedia.canonicalContentId(preference: SimklAnimeIdPreference): String? {
    val hasAnimeIds = !ids.idValue("mal").isNullOrBlank() ||
        !ids.idValue("kitsu").isNullOrBlank() ||
        !ids.idValue("anidb").isNullOrBlank()

    if (hasAnimeIds) {
        when (preference) {
            SimklAnimeIdPreference.MAL -> {
                ids.idValue("mal")?.takeIf(String::isNotBlank)?.let { return "mal:$it" }
                ids.idValue("kitsu")?.takeIf(String::isNotBlank)?.let { return "kitsu:$it" }
                ids.idValue("anidb")?.takeIf(String::isNotBlank)?.let { return "anidb:$it" }
            }
            SimklAnimeIdPreference.KITSU -> {
                ids.idValue("kitsu")?.takeIf(String::isNotBlank)?.let { return "kitsu:$it" }
                ids.idValue("mal")?.takeIf(String::isNotBlank)?.let { return "mal:$it" }
                ids.idValue("anidb")?.takeIf(String::isNotBlank)?.let { return "anidb:$it" }
            }
            SimklAnimeIdPreference.TVDB -> {
                ids.idValue("tvdb")?.takeIf(String::isNotBlank)?.let { return "tvdb:$it" }
            }
            SimklAnimeIdPreference.IMDB -> Unit
        }
    }
    return when {
        !ids.idValue("imdb").isNullOrBlank() -> ids.idValue("imdb")
        !ids.idValue("tmdb").isNullOrBlank() -> "tmdb:${ids.idValue("tmdb")}"
        !ids.idValue("tvdb").isNullOrBlank() -> "tvdb:${ids.idValue("tvdb")}"
        !ids.idValue("kitsu").isNullOrBlank() -> "kitsu:${ids.idValue("kitsu")}"
        !ids.idValue("mal").isNullOrBlank() -> "mal:${ids.idValue("mal")}"
        !ids.idValue("anidb").isNullOrBlank() -> "anidb:${ids.idValue("anidb")}"
        !ids.idValue("anilist").isNullOrBlank() -> "anilist:${ids.idValue("anilist")}"
        !ids.idValue("kitsu").isNullOrBlank() -> "kitsu:${ids.idValue("kitsu")}"
        !ids.simklIdValue().isNullOrBlank() -> "simkl:${ids.simklIdValue()}"
        else -> null
    }
}

fun simklPosterUrl(path: String?): String? = path?.trim()?.trim('/')
    ?.takeIf(String::isNotBlank)
    ?.let { normalized -> "https://wsrv.nl/?url=https://simkl.in/posters/${normalized}_m.webp&q=90" }

fun SimklLibraryEntry.resolvedPosterUrl(): String? =
    simklPosterUrl(media?.poster) ?: localPosterUrl?.trim()?.takeIf(String::isNotBlank)

fun buildSimklSourceUrl(mediaType: SimklMediaType, media: SimklMedia): String? {
    val id = media.ids.simklIdValue()?.toLongOrNull()?.takeIf { it > 0L } ?: return null
    val category = when (mediaType) {
        SimklMediaType.MOVIES -> "movies"
        SimklMediaType.SHOWS -> "tv"
        SimklMediaType.ANIME -> "anime"
    }
    val slug = media.ids.idValue("slug")?.trim()?.trim('/')
        ?.takeIf { value -> value.isNotBlank() && value.all { it.isLetterOrDigit() || it in "-_." } }
    return if (slug == null) "https://simkl.com/$category/$id" else "https://simkl.com/$category/$id/$slug"
}

fun parseSimklUtcEpochMs(value: String?): Long? {
    val text = value?.trim() ?: return null
    val length = text.length
    if (length < SIMKL_UTC_MIN_LENGTH) return null
    if (text[4] != '-' || text[7] != '-' || text[13] != ':' || text[16] != ':') return null
    if (text[10] != 'T' && text[10] != 't') return null
    if (text[length - 1] != 'Z' && text[length - 1] != 'z') return null
    val year = decimalAt(text, 0, 4)
    val month = decimalAt(text, 5, 2)
    val day = decimalAt(text, 8, 2)
    val hour = decimalAt(text, 11, 2)
    val minute = decimalAt(text, 14, 2)
    val second = decimalAt(text, 17, 2)
    if (year < 1970 || month !in 1..12 || day < 1) return null
    if (hour !in 0..23 || minute !in 0..59 || second !in 0..59) return null
    if (day > daysInMonth(year, month)) return null
    var millis = 0
    if (length > SIMKL_UTC_MIN_LENGTH) {
        if (text[SIMKL_UTC_SECONDS_END] != '.') return null
        if (length - 1 - SIMKL_UTC_FRACTION_START !in 1..9) return null
        millis = fractionMillisAt(text, SIMKL_UTC_FRACTION_START, length - 1)
        if (millis < 0) return null
    }
    val days = daysSinceEpoch(year, month, day)
    val seconds = ((days * 24L + hour) * 60L + minute) * 60L + second
    return seconds * 1_000L + millis
}

fun SimklLibraryEntry.matchesSimklContentId(contentId: String): Boolean {
    val media = media ?: return false
    if (media.canonicalContentId().equals(contentId, ignoreCase = true)) return true
    val parsed = parseTrackingExternalIds(contentId)
    val candidateIds = media.toTrackingExternalIds()
    return parsed.sharesIdentityWith(candidateIds)
}

private fun SimklLibraryEntry.toWatchedItem(
    contentId: String,
    contentType: String,
    title: String,
    media: SimklMedia,
    watchedAt: Long,
    season: Int? = null,
    episode: Int? = null
): WatchedItem = WatchedItem(
    contentId = contentId,
    contentType = contentType,
    title = title,
    season = season,
    episode = episode,
    watchedAt = watchedAt,
    poster = resolvedPosterUrl(),
    releaseInfo = media.year?.toString(),
    trackingProviderId = TrackingProviderId.SIMKL.storageId,
    trackingProviderItemId = media.simklTrackingProviderItemId(),
    trackingSourceUrl = buildSimklSourceUrl(mediaType, media)
)

internal fun SimklPlaybackSession.toWatchProgress(
    libraryEntries: List<SimklLibraryEntry> = emptyList(),
    entryIndex: SimklEntryIndex? = null
): WatchProgress? {
    val media = media ?: return null
    val parentId = media.canonicalContentId() ?: return null
    val isAnimeMovie = mediaType == SimklMediaType.ANIME && (
        type == "movie" || run {
            val sessionIds = media.toTrackingExternalIds()
            if (entryIndex != null) {
                entryIndex.firstSharingIdentityWith(libraryEntries, sessionIds) { entry ->
                    entry.mediaType == SimklMediaType.ANIME && entry.animeType == "movie"
                } != null
            } else {
                libraryEntries.any { entry ->
                    entry.mediaType == SimklMediaType.ANIME &&
                        entry.animeType == "movie" &&
                        entry.media?.toTrackingExternalIds()?.sharesIdentityWith(sessionIds) == true
                }
            }
        }
    )
    val isMovie = mediaType == SimklMediaType.MOVIES ||
        (mediaType == SimklMediaType.ANIME && episode == null) ||
        isAnimeMovie
    val season = episode?.tvdbSeason ?: episode?.season
    val episodeNumber = episode?.tvdbNumber ?: episode?.number
    if (!isMovie && episodeNumber == null) return null
    val videoId = if (isMovie) parentId else "$parentId:${season ?: 0}:$episodeNumber"
    val normalizedProgress = progress.coerceIn(0.0, 100.0)
    // A series reports the runtime of the show, not of the episode, so scaling the percentage by it
    // invents a timecode: an episode stopped at 83 % of 47 minutes resumed at 42 minutes, because
    // 83 % of the show's 52 minutes is 43. Leaving the duration out, with the percentage in place,
    // makes the player scale it by the duration it really has, which is what a Trakt row already does.
    // A movie keeps the runtime Simkl lists for the time left in Continue Watching, but no position is
    // made from it: that runtime is not the length of the file being played, so the player places the
    // percentage on the file's own duration as well.
    val durationMs = if (isMovie) {
        media.runtime?.takeIf { it > 0 }?.toLong()?.times(60_000L) ?: 0L
    } else {
        0L
    }
    val updatedAt = parseSimklUtcEpochMs(pausedAt) ?: parseSimklUtcEpochMs(watchedAt) ?: 0L
    return WatchProgress(
        contentId = parentId,
        contentType = if (isMovie) "movie" else "series",
        name = media.title?.takeIf(String::isNotBlank) ?: parentId,
        poster = simklPosterUrl(media.poster),
        backdrop = null,
        logo = null,
        videoId = videoId,
        season = season,
        episode = episodeNumber,
        episodeTitle = episode?.title,
        position = 0L,
        duration = durationMs,
        lastWatched = updatedAt,
        progressPercent = normalizedProgress.toFloat(),
        source = WatchProgress.SOURCE_SIMKL_PLAYBACK,
        simklPlaybackId = id,
        trackingProviderId = TrackingProviderId.SIMKL.storageId,
        trackingProviderItemId = media.simklTrackingProviderItemId(),
        trackingSourceUrl = buildSimklSourceUrl(mediaType, media),
        // The row is not a finished watch but a position the provider keeps open, and it says that in
        // `isProviderPlaybackPosition`. Such a position ends at the credits marker, which a row like this
        // does not carry, so its percentage alone never closes it, or the position would drop out of
        // Continue Watching. A really recorded watch arrives as history and replaces it.
        isProviderPlaybackPosition = true
    )
}

private fun simklProgressKey(progress: WatchProgress): String = progress.simklPlaybackId
    ?.let { "simkl-playback:$it" }
    ?: "${progress.contentId}:${progress.season ?: -1}:${progress.episode ?: -1}"

internal fun SimklMedia.simklTrackingProviderItemId(): String? = ids.simklIdValue()
    ?.toLongOrNull()
    ?.takeIf { it > 0L }
    ?.let { id -> "simkl:$id" }

internal fun TrackingExternalIds.sharesIdentityWith(other: TrackingExternalIds): Boolean =
    (simkl != null && simkl == other.simkl) ||
        (!imdb.isNullOrBlank() && imdb.equals(other.imdb, ignoreCase = true)) ||
        (tmdb != null && tmdb == other.tmdb) ||
        (!tvdb.isNullOrBlank() && tvdb.equals(other.tvdb, ignoreCase = true)) ||
        (mal != null && mal == other.mal) ||
        (anidb != null && anidb == other.anidb) ||
        (anilist != null && anilist == other.anilist) ||
        (kitsu != null && kitsu == other.kitsu)

private fun watchedKey(
    contentType: String,
    contentId: String,
    season: Int? = null,
    episode: Int? = null
): String = "${contentType.lowercase()}:${contentId.lowercase()}:${season ?: -1}:${episode ?: -1}"

/**
 * For anime with per-season MAL/Kitsu/AniDB/AniList video IDs, resolves both the
 * anime-specific IDs and the episode number to match Simkl's anime-native format
 * (Path B: flat episode numbering per MAL/Kitsu entry, no season).
 *
 * Example: video ID "mal:42203:7" means episode 7 of mal:42203. Even if the UI shows
 * this as "Season 2 Episode 20" of the franchise, Simkl needs:
 * - ids with mal=42203 (not the franchise parent mal)
 * - episode number=7 (not 20)
 * - no season (flat/absolute numbering)
 *
 * An episode whose video ID has no anime-tracker prefix (for example an IMDb-based catalogue's
 * `tt...:1:8`) is resolved with the [libraryEntries] the reference was enriched from: an anime
 * listed only in Simkl's anime catalog keeps its anime IDs and flat episode number, while an anime
 * with a separate TV entry keeps the season-based write that targets that TV entry.
 *
 * Returns the reference unchanged if it is not anime, or if its episode already has no season.
 */
fun TrackingMediaReference.resolveAnimeEpisodeForSimkl(
    libraryEntries: List<SimklLibraryEntry> = emptyList()
): TrackingMediaReference {
    if (kind != TrackingMediaKind.ANIME) return this
    if (episode == null) {
        val videoId = catalog?.videoId
        val parsed = videoId?.let { parseSimklAnimeVideoId(it) }
        if (parsed?.episodeNumber == null) {
            return copy(episode = TrackingEpisode(season = null, number = 1))
        }
    }
    val videoId = catalog?.videoId ?: return resolveSeasonalEpisodeForSimkl(libraryEntries)
    val parsed = parseSimklAnimeVideoId(videoId) ?: return resolveSeasonalEpisodeForSimkl(libraryEntries)
    val videoEpisodeNumber = parsed.episodeNumber ?: return resolveSeasonalEpisodeForSimkl(libraryEntries)

    // Override IDs: use ONLY the anime-specific ID from videoId.
    // Clear all other IDs to prevent Simkl from matching a wrong entry
    // (e.g. shared anidb/anilist IDs from the enriched parent entry).
    val videoIds = parseTrackingExternalIds("${parsed.prefix}:${parsed.id}")
    val overriddenIds = TrackingExternalIds(
        imdb = null,
        tmdb = null,
        tvdb = null,
        trakt = null,
        simkl = null,
        mal = videoIds.mal,
        anidb = videoIds.anidb,
        anilist = videoIds.anilist,
        kitsu = videoIds.kitsu
    )

    // Override episode: use absolute number from videoId, drop season
    return copy(
        ids = overriddenIds,
        episode = episode?.copy(season = null, number = videoEpisodeNumber)
            ?: TrackingEpisode(season = null, number = videoEpisodeNumber)
    )
}

/**
 * Resolves a seasoned anime reference whose catalogue video ID has no anime-tracker episode
 * (for example an IMDb-based catalogue's `tt...:1:8`).
 *
 * Simkl lists most anime as their own entries, numbered flat from 1. When the library holds an
 * anime entry and no separate TV entry for the same title, a seasonal `show` write has no TV
 * record to land on, so the write target has to stay the anime entry: keep its anime IDs and use
 * its flat episode number. The row must prove it owns the requested episode through its TVDB
 * season/episode mapping; a title with several Simkl entries in one catalogue season (split cour
 * or per-season rows) only takes this path when that exact mapping selects its row. When a
 * separate TV entry exists, or no row maps the episode (missing sibling row or mapping), the
 * existing season-based write is kept instead of guessing a target; the anime IDs are still
 * stripped so Simkl does not match one of the franchise's per-season anime entries instead.
 */
private fun TrackingMediaReference.resolveSeasonalEpisodeForSimkl(
    libraryEntries: List<SimklLibraryEntry>
): TrackingMediaReference {
    val requestedEpisode = episode ?: return this
    val requestedSeason = requestedEpisode.season ?: return this
    if (requestedSeason <= 0) return this
    val animeEntries = libraryEntries.filter { entry ->
        entry.mediaType == SimklMediaType.ANIME &&
            entry.media?.toTrackingExternalIds()?.sharesIdentityWith(ids) == true
    }
    if (animeEntries.isEmpty()) return stripAnimeIdsIfSeasoned()
    val hasSeparateTvEntry = libraryEntries.any { entry ->
        entry.mediaType == SimklMediaType.SHOWS &&
            entry.media?.toTrackingExternalIds()?.sharesIdentityWith(ids) == true
    }
    if (hasSeparateTvEntry) return stripAnimeIdsIfSeasoned()

    val (targetEntry, nativeEpisodeNumber) = animeEntries.firstNotNullOfOrNull { entry ->
        entry.flatEpisodeNumberFor(requestedSeason, requestedEpisode.number)
            ?.let { number -> entry to number }
    } ?: return stripAnimeIdsIfSeasoned()
    val targetMedia = targetEntry.media
    val targetIds = targetMedia?.toTrackingExternalIds()
    // Anime IDs name the one entry the write lands on; none from another season's row may ride along.
    val resolvedIds = targetIds?.let { entryIds ->
        TrackingExternalIds(
            imdb = ids.imdb ?: entryIds.imdb,
            tmdb = ids.tmdb ?: entryIds.tmdb,
            tvdb = ids.tvdb ?: entryIds.tvdb,
            trakt = ids.trakt ?: entryIds.trakt,
            simkl = entryIds.simkl,
            mal = entryIds.mal,
            anidb = entryIds.anidb,
            anilist = entryIds.anilist,
            kitsu = entryIds.kitsu,
            mdblist = ids.mdblist ?: entryIds.mdblist
        )
    } ?: ids
    return copy(
        title = targetMedia?.title?.takeIf(String::isNotBlank) ?: title,
        year = targetMedia?.year ?: year,
        ids = resolvedIds,
        episode = requestedEpisode.copy(
            season = null,
            number = nativeEpisodeNumber
        )
    )
}

private fun SimklLibraryEntry.flatEpisodeNumberFor(season: Int, episodeNumber: Int): Int? =
    seasons.asSequence()
        .flatMap { seasonRows -> seasonRows.episodes.asSequence() }
        .firstOrNull { episode ->
            val tvdb = episode.tvdb
            tvdb?.season == season && tvdb.episode == episodeNumber
        }
        ?.number

/**
 * If this anime reference uses TVDB-style season coordinates, strip anime-specific IDs
 * (MAL, Kitsu, AniDB, AniList, Simkl) to prevent Simkl from matching a wrong per-season entry.
 * When a season is present the parent IMDB/TMDB is the correct identifier.
 */
private fun TrackingMediaReference.stripAnimeIdsIfSeasoned(): TrackingMediaReference {
    val season = episode?.season ?: return this
    if (season <= 0) return this
    if (ids.mal == null && ids.kitsu == null && ids.anidb == null && ids.anilist == null && ids.simkl == null) return this
    return copy(
        ids = ids.copy(mal = null, kitsu = null, anidb = null, anilist = null, simkl = null)
    )
}

private val SIMKL_ANIME_VIDEO_ID_PREFIXES = setOf("mal", "anidb", "anilist", "kitsu")

private data class SimklAnimeVideoIdParts(
    val prefix: String,
    val id: Long,
    val episodeNumber: Int?
)

private fun parseSimklAnimeVideoId(videoId: String): SimklAnimeVideoIdParts? {
    val trimmed = videoId.trim()
    if (trimmed.isBlank()) return null
    val prefix = trimmed.substringBefore(':').lowercase()
    if (prefix !in SIMKL_ANIME_VIDEO_ID_PREFIXES) return null
    val afterPrefix = trimmed.substringAfter(':', "")
    val idValue = afterPrefix.substringBefore(':').toLongOrNull() ?: return null
    val episodePart = afterPrefix.substringAfter(':', "").substringBefore(':')
    return SimklAnimeVideoIdParts(prefix, idValue, episodePart.toIntOrNull())
}

private const val SIMKL_UTC_MIN_LENGTH = 20
private const val SIMKL_UTC_SECONDS_END = 19
private const val SIMKL_UTC_FRACTION_START = 20
