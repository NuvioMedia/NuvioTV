package com.nuvio.tv.core.server

import com.nuvio.tv.core.usenet.ProviderTestResult
import com.nuvio.tv.core.usenet.UsenetBackup
import com.nuvio.tv.core.usenet.UsenetIndexer
import com.nuvio.tv.core.usenet.UsenetProvider
import com.nuvio.tv.core.usenet.UsenetSourceConfiguration
import java.net.Socket
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class UsenetPhoneBackupsServerTest {
    private val id = "a".repeat(32)
    private lateinit var server: UsenetSourcesConfigServer
    private val http = OkHttpClient()
    private var exported: Boolean? = null
    private var uploaded: ByteArray? = null
    private var status = UsenetPhoneBackupStatus.WAITING
    private var offers: ByteArray? = null
    private var statusCalls = 0

    @Before fun start() {
        val setup = object : UsenetPhoneSetup {
            override fun configuration(): UsenetSourceConfiguration? = null
            override fun save(name: String, change: (UsenetSourceConfiguration) -> UsenetSourceConfiguration) = false
            override fun testProvider(provider: UsenetProvider): ProviderTestResult? = null
            override fun testIndexer(indexer: UsenetIndexer) = false
        }
        val controller = object : UsenetPhoneBackups {
            override fun requestExport(includeCredentials: Boolean): String? {
                if (exported != null) return null
                exported = includeCredentials
                return id
            }
            override fun requestImport(file: ByteArray): String { uploaded = file; return id }
            override fun status(requestId: String): UsenetPhoneBackupStatus? {
                statusCalls++
                return status.takeIf { requestId == id }
            }
            override fun download(requestId: String): ByteArray? {
                if (requestId != id || status != UsenetPhoneBackupStatus.READY) return null
                return offers?.also { status = UsenetPhoneBackupStatus.DOWNLOADED; offers = null }
            }
        }
        server = UsenetSourcesConfigServer(setup, { "" }, { "" }, port = 0, backups = controller)
            .apply { start(4_000, true) }
    }

    @After fun stop() { if (::server.isInitialized) server.stop() }

    private fun call(
        route: String,
        body: ByteArray? = null,
        token: String? = server.token,
        requestId: String? = null,
        contentType: String = "application/octet-stream"
    ) = http.newCall(Request.Builder().url("http://127.0.0.1:${server.listeningPort}/api/backup/$route").apply {
        if (body != null) post(body.toRequestBody(contentType.toMediaType()))
        if (token != null) header(UsenetSourcesConfigServer.TOKEN_HEADER, token)
        if (requestId != null) header(UsenetSourcesConfigServer.BACKUP_REQUEST_HEADER, requestId)
    }.build()).execute()

    @Test fun tokenAndMethodRequiredBeforeControllerCalls() {
        call("export/settings", ByteArray(0), token = null).use { assertEquals(403, it.code) }
        call("import", byteArrayOf(1), token = "bad").use { assertEquals(403, it.code) }
        call("export/settings").use {
            assertEquals(405, it.code)
            assertEquals("POST", it.header("Allow"))
        }
        call("status", requestId = id.uppercase()).use { assertEquals(404, it.code) }
        assertNull(exported)
        assertNull(uploaded)
        assertEquals(0, statusCalls)
    }

    @Test fun statusAndDownloadRequireValidIdAndAnApprovedOneUseOffer() {
        call("export/credentials", ByteArray(0)).use {
            assertEquals(202, it.code)
            assertEquals("""{"requestId":"$id"}""", it.body!!.string())
            assertEquals("no-store", it.header("Cache-Control"))
            assertNull(it.header("Access-Control-Allow-Origin"))
        }
        assertEquals(true, exported)
        call("export/settings", ByteArray(0)).use { assertEquals(409, it.code) }
        call("status", requestId = id).use { assertEquals("""{"status":"waiting"}""", it.body!!.string()) }
        call("download", requestId = id).use { assertEquals(404, it.code) }
        status = UsenetPhoneBackupStatus.READY
        val expected = byteArrayOf(-1, 0, 1)
        offers = expected
        call("download", requestId = "b".repeat(32)).use { assertEquals(404, it.code) }
        call("download", requestId = id).use {
            assertEquals(200, it.code)
            assertEquals("attachment; filename=\"nuvio-usenet.json\"", it.header("Content-Disposition"))
            assertEquals("no-store", it.header("Cache-Control"))
            assertEquals("no-referrer", it.header("Referrer-Policy"))
            assertArrayEquals(expected, it.body!!.bytes())
        }
        call("status", requestId = id).use { assertEquals("""{"status":"downloaded"}""", it.body!!.string()) }
        call("download", requestId = id).use { assertEquals(404, it.code) }
    }

    @Test fun uploadEnforcesContentTypeAndPassesExactBoundedBytes() {
        val bytes = ByteArray(UsenetBackup.MAX_FILE_BYTES) { (it % 256).toByte() }
        call("import", byteArrayOf(1), contentType = "application/json").use { assertEquals(415, it.code) }
        call("import", ByteArray(0)).use { assertEquals(400, it.code) }
        // Raw headers let the server reject a 769 KiB claim without sending or allocating that body.
        assertEquals(413, rawStatus("Content-Length: ${UsenetBackup.MAX_FILE_BYTES + 1}\r\n"))
        assertEquals(400, rawStatus("Transfer-Encoding: chunked\r\n"))
        assertEquals(411, rawStatus(""))
        assertEquals(400, rawStatus("Content-Length: 3\r\n", byteArrayOf(1)))
        assertNull(uploaded)
        call("import", bytes).use { assertEquals(202, it.code) }
        assertArrayEquals(bytes, uploaded)
    }

    private fun rawStatus(extraHeaders: String, body: ByteArray = ByteArray(0)): Int =
        Socket("127.0.0.1", server.listeningPort).use { socket ->
            socket.soTimeout = 5_000
            socket.getOutputStream().apply {
                write((
                    "POST /api/backup/import HTTP/1.1\r\nHost: localhost\r\n" +
                    "${UsenetSourcesConfigServer.TOKEN_HEADER}: ${server.token}\r\n" +
                    "Content-Type: application/octet-stream\r\n$extraHeaders\r\n"
                ).toByteArray(Charsets.UTF_8))
                write(body)
                flush()
            }
            socket.shutdownOutput()
            socket.getInputStream().bufferedReader().readLine().split(' ')[1].toInt()
        }
}
