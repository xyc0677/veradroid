/*
 * hwcomposer.kindle 像素格式检查 + 微基准（perf/render）。
 *   1. NEON row565()（565 -> RGBX，对话框 / 输入法 / 遮罩下面的 565 窗口行）与标量公式逐值一致（全部 65536 个 565 值）
 *   2. 一整帧单层全屏直通（hwc 的 solo 路径）：RGBA8888 -> Y8 与 RGB565 -> Y8 的耗时，“整页都变了”和“一点没变”两种
 *   3. 混合行（对话框遮罩）：565 底 + row565 + 遮罩 + RGBA->Y8 的一整帧
 * 编译（armhf，在模拟器或真机上跑，数字只看相对）：
 *   arm-linux-gnueabihf-gcc -O2 -std=gnu99 -static -mfpu=neon -mfloat-abi=hard -Itests/hwc/include -Iandroid/hwcomposer \
 *       -o fmt_bench tests/hwc/fmt_bench.c
 *   ./fmt_bench [宽 高 次数]     默认 1236 1648 20（PW6 的 Android 尺寸）
 */
#include "hwc_kindle.c"

static void row565_ref(uint32_t *d, const uint16_t *s, int w)
{
    for (int x = 0; x < w; x++) {
        uint32_t p = s[x];
        uint32_t r = (p >> 11) & 31, g = (p >> 5) & 63, b = p & 31;
        r = (r << 3) | (r >> 2); g = (g << 2) | (g >> 4); b = (b << 3) | (b >> 2);
        d[x] = 0xff000000u | (b << 16) | (g << 8) | r;
    }
}

static long long us(void) { struct timespec t; clock_gettime(CLOCK_MONOTONIC, &t); return t.tv_sec * 1000000LL + t.tv_nsec / 1000; }

int main(int argc, char **argv)
{
    int W = argc > 2 ? atoi(argv[1]) : 1236, H = argc > 2 ? atoi(argv[2]) : 1648, N = argc > 3 ? atoi(argv[3]) : 20;
    int fails = 0;
    /* 1 */
    static uint16_t all[65536 + 7]; static uint32_t a[65536 + 7], b[65536 + 7];
    for (int i = 0; i < 65536 + 7; i++) all[i] = (uint16_t)(i * 40503u);
    for (int i = 0; i < 65536; i++) all[i] = (uint16_t)i;
    row565(a, all, 65536 + 7); row565_ref(b, all, 65536 + 7);
    for (int i = 0; i < 65536 + 7; i++) if (a[i] != b[i]) { if (fails++ < 5) printf("FAIL row565 %04x: %08x != %08x\n", all[i], a[i], b[i]); }
    printf("row565 NEON == scalar: %s\n", fails ? "FAIL" : "ok");
    {   /* rgb565_to_y8_diff_row (NEON, 16 px) == scalar formula for every 565 value, and the dirty flag */
        static uint8_t yd[65536 + 7]; int f2 = 0;
        memset(yd, 0, sizeof yd);
        int ch = rgb565_to_y8_diff_row(yd, all, 65536 + 7);
        for (int i = 0; i < 65536 + 7; i++) {
            uint32_t q = b[i];
            uint8_t ref = (uint8_t)((77u * (q & 255) + 151u * ((q >> 8) & 255) + 28u * ((q >> 16) & 255)) >> 8);
            if (yd[i] != ref && f2++ < 5) printf("FAIL 565->Y8 %04x: %u != %u\n", all[i], yd[i], ref);
        }
        if (!ch || rgb565_to_y8_diff_row(yd, all, 65536 + 7)) { f2++; printf("FAIL 565->Y8 dirty flag\n"); }
        printf("rgb565_to_y8 NEON == scalar: %s\n", f2 ? "FAIL" : "ok");
        fails += f2;
    }
    /* 2: a page of "text": mostly white with dark runs, two different pages to alternate */
    uint32_t *p32[2]; uint16_t *p16[2];
    for (int k = 0; k < 2; k++) {
        p32[k] = malloc((size_t)W * H * 4); p16[k] = malloc((size_t)W * H * 2);
        for (int y = 0; y < H; y++) for (int x = 0; x < W; x++) {
            int ink = ((y / 40 + k) % 2 == 0) && ((x * 7 + y * 3 + k * 11) % 23 < 6);
            uint8_t v = ink ? 0x20 : 0xf8;
            p32[k][(size_t)y * W + x] = 0xff000000u | v << 16 | v << 8 | v;
            p16[k][(size_t)y * W + x] = (uint16_t)((v >> 3) << 11 | (v >> 2) << 5 | (v >> 3));
        }
    }
    uint8_t *y8 = calloc((size_t)W, H);
    long long t, d32c = 0, d16c = 0, d32s = 0, d16s = 0;
    for (int i = 0; i < N; i++) {
        t = us(); for (int y = 0; y < H; y++) rgba_to_y8_diff_row(y8 + (size_t)y * W, (const uint8_t *)(p32[i & 1] + (size_t)y * W), W); d32c += us() - t;
        t = us(); for (int y = 0; y < H; y++) rgba_to_y8_diff_row(y8 + (size_t)y * W, (const uint8_t *)(p32[i & 1] + (size_t)y * W), W); d32s += us() - t;
    }
    for (int i = 0; i < N; i++) {
        t = us(); for (int y = 0; y < H; y++) rgb565_to_y8_diff_row(y8 + (size_t)y * W, p16[i & 1] + (size_t)y * W, W); d16c += us() - t;
        t = us(); for (int y = 0; y < H; y++) rgb565_to_y8_diff_row(y8 + (size_t)y * W, p16[i & 1] + (size_t)y * W, W); d16s += us() - t;
    }
    /* the same picture in both formats must give the same gray (white / dark exact at these values) */
    int gm = 0;
    for (int y = 0; y < H; y += 7) {
        uint8_t r1[4096], r2[4096]; memset(r1, 1, W); memset(r2, 1, W);
        rgba_to_y8_diff_row(r1, (const uint8_t *)(p32[0] + (size_t)y * W), W); rgb565_to_y8_diff_row(r2, p16[0] + (size_t)y * W, W);
        for (int x = 0; x < W; x++) { int dd = r1[x] - r2[x]; if (dd < 0) dd = -dd; if (dd > gm) gm = dd; }
    }
    printf("solo frame %dx%d (us/frame): 8888 changed=%lld same=%lld | 565 changed=%lld same=%lld | max gray diff 8888 vs 565 = %d\n",
           W, H, d32c / N, d32s / N, d16c / N, d16s / N, gm);
    /* 3: blended rows under a dialog veil: 565 base -> RGBX row -> dim -> Y8 */
    uint32_t *row = malloc((size_t)W * 4); long long dr = 0, drr = 0;
    for (int i = 0; i < N; i++) {
        t = us(); for (int y = 0; y < H; y++) { row565(row, p16[i & 1] + (size_t)y * W, W); rgba_to_y8_diff_row(y8 + (size_t)y * W, (const uint8_t *)row, W); } dr += us() - t;
        t = us(); for (int y = 0; y < H; y++) { row565_ref(row, p16[i & 1] + (size_t)y * W, W); rgba_to_y8_diff_row(y8 + (size_t)y * W, (const uint8_t *)row, W); } drr += us() - t;
    }
    printf("blended frame (565 base -> RGBX -> Y8, us/frame): NEON row565=%lld scalar row565=%lld\n", dr / N, drr / N);
    /* app side proxy: clearing the window buffer before drawing a page */
    long long m32 = 0, m16 = 0;
    for (int i = 0; i < N; i++) {
        t = us(); memset(p32[0], 0xff, (size_t)W * H * 4); m32 += us() - t;
        t = us(); memset(p16[0], 0xff, (size_t)W * H * 2); m16 += us() - t;
    }
    printf("window clear (memset, us/frame): 8888=%lld 565=%lld\n", m32 / N, m16 / N);
    return fails ? 1 : 0;
}
