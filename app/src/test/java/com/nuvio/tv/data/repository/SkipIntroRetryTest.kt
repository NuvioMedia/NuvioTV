package com.nuvio.tv.data.repository

import com.nuvio.tv.data.remote.api.AniSkipApi
import com.nuvio.tv.data.remote.api.AniSkipInterval
import com.nuvio.tv.data.remote.api.AniSkipResponse
import com.nuvio.tv.data.remote.api.AniSkipResult
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import java.io.IOException
import kotlinx.coroutines.test.runTest
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Test
import retrofit2.Response

class SkipIntroRetryTest {

    private val aniSkip = mockk<AniSkipApi>()
    private val simkl = mockk<SimklIdResolver> {
        coEvery { resolveIds(any(), any(), any(), any()) } returns null
    }
    private val repository = SkipIntroRepository(mockk(), aniSkip, mockk(), simkl, mockk(), mockk())

    private val found = Response.success(
        AniSkipResponse(found = true, results = listOf(AniSkipResult(AniSkipInterval(10.0, 100.0), "op")))
    )

    private fun failed(code: Int) = Response.error<AniSkipResponse>(code, "".toResponseBody())

    private suspend fun lookUp() = repository.getSkipIntervalsForMal("1", 1).size

    @Test
    fun `a failed request is asked again and a found result is not`() = runTest {
        coEvery { aniSkip.getSkipTimes(any(), any(), any(), any()) } throws IOException() andThen failed(503) andThen found

        assertEquals(listOf(0, 0, 1, 1), List(4) { lookUp() })
        coVerify(exactly = 3) { aniSkip.getSkipTimes(any(), any(), any(), any()) }
    }

    @Test
    fun `an episode without skip times is asked for once`() = runTest {
        coEvery { aniSkip.getSkipTimes(any(), any(), any(), any()) } returns failed(404)

        assertEquals(listOf(0, 0), List(2) { lookUp() })
        coVerify(exactly = 1) { aniSkip.getSkipTimes(any(), any(), any(), any()) }
    }
}
