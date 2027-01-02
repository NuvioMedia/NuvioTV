package com.nuvio.tv.data.repository

import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.junit.Test

class HueRepositoryTest {

    @Test
    fun `bridge addresses accept bare hosts ports and accidental schemes`() {
        assertEquals("192.168.1.2", normalizeHueBridgeAddress("192.168.1.2"))
        assertEquals("192.168.1.2", normalizeHueBridgeAddress("  https://192.168.1.2/  "))
        assertEquals("192.168.1.2", normalizeHueBridgeAddress("http://192.168.1.2:443"))
        assertEquals("hue-bridge.local:8080", normalizeHueBridgeAddress("hue-bridge.local:8080"))
        assertEquals("192.168.1.5", normalizeHueBridgeAddress("https://192.168.1.5/some/path"))
    }

    @Test
    fun `invalid bridge addresses are rejected`() {
        assertNull(normalizeHueBridgeAddress(""))
        assertNull(normalizeHueBridgeAddress("   "))
        assertNull(normalizeHueBridgeAddress("http://"))
        assertNull(normalizeHueBridgeAddress("not a host"))
        assertNull(normalizeHueBridgeAddress("https://"))
    }

    @Test
    fun `bridge base url is always https`() {
        assertEquals("https://192.168.1.2", bridgeBaseUrl("192.168.1.2"))
        assertEquals("https://hue-bridge.local:8080", bridgeBaseUrl(" hue-bridge.local:8080 "))
    }
}
