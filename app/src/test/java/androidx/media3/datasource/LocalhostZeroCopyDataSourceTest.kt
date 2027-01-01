package androidx.media3.datasource

import android.net.Uri
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.ByteBuffer
import kotlin.concurrent.thread

class LocalhostZeroCopyDataSourceTest {

    private val loopback = InetAddress.getLoopbackAddress()

    private fun ServerSocket.respond(vararg chunks: String) = thread {
        accept().use { client ->
            val reader = client.getInputStream().bufferedReader()
            while (true) {
                if (reader.readLine().isNullOrEmpty()) break
            }
            val output = client.getOutputStream()
            chunks.forEach { output.write(it.toByteArray()) }
            output.flush()
        }
    }

    @Test
    fun testOpenAndReadZeroCopy() {
        val serverSocket = ServerSocket(0, 1, loopback)
        val port = serverSocket.localPort

        val expectedData = "Hello, zero-copy socket loopback data pipeline!"
        val responseHeaders = "HTTP/1.1 200 OK\r\n" +
                "Content-Length: ${expectedData.length}\r\n" +
                "Connection: close\r\n" +
                "\r\n"

        serverSocket.respond(responseHeaders, expectedData)

        val mockUri = mockk<Uri>()
        every { mockUri.host } returns loopback.hostAddress
        every { mockUri.port } returns port
        every { mockUri.path } returns "/stream.mp4"
        every { mockUri.query } returns null

        val dataSource = LocalhostZeroCopyDataSource()
        val dataSpec = DataSpec.Builder()
            .setUri(mockUri)
            .build()
        
        try {
            val bytesRemaining = dataSource.open(dataSpec)
            assertEquals(expectedData.length.toLong(), bytesRemaining)
            assertTrue(dataSource.supportsByteBufferRead())

            val buffer = ByteBuffer.allocateDirect(100)
            val bytesRead = dataSource.read(buffer, expectedData.length)
            assertEquals(expectedData.length, bytesRead)
            
            buffer.flip()
            val bytes = ByteArray(bytesRead)
            buffer.get(bytes)
            val actualData = String(bytes)
            assertEquals(expectedData, actualData)
        } finally {
            dataSource.close()
            serverSocket.close()
        }
    }

    @Test
    fun testCaseInsensitiveContentLengthAndPartialContent() {
        val serverSocket = ServerSocket(0, 1, loopback)
        val port = serverSocket.localPort

        val expectedData = "Partial payload"
        val responseHeaders = "HTTP/1.1 206 Partial Content\r\n" +
                "cOnTeNt-LeNgTh: ${expectedData.length}\r\n" +
                "Connection: close\r\n" +
                "\r\n"

        serverSocket.respond(responseHeaders, expectedData)

        val mockUri = mockk<Uri>()
        every { mockUri.host } returns loopback.hostAddress
        every { mockUri.port } returns port
        every { mockUri.path } returns "/stream.mp4"
        every { mockUri.query } returns null

        val dataSource = LocalhostZeroCopyDataSource()
        val dataSpec = DataSpec.Builder()
            .setUri(mockUri)
            .build()
        
        try {
            val bytesRemaining = dataSource.open(dataSpec)
            assertEquals(expectedData.length.toLong(), bytesRemaining)

            val buffer = ByteBuffer.allocateDirect(100)
            val bytesRead = dataSource.read(buffer, expectedData.length)
            assertEquals(expectedData.length, bytesRead)
            
            buffer.flip()
            val bytes = ByteArray(bytesRead)
            buffer.get(bytes)
            assertEquals(expectedData, String(bytes))
        } finally {
            dataSource.close()
            serverSocket.close()
        }
    }

    @Test
    fun testExcessBytesHandling() {
        val serverSocket = ServerSocket(0, 1, loopback)
        val port = serverSocket.localPort

        // 15 bytes of body
        val expectedData = "BufferLookAhead"
        val responseHeaders = "HTTP/1.1 200 OK\r\n" +
                "Content-Length: ${expectedData.length}\r\n" +
                "\r\n"

        serverSocket.respond(responseHeaders + expectedData)

        val mockUri = mockk<Uri>()
        every { mockUri.host } returns loopback.hostAddress
        every { mockUri.port } returns port
        every { mockUri.path } returns "/stream.mp4"
        every { mockUri.query } returns null

        val dataSource = LocalhostZeroCopyDataSource()
        val dataSpec = DataSpec.Builder()
            .setUri(mockUri)
            .build()
        
        try {
            val bytesRemaining = dataSource.open(dataSpec)
            assertEquals(expectedData.length.toLong(), bytesRemaining)

            val buffer = ByteBuffer.allocateDirect(100)
            val bytesRead = dataSource.read(buffer, expectedData.length)
            assertEquals(expectedData.length, bytesRead)
            
            buffer.flip()
            val bytes = ByteArray(bytesRead)
            buffer.get(bytes)
            assertEquals(expectedData, String(bytes))
        } finally {
            dataSource.close()
            serverSocket.close()
        }
    }

    @Test
    fun testHttpError404() {
        val serverSocket = ServerSocket(0, 1, loopback)
        val port = serverSocket.localPort

        val responseHeaders = "HTTP/1.1 404 Not Found\r\n" +
                "Content-Length: 0\r\n" +
                "\r\n"

        serverSocket.respond(responseHeaders)

        val mockUri = mockk<Uri>()
        every { mockUri.host } returns loopback.hostAddress
        every { mockUri.port } returns port
        every { mockUri.path } returns "/stream.mp4"
        every { mockUri.query } returns null

        val dataSource = LocalhostZeroCopyDataSource()
        val dataSpec = DataSpec.Builder()
            .setUri(mockUri)
            .build()
        
        try {
            assertThrows(HttpDataSource.InvalidResponseCodeException::class.java) {
                dataSource.open(dataSpec)
            }
        } finally {
            dataSource.close()
            serverSocket.close()
        }
    }
}
