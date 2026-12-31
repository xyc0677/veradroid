#!/bin/sh
# Regression test for 180-degree (and 0/90/270) quick-gesture coordinate rotation & host sync.
# Verifies:
#   1. input/vinput.c coordinate & gesture logic compiled natively (macOS or Linux) across
#      0 / 90 / 180 / 270 deg, both 1:1 panels and non-1:1 scaled touch digitizers, and live
#      0 -> 180 flips without --rotate (ROT_ON=0).
#   2. Host scripts (pw6 / k49 / legacy): gestures_write keeps ROTATE synced with $W/rotate,
#      rotate_apply updates $W/rotate before gestures_write, and left-handed launch persists KFB_ROTATE=180.
set -eu

R=$(cd "$(dirname "$0")/.." && pwd)
T=$(mktemp -d)
trap 'rm -rf "$T"' EXIT

PASS=0
FAIL=0
ok() { PASS=$((PASS + 1)); printf 'PASS: %s\n' "$1"; }
bad() { FAIL=$((FAIL + 1)); printf 'FAIL: %s\n' "$1" >&2; }

# 1. Shell syntax check on all modified host scripts
for line in pw6 k49 legacy; do
    for f in container.sh settings.sh cmd.sh; do
        if sh -n "$R/host/$line/boot/lib/$f"; then
            ok "sh -n host/$line/boot/lib/$f"
        else
            bad "sh -n host/$line/boot/lib/$f"
        fi
    done
done

# 2. Host rotation sync checks (pw6 / k49 / legacy)
for line in pw6 k49 legacy; do
    grep -q 'vd_conf_set "\$SYS/settings.conf" KFB_ROTATE 180' "$R/host/$line/boot/lib/container.sh" \
        && ok "$line container.sh persists left-handed KFB_ROTATE=180" \
        || bad "$line container.sh missing left-handed KFB_ROTATE=180 persist"

    grep -q '_gw_rot=\$(cat \$W/rotate 2>/dev/null)' "$R/host/$line/boot/lib/settings.sh" \
        && ok "$line settings.sh gestures_write reads live \$W/rotate" \
        || bad "$line settings.sh gestures_write does not read \$W/rotate"

    # Verify rotate_apply writes $W/rotate before calling gestures_write
    if awk '/^rotate_apply\(\)/,/^}/ {
        if ($0 ~ /echo \$rnew > \$W\/rotate/) wr = NR
        if ($0 ~ /gestures_write/) gw = NR
    } END { exit !(wr > 0 && gw > 0 && wr < gw) }' "$R/host/$line/boot/lib/cmd.sh"; then
        ok "$line cmd.sh rotate_apply updates \$W/rotate before gestures_write"
    else
        bad "$line cmd.sh rotate_apply ordering wrong"
    fi
done

# 3. Functional shell test of gestures_write & rotate_apply (pw6)
WT="$T/shm"
XT="$WT/kfb"
SYST="$T/sys"
mkdir -p "$WT" "$XT" "$SYST"
EPD_LOG="$T/epd.sent"
: > "$EPD_LOG"
sh -c '
    VD="'"$R"'/host/pw6"; W="'"$WT"'"; X="'"$XT"'"; SYS="'"$SYST"'"
    KFB_ROTATE=0; KFB_AUTO_ROTATE=1; G_BL=kindle; G_EDGE_THIRDS=1; PAGE_KEYS=
    . "'"$R"'/host/pw6/boot/lib/settings.sh"
    rot_deg() { case "$KFB_ROTATE" in 90|180|270) echo "$KFB_ROTATE" ;; *) echo 0 ;; esac; }
    alive() { return 0; }
    t() { :; }
    epd_send() { echo "$*" >> "'"$EPD_LOG"'"; }
    . "'"$R"'/host/pw6/boot/lib/cmd.sh"
    set -e

    # Simulate live 180 rotation already active in $W/rotate while KFB_ROTATE in memory was reset to 0
    echo 180 > "$W/rotate"
    touch "$W/rotate.live"
    KFB_ROTATE=0
    gestures_write
    grep -q "^ROTATE=180$" "$W/gestures"

    # Simulate rotate_apply 180 -> 0 live
    KFB_ROTATE=0
    rotate_apply
    [ "$(cat "$W/rotate")" = "0" ]
    grep -q "^ROTATE=0$" "$W/gestures"
    grep -q "^ROT 0$" "'"$EPD_LOG"'"

    # Simulate rotate_apply 0 -> 180 live
    KFB_ROTATE=180
    rotate_apply
    [ "$(cat "$W/rotate")" = "180" ]
    grep -q "^ROTATE=180$" "$W/gestures"
    grep -q "^ROT 180$" "'"$EPD_LOG"'"
' && ok "functional gestures_write + rotate_apply live sync" \
  || bad "functional gestures_write + rotate_apply live sync"

# 4. Native C regression test extracting the exact rotation/scaling/gesture functions from input/vinput.c
cat > "$T/gen_test.py" <<'PYEOF'
import re, sys

src_path, out_path = sys.argv[1], sys.argv[2]
with open(src_path, 'r', encoding='utf-8') as f:
    src = f.read()

def extract_block(start_pat, end_pat):
    m1 = re.search(start_pat, src, re.M)
    if not m1:
        raise RuntimeError(f"start not found: {start_pat}")
    m2 = re.search(end_pat, src[m1.start():], re.M)
    if not m2:
        raise RuntimeError(f"end not found: {end_pat}")
    return src[m1.start():m1.start() + m2.end()]

in_corner_fn = extract_block(r'^static int in_corner\(', r'^\}')
rot_block = extract_block(r'^static int sx_min = 0,', r'^static void rot_frame\([^\)]*\)\n\{[\s\S]*?^\}')

# Strip gconf_load() call inside rot_frame for pure unit test
rot_block = rot_block.replace('if (md == IDLE) gconf_load();', '(void)0;')

c_code = r'''
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <stdint.h>

#ifdef __linux__
#include <linux/input.h>
#else
struct input_event {
    uint16_t type;
    uint16_t code;
    int32_t value;
};
#define EV_SYN 0x00
#define EV_KEY 0x01
#define EV_ABS 0x03
#define SYN_REPORT 0
#define ABS_X 0x00
#define ABS_Y 0x01
#define ABS_MT_SLOT 0x2f
#define ABS_MT_POSITION_X 0x35
#define ABS_MT_POSITION_Y 0x36
#define ABS_MT_TRACKING_ID 0x39
#endif

static int W = 1986, H = 2648, PW = 1986, PH = 2648, VW = 1986;
static int ROT = 0, ROT_ON = 0;
static int EDGE = 187, EDGE_TOP = 234, EDGE_SWIPE = 60, CORNER = 160;
static char G_CORNERS[24] = "all";

''' + in_corner_fn + "\n\n" + rot_block + r'''

static int fails = 0, checks = 0;
#define CHECK(cond, msg, ...) do { \
    checks++; \
    if (!(cond)) { fails++; fprintf(stderr, "FAIL: " msg "\n", ##__VA_ARGS__); } \
} while (0)

typedef struct { int x, y, rx, ry; } Pt;

static Pt map_hw(int px, int py) {
    struct input_event fr[3];
    memset(fr, 0, sizeof(fr));
    fr[0].type = EV_ABS; fr[0].code = ABS_MT_POSITION_X; fr[0].value = px;
    fr[1].type = EV_ABS; fr[1].code = ABS_MT_POSITION_Y; fr[1].value = py;
    fr[2].type = EV_SYN; fr[2].code = SYN_REPORT; fr[2].value = 0;
    rot_frame(fr, 3, 1);
    Pt p = {0, 0, 0, 0};
    for (int i = 0; i < 2; i++) {
        if (fr[i].code == ABS_MT_POSITION_X) { p.rx = fr[i].value; p.x = raw_to_log_x(fr[i].value); }
        else if (fr[i].code == ABS_MT_POSITION_Y) { p.ry = fr[i].value; p.y = raw_to_log_y(fr[i].value); }
    }
    return p;
}

static Pt map_inj(int px, int py) {
    struct input_event fr[3];
    memset(fr, 0, sizeof(fr));
    fr[0].type = EV_ABS; fr[0].code = ABS_MT_POSITION_X; fr[0].value = px;
    fr[1].type = EV_ABS; fr[1].code = ABS_MT_POSITION_Y; fr[1].value = py;
    fr[2].type = EV_SYN; fr[2].code = SYN_REPORT; fr[2].value = 0;
    rot_frame(fr, 3, 0);
    Pt p = {0, 0, 0, 0};
    for (int i = 0; i < 2; i++) {
        if (fr[i].code == ABS_MT_POSITION_X) { p.rx = fr[i].value; p.x = raw_to_log_x(fr[i].value); }
        else if (fr[i].code == ABS_MT_POSITION_Y) { p.ry = fr[i].value; p.y = raw_to_log_y(fr[i].value); }
    }
    return p;
}

/* Convert logical pixel (lx, ly) to physical panel pixel (px, py) for current ROT (inverse of rot_event). */
static void log_to_panel(int lx, int ly, int *px, int *py) {
    switch (ROT) {
    case 0:   *px = lx; *py = ly; break;
    case 90:  *px = VW - 1 - ly; *py = lx; break;
    case 180: *px = VW - 1 - lx; *py = PH - 1 - ly; break;
    case 270: *px = ly; *py = PH - 1 - lx; break;
    }
}

/* Convert panel pixel (px, py) to raw digitizer axis values */
static void panel_to_raw(int px, int py, int *rx, int *ry) {
    *rx = sx_min + (int)(((long long)px * (sx_max - sx_min) + (VW - 1) / 2) / (VW - 1));
    *ry = sy_min + (int)(((long long)py * (sy_max - sy_min) + (PH - 1) / 2) / (PH - 1));
}

static void setup_case(int pw, int ph, int sxmin, int sxmax, int symin, int symax, int rot, int rot_on) {
    PW = pw; PH = ph; VW = pw;
    ROT = rot; ROT_ON = rot_on;
    if (rot == 90 || rot == 270) { W = ph; H = pw; } else { W = pw; H = ph; }
    sx_min = sxmin; sx_max = sxmax; sy_min = symin; sy_max = symax;
    EDGE = (H > 1800) ? (120 * H / 1696) : 120;
    EDGE_TOP = (H > 1800) ? (150 * H / 1696) : 150;
}

static void verify_all_gestures(const char *tag) {
    int px, py, rx, ry;
    const char *cn = NULL;

    /* 1. Top pull-down panel gesture (logical top edge -> pull down) */
    log_to_panel(W / 2, 30, &px, &py);
    panel_to_raw(px, py, &rx, &ry);
    Pt t0 = map_hw(rx, ry);
    log_to_panel(W / 2, 30 + EDGE_SWIPE + 80, &px, &py);
    panel_to_raw(px, py, &rx, &ry);
    Pt t1 = map_hw(rx, ry);
    CHECK(t0.y < EDGE_TOP && (t1.y - t0.y) > EDGE_SWIPE && abs(t1.y - t0.y) > abs(t1.x - t0.x),
          "%s top pull-down: t0=(%d,%d) t1=(%d,%d) EDGE_TOP=%d", tag, t0.x, t0.y, t1.x, t1.y, EDGE_TOP);

    /* 2. Bottom edge 3-segment swipe-up (G_EB_L / G_EB_M / G_EB_R) */
    int bx_pos[3] = { W / 6, W / 2, W - W / 6 };
    for (int seg = 0; seg < 3; seg++) {
        log_to_panel(bx_pos[seg], H - 30, &px, &py);
        panel_to_raw(px, py, &rx, &ry);
        Pt b0 = map_hw(rx, ry);
        log_to_panel(bx_pos[seg], H - 30 - EDGE_SWIPE - 80, &px, &py);
        panel_to_raw(px, py, &rx, &ry);
        Pt b1 = map_hw(rx, ry);
        int third = b0.x < W / 3 ? 0 : b0.x >= W - W / 3 ? 2 : 1;
        CHECK(b0.y > H - EDGE && (b1.y - b0.y) < -EDGE_SWIPE && third == seg,
              "%s bottom third %d: b0=(%d,%d) b1=(%d,%d) third=%d H=%d EDGE=%d",
              tag, seg, b0.x, b0.y, b1.x, b1.y, third, H, EDGE);
    }

    /* 3. Four corners (G_TL, G_TR, G_BL, G_BR) */
    struct { const char *name; int lx, ly; } corners[4] = {
        { "tl", 40, 40 },
        { "tr", W - 40, 40 },
        { "bl", 40, H - 40 },
        { "br", W - 40, H - 40 },
    };
    for (int i = 0; i < 4; i++) {
        log_to_panel(corners[i].lx, corners[i].ly, &px, &py);
        panel_to_raw(px, py, &rx, &ry);
        Pt c = map_hw(rx, ry);
        cn = NULL;
        int hit = in_corner(c.x, c.y, &cn);
        CHECK(hit && cn && strcmp(cn, corners[i].name) == 0,
              "%s corner %s: mapped=(%d,%d) hit=%d got=%s",
              tag, corners[i].name, c.x, c.y, hit, cn ? cn : "null");
    }

    /* 4. Two-finger left/right half (light vs warmth) and vertical swipe direction */
    log_to_panel(W / 4, H / 2, &px, &py); panel_to_raw(px, py, &rx, &ry);
    Pt lf0 = map_hw(rx, ry);
    log_to_panel(W / 4, H / 2 - 200, &px, &py); panel_to_raw(px, py, &rx, &ry);
    Pt lf1 = map_hw(rx, ry);
    CHECK(lf0.x < W / 2 && (lf1.y - lf0.y) < -120,
          "%s two-finger left up (light+): (%d,%d)->(%d,%d)", tag, lf0.x, lf0.y, lf1.x, lf1.y);

    log_to_panel(W * 3 / 4, H / 2, &px, &py); panel_to_raw(px, py, &rx, &ry);
    Pt rt0 = map_hw(rx, ry);
    log_to_panel(W * 3 / 4, H / 2 + 200, &px, &py); panel_to_raw(px, py, &rx, &ry);
    Pt rt1 = map_hw(rx, ry);
    CHECK(rt0.x >= W / 2 && (rt1.y - rt0.y) > 120,
          "%s two-finger right down (warmth-): (%d,%d)->(%d,%d)", tag, rt0.x, rt0.y, rt1.x, rt1.y);

    /* 5. TapZones (left 25% = prev, right 25% = next, center = pass-through) */
    log_to_panel(W * 10 / 100, H / 2, &px, &py); panel_to_raw(px, py, &rx, &ry);
    Pt tzl = map_hw(rx, ry);
    CHECK(tzl.x < W * 25 / 100 && tzl.y >= H * 12 / 100 && tzl.y <= H - H / 10,
          "%s tapzone left: (%d,%d)", tag, tzl.x, tzl.y);
    log_to_panel(W * 90 / 100, H / 2, &px, &py); panel_to_raw(px, py, &rx, &ry);
    Pt tzr = map_hw(rx, ry);
    CHECK(tzr.x >= W - W * 25 / 100 && tzr.y >= H * 12 / 100 && tzr.y <= H - H / 10,
          "%s tapzone right: (%d,%d)", tag, tzr.x, tzr.y);

    /* 6. Output raw range consistency for uinput (rx, ry within expected uinput range) */
    log_to_panel(W - 40, H - 40, &px, &py); panel_to_raw(px, py, &rx, &ry);
    Pt br = map_hw(rx, ry);
    if (ROT_ON) {
        CHECK(br.rx >= 0 && br.rx < W && br.ry >= 0 && br.ry < H,
              "%s uinput range (ROT_ON): rx=%d ry=%d", tag, br.rx, br.ry);
    } else {
        CHECK(br.rx >= sx_min && br.rx <= sx_max && br.ry >= sy_min && br.ry <= sy_max,
              "%s uinput range (!ROT_ON): rx=%d ry=%d raw=[%d..%d,%d..%d]",
              tag, br.rx, br.ry, sx_min, sx_max, sy_min, sy_max);
    }
}

int main(void) {
    /* Case 1: KS3 1986x2648 with 1:1 touch axes, all 4 rotations (ROT_ON=1) */
    int rots[4] = { 0, 90, 180, 270 };
    for (int i = 0; i < 4; i++) {
        char tag[64];
        snprintf(tag, sizeof(tag), "KS3-1to1-ROT_ON-%d", rots[i]);
        setup_case(1986, 2648, 0, 1985, 0, 2647, rots[i], 1);
        verify_all_gestures(tag);
    }

    /* Case 2: KS3 1986x2648 booted at 0 deg (ROT_ON=0) -> live 180 flip, 1:1 touch axes */
    setup_case(1986, 2648, 0, 1985, 0, 2647, 0, 0);
    verify_all_gestures("KS3-1to1-live-0");
    ROT = 180;
    verify_all_gestures("KS3-1to1-live-180");

    /* Case 3: KS3 1986x2648 with non-1:1 high-res digitizer (0..4095 x 0..4095), ROT_ON=0 -> live 180 */
    setup_case(1986, 2648, 0, 4095, 0, 4095, 0, 0);
    verify_all_gestures("KS3-4095-live-0");
    ROT = 180;
    verify_all_gestures("KS3-4095-live-180");

    /* Case 4: KS3 1986x2648 with non-1:1 smaller digitizer (0..1200 x 0..1600), ROT_ON=0 -> live 180 */
    setup_case(1986, 2648, 0, 1200, 0, 1600, 0, 0);
    verify_all_gestures("KS3-1200x1600-live-0");
    ROT = 180;
    verify_all_gestures("KS3-1200x1600-live-180");

    /* Case 5: KS3 1986x2648 with non-1:1 32767 digitizer, all 4 rotations (ROT_ON=1) */
    for (int i = 0; i < 4; i++) {
        char tag[64];
        snprintf(tag, sizeof(tag), "KS3-32767-ROT_ON-%d", rots[i]);
        setup_case(1986, 2648, 0, 32767, 0, 32767, rots[i], 1);
        verify_all_gestures(tag);
    }

    /* Case 6: Injected events (from_hw=0) on non-1:1 digitizer with ROT_ON=0 at 0 and 180 */
    setup_case(1986, 2648, 0, 4095, 0, 4095, 0, 0);
    Pt i0 = map_inj(100, 30);
    CHECK(i0.x >= 98 && i0.x <= 102 && i0.y >= 28 && i0.y <= 32,
          "inject-4095-live-0: got=(%d,%d) raw=(%d,%d)", i0.x, i0.y, i0.rx, i0.ry);
    ROT = 180;
    Pt i180 = map_inj(1985 - 100, 2647 - 30);
    CHECK(i180.x >= 98 && i180.x <= 102 && i180.y >= 28 && i180.y <= 32 && i180.rx >= 0 && i180.rx <= 4095,
          "inject-4095-live-180: got=(%d,%d) raw=(%d,%d)", i180.x, i180.y, i180.rx, i180.ry);

    printf("C-UNIT: %d checks, %d failed\n", checks, fails);
    return fails ? 1 : 0;
}
'''

with open(out_path, 'w', encoding='utf-8') as f:
    f.write(c_code)
PYEOF

python3 "$T/gen_test.py" "$R/input/vinput.c" "$T/rot_test.c"
if cc -O2 -Wall -Wextra -o "$T/rot_test" "$T/rot_test.c" && "$T/rot_test"; then
    ok "C rotation & gesture regression suite (0/90/180/270 + scaled digitizers + live 180)"
else
    bad "C rotation & gesture regression suite"
fi

printf 'SUMMARY: %d passed, %d failed\n' "$PASS" "$FAIL"
[ "$FAIL" -eq 0 ]
