/*
 * SPDX-License-Identifier: GPL-3.0-only
 *
 * Compressed-output EOS and pending-packet scheduler for NuvioTV.
 */
package androidx.media3.decoder.ffmpeg;

import androidx.annotation.Nullable;
import androidx.media3.common.C;
import androidx.media3.decoder.Decoder;
import androidx.media3.decoder.DecoderInputBuffer;
import androidx.media3.decoder.SimpleDecoderOutputBuffer;

/**
 * Bridges Media3's single-output-per-input SimpleDecoder to FFmpeg's multi-packet
 * compressed transcoding queue and staged terminal drain. Used only for AC-3 and
 * E-AC-3 transcoding; PCM output uses {@link FfmpegAudioDecoder} directly.
 *
 * <p>All public {@link Decoder} methods run on the Media3 renderer thread while
 * {@link FfmpegAudioDecoder} owns native FFmpeg calls on its worker thread.
 */
final class EncodedEosDecoder
    implements Decoder<DecoderInputBuffer, SimpleDecoderOutputBuffer, FfmpegDecoderException> {

  private final FfmpegAudioDecoder delegate;
  private long previousPacketTimeUs = C.TIME_UNSET;
  private boolean eosRequested;
  private boolean drainStepQueued;
  private boolean pendingStepQueued;
  private boolean inputOutstanding;
  private boolean eosQueued;
  private boolean released;

  EncodedEosDecoder(FfmpegAudioDecoder delegate) {
    if (!delegate.isCompressedOutput()) {
      throw new IllegalArgumentException("Encoded EOS scheduler requires compressed output");
    }
    this.delegate = delegate;
  }

  FfmpegAudioDecoder getUnderlyingDecoder() {
    return delegate;
  }

  @Override
  public String getName() {
    return delegate.getName();
  }

  @Override
  public void setOutputStartTimeUs(long outputStartTimeUs) {
    delegate.setOutputStartTimeUs(outputStartTimeUs);
  }

  @Override
  @Nullable
  public DecoderInputBuffer dequeueInputBuffer() throws FfmpegDecoderException {
    if (eosRequested || pendingStepQueued) {
      return null;
    }
    @Nullable DecoderInputBuffer input = delegate.dequeueInputBuffer();
    inputOutstanding = input != null;
    return input;
  }

  @Override
  public void queueInputBuffer(DecoderInputBuffer inputBuffer) throws FfmpegDecoderException {
    inputOutstanding = false;
    if (!inputBuffer.isEndOfStream()) {
      if (eosRequested) {
        throw new IllegalStateException("Cannot queue media after EOS");
      }
      delegate.queueInputBuffer(inputBuffer);
      return;
    }
    if (eosRequested) {
      throw new IllegalStateException("EOS already requested");
    }
    eosRequested = true;
    queueDrainToken(inputBuffer);
  }

  @Override
  @Nullable
  public SimpleDecoderOutputBuffer dequeueOutputBuffer() throws FfmpegDecoderException {
    if (eosRequested && !eosQueued) {
      advanceDrain();
    } else if (!eosRequested) {
      advancePendingPackets();
    }
    @Nullable SimpleDecoderOutputBuffer output = delegate.dequeueOutputBuffer();
    if (output == null) {
      return null;
    }
    if (output.isEndOfStream()) {
      // Empty drain steps precede the EOS marker. Resetting the sink here drops its last burst.
      output.skippedOutputBufferCount = 0;
    } else {
      // SimpleDecoder counts inputs that only filled the encoder FIFO as skipped. For example,
      // three 512-sample DTS frames produce one 1536-sample E-AC-3 packet. Reporting those two
      // skips to DecoderAudioRenderer would reset the sink clock before every packet.
      if (output.skippedOutputBufferCount > 0
          && isNextPacket(previousPacketTimeUs, output.timeUs, delegate.getSampleRate())) {
        output.skippedOutputBufferCount = 0;
      }
      previousPacketTimeUs = output.timeUs;
    }
    return output;
  }

  private static boolean isNextPacket(long previousUs, long currentUs, int sampleRate) {
    if (previousUs == C.TIME_UNSET
        || currentUs == C.TIME_UNSET
        || currentUs <= previousUs
        || sampleRate <= 0) {
      return false;
    }
    // Both FFmpeg encoders emit one full six-block frame per packet. Independently rounded
    // timestamps can differ by either the floor or ceiling of its duration at 44.1 kHz.
    long samplesTimesMicros = 1536L * C.MICROS_PER_SECOND;
    long deltaUs = currentUs - previousUs;
    return deltaUs == samplesTimesMicros / sampleRate
        || deltaUs == (samplesTimesMicros + sampleRate - 1) / sampleRate;
  }

  private void advancePendingPackets() throws FfmpegDecoderException {
    if (pendingStepQueued) {
      if (!delegate.hasFinishedSyntheticDrainStep()) {
        return;
      }
      pendingStepQueued = false;
    }
    if (inputOutstanding || delegate.getPendingEncodedPacketsSnapshot() <= 0) {
      return;
    }
    @Nullable DecoderInputBuffer input = delegate.dequeueInputBuffer();
    if (input == null) {
      return;
    }
    input.clear();
    input.timeUs = FfmpegAudioDecoder.ENCODED_PENDING_INPUT_TIME_US;
    delegate.prepareSyntheticDrainStep();
    delegate.queueInputBuffer(input);
    pendingStepQueued = true;
  }

  private void advanceDrain() throws FfmpegDecoderException {
    if (drainStepQueued) {
      if (!delegate.hasFinishedSyntheticDrainStep()) {
        return;
      }
      drainStepQueued = false;
    }
    @Nullable DecoderInputBuffer input = delegate.dequeueInputBuffer();
    if (input == null) {
      return;
    }
    if (delegate.isEncodedEndOfStreamComplete()) {
      input.clear();
      input.setFlags(C.BUFFER_FLAG_END_OF_STREAM);
      delegate.queueInputBuffer(input);
      eosQueued = true;
    } else {
      queueDrainToken(input);
    }
  }

  private void queueDrainToken(DecoderInputBuffer input) throws FfmpegDecoderException {
    input.clear();
    input.timeUs = FfmpegAudioDecoder.ENCODED_DRAIN_INPUT_TIME_US;
    delegate.prepareSyntheticDrainStep();
    delegate.queueInputBuffer(input);
    drainStepQueued = true;
  }

  @Override
  public void flush() {
    previousPacketTimeUs = C.TIME_UNSET;
    eosRequested = false;
    drainStepQueued = false;
    pendingStepQueued = false;
    inputOutstanding = false;
    eosQueued = false;
    delegate.invalidatePendingEncodedPackets();
    delegate.flush();
  }

  @Override
  public void release() {
    if (!released) {
      released = true;
      delegate.release();
    }
  }
}
