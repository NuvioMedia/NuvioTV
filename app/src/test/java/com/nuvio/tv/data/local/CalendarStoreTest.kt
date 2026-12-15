package com.nuvio.tv.data.local

import android.content.Context
import com.nuvio.tv.domain.model.CalendarEpisode
import com.nuvio.tv.domain.model.CalendarSeries
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class CalendarStoreTest {

    @get:Rule
    val folder = TemporaryFolder()

    private fun store(): CalendarStore {
        val context = mockk<Context> { every { filesDir } returns folder.root }
        return CalendarStore(context)
    }

    @Test
    fun `snapshots round trip per scope`() = runTest {
        val snapshot = CalendarSnapshot(
            series = listOf(
                CalendarSeries(
                    contentId = "tt1",
                    contentType = "series",
                    name = "Show",
                    episodes = listOf(CalendarEpisode("tt1:1:1", 1, 1, "Pilot", "2026-12-01T02:00:00Z")),
                    fetchedAt = 10,
                    nextRefreshAt = 20
                )
            ),
            cursor = "2026-11-30T10:00:00+00:00",
            pending = setOf("tt1"),
            retries = mapOf("tt2" to CalendarRetry(1, 30))
        )
        val store = store()

        store.write("user_p1", snapshot)

        assertEquals(snapshot, store.read("user_p1"))
        assertEquals(CalendarSnapshot(), store.read("user_p2"))
    }

    @Test
    fun `a corrupt file reads as empty`() = runTest {
        File(folder.root, "${CalendarStore.DIRECTORY}/user_p1.json").apply {
            parentFile?.mkdirs()
            writeText("{not json")
        }

        assertEquals(CalendarSnapshot(), store().read("user_p1"))
    }

    @Test
    fun `scope names cannot escape the calendar folder`() = runTest {
        store().write("../../evil", CalendarSnapshot(cursor = "x"))

        val written = File(folder.root, CalendarStore.DIRECTORY).listFiles().orEmpty().map { it.name }
        assertEquals(listOf("______evil.json"), written)
        assertTrue(folder.root.listFiles().orEmpty().all { it.name == CalendarStore.DIRECTORY })
    }
}
