/*
 * Host-native unit test for display/epd_lut.h (DARKEN 0..3 & BLEACH 0..3 LUT curves).
 * Build & run:
 *   clang -Wall -Wextra -Werror -O2 -I display tests/epd/lut_test.c -lm -o /tmp/lut_test && /tmp/lut_test
 */
#include <math.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include "epd_lut.h"

static int g_fails = 0;

static void check(int cond, const char *msg)
{
    if (!cond) {
        fprintf(stderr, "FAIL: %s\n", msg);
        g_fails++;
    }
}

static void legacy_lut(double gamma, uint8_t day[256], uint8_t dark[256])
{
    if (gamma < 1.0) gamma = 1.0;
    if (gamma > 2.5) gamma = 2.5;
    for (int i = 0; i < 256; i++) {
        day[i]  = (uint8_t)(pow(i / 255.0, gamma) * 255.0 + 0.5);
        dark[i] = (uint8_t)(255.0 - pow((255 - i) / 255.0, gamma) * 255.0 + 0.5);
    }
}

int main(void)
{
    const double gammas[] = { 1.0, 1.3, 1.6, 1.9, 2.2, 2.5 };
    const size_t ng = sizeof(gammas) / sizeof(gammas[0]);

    /* 1. Default (darken=0, bleach=0) must be byte-for-byte identical to legacy LUT */
    for (size_t gi = 0; gi < ng; gi++) {
        uint8_t day[256], dark[256], ref_day[256], ref_dark[256];
        epd_build_lut_tables(gammas[gi], 0, 0, day, dark);
        legacy_lut(gammas[gi], ref_day, ref_dark);
        check(memcmp(day, ref_day, 256) == 0, "default lut_day matches legacy byte-for-byte");
        check(memcmp(dark, ref_dark, 256) == 0, "default lut_dark matches legacy byte-for-byte");
    }

    /* 2. Monotonicity & endpoint invariants across all (gamma, darken, bleach) */
    for (size_t gi = 0; gi < ng; gi++) {
        for (int dk = 0; dk <= 3; dk++) {
            for (int bl = 0; bl <= 3; bl++) {
                uint8_t day[256], dark[256];
                epd_build_lut_tables(gammas[gi], dk, bl, day, dark);
                check(day[0] == 0 && day[255] == 255, "lut_day endpoints 0 and 255");
                check(dark[0] == 0 && dark[255] == 255, "lut_dark endpoints 0 and 255");
                for (int i = 0; i < 255; i++) {
                    if (day[i] > day[i + 1]) {
                        fprintf(stderr, "FAIL: lut_day non-monotonic g=%.1f dk=%d bl=%d i=%d (%u > %u)\n",
                                gammas[gi], dk, bl, i, day[i], day[i + 1]);
                        g_fails++;
                        break;
                    }
                    if (dark[i] > dark[i + 1]) {
                        fprintf(stderr, "FAIL: lut_dark non-monotonic g=%.1f dk=%d bl=%d i=%d (%u > %u)\n",
                                gammas[gi], dk, bl, i, dark[i], dark[i + 1]);
                        g_fails++;
                        break;
                    }
                }
            }
        }
    }

    /* 3. BLEACH: light backgrounds -> 255, dark text (<=127) untouched, lut_dark untouched */
    {
        uint8_t day[4][256], dark[4][256];
        const int thresholds[4] = { 255, 238, 222, 204 };
        for (int bl = 0; bl <= 3; bl++) {
            epd_build_lut_tables(1.3, 0, bl, day[bl], dark[bl]);
        }
        for (int bl = 1; bl <= 3; bl++) {
            check(day[bl][thresholds[bl]] == 255, "bleach threshold reaches pure white 255");
            check(day[bl][250] == 255, "near-white background bleached to 255");
            check(memcmp(dark[bl], dark[0], 256) == 0, "lut_dark safely skips bleach");
            for (int i = 0; i <= 127; i++) {
                if (day[bl][i] != day[0][i]) {
                    fprintf(stderr, "FAIL: bleach=%d altered dark pixel i=%d (%u vs %u)\n",
                            bl, i, day[bl][i], day[0][i]);
                    g_fails++;
                    break;
                }
            }
            for (int i = 0; i < 256; i++) {
                if (day[bl][i] < day[bl - 1][i]) {
                    fprintf(stderr, "FAIL: bleach level %d < level %d at i=%d\n", bl, bl - 1, i);
                    g_fails++;
                    break;
                }
            }
        }
        /* Smoothness: no giant cliff at bleach knee (i=127..135) */
        for (int bl = 1; bl <= 3; bl++) {
            int max_step = 0;
            for (int i = 0; i < 255; i++) {
                int step = (int)day[bl][i + 1] - (int)day[bl][i];
                if (step > max_step) max_step = step;
            }
            check(max_step <= 6, "bleach curve is smooth without hard-clip cliff");
        }
    }

    /* 4. DARKEN: mid/dark grays progressively darker, light backgrounds preserved, no hard-clip collapse */
    {
        uint8_t day[4][256], dark[4][256];
        for (int dk = 0; dk <= 3; dk++) {
            epd_build_lut_tables(1.3, dk, 0, day[dk], dark[dk]);
        }
        check(day[1][128] < day[0][128], "darken 1 deepens mid-gray 128");
        check(day[2][128] < day[1][128], "darken 2 deepens mid-gray 128 further");
        check(day[3][128] < day[2][128], "darken 3 deepens mid-gray 128 furthest");
        check(day[3][64] < day[0][64], "darken 3 deepens dark-gray 64");
        for (int dk = 1; dk <= 3; dk++) {
            for (int i = 0; i < 256; i++) {
                if (day[dk][i] > day[dk - 1][i]) {
                    fprintf(stderr, "FAIL: darken level %d > level %d at i=%d\n", dk, dk - 1, i);
                    g_fails++;
                    break;
                }
            }
        }
        /* Light gray background should not be heavily darkened */
        uint8_t d0[256], d3[256], dummy[256];
        epd_build_lut_tables(1.0, 0, 0, d0, dummy);
        epd_build_lut_tables(1.0, 3, 0, d3, dummy);
        check(d3[240] >= 235, "darken 3 preserves light gray background (240 >= 235)");

        /* Combined high contrast + strong darken still retains gray ramp at 128 */
        epd_build_lut_tables(2.2, 3, 0, d3, dummy);
        check(d3[128] > 10 && d3[128] < d0[128], "gamma=2.2 + darken=3 retains non-zero mid-gray");
    }

    /* 5. Combined DARKEN + BLEACH orthogonality */
    {
        uint8_t day[256], dark[256];
        epd_build_lut_tables(1.3, 3, 2, day, dark);
        check(day[222] == 255, "bleach=2 still reaches 255 when darken=3 is active");
        check(day[100] < 70, "darken=3 still deepens text when bleach=2 is active");
    }

    /* 6. Out-of-range parameter clamping */
    {
        uint8_t a[256], b[256], c[256], d[256];
        epd_build_lut_tables(0.2, -3, -9, a, b);
        epd_build_lut_tables(1.0, 0, 0, c, d);
        check(memcmp(a, c, 256) == 0 && memcmp(b, d, 256) == 0, "underflow params clamped cleanly");

        epd_build_lut_tables(9.9, 99, 42, a, b);
        epd_build_lut_tables(2.5, 3, 3, c, d);
        check(memcmp(a, c, 256) == 0 && memcmp(b, d, 256) == 0, "overflow params clamped cleanly");
    }

    if (g_fails == 0) {
        printf("EPD LUT UNIT TESTS OK\n");
        return 0;
    }
    fprintf(stderr, "EPD LUT UNIT TESTS FAILED (%d failures)\n", g_fails);
    return 1;
}
