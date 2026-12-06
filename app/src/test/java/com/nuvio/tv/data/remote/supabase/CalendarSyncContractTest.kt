package com.nuvio.tv.data.remote.supabase

import com.nuvio.tv.domain.model.CalendarEpisode
import com.nuvio.tv.domain.model.CalendarSeries
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

class CalendarSyncContractTest {

    @Test
    fun `push payload uses the column names the push function reads`() {
        val payload = encodeCalendarPush(
            listOf(
                CalendarSeries(
                    contentId = "tt1",
                    contentType = "series",
                    name = "Show",
                    poster = "p.jpg",
                    episodes = listOf(CalendarEpisode("tt1:1:2", 1, 2, null, "2026-12-01T02:00:00Z", "t.jpg")),
                    fetchedAt = 10,
                    nextRefreshAt = 20
                )
            )
        )

        assertEquals(
            """[{"content_id":"tt1","content_type":"series","name":"Show","poster":"p.jpg","episodes":[{"video_id":"tt1:1:2","season":1,"episode":2,"released":"2026-12-01T02:00:00Z","thumbnail":"t.jpg"}],"fetched_at":10,"next_refresh_at":20}]""",
            payload.toString()
        )
    }

    @Test
    fun `pull rows decode from the pull function columns`() {
        val body = """
            [{"content_id":"tt1","content_type":"series","name":"Show","poster":null,"background":"b.jpg","logo":null,
              "episodes":[{"video_id":"tt1:1:2","season":1,"episode":2,"title":"Two","released":"2026-12-01T02:00:00Z"}],
              "fetched_at":10,"next_refresh_at":20,"updated_at":"2026-11-30T10:00:00.123456+00:00"}]
        """.trimIndent()

        val rows = Json { ignoreUnknownKeys = true }.decodeFromString(ListSerializer(CalendarRemoteSeries.serializer()), body)

        val series = rows.single().toCalendarSeries()
        assertEquals("b.jpg", series.background)
        assertEquals("Two", series.episodes.single().title)
        assertEquals(20L, series.nextRefreshAt)
        assertEquals("2026-11-30T10:00:00.123456+00:00", rows.single().updatedAt)
    }
}
