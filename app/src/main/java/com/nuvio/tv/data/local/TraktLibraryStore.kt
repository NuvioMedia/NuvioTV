package com.nuvio.tv.data.local

import android.content.Context
import android.util.Log
import com.nuvio.tv.domain.model.LibraryEntry
import com.nuvio.tv.domain.model.LibraryListPrivacy
import com.nuvio.tv.domain.model.LibraryListTab
import com.nuvio.tv.domain.model.PosterShape
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.encodeToStream
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
data class TraktLibraryDiskSnapshot(
    val version: Int,
    val accountKey: String? = null,
    val updatedAtMs: Long = 0L,
    val listTabs: List<CachedTraktListTab> = emptyList(),
    val entriesByList: Map<String, List<CachedTraktLibraryEntry>> = emptyMap()
)

@Serializable
data class CachedTraktListTab(
    val key: String,
    val title: String,
    val type: String,
    val traktListId: Long? = null,
    val slug: String? = null,
    val description: String? = null,
    val privacy: String? = null,
    val sortBy: String? = null,
    val sortHow: String? = null
) {
    fun toDomain(watchlistTitleOverride: String? = null): LibraryListTab {
        val resolvedType = LibraryListTab.Type.entries.firstOrNull { it.name == type }
            ?: LibraryListTab.Type.PERSONAL
        val resolvedTitle = if (resolvedType == LibraryListTab.Type.WATCHLIST && !watchlistTitleOverride.isNullOrBlank()) {
            watchlistTitleOverride
        } else {
            title
        }
        return LibraryListTab(
            key = key,
            title = resolvedTitle,
            type = resolvedType,
            traktListId = traktListId,
            slug = slug,
            description = description,
            privacy = privacy?.let(LibraryListPrivacy::fromApi),
            sortBy = sortBy,
            sortHow = sortHow
        )
    }

    companion object {
        fun fromDomain(tab: LibraryListTab): CachedTraktListTab = CachedTraktListTab(
            key = tab.key,
            title = tab.title,
            type = tab.type.name,
            traktListId = tab.traktListId,
            slug = tab.slug,
            description = tab.description,
            privacy = tab.privacy?.apiValue,
            sortBy = tab.sortBy,
            sortHow = tab.sortHow
        )
    }
}

@Serializable
data class CachedTraktLibraryEntry(
    val id: String,
    val type: String,
    val name: String,
    val poster: String? = null,
    val posterShape: String = PosterShape.POSTER.name,
    val background: String? = null,
    val logo: String? = null,
    val description: String? = null,
    val releaseInfo: String? = null,
    val imdbRating: Float? = null,
    val genres: List<String> = emptyList(),
    val addonBaseUrl: String? = null,
    val listedAt: Long = 0L,
    val traktRank: Int? = null,
    val imdbId: String? = null,
    val tmdbId: Int? = null,
    val traktId: Int? = null,
    val rawPosterUrl: String? = null,
    val landscapePoster: String? = null
) {
    fun toDomain(): LibraryEntry = LibraryEntry(
        id = id,
        type = type,
        name = name,
        poster = poster,
        posterShape = PosterShape.entries.firstOrNull { it.name == posterShape } ?: PosterShape.POSTER,
        background = background,
        logo = logo,
        description = description,
        releaseInfo = releaseInfo,
        imdbRating = imdbRating,
        genres = genres,
        addonBaseUrl = addonBaseUrl,
        listedAt = listedAt,
        traktRank = traktRank,
        imdbId = imdbId,
        tmdbId = tmdbId,
        traktId = traktId,
        rawPosterUrl = rawPosterUrl,
        landscapePoster = landscapePoster
    )

    companion object {
        fun fromDomain(entry: LibraryEntry): CachedTraktLibraryEntry = CachedTraktLibraryEntry(
            id = entry.id,
            type = entry.type,
            name = entry.name,
            poster = entry.poster,
            posterShape = entry.posterShape.name,
            background = entry.background,
            logo = entry.logo,
            description = entry.description,
            releaseInfo = entry.releaseInfo,
            imdbRating = entry.imdbRating,
            genres = entry.genres,
            addonBaseUrl = entry.addonBaseUrl,
            listedAt = entry.listedAt,
            traktRank = entry.traktRank,
            imdbId = entry.imdbId,
            tmdbId = entry.tmdbId,
            traktId = entry.traktId,
            rawPosterUrl = entry.rawPosterUrl,
            landscapePoster = entry.landscapePoster
        )
    }
}

@OptIn(ExperimentalSerializationApi::class)
@Singleton
class TraktLibraryStore @Inject constructor(
    @param:ApplicationContext private val context: Context
) {
    private val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
    }
    private val mutex = Mutex()

    suspend fun read(profileId: Int): TraktLibraryDiskSnapshot? = withContext(Dispatchers.IO) {
        mutex.withLock {
            val file = file(profileId)
            if (!file.exists()) return@withLock null
            runCatching {
                // Decoding from a String is markedly cheaper on ART than decodeFromStream, which
                // runs its own UTF-8 reader; the file is small enough to read in one go.
                json.decodeFromString(TraktLibraryDiskSnapshot.serializer(), file.readText())
            }.getOrElse { error ->
                Log.w(TAG, "Failed to read Trakt library snapshot for profile $profileId: ${error.message}")
                null
            }?.takeIf { it.version == CURRENT_VERSION }
        }
    }

    suspend fun write(profileId: Int, snapshot: TraktLibraryDiskSnapshot) = withContext(Dispatchers.IO) {
        mutex.withLock {
            runCatching {
                val target = file(profileId)
                target.parentFile?.mkdirs()
                val temporary = File(target.parentFile, "${target.name}.tmp")
                temporary.outputStream().use { rawOut ->
                    val buffered = rawOut.buffered()
                    json.encodeToStream(TraktLibraryDiskSnapshot.serializer(), snapshot, buffered)
                    buffered.flush()
                    rawOut.fd.sync()
                }
                if (!temporary.renameTo(target)) {
                    temporary.copyTo(target, overwrite = true)
                    temporary.delete()
                }
            }.onFailure { error ->
                Log.w(TAG, "Failed to write Trakt library snapshot for profile $profileId: ${error.message}")
            }
        }
    }

    suspend fun clear(profileId: Int) = withContext(Dispatchers.IO) {
        mutex.withLock {
            runCatching {
                val target = file(profileId)
                if (target.exists()) target.delete()
                val temporary = File(target.parentFile, "${target.name}.tmp")
                if (temporary.exists()) temporary.delete()
            }.onFailure { error ->
                Log.w(TAG, "Failed to clear Trakt library snapshot for profile $profileId: ${error.message}")
            }
        }
    }

    private fun file(profileId: Int): File =
        File(File(context.filesDir, DIRECTORY), fileName(profileId))

    companion object {
        const val DIRECTORY = "trakt_library"
        const val CURRENT_VERSION = 1
        private const val TAG = "TraktLibraryStore"

        fun fileName(profileId: Int): String = "library_p$profileId.json"
    }
}
