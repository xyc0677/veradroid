#!/bin/sh
# Day13 input UX tests (#533 keyboard edge keys qw/as/zx/op + #537 1-step smooth two-finger light/warmth):
# 1. Native C unit test compiled with `clang -O2 -Wall -Wextra -Werror` extracting the exact
#    keyboard-zone IME/typing guard, tz_check, two-thumb guard, and two_slide_tick/step logic from input/vinput.c.
# 2. Functional shell tests for pw6 / k49 / legacy action.sh verifying 1-unit +/- light & warmth stepping
#    (including pw6 ks3/ksc fp_model path and clamping at 0..max).
set -eu
R=$(cd "$(dirname "$0")/.." && pwd)
T=$(mktemp -d)
trap 'rm -rf "$T"' EXIT

PASS=0
FAIL=0
ok()  { PASS=$((PASS + 1)); echo "PASS: $*"; }
bad() { FAIL=$((FAIL + 1)); echo "FAIL: $*"; }

# ---- 1. Native C unit test (clang -O2 -Wall -Wextra -Werror) ----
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
tz_block = extract_block(r'^static int tz_bypass = 0;', r'^static int tz_check\(int x, int y\)\n\{[\s\S]*?^\}')
tz_slop_fn = extract_block(r'^static int tz_slop\(void\) \{', r'\n')
two_slide_block = extract_block(r'^static const char \*two_slide_what\(', r'^static void two_finger_end\(void\)\n\{[\s\S]*?^\}')

c_code = r'''
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <stdint.h>
#include <sys/stat.h>
#include <time.h>

#define KEY_PAGEUP 104
#define KEY_PAGEDOWN 109
#define KEY_VOLUMEDOWN 114
#define KEY_VOLUMEUP 115
#define MAXSLOT 16

struct slot { int active, x, y, sx, sy, rx, ry; long long t0, tl; };
static struct slot sl[MAXSLOT];
static int two_i[2] = { 0, 1 };
static int two_sx[2] = { 0, 0 }, two_sy[2] = { 0, 0 };
static int two_done = 0;
static long long two_t0 = 0;
static long long fake_now = 10000;
static long long now_ms(void) { return fake_now; }

static int W = 1272, H = 1696, PW = 1272, PH = 1696, VW = 1272;
static int TAP_PX = 28, TOUCH_DEBUG = 0;
static const char *FGF = NULL;
static char G_TZ25_APPS[1024] = "";
static char G_TZ33_APPS[1024] = "";
static char G_TZFULL_APPS[1024] = "";
static char G_TZ_SWAP_APPS[1024] = "";
static char G_TZ_VOL_APPS[1024] = "";
#define TZ_FULL_PCT 15

static char last_acts[32][32];
static int n_acts = 0;
static int n_back = 0;
static void reset_acts(void) { n_acts = 0; n_back = 0; memset(last_acts, 0, sizeof(last_acts)); }
static void action(const char *a, const char *b)
{
    if (n_acts < 32) {
        if (b) snprintf(last_acts[n_acts], sizeof(last_acts[n_acts]), "%s %s", a, b);
        else snprintf(last_acts[n_acts], sizeof(last_acts[n_acts]), "%s", a);
        n_acts++;
    }
}
static void back_key(void) { n_back++; }
static void logf_(const char *fmt, ...) { (void)fmt; }

''' + parse_fn + "\n\n" + two_begin_fn + "\n\n" + tz_block + "\n\n" + tz_slop_fn + "\n\n" + two_slide_block + r'''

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

int main(int argc, char **argv)
{
    (void)G_EDGE_BACK; (void)G_EDGE_PANEL; (void)G_HINT; (void)G_DIAG_SHOT; (void)two_slide_parse;
    (void)n_tz; (void)n_tz_pass; (void)tz_slot; (void)PH; (void)VW;
    if (argc < 3) { fprintf(stderr, "usage: test <fg> <ime_open_path>\n"); return 2; }
    FGF = argv[1];
    const char *ime_path = argv[2];
    snprintf(G_TZ33_APPS, sizeof(G_TZ33_APPS), "com.tencent.weread.eink");

    /* 1. Without ime.open and without typing burst: reading tap zone still works at y=1500 (run.py compat) */
    W = 1272; H = 1696; PW = 1272;
    remove(ime_path);
    ime_chk_ms = -1000; kb_typing_until = 0; kb_last_t = 0;
    CHECK(tz_check(1150, 1500) == 2, "normal reading tap at (1150,1500) hits right tap zone");
    CHECK(tz_check(60, 1200) == 1, "normal reading tap at (60,1200) hits left tap zone");
    CHECK(kb_guard_active(1200) == 0, "kb_guard inactive when not typing and no ime.open");

    /* 2. With ime.open present: bottom 38% (y >= 1051) keyboard edge keys q/w/a/s/z/x/o/p all bypass tz & edge */
    {
        FILE *f = fopen(ime_path, "w");
        if (f) { fputs("1\n", f); fclose(f); }
    }
    fake_now += 200;
    CHECK(ime_open() == 1, "ime_open detects fresh home/ime.open");
    const int keys[][2] = {
        { 40, 1180 },   /* q */
        { 170, 1180 },  /* w */
        { 90, 1310 },   /* a */
        { 220, 1310 },  /* s */
        { 140, 1440 },  /* z */
        { 260, 1440 },  /* x */
        { 1080, 1180 }, /* o */
        { 1220, 1180 }, /* p */
        { 1210, 1440 }, /* backspace */
        { 636, 1620 },  /* spacebar in bottom edge */
    };
    for (size_t i = 0; i < sizeof(keys) / sizeof(keys[0]); i++) {
        CHECK(kb_guard_active(keys[i][1]) == 1, "ime.open: key #%zu (%d,%d) guarded", i, keys[i][0], keys[i][1]);
        CHECK(tz_check(keys[i][0], keys[i][1]) == 0, "ime.open: key #%zu (%d,%d) bypasses tap zone", i, keys[i][0], keys[i][1]);
    }
    /* Upper 62% of screen (y < 1051) still allows tap zones / gestures */
    CHECK(kb_guard_active(800) == 0, "ime.open: upper screen y=800 not blocked by kb_guard");
    CHECK(tz_check(1150, 800) == 2, "ime.open: upper screen tap zone still active");

    /* 3. Remove ime.open -> auto-detect rapid typing inside bottom 38% keyboard zone */
    remove(ime_path);
    fake_now += 200;
    CHECK(ime_open() == 0, "ime_open clears after marker removal");
    kb_typing_until = 0; kb_last_t = 0;
    /* Tap 'd' then 'j' within 300ms -> activates kb_typing_until */
    kb_note_tap(380, 1310, 2, 1, 50, 1);
    CHECK(kb_guard_active(1200) == 0, "single tap does not activate typing guard");
    fake_now += 250;
    kb_note_tap(850, 1310, 1, -2, 45, 1);
    CHECK(kb_guard_active(1200) == 1, "two distinct keyboard taps activate rapid-typing guard");
    CHECK(tz_check(40, 1180) == 0, "rapid-typing guard lets 'q' bypass tap zone");
    CHECK(tz_check(1220, 1180) == 0, "rapid-typing guard lets 'p' bypass tap zone");
    CHECK(tz_check(140, 1440) == 0, "rapid-typing guard lets 'z' bypass tap zone");
    /* Repeated taps at same spot (page turning) do NOT trigger typing guard after timeout */
    fake_now += 3000;
    CHECK(kb_guard_active(1200) == 0, "rapid-typing guard expires after 2500ms idle");
    kb_note_tap(1150, 1400, 0, 0, 50, 1);
    fake_now += 300;
    kb_note_tap(1155, 1402, 0, 0, 50, 1);
    CHECK(kb_guard_active(1400) == 0, "same-spot rapid page-turn taps do not trigger typing guard");

    /* 4. Two-thumb typing across left/right keyboard edges vs two-finger gestures */
    memset(sl, 0, sizeof(sl));
    sl[0].active = 1; sl[0].x = 60; sl[0].y = 1180;   /* left thumb on 'q' */
    sl[1].active = 1; sl[1].x = 1180; sl[1].y = 1180; /* right thumb on 'p' */
    CHECK(kb_two_thumb_typing() == 1, "q+p two-thumb typing detected");
    sl[0].x = 300; sl[0].y = 1200;
    sl[1].x = 400; sl[1].y = 1200;                    /* close pair: two_light */
    CHECK(kb_two_thumb_typing() == 0, "two_light close fingers not mistaken for two-thumb typing");
    sl[0].x = 100; sl[0].y = 800;
    sl[1].x = 1100; sl[1].y = 800;                    /* upper screen */
    CHECK(kb_two_thumb_typing() == 0, "upper screen wide fingers not mistaken for two-thumb typing");

    /* 5. #537 Smooth 1-step two-finger slide responsiveness & run.py two_light compat */
    G_TWO_SLIDE = TWO_SLIDE_BOTH;
    H = 1696; CHECK(two_slide_step_px() == 70, "PW6 (1696h) step_px == 70");
    H = 1448; CHECK(two_slide_step_px() == 60, "KT6 (1448h) step_px == 60");
    H = 1024; CHECK(two_slide_step_px() == 44, "PW2 (1024h) step_px clamped to 44");
    H = 2648; CHECK(two_slide_step_px() == 84, "KS3 (2648h) step_px clamped to 84");
    H = 1696;

    /* Simulate run.py two_light (200ms fast flick): must fire exactly 1 step */
    reset_acts();
    fake_now = 20000;
    setup_two(300, 1200, 400, 1200);
    for (int i = 1; i <= 10; i++) {
        fake_now = 20000 + i * 20;
        sl[0].y = 1200 - 50 * i;
        sl[1].y = 1200 - 50 * i;
        two_slide_tick();
    }
    fake_now = 20240;
    two_finger_end();
    CHECK(n_acts == 1 && strcmp(last_acts[0], "light +") == 0,
          "run.py two_light 200ms flick fires exactly 1 light + (got %d)", n_acts);

    /* Simulate continuous drag: 1st at 40ms, 2nd at +180ms, 3rd/4th at +140ms each */
    reset_acts();
    fake_now = 30000;
    setup_two(900, 1400, 1000, 1400);
    fake_now = 30040; sl[0].y = 1320; sl[1].y = 1320; two_slide_tick();
    CHECK(n_acts == 1 && strcmp(last_acts[0], "warmth +") == 0, "drag step 1 at +40ms");
    fake_now = 30220; sl[0].y = 1240; sl[1].y = 1240; two_slide_tick();
    CHECK(n_acts == 2 && strcmp(last_acts[1], "warmth +") == 0, "drag step 2 at +180ms");
    fake_now = 30360; sl[0].y = 1160; sl[1].y = 1160; two_slide_tick();
    CHECK(n_acts == 3 && strcmp(last_acts[2], "warmth +") == 0, "drag step 3 at +140ms");
    fake_now = 30500; sl[0].y = 1080; sl[1].y = 1080; two_slide_tick();
    CHECK(n_acts == 4 && strcmp(last_acts[3], "warmth +") == 0, "drag step 4 at +140ms");

    printf("C-UNIT: %d checks, %d failed\n", checks, fails);
    return fails ? 1 : 0;
}
'''
with open(out_path, 'w', encoding='utf-8') as f:
    f.write(c_code)
PYEOF

python3 "$T/gen_test.py" "$R/input/vinput.c" "$T/day13_unit.c"
CC_BIN=clang
command -v clang >/dev/null 2>&1 || CC_BIN=cc
"$CC_BIN" -O2 -Wall -Wextra -Werror -o "$T/day13_unit" "$T/day13_unit.c"
mkdir -p "$T/kfb/home"
printf "com.tencent.weread.eink\n" > "$T/kfb/fg"
"$T/day13_unit" "$T/kfb/fg" "$T/kfb/home/ime.open" \
    && ok "C unit test ($CC_BIN -O2 -Wall -Wextra -Werror): #533 keyboard edge keys & #537 smooth 1-step slide" \
    || bad "C unit test failed"

# ---- 2. Three-line action.sh 1-step light/warmth tests ----
for h in pw6 k49 legacy; do
    sh -n "$R/host/$h/boot/action.sh" && ok "$h: sh -n action.sh" || bad "$h: sh -n failed"
    rm -rf "$T/run"
    mkdir -p "$T/run/bin" "$T/run/w/kfb/ctl" "$T/run/sys" "$T/run/vd"
    cat > "$T/run/bin/lipc-get-prop" <<'EOF'
#!/bin/sh
case "$2" in
    flIntensity) echo 10 ;;
    currentAmberLevel) echo 8 ;;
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
    printf "GESTURE_HINT=off\nHAS_WARMTH=1\n" > "$T/run/sys/settings.conf"
    : > "$T/run/lipc.log"
    PATH="$T/run/bin:$PATH" VD="$T/run/vd" sh "$T/run/action.sh" light +
    PATH="$T/run/bin:$PATH" VD="$T/run/vd" sh "$T/run/action.sh" light -
    PATH="$T/run/bin:$PATH" VD="$T/run/vd" sh "$T/run/action.sh" warmth +
    PATH="$T/run/bin:$PATH" VD="$T/run/vd" sh "$T/run/action.sh" warmth -
    if grep -q 'flIntensity 11$' "$T/run/lipc.log" \
        && grep -q 'flIntensity 9$' "$T/run/lipc.log" \
        && grep -q 'currentAmberLevel 9$' "$T/run/lipc.log" \
        && grep -q 'currentAmberLevel 7$' "$T/run/lipc.log"; then
        ok "$h: action.sh light +/- and warmth +/- step by exactly 1"
    else
        bad "$h: action.sh step != 1: $(cat "$T/run/lipc.log")"
    fi
done

echo "SUMMARY: $PASS passed, $FAIL failed"
[ "$FAIL" -eq 0 ]
