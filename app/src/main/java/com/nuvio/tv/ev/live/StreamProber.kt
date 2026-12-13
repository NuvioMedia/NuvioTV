package com.nuvio.tv.ev.live

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.os.Build
import android.media.MediaExtractor
import android.media.MediaFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/** What we really measured for one stream URL (not what its name claims). */
data class ProbeResult(
    val ok: Boolean,
    val width: Int = 0,
    val height: Int = 0,
    val fps: Double = 0.0,
    val codec: String = "",
    /** Bits per second we could download at. */
    val throughputBps: Long = 0,
    /** Bits per second of the stream itself, estimated from the sample timeline. */
    val streamBitrateBps: Long = 0,
    val firstByteMs: Long = 0,
    val measuredAt: Long = System.currentTimeMillis(),
    val error: String? = null
) {
    val label: String
        get() = if (!ok) "Çalışmıyor" else buildString {
            append(resolutionLabel(height))
            if (fps > 0) append(" · ").append(fps.roundToInt()).append(" fps")
            if (codec.isNotBlank()) append(" · ").append(codec)
            if (streamBitrateBps > 0) append(" · ").append(String.format("%.1f", streamBitrateBps / 1_000_000.0)).append(" Mbps")
        }

    /** Higher is better. Resolution first, then frame rate, then "can we keep up". */
    val score: Long
        get() {
            if (!ok || height <= 0) return Long.MIN_VALUE
            val res = minOf(height, 2160).toLong()
            val fpsBucket = when {
                fps >= 47 -> 2L   // 50/60p
                fps >= 23 -> 1L   // 24/25/30
                else -> 0L
            }
            val keepsUp = if (streamBitrateBps <= 0 || throughputBps >= streamBitrateBps * 1.3) 1L else 0L
            val mbps = (streamBitrateBps / 1_000_000).coerceIn(0, 60)
            val latency = (5000 - firstByteMs.coerceIn(0, 5000)) / 1000 // 0..5
            return res * 1_000_000 + fpsBucket * 100_000 + keepsUp * 10_000 + mbps * 100 + latency
        }

    fun toJson(): JSONObject = JSONObject()
        .put("ok", ok).put("w", width).put("h", height).put("fps", fps).put("codec", codec)
        .put("tp", throughputBps).put("br", streamBitrateBps).put("fb", firstByteMs)
        .put("at", measuredAt).put("err", error ?: "")

    companion object {
        fun fromJson(o: JSONObject) = ProbeResult(
            ok = o.optBoolean("ok"), width = o.optInt("w"), height = o.optInt("h"),
            fps = o.optDouble("fps", 0.0), codec = o.optString("codec"),
            throughputBps = o.optLong("tp"), streamBitrateBps = o.optLong("br"),
            firstByteMs = o.optLong("fb"), measuredAt = o.optLong("at"),
            error = o.optString("err").takeIf { it.isNotBlank() }
        )

        fun resolutionLabel(h: Int) = when {
            h >= 2000 -> "4K"
            h >= 1400 -> "1440p"
            h >= 1000 -> "1080p"
            h >= 700 -> "720p"
            h > 0 -> "${h}p"
            else -> "?"
        }
    }
}

/** Keeps measurements for a while so choosing a channel is instant after the first time. */
class ProbeCache(context: Context) {
    private val prefs = context.getSharedPreferences("ev_probe_cache", Context.MODE_PRIVATE)

    fun get(streamId: Long, maxAgeMs: Long = 12 * 3600_000L): ProbeResult? {
        val raw = prefs.getString(streamId.toString(), null) ?: return null
        val r = runCatching { ProbeResult.fromJson(JSONObject(raw)) }.getOrNull() ?: return null
        // Failures are retried sooner than successes.
        val limit = if (r.ok) maxAgeMs else 30 * 60_000L
        return r.takeIf { System.currentTimeMillis() - it.measuredAt < limit }
    }

    fun put(streamId: Long, r: ProbeResult) {
        prefs.edit().putString(streamId.toString(), r.toJson().toString()).apply()
    }
}

object StreamProber {
    private const val MAX_BYTES = 8L * 1024 * 1024
    private const val MAX_MS = 3_000L
    private const val THUMB_W = 384
    private const val THUMB_H = 216

    private val http = OkHttpClient.Builder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(4, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    /**
     * Downloads a few seconds of the live MPEG-TS stream into a temp file, then lets the platform
     * extractor read the real video format and sample timeline from it.
     */
    /**
     * Downloads a few seconds of the feed and measures it. With [thumb] set, also saves one decoded
     * frame there as a small JPEG, which the channel grid shows as a live-ish preview.
     */
    fun probe(url: String, tmpDir: File, thumb: File? = null, maxMs: Long = MAX_MS): ProbeResult {
        val tmp = File.createTempFile("probe", ".ts", tmpDir)
        try {
            val start = System.nanoTime()
            var firstByteMs = 0L
            var total = 0L
            val call = http.newCall(Request.Builder().url(url).header("User-Agent", XtreamClient.USER_AGENT).build())
            call.timeout().timeout(maxMs + 3_000, TimeUnit.MILLISECONDS)
            call.execute().use { resp ->
                if (!resp.isSuccessful) return ProbeResult(ok = false, error = "HTTP ${resp.code}")
                val body = resp.body ?: return ProbeResult(ok = false, error = "Boş cevap")
                tmp.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    val src = body.byteStream()
                    while (true) {
                        val n = src.read(buf)
                        if (n < 0) break
                        if (total == 0L) firstByteMs = (System.nanoTime() - start) / 1_000_000
                        out.write(buf, 0, n)
                        total += n
                        val elapsed = (System.nanoTime() - start) / 1_000_000
                        if (total >= MAX_BYTES || elapsed >= maxMs) break
                    }
                }
            }
            val elapsedMs = ((System.nanoTime() - start) / 1_000_000 - firstByteMs).coerceAtLeast(1)
            if (total < 64 * 1024) return ProbeResult(ok = false, error = "Yayın akmıyor", firstByteMs = firstByteMs)
            val throughput = total * 8 * 1000 / elapsedMs
            val result = analyze(tmp, total, throughput, firstByteMs)
            if (result.ok && thumb != null) saveThumb(tmp, thumb)
            return result
        } catch (e: Exception) {
            return ProbeResult(ok = false, error = e.javaClass.simpleName + ": " + (e.message ?: ""))
        } finally {
            tmp.delete()
        }
    }

    private fun analyze(file: File, bytes: Long, throughput: Long, firstByteMs: Long): ProbeResult {
        val ex = MediaExtractor()
        try {
            ex.setDataSource(file.absolutePath)
            var videoTrack = -1
            var format: MediaFormat? = null
            for (i in 0 until ex.trackCount) {
                val f = ex.getTrackFormat(i)
                if (f.getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true) {
                    videoTrack = i; format = f; break
                }
            }
            if (videoTrack < 0 || format == null) return ProbeResult(ok = false, error = "Görüntü yok", firstByteMs = firstByteMs)
            val w = format.optInt(MediaFormat.KEY_WIDTH)
            val h = format.optInt(MediaFormat.KEY_HEIGHT)
            val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
            ex.selectTrack(videoTrack)

            // Frame rate from the sample timeline; the declared KEY_FRAME_RATE is often missing in TS.
            val times = ArrayList<Long>(400)
            var count = 0
            while (count < 400) {
                val t = ex.sampleTime
                if (t < 0) break
                times += t
                count++
                if (!ex.advance()) break
            }
            var fps = format.optInt(MediaFormat.KEY_FRAME_RATE).toDouble()
            var durationUs = 0L
            if (times.size >= 10) {
                times.sort()
                durationUs = times.last() - times.first()
                // Median frame interval: robust against gaps from dropped packets or a cut-off download,
                // which made a plain count/duration read e.g. 38 fps for a 50 fps feed.
                val deltas = times.zipWithNext { x, y -> y - x }.filter { it > 0 }.sorted()
                if (deltas.isNotEmpty()) {
                    val measured = 1_000_000.0 / deltas[deltas.size / 2]
                    if (fps <= 0 || kotlin.math.abs(measured - fps) > 3) fps = measured
                }
            }
            fps = snapFps(fps)
            val streamBitrate = if (durationUs > 500_000) bytes * 8 * 1_000_000 / durationUs else 0L
            return ProbeResult(
                ok = h > 0,
                width = w, height = h, fps = fps,
                codec = codecName(mime),
                throughputBps = throughput,
                streamBitrateBps = streamBitrate,
                firstByteMs = firstByteMs,
                error = if (h > 0) null else "Çözünürlük okunamadı"
            )
        } catch (e: Exception) {
            return ProbeResult(ok = false, error = "Okunamadı: ${e.message}", firstByteMs = firstByteMs)
        } finally {
            ex.release()
        }
    }

    private fun saveThumb(src: File, dst: File) {
        val mmr = MediaMetadataRetriever()
        try {
            mmr.setDataSource(src.absolutePath)
            val frame = if (Build.VERSION.SDK_INT >= 27) {
                mmr.getScaledFrameAtTime(-1, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, THUMB_W, THUMB_H)
            } else {
                mmr.getFrameAtTime(-1)?.let { full ->
                    Bitmap.createScaledBitmap(full, THUMB_W, THUMB_H, true).also { if (it !== full) full.recycle() }
                }
            } ?: return
            dst.parentFile?.mkdirs()
            val tmp = File(dst.parentFile, dst.name + ".tmp")
            tmp.outputStream().use { frame.compress(Bitmap.CompressFormat.JPEG, 72, it) }
            frame.recycle()
            if (!tmp.renameTo(dst)) tmp.delete()
        } catch (_: Throwable) {
            // Some feeds (or low memory) cannot be decoded; the card just keeps its previous picture.
        } finally {
            runCatching { mmr.release() }
        }
    }

    private fun MediaFormat.optInt(key: String): Int =
        if (containsKey(key)) runCatching { getInteger(key) }.getOrElse { runCatching { getFloat(key).toInt() }.getOrDefault(0) } else 0

    private fun snapFps(f: Double): Double {
        val common = doubleArrayOf(23.976, 24.0, 25.0, 29.97, 30.0, 50.0, 59.94, 60.0)
        val near = common.minByOrNull { kotlin.math.abs(it - f) } ?: return f
        return if (kotlin.math.abs(near - f) < 1.5) near else f
    }

    private fun codecName(mime: String) = when (mime) {
        MediaFormat.MIMETYPE_VIDEO_HEVC -> "HEVC"
        MediaFormat.MIMETYPE_VIDEO_AVC -> "H.264"
        MediaFormat.MIMETYPE_VIDEO_MPEG2 -> "MPEG-2"
        "video/av01" -> "AV1"
        else -> mime.removePrefix("video/").uppercase()
    }

    /**
     * Measures every variant of a channel (a few at a time, so the weak TV and the provider's
     * connection limit are not overwhelmed) and returns them best first.
     */
    suspend fun rank(
        context: Context,
        account: XtreamAccount,
        group: ChannelGroup,
        forceRefresh: Boolean = false,
        parallel: Int = 1,
        onEach: (LiveStream, ProbeResult) -> Unit = { _, _ -> }
    ): List<Pair<LiveStream, ProbeResult>> = withContext(Dispatchers.IO) {
        val cache = ProbeCache(context)
        val gate = Semaphore(parallel)
        coroutineScope {
            group.variants.map { v ->
                async {
                    val cached = if (forceRefresh) null else cache.get(v.streamId)
                    val r = cached ?: gate.withPermit {
                        probe(account.liveUrl(v.streamId), context.cacheDir).also { cache.put(v.streamId, it) }
                    }
                    onEach(v, r)
                    v to r
                }
            }.awaitAll()
        }.sortedByDescending { it.second.score }
    }
}


/** Where the preview frames live: one small JPEG per measured link. */
object Thumbs {
    fun file(context: Context, streamId: Long): File = File(File(context.cacheDir, "ev_thumbs"), "$streamId.jpg")

    /** Preview for a channel: the preferred link's frame if it has one, otherwise the newest of any link. */
    fun forGroup(context: Context, group: ChannelGroup, preferredStreamId: Long?): File? {
        preferredStreamId?.let { id -> file(context, id).takeIf { it.exists() }?.let { return it } }
        return group.variants.asSequence().map { file(context, it.streamId) }.filter { it.exists() }.maxByOrNull { it.lastModified() }
    }
}
