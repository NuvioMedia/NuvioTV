package com.nuvio.tv.core.usenet

import com.squareup.moshi.JsonReader
import java.io.ByteArrayOutputStream
import java.io.InputStream
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import okio.Buffer

/**
 * Portable Usenet files, not a preferences dump. Both formats use explicit allowlists so an
 * account field added to either storage model cannot silently start appearing in a backup.
 * The encrypted format is the only one that can change source endpoints or credentials.
 */
internal object UsenetBackup {
    const val MAX_FILE_BYTES = 768 * 1024
    private const val FORMAT = "nuvio.usenet"
    private const val VERSION = 1
    private val json = Json { encodeDefaults = true }
    private val playbackKeys = setOf(
        "profile", "readAhead", "maxConnections", "prewarmOnLaunch", "fastMkvStartup", "fastNzbFetch",
        "prefetchResults", "cacheNzb", "allowPrivateNetwork", "holeFilling", "maxMissingArticles",
        "maxConsecutiveMissing", "fallbackEnabled", "fallbackMaxAttempts"
    )
    private val searchKeys = setOf(
        "sort", "ranking", "minResolution", "maxSizeGb", "maxAgeDays", "maxResults", "indexerResultsLimit",
        "excludeLowQuality", "excludeFullDisc", "indexerFallback", "hideDuplicates", "showReleaseNames",
        "useStreamFormatter", "availableFirst", "progressiveResults", "preferredAudioLanguage",
        "preferredSubtitleLanguage", "audioLanguageFilters", "subtitleLanguageFilters", "categoryFilters",
        "sortPriority", "smallestFirst", "oldestFirst"
    )
    private val protectedPlaybackKeys = playbackKeys + setOf("searchUserAgent", "downloadUserAgent")
    private val protectedSearchKeys = searchKeys + setOf(
        "enabled", "providers", "indexers", "addonNameFormat", "customAddonName"
    )

    @Serializable
    private class File(val format: String, val version: Int, val settings: Settings?, val encrypted: String?)

    @Serializable
    private class Settings(val playback: JsonObject, val search: JsonObject)

    /** No data-class toString: the original and proposed values may contain credentials. */
    class Plan internal constructor(
        val includesCredentials: Boolean,
        val previousPlayback: UsenetConfiguration,
        val previousSources: UsenetSourceConfiguration,
        val playback: UsenetConfiguration,
        val sources: UsenetSourceConfiguration,
        val needsActivation: Boolean
    ) {
        /** An encrypted backup may also be used for a settings-only restore. */
        fun settingsOnly(): Plan = if (includesCredentials) {
            plan(false, playback, sources, previousPlayback, previousSources)
        } else this
    }

    fun export(playback: UsenetConfiguration, sources: UsenetSourceConfiguration, passphrase: CharArray?): ByteArray {
        val full = passphrase != null
        // Never put an endpoint, URL, provider name, header override or even an indexer ID in
        // a settings-only document. Addon URLs and consent do not travel in either format.
        val profile = if (full) sources else sources.copy(
            providers = emptyList(),
            indexers = emptyList(),
            categoryFilters = sources.categoryFilters - UsenetCriterion.INDEXER
        )
        validate(profile)
        val settings = Settings(
            JsonObject(json.encodeToJsonElement(playback.validated()).jsonObject.filterKeys {
                it in if (full) protectedPlaybackKeys else playbackKeys
            }),
            JsonObject(json.encodeToJsonElement(profile).jsonObject.filterKeys {
                it in if (full) protectedSearchKeys else searchKeys
            })
        )
        val plain = json.encodeToString(settings).encodeToByteArray()
        val file = try {
            require(plain.size <= UsenetBackupCipher.MAX_PLAINTEXT_BYTES)
            if (passphrase == null) File(FORMAT, VERSION, settings, null)
            else File(FORMAT, VERSION, null, UsenetBackupCipher.encrypt(plain, passphrase))
        } finally {
            plain.fill(0)
        }
        return json.encodeToString(file).encodeToByteArray().also { require(it.size <= MAX_FILE_BYTES) }
    }

    /** Do not trust the provider's reported file length, or buffer an unbounded stream. */
    fun read(input: InputStream): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            require(count > 0 && output.size() + count <= MAX_FILE_BYTES)
            output.write(buffer, 0, count)
        }
        return output.toByteArray()
    }

    fun isEncrypted(bytes: ByteArray): Boolean = parse(bytes).encrypted != null

    /** Validate and preview a replacement against a fixed destination before any writes. */
    fun prepare(
        bytes: ByteArray,
        passphrase: CharArray?,
        currentPlayback: UsenetConfiguration,
        currentSources: UsenetSourceConfiguration
    ): Plan {
        val file = parse(bytes)
        val full = file.encrypted != null
        require(full == (passphrase != null))
        val settings = file.settings ?: run {
            val plain = UsenetBackupCipher.decrypt(requireNotNull(file.encrypted), requireNotNull(passphrase))
            try {
                json.decodeFromString<Settings>(strictJson(plain))
            } finally {
                plain.fill(0)
            }
        }
        require(settings.playback.keys == if (full) protectedPlaybackKeys else playbackKeys)
        require(settings.search.keys == if (full) protectedSearchKeys else searchKeys)
        val tuning = json.decodeFromJsonElement<UsenetConfiguration>(settings.playback)
        val incoming = json.decodeFromJsonElement<UsenetSourceConfiguration>(settings.search)
        require(full || UsenetCriterion.INDEXER !in incoming.categoryFilters)
        // The JSON tree decoder also accepts some quoted numbers and defaulted missing fields.
        // Require the exact v1 shapes and primitive types, including nested source records.
        val encodedTuning = json.encodeToJsonElement(tuning).jsonObject
        val encodedSources = json.encodeToJsonElement(incoming).jsonObject
        require(settings.playback.all { (key, value) -> encodedTuning[key] == value })
        require(settings.search.all { (key, value) -> encodedSources[key] == value })
        return plan(full, tuning, incoming, currentPlayback, currentSources)
    }

    private fun plan(
        full: Boolean,
        tuning: UsenetConfiguration,
        incoming: UsenetSourceConfiguration,
        currentPlayback: UsenetConfiguration,
        currentSources: UsenetSourceConfiguration
    ): Plan {
        val playback = if (full) tuning else tuning.copy(
            searchUserAgent = currentPlayback.searchUserAgent,
            downloadUserAgent = currentPlayback.downloadUserAgent
        )
        val profile = if (full) incoming.copy(
            enabled = incoming.enabled && currentSources.firstUseAccepted
        ) else incoming.copy(
            enabled = currentSources.enabled,
            providers = currentSources.providers,
            indexers = currentSources.indexers,
            addonNameFormat = currentSources.addonNameFormat,
            customAddonName = currentSources.customAddonName,
            categoryFilters = (incoming.categoryFilters - UsenetCriterion.INDEXER) +
                currentSources.categoryFilters.filterKeys { it == UsenetCriterion.INDEXER }
        )
        val sources = profile.copy(
            firstUseAccepted = currentSources.firstUseAccepted,
            addonsAbove = currentSources.addonsAbove
        )
        validate(sources)
        return Plan(full, currentPlayback, currentSources, playback.validated(), sources,
            needsActivation = full && incoming.enabled && !currentSources.firstUseAccepted)
    }

    private fun validate(sources: UsenetSourceConfiguration) {
        sources.validate()
        require(sources.providers.all { it.id.isNotBlank() } && sources.indexers.all { it.id.isNotBlank() })
        require(sources.sortPriority?.let { it.size == it.distinct().size } != false)
        val filters = sources.categoryFilters + mapOf(
            UsenetCriterion.AUDIO_LANGUAGE to sources.audioRules,
            UsenetCriterion.SUBTITLE_LANGUAGE to sources.subtitleRules
        )
        filters.forEach { (key, rules) ->
            require(key.categorical)
            for (list in listOf(rules.required, rules.excluded, rules.included, rules.preferred)) {
                require(list.size <= 512 && list.distinct().size == list.size)
                require(list.all { it.isNotBlank() && it.length <= 256 && (key.choices.isEmpty() || it in key.choices) })
            }
        }
    }

    private fun parse(bytes: ByteArray): File {
        require(bytes.size in 1..MAX_FILE_BYTES)
        val document = json.parseToJsonElement(strictJson(bytes))
        val file = json.decodeFromJsonElement<File>(document)
        require(json.encodeToJsonElement(file) == document)
        require(file.format == FORMAT && file.version == VERSION)
        require((file.settings != null) xor (file.encrypted != null))
        return file
    }

    // Reject ambiguous duplicate keys and excessive nesting before constructing a JSON tree.
    private fun strictJson(bytes: ByteArray): String {
        val reader = JsonReader.of(Buffer().write(bytes))
        fun visit(depth: Int) {
            require(depth <= 32)
            when (reader.peek()) {
                JsonReader.Token.BEGIN_OBJECT -> {
                    reader.beginObject()
                    val keys = mutableSetOf<String>()
                    while (reader.hasNext()) {
                        require(keys.add(reader.nextName()))
                        visit(depth + 1)
                    }
                    reader.endObject()
                }
                JsonReader.Token.BEGIN_ARRAY -> {
                    reader.beginArray()
                    while (reader.hasNext()) visit(depth + 1)
                    reader.endArray()
                }
                else -> reader.skipValue()
            }
        }
        reader.use {
            visit(0)
            require(reader.peek() == JsonReader.Token.END_DOCUMENT)
        }
        return bytes.decodeToString(throwOnInvalidSequence = true)
    }
}
