/*
 * LD_PRELOAD shim for the native veradroid-input test (tests/vinput-test.sh): no real evdev / uinput needed.
 *
 *   VT_SRC=<path>   the touch "device" vinput opens (a FIFO the test writes struct input_event into). ioctls on it are
 *                   answered from VT_CAPS: B (goodix-ts gtx8: slots, tracking id, MT x/y, touch major, BTN_TOUCH),
 *                   A (MT x/y + touch major, no slots), AID (A + ABS_MT_TRACKING_ID), ST (ABS_X/ABS_Y + BTN_TOUCH).
 *                   VT_MAXX / VT_MAXY: the position ranges (default 1272 / 1696, one past the last pixel like fts_ts).
 *   VT_OUT=<dir>    /dev/input/uinput and /dev/uinput open <dir>/uinput0 (touch), uinput1 (keys), ... Every
 *                   struct input_event written there gets the CLOCK_MONOTONIC time of the write (latency check);
 *                   UI_SET_ABSBIT calls are listed in <dir>/uinputN.abs.
 *   VT_NOBTN=1      the touch device has no BTN_TOUCH (KT5 / KT6 pt_mt: the bridge makes it up for Android).
 *   VT_SLOTS=n      ABS_MT_SLOT is 0..n-1 (default 10; pt_mt has 32).
 *   VT_MTSTATE=<f>  EVIOCGMTSLOTS(ABS_MT_TRACKING_ID) works (otherwise ENOTTY, as on drivers without kernel slot state):
 *                   the tracking ids come from the events read so far, unless <f> exists: then only the slots listed
 *                   in it (whitespace separated) hold a finger -- "the kernel lost / never sent the lift" in a test.
 *   VT_PENKEY=<f>  EVIOCGKEY of the pen works and returns the state in this file (otherwise ENOTTY)
 *   VT_PEN=<path>   the pen "device" (--pen, a FIFO): a wacom-like digitizer (BTN_TOOL_PEN / RUBBER, BTN_TOUCH,
 *                   BTN_STYLUS / STYLUS2, ABS_X 0..VT_PMAXX (15725), ABS_Y 0..VT_PMAXY (20967), ABS_PRESSURE 0..4095).
 *                   Every EVIOCGRAB on it is appended to <VT_OUT>/pen.grab ("1" / "0").
 */
#define _GNU_SOURCE
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <linux/input.h>
#include <linux/uinput.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <time.h>
#include <unistd.h>

static int srcfd = -1, penfd = -1, ufds[8], nufd = 0;
static int mt_tid[64], mt_cur = 0, mt_init = 0;   /* slot state parsed from what vinput read (VT_MTSTATE) */
static void mt_track(const void *buf, ssize_t n)
{
    if (!mt_init) { for (int i = 0; i < 64; i++) mt_tid[i] = -1; mt_init = 1; }
    for (ssize_t o = 0; o + (ssize_t)sizeof(struct input_event) <= n; o += sizeof(struct input_event)) {
        const struct input_event *e = (const struct input_event *)((const char *)buf + o);
        if (e->type != EV_ABS) continue;
        if (e->code == ABS_MT_SLOT && e->value >= 0 && e->value < 64) mt_cur = e->value;
        else if (e->code == ABS_MT_TRACKING_ID) mt_tid[mt_cur] = e->value;
    }
}
ssize_t read(int fd, void *buf, size_t n)
{
    static ssize_t (*real)(int, void *, size_t);
    if (!real) real = dlsym(RTLD_NEXT, "read");
    ssize_t r = real(fd, buf, n);
    if (fd == srcfd && srcfd >= 0 && r > 0) mt_track(buf, r);
    return r;
}
static int is_ufd(int fd) { for (int i = 0; i < nufd; i++) if (ufds[i] == fd) return i; return -1; }

static int do_open(const char *path, int flags, mode_t mode, int (*real)(const char *, int, ...))
{
    const char *out = getenv("VT_OUT"), *src = getenv("VT_SRC");
    if (out && (!strcmp(path, "/dev/input/uinput") || !strcmp(path, "/dev/uinput")) && nufd < 8) {
        char p[512];
        snprintf(p, sizeof(p), "%s/uinput%d", out, nufd);
        int fd = real(p, O_WRONLY | O_CREAT | O_TRUNC, 0644);
        if (fd >= 0) ufds[nufd++] = fd;
        return fd;
    }
    int fd = real(path, flags, mode);
    if (src && !strcmp(path, src)) srcfd = fd;
    if (getenv("VT_PEN") && !strcmp(path, getenv("VT_PEN"))) penfd = fd;
    return fd;
}
int open(const char *path, int flags, ...)
{
    static int (*real)(const char *, int, ...);
    if (!real) real = dlsym(RTLD_NEXT, "open");
    mode_t m = 0;
    if (flags & O_CREAT) { va_list ap; va_start(ap, flags); m = va_arg(ap, int); va_end(ap); }
    return do_open(path, flags, m, real);
}
int open64(const char *path, int flags, ...)
{
    static int (*real)(const char *, int, ...);
    if (!real) real = dlsym(RTLD_NEXT, "open64");
    mode_t m = 0;
    if (flags & O_CREAT) { va_list ap; va_start(ap, flags); m = va_arg(ap, int); va_end(ap); }
    return do_open(path, flags, m, real);
}

ssize_t write(int fd, const void *buf, size_t n)
{
    static ssize_t (*real)(int, const void *, size_t);
    if (!real) real = dlsym(RTLD_NEXT, "write");
    if (is_ufd(fd) >= 0 && n == sizeof(struct input_event)) {
        struct input_event e;
        memcpy(&e, buf, sizeof(e));
        struct timespec ts;
        clock_gettime(CLOCK_MONOTONIC, &ts);
        e.time.tv_sec = ts.tv_sec; e.time.tv_usec = ts.tv_nsec / 1000;
        return real(fd, &e, sizeof(e));
    }
    return real(fd, buf, n);
}

static void setbit(void *bits, int len, int b) { if (b / 8 < len) ((unsigned char *)bits)[b / 8] |= 1 << (b % 8); }

int ioctl(int fd, unsigned long req, ...)
{
    static int (*real)(int, unsigned long, ...);
    if (!real) real = dlsym(RTLD_NEXT, "ioctl");
    va_list ap; va_start(ap, req); void *arg = va_arg(ap, void *); va_end(ap);
    int u = is_ufd(fd);
    if (u >= 0) {
        if (req == UI_SET_ABSBIT) {
            char p[512]; snprintf(p, sizeof(p), "%s/uinput%d.abs", getenv("VT_OUT"), u);
            FILE *f = fopen(p, "a"); if (f) { fprintf(f, "%ld\n", (long)arg); fclose(f); }
        }
        return 0;
    }
    if (fd == penfd && penfd >= 0) {
        if (_IOC_TYPE(req) == 'E' && _IOC_NR(req) == 0x90) {                     /* EVIOCGRAB */
            char p[512]; snprintf(p, sizeof(p), "%s/pen.grab", getenv("VT_OUT"));
            FILE *f = fopen(p, "a"); if (f) { fprintf(f, "%ld\n", (long)arg); fclose(f); }
            return 0;
        }
        if (_IOC_TYPE(req) == 'E' && _IOC_NR(req) >= 0x20 && _IOC_NR(req) < 0x40) {
            int ev = _IOC_NR(req) - 0x20, len = _IOC_SIZE(req);
            memset(arg, 0, len);
            if (ev == EV_KEY) { setbit(arg, len, BTN_TOOL_PEN); setbit(arg, len, BTN_TOOL_RUBBER); setbit(arg, len, BTN_TOUCH);
                                setbit(arg, len, BTN_STYLUS); setbit(arg, len, BTN_STYLUS2); }
            if (ev == EV_ABS) { setbit(arg, len, ABS_X); setbit(arg, len, ABS_Y); setbit(arg, len, ABS_PRESSURE); }
            return len;
        }
        if (_IOC_TYPE(req) == 'E' && _IOC_NR(req) >= 0x40 && _IOC_NR(req) < 0x40 + ABS_CNT) {
            int c = _IOC_NR(req) - 0x40;
            struct input_absinfo *ai = arg;
            memset(ai, 0, sizeof(*ai));
            if (c == ABS_X) ai->maximum = getenv("VT_PMAXX") ? atoi(getenv("VT_PMAXX")) : 15725;
            else if (c == ABS_Y) ai->maximum = getenv("VT_PMAXY") ? atoi(getenv("VT_PMAXY")) : 20967;
            else if (c == ABS_PRESSURE) ai->maximum = 4095;
            else { errno = EINVAL; return -1; }
            FILE *f = getenv("VT_PENKEY") ? fopen(getenv("VT_PENKEY"), "r") : NULL;
            if (f) { int k[5]; if (fscanf(f, "%d %d %d %d %d", k, k + 1, k + 2, k + 3, k + 4) == 5 && c <= ABS_Y) ai->value = k[3 + c]; fclose(f); }
            return 0;
        }
        if (_IOC_TYPE(req) == 'E' && _IOC_NR(req) == 0x18 && getenv("VT_PENKEY")) {   /* EVIOCGKEY: "<tip> <pen> <rubber> [<x> <y>]" */
            int tip = 0, pen = 0, rub = 0, len = _IOC_SIZE(req);
            FILE *f = fopen(getenv("VT_PENKEY"), "r");
            if (f) { if (fscanf(f, "%d %d %d", &tip, &pen, &rub) != 3) tip = pen = rub = 0; fclose(f); }
            memset(arg, 0, len);
            if (tip) setbit(arg, len, BTN_TOUCH);
            if (pen) setbit(arg, len, BTN_TOOL_PEN);
            if (rub) setbit(arg, len, BTN_TOOL_RUBBER);
            return len;
        }
        errno = ENOTTY;
        return -1;
    }
    if (fd != srcfd || srcfd < 0) return real(fd, req, arg);
    const char *caps = getenv("VT_CAPS"); if (!caps) caps = "B";
    int st = !strcmp(caps, "ST"), b = !strcmp(caps, "B"), aid = !strcmp(caps, "AID");
    int maxx = getenv("VT_MAXX") ? atoi(getenv("VT_MAXX")) : 1272, maxy = getenv("VT_MAXY") ? atoi(getenv("VT_MAXY")) : 1696;
    int pres = getenv("VT_PRES") ? atoi(getenv("VT_PRES")) : 0;   /* > 0: the panel has ABS_MT_PRESSURE 0..VT_PRES */
    if (_IOC_TYPE(req) == 'E' && _IOC_NR(req) == 0x90) return 0;                 /* EVIOCGRAB */
    if (_IOC_TYPE(req) == 'E' && _IOC_NR(req) >= 0x20 && _IOC_NR(req) < 0x40) {  /* EVIOCGBIT(ev, len) */
        int ev = _IOC_NR(req) - 0x20, len = _IOC_SIZE(req);
        memset(arg, 0, len);
        if (ev == EV_KEY) { if (!getenv("VT_NOBTN")) setbit(arg, len, BTN_TOUCH); setbit(arg, len, BTN_TOOL_FINGER); }
        if (ev == EV_ABS) {
            if (st) { setbit(arg, len, ABS_X); setbit(arg, len, ABS_Y); }
            else {
                setbit(arg, len, ABS_MT_POSITION_X); setbit(arg, len, ABS_MT_POSITION_Y); setbit(arg, len, ABS_MT_TOUCH_MAJOR);
                if (b) { setbit(arg, len, ABS_MT_SLOT); setbit(arg, len, ABS_X); setbit(arg, len, ABS_Y); }
                if (b || aid) setbit(arg, len, ABS_MT_TRACKING_ID);
                if (pres) setbit(arg, len, ABS_MT_PRESSURE);
            }
        }
        return len;
    }
    if (_IOC_TYPE(req) == 'E' && _IOC_NR(req) >= 0x40 && _IOC_NR(req) < 0x40 + ABS_CNT) {   /* EVIOCGABS(code) */
        int c = _IOC_NR(req) - 0x40;
        struct input_absinfo *ai = arg;
        memset(ai, 0, sizeof(*ai));
        int ok = 0;
        if (st) {
            if (c == ABS_X) { ai->maximum = maxx; ok = 1; }
            if (c == ABS_Y) { ai->maximum = maxy; ok = 1; }
        } else {
            if (c == ABS_MT_POSITION_X || (b && c == ABS_X)) { ai->maximum = maxx; ok = 1; }
            if (c == ABS_MT_POSITION_Y || (b && c == ABS_Y)) { ai->maximum = maxy; ok = 1; }
            if (c == ABS_MT_TOUCH_MAJOR) { ai->maximum = 255; ok = 1; }
            if (b && c == ABS_MT_SLOT) { ai->maximum = getenv("VT_SLOTS") ? atoi(getenv("VT_SLOTS")) - 1 : 9; ai->value = mt_cur; ok = 1; }
            if ((b || aid) && c == ABS_MT_TRACKING_ID) { ai->maximum = 65535; ok = 1; }
            if (pres && c == ABS_MT_PRESSURE) { ai->maximum = pres; ok = 1; }
        }
        if (!ok) { errno = EINVAL; return -1; }
        return 0;
    }
    if (_IOC_TYPE(req) == 'E' && _IOC_NR(req) == 0x0a && b && getenv("VT_MTSTATE")) {   /* EVIOCGMTSLOTS */
        if (!mt_init) mt_track(NULL, 0);
        int32_t *q = arg; int len = _IOC_SIZE(req) / 4 - 1;
        if (q[0] != ABS_MT_TRACKING_ID) { errno = EINVAL; return -1; }
        FILE *f = fopen(getenv("VT_MTSTATE"), "r");
        for (int i = 0; i < len; i++) q[1 + i] = i < 64 && !f ? mt_tid[i] : -1;
        if (f) { int s; while (fscanf(f, "%d", &s) == 1) if (s >= 0 && s < len) q[1 + s] = 1000 + s; fclose(f); }
        return 0;
    }
    errno = ENOTTY;
    return -1;
}
