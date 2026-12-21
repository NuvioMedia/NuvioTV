#pragma once

#include <android/native_window.h>

struct AVFrame;

// colorspace matches VideoDecoderOutputBuffer: 1 = BT.601, 2 = BT.709, 3 = BT.2020.
struct VideoGlFrame {
  const uint8_t* y;
  const uint8_t* u;
  const uint8_t* v;
  int y_stride;
  int u_stride;
  int v_stride;
  int width;
  int height;
  int colorspace;
  int full_range;
};

struct VideoGlPresenter;

VideoGlPresenter* video_gl_create();
void video_gl_destroy(VideoGlPresenter* presenter);
void video_gl_detach(VideoGlPresenter* presenter);
int video_gl_has_surface(const VideoGlPresenter* presenter);
// Zero-copy AVFrame submission (takes an av_frame_ref; caller keeps ownership of its ref).
// Returns 0 on success. The window is not owned.
int video_gl_draw_avframe(VideoGlPresenter* presenter, ANativeWindow* window, struct AVFrame* frame,
                          int colorspace, int full_range);
// Fallback raw-pointer submission (reuses internal staging buffers). Returns 0 on success.
int video_gl_draw(VideoGlPresenter* presenter, ANativeWindow* window, const VideoGlFrame* frame);
