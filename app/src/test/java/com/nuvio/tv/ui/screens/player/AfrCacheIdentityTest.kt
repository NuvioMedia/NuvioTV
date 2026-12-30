package com.nuvio.tv.ui.screens.player

import com.nuvio.tv.core.player.FrameRateUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class AfrCacheIdentityTest {
    private val hash = "a".repeat(40)
    private val proxy = "http://127.0.0.1:45000/play?file=0"

    private fun AfrCacheIdentity.key() = FrameRateUtils.buildCacheKey(url, emptyMap(), filename)

    @Test
    fun `the same torrent file survives proxy changes but unrelated files with the same name stay separate`() {
        val first = afrCacheIdentity(true, proxy, "video.mkv", hash, 0).key()
        val reopened = afrCacheIdentity(true, "http://localhost:46000/new", null, hash.uppercase(), 0)
        assertEquals(first, reopened.key())
        assertNotEquals(first, afrCacheIdentity(true, proxy, "video.mkv", hash, 1).key())
        assertNotEquals(first, afrCacheIdentity(true, proxy, "video.mkv", "b".repeat(40), 0).key())
        assertNotEquals(first, afrCacheIdentity(false, proxy, "video.mkv", hash, 0).key())
    }

    @Test
    fun `incomplete torrent identity retains the entire proxy route including query`() {
        for ((infoHash, index) in listOf(hash to null, hash to -1, null to 0, "" to 0)) {
            val first = afrCacheIdentity(true, proxy, "video.mkv", infoHash, index).key()
            val otherFile = afrCacheIdentity(true, proxy.replace("file=0", "file=1"), "video.mkv", infoHash, index)
            val otherPort = afrCacheIdentity(true, proxy.replace("45000", "46000"), "video.mkv", infoHash, index)
            assertNotEquals(first, otherFile.key())
            assertNotEquals(first, otherPort.key())
        }
    }

    @Test
    fun `ordinary HTTP keeps the existing signed URL and filename cache behavior`() {
        val url = "https://cdn.example.com/one?signature=abc"
        for (name in listOf(null, "video.mkv")) {
            val identity = afrCacheIdentity(false, url, name, hash, 0)
            assertEquals(FrameRateUtils.buildCacheKey(url, emptyMap(), name), identity.key())
        }
    }
}
