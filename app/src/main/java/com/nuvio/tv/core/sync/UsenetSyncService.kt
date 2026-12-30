package com.nuvio.tv.core.sync

import com.nuvio.tv.core.auth.AuthManager
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.core.usenet.UsenetSourceConfiguration
import com.nuvio.tv.core.usenet.UsenetSourceSettings
import com.nuvio.tv.domain.model.AuthState
import com.nuvio.tv.domain.model.ServerConfiguration
import io.github.jan.supabase.postgrest.Postgrest
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

data class UsenetSyncState(
    val available: Boolean = false,
    val enabled: Boolean = false,
    val busy: Boolean = false,
    val conflict: Boolean = false,
    val error: Boolean = false,
    val hasCloudCopy: Boolean = false
)

private data class Target(val userId: String, val profileId: Int)
private data class Version(val target: Target, val uuid: String, val revision: Long)
private enum class Action { ENABLE, DISABLE, SYNC, LOCAL, CLOUD, DELETE }

@Serializable
private class SavedRevision(val revision: Long)

@OptIn(FlowPreview::class)
@Singleton
class UsenetSyncService @Inject constructor(
    private val auth: AuthManager,
    private val profiles: ProfileManager,
    private val settings: UsenetSourceSettings,
    private val postgrest: Postgrest,
    private val identity: SyncClientIdentity,
    private val server: ServerConfiguration
) {
    internal val customServer = server.takeIf { it.isCustom }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private val status = MutableStateFlow(UsenetSyncState())
    val state = status.asStateFlow()
    private var displayed: Version? = null

    init {
        scope.launch {
            combine(auth.authState, profiles.activeProfileId, profiles.activeProfileReady) { account, id, ready ->
                if (ready && account is AuthState.FullAccount) Target(account.userId, id) else null
            }.distinctUntilChanged().collectLatest { target ->
                status.value = UsenetSyncState()
                if (target != null) run(target, Action.SYNC)
            }
        }
        scope.launch {
            settings.localChanges.debounce(500).collect { profileId ->
                current()?.takeIf { it.profileId == profileId }?.let { run(it, Action.SYNC) }
            }
        }
    }

    fun enable() = request(Action.ENABLE)
    fun disable() = request(Action.DISABLE)
    fun retry() = request(Action.SYNC)
    fun keepLocal() = request(Action.LOCAL)
    fun useCloud() = request(Action.CLOUD)
    fun deleteCloud() = request(Action.DELETE)

    fun onForeground() {
        if (state.value.enabled && !state.value.busy) retry()
    }

    private fun current(): Target? {
        val user = auth.authState.value as? AuthState.FullAccount ?: return null
        val id = profiles.activeProfileId.value
        if (!profiles.activeProfileReady.value || profiles.isProfileDeleted(id)) return null
        return Target(user.userId, id)
    }

    private fun request(action: Action) {
        val target = current() ?: return
        scope.launch { run(target, action) }
    }

    private suspend fun run(target: Target, action: Action) = mutex.withLock {
        if (target != current()) return@withLock
        val off = UsenetSyncState(available = true)
        try {
            val stored = settings.syncLink(target.profileId)
            if (stored != null && (stored.userId != target.userId || stored.backendUrl != server.backendUrl)) {
                status.value = off
                return@withLock
            }
            if (action == Action.DISABLE) {
                val version = displayed?.takeIf { it.target == target && state.value.hasCloudCopy }
                val detached = version?.let {
                    stored?.copy(profileUuid = it.uuid, revision = it.revision, baseline = null, connected = false)
                }
                save(target, stored, detached)
                status.value = off.copy(hasCloudCopy = detached != null)
                return@withLock
            }
            if (stored?.connected != true && action != Action.ENABLE && action != Action.DELETE) {
                displayed = stored?.profileUuid?.let { Version(target, it, stored.revision) }
                status.value = off.copy(hasCloudCopy = displayed != null)
                return@withLock
            }
            if (action == Action.DELETE && stored == null) return@withLock
            status.value = status.value.copy(available = true, busy = true, error = false)
            val result = sync(target, stored, action)
            if (target == current()) status.value = result
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            if (target == current()) {
                val active = runCatching { settings.syncLink(target.profileId)?.connected == true }.getOrDefault(false)
                status.value = status.value.copy(available = true, enabled = active, busy = false, error = true)
            }
        }
    }

    private suspend fun sync(
        target: Target,
        stored: UsenetSyncLink?,
        action: Action,
        retryStale: Boolean = true
    ): UsenetSyncState {
        val id = target.profileId
        val link = stored?.takeIf { it.connected } ?: UsenetSyncLink(target.userId, backendUrl = server.backendUrl)
        val local = settings.read(id)
        val params = buildJsonObject { put("p_profile_id", id) }
        val remote = withRefresh(target) {
            postgrest.rpc("sync_pull_usenet_settings", params).decodeList<RemoteUsenetSettings>().single()
        }
        val version = Version(target, remote.profileUuid, remote.revision)
        val confirmed = displayed == version
        val on = UsenetSyncState(available = true, enabled = true, hasCloudCopy = remote.settings != null)
        val off = UsenetSyncState(available = true)
        check(remote.profileUuid.isNotBlank() && remote.revision >= 0)
        synchronized(settings) {
            check(target == current() && stored == settings.syncLink(id))
            if (settings.reconcileProfile(id, remote.profileUuid)) return off
        }
        displayed = version
        if (action == Action.DELETE) {
            if (remote.settings != null && (!confirmed || push(version, null) == null)) {
                return on.copy(enabled = stored?.connected == true, error = true)
            }
            save(target, stored, null)
            return off
        }
        val resolution = when {
            !confirmed -> null
            action == Action.LOCAL -> UsenetResolution.LOCAL
            action == Action.CLOUD -> UsenetResolution.CLOUD
            else -> null
        }
        val plan = planUsenetSync(link, local, remote, resolution)
        val next = link.copy(profileUuid = remote.profileUuid, revision = remote.revision, baseline = remote.settings)
        val bound = if (link.profileUuid == null && plan !is UsenetSyncPlan.Accept) {
            next.copy(baseline = null).also { save(target, stored, it) }
        } else link
        return when (plan) {
            is UsenetSyncPlan.Upload -> {
                check(settings.read(id) == local)
                val revision = push(version, plan.settings)
                    ?: return if (retryStale) sync(target, bound, Action.SYNC, false) else on.copy(error = true)
                save(target, bound, next.copy(revision = revision, baseline = plan.settings))
                displayed = version.copy(revision = revision)
                on.copy(hasCloudCopy = true)
            }
            is UsenetSyncPlan.Accept -> {
                if (stored != next || plan.sources != local) save(target, stored, next, local, plan.sources)
                on
            }
            UsenetSyncPlan.Conflict -> on.copy(conflict = true)
            UsenetSyncPlan.Disconnect -> {
                save(target, stored, null)
                off
            }
        }
    }

    private fun save(
        target: Target,
        expected: UsenetSyncLink?,
        next: UsenetSyncLink?,
        original: UsenetSourceConfiguration? = null,
        replacement: UsenetSourceConfiguration? = null
    ) = synchronized(settings) {
        val id = target.profileId
        check(target == current() && settings.syncLink(id) == expected)
        check(original == null || settings.read(id) == original)
        settings.saveSync(id, next, replacement?.takeIf { it != original })
    }

    private suspend fun push(version: Version, payload: JsonObject?): Long? {
        val params = buildJsonObject {
            put("p_profile_id", version.target.profileId)
            put("p_profile_uuid", version.uuid)
            put("p_expected_revision", version.revision)
            put("p_settings", payload ?: JsonNull)
            putSyncOriginClientId(identity)
        }
        val result = withRefresh(version.target) {
            postgrest.rpc("sync_push_usenet_settings", params).decodeList<SavedRevision>()
        }
        return result.singleOrNull()?.revision?.also { check(it > version.revision) }
    }

    private suspend fun <T> withRefresh(target: Target, request: suspend () -> T): T {
        check(target == current())
        return try {
            request()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            if (target != current() || !auth.refreshSessionIfJwtExpired(error)) throw error
            check(target == current())
            request()
        }
    }
}
