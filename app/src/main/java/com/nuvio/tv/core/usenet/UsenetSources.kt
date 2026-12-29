package com.nuvio.tv.core.usenet

import com.nuvio.tv.R
import com.nuvio.tv.core.streams.StreamRankingSettings
import java.net.URI
import java.net.URLEncoder
import java.util.UUID
import kotlinx.serialization.Serializable
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

@Serializable
data class UsenetProvider(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "",
    val host: String = "",
    val port: Int = 563,
    val tls: Boolean = true,
    val username: String = "",
    val password: String = "",
    val connections: Int = 20,
    val enabled: Boolean = true,
    /** Equal priorities share article traffic; lower priorities only fill missing articles. */
    val priority: Int = 1
) {
    fun validate() {
        require(name.isNotBlank() && host.isNotBlank()) { "Name and server host are required" }
        require(port in 1..65535 && connections in 1..4096) { "Invalid port or connection limit" }
        require(priority in USENET_PRIORITIES) { "Invalid priority" }
        require(!host.contains(Regex("[\\s/@?#]"))) { "Enter a server host without a URL or port" }
        require(!username.contains(':') && !(username + password).contains(Regex("[\\r\\n\\u0000]"))) {
            "Invalid provider credentials"
        }
        URI(serverUrl()) // Also validates IPv6 and host syntax.
    }

    fun serverUrl(): String {
        val authority = if (host.contains(':')) "[${host.removeSurrounding("[", "]")}]" else host
        val credentials = if (username.isNotEmpty() || password.isNotEmpty()) {
            "${encode(username)}:${encode(password)}@"
        } else ""
        return "${if (tls) "nntps" else "nntp"}://$credentials$authority:$port/$connections?priority=$priority"
    }

    override fun toString() = "UsenetProvider(id=$id, enabled=$enabled)"
}

@Serializable
data class UsenetIndexer(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "",
    /** The indexer's URL; [apiPath] is appended to it. */
    val apiUrl: String = "",
    val apiKey: String = "",
    val enabled: Boolean = true,
    /** Equal priorities are searched together; lower priorities only when higher ones find nothing. */
    val priority: Int = 1,
    /**
     * Path of the Newznab API under [apiUrl], usually /api. New indexers start with /api; indexers
     * saved before this field existed have none, because their URL is already the complete endpoint.
     */
    val apiPath: String = "",
    /** Null uses the global fetch setting; zero reads all pages. Independent of the display limit. */
    val fetchResultsLimit: Int? = null,
    val searchMode: UsenetSearchMode = UsenetSearchMode.AUTO,
    val strictTitleMatching: Boolean = false,
    val rejectConflictingIds: Boolean = true,
    /** Sent with searches, capability checks and tests of this indexer; blank uses the global Search/API User-Agent. */
    val searchUserAgent: String = "",
    /**
     * Sent when the engine downloads this indexer's NZBs; blank uses the global NZB download
     * User-Agent. An addon's own User-Agent still comes first for the addon's results.
     */
    val downloadUserAgent: String = "",
    /** Newznab categories searched for movies, comma-separated; blank searches [DEFAULT_MOVIE_CATEGORIES]. */
    val movieCategories: String = "",
    /** Newznab categories searched for series, comma-separated; blank searches [DEFAULT_TV_CATEGORIES]. */
    val tvCategories: String = "",
    /** Seconds a request to this indexer may take; null keeps [DEFAULT_TIMEOUT_SECONDS]. */
    val timeoutSeconds: Int? = null
) {
    /**
     * The categories searched for series or movies. Indexers that file regional releases under their
     * own top-level categories, outside 2000 and 5000, are only searched there when listed here.
     */
    fun categories(series: Boolean): String =
        normalizedCategories(if (series) tvCategories else movieCategories)
            .ifEmpty { if (series) DEFAULT_TV_CATEGORIES else DEFAULT_MOVIE_CATEGORIES }

    /** The User-Agent of a search request, from [searchUserAgent] or else [global]. */
    fun searchAgent(global: String): String = searchUserAgent.trim().ifEmpty { global }

    /**
     * The Newznab endpoint: [apiUrl] with [apiPath] appended, keeping the URL's query parameters.
     * A URL that already ends with the path is used as is, so a pasted complete endpoint still works.
     */
    fun endpointUrl(): HttpUrl? {
        val url = apiUrl.trim().toHttpUrlOrNull() ?: return null
        val path = apiPath.trim().trim('/')
        if (path.isEmpty()) return url
        val segments = path.split('/')
        if (url.pathSegments.filter { it.isNotEmpty() }.takeLast(segments.size) == segments) return url
        return url.newBuilder().addPathSegments(path).build()
    }

    /** [endpointUrl] as text; the URL as entered while it is invalid or has no path to add. */
    val endpoint: String get() = if (apiPath.isBlank()) apiUrl else endpointUrl()?.toString() ?: apiUrl

    fun validate() {
        val url = endpointUrl()
        require(name.isNotBlank() && url != null) { "A name and valid HTTP(S) API URL are required" }
        require(priority in USENET_PRIORITIES) { "Invalid priority" }
        require(fetchResultsLimit == null || fetchResultsLimit in 0..UsenetSourceConfiguration.MAX_INDEXER_RESULTS) {
            "Invalid fetch limit"
        }
        require(!apiPath.contains(Regex("[?#\\\\\\s]")) && apiPath.split('/').none { it == "." || it == ".." }) {
            "Enter an API path such as /api"
        }
        require(url.username.isEmpty() && url.password.isEmpty() && url.fragment == null) {
            "Use an API URL without user credentials or a fragment"
        }
        require(isValidUserAgent(searchUserAgent.trim()) && isValidUserAgent(downloadUserAgent.trim())) {
            "Invalid User-Agent"
        }
        require(isValidCategories(movieCategories) && isValidCategories(tvCategories)) {
            "Enter category numbers separated by commas"
        }
        require(timeoutSeconds == null || timeoutSeconds in TIMEOUT_RANGE) { "Invalid timeout" }
    }

    override fun toString() = "UsenetIndexer(id=$id, enabled=$enabled)"

    companion object {
        const val DEFAULT_MOVIE_CATEGORIES = "2000"
        const val DEFAULT_TV_CATEGORIES = "5000"
        /** The whole time a request may take when the indexer sets none. */
        const val DEFAULT_TIMEOUT_SECONDS = 25
        val TIMEOUT_CHOICES = listOf(5, 10, 15, 20, 30, 45, 60, 90)
        val TIMEOUT_RANGE = 1..120
        private const val MAX_CATEGORIES = 32
        private val CATEGORY = Regex("\\d{1,7}")

        /** "2000, 2100," as "2000,2100"; blank when nothing is listed. */
        fun normalizedCategories(value: String): String =
            value.split(',').map { it.trim() }.filter { it.isNotEmpty() }.distinct().joinToString(",")

        /** Blank, or up to [MAX_CATEGORIES] category numbers separated by commas. */
        fun isValidCategories(value: String): Boolean {
            val categories = value.split(',').map { it.trim() }.filter { it.isNotEmpty() }
            return categories.size <= MAX_CATEGORIES && categories.all { CATEGORY.matches(it) }
        }
    }
}

@Serializable
enum class UsenetSearchMode { AUTO, FORCED_QUERY, BOTH }

@Serializable
enum class UsenetSort { QUALITY, LARGEST, SMALLEST, NEWEST, INDEXER }

@Serializable
data class UsenetSourceConfiguration(
    val enabled: Boolean = false,
    /** Set once the notice shown before the first switch-on in this profile was accepted. */
    val firstUseAccepted: Boolean = false,
    val providers: List<UsenetProvider> = emptyList(),
    val indexers: List<UsenetIndexer> = emptyList(),
    val sort: UsenetSort = UsenetSort.QUALITY,
    /** Missing in existing settings: retain their exact ordering until a profile is chosen. */
    val ranking: StreamRankingSettings = StreamRankingSettings(),
    val minResolution: Int = 0,
    val maxSizeGb: Int = 0,
    val maxAgeDays: Int = 0,
    /** [UNLIMITED_RESULTS] lists every result. */
    val maxResults: Int = 50,
    /**
     * Default fetch allowance for indexers without an override. [AUTO_INDEXER_RESULTS] follows
     * [maxResults] as before; a number caps the pages read, each an API hit on most indexers.
     */
    val indexerResultsLimit: Int = DEFAULT_INDEXER_RESULTS,
    val excludeLowQuality: Boolean = true,
    /** On: whole Blu-ray and DVD releases are hidden. Off by default: a Blu-ray plays from its feature clip. */
    val excludeFullDisc: Boolean = false,
    /** On (default in this fork): releases the indexer marks passworded are listed too. Playback needs the password in the NZB head. */
    val showPasswordedNzbs: Boolean = true,
    /** On: lower indexer priorities are only searched when higher ones find nothing. */
    val indexerFallback: Boolean = false,
    /** On: a release found by several indexers is shown once, from the highest priority. */
    val hideDuplicates: Boolean = false,
    /** On: each result shows its release name above its size, age and indexer. */
    val showReleaseNames: Boolean = true,
    /** On: the stream formatter's templates, which debrid results use, name and describe each result instead. */
    val useStreamFormatter: Boolean = false,
    /** On: releases that played recently are listed first, whatever the sort; fallback reaches them first too. */
    val availableFirst: Boolean = false,
    /** On: results show as each indexer answers. Off: the list shows once all answered, or after a short wait. */
    val progressiveResults: Boolean = false,
    /** Null: after every addon. Otherwise the URLs of the addons placed above it; see [BuiltInUsenetOrder]. */
    val addonsAbove: List<String>? = null,
    // Single selections saved by older versions.
    val preferredAudioLanguage: String? = null,
    val preferredSubtitleLanguage: String? = null,
    val audioLanguageFilters: UsenetFilterRules? = null,
    val subtitleLanguageFilters: UsenetFilterRules? = null,
    val categoryFilters: Map<UsenetCriterion, UsenetFilterRules> = emptyMap(),
    val sortPriority: List<UsenetCriterion>? = null,
    val smallestFirst: Boolean = false,
    val oldestFirst: Boolean = false,
    val addonNameFormat: String = DEFAULT_USENET_ADDON_NAME_FORMAT,
    val customAddonName: String = ""
) {
    val audioRules get() = audioLanguageFilters ?: UsenetFilterRules(preferred = listOfNotNull(preferredAudioLanguage))
    val subtitleRules get() = subtitleLanguageFilters ?: UsenetFilterRules(preferred = listOfNotNull(preferredSubtitleLanguage))

    fun rules(key: UsenetCriterion): UsenetFilterRules = when (key) {
        UsenetCriterion.AUDIO_LANGUAGE -> audioRules
        UsenetCriterion.SUBTITLE_LANGUAGE -> subtitleRules
        UsenetCriterion.INDEXER -> categoryFilters[key]?.let { saved ->
            val ids = indexers.map { it.id }.toSet()
            saved.copy(required = saved.required.filter(ids::contains), excluded = saved.excluded.filter(ids::contains),
                included = saved.included.filter(ids::contains), preferred = saved.preferred.filter(ids::contains))
        } ?: UsenetFilterRules()
        else -> categoryFilters[key] ?: UsenetFilterRules()
    }

    val effectivePriority: List<UsenetCriterion> get() = sortPriority?.distinct() ?: (
        listOf(UsenetCriterion.AUDIO_LANGUAGE, UsenetCriterion.SUBTITLE_LANGUAGE) +
            UsenetCriterion.entries.filter { it.categorical && !it.language }
        ).filter { rules(it).let { rule -> rule.sortEnabled && rule.preferred.isNotEmpty() } }

    fun withRules(key: UsenetCriterion, value: UsenetFilterRules): UsenetSourceConfiguration {
        val updated = when (key) {
            UsenetCriterion.AUDIO_LANGUAGE -> copy(audioLanguageFilters = value, preferredAudioLanguage = null)
            UsenetCriterion.SUBTITLE_LANGUAGE -> copy(subtitleLanguageFilters = value, preferredSubtitleLanguage = null)
            else -> copy(categoryFilters = categoryFilters + (key to value))
        }
        // A newly chosen preference joins the end of an explicitly ordered list.
        return if (sortPriority != null && key !in sortPriority && rules(key).preferred.isEmpty() && value.preferred.isNotEmpty())
            updated.copy(sortPriority = sortPriority + key) else updated
    }

    val ready: Boolean get() = enabled && providers.any { it.enabled } && indexers.any { it.enabled }

    /** Has a provider and an indexer, so it can be listed among the addons even while switched off. */
    val configured: Boolean get() = providers.isNotEmpty() && indexers.isNotEmpty()

    /** How many results are listed. */
    val resultLimit: Int get() = if (maxResults == UNLIMITED_RESULTS) Int.MAX_VALUE else maxResults

    /**
     * Resolves the global fallback. Auto requests at least 200, increasing with the display limit;
     * with an unlimited display it requests [MAX_INDEXER_RESULTS]. Per-indexer overrides, including
     * truly unlimited fetching, are resolved by [indexerResults].
     */
    val indexerResults: Int get() = when {
        indexerResultsLimit in 1..MAX_INDEXER_RESULTS -> indexerResultsLimit
        maxResults == UNLIMITED_RESULTS -> MAX_INDEXER_RESULTS
        else -> maxOf(DEFAULT_INDEXER_RESULTS, maxResults)
    }

    /** Zero means unlimited fetching, independently of how many results are listed. */
    fun indexerResults(indexer: UsenetIndexer): Int = indexer.fetchResultsLimit ?: indexerResults

    /** The enabled providers, as the engine is given them. */
    fun servers(): List<String> = providers.filter { it.enabled }.map { it.serverUrl() }

    /** List order is the hierarchy: by priority, then by the user's order within a priority. */
    fun normalized() = copy(providers = providers.sortedBy { it.priority }, indexers = indexers.sortedBy { it.priority })

    fun validate() {
        ranking.validate()
        require(providers.size <= 64 && indexers.size <= 20) { "Too many providers or indexers" }
        require(providers.map { it.id }.distinct().size == providers.size)
        require(indexers.map { it.id }.distinct().size == indexers.size)
        providers.forEach { it.validate() }
        indexers.forEach { it.validate() }
        require(providers.filter { it.enabled }.sumOf { it.connections } <= 4096) { "Total connections exceed 4096" }
        require(minResolution in listOf(0, 480, 720, 1080, 2160))
        require(maxSizeGb in 0..1000 && maxAgeDays in 0..10000 &&
            (maxResults == UNLIMITED_RESULTS || maxResults in 1..MAX_LISTED_RESULTS) &&
            indexerResultsLimit in AUTO_INDEXER_RESULTS..MAX_INDEXER_RESULTS)
        require((addonsAbove?.size ?: 0) <= 500) { "Too many addons above built-in Usenet" }
    }

    companion object {
        const val UNLIMITED_RESULTS = 0
        const val MAX_LISTED_RESULTS = 500
        const val DEFAULT_INDEXER_RESULTS = 200
        const val MAX_INDEXER_RESULTS = 1000
        const val AUTO_INDEXER_RESULTS = 0
        /** The choices offered for [indexerResultsLimit]; indexers send at most 100 per page. */
        val INDEXER_RESULT_CHOICES = listOf(100, 200, 500, MAX_INDEXER_RESULTS)
    }
}

/** The usual Newznab API path, filled in for new indexers. */
const val DEFAULT_API_PATH = "/api"

/** Replaces the element with the same id as [value], or adds it at the end. */
internal fun <T> List<T>.replaceOrAdd(value: T, id: (T) -> String): List<T> =
    if (any { id(it) == id(value) }) map { if (id(it) == id(value)) value else it } else this + value

/** 1 is the highest priority. */
val USENET_PRIORITIES = 1..5

internal const val DEFAULT_USENET_ADDON_NAME_FORMAT = "{indexer.name}"
internal const val LEGACY_USENET_INDEXER_NAME_TOKEN = "{indexer}"

@Serializable
data class UsenetIndexerMetadata(
    val name: String? = null,
    val aggregator: String? = null,
    val host: String? = null,
    val url: String? = null,
    val tagline: String? = null
)

internal enum class UsenetIndexerVariable(val token: String, val descriptionRes: Int) {
    CUSTOM_NAME("{indexer.customName}", R.string.usenet_indexer_variable_custom_name),
    NAME(DEFAULT_USENET_ADDON_NAME_FORMAT, R.string.usenet_indexer_variable_name),
    AGGREGATOR("{indexer.aggregator}", R.string.usenet_indexer_variable_aggregator),
    HOST("{indexer.host}", R.string.usenet_indexer_variable_host),
    URL("{indexer.url}", R.string.usenet_indexer_variable_url),
    TAGLINE("{indexer.tagline}", R.string.usenet_indexer_variable_tagline)
}

internal fun usenetIndexerPreviewMetadata(tagline: String) = UsenetIndexerMetadata(
    name = "altHUB",
    aggregator = "NZBHydra2",
    host = "hydra.example.com",
    url = "https://hydra.example.com",
    tagline = tagline
)

private val indexerVariablePattern = Regex("\\{indexer(?:\\.[a-zA-Z]+)?\\}")

internal fun normalizeUsenetAddonNameFormat(format: String): String =
    format.trim().ifEmpty { DEFAULT_USENET_ADDON_NAME_FORMAT }

internal fun formatUsenetAddonName(format: String, customName: String, indexer: UsenetIndexerMetadata): String {
    val name = indexer.name ?: customName
    val template = normalizeUsenetAddonNameFormat(format)
    return indexerVariablePattern.replace(template) { match ->
        when (match.value) {
            LEGACY_USENET_INDEXER_NAME_TOKEN, UsenetIndexerVariable.CUSTOM_NAME.token -> customName
            UsenetIndexerVariable.NAME.token -> name
            UsenetIndexerVariable.AGGREGATOR.token -> indexer.aggregator.orEmpty()
            UsenetIndexerVariable.HOST.token -> indexer.host.orEmpty()
            UsenetIndexerVariable.URL.token -> indexer.url.orEmpty()
            UsenetIndexerVariable.TAGLINE.token -> indexer.tagline.orEmpty()
            else -> match.value
        }
    }.trim().ifEmpty { name }
}

private fun encode(value: String) = URLEncoder.encode(value, "UTF-8").replace("+", "%20")
