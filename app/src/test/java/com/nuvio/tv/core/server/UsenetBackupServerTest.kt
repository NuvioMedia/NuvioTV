package com.nuvio.tv.core.server

import org.junit.Assert.*
import org.junit.Test
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class UsenetBackupServerTest {
    private val fakeBackup = """{"test":"synthetic"}""".toByteArray()

    @Test fun downloadRequiresHeaderAndIsOneShot() = withServer(fakeBackup, { fail("Unexpected upload") }) { server ->
        val page = request(server, "/")
        assertEquals(200, page.code)
        assertFalse(page.body.contains(server.token))
        assertFalse(page.body.contains("synthetic"))
        assertEquals("no-store", page.cacheControl)
        assertNull(page.cors)
        assertEquals(403, request(server, "/file?t=${server.token}").code)
        assertEquals(403, request(server, "/file", token = "incorrect").code)
        val file = request(server, "/file", token = server.token)
        assertEquals(200, file.code)
        assertEquals(fakeBackup.decodeToString(), file.body)
        assertEquals("attachment; filename=\"nuvio-usenet.json\"", file.disposition)
        assertEquals("no-store", file.cacheControl)
        assertEquals(410, request(server, "/file", token = server.token).code)
    }

    @Test fun completedDownloadNotifiesTheTv() {
        val sent = CountDownLatch(1)
        val server = UsenetBackupServer(fakeBackup, { "<test>" }, { fail("Unexpected upload") }, sent::countDown)
        server.start(3000, true)
        try {
            assertEquals(403, request(server, "/file", token = "incorrect").code)
            assertEquals(1L, sent.count)
            assertEquals(200, request(server, "/file", token = server.token).code)
            assertTrue(sent.await(3, TimeUnit.SECONDS))
        } finally { server.stop() }
    }

    @Test fun uploadChecksContentLengthAndTypeBeforeAcceptingExactlyOneFile() {
        var uploaded: ByteArray? = null
        withServer(null, { uploaded = it }) { server ->
            assertEquals(403, request(server, "/file", body = fakeBackup).code)
            assertEquals(400, request(server, "/file", server.token, ByteArray(0)).code)
            assertEquals(400, request(server, "/file", server.token, fakeBackup, "text/plain").code)
            assertEquals(400, postHeaders(server, "786433"))
            assertNull(uploaded)
            assertEquals(200, request(server, "/file", server.token, fakeBackup).code)
            assertArrayEquals(fakeBackup, uploaded)
            assertEquals(410, request(server, "/file", server.token, fakeBackup).code)
        }
    }

    private fun postHeaders(server: UsenetBackupServer, length: String): Int = Socket().use { socket ->
        socket.connect(InetSocketAddress("127.0.0.1", server.listeningPort), 3000)
        socket.soTimeout = 3000
        socket.getOutputStream().write(
            ("POST /file HTTP/1.1\r\nHost: localhost\r\nContent-Type: application/octet-stream\r\n" +
                "Content-Length: $length\r\nX-Nuvio-Backup-Token: ${server.token}\r\n\r\n").toByteArray()
        )
        socket.getInputStream().bufferedReader().readLine().split(' ')[1].toInt()
    }

    private inline fun withServer(download: ByteArray?, noinline upload: (ByteArray) -> Unit, test: (UsenetBackupServer) -> Unit) {
        val server = UsenetBackupServer(download, { "<test>" }, upload)
        server.start(3000, true)
        try { test(server) } finally { server.stop() }
    }

    private fun request(server: UsenetBackupServer, path: String, token: String? = null, body: ByteArray? = null,
                        contentType: String = "application/octet-stream"): Result {
        val link = URL("http://127.0.0.1:${server.listeningPort}$path").openConnection() as HttpURLConnection
        link.connectTimeout = 3000
        link.readTimeout = 3000
        token?.let { link.setRequestProperty("x-nuvio-backup-token", it) }
        return try {
            if (body != null) {
                link.requestMethod = "POST"
                link.doOutput = true
                link.setRequestProperty("Content-Type", contentType)
                link.setFixedLengthStreamingMode(body.size)
                link.outputStream.use { it.write(body) }
            }
            val code = link.responseCode
            val stream = if (code >= 400) link.errorStream else link.inputStream
            Result(code, stream?.bufferedReader()?.use { it.readText() }.orEmpty(), link.getHeaderField("Cache-Control"),
                link.getHeaderField("Access-Control-Allow-Origin"), link.getHeaderField("Content-Disposition"))
        } finally { link.disconnect() }
    }

    private data class Result(val code: Int, val body: String, val cacheControl: String?, val cors: String?, val disposition: String?)
}
