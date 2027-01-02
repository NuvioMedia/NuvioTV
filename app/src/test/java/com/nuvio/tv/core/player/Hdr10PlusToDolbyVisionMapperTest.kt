package com.nuvio.tv.core.player

import com.nuvio.tv.core.player.Dv81TestBitstreams.VECTOR_122_PERCENTAGES
import com.nuvio.tv.core.player.Dv81TestBitstreams.VECTOR_122_PERCENTILES
import com.nuvio.tv.core.player.Hdr10PlusToDolbyVisionMapper.pq12
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Hdr10PlusToDolbyVisionMapperTest {

    private fun meta(
        percentages: IntArray,
        percentiles: IntArray,
        version: Int = 1,
        maxScl: IntArray = intArrayOf(0, 0, 0),
        averageMaxRgb: Int = 0,
    ) = Hdr10PlusDynamicMetadata(
        applicationVersion = version,
        numWindows = 1,
        targetedSystemDisplayMaximumLuminance = 400,
        maxScl = maxScl,
        averageMaxRgb = averageMaxRgb,
        distributionPercentages = percentages,
        distributionPercentiles = percentiles,
        fractionBrightPixels = 0,
    )

    private fun staticFor(maxMastering: Float, minMastering: Float = 0.005f, maxCll: Long? = null, maxFall: Long? = null) =
        Hdr10PlusToDolbyVisionMapper.resolveStatic(
            Hdr10StaticMetadataInput(
                ebmlMaxMasteringLuminance = maxMastering,
                ebmlMinMasteringLuminance = minMastering,
                ebmlMaxCll = maxCll,
                ebmlMaxFall = maxFall,
            )
        )

    @Test
    fun `vector 122 HistogramPlus skips reserved nodes 1 and 2 and yields 865`() {
        val m = meta(VECTOR_122_PERCENTAGES, VECTOR_122_PERCENTILES)
        val nodes = Hdr10PlusToDolbyVisionMapper.selectEligibleNodes(m)!!
        assertEquals(7, nodes.count)
        assertEquals(865, Hdr10PlusToDolbyVisionMapper.histogramPlusAvgPq(nodes))
    }

    @Test
    fun `vector 122 v1 peak is 64480 to 3905 on a 10000 nit master and clamps to 3079 on 1000`() {
        val m = meta(VECTOR_122_PERCENTAGES, VECTOR_122_PERCENTILES)
        val master10000 = staticFor(10_000f)
        val decision = Hdr10PlusToDolbyVisionMapper.mapDynamic(m, master10000, master10000.staticL1.maxPq)!!
        assertEquals(DolbyVisionL1(0, 3905, 865), decision.l1)
        assertEquals(Dv81L1Method.HISTOGRAM, decision.method)
        // Including the reserved V[1] would have produced 73273 -> 3961.
        assertEquals(3961, pq12(7327))

        val master1000 = staticFor(1_000f)
        val clamped = Hdr10PlusToDolbyVisionMapper.mapDynamic(m, master1000, master1000.staticL1.maxPq)!!
        assertEquals(DolbyVisionL1(0, 3079, 865), clamped.l1)
    }

    @Test
    fun `v0 monotonic distribution uses every real node`() {
        val m = meta(
            VECTOR_122_PERCENTAGES,
            intArrayOf(0, 0, 10000, 10000, 10000, 10000, 10000, 10000, 10000),
            version = 0
        )
        val nodes = Hdr10PlusToDolbyVisionMapper.selectEligibleNodes(m)!!
        assertEquals(9, nodes.count)
        assertFalse(nodes.v0Repaired)
        assertEquals(2848, Hdr10PlusToDolbyVisionMapper.histogramPlusAvgPq(nodes))
    }

    @Test
    fun `v0 reserved layout with inversion on nodes 1 and 2 is repaired by skipping them`() {
        val m = meta(VECTOR_122_PERCENTAGES, VECTOR_122_PERCENTILES, version = 0)
        val nodes = Hdr10PlusToDolbyVisionMapper.selectEligibleNodes(m)!!
        assertTrue(nodes.v0Repaired)
        assertEquals(7, nodes.count)
        val decision = Hdr10PlusToDolbyVisionMapper.mapDynamic(m, staticFor(10_000f), 3079)!!
        assertTrue(decision.v0DistributionRepaired)
        assertEquals(865, decision.l1.avgPq)
    }

    @Test
    fun `unrepairable v0 and v1 distributions are discarded and fall back to MaxSCL`() {
        val corrupted = intArrayOf(100, 200, 300, 50, 400, 500, 600, 700, 800)
        for (version in 0..1) {
            val m = meta(
                VECTOR_122_PERCENTAGES,
                corrupted,
                version = version,
                maxScl = intArrayOf(5000, 4000, 3000),
                averageMaxRgb = 1000
            )
            assertNull(Hdr10PlusToDolbyVisionMapper.selectEligibleNodes(m))
            val decision = Hdr10PlusToDolbyVisionMapper.mapDynamic(m, staticFor(1_000f), 3079)!!
            assertEquals(Dv81L1Method.LINEAR_AVG_FALLBACK, decision.method)
            assertEquals(pq12(500), decision.l1.maxPq)
            assertEquals(pq12(100), decision.l1.avgPq)
        }
    }

    @Test
    fun `v1 with 9 and 10 nodes skips indices 1 and 2`() {
        val nine = meta(VECTOR_122_PERCENTAGES, VECTOR_122_PERCENTILES)
        assertEquals(7, Hdr10PlusToDolbyVisionMapper.selectEligibleNodes(nine)!!.count)
        val ten = meta(
            intArrayOf(1, 5, 10, 25, 50, 75, 90, 95, 98, 99),
            intArrayOf(1, 73273, 89, 1, 8, 19, 1254, 11392, 30000, 64480)
        )
        val nodes = Hdr10PlusToDolbyVisionMapper.selectEligibleNodes(ten)!!
        assertEquals(8, nodes.count)
        assertEquals(listOf(1, 25, 50, 75, 90, 95, 98, 99), nodes.percentages.toList())
    }

    @Test
    fun `fewer than three eligible nodes falls back to average maxRGB`() {
        val m = meta(intArrayOf(50, 99), intArrayOf(1000, 20000), averageMaxRgb = 2005)
        val decision = Hdr10PlusToDolbyVisionMapper.mapDynamic(m, staticFor(4_000f), 3696)!!
        assertEquals(Dv81L1Method.LINEAR_AVG_FALLBACK, decision.method)
        assertEquals(pq12(2000), decision.l1.maxPq)
        assertEquals(2374, decision.l1.avgPq)
    }

    @Test
    fun `a node at 100 percent contributes no tail`() {
        val m = meta(intArrayOf(10, 50, 100), intArrayOf(1000, 1000, 1000))
        val nodes = Hdr10PlusToDolbyVisionMapper.selectEligibleNodes(m)!!
        // Flat distribution: the integral is exactly the PQ of 100 cd/m².
        assertEquals(pq12(100), Hdr10PlusToDolbyVisionMapper.histogramPlusAvgPq(nodes))
    }

    @Test
    fun `half away from zero rounding of raw 2005 gives 201 nits and 2374`() {
        assertEquals(201, Math.round(2005 / 10.0).toInt())
        assertEquals(2374, pq12(201))
        assertEquals(2372, pq12(200))
        val m = meta(intArrayOf(), intArrayOf(), maxScl = intArrayOf(2005, 0, 0), averageMaxRgb = 100)
        val decision = Hdr10PlusToDolbyVisionMapper.mapDynamic(m, staticFor(1_000f), 3079)!!
        assertEquals(2374, decision.l1.maxPq)
    }

    @Test
    fun `closed form source_max_pq and the 1000 nit clamp`() {
        val expected = mapOf(1000 to 3079, 1100 to 3121, 1500 to 3260, 2000 to 3388, 3000 to 3569, 4000 to 3696, 10000 to 4095)
        expected.forEach { (nits, pq) -> assertEquals("source_max_pq($nits)", pq, Hdr10PlusToDolbyVisionMapper.sourceMaxPq(nits)) }
        assertEquals(2081, Hdr10PlusToDolbyVisionMapper.sourceMaxPq(5))
        // 1002 and 1010 cd/m² peaks are clamped to a 1000 cd/m² master.
        assertEquals(3080, pq12(1002))
        assertEquals(3083, pq12(1010))
        assertEquals(3079, Hdr10PlusToDolbyVisionMapper.normalize(pq12(1002), 1500, 3079).maxPq)
        assertEquals(3079, Hdr10PlusToDolbyVisionMapper.normalize(pq12(1010), 1500, 3079).maxPq)
    }

    @Test
    fun `closed form source_min_pq`() {
        val expected = mapOf(1 to 7, 2 to 10, 5 to 17, 10 to 26, 20 to 38, 50 to 62, 500 to 189)
        expected.forEach { (units, pq) ->
            assertEquals("source_min_pq($units)", pq, Hdr10PlusToDolbyVisionMapper.sourceMinPq(units, 3079))
        }
        assertEquals(7, Hdr10PlusToDolbyVisionMapper.sourceMinPq(0, 3079))
        // source_min_pq never exceeds source_max_pq.
        assertEquals(1000, Hdr10PlusToDolbyVisionMapper.sourceMinPq(50_000, 1000))
    }

    @Test
    fun `mastering luminance plausibility`() {
        assertTrue(Hdr10PlusToDolbyVisionMapper.isLuminancePlausible(1000, 50))
        assertFalse(Hdr10PlusToDolbyVisionMapper.isLuminancePlausible(4, 1))
        assertFalse(Hdr10PlusToDolbyVisionMapper.isLuminancePlausible(10_001, 1))
        assertFalse(Hdr10PlusToDolbyVisionMapper.isLuminancePlausible(1000, 50_001))
        assertFalse(Hdr10PlusToDolbyVisionMapper.isLuminancePlausible(5, 50_000))
    }

    @Test
    fun `EBML float units and SEI 137 units are converted separately`() {
        val ebml = Hdr10PlusToDolbyVisionMapper.resolveStatic(
            Hdr10StaticMetadataInput(ebmlMaxMasteringLuminance = 999.6f, ebmlMinMasteringLuminance = 0.0050f)
        )
        assertEquals(1000, ebml.l6.maxDisplayMasteringLuminance)
        assertEquals(50, ebml.l6.minDisplayMasteringLuminance)
        assertEquals(Dv81StaticSource.EBML, ebml.maxMasteringSource)

        val sei = Hdr10PlusToDolbyVisionMapper.resolveStatic(
            Hdr10StaticMetadataInput(seiMasteringDisplay = Hdr10MasteringDisplayLuminance(40_000_000L, 50L))
        )
        assertEquals(4000, sei.l6.maxDisplayMasteringLuminance)
        assertEquals(50, sei.l6.minDisplayMasteringLuminance)
        assertEquals(3696, sei.sourceMaxPq)
        assertEquals(62, sei.sourceMinPq)
        assertEquals(Dv81StaticSource.SEI, sei.maxMasteringSource)
    }

    @Test
    fun `implausible EBML mastering falls back to SEI then to defaults`() {
        val fromSei = Hdr10PlusToDolbyVisionMapper.resolveStatic(
            Hdr10StaticMetadataInput(
                ebmlMaxMasteringLuminance = 50_000f,
                ebmlMinMasteringLuminance = 9f,
                seiMasteringDisplay = Hdr10MasteringDisplayLuminance(10_000_000L, 1L)
            )
        )
        assertEquals(1000, fromSei.l6.maxDisplayMasteringLuminance)
        assertEquals(1, fromSei.l6.minDisplayMasteringLuminance)

        val defaults = Hdr10PlusToDolbyVisionMapper.resolveStatic(Hdr10StaticMetadataInput())
        assertEquals(DolbyVisionL6(1000, 1, 0, 0), defaults.l6)
        assertEquals(Dv81StaticSource.DEFAULT, defaults.maxMasteringSource)
        assertEquals(3079, defaults.sourceMaxPq)
        assertEquals(7, defaults.sourceMinPq)
    }

    @Test
    fun `zero CLL never overrides a positive value from the other source and L6 clamps to 10000`() {
        val resolved = Hdr10PlusToDolbyVisionMapper.resolveStatic(
            Hdr10StaticMetadataInput(
                ebmlMaxMasteringLuminance = 1000f,
                ebmlMaxCll = 0L,
                ebmlMaxFall = 65_535L,
                seiContentLightLevel = Hdr10ContentLightLevel(800, 0)
            )
        )
        assertEquals(800, resolved.l6.maxContentLightLevel)
        assertEquals(Dv81StaticSource.SEI, resolved.maxCllSource)
        assertEquals(10_000, resolved.l6.maxFrameAverageLightLevel)
        assertEquals(Dv81StaticSource.EBML, resolved.maxFallSource)
    }

    @Test
    fun `static L1 reserve uses MaxCLL and MaxFALL then mastering and 100 nits`() {
        val withCll = staticFor(1_000f, maxCll = 800, maxFall = 300)
        assertEquals(DolbyVisionL1(0, pq12(800), pq12(300)), withCll.staticL1)
        val withoutCll = staticFor(4_000f)
        assertEquals(DolbyVisionL1(0, 3696, 2081), withoutCll.staticL1)
    }

    @Test
    fun `observed black emits 0 2081 819`() {
        val m = meta(VECTOR_122_PERCENTAGES, IntArray(9))
        val decision = Hdr10PlusToDolbyVisionMapper.mapDynamic(m, staticFor(1_000f), 3079)!!
        assertEquals(DolbyVisionL1(0, 2081, 819), decision.l1)
        assertEquals(Dv81L1Method.OBSERVED_BLACK, decision.method)
    }

    @Test
    fun `no statistics at all is not an observation`() {
        val m = meta(intArrayOf(), intArrayOf())
        assertNull(Hdr10PlusToDolbyVisionMapper.mapDynamic(m, staticFor(1_000f), 3079))
    }

    @Test
    fun `incomplete statistics inherit the peak above the average and normalize once`() {
        // Master 1000, average 1500 cd/m², no peak: 3079 / 3078.
        val m = meta(intArrayOf(), intArrayOf(), averageMaxRgb = 15_000)
        val master = staticFor(1_000f)
        val decision = Hdr10PlusToDolbyVisionMapper.mapDynamic(m, master, master.staticL1.maxPq)!!
        assertEquals(DolbyVisionL1(0, 3079, 3078), decision.l1)
        assertEquals(Dv81L1Method.INHERITED, decision.method)

        val inherited = Hdr10PlusToDolbyVisionMapper.mapDynamic(
            meta(intArrayOf(), intArrayOf(), averageMaxRgb = 1_000),
            staticFor(4_000f),
            inheritedMaxPq = 3300
        )!!
        assertEquals(3300, inherited.l1.maxPq)
        assertEquals(pq12(100), inherited.l1.avgPq)
    }

    @Test
    fun `missing distribution with positive MaxSCL uses MaxSCL`() {
        val m = meta(intArrayOf(), intArrayOf(), maxScl = intArrayOf(1000, 6000, 2000), averageMaxRgb = 500)
        val decision = Hdr10PlusToDolbyVisionMapper.mapDynamic(m, staticFor(1_000f), 3079)!!
        assertEquals(pq12(600), decision.l1.maxPq)
        assertEquals(pq12(50), decision.l1.avgPq)
        assertNotNull(decision)
    }
}
