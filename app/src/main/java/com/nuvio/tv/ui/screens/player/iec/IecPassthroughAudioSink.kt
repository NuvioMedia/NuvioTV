package com.nuvio.tv.ui.screens.player.iec

import android.media.AudioDeviceInfo
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import androidx.media3.extractor.DtsUtil
import com.nuvio.tv.ui.screens.player.PassthroughWaterLevelPacer
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

internal class IecPassthroughAudioSink(
    sink: AudioSink,
    private val trackFactory: IecAudioTrackFactory = PlatformIecAudioTrackFactory(),
    private val hbrIecEnabled: Boolean = true,
    private val nanoTime: () -> Long = System::nanoTime,
    private val onDiagnosticEvent: ((String) -> Unit)? = null,
    private val keepAliveEnabled: Boolean = true,
    private val keepAliveThreadEnabled: Boolean = true,
    private val dtsKeepAliveEnabled: Boolean = true,
    private val trueHdSilenceEnabled: Boolean = true,
    private val audioOutputReady: () -> Boolean = { true },
    private val onIecBecameReady: (() -> Unit)? = null
) : ForwardingAudioSink(sink) {

    private val matPacker = TrueHdMatPacker()
    @Volatile
    private var iecTrack: IecAudioTrack? = null
    private var iecBufferSizeBytes: Int = 0
    private var iecOutputSampleRate: Int = IEC_SAMPLE_RATE
    private var mode: Mode = Mode.FORWARD
    private val pendingFrames = ArrayDeque<ContentFrame>()
    private val writtenHistory = ArrayDeque<WrittenFrame>()
    private var replayFramesPending = 0
    private var reportedHeadFrames = NO_REPORTED_HEAD
    private val uncommitted = ArrayDeque<UncommittedAu>()
    private val forwardReplay = ArrayDeque<UncommittedAu>()
    private var forwardEndOfStreamPending: Boolean = false
    private val sourcesOnFrame = ArrayDeque<Int>()
    private var sourcesSinceFrame: Int = 0
    private val dtsBurstPool = ArrayDeque<ByteArray>()
    private var pendingOffset: Int = 0
    private var leftover: ByteArray = ByteArray(0)
    private var trueHdScratch: ByteArray = ByteArray(0)
    private var startPtsUs: Long = C.TIME_UNSET
    private var firstBufferPtsUs: Long = C.TIME_UNSET
    private var discardedAuSinceReset: Int = 0
    private var writtenBytes: Long = 0L
    // Absolute track frame of the current timeline, including previous keep-alive gaps.
    private var headAnchorFrames: Long = 0L
    private var resetPositionUs: Long = C.TIME_UNSET
    @Volatile
    private var playing: Boolean = false
    private var handledEndOfStream: Boolean = false
    private var audioSessionId: Int = 0
    private var volume: Float = 1f
    private var preferredDevice: AudioDeviceInfo? = null
    private var dtsChannelCount: Int = 8
    // Plain DTS on the own track: IEC 61937 bursts at the stream's own rate, stereo, as Kodi and VLC send it.
    private var dtsCore = false
    private var coreIecFailed = false
    private var dtsCarrierOverride: Int? = null
    private var dtsCarrierKnown = false
    private var dtsCarrierLossless = false
    private var dtsFillerCore: DtsSilence.CoreHeader? = null
    private val dtsDuration = DtsHdFrameDurationEstimator()
    private val uhdAudioChunkId = AtomicInteger()
    private var configuredFormat: Format? = null
    private var configuredBufferSize: Int = 0
    private var configuredOutputChannels: IntArray? = null
    private var iecFailedThisSession: Boolean = false
    private var writeStallStartedNanos: Long = WRITE_STALL_NOT_STARTED
    private var totalWriteStalls: Long = 0L
    private var reopenedAtNanos: Long = NEVER
    private var reopensForFormat: Int = 0
    private var deadOutputSinceNanos: Long = NEVER
    private var outputCheckedAtNanos: Long = NEVER
    private var fillerWriteCode: Int = 0

    // TrueHD keep-alive: the track is never paused or flushed once it plays. Content is held back
    // while paused, and padding-only MAT frames keep the HDMI bitstream going, so the receiver and
    // the TV never lose the format. The ledger keeps those frames out of the media clock.
    private val writeLock = Any()
    private val fillerLedger = IecKeepAliveLedger()
    private var fillerFrame: ByteArray = ByteArray(0)
    private var trueHdFeeder: TrueHdSilenceFeeder? = null
    private var trueHdPauseBurstActive: Boolean = false
    private var trueHdPauseBurstRate: Int = 0
    private var fillerFramePending: Boolean = false
    private var silenceRunActive: Boolean = false
    private var resumeSanitizeRemaining: Int = 0
    private var resumeSanitizeScratch: ByteArray? = null
    private var activeResumedFrame: ByteArray? = null
    private var activeResumedFoundMajor: Boolean = false
    private var keepAliveWindow: IecKeepAliveWindow? = null
    private var fillerOffset: Int = 0
    private var splitSuffix: ByteArray? = null
    private var closingMat: ByteArray? = null
    private var closeBeforeContent = false
    private var fillerFramesWritten: Long = 0L
    private var realEndBytes: Long = 0L
    @Volatile
    private var trackStarted: Boolean = false
    private var stallHeadFrames: Long = -1L
    private var heldSinceNanos: Long = NOT_HELD
    private var heldTooLong: Boolean = false
    private var capHeadFrames: Long = -1L
    private var capHeadMovedNanos: Long = HEAD_NOT_MOVED
    private var adaptiveCapFrames: Long = 0L
    @Volatile
    private var keepAliveThread: Thread? = null
    private var lastHealthNanos: Long = 0L
    private var lastHealthUnderruns: Int = -1
    private var tunnelingRequested: Boolean = false
    private val iecReadyDelivered = AtomicBoolean(false)

    @Volatile
    private var hbrAnsweredBeforeProbe: Boolean = false
    private val timestampClock = IecAudioTimestampClock(nanoTime)

    init {
        attachReadyListener()
        if (hbrIecEnabled) trackFactory.startProbe()
    }

    val isIecActive: Boolean
        get() = mode != Mode.FORWARD && iecTrack != null

    private val writtenFrames: Long
        get() = iecTrack?.let { writtenBytes / it.frameSizeBytes } ?: 0L

    private val realEndFrames: Long
        get() = iecTrack?.let { realEndBytes / it.frameSizeBytes } ?: 0L

    /** The track plays on through pauses and seeks; see [keepAliveTick]. */
    val isKeepAliveActive: Boolean
        get() = keepAliveEnabled && iecTrack != null && trackStarted &&
            fillerFrame.isNotEmpty() && keepAliveWindow != null &&
            (mode == Mode.TRUEHD || mode == Mode.DTS_HD)

    fun claimsHbr(format: Format): Boolean {
        return hbrIecEnabled && !iecFailedThisSession && isHbrPassthrough(format) && iecAvailable(format)
    }

    override fun getFormatSupport(format: Format): Int {
        if (hbrIecRoute(format)) return AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY
        return super.getFormatSupport(format)
    }

    override fun supportsFormat(format: Format): Boolean {
        if (hbrIecRoute(format)) return true
        return super.supportsFormat(format)
    }

    private fun hbrIecRoute(format: Format): Boolean {
        if (iecFailedThisSession || !isHbrPassthrough(format)) return false
        if (iecAvailable(format)) return true
        if (hbrIecEnabled && !trackFactory.iec61937Ready()) hbrAnsweredBeforeProbe = true
        return false
    }

    override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {
        attachReadyListener()
        deliverIecReadyIfProbeAlreadySucceeded()
        configuredFormat = inputFormat
        configuredBufferSize = specifiedBufferSize
        configuredOutputChannels = outputChannels
        releaseIec()
        forwardReplay.clear()
        forwardEndOfStreamPending = false
        dtsCarrierOverride = null
        dtsCarrierKnown = false
        dtsCarrierLossless = false
        reopenedAtNanos = NEVER
        reopensForFormat = 0
        LiveDirectAudioPlayback.setPassthroughLive(false)
        if (hbrIecEnabled) trackFactory.startProbe()
        val tunnelReady = !tunnelingRequested
        val tryCustomHbr = hbrIecEnabled && !iecFailedThisSession && tunnelReady &&
            (isTrueHd(inputFormat) || (isHbrPassthrough(inputFormat) && trackFactory.iec61937Ready()))
        if (tryCustomHbr) {
            val opened = openIec(inputFormat)
            if (opened) {
                mode = if (isTrueHd(inputFormat)) Mode.TRUEHD else Mode.DTS_HD
                dtsChannelCount = inputFormat.channelCount.takeIf { it > 0 } ?: 8
                dtsDuration.clockSampleRate = clockSampleRateFor(iecOutputSampleRate)
                android.util.Log.i(
                    "IecPassthrough",
                    "HBR active payload=${iecTrack?.payload} mime=${inputFormat.sampleMimeType}"
                )
                onDiagnosticEvent?.invoke(
                    "iec_hbr_active payload=${iecTrack?.payload} mime=${inputFormat.sampleMimeType}"
                )
                refreshPassthroughLive()
                return
            }
        }
        if (hbrIecEnabled && tunnelReady && tryDtsCoreIec(inputFormat)) {
            refreshPassthroughLive()
            return
        }
        mode = Mode.FORWARD
        if (isHbrPassthrough(inputFormat)) {
            android.util.Log.i(
                "IecPassthrough",
                "HBR RAW mime=${inputFormat.sampleMimeType} (compressed, not PCM)"
            )
            onDiagnosticEvent?.invoke(
                "iec_hbr_raw_fallback mime=${inputFormat.sampleMimeType} " +
                    "iecFailedThisSession=$iecFailedThisSession tunnelReady=$tunnelReady"
            )
        }
        super.configure(inputFormat, specifiedBufferSize, outputChannels)
        refreshPassthroughLive()
    }

    override fun handleBuffer(
        buffer: ByteBuffer,
        presentationTimeUs: Long,
        encodedAccessUnitCount: Int
    ): Boolean {
        if (mode != Mode.FORWARD) {
            maybeReportHealth()
            notePts(presentationTimeUs)
            if (!drainPending()) return false
        }
        if (mode == Mode.FORWARD) {
            // Replays belong to previously accepted buffers. A new buffer can have identical data and PTS.
            if (!drainForwardReplay()) return false
            return super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
        }
        val accepted = queueForIec(buffer, presentationTimeUs, encodedAccessUnitCount)
        drainPending()
        if (mode == Mode.FORWARD) {
            // Even a frame rejected by the packer has already been copied for RAW replay.
            buffer.position(buffer.limit())
            return true
        }
        return accepted
    }

    private fun notePts(presentationTimeUs: Long) {
        if (firstBufferPtsUs == C.TIME_UNSET && presentationTimeUs != C.TIME_UNSET) {
            firstBufferPtsUs = presentationTimeUs
        }
        if (mode == Mode.DTS_HD && startPtsUs == C.TIME_UNSET && presentationTimeUs != C.TIME_UNSET) {
            startPtsUs = presentationTimeUs
        }
    }

    private fun queueForIec(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        rememberSource(buffer, presentationTimeUs, encodedAccessUnitCount)
        return when (mode) {
            Mode.TRUEHD -> handleTrueHd(buffer, presentationTimeUs)
            Mode.DTS_HD -> handleDtsHd(buffer, presentationTimeUs)
            Mode.FORWARD -> super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
        }
    }

    override fun getCurrentPositionUs(sourceEnded: Boolean): Long {
        if (!isIecActive) return super.getCurrentPositionUs(sourceEnded)
        val track = iecTrack ?: return AudioSink.CURRENT_POSITION_NOT_SET
        val head: Long
        val headSampleNanos: Long
        val sample: IecAudioTimestampSample?
        synchronized(writeLock) {
            val rawHead = track.playbackHeadFrames()
            headSampleNanos = nanoTime()
            if (playing) reportedHeadFrames = rawHead
            head = rawHead - headAnchorFrames
            sample = track.timestamp()?.let { stamp ->
                if (stamp.framePosition < headAnchorFrames) null
                else if (headAnchorFrames == 0L) stamp
                else stamp.copy(framePosition = stamp.framePosition - headAnchorFrames)
            }
        }
        val latencyUs = track.outputLatencyUs()
        val playHeld = track.isPlayHeld()
        return synchronized(writeLock) {
            if (track !== iecTrack || realEndFrames <= headAnchorFrames) return AudioSink.CURRENT_POSITION_NOT_SET
            // Include written filler, but never present a partially written content packet.
            val completeFrames = (writtenBytes - pendingOffset) / track.frameSizeBytes
            timestampClock.positionUs(
                sampleRate = track.sampleRate,
                headFrames = head.coerceAtLeast(0L),
                writtenFrames = completeFrames - headAnchorFrames,
                startPtsUs = startPtsUs,
                latencyUs = latencyUs,
                playHeld = playHeld,
                timestamp = sample,
                headSampleNanos = headSampleNanos,
                playing = playing,
                fillerLedger = fillerLedger,
                anchorFrame = headAnchorFrames
            )
        }
    }

    override fun play() {
        playing = true
        if (isIecActive) {
            val track = iecTrack ?: return
            synchronized(writeLock) {
                heldSinceNanos = NOT_HELD
                if (heldTooLong) awaitHeadMove()
                heldTooLong = false
                startTrack(track)
            }
            if (isKeepAliveActive) {
                try {
                    drainPending()
                } catch (_: AudioSink.WriteException) {
                } catch (_: AudioSink.InitializationException) {
                }
            }
        } else {
            super.play()
        }
    }

    override fun pause() {
        playing = false
        writeStallStartedNanos = WRITE_STALL_NOT_STARTED
        deadOutputSinceNanos = NEVER
        timestampClock.reset()
        if (isIecActive) {
            if (isKeepAliveActive) {
                synchronized(writeLock) {
                    finishPartialFrame()
                    requeueUnplayedContent()
                    heldSinceNanos = nanoTime()
                }
                onDiagnosticEvent?.invoke("iec_keepalive_hold reason=pause ${keepAliveState()}")
            } else {
                iecTrack?.pause()
            }
        } else {
            super.pause()
        }
    }

    override fun flush() {
        resetPositionUs = C.TIME_UNSET
        if (isIecActive) {
            if (isKeepAliveActive) {
                synchronized(writeLock) {
                    finishPartialFrame()
                    resetIecState(keepTrack = true, keepCounters = true)
                    // Content written before the seek still plays out; the new timeline starts after it.
                    headAnchorFrames = realEndFrames
                    if (!playing) heldSinceNanos = nanoTime()
                }
                onDiagnosticEvent?.invoke("iec_keepalive_hold reason=flush ${keepAliveState()}")
            } else {
                resetIecState(keepTrack = true)
                iecTrack?.flush()
            }
        } else {
            forwardReplay.clear()
            forwardEndOfStreamPending = false
            super.flush()
        }
    }

    override fun handleDiscontinuity() {
        if (isIecActive) {
            if (isKeepAliveActive) {
                synchronized(writeLock) {
                    finishPartialFrame()
                    resetIecState(keepTrack = true, keepCounters = true)
                    headAnchorFrames = realEndFrames
                }
            } else {
                synchronized(writeLock) {
                    val played = minOf(iecTrack?.playbackHeadFrames() ?: 0L, realEndFrames)
                    headAnchorFrames = played
                }
                resetIecState(keepTrack = true, keepCounters = true)
            }
        } else {
            // A discontinuity only re-anchors the wrapped sink. It still owns any partial buffer.
            super.handleDiscontinuity()
        }
    }

    override fun reset() {
        releaseIec()
        mode = Mode.FORWARD
        tunnelingRequested = false
        trackFactory.setReadyListener(null)
        forwardReplay.clear()
        forwardEndOfStreamPending = false
        super.reset()
        LiveDirectAudioPlayback.setPassthroughLive(false)
    }

    override fun release() {
        releaseIec()
        mode = Mode.FORWARD
        trackFactory.setReadyListener(null)
        forwardReplay.clear()
        forwardEndOfStreamPending = false
        super.release()
        LiveDirectAudioPlayback.setPassthroughLive(false)
    }

    override fun playToEndOfStream() {
        if (!isIecActive) {
            if (drainForwardReplay()) {
                forwardEndOfStreamPending = false
                super.playToEndOfStream()
            } else {
                forwardEndOfStreamPending = true
            }
            return
        }
        leftover = ByteArray(0)
        if (mode == Mode.TRUEHD && !handledEndOfStream) {
            matPacker.finish()
            queueMatPackets()
        }
        drainPending()
        if (isIecActive) {
            handledEndOfStream = true
        } else if (drainForwardReplay()) {
            forwardEndOfStreamPending = false
            super.playToEndOfStream()
        } else {
            forwardEndOfStreamPending = true
        }
    }

    override fun isEnded(): Boolean {
        if (!isIecActive) {
            if (forwardEndOfStreamPending) {
                if (!drainForwardReplay()) return false
                forwardEndOfStreamPending = false
                super.playToEndOfStream()
            }
            return super.isEnded()
        }
        if (handledEndOfStream) drainPending(stallIsFatal = false)
        if (!isIecActive) {
            if (forwardEndOfStreamPending) {
                if (!drainForwardReplay()) return false
                forwardEndOfStreamPending = false
                super.playToEndOfStream()
            }
            return super.isEnded()
        }
        return handledEndOfStream && !hasPendingData()
    }

    override fun hasPendingData(): Boolean {
        if (!isIecActive) return forwardReplay.isNotEmpty() || super.hasPendingData()
        val track = iecTrack ?: return false
        return synchronized(writeLock) {
            pendingFrames.isNotEmpty() || leftover.isNotEmpty() || realEndFrames > track.playbackHeadFrames()
        }
    }

    override fun setAudioSessionId(audioSessionId: Int) {
        this.audioSessionId = audioSessionId
        if (!isIecActive) super.setAudioSessionId(audioSessionId)
    }

    override fun enableTunnelingV21() {
        tunnelingRequested = true
        super.enableTunnelingV21()
    }

    override fun disableTunneling() {
        tunnelingRequested = false
        super.disableTunneling()
    }

    override fun setVolume(volume: Float) {
        this.volume = volume
        if (isIecActive) {
            iecTrack?.setVolume(volume)
        } else {
            super.setVolume(volume)
        }
    }

    override fun setPreferredDevice(audioDeviceInfo: AudioDeviceInfo?) {
        preferredDevice = audioDeviceInfo
        iecTrack?.setPreferredDevice(audioDeviceInfo)
        super.setPreferredDevice(audioDeviceInfo)
    }

    override fun getAudioTrackBufferSizeUs(): Long {
        if (!isIecActive) return super.getAudioTrackBufferSizeUs()
        val track = iecTrack ?: return C.TIME_UNSET
        val bytes = iecBufferSizeBytes
        if (bytes <= 0 || track.frameSizeBytes <= 0) return C.TIME_UNSET
        return bytes.toLong() / track.frameSizeBytes * C.MICROS_PER_SECOND / track.sampleRate
    }

    private fun refreshPassthroughLive() {
        val format = configuredFormat
        val hbrWaitingOnIec = format != null &&
            isHbrPassthrough(format) &&
            hbrIecEnabled &&
            !isIecActive &&
            !iecFailedThisSession &&
            !trackFactory.iec61937Ready()
        val live = isIecActive || (
            mode == Mode.FORWARD &&
                format != null &&
                LiveDirectAudioPlayback.isDirectPassthroughFormat(format) &&
                !hbrWaitingOnIec
        )
        LiveDirectAudioPlayback.setPassthroughLive(live)
    }

    private fun attachReadyListener() {
        trackFactory.setReadyListener { deliverIecReady() }
    }

    private fun deliverIecReadyIfProbeAlreadySucceeded() {
        if (hbrIecEnabled && trackFactory.iec61937Ready()) deliverIecReady()
    }

    private fun deliverIecReady() {
        if (!hbrAnsweredBeforeProbe) return
        if (!iecReadyDelivered.compareAndSet(false, true)) return
        onIecBecameReady?.invoke()
    }

    private fun iecAvailable(format: Format): Boolean {
        if (!hbrIecEnabled) return false
        return if (isTrueHd(format)) {
            val channels = hbrIecChannelCount(format)
            val preferred = iecSampleRateFor(format)
            if (isFortyFourOneTrueHd(format)) {
                trackFactory.canOpen(preferred, channels)
            } else {
                trackFactory.canOpen(preferred, channels) ||
                    (preferred != IEC_SAMPLE_RATE && trackFactory.canOpen(IEC_SAMPLE_RATE, channels))
            }
        } else {
            trackFactory.iec61937Ready()
        }
    }

    private fun openIec(format: Format): Boolean {
        val preferredRate = iecSampleRateFor(format)
        if (openIecAt(format, preferredRate)) return true
        if (isFortyFourOneTrueHd(format)) return false
        return preferredRate != IEC_SAMPLE_RATE && openIecAt(format, IEC_SAMPLE_RATE)
    }

    private fun isFortyFourOneTrueHd(format: Format): Boolean {
        return isTrueHd(format) && format.sampleRate == 44_100
    }

    private fun iecSampleRateFor(format: Format): Int {
        if (format.sampleRate != 44_100) return IEC_SAMPLE_RATE
        return if (isTrueHd(format) || trackFactory.iec61937ReadyAt(IEC_SAMPLE_RATE_44K1)) {
            IEC_SAMPLE_RATE_44K1
        } else {
            IEC_SAMPLE_RATE
        }
    }

    private fun clockSampleRateFor(iecRate: Int): Int =
        if (iecRate == IEC_SAMPLE_RATE_44K1) 44_100 else 48_000

    private fun openIecAt(format: Format, sampleRate: Int): Boolean {
        val channelCount = hbrIecChannelCount(format)
        val frameBytes = if (format.sampleMimeType == MimeTypes.AUDIO_TRUEHD) {
            TrueHdMatPacker.MAT_BUFFER_SIZE
        } else {
            Iec61937Packer.dtsHdIecPeriod(channelCount, 512) shl 2
        }
        val bufferBytes = frameBytes * if (format.sampleMimeType == MimeTypes.AUDIO_TRUEHD) 2 else 4
        val targetBufferBytes = IEC_BUFFER_TARGET_MS * sampleRate / 1000 * channelCount * 2
        val requestedBytes = maxOf(bufferBytes, targetBufferBytes)
        val track = trackFactory.openHbr(
            sampleRate = sampleRate,
            channelCount = channelCount,
            bufferSizeBytes = requestedBytes,
            sessionId = audioSessionId,
            trueHd = format.sampleMimeType == MimeTypes.AUDIO_TRUEHD
        ) ?: return false
        track.setVolume(volume)
        preferredDevice?.let { track.setPreferredDevice(it) }
        iecTrack = track
        iecBufferSizeBytes = track.bufferSizeBytes
        iecOutputSampleRate = sampleRate
        return true
    }

    private fun hbrIecChannelCount(format: Format): Int {
        if (format.sampleMimeType == MimeTypes.AUDIO_TRUEHD) return 8
        dtsCarrierOverride?.let { return it }
        val count = format.channelCount
        return if (count > 0) Iec61937Packer.dtsHdChannelMask(count) else 8
    }

    private fun handleTrueHd(buffer: ByteBuffer, presentationTimeUs: Long): Boolean {
        val carried = leftover.size
        if (carried == 0 && buffer.hasArray()) {
            val array = buffer.array()
            val start = buffer.arrayOffset() + buffer.position()
            consumeTrueHd(array, start, start + buffer.remaining(), 0, presentationTimeUs)
        } else {
            val end = appendTrueHd(leftover, buffer)
            consumeTrueHd(trueHdScratch, 0, end, carried, presentationTimeUs)
        }
        buffer.position(buffer.limit())
        return true
    }

    private fun consumeTrueHd(
        data: ByteArray,
        start: Int,
        end: Int,
        carried: Int,
        presentationTimeUs: Long
    ) {
        var offset = start
        var discardedInBuffer = 0
        while (offset + 10 <= end) {
            val auSize = TrueHdMatPacker.trueHdAccessUnitSize(data, offset)
            if (auSize < 10) {
                onDiagnosticEvent?.invoke(
                    "iec_truehd_resync auSize=$auSize dropped=${end - offset}"
                )
                offset = end
                break
            }
            if (offset + auSize > end) break
            val auStart = offset - start
            val wasSynced = matPacker.isSynced
            val majorSync = TrueHdMatPacker.isMajorSync(data, offset)
            val frameReady = matPacker.packAccessUnit(data, offset, auSize)
            offset += auSize
            if (majorSync && matPacker.isSynced) syncTrueHdFillerToStream()
            if (startPtsUs == C.TIME_UNSET && presentationTimeUs != C.TIME_UNSET) {
                if (matPacker.isSynced) {
                    anchorTrueHd(presentationTimeUs, auStart >= carried, discardedInBuffer)
                } else if (!wasSynced) {
                    discardedAuSinceReset++
                    if (auStart >= carried) discardedInBuffer++
                }
            }
            if (frameReady) queueMatPackets()
        }
        val tail = end - offset
        leftover = if (tail <= 0) {
            ByteArray(0)
        } else {
            data.copyOfRange(offset, end)
        }
    }

    private fun queueMatPackets() {
        while (true) {
            val packet = matPacker.pollPacket() ?: break
            if (iecTrack?.payload != HbrPayload.MAT) Iec61937Packer.packTrueHdInPlace(packet.bytes)
            queueFrame(packet.bytes, packet)
        }
    }

    private fun appendTrueHd(prefix: ByteArray, buffer: ByteBuffer): Int {
        val need = prefix.size + buffer.remaining()
        if (trueHdScratch.size < need) trueHdScratch = ByteArray(need)
        System.arraycopy(prefix, 0, trueHdScratch, 0, prefix.size)
        val pos = buffer.position()
        buffer.get(trueHdScratch, prefix.size, buffer.remaining())
        buffer.position(pos)
        return need
    }

    /**
     * The position the player starts or restarts from. The first TrueHD unit that can start the
     * stream (a major sync) usually lies a little past it, so the clock would start ahead of the
     * picture; [anchorTrueHd] fills that gap with filler that counts as playing time instead.
     */
    fun onPositionReset(positionUs: Long) {
        resetPositionUs = positionUs
    }

    private fun anchorTrueHd(bufferPtsUs: Long, startedInBuffer: Boolean, discardedInBuffer: Int) {
        val offsetUs = if (startedInBuffer) {
            discardedInBuffer * 40L * C.MICROS_PER_SECOND / matPacker.baseSampleRate()
        } else {
            0L
        }
        val contentStartUs = bufferPtsUs + offsetUs
        val (leadInFrames, leadInUs) = queueTrueHdLeadIn(contentStartUs)
        startPtsUs = contentStartUs - leadInUs
        resetPositionUs = C.TIME_UNSET
        val deltaUs = if (firstBufferPtsUs != C.TIME_UNSET) contentStartUs - firstBufferPtsUs else 0L
        val line = "iec_anchor mode=TRUEHD bufferPts=$bufferPtsUs discardedAu=$discardedAuSinceReset " +
            "inBuffer=$discardedInBuffer anchorPts=$contentStartUs deltaUs=$deltaUs " +
            "leftoverFallback=${!startedInBuffer} leadInFrames=$leadInFrames clockStartPts=$startPtsUs"
        onDiagnosticEvent?.invoke(line)
        android.util.Log.i("IecPassthrough", line)
    }

    private fun trueHdLeadInFrameUs(frame: ByteArray): Long {
        val track = iecTrack ?: return 0L
        if (track.frameSizeBytes <= 0 || track.sampleRate <= 0 || frame.isEmpty()) return 0L
        return frame.size.toLong() / track.frameSizeBytes * C.MICROS_PER_SECOND / track.sampleRate
    }

    /** The keep-alive filler once it runs; before the first start, the padding frame it starts from. */
    private fun trueHdLeadInFrame(): ByteArray? {
        val track = iecTrack ?: return null
        if (fillerFrame.isNotEmpty()) return fillerFrame
        val frame = TrueHdMatPacker.paddingOnlyFrame()
        return if (track.payload == HbrPayload.MAT) frame else Iec61937Packer.packTrueHdInPlace(frame)
    }

    /**
     * Queues whole filler frames ahead of the first content frame so the clock starts at the reset
     * position: after a seek while keep-alive runs, and on the first start before the track plays.
     */
    private fun queueTrueHdLeadIn(contentStartUs: Long): Pair<Int, Long> {
        val none = 0 to 0L
        if (!keepAliveEnabled || resetPositionUs == C.TIME_UNSET) return none
        if (!isKeepAliveActive && trackStarted) return none
        val frame = trueHdLeadInFrame() ?: return none
        val leadUs = contentStartUs - resetPositionUs
        val frameUs = trueHdLeadInFrameUs(frame)
        if (leadUs <= 0L || leadUs > MAX_TRUEHD_LEAD_IN_US || frameUs <= 0L) return none
        val frames = ((leadUs + frameUs / 2) / frameUs).toInt()
        synchronized(writeLock) {
            repeat(frames) {
                pendingFrames.add(ContentFrame(frame.copyOf()))
                sourcesOnFrame.add(0)
            }
        }
        return frames to frames * frameUs
    }

    private fun moveDtsCarrierIfNeeded(buffer: ByteBuffer, maxTwoChannelBytes: Int): Boolean {
        val format = configuredFormat ?: return false
        if (dtsCarrierLossless || format.sampleMimeType?.startsWith("audio/vnd.dts.uhd") == true) return false
        val wanted = Iec61937Packer.dtsHdCarrierChannels(buffer, maxTwoChannelBytes) ?: return false
        if (wanted == 8) {
            dtsCarrierLossless = true
        } else if (dtsCarrierKnown) {
            return false
        }
        dtsCarrierKnown = true
        val current = Iec61937Packer.dtsHdChannelMask(dtsChannelCount)
        if (wanted == current) return false
        moveDtsCarrier(format, from = current, to = wanted)
        return true
    }

    private fun moveDtsCarrier(format: Format, from: Int, to: Int) {
        val queued = takeUncommittedAndResetIec()
        dtsCarrierOverride = to
        var opened = openIec(format)
        if (!opened) {
            dtsCarrierOverride = from
            opened = openIec(format)
        }
        if (!opened) {
            synchronized(writeLock) { uncommitted.addAll(queued) }
            fallbackToWrappedSink("carrier_move from=$from to=$to")
            return
        }
        dtsChannelCount = dtsCarrierOverride ?: to
        dtsDuration.clockSampleRate = clockSampleRateFor(iecOutputSampleRate)
        android.util.Log.i(
            "IecPassthrough",
            "DTS-HD carrier from=$from to=$to used=$dtsChannelCount rate=$iecOutputSampleRate"
        )
        onDiagnosticEvent?.invoke("iec_dts_carrier from=$from to=$to used=$dtsChannelCount")
        for (au in queued) {
            notePts(au.ptsUs)
            queueForIec(ByteBuffer.wrap(au.bytes), au.ptsUs, au.count)
        }
        refreshPassthroughLive()
    }

    private fun tryDtsCoreIec(format: Format): Boolean {
        if (coreIecFailed || iecFailedThisSession) return false
        if (!carriesDtsCoreOnIec(format.sampleMimeType) || !trackFactory.iec61937Ready()) return false
        if (format.sampleRate != 48_000 && format.sampleRate != 44_100) return false
        // Only a route change: the own track is used where Android's own DTS output would be.
        if (super.getFormatSupport(format) != AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY) return false
        if (!openDtsCoreTrack(format)) return false
        mode = Mode.DTS_HD
        dtsCore = true
        dtsChannelCount = 2
        android.util.Log.i("IecPassthrough", "DTS active payload=${iecTrack?.payload} rate=$iecOutputSampleRate")
        onDiagnosticEvent?.invoke("iec_dts_active rate=$iecOutputSampleRate")
        return true
    }

    private fun openDtsCoreTrack(format: Format): Boolean {
        val sampleRate = format.sampleRate
        val track = trackFactory.openHbr(
            sampleRate = sampleRate,
            channelCount = 2,
            bufferSizeBytes = maxOf(
                Iec61937Packer.dtsCoreBurstBytes(DTS_CORE_MAX_SAMPLES) * 4,
                IEC_BUFFER_TARGET_MS * sampleRate / 1000 * 4
            ),
            sessionId = audioSessionId,
            trueHd = false
        ) ?: return false
        track.setVolume(volume)
        preferredDevice?.let { track.setPreferredDevice(it) }
        iecTrack = track
        iecBufferSizeBytes = track.bufferSizeBytes
        iecOutputSampleRate = sampleRate
        return true
    }

    private fun handleDtsCore(buffer: ByteBuffer): Boolean {
        if (!buffer.hasRemaining()) return true
        val position = buffer.position()
        val head = ByteArray(buffer.remaining().coerceAtMost(16))
        buffer.get(head)
        buffer.position(position)
        val littleEndian = dtsCoreLittleEndian(head)
        val sampleCount = try {
            DtsUtil.parseDtsAudioSampleCount(head)
        } catch (_: Exception) {
            0
        }
        val burstBytes = Iec61937Packer.dtsCoreBurstBytes(sampleCount)
        noteDtsFillerLayout(buffer)
        if (littleEndian == null || burstBytes == 0) {
            return fallbackToWrappedSink("dts_core_unsupported samples=$sampleCount")
        }
        val burst = acquireDtsBurst(burstBytes)
        if (!Iec61937Packer.packDtsCoreInto(buffer, sampleCount, littleEndian, burst)) {
            recycleFrame(burst)
            return fallbackToWrappedSink("dts_core_too_big size=${buffer.remaining()} burst=$burstBytes")
        }
        queueFrame(burst)
        return true
    }

    private fun handleDtsHd(buffer: ByteBuffer, presentationTimeUs: Long): Boolean {
        if (dtsCore) return handleDtsCore(buffer)
        val position = buffer.position()
        val head = ByteArray(buffer.remaining().coerceAtMost(8))
        buffer.get(head)
        buffer.position(position)
        val peekedSamples = peekDtsCoreSampleCount(head)
        val maxTwoChannelBytes = Iec61937Packer.dtsHdMaxAccessUnitBytes(
            Iec61937Packer.dtsHdIecPeriod(2, peekedSamples)
        )
        if (moveDtsCarrierIfNeeded(buffer, maxTwoChannelBytes)) {
            buffer.position(buffer.limit())
            return true
        }
        val sampleCount = resolveDtsSampleCount(head, buffer, presentationTimeUs)
        noteDtsFillerLayout(buffer)
        val period = Iec61937Packer.dtsHdIecPeriod(dtsChannelCount, sampleCount)
        val auSize = buffer.remaining()
        val burst = acquireDtsBurst(period shl 2)
        when (Iec61937Packer.packDtsHdCheckedInto(buffer, period, burst)) {
            DtsHdPackResult.PACKED -> queueFrame(burst)
            DtsHdPackResult.PACKED_CORE_ONLY -> {
                onDiagnosticEvent?.invoke("iec_dts_burst_core_strip size=$auSize period=$period")
                queueFrame(burst)
            }
            DtsHdPackResult.DROPPED_OVERFLOW -> {
                recycleFrame(burst)
                discardLastUncommittedSource()
                onDiagnosticEvent?.invoke("iec_dts_burst_dropped size=$auSize period=$period")
            }
        }
        return true
    }

    private fun peekDtsCoreSampleCount(head: ByteArray): Int {
        if (!hasDtsCoreSyncWord(head)) return 512
        val parsed = try {
            DtsUtil.parseDtsAudioSampleCount(head)
        } catch (_: Exception) {
            0
        }
        return if (parsed > 0) parsed else 512
    }

    private fun discardLastUncommittedSource() {
        synchronized(writeLock) {
            if (sourcesSinceFrame > 0 && uncommitted.isNotEmpty()) {
                uncommitted.removeLast()
                sourcesSinceFrame--
            }
        }
    }

    private fun noteDtsFillerLayout(buffer: ByteBuffer) {
        if (dtsFillerCore != null) return
        val position = buffer.position()
        val head = ByteArray(buffer.remaining().coerceAtMost(16))
        buffer.get(head)
        buffer.position(position)
        dtsFillerCore = DtsSilence.parseCore(head) ?: return
        val track = iecTrack ?: return
        if (trackStarted) synchronized(writeLock) { armKeepAlive(track) }
    }

    private fun dtsSilenceBurst(): ByteArray? {
        if (!dtsKeepAliveEnabled) return null
        val frame = DtsSilence.frameFor(dtsFillerCore ?: return null) ?: return null
        if (dtsCore) {
            val burst = ByteArray(Iec61937Packer.dtsCoreBurstBytes(DtsSilence.SAMPLE_COUNT))
            val packed = Iec61937Packer.packDtsCoreInto(ByteBuffer.wrap(frame), DtsSilence.SAMPLE_COUNT, false, burst)
            return if (packed) burst else null
        }
        val period = Iec61937Packer.dtsHdIecPeriod(dtsChannelCount, DtsSilence.SAMPLE_COUNT)
        return Iec61937Packer.packDtsHd(frame, period)
    }

    private fun resolveDtsSampleCount(head: ByteArray, buffer: ByteBuffer, ptsUs: Long): Int {
        if (hasDtsCoreSyncWord(head)) {
            val parsed = try {
                DtsUtil.parseDtsAudioSampleCount(head)
            } catch (_: Exception) {
                0
            }
            if (parsed > 0) {
                dtsDuration.observeKnownCount(parsed)
                return parsed
            }
        }
        val fromUhd = sampleCountFromUhdHeader(head, buffer)
        if (fromUhd > 0) {
            dtsDuration.notePts(ptsUs)
            return fromUhd
        }
        return dtsDuration.resolveFromPts(ptsUs)
    }

    private fun sampleCountFromUhdHeader(head: ByteArray, buffer: ByteBuffer): Int {
        if (head.size < 4) return 0
        val word = (head[0].toInt() and 0xFF shl 24) or
            (head[1].toInt() and 0xFF shl 16) or
            (head[2].toInt() and 0xFF shl 8) or
            (head[3].toInt() and 0xFF)
        val frameType = DtsUtil.getFrameType(word)
        if (frameType != DtsUtil.FRAME_TYPE_UHD_SYNC &&
            frameType != DtsUtil.FRAME_TYPE_UHD_NON_SYNC
        ) {
            return 0
        }
        val position = buffer.position()
        val accessUnit = ByteArray(buffer.remaining())
        buffer.get(accessUnit)
        buffer.position(position)
        try {
            val header = DtsUtil.parseDtsUhdHeader(accessUnit, uhdAudioChunkId)
            dtsDuration.rememberUhdDurationUs(header.frameDurationUs)
        } catch (_: Exception) {
        }
        val cached = dtsDuration.sampleCountFromUhdCache()
        if (cached > 0) dtsDuration.observeKnownCount(cached)
        return cached
    }

    private fun acquireDtsBurst(size: Int): ByteArray {
        val pooled = synchronized(writeLock) { dtsBurstPool.poll() }
        return if (pooled != null && pooled.size == size) pooled else ByteArray(size)
    }

    private fun recycleFrame(frame: ByteArray) {
        if (mode == Mode.TRUEHD) {
            matPacker.recycleFrame(frame)
        } else {
            synchronized(writeLock) {
                if (dtsBurstPool.size < FRAME_POOL_LIMIT) dtsBurstPool.add(frame)
            }
        }
    }

    private fun drainPending(stallIsFatal: Boolean = true): Boolean {
        val track = iecTrack ?: return true
        if (playing) synchronized(writeLock) { startTrack(track) }
        val keepAlive = isKeepAliveActive
        // Paused: content waits here while the filler keeps the output alive, otherwise it would play.
        if (keepAlive && !playing) return false
        while (true) {
            var capHeld = false
            val written = synchronized(writeLock) {
                // keepAliveTick can also drain content. Select, write and retire the same head under one lock.
                val frame = pendingFrames.peekFirst()?.bytes ?: return true
                if (keepAlive) {
                    if (!writeFiller(track)) {
                        return@synchronized if (fillerWriteCode == WRITE_ERROR_DEAD_OBJECT) fillerWriteCode else 0
                    }
                    val head = track.playbackHeadFrames()
                    val moving = headMoving(track, head)
                    val queued = writtenFrames - head
                    if (queued >= keepAliveCapFrames(track) && moving) {
                        capHeld = true
                        return@synchronized 0
                    }
                }
                val count = writeContentChunkLocked(track, frame)
                if (count > 0 && pendingOffset == frame.size) completeContentFrame(track)
                count
            }
            if (written == WRITE_ERROR_DEAD_OBJECT) return reopenAfterDeadOutput(stallIsFatal)
            if (written < 0) {
                return fallbackToWrappedSink("write_error code=$written")
            }
            if (written == 0) {
                if (playing) {
                    val now = nanoTime()
                    val headNow = synchronized(writeLock) { track.playbackHeadFrames() }
                    if (writeStallStartedNanos == WRITE_STALL_NOT_STARTED ||
                        (keepAlive && headNow != stallHeadFrames)
                    ) {
                        writeStallStartedNanos = now
                        stallHeadFrames = headNow
                    }
                    val stalledFor = now - writeStallStartedNanos
                    if (!capHeld && stalledFor >= WRITE_STALL_COUNT_NANOS) totalWriteStalls++
                    if (stallIsFatal && stalledFor >= WRITE_STALL_BUDGET_NANOS) {
                        return fallbackToWrappedSink("write_stall_ms=${stalledFor / 1_000_000L}")
                    }
                }
                return false
            }
            writeStallStartedNanos = WRITE_STALL_NOT_STARTED
        }
    }

    private fun startTrack(track: IecAudioTrack) {
        track.play()
        if (trackStarted || track.isPlayHeld()) return
        trackStarted = true
        awaitHeadMove()
        armKeepAlive(track)
    }

    private fun armKeepAlive(track: IecAudioTrack) {
        if (!keepAliveEnabled || fillerFrame.isNotEmpty()) return
        val dtsBurst = when (mode) {
            Mode.TRUEHD -> null
            Mode.DTS_HD -> dtsSilenceBurst() ?: return
            Mode.FORWARD -> return
        }
        val fillerBytes = dtsBurst?.size ?: TrueHdMatPacker.MAT_BUFFER_SIZE
        val window = iecKeepAliveWindow(
            bufferBytes = track.bufferSizeBytes,
            frameSizeBytes = track.frameSizeBytes,
            sampleRate = track.sampleRate,
            fillerBytes = fillerBytes
        )
        if (window == null) {
            val bufferMs = if (track.frameSizeBytes > 0 && track.sampleRate > 0) {
                track.bufferSizeBytes.toLong() / track.frameSizeBytes * 1000L / track.sampleRate
            } else {
                0L
            }
            onDiagnosticEvent?.invoke("iec_keepalive_skipped reason=small_buffer bufferMs=$bufferMs")
            return
        }
        when (mode) {
            Mode.TRUEHD -> {
                if (applyTrueHdFiller(track)) {
                    silenceRunActive = false
                } else {
                    val frame = TrueHdMatPacker.paddingOnlyFrame()
                    fillerFrame = if (track.payload == HbrPayload.MAT) frame else Iec61937Packer.packTrueHdInPlace(frame)
                }
            }
            Mode.DTS_HD -> fillerFrame = dtsBurst!!
            Mode.FORWARD -> return
        }
        keepAliveWindow = window
        fillerOffset = 0
        val capMs = window.capFrames * 1000L / track.sampleRate
        val lowWaterMs = window.lowWaterFrames * 1000L / track.sampleRate
        val playingLowWaterMs = window.playingLowWaterFrames * 1000L / track.sampleRate
        onDiagnosticEvent?.invoke(
            "iec_keepalive_armed mode=$mode payload=${track.payload} capMs=$capMs lowWaterMs=$lowWaterMs playingLowWaterMs=$playingLowWaterMs"
        )
        if (keepAliveThreadEnabled) startKeepAliveThread()
    }

    private fun syncTrueHdFillerToStream() {
        if (!trueHdSilenceEnabled || mode != Mode.TRUEHD) return
        val track = iecTrack ?: return
        synchronized(writeLock) {
            if (track !== iecTrack || !isKeepAliveActive || fillerOffset != 0) return
            applyTrueHdFiller(track)
        }
    }

    private fun applyTrueHdFiller(track: IecAudioTrack): Boolean {
        if (!trueHdSilenceEnabled) return false
        if (track.sampleRate != IEC_SAMPLE_RATE && track.sampleRate != IEC_SAMPLE_RATE_44K1) return false
        val carrierBase = clockSampleRateFor(track.sampleRate)
        val is44k1Carrier = carrierBase == 44_100
        val ratebits = resolveTrueHdRatebits(is44k1Carrier)
        val encodedRate = carrierBase shl (ratebits and 7)
        val layout = TrueHdSilence.layoutForSubstreams(matPacker.numSubstreams())
            ?: TrueHdSilence.layoutForChannels(configuredFormat?.channelCount ?: -1)
        val isAtmos = matPacker.isAtmos()

        if (isAtmos && track.payload == HbrPayload.IEC_BURST) {
            if (trueHdPauseBurstActive && trueHdPauseBurstRate == encodedRate) return true
            val pause = buildTrueHdPauseBurst(track, encodedRate)
            if (pause != null) {
                trueHdFeeder = null
                trueHdPauseBurstActive = true
                trueHdPauseBurstRate = encodedRate
                fillerFrame = pause
                fillerFramePending = true
                onDiagnosticEvent?.invoke(
                    "iec_truehd_filler kind=atmos_pause_burst rate=$encodedRate"
                )
                return true
            }
        }

        if (!trueHdPauseBurstActive && trueHdFeeder?.ratebits == ratebits && trueHdFeeder?.layout == layout) {
            return true
        }
        val feeder = TrueHdSilenceFeeder(ratebits, layout)
        trueHdPauseBurstActive = false
        trueHdPauseBurstRate = 0
        trueHdFeeder = feeder
        fillerFrame = buildTrueHdSilenceFrame(feeder, track)
        fillerFramePending = true
        onDiagnosticEvent?.invoke(
            "iec_truehd_filler kind=silence_au rate=$encodedRate ch=${layout.channels} atmos=$isAtmos"
        )
        return true
    }

    private fun resolveTrueHdRatebits(is44k1Carrier: Boolean): Int {
        if (matPacker.isSynced) {
            val live = matPacker.ratebits()
            if (((live and 8) != 0) == is44k1Carrier && (live and 7) in 0..2) {
                return live
            }
        }
        val fmtRate = configuredFormat?.sampleRate ?: 0
        if (fmtRate > 0) {
            val rb = TrueHdSilence.ratebitsForSampleRate(fmtRate)
            if (((rb and 8) != 0) == is44k1Carrier) return rb
        }
        return if (is44k1Carrier) 8 else 0
    }

    private fun buildTrueHdPauseBurst(track: IecAudioTrack, encodedSampleRate: Int): ByteArray? {
        if (track.payload != HbrPayload.IEC_BURST || track.frameSizeBytes <= 0) return null
        val periodBytes = Iec61937Packer.TRUEHD_PAUSE_REP_PERIOD * track.frameSizeBytes
        if (periodBytes <= 0 || TrueHdMatPacker.MAT_BUFFER_SIZE % periodBytes != 0) return null
        val periods = TrueHdMatPacker.MAT_BUFFER_SIZE / periodBytes
        return Iec61937Packer.packTrueHdPauseBurst(
            carrierFrameBytes = track.frameSizeBytes,
            carrierSampleRate = track.sampleRate,
            encodedSampleRate = encodedSampleRate,
            periods = periods
        ).takeIf { it.isNotEmpty() }
    }

    private fun buildTrueHdSilenceFrame(feeder: TrueHdSilenceFeeder, track: IecAudioTrack): ByteArray {
        val mat = feeder.nextFrame()
        return if (track.payload == HbrPayload.MAT) mat else Iec61937Packer.packTrueHdInPlace(mat)
    }

    private fun resetTrueHdSilenceForNextHold(track: IecAudioTrack) {
        silenceRunActive = false
        val feeder = trueHdFeeder ?: return
        feeder.recycleFrame(fillerFrame)
        feeder.resetToMajorSync()
        fillerFrame = buildTrueHdSilenceFrame(feeder, track)
        fillerFramePending = true
    }

    private fun startKeepAliveThread() {
        if (keepAliveThread != null) return
        val thread = Thread({
            while (!Thread.currentThread().isInterrupted) {
                try {
                    Thread.sleep(KEEP_ALIVE_TICK_MS)
                } catch (_: InterruptedException) {
                    return@Thread
                }
                try {
                    keepAliveTick()
                } catch (_: Exception) {
                }
            }
        }, "iec-keepalive")
        thread.isDaemon = true
        thread.priority = Thread.NORM_PRIORITY + 2
        keepAliveThread = thread
        thread.start()
    }

    private fun stopKeepAliveThread() {
        keepAliveThread?.interrupt()
        keepAliveThread = null
    }

    /**
     * Tops the track up with a padding-only MAT frame whenever less than [KEEP_ALIVE_LOW_WATER_MS]
     * of audio is queued: during a pause or a seek, and when the playback thread is late. Runs on
     * the keep-alive thread, or from a test.
     */
    internal fun keepAliveTick() {
        val track = iecTrack ?: return
        synchronized(writeLock) {
            if (track !== iecTrack || !isKeepAliveActive || heldTooLong) return
            if (fillerWriteCode == WRITE_ERROR_DEAD_OBJECT) return
            if (heldSinceNanos != NOT_HELD && nanoTime() - heldSinceNanos >= KEEP_ALIVE_MAX_HOLD_NANOS) {
                // A very long pause: let the output rest as it did before. Resuming re-announces once.
                heldTooLong = true
                track.pause()
                onDiagnosticEvent?.invoke("iec_keepalive_released reason=held_too_long ${keepAliveState()}")
                return
            }
            // A content frame half written by the playback thread must not be split by filler.
            if (pendingOffset > 0) return
            var written = 0
            var liveInjected = false
            var liveQueuedMs = 0L
            do {
                if (fillerOffset == 0) {
                    val head = track.playbackHeadFrames()
                    if (playing) headMoving(track, head)
                    val queued = writtenFrames - head
                    val lowWater = if (playing) {
                        keepAlivePlayingLowWaterFrames(track)
                    } else {
                        keepAliveLowWaterFrames(track)
                    }
                    if (queued >= lowWater) break
                    // During live playback, drain ready content frames instead of injecting silence ahead of them.
                    if (playing && pendingFrames.isNotEmpty() && !closeBeforeContent) {
                        var drained = 0
                        while (pendingFrames.isNotEmpty() && drained < FILLER_FRAMES_PER_TICK) {
                            val curHead = track.playbackHeadFrames()
                            val curQueued = writtenFrames - curHead
                            if (curQueued >= lowWater) break
                            val frame = pendingFrames.first().bytes
                            val count = writeContentChunkLocked(track, frame)
                            if (count <= 0) break
                            if (pendingOffset == frame.size) {
                                completeContentFrame(track)
                                drained++
                            } else {
                                return
                            }
                        }
                        if (drained > 0 || pendingFrames.isNotEmpty()) break
                    }
                    if (playing && !liveInjected) {
                        liveInjected = true
                        liveQueuedMs = queued * 1000L / track.sampleRate
                    }
                    trueHdFeeder?.let { feeder ->
                        if (!fillerFramePending) {
                            feeder.recycleFrame(fillerFrame)
                            fillerFrame = buildTrueHdSilenceFrame(feeder, track)
                            fillerFramePending = true
                        }
                    }
                }
                if (!writeFiller(track, whole = true)) break
                written++
            } while (written < FILLER_FRAMES_PER_TICK)
            if (liveInjected && written > 0) {
                expandAdaptiveCap(
                    track = track,
                    targetFrames = keepAliveCapFrames(track) + KEEP_ALIVE_ADAPTIVE_STEP_MS * track.sampleRate / 1000L,
                    reason = "live_inject"
                )
                val capMs = keepAliveCapFrames(track) * 1000L / track.sampleRate
                onDiagnosticEvent?.invoke(
                    "iec_keepalive_live_inject queuedMs=$liveQueuedMs frames=$written capMs=$capMs"
                )
            }
        }
    }

    private fun writeContentChunkLocked(track: IecAudioTrack, frame: ByteArray): Int {
        val mat = pendingFrames.first().mat
        if (pendingOffset == 0 && activeResumedFrame == null && mat != null &&
            trueHdSilenceEnabled && (silenceRunActive || resumeSanitizeRemaining > 0)
        ) {
            val scratch = resumeSanitizeScratch
                ?: ByteArray(TrueHdMatPacker.MAT_BUFFER_SIZE).also { resumeSanitizeScratch = it }
            activeResumedFoundMajor = mat.copyFromFirstMajor(scratch)
            activeResumedFrame = scratch
        }
        val source = activeResumedFrame ?: frame
        val count = track.write(source, pendingOffset, source.size - pendingOffset)
        if (count > 0) {
            if (pendingOffset == 0) {
                if (activeResumedFrame != null) {
                    val budget = if (silenceRunActive) {
                        MAX_RESUME_SANITIZE_FRAMES
                    } else {
                        resumeSanitizeRemaining
                    }
                    resumeSanitizeRemaining = if (activeResumedFoundMajor) {
                        0
                    } else {
                        (budget - 1).coerceAtLeast(0)
                    }
                }
                if (silenceRunActive) resetTrueHdSilenceForNextHold(track)
            }
            pendingOffset += count
            writtenBytes += count
            if (pendingOffset == frame.size) realEndBytes = writtenBytes
        }
        return count
    }

    /** Completes a half-written content frame so that filler, or the next seek's content, starts on a burst boundary. */
    private fun finishPartialFrame() {
        val track = iecTrack ?: return
        if (pendingOffset == 0 || pendingFrames.isEmpty()) return
        val frame = pendingFrames.first().bytes
        val source = activeResumedFrame ?: frame
        while (pendingOffset < source.size) {
            val count = track.write(source, pendingOffset, source.size - pendingOffset)
            if (count <= 0) return
            pendingOffset += count
            writtenBytes += count
        }
        realEndBytes = writtenBytes
        completeContentFrame(track)
    }

    private fun completeContentFrame(track: IecAudioTrack) {
        val frame = pendingFrames.removeFirst()
        pendingOffset = 0
        // A packet muted up to its end never started a split AU.
        splitSuffix = if (activeResumedFrame == null || activeResumedFoundMajor) frame.mat?.continuation else null
        activeResumedFrame = null
        writtenHistory.addLast(WrittenFrame(frame, realEndBytes - frame.bytes.size, realEndBytes))
        val headBytes = replayFromFrames(track) * track.frameSizeBytes
        while (writtenHistory.isNotEmpty() &&
            (writtenHistory.first().endByte <= headBytes || writtenHistory.size > WRITTEN_HISTORY_LIMIT)
        ) {
            recycleFrame(writtenHistory.removeFirst().frame.bytes)
        }
        if (replayFramesPending > 0) replayFramesPending-- else noteFrameWritten()
    }

    private fun requeueUnplayedContent() {
        // Never prepend replay frames ahead of a half-written frame; pendingOffset belongs to pendingFrames.first().
        if (pendingOffset > 0) return
        activeResumedFrame = null
        val track = iecTrack ?: return
        val frameSize = track.frameSizeBytes
        val headBytes = replayFromFrames(track) * frameSize
        val replay = ArrayList<WrittenFrame>()
        while (writtenHistory.isNotEmpty() && writtenHistory.last().endByte > headBytes) {
            replay.add(0, writtenHistory.removeLast())
        }
        if (replay.isEmpty()) return
        val startByte = replay.first().startByte
        fillerLedger.markFiller(startByte / frameSize, realEndBytes / frameSize)
        for (written in replay.asReversed()) pendingFrames.addFirst(written.frame)
        closeBeforeContent = splitSuffix != null
        replayFramesPending += replay.size
        if (mode == Mode.TRUEHD && trueHdSilenceEnabled) {
            resumeSanitizeRemaining = MAX_RESUME_SANITIZE_FRAMES
        }
        val line = "iec_keepalive_replay frames=${replay.size} ms=${(realEndBytes - startByte) / frameSize * 1000L / track.sampleRate}"
        android.util.Log.i("IecPassthrough", line)
        onDiagnosticEvent?.invoke(line)
    }

    private fun replayFromFrames(track: IecAudioTrack): Long {
        val head = track.playbackHeadFrames()
        val reported = reportedHeadFrames
        return if (reported == NO_REPORTED_HEAD) head else minOf(head, reported)
    }

    private fun clearWrittenHistory() {
        while (writtenHistory.isNotEmpty()) recycleFrame(writtenHistory.removeFirst().frame.bytes)
        replayFramesPending = 0
        reportedHeadFrames = NO_REPORTED_HEAD
    }

    /** Writes the rest of a started filler frame, or a whole one. False while a frame is still partly written. */
    private fun writeFiller(track: IecAudioTrack, whole: Boolean = false): Boolean {
        if (fillerFrame.isEmpty()) return true
        if (fillerOffset == 0 && !whole && !closeBeforeContent) return true
        // Finish the last AU before changing the stream. A pause burst or zero
        // guard alone would leave its decoder waiting for the missing bytes.
        val suffix = splitSuffix
        if (fillerOffset == 0 && suffix != null && closingMat == null) {
            val mat = TrueHdMatPacker.paddingOnlyFrame()
            suffix.copyInto(mat, TrueHdMatPacker.BURST_HEADER_SIZE + TrueHdMatPacker.MAT_START_CODE.size)
            closingMat = if (track.payload == HbrPayload.MAT) mat else Iec61937Packer.packTrueHdInPlace(mat)
        }
        val source = closingMat ?: fillerFrame
        while (fillerOffset < source.size) {
            val count = track.write(source, fillerOffset, source.size - fillerOffset)
            fillerWriteCode = count
            if (count <= 0) {
                if (fillerOffset == 0) closingMat = null
                return false
            }
            if (trueHdFeeder != null || trueHdPauseBurstActive) silenceRunActive = true
            val before = writtenFrames
            fillerOffset += count
            writtenBytes += count
            fillerLedger.add(before, writtenFrames)
        }
        fillerOffset = 0
        if (closingMat != null) {
            closingMat = null
            splitSuffix = null
            closeBeforeContent = false
        } else {
            fillerFramePending = false
        }
        fillerFramesWritten++
        return true
    }

    // By default a started AudioTrack only plays once its buffer is full, so the queue cap only holds while the head
    // has moved within the last KEEP_ALIVE_HEAD_IDLE_NANOS. Also observes coarse HAL DMA steps during live playback
    // and widens the content cap automatically so large DMA bursts never trip live keep-alive.
    private fun headMoving(track: IecAudioTrack, head: Long): Boolean {
        val now = nanoTime()
        if (head != capHeadFrames) {
            val prevHead = capHeadFrames
            val prevMoved = capHeadMovedNanos
            if (prevHead >= 0L) {
                capHeadMovedNanos = now
                if (playing && prevHead > 0L && head > prevHead && prevMoved != HEAD_NOT_MOVED) {
                    val stepFrames = head - prevHead
                    val stepMs = stepFrames * 1000L / track.sampleRate
                    val elapsedMs = (now - prevMoved) / 1_000_000L
                    if (stepMs >= KEEP_ALIVE_COARSE_DMA_STEP_MS &&
                        stepMs <= KEEP_ALIVE_MAX_CAP_MS &&
                        elapsedMs in 0L..(stepMs / 2L)
                    ) {
                        val target = stepFrames + KEEP_ALIVE_DMA_HEADROOM_MS * track.sampleRate / 1000L
                        expandAdaptiveCap(track, target, reason = "dma_step_${stepMs}ms")
                    }
                }
            }
            capHeadFrames = head
        }
        return capHeadMovedNanos != HEAD_NOT_MOVED && now - capHeadMovedNanos < KEEP_ALIVE_HEAD_IDLE_NANOS
    }

    private fun expandAdaptiveCap(track: IecAudioTrack, targetFrames: Long, reason: String) {
        val maxCap = maxAdaptiveCapFrames(track)
        val clamped = minOf(targetFrames, maxCap)
        val current = keepAliveCapFrames(track)
        if (clamped <= current) return
        adaptiveCapFrames = clamped
        val capMs = clamped * 1000L / track.sampleRate
        onDiagnosticEvent?.invoke("iec_keepalive_cap_expanded capMs=$capMs reason=$reason")
    }

    private fun maxAdaptiveCapFrames(track: IecAudioTrack): Long {
        if (track.frameSizeBytes <= 0 || track.sampleRate <= 0) return 0L
        val fillerBytes = fillerFrame.size.takeIf { it > 0 } ?: TrueHdMatPacker.MAT_BUFFER_SIZE
        val bufferFrames = track.bufferSizeBytes.toLong() / track.frameSizeBytes
        val fillerFrames = fillerBytes.toLong() / track.frameSizeBytes
        val ceiling = KEEP_ALIVE_MAX_CAP_MS * track.sampleRate / 1000L
        return minOf(ceiling, (bufferFrames - fillerFrames).coerceAtLeast(0L))
    }

    private fun awaitHeadMove() {
        capHeadFrames = -1L
        capHeadMovedNanos = HEAD_NOT_MOVED
    }

    private fun keepAliveState(): String = synchronized(writeLock) {
        val track = iecTrack ?: return "track=none"
        val queuedMs = (writtenFrames - track.playbackHeadFrames()) * 1000L / track.sampleRate
        "queuedMs=$queuedMs filler=$fillerFramesWritten"
    }

    private fun keepAliveCapFrames(track: IecAudioTrack): Long {
        val base = keepAliveWindow?.capFrames ?: (KEEP_ALIVE_CAP_MS * track.sampleRate / 1000L)
        if (adaptiveCapFrames <= base) return base
        return minOf(adaptiveCapFrames, maxAdaptiveCapFrames(track)).coerceAtLeast(base)
    }

    private fun keepAliveLowWaterFrames(track: IecAudioTrack): Long =
        keepAliveWindow?.lowWaterFrames ?: (KEEP_ALIVE_LOW_WATER_MS * track.sampleRate / 1000L)

    private fun keepAlivePlayingLowWaterFrames(track: IecAudioTrack): Long =
        keepAliveWindow?.playingLowWaterFrames
            ?: minOf(
                keepAliveLowWaterFrames(track),
                KEEP_ALIVE_PLAYING_LOW_WATER_MS * track.sampleRate / 1000L
            )

    /**
     * The output went away under the track (HDMI hotplug, TV input switch). Opens a new IEC track and carries on
     * there with the units the old track had not taken; RAW only when that open fails, when the output is not
     * back within [IEC_REOPEN_OUTPUT_WAIT_NANOS] of playing, or on another loss soon after.
     */
    private fun reopenAfterDeadOutput(stallIsFatal: Boolean): Boolean {
        val reason = "write_error code=$WRITE_ERROR_DEAD_OBJECT"
        val format = configuredFormat ?: return fallbackToWrappedSink(reason)
        val now = nanoTime()
        if (reopensForFormat >= MAX_REOPENS_PER_FORMAT ||
            (reopenedAtNanos != NEVER && now - reopenedAtNanos < IEC_REOPEN_BACKOFF_NANOS)
        ) {
            return fallbackToWrappedSink("$reason reopen=again_too_soon")
        }
        // The first check waits one poll, so a link that is still going down is not taken for one that is back.
        if (outputCheckedAtNanos == NEVER) {
            outputCheckedAtNanos = now
            return false
        }
        if (now - outputCheckedAtNanos < IEC_REOPEN_POLL_NANOS) return false
        outputCheckedAtNanos = now
        if (!audioOutputReady()) {
            if (!playing) return false
            if (deadOutputSinceNanos == NEVER) deadOutputSinceNanos = now
            val waited = now - deadOutputSinceNanos
            if (waited < IEC_REOPEN_OUTPUT_WAIT_NANOS) return false
            return fallbackToWrappedSink("$reason reopen=output_not_back_ms=${waited / 1_000_000L}")
        }
        val lost = synchronized(writeLock) {
            "head=${iecTrack?.playbackHeadFrames()} written=$writtenFrames ${keepAliveState()} " +
                "stalls=$totalWriteStalls"
        }
        val endOfStreamRequested = handledEndOfStream
        val queued = takeUncommittedAndResetIec()
        reopenedAtNanos = now
        reopensForFormat++
        if (!(if (dtsCore) openDtsCoreTrack(format) else openIec(format))) {
            synchronized(writeLock) { uncommitted.addAll(queued) }
            handledEndOfStream = endOfStreamRequested
            return fallbackToWrappedSink("$reason reopen=failed")
        }
        dtsDuration.clockSampleRate = clockSampleRateFor(iecOutputSampleRate)
        android.util.Log.i(
            "IecPassthrough",
            "IEC output lost; reopened reason=$reason payload=${iecTrack?.payload} rate=$iecOutputSampleRate " +
                "replay=${queued.size} $lost"
        )
        onDiagnosticEvent?.invoke(
            "iec_reopened reason=$reason mime=${format.sampleMimeType} payload=${iecTrack?.payload} replay=${queued.size}"
        )
        for (au in queued) {
            notePts(au.ptsUs)
            queueForIec(ByteBuffer.wrap(au.bytes), au.ptsUs, au.count)
        }
        if (endOfStreamRequested) {
            leftover = ByteArray(0)
            handledEndOfStream = true
        }
        refreshPassthroughLive()
        return drainPending(stallIsFatal)
    }

    private fun fallbackToWrappedSink(reason: String): Boolean {
        val format = configuredFormat
        val endOfStreamRequested = handledEndOfStream
        val snapshot = synchronized(writeLock) {
            "head=${iecTrack?.playbackHeadFrames()} written=$writtenFrames ${keepAliveState()} stalls=$totalWriteStalls"
        }
        val replays = takeUncommittedAndResetIec()
        android.util.Log.w(
            "IecPassthrough",
            "IEC write failed; falling back to RAW reason=$reason $snapshot"
        )
        onDiagnosticEvent?.invoke(
            "iec_fallback_to_raw reason=$reason mime=${format?.sampleMimeType} replay=${replays.size}"
        )
        // Plain DTS failing on the own track only sends that stream to Android's output; TrueHD and DTS-HD keep IEC.
        if (dtsCore) {
            coreIecFailed = true
        } else {
            trackFactory.markIecUnusable()
            iecFailedThisSession = true
        }
        mode = Mode.FORWARD
        dtsCore = false
        if (format != null) {
            super.reset()
            try {
                super.configure(format, configuredBufferSize, configuredOutputChannels)
            } catch (e: AudioSink.ConfigurationException) {
                onDiagnosticEvent?.invoke(
                    "iec_fallback_configure_refused mime=${format.sampleMimeType} reason=$reason"
                )
                refreshPassthroughLive()
                throw AudioSink.WriteException(WRITE_ERROR_FALLBACK_REFUSED, format, true)
                    .apply { initCause(e) }
            }
            if (playing) super.play()
            forwardReplay.addAll(replays)
            val handedOff = drainForwardReplay()
            if (endOfStreamRequested) {
                if (handedOff) {
                    forwardEndOfStreamPending = false
                    super.playToEndOfStream()
                } else {
                    forwardEndOfStreamPending = true
                }
            }
            refreshPassthroughLive()
            return handedOff
        }
        refreshPassthroughLive()
        return true
    }

    private fun drainForwardReplay(): Boolean {
        while (forwardReplay.isNotEmpty()) {
            val replay = forwardReplay.first()
            if (!super.handleBuffer(replay.rawBuffer(), replay.ptsUs, replay.count)) return false
            forwardReplay.removeFirst()
        }
        return true
    }

    private fun takeUncommittedAndResetIec(): List<UncommittedAu> = synchronized(writeLock) {
        // The keep-alive writer must not commit a frame between the snapshot and releasing the track.
        val queued = uncommitted.toList()
        resetIecState(keepTrack = false)
        queued
    }

    private fun rememberSource(buffer: ByteBuffer, ptsUs: Long, count: Int) {
        val size = buffer.remaining()
        if (size <= 0) return
        val bytes = ByteArray(size)
        val view = buffer.duplicate()
        view.get(bytes)
        synchronized(writeLock) {
            uncommitted.add(UncommittedAu(bytes, ptsUs, count))
            sourcesSinceFrame++
        }
    }

    private fun queueFrame(frame: ByteArray, mat: TrueHdMatPacker.Packet? = null) {
        synchronized(writeLock) {
            pendingFrames.add(ContentFrame(frame, mat))
            noteFrameQueued()
        }
    }

    private fun noteFrameQueued() {
        sourcesOnFrame.add(sourcesSinceFrame)
        sourcesSinceFrame = 0
    }

    private fun noteFrameWritten() {
        synchronized(writeLock) {
            if (sourcesOnFrame.isEmpty()) return
            var drop = sourcesOnFrame.removeFirst()
            while (drop > 0 && uncommitted.isNotEmpty()) {
                uncommitted.removeFirst()
                drop--
            }
        }
    }

    private fun resetIecState(keepTrack: Boolean, keepCounters: Boolean = false) {
        matPacker.reset()
        synchronized(writeLock) {
            uncommitted.clear()
            sourcesOnFrame.clear()
            sourcesSinceFrame = 0
            while (pendingFrames.isNotEmpty()) recycleFrame(pendingFrames.removeFirst().bytes)
            clearWrittenHistory()
            if (!keepCounters || fillerFrame.isEmpty()) {
                splitSuffix = null
                closingMat = null
            }
            closeBeforeContent = splitSuffix != null
            pendingOffset = 0
            activeResumedFrame = null
            resumeSanitizeRemaining = 0
        }
        leftover = ByteArray(0)
        startPtsUs = C.TIME_UNSET
        firstBufferPtsUs = C.TIME_UNSET
        discardedAuSinceReset = 0
        if (keepTrack) dtsDuration.clearPts() else dtsDuration.reset()
        if (!keepTrack) {
            uhdAudioChunkId.set(0)
        }
        if (!keepCounters) {
            synchronized(writeLock) {
                writtenBytes = 0L
                realEndBytes = 0L
                headAnchorFrames = 0L
                fillerLedger.clear()
                fillerOffset = 0
            }
        }
        handledEndOfStream = false
        writeStallStartedNanos = WRITE_STALL_NOT_STARTED
        timestampClock.reset()
        if (!keepTrack) {
            deadOutputSinceNanos = NEVER
            outputCheckedAtNanos = NEVER
            stopKeepAliveThread()
            synchronized(writeLock) {
                iecTrack?.release()
                iecTrack = null
                trackStarted = false
                fillerWriteCode = 0
                fillerFrame = ByteArray(0)
                trueHdFeeder = null
                trueHdPauseBurstActive = false
                trueHdPauseBurstRate = 0
                fillerFramePending = false
                silenceRunActive = false
                keepAliveWindow = null
                fillerFramesWritten = 0L
                heldSinceNanos = NOT_HELD
                heldTooLong = false
                adaptiveCapFrames = 0L
                awaitHeadMove()
            }
            iecBufferSizeBytes = 0
            iecOutputSampleRate = IEC_SAMPLE_RATE
            totalWriteStalls = 0L
            lastHealthNanos = 0L
            lastHealthUnderruns = -1
        }
    }

    private fun maybeReportHealth() {
        val track = iecTrack ?: return
        val underruns = track.underrunCount()
        val now = System.nanoTime()
        if (underruns == lastHealthUnderruns && now - lastHealthNanos < HEALTH_INTERVAL_NANOS) return
        lastHealthNanos = now
        lastHealthUnderruns = underruns
        val line = synchronized(writeLock) {
            "iec_health mode=${if (dtsCore) "DTS" else mode} payload=${track.payload} underruns=$underruns " +
                "head=${track.playbackHeadFrames()} written=$writtenFrames " +
                "pending=${pendingFrames.size} stalls=$totalWriteStalls playing=$playing " +
                "keepAlive=$isKeepAliveActive ${keepAliveState()}"
        }
        android.util.Log.i("IecPassthrough", line)
        onDiagnosticEvent?.invoke(line)
    }

    private fun releaseIec() {
        resetIecState(keepTrack = false)
        mode = Mode.FORWARD
        dtsCore = false
        dtsFillerCore = null
    }

    private class UncommittedAu(val bytes: ByteArray, val ptsUs: Long, val count: Int) {
        private var replayBuffer: ByteBuffer? = null

        // Media3 requires the same buffer, including its advanced position, until handleBuffer succeeds.
        fun rawBuffer(): ByteBuffer {
            replayBuffer?.let { return it }
            val buffer = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.LITTLE_ENDIAN)
            buffer.put(bytes)
            buffer.flip()
            replayBuffer = buffer
            return buffer
        }
    }

    private class ContentFrame(val bytes: ByteArray, val mat: TrueHdMatPacker.Packet? = null)
    private class WrittenFrame(val frame: ContentFrame, val startByte: Long, val endByte: Long)

    private enum class Mode { FORWARD, TRUEHD, DTS_HD }

    companion object {
        const val IEC_SAMPLE_RATE = 192_000
        const val IEC_SAMPLE_RATE_44K1 = 176_400
        internal const val IEC_BUFFER_TARGET_MS = 1_000
        internal const val WRITE_STALL_BUDGET_NANOS = 500_000_000L
        internal const val WRITE_STALL_COUNT_NANOS = 200_000_000L
        private const val WRITE_STALL_NOT_STARTED = Long.MIN_VALUE
        internal const val WRITE_ERROR_FALLBACK_REFUSED = -1_000
        internal const val WRITE_ERROR_DEAD_OBJECT = -6
        internal const val IEC_REOPEN_BACKOFF_NANOS = 30_000_000_000L
        internal const val IEC_REOPEN_OUTPUT_WAIT_NANOS = 5_000_000_000L
        internal const val IEC_REOPEN_POLL_NANOS = 500_000_000L
        internal const val MAX_REOPENS_PER_FORMAT = 5
        private const val NEVER = Long.MIN_VALUE
        private const val HEALTH_INTERVAL_NANOS = 5_000_000_000L
        private const val FRAME_POOL_LIMIT = 8
        private const val NOT_HELD = Long.MIN_VALUE
        // Content queued in the track while playing; what is left of it after a seek plays out first.
        internal const val MAX_TRUEHD_LEAD_IN_US = 250_000L
        internal const val KEEP_ALIVE_CAP_MS = 120L
        internal const val KEEP_ALIVE_MAX_CAP_MS = 320L
        internal const val KEEP_ALIVE_COARSE_DMA_STEP_MS = 40L
        internal const val KEEP_ALIVE_DMA_HEADROOM_MS = 100L
        internal const val KEEP_ALIVE_ADAPTIVE_STEP_MS = 60L
        // Below this while paused/seeking the keep-alive adds filler frames so the output never runs dry.
        internal const val KEEP_ALIVE_LOW_WATER_MS = 80L
        // Lower emergency threshold while actively playing so normal 40-80 ms playback-thread or HAL DMA
        // jitter never injects silence frames into live audio.
        internal const val KEEP_ALIVE_PLAYING_LOW_WATER_MS = 40L
        internal const val KEEP_ALIVE_TICK_MS = 10L
        internal const val FILLER_FRAMES_PER_TICK = 16
        internal const val WRITTEN_HISTORY_LIMIT = 64
        private const val NO_REPORTED_HEAD = -1L
        internal const val KEEP_ALIVE_MAX_HOLD_NANOS = 30L * 60L * 1_000_000_000L
        internal const val KEEP_ALIVE_HEAD_IDLE_NANOS = 200_000_000L
        private const val HEAD_NOT_MOVED = Long.MIN_VALUE
        // Blu-ray TrueHD max Major Sync interval is 128 AUs (~5.33 MAT frames); 6 frames caps
        // post-pause resume sanitization without ever muting indefinitely on malformed streams.
        private const val MAX_RESUME_SANITIZE_FRAMES = 6
        private const val DTS_CORE_MAX_SAMPLES = 2048

        fun isTrueHd(format: Format): Boolean {
            return format.sampleMimeType == MimeTypes.AUDIO_TRUEHD
        }

        fun isHbrPassthrough(format: Format): Boolean {
            return PassthroughWaterLevelPacer.isHbrMime(format.sampleMimeType)
        }

        fun carriesDtsCoreOnIec(mimeType: String?): Boolean = mimeType == MimeTypes.AUDIO_DTS

        /** True for 16-bit little-endian, false for big-endian, null for 14-bit or no sync word. */
        internal fun dtsCoreLittleEndian(head: ByteArray): Boolean? {
            if (head.size < 4) return null
            val b0 = head[0].toInt() and 0xFF
            val b1 = head[1].toInt() and 0xFF
            val b2 = head[2].toInt() and 0xFF
            val b3 = head[3].toInt() and 0xFF
            return when {
                b0 == 0x7F && b1 == 0xFE && b2 == 0x80 && b3 == 0x01 -> false
                b0 == 0xFE && b1 == 0x7F && b2 == 0x01 && b3 == 0x80 -> true
                else -> null
            }
        }

        private fun hasDtsCoreSyncWord(head: ByteArray): Boolean {
            if (head.size < 4) return false
            val b0 = head[0].toInt() and 0xFF
            val b1 = head[1].toInt() and 0xFF
            val b2 = head[2].toInt() and 0xFF
            val b3 = head[3].toInt() and 0xFF
            return (b0 == 0x7F && b1 == 0xFE && b2 == 0x80 && b3 == 0x01) ||
                (b0 == 0xFE && b1 == 0x7F && b2 == 0x01 && b3 == 0x80) ||
                (b0 == 0x1F && b1 == 0xFF && b2 == 0xE8 && b3 == 0x00) ||
                (b0 == 0xFF && b1 == 0x1F && b2 == 0x00 && b3 == 0xE8)
        }

    }
}

internal data class IecKeepAliveWindow(
    val capFrames: Long,
    val lowWaterFrames: Long,
    val playingLowWaterFrames: Long = lowWaterFrames
)

/**
 * Computes keep-alive queue thresholds for a track buffer, or returns `null` when the buffer is too
 * small to hold keep-alive cleanly without splitting burst frames or colliding with live playback.
 *
 * Guarantees for every non-null window:
 * 1. `lowWaterFrames >= max(fillerFrames, 2 * tickFrames)` (survives tick jitter during pause)
 * 2. `playingLowWaterFrames <= lowWaterFrames` (extra headroom during live playback before injecting silence)
 * 3. `capFrames + fillerFrames <= bufferFrames` (a full burst fits when writing at the cap)
 * 4. `capFrames - lowWaterFrames >= fillerFrames` (live playback stays above low-water)
 */
internal fun iecKeepAliveWindow(
    bufferBytes: Int,
    frameSizeBytes: Int,
    sampleRate: Int,
    fillerBytes: Int,
    defaultCapMs: Long = IecPassthroughAudioSink.KEEP_ALIVE_CAP_MS,
    defaultLowWaterMs: Long = IecPassthroughAudioSink.KEEP_ALIVE_LOW_WATER_MS,
    defaultPlayingLowWaterMs: Long = IecPassthroughAudioSink.KEEP_ALIVE_PLAYING_LOW_WATER_MS,
    tickMs: Long = IecPassthroughAudioSink.KEEP_ALIVE_TICK_MS
): IecKeepAliveWindow? {
    if (bufferBytes <= 0 || frameSizeBytes <= 0 || sampleRate <= 0 || fillerBytes <= 0) return null
    val bufferFrames = bufferBytes.toLong() / frameSizeBytes
    val fillerFrames = fillerBytes.toLong() / frameSizeBytes
    if (fillerFrames <= 0L) return null
    val tickFrames = tickMs * sampleRate / 1000L
    val minLowWater = maxOf(fillerFrames, tickFrames * 2L)
    if (bufferFrames < minLowWater + fillerFrames * 2L) return null

    val defaultCap = defaultCapMs * sampleRate / 1000L
    val defaultLowWater = defaultLowWaterMs * sampleRate / 1000L
    val defaultPlayingLowWater = defaultPlayingLowWaterMs * sampleRate / 1000L
    val defaultHeadroom = (defaultCap - defaultLowWater).coerceAtLeast(fillerFrames)
    val cap = minOf(defaultCap, bufferFrames - fillerFrames)
    val lowWater = minOf(defaultLowWater, (cap - defaultHeadroom).coerceAtLeast(minLowWater))
    val playingLowWater = minOf(lowWater, defaultPlayingLowWater.coerceAtLeast(minLowWater))
    return IecKeepAliveWindow(
        capFrames = cap,
        lowWaterFrames = lowWater,
        playingLowWaterFrames = playingLowWater
    )
}
