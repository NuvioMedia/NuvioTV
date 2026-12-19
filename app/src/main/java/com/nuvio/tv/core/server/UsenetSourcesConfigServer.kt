package com.nuvio.tv.core.server

import com.nuvio.tv.R
import com.nuvio.tv.core.streams.StreamRankingPreset
import com.nuvio.tv.core.streams.StreamRankingPresets
import com.nuvio.tv.core.streams.StreamRankingSettings
import com.nuvio.tv.core.usenet.ProviderTestResult
import com.nuvio.tv.core.usenet.UsenetBackup
import com.nuvio.tv.core.usenet.UsenetCriterion
import com.nuvio.tv.core.usenet.options
import com.nuvio.tv.core.usenet.titleRes
import com.nuvio.tv.core.usenet.UsenetIndexer
import com.nuvio.tv.core.usenet.UsenetProvider
import com.nuvio.tv.core.usenet.UsenetSearchMode
import com.nuvio.tv.core.usenet.UsenetSourceConfiguration
import com.nuvio.tv.core.usenet.isValidUserAgent
import com.nuvio.tv.core.usenet.messageRes
import com.nuvio.tv.core.usenet.normalizeUsenetAddonNameFormat
import com.nuvio.tv.core.usenet.replaceOrAdd
import fi.iki.elonen.NanoHTTPD
import java.io.ByteArrayInputStream
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** What the phone page may do. Implemented by the Usenet settings while their QR code is shown. */
interface UsenetPhoneSetup {
    fun configuration(): UsenetSourceConfiguration?
    /** Applies [change] to the configuration saved on the TV; false when it could not be saved. [name] is shown on the TV. */
    fun save(name: String, change: (UsenetSourceConfiguration) -> UsenetSourceConfiguration): Boolean
    /** Null when the settings are invalid. */
    fun testProvider(provider: UsenetProvider): ProviderTestResult?
    fun testIndexer(indexer: UsenetIndexer): Boolean
}

/** Scoped to one live phone setup session. The controller handles TV approval and request expiry. */
internal interface UsenetPhoneBackups {
    fun requestExport(includeCredentials: Boolean): String?
    fun requestImport(file: ByteArray): String?
    fun status(requestId: String): UsenetPhoneBackupStatus?
    /** Atomically consumes the download, or returns null when no approved bytes are available. */
    fun download(requestId: String): ByteArray?
}

internal enum class UsenetPhoneBackupStatus(val wireName: String) {
    WAITING("waiting"), READY("ready"), IMPORTED("imported"), DOWNLOADED("downloaded"),
    CANCELED("canceled"), FAILED("failed")
}

/**
 * Lets a phone on the same network add or edit built-in Usenet sources. Every request needs the
 * random token from the QR code, so only someone who can see the TV screen gets in. Passwords and
 * API keys are never sent back to the phone; leaving one blank keeps the saved value.
 */
internal class UsenetSourcesConfigServer(
    private val setup: UsenetPhoneSetup,
    private val page: () -> String,
    private val text: (Int) -> String,
    private val logo: () -> ByteArray? = { null },
    port: Int = 8100,
    private val backups: UsenetPhoneBackups? = null
) : NanoHTTPD(port) {
    val token: String = ByteArray(16).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    override fun serve(session: IHTTPSession): Response {
        if (session.uri == BACKUP_PATH || session.uri.startsWith("$BACKUP_PATH/")) {
            return serveBackup(session).privatePhoneResponse().apply { closeConnection(true) }
        }
        // The page and logo hold no data; the page reads the token from the QR code's link.
        if (session.method == Method.GET && session.uri == "/") {
            return newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", page())
                .privatePhoneResponse()
                .apply {
                    // The linked editor is self-contained, including every transfer it starts.
                    addHeader("Content-Security-Policy", "default-src 'none'; script-src 'unsafe-inline'; " +
                        "style-src 'unsafe-inline'; img-src 'self' data:; connect-src 'self'; " +
                        "frame-ancestors 'none'; form-action 'none'; base-uri 'none'")
                }
        }
        if (session.method == Method.GET && session.uri == "/logo.png") return serveLogo()
        // Read the whole body before any answer: an unread body would corrupt the next request on this connection.
        val body = read(session) ?: return newFixedLengthResponse(Response.Status.BAD_REQUEST, MIME_PLAINTEXT, "Request too large")
            .apply { closeConnection(true) }
        if (!authorized(session)) {
            return error(Response.Status.FORBIDDEN, R.string.usenet_phone_link_expired).privatePhoneResponse()
        }
        return when {
            session.method == Method.GET && session.uri == "/api/sources" -> serveSources()
            session.method == Method.GET && session.uri == "/api/ranking" -> serveRanking()
            session.method == Method.POST && session.uri == "/api/ranking" -> saveRanking(body)
            session.method == Method.POST && session.uri == "/api/ranking/preview" -> previewRanking(body)
            session.method == Method.POST && session.uri == "/api/providers" -> saveProvider(body)
            session.method == Method.POST && session.uri == "/api/indexers" -> saveIndexer(body)
            session.method == Method.POST && session.uri == "/api/addon-name-format" -> saveAddonNameFormat(body)
            session.method == Method.POST && session.uri == "/api/providers/test" -> testProvider(body)
            session.method == Method.POST && session.uri == "/api/indexers/test" -> testIndexer(body)
            else -> newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "Not found")
        }.privatePhoneResponse()
    }

    private fun Response.privatePhoneResponse() = apply {
        addHeader("Cache-Control", "no-store")
        addHeader("Referrer-Policy", "no-referrer")
        addHeader("X-Content-Type-Options", "nosniff")
        addHeader("X-Frame-Options", "DENY")
    }

    private fun authorized(session: IHTTPSession): Boolean {
        val given = session.headers[TOKEN_HEADER] ?: return false
        return given.length == token.length &&
            MessageDigest.isEqual(given.toByteArray(Charsets.UTF_8), token.toByteArray(Charsets.UTF_8))
    }

    private fun serveBackup(session: IHTTPSession): Response {
        if (!authorized(session)) return backupReply(Response.Status.FORBIDDEN)
        val controller = backups ?: return backupReply(Response.Status.NOT_FOUND)
        val expected = when (session.uri) {
            "$BACKUP_PATH/export/settings", "$BACKUP_PATH/export/credentials", "$BACKUP_PATH/import" -> Method.POST
            "$BACKUP_PATH/status", "$BACKUP_PATH/download" -> Method.GET
            else -> return backupReply(Response.Status.NOT_FOUND)
        }
        if (session.method != expected) return backupReply(Response.Status.METHOD_NOT_ALLOWED).apply {
            addHeader("Allow", expected.name)
        }
        val headers = session.headers
        if ("transfer-encoding" in headers || "content-encoding" in headers) {
            return backupReply(Response.Status.BAD_REQUEST)
        }
        val rawLength = headers["content-length"]
        val length = if (rawLength == null) null else rawLength
            .takeIf { it.isNotEmpty() && it.all { c -> c in '0'..'9' } }?.toLongOrNull()
            ?: return backupReply(Response.Status.BAD_REQUEST)
        val uploading = session.uri == "$BACKUP_PATH/import"
        if (!uploading && length != null && length != 0L) return backupReply(Response.Status.BAD_REQUEST)

        return try {
            when (session.uri) {
                "$BACKUP_PATH/export/settings" -> backupAccepted(controller.requestExport(false))
                "$BACKUP_PATH/export/credentials" -> backupAccepted(controller.requestExport(true))
                "$BACKUP_PATH/import" -> {
                    if (headers["content-type"] != "application/octet-stream") {
                        return backupReply(Response.Status.UNSUPPORTED_MEDIA_TYPE)
                    }
                    if (length == null) return backupReply(Response.Status.LENGTH_REQUIRED)
                    if (length > UsenetBackup.MAX_FILE_BYTES) return backupReply(Response.Status.PAYLOAD_TOO_LARGE)
                    if (length == 0L) return backupReply(Response.Status.BAD_REQUEST)
                    val bytes = readBackupBytes(session, length.toInt()) ?: return backupReply(Response.Status.BAD_REQUEST)
                    backupAccepted(controller.requestImport(bytes))
                }
                else -> {
                    val id = headers[BACKUP_REQUEST_HEADER]?.takeIf(BACKUP_REQUEST_ID::matches)
                        ?: return backupReply(Response.Status.NOT_FOUND)
                    if (session.uri == "$BACKUP_PATH/status") {
                        val status = controller.status(id) ?: return backupReply(Response.Status.NOT_FOUND)
                        ok(json.encodeToString(BackupStatus(status.wireName)))
                    } else {
                        val bytes = controller.download(id) ?: return backupReply(Response.Status.NOT_FOUND)
                        if (bytes.size !in 1..UsenetBackup.MAX_FILE_BYTES) {
                            return backupReply(Response.Status.INTERNAL_ERROR)
                        }
                        newFixedLengthResponse(Response.Status.OK, "application/json", ByteArrayInputStream(bytes), bytes.size.toLong())
                            .apply { addHeader("Content-Disposition", "attachment; filename=\"nuvio-usenet.json\"") }
                    }
                }
            }
        } catch (_: Exception) {
            // Callback exceptions must not send opaque backup contents or details back to the phone.
            backupReply(Response.Status.INTERNAL_ERROR)
        }
    }

    private fun readBackupBytes(session: IHTTPSession, length: Int): ByteArray? {
        val bytes = ByteArray(length)
        var offset = 0
        try {
            while (offset < length) {
                val count = session.inputStream.read(bytes, offset, length - offset)
                if (count <= 0) return null
                offset += count
            }
        } catch (_: IOException) {
            return null
        }
        return bytes
    }

    private fun backupAccepted(id: String?): Response = when {
        id == null -> backupReply(Response.Status.CONFLICT)
        !BACKUP_REQUEST_ID.matches(id) -> backupReply(Response.Status.INTERNAL_ERROR)
        else -> newFixedLengthResponse(Response.Status.ACCEPTED, JSON, json.encodeToString(BackupAccepted(id)))
    }

    private fun backupReply(status: Response.Status) = newFixedLengthResponse(status, MIME_PLAINTEXT, "")

    @Serializable private data class BackupAccepted(val requestId: String)
    @Serializable private data class BackupStatus(val status: String)

    private fun serveLogo(): Response {
        val bytes = logo() ?: return newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "Not found")
        return newFixedLengthResponse(Response.Status.OK, "image/png", ByteArrayInputStream(bytes), bytes.size.toLong())
    }

    private fun serveSources(): Response {
        val configuration = setup.configuration() ?: return error(Response.Status.CONFLICT, R.string.usenet_phone_unavailable)
        return ok(json.encodeToString(PhoneSources(
            providers = configuration.providers.map { PhoneProvider.of(it) },
            indexers = configuration.indexers.map { PhoneIndexer.of(it) },
            addonNameFormat = configuration.addonNameFormat,
            customAddonName = configuration.customAddonName
        )))
    }

    private fun serveRanking(): Response {
        val configuration = setup.configuration() ?: return error(Response.Status.CONFLICT, R.string.usenet_phone_unavailable)
        val presets = listOf(
            Triple(StreamRankingPreset.ORIGINAL, R.string.usenet_ranking_original, R.string.usenet_ranking_original_desc),
            Triple(StreamRankingPreset.BALANCED, R.string.usenet_ranking_balanced, R.string.usenet_ranking_balanced_desc),
            Triple(StreamRankingPreset.BEST_QUALITY, R.string.usenet_ranking_best, R.string.usenet_ranking_best_desc),
            Triple(StreamRankingPreset.SMALLER_FILES, R.string.usenet_ranking_smaller, R.string.usenet_ranking_smaller_desc),
            Triple(StreamRankingPreset.HD_SDR, R.string.usenet_ranking_hd_sdr, R.string.usenet_ranking_hd_sdr_desc)
        ).map { (id, name, description) -> PhoneRankingPreset(id, text(name), text(description),
            if (id == StreamRankingPreset.ORIGINAL) UsenetRankingPhone.original(configuration.sort) else StreamRankingPresets.profile(id)) }
        val languages = listOf(PhoneRankingLanguage("", text(R.string.usenet_ranking_any_language))) +
            StreamRankingPresets.languages.map { code -> PhoneRankingLanguage(code, when (code) {
                "multi" -> text(R.string.usenet_ranking_multi_audio)
                "dual" -> text(R.string.usenet_ranking_dual_audio)
                else -> java.util.Locale.forLanguageTag(code).getDisplayLanguage(java.util.Locale.getDefault())
            }) }
        return ok(json.encodeToString(PhoneRanking(configuration.ranking,
            configuration.ranking.profile() ?: UsenetRankingPhone.original(configuration.sort), presets, languages,
            PhoneFilterSettings.from(configuration), UsenetCriterion.entries.map {
                PhoneFilterCategory(it, text(it.titleRes), it.options(configuration, text))
            })))
    }

    private fun saveRanking(body: String): Response {
        if (setup.configuration() == null) return error(Response.Status.CONFLICT, R.string.usenet_phone_unavailable)
        val input = parse<StreamRankingSettings>(body) ?: return error(Response.Status.BAD_REQUEST, R.string.usenet_ranking_invalid)
        val edit = parse<PhoneFilterEdit>(body) ?: return error(Response.Status.BAD_REQUEST, R.string.usenet_ranking_invalid)
        val saved = try {
            input.validate()
            setup.save(text(R.string.usenet_ranking_title)) { current ->
                (edit.filters?.applyTo(current) ?: current).copy(ranking = input)
            }
        } catch (e: IllegalArgumentException) { return invalidRanking(e) }
        return if (saved) ok(json.encodeToString(Saved("ranking", text(R.string.usenet_phone_saved))))
        else error(Response.Status.CONFLICT, R.string.usenet_phone_unavailable)
    }

    private fun previewRanking(body: String): Response {
        val input = parse<RankingPreviewRequest>(body) ?: return error(Response.Status.BAD_REQUEST, R.string.usenet_ranking_invalid)
        val configuration = setup.configuration() ?: return error(Response.Status.CONFLICT, R.string.usenet_phone_unavailable)
        return try {
            ok(json.encodeToString(UsenetRankingPhone.preview(input, configuration)))
        } catch (e: IllegalArgumentException) { invalidRanking(e) }
    }

    private fun invalidRanking(error: IllegalArgumentException) = newFixedLengthResponse(Response.Status.BAD_REQUEST, JSON,
        json.encodeToString(Failure(error.message ?: text(R.string.usenet_ranking_invalid))))

    private fun saveProvider(body: String): Response {
        val input = parse<PhoneProvider>(body) ?: return error(Response.Status.BAD_REQUEST, R.string.usenet_provider_invalid)
        val configuration = setup.configuration() ?: return error(Response.Status.CONFLICT, R.string.usenet_phone_unavailable)
        val provider = input.merge(configuration.providers.find { it.id == input.id })
            ?: return error(Response.Status.BAD_REQUEST, R.string.usenet_phone_secret_needed)
        if (runCatching { provider.validate() }.isFailure) return error(Response.Status.BAD_REQUEST, R.string.usenet_provider_invalid)
        val saved = setup.save(provider.name) { it.copy(providers = it.providers.replaceOrAdd(provider) { p -> p.id }) }
        return if (saved) ok(json.encodeToString(Saved(provider.id, text(R.string.usenet_phone_saved))))
        else error(Response.Status.CONFLICT, R.string.usenet_phone_unavailable)
    }

    private fun saveIndexer(body: String): Response {
        val input = parse<PhoneIndexer>(body) ?: return error(Response.Status.BAD_REQUEST, R.string.usenet_indexer_invalid)
        val configuration = setup.configuration() ?: return error(Response.Status.CONFLICT, R.string.usenet_phone_unavailable)
        val indexer = input.merge(configuration.indexers.find { it.id == input.id })
            ?: return error(Response.Status.BAD_REQUEST, R.string.usenet_phone_secret_needed)
        invalidIndexer(indexer)?.let { return error(Response.Status.BAD_REQUEST, it) }
        val saved = setup.save(indexer.name) { it.copy(indexers = it.indexers.replaceOrAdd(indexer) { i -> i.id }) }
        return if (saved) ok(json.encodeToString(Saved(indexer.id, text(R.string.usenet_phone_saved))))
        else error(Response.Status.CONFLICT, R.string.usenet_phone_unavailable)
    }

    private fun testProvider(body: String): Response {
        val input = parse<PhoneProvider>(body) ?: return error(Response.Status.BAD_REQUEST, R.string.usenet_provider_invalid)
        val configuration = setup.configuration() ?: return error(Response.Status.CONFLICT, R.string.usenet_phone_unavailable)
        val provider = input.merge(configuration.providers.find { it.id == input.id })
            ?: return error(Response.Status.BAD_REQUEST, R.string.usenet_phone_secret_needed)
        val result = setup.testProvider(provider) ?: return error(Response.Status.BAD_REQUEST, R.string.usenet_provider_invalid)
        val anonymous = provider.username.isEmpty() && provider.password.isEmpty()
        return ok(json.encodeToString(Tested(result == ProviderTestResult.SUCCESS, text(result.messageRes(anonymous)))))
    }

    private fun saveAddonNameFormat(body: String): Response {
        val input = parse<AddonNameFormatUpdate>(body)
            ?: return error(Response.Status.BAD_REQUEST, R.string.usenet_phone_format_invalid)
        val format = normalizeUsenetAddonNameFormat(input.addonNameFormat)
        val name = input.customAddonName?.trim()
        val label = text(if (name == null) R.string.usenet_addon_name_format else R.string.usenet_phone_formatter)
        val saved = setup.save(label) {
            it.copy(addonNameFormat = format, customAddonName = name ?: it.customAddonName)
        }
        return if (saved) ok(json.encodeToString(SavedAddonNameFormat(format, name, text(R.string.usenet_phone_saved))))
        else error(Response.Status.CONFLICT, R.string.usenet_phone_unavailable)
    }

    private fun testIndexer(body: String): Response {
        val input = parse<PhoneIndexer>(body) ?: return error(Response.Status.BAD_REQUEST, R.string.usenet_indexer_invalid)
        val configuration = setup.configuration() ?: return error(Response.Status.CONFLICT, R.string.usenet_phone_unavailable)
        val indexer = input.merge(configuration.indexers.find { it.id == input.id })
            ?: return error(Response.Status.BAD_REQUEST, R.string.usenet_phone_secret_needed)
        invalidIndexer(indexer)?.let { return error(Response.Status.BAD_REQUEST, it) }
        val success = setup.testIndexer(indexer)
        return ok(json.encodeToString(Tested(success, text(if (success) R.string.usenet_test_success else R.string.usenet_test_failed))))
    }

    /** The message for what [indexer] gets wrong, or null when it is valid. */
    private fun invalidIndexer(indexer: UsenetIndexer): Int? = when {
        runCatching { indexer.validate() }.isSuccess -> null
        !UsenetIndexer.isValidCategories(indexer.movieCategories) || !UsenetIndexer.isValidCategories(indexer.tvCategories) ->
            R.string.usenet_indexer_categories_invalid
        !isValidUserAgent(indexer.searchUserAgent) || !isValidUserAgent(indexer.downloadUserAgent) -> R.string.usenet_user_agent_invalid
        else -> R.string.usenet_indexer_invalid
    }

    private inline fun <reified T> parse(body: String): T? = runCatching { json.decodeFromString<T>(body) }.getOrNull()

    /** Null when the body is too large to read. */
    private fun read(session: IHTTPSession): String? {
        val length = session.headers["content-length"]?.toIntOrNull() ?: return ""
        if (length !in 0..(if (session.uri.startsWith("/api/ranking")) MAX_RANKING_BODY else MAX_BODY)) return null
        val buffer = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val read = session.inputStream.read(buffer, offset, length - offset)
            if (read <= 0) break
            offset += read
        }
        return String(buffer, 0, offset, Charsets.UTF_8)
    }

    private fun ok(body: String) = newFixedLengthResponse(Response.Status.OK, JSON, body)

    private fun error(status: Response.Status, message: Int) =
        newFixedLengthResponse(status, JSON, json.encodeToString(Failure(text(message))))

    @Serializable private data class Saved(val id: String, val message: String)
    @Serializable private data class AddonNameFormatUpdate(val addonNameFormat: String, val customAddonName: String? = null)
    @Serializable private data class SavedAddonNameFormat(val addonNameFormat: String, val customAddonName: String?, val message: String)
    @Serializable private data class Tested(val ok: Boolean, val message: String)
    @Serializable private data class Failure(val error: String)

    companion object {
        const val TOKEN_HEADER = "x-setup-token"
        const val BACKUP_REQUEST_HEADER = "x-backup-request"
        private const val BACKUP_PATH = "/api/backup"
        private val BACKUP_REQUEST_ID = Regex("[0-9a-f]{32}")
        const val ADD_PARAM = "a"
        const val ADD_PROVIDER = "provider"
        const val ADD_INDEXER = "indexer"
        const val OPEN_RANKING = "ranking"
        private const val JSON = "application/json; charset=utf-8"
        private const val MAX_BODY = 16 * 1024
        private const val MAX_RANKING_BODY = 64 * 1024

        fun startOnAvailablePort(
            setup: UsenetPhoneSetup,
            page: () -> String,
            text: (Int) -> String,
            logo: () -> ByteArray? = { null },
            startPort: Int = 8100,
            maxAttempts: Int = 10,
            backups: UsenetPhoneBackups? = null
        ): UsenetSourcesConfigServer? {
            for (port in startPort until startPort + maxAttempts) {
                try {
                    return UsenetSourcesConfigServer(setup, page, text, logo, port, backups).apply { start(SOCKET_READ_TIMEOUT, false) }
                } catch (_: Exception) {
                    // Port in use, try the next one.
                }
            }
            return null
        }
    }
}

@Serializable
internal data class PhoneSources(
    val providers: List<PhoneProvider>,
    val indexers: List<PhoneIndexer>,
    val addonNameFormat: String,
    val customAddonName: String
)

/** A provider as the phone sees it: the password is only ever sent from the phone, never to it. */
@Serializable
internal data class PhoneProvider(
    val id: String? = null,
    val name: String = "",
    val host: String = "",
    val port: Int = 563,
    val tls: Boolean = true,
    val username: String = "",
    val password: String = "",
    val hasPassword: Boolean = false,
    val connections: Int = 20,
    val priority: Int = 1,
    val enabled: Boolean = true
) {
    /**
     * Edits [existing] when the phone edited a saved provider, so its id and enabled state are kept.
     * A blank password keeps the saved one only for the server it was saved for, so it is never sent
     * to another host. Null when the host, port, TLS setting or username changed and it is needed again.
     */
    fun merge(existing: UsenetProvider?): UsenetProvider? {
        val edited = (existing ?: UsenetProvider()).copy(name = name.trim(), host = host.trim(), port = port, tls = tls,
            username = username, password = password, connections = connections, priority = priority)
        if (password.isNotEmpty() || existing == null || existing.password.isEmpty()) return edited
        val sameServer = edited.host == existing.host && edited.port == existing.port && edited.tls == existing.tls &&
            edited.username == existing.username
        return if (sameServer) edited.copy(password = existing.password) else null
    }

    companion object {
        fun of(provider: UsenetProvider) = PhoneProvider(provider.id, provider.name, provider.host, provider.port,
            provider.tls, provider.username, hasPassword = provider.password.isNotEmpty(),
            connections = provider.connections, priority = provider.priority, enabled = provider.enabled)
    }
}

/** An indexer as the phone sees it: the API key is only ever sent from the phone, never to it. */
@Serializable
internal data class PhoneIndexer(
    val id: String? = null,
    val name: String = "",
    val apiUrl: String = "",
    val apiPath: String = "",
    val apiKey: String = "",
    val hasKey: Boolean = false,
    val priority: Int = 1,
    val enabled: Boolean = true,
    /** Shown in the list only: the URL with its API path. */
    val endpoint: String = "",
    /** Missing preserves an existing choice; -1 selects the global default, zero means unlimited. */
    val fetchResultsLimit: Int? = null,
    val searchMode: UsenetSearchMode? = null,
    val strictTitleMatching: Boolean? = null,
    val rejectConflictingIds: Boolean? = null,
    /** Missing preserves an existing value; blank uses the global setting. */
    val searchUserAgent: String? = null,
    val downloadUserAgent: String? = null,
    /** Missing preserves an existing value; blank searches the default category. */
    val movieCategories: String? = null,
    val tvCategories: String? = null,
    /** Missing preserves an existing choice; -1 selects the default timeout. */
    val timeoutSeconds: Int? = null
) {
    /**
     * Edits [existing] like [PhoneProvider.merge]. The phone gets the URL without its query, which can
     * hold keys; the same URL coming back keeps the saved one. A blank API key keeps the saved one
     * only for the same endpoint; null when the endpoint changed and the key is needed again.
     */
    fun merge(existing: UsenetIndexer?): UsenetIndexer? {
        val url = apiUrl.trim().let { if (existing != null && it == withoutQuery(existing.apiUrl)) existing.apiUrl else it }
        val edited = (existing ?: UsenetIndexer()).copy(name = name.trim(), apiUrl = url, apiPath = apiPath.trim(),
            apiKey = apiKey.trim(), priority = priority, searchMode = searchMode ?: existing?.searchMode ?: UsenetSearchMode.AUTO,
            rejectConflictingIds = rejectConflictingIds ?: existing?.rejectConflictingIds ?: true,
            strictTitleMatching = strictTitleMatching ?: existing?.strictTitleMatching ?: false,
            fetchResultsLimit = when (fetchResultsLimit) {
                null -> existing?.fetchResultsLimit
                -1 -> null
                else -> fetchResultsLimit
            },
            searchUserAgent = searchUserAgent?.trim() ?: existing?.searchUserAgent.orEmpty(),
            downloadUserAgent = downloadUserAgent?.trim() ?: existing?.downloadUserAgent.orEmpty(),
            movieCategories = movieCategories?.let(UsenetIndexer::normalizedCategories) ?: existing?.movieCategories.orEmpty(),
            tvCategories = tvCategories?.let(UsenetIndexer::normalizedCategories) ?: existing?.tvCategories.orEmpty(),
            timeoutSeconds = when (timeoutSeconds) {
                null -> existing?.timeoutSeconds
                -1 -> null
                else -> timeoutSeconds
            })
        if (edited.apiKey.isNotEmpty() || existing == null || existing.apiKey.isEmpty()) return edited
        return if (edited.endpoint == existing.endpoint) edited.copy(apiKey = existing.apiKey) else null
    }

    companion object {
        fun of(indexer: UsenetIndexer) = PhoneIndexer(indexer.id, indexer.name, withoutQuery(indexer.apiUrl),
            indexer.apiPath, hasKey = indexer.apiKey.isNotEmpty(), priority = indexer.priority,
            enabled = indexer.enabled, searchMode = indexer.searchMode, strictTitleMatching = indexer.strictTitleMatching,
            rejectConflictingIds = indexer.rejectConflictingIds,
            endpoint = withoutQuery(indexer.endpoint), fetchResultsLimit = indexer.fetchResultsLimit ?: -1,
            searchUserAgent = indexer.searchUserAgent, downloadUserAgent = indexer.downloadUserAgent,
            movieCategories = indexer.movieCategories, tvCategories = indexer.tvCategories,
            timeoutSeconds = indexer.timeoutSeconds ?: -1)

        private fun withoutQuery(url: String) = url.substringBefore('?')
    }
}
