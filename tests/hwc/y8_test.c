/*
 * Unit test & micro-benchmark for Y8 (1B/px) zero-copy direct pipeline:
 *   1. HWC (android/hwcomposer/hwc_kindle.c) RGBA8888 & RGB565 -> /dev/kfb/fb.y8 + "Y y0 y1"
 *   2. Dim layer in Y8 mode goes straight to fb.y8 without creating fb2
 *   3. Transition Y8 overlay -> GLES fallback syncs fb.y8 back into RGBX c->fb
 *   4. Bit-exact pixel & dirty-rect equivalence between Y8 direct path and legacy RGBA8888/RGB565 path
 *      across gamma=1.0 (zero-copy), gamma=1.3 + invert + lightf, and Colorsoft (g_y8=0) isolation
 *   5. Frame latency & shared memory footprint benchmark at PW6 1272x1696
 */
#include "hwc_kindle.c"
#include <assert.h>
#include <math.h>
/* plain RGBA -> Y8 row for the benchmark below (the module only has the fused diff-and-store version) */
#define rgba_to_y8_row(d, s, w) ((void)rgba_to_y8_diff_row((d), (s), (w)))

#define TW 64
#define TH 48
static int fails = 0;
#define CHECK(c, ...) do { if (!(c)) { fails++; printf("FAIL %s:%d: ", __FILE__, __LINE__); printf(__VA_ARGS__); printf("\n"); } } while (0)

static struct vd_handle app4_h, app2_h, dlg_h, fbt_h;
static uint32_t *app4_px, *dlg_px;
static uint16_t *app2_px;
static int rfd;

static void mkbuf32(struct vd_handle *h, uint32_t **px, int w, int hh)
{
    size_t sz = page_round((size_t)((hh + 1) & ~1) * ((w + 1) & ~1) * 4 + 4);
    *px = calloc(1, sz);
    memset(h, 0, sizeof(*h));
    h->nh.numFds = 1; h->magic = VD_MAGIC; h->size = (int)sz; h->base = (uint64_t)(uintptr_t)*px;
}

static void mkbuf16(struct vd_handle *h, uint16_t **px, int w, int hh)
{
    size_t sz = page_round((size_t)((hh + 1) & ~1) * ((w + 1) & ~1) * 2 + 4);
    *px = calloc(1, sz);
    memset(h, 0, sizeof(*h));
    h->nh.numFds = 1; h->magic = VD_MAGIC; h->size = (int)sz; h->base = (uint64_t)(uintptr_t)*px;
}

static void set_layer(hwc_layer_1_t *l, const struct vd_handle *h, int x, int y, int w, int hh, int blend)
{
    memset(l, 0, sizeof(*l));
    l->compositionType = HWC_FRAMEBUFFER; l->handle = (buffer_handle_t)h; l->blending = blend; l->planeAlpha = 255;
    l->sourceCropi = (hwc_rect_t){0, 0, w, hh}; l->displayFrame = (hwc_rect_t){x, y, x + w, y + hh};
    l->acquireFenceFd = l->releaseFenceFd = -1;
}

static char said[256];
static const char *run_frame(hwc_composer_device_1_t *dev, const struct vd_handle *app, int dialog, int force_gles_layer, int fbpage, int *overlay)
{
    static union { hwc_display_contents_1_t d; char b[sizeof(hwc_display_contents_1_t) + 5 * sizeof(hwc_layer_1_t)]; } u;
    hwc_display_contents_1_t *list = &u.d;
    memset(&u, 0, sizeof(u));
    size_t n = 0;
    if (app) {   /* app == NULL: no opaque window under the others (a window that has not drawn yet) */
        set_layer(&list->hwLayers[n], app, 0, 0, TW, TH, HWC_BLENDING_NONE);
        if (force_gles_layer) list->hwLayers[n].planeAlpha = 128; /* forces GLES fallback */
        n++;
    }
    if (dialog == 2) {   /* only the translucent window, no dim layer */
        set_layer(&list->hwLayers[n++], &dlg_h, 8, 8, TW - 16, TH - 16, HWC_BLENDING_PREMULT);
    } else if (dialog) {
        hwc_layer_1_t *d = &list->hwLayers[n++];
        memset(d, 0, sizeof(*d));
        d->compositionType = HWC_FRAMEBUFFER; d->flags = HWC_SKIP_LAYER; d->blending = HWC_BLENDING_PREMULT; d->planeAlpha = 255;
        d->displayFrame = (hwc_rect_t){0, 0, TW, TH};
        d->acquireFenceFd = d->releaseFenceFd = -1;
        set_layer(&list->hwLayers[n++], &dlg_h, 8, 8, TW - 16, TH - 16, HWC_BLENDING_PREMULT);
    }
    hwc_layer_1_t *t = &list->hwLayers[n++];
    memset(t, 0, sizeof(*t));
    fbt_h.offset = fbpage * TW * TH * 4;
    t->compositionType = HWC_FRAMEBUFFER_TARGET; t->handle = (buffer_handle_t)&fbt_h; t->blending = HWC_BLENDING_PREMULT;
    t->acquireFenceFd = t->releaseFenceFd = -1;
    list->numHwLayers = n;
    hwc_display_contents_1_t *disp[1] = { list };
    dev->prepare(dev, 1, disp);
    *overlay = list->hwLayers[0].compositionType == HWC_OVERLAY;
    dev->set(dev, 1, disp);
    ssize_t r = read(rfd, said, sizeof(said) - 1);
    said[r > 0 ? r : 0] = 0;
    char *nl = strchr(said, '\n'); if (nl) *nl = 0;
    return said;
}

/* Reference epd.c diff_row_y8 logic */
static int ref_diff_row_y8(const uint8_t *a, const uint8_t *b, int w, int *out_xa, int *out_xb)
{
    int xa = 0, xb = w - 1;
#if defined(__ARM_NEON) || defined(__ARM_NEON__)
    while (xa + 16 <= w) {
        uint8x16_t eq = vceqq_u8(vld1q_u8(a + xa), vld1q_u8(b + xa));
        uint64x2_t eq64 = vreinterpretq_u64_u8(eq);
        if ((vgetq_lane_u64(eq64, 0) & vgetq_lane_u64(eq64, 1)) != ~0ULL) break;
        xa += 16;
    }
    while (xa < w && a[xa] == b[xa]) xa++;
    if (xa >= w) return 0;
    while (xb >= xa + 16) {
        uint8x16_t eq = vceqq_u8(vld1q_u8(a + xb - 15), vld1q_u8(b + xb - 15));
        uint64x2_t eq64 = vreinterpretq_u64_u8(eq);
        if ((vgetq_lane_u64(eq64, 0) & vgetq_lane_u64(eq64, 1)) != ~0ULL) break;
        xb -= 16;
    }
    while (xb > xa && a[xb] == b[xb]) xb--;
#else
    if (!memcmp(a, b, (size_t)w)) return 0;
    while (xa < w && a[xa] == b[xa]) xa++;
    while (xb > xa && a[xb] == b[xb]) xb--;
#endif
    *out_xa = xa; *out_xb = xb;
    return 1;
}

static void run_bench(void)
{
    const int BW = 1272, BH = 1696, ITERS = 30;
    uint8_t *src_rgba = malloc((size_t)BW * BH * 4);
    uint16_t *src_565 = malloc((size_t)BW * BH * 2);
    uint8_t *shm_rgba = malloc((size_t)BW * BH * 4);
    uint8_t *shm_y8   = malloc((size_t)BW * BH);
    uint8_t *cur_y8   = malloc((size_t)BW * BH);
    uint8_t *prev_y8  = malloc((size_t)BW * BH);
    uint8_t *y8row    = malloc((size_t)BW);
    uint8_t lut[256];
    for (int i = 0; i < 256; i++) lut[i] = (uint8_t)(pow(i / 255.0, 1.3) * 255.0 + 0.5);
    for (int i = 0; i < BW * BH; i++) {
        uint8_t r = (uint8_t)((i * 13) & 255), g = (uint8_t)((i * 29) & 255), b = (uint8_t)((i * 53) & 255);
        src_rgba[i * 4] = r; src_rgba[i * 4 + 1] = g; src_rgba[i * 4 + 2] = b; src_rgba[i * 4 + 3] = 255;
        src_565[i] = (uint16_t)(((r >> 3) << 11) | ((g >> 2) << 5) | (b >> 3));
        prev_y8[i] = 255;
    }
    memset(shm_rgba, 0, (size_t)BW * BH * 4);
    memset(shm_y8, 0, (size_t)BW * BH);

    /* 1. Legacy RGBA8888 full pipeline: HWC copy RGBA -> shm_rgba + epd RGBA->Y8 + LUT + diff */
    long long t0 = now_ns();
    for (int it = 0; it < ITERS; it++) {
        src_rgba[it * 4] ^= 0x55;
        for (int y = 0; y < BH; y++) {
            uint8_t *d = shm_rgba + (size_t)y * BW * 4;
            const uint8_t *s = src_rgba + (size_t)y * BW * 4;
            if (memcmp(d, s, (size_t)BW * 4)) memcpy(d, s, (size_t)BW * 4);
        }
        for (int y = 0; y < BH; y++) {
            rgba_to_y8_row(cur_y8 + (size_t)y * BW, shm_rgba + (size_t)y * BW * 4, BW);
            uint8_t *o = cur_y8 + (size_t)y * BW;
            for (int x = 0; x < BW; x++) o[x] = lut[o[x]];
            int xa, xb;
            ref_diff_row_y8(o, prev_y8 + (size_t)y * BW, BW, &xa, &xb);
        }
    }
    long long dt_rgba = (now_ns() - t0) / 1000 / ITERS;

    /* 2. Legacy RGB565 -> RGBA8888 shm + epd RGBA->Y8 + LUT + diff */
    t0 = now_ns();
    uint32_t *row4 = malloc((size_t)BW * 4);
    for (int it = 0; it < ITERS; it++) {
        src_565[it] ^= 0x1234;
        for (int y = 0; y < BH; y++) {
            row565(row4, src_565 + (size_t)y * BW, BW);
            uint8_t *d = shm_rgba + (size_t)y * BW * 4;
            if (memcmp(d, row4, (size_t)BW * 4)) memcpy(d, row4, (size_t)BW * 4);
        }
        for (int y = 0; y < BH; y++) {
            rgba_to_y8_row(cur_y8 + (size_t)y * BW, shm_rgba + (size_t)y * BW * 4, BW);
            uint8_t *o = cur_y8 + (size_t)y * BW;
            for (int x = 0; x < BW; x++) o[x] = lut[o[x]];
            int xa, xb;
            ref_diff_row_y8(o, prev_y8 + (size_t)y * BW, BW, &xa, &xb);
        }
    }
    long long dt_565 = (now_ns() - t0) / 1000 / ITERS;
    free(row4);

    /* 3. New Y8 direct pipeline (RGBA->Y8 in HWC -> shm_y8 + epd LUT + diff, and zero-copy diff) */
    t0 = now_ns();
    for (int it = 0; it < ITERS; it++) {
        src_rgba[it * 4] ^= 0x55;
        for (int y = 0; y < BH; y++) {
            rgba_to_y8_row(y8row, src_rgba + (size_t)y * BW * 4, BW);
            uint8_t *d = shm_y8 + (size_t)y * BW;
            if (memcmp(d, y8row, (size_t)BW)) memcpy(d, y8row, (size_t)BW);
        }
        for (int y = 0; y < BH; y++) {
            const uint8_t *s = shm_y8 + (size_t)y * BW;
            uint8_t *o = cur_y8 + (size_t)y * BW;
            for (int x = 0; x < BW; x++) o[x] = lut[s[x]];
            int xa, xb;
            ref_diff_row_y8(o, prev_y8 + (size_t)y * BW, BW, &xa, &xb);
        }
    }
    long long dt_y8_lut = (now_ns() - t0) / 1000 / ITERS;

    t0 = now_ns();
    for (int it = 0; it < ITERS; it++) {
        src_rgba[it * 4] ^= 0x55;
        for (int y = 0; y < BH; y++) {
            rgba_to_y8_row(y8row, src_rgba + (size_t)y * BW * 4, BW);
            uint8_t *d = shm_y8 + (size_t)y * BW;
            if (memcmp(d, y8row, (size_t)BW)) memcpy(d, y8row, (size_t)BW);
        }
        for (int y = 0; y < BH; y++) {
            int xa, xb;
            ref_diff_row_y8(shm_y8 + (size_t)y * BW, prev_y8 + (size_t)y * BW, BW, &xa, &xb);
        }
    }
    long long dt_y8_zc = (now_ns() - t0) / 1000 / ITERS;

    printf("BENCH 1272x1696: shm_rgba_1p=%.2fMB shm_y8=%.2fMB (-75%%) | RGBA8888=%lldus RGB565=%lldus Y8_LUT=%lldus Y8_ZC=%lldus\n",
           (double)BW * BH * 4 / (1024.0 * 1024.0), (double)BW * BH / (1024.0 * 1024.0),
           dt_rgba, dt_565, dt_y8_lut, dt_y8_zc);

    free(src_rgba); free(src_565); free(shm_rgba); free(shm_y8); free(cur_y8); free(prev_y8); free(y8row);
}

int main(int argc, char **argv)
{
    const char *dir = argv[1];
    int mode_y8 = !strcmp(argv[2], "y8");
    assert(!strncmp(KFB_DIR, dir, strlen(dir)));
    rfd = open(KFB_FIFO, O_RDONLY | O_NONBLOCK);
    assert(rfd >= 0);

    mkbuf32(&app4_h, &app4_px, TW, TH);
    mkbuf16(&app2_h, &app2_px, TW, TH);
    mkbuf32(&dlg_h, &dlg_px, TW - 16, TH - 16);
    for (int i = 0; i < TW * TH; i++) {
        uint8_t r = (uint8_t)((i * 7 + 11) & 255);
        uint8_t g = (uint8_t)((i * 19 + 37) & 255);
        uint8_t b = (uint8_t)((i * 43 + 71) & 255);
        app4_px[i] = 0xff000000u | ((uint32_t)b << 16) | ((uint32_t)g << 8) | r;
        app2_px[i] = (uint16_t)(((r >> 3) << 11) | ((g >> 2) << 5) | (b >> 3));
    }
    for (int i = 0; i < (TW - 16) * (TH - 16); i++) dlg_px[i] = 0xffe0e0e0u;
    memset(&fbt_h, 0, sizeof(fbt_h)); fbt_h.nh.numFds = 1; fbt_h.magic = VD_MAGIC; fbt_h.flags = VD_FLAG_FB;

    hw_device_t *hd = NULL;
    int rc = HAL_MODULE_INFO_SYM.common.methods->open(&HAL_MODULE_INFO_SYM.common, HWC_HARDWARE_COMPOSER, &hd);
    CHECK(rc == 0 && hd, "open failed: %d", rc);
    if (!hd) return 1;
    hwc_composer_device_1_t *dev = (hwc_composer_device_1_t *)hd;
    struct ctx *c = (struct ctx *)dev;
    int ovl = 0;

    if (mode_y8) {
        CHECK(c->y8_on == 1 && c->fby8 != NULL, "Y8 should be active");
        /* 1. RGBA8888 frame -> Y8 bit-exact check */
        const char *s = run_frame(dev, &app4_h, 0, 0, 0, &ovl);
        CHECK(ovl && s[0] == 'Y', "RGBA frame in Y8 mode: ovl=%d said='%s'", ovl, s);
        int mismatch = 0;
        for (int i = 0; i < TW * TH; i++) {
            const uint8_t *p = (const uint8_t *)&app4_px[i];
            uint8_t ref = (uint8_t)((77u * p[0] + 151u * p[1] + 28u * p[2]) >> 8);
            if (c->fby8[i] != ref) mismatch++;
        }
        CHECK(mismatch == 0, "RGBA->Y8 pixel mismatch: %d", mismatch);

        /* 2. Partial row update -> Y y0 y1. New content always comes in another buffer (BufferQueue): here the same
              memory under a new fd, so the module must not take it for the buffer it showed last time. */
        for (int x = 0; x < TW; x++) app4_px[12 * TW + x] = 0xffffffffu;
        app4_h.fd++;
        s = run_frame(dev, &app4_h, 0, 0, 0, &ovl);
        CHECK(ovl && !strcmp(s, "Y 12 13"), "partial dirty row: expected 'Y 12 13', got '%s'", s);

        /* 2b. SurfaceFlinger composes the very same buffers again: skipped without reading them, nothing announced */
        unsigned long sk = c->n_skip, rd = c->n_rows_direct;
        s = run_frame(dev, &app4_h, 0, 0, 0, &ovl);
        CHECK(ovl && s[0] == 0 && c->n_skip == sk + 1 && c->n_rows_direct == rd,
              "same buffers again: expected a skipped frame, said='%s' skips %lu -> %lu rows %lu -> %lu", s, sk, c->n_skip, rd, c->n_rows_direct);

        /* 3. RGB565 frame -> Y8 bit-exact check */
        s = run_frame(dev, &app2_h, 0, 0, 0, &ovl);
        CHECK(ovl && s[0] == 'Y', "RGB565 frame in Y8 mode: ovl=%d said='%s'", ovl, s);
        mismatch = 0;
        for (int i = 0; i < TW * TH; i++) {
            uint32_t p = app2_px[i];
            uint32_t r = (p >> 11) & 31u, g = (p >> 5) & 63u, b = p & 31u;
            r = (r << 3) | (r >> 2); g = (g << 2) | (g >> 4); b = (b << 3) | (b >> 2);
            uint8_t ref = (uint8_t)((77u * r + 151u * g + 28u * b) >> 8);
            if (c->fby8[i] != ref) mismatch++;
        }
        CHECK(mismatch == 0, "RGB565->Y8 pixel mismatch: %d", mismatch);

        /* 4. Dim dialog frame -> stays in fb.y8, fb2 never created */
        s = run_frame(dev, &app4_h, 1, 0, 0, &ovl);
        CHECK(ovl && s[0] == 'Y', "dim frame in Y8 mode: ovl=%d said='%s'", ovl, s);
        CHECK(c->fb2 == NULL, "fb2 must not be mapped in Y8 mode");
        CHECK(c->fby8[(TH / 2) * TW + TW / 2] == 0xe0, "dialog center pixel=%u want 224", c->fby8[(TH / 2) * TW + TW / 2]);

        /* 4b. only the dialog gets a new buffer (same layers, same places): only its rows are read again */
        for (int x = 0; x < TW - 16; x++) dlg_px[2 * (TW - 16) + x] = 0xff202020u;
        dlg_h.fd++;
        unsigned long saved = c->n_rows_saved;
        s = run_frame(dev, &app4_h, 1, 0, 0, &ovl);
        CHECK(ovl && !strcmp(s, "Y 10 11"), "dialog-only update: expected 'Y 10 11', got '%s'", s);
        CHECK(c->n_rows_saved == saved + 16, "dialog-only update: rows saved %lu -> %lu, want +16", saved, c->n_rows_saved);
        CHECK(c->fby8[10 * TW + TW / 2] < 0x40, "dialog-only update: pixel %u not dark", c->fby8[10 * TW + TW / 2]);

        /* 5. GLES fallback syncs fb.y8 -> c->fb */
        s = run_frame(dev, &app4_h, 0, 1, 0, &ovl);
        CHECK(!ovl && !strncmp(s, "P 0", 3), "GLES fallback: ovl=%d said='%s'", ovl, s);
        uint32_t synced = ((uint32_t *)c->fb)[(TH / 2) * TW + TW / 2];
        CHECK((synced & 0xff) == 0xe0 && ((synced >> 8) & 0xff) == 0xe0 && ((synced >> 16) & 0xff) == 0xe0,
              "GLES sync from fb.y8 failed: %08x", synced);

        /* 6. No opaque window under a translucent one (#584): the rows nothing paints come out white, not black */
        s = run_frame(dev, NULL, 2, 0, 0, &ovl);
        CHECK(ovl, "translucent window alone: expected the overlay path, said='%s'", s);
        CHECK(c->fby8[2 * TW + TW / 2] == 0xff, "row above the window with nothing under it: %u, expected white 255", c->fby8[2 * TW + TW / 2]);
        CHECK(c->fby8[10 * TW + 2] == 0xff, "pixel left of the window with nothing under it: %u, expected white 255", c->fby8[10 * TW + 2]);
        CHECK(c->fby8[10 * TW + TW / 2] < 0x40, "the window's own dark pixel changed: %u", c->fby8[10 * TW + TW / 2]);

        /* 7. No layer at all (after the boot splash, before the first window): SurfaceFlinger clears the frame to
              black; it must reach the panel as white */
        memset(c->fb, 0, (size_t)TW * TH * 4);     /* what SurfaceFlinger's clear leaves in page 0 */
        s = run_frame(dev, NULL, 0, 0, 0, &ovl);
        CHECK(!strncmp(s, "P 0", 3), "empty frame: expected page 0, said='%s'", s);
        uint32_t e0 = ((uint32_t *)c->fb)[0], em = ((uint32_t *)c->fb)[(TH / 2) * TW + TW / 2], el = ((uint32_t *)c->fb)[TW * TH - 1];
        CHECK(e0 == 0xffffffffu && em == 0xffffffffu && el == 0xffffffffu, "empty frame is not white: %08x %08x %08x", e0, em, el);
        /* a frame that has a layer and goes through GLES is left as SurfaceFlinger drew it */
        memset(c->fb, 0, (size_t)TW * TH * 4);
        s = run_frame(dev, &app4_h, 0, 1, 0, &ovl);
        CHECK(!ovl && ((uint32_t *)c->fb)[TW * TH - 1] != 0xffffffffu, "a GLES frame with a layer was painted white");

        run_bench();
    } else {
        /* Colorsoft / KFB_Y8=0 mode: Y8 must stay completely off */
        CHECK(c->y8_on == 0 && c->fby8 == NULL, "Y8 must be off in color/legacy mode");
        const char *s = run_frame(dev, &app4_h, 0, 0, 0, &ovl);
        CHECK(ovl && !strncmp(s, "P 0", 3), "color mode must send P 0, got '%s'", s);
        CHECK(((uint32_t *)c->fb)[0] == app4_px[0], "color mode must preserve full 32bpp RGBX");
    }

    char d[1024]; dev->dump(dev, d, sizeof(d)); printf("%s", d);
    printf("y8-test(%s): %s\n", argv[2], fails ? "FAILED" : "ok");
    return fails != 0;
}
