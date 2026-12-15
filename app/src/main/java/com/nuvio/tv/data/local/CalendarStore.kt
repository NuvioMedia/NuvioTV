package com.nuvio.tv.data.local

import android.content.Context
import android.util.Log
import com.nuvio.tv.domain.model.CalendarSeries
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
data class CalendarRetry(
    val failures: Int,
    @SerialName("retry_at") val retryAt: Long
)

@Serializable
data class CalendarSnapshot(
    val series: List<CalendarSeries> = emptyList(),
    val cursor: String? = null,
    val pending: Set<String> = emptySet(),
    val retries: Map<String, CalendarRetry> = emptyMap()
)

@OptIn(ExperimentalSerializationApi::class)
@Singleton
class CalendarStore @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
    }
    private val mutex = Mutex()

    suspend fun read(scope: String): CalendarSnapshot = withContext(Dispatchers.IO) {
        mutex.withLock {
            val file = file(scope)
            if (!file.exists()) return@withLock CalendarSnapshot()
            runCatching {
                file.inputStream().buffered().use { json.decodeFromStream(CalendarSnapshot.serializer(), it) }
            }.getOrElse { error ->
                Log.w(TAG, "Failed to read calendar snapshot: ${error.message}")
                CalendarSnapshot()
            }
        }
    }

    suspend fun write(scope: String, snapshot: CalendarSnapshot) = withContext(Dispatchers.IO) {
        mutex.withLock {
            runCatching {
                val target = file(scope)
                target.parentFile?.mkdirs()
                val temporary = File(target.parentFile, "${target.name}.tmp")
                temporary.outputStream().buffered().use {
                    json.encodeToStream(CalendarSnapshot.serializer(), snapshot, it)
                }
                if (!temporary.renameTo(target)) {
                    temporary.copyTo(target, overwrite = true)
                    temporary.delete()
                }
            }.onFailure { error -> Log.w(TAG, "Failed to write calendar snapshot: ${error.message}") }
        }
    }

    private fun file(scope: String): File =
        File(File(context.filesDir, DIRECTORY), "${scope.replace(UNSAFE_FILE_CHARACTERS, "_")}.json")

    companion object {
        const val DIRECTORY = "calendar"
        private const val TAG = "CalendarStore"
        private val UNSAFE_FILE_CHARACTERS = Regex("[^A-Za-z0-9_-]")
    }
}
