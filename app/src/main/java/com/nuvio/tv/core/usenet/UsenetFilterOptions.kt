package com.nuvio.tv.core.usenet

import com.nuvio.tv.R
import com.nuvio.tv.data.local.AVAILABLE_SUBTITLE_LANGUAGES
import com.nuvio.tv.data.local.displayName
import kotlinx.serialization.Serializable

@Serializable
internal data class UsenetFilterOption(val value: String, val title: String)

internal val UsenetCriterion.titleRes get() = when (this) {
    UsenetCriterion.RESOLUTION -> R.string.usenet_filter_resolution
    UsenetCriterion.QUALITY -> R.string.usenet_filter_quality
    UsenetCriterion.ENCODE -> R.string.usenet_filter_encode
    UsenetCriterion.VISUAL -> R.string.usenet_filter_visual
    UsenetCriterion.AUDIO -> R.string.usenet_filter_audio
    UsenetCriterion.CHANNEL -> R.string.usenet_filter_channel
    UsenetCriterion.AUDIO_LANGUAGE -> R.string.usenet_audio_languages
    UsenetCriterion.SUBTITLE_LANGUAGE -> R.string.usenet_subtitle_languages
    UsenetCriterion.INDEXER -> R.string.usenet_filter_indexer
    UsenetCriterion.SIZE -> R.string.usenet_filter_size
    UsenetCriterion.AGE -> R.string.usenet_filter_age
    UsenetCriterion.INDEXER_PRIORITY -> R.string.usenet_sort_indexer
}

internal fun UsenetCriterion.options(config: UsenetSourceConfiguration, text: (Int) -> String): List<UsenetFilterOption> {
    if (this == UsenetCriterion.INDEXER) return config.indexers.map { UsenetFilterOption(it.id, it.name) }
    if (!language) return choices.map { UsenetFilterOption(it, if (it == "Unknown") text(R.string.type_unknown) else it) }
    return buildList {
        add(UsenetFilterOption("dual", text(R.string.usenet_language_dual)))
        add(UsenetFilterOption("dubbed", text(R.string.usenet_language_dubbed)))
        add(UsenetFilterOption("multi", text(R.string.usenet_language_multi)))
        add(UsenetFilterOption("original", text(R.string.usenet_language_original)))
        add(UsenetFilterOption("unknown", text(R.string.type_unknown)))
        addAll(AVAILABLE_SUBTITLE_LANGUAGES.map { UsenetFilterOption(it.code, it.displayName) }.sortedBy { it.title })
    }
}
