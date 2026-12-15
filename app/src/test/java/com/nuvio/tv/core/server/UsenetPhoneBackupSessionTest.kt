package com.nuvio.tv.core.server

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class UsenetPhoneBackupSessionTest {
    private var now = 100L
    private var active = true
    private val session = UsenetPhoneBackupSession({ now }, { active })

    @Test
    fun oneApprovedDownloadEvenWithConcurrentClicks() {
        val id = checkNotNull(session.requestExport(true))
        val request = checkNotNull(session.ui.value.request)
        assertEquals(UsenetPhoneBackupSession.Kind.CREDENTIALS_EXPORT, request.kind)
        assertEquals(UsenetPhoneBackupStatus.WAITING, session.status(id))
        assertNull(session.download(id))
        assertNull(session.requestExport(false))
        val file = byteArrayOf(11, 42, 69)
        session.prepareDownload(request, file)
        assertNull(session.ui.value.request)
        assertEquals(UsenetPhoneBackupStatus.READY, session.status(id))
        assertNull(session.requestImport(byteArrayOf(42)))
        assertNull(session.download("00000000000000000000000000000000"))

        val winner = CountDownLatch(1)
        val workers = Executors.newFixedThreadPool(2)
        try {
            val attempts = (1..2).map {
                workers.submit<ByteArray?> { check(winner.await(2, TimeUnit.SECONDS)); session.download(id) }
            }
            winner.countDown()
            val received = attempts.mapNotNull { it.get(2, TimeUnit.SECONDS) }
            assertEquals(1, received.size)
            assertArrayEquals(byteArrayOf(11, 42, 69), received.single())
        } finally { workers.shutdownNow() }
        assertEquals(UsenetPhoneBackupStatus.DOWNLOADED, session.status(id))
        assertNull(session.download(id))
        assertNotNull(session.requestExport(false))
    }

    @Test
    fun cancelWipesUploadAndCannotCommitLaterOrClaimAReplacement() {
        val bytes = byteArrayOf(50, 60, 70)
        val id = checkNotNull(session.requestImport(bytes))
        val request = checkNotNull(session.ui.value.request)
        assertEquals(UsenetPhoneBackupSession.Kind.IMPORT, request.kind)
        val workingCopy = session.copyImport(request)
        workingCopy.fill(0)
        assertArrayEquals(byteArrayOf(50, 60, 70), session.copyImport(request))
        session.cancel(request)
        assertArrayEquals(byteArrayOf(0, 0, 0), bytes)
        assertEquals(UsenetPhoneBackupStatus.CANCELED, session.status(id))
        assertFalse(session.isAwaitingApproval(request))
        session.imported(request)
        assertEquals(UsenetPhoneBackupStatus.CANCELED, session.status(id))

        val replacement = checkNotNull(session.requestImport(byteArrayOf(4, 5)))
        assertNotEquals(id, replacement)
        assertNull(session.status(id))
        val newRequest = checkNotNull(session.ui.value.request)
        session.fail(request)
        assertTrue(session.isAwaitingApproval(newRequest))
        session.imported(newRequest)
        assertEquals(UsenetPhoneBackupStatus.IMPORTED, session.status(replacement))
    }

    @Test
    fun closingEditorAndChangingProfileRevokeOutstandingRequests() {
        val id = checkNotNull(session.requestExport(false))
        val request = checkNotNull(session.ui.value.request)
        val other = UsenetPhoneBackupSession({ now }, { true })
        assertNull(other.status(id))
        val encoded = byteArrayOf(3, 5, 7)
        session.prepareDownload(request, encoded)
        active = false
        assertNull(session.download(id))
        assertArrayEquals(byteArrayOf(0, 0, 0), encoded)
        assertNull(session.requestExport(false))

        active = true
        session.close()
        assertNull(session.requestExport(true))
        assertFalse(session.isAwaitingApproval(request))
        val stale = byteArrayOf(42)
        session.prepareDownload(request, stale)
        assertArrayEquals(byteArrayOf(0), stale)
    }

    @Test
    fun waitingAndReadyRequestsExpireOnTheMonotonicClock() {
        val id = checkNotNull(session.requestExport(false))
        val request = checkNotNull(session.ui.value.request)
        now += UsenetPhoneBackupSession.REQUEST_TIMEOUT_MS
        session.expire()
        assertTrue(session.ui.value.expired)
        assertNull(session.status(id))
        val late = byteArrayOf(42)
        session.prepareDownload(request, late)
        assertArrayEquals(byteArrayOf(0), late)

        val secondId = checkNotNull(session.requestExport(false))
        val secondRequest = checkNotNull(session.ui.value.request)
        now += UsenetPhoneBackupSession.REQUEST_TIMEOUT_MS - 1
        val secondBytes = byteArrayOf(14)
        session.prepareDownload(secondRequest, secondBytes)
        assertEquals(UsenetPhoneBackupStatus.READY, session.status(secondId))
        now += UsenetPhoneBackupSession.REQUEST_TIMEOUT_MS
        session.expire()
        assertNull(session.download(secondId))
        assertTrue(session.ui.value.expired)
        assertArrayEquals(byteArrayOf(0), secondBytes)
    }
}
