package com.nuvio.tv.data.repository

import com.nuvio.tv.data.remote.api.AddonApi
import com.nuvio.tv.data.remote.dto.AddonManifestDto
import com.nuvio.tv.domain.model.AddonProblem
import com.squareup.moshi.JsonDataException
import com.squareup.moshi.JsonEncodingException
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response
import java.io.IOException

class AddonHealthCheckerTest {

    private val api = mockk<AddonApi>()
    private val checker = AddonHealthChecker(api)
    private val manifest = Response.success(AddonManifestDto(id = "id", name = "Addon", version = "1.0.0"))

    private fun answer(baseUrl: String, block: suspend () -> Response<AddonManifestDto>) {
        coEvery { api.getManifestUncached("$baseUrl/manifest.json") } coAnswers { block() }
    }

    private fun httpError(code: Int): Response<AddonManifestDto> = Response.error(code, "".toResponseBody())

    @Test
    fun `reports each kind of failure and leaves working addons out`() = runTest {
        answer("https://ok") { manifest }
        answer("https://gone") { httpError(404) }
        answer("https://dead") { throw IOException("unknown host") }
        answer("https://parked") { throw JsonEncodingException("html") }
        answer("https://other") { throw JsonDataException("missing id") }

        val problems = checker
            .check(listOf("https://ok", "https://gone", "https://dead", "https://parked", "https://other"))
            .last()

        assertEquals(
            mapOf(
                "https://gone" to AddonProblem.HttpError(404),
                "https://dead" to AddonProblem.NotResponding,
                "https://parked" to AddonProblem.InvalidManifest,
                "https://other" to AddonProblem.InvalidManifest
            ),
            problems
        )
    }

    @Test
    fun `blames no addon when none of them answers`() = runTest {
        answer("https://a") { throw IOException() }
        answer("https://b") { throw IOException() }

        assertTrue(checker.check(listOf("https://a", "https://b")).toList().all { it.isEmpty() })
    }

    @Test
    fun `an addon that wakes up slowly is never reported`() = runTest {
        answer("https://ok") { manifest }
        answer("https://slow") {
            delay(20_000)
            manifest
        }

        assertTrue(checker.check(listOf("https://ok", "https://slow")).toList().all { it.isEmpty() })
    }

    @Test
    fun `an addon that never answers is reported after the retry`() = runTest {
        answer("https://ok") { manifest }
        answer("https://hung") {
            delay(Long.MAX_VALUE)
            manifest
        }

        assertEquals(
            listOf(emptyMap(), mapOf("https://hung" to AddonProblem.NotResponding)),
            checker.check(listOf("https://ok", "https://hung")).toList()
        )
    }

    @Test
    fun `a known problem stays until the retry settles it`() = runTest {
        answer("https://ok") { manifest }
        var calls = 0
        answer("https://back") { if (++calls == 1) throw IOException() else manifest }
        val known = mapOf("https://back" to AddonProblem.NotResponding)

        assertEquals(
            listOf(known, emptyMap()),
            checker.check(listOf("https://ok", "https://back"), known).toList()
        )
    }

    @Test
    fun `server errors are retried and client errors are not`() = runTest {
        answer("https://missing") { httpError(404) }
        answer("https://failing") { httpError(503) }

        val problems = checker.check(listOf("https://missing", "https://failing")).last()

        assertEquals(AddonProblem.HttpError(503), problems["https://failing"])
        coVerify(exactly = 1) { api.getManifestUncached("https://missing/manifest.json") }
        coVerify(exactly = 2) { api.getManifestUncached("https://failing/manifest.json") }
    }

    @Test
    fun `refusals may be temporary`() {
        assertTrue(AddonProblem.HttpError(403).mayBeTemporary)
        assertTrue(AddonProblem.HttpError(429).mayBeTemporary)
        assertFalse(AddonProblem.HttpError(404).mayBeTemporary)
    }

    @Test
    fun `manifest address keeps the query string`() {
        assertEquals("https://a/manifest.json?key=1", addonManifestUrl("https://a?key=1"))
    }
}
