package com.nuvio.tv.domain.model

import androidx.compose.runtime.Immutable
import java.util.Locale

@Immutable
data class Addon(
    val id: String,
    val name: String,
    val displayName: String = name,
    val version: String,
    val description: String?,
    val logo: String?,
    val background: String? = null,
    val baseUrl: String,
    val catalogs: List<CatalogDescriptor>,
    val types: List<ContentType>,
    val rawTypes: List<String> = types.map { it.toApiString() },
    val resources: List<AddonResource>,
    val idPrefixes: List<String> = emptyList(),
    val behaviorHints: AddonBehaviorHints? = null,
    val stremioAddonsConfig: StremioAddonsConfig? = null,
    val manifestLanguage: String? = null,
    val configVersion: Long? = null,
    val timestamp: Long? = null,
    val enabled: Boolean = true
) {
    val isActive: Boolean
        get() = enabled
}

fun List<Addon>.enabledAddons(): List<Addon> =
    filter { it.enabled }

@Immutable
data class CatalogDescriptor(
    val type: ContentType,
    val rawType: String = type.toApiString(),
    val id: String,
    val name: String,
    val extra: List<CatalogExtra> = emptyList(),
    val pageSize: Int? = null,
    val showInHome: Boolean = false,
    val hasExplicitShowInHome: Boolean = false,
    val extraSupported: List<String> = emptyList(),
    val extraRequired: List<String> = emptyList()
) {
    val apiType: String
        get() = rawType.trim().ifBlank { type.toApiString() }

    /** True when the catalog is only usable through search (it has a required "search" extra). */
    fun isSearchOnlyCatalog(): Boolean =
        extra.any { it.name.trim().equals("search", ignoreCase = true) && it.isRequired } ||
            extraRequired.any { it.trim().equals("search", ignoreCase = true) }

    /**
     * True when a required extra has no value Home can send on an unconfigured request.
     * Only defaults that [requiredExtraDefaults] sends count, so a required `search` or `skip`
     * is never treated as satisfied by a manifest default.
     */
    fun hasRequiredExtraWithoutDefault(): Boolean {
        val defaultedExtraNames = requiredExtraDefaults().keys
            .map { it.lowercase(Locale.ROOT) }
            .toSet()
        val requiredExtraNames = extra
            .filter { it.isRequired }
            .map { it.name } + extraRequired
        return requiredExtraNames.any { name ->
            val normalizedName = name.trim().lowercase(Locale.ROOT)
            normalizedName.isNotBlank() && normalizedName !in defaultedExtraNames
        }
    }
}

@Immutable
data class CatalogExtra(
    val name: String,
    val isRequired: Boolean = false,
    val options: List<String>? = null,
    val defaultValue: String? = null,
    val optionsLimit: Int? = null
)

@Immutable
data class AddonResource(
    val name: String,
    val types: List<String>,
    val idPrefixes: List<String>?
)

@Immutable
data class AddonBehaviorHints(
    val configurable: Boolean? = null,
    val configurationRequired: Boolean? = null,
    val newEpisodeNotifications: Boolean? = null
)

@Immutable
data class StremioAddonsConfig(
    val issuer: String? = null,
    val signature: String? = null
)
