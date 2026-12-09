package com.nuvio.tv.data.local

import android.content.Context
import android.content.ContextWrapper
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ProfileDataStoreFactoryInstrumentedTest {

    @Test
    fun concurrentGetDuringClearProfile_doesNotCreateMultipleActiveDataStores() = runBlocking {
        val targetContext = InstrumentationRegistry.getInstrumentation().targetContext
        val isolatedFilesDir = File(
            targetContext.cacheDir,
            "profile_ds_race_test_${UUID.randomUUID()}"
        ).apply { mkdirs() }
        val isolatedContext = object : ContextWrapper(targetContext) {
            override fun getFilesDir(): File = isolatedFilesDir
            override fun getApplicationContext(): Context = this
        }

        val factory = ProfileDataStoreFactory(isolatedContext)
        val testKey = stringPreferencesKey("entry")
        val featureName = "watch_progress_recent_preferences"

        try {
            repeat(20) { iteration ->
                // Prime the DataStore so OkioStorage registers the file as active.
                factory.get(4, featureName).edit { prefs ->
                    prefs[testKey] = "iteration_$iteration"
                }

                val clearingDone = AtomicBoolean(false)
                coroutineScope {
                    val readerJobs = List(3) {
                        async(Dispatchers.IO) {
                            while (!clearingDone.get()) {
                                try {
                                    factory.get(4, featureName).data.first()
                                } catch (_: CancellationException) {
                                    // Expected when clearProfile cancels the active store's scope.
                                }
                            }
                        }
                    }

                    val clearJob = launch(Dispatchers.IO) {
                        try {
                            factory.clearProfile(4)
                        } finally {
                            clearingDone.set(true)
                        }
                    }

                    clearJob.join()
                    readerJobs.awaitAll()
                }
            }
        } finally {
            runCatching { factory.clearProfile(4) }
            isolatedFilesDir.deleteRecursively()
        }
    }
}
