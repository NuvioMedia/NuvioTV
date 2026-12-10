package com.nuvio.tv.core.image

import org.junit.Assert.assertEquals
import org.junit.Test

class ImageInvalidationBusTest {

    @Test
    fun `counterFor increments only the invalidated URL`() {
        val urlA = "https://example.com/poster-pr1-a-${System.nanoTime()}.jpg"
        val urlB = "https://example.com/poster-pr1-b-${System.nanoTime()}.jpg"
        val counterA = ImageInvalidationBus.counterFor(urlA)
        val counterB = ImageInvalidationBus.counterFor(urlB)

        val initialA = counterA.intValue
        val initialB = counterB.intValue

        ImageInvalidationBus.notifyInvalidated(urlA)

        assertEquals(initialA + 1, counterA.intValue)
        assertEquals(initialB, counterB.intValue)
    }
}
