package com.nuvio.tv.data.local

import android.content.Context
import android.util.Log
import androidx.datastore.core.DataMigration
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.preferencesDataStoreFile
import com.nuvio.tv.domain.model.DiscoverLocation
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

private class ScopedDataStore(
    val store: ShadowCopyDataStore,
    val scope: CoroutineScope,
    val job: Job
)

internal val discoverLocationMigration = object : DataMigration<Preferences> {
    override suspend fun shouldMigrate(currentData: Preferences): Boolean =
        legacySearchDiscoverEnabledKey in currentData

    override suspend fun migrate(currentData: Preferences): Preferences {
        val mutable = currentData.toMutablePreferences()
        val legacy = mutable[legacySearchDiscoverEnabledKey]
        if (legacy != null && mutable[discoverLocationKey] == null) {
            val rememberedLocation = mutable[lastNonOffDiscoverLocationKey]?.let {
                runCatching { DiscoverLocation.valueOf(it) }.getOrNull()
            }?.takeIf { it != DiscoverLocation.OFF }
            val resolved = if (legacy && rememberedLocation != null) {
                rememberedLocation
            } else {
                DiscoverLocation.fromLegacySearchDiscoverEnabled(legacy)
            }
            mutable[discoverLocationKey] = resolved.name
        }
        mutable.remove(legacySearchDiscoverEnabledKey)
        return mutable.toPreferences()
    }

    override suspend fun cleanUp() = Unit
}

@Singleton
class ProfileDataStoreFactory @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val cache = ConcurrentHashMap<String, ScopedDataStore>()
    private val deletedProfileIds = ConcurrentHashMap.newKeySet<Int>()
    private val lock = Any()
    private val retainedStandaloneDataStoreNames = setOf(
        "app_onboarding",
        "auth_session_notice_store",
        "debug_settings",
        "device_local_player_prefs",
        "profile_lock_state",
        "profile_settings",
        "sentry_settings",
        "torrent_settings",
        "tv_channel_prefs"
    )
    private val localOnlyNonSyncedFeatureNames = setOf(
        PlayerSettingsDataStore.DIAGNOSTICS_FEATURE
    )

    /** Set of DataStore file names that were reset due to corruption during this session. */
    val corruptedFileNames: MutableSet<String> = ConcurrentHashMap.newKeySet()

    fun get(profileId: Int, featureName: String): DataStore<Preferences> {
        val fileName = if (profileId == 1) featureName else "${featureName}_p$profileId"
        synchronized(lock) {
            cache[fileName]?.let { return it.store }
            return createAndCache(fileName).store
        }
    }

    suspend fun clearProfile(profileId: Int) {
        if (profileId == 1) return
        deletedProfileIds.add(profileId)
        val suffix = "_p$profileId"
        val keysToRemove = synchronized(lock) {
            cache.keys.filter { it.endsWith(suffix) }
        }
        for (key in keysToRemove) {
            val scoped = synchronized(lock) { cache[key] } ?: continue
            runCatching { scoped.store.edit { it.clear() } }
            // Cancel the scope so DataStore releases the file from its active-files
            // registry. Keep the entry in `cache` until `job.join()` finishes so no
            // concurrent `get()` can create a second DataStore for the same path.
            withContext(NonCancellable) {
                scoped.job.cancel()
                scoped.job.join()
                synchronized(lock) {
                    if (cache[key] === scoped) {
                        cache.remove(key)
                    }
                }
            }
        }
    }

    suspend fun clearProfileScopedData() = withContext(Dispatchers.IO) {
        val cachedStores = synchronized(lock) { cache.toMap() }
        cachedStores.values.forEach { scoped ->
            runCatching { scoped.store.edit { it.clear() } }
            scoped.store.awaitShadowWrite()
        }
        deletedProfileIds.clear()
        corruptedFileNames.clear()

        val cachedFileNames = cachedStores.keys.mapTo(mutableSetOf()) { "$it.preferences_pb" }
        val dataStoreDir = File(context.filesDir, "datastore")
        if (!dataStoreDir.exists()) return@withContext
        dataStoreDir.listFiles()?.forEach { file ->
            if (file.name !in cachedFileNames && isProfileScopedDataStoreFile(file.name)) {
                file.delete()
            }
        }
    }

    fun isProfileDeleted(profileId: Int): Boolean = profileId in deletedProfileIds

    fun markProfileCreated(profileId: Int) {
        deletedProfileIds.remove(profileId)
    }

    private fun isProfileScopedDataStoreFile(fileName: String): Boolean {
        val primary = fileName.removeSuffix(".bak.tmp").removeSuffix(".bak")
        if (!primary.endsWith(".preferences_pb")) return false
        val dataStoreName = primary.removeSuffix(".preferences_pb")
        return dataStoreName !in retainedStandaloneDataStoreNames
    }

    private fun isLocalOnlyNonSyncedDataStore(fileName: String): Boolean =
        localOnlyNonSyncedFeatureNames.any { feature ->
            fileName == feature || fileName.startsWith("${feature}_p")
        }

    private fun createAndCache(fileName: String): ScopedDataStore {
        val job = SupervisorJob()
        val scope = CoroutineScope(Dispatchers.IO + job)
        val migrations = if (fileName == "layout_settings" || fileName.startsWith("layout_settings_p")) {
            listOf(discoverLocationMigration)
        } else {
            emptyList()
        }
        val store = PreferenceDataStoreFactory.create(
            corruptionHandler = androidx.datastore.core.handlers.ReplaceFileCorruptionHandler { ex ->
                Log.e("ProfileDataStoreFactory", "DataStore corrupted ($fileName): ${ex.message} — attempting shadow copy recovery")
                val recovered = recoverFromShadowCopy(fileName)
                if (recovered != null) {
                    Log.i("ProfileDataStoreFactory", "DataStore recovered from shadow copy ($fileName)")
                    recovered
                } else {
                    Log.e("ProfileDataStoreFactory", "DataStore shadow copy unavailable ($fileName) — resetting to empty preferences")
                    if (!isLocalOnlyNonSyncedDataStore(fileName)) {
                        corruptedFileNames.add(fileName)
                    }
                    emptyPreferences()
                }
            },
            scope = scope,
            migrations = migrations,
            produceFile = {
                // Ensure the datastore directory and target file exist on DataStore's IO
                // dispatcher rather than blocking the caller thread during factory.get().
                // DataStore 1.1.x (okio-based) can throw FileNotFoundException if the file
                // doesn't exist yet and a race condition occurs.
                val targetFile = context.preferencesDataStoreFile(fileName)
                targetFile.parentFile?.let { dir ->
                    if (!dir.exists()) {
                        dir.mkdirs()
                    }
                }
                // Discard an interrupted copy even when the primary is empty or the backup matches.
                File(targetFile.parentFile, "${targetFile.name}.bak.tmp").delete()
                if (!targetFile.exists()) {
                    try { targetFile.createNewFile() } catch (_: Exception) { }
                }
                targetFile
            }
        )

        // Wrap store to persist a shadow copy after each successful read.
        // The shadow copy is synced on first data emission (app start) if missing
        // or stale, ensuring a consistent backup exists before any corruption can occur.
        val wrappedStore = ShadowCopyDataStore(store, fileName, scope, this)

        val scoped = ScopedDataStore(wrappedStore, scope, job)
        cache[fileName] = scoped
        return scoped
    }

    internal fun writeShadowCopy(
        fileName: String,
        skipIfUpToDate: Boolean
    ): Boolean {
        val dataStoreDir = File(context.filesDir, "datastore")
        val sourceFile = File(dataStoreDir, "$fileName.preferences_pb")
        val backupFile = File(dataStoreDir, "$fileName.preferences_pb.bak")
        return try {
            syncShadowCopy(sourceFile, backupFile, skipIfUpToDate = skipIfUpToDate)
            true
        } catch (e: Exception) {
            Log.w("ProfileDataStoreFactory", "Failed to write shadow copy for $fileName: ${e.message}")
            false
        }
    }

    private fun recoverFromShadowCopy(fileName: String): Preferences? {
        val backupFile = File(File(context.filesDir, "datastore"), "$fileName.preferences_pb.bak")
        if (!backupFile.exists() || backupFile.length() == 0L) return null
        return try {
            val source = backupFile.inputStream().use { input ->
                okio.Buffer().apply { readFrom(input) }
            }
            val preferences = kotlinx.coroutines.runBlocking {
                androidx.datastore.preferences.core.PreferencesSerializer.readFrom(source)
            }
            Log.i("ProfileDataStoreFactory", "Parsed shadow copy for $fileName (${preferences.asMap().size} keys)")
            preferences
        } catch (e: Exception) {
            Log.w("ProfileDataStoreFactory", "Shadow copy recovery failed for $fileName: ${e.message}")
            null
        }
    }
}


internal fun syncShadowCopy(
    sourceFile: File,
    backupFile: File,
    skipIfUpToDate: Boolean
): Boolean {
    if (!sourceFile.exists()) return false
    val sourceLength = sourceFile.length()
    if (sourceLength <= 0L) return false
    val sourceLastModified = sourceFile.lastModified()
    if (skipIfUpToDate &&
        sourceLastModified > 0L &&
        backupFile.exists() &&
        backupFile.length() == sourceLength &&
        backupFile.lastModified() == sourceLastModified &&
        filesHaveSameBytes(sourceFile, backupFile)
    ) {
        return false
    }
    val tempFile = File(backupFile.parentFile, "${backupFile.name}.tmp")
    try {
        sourceFile.copyTo(tempFile, overwrite = true)
        if (sourceLastModified > 0L) {
            tempFile.setLastModified(sourceLastModified)
        }
        if (!tempFile.renameTo(backupFile)) {
            // Keep the last known-good backup intact if replacement fails.
            throw IOException("Cannot replace ${backupFile.name}")
        }
        return true
    } catch (e: Exception) {
        tempFile.delete()
        throw e
    }
}

private fun filesHaveSameBytes(first: File, second: File): Boolean {
    if (first.length() != second.length()) return false
    val firstBuffer = ByteArray(8 * 1024)
    val secondBuffer = ByteArray(8 * 1024)
    first.inputStream().use { firstInput ->
        second.inputStream().use { secondInput ->
            while (true) {
                val firstRead = firstInput.read(firstBuffer)
                val secondRead = secondInput.read(secondBuffer)
                if (firstRead != secondRead) return false
                if (firstRead < 0) return true
                for (index in 0 until firstRead) {
                    if (firstBuffer[index] != secondBuffer[index]) return false
                }
            }
        }
    }
}

/**
 * Thin wrapper around a DataStore that writes a shadow copy of the underlying
 * preferences file after the first successful read and after each edit.
 * This ensures a known-good backup exists for corruption recovery.
 */
internal class ShadowCopyDataStore(
    private val delegate: DataStore<Preferences>,
    private val fileName: String,
    private val scope: CoroutineScope,
    private val factory: ProfileDataStoreFactory
) : DataStore<Preferences> {

    @Volatile
    private var shadowWritten = false
    private val shadowCopyInFlight = AtomicBoolean(false)
    private val shadowWriteLock = Any()

    // Sign-out clears the primary before deleting backups. Let an in-flight rename finish first.
    fun awaitShadowWrite() = synchronized(shadowWriteLock) { Unit }

    override val data: kotlinx.coroutines.flow.Flow<Preferences>
        get() = delegate.data.also {
            if (!shadowWritten && shadowCopyInFlight.compareAndSet(false, true)) {
                scope.launch {
                    try {
                        val prefs = delegate.data.first()
                        if (prefs != emptyPreferences()) {
                            synchronized(shadowWriteLock) {
                                if (!shadowWritten) {
                                    shadowWritten = factory.writeShadowCopy(fileName, skipIfUpToDate = true)
                                }
                            }
                        }
                    } catch (_: Exception) {
                    } finally {
                        shadowCopyInFlight.set(false)
                    }
                }
            }
        }

    override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
        var changed = false
        val result = delegate.updateData { current ->
            transform(current).also { changed = it != current }
        }
        // Startup migrations can call edit even when all migration flags are set.
        if (!changed && shadowWritten) return result
        scope.launch {
            synchronized(shadowWriteLock) {
                if (changed || !shadowWritten) {
                    shadowWritten = factory.writeShadowCopy(fileName, skipIfUpToDate = !changed)
                }
            }
        }
        return result
    }
}
