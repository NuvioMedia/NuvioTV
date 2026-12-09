package com.nuvio.tv.data.trakt

import java.time.Instant

internal fun ms(iso: String): Long = Instant.parse(iso).toEpochMilli()

internal fun traktShow(
    imdb: String?,
    tmdb: Int?,
    trakt: Int,
    title: String,
    slug: String? = title.lowercase().replace(' ', '-'),
    resetAt: String? = null,
    episodes: List<TraktSyncEpisode>
) = TraktSyncShow(
    media = TraktSyncMedia(TraktSyncIds(trakt = trakt, slug = slug, imdb = imdb, tmdb = tmdb), title),
    plays = episodes.sumOf { it.plays },
    lastWatchedAtMs = episodes.maxOfOrNull { it.lastWatchedAtMs ?: 0L },
    resetAtMs = resetAt?.let(::ms),
    episodes = episodes
)

internal fun watchedEpisode(season: Int, number: Int, watchedAt: String, plays: Int = 1) =
    TraktSyncEpisode(season = season, number = number, plays = plays, lastWatchedAtMs = ms(watchedAt))

internal fun traktMovie(imdb: String, tmdb: Int, trakt: Int, title: String, watchedAt: String, plays: Int = 1) =
    TraktSyncMovie(
        media = TraktSyncMedia(TraktSyncIds(trakt = trakt, imdb = imdb, tmdb = tmdb), title),
        plays = plays,
        lastWatchedAtMs = ms(watchedAt)
    )

internal fun episodePlayback(
    id: Long,
    show: TraktSyncShow,
    season: Int,
    number: Int,
    progress: Float,
    pausedAt: String
) = TraktSyncPlayback(
    id = id,
    progress = progress,
    pausedAtMs = ms(pausedAt),
    show = show.media,
    episode = TraktSyncPlaybackEpisode(season = season, number = number, title = "Episode $number")
)

internal fun moviePlayback(id: Long, movie: TraktSyncMovie, progress: Float, pausedAt: String) =
    TraktSyncPlayback(id = id, progress = progress, pausedAtMs = ms(pausedAt), movie = movie.media)

internal val truthBeTold = traktShow(
    imdb = "tt7821582",
    tmdb = 80054,
    trakt = 152693,
    title = "Truth Be Told",
    slug = "truth-be-told-2019",
    episodes = listOf(
        watchedEpisode(1, 1, "2021-01-24T21:23:00Z"),
        watchedEpisode(1, 2, "2021-01-25T21:48:00Z"),
        watchedEpisode(1, 3, "2021-01-25T21:48:00Z")
    )
)

internal val sugar = traktShow(
    imdb = "tt16418808",
    tmdb = 203744,
    trakt = 196180,
    title = "Sugar",
    slug = "sugar-2024",
    episodes = listOf(
        watchedEpisode(1, 7, "2026-06-10T20:00:00Z"),
        watchedEpisode(1, 8, "2026-06-11T20:00:00Z")
    )
)

internal val shawshank = traktMovie("tt0111161", 278, 234, "The Shawshank Redemption", "2026-05-07T10:54:36Z")
