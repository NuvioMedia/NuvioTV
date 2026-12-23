package com.nuvio.tv.core.server

import com.nuvio.tv.core.streams.*
import com.nuvio.tv.core.usenet.*
import kotlinx.serialization.Serializable

@Serializable internal data class PhoneRankingPreset(
    val id: StreamRankingPreset,
    val name: String,
    val description: String,
    val profile: StreamRankingProfile
)
@Serializable internal data class PhoneFilterSettings(
    val categories: Map<UsenetCriterion, UsenetFilterRules>,
    val priority: List<UsenetCriterion>,
    val smallestFirst: Boolean,
    val oldestFirst: Boolean
) {
    fun applyTo(config: UsenetSourceConfiguration): UsenetSourceConfiguration {
        require(priority == priority.distinct()) { "Each sort criterion can appear once" }
        var result = config
        for ((key, rules) in categories) {
            require(key.categorical) { "Invalid filter category" }
            for (values in listOf(rules.required, rules.excluded, rules.included, rules.preferred)) {
                require(values.size <= 256 && values.distinct().size == values.size &&
                    values.all { it.isNotBlank() && it.length <= 128 }) { "Invalid filter values" }
            }
            result = result.withRules(key, rules)
        }
        return result.copy(sortPriority = priority, smallestFirst = smallestFirst, oldestFirst = oldestFirst)
    }

    companion object {
        fun from(config: UsenetSourceConfiguration) = PhoneFilterSettings(
            UsenetCriterion.entries.filter { it.categorical }.associateWith(config::rules),
            config.effectivePriority, config.smallestFirst, config.oldestFirst)
    }
}
@Serializable internal data class PhoneFilterEdit(val filters: PhoneFilterSettings? = null)
@Serializable internal data class PhoneFilterCategory(val key: UsenetCriterion, val name: String, val choices: List<UsenetFilterOption>)
@Serializable internal data class PhoneRanking(
    val settings: StreamRankingSettings,
    val profile: StreamRankingProfile,
    val presets: List<PhoneRankingPreset>,
    val languages: List<PhoneRankingLanguage> = emptyList(),
    val filters: PhoneFilterSettings? = null,
    val criteria: List<PhoneFilterCategory> = emptyList()
)
@Serializable internal data class PhoneRankingLanguage(val code: String, val name: String)
@Serializable internal data class RankingPreviewSample(
    val title: String,
    val sizeGb: Double? = null,
    val ageDays: Double? = null,
    val indexer: String = ""
)
@Serializable internal data class RankingPreviewRequest(
    val settings: StreamRankingSettings,
    val samples: List<RankingPreviewSample>,
    val mediaType: String = "movie",
    val filters: PhoneFilterSettings? = null
) {
    fun validate() {
        settings.validate()
        require(mediaType in listOf("movie", "series")) { "Choose movies or episodes" }
        require(samples.size in 1..50) { "Preview between 1 and 50 releases" }
        samples.forEach {
            require(it.title.isNotBlank() && it.title.length <= 2048 && it.indexer.length <= 80) { "A sample title is missing or too long" }
            require(it.sizeGb == null || it.sizeGb.isFinite() && it.sizeGb in 0.0..10000.0) { "Sample sizes must be between 0 and 10000 GB" }
            require(it.ageDays == null || it.ageDays.isFinite() && it.ageDays in 0.0..100000.0) { "Sample ages must be between 0 and 100000 days" }
        }
    }
}
@Serializable internal data class RankingPreviewRow(
    val title: String, val score: Int, val tier: String?, val matches: List<String>, val overflow: Boolean
)
@Serializable internal data class RankingPreview(val results: List<RankingPreviewRow>, val excluded: List<String>, val profile: StreamRankingProfile)

internal object UsenetRankingPhone {
    /** A native equivalent of the original comparator, for editing/previewing an existing setup. */
    fun original(sort: UsenetSort): StreamRankingProfile {
        val primary = when (sort) {
            UsenetSort.QUALITY -> listOf(StreamRankingSort(StreamRankingKey.RESOLUTION), StreamRankingSort(StreamRankingKey.SIZE))
            UsenetSort.LARGEST -> listOf(StreamRankingSort(StreamRankingKey.SIZE))
            UsenetSort.SMALLEST -> listOf(StreamRankingSort(StreamRankingKey.SIZE, false))
            UsenetSort.NEWEST -> listOf(StreamRankingSort(StreamRankingKey.AGE))
            UsenetSort.INDEXER -> listOf(StreamRankingSort(StreamRankingKey.INDEXER))
        }
        return StreamRankingProfile(name = "Current sorting", topPerBucket = 0,
            sort = (primary + listOf(StreamRankingSort(StreamRankingKey.INDEXER), StreamRankingSort(StreamRankingKey.RESOLUTION),
                StreamRankingSort(StreamRankingKey.SIZE))).distinctBy { it.key })
    }
    fun preview(request: RankingPreviewRequest, saved: UsenetSourceConfiguration): RankingPreview {
        request.validate()
        val config = (request.filters?.applyTo(saved) ?: saved).copy(ranking = request.settings)
        val now = System.currentTimeMillis()
        val releases = request.samples.mapIndexed { index, sample ->
            UsenetRelease(sample.title, index.toString(), size = ((sample.sizeGb ?: 0.0) * StreamRankingEngine.GIB).toLong(),
                publishedAt = sample.ageDays?.let { now - (it * 86_400_000).toLong() } ?: 0,
                indexerName = sample.indexer, indexerId = config.indexers.filter { it.name.equals(sample.indexer, true) }
                    .minByOrNull { it.priority }?.id.orEmpty())
        }
        val series = request.mediaType == "series"
        val listed = if (config.hideDuplicates) NewznabProtocol.withoutDuplicates(releases, config, now, series = series) else releases
        val scores = mutableMapOf<String, StreamRankingResult<UsenetRelease>>()
        val results = NewznabProtocol.arrange(listed, config, now, series = series, onScored = { scores[it.candidate.key] = it })
        val kept = results.map { it.nzbUrl }.toSet()
        return RankingPreview(results.map {
            val scored = scores[it.nzbUrl]
            RankingPreviewRow(it.title, scored?.score ?: 0, scored?.tier, scored?.matches.orEmpty(), scored?.overflow ?: false)
        }, releases.filterNot { it.nzbUrl in kept }.map { it.title }, request.settings.profile() ?: original(config.sort))
    }
}
