package com.nuvio.tv.core.server

import com.nuvio.tv.R
import fi.iki.elonen.NanoHTTPD
import java.io.ByteArrayInputStream
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicBoolean

/** Serves opaque backup bytes only. The caller expires the session and handles validation on TV. */
internal class UsenetBackupServer(
    private val download: ByteArray?,
    private val text: (Int) -> String,
    private val onUpload: (ByteArray) -> Unit,
    private val onDownload: () -> Unit = {}
) : NanoHTTPD(0) {
    val token = ByteArray(24).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
    private val claimed = AtomicBoolean()

    init { require(download == null || download.size in 1..MAX_BYTES) }

    override fun serve(session: IHTTPSession): Response {
        val response = when {
            session.uri == "/" && session.method == Method.GET ->
                newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", page()).apply {
                    addHeader("Content-Security-Policy", "default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; connect-src 'self'; base-uri 'none'; frame-ancestors 'none'; form-action 'none'")
                }
            session.uri == "/file" -> file(session)
            else -> reply(Response.Status.NOT_FOUND)
        }
        response.addHeader("Cache-Control", "no-store")
        response.addHeader("Referrer-Policy", "no-referrer")
        response.addHeader("X-Content-Type-Options", "nosniff")
        response.closeConnection(true)
        return response
    }

    private fun file(session: IHTTPSession): Response {
        val supplied = session.headers[TOKEN_HEADER] ?: return reply(Response.Status.FORBIDDEN)
        if (!MessageDigest.isEqual(token.toByteArray(Charsets.UTF_8), supplied.toByteArray(Charsets.UTF_8))) {
            return reply(Response.Status.FORBIDDEN)
        }
        if (claimed.get()) return reply(Response.Status.GONE)
        if (download != null && session.method == Method.GET) {
            if (!claimed.compareAndSet(false, true)) return reply(Response.Status.GONE)
            // Do not close the QR session while the file is still being streamed.
            val stream = object : ByteArrayInputStream(download) {
                private val notified = AtomicBoolean()
                override fun close() {
                    super.close()
                    if (available() == 0 && notified.compareAndSet(false, true)) onDownload()
                }
            }
            return newFixedLengthResponse(Response.Status.OK, "application/json", stream, download.size.toLong()).apply {
                addHeader("Content-Disposition", "attachment; filename=\"nuvio-usenet.json\"")
            }
        }
        if (download != null || session.method != Method.POST) return reply(Response.Status.METHOD_NOT_ALLOWED)
        if (session.headers["content-type"] != "application/octet-stream" || "transfer-encoding" in session.headers) {
            return reply(Response.Status.BAD_REQUEST)
        }
        val rawLength = session.headers["content-length"] ?: return reply(Response.Status.BAD_REQUEST)
        val length = rawLength.takeIf { it.isNotEmpty() && it.all { c -> c in '0'..'9' } }
            ?.toIntOrNull()?.takeIf { it in 1..MAX_BYTES } ?: return reply(Response.Status.BAD_REQUEST)
        val data = ByteArray(length)
        var offset = 0
        try {
            while (offset < length) {
                val count = session.inputStream.read(data, offset, length - offset)
                if (count <= 0) return reply(Response.Status.BAD_REQUEST)
                offset += count
            }
        } catch (_: IOException) {
            return reply(Response.Status.BAD_REQUEST)
        }
        if (!claimed.compareAndSet(false, true)) return reply(Response.Status.GONE)
        // The caller schedules its shutdown instead of closing the socket from this callback.
        onUpload(data)
        return reply(Response.Status.OK)
    }

    private fun reply(status: Response.Status) = newFixedLengthResponse(status, "text/plain; charset=utf-8", "")

    private fun page(): String {
        fun label(id: Int) = text(id).replace("&", "&amp;").replace("<", "&lt;")
            .replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;")
        val exporting = download != null
        val title = label(if (exporting) R.string.usenet_backup_phone_download else R.string.usenet_backup_phone_upload)
        val body = label(if (exporting) R.string.usenet_backup_phone_download_help else R.string.usenet_backup_phone_upload_help)
        val fileLabel = label(R.string.usenet_backup_phone_file)
        val done = label(if (exporting) R.string.usenet_backup_phone_download_done else R.string.usenet_backup_phone_upload_done)
        val failed = label(R.string.usenet_backup_phone_failed)
        val size = label(R.string.usenet_backup_phone_size)
        return """
            <!doctype html>
            <html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
            <title>$title</title>
            <style>
            :root { color-scheme: dark; font: 1rem/1.5 system-ui,sans-serif; background:#101112; color:#f6f7f8 }
            * { box-sizing:border-box } body { margin:0; padding:2rem 1rem }
            main { max-width:32rem; margin:auto; padding:1.75rem; background:#1b1e22; border:1px solid #3f4852; border-radius:1.25rem }
            header { color:#a5dbff; font-weight:750; letter-spacing:.06em } h1 { margin:.7rem 0 .4rem; line-height:1.17 }
            p { margin:0 0 1.2rem; color:#c6cdd6 } input { display:block; margin:.4rem 0 1.1rem; width:100%; font:inherit }
            button { width:100%; padding:.8rem; border:0; border-radius:.75rem; background:#b9e3ff; color:#111b23; font:inherit; font-weight:700 }
            button:disabled { opacity:.5 } #status { margin:1rem 0 0 } #status:empty { display:none }
            </style></head>
            <body><main>
            <header>NuvioTV · Usenet</header>
            <h1>$title</h1><p>$body</p>
            ${if (exporting) "" else """<label for="backup">$fileLabel</label><input id="backup" type="file" accept=".json,application/json">"""}
            <button type="button" id="transfer">$title</button>
            <p id="status" role="status" aria-live="polite"></p>
            <template id="done">$done</template><template id="failed">$failed</template><template id="size">$size</template>
            </main>
            <script>
            const button = document.getElementById('transfer');
            const status = document.getElementById('status');
            const input = document.getElementById('backup');
            const token = location.hash.slice(1);
            function inform(id) { status.textContent = document.getElementById(id).content.textContent; }
            if (token.length !== 48 || /[^0-9a-f]/.test(token)) { button.disabled = true; inform('failed'); }
            button.addEventListener('click', async () => {
                const file = input && input.files[0];
                if (input && (!file || file.size < 1 || file.size > $MAX_BYTES)) { inform('size'); return; }
                button.disabled = true;
                try {
                    const headers = { '$TOKEN_HEADER': token };
                    if (input) headers['Content-Type'] = 'application/octet-stream';
                    const response = await fetch('/file', { method: input ? 'POST' : 'GET', headers, body: file || undefined });
                    if (!response.ok) throw new Error();
                    if (!input) {
                        const url = URL.createObjectURL(await response.blob());
                        const link = document.createElement('a');
                        link.href = url; link.download = 'nuvio-usenet.json';
                        document.body.append(link); link.click(); link.remove();
                        setTimeout(() => URL.revokeObjectURL(url), 30000);
                    }
                    inform('done');
                } catch (_) { inform('failed'); button.disabled = false; }
            });
            </script></body></html>
        """.trimIndent()
    }

    private companion object {
        const val TOKEN_HEADER = "x-nuvio-backup-token"
        const val MAX_BYTES = 768 * 1024
    }
}
