package com.nuvio.tv.core.sync

import android.util.Log
import com.nuvio.tv.core.auth.AuthManager
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.data.local.AddonPreferences
import com.nuvio.tv.data.remote.supabase.SupabaseAddon
import com.nuvio.tv.data.remote.supabase.SyncOverviewResponse
import io.github.jan.supabase.postgrest.Postgrest
import io.github.jan.supabase.postgrest.query.Count
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "AddonSyncService"

@Singleton
class AddonSyncService @Inject constructor(
    private val postgrest: Postgrest,
    private val authManager: AuthManager,
    private val addonPreferences: AddonPreferences,
    private val profileManager: ProfileManager,
    private val syncClientIdentity: SyncClientIdentity
) {
    private suspend fun <T> withJwtRefreshRetry(block: suspend () -> T): T {
        return try {
            block()
        } catch (e: Exception) {
            if (!authManager.refreshSessionIfJwtExpired(e)) throw e
            block()
        }
    }

    /**
     * Push local addon URLs to Supabase via RPC.
     * Uses a SECURITY DEFINER function to handle RLS for linked devices.
     */
    suspend fun pushToRemote(profileId: Int, allowEmpty: Boolean): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val profile = profileManager.profiles.value.firstOrNull { it.id == profileId }
            if (profile == null || (!profile.isPrimary && profile.usesPrimaryAddons)) {
                return@withContext Result.success(Unit)
            }

            val (localUrls, userSetNames, enabledStates) = addonPreferences.readForSync(profileId)
            if (!allowEmpty && localUrls.isEmpty()) return@withContext Result.success(Unit)
            Log.d(TAG, "pushToRemote: localUrls count=${localUrls.size} for profile $profileId")

            val params = buildJsonObject {
                put("p_addons", buildJsonArray {
                    localUrls.forEachIndexed { index, url ->
                        val canonicalUrl = canonicalizeUrl(url)
                        addJsonObject {
                            put("url", url)
                            put("sort_order", index)
                            put("enabled", enabledStates[canonicalUrl] ?: true)
                            val name = userSetNames[canonicalUrl] ?: userSetNames[url]
                            if (!name.isNullOrBlank()) {
                                put("name", name)
                            }
                        }
                    }
                })
                put("p_profile_id", profileId)
                putSyncOriginClientId(syncClientIdentity)
            }
            Log.d(TAG, "pushToRemote: calling RPC sync_push_addons with profile_id=$profileId")
            withJwtRefreshRetry {
                postgrest.rpc("sync_push_addons", params)
            }

            Log.d(TAG, "Pushed ${localUrls.size} addons to remote for profile $profileId")
            Result.success(Unit)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to push addons to remote", e)
            Result.failure(e)
        }
    }

    internal suspend fun getRemoteAddons(
        profileId: Int,
        verifyEmpty: Boolean
    ): List<SupabaseAddon> = withContext(Dispatchers.IO) {
        val accountId = authManager.currentUserId
        val ownerId = checkNotNull(authManager.getEffectiveUserId(fallbackToOwnIdOnFailure = false)) {
            "Unable to resolve sync owner for addon sync"
        }
        val response = withJwtRefreshRetry {
            postgrest.from("addons").select {
                filter {
                    eq("user_id", ownerId)
                    eq("profile_id", profileId)
                }
                count(Count.EXACT)
            }
        }
        val addons = response.decodeList<SupabaseAddon>()
        response.countOrNull()?.let { total ->
            check(total == addons.size.toLong()) { "Incomplete add-on list for profile $profileId" }
        }
        check(addons.all { it.userId == ownerId && it.profileId == profileId && canonicalizeUrl(it.url).isNotBlank() }) {
            "Invalid add-on list for profile $profileId"
        }
        if (addons.isEmpty() && verifyEmpty) {
            val overview = withJwtRefreshRetry {
                postgrest.rpc("get_sync_overview").decodeAs<SyncOverviewResponse>()
            }
            val key = profileId.toString()
            check(key in overview.profiles && (overview.addons[key] ?: 0) == 0) {
                "Could not confirm empty add-on list for profile $profileId"
            }
        }
        check(accountId == authManager.currentUserId) { "Account changed during add-on sync" }
        addons.sortedBy { it.sortOrder }
    }

    private fun canonicalizeUrl(url: String): String {
        val trimmed = url.trim().trimEnd('/')
        val queryStart = trimmed.indexOf('?')
        val path = if (queryStart >= 0) trimmed.substring(0, queryStart) else trimmed
        val query = if (queryStart >= 0) trimmed.substring(queryStart) else ""
        val cleanPath = if (path.endsWith("/manifest.json", ignoreCase = true)) {
            path.dropLast("/manifest.json".length).trimEnd('/')
        } else {
            path.trimEnd('/')
        }
        return cleanPath + query
    }
}
