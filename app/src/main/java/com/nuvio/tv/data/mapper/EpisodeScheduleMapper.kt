package com.nuvio.tv.data.mapper

import com.nuvio.tv.data.remote.dto.MetaScheduleDto
import com.nuvio.tv.data.remote.dto.ScheduleVideoDto
import com.nuvio.tv.domain.model.CalendarEpisode
import com.nuvio.tv.domain.model.EpisodeSchedule

fun MetaScheduleDto.toEpisodeSchedule(addonId: String? = null): EpisodeSchedule = EpisodeSchedule(
    name = name.cleaned(),
    poster = poster.cleaned(),
    background = background.cleaned(),
    logo = logo.cleaned(),
    episodes = videos.orEmpty().mapNotNull { it.toCalendarEpisode(addonId) }
)

private fun ScheduleVideoDto.toCalendarEpisode(addonId: String?): CalendarEpisode? {
    val videoId = id.cleaned() ?: return null
    val seasonNumber = season?.takeIf { it > 0 } ?: return null
    val episodeNumber = (episode ?: number)?.takeIf { it > 0 } ?: return null
    val releasedValue = normalizeAddonEpisodeRelease(addonId, released.cleaned(), seasonNumber) ?: return null
    return CalendarEpisode(
        videoId = videoId,
        season = seasonNumber,
        episode = episodeNumber,
        title = (name ?: title).cleaned(),
        released = releasedValue,
        thumbnail = thumbnail.cleaned()
    )
}

private fun String?.cleaned(): String? = this?.trim()?.takeIf { it.isNotEmpty() }
