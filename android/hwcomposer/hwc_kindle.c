// SPDX-License-Identifier: GPL-3.0-or-later
/*
 * hwcomposer.kindle: a software hardware-composer for VeraDroid's virtual e-ink framebuffer.
 *
 * Why: without a HWC SurfaceFlinger composes every frame with the software GLES (libagl / PixelFlinger) and then swaps
 * with a copy-back. Measured on a Paperwhite 6 (2 x Cortex-A53, 1272x1696): 35-65 ms of CPU per composed frame, on the
 * main thread of SurfaceFlinger - that is added to every touch-to-screen path and it takes one of the two cores whenever
 * an app animates or scrolls. Almost every frame is "one opaque full-screen window + a thin status bar", which is a plain
 * copy. This HAL takes those frames as overlays and writes the layers itself into /dev/kfb/fb (the same file the default
 * gralloc framebuffer uses), row by row and only the rows that differ from what is there, then tells veradroid-epd
 * which rows changed ("P <page> <first row> <end row>"; the framebuffer HAL only said "P <page>"). A frame that changes
 * nothing (apps post those all the time: invisible spinners, cursors) costs one compare here and nothing in the bridge.
 * Anything it does not understand (scaled / rotated / skip layers, odd buffers) goes back to GLES for that frame.
 *
 * Dim layers (the black veil WindowManager puts behind a dialog: no buffer, planeAlpha = dim amount, 0.6 by default) are
 * composed here too. SurfaceFlinger hands them over as skip layers and still draws them into the GLES framebuffer target,
 * but that target is not used for such a frame: this HAL composes all layers itself, the dim as black at /dev/kfb/hwc.dim.
 * The app's own dim amount does not reach a 1.1 HWC (HWComposer_hwc1 only passes planeAlpha from API 1.2; below it marks
 * faded layers skip and leaves planeAlpha 255), so the veil has one strength for every dialog. Measured: with hwc.dim = 0x99
 * (起点读书's 0.6) the frame equals SurfaceFlinger's GLES one to +-1 per channel (+-2 on 318 bytes). Before, one dim layer sent the whole frame to GLES (35-65 ms each, also for every step
 * of the dim fade), and the 60 % veil came out almost black after the bridge's contrast / darken (起点读书, 掌阅, 欧路词典
 * dialogs on PW6, 0.94): the page behind a dialog was unreadable and every dialog flashed a near-black full screen.
 *
 * It also provides the vsync (SurfaceFlinger does not start its fake vsync thread when a HWC is present): period from
 * /dev/kfb/hz (default 30).
 *
 * Switches (files in /dev/kfb, written by the host):
 *   hwc.off    at open: refuse to load -> SurfaceFlinger uses the framebuffer HAL as before
 *   onepage    at open (framework project, docs/framework-project.md): the patched gralloc gives SurfaceFlinger two
 *              framebuffer "pages" that are the same memory (page 0 of /dev/kfb/fb). GLES frames are then drawn straight
 *              into the picture the bridge reads, overlay frames are written there too, and page 1 is never touched
 *              (tmpfs: it costs no memory). No page sync is needed when switching between GLES and overlay frames.
 *   hwc.gles   checked at run time: never take overlays (GLES composition, only vsync and posting come from here)
 *   hz         refresh rate for vsync, 10..60
 *   hwc.dim    checked at run time: how much a dim layer darkens, 0..255 (default 51 = 20 %); -1 = leave dim frames to
 *              GLES at the app's own alpha (the old behaviour)
 *   fb2.ok     checked at run time, written by veradroid-epd when it starts: the bridge can show page 2 (/dev/kfb/fb2).
 *              Without it dim frames go to GLES as before page 2 existed. Why: legacy 0.8.10 shipped this module with a
 *              bridge that did not know page 2 ("P 2" was read as page 0). The first dialog (阅读 / Legado's privacy dialog
 *              at the first start, the Wi-Fi password dialog on a PW4) sent the picture to page 2, and because every later
 *              overlay frame kept writing into the page of the frame before, nothing the app drew after that reached the
 *              panel: the screen kept page 0, a framebuffer target that only ever held SurfaceFlinger's dim quad, and
 *              stayed like that, back / home included, until VeraDroid was restarted.
 *
 * Buffers come from the default gralloc (hardware/libhardware/modules/gralloc): its handle has no width / height / format,
 * so the layer geometry is checked against the handle's size (stride = width rounded up to 2, 32 bpp) and everything
 * that does not match is left to GLES.
 */
#define LOG_TAG "hwc_kindle"
#include <errno.h>
#include <fcntl.h>
#include <pthread.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <time.h>
#include <unistd.h>

#if defined(__ARM_NEON) || defined(__ARM_NEON__)
#include <arm_neon.h>
#endif
#include <cutils/log.h>
#include <hardware/hardware.h>
#include <hardware/hwcomposer.h>

#ifndef KFB_DIR
#define KFB_DIR "/dev/kfb"            /* tests/hwc-test.sh builds the module for the host with another directory */
#endif
#define KFB_FILE KFB_DIR "/fb"
#define KFB_INFO KFB_DIR "/info"
#define KFB_FIFO KFB_DIR "/epd.fifo"
#define KFB_OFF  KFB_DIR "/hwc.off"
#define KFB_GLES KFB_DIR "/hwc.gles"
#define KFB_HZ   KFB_DIR "/hz"
#define KFB_PAGE KFB_DIR "/page"
#define KFB_ONEPAGE KFB_DIR "/onepage"
#define KFB_DIM  KFB_DIR "/hwc.dim"
#define KFB_FB2  KFB_DIR "/fb2"
#define KFB_FB2OK KFB_DIR "/fb2.ok"
#define KFB_Y8   KFB_DIR "/y8"
#define KFB_FBY8 KFB_DIR "/fb.y8"
#define KFB_Y8OK KFB_DIR "/y8.ok"
#define KFB_LOCK KFB_DIR "/fb.lock"
#define PAGE_Y8  3

/* fb.lock (created by veradroid-epd next to its shared buffer): one word that says who is using the picture memory.
   Why: libagl draws every GLES frame as two triangles, one after the other, straight into a framebuffer page, and with
   onepage (all 512 MB models) that page is the one the bridge reads. The bridge reads a page late (settle / hold windows,
   KFB_HOLD 35 + KFB_SETTLE 45 in the clear mode Mini uses for WeRead since 0.4.59), so a dialog, the keyboard or the
   Mini panel coming up was often read while the next frame was half drawn: one triangle new, one old, a 45-degree edge
   on the panel (group reports 12-10..12-12, KPW3 / KPW4 / KO2 / KPW6 / K8). Overlay frames written here in set() tore
   the same way, by rows. Now a GLES frame takes the word in prepare() (before SurfaceFlinger draws) and gives it back in
   set(); an overlay frame holds it while it writes; the bridge holds it while it converts a page. Each side waits a
   bounded time (LOCK_WAIT_MS) and takes over a word older than LOCK_STALE_MS, so a crashed peer never blocks the other. */
#define LOCK_FREE   0u
#define LOCK_WRITER 1u
#define LOCK_READER 2u
#define LOCK_MAGIC  0x314c4456u      /* "VDL1" */
#define LOCK_WAIT_MS  200
#define LOCK_STALE_MS 1000
enum { LK_STATE, LK_SINCE, LK_WSEQ, LK_RWAIT, LK_WWAIT, LK_WTIMEOUT, LK_TORN, LK_MAGIC, LK_N };
#define DIM_DEFAULT 51

/* the default gralloc's private_handle_t (gralloc_priv.h), C view */
struct vd_handle {
    native_handle_t nh;
    int fd;
    int magic;
    int flags;
    int size;
    int offset;
    uint64_t base __attribute__((aligned(8)));
    int pid;
};
#define VD_MAGIC 0x3141592
#define VD_FLAG_FB 1

struct ctx {
    hwc_composer_device_1_t dev;
    const hwc_procs_t *procs;
    int w, h;
    uint8_t *fb;              /* 2 pages of RGBX */
    uint8_t *fb2;             /* page 2: /dev/kfb/fb2, ours alone (frames with a dim layer, see hwc_set) */
    uint8_t *fby8;            /* page 3: /dev/kfb/fb.y8, 1B/px Y8 grayscale zero-copy path (non-color panels) */
    int fb2_failed;
    int fb2_ok;               /* fb2.ok: the bridge shows page 2 (checked once a second) */
    int y8_want;              /* /dev/kfb/y8: host enabled Y8 direct path */
    int y8_on;                /* y8_want && y8.ok && fby8 mapped */
    int fby8_failed;
    unsigned long n_leave2;   /* frames that moved the picture from page 2 back to page 0 / 1 */
    unsigned long n_y8;       /* overlay frames written directly as Y8 */
    size_t page_bytes;
    size_t y8_bytes;
    int fifo;
    int last_page;            /* the page veradroid-epd was told about last */
    int ovl_since_gles;       /* an overlay frame was drawn since the last GLES frame: the pages differ */
    int overlay;              /* decision of the last prepare() */
    int force_gles;
    int dim_cap;              /* hwc.dim: the dim alpha we draw; < 0 = dim frames go to GLES */
    int page_noted;
    int lost;                 /* an announcement to the bridge was not delivered */
    time_t force_checked;
    long period_ns;
    pthread_t vthread;
    pthread_mutex_t lock;
    pthread_cond_t cond;
    int vsync_on;
    int onepage;              /* /dev/kfb/onepage: both framebuffer pages are page 0 (see the header) */
    unsigned long n_ovl, n_gles, n_sync, n_same;
    unsigned long n_empty;    /* frames with no layer at all, shown white instead of SurfaceFlinger's black */
    uint32_t *rowbuf;         /* one composed row (RGBA8888) */
    uint8_t *y8row;           /* one composed row (Y8 grayscale) */
    long last_us, max_us;
    unsigned long long sum_us;     /* all overlay frames: average cost in the dump */
    unsigned long n_rows_direct, n_rows_blend;
    unsigned long n_dim;      /* overlay frames with a dim layer */
    volatile uint32_t *lk;    /* fb.lock, see LOCK_* (NULL: the bridge is older, no locking) */
    int locked;               /* we hold fb.lock (from prepare() of a GLES frame, or inside set()) */
    unsigned long n_lockwait, n_locktimeout;
    /* what the last Y8 frame was made of (see y8_sig()): a recomposition of the very same buffers is skipped */
    int y8_sig_n;             /* entries in y8_sig, -1 = none (the last frame was not a Y8 overlay frame) */
    int y8_sig[32][16];
    unsigned long n_skip;     /* Y8 frames skipped because nothing in them was new */
    unsigned long n_rows_saved;    /* rows not read because only smaller layers got a new buffer */
};

static long long now_ns(void)
{
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (long long)ts.tv_sec * 1000000000LL + ts.tv_nsec;
}

static void lock_map(struct ctx *c)
{
    if (c->lk) return;
    int fd = open(KFB_LOCK, O_RDWR | O_CLOEXEC);
    if (fd < 0) return;
    struct stat sb;
    if (fstat(fd, &sb) == 0 && (size_t)sb.st_size >= LK_N * sizeof(uint32_t)) {
        void *m = mmap(NULL, 4096, PROT_READ | PROT_WRITE, MAP_SHARED, fd, 0);
        if (m != MAP_FAILED) {
            if (((volatile uint32_t *)m)[LK_MAGIC] == LOCK_MAGIC) c->lk = m;
            else munmap(m, 4096);
        }
    }
    close(fd);
}

/* take fb.lock before writing into a page the bridge may read (see LOCK_*) */
static void wlock(struct ctx *c)
{
    if (!c->lk || c->locked) return;
    long long t0 = now_ns() / 1000000LL;
    int waited = 0;
    for (;;) {
        long long t = now_ns() / 1000000LL;
        if (__sync_bool_compare_and_swap(&c->lk[LK_STATE], LOCK_FREE, LOCK_WRITER)) break;
        uint32_t st = c->lk[LK_STATE];
        if (st != LOCK_FREE && (uint32_t)t - c->lk[LK_SINCE] > LOCK_STALE_MS &&
            __sync_bool_compare_and_swap(&c->lk[LK_STATE], st, LOCK_WRITER)) break;
        if (t - t0 >= LOCK_WAIT_MS) { c->n_locktimeout++; c->lk[LK_WTIMEOUT]++; return; }   /* draw anyway */
        if (!waited) { waited = 1; c->n_lockwait++; c->lk[LK_WWAIT]++; }
        usleep(1000);
    }
    c->lk[LK_SINCE] = (uint32_t)(now_ns() / 1000000LL);
    __sync_synchronize();
    c->locked = 1;
}

static void wunlock(struct ctx *c)
{
    if (!c->locked) return;
    c->locked = 0;
    __sync_synchronize();
    c->lk[LK_WSEQ]++;
    __sync_bool_compare_and_swap(&c->lk[LK_STATE], LOCK_WRITER, LOCK_FREE);
}

static void notify(struct ctx *c, int page, int y0, int y1)
{
    c->last_page = page;
    if (page != c->page_noted) {          /* for a bridge that is started later: which page holds the picture */
        int pfd = open(KFB_PAGE, O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, 0644);
        if (pfd >= 0) { char b = (char)('0' + page); if (write(pfd, &b, 1) == 1) c->page_noted = page; close(pfd); }
    }
    if (c->fifo < 0) {
        c->fifo = open(KFB_FIFO, O_WRONLY | O_NONBLOCK | O_CLOEXEC);
        if (c->fifo < 0) { c->lost = 1; return; }      /* the bridge is not running (yet): drop the update */
    }
    /* the bridge only looks at the rows we name. If an announcement did not get through, the next one names no rows:
       the bridge then compares the whole page again. */
    char msg[40];
    int n;
    if (page == PAGE_Y8)
        n = (y1 > y0 && !c->lost) ? snprintf(msg, sizeof(msg), "Y %d %d\n", y0, y1) : snprintf(msg, sizeof(msg), "Y\n");
    else
        n = (y1 > y0 && !c->lost) ? snprintf(msg, sizeof(msg), "P %d %d %d\n", page, y0, y1) : snprintf(msg, sizeof(msg), "P %d\n", page);
    if (write(c->fifo, msg, n) != n) {
        c->lost = 1;
        if (errno != EAGAIN) { close(c->fifo); c->fifo = -1; }
    } else c->lost = 0;
}

static size_t page_round(size_t v) { return (v + 4095) & ~(size_t)4095; }

/* the picture of page 0, 1 or 2 */
static uint8_t *page_ptr(struct ctx *c, int page) { return page == 2 ? c->fb2 : c->fb + (size_t)(page & 1) * c->page_bytes; }

/* page 2 (created on the first dim frame; tmpfs, so it costs memory only from then on) */
static int fb2_map(struct ctx *c)
{
    if (c->fb2) return 1;
    if (c->fb2_failed) return 0;
    int fd = open(KFB_FB2, O_RDWR | O_CREAT | O_CLOEXEC, 0666);
    struct stat sb;
    if (fd >= 0) {
        (void)fchmod(fd, 0666);
        if (fstat(fd, &sb) == 0 &&
            ((size_t)sb.st_size >= c->page_bytes || ftruncate(fd, (off_t)c->page_bytes) == 0)) {
            void *m = mmap(NULL, c->page_bytes, PROT_READ | PROT_WRITE, MAP_SHARED, fd, 0);
            if (m != MAP_FAILED) c->fb2 = m;
        }
    }
    if (fd >= 0) close(fd);
    if (!c->fb2) { c->fb2_failed = 1; ALOGW("cannot map %s: dim frames compose into the framebuffer target", KFB_FB2); }
    return c->fb2 != NULL;
}

/* page 3: /dev/kfb/fb.y8 (1B/px Y8 grayscale shared framebuffer for non-color e-ink panels, 75% less memory/bandwidth) */
static int fby8_map(struct ctx *c)
{
    if (c->fby8) return 1;
    if (c->fby8_failed) return 0;
    int fd = open(KFB_FBY8, O_RDWR | O_CREAT | O_CLOEXEC, 0666);
    struct stat sb;
    if (fd >= 0) {
        (void)fchmod(fd, 0666);
        if (fstat(fd, &sb) == 0 &&
            ((size_t)sb.st_size >= c->y8_bytes || ftruncate(fd, (off_t)c->y8_bytes) == 0)) {
            void *m = mmap(NULL, c->y8_bytes, PROT_READ | PROT_WRITE, MAP_SHARED, fd, 0);
            if (m != MAP_FAILED) c->fby8 = m;
        }
    }
    if (fd >= 0) close(fd);
    if (!c->fby8) { c->fby8_failed = 1; ALOGW("cannot map %s: falling back to RGBX path", KFB_FBY8); }
    return c->fby8 != NULL;
}

/* a WindowManager dim layer: SurfaceFlinger (HWComposer_hwc1 setBuffer(NULL)) gives a layer without a buffer the skip flag
   and no handle; in 7.1 the only visible layers without a buffer are LayerDim (a normal Layer is not visible before its
   first buffer). It is black, premultiplied, its strength is planeAlpha. */
static int is_dim(const struct ctx *c, const hwc_layer_1_t *l)
{
    if (c->dim_cap < 0) return 0;
    if (!c->y8_on && (c->onepage || !c->fb2_ok || c->fb2_failed)) return 0;
    return !l->handle && (l->flags & HWC_SKIP_LAYER) &&
           l->compositionType == HWC_FRAMEBUFFER && l->blending == HWC_BLENDING_PREMULT &&
           l->displayFrame.right > l->displayFrame.left && l->displayFrame.bottom > l->displayFrame.top;
}

/* can we copy this layer ourselves? fills the buffer stride (pixels); *bpp = 4 (RGBA / RGBX 8888) or 2 (RGB 565),
   0 for a dim layer (no buffer, *stride = 1) */
static int layer_ok2(const struct ctx *c, const hwc_layer_1_t *l, int *stride, int *bpp)
{
    if (is_dim(c, l)) { *stride = 1; if (bpp) *bpp = 0; return 1; }
    if (l->flags & HWC_SKIP_LAYER) return 0;
    if (l->compositionType == HWC_BACKGROUND || l->compositionType == HWC_SIDEBAND) return 0;
    if (!l->handle) return 0;
    if (l->transform != 0) return 0;
    if (l->blending != HWC_BLENDING_NONE && l->blending != HWC_BLENDING_PREMULT) return 0;
    if (l->planeAlpha != 255) return 0;      /* a faded layer: the row rules (alpha 0 / 255) and the copy would ignore it */
    const struct vd_handle *h = (const struct vd_handle *)l->handle;
    if (h->nh.numFds != 1 || h->magic != VD_MAGIC || (h->flags & VD_FLAG_FB) || !h->base) return 0;
    const hwc_rect_t *s = &l->sourceCropi, *d = &l->displayFrame;
    int sw = s->right - s->left, sh = s->bottom - s->top;
    if (sw <= 0 || sh <= 0 || s->left < 0 || s->top < 0) return 0;
    if (sw != d->right - d->left || sh != d->bottom - d->top) return 0;      /* scaled */
    /* the buffer is as large as the crop says (crop from 0,0): gralloc_alloc() made it
       align(h, 2) * align(w, 2) * 4 + 4 bytes, rounded up to a page */
    int st, bh, b;
    if (s->left == 0 && s->top == 0) {
        st = (s->right + 1) & ~1; bh = (s->bottom + 1) & ~1;
        if (page_round((size_t)bh * st * 4 + 4) == (size_t)h->size) b = 4;
        else if (page_round((size_t)bh * st * 2 + 4) == (size_t)h->size && l->blending == HWC_BLENDING_NONE) b = 2;   /* 565: opaque */
        else return 0;
    } else {
        /* a window with surface insets (a dialog with an elevation shadow: 欧路词典 / 起点读书 dialogs have 60 px): the
           buffer is the crop plus the same inset on both sides of each axis, crop (x, y, x + w, y + h) in a
           (w + 2x) x (h + 2y) buffer (起点读书: (60, 0, 1332, 961) in 1392 x 961). Only that shape is taken (32 bit), and
           only when no neighbouring stride / height gives the same allocation size (small buffers round to the same
           page): a wrong stride would shear the picture. Anything else still goes to GLES. */
        st = (s->right + s->left + 1) & ~1; bh = (s->bottom + s->top + 1) & ~1;
        if (page_round((size_t)bh * st * 4 + 4) != (size_t)h->size) return 0;
        if (page_round((size_t)bh * (st + 2) * 4 + 4) == (size_t)h->size || page_round((size_t)bh * (st - 2) * 4 + 4) == (size_t)h->size ||
            page_round((size_t)(bh + 2) * st * 4 + 4) == (size_t)h->size || page_round((size_t)(bh - 2) * st * 4 + 4) == (size_t)h->size)
            return 0;
        b = 4;
    }
    (void)c;
    *stride = st;
    if (bpp) *bpp = b;
    return 1;
}
static int layer_ok(const struct ctx *c, const hwc_layer_1_t *l, int *stride) { int b; return layer_ok2(c, l, stride, &b); }

/* 565 row -> RGBX row for the blended rows (a dialog / IME / dim over a 565 app window). With KFB_RGB565=1 every row
   under a dialog comes through here, so it is NEON like the other converters (scalar was ~4 cycles / pixel). */
static inline void row565(uint32_t *d, const uint16_t *s, int w)
{
    int x = 0;
#if defined(__ARM_NEON) || defined(__ARM_NEON__)
    const uint16x8_t m6 = vdupq_n_u16(0x3fu), m5 = vdupq_n_u16(0x1fu);
    const uint8x8_t ff = vdup_n_u8(0xff);
    for (; x + 8 <= w; x += 8) {
        uint16x8_t px = vld1q_u16(s + x);
        uint16x8_t r5 = vshrq_n_u16(px, 11);
        uint16x8_t g6 = vandq_u16(vshrq_n_u16(px, 5), m6);
        uint16x8_t b5 = vandq_u16(px, m5);
        uint8x8x4_t o;
        o.val[0] = vmovn_u16(vorrq_u16(vshlq_n_u16(r5, 3), vshrq_n_u16(r5, 2)));
        o.val[1] = vmovn_u16(vorrq_u16(vshlq_n_u16(g6, 2), vshrq_n_u16(g6, 4)));
        o.val[2] = vmovn_u16(vorrq_u16(vshlq_n_u16(b5, 3), vshrq_n_u16(b5, 2)));
        o.val[3] = ff;
        vst4_u8((uint8_t *)(d + x), o);                       /* bytes R, G, B, X */
    }
#endif
    for (; x < w; x++) {
        uint32_t p = s[x];
        uint32_t r = (p >> 11) & 31, g = (p >> 5) & 63, b = p & 31;
        r = (r << 3) | (r >> 2); g = (g << 2) | (g >> 4); b = (b << 3) | (b >> 2);
        d[x] = 0xff000000u | (b << 16) | (g << 8) | r;          /* bytes R, G, B, X */
    }
}

/* Fused RGBA/RGBX8888 -> Y8 + dirty-check-and-store directly into dst (zero scratch row,
   read-only on unchanged 16px blocks). Returns 1 if any pixel in row changed. */
static int rgba_to_y8_diff_row(uint8_t *dst, const uint8_t *src, int w)
{
    int i = 0, dirty = 0;
#if defined(__ARM_NEON) || defined(__ARM_NEON__)
    const uint8x8_t cr = vdup_n_u8(77), cg = vdup_n_u8(151), cb = vdup_n_u8(28);
    for (; i + 16 <= w; i += 16, src += 64) {
        uint8x16x4_t v = vld4q_u8(src);
        uint16x8_t lo = vmull_u8(vget_low_u8(v.val[0]), cr), hi = vmull_u8(vget_high_u8(v.val[0]), cr);
        lo = vmlal_u8(lo, vget_low_u8(v.val[1]), cg); hi = vmlal_u8(hi, vget_high_u8(v.val[1]), cg);
        lo = vmlal_u8(lo, vget_low_u8(v.val[2]), cb); hi = vmlal_u8(hi, vget_high_u8(v.val[2]), cb);
        uint8x16_t y8 = vcombine_u8(vshrn_n_u16(lo, 8), vshrn_n_u16(hi, 8));
        uint64x2_t eq64 = vreinterpretq_u64_u8(vceqq_u8(y8, vld1q_u8(dst + i)));
        if ((vgetq_lane_u64(eq64, 0) & vgetq_lane_u64(eq64, 1)) != ~0ULL) {
            vst1q_u8(dst + i, y8);
            dirty = 1;
        }
    }
#endif
    for (; i < w; i++, src += 4) {
        uint8_t y = (uint8_t)((77u * src[0] + 151u * src[1] + 28u * src[2]) >> 8);
        if (dst[i] != y) { dst[i] = y; dirty = 1; }
    }
    return dirty;
}

#if defined(__ARM_NEON) || defined(__ARM_NEON__)
/* 8 RGB565 pixels -> 8 Y8, bit-exact with the scalar expansion (r5 << 3 | r5 >> 2 ...). The channels are narrowed to
   bytes first and the low bits filled with VSRI, ~9 NEON ops instead of ~16 on 16-bit lanes. */
static inline uint8x8_t y8_of_565(uint16x8_t px, uint8x8_t cr, uint8x8_t cg, uint8x8_t cb)
{
    uint8x8_t r = vshrn_n_u16(px, 8);  r = vsri_n_u8(r, r, 5);     /* rrrrrggg -> rrrrr rrr */
    uint8x8_t g = vshrn_n_u16(px, 3);  g = vsri_n_u8(g, g, 6);     /* gggggg bb -> gggggg gg */
    uint8x8_t b = vmovn_u16(vshlq_n_u16(px, 3)); b = vsri_n_u8(b, b, 5);
    uint16x8_t acc = vmull_u8(r, cr);
    acc = vmlal_u8(acc, g, cg);
    acc = vmlal_u8(acc, b, cb);
    return vshrn_n_u16(acc, 8);
}
#endif

/* Fused RGB565 -> Y8 + dirty-check-and-store directly into dst (read-only on unchanged 16px blocks). */
static int rgb565_to_y8_diff_row(uint8_t *dst, const uint16_t *src, int w)
{
    int i = 0, dirty = 0;
#if defined(__ARM_NEON) || defined(__ARM_NEON__)
    const uint8x8_t cr = vdup_n_u8(77), cg = vdup_n_u8(151), cb = vdup_n_u8(28);
    for (; i + 16 <= w; i += 16) {
        uint8x16_t y8 = vcombine_u8(y8_of_565(vld1q_u16(src + i), cr, cg, cb), y8_of_565(vld1q_u16(src + i + 8), cr, cg, cb));
        uint64x2_t eq64 = vreinterpretq_u64_u8(vceqq_u8(y8, vld1q_u8(dst + i)));
        if ((vgetq_lane_u64(eq64, 0) & vgetq_lane_u64(eq64, 1)) != ~0ULL) {
            vst1q_u8(dst + i, y8);
            dirty = 1;
        }
    }
#endif
    for (; i < w; i++) {
        uint32_t p = src[i];
        uint32_t r = (p >> 11) & 31u, g = (p >> 5) & 63u, b = p & 31u;
        r = (r << 3) | (r >> 2); g = (g << 2) | (g >> 4); b = (b << 3) | (b >> 2);
        uint8_t y = (uint8_t)((77u * r + 151u * g + 28u * b) >> 8);
        if (dst[i] != y) { dst[i] = y; dirty = 1; }
    }
    return dirty;
}

/* Expand Y8 back to RGBX8888 when transitioning from Y8 overlay back to a rare GLES fallback frame */
static void y8_to_rgbx_buf(uint8_t *dst, const uint8_t *src, size_t n)
{
    size_t i = 0;
#if defined(__ARM_NEON) || defined(__ARM_NEON__)
    uint8x16_t va = vdupq_n_u8(0xff);
    for (; i + 16 <= n; i += 16) {
        uint8x16_t y = vld1q_u8(src + i);
        uint8x16x4_t out = { { y, y, y, va } };
        vst4q_u8(dst + i * 4, out);
    }
#endif
    for (; i < n; i++) {
        uint8_t v = src[i];
        dst[i * 4] = v; dst[i * 4 + 1] = v; dst[i * 4 + 2] = v; dst[i * 4 + 3] = 0xff;
    }
}

static inline uint32_t blend_px(uint32_t s, uint32_t d)
{
    uint32_t ia = 255 - (s >> 24);
    uint32_t rb = (d & 0x00ff00ffu) * ia + 0x00800080u;
    rb = ((rb + ((rb >> 8) & 0x00ff00ffu)) >> 8) & 0x00ff00ffu;
    uint32_t ag = ((d >> 8) & 0x00ff00ffu) * ia + 0x00800080u;
    ag = (ag + ((ag >> 8) & 0x00ff00ffu)) & 0xff00ff00u;
    return s + (rb | ag);                 /* premultiplied source over destination */
}

/* planeAlpha is always 255 on a 1.1 HWC (see the header); kept in the min() for a 1.2 build */
static inline int dim_alpha(const struct ctx *c, const hwc_layer_1_t *l)
{
    return l->planeAlpha < c->dim_cap ? l->planeAlpha : c->dim_cap;
}

/* put the part of one layer that lies on output row y into the row buffer (the lower layers are already in it) */
static void row_layer(const struct ctx *c, uint32_t *row, const hwc_layer_1_t *l, int stride, int bpp, int y)
{
    const struct vd_handle *h = (const struct vd_handle *)l->handle;
    int dx = l->displayFrame.left, dy = l->displayFrame.top;
    int w = l->displayFrame.right - dx, sx = 0;
    if (y < dy || y >= l->displayFrame.bottom) return;
    if (dx < 0) { sx = -dx; w += dx; dx = 0; }
    if (dx + w > c->w) w = c->w - dx;
    if (w <= 0) return;
    uint32_t *d = row + dx;
    if (bpp == 0) {                       /* dim: premultiplied black at alpha a over what is there */
        uint32_t a = (uint32_t)dim_alpha(c, l);
        if (a == 0) return;
        int x = 0;
#if defined(__ARM_NEON) || defined(__ARM_NEON__)
        const uint8x8_t via = vdup_n_u8((uint8_t)(255u - a));
        const uint8x8_t va  = vdup_n_u8((uint8_t)a);
        const uint16x8_t v128 = vdupq_n_u16(128u);
        uint8_t *db = (uint8_t *)d;
        for (; x + 8 <= w; x += 8, db += 32) {
            uint8x8x4_t p = vld4_u8(db);
            uint16x8_t t0 = vaddq_u16(vmull_u8(p.val[0], via), v128);
            uint16x8_t t1 = vaddq_u16(vmull_u8(p.val[1], via), v128);
            uint16x8_t t2 = vaddq_u16(vmull_u8(p.val[2], via), v128);
            uint16x8_t t3 = vaddq_u16(vmull_u8(p.val[3], via), v128);
            p.val[0] = vshrn_n_u16(vaddq_u16(t0, vshrq_n_u16(t0, 8)), 8);
            p.val[1] = vshrn_n_u16(vaddq_u16(t1, vshrq_n_u16(t1, 8)), 8);
            p.val[2] = vshrn_n_u16(vaddq_u16(t2, vshrq_n_u16(t2, 8)), 8);
            p.val[3] = vadd_u8(va, vshrn_n_u16(vaddq_u16(t3, vshrq_n_u16(t3, 8)), 8));
            vst4_u8(db, p);
        }
#endif
        uint32_t px = a << 24;
        for (; x < w; x++) d[x] = blend_px(px, d[x]);
        return;
    }
    sx += l->sourceCropi.left;                              /* crop offset (windows with surface insets) */
    size_t sy = (size_t)(y - dy + l->sourceCropi.top);
    if (bpp == 2) { row565(d, (const uint16_t *)((const uint8_t *)(uintptr_t)h->base + (sy * stride + sx) * 2), w); return; }
    const uint32_t *s = (const uint32_t *)((const uint8_t *)(uintptr_t)h->base + (sy * stride + sx) * 4);
    if (l->blending == HWC_BLENDING_NONE) { memcpy(d, s, (size_t)w * 4); return; }
    for (int x = 0; x < w; x++) {
        uint32_t p = s[x];
        uint32_t a = p >> 24;
        if (a == 255) d[x] = p;
        else if (p) d[x] = blend_px(p, d[x]);
    }
}

/* what one row of a 32-bit premultiplied layer looks like where it lies on the output: 0 = every pixel alpha 0 and
   colour 0 (shows nothing), 2 = every pixel alpha 255 (hides what is under it), 1 = anything else (must be blended) */
static int row_class(const struct ctx *c, const hwc_layer_1_t *l, int stride, int y)
{
    const struct vd_handle *h = (const struct vd_handle *)l->handle;
    int dx = l->displayFrame.left, w = l->displayFrame.right - dx, sx = 0;
    if (dx < 0) { sx = -dx; w += dx; dx = 0; }
    if (dx + w > c->w) w = c->w - dx;
    if (w <= 0) return 0;
    const uint32_t *s = (const uint32_t *)((const uint8_t *)(uintptr_t)h->base +
                        ((size_t)(y - l->displayFrame.top + l->sourceCropi.top) * stride + sx + l->sourceCropi.left) * 4);
    uint32_t an = 0xffffffffu, o = 0;
    int x = 0;
#if defined(__ARM_NEON) || defined(__ARM_NEON__)
    uint32x4_t va = vdupq_n_u32(0xffffffffu), vo = vdupq_n_u32(0);
    for (; x + 16 <= w; x += 16) {
        uint32x4_t a0 = vld1q_u32(s + x), a1 = vld1q_u32(s + x + 4), a2 = vld1q_u32(s + x + 8), a3 = vld1q_u32(s + x + 12);
        va = vandq_u32(va, vandq_u32(vandq_u32(a0, a1), vandq_u32(a2, a3)));
        vo = vorrq_u32(vo, vorrq_u32(vorrq_u32(a0, a1), vorrq_u32(a2, a3)));
        /* mixed already: no need to read the rest of the row */
        if ((x & 255) == 240) {
            uint32x2_t ta = vand_u32(vget_low_u32(va), vget_high_u32(va)), to = vorr_u32(vget_low_u32(vo), vget_high_u32(vo));
            uint32_t aa = vget_lane_u32(ta, 0) & vget_lane_u32(ta, 1), oo = vget_lane_u32(to, 0) | vget_lane_u32(to, 1);
            if (oo && (aa >> 24) != 255) return 1;
        }
    }
    {
        uint32x2_t ta = vand_u32(vget_low_u32(va), vget_high_u32(va)), to = vorr_u32(vget_low_u32(vo), vget_high_u32(vo));
        an = vget_lane_u32(ta, 0) & vget_lane_u32(ta, 1); o = vget_lane_u32(to, 0) | vget_lane_u32(to, 1);
    }
#endif
    for (; x < w; x++) { an &= s[x]; o |= s[x]; }
    if (o == 0) return 0;
    if ((an >> 24) == 255) return 2;
    return 1;
}

static int covers_all(const struct ctx *c, const hwc_layer_1_t *l)
{
    return l->blending == HWC_BLENDING_NONE && l->displayFrame.left <= 0 && l->displayFrame.top <= 0 &&
           l->displayFrame.right >= c->w && l->displayFrame.bottom >= c->h;
}

/* One Y8 frame's layers as numbers: buffer (handle, its fd / mapping), where it is taken from and put, how it is blended,
   which rows of it show. Two frames with the same numbers show the same pixels: a buffer the app queues is never the one
   SurfaceFlinger is showing (BufferQueue gives the app another slot while one is acquired), so new content always comes
   with another handle. Apps on the CPU path redraw and queue identical frames often (timers, invisible animations), but
   those are new buffers and still get compared row by row; what is skipped here is SurfaceFlinger composing again with
   nothing new (another layer's transaction, a repaint request, a hidden window) - a whole-frame read each time. */
static int y8_sig(const struct ctx *c, const hwc_layer_1_t *ls, size_t first, size_t top, const int *st, const int *bp,
                  const int *vy0, const int *vy1, int out[32][16])
{
    int n = 0;
    for (size_t i = first; i < top && n < 32; i++, n++) {
        const hwc_layer_1_t *l = &ls[i];
        const struct vd_handle *h = (const struct vd_handle *)l->handle;
        int *o = out[n];
        memset(o, 0, sizeof(int) * 16);
        o[0] = (int)(uintptr_t)l->handle; o[1] = h ? h->fd : -1; o[2] = h ? (int)(uint32_t)h->base : 0; o[3] = h ? h->size : 0;
        o[4] = l->sourceCropi.left; o[5] = l->sourceCropi.top; o[6] = l->sourceCropi.right; o[7] = l->sourceCropi.bottom;
        o[8] = l->displayFrame.left; o[9] = l->displayFrame.top; o[10] = l->displayFrame.right; o[11] = l->displayFrame.bottom;
        o[12] = l->blending; o[13] = st[i] | bp[i] << 24; o[14] = vy0[i] | vy1[i] << 16;
        o[15] = bp[i] == 0 ? dim_alpha(c, l) : l->planeAlpha;
    }
    return n;
}

static int hwc_prepare(hwc_composer_device_1_t *dev, size_t n, hwc_display_contents_1_t **disp)
{
    struct ctx *c = (struct ctx *)dev;
    if (n < 1 || !disp[0]) return 0;
    hwc_display_contents_1_t *list = disp[0];
    time_t t = time(NULL);
    if (t != c->force_checked) {
        c->force_checked = t; c->force_gles = access(KFB_GLES, F_OK) == 0;
        int v = DIM_DEFAULT;
        FILE *f = fopen(KFB_DIM, "re");
        if (f) { if (fscanf(f, "%d", &v) != 1) v = DIM_DEFAULT; fclose(f); }
        c->dim_cap = v < 0 ? -1 : v > 255 ? 255 : v;
        c->fb2_ok = access(KFB_FB2OK, F_OK) == 0;
        lock_map(c);
        if (c->y8_want && !c->fby8_failed) {
            int y8ok = access(KFB_Y8OK, F_OK) == 0;
            c->y8_on = y8ok && fby8_map(c);
        }
    }
    size_t nl = list->numHwLayers ? list->numHwLayers - 1 : 0;      /* the last one is the framebuffer target */
    int ok = !c->force_gles && nl > 0 && nl <= 32 && c->fb;
    int st;
    for (size_t i = 0; ok && i < nl; i++) ok = layer_ok(c, &list->hwLayers[i], &st);
    for (size_t i = 0; i < nl; i++) {
        hwc_layer_1_t *l = &list->hwLayers[i];
        if (l->compositionType == HWC_BACKGROUND || l->compositionType == HWC_SIDEBAND) continue;
        /* a dim layer stays FRAMEBUFFER (SurfaceFlinger resets skip layers anyway): it draws it into the framebuffer
           target, which set() ignores in an overlay frame */
        if (ok && is_dim(c, l)) continue;
        l->compositionType = ok ? HWC_OVERLAY : HWC_FRAMEBUFFER;
    }
    /* a GLES frame: SurfaceFlinger draws it into a framebuffer page right after this returns; set() gives the lock back */
    if (!ok && c->fb) wlock(c);
    if (!ok && c->ovl_since_gles && c->fb) {
        /* GLES draws only what changed and takes the rest of the frame from its previous buffer: both pages must hold
           the picture that is on screen now (expanded from fb.y8 when coming from Y8 overlay, or copied from page 2) */
        if (c->last_page == PAGE_Y8 && c->fby8) {
            y8_to_rgbx_buf(c->fb, c->fby8, c->y8_bytes);
            if (!c->onepage) memcpy(c->fb + c->page_bytes, c->fb, c->page_bytes);
            c->ovl_since_gles = 0;
            c->n_sync++;
        } else if (!c->onepage) {
            if (c->last_page == 2 && c->fb2) {
                memcpy(c->fb, c->fb2, c->page_bytes);
                memcpy(c->fb + c->page_bytes, c->fb2, c->page_bytes);
            } else memcpy(c->fb + (size_t)(c->last_page ^ 1) * c->page_bytes, c->fb + (size_t)(c->last_page & 1) * c->page_bytes, c->page_bytes);
            c->ovl_since_gles = 0;
            c->n_sync++;
        }
    }
    c->overlay = ok;
    return 0;
}

static int hwc_set(hwc_composer_device_1_t *dev, size_t n, hwc_display_contents_1_t **disp)
{
    struct ctx *c = (struct ctx *)dev;
    if (n < 1 || !disp[0]) return 0;
    hwc_display_contents_1_t *list = disp[0];
    size_t nl = list->numHwLayers ? list->numHwLayers - 1 : 0;
    for (size_t i = 0; i < list->numHwLayers; i++) {
        hwc_layer_1_t *l = &list->hwLayers[i];
        if (l->acquireFenceFd >= 0) { close(l->acquireFenceFd); l->acquireFenceFd = -1; }
        l->releaseFenceFd = -1;
    }
    list->retireFenceFd = -1;
    const int prev_sig_n = c->y8_sig_n;
    c->y8_sig_n = -1;                     /* only a Y8 overlay frame below sets it again */
    if (c->overlay && nl > 0) {
        wlock(c);
        long long t0 = now_ns();
        /* in place, into the page that is on screen: only rows that differ are written, so we know what changed */
        int page = c->last_page;
        uint8_t *dst = page_ptr(c, page);
        size_t first = 0;
        for (size_t i = nl; i-- > 0;)
            if (covers_all(c, &list->hwLayers[i])) { first = i; break; }
        int st[32], bp[32], vis_y0[32], vis_y1[32], ndim = 0, whole = 0;
        size_t top = nl > 32 ? 32 : nl;       /* prepare() refused more than 32 layers */
        for (size_t i = first; i < top; i++) {
            const hwc_layer_1_t *l = &list->hwLayers[i];
            st[i] = 0; bp[i] = 4;
            vis_y0[i] = l->displayFrame.top;
            vis_y1[i] = l->displayFrame.bottom;
            if (!layer_ok2(c, l, &st[i], &bp[i])) st[i] = 0;
            else {
                if (bp[i] == 0) ndim++;
                if (l->visibleRegionScreen.numRects > 0 && l->visibleRegionScreen.rects) {
                    int ry0 = c->h, ry1 = 0;
                    for (size_t r = 0; r < l->visibleRegionScreen.numRects; r++) {
                        int rt = l->visibleRegionScreen.rects[r].top;
                        int rb_ = l->visibleRegionScreen.rects[r].bottom;
                        if (rt < ry0) ry0 = rt;
                        if (rb_ > ry1) ry1 = rb_;
                    }
                    if (ry0 > vis_y0[i]) vis_y0[i] = ry0;
                    if (ry1 < vis_y1[i]) vis_y1[i] = ry1;
                }
            }
        }
        if (c->y8_on && c->fby8 && c->y8row) {
            /* Y8 zero-copy direct path: compose/convert directly into 1B/px /dev/kfb/fb.y8 (page 3).
               SurfaceFlinger's GLES never touches fb.y8, so dim frames go here too without allocating 8MB fb2. */
            page = PAGE_Y8;
            dst = c->fby8;
            whole = c->last_page != PAGE_Y8;
            if (ndim) c->n_dim++;
            /* rows that can show something new: all of them, unless the layers are the same ones at the same places
               as in the last Y8 frame; then only the rows of the layers that got a new buffer (a status bar / toast /
               small window updating over a still page: its own rows, not the whole screen) */
            int ry0 = 0, ry1 = c->h;
            {
                int sig[32][16];
                int ns = y8_sig(c, list->hwLayers, first, top, st, bp, vis_y0, vis_y1, sig);
                if (!whole && !(list->flags & HWC_GEOMETRY_CHANGED) && ns == prev_sig_n) {
                    int same_geom = 1, dy0 = c->h, dy1 = 0;
                    for (int k = 0; k < ns && same_geom; k++) {
                        if (memcmp(&sig[k][4], &c->y8_sig[k][4], sizeof(int) * 12)) { same_geom = 0; break; }
                        if (memcmp(sig[k], c->y8_sig[k], sizeof(int) * 4)) {
                            int a0 = vis_y0[first + k] < 0 ? 0 : vis_y0[first + k], a1 = vis_y1[first + k] > c->h ? c->h : vis_y1[first + k];
                            if (a0 < dy0) dy0 = a0;
                            if (a1 > dy1) dy1 = a1;
                        }
                    }
                    if (same_geom && dy1 <= dy0) {
                        c->n_skip++;
                        c->n_same++;
                        c->y8_sig_n = ns;
                        wunlock(c);
                        return 0;
                    }
                    if (same_geom) { ry0 = dy0; ry1 = dy1; c->n_rows_saved += (unsigned long)(c->h - (ry1 - ry0)); }
                }
                memcpy(c->y8_sig, sig, sizeof(sig[0]) * (size_t)ns);
                c->y8_sig_n = ns;
            }
            int y0 = -1, y1 = 0;
            const size_t rb4 = (size_t)c->w * 4;
            const size_t rby = (size_t)c->w;
            /* Hoisted single-opaque-fullscreen-layer fast path (HWC 1.1 safe: scans all rows, skips per-row layer loop) */
            const hwc_layer_1_t *solo = NULL;
            if (top - first == 1 && st[first] && bp[first] != 0) {
                const hwc_layer_1_t *l0 = &list->hwLayers[first];
                if ((bp[first] != 4 || l0->blending == HWC_BLENDING_NONE) &&
                    l0->displayFrame.left <= 0 && l0->displayFrame.right >= c->w &&
                    vis_y0[first] <= 0 && vis_y1[first] >= c->h)
                    solo = l0;
            }
            if (solo) {
                const struct vd_handle *sh = (const struct vd_handle *)solo->handle;
                const int sst = st[first], sbp = bp[first];
                const size_t sx = (size_t)(solo->sourceCropi.left - solo->displayFrame.left);
                const int yoff = solo->sourceCropi.top - solo->displayFrame.top;
                const uint8_t *sbase = (const uint8_t *)(uintptr_t)sh->base;
                for (int y = ry0; y < ry1; y++) {
                    size_t sy = (size_t)(y + yoff);
                    uint8_t *d = dst + (size_t)y * rby;
                    int chg = (sbp == 4)
                        ? rgba_to_y8_diff_row(d, sbase + (sy * sst + sx) * 4, c->w)
                        : rgb565_to_y8_diff_row(d, (const uint16_t *)(sbase + (sy * sst + sx) * 2), c->w);
                    if (chg) {
                        if (y0 < 0) y0 = y;
                        y1 = y + 1;
                    }
                }
                c->n_rows_direct += (unsigned long)(ry1 - ry0);
            } else for (int y = ry0; y < ry1; y++) {
                int base = -1, nvis = 0;
                unsigned char vis[32];
                for (size_t i = top; i-- > first;) {
                    const hwc_layer_1_t *l = &list->hwLayers[i];
                    if (!st[i] || y < vis_y0[i] || y >= vis_y1[i]) continue;
                    if (bp[i] == 0) { vis[nvis++] = (unsigned char)i; continue; }
                    int fullw = l->displayFrame.left <= 0 && l->displayFrame.right >= c->w;
                    if (bp[i] != 4 || l->blending == HWC_BLENDING_NONE) {
                        if (fullw) { base = (int)i; break; }
                        vis[nvis++] = (unsigned char)i; continue;
                    }
                    int k = row_class(c, l, st[i], y);
                    if (k == 0) continue;
                    if (k == 2 && fullw) { base = (int)i; break; }
                    vis[nvis++] = (unsigned char)i;
                }
                uint8_t *d = dst + (size_t)y * rby;
                int chg;
                if (base >= 0 && nvis == 0 && list->hwLayers[base].displayFrame.left <= 0) {
                    const hwc_layer_1_t *l = &list->hwLayers[base];
                    const struct vd_handle *h = (const struct vd_handle *)l->handle;
                    size_t sy = (size_t)(y - l->displayFrame.top + l->sourceCropi.top);
                    size_t sx = (size_t)(l->sourceCropi.left - l->displayFrame.left);
                    if (bp[base] == 4) {
                        const uint8_t *src = (const uint8_t *)(uintptr_t)h->base + (sy * st[base] + sx) * 4;
                        chg = rgba_to_y8_diff_row(d, src, c->w);
                    } else {
                        const uint16_t *src = (const uint16_t *)((const uint8_t *)(uintptr_t)h->base + (sy * st[base] + sx) * 2);
                        chg = rgb565_to_y8_diff_row(d, src, c->w);
                    }
                    c->n_rows_direct++;
                } else {
                    if (base >= 0) row_layer(c, c->rowbuf, &list->hwLayers[base], st[base], bp[base], y);
                    else memset(c->rowbuf, 0xff, rb4);   /* nothing opaque under this row: white, see below */
                    for (int j = nvis; j-- > 0;)
                        row_layer(c, c->rowbuf, &list->hwLayers[vis[j]], st[vis[j]], bp[vis[j]], y);
                    chg = rgba_to_y8_diff_row(d, (const uint8_t *)c->rowbuf, c->w);
                    c->n_rows_blend++;
                }
                if (chg) {
                    if (y0 < 0) y0 = y;
                    y1 = y + 1;
                }
            }
            if (whole) { notify(c, PAGE_Y8, 0, 0); c->ovl_since_gles = 1; c->n_ovl++; c->n_y8++; }
            else if (y0 >= 0) { notify(c, PAGE_Y8, y0, y1); c->ovl_since_gles = 1; c->n_ovl++; c->n_y8++; }
            else c->n_same++;
            c->last_us = (long)((now_ns() - t0) / 1000);
            c->sum_us += (unsigned long long)c->last_us;
            if (c->last_us > c->max_us) c->max_us = c->last_us;
            wunlock(c);
            return 0;
        }
        if (ndim) {
            /* SurfaceFlinger draws the dim layer with GLES into the framebuffer target (HWComposer_hwc1 resets skip layers to
               FRAMEBUFFER after prepare()), and the framebuffer target is one of our two pages, a different one every
               frame. Whatever we composed into page 0 / 1 was painted over by the next frame's veil, often before the
               bridge read it (it reads after its merge / hold windows): an app that keeps animating under a dialog
               (晋江's 翻页模式 dialog, an icon animation at ~12 fps) showed as a black screen, and libagl draws the
               oversized WindowManager dim quad (1.5x the screen at a negative offset) as one triangle, a diagonal
               edge. So dim frames are composed into page 2 (/dev/kfb/fb2), which SurfaceFlinger never touches. Only when
               that cannot be mapped: into the framebuffer target itself (GLES is done with it for this frame). The
               bridge compares the whole page. */
            if (fb2_map(c)) { page = 2; dst = c->fb2; whole = page != c->last_page; }
            else {
                const hwc_layer_1_t *t = &list->hwLayers[list->numHwLayers - 1];
                const struct vd_handle *th = (const struct vd_handle *)t->handle;
                if (t->compositionType == HWC_FRAMEBUFFER_TARGET && th && th->magic == VD_MAGIC && (th->flags & VD_FLAG_FB)) {
                    page = (int)((size_t)th->offset / c->page_bytes) & 1;
                    dst = page_ptr(c, page); whole = 1;
                }
            }
            c->n_dim++;
        } else if (page == 2 || page == PAGE_Y8) {
            /* the dialog is gone: back to the framebuffer pages at once. Page 2 is only for frames with a dim layer; a
               picture that stays there depends on the bridge reading page 2 for every later frame as well. The page we
               go to holds an old picture, so all of it is announced. */
            page = 0; dst = page_ptr(c, 0); whole = 1;
            c->n_leave2++;
        }
        int y0 = -1, y1 = 0;
        const size_t rb = (size_t)c->w * 4;
        for (int y = 0; y < c->h; y++) {
            const uint8_t *src;
            /* which layers really show on this row, top down: a premultiplied layer whose row is all alpha 0 shows nothing
               (apps keep full-screen translucent windows over the page: 多看 has one over its reader, mostly empty), and a
               full-width row that is all alpha 255 hides everything under it. Only the rest is blended (docs/jank.md). */
            int base = -1, nvis = 0;
            unsigned char vis[32];
            for (size_t i = top; i-- > first;) {
                const hwc_layer_1_t *l = &list->hwLayers[i];
                if (!st[i] || y < l->displayFrame.top || y >= l->displayFrame.bottom) continue;
                if (bp[i] == 0) { vis[nvis++] = (unsigned char)i; continue; }     /* dim: always blended */
                int fullw = l->displayFrame.left <= 0 && l->displayFrame.right >= c->w;
                if (bp[i] != 4 || l->blending == HWC_BLENDING_NONE) {
                    if (fullw) { base = (int)i; break; }
                    vis[nvis++] = (unsigned char)i; continue;
                }
                int k = row_class(c, l, st[i], y);
                if (k == 0) continue;                                   /* transparent here */
                if (k == 2 && fullw) { base = (int)i; break; }          /* opaque over the full width */
                vis[nvis++] = (unsigned char)i;
            }
            if (base >= 0 && nvis == 0 && bp[base] == 4 && list->hwLayers[base].displayFrame.left <= 0) {
                /* one layer shows on the whole row: straight from its buffer */
                const hwc_layer_1_t *l = &list->hwLayers[base];
                const struct vd_handle *h = (const struct vd_handle *)l->handle;
                src = (const uint8_t *)(uintptr_t)h->base + ((size_t)(y - l->displayFrame.top + l->sourceCropi.top) * st[base] +
                      (size_t)(l->sourceCropi.left - l->displayFrame.left)) * 4;
                c->n_rows_direct++;
            } else {
                if (base >= 0) row_layer(c, c->rowbuf, &list->hwLayers[base], st[base], bp[base], y);
                /* No opaque layer under this row (a window that has come up but has not drawn yet, the gap between two
                 * windows during a transition): start from white, not from black. On e-ink a black screen that turns
                 * into the page a moment later costs a full black-to-white swing and reads as "the screen went black"
                 * (#584: opening a WeRead comment page on a 474 MB PW5 showed black for ~10 s while the page was still
                 * being drawn; #556). What an app paints black itself (video, picture viewers) is opaque and unchanged. */
                else memset(c->rowbuf, 0xff, rb);
                for (int j = nvis; j-- > 0;)
                    row_layer(c, c->rowbuf, &list->hwLayers[vis[j]], st[vis[j]], bp[vis[j]], y);
                src = (const uint8_t *)c->rowbuf;
                c->n_rows_blend++;
            }
            uint8_t *d = dst + (size_t)y * rb;
            if (memcmp(d, src, rb)) {
                memcpy(d, src, rb);
                if (y0 < 0) y0 = y;
                y1 = y + 1;
            }
        }
        if (whole) { notify(c, page, 0, 0); c->ovl_since_gles = 1; c->n_ovl++; }
        else if (y0 >= 0) { notify(c, page, y0, y1); c->ovl_since_gles = 1; c->n_ovl++; }
        else c->n_same++;
        c->last_us = (long)((now_ns() - t0) / 1000);
        c->sum_us += (unsigned long long)c->last_us;
        if (c->last_us > c->max_us) c->max_us = c->last_us;
    } else if (list->numHwLayers) {
        const hwc_layer_1_t *t = &list->hwLayers[list->numHwLayers - 1];
        const struct vd_handle *h = (const struct vd_handle *)t->handle;
        if (t->compositionType == HWC_FRAMEBUFFER_TARGET && h && h->magic == VD_MAGIC && (h->flags & VD_FLAG_FB)) {
            int pg = (int)((size_t)h->offset / c->page_bytes) & 1;
            /* No layer at all (the boot splash has just ended and no window is up yet, or the last window has gone
               and the next one has not drawn): SurfaceFlinger cleared this frame to black. On e-ink a black screen
               for several seconds reads as a crash and costs a full flash to get rid of: show white paper instead.
               prepare() took the lock for this GLES frame, so the bridge is not reading the page now. */
            if (nl == 0 && c->fb) { memset(page_ptr(c, pg), 0xff, c->page_bytes); c->n_empty++; }
            notify(c, pg, 0, 0);
            c->n_gles++;
        }
    }
    wunlock(c);
    return 0;
}

static void *vsync_thread(void *arg)
{
    struct ctx *c = arg;
    long long next = now_ns();
    for (;;) {
        pthread_mutex_lock(&c->lock);
        while (!c->vsync_on) { pthread_cond_wait(&c->cond, &c->lock); next = now_ns(); }
        pthread_mutex_unlock(&c->lock);
        next += c->period_ns;
        long long t = now_ns();
        if (next < t) next = t + c->period_ns - (t - next) % c->period_ns;
        struct timespec ts = { next / 1000000000LL, next % 1000000000LL };
        while (clock_nanosleep(CLOCK_MONOTONIC, TIMER_ABSTIME, &ts, NULL) == EINTR) {}
        if (c->vsync_on && c->procs && c->procs->vsync) c->procs->vsync(c->procs, HWC_DISPLAY_PRIMARY, next);
    }
    return NULL;
}

static int hwc_event_control(hwc_composer_device_1_t *dev, int disp, int event, int enabled)
{
    struct ctx *c = (struct ctx *)dev;
    if (disp != HWC_DISPLAY_PRIMARY || event != HWC_EVENT_VSYNC) return -EINVAL;
    pthread_mutex_lock(&c->lock);
    c->vsync_on = enabled != 0;
    pthread_cond_signal(&c->cond);
    pthread_mutex_unlock(&c->lock);
    return 0;
}

static int hwc_blank(hwc_composer_device_1_t *dev, int disp, int blank) { (void)dev; (void)disp; (void)blank; return 0; }

static int hwc_query(hwc_composer_device_1_t *dev, int what, int *value)
{
    struct ctx *c = (struct ctx *)dev;
    switch (what) {
    case HWC_BACKGROUND_LAYER_SUPPORTED: *value = 0; return 0;
    case HWC_VSYNC_PERIOD: *value = (int)c->period_ns; return 0;
    case HWC_DISPLAY_TYPES_SUPPORTED: *value = HWC_DISPLAY_PRIMARY_BIT; return 0;
    default: return -EINVAL;
    }
}

static void hwc_register_procs(hwc_composer_device_1_t *dev, hwc_procs_t const *procs) { ((struct ctx *)dev)->procs = procs; }

static void hwc_dump(hwc_composer_device_1_t *dev, char *buf, int len)
{
    struct ctx *c = (struct ctx *)dev;
    snprintf(buf, len, "hwc_kindle: %dx%d %ld Hz, frames written here %lu + unchanged %lu (last %ld us, max %ld us, avg %ld us), rows direct %lu blended %lu, GLES frames %lu, page syncs %lu, dim frames %lu (cap %d, page 2 %s, left page 2 %lu), force_gles=%d onepage=%d y8=%d (frames %lu, skipped same buffers %lu, rows saved %lu), fb.lock %s (waits %lu, timeouts %lu), empty frames shown white %lu\n",
             c->w, c->h, 1000000000L / c->period_ns, c->n_ovl, c->n_same, c->last_us, c->max_us,
             (c->n_ovl + c->n_same) ? (long)(c->sum_us / (c->n_ovl + c->n_same)) : 0L, c->n_rows_direct, c->n_rows_blend,
             c->n_gles, c->n_sync, c->n_dim, c->dim_cap, c->fb2_ok ? (c->fb2_failed ? "failed" : "yes") : "no bridge", c->n_leave2,
             c->force_gles, c->onepage, c->y8_on, c->n_y8, c->n_skip, c->n_rows_saved, c->lk ? "on" : "off", c->n_lockwait, c->n_locktimeout, c->n_empty);
}

static int hwc_get_configs(hwc_composer_device_1_t *dev, int disp, uint32_t *configs, size_t *num)
{
    (void)dev;
    if (disp != HWC_DISPLAY_PRIMARY) return -EINVAL;
    if (*num < 1) return 0;
    configs[0] = 0;
    *num = 1;
    return 0;
}

static int hwc_get_attributes(hwc_composer_device_1_t *dev, int disp, uint32_t config, const uint32_t *attr, int32_t *values)
{
    struct ctx *c = (struct ctx *)dev;
    (void)config;
    if (disp != HWC_DISPLAY_PRIMARY) return -EINVAL;
    for (int i = 0; attr[i] != HWC_DISPLAY_NO_ATTRIBUTE; i++) {
        switch (attr[i]) {
        case HWC_DISPLAY_VSYNC_PERIOD: values[i] = (int32_t)c->period_ns; break;
        case HWC_DISPLAY_WIDTH: values[i] = c->w; break;
        case HWC_DISPLAY_HEIGHT: values[i] = c->h; break;
        case HWC_DISPLAY_DPI_X: values[i] = 300 * 1000; break;
        case HWC_DISPLAY_DPI_Y: values[i] = 300 * 1000; break;
        default: return -EINVAL;     /* SurfaceFlinger asks again without the attributes we do not know */
        }
    }
    return 0;
}

static int hwc_close(hw_device_t *dev) { (void)dev; return 0; }      /* SurfaceFlinger never closes it while it runs */

static int hwc_open(const struct hw_module_t *module, const char *name, struct hw_device_t **device)
{
    if (strcmp(name, HWC_HARDWARE_COMPOSER)) return -EINVAL;
    if (access(KFB_FILE, R_OK | W_OK) != 0 || access(KFB_OFF, F_OK) == 0) {
        ALOGI("not used (%s)", access(KFB_OFF, F_OK) == 0 ? "switched off" : "no virtual framebuffer");
        return -ENODEV;
    }
    struct ctx *c = calloc(1, sizeof(*c));
    if (c) c->y8_sig_n = -1;
    if (!c) return -ENOMEM;
    c->w = 1272; c->h = 1696;
    FILE *f = fopen(KFB_INFO, "r");
    if (f) { if (fscanf(f, "%d %d", &c->w, &c->h) != 2) { c->w = 1272; c->h = 1696; } fclose(f); }
    int hz = 30;
    f = fopen(KFB_HZ, "r");
    if (f) { if (fscanf(f, "%d", &hz) != 1) hz = 30; fclose(f); }
    if (hz < 10 || hz > 60) hz = 30;
    c->period_ns = 1000000000L / hz;
    c->page_bytes = (size_t)c->w * c->h * 4;
    c->y8_bytes = (size_t)c->w * c->h;
    int fd = open(KFB_FILE, O_RDWR | O_CLOEXEC);
    if (fd < 0) { free(c); return -errno; }
    struct stat sb;
    if (fstat(fd, &sb) < 0 || (size_t)sb.st_size < c->page_bytes * 2) { close(fd); free(c); return -ENODEV; }
    c->fb = mmap(NULL, c->page_bytes * 2, PROT_READ | PROT_WRITE, MAP_SHARED, fd, 0);
    close(fd);
    if (c->fb == MAP_FAILED) { free(c); return -ENOMEM; }
    c->fifo = -1;
    c->page_noted = -1;
    c->onepage = access(KFB_ONEPAGE, F_OK) == 0;
    c->y8_want = access(KFB_Y8, F_OK) == 0;
    c->dim_cap = DIM_DEFAULT;
    c->rowbuf = malloc((size_t)c->w * 4);
    c->y8row = malloc((size_t)c->w);
    if (!c->rowbuf || !c->y8row) { free(c->rowbuf); free(c->y8row); munmap(c->fb, c->page_bytes * 2); free(c); return -ENOMEM; }
    if (c->y8_want && access(KFB_Y8OK, F_OK) == 0) c->y8_on = fby8_map(c);
    pthread_mutex_init(&c->lock, NULL);
    pthread_cond_init(&c->cond, NULL);
    c->dev.common.tag = HARDWARE_DEVICE_TAG;
    c->dev.common.version = HWC_DEVICE_API_VERSION_1_1;
    c->dev.common.module = (struct hw_module_t *)module;
    c->dev.common.close = hwc_close;
    c->dev.prepare = hwc_prepare;
    c->dev.set = hwc_set;
    c->dev.eventControl = hwc_event_control;
    c->dev.blank = hwc_blank;
    c->dev.query = hwc_query;
    c->dev.registerProcs = hwc_register_procs;
    c->dev.dump = hwc_dump;
    c->dev.getDisplayConfigs = hwc_get_configs;
    c->dev.getDisplayAttributes = hwc_get_attributes;
    pthread_create(&c->vthread, NULL, vsync_thread, c);
    ALOGI("virtual e-ink composer: %dx%d, %d Hz%s%s", c->w, c->h, hz, c->onepage ? ", one page" : "", c->y8_want ? (c->y8_on ? ", y8" : ", y8(wait)") : "");
    *device = &c->dev.common;
    return 0;
}

static struct hw_module_methods_t hwc_methods = { .open = hwc_open };

hwc_module_t HAL_MODULE_INFO_SYM = {
    .common = {
        .tag = HARDWARE_MODULE_TAG,
        .module_api_version = HWC_MODULE_API_VERSION_0_1,
        .hal_api_version = HARDWARE_HAL_API_VERSION,
        .id = HWC_HARDWARE_MODULE_ID,
        .name = "VeraDroid e-ink composer",
        .author = "VeraDroid",
        .methods = &hwc_methods,
    }
};
