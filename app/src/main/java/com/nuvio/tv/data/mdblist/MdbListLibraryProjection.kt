package com.nuvio.tv.data.mdblist

import com.nuvio.tv.domain.model.LibraryEntry

internal class MdbListLibraryProjection(snapshot: MdbListLibrarySnapshot) {
    val entries: List<LibraryEntry>
    private val memberships = mutableMapOf<Pair<MdbListItemType, String>, Set<String>>()
    private val savedListKeys = snapshot.lists.mapTo(mutableSetOf(MDBLIST_WATCHLIST_KEY)) { it.key }

    init {
        val index = MdbListMediaIndex(MdbListSyncSnapshot(0))
        snapshot.itemsByList.values.flatten().forEach { index.add(it.type, it.media) }
        val combined = linkedMapOf<String, LibraryEntry>()
        snapshot.itemsByList.forEach { (listKey, items) ->
            items.forEachIndexed { position, item ->
                val media = index.resolve(item.type, item.media.ids)
                val key = "${item.type}:${media.ids.key}"
                val previous = combined[key]
                val listKeys = previous?.listKeys.orEmpty() + listKey
                // Items arrive in the list's saved MDBList order, which is the provider order.
                val ranks = previous?.listRanks.orEmpty() + (listKey to position)
                combined[key] = LibraryEntry(
                    id = media.ids.contentId,
                    type = if (item.type == MdbListItemType.MOVIE) "movie" else "series",
                    name = media.title ?: media.ids.contentId,
                    poster = media.poster,
                    background = media.backdrop,
                    logo = null,
                    description = previous?.description ?: item.description,
                    releaseInfo = media.year?.toString(),
                    imdbRating = null,
                    genres = (previous?.genres.orEmpty() + item.genres).distinct(),
                    addonBaseUrl = null,
                    listKeys = listKeys,
                    listRanks = ranks,
                    listedAt = maxOf(previous?.listedAt ?: 0, item.listedAt),
                    imdbId = media.ids.imdb,
                    tmdbId = media.ids.tmdb?.takeIf { it <= Int.MAX_VALUE }?.toInt(),
                    traktId = media.ids.trakt?.takeIf { it <= Int.MAX_VALUE }?.toInt(),
                    trackingProviderId = "mdblist",
                    trackingProviderItemId = media.ids.mdblist,
                    trackingSourceUrl = media.ids.mdblist?.let { "https://mdblist.com/${if (item.type == MdbListItemType.MOVIE) "movie" else "show"}/$it" },
                    rawPosterUrl = media.poster
                )
                media.ids.aliases().forEach { alias -> memberships[item.type to alias] = listKeys }
            }
        }
        entries = combined.values.toList()
    }

    fun membership(id: String, type: String): Set<String> = memberships[mdbListLibraryType(type) to id].orEmpty()

    fun isSaved(id: String, type: String): Boolean = membership(id, type).any { it in savedListKeys }
}
