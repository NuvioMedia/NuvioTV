package com.nuvio.tv.data.repository

import android.content.Context
import com.nuvio.tv.core.di.NetworkModule
import com.nuvio.tv.data.remote.api.SupportersApi
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory

class GitHubContributorsRepositoryTest {
    private val server = MockWebServer()
    private val api = Retrofit.Builder()
        .baseUrl(server.url("/"))
        .addConverterFactory(MoshiConverterFactory.create(NetworkModule.provideMoshi()))
        .build()
        .create(SupportersApi::class.java)
    private val repository = GitHubContributorsRepository(mockk<Context>(relaxed = true), api)

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `uses public website endpoint and preserves website ranking across repositories`() = runTest {
        server.enqueue(MockResponse().setBody("""
            {
              "contributors": [
                {
                  "id": "42",
                  "login": "Alice",
                  "avatarUrl": "https://avatars.githubusercontent.com/u/42",
                  "profileUrl": "https://github.com/Alice",
                  "contributions": 12,
                  "repos": ["NuvioMobile", "NuvioTV", "NuvioDesktop", "NuvioWeb"],
                  "repoContributions": {"mobile": 4, "tv": 2, "desktop": 5, "web": 1}
                },
                {"id": "7", "login": "bob", "contributions": 12, "repoContributions": {"tv": 12}},
                {"id": "8", "login": "chris", "contributions": 3, "repoContributions": {"desktop": 3}}
              ],
              "totalContributions": 27,
              "meta": {"source": "github", "cached": true}
            }
        """.trimIndent()))

        val contributors = repository.getContributors().getOrThrow()
        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/api/community/contributors", request.path)
        assertNull(request.getHeader("Authorization"))
        assertEquals(listOf("Alice", "bob", "chris"), contributors.map { it.login })
        val first = contributors.first()
        assertEquals("42", first.id)
        assertEquals("https://avatars.githubusercontent.com/u/42", first.avatarUrl)
        assertEquals("https://github.com/Alice", first.profileUrl)
        assertEquals(12, first.totalContributions)
        assertEquals(mapOf("mobile" to 4, "tv" to 2, "desktop" to 5, "web" to 1), first.repoContributions)
    }

    @Test
    fun `skips invalid entries and uses stable unique keys for the TV list`() = runTest {
        server.enqueue(MockResponse().setBody("""
            {"contributors": [
              {"login": " ", "contributions": 9},
              {"login": "zero", "contributions": 0},
              {"login": "negative", "contributions": -1},
              {"id": "17", "login": "alice", "contributions": 4},
              {"id": "17", "login": "duplicate", "contributions": 3},
              {"login": " bob ", "avatarUrl": " ", "contributions": 1}
            ]}
        """.trimIndent()))

        val contributors = repository.getContributors().getOrThrow()
        assertEquals(listOf("17", "bob"), contributors.map { it.id })
        assertEquals(listOf("alice", "bob"), contributors.map { it.login })
        assertNull(contributors.last().avatarUrl)
        assertNull(contributors.last().profileUrl)
    }

    @Test
    fun `empty website list loads successfully`() = runTest {
        server.enqueue(MockResponse().setBody("""{"contributors":[]}"""))
        assertTrue(repository.getContributors().getOrThrow().isEmpty())
    }

    @Test
    fun `reports a website error and permits retry`() = runTest {
        server.enqueue(MockResponse().setResponseCode(502))
        server.enqueue(MockResponse().setBody("""{"contributors":[{"login":"alice","contributions":1}]}"""))
        assertTrue(repository.getContributors().isFailure)
        assertEquals("alice", repository.getContributors().getOrThrow().single().login)
    }
}
