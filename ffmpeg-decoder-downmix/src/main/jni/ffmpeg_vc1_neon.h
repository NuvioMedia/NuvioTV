#ifndef FFMPEG_VC1_NEON_H
#define FFMPEG_VC1_NEON_H

#include <stddef.h>
#include <stdint.h>

struct AVCodecContext;

typedef void (*vc1_mspel_mc_fn)(uint8_t* dst, const uint8_t* src, ptrdiff_t stride, int rnd);
typedef void (*vc1_overlap_fn)(uint8_t* src, ptrdiff_t stride);
typedef void (*vc1_v_s_overlap_fn)(int16_t* top, int16_t* bottom);
typedef void (*vc1_h_s_overlap_fn)(int16_t* left, int16_t* right, ptrdiff_t left_stride,
                                   ptrdiff_t right_stride, int flags);
typedef void (*vc1_loop_filter_fn)(uint8_t* src, ptrdiff_t stride, int pq);
typedef void (*wmv2_idct_fn)(uint8_t* dest, ptrdiff_t line_size, int16_t* block);
typedef void (*wmv2_mspel_fn)(uint8_t* dst, const uint8_t* src, ptrdiff_t stride);

#ifdef __cplusplus
extern "C" {
#endif

// Fills WMV2's 8-entry half-pel mspel table (put_mspel_pixels_tab) with bit-exact NEON kernels.
int wmv2_neon_fill_mspel(wmv2_mspel_fn tab[8]);

// Populates the 16x16 and 8x8 VC-1 mspel function pointer tables with bit-exact
// NEON implementations:
// - arm64-v8a: both put and avg tables (all 64 kernels)
// - armeabi-v7a: avg tables (all 32 kernels) + put16[0] (keeping FFmpeg's ASM put)
// Returns 1 if installed, 0 otherwise.
int vc1_neon_fill_mspel_tables(vc1_mspel_mc_fn put16[16], vc1_mspel_mc_fn put8[16],
                               vc1_mspel_mc_fn avg16[16], vc1_mspel_mc_fn avg8[16]);

// Installs bit-exact NEON VC-1 overlap filters on arm64-v8a and armeabi-v7a.
int vc1_neon_fill_overlap(vc1_overlap_fn* out_v_overlap, vc1_overlap_fn* out_h_overlap,
                          vc1_v_s_overlap_fn* out_v_s_overlap,
                          vc1_h_s_overlap_fn* out_h_s_overlap);

// Wraps FFmpeg's NEON VC-1 loop filters with 100% bit-exact VC-1 Spec 8.6 pixel-#2 segment
// early-exit (|P4 - P5| >= 2 && 1 <= |a0| < pq) and 16 -> 8 -> 4 -> 0 hierarchical pruning.
int vc1_neon_wrap_loop_filters(vc1_loop_filter_fn* v16, vc1_loop_filter_fn* v8,
                               vc1_loop_filter_fn* v4, vc1_loop_filter_fn* h16,
                               vc1_loop_filter_fn* h8, vc1_loop_filter_fn* h4);

// Installs bit-exact NEON WMV2 8x8 IDCT put/add kernels on arm64-v8a and armeabi-v7a.
// Returns 1 if installed, 0 otherwise.
int wmv2_neon_fill_idct(wmv2_idct_fn* out_idct_put, wmv2_idct_fn* out_idct_add);

// Installs bit-exact NEON DSP overrides onto an opened VC-1 / WMV3 / WMV2 AVCodecContext.
void vc1_install_aarch64_neon_dsp(struct AVCodecContext* ctx);

#ifdef __cplusplus
}
#endif

#endif
