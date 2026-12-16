#include "ffmpeg_ahb_pool.h"

#include <android/log.h>
#include <dlfcn.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

#include <atomic>
#include <mutex>
#include <vector>

extern "C" {
#include <libavcodec/avcodec.h>
#include <libavutil/buffer.h>
#include <libavutil/frame.h>
#include <libavutil/imgutils.h>
#include <libavutil/mem.h>
}

#define LOG_TAG "ffmpeg_jni"
#define LOGI(...) ((void)__android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__))
#define LOGE(...) ((void)__android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__))

namespace {

// Exact ABI-stable NDK definitions (API 26+).
struct AhbDesc {
  uint32_t width;
  uint32_t height;
  uint32_t layers;
  uint32_t format;
  uint64_t usage;
  uint32_t stride;
  uint32_t rfu0;
  uint64_t rfu1;
};

struct AhbRect {
  int32_t left;
  int32_t top;
  int32_t right;
  int32_t bottom;
};

static constexpr uint32_t kAhbFmtRgba8888 = 1;       // AHARDWAREBUFFER_FORMAT_R8G8B8A8_UNORM
static constexpr uint32_t kAhbFmtR8 = 0x38;          // AHARDWAREBUFFER_FORMAT_R8_UNORM (API 33+)
static constexpr uint64_t kAhbUsageCpuReadOften = 3ULL;
static constexpr uint64_t kAhbUsageCpuWriteOften = (3ULL << 4);
static constexpr uint64_t kAhbUsageGpuSampledImage = (1ULL << 8);
static constexpr uint64_t kAhbAllocUsage =
    kAhbUsageCpuReadOften | kAhbUsageCpuWriteOften | kAhbUsageGpuSampledImage;
static constexpr uint64_t kAhbLockUsage = kAhbUsageCpuReadOften | kAhbUsageCpuWriteOften;

typedef int (*AhbAllocateFn)(const AhbDesc*, AHardwareBuffer**);
typedef void (*AhbReleaseFn)(AHardwareBuffer*);
typedef void (*AhbDescribeFn)(const AHardwareBuffer*, AhbDesc*);
typedef int (*AhbLockFn)(AHardwareBuffer*, uint64_t, int32_t, const AhbRect*, void**);
typedef int (*AhbUnlockFn)(AHardwareBuffer*, int32_t*);

struct AhbApi {
  bool initialized = false;
  bool available = false;
  bool r8_supported = false;
  AhbAllocateFn allocate = NULL;
  AhbReleaseFn release = NULL;
  AhbDescribeFn describe = NULL;
  AhbLockFn lock = NULL;
  AhbUnlockFn unlock = NULL;
};

static AhbApi g_api;
static std::mutex g_api_mu;
static std::atomic<bool> g_disabled{false};

static constexpr uint32_t kAhbFrameMagic = 0x41484231u;  // "AHB1"
static constexpr size_t kMaxPooledFrames = 16;

struct AhbFrame {
  uint32_t magic = kAhbFrameMagic;
  int y_w4 = 0;
  int y_h = 0;
  int uv_w = 0;
  int uv_h = 0;
  AHardwareBuffer* y_buf = NULL;
  AHardwareBuffer* u_buf = NULL;
  AHardwareBuffer* v_buf = NULL;
  int y_stride_bytes = 0;
  int u_stride_bytes = 0;
  int v_stride_bytes = 0;
  std::atomic<bool> locked{false};
};

static std::mutex g_pool_mu;
static std::vector<AhbFrame*> g_pool;

bool initAhbApi() {
  if (g_disabled.load(std::memory_order_relaxed)) {
    return false;
  }
  std::lock_guard<std::mutex> lock(g_api_mu);
  if (g_api.initialized) {
    return g_api.available;
  }
  g_api.initialized = true;
  void* lib = dlopen("libandroid.so", RTLD_NOW);
  if (!lib) {
    return false;
  }
  g_api.allocate = (AhbAllocateFn)dlsym(lib, "AHardwareBuffer_allocate");
  g_api.release = (AhbReleaseFn)dlsym(lib, "AHardwareBuffer_release");
  g_api.describe = (AhbDescribeFn)dlsym(lib, "AHardwareBuffer_describe");
  g_api.lock = (AhbLockFn)dlsym(lib, "AHardwareBuffer_lock");
  g_api.unlock = (AhbUnlockFn)dlsym(lib, "AHardwareBuffer_unlock");
  if (!g_api.allocate || !g_api.release || !g_api.describe || !g_api.lock || !g_api.unlock) {
    return false;
  }
  // Probe RGBA8888 linear DMA-BUF allocation.
  AhbDesc probe{};
  probe.width = 16;
  probe.height = 16;
  probe.layers = 1;
  probe.format = kAhbFmtRgba8888;
  probe.usage = kAhbAllocUsage;
  AHardwareBuffer* test_buf = NULL;
  if (g_api.allocate(&probe, &test_buf) != 0 || !test_buf) {
    return false;
  }
  g_api.release(test_buf);
  g_api.available = true;

  // Probe R8_UNORM (Android 13+ / API 33+) for zero-copy U/V planes as well.
  probe.format = kAhbFmtR8;
  test_buf = NULL;
  if (g_api.allocate(&probe, &test_buf) == 0 && test_buf) {
    g_api.release(test_buf);
    g_api.r8_supported = true;
  }
  LOGI("VC-1 AHardwareBuffer zero-copy pool ready (Y=RGBA8, UV=%s)",
       g_api.r8_supported ? "R8_UNORM DMA" : "CPU");
  return true;
}

void destroyAhbFrame(AhbFrame* af) {
  if (!af) {
    return;
  }
  if (af->locked.exchange(false, std::memory_order_acq_rel)) {
    if (af->y_buf) g_api.unlock(af->y_buf, NULL);
    if (af->u_buf) g_api.unlock(af->u_buf, NULL);
    if (af->v_buf) g_api.unlock(af->v_buf, NULL);
  }
  if (af->y_buf) g_api.release(af->y_buf);
  if (af->u_buf) g_api.release(af->u_buf);
  if (af->v_buf) g_api.release(af->v_buf);
  delete af;
}

AhbFrame* acquireAhbFrame(int y_w4, int y_h, int uv_w, int uv_h) {
  {
    std::lock_guard<std::mutex> lock(g_pool_mu);
    for (size_t i = 0; i < g_pool.size(); ++i) {
      AhbFrame* cand = g_pool[i];
      if (cand->y_w4 == y_w4 && cand->y_h == y_h && cand->uv_w == uv_w && cand->uv_h == uv_h) {
        g_pool[i] = g_pool.back();
        g_pool.pop_back();
        return cand;
      }
    }
  }
  AhbFrame* af = new AhbFrame();
  af->y_w4 = y_w4;
  af->y_h = y_h;
  af->uv_w = uv_w;
  af->uv_h = uv_h;

  AhbDesc desc{};
  desc.width = (uint32_t)y_w4;
  desc.height = (uint32_t)y_h;
  desc.layers = 1;
  desc.format = kAhbFmtRgba8888;
  desc.usage = kAhbAllocUsage;
  if (g_api.allocate(&desc, &af->y_buf) != 0 || !af->y_buf) {
    destroyAhbFrame(af);
    return NULL;
  }
  AhbDesc out_desc{};
  g_api.describe(af->y_buf, &out_desc);
  af->y_stride_bytes = (int)out_desc.stride * 4;
  if (af->y_stride_bytes < y_w4 * 4 || (af->y_stride_bytes & 15) != 0) {
    destroyAhbFrame(af);
    return NULL;
  }

  if (g_api.r8_supported) {
    AhbDesc uv_desc{};
    uv_desc.width = (uint32_t)uv_w;
    uv_desc.height = (uint32_t)uv_h;
    uv_desc.layers = 1;
    uv_desc.format = kAhbFmtR8;
    uv_desc.usage = kAhbAllocUsage;
    if (g_api.allocate(&uv_desc, &af->u_buf) == 0 && af->u_buf &&
        g_api.allocate(&uv_desc, &af->v_buf) == 0 && af->v_buf) {
      AhbDesc du{}, dv{};
      g_api.describe(af->u_buf, &du);
      g_api.describe(af->v_buf, &dv);
      if ((int)du.stride >= uv_w && du.stride == dv.stride && (du.stride & 7) == 0) {
        af->u_stride_bytes = (int)du.stride;
        af->v_stride_bytes = (int)dv.stride;
      } else {
        g_api.release(af->u_buf);
        g_api.release(af->v_buf);
        af->u_buf = NULL;
        af->v_buf = NULL;
      }
    } else {
      if (af->u_buf) {
        g_api.release(af->u_buf);
        af->u_buf = NULL;
      }
      if (af->v_buf) {
        g_api.release(af->v_buf);
        af->v_buf = NULL;
      }
    }
  }
  return af;
}

void recycleAhbFrame(void* opaque, uint8_t* /*data*/) {
  AhbFrame* af = (AhbFrame*)opaque;
  if (!af) {
    return;
  }
  if (af->locked.exchange(false, std::memory_order_acq_rel)) {
    if (af->y_buf) g_api.unlock(af->y_buf, NULL);
    if (af->u_buf) g_api.unlock(af->u_buf, NULL);
    if (af->v_buf) g_api.unlock(af->v_buf, NULL);
  }
  if (g_disabled.load(std::memory_order_relaxed)) {
    destroyAhbFrame(af);
    return;
  }
  std::lock_guard<std::mutex> lock(g_pool_mu);
  if (g_pool.size() < kMaxPooledFrames) {
    g_pool.push_back(af);
  } else {
    destroyAhbFrame(af);
  }
}

void noopBufferFree(void* /*opaque*/, uint8_t* /*data*/) {}

}  // namespace

extern "C" {

int ahb_pool_is_available(void) {
  return initAhbApi() ? 1 : 0;
}

void ahb_pool_disable(void) {
  g_disabled.store(true, std::memory_order_release);
}

int ahb_pool_get_buffer2(AVCodecContext* ctx, AVFrame* frame, int flags) {
  // Only intercept non-reference YUV420P frames (e.g. VC-1 B-frames, ~67% of Blu-ray).
  // Reference frames (I/P) use avcodec_default_get_buffer2 so FFmpeg's motion compensation
  // always reads from permanently-mapped CPU buffers with zero unlock hazards.
  if ((flags & AV_GET_BUFFER_FLAG_REF) != 0 ||
      frame->format != AV_PIX_FMT_YUV420P ||
      frame->width < 320 || frame->height < 240 ||
      g_disabled.load(std::memory_order_relaxed) ||
      !initAhbApi()) {
    return avcodec_default_get_buffer2(ctx, frame, flags);
  }

  int w = frame->width;
  int h = frame->height;
  int linesize_align[AV_NUM_DATA_POINTERS];
  avcodec_align_dimensions2(ctx, &w, &h, linesize_align);
  // Ensure 16-pixel alignment + 4 rows bottom safety margin for NEON kernels.
  w = (w + 15) & ~15;
  h = ((h + 15) & ~15) + 4;
  int y_w4 = w >> 2;
  int uv_w = w >> 1;
  int uv_h = (h >> 1) + 2;

  AhbFrame* af = acquireAhbFrame(y_w4, h, uv_w, uv_h);
  if (!af) {
    return avcodec_default_get_buffer2(ctx, frame, flags);
  }

  void* y_ptr = NULL;
  void* u_ptr = NULL;
  void* v_ptr = NULL;
  if (g_api.lock(af->y_buf, kAhbLockUsage, -1, NULL, &y_ptr) != 0 || !y_ptr) {
    recycleAhbFrame(af, NULL);
    return avcodec_default_get_buffer2(ctx, frame, flags);
  }
  if (af->u_buf && af->v_buf) {
    if (g_api.lock(af->u_buf, kAhbLockUsage, -1, NULL, &u_ptr) != 0 || !u_ptr ||
        g_api.lock(af->v_buf, kAhbLockUsage, -1, NULL, &v_ptr) != 0 || !v_ptr) {
      if (u_ptr) g_api.unlock(af->u_buf, NULL);
      if (v_ptr) g_api.unlock(af->v_buf, NULL);
      g_api.unlock(af->y_buf, NULL);
      recycleAhbFrame(af, NULL);
      return avcodec_default_get_buffer2(ctx, frame, flags);
    }
  }
  af->locked.store(true, std::memory_order_release);

  // Master AVBufferRef owns `af` and recycles it when the AVFrame (and all refs) are freed.
  AVBufferRef* master_ref = av_buffer_create((uint8_t*)af, sizeof(AhbFrame),
                                             recycleAhbFrame, af, 0);
  if (!master_ref) {
    recycleAhbFrame(af, NULL);
    return avcodec_default_get_buffer2(ctx, frame, flags);
  }

  frame->data[0] = (uint8_t*)y_ptr;
  frame->linesize[0] = af->y_stride_bytes;
  frame->buf[0] = av_buffer_ref(master_ref);

  if (af->u_buf && af->v_buf) {
    frame->data[1] = (uint8_t*)u_ptr;
    frame->linesize[1] = af->u_stride_bytes;
    frame->buf[1] = av_buffer_ref(master_ref);

    frame->data[2] = (uint8_t*)v_ptr;
    frame->linesize[2] = af->v_stride_bytes;
    frame->buf[2] = av_buffer_ref(master_ref);
  } else {
    int uv_stride = (uv_w + 31) & ~31;
    size_t uv_size = (size_t)uv_stride * (size_t)uv_h + AV_INPUT_BUFFER_PADDING_SIZE;
    frame->buf[1] = av_buffer_alloc(uv_size);
    frame->buf[2] = av_buffer_alloc(uv_size);
    if (!frame->buf[1] || !frame->buf[2]) {
      av_buffer_unref(&frame->buf[0]);
      av_buffer_unref(&frame->buf[1]);
      av_buffer_unref(&frame->buf[2]);
      av_buffer_unref(&master_ref);
      return avcodec_default_get_buffer2(ctx, frame, flags);
    }
    frame->data[1] = frame->buf[1]->data;
    frame->linesize[1] = uv_stride;
    frame->data[2] = frame->buf[2]->data;
    frame->linesize[2] = uv_stride;
  }

  // Attach master_ref to frame->opaque_ref so VideoGlPresenter detects zero-copy AHB frames.
  frame->opaque_ref = master_ref;
  frame->extended_data = frame->data;
  return 0;
}

int ahb_frame_prepare_for_gpu(AVFrame* frame, AhbFrameInfo* out_info) {
  if (!frame || !frame->opaque_ref || !out_info ||
      frame->opaque_ref->size != sizeof(AhbFrame)) {
    return 0;
  }
  AhbFrame* af = (AhbFrame*)frame->opaque_ref->data;
  if (!af || af->magic != kAhbFrameMagic || !af->y_buf) {
    return 0;
  }
  if (af->locked.exchange(false, std::memory_order_acq_rel)) {
    if (g_api.unlock(af->y_buf, NULL) != 0) {
      return 0;
    }
    if (af->u_buf) g_api.unlock(af->u_buf, NULL);
    if (af->v_buf) g_api.unlock(af->v_buf, NULL);
  }
  out_info->y_buf = af->y_buf;
  out_info->u_buf = af->u_buf;
  out_info->v_buf = af->v_buf;
  out_info->y_stride_bytes = af->y_stride_bytes;
  out_info->u_stride_bytes = af->u_stride_bytes;
  out_info->v_stride_bytes = af->v_stride_bytes;
  out_info->y_tex_w4 = af->y_stride_bytes >> 2;
  out_info->y_tex_h = af->y_h;
  out_info->uv_tex_w = af->u_stride_bytes;
  out_info->uv_tex_h = af->uv_h;
  return 1;
}

}  // extern "C"
