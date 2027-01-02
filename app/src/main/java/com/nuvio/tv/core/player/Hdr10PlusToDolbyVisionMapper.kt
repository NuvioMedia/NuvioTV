package com.nuvio.tv.core.player

import kotlin.math.pow

/** Where an L6 / source luminance field came from. */
internal enum class Dv81StaticSource { EBML, SEI, DEFAULT }

/** How the L1 of an emitted RPU was obtained (diagnostics). */
internal enum class Dv81L1Method(val label: String) {
    HISTOGRAM("histogram"),
    LINEAR_AVG_FALLBACK("linear_avg_fallback"),
    INHERITED("inherited"),
    OBSERVED_BLACK("observed_black"),
    STATIC_FALLBACK("static_fallback"),
}

/**
 * Static HDR10 metadata available at promotion time. Matroska fields are only set when the
 * element was actually present (the extractor's 1000 / 200 defaults are never used).
 */
internal data class Hdr10StaticMetadataInput(
    val ebmlMaxMasteringLuminance: Float? = null,
    val ebmlMinMasteringLuminance: Float? = null,
    val ebmlMaxCll: Long? = null,
    val ebmlMaxFall: Long? = null,
    val seiMasteringDisplay: Hdr10MasteringDisplayLuminance? = null,
    val seiContentLightLevel: Hdr10ContentLightLevel? = null,
)

/** Static metadata frozen once when a track is promoted. */
internal data class Dv81StaticMetadata(
    val l6: DolbyVisionL6,
    val sourceMinPq: Int,
    val sourceMaxPq: Int,
    val maxMasteringSource: Dv81StaticSource,
    val minMasteringSource: Dv81StaticSource,
    val maxCllSource: Dv81StaticSource,
    val maxFallSource: Dv81StaticSource,
    /** Static L1 used until the first dynamic HDR10+ observation (already normalized). */
    val staticL1: DolbyVisionL1,
)

/** One L1 decision for an RPU. */
internal data class Dv81L1Decision(
    val l1: DolbyVisionL1,
    val method: Dv81L1Method,
    val v0DistributionRepaired: Boolean = false,
)

/**
 * Maps SMPTE ST 2094-40 (HDR10+) metadata to Dolby Vision Profile 8.1 L1 / L6, following
 * ST 2094-40:2016 §8.5 / ST 2094-40:2020 §8.3–8.5 and the CoreELEC PR #86 conventions:
 *
 *  - L1 max from the largest eligible distribution percentile (≈ Histogram99), falling back to
 *    MaxSCL; L1 average from the `HistogramPlus` PQ integral over the eligible distribution;
 *  - v1 payloads with the 9/10-node layout (`p[1] == 5 && p[2] == 10`) exclude the reserved
 *    nodes 1 and 2 (DistributionY99 / DistributionY100nit) from both;
 *  - v0 payloads use every real node when monotonic, with a diagnosed repair for the reserved
 *    layout and otherwise discard a defective distribution;
 *  - a single final normalization: `max_pq in [2081, source_max_pq]`, `avg_pq in [819, max - 1]`,
 *    `min_pq = 0`.
 *
 * All rounding is half away from zero ([Math.round]).
 */
internal object Hdr10PlusToDolbyVisionMapper {

    const val PQ_100_NITS = 2081
    const val AVG_PQ_FLOOR = 819

    const val DEFAULT_MAX_MASTERING_NITS = 1000
    const val DEFAULT_MIN_MASTERING_UNITS = 1
    const val L6_FIELD_MAX = 10_000

    private const val M1 = 2610.0 / 16384.0
    private const val M2 = 2523.0 / 4096.0 * 128.0
    private const val C1 = 3424.0 / 4096.0
    private const val C2 = 2413.0 / 4096.0 * 32.0
    private const val C3 = 2392.0 / 4096.0 * 32.0

    /** SMPTE ST 2084 inverse EOTF, normalized to `[0, 1]`. */
    fun pqFloat(nits: Double): Double {
        if (!(nits > 0.0)) return 0.0
        val y = (nits / 10_000.0).coerceAtMost(1.0)
        val ym1 = y.pow(M1)
        return ((C1 + C2 * ym1) / (1.0 + C3 * ym1)).pow(M2)
    }

    /** 12-bit PQ code for a luminance in cd/m². */
    fun pq12(nits: Double): Int = Math.round(pqFloat(nits) * 4095.0).toInt()

    fun pq12(nits: Int): Int = pq12(nits.toDouble())

    /** Mastering display luminance plausibility (max in cd/m², min in 0.0001 cd/m²). */
    fun isLuminancePlausible(maxNits: Long, minUnits: Long): Boolean =
        maxNits in 5L..10_000L && minUnits in 0L..50_000L && minUnits < maxNits * 10_000L

    /** `source_max_pq = max(2081, pq12(min(maxMastering, 10 000)))`. */
    fun sourceMaxPq(maxMasteringNits: Int): Int =
        maxOf(PQ_100_NITS, pq12(minOf(maxMasteringNits, 10_000)))

    /** `source_min_pq = min(source_max_pq, pq12(max(1, minMastering) / 10 000))`. */
    fun sourceMinPq(minMasteringUnits: Int, sourceMaxPq: Int): Int =
        minOf(sourceMaxPq, pq12(maxOf(1, minMasteringUnits) / 10_000.0))

    /** Single final normalization applied to every L1 (dynamic and static). */
    fun normalize(candidateMax: Int, candidateAvg: Int, sourceMaxPq: Int): DolbyVisionL1 {
        val maxPq = candidateMax.coerceIn(PQ_100_NITS, sourceMaxPq)
        val avgPq = candidateAvg.coerceIn(AVG_PQ_FLOOR, maxPq - 1)
        return DolbyVisionL1(minPq = 0, maxPq = maxPq, avgPq = avgPq)
    }

    /**
     * Freezes the L6 fields and source PQ range. Per field: Matroska (present and plausible),
     * then SEI 137 / 144, then the Profile 8.1 defaults (1000 / 1 / 0 / 0). A zero CLL / FALL
     * never overrides a positive value from the other source.
     */
    fun resolveStatic(input: Hdr10StaticMetadataInput): Dv81StaticMetadata {
        val ebmlMaxNits = input.ebmlMaxMasteringLuminance
            ?.takeIf { it.isFinite() }
            ?.let { Math.round(it.toDouble()) }
        val ebmlMinUnits = input.ebmlMinMasteringLuminance
            ?.takeIf { it.isFinite() && it >= 0f }
            ?.let { Math.round(it.toDouble() * 10_000.0) }
        val seiMaxNits = input.seiMasteringDisplay?.let { Math.round(it.maxLuminance / 10_000.0) }
        val seiMinUnits = input.seiMasteringDisplay?.minLuminance

        val maxNits: Long
        val maxSource: Dv81StaticSource
        when {
            ebmlMaxNits != null && ebmlMaxNits in 5L..10_000L -> {
                maxNits = ebmlMaxNits; maxSource = Dv81StaticSource.EBML
            }
            seiMaxNits != null && seiMaxNits in 5L..10_000L -> {
                maxNits = seiMaxNits; maxSource = Dv81StaticSource.SEI
            }
            else -> {
                maxNits = DEFAULT_MAX_MASTERING_NITS.toLong(); maxSource = Dv81StaticSource.DEFAULT
            }
        }
        val minUnits: Long
        val minSource: Dv81StaticSource
        when {
            ebmlMinUnits != null && isLuminancePlausible(maxNits, ebmlMinUnits) -> {
                minUnits = ebmlMinUnits; minSource = Dv81StaticSource.EBML
            }
            seiMinUnits != null && isLuminancePlausible(maxNits, seiMinUnits) -> {
                minUnits = seiMinUnits; minSource = Dv81StaticSource.SEI
            }
            else -> {
                minUnits = DEFAULT_MIN_MASTERING_UNITS.toLong(); minSource = Dv81StaticSource.DEFAULT
            }
        }
        val (maxCll, cllSource) = pickLightLevel(
            input.ebmlMaxCll,
            input.seiContentLightLevel?.maxContentLightLevel?.toLong()
        )
        val (maxFall, fallSource) = pickLightLevel(
            input.ebmlMaxFall,
            input.seiContentLightLevel?.maxFrameAverageLightLevel?.toLong()
        )
        val l6 = DolbyVisionL6(
            maxDisplayMasteringLuminance = clampL6(maxNits),
            minDisplayMasteringLuminance = clampL6(minUnits),
            maxContentLightLevel = clampL6(maxCll),
            maxFrameAverageLightLevel = clampL6(maxFall),
        )
        val sourceMax = sourceMaxPq(l6.maxDisplayMasteringLuminance)
        val sourceMin = sourceMinPq(l6.minDisplayMasteringLuminance, sourceMax)
        val staticL1 = staticL1(l6, sourceMax)
        return Dv81StaticMetadata(
            l6 = l6,
            sourceMinPq = sourceMin,
            sourceMaxPq = sourceMax,
            maxMasteringSource = maxSource,
            minMasteringSource = minSource,
            maxCllSource = cllSource,
            maxFallSource = fallSource,
            staticL1 = staticL1,
        )
    }

    /** Static L1 reserve: MaxCLL (or mastering max) / MaxFALL (or 100 cd/m²), normalized. */
    fun staticL1(l6: DolbyVisionL6, sourceMaxPq: Int): DolbyVisionL1 {
        val candidateMax = pq12(
            if (l6.maxContentLightLevel > 0) l6.maxContentLightLevel else l6.maxDisplayMasteringLuminance
        )
        val candidateAvg = pq12(if (l6.maxFrameAverageLightLevel > 0) l6.maxFrameAverageLightLevel else 100)
        return normalize(candidateMax, candidateAvg, sourceMaxPq)
    }

    private fun pickLightLevel(ebml: Long?, sei: Long?): Pair<Long, Dv81StaticSource> = when {
        ebml != null && ebml > 0L -> ebml to Dv81StaticSource.EBML
        sei != null && sei > 0L -> sei to Dv81StaticSource.SEI
        ebml != null -> 0L to Dv81StaticSource.EBML
        sei != null -> 0L to Dv81StaticSource.SEI
        else -> 0L to Dv81StaticSource.DEFAULT
    }

    private fun clampL6(value: Long): Int = value.coerceIn(0L, L6_FIELD_MAX.toLong()).toInt()

    /** Distribution nodes eligible for the peak and the `HistogramPlus` average. */
    internal class EligibleNodes(
        val percentages: IntArray,
        val values: IntArray,
        val v0Repaired: Boolean,
    ) {
        val count: Int get() = values.size
    }

    /** Returns the eligible nodes, or `null` when the distribution is absent or defective. */
    internal fun selectEligibleNodes(meta: Hdr10PlusDynamicMetadata): EligibleNodes? {
        val p = meta.distributionPercentages
        val v = meta.distributionPercentiles
        val n = v.size
        if (n == 0) return null
        val reservedLayout = n >= 9 && p[1] == 5 && p[2] == 10
        val all = IntArray(n) { it }
        val withoutReserved = if (reservedLayout) {
            IntArray(n - 2) { if (it == 0) 0 else it + 2 }
        } else {
            all
        }
        return if (meta.applicationVersion >= 1) {
            if (isMonotonic(v, withoutReserved)) build(p, v, withoutReserved, repaired = false) else null
        } else {
            when {
                isMonotonic(v, all) -> build(p, v, all, repaired = false)
                reservedLayout && isMonotonic(v, withoutReserved) -> build(p, v, withoutReserved, repaired = true)
                else -> null
            }
        }
    }

    private fun build(p: IntArray, v: IntArray, indices: IntArray, repaired: Boolean): EligibleNodes =
        EligibleNodes(
            percentages = IntArray(indices.size) { p[indices[it]] },
            values = IntArray(indices.size) { v[indices[it]] },
            v0Repaired = repaired,
        )

    private fun isMonotonic(values: IntArray, indices: IntArray): Boolean {
        for (i in 1 until indices.size) {
            if (values[indices[i]] < values[indices[i - 1]]) return false
        }
        return true
    }

    /**
     * `HistogramPlus`: PQ-domain integral of the eligible maxRGB distribution with flat
     * extrapolation over `[0, x0]` and `[x_last, 1]`. Returns `null` when fewer than three nodes
     * are eligible or the distribution carries no light.
     */
    internal fun histogramPlusAvgPq(nodes: EligibleNodes): Int? {
        val m = nodes.count
        if (m < 3) return null
        if (nodes.values.all { it == 0 }) return null
        var previousX = nodes.percentages[0] / 100.0
        var previousY = pqFloat(nodes.values[0] / 10.0)
        var mean = previousX * previousY
        for (i in 1 until m) {
            val x = nodes.percentages[i] / 100.0
            val y = pqFloat(nodes.values[i] / 10.0)
            mean += 0.5 * (previousY + y) * (x - previousX)
            previousX = x
            previousY = y
        }
        mean += (1.0 - previousX) * previousY
        return Math.round(mean * 4095.0).toInt()
    }

    /**
     * Maps one valid ST 2094-40 payload to an L1 decision, or returns `null` when the payload
     * carries no usable statistics (no distribution, zero MaxSCL and zero average): the caller
     * then inherits the previous dynamic L1 or the static reserve.
     *
     * @param inheritedMaxPq Max PQ to inherit when only the average is known (last dynamic L1,
     *     the initial `hvcC` seed or the static reserve).
     */
    fun mapDynamic(
        meta: Hdr10PlusDynamicMetadata,
        staticMetadata: Dv81StaticMetadata,
        inheritedMaxPq: Int,
    ): Dv81L1Decision? {
        val nodes = selectEligibleNodes(meta)
        val eligibleMax = nodes?.values?.maxOrNull() ?: 0
        val maxSclMax = meta.maxScl.maxOrNull() ?: 0
        val peakRaw = if (eligibleMax > 0) eligibleMax else maxSclMax
        val repaired = nodes?.v0Repaired == true
        val sourceMax = staticMetadata.sourceMaxPq
        if (peakRaw > 0) {
            val candidateMax = pq12(Math.round(peakRaw / 10.0).toInt())
            val histogram = nodes?.let { histogramPlusAvgPq(it) }
            val candidateAvg = histogram ?: pq12(Math.round(meta.averageMaxRgb / 10.0).toInt())
            return Dv81L1Decision(
                l1 = normalize(candidateMax, candidateAvg, sourceMax),
                method = if (histogram != null) Dv81L1Method.HISTOGRAM else Dv81L1Method.LINEAR_AVG_FALLBACK,
                v0DistributionRepaired = repaired,
            )
        }
        if (meta.averageMaxRgb > 0) {
            // Incomplete statistics: inherit the peak, keep it above the observed average.
            val candidateAvg = pq12(Math.round(meta.averageMaxRgb / 10.0).toInt())
            val candidateMax = maxOf(inheritedMaxPq, candidateAvg + 1)
            return Dv81L1Decision(
                l1 = normalize(candidateMax, candidateAvg, sourceMax),
                method = Dv81L1Method.INHERITED,
                v0DistributionRepaired = repaired,
            )
        }
        if (nodes != null && nodes.count > 0) {
            // Every eligible node, MaxSCL and the average are zero: an observed black frame.
            return Dv81L1Decision(
                l1 = normalize(0, AVG_PQ_FLOOR, sourceMax),
                method = Dv81L1Method.OBSERVED_BLACK,
                v0DistributionRepaired = repaired,
            )
        }
        return null
    }
}
