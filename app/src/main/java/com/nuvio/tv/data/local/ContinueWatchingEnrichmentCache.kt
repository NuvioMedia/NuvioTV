package com.nuvio.tv.data.local

import android.content.Context
import android.util.Log
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.domain.model.MDBListRatings
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

data class CachedNextUpItem(
    val contentId: String,
    val contentType: String,
    val name: String,
    val poster: String?,
    val backdrop: String?,
    val logo: String?,
    val videoId: String,
    val season: Int,
    val episode: Int,
    val episodeTitle: String?,
    val episodeDescription: String? = null,
    val thumbnail: String?,
    val released: String? = null,
    val hasAired: Boolean = true,
    val airDateLabel: String? = null,
    val lastWatched: Long,
    val imdbRating: Float? = null,
    val genres: List<String> = emptyList(),
    val releaseInfo: String? = null,
    val sortTimestamp: Long,
    val releaseTimestamp: Long? = null,
    val isReleaseAlert: Boolean = false,
    val isNewSeasonRelease: Boolean = false,
    val seedSeason: Int? = null,
    val seedEpisode: Int? = null,
    val contentLanguage: String? = null,
    val ratingVisible: Boolean = true
)

data class CachedInProgressItem(
    val contentId: String,
    val contentType: String,
    val name: String,
    val poster: String?,
    val backdrop: String?,
    val logo: String?,
    val videoId: String,
    val season: Int?,
    val episode: Int?,
    val episodeTitle: String?,
    val position: Long,
    val duration: Long,
    val lastWatched: Long,
    val progressPercent: Float?,
    val episodeThumbnail: String? = null,
    val episodeDescription: String? = null,
    val episodeImdbRating: Float? = null,
    val genres: List<String> = emptyList(),
    val releaseInfo: String? = null,
    val contentLanguage: String? = null,
    val ratingVisible: Boolean = true,
    val mdbListRatings: MDBListRatings? = null,
    val runtime: String? = null,
    val released: String? = null,
    val ageRating: String? = null
)

data class CachedPremiereEnrichment(
    val key: String,
    val logo: String? = null,
    val episodeTitle: String? = null,
    val episodeDescription: String? = null,
    val thumbnail: String? = null,
    val imdbRating: Float? = null,
    val genres: List<String> = emptyList(),
    val releaseInfo: String? = null,
    val contentLanguage: String? = null,
    val storedAtMs: Long = 0L
)

@Singleton
class ContinueWatchingEnrichmentCache @Inject constructor(
    @ApplicationContext private val context: Context,
    private val profileManager: ProfileManager
) {
    companion object {
        private const val TAG = "CwEnrichCache"
        private const val THROTTLE_MS = 1_000L
    }

    private data class CachedSnapshot<T>(
        val profileId: Int,
        val lastModified: Long,
        val length: Long,
        val value: T
    )

    private val gson = Gson()
    private val mutex = Mutex()
    /** Clock for the write throttle; tests replace it instead of waiting out [THROTTLE_MS]. */
    internal var nowMs: () -> Long = System::currentTimeMillis
    @Volatile private var lastNextUpWriteMs = 0L
    @Volatile private var lastInProgressWriteMs = 0L
    @Volatile private var lastNextUpHash = 0
    @Volatile private var lastInProgressHash = 0
    private var nextUpMemoryCache: CachedSnapshot<List<CachedNextUpItem>>? = null
    private var inProgressMemoryCache: CachedSnapshot<List<CachedInProgressItem>>? = null
    private var noNextUpMemoryCache: CachedSnapshot<Map<String, Long>>? = null
    private var premiereMemoryCache: CachedSnapshot<List<CachedPremiereEnrichment>>? = null

    /** Incremented when cache is cleared; observers can collect to trigger refresh. */
    private val _cacheCleared = kotlinx.coroutines.flow.MutableStateFlow(0)
    val cacheCleared: kotlinx.coroutines.flow.StateFlow<Int> = _cacheCleared

    /** Incremented on every successful snapshot write; channel sync observes this. */
    private val _snapshotVersion = kotlinx.coroutines.flow.MutableStateFlow(0)
    val snapshotVersion: kotlinx.coroutines.flow.StateFlow<Int> = _snapshotVersion

    // --- Next Up snapshot cache ---

    private fun cacheDir(createIfMissing: Boolean): File {
        val dir = File(context.filesDir, "cw_enrichment")
        if (createIfMissing) dir.mkdirs()
        return dir
    }

    private fun nextUpFile(profileId: Int, createDir: Boolean = false): File =
        File(cacheDir(createDir), "nextup_${profileId}.json")

    suspend fun getNextUpSnapshot(): List<CachedNextUpItem> =
        getNextUpSnapshot(profileManager.activeProfileId.value)

    suspend fun getNextUpSnapshot(profileId: Int): List<CachedNextUpItem> = withContext(Dispatchers.IO) {
        mutex.withLock { readNextUpLocked(profileId) }
    }

    private fun readNextUpLocked(profileId: Int): List<CachedNextUpItem> {
        return try {
            val file = nextUpFile(profileId)
            if (!file.exists()) {
                if (nextUpMemoryCache?.profileId == profileId) nextUpMemoryCache = null
                return emptyList()
            }
            val lastModified = file.lastModified()
            val length = file.length()
            val cached = nextUpMemoryCache
            if (cached != null &&
                cached.profileId == profileId &&
                cached.lastModified == lastModified &&
                cached.length == length
            ) {
                return cached.value
            }
            val parsed: List<CachedNextUpItem> =
                gson.fromJson(file.readText(), object : TypeToken<List<CachedNextUpItem>>() {}.type)
                    ?: emptyList()
            nextUpMemoryCache = CachedSnapshot(profileId, lastModified, length, parsed)
            parsed
        } catch (e: Exception) {
            Log.w(TAG, "Failed to read next-up cache: ${e.message}")
            emptyList()
        }
    }

    /**
     * @param force bypass throttle and content-change check (use at end of pipeline or for clears)
     */
    suspend fun saveNextUpSnapshot(
        items: List<CachedNextUpItem>,
        force: Boolean = false,
        profileId: Int? = null
    ) = withContext(Dispatchers.IO) {
        val contentHash = items.hashCode()
        if (!force) {
            if (contentHash == lastNextUpHash) return@withContext
            val now = nowMs()
            if (now - lastNextUpWriteMs < THROTTLE_MS) return@withContext
        }
        mutex.withLock {
            writeNextUpLocked(profileId ?: profileManager.activeProfileId.value, items, contentHash)
        }
    }

    private fun writeNextUpLocked(profileId: Int, items: List<CachedNextUpItem>, contentHash: Int) {
        try {
            // A deleted profile's files are gone; a write still pinned to it would recreate them.
            if (profileManager.isProfileDeleted(profileId)) return
            val file = nextUpFile(profileId, createDir = true)
            val snapshot = items.toList()
            atomicWrite(file, gson.toJson(snapshot))
            nextUpMemoryCache = CachedSnapshot(profileId, file.lastModified(), file.length(), snapshot)
            lastNextUpWriteMs = nowMs()
            lastNextUpHash = contentHash
            _snapshotVersion.value++
        } catch (e: Exception) {
            Log.w(TAG, "Failed to write next-up cache: ${e.message}")
        }
    }

    // --- In-progress snapshot cache ---

    private fun inProgressFile(profileId: Int, createDir: Boolean = false): File =
        File(cacheDir(createDir), "inprogress_${profileId}.json")

    suspend fun getInProgressSnapshot(): List<CachedInProgressItem> =
        getInProgressSnapshot(profileManager.activeProfileId.value)

    suspend fun getInProgressSnapshot(profileId: Int): List<CachedInProgressItem> = withContext(Dispatchers.IO) {
        mutex.withLock { readInProgressLocked(profileId) }
    }

    private fun readInProgressLocked(profileId: Int): List<CachedInProgressItem> {
        return try {
            val file = inProgressFile(profileId)
            if (!file.exists()) {
                if (inProgressMemoryCache?.profileId == profileId) inProgressMemoryCache = null
                return emptyList()
            }
            val lastModified = file.lastModified()
            val length = file.length()
            val cached = inProgressMemoryCache
            if (cached != null &&
                cached.profileId == profileId &&
                cached.lastModified == lastModified &&
                cached.length == length
            ) {
                return cached.value
            }
            val parsed: List<CachedInProgressItem> =
                gson.fromJson(file.readText(), object : TypeToken<List<CachedInProgressItem>>() {}.type)
                    ?: emptyList()
            inProgressMemoryCache = CachedSnapshot(profileId, lastModified, length, parsed)
            parsed
        } catch (e: Exception) {
            Log.w(TAG, "Failed to read in-progress cache: ${e.message}")
            emptyList()
        }
    }

    /**
     * @param force bypass throttle and content-change check (use at end of pipeline or for clears)
     */
    suspend fun saveInProgressSnapshot(
        items: List<CachedInProgressItem>,
        force: Boolean = false,
        profileId: Int? = null
    ) = withContext(Dispatchers.IO) {
        val contentHash = items.hashCode()
        if (!force) {
            if (contentHash == lastInProgressHash) return@withContext
            val now = nowMs()
            if (now - lastInProgressWriteMs < THROTTLE_MS) return@withContext
        }
        mutex.withLock {
            writeInProgressLocked(profileId ?: profileManager.activeProfileId.value, items, contentHash)
        }
    }

    private fun writeInProgressLocked(profileId: Int, items: List<CachedInProgressItem>, contentHash: Int) {
        try {
            if (profileManager.isProfileDeleted(profileId)) return
            val file = inProgressFile(profileId, createDir = true)
            val snapshot = items.toList()
            atomicWrite(file, gson.toJson(snapshot))
            inProgressMemoryCache = CachedSnapshot(profileId, file.lastModified(), file.length(), snapshot)
            lastInProgressWriteMs = nowMs()
            lastInProgressHash = contentHash
            _snapshotVersion.value++
        } catch (e: Exception) {
            Log.w(TAG, "Failed to write in-progress cache: ${e.message}")
        }
    }

    /**
     * Drops [profileId]'s in-progress and Next Up snapshot rows whose content id is not in
     * [keepContentIds]. Reads, filters and writes under one lock, so a snapshot saved meanwhile
     * is not overwritten with rows read before it.
     */
    suspend fun retainSnapshotEntries(profileId: Int, keepContentIds: Set<String>) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val inProgress = readInProgressLocked(profileId)
            val keptInProgress = inProgress.filter { it.contentId in keepContentIds }
            if (keptInProgress.size != inProgress.size) {
                writeInProgressLocked(profileId, keptInProgress, keptInProgress.hashCode())
            }
            val nextUp = readNextUpLocked(profileId)
            val keptNextUp = nextUp.filter { it.contentId in keepContentIds }
            if (keptNextUp.size != nextUp.size) {
                writeNextUpLocked(profileId, keptNextUp, keptNextUp.hashCode())
            }
        }
    }

    // --- Series confirmed to have no next-up episode ---

    private fun noNextUpFile(profileId: Int, createDir: Boolean = false): File =
        File(cacheDir(createDir), "nonextup_${profileId}.json")

    /** Next-up seed keys confirmed to have no next episode, with the time to look them up again. */
    suspend fun getNoNextUpSeeds(): Map<String, Long> =
        getNoNextUpSeeds(profileManager.activeProfileId.value)

    suspend fun getNoNextUpSeeds(profileId: Int): Map<String, Long> = withContext(Dispatchers.IO) {
        mutex.withLock {
            try {
                val file = noNextUpFile(profileId)
                if (!file.exists()) {
                    if (noNextUpMemoryCache?.profileId == profileId) noNextUpMemoryCache = null
                    return@withContext emptyMap()
                }
                val lastModified = file.lastModified()
                val length = file.length()
                val cached = noNextUpMemoryCache
                if (cached != null &&
                    cached.profileId == profileId &&
                    cached.lastModified == lastModified &&
                    cached.length == length
                ) {
                    return@withContext cached.value
                }
                val parsed: Map<String, Long> = gson.fromJson<Map<String, Long>>(
                    file.readText(),
                    object : TypeToken<Map<String, Long>>() {}.type
                ) ?: emptyMap()
                noNextUpMemoryCache = CachedSnapshot(profileId, lastModified, length, parsed)
                parsed
            } catch (e: Exception) {
                Log.w(TAG, "Failed to read no next-up cache: ${e.message}")
                emptyMap()
            }
        }
    }

    suspend fun saveNoNextUpSeeds(
        seeds: Map<String, Long>,
        profileId: Int? = null
    ) = withContext(Dispatchers.IO) {
        mutex.withLock {
            try {
                val targetProfileId = profileId ?: profileManager.activeProfileId.value
                if (profileManager.isProfileDeleted(targetProfileId)) return@withLock
                val file = noNextUpFile(targetProfileId, createDir = true)
                val snapshot = seeds.toMap()
                atomicWrite(file, gson.toJson(snapshot))
                noNextUpMemoryCache = CachedSnapshot(targetProfileId, file.lastModified(), file.length(), snapshot)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to write no next-up cache: ${e.message}")
            }
        }
    }

    private fun premiereFile(profileId: Int, createDir: Boolean = false): File =
        File(cacheDir(createDir), "premieres_${profileId}.json")

    suspend fun getPremiereEnrichments(): List<CachedPremiereEnrichment> =
        getPremiereEnrichments(profileManager.activeProfileId.value)

    suspend fun getPremiereEnrichments(profileId: Int): List<CachedPremiereEnrichment> = withContext(Dispatchers.IO) {
        mutex.withLock {
            try {
                val file = premiereFile(profileId)
                if (!file.exists()) {
                    if (premiereMemoryCache?.profileId == profileId) premiereMemoryCache = null
                    return@withContext emptyList()
                }
                val lastModified = file.lastModified()
                val length = file.length()
                val cached = premiereMemoryCache
                if (cached != null &&
                    cached.profileId == profileId &&
                    cached.lastModified == lastModified &&
                    cached.length == length
                ) {
                    return@withContext cached.value
                }
                val parsed: List<CachedPremiereEnrichment> = gson.fromJson<List<CachedPremiereEnrichment>>(
                    file.readText(),
                    object : TypeToken<List<CachedPremiereEnrichment>>() {}.type
                ) ?: emptyList()
                premiereMemoryCache = CachedSnapshot(profileId, lastModified, length, parsed)
                parsed
            } catch (e: Exception) {
                Log.w(TAG, "Failed to read premiere cache: ${e.message}")
                emptyList()
            }
        }
    }

    suspend fun savePremiereEnrichments(
        items: List<CachedPremiereEnrichment>,
        profileId: Int? = null
    ) = withContext(Dispatchers.IO) {
        mutex.withLock {
            try {
                val targetProfileId = profileId ?: profileManager.activeProfileId.value
                if (profileManager.isProfileDeleted(targetProfileId)) return@withLock
                val file = premiereFile(targetProfileId, createDir = true)
                val snapshot = items.toList()
                atomicWrite(file, gson.toJson(snapshot))
                premiereMemoryCache = CachedSnapshot(targetProfileId, file.lastModified(), file.length(), snapshot)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to write premiere cache: ${e.message}")
            }
        }
    }

    /**
     * Deletes all CW enrichment cache files of [profileId]. The caller captures it when the user
     * asks, so a switch before this takes the lock cannot clear the profile that became active.
     */
    suspend fun clearAll(profileId: Int) = withContext(Dispatchers.IO) {
        mutex.withLock {
            try {
                nextUpFile(profileId).delete()
                inProgressFile(profileId).delete()
                noNextUpFile(profileId).delete()
                premiereFile(profileId).delete()
                nextUpMemoryCache = null
                inProgressMemoryCache = null
                noNextUpMemoryCache = null
                premiereMemoryCache = null
                lastNextUpHash = 0
                lastInProgressHash = 0
                Log.d(TAG, "Cleared CW enrichment cache for profile $profileId")
            } catch (e: Exception) {
                Log.w(TAG, "Failed to clear CW enrichment cache: ${e.message}")
            }
        }
        _cacheCleared.value++
    }

    private fun atomicWrite(target: File, content: String) {
        val tmp = File(target.parentFile, "${target.name}.tmp")
        tmp.writeText(content)
        if (!tmp.renameTo(target)) {
            // renameTo can fail on some filesystems; fall back to copy+delete
            tmp.copyTo(target, overwrite = true)
            tmp.delete()
        }
    }

}
