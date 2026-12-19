#ifndef FFMPEG_GOP_POOL_H
#define FFMPEG_GOP_POOL_H

#include <stdint.h>

struct AVCodec;
struct AVFrame;

typedef struct GopPool GopPool;

#ifdef __cplusplus
extern "C" {
#endif

// Creates a zero-latency multi-GOP parallel decoder pool for VC-1 / WMV3 / WMV2 / WMV1.
// Uses up to 4 worker threads with independent AVCodecContexts so multiple GOPs decode
// simultaneously across all CPU cores while GOP 0 emits frames immediately (zero extra TTFF).
GopPool* gop_pool_create(const struct AVCodec* codec, const uint8_t* extradata, int extradata_size,
                         int width, int height);

void gop_pool_destroy(GopPool* pool);

// Updates load-shedding level (0 = normal, 1 = non-ref skip + P-deblock skip, 2 = aggressive).
void gop_pool_set_load_level(GopPool* pool, int level);

// Returns 1 if the pool has room for another compressed input packet, 0 if full.
int gop_pool_can_accept_input(GopPool* pool);

// Submits a compressed video packet (or EOS when data == NULL / is_eos != 0).
// Returns 1 on success, 0 if queue is full, -1 on fatal error.
int gop_pool_submit(GopPool* pool, const uint8_t* data, int size, int64_t pts, int is_keyframe,
                    int is_eos);

// Non-blocking pop of the next strictly ordered decoded AVFrame.
// Returns:
//   1  -> *out_frame (caller owns via av_frame_free) and *out_pts populated
//   0  -> no frame ready yet
//  -1  -> end-of-stream reached and all frames drained
int gop_pool_pop_frame(GopPool* pool, struct AVFrame** out_frame, int64_t* out_pts);

// Cancels all in-flight GOPs, flushes worker contexts, and resets queue state for seek/reset.
void gop_pool_flush(GopPool* pool);

#ifdef __cplusplus
}
#endif

#endif
