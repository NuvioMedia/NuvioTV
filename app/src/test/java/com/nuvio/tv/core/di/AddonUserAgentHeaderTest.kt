package com.nuvio.tv.core.di

import android.content.Context
import android.content.SharedPreferences
import com.nuvio.tv.data.local.AddonUserAgentPreferences
import com.nuvio.tv.data.local.nuvioUserAgent
import com.nuvio.tv.data.remote.api.AddonApi
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AddonUserAgentHeaderTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val server = MockWebServer()
    private lateinit var preferences: AddonUserAgentPreferences
    private lateinit var addonApi: AddonApi

    @Before
    fun setUp() {
        server.start()
        val sharedPreferences = mockk<SharedPreferences>(relaxed = true) {
            every { getString(any(), any()) } returns null
        }
        val context = mockk<Context>(relaxed = true) {
            every { cacheDir } returns tempFolder.root
            every { getSharedPreferences(any(), any()) } returns sharedPreferences
        }
        preferences = AddonUserAgentPreferences(context)
        val baseClient = NetworkModule.provideOkHttpClient(context)
        val addonClient = NetworkModule.provideAddonPermissiveOkHttpClient(context, baseClient)
        addonApi = NetworkModule.provideRetrofit(addonClient, preferences, NetworkModule.provideMoshi())
            .create(AddonApi::class.java)
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `addon requests send the default user agent when no suffix is set`() {
        assertEquals(nuvioUserAgent(), requestUserAgent())
    }

    @Test
    fun `addon requests append the suffix to the default user agent`() {
        preferences.setSuffix("broomstick")

        assertEquals("${nuvioUserAgent()}/broomstick", requestUserAgent())
    }

    @Test
    fun `suffix changes apply to the next request`() {
        preferences.setSuffix("broomstick")
        assertEquals("${nuvioUserAgent()}/broomstick", requestUserAgent())

        preferences.setSuffix("")
        assertEquals(nuvioUserAgent(), requestUserAgent())
    }

    private fun requestUserAgent(): String? {
        server.enqueue(MockResponse().setBody("{}"))
        runBlocking { addonApi.sendEvent(server.url("/event").toString()) }
        return server.takeRequest().getHeader("User-Agent")
    }
}
