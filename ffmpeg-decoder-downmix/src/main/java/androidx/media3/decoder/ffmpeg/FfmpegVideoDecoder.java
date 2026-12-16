/*
 * Copyright (C) 2020 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package androidx.media3.decoder.ffmpeg;

import static com.google.common.base.Preconditions.checkNotNull;

import android.view.Surface;
import androidx.annotation.IntDef;
import androidx.annotation.Nullable;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.decoder.Decoder;
import androidx.media3.decoder.DecoderInputBuffer;
import androidx.media3.decoder.VideoDecoderOutputBuffer;
import java.lang.annotation.Documented;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Locale;

/**
 * FFmpeg video decoder backed by a zero-latency multi-GOP parallel native decode engine.
 */
@UnstableApi
/* package */ final class FfmpegVideoDecoder
    implements Decoder<DecoderInputBuffer, VideoDecoderOutputBuffer, FfmpegDecoderException> {

  private static final int VIDEO_DECODER_ERROR_OTHER = -2;
  private static final int VIDEO_DECODER_EOS = -100;

  private static final byte[] VC1_START_CODE = {0x00, 0x00, 0x01, 0x0F};

  // LINT.IfChange(decodeLoadLevel)
  /** Decode every frame with normal in-loop filtering. */
  static final int DECODE_LOAD_NORMAL = 0;

  /** Discard non-reference frames and P-frame loop filter while falling behind. */
  static final int DECODE_LOAD_NON_REFERENCE = 1;

  /** Also omit all in-loop filtering while severely late. */
  static final int DECODE_LOAD_AGGRESSIVE = 2;

  /** Decoder load-shedding level selected by {@link FfmpegVideoRecoveryController}. */
  @Documented
  @Retention(RetentionPolicy.SOURCE)
  @IntDef({DECODE_LOAD_NORMAL, DECODE_LOAD_NON_REFERENCE, DECODE_LOAD_AGGRESSIVE})
  @interface DecodeLoadLevel {}

  // LINT.ThenChange(../../../../../jni/ffmpeg_jni.cc:decodeLoadLevel)

  private final Object lock = new Object();
  private final String codecName;
  @Nullable private final byte[] extraData;
  private final Format format;
  private final ArrayDeque<DecoderInputBuffer> availableInputBuffers;
  private final ArrayDeque<VideoDecoderOutputBuffer> availableOutputBuffers;
  private final int initialInputBufferSize;

  private long nativeContext;
  private volatile @C.VideoOutputMode int outputMode;
  @DecodeLoadLevel private volatile int decodeLoadLevel;
  private long outputStartTimeUs = C.TIME_UNSET;
  private boolean eosEmitted;
  private boolean released;

  FfmpegVideoDecoder(
      int numInputBuffers,
      int numOutputBuffers,
      int initialInputBufferSize,
      int threads,
      Format format)
      throws FfmpegDecoderException {
    if (!FfmpegLibrary.isAvailable()) {
      throw new FfmpegDecoderException("Failed to load decoder native libraries.");
    }
    this.format = format;
    this.initialInputBufferSize = Math.max(initialInputBufferSize, 64 * 1024);
    codecName = checkNotNull(FfmpegLibrary.getCodecName(checkNotNull(format.sampleMimeType)));
    extraData = getExtraData(format);
    nativeContext =
        ffmpegInitialize(
            codecName,
            extraData,
            format.width > 0 ? format.width : 0,
            format.height > 0 ? format.height : 0,
            threads);
    if (nativeContext == 0) {
      throw new FfmpegDecoderException("Failed to initialize decoder.");
    }
    int inputPoolSize = Math.max(4, Math.min(numInputBuffers, 8));
    availableInputBuffers = new ArrayDeque<>(inputPoolSize);
    for (int i = 0; i < inputPoolSize; i++) {
      DecoderInputBuffer buffer =
          new DecoderInputBuffer(
              DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_DIRECT,
              FfmpegLibrary.getInputBufferPaddingSize());
      buffer.ensureSpaceForWrite(this.initialInputBufferSize);
      availableInputBuffers.addLast(buffer);
    }
    int outputPoolSize = Math.max(8, numOutputBuffers);
    availableOutputBuffers = new ArrayDeque<>(outputPoolSize);
    for (int i = 0; i < outputPoolSize; i++) {
      availableOutputBuffers.addLast(
          new VideoDecoderOutputBuffer(
              buffer -> {
                releasePrivateFrame(buffer);
                synchronized (lock) {
                  if (!released) {
                    buffer.clear();
                    availableOutputBuffers.addLast(buffer);
                  }
                }
              }));
    }
  }

  @Override
  public String getName() {
    return "ffmpeg" + FfmpegLibrary.getVersion() + "-" + codecName;
  }

  @Override
  public void setOutputStartTimeUs(long outputStartTimeUs) {
    this.outputStartTimeUs = outputStartTimeUs;
  }

  @Override
  @Nullable
  public DecoderInputBuffer dequeueInputBuffer() throws FfmpegDecoderException {
    long ctx = nativeContext;
    if (released || ctx == 0 || !ffmpegCanAcceptInput(ctx)) {
      return null;
    }
    synchronized (lock) {
      if (availableInputBuffers.isEmpty()) {
        return null;
      }
      DecoderInputBuffer buffer = availableInputBuffers.removeFirst();
      buffer.clear();
      return buffer;
    }
  }

  @Override
  public void queueInputBuffer(DecoderInputBuffer inputBuffer) throws FfmpegDecoderException {
    long ctx = nativeContext;
    if (released || ctx == 0) {
      recycleInputBuffer(inputBuffer);
      return;
    }
    try {
      boolean isEos = inputBuffer.isEndOfStream();
      boolean isKeyFrame = inputBuffer.isKeyFrame();
      ByteBuffer data = isEos ? null : inputBuffer.data;
      int size = data == null ? 0 : data.limit();
      int res = ffmpegSubmitPacket(ctx, data, size, inputBuffer.timeUs, isKeyFrame, isEos);
      if (res == VIDEO_DECODER_ERROR_OTHER) {
        throw new FfmpegDecoderException("Error submitting packet to multi-GOP pool.");
      }
    } finally {
      recycleInputBuffer(inputBuffer);
    }
  }

  private void recycleInputBuffer(DecoderInputBuffer inputBuffer) {
    synchronized (lock) {
      if (!released) {
        inputBuffer.clear();
        availableInputBuffers.addLast(inputBuffer);
      }
    }
  }

  @Override
  @Nullable
  public VideoDecoderOutputBuffer dequeueOutputBuffer() throws FfmpegDecoderException {
    long ctx = nativeContext;
    if (released || ctx == 0 || eosEmitted) {
      return null;
    }
    while (true) {
      VideoDecoderOutputBuffer outputBuffer;
      synchronized (lock) {
        if (availableOutputBuffers.isEmpty()) {
          return null;
        }
        outputBuffer = availableOutputBuffers.removeFirst();
      }
      outputBuffer.clear();
      outputBuffer.init(0L, outputMode, /* supplementalData= */ null);
      int result = ffmpegDequeueFrame(ctx, outputBuffer, outputMode);
      if (result == 0) {
        releasePrivateFrame(outputBuffer);
        synchronized (lock) {
          if (!released) {
            outputBuffer.clear();
            availableOutputBuffers.addLast(outputBuffer);
          }
        }
        return null;
      }
      if (result == VIDEO_DECODER_EOS) {
        releasePrivateFrame(outputBuffer);
        outputBuffer.addFlag(C.BUFFER_FLAG_END_OF_STREAM);
        eosEmitted = true;
        return outputBuffer;
      }
      if (result < 0) {
        releasePrivateFrame(outputBuffer);
        synchronized (lock) {
          if (!released) {
            outputBuffer.clear();
            availableOutputBuffers.addLast(outputBuffer);
          }
        }
        throw new FfmpegDecoderException("Error dequeuing frame from multi-GOP pool.");
      }
      if (outputStartTimeUs != C.TIME_UNSET && outputBuffer.timeUs < outputStartTimeUs) {
        releasePrivateFrame(outputBuffer);
        synchronized (lock) {
          if (!released) {
            outputBuffer.clear();
            availableOutputBuffers.addLast(outputBuffer);
          }
        }
        continue;
      }
      outputBuffer.format = format;
      return outputBuffer;
    }
  }

  @Override
  public void flush() {
    long ctx = nativeContext;
    if (ctx != 0) {
      ffmpegReset(ctx);
    }
    eosEmitted = false;
  }

  @Override
  public void release() {
    long ctx;
    synchronized (lock) {
      if (released) {
        return;
      }
      released = true;
      ctx = nativeContext;
      nativeContext = 0;
      for (VideoDecoderOutputBuffer buffer : availableOutputBuffers) {
        releasePrivateFrame(buffer);
      }
      availableOutputBuffers.clear();
      availableInputBuffers.clear();
    }
    if (ctx != 0) {
      ffmpegRelease(ctx);
    }
  }

  public void setOutputMode(@C.VideoOutputMode int outputMode) {
    this.outputMode = outputMode;
  }

  void setDecodeLoadLevel(@DecodeLoadLevel int decodeLoadLevel) {
    this.decodeLoadLevel = decodeLoadLevel;
    long context = nativeContext;
    if (context != 0) {
      ffmpegSetDecodeLoadLevel(context, decodeLoadLevel);
    }
  }

  public void renderToSurface(VideoDecoderOutputBuffer outputBuffer, Surface surface)
      throws FfmpegDecoderException {
    if (outputBuffer.mode != C.VIDEO_OUTPUT_MODE_SURFACE_YUV) {
      throw new FfmpegDecoderException("Invalid output mode.");
    }
    long ctx = nativeContext;
    if (ctx == 0) {
      throw new FfmpegDecoderException("Decoder released.");
    }
    int result = ffmpegRenderFrame(ctx, surface, outputBuffer);
    if (result != 0) {
      throw new FfmpegDecoderException("Buffer render error: " + result);
    }
  }

  private static void releasePrivateFrame(VideoDecoderOutputBuffer outputBuffer) {
    long frame = outputBuffer.decoderPrivate;
    if (frame != 0) {
      outputBuffer.decoderPrivate = 0;
      ffmpegReleaseFrame(frame);
    }
  }

  @Nullable
  private static byte[] getExtraData(Format format) {
    List<byte[]> initializationData = format.initializationData;
    byte[] extra = null;
    if (initializationData != null && !initializationData.isEmpty()) {
      extra = initializationData.get(0);
      if (initializationData.size() > 1) {
        int total = 0;
        for (int i = 0; i < initializationData.size(); i++) {
          total += initializationData.get(i).length;
        }
        extra = new byte[total];
        int offset = 0;
        for (int i = 0; i < initializationData.size(); i++) {
          byte[] part = initializationData.get(i);
          System.arraycopy(part, 0, extra, offset, part.length);
          offset += part.length;
        }
      }
    }
    if (!isVc1Advanced(format.sampleMimeType)) {
      return extra;
    }
    if (extra == null || extra.length == 0) {
      return VC1_START_CODE;
    }
    if (containsVc1StartCode(extra)) {
      return extra;
    }
    byte[] out = new byte[VC1_START_CODE.length + extra.length];
    System.arraycopy(VC1_START_CODE, 0, out, 0, VC1_START_CODE.length);
    System.arraycopy(extra, 0, out, VC1_START_CODE.length, extra.length);
    return out;
  }

  private static boolean containsVc1StartCode(byte[] data) {
    for (int i = 0; i + 3 < data.length; i++) {
      if (data[i] == 0x00
          && data[i + 1] == 0x00
          && data[i + 2] == 0x01
          && data[i + 3] == 0x0F) {
        return true;
      }
    }
    return false;
  }

  private static boolean isVc1Advanced(@Nullable String mimeType) {
    if (mimeType == null) {
      return false;
    }
    String mime = mimeType.toLowerCase(Locale.US);
    return MimeTypes.VIDEO_VC1.equals(mime)
        || "video/wvc1".equals(mime)
        || "video/vc1".equals(mime);
  }

  private native long ffmpegInitialize(
      String codecName, @Nullable byte[] extraData, int width, int height, int threads);

  private native boolean ffmpegCanAcceptInput(long context);

  private native int ffmpegSubmitPacket(
      long context,
      @Nullable ByteBuffer encoded,
      int length,
      long timeUs,
      boolean isKeyFrame,
      boolean isEndOfStream);

  private native int ffmpegDequeueFrame(
      long context, VideoDecoderOutputBuffer out, int outputMode);

  private native long ffmpegReset(long context);

  private native void ffmpegRelease(long context);

  private native void ffmpegSetDecodeLoadLevel(long context, int level);

  private static native void ffmpegReleaseFrame(long frame);

  private native int ffmpegRenderFrame(
      long context, Surface surface, VideoDecoderOutputBuffer buffer);
}
