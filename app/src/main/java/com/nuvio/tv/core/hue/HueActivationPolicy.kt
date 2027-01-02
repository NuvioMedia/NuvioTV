package com.nuvio.tv.core.hue

import com.nuvio.tv.domain.model.HueMediaCategory
import com.nuvio.tv.domain.model.HueMediaSettings
import com.nuvio.tv.domain.model.HuePlaybackContext
import com.nuvio.tv.domain.model.HueScheduleMode
import com.nuvio.tv.domain.model.HueScheduleSettings

/**
 * Pure activation rules shared by event-driven scene recalls and the schedule watcher.
 */
internal object HueActivationPolicy {

    fun isWithinWindow(nowMinutes: Int, startMinutes: Int, endMinutes: Int): Boolean {
        val now = normalizeMinuteOfDay(nowMinutes)
        val start = normalizeMinuteOfDay(startMinutes)
        val end = normalizeMinuteOfDay(endMinutes)
        return when {
            start == end -> true
            start < end -> now in start until end
            else -> now >= start || now < end
        }
    }

    fun isScheduleActive(
        schedule: HueScheduleSettings,
        nowMinutes: Int,
        sunsetMinutes: Int
    ): Boolean {
        val normalized = schedule.normalized()
        return when (normalized.mode) {
            HueScheduleMode.OFF -> true
            HueScheduleMode.FIXED -> isWithinWindow(
                nowMinutes = nowMinutes,
                startMinutes = normalized.startMinutes,
                endMinutes = normalized.endMinutes
            )
            HueScheduleMode.SUNSET -> isWithinWindow(
                nowMinutes = nowMinutes,
                startMinutes = normalizeMinuteOfDay(sunsetMinutes + normalized.sunsetOffsetMinutes),
                endMinutes = normalized.morningMinutes
            )
        }
    }

    fun isMediaAllowed(media: HueMediaSettings, context: HuePlaybackContext): Boolean {
        val categoryEnabled = when (context.category()) {
            HueMediaCategory.MOVIE -> media.moviesEnabled
            HueMediaCategory.SHOW -> media.showsEnabled
            HueMediaCategory.OTHER -> media.otherEnabled
        }
        if (!categoryEnabled) return false
        val minDurationMs = media.minDurationMinutes.coerceAtLeast(0) * MILLIS_PER_MINUTE
        return context.durationMs.coerceAtLeast(0L) >= minDurationMs
    }

    fun isAllowed(
        schedule: HueScheduleSettings,
        media: HueMediaSettings,
        context: HuePlaybackContext,
        nowMinutes: Int,
        sunsetMinutes: Int
    ): Boolean = isScheduleActive(schedule, nowMinutes, sunsetMinutes) &&
        isMediaAllowed(media, context)

    fun normalizeMinuteOfDay(minutes: Int): Int = Math.floorMod(minutes, MINUTES_PER_DAY)

    private const val MINUTES_PER_DAY = HueScheduleSettings.MINUTES_PER_DAY
    private const val MILLIS_PER_MINUTE = 60_000L
}
