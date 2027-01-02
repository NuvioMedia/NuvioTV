package com.nuvio.tv.core.player

import android.app.Activity
import android.content.Context
import android.media.MediaExtractor
import android.net.Uri
import android.os.Build
import android.util.Log
import android.view.Display
import android.view.Window
import androidx.media3.common.MimeTypes
import io.github.anilbeesetti.nextlib.mediainfo.MediaInfo
import io.github.anilbeesetti.nextlib.mediainfo.MediaInfoBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okio.ByteString.Companion.decodeBase64
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * Auto frame rate matching utility.
 * Switches the display refresh rate to match the video frame rate for judder-free playback.
 */
object FrameRateUtils {

    private const val TAG = "FrameRateUtils"
    private const val SWITCH_TIMEOUT_MS = 4000L
    private const val REFRESH_MATCH_MIN_TOLERANCE_HZ = 0.08f
    private const val NTSC_FILM_FPS = 24000f / 1001f
    private const val CINEMA_24_FPS = 24f
    private const val MIN_VALID_VIDEO_FPS = 10f
    private const val MAX_VALID_VIDEO_FPS = 120f
    private const val TIMESTAMP_REORDER_MARGIN = 16
    private val NEXTLIB_HTTP_SCHEMES = setOf("http", "https")
    private val LIVE_STREAM_EXTENSIONS = listOf(".mpd", ".ism/manifest")
    private const val MKV_EXTENSION = ".mkv"
    private const val HLS_PLAYLIST_MAX_BYTES = 4L * 1024 * 1024
    // fMP4 segments go through MediaExtractor timestamp sampling which needs ~50+ samples;
    // at ~16 Mbps that is ~4s of video, so 2.5MB was not enough for high-bitrate streams.
    private const val HLS_SEGMENT_PROBE_MAX_BYTES = 8L * 1024 * 1024
    private const val HLS_INIT_SEGMENT_MAX_BYTES = 1024L * 1024
    private const val HLS_MAX_SEGMENTS_TO_PROBE = 3
    private const val HLS_TS_CHUNK_BYTES = 512L * 1024
    private const val HLS_TS_PES_TARGET_SAMPLES = 64
    private const val HLS_PROBE_PREFIX_FALLBACK_MAX_BYTES = 32L * 1024 * 1024
    private const val HLS_MIN_PES_SAMPLES = 40
    private const val HLS_MAX_PES_SAMPLES = 400
    private const val TS_PACKET_SIZE = 188
    private const val TS_SYNC_BYTE = 0x47
    private const val SWITCH_POLL_INTERVAL_MS = 60L
    private const val SWITCH_REQUIRED_STABLE_POLLS = 2
    private const val RESOLUTION_MATCH_MIN_SHORT_SIDE = 720
    private val CLEAN_REFRESH_MULTIPLES = listOf(3f, 4f, 5f, 6f)
    private const val REFRESH_ERROR_SLACK = 0.0001f

    data class DisplayModeSwitchResult(
        val appliedMode: Display.Mode,
        val confirmed: Boolean = true
    )

    private var originalModeId: Int? = null

    private const val FRAME_RATE_CACHE_SIZE = 64
    private val frameRateCache = object : LinkedHashMap<String, FrameRateDetection>(FRAME_RATE_CACHE_SIZE, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, FrameRateDetection>?): Boolean {
            return size > FRAME_RATE_CACHE_SIZE
        }
    }

    private fun sanitizeHeaders(headers: Map<String, String>?): Map<String, String> {
        val raw = headers ?: return emptyMap()
        if (raw.isEmpty()) return emptyMap()
        val sanitized = LinkedHashMap<String, String>(raw.size)
        raw.forEach { (key, value) ->
            val k = key.trim()
            val v = value.trim()
            if (k.isNotEmpty() && v.isNotEmpty() && !k.equals("Range", ignoreCase = true)) {
                sanitized[k] = v
            }
        }
        return sanitized
    }

    /**
     * Headers used for NextLib bypass decision and NextLib probe invocation.
     * Range is stripped because it is never meaningful for frame-rate probing.
     */
    internal fun streamHeadersForAfrProbe(headers: Map<String, String>): Map<String, String> {
        return headers.filterKeys { !it.equals("Range", ignoreCase = true) }
    }

    /**
     * Headers for MediaExtractor fallback. Adds Connection: close so the probe
     * connection is torn down promptly after sampling.
     */
    internal fun extractorProbeHeaders(headers: Map<String, String>): Map<String, String> {
        return streamHeadersForAfrProbe(headers).toMutableMap().apply {
            put("Connection", "close")
        }
    }

    /**
     * True when headers contain values NextLib cannot forward (auth tokens, cookies, etc.).
     * Synthetic / always-present headers (Range, User-Agent, Connection) are ignored so public
     * and debrid streams that only inject UA still get NextLib probing.
     */
    internal fun hasNextLibBlockingHeaders(headers: Map<String, String>): Boolean {
        return headers.any { (k, v) ->
            v.isNotBlank() &&
                !k.equals("Range", ignoreCase = true) &&
                !k.equals("User-Agent", ignoreCase = true) &&
                !k.equals("Connection", ignoreCase = true)
        }
    }

    internal fun buildCacheKey(url: String, headers: Map<String, String>, filename: String?): String {
        val sanitized = sanitizeHeaders(headers)
        val baseKey = if (!filename.isNullOrBlank()) {
            "file://${parseUriHost(url)}/$filename"
        } else {
            url.substringBefore('?')
        }

        if (sanitized.isEmpty()) return baseKey
        return buildString {
            append(baseKey)
            // Normalize header names to lowercase so cache hits are stable across casing.
            sanitized.mapKeys { (key, _) -> key.lowercase(Locale.ROOT) }
                .toSortedMap()
                .forEach { (key, value) ->
                    append('|')
                    append(key)
                    append('=')
                    append(value)
                }
        }
    }

    fun getCachedFrameRate(url: String, headers: Map<String, String>, filename: String? = null): FrameRateDetection? {
        val key = buildCacheKey(url, headers, filename)
        return synchronized(frameRateCache) {
            frameRateCache[key]
        }
    }

    fun cacheFrameRate(url: String, headers: Map<String, String>, detection: FrameRateDetection, filename: String? = null) {
        val key = buildCacheKey(url, headers, filename)
        synchronized(frameRateCache) {
            frameRateCache[key] = detection
        }
    }

    /** Test-only: wipe the in-memory FPS cache between unit tests. */
    internal fun clearFrameRateCache() {
        synchronized(frameRateCache) {
            frameRateCache.clear()
        }
    }

    data class FrameRateDetection(
        val raw: Float,
        val snapped: Float,
        val videoWidth: Int? = null,
        val videoHeight: Int? = null,
        val interlaced: Boolean = false
    )

    internal data class DisplayModeSpec(
        val modeId: Int,
        val width: Int,
        val height: Int,
        val refreshRate: Float
    )

    private fun Display.Mode.toSpec() = DisplayModeSpec(modeId, physicalWidth, physicalHeight, refreshRate)

    private fun matchesTargetRefresh(refreshRate: Float, target: Float): Boolean {
        val tolerance = max(REFRESH_MATCH_MIN_TOLERANCE_HZ, target * 0.003f)
        return abs(refreshRate - target) <= tolerance
    }

    private fun pickBestForTarget(modes: List<DisplayModeSpec>, target: Float): DisplayModeSpec? {
        if (target <= 0f) return null
        val closest = modes.minByOrNull { abs(it.refreshRate - target) } ?: return null
        return if (matchesTargetRefresh(closest.refreshRate, target)) closest else null
    }

    private fun refreshError(refreshRate: Float, target: Float): Float = abs(refreshRate - target) / target

    private fun refreshWeight(refresh: Float, fps: Float): Float {
        if (fps <= 0f || refresh <= 0f) return Float.MAX_VALUE
        val div = refresh / fps
        if (div < 0.5f) return (fps - refresh) / fps

        val candidateRatios = floatArrayOf(1.0f, 2.0f, 2.5f, 3.0f, 4.0f, 5.0f, 6.0f)
        var minCadenceError = Float.MAX_VALUE
        for (m in candidateRatios) {
            val err = abs(div / m - 1f)
            if (err < minCadenceError) {
                minCadenceError = err
            }
        }

        var weight = minCadenceError

        val isCinemaOrNtscContent = fps in 23.5f..24.5f || fps in 29.5f..30.5f || fps in 59.5f..60.5f
        val isPalRefresh = abs(refresh - 25.0f) <= 0.1f || abs(refresh - 50.0f) <= 0.1f
        if (isCinemaOrNtscContent && isPalRefresh) {
            weight += 0.5f
        }

        if (refresh > 60f && div > 1f) {
            weight += div / 10000f
        }
        return weight
    }

    private fun recordOriginalMode(display: Display) {
        if (originalModeId == null) {
            originalModeId = display.mode.modeId
        }
    }

    /**
     * Refine ambiguous cinema rates for the current display capabilities.
     * Useful when probe reports ~24.x but panel supports both 23.976 and 24.000.
     */
    fun refineFrameRateForDisplay(
        activity: Activity,
        detectedFps: Float,
        prefer23976Near24: Boolean = false
    ): Float {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return detectedFps
        if (detectedFps !in 23.5f..24.5f) return detectedFps

        return try {
            val window = activity.window ?: return detectedFps
            val display = window.decorView.display ?: return detectedFps
            val activeMode = display.mode
            val sameSizeModes = display.supportedModes.filter {
                it.physicalWidth == activeMode.physicalWidth &&
                    it.physicalHeight == activeMode.physicalHeight
            }.map { it.toSpec() }
            if (sameSizeModes.isEmpty()) return detectedFps

            val has23976 = pickBestForTarget(sameSizeModes, NTSC_FILM_FPS) != null
            val has24 = pickBestForTarget(sameSizeModes, CINEMA_24_FPS) != null

            when {
                has23976 && has24 -> {
                    if (prefer23976Near24) {
                        NTSC_FILM_FPS
                    } else if (abs(detectedFps - NTSC_FILM_FPS) <= abs(detectedFps - CINEMA_24_FPS)) {
                        NTSC_FILM_FPS
                    } else {
                        CINEMA_24_FPS
                    }
                }
                has23976 -> NTSC_FILM_FPS
                has24 -> CINEMA_24_FPS
                else -> detectedFps
            }
        } catch (_: Exception) {
            detectedFps
        }
    }

    private fun chooseBestModeForFrameRate(
        activeMode: DisplayModeSpec,
        modes: List<DisplayModeSpec>,
        frameRate: Float
    ): DisplayModeSpec {
        val modeExact = pickBestForTarget(modes, frameRate)
        val modeDouble = pickBestForTarget(modes, frameRate * 2f)
        val modePulldown = pickBestForTarget(modes, frameRate * 2.5f)
        val pulldownError = modePulldown?.let { refreshError(it.refreshRate, frameRate * 2.5f) } ?: Float.MAX_VALUE
        // Lowest clean multiple first (24 fps: 72, 96, 120, 144 Hz), before 3:2 pulldown at 60 Hz,
        // but only when it matches the frame rate at least as closely as the pulldown mode does.
        val modeMultiple = CLEAN_REFRESH_MULTIPLES.firstNotNullOfOrNull { multiple ->
            val target = frameRate * multiple
            pickBestForTarget(modes, target)
                ?.takeIf { refreshError(it.refreshRate, target) <= pulldownError + REFRESH_ERROR_SLACK }
        }
        val modeFallback = modes.minByOrNull { refreshWeight(it.refreshRate, frameRate) }
        return modeExact ?: modeDouble ?: modeMultiple ?: modePulldown ?: modeFallback ?: activeMode
    }

    private fun hasValidVideoSize(videoWidth: Int?, videoHeight: Int?): Boolean {
        return (videoWidth ?: 0) > 0 && (videoHeight ?: 0) > 0
    }

    private fun normalizedSize(width: Int, height: Int): Pair<Int, Int> {
        return if (width >= height) width to height else height to width
    }

    private fun resolutionCandidateGroups(
        modes: List<DisplayModeSpec>,
        videoWidth: Int,
        videoHeight: Int
    ): List<List<DisplayModeSpec>> {
        if (modes.isEmpty()) return emptyList()
        val (targetWidth, targetHeight) = normalizedSize(videoWidth, videoHeight)

        fun area(mode: DisplayModeSpec): Long {
            val (normalizedWidth, normalizedHeight) = normalizedSize(mode.width, mode.height)
            return normalizedWidth.toLong() * normalizedHeight.toLong()
        }

        fun fits(mode: DisplayModeSpec): Boolean {
            val (modeWidth, modeHeight) = normalizedSize(mode.width, mode.height)
            return modeWidth >= targetWidth && modeHeight >= targetHeight
        }

        // Never below 720p when the display offers 720p or larger.
        val eligible = modes.filter { min(it.width, it.height) >= RESOLUTION_MATCH_MIN_SHORT_SIDE }
            .ifEmpty { modes }
        val fitting = eligible.filter { fits(it) }
        if (fitting.isNotEmpty()) {
            return fitting.groupBy { area(it) }.toSortedMap().values.toList()
        }

        val maxArea = eligible.maxOf { area(it) }
        return listOf(eligible.filter { area(it) == maxArea })
    }

    internal fun selectDisplayMode(
        modes: List<DisplayModeSpec>,
        activeMode: DisplayModeSpec,
        frameRate: Float,
        videoWidth: Int?,
        videoHeight: Int?,
        resolutionMatchingEnabled: Boolean
    ): DisplayModeSpec? {
        if (resolutionMatchingEnabled && hasValidVideoSize(videoWidth, videoHeight)) {
            val sizeGroups = resolutionCandidateGroups(
                modes = modes,
                videoWidth = videoWidth ?: activeMode.width,
                videoHeight = videoHeight ?: activeMode.height
            )
            if (sizeGroups.isEmpty()) return null
            // Frame rate first: the smallest size that shows the rate exactly or doubled.
            for (group in sizeGroups) {
                (pickBestForTarget(group, frameRate) ?: pickBestForTarget(group, frameRate * 2f))
                    ?.let { return it }
            }
            return chooseBestModeForFrameRate(activeMode, sizeGroups.first(), frameRate)
        }

        val sameSizeModes = modes.filter {
            it.width == activeMode.width && it.height == activeMode.height
        }
        if (sameSizeModes.isEmpty()) return null
        if (!resolutionMatchingEnabled && sameSizeModes.size <= 1) return null
        return chooseBestModeForFrameRate(activeMode, sameSizeModes, frameRate)
    }

    suspend fun matchFrameRateAndWait(
        activity: Activity,
        frameRate: Float,
        videoWidth: Int? = null,
        videoHeight: Int? = null,
        resolutionMatchingEnabled: Boolean = false
    ): DisplayModeSwitchResult? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return null
        if (frameRate <= 0f) return null

        val switchPlan = withContext(Dispatchers.Main) {
            val window = activity.window ?: return@withContext null
            val display = window.decorView.display ?: return@withContext null
            val activeMode = display.mode
            val supportedModes = display.supportedModes.toList()

            val selected = selectDisplayMode(
                modes = supportedModes.map { it.toSpec() },
                activeMode = activeMode.toSpec(),
                frameRate = frameRate,
                videoWidth = videoWidth,
                videoHeight = videoHeight,
                resolutionMatchingEnabled = resolutionMatchingEnabled
            )
            val modeBest = selected?.let { spec ->
                supportedModes.firstOrNull { it.modeId == spec.modeId }
                    ?: activeMode.takeIf { it.modeId == spec.modeId }
            }
            if (modeBest == null) {
                return@withContext Pair<Display.Mode?, DisplayModeSwitchResult?>(
                    null,
                    DisplayModeSwitchResult(activeMode)
                )
            }
            recordOriginalMode(display)
            requestDisplayModeIfNeeded(window, activeMode.modeId, modeBest.modeId)
            if (modeBest.modeId == activeMode.modeId) {
                Log.d(TAG, "Display already at optimal rate ${activeMode.refreshRate}Hz for ${frameRate}fps")
                return@withContext Pair<Display.Mode?, DisplayModeSwitchResult?>(
                    null,
                    DisplayModeSwitchResult(activeMode)
                )
            }

            Log.d(
                TAG,
                "Switching display mode: ${activeMode.refreshRate}Hz -> ${modeBest.refreshRate}Hz " +
                    "(video ${frameRate}fps)"
            )

            Pair(modeBest, null)
        } ?: return null

        val immediateResult = switchPlan.second
        if (immediateResult != null) return immediateResult

        val expectedMode = switchPlan.first ?: return null
        return awaitDisplayMode(expectedMode) {
            withContext(Dispatchers.Main) { activity.window?.decorView?.display?.mode }
        }
    }

    internal suspend fun awaitDisplayMode(
        expectedMode: Display.Mode,
        readMode: suspend () -> Display.Mode?
    ): DisplayModeSwitchResult? {
        var stablePolls = 0
        var lastMode: Display.Mode? = null
        val start = System.currentTimeMillis()

        while (System.currentTimeMillis() - start < SWITCH_TIMEOUT_MS) {
            val mode = readMode() ?: run {
                Log.w(TAG, "Display unavailable while waiting for mode ${expectedMode.modeId}")
                return lastMode?.let { DisplayModeSwitchResult(it, confirmed = false) }
            }

            lastMode = mode
            // Selection tolerates nearby rates. Only the requested ID distinguishes
            // 23.976 from 24 Hz and modes with the same rate at different resolutions.
            if (mode.modeId == expectedMode.modeId) {
                stablePolls += 1
                if (stablePolls >= SWITCH_REQUIRED_STABLE_POLLS) {
                    Log.d(
                        TAG,
                        "Display mode switch stabilized at ${mode.refreshRate}Hz (modeId=${mode.modeId})"
                    )
                    return DisplayModeSwitchResult(mode)
                }
            } else {
                stablePolls = 0
            }
            delay(SWITCH_POLL_INTERVAL_MS)
        }

        val fallbackMode = lastMode ?: return null
        Log.w(
            TAG,
            "Display mode polling timed out after ${SWITCH_TIMEOUT_MS}ms, using ${fallbackMode.refreshRate}Hz"
        )
        return DisplayModeSwitchResult(fallbackMode, confirmed = false)
    }

    fun cleanupDisplayListener() {
        // Kept for API compatibility with existing call sites.
    }

    fun clearOriginalDisplayMode() {
        originalModeId = null
    }

    // HDMI can still report the old mode after a request. On exit or a source switch,
    // supersede a conflicting preference even when the target is already on screen.
    internal fun requestDisplayModeIfNeeded(window: Window, activeModeId: Int, targetModeId: Int) {
        val params = window.attributes
        val preferred = params.preferredDisplayModeId
        if (preferred == targetModeId || (preferred == 0 && activeModeId == targetModeId)) return
        params.preferredDisplayModeId = targetModeId
        window.attributes = params
    }

    fun restoreOriginalDisplayMode(activity: Activity): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return false
        val targetModeId = originalModeId ?: return false

        return try {
            val window = activity.window ?: return false
            val display = window.decorView.display ?: return false
            cleanupDisplayListener()
            requestDisplayModeIfNeeded(window, display.mode.modeId, targetModeId)
            originalModeId = null
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to restore display mode", e)
            false
        }
    }

    fun snapToStandardRate(formatFrameRate: Float): Float {
        if (formatFrameRate <= 0f) return formatFrameRate
        return when {
            formatFrameRate in 23.90f..23.988f -> NTSC_FILM_FPS
            formatFrameRate in 23.988f..24.1f -> CINEMA_24_FPS
            formatFrameRate in 24.9f..25.1f -> 25f
            formatFrameRate in 29.90f..29.985f -> 30000f / 1001f
            formatFrameRate in 29.985f..30.1f -> 30f
            formatFrameRate in 49.9f..50.1f -> 50f
            formatFrameRate in 59.9f..59.97f -> 60000f / 1001f
            formatFrameRate in 59.97f..60.1f -> 60f
            else -> formatFrameRate
        }
    }

    /**
     * Interlaced video is shown one picture per field once the decoder deinterlaces it, so 25 and 30 fps
     * interlaced needs 50 and 60 Hz. At the frame rate every second picture is dropped.
     */
    fun displayRateFor(frameRate: Float, interlaced: Boolean): Float =
        if (interlaced && frameRate in 24.9f..30.1f) frameRate * 2f else frameRate

    /** The display shows the frame rate of an interlaced 25 or 30 fps video instead of its field rate. */
    fun isFrameRateNotFieldRate(refreshRate: Float, frameRate: Float): Boolean =
        displayRateFor(frameRate, interlaced = true) != frameRate && matchesTargetRefresh(refreshRate, frameRate)

    // Samples come in decode order. With B-frames that is not presentation order, and the newest samples
    // of any read can be ahead of frames that were never read, so sort and leave those out.
    // skipFirst drops the lowest timestamps after sorting, not the first samples decoded.
    internal fun averageSampleDurationUs(timestampsUs: List<Long>, skipFirst: Int, skipLast: Int): Float? {
        val sorted = timestampsUs.sorted()
        val last = sorted.size - 1 - skipLast
        val intervals = last - skipFirst
        if (intervals < 30) return null
        val average = (sorted[last] - sorted[skipFirst]).toFloat() / intervals
        return average.takeIf { it > 0f }
    }

    private fun snapProbeRateByFrameDuration(measuredFps: Float, averageFrameDurationUs: Float): Float {
        if (measuredFps in 23.5f..24.5f) {
            val frameUs23976 = 1_000_000f / NTSC_FILM_FPS
            val frameUs24 = 1_000_000f / CINEMA_24_FPS
            val diff23976 = abs(averageFrameDurationUs - frameUs23976)
            val diff24 = abs(averageFrameDurationUs - frameUs24)
            val nearestCinema = if (diff23976 <= diff24) NTSC_FILM_FPS else CINEMA_24_FPS
            val nearestDiff = min(diff23976, diff24)

            // If probe timing is reasonably close to cinema cadence, trust frame-duration matching.
            if (nearestDiff <= 120f) {
                return nearestCinema
            }
        }
        return snapToStandardRate(measuredFps)
    }

    internal fun isValidVideoFrameRate(frameRate: Float): Boolean {
        return frameRate.isFinite() && frameRate in MIN_VALID_VIDEO_FPS..MAX_VALID_VIDEO_FPS
    }

    private val probeHttpClient by lazy {
        com.nuvio.tv.ui.screens.player.PlayerPlaybackNetworking.playbackHttpClient.newBuilder()
            .connectTimeout(8, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(12, java.util.concurrent.TimeUnit.SECONDS)
            .writeTimeout(6, java.util.concurrent.TimeUnit.SECONDS)
            .callTimeout(14, java.util.concurrent.TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)
            .build()
    }

    /** Tiny Range used only to pay cold debrid/CDN TTFB before the real head/tail probe. */
    internal const val AFR_CDN_WARMUP_MAX_BYTES = 262_144L // 256 KiB

    // Coroutine cancellation cannot interrupt blocking OkHttp calls; the probe chain polls this
    // between stages and inside download loops so a cancelled preflight stops downloading.
    internal val NEVER_CANCELLED: () -> Boolean = { false }

    /**
     * Issues a small `bytes=0-(N-1)` GET so TLS + debrid origin spin-up happen on a cheap
     * request. The following 4 MB head / moov tail then reuse the warmed connection pool.
     * Failures are ignored — warmup is best-effort.
     */
    internal fun warmHttpOriginForAfrProbe(
        url: String,
        headers: Map<String, String>,
        isCancelled: () -> Boolean = NEVER_CANCELLED
    ): Boolean {
        val scheme = parseUriScheme(url)
        if (scheme != "http" && scheme != "https") return false
        if (isCancelled()) return false

        val requestBuilder = okhttp3.Request.Builder()
            .url(url)
            .header("Range", "bytes=0-${AFR_CDN_WARMUP_MAX_BYTES - 1}")

        if (headers.none { it.key.equals("User-Agent", ignoreCase = true) }) {
            requestBuilder.header(
                "User-Agent",
                com.nuvio.tv.ui.screens.player.PlayerMediaSourceFactory.DEFAULT_USER_AGENT
            )
        }
        headers.forEach { (k, v) ->
            if (v.isNotBlank() && !k.equals("Range", ignoreCase = true)) {
                requestBuilder.header(k, v)
            }
        }

        val call = probeHttpClient.newCall(requestBuilder.build())
        return try {
            call.execute().use { response ->
                if (response.code != 206 && response.code != 200) {
                    Log.d(TAG, "AFR CDN warmup skipped (HTTP ${response.code})")
                    return false
                }
                val body = response.body ?: return false
                body.byteStream().use { input ->
                    val buffer = ByteArray(8192)
                    var total = 0L
                    while (total < AFR_CDN_WARMUP_MAX_BYTES) {
                        if (isCancelled()) {
                            call.cancel()
                            return false
                        }
                        val read = input.read(
                            buffer,
                            0,
                            minOf(buffer.size.toLong(), AFR_CDN_WARMUP_MAX_BYTES - total).toInt()
                        )
                        if (read <= 0) break
                        total += read
                    }
                    val warmed = total > 0L
                    if (warmed) {
                        Log.d(TAG, "AFR CDN warmup drained ${total}B (rangeSatisfied=${response.code == 206})")
                    }
                    warmed
                }
            }
        } catch (e: Exception) {
            call.cancel()
            Log.d(TAG, "AFR CDN warmup failed: ${e.message}")
            false
        }
    }

    fun detectFrameRateFromSource(
        context: Context,
        sourceUrl: String,
        headers: Map<String, String> = emptyMap(),
        mimeType: String? = null,
        filename: String? = null
    ): FrameRateDetection? {
        detectFrameRateWithOkHttpProbe(context, sourceUrl, headers, mimeType, filename)?.let { return it }
        detectFrameRateFromNextLib(context, sourceUrl, headers, mimeType, filename)?.let { return it }
        return detectFrameRateFromExtractor(context, sourceUrl, headers)
    }

    fun detectFrameRateFromNextLib(
        context: Context,
        sourceUrl: String,
        headers: Map<String, String> = emptyMap(),
        mimeType: String? = null,
        filename: String? = null
    ): FrameRateDetection? {
        return detectFrameRateWithNextLib(context, sourceUrl, headers, mimeType, filename)
    }

    fun detectFrameRateFromExtractor(
        context: Context,
        sourceUrl: String,
        headers: Map<String, String> = emptyMap(),
        isCancelled: () -> Boolean = NEVER_CANCELLED
    ): FrameRateDetection? {
        if (isResolveProxyUrl(sourceUrl)) {
            val embeddedResolveUrl = extractEmbeddedResolveUrl(sourceUrl)
            if (!embeddedResolveUrl.isNullOrBlank()) {
                detectFrameRateWithExtractor(context, embeddedResolveUrl, headers, isCancelled = isCancelled)
                    ?.let { return it }
            }
        }
        return detectFrameRateWithExtractor(context, sourceUrl, headers, isCancelled = isCancelled)
    }

    internal fun isMp4Source(
        sourceUrl: String,
        mimeType: String? = null,
        filename: String? = null
    ): Boolean {
        if (mimeType?.equals(MimeTypes.VIDEO_MP4, ignoreCase = true) == true ||
            mimeType?.equals("video/iso.segment", ignoreCase = true) == true) return true
        if (filename != null) {
            val lower = filename.lowercase(Locale.ROOT)
            if (lower.endsWith(".mp4") || lower.endsWith(".m4v") || lower.endsWith(".mov")) return true
        }
        val normalized = sourceUrl.substringBefore('?').lowercase(Locale.ROOT)
        return normalized.endsWith(".mp4") || normalized.endsWith(".m4v") || normalized.endsWith(".mov")
    }

    internal fun parseContentRangeTotalLength(contentRangeHeader: String?): Long? {
        if (contentRangeHeader.isNullOrBlank()) return null
        val totalStr = contentRangeHeader.substringAfter('/', missingDelimiterValue = "").trim()
        if (totalStr == "*") return null
        return totalStr.toLongOrNull()?.takeIf { it > 0L }
    }


    internal data class HttpRangeFetchResult(
        val success: Boolean,
        val totalContentLength: Long? = null,
        /** True only when the server honored Range with HTTP 206. */
        val rangeSatisfied: Boolean = false
    )

    internal fun patchMdatHeaderForCompactMp4(targetFile: java.io.File, moovOffset: Long) {
        if (!targetFile.exists() || targetFile.length() < 32) return
        runCatching {
            java.io.RandomAccessFile(targetFile, "rw").use { raf ->
                var pos = 0L
                val fileLen = raf.length()
                while (pos + 8 <= fileLen && pos < moovOffset) {
                    raf.seek(pos)
                    val boxSize32 = raf.readInt().toLong() and 0xFFFFFFFFL
                    val type = ByteArray(4)
                    raf.readFully(type)
                    val typeStr = String(type, Charsets.US_ASCII)

                    val is64Bit = boxSize32 == 1L
                    val actualBoxSize = if (is64Bit) {
                        raf.readLong()
                    } else if (boxSize32 == 0L) {
                        fileLen - pos
                    } else {
                        boxSize32
                    }

                    if (typeStr == "mdat") {
                        val newMdatSize = (moovOffset - pos).coerceAtLeast(8L)
                        raf.seek(pos)
                        if (is64Bit) {
                            raf.writeInt(1)
                            raf.write("mdat".toByteArray(Charsets.US_ASCII))
                            raf.writeLong(newMdatSize)
                        } else {
                            raf.writeInt(newMdatSize.toInt())
                        }
                        Log.d(TAG, "Patched mdat box size to $newMdatSize for compact MP4 probe at pos $pos")
                        break
                    }

                    if (actualBoxSize <= 0) break
                    pos += actualBoxSize
                }
            }
        }
    }

    // Box types a valid MP4/MOV/fMP4 stream can start with: ftyp/styp (ISO BMFF / DASH),
    // moov/moof/sidx (header or segment first), free/skip/wide/pnot (QuickTime padding),
    // mdat (raw QuickTime with moov at the end), uuid (camera vendor boxes).
    private val MP4_LEADING_BOX_TYPES = setOf(
        "ftyp", "styp", "moov", "moof", "sidx", "free", "skip", "wide", "mdat", "pnot", "uuid"
    )

    internal fun hasFtypAtom(file: java.io.File): Boolean {
        if (!file.exists() || file.length() < 8) return false
        return runCatching {
            java.io.RandomAccessFile(file, "r").use { raf ->
                val bytes = ByteArray(8)
                raf.readFully(bytes)
                val size32 = ((bytes[0].toLong() and 0xFF) shl 24) or
                    ((bytes[1].toLong() and 0xFF) shl 16) or
                    ((bytes[2].toLong() and 0xFF) shl 8) or
                    (bytes[3].toLong() and 0xFF)
                // 0 = box extends to EOF, 1 = 64-bit size follows, otherwise header-inclusive size.
                val sizePlausible = size32 == 0L || size32 == 1L || size32 >= 8L
                val type = String(bytes, 4, 4, java.nio.charset.StandardCharsets.US_ASCII)
                sizePlausible && type in MP4_LEADING_BOX_TYPES
            }
        }.getOrDefault(false)
    }

    /** EBML / Matroska magic at file start (`1A 45 DF A3`) — used for extensionless MKV detection. */
    internal fun hasEbmlHeader(file: java.io.File): Boolean {
        if (!file.exists() || file.length() < 4) return false
        return runCatching {
            java.io.RandomAccessFile(file, "r").use { raf ->
                val bytes = ByteArray(4)
                raf.readFully(bytes)
                bytes[0] == 0x1A.toByte() &&
                    bytes[1] == 0x45.toByte() &&
                    bytes[2] == 0xDF.toByte() &&
                    bytes[3] == 0xA3.toByte()
            }
        }.getOrDefault(false)
    }

    internal fun hasMoovAtom(file: java.io.File): Boolean {
        if (!file.exists() || file.length() < 8) return false
        val fileLength = file.length()
        return runCatching {
            java.io.RandomAccessFile(file, "r").use { raf ->
                // Check head (first 4 MB)
                val headLen = fileLength.coerceAtMost(4_194_304L).toInt()
                val headBytes = ByteArray(headLen)
                raf.seek(0L)
                raf.readFully(headBytes)
                for (i in 0 until headBytes.size - 3) {
                    if (headBytes[i] == 0x6d.toByte() &&
                        headBytes[i + 1] == 0x6f.toByte() &&
                        headBytes[i + 2] == 0x6f.toByte() &&
                        headBytes[i + 3] == 0x76.toByte()
                    ) {
                        return@use true
                    }
                }

                // Check tail (last 32 MB) if file is larger than 4 MB
                if (fileLength > 4_194_304L) {
                    val tailSize = (fileLength - 4_194_304L).coerceAtMost(33_554_432L).toInt()
                    val tailBytes = ByteArray(tailSize)
                    raf.seek(fileLength - tailSize)
                    raf.readFully(tailBytes)
                    for (i in 0 until tailBytes.size - 3) {
                        if (tailBytes[i] == 0x6d.toByte() &&
                            tailBytes[i + 1] == 0x6f.toByte() &&
                            tailBytes[i + 2] == 0x6f.toByte() &&
                            tailBytes[i + 3] == 0x76.toByte()
                        ) {
                            return@use true
                        }
                    }
                }
                false
            }
        }.getOrDefault(false)
    }

    fun detectFrameRateWithOkHttpProbe(
        context: Context,
        sourceUrl: String,
        headers: Map<String, String> = emptyMap(),
        mimeType: String? = null,
        filename: String? = null,
        isTorrentStream: Boolean = false,
        isCancelled: () -> Boolean = NEVER_CANCELLED
    ): FrameRateDetection? {
        // This probe writes video snippets to a temporary file. Usenet stays
        // memory-backed; use the player's extractor/decoded-format AFR path.
        if (com.nuvio.tv.core.usenet.UsenetSidecar.isSessionUrl(sourceUrl)) return null
        val scheme = parseUriScheme(sourceUrl)
        if (scheme == "data") {
            // Addon-embedded inline HLS playlists (data:...;base64,<m3u8>) cannot be fetched
            // over HTTP; decode the playlist and probe its absolute media segment URLs.
            return detectFrameRateFromHlsPlaylist(
                context = context,
                playlistUrl = sourceUrl,
                headers = headers,
                playlistFile = null,
                isCancelled = isCancelled
            )
        }
        if (scheme != "http" && scheme != "https") return null
        if (isLiveStreamUrl(sourceUrl)) return null

        val targetUrl = if (isResolveProxyUrl(sourceUrl)) {
            extractEmbeddedResolveUrl(sourceUrl)?.takeIf { parseUriScheme(it) == "http" || parseUriScheme(it) == "https" } ?: sourceUrl
        } else {
            sourceUrl
        }

        val tempFile = try {
            java.io.File.createTempFile("afr_probe_", ".tmp", context.cacheDir)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to create temp file for AFR probe: ${e.message}")
            return null
        }

        try {
            // A local torrent may have the Tracks element long before it has 4 MiB of
            // contiguous pieces. Use the warmup bytes instead of discarding them.
            if (isTorrentStream) {
                val prefix = fetchHttpRangeBytes(
                    targetUrl, headers, "bytes=0-${AFR_CDN_WARMUP_MAX_BYTES - 1}",
                    AFR_CDN_WARMUP_MAX_BYTES, isCancelled
                )
                if (isCancelled()) return null
                prefix?.let(MatroskaAfrProbe::declaredFrameRateFromHead)?.let { return it }
            } else {
                warmHttpOriginForAfrProbe(targetUrl, headers, isCancelled)
            }

            // Pass 1: Head Range Probe (first 4 MB - bytes=0-4194303)
            val headMaxBytes = 4_194_304L + 65_536L
            val headResult = fetchHttpRangeToFile(
                targetUrl, headers, "bytes=0-4194303", headMaxBytes, tempFile, fileOffset = 0L,
                isCancelled = isCancelled
            )
            if (isCancelled()) return null
            val isMp4Detected = isMp4Source(targetUrl, mimeType, filename) || hasFtypAtom(tempFile)
            val isMkvDetected = isMkvSource(targetUrl, mimeType, filename) || hasEbmlHeader(tempFile)

            // HLS playlists carry no container metadata the file probes can read; resolve the
            // playlist to a media segment and measure its timestamps instead. On failure fall
            // through to the regular file probes in case the mime hint was wrong.
            if (isHlsSource(targetUrl, mimeType, filename) || fileStartsWithHlsPlaylist(tempFile)) {
                detectFrameRateFromHlsPlaylist(
                    context = context,
                    playlistUrl = targetUrl,
                    headers = headers,
                    playlistFile = tempFile,
                    isCancelled = isCancelled
                )?.let { return it }
            }

            if (headResult.success && tempFile.length() > 0) {
                // For MP4/MKV files where moov/header is in the first 4MB, probe immediately.
                // If moov is not in the first 4MB (Legacy MP4), skip local probing to save ~4.5s wasted parsing stall.
                //
                // Pass 1 uses a truncated head range only — never run MediaExtractor timestamp
                // sampling here. Sampling ~350 frames on an incomplete MKV/MP4 can hang for the
                // full OkHttp preflight budget and starve NextLib/extractor fallbacks (MPV total
                // AFR await is only ~18s). Declared KEY_FRAME_RATE / NextLib on the head chunk is enough.
                if (isMkvDetected) {
                    val mkvDetection = probeMkvFromHeadAndSparseTracks(
                        context = context,
                        targetUrl = targetUrl,
                        headers = headers,
                        tempFile = tempFile,
                        rangeSatisfied = headResult.rangeSatisfied,
                        isCancelled = isCancelled
                    )
                    if (mkvDetection != null) return mkvDetection
                    Log.d(TAG, "MKV OkHttp probe exhausted; aborting for full-URL NextLib/extractor fallback")
                    return null
                }

                if (!isMp4Detected || hasMoovAtom(tempFile)) {
                    val detection = detectFrameRateFromLocalFile(
                        context = context,
                        file = tempFile,
                        allowTimestampSampling = false
                    )
                    if (detection != null) {
                        Log.d(TAG, "OkHttp AFR probe Pass 1 (head 4MB) succeeded: FPS=${detection.snapped}")
                        return detection
                    }
                } else {
                    Log.d(TAG, "Pass 1 head 4MB does not contain 'moov' atom; proceeding directly to Pass 2 tail probe")
                }
            }

            // Pass 2: Sparse File Head (ftyp) + Tail (moov) for Legacy MP4/MOV
            // Writing tail at fileOffset=tailStart via RandomAccessFile preserves exact MP4 atom offsets (stco/co64) without breaking FFmpeg container parser.
            if (isMp4Detected) {
                if (!headResult.rangeSatisfied) {
                    Log.w(TAG, "CDN did not satisfy Range (no HTTP 206); skipping MP4 tail probe")
                    return null
                }
                if (isCancelled()) return null
                val contentLength = headResult.totalContentLength
                    ?: fetchContentLength(targetUrl, headers, isCancelled)
                if (contentLength > 4_194_304L) {
                    val nextBoxOffset = resolveMp4TailStartAfterMdat(
                        targetUrl = targetUrl,
                        headers = headers,
                        tempFile = tempFile,
                        contentLength = contentLength,
                        isCancelled = isCancelled
                    )
                    if (nextBoxOffset == null || nextBoxOffset >= contentLength) {
                        Log.w(TAG, "MP4 box parsing could not resolve mdat end, aborting probe")
                        return null
                    }
                    val tailStart = nextBoxOffset

                    val tailSizeBytes = contentLength - tailStart
                    // Apply a safety limit (e.g. max 128 MB) to prevent excessive network usage
                    val safeTailSizeBytes = tailSizeBytes.coerceAtMost(134_217_728L)
                    val tailRange = "bytes=$tailStart-${tailStart + safeTailSizeBytes - 1}"
                    val tailMaxBytes = safeTailSizeBytes + 65_536L

                    Log.d(TAG, "OkHttp AFR probe Pass 2 fetching range $tailRange (size: $safeTailSizeBytes bytes)")

                    // Strategy A: Sparse offset file (Head at 0, Tail at original tailStart)
                    // Preserves exact co64/stco sample chunk offsets for Android Stagefright native MPEG4Extractor.
                    // On ext4/f2fs, sparse file takes only 14 MB physical disk space despite 23GB+ reported file length.
                    val usableSpace = runCatching { context.cacheDir.usableSpace }.getOrDefault(0L)
                    if (usableSpace > 50_000_000L) { // Requires only 50 MB usable disk space for 14 MB sparse blocks
                        val tailResultSparse = fetchHttpRangeToFile(
                            targetUrl, headers, tailRange, tailMaxBytes, tempFile, fileOffset = tailStart,
                            isCancelled = isCancelled
                        )
                        if (tailResultSparse.success && tailResultSparse.rangeSatisfied && tempFile.length() > 0) {
                            val detection = detectFrameRateFromLocalFile(context, tempFile)
                            if (detection != null) {
                                Log.d(TAG, "OkHttp AFR probe Pass 2 (sparse head+tail file) succeeded for MP4: FPS=${detection.snapped}")
                                return detection
                            }
                        }
                    }

                    // Strategy B: Compact file fallback (Head 4MB + Tail concatenated)
                    if (isCancelled()) return null
                    tempFile.delete()
                    val headResultCompact = fetchHttpRangeToFile(
                        targetUrl, headers, "bytes=0-4194303", headMaxBytes, tempFile, fileOffset = 0L,
                        isCancelled = isCancelled
                    )
                    if (headResultCompact.success && headResultCompact.rangeSatisfied) {
                        val compactOffset = tempFile.length()
                        val tailResultCompact = fetchHttpRangeToFile(
                            targetUrl, headers, tailRange, tailMaxBytes, tempFile, fileOffset = compactOffset,
                            isCancelled = isCancelled
                        )
                        if (tailResultCompact.success && tailResultCompact.rangeSatisfied && tempFile.length() > 0) {
                            patchMdatHeaderForCompactMp4(tempFile, compactOffset)
                            val detection = detectFrameRateFromLocalFile(context, tempFile)
                            if (detection != null) {
                                Log.d(TAG, "OkHttp AFR probe Pass 2 (compact head+tail file) succeeded for MP4: FPS=${detection.snapped}")
                                return detection
                            }
                        }
                    }
                }
            }
        } catch (e: Throwable) {
            Log.w(TAG, "OkHttp AFR probe failed: ${e.message}")
        } finally {
            runCatching { tempFile.delete() }
        }
        return null
    }

    /**
     * MKV OkHttp path:
     * 1) Truncate torn EBML at the last complete Segment child, probe locally (no sample loop)
     * 2) If Tracks is missing/incomplete and CDN supports Range, SeekHead-sparse-fetch Tracks
     */
    internal fun probeMkvFromHeadAndSparseTracks(
        context: Context,
        targetUrl: String,
        headers: Map<String, String>,
        tempFile: java.io.File,
        rangeSatisfied: Boolean,
        isCancelled: () -> Boolean = NEVER_CANCELLED
    ): FrameRateDetection? {
        val layout = MatroskaAfrProbe.analyzeHead(tempFile)
        if (layout != null) {
            val before = tempFile.length()
            val truncated = MatroskaAfrProbe.truncateToSafePrefix(tempFile, layout)
            if (truncated != null && truncated < before) {
                Log.d(TAG, "MKV safe EBML truncate: $before -> $truncated bytes")
            }
            // Attachment-heavy releases push the first Cluster tens of MB in, far past the head
            // window, and a Cluster-less head makes demuxers discard the Tracks they just parsed.
            if (truncated != null && layout.tracksCompleteInPrefix && !layout.clusterInPrefix) {
                val patched = MatroskaAfrProbe.appendStubClusterForHeadProbe(
                    file = tempFile,
                    layout = layout,
                    contentEnd = truncated
                )
                if (patched != null) {
                    Log.d(TAG, "MKV head has no Cluster; appended stub Cluster (length=$patched)")
                } else {
                    Log.w(TAG, "MKV head has no Cluster and stub Cluster patch failed")
                }
            }
        }

        detectFrameRateFromLocalFile(
            context = context,
            file = tempFile,
            allowTimestampSampling = allowMkvLocalTimestampSampling(tempFile)
        )?.let { detection ->
            Log.d(TAG, "OkHttp AFR MKV Pass 1 (safe head) succeeded: FPS=${detection.snapped}")
            return detection
        }

        if (!rangeSatisfied) {
            Log.w(TAG, "CDN did not satisfy Range (no HTTP 206); skipping MKV Tracks sparse probe")
            return null
        }

        val tracksOffset = layout?.tracksAbsoluteOffset
        if (tracksOffset == null || tracksOffset < 0L) {
            Log.d(TAG, "MKV SeekHead did not resolve Tracks offset; skipping sparse probe")
            return null
        }

        // Tracks already fully in the safe prefix but NextLib still failed — sparse won't help
        // (likely missing DefaultDuration). Fall through to full-URL fallbacks.
        if (layout.tracksCompleteInPrefix) {
            Log.d(TAG, "MKV Tracks already complete in head but FPS not found; skipping sparse probe")
            return null
        }

        val usableSpace = runCatching { context.cacheDir.usableSpace }.getOrDefault(0L)
        if (usableSpace < 50_000_000L) {
            Log.w(TAG, "Insufficient cache space for MKV sparse Tracks probe")
            return null
        }

        // Peek Tracks header to learn exact element size, then fetch the full element (capped).
        if (isCancelled()) return null
        val peekBytes = 64L
        val peekFile = java.io.File(tempFile.parentFile, "afr_mkv_tracks_peek_${tempFile.name}")
        try {
            val peekResult = fetchHttpRangeToFile(
                url = targetUrl,
                headers = headers,
                rangeHeader = "bytes=$tracksOffset-${tracksOffset + peekBytes - 1}",
                maxBytes = peekBytes,
                targetFile = peekFile,
                fileOffset = 0L,
                isCancelled = isCancelled
            )
            if (!peekResult.success || !peekResult.rangeSatisfied || peekFile.length() < 4L) {
                Log.w(TAG, "MKV Tracks header peek failed")
                return null
            }
            val peekBuf = peekFile.readBytes()
            val tracksHeader = MatroskaAfrProbe.readElementFromBufferStart(peekBuf, tracksOffset)
            if (tracksHeader == null || tracksHeader.id != MatroskaAfrProbe.ID_TRACKS || tracksHeader.unknownSize) {
                Log.w(TAG, "MKV Tracks peek did not yield a sized Tracks element")
                return null
            }
            val tracksTotalSize = tracksHeader.headerSize + tracksHeader.dataSize
            if (tracksTotalSize <= 0L || tracksTotalSize > MatroskaAfrProbe.MAX_TRACKS_FETCH_BYTES) {
                Log.w(TAG, "MKV Tracks element size $tracksTotalSize outside probe limits")
                return null
            }

            // Keep the safe prefix at 0, then append Tracks contiguously at EOF. Writing at the
            // remote absolute offset creates a sparse hole that breaks Matroska demuxers.
            if (layout != null && layout.safePrefixLength > 0L && tempFile.length() > layout.safePrefixLength) {
                MatroskaAfrProbe.truncateToSafePrefix(tempFile, layout)
            }
            val tracksWriteOffset = tempFile.length()

            val tracksRange = "bytes=$tracksOffset-${tracksOffset + tracksTotalSize - 1}"
            Log.d(TAG, "OkHttp AFR MKV Pass 2 fetching Tracks range $tracksRange (append at $tracksWriteOffset)")
            val tracksResult = fetchHttpRangeToFile(
                url = targetUrl,
                headers = headers,
                rangeHeader = tracksRange,
                maxBytes = tracksTotalSize + 4_096L,
                targetFile = tempFile,
                fileOffset = tracksWriteOffset,
                isCancelled = isCancelled
            )
            if (!tracksResult.success || !tracksResult.rangeSatisfied) {
                Log.w(TAG, "MKV Tracks sparse fetch failed")
                return null
            }

            // Same rule as Pass 1: a Cluster-less file makes demuxers discard the Tracks they
            // just parsed, so terminate the sparse file with a stub Cluster + patched Segment size.
            if (!layout.clusterInPrefix) {
                val patched = MatroskaAfrProbe.appendStubClusterForHeadProbe(
                    file = tempFile,
                    layout = layout,
                    contentEnd = tempFile.length()
                )
                if (patched != null) {
                    Log.d(TAG, "MKV sparse Tracks file has no Cluster; appended stub Cluster (length=$patched)")
                } else {
                    Log.w(TAG, "MKV sparse Tracks stub Cluster patch failed")
                }
            }

            detectFrameRateFromLocalFile(
                context = context,
                file = tempFile,
                allowTimestampSampling = allowMkvLocalTimestampSampling(tempFile)
            )?.let { detection ->
                Log.d(TAG, "OkHttp AFR MKV Pass 2 (sparse Tracks) succeeded: FPS=${detection.snapped}")
                return detection
            }
        } finally {
            runCatching { peekFile.delete() }
        }
        return null
    }

    /**
     * Result of walking top-level MP4 boxes looking for the end of 'mdat'.
     * [NeedHeaderAt] means the next box header lies past the bytes currently present in the
     * local probe file (common when a large 'free'/'uuid' precedes 'mdat' and exceeds the
     * 4 MB head window) — caller should Range-peek ~64 bytes at [offset] and resume.
     */
    internal sealed class Mp4MdatWalkResult {
        data class Found(val mdatEnd: Long) : Mp4MdatWalkResult()
        data class NeedHeaderAt(val offset: Long) : Mp4MdatWalkResult()
        data object Failed : Mp4MdatWalkResult()
    }

    /**
     * Resolves the byte offset where the box after 'mdat' begins (typically 'moov').
     * Continues past non-mdat boxes whose payload is not in the local head by header-only skip,
     * peeking remote headers when needed.
     */
    private fun resolveMp4TailStartAfterMdat(
        targetUrl: String,
        headers: Map<String, String>,
        tempFile: java.io.File,
        contentLength: Long,
        isCancelled: () -> Boolean = NEVER_CANCELLED
    ): Long? {
        var startPos = 0L
        var lastPeekAt = -1L
        repeat(12) {
            if (isCancelled()) return null
            when (val walk = walkMp4BoxesForMdatEnd(tempFile, contentLength, startPos)) {
                is Mp4MdatWalkResult.Found -> {
                    Log.d(TAG, "MP4 mdat end resolved at ${walk.mdatEnd}")
                    return walk.mdatEnd
                }
                is Mp4MdatWalkResult.Failed -> {
                    Log.w(TAG, "MP4 box walk failed to resolve mdat end")
                    return null
                }
                is Mp4MdatWalkResult.NeedHeaderAt -> {
                    val peekAt = walk.offset
                    if (peekAt < 0L || peekAt >= contentLength) return null
                    // Same offset after a successful peek means the server returned fewer bytes
                    // than the box header needs; re-requesting would repeat identically.
                    if (peekAt == lastPeekAt) {
                        Log.w(TAG, "MP4 header peek at $peekAt made no progress; aborting")
                        return null
                    }
                    lastPeekAt = peekAt
                    val peekLen = 64L
                    val peekEnd = minOf(peekAt + peekLen - 1L, contentLength - 1L)
                    Log.d(TAG, "MP4 box walk needs header peek at $peekAt")
                    val peekResult = fetchHttpRangeToFile(
                        url = targetUrl,
                        headers = headers,
                        rangeHeader = "bytes=$peekAt-$peekEnd",
                        maxBytes = peekLen,
                        targetFile = tempFile,
                        fileOffset = peekAt,
                        isCancelled = isCancelled
                    )
                    if (!peekResult.success || !peekResult.rangeSatisfied) {
                        Log.w(TAG, "MP4 header peek failed at $peekAt")
                        return null
                    }
                    startPos = peekAt
                }
            }
        }
        Log.w(TAG, "MP4 box walk exceeded peek budget without resolving mdat end")
        return null
    }

    /**
     * Parses top-level MP4 boxes to find the end offset of 'mdat'.
     * Non-mdat boxes may be skipped using only their header size even when the payload is not
     * present locally (e.g. multi-MB 'free' padding larger than the 4 MB head window).
     */
    internal fun walkMp4BoxesForMdatEnd(
        file: java.io.File,
        contentLength: Long,
        startPos: Long = 0L
    ): Mp4MdatWalkResult {
        if (!file.exists() || contentLength <= 0L) return Mp4MdatWalkResult.Failed
        return runCatching {
            java.io.RandomAccessFile(file, "r").use { raf ->
                val fileLen = raf.length()
                var pos = startPos.coerceAtLeast(0L)
                repeat(64) {
                    if (pos >= contentLength) return@use Mp4MdatWalkResult.Failed
                    if (pos + 8L > fileLen) return@use Mp4MdatWalkResult.NeedHeaderAt(pos)

                    raf.seek(pos)
                    val size32 = raf.readInt().toLong() and 0xFFFFFFFFL
                    val typeBytes = ByteArray(4)
                    raf.readFully(typeBytes)
                    val type = String(typeBytes, java.nio.charset.StandardCharsets.US_ASCII)

                    val headerSize: Int
                    val boxSize: Long
                    when {
                        size32 == 1L -> {
                            if (pos + 16L > fileLen) return@use Mp4MdatWalkResult.NeedHeaderAt(pos)
                            val size64 = raf.readLong()
                            headerSize = 16
                            boxSize = size64
                        }
                        size32 == 0L -> {
                            headerSize = 8
                            boxSize = contentLength - pos
                        }
                        else -> {
                            headerSize = 8
                            boxSize = size32
                        }
                    }

                    if (boxSize < headerSize.toLong()) return@use Mp4MdatWalkResult.Failed

                    if (type == "mdat") {
                        val mdatEnd = pos + boxSize
                        return@use if (mdatEnd in (pos + headerSize.toLong())..contentLength) {
                            Mp4MdatWalkResult.Found(mdatEnd)
                        } else {
                            Mp4MdatWalkResult.Failed
                        }
                    }

                    // Header-only skip: payload need not be present in the local probe file.
                    pos += boxSize
                    if (pos < contentLength && pos + 8L > fileLen) {
                        return@use Mp4MdatWalkResult.NeedHeaderAt(pos)
                    }
                }
                Mp4MdatWalkResult.Failed
            }
        }.getOrDefault(Mp4MdatWalkResult.Failed)
    }

    /**
     * Parses top-level MP4 boxes from a local head file to determine the end offset of the 'mdat'
     * box. This allows pinpointing the start of the next box (typically 'moov') for tail range probing.
     * Returns null when the mdat header is not present locally (use [walkMp4BoxesForMdatEnd] + peek).
     */
    internal fun findNextBoxOffsetAfterMdat(file: java.io.File, contentLength: Long): Long? {
        return when (val walk = walkMp4BoxesForMdatEnd(file, contentLength)) {
            is Mp4MdatWalkResult.Found -> walk.mdatEnd
            else -> null
        }
    }

    internal fun fetchHttpRangeToFile(
        url: String,
        headers: Map<String, String>,
        rangeHeader: String,
        maxBytes: Long,
        targetFile: java.io.File,
        fileOffset: Long = 0L,
        isCancelled: () -> Boolean = NEVER_CANCELLED
    ): HttpRangeFetchResult {
        if (isCancelled()) return HttpRangeFetchResult(success = false)
        val requestBuilder = okhttp3.Request.Builder()
            .url(url)
            .header("Range", rangeHeader)

        if (headers.none { it.key.equals("User-Agent", ignoreCase = true) }) {
            requestBuilder.header("User-Agent", com.nuvio.tv.ui.screens.player.PlayerMediaSourceFactory.DEFAULT_USER_AGENT)
        }

        headers.forEach { (k, v) ->
            if (v.isNotBlank() && !k.equals("Range", ignoreCase = true)) {
                requestBuilder.header(k, v)
            }
        }

        val call = probeHttpClient.newCall(requestBuilder.build())
        return try {
            call.execute().use { response ->
                if (response.code != 206 && response.code != 200) {
                    Log.w(TAG, "fetchHttpRangeToFile server did not return 200/206 Content (code=${response.code})")
                    return HttpRangeFetchResult(success = false)
                }
                val totalLength = parseContentRangeTotalLength(response.header("Content-Range"))
                    ?: response.header("Content-Length")?.toLongOrNull()

                val body = response.body ?: return HttpRangeFetchResult(success = false)
                body.byteStream().use { input ->
                    java.io.RandomAccessFile(targetFile, "rw").use { raf ->
                        if (fileOffset > 0L) {
                            raf.seek(fileOffset)
                        }
                        val buffer = ByteArray(8192)
                        var totalRead = 0L
                        while (totalRead < maxBytes) {
                            if (isCancelled()) {
                                call.cancel()
                                return HttpRangeFetchResult(success = false)
                            }
                            val toRead = minOf(buffer.size.toLong(), maxBytes - totalRead).toInt()
                            val bytesRead = input.read(buffer, 0, toRead)
                            if (bytesRead <= 0) break
                            raf.write(buffer, 0, bytesRead)
                            totalRead += bytesRead
                        }
                        HttpRangeFetchResult(
                            success = totalRead > 0,
                            totalContentLength = totalLength,
                            rangeSatisfied = response.code == 206
                        )
                    }
                }
            }
        } catch (e: Exception) {
            call.cancel()
            Log.w(TAG, "fetchHttpRangeToFile failed for url=$url range=$rangeHeader: ${e.message}")
            HttpRangeFetchResult(success = false)
        }
    }

    internal fun fetchContentLength(
        url: String,
        headers: Map<String, String>,
        isCancelled: () -> Boolean = NEVER_CANCELLED
    ): Long {
        if (isCancelled()) return -1L
        val requestBuilder = okhttp3.Request.Builder()
            .url(url)
            .head()

        if (headers.none { it.key.equals("User-Agent", ignoreCase = true) }) {
            requestBuilder.header("User-Agent", com.nuvio.tv.ui.screens.player.PlayerMediaSourceFactory.DEFAULT_USER_AGENT)
        }

        headers.forEach { (k, v) ->
            if (v.isNotBlank() && !k.equals("Range", ignoreCase = true)) {
                requestBuilder.header(k, v)
            }
        }

        val call = probeHttpClient.newCall(requestBuilder.build())
        return try {
            call.execute().use { response ->
                if (!response.isSuccessful) return -1L
                response.header("Content-Length")?.toLongOrNull() ?: -1L
            }
        } catch (_: Exception) {
            call.cancel()
            -1L
        }
    }

    private fun allowMkvLocalTimestampSampling(file: java.io.File): Boolean {
        val layout = MatroskaAfrProbe.analyzeHead(file) ?: return false
        return layout.clusterInPrefix
    }

    internal fun detectFrameRateFromLocalFile(
        context: Context,
        file: java.io.File,
        allowTimestampSampling: Boolean = true,
        isCancelled: () -> Boolean = NEVER_CANCELLED
    ): FrameRateDetection? {
        if (isCancelled()) return null
        detectFrameRateWithNextLibFromLocalFile(context, file)?.let {
            return if (localFileInterlaced(file)) it.copy(interlaced = true) else it
        }

        return detectFrameRateWithExtractor(
            context = context,
            sourceUrl = file.absolutePath,
            headers = emptyMap(),
            allowTimestampSampling = allowTimestampSampling,
            isCancelled = isCancelled
        )
    }

    private const val INTERLACE_HEAD_BYTES = 4 * 1024 * 1024

    private fun localFileInterlaced(file: java.io.File): Boolean {
        if (hasEbmlHeader(file)) {
            val fromHead = runCatching {
                val size = minOf(file.length(), INTERLACE_HEAD_BYTES.toLong()).toInt()
                val head = ByteArray(size)
                java.io.RandomAccessFile(file, "r").use { it.readFully(head) }
                MatroskaAfrProbe.videoInterlaceFromHead(head)
            }.getOrNull()
            if (fromHead != null) return fromHead
        }
        return runCatching {
            val extractor = MediaExtractor()
            try {
                extractor.setDataSource(file.absolutePath)
                (0 until extractor.trackCount).map { extractor.getTrackFormat(it) }
                    .firstOrNull { it.getString(android.media.MediaFormat.KEY_MIME)?.startsWith("video/") == true }
                    ?.let { mediaFormatInterlaced(it) } == true
            } finally {
                extractor.release()
            }
        }.getOrDefault(false)
    }

    private fun mediaFormatInterlaced(format: android.media.MediaFormat): Boolean {
        val mime = format.getString(android.media.MediaFormat.KEY_MIME)
        val setup = listOf("csd-0", "csd-1").mapNotNull { key ->
            runCatching { format.getByteBuffer(key) }.getOrNull()?.let { buffer ->
                val copy = buffer.duplicate()
                copy.rewind()
                ByteArray(copy.remaining()).also { copy.get(it) }
            }
        }
        return VideoInterlace.isInterlaced(mime, setup)
    }

    internal fun detectFrameRateWithNextLibFromLocalFile(
        context: Context,
        file: java.io.File
    ): FrameRateDetection? {
        try {
            val uri = Uri.fromFile(file)
            val mediaInfo = MediaInfoBuilder().from(context = context, uri = uri).build()
            if (mediaInfo != null) {
                try {
                    val video = mediaInfo.videoStream
                    if (video != null) {
                        val measured = video.frameRate.toFloat()
                        if (isValidVideoFrameRate(measured)) {
                            return FrameRateDetection(
                                raw = measured,
                                snapped = snapToStandardRate(measured),
                                videoWidth = video.frameWidth.takeIf { it > 0 },
                                videoHeight = video.frameHeight.takeIf { it > 0 }
                            )
                        }
                    }
                } finally {
                    runCatching { mediaInfo.release() }
                }
            }
        } catch (e: Throwable) {
            Log.d(TAG, "Local NextLib probe failed: ${e.message}")
        }
        return null
    }

    private fun detectFrameRateWithNextLib(
        context: Context,
        sourceUrl: String,
        headers: Map<String, String>,
        mimeType: String? = null,
        filename: String? = null
    ): FrameRateDetection? {
        if (!shouldUseNextLibProbe(sourceUrl, headers, mimeType, filename)) return null

        val embeddedResolveUrl = extractEmbeddedResolveUrl(sourceUrl)
        val shouldPreferEmbedded = isResolveProxyUrl(sourceUrl)
        val candidates = buildList {
            if (shouldPreferEmbedded && !embeddedResolveUrl.isNullOrBlank() && embeddedResolveUrl != sourceUrl) {
                add(embeddedResolveUrl)
                add(sourceUrl)
                return@buildList
            }

            add(sourceUrl)
            if (!embeddedResolveUrl.isNullOrBlank() && embeddedResolveUrl != sourceUrl) {
                add(embeddedResolveUrl)
            }
        }

        candidates.forEach { candidateUrl ->
            var mediaInfo: MediaInfo? = null
            try {
                val uri = Uri.parse(candidateUrl)
                val builder = MediaInfoBuilder().from(context = context, uri = uri)
                mediaInfo = builder.build() ?: return@forEach

                val video = mediaInfo.videoStream ?: return@forEach
                val measured = video.frameRate.toFloat()
                if (!isValidVideoFrameRate(measured)) return@forEach

                return FrameRateDetection(
                    raw = measured,
                    snapped = snapToStandardRate(measured),
                    videoWidth = video.frameWidth.takeIf { it > 0 },
                    videoHeight = video.frameHeight.takeIf { it > 0 }
                )
            } catch (e: Throwable) {
                Log.w(TAG, "NextLib frame rate probe failed: ${e.message}")
            } finally {
                runCatching { mediaInfo?.release() }
            }
        }
        return null
    }

    private fun detectFrameRateWithExtractor(
        context: Context,
        sourceUrl: String,
        headers: Map<String, String>,
        allowTimestampSampling: Boolean = true,
        isCancelled: () -> Boolean = NEVER_CANCELLED
    ): FrameRateDetection? {
        val safeHeaders = headers
        val extractor = MediaExtractor()
        return try {
            val uri = Uri.parse(sourceUrl)
            when (uri.scheme?.lowercase()) {
                "http", "https" -> extractor.setDataSource(sourceUrl, safeHeaders)
                else -> extractor.setDataSource(context, uri, safeHeaders)
            }

            var videoTrackIndex = -1
            var videoFormat: android.media.MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(android.media.MediaFormat.KEY_MIME)
                if (mime?.startsWith("video/") == true) {
                    videoTrackIndex = i
                    videoFormat = format
                    break
                }
            }
            if (videoTrackIndex < 0) return null

            val detectedVideoWidth = videoFormat
                ?.takeIf { it.containsKey(android.media.MediaFormat.KEY_WIDTH) }
                ?.runCatching { getInteger(android.media.MediaFormat.KEY_WIDTH) }
                ?.getOrNull()
                ?.takeIf { it > 0 }
            val detectedVideoHeight = videoFormat
                ?.takeIf { it.containsKey(android.media.MediaFormat.KEY_HEIGHT) }
                ?.runCatching { getInteger(android.media.MediaFormat.KEY_HEIGHT) }
                ?.getOrNull()
                ?.takeIf { it > 0 }
            val interlaced = videoFormat?.let(::mediaFormatInterlaced) == true

            val declaredFrameRate = videoFormat
                ?.takeIf { it.containsKey(android.media.MediaFormat.KEY_FRAME_RATE) }
                ?.runCatching { getFloat(android.media.MediaFormat.KEY_FRAME_RATE) }
                ?.getOrNull()
            if (declaredFrameRate != null && isValidVideoFrameRate(declaredFrameRate)) {
                return FrameRateDetection(
                    raw = declaredFrameRate,
                    snapped = snapToStandardRate(declaredFrameRate),
                    videoWidth = detectedVideoWidth,
                    videoHeight = detectedVideoHeight,
                    interlaced = interlaced
                )
            }

            // Truncated OkHttp head probes must not enter the sample loop — it can block for seconds
            // on incomplete MKV/MP4 containers and exhaust the AFR preflight budget.
            if (!allowTimestampSampling) return null

            extractor.selectTrack(videoTrackIndex)
            val timestamps = ArrayList<Long>(400)
            val ignoreSamples = 3
            val targetSamples = 350 + ignoreSamples

            while (timestamps.size < targetSamples) {
                if (isCancelled()) return null
                val ts = extractor.sampleTime
                if (ts < 0) break
                timestamps.add(ts)
                if (!extractor.advance()) break
            }

            val averageFrameDurationUs =
                averageSampleDurationUs(timestamps, ignoreSamples, TIMESTAMP_REORDER_MARGIN) ?: return null

            val measured = 1_000_000f / averageFrameDurationUs
            if (!isValidVideoFrameRate(measured)) return null

            FrameRateDetection(
                raw = measured,
                snapped = snapProbeRateByFrameDuration(measured, averageFrameDurationUs),
                videoWidth = detectedVideoWidth,
                videoHeight = detectedVideoHeight,
                interlaced = interlaced
            )
        } catch (e: Exception) {
            Log.w(TAG, "Frame rate probe failed: ${e.message}")
            null
        } finally {
            try {
                extractor.release()
            } catch (_: Exception) {
            }
        }
    }

    // ─────────────────────────────────────────────────────────────────────────
    // HLS frame-rate probing
    //
    // m3u8 playlists expose no frame rate and the playlist bytes themselves are not media.
    // Resolve master -> media playlist -> first clear segment, then measure the frame rate
    // from the segment: MPEG-TS via PES PTS timestamps (works even for SAMPLE-AES, whose PES
    // headers stay cleartext), fMP4 via the local NextLib/MediaExtractor probes.
    // ─────────────────────────────────────────────────────────────────────────

    internal data class HlsMediaSegment(
        val uri: String,
        val byteRangeStart: Long?,
        val byteRangeLength: Long?,
        val sequenceNumber: Long,
        val keyMethod: String?,
        val keyUri: String?,
        val keyIv: String?
    ) {
        val aes128Encrypted: Boolean get() = keyMethod == "AES-128"
    }

    internal data class HlsMediaPlaylist(
        val segments: List<HlsMediaSegment>,
        val initUri: String?,
        val initByteRangeStart: Long? = null,
        val initByteRangeLength: Long? = null
    )

    internal fun isHlsSource(
        sourceUrl: String,
        mimeType: String? = null,
        filename: String? = null
    ): Boolean {
        if (!mimeType.isNullOrBlank()) {
            val normalized = mimeType.lowercase(Locale.ROOT)
            if (normalized.contains("mpegurl") || normalized.contains("m3u8")) return true
        }
        filename?.lowercase(Locale.ROOT)?.let {
            if (it.endsWith(".m3u8") || it.endsWith(".m3u")) return true
        }
        val normalized = sourceUrl.substringBefore('?').lowercase(Locale.ROOT)
        if (normalized.startsWith("data:")) {
            val meta = normalized.substringBefore(',')
            return meta.contains("mpegurl") || meta.contains(".m3u8")
        }
        return normalized.endsWith(".m3u8") || normalized.endsWith(".m3u")
    }

    internal fun FrameRateDetection.withFallbackVideoSize(
        width: Int?,
        height: Int?
    ): FrameRateDetection {
        if (hasValidVideoSize(videoWidth, videoHeight)) return this
        val validWidth = width?.takeIf { it > 0 } ?: return this
        val validHeight = height?.takeIf { it > 0 } ?: return this
        return copy(videoWidth = validWidth, videoHeight = validHeight)
    }

    /**
     * Decodes an inline `data:` URI carrying an HLS playlist, e.g. addon-embedded
     * `data:application/vnd.apple.mpegurl;...;base64,<m3u8>`. Returns the playlist text only
     * when the payload actually is an #EXTM3U playlist.
     */
    internal fun decodeInlineHlsPlaylist(dataUri: String): String? {
        if (!dataUri.startsWith("data:", ignoreCase = true)) return null
        val comma = dataUri.indexOf(',')
        if (comma <= "data:".length || comma >= dataUri.lastIndex) return null
        val meta = dataUri.substring("data:".length, comma)
        val params = meta.split(';')
        val rawPayload = dataUri.substring(comma + 1)
        // base64 inflates ~4/3 over the raw playlist (and percent-encoding up to 3x); cap up front.
        if (rawPayload.length.toLong() > HLS_PLAYLIST_MAX_BYTES * 2) return null
        val text = if (params.any { it.trim().equals("base64", ignoreCase = true) }) {
            // Strip any URI fragment (never valid in base64) and percent-decode %3D/%2F/%2B
            // like ExoPlayer's Uri.getSchemeSpecificPart() does before base64 decoding.
            val payload = rawPayload.substringBefore('#')
            val normalizedPayload = if ('%' in payload) {
                percentDecodeDataUriPayload(payload)?.let { String(it, Charsets.US_ASCII) }
                    ?: return null
            } else {
                payload
            }
            val bytes = normalizedPayload.decodeBase64()?.toByteArray() ?: return null
            String(bytes, Charsets.UTF_8)
        } else {
            percentDecodeDataUriPayload(rawPayload)?.let { String(it, Charsets.UTF_8) } ?: return null
        }
        val normalized = text.trimStart { it <= ' ' || it == '\uFEFF' }
        return normalized.takeIf { it.startsWith("#EXTM3U") }
    }

    /**
     * Minimal percent-decoder for `data:` URI payloads. Only %XX escapes are expanded;
     * '+' is left untouched (it is a literal plus in data URIs and base64, not a space).
     */
    private fun percentDecodeDataUriPayload(payload: String): ByteArray? {
        val out = java.io.ByteArrayOutputStream(payload.length)
        var i = 0
        while (i < payload.length) {
            val c = payload[i]
            if (c == '%') {
                if (i + 2 >= payload.length) return null
                val value = payload.substring(i + 1, i + 3).toIntOrNull(16) ?: return null
                out.write(value)
                i += 3
            } else {
                if (c.code > 0x7F) return null
                out.write(c.code)
                i++
            }
        }
        return out.toByteArray()
    }

    private fun looksLikeHlsPlaylistText(text: String): Boolean {
        return text.trimStart { it <= ' ' || it == '\uFEFF' }.startsWith("#EXTM3U")
    }

    private fun fileStartsWithHlsPlaylist(file: java.io.File): Boolean {
        if (!file.exists() || file.length() < 7L) return false
        return runCatching {
            java.io.RandomAccessFile(file, "r").use { raf ->
                val bytes = ByteArray(32)
                val read = raf.read(bytes)
                if (read <= 0) return false
                looksLikeHlsPlaylistText(String(bytes, 0, read, Charsets.UTF_8))
            }
        }.getOrDefault(false)
    }

    private fun readPlaylistTextIfPlaylist(file: java.io.File): String? {
        if (!file.exists() || file.length() <= 0L) return null
        return runCatching {
            val length = file.length().coerceAtMost(HLS_PLAYLIST_MAX_BYTES)
            java.io.RandomAccessFile(file, "r").use { raf ->
                val bytes = ByteArray(length.toInt())
                raf.readFully(bytes)
                String(bytes, Charsets.UTF_8).takeIf {
                    looksLikeHlsPlaylistText(it)
                }
            }
        }.getOrNull()
    }

    /**
     * Range GET returning raw bytes (unlike [fetchHttpRangeToFile] which streams to disk).
     * A server that ignores Range (HTTP 200) is only acceptable when the requested range
     * starts at 0 — the response body is then the file prefix we wanted anyway.
     */
    private fun fetchHttpRangeBytes(
        url: String,
        headers: Map<String, String>,
        rangeHeader: String,
        maxBytes: Long,
        isCancelled: () -> Boolean
    ): ByteArray? {
        if (isCancelled()) return null
        val rangeStart = rangeHeader.substringAfter("bytes=", "")
            .substringBefore('-').toLongOrNull() ?: return null
        val request = try {
            val requestBuilder = okhttp3.Request.Builder()
                .url(url)
                .header("Range", rangeHeader)
            if (headers.none { it.key.equals("User-Agent", ignoreCase = true) }) {
                requestBuilder.header("User-Agent", com.nuvio.tv.ui.screens.player.PlayerMediaSourceFactory.DEFAULT_USER_AGENT)
            }
            headers.forEach { (k, v) ->
                if (v.isNotBlank() && !k.equals("Range", ignoreCase = true)) {
                    requestBuilder.header(k, v)
                }
            }
            requestBuilder.build()
        } catch (_: Exception) {
            return null
        }
        val call = probeHttpClient.newCall(request)
        return try {
            call.execute().use { response ->
                val acceptable = response.code == 206 || (response.code == 200 && rangeStart == 0L)
                if (!acceptable) return null
                val body = response.body ?: return null
                body.byteStream().use { input ->
                    val out = java.io.ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    var total = 0L
                    while (total < maxBytes) {
                        if (isCancelled()) {
                            call.cancel()
                            return null
                        }
                        val read = input.read(buffer, 0, minOf(buffer.size.toLong(), maxBytes - total).toInt())
                        if (read <= 0) break
                        out.write(buffer, 0, read)
                        total += read
                    }
                    out.toByteArray()
                }
            }
        } catch (e: Exception) {
            call.cancel()
            null
        }
    }

    private fun fetchHttpGetBytes(
        url: String,
        headers: Map<String, String>,
        maxBytes: Long,
        isCancelled: () -> Boolean = NEVER_CANCELLED
    ): ByteArray? {
        if (isCancelled()) return null
        val request = try {
            val requestBuilder = okhttp3.Request.Builder().url(url)
            if (headers.none { it.key.equals("User-Agent", ignoreCase = true) }) {
                requestBuilder.header("User-Agent", com.nuvio.tv.ui.screens.player.PlayerMediaSourceFactory.DEFAULT_USER_AGENT)
            }
            headers.forEach { (k, v) ->
                if (v.isNotBlank() && !k.equals("Range", ignoreCase = true)) {
                    requestBuilder.header(k, v)
                }
            }
            requestBuilder.build()
        } catch (_: Exception) {
            return null
        }
        val call = probeHttpClient.newCall(request)
        return try {
            call.execute().use { response ->
                if (!response.isSuccessful) {
                    Log.w(TAG, "fetchHttpGetBytes server returned ${response.code} for host=${parseUriHost(url)}")
                    return null
                }
                val body = response.body ?: return null
                body.byteStream().use { input ->
                    val out = java.io.ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    var total = 0L
                    while (total < maxBytes) {
                        if (isCancelled()) {
                            call.cancel()
                            return null
                        }
                        val read = input.read(buffer, 0, minOf(buffer.size.toLong(), maxBytes - total).toInt())
                        if (read <= 0) break
                        out.write(buffer, 0, read)
                        total += read
                    }
                    out.toByteArray()
                }
            }
        } catch (e: Exception) {
            call.cancel()
            Log.w(TAG, "fetchHttpGetBytes failed for host=${parseUriHost(url)}: ${e.message}")
            null
        }
    }

    internal fun resolvePlaylistUri(base: String, ref: String): String {
        if (ref.startsWith("http://", ignoreCase = true) ||
            ref.startsWith("https://", ignoreCase = true)
        ) {
            return ref
        }
        if (ref.startsWith("//")) {
            // Protocol-relative ref. URI.resolve against an opaque base (e.g. a data:
            // playlist) returns "//host/path" unchanged, which no fetcher can use.
            val scheme = if (base.startsWith("http://", ignoreCase = true)) "http" else "https"
            return "$scheme:$ref"
        }
        return try {
            val resolved = java.net.URI(base).resolve(ref).toString()
            if (resolved.isNotBlank()) resolved else fallbackResolvePlaylistUri(base, ref)
        } catch (_: Exception) {
            fallbackResolvePlaylistUri(base, ref)
        }
    }

    private fun fallbackResolvePlaylistUri(base: String, ref: String): String {
        return when {
            ref.startsWith("//") -> {
                val scheme = base.substringBefore("://", missingDelimiterValue = "https")
                "$scheme:$ref"
            }
            ref.startsWith('/') -> {
                val schemeEnd = base.indexOf("://")
                if (schemeEnd > 0) base.substring(0, schemeEnd + 3) +
                    base.substring(schemeEnd + 3).substringBefore('/') + ref
                else ref
            }
            else -> base.substringBeforeLast('/', missingDelimiterValue = "")
                .substringBefore('?') + "/" + ref
        }
    }

    internal fun isHlsMasterPlaylist(playlist: String): Boolean {
        return playlist.lineSequence().any {
            it.trimStart().startsWith("#EXT-X-STREAM-INF") ||
                it.trimStart().startsWith("#EXT-X-I-FRAME-STREAM-INF")
        }
    }

    internal data class HlsMasterVariant(
        val uri: String,
        val bandwidth: Long,
        val frameRate: Float?,
        val width: Int?,
        val height: Int?
    )

    internal fun parseHlsMasterVariant(playlist: String): HlsMasterVariant? {
        var bestBandwidth = -1L
        var best: HlsMasterVariant? = null
        var pendingBandwidth = -1L
        var pendingFrameRate: Float? = null
        var pendingWidth: Int? = null
        var pendingHeight: Int? = null
        var hasPendingVariant = false
        for (rawLine in playlist.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("#EXT-X-STREAM-INF")) {
                pendingBandwidth = Regex("(?<![A-Z-])BANDWIDTH=(\\d+)")
                    .find(line)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: -1L
                pendingFrameRate = Regex("(?<![A-Z-])FRAME-RATE=([0-9]+(?:\\.[0-9]+)?)")
                    .find(line)?.groupValues?.getOrNull(1)?.toFloatOrNull()
                val resolution = Regex("(?<![A-Z-])RESOLUTION=(\\d+)x(\\d+)")
                    .find(line)?.groupValues
                pendingWidth = resolution?.getOrNull(1)?.toIntOrNull()
                pendingHeight = resolution?.getOrNull(2)?.toIntOrNull()
                hasPendingVariant = true
            } else if (line.startsWith("#")) {
                continue
            } else if (hasPendingVariant) {
                val candidate = HlsMasterVariant(
                    uri = line,
                    bandwidth = pendingBandwidth,
                    frameRate = pendingFrameRate,
                    width = pendingWidth,
                    height = pendingHeight
                )
                if (pendingBandwidth > bestBandwidth || best == null) {
                    bestBandwidth = pendingBandwidth
                    best = candidate
                }
                hasPendingVariant = false
                pendingBandwidth = -1L
                pendingFrameRate = null
                pendingWidth = null
                pendingHeight = null
            }
        }
        return best
    }

    internal fun parseHlsMasterVariantUri(playlist: String): String? {
        return parseHlsMasterVariant(playlist)?.uri
    }

    internal fun parseHlsMediaPlaylist(playlist: String): HlsMediaPlaylist? {
        if (!playlist.trimStart().startsWith("#EXTM3U")) return null
        var initUri: String? = null
        var initByteRangeStart: Long? = null
        var initByteRangeLength: Long? = null
        var mediaSequence = 0L
        var segmentIndex = 0L
        var keyMethod: String? = null
        var keyUri: String? = null
        var keyIv: String? = null
        var pendingByteRangeLength: Long? = null
        var pendingByteRangeOffset: Long? = null
        val byteRangeEndByUri = HashMap<String, Long>()
        val segments = ArrayList<HlsMediaSegment>()
        val uriAttribute = Regex("URI=\"([^\"]+)\"")
        val ivAttribute = Regex("IV=0x([0-9a-fA-F]+)")
        val byteRangePattern = Regex("(\\d+)(?:@(\\d+))?")
        val keyMethodPattern = Regex("METHOD=([A-Za-z0-9-]+)")
        val mediaSequencePattern = Regex("MEDIA-SEQUENCE:(\\d+)")

        for (rawLine in playlist.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            when {
                line.startsWith("#EXT-X-I-FRAMES-ONLY") -> return null
                line.startsWith("#EXT-X-MEDIA-SEQUENCE") -> {
                    mediaSequence = mediaSequencePattern.find(line)
                        ?.groupValues?.getOrNull(1)?.toLongOrNull() ?: mediaSequence
                }
                line.startsWith("#EXT-X-MAP") -> {
                    if (initUri == null) {
                        initUri = uriAttribute.find(line)?.groupValues?.getOrNull(1)
                        val mapRange = Regex("BYTERANGE=\"(\\d+)(?:@(\\d+))?\"").find(line)
                        if (mapRange != null) {
                            initByteRangeLength = mapRange.groupValues[1].toLongOrNull()
                            initByteRangeStart = mapRange.groupValues.getOrNull(2)?.toLongOrNull()
                        }
                    }
                }
                line.startsWith("#EXT-X-KEY") -> {
                    val method = keyMethodPattern.find(line)
                        ?.groupValues?.getOrNull(1)?.uppercase(Locale.ROOT)
                    if (method == null) continue
                    keyMethod = method
                    if (method == "NONE") {
                        keyUri = null
                        keyIv = null
                    } else {
                        keyUri = uriAttribute.find(line)?.groupValues?.getOrNull(1)
                        keyIv = ivAttribute.find(line)?.groupValues?.getOrNull(1)
                    }
                }
                line.startsWith("#EXT-X-BYTERANGE") -> {
                    val spec = line.substringAfter(':').trim()
                    val match = byteRangePattern.find(spec)
                    pendingByteRangeLength = match?.groupValues?.getOrNull(1)
                        ?.toLongOrNull()?.takeIf { it > 0 }
                    pendingByteRangeOffset = match?.groupValues?.getOrNull(2)?.toLongOrNull()
                }
                line.startsWith("#") -> Unit
                else -> {
                    val rangeLength = pendingByteRangeLength
                    val explicitOffset = pendingByteRangeOffset
                    pendingByteRangeLength = null
                    pendingByteRangeOffset = null
                    var rangeStart: Long? = null
                    if (rangeLength != null) {
                        // RFC 8216: a BYTERANGE without @offset continues where the previous
                        // byte-range segment of the same URI ended.
                        val start = explicitOffset ?: byteRangeEndByUri[line]
                        if (start == null) {
                            segmentIndex++
                            continue
                        }
                        rangeStart = start
                        byteRangeEndByUri[line] = start + rangeLength
                    }
                    segments += HlsMediaSegment(
                        uri = line,
                        byteRangeStart = rangeStart,
                        byteRangeLength = rangeLength,
                        sequenceNumber = mediaSequence + segmentIndex,
                        keyMethod = keyMethod,
                        keyUri = keyUri,
                        keyIv = keyIv
                    )
                    segmentIndex++
                }
            }
        }
        if (segments.isEmpty()) return null
        return HlsMediaPlaylist(
            segments = segments,
            initUri = initUri,
            initByteRangeStart = initByteRangeStart,
            initByteRangeLength = initByteRangeLength
        )
    }

    private fun detectFrameRateFromHlsPlaylist(
        context: Context,
        playlistUrl: String,
        headers: Map<String, String>,
        playlistFile: java.io.File?,
        isCancelled: () -> Boolean
    ): FrameRateDetection? {
        var currentUrl = playlistUrl
        val isInlineDataUri = parseUriScheme(playlistUrl) == "data"
        var playlistText: String = playlistFile?.let(::readPlaylistTextIfPlaylist)
            ?: if (isInlineDataUri) {
                decodeInlineHlsPlaylist(playlistUrl) ?: run {
                    Log.d(TAG, "HLS probe: failed to decode inline data: playlist")
                    return null
                }
            } else {
                fetchHttpGetBytes(currentUrl, headers, HLS_PLAYLIST_MAX_BYTES, isCancelled)
                    ?.toString(Charsets.UTF_8)
                    ?: run {
                        Log.d(TAG, "HLS probe: failed to fetch initial playlist")
                        return null
                    }
            }
        if (!looksLikeHlsPlaylistText(playlistText)) {
            Log.d(TAG, "HLS probe: initial payload is not #EXTM3U (inline=$isInlineDataUri)")
            return null
        }

        // Master playlists can nest (master -> variant master -> media playlist); follow up
        // to two hops before giving up. Keep any RESOLUTION from the selected variant so
        // segment-based measurements (which lack dimensions on TS) still support resolution
        // matching when FRAME-RATE is absent.
        var masterHops = 0
        var resolvedWidth: Int? = null
        var resolvedHeight: Int? = null
        while (isHlsMasterPlaylist(playlistText) && masterHops < 2) {
            val variant = parseHlsMasterVariant(playlistText) ?: run {
                Log.d(TAG, "HLS probe: master playlist hop $masterHops had no selectable variant")
                return null
            }
            val variantWidth = variant.width?.takeIf { it > 0 }
            val variantHeight = variant.height?.takeIf { it > 0 }
            if (variantWidth != null && variantHeight != null) {
                resolvedWidth = variantWidth
                resolvedHeight = variantHeight
            }
            // Declared variant attributes are authoritative enough to skip the segment probe;
            // they also carry the resolution the segment measurement cannot provide.
            variant.frameRate?.takeIf(::isValidVideoFrameRate)?.let { declared ->
                Log.d(TAG, "HLS probe: master attributes fps=$declared size=${resolvedWidth}x${resolvedHeight}")
                return FrameRateDetection(
                    raw = declared,
                    snapped = snapToStandardRate(declared),
                    videoWidth = resolvedWidth,
                    videoHeight = resolvedHeight
                )
            }
            currentUrl = resolvePlaylistUri(currentUrl, variant.uri)
            val variantScheme = parseUriScheme(currentUrl)
            if (variantScheme != "http" && variantScheme != "https") {
                Log.d(TAG, "HLS probe: master variant resolved to unsupported scheme=$variantScheme")
                return null
            }
            playlistText = fetchHttpGetBytes(currentUrl, headers, HLS_PLAYLIST_MAX_BYTES, isCancelled)
                ?.toString(Charsets.UTF_8)
                ?: run {
                    Log.d(TAG, "HLS probe: failed to fetch variant playlist (hop=$masterHops)")
                    return null
                }
            if (!looksLikeHlsPlaylistText(playlistText)) {
                Log.d(TAG, "HLS probe: variant playlist response is not #EXTM3U (hop=$masterHops)")
                return null
            }
            masterHops++
        }
        if (isHlsMasterPlaylist(playlistText)) {
            Log.d(TAG, "HLS probe: exceeded max master playlist hops ($masterHops)")
            return null
        }

        val media = parseHlsMediaPlaylist(playlistText) ?: run {
            Log.d(TAG, "HLS probe: media playlist had no probeable segments (or I-FRAMES-ONLY)")
            return null
        }
        val initUrl = media.initUri?.let { resolvePlaylistUri(currentUrl, it) }

        var attemptedSegments = 0
        for (segment in media.segments.asSequence().take(HLS_MAX_SEGMENTS_TO_PROBE)) {
            if (isCancelled()) return null
            val segmentUrl = resolvePlaylistUri(currentUrl, segment.uri)
            val segmentScheme = parseUriScheme(segmentUrl)
            if (segmentScheme != "http" && segmentScheme != "https") {
                Log.d(TAG, "HLS probe: skipping segment with unsupported scheme=$segmentScheme")
                continue
            }
            attemptedSegments++
            detectFrameRateFromHlsSegment(
                context = context,
                segmentUrl = segmentUrl,
                headers = headers,
                byteRangeStart = segment.byteRangeStart,
                byteRangeLength = segment.byteRangeLength,
                sequenceNumber = segment.sequenceNumber,
                keyMethod = segment.keyMethod,
                keyUri = segment.keyUri?.let { resolvePlaylistUri(currentUrl, it) },
                keyIv = segment.keyIv,
                initUrl = initUrl,
                initByteRangeStart = media.initByteRangeStart,
                initByteRangeLength = media.initByteRangeLength,
                isCancelled = isCancelled
            )?.let { detection ->
                return detection.withFallbackVideoSize(resolvedWidth, resolvedHeight)
            }
        }
        Log.d(TAG, "HLS probe: exhausted $attemptedSegments segment(s) without FPS detection (hasInit=${initUrl != null})")
        return null
    }

    private fun detectFrameRateFromHlsSegment(
        context: Context,
        segmentUrl: String,
        headers: Map<String, String>,
        byteRangeStart: Long?,
        byteRangeLength: Long?,
        sequenceNumber: Long,
        keyMethod: String?,
        keyUri: String?,
        keyIv: String?,
        initUrl: String?,
        initByteRangeStart: Long?,
        initByteRangeLength: Long?,
        isCancelled: () -> Boolean
    ): FrameRateDetection? {
        if (byteRangeLength != null && byteRangeStart == null) {
            Log.d(TAG, "HLS probe: skipping segment with unresolved byte range")
            return null
        }
        val maxBytes = if (byteRangeLength != null && byteRangeLength > 0) {
            byteRangeLength.coerceAtMost(HLS_SEGMENT_PROBE_MAX_BYTES)
        } else {
            HLS_SEGMENT_PROBE_MAX_BYTES
        }
        val rangeBase = byteRangeStart ?: 0L

        if (keyMethod == "AES-128") {
            // Full-file CBC decryption needs the ciphertext prefix anyway; keep the
            // single-shot fetch for encrypted segments.
            if (byteRangeLength != null) {
                Log.d(TAG, "HLS probe: skipping AES-128 byte-ranged segment")
                return null
            }
            return probeEncryptedHlsSegment(
                context = context,
                segmentUrl = segmentUrl,
                headers = headers,
                maxBytes = maxBytes,
                keyUri = keyUri,
                keyIv = keyIv,
                sequenceNumber = sequenceNumber,
                initUrl = initUrl,
                initByteRangeStart = initByteRangeStart,
                initByteRangeLength = initByteRangeLength,
                isCancelled = isCancelled
            )
        }

        // Peek the first chunk to classify the payload, then either stream-parse the
        // MPEG-TS PES timestamps (stops as soon as enough samples are collected) or fall
        // back to the full-size fMP4 probe.
        val firstChunkBytes = minOf(HLS_TS_CHUNK_BYTES, maxBytes)
        val firstChunk = fetchHlsSegmentPrefix(
            url = segmentUrl,
            headers = headers,
            rangeBase = rangeBase,
            length = firstChunkBytes,
            isCancelled = isCancelled
        ) ?: run {
            Log.d(TAG, "HLS probe: segment prefix fetch failed")
            return null
        }
        if (firstChunk.isEmpty()) {
            Log.d(TAG, "HLS probe: segment prefix fetch returned 0 bytes")
            return null
        }

        if (tsSyncOffset(firstChunk) != null) {
            val detection = probeHlsTsSegmentStreaming(
                segmentUrl = segmentUrl,
                headers = headers,
                rangeBase = rangeBase,
                maxBytes = maxBytes,
                firstChunk = firstChunk,
                isCancelled = isCancelled
            )
            if (detection == null) {
                Log.d(TAG, "HLS probe: TS PES streaming probe yielded no FPS")
            }
            return detection
        }

        if (looksLikeFragmentedMp4(firstChunk)) {
            val detection = probeHlsFmp4SegmentRemote(
                context = context,
                segmentUrl = segmentUrl,
                headers = headers,
                rangeBase = rangeBase,
                maxBytes = maxBytes,
                firstChunk = firstChunk,
                firstChunkBytes = firstChunkBytes,
                initUrl = initUrl,
                initByteRangeStart = initByteRangeStart,
                initByteRangeLength = initByteRangeLength,
                isCancelled = isCancelled
            )
            if (detection == null) {
                Log.d(TAG, "HLS probe: fMP4 segment probe yielded no FPS (hasInit=${initUrl != null})")
            }
            return detection
        }

        val magicHex = firstChunk.take(8).joinToString("") { "%02x".format(it.toInt() and 0xFF) }
        Log.d(TAG, "HLS probe: unrecognized segment payload (size=${firstChunk.size}B, head=0x$magicHex)")
        return null
    }

    private fun probeHlsTsSegmentStreaming(
        segmentUrl: String,
        headers: Map<String, String>,
        rangeBase: Long,
        maxBytes: Long,
        firstChunk: ByteArray,
        isCancelled: () -> Boolean
    ): FrameRateDetection? {
        val sampler = HlsTsPesSampler()
        sampler.feed(firstChunk)
        var downloaded = firstChunk.size.toLong()
        while (sampler.result == null && !sampler.failed &&
            downloaded < maxBytes && !isCancelled()
        ) {
            val want = minOf(HLS_TS_CHUNK_BYTES, maxBytes - downloaded)
            val absStart = rangeBase + downloaded
            val chunk = fetchHttpRangeBytes(
                url = segmentUrl,
                headers = headers,
                rangeHeader = "bytes=$absStart-${absStart + want - 1}",
                maxBytes = want,
                isCancelled = isCancelled
            )
            if (chunk == null) {
                // Range rejected mid-stream (server ignores Range): refetch the whole
                // probe prefix with a plain GET and restart the sampler on it.
                return probeHlsTsSegmentPrefixFallback(
                    segmentUrl = segmentUrl,
                    headers = headers,
                    rangeBase = rangeBase,
                    maxBytes = maxBytes,
                    isCancelled = isCancelled
                )
            }
            if (chunk.isEmpty()) break
            downloaded += chunk.size
            sampler.feed(chunk)
        }
        return sampler.finish()
    }

    private fun probeHlsTsSegmentPrefixFallback(
        segmentUrl: String,
        headers: Map<String, String>,
        rangeBase: Long,
        maxBytes: Long,
        isCancelled: () -> Boolean
    ): FrameRateDetection? {
        val prefix = fetchHlsSegmentPrefix(
            url = segmentUrl,
            headers = headers,
            rangeBase = rangeBase,
            length = maxBytes,
            isCancelled = isCancelled
        ) ?: return null
        val sampler = HlsTsPesSampler()
        sampler.feed(prefix)
        return sampler.finish()
    }

    /**
     * Fetches [length] bytes starting at [rangeBase] of an HLS segment. Tries a Range
     * request first; if the server ignores Range (or the request fails), falls back to a
     * plain GET of the file prefix and slices out the wanted window. The plain-GET path
     * is capped so a huge byte-range offset cannot trigger an unbounded download.
     */
    private fun fetchHlsSegmentPrefix(
        url: String,
        headers: Map<String, String>,
        rangeBase: Long,
        length: Long,
        isCancelled: () -> Boolean
    ): ByteArray? {
        fetchHttpRangeBytes(
            url = url,
            headers = headers,
            rangeHeader = "bytes=$rangeBase-${rangeBase + length - 1}",
            maxBytes = length,
            isCancelled = isCancelled
        )?.takeIf { it.isNotEmpty() }?.let { return it }

        val needed = rangeBase + length
        if (needed > HLS_PROBE_PREFIX_FALLBACK_MAX_BYTES || needed > Int.MAX_VALUE) {
            return null
        }
        val data = fetchHttpGetBytes(url, headers, needed, isCancelled) ?: return null
        if (data.size.toLong() <= rangeBase) return null
        val end = minOf(data.size.toLong(), needed).toInt()
        return data.copyOfRange(rangeBase.toInt(), end).takeIf { it.isNotEmpty() }
    }

    private fun probeHlsFmp4SegmentRemote(
        context: Context,
        segmentUrl: String,
        headers: Map<String, String>,
        rangeBase: Long,
        maxBytes: Long,
        firstChunk: ByteArray,
        firstChunkBytes: Long,
        initUrl: String?,
        initByteRangeStart: Long?,
        initByteRangeLength: Long?,
        isCancelled: () -> Boolean
    ): FrameRateDetection? {
        // If the classification peek already reached EOF (returned fewer bytes than requested)
        // or already covered maxBytes, reuse it without a second HTTP request.
        val segmentData = if (firstChunk.size.toLong() < firstChunkBytes ||
            firstChunk.size.toLong() >= maxBytes
        ) {
            firstChunk
        } else {
            fetchHlsSegmentPrefix(
                url = segmentUrl,
                headers = headers,
                rangeBase = rangeBase,
                length = maxBytes,
                isCancelled = isCancelled
            ) ?: run {
                Log.d(TAG, "HLS probe: fMP4 full segment fetch failed")
                return null
            }
        }
        return probeHlsFmp4Segment(
            context = context,
            segmentData = segmentData,
            initUrl = initUrl,
            initByteRangeStart = initByteRangeStart,
            initByteRangeLength = initByteRangeLength,
            headers = headers,
            isCancelled = isCancelled
        )
    }

    private fun probeEncryptedHlsSegment(
        context: Context,
        segmentUrl: String,
        headers: Map<String, String>,
        maxBytes: Long,
        keyUri: String?,
        keyIv: String?,
        sequenceNumber: Long,
        initUrl: String?,
        initByteRangeStart: Long?,
        initByteRangeLength: Long?,
        isCancelled: () -> Boolean
    ): FrameRateDetection? {
        val segmentFile = try {
            java.io.File.createTempFile("afr_hls_seg_", ".tmp", context.cacheDir)
        } catch (e: Exception) {
            return null
        }
        try {
            val result = fetchHttpRangeToFile(
                url = segmentUrl,
                headers = headers,
                rangeHeader = "bytes=0-${maxBytes - 1}",
                maxBytes = maxBytes,
                targetFile = segmentFile,
                fileOffset = 0L,
                isCancelled = isCancelled
            )
            if (!result.success || segmentFile.length() <= 0L) {
                Log.d(TAG, "HLS probe: AES-128 segment fetch failed")
                return null
            }
            val data = decryptHlsAes128Segment(
                data = segmentFile.readBytes(),
                keyUri = keyUri,
                keyIv = keyIv,
                sequenceNumber = sequenceNumber,
                headers = headers,
                isCancelled = isCancelled
            ) ?: run {
                Log.d(TAG, "HLS probe: AES-128 segment decryption failed")
                return null
            }
            return probeHlsSegmentPayload(
                context = context,
                data = data,
                initUrl = initUrl,
                initByteRangeStart = initByteRangeStart,
                initByteRangeLength = initByteRangeLength,
                headers = headers,
                isCancelled = isCancelled
            )
        } catch (e: Exception) {
            return null
        } finally {
            runCatching { segmentFile.delete() }
        }
    }

    private fun probeHlsSegmentPayload(
        context: Context,
        data: ByteArray,
        initUrl: String?,
        initByteRangeStart: Long?,
        initByteRangeLength: Long?,
        headers: Map<String, String>,
        isCancelled: () -> Boolean
    ): FrameRateDetection? {
        if (data.isEmpty()) return null
        if (tsSyncOffset(data) != null) {
            return measureFrameRateFromTransportStream(data)
        }
        if (looksLikeFragmentedMp4(data)) {
            return probeHlsFmp4Segment(
                context = context,
                segmentData = data,
                initUrl = initUrl,
                initByteRangeStart = initByteRangeStart,
                initByteRangeLength = initByteRangeLength,
                headers = headers,
                isCancelled = isCancelled
            )
        }
        val magicHex = data.take(8).joinToString("") { "%02x".format(it.toInt() and 0xFF) }
        Log.d(TAG, "HLS probe: unrecognized decrypted segment payload (size=${data.size}B, head=0x$magicHex)")
        return null
    }

    private fun probeHlsFmp4Segment(
        context: Context,
        segmentData: ByteArray,
        initUrl: String?,
        initByteRangeStart: Long?,
        initByteRangeLength: Long?,
        headers: Map<String, String>,
        isCancelled: () -> Boolean
    ): FrameRateDetection? {
        val probeFile = try {
            java.io.File.createTempFile("afr_hls_fmp4_", ".mp4", context.cacheDir)
        } catch (e: Exception) {
            return null
        }
        try {
            if (!initUrl.isNullOrBlank() && !isCancelled()) {
                val initScheme = parseUriScheme(initUrl)
                if (initScheme != "http" && initScheme != "https") {
                    Log.d(TAG, "HLS probe: fMP4 init URI has unsupported scheme=$initScheme")
                    return null
                }
                val initBytes = if (initByteRangeLength != null && initByteRangeLength > 0) {
                    val start = initByteRangeStart ?: 0L
                    fetchHlsSegmentPrefix(
                        url = initUrl,
                        headers = headers,
                        rangeBase = start,
                        length = initByteRangeLength.coerceAtMost(HLS_INIT_SEGMENT_MAX_BYTES),
                        isCancelled = isCancelled
                    )
                } else {
                    fetchHttpGetBytes(
                        url = initUrl,
                        headers = headers,
                        maxBytes = HLS_INIT_SEGMENT_MAX_BYTES,
                        isCancelled = isCancelled
                    )
                }
                if (initBytes == null || initBytes.isEmpty()) {
                    // No usable init segment: the concatenated file would lack moov and the
                    // extractor cannot parse it anyway.
                    Log.d(TAG, "HLS probe: failed to fetch fMP4 init segment")
                    return null
                }
                probeFile.writeBytes(initBytes)
            }
            probeFile.appendBytes(segmentData)
            return detectFrameRateFromLocalFile(
                context = context,
                file = probeFile,
                allowTimestampSampling = true,
                isCancelled = isCancelled
            )
        } finally {
            runCatching { probeFile.delete() }
        }
    }

    /**
     * Decrypts an AES-128 (full-file) HLS segment. The IV comes from the playlist's EXT-X-KEY
     * IV attribute, or defaults to the segment's media sequence number as a 128-bit big-endian
     * value per RFC 8216.
     */
    private fun decryptHlsAes128Segment(
        data: ByteArray,
        keyUri: String?,
        keyIv: String?,
        sequenceNumber: Long,
        headers: Map<String, String>,
        isCancelled: () -> Boolean
    ): ByteArray? {
        if (keyUri.isNullOrBlank() || isCancelled()) return null
        val keyScheme = parseUriScheme(keyUri)
        if (keyScheme != "http" && keyScheme != "https") {
            Log.d(TAG, "HLS probe: AES-128 key URI has unsupported scheme=$keyScheme")
            return null
        }
        val usable = data.size - (data.size % 16)
        if (usable <= 0) return null
        val keyBytes = fetchHttpGetBytes(keyUri, headers, 64L, isCancelled)
            ?.takeIf { it.size == 16 || it.size == 24 || it.size == 32 }
            ?: return null
        val iv = hlsAes128Iv(keyIv, sequenceNumber) ?: return null
        return runCatching {
            val cipher = javax.crypto.Cipher.getInstance("AES/CBC/NoPadding")
            cipher.init(
                javax.crypto.Cipher.DECRYPT_MODE,
                javax.crypto.spec.SecretKeySpec(keyBytes, "AES"),
                javax.crypto.spec.IvParameterSpec(iv)
            )
            cipher.doFinal(data, 0, usable)
        }.getOrNull()
    }

    internal fun hlsAes128Iv(keyIv: String?, sequenceNumber: Long): ByteArray? {
        if (!keyIv.isNullOrBlank()) {
            val hex = keyIv.removePrefix("0x").removePrefix("0X")
            if (hex.length == 32) {
                return runCatching {
                    ByteArray(16) { i ->
                        hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
                    }
                }.getOrNull()
            }
            return null
        }
        val iv = ByteArray(16)
        var value = sequenceNumber
        for (i in 15 downTo 8) {
            iv[i] = (value and 0xFF).toByte()
            value = value ushr 8
        }
        return iv
    }

    /**
     * Sniffs the leading ISO-BMFF box type of an HLS fMP4 segment. CMAF segments can open with
     * any of these top-level boxes before the first moof (styp is common but not guaranteed).
     */
    internal fun looksLikeFragmentedMp4(data: ByteArray): Boolean {
        if (data.size < 8) return false
        val type = String(data, 4, 4, Charsets.US_ASCII)
        return type == "styp" || type == "ftyp" || type == "moof" || type == "free" ||
            type == "skip" || type == "sidx" || type == "prft" || type == "emsg"
    }

    private fun tsSyncOffset(data: ByteArray): Int? {
        val limit = minOf(TS_PACKET_SIZE, data.size)
        for (candidate in 0 until limit) {
            var ok = true
            for (packet in 0 until 3) {
                val index = candidate + packet * TS_PACKET_SIZE
                if (index >= data.size || (data[index].toInt() and 0xFF) != TS_SYNC_BYTE) {
                    ok = false
                    break
                }
            }
            if (ok) return candidate
        }
        return null
    }

    /**
     * Measures the frame rate of an MPEG-TS segment from video PES PTS timestamps.
     * Encoders emit one PES per frame, so PES count over the PTS span gives the frame rate.
     * PES headers stay cleartext even under SAMPLE-AES encryption.
     */
    internal fun measureFrameRateFromTransportStream(data: ByteArray): FrameRateDetection? {
        val start = tsSyncOffset(data) ?: return null
        var pmtPid = -1
        var videoPid = -1
        val ptsList = ArrayList<Long>(HLS_MAX_PES_SAMPLES)

        var offset = start
        while (offset + TS_PACKET_SIZE <= data.size && ptsList.size < HLS_MAX_PES_SAMPLES) {
            val packetStart = offset
            offset += TS_PACKET_SIZE
            if ((data[packetStart].toInt() and 0xFF) != TS_SYNC_BYTE) break
            val pusi = (data[packetStart + 1].toInt() and 0x40) != 0
            val pid = ((data[packetStart + 1].toInt() and 0x1F) shl 8) or
                (data[packetStart + 2].toInt() and 0xFF)
            val adaptation = (data[packetStart + 3].toInt() shr 4) and 0x3
            if (adaptation == 0 || adaptation == 2) continue
            var payload = packetStart + 4
            if (adaptation == 3) {
                val adaptationLength = data[payload].toInt() and 0xFF
                payload += 1 + adaptationLength
            }
            val packetEnd = packetStart + TS_PACKET_SIZE
            if (payload >= packetEnd) continue

            when {
                pid == 0 && pusi -> {
                    pmtPid = parseTsPatPmtPid(data, payload, packetEnd) ?: pmtPid
                }
                pid == pmtPid && pmtPid >= 0 && pusi -> {
                    videoPid = parseTsPmtVideoPid(data, payload, packetEnd) ?: videoPid
                }
                pid == videoPid && videoPid >= 0 && pusi -> {
                    parseTsPesPts(data, payload, packetEnd)?.let { ptsList.add(it) }
                }
            }
        }

        if (ptsList.size < HLS_MIN_PES_SAMPLES) return null
        val ptsTimestampsUs = ptsList.map { it * 1_000_000L / 90_000L }
        val averageFrameDurationUs =
            averageSampleDurationUs(ptsTimestampsUs, skipFirst = 2, skipLast = 4) ?: return null
        val measured = 1_000_000f / averageFrameDurationUs
        if (!isValidVideoFrameRate(measured)) return null
        return FrameRateDetection(
            raw = measured,
            snapped = snapProbeRateByFrameDuration(measured, averageFrameDurationUs)
        )
    }

    /**
     * Incremental MPEG-TS PES sampler for chunked HLS segment downloads. feed() accepts
     * arbitrary chunk boundaries: it buffers the trailing partial TS packet and keeps the
     * PAT/PMT/video-PID state across calls. Once [HLS_TS_PES_TARGET_SAMPLES] video PES
     * timestamps are known, [result] is populated and callers can stop downloading.
     */
    internal class HlsTsPesSampler {
        private var carry = ByteArray(0)
        private var syncStart = -1
        private var pmtPid = -1
        private var videoPid = -1
        private val ptsList = ArrayList<Long>(HLS_MAX_PES_SAMPLES)
        var result: FrameRateDetection? = null
            private set
        var failed = false
            private set
        private var completed = false

        fun feed(chunk: ByteArray) {
            if (failed || completed || chunk.isEmpty()) return
            val combined = if (carry.isEmpty()) chunk else carry + chunk
            var packetStart: Int
            if (syncStart < 0) {
                if (combined.size < TS_PACKET_SIZE * 4) {
                    carry = combined
                    return
                }
                val found = tsSyncOffset(combined)
                if (found == null || found < 0) {
                    failed = true
                    carry = ByteArray(0)
                    return
                }
                syncStart = found
                packetStart = found
            } else {
                // carry always begins on a TS packet boundary, so in the new combined
                // buffer the next packet starts at index 0 — syncStart was an offset
                // into the previous buffer and must not be reused here.
                packetStart = 0
            }
            var consumedEnd = packetStart
            while (packetStart + TS_PACKET_SIZE <= combined.size) {
                if (!parsePacket(combined, packetStart)) {
                    failed = true
                    break
                }
                packetStart += TS_PACKET_SIZE
                consumedEnd = packetStart
                if (ptsList.size >= HLS_TS_PES_TARGET_SAMPLES) break
            }
            carry = if (failed) {
                ByteArray(0)
            } else {
                combined.copyOfRange(consumedEnd, combined.size)
            }
            if (ptsList.size >= HLS_TS_PES_TARGET_SAMPLES) {
                completed = true
                result = buildDetection()
            }
        }

        fun finish(): FrameRateDetection? {
            if (result != null || failed) return result
            return buildDetection()
        }

        private fun parsePacket(data: ByteArray, packetStart: Int): Boolean {
            if ((data[packetStart].toInt() and 0xFF) != TS_SYNC_BYTE) return false
            val pusi = (data[packetStart + 1].toInt() and 0x40) != 0
            val pid = ((data[packetStart + 1].toInt() and 0x1F) shl 8) or
                (data[packetStart + 2].toInt() and 0xFF)
            val adaptation = (data[packetStart + 3].toInt() shr 4) and 0x3
            if (adaptation == 0 || adaptation == 2) return true
            var payload = packetStart + 4
            if (adaptation == 3) {
                val adaptationLength = data[payload].toInt() and 0xFF
                payload += 1 + adaptationLength
            }
            val packetEnd = packetStart + TS_PACKET_SIZE
            if (payload >= packetEnd) return true
            when {
                pid == 0 && pusi -> {
                    pmtPid = parseTsPatPmtPid(data, payload, packetEnd) ?: pmtPid
                }
                pid == pmtPid && pmtPid >= 0 && pusi -> {
                    videoPid = parseTsPmtVideoPid(data, payload, packetEnd) ?: videoPid
                }
                pid == videoPid && videoPid >= 0 && pusi &&
                    ptsList.size < HLS_MAX_PES_SAMPLES -> {
                    parseTsPesPts(data, payload, packetEnd)?.let { ptsList.add(it) }
                }
            }
            return true
        }

        private fun buildDetection(): FrameRateDetection? {
            if (ptsList.size < HLS_MIN_PES_SAMPLES) return null
            val ptsTimestampsUs = ptsList.map { it * 1_000_000L / 90_000L }
            val averageFrameDurationUs =
                averageSampleDurationUs(ptsTimestampsUs, skipFirst = 2, skipLast = 4) ?: return null
            val measured = 1_000_000f / averageFrameDurationUs
            if (!isValidVideoFrameRate(measured)) return null
            return FrameRateDetection(
                raw = measured,
                snapped = snapProbeRateByFrameDuration(measured, averageFrameDurationUs)
            )
        }
    }

    private fun tsSectionBounds(data: ByteArray, payload: Int, end: Int): Pair<Int, Int>? {
        val section = payload + 1 + (data[payload].toInt() and 0xFF)
        if (section + 3 > end) return null
        val sectionLength = ((data[section + 1].toInt() and 0x0F) shl 8) or
            (data[section + 2].toInt() and 0xFF)
        val sectionEnd = section + 3 + sectionLength - 4
        if (sectionEnd > end) return null
        return section to sectionEnd
    }

    private fun parseTsPatPmtPid(data: ByteArray, payload: Int, end: Int): Int? {
        val (section, sectionEnd) = tsSectionBounds(data, payload, end) ?: return null
        if ((data[section].toInt() and 0xFF) != 0x00) return null
        var i = section + 8
        while (i + 4 <= sectionEnd) {
            val programNumber = ((data[i].toInt() and 0xFF) shl 8) or
                (data[i + 1].toInt() and 0xFF)
            if (programNumber != 0) {
                return ((data[i + 2].toInt() and 0x1F) shl 8) or
                    (data[i + 3].toInt() and 0xFF)
            }
            i += 4
        }
        return null
    }

    private fun parseTsPmtVideoPid(data: ByteArray, payload: Int, end: Int): Int? {
        val (section, sectionEnd) = tsSectionBounds(data, payload, end) ?: return null
        if ((data[section].toInt() and 0xFF) != 0x02 || section + 12 > sectionEnd) return null
        val programInfoLength = ((data[section + 10].toInt() and 0x0F) shl 8) or
            (data[section + 11].toInt() and 0xFF)
        var i = section + 12 + programInfoLength
        while (i + 5 <= sectionEnd) {
            val streamType = data[i].toInt() and 0xFF
            val pid = ((data[i + 1].toInt() and 0x1F) shl 8) or
                (data[i + 2].toInt() and 0xFF)
            // 0xDB: H.264 under SAMPLE-AES encryption (PMT stream_type per H.222.0)
            if (streamType == 0x02 || streamType == 0x1B || streamType == 0x24 ||
                streamType == 0xEA || streamType == 0xDB
            ) {
                return pid
            }
            val esInfoLength = ((data[i + 3].toInt() and 0x0F) shl 8) or
                (data[i + 4].toInt() and 0xFF)
            i += 5 + esInfoLength
        }
        return null
    }

    private fun parseTsPesPts(data: ByteArray, payload: Int, end: Int): Long? {
        if (payload + 14 > end) return null
        if (data[payload].toInt() != 0 ||
            data[payload + 1].toInt() != 0 ||
            data[payload + 2].toInt() != 1
        ) {
            return null
        }
        val streamId = data[payload + 3].toInt() and 0xFF
        if (streamId !in 0xE0..0xEF) return null
        val ptsDtsFlags = (data[payload + 7].toInt() shr 6) and 0x3
        if (ptsDtsFlags < 2) return null
        val ptsStart = payload + 9
        if (ptsStart + 5 > end) return null
        // PTS is a 33-bit value; each term must be widened to Long before shifting or bits
        // above 31 overflow the Int sign and corrupt timestamps past 2^31.
        return (((data[ptsStart].toInt() and 0x0E).toLong()) shl 29) or
            ((data[ptsStart + 1].toInt() and 0xFF).toLong() shl 22) or
            ((data[ptsStart + 2].toInt() and 0xFE).toLong() shl 14) or
            ((data[ptsStart + 3].toInt() and 0xFF).toLong() shl 7) or
            ((data[ptsStart + 4].toInt() and 0xFE).toLong() shr 1)
    }

    /**
     * Whether NextLib MediaInfo probe should run for this source.
     * Exposed as internal for regression tests (0.7.10 parity + header bypass).
     */
    internal fun shouldUseNextLibProbe(
        sourceUrl: String,
        headers: Map<String, String>,
        mimeType: String? = null,
        filename: String? = null
    ): Boolean {
        if (sourceUrl.isBlank()) return false
        if (isLiveStreamUrl(sourceUrl)) return false

        // Bypass NextLib when auth/custom headers are present: MediaInfoBuilder cannot forward them.
        if (hasNextLibBlockingHeaders(headers)) return false

        if (isMkvSource(sourceUrl, mimeType, filename)) return true

        val scheme = parseUriScheme(sourceUrl)
        return when (scheme) {
            in NEXTLIB_HTTP_SCHEMES -> true
            "file", "content" -> true
            null -> true
            else -> false
        }
    }

    internal fun isLiveStreamUrl(sourceUrl: String): Boolean {
        val normalized = sourceUrl.substringBefore('?').lowercase(Locale.ROOT)
        return LIVE_STREAM_EXTENSIONS.any { ext -> normalized.endsWith(ext) }
    }

    internal fun isMkvSource(
        sourceUrl: String,
        mimeType: String? = null,
        filename: String? = null
    ): Boolean {
        if (mimeType?.equals(MimeTypes.VIDEO_MATROSKA, ignoreCase = true) == true ||
            mimeType?.equals("video/mkv", ignoreCase = true) == true ||
            mimeType?.equals("video/x-matroska", ignoreCase = true) == true) return true
        if (filename?.endsWith(MKV_EXTENSION, ignoreCase = true) == true) return true
        val normalized = sourceUrl.substringBefore('?').lowercase(Locale.ROOT)
        return normalized.endsWith(MKV_EXTENSION)
    }

    /** Scheme extraction that tolerates missing/stub Android Uri in JVM unit tests. */
    internal fun parseUriScheme(sourceUrl: String): String? {
        val fromUri = try {
            Uri.parse(sourceUrl).scheme?.lowercase(Locale.ROOT)
        } catch (_: Throwable) {
            null
        }
        if (!fromUri.isNullOrBlank()) return fromUri
        val colon = sourceUrl.indexOf(':')
        if (colon <= 1) return null
        val candidate = sourceUrl.substring(0, colon)
        // RFC 3986 scheme = ALPHA *( ALPHA / DIGIT / "+" / "-" / "." )
        if (!candidate[0].isLetter() ||
            candidate.any { !it.isLetterOrDigit() && it != '+' && it != '-' && it != '.' }
        ) {
            return null
        }
        return candidate.lowercase(Locale.ROOT)
    }

    /** Host extraction that tolerates missing/stub Android Uri in JVM unit tests. */
    private fun parseUriHost(url: String): String {
        val fromUri = try {
            Uri.parse(url).host
        } catch (_: Throwable) {
            null
        }
        if (!fromUri.isNullOrBlank()) return fromUri
        // https://host/path or https://user@host/path
        val afterScheme = url.substringAfter("://", missingDelimiterValue = "")
        if (afterScheme.isEmpty()) return ""
        val authority = afterScheme.substringBefore('/').substringBefore('?')
        return authority.substringAfter('@')
    }

    private fun isResolveProxyUrl(sourceUrl: String): Boolean {
        val normalized = sourceUrl.substringBefore('?').lowercase(Locale.ROOT)
        return "/resolve/" in normalized
    }

    private fun extractEmbeddedResolveUrl(sourceUrl: String): String? {
        val marker = "/resolve/"
        val markerIndex = sourceUrl.indexOf(marker, ignoreCase = true)
        if (markerIndex < 0) return null

        val afterResolve = sourceUrl.substring(markerIndex + marker.length)
        val nestedEncoded = afterResolve.substringAfter('/', missingDelimiterValue = "")
            .substringAfter('/', missingDelimiterValue = "")
        if (nestedEncoded.isBlank()) return null

        val decoded = runCatching {
            URLDecoder.decode(nestedEncoded, StandardCharsets.UTF_8.name())
        }.getOrNull() ?: return null

        if (decoded.startsWith("http://", ignoreCase = true) ||
            decoded.startsWith("https://", ignoreCase = true)
        ) {
            return decoded
        }
        return null
    }
}
