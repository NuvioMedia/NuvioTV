package com.nuvio.tv.data.remote.supabase

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.nuvio.tv.data.local.MemberCatalogStorage
import com.nuvio.tv.domain.model.ServerConfiguration
import com.nuvio.tv.domain.model.UserProfile
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.jan.supabase.postgrest.Postgrest
import io.github.jan.supabase.storage.Storage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Duration.Companion.days

private const val MemberAvatarBucket = "membership-profile-avatars"
private const val MemberAvatarTag = "MemberAvatars"
private const val AvatarCatalogRefreshIntervalMs = 15 * 60_000L

internal fun isAvatarCatalogRefreshDue(lastRefreshAtMs: Long, nowMs: Long): Boolean {
    return lastRefreshAtMs <= 0L ||
        nowMs < lastRefreshAtMs ||
        nowMs - lastRefreshAtMs >= AvatarCatalogRefreshIntervalMs
}

internal fun profileAvatarIds(profiles: List<UserProfile>): Set<String> = profiles
    .filter { it.avatarUrl.isNullOrBlank() }
    .mapNotNullTo(mutableSetOf()) { it.avatarId?.takeIf(String::isNotBlank) }

@Serializable
private data class StoredAvatarCatalogPayload(
    val standardItems: List<SupabaseAvatarCatalogItem> = emptyList(),
    val memberItems: List<SupabaseMemberAvatarCatalogItem> = emptyList(),
    val standardLoaded: Boolean = false,
    val memberLoaded: Boolean = false
)

data class AvatarCatalogItem(
    val id: String,
    val displayName: String,
    val imageUrl: String,
    val category: String,
    val sortOrder: Int,
    val bgColor: String? = null,
    val memberOnly: Boolean = false
)

@Singleton
class AvatarRepository @Inject constructor(
    private val postgrest: Postgrest,
    private val storage: Storage,
    private val serverConfiguration: ServerConfiguration,
    private val memberCatalogStorage: MemberCatalogStorage,
    @param:ApplicationContext private val context: Context
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val storedCatalog = loadStoredCatalog()
    @Volatile private var standardMetadata = storedCatalog?.standardItems.orEmpty()
    @Volatile private var memberMetadata = storedCatalog?.memberItems.orEmpty()
    @Volatile private var standardCatalogLoaded = storedCatalog?.standardLoaded == true
    @Volatile private var memberCatalogLoaded = storedCatalog?.memberLoaded == true
    private val standardMutex = Mutex()
    private val memberMutex = Mutex()
    @Volatile private var cacheGeneration = 0L
    private val cachedStandardCatalog = MutableStateFlow(if (standardCatalogLoaded) {
        standardMetadata.map(::toStandardCatalogItem)
    } else {
        null
    })
    private val cachedMemberCatalog = MutableStateFlow(memberMetadata.mapNotNull(::loadCachedMemberAvatar))
    private var standardRefreshJob: Job? = null
    private var lastStandardRefreshAtMs = 0L
    private var lastMemberRefreshAtMs = 0L

    fun observeAvatarCatalog(hasMemberAccess: Boolean): Flow<List<AvatarCatalogItem>> {
        if (!hasMemberAccess) return cachedStandardCatalog.map { it.orEmpty() }
        return combine(cachedStandardCatalog, cachedMemberCatalog) { standard, members ->
            standard.orEmpty() + members
        }
    }

    suspend fun loadStandardAvatars(): Unit = withContext(Dispatchers.IO) {
        try {
            getAvatarCatalog()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Log.w(MemberAvatarTag, "Unable to load avatar catalog", error)
        }
    }

    suspend fun getAvatarCatalog(hasMemberAccess: Boolean = false): List<AvatarCatalogItem> {
        val standard = cachedStandardCatalog.value?.also { refreshStandardCatalogInBackground() } ?: standardMutex.withLock {
            cachedStandardCatalog.value ?: fetchStandardAvatarCatalog(cacheGeneration)
        }
        if (!hasMemberAccess) return standard
        loadMemberAvatars()
        return standard + cachedMemberCatalog.value
    }

    private suspend fun fetchStandardAvatarCatalog(generation: Long): List<AvatarCatalogItem> {
        val response = postgrest.rpc("get_avatar_catalog")
        val remote = response.decodeList<SupabaseAvatarCatalogItem>()
        val catalog = remote.map(::toStandardCatalogItem)
        synchronized(this) {
            if (generation != cacheGeneration) return emptyList()
            standardMetadata = remote
            standardCatalogLoaded = true
            lastStandardRefreshAtMs = SystemClock.elapsedRealtime()
            cachedStandardCatalog.value = catalog
            saveStoredCatalog()
        }
        return catalog
    }

    private suspend fun refreshMemberMetadata(generation: Long) {
        val remote = try {
            postgrest.rpc("get_member_profile_avatar_catalog")
                .decodeList<SupabaseMemberAvatarCatalogItem>()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Log.w(MemberAvatarTag, "Unable to load supporter avatar catalog", error)
            return
        }
        publishMemberMetadata(remote, generation)
    }

    @Synchronized
    private fun publishMemberMetadata(remote: List<SupabaseMemberAvatarCatalogItem>, generation: Long) {
        if (generation != cacheGeneration) return
        val previous = memberMetadata.associateBy { it.id }
        memberMetadata = remote
        memberCatalogLoaded = true
        lastMemberRefreshAtMs = SystemClock.elapsedRealtime()
        saveStoredCatalog()
        // Do not stat every image on a first login. Only carry over unchanged assets.
        val unchanged = remote.filter { it == previous[it.id] }.mapTo(mutableSetOf()) { it.id }
        cachedMemberCatalog.update { catalog -> catalog.filter { it.id in unchanged } }
    }

    // Only the editor needs the entire catalog. The profile picker publishes each
    // assigned avatar as it arrives, independently of the other profiles.
    suspend fun loadMemberAvatars(ids: Set<String>? = null): Unit = withContext(Dispatchers.IO) {
        if (ids != null && ids.isEmpty()) return@withContext
        val generation = cacheGeneration
        // Join the QR screen's standard lookup before classifying unknown ids. A failed
        // public request must still allow authenticated avatars to load.
        if (ids != null && !standardCatalogLoaded && ids.any { id -> memberMetadata.none { it.id == id } }) {
            loadStandardAvatars()
        }
        val memberIds = ids?.filterNotTo(mutableSetOf()) { id -> standardMetadata.any { it.id == id } }
        if (memberIds != null && memberIds.isEmpty()) return@withContext
        try {
            memberMutex.withLock {
                if (generation != cacheGeneration) return@withLock
                if (!memberCatalogLoaded || isAvatarCatalogRefreshDue(lastMemberRefreshAtMs, SystemClock.elapsedRealtime())) {
                    refreshMemberMetadata(generation)
                }
                val requested = memberMetadata.filter { memberIds == null || it.id in memberIds }
                loadMemberImages(requested, generation, publishIndividually = ids != null)
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Log.w(MemberAvatarTag, "Unable to load supporter avatars", error)
        }
    }

    private suspend fun loadMemberImages(
        items: List<SupabaseMemberAvatarCatalogItem>,
        generation: Long,
        publishIndividually: Boolean
    ) {
        val downloadSemaphore = Semaphore(6)
        val catalog = coroutineScope {
            items.map { item ->
                async {
                    val avatar = downloadSemaphore.withPermit {
                        try {
                            toMemberCatalogItem(item, cacheMemberAvatar(item))
                        } catch (error: CancellationException) {
                            throw error
                        } catch (error: Exception) {
                            Log.w(MemberAvatarTag, "Unable to load supporter avatar ${item.id}", error)
                            toMemberCatalogFallbackItem(item)
                        }
                    }
                    if (publishIndividually) synchronized(this@AvatarRepository) {
                        if (generation == cacheGeneration) cachedMemberCatalog.update { current ->
                            if (avatar in current) current else current.filterNot { it.id == avatar.id } + avatar
                        }
                    }
                    avatar
                }
            }.awaitAll()
        }
        if (!publishIndividually) synchronized(this) {
            if (generation == cacheGeneration) cachedMemberCatalog.value = catalog
        }
    }

    suspend fun shareableImageUrl(profile: UserProfile): String? {
        val storageUrl = "${serverConfiguration.backendUrl.trimEnd('/')}/storage/v1/object/"
        profile.avatarUrl?.takeIf { it.isNotBlank() }?.let { url ->
            return url.takeIf { it.startsWith(storageUrl) }
        }
        val avatarId = profile.avatarId ?: return null
        val standard = standardMetadata.firstOrNull { it.id == avatarId }
        if (standard != null) {
            return avatarImageUrl(standard.storagePath).takeIf { it.startsWith(storageUrl) }
        }
        val avatar = memberMetadata.firstOrNull { it.id == avatarId } ?: return null
        val sanitizedPath = avatar.storagePath.trim().trimStart('/')
        return try {
            storage[MemberAvatarBucket].createSignedUrl(sanitizedPath, 1.days)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Log.w(MemberAvatarTag, "Unable to share supporter avatar ${avatar.id}", error)
            null
        }
    }

    suspend fun getAvatarImageUrl(avatarId: String, catalog: List<AvatarCatalogItem>): String? {
        return catalog.find { it.id == avatarId }?.imageUrl
            ?: cachedStandardCatalog.value?.find { it.id == avatarId }?.imageUrl
            ?: withContext(Dispatchers.IO) { latestCachedMemberAvatar(avatarId)?.toFileUriString() }
            ?: memberMetadata.firstOrNull { it.id == avatarId }?.let { toMemberCatalogFallbackItem(it).imageUrl }
    }

    @Synchronized
    fun invalidateCache() {
        cacheGeneration++
        standardRefreshJob?.cancel()
        standardRefreshJob = null
        cachedStandardCatalog.value = null
        cachedMemberCatalog.value = emptyList()
        standardMetadata = emptyList()
        memberMetadata = emptyList()
        standardCatalogLoaded = false
        memberCatalogLoaded = false
        lastStandardRefreshAtMs = 0L
        lastMemberRefreshAtMs = 0L
        saveStoredCatalog()
    }

    @Synchronized
    private fun refreshStandardCatalogInBackground() {
        if (standardRefreshJob?.isActive == true) return
        if (!isAvatarCatalogRefreshDue(lastStandardRefreshAtMs, SystemClock.elapsedRealtime())) return
        val generation = cacheGeneration
        standardRefreshJob = scope.launch {
            try {
                standardMutex.withLock {
                    if (generation == cacheGeneration) fetchStandardAvatarCatalog(generation)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.w(MemberAvatarTag, "Unable to refresh avatar catalog", error)
            }
        }
    }

    private fun loadStoredCatalog(): StoredAvatarCatalogPayload? {
        val payload = memberCatalogStorage.loadAvatarCatalogPayload().orEmpty().trim()
        if (payload.isEmpty()) return null
        return runCatching {
            json.decodeFromString<StoredAvatarCatalogPayload>(payload)
        }.getOrNull()
    }

    @Synchronized
    private fun saveStoredCatalog() {
        memberCatalogStorage.saveAvatarCatalogPayload(
            json.encodeToString(
                StoredAvatarCatalogPayload(
                    standardItems = standardMetadata,
                    memberItems = memberMetadata,
                    standardLoaded = standardCatalogLoaded,
                    memberLoaded = memberCatalogLoaded
                )
            )
        )
    }

    private fun toStandardCatalogItem(item: SupabaseAvatarCatalogItem): AvatarCatalogItem =
        AvatarCatalogItem(
            id = item.id,
            displayName = item.displayName,
            imageUrl = avatarImageUrl(item.storagePath),
            category = item.category,
            sortOrder = item.sortOrder,
            bgColor = item.bgColor
        )

    private fun loadCachedMemberAvatar(item: SupabaseMemberAvatarCatalogItem): AvatarCatalogItem? {
        val imageFile = memberAvatarFile(item).takeIf { it.isFile && it.length() > 0L }
        return imageFile?.let { toMemberCatalogItem(item, it) }
    }

    private fun toMemberCatalogFallbackItem(item: SupabaseMemberAvatarCatalogItem): AvatarCatalogItem =
        AvatarCatalogItem(
            id = item.id,
            displayName = item.displayName,
            imageUrl = avatarImageUrl(item.storagePath.trim().trimStart('/')),
            category = item.category,
            sortOrder = item.sortOrder,
            bgColor = item.bgColor,
            memberOnly = true
        )

    private fun toMemberCatalogItem(item: SupabaseMemberAvatarCatalogItem, imageFile: File) =
        AvatarCatalogItem(
            id = item.id,
            displayName = item.displayName,
            imageUrl = imageFile.toFileUriString(),
            category = item.category,
            sortOrder = item.sortOrder,
            bgColor = item.bgColor,
            memberOnly = true
        )

    private fun avatarImageUrl(storagePath: String): String {
        if (storagePath.startsWith("http://") || storagePath.startsWith("https://")) return storagePath
        val baseUrl = serverConfiguration.avatarPublicBaseUrl.orEmpty().trimEnd('/')
        return if (baseUrl.isNotEmpty()) "$baseUrl/$storagePath" else storagePath
    }

    private suspend fun cacheMemberAvatar(item: SupabaseMemberAvatarCatalogItem): File = withContext(Dispatchers.IO) {
        val imageFile = memberAvatarFile(item)
        if (imageFile.isFile && imageFile.length() > 0L) return@withContext imageFile

        val sanitizedPath = item.storagePath.trim().trimStart('/')
        val directory = imageFile.parentFile ?: return@withContext imageFile
        directory.mkdirs()
        val imageBytes = storage[MemberAvatarBucket].downloadAuthenticated(sanitizedPath)
        val temporaryFile = directory.resolve(".${imageFile.name}.tmp")
        temporaryFile.writeBytes(imageBytes)
        if (!temporaryFile.renameTo(imageFile)) {
            temporaryFile.copyTo(imageFile, overwrite = true)
            temporaryFile.delete()
        }
        imageFile
    }

    private fun memberAvatarFile(item: SupabaseMemberAvatarCatalogItem): File {
        val extension = item.storagePath.substringAfterLast('.', "img")
        .takeIf { it.length in 2..5 && it.all(Char::isLetterOrDigit) }
        ?: "img"
        return context.cacheDir.resolve("member_profile_avatars/${item.id}-v${item.assetVersion}.$extension")
    }

    private fun latestCachedMemberAvatar(avatarId: String): File? {
        val prefix = "$avatarId-v"
        return context.cacheDir.resolve("member_profile_avatars").listFiles()
            ?.filter { file -> file.isFile && file.length() > 0L && file.name.startsWith(prefix) }
            ?.maxByOrNull { file ->
                file.name.removePrefix(prefix).substringBefore('.').toIntOrNull() ?: Int.MIN_VALUE
            }
    }

    private fun File.toFileUriString(): String {
        val uri = toURI().toString()
        return if (uri.startsWith("file:/") && !uri.startsWith("file:///")) {
            uri.replaceFirst("file:/", "file:///")
        } else {
            uri
        }
    }
}
