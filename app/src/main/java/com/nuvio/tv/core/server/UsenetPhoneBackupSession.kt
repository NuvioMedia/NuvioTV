package com.nuvio.tv.core.server

import com.nuvio.tv.core.usenet.UsenetBackup
import java.security.SecureRandom
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * One temporary backup request inside one linked Usenet editor session. The HTTP server can
 * propose a request and check its status, but only the TV can prepare a download or apply an import.
 * Request IDs are scoped to this object and serve only to distinguish overlapping browser tabs.
 */
internal class UsenetPhoneBackupSession(
    private val nowMillis: () -> Long,
    private val isCurrent: () -> Boolean
) : UsenetPhoneBackups {
    enum class Kind { SETTINGS_EXPORT, CREDENTIALS_EXPORT, IMPORT }

    class Request internal constructor(val id: String, val kind: Kind)

    class Ui(
        val request: Request? = null,
        val status: UsenetPhoneBackupStatus? = null,
        val expiresAtMillis: Long? = null,
        val expired: Boolean = false
    )

    private class Entry(
        val request: Request,
        var upload: ByteArray?,
        var expiresAtMillis: Long,
        var status: UsenetPhoneBackupStatus = UsenetPhoneBackupStatus.WAITING,
        var download: ByteArray? = null
    ) {
        val pending get() = status == UsenetPhoneBackupStatus.WAITING || status == UsenetPhoneBackupStatus.READY
        var applying = false

        fun clearBytes() {
            upload?.fill(0)
            upload = null
            download?.fill(0)
            download = null
        }
    }

    private val mutableUi = MutableStateFlow(Ui())
    val ui = mutableUi.asStateFlow()
    private var closed = false
    private var foreground = true
    private var entry: Entry? = null

    /** A system screensaver can stop the activity without ending the paired editor visit.
     * Revoke outstanding file transfers, not the editor or an already approved restore. */
    @Synchronized
    fun setForeground(visible: Boolean) {
        foreground = visible
        if (!visible) current()?.let {
            if (it.pending && !it.applying) finish(it, UsenetPhoneBackupStatus.CANCELED)
        }
    }

    @Synchronized
    override fun requestExport(includeCredentials: Boolean): String? =
        request(if (includeCredentials) Kind.CREDENTIALS_EXPORT else Kind.SETTINGS_EXPORT, null)

    @Synchronized
    override fun requestImport(file: ByteArray): String? {
        // The authorized HTTP request gives us ownership of this buffer.
        if (file.size in 1..UsenetBackup.MAX_FILE_BYTES) {
            request(Kind.IMPORT, file)?.let { return it }
        }
        file.fill(0)
        return null
    }

    private fun request(kind: Kind, file: ByteArray?): String? {
        val previous = current()
        if (closed || !foreground) return null
        if (!isCurrent()) {
            close()
            return null
        }
        if (previous?.pending == true) return null
        previous?.clearBytes()
        val id = ByteArray(16).also(random::nextBytes).joinToString("") { "%02x".format(it) }
        val value = Entry(Request(id, kind), file, nowMillis() + REQUEST_TIMEOUT_MS)
        entry = value
        publish(value)
        return id
    }

    @Synchronized
    override fun status(requestId: String): UsenetPhoneBackupStatus? =
        current()?.takeIf { it.request.id == requestId }?.status

    @Synchronized
    override fun download(requestId: String): ByteArray? {
        val value = current()?.takeIf { it.request.id == requestId && it.status == UsenetPhoneBackupStatus.READY }
            ?: return null
        val bytes = value.download ?: return null
        // Transfer ownership to this one HTTP response. Other callers never get a copy.
        value.download = null
        finish(value, UsenetPhoneBackupStatus.DOWNLOADED)
        return bytes
    }

    @Synchronized
    fun isAwaitingApproval(request: Request): Boolean = waiting(request) != null

    @Synchronized
    fun beginImport(request: Request): Boolean {
        val value = waiting(request) ?: return false
        if (request.kind != Kind.IMPORT || value.applying) return false
        value.applying = true
        return true
    }

    @Synchronized
    fun copyImport(request: Request): ByteArray = checkNotNull(waiting(request)?.upload).copyOf()

    @Synchronized
    fun prepareDownload(request: Request, bytes: ByteArray) {
        val value = waiting(request)
        if (value == null || request.kind == Kind.IMPORT || bytes.size !in 1..UsenetBackup.MAX_FILE_BYTES) {
            bytes.fill(0)
            return
        }
        value.download = bytes
        value.status = UsenetPhoneBackupStatus.READY
        value.expiresAtMillis = nowMillis() + REQUEST_TIMEOUT_MS
        publish(value)
    }

    @Synchronized
    fun imported(request: Request) {
        if (request.kind == Kind.IMPORT) waiting(request)?.let { finish(it, UsenetPhoneBackupStatus.IMPORTED) }
    }

    @Synchronized
    fun cancel(request: Request) {
        waiting(request)?.takeUnless { it.applying }?.let { finish(it, UsenetPhoneBackupStatus.CANCELED) }
    }

    @Synchronized
    fun fail(request: Request) {
        waiting(request)?.let { finish(it, UsenetPhoneBackupStatus.FAILED) }
    }

    @Synchronized
    fun expire() {
        current()
    }

    @Synchronized
    fun close() {
        closed = true
        discard()
    }

    private fun waiting(request: Request): Entry? =
        current()?.takeIf { it.request === request && it.status == UsenetPhoneBackupStatus.WAITING }

    private fun current(): Entry? {
        val value = entry ?: return null
        if (closed || !isCurrent()) {
            close()
            return null
        }
        if (nowMillis() >= value.expiresAtMillis) {
            discard(expired = value.pending)
            return null
        }
        return value
    }

    private fun discard(expired: Boolean = false) {
        entry?.clearBytes()
        entry = null
        mutableUi.value = Ui(expired = expired)
    }

    private fun finish(value: Entry, status: UsenetPhoneBackupStatus) {
        value.clearBytes()
        value.status = status
        value.expiresAtMillis = nowMillis() + REQUEST_TIMEOUT_MS
        publish(value)
    }

    private fun publish(value: Entry) {
        mutableUi.value = Ui(
            request = value.request.takeIf { value.status == UsenetPhoneBackupStatus.WAITING },
            status = value.status,
            expiresAtMillis = value.expiresAtMillis
        )
    }

    companion object {
        const val REQUEST_TIMEOUT_MS = 180_000L
        private val random = SecureRandom()
    }
}
