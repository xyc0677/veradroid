/*
 * Host unit tests for bluetooth/vdbtkeys.c (runs on macOS/Linux with cc).
 * Build & run: cc -Wall -Wextra -Werror -O2 -o /tmp/test_vdbtkeys bluetooth/test_vdbtkeys.c && /tmp/test_vdbtkeys
 */
#define VDBTKEYS_UNIT_TEST

#include <assert.h>
#include <signal.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/time.h>
#include <time.h>

/* Linux input-event-codes constants (exact kernel values) */
#define EV_SYN              0x00
#define EV_KEY              0x01
#define EV_REL              0x02
#define EV_ABS              0x03

#define SYN_REPORT          0

#define REL_X               0x00
#define REL_Y               0x01
#define REL_HWHEEL          0x06
#define REL_WHEEL           0x08

#define ABS_X               0x00
#define ABS_Y               0x01
#define ABS_HAT0X           0x10
#define ABS_HAT0Y           0x11
#define ABS_MT_POSITION_X   0x35
#define ABS_MT_POSITION_Y   0x36

#define KEY_ESC             1
#define KEY_BACKSPACE       14
#define KEY_TAB             15
#define KEY_ENTER           28
#define KEY_SPACE           57
#define KEY_KPENTER         96
#define KEY_UP              103
#define KEY_PAGEUP          104
#define KEY_LEFT            105
#define KEY_RIGHT           106
#define KEY_DOWN            108
#define KEY_PAGEDOWN        109
#define KEY_VOLUMEDOWN      114
#define KEY_VOLUMEUP        115
#define KEY_POWER           116
#define KEY_MENU            139
#define KEY_BACK            158
#define KEY_FORWARD         159
#define KEY_NEXTSONG        163
#define KEY_PLAYPAUSE       164
#define KEY_PREVIOUSSONG    165
#define KEY_REWIND          168
#define KEY_FASTFORWARD     208
#define KEY_CAMERA          212
#define KEY_BRIGHTNESSDOWN  224
#define KEY_BRIGHTNESSUP    225
#define KEY_MEDIA           226
#define KEY_CHANNELUP       402
#define KEY_CHANNELDOWN     403

#define BTN_LEFT            0x110
#define BTN_RIGHT           0x111
#define BTN_SOUTH           0x130
#define BTN_EAST            0x131
#define BTN_NORTH           0x133
#define BTN_WEST            0x134
#define BTN_TL              0x136
#define BTN_TR              0x137
#define BTN_TL2             0x138
#define BTN_TR2             0x139
#define BTN_TOUCH           0x14a
#define BTN_DPAD_UP         0x220
#define BTN_DPAD_DOWN       0x221
#define BTN_DPAD_LEFT       0x222
#define BTN_DPAD_RIGHT      0x223

#define KEY_MAX             0x2ff

struct input_event {
    struct timeval time;
    uint16_t type;
    uint16_t code;
    int32_t value;
};

/* Test harness stubs */
static int64_t g_now_ms = 1000;

struct emitted {
    int type;
    int code;
    int value;
};

static struct emitted g_emits[256];
static int g_emit_count;
static int g_epd_dirs[64];
static int g_epd_dir_count;
static int g_boost_count;
static int g_poke_count;

static void reset_capture(void) {
    g_emit_count = 0;
    g_epd_dir_count = 0;
    g_boost_count = 0;
    g_poke_count = 0;
}

static int64_t now_ms(void) { return g_now_ms; }

static void emit(int fd, int type, int code, int value) {
    (void)fd;
    assert(g_emit_count < (int)(sizeof g_emits / sizeof g_emits[0]));
    g_emits[g_emit_count].type = type;
    g_emits[g_emit_count].code = code;
    g_emits[g_emit_count].value = value;
    g_emit_count++;
}

static void epd_dir(int d) {
    assert(g_epd_dir_count < (int)(sizeof g_epd_dirs / sizeof g_epd_dirs[0]));
    g_epd_dirs[g_epd_dir_count++] = d;
}

static void boost_hint(void) { g_boost_count++; }
static void poke_powerd(void) { g_poke_count++; }
static void run_action(const char *a, const char *arg) { (void)a; (void)arg; }

#include "vdbtkeys.c"

static void send_ev(struct dev *dv, uint16_t type, uint16_t code, int32_t value) {
    struct input_event ev;
    memset(&ev, 0, sizeof ev);
    ev.type = type;
    ev.code = code;
    ev.value = value;
    handle_pt_event(dv, &ev);
}

static int count_key_presses(int code) {
    int n = 0;
    for (int i = 0; i < g_emit_count; i++) {
        if (g_emits[i].type == EV_KEY && g_emits[i].code == code && g_emits[i].value == 1) n++;
    }
    return n;
}

static int total_key_presses(void) {
    int n = 0;
    for (int i = 0; i < g_emit_count; i++) {
        if (g_emits[i].type == EV_KEY && g_emits[i].value == 1) n++;
    }
    return n;
}

static void reset_env(struct dev *dv) {
    memset(dv, 0, sizeof *dv);
    dv->fd = 1;
    dv->ufd = -1;
    btkeys = 99;
    map = "volume";
    swap_dir = 0;
    g_now_ms = 1000;
    g_last_turn_ms = 0;
    g_last_ptr_turn_ms = 0;
    reset_capture();
}

static void test_ugreen_lp910_next_drag_and_recenter(void) {
    struct dev dv;
    reset_env(&dv);

    /* BTN_LEFT=1 -> must not turn page yet */
    send_ev(&dv, EV_KEY, BTN_LEFT, 1);
    assert(total_key_presses() == 0);

    /* Drag upward (REL_Y=-30) -> exactly 1 forward turn */
    g_now_ms += 10;
    send_ev(&dv, EV_REL, REL_Y, -30);
    assert(total_key_presses() == 1);
    assert(count_key_presses(KEY_VOLUMEDOWN) == 1);
    assert(g_epd_dir_count == 1 && g_epd_dirs[0] == 1);

    /* Extra drag tail while still holding BTN_LEFT -> ignored */
    g_now_ms += 10;
    send_ev(&dv, EV_REL, REL_Y, -30);
    assert(total_key_presses() == 1);

    /* Release BTN_LEFT=0 -> must NOT emit mouse-click */
    g_now_ms += 10;
    send_ev(&dv, EV_KEY, BTN_LEFT, 0);
    assert(total_key_presses() == 1);

    /* 50ms later: cursor re-center REL_Y=+30 -> suppressed by 280ms window */
    g_now_ms += 50;
    send_ev(&dv, EV_REL, REL_Y, +30);
    assert(total_key_presses() == 1);
    assert(count_key_presses(KEY_VOLUMEDOWN) == 1);
    assert(count_key_presses(KEY_VOLUMEUP) == 0);
    printf("PASS: test_ugreen_lp910_next_drag_and_recenter\n");
}

static void test_ugreen_lp910_prev_drag_no_bounce(void) {
    struct dev dv;
    reset_env(&dv);

    /* BTN_LEFT=1 + REL_Y=+30 (incremental) + BTN_LEFT=0 + 50ms recenter REL_Y=-30 */
    send_ev(&dv, EV_KEY, BTN_LEFT, 1);
    assert(total_key_presses() == 0);

    g_now_ms += 5;
    send_ev(&dv, EV_REL, REL_Y, +10);
    assert(total_key_presses() == 0);
    g_now_ms += 5;
    send_ev(&dv, EV_REL, REL_Y, +10);
    assert(total_key_presses() == 0);
    g_now_ms += 5;
    send_ev(&dv, EV_REL, REL_Y, +10);
    assert(total_key_presses() == 1);
    assert(count_key_presses(KEY_VOLUMEUP) == 1);
    assert(count_key_presses(KEY_VOLUMEDOWN) == 0);
    assert(g_epd_dir_count == 1 && g_epd_dirs[0] == -1);

    g_now_ms += 10;
    send_ev(&dv, EV_KEY, BTN_LEFT, 0);
    g_now_ms += 50;
    send_ev(&dv, EV_REL, REL_Y, -30);

    /* Must never jump forward then back (74->75->74) */
    assert(total_key_presses() == 1);
    assert(count_key_presses(KEY_VOLUMEUP) == 1);
    assert(count_key_presses(KEY_VOLUMEDOWN) == 0);
    printf("PASS: test_ugreen_lp910_prev_drag_no_bounce\n");
}

static void test_mouse_left_click_only(void) {
    struct dev dv;
    reset_env(&dv);

    /* Pure click: BTN_LEFT=1 then BTN_LEFT=0 -> 1 forward turn */
    send_ev(&dv, EV_KEY, BTN_LEFT, 1);
    assert(total_key_presses() == 0);
    g_now_ms += 40;
    send_ev(&dv, EV_KEY, BTN_LEFT, 0);
    assert(total_key_presses() == 1);
    assert(count_key_presses(KEY_VOLUMEDOWN) == 1);
    assert(g_epd_dir_count == 1 && g_epd_dirs[0] == 1);

    /* Click with tiny jitter (< 24) + swap_dir=1 + map=page -> KEY_PAGEUP */
    reset_capture();
    map = "page";
    swap_dir = 1;
    g_now_ms += 300;
    send_ev(&dv, EV_KEY, BTN_LEFT, 1);
    send_ev(&dv, EV_REL, REL_Y, -5);
    assert(total_key_presses() == 0);
    g_now_ms += 30;
    send_ev(&dv, EV_KEY, BTN_LEFT, 0);
    assert(total_key_presses() == 1);
    assert(count_key_presses(KEY_PAGEUP) == 1);
    assert(g_epd_dir_count == 1 && g_epd_dirs[0] == -1);
    printf("PASS: test_mouse_left_click_only\n");
}

static void test_pure_rel_swipe(void) {
    struct dev dv;
    reset_env(&dv);

    /* Pure REL_Y swipe without BTN_LEFT */
    send_ev(&dv, EV_REL, REL_Y, -30);
    assert(total_key_presses() == 1);
    assert(count_key_presses(KEY_VOLUMEDOWN) == 1);

    /* Within 220ms cooldown -> ignored */
    g_now_ms += 100;
    send_ev(&dv, EV_REL, REL_Y, -30);
    assert(total_key_presses() == 1);

    /* After 220ms cooldown -> works again */
    g_now_ms += 250;
    send_ev(&dv, EV_REL, REL_Y, +30);
    assert(total_key_presses() == 2);
    assert(count_key_presses(KEY_VOLUMEUP) == 1);

    /* After mouse_up_ms + 300ms (>= 280ms) -> pure REL_Y works again */
    reset_capture();
    g_now_ms += 300;
    send_ev(&dv, EV_KEY, BTN_LEFT, 1);
    send_ev(&dv, EV_KEY, BTN_LEFT, 0);
    assert(total_key_presses() == 1);
    g_now_ms += 300;
    send_ev(&dv, EV_REL, REL_Y, -30);
    assert(total_key_presses() == 2);
    printf("PASS: test_pure_rel_swipe\n");
}

static void test_shanwan_gamepad_hat_and_buttons(void) {
    struct dev dv;
    reset_env(&dv);

    /* ABS_HAT0Y: +1 -> next, repeated +1 -> ignored, 0 -> ignored, -1 -> prev, 0 -> ignored */
    send_ev(&dv, EV_ABS, ABS_HAT0Y, 1);
    assert(total_key_presses() == 1);
    assert(count_key_presses(KEY_VOLUMEDOWN) == 1);

    send_ev(&dv, EV_ABS, ABS_HAT0Y, 1);
    assert(total_key_presses() == 1);

    send_ev(&dv, EV_ABS, ABS_HAT0Y, 0);
    assert(total_key_presses() == 1);

    g_now_ms += 300;
    send_ev(&dv, EV_ABS, ABS_HAT0Y, -1);
    assert(total_key_presses() == 2);
    assert(count_key_presses(KEY_VOLUMEUP) == 1);

    send_ev(&dv, EV_ABS, ABS_HAT0Y, 0);
    assert(total_key_presses() == 2);

    /* ABS_HAT0X: -1 -> prev, 0 -> ignored, +1 -> next */
    g_now_ms += 300;
    send_ev(&dv, EV_ABS, ABS_HAT0X, -1);
    assert(total_key_presses() == 3);
    assert(count_key_presses(KEY_VOLUMEUP) == 2);
    send_ev(&dv, EV_ABS, ABS_HAT0X, 0);
    g_now_ms += 300;
    send_ev(&dv, EV_ABS, ABS_HAT0X, 1);
    assert(total_key_presses() == 4);
    assert(count_key_presses(KEY_VOLUMEDOWN) == 2);

    /* BTN_TL (prev) and BTN_TR (next) + DPAD buttons */
    reset_capture();
    send_ev(&dv, EV_KEY, BTN_TL, 1);
    send_ev(&dv, EV_KEY, BTN_TL, 0);
    send_ev(&dv, EV_KEY, BTN_TR, 1);
    send_ev(&dv, EV_KEY, BTN_TR, 0);
    assert(count_key_presses(KEY_VOLUMEUP) == 1);
    assert(count_key_presses(KEY_VOLUMEDOWN) == 1);

    assert(direction(BTN_DPAD_UP) == -1);
    assert(direction(BTN_DPAD_LEFT) == -1);
    assert(direction(BTN_DPAD_DOWN) == 1);
    assert(direction(BTN_DPAD_RIGHT) == 1);
    assert(direction(BTN_LEFT) == 0);
    printf("PASS: test_shanwan_gamepad_hat_and_buttons\n");
}

static void test_reset_pt_state_on_release_or_drop(void) {
    struct dev dv;
    reset_env(&dv);

    /* Mid-drag/click when released/dropping happens -> trailing BTN_LEFT=0 must not fire click */
    send_ev(&dv, EV_KEY, BTN_LEFT, 1);
    send_ev(&dv, EV_ABS, ABS_HAT0Y, 1);
    reset_capture();
    reset_pt_state(&dv);

    send_ev(&dv, EV_KEY, BTN_LEFT, 0);
    assert(total_key_presses() == 0);

    /* After reset, ABS_HAT0Y=1 can trigger cleanly again */
    g_now_ms += 300;
    send_ev(&dv, EV_ABS, ABS_HAT0Y, 1);
    assert(total_key_presses() == 1);
    assert(count_key_presses(KEY_VOLUMEDOWN) == 1);
    printf("PASS: test_reset_pt_state_on_release_or_drop\n");
}

static void test_ugreen_lp910_pre_move_then_drag(void) {
    struct dev dv;
    reset_env(&dv);
    dv.has_mouse_btn = 1;

    /* Pre-positioning cursor move before BTN_LEFT -> must be ignored */
    send_ev(&dv, EV_REL, REL_Y, +40);
    assert(total_key_presses() == 0);

    /* Press BTN_LEFT, drag upward (REL_Y=-30), release BTN_LEFT -> exactly 1 forward turn */
    g_now_ms += 10;
    send_ev(&dv, EV_KEY, BTN_LEFT, 1);
    assert(total_key_presses() == 0);
    g_now_ms += 10;
    send_ev(&dv, EV_REL, REL_Y, -30);
    assert(total_key_presses() == 1);
    assert(count_key_presses(KEY_VOLUMEDOWN) == 1);
    assert(count_key_presses(KEY_VOLUMEUP) == 0);
    assert(g_epd_dir_count == 1 && g_epd_dirs[0] == 1);

    g_now_ms += 10;
    send_ev(&dv, EV_KEY, BTN_LEFT, 0);
    assert(total_key_presses() == 1);

    /* Cursor re-center after release (even well past 280ms) -> still ignored */
    g_now_ms += 50;
    send_ev(&dv, EV_REL, REL_Y, +30);
    assert(total_key_presses() == 1);
    g_now_ms += 400;
    send_ev(&dv, EV_REL, REL_Y, +30);
    assert(total_key_presses() == 1);
    assert(count_key_presses(KEY_VOLUMEDOWN) == 1);
    assert(count_key_presses(KEY_VOLUMEUP) == 0);
    printf("PASS: test_ugreen_lp910_pre_move_then_drag\n");
}

static void test_dual_event_node_global_debounce(void) {
    struct dev dv1, dv2;
    reset_env(&dv1);
    memset(&dv2, 0, sizeof dv2);
    dv2.fd = 2;
    dv2.ufd = -1;
    dv1.has_mouse_btn = 1;
    dv2.has_mouse_btn = 1;

    /* First event node reports a forward drag -> triggers 1 turn */
    send_ev(&dv1, EV_KEY, BTN_LEFT, 1);
    send_ev(&dv1, EV_REL, REL_Y, -30);
    send_ev(&dv1, EV_KEY, BTN_LEFT, 0);
    assert(total_key_presses() == 1);
    assert(count_key_presses(KEY_VOLUMEDOWN) == 1);

    /* Second event node reports a turn 50ms later -> suppressed by global 220ms debounce */
    g_now_ms += 50;
    send_ev(&dv2, EV_KEY, BTN_LEFT, 1);
    send_ev(&dv2, EV_REL, REL_Y, -30);
    send_ev(&dv2, EV_KEY, BTN_LEFT, 0);
    assert(total_key_presses() == 1);

    /* After 220ms window expires (50 + 200 = 250ms), second node can turn again */
    g_now_ms += 200;
    send_ev(&dv2, EV_KEY, BTN_LEFT, 1);
    send_ev(&dv2, EV_REL, REL_Y, +30);
    send_ev(&dv2, EV_KEY, BTN_LEFT, 0);
    assert(total_key_presses() == 2);
    assert(count_key_presses(KEY_VOLUMEUP) == 1);
    printf("PASS: test_dual_event_node_global_debounce\n");
}

static void test_ugreen_lp910_long_drag_trailing_bounce(void) {
    struct dev dv;
    reset_env(&dv);
    dv.has_mouse_btn = 1;

    /* Backward drag lasting 270ms (>220ms) followed by a trailing BTN_LEFT bounce */
    send_ev(&dv, EV_KEY, BTN_LEFT, 1);
    g_now_ms += 10;
    send_ev(&dv, EV_REL, REL_Y, +30);
    assert(total_key_presses() == 1);
    assert(count_key_presses(KEY_VOLUMEUP) == 1);

    /* Drag continues for 260ms, then releases */
    g_now_ms += 260;
    send_ev(&dv, EV_REL, REL_Y, +10);
    send_ev(&dv, EV_KEY, BTN_LEFT, 0);
    assert(total_key_presses() == 1);

    /* 20ms after release: trailing BTN_LEFT bounce must NOT fire forward mouse-click */
    g_now_ms += 20;
    send_ev(&dv, EV_KEY, BTN_LEFT, 1);
    g_now_ms += 10;
    send_ev(&dv, EV_KEY, BTN_LEFT, 0);
    assert(total_key_presses() == 1);
    assert(count_key_presses(KEY_VOLUMEUP) == 1);
    assert(count_key_presses(KEY_VOLUMEDOWN) == 0);

    /* 250ms after drag release -> next intentional press works */
    g_now_ms += 220;
    send_ev(&dv, EV_KEY, BTN_LEFT, 1);
    g_now_ms += 10;
    send_ev(&dv, EV_REL, REL_Y, -30);
    send_ev(&dv, EV_KEY, BTN_LEFT, 0);
    assert(total_key_presses() == 2);
    assert(count_key_presses(KEY_VOLUMEDOWN) == 1);
    printf("PASS: test_ugreen_lp910_long_drag_trailing_bounce\n");
}

static void test_ugreen_lp910_split_btn_left_burst_and_fast_click(void) {
    struct dev dv;
    reset_env(&dv);
    dv.has_mouse_btn = 1;

    /* Pulse 1: legitimate click (t=1000..1020) -> 1 forward turn */
    send_ev(&dv, EV_KEY, BTN_LEFT, 1);
    g_now_ms += 20;
    send_ev(&dv, EV_KEY, BTN_LEFT, 0);
    assert(total_key_presses() == 1);
    assert(count_key_presses(KEY_VOLUMEDOWN) == 1);

    /* Pulse 2: rapid bounce at t=1060..1080 -> suppressed */
    g_now_ms += 40;
    send_ev(&dv, EV_KEY, BTN_LEFT, 1);
    g_now_ms += 20;
    send_ev(&dv, EV_KEY, BTN_LEFT, 0);
    assert(total_key_presses() == 1);

    /* Pulse 3: starts at t=1120 (within 220ms of t=1020) and releases at t=1260 (>220ms) -> still suppressed */
    g_now_ms += 40;
    send_ev(&dv, EV_KEY, BTN_LEFT, 1);
    g_now_ms += 140;
    send_ev(&dv, EV_KEY, BTN_LEFT, 0);
    assert(total_key_presses() == 1);

    /* Intentional fast click at t=1280..1300 (260ms after Pulse 1) -> NOT dropped */
    g_now_ms += 20;
    send_ev(&dv, EV_KEY, BTN_LEFT, 1);
    g_now_ms += 20;
    send_ev(&dv, EV_KEY, BTN_LEFT, 0);
    assert(total_key_presses() == 2);

    /* Second intentional fast click at t=1550..1570 (250ms later) -> NOT dropped */
    g_now_ms += 250;
    send_ev(&dv, EV_KEY, BTN_LEFT, 1);
    g_now_ms += 20;
    send_ev(&dv, EV_KEY, BTN_LEFT, 0);
    assert(total_key_presses() == 3);
    printf("PASS: test_ugreen_lp910_split_btn_left_burst_and_fast_click\n");
}

static void test_ugreen_lp910_syn_frame_axis_jitter(void) {
    struct dev dv;
    reset_env(&dv);
    dv.has_mouse_btn = 1;

    /* Real evdev frame: BTN_LEFT=1 + SYN_REPORT, then REL_X=+25 (jitter) + REL_Y=-60 (main swipe) + SYN_REPORT */
    send_ev(&dv, EV_KEY, BTN_LEFT, 1);
    send_ev(&dv, EV_SYN, SYN_REPORT, 0);

    g_now_ms += 10;
    send_ev(&dv, EV_REL, REL_X, +25);
    assert(total_key_presses() == 0);
    send_ev(&dv, EV_REL, REL_Y, -60);
    assert(total_key_presses() == 0);
    send_ev(&dv, EV_SYN, SYN_REPORT, 0);
    assert(total_key_presses() == 1);
    assert(count_key_presses(KEY_VOLUMEDOWN) == 1);
    assert(count_key_presses(KEY_VOLUMEUP) == 0);

    g_now_ms += 10;
    send_ev(&dv, EV_KEY, BTN_LEFT, 0);
    send_ev(&dv, EV_SYN, SYN_REPORT, 0);
    assert(total_key_presses() == 1);
    printf("PASS: test_ugreen_lp910_syn_frame_axis_jitter\n");
}

static void test_ugreen_lp910_btn_left_with_abs_and_wheel(void) {
    struct dev dv;
    reset_env(&dv);
    dv.has_mouse_btn = 1;

    /* Case 1: BTN_LEFT + ABS_Y downward swipe -> previous page (not hardcoded forward mouse-click) */
    send_ev(&dv, EV_ABS, ABS_Y, 500);
    send_ev(&dv, EV_KEY, BTN_LEFT, 1);
    g_now_ms += 20;
    send_ev(&dv, EV_ABS, ABS_Y, 700);
    send_ev(&dv, EV_KEY, BTN_LEFT, 0);
    assert(total_key_presses() == 1);
    assert(count_key_presses(KEY_VOLUMEUP) == 1);
    assert(count_key_presses(KEY_VOLUMEDOWN) == 0);

    /* Case 2: BTN_LEFT + BTN_TOUCH together (BTN_LEFT released before BTN_TOUCH) -> 1 prev turn */
    reset_capture();
    g_now_ms += 300;
    send_ev(&dv, EV_ABS, ABS_Y, 500);
    send_ev(&dv, EV_KEY, BTN_LEFT, 1);
    send_ev(&dv, EV_KEY, BTN_TOUCH, 1);
    g_now_ms += 20;
    send_ev(&dv, EV_ABS, ABS_Y, 700);
    send_ev(&dv, EV_KEY, BTN_LEFT, 0);
    send_ev(&dv, EV_KEY, BTN_TOUCH, 0);
    assert(total_key_presses() == 1);
    assert(count_key_presses(KEY_VOLUMEUP) == 1);
    assert(count_key_presses(KEY_VOLUMEDOWN) == 0);

    /* Case 3: BTN_LEFT + BTN_TOUCH together (BTN_TOUCH released before BTN_LEFT, held >220ms) -> 1 prev turn */
    reset_capture();
    g_now_ms += 300;
    send_ev(&dv, EV_ABS, ABS_Y, 500);
    send_ev(&dv, EV_KEY, BTN_LEFT, 1);
    send_ev(&dv, EV_KEY, BTN_TOUCH, 1);
    g_now_ms += 20;
    send_ev(&dv, EV_ABS, ABS_Y, 700);
    send_ev(&dv, EV_KEY, BTN_TOUCH, 0);
    g_now_ms += 250;
    send_ev(&dv, EV_KEY, BTN_LEFT, 0);
    assert(total_key_presses() == 1);
    assert(count_key_presses(KEY_VOLUMEUP) == 1);
    assert(count_key_presses(KEY_VOLUMEDOWN) == 0);

    /* Case 4: BTN_LEFT + REL_WHEEL held >220ms -> 1 prev turn, no trailing mouse-click */
    reset_capture();
    g_now_ms += 300;
    send_ev(&dv, EV_KEY, BTN_LEFT, 1);
    g_now_ms += 10;
    send_ev(&dv, EV_REL, REL_WHEEL, +1);
    g_now_ms += 250;
    send_ev(&dv, EV_KEY, BTN_LEFT, 0);
    assert(total_key_presses() == 1);
    assert(count_key_presses(KEY_VOLUMEUP) == 1);
    assert(count_key_presses(KEY_VOLUMEDOWN) == 0);
    printf("PASS: test_ugreen_lp910_btn_left_with_abs_and_wheel\n");
}

static void test_cross_type_key_and_mouse_debounce(void) {
    struct dev dv_mouse, dv_key;
    reset_env(&dv_mouse);
    memset(&dv_key, 0, sizeof dv_key);
    dv_key.fd = 2;
    dv_key.ufd = -1;
    dv_mouse.has_mouse_btn = 1;

    /* Order 1: mouse drag fires first, companion EV_KEY arrives 20ms later -> suppressed */
    send_ev(&dv_mouse, EV_KEY, BTN_LEFT, 1);
    send_ev(&dv_mouse, EV_REL, REL_Y, -30);
    send_ev(&dv_mouse, EV_KEY, BTN_LEFT, 0);
    g_now_ms += 20;
    send_ev(&dv_key, EV_KEY, KEY_VOLUMEDOWN, 1);
    send_ev(&dv_key, EV_KEY, KEY_VOLUMEDOWN, 0);
    assert(total_key_presses() == 1);
    assert(count_key_presses(KEY_VOLUMEDOWN) == 1);

    /* Order 2: EV_KEY fires first, companion mouse drag arrives 20ms later -> suppressed */
    reset_capture();
    g_now_ms += 300;
    send_ev(&dv_key, EV_KEY, KEY_PAGEDOWN, 1);
    send_ev(&dv_key, EV_KEY, KEY_PAGEDOWN, 0);
    g_now_ms += 20;
    send_ev(&dv_mouse, EV_KEY, BTN_LEFT, 1);
    send_ev(&dv_mouse, EV_REL, REL_Y, -30);
    send_ev(&dv_mouse, EV_KEY, BTN_LEFT, 0);
    assert(total_key_presses() == 1);
    assert(count_key_presses(KEY_VOLUMEDOWN) == 1);

    /* Normal rapid discrete EV_KEY presses still both fire */
    reset_capture();
    g_now_ms += 300;
    send_ev(&dv_key, EV_KEY, KEY_PAGEDOWN, 1);
    send_ev(&dv_key, EV_KEY, KEY_PAGEDOWN, 0);
    g_now_ms += 50;
    send_ev(&dv_key, EV_KEY, KEY_PAGEUP, 1);
    send_ev(&dv_key, EV_KEY, KEY_PAGEUP, 0);
    assert(total_key_presses() == 2);
    assert(count_key_presses(KEY_VOLUMEDOWN) == 1);
    assert(count_key_presses(KEY_VOLUMEUP) == 1);
    printf("PASS: test_cross_type_key_and_mouse_debounce\n");
}

/* #767: Mini runs in /dev/shm/veradroid-mini; the FIFO paths come from the command line, the full version keeps the defaults */
static void test_fifo_path_args(void) {
    assert(!strcmp(epd_fifo, "/dev/shm/veradroid/kfb/epd.fifo"));
    assert(!strcmp(inject_fifo, "/dev/shm/veradroid/inject"));
    assert(path_arg("--epd-fifo", "/dev/shm/veradroid-mini/kfb/epd.fifo") == 1);
    assert(path_arg("--inject", "/dev/shm/veradroid-mini/inject") == 1);
    assert(!strcmp(epd_fifo, "/dev/shm/veradroid-mini/kfb/epd.fifo"));
    assert(!strcmp(inject_fifo, "/dev/shm/veradroid-mini/inject"));
    assert(path_arg("--epd-fifo", NULL) == 0);
    assert(path_arg("--state", "x") == 0);
    printf("PASS: test_fifo_path_args\n");
}

int main(void) {
    (void)on_sig;
    (void)read_conf;
    (void)release_held_keys;

    test_ugreen_lp910_next_drag_and_recenter();
    test_ugreen_lp910_prev_drag_no_bounce();
    test_mouse_left_click_only();
    test_pure_rel_swipe();
    test_shanwan_gamepad_hat_and_buttons();
    test_reset_pt_state_on_release_or_drop();
    test_ugreen_lp910_pre_move_then_drag();
    test_dual_event_node_global_debounce();
    test_ugreen_lp910_long_drag_trailing_bounce();
    test_ugreen_lp910_split_btn_left_burst_and_fast_click();
    test_ugreen_lp910_syn_frame_axis_jitter();
    test_ugreen_lp910_btn_left_with_abs_and_wheel();
    test_cross_type_key_and_mouse_debounce();
    test_fifo_path_args();
    printf("ALL 14 TESTS PASSED\n");
    return 0;
}
