package com.nuvio.tv.core.server

/**
 * Maps a selected audio track to the codec labels used by downstream consumers
 * (e.g. Home Assistant EQ profiles). Catalog labels are fixed strings:
 * Atmos, TrueHD, DTS-X, DTS-HD MA, DTS, EAC3, AC3, PCM.
 *
 * Inputs mirror what the player itself already reports: the display codec label
 * (ExoPlayer mime name or mpv codec string), the audio profiles refined by
 * `exoAudioProfiles`, and free-text candidates (filename / stream name) used the
 * same way `refinePlaybackText` uses them - a stream that decodes to a core
 * codec can still be identified as the immersive extension it carries
 * (e.g. DTS core + "DTS-X" in the filename -> DTS-X).
 *
 * Tracks outside the catalog (AAC, Opus, AC-4, ...) map to null; the raw label
 * is still exposed next to the catalog value so consumers can decide.
 */
object PlaybackCodecCatalog {

    const val ATMOS = "Atmos"
    const val TRUEHD = "TrueHD"
    const val DTS_X = "DTS-X"
    const val DTS_HD_MA = "DTS-HD MA"
    const val DTS = "DTS"
    const val EAC3 = "EAC3"
    const val AC3 = "AC3"
    const val PCM = "PCM"

    private val DTS_X_HINT = Regex("""\bdts[ .-]?x\b""", RegexOption.IGNORE_CASE)
    private val ATMOS_HINT = Regex("""\batmos\b""", RegexOption.IGNORE_CASE)

    /**
     * @param codecLabel display label of the selected track ("DTS:X", "TrueHD",
     * "E-AC-3-JOC", "dts-hd", "eac3-joc", ...). Null when the engine could not
     * name the codec.
     * @param profiles refined profiles ("Atmos", "DTS:X", "DTS-HD MA", ...).
     * @param hints filename / stream name candidates for the extension check.
     */
    fun catalogCodec(
        codecLabel: String?,
        profiles: List<String> = emptyList(),
        hints: List<String> = emptyList()
    ): String? {
        val norm = codecLabel?.trim()?.lowercase()?.replace(' ', '-') ?: ""
        val prof = profiles.map { it.lowercase() }
        val hint = hints.joinToString(" ").lowercase()

        val hasAtmos = prof.any { "atmos" in it } ||
            "atmos" in norm ||
            "joc" in norm ||
            norm == "audio/eac3-joc" ||
            ((("truehd" in norm) || ("e-ac-3" in norm) || ("eac3" in norm)) && ATMOS_HINT.containsMatchIn(hint))
        if (hasAtmos) return ATMOS

        if (prof.any { "dts:x" in it || "dtsx" in it } ||
            "dts:x" in norm || "dtsx" in norm || norm == "audio/vnd.dts.uhd" ||
            (("dts" in norm || "dts-hd" in norm) && DTS_X_HINT.containsMatchIn(hint))
        ) return DTS_X

        if (prof.any { "dts-hd" in it || "dtshd" in it } ||
            "dts-hd" in norm || "dtshd" in norm || "dts-hd-ma" in norm ||
            norm == "dtsl" || norm == "audio/vnd.dts.hd"
        ) return DTS_HD_MA

        if (norm.startsWith("dts")) return DTS

        if ("truehd" in norm || norm == "mlrpc" || norm == "audio/truehd") return TRUEHD

        if ("e-ac-3" in norm || "eac3" in norm || norm == "audio/eac3") return EAC3

        if ("ac-3" in norm || "ac3" in norm || norm == "audio/ac3") return AC3

        if (norm.startsWith("pcm") || norm in setOf("raw", "twos", "s16le", "s24le", "packed", "float", "audio/raw")) return PCM

        return null
    }
}
