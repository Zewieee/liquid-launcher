#include <android/bitmap.h>
#include <jni.h>
#include <math.h>
#include <pthread.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

#if defined(__ARM_NEON) || defined(__ARM_NEON__)
#include <arm_neon.h>
#endif

typedef uint8_t (*IconKernel)(const int32_t*,int32_t*,int,int,int,int,int,int,int,int,int,int);

typedef struct {int32_t locations[11];float values[38];int32_t check_error;} VideoDraw;
typedef uint8_t (*VideoKernel)(const VideoDraw*);

// Reusable icon & plate-BFS scratch buffers guarded by s_scratch_lock across lp_icon,
// lp_transform_icon_bitmap, and lp_trim.
static pthread_mutex_t s_scratch_lock = PTHREAD_MUTEX_INITIALIZER;
static jint *s_icon_in = NULL;
static size_t s_icon_in_cap = 0;
static jint *s_icon_out = NULL;
static size_t s_icon_cap = 0;
static int32_t *s_plate_hist = NULL;      // 4 * 4096 ints (count, sumR, sumG, sumB)
static uint8_t *s_plate_visited = NULL;
static size_t s_plate_visited_cap = 0;
static int32_t *s_plate_queue = NULL;
static size_t s_plate_queue_cap = 0;

static int clear_exception(JNIEnv *e) {
    if ((*e)->ExceptionCheck(e)) {
        (*e)->ExceptionClear(e);
        return 1;
    }
    return 0;
}

static jint* ensure_scratch(jint **buf, size_t *cap, size_t count) {
    if (count == 0 || count > 4194304) return NULL;
    if (*cap < count || !*buf) {
        jint *next = (jint*)realloc(*buf, count * sizeof(jint));
        if (!next) return NULL;
        *buf = next;
        *cap = count;
    }
    return *buf;
}

static uint8_t* ensure_u8_scratch(uint8_t **buf, size_t *cap, size_t count) {
    if (count == 0 || count > 4194304) return NULL;
    if (*cap < count || !*buf) {
        uint8_t *next = (uint8_t*)realloc(*buf, count);
        if (!next) return NULL;
        *buf = next;
        *cap = count;
    }
    return *buf;
}

static int32_t* ensure_i32_scratch(int32_t **buf, size_t *cap, size_t count) {
    if (count == 0 || count > 4194304) return NULL;
    if (*cap < count || !*buf) {
        int32_t *next = (int32_t*)realloc(*buf, count * sizeof(int32_t));
        if (!next) return NULL;
        *buf = next;
        *cap = count;
    }
    return *buf;
}

void lp_trim(void) {
    pthread_mutex_lock(&s_scratch_lock);
    free(s_icon_in);
    s_icon_in = NULL;
    s_icon_in_cap = 0;
    free(s_icon_out);
    s_icon_out = NULL;
    s_icon_cap = 0;
    free(s_plate_hist);
    s_plate_hist = NULL;
    free(s_plate_visited);
    s_plate_visited = NULL;
    s_plate_visited_cap = 0;
    free(s_plate_queue);
    s_plate_queue = NULL;
    s_plate_queue_cap = 0;
    pthread_mutex_unlock(&s_scratch_lock);
}

jboolean lp_video(JNIEnv *e,jint program,jint position,jint source,jint next,jint source_matrix,
        jint next_matrix,jint blend_uniform,jint crop_uniform,jint flip_uniform,jint texture,jint next_texture,
        jfloatArray matrix,jfloatArray second_matrix,jfloatArray crop,jfloat blend,jfloat flip,
        jboolean check_error,VideoKernel kernel) {
    if (!e || !kernel || !matrix || !second_matrix || !crop) return JNI_FALSE;
    if ((*e)->GetArrayLength(e,matrix)<16 || (*e)->GetArrayLength(e,second_matrix)<16
        || (*e)->GetArrayLength(e,crop)<4) {
        clear_exception(e);
        return JNI_FALSE;
    }
    VideoDraw draw={{program,position,source,next,source_matrix,next_matrix,
        blend_uniform,crop_uniform,flip_uniform,texture,next_texture},{0},check_error};
    (*e)->GetFloatArrayRegion(e,matrix,0,16,draw.values);
    if (clear_exception(e)) return JNI_FALSE;
    (*e)->GetFloatArrayRegion(e,second_matrix,0,16,draw.values+16);
    if (clear_exception(e)) return JNI_FALSE;
    (*e)->GetFloatArrayRegion(e,crop,0,4,draw.values+32);
    if (clear_exception(e)) return JNI_FALSE;
    draw.values[36]=blend;draw.values[37]=flip;
    jboolean ok=kernel(&draw);
    return clear_exception(e) ? JNI_FALSE : ok;
}

static int valid(int w,int h,jsize len) {
    return w>0 && h>0 && (int64_t)w*h<=4194304 && (int64_t)w*h<=len;
}

// Copy via GetIntArrayRegion (zero ART heap pinning); commit output only after Rust kernel succeeds.
jboolean lp_icon(JNIEnv *e,jintArray pixels,jint w,jint h,jint color,jboolean transparent,
        jboolean glass,jboolean found,jint r,jint g,jint b,IconKernel kernel) {
    if (!e || !kernel || !pixels) return JNI_FALSE;
    jsize len=(*e)->GetArrayLength(e,pixels);
    if (clear_exception(e) || !valid(w,h,len) || len>4194304
        || r<0 || r>255 || g<0 || g>255 || b<0 || b>255) return JNI_FALSE;
    pthread_mutex_lock(&s_scratch_lock);
    jint *in=ensure_scratch(&s_icon_in,&s_icon_in_cap,(size_t)len);
    jint *out=ensure_scratch(&s_icon_out,&s_icon_cap,(size_t)len);
    jboolean ok=JNI_FALSE;
    if (in && out) {
        (*e)->GetIntArrayRegion(e,pixels,0,len,in);
        if (!clear_exception(e)) {
            memcpy(out,in,(size_t)len*sizeof(jint));
            ok=kernel(in,out,len,w,h,color,transparent,glass,found,r,g,b);
            if (ok) (*e)->SetIntArrayRegion(e,pixels,0,len,out);
            if (clear_exception(e)) ok=JNI_FALSE;
        }
    }
    pthread_mutex_unlock(&s_scratch_lock);
    return ok;
}

// =============================================================================
// Fused Shamsi.findPlate + RustPixels.recolour directly on locked AndroidBitmap
// =============================================================================

static inline int lp_plate_contrast(int32_t px, int pr, int pg, int pb) {
    int dr = ((px >> 16) & 255) - pr; if (dr < 0) dr = -dr;
    int dg = ((px >> 8) & 255) - pg;  if (dg < 0) dg = -dg;
    int db = (px & 255) - pb;         if (db < 0) db = -db;
    int m = dg > db ? dg : db;
    return dr > m ? dr : m;
}

static inline int lp_plate_sample(int32_t px, int32_t *hc, int32_t *hr, int32_t *hg, int32_t *hb) {
    uint32_t a = ((uint32_t)px) >> 24;
    if (a < 220u) return 0;
    int r = (px >> 16) & 255;
    int g = (px >> 8) & 255;
    int b = px & 255;
    int bin = ((r >> 4) << 8) | ((g >> 4) << 4) | (b >> 4);
    hc[bin]++;
    hr[bin] += r;
    hg[bin] += g;
    hb[bin] += b;
    return 1;
}

static inline int lp_plate_edge_sample(const int32_t *px, int len, int idx, int step, int max_steps,
                                       int32_t *hc, int32_t *hr, int32_t *hg, int32_t *hb) {
    for (int k = 0; k < max_steps && idx >= 0 && idx < len; k++, idx += step) {
        if ((((uint32_t)px[idx]) >> 24) >= 220u) {
            return lp_plate_sample(px[idx], hc, hr, hg, hb);
        }
    }
    return 0;
}

static inline int lp_plate_seed(const int32_t *px, uint8_t *visited, int32_t *queue, int tail,
                                int idx, int pr, int pg, int pb) {
    if (!visited[idx]) {
        int32_t p = px[idx];
        uint32_t a = ((uint32_t)p) >> 24;
        if (a <= 8u || lp_plate_contrast(p, pr, pg, pb) <= 40) {
            visited[idx] = 1;
            queue[tail++] = idx;
        }
    }
    return tail;
}

// 100% integer-exact port of Shamsi.findPlate(II[I) using reusable native scratch buffers.
static void lp_find_plate(int w, int h, const int32_t *px, int len,
                          int32_t *hist_all, uint8_t *visited, int32_t *queue,
                          int *out_found, int *out_r, int *out_g, int *out_b) {
    *out_found = 0; *out_r = 0; *out_g = 0; *out_b = 0;
    int visible = 0;
    for (int i = 0; i < len; i++) {
        if ((((uint32_t)px[i]) >> 24) > 16u) visible++;
    }
    if (visible == 0) return;

    memset(hist_all, 0, 4 * 4096 * sizeof(int32_t));
    int32_t *hc = hist_all;
    int32_t *hr = hist_all + 4096;
    int32_t *hg = hist_all + 8192;
    int32_t *hb = hist_all + 12288;

    int sampled = 0;
    for (int x = 0; x < w; x++) {
        sampled += lp_plate_sample(px[x], hc, hr, hg, hb);
        if (h > 1) sampled += lp_plate_sample(px[(h - 1) * w + x], hc, hr, hg, hb);
    }
    for (int y = 1; y < h - 1; y++) {
        sampled += lp_plate_sample(px[y * w], hc, hr, hg, hb);
        if (w > 1) sampled += lp_plate_sample(px[y * w + w - 1], hc, hr, hg, hb);
    }

    int perim = 2 * w + 2 * h - 4;
    if (perim < 1) perim = 1;
    if (sampled < (perim / 5) && (float)visible > (float)len * 0.45f) {
        int steps_y = (h / 4) > 1 ? (h / 4) : 1;
        for (int x = 0; x < w; x++) {
            sampled += lp_plate_edge_sample(px, len, x, w, steps_y, hc, hr, hg, hb);
            sampled += lp_plate_edge_sample(px, len, (h - 1) * w + x, -w, steps_y, hc, hr, hg, hb);
        }
        int steps_x = (w / 4) > 1 ? (w / 4) : 1;
        for (int y = 0; y < h; y++) {
            sampled += lp_plate_edge_sample(px, len, y * w, 1, steps_x, hc, hr, hg, hb);
            sampled += lp_plate_edge_sample(px, len, y * w + w - 1, -1, steps_x, hc, hr, hg, hb);
        }
    }

    int best = 0;
    for (int i = 1; i < 4096; i++) {
        if (hc[i] > hc[best]) best = i;
    }
    if (sampled < 8 || (float)hc[best] < (float)sampled * 0.28f) return;

    int cnt = hc[best];
    int pr = hr[best] / cnt;
    int pg = hg[best] / cnt;
    int pb = hb[best] / cnt;

    memset(visited, 0, (size_t)len);
    int tail = 0;
    int last_row = (h - 1) * w;
    for (int x = 0; x < w; x++) {
        tail = lp_plate_seed(px, visited, queue, tail, x, pr, pg, pb);
        tail = lp_plate_seed(px, visited, queue, tail, last_row + x, pr, pg, pb);
    }
    for (int y = 1; y < h - 1; y++) {
        int row = y * w;
        tail = lp_plate_seed(px, visited, queue, tail, row, pr, pg, pb);
        tail = lp_plate_seed(px, visited, queue, tail, row + w - 1, pr, pg, pb);
    }

    int head = 0;
    while (head < tail) {
        int idx = queue[head++];
        int x = idx % w;
        if (x > 0) tail = lp_plate_seed(px, visited, queue, tail, idx - 1, pr, pg, pb);
        if (x + 1 < w) tail = lp_plate_seed(px, visited, queue, tail, idx + 1, pr, pg, pb);
        if (idx >= w) tail = lp_plate_seed(px, visited, queue, tail, idx - w, pr, pg, pb);
        if (idx + w < len) tail = lp_plate_seed(px, visited, queue, tail, idx + w, pr, pg, pb);
    }

    int flooded_vis = 0;
    int fg_contrast = 0;
    for (int i = 0; i < len; i++) {
        int32_t p = px[i];
        if ((((uint32_t)p) >> 24) <= 16u) continue;
        if (visited[i]) flooded_vis++;
        if (lp_plate_contrast(p, pr, pg, pb) > 40) fg_contrast++;
    }
    int min_fg = (len / 100) > 4 ? (len / 100) : 4;
    int found = ((float)flooded_vis > (float)visible * 0.12f && fg_contrast >= min_fg) ? 1 : 0;
    *out_found = found;
    *out_r = pr;
    *out_g = pg;
    *out_b = pb;
}

static inline uint8_t lp_skia_mul_div255_round(uint32_t c, uint32_t a) {
    uint32_t prod = c * a + 128u;
    return (uint8_t)((prod + (prod >> 8)) >> 8);
}

jboolean lp_transform_icon_bitmap(JNIEnv *e, jobject bitmap, jint color, jboolean transparent,
                                  jboolean glass, jboolean premultiplied, IconKernel kernel) {
    if (!e || !bitmap || !kernel) return JNI_FALSE;
    AndroidBitmapInfo info;
    if (AndroidBitmap_getInfo(e, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS
            || info.format != ANDROID_BITMAP_FORMAT_RGBA_8888) {
        return JNI_FALSE;
    }
    size_t w = (size_t)info.width;
    size_t h = (size_t)info.height;
    size_t stride = (size_t)info.stride;
    if (w == 0 || h == 0 || w > 4096 || h > 4096) return JNI_FALSE;
    size_t len = w * h;
    if (len == 0 || len > 4194304 || w * 4 > stride) return JNI_FALSE;

    void *addr = NULL;
    if (AndroidBitmap_lockPixels(e, bitmap, &addr) != ANDROID_BITMAP_RESULT_SUCCESS || !addr) {
        return JNI_FALSE;
    }

    jboolean ok = JNI_FALSE;
    pthread_mutex_lock(&s_scratch_lock);
    jint *in = ensure_scratch(&s_icon_in, &s_icon_in_cap, len);
    jint *out = ensure_scratch(&s_icon_out, &s_icon_cap, len);
    uint8_t *visited = ensure_u8_scratch(&s_plate_visited, &s_plate_visited_cap, len);
    int32_t *queue = ensure_i32_scratch(&s_plate_queue, &s_plate_queue_cap, len);
    if (!s_plate_hist) {
        s_plate_hist = (int32_t*)malloc(4 * 4096 * sizeof(int32_t));
    }

    if (in && out && visited && queue && s_plate_hist) {
        uint8_t *base = (uint8_t*)addr;
        for (size_t y = 0; y < h; y++) {
            const uint8_t *row = base + y * stride;
            jint *dst_in = in + y * w;
            for (size_t x = 0; x < w; x++) {
                uint32_t a = row[x * 4 + 3];
                if (a == 0u) {
                    dst_in[x] = 0;
                } else if (a == 255u || !premultiplied) {
                    uint32_t r = row[x * 4];
                    uint32_t g = row[x * 4 + 1];
                    uint32_t b = row[x * 4 + 2];
                    dst_in[x] = (jint)((a << 24) | (r << 16) | (g << 8) | b);
                } else {
                    float scale = 255.0f / (float)a;
                    uint32_t r = (uint32_t)(row[x * 4] * scale + 0.5f);
                    uint32_t g = (uint32_t)(row[x * 4 + 1] * scale + 0.5f);
                    uint32_t b = (uint32_t)(row[x * 4 + 2] * scale + 0.5f);
                    if (r > 255u) r = 255u;
                    if (g > 255u) g = 255u;
                    if (b > 255u) b = 255u;
                    dst_in[x] = (jint)((a << 24) | (r << 16) | (g << 8) | b);
                }
            }
        }

        int found = 0, pr = 0, pg = 0, pb = 0;
        lp_find_plate((int)w, (int)h, in, (int)len, s_plate_hist, visited, queue, &found, &pr, &pg, &pb);
        ok = kernel(in, out, (int)len, (int)w, (int)h, color, transparent, glass, found, pr, pg, pb);
        if (ok) {
            for (size_t y = 0; y < h; y++) {
                uint8_t *row = base + y * stride;
                const jint *src_out = out + y * w;
                for (size_t x = 0; x < w; x++) {
                    uint32_t px = (uint32_t)src_out[x];
                    uint32_t a = px >> 24;
                    if (a == 0u) {
                        memset(row + x * 4, 0, 4);
                    } else if (a == 255u || !premultiplied) {
                        row[x * 4]     = (uint8_t)((px >> 16) & 255u);
                        row[x * 4 + 1] = (uint8_t)((px >> 8) & 255u);
                        row[x * 4 + 2] = (uint8_t)(px & 255u);
                        row[x * 4 + 3] = (uint8_t)a;
                    } else {
                        row[x * 4]     = lp_skia_mul_div255_round((px >> 16) & 255u, a);
                        row[x * 4 + 1] = lp_skia_mul_div255_round((px >> 8) & 255u, a);
                        row[x * 4 + 2] = lp_skia_mul_div255_round(px & 255u, a);
                        row[x * 4 + 3] = (uint8_t)a;
                    }
                }
            }
        }
    }
    pthread_mutex_unlock(&s_scratch_lock);
    AndroidBitmap_unlockPixels(e, bitmap);
    return clear_exception(e) ? JNI_FALSE : ok;
}

// =============================================================================
// ARM NEON Box Blur, Fused Veil Dim, 3x3 Unsharp Mask, and 18-Effect PhotoFx
// =============================================================================

uint8_t lp_check_opaque_rgba(const uint8_t *base, size_t stride, size_t width, size_t height) {
    if (!base || width == 0 || height == 0) return 0;
#if defined(__ARM_NEON) || defined(__ARM_NEON__)
    uint32x4_t acc = vdupq_n_u32(0xffffffffu);
    for (size_t y = 0; y < height; y++) {
        const uint8_t *row = base + y * stride;
        size_t x = 0;
        for (; x + 4 <= width; x += 4) {
            uint32x4_t px = vreinterpretq_u32_u8(vld1q_u8(row + x * 4));
            acc = vandq_u32(acc, px);
        }
        uint32_t tail = 0xffffffffu;
        for (; x < width; x++) {
            uint32_t w;
            memcpy(&w, row + x * 4, 4);
            tail &= w;
        }
        if ((tail & 0xff000000u) != 0xff000000u) return 0;
    }
    uint32x2_t folded = vand_u32(vget_low_u32(acc), vget_high_u32(acc));
    uint32_t all = vget_lane_u32(folded, 0) & vget_lane_u32(folded, 1);
    return (all & 0xff000000u) == 0xff000000u ? 1 : 0;
#else
    for (size_t y = 0; y < height; y++) {
        const uint8_t *row = base + y * stride;
        for (size_t x = 0; x < width; x++) {
            if (row[x * 4 + 3] != 255) return 0;
        }
    }
    return 1;
#endif
}

#if defined(__ARM_NEON) || defined(__ARM_NEON__)
static inline uint8x8_t lp_div8_neon(uint16x8_t sums, uint32_t magic) {
    uint32x4_t lo32 = vmovl_u16(vget_low_u16(sums));
    uint32x4_t hi32 = vmovl_u16(vget_high_u16(sums));
    uint32x4_t qlo = vshrq_n_u32(vmulq_n_u32(lo32, magic), 24);
    uint32x4_t qhi = vshrq_n_u32(vmulq_n_u32(hi32, magic), 24);
    uint16x8_t q16 = vcombine_u16(vmovn_u32(qlo), vmovn_u32(qhi));
    return vmovn_u16(q16);
}

static inline uint8x8_t lp_pack2px_neon(const uint8_t *p0, const uint8_t *p1) {
    uint32_t a, b;
    memcpy(&a, p0, 4);
    memcpy(&b, p1, 4);
    uint32x2_t pair = vset_lane_u32(b, vdup_n_u32(a), 1);
    return vreinterpret_u8_u32(pair);
}

static inline void lp_store2px_neon(uint8_t *d0, uint8_t *d1, uint8x8_t avg8) {
    uint32x2_t pair = vreinterpret_u32_u8(avg8);
    uint32_t v0 = vget_lane_u32(pair, 0);
    uint32_t v1 = vget_lane_u32(pair, 1);
    memcpy(d0, &v0, 4);
    memcpy(d1, &v1, 4);
}

// Bit-exact match for Java Math.max(0, Math.min(255, Math.round(v))) across all IEEE-754 floats.
static inline uint32x4_t lp_clamp_round_u32_neon(float32x4_t v) {
    const float32x4_t zero = vdupq_n_f32(0.0f);
    const float32x4_t maxv = vdupq_n_f32(255.0f);
    uint32x4_t pos_mask = vcgtq_f32(v, zero);
    float32x4_t clamped = vminq_f32(vbslq_f32(pos_mask, v, zero), maxv);
    int32x4_t base = vcvtq_s32_f32(clamped);
    float32x4_t frac = vsubq_f32(clamped, vcvtq_f32_s32(base));
    uint32x4_t ge_half = vcgeq_f32(frac, vdupq_n_f32(0.5f));
    int32x4_t bump = vandq_s32(vreinterpretq_s32_u32(ge_half), vdupq_n_s32(1));
    int32x4_t rounded = vminq_s32(vaddq_s32(base, bump), vdupq_n_s32(255));
    return vreinterpretq_u32_s32(rounded);
}
#endif

static void lp_blur_horiz(const uint8_t *src_base, size_t src_stride, uint8_t *temp,
                          size_t width, size_t height, size_t radius) {
    const size_t row_bytes = width * 4;
    const uint32_t div = (uint32_t)(radius * 2 + 1);
    const uint32_t magic = ((1u << 24) / div) + 1u;
    size_t y = 0;

#if defined(__ARM_NEON) || defined(__ARM_NEON__)
    // 4-row parallel NEON horizontal pass with branchless interior loop
    for (; y + 3 < height; y += 4) {
        const uint8_t *r0 = src_base + y * src_stride;
        const uint8_t *r1 = r0 + src_stride;
        const uint8_t *r2 = r1 + src_stride;
        const uint8_t *r3 = r2 + src_stride;
        uint8_t *t0 = temp + y * row_bytes;
        uint8_t *t1 = t0 + row_bytes;
        uint8_t *t2 = t1 + row_bytes;
        uint8_t *t3 = t2 + row_bytes;

        uint16x8_t s01 = vdupq_n_u16(0);
        uint16x8_t s23 = vdupq_n_u16(0);
        for (size_t k = 0; k < (size_t)div; k++) {
            size_t kx = (k > radius ? k - radius : 0);
            if (kx >= width) kx = width - 1;
            size_t off = kx * 4;
            s01 = vaddw_u8(s01, lp_pack2px_neon(r0 + off, r1 + off));
            s23 = vaddw_u8(s23, lp_pack2px_neon(r2 + off, r3 + off));
        }

        size_t x = 0;
        size_t left_end = radius < width ? radius : width;
        size_t mid_end = (width > radius + 1) ? (width - radius - 1) : 0;

        for (; x < left_end; x++) {
            size_t out_off = x * 4;
            lp_store2px_neon(t0 + out_off, t1 + out_off, lp_div8_neon(s01, magic));
            lp_store2px_neon(t2 + out_off, t3 + out_off, lp_div8_neon(s23, magic));
            size_t add_x = x + radius + 1;
            if (add_x >= width) add_x = width - 1;
            size_t add_off = add_x * 4;
            s01 = vsubw_u8(vaddw_u8(s01, lp_pack2px_neon(r0 + add_off, r1 + add_off)), lp_pack2px_neon(r0, r1));
            s23 = vsubw_u8(vaddw_u8(s23, lp_pack2px_neon(r2 + add_off, r3 + add_off)), lp_pack2px_neon(r2, r3));
        }

        for (; x < mid_end; x++) {
            size_t out_off = x * 4;
            lp_store2px_neon(t0 + out_off, t1 + out_off, lp_div8_neon(s01, magic));
            lp_store2px_neon(t2 + out_off, t3 + out_off, lp_div8_neon(s23, magic));
            size_t add_off = (x + radius + 1) * 4;
            size_t rem_off = (x - radius) * 4;
            s01 = vsubw_u8(vaddw_u8(s01, lp_pack2px_neon(r0 + add_off, r1 + add_off)),
                           lp_pack2px_neon(r0 + rem_off, r1 + rem_off));
            s23 = vsubw_u8(vaddw_u8(s23, lp_pack2px_neon(r2 + add_off, r3 + add_off)),
                           lp_pack2px_neon(r2 + rem_off, r3 + rem_off));
        }

        const size_t last_off = (width - 1) * 4;
        for (; x < width; x++) {
            size_t out_off = x * 4;
            lp_store2px_neon(t0 + out_off, t1 + out_off, lp_div8_neon(s01, magic));
            lp_store2px_neon(t2 + out_off, t3 + out_off, lp_div8_neon(s23, magic));
            size_t rem_off = (x > radius ? (x - radius) : 0) * 4;
            s01 = vsubw_u8(vaddw_u8(s01, lp_pack2px_neon(r0 + last_off, r1 + last_off)),
                           lp_pack2px_neon(r0 + rem_off, r1 + rem_off));
            s23 = vsubw_u8(vaddw_u8(s23, lp_pack2px_neon(r2 + last_off, r3 + last_off)),
                           lp_pack2px_neon(r2 + rem_off, r3 + rem_off));
        }
    }
#endif

    for (; y < height; y++) {
        const uint8_t *r0 = src_base + y * src_stride;
        uint8_t *t0 = temp + y * row_bytes;
        uint32_t sums[4] = {0, 0, 0, 0};
        for (size_t k = 0; k < (size_t)div; k++) {
            size_t kx = (k > radius ? k - radius : 0);
            if (kx >= width) kx = width - 1;
            const uint8_t *p = r0 + kx * 4;
            sums[0] += p[0]; sums[1] += p[1]; sums[2] += p[2]; sums[3] += p[3];
        }
        for (size_t x = 0; x < width; x++) {
            uint8_t *d = t0 + x * 4;
            d[0] = (uint8_t)((sums[0] * magic) >> 24);
            d[1] = (uint8_t)((sums[1] * magic) >> 24);
            d[2] = (uint8_t)((sums[2] * magic) >> 24);
            d[3] = (uint8_t)((sums[3] * magic) >> 24);
            size_t add_x = x + radius + 1;
            if (add_x >= width) add_x = width - 1;
            size_t rem_x = x > radius ? (x - radius) : 0;
            const uint8_t *pa = r0 + add_x * 4;
            const uint8_t *pm = r0 + rem_x * 4;
            sums[0] = sums[0] + pa[0] - pm[0];
            sums[1] = sums[1] + pa[1] - pm[1];
            sums[2] = sums[2] + pa[2] - pm[2];
            sums[3] = sums[3] + pa[3] - pm[3];
        }
    }
}

static void lp_blur_vert(const uint8_t *temp, uint8_t *dst_base, size_t dst_stride,
                         uint16_t *col_sums, size_t width, size_t height, size_t radius) {
    const size_t row_bytes = width * 4;
    const uint32_t div = (uint32_t)(radius * 2 + 1);
    const uint32_t magic = ((1u << 24) / div) + 1u;
    memset(col_sums, 0, row_bytes * sizeof(uint16_t));

    for (size_t k = 0; k < (size_t)div; k++) {
        size_t ky = (k > radius ? k - radius : 0);
        if (ky >= height) ky = height - 1;
        const uint8_t *row = temp + ky * row_bytes;
        size_t i = 0;
#if defined(__ARM_NEON) || defined(__ARM_NEON__)
        for (; i + 16 <= row_bytes; i += 16) {
            uint8x16_t r16 = vld1q_u8(row + i);
            uint16x8_t s0 = vld1q_u16(col_sums + i);
            uint16x8_t s1 = vld1q_u16(col_sums + i + 8);
            vst1q_u16(col_sums + i, vaddw_u8(s0, vget_low_u8(r16)));
            vst1q_u16(col_sums + i + 8, vaddw_u8(s1, vget_high_u8(r16)));
        }
#endif
        for (; i < row_bytes; i++) {
            col_sums[i] = (uint16_t)(col_sums[i] + row[i]);
        }
    }

    for (size_t y = 0; y < height; y++) {
        uint8_t *dst_row = dst_base + y * dst_stride;
        size_t add_y = y + radius + 1;
        if (add_y >= height) add_y = height - 1;
        size_t rem_y = y > radius ? (y - radius) : 0;
        const uint8_t *add_row = temp + add_y * row_bytes;
        const uint8_t *rem_row = temp + rem_y * row_bytes;

        size_t i = 0;
#if defined(__ARM_NEON) || defined(__ARM_NEON__)
        for (; i + 16 <= row_bytes; i += 16) {
            uint16x8_t s0 = vld1q_u16(col_sums + i);
            uint16x8_t s1 = vld1q_u16(col_sums + i + 8);
            uint8x8_t avg0 = lp_div8_neon(s0, magic);
            uint8x8_t avg1 = lp_div8_neon(s1, magic);
            vst1q_u8(dst_row + i, vcombine_u8(avg0, avg1));

            uint8x16_t a16 = vld1q_u8(add_row + i);
            uint8x16_t m16 = vld1q_u8(rem_row + i);
            vst1q_u16(col_sums + i, vsubw_u8(vaddw_u8(s0, vget_low_u8(a16)), vget_low_u8(m16)));
            vst1q_u16(col_sums + i + 8, vsubw_u8(vaddw_u8(s1, vget_high_u8(a16)), vget_high_u8(m16)));
        }
#endif
        for (; i < row_bytes; i++) {
            dst_row[i] = (uint8_t)(((uint32_t)col_sums[i] * magic) >> 24);
            col_sums[i] = (uint16_t)((col_sums[i] + add_row[i]) - rem_row[i]);
        }
    }
}

void lp_blur_stage_neon(uint8_t *pixels_ptr, size_t stride, uint8_t *temp, uint16_t *col_sums,
                        size_t width, size_t height, size_t radius, size_t passes) {
    for (size_t p = 0; p < passes; p++) {
        lp_blur_horiz(pixels_ptr, stride, temp, width, height, radius);
        lp_blur_vert(temp, pixels_ptr, stride, col_sums, width, height, radius);
    }
}

// Fused Skia SRC_OVER veil blend (e.g. 0x48000000) in 8-pixel (32-byte) ARM NEON vectors.
void lp_dim_rgba_neon(uint8_t *pixels_ptr, size_t stride, size_t width, size_t height, uint32_t dim_argb) {
    uint32_t dim_a = (dim_argb >> 24) & 255u;
    if (dim_a == 0u) return;
    uint8_t sr = lp_skia_mul_div255_round((dim_argb >> 16) & 255u, dim_a);
    uint8_t sg = lp_skia_mul_div255_round((dim_argb >> 8) & 255u, dim_a);
    uint8_t sb = lp_skia_mul_div255_round(dim_argb & 255u, dim_a);
    uint8_t inv_a = (uint8_t)(255u - dim_a);

#if defined(__ARM_NEON) || defined(__ARM_NEON__)
    uint8x8_t v_inv = vdup_n_u8(inv_a);
    uint8x8_t v_sr[3] = {vdup_n_u8(sr), vdup_n_u8(sg), vdup_n_u8(sb)};
    uint16x8_t v_half = vdupq_n_u16(128);
    uint8x8_t v_ff = vdup_n_u8(255);
#endif

    for (size_t y = 0; y < height; y++) {
        uint8_t *row = pixels_ptr + y * stride;
        size_t x = 0;
#if defined(__ARM_NEON) || defined(__ARM_NEON__)
        for (; x + 8 <= width; x += 8) {
            uint8x8x4_t px = vld4_u8(row + x * 4);
            for (int c = 0; c < 3; c++) {
                uint16x8_t prod = vaddq_u16(vmull_u8(px.val[c], v_inv), v_half);
                uint8x8_t scaled = vshrn_n_u16(vaddq_u16(prod, vshrq_n_u16(prod, 8)), 8);
                px.val[c] = vqadd_u8(scaled, v_sr[c]);
            }
            px.val[3] = v_ff;
            vst4_u8(row + x * 4, px);
        }
#endif
        for (; x < width; x++) {
            uint8_t *p = row + x * 4;
            uint32_t r = (uint32_t)sr + lp_skia_mul_div255_round(p[0], inv_a);
            uint32_t g = (uint32_t)sg + lp_skia_mul_div255_round(p[1], inv_a);
            uint32_t b = (uint32_t)sb + lp_skia_mul_div255_round(p[2], inv_a);
            p[0] = (uint8_t)(r > 255u ? 255u : r);
            p[1] = (uint8_t)(g > 255u ? 255u : g);
            p[2] = (uint8_t)(b > 255u ? 255u : b);
            p[3] = 255u;
        }
    }
}

static inline uint8_t lp_clamp_round_scalar(float v) {
    if (!(v > 0.0f)) return 0;
    if (v >= 255.0f) return 255;
    int base = (int)v;
    int res = base + ((v - (float)base) >= 0.5f ? 1 : 0);
    return (uint8_t)(res > 255 ? 255 : res);
}

static inline void lp_sharpen_1px(const uint8_t *prev, const uint8_t *curr, const uint8_t *next,
                                  uint8_t *dst_px, size_t xm1, size_t x, size_t xp1, float amount) {
    const uint8_t *p00 = prev + xm1 * 4, *p01 = prev + x * 4, *p02 = prev + xp1 * 4;
    const uint8_t *p10 = curr + xm1 * 4, *ctr = curr + x * 4, *p12 = curr + xp1 * 4;
    const uint8_t *p20 = next + xm1 * 4, *p21 = next + x * 4, *p22 = next + xp1 * 4;
    for (int c = 0; c < 3; c++) {
        int sum = (int)p00[c] + (int)p01[c] + (int)p02[c]
                + (int)p10[c]               + (int)p12[c]
                + (int)p20[c] + (int)p21[c] + (int)p22[c];
        float cf = (float)ctr[c];
        float diff = cf - (float)sum * 0.125f;
        dst_px[c] = lp_clamp_round_scalar(cf + amount * diff);
    }
    dst_px[3] = ctr[3];
}

// Bit-exact 3-row rotating ARM NEON 3x3 unsharp mask (reuses 3 * width * 4 bytes of row_scratch).
void lp_sharpen_neon(uint8_t *pixels_ptr, size_t stride, uint8_t *row_scratch,
                     size_t width, size_t height, float amount) {
    if (!pixels_ptr || !row_scratch || width < 3 || height < 3 || !(amount > 0.0f)) return;
    const size_t row_bytes = width * 4;
    uint8_t *prev = row_scratch;
    uint8_t *curr = row_scratch + row_bytes;
    uint8_t *next = row_scratch + 2 * row_bytes;

    memcpy(curr, pixels_ptr, row_bytes);
    memcpy(prev, curr, row_bytes);
    memcpy(next, pixels_ptr + stride, row_bytes);

    for (size_t y = 0; y < height; y++) {
        uint8_t *dst_row = pixels_ptr + y * stride;
        lp_sharpen_1px(prev, curr, next, dst_row, 0, 0, 1, amount);

        size_t x = 1;
#if defined(__ARM_NEON) || defined(__ARM_NEON__)
        // Load 8 contiguous deinterleaved pixels starting at x - 1 via 3 vld4_u8 ops!
        for (; x + 7 <= width; x += 4) {
            uint8x8x4_t rp = vld4_u8(prev + (x - 1) * 4);
            uint8x8x4_t rc = vld4_u8(curr + (x - 1) * 4);
            uint8x8x4_t rn = vld4_u8(next + (x - 1) * 4);

            uint32x4_t out_ch[3];
            for (int c = 0; c < 3; c++) {
                uint8x8_t p_l = rp.val[c];
                uint8x8_t p_m = vext_u8(rp.val[c], rp.val[c], 1);
                uint8x8_t p_r = vext_u8(rp.val[c], rp.val[c], 2);

                uint8x8_t c_l = rc.val[c];
                uint8x8_t c_m = vext_u8(rc.val[c], rc.val[c], 1);
                uint8x8_t c_r = vext_u8(rc.val[c], rc.val[c], 2);

                uint8x8_t n_l = rn.val[c];
                uint8x8_t n_m = vext_u8(rn.val[c], rn.val[c], 1);
                uint8x8_t n_r = vext_u8(rn.val[c], rn.val[c], 2);

                uint16x8_t sum = vaddl_u8(p_l, p_m);
                sum = vaddw_u8(sum, p_r);
                sum = vaddw_u8(sum, c_l);
                sum = vaddw_u8(sum, c_r);
                sum = vaddw_u8(sum, n_l);
                sum = vaddw_u8(sum, n_m);
                sum = vaddw_u8(sum, n_r);

                float32x4_t sum_f = vcvtq_f32_u32(vmovl_u16(vget_low_u16(sum)));
                float32x4_t ctr_f = vcvtq_f32_u32(vmovl_u16(vget_low_u16(vmovl_u8(c_m))));
                float32x4_t diff = vsubq_f32(ctr_f, vmulq_n_f32(sum_f, 0.125f));
                float32x4_t val = vaddq_f32(ctr_f, vmulq_n_f32(diff, amount));
                out_ch[c] = lp_clamp_round_u32_neon(val);
            }
            uint8x8_t a_m = vext_u8(rc.val[3], rc.val[3], 1);
            uint32x4_t a32 = vshlq_n_u32(vmovl_u16(vget_low_u16(vmovl_u8(a_m))), 24);
            uint32x4_t packed = vorrq_u32(
                vorrq_u32(out_ch[0], vshlq_n_u32(out_ch[1], 8)),
                vorrq_u32(vshlq_n_u32(out_ch[2], 16), a32));
            vst1q_u8(dst_row + x * 4, vreinterpretq_u8_u32(packed));
        }
#endif
        for (; x < width; x++) {
            size_t xp1 = (x + 1 < width) ? (x + 1) : (width - 1);
            lp_sharpen_1px(prev, curr, next, dst_row + x * 4, x - 1, x, xp1, amount);
        }

        if (y + 1 < height) {
            uint8_t *recycled = prev;
            prev = curr;
            curr = next;
            next = recycled;
            if (y + 2 < height) {
                memcpy(next, pixels_ptr + (y + 2) * stride, row_bytes);
            } else {
                memcpy(next, curr, row_bytes);
            }
        }
    }
}

// =============================================================================
// PhotoFx 18-Effect Planar 4-Pixel ARM NEON Engine (Zero Java Heap int[])
// =============================================================================

static inline float lp_fx_channel(float p, float q, float t) {
    if (t < 0.0f) t += 1.0f;
    if (t > 1.0f) t -= 1.0f;
    if (t < (1.0f / 6.0f)) return p + (q - p) * 6.0f * t;
    if (t < 0.5f) return q;
    if (t < (2.0f / 3.0f)) return p + (q - p) * ((2.0f / 3.0f) - t) * 6.0f;
    return p;
}

static inline void lp_fx_hue_1px(float *r_io, float *g_io, float *b_io, float shift) {
    float r = *r_io, g = *g_io, b = *b_io;
    float maxv = g > b ? g : b; if (r > maxv) maxv = r;
    float minv = g < b ? g : b; if (r < minv) minv = r;
    float sum = maxv + minv;
    float l = sum * 0.5f;
    float h = 0.0f, s = 0.0f;
    if (maxv != minv) {
        float d = maxv - minv;
        float denom = (l > 0.5f) ? (2.0f - maxv - minv) : sum;
        s = d / denom;
        if (maxv == r) {
            h = (g - b) / d + (g < b ? 6.0f : 0.0f);
        } else if (maxv == g) {
            h = (b - r) / d + 2.0f;
        } else {
            h = (r - g) / d + 4.0f;
        }
        h /= 6.0f;
    }
    h = fmodf(h + shift, 1.0f);
    if (s == 0.0f) {
        *r_io = l; *g_io = l; *b_io = l;
        return;
    }
    float q = (l < 0.5f) ? (l * (1.0f + s)) : (l + s - l * s);
    float p = 2.0f * l - q;
    const float one_third = 0.33333334f; // 0x3eaaaaab exact constant from PhotoFx.smali:2065
    *r_io = lp_fx_channel(p, q, h + one_third);
    *g_io = lp_fx_channel(p, q, h);
    *b_io = lp_fx_channel(p, q, h - one_third);
}

static inline float lp_java_round_f(float v) {
    return floorf(v + 0.5f);
}

static inline float lp_clamp01_f(float v) {
    if (!(v > 0.0f)) return 0.0f;
    return v > 1.0f ? 1.0f : v;
}

static void lp_photofx_1px(const uint8_t *sp, uint8_t *dp, int x, int y, int w, int h,
                           float half_diag, float row_edge_t,
                           const int *op_ids, const float *op_vals, size_t op_count) {
    float r = (float)sp[0] / 255.0f;
    float g = (float)sp[1] / 255.0f;
    float b = (float)sp[2] / 255.0f;
    for (size_t k = 0; k < op_count; k++) {
        int id = op_ids[k];
        float val = op_vals[k];
        switch (id) {
            case 1: r *= val; g *= val; b *= val; break;
            case 2:
                r = (r - 0.5f) * val + 0.5f;
                g = (g - 0.5f) * val + 0.5f;
                b = (b - 0.5f) * val + 0.5f;
                break;
            case 3: {
                float L = 0.2126f * r + 0.7152f * g + 0.0722f * b;
                r = (r - L) * val + L;
                g = (g - L) * val + L;
                b = (b - L) * val + L;
                break;
            }
            case 4:
                r = (float)pow((double)(r > 0.0f ? r : 0.0f), (double)val);
                g = (float)pow((double)(g > 0.0f ? g : 0.0f), (double)val);
                b = (float)pow((double)(b > 0.0f ? b : 0.0f), (double)val);
                break;
            case 5: r = 1.0f - r; g = 1.0f - g; b = 1.0f - b; break;
            case 6: {
                float L = 0.2126f * r + 0.7152f * g + 0.0722f * b;
                r = L; g = L; b = L;
                break;
            }
            case 7: {
                float sr = 0.393f * r + 0.769f * g + 0.189f * b;
                float sg = 0.349f * r + 0.686f * g + 0.168f * b;
                float sb = 0.272f * r + 0.534f * g + 0.131f * b;
                r += (sr - r) * val;
                g += (sg - g) * val;
                b += (sb - b) * val;
                break;
            }
            case 8: lp_fx_hue_1px(&r, &g, &b, val); break;
            case 9: r += val; b -= val; break;
            case 10:
                r += (1.0f - r) * val;
                g += (0.55f - g) * val;
                b += (0.25f - b) * val;
                break;
            case 11: {
                float lv = val - 1.0f;
                if (fabsf(lv) > 1e-6f) {
                    r = lp_java_round_f(r * lv) / lv;
                    g = lp_java_round_f(g * lv) / lv;
                    b = lp_java_round_f(b * lv) / lv;
                }
                break;
            }
            case 12:
                if (r >= val) r = 1.0f - r;
                if (g >= val) g = 1.0f - g;
                if (b >= val) b = 1.0f - b;
                break;
            case 13: {
                float L = 0.2126f * r + 0.7152f * g + 0.0722f * b;
                float v = (L >= val) ? 1.0f : 0.0f;
                r = v; g = v; b = v;
                break;
            }
            case 14: {
                float L = 0.2126f * r + 0.7152f * g + 0.0722f * b;
                r = 0.08f + (1.0f - 0.08f) * L;
                g = 0.05f + (0.72f - 0.05f) * L;
                b = 0.25f + (0.45f - 0.25f) * L;
                break;
            }
            case 15: {
                double dx = (double)x - (double)w * 0.5;
                double dy = (double)y - (double)h * 0.5;
                float dist = (float)hypot(dx, dy);
                float t = lp_clamp01_f((dist / half_diag - 0.35f) / 0.65f);
                float m = 1.0f - t * val;
                r *= m; g *= m; b *= m;
                break;
            }
            case 16: {
                float m = 1.0f - row_edge_t * val;
                r *= m; g *= m; b *= m;
                break;
            }
            default: break;
        }
        r = lp_clamp01_f(r);
        g = lp_clamp01_f(g);
        b = lp_clamp01_f(b);
    }
    dp[0] = lp_clamp_round_scalar(r * 255.0f);
    dp[1] = lp_clamp_round_scalar(g * 255.0f);
    dp[2] = lp_clamp_round_scalar(b * 255.0f);
    dp[3] = 255u;
}

uint8_t lp_photofx_neon(const uint8_t *src_base, size_t src_stride,
                        uint8_t *dst_base, size_t dst_stride,
                        size_t width, size_t height,
                        const float *flat_stack, size_t effect_count) {
    if (!src_base || !dst_base || width == 0 || height == 0 || effect_count > 128) return 0;

    int flip_v = 0, flip_h = 0;
    int op_ids[128];
    float op_vals[128];
    size_t op_count = 0;
    for (size_t i = 0; i < effect_count; i++) {
        float id_f = flat_stack[i * 2];
        float val = flat_stack[i * 2 + 1];
        if (id_f == 17.0f) {
            flip_v ^= 1;
        } else if (id_f == 18.0f) {
            flip_h ^= 1;
        } else {
            int id = (int)id_f;
            if (id >= 1 && id <= 16) {
                op_ids[op_count] = id;
                op_vals[op_count] = val;
                op_count++;
            }
        }
    }

    const float half_w = (float)width * 0.5f;
    const float half_h = (float)height * 0.5f;
    const float half_diag = (float)hypot((double)width * 0.5, (double)height * 0.5);
    const float inv_half_diag = half_diag > 0.0f ? (1.0f / half_diag) : 0.0f;
    const float edge_band = (float)height * 0.28f;
    const float inv_edge_band = edge_band > 0.0f ? (1.0f / edge_band) : 0.0f;

#if defined(__ARM_NEON) || defined(__ARM_NEON__)
    const float32x4_t v_zero = vdupq_n_f32(0.0f);
    const float32x4_t v_one = vdupq_n_f32(1.0f);
    const float32x4_t v_half = vdupq_n_f32(0.5f);
    const float32x4_t v_inv255 = vdupq_n_f32(1.0f / 255.0f);
    const float k_x_offs[4] = {0.0f, 1.0f, 2.0f, 3.0f};
    const float32x4_t v_x_offs = vld1q_f32(k_x_offs);
#endif

    for (size_t y = 0; y < height; y++) {
        size_t sy = flip_v ? (height - 1 - y) : y;
        const uint8_t *src_row = src_base + sy * src_stride;
        uint8_t *dst_row = dst_base + y * dst_stride;

        float top_f = lp_clamp01_f((edge_band - (float)y) * inv_edge_band);
        float bot_f = lp_clamp01_f(((float)y - ((float)height - edge_band)) * inv_edge_band);
        float row_edge_t = top_f > bot_f ? top_f : bot_f;
        float dy = (float)y - half_h;
        float dy2 = dy * dy;

        size_t x = 0;
#if defined(__ARM_NEON) || defined(__ARM_NEON__)
        for (; x + 4 <= width; x += 4) {
            uint32x4_t px4;
            if (!flip_h) {
                px4 = vreinterpretq_u32_u8(vld1q_u8(src_row + x * 4));
            } else {
                uint8_t raw[16];
                for (size_t lane = 0; lane < 4; lane++) {
                    size_t sx = width - 1 - (x + lane);
                    memcpy(raw + lane * 4, src_row + sx * 4, 4);
                }
                px4 = vreinterpretq_u32_u8(vld1q_u8(raw));
            }
            float32x4_t r4 = vmulq_f32(vcvtq_f32_u32(vandq_u32(px4, vdupq_n_u32(255u))), v_inv255);
            float32x4_t g4 = vmulq_f32(vcvtq_f32_u32(vandq_u32(vshrq_n_u32(px4, 8), vdupq_n_u32(255u))), v_inv255);
            float32x4_t b4 = vmulq_f32(vcvtq_f32_u32(vandq_u32(vshrq_n_u32(px4, 16), vdupq_n_u32(255u))), v_inv255);

            for (size_t k = 0; k < op_count; k++) {
                int id = op_ids[k];
                float val = op_vals[k];
                switch (id) {
                    case 1:
                        r4 = vmulq_n_f32(r4, val);
                        g4 = vmulq_n_f32(g4, val);
                        b4 = vmulq_n_f32(b4, val);
                        break;
                    case 2:
                        r4 = vaddq_f32(vmulq_n_f32(vsubq_f32(r4, v_half), val), v_half);
                        g4 = vaddq_f32(vmulq_n_f32(vsubq_f32(g4, v_half), val), v_half);
                        b4 = vaddq_f32(vmulq_n_f32(vsubq_f32(b4, v_half), val), v_half);
                        break;
                    case 3: {
                        float32x4_t L = vaddq_f32(vaddq_f32(vmulq_n_f32(r4, 0.2126f), vmulq_n_f32(g4, 0.7152f)),
                                                  vmulq_n_f32(b4, 0.0722f));
                        r4 = vaddq_f32(vmulq_n_f32(vsubq_f32(r4, L), val), L);
                        g4 = vaddq_f32(vmulq_n_f32(vsubq_f32(g4, L), val), L);
                        b4 = vaddq_f32(vmulq_n_f32(vsubq_f32(b4, L), val), L);
                        break;
                    }
                    case 4: {
                        float rv[4], gv[4], bv[4];
                        vst1q_f32(rv, vmaxq_f32(r4, v_zero));
                        vst1q_f32(gv, vmaxq_f32(g4, v_zero));
                        vst1q_f32(bv, vmaxq_f32(b4, v_zero));
                        double exp_d = (double)val;
                        for (int l = 0; l < 4; l++) {
                            rv[l] = (float)pow((double)rv[l], exp_d);
                            gv[l] = (float)pow((double)gv[l], exp_d);
                            bv[l] = (float)pow((double)bv[l], exp_d);
                        }
                        r4 = vld1q_f32(rv); g4 = vld1q_f32(gv); b4 = vld1q_f32(bv);
                        break;
                    }
                    case 5:
                        r4 = vsubq_f32(v_one, r4);
                        g4 = vsubq_f32(v_one, g4);
                        b4 = vsubq_f32(v_one, b4);
                        break;
                    case 6: {
                        float32x4_t L = vaddq_f32(vaddq_f32(vmulq_n_f32(r4, 0.2126f), vmulq_n_f32(g4, 0.7152f)),
                                                  vmulq_n_f32(b4, 0.0722f));
                        r4 = L; g4 = L; b4 = L;
                        break;
                    }
                    case 7: {
                        float32x4_t sr = vaddq_f32(vaddq_f32(vmulq_n_f32(r4, 0.393f), vmulq_n_f32(g4, 0.769f)), vmulq_n_f32(b4, 0.189f));
                        float32x4_t sg = vaddq_f32(vaddq_f32(vmulq_n_f32(r4, 0.349f), vmulq_n_f32(g4, 0.686f)), vmulq_n_f32(b4, 0.168f));
                        float32x4_t sb = vaddq_f32(vaddq_f32(vmulq_n_f32(r4, 0.272f), vmulq_n_f32(g4, 0.534f)), vmulq_n_f32(b4, 0.131f));
                        r4 = vaddq_f32(r4, vmulq_n_f32(vsubq_f32(sr, r4), val));
                        g4 = vaddq_f32(g4, vmulq_n_f32(vsubq_f32(sg, g4), val));
                        b4 = vaddq_f32(b4, vmulq_n_f32(vsubq_f32(sb, b4), val));
                        break;
                    }
                    case 8: {
                        float rv[4], gv[4], bv[4];
                        vst1q_f32(rv, r4); vst1q_f32(gv, g4); vst1q_f32(bv, b4);
                        for (int l = 0; l < 4; l++) lp_fx_hue_1px(&rv[l], &gv[l], &bv[l], val);
                        r4 = vld1q_f32(rv); g4 = vld1q_f32(gv); b4 = vld1q_f32(bv);
                        break;
                    }
                    case 9:
                        r4 = vaddq_f32(r4, vdupq_n_f32(val));
                        b4 = vsubq_f32(b4, vdupq_n_f32(val));
                        break;
                    case 10:
                        r4 = vaddq_f32(r4, vmulq_n_f32(vsubq_f32(v_one, r4), val));
                        g4 = vaddq_f32(g4, vmulq_n_f32(vsubq_f32(vdupq_n_f32(0.55f), g4), val));
                        b4 = vaddq_f32(b4, vmulq_n_f32(vsubq_f32(vdupq_n_f32(0.25f), b4), val));
                        break;
                    case 11: {
                        float lv = val - 1.0f;
                        if (fabsf(lv) > 1e-6f) {
                            float rv[4], gv[4], bv[4];
                            vst1q_f32(rv, r4); vst1q_f32(gv, g4); vst1q_f32(bv, b4);
                            for (int l = 0; l < 4; l++) {
                                rv[l] = lp_java_round_f(rv[l] * lv) / lv;
                                gv[l] = lp_java_round_f(gv[l] * lv) / lv;
                                bv[l] = lp_java_round_f(bv[l] * lv) / lv;
                            }
                            r4 = vld1q_f32(rv); g4 = vld1q_f32(gv); b4 = vld1q_f32(bv);
                        }
                        break;
                    }
                    case 12: {
                        float32x4_t thr = vdupq_n_f32(val);
                        r4 = vbslq_f32(vcgeq_f32(r4, thr), vsubq_f32(v_one, r4), r4);
                        g4 = vbslq_f32(vcgeq_f32(g4, thr), vsubq_f32(v_one, g4), g4);
                        b4 = vbslq_f32(vcgeq_f32(b4, thr), vsubq_f32(v_one, b4), b4);
                        break;
                    }
                    case 13: {
                        float32x4_t L = vaddq_f32(vaddq_f32(vmulq_n_f32(r4, 0.2126f), vmulq_n_f32(g4, 0.7152f)),
                                                  vmulq_n_f32(b4, 0.0722f));
                        float32x4_t bw = vbslq_f32(vcgeq_f32(L, vdupq_n_f32(val)), v_one, v_zero);
                        r4 = bw; g4 = bw; b4 = bw;
                        break;
                    }
                    case 14: {
                        float32x4_t L = vaddq_f32(vaddq_f32(vmulq_n_f32(r4, 0.2126f), vmulq_n_f32(g4, 0.7152f)),
                                                  vmulq_n_f32(b4, 0.0722f));
                        r4 = vaddq_f32(vdupq_n_f32(0.08f), vmulq_n_f32(L, 0.92f));
                        g4 = vaddq_f32(vdupq_n_f32(0.05f), vmulq_n_f32(L, 0.67f));
                        b4 = vaddq_f32(vdupq_n_f32(0.25f), vmulq_n_f32(L, 0.20f));
                        break;
                    }
                    case 15: {
                        float32x4_t dx = vsubq_f32(vaddq_f32(vdupq_n_f32((float)x), v_x_offs), vdupq_n_f32(half_w));
                        float32x4_t d2 = vaddq_f32(vmulq_f32(dx, dx), vdupq_n_f32(dy2));
                        uint32x4_t nz = vcgtq_f32(d2, vdupq_n_f32(1e-12f));
                        float32x4_t safe_d2 = vbslq_f32(nz, d2, v_one);
                        float32x4_t est = vrsqrteq_f32(safe_d2);
                        est = vmulq_f32(est, vrsqrtsq_f32(vmulq_f32(safe_d2, est), est));
                        est = vmulq_f32(est, vrsqrtsq_f32(vmulq_f32(safe_d2, est), est));
                        float32x4_t dist = vbslq_f32(nz, vmulq_f32(safe_d2, est), v_zero);
                        float32x4_t t = vmulq_n_f32(vsubq_f32(vmulq_n_f32(dist, inv_half_diag), vdupq_n_f32(0.35f)),
                                                    1.0f / 0.65f);
                        t = vminq_f32(vmaxq_f32(t, v_zero), v_one);
                        float32x4_t m = vsubq_f32(v_one, vmulq_n_f32(t, val));
                        r4 = vmulq_f32(r4, m);
                        g4 = vmulq_f32(g4, m);
                        b4 = vmulq_f32(b4, m);
                        break;
                    }
                    case 16: {
                        float m = 1.0f - row_edge_t * val;
                        r4 = vmulq_n_f32(r4, m);
                        g4 = vmulq_n_f32(g4, m);
                        b4 = vmulq_n_f32(b4, m);
                        break;
                    }
                    default: break;
                }
                r4 = vminq_f32(vmaxq_f32(r4, v_zero), v_one);
                g4 = vminq_f32(vmaxq_f32(g4, v_zero), v_one);
                b4 = vminq_f32(vmaxq_f32(b4, v_zero), v_one);
            }

            uint32x4_t ru = lp_clamp_round_u32_neon(vmulq_n_f32(r4, 255.0f));
            uint32x4_t gu = lp_clamp_round_u32_neon(vmulq_n_f32(g4, 255.0f));
            uint32x4_t bu = lp_clamp_round_u32_neon(vmulq_n_f32(b4, 255.0f));
            uint32x4_t packed = vorrq_u32(
                vorrq_u32(ru, vshlq_n_u32(gu, 8)),
                vorrq_u32(vshlq_n_u32(bu, 16), vdupq_n_u32(0xff000000u)));
            vst1q_u8(dst_row + x * 4, vreinterpretq_u8_u32(packed));
        }
#endif
        for (; x < width; x++) {
            size_t sx = flip_h ? (width - 1 - x) : x;
            lp_photofx_1px(src_row + sx * 4, dst_row + x * 4,
                           (int)x, (int)y, (int)width, (int)height,
                           half_diag, row_edge_t, op_ids, op_vals, op_count);
        }
    }
    return 1;
}

uint8_t lp_read_photofx_stack(JNIEnv *e, jfloatArray arr, jint effect_count, float *out_flat) {
    if (!e || effect_count < 0 || effect_count > 128) return 0;
    if (effect_count == 0) return 1;
    if (!arr || !out_flat) return 0;
    jsize pair_floats = effect_count * 2;
    jsize len = (*e)->GetArrayLength(e, arr);
    if (clear_exception(e) || len < pair_floats) return 0;
    (*e)->GetFloatArrayRegion(e, arr, 0, pair_floats, out_flat);
    if (clear_exception(e)) return 0;
    for (jsize i = 0; i < pair_floats; i++) {
        if (!isfinite(out_flat[i])) return 0;
    }
    return 1;
}

