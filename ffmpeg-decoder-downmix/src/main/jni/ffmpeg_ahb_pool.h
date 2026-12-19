#ifndef FFMPEG_AHB_POOL_H_
#define FFMPEG_AHB_POOL_H_

#include <stdint.h>

struct AHardwareBuffer;
struct AVCodecContext;
struct AVFrame;

#ifdef __cplusplus
extern "C" {
#endif

// Zero-copy AHardwareBuffer-backed frame descriptor attached to non-reference AVFrames
// (e.g. VC-1 B-frames, ~67% of Blu-ray frames) via AVCodecContext::get_buffer2.
// FFmpeg decodes directly into GPU-shared linear DMA-BUF memory; VideoGlPresenter
// unlocks and binds the pre-cached EGLImageKHR directly to GL_TEXTURE_2D with
// zero glTexSubImage2D, zero memcpy, and zero PowerVR Morton texture twiddling.
typedef struct AhbFrameInfo {
  struct AHardwareBuffer* y_buf;   // AHARDWAREBUFFER_FORMAT_R8G8B8A8_UNORM (y_stride/4 x h)
  struct AHardwareBuffer* u_buf;   // AHARDWAREBUFFER_FORMAT_R8_UNORM (u_stride x h/2), optional
  struct AHardwareBuffer* v_buf;   // AHARDWAREBUFFER_FORMAT_R8_UNORM (v_stride x h/2), optional
  int y_stride_bytes;
  int u_stride_bytes;
  int v_stride_bytes;
  int y_tex_w4;                    // y_stride_bytes / 4 (in RGBA8 texels)
  int y_tex_h;
  int uv_tex_w;
  int uv_tex_h;
} AhbFrameInfo;

// Returns 1 if the device supports AHardwareBuffer APIs (Android 8.0+ / API 26+).
int ahb_pool_is_available(void);

// Custom AVCodecContext::get_buffer2 callback. Allocates non-reference YUV420P frames
// directly in AHardwareBuffer DMA-BUF memory; reference frames use avcodec_default_get_buffer2.
int ahb_pool_get_buffer2(struct AVCodecContext* ctx, struct AVFrame* frame, int flags);

// If `frame` was decoded directly into AHardwareBuffer memory, unlocks the CPU mapping
// (flushing CPU caches to DMA-BUF) and fills `out_info`, returning 1. Otherwise returns 0.
int ahb_frame_prepare_for_gpu(struct AVFrame* frame, AhbFrameInfo* out_info);

// Globally disables AHB zero-copy allocation (e.g. if the GPU driver rejects EGLImage GL_TEXTURE_2D).
void ahb_pool_disable(void);

#ifdef __cplusplus
}
#endif

#endif  // FFMPEG_AHB_POOL_H_
