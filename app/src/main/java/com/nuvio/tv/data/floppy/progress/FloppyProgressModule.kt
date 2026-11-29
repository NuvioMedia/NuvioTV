package com.nuvio.tv.data.floppy.progress

import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.nuvio.tv.BuildConfig
import com.nuvio.tv.core.tracking.TrackingProgressProvider
import com.nuvio.tv.data.local.ProfileDataStoreFactory
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import okhttp3.OkHttpClient

/** Wraps the repository so Hilt can build it; the provider itself is constructed from [repository]. */
@Singleton
class FloppyProgressSyncRepositoryHolder @Inject constructor(
    session: FloppyProgressSession,
    storage: DataStoreFloppyProgressStorage
) {
    internal val repository = FloppyProgressSyncRepository(
        storage = storage,
        session = session,
        remote = HttpFloppySyncRemote(
            OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .callTimeout(60, TimeUnit.SECONDS)
                .build(),
            BuildConfig.VERSION_NAME
        ),
        coroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    )
}

@Singleton
class DataStoreFloppyProgressStorage @Inject constructor(
    private val factory: ProfileDataStoreFactory
) : FloppyProgressStorage {
    override suspend fun load(profileId: Int): String? = factory.get(profileId, FEATURE).data.first()[CHECKPOINT]

    override suspend fun save(profileId: Int, payload: String) {
        factory.get(profileId, FEATURE).edit { preferences ->
            if (factory.isProfileDeleted(profileId)) throw kotlinx.coroutines.CancellationException("Profile removed")
            preferences[CHECKPOINT] = payload
        }
    }

    override suspend fun remove(profileId: Int) {
        factory.get(profileId, FEATURE).edit { it.remove(CHECKPOINT) }
    }

    private companion object {
        const val FEATURE = "floppy_progress_sync"
        val CHECKPOINT = stringPreferencesKey("checkpoint")
    }
}

/** Registers Floppy as a Watch Progress source without touching the shared tracking module. */
@Module
@InstallIn(SingletonComponent::class)
abstract class FloppyProgressModule {
    @Binds
    @IntoSet
    abstract fun bindFloppyProgressProvider(provider: FloppyTrackingProgressProvider): TrackingProgressProvider

    @Binds
    abstract fun bindFloppyProgressSession(session: FloppyAuthStoreProgressSession): FloppyProgressSession
}
