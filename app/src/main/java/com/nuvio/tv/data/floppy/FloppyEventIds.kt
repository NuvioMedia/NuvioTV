package com.nuvio.tv.data.floppy

import com.nuvio.tv.core.tracking.TrackingMediaReference
import java.util.UUID

/**
 * Hands out the `client_event_id` for each stop of a playback.
 *
 * A viewing is one session per title, opened by its start. Every stop in it gets the next number,
 * so a seek's stop and the final stop are different operations, while a retry of the same body
 * keeps its id. A completed stop closes the session: watching the title again opens a new one, so
 * a real rewatch is never mistaken for a replay.
 */
internal class FloppyEventIds(private val newSessionId: () -> String = { UUID.randomUUID().toString() }) {
    private class Session(val id: String, var stops: Int = 0)

    private val sessions = HashMap<String, Session>()

    @Synchronized
    fun opened(media: TrackingMediaReference) {
        trim()
        sessions[key(media)] = Session(newSessionId())
    }

    @Synchronized
    fun forStop(media: TrackingMediaReference, completed: Boolean): String {
        trim()
        val key = key(media)
        val session = sessions.getOrPut(key) { Session(newSessionId()) }
        session.stops++
        val id = "nuvio-stop-${session.id}-${session.stops}"
        if (completed) sessions.remove(key)
        return id
    }

    private fun key(media: TrackingMediaReference) =
        media.stableKey + media.episode?.let { "-s${it.season}e${it.number}" }.orEmpty()

    private fun trim() {
        if (sessions.size > MAX_SESSIONS) sessions.clear()
    }

    private companion object {
        const val MAX_SESSIONS = 16
    }
}
