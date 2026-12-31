#!/bin/sh
# S25（#473 / #451）：i.MX 非彩屏关窗回到前几屏（closefix）改用 GC16 FULL 闪刷并记 closefix_gc16；
# 碰撞补发（collfix）若被盖住的是 1-bit（WFM_DU / WFM_A2）刷新也改用 GC16 FULL 闪刷（否则保持 REAGL），并记 gc16=。
# 本测试不依赖 FBInk / Linux：直接摘出 display/epd.c 的真实 busy_overlap_box 用本机 cc -Wall -Wextra -Werror 编译实跑，
# 同时静态核对 display/epd.c 与 tests/epd/run.py。
# 用法：sh tests/s25-closeflash-test.sh   全过返回 0
set -eu
R=$(cd "$(dirname "$0")/.." && pwd)
E=$R/display/epd.c
P=$R/tests/epd/run.py
PASS=0; FAIL=0
ok()  { PASS=$((PASS + 1)); echo "  [PASS] $1"; }
bad() { FAIL=$((FAIL + 1)); echo "  [FAIL] $1" >&2; }

# 1. 静态核对 display/epd.c
grep -q '#define CZ_GAP_MS 3500' "$E" \
    && grep -q 'M_REAGL_PART' "$E" \
    && grep -q 'if (c->wfm_mode == WFM_REAGL && mode != M_REAGL_PART) c->is_flashing = true;' "$E" \
    && grep -q 'push_region_src(prev_y8, 0, 0, W, H, M_REAGL_PART);' "$E" \
    && grep -q 'panel matched: partial REAGL once' "$E" \
    && grep -q 'if (n_sent != s0) n_cz++;' "$E" \
    && ok "closefix uses partial non-flashing M_REAGL_PART (full=0, flash=0, WFM_REAGL, CZ_GAP_MS=3500) and counts n_cz" \
    || bad "closefix M_REAGL_PART / CZ_GAP_MS / n_cz missing"

grep -q 'cz_big_turn = cz_is_turn;' "$E" \
    && grep -q 'cz_big_turn ? "normal page turn"' "$E" \
    && grep -q 'cz_turn_t = turn_t;' "$E" \
    && ok "#519/#522 closefix distinguishes normal backward page turns (DIR 2/3/12/13 + frame_big) from popup close" \
    || bad "#519/#522 closefix backward page turn guard missing"

# S23d（#589）：开着翻页动画时，整页变化走“交给滑动动画”的分支提前返回，那时 frame_big 还没算；带动画的翻页也要算正常翻页
grep -q 'int cz_is_turn = !rc_in && !g_cleaning && (frame_big || cz_page_push) && cz_turn_t &&' "$E" \
    && grep -q 'cz_page_push = 1;' "$E" && grep -q 'cz_page_push = 0;' "$E" \
    && grep -q "S23d close fix: backward page turns with the page-turn animation on" "$P" \
    && [ "$(grep -c 'cz_page_push = 1;' "$E")" -ge 2 ] && grep -q "S23e close fix: a backward page turn that gets the page-count flash" "$P" \
    && ok "S23d: animated page turns count as normal page turns for closefix (cz_page_push), covered in tests/epd/run.py" \
    || bad "S23d: animated page turns are not exempt from closefix"

grep -q 'closefix %s fixes=%lu back-to-earlier-screen=%lu' "$E" \
    && grep -q 'collfix %s fixes=%lu gc16=%lu px=%lu' "$E" \
    && ok "STATS prints closefix fixes= and collfix gc16=" \
    || bad "STATS missing closefix fixes= or collfix gc16="

grep -q 'int fm = use_gc16 ? M_FULL : M_REAGL;' "$E" \
    && grep -q 'push_region_src(prev_y8, x0, y0, x1, y1, fm);' "$E" \
    && grep -q 'if (n_sent != s0) { n_cf++; n_cf_px += (unsigned long)area; if (use_gc16) n_cf_gc16++; }' "$E" \
    && ok "collfix selects M_FULL when hit_1bit else M_REAGL and counts n_cf_gc16" \
    || bad "collfix M_FULL/M_REAGL logic missing"

grep -q '(!cf_gc16 || fl)' "$E" \
    && ok "1-bit collfix is only superseded by a real flashing refresh (fl)" \
    || bad "1-bit collfix supersede guard missing"

grep -q 'int use_cf_gc16 = hit_1bit && !(frame_big && turn_recent());' "$E" \
    && ok "#509 page-turn (frame_big && turn_recent) downgrades 1-bit collfix from GC16 flash to REAGL" \
    || bad "#509 page-turn collfix guard missing"

grep -q 'strncmp(line, "CLOSEFIX", 8)' "$E" && grep -q 'strncmp(line, "COLLFIX", 7)' "$E" \
    && ok "CLOSEFIX / COLLFIX FIFO commands preserved" \
    || bad "CLOSEFIX / COLLFIX commands missing"

# #482（KO3 Zelda）& #486（KT5 soft-swipe）静态核对
grep -q 'if (!g_no_hwdither && !new_fast && b->wfm_cls >= 2 &&' "$E" \
    && ok "#482 Zelda (g_no_hwdither) disables S23c covered exemption in busy_overlap_box" \
    || bad "#482 Zelda guard missing in busy_overlap_box"

grep -q 'static int use_soft_swipe(void) { return !g_is_mtk || g_soft_swipe || mtk_night_soft(); }' "$E" \
    && grep -q '!strcmp(sv, "soft")' "$E" \
    && grep -q 'KFB_SWIPE=soft' "$R/host/k49/boot/lib/settings.sh" \
    && grep -q '^KFB_SWIPE=soft$' "$R/host/k49/models/kt5.conf" \
    && sh -n "$R/host/k49/boot/lib/settings.sh" \
    && ok "#486 MTK soft-swipe (--swipe soft / SWIPEOK soft) + k49 kt5 wiring intact" \
    || bad "#486 MTK soft-swipe wiring incomplete"

python3 -m py_compile "$P" && ok "tests/epd/run.py compiles cleanly" || bad "tests/epd/run.py syntax error"
grep -q "partial REAGL once" "$P" \
    && grep -q "not fixr\[0\]\['full'\] and not fixr\[0\]\['flash'\]" "$P" \
    && grep -q "normal page turn: not needed" "$P" \
    && grep -q "fixes=1 " "$P" && grep -q 'fixes=1 gc16=1 ' "$P" && grep -q 'fixes=1 gc16=0 ' "$P" \
    && ok "tests/epd/run.py covers closefix partial REAGL (full=0), backward page-turn skip, and collfix" \
    || bad "tests/epd/run.py missing S23/S25/#519/#522 assertions"

# 2. 摘出真实的 busy_overlap_box 与 set_wfm 逻辑用本机 C 编译器严格编译实跑
T=$(mktemp -d)
trap 'rm -rf "$T"' EXIT

awk '/^#define CF_COVER_SLACK /{p=1} p{print} p && /^}$/{exit}' "$E" > "$T/bob.inc"
[ -s "$T/bob.inc" ] && ok "extracted real busy_overlap_box from display/epd.c" || bad "failed to extract busy_overlap_box"

awk '/^enum \{ M_AUTO,/{p=1} p{print} p && /^static void set_wfm/{s=1} s && /^}$/{exit}' "$E" > "$T/wfm.inc"
[ -s "$T/wfm.inc" ] && ok "extracted real set_wfm from display/epd.c" || bad "failed to extract set_wfm"

cat > "$T/test_s25.c" <<'EOF'
#include <stdio.h>
#include <stdint.h>
#include <stdbool.h>
#include <pthread.h>
#include <assert.h>

typedef enum { WFM_AUTO = 0, WFM_DU = 1, WFM_GC16 = 2, WFM_A2 = 4, WFM_GL16 = 5, WFM_REAGL = 6, WFM_GCC16 = 7, WFM_GLRC16 = 8 } WFM_MODE_INDEX_T;
enum { HWD_PASSTHROUGH = 0, HWD_ORDERED = 1 };
typedef struct { bool is_flashing; WFM_MODE_INDEX_T wfm_mode; int dithering_mode; } FBInkConfig;
static int g_color = 0, g_cfa = 0, no_reagl = 0, g_invert = 0, g_dark_frame = 0;

#include "wfm.inc"

#define MAXBUSY 32
struct busy { uint32_t marker; int x0, y0, x1, y1; long long t0; int done, anim, wfm_cls; };
static struct busy busyq[MAXBUSY];
static int nbusy = 0;
static pthread_mutex_t busy_mu = PTHREAD_MUTEX_INITIALIZER;
static int W = 1072, H = 1448, reagl_min = 25, g_no_hwdither = 0;

#include "bob.inc"

static void reset_busy(void) { nbusy = 0; }
static void add_busy(int x0, int y0, int x1, int y1, long long t0, int wfm_cls) {
    struct busy *b = &busyq[nbusy++];
    b->marker = (uint32_t)nbusy;
    b->x0 = x0; b->y0 = y0; b->x1 = x1; b->y1 = y1;
    b->t0 = t0; b->done = 0; b->anim = 0; b->wfm_cls = wfm_cls;
}

int main(void) {
    int ox0 = 0, oy0 = 0, ox1 = 0, oy1 = 0, hit1 = -1;

    /* 1. 小块 1-bit DU (wfm_cls=0) 被大块 REAGL 盖住 93% (#446/#473 实录) -> 补重叠块且 hit_1bit=1 */
    reset_busy();
    add_busy(480, 258, 1064, 399, 1000, 0);
    assert(busy_overlap_box(48, 51, 1024, 1396, 1177, 0, &ox0, &oy0, &ox1, &oy1, &hit1) == 1);
    assert(ox0 == 480 && oy0 == 258 && ox1 == 1024 && oy1 == 399);
    assert(hit1 == 1);

    /* 2. 小块非 1-bit GL16 (wfm_cls=2) 被大块 REAGL 部分盖住 -> 补重叠块但 hit_1bit=0 (保留 REAGL) */
    reset_busy();
    add_busy(100, 1300, 700, 1400, 1000, 2);
    assert(busy_overlap_box(60, 60, 1000, 1350, 1050, 0, &ox0, &oy0, &ox1, &oy1, &hit1) == 1);
    assert(ox0 == 100 && oy0 == 1300 && ox1 == 700 && oy1 == 1350);
    assert(hit1 == 0);

    /* 3. 大块质量波形 (wfm_cls=2) 被 16 灰阶大块整个盖住 (两帧翻页)：非 Zelda 不补 (返回 0) */
    g_no_hwdither = 0;
    reset_busy();
    add_busy(60, 60, 1012, 1388, 1000, 2);
    assert(busy_overlap_box(60, 60, 1012, 1388, 1100, 0, &ox0, &oy0, &ox1, &oy1, &hit1) == 0);
    assert(hit1 == 0);

    /* 3b. #482 Zelda (g_no_hwdither=1)：两帧大块 REAGL 碰撞不再豁免，返回 1 让 collfix 补刷 (hit_1bit=0 走 REAGL) */
    g_no_hwdither = 1;
    reset_busy();
    add_busy(60, 60, 1012, 1388, 1000, 2);
    assert(busy_overlap_box(60, 60, 1012, 1388, 1185, 0, &ox0, &oy0, &ox1, &oy1, &hit1) == 1);
    assert(ox0 == 60 && oy0 == 60 && ox1 == 1012 && oy1 == 1388);
    assert(hit1 == 0);
    g_no_hwdither = 0;

    /* 4. 混合碰撞：一个小块 GL16 + 一个小块 1-bit A2 (wfm_cls=0) -> 合并外框且 hit_1bit=1 */
    reset_busy();
    add_busy(100, 200, 300, 300, 1000, 2);
    add_busy(400, 500, 600, 600, 1010, 0);
    assert(busy_overlap_box(50, 50, 1000, 1300, 1050, 0, &ox0, &oy0, &ox1, &oy1, &hit1) == 1);
    assert(ox0 == 100 && oy0 == 200 && ox1 == 600 && oy1 == 600);
    assert(hit1 == 1);

    /* 5. 超时 (>=3000ms) 或 done=1 的 1-bit 不再计入 */
    reset_busy();
    add_busy(100, 200, 300, 300, 1000, 0);
    busyq[0].done = 1;
    assert(busy_overlap_box(50, 50, 1000, 1300, 1050, 0, &ox0, &oy0, &ox1, &oy1, &hit1) == 0);
    assert(hit1 == 0);

    /* 6. #516/#519/#522 set_wfm: M_REAGL_PART 必须为 WFM_REAGL + is_flashing=false (full=0, flash=0) */
    {
        FBInkConfig c = { .is_flashing = true, .wfm_mode = WFM_AUTO, .dithering_mode = HWD_ORDERED };
        g_color = 0; g_cfa = 0; no_reagl = 0; g_invert = 0; g_dark_frame = 0;
        set_wfm(&c, M_REAGL_PART, WFM_DU);
        assert(c.wfm_mode == WFM_REAGL && c.is_flashing == false);

        /* 正常整页 M_REAGL 仍保持 FULL */
        set_wfm(&c, M_REAGL, WFM_DU);
        assert(c.wfm_mode == WFM_REAGL && c.is_flashing == true);

        /* 反色 / 暗页下 M_REAGL_PART 降为 GL16 PARTIAL (full=0) */
        g_invert = 1;
        set_wfm(&c, M_REAGL_PART, WFM_DU);
        assert(c.wfm_mode == WFM_GL16 && c.is_flashing == false);
        g_invert = 0;

        /* 无 REAGL 面板下 M_REAGL_PART 降为 GL16 PARTIAL (full=0) */
        no_reagl = 1;
        set_wfm(&c, M_REAGL_PART, WFM_DU);
        assert(c.wfm_mode == WFM_GL16 && c.is_flashing == false);
        no_reagl = 0;

        /* 避免 mode_max 未用告警 */
        assert(mode_max(M_REAGL_PART, M_DU) == M_REAGL_PART);
    }

    printf("test_s25: all assertions passed\n");
    return 0;
}
EOF

if cc -Wall -Wextra -Werror -pthread -I "$T" "$T/test_s25.c" -o "$T/test_s25" && "$T/test_s25" >/dev/null; then
    ok "native C test of extracted busy_overlap_box compiled (-Wall -Wextra -Werror) and passed"
else
    bad "native C test of busy_overlap_box failed"
fi

echo "=== s25-closeflash-test: $PASS passed, $FAIL failed ==="
[ "$FAIL" -eq 0 ]
