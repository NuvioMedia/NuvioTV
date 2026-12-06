package com.nuvio.tv.core.sync.androidtv

import com.nuvio.tv.domain.model.Addon
import com.nuvio.tv.domain.model.CatalogDescriptor
import com.nuvio.tv.domain.model.MetaPreview
import java.security.MessageDigest
import java.util.Locale

/** An addon catalog that can be published as its own Android TV launcher channel. */
data class LauncherCatalogChoice(
    val key: String,
    val addon: Addon,
    val catalog: CatalogDescriptor,
    val extraArgs: Map<String, String>
) {
    val addonKey: String get() = LauncherCatalogChannels.addonKey(addon)
    val channelTitle: String get() = "${catalog.name} · ${addon.displayName}"
}

/** One title on a launcher catalog channel. Opens the title's detail page. */
data class LauncherCatalogTile(
    val id: String,
    val type: String,
    val title: String,
    val poster: String?,
    val background: String?,
    val description: String?
)

data class LauncherCatalogChannel(
    val key: String,
    val title: String,
    val tiles: List<LauncherCatalogTile>
)

/** Pure rules for launcher catalog channels: which catalogs qualify, identity, and tile lists. */
object LauncherCatalogChannels {
    const val MAX_TILES = 100

    /**
     * Catalogs of enabled addons that can produce an unfiltered row. Catalogs that need a
     * search term or another argument without an addon-provided default are left out.
     */
    fun choices(addons: List<Addon>): List<LauncherCatalogChoice> = buildList {
        for (addon in addons) {
            if (!addon.enabled) continue
            for (catalog in addon.catalogs) {
                val defaults = catalog.extra
                    .mapNotNull { extra -> extra.defaultValue?.let { extra.name to it } }
                    .toMap()
                    .toMutableMap()
                val required = (catalog.extraRequired + catalog.extra.filter { it.isRequired }.map { it.name }).toSet()
                if (required.any { it != "skip" && it !in defaults }) continue
                if ("skip" in required) defaults["skip"] = "0"
                add(LauncherCatalogChoice(catalogKey(addon, catalog), addon, catalog, defaults))
            }
        }
    }

    fun catalogKey(addon: Addon, catalog: CatalogDescriptor): String =
        "catalog:" + sha256(addon.baseUrl.trimEnd('/'), addon.id, catalog.apiType, catalog.id)

    fun addonKey(addon: Addon): String = "addon:" + sha256(addon.baseUrl.trimEnd('/'), addon.id)

    fun tileKey(tile: LauncherCatalogTile): String = "tile:" + sha256(tile.type, tile.id)

    fun tiles(items: List<MetaPreview>): List<LauncherCatalogTile> = items.asSequence()
        .map { item ->
            LauncherCatalogTile(
                id = item.id,
                type = item.apiType,
                title = item.name,
                poster = item.poster,
                background = item.background,
                description = item.description
            )
        }
        .filter { it.id.isNotBlank() && !it.id.startsWith("__placeholder_") && it.title.isNotBlank() }
        .distinctBy { it.type.lowercase(Locale.ROOT) to it.id }
        .take(MAX_TILES)
        .toList()

    private fun sha256(vararg parts: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(parts.joinToString("\u0000").toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
}
