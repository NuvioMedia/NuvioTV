package com.nuvio.tv.data.floppy

import javax.inject.Inject
import javax.inject.Singleton

/** Reads every saved title (status Planning) for one Floppy connection. */
interface FloppySavedTitlesRemote {
    suspend fun readAll(connection: FloppyLibraryConnection): FloppySavedTitlesSnapshot
}

/**
 * `GET /api/v1/media/?status=planning&limit=50&offset=N`, following `pagination.next` until it is
 * null. Saved titles have no change feed, so this is always a full read. Every request is built
 * from the saved server address; the `next` URL Floppy returns is only read for its offset.
 */
@Singleton
class FloppyApiSavedTitlesRemote @Inject constructor(
    private val api: FloppyApiClient
) : FloppySavedTitlesRemote {
    override suspend fun readAll(connection: FloppyLibraryConnection): FloppySavedTitlesSnapshot {
        val pages = mutableListOf<FloppySavedTitlesPage>()
        var offset = 0
        repeat(MAX_PAGES) {
            val body = api.send(method = FloppyHttpMethod.GET, path = "/api/v1/media/?status=planning&limit=$PAGE_SIZE&offset=$offset").body
            val page = parseFloppySavedTitlesPage(body, offset)
            pages += page
            offset = page.nextOffset ?: return mergeFloppySavedTitlePages(pages)
        }
        throw FloppyMalformedResponseException("Floppy saved titles did not end after $MAX_PAGES pages")
    }

    private companion object {
        const val PAGE_SIZE = 50
        const val MAX_PAGES = 2_000
    }
}
