package com.nuvio.tv.data.remote.dto

import com.nuvio.tv.data.mapper.toEpisodeSchedule
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MetaScheduleResponseDtoTest {

    private val adapter = Moshi.Builder()
        .add(KotlinJsonAdapterFactory())
        .build()
        .adapter(MetaScheduleResponseDto::class.java)

    @Test
    fun `heavy meta fields are skipped and only schedule fields are read`() {
        val body = """
            {"meta":{"id":"tt0096697","type":"series","name":"The Simpsons","poster":"p.jpg",
            "cast":["a","b"],"trailers":[{"source":"x","type":"Trailer"}],"links":[{"name":"n","category":"c","url":"u"}],
            "behaviorHints":{"defaultVideoId":null},"app_extras":{"cast":[{"name":"x"}]},
            "videos":[
              {"id":"tt0096697:38:9","name":"Episode Nine","season":38,"episode":9,"released":"2026-11-30T04:00:00.000Z","thumbnail":"t.jpg","streams":[{"url":"https://s"}],"overview":"long text"},
              {"id":"tt0096697:38:10","title":"Episode Ten","season":"38","number":10,"released":"2026-12-07T04:00:00.000Z"},
              {"id":"tt0096697:0:79","name":"Special","season":0,"episode":79,"released":"2026-07-04T04:00:00.000Z"},
              {"id":"tt0096697:38:11","name":"Unknown date","season":38,"episode":11},
              {"id":"tt0096697:38:12","name":"Blank date","season":38,"episode":12,"released":"  "}
            ]}}
        """.trimIndent()

        val schedule = adapter.fromJson(body)!!.meta!!.toEpisodeSchedule()

        assertEquals("The Simpsons", schedule.name)
        assertEquals("p.jpg", schedule.poster)
        assertNull(schedule.background)
        assertEquals(listOf("tt0096697:38:9", "tt0096697:38:10"), schedule.episodes.map { it.videoId })
        assertEquals("Episode Ten", schedule.episodes[1].title)
        assertEquals(38, schedule.episodes[1].season)
        assertEquals(10, schedule.episodes[1].episode)
        assertEquals("t.jpg", schedule.episodes[0].thumbnail)
    }

    @Test
    fun `missing meta decodes to null`() {
        assertNull(adapter.fromJson("""{"meta":null}""")!!.meta)
    }
}
