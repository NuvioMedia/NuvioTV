/*
 * Copyright (C) 2026 The Android Open Source Project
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

import androidx.media3.common.C;

/** Controls decoder load shedding and bounded keyframe resynchronization. */
final class FfmpegVideoRecoveryController {

  private static final long LOAD_SHEDDING_ENABLE_THRESHOLD_US = -60_000;
  private static final long LOAD_SHEDDING_ENABLE_DURATION_US = 100_000;
  // Require sustained on-time playback before stepping down a load-shedding tier so streams
  // running faster than single-core + worker capacity stay smoothly locked instead of
  // oscillating back into full decode and triggering repeated drops.
  private static final long LOAD_SHEDDING_STEP_DOWN_THRESHOLD_US = -15_000;
  private static final long LOAD_SHEDDING_STEP_DOWN_DURATION_US = 1_500_000;
  private static final long AGGRESSIVE_LOAD_SHEDDING_ENABLE_THRESHOLD_US = -160_000;

  @FfmpegVideoDecoder.DecodeLoadLevel private int decodeLoadLevel;
  private long loadSheddingCandidateStartRealtimeUs;
  private long recoveryCandidateStartRealtimeUs;
  private boolean keyframeResyncRequestedInLateEpisode;

  FfmpegVideoRecoveryController() {
    reset();
  }

  @FfmpegVideoDecoder.DecodeLoadLevel
  int updateDecodeLoadLevel(long wallEarlyUs, long elapsedRealtimeUs, boolean startupGrace) {
    if (startupGrace) {
      resetLoadShedding();
      return decodeLoadLevel;
    }
    if (wallEarlyUs < AGGRESSIVE_LOAD_SHEDDING_ENABLE_THRESHOLD_US) {
      loadSheddingCandidateStartRealtimeUs = C.TIME_UNSET;
      recoveryCandidateStartRealtimeUs = C.TIME_UNSET;
      decodeLoadLevel = FfmpegVideoDecoder.DECODE_LOAD_AGGRESSIVE;
      return decodeLoadLevel;
    }
    if (wallEarlyUs >= LOAD_SHEDDING_STEP_DOWN_THRESHOLD_US) {
      loadSheddingCandidateStartRealtimeUs = C.TIME_UNSET;
      if (decodeLoadLevel == FfmpegVideoDecoder.DECODE_LOAD_NORMAL) {
        recoveryCandidateStartRealtimeUs = C.TIME_UNSET;
        keyframeResyncRequestedInLateEpisode = false;
        return decodeLoadLevel;
      }
      if (recoveryCandidateStartRealtimeUs == C.TIME_UNSET) {
        recoveryCandidateStartRealtimeUs = elapsedRealtimeUs;
      } else if (elapsedRealtimeUs - recoveryCandidateStartRealtimeUs
          >= LOAD_SHEDDING_STEP_DOWN_DURATION_US) {
        recoveryCandidateStartRealtimeUs = C.TIME_UNSET;
        if (decodeLoadLevel == FfmpegVideoDecoder.DECODE_LOAD_AGGRESSIVE) {
          decodeLoadLevel = FfmpegVideoDecoder.DECODE_LOAD_NON_REFERENCE;
        } else {
          decodeLoadLevel = FfmpegVideoDecoder.DECODE_LOAD_NORMAL;
          keyframeResyncRequestedInLateEpisode = false;
        }
      }
      return decodeLoadLevel;
    }
    recoveryCandidateStartRealtimeUs = C.TIME_UNSET;
    if (decodeLoadLevel == FfmpegVideoDecoder.DECODE_LOAD_NORMAL) {
      if (wallEarlyUs >= LOAD_SHEDDING_ENABLE_THRESHOLD_US) {
        loadSheddingCandidateStartRealtimeUs = C.TIME_UNSET;
      } else if (loadSheddingCandidateStartRealtimeUs == C.TIME_UNSET) {
        loadSheddingCandidateStartRealtimeUs = elapsedRealtimeUs;
      } else if (elapsedRealtimeUs - loadSheddingCandidateStartRealtimeUs
          >= LOAD_SHEDDING_ENABLE_DURATION_US) {
        loadSheddingCandidateStartRealtimeUs = C.TIME_UNSET;
        decodeLoadLevel = FfmpegVideoDecoder.DECODE_LOAD_NON_REFERENCE;
      }
    }
    return decodeLoadLevel;
  }

  boolean shouldRequestKeyframeResync(boolean veryLate) {
    if (!veryLate || keyframeResyncRequestedInLateEpisode) {
      return false;
    }
    keyframeResyncRequestedInLateEpisode = true;
    return true;
  }

  void onDecoderFlushed() {
    // A keyframe resync flush does not end the current late episode.
    resetLoadShedding();
  }

  void reset() {
    resetLoadShedding();
    keyframeResyncRequestedInLateEpisode = false;
  }

  private void resetLoadShedding() {
    decodeLoadLevel = FfmpegVideoDecoder.DECODE_LOAD_NORMAL;
    loadSheddingCandidateStartRealtimeUs = C.TIME_UNSET;
    recoveryCandidateStartRealtimeUs = C.TIME_UNSET;
  }
}
