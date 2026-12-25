package com.nuvio.tv.core.player.dvmkv;

import androidx.annotation.Nullable;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.util.UnstableApi;

/**
 * Utility methods for parsing DTS frames, vendored and extended for DTS-HD and DTS:X support.
 */
@UnstableApi
public final class DtsUtil {

  /**
   * Returns the DTS MIME type of the given sample.
   *
   * @param data The sample data.
   * @return The DTS MIME type.
   */
  public static String getDtsAudioMimeType(byte[] data) {
    String mimeType = sniffDtsAudioMimeType(data);
    return mimeType != null ? mimeType : MimeTypes.AUDIO_DTS;
  }

  /** Unknown or truncated data is not evidence that a track contains only core DTS. */
  @Nullable
  static String sniffDtsAudioMimeType(byte[] data) {
    switch (frameTypeAt(data, 0)) {
      case androidx.media3.extractor.DtsUtil.FRAME_TYPE_CORE:
        if (data.length < 10) {
          return null;
        }
        int frameSize = androidx.media3.extractor.DtsUtil.getDtsFrameSize(data);
        if (frameSize < 10 || frameSize > data.length) {
          return null;
        }
        if (frameTypeAt(data, frameSize)
            == androidx.media3.extractor.DtsUtil.FRAME_TYPE_EXTENSION_SUBSTREAM) {
          return MimeTypes.AUDIO_DTS_HD;
        }
        // ETSI TS 102 114, Figure 7-5: up to three zero bytes can align the extension
        // sync word to a 32-bit boundary. Never search arbitrary bytes for a sync word.
        int aligned = (frameSize + 3) & ~3;
        if (aligned != frameSize && frameTypeAt(data, aligned)
            == androidx.media3.extractor.DtsUtil.FRAME_TYPE_EXTENSION_SUBSTREAM) {
          for (int i = frameSize; i < aligned; i++) {
            if (data[i] != 0) {
              return MimeTypes.AUDIO_DTS;
            }
          }
          return MimeTypes.AUDIO_DTS_HD;
        }
        return MimeTypes.AUDIO_DTS;
      case androidx.media3.extractor.DtsUtil.FRAME_TYPE_EXTENSION_SUBSTREAM:
        return MimeTypes.AUDIO_DTS_HD;
      case androidx.media3.extractor.DtsUtil.FRAME_TYPE_UHD_SYNC:
      case androidx.media3.extractor.DtsUtil.FRAME_TYPE_UHD_NON_SYNC:
        return MimeTypes.AUDIO_DTS_X;
      default:
        return null;
    }
  }

  private static int frameTypeAt(byte[] data, int offset) {
    if (data.length - offset < 4) {
      return androidx.media3.extractor.DtsUtil.FRAME_TYPE_UNKNOWN;
    }
    int word = ((data[offset] & 0xFF) << 24)
        | ((data[offset + 1] & 0xFF) << 16)
        | ((data[offset + 2] & 0xFF) << 8)
        | (data[offset + 3] & 0xFF);
    return androidx.media3.extractor.DtsUtil.getFrameType(word);
  }

  private DtsUtil() {}
}
