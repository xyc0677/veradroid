#include <stdio.h>
/* FBInk stand-in for the native veradroid-epd test (tests/epd-test.sh): no panel, every refresh is logged by epd.c
   itself; fbink_wait_for_complete sleeps like a PW6 panel (DU 135 ms, the rest 205 ms) so PACE / busy logic runs. */
#include <fcntl.h>
#include <stdlib.h>
#include <string.h>
#include <pthread.h>
#include <time.h>
#include <unistd.h>
#include "fbink.h"
static uint32_t last_marker = 0;
static int last_slow = 0;
/* STUB_SWIPE_HANG=1: an animated (swipe) refresh takes 3 s to complete, like the KT6 / rossini emulator ("wait timeout, lut status") */
static uint32_t hang_marker = 0;
/* STUB_IMX=1: an i.MX EPDC panel (mtk=0) the way the Kindle kernel behaves: fb_ioctl() holds one mutex across the driver
   ioctl, so a SEND_UPDATE waits while another thread is inside WAIT_FOR_UPDATE_COMPLETE; a refresh ends a fixed time after
   it was sent (DU 260 ms, gray 450 ms, like a PW3) and waiting for one that already ended returns at once. */
static pthread_mutex_t fb_mu = PTHREAD_MUTEX_INITIALIZER;
static long long done_at[4096];
static long long stub_ms(void) { struct timespec t; clock_gettime(CLOCK_MONOTONIC, &t); return (long long)t.tv_sec * 1000 + t.tv_nsec / 1000000; }
static int stub_imx(void) { return getenv("STUB_IMX") != NULL; }
/* STUB_COLLIDE=1 (MTK): the hwtcon collision rule (docs/official-source-review.md 1.1): an update that overlaps one still on
   the panel starts only when that one has finished; DU 135 ms, the rest 205 ms. fbink_wait_for_complete returns when the
   marker's own update is done, so the bridge's "panel done" lines show what the user would see. */
static int stub_collide(void) { return getenv("STUB_COLLIDE") != NULL && !stub_imx(); }
static int cx0[4096], cy0[4096], cx1[4096], cy1[4096];
int fbink_open(void) { return open("/dev/null", O_RDWR); }
int fbink_close(int fd) { return close(fd); }
int fbink_init(int fd, const FBInkConfig *restrict c) { (void)fd; (void)c; return 0; }
void fbink_get_state(const FBInkConfig *restrict c, FBInkState *restrict s)
{
    (void)c; memset(s, 0, sizeof(*s));
    s->is_mtk = !stub_imx(); s->screen_width = 1272; s->screen_height = 1696;
    if (getenv("STUB_ZELDA")) snprintf(s->device_platform, sizeof(s->device_platform), "Zelda");
    if (getenv("STUB_COLOR")) { s->has_color_panel = 1; s->bpp = 32; }
    else s->bpp = 8;
}
int fbink_print_raw_data(int fd, const unsigned char *restrict d, const int w, const int h, const size_t len, short x, short y,
                         const FBInkConfig *restrict c)
{
    (void)fd; (void)x; (void)y;
    if (stub_imx()) pthread_mutex_lock(&fb_mu);
    last_marker++;
    if (stub_imx()) { done_at[last_marker & 4095] = stub_ms() + ((c->wfm_mode == WFM_DU || c->wfm_mode == WFM_A2) ? 260 : 450); pthread_mutex_unlock(&fb_mu); } last_slow = c->wfm_mode != WFM_DU && c->wfm_mode != WFM_A2;
    if (stub_collide()) {
        pthread_mutex_lock(&fb_mu);
        long long now = stub_ms(), start = now;
        for (uint32_t k = last_marker > 64 ? last_marker - 64 : 1; k < last_marker; k++) {
            int i = k & 4095;
            if (done_at[i] > start && x < cx1[i] && x + w > cx0[i] && y < cy1[i] && y + h > cy0[i]) start = done_at[i];
        }
        int i = last_marker & 4095;
        cx0[i] = x; cy0[i] = y; cx1[i] = x + w; cy1[i] = y + h;
        done_at[i] = start + (last_slow ? 205 : 135);
        if (start > now) fprintf(stderr, "stub: collision, update %u waits %lld ms\n", last_marker, start - now);
        pthread_mutex_unlock(&fb_mu);
    }
    if (c->is_animated && getenv("STUB_SWIPE_HANG")) hang_marker = last_marker;
    if (c->is_animated) fprintf(stderr, "stub: swipe refresh\n");
    if (getenv("STUB_RECT")) fprintf(stderr, "stub: rect %dx%d+%d+%d\n", (int)w, (int)h, (int)x, (int)y);
    int bpp = (w > 0 && h > 0) ? (int)(len / ((size_t)w * (size_t)h)) : 0;
    if (bpp == 4) {
        fprintf(stderr, "stub: wfm=%d dither=%d full=%d bpp=4 px0=%u,%u,%u,%u\n", (int)c->wfm_mode, (int)c->dithering_mode, (int)c->is_flashing,
                (unsigned)d[0], (unsigned)d[1], (unsigned)d[2], (unsigned)d[3]);
    } else {
        fprintf(stderr, "stub: wfm=%d dither=%d full=%d\n", (int)c->wfm_mode, (int)c->dithering_mode, (int)c->is_flashing);   /* text dithering / CLEAN checks */
        const char *cr = getenv("STUB_CHECK_ROW");
        if (cr && *cr && w > 0 && h > 0) {
            int ry = atoi(cr);
            if (ry >= y && ry < y + h)
                fprintf(stderr, "stub: row=%d px=%u\n", ry, (unsigned)d[(size_t)(ry - y) * (size_t)w]);
        }
    }
    return 0;
}
int fbink_wait_for_complete(int fd, uint32_t m) { (void)fd;
    if (stub_collide()) { pthread_mutex_lock(&fb_mu); long long d = done_at[m & 4095] - stub_ms(); pthread_mutex_unlock(&fb_mu); if (d > 0) usleep((useconds_t)d * 1000); return 0; }
    if (stub_imx()) { pthread_mutex_lock(&fb_mu); long long d = done_at[m & 4095] - stub_ms(); if (d > 0) usleep((useconds_t)d * 1000); pthread_mutex_unlock(&fb_mu); return 0; } if (hang_marker && m == hang_marker) { int ms = atoi(getenv("STUB_SWIPE_HANG") ? getenv("STUB_SWIPE_HANG") : "1"); usleep((ms > 1 ? ms : 3000) * 1000); return 0; } usleep(last_slow ? 205000 : 135000); return 0; }
uint32_t fbink_get_last_marker(void) { return last_marker; }
int fbink_mtk_set_swipe_data(MTK_SWIPE_DIRECTION_INDEX_T d, uint8_t s) { (void)d; (void)s; return 0; }
