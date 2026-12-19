#include "ffmpeg_vc1_neon.h"

#include <stddef.h>
#include <stdint.h>

#if defined(__aarch64__) || defined(__ARM_NEON) || defined(__ARM_NEON__)

#include <arm_neon.h>

namespace {

// Bit-exact ARMv7/AArch64 NEON implementation of FFmpeg's VC-1 bicubic 4-tap luma
// motion compensation (put_vc1_mspel and avg_vc1_mspel) and WMV2 8x8 IDCT.
// - On AArch64, FFmpeg leaves both put and avg VC-1 mspel on scalar C.
// - On ARMv7, FFmpeg ships ASM put_vc1_mspel but leaves all avg_vc1_mspel on scalar C.
// - On both ARMv7 and AArch64, FFmpeg leaves WMV2 8x8 IDCT on scalar C.

template <bool Avg>
static inline void store8(uint8_t* dst, uint8x8_t v) {
  if (Avg) {
    v = vrhadd_u8(vld1_u8(dst), v);
  }
  vst1_u8(dst, v);
}

template <bool Avg>
static inline void store16(uint8_t* dst, uint8x16_t v) {
  if (Avg) {
    v = vrhaddq_u8(vld1q_u8(dst), v);
  }
  vst1q_u8(dst, v);
}

template <int Mode>
static inline int16x8_t filter4_u8(uint8x8_t a, uint8x8_t b, uint8x8_t c, uint8x8_t d) {
  int16x8_t sa = vreinterpretq_s16_u16(vmovl_u8(a));
  int16x8_t sb = vreinterpretq_s16_u16(vmovl_u8(b));
  int16x8_t sc = vreinterpretq_s16_u16(vmovl_u8(c));
  int16x8_t sd = vreinterpretq_s16_u16(vmovl_u8(d));
  if (Mode == 1) {
    // -4*a + 53*b + 18*c - 3*d
    int16x8_t acc = vmulq_n_s16(sb, 53);
    acc = vmlaq_n_s16(acc, sc, 18);
    acc = vmlsq_n_s16(acc, sa, 4);
    acc = vmlsq_n_s16(acc, sd, 3);
    return acc;
  } else if (Mode == 2) {
    // -1*a + 9*b + 9*c - 1*d
    int16x8_t acc = vmulq_n_s16(vaddq_s16(sb, sc), 9);
    acc = vsubq_s16(acc, vaddq_s16(sa, sd));
    return acc;
  } else {
    // Mode == 3: -3*a + 18*b + 53*c - 4*d
    int16x8_t acc = vmulq_n_s16(sc, 53);
    acc = vmlaq_n_s16(acc, sb, 18);
    acc = vmlsq_n_s16(acc, sa, 3);
    acc = vmlsq_n_s16(acc, sd, 4);
    return acc;
  }
}

template <int Mode>
static inline uint8x8_t filter4_u8_to_u8(uint8x8_t a, uint8x8_t b, uint8x8_t c, uint8x8_t d,
                                         int rnd) {
  int16x8_t acc = filter4_u8<Mode>(a, b, c, d);
  if (Mode == 2) {
    int16x8_t rvec = vdupq_n_s16((int16_t)(8 - rnd));
    return vqmovun_s16(vshrq_n_s16(vaddq_s16(acc, rvec), 4));
  } else {
    int16x8_t rvec = vdupq_n_s16((int16_t)(32 - rnd));
    return vqmovun_s16(vshrq_n_s16(vaddq_s16(acc, rvec), 6));
  }
}

template <int Mode>
static inline uint8x8_t filter4_s16_to_u8(int16x8_t a, int16x8_t b, int16x8_t c, int16x8_t d,
                                          int32x4_t rvec) {
  int32x4_t lo, hi;
  if (Mode == 1) {
    // -4*a + 53*b + 18*c - 3*d
    lo = vmlal_n_s16(rvec, vget_low_s16(b), 53);
    lo = vmlal_n_s16(lo, vget_low_s16(c), 18);
    lo = vmlsl_n_s16(lo, vget_low_s16(a), 4);
    lo = vmlsl_n_s16(lo, vget_low_s16(d), 3);

    hi = vmlal_n_s16(rvec, vget_high_s16(b), 53);
    hi = vmlal_n_s16(hi, vget_high_s16(c), 18);
    hi = vmlsl_n_s16(hi, vget_high_s16(a), 4);
    hi = vmlsl_n_s16(hi, vget_high_s16(d), 3);
  } else if (Mode == 2) {
    // -1*a + 9*b + 9*c - 1*d
    int16x8_t bc = vaddq_s16(b, c);
    int16x8_t ad = vaddq_s16(a, d);
    lo = vmlal_n_s16(rvec, vget_low_s16(bc), 9);
    lo = vsubw_s16(lo, vget_low_s16(ad));

    hi = vmlal_n_s16(rvec, vget_high_s16(bc), 9);
    hi = vsubw_s16(hi, vget_high_s16(ad));
  } else {
    // Mode == 3: -3*a + 18*b + 53*c - 4*d
    lo = vmlal_n_s16(rvec, vget_low_s16(c), 53);
    lo = vmlal_n_s16(lo, vget_low_s16(b), 18);
    lo = vmlsl_n_s16(lo, vget_low_s16(a), 3);
    lo = vmlsl_n_s16(lo, vget_low_s16(d), 4);

    hi = vmlal_n_s16(rvec, vget_high_s16(c), 53);
    hi = vmlal_n_s16(hi, vget_high_s16(b), 18);
    hi = vmlsl_n_s16(hi, vget_high_s16(a), 3);
    hi = vmlsl_n_s16(hi, vget_high_s16(d), 4);
  }
  int16x4_t res_lo = vqmovn_s32(vshrq_n_s32(lo, 7));
  int16x4_t res_hi = vqmovn_s32(vshrq_n_s32(hi, 7));
  return vqmovun_s16(vcombine_s16(res_lo, res_hi));
}

template <bool Avg>
static void mspel_mc00_8(uint8_t* dst, const uint8_t* src, ptrdiff_t stride, int) {
  for (int y = 0; y < 8; ++y) {
    store8<Avg>(dst, vld1_u8(src));
    dst += stride;
    src += stride;
  }
}

template <bool Avg>
static void mspel_mc00_16(uint8_t* dst, const uint8_t* src, ptrdiff_t stride, int) {
  for (int y = 0; y < 16; ++y) {
    store16<Avg>(dst, vld1q_u8(src));
    dst += stride;
    src += stride;
  }
}

template <int HMode, bool Avg>
static void mspel_mc_h_8(uint8_t* dst, const uint8_t* src, ptrdiff_t stride, int rnd) {
  for (int y = 0; y < 8; ++y) {
    uint8x16_t raw = vld1q_u8(src - 1);
    uint8x8_t lo = vget_low_u8(raw);
    uint8x8_t hi = vget_high_u8(raw);
    uint8x8_t b = vext_u8(lo, hi, 1);
    uint8x8_t c = vext_u8(lo, hi, 2);
    uint8x8_t d = vext_u8(lo, hi, 3);
    store8<Avg>(dst, filter4_u8_to_u8<HMode>(lo, b, c, d, rnd));
    dst += stride;
    src += stride;
  }
}

template <int HMode, bool Avg>
static void mspel_mc_h_16(uint8_t* dst, const uint8_t* src, ptrdiff_t stride, int rnd) {
  for (int y = 0; y < 16; ++y) {
    uint8x16_t s0 = vld1q_u8(src - 1);
    uint8x8_t tail = vld1_u8(src + 15);
    uint8x8_t s0l = vget_low_u8(s0);
    uint8x8_t s0h = vget_high_u8(s0);
    uint8x8_t lo = filter4_u8_to_u8<HMode>(s0l, vext_u8(s0l, s0h, 1), vext_u8(s0l, s0h, 2),
                                           vext_u8(s0l, s0h, 3), rnd);
    uint8x8_t hi = filter4_u8_to_u8<HMode>(s0h, vext_u8(s0h, tail, 1), vext_u8(s0h, tail, 2),
                                           vext_u8(s0h, tail, 3), rnd);
    store16<Avg>(dst, vcombine_u8(lo, hi));
    dst += stride;
    src += stride;
  }
}

template <int VMode, bool Avg>
static void mspel_mc_v_8(uint8_t* dst, const uint8_t* src, ptrdiff_t stride, int rnd) {
  const int r = 1 - rnd;
  uint8x8_t r0 = vld1_u8(src - stride);
  uint8x8_t r1 = vld1_u8(src);
  uint8x8_t r2 = vld1_u8(src + stride);
  const uint8_t* s = src + 2 * stride;
  for (int y = 0; y < 8; ++y) {
    uint8x8_t r3 = vld1_u8(s);
    store8<Avg>(dst, filter4_u8_to_u8<VMode>(r0, r1, r2, r3, r));
    r0 = r1;
    r1 = r2;
    r2 = r3;
    dst += stride;
    s += stride;
  }
}

template <int VMode, bool Avg>
static void mspel_mc_v_16(uint8_t* dst, const uint8_t* src, ptrdiff_t stride, int rnd) {
  const int r = 1 - rnd;
  uint8x16_t r0 = vld1q_u8(src - stride);
  uint8x16_t r1 = vld1q_u8(src);
  uint8x16_t r2 = vld1q_u8(src + stride);
  const uint8_t* s = src + 2 * stride;
  for (int y = 0; y < 16; ++y) {
    uint8x16_t r3 = vld1q_u8(s);
    uint8x8_t lo = filter4_u8_to_u8<VMode>(vget_low_u8(r0), vget_low_u8(r1), vget_low_u8(r2),
                                           vget_low_u8(r3), r);
    uint8x8_t hi = filter4_u8_to_u8<VMode>(vget_high_u8(r0), vget_high_u8(r1), vget_high_u8(r2),
                                           vget_high_u8(r3), r);
    store16<Avg>(dst, vcombine_u8(lo, hi));
    r0 = r1;
    r1 = r2;
    r2 = r3;
    dst += stride;
    s += stride;
  }
}

template <int HMode, int VMode, bool Avg>
static void mspel_mc_hv_8(uint8_t* dst, const uint8_t* src, ptrdiff_t stride, int rnd) {
  // Register-only 4-row sliding window + vextq_s16 horizontal tap extraction (zero stack traffic).
  constexpr int kShiftTab[4] = {0, 5, 1, 5};
  constexpr int kShift = (kShiftTab[HMode] + kShiftTab[VMode]) >> 1;
  const int16x8_t rv_vec = vdupq_n_s16((int16_t)((1 << (kShift - 1)) + rnd - 1));
  const int32x4_t rh_vec = vdupq_n_s32(64 - rnd);

  const uint8_t* s = src - 1;
  uint8x16_t r0 = vld1q_u8(s - stride);
  uint8x16_t r1 = vld1q_u8(s);
  uint8x16_t r2 = vld1q_u8(s + stride);
  s += 2 * stride;
  for (int y = 0; y < 8; ++y) {
    uint8x16_t r3 = vld1q_u8(s);
    // Columns 0..7 and 8..15 (we only need cols 0..10 -> v0[0..7] + v1[0..2]).
    int16x8_t v0 = vshrq_n_s16(
        vaddq_s16(filter4_u8<VMode>(vget_low_u8(r0), vget_low_u8(r1), vget_low_u8(r2),
                                    vget_low_u8(r3)),
                  rv_vec),
        kShift);
    int16x8_t v1 = vshrq_n_s16(
        vaddq_s16(filter4_u8<VMode>(vget_high_u8(r0), vget_high_u8(r1), vget_high_u8(r2),
                                    vget_high_u8(r3)),
                  rv_vec),
        kShift);
    int16x8_t tb = vextq_s16(v0, v1, 1);
    int16x8_t tc = vextq_s16(v0, v1, 2);
    int16x8_t td = vextq_s16(v0, v1, 3);
    store8<Avg>(dst, filter4_s16_to_u8<HMode>(v0, tb, tc, td, rh_vec));
    r0 = r1;
    r1 = r2;
    r2 = r3;
    dst += stride;
    s += stride;
  }
}

template <int HMode, int VMode, bool Avg>
static void mspel_mc_hv_16(uint8_t* dst, const uint8_t* src, ptrdiff_t stride, int rnd) {
  // Fused 16x16 register-only sliding window: 3 vertical 8-wide chunks per row (cols 0..23, using
  // 0..18) instead of 4 separate 8x8 calls — 25% fewer vertical filters & 4x fewer memory loads.
  constexpr int kShiftTab[4] = {0, 5, 1, 5};
  constexpr int kShift = (kShiftTab[HMode] + kShiftTab[VMode]) >> 1;
  const int16x8_t rv_vec = vdupq_n_s16((int16_t)((1 << (kShift - 1)) + rnd - 1));
  const int32x4_t rh_vec = vdupq_n_s32(64 - rnd);

  const uint8_t* s = src - 1;
  uint8x16_t r0a = vld1q_u8(s - stride);
  uint8x8_t r0b = vld1_u8(s - stride + 16);
  uint8x16_t r1a = vld1q_u8(s);
  uint8x8_t r1b = vld1_u8(s + 16);
  uint8x16_t r2a = vld1q_u8(s + stride);
  uint8x8_t r2b = vld1_u8(s + stride + 16);
  s += 2 * stride;
  for (int y = 0; y < 16; ++y) {
    uint8x16_t r3a = vld1q_u8(s);
    uint8x8_t r3b = vld1_u8(s + 16);

    int16x8_t v0 = vshrq_n_s16(
        vaddq_s16(filter4_u8<VMode>(vget_low_u8(r0a), vget_low_u8(r1a), vget_low_u8(r2a),
                                    vget_low_u8(r3a)),
                  rv_vec),
        kShift);
    int16x8_t v1 = vshrq_n_s16(
        vaddq_s16(filter4_u8<VMode>(vget_high_u8(r0a), vget_high_u8(r1a), vget_high_u8(r2a),
                                    vget_high_u8(r3a)),
                  rv_vec),
        kShift);
    int16x8_t v2 = vshrq_n_s16(
        vaddq_s16(filter4_u8<VMode>(r0b, r1b, r2b, r3b), rv_vec), kShift);

    uint8x8_t lo = filter4_s16_to_u8<HMode>(v0, vextq_s16(v0, v1, 1), vextq_s16(v0, v1, 2),
                                            vextq_s16(v0, v1, 3), rh_vec);
    uint8x8_t hi = filter4_s16_to_u8<HMode>(v1, vextq_s16(v1, v2, 1), vextq_s16(v1, v2, 2),
                                            vextq_s16(v1, v2, 3), rh_vec);
    store16<Avg>(dst, vcombine_u8(lo, hi));

    r0a = r1a;
    r0b = r1b;
    r1a = r2a;
    r1b = r2b;
    r2a = r3a;
    r2b = r3b;
    dst += stride;
    s += stride;
  }
}

#if defined(__aarch64__)
#define ASSIGN_MSPEL_H(X)                        \
  do {                                           \
    put16[(X)] = mspel_mc_h_16<(X), false>;      \
    put8[(X)] = mspel_mc_h_8<(X), false>;        \
    avg16[(X)] = mspel_mc_h_16<(X), true>;       \
    avg8[(X)] = mspel_mc_h_8<(X), true>;         \
  } while (0)

#define ASSIGN_MSPEL_V(Y)                            \
  do {                                               \
    put16[4 * (Y)] = mspel_mc_v_16<(Y), false>;      \
    put8[4 * (Y)] = mspel_mc_v_8<(Y), false>;        \
    avg16[4 * (Y)] = mspel_mc_v_16<(Y), true>;       \
    avg8[4 * (Y)] = mspel_mc_v_8<(Y), true>;         \
  } while (0)

#define ASSIGN_MSPEL_HV(X, Y)                                  \
  do {                                                         \
    put16[(X) + 4 * (Y)] = mspel_mc_hv_16<(X), (Y), false>;    \
    put8[(X) + 4 * (Y)] = mspel_mc_hv_8<(X), (Y), false>;      \
    avg16[(X) + 4 * (Y)] = mspel_mc_hv_16<(X), (Y), true>;     \
    avg8[(X) + 4 * (Y)] = mspel_mc_hv_8<(X), (Y), true>;       \
  } while (0)
#else
// On armeabi-v7a, keep FFmpeg's hand-written 8x8 ARM NEON ASM for put8, but override
// put16 (which FFmpeg implements as 4 separate 8x8 calls) and all avg8/avg16 with our
// fused 16x16 register-only sliding-window NEON kernels.
#define ASSIGN_MSPEL_H(X)                        \
  do {                                           \
    put16[(X)] = mspel_mc_h_16<(X), false>;      \
    avg16[(X)] = mspel_mc_h_16<(X), true>;       \
    avg8[(X)] = mspel_mc_h_8<(X), true>;         \
  } while (0)

#define ASSIGN_MSPEL_V(Y)                            \
  do {                                               \
    put16[4 * (Y)] = mspel_mc_v_16<(Y), false>;      \
    avg16[4 * (Y)] = mspel_mc_v_16<(Y), true>;       \
    avg8[4 * (Y)] = mspel_mc_v_8<(Y), true>;         \
  } while (0)

#define ASSIGN_MSPEL_HV(X, Y)                                  \
  do {                                                         \
    put16[(X) + 4 * (Y)] = mspel_mc_hv_16<(X), (Y), false>;    \
    avg16[(X) + 4 * (Y)] = mspel_mc_hv_16<(X), (Y), true>;     \
    avg8[(X) + 4 * (Y)] = mspel_mc_hv_8<(X), (Y), true>;       \
  } while (0)
#endif

// Bit-exact NEON WMV2 8x8 IDCT (matches libavcodec/wmv2dsp.c wmv2_idct_row/col).
static inline void transpose4x4_s16(int16x4_t& a, int16x4_t& b, int16x4_t& c, int16x4_t& d) {
  int16x4x2_t t0 = vtrn_s16(a, b);
  int16x4x2_t t1 = vtrn_s16(c, d);
  int32x2x2_t u0 = vtrn_s32(vreinterpret_s32_s16(t0.val[0]), vreinterpret_s32_s16(t1.val[0]));
  int32x2x2_t u1 = vtrn_s32(vreinterpret_s32_s16(t0.val[1]), vreinterpret_s32_s16(t1.val[1]));
  a = vreinterpret_s16_s32(u0.val[0]);
  b = vreinterpret_s16_s32(u1.val[0]);
  c = vreinterpret_s16_s32(u0.val[1]);
  d = vreinterpret_s16_s32(u1.val[1]);
}

static inline void transpose8x8_s16(int16x8_t r[8]) {
  int16x4_t tl0 = vget_low_s16(r[0]), tl1 = vget_low_s16(r[1]),
            tl2 = vget_low_s16(r[2]), tl3 = vget_low_s16(r[3]);
  int16x4_t tr0 = vget_high_s16(r[0]), tr1 = vget_high_s16(r[1]),
            tr2 = vget_high_s16(r[2]), tr3 = vget_high_s16(r[3]);
  int16x4_t bl0 = vget_low_s16(r[4]), bl1 = vget_low_s16(r[5]),
            bl2 = vget_low_s16(r[6]), bl3 = vget_low_s16(r[7]);
  int16x4_t br0 = vget_high_s16(r[4]), br1 = vget_high_s16(r[5]),
            br2 = vget_high_s16(r[6]), br3 = vget_high_s16(r[7]);
  transpose4x4_s16(tl0, tl1, tl2, tl3);
  transpose4x4_s16(tr0, tr1, tr2, tr3);
  transpose4x4_s16(bl0, bl1, bl2, bl3);
  transpose4x4_s16(br0, br1, br2, br3);
  r[0] = vcombine_s16(tl0, bl0);
  r[1] = vcombine_s16(tl1, bl1);
  r[2] = vcombine_s16(tl2, bl2);
  r[3] = vcombine_s16(tl3, bl3);
  r[4] = vcombine_s16(tr0, br0);
  r[5] = vcombine_s16(tr1, br1);
  r[6] = vcombine_s16(tr2, br2);
  r[7] = vcombine_s16(tr3, br3);
}

static inline int32x4_t mul181_round8(int32x4_t x) {
  uint32x4_t p = vaddq_u32(vmulq_n_u32(vreinterpretq_u32_s32(x), 181u), vdupq_n_u32(128u));
  return vshrq_n_s32(vreinterpretq_s32_u32(p), 8);
}

static inline void wmv2_idct_row_4(int16x4_t b0, int16x4_t b1, int16x4_t b2, int16x4_t b3,
                                   int16x4_t b4, int16x4_t b5, int16x4_t b6, int16x4_t b7,
                                   int16x4_t out[8]) {
  constexpr int16_t kW0 = 2048;
  constexpr int16_t kW1 = 2841;
  constexpr int16_t kW2 = 2676;
  constexpr int16_t kW3 = 2408;
  constexpr int16_t kW5 = 1609;
  constexpr int16_t kW6 = 1108;
  constexpr int16_t kW7 = 565;

  int32x4_t a1 = vmlal_n_s16(vmull_n_s16(b1, kW1), b7, kW7);
  int32x4_t a7 = vmlsl_n_s16(vmull_n_s16(b1, kW7), b7, kW1);
  int32x4_t a5 = vmlal_n_s16(vmull_n_s16(b5, kW5), b3, kW3);
  int32x4_t a3 = vmlsl_n_s16(vmull_n_s16(b5, kW3), b3, kW5);
  int32x4_t a2 = vmlal_n_s16(vmull_n_s16(b2, kW2), b6, kW6);
  int32x4_t a6 = vmlsl_n_s16(vmull_n_s16(b2, kW6), b6, kW2);
  int32x4_t a0 = vmlal_n_s16(vmull_n_s16(b0, kW0), b4, kW0);
  int32x4_t a4 = vmlsl_n_s16(vmull_n_s16(b0, kW0), b4, kW0);

  int32x4_t d15 = vsubq_s32(a1, a5);
  int32x4_t d73 = vsubq_s32(a7, a3);
  int32x4_t s1 = mul181_round8(vaddq_s32(d15, d73));
  int32x4_t s2 = mul181_round8(vsubq_s32(d15, d73));

  int32x4_t rnd = vdupq_n_s32(128);
  int32x4_t a0p2 = vaddq_s32(vaddq_s32(a0, a2), rnd);
  int32x4_t a0m2 = vaddq_s32(vsubq_s32(a0, a2), rnd);
  int32x4_t a4p6 = vaddq_s32(vaddq_s32(a4, a6), rnd);
  int32x4_t a4m6 = vaddq_s32(vsubq_s32(a4, a6), rnd);
  int32x4_t a1p5 = vaddq_s32(a1, a5);
  int32x4_t a7p3 = vaddq_s32(a7, a3);

  out[0] = vmovn_s32(vshrq_n_s32(vaddq_s32(a0p2, a1p5), 8));
  out[1] = vmovn_s32(vshrq_n_s32(vaddq_s32(a4p6, s1), 8));
  out[2] = vmovn_s32(vshrq_n_s32(vaddq_s32(a4m6, s2), 8));
  out[3] = vmovn_s32(vshrq_n_s32(vaddq_s32(a0m2, a7p3), 8));
  out[4] = vmovn_s32(vshrq_n_s32(vsubq_s32(a0m2, a7p3), 8));
  out[5] = vmovn_s32(vshrq_n_s32(vsubq_s32(a4m6, s2), 8));
  out[6] = vmovn_s32(vshrq_n_s32(vsubq_s32(a4p6, s1), 8));
  out[7] = vmovn_s32(vshrq_n_s32(vsubq_s32(a0p2, a1p5), 8));
}

static inline void wmv2_idct_col_4(int16x4_t b0, int16x4_t b1, int16x4_t b2, int16x4_t b3,
                                   int16x4_t b4, int16x4_t b5, int16x4_t b6, int16x4_t b7,
                                   int16x4_t out[8]) {
  constexpr int16_t kW0 = 2048;
  constexpr int16_t kW1 = 2841;
  constexpr int16_t kW2 = 2676;
  constexpr int16_t kW3 = 2408;
  constexpr int16_t kW5 = 1609;
  constexpr int16_t kW6 = 1108;
  constexpr int16_t kW7 = 565;

  int32x4_t c4 = vdupq_n_s32(4);
  int32x4_t a1 = vshrq_n_s32(vaddq_s32(vmlal_n_s16(vmull_n_s16(b1, kW1), b7, kW7), c4), 3);
  int32x4_t a7 = vshrq_n_s32(vaddq_s32(vmlsl_n_s16(vmull_n_s16(b1, kW7), b7, kW1), c4), 3);
  int32x4_t a5 = vshrq_n_s32(vaddq_s32(vmlal_n_s16(vmull_n_s16(b5, kW5), b3, kW3), c4), 3);
  int32x4_t a3 = vshrq_n_s32(vaddq_s32(vmlsl_n_s16(vmull_n_s16(b5, kW3), b3, kW5), c4), 3);
  int32x4_t a2 = vshrq_n_s32(vaddq_s32(vmlal_n_s16(vmull_n_s16(b2, kW2), b6, kW6), c4), 3);
  int32x4_t a6 = vshrq_n_s32(vaddq_s32(vmlsl_n_s16(vmull_n_s16(b2, kW6), b6, kW2), c4), 3);
  int32x4_t a0 = vshrq_n_s32(vmlal_n_s16(vmull_n_s16(b0, kW0), b4, kW0), 3);
  int32x4_t a4 = vshrq_n_s32(vmlsl_n_s16(vmull_n_s16(b0, kW0), b4, kW0), 3);

  int32x4_t d15 = vsubq_s32(a1, a5);
  int32x4_t d73 = vsubq_s32(a7, a3);
  int32x4_t s1 = mul181_round8(vaddq_s32(d15, d73));
  int32x4_t s2 = mul181_round8(vsubq_s32(d15, d73));

  int32x4_t rnd = vdupq_n_s32(1 << 13);
  int32x4_t a0p2 = vaddq_s32(vaddq_s32(a0, a2), rnd);
  int32x4_t a0m2 = vaddq_s32(vsubq_s32(a0, a2), rnd);
  int32x4_t a4p6 = vaddq_s32(vaddq_s32(a4, a6), rnd);
  int32x4_t a4m6 = vaddq_s32(vsubq_s32(a4, a6), rnd);
  int32x4_t a1p5 = vaddq_s32(a1, a5);
  int32x4_t a7p3 = vaddq_s32(a7, a3);

  out[0] = vmovn_s32(vshrq_n_s32(vaddq_s32(a0p2, a1p5), 14));
  out[1] = vmovn_s32(vshrq_n_s32(vaddq_s32(a4p6, s1), 14));
  out[2] = vmovn_s32(vshrq_n_s32(vaddq_s32(a4m6, s2), 14));
  out[3] = vmovn_s32(vshrq_n_s32(vaddq_s32(a0m2, a7p3), 14));
  out[4] = vmovn_s32(vshrq_n_s32(vsubq_s32(a0m2, a7p3), 14));
  out[5] = vmovn_s32(vshrq_n_s32(vsubq_s32(a4m6, s2), 14));
  out[6] = vmovn_s32(vshrq_n_s32(vsubq_s32(a4p6, s1), 14));
  out[7] = vmovn_s32(vshrq_n_s32(vsubq_s32(a0p2, a1p5), 14));
}

static inline void wmv2_idct_col_4_top4(int16x4_t b0, int16x4_t b1, int16x4_t b2, int16x4_t b3,
                                        int16x4_t out[8]) {
  constexpr int16_t kW0 = 2048;
  constexpr int16_t kW1 = 2841;
  constexpr int16_t kW2 = 2676;
  constexpr int16_t kW3 = 2408;
  constexpr int16_t kW5 = 1609;
  constexpr int16_t kW6 = 1108;
  constexpr int16_t kW7 = 565;

  int32x4_t c4 = vdupq_n_s32(4);
  int32x4_t a1 = vshrq_n_s32(vaddq_s32(vmull_n_s16(b1, kW1), c4), 3);
  int32x4_t a7 = vshrq_n_s32(vaddq_s32(vmull_n_s16(b1, kW7), c4), 3);
  int32x4_t a5 = vshrq_n_s32(vaddq_s32(vmull_n_s16(b3, kW3), c4), 3);
  int32x4_t a3 = vshrq_n_s32(vaddq_s32(vnegq_s32(vmull_n_s16(b3, kW5)), c4), 3);
  int32x4_t a2 = vshrq_n_s32(vaddq_s32(vmull_n_s16(b2, kW2), c4), 3);
  int32x4_t a6 = vshrq_n_s32(vaddq_s32(vmull_n_s16(b2, kW6), c4), 3);
  int32x4_t a0 = vshrq_n_s32(vmull_n_s16(b0, kW0), 3);

  int32x4_t d15 = vsubq_s32(a1, a5);
  int32x4_t d73 = vsubq_s32(a7, a3);
  int32x4_t s1 = mul181_round8(vaddq_s32(d15, d73));
  int32x4_t s2 = mul181_round8(vsubq_s32(d15, d73));

  int32x4_t rnd = vdupq_n_s32(1 << 13);
  int32x4_t a0p2 = vaddq_s32(vaddq_s32(a0, a2), rnd);
  int32x4_t a0m2 = vaddq_s32(vsubq_s32(a0, a2), rnd);
  int32x4_t a4p6 = vaddq_s32(vaddq_s32(a0, a6), rnd);
  int32x4_t a4m6 = vaddq_s32(vsubq_s32(a0, a6), rnd);
  int32x4_t a1p5 = vaddq_s32(a1, a5);
  int32x4_t a7p3 = vaddq_s32(a7, a3);

  out[0] = vmovn_s32(vshrq_n_s32(vaddq_s32(a0p2, a1p5), 14));
  out[1] = vmovn_s32(vshrq_n_s32(vaddq_s32(a4p6, s1), 14));
  out[2] = vmovn_s32(vshrq_n_s32(vaddq_s32(a4m6, s2), 14));
  out[3] = vmovn_s32(vshrq_n_s32(vaddq_s32(a0m2, a7p3), 14));
  out[4] = vmovn_s32(vshrq_n_s32(vsubq_s32(a0m2, a7p3), 14));
  out[5] = vmovn_s32(vshrq_n_s32(vsubq_s32(a4m6, s2), 14));
  out[6] = vmovn_s32(vshrq_n_s32(vsubq_s32(a4p6, s1), 14));
  out[7] = vmovn_s32(vshrq_n_s32(vsubq_s32(a0p2, a1p5), 14));
}

static inline bool is_zero_s16x8(int16x8_t v) {
  uint16x4_t u = vreinterpret_u16_s16(vorr_s16(vget_low_s16(v), vget_high_s16(v)));
  return vget_lane_u64(vreinterpret_u64_u16(u), 0) == 0;
}

template <bool Add>
static void wmv2_idct_neon(uint8_t* dest, ptrdiff_t line_size, int16_t* block) {
  int16x8_t r[8];
  for (int i = 0; i < 8; ++i) {
    r[i] = vld1q_s16(block + i * 8);
  }
  int16x8_t bot = vorrq_s16(vorrq_s16(r[4], r[5]), vorrq_s16(r[6], r[7]));
  bool bot_zero = is_zero_s16x8(bot);
  if (bot_zero) {
    int16x8_t top_ac = vorrq_s16(vorrq_s16(r[1], r[2]), r[3]);
    int16x8_t r0_ac = vsetq_lane_s16(0, r[0], 0);
    if (is_zero_s16x8(vorrq_s16(top_ac, r0_ac))) {
      // DC-only fast path: mathematically identical to full 2D WMV2 IDCT for all int16_t DC.
      int16_t dc = (int16_t)((block[0] + 4) >> 3);
      if (Add) {
        int16x8_t vdc = vdupq_n_s16(dc);
        for (int i = 0; i < 8; ++i) {
          int16x8_t cur = vreinterpretq_s16_u16(vmovl_u8(vld1_u8(dest)));
          vst1_u8(dest, vqmovun_s16(vqaddq_s16(cur, vdc)));
          dest += line_size;
        }
      } else {
        uint8_t v = dc < 0 ? 0 : (dc > 255 ? 255 : (uint8_t)dc);
        uint8x8_t vrow = vdup_n_u8(v);
        for (int i = 0; i < 8; ++i) {
          vst1_u8(dest, vrow);
          dest += line_size;
        }
      }
      return;
    }
  }

  transpose8x8_s16(r);
  int16x4_t lo[8], hi[8];
  wmv2_idct_row_4(vget_low_s16(r[0]), vget_low_s16(r[1]), vget_low_s16(r[2]), vget_low_s16(r[3]),
                  vget_low_s16(r[4]), vget_low_s16(r[5]), vget_low_s16(r[6]), vget_low_s16(r[7]),
                  lo);
  if (bot_zero) {
    int16x4_t z = vdup_n_s16(0);
    for (int i = 0; i < 8; ++i) {
      r[i] = vcombine_s16(lo[i], z);
    }
    transpose8x8_s16(r);
    wmv2_idct_col_4_top4(vget_low_s16(r[0]), vget_low_s16(r[1]), vget_low_s16(r[2]),
                         vget_low_s16(r[3]), lo);
    wmv2_idct_col_4_top4(vget_high_s16(r[0]), vget_high_s16(r[1]), vget_high_s16(r[2]),
                         vget_high_s16(r[3]), hi);
  } else {
    wmv2_idct_row_4(vget_high_s16(r[0]), vget_high_s16(r[1]), vget_high_s16(r[2]),
                    vget_high_s16(r[3]), vget_high_s16(r[4]), vget_high_s16(r[5]),
                    vget_high_s16(r[6]), vget_high_s16(r[7]), hi);
    for (int i = 0; i < 8; ++i) {
      r[i] = vcombine_s16(lo[i], hi[i]);
    }
    transpose8x8_s16(r);
    wmv2_idct_col_4(vget_low_s16(r[0]), vget_low_s16(r[1]), vget_low_s16(r[2]), vget_low_s16(r[3]),
                    vget_low_s16(r[4]), vget_low_s16(r[5]), vget_low_s16(r[6]), vget_low_s16(r[7]),
                    lo);
    wmv2_idct_col_4(vget_high_s16(r[0]), vget_high_s16(r[1]), vget_high_s16(r[2]),
                    vget_high_s16(r[3]), vget_high_s16(r[4]), vget_high_s16(r[5]),
                    vget_high_s16(r[6]), vget_high_s16(r[7]), hi);
  }
  for (int i = 0; i < 8; ++i) {
    int16x8_t row = vcombine_s16(lo[i], hi[i]);
    if (Add) {
      int16x8_t cur = vreinterpretq_s16_u16(vmovl_u8(vld1_u8(dest)));
      vst1_u8(dest, vqmovun_s16(vqaddq_s16(cur, row)));
    } else {
      vst1_u8(dest, vqmovun_s16(row));
    }
    dest += line_size;
  }
}

// ---- Bit-exact NEON WMV2 half-pel "mspel" 8x8 motion compensation ----
// Matches libavcodec/wmv2dec.c: lowpass (-1, 9, 9, -1)/16 with +8 rounding and clip, and
// ff_put_pixels8_l2_8 (rounding average) for the mc10/mc30/mc12/mc32 variants.

static inline uint8x8_t wmv2_lp(uint8x8_t a, uint8x8_t b, uint8x8_t c, uint8x8_t d) {
  int16x8_t sb = vreinterpretq_s16_u16(vmovl_u8(b));
  int16x8_t sc = vreinterpretq_s16_u16(vmovl_u8(c));
  int16x8_t sa = vreinterpretq_s16_u16(vmovl_u8(a));
  int16x8_t sd = vreinterpretq_s16_u16(vmovl_u8(d));
  int16x8_t acc = vmulq_n_s16(vaddq_s16(sb, sc), 9);
  acc = vsubq_s16(acc, vaddq_s16(sa, sd));
  acc = vaddq_s16(acc, vdupq_n_s16(8));
  return vqmovun_s16(vshrq_n_s16(acc, 4));
}

static inline uint8x8_t wmv2_h_row(const uint8_t* p) {
  uint8x16_t raw = vld1q_u8(p - 1);
  uint8x8_t lo = vget_low_u8(raw);
  uint8x8_t hi = vget_high_u8(raw);
  return wmv2_lp(lo, vext_u8(lo, hi, 1), vext_u8(lo, hi, 2), vext_u8(lo, hi, 3));
}

static inline void wmv2_v_lowpass8(uint8_t* dst, ptrdiff_t dst_stride, const uint8_t* src,
                                   ptrdiff_t src_stride) {
  uint8x8_t a = vld1_u8(src - src_stride);
  uint8x8_t b = vld1_u8(src);
  uint8x8_t c = vld1_u8(src + src_stride);
  const uint8_t* s = src + 2 * src_stride;
  for (int y = 0; y < 8; ++y) {
    uint8x8_t d = vld1_u8(s);
    vst1_u8(dst, wmv2_lp(a, b, c, d));
    a = b;
    b = c;
    c = d;
    dst += dst_stride;
    s += src_stride;
  }
}

static void wmv2_mspel_mc00(uint8_t* dst, const uint8_t* src, ptrdiff_t stride) {
  for (int y = 0; y < 8; ++y) {
    vst1_u8(dst, vld1_u8(src));
    dst += stride;
    src += stride;
  }
}

static void wmv2_mspel_mc10(uint8_t* dst, const uint8_t* src, ptrdiff_t stride) {
  for (int y = 0; y < 8; ++y) {
    uint8x16_t raw = vld1q_u8(src - 1);
    uint8x8_t lo = vget_low_u8(raw);
    uint8x8_t hi = vget_high_u8(raw);
    uint8x8_t b = vext_u8(lo, hi, 1);
    uint8x8_t h = wmv2_lp(lo, b, vext_u8(lo, hi, 2), vext_u8(lo, hi, 3));
    vst1_u8(dst, vrhadd_u8(b, h));
    dst += stride;
    src += stride;
  }
}

static void wmv2_mspel_mc20(uint8_t* dst, const uint8_t* src, ptrdiff_t stride) {
  for (int y = 0; y < 8; ++y) {
    vst1_u8(dst, wmv2_h_row(src));
    dst += stride;
    src += stride;
  }
}

static void wmv2_mspel_mc30(uint8_t* dst, const uint8_t* src, ptrdiff_t stride) {
  for (int y = 0; y < 8; ++y) {
    uint8x16_t raw = vld1q_u8(src - 1);
    uint8x8_t lo = vget_low_u8(raw);
    uint8x8_t hi = vget_high_u8(raw);
    uint8x8_t c = vext_u8(lo, hi, 2);
    uint8x8_t h = wmv2_lp(lo, vext_u8(lo, hi, 1), c, vext_u8(lo, hi, 3));
    vst1_u8(dst, vrhadd_u8(c, h));
    dst += stride;
    src += stride;
  }
}

static void wmv2_mspel_mc02(uint8_t* dst, const uint8_t* src, ptrdiff_t stride) {
  wmv2_v_lowpass8(dst, stride, src, stride);
}

template <int VOffset>
static inline void wmv2_h_and_v_row(const uint8_t* p, uint8x8_t* out_h, uint8x8_t* out_v) {
  uint8x16_t raw = vld1q_u8(p - 1);
  uint8x8_t lo = vget_low_u8(raw);
  uint8x8_t hi = vget_high_u8(raw);
  uint8x8_t b = vext_u8(lo, hi, 1);
  uint8x8_t c = vext_u8(lo, hi, 2);
  *out_h = wmv2_lp(lo, b, c, vext_u8(lo, hi, 3));
  *out_v = (VOffset == 0) ? b : c;
}

template <int VOffset>
static void wmv2_mspel_mc_h_v_avg(uint8_t* dst, const uint8_t* src, ptrdiff_t stride) {
  // Single-load fused register-only sliding window: 1 load per row (down from 5) & 0 stack.
  const uint8_t* s = src - stride;
  uint8x8_t ha, hb, hc, va, vb, vc;
  wmv2_h_and_v_row<VOffset>(s, &ha, &va);
  wmv2_h_and_v_row<VOffset>(s + stride, &hb, &vb);
  wmv2_h_and_v_row<VOffset>(s + 2 * stride, &hc, &vc);
  s += 3 * stride;
  for (int y = 0; y < 8; ++y) {
    uint8x8_t hd, vd;
    wmv2_h_and_v_row<VOffset>(s, &hd, &vd);
    uint8x8_t hv = wmv2_lp(ha, hb, hc, hd);
    uint8x8_t vv = wmv2_lp(va, vb, vc, vd);
    vst1_u8(dst, vrhadd_u8(vv, hv));
    ha = hb;
    hb = hc;
    hc = hd;
    va = vb;
    vb = vc;
    vc = vd;
    dst += stride;
    s += stride;
  }
}

static void wmv2_mspel_mc22(uint8_t* dst, const uint8_t* src, ptrdiff_t stride) {
  // Register-only sliding window: 1 load per row (down from 4) & zero stack buffer.
  const uint8_t* s = src - stride;
  uint8x8_t ha = wmv2_h_row(s);
  uint8x8_t hb = wmv2_h_row(s + stride);
  uint8x8_t hc = wmv2_h_row(s + 2 * stride);
  s += 3 * stride;
  for (int y = 0; y < 8; ++y) {
    uint8x8_t hd = wmv2_h_row(s);
    vst1_u8(dst, wmv2_lp(ha, hb, hc, hd));
    ha = hb;
    hb = hc;
    hc = hd;
    dst += stride;
    s += stride;
  }
}

}  // namespace

extern "C" int wmv2_neon_fill_mspel(wmv2_mspel_fn tab[8]) {
  if (!tab) {
    return 0;
  }
  tab[0] = wmv2_mspel_mc00;
  tab[1] = wmv2_mspel_mc10;
  tab[2] = wmv2_mspel_mc20;
  tab[3] = wmv2_mspel_mc30;
  tab[4] = wmv2_mspel_mc02;
  tab[5] = wmv2_mspel_mc_h_v_avg<0>;
  tab[6] = wmv2_mspel_mc22;
  tab[7] = wmv2_mspel_mc_h_v_avg<1>;
  return 1;
}

extern "C" int vc1_neon_fill_mspel_tables(vc1_mspel_mc_fn put16[16], vc1_mspel_mc_fn put8[16],
                                          vc1_mspel_mc_fn avg16[16], vc1_mspel_mc_fn avg8[16]) {
  put16[0] = mspel_mc00_16<false>;
#if defined(__aarch64__)
  put8[0] = mspel_mc00_8<false>;
#else
  (void)put8;
#endif
  avg16[0] = mspel_mc00_16<true>;
  avg8[0] = mspel_mc00_8<true>;

  ASSIGN_MSPEL_H(1);
  ASSIGN_MSPEL_H(2);
  ASSIGN_MSPEL_H(3);

  ASSIGN_MSPEL_V(1);
  ASSIGN_MSPEL_HV(1, 1);
  ASSIGN_MSPEL_HV(2, 1);
  ASSIGN_MSPEL_HV(3, 1);

  ASSIGN_MSPEL_V(2);
  ASSIGN_MSPEL_HV(1, 2);
  ASSIGN_MSPEL_HV(2, 2);
  ASSIGN_MSPEL_HV(3, 2);

  ASSIGN_MSPEL_V(3);
  ASSIGN_MSPEL_HV(1, 3);
  ASSIGN_MSPEL_HV(2, 3);
  ASSIGN_MSPEL_HV(3, 3);
  return 1;
}

static inline void vc1_s_overlap_8_neon(int16x8_t a, int16x8_t b, int16x8_t c, int16x8_t d,
                                        int16x8_t rnd1, int16x8_t rnd2,
                                        int16x8_t* oa, int16x8_t* ob,
                                        int16x8_t* oc, int16x8_t* od) {
  int32x4_t a_lo = vmovl_s16(vget_low_s16(a));
  int32x4_t a_hi = vmovl_s16(vget_high_s16(a));
  int32x4_t b_lo = vmovl_s16(vget_low_s16(b));
  int32x4_t b_hi = vmovl_s16(vget_high_s16(b));
  int32x4_t c_lo = vmovl_s16(vget_low_s16(c));
  int32x4_t c_hi = vmovl_s16(vget_high_s16(c));
  int32x4_t d_lo = vmovl_s16(vget_low_s16(d));
  int32x4_t d_hi = vmovl_s16(vget_high_s16(d));
  int32x4_t r1_lo = vmovl_s16(vget_low_s16(rnd1));
  int32x4_t r1_hi = vmovl_s16(vget_high_s16(rnd1));
  int32x4_t r2_lo = vmovl_s16(vget_low_s16(rnd2));
  int32x4_t r2_hi = vmovl_s16(vget_high_s16(rnd2));

  int32x4_t d1_lo = vsubq_s32(a_lo, d_lo);
  int32x4_t d1_hi = vsubq_s32(a_hi, d_hi);
  int32x4_t d2_lo = vaddq_s32(d1_lo, vsubq_s32(b_lo, c_lo));
  int32x4_t d2_hi = vaddq_s32(d1_hi, vsubq_s32(b_hi, c_hi));

  int32x4_t na_lo = vaddq_s32(vsubq_s32(vshlq_n_s32(a_lo, 3), d1_lo), r1_lo);
  int32x4_t na_hi = vaddq_s32(vsubq_s32(vshlq_n_s32(a_hi, 3), d1_hi), r1_hi);
  int32x4_t nb_lo = vaddq_s32(vsubq_s32(vshlq_n_s32(b_lo, 3), d2_lo), r2_lo);
  int32x4_t nb_hi = vaddq_s32(vsubq_s32(vshlq_n_s32(b_hi, 3), d2_hi), r2_hi);
  int32x4_t nc_lo = vaddq_s32(vaddq_s32(vshlq_n_s32(c_lo, 3), d2_lo), r1_lo);
  int32x4_t nc_hi = vaddq_s32(vaddq_s32(vshlq_n_s32(c_hi, 3), d2_hi), r1_hi);
  int32x4_t nd_lo = vaddq_s32(vaddq_s32(vshlq_n_s32(d_lo, 3), d1_lo), r2_lo);
  int32x4_t nd_hi = vaddq_s32(vaddq_s32(vshlq_n_s32(d_hi, 3), d1_hi), r2_hi);

  *oa = vcombine_s16(vshrn_n_s32(na_lo, 3), vshrn_n_s32(na_hi, 3));
  *ob = vcombine_s16(vshrn_n_s32(nb_lo, 3), vshrn_n_s32(nb_hi, 3));
  *oc = vcombine_s16(vshrn_n_s32(nc_lo, 3), vshrn_n_s32(nc_hi, 3));
  *od = vcombine_s16(vshrn_n_s32(nd_lo, 3), vshrn_n_s32(nd_hi, 3));
}

static void vc1_v_overlap_neon(uint8_t* src, ptrdiff_t stride) {
  static const int16_t kR1[8] = {4, 3, 4, 3, 4, 3, 4, 3};
  static const int16_t kR2[8] = {3, 4, 3, 4, 3, 4, 3, 4};
  int16x8_t a = vreinterpretq_s16_u16(vmovl_u8(vld1_u8(src - 2 * stride)));
  int16x8_t b = vreinterpretq_s16_u16(vmovl_u8(vld1_u8(src - stride)));
  int16x8_t c = vreinterpretq_s16_u16(vmovl_u8(vld1_u8(src)));
  int16x8_t d = vreinterpretq_s16_u16(vmovl_u8(vld1_u8(src + stride)));
  int16x8_t ad = vsubq_s16(a, d);
  int16x8_t d1 = vshrq_n_s16(vaddq_s16(ad, vld1q_s16(kR1)), 3);
  int16x8_t d2 = vshrq_n_s16(vaddq_s16(vaddq_s16(ad, vsubq_s16(b, c)), vld1q_s16(kR2)), 3);
  vst1_u8(src - 2 * stride, vqmovun_s16(vsubq_s16(a, d1)));
  vst1_u8(src - stride, vqmovun_s16(vsubq_s16(b, d2)));
  vst1_u8(src, vqmovun_s16(vaddq_s16(c, d2)));
  vst1_u8(src + stride, vqmovun_s16(vaddq_s16(d, d1)));
}

static void vc1_h_overlap_neon(uint8_t* src, ptrdiff_t stride) {
  static const int16_t kR1[8] = {4, 3, 4, 3, 4, 3, 4, 3};
  static const int16_t kR2[8] = {3, 4, 3, 4, 3, 4, 3, 4};
  uint8_t tmp[4][8];
  for (int i = 0; i < 8; ++i) {
    const uint8_t* p = src + i * stride - 2;
    tmp[0][i] = p[0];
    tmp[1][i] = p[1];
    tmp[2][i] = p[2];
    tmp[3][i] = p[3];
  }
  int16x8_t a = vreinterpretq_s16_u16(vmovl_u8(vld1_u8(tmp[0])));
  int16x8_t b = vreinterpretq_s16_u16(vmovl_u8(vld1_u8(tmp[1])));
  int16x8_t c = vreinterpretq_s16_u16(vmovl_u8(vld1_u8(tmp[2])));
  int16x8_t d = vreinterpretq_s16_u16(vmovl_u8(vld1_u8(tmp[3])));
  int16x8_t ad = vsubq_s16(a, d);
  int16x8_t d1 = vshrq_n_s16(vaddq_s16(ad, vld1q_s16(kR1)), 3);
  int16x8_t d2 = vshrq_n_s16(vaddq_s16(vaddq_s16(ad, vsubq_s16(b, c)), vld1q_s16(kR2)), 3);
  vst1_u8(tmp[0], vqmovun_s16(vsubq_s16(a, d1)));
  vst1_u8(tmp[1], vqmovun_s16(vsubq_s16(b, d2)));
  vst1_u8(tmp[2], vqmovun_s16(vaddq_s16(c, d2)));
  vst1_u8(tmp[3], vqmovun_s16(vaddq_s16(d, d1)));
  for (int i = 0; i < 8; ++i) {
    uint8_t* p = src + i * stride - 2;
    p[0] = tmp[0][i];
    p[1] = tmp[1][i];
    p[2] = tmp[2][i];
    p[3] = tmp[3][i];
  }
}

static void vc1_v_s_overlap_neon(int16_t* top, int16_t* bottom) {
  static const int16_t kR1[8] = {4, 3, 4, 3, 4, 3, 4, 3};
  static const int16_t kR2[8] = {3, 4, 3, 4, 3, 4, 3, 4};
  int16x8_t oa, ob, oc, od;
  vc1_s_overlap_8_neon(vld1q_s16(top + 48), vld1q_s16(top + 56),
                       vld1q_s16(bottom + 0), vld1q_s16(bottom + 8),
                       vld1q_s16(kR1), vld1q_s16(kR2), &oa, &ob, &oc, &od);
  vst1q_s16(top + 48, oa);
  vst1q_s16(top + 56, ob);
  vst1q_s16(bottom + 0, oc);
  vst1q_s16(bottom + 8, od);
}

static void vc1_h_s_overlap_neon(int16_t* left, int16_t* right, ptrdiff_t left_stride,
                                 ptrdiff_t right_stride, int flags) {
  static const int16_t kAlt43[8] = {4, 3, 4, 3, 4, 3, 4, 3};
  static const int16_t kAlt34[8] = {3, 4, 3, 4, 3, 4, 3, 4};
  int16_t va[8], vb[8], vc[8], vd[8];
  for (int i = 0; i < 8; ++i) {
    const int16_t* l = left + i * left_stride;
    const int16_t* r = right + i * right_stride;
    va[i] = l[6];
    vb[i] = l[7];
    vc[i] = r[0];
    vd[i] = r[1];
  }
  int16x8_t rnd1, rnd2;
  if (flags & 1) {
    rnd1 = vld1q_s16((flags & 2) ? kAlt34 : kAlt43);
    rnd2 = vld1q_s16((flags & 2) ? kAlt43 : kAlt34);
  } else {
    int16_t r1 = (flags & 2) ? 3 : 4;
    rnd1 = vdupq_n_s16(r1);
    rnd2 = vdupq_n_s16(7 - r1);
  }
  int16x8_t oa, ob, oc, od;
  vc1_s_overlap_8_neon(vld1q_s16(va), vld1q_s16(vb), vld1q_s16(vc), vld1q_s16(vd),
                       rnd1, rnd2, &oa, &ob, &oc, &od);
  vst1q_s16(va, oa);
  vst1q_s16(vb, ob);
  vst1q_s16(vc, oc);
  vst1q_s16(vd, od);
  for (int i = 0; i < 8; ++i) {
    int16_t* l = left + i * left_stride;
    int16_t* r = right + i * right_stride;
    l[6] = va[i];
    l[7] = vb[i];
    r[0] = vc[i];
    r[1] = vd[i];
  }
}

static vc1_loop_filter_fn g_orig_v_lf16 = nullptr;
static vc1_loop_filter_fn g_orig_v_lf8 = nullptr;
static vc1_loop_filter_fn g_orig_v_lf4 = nullptr;
static vc1_loop_filter_fn g_orig_h_lf16 = nullptr;
static vc1_loop_filter_fn g_orig_h_lf8 = nullptr;
static vc1_loop_filter_fn g_orig_h_lf4 = nullptr;

// Exact VC-1 Spec 8.6 filt3 predicate on pixel #2: returns 1 IF AND ONLY IF pixel #2
// triggers filtering of its 4-pixel segment (|P4 - P5| >= 2, 1 <= |a0| < pq, AND
// a1 < |a0| || a2 < |a0|). Eliminates 100% of zero-work segments before any NEON/transpose!
static inline unsigned vc1_seg_active_full(int p1, int p2, int p3, int p4,
                                           int p5, int p6, int p7, int p8, int pq) {
  int diff = p4 - p5;
  if ((unsigned)(diff + 1) <= 2u) {
    return 0;
  }
  int a0 = (2 * (p3 - p6) - 5 * diff + 4) >> 3;
  int abs_a0 = a0 < 0 ? -a0 : a0;
  if ((unsigned)(abs_a0 - 1) >= (unsigned)(pq - 1)) {
    return 0;
  }
  int a1 = (2 * (p1 - p4) - 5 * (p2 - p3) + 4) >> 3;
  if (a1 < 0) a1 = -a1;
  if (a1 < abs_a0) {
    return 1;
  }
  int a2 = (2 * (p5 - p8) - 5 * (p6 - p7) + 4) >> 3;
  if (a2 < 0) a2 = -a2;
  return a2 < abs_a0 ? 1u : 0u;
}

static inline unsigned vc1_v_seg_active(const uint8_t* p, ptrdiff_t stride, int pq) {
  int p4 = p[-stride];
  int p5 = p[0];
  int diff = p4 - p5;
  if ((unsigned)(diff + 1) <= 2u) {
    return 0;
  }
  int p3 = p[-2 * stride];
  int p6 = p[stride];
  int a0 = (2 * (p3 - p6) - 5 * diff + 4) >> 3;
  int abs_a0 = a0 < 0 ? -a0 : a0;
  if ((unsigned)(abs_a0 - 1) >= (unsigned)(pq - 1)) {
    return 0;
  }
  int a1 = (2 * (p[-4 * stride] - p4) - 5 * (p[-3 * stride] - p3) + 4) >> 3;
  if (a1 < 0) a1 = -a1;
  if (a1 < abs_a0) {
    return 1;
  }
  int a2 = (2 * (p5 - p[3 * stride]) - 5 * (p6 - p[2 * stride]) + 4) >> 3;
  if (a2 < 0) a2 = -a2;
  return a2 < abs_a0 ? 1u : 0u;
}

static inline unsigned vc1_h_seg_active(const uint8_t* p, int pq) {
  return vc1_seg_active_full(p[-4], p[-3], p[-2], p[-1], p[0], p[1], p[2], p[3], pq);
}

static void vc1_v_loop_filter16_fast_neon(uint8_t* src, ptrdiff_t stride, int pq) {
  if (pq <= 1) {
    return;
  }
  unsigned m = vc1_v_seg_active(src + 2, stride, pq) |
               (vc1_v_seg_active(src + 6, stride, pq) << 1) |
               (vc1_v_seg_active(src + 10, stride, pq) << 2) |
               (vc1_v_seg_active(src + 14, stride, pq) << 3);
  if (m == 0) {
    return;
  }
  switch (m) {
    case 1: g_orig_v_lf4(src, stride, pq); break;
    case 2: g_orig_v_lf4(src + 4, stride, pq); break;
    case 3: g_orig_v_lf8(src, stride, pq); break;
    case 4: g_orig_v_lf4(src + 8, stride, pq); break;
    case 5: g_orig_v_lf4(src, stride, pq); g_orig_v_lf4(src + 8, stride, pq); break;
    case 6: g_orig_v_lf4(src + 4, stride, pq); g_orig_v_lf4(src + 8, stride, pq); break;
    case 8: g_orig_v_lf4(src + 12, stride, pq); break;
    case 9: g_orig_v_lf4(src, stride, pq); g_orig_v_lf4(src + 12, stride, pq); break;
    case 10: g_orig_v_lf4(src + 4, stride, pq); g_orig_v_lf4(src + 12, stride, pq); break;
    case 12: g_orig_v_lf8(src + 8, stride, pq); break;
    default: g_orig_v_lf16(src, stride, pq); break;
  }
}

static void vc1_v_loop_filter8_fast_neon(uint8_t* src, ptrdiff_t stride, int pq) {
  if (pq <= 1) {
    return;
  }
  unsigned m = vc1_v_seg_active(src + 2, stride, pq) |
               (vc1_v_seg_active(src + 6, stride, pq) << 1);
  if (m == 0) {
    return;
  }
  if (m == 1) {
    g_orig_v_lf4(src, stride, pq);
  } else if (m == 2) {
    g_orig_v_lf4(src + 4, stride, pq);
  } else {
    g_orig_v_lf8(src, stride, pq);
  }
}

static void vc1_v_loop_filter4_fast_neon(uint8_t* src, ptrdiff_t stride, int pq) {
  if (pq <= 1 || !vc1_v_seg_active(src + 2, stride, pq)) {
    return;
  }
  g_orig_v_lf4(src, stride, pq);
}

static void vc1_h_loop_filter16_fast_neon(uint8_t* src, ptrdiff_t stride, int pq) {
  if (pq <= 1) {
    return;
  }
  unsigned m = vc1_h_seg_active(src + 2 * stride, pq) |
               (vc1_h_seg_active(src + 6 * stride, pq) << 1) |
               (vc1_h_seg_active(src + 10 * stride, pq) << 2) |
               (vc1_h_seg_active(src + 14 * stride, pq) << 3);
  if (m == 0) {
    return;
  }
  switch (m) {
    case 1: g_orig_h_lf4(src, stride, pq); break;
    case 2: g_orig_h_lf4(src + 4 * stride, stride, pq); break;
    case 3: g_orig_h_lf8(src, stride, pq); break;
    case 4: g_orig_h_lf4(src + 8 * stride, stride, pq); break;
    case 5: g_orig_h_lf4(src, stride, pq); g_orig_h_lf4(src + 8 * stride, stride, pq); break;
    case 6: g_orig_h_lf4(src + 4 * stride, stride, pq); g_orig_h_lf4(src + 8 * stride, stride, pq); break;
    case 8: g_orig_h_lf4(src + 12 * stride, stride, pq); break;
    case 9: g_orig_h_lf4(src, stride, pq); g_orig_h_lf4(src + 12 * stride, stride, pq); break;
    case 10: g_orig_h_lf4(src + 4 * stride, stride, pq); g_orig_h_lf4(src + 12 * stride, stride, pq); break;
    case 12: g_orig_h_lf8(src + 8 * stride, stride, pq); break;
    default: g_orig_h_lf16(src, stride, pq); break;
  }
}

static void vc1_h_loop_filter8_fast_neon(uint8_t* src, ptrdiff_t stride, int pq) {
  if (pq <= 1) {
    return;
  }
  unsigned m = vc1_h_seg_active(src + 2 * stride, pq) |
               (vc1_h_seg_active(src + 6 * stride, pq) << 1);
  if (m == 0) {
    return;
  }
  if (m == 1) {
    g_orig_h_lf4(src, stride, pq);
  } else if (m == 2) {
    g_orig_h_lf4(src + 4 * stride, stride, pq);
  } else {
    g_orig_h_lf8(src, stride, pq);
  }
}

static void vc1_h_loop_filter4_fast_neon(uint8_t* src, ptrdiff_t stride, int pq) {
  if (pq <= 1 || !vc1_h_seg_active(src + 2 * stride, pq)) {
    return;
  }
  g_orig_h_lf4(src, stride, pq);
}

extern "C" int vc1_neon_wrap_loop_filters(vc1_loop_filter_fn* v16, vc1_loop_filter_fn* v8,
                                          vc1_loop_filter_fn* v4, vc1_loop_filter_fn* h16,
                                          vc1_loop_filter_fn* h8, vc1_loop_filter_fn* h4) {
  if (!v16 || !v8 || !v4 || !h16 || !h8 || !h4 ||
      !*v16 || !*v8 || !*v4 || !*h16 || !*h8 || !*h4) {
    return 0;
  }
  if (*v16 != vc1_v_loop_filter16_fast_neon) {
    g_orig_v_lf16 = *v16;
    *v16 = vc1_v_loop_filter16_fast_neon;
  }
  if (*v8 != vc1_v_loop_filter8_fast_neon) {
    g_orig_v_lf8 = *v8;
    *v8 = vc1_v_loop_filter8_fast_neon;
  }
  if (*v4 != vc1_v_loop_filter4_fast_neon) {
    g_orig_v_lf4 = *v4;
    *v4 = vc1_v_loop_filter4_fast_neon;
  }
  if (*h16 != vc1_h_loop_filter16_fast_neon) {
    g_orig_h_lf16 = *h16;
    *h16 = vc1_h_loop_filter16_fast_neon;
  }
  if (*h8 != vc1_h_loop_filter8_fast_neon) {
    g_orig_h_lf8 = *h8;
    *h8 = vc1_h_loop_filter8_fast_neon;
  }
  if (*h4 != vc1_h_loop_filter4_fast_neon) {
    g_orig_h_lf4 = *h4;
    *h4 = vc1_h_loop_filter4_fast_neon;
  }
  return 1;
}

extern "C" int vc1_neon_fill_overlap(vc1_overlap_fn* out_v_overlap, vc1_overlap_fn* out_h_overlap,
                                     vc1_v_s_overlap_fn* out_v_s_overlap,
                                     vc1_h_s_overlap_fn* out_h_s_overlap) {
  if (!out_v_overlap || !out_h_overlap || !out_v_s_overlap || !out_h_s_overlap) {
    return 0;
  }
  *out_v_overlap = vc1_v_overlap_neon;
  *out_h_overlap = vc1_h_overlap_neon;
  *out_v_s_overlap = vc1_v_s_overlap_neon;
  *out_h_s_overlap = vc1_h_s_overlap_neon;
  return 1;
}

extern "C" int wmv2_neon_fill_idct(wmv2_idct_fn* out_idct_put, wmv2_idct_fn* out_idct_add) {
  if (!out_idct_put || !out_idct_add) {
    return 0;
  }
  *out_idct_put = wmv2_idct_neon<false>;
  *out_idct_add = wmv2_idct_neon<true>;
  return 1;
}

#else

extern "C" int wmv2_neon_fill_mspel(wmv2_mspel_fn tab[8]) {
  (void)tab;
  return 0;
}

extern "C" int vc1_neon_fill_mspel_tables(vc1_mspel_mc_fn put16[16], vc1_mspel_mc_fn put8[16],
                                          vc1_mspel_mc_fn avg16[16], vc1_mspel_mc_fn avg8[16]) {
  (void)put16;
  (void)put8;
  (void)avg16;
  (void)avg8;
  return 0;
}

extern "C" int vc1_neon_wrap_loop_filters(vc1_loop_filter_fn* v16, vc1_loop_filter_fn* v8,
                                          vc1_loop_filter_fn* v4, vc1_loop_filter_fn* h16,
                                          vc1_loop_filter_fn* h8, vc1_loop_filter_fn* h4) {
  (void)v16;
  (void)v8;
  (void)v4;
  (void)h16;
  (void)h8;
  (void)h4;
  return 0;
}

extern "C" int vc1_neon_fill_overlap(vc1_overlap_fn* out_v_overlap, vc1_overlap_fn* out_h_overlap,
                                     vc1_v_s_overlap_fn* out_v_s_overlap,
                                     vc1_h_s_overlap_fn* out_h_s_overlap) {
  (void)out_v_overlap;
  (void)out_h_overlap;
  (void)out_v_s_overlap;
  (void)out_h_s_overlap;
  return 0;
}

extern "C" int wmv2_neon_fill_idct(wmv2_idct_fn* out_idct_put, wmv2_idct_fn* out_idct_add) {
  (void)out_idct_put;
  (void)out_idct_add;
  return 0;
}

#endif
