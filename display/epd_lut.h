/*
 * Pure 256-byte LUT construction for VeraDroid e-ink display enhancement.
 * Zero per-pixel CPU overhead: all contrast, dark-enhance and background-bleach
 * curves are precomputed into lut_day[256] / lut_dark[256].
 */
#ifndef VERADROID_EPD_LUT_H
#define VERADROID_EPD_LUT_H

#include <math.h>
#include <stdint.h>

static inline int epd_clamp_level(int v)
{
    return v < 0 ? 0 : (v > 3 ? 3 : v);
}

/*
 * Build daytime and dark-mode 256-byte LUTs.
 *   gamma  : contrast exponent [1.0 .. 2.5]
 *   darken : 0=off, 1=light, 2=medium, 3=strong (smooth mid/shadow darkening,
 *            preserves light backgrounds and avoids hard-clip aliasing)
 *   bleach : 0=off, 1=light, 2=medium, 3=strong (smooth C1 highlight stretch
 *            to pure white 255 for light gray/tinted backgrounds; protects dark
 *            text x <= 0.50; safely skipped in lut_dark for native dark mode)
 *
 * When darken == 0 && bleach == 0, the output is byte-for-byte identical to the
 * legacy gamma-only curve.
 */
static inline void epd_build_lut_tables(double gamma, int darken, int bleach,
                                        uint8_t lut_day[256], uint8_t lut_dark[256])
{
    static const double bleach_w[4] = { 1.0, 238.0 / 255.0, 222.0 / 255.0, 204.0 / 255.0 };
    static const double darken_d[4] = { 0.0, 0.35, 0.60, 0.82 };
    const double bleach_k = 0.50;

    if (gamma < 1.0) gamma = 1.0;
    if (gamma > 2.5) gamma = 2.5;
    darken = epd_clamp_level(darken);
    bleach = epd_clamp_level(bleach);

    if (darken == 0 && bleach == 0) {
        for (int i = 0; i < 256; i++) {
            lut_day[i]  = (uint8_t)(pow(i / 255.0, gamma) * 255.0 + 0.5);
            lut_dark[i] = (uint8_t)(255.0 - pow((255 - i) / 255.0, gamma) * 255.0 + 0.5);
        }
        return;
    }

    const double w = bleach_w[bleach];
    const double d = darken_d[darken];
    const double s = (bleach > 0) ? ((w - bleach_k) / (1.0 - bleach_k)) : 1.0;

    for (int i = 0; i < 256; i++) {
        /* Daytime LUT: bleach (highlight knee) -> gamma -> darken (shadow/midtone) */
        double x = i / 255.0;
        double xb = x;
        if (bleach > 0) {
            if (x >= w) {
                xb = 1.0;
            } else if (x > bleach_k) {
                double t = (x - bleach_k) / (w - bleach_k);
                xb = bleach_k + (1.0 - bleach_k) * (s * t + (1.0 - s) * t * t);
            }
        }
        double y = pow(xb, gamma);
        if (darken > 0 && y > 0.0 && y < 1.0) {
            y = y * (1.0 - d * pow(1.0 - y, 1.5));
        }
        double v_day = y * 255.0 + 0.5;
        if (v_day < 0.0) v_day = 0.0;
        if (v_day > 255.0) v_day = 255.0;
        lut_day[i] = (uint8_t)v_day;

        /* Dark-mode LUT: safely skip bleach so dark UI never bleaches to white;
           apply symmetric gamma + darken to keep light text crisp on dark pages. */
        double xd = (255 - i) / 255.0;
        double yd = pow(xd, gamma);
        if (darken > 0 && yd > 0.0 && yd < 1.0) {
            yd = yd * (1.0 - d * pow(1.0 - yd, 1.5));
        }
        double v_dark = 255.0 - yd * 255.0 + 0.5;
        if (v_dark < 0.0) v_dark = 0.0;
        if (v_dark > 255.0) v_dark = 255.0;
        lut_dark[i] = (uint8_t)v_dark;
    }
}

#endif /* VERADROID_EPD_LUT_H */
