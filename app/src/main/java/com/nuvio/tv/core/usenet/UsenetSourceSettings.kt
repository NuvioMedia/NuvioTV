package com.nuvio.tv.core.usenet

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.core.profile.ProfileScopedCredentialStore
import dagger.Lazy
import dagger.hilt.android.qualifiers.ApplicationContext
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Profile-local credentials. Keystore ciphertext is never part of profile/cloud sync. */
@Singleton
class UsenetSourceSettings @Inject constructor(
    @ApplicationContext context: Context,
    private val profiles: Lazy<ProfileManager>
) : ProfileScopedCredentialStore {
    private val preferences = context.getSharedPreferences(UsenetSettings.SOURCE_STORE, Context.MODE_PRIVATE)
    /** Told every provider list read or saved, so a provider's statistics follow it through edits. */
    private val stats = UsenetSourceStats.get(context)
    private val revision = MutableStateFlow(0)
    private val json = Json { ignoreUnknownKeys = true }
    val snapshots get() = combine(profiles.get().activeProfileId, revision) { id, _ -> id to runCatching { read(id) } }

    // Decrypting takes a keystore round trip, and screens read the sources on the main thread:
    // each profile is decrypted once, and every later read is this copy. Guarded by this.
    private val decrypted = HashMap<Int, UsenetSourceConfiguration>()

    @Synchronized
    fun read(profileId: Int = profiles.get().activeProfileId.value): UsenetSourceConfiguration {
        decrypted[profileId]?.let { return it }
        val encrypted = preferences.getString("profile_$profileId", null) ?: return UsenetSourceConfiguration()
        // Do not silently overwrite credentials if the device keystore becomes unavailable.
        val bytes = Base64.decode(encrypted, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
        cipher.updateAAD("profile_$profileId".toByteArray())
        return json.decodeFromString<UsenetSourceConfiguration>(
            cipher.doFinal(bytes.copyOfRange(12, bytes.size)).toString(Charsets.UTF_8)
        ).also {
            decrypted[profileId] = it
            stats.knowProviders(it.providers)
        }
    }

    @Synchronized
    fun update(value: UsenetSourceConfiguration, profileId: Int = profiles.get().activeProfileId.value) {
        check(preferences.edit().putString("profile_$profileId", encrypt(value, profileId)).commit()) {
            "Could not save Usenet sources"
        }
        publish(value, profileId)
    }

    /**
     * Commit both parts together, after validation, re-encryption and a final check that the
     * destination has not changed since preview. No plaintext credentials enter preferences.
     */
    @Synchronized
    internal fun restore(
        plan: UsenetBackup.Plan,
        profileId: Int,
        playback: UsenetSettings,
        allowNewPrivateAccess: Boolean = false,
        persistBackup: (SharedPreferences.Editor) -> Boolean = SharedPreferences.Editor::commit,
        isCurrent: () -> Boolean
    ) = synchronized(playback) {
        // A file cannot grant new access to private network addresses without a separate opt-in.
        val tuning = plan.playback.copy(
            allowPrivateNetwork = plan.playback.allowPrivateNetwork &&
                (plan.previousPlayback.allowPrivateNetwork || allowNewPrivateAccess)
        ).validated()
        val key = "profile_$profileId"
        val encrypted = encrypt(plan.sources, profileId)
        check(isCurrent() && read(profileId) == plan.previousSources && playback.settings.value == plan.previousPlayback)
        val before = preferences.all
        val editor = preferences.edit().putString(key, encrypted).withPlayback(tuning)
            .putBoolean(UsenetSettings.LOW_RAM_PROFILE_MIGRATED, true)
        if (!persistBackup(editor)) {
            // Android may update its in-memory map even when persisting fails. Restore only
            // this profile's ciphertext and playback fields, never any other profile's data.
            val undo = preferences.edit()
            for (name in preferences.all.keys + before.keys) {
                if (name.startsWith("profile_") && name != key) continue
                when (val value = before[name]) {
                    is Int -> undo.putInt(name, value)
                    is String -> undo.putString(name, value)
                    is Boolean -> undo.putBoolean(name, value)
                    null -> undo.remove(name)
                }
            }
            undo.commit()
            error("Could not save Usenet settings")
        }
        publish(plan.sources, profileId)
        playback.publish(tuning)
    }

    private fun encrypt(value: UsenetSourceConfiguration, profileId: Int): String {
        value.validate()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        cipher.updateAAD("profile_$profileId".toByteArray())
        val plain = json.encodeToString(value).toByteArray()
        return try {
            Base64.encodeToString(cipher.iv + cipher.doFinal(plain), Base64.NO_WRAP)
        } finally {
            plain.fill(0)
        }
    }

    private fun publish(value: UsenetSourceConfiguration, profileId: Int) {
        decrypted[profileId] = value
        stats.knowProviders(value.providers)
        revision.value += 1
    }

    @Synchronized
    override fun removeProfile(profileId: Int) {
        // Dropped first: a failed write must not leave removed credentials readable.
        decrypted.remove(profileId)
        check(preferences.edit().remove("profile_$profileId").commit())
        revision.value += 1
    }

    @Synchronized
    override fun clearAllProfiles() {
        decrypted.clear()
        // Device-wide playback settings survive a profile or account reset.
        val editor = preferences.edit()
        preferences.all.keys.filter { it.startsWith("profile_") }.forEach { editor.remove(it) }
        check(editor.commit())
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
