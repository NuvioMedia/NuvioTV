package com.nuvio.tv.core.usenet

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.core.profile.ProfileScopedCredentialStore
import com.nuvio.tv.core.sync.UsenetSyncLink
import dagger.Lazy
import dagger.hilt.android.qualifiers.ApplicationContext
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Singleton
class UsenetSourceSettings @Inject constructor(
    @ApplicationContext context: Context,
    private val profiles: Lazy<ProfileManager>
) : ProfileScopedCredentialStore {
    private val preferences = context.getSharedPreferences("usenet_sources", Context.MODE_PRIVATE)
    /** Told every provider list read or saved, so a provider's statistics follow it through edits. */
    private val stats = UsenetSourceStats.get(context)
    private val revision = MutableStateFlow(0)
    private val changes = MutableSharedFlow<Int>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    internal val localChanges = changes.asSharedFlow()
    private val json = Json { ignoreUnknownKeys = true }
    val snapshots get() = combine(profiles.get().activeProfileId, revision) { id, _ -> id to runCatching { read(id) } }

    // Decrypting takes a keystore round trip, and screens read the sources on the main thread:
    // each profile is decrypted once, and every later read is this copy. Guarded by this.
    private val decrypted = HashMap<Int, UsenetSourceConfiguration>()

    @Synchronized
    fun read(profileId: Int = profiles.get().activeProfileId.value): UsenetSourceConfiguration {
        decrypted[profileId]?.let { return it }
        val stored = decrypt("profile_$profileId") ?: return UsenetSourceConfiguration()
        return json.decodeFromString<UsenetSourceConfiguration>(stored).also {
            decrypted[profileId] = it
            stats.knowProviders(it.providers)
        }
    }

    @Synchronized
    fun update(
        value: UsenetSourceConfiguration,
        profileId: Int = profiles.get().activeProfileId.value,
        expected: UsenetSourceConfiguration? = null
    ) {
        check(expected == null || expected == read(profileId))
        save(profileId, value, preferences.edit())
        changes.tryEmit(profileId)
    }

    @Synchronized
    internal fun syncLink(profileId: Int): UsenetSyncLink? =
        decrypt("sync_$profileId")?.let { json.decodeFromString<UsenetSyncLink>(it) }

    @Synchronized
    internal fun reconcileProfile(profileId: Int, profileUuid: String?): Boolean {
        if (profileUuid.isNullOrBlank()) return false
        val key = "owner_$profileId"
        val owner = preferences.getString(key, null)
        if (owner == profileUuid) return false
        val previous = owner ?: syncLink(profileId)?.profileUuid
        val replaced = previous != null && previous != profileUuid
        if (replaced) {
            removeProfile(profileId)
            changes.tryEmit(profileId)
        }
        check(preferences.edit().putString(key, profileUuid).commit())
        return replaced
    }

    @Synchronized
    internal fun saveSync(profileId: Int, link: UsenetSyncLink?, sources: UsenetSourceConfiguration? = null) {
        val editor = preferences.edit()
        val name = "sync_$profileId"
        if (link == null) editor.remove(name)
        else editor.putString(name, encrypt(name, json.encodeToString(link)))
        if (sources == null) check(editor.commit()) else save(profileId, sources, editor)
    }

    private fun save(profileId: Int, value: UsenetSourceConfiguration, editor: SharedPreferences.Editor) {
        value.validate()
        val name = "profile_$profileId"
        check(editor.putString(name, encrypt(name, json.encodeToString(value))).commit()) {
            "Could not save Usenet sources"
        }
        decrypted[profileId] = value
        stats.knowProviders(value.providers)
        revision.value += 1
    }

    private fun decrypt(name: String): String? {
        val encrypted = preferences.getString(name, null) ?: return null
        val bytes = Base64.decode(encrypted, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
        cipher.updateAAD(name.toByteArray())
        return cipher.doFinal(bytes.copyOfRange(12, bytes.size)).toString(Charsets.UTF_8)
    }

    private fun encrypt(name: String, value: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        cipher.updateAAD(name.toByteArray())
        return Base64.encodeToString(cipher.iv + cipher.doFinal(value.toByteArray()), Base64.NO_WRAP)
    }

    @Synchronized
    override fun removeProfile(profileId: Int) {
        // Dropped first: a failed write must not leave removed credentials readable.
        decrypted.remove(profileId)
        check(preferences.edit().remove("profile_$profileId").remove("sync_$profileId").remove("owner_$profileId").commit())
        revision.value += 1
    }

    @Synchronized
    override fun clearAllProfiles() {
        decrypted.clear()
        check(preferences.edit().clear().commit())
        revision.value += 1
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }

    private companion object { const val KEY_ALIAS = "nuvio_usenet_sources_v1" }
}
