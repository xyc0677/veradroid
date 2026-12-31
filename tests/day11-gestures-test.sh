#!/bin/sh
# Day11 gesture tests (#503 / KOReader ergonomics):
# 1. Native C unit test compiled with `clang -Wall -Wextra -Werror` (or cc) extracting the exact
#    two-finger slide, pinch-guard, corner long-press, and 0/90/180/270 rotation logic from input/vinput.c.
# 2. Functional shell tests for pw6 / k49 / legacy action.sh and settings.sh (two-finger light/warmth modes,
#    live progress badge n/max, single-light fallback, corner long-press sleep/lock).
# 3. UI & i18n checks for HomeActivity.java, BlocksSettings.java, en.txt, ja.txt.
set -eu
R=$(cd "$(dirname "$0")/.." && pwd)
T=$(mktemp -d)
trap 'rm -rf "$T"' EXIT

PASS=0
FAIL=0
ok()  { PASS=$((PASS + 1)); echo "PASS: $*"; }
bad() { FAIL=$((FAIL + 1)); echo "FAIL: $*"; }

# ---- 1. Native C unit test (clang -Wall -Wextra -Werror) ----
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

parse_fn = extract_block(r'^enum \{ TWO_SLIDE_OFF = 0,', r'^static int two_slide_parse\([^\)]*\)\n\{[\s\S]*?^\}')
two_begin_fn = extract_block(r'^static int two_slide_active = 0,', r'^static void two_begin\(void\)\n\{[\s\S]*?^\}')
in_corner_fn = extract_block(r'^static int in_corner\(', r'^\}')
two_slide_block = extract_block(r'^static const char \*two_slide_what\(', r'^static void two_finger_end\(void\)\n\{[\s\S]*?^\}')
rot_block = extract_block(r'^static int sx_min = 0,', r'^static void rot_frame\([^\)]*\)\n\{[\s\S]*?^\}')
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

#define MAXSLOT 16
struct slot { int active, x, y, sx, sy, rx, ry; long long t0, tl; };
static struct slot sl[MAXSLOT];
static int two_i[2] = { 0, 1 };
static int two_sx[2] = { 0, 0 }, two_sy[2] = { 0, 0 };
static int two_done = 0;
static long long two_t0 = 0;
static long long fake_now = 1000;
static long long now_ms(void) { return fake_now; }

static int W = 1272, H = 1696, PW = 1272, PH = 1696, VW = 1272;
static int ROT = 0, ROT_ON = 0;
static int CORNER = 160;
static char G_CORNERS[24] = "all";

static char last_acts[16][32];
static int n_acts = 0;
static int n_back = 0;
static void reset_acts(void) { n_acts = 0; n_back = 0; memset(last_acts, 0, sizeof(last_acts)); }
static void action(const char *a, const char *b)
{
    if (n_acts < 16) {
        if (b) snprintf(last_acts[n_acts], sizeof(last_acts[n_acts]), "%s %s", a, b);
        else snprintf(last_acts[n_acts], sizeof(last_acts[n_acts]), "%s", a);
        n_acts++;
    }
}
static void back_key(void) { n_back++; }
static void logf_(const char *fmt, ...) { (void)fmt; }

''' + parse_fn + "\n\n" + two_begin_fn + "\n\n" + in_corner_fn + "\n\n" + two_slide_block + "\n\n" + rot_block + r'''

static int fails = 0, checks = 0;
#define CHECK(cond, msg, ...) do { \
    checks++; \
    if (!(cond)) { fails++; fprintf(stderr, "FAIL: " msg "\n", ##__VA_ARGS__); } \
} while (0)

static void setup_two(int x0, int y0, int x1, int y1)
{
    memset(sl, 0, sizeof(sl));
    sl[0].active = 1; sl[0].sx = sl[0].x = x0; sl[0].sy = sl[0].y = y0;
    sl[1].active = 1; sl[1].sx = sl[1].x = x1; sl[1].sy = sl[1].y = y1;
    two_done = 0;
    two_t0 = fake_now;
    two_begin();
}

static void map_hw(int px, int py, int *lx, int *ly)
{
    struct input_event fr[2];
    memset(fr, 0, sizeof(fr));
    fr[0].type = EV_ABS; fr[0].code = ABS_MT_POSITION_X; fr[0].value = px;
    fr[1].type = EV_ABS; fr[1].code = ABS_MT_POSITION_Y; fr[1].value = py;
    rot_frame(fr, 2, 1);
    *lx = -1; *ly = -1;
    for (int i = 0; i < 2; i++) {
        if (fr[i].code == ABS_MT_POSITION_X) *lx = fr[i].value;
        else if (fr[i].code == ABS_MT_POSITION_Y) *ly = fr[i].value;
    }
}

int main(void)
{
    (void)G_EDGE_BACK; (void)G_EDGE_PANEL; (void)G_HINT; (void)G_DIAG_SHOT;
    (void)raw_to_log_x; (void)raw_to_log_y;
    /* 1. two_slide_parse & two_slide_what */
    CHECK(two_slide_parse("0") == TWO_SLIDE_OFF, "parse 0");
    CHECK(two_slide_parse("off") == TWO_SLIDE_OFF, "parse off");
    CHECK(two_slide_parse("none") == TWO_SLIDE_OFF, "parse none");
    CHECK(two_slide_parse("1") == TWO_SLIDE_BOTH, "parse 1");
    CHECK(two_slide_parse("both") == TWO_SLIDE_BOTH, "parse both");
    CHECK(two_slide_parse("light") == TWO_SLIDE_LIGHT, "parse light");
    CHECK(two_slide_parse("warmth") == TWO_SLIDE_WARMTH, "parse warmth");

    W = 1272; H = 1696;
    G_TWO_SLIDE = TWO_SLIDE_BOTH;
    CHECK(strcmp(two_slide_what(300), "light") == 0, "both left -> light");
    CHECK(strcmp(two_slide_what(900), "warmth") == 0, "both right -> warmth");
    G_TWO_SLIDE = TWO_SLIDE_LIGHT;
    CHECK(strcmp(two_slide_what(300), "light") == 0, "light left -> light");
    CHECK(strcmp(two_slide_what(900), "light") == 0, "light right -> light");
    G_TWO_SLIDE = TWO_SLIDE_WARMTH;
    CHECK(strcmp(two_slide_what(300), "warmth") == 0, "warmth left -> warmth");
    CHECK(strcmp(two_slide_what(900), "warmth") == 0, "warmth right -> warmth");
    G_TWO_SLIDE = TWO_SLIDE_OFF;
    CHECK(two_slide_what(300) == NULL, "off -> NULL");

    /* 2. Pinch-to-zoom rejection */
    CHECK(two_is_vertical_slide(300, 800, 300, 600, 400, 800, 400, 1000, 100) == 0, "opposite vertical pinch rejected");
    CHECK(two_is_vertical_slide(300, 800, 300, 805, 400, 800, 400, 500, 100) == 0, "one-finger anchor vertical zoom rejected");
    CHECK(two_is_vertical_slide(300, 800, 100, 650, 400, 800, 650, 650, 100) == 0, "wide diagonal spread rejected");
    CHECK(two_is_vertical_slide(300, 800, 500, 650, 400, 800, 600, 650, 100) == 0, "horizontal-dominant diagonal rejected");
    CHECK(two_is_vertical_slide(300, 800, 305, 650, 400, 800, 405, 650, 100) == 1, "parallel slide up accepted (+1)");
    CHECK(two_is_vertical_slide(300, 800, 295, 950, 400, 800, 395, 950, 100) == -1, "parallel slide down accepted (-1)");

    /* Horizontal pinch rejected by two_finger_end (no false back_key) */
    G_TWO_SLIDE = TWO_SLIDE_BOTH;
    G_TWO_BACK = 1;
    reset_acts();
    fake_now = 2000;
    setup_two(500, 800, 700, 800);
    sl[0].x = 200; sl[1].x = 1000;
    fake_now = 2200;
    two_finger_end();
    CHECK(n_back == 0 && n_acts == 0, "horizontal pinch does not trigger back or slide");

    /* 3. Continuous smooth stepping & rate limit */
    G_TWO_SLIDE = TWO_SLIDE_BOTH;
    reset_acts();
    fake_now = 3000;
    setup_two(300, 1200, 400, 1200);
    int step = two_slide_step_px();
    CHECK(step == 70, "step_px on 1696h is 70 (got %d)", step);
    /* Move up 1 step at t+60ms -> fires 1st light + immediately */
    fake_now = 3060;
    sl[0].y = 1200 - step - 4; sl[1].y = 1200 - step - 4;
    two_slide_tick();
    CHECK(n_acts == 1 && strcmp(last_acts[0], "light +") == 0, "first live step fires light +");
    /* Move another step too fast (t+120ms, delta_t=60ms < 180ms initial debounce) -> rate-limited */
    fake_now = 3120;
    sl[0].y -= step + 4; sl[1].y -= step + 4;
    two_slide_tick();
    CHECK(n_acts == 1, "fast flick within initial debounce stays single step");
    /* Hold & keep sliding past 180ms -> fires 2nd light + */
    fake_now = 3260;
    sl[0].y -= 10; sl[1].y -= 10;
    two_slide_tick();
    CHECK(n_acts == 2 && strcmp(last_acts[1], "light +") == 0, "continuous drag fires 2nd step");
    /* Continuous 3rd step after 140ms -> fires light + */
    fake_now = 3410;
    sl[0].y -= step + 4; sl[1].y -= step + 4;
    two_slide_tick();
    CHECK(n_acts == 3 && strcmp(last_acts[2], "light +") == 0, "continuous drag fires 3rd step at 140ms throttle");
    /* Reverse direction smoothly after 140ms -> fires light - */
    fake_now = 3560;
    sl[0].y += step + 10; sl[1].y += step + 10;
    two_slide_tick();
    CHECK(n_acts == 4 && strcmp(last_acts[3], "light -") == 0, "reverse drag fires light -");
    /* Lift -> no duplicate action */
    fake_now = 3600;
    two_finger_end();
    CHECK(n_acts == 4, "lift after live slide does not duplicate");

    /* Right half in LIGHT-only mode still adjusts light */
    G_TWO_SLIDE = TWO_SLIDE_LIGHT;
    reset_acts();
    fake_now = 5000;
    setup_two(900, 1200, 1000, 1200);
    fake_now = 5100;
    sl[0].y = 1000; sl[1].y = 1000;
    two_slide_tick();
    CHECK(n_acts == 1 && strcmp(last_acts[0], "light +") == 0, "LIGHT-only mode on right half adjusts light");

    /* 4. Corner long-press across 0 / 90 / 180 / 270 rotations */
    PW = 1272; PH = 1696; VW = 1272;
    sx_min = 0; sx_max = 1272; sy_min = 0; sy_max = 1696;
    CORNER = 160;
    ROT_ON = 1;
    snprintf(G_CORNERS, sizeof(G_CORNERS), "tr,bl");

    /* Expected logical corners for physical (TL, TR, BL, BR) under each rotation:
       ROT=0:   phys TL->tl, TR->tr, BL->bl, BR->br
       ROT=90:  phys TR->tl, BR->tr, TL->bl, BL->br
       ROT=180: phys BR->tl, BL->tr, TR->bl, TL->br
       ROT=270: phys BL->tl, TL->tr, BR->bl, TR->br */
    const int rots[4] = { 0, 90, 180, 270 };
    const int phys_pts[4][2] = { { 40, 40 }, { 1232, 40 }, { 40, 1656 }, { 1232, 1656 } }; /* TL, TR, BL, BR */
    const char *exp_cn[4][4] = {
        { "tl", "tr", "bl", "br" },
        { "bl", "tl", "br", "tr" },
        { "br", "bl", "tr", "tl" },
        { "tr", "br", "tl", "bl" },
    };
    for (int ri = 0; ri < 4; ri++) {
        ROT = rots[ri];
        if (ROT == 90 || ROT == 270) { W = PH; H = VW; } else { W = VW; H = PH; }
        for (int pi = 0; pi < 4; pi++) {
            int lx = -1, ly = -1;
            map_hw(phys_pts[pi][0], phys_pts[pi][1], &lx, &ly);
            const char *cn = "none";
            int hit = in_corner(lx, ly, &cn);
            int want_hit = (!strcmp(exp_cn[ri][pi], "tr") || !strcmp(exp_cn[ri][pi], "bl")) ? 1 : 0;
            CHECK(strcmp(cn, exp_cn[ri][pi]) == 0, "rot=%d phys#%d -> got %s want %s (lx=%d ly=%d)", ROT, pi, cn, exp_cn[ri][pi], lx, ly);
            CHECK(hit == want_hit, "rot=%d corner %s G_CORNERS=tr,bl hit=%d want=%d", ROT, cn, hit, want_hit);
        }
        /* Two-finger slide on logical left/right half still works in landscape 90/270 */
        G_TWO_SLIDE = TWO_SLIDE_BOTH;
        CHECK(strcmp(two_slide_what(W / 4), "light") == 0, "rot=%d left half -> light", ROT);
        CHECK(strcmp(two_slide_what(W * 3 / 4), "warmth") == 0, "rot=%d right half -> warmth", ROT);
    }

    printf("C-UNIT: %d checks, %d failed\n", checks, fails);
    return fails ? 1 : 0;
}
'''
with open(out_path, 'w', encoding='utf-8') as f:
    f.write(c_code)
PYEOF

python3 "$T/gen_test.py" "$R/input/vinput.c" "$T/gesture_unit.c"
CC_BIN=clang
command -v clang >/dev/null 2>&1 || CC_BIN=cc
"$CC_BIN" -O2 -Wall -Wextra -Werror -o "$T/gesture_unit" "$T/gesture_unit.c"
"$T/gesture_unit" && ok "C unit test ($CC_BIN -Wall -Wextra -Werror): two-finger slide, pinch-guard, corner lock & 0/90/180/270 rotations" \
                  || bad "C unit test failed"

# ---- 2. Host action.sh & settings.sh functional checks across pw6 / k49 / legacy ----
for h in pw6 k49 legacy; do
    sh -n "$R/host/$h/boot/action.sh" && sh -n "$R/host/$h/boot/lib/settings.sh" \
        && ok "$h: sh -n action.sh + settings.sh" || bad "$h: sh -n failed"

    # Build stub PATH for lipc-get-prop / lipc-set-prop
    rm -rf "$T/run"
    mkdir -p "$T/run/bin" "$T/run/w/kfb/ctl" "$T/run/sys" "$T/run/vd"
    cat > "$T/run/bin/lipc-get-prop" <<'EOF'
#!/bin/sh
case "$2" in
    flIntensity) echo 12 ;;
    currentAmberLevel) echo 10 ;;
    flMaxIntensity) echo 24 ;;
    flAuto) echo 0 ;;
esac
EOF
    cat > "$T/run/bin/lipc-set-prop" <<EOF
#!/bin/sh
echo "\$*" >> "$T/run/lipc.log"
EOF
    chmod +x "$T/run/bin/lipc-get-prop" "$T/run/bin/lipc-set-prop"
    sed -e "s#^W=/dev/shm/veradroid\$#W=$T/run/w#" \
        -e "s#^SYS=.*#SYS=$T/run/sys#" \
        -e "s#^AL=.*#AL=$T/run/w/actions.log#" \
        "$R/host/$h/boot/action.sh" > "$T/run/action.sh"

    # 2a. Corner long-press -> sleep & lock
    printf "GESTURE_HINT=off\nG_TR=sleep\nG_TL=lock\n" > "$T/run/sys/settings.conf"
    : > "$T/run/lipc.log"
    PATH="$T/run/bin:$PATH" VD="$T/run/vd" sh "$T/run/action.sh" tr
    PATH="$T/run/bin:$PATH" VD="$T/run/vd" sh "$T/run/action.sh" tl
    cnt=$(grep -c 'powerButton 1' "$T/run/lipc.log" || true)
    [ "$cnt" = 2 ] && ok "$h: action.sh corner sleep/lock triggers powerButton 1" \
                   || bad "$h: action.sh corner sleep/lock count=$cnt (want 2)"

    # 2b. Two-finger light/warmth + live progress badge format + HAS_WARMTH=0 fallback
    printf "GESTURE_HINT=all\nG_TWO_SLIDE=1\nHAS_WARMTH=0\n" > "$T/run/sys/settings.conf"
    : > "$T/run/lipc.log"
    PATH="$T/run/bin:$PATH" VD="$T/run/vd" sh "$T/run/action.sh" warmth +
    grep -q 'flIntensity 13' "$T/run/lipc.log" \
        && ok "$h: action.sh single-light fallback adjusts flIntensity by 1 on right-half slide" \
        || bad "$h: action.sh single-light fallback failed"

    grep -q 'LIGHT|亮度 \$n/\$max' "$R/host/$h/boot/action.sh" \
        && grep -q 'WARMTH|暖光 \$n/\$max' "$R/host/$h/boot/action.sh" \
        && ok "$h: action.sh progress badge shows n/max" \
        || bad "$h: action.sh missing n/max progress badge"

    # 2c. settings.sh settings_apply + gestures_write
    (
        set +u
        W="$T/run/w"; X="$W/kfb"; SYS="$T/run/sys"; VD="$T/run/vd"
        mkdir -p "$X/home" "$X/ctl" "$SYS"
        t() { :; }
        rot_deg() { echo 0; }
        epd_send() { :; }
        rotate_apply() { :; }
        . "$R/host/$h/boot/lib/settings.sh"
        settings_defaults 2>/dev/null
        printf "G_TWO_SLIDE=light\nG_TR=sleep\n" > "$X/home/settings.new"
        settings_apply 2>/dev/null
        grep -q '^G_TWO_SLIDE=light$' "$SYS/settings.conf" || exit 1
        grep -q '^G_TR=sleep$' "$SYS/settings.conf" || exit 2
        # Invalid G_TWO_SLIDE must be rejected
        printf "G_TWO_SLIDE=bogus\n" > "$X/home/settings.new"
        settings_apply 2>/dev/null
        grep -q '^G_TWO_SLIDE=light$' "$SYS/settings.conf" || exit 3
        # gestures_write emits G_TWO_SLIDE and G_CORNERS including tr and bl
        . "$SYS/settings.conf"
        gestures_write
        grep -q '^G_TWO_SLIDE=light$' "$W/gestures" || exit 4
        grep -q '^G_CORNERS=tr,bl$' "$W/gestures" || exit 5
    ) && ok "$h: settings.sh validates G_TWO_SLIDE + writes G_CORNERS=tr,bl" \
      || bad "$h: settings.sh functional test failed"
done

# ---- 3. UI & i18n checks ----
grep -q '"锁屏休眠"' "$R/android/packages/VeraHome/src/com/veradroid/home/HomeActivity.java" \
    && grep -q '"sleep"' "$R/android/packages/VeraHome/src/com/veradroid/home/HomeActivity.java" \
    && grep -q '"左亮右暖", "仅调亮度", "仅调暖光", "关"' "$R/android/packages/VeraHome/src/com/veradroid/home/HomeActivity.java" \
    && ok "HomeActivity.java exposes corner sleep action and 4-mode G_TWO_SLIDE" \
    || bad "HomeActivity.java missing sleep action or 4-mode G_TWO_SLIDE"

grep -q 'G_TWO_SLIDE=' "$R/android/packages/VeraHome/src/com/veradroid/home/BlocksSettings.java" \
    && grep -q '双指上下滑调光' "$R/android/packages/VeraHome/src/com/veradroid/home/BlocksSettings.java" \
    && ok "BlocksSettings.java exposes G_TWO_SLIDE quick setting" \
    || bad "BlocksSettings.java missing G_TWO_SLIDE quick setting"

for lang in en ja; do
    f="$R/android/packages/VeraHome/assets/i18n/$lang.txt"
    for k in "锁屏休眠" "左亮右暖" "仅调亮度" "仅调暖光" "双指上下滑调光"; do
        grep -q "^${k}	" "$f" || bad "i18n/$lang.txt missing: $k"
    done
done
ok "i18n en.txt and ja.txt contain all new gesture strings"

echo "SUMMARY: $PASS passed, $FAIL failed"
[ "$FAIL" -eq 0 ]
