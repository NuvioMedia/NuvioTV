package com.nuvio.tv.data.repository

import com.nuvio.tv.data.local.TraktLibraryDiskSnapshot
import com.nuvio.tv.data.local.TraktLibraryStorage
import java.util.concurrent.ConcurrentHashMap
import kotlinx.serialization.json.Json

class FakeTraktLibraryStorage : TraktLibraryStorage {
    private val payloads = ConcurrentHashMap<Int, String>()
    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun load(profileId: Int): String? = payloads[profileId]

    override suspend fun save(profileId: Int, payload: String) {
        payloads[profileId] = payload
    }

    override suspend fun remove(profileId: Int) {
        payloads.remove(profileId)
    }

    fun read(profileId: Int): TraktLibraryDiskSnapshot? =
        payloads[profileId]?.let { json.decodeFromString(TraktLibraryDiskSnapshot.serializer(), it) }
}
