package com.nuvio.tv.domain.model

import java.util.Locale

private const val DEFAULT_SKIP_STEP = 100

/**
 * Whether this catalog supports a given extra argument (e.g. "skip", "search", "genre").
 *
 * Stremio manifests declare extras in either:
 * - full form: `extra: [{ "name": "skip" }, ...]`
 * - short form: `extraSupported: ["skip", ...]` / `extraRequired: [...]`
 *
 * Both must be checked; otherwise short-form catalogs never paginate (hasMore stays false
 * after the first batch).
 */
fun CatalogDescriptor.supportsExtra(name: String): Boolean {
    if (extra.any { it.name.equals(name, ignoreCase = true) }) return true
    if (extraSupported.any { it.equals(name, ignoreCase = true) }) return true
    if (extraRequired.any { it.equals(name, ignoreCase = true) }) return true
    return false
}

/**
 * Manifest `default` values for required extras, so Home can request a catalog that needs
 * one (e.g. a required `genre`) without user input. An extra counts as required when it is
 * marked `isRequired` or listed in short-form `extraRequired`; the default may sit on either
 * entry. Optional extras, `search` and `skip` are never filled in from defaults.
 */
fun CatalogDescriptor.requiredExtraDefaults(): Map<String, String> {
    val requiredNames = (extra.filter { it.isRequired }.map { it.name } + extraRequired)
        .map { it.trim().lowercase(Locale.ROOT) }
        .filter { it.isNotEmpty() && it != "search" && it != "skip" }
        .toSet()
    if (requiredNames.isEmpty()) return emptyMap()
    return extra
        .filter { it.name.trim().lowercase(Locale.ROOT) in requiredNames && !it.defaultValue.isNullOrBlank() }
        .sortedByDescending { it.isRequired }
        .distinctBy { it.name.trim().lowercase(Locale.ROOT) }
        .associate { it.name.trim() to it.defaultValue!! }
}

/** Whether Home can request this catalog without a user-provided extra value. */
fun CatalogDescriptor.isHomeRequestEligible(): Boolean {
    if (isSearchOnlyCatalog()) return false
    if (hasExplicitShowInHome && showInHome) return true
    return !hasRequiredExtraWithoutDefault()
}

fun CatalogDescriptor.skipStep(defaultStep: Int = DEFAULT_SKIP_STEP): Int {
    if (pageSize != null && pageSize > 0) return pageSize
    // Prefer step inferred from skip extra options when present (e.g. ["0","50","100"]).
    val skipExtra = extra.firstOrNull { it.name.equals("skip", ignoreCase = true) }
    val numericOptions = skipExtra?.options
        .orEmpty()
        .mapNotNull { it.trim().toIntOrNull() }
        .filter { it >= 0 }
        .distinct()
        .sorted()
    if (numericOptions.size >= 2) {
        val step = numericOptions
            .zipWithNext()
            .mapNotNull { (a, b) -> (b - a).takeIf { it > 0 } }
            .minOrNull()
        if (step != null && step > 0) return step
    }
    return defaultStep
}
