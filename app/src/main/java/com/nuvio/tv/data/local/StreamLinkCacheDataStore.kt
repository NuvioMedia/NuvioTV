package com.nuvio.tv.data.local

import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.nuvio.tv.core.profile.ProfileManager
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

data class CachedStreamLink(
    val url: String,
    val streamName: String,
    val headers: Map<String, String>,
    val cachedAtMs: Long,
    val filename: String? = null,
    val videoHash: String? = null,
    val videoSize: Long? = null,
    val infoHash: String? = null,
    val fileIdx: Int? = null,
    val sources: List<String>? = null,
    val bingeGroup: String? = null,
    val contentLanguage: String? = null,
    val year: String? = null,
    /** A built-in Usenet release: opened again from its NZB, with its title and post time. */
    val nzbUrl: String? = null,
    val releaseTitle: String? = null,
    val publishedAt: Long? = null,
    val audioDelayMs: Int? = null,
    val audioDelayLanguage: String? = null,
    val clearKeys: String? = null,
    val addonName: String? = null,
    val addonLogo: String? = null,
    val streamDescription: String? = null,
    /** The season and episode the Usenet release was searched by, when the episode's own numbering differs. */
    val usenetSeason: Int? = null,
    val usenetEpisode: Int? = null
)

@Singleton
class StreamLinkCacheDataStore @Inject constructor(
    private val factory: ProfileDataStoreFactory,
    private val profileManager: ProfileManager
) {
    companion object {
        private const val FEATURE = "stream_link_cache"
        private const val PREF_PREFIX = "stream_link_"
    }

    private fun store(profileId: Int = profileManager.activeProfileId.value) =
        factory.get(profileId, FEATURE)

    suspend fun save(
        contentKey: String,
        url: String,
        streamName: String,
        headers: Map<String, String>?,
        filename: String? = null,
        videoHash: String? = null,
        videoSize: Long? = null,
        infoHash: String? = null,
        fileIdx: Int? = null,
        sources: List<String>? = null,
        bingeGroup: String? = null,
        contentLanguage: String? = null,
        year: String? = null,
        nzbUrl: String? = null,
        releaseTitle: String? = null,
        publishedAt: Long? = null,
        audioDelayMs: Int? = null,
        audioDelayLanguage: String? = null,
        clearKeys: String? = null,
        addonName: String? = null,
        addonLogo: String? = null,
        streamDescription: String? = null,
        usenetSeason: Int? = null,
        usenetEpisode: Int? = null
    ) {
        // Loopback Usenet capabilities expire with the playback process; the release is kept instead.
        if (com.nuvio.tv.core.usenet.UsenetSidecar.isSessionUrl(url)) return
        val payload = JSONObject().apply {
            nzbUrl?.let { put("nzbUrl", it) }
            releaseTitle?.let { put("releaseTitle", it) }
            publishedAt?.let { put("publishedAt", it) }
            put("url", url)
            put("streamName", streamName)
            put("cachedAtMs", System.currentTimeMillis())
            put("headers", JSONObject(headers ?: emptyMap<String, String>()))
            put("filename", filename)
            put("videoHash", videoHash)
            videoSize?.let { put("videoSize", it) }
            infoHash?.let { put("infoHash", it) }
            fileIdx?.let { put("fileIdx", it) }
            sources?.let { put("sources", JSONArray(it)) }
            bingeGroup?.let { put("bingeGroup", it) }
            contentLanguage?.let { put("contentLanguage", it) }
            year?.let { put("year", it) }
            audioDelayMs?.let { put("audioDelayMs", it) }
            audioDelayLanguage?.let { put("audioDelayLanguage", it) }
            clearKeys?.let { put("clearKeys", it) }
            addonName?.let { put("addonName", it) }
            addonLogo?.let { put("addonLogo", it) }
            streamDescription?.let { put("streamDescription", it) }
            usenetSeason?.let { put("usenetSeason", it) }
            usenetEpisode?.let { put("usenetEpisode", it) }
        }.toString()

        store().edit { prefs ->
            prefs[cachePrefKey(contentKey)] = payload
        }
    }

    suspend fun remove(contentKey: String) {
        store().edit { prefs ->
            prefs.remove(cachePrefKey(contentKey))
        }
    }

    suspend fun getValid(contentKey: String, maxAgeMs: Long): CachedStreamLink? {
        if (maxAgeMs <= 0L) return null

        val key = cachePrefKey(contentKey)
        val raw = store().data.first()[key] ?: return null

        val parsed = runCatching {
            val json = JSONObject(raw)
            val cachedAtMs = json.optLong("cachedAtMs", 0L)
            if (cachedAtMs <= 0L) return@runCatching null

            val headersJson = json.optJSONObject("headers")
            val headers = buildMap {
                headersJson?.keys()?.forEach { headerKey ->
                    put(headerKey, headersJson.optString(headerKey, ""))
                }
            }.filterValues { it.isNotEmpty() }

            val url = json.optString("url", "")
            val streamName = json.optString("streamName", "")
            val infoHash = json.optString("infoHash", "").ifBlank { null }
            val nzbUrl = json.optString("nzbUrl", "").ifBlank { null }
            // Accept entry if it has either a real URL (HTTP stream), an infoHash (torrent
            // stream) or an NZB (Usenet release); the last two are opened again on each playback.
            if (streamName.isBlank() || (url.isBlank() && infoHash == null && nzbUrl == null)) return@runCatching null

            val sourcesJson = json.optJSONArray("sources")
            val sources = sourcesJson?.let { arr ->
                (0 until arr.length()).mapNotNull { i ->
                    arr.optString(i).takeIf { it.isNotEmpty() }
                }
            }?.takeIf { it.isNotEmpty() }

            CachedStreamLink(
                url = url,
                streamName = streamName,
                headers = headers,
                cachedAtMs = cachedAtMs,
                filename = json.optString("filename", "").ifBlank { null },
                videoHash = json.optString("videoHash", "").ifBlank { null },
                videoSize = json.optLong("videoSize", -1L).takeIf { it >= 0L },
                infoHash = infoHash,
                fileIdx = if (json.has("fileIdx")) json.optInt("fileIdx", -1).takeIf { it >= 0 } else null,
                sources = sources,
                bingeGroup = json.optString("bingeGroup", "").ifBlank { null },
                contentLanguage = json.optString("contentLanguage", "").ifBlank { null },
                year = json.optString("year", "").ifBlank { null },
                nzbUrl = nzbUrl,
                releaseTitle = json.optString("releaseTitle", "").ifBlank { null },
                publishedAt = json.optLong("publishedAt", 0L).takeIf { it > 0L },
                audioDelayMs = if (json.has("audioDelayMs")) json.optInt("audioDelayMs") else null,
                audioDelayLanguage = json.optString("audioDelayLanguage", "").ifBlank { null },
                clearKeys = json.optString("clearKeys", "").ifBlank { null },
                addonName = json.optString("addonName", "").ifBlank { null },
                addonLogo = json.optString("addonLogo", "").ifBlank { null },
                streamDescription = json.optString("streamDescription", "").ifBlank { null },
                usenetSeason = if (json.has("usenetSeason")) json.optInt("usenetSeason", -1).takeIf { it >= 0 } else null,
                usenetEpisode = if (json.has("usenetEpisode")) json.optInt("usenetEpisode", -1).takeIf { it >= 1 } else null
            )
        }.getOrNull()

        if (parsed == null) {
            store().edit { mutablePrefs ->
                mutablePrefs.remove(key)
            }
        }

        // Too old for this caller is not deleted: Continue Watching may still resume it.
        return parsed?.takeIf { System.currentTimeMillis() - it.cachedAtMs <= maxAgeMs }
    }

    /**
     * Rewrites the release links kept by earlier versions with [withoutKeys], which takes the
     * indexer API keys out of a link. Entries it leaves unchanged are not written again.
     */
    suspend fun rewriteNzbUrls(withoutKeys: (String) -> String) {
        val changed = store().data.first().asMap().mapNotNull { (key, value) ->
            val raw = (value as? String)?.takeIf { key.name.startsWith(PREF_PREFIX) && it.contains("\"nzbUrl\"") }
                ?: return@mapNotNull null
            runCatching {
                val json = JSONObject(raw)
                val kept = json.optString("nzbUrl", "").takeIf { it.isNotBlank() } ?: return@runCatching null
                val rewritten = withoutKeys(kept)
                if (rewritten == kept) null else kotlin.Pair(stringPreferencesKey(key.name), json.put("nzbUrl", rewritten).toString())
            }.getOrNull()
        }
        if (changed.isEmpty()) return
        store().edit { prefs ->
            // Only entries still as they were read: one saved meanwhile is already without its key.
            changed.forEach { (key, value) -> if (prefs[key] != null) prefs[key] = value }
        }
    }

    private fun cachePrefKey(contentKey: String): Preferences.Key<String> {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(contentKey.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        return stringPreferencesKey("$PREF_PREFIX$digest")
    }
}
