/*
 * 测试用的假 libusb：装成一台插着的 PW6（USB 1949:9981），只答几个 PTP 请求。
 * 真的 libmtp + 真的 vdmtp.c 链接它，就能在没有 Kindle 的电脑上看 vdmtp 会不会让设备重新枚举（反馈 #548）。
 *   FAKE_ANDROID=1    设备信息里带 android.com 扩展（libmtp 打开后会据此把标志补回来）
 *   FAKE_NOSTORAGE=1  没有存储（Kindle 锁屏）
 *   FAKE_VID=<十进制>  换一个厂商号
 * 每次 libusb_reset_device 在 stderr 输出一行 FAKE_RESET，关闭会话输出 FAKE_CLOSE_SESSION。不进发布包。
 */
#include <libusb.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

static int D, H;      /* 当设备 / 句柄的地址用 */
#define DEV ((libusb_device *)&D)
#define HANDLE ((libusb_device_handle *)&H)
static unsigned char q[4][1024]; static int ql[4], qn, qi;

static int env(const char *n, int d) { const char *v = getenv(n); return v && *v ? atoi(v) : d; }
static unsigned char *p16(unsigned char *p, unsigned v) { *p++ = v; *p++ = v >> 8; return p; }
static unsigned char *p32(unsigned char *p, unsigned v) { return p16(p16(p, v), v >> 16); }
static unsigned char *pstr(unsigned char *p, const char *s) {
    size_t n = strlen(s);
    if (!n) { *p++ = 0; return p; }
    *p++ = n + 1;
    for (size_t i = 0; i <= n; i++) p = p16(p, (unsigned char)s[i]);
    return p;
}
static void push(int type, int code, unsigned tid, const unsigned char *d, int n) {
    unsigned char *p = p16(p16(p32(q[qn], 12 + n), type), code);
    p = p32(p, tid); if (n) memcpy(p, d, n);
    ql[qn++] = 12 + n;
}
static void request(const unsigned char *r) {
    int code = r[6] | r[7] << 8, rc = 0x2001; unsigned tid = r[8] | r[9] << 8;
    unsigned char b[900], *p = b;
    static const int ops[] = { 0x1001, 0x1002, 0x1003, 0x1004, 0x1005 };
    qn = qi = 0;
    if (code == 0x1001) {
        p = p16(p32(p16(p, 100), 6), 100);
        p = p16(pstr(p, env("FAKE_ANDROID", 0) ? "microsoft.com: 1.0; android.com: 1.0;" : "microsoft.com: 1.0;"), 0);
        p = p32(p, 5); for (int i = 0; i < 5; i++) p = p16(p, ops[i]);
        for (int i = 0; i < 4; i++) p = p32(p, 0);
        p = pstr(pstr(pstr(pstr(p, "Amazon"), "Kindle"), "1.0"), "FAKE0SERIAL");
    } else if (code == 0x1004) {
        if (env("FAKE_NOSTORAGE", 0)) p = p32(p, 0); else p = p32(p32(p, 1), 0x10001);
    } else if (code == 0x1005) {
        p = p16(p16(p16(p, 3), 2), 0);
        p = p32(p32(p32(p32(p, 1u << 30), 3), 1u << 29), 1); p = p32(p, 0xffffffffu);
        p = pstr(pstr(p, "Internal Storage"), "");
    } else if (code == 0x1003) fprintf(stderr, "FAKE_CLOSE_SESSION\n");
    else if (code != 0x1002) rc = 0x2005;
    if (p != b) push(2, code, tid, b, (int)(p - b));
    push(3, rc, tid, NULL, 0);
}

int libusb_bulk_transfer(libusb_device_handle *h, unsigned char ep, unsigned char *d, int n, int *x, unsigned t) {
    (void)h; (void)t;
    if (!(ep & 0x80)) { request(d); *x = n; return 0; }
    *x = 0;
    if (n == 0) return 0;
    if (qi >= qn) return LIBUSB_ERROR_TIMEOUT;
    *x = ql[qi] < n ? ql[qi] : n; memcpy(d, q[qi], *x); qi++;
    return 0;
}
int libusb_reset_device(libusb_device_handle *h) { (void)h; fprintf(stderr, "FAKE_RESET\n"); return 0; }

int libusb_init(libusb_context **c) { if (c) *c = NULL; return 0; }
int libusb_set_option(libusb_context *c, enum libusb_option o, ...) { (void)c; (void)o; return 0; }
ssize_t libusb_get_device_list(libusb_context *c, libusb_device ***l) { (void)c; *l = calloc(2, sizeof **l); (*l)[0] = DEV; return 1; }
void libusb_free_device_list(libusb_device **l, int u) { (void)u; free(l); }
uint8_t libusb_get_bus_number(libusb_device *d) { (void)d; return 1; }
uint8_t libusb_get_device_address(libusb_device *d) { (void)d; return 7; }
int libusb_get_device_descriptor(libusb_device *d, struct libusb_device_descriptor *o) {
    (void)d; memset(o, 0, sizeof *o);
    o->idVendor = env("FAKE_VID", 0x1949); o->idProduct = env("FAKE_PID", 0x9981); o->bNumConfigurations = 1; o->bcdUSB = 0x200;
    return 0;
}
static struct libusb_endpoint_descriptor eps[3] = {
    { .bEndpointAddress = 0x81, .bmAttributes = 2, .wMaxPacketSize = 512 },
    { .bEndpointAddress = 0x01, .bmAttributes = 2, .wMaxPacketSize = 512 },
    { .bEndpointAddress = 0x82, .bmAttributes = 3, .wMaxPacketSize = 28 },
};
static struct libusb_interface_descriptor alt = { .bNumEndpoints = 3, .bInterfaceClass = 6, .endpoint = eps };
static struct libusb_interface ifc = { .altsetting = &alt, .num_altsetting = 1 };
static struct libusb_config_descriptor cfg = { .bNumInterfaces = 1, .bConfigurationValue = 1, .interface = &ifc };
int libusb_get_config_descriptor(libusb_device *d, uint8_t i, struct libusb_config_descriptor **c) { (void)d; (void)i; *c = &cfg; return 0; }
int libusb_get_active_config_descriptor(libusb_device *d, struct libusb_config_descriptor **c) { (void)d; *c = &cfg; return 0; }
void libusb_free_config_descriptor(struct libusb_config_descriptor *c) { (void)c; }
int libusb_open(libusb_device *d, libusb_device_handle **h) { (void)d; *h = HANDLE; return 0; }
void libusb_close(libusb_device_handle *h) { (void)h; }
libusb_device *libusb_get_device(libusb_device_handle *h) { (void)h; return DEV; }
int libusb_set_configuration(libusb_device_handle *h, int c) { (void)h; (void)c; return 0; }
int libusb_claim_interface(libusb_device_handle *h, int i) { (void)h; (void)i; return 0; }
int libusb_release_interface(libusb_device_handle *h, int i) { (void)h; (void)i; return 0; }
int libusb_kernel_driver_active(libusb_device_handle *h, int i) { (void)h; (void)i; return 0; }
int libusb_detach_kernel_driver(libusb_device_handle *h, int i) { (void)h; (void)i; return 0; }
int libusb_clear_halt(libusb_device_handle *h, unsigned char e) { (void)h; (void)e; return 0; }
int libusb_control_transfer(libusb_device_handle *h, uint8_t t, uint8_t r, uint16_t v, uint16_t i, unsigned char *d, uint16_t n, unsigned o) {
    (void)h; (void)t; (void)r; (void)v; (void)i; (void)o; memset(d, 0, n); return n;
}
int libusb_get_string_descriptor_ascii(libusb_device_handle *h, uint8_t i, unsigned char *d, int n) { (void)h; (void)i; (void)d; (void)n; return -1; }
struct libusb_transfer *libusb_alloc_transfer(int n) { (void)n; return NULL; }
int libusb_submit_transfer(struct libusb_transfer *t) { (void)t; return -1; }
int libusb_handle_events_timeout_completed(libusb_context *c, struct timeval *t, int *d) { (void)c; (void)t; (void)d; return 0; }
