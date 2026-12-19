#include "ffmpeg_vc1_pool.h"
#include "ffmpeg_vc1_neon.h"

#include <android/log.h>
#include <stdlib.h>
#include <string.h>

#include <libavcodec/avcodec.h>
#include <libavcodec/mpegpicture.h>
#include <libavcodec/mpegvideodec.h>
#include <libavcodec/vc1.h>
#include <libavcodec/msmpeg4dec.h>
#include <libavcodec/intrax8.h>
#include <libavcodec/qpeldsp.h>
#include <libavutil/cpu.h>
#include <stddef.h>

int vc1_frame_is_progressive_b(AVCodecContext* main_ctx, const uint8_t* data, int size);
int vc1_sync_worker(AVCodecContext* dst, AVCodecContext* src);
int read_bit(const uint8_t* data, int size, int* bit) {
  int index = *bit;
  if (index < 0 || index / 8 >= size) {
    return 0;
  }
  int value = (data[index / 8] >> (7 - (index & 7))) & 1;
  *bit = index + 1;
  return value;
}

int read_unary(const uint8_t* data, int size, int* bit, int max_ones) {
  int count = 0;
  while (count < max_ones && read_bit(data, size, bit) != 0) {
    count++;
  }
  if (count < max_ones) {
    // The terminating zero is consumed by the loop condition via read_bit.
  }
  return count;
}

void unescape_prefix(const uint8_t* src, int src_size, uint8_t* dst, int dst_size, int* out_size) {
  int o = 0;
  int zeros = 0;
  for (int i = 0; i < src_size && o < dst_size; ++i) {
    if (zeros >= 2 && src[i] == 0x03) {
      zeros = 0;
      continue;
    }
    dst[o++] = src[i];
    zeros = src[i] == 0 ? zeros + 1 : 0;
  }
  *out_size = o;
}

const uint8_t* find_frame_payload(const uint8_t* data, int size, int* payload_size) {
  for (int i = 0; i + 4 < size; ++i) {
    if (data[i] == 0x00 && data[i + 1] == 0x00 && data[i + 2] == 0x01 && data[i + 3] == 0x0D) {
      *payload_size = size - (i + 4);
      return data + i + 4;
    }
  }
  *payload_size = 0;
  return NULL;
}

int vc1_frame_is_progressive_b(AVCodecContext* main_ctx, const uint8_t* data, int size) {
  VC1Context* vc1 = (VC1Context*)main_ctx->priv_data;
  if (!vc1 || !vc1->s.context_initialized || vc1->profile != PROFILE_ADVANCED) {
    return 0;
  }
  int payload_size = 0;
  const uint8_t* payload = find_frame_payload(data, size, &payload_size);
  if (!payload || payload_size <= 0) {
    static int marker_logged = 0;
    if (!marker_logged && size > 0) {
      marker_logged = 1;
      __android_log_print(ANDROID_LOG_INFO, "ffmpeg_jni",
                          "VC-1 no frame marker profile=%d interlace=%d size=%d b0=%02x",
                          vc1->profile, vc1->interlace, size, data[0]);
    }
    return 0;
  }
  uint8_t raw[16];
  int raw_size = 0;
  unescape_prefix(payload, payload_size, raw, (int)sizeof(raw), &raw_size);
  if (raw_size <= 0) {
    return 0;
  }
  int bit = 0;
  // Sequence interlace means the frame starts with FCM. 0 is still progressive.
  if (vc1->interlace) {
    if (read_bit(raw, raw_size, &bit)) {
      int fcm = read_bit(raw, raw_size, &bit) + 1;
      static int ilace_logged = 0;
      if (!ilace_logged) {
        ilace_logged = 1;
        __android_log_print(ANDROID_LOG_INFO, "ffmpeg_jni",
                            "VC-1 interlaced frame fcm=%d, left on the main core", fcm);
      }
      return 0;
    }
  }
  int unary = read_unary(raw, raw_size, &bit, 4);
  // ffmpeg: 1 = B, 3 = BI. Both are non-reference.
  return unary == 1 || unary == 3;
}

typedef struct KeptPointers {
  IntraX8Context x8;
  H264ChromaContext h264chroma;
  VC1DSPContext vc1dsp;
  int* ttblk_base;
  int* ttblk;
  uint8_t* mb_type_base;
  uint8_t* mb_type;
  uint8_t* mv_type_mb_plane;
  uint8_t* direct_mb_plane;
  uint8_t* forward_mb_plane;
  uint8_t* acpred_plane;
  uint8_t* over_flags_plane;
  uint8_t* fieldtx_plane;
  uint8_t* blk_mv_type_base;
  uint8_t* blk_mv_type;
  uint8_t* mv_f_base;
  uint8_t* mv_f[2];
  uint8_t* mv_f_next_base;
  uint8_t* mv_f_next[2];
  int16_t (*block)[6][64];
  uint32_t* cbp_base;
  uint32_t* cbp;
  uint8_t* is_intra_base;
  uint8_t* is_intra;
  int16_t (*luma_mv_base)[2];
  int16_t (*luma_mv)[2];
  AVFrame* sprite_output_frame;
  uint8_t* sr_rows[2][2];
} KeptPointers;

void save_pointers(VC1Context* v, KeptPointers* keep) {
  memcpy(&keep->x8, &v->x8, sizeof(keep->x8));
  memcpy(&keep->h264chroma, &v->h264chroma, sizeof(keep->h264chroma));
  memcpy(&keep->vc1dsp, &v->vc1dsp, sizeof(keep->vc1dsp));
  keep->ttblk_base = v->ttblk_base;
  keep->ttblk = v->ttblk;
  keep->mb_type_base = v->mb_type_base;
  keep->mb_type = v->mb_type;
  keep->mv_type_mb_plane = v->mv_type_mb_plane;
  keep->direct_mb_plane = v->direct_mb_plane;
  keep->forward_mb_plane = v->forward_mb_plane;
  keep->acpred_plane = v->acpred_plane;
  keep->over_flags_plane = v->over_flags_plane;
  keep->fieldtx_plane = v->fieldtx_plane;
  keep->blk_mv_type_base = v->blk_mv_type_base;
  keep->blk_mv_type = v->blk_mv_type;
  keep->mv_f_base = v->mv_f_base;
  memcpy(keep->mv_f, v->mv_f, sizeof(keep->mv_f));
  keep->mv_f_next_base = v->mv_f_next_base;
  memcpy(keep->mv_f_next, v->mv_f_next, sizeof(keep->mv_f_next));
  keep->block = v->block;
  keep->cbp_base = v->cbp_base;
  keep->cbp = v->cbp;
  keep->is_intra_base = v->is_intra_base;
  keep->is_intra = v->is_intra;
  keep->luma_mv_base = v->luma_mv_base;
  keep->luma_mv = v->luma_mv;
  keep->sprite_output_frame = v->sprite_output_frame;
  memcpy(keep->sr_rows, v->sr_rows, sizeof(keep->sr_rows));
}

void restore_pointers(VC1Context* v, const KeptPointers* keep) {
  memcpy(&v->x8, &keep->x8, sizeof(v->x8));
  memcpy(&v->h264chroma, &keep->h264chroma, sizeof(v->h264chroma));
  memcpy(&v->vc1dsp, &keep->vc1dsp, sizeof(v->vc1dsp));
  v->ttblk_base = keep->ttblk_base;
  v->ttblk = keep->ttblk;
  v->mb_type_base = keep->mb_type_base;
  v->mb_type = keep->mb_type;
  v->mv_type_mb_plane = keep->mv_type_mb_plane;
  v->direct_mb_plane = keep->direct_mb_plane;
  v->forward_mb_plane = keep->forward_mb_plane;
  v->acpred_plane = keep->acpred_plane;
  v->over_flags_plane = keep->over_flags_plane;
  v->fieldtx_plane = keep->fieldtx_plane;
  v->blk_mv_type_base = keep->blk_mv_type_base;
  v->blk_mv_type = keep->blk_mv_type;
  v->mv_f_base = keep->mv_f_base;
  memcpy(v->mv_f, keep->mv_f, sizeof(v->mv_f));
  v->mv_f_next_base = keep->mv_f_next_base;
  memcpy(v->mv_f_next, keep->mv_f_next, sizeof(v->mv_f_next));
  v->block = keep->block;
  v->cbp_base = keep->cbp_base;
  v->cbp = keep->cbp;
  v->is_intra_base = keep->is_intra_base;
  v->is_intra = keep->is_intra;
  v->luma_mv_base = keep->luma_mv_base;
  v->luma_mv = keep->luma_mv;
  v->sprite_output_frame = keep->sprite_output_frame;
  memcpy(v->sr_rows, keep->sr_rows, sizeof(v->sr_rows));
}

void rebase_lookup_tables(VC1Context* dst, const VC1Context* src) {
  if (dst->curr_luty == src->last_luty) {
    dst->curr_luty = dst->last_luty;
  } else if (dst->curr_luty == src->next_luty) {
    dst->curr_luty = dst->next_luty;
  } else if (dst->curr_luty == src->aux_luty) {
    dst->curr_luty = dst->aux_luty;
  }
  if (dst->curr_lutuv == src->last_lutuv) {
    dst->curr_lutuv = dst->last_lutuv;
  } else if (dst->curr_lutuv == src->next_lutuv) {
    dst->curr_lutuv = dst->next_lutuv;
  } else if (dst->curr_lutuv == src->aux_lutuv) {
    dst->curr_lutuv = dst->aux_lutuv;
  }
  if (dst->curr_use_ic == &src->last_use_ic) {
    dst->curr_use_ic = &dst->last_use_ic;
  } else if (dst->curr_use_ic == &src->next_use_ic) {
    dst->curr_use_ic = &dst->next_use_ic;
  } else if (dst->curr_use_ic == &src->aux_use_ic) {
    dst->curr_use_ic = &dst->aux_use_ic;
  }
}

int vc1_sync_worker(AVCodecContext* dst, AVCodecContext* src) {
  VC1Context* dst_vc1 = (VC1Context*)dst->priv_data;
  VC1Context* src_vc1 = (VC1Context*)src->priv_data;
  if (!src_vc1->s.context_initialized) {
    return -1;
  }
  if (!dst_vc1->s.context_initialized) {
    dst->coded_width = src->coded_width;
    dst->coded_height = src->coded_height;
    dst->width = src->width;
    dst->height = src->height;
    if (ff_vc1_decode_init(dst) < 0) {
      return -1;
    }
    vc1_install_aarch64_neon_dsp(dst);
  }
  dst->skip_loop_filter = src->skip_loop_filter;
  dst->skip_idct = src->skip_idct;
  KeptPointers keep;
  save_pointers(dst_vc1, &keep);
  int ret = ff_mpeg_update_thread_context(dst, src);
  if (ret < 0) {
    return ret;
  }
  dst_vc1->s.h_edge_pos = src_vc1->s.h_edge_pos;
  dst_vc1->s.v_edge_pos = src_vc1->s.v_edge_pos;
  memcpy((char*)dst_vc1 + sizeof(MpegEncContext), (char*)src_vc1 + sizeof(MpegEncContext),
         sizeof(VC1Context) - sizeof(MpegEncContext));
  restore_pointers(dst_vc1, &keep);
  rebase_lookup_tables(dst_vc1, src_vc1);
  return 0;
}

typedef struct Vc1TailSnapshot {
  MPVWorkPicture last_pic;
  uint8_t last_luty[2][256];
  uint8_t last_lutuv[2][256];
  int last_use_ic;
  int has_last_pic;
  MPVWorkPicture next_pic;
  uint8_t next_luty[2][256];
  uint8_t next_lutuv[2][256];
  int next_use_ic;
  int has_pic;
  int refdist;
  int p_frame_skipped;
  int rnd;
  int fcm;
  // Saved codec dimensions and VC-1 sequence/entrypoint parameters for self-contained
  // Open-GOP leading B-frame decode without referencing any live worker context.
  int coded_width;
  int coded_height;
  int width;
  int height;
  int h_edge_pos;
  int v_edge_pos;
  int linesize;
  int uvlinesize;
  int quarter_sample;
  int low_delay;
  int profile;
  int interlace;
  int loop_filter;
  int fastuvmc;
  int extended_mv;
  int extended_dmv;
  int dquant;
  int vstransform;
  int overlap;
  int max_b_frames;
  int quantizer_mode;
  int finterpflag;
  int postprocflag;
  int broadcast;
  int tfcntrflag;
  int panscanflag;
  int refdist_flag;
  int psf;
  int res_fasttx;
  int res_transtab;
  int rangered;
  int multires;
  int res_sprite;
  int res_rtm_flag;
  int range_mapy_flag;
  int range_mapuv_flag;
  int range_mapy;
  int range_mapuv;
} Vc1TailSnapshot;

int vc1_ctx_is_interlaced(AVCodecContext* ctx) {
  if (!ctx || !ctx->priv_data || ctx->codec_id != AV_CODEC_ID_VC1) {
    return 0;
  }
  VC1Context* vc1 = (VC1Context*)ctx->priv_data;
  return vc1->interlace ? 1 : 0;
}

int vc1_ctx_is_advanced(AVCodecContext* ctx) {
  if (!ctx || !ctx->priv_data || ctx->codec_id != AV_CODEC_ID_VC1) {
    return 0;
  }
  VC1Context* vc1 = (VC1Context*)ctx->priv_data;
  return vc1->profile == PROFILE_ADVANCED ? 1 : 0;
}

// Inspects VC-1 Advanced Profile start codes in a compressed packet without mutating any context.
// Returns 1 if a VC1_CODE_FRAME (00 00 01 0D) start code was found, 0 otherwise.
int vc1_parse_packet_info(int interlace, const uint8_t* data, int size, int* out_has_ep,
                          int* out_closed_entry, int* out_is_i, int* out_is_prog_b) {
  int has_ep = 0;
  int closed_entry = 0;
  int is_i = 0;
  int is_prog_b = 0;
  int found_frame = 0;
  for (int i = 0; i + 4 < size; ++i) {
    if (data[i] == 0x00 && data[i + 1] == 0x00 && data[i + 2] == 0x01) {
      uint8_t code = data[i + 3];
      if (code == 0x0E && i + 5 <= size) {
        has_ep = 1;
        // Entry point header: bit 0 = broken_link, bit 1 = closed_entry.
        closed_entry = (data[i + 4] >> 6) & 1;
      } else if (code == 0x0D) {
        found_frame = 1;
        uint8_t raw[16];
        int raw_size = 0;
        unescape_prefix(data + i + 4, size - (i + 4), raw, (int)sizeof(raw), &raw_size);
        if (raw_size > 0) {
          int bit = 0;
          int interlaced_frame = 0;
          if (interlace) {
            if (read_bit(raw, raw_size, &bit)) {
              int fcm = read_bit(raw, raw_size, &bit) + 1;
              interlaced_frame = fcm;
            }
          }
          if (interlaced_frame == 2) {
            // Field picture: 3-bit fptype, 0 = II (both fields intra).
            int fptype = (read_bit(raw, raw_size, &bit) << 2) |
                         (read_bit(raw, raw_size, &bit) << 1) |
                         read_bit(raw, raw_size, &bit);
            is_i = (fptype == 0);
            is_prog_b = 0;
          } else {
            int unary = read_unary(raw, raw_size, &bit, 4);
            // 0 = P, 1 = B, 2 = I, 3 = BI, 4 = skipped P
            is_i = (unary == 2);
            is_prog_b = (!interlaced_frame) && (unary == 1 || unary == 3);
          }
        }
        break;
      }
    }
  }
  if (out_has_ep) *out_has_ep = has_ep;
  if (out_closed_entry) *out_closed_entry = closed_entry;
  if (out_is_i) *out_is_i = is_i;
  if (out_is_prog_b) *out_is_prog_b = is_prog_b;
  return found_frame;
}

void* vc1_snapshot_tail(AVCodecContext* ctx) {
  if (!ctx || !ctx->priv_data || ctx->codec_id != AV_CODEC_ID_VC1) {
    return NULL;
  }
  VC1Context* vc1 = (VC1Context*)ctx->priv_data;
  if (!vc1->s.context_initialized || !vc1->s.next_pic.ptr) {
    return NULL;
  }
  Vc1TailSnapshot* snap = (Vc1TailSnapshot*)calloc(1, sizeof(Vc1TailSnapshot));
  if (!snap) {
    return NULL;
  }
  ff_mpv_replace_picture(&snap->next_pic, &vc1->s.next_pic);
  memcpy(snap->next_luty, vc1->next_luty, sizeof(snap->next_luty));
  memcpy(snap->next_lutuv, vc1->next_lutuv, sizeof(snap->next_lutuv));
  snap->next_use_ic = vc1->next_use_ic;
  snap->has_pic = snap->next_pic.ptr != NULL;
  snap->coded_width = ctx->coded_width;
  snap->coded_height = ctx->coded_height;
  snap->width = ctx->width;
  snap->height = ctx->height;
  snap->h_edge_pos = vc1->s.h_edge_pos;
  snap->v_edge_pos = vc1->s.v_edge_pos;
  snap->linesize = vc1->s.linesize;
  snap->uvlinesize = vc1->s.uvlinesize;
  snap->quarter_sample = vc1->s.quarter_sample;
  snap->low_delay = vc1->s.low_delay;
  snap->profile = vc1->profile;
  snap->interlace = vc1->interlace;
  snap->loop_filter = vc1->loop_filter;
  snap->fastuvmc = vc1->fastuvmc;
  snap->extended_mv = vc1->extended_mv;
  snap->extended_dmv = vc1->extended_dmv;
  snap->dquant = vc1->dquant;
  snap->vstransform = vc1->vstransform;
  snap->overlap = vc1->overlap;
  snap->max_b_frames = vc1->max_b_frames;
  snap->quantizer_mode = vc1->quantizer_mode;
  snap->finterpflag = vc1->finterpflag;
  snap->postprocflag = vc1->postprocflag;
  snap->broadcast = vc1->broadcast;
  snap->tfcntrflag = vc1->tfcntrflag;
  snap->panscanflag = vc1->panscanflag;
  snap->refdist_flag = vc1->refdist_flag;
  snap->psf = vc1->psf;
  snap->res_fasttx = vc1->res_fasttx;
  snap->res_transtab = vc1->res_transtab;
  snap->rangered = vc1->rangered;
  snap->multires = vc1->multires;
  snap->res_sprite = vc1->res_sprite;
  snap->res_rtm_flag = vc1->res_rtm_flag;
  snap->range_mapy_flag = vc1->range_mapy_flag;
  snap->range_mapuv_flag = vc1->range_mapuv_flag;
  snap->range_mapy = vc1->range_mapy;
  snap->range_mapuv = vc1->range_mapuv;
  snap->refdist = vc1->refdist;
  snap->p_frame_skipped = vc1->p_frame_skipped;
  snap->rnd = vc1->rnd;
  snap->fcm = vc1->fcm;
  return snap;
}

void vc1_snapshot_free(void* opaque);

void* vc1_snapshot_b_pair(AVCodecContext* ctx) {
  if (!ctx || !ctx->priv_data || ctx->codec_id != AV_CODEC_ID_VC1) {
    return NULL;
  }
  VC1Context* vc1 = (VC1Context*)ctx->priv_data;
  if (!vc1->s.context_initialized || !vc1->s.last_pic.ptr || !vc1->s.next_pic.ptr) {
    return NULL;
  }
  Vc1TailSnapshot* snap = (Vc1TailSnapshot*)vc1_snapshot_tail(ctx);
  if (!snap) {
    return NULL;
  }
  ff_mpv_replace_picture(&snap->last_pic, &vc1->s.last_pic);
  memcpy(snap->last_luty, vc1->last_luty, sizeof(snap->last_luty));
  memcpy(snap->last_lutuv, vc1->last_lutuv, sizeof(snap->last_lutuv));
  snap->last_use_ic = vc1->last_use_ic;
  snap->has_last_pic = snap->last_pic.ptr != NULL;
  if (!snap->has_last_pic) {
    vc1_snapshot_free(snap);
    return NULL;
  }
  return snap;
}

void vc1_snapshot_free(void* opaque) {
  Vc1TailSnapshot* snap = (Vc1TailSnapshot*)opaque;
  if (!snap) {
    return;
  }
  ff_mpv_unref_picture(&snap->last_pic);
  ff_mpv_unref_picture(&snap->next_pic);
  free(snap);
}

int vc1_sync_b_pair(AVCodecContext* dst, void* snap_opaque) {
  Vc1TailSnapshot* snap = (Vc1TailSnapshot*)snap_opaque;
  if (!dst || !dst->priv_data || !snap || !snap->has_pic || !snap->has_last_pic) {
    return -1;
  }
  VC1Context* dst_vc1 = (VC1Context*)dst->priv_data;
  if (!dst_vc1->s.context_initialized ||
      dst->coded_width != snap->coded_width ||
      dst->coded_height != snap->coded_height) {
    dst->coded_width = snap->coded_width;
    dst->coded_height = snap->coded_height;
    dst->width = snap->width;
    dst->height = snap->height;
    if (!dst_vc1->s.context_initialized) {
      if (ff_vc1_decode_init(dst) < 0) {
        return -1;
      }
      vc1_install_aarch64_neon_dsp(dst);
    }
  }
  dst_vc1->s.h_edge_pos = snap->h_edge_pos;
  dst_vc1->s.v_edge_pos = snap->v_edge_pos;
  dst_vc1->s.linesize = snap->linesize;
  dst_vc1->s.uvlinesize = snap->uvlinesize;
  dst_vc1->s.quarter_sample = snap->quarter_sample;
  dst_vc1->s.low_delay = snap->low_delay;
  dst_vc1->profile = snap->profile;
  dst_vc1->interlace = snap->interlace;
  dst_vc1->loop_filter = snap->loop_filter;
  dst_vc1->fastuvmc = snap->fastuvmc;
  dst_vc1->extended_mv = snap->extended_mv;
  dst_vc1->extended_dmv = snap->extended_dmv;
  dst_vc1->dquant = snap->dquant;
  dst_vc1->vstransform = snap->vstransform;
  dst_vc1->overlap = snap->overlap;
  dst_vc1->max_b_frames = snap->max_b_frames;
  dst_vc1->quantizer_mode = snap->quantizer_mode;
  dst_vc1->finterpflag = snap->finterpflag;
  dst_vc1->postprocflag = snap->postprocflag;
  dst_vc1->broadcast = snap->broadcast;
  dst_vc1->tfcntrflag = snap->tfcntrflag;
  dst_vc1->panscanflag = snap->panscanflag;
  dst_vc1->refdist_flag = snap->refdist_flag;
  dst_vc1->psf = snap->psf;
  dst_vc1->res_fasttx = snap->res_fasttx;
  dst_vc1->res_transtab = snap->res_transtab;
  dst_vc1->rangered = snap->rangered;
  dst_vc1->multires = snap->multires;
  dst_vc1->res_sprite = snap->res_sprite;
  dst_vc1->res_rtm_flag = snap->res_rtm_flag;
  dst_vc1->range_mapy_flag = snap->range_mapy_flag;
  dst_vc1->range_mapuv_flag = snap->range_mapuv_flag;
  dst_vc1->range_mapy = snap->range_mapy;
  dst_vc1->range_mapuv = snap->range_mapuv;
  dst_vc1->refdist = snap->refdist;
  dst_vc1->p_frame_skipped = snap->p_frame_skipped;
  dst_vc1->rnd = snap->rnd;
  dst_vc1->fcm = snap->fcm;

  ff_mpv_unref_picture(&dst_vc1->s.cur_pic);
  ff_mpv_replace_picture(&dst_vc1->s.last_pic, &snap->last_pic);
  ff_mpv_replace_picture(&dst_vc1->s.next_pic, &snap->next_pic);
  memcpy(dst_vc1->last_luty, snap->last_luty, sizeof(dst_vc1->last_luty));
  memcpy(dst_vc1->last_lutuv, snap->last_lutuv, sizeof(dst_vc1->last_lutuv));
  dst_vc1->last_use_ic = snap->last_use_ic;
  memcpy(dst_vc1->next_luty, snap->next_luty, sizeof(dst_vc1->next_luty));
  memcpy(dst_vc1->next_lutuv, snap->next_lutuv, sizeof(dst_vc1->next_lutuv));
  dst_vc1->next_use_ic = snap->next_use_ic;
  dst_vc1->curr_luty = dst_vc1->aux_luty;
  dst_vc1->curr_lutuv = dst_vc1->aux_lutuv;
  dst_vc1->curr_use_ic = &dst_vc1->aux_use_ic;
  return 0;
}

int vc1_sync_open_gop_b_snaps(AVCodecContext* dst, void* prev_tail_opaque, void* head_i_opaque) {
  Vc1TailSnapshot* prev = (Vc1TailSnapshot*)prev_tail_opaque;
  Vc1TailSnapshot* head = (Vc1TailSnapshot*)head_i_opaque;
  if (!dst || !dst->priv_data || !prev || !prev->has_pic || !head || !head->has_pic) {
    return -1;
  }
  VC1Context* dst_vc1 = (VC1Context*)dst->priv_data;
  if (!dst_vc1->s.context_initialized ||
      dst->coded_width != head->coded_width ||
      dst->coded_height != head->coded_height) {
    dst->coded_width = head->coded_width;
    dst->coded_height = head->coded_height;
    dst->width = head->width;
    dst->height = head->height;
    if (!dst_vc1->s.context_initialized) {
      if (ff_vc1_decode_init(dst) < 0) {
        return -1;
      }
      vc1_install_aarch64_neon_dsp(dst);
    }
  }
  dst_vc1->s.h_edge_pos = head->h_edge_pos;
  dst_vc1->s.v_edge_pos = head->v_edge_pos;
  dst_vc1->s.linesize = head->linesize;
  dst_vc1->s.uvlinesize = head->uvlinesize;
  dst_vc1->s.quarter_sample = head->quarter_sample;
  dst_vc1->s.low_delay = head->low_delay;
  dst_vc1->profile = head->profile;
  dst_vc1->interlace = head->interlace;
  dst_vc1->loop_filter = head->loop_filter;
  dst_vc1->fastuvmc = head->fastuvmc;
  dst_vc1->extended_mv = head->extended_mv;
  dst_vc1->extended_dmv = head->extended_dmv;
  dst_vc1->dquant = head->dquant;
  dst_vc1->vstransform = head->vstransform;
  dst_vc1->overlap = head->overlap;
  dst_vc1->max_b_frames = head->max_b_frames;
  dst_vc1->quantizer_mode = head->quantizer_mode;
  dst_vc1->finterpflag = head->finterpflag;
  dst_vc1->postprocflag = head->postprocflag;
  dst_vc1->broadcast = head->broadcast;
  dst_vc1->tfcntrflag = head->tfcntrflag;
  dst_vc1->panscanflag = head->panscanflag;
  dst_vc1->refdist_flag = head->refdist_flag;
  dst_vc1->psf = head->psf;
  dst_vc1->res_fasttx = head->res_fasttx;
  dst_vc1->res_transtab = head->res_transtab;
  dst_vc1->rangered = head->rangered;
  dst_vc1->multires = head->multires;
  dst_vc1->res_sprite = head->res_sprite;
  dst_vc1->res_rtm_flag = head->res_rtm_flag;
  dst_vc1->range_mapy_flag = head->range_mapy_flag;
  dst_vc1->range_mapuv_flag = head->range_mapuv_flag;
  dst_vc1->range_mapy = head->range_mapy;
  dst_vc1->range_mapuv = head->range_mapuv;

  ff_mpv_unref_picture(&dst_vc1->s.cur_pic);
  ff_mpv_replace_picture(&dst_vc1->s.last_pic, &prev->next_pic);
  ff_mpv_replace_picture(&dst_vc1->s.next_pic, &head->next_pic);
  memcpy(dst_vc1->last_luty, prev->next_luty, sizeof(dst_vc1->last_luty));
  memcpy(dst_vc1->last_lutuv, prev->next_lutuv, sizeof(dst_vc1->last_lutuv));
  dst_vc1->last_use_ic = prev->next_use_ic;
  memcpy(dst_vc1->next_luty, head->next_luty, sizeof(dst_vc1->next_luty));
  memcpy(dst_vc1->next_lutuv, head->next_lutuv, sizeof(dst_vc1->next_lutuv));
  dst_vc1->next_use_ic = head->next_use_ic;
  dst_vc1->curr_luty = dst_vc1->aux_luty;
  dst_vc1->curr_lutuv = dst_vc1->aux_lutuv;
  dst_vc1->curr_use_ic = &dst_vc1->aux_use_ic;
  return 0;
}

void vc1_install_aarch64_neon_dsp(AVCodecContext* ctx) {
  if (!ctx || !ctx->priv_data) {
    return;
  }
#if defined(__arm__) && !defined(__aarch64__)
  if ((av_get_cpu_flags() & AV_CPU_FLAG_NEON) == 0) {
    return;
  }
#endif
  if (ctx->codec_id == AV_CODEC_ID_VC1 || ctx->codec_id == AV_CODEC_ID_WMV3) {
    VC1Context* vc1 = (VC1Context*)ctx->priv_data;
    vc1_neon_fill_mspel_tables(vc1->vc1dsp.put_vc1_mspel_pixels_tab[0],
                               vc1->vc1dsp.put_vc1_mspel_pixels_tab[1],
                               vc1->vc1dsp.avg_vc1_mspel_pixels_tab[0],
                               vc1->vc1dsp.avg_vc1_mspel_pixels_tab[1]);
    vc1_neon_fill_overlap(&vc1->vc1dsp.vc1_v_overlap, &vc1->vc1dsp.vc1_h_overlap,
                          &vc1->vc1dsp.vc1_v_s_overlap, &vc1->vc1dsp.vc1_h_s_overlap);
  } else if (ctx->codec_id == AV_CODEC_ID_WMV2) {
    // WMV2DecContext -> MSMP4DecContext -> H263DecContext -> MpegEncContext at offset 0.
    MpegEncContext* s = (MpegEncContext*)ctx->priv_data;
    wmv2_neon_fill_idct(&s->idsp.idct_put, &s->idsp.idct_add);
    // Mirror of the private WMV2DecContext prefix (wmv2dec.c) to locate put_mspel_pixels_tab.
    struct Wmv2MspelProbe {
      MSMP4DecContext ms;
      IntraX8Context x8;
      qpel_mc_func put_mspel_pixels_tab[8];
    };
    struct Wmv2MspelProbe* probe = (struct Wmv2MspelProbe*)ctx->priv_data;
    // Safety guard: the table must still hold FFmpeg's C defaults at index 0.
    if (probe->put_mspel_pixels_tab[0] == ff_put_pixels8x8_c) {
      wmv2_neon_fill_mspel((wmv2_mspel_fn*)probe->put_mspel_pixels_tab);
    }
  }
}
