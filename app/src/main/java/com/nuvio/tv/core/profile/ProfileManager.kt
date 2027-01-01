package com.nuvio.tv.core.profile

import android.content.Context
import com.nuvio.tv.R
import com.nuvio.tv.data.local.ProfileDataStore
import com.nuvio.tv.data.local.ProfileDataStoreFactory
import com.nuvio.tv.domain.model.UserProfile
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ProfileManager internal constructor(
    private val profileDataStore: ProfileDataStore,
    private val factory: ProfileDataStoreFactory,
    private val credentialStores: Set<@JvmSuppressWildcards ProfileScopedCredentialStore>,
    private val context: Context,
    private val dispatcher: CoroutineDispatcher
) {
    @Inject
    constructor(
        profileDataStore: ProfileDataStore,
        factory: ProfileDataStoreFactory,
        credentialStores: Set<@JvmSuppressWildcards ProfileScopedCredentialStore>,
        @ApplicationContext context: Context
    ) : this(profileDataStore, factory, credentialStores, context, Dispatchers.IO)

    companion object {
        const val MAX_PROFILES = 6
        internal const val ACTIVE_PROFILE_TIMEOUT_MS = 2_000L
    }

    /**
     * Collects the profile store, and runs a removed profile's data removal ([dispatcher] is
     * Dispatchers.IO outside tests); tests pass a test dispatcher to run it step by step.
     */
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)

    /**
     * Held by a local delete and by a sync's [replaceAllProfiles], so neither runs inside the other. A
     * sync that listed an id mid-delete would clear its deleted mark, and the delete would then unlist it:
     * an unlisted, unmarked id whose in-flight writes recreate its files for the next profile to reuse it.
     */
    private val profileListMutex = Mutex()
    private val selectionMutex = Mutex()

    val resolvedActiveProfileId: StateFlow<Int?> = profileDataStore.activeProfileId
        .stateIn(scope, SharingStarted.Eagerly, null)

    val activeProfileId: StateFlow<Int> = profileDataStore.activeProfileId
        .stateIn(scope, SharingStarted.Eagerly, 1)

    /**
     * True once [activeProfileId] holds the persisted profile. Each flow above collects the store on
     * its own, so readiness waits for [activeProfileId] itself: a reader that waits for it and then
     * reads [activeProfileId] never gets the default profile 1 on a cold start. Stays true after.
     */
    val activeProfileReady: StateFlow<Boolean> = combine(resolvedActiveProfileId, activeProfileId) { resolved, active ->
        resolved != null && resolved == active
    }
        .filter { it }
        .take(1)
        .stateIn(scope, SharingStarted.Eagerly, false)

    val hasEverSelectedProfile: StateFlow<Boolean> = profileDataStore.hasEverSelectedProfile
        .stateIn(scope, SharingStarted.Eagerly, false)

    val rememberLastProfileEnabled: StateFlow<Boolean> = profileDataStore.rememberLastProfileEnabled
        .stateIn(scope, SharingStarted.Eagerly, false)

    val confirmExitEnabled: StateFlow<Boolean> = profileDataStore.confirmExitEnabled
        .stateIn(scope, SharingStarted.Eagerly, false)

    val startupSplashEnabled: StateFlow<Boolean> = profileDataStore.startupSplashEnabled
        .stateIn(scope, SharingStarted.Eagerly, true)

    val profiles: StateFlow<List<UserProfile>> = profileDataStore.profilesList
        .stateIn(scope, SharingStarted.Eagerly, listOf(
            UserProfile(id = 1, name = context.getString(R.string.profile_default_name, 1), avatarColorHex = "#1E88E5")
        ))

    val activeProfile: UserProfile?
        get() = profiles.value.find { it.id == activeProfileId.value }

    val isPrimaryProfileActive: Boolean
        get() = activeProfileId.value == 1

    val canCreateProfile: Boolean
        get() = profiles.value.size < MAX_PROFILES

    suspend fun currentPersistedActiveProfileId(): Int = profileDataStore.activeProfileId.first()

    /**
     * True from the moment [profileId]'s data starts being deleted until a profile reusing its id is
     * created. Writes pinned to a profile skip it, so they cannot recreate a deleted profile's files.
     */
    fun isProfileDeleted(profileId: Int): Boolean = factory.isProfileDeleted(profileId)

    // Serialize only competing selections while the observable id catches up. A profile
    // replacement or deletion can still proceed during that wait.
    suspend fun setActiveProfile(id: Int): Unit = selectionMutex.withLock {
        profileListMutex.withLock {
            check(profileDataStore.profilesList.first().any { it.id == id }) { "Profile no longer exists" }
            profileDataStore.setActiveProfile(id)
        }
        // Selection callbacks read this flow. A superseding write must not lock out later selections.
        val selected = withTimeoutOrNull(ACTIVE_PROFILE_TIMEOUT_MS) {
            activeProfileId.first { it == id }
        }
        check(selected != null) { "Selected profile did not become active" }
    }

    suspend fun setRememberLastProfileEnabled(enabled: Boolean) {
        profileDataStore.setRememberLastProfileEnabled(enabled)
    }

    suspend fun setConfirmExitEnabled(enabled: Boolean) {
        profileDataStore.setConfirmExitEnabled(enabled)
    }

    suspend fun setStartupSplashEnabled(enabled: Boolean) {
        profileDataStore.setStartupSplashEnabled(enabled)
    }

    suspend fun createProfile(
        name: String,
        avatarColorHex: String,
        usesPrimaryAddons: Boolean = false,
        usesPrimaryPlugins: Boolean = false,
        avatarId: String? = null
    ): UserProfile? {
        // A remote replacement can publish a free id before its old files have been removed.
        val profile = profileListMutex.withLock {
            val current = profileDataStore.profilesList.first()
            if (current.size >= MAX_PROFILES) return null
            val usedIds = current.map { it.id }.toSet()
            val nextId = (2..MAX_PROFILES).firstOrNull { it !in usedIds } ?: return null
            val created = UserProfile(
                id = nextId,
                name = name.trim().ifEmpty { context.getString(R.string.profile_default_name, nextId) },
                avatarColorHex = avatarColorHex,
                usesPrimaryAddons = usesPrimaryAddons,
                usesPrimaryPlugins = usesPrimaryPlugins,
                avatarId = avatarId
            )
            factory.markProfileCreated(nextId)
            profileDataStore.upsertProfile(created)
            created
        }
        profiles.first { entries -> entries.any { it.id == profile.id } }
        return profile
    }

    suspend fun deleteProfile(id: Int): Boolean {
        if (id == 1) return false
        if (profiles.value.none { it.id == id }) return false
        // Not cancellable: the profile is marked deleted as soon as its data starts going. A caller
        // cancelled in between (e.g. Back mid-delete) would otherwise leave a listed profile marked
        // deleted, and its writes would be skipped for the rest of the session. Off the caller's thread:
        // callers are screens on the main thread, and the removal does blocking I/O.
        withContext(NonCancellable + dispatcher) {
            profileListMutex.withLock {
                removeLocalProfileData(id)
                profileDataStore.deleteProfile(id)
            }
        }
        return true
    }

    /**
     * Replaces the profile list with the account's list from the server. Profiles missing from it
     * were deleted on another device, so their local data goes too: profile ids are reused, and
     * the next profile created with the same id would otherwise inherit it.
     */
    suspend fun replaceAllProfiles(
        remoteProfiles: List<UserProfile>,
        isCurrentAccount: () -> Boolean = { true }
    ): Unit = profileListMutex.withLock {
        val previousIds = profileDataStore.profilesList.first().map { it.id }.toSet()
        val remoteIds = remoteProfiles.map { it.id }.toSet()
        check(isCurrentAccount()) { "Account changed while waiting to replace profiles" }
        // A later pull cannot discover removed ids after the new list has been committed.
        // Finish their cleanup even if the caller times out during publication.
        withContext(NonCancellable) {
            remoteIds.forEach { id -> factory.markProfileCreated(id) }
            profileDataStore.replaceAllProfiles(remoteProfiles, isCurrentAccount)
            (previousIds - remoteIds).forEach { id ->
                check(isCurrentAccount()) { "Account changed during profile cleanup" }
                removeLocalProfileData(id)
            }
        }
    }

    private suspend fun removeLocalProfileData(id: Int) = withContext(dispatcher) {
        if (id == 1) return@withContext
        // Credential stores write synchronously (e.g. SharedPreferences.commit()).
        credentialStores.forEach { store -> store.removeProfile(id) }
        deleteProfileDataAsync(id)
    }

    suspend fun updateProfile(profile: UserProfile): Boolean {
        if (profiles.value.none { it.id == profile.id }) return false
        profileDataStore.upsertProfile(profile)
        return true
    }

    /** Runs on [dispatcher], from [removeLocalProfileData]. */
    private suspend fun deleteProfileDataAsync(profileId: Int) {
        if (profileId == 1) return

        factory.clearProfile(profileId)

        val suffixWithExtension = "_p${profileId}.preferences_pb"
        val dataStoreDir = File(context.filesDir, "datastore")
        if (dataStoreDir.exists()) {
            dataStoreDir.listFiles()?.forEach { file ->
                // Shadow copies too: a store that fails to parse is restored from its .bak.
                if (file.name.endsWith(suffixWithExtension) ||
                    file.name.endsWith("$suffixWithExtension.bak") ||
                    file.name.endsWith("$suffixWithExtension.bak.tmp")) {
                    file.delete()
                }
            }
        }

        val pluginCodeDir = File(context.filesDir, "plugin_code_p${profileId}")
        if (pluginCodeDir.exists()) {
            pluginCodeDir.deleteRecursively()
        }

        // Continue Watching cache that Home shows before its pipeline has run. Profile ids are reused,
        // so every per-profile file goes, or a new profile with this id would start with them.
        val cwCacheFiles = listOf("inprogress", "nextup", "nonextup", "premieres").map { "${it}_$profileId.json" }
        File(context.filesDir, "cw_enrichment").listFiles()?.forEach { file ->
            if (file.name in cwCacheFiles) {
                file.delete()
            }
        }
    }
}
