package com.nuvio.tv.ui.screens.player

import android.content.Context
import android.media.MediaCodec
import android.media.MediaFormat
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.decoder.ffmpeg.FfmpegLibrary
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nuvio.tv.core.player.DolbyVisionConversionConfig
import com.nuvio.tv.core.player.DolbyVisionExtractorsFactory
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@UnstableApi
@RunWith(AndroidJUnit4::class)
class FlacLargeFramePlaybackInstrumentedTest {

    companion object {
        private const val TAG = "FlacIssue5151Test"
        private const val SAMPLE_RATE = 48_000
        private const val CHANNELS = 2
        private const val BITS_PER_SAMPLE = 16
        private const val LARGE_BLOCK_SIZE = 8_222
    }

    @Test
    fun platformFlacDecoder_defaultsTo32KiBWithoutMaxInputSize_andHonorsKeyMaxInputSize() {
        val decoders = MediaCodecSelector.DEFAULT.getDecoderInfos(
            MimeTypes.AUDIO_FLAC,
            false,
            false
        )
        assertTrue("Expected at least one platform audio/flac decoder", decoders.isNotEmpty())
        val decoderName = decoders.first().name
        Log.i(TAG, "Platform FLAC decoders: ${decoders.map { it.name }} (primary=$decoderName)")

        val streamInfoCsd = buildFlacCodecPrivate(
            sampleRate = SAMPLE_RATE,
            channels = CHANNELS,
            bitsPerSample = BITS_PER_SAMPLE,
            blockSize = LARGE_BLOCK_SIZE,
            minFrameSize = 16,
            maxFrameSize = 32_900,
            totalSamples = LARGE_BLOCK_SIZE.toLong() * 30L
        )

        val defaultCapacity = probeInputBufferCapacity(
            decoderName = decoderName,
            streamInfoCsd = streamInfoCsd,
            maxInputSize = null
        )
        val requestedMaxInputSize = 65_536
        val configuredCapacity = probeInputBufferCapacity(
            decoderName = decoderName,
            streamInfoCsd = streamInfoCsd,
            maxInputSize = requestedMaxInputSize
        )
        Log.i(
            TAG,
            "Platform decoder=$decoderName defaultCapacity=$defaultCapacity " +
                "requestedMaxInputSize=$requestedMaxInputSize configuredCapacity=$configuredCapacity"
        )

        assertEquals(
            "Expected $decoderName to default to 32768 without KEY_MAX_INPUT_SIZE",
            32_768,
            defaultCapacity
        )
        assertTrue(
            "Expected $decoderName to allocate >= $requestedMaxInputSize with KEY_MAX_INPUT_SIZE, got $configuredCapacity",
            configuredCapacity >= requestedMaxInputSize
        )
    }

    private fun probeInputBufferCapacity(
        decoderName: String,
        streamInfoCsd: ByteArray,
        maxInputSize: Int?
    ): Int {
        val format = MediaFormat.createAudioFormat(MimeTypes.AUDIO_FLAC, SAMPLE_RATE, CHANNELS).apply {
            setByteBuffer("csd-0", ByteBuffer.wrap(streamInfoCsd))
            if (maxInputSize != null) {
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, maxInputSize)
            }
        }
        val codec = MediaCodec.createByCodecName(decoderName)
        try {
            codec.configure(format, null, null, 0)
            codec.start()
            var inputIndex = -1
            for (attempt in 0 until 20) {
                inputIndex = codec.dequeueInputBuffer(50_000L)
                if (inputIndex >= 0) break
            }
            assertTrue("Failed to dequeue input buffer from $decoderName", inputIndex >= 0)
            val inputBuffer = codec.getInputBuffer(inputIndex)
            assertNotNull("Expected non-null input ByteBuffer from $decoderName", inputBuffer)
            return inputBuffer!!.capacity()
        } finally {
            runCatching { codec.stop() }
            runCatching { codec.release() }
        }
    }

    @Test
    fun exoPlayerDefaultMode_withMkvFlacFrameOver32KiB_playsCleanlyWithPlatformDecoder() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val mkvFile = writeTestFlacMkv(context, "issue5151_platform.mkv", zeroMaxFrameSizeInHeader = false)
        try {
            val result = playMkvWithMode(
                context = context,
                mkvFile = mkvFile,
                extensionRendererMode = DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON
            )
            Log.i(
                TAG,
                "MODE_ON result: decoder=${result.decoderName} ended=${result.ended} " +
                    "codecErrors=${result.codecErrors.map { "${it.javaClass.simpleName}: ${it.message}" }} " +
                    "playerError=${result.playerError?.let { "${it.errorCodeName}: ${it.message} / cause=${it.cause}" }}"
            )

            assertNotNull("Expected an audio decoder to be initialized", result.decoderName)
            assertTrue(
                "Expected platform FLAC decoder in MODE_ON, got ${result.decoderName}",
                result.decoderName!!.contains("flac", ignoreCase = true) &&
                    !result.decoderName.startsWith("ffmpeg", ignoreCase = true)
            )
            assertTrue(
                "Expected zero audio codec errors (no InsufficientCapacityException), got ${result.codecErrors}",
                result.codecErrors.isEmpty()
            )
            assertNull(
                "Expected no playback error in MODE_ON, got ${result.playerError}",
                result.playerError
            )
            assertTrue("Expected platform FLAC playback to reach STATE_ENDED cleanly", result.ended)
        } finally {
            mkvFile.delete()
        }
    }

    @Test
    fun exoPlayerDefaultMode_withMkvFlacMaxFrameSizeZero_playsCleanlyWithPlatformDecoder() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val mkvFile = writeTestFlacMkv(context, "issue5151_platform_zero_max.mkv", zeroMaxFrameSizeInHeader = true)
        try {
            val result = playMkvWithMode(
                context = context,
                mkvFile = mkvFile,
                extensionRendererMode = DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON
            )
            Log.i(
                TAG,
                "MODE_ON (maxFrameSize=0) result: decoder=${result.decoderName} ended=${result.ended} " +
                    "codecErrors=${result.codecErrors} playerError=${result.playerError}"
            )

            assertNotNull("Expected an audio decoder to be initialized", result.decoderName)
            assertTrue(
                "Expected platform FLAC decoder in MODE_ON, got ${result.decoderName}",
                result.decoderName!!.contains("flac", ignoreCase = true) &&
                    !result.decoderName.startsWith("ffmpeg", ignoreCase = true)
            )
            assertTrue(
                "Expected zero audio codec errors when maxFrameSize=0, got ${result.codecErrors}",
                result.codecErrors.isEmpty()
            )
            assertNull(
                "Expected no playback error when maxFrameSize=0, got ${result.playerError}",
                result.playerError
            )
            assertTrue("Expected playback to reach STATE_ENDED cleanly when maxFrameSize=0", result.ended)
        } finally {
            mkvFile.delete()
        }
    }

    @Test
    fun exoPlayerPreferFfmpegMode_withMkvFlacFrameOver32KiB_playsCleanlyToEnd() {
        assertTrue("Expected bundled FFmpeg library to be available", FfmpegLibrary.isAvailable())
        assertTrue(
            "Expected bundled FFmpeg library to support audio/flac",
            FfmpegLibrary.supportsFormat(MimeTypes.AUDIO_FLAC)
        )

        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val mkvFile = writeTestFlacMkv(context, "issue5151_ffmpeg.mkv")
        try {
            val result = playMkvWithMode(
                context = context,
                mkvFile = mkvFile,
                extensionRendererMode = DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER
            )
            Log.i(
                TAG,
                "MODE_PREFER result: decoder=${result.decoderName} ended=${result.ended} " +
                    "codecErrors=${result.codecErrors} playerError=${result.playerError}"
            )

            assertNotNull("Expected FFmpeg audio decoder to be initialized", result.decoderName)
            assertTrue(
                "Expected ffmpeg flac decoder, got ${result.decoderName}",
                result.decoderName!!.contains("ffmpeg", ignoreCase = true) &&
                    result.decoderName.contains("flac", ignoreCase = true)
            )
            assertTrue(
                "Expected zero audio codec errors with FFmpeg, got ${result.codecErrors}",
                result.codecErrors.isEmpty()
            )
            assertNull(
                "Expected no playback error with FFmpeg, got ${result.playerError}",
                result.playerError
            )
            assertTrue("Expected FFmpeg playback to reach STATE_ENDED cleanly", result.ended)
        } finally {
            mkvFile.delete()
        }
    }

    private data class PlaybackRunResult(
        val decoderName: String?,
        val ended: Boolean,
        val codecErrors: List<Exception>,
        val playerError: PlaybackException?
    )

    private fun playMkvWithMode(
        context: Context,
        mkvFile: File,
        extensionRendererMode: Int
    ): PlaybackRunResult {
        val mainHandler = Handler(Looper.getMainLooper())
        val doneLatch = CountDownLatch(1)
        val decoderNameRef = AtomicReference<String?>(null)
        val playerErrorRef = AtomicReference<PlaybackException?>(null)
        val codecErrors = CopyOnWriteArrayList<Exception>()
        val endedRef = AtomicReference(false)
        val playerRef = AtomicReference<ExoPlayer?>(null)

        mainHandler.post {
            val renderersFactory = object : DefaultRenderersFactory(context) {
                override fun buildAudioSink(
                    context: Context,
                    enableFloatOutput: Boolean,
                    enableAudioTrackPlaybackParams: Boolean
                ): AudioSink {
                    val baseSink = DefaultAudioSink.Builder(context)
                        .setEnableFloatOutput(enableFloatOutput)
                        .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                        .build()
                    return PlaybackSpeedAwareAudioSink(sink = baseSink)
                }

                override fun buildAudioRenderers(
                    context: Context,
                    extensionRendererMode: Int,
                    mediaCodecSelector: MediaCodecSelector,
                    enableDecoderFallback: Boolean,
                    audioSink: AudioSink,
                    eventHandler: Handler,
                    eventListener: AudioRendererEventListener,
                    out: ArrayList<Renderer>
                ) {
                    val startIndex = out.size
                    super.buildAudioRenderers(
                        context,
                        extensionRendererMode,
                        mediaCodecSelector,
                        enableDecoderFallback,
                        audioSink,
                        eventHandler,
                        eventListener,
                        out
                    )
                    val playbackAwareSink = audioSink as? PlaybackSpeedAwareAudioSink
                    if (playbackAwareSink != null && out.size > startIndex) {
                        val idx = (startIndex until out.size)
                            .firstOrNull { out[it] is MediaCodecAudioRenderer }
                            ?: startIndex
                        out[idx] = PlaybackSpeedAwareAudioRenderer(
                            rendererContext = context,
                            codecAdapterFactory = getCodecAdapterFactory(),
                            mediaCodecSelector = mediaCodecSelector,
                            enableDecoderFallback = enableDecoderFallback,
                            eventHandler = eventHandler,
                            eventListener = eventListener,
                            playbackSpeedAwareAudioSink = playbackAwareSink
                        )
                    }
                }
            }.setExtensionRendererMode(extensionRendererMode)
                .setEnableDecoderFallback(true)

            val extractorsFactory = DolbyVisionExtractorsFactory(
                delegate = DefaultExtractorsFactory(),
                config = DolbyVisionConversionConfig(active = false)
            )
            val dataSourceFactory = DefaultDataSource.Factory(context)
            val mediaSourceFactory = DefaultMediaSourceFactory(dataSourceFactory, extractorsFactory)

            val player = ExoPlayer.Builder(context)
                .setRenderersFactory(renderersFactory)
                .setMediaSourceFactory(mediaSourceFactory)
                .build()
            playerRef.set(player)

            player.addAnalyticsListener(object : AnalyticsListener {
                override fun onAudioDecoderInitialized(
                    eventTime: AnalyticsListener.EventTime,
                    decoderName: String,
                    initializedTimestampMs: Long,
                    initializationDurationMs: Long
                ) {
                    Log.i(TAG, "onAudioDecoderInitialized: $decoderName")
                    decoderNameRef.compareAndSet(null, decoderName)
                }

                override fun onAudioCodecError(
                    eventTime: AnalyticsListener.EventTime,
                    audioCodecError: Exception
                ) {
                    Log.e(TAG, "onAudioCodecError: ${audioCodecError.javaClass.name}: ${audioCodecError.message}", audioCodecError)
                    codecErrors.add(audioCodecError)
                }
            })

            player.addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(playbackState: Int) {
                    Log.i(TAG, "onPlaybackStateChanged: state=$playbackState posMs=${player.currentPosition}")
                    if (playbackState == Player.STATE_ENDED) {
                        endedRef.set(true)
                        doneLatch.countDown()
                    }
                }

                override fun onPlayerError(error: PlaybackException) {
                    Log.e(TAG, "onPlayerError: ${error.errorCodeName}: ${error.message}", error)
                    playerErrorRef.set(error)
                    doneLatch.countDown()
                }
            })

            player.setMediaItem(MediaItem.fromUri(Uri.fromFile(mkvFile)))
            player.playWhenReady = true
            player.prepare()
        }

        val completed = doneLatch.await(20, TimeUnit.SECONDS)
        val releaseLatch = CountDownLatch(1)
        mainHandler.post {
            runCatching { playerRef.get()?.release() }
            releaseLatch.countDown()
        }
        releaseLatch.await(5, TimeUnit.SECONDS)

        assertTrue("Playback timed out waiting for STATE_ENDED or error", completed)
        return PlaybackRunResult(
            decoderName = decoderNameRef.get(),
            ended = endedRef.get(),
            codecErrors = codecErrors.toList(),
            playerError = playerErrorRef.get()
        )
    }

    private fun writeTestFlacMkv(
        context: Context,
        fileName: String,
        zeroMaxFrameSizeInHeader: Boolean = false
    ): File {
        val frames = ArrayList<ByteArray>(28)
        for (i in 0 until 18) {
            frames += buildFlacConstantFrame(frameNumber = i, blockSize = LARGE_BLOCK_SIZE, channels = CHANNELS)
        }
        for (i in 18 until 24) {
            frames += buildFlacVerbatimFrame(frameNumber = i, blockSize = LARGE_BLOCK_SIZE, channels = CHANNELS)
        }
        for (i in 24 until 28) {
            frames += buildFlacConstantFrame(frameNumber = i, blockSize = LARGE_BLOCK_SIZE, channels = CHANNELS)
        }
        val minFrameSize = frames.minOf { it.size }
        val maxFrameSize = frames.maxOf { it.size }
        Log.i(
            TAG,
            "Synthesized FLAC MKV: frames=${frames.size} blockSize=$LARGE_BLOCK_SIZE " +
                "minFrameSize=$minFrameSize maxFrameSize=$maxFrameSize zeroHeader=$zeroMaxFrameSizeInHeader"
        )
        assertTrue("Expected maxFrameSize > 32768, got $maxFrameSize", maxFrameSize > 32_768)

        val codecPrivate = buildFlacCodecPrivate(
            sampleRate = SAMPLE_RATE,
            channels = CHANNELS,
            bitsPerSample = BITS_PER_SAMPLE,
            blockSize = LARGE_BLOCK_SIZE,
            minFrameSize = if (zeroMaxFrameSizeInHeader) 0 else minFrameSize,
            maxFrameSize = if (zeroMaxFrameSizeInHeader) 0 else maxFrameSize,
            totalSamples = frames.size.toLong() * LARGE_BLOCK_SIZE.toLong()
        )
        val mkvBytes = buildMatroskaWithFlacTrack(
            codecPrivate = codecPrivate,
            sampleRate = SAMPLE_RATE,
            channels = CHANNELS,
            bitsPerSample = BITS_PER_SAMPLE,
            blockSize = LARGE_BLOCK_SIZE,
            frames = frames
        )
        val outFile = File(context.cacheDir, fileName)
        outFile.writeBytes(mkvBytes)
        return outFile
    }

    private fun buildFlacCodecPrivate(
        sampleRate: Int,
        channels: Int,
        bitsPerSample: Int,
        blockSize: Int,
        minFrameSize: Int,
        maxFrameSize: Int,
        totalSamples: Long
    ): ByteArray {
        val out = ByteArrayOutputStream(42)
        out.write(byteArrayOf('f'.code.toByte(), 'L'.code.toByte(), 'a'.code.toByte(), 'C'.code.toByte()))
        out.write(0x80)
        out.write(0x00)
        out.write(0x00)
        out.write(34)
        out.write((blockSize ushr 8) and 0xFF)
        out.write(blockSize and 0xFF)
        out.write((blockSize ushr 8) and 0xFF)
        out.write(blockSize and 0xFF)
        out.write((minFrameSize ushr 16) and 0xFF)
        out.write((minFrameSize ushr 8) and 0xFF)
        out.write(minFrameSize and 0xFF)
        out.write((maxFrameSize ushr 16) and 0xFF)
        out.write((maxFrameSize ushr 8) and 0xFF)
        out.write(maxFrameSize and 0xFF)
        val packed = ((sampleRate.toLong() and 0xFFFFFL) shl 44) or
            (((channels - 1).toLong() and 0x7L) shl 41) or
            (((bitsPerSample - 1).toLong() and 0x1FL) shl 36) or
            (totalSamples and 0xFFFFFFFFFL)
        for (shift in 56 downTo 0 step 8) {
            out.write(((packed ushr shift) and 0xFFL).toInt())
        }
        out.write(ByteArray(16))
        return out.toByteArray()
    }

    private fun buildFlacFrameHeader(frameNumber: Int, blockSize: Int, channels: Int): ByteArray {
        val header = ByteArrayOutputStream(16)
        header.write(0xFF)
        header.write(0xF8)
        header.write(0x7A)
        val chAssign = (channels - 1) and 0x0F
        header.write((chAssign shl 4) or (0x4 shl 1))
        require(frameNumber in 0..127)
        header.write(frameNumber)
        val bsMinus1 = blockSize - 1
        header.write((bsMinus1 ushr 8) and 0xFF)
        header.write(bsMinus1 and 0xFF)
        val headerBytes = header.toByteArray()
        val crc8 = flacCrc8(headerBytes)
        header.write(crc8)
        return header.toByteArray()
    }

    private fun buildFlacConstantFrame(frameNumber: Int, blockSize: Int, channels: Int): ByteArray {
        val frame = ByteArrayOutputStream(32)
        frame.write(buildFlacFrameHeader(frameNumber, blockSize, channels))
        repeat(channels) {
            frame.write(0x00)
            frame.write(0x00)
            frame.write(0x00)
        }
        val body = frame.toByteArray()
        val crc16 = flacCrc16(body)
        frame.write((crc16 ushr 8) and 0xFF)
        frame.write(crc16 and 0xFF)
        return frame.toByteArray()
    }

    private fun buildFlacVerbatimFrame(frameNumber: Int, blockSize: Int, channels: Int): ByteArray {
        val frame = ByteArrayOutputStream(16 + channels * (1 + blockSize * 2) + 2)
        frame.write(buildFlacFrameHeader(frameNumber, blockSize, channels))
        repeat(channels) { ch ->
            frame.write(0x02)
            for (s in 0 until blockSize) {
                val sample = ((s + ch * 17) and 0x1F) - 16
                frame.write((sample ushr 8) and 0xFF)
                frame.write(sample and 0xFF)
            }
        }
        val body = frame.toByteArray()
        val crc16 = flacCrc16(body)
        frame.write((crc16 ushr 8) and 0xFF)
        frame.write(crc16 and 0xFF)
        return frame.toByteArray()
    }

    private fun flacCrc8(data: ByteArray): Int {
        var crc = 0
        for (b in data) {
            crc = crc xor (b.toInt() and 0xFF)
            repeat(8) {
                crc = if ((crc and 0x80) != 0) ((crc shl 1) xor 0x07) and 0xFF else (crc shl 1) and 0xFF
            }
        }
        return crc
    }

    private fun flacCrc16(data: ByteArray): Int {
        var crc = 0
        for (b in data) {
            crc = crc xor ((b.toInt() and 0xFF) shl 8)
            repeat(8) {
                crc = if ((crc and 0x8000) != 0) ((crc shl 1) xor 0x8005) and 0xFFFF else (crc shl 1) and 0xFFFF
            }
        }
        return crc
    }

    private fun buildMatroskaWithFlacTrack(
        codecPrivate: ByteArray,
        sampleRate: Int,
        channels: Int,
        bitsPerSample: Int,
        blockSize: Int,
        frames: List<ByteArray>
    ): ByteArray {
        val ebmlBody = ByteArrayOutputStream().apply {
            write(ebmlString(0x4282, "matroska"))
            write(ebmlUint(0x4287, 2))
            write(ebmlUint(0x4285, 2))
        }.toByteArray()
        val ebmlHeader = ebmlElement(0x1A45DFA3, ebmlBody)

        val totalDurationMs = (frames.size.toDouble() * blockSize.toDouble() * 1000.0) / sampleRate.toDouble()
        val infoBody = ByteArrayOutputStream().apply {
            write(ebmlUint(0x2AD7B1, 1_000_000L))
            write(ebmlFloat64(0x4489, totalDurationMs))
        }.toByteArray()
        val infoElement = ebmlElement(0x1549A966, infoBody)

        val audioBody = ByteArrayOutputStream().apply {
            write(ebmlFloat64(0xB5, sampleRate.toDouble()))
            write(ebmlUint(0x9F, channels.toLong()))
            write(ebmlUint(0x6264, bitsPerSample.toLong()))
        }.toByteArray()

        val trackEntryBody = ByteArrayOutputStream().apply {
            write(ebmlUint(0xD7, 1))
            write(ebmlUint(0x73C5, 1))
            write(ebmlUint(0x83, 2))
            write(ebmlString(0x86, "A_FLAC"))
            write(ebmlElement(0x63A2, codecPrivate))
            write(ebmlElement(0xE1, audioBody))
        }.toByteArray()
        val tracksElement = ebmlElement(0x1654AE6B, ebmlElement(0xAE, trackEntryBody))

        val clusterBody = ByteArrayOutputStream().apply {
            write(ebmlUint(0xE7, 0L))
            frames.forEachIndexed { index, frameBytes ->
                val ptsMs = ((index.toLong() * blockSize.toLong() * 1000L) / sampleRate.toLong()).toInt()
                val simpleBlock = ByteArrayOutputStream(4 + frameBytes.size).apply {
                    write(0x81)
                    write((ptsMs ushr 8) and 0xFF)
                    write(ptsMs and 0xFF)
                    write(0x80)
                    write(frameBytes)
                }.toByteArray()
                write(ebmlElement(0xA3, simpleBlock))
            }
        }.toByteArray()
        val clusterElement = ebmlElement(0x1F43B675, clusterBody)

        val segmentBody = ByteArrayOutputStream().apply {
            write(infoElement)
            write(tracksElement)
            write(clusterElement)
        }.toByteArray()
        val segmentElement = ebmlElement(0x18538067, segmentBody)

        return ByteArrayOutputStream(ebmlHeader.size + segmentElement.size).apply {
            write(ebmlHeader)
            write(segmentElement)
        }.toByteArray()
    }

    private fun ebmlElement(id: Int, data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(8 + data.size)
        writeId(out, id)
        writeSizeVint(out, data.size.toLong())
        out.write(data)
        return out.toByteArray()
    }

    private fun ebmlUint(id: Int, value: Long): ByteArray {
        val bytes = mutableListOf<Byte>()
        var v = value
        do {
            bytes.add(0, (v and 0xFFL).toByte())
            v = v ushr 8
        } while (v != 0L)
        return ebmlElement(id, bytes.toByteArray())
    }

    private fun ebmlString(id: Int, value: String): ByteArray =
        ebmlElement(id, value.toByteArray(Charsets.US_ASCII))

    private fun ebmlFloat64(id: Int, value: Double): ByteArray {
        val bits = java.lang.Double.doubleToRawLongBits(value)
        val buf = ByteArray(8)
        for (i in 0 until 8) {
            buf[i] = ((bits ushr ((7 - i) * 8)) and 0xFFL).toByte()
        }
        return ebmlElement(id, buf)
    }

    private fun writeId(out: ByteArrayOutputStream, id: Int) {
        when {
            id <= 0xFF -> out.write(id)
            id <= 0xFFFF -> {
                out.write((id ushr 8) and 0xFF)
                out.write(id and 0xFF)
            }
            id <= 0xFFFFFF -> {
                out.write((id ushr 16) and 0xFF)
                out.write((id ushr 8) and 0xFF)
                out.write(id and 0xFF)
            }
            else -> {
                out.write((id ushr 24) and 0xFF)
                out.write((id ushr 16) and 0xFF)
                out.write((id ushr 8) and 0xFF)
                out.write(id and 0xFF)
            }
        }
    }

    private fun writeSizeVint(out: ByteArrayOutputStream, size: Long) {
        when {
            size < 0x7FL -> out.write((size or 0x80L).toInt())
            size < 0x3FFFL -> {
                out.write(((size ushr 8) or 0x40L).toInt())
                out.write((size and 0xFFL).toInt())
            }
            size < 0x1FFFFFL -> {
                out.write(((size ushr 16) or 0x20L).toInt())
                out.write(((size ushr 8) and 0xFFL).toInt())
                out.write((size and 0xFFL).toInt())
            }
            else -> {
                out.write(((size ushr 24) or 0x10L).toInt())
                out.write(((size ushr 16) and 0xFFL).toInt())
                out.write(((size ushr 8) and 0xFFL).toInt())
                out.write((size and 0xFFL).toInt())
            }
        }
    }
}
