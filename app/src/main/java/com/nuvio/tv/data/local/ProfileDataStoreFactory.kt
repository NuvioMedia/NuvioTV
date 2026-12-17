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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import java.io.File

private class ScopedDataStore(
    val store: DataStore<Preferences>,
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
        if (!fileName.endsWith(".preferences_pb")) return false
        val dataStoreName = fileName.removeSuffix(".preferences_pb")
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
        preferences: Preferences,
        skipIfUpToDate: Boolean = false
    ) {
        val dataStoreDir = File(context.filesDir, "datastore")
        val sourceFile = File(dataStoreDir, "$fileName.preferences_pb")
        val backupFile = File(dataStoreDir, "$fileName.preferences_pb.bak")
        try {
            syncShadowCopy(sourceFile, backupFile, skipIfUpToDate = skipIfUpToDate)
        } catch (e: Exception) {
            Log.w("ProfileDataStoreFactory", "Failed to write shadow copy for $fileName: ${e.message}")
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
        backupFile.lastModified() == sourceLastModified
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
            sourceFile.copyTo(backupFile, overwrite = true)
            tempFile.delete()
            if (sourceLastModified > 0L) {
                backupFile.setLastModified(sourceLastModified)
            }
        }
        return true
    } catch (e: Exception) {
        tempFile.delete()
        throw e
    }
}

/**
 * Thin wrapper around a DataStore that writes a shadow copy of the underlying
 * preferences file after the first successful read and after each edit.
 * This ensures a known-good backup exists for corruption recovery.
 */
private class ShadowCopyDataStore(
    private val delegate: DataStore<Preferences>,
    private val fileName: String,
    private val scope: CoroutineScope,
    private val factory: ProfileDataStoreFactory
) : DataStore<Preferences> {

    @Volatile
    private var shadowWritten = false
    private val shadowCopyInFlight = AtomicBoolean(false)
    private val shadowWriteLock = Any()

    override val data: kotlinx.coroutines.flow.Flow<Preferences>
        get() = delegate.data.also {
            if (!shadowWritten && shadowCopyInFlight.compareAndSet(false, true)) {
                scope.launch(Dispatchers.IO) {
                    try {
                        val prefs = delegate.data.first()
                        if (prefs != emptyPreferences()) {
                            synchronized(shadowWriteLock) {
                                factory.writeShadowCopy(fileName, prefs, skipIfUpToDate = true)
                            }
                            shadowWritten = true
                        }
                    } catch (_: Exception) {
                    } finally {
                        if (!shadowWritten) {
                            shadowCopyInFlight.set(false)
                        }
                    }
                }
            }
        }

    override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
        val result = delegate.updateData(transform)
        scope.launch(Dispatchers.IO) {
            try {
                synchronized(shadowWriteLock) {
                    factory.writeShadowCopy(fileName, result, skipIfUpToDate = false)
                }
                shadowWritten = true
            } catch (_: Exception) { }
        }
        return result
    }
}
