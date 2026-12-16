#include "ffmpeg_video_gl.h"
#include "ffmpeg_ahb_pool.h"

#include <EGL/egl.h>
#include <EGL/eglext.h>
#include <GLES2/gl2.h>
#include <GLES2/gl2ext.h>
#include <android/log.h>
#include <dlfcn.h>
#include <pthread.h>
#include <stdlib.h>
#include <string.h>
#include <sys/resource.h>
#include <unistd.h>

#include <condition_variable>
#include <mutex>
#include <thread>
#include <vector>

extern "C" {
#include <libavutil/frame.h>
}

#define LOG_TAG "ffmpeg_jni"
#define LOGE(...) \
  ((void)__android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__))
#define LOGI(...) \
  ((void)__android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__))

// GLES 3.0 constants (functions glPixelStorei / glTexImage2D / glTexSubImage2D are in libGLESv2).
#ifndef EGL_OPENGL_ES3_BIT
#define EGL_OPENGL_ES3_BIT 0x0040
#endif
#ifndef GL_R8
#define GL_R8 0x8229
#endif
#ifndef GL_RED
#define GL_RED 0x1903
#endif
#ifndef GL_UNPACK_ROW_LENGTH
#define GL_UNPACK_ROW_LENGTH 0x0CF2
#endif

// Column-major ITU-R YUV -> RGB matrices.
// Limited range (Y in [16..235], U/V in [16..240]): shader subtracts (16/255, 128/255, 128/255).
static const float kColorConversion601Limited[] = {
    1.16438356f, 1.16438356f, 1.16438356f,
    0.0f,        -0.39176229f, 2.01723214f,
    1.59602679f, -0.81296765f, 0.0f,
};
static const float kColorConversion709Limited[] = {
    1.16438356f, 1.16438356f, 1.16438356f,
    0.0f,        -0.21324861f, 2.11240179f,
    1.79274107f, -0.53290933f, 0.0f,
};
static const float kColorConversion2020Limited[] = {
    1.16438356f, 1.16438356f, 1.16438356f,
    0.0f,        -0.18732610f, 2.14177232f,
    1.67867411f, -0.65042432f, 0.0f,
};

// Full range (Y/U/V in [0..255]): shader subtracts (0.0, 128/255, 128/255).
static const float kColorConversion601Full[] = {
    1.0f,       1.0f,        1.0f,
    0.0f,       -0.34413629f, 1.77200000f,
    1.40200000f, -0.71413629f, 0.0f,
};
static const float kColorConversion709Full[] = {
    1.0f,       1.0f,        1.0f,
    0.0f,       -0.18732427f, 1.85560000f,
    1.57480000f, -0.46812427f, 0.0f,
};
static const float kColorConversion2020Full[] = {
    1.0f,       1.0f,        1.0f,
    0.0f,       -0.16455313f, 1.88140000f,
    1.47460000f, -0.57135313f, 0.0f,
};

static const char* kVertexShader =
    "attribute vec4 in_pos;\n"
    "attribute vec2 in_tc_y;\n"
    "attribute vec2 in_tc_u;\n"
    "varying vec2 interp_tc_y;\n"
    "varying vec2 interp_tc_u;\n"
    "void main() {\n"
    "  gl_Position = in_pos;\n"
    "  interp_tc_y = in_tc_y;\n"
    "  interp_tc_u = in_tc_u;\n"
    "}\n";

// VC-1 / MPEG-2 4:2:0 left-sited chroma + 4x-packed RGBA8 luma upload:
// When y_stride is a multiple of 4 (always true for FFmpeg aligned buffers), the Y plane is
// uploaded as GL_RGBA8 at (y_stride / 4) x height, cutting PowerVR/Mali CPU texture twiddling
// work by 4x with zero CPU repacking and bit-identical GL_NEAREST luma sampling.
// interp_tc_y.x carries exact luma pixel X in [0, frame_width] (so floor(interp_tc_y.x) is the
// exact pixel column), and interp_tc_y.y is normalized V in [0, 1].
static const char* kFragmentShaderPackedY =
    "#ifdef GL_FRAGMENT_PRECISION_HIGH\n"
    "precision highp float;\n"
    "#else\n"
    "precision mediump float;\n"
    "#endif\n"
    "varying vec2 interp_tc_y;\n"
    "varying vec2 interp_tc_u;\n"
    "uniform sampler2D y_tex;\n"
    "uniform sampler2D u_tex;\n"
    "uniform sampler2D v_tex;\n"
    "uniform mat3 mColorConversion;\n"
    "uniform float uLumaOffset;\n"
    "uniform vec2 uChromaMin;\n"
    "uniform vec2 uChromaMax;\n"
    "uniform float uVScaleX;\n"
    "uniform float uInvYTexW4;\n"
    "float ign(vec2 p) {\n"
    "  return fract(52.9829189 * fract(dot(p, vec2(0.06711056, 0.00583715))));\n"
    "}\n"
    "void main() {\n"
    "  float lx = floor(interp_tc_y.x);\n"
    "  float qx = floor(lx * 0.25);\n"
    "  float lane = lx - qx * 4.0;\n"
    "  vec4 y4 = texture2D(y_tex, vec2((qx + 0.5) * uInvYTexW4, interp_tc_y.y));\n"
    "  float ySample = lane < 1.5 ? (lane < 0.5 ? y4.r : y4.g) : (lane < 2.5 ? y4.b : y4.a);\n"
    "  vec2 tcU = clamp(interp_tc_u, uChromaMin, uChromaMax);\n"
    "  float u = texture2D(u_tex, tcU).r;\n"
    "  float v = texture2D(v_tex, vec2(tcU.x * uVScaleX, tcU.y)).r;\n"
    "  float yLin = ySample - uLumaOffset;\n"
    "  float chromaGain = smoothstep(0.0, 0.008, max(yLin, 0.0));\n"
    "  vec3 yuv = vec3(yLin, (u - 0.50196078) * chromaGain, (v - 0.50196078) * chromaGain);\n"
    "  vec3 rgb = mColorConversion * yuv;\n"
    "  rgb += (ign(gl_FragCoord.xy) - 0.5) / 255.0;\n"
    "  gl_FragColor = vec4(clamp(rgb, 0.0, 1.0), 1.0);\n"
    "}\n";

struct VideoGlPresenter {
  EGLDisplay display;
  EGLContext context;
  EGLSurface surface;
  EGLConfig config;
  ANativeWindow* window;
  bool use_es3;
  GLuint program;
  GLuint quad_vbo;
  // Three texture sets so PowerVR/Mali TBDR pipelines never stall waiting on a texture in flight.
  static constexpr int kTextureSlots = 3;
  GLuint textures[kTextureSlots][3];
  // Dedicated textures for zero-copy AHardwareBuffer EGLImageKHR binding (never collides with glTexSubImage2D).
  GLuint ahb_textures[3];
  static constexpr int kAhbImageCacheSize = 64;
  struct AhbImageEntry {
    struct AHardwareBuffer* buf;
    EGLImageKHR image;
  };
  AhbImageEntry ahb_cache[kAhbImageCacheSize];
  int ahb_cache_count;
  bool ahb_egl_ready;
  bool ahb_egl_verified;
  bool ahb_egl_failed;
  PFNEGLGETNATIVECLIENTBUFFERANDROIDPROC fn_get_client_buf;
  PFNEGLCREATEIMAGEKHRPROC fn_create_image;
  PFNEGLDESTROYIMAGEKHRPROC fn_destroy_image;
  PFNGLEGLIMAGETARGETTEXTURE2DOESPROC fn_egl_image_tex2d;
  int upload_slot;
  GLint position_location;
  GLint texcoord_location;
  GLint texcoord_u_location;
  GLint color_matrix_location;
  GLint luma_offset_location;
  GLint chroma_min_location;
  GLint chroma_max_location;
  GLint v_scale_x_location;
  GLint inv_y_tex_w4_location;
  int tex_width[kTextureSlots][3];
  int tex_height[kTextureSlots][3];
  int tex_packed[kTextureSlots][3];
  int viewport_width;
  int viewport_height;
  int buffer_width;
  int buffer_height;
  int last_colorspace;
  int last_full_range;
  int last_y_tex_w;
  int last_y_tex_h;
  int last_u_tex_w;
  int last_v_tex_w;
  int last_uv_tex_h;
  int last_frame_w;
  int last_frame_h;
  int ready;

  std::mutex mu;
  std::condition_variable cv;
  std::condition_variable done_cv;
  std::thread worker;
  bool stop;
  bool detach;
  bool detach_done;
  bool has_pending;

  ANativeWindow* pending_window;
  AVFrame* pending_avframe;
  // Persistent staging vectors for the non-AVFrame raw fallback path (zero per-frame free/alloc).
  std::vector<uint8_t> pending_y;
  std::vector<uint8_t> pending_u;
  std::vector<uint8_t> pending_v;
  std::vector<uint8_t> active_y;
  std::vector<uint8_t> active_u;
  std::vector<uint8_t> active_v;
  int pending_y_stride;
  int pending_u_stride;
  int pending_v_stride;
  int pending_width;
  int pending_height;
  int pending_colorspace;
  int pending_full_range;
};

static int renderFrame(VideoGlPresenter* presenter, ANativeWindow* window, const VideoGlFrame* frame,
                       const AhbFrameInfo* ahb_info);
static void presenterThread(VideoGlPresenter* presenter);

static GLuint compileShader(GLenum type, const char* source) {
  GLuint shader = glCreateShader(type);
  if (!shader) {
    return 0;
  }
  glShaderSource(shader, 1, &source, NULL);
  glCompileShader(shader);
  GLint compiled = 0;
  glGetShaderiv(shader, GL_COMPILE_STATUS, &compiled);
  if (!compiled) {
    char log[512];
    glGetShaderInfoLog(shader, sizeof(log), NULL, log);
    LOGE("GL shader compile failed: %s", log);
    glDeleteShader(shader);
    return 0;
  }
  return shader;
}

static int createProgram(VideoGlPresenter* presenter) {
  GLuint vertex = compileShader(GL_VERTEX_SHADER, kVertexShader);
  GLuint fragment = compileShader(GL_FRAGMENT_SHADER, kFragmentShaderPackedY);
  if (!vertex || !fragment) {
    if (vertex) glDeleteShader(vertex);
    if (fragment) glDeleteShader(fragment);
    return 0;
  }
  GLuint program = glCreateProgram();
  glAttachShader(program, vertex);
  glAttachShader(program, fragment);
  glLinkProgram(program);
  glDeleteShader(vertex);
  glDeleteShader(fragment);
  GLint linked = 0;
  glGetProgramiv(program, GL_LINK_STATUS, &linked);
  if (!linked) {
    char log[512];
    glGetProgramInfoLog(program, sizeof(log), NULL, log);
    LOGE("GL program link failed: %s", log);
    glDeleteProgram(program);
    return 0;
  }
  presenter->program = program;
  presenter->position_location = glGetAttribLocation(program, "in_pos");
  presenter->texcoord_location = glGetAttribLocation(program, "in_tc_y");
  presenter->texcoord_u_location = glGetAttribLocation(program, "in_tc_u");
  presenter->color_matrix_location = glGetUniformLocation(program, "mColorConversion");
  presenter->luma_offset_location = glGetUniformLocation(program, "uLumaOffset");
  presenter->chroma_min_location = glGetUniformLocation(program, "uChromaMin");
  presenter->chroma_max_location = glGetUniformLocation(program, "uChromaMax");
  presenter->v_scale_x_location = glGetUniformLocation(program, "uVScaleX");
  presenter->inv_y_tex_w4_location = glGetUniformLocation(program, "uInvYTexW4");
  glUseProgram(program);
  glUniform1i(glGetUniformLocation(program, "y_tex"), 0);
  glUniform1i(glGetUniformLocation(program, "u_tex"), 1);
  glUniform1i(glGetUniformLocation(program, "v_tex"), 2);
  glGenBuffers(1, &presenter->quad_vbo);
  glBindBuffer(GL_ARRAY_BUFFER, presenter->quad_vbo);
  glBufferData(GL_ARRAY_BUFFER, 4 * 6 * sizeof(float), NULL, GL_STATIC_DRAW);
  glEnableVertexAttribArray(presenter->position_location);
  glVertexAttribPointer(presenter->position_location, 2, GL_FLOAT, GL_FALSE,
                        6 * sizeof(float), (const void*)0);
  glEnableVertexAttribArray(presenter->texcoord_location);
  glVertexAttribPointer(presenter->texcoord_location, 2, GL_FLOAT, GL_FALSE,
                        6 * sizeof(float), (const void*)(2 * sizeof(float)));
  glEnableVertexAttribArray(presenter->texcoord_u_location);
  glVertexAttribPointer(presenter->texcoord_u_location, 2, GL_FLOAT, GL_FALSE,
                        6 * sizeof(float), (const void*)(4 * sizeof(float)));
  glPixelStorei(GL_UNPACK_ALIGNMENT, 1);
  for (int slot = 0; slot < VideoGlPresenter::kTextureSlots; ++slot) {
    glGenTextures(3, presenter->textures[slot]);
    for (int i = 0; i < 3; ++i) {
      glActiveTexture(GL_TEXTURE0 + i);
      glBindTexture(GL_TEXTURE_2D, presenter->textures[slot][i]);
      // Luma is 1:1. Chroma uses hardware bilinear filtering with left-sited coordinates.
      GLenum filter = i == 0 ? GL_NEAREST : GL_LINEAR;
      glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, filter);
      glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, filter);
      glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
      glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
      presenter->tex_width[slot][i] = 0;
      presenter->tex_height[slot][i] = 0;
      presenter->tex_packed[slot][i] = 0;
    }
  }
  glGenTextures(3, presenter->ahb_textures);
  for (int i = 0; i < 3; ++i) {
    glActiveTexture(GL_TEXTURE0 + i);
    glBindTexture(GL_TEXTURE_2D, presenter->ahb_textures[i]);
    GLenum filter = i == 0 ? GL_NEAREST : GL_LINEAR;
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, filter);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, filter);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
  }
  presenter->fn_get_client_buf =
      (PFNEGLGETNATIVECLIENTBUFFERANDROIDPROC)eglGetProcAddress("eglGetNativeClientBufferANDROID");
  presenter->fn_create_image =
      (PFNEGLCREATEIMAGEKHRPROC)eglGetProcAddress("eglCreateImageKHR");
  presenter->fn_destroy_image =
      (PFNEGLDESTROYIMAGEKHRPROC)eglGetProcAddress("eglDestroyImageKHR");
  presenter->fn_egl_image_tex2d =
      (PFNGLEGLIMAGETARGETTEXTURE2DOESPROC)eglGetProcAddress("glEGLImageTargetTexture2DOES");
  presenter->ahb_egl_ready =
      (presenter->fn_get_client_buf && presenter->fn_create_image &&
       presenter->fn_destroy_image && presenter->fn_egl_image_tex2d);
  presenter->ahb_egl_verified = false;
  presenter->ahb_egl_failed = false;
  presenter->ahb_cache_count = 0;
  presenter->upload_slot = 0;
  presenter->last_colorspace = -1;
  presenter->last_full_range = -1;
  presenter->last_y_tex_w = 0;
  presenter->last_y_tex_h = 0;
  presenter->last_u_tex_w = 0;
  presenter->last_v_tex_w = 0;
  presenter->last_uv_tex_h = 0;
  presenter->last_frame_w = 0;
  presenter->last_frame_h = 0;
  return 1;
}

static void destroySurface(VideoGlPresenter* presenter) {
  if (!presenter || presenter->display == EGL_NO_DISPLAY) {
    return;
  }
  eglMakeCurrent(presenter->display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
  if (presenter->surface != EGL_NO_SURFACE) {
    eglDestroySurface(presenter->display, presenter->surface);
    presenter->surface = EGL_NO_SURFACE;
  }
  presenter->window = NULL;
  presenter->viewport_width = 0;
  presenter->viewport_height = 0;
  presenter->buffer_width = 0;
  presenter->buffer_height = 0;
}

static bool chooseRgbxConfig(EGLDisplay display, EGLint renderableType, EGLConfig* outConfig) {
  const EGLint configAttribs[] = {
      EGL_RENDERABLE_TYPE, renderableType,
      EGL_SURFACE_TYPE, EGL_WINDOW_BIT,
      EGL_RED_SIZE, 8,
      EGL_GREEN_SIZE, 8,
      EGL_BLUE_SIZE, 8,
      EGL_ALPHA_SIZE, 0,
      EGL_NONE};
  EGLint count = 0;
  eglChooseConfig(display, configAttribs, NULL, 0, &count);
  if (count < 1) {
    return false;
  }
  EGLConfig* configs = new EGLConfig[count];
  eglChooseConfig(display, configAttribs, configs, count, &count);
  *outConfig = configs[0];
  for (EGLint i = 0; i < count; ++i) {
    EGLint alpha = 8;
    EGLint red = 0;
    eglGetConfigAttrib(display, configs[i], EGL_ALPHA_SIZE, &alpha);
    eglGetConfigAttrib(display, configs[i], EGL_RED_SIZE, &red);
    if (alpha == 0 && red >= 8) {
      *outConfig = configs[i];
      break;
    }
  }
  delete[] configs;
  return true;
}

static int ensureContext(VideoGlPresenter* presenter, ANativeWindow* window, int width,
                         int height) {
  if (presenter->ready && presenter->window == window && presenter->buffer_width == width &&
      presenter->buffer_height == height && presenter->surface != EGL_NO_SURFACE) {
    if (eglGetCurrentContext() != presenter->context ||
        eglGetCurrentSurface(EGL_DRAW) != presenter->surface) {
      if (!eglMakeCurrent(presenter->display, presenter->surface, presenter->surface,
                          presenter->context)) {
        LOGE("eglMakeCurrent failed: 0x%x", eglGetError());
        return 0;
      }
    }
    return 1;
  }
  if (presenter->surface != EGL_NO_SURFACE &&
      (presenter->window != window || presenter->buffer_width != width ||
       presenter->buffer_height != height)) {
    destroySurface(presenter);
  }
  if (presenter->context == EGL_NO_CONTEXT) {
    presenter->display = eglGetDisplay(EGL_DEFAULT_DISPLAY);
    if (presenter->display == EGL_NO_DISPLAY) {
      LOGE("eglGetDisplay failed");
      return 0;
    }
    if (!eglInitialize(presenter->display, NULL, NULL)) {
      LOGE("eglInitialize failed: 0x%x", eglGetError());
      presenter->display = EGL_NO_DISPLAY;
      return 0;
    }
    presenter->use_es3 = false;
    if (chooseRgbxConfig(presenter->display, EGL_OPENGL_ES3_BIT, &presenter->config)) {
      const EGLint es3Attribs[] = {EGL_CONTEXT_CLIENT_VERSION, 3, EGL_NONE};
      presenter->context = eglCreateContext(presenter->display, presenter->config, EGL_NO_CONTEXT,
                                            es3Attribs);
      if (presenter->context != EGL_NO_CONTEXT) {
        presenter->use_es3 = true;
      }
    }
    if (presenter->context == EGL_NO_CONTEXT) {
      if (!chooseRgbxConfig(presenter->display, EGL_OPENGL_ES2_BIT, &presenter->config)) {
        LOGE("eglChooseConfig failed: 0x%x", eglGetError());
        return 0;
      }
      const EGLint es2Attribs[] = {EGL_CONTEXT_CLIENT_VERSION, 2, EGL_NONE};
      presenter->context = eglCreateContext(presenter->display, presenter->config, EGL_NO_CONTEXT,
                                            es2Attribs);
      if (presenter->context == EGL_NO_CONTEXT) {
        LOGE("eglCreateContext failed: 0x%x", eglGetError());
        return 0;
      }
    }
  }
  // Opaque RGBX plus exact sRGB lets the display plane scale 1080p to 4K.
  // WINDOW_FORMAT_RGBX_8888 = 2. ADATASPACE_SRGB = 142671872.
  ANativeWindow_setBuffersGeometry(window, width, height, 2);
  typedef int32_t (*ThrottleFn)(ANativeWindow*, bool);
  typedef int (*SetBufferCountFn)(ANativeWindow*, size_t);
  void* nativeWindowLib = dlopen("libnativewindow.so", RTLD_NOW);
  if (!nativeWindowLib) {
    nativeWindowLib = dlopen("libandroid.so", RTLD_NOW);
  }
  if (nativeWindowLib) {
    SetBufferCountFn setBufferCount =
        (SetBufferCountFn)dlsym(nativeWindowLib, "native_window_set_buffer_count");
    if (setBufferCount) {
      setBufferCount(window, 4);
    }
    ThrottleFn setThrottle =
        (ThrottleFn)dlsym(nativeWindowLib, "ANativeWindow_setProducerThrottlingEnabled");
    if (setThrottle) {
      setThrottle(window, false);
    }
    typedef int (*SetUsageFn)(ANativeWindow*, uint64_t);
    typedef int32_t (*SetDataSpaceFn)(ANativeWindow*, int32_t);
    SetUsageFn setUsage = (SetUsageFn)dlsym(nativeWindowLib, "native_window_set_usage");
    if (setUsage) {
      // GPU_COLOR_OUTPUT | COMPOSER_OVERLAY. No sampled-image bit, so this stays a plane.
      setUsage(window, (1ULL << 1) | (1ULL << 11));
    }
    SetDataSpaceFn setDataSpace =
        (SetDataSpaceFn)dlsym(nativeWindowLib, "ANativeWindow_setBuffersDataSpace");
    if (setDataSpace) {
      setDataSpace(window, 142671872);
    }
  }
  presenter->buffer_width = width;
  presenter->buffer_height = height;
  presenter->surface =
      eglCreateWindowSurface(presenter->display, presenter->config, window, NULL);
  if (presenter->surface == EGL_NO_SURFACE) {
    ANativeWindow_setBuffersGeometry(window, width, height, 0);
    presenter->surface =
        eglCreateWindowSurface(presenter->display, presenter->config, window, NULL);
  }
  if (presenter->surface == EGL_NO_SURFACE) {
    LOGE("eglCreateWindowSurface failed: 0x%x", eglGetError());
    if (nativeWindowLib) {
      dlclose(nativeWindowLib);
    }
    return 0;
  }
  if (!eglMakeCurrent(presenter->display, presenter->surface, presenter->surface,
                      presenter->context)) {
    LOGE("eglMakeCurrent(window) failed: 0x%x", eglGetError());
    eglDestroySurface(presenter->display, presenter->surface);
    presenter->surface = EGL_NO_SURFACE;
    if (nativeWindowLib) {
      dlclose(nativeWindowLib);
    }
    return 0;
  }
  // Pace the async presenter thread to hardware VSync (60/120 Hz): eliminates tearing at
  // 1x/2x/60fps and automatically coalesces undisplayable >refresh-rate frames at 4x/6x,
  // freeing CPU & LPDDR bandwidth for decode workers without ever blocking ExoPlayer.
  eglSwapInterval(presenter->display, 1);
  if (nativeWindowLib) {
    typedef int32_t (*SetDataSpaceFn)(ANativeWindow*, int32_t);
    SetDataSpaceFn setDataSpace =
        (SetDataSpaceFn)dlsym(nativeWindowLib, "ANativeWindow_setBuffersDataSpace");
    if (setDataSpace) {
      setDataSpace(window, 142671872);
    }
    dlclose(nativeWindowLib);
  }
  presenter->window = window;

  EGLint surfaceWidth = 0;
  EGLint surfaceHeight = 0;
  eglQuerySurface(presenter->display, presenter->surface, EGL_WIDTH, &surfaceWidth);
  eglQuerySurface(presenter->display, presenter->surface, EGL_HEIGHT, &surfaceHeight);
  if (surfaceWidth <= 0 || surfaceHeight <= 0) {
    surfaceWidth = width;
    surfaceHeight = height;
  }
  glViewport(0, 0, surfaceWidth, surfaceHeight);
  presenter->viewport_width = surfaceWidth;
  presenter->viewport_height = surfaceHeight;
  glDisable(GL_DEPTH_TEST);
  glDisable(GL_BLEND);

  if (!presenter->ready) {
    if (!createProgram(presenter)) {
      destroySurface(presenter);
      return 0;
    }
    presenter->ready = 1;
    LOGI("VC-1 RGBX sRGB overlay (%s) at %dx%d",
         presenter->use_es3 ? "GLES3 R8" : "GLES2 LUMINANCE", width, height);
  }
  return 1;
}

static void uploadPlane(VideoGlPresenter* presenter, int slot, int index, const uint8_t* data,
                        int activeWidth, int stride, int height, bool packRgba4, int* outTexWidth) {
  (void)activeWidth;
  glActiveTexture(GL_TEXTURE0 + index);
  glBindTexture(GL_TEXTURE_2D, presenter->textures[slot][index]);
  // Upload the full stride width contiguously (GL_UNPACK_ROW_LENGTH = 0) so mobile/TV GPUs
  // (especially PowerVR and Mali) can DMA the plane directly without CPU row-repacking.
  // For Y plane with 4-byte aligned stride, pack 4 pixels per GL_RGBA texel (4x fewer twiddles).
  int packed = (packRgba4 && (stride & 3) == 0) ? 1 : 0;
  int uploadW = packed ? (stride >> 2) : stride;
  GLenum internalFormat = packed ? GL_RGBA : (presenter->use_es3 ? GL_R8 : GL_LUMINANCE);
  GLenum format = packed ? GL_RGBA : (presenter->use_es3 ? GL_RED : GL_LUMINANCE);
  if (presenter->tex_width[slot][index] == uploadW &&
      presenter->tex_height[slot][index] == height &&
      presenter->tex_packed[slot][index] == packed) {
    glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, uploadW, height, format, GL_UNSIGNED_BYTE, data);
  } else {
    glTexImage2D(GL_TEXTURE_2D, 0, internalFormat, uploadW, height, 0, format,
                 GL_UNSIGNED_BYTE, data);
    presenter->tex_width[slot][index] = uploadW;
    presenter->tex_height[slot][index] = height;
    presenter->tex_packed[slot][index] = packed;
  }
  *outTexWidth = stride;
}

VideoGlPresenter* video_gl_create() {
  VideoGlPresenter* presenter = new VideoGlPresenter();
  presenter->display = EGL_NO_DISPLAY;
  presenter->context = EGL_NO_CONTEXT;
  presenter->surface = EGL_NO_SURFACE;
  presenter->config = NULL;
  presenter->window = NULL;
  presenter->use_es3 = false;
  presenter->program = 0;
  presenter->quad_vbo = 0;
  presenter->upload_slot = 0;
  memset(presenter->textures, 0, sizeof(presenter->textures));
  memset(presenter->ahb_textures, 0, sizeof(presenter->ahb_textures));
  memset(presenter->ahb_cache, 0, sizeof(presenter->ahb_cache));
  presenter->ahb_cache_count = 0;
  presenter->ahb_egl_ready = false;
  presenter->ahb_egl_verified = false;
  presenter->ahb_egl_failed = false;
  presenter->fn_get_client_buf = NULL;
  presenter->fn_create_image = NULL;
  presenter->fn_destroy_image = NULL;
  presenter->fn_egl_image_tex2d = NULL;
  presenter->position_location = -1;
  presenter->texcoord_location = -1;
  presenter->texcoord_u_location = -1;
  presenter->color_matrix_location = -1;
  presenter->luma_offset_location = -1;
  presenter->chroma_min_location = -1;
  presenter->chroma_max_location = -1;
  presenter->v_scale_x_location = -1;
  presenter->inv_y_tex_w4_location = -1;
  memset(presenter->tex_width, 0, sizeof(presenter->tex_width));
  memset(presenter->tex_height, 0, sizeof(presenter->tex_height));
  memset(presenter->tex_packed, 0, sizeof(presenter->tex_packed));
  presenter->viewport_width = 0;
  presenter->viewport_height = 0;
  presenter->buffer_width = 0;
  presenter->buffer_height = 0;
  presenter->last_colorspace = -1;
  presenter->last_full_range = -1;
  presenter->last_y_tex_w = 0;
  presenter->last_y_tex_h = 0;
  presenter->last_u_tex_w = 0;
  presenter->last_v_tex_w = 0;
  presenter->last_uv_tex_h = 0;
  presenter->last_frame_w = 0;
  presenter->last_frame_h = 0;
  presenter->ready = 0;
  presenter->stop = false;
  presenter->detach = false;
  presenter->detach_done = false;
  presenter->has_pending = false;
  presenter->pending_window = NULL;
  presenter->pending_avframe = NULL;
  presenter->pending_y_stride = 0;
  presenter->pending_u_stride = 0;
  presenter->pending_v_stride = 0;
  presenter->pending_width = 0;
  presenter->pending_height = 0;
  presenter->pending_colorspace = 2;
  presenter->pending_full_range = 0;
  presenter->worker = std::thread(presenterThread, presenter);
  return presenter;
}

void video_gl_detach(VideoGlPresenter* presenter) {
  if (!presenter) {
    return;
  }
  std::unique_lock<std::mutex> lock(presenter->mu);
  if (presenter->pending_avframe) {
    av_frame_free(&presenter->pending_avframe);
  }
  presenter->has_pending = false;
  presenter->detach = true;
  presenter->detach_done = false;
  presenter->cv.notify_all();
  presenter->done_cv.wait(lock, [&] { return presenter->detach_done; });
}

int video_gl_has_surface(const VideoGlPresenter* presenter) {
  return presenter && presenter->surface != EGL_NO_SURFACE;
}

static void releaseGl(VideoGlPresenter* presenter) {
  if (presenter->display != EGL_NO_DISPLAY && presenter->context != EGL_NO_CONTEXT &&
      presenter->surface != EGL_NO_SURFACE) {
    eglMakeCurrent(presenter->display, presenter->surface, presenter->surface, presenter->context);
    if (presenter->quad_vbo) {
      glDeleteBuffers(1, &presenter->quad_vbo);
      presenter->quad_vbo = 0;
    }
    if (presenter->program) {
      glDeleteProgram(presenter->program);
      presenter->program = 0;
    }
    for (int slot = 0; slot < VideoGlPresenter::kTextureSlots; ++slot) {
      if (presenter->textures[slot][0]) {
        glDeleteTextures(3, presenter->textures[slot]);
        presenter->textures[slot][0] = 0;
      }
    }
    if (presenter->ahb_textures[0]) {
      glDeleteTextures(3, presenter->ahb_textures);
      presenter->ahb_textures[0] = 0;
    }
    if (presenter->fn_destroy_image) {
      for (int i = 0; i < presenter->ahb_cache_count; ++i) {
        if (presenter->ahb_cache[i].image != EGL_NO_IMAGE_KHR) {
          presenter->fn_destroy_image(presenter->display, presenter->ahb_cache[i].image);
        }
      }
    }
    presenter->ahb_cache_count = 0;
    eglMakeCurrent(presenter->display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
  }
  if (presenter->display != EGL_NO_DISPLAY) {
    destroySurface(presenter);
    if (presenter->context != EGL_NO_CONTEXT) {
      eglDestroyContext(presenter->display, presenter->context);
      presenter->context = EGL_NO_CONTEXT;
    }
    eglTerminate(presenter->display);
    presenter->display = EGL_NO_DISPLAY;
  }
}

static void copyPlaneBytes(std::vector<uint8_t>& dst, const uint8_t* src, int stride, int height) {
  size_t bytes = (size_t)stride * (size_t)height;
  dst.resize(bytes);
  if (bytes > 0 && src) {
    memcpy(dst.data(), src, bytes);
  }
}

static void topDownGlPlane(const uint8_t* data, int linesize, int height, const uint8_t** outData,
                           int* outStride) {
  if (linesize < 0) {
    *outStride = -linesize;
    *outData = data + (height - 1) * linesize;
  } else {
    *outStride = linesize;
    *outData = data;
  }
}

static void presenterThread(VideoGlPresenter* presenter) {
  pthread_setname_np(pthread_self(), "VC1GlPresent");
  // Priority slightly below BIG-core GOP workers (-18) so GL uploads can burst on BIG cores
  // during normal playback without preempting decode workers under extreme load.
  setpriority(PRIO_PROCESS, gettid(), -14);
  for (;;) {
    AVFrame* avframe = NULL;
    int y_stride = 0;
    int u_stride = 0;
    int v_stride = 0;
    int width = 0;
    int height = 0;
    int colorspace = 2;
    int full_range = 0;
    ANativeWindow* window = NULL;
    bool detach = false;
    bool has_raw = false;
    {
      std::unique_lock<std::mutex> lock(presenter->mu);
      presenter->cv.wait(lock, [&] {
        return presenter->stop || presenter->detach || presenter->has_pending;
      });
      if (presenter->detach) {
        detach = true;
        presenter->detach = false;
      } else if (presenter->has_pending) {
        window = presenter->pending_window;
        colorspace = presenter->pending_colorspace;
        full_range = presenter->pending_full_range;
        if (presenter->pending_avframe) {
          avframe = presenter->pending_avframe;
          presenter->pending_avframe = NULL;
        } else {
          presenter->active_y.swap(presenter->pending_y);
          presenter->active_u.swap(presenter->pending_u);
          presenter->active_v.swap(presenter->pending_v);
          y_stride = presenter->pending_y_stride;
          u_stride = presenter->pending_u_stride;
          v_stride = presenter->pending_v_stride;
          width = presenter->pending_width;
          height = presenter->pending_height;
          has_raw = true;
        }
        presenter->has_pending = false;
      } else if (presenter->stop) {
        break;
      }
    }
    if (detach) {
      destroySurface(presenter);
      std::lock_guard<std::mutex> lock(presenter->mu);
      presenter->detach_done = true;
      presenter->done_cv.notify_all();
      continue;
    }
    if (avframe) {
      if (window && avframe->data[0] && avframe->data[1] && avframe->data[2] &&
          avframe->width > 0 && avframe->height > 0) {
        int uvHeight = (avframe->height + 1) / 2;
        VideoGlFrame frame;
        topDownGlPlane(avframe->data[0], avframe->linesize[0], avframe->height, &frame.y,
                       &frame.y_stride);
        topDownGlPlane(avframe->data[1], avframe->linesize[1], uvHeight, &frame.u,
                       &frame.u_stride);
        topDownGlPlane(avframe->data[2], avframe->linesize[2], uvHeight, &frame.v,
                       &frame.v_stride);
        frame.width = avframe->width;
        frame.height = avframe->height;
        frame.colorspace = colorspace;
        frame.full_range = full_range;
        AhbFrameInfo ahb_info{};
        const AhbFrameInfo* ahb_ptr = NULL;
        if (avframe->linesize[0] > 0 && !presenter->ahb_egl_failed &&
            ahb_frame_prepare_for_gpu(avframe, &ahb_info)) {
          ahb_ptr = &ahb_info;
        }
        renderFrame(presenter, window, &frame, ahb_ptr);
      }
      av_frame_free(&avframe);
    } else if (has_raw && window && !presenter->active_y.empty() && !presenter->active_u.empty() &&
               !presenter->active_v.empty()) {
      VideoGlFrame frame;
      frame.y = presenter->active_y.data();
      frame.u = presenter->active_u.data();
      frame.v = presenter->active_v.data();
      frame.y_stride = y_stride;
      frame.u_stride = u_stride;
      frame.v_stride = v_stride;
      frame.width = width;
      frame.height = height;
      frame.colorspace = colorspace;
      frame.full_range = full_range;
      renderFrame(presenter, window, &frame, NULL);
    }
  }
  releaseGl(presenter);
}

void video_gl_destroy(VideoGlPresenter* presenter) {
  if (!presenter) {
    return;
  }
  {
    std::lock_guard<std::mutex> lock(presenter->mu);
    if (presenter->pending_avframe) {
      av_frame_free(&presenter->pending_avframe);
    }
    presenter->has_pending = false;
    presenter->stop = true;
  }
  presenter->cv.notify_all();
  if (presenter->worker.joinable()) {
    presenter->worker.join();
  }
  delete presenter;
}

static const float* selectColorMatrix(int colorspace, int full_range) {
  if (full_range) {
    if (colorspace == 1) return kColorConversion601Full;
    if (colorspace == 3) return kColorConversion2020Full;
    return kColorConversion709Full;
  }
  if (colorspace == 1) return kColorConversion601Limited;
  if (colorspace == 3) return kColorConversion2020Limited;
  return kColorConversion709Limited;
}

static EGLImageKHR getOrCreateAhbImage(VideoGlPresenter* presenter, struct AHardwareBuffer* buf) {
  if (!buf || !presenter->ahb_egl_ready) {
    return EGL_NO_IMAGE_KHR;
  }
  for (int i = 0; i < presenter->ahb_cache_count; ++i) {
    if (presenter->ahb_cache[i].buf == buf) {
      return presenter->ahb_cache[i].image;
    }
  }
  EGLClientBuffer client_buf = presenter->fn_get_client_buf(buf);
  if (!client_buf) {
    return EGL_NO_IMAGE_KHR;
  }
  const EGLint attribs[] = {EGL_IMAGE_PRESERVED_KHR, EGL_TRUE, EGL_NONE};
  EGLImageKHR img = presenter->fn_create_image(
      presenter->display, EGL_NO_CONTEXT, EGL_NATIVE_BUFFER_ANDROID, client_buf, attribs);
  if (img == EGL_NO_IMAGE_KHR) {
    return EGL_NO_IMAGE_KHR;
  }
  if (presenter->ahb_cache_count < VideoGlPresenter::kAhbImageCacheSize) {
    presenter->ahb_cache[presenter->ahb_cache_count++] = {buf, img};
  } else {
    // Evict oldest entry (pool max is 16 frames * 3 planes = 48 < 64, so this rarely triggers).
    presenter->fn_destroy_image(presenter->display, presenter->ahb_cache[0].image);
    memmove(&presenter->ahb_cache[0], &presenter->ahb_cache[1],
            (VideoGlPresenter::kAhbImageCacheSize - 1) * sizeof(VideoGlPresenter::AhbImageEntry));
    presenter->ahb_cache[VideoGlPresenter::kAhbImageCacheSize - 1] = {buf, img};
  }
  return img;
}

static int renderFrame(VideoGlPresenter* presenter, ANativeWindow* window, const VideoGlFrame* frame,
                       const AhbFrameInfo* ahb_info) {
  if (!presenter || !window || !frame || !frame->y || !frame->u || !frame->v ||
      frame->width <= 0 || frame->height <= 0 || frame->y_stride <= 0 || frame->u_stride <= 0 ||
      frame->v_stride <= 0) {
    return -1;
  }
  if (!ensureContext(presenter, window, frame->width, frame->height)) {
    return -1;
  }

  glUseProgram(presenter->program);
  if (presenter->last_colorspace != frame->colorspace ||
      presenter->last_full_range != frame->full_range) {
    const float* matrix = selectColorMatrix(frame->colorspace, frame->full_range);
    glUniformMatrix3fv(presenter->color_matrix_location, 1, GL_FALSE, matrix);
    glUniform1f(presenter->luma_offset_location, frame->full_range ? 0.0f : (16.0f / 255.0f));
    presenter->last_colorspace = frame->colorspace;
    presenter->last_full_range = frame->full_range;
  }

  int chromaWidth = (frame->width + 1) / 2;
  int chromaHeight = (frame->height + 1) / 2;
  int slot = presenter->upload_slot;
  int yTexWidth = 0;
  int yTexHeight = frame->height;
  int uTexWidth = 0;
  int vTexWidth = 0;
  int uvTexHeight = chromaHeight;

  bool used_ahb_y = false;
  bool used_ahb_uv = false;
  if (ahb_info && ahb_info->y_buf && presenter->ahb_egl_ready && !presenter->ahb_egl_failed) {
    EGLImageKHR y_img = getOrCreateAhbImage(presenter, ahb_info->y_buf);
    if (y_img != EGL_NO_IMAGE_KHR) {
      if (!presenter->ahb_egl_verified) {
        while (glGetError() != GL_NO_ERROR) {}
      }
      glActiveTexture(GL_TEXTURE0);
      glBindTexture(GL_TEXTURE_2D, presenter->ahb_textures[0]);
      presenter->fn_egl_image_tex2d(GL_TEXTURE_2D, (GLeglImageOES)y_img);
      if (!presenter->ahb_egl_verified && glGetError() != GL_NO_ERROR) {
        LOGE("VC-1 AHB EGLImage GL_TEXTURE_2D rejected by driver; falling back to glTexSubImage2D");
        presenter->ahb_egl_failed = true;
        ahb_pool_disable();
      } else {
        used_ahb_y = true;
        yTexWidth = ahb_info->y_stride_bytes;
        yTexHeight = ahb_info->y_tex_h;
        if (ahb_info->u_buf && ahb_info->v_buf) {
          EGLImageKHR u_img = getOrCreateAhbImage(presenter, ahb_info->u_buf);
          EGLImageKHR v_img = getOrCreateAhbImage(presenter, ahb_info->v_buf);
          if (u_img != EGL_NO_IMAGE_KHR && v_img != EGL_NO_IMAGE_KHR) {
            glActiveTexture(GL_TEXTURE1);
            glBindTexture(GL_TEXTURE_2D, presenter->ahb_textures[1]);
            presenter->fn_egl_image_tex2d(GL_TEXTURE_2D, (GLeglImageOES)u_img);
            glActiveTexture(GL_TEXTURE2);
            glBindTexture(GL_TEXTURE_2D, presenter->ahb_textures[2]);
            presenter->fn_egl_image_tex2d(GL_TEXTURE_2D, (GLeglImageOES)v_img);
            if (!presenter->ahb_egl_verified && glGetError() != GL_NO_ERROR) {
              used_ahb_uv = false;
            } else {
              used_ahb_uv = true;
              uTexWidth = ahb_info->u_stride_bytes;
              vTexWidth = ahb_info->v_stride_bytes;
              uvTexHeight = ahb_info->uv_tex_h;
            }
          }
        }
        if (!presenter->ahb_egl_verified) {
          presenter->ahb_egl_verified = true;
          LOGI("VC-1 Zero-Copy AHardwareBuffer EGLImage DMA active (Y=zero-copy, UV=%s)",
               used_ahb_uv ? "zero-copy" : "glTexSubImage2D");
        }
      }
    }
  }

  if (!used_ahb_y) {
    uploadPlane(presenter, slot, 0, frame->y, frame->width, frame->y_stride, frame->height,
                true, &yTexWidth);
    yTexHeight = frame->height;
  }
  if (!used_ahb_uv) {
    uploadPlane(presenter, slot, 1, frame->u, chromaWidth, frame->u_stride, chromaHeight,
                false, &uTexWidth);
    uploadPlane(presenter, slot, 2, frame->v, chromaWidth, frame->v_stride, chromaHeight,
                false, &vTexWidth);
    uvTexHeight = chromaHeight;
  }

  if (presenter->last_y_tex_w != yTexWidth || presenter->last_y_tex_h != yTexHeight ||
      presenter->last_u_tex_w != uTexWidth || presenter->last_v_tex_w != vTexWidth ||
      presenter->last_uv_tex_h != uvTexHeight || presenter->last_frame_w != frame->width ||
      presenter->last_frame_h != frame->height) {
    float invUTexW = 1.0f / (float)uTexWidth;
    float invUvTexH = 1.0f / (float)uvTexHeight;
    float vMaxY = (float)frame->height / (float)yTexHeight;
    glUniform2f(presenter->chroma_min_location, 0.5f * invUTexW, 0.5f * invUvTexH);
    glUniform2f(presenter->chroma_max_location, ((float)chromaWidth - 0.5f) * invUTexW,
                ((float)chromaHeight - 0.5f) * invUvTexH);
    glUniform1f(presenter->v_scale_x_location, (float)uTexWidth / (float)vTexWidth);
    glUniform1f(presenter->inv_y_tex_w4_location, 4.0f / (float)yTexWidth);
    float yW = (float)frame->width;
    float uX0 = 0.25f * invUTexW;
    float uX1 = (yW * 0.5f + 0.25f) * invUTexW;
    float uY1 = ((float)frame->height * 0.5f) * invUvTexH;
    const float quad[4 * 6] = {
        -1.0f,  1.0f, 0.0f,  0.0f, uX0, 0.0f,
        -1.0f, -1.0f, 0.0f, vMaxY, uX0, uY1,
         1.0f,  1.0f,   yW,  0.0f, uX1, 0.0f,
         1.0f, -1.0f,   yW, vMaxY, uX1, uY1,
    };
    glBindBuffer(GL_ARRAY_BUFFER, presenter->quad_vbo);
    glBufferSubData(GL_ARRAY_BUFFER, 0, sizeof(quad), quad);
    presenter->last_y_tex_w = yTexWidth;
    presenter->last_y_tex_h = yTexHeight;
    presenter->last_u_tex_w = uTexWidth;
    presenter->last_v_tex_w = vTexWidth;
    presenter->last_uv_tex_h = uvTexHeight;
    presenter->last_frame_w = frame->width;
    presenter->last_frame_h = frame->height;
  }

  glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
  if (!eglSwapBuffers(presenter->display, presenter->surface)) {
    LOGE("eglSwapBuffers failed: 0x%x", eglGetError());
    return -1;
  }
  if (!used_ahb_y || !used_ahb_uv) {
    presenter->upload_slot = (presenter->upload_slot + 1) % VideoGlPresenter::kTextureSlots;
  }
  return 0;
}

int video_gl_draw_avframe(VideoGlPresenter* presenter, ANativeWindow* window, AVFrame* frame,
                          int colorspace, int full_range) {
  if (!presenter || !window || !frame || !frame->data[0] || !frame->data[1] || !frame->data[2] ||
      frame->width <= 0 || frame->height <= 0) {
    return -1;
  }
  AVFrame* ref = av_frame_alloc();
  if (!ref || av_frame_ref(ref, frame) < 0) {
    av_frame_free(&ref);
    return -1;
  }
  AVFrame* dropped = NULL;
  {
    std::lock_guard<std::mutex> lock(presenter->mu);
    dropped = presenter->pending_avframe;
    presenter->pending_avframe = ref;
    presenter->pending_window = window;
    presenter->pending_colorspace = colorspace;
    presenter->pending_full_range = full_range;
    presenter->has_pending = true;
  }
  if (dropped) {
    av_frame_free(&dropped);
  }
  presenter->cv.notify_all();
  return 0;
}

int video_gl_draw(VideoGlPresenter* presenter, ANativeWindow* window, const VideoGlFrame* frame) {
  if (!presenter || !window || !frame || !frame->y || !frame->u || !frame->v ||
      frame->width <= 0 || frame->height <= 0 || frame->y_stride <= 0 || frame->u_stride <= 0 ||
      frame->v_stride <= 0) {
    return -1;
  }
  int chromaHeight = (frame->height + 1) / 2;
  AVFrame* dropped = NULL;
  {
    std::lock_guard<std::mutex> lock(presenter->mu);
    dropped = presenter->pending_avframe;
    presenter->pending_avframe = NULL;
    copyPlaneBytes(presenter->pending_y, frame->y, frame->y_stride, frame->height);
    copyPlaneBytes(presenter->pending_u, frame->u, frame->u_stride, chromaHeight);
    copyPlaneBytes(presenter->pending_v, frame->v, frame->v_stride, chromaHeight);
    presenter->pending_y_stride = frame->y_stride;
    presenter->pending_u_stride = frame->u_stride;
    presenter->pending_v_stride = frame->v_stride;
    presenter->pending_width = frame->width;
    presenter->pending_height = frame->height;
    presenter->pending_colorspace = frame->colorspace;
    presenter->pending_full_range = frame->full_range;
    presenter->pending_window = window;
    presenter->has_pending = true;
  }
  if (dropped) {
    av_frame_free(&dropped);
  }
  presenter->cv.notify_all();
  return 0;
}
