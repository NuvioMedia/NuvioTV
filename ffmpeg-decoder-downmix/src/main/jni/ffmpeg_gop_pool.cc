#include "ffmpeg_gop_pool.h"
#include "ffmpeg_ahb_pool.h"
#include "ffmpeg_vc1_neon.h"

#include <android/log.h>
#include <pthread.h>
#include <sched.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/resource.h>
#include <unistd.h>

#include <atomic>
#include <condition_variable>
#include <deque>
#include <memory>
#include <mutex>
#include <thread>
#include <vector>

extern "C" {
#include <libavcodec/avcodec.h>
#include <libavutil/cpu.h>
#include <libavutil/frame.h>

int vc1_ctx_is_interlaced(AVCodecContext* ctx);
int vc1_ctx_is_advanced(AVCodecContext* ctx);
int vc1_parse_packet_info(int interlace, const uint8_t* data, int size, int* out_has_ep,
                          int* out_closed_entry, int* out_is_i, int* out_is_prog_b);
void* vc1_snapshot_tail(AVCodecContext* ctx);
void* vc1_snapshot_b_pair(AVCodecContext* ctx);
void vc1_snapshot_free(void* snap);
int vc1_sync_open_gop_b_snaps(AVCodecContext* dst, void* prev_tail_snap, void* head_i_snap);
int vc1_sync_b_pair(AVCodecContext* dst, void* snap);
}

#define LOG_TAG "ffmpeg_jni"
#define LOGE(...) ((void)__android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__))
#define LOGI(...) ((void)__android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__))

namespace {

static const int kMaxQueuedPackets = 120;
static const int kMaxBufferedFrames = 48;
static const int kLoadNormal = 0;
static const int kLoadNonRef = 1;
static const int kLoadAggressive = 2;

struct RawPacket {
  AVPacket* pkt = NULL;
  int64_t pts = 0;
  bool is_prog_b = false;

  RawPacket() = default;
  RawPacket(const RawPacket&) = delete;
  RawPacket& operator=(const RawPacket&) = delete;
  RawPacket(RawPacket&& other) noexcept
      : pkt(other.pkt), pts(other.pts), is_prog_b(other.is_prog_b) {
    other.pkt = NULL;
  }
  RawPacket& operator=(RawPacket&& other) noexcept {
    if (this != &other) {
      av_packet_free(&pkt);
      pkt = other.pkt;
      pts = other.pts;
      is_prog_b = other.is_prog_b;
      other.pkt = NULL;
    }
    return *this;
  }
  ~RawPacket() { av_packet_free(&pkt); }
};

struct FrameSlot {
  AVFrame* frame = NULL;
  bool ready = false;
  ~FrameSlot() { av_frame_free(&frame); }
};

struct GopJob {
  uint64_t gop_id = 0;
  bool is_vc1_adv = false;
  bool closed_entry = true;
  bool claimed = false;
  bool in_worker = false;
  bool input_closed = false;
  bool done = false;
  bool aborted = false;
  bool seen_first_i = false;
  bool seen_post_i_ref = false;
  bool open_gop_b_resolved = false;

  std::deque<RawPacket> packets;
  std::deque<int64_t> pts_queue;
  int64_t last_pts = 0;

  std::vector<RawPacket> open_gop_b_packets;
  std::deque<AVFrame*> leading_frames;
  std::deque<std::shared_ptr<FrameSlot>> frames;

  void* head_i_snap = NULL;
  void* tail_snap = NULL;

  ~GopJob() {
    for (AVFrame* f : leading_frames) {
      av_frame_free(&f);
    }
    frames.clear();
    vc1_snapshot_free(head_i_snap);
    vc1_snapshot_free(tail_snap);
  }
};

struct BFrameJob {
  std::shared_ptr<GopJob> gop;
  std::shared_ptr<FrameSlot> slot;
  void* b_snap = NULL;
  RawPacket pkt;
  int load_level = kLoadNormal;
};

struct GopWorker {
  AVCodecContext* ctx = NULL;
  AVPacket* avpkt = NULL;
  AVFrame* tmp_frame = NULL;
  std::thread thread;
};

struct GopPoolState {
  const AVCodec* codec = NULL;
  std::vector<uint8_t> extradata;
  int width = 0;
  int height = 0;
  bool is_vc1_adv = false;
  int vc1_interlace = 0;
  bool heterogeneous = false;

  GopWorker workers[4];
  int worker_count = 0;
  GopWorker little_workers[2];
  int little_worker_count = 0;
  AVCodecContext* open_gop_b_ctx = NULL;
  AVPacket* open_gop_b_pkt = NULL;
  AVFrame* open_gop_b_frame = NULL;

  std::mutex mu;
  std::condition_variable work_cv;
  std::condition_variable little_cv;
  std::condition_variable out_cv;

  std::deque<std::shared_ptr<GopJob>> gops;
  std::deque<BFrameJob> b_jobs;
  void* prev_tail_snap = NULL;
  uint64_t next_gop_id = 0;
  int queued_packets = 0;
  int buffered_frames = 0;
  int active_workers = 0;
  int active_little_b = 0;
  bool seen_b_frames = false;
  bool eos_submitted = false;
  bool stop = false;

  std::atomic<int> little_b_inflight{0};
  std::atomic<int> load_level{kLoadNormal};
};

AVCodecContext* open_codec_context(const AVCodec* codec, const uint8_t* extradata,
                                   int extradata_size, int width, int height) {
  AVCodecContext* ctx = avcodec_alloc_context3(codec);
  if (!ctx) {
    return NULL;
  }
  if (width > 0 && height > 0) {
    ctx->width = width;
    ctx->height = height;
  }
  if (extradata && extradata_size > 0) {
    ctx->extradata_size = extradata_size;
    ctx->extradata = (uint8_t*)av_mallocz((size_t)extradata_size + AV_INPUT_BUFFER_PADDING_SIZE);
    if (!ctx->extradata) {
      avcodec_free_context(&ctx);
      return NULL;
    }
    memcpy(ctx->extradata, extradata, (size_t)extradata_size);
  }
  ctx->thread_count = 1;
  ctx->thread_type = 0;
  ctx->skip_loop_filter = AVDISCARD_DEFAULT;
  ctx->err_recognition = AV_EF_IGNORE_ERR;
  ctx->pkt_timebase = AV_TIME_BASE_Q;
  ctx->get_buffer2 = ahb_pool_get_buffer2;
  if (avcodec_open2(ctx, codec, NULL) < 0) {
    avcodec_free_context(&ctx);
    return NULL;
  }
  vc1_install_aarch64_neon_dsp(ctx);
  return ctx;
}

void detect_cpu_topology(int* out_total, int* out_big_count, int* out_max_freq,
                         bool* out_heterogeneous) {
  long cpu_count = sysconf(_SC_NPROCESSORS_CONF);
  if (cpu_count < 1) {
    cpu_count = av_cpu_count();
  }
  if (cpu_count < 1) {
    cpu_count = 1;
  }
  if (cpu_count > 8) {
    cpu_count = 8;
  }
  int freq[8];
  int max_freq = 0;
  int min_freq = 0;
  for (int cpu = 0; cpu < cpu_count; ++cpu) {
    char path[80];
    freq[cpu] = 0;
    snprintf(path, sizeof(path),
             "/sys/devices/system/cpu/cpu%d/cpufreq/cpuinfo_max_freq", cpu);
    FILE* file = fopen(path, "r");
    if (file) {
      if (fscanf(file, "%d", &freq[cpu]) != 1) {
        freq[cpu] = 0;
      }
      fclose(file);
    }
    if (freq[cpu] > max_freq) {
      max_freq = freq[cpu];
    }
    if (freq[cpu] > 0 && (min_freq == 0 || freq[cpu] < min_freq)) {
      min_freq = freq[cpu];
    }
  }
  int big_count = 0;
  for (int cpu = 0; cpu < cpu_count; ++cpu) {
    if (max_freq > 0 && freq[cpu] == max_freq) {
      big_count++;
    }
  }
  *out_total = (int)cpu_count;
  *out_big_count = big_count;
  *out_max_freq = max_freq;
  *out_heterogeneous = (max_freq > 0 && min_freq > 0 && min_freq < max_freq);
}

void configure_gop_worker_affinity(int worker_index) {
  (void)worker_index;
  int cpu_count = 0;
  int big_count = 0;
  int max_freq = 0;
  bool heterogeneous = false;
  detect_cpu_topology(&cpu_count, &big_count, &max_freq, &heterogeneous);
  // On BIG.LITTLE SoCs with >= 2 BIG cores (e.g. 2x A75 + 2x A55), run all GOP workers
  // exclusively on BIG cores so a slow LITTLE core never causes head-of-line stalls,
  // while leaving LITTLE cores free for GL upload and audio.
  if (heterogeneous && big_count >= 2) {
    cpu_set_t set;
    CPU_ZERO(&set);
    int pinned = 0;
    for (int cpu = 0; cpu < cpu_count; ++cpu) {
      char path[80];
      int f = 0;
      snprintf(path, sizeof(path),
               "/sys/devices/system/cpu/cpu%d/cpufreq/cpuinfo_max_freq", cpu);
      FILE* file = fopen(path, "r");
      if (file) {
        if (fscanf(file, "%d", &f) != 1) {
          f = 0;
        }
        fclose(file);
      }
      if (f == max_freq) {
        CPU_SET(cpu, &set);
        pinned++;
      }
    }
    if (pinned > 0) {
      sched_setaffinity(0, sizeof(set), &set);
    }
    setpriority(PRIO_PROCESS, gettid(), -18);
  } else {
    setpriority(PRIO_PROCESS, gettid(), -16);
  }
}

void configure_little_worker_affinity() {
  int cpu_count = 0;
  int big_count = 0;
  int max_freq = 0;
  bool heterogeneous = false;
  detect_cpu_topology(&cpu_count, &big_count, &max_freq, &heterogeneous);
  if (heterogeneous && max_freq > 0) {
    cpu_set_t set;
    CPU_ZERO(&set);
    int pinned = 0;
    for (int cpu = 0; cpu < cpu_count; ++cpu) {
      char path[80];
      int f = 0;
      snprintf(path, sizeof(path),
               "/sys/devices/system/cpu/cpu%d/cpufreq/cpuinfo_max_freq", cpu);
      FILE* file = fopen(path, "r");
      if (file) {
        if (fscanf(file, "%d", &f) != 1) {
          f = 0;
        }
        fclose(file);
      }
      if (f > 0 && f < max_freq) {
        CPU_SET(cpu, &set);
        pinned++;
      }
    }
    if (pinned > 0) {
      sched_setaffinity(0, sizeof(set), &set);
    }
  }
  setpriority(PRIO_PROCESS, gettid(), -15);
}

void apply_load_level(AVCodecContext* ctx, int level) {
  switch (level) {
    case kLoadNonRef:
      ctx->skip_frame = AVDISCARD_NONREF;
      ctx->skip_loop_filter = AVDISCARD_NONKEY;
      ctx->skip_idct = AVDISCARD_DEFAULT;
      break;
    case kLoadAggressive:
      ctx->skip_frame = AVDISCARD_NONREF;
      ctx->skip_loop_filter = AVDISCARD_ALL;
      ctx->skip_idct = AVDISCARD_NONREF;
      break;
    case kLoadNormal:
    default:
      ctx->skip_frame = AVDISCARD_DEFAULT;
      ctx->skip_loop_filter = AVDISCARD_DEFAULT;
      ctx->skip_idct = AVDISCARD_DEFAULT;
      break;
  }
}

void push_decoded_frame(GopPoolState* pool, const std::shared_ptr<GopJob>& gop, AVFrame* src) {
  AVFrame* ref = av_frame_alloc();
  if (!ref || av_frame_ref(ref, src) < 0) {
    av_frame_free(&ref);
    return;
  }
  auto slot = std::make_shared<FrameSlot>();
  slot->frame = ref;
  slot->ready = true;
  std::lock_guard<std::mutex> lock(pool->mu);
  if (gop->aborted || pool->stop) {
    return;
  }
  gop->frames.push_back(std::move(slot));
  pool->buffered_frames++;
  pool->out_cv.notify_all();
}

void process_gop_job(GopPoolState* pool, GopWorker* worker, const std::shared_ptr<GopJob>& gop,
                     bool is_big_worker) {
  AVCodecContext* ctx = worker->ctx;
  avcodec_flush_buffers(ctx);

  for (;;) {
    RawPacket pkt;
    bool has_pkt = false;
    {
      std::unique_lock<std::mutex> lock(pool->mu);
      pool->work_cv.wait(lock, [&] {
        if (pool->stop || gop->aborted) {
          return true;
        }
        bool is_head = !pool->gops.empty() && pool->gops.front().get() == gop.get();
        if (!is_head && pool->buffered_frames >= kMaxBufferedFrames) {
          return false;
        }
        return !gop->packets.empty() || gop->input_closed;
      });
      if (pool->stop || gop->aborted) {
        avcodec_flush_buffers(ctx);
        return;
      }
      if (!gop->packets.empty()) {
        pkt = std::move(gop->packets.front());
        gop->packets.pop_front();
        pool->queued_packets--;
        has_pkt = true;
      } else if (gop->input_closed) {
        break;
      }
    }
    if (!has_pkt) {
      continue;
    }

    int load_level = pool->load_level.load(std::memory_order_relaxed);
    // Open-GOP VC-1 leading B-frame handling: packets immediately after I_new (before P_1)
    // reference the previous GOP's last reference frame. Defer them without stalling this GOP!
    if (gop->is_vc1_adv && !gop->closed_entry && gop->gop_id > 0 && gop->seen_first_i &&
        !gop->seen_post_i_ref) {
      if (pkt.is_prog_b) {
        if (load_level >= kLoadNonRef) {
          std::lock_guard<std::mutex> lock(pool->mu);
          if (!gop->pts_queue.empty()) {
            gop->pts_queue.pop_front();
          }
        } else {
          std::lock_guard<std::mutex> lock(pool->mu);
          gop->open_gop_b_packets.push_back(std::move(pkt));
        }
        continue;
      } else {
        std::lock_guard<std::mutex> lock(pool->mu);
        gop->seen_post_i_ref = true;
        pool->out_cv.notify_all();
      }
    }

    if (pkt.is_prog_b && load_level >= kLoadNonRef) {
      std::lock_guard<std::mutex> lock(pool->mu);
      if (!gop->pts_queue.empty()) {
        gop->pts_queue.pop_front();
      }
      continue;
    }

    // Adaptive load-triggered B-frame offload to LITTLE cores:
    // At 1x/2x (when BIG cores easily keep up and queued_packets < 24), keep B-frames on the
    // higher-IPC BIG cores to minimize total CPU-ms/frame and power. Under heavy load (4x/6x
    // or bitrate spikes where queued_packets >= 24), engage LITTLE cores for 4-core turbo.
    if (is_big_worker && pool->little_worker_count > 0 && gop->is_vc1_adv && pkt.is_prog_b &&
        gop->seen_first_i && !pool->vc1_interlace &&
        pool->little_b_inflight.load(std::memory_order_relaxed) < pool->little_worker_count * 2) {
      bool allow_offload = false;
      {
        std::lock_guard<std::mutex> lock(pool->mu);
        bool under_load = pool->queued_packets >= 24 || pool->gops.size() >= 3;
        bool is_head = !pool->gops.empty() && pool->gops.front().get() == gop.get();
        allow_offload = under_load && (!is_head || pool->buffered_frames >= 8);
      }
      void* b_snap = allow_offload ? vc1_snapshot_b_pair(ctx) : NULL;
      if (b_snap) {
        auto slot = std::make_shared<FrameSlot>();
        BFrameJob bjob;
        bjob.gop = gop;
        bjob.slot = slot;
        bjob.b_snap = b_snap;
        bjob.pkt = std::move(pkt);
        bjob.load_level = load_level;
        {
          std::lock_guard<std::mutex> lock(pool->mu);
          if (gop->aborted || pool->stop) {
            vc1_snapshot_free(bjob.b_snap);
            continue;
          }
          gop->frames.push_back(std::move(slot));
          pool->buffered_frames++;
          pool->b_jobs.push_back(std::move(bjob));
          pool->little_b_inflight.fetch_add(1, std::memory_order_relaxed);
        }
        pool->little_cv.notify_one();
        continue;
      }
    }

    apply_load_level(ctx, load_level);
    int send_ret = pkt.pkt ? avcodec_send_packet(ctx, pkt.pkt) : AVERROR(EINVAL);
    if (send_ret < 0 && send_ret != AVERROR(EAGAIN) && send_ret != AVERROR_EOF) {
      // Invalid packet; keep going cleanly.
      continue;
    }
    for (;;) {
      int rec = avcodec_receive_frame(ctx, worker->tmp_frame);
      if (rec == AVERROR(EAGAIN) || rec == AVERROR_EOF) {
        break;
      }
      if (rec < 0) {
        av_frame_unref(worker->tmp_frame);
        break;
      }
      push_decoded_frame(pool, gop, worker->tmp_frame);
      av_frame_unref(worker->tmp_frame);
    }

    if (!gop->seen_first_i) {
      gop->seen_first_i = true;
      if (gop->is_vc1_adv && !gop->closed_entry && gop->gop_id > 0) {
        void* head_snap = vc1_snapshot_tail(ctx);
        std::lock_guard<std::mutex> lock(pool->mu);
        gop->head_i_snap = head_snap;
        pool->out_cv.notify_all();
      }
    }
  }

  // End of GOP: snapshot last reference picture BEFORE draining/flushing!
  void* tail_snap = NULL;
  if (gop->is_vc1_adv) {
    tail_snap = vc1_snapshot_tail(ctx);
  }
  if (avcodec_send_packet(ctx, NULL) >= 0) {
    for (;;) {
      int rec = avcodec_receive_frame(ctx, worker->tmp_frame);
      if (rec == AVERROR(EAGAIN) || rec == AVERROR_EOF || rec < 0) {
        av_frame_unref(worker->tmp_frame);
        break;
      }
      push_decoded_frame(pool, gop, worker->tmp_frame);
      av_frame_unref(worker->tmp_frame);
    }
  }
  avcodec_flush_buffers(ctx);

  {
    std::lock_guard<std::mutex> lock(pool->mu);
    gop->tail_snap = tail_snap;
    gop->seen_post_i_ref = true;
    gop->done = true;
    pool->out_cv.notify_all();
  }
}

void worker_loop(GopPoolState* pool, int worker_index) {
  char name[16];
  snprintf(name, sizeof(name), "VC1GopW%d", worker_index);
  pthread_setname_np(pthread_self(), name);
  configure_gop_worker_affinity(worker_index);
  GopWorker* worker = &pool->workers[worker_index];

  for (;;) {
    std::shared_ptr<GopJob> gop;
    {
      std::unique_lock<std::mutex> lock(pool->mu);
      pool->work_cv.wait(lock, [&] {
        if (pool->stop) {
          return true;
        }
        for (size_t i = 0; i < pool->gops.size(); ++i) {
          if (!pool->gops[i]->claimed && !pool->gops[i]->aborted) {
            return true;
          }
        }
        return false;
      });
      if (pool->stop) {
        break;
      }
      for (size_t i = 0; i < pool->gops.size(); ++i) {
        if (!pool->gops[i]->claimed && !pool->gops[i]->aborted) {
          gop = pool->gops[i];
          gop->claimed = true;
          gop->in_worker = true;
          pool->active_workers++;
          break;
        }
      }
    }
    if (!gop) {
      continue;
    }
    process_gop_job(pool, worker, gop, true);
    {
      std::lock_guard<std::mutex> lock(pool->mu);
      gop->in_worker = false;
      pool->active_workers--;
      pool->out_cv.notify_all();
      pool->work_cv.notify_all();
      pool->little_cv.notify_all();
    }
  }
}

void little_worker_loop(GopPoolState* pool, int little_index) {
  char name[16];
  snprintf(name, sizeof(name), "VC1LitB%d", little_index);
  pthread_setname_np(pthread_self(), name);
  configure_little_worker_affinity();
  GopWorker* worker = &pool->little_workers[little_index];
  AVCodecContext* ctx = worker->ctx;

  for (;;) {
    BFrameJob bjob;
    {
      std::unique_lock<std::mutex> lock(pool->mu);
      pool->little_cv.wait(lock, [&] {
        return pool->stop || !pool->b_jobs.empty();
      });
      if (pool->stop) {
        break;
      }
      bjob = std::move(pool->b_jobs.front());
      pool->b_jobs.pop_front();
      pool->active_little_b++;
    }

    AVFrame* decoded = NULL;
    if (!bjob.gop->aborted && !pool->stop && bjob.pkt.pkt &&
        vc1_sync_b_pair(ctx, bjob.b_snap) == 0) {
      apply_load_level(ctx, bjob.load_level);
      if (avcodec_send_packet(ctx, bjob.pkt.pkt) >= 0) {
        int rec = avcodec_receive_frame(ctx, worker->tmp_frame);
        if (rec >= 0) {
          decoded = av_frame_alloc();
          if (!decoded || av_frame_ref(decoded, worker->tmp_frame) < 0) {
            av_frame_free(&decoded);
          }
          av_frame_unref(worker->tmp_frame);
        }
      }
    }
    vc1_snapshot_free(bjob.b_snap);
    {
      std::lock_guard<std::mutex> lock(pool->mu);
      if (!bjob.gop->aborted && !pool->stop) {
        bjob.slot->frame = decoded;
        decoded = NULL;
      }
      bjob.slot->ready = true;
      pool->active_little_b--;
      pool->little_b_inflight.fetch_sub(1, std::memory_order_relaxed);
      pool->out_cv.notify_all();
    }
    av_frame_free(&decoded);
  }
}

void resolve_open_gop_leading_b_locked(GopPoolState* pool, const std::shared_ptr<GopJob>& head,
                                       std::unique_lock<std::mutex>& lock) {
  if (head->open_gop_b_resolved) {
    return;
  }
  if (!head->is_vc1_adv || head->closed_entry || head->gop_id == 0) {
    head->open_gop_b_resolved = true;
    return;
  }
  if (!head->seen_post_i_ref && !head->done) {
    return;
  }
  std::vector<RawPacket> b_pkts = std::move(head->open_gop_b_packets);
  head->open_gop_b_packets.clear();
  void* head_snap = head->head_i_snap;
  head->head_i_snap = NULL;
  void* prev_snap = pool->prev_tail_snap;
  pool->prev_tail_snap = NULL;
  int load_level = pool->load_level.load(std::memory_order_relaxed);
  head->open_gop_b_resolved = true;

  if (b_pkts.empty() || !head_snap || !prev_snap) {
    vc1_snapshot_free(head_snap);
    vc1_snapshot_free(prev_snap);
    return;
  }

  lock.unlock();
  if (!pool->open_gop_b_ctx) {
    pool->open_gop_b_ctx = open_codec_context(pool->codec,
                                              pool->extradata.empty() ? NULL : pool->extradata.data(),
                                              (int)pool->extradata.size(), pool->width, pool->height);
    pool->open_gop_b_pkt = av_packet_alloc();
    pool->open_gop_b_frame = av_frame_alloc();
  }
  std::vector<AVFrame*> decoded_b;
  if (pool->open_gop_b_ctx && pool->open_gop_b_pkt && pool->open_gop_b_frame &&
      vc1_sync_open_gop_b_snaps(pool->open_gop_b_ctx, prev_snap, head_snap) == 0) {
    apply_load_level(pool->open_gop_b_ctx, kLoadNormal);
    for (size_t i = 0; i < b_pkts.size(); ++i) {
      if (load_level >= kLoadNonRef || !b_pkts[i].pkt) {
        continue;
      }
      if (avcodec_send_packet(pool->open_gop_b_ctx, b_pkts[i].pkt) >= 0) {
        int rec = avcodec_receive_frame(pool->open_gop_b_ctx, pool->open_gop_b_frame);
        if (rec >= 0) {
          AVFrame* ref = av_frame_alloc();
          if (ref && av_frame_ref(ref, pool->open_gop_b_frame) >= 0) {
            decoded_b.push_back(ref);
          } else {
            av_frame_free(&ref);
          }
          av_frame_unref(pool->open_gop_b_frame);
        }
      }
    }
    avcodec_flush_buffers(pool->open_gop_b_ctx);
  }
  vc1_snapshot_free(head_snap);
  vc1_snapshot_free(prev_snap);
  lock.lock();

  if (head->aborted || pool->stop) {
    for (AVFrame* f : decoded_b) {
      av_frame_free(&f);
    }
    return;
  }
  for (AVFrame* f : decoded_b) {
    head->leading_frames.push_back(f);
    pool->buffered_frames++;
  }
  // If load shedding dropped leading B frames here, discard matching PTS entries.
  size_t dropped = b_pkts.size() - decoded_b.size();
  while (dropped > 0 && !head->pts_queue.empty()) {
    head->pts_queue.pop_front();
    dropped--;
  }
}

}  // namespace

GopPool* gop_pool_create(const AVCodec* codec, const uint8_t* extradata, int extradata_size,
                         int width, int height) {
  if (!codec) {
    return NULL;
  }
  int total_cpus = 0;
  int big_count = 0;
  int max_freq = 0;
  bool heterogeneous = false;
  detect_cpu_topology(&total_cpus, &big_count, &max_freq, &heterogeneous);
  int cores = (heterogeneous && big_count >= 2) ? big_count : total_cpus;
  if (cores < 2) {
    cores = 2;
  }
  if (cores > 4) {
    cores = 4;
  }
  GopPoolState* pool = new GopPoolState();
  pool->codec = codec;
  pool->width = width;
  pool->height = height;
  pool->heterogeneous = heterogeneous;
  if (extradata && extradata_size > 0) {
    pool->extradata.assign(extradata, extradata + extradata_size);
  }

  for (int i = 0; i < cores; ++i) {
    GopWorker* w = &pool->workers[i];
    w->ctx = open_codec_context(codec, extradata, extradata_size, width, height);
    w->avpkt = av_packet_alloc();
    w->tmp_frame = av_frame_alloc();
    if (!w->ctx || !w->avpkt || !w->tmp_frame) {
      avcodec_free_context(&w->ctx);
      av_packet_free(&w->avpkt);
      av_frame_free(&w->tmp_frame);
      if (i == 0) {
        gop_pool_destroy((GopPool*)pool);
        return NULL;
      }
      break;
    }
    if (i == 0) {
      pool->is_vc1_adv = vc1_ctx_is_advanced(w->ctx) != 0;
      pool->vc1_interlace = vc1_ctx_is_interlaced(w->ctx);
    }
    w->thread = std::thread(worker_loop, pool, i);
    pool->worker_count++;
  }

  // Spawn dedicated LITTLE-core B-frame offload helpers only for progressive VC-1 Advanced
  // streams on heterogeneous BIG.LITTLE SoCs. Whole-GOP stealing on slower LITTLE cores is
  // intentionally avoided to prevent head-of-line stalls on I+P streams (WMV2/WMV3).
  if (heterogeneous && big_count >= 2 && total_cpus > big_count && pool->is_vc1_adv &&
      !pool->vc1_interlace) {
    int little_cores = total_cpus - big_count;
    if (little_cores > 2) {
      little_cores = 2;
    }
    for (int i = 0; i < little_cores; ++i) {
      GopWorker* lw = &pool->little_workers[i];
      lw->ctx = open_codec_context(codec, extradata, extradata_size, width, height);
      lw->avpkt = av_packet_alloc();
      lw->tmp_frame = av_frame_alloc();
      if (!lw->ctx || !lw->avpkt || !lw->tmp_frame) {
        avcodec_free_context(&lw->ctx);
        av_packet_free(&lw->avpkt);
        av_frame_free(&lw->tmp_frame);
        break;
      }
      lw->thread = std::thread(little_worker_loop, pool, i);
      pool->little_worker_count++;
    }
  }
  LOGI("Multi-GOP parallel pool created: codec=%s big=%d little=%d vc1_adv=%d interlace=%d",
       codec->name ? codec->name : "?", pool->worker_count, pool->little_worker_count,
       pool->is_vc1_adv ? 1 : 0, pool->vc1_interlace);
  return (GopPool*)pool;
}

void gop_pool_destroy(GopPool* opaque) {
  GopPoolState* pool = (GopPoolState*)opaque;
  if (!pool) {
    return;
  }
  {
    std::lock_guard<std::mutex> lock(pool->mu);
    pool->stop = true;
    for (size_t i = 0; i < pool->gops.size(); ++i) {
      pool->gops[i]->aborted = true;
    }
    while (!pool->b_jobs.empty()) {
      vc1_snapshot_free(pool->b_jobs.front().b_snap);
      pool->b_jobs.pop_front();
    }
  }
  pool->work_cv.notify_all();
  pool->little_cv.notify_all();
  pool->out_cv.notify_all();
  for (int i = 0; i < pool->worker_count; ++i) {
    if (pool->workers[i].thread.joinable()) {
      pool->workers[i].thread.join();
    }
    avcodec_free_context(&pool->workers[i].ctx);
    av_packet_free(&pool->workers[i].avpkt);
    av_frame_free(&pool->workers[i].tmp_frame);
  }
  for (int i = 0; i < pool->little_worker_count; ++i) {
    if (pool->little_workers[i].thread.joinable()) {
      pool->little_workers[i].thread.join();
    }
    avcodec_free_context(&pool->little_workers[i].ctx);
    av_packet_free(&pool->little_workers[i].avpkt);
    av_frame_free(&pool->little_workers[i].tmp_frame);
  }
  avcodec_free_context(&pool->open_gop_b_ctx);
  av_packet_free(&pool->open_gop_b_pkt);
  av_frame_free(&pool->open_gop_b_frame);
  vc1_snapshot_free(pool->prev_tail_snap);
  pool->gops.clear();
  delete pool;
}

void gop_pool_set_load_level(GopPool* opaque, int level) {
  GopPoolState* pool = (GopPoolState*)opaque;
  if (!pool) {
    return;
  }
  pool->load_level.store(level, std::memory_order_relaxed);
}

int gop_pool_can_accept_input(GopPool* opaque) {
  GopPoolState* pool = (GopPoolState*)opaque;
  if (!pool) {
    return 0;
  }
  std::lock_guard<std::mutex> lock(pool->mu);
  return (!pool->eos_submitted && pool->queued_packets < kMaxQueuedPackets) ? 1 : 0;
}

int gop_pool_submit(GopPool* opaque, const uint8_t* data, int size, int64_t pts, int is_keyframe,
                    int is_eos) {
  GopPoolState* pool = (GopPoolState*)opaque;
  if (!pool) {
    return -1;
  }
  if (is_eos || !data || size <= 0) {
    std::lock_guard<std::mutex> lock(pool->mu);
    pool->eos_submitted = true;
    if (!pool->gops.empty()) {
      pool->gops.back()->input_closed = true;
    }
    pool->work_cv.notify_all();
    pool->out_cv.notify_all();
    return 1;
  }

  bool start_new_gop = false;
  bool closed_entry = true;
  bool is_prog_b = false;

  if (pool->is_vc1_adv) {
    int has_ep = 0;
    int ep_closed = 0;
    int is_i = 0;
    int prog_b = 0;
    int found_frame =
        vc1_parse_packet_info(pool->vc1_interlace, data, size, &has_ep, &ep_closed, &is_i, &prog_b);
    is_prog_b = prog_b != 0;
    if (found_frame) {
      if (pool->vc1_interlace) {
        start_new_gop = is_i && (has_ep || is_keyframe);
        closed_entry = has_ep ? (ep_closed != 0) : true;
      } else {
        start_new_gop = is_i != 0;
        closed_entry = has_ep ? (ep_closed != 0) : false;
      }
    } else {
      // ASF WVC1 without 00 00 01 0D start codes.
      start_new_gop = (is_keyframe != 0) && (size > 16);
      closed_entry = true;
    }
  } else {
    start_new_gop = (is_keyframe != 0) && (size > 16);
    closed_entry = true;
  }

  RawPacket pkt;
  pkt.pkt = av_packet_alloc();
  if (!pkt.pkt || av_new_packet(pkt.pkt, size) < 0) {
    return -1;
  }
  memcpy(pkt.pkt->data, data, (size_t)size);
  pkt.pkt->pts = pts;
  pkt.pts = pts;
  pkt.is_prog_b = is_prog_b;

  std::lock_guard<std::mutex> lock(pool->mu);
  if (pool->queued_packets >= kMaxQueuedPackets) {
    return 0;
  }
  if (pool->gops.empty() || start_new_gop) {
    if (!pool->gops.empty()) {
      pool->gops.back()->input_closed = true;
    }
    auto gop = std::make_shared<GopJob>();
    gop->gop_id = pool->next_gop_id++;
    gop->is_vc1_adv = pool->is_vc1_adv;
    gop->closed_entry = (gop->gop_id == 0) ? true : closed_entry;
    gop->open_gop_b_resolved = gop->closed_entry;
    pool->gops.push_back(gop);
  }
  auto& cur = pool->gops.back();
  if (is_prog_b) {
    pool->seen_b_frames = true;
  }
  cur->packets.push_back(std::move(pkt));
  cur->pts_queue.push_back(pts);
  cur->last_pts = pts;
  pool->queued_packets++;
  pool->work_cv.notify_all();
  pool->little_cv.notify_all();
  return 1;
}

int gop_pool_pop_frame(GopPool* opaque, AVFrame** out_frame, int64_t* out_pts) {
  GopPoolState* pool = (GopPoolState*)opaque;
  if (!pool || !out_frame || !out_pts) {
    return -1;
  }
  std::unique_lock<std::mutex> lock(pool->mu);
  for (;;) {
    if (pool->gops.empty()) {
      return pool->eos_submitted ? -1 : 0;
    }
    auto head = pool->gops.front();
    if (!head->open_gop_b_resolved) {
      resolve_open_gop_leading_b_locked(pool, head, lock);
      if (pool->gops.empty() || pool->gops.front().get() != head.get()) {
        continue;
      }
      if (!head->open_gop_b_resolved) {
        return 0;
      }
    }
    AVFrame* ready = NULL;
    bool consumed_empty_slot = false;
    if (!head->leading_frames.empty()) {
      ready = head->leading_frames.front();
      head->leading_frames.pop_front();
    } else if (!head->frames.empty()) {
      auto& slot = head->frames.front();
      if (!slot->ready) {
        return 0;
      }
      ready = slot->frame;
      slot->frame = NULL;
      head->frames.pop_front();
      if (!ready) {
        consumed_empty_slot = true;
      }
    }
    if (consumed_empty_slot) {
      if (!head->pts_queue.empty()) {
        head->pts_queue.pop_front();
      }
      pool->buffered_frames--;
      pool->work_cv.notify_all();
      pool->little_cv.notify_all();
      continue;
    }
    if (ready) {
      int64_t pts = head->last_pts;
      if (!head->pts_queue.empty()) {
        pts = head->pts_queue.front();
        head->pts_queue.pop_front();
      }
      pool->buffered_frames--;
      *out_frame = ready;
      *out_pts = pts;
      pool->work_cv.notify_all();
      pool->little_cv.notify_all();
      return 1;
    }
    if (head->done) {
      vc1_snapshot_free(pool->prev_tail_snap);
      pool->prev_tail_snap = head->tail_snap;
      head->tail_snap = NULL;
      pool->gops.pop_front();
      pool->work_cv.notify_all();
      pool->little_cv.notify_all();
      continue;
    }
    return 0;
  }
}

void gop_pool_flush(GopPool* opaque) {
  GopPoolState* pool = (GopPoolState*)opaque;
  if (!pool) {
    return;
  }
  std::unique_lock<std::mutex> lock(pool->mu);
  for (size_t i = 0; i < pool->gops.size(); ++i) {
    pool->gops[i]->aborted = true;
  }
  while (!pool->b_jobs.empty()) {
    vc1_snapshot_free(pool->b_jobs.front().b_snap);
    pool->b_jobs.pop_front();
    pool->little_b_inflight.fetch_sub(1, std::memory_order_relaxed);
  }
  pool->work_cv.notify_all();
  pool->little_cv.notify_all();
  pool->out_cv.wait(lock, [&] {
    return pool->active_workers == 0 && pool->active_little_b == 0;
  });
  pool->gops.clear();
  vc1_snapshot_free(pool->prev_tail_snap);
  pool->prev_tail_snap = NULL;
  pool->next_gop_id = 0;
  pool->queued_packets = 0;
  pool->buffered_frames = 0;
  pool->seen_b_frames = false;
  pool->eos_submitted = false;
  if (pool->open_gop_b_ctx) {
    avcodec_flush_buffers(pool->open_gop_b_ctx);
  }
}
