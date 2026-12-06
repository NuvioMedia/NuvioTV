package com.nuvio.tv.core.sync.androidtv

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.util.Log
import androidx.tvprovider.media.tv.TvContractCompat
import com.nuvio.tv.MainActivity
import com.nuvio.tv.R
import com.nuvio.tv.data.mediaserver.plex.PlexArtworkLink
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "LauncherCatalogChannels"

/**
 * Writes catalog channels to the launcher's TV provider. Only rows whose internal provider id
 * carries [PROVIDER_PREFIX] are touched, so the Continue Watching channel stays with
 * [AndroidTvChannelManager]. Existing channel rows are updated in place, keeping their ids and
 * the user's launcher visibility choices.
 */
@Singleton
class LauncherCatalogChannelPublisher @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val resolver get() = context.contentResolver

    fun isSupported(): Boolean = try {
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
    } catch (_: Exception) {
        false
    }

    suspend fun reconcile(channels: List<LauncherCatalogChannel>) = withContext(Dispatchers.IO) {
        if (!isSupported()) return@withContext
        runCatching { reconcileChannels(channels) }
            .onFailure { Log.w(TAG, "reconcile failed", it) }
    }

    private fun reconcileChannels(channels: List<LauncherCatalogChannel>) {
        val desired = channels.associateBy { PROVIDER_PREFIX + it.key }
        val existing = linkedMapOf<String, MutableList<Long>>()
        val stored = mutableMapOf<Long, Map<String, String?>>()
        val columns = arrayOf(
            TvContractCompat.Channels.COLUMN_TYPE,
            TvContractCompat.Channels.COLUMN_DISPLAY_NAME,
            TvContractCompat.Channels.COLUMN_APP_LINK_INTENT_URI
        )
        resolver.query(
            TvContractCompat.Channels.CONTENT_URI,
            arrayOf(TvContractCompat.Channels._ID, TvContractCompat.Channels.COLUMN_INTERNAL_PROVIDER_ID) + columns,
            null, null, null
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                val key = cursor.getString(1) ?: continue
                if (!key.startsWith(PROVIDER_PREFIX)) continue
                val id = cursor.getLong(0)
                existing.getOrPut(key) { mutableListOf() }.add(id)
                stored[id] = columns.mapIndexed { index, column -> column to cursor.getString(index + 2) }.toMap()
            }
        } ?: error("Cannot query launcher channels")

        for ((key, ids) in existing) {
            val obsolete = if (key in desired) ids.drop(1) else ids
            obsolete.forEach { resolver.delete(TvContractCompat.buildChannelUri(it), null, null) }
        }

        for ((key, channel) in desired) {
            val values = ContentValues().apply {
                put(TvContractCompat.Channels.COLUMN_TYPE, TvContractCompat.Channels.TYPE_PREVIEW)
                put(TvContractCompat.Channels.COLUMN_DISPLAY_NAME, channel.title)
                put(TvContractCompat.Channels.COLUMN_APP_LINK_INTENT_URI, appIntent().toUri(Intent.URI_INTENT_SCHEME))
                put(TvContractCompat.Channels.COLUMN_INTERNAL_PROVIDER_ID, key)
            }
            val channelId = existing[key]?.firstOrNull()?.also { id ->
                if (columns.any { stored[id]?.get(it) != values.getAsString(it) }) {
                    resolver.update(TvContractCompat.buildChannelUri(id), values, null, null)
                }
            } ?: run {
                val uri = resolver.insert(TvContractCompat.Channels.CONTENT_URI, values)
                    ?: error("Cannot create launcher channel")
                ContentUris.parseId(uri).also { id ->
                    writeChannelLogo(id)
                    TvContractCompat.requestChannelBrowsable(context, id)
                    Log.d(TAG, "Created channel id=$id tiles=${channel.tiles.size}")
                }
            }
            reconcilePrograms(channelId, channel.tiles)
        }
    }

    private fun reconcilePrograms(channelId: Long, tiles: List<LauncherCatalogTile>) {
        val columns = arrayOf(
            TvContractCompat.PreviewPrograms.COLUMN_TYPE,
            TvContractCompat.PreviewPrograms.COLUMN_TITLE,
            TvContractCompat.PreviewPrograms.COLUMN_SHORT_DESCRIPTION,
            TvContractCompat.PreviewPrograms.COLUMN_INTENT_URI,
            TvContractCompat.PreviewPrograms.COLUMN_POSTER_ART_URI,
            TvContractCompat.PreviewPrograms.COLUMN_POSTER_ART_ASPECT_RATIO,
            TvContractCompat.PreviewPrograms.COLUMN_WEIGHT
        )
        val existing = linkedMapOf<String, MutableList<Long>>()
        val stored = mutableMapOf<Long, Map<String, String?>>()
        // Fire OS rejects selection clauses on preview_program URIs; filter the channel in memory.
        resolver.query(
            TvContractCompat.PreviewPrograms.CONTENT_URI,
            arrayOf(
                TvContractCompat.PreviewPrograms._ID,
                TvContractCompat.PreviewPrograms.COLUMN_CHANNEL_ID,
                TvContractCompat.PreviewPrograms.COLUMN_INTERNAL_PROVIDER_ID
            ) + columns,
            null, null, null
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                if (cursor.getLong(1) != channelId) continue
                val id = cursor.getLong(0)
                existing.getOrPut(cursor.getString(2).orEmpty()) { mutableListOf() }.add(id)
                stored[id] = columns.mapIndexed { index, column -> column to cursor.getString(index + 3) }.toMap()
            }
        } ?: error("Cannot query launcher programs")

        val desiredKeys = tiles.map(LauncherCatalogChannels::tileKey).toSet()
        for ((key, ids) in existing) {
            if (key !in desiredKeys) {
                ids.forEach { resolver.delete(TvContractCompat.buildPreviewProgramUri(it), null, null) }
            }
        }

        tiles.forEachIndexed { index, tile ->
            val key = LauncherCatalogChannels.tileKey(tile)
            val values = programValues(channelId, key, tile, weight = tiles.size - index)
            val rows = existing[key]
            if (rows.isNullOrEmpty()) {
                resolver.insert(TvContractCompat.PreviewPrograms.CONTENT_URI, values)
                    ?: error("Cannot create launcher program")
            } else {
                if (columns.any { stored[rows.first()]?.get(it) != values.getAsString(it) }) {
                    resolver.update(TvContractCompat.buildPreviewProgramUri(rows.first()), values, null, null)
                }
                rows.drop(1).forEach { resolver.delete(TvContractCompat.buildPreviewProgramUri(it), null, null) }
            }
        }
    }

    private fun programValues(channelId: Long, key: String, tile: LauncherCatalogTile, weight: Int): ContentValues {
        val background = launcherArt(tile.background)
        val artwork = background ?: launcherArt(tile.poster)
        return ContentValues().apply {
            put(TvContractCompat.PreviewPrograms.COLUMN_CHANNEL_ID, channelId)
            put(TvContractCompat.PreviewPrograms.COLUMN_INTERNAL_PROVIDER_ID, key)
            put(
                TvContractCompat.PreviewPrograms.COLUMN_TYPE,
                if (tile.type.equals("movie", ignoreCase = true)) {
                    TvContractCompat.PreviewPrograms.TYPE_MOVIE
                } else {
                    TvContractCompat.PreviewPrograms.TYPE_TV_SERIES
                }
            )
            put(TvContractCompat.PreviewPrograms.COLUMN_TITLE, tile.title)
            put(TvContractCompat.PreviewPrograms.COLUMN_SHORT_DESCRIPTION, tile.description?.takeIf { it.isNotBlank() })
            put(TvContractCompat.PreviewPrograms.COLUMN_INTENT_URI, detailIntent(tile).toUri(Intent.URI_INTENT_SCHEME))
            put(TvContractCompat.PreviewPrograms.COLUMN_POSTER_ART_URI, artwork)
            put(
                TvContractCompat.PreviewPrograms.COLUMN_POSTER_ART_ASPECT_RATIO,
                if (background != null) {
                    TvContractCompat.PreviewPrograms.ASPECT_RATIO_16_9
                } else {
                    TvContractCompat.PreviewPrograms.ASPECT_RATIO_2_3
                }
            )
            put(TvContractCompat.PreviewPrograms.COLUMN_WEIGHT, weight)
        }
    }

    private fun appIntent(): Intent = Intent(context, MainActivity::class.java).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    private fun detailIntent(tile: LauncherCatalogTile): Intent = Intent(context, MainActivity::class.java).apply {
        action = Intent.ACTION_VIEW
        putExtra("contentId", tile.id)
        putExtra("contentType", tile.type)
        putExtra("launchMode", LAUNCH_MODE_DETAIL)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
    }

    private fun writeChannelLogo(channelId: Long) {
        runCatching {
            val bitmap = BitmapFactory.decodeResource(context.resources, R.mipmap.ic_launcher) ?: return
            resolver.openOutputStream(TvContractCompat.buildChannelLogoUri(channelId))
                ?.use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        }.onFailure { Log.w(TAG, "writeChannelLogo failed", it) }
    }

    companion object {
        /**
         * Must not start with the package name: [AndroidTvChannelManager] adopts any channel
         * with that prefix as an orphaned Continue Watching channel.
         */
        const val PROVIDER_PREFIX = "launcher-catalog/"

        /** Opens the title's detail page, also when Nuvio is already running. */
        const val LAUNCH_MODE_DETAIL = "detail"
    }
}

/** Artwork the launcher can load by itself: Plex links need the token the app's image loader adds. */
private fun launcherArt(url: String?): String? = url?.takeIf { it.isNotBlank() && !PlexArtworkLink.needsToken(it) }
