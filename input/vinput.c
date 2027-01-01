// SPDX-License-Identifier: GPL-3.0-or-later
/*
 * veradroid-input: touch front end for VeraDroid.
 *
 * Grabs the Kindle touch screen (FocalTech fts_ts, multitouch type B), recognises the global gestures (they must work in
 * every Android app, and cannot be switched off for the bottom-edge "back"), and passes everything else through to a
 * uinput virtual touch screen ("veradroid-touch") that the Android container reads. Gesture results are injected as
 * key events on a second virtual device ("veradroid-keys") or run as host actions.
 *
 *   edge gestures (single finger, never forwarded):
 *       start in the bottom edge and swipe up      -> KEY_BACK
 *       start in the top edge and swipe down       -> action "panel"
 *   two fingers (second finger within --window ms of the first; never forwarded):
 *       tap                                         -> action "clear"   (full-screen refresh)
 *       long press (>= 2 s)                         -> action "invert"
 *       horizontal swipe                            -> KEY_BACK
 *       vertical swipe, left half / right half      -> "light+/-" / "warmth+/-"
 *   one finger, long press (>= --corner-ms) in a screen corner -> actions "tl" "tr" "bl" "br" (the finger is released
 *       towards Android first)
 *
 * Each gesture can be switched off on its own (--gconf FILE, KEY=0|1 lines, re-read on the next touch after it changes):
 *   G_EDGE_BACK (bottom edge up -> back)  G_EDGE_PANEL (top edge down -> panel)  G_TWO_TAP (clear)  G_TWO_LONG (invert)
 *   G_DIAG_SHOT (two opposite corners tapped together -> "shot", a screenshot, as on the Kindle itself; #753)
 *   G_TWO_BACK (two-finger horizontal -> back)  G_TWO_SLIDE (two-finger vertical -> light / warmth)
 *   G_CORNERS=tl,bl  -- only these corners take the long press (the ones with an action; "none" = no corner; key absent = all).
 *   G_BACK_EXCLUDE=pkg,pkg  -- no bottom-edge back while one of these apps is in front (--fg FILE holds the foreground
 *   package, written by VeraHome). WeRead uses its own swipe-up for the reader toolbar.
 *   G_EDGE_THIRDS=1  -- bottom edge in thirds: the swipe up does G_EB_L / G_EB_M / G_EB_R depending on
 *   where it started (left / middle / right third of the logical width), and "swipe up and hold still" for
 *   G_EB_HOLD_MS (default 500) does G_EB_HOLD. Values are action names for action.sh ("eb <name>"), "back" is sent as
 *   the key right here, "none" = nothing (a third whose action and the hold are both none is not a gesture at all: the
 *   touch goes to Android). Defaults appopt / home / back / switch. Only while the gestures are on (--flag absent) and
 *   the bottom-edge gesture itself is on (G_EDGE_BACK, not excluded); otherwise the plain bottom-edge back as before.
 *   With a hold action the third's action fires when the finger is lifted (not when the swipe is long enough).
 *   With every two-finger gesture off, two-finger touches go to Android (pinch zoom).
 *
 * Actions run  sh <actdir>/action.sh <name> [arg]  (the host decides what they do), and are logged.
 *
 * Signals: SIGUSR1 releases the touch screen (the Kindle UI can use it; we drop everything we read), SIGUSR2 grabs it again.
 *
 * Bezel double tap (--tapdev, PW6 and other models with the lis2du12 accelerometer): the Kindle's gesturetapd turns the
 *   accelerometer's double-tap interrupt (iio lis2du12_tap_tap + 30 extra samples, its own filter) into keys on a uinput
 *   device "gesture_tap" (KEY_F6..F8 advertised). It only runs where devcap allows it ("Base config device" -> exits).
 *   We grab that device while Android is in front and turn a press into KEY_VOLUMEDOWN (next page in WeRead and most
 *   readers); G_TAP=0 in --gconf switches it off, G_TAP_KEY=pageup|pagedown|volup|voldown picks the key.
 *
 * Rotation (--rotate 0|90|180|270, docs/rotation.md): Android draws upright into a buffer of the LOGICAL size (portrait
 *   W x H for 0/180, H x W for 90/270) and veradroid-epd rotates it onto the panel. Here every position event is turned
 *   from panel coordinates into logical ones as soon as it is read (also the --inject ones, which stay in panel
 *   coordinates like a real finger), so the gesture code, edge strips, corners and the virtual touch screen all work in
 *   the logical picture. --w/--h stay the PANEL size in pixels (--vw: visible width when --w is the framebuffer stride,
 *   PW5 1248/1236); the flips use them (not the touch range) so that touch and picture use exactly the same mapping as
 *   veradroid-epd. Logical size: W x H at 0/180, H x VW at 90/270. 90 = the content is turned 90 degrees clockwise on the panel (its top is
 *   at the panel's right edge). A "ROTATE=n" line in --gconf switches live between 0/180 or 90/270 (same logical size;
 *   without --rotate the virtual touch screen keeps the source ranges, which must then equal the panel pixels).
 *   With --rotate the single-touch axes (ABS_X / ABS_Y, PW5 goodix) are rotated and passed on as well.
 *
 * Source protocols (detected from the device's ABS bits, --proto b|a|st forces one):
 *   B   (ABS_MT_SLOT: fts_ts, goodix-ts gtx8, cyttsp4, ili211x, pt_mt) -- read as is, the original path, unchanged.
 *   A   (ABS_MT_POSITION_X without ABS_MT_SLOT: contacts separated by SYN_MT_REPORT, a frame without contacts = all up)
 *       -- every frame is turned into slot events before anything else looks at it: a contact is matched to a slot by
 *       ABS_MT_TRACKING_ID when the driver sends one, otherwise to the nearest finger of the previous frame (greedy, at
 *       most a third of the screen away); a slot with no contact in a frame is released. New contacts get fresh tracking
 *       ids. A contact with ABS_MT_PRESSURE 0 or a frame with BTN_TOUCH 0 counts as lifted.
 *   ST  (ABS_X / ABS_Y + BTN_TOUCH only) -- one finger in slot 0 (down while BTN_TOUCH is 1).
 *   For A and ST the virtual touch screen is a protocol-B one (ABS_MT_SLOT + ABS_MT_TRACKING_ID, position ranges from the
 *   source), so the gestures and Android see exactly what a B panel would give. The conversion adds no delay: it works
 *   on the frame as it is read.
 *
 * Touch boost (gconf BOOST_MS, BOOST_KHZ): when the first finger lands, the CPU's minimum frequency
 *   (cpufreq scaling_min_freq) is raised to BOOST_KHZ (0 = scaling_max_freq) and put back BOOST_MS after the last finger
 *   left (default 150; 0 = off). Only with --cpufreq <dir> (the cpufreq directory, e.g. /sys/devices/system/cpu/cpu0/cpufreq). The Kindle's ondemand governor only steps up after a 20 ms sample >= 95 % busy, so the
 *   app's answer to a tap used to start at 600 MHz.
 * Scroll hints (gconf SCROLL_PX): a single finger that Android gets and that moved more than SCROLL_PX panel pixels
 *   (default 20 on a 1272 px wide panel, scaled to the panel width; about Android's touch slop) sends "SCROLL 1" to the
 *   display bridge, and "SCROLL 0" when it is lifted: veradroid-epd draws the drag with DU and cleans up once after
 *   (KFB_SCROLLDELAY). 0 = off.
 * Early release (gconf PASS_PX, default 12 on a 1272 px panel): a single finger that is still inside the two-finger window
 *   (--window) but already moved more than PASS_PX from where it landed is a drag: it goes to Android at once instead of
 *   after the window. 0 = always wait the window.
 * --rt <prio>: run as SCHED_FIFO <prio> (reset on fork: action.sh and the like run normally).
 * Idle freeze (host IDLE_FREEZE): the host freezes the Android container after a while with no touch
 *   and no screen change, and leaves the file --idle-mark. On the next touch-down, before the frame is forwarded, this
 *   program writes THAWED to --idle-freezer (the container's freezer.state), wakes the container's network helper
 *   (SIGCONT to the pid in --slirp-pid) and removes the mark: Android's input reader then reads the queued touch as usual.
 *   --touch-stamp FILE gets its modification time set on every touch-down (the host's "last input" clock).
 *
 * Stuck contacts: Android must never keep a contact down that the panel no longer has. Every frame
 *   read from a protocol-B panel names its slot (ABS_MT_SLOT is added when the driver left it out), so frames that a
 *   gesture swallowed can no longer leave Android's slot pointer somewhere else. Whenever a gesture takes a touch back,
 *   every contact Android was given is lifted (by what was sent to the virtual touch screen, not by the panel's state).
 *   After every frame: in a mode that holds or swallows the touch Android must have no contact, otherwise only contacts
 *   the panel still has. A tracking id that changes without a lift is sent to Android as a lift + a new contact.
 *   Watchdog (--stuck-ms, default 2000, 0 = off): no panel event for that long while a contact is down -> ask the kernel
 *   (EVIOCGMTSLOTS) which slots really hold a finger and lift the others. "reset [why]" on the --inject FIFO lifts
 *   everything in Android (the host sends it around freezing / thawing the container); the rest of a touch that is
 *   still down then goes nowhere.
 * Pen as finger (--pen DEV = KFB_STYLUS, the Scribe / KS3 / KSC wacom / EMR digitizer, R7, #269 #286): the host binds
 *   the raw pen device into Android and veradroid-epd draws its direct ink from it (no grab), but most readers (WeRead)
 *   ignore stylus events, so the pen did nothing there. G_PEN=1 in --gconf (default 0): this program grabs the pen
 *   (EVIOCGRAB: Android's raw pen and the direct ink no longer see it) and turns the pen tip into a one-finger touch on
 *   the virtual touch screen, so every app can be tapped / scrolled / underlined with it (no pressure, no hover).
 *   G_PEN=0: the pen device is only read, never grabbed, nothing is sent -- exactly as before. The switch is live (the
 *   grab follows every gconf change); SIGUSR1 / SIGUSR2 release / take the pen with the touch screen.
 *   - G_PEN_RAW_APPS=pkg,pkg: while one of these apps is in front (--fg, checked when a pen stroke starts) the pen is let
 *     go: Android gets the raw pen with pressure and the direct ink works (drawing / note apps).
 *   - position: the pen's ABS_X / ABS_Y range is scaled onto the touch screen's range and then goes through the same
 *     clamp / rotation as a finger at that spot. G_PEN_XFORM=swap,flipx,flipy (any of them, or none) fixes a digitizer
 *     whose axes do not match the panel; every pen touch-down is logged with its raw and mapped position to calibrate it.
 *   - palm rejection: while the pen is in range (BTN_TOOL_PEN / BTN_TOOL_RUBBER) or touching, finger touches are dropped
 *     (contacts Android already has are cancelled off-screen; fingers still resting stay swallowed until they lift). A
 *     pen that says it is in range but sends nothing for PEN_IDLE_MS gives the screen back to the fingers.
 *   - the pen contact is slot 0 of the virtual touch screen, written through uout like everything else (so the
 *     stuck-contact bookkeeping knows it); no global gestures with the pen (drawing near an edge must not go back). The
 *     stuck-contact watchdog leaves it alone while the pen holds the screen.
 *   - touch lock (TLOCKF, --tlock): a pen touch-down while the lock file exists is swallowed to its lift, like a finger.
 *   - like a finger touch-down: idle thaw, CPU boost, the display bridge's TOUCH hint, the host's last-input clock.
 *   - drawing (G_PEN_FAST, default 1): once the pen has moved PEN_WRITE_PX the bridge gets SCROLL 1 and SCROLL 0 at the
 *     lift, as for a dragging finger, so an app's own strokes come out with the fast waveform (#660).
 *   - side button (BTN_STYLUS / BTN_STYLUS2), only while the pen is ours: G_PEN_BTN=back (default) | pagedown | pageup |
 *     voldown | volup | none (a key, so it works under the touch lock like the page keys).
 * Tap zones (per app, #414-#416 "点击翻页区域不能调节"; default off): G_TZ25_APPS / G_TZ33_APPS=pkg,pkg in --gconf (the host
 *   builds them from the per-app profiles, appprof.sh TAPZONE): while one of these apps is in front (--fg), a short single
 *   tap in the left / right 25 % / 33 % of the logical width (so it follows the rotation) becomes a page-turn key, right =
 *   next page, left = previous; the tap itself never reaches the app. G_TZ_SWAP_APPS: left / right swapped for these apps.
 *   G_TZ_VOL_APPS: volume keys (KEY_VOLUMEDOWN / UP) instead of KEY_PAGEDOWN / UP. A touch in a zone is held (mode TZ) until
 *   it is decided: lifted within G_TZ_MS (default 350) having moved at most tz_slop() -> the key; moved further, held
 *   longer, or a second finger -> Android gets it exactly as without tap zones (held press as one touch-down, then
 *   PASS / TWO; long presses, drags, corners and pinches work as before). The top / bottom edge strips keep their
 *   gestures; the middle of the screen is never touched (except G_TZFULL_APPS below), nor the top 12 % / bottom 10 % (toolbars), nor anything while
 *   <dir of --fg>/home/tzoff exists (the launcher's / MiniStub's own panel or PIN pad is over the app). "-" in a list =
 *   nothing in --fg (Mini). Without these keys nothing here runs (no --fg read).
 *   G_TZFULL_APPS (R55, #442 "全屏左手翻页"): the whole band is a zone -- a short tap anywhere is the next page, only a
 *   narrow strip (TZ_FULL_PCT = 15 % of the logical width) on the left is the previous page; with G_TZ_SWAP_APPS the
 *   strip moves to the right (it stays "previous"). Takes precedence over the 25 / 33 % lists for that app.
 * Tap log (S19, #440): the last 64 touches, one fixed-size line each, in <dir of the log file>/input-taps.txt (see tl_end).
 * Usage: veradroid-input <touch-event-dev> <log-file> <action-script> [--gconf FILE] [--fg FILE] [--w 1272] [--h 1696] [--edge 60] [--window 50]
 *                        [--corner 160] [--corner-ms 2000] [--edge-hold 60] [--edge-swipe 80] [--edge-back 0|1] [--no-gestures]
 *                        [--rotate 0|90|180|270] [--proto b|a|st] [--pen DEV]
 * Build (armhf, static): arm-linux-gnueabihf-gcc -O2 -static vinput.c -o veradroid-input
 */
#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <linux/input.h>
#include <linux/uinput.h>
#include <poll.h>
#include <sched.h>
#include <signal.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <sys/wait.h>
#include <time.h>
#include <unistd.h>

#define MAXSLOT 64   /* cyttsp4 (PW2/PW3/Voyage/Oasis 1) has max_tchs+1 slots, typically 11; ilitek 10; fts_ts 2; pt_mt (KT5 / KT6) 32.
                        It was 16: a pt_mt contact in slot 16..31 was invisible to the gestures and to the stuck-contact
                        bookkeeping */
#define ASLOTS 16    /* slots of the virtual touch screen for protocol A / single-touch sources */
#define MAXEV 512

static int W = 1272, H = 1696, EDGE = 60, EDGE_TOP = -1, TOUCH_DEBUG = 0, WINDOW_MS = 80, CORNER = 160, CORNER_MS = 2000, GESTURES = 1, EDGE_BACK = 1;
static const char *LOGF = "/dev/null", *ACT = "", *FLAGF = NULL, *INJECT = NULL, *GCONF = NULL, *FGF = NULL;
/* per-gesture switches (--gconf) */
enum { TWO_SLIDE_OFF = 0, TWO_SLIDE_BOTH = 1, TWO_SLIDE_LIGHT = 2, TWO_SLIDE_WARMTH = 3 };
static int G_EDGE_BACK = 1, G_EDGE_PANEL = 1, G_TWO_TAP = 1, G_TWO_LONG = 1, G_TWO_BACK = 1, G_TWO_SLIDE = TWO_SLIDE_BOTH, G_HINT = 1, G_DIAG_SHOT = 1;
static int two_slide_parse(const char *v)
{
    if (!v || !strcmp(v, "0") || !strcmp(v, "off") || !strcmp(v, "none")) return TWO_SLIDE_OFF;
    if (!strcmp(v, "light") || !strcmp(v, "2")) return TWO_SLIDE_LIGHT;
    if (!strcmp(v, "warmth") || !strcmp(v, "3")) return TWO_SLIDE_WARMTH;
    return TWO_SLIDE_BOTH;
}
static char G_SCROLL_APPS[1024] = "";   /* G_SCROLL_APPS: in these apps a page-turn key scrolls one screen (page_scroll) */
static char G_TAP_APPS[1024] = "";      /* G_TAP_APPS: in these apps a page-turn key taps the right / left side of the screen (page_tap) */
/* tap zones (see the header): apps with 25 % / 33 % side zones, apps with left / right swapped, apps that get volume keys */
static char G_TZ25_APPS[1024] = "", G_TZ33_APPS[1024] = "", G_TZ_SWAP_APPS[1024] = "", G_TZ_VOL_APPS[1024] = "";
/* R55（#442）：全屏点按翻页的应用：左侧 TZ_FULL_PCT 的窄边 = 上一页，其余（顶 / 底工具栏带之间）都是下一页 */
static char G_TZFULL_APPS[1024] = "";
#define TZ_FULL_PCT 15
static int G_TZ_MS = 350;
static int G_TAP = 1, G_TAP_KEY = KEY_VOLUMEDOWN;   /* bezel double tap (gesture_tap) -> this key, see the header */
static int tapfd = -1;
static const char *PTDEV = NULL;
static int host_frozen = 0;   /* 1 from "reset freeze" to "reset thaw": page keys only wake the Kindle */
static int ptfd = -1, PT_MAP_CLI = 0, PT_SWAP_CLI = 0, PT_MAP = 0, PT_SWAP = 0;   /* --ptkeys / --ptmap (0=volume,1=page,2=dpad) / --ptswap */
static long long pt_last_ms[256];
static unsigned char pt_down[256];
static int pt_fsr;   /* 翻页键是 Voyage 的 fsr_keypad 压感键 */
static long long pt_fsr_ms;   /* 上一次压感键翻页的时间：之后一小会儿屏幕上新来的触摸是用力按边框压出来的，不是手指点的（#319 #320） */
static unsigned long n_fsr_swallow;
static int ptmap_parse(const char *s) { return !s ? 0 : !strcmp(s, "page") ? 1 : !strcmp(s, "dpad") ? 2 : 0; }
static const char *ACCELDEV = NULL;
static int ACCEL_LEGACY = 0, accelfd = -1, G_AUTO_ROTATE = 0;
static int accel_pending_rot = -1;
static long long accel_due_ms = 0;
#define ACCEL_DEBOUNCE_MS 700
static long long last_poke = 0;   /* CLOCK_MONOTONIC ms of the last powerd poke (shared by touch and bezel tap) */
static int BOOST_MS = 150, BOOST_KHZ = 0, SCROLL_PX = 20, PASS_PX = 12;
static int TAP_PX = 28;       /* gconf TAP_PX: tap dead zone (px on a 1272 px wide panel, scaled), see dz_forward; 0 = off */
static int HELD_REPLAY = 0;   /* gconf HELD_REPLAY=1: held frames replayed as read (before 1.04 / 1.12), see flush_held */
static int RT_PRIO = 0, RT_GCONF = -1, started = 0;   /* --rt, gconf RT= (overrides it while present) */
static void set_rt(int prio, const char *who);   /* touch boost / scroll hints, see the header */
static const char *TAPDEV = NULL;
/* pen as finger (see the header) */
static int G_PEN = 0, G_PEN_FAST = 1, G_PEN_BTN = KEY_BACK, G_PEN_XFORM = 0;   /* G_PEN_BTN 0 = none; XFORM bits below */
static char G_PEN_RAW_APPS[512] = "";   /* apps that get the raw pen (see the header) */
static int pen_raw_fg = 0;              /* one of them was in front when the last pen stroke started */
static void pen_apply(void);
#define PX_SWAP 1
#define PX_FLIPX 2
#define PX_FLIPY 4
#define PEN_IDLE_MS 1500
static const char *PENDEV = NULL;
static int penfd = -1, pen_grabbed = 0, pen_owns = 0, pen_down = 0, pen_locked = 0;
static int G_EDGE_SENS = 1;            /* edge swipe sensitivity: 0 low, 1 standard, 2 high (scales the strip width and the swipe distance) */
static int EDGE_SWIPE;                 /* defined with its default further down */
static int EDGE_BASE = -1, EDGE_TOP_BASE = -1, EDGE_SWIPE_BASE = -1;   /* command-line values, captured at startup */
static char G_BACK_EXCLUDE[512] = "";
static char G_CORNERS[24] = "all";   /* corners whose long press is a gesture ("tl,bl", "" = none, "all"); others stay Android's */
/* bottom edge in thirds (see the header): G_EB[0..2] = left / middle / right swipe up, G_EB[3] = swipe up and hold */
static int G_EDGE_THIRDS = 0, G_EB_HOLD_MS = 500;
static char G_EB[4][24] = { "appopt", "home", "back", "switch" };
static const char *const EB_KEY[4] = { "G_EB_L", "G_EB_M", "G_EB_R", "G_EB_HOLD" };
static const char *const EB_DEF[4] = { "appopt", "home", "back", "switch" };
/* rotation (see the header): ROT_ON = --rotate was given at all; PW/PH = panel size in pixels; W/H become the logical size */
static int ROT = 0, ROT_ON = 0, PW = 0, PH = 0, VW = 0;   /* FLAGF exists -> gestures are off (only bottom-edge back stays) */
static volatile sig_atomic_t quit = 0, want_release = 0, want_grab = 0;
static int paused = 0;
static int hw_slot = 0;          /* protocol B: the slot the panel's next events refer to (it only sends ABS_MT_SLOT on change) */
static long long last_hw_ms = 0;      /* last event read from the panel */
static int STUCK_MS = 2000;      /* --stuck-ms: the watchdog, see the header */
static unsigned long n_released = 0, n_tidchg = 0, n_wd = 0, n_reset = 0;
static int src_btn_touch = 0;
static int tfd = -1, ufd = -1, kfd = -1;
enum { PROTO_B, PROTO_A, PROTO_ST };
static int src_proto = PROTO_B, proto_forced = -1;

static void on_sig(int s) { (void)s; quit = 1; }
static void on_usr1(int s) { (void)s; want_release = 1; }   /* give the touch screen back to the Kindle */
static void on_usr2(int s) { (void)s; want_grab = 1; }      /* take it again */
static long long now_ms(void) { struct timespec ts; clock_gettime(CLOCK_MONOTONIC, &ts); return (long long)ts.tv_sec * 1000LL + ts.tv_nsec / 1000000LL; }

static void logf_(const char *fmt, ...)
{
    FILE *f = fopen(LOGF, "a");
    if (!f) return;
    va_list ap; va_start(ap, fmt);
    fprintf(f, "[%lld] ", now_ms());
    vfprintf(f, fmt, ap);
    fputc('\n', f);
    va_end(ap); fclose(f);
}

static void sensor_sync(void);
/* a package list value (G_TZ*_APPS): letters, digits, "._" and commas only, like G_SCROLL_APPS, plus "-" (no package in
   --fg, see tz_check); "none" / bad = empty */
static void pkglist_set(char *dst, size_t sz, const char *v)
{
    int okv = strlen(v) < sz;
    for (const char *c = v; *c; c++) if (!((*c >= 'a' && *c <= 'z') || (*c >= 'A' && *c <= 'Z') || (*c >= '0' && *c <= '9') || *c == '.' || *c == '_' || *c == ',' || *c == '-')) okv = 0;
    if (okv && strcmp(v, "none")) snprintf(dst, sz, "%s", v); else dst[0] = 0;
}
static long long gconf_sig = -2;   /* long long: on 32-bit ARM tv_sec*1000 overflowed long -> looked like a stat failure -> file never parsed */
static void gconf_load(void)
{
    if (!GCONF) return;
    struct stat st;
    int ok = stat(GCONF, &st) == 0;
    long long sig = !ok ? -1 : ((long long)st.st_mtim.tv_sec * 1000 + st.st_mtim.tv_nsec / 1000000 + (long long)st.st_size * 7919) ^ ((long long)st.st_ino * 1315423911LL);
    if (sig == gconf_sig) return;
    gconf_sig = sig;
    G_EDGE_BACK = G_EDGE_PANEL = G_TWO_TAP = G_TWO_LONG = G_TWO_BACK = G_TWO_SLIDE = G_HINT = G_DIAG_SHOT = 1; G_BACK_EXCLUDE[0] = 0; G_EDGE_SENS = 1; G_SCROLL_APPS[0] = 0; G_TAP_APPS[0] = 0;
    G_TZ25_APPS[0] = G_TZ33_APPS[0] = G_TZ_SWAP_APPS[0] = G_TZ_VOL_APPS[0] = G_TZFULL_APPS[0] = 0; G_TZ_MS = 350;
    G_TAP = 1; G_TAP_KEY = KEY_VOLUMEDOWN; G_PEN = 0; G_PEN_FAST = 1; G_PEN_BTN = KEY_BACK; G_PEN_XFORM = 0; G_PEN_RAW_APPS[0] = 0; snprintf(G_CORNERS, sizeof(G_CORNERS), "all");
    PT_MAP = PT_MAP_CLI; PT_SWAP = PT_SWAP_CLI;
    G_AUTO_ROTATE = (ACCELDEV && ACCELDEV[0]) ? 1 : 0;
    BOOST_MS = 150; BOOST_KHZ = 0; SCROLL_PX = 20; PASS_PX = 12; RT_GCONF = -1; HELD_REPLAY = 0; TAP_PX = 28;
    G_EDGE_THIRDS = 0; G_EB_HOLD_MS = 500;
    for (int i = 0; i < 4; i++) snprintf(G_EB[i], sizeof(G_EB[i]), "%s", EB_DEF[i]);
    FILE *f = !ok ? NULL : fopen(GCONF, "r");
    if (f) {
        char line[600];
        while (fgets(line, sizeof(line), f)) {
            char *eq = strchr(line, '='); if (!eq) continue;
            *eq = 0; char *v = eq + 1; v[strcspn(v, "\r\n")] = 0;
            int b = atoi(v) != 0;
            if (!strcmp(line, "G_EDGE_BACK")) G_EDGE_BACK = b;
            else if (!strcmp(line, "G_EDGE_PANEL")) G_EDGE_PANEL = b;
            else if (!strcmp(line, "G_TWO_TAP")) G_TWO_TAP = b;
            else if (!strcmp(line, "G_TWO_LONG")) G_TWO_LONG = b;
            else if (!strcmp(line, "G_TWO_BACK")) G_TWO_BACK = b;
            else if (!strcmp(line, "G_TWO_SLIDE")) G_TWO_SLIDE = two_slide_parse(v);
            else if (!strcmp(line, "G_HINT")) G_HINT = b;
            else if (!strcmp(line, "G_DIAG_SHOT")) G_DIAG_SHOT = b;
            else if (!strcmp(line, "G_TAP")) G_TAP = b;
            else if (!strcmp(line, "G_SCROLL_APPS")) {   /* package names: letters, digits, "._" and commas only */
                int okv = strlen(v) < sizeof(G_SCROLL_APPS);
                for (const char *c = v; *c; c++) if (!((*c >= 'a' && *c <= 'z') || (*c >= 'A' && *c <= 'Z') || (*c >= '0' && *c <= '9') || *c == '.' || *c == '_' || *c == ',')) okv = 0;
                if (okv && strcmp(v, "none")) snprintf(G_SCROLL_APPS, sizeof(G_SCROLL_APPS), "%s", v);
            }
            else if (!strcmp(line, "G_TAP_APPS")) {   /* same rules as G_SCROLL_APPS */
                int okv = strlen(v) < sizeof(G_TAP_APPS);
                for (const char *c = v; *c; c++) if (!((*c >= 'a' && *c <= 'z') || (*c >= 'A' && *c <= 'Z') || (*c >= '0' && *c <= '9') || *c == '.' || *c == '_' || *c == ',')) okv = 0;
                if (okv && strcmp(v, "none")) snprintf(G_TAP_APPS, sizeof(G_TAP_APPS), "%s", v);
            }
            else if (!strcmp(line, "G_TZ25_APPS")) pkglist_set(G_TZ25_APPS, sizeof(G_TZ25_APPS), v);
            else if (!strcmp(line, "G_TZ33_APPS")) pkglist_set(G_TZ33_APPS, sizeof(G_TZ33_APPS), v);
            else if (!strcmp(line, "G_TZFULL_APPS")) pkglist_set(G_TZFULL_APPS, sizeof(G_TZFULL_APPS), v);
            else if (!strcmp(line, "G_TZ_SWAP_APPS")) pkglist_set(G_TZ_SWAP_APPS, sizeof(G_TZ_SWAP_APPS), v);
            else if (!strcmp(line, "G_TZ_VOL_APPS")) pkglist_set(G_TZ_VOL_APPS, sizeof(G_TZ_VOL_APPS), v);
            else if (!strcmp(line, "G_TZ_MS")) { G_TZ_MS = atoi(v); if (G_TZ_MS < 150 || G_TZ_MS > 1000) G_TZ_MS = 350; }
            else if (!strcmp(line, "PT_MAP")) PT_MAP = ptmap_parse(v);
            else if (!strcmp(line, "PT_SWAP")) PT_SWAP = b;
            else if (!strcmp(line, "AUTO_ROTATE")) G_AUTO_ROTATE = b;
            else if (!strcmp(line, "G_EDGE_THIRDS")) G_EDGE_THIRDS = b;
            else if (!strcmp(line, "G_EB_HOLD_MS")) { G_EB_HOLD_MS = atoi(v); if (G_EB_HOLD_MS < 200 || G_EB_HOLD_MS > 3000) G_EB_HOLD_MS = 500; }
            else if (!strncmp(line, "G_EB_", 5)) {
                for (int i = 0; i < 4; i++)
                    if (!strcmp(line, EB_KEY[i])) {   /* an action name: plain characters only (action.sh checks it again) */
                        int okv = v[0] != 0 && strlen(v) < sizeof(G_EB[i]);
                        for (const char *c = v; *c; c++) if (!((*c >= 'a' && *c <= 'z') || (*c >= 'A' && *c <= 'Z') || (*c >= '0' && *c <= '9') || *c == '.' || *c == '_')) okv = 0;
                        if (okv) snprintf(G_EB[i], sizeof(G_EB[i]), "%.23s", v);
                    }
            }
            else if (!strcmp(line, "BOOST_MS")) { BOOST_MS = atoi(v); if (BOOST_MS < 0 || BOOST_MS > 2000) BOOST_MS = 150; }
            else if (!strcmp(line, "BOOST_KHZ")) { BOOST_KHZ = atoi(v); if (BOOST_KHZ < 0) BOOST_KHZ = 0; }
            else if (!strcmp(line, "RT")) { int r = atoi(v); if (r >= 0 && r <= 20) RT_GCONF = r; }
            else if (!strcmp(line, "PASS_PX")) { PASS_PX = atoi(v); if (PASS_PX < 0 || PASS_PX > 400) PASS_PX = 12; }
            else if (!strcmp(line, "HELD_REPLAY")) HELD_REPLAY = b;
            else if (!strcmp(line, "TAP_PX")) { TAP_PX = atoi(v); if (TAP_PX < 0 || TAP_PX > 200) TAP_PX = 28; }
            else if (!strcmp(line, "SCROLL_PX")) { SCROLL_PX = atoi(v); if (SCROLL_PX < 0 || SCROLL_PX > 400) SCROLL_PX = 20; }
            else if (!strcmp(line, "G_TAP_KEY")) {
                if (!strcmp(v, "pageup")) G_TAP_KEY = KEY_PAGEUP;
                else if (!strcmp(v, "pagedown")) G_TAP_KEY = KEY_PAGEDOWN;
                else if (!strcmp(v, "volup")) G_TAP_KEY = KEY_VOLUMEUP;
                else G_TAP_KEY = KEY_VOLUMEDOWN;
            }
            else if (!strcmp(line, "G_PEN")) G_PEN = b;
            else if (!strcmp(line, "G_PEN_FAST")) G_PEN_FAST = b;
            else if (!strcmp(line, "G_PEN_BTN")) {
                G_PEN_BTN = !strcmp(v, "none") ? 0 : !strcmp(v, "pagedown") ? KEY_PAGEDOWN : !strcmp(v, "pageup") ? KEY_PAGEUP
                          : !strcmp(v, "voldown") ? KEY_VOLUMEDOWN : !strcmp(v, "volup") ? KEY_VOLUMEUP : KEY_BACK;
            }
            else if (!strcmp(line, "G_PEN_RAW_APPS")) snprintf(G_PEN_RAW_APPS, sizeof(G_PEN_RAW_APPS), "%s", strcmp(v, "none") ? v : "");
            else if (!strcmp(line, "G_PEN_XFORM"))
                G_PEN_XFORM = (strstr(v, "swap") ? PX_SWAP : 0) | (strstr(v, "flipx") ? PX_FLIPX : 0) | (strstr(v, "flipy") ? PX_FLIPY : 0);
            else if (!strcmp(line, "G_EDGE_SENS")) { G_EDGE_SENS = atoi(v); if (G_EDGE_SENS < 0 || G_EDGE_SENS > 2) G_EDGE_SENS = 1; }
            else if (!strcmp(line, "G_CORNERS")) snprintf(G_CORNERS, sizeof(G_CORNERS), "%s", strcmp(v, "none") ? v : "");
            else if (!strcmp(line, "G_BACK_EXCLUDE")) { snprintf(G_BACK_EXCLUDE, sizeof(G_BACK_EXCLUDE), "%s", strcmp(v, "none") ? v : ""); }
            else if (!strcmp(line, "ROTATE")) {
                /* live only within the same logical size: the virtual touch screen's ranges are fixed at start */
                int r = atoi(v);
                if ((r == 0 || r == 90 || r == 180 || r == 270) && (r % 180) == (ROT % 180) && r != ROT) {
                    logf_("rotate %d -> %d", ROT, r);
                    ROT = r;
                }
            }
        }
        fclose(f);
    }
    if (started) { set_rt(RT_GCONF >= 0 ? RT_GCONF : RT_PRIO, "veradroid-input"); sensor_sync(); pen_apply(); }   /* gconf RT= & sensor toggles switch live */
    if (EDGE_BASE > 0) {   /* low: narrower strip, longer swipe; high: wider strip, shorter swipe */
        static const int strip_pct[3] = { 67, 100, 140 }, swipe_pct[3] = { 150, 100, 60 };
        EDGE = EDGE_BASE * strip_pct[G_EDGE_SENS] / 100;
        EDGE_TOP = EDGE_TOP_BASE * strip_pct[G_EDGE_SENS] / 100;
        EDGE_SWIPE = EDGE_SWIPE_BASE * swipe_pct[G_EDGE_SENS] / 100;
    }
    logf_("gconf: edge_sens=%d (strip %d/%d px, swipe %d px) boost=%dms/%dkHz scroll_px=%d pass_px=%d", G_EDGE_SENS, EDGE, EDGE_TOP, EDGE_SWIPE, BOOST_MS, BOOST_KHZ, SCROLL_PX, PASS_PX);
    logf_("gconf: edge_back=%d edge_panel=%d two_tap=%d two_long=%d two_back=%d two_slide=%d exclude=%s",
          G_EDGE_BACK, G_EDGE_PANEL, G_TWO_TAP, G_TWO_LONG, G_TWO_BACK, G_TWO_SLIDE, G_BACK_EXCLUDE[0] ? G_BACK_EXCLUDE : "-");
    if (PENDEV) logf_("gconf: pen=%d pen_btn=%d pen_xform=%d raw_apps=%s", G_PEN, G_PEN_BTN, G_PEN_XFORM, G_PEN_RAW_APPS[0] ? G_PEN_RAW_APPS : "-");
    if (G_TZ25_APPS[0] || G_TZ33_APPS[0] || G_TZFULL_APPS[0])
        logf_("gconf: tap zones 25%%=%s 33%%=%s full=%s swap=%s vol=%s (%d ms)", G_TZ25_APPS[0] ? G_TZ25_APPS : "-", G_TZ33_APPS[0] ? G_TZ33_APPS : "-",
              G_TZFULL_APPS[0] ? G_TZFULL_APPS : "-", G_TZ_SWAP_APPS[0] ? G_TZ_SWAP_APPS : "-", G_TZ_VOL_APPS[0] ? G_TZ_VOL_APPS : "-", G_TZ_MS);
    if (G_EDGE_THIRDS) logf_("gconf: bottom edge thirds: left=%s middle=%s right=%s hold=%s (%d ms)", G_EB[0], G_EB[1], G_EB[2], G_EB[3], G_EB_HOLD_MS);
}
/* is the foreground app (VeraHome writes it to --fg) in this comma-separated list? */
static int fg_in(const char *list)
{
    if (!FGF || !list || !list[0]) return 0;
    char pkg[256] = "";
    FILE *f = fopen(FGF, "r");
    if (!f) return 0;
    if (!fgets(pkg, sizeof(pkg), f)) pkg[0] = 0;
    fclose(f);
    pkg[strcspn(pkg, "\r\n /")] = 0;
    if (!pkg[0]) return 0;
    size_t l = strlen(pkg);
    for (const char *p = list; (p = strstr(p, pkg)) != NULL; p += l) {
        int start_ok = p == list || p[-1] == ',';
        int end_ok = p[l] == 0 || p[l] == ',';
        if (start_ok && end_ok) return 1;
    }
    return 0;
}
static int back_excluded(void) { return fg_in(G_BACK_EXCLUDE); }
static int two_any(void) { return G_TWO_TAP || G_TWO_LONG || G_TWO_BACK || G_TWO_SLIDE; }

/* ---- what Android has been told (every write to the virtual touch screen goes through uout) ----
   BTN_TOUCH on the virtual device follows the fingers we forwarded, not the panel's own BTN_TOUCH: Android's multitouch
   reader treats a contact while BTN_TOUCH is 0 as hovering (ACTION_HOVER_*, no tap). The PW5 goodix driver releases every
   finger when the Kindle locks the panel for the screensaver; when a finger was down at that moment (tapping "sleep" on
   the home screen, a thumb resting on the glass) its first contact after the wake comes without BTN_TOUCH 1 (pw5-5192
   emulator, real goodix driver), so the first tap after waking reached Android as a hover and did nothing. */
static int out_slot = 0, out_btn = 0;
static unsigned char out_act[MAXSLOT];
static int out_tid[MAXSLOT];
static unsigned long btn_fixes = 0;
/* ABS_MT_PRESSURE the same way: when the virtual device has a pressure axis (copied from panels that report one: PW4,
   Oasis 2/3, ...), Android also counts a contact whose pressure is 0 as hovering. Our own contacts (veradroid-input's
   test / inject path, contacts converted from drivers that leave pressure out of the first frame) carried none, so on the
   legacy emulators every injected tap reached Android as HOVER_MOVE / HOVER_EXIT. Every new contact whose frame has no
   pressure of its own gets one. It alternates between two values: the kernel drops an ABS value equal to the one it
   already has, and Android clears its slots whenever it (re)opens the device (Android restart), so a repeated value
   would never reach it. */
/* S19（#440 KT6 微信读书偶尔往回翻）：当前这次触摸的轨迹，抬手时写进点按记录（tl_end，见下面 tl_* 的说明）。
   这里只放状态：uout 要记 Android 看到的位置，所以定义在 uout 前面 */
static struct {
    int on, slot, sx, sy, x, y, maxd, nfr, fingers, pmin, pmax, p0, mjmax, tz;
    int oslot, ox0, oy0, ox, oy, odn, ohover;   /* Android（虚拟触摸屏）看到的：第一个按下的 slot、起点、终点、按下次数、压力 0（悬停）次数 */
    long long t0;
    unsigned long dz0, dzl0, rp0, pf0;
    char act[24];
} tl;
static int out_pres_max = 0;          /* > 0: the virtual device has ABS_MT_PRESSURE (0..out_pres_max) */
static int out_pres[MAXSLOT];
static unsigned char out_new[MAXSLOT], out_pset[MAXSLOT];   /* this frame: slot got a new tracking id / its own pressure */
static unsigned long pres_fixes = 0;
static void uraw(int type, int code, int value)
{
    struct input_event e;
    memset(&e, 0, sizeof(e));
    e.type = type; e.code = code; e.value = value;
    if (write(ufd, &e, sizeof(e)) < 0) { /* device gone */ }
}
static void uout(const struct input_event *e)
{
    if (e->type == EV_ABS && e->code == ABS_MT_SLOT) {
        if (e->value == out_slot) return;    /* the kernel drops it as well: Android's slot pointer is already there */
        out_slot = e->value;
    }
    else if (e->type == EV_ABS && e->code == ABS_MT_TRACKING_ID) {
        if (out_slot >= 0 && out_slot < MAXSLOT) {
            if (e->value >= 0 && out_act[out_slot] && out_tid[out_slot] != e->value) {
                /* a new tracking id in a slot Android still has down (the lift was lost or swallowed, or the panel
                   reused the slot within one frame): Android gets the lift first, as a frame of its own */
                struct input_event r = *e; r.value = -1; uout(&r);
                r.type = EV_SYN; r.code = SYN_REPORT; r.value = 0; uout(&r);
                if (++n_tidchg <= 10) logf_("slot %d: tracking id %d -> %d without a lift, lifted it in Android first", out_slot, out_tid[out_slot], e->value);
            }
            out_act[out_slot] = e->value >= 0; out_tid[out_slot] = e->value; if (e->value >= 0) out_new[out_slot] = 1;
            if (tl.on && e->value >= 0) {
                if (tl.oslot < 0) { tl.oslot = out_slot; tl.ox0 = tl.oy0 = -1; }
                if (out_slot == tl.oslot) tl.odn++;
            }
        }
    }
    else if (tl.on && e->type == EV_ABS && out_slot == tl.oslot && (e->code == ABS_MT_POSITION_X || e->code == ABS_MT_POSITION_Y)) {
        if (e->code == ABS_MT_POSITION_X) { tl.ox = e->value; if (tl.ox0 < 0) tl.ox0 = e->value; }
        else { tl.oy = e->value; if (tl.oy0 < 0) tl.oy0 = e->value; }
    }
    else if (e->type == EV_KEY && e->code == BTN_TOUCH) out_btn = e->value != 0;
    else if (e->type == EV_ABS && e->code == ABS_MT_PRESSURE) {
        if (out_slot >= 0 && out_slot < MAXSLOT) { out_pres[out_slot] = e->value; out_pset[out_slot] = 1; }
        if (tl.on && out_slot == tl.oslot && e->value <= 0 && out_slot >= 0 && out_slot < MAXSLOT && out_act[out_slot]) tl.ohover++;   /* Android 把它当悬停（抬手） */
    }
    else if (e->type == EV_SYN && e->code == SYN_REPORT) {
        int any = 0, fixed = 0;
        for (int i = 0; i < MAXSLOT; i++) any |= out_act[i];
        if (out_pres_max > 0) {
            for (int i = 0; i < MAXSLOT; i++) {
                if (out_act[i] && !out_pset[i] && (out_new[i] || out_pres[i] <= 0)) {
                    int a = out_pres_max > 1 ? out_pres_max / 2 : 1, b = a > 1 ? a - 1 : a + 1;
                    int v = out_pres[i] == a ? b : a;
                    uraw(EV_ABS, ABS_MT_SLOT, i); uraw(EV_ABS, ABS_MT_PRESSURE, v); out_pres[i] = v; fixed = 1;
                    if (++pres_fixes <= 5) logf_("pressure: new contact in slot %d came without pressure, sent %d with the frame", i, v);
                }
                out_new[i] = 0; out_pset[i] = 0;
            }
            if (fixed) uraw(EV_ABS, ABS_MT_SLOT, out_slot);
        }
        if (any != out_btn) {
            uraw(EV_KEY, BTN_TOUCH, any); out_btn = any;
            if (++btn_fixes <= 20 && src_btn_touch) logf_("btn_touch: panel %s, sent BTN_TOUCH %d with the frame", any ? "left it out on a new contact" : "kept it down with no contact", any);
        }
    }
    if (write(ufd, e, sizeof(*e)) < 0) { /* device gone */ }
}
static void emit(int fd, int type, int code, int value)
{
    struct input_event e;
    memset(&e, 0, sizeof(e));
    e.type = type; e.code = code; e.value = value;
    if (fd == ufd) { uout(&e); return; }
    if (write(fd, &e, sizeof(e)) < 0) { /* device gone */ }
}

static void touch_ts_bump(void);
static void key_tap(int code)
{
    if (tl.on && !tl.act[0]) snprintf(tl.act, sizeof(tl.act), "key%d", code);
    touch_ts_bump();
    emit(kfd, EV_KEY, code, 1); emit(kfd, EV_SYN, SYN_REPORT, 0);
    emit(kfd, EV_KEY, code, 0); emit(kfd, EV_SYN, SYN_REPORT, 0);
}

static void action(const char *name, const char *arg)
{
    if (tl.on && !tl.act[0] && strcmp(name, "poke") && strcmp(name, "hint")) snprintf(tl.act, sizeof(tl.act), "%s%s%s", name, arg && arg[0] ? ":" : "", arg ? arg : "");
    logf_("action %s %s", name, arg ? arg : "");
    if (!ACT[0]) return;
    pid_t p = fork();
    if (p == 0) {
        setsid();
        execlp("sh", "sh", ACT, name, arg ? arg : "", (char *)NULL);
        _exit(127);
    }
    /* children are reaped by SIGCHLD ignore */
}

/* back gesture: the key for Android, and "hint back" so the host shows its on-screen badge (action.sh, GESTURE_HINT) */
static void back_key(void)
{
    key_tap(KEY_BACK);
    if (G_HINT) action("hint", "back");
}

/* ---- touch state ---- */
struct slot { int active; int x, y; int rx, ry; int sx, sy; long long t0, tl; };   /* x/y/sx/sy: logical pixels; rx/ry: uinput raw coords; tl: last event */
static struct slot sl[MAXSLOT];
static int cur_slot = 0, slot_ign = 0;   /* slot_ign: the driver is talking about a slot >= MAXSLOT */

static int count_active(void) { int n = 0; for (int i = 0; i < MAXSLOT; i++) n += sl[i].active; return n; }

/* ---- resync with the kernel after lost events ----
   The evdev buffer of a 3.0 kernel holds 64 events (a few frames of a multitouch panel). When the reader is starved
   (single-core A9, an app starting / GC / dexopt), the kernel throws the oldest events away and sends SYN_DROPPED. A lost
   ABS_MT_TRACKING_ID -1 left a slot "active" here for good: every later tap then looked like a second finger (TWO: never
   forwarded), so Android saw no touches while the host gestures still worked (Voyage report, 2026-11-16).
   Fix: after SYN_DROPPED, and whenever a new finger lands while another one is believed down, ask the kernel which slots
   really hold a finger (EVIOCGMTSLOTS) and lift the ones it does not know, here and in Android. */
#ifndef EVIOCGMTSLOTS
#define EVIOCGMTSLOTS(len) _IOC(_IOC_READ, 'E', 0x0a, len)
#endif
static unsigned long resync_lifts = 0, drops = 0;
#define STALE_MS 3000
#ifndef SCHED_RESET_ON_FORK
#define SCHED_RESET_ON_FORK 0x40000000
#endif

/* --rt <prio>: SCHED_FIFO at this priority (1..20), SCHED_RESET_ON_FORK so the programs we start do not inherit it.
   On two cores the app drawing a scroll keeps both busy and this program waited 4-12 ms per frame in the run queue
  . Failure (no CAP_SYS_NICE, RT budget 0) is only logged. 0 = back to normal scheduling. */
static void set_rt(int prio, const char *who)
{
    static int cur = 0;           /* 0 = normal scheduling; a later call with 0 goes back to it */
    if (prio < 0) prio = 0;
    if (prio > 20) prio = 20;
    if (prio == cur) return;
    struct sched_param sp = { .sched_priority = prio };
    if (sched_setscheduler(0, (prio ? SCHED_FIFO : SCHED_OTHER) | SCHED_RESET_ON_FORK, &sp) < 0) { fprintf(stderr, "%s: SCHED_FIFO %d: %s\n", who, prio, strerror(errno)); return; }
    cur = prio;
    fprintf(stderr, "%s: %s %d\n", who, prio ? "SCHED_FIFO" : "SCHED_OTHER", prio);
}

static void handle_frame(struct input_event *fr, int n);
/* after_drop: 1 = after SYN_DROPPED, 0 = a new finger lands over one believed down, 2 = the watchdog (no events for
   --stuck-ms): only what the kernel says counts, without kernel slot state nothing is lifted (a finger resting still) */
static void resync_slots(int after_drop)
{
    if (src_proto != PROTO_B || tfd < 0) return;
    struct { uint32_t code; int32_t v[MAXSLOT]; } q;
    memset(&q, 0, sizeof(q));
    q.code = ABS_MT_TRACKING_ID;
    if (ioctl(tfd, EVIOCGMTSLOTS(sizeof(q)), &q) < 0) {
        /* no kernel slot state (a driver without input_mt_init_slots): after lost events lift every finger -- a finger
           that is really still down only loses the rest of this touch; while a new finger lands, lift the fingers that
           sent nothing for STALE_MS (a resting finger on these panels still reports small changes) */
        static int warned = 0;
        if (!warned) { warned = 1; logf_("resync: EVIOCGMTSLOTS failed (%s), using the fallback", strerror(errno)); }
        if (after_drop == 2) return;
        long long now = now_ms();
        for (int i = 0; i < MAXSLOT; i++) q.v[i] = (sl[i].active && !after_drop && now - sl[i].tl < STALE_MS) ? 1 : -1;
    }
    if (after_drop == 1) {                  /* the slot the driver's next events refer to (it only sends ABS_MT_SLOT on change) */
        struct input_absinfo ai;
        if (ioctl(tfd, EVIOCGABS(ABS_MT_SLOT), &ai) == 0 && ai.value >= 0 && ai.value < MAXSLOT) cur_slot = hw_slot = ai.value;
    }
    struct input_event fr[2 * MAXSLOT + 4];
    int n = 0, lifted = 0, keep = cur_slot, left = 0;
    memset(fr, 0, sizeof(fr));
#define RS(t, c, v) do { fr[n].type = (t); fr[n].code = (c); fr[n].value = (v); n++; } while (0)
    for (int i = 0; i < MAXSLOT; i++) {
        if (sl[i].active && q.v[i] < 0) { RS(EV_ABS, ABS_MT_SLOT, i); RS(EV_ABS, ABS_MT_TRACKING_ID, -1); lifted++; }
        else if (sl[i].active) left++;
    }
    if (!lifted) return;
    RS(EV_ABS, ABS_MT_SLOT, keep);          /* Android's slot pointer must be where the driver's next events expect it */
    if (src_btn_touch && !left) RS(EV_KEY, BTN_TOUCH, 0);
    RS(EV_SYN, SYN_REPORT, 0);
#undef RS
    struct timespec ts; clock_gettime(CLOCK_MONOTONIC, &ts);
    for (int i = 0; i < n; i++) { fr[i].time.tv_sec = ts.tv_sec; fr[i].time.tv_usec = ts.tv_nsec / 1000; }
    resync_lifts += lifted;
    logf_("resync (%s): %d stuck finger(s) lifted, %d still down", after_drop == 1 ? "events dropped" : after_drop == 2 ? "watchdog" : "new touch", lifted, left);
    handle_frame(fr, n);
    cur_slot = keep;
}
/* does this frame put a finger down while we already think one is down? */
static int new_touch_over_active(const struct input_event *fr, int n)
{
    if (!count_active()) return 0;
    for (int i = 0; i < n; i++) if (fr[i].type == EV_ABS && fr[i].code == ABS_MT_TRACKING_ID && fr[i].value >= 0) return 1;
    return 0;
}

enum mode { IDLE, PENDING, PASS, EDGE_B, EDGE_T, TWO, SWALLOW, EDGE_FWD, EDGE_ARM, TZ };
static enum mode md = IDLE;
static enum mode edge_kind = IDLE;     /* which edge strip (EDGE_B / EDGE_T) an EDGE_FWD touch started in */
static int EDGE_HOLD_MS = 100;         /* how long a touch in the edge strip is held before Android gets it (a back swipe fits inside) */
static int TOP_LATE_MS = 600;         /* #211: a top-strip touch that is still not a pull after this long is a long press */
static int EDGE_SWIPE = 80;            /* vertical distance that turns an edge touch into back / panel */
static struct input_event held[MAXEV];
static int nheld = 0;
static long long t_down = 0;
static int two_sx[2], two_sy[2], two_done = 0;
static int two_i[2] = { 0, 1 };        /* the slots of the two fingers: the first two active ones. fts_ts (PW6) has 2 slots,
                                          but cyttsp4 / ilitek / zforce have up to 10, and after a finger lifts the next one
                                          can land in any free slot, not only 0 and 1 */
static int two_slide_active = 0, two_slide_ay = 0, two_slide_steps = 0;
static long long two_slide_last = 0;
static int two_diag = 0;              /* this two-finger touch is the opposite-corners screenshot */
static void two_begin(void)
{
    two_diag = 0;
    int n = 0;
    for (int i = 0; i < MAXSLOT && n < 2; i++) if (sl[i].active) two_i[n++] = i;
    if (n < 2) { two_i[0] = 0; two_i[1] = 1; }
    for (int k = 0; k < 2; k++) {
        struct slot *s = &sl[two_i[k]];
        two_sx[k] = s->sx >= 0 ? s->sx : s->x; two_sy[k] = s->sy >= 0 ? s->sy : s->y;
    }
    two_slide_active = 0;
    two_slide_ay = (two_sy[0] + two_sy[1]) / 2;
    two_slide_last = 0;
    two_slide_steps = 0;
}
static long long two_t0 = 0;
static int corner_fired = 0;

static unsigned long fwd_count = 0;
static void forward(const struct input_event *e)
{
    fwd_count++;
    uout(e);
}
/* Held frames go to Android as ONE touch-down at the finger's latest position (plus one lift frame when the finger already
   left), not replayed. uinput stamps every event with the time it is written, so a replay squeezed the first 40-60 ms of
   the touch into well under a millisecond: a tap with 3-6 px of finger jitter reached Android as a "move" of thousands of
   px/s, and readers that turn pages on a fling (多看 on KT6, field report 2026-11-21: "next page" went back one or two pages,
   or nothing happened) read the tap as a swipe in whatever direction the jitter went. The movement inside the hold is at
   most PASS_PX (otherwise the touch was released at once) or the edge-hold time, so nothing a gesture needs is lost.
   HELD_REPLAY=1 in --gconf restores the old replay. Falls back to the replay when the held frames are not one clean
   down (+ lift) per slot. */
static unsigned long n_compact = 0, n_replay = 0;
/* Tap dead zone (TAP_PX): after the held touch-down, a single finger's position changes are kept from Android until it
   has moved more than TAP_PX from the touch-down point; then Android gets the current position and everything after it
   as read. A finger that lifts inside the zone is a tap exactly where it went down. 多看's e-ink flip gesture
   (EInkReadingFlipGesture) treats any move of more than 20 px from the touch-down as a swipe: a tap whose contact drifted
   20+ px (the KT6 pt_mt panel reports the landing finger's centre moving as it flattens) became "swipe down" = previous
   page, or, when it came back under 20 px by the lift, nothing at all (the tap was already taken by the swipe). */
static int dz_on = 0, dz_slot = 0, dz_x = 0, dz_y = 0;
static unsigned long n_dz_taps = 0, n_dz_drops = 0, n_dz_left = 0;
/* at least 22 px: 多看 counts 20 raw px whatever the panel, so a scaled-down zone on a narrow panel (PW2 758 px) would be
   smaller than its swipe threshold */
static int dz_thr(void) { int t = TAP_PX * (PW ? PW : W) / 1272; return t < 22 ? 22 : t; }
static int raw_to_log_x(int v);
static int raw_to_log_y(int v);
static void mkev_(struct input_event *e, int type, int code, int value);
/* forward a frame (PASS / EDGE_FWD) through the dead zone */
static void dz_forward(const struct input_event *fr, int n)
{
    if (!dz_on) { for (int i = 0; i < n; i++) forward(&fr[i]); return; }
    struct slot *z = &sl[dz_slot];
    int thr = dz_thr();
    int lifted = !z->active;
    int leave = !lifted && (count_active() != 1 || abs(z->x - dz_x) > thr || abs(z->y - dz_y) > thr);
    int cs = dz_slot;
    for (int i = 0; i < n; i++) {
        const struct input_event *e = &fr[i];
        if (e->type == EV_ABS && e->code == ABS_MT_SLOT) cs = e->value;
        if (leave && e->type == EV_SYN && e->code == SYN_REPORT) {
            /* out of the zone: Android gets where the finger really is now (both axes: a frame may carry only one) */
            struct input_event x;
            mkev_(&x, EV_ABS, ABS_MT_SLOT, dz_slot); forward(&x);
            mkev_(&x, EV_ABS, ABS_MT_POSITION_X, z->rx); forward(&x);
            mkev_(&x, EV_ABS, ABS_MT_POSITION_Y, z->ry); forward(&x);
            if (src_proto == PROTO_B && cs != dz_slot) { mkev_(&x, EV_ABS, ABS_MT_SLOT, cs); forward(&x); }
        } else if (!leave && cs == dz_slot && e->type == EV_ABS && (e->code == ABS_MT_POSITION_X || e->code == ABS_MT_POSITION_Y)) {
            n_dz_drops++;
            continue;
        }
        forward(e);
    }
    if (lifted) { n_dz_taps++; dz_on = 0; if (TOUCH_DEBUG) logf_("tap dead zone: lifted inside (%d px)", thr); }
    else if (leave) { dz_on = 0; n_dz_left++; if (TOUCH_DEBUG) logf_("tap dead zone: left at %d,%d", z->x, z->y); }
}
static void mkev_(struct input_event *e, int type, int code, int value) { memset(e, 0, sizeof(*e)); e->type = type; e->code = code; e->value = value; }
static void flush_held(void)
{
    if (!nheld) return;
    if (TOUCH_DEBUG) logf_("flush %d after %lldms", nheld, now_ms() - t_down);
    enum { NA = ABS_MT_TOOL_Y + 1 };
    static int tid[MAXSLOT], last[MAXSLOT][NA - ABS_MT_SLOT], has[MAXSLOT][NA - ABS_MT_SLOT], lifted[MAXSLOT], used[MAXSLOT];
    int gabs[ABS_MT_SLOT], ghas[ABS_MT_SLOT], key[KEY_CNT > 0x2ff ? 0x2ff : KEY_CNT], khas[KEY_CNT > 0x2ff ? 0x2ff : KEY_CNT];
    int ok = !HELD_REPLAY, s = hw_slot >= 0 && hw_slot < MAXSLOT ? hw_slot : 0, nslots = 0;
    memset(used, 0, sizeof(used)); memset(lifted, 0, sizeof(lifted)); memset(has, 0, sizeof(has));
    memset(ghas, 0, sizeof(ghas)); memset(khas, 0, sizeof(khas));
    /* the slot pointer at the start of the hold: the first held frame names it (frames are normalised to name their slot) */
    for (int i = 0; ok && i < nheld; i++) {
        const struct input_event *e = &held[i];
        if (e->type == EV_ABS && e->code == ABS_MT_SLOT) { if (e->value < 0 || e->value >= MAXSLOT) ok = 0; else s = e->value; }
        else if (e->type == EV_ABS && e->code == ABS_MT_TRACKING_ID) {
            if (e->value >= 0) { if (used[s] || out_act[s]) ok = 0; used[s] = 1; tid[s] = e->value; nslots++; }
            else { if (!used[s] || lifted[s]) ok = 0; lifted[s] = 1; }
        } else if (e->type == EV_ABS && e->code > ABS_MT_SLOT && e->code < NA) {
            if (!used[s] || lifted[s]) { if (!lifted[s]) ok = 0; continue; }   /* a move after the lift: dropped */
            last[s][e->code - ABS_MT_SLOT] = e->value; has[s][e->code - ABS_MT_SLOT] = 1;
        } else if (e->type == EV_ABS && e->code < ABS_MT_SLOT) { gabs[e->code] = e->value; ghas[e->code] = 1; }
        else if (e->type == EV_KEY && e->code < (int)(sizeof(key) / sizeof(key[0]))) {
            if (!khas[e->code] || e->value) key[e->code] = e->value;   /* the down frame: a key that was pressed at all */
            khas[e->code] = 1;
        } else if (e->type == EV_SYN && e->code == SYN_REPORT) { }
        else if (e->type == EV_SYN || e->type == EV_MSC) { }
        else ok = 0;
    }
    /* a touch that already ended and moved more than a tap (a quick flick inside the edge hold): replayed as before,
       a flick must stay a flick */
    if (ok) {
        int slop = PASS_PX * (PW ? PW : W) / 1272; if (slop < 8) slop = 8;
        for (int i = 0; i < MAXSLOT && ok; i++) {
            if (!used[i] || !lifted[i]) continue;
            int x0 = -1, y0 = -1, cs = s, seen = 0;
            for (int k = 0; k < nheld; k++) {
                const struct input_event *e = &held[k];
                if (e->type == EV_ABS && e->code == ABS_MT_SLOT) cs = e->value;
                else if (cs == i && e->type == EV_ABS && e->code == ABS_MT_TRACKING_ID) { if (e->value >= 0) seen = 1; else seen = 0; }
                else if (cs == i && seen && e->type == EV_ABS && e->code == ABS_MT_POSITION_X) { if (x0 < 0) x0 = e->value; }
                else if (cs == i && seen && e->type == EV_ABS && e->code == ABS_MT_POSITION_Y) { if (y0 < 0) y0 = e->value; }
            }
            int lx = has[i][ABS_MT_POSITION_X - ABS_MT_SLOT] ? last[i][ABS_MT_POSITION_X - ABS_MT_SLOT] : x0;
            int ly = has[i][ABS_MT_POSITION_Y - ABS_MT_SLOT] ? last[i][ABS_MT_POSITION_Y - ABS_MT_SLOT] : y0;
            if (x0 >= 0 && y0 >= 0 && (abs(raw_to_log_x(lx) - raw_to_log_x(x0)) > slop || abs(raw_to_log_y(ly) - raw_to_log_y(y0)) > slop)) ok = 0;
        }
    }
    if (!ok || !nslots) {
        n_replay++;
        for (int i = 0; i < nheld; i++) forward(&held[i]);
        nheld = 0;
        return;
    }
    n_compact++;
    struct input_event e;
    int anylift = 0;
    for (int i = 0; i < MAXSLOT; i++) {
        if (!used[i]) continue;
        anylift |= lifted[i];
        mkev_(&e, EV_ABS, ABS_MT_SLOT, i); forward(&e);
        mkev_(&e, EV_ABS, ABS_MT_TRACKING_ID, tid[i]); forward(&e);
        for (int c = ABS_MT_SLOT + 1; c < NA; c++)
            if (c != ABS_MT_TRACKING_ID && has[i][c - ABS_MT_SLOT]) { mkev_(&e, EV_ABS, c, last[i][c - ABS_MT_SLOT]); forward(&e); }
    }
    for (int c = 0; c < ABS_MT_SLOT; c++) if (ghas[c]) { mkev_(&e, EV_ABS, c, gabs[c]); forward(&e); }
    for (int c = 0; c < (int)(sizeof(key) / sizeof(key[0])); c++) if (khas[c] && key[c]) { mkev_(&e, EV_KEY, c, key[c]); forward(&e); }
    if (src_proto == PROTO_B && !anylift) { mkev_(&e, EV_ABS, ABS_MT_SLOT, s); forward(&e); }
    mkev_(&e, EV_SYN, SYN_REPORT, 0); forward(&e);
    if (anylift) {
        for (int i = 0; i < MAXSLOT; i++) {
            if (!lifted[i]) continue;
            mkev_(&e, EV_ABS, ABS_MT_SLOT, i); forward(&e);
            mkev_(&e, EV_ABS, ABS_MT_TRACKING_ID, -1); forward(&e);
        }
        for (int c = 0; c < (int)(sizeof(key) / sizeof(key[0])); c++)
            if (khas[c]) {   /* the keys' last values (BTN_TOUCH 0 after the lift) */
                int v = 0;
                for (int i = nheld - 1; i >= 0; i--) if (held[i].type == EV_KEY && held[i].code == c) { v = held[i].value; break; }
                if (v != key[c] || !v) { mkev_(&e, EV_KEY, c, v); forward(&e); }
            }
        if (src_proto == PROTO_B) { mkev_(&e, EV_ABS, ABS_MT_SLOT, s); forward(&e); }
        mkev_(&e, EV_SYN, SYN_REPORT, 0); forward(&e);
    }
    if (!anylift && nslots == 1 && TAP_PX > 0) {
        for (int i = 0; i < MAXSLOT; i++) if (used[i]) {
            dz_slot = i;
            dz_x = has[i][ABS_MT_POSITION_X - ABS_MT_SLOT] ? raw_to_log_x(last[i][ABS_MT_POSITION_X - ABS_MT_SLOT]) : sl[i].x;
            dz_y = has[i][ABS_MT_POSITION_Y - ABS_MT_SLOT] ? raw_to_log_y(last[i][ABS_MT_POSITION_Y - ABS_MT_SLOT]) : sl[i].y;
            dz_on = 1;
        }
    }
    if (TOUCH_DEBUG) logf_("flush: %d held events -> one touch-down%s", nheld, anylift ? " + lift" : "");
    nheld = 0;
}
/* one command line to the display bridge (never blocks: no reader = dropped).
   Keeps the FIFO fd open across touches so every TOUCH / SCROLL / DIR avoids open+close syscalls;
   reopens transparently if the display bridge restarts (EPIPE / EBADF). */
static const char *EPDF = "/dev/shm/veradroid/kfb/epd.fifo";   /* --epd-fifo */
static int epd_fd = -1;
static void epd_cmd(const char *line)
{
    size_t len = strlen(line);
    if (epd_fd < 0) epd_fd = open(EPDF, O_WRONLY | O_NONBLOCK | O_CLOEXEC);
    if (epd_fd < 0) return;
    if (write(epd_fd, line, len) < 0) {
        if (errno != EAGAIN && errno != EWOULDBLOCK) {
            close(epd_fd);
            epd_fd = open(EPDF, O_WRONLY | O_NONBLOCK | O_CLOEXEC);
            if (epd_fd >= 0) {
                if (write(epd_fd, line, len) < 0 && errno != EAGAIN && errno != EWOULDBLOCK) {
                    close(epd_fd);
                    epd_fd = -1;
                }
            }
        }
    }
}
/* 给显示桥一个方向提示（下一次大面积变化用哪边滑入），不强制动画 */
static void epd_dir(int dir)
{
    char b[32];
    snprintf(b, sizeof(b), "DIR %d\n", dir);
    epd_cmd(b);
}
static void emit_tap_dir(int sx, int sy, int dx, int dy)
{
    /* #265: 顶部 / 底部窄条里的点按是工具栏（返回箭头、查询结果页的关闭、目录……），不是翻页：和中间点按一样只记“有输入”，
       显示桥 1.5 秒内不把随后的整页变化当翻页（不播动画、不数页、不用清残影的整屏刷新） */
    if (abs(dx) <= 80 && abs(dy) <= 80 && sy >= 0 && (sy < H * 12 / 100 || sy > H - H / 10)) { epd_cmd("TOUCH\n"); epd_cmd("NOFLIP 1500\n"); return; }
    /* 中间三分之一的点按：微信读书等阅读器在这里呼出菜单、打开书评 / 想法，不是翻页。以前也发了方向提示，
       随后的整页变化就按翻页播动画、记页数（QQ 群 #103：点开书评也播翻页动画）。现在只记“有输入”，并让显示桥 1.5 秒内不把整页变化当翻页 */
    if (abs(dx) <= 80 && abs(dy) <= 80 && sx >= W / 3 && sx < W - W / 3) { epd_cmd("TOUCH\n"); epd_cmd("NOFLIP 1500\n"); return; }
    if (abs(dx) <= 80 && abs(dy) <= 80) epd_dir(sx < W / 3 ? 13 : 12);
    else if (abs(dx) >= abs(dy)) epd_dir(dx < 0 ? 2 : 3);
    else epd_dir(dy < 0 ? 1 : 0);
}

/* ---- tap zones (G_TZ*_APPS, see the header) ---- */
static int tz_bypass = 0;              /* page_tap / page_scroll inject their own touches: never turned back into keys */
static int tz_side = 0, tz_dn = 0, tz_code = 0, tz_slot = 0;   /* the held touch: 1 left / 2 right zone / 3 full screen (R55); next page?; key */
static unsigned long n_tz = 0, n_tz_pass = 0;
/* is pkg in the comma-separated list? */
static int pkg_in(const char *pkg, const char *list)
{
    if (!pkg[0] || !list[0]) return 0;
    size_t l = strlen(pkg);
    for (const char *p = list; (p = strstr(p, pkg)) != NULL; p += l)
        if ((p == list || p[-1] == ',') && (p[l] == 0 || p[l] == ',')) return 1;
    return 0;
}
/* a touch-down at logical x, y: in a tap zone of the app in front? Sets tz_side / tz_dn / tz_code; 0 = no (also when no
   app has tap zones: then not even --fg is read).
   - only the band between the top 12 % and the bottom 10 % (emit_tap_dir's toolbar strips): the apps' own toolbars and
     menus there (WeRead's reader menu, the status / navigation bars) stay tappable;
   - "-" in a list = no package in --fg (VeraDroid Mini: nobody writes it, the single app is in front);
   - <dir of --fg>/home/tzoff exists (written by the launcher / MiniStub while its own window is over the app: the
     pull-down panel, the PIN pad) -> off; a marker older than 30 minutes is a leftover and does not count. */
/* ---- #533: bottom keyboard zone (bottom 38%, y >= H * 62 / 100) IME / rapid-typing guard ----
   Soft keyboards occupy the bottom ~38% of the screen. When the IME marker (<dir of --fg>/home/ime.open
   or <dir of --fg>/ime.open, fresh within 30 min) is present, OR when rapid multi-key tapping is detected
   inside the keyboard zone (two distinct short taps within 900 ms, held active for 2500 ms), touches in
   the keyboard zone bypass tap-zone interception (q/w/a/s/z/x/o/p), bottom-edge hold, and the two-finger
   PENDING window so edge keys and fast two-thumb typing go straight to Android with zero delay. */
#define KB_ZONE_PCT 62
static long long kb_last_t = 0, kb_typing_until = 0;
static int kb_last_x = -1, kb_last_y = -1;
static long long ime_chk_ms = -1000;
static int ime_cached = 0;
static int tz_slop(void);

static int in_kb_zone(int y)
{
    return y >= H * KB_ZONE_PCT / 100;
}

static int ime_open(void)
{
    if (!FGF || !FGF[0]) return 0;
    long long now = now_ms();
    if (now - ime_chk_ms < 100) return ime_cached;
    ime_chk_ms = now;
    ime_cached = 0;
    const char *sl_ = strrchr(FGF, '/');
    char mk[512];
    struct stat st;
    struct timespec ts;
    clock_gettime(CLOCK_REALTIME, &ts);
    snprintf(mk, sizeof(mk), "%.*s/home/ime.open", sl_ ? (int)(sl_ - FGF) : 1, sl_ ? FGF : ".");
    if (stat(mk, &st) == 0 && ts.tv_sec - st.st_mtime < 1800) { ime_cached = 1; return 1; }
    snprintf(mk, sizeof(mk), "%.*s/ime.open", sl_ ? (int)(sl_ - FGF) : 1, sl_ ? FGF : ".");
    if (stat(mk, &st) == 0 && ts.tv_sec - st.st_mtime < 1800) { ime_cached = 1; return 1; }
    return 0;
}

static int kb_guard_active(int y)
{
    if (!in_kb_zone(y)) return 0;
    if (ime_open()) return 1;
    return kb_typing_until > 0 && now_ms() < kb_typing_until;
}

static void kb_note_tap(int sx, int sy, int dx, int dy, long long dur, int max_fingers)
{
    if (max_fingers != 1 || dur >= 350 || !in_kb_zone(sy)) return;
    int slop = tz_slop();
    if (abs(dx) > slop || abs(dy) > slop) return;
    long long now = now_ms();
    if (kb_last_t > 0 && now - kb_last_t <= 900) {
        int dist = abs(sx - kb_last_x) + abs(sy - kb_last_y);
        if (dist >= W / 10 || (kb_typing_until > 0 && now < kb_typing_until)) {
            kb_typing_until = now + 2500;
        }
    } else if (kb_typing_until > 0 && now < kb_typing_until) {
        kb_typing_until = now + 2500;
    }
    kb_last_t = now;
    kb_last_x = sx;
    kb_last_y = sy;
}

static int kb_two_thumb_typing(void)
{
    int idx[2], n = 0;
    for (int i = 0; i < MAXSLOT && n < 2; i++) if (sl[i].active) idx[n++] = i;
    if (n < 2) return 0;
    int x0 = sl[idx[0]].x, y0 = sl[idx[0]].y;
    int x1 = sl[idx[1]].x, y1 = sl[idx[1]].y;
    return in_kb_zone(y0) && in_kb_zone(y1) && abs(x0 - x1) > W * 55 / 100;
}

static int tz_check(int x, int y)
{
    tz_side = 0;
    if (tz_bypass || !FGF || (!G_TZ25_APPS[0] && !G_TZ33_APPS[0] && !G_TZFULL_APPS[0])) return 0;
    if (y < H * 12 / 100 || y > H - H / 10) return 0;
    if (kb_guard_active(y)) return 0;
    char pkg[256] = "";
    FILE *f = fopen(FGF, "r");
    if (!f) return 0;
    if (!fgets(pkg, sizeof(pkg), f)) pkg[0] = 0;
    fclose(f);
    pkg[strcspn(pkg, "\r\n /")] = 0;
    if (!pkg[0]) snprintf(pkg, sizeof(pkg), "-");
    int full = pkg_in(pkg, G_TZFULL_APPS);
    int pct = full ? TZ_FULL_PCT : pkg_in(pkg, G_TZ33_APPS) ? 33 : pkg_in(pkg, G_TZ25_APPS) ? 25 : 0;
    if (!pct) return 0;
    {
        char mk[512]; struct stat st; struct timespec ts;
        const char *sl_ = strrchr(FGF, '/');
        snprintf(mk, sizeof(mk), "%.*s/home/tzoff", sl_ ? (int)(sl_ - FGF) : 1, sl_ ? FGF : ".");
        clock_gettime(CLOCK_REALTIME, &ts);
        if (stat(mk, &st) == 0 && ts.tv_sec - st.st_mtime < 1800) { if (TOUCH_DEBUG) logf_("tap zone: off (%s)", mk); return 0; }
    }
    int zw = W * pct / 100;
    if (full) {
        /* R55 全屏：窄边（左侧 15 %，对调时在右侧）= 上一页，别处都是下一页（中间也是，Kindle 原生阅读器的“左手”布局）。
           对调只把窄边挪到右边，不把整屏变成上一页 */
        int sw = pkg_in(pkg, G_TZ_SWAP_APPS);
        int strip = sw ? x >= W - zw : x < zw;
        tz_side = strip ? (sw ? 2 : 1) : 3;
        tz_dn = !strip;
    } else {
        if (x < zw) tz_side = 1;
        else if (x >= W - zw) tz_side = 2;
        else return 0;
        tz_dn = (tz_side == 2) ^ pkg_in(pkg, G_TZ_SWAP_APPS);
    }
    tz_code = pkg_in(pkg, G_TZ_VOL_APPS) ? (tz_dn ? KEY_VOLUMEDOWN : KEY_VOLUMEUP) : (tz_dn ? KEY_PAGEDOWN : KEY_PAGEUP);
    return tz_side;
}
/* how far a tap may drift: 30 px on a 1272 px panel, at least the tap dead zone (多看 counts 20 raw px) */
static int tz_slop(void);

/* ---- S19 点按记录（#440：KT6 微信读书偶尔往回翻；KT6 的 pt_mt 触摸屏声明了 ABS_MT_PRESSURE 却常常不报）----
   最近 TL_N 次触摸（第一根手指落下到最后一根抬起）各一行，环形写进 <--log 所在目录>/input-taps.txt（宿主是
   /dev/shm/veradroid，tmpfs），诊断包带上（watchdog.sh diag_save）。文件定长：第 0 行是说明，第 1..TL_N 行是记录槽，
   每行 TL_REC 字节（空格补齐 + 换行）；按第一列序号排序就是时间顺序。开销：每次抬手一次 snprintf + 一次 pwrite（fd
   常开），每个事件只多几次比较；文件只在第一次触摸时建一次。各列：
     序号 墙钟时间 m=单调毫秒（和 input.log 的 [..] 同一个钟）
     d=按下 x,y  u=抬起 x,y（逻辑坐标，跟着旋转）  dx dy=位移  max=离按下点最远的距离（切比雪夫）  t=时长 ms
     fr=帧数  f=最多几根手指  p=面板报的压力 最小-最大/报 0 的帧数（- = 一帧都没报）  mj=最大 TOUCH_MAJOR
     a=Android 实际看到的位移 dx,dy（- = Android 根本没收到这次触摸）
     cls=按几何判的类别：tap-L / tap-R（左 1/3、右 2/3 外侧）、tap-mid（中间三分之一）、tap-bar（顶 12 % / 底 10 % 工具栏带）、
         swipe-L / -R / -U / -D（位移过 80 px，按主方向）、long（不动但超过 800 ms）
     act=veradroid-input 自己做了什么：tz-next:<键> / tz-prev:<键>（点屏翻页区换成按键）、key<码>、动作名（panel、clear、角上的动作……），
         - = 原样交给 Android（翻不翻页、往哪翻由应用自己判断，看 a=）
     fl=标记：dz（点按死区里抬手，Android 看到的是原地点按）、dzleft（离开了死区）、rp（按住的帧原样重放，Android 会看到很快的移动）、
         tzpass（落在点屏翻页区但移动 / 按久了，交给 Android）、hov<n>（Android 收到 n 次压力 0 = 悬停 = 提前抬手）、
         dn<n>（Android 在同一个 slot 上收到 n 次按下，>1 = 一次触摸被拆成几次）、pf<n>（新触点没带压力、补了 n 次） */
#define TL_N 64
#define TL_REC 224
static int tl_fd = -2;                 /* -2 还没打开，-1 打不开（不再试） */
static unsigned long tl_seq = 0;
static void tl_open(void)
{
    tl_fd = -1;
    const char *sl_ = strrchr(LOGF, '/');
    if (!sl_ || !strncmp(LOGF, "/dev/null", 9)) return;
    char path[512];
    snprintf(path, sizeof(path), "%.*s/input-taps.txt", (int)(sl_ - LOGF), LOGF);
    int fd = open(path, O_RDWR | O_CREAT | O_TRUNC | O_CLOEXEC, 0644);
    if (fd < 0) return;
    static char buf[(TL_N + 1) * TL_REC];
    memset(buf, ' ', sizeof(buf));
    for (int i = 0; i <= TL_N; i++) buf[i * TL_REC + TL_REC - 1] = '\n';
    int n = snprintf(buf, TL_REC, "# veradroid-input taps (S19 #440): seq time m=mono_ms d=down u=up dx dy max t=ms fr f p=min-max/zero mj a=android_dxdy cls act fl; sort -n by seq");
    if (n > 0 && n < TL_REC) buf[n] = ' ';
    if (write(fd, buf, sizeof(buf)) != (ssize_t)sizeof(buf)) { close(fd); return; }
    tl_fd = fd;
}
/* 第一根手指落下（handle_frame）：从这里开始记 */
static void tl_begin(int s)
{
    memset(&tl, 0, sizeof(tl));
    tl.on = 1; tl.slot = s; tl.oslot = -1; tl.ox0 = tl.oy0 = tl.ox = tl.oy = -1;
    tl.sx = tl.x = sl[s].sx; tl.sy = tl.y = sl[s].sy;   /* -1：这一帧还没有位置，下一帧补上 */
    tl.pmin = tl.pmax = tl.mjmax = -1;
    tl.t0 = now_ms();
    tl.dz0 = n_dz_taps; tl.dzl0 = n_dz_left; tl.rp0 = n_replay; tl.pf0 = pres_fixes;
}
/* 抬手：一行写进环形文件 */
static void tl_end(void)
{
    if (!tl.on) return;
    tl.on = 0;
    if (tl_fd == -2) tl_open();
    if (tl_fd < 0) return;
    long long t = now_ms() - tl.t0;
    int dx = tl.x - tl.sx, dy = tl.y - tl.sy;
    const char *cls;
    if (abs(dx) <= 80 && abs(dy) <= 80) {
        if (t >= 800) cls = "long";
        else if (tl.sy >= 0 && (tl.sy < H * 12 / 100 || tl.sy > H - H / 10)) cls = "tap-bar";
        else if (tl.sx >= W / 3 && tl.sx < W - W / 3) cls = "tap-mid";
        else cls = tl.sx < W / 3 ? "tap-L" : "tap-R";
    } else if (abs(dx) >= abs(dy)) cls = dx < 0 ? "swipe-L" : "swipe-R";
    else cls = dy < 0 ? "swipe-U" : "swipe-D";
    char p[32], a[32], fl[64];
    if (tl.pmax < 0) snprintf(p, sizeof(p), "-");
    else snprintf(p, sizeof(p), "%d-%d/%d", tl.pmin, tl.pmax, tl.p0);
    if (tl.oslot < 0) snprintf(a, sizeof(a), "-");
    else snprintf(a, sizeof(a), "%+d,%+d", tl.ox0 >= 0 && tl.ox > -200 ? tl.ox - tl.ox0 : 0, tl.oy0 >= 0 && tl.oy > -200 ? tl.oy - tl.oy0 : 0);
    int fn = 0; fl[0] = 0;
#define TLF(...) do { if (fn < (int)sizeof(fl) - 1) { int k_ = snprintf(fl + fn, sizeof(fl) - fn, "%s", fn ? "," : ""); fn += k_ > 0 ? k_ : 0; \
                      if (fn < (int)sizeof(fl) - 1) { k_ = snprintf(fl + fn, sizeof(fl) - fn, __VA_ARGS__); fn += k_ > 0 ? k_ : 0; } } } while (0)
    if (n_dz_taps != tl.dz0) TLF("dz");
    else if (n_dz_left != tl.dzl0) TLF("dzleft");
    if (n_replay != tl.rp0) TLF("rp");
    if (tl.tz && strncmp(tl.act, "tz-", 3)) TLF("tzpass");
    if (tl.ohover) TLF("hov%d", tl.ohover);
    if (tl.odn > 1) TLF("dn%d", tl.odn);
    if (pres_fixes != tl.pf0) TLF("pf%lu", pres_fixes - tl.pf0);
#undef TLF
    struct timespec ts; struct tm tm;
    clock_gettime(CLOCK_REALTIME, &ts); localtime_r(&ts.tv_sec, &tm);
    char rec[TL_REC + 64];
    int n = snprintf(rec, sizeof(rec), "%5lu %02d:%02d:%02d.%03d m=%lld d=%d,%d u=%d,%d dx=%d dy=%d max=%d t=%lld fr=%d f=%d p=%s mj=%d a=%s cls=%s act=%s fl=%s",
                     tl_seq + 1, tm.tm_hour, tm.tm_min, tm.tm_sec, (int)(ts.tv_nsec / 1000000), tl.t0, tl.sx, tl.sy, tl.x, tl.y, dx, dy, tl.maxd, t,
                     tl.nfr, tl.fingers, p, tl.mjmax, a, cls, tl.act[0] ? tl.act : "-", fl[0] ? fl : "-");
    if (n < 0) return;
    if (n > TL_REC - 1) n = TL_REC - 1;
    for (int i = n; i < TL_REC - 1; i++) rec[i] = ' ';
    rec[TL_REC - 1] = '\n';
    if (pwrite(tl_fd, rec, TL_REC, (off_t)(1 + tl_seq % TL_N) * TL_REC) == TL_REC) tl_seq++;
}

static int tz_slop(void) { int s = 30 * (PW ? PW : W) / 1272, d = TAP_PX > 0 ? (TAP_PX * (PW ? PW : W) / 1272 < 22 ? 22 : TAP_PX * (PW ? PW : W) / 1272) : 0; return s > d ? s : d; }

/* ---- touch boost (persistent sysfs FDs + multi-policy + boostpulse) ---- */
static long long boost_until = 0;          /* 0 = not boosted (or finger still down) */
static long long boost_t0 = 0;             /* when boost_begin raised scaling_min_freq */
#define BOOST_HOLD_MAX_MS 1500             /* safety cap: never lock CPU at max freq if a finger rests or a lift is missed */
#define MAX_BOOST_POL 2
static int boost_on = 0;
static int prev_any = 0;
static unsigned long n_boost = 0;
typedef struct {
    char min_path[160];
    char max_path[160];
    char orig[24];
    char max_cache[24];
    long long max_ts;
    int min_fd;        /* persistent O_RDWR FD on real /sys/ (zero open/close per tap) */
    int boosted;
} BoostPol;
static BoostPol boost_pols[MAX_BOOST_POL];
static int n_boost_pols = 0;
static int boostpulse_fd = -1;
static int boostpulse_probed = 0;

static int sysfs_read(const char *path, char *buf, int len)
{
    int fd = open(path, O_RDONLY | O_CLOEXEC);
    if (fd < 0) return -1;
    int n = read(fd, buf, len - 1);
    close(fd);
    if (n <= 0) return -1;
    buf[n] = 0; buf[strcspn(buf, "\r\n")] = 0;
    return n;
}
static int sysfs_write(const char *path, const char *v)
{
    int fd = open(path, O_WRONLY | O_TRUNC | O_CLOEXEC);   /* O_TRUNC: no effect on sysfs, needed for the plain files of the test */
    if (fd < 0) return -1;
    int r = write(fd, v, strlen(v));
    close(fd);
    return r < 0 ? -1 : 0;
}
static void boost_add_policy(const char *dir)
{
    if (!dir || !dir[0] || n_boost_pols >= MAX_BOOST_POL) return;
    BoostPol *p = &boost_pols[n_boost_pols];
    memset(p, 0, sizeof(*p));
    snprintf(p->min_path, sizeof(p->min_path), "%s/scaling_min_freq", dir);
    snprintf(p->max_path, sizeof(p->max_path), "%s/scaling_max_freq", dir);
    p->max_ts = -100000;
    p->min_fd = -1;
    /* Keep persistent FD only for real /sys/ nodes (unit tests use plain files expecting O_TRUNC) */
    if (strncmp(p->min_path, "/sys/", 5) == 0) {
        p->min_fd = open(p->min_path, O_RDWR | O_CLOEXEC);
    }
    n_boost_pols++;
}
static int pol_read_min(BoostPol *p, char *buf, int len)
{
    if (p->min_fd >= 0) {
        ssize_t n = pread(p->min_fd, buf, (size_t)(len - 1), 0);
        if (n > 0) {
            buf[n] = 0; buf[strcspn(buf, "\r\n")] = 0;
            return (int)n;
        }
    }
    return sysfs_read(p->min_path, buf, len);
}
static int pol_write_min(BoostPol *p, const char *v)
{
    if (p->min_fd >= 0) {
        size_t vl = strlen(v);
        if (pwrite(p->min_fd, v, vl, 0) == (ssize_t)vl) return 0;
    }
    return sysfs_write(p->min_path, v);
}
static void boost_probe_pulse(void)
{
    if (boostpulse_probed) return;
    boostpulse_probed = 1;
    static const char *const paths[] = {
        "/sys/devices/system/cpu/cpufreq/interactive/boostpulse",
        "/sys/devices/system/cpu/cpufreq/ondemand/boostpulse",
    };
    for (int i = 0; i < 2; i++) {
        int fd = open(paths[i], O_WRONLY | O_CLOEXEC);
        if (fd >= 0) { boostpulse_fd = fd; break; }
    }
}
static void boost_begin(void)
{
    if (BOOST_MS <= 0 || boost_on || n_boost_pols <= 0) return;
    boost_probe_pulse();
    if (boostpulse_fd >= 0) {
        ssize_t r_ = pwrite(boostpulse_fd, "1", 1, 0);
        (void)r_;
    }
    long long now = now_ms();
    int any = 0;
    for (int i = 0; i < n_boost_pols; i++) {
        BoostPol *p = &boost_pols[i];
        char mx[24];
        if (pol_read_min(p, p->orig, sizeof(p->orig)) < 0) continue;
        if (BOOST_KHZ > 0) snprintf(mx, sizeof(mx), "%d", BOOST_KHZ);
        else {
            if (!p->max_cache[0] || now - p->max_ts >= 60000) {
                if (sysfs_read(p->max_path, p->max_cache, sizeof(p->max_cache)) < 0) continue;
                p->max_ts = now;
            }
            snprintf(mx, sizeof(mx), "%s", p->max_cache);
        }
        if (atol(mx) <= atol(p->orig)) continue;       /* already there (or capped below the minimum: powersave) */
        if (pol_write_min(p, mx) == 0) { p->boosted = 1; any = 1; }
    }
    if (any) { boost_on = 1; boost_t0 = now; n_boost++; }
}
static void boost_end(void)
{
    if (boost_on) {
        for (int i = 0; i < n_boost_pols; i++) {
            BoostPol *p = &boost_pols[i];
            if (p->boosted) {
                if (pol_write_min(p, p->orig) < 0)
                    logf_("boost: could not put %s back to %s", p->min_path, p->orig);
                p->boosted = 0;
            }
        }
    }
    boost_on = 0; boost_until = 0; boost_t0 = 0;
}

/* ---- zero-syscall shared touch/key timestamp for vdmemd 600ms sprint pulse ---- */
static const char *TOUCH_TS_PATH = "/dev/shm/veradroid/kfb/touch_ts";   /* --touch-ts */
static volatile uint64_t *touch_ts_ptr = NULL;
static long long touch_ts_retry_ms = -10000;
static void touch_ts_init(void)
{
    if (touch_ts_ptr || !TOUCH_TS_PATH || !TOUCH_TS_PATH[0]) return;
    int fd = open(TOUCH_TS_PATH, O_RDWR | O_CREAT | O_CLOEXEC, 0644);
    if (fd < 0) return;
    struct stat st;
    if (fstat(fd, &st) == 0 && st.st_size < (off_t)sizeof(uint64_t)) {
        if (ftruncate(fd, (off_t)sizeof(uint64_t)) < 0) { close(fd); return; }
    }
    void *p = mmap(NULL, sizeof(uint64_t), PROT_READ | PROT_WRITE, MAP_SHARED, fd, 0);
    close(fd);
    if (p != MAP_FAILED) touch_ts_ptr = (volatile uint64_t *)p;
}
static void touch_ts_bump(void)
{
    long long t = now_ms();
    if (!touch_ts_ptr) {
        if (t - touch_ts_retry_ms < 5000) return;
        touch_ts_retry_ms = t;
        touch_ts_init();
        if (!touch_ts_ptr) return;
    }
    if (t > 0) *touch_ts_ptr = (uint64_t)t;
}

/* ---- idle freeze: thaw on touch (see the header) ---- */
static const char *IDLE_MARK = NULL, *IDLE_FZ = NULL, *SLIRP_PID = NULL, *TOUCH_STAMP = NULL;
static unsigned long n_thaw = 0;
static void idle_thaw(void)
{
    if (IDLE_MARK && IDLE_FZ && access(IDLE_MARK, F_OK) == 0) {
        struct timespec a, b;
        clock_gettime(CLOCK_MONOTONIC, &a);
        if (sysfs_write(IDLE_FZ, "THAWED") < 0) logf_("idle thaw: cannot write %s: %s", IDLE_FZ, strerror(errno));
        if (SLIRP_PID) {
            char pb[24];
            if (sysfs_read(SLIRP_PID, pb, sizeof(pb)) > 0 && atoi(pb) > 1) kill(atoi(pb), SIGCONT);
        }
        unlink(IDLE_MARK);
        clock_gettime(CLOCK_MONOTONIC, &b);
        n_thaw++;
        logf_("idle thaw in %ld us", (b.tv_sec - a.tv_sec) * 1000000L + (b.tv_nsec - a.tv_nsec) / 1000);
    }
    if (TOUCH_STAMP) {
        if (utimensat(AT_FDCWD, TOUCH_STAMP, NULL, 0) < 0 && errno == ENOENT) {
            int fd = open(TOUCH_STAMP, O_WRONLY | O_CREAT | O_CLOEXEC, 0644);
            if (fd >= 0) close(fd);
        }
    }
}

/* ---- scroll hints (see the header) ---- */
static int scroll_sent = 0;
static unsigned long n_scroll = 0;
static int out_any(void) { for (int i = 0; i < MAXSLOT; i++) if (out_act[i]) return 1; return 0; }
/* lift contacts in Android: every slot Android was given (all = 1), or only those the panel no longer has (all = 0).
   By what was written to the virtual touch screen (out_act), never by the panel's state (sl): those two differed when
   a gesture had swallowed a slot change, and the cancel then lifted slots Android did not have while the ones it had
   stayed down for good (seen on a KT5: two contacts stuck from an edge swipe that opened the panel). Afterwards
   Android's slot pointer is put back where the panel's next events expect it. Returns how many were lifted. */
static int release_android(int all, const char *why)
{
    int n = 0;
    for (int i = 0; i < MAXSLOT; i++)
        if (out_act[i] && (all || !sl[i].active)) {
            emit(ufd, EV_ABS, ABS_MT_SLOT, i);
            emit(ufd, EV_ABS, ABS_MT_TRACKING_ID, -1);
            n++;
        }
    if (!n && !(all && out_btn)) return 0;
    if (src_proto == PROTO_B) emit(ufd, EV_ABS, ABS_MT_SLOT, hw_slot);
    if (!out_any()) emit(ufd, EV_KEY, BTN_TOUCH, 0);
    emit(ufd, EV_SYN, SYN_REPORT, 0);
    n_released += n;
    if (n && why) logf_("release: %d contact(s) lifted in Android (%s)", n, why);
    return n;
}
/* tell Android every finger is up (used when a gesture takes over after events were already forwarded):
   move active contacts off-screen first so Android View/StatusBar won't treat the lift as an in-place tap or pull-down */
static void cancel_to_android(void)
{
    int moved = 0;
    for (int i = 0; i < MAXSLOT; i++)
        if (out_act[i]) {
            emit(ufd, EV_ABS, ABS_MT_SLOT, i);
            emit(ufd, EV_ABS, ABS_MT_POSITION_X, -200);
            emit(ufd, EV_ABS, ABS_MT_POSITION_Y, -200);
            moved = 1;
        }
    if (moved) {
        if (src_proto == PROTO_B) emit(ufd, EV_ABS, ABS_MT_SLOT, hw_slot);
        emit(ufd, EV_SYN, SYN_REPORT, 0);
    }
    release_android(1, NULL);
}
/* after every frame: in the modes that hold or swallow a touch Android must have no contact at all; in the others (the
   touch goes to Android) only contacts the panel still has */
static void android_check(void)
{
    if (!out_any()) return;
    if (md == IDLE || md == PASS || md == EDGE_FWD) release_android(0, "the panel has no such contact");
    else release_android(1, "touch held or taken by a gesture");
}

/* A corner hold that ran out on the poll tick (no event arrived): is the finger really still there? The panel or a starved
   reader can lose a lift, and then a plain tap near a corner turned into the 2 s long press (bottom left = back to the
   Kindle, #829). Ask the kernel first, the watchdog would only do so at the same moment or later. Lifts what is gone. */
static int hold_is_real(int as)
{
    resync_slots(2);
    if (as >= 0 && as < MAXSLOT && sl[as].active) return 1;
    logf_("corner: the finger was already gone, not a long press");
    return 0;
}
static int in_corner(int x, int y, const char **name)
{
    int l = x < CORNER, r = x > W - CORNER, t = y < CORNER, b = y > H - CORNER;
    if (t && l) *name = "tl";
    if (t && r) *name = "tr";
    if (b && l) *name = "bl";
    if (b && r) *name = "br";
    if (!(t || b) || !(l || r)) return 0;
    /* only corners that have an action (G_CORNERS from --gconf): a long press in any other corner stays Android's */
    return !strcmp(G_CORNERS, "all") || strstr(G_CORNERS, *name) != NULL;
}

/* Two fingers down, still where they landed, in opposite corners: the Kindle's own screenshot gesture. Two thumbs do not
   land together, so the second one may come later than the ordinary two-finger window. */
#define DIAG_MS 350
static int diag_touch(void)
{
    int k = 0, q[2] = { -1, -1 }, zone = W / 6 > CORNER ? W / 6 : CORNER;
    for (int i = 0; i < MAXSLOT; i++) {
        if (!sl[i].active) continue;
        if (k == 2) return 0;
        int x = sl[i].sx >= 0 ? sl[i].sx : sl[i].x, y = sl[i].sy >= 0 ? sl[i].sy : sl[i].y;
        if (abs(sl[i].x - x) >= 40 || abs(sl[i].y - y) >= 40) return 0;
        int l = x < zone, r = x >= W - zone, t = y < zone, b = y >= H - zone;
        if (!(l || r) || !(t || b)) return 0;
        q[k++] = (r ? 1 : 0) | (b ? 2 : 0);
    }
    return k == 2 && (q[0] ^ q[1]) == 3;
}

/* ---- bottom edge in thirds (G_EDGE_THIRDS, see the header) ----
   eb_third: which third this touch started in (0 left, 1 middle, 2 right; -1 = plain bottom-edge back for this touch).
   EDGE_ARM: the swipe up was seen and the touch is ours; lifting fires the third's action, holding still for G_EB_HOLD_MS
   fires G_EB_HOLD. Moving more than the slop restarts the hold clock (a slow drag is not a hold). */
static int eb_third = -1, eb_slot = 0, arm_x, arm_y;
static long long arm_t = 0;
static int active_slot(void);
static int eb_none(int i) { return !strcmp(G_EB[i], "none"); }
static int eb_slop(void) { int s = 30 * (PW ? PW : W) / 1272; return s < 8 ? 8 : s; }
static void eb_fire(int i)
{
    static const char *const nm[4] = { "left", "middle", "right", "hold" };
    if (eb_none(i)) { logf_("edge thirds: %s -> none", nm[i]); return; }
    logf_("edge thirds: %s -> %s", nm[i], G_EB[i]);
    if (!strcmp(G_EB[i], "back")) back_key();   /* the key straight away, as the plain bottom-edge back */
    else action("eb", G_EB[i]);
}
/* the bottom-edge swipe was recognised (the touch is ours from now on): back as before, or the thirds */
static void eb_swipe(int lifted)
{
    if (eb_third < 0) { logf_("edge swipe up -> back"); back_key(); return; }
    if (lifted || eb_none(3)) { eb_fire(eb_third); return; }   /* no hold action: no reason to wait for the lift */
    eb_slot = active_slot();
    arm_x = sl[eb_slot].x; arm_y = sl[eb_slot].y; arm_t = now_ms();
    md = EDGE_ARM;
}
/* a frame (or the idle tick, frame = 0) while armed */
static void eb_armed(int active, int frame)
{
    if (frame && (active == 0 || !sl[eb_slot].active)) { eb_fire(eb_third); md = active ? SWALLOW : IDLE; return; }
    if (active == 0) return;
    if (frame && (abs(sl[eb_slot].x - arm_x) > eb_slop() || abs(sl[eb_slot].y - arm_y) > eb_slop())) {
        arm_x = sl[eb_slot].x; arm_y = sl[eb_slot].y; arm_t = now_ms();
        return;
    }
    if (now_ms() - arm_t >= G_EB_HOLD_MS) { eb_fire(3); md = SWALLOW; }
}

static const char *two_slide_what(int mid_x)
{
    if (G_TWO_SLIDE == TWO_SLIDE_LIGHT) return "light";
    if (G_TWO_SLIDE == TWO_SLIDE_WARMTH) return "warmth";
    if (G_TWO_SLIDE == TWO_SLIDE_BOTH) return mid_x < W / 2 ? "light" : "warmth";
    return NULL;
}
static int two_slide_step_px(void)
{
    int s = H / 24;
    if (s < 44) s = 44;
    else if (s > 84) s = 84;
    return s;
}
/* Pinch-resistant two-finger vertical slide check: both fingers must move in the same vertical direction,
   each by at least half of min_dy, vertically dominant over horizontal drift, and finger-to-finger span
   change must stay smaller than the average vertical travel (rejects pinch-to-zoom).
   Returns +1 (slide up -> brighter/warmer), -1 (slide down -> dimmer/cooler), or 0 (not a vertical slide). */
static int two_is_vertical_slide(int sx0, int sy0, int x0, int y0, int sx1, int sy1, int x1, int y1, int min_dy)
{
    int dx0 = x0 - sx0, dy0 = y0 - sy0;
    int dx1 = x1 - sx1, dy1 = y1 - sy1;
    if (!((dy0 > 0 && dy1 > 0) || (dy0 < 0 && dy1 < 0))) return 0;
    int min_each = min_dy / 2;
    if (min_each < 30) min_each = 30;
    if (abs(dy0) < min_each || abs(dy1) < min_each) return 0;
    int adx = (dx0 + dx1) / 2, ady = (dy0 + dy1) / 2;
    if (abs(ady) < min_dy || abs(ady) <= abs(adx) * 2) return 0;
    int span0 = abs(sx1 - sx0) + abs(sy1 - sy0);
    int span1 = abs(x1 - x0) + abs(y1 - y0);
    if (abs(span1 - span0) > abs(ady)) return 0;
    return ady < 0 ? 1 : -1;
}
static void two_slide_tick(void)
{
    if (!G_TWO_SLIDE || two_done) return;
    int x0 = sl[two_i[0]].x, y0 = sl[two_i[0]].y;
    int x1 = sl[two_i[1]].x, y1 = sl[two_i[1]].y;
    int mid = (two_sx[0] + two_sx[1]) / 2;
    const char *what = two_slide_what(mid);
    if (!what) return;
    int step = two_slide_step_px();
    long long now = now_ms();
    if (!two_slide_active) {
        int dir = two_is_vertical_slide(two_sx[0], two_sy[0], x0, y0, two_sx[1], two_sy[1], x1, y1, step);
        if (dir) {
            two_slide_active = 1;
            two_slide_ay = (y0 + y1) / 2;
            two_slide_last = now;
            two_slide_steps = 1;
            action(what, dir > 0 ? "+" : "-");
        }
        return;
    }
    int ay = (y0 + y1) / 2;
    int delta = ay - two_slide_ay;
    long long throttle = two_slide_steps <= 1 ? 180 : 140;
    if (abs(delta) >= step && now - two_slide_last >= throttle) {
        two_slide_ay = ay;
        two_slide_last = now;
        two_slide_steps++;
        action(what, delta < 0 ? "+" : "-");
    }
}
static void two_finger_end(void)
{
    if (two_done) return;
    if (two_slide_active) { two_done = 1; return; }
    /* classify by the movement of the first two fingers */
    long long dur = now_ms() - two_t0;
    int dx0 = sl[two_i[0]].x - two_sx[0], dy0 = sl[two_i[0]].y - two_sy[0];
    int dx1 = sl[two_i[1]].x - two_sx[1], dy1 = sl[two_i[1]].y - two_sy[1];
    int dx = abs(dx1) + abs(dy1) > abs(dx0) + abs(dy0) ? dx1 : dx0;
    int dy = abs(dx1) + abs(dy1) > abs(dx0) + abs(dy0) ? dy1 : dy0;
    int mid = (two_sx[0] + two_sx[1]) / 2;
    if (two_diag) {                         /* moved or held: nothing (never the page refresh of the plain two-finger tap); 2 s = invert as before */
        if (abs(dx) < 60 && abs(dy) < 60 && dur < 1200) action("shot", NULL);
        two_done = 1;
        return;
    }
    if (abs(dx) < 60 && abs(dy) < 60) {
        if (dur >= 2000) { if (G_TWO_LONG) action("invert", NULL); }
        else if (dur < 500) { if (G_TWO_TAP) action("clear", NULL); }
    } else if (((dx0 > 0 && dx1 > 0) || (dx0 < 0 && dx1 < 0))
               && abs(dx0 + dx1) > abs(dy0 + dy1) * 2 && abs((dx0 + dx1) / 2) > 200) {
        if (!G_TWO_BACK) { two_done = 1; return; }
        logf_("two-finger horizontal swipe -> back");
        back_key();
    } else if (G_TWO_SLIDE) {
        int dir = two_is_vertical_slide(two_sx[0], two_sy[0], sl[two_i[0]].x, sl[two_i[0]].y,
                                        two_sx[1], two_sy[1], sl[two_i[1]].x, sl[two_i[1]].y, 120);
        const char *what = dir ? two_slide_what(mid) : NULL;
        if (what) action(what, dir > 0 ? "+" : "-");
    }
    two_done = 1;
}

/* source ranges of the position axes: drivers report one past the advertised maximum at an edge (fts_ts / ili211x take
   the panel size as the maximum; cyttsp4 mirrors an axis as max - v, giving 1..max+1 on PW3 / Oasis 1), and Android 7
   drops a touch-down outside the range. Unrotated events are clamped to the source range, rotated ones in rot_event. */
static int sx_min = 0, sx_max = -1, sy_min = 0, sy_max = -1;

static int x_needs_scale(void)
{
    return sx_max > sx_min && (sx_min != 0 || (sx_max != PW - 1 && sx_max != PW && sx_max != VW - 1 && sx_max != VW));
}
static int y_needs_scale(void)
{
    return sy_max > sy_min && (sy_min != 0 || (sy_max != PH - 1 && sy_max != PH));
}
static int scale_axis(int v, int smin, int smax, int dmax)
{
    if (v < smin) v = smin;
    else if (v > smax) v = smax;
    if (dmax <= 0) return 0;
    long long num = (long long)(v - smin) * dmax;
    long long den = (long long)(smax - smin);
    int out = (int)((num + den / 2) / den);
    if (out < 0) out = 0;
    else if (out > dmax) out = dmax;
    return out;
}

static int raw_to_log_x(int v)
{
    if (ROT_ON || !x_needs_scale()) return v;
    return scale_axis(v, sx_min, sx_max, W - 1);
}
static int raw_to_log_y(int v)
{
    if (ROT_ON || !y_needs_scale()) return v;
    return scale_axis(v, sy_min, sy_max, H - 1);
}
static int log_to_raw_x(int v)
{
    if (ROT_ON || !x_needs_scale()) return v;
    return sx_min + scale_axis(v, 0, (VW > 0 ? VW : W) - 1, sx_max - sx_min);
}
static int log_to_raw_y(int v)
{
    if (ROT_ON || !y_needs_scale()) return v;
    return sy_min + scale_axis(v, 0, (PH > 0 ? PH : H) - 1, sy_max - sy_min);
}

/* panel coordinates -> logical ones. A rotation by a multiple of 90 degrees maps each panel axis onto one logical axis,
   possibly flipped, so every event is rewritten on its own (code and value), no state is needed. */
static void rot_event(struct input_event *e, int from_hw)
{
    if ((!ROT && !ROT_ON) || e->type != EV_ABS) return;
    int isx = e->code == ABS_MT_POSITION_X || e->code == ABS_X;
    int isy = e->code == ABS_MT_POSITION_Y || e->code == ABS_Y;
    if (!isx && !isy) return;
    int mt = e->code == ABS_MT_POSITION_X || e->code == ABS_MT_POSITION_Y;
    int cx = mt ? ABS_MT_POSITION_X : ABS_X, cy = mt ? ABS_MT_POSITION_Y : ABS_Y;
    int v = e->value;
    if (!ROT_ON && ROT == 180) {
        if (from_hw && isx && x_needs_scale()) {
            e->value = sx_max + sx_min - v;
            if (e->value < sx_min) e->value = sx_min;
            else if (e->value > sx_max) e->value = sx_max;
            return;
        }
        if (from_hw && isy && y_needs_scale()) {
            e->value = sy_max + sy_min - v;
            if (e->value < sy_min) e->value = sy_min;
            else if (e->value > sy_max) e->value = sy_max;
            return;
        }
    }
    if (ROT_ON && from_hw) {
        /* virtual touch screen uses logical pixel ranges 0..W-1 / 0..H-1: normalize raw panel axes first */
        if (isx && x_needs_scale()) v = scale_axis(v, sx_min, sx_max, VW - 1);
        else if (isy && y_needs_scale()) v = scale_axis(v, sy_min, sy_max, PH - 1);
    }
    switch (ROT) {
    case 0:   e->value = v; break;
    case 90:  if (isx) { e->code = cy; e->value = VW - 1 - v; } else { e->code = cx; e->value = v; } break;
    case 180: if (isx) e->value = VW - 1 - v; else e->value = PH - 1 - v; break;
    case 270: if (isx) { e->code = cy; e->value = v; } else { e->code = cx; e->value = PH - 1 - v; } break;
    }
    /* the drivers report one past the last pixel (fts_ts / ili211x: 0..1272 on a 1272 panel, display-coords in the dts),
       which turned into -1 here; keep every value inside the logical picture */
    int lim = (e->code == ABS_MT_POSITION_X || e->code == ABS_X) ? W - 1 : H - 1;
    if (e->value < 0) e->value = 0;
    else if (e->value > lim) e->value = lim;
    if (!ROT_ON && !from_hw) {
        if (e->code == ABS_MT_POSITION_X || e->code == ABS_X) e->value = log_to_raw_x(e->value);
        else if (e->code == ABS_MT_POSITION_Y || e->code == ABS_Y) e->value = log_to_raw_y(e->value);
    }
}
static void clamp_event(struct input_event *e)
{
    if (e->type != EV_ABS) return;
    if ((e->code == ABS_MT_POSITION_X || e->code == ABS_X) && sx_max > sx_min) {
        if (e->value < sx_min) e->value = sx_min; else if (e->value > sx_max) e->value = sx_max;
    } else if ((e->code == ABS_MT_POSITION_Y || e->code == ABS_Y) && sy_max > sy_min) {
        if (e->value < sy_min) e->value = sy_min; else if (e->value > sy_max) e->value = sy_max;
    }
}
static void rot_frame(struct input_event *fr, int n, int from_hw)
{
    if (md == IDLE) gconf_load();          /* a live 0 <-> 180 switch takes effect between touches (only stats the file) */
    if (!ROT && !ROT_ON) {
        for (int i = 0; i < n; i++) {
            if (!from_hw && fr[i].type == EV_ABS) {
                if (fr[i].code == ABS_MT_POSITION_X || fr[i].code == ABS_X) fr[i].value = log_to_raw_x(fr[i].value);
                else if (fr[i].code == ABS_MT_POSITION_Y || fr[i].code == ABS_Y) fr[i].value = log_to_raw_y(fr[i].value);
            }
            clamp_event(&fr[i]);
        }
        return;
    }
    for (int i = 0; i < n; i++) rot_event(&fr[i], from_hw);
}

/* PENDING (one finger, inside the two-finger window): did it move more than PASS_PX (scaled to the panel width) from
   where it landed? Then it is a drag and is released to Android at once. 0 = always wait the whole window (old way). */
static int active_slot(void)
{
    if (cur_slot >= 0 && cur_slot < MAXSLOT && sl[cur_slot].active) return cur_slot;
    for (int i = 0; i < MAXSLOT; i++) if (sl[i].active) return i;
    return cur_slot;
}

static int pending_moved(void)
{
    if (PASS_PX <= 0 || count_active() != 1) return 0;
    const struct slot *s = &sl[active_slot()];
    if (!s->active || s->sx < 0 || s->sy < 0) return 0;
    int thr = PASS_PX * (PW ? PW : W) / 1272;
    if (thr < 4) thr = 4;
    return abs(s->x - s->sx) > thr || abs(s->y - s->sy) > thr;
}

/* #149：从屏幕顶上往下拉面板时，起手常常落在顶边窄条（EDGE_TOP，默认约 4 mm）稍下面一点：以前这样的触摸直接交给应用，
   微信读书书架顶上的搜索栏就被点开了（“下拉面板很容易误触搜索栏”）。在本来就要等的判断窗口里（PENDING），起手在窄条下方
   2.5 倍高度以内、手指已经明显往下走（比左右多）的，也当成顶边下拉；没往下走的照常交给应用，普通点击不受影响。 */
static int near_top_pull(void)
{
    if (count_active() != 1) return 0;
    const struct slot *s = &sl[active_slot()];
    if (!s->active || s->sx < 0 || s->sy < 0) return 0;
    int et = EDGE_TOP >= 0 ? EDGE_TOP : EDGE;
    if (s->sy >= et * 5 / 2) return 0;
    int dy = s->y - s->sy, dx = abs(s->x - s->sx);
    int thr = PASS_PX * (PW ? PW : W) / 1272;
    if (thr < 4) thr = 4;
    return dy > thr && dy > dx;
}

static int edge_hold_for(enum mode m, int dy)
{
    if (m != EDGE_T) return EDGE_HOLD_MS;
    int top_hold = EDGE_HOLD_MS < 250 ? 250 : EDGE_HOLD_MS;
    if (dy > 12) return top_hold > 500 ? top_hold : 500;
    return top_hold;
}

static void handle_frame(struct input_event *fr, int n)
{
    touch_ts_bump();
    /* update state from the frame's events */
    int down_edge = 0;
    int tlp_s[8], tlp_c[8], tlp_v[8], ntlp = 0;   /* 点按记录：这一帧的压力 / TOUCH_MAJOR（哪个 slot 要等下面才知道） */
    for (int i = 0; i < n; i++) {
        struct input_event *e = &fr[i];
        if (e->type == EV_ABS) {
            if (e->code == ABS_MT_SLOT) { slot_ign = !(e->value >= 0 && e->value < MAXSLOT); if (!slot_ign) cur_slot = e->value; }
            else if (slot_ign) continue;   /* a slot we do not track: Android still gets the events, the gestures ignore it */
            else if ((e->code == ABS_MT_PRESSURE || e->code == ABS_MT_TOUCH_MAJOR) && ntlp < 8) { tlp_s[ntlp] = cur_slot; tlp_c[ntlp] = e->code; tlp_v[ntlp++] = e->value; }
            else if ((sl[cur_slot].tl = now_ms()), e->code == ABS_MT_TRACKING_ID) {
                if (e->value >= 0) { sl[cur_slot].active = 1; sl[cur_slot].t0 = now_ms(); sl[cur_slot].sx = sl[cur_slot].sy = -1; }
                else sl[cur_slot].active = 0;
            } else if (e->code == ABS_MT_POSITION_X) { sl[cur_slot].rx = e->value; int lx = raw_to_log_x(e->value); sl[cur_slot].x = lx; if (sl[cur_slot].sx < 0) sl[cur_slot].sx = lx; }
            else if (e->code == ABS_MT_POSITION_Y) { sl[cur_slot].ry = e->value; int ly = raw_to_log_y(e->value); sl[cur_slot].y = ly; if (sl[cur_slot].sy < 0) sl[cur_slot].sy = ly; }
        }
    }
    int active = count_active();
    if (pen_owns) {                   /* the pen is in range: palm rejection (see the header). The slots are still tracked
                                         above, so fingers resting now are swallowed until they lift */
        md = active ? SWALLOW : IDLE; nheld = 0; prev_any = active != 0; tl.on = 0;
        return;
    }
    int lifted_all = (!active && prev_any);
    /* 点按记录（S19，见 tl_end）：第一根手指落下时开始，每帧更新，最后一根抬起时写一行 */
    if (active && !prev_any) { int s0 = active_slot(); tl_begin(s0 >= 0 && s0 < MAXSLOT ? s0 : 0); }
    if (tl.on) {
        struct slot *z = &sl[tl.slot];
        tl.nfr++;
        if (active > tl.fingers) tl.fingers = active;
        if (tl.sx < 0 && z->sx >= 0 && z->sy >= 0) { tl.sx = z->sx; tl.sy = z->sy; }
        tl.x = z->x; tl.y = z->y;
        if (tl.sx >= 0) { int d = abs(z->x - tl.sx) > abs(z->y - tl.sy) ? abs(z->x - tl.sx) : abs(z->y - tl.sy); if (d > tl.maxd) tl.maxd = d; }
        for (int i = 0; i < ntlp; i++) {
            if (tlp_s[i] != tl.slot) continue;
            if (tlp_c[i] == ABS_MT_TOUCH_MAJOR) { if (tlp_v[i] > tl.mjmax) tl.mjmax = tlp_v[i]; continue; }
            if (tl.pmax < 0 || tlp_v[i] > tl.pmax) tl.pmax = tlp_v[i];
            if (tl.pmin < 0 || tlp_v[i] < tl.pmin) tl.pmin = tlp_v[i];
            if (tlp_v[i] <= 0 && z->active) tl.p0++;
        }
    }
    (void)down_edge;
    if (active) host_frozen = 0;      /* the panel is in use again: never leave the keys off if a "reset thaw" got lost */
    if (active && !prev_any) {        /* first finger down: thaw + boost + prime epd before anything else */
        idle_thaw();                  /* the container first: the frame below goes to its input reader */
        if (md != IDLE) gconf_load(); /* rot_frame() already loaded gconf when md == IDLE */
        boost_begin();
        boost_until = 0;              /* held while a finger is down */
        scroll_sent = 0;
        epd_cmd("TOUCH\n");           /* prime epd last_input_ms on finger-down so fast_page / settle bypass fires immediately */
    } else if (lifted_all) {
        if (boost_on) boost_until = now_ms() + BOOST_MS;
        epd_cmd("TOUCH\n");          /* an input event: the bridge counts only page turns that follow one (FLIPINPUT) */
    }
    prev_any = active != 0;
    /* Panels without BTN_TOUCH (some 5.19.5 PW6, KT5 / KT6 pt_mt): uout() sends it with the frames Android gets. It used
       to be written here for every touch, also for touches a gesture held or swallowed (a BTN_TOUCH 1 with no contact). */
    if (TOUCH_DEBUG) {
        static int prev_active = 0;
        if (active != prev_active) {
            logf_("touch active %d->%d slot%d x=%d y=%d start=%d,%d", prev_active, active, cur_slot, sl[cur_slot].x, sl[cur_slot].y, sl[cur_slot].sx, sl[cur_slot].sy);
            prev_active = active;
        }
    }

    int gest = GESTURES && !(FLAGF && access(FLAGF, F_OK) == 0);

    static int poke_due = 0;
    if (active == 0 && poke_due) { poke_due = 0; action("poke", NULL); }

    if (gest && G_DIAG_SHOT && active == 2 && (md == IDLE || ((md == PENDING || md == PASS || md == EDGE_B || md == EDGE_T
        || md == EDGE_FWD || md == TZ) && !corner_fired && now_ms() - t_down <= DIAG_MS)) && diag_touch()) {
        if (md == IDLE) t_down = now_ms();
        else if (out_any()) cancel_to_android();   /* the first finger was already on its way to Android: take it back */
        nheld = 0; two_done = 0; corner_fired = 0;
        md = TWO; two_t0 = now_ms();
        two_begin();
        two_diag = 1;
    } else switch (md) {
    case IDLE:
        dz_on = 0;
        if (active >= 1) {
            int as = active_slot();
            if (as < 0 || as >= MAXSLOT) as = 0;
            int sx = sl[as].sx >= 0 ? sl[as].sx : sl[as].x, sy = sl[as].sy >= 0 ? sl[as].sy : sl[as].y;
            /* bottom-edge swipe-up: when foreground app is in G_BACK_EXCLUDE (e.g. WeRead),
               pass all bottom-edge swipes straight through to the app (including thirds mode middle=home)
               so swiping up for the app's bottom toolbar never kicks the user back to the launcher. */
            int kb_bypass = kb_guard_active(sy);
            int excl = back_excluded();
            int eb = !kb_bypass && EDGE_BACK && G_EDGE_BACK && !excl && active == 1 && sy > H - EDGE;
            long long now = now_ms();
            /* keep the Kindle from sleeping while the screen is being used; defer fork/exec until lift so touch-down has 0 delay */
            if (now - last_poke > 20000) { last_poke = now; poke_due = 1; }
            /* tap zones (per app, see the header): one finger outside the top / bottom edge strips. Also with the
               gestures off: the user asked for it for this app. Nothing is read when no app has tap zones */
            int tz = active == 1 && !eb && !(gest && G_EDGE_PANEL && sy < (EDGE_TOP >= 0 ? EDGE_TOP : EDGE)) && tz_check(sx, sy);
            /* gestures off: everything goes to Android except a swipe that starts in the bottom edge (back stays) */
            if (!gest && !eb && !tz) { for (int i = 0; i < n; i++) forward(&fr[i]); break; }
            t_down = now;
            for (int i = 0; i < n && nheld < MAXEV; i++) held[nheld++] = fr[i];
            corner_fired = 0;
            two_done = 0;
            eb_third = -1;
            if (eb && gest && G_EDGE_THIRDS) {
                int t = sx < W / 3 ? 0 : sx >= W - W / 3 ? 2 : 1;
                if (eb_none(t) && eb_none(3)) eb = 0;   /* nothing bound here: an ordinary touch for Android */
                else eb_third = t;
            }
            if (active >= 2 && (!two_any() || kb_bypass)) {    /* every two-finger gesture off or IME/typing active: Android gets them */
                flush_held(); md = PASS;
            } else if (active >= 2) {       /* both fingers landed in the same frame */
                nheld = 0;
                md = TWO; two_t0 = now_ms();
                two_begin();
            } else if (eb) md = EDGE_B;
            else if (gest && G_EDGE_PANEL && sy < (EDGE_TOP >= 0 ? EDGE_TOP : EDGE)) md = EDGE_T;
            else if (tz) { md = TZ; tz_slot = as; tl.tz = 1; if (TOUCH_DEBUG) logf_("tap zone: %s at %d,%d", tz_side == 1 ? "left side" : tz_side == 2 ? "right side" : "full screen", sx, sy); }
            else if (!two_any() || kb_bypass) {          /* zero-wait pass-through to Android */
                flush_held(); md = PASS;
            } else md = PENDING;
            (void)sx;
        } else {
            if (lifted_all && sl[cur_slot].sx >= 0 && now_ms() - sl[cur_slot].t0 < 800)
                emit_tap_dir(sl[cur_slot].sx, sl[cur_slot].sy, sl[cur_slot].x - sl[cur_slot].sx, sl[cur_slot].y - sl[cur_slot].sy);
            for (int i = 0; i < n; i++) forward(&fr[i]);
        }
        break;
    case PENDING:
        if (active >= 2 && (!two_any() || kb_two_thumb_typing())) {
            for (int i = 0; i < n && nheld < MAXEV; i++) held[nheld++] = fr[i];
            flush_held(); md = PASS;
        } else if (active >= 2) {
            nheld = 0;                      /* two fingers: swallow what we held */
            md = TWO; two_t0 = now_ms();
            two_begin();
        } else if (active == 0) {
            if (sl[cur_slot].sx >= 0 && now_ms() - t_down < 800)
                emit_tap_dir(sl[cur_slot].sx, sl[cur_slot].sy, sl[cur_slot].x - sl[cur_slot].sx, sl[cur_slot].y - sl[cur_slot].sy);
            for (int i = 0; i < n && nheld < MAXEV; i++) held[nheld++] = fr[i];
            flush_held(); md = IDLE;
        } else if (gest && G_EDGE_PANEL && near_top_pull()) {
            /* #149: just below the top strip and already pulling down: same as a touch that started in the strip */
            for (int i = 0; i < n && nheld < MAXEV; i++) held[nheld++] = fr[i];
            md = EDGE_T;
        } else if (now_ms() - t_down >= WINDOW_MS || pending_moved()) {
            /* the window ran out, or the finger already moved past the touch slop (a drag, not the first finger of a
               two-finger gesture): Android gets it now instead of after the whole window */
            for (int i = 0; i < n && nheld < MAXEV; i++) held[nheld++] = fr[i];
            flush_held(); md = PASS;
        } else {
            for (int i = 0; i < n && nheld < MAXEV; i++) held[nheld++] = fr[i];
        }
        break;
    case PASS: {
        dz_forward(fr, n);
        if (active >= 2) {                  /* a second finger arriving late: let Android have it (pinch etc.) */
        }
        if (active == 0) {
            /* remember the gesture direction for the next page change: horizontal swipe -> left/right,
               vertical swipe -> up/down, short tap -> left 1/3 prev (right), right 2/3 next (left) */
            if (!corner_fired && sl[cur_slot].sx >= 0 && now_ms() - t_down < 800) {
                emit_tap_dir(sl[cur_slot].sx, sl[cur_slot].sy, sl[cur_slot].x - sl[cur_slot].sx, sl[cur_slot].y - sl[cur_slot].sy);
            }
            md = IDLE;
            break;
        }
        const char *cn;
        if (!corner_fired && CORNER_MS > 0 && active == 1 && now_ms() - t_down >= CORNER_MS) {
            int as = active_slot();
            int sx = sl[as].sx >= 0 ? sl[as].sx : sl[as].x, sy = sl[as].sy >= 0 ? sl[as].sy : sl[as].y;
            if (sl[as].active && in_corner(sl[as].x, sl[as].y, &cn)
                && abs(sl[as].x - sx) < 40 && abs(sl[as].y - sy) < 40) {
                corner_fired = 1;
                cancel_to_android();
                action(cn, NULL);
                md = SWALLOW;
            }
        }
        break;
    }
    case EDGE_B:
    case EDGE_T: {
        /* a touch that starts in the top/bottom edge strip is held for EDGE_HOLD_MS: if it turns into the edge swipe (back / panel)
           it is swallowed, otherwise Android gets it -- a plain tap there must still work */
        if (active >= 2 && !corner_fired) {
            if (gest && two_any() && now_ms() - t_down <= WINDOW_MS && !kb_two_thumb_typing()) {
                nheld = 0;
                md = TWO; two_t0 = now_ms();
                two_begin();
            } else {
                for (int i = 0; i < n && nheld < MAXEV; i++) held[nheld++] = fr[i];
                flush_held();
                md = PASS;
            }
            break;
        }
        int as = active == 1 ? active_slot() : cur_slot;
        int sx = sl[as].sx >= 0 ? sl[as].sx : sl[as].x;
        int sy = sl[as].sy >= 0 ? sl[as].sy : sl[as].y;
        int dx = sl[as].x - sx;
        int dy = sl[as].y - sy;
        int swipe = !corner_fired && ((md == EDGE_B && dy < -EDGE_SWIPE) || (md == EDGE_T && dy > EDGE_SWIPE)) && abs(dy) > abs(dx);
        if (active == 0) {
            if (swipe) {                    /* a fast flick that ended before the swipe was seen while held */
                corner_fired = 1;
                if (md == EDGE_B) eb_swipe(1); else action("panel", NULL);
            } else if (!corner_fired) {     /* a tap: deliver the held press and this release to Android */
                for (int i = 0; i < n && nheld < MAXEV; i++) held[nheld++] = fr[i];
                flush_held();
            }
            md = IDLE; nheld = 0;
        } else if (swipe) {
            corner_fired = 1;               /* fire as soon as the swipe is long enough; the held press never reaches Android */
            nheld = 0;
            if (md == EDGE_B) eb_swipe(0);  /* thirds with a hold action: armed (EDGE_ARM) until lift / hold */
            else { action("panel", NULL); md = SWALLOW; }
        } else if (!corner_fired) {
            for (int i = 0; i < n && nheld < MAXEV; i++) held[nheld++] = fr[i];
            if (md == EDGE_T && ((abs(dx) > 12 && abs(dx) > abs(dy)) || dy < -12)) {
                /* horizontal or upward drag in top toolbar: bail out immediately to Android */
                flush_held();
                md = PASS;
            } else if (now_ms() - t_down >= edge_hold_for(md, dy) || nheld >= MAXEV - 8) {
                flush_held();              /* not a gesture (yet): Android gets the press, the rest of the touch is forwarded */
                edge_kind = md;
                md = EDGE_FWD;
            }
        }
        break;
    }
    case EDGE_FWD: {
        int as = active == 1 ? active_slot() : cur_slot;
        int sx = sl[as].sx >= 0 ? sl[as].sx : sl[as].x;
        int sy = sl[as].sy >= 0 ? sl[as].sy : sl[as].y;
        int dx = sl[as].x - sx;
        int dy = sl[as].y - sy;
        int swipe = !corner_fired && ((edge_kind == EDGE_B && dy < -EDGE_SWIPE) || (edge_kind == EDGE_T && dy > EDGE_SWIPE)) && abs(dy) > abs(dx);
        /* #211: a press near the top that stays put first and only then moves down is a long press -- WeRead's highlight
           (select text, drag the handle down) -- not a pull for the panel. A real pull starts moving right away. */
        if (swipe && edge_kind == EDGE_T && now_ms() - t_down > TOP_LATE_MS) swipe = 0;
        if (swipe) {
            corner_fired = 1;               /* the swipe turned out to be a gesture after all: take the touch back from Android */
            cancel_to_android();
            md = active == 0 ? IDLE : SWALLOW;
            if (edge_kind == EDGE_B) eb_swipe(active == 0);   /* may arm (md = EDGE_ARM) when still down */
            else action("panel", NULL);
            break;
        }
        dz_forward(fr, n);
        if (active == 0) { md = IDLE; break; }
        {
            /* corner long press also for touches that started inside the top/bottom edge strip (they are in EDGE_FWD,
               not PASS): same rule as below -- one finger, held >= CORNER_MS, moved < 40 px */
            const char *ecn;
            if (!corner_fired && CORNER_MS > 0 && active == 1 && sl[as].active && now_ms() - t_down >= CORNER_MS
                && in_corner(sl[as].x, sl[as].y, &ecn) && abs(dx) < 40 && abs(dy) < 40) {
                corner_fired = 1;
                cancel_to_android();
                action(ecn, NULL);
                md = SWALLOW;
            }
        }
        break;
    }
    case TWO:
        if (active == 0) { two_finger_end(); md = IDLE; nheld = 0; }
        else {
            if (!two_done && !two_diag && G_TWO_SLIDE && active >= 2 && sl[two_i[0]].active && sl[two_i[1]].active)
                two_slide_tick();
            if (!two_done && !two_slide_active && G_TWO_LONG && active >= 2 && sl[two_i[0]].active && sl[two_i[1]].active
                && now_ms() - two_t0 >= 2000
                && abs(sl[two_i[0]].x - two_sx[0]) < 60 && abs(sl[two_i[0]].y - two_sy[0]) < 60
                && abs(sl[two_i[1]].x - two_sx[1]) < 60 && abs(sl[two_i[1]].y - two_sy[1]) < 60) {
                action("invert", NULL); two_done = 1;       /* long press fires while both fingers are still down and still */
            }
        }
        break;
    case SWALLOW:
        if (active == 0) md = IDLE;
        break;
    case TZ: {
        /* a single finger in a tap zone (see the header): a short still tap -> the page key, anything else -> Android */
        const struct slot *z = &sl[tz_slot];
        int moved = z->sx >= 0 && z->sy >= 0 && (abs(z->x - z->sx) > tz_slop() || abs(z->y - z->sy) > tz_slop());
        int late = now_ms() - t_down >= G_TZ_MS;
        if (active >= 2) {                  /* a second finger: exactly what PENDING does with it */
            n_tz_pass++;
            if (gest && two_any()) { nheld = 0; md = TWO; two_t0 = now_ms(); two_begin(); }
            else { for (int i = 0; i < n && nheld < MAXEV; i++) held[nheld++] = fr[i]; flush_held(); md = PASS; }
        } else if (active == 0) {
            if (!moved && !late) {          /* the tap: Android never sees it */
                nheld = 0; md = IDLE; n_tz++;
                logf_("tap zone: %s tap -> key %d (%s page)", tz_side == 1 ? "left" : tz_side == 2 ? "right" : "full-screen", tz_code, tz_dn ? "next" : "previous");
                epd_dir(tz_dn ? 2 : 3);
                if (tl.on) snprintf(tl.act, sizeof(tl.act), "tz-%s:%d", tz_dn ? "next" : "prev", tz_code);
                key_tap(tz_code);
            } else {                        /* drifted / slow at the very end: the touch as it was */
                n_tz_pass++;
                if (z->sx >= 0 && now_ms() - t_down < 800) emit_tap_dir(z->sx, z->sy, z->x - z->sx, z->y - z->sy);
                for (int i = 0; i < n && nheld < MAXEV; i++) held[nheld++] = fr[i];
                flush_held(); md = IDLE;
            }
        } else if (gest && G_EDGE_PANEL && near_top_pull()) {
            for (int i = 0; i < n && nheld < MAXEV; i++) held[nheld++] = fr[i];
            md = EDGE_T;                    /* #149 as in PENDING: just below the top strip and pulling down */
        } else {
            for (int i = 0; i < n && nheld < MAXEV; i++) held[nheld++] = fr[i];
            if (moved || late || nheld >= MAXEV - 8) {   /* a drag or a long press: Android gets it from here on */
                n_tz_pass++;
                if (TOUCH_DEBUG) logf_("tap zone: %s, to Android", moved ? "moved" : "held");
                flush_held(); md = PASS;
            }
        }
        break;
    }
    case EDGE_ARM:
        eb_armed(active, 1);
        break;
    }
    /* scroll hint + velocity (VEL <px/s> normalized to 1272px width, rate-limited to 50 ms) */
    static int vel_lx = -1, vel_ly = -1;
    static long long vel_t = 0;
    if (!scroll_sent && !dz_on && SCROLL_PX > 0 && active == 1 && (md == PASS || md == EDGE_FWD || md == IDLE)) {
        int as = active_slot();
        if (as >= 0 && as < MAXSLOT && sl[as].active) {
            int sx = sl[as].sx, sy = sl[as].sy;
            int thr = SCROLL_PX * PW / 1272;
            if (thr < 4) thr = 4;
            if (sx >= 0 && sy >= 0 && (abs(sl[as].x - sx) > thr || abs(sl[as].y - sy) > thr)) {
                epd_cmd("SCROLL 1\n"); scroll_sent = 1; n_scroll++;
                vel_lx = sl[as].x; vel_ly = sl[as].y; vel_t = now_ms();
                if (TOUCH_DEBUG) logf_("scroll begin (%d,%d -> %d,%d)", sx, sy, sl[as].x, sl[as].y);
            }
        }
    } else if (scroll_sent == 1 && active == 1 && (md == PASS || md == EDGE_FWD || md == IDLE)) {
        int as = active_slot();
        if (as >= 0 && as < MAXSLOT && sl[as].active) {
            long long nt = now_ms();
            if (vel_t > 0 && nt - vel_t >= 50) {
                long long dt = nt - vel_t;
                int dist = abs(sl[as].x - vel_lx) + abs(sl[as].y - vel_ly);
                int pw_norm = PW > 0 ? PW : 1272;
                int vel = (int)((long long)dist * 1000LL * 1272LL / (dt * pw_norm));
                char vbuf[32];
                snprintf(vbuf, sizeof(vbuf), "VEL %d\n", vel);
                epd_cmd(vbuf);
                vel_lx = sl[as].x; vel_ly = sl[as].y; vel_t = nt;
            } else if (vel_t == 0) {
                vel_lx = sl[as].x; vel_ly = sl[as].y; vel_t = nt;
            }
        }
    }
    if (scroll_sent && (active == 0 || active >= 2 || md == SWALLOW || md == TWO || md == EDGE_ARM)) { epd_cmd("SCROLL 0\n"); scroll_sent = active ? 2 : 0; vel_t = 0; vel_lx = -1; vel_ly = -1; }
    if (lifted_all && tl.on && tl.sx >= 0 && tl.sy >= 0) {
        kb_note_tap(tl.sx, tl.sy, tl.x - tl.sx, tl.y - tl.sy, now_ms() - tl.t0, tl.fingers);
    }
    if (lifted_all) tl_end();
    android_check();
}

/* ---- protocol A / single touch -> slots (see the header). Only used when the source is not protocol B. ---- */
struct acon { int x, y, major, pres, tid; };   /* one contact of the frame being read; -1 = not sent */
static struct aslot { int used, tid, x, y, major, pres, id; } as_[MAXSLOT];
static int a_next_id = 1;
static int st_btn = 0, st_x = -1, st_y = -1, st_pres = -1;   /* single touch: the last values the driver sent */

/* turn one source frame (ending in SYN_REPORT) into protocol-B events in out[]; returns the count (0: nothing changed) */
static int normalize_frame(const struct input_event *in, int n, struct input_event *out, int max)
{
    struct acon c[MAXSLOT], cur = { -1, -1, -1, -1, -1 };
    int nc = 0, btn_up = 0, nout = 0, any = 0;
    struct input_event other[64];
    int nother = 0;
    struct input_event tmpl;                         /* the SYN_REPORT: every generated event carries its time stamp */
    memset(&tmpl, 0, sizeof(tmpl));
    if (n) tmpl = in[n - 1];
    for (int i = 0; i < n; i++) {
        const struct input_event *e = &in[i];
        if (e->type == EV_SYN && e->code == SYN_MT_REPORT) {
            if (any && nc < MAXSLOT) c[nc++] = cur;
            cur = (struct acon){ -1, -1, -1, -1, -1 }; any = 0;
        } else if (e->type == EV_SYN) {
            continue;                                  /* SYN_REPORT: added at the end; SYN_DROPPED: ignore */
        } else if (e->type == EV_ABS && src_proto == PROTO_A && e->code >= ABS_MT_TOUCH_MAJOR) {
            any = 1;
            if (e->code == ABS_MT_POSITION_X) cur.x = e->value;
            else if (e->code == ABS_MT_POSITION_Y) cur.y = e->value;
            else if (e->code == ABS_MT_TOUCH_MAJOR) cur.major = e->value;
            else if (e->code == ABS_MT_PRESSURE) cur.pres = e->value;
            else if (e->code == ABS_MT_TRACKING_ID) cur.tid = e->value;
        } else if (e->type == EV_ABS && (e->code == ABS_X || e->code == ABS_Y || e->code == ABS_PRESSURE)) {
            if (src_proto == PROTO_ST) {
                if (e->code == ABS_X) st_x = e->value; else if (e->code == ABS_Y) st_y = e->value; else st_pres = e->value;
            }                                          /* A: the driver's single-touch copy, the slots replace it */
        } else {
            if (e->type == EV_KEY && e->code == BTN_TOUCH) {
                if (!e->value) btn_up = 1;
                if (src_proto == PROTO_ST) st_btn = e->value;
            }
            if (nother < 64) other[nother++] = *e;
        }
    }
    if (any && nc < MAXSLOT) c[nc++] = cur;            /* last contact without its SYN_MT_REPORT */
    if (src_proto == PROTO_ST) {
        nc = 0;
        int down = src_btn_touch ? st_btn : st_pres > 0;
        if (down && st_x >= 0 && st_y >= 0) { c[0] = (struct acon){ st_x, st_y, -1, st_pres, 0 }; nc = 1; }
    } else {
        int k = 0;                                     /* pressure 0 = lifted; BTN_TOUCH 0 = everything lifted */
        for (int i = 0; i < nc; i++) if (!btn_up && c[i].pres != 0) c[k++] = c[i];
        nc = k;
    }
    /* match contacts to the slots of the previous frame */
    int cslot[MAXSLOT], taken[MAXSLOT];
    memset(taken, 0, sizeof(taken));
    for (int i = 0; i < nc; i++) cslot[i] = -1;
    for (int i = 0; i < nc; i++)                       /* by the driver's tracking id */
        if (c[i].tid >= 0)
            for (int s = 0; s < MAXSLOT; s++)
                if (as_[s].used && !taken[s] && as_[s].tid == c[i].tid) { cslot[i] = s; taken[s] = 1; break; }
    long lim = (long)(W > H ? W : H) / 3; lim *= lim;
    for (;;) {                                         /* the rest: nearest neighbour, closest pair first */
        long best = -1; int bi = -1, bs = -1;
        for (int i = 0; i < nc; i++) {
            if (cslot[i] >= 0) continue;
            int x = c[i].x, y = c[i].y;
            for (int s = 0; s < MAXSLOT; s++) {
                if (!as_[s].used || taken[s]) continue;
                if (c[i].tid >= 0 && as_[s].tid >= 0) continue;   /* both have ids and they differ: not the same finger */
                long dx = (x >= 0 ? x : as_[s].x) - as_[s].x, dy = (y >= 0 ? y : as_[s].y) - as_[s].y, d = dx * dx + dy * dy;
                if (d <= lim && (best < 0 || d < best)) { best = d; bi = i; bs = s; }
            }
        }
        if (bi < 0) break;
        cslot[bi] = bs; taken[bs] = 1;
    }
#define OUT(t, cd, v) do { if (nout < max - 1) { out[nout] = tmpl; out[nout].type = (t); out[nout].code = (cd); out[nout].value = (v); nout++; } } while (0)
    for (int s = 0; s < MAXSLOT; s++)                  /* fingers that are gone */
        if (as_[s].used && !taken[s]) {
            OUT(EV_ABS, ABS_MT_SLOT, s); OUT(EV_ABS, ABS_MT_TRACKING_ID, -1);
            as_[s].used = 0;
        }
    for (int i = 0; i < nc; i++) {
        int s = cslot[i], fresh = 0;
        if (s < 0) {                                   /* a new finger: the lowest free slot */
            for (s = 0; s < ASLOTS && (as_[s].used || taken[s]); s++) ;
            if (s >= ASLOTS) continue;
            if (c[i].x < 0 || c[i].y < 0) continue;    /* no position yet: wait for one */
            taken[s] = 1; fresh = 1;
            as_[s] = (struct aslot){ 1, c[i].tid, -1, -1, -1, -1, a_next_id };
            a_next_id = a_next_id >= 65535 ? 1 : a_next_id + 1;
        }
        struct aslot *a = &as_[s];
        int hdr = 0;
#define SLOTHDR() do { if (!hdr) { OUT(EV_ABS, ABS_MT_SLOT, s); hdr = 1; } } while (0)
        if (fresh) { SLOTHDR(); OUT(EV_ABS, ABS_MT_TRACKING_ID, a->id); }
        a->tid = c[i].tid;
        if (c[i].x >= 0 && c[i].x != a->x) { SLOTHDR(); OUT(EV_ABS, ABS_MT_POSITION_X, c[i].x); a->x = c[i].x; }
        if (c[i].y >= 0 && c[i].y != a->y) { SLOTHDR(); OUT(EV_ABS, ABS_MT_POSITION_Y, c[i].y); a->y = c[i].y; }
        if (c[i].major >= 0 && c[i].major != a->major) { SLOTHDR(); OUT(EV_ABS, ABS_MT_TOUCH_MAJOR, c[i].major); a->major = c[i].major; }
        if (src_proto == PROTO_A && c[i].pres >= 0 && c[i].pres != a->pres) { SLOTHDR(); OUT(EV_ABS, ABS_MT_PRESSURE, c[i].pres); a->pres = c[i].pres; }
#undef SLOTHDR
    }
    for (int i = 0; i < nother; i++) OUT(other[i].type, other[i].code, other[i].value);
    if (!nout) return 0;
    out[nout] = tmpl; out[nout].type = EV_SYN; out[nout].code = SYN_REPORT; out[nout].value = 0;
    return nout + 1;
#undef OUT
}

static int setup_uinput_touch(void)
{
    ufd = open("/dev/input/uinput", O_WRONLY | O_NONBLOCK | O_CLOEXEC);
    if (ufd < 0) ufd = open("/dev/uinput", O_WRONLY | O_NONBLOCK | O_CLOEXEC);
    if (ufd < 0) { perror("uinput"); return -1; }
    ioctl(ufd, UI_SET_EVBIT, EV_SYN);
    ioctl(ufd, UI_SET_EVBIT, EV_KEY);
    ioctl(ufd, UI_SET_KEYBIT, BTN_TOUCH);
    ioctl(ufd, UI_SET_EVBIT, EV_ABS);
    ioctl(ufd, UI_SET_PROPBIT, INPUT_PROP_DIRECT);
    static const int codes[] = { ABS_MT_SLOT, ABS_MT_TRACKING_ID, ABS_MT_POSITION_X, ABS_MT_POSITION_Y, ABS_MT_TOUCH_MAJOR, ABS_MT_PRESSURE };
    struct uinput_user_dev dev;
    memset(&dev, 0, sizeof(dev));
    snprintf(dev.name, UINPUT_MAX_NAME_SIZE, "veradroid-touch");
    dev.id.bustype = BUS_VIRTUAL; dev.id.vendor = 0x1d6b; dev.id.product = 0x0001; dev.id.version = 1;
    for (unsigned i = 0; i < sizeof(codes) / sizeof(codes[0]); i++) {
        struct input_absinfo ai;
        if (ioctl(tfd, EVIOCGABS(codes[i]), &ai) < 0) continue;       /* the source device does not have it */
        if (codes[i] == ABS_MT_POSITION_X) { sx_min = ai.minimum; sx_max = ai.maximum; }
        if (codes[i] == ABS_MT_POSITION_Y) { sy_min = ai.minimum; sy_max = ai.maximum; }
        if (codes[i] == ABS_MT_PRESSURE && ai.maximum > ai.minimum && ai.maximum > 0) out_pres_max = ai.maximum;
        ioctl(ufd, UI_SET_ABSBIT, codes[i]);
        dev.absmin[codes[i]] = ai.minimum; dev.absmax[codes[i]] = ai.maximum;
        if (ROT_ON && codes[i] == ABS_MT_POSITION_X) { dev.absmin[codes[i]] = 0; dev.absmax[codes[i]] = W - 1; }   /* logical pixels */
        if (ROT_ON && codes[i] == ABS_MT_POSITION_Y) { dev.absmin[codes[i]] = 0; dev.absmax[codes[i]] = H - 1; }
        fprintf(stderr, "abs %d: %d..%d\n", codes[i], dev.absmin[codes[i]], dev.absmax[codes[i]]);
    }
    if (src_proto != PROTO_B) {
        /* protocol A / single touch: the virtual device is protocol B (see the header). Position ranges: the source's MT
           axes (A) or ABS_X / ABS_Y (ST); logical pixels when rotated */
        struct input_absinfo ax, ay;
        int okx = ioctl(tfd, EVIOCGABS(src_proto == PROTO_A ? ABS_MT_POSITION_X : ABS_X), &ax) >= 0;
        int oky = ioctl(tfd, EVIOCGABS(src_proto == PROTO_A ? ABS_MT_POSITION_Y : ABS_Y), &ay) >= 0;
        if (!okx) { ax.minimum = 0; ax.maximum = W - 1; }
        if (!oky) { ay.minimum = 0; ay.maximum = H - 1; }
        sx_min = ax.minimum; sx_max = ax.maximum; sy_min = ay.minimum; sy_max = ay.maximum;
        const int syn[4] = { ABS_MT_SLOT, ABS_MT_TRACKING_ID, ABS_MT_POSITION_X, ABS_MT_POSITION_Y };
        const int smin[4] = { 0, 0, ROT_ON ? 0 : ax.minimum, ROT_ON ? 0 : ay.minimum };
        const int smax[4] = { ASLOTS - 1, 65535, ROT_ON ? W - 1 : ax.maximum, ROT_ON ? H - 1 : ay.maximum };
        for (int i = 0; i < 4; i++) {
            ioctl(ufd, UI_SET_ABSBIT, syn[i]);
            dev.absmin[syn[i]] = smin[i]; dev.absmax[syn[i]] = smax[i];
            fprintf(stderr, "abs %d: %d..%d (proto %s)\n", syn[i], smin[i], smax[i], src_proto == PROTO_A ? "A" : "ST");
        }
    } else if (ROT_ON) {
        /* single-touch panels (PW5 goodix: ABS_X / ABS_Y + BTN_TOUCH) are only run through here when rotated */
        static const int st[] = { ABS_X, ABS_Y, ABS_PRESSURE };
        for (unsigned i = 0; i < sizeof(st) / sizeof(st[0]); i++) {
            struct input_absinfo ai;
            if (ioctl(tfd, EVIOCGABS(st[i]), &ai) < 0) continue;
            ioctl(ufd, UI_SET_ABSBIT, st[i]);
            dev.absmin[st[i]] = st[i] == ABS_X || st[i] == ABS_Y ? 0 : ai.minimum;
            dev.absmax[st[i]] = st[i] == ABS_X ? W - 1 : st[i] == ABS_Y ? H - 1 : ai.maximum;
            fprintf(stderr, "abs %d: %d..%d\n", st[i], dev.absmin[st[i]], dev.absmax[st[i]]);
        }
    }
    if (write(ufd, &dev, sizeof(dev)) < 0) { perror("uinput write"); return -1; }
    if (ioctl(ufd, UI_DEV_CREATE) < 0) { perror("UI_DEV_CREATE"); return -1; }
    return 0;
}

static int setup_uinput_keys(void)
{
    kfd = open("/dev/input/uinput", O_WRONLY | O_NONBLOCK | O_CLOEXEC);
    if (kfd < 0) kfd = open("/dev/uinput", O_WRONLY | O_NONBLOCK | O_CLOEXEC);
    if (kfd < 0) return -1;
    ioctl(kfd, UI_SET_EVBIT, EV_KEY);
    ioctl(kfd, UI_SET_EVBIT, EV_SYN);
    static const int keys[] = { KEY_BACK, KEY_HOME, KEY_MENU, KEY_VOLUMEUP, KEY_VOLUMEDOWN, KEY_POWER, KEY_PAGEUP, KEY_PAGEDOWN, KEY_LEFT, KEY_RIGHT };
    for (unsigned i = 0; i < sizeof(keys) / sizeof(keys[0]); i++) ioctl(kfd, UI_SET_KEYBIT, keys[i]);
    struct uinput_user_dev dev;
    memset(&dev, 0, sizeof(dev));
    snprintf(dev.name, UINPUT_MAX_NAME_SIZE, "veradroid-keys");
    dev.id.bustype = BUS_VIRTUAL; dev.id.vendor = 0x1d6b; dev.id.product = 0x0002; dev.id.version = 1;
    if (write(kfd, &dev, sizeof(dev)) < 0) return -1;
    return ioctl(kfd, UI_DEV_CREATE);
}


/* "reset [why]" (--inject FIFO, the host around freezing / thawing the container) and SIGUSR1 / SIGUSR2: Android gets
   every contact lifted; a touch still on the panel is swallowed to its end (Android never saw it go down) */
static void touch_reset(const char *why)
{
    n_reset++;
    if (scroll_sent == 1) epd_cmd("SCROLL 0\n");
    scroll_sent = 0;
    prev_any = 0;
    dz_on = 0;
    int n = release_android(1, why);
    nheld = 0;
    md = count_active() ? SWALLOW : IDLE;
    logf_("reset (%s): %d contact(s) lifted in Android, %d finger(s) on the panel%s", why, n, count_active(), md == SWALLOW ? " (swallowed to the lift)" : "");
}
/* watchdog (see the header): runs on the poll tick */
static long long wd_last = 0;
static void stuck_watchdog(void)
{
    if (STUCK_MS <= 0 || paused || pen_owns) return;   /* the pen's contact is not the panel's: leave it alone */
    if (!out_any() && !count_active()) return;
    long long now = now_ms();
    if (now - last_hw_ms < STUCK_MS || now - wd_last < STUCK_MS) return;
    wd_last = now;
    n_wd++;
    resync_slots(2);            /* fingers the kernel no longer has: lifted here (and in Android when it had them) */
    android_check();            /* Android's contacts: none while a gesture holds the touch, else only the panel's */
}

/* ---- test hook: "tap x y [hold_ms]" / "swipe x1 y1 x2 y2 ms" / "down x y" "move x y" "up" written to the --inject FIFO is fed through exactly the same
   code path as a real touch (gesture window, held events, forwarding to Android), so latency and behaviour can be tested
   without a finger ---- */
static void mkev(struct input_event *e, int type, int code, int value)
{
    memset(e, 0, sizeof(*e)); e->type = type; e->code = code; e->value = value;
}
/* a move of a finger that is already down: position only, no tracking id / BTN_TOUCH (the driver resets the start point on those) */
static void inj_move(int x, int y)
{
    struct input_event fr[4];
    int n = 0;
    mkev(&fr[n++], EV_ABS, ABS_MT_SLOT, 0);
    mkev(&fr[n++], EV_ABS, ABS_MT_POSITION_X, x);
    mkev(&fr[n++], EV_ABS, ABS_MT_POSITION_Y, y);
    mkev(&fr[n++], EV_SYN, SYN_REPORT, 0);
    rot_frame(fr, n, 0);
    handle_frame(fr, n);
}
static void inj_frame(int tid, int x, int y)
{
    struct input_event fr[8];
    int n = 0;
    mkev(&fr[n++], EV_ABS, ABS_MT_SLOT, 0);
    mkev(&fr[n++], EV_ABS, ABS_MT_TRACKING_ID, tid);
    if (tid >= 0) { mkev(&fr[n++], EV_ABS, ABS_MT_POSITION_X, x); mkev(&fr[n++], EV_ABS, ABS_MT_POSITION_Y, y); }
    mkev(&fr[n++], EV_KEY, BTN_TOUCH, tid >= 0 ? 1 : 0);
    mkev(&fr[n++], EV_SYN, SYN_REPORT, 0);
    rot_frame(fr, n, 0);
    handle_frame(fr, n);
}
/* Page-turn key in a scrolling app (G_SCROLL_APPS: WeChat articles, browsers, Zhihu ... where volume keys do nothing):
   one slow finger swipe of about three quarters of the screen instead of the key, then the finger stays still for a
   moment before it lifts, so Android sees no fling (no inertia: the page stops where the finger stopped and the
   display bridge refreshes one still picture). Portrait only (ROT 0 / 180); landscape keeps the key. Returns 0 when
   it did nothing (the caller sends the key). */
static int page_scroll(int down)
{
    if (ROT != 0 && ROT != 180) return 0;
    int x = W / 2, y_lo = H * 14 / 100, y_hi = H * 86 / 100, dist = y_hi - y_lo;
    /* previous page: the finger lands high and moves down. Below the top strip and the "near top pull" zone (2.5 x the
       strip, near_top_pull), or the gesture code opens the pull-down panel; the travel stays the same, it may end near
       the bottom (only where a touch starts decides the gestures). */
    int et = EDGE_TOP >= 0 ? EDGE_TOP : EDGE, top = et * 5 / 2 + H / 40;
    if (top < y_lo) top = y_lo;
    if (top + dist > H - 8) dist = H - 8 - top;
    int y1 = down ? y_hi : top, y2 = down ? y_hi - dist : top + dist;   /* next page: the finger moves up */
    if (ROT == 180) { x = W - 1 - x; y1 = H - 1 - y1; y2 = H - 1 - y2; }
    const int steps = 24, step_us = 15000;
    logf_("page scroll %s (%d,%d -> %d,%d)", down ? "down" : "up", x, y1, x, y2);
    tz_bypass++;
    for (int i = 0; i <= steps; i++) {
        /* ease in and out: slow at both ends, so the last movement before the lift is tiny */
        int t = i * 1000 / steps, e = t < 500 ? 2 * t * t / 1000 : 1000 - 2 * (1000 - t) * (1000 - t) / 1000;
        int y = y1 + (y2 - y1) * e / 1000;
        if (i == 0) inj_frame(79, x, y); else inj_move(x, y);
        usleep(step_us);
    }
    for (int i = 0; i < 6; i++) { inj_move(x, y2); usleep(25000); }   /* hold still ~150 ms: velocity 0 at the lift */
    inj_frame(-1, 0, 0);
    tz_bypass--;
    return 1;
}
/* Page-turn key in an app that ignores keys (G_TAP_APPS, set per app in "应用优化"; #196): tap the right side of the screen
   for the next page, the left side for the previous one, half way down (most readers turn pages there). Portrait only,
   like page_scroll; returns 0 otherwise so the caller sends the key as before. */
static int page_tap(int down)
{
    if (ROT != 0 && ROT != 180) return 0;
    int x = down ? W * 88 / 100 : W * 12 / 100, y = H / 2;
    if (ROT == 180) { x = W - 1 - x; y = H - 1 - y; }
    logf_("page tap %s (%d,%d)", down ? "next" : "prev", x, y);
    tz_bypass++;                       /* PKTAP's own tap must reach the app, not come back as a key (tap zones) */
    inj_frame(78, x, y);
    usleep(40000);
    inj_move(x, y);
    usleep(40000);
    inj_frame(-1, 0, 0);
    tz_bypass--;
    return 1;
}
/* the app in front wants page keys turned into a tap or a one-screen scroll: do that and return 1 */
static int app_page(int down)
{
    if (G_TAP_APPS[0] && fg_in(G_TAP_APPS) && page_tap(down)) return 1;
    if (G_SCROLL_APPS[0] && fg_in(G_SCROLL_APPS) && page_scroll(down)) return 1;
    return 0;
}
static int accel_map(int val)
{
    if (ACCEL_LEGACY) {
        switch (val) {
        case 15: case 17: case 19: return 0;
        case 16: case 18: case 20: return 180;
        case 21: return 90;
        case 22: return 270;
        default: return -1;
        }
    }
    switch (val) {
    case 15: return 0;
    case 16: return 180;
    case 17: return 90;
    case 18: return 270;
    default: return -1;
    }
}

static void accel_on_target(int target)
{
    if (target != 0 && target != 90 && target != 180 && target != 270) return;
    gconf_load();
    if (!G_AUTO_ROTATE || paused) { accel_pending_rot = -1; accel_due_ms = 0; return; }
    /* Only auto-rotate between portrait orientations (0 <-> 180); never flip landscape (90 <-> 270) */
    if ((ROT != 0 && ROT != 180) || (target % 180) != (ROT % 180) || target == ROT) {
        if (accel_pending_rot >= 0) logf_("accel: cancelled pending %d (target=%d ROT=%d)", accel_pending_rot, target, ROT);
        accel_pending_rot = -1;
        accel_due_ms = 0;
        return;
    }
    accel_pending_rot = target;
    accel_due_ms = now_ms() + ACCEL_DEBOUNCE_MS;
    logf_("accel: pending %d -> %d (debounce %dms)", ROT, target, ACCEL_DEBOUNCE_MS);
}

static void accel_read(void)
{
    struct input_event ev;
    for (;;) {
        ssize_t n = read(accelfd, &ev, sizeof(ev));
        if (n == (ssize_t)sizeof(ev)) {
            if (ev.type == EV_ABS && ev.code == ABS_PRESSURE) {
                int deg = accel_map(ev.value);
                if (deg >= 0) accel_on_target(deg);
            }
            continue;
        }
        if (n < 0 && (errno == EAGAIN || errno == EINTR)) return;
        logf_("accel gone (%s), auto-rotate off", n < 0 ? strerror(errno) : "eof");
        close(accelfd); accelfd = -1;
        accel_pending_rot = -1; accel_due_ms = 0;
        return;
    }
}

static void accel_check_due(long long now_t)
{
    if (accel_pending_rot < 0 || accel_due_ms <= 0 || now_t < accel_due_ms) return;
    int target = accel_pending_rot;
    accel_pending_rot = -1;
    accel_due_ms = 0;
    gconf_load();
    if (paused || !G_AUTO_ROTATE || (ROT != 0 && ROT != 180) || (target % 180) != (ROT % 180) || target == ROT) return;
    char act[32];
    snprintf(act, sizeof(act), "auto-rotate-%d", target);
    logf_("accel: fire %s (ROT=%d)", act, ROT);
    action(act, NULL);
}

static void inject_cmd(int fd)
{
    char buf[256];
    ssize_t n = read(fd, buf, sizeof(buf) - 1);
    if (n <= 0) return;
    buf[n] = 0;
    char *save = NULL;
    for (char *line = strtok_r(buf, "\n", &save); line; line = strtok_r(NULL, "\n", &save)) {
        int x1, y1, x2, y2, ms, deg;
        /* an injected finger is not in the kernel's slots: without this the stuck watchdog lifted a "down" injected more
           than --stuck-ms after the last real panel event within one tick, and down / move / up tests never got a move */
        last_hw_ms = now_ms();
        if (!strncmp(line, "reset", 5) && (line[5] == 0 || line[5] == ' ')) {
            touch_reset(line[5] ? line + 6 : "host");
            host_frozen = line[5] && !strcmp(line + 6, "freeze");   /* until "reset thaw"; "reset idle" (idle freeze) keeps the keys: they thaw and turn */
        } else if (sscanf(line, "accel %d", &deg) == 1) {
            if (deg == 0 || deg == 90 || deg == 180 || deg == 270) {
                logf_("inject accel %d", deg);
                accel_on_target(deg);
            }
        } else if (sscanf(line, "down %d %d", &x1, &y1) == 2) {
            logf_("inject down %d,%d", x1, y1);
            inj_frame(77, x1, y1);          /* returns at once: the poll tick decides when the press is handed to Android */
        } else if (sscanf(line, "move %d %d", &x1, &y1) == 2) {
            inj_move(x1, y1);               /* down / move ... / up: a drag that can stop and hold (swipe-up-and-hold) */
        } else if (!strcmp(line, "up")) {
            logf_("inject up");
            inj_frame(-1, 0, 0);
        } else if (sscanf(line, "tap %d %d %d", &x1, &y1, &ms) >= 2) {
            if (sscanf(line, "tap %*d %*d %d", &ms) != 1) ms = 60;
            if (ms < 0) { logf_("inject tap ignored: invalid ms=%d", ms); continue; }
            if (ms > 30000) ms = 30000;
            logf_("inject tap %d,%d", x1, y1);
            inj_frame(77, x1, y1);
            usleep((useconds_t)ms * 1000);
            inj_frame(-1, 0, 0);
        } else if (!strcmp(line, "boost")) {   /* vdbtkeys: a Bluetooth page-turner key is coming (#284): same thaw / CPU boost as a physical key */
            logf_("inject boost (bt key)");
            touch_ts_bump();
            idle_thaw();
            boost_begin();
            if (boost_on) boost_until = now_ms() + BOOST_MS;
            epd_cmd("TOUCH\n");
        } else if (sscanf(line, "pagekey %d", &x1) == 1) {   /* a page-turn key press, as from the keys / bezel tap (tests) */
            gconf_load();
            logf_("inject pagekey %s", x1 ? "down" : "up");
            if (!app_page(x1 != 0)) key_tap(x1 ? KEY_VOLUMEDOWN : KEY_VOLUMEUP);
        } else if (sscanf(line, "swipe %d %d %d %d %d", &x1, &y1, &x2, &y2, &ms) == 5) {
            if (ms < 0) { logf_("inject swipe ignored: invalid ms=%d", ms); continue; }
            if (ms > 30000) ms = 30000;
            int steps = 12;      /* optional 6th number: steps (a real panel reports every ~8-16 ms; 12 steps is a coarse 24 Hz) */
            if (sscanf(line, "swipe %*d %*d %*d %*d %*d %d", &steps) != 1 || steps < 1 || steps > 500) steps = 12;
            logf_("inject swipe %d,%d -> %d,%d", x1, y1, x2, y2);
            for (int i = 0; i <= steps; i++) {
                int x = x1 + (x2 - x1) * i / steps, y = y1 + (y2 - y1) * i / steps;
                if (i == 0) inj_frame(78, x, y);            /* the tracking id is sent once, at touch-down, like the real panel */
                else inj_move(x, y);
                usleep((useconds_t)(ms * 1000 / steps));
            }
            inj_frame(-1, 0, 0);
        }
    }
}

/* In Direct-Boot (Amazon framework skipped), PW6 gesturetapd runs with lis2du12 double-tap enabled by default
   even when the user disabled Double Tap in Kindle Settings. Suppress bezel/back-tap unless the user explicitly
   wrote G_TAP=1 in their persistent settings.conf. */
static int direct_boot_tap_suppressed(void)
{
    if (access("/dev/shm/veradroid/direct-boot.active", F_OK) != 0 &&
        access("/dev/shm/veradroid-mini/direct-boot.active", F_OK) != 0)
        return 0;
    static const char *confs[] = {
        "/mnt/base-us/system/veradroid/settings.conf",
        "/mnt/base-us/system/veradroid-mini/settings.conf",
        "/mnt/base-us/veradroid/settings.conf",
        "/mnt/base-us/veradroid-mini/settings.conf",
    };
    char buf[128];
    for (size_t i = 0; i < sizeof(confs) / sizeof(confs[0]); i++) {
        FILE *f = fopen(confs[i], "r");
        if (!f) continue;
        while (fgets(buf, sizeof(buf), f)) {
            if (!strncmp(buf, "G_TAP=1", 7) && (buf[7] == '\n' || buf[7] == '\r' || buf[7] == '\0' || buf[7] == ' ')) {
                fclose(f);
                return 0;
            }
        }
        fclose(f);
    }
    return 1;
}

/* gesture_tap (see the header): every key press is one bezel double tap */
static void tap_read(void)
{
    struct input_event ev;
    for (;;) {
        ssize_t n = read(tapfd, &ev, sizeof(ev));
        if (n == (ssize_t)sizeof(ev)) {
            if (ev.type != EV_KEY || ev.value != 1) continue;
            gconf_load();
            if (paused || !G_TAP || (FLAGF && access(FLAGF, F_OK) == 0) || direct_boot_tap_suppressed()) {
                logf_("tap key %d ignored", ev.code);
                continue;
            }
            logf_("bezel tap (key %d) -> key %d", ev.code, G_TAP_KEY);
            touch_ts_bump();
            idle_thaw();
            boost_begin();
            if (boost_on) boost_until = now_ms() + BOOST_MS;
            epd_cmd("TOUCH\n");
            epd_dir((G_TAP_KEY == KEY_VOLUMEUP || G_TAP_KEY == KEY_PAGEUP) ? 3 : 2);
            if (app_page(!(G_TAP_KEY == KEY_VOLUMEUP || G_TAP_KEY == KEY_PAGEUP))) {
                long long now = now_ms(); if (now - last_poke > 20000) { last_poke = now; action("poke", NULL); }
                continue;
            }
            key_tap(G_TAP_KEY);
            { long long now = now_ms(); if (now - last_poke > 20000) { last_poke = now; action("poke", NULL); } }
            continue;
        }
        if (n < 0 && (errno == EAGAIN || errno == EINTR)) return;
        logf_("tapdev gone (%s), bezel tap off", n < 0 ? strerror(errno) : "eof");   /* gesturetapd restarted: rescan on the next start */
        close(tapfd); tapfd = -1;
        return;
    }
}

/* ---- touch lock (VeraHome panel "触摸锁" -> host cmd touchlock 1 -> /dev/shm/veradroid/touchlock) ------------------------
   While the file is there, a touch that starts with no finger down is swallowed whole, every frame up to the lift of its
   last finger: neither Android nor the gestures see it. Page keys, bezel taps and BT remotes are not touches and keep
   working. Checked only when a touch starts, so a touch already in progress is never cut in half. The host removes the
   file on wake from sleep and on every Android start; touchlock 0 removes it too. A swallowed touch asks action.sh to
   have the launcher say how to unlock, at most every 8 s. Called with a protocol-B frame (before rot_frame). */
static const char *TLOCKF = "/dev/shm/veradroid/touchlock";
static int tl_on = 0, tl_cs = 0, tl_act[MAXSLOT];
static long long tl_hint = 0;
static unsigned long n_tlock = 0;
static int tlock_frame(const struct input_event *fr, int n)
{
    int newdown = 0, any = 0;
    for (int k = 0; k < n; k++) {
        if (fr[k].type != EV_ABS) continue;
        if (fr[k].code == ABS_MT_SLOT) tl_cs = fr[k].value;
        else if (fr[k].code == ABS_MT_TRACKING_ID && tl_cs >= 0 && tl_cs < MAXSLOT) {
            if (fr[k].value >= 0) { if (!tl_act[tl_cs]) newdown = 1; tl_act[tl_cs] = 1; }
            else tl_act[tl_cs] = 0;
        }
    }
    for (int i = 0; i < MAXSLOT; i++) any |= tl_act[i];
    if (!tl_on) {
        if (!newdown || count_active() || prev_any) return 0;
        /* Voyage 的 PagePress：用力按边框，屏幕边上跟着报一次触摸（实测按键后约 0.3 秒），微信读书把它当成点屏翻页，
           于是按一下翻两页（#276 #319 #320：轻按不翻、按重了有震感时跳两页）。按键后 800 ms 内新落下的触摸整段吞掉 */
        if (pt_fsr && pt_fsr_ms && now_ms() - pt_fsr_ms < 800) {
            tl_on = 1; n_fsr_swallow++;
            logf_("pagepress: touch %lld ms after the key swallowed (%lu so far)", now_ms() - pt_fsr_ms, n_fsr_swallow);
            if (!any) tl_on = 0;
            return 1;
        }
        if (access(TLOCKF, F_OK) != 0) return 0;
        tl_on = 1; n_tlock++;
        long long now = now_ms();
        logf_("touch lock: touch swallowed (%lu so far)", n_tlock);
        if (now - tl_hint > 8000) { tl_hint = now; action("touchlock", NULL); }
    }
    if (!any) tl_on = 0;
    return 1;
}


/* ---- pen as finger (see the header) ---- */
static struct input_absinfo pen_ax, pen_ay;
static int pen_rx = -1, pen_ry = -1, pen_tip = 0, pen_tools = 0, pen_btn_press = 0, pen_x = -1, pen_y = -1, pen_id = 0;
static int pen_tid_max = 65535;
static long long pen_last = 0, pen_gconf_t = -100000;
static unsigned long n_pen = 0;

static int has_bit(int fd, int ev, int code)
{
    unsigned long bits[(KEY_MAX / (8 * sizeof(unsigned long))) + 2];
    memset(bits, 0, sizeof(bits));
    if (ioctl(fd, EVIOCGBIT(ev, sizeof(bits)), bits) < 0) return 0;
    return (bits[code / (8 * sizeof(unsigned long))] >> (code % (8 * sizeof(unsigned long)))) & 1;
}
static void fd_drain_pen(void)
{
    struct input_event ev;
    while (penfd >= 0 && read(penfd, &ev, sizeof(ev)) == (ssize_t)sizeof(ev)) { }
}
static void pen_open(void)
{
    penfd = open(PENDEV, O_RDONLY | O_NONBLOCK | O_CLOEXEC);
    if (penfd < 0) { fprintf(stderr, "pen %s: %s\n", PENDEV, strerror(errno)); return; }
    if (!has_bit(penfd, EV_KEY, BTN_TOOL_PEN) || ioctl(penfd, EVIOCGABS(ABS_X), &pen_ax) < 0 || ioctl(penfd, EVIOCGABS(ABS_Y), &pen_ay) < 0
        || pen_ax.maximum <= pen_ax.minimum || pen_ay.maximum <= pen_ay.minimum) {
        logf_("pen %s: no BTN_TOOL_PEN / ABS_X / ABS_Y, not a pen: ignored", PENDEV);
        close(penfd); penfd = -1; return;
    }
    struct input_absinfo ai;
    if (ioctl(tfd, EVIOCGABS(ABS_MT_TRACKING_ID), &ai) == 0 && ai.maximum > 0 && src_proto == PROTO_B) pen_tid_max = ai.maximum;
    logf_("pen %s: x %d..%d y %d..%d (grabbed only while G_PEN=1)", PENDEV, pen_ax.minimum, pen_ax.maximum, pen_ay.minimum, pen_ay.maximum);
}
/* raw pen position -> what the touch panel would report for a finger at that spot, then the finger's clamp / rotation */
static void pen_map(int *ox, int *oy)
{
    long long u = (long long)(pen_rx - pen_ax.minimum) * 65535 / (pen_ax.maximum - pen_ax.minimum);
    long long v = (long long)(pen_ry - pen_ay.minimum) * 65535 / (pen_ay.maximum - pen_ay.minimum);
    if (u < 0) u = 0; else if (u > 65535) u = 65535;
    if (v < 0) v = 0; else if (v > 65535) v = 65535;
    if (G_PEN_XFORM & PX_SWAP) { long long t = u; u = v; v = t; }
    if (G_PEN_XFORM & PX_FLIPX) u = 65535 - u;
    if (G_PEN_XFORM & PX_FLIPY) v = 65535 - v;
    int x0 = sx_min, x1 = sx_max, y0 = sy_min, y1 = sy_max;
    if (x1 <= x0) { x0 = 0; x1 = VW - 1; }
    if (y1 <= y0) { y0 = 0; y1 = PH - 1; }
    struct input_event e[2];
    memset(e, 0, sizeof(e));
    e[0].type = e[1].type = EV_ABS;
    e[0].code = ABS_MT_POSITION_X; e[0].value = x0 + (int)(u * (x1 - x0) / 65535);
    e[1].code = ABS_MT_POSITION_Y; e[1].value = y0 + (int)(v * (y1 - y0) / 65535);
    for (int i = 0; i < 2; i++) {
        if (!ROT && !ROT_ON) clamp_event(&e[i]); else rot_event(&e[i], 1);
        if (e[i].code == ABS_MT_POSITION_X) *ox = e[i].value; else *oy = e[i].value;
    }
}
/* A pen that is drawing (it moved more than PEN_WRITE_PX since it touched down) tells the display bridge the same thing a
   dragging finger does: SCROLL 1, then SCROLL 0 at the lift. The bridge sends every frame of the drag at once with the fast
   1-bit waveform and gives the area one 16-gray pass when it is over. Without it each piece of a stroke an app draws (微信读书
   doodles, WPS, KOReader) waits for a 300-400 ms 16-gray refresh (#660, KS3). */
#define PEN_WRITE_PX 6
static int pen_x0 = 0, pen_y0 = 0, pen_wr = 0;
static unsigned long n_pen_wr = 0;
static void pen_write(int on)
{
    if (on == pen_wr) return;
    pen_wr = on;
    if (on) n_pen_wr++;
    epd_cmd(on ? "SCROLL 1\n" : "SCROLL 0\n");
}
static void pen_lift(void)
{
    pen_write(0);
    if (pen_down && out_act[0]) {
        emit(ufd, EV_ABS, ABS_MT_SLOT, 0);
        emit(ufd, EV_ABS, ABS_MT_TRACKING_ID, -1);
        if (src_proto == PROTO_B) emit(ufd, EV_ABS, ABS_MT_SLOT, hw_slot);
        emit(ufd, EV_SYN, SYN_REPORT, 0);       /* uout sends BTN_TOUCH 0 with it (no contact left) */
        if (boost_on) boost_until = now_ms() + BOOST_MS;
        epd_cmd("TOUCH\n");
    }
    pen_down = 0;
}
/* the pen came into range: what Android has of the fingers is cancelled (off-screen first, no tap), the rest of their
   touch is swallowed */
static void pen_take(void)
{
    if (out_any()) cancel_to_android();
    if (scroll_sent == 1) epd_cmd("SCROLL 0\n");
    scroll_sent = 0; dz_on = 0; nheld = 0;
    md = count_active() ? SWALLOW : IDLE;
    pen_owns = 1;
}
static void pen_give_back(void)
{
    pen_lift();
    pen_owns = 0; pen_locked = 0;
    md = count_active() ? SWALLOW : IDLE; nheld = 0;
    prev_any = count_active() != 0;
}
static void pen_ungrab(void)
{
    if (pen_owns) pen_give_back();
    if (pen_grabbed && penfd >= 0) ioctl(penfd, EVIOCGRAB, 0);
    pen_grabbed = 0;
}
/* grab the pen exactly while it is to be a finger: G_PEN on, Android in front (not released), no raw-pen app in front */
static void pen_apply(void)
{
    if (penfd < 0) return;
    int want = G_PEN && !paused && !pen_raw_fg;
    if (want && !pen_grabbed) {
        if (ioctl(penfd, EVIOCGRAB, 1) < 0) logf_("pen EVIOCGRAB: %s (the pen stays Android's raw pen)", strerror(errno));
        else { pen_grabbed = 1; fd_drain_pen(); logf_("pen grabbed: pen as finger"); }
    } else if (!want && pen_grabbed) {
        pen_ungrab();
        logf_("pen let go (%s): Android gets the raw pen", !G_PEN ? "G_PEN=0" : paused ? "released" : "raw-pen app in front");
    }
}
/* one pen frame (SYN_REPORT) */
static void pen_sync(void)
{
    if (paused) { pen_btn_press = 0; return; }
    int near = pen_tools || pen_tip;
    if (!pen_owns && now_ms() - pen_gconf_t >= 300) {   /* not in a pen session: switch changed? raw-pen app in front?
                                                           (a stat and a small read, at most every 300 ms: the pen sends
                                                           about 100 frames a second) */
        pen_gconf_t = now_ms();
        gconf_load();
        pen_raw_fg = G_PEN && fg_in(G_PEN_RAW_APPS);
        pen_apply();
    }
    if (!pen_grabbed) { pen_btn_press = 0; return; }   /* not ours: Android has the raw pen, as before */
    pen_last = now_ms();
    if (pen_btn_press) {
        pen_btn_press = 0;
        if (G_PEN_BTN) { logf_("pen button -> key %d", G_PEN_BTN); key_tap(G_PEN_BTN); }
    }
    if (near && !pen_owns) pen_take();
    if (pen_down && !out_act[0]) pen_down = 0;            /* lifted behind our back ("reset" from the host): a new contact */
    if (pen_tip && pen_owns && !pen_down && !pen_locked && pen_rx >= 0 && pen_ry >= 0 && access(TLOCKF, F_OK) == 0) {
        pen_locked = 1; n_tlock++;                         /* touch lock (see tlock_frame): the whole pen touch is swallowed */
        long long now = now_ms();
        logf_("touch lock: pen touch swallowed (%lu so far)", n_tlock);
        if (now - tl_hint > 8000) { tl_hint = now; action("touchlock", NULL); }
    }
    if (pen_tip && pen_owns && !pen_locked && pen_rx >= 0 && pen_ry >= 0) {
        int x = 0, y = 0;
        pen_map(&x, &y);
        touch_ts_bump();
        if (!pen_down) {
            idle_thaw();                                   /* like a finger's touch-down: the container first */
            boost_begin(); boost_until = 0;
            epd_cmd("TOUCH\n");
            pen_id = pen_id >= pen_tid_max || pen_id >= 65535 ? 1 : pen_id + 1;
            emit(ufd, EV_ABS, ABS_MT_SLOT, 0);
            emit(ufd, EV_ABS, ABS_MT_TRACKING_ID, pen_id);
            emit(ufd, EV_ABS, ABS_MT_POSITION_X, x);
            emit(ufd, EV_ABS, ABS_MT_POSITION_Y, y);
            if (src_proto == PROTO_B) emit(ufd, EV_ABS, ABS_MT_SLOT, hw_slot);
            emit(ufd, EV_SYN, SYN_REPORT, 0);              /* uout adds BTN_TOUCH 1 (and a pressure when the device has one) */
            pen_down = 1; pen_x = pen_x0 = x; pen_y = pen_y0 = y; n_pen++;
            logf_("pen down raw %d,%d -> %d,%d", pen_rx, pen_ry, x, y);
            long long now = now_ms();
            if (now - last_poke > 20000) { last_poke = now; action("poke", NULL); }
        } else if (x != pen_x || y != pen_y) {
            emit(ufd, EV_ABS, ABS_MT_SLOT, 0);
            if (x != pen_x) emit(ufd, EV_ABS, ABS_MT_POSITION_X, x);
            if (y != pen_y) emit(ufd, EV_ABS, ABS_MT_POSITION_Y, y);
            if (src_proto == PROTO_B) emit(ufd, EV_ABS, ABS_MT_SLOT, hw_slot);
            emit(ufd, EV_SYN, SYN_REPORT, 0);
            pen_x = x; pen_y = y;
            if (!pen_wr && G_PEN_FAST && (abs(x - pen_x0) >= PEN_WRITE_PX || abs(y - pen_y0) >= PEN_WRITE_PX)) pen_write(1);
        }
    } else if (!pen_tip) { pen_lift(); pen_locked = 0; }
    if (!near && pen_owns) pen_give_back();
}
/* Take the pen's keys and position from the kernel. Needed after SYN_DROPPED (this process did not run for some tens of ms
   while a digitizer sends about 1000 events/s: the kernel throws a whole batch away, the lift may be in it, and nothing
   comes after it) and by pen_tick for a pen that is "down" but silent. Without it pen_owns stayed 1 for good and palm
   rejection swallowed every finger until a restart (#660, KS3: doodling / erasing in 微信读书 "froze" the screen).
   Returns 0 when the driver cannot tell. */
static unsigned long pen_drops = 0, pen_fixed = 0;
static int pen_resync(void)
{
    unsigned long k[(KEY_MAX / (8 * sizeof(unsigned long))) + 2];
    struct input_absinfo a;
    memset(k, 0, sizeof(k));
    if (ioctl(penfd, EVIOCGKEY(sizeof(k)), k) < 0) return 0;
#define KB(c) ((k[(c) / (8 * sizeof(unsigned long))] >> ((c) % (8 * sizeof(unsigned long)))) & 1)
    int tip = KB(BTN_TOUCH), tools = (KB(BTN_TOOL_PEN) ? 1 : 0) | (KB(BTN_TOOL_RUBBER) ? 2 : 0);
#undef KB
    if (pen_tip && !tip) pen_fixed++;
    pen_tip = tip; pen_tools = tools;
    if (ioctl(penfd, EVIOCGABS(ABS_X), &a) == 0) pen_rx = a.value;
    if (ioctl(penfd, EVIOCGABS(ABS_Y), &a) == 0) pen_ry = a.value;
    return 1;
}
static int pen_dropping = 0;
static void pen_drop_done(void)
{
    pen_dropping = 0;
    int was = pen_down, ok = pen_resync();
    if (pen_drops <= 20) logf_("pen: events dropped, state %s (down %d -> %d)", ok ? "read back from the kernel" : "unknown", was, pen_tip);
    pen_sync();
}
static void pen_read(void)
{
    struct input_event ev;
    for (;;) {
        ssize_t n = read(penfd, &ev, sizeof(ev));
        if (n == (ssize_t)sizeof(ev)) {
            if (ev.type == EV_SYN && ev.code == SYN_DROPPED) { pen_dropping = 1; pen_drops++; continue; }
            if (pen_dropping) { if (ev.type == EV_SYN && ev.code == SYN_REPORT) pen_drop_done(); continue; }
            if (ev.type == EV_ABS) {
                if (ev.code == ABS_X) pen_rx = ev.value;
                else if (ev.code == ABS_Y) pen_ry = ev.value;
            } else if (ev.type == EV_KEY) {
                int bit = ev.code == BTN_TOOL_PEN ? 1 : ev.code == BTN_TOOL_RUBBER ? 2 : 0;
                if (bit) pen_tools = ev.value ? (pen_tools | bit) : (pen_tools & ~bit);
                else if (ev.code == BTN_TOUCH) pen_tip = ev.value != 0;
                else if ((ev.code == BTN_STYLUS || ev.code == BTN_STYLUS2) && ev.value == 1) pen_btn_press = 1;
            } else if (ev.type == EV_SYN && ev.code == SYN_REPORT) pen_sync();
            continue;
        }
        if (n < 0 && (errno == EAGAIN || errno == EINTR)) { if (pen_dropping) pen_drop_done(); return; }
        logf_("pen device gone (%s), pen off", n < 0 ? strerror(errno) : "eof");
        pen_ungrab();
        close(penfd); penfd = -1;
        return;
    }
}
/* poll tick while the pen holds the screen: a pen that went quiet without leaving range gives it back */
#define PEN_DOWN_CHECK_MS 1500
static void pen_tick(void)
{
    if (pen_owns && pen_down && now_ms() - pen_last >= PEN_DOWN_CHECK_MS) {
        /* a pen on the glass reports its pressure all the time; silence means the lift was lost. Ask, never guess. */
        if (pen_resync() && !pen_tip) { logf_("pen: down but silent for %d ms and the kernel says it is up: lifted", PEN_DOWN_CHECK_MS); pen_sync(); }
        else pen_last = now_ms();
    }
    if (pen_owns && !pen_down && now_ms() - pen_last >= PEN_IDLE_MS) {
        logf_("pen quiet for %d ms: touch screen back to the fingers", PEN_IDLE_MS);
        pen_give_back();
        pen_tools = 0;
    }
}

static void fd_drain_ev(int fd)
{
    if (fd < 0) return;
    struct input_event ev;
    while (read(fd, &ev, sizeof(ev)) == (ssize_t)sizeof(ev)) { }
}

static int prev_tap_on = -1, prev_accel_on = -1, accel_err_logged = 0;
/* Gate idle kernel sensor wakeups by live G_TAP / G_AUTO_ROTATE / paused state. */
static void sensor_sync(void)
{
    int tap_on = (tapfd >= 0 && !paused && G_TAP) ? 1 : 0;
    if (tap_on && prev_tap_on == 0) fd_drain_ev(tapfd);
    prev_tap_on = tap_on;

    int accel_want = (ACCELDEV && ACCELDEV[0] && !paused && G_AUTO_ROTATE) ? 1 : 0;
    if (accel_want) {
        if (accelfd < 0) {
            accelfd = open(ACCELDEV, O_RDONLY | O_NONBLOCK | O_CLOEXEC);
            if (accelfd < 0 && !accel_err_logged) {
                fprintf(stderr, "accel %s: %s\n", ACCELDEV, strerror(errno));
                accel_err_logged = 1;
            } else if (accelfd >= 0) {
                accel_err_logged = 0;
                logf_("accel: %s mode=%s", ACCELDEV, ACCEL_LEGACY ? "legacy" : "modern");
            }
        } else if (prev_accel_on == 0) {
            fd_drain_ev(accelfd);
        }
    } else {
        accel_pending_rot = -1;
        accel_due_ms = 0;
        if (accelfd >= 0 && ACCELDEV && !strncmp(ACCELDEV, "/dev/", 5)) {
            close(accelfd);
            accelfd = -1;
        }
    }
    prev_accel_on = (accelfd >= 0 && accel_want) ? 1 : 0;
}

/* physical page-turn keys (--ptkeys: gpio-keys / fsr_keypad, VD-025):
   filter EV_KEY value == 2 (kernel auto-repeat) and value == 0, apply 50 ms per-key debounce,
   and emit atomic key_tap() on value == 1 only so Android InputDispatcher never sees stuck/repeating keys. */
static void ptkeys_read(void)
{
    struct input_event ev;
    for (;;) {
        ssize_t n = read(ptfd, &ev, sizeof(ev));
        if (n == (ssize_t)sizeof(ev)) {
            if (ev.type != EV_KEY) continue;
            /* 一次按下只算一次：没看到松开（value 0）之前再来的“按下”不算；Voyage 的 PagePress（fsr_keypad）压感键
               按一下会报两次按下（#276 #303：按一下跳两页），再给它 250 ms 的最短间隔 */
            if (ev.code < 256 && ev.value == 0) { pt_down[ev.code] = 0; continue; }
            if (ev.value != 1) continue;
            if (paused) continue;
            long long now = now_ms();
            if (ev.code < 256) {
                if (pt_down[ev.code] && pt_last_ms[ev.code] && now - pt_last_ms[ev.code] < 1500) continue;
                if (pt_last_ms[ev.code] && now - pt_last_ms[ev.code] < (pt_fsr ? 250 : 50)) continue;
                pt_last_ms[ev.code] = now;
                pt_down[ev.code] = 1;
            }
            int is_up = 0, is_dn = 0;
            if (ev.code == KEY_PAGEUP || ev.code == KEY_VOLUMEUP || ev.code == KEY_UP || ev.code == KEY_LEFT) is_up = 1;
            else if (ev.code == KEY_PAGEDOWN || ev.code == KEY_VOLUMEDOWN || ev.code == KEY_DOWN || ev.code == KEY_RIGHT) is_dn = 1;
            else continue;
            if (host_frozen) {   /* the press that wakes the Kindle: Android would turn a page with it once thawed (#816) */
                logf_("ptkey %d: only wakes the Kindle (Android is frozen behind the screen saver)", ev.code);
                continue;
            }
            gconf_load();
            int eff_swap = (PT_SWAP ? 1 : 0) ^ (ROT == 180 ? 1 : 0);
            int dir_dn = eff_swap ? is_up : is_dn;
            int out_code;
            if (PT_MAP == 1) out_code = dir_dn ? KEY_PAGEDOWN : KEY_PAGEUP;
            else if (PT_MAP == 2) out_code = dir_dn ? KEY_RIGHT : KEY_LEFT;
            else out_code = dir_dn ? KEY_VOLUMEDOWN : KEY_VOLUMEUP;
            logf_("ptkey %d -> %d (map=%d swap=%d rot=%d)%s", ev.code, out_code, PT_MAP, PT_SWAP, ROT,
                  pt_fsr && (count_active() || prev_any) ? " finger already down" : "");
            if (pt_fsr) pt_fsr_ms = now;
            touch_ts_bump();
            idle_thaw();
            boost_begin();
            if (boost_on) boost_until = now_ms() + BOOST_MS;
            epd_cmd("TOUCH\n");
            epd_dir(dir_dn ? 2 : 3);
            if (app_page(dir_dn)) { if (now - last_poke > 20000) { last_poke = now; action("poke", NULL); } continue; }
            key_tap(out_code);
            if (now - last_poke > 20000) { last_poke = now; action("poke", NULL); }
            continue;
        }
        if (n < 0 && (errno == EAGAIN || errno == EINTR)) return;
        logf_("ptkeys gone (%s), page-turn keys off", n < 0 ? strerror(errno) : "eof");
        close(ptfd); ptfd = -1;
        return;
    }
}

int main(int argc, char **argv)
{
    const char *dev = NULL;
    int pos = 0;
    for (int i = 1; i < argc; i++) {
        if (!strcmp(argv[i], "--w") && i + 1 < argc) W = atoi(argv[++i]);
        else if (!strcmp(argv[i], "--h") && i + 1 < argc) H = atoi(argv[++i]);
        else if (!strcmp(argv[i], "--edge") && i + 1 < argc) EDGE = atoi(argv[++i]);
        else if (!strcmp(argv[i], "--edge-top") && i + 1 < argc) EDGE_TOP = atoi(argv[++i]);
        else if (!strcmp(argv[i], "--debug")) TOUCH_DEBUG = 1;
        else if (!strcmp(argv[i], "--window") && i + 1 < argc) WINDOW_MS = atoi(argv[++i]);
        else if (!strcmp(argv[i], "--corner") && i + 1 < argc) CORNER = atoi(argv[++i]);
        else if (!strcmp(argv[i], "--corner-ms") && i + 1 < argc) CORNER_MS = atoi(argv[++i]);
        else if (!strcmp(argv[i], "--edge-hold") && i + 1 < argc) EDGE_HOLD_MS = atoi(argv[++i]);
        else if (!strcmp(argv[i], "--edge-swipe") && i + 1 < argc) EDGE_SWIPE = atoi(argv[++i]);
        else if (!strcmp(argv[i], "--edge-back") && i + 1 < argc) EDGE_BACK = atoi(argv[++i]);
        else if (!strcmp(argv[i], "--no-gestures")) GESTURES = 0;
        else if (!strcmp(argv[i], "--flag") && i + 1 < argc) FLAGF = argv[++i];
        else if (!strcmp(argv[i], "--inject") && i + 1 < argc) INJECT = argv[++i];
        else if (!strcmp(argv[i], "--gconf") && i + 1 < argc) GCONF = argv[++i];
        else if (!strcmp(argv[i], "--fg") && i + 1 < argc) FGF = argv[++i];
        else if (!strcmp(argv[i], "--rotate") && i + 1 < argc) { ROT = atoi(argv[++i]); ROT_ON = 1; }
        else if (!strcmp(argv[i], "--vw") && i + 1 < argc) VW = atoi(argv[++i]);
        else if (!strcmp(argv[i], "--tapdev") && i + 1 < argc) TAPDEV = argv[++i];
        else if (!strcmp(argv[i], "--ptkeys") && i + 1 < argc) PTDEV = argv[++i];
        else if (!strcmp(argv[i], "--ptmap") && i + 1 < argc) PT_MAP_CLI = ptmap_parse(argv[++i]);
        else if (!strcmp(argv[i], "--ptswap") && i + 1 < argc) PT_SWAP_CLI = atoi(argv[++i]) != 0;
        else if (!strcmp(argv[i], "--accel") && i + 1 < argc) { ACCELDEV = argv[++i]; if (ACCELDEV[0]) G_AUTO_ROTATE = 1; }
        else if (!strcmp(argv[i], "--accel-mode") && i + 1 < argc) ACCEL_LEGACY = !strcmp(argv[++i], "legacy");
        else if (!strcmp(argv[i], "--epd-fifo") && i + 1 < argc) EPDF = argv[++i];
        else if (!strcmp(argv[i], "--rt") && i + 1 < argc) RT_PRIO = atoi(argv[++i]);
        else if (!strcmp(argv[i], "--stuck-ms") && i + 1 < argc) STUCK_MS = atoi(argv[++i]);
        else if (!strcmp(argv[i], "--idle-mark") && i + 1 < argc) IDLE_MARK = argv[++i];
        else if (!strcmp(argv[i], "--idle-freezer") && i + 1 < argc) IDLE_FZ = argv[++i];
        else if (!strcmp(argv[i], "--slirp-pid") && i + 1 < argc) SLIRP_PID = argv[++i];
        else if (!strcmp(argv[i], "--touch-stamp") && i + 1 < argc) TOUCH_STAMP = argv[++i];
        else if (!strcmp(argv[i], "--touch-ts") && i + 1 < argc) TOUCH_TS_PATH = argv[++i];
        else if (!strcmp(argv[i], "--cpufreq") && i + 1 < argc) {   /* cpufreq dir of the CPU(s) to boost, e.g. /sys/devices/system/cpu/cpu0/cpufreq */
            const char *d = argv[++i];
            boost_add_policy(d);
            /* Auto-probe secondary big.LITTLE policy4 on multi-cluster MTK SoCs */
            if (strncmp(d, "/sys/", 5) == 0 && !strstr(d, "policy4") &&
                access("/sys/devices/system/cpu/cpufreq/policy4/scaling_min_freq", W_OK) == 0) {
                boost_add_policy("/sys/devices/system/cpu/cpufreq/policy4");
            }
        }
        else if (!strcmp(argv[i], "--pen") && i + 1 < argc) PENDEV = argv[++i];
        else if (!strcmp(argv[i], "--tlock") && i + 1 < argc) TLOCKF = argv[++i];   /* touch lock file (tests; default /dev/shm/veradroid/touchlock) */
        else if (!strcmp(argv[i], "--proto") && i + 1 < argc) {
            const char *v = argv[++i];
            proto_forced = !strcmp(v, "a") || !strcmp(v, "A") ? PROTO_A : !strcmp(v, "st") || !strcmp(v, "ST") ? PROTO_ST : PROTO_B;
        }
        else if (pos == 0) { dev = argv[i]; pos++; }
        else if (pos == 1) { LOGF = argv[i]; pos++; }
        else if (pos == 2) { ACT = argv[i]; pos++; }
    }
    if (!dev) { fprintf(stderr, "usage: %s <touch-event-dev> <log-file> <action-script> [opts]\n", argv[0]); return 2; }
    PW = W; PH = H;
    if (VW <= 0 || VW > PW) VW = PW;
    if (ROT_ON) {
        if (ROT != 90 && ROT != 180 && ROT != 270) ROT = 0;
        if (ROT == 90 || ROT == 270) { W = PH; H = VW; }   /* from here on W / H are the logical (Android) size */
    }
    signal(SIGINT, on_sig); signal(SIGTERM, on_sig); signal(SIGCHLD, SIG_IGN); signal(SIGPIPE, SIG_IGN);
    signal(SIGUSR1, on_usr1); signal(SIGUSR2, on_usr2);

    tfd = open(dev, O_RDONLY | O_CLOEXEC);
    if (tfd < 0) { perror("open touch"); return 1; }
    {
        unsigned long keybits[(KEY_MAX / (8 * sizeof(unsigned long))) + 2];
        memset(keybits, 0, sizeof(keybits));
        if (ioctl(tfd, EVIOCGBIT(EV_KEY, sizeof(keybits)), keybits) >= 0)
            src_btn_touch = (keybits[BTN_TOUCH / (8 * sizeof(unsigned long))] >> (BTN_TOUCH % (8 * sizeof(unsigned long)))) & 1;
        /* which multitouch protocol (see the header): ABS_MT_SLOT -> B, MT positions only -> A, ABS_X / ABS_Y only -> ST */
        unsigned long absbits[(ABS_MAX / (8 * sizeof(unsigned long))) + 2];
        memset(absbits, 0, sizeof(absbits));
#define HASABS(c) ((absbits[(c) / (8 * sizeof(unsigned long))] >> ((c) % (8 * sizeof(unsigned long)))) & 1)
        if (ioctl(tfd, EVIOCGBIT(EV_ABS, sizeof(absbits)), absbits) >= 0 && !HASABS(ABS_MT_SLOT))
            src_proto = HASABS(ABS_MT_POSITION_X) ? PROTO_A : HASABS(ABS_X) ? PROTO_ST : PROTO_B;
#undef HASABS
        if (proto_forced >= 0) src_proto = proto_forced;
    }
    if (setup_uinput_touch() < 0) return 1;
    if (setup_uinput_keys() < 0) fprintf(stderr, "warning: no keys device\n");
    set_rt(RT_GCONF >= 0 ? RT_GCONF : RT_PRIO, "veradroid-input"); started = 1;
    if (ioctl(tfd, EVIOCGRAB, 1) < 0) perror("EVIOCGRAB");     /* from now on only we see the touches */
    if (TAPDEV && TAPDEV[0]) {
        tapfd = open(TAPDEV, O_RDONLY | O_NONBLOCK | O_CLOEXEC);
        if (tapfd < 0) fprintf(stderr, "tapdev %s: %s\n", TAPDEV, strerror(errno));
        else if (ioctl(tapfd, EVIOCGRAB, 1) < 0) perror("EVIOCGRAB tapdev");
    }
    if (PTDEV && PTDEV[0]) {
        ptfd = open(PTDEV, O_RDONLY | O_NONBLOCK | O_CLOEXEC);
        if (ptfd < 0) fprintf(stderr, "ptkeys %s: %s\n", PTDEV, strerror(errno));
        else if (ioctl(ptfd, EVIOCGRAB, 1) < 0) perror("EVIOCGRAB ptkeys");
        if (ptfd >= 0) { char pn[64] = ""; if (ioctl(ptfd, EVIOCGNAME(sizeof(pn) - 1), pn) >= 0 && strstr(pn, "fsr")) pt_fsr = 1; }
        else logf_("ptkeys: %s map=%d swap=%d", PTDEV, PT_MAP_CLI, PT_SWAP_CLI);
    }
    if (ACCELDEV && ACCELDEV[0] && strncmp(ACCELDEV, "/dev/", 5) != 0) {
        accelfd = open(ACCELDEV, O_RDONLY | O_NONBLOCK | O_CLOEXEC);
        if (accelfd < 0) fprintf(stderr, "accel %s: %s\n", ACCELDEV, strerror(errno));
        else logf_("accel: %s mode=%s", ACCELDEV, ACCEL_LEGACY ? "legacy" : "modern");
    }
    {
        struct input_absinfo ai;
        if (src_proto == PROTO_B && ioctl(tfd, EVIOCGABS(ABS_MT_SLOT), &ai) == 0 && ai.value >= 0 && ai.value < MAXSLOT) hw_slot = cur_slot = ai.value;
    }
    if (PENDEV && PENDEV[0]) pen_open();          /* only read here: grabbed on the first pen event that finds G_PEN=1 */
    if (EDGE_TOP < 0) EDGE_TOP = EDGE;
    /* Scale edge strip proportionally on tall high-res panels (e.g. KS3 / KSC 1986x2648) so bottom/top gestures remain easy to hit */
    if (H > 1800 && EDGE > 0 && EDGE < 160) {
        EDGE = EDGE * H / 1696;
        if (EDGE_TOP > 0 && EDGE_TOP < 160) EDGE_TOP = EDGE_TOP * H / 1696;
    }
    EDGE_BASE = EDGE; EDGE_TOP_BASE = EDGE_TOP; EDGE_SWIPE_BASE = EDGE_SWIPE;
    int ifd = -1;
    if (INJECT) { mkfifo(INJECT, 0600); ifd = open(INJECT, O_RDWR | O_NONBLOCK | O_CLOEXEC); }
    touch_ts_init();
    gconf_load();
    sensor_sync();
    logf_("started: dev=%s %dx%d edge=%d window=%dms corner=%d/%dms gestures=%d", dev, W, H, EDGE, WINDOW_MS, CORNER, CORNER_MS, GESTURES);
    if (src_proto != PROTO_B) logf_("source is %s: converted to slots", src_proto == PROTO_A ? "multitouch protocol A" : "single touch");
    if (ROT_ON) logf_("rotate %d: panel %dx%d (visible width %d) -> logical %dx%d", ROT, PW, PH, VW, W, H);

    struct input_event frame[MAXEV];
    int nf = 0, dropping = 0;
    while (!quit) {
        if (want_release) {
            want_release = 0;
            boost_end();
            if (scroll_sent == 1) epd_cmd("SCROLL 0\n");
            scroll_sent = 0;
            prev_any = 0;
            dz_on = 0;
            kb_typing_until = 0;
            kb_last_t = 0;
            ime_chk_ms = -1000;
            accel_pending_rot = -1;
            accel_due_ms = 0;
            if (!paused) { pen_ungrab(); pen_tip = pen_tools = 0; release_android(1, "released to the Kindle"); ioctl(tfd, EVIOCGRAB, 0); if (tapfd >= 0) ioctl(tapfd, EVIOCGRAB, 0); if (ptfd >= 0) ioctl(ptfd, EVIOCGRAB, 0); paused = 1; sensor_sync(); md = IDLE; nheld = 0; nf = 0; memset(sl, 0, sizeof(sl)); memset(as_, 0, sizeof(as_)); st_btn = 0; logf_("released"); }
        }
        if (want_grab) {
            want_grab = 0;
            if (paused) {
                ioctl(tfd, EVIOCGRAB, 1); if (tapfd >= 0) ioctl(tapfd, EVIOCGRAB, 1); if (ptfd >= 0) { ioctl(ptfd, EVIOCGRAB, 1); fd_drain_ev(ptfd); } paused = 0; gconf_load(); sensor_sync(); md = IDLE; prev_any = 0; scroll_sent = 0; dz_on = 0; nheld = 0; nf = 0; memset(sl, 0, sizeof(sl)); memset(as_, 0, sizeof(as_)); st_btn = 0;
                struct input_absinfo ai;
                if (src_proto == PROTO_B && ioctl(tfd, EVIOCGABS(ABS_MT_SLOT), &ai) == 0 && ai.value >= 0 && ai.value < MAXSLOT) hw_slot = cur_slot = ai.value;
                release_android(1, "grabbed again");
                pen_apply();
                logf_("grabbed again");
            }
        }
        long long now_t = now_ms();
        if (boost_until && now_t >= boost_until) boost_end();
        else if (boost_on && !boost_until && boost_t0 && now_t - boost_t0 >= BOOST_HOLD_MAX_MS) boost_end();
        accel_check_due(now_t);
        int tap_poll = (tapfd >= 0 && !paused && G_TAP) ? tapfd : -1;
        int accel_poll = (accelfd >= 0 && !paused && G_AUTO_ROTATE) ? accelfd : -1;
        int pt_poll = !paused ? ptfd : -1;
        struct pollfd pf[6] = { { tfd, POLLIN, 0 }, { ifd, POLLIN, 0 }, { tap_poll, POLLIN, 0 }, { accel_poll, POLLIN, 0 }, { pt_poll, POLLIN, 0 }, { penfd, POLLIN, 0 } };
        /* Exact deadline poll timeout: avoids 100 Hz wakeups during touch hold and removes up to 10 ms jitter on WINDOW_MS / EDGE_HOLD_MS */
        int pto = -1;
        long long dl = -1;
        if (md == PENDING) dl = t_down + WINDOW_MS;
        else if ((md == EDGE_B || md == EDGE_T) && !corner_fired && count_active() == 1) {
            int as = active_slot();
            int sy = sl[as].sy >= 0 ? sl[as].sy : sl[as].y;
            int dy = sl[as].y - sy;
            dl = t_down + edge_hold_for(md, dy);
        }
        else if (md == EDGE_ARM) dl = arm_t + G_EB_HOLD_MS;
        else if (md == TZ) dl = t_down + G_TZ_MS;
        else if (md == TWO && !two_done && !two_slide_active && G_TWO_LONG) dl = two_t0 + 2000;
        else if ((md == PASS || md == EDGE_FWD) && !corner_fired && CORNER_MS > 0 && count_active() == 1) dl = t_down + CORNER_MS;
        if (dl >= 0) {
            long long left = dl - now_t;
            pto = left > 0 ? (int)(left > 60000 ? 60000 : left) : 1;
        }
        if (STUCK_MS > 0 && (out_any() || count_active())) { int w = STUCK_MS / 4 > 10 ? STUCK_MS / 4 : 10; if (pto < 0 || w < pto) pto = w; }
        if (boost_until) { long long left = boost_until - now_t; if (left < 1) left = 1; if (pto < 0 || left < pto) pto = (int)left; }
        else if (boost_on && boost_t0) { long long left = (boost_t0 + BOOST_HOLD_MAX_MS) - now_t; if (left < 1) left = 1; if (pto < 0 || left < pto) pto = (int)left; }
        if (accel_pending_rot >= 0 && accel_due_ms > 0) { long long left = accel_due_ms - now_t; if (left < 1) left = 1; if (pto < 0 || left < pto) pto = (int)left; }
        if (pen_owns) { long long left = pen_last + (pen_down ? PEN_DOWN_CHECK_MS : PEN_IDLE_MS) - now_t; if (left < 1) left = 1; if (pto < 0 || left < pto) pto = (int)left; }
        int pr = poll(pf, 6, pto);   /* a negative fd is skipped by poll */
        if (pr >= 0 && penfd >= 0) {
            int pen_ev = pr > 0 && (pf[5].revents & (POLLIN | POLLERR | POLLHUP));
            if (pen_ev) pen_read();
            pen_tick();
            if (pen_ev && !(pf[0].revents & POLLIN) && !(ifd >= 0 && (pf[1].revents & POLLIN)) && !(tap_poll >= 0 && (pf[2].revents & (POLLIN | POLLERR | POLLHUP)))
                && !(accel_poll >= 0 && (pf[3].revents & (POLLIN | POLLERR | POLLHUP))) && !(pt_poll >= 0 && (pf[4].revents & (POLLIN | POLLERR | POLLHUP)))) continue;
        }
        if (pr > 0 && pt_poll >= 0 && (pf[4].revents & (POLLIN | POLLERR | POLLHUP))) {
            ptkeys_read();
            if (!(pf[0].revents & POLLIN) && !(ifd >= 0 && (pf[1].revents & POLLIN)) && !(tap_poll >= 0 && (pf[2].revents & (POLLIN | POLLERR | POLLHUP))) && !(accel_poll >= 0 && (pf[3].revents & (POLLIN | POLLERR | POLLHUP)))) continue;
        }
        if (pr > 0 && accel_poll >= 0 && (pf[3].revents & (POLLIN | POLLERR | POLLHUP))) {
            accel_read();
            if (!(pf[0].revents & POLLIN) && !(ifd >= 0 && (pf[1].revents & POLLIN)) && !(tap_poll >= 0 && (pf[2].revents & (POLLIN | POLLERR | POLLHUP)))) continue;
        }
        if (pr > 0 && tap_poll >= 0 && (pf[2].revents & (POLLIN | POLLERR | POLLHUP))) {
            tap_read();
            if (!(pf[0].revents & POLLIN) && !(ifd >= 0 && (pf[1].revents & POLLIN))) continue;
        }
        if (pr > 0 && ifd >= 0 && (pf[1].revents & POLLIN)) { inject_cmd(ifd); if (!(pf[0].revents & POLLIN)) continue; }   /* nothing to time while idle: sleep until a touch or a signal */
        if (pr == 0) {
            accel_check_due(now_ms());
            /* idle tick: lets PENDING expire and long presses fire without new events */
            if (md == PENDING && now_ms() - t_down >= WINDOW_MS) {
                if (count_active() >= 2 && two_any()) {
                    nheld = 0; md = TWO; two_t0 = now_ms();
                    two_begin();
                } else { flush_held(); md = PASS; }
            }
            if ((md == EDGE_B || md == EDGE_T) && !corner_fired && count_active() == 1) {
                int as = active_slot();
                int sy = sl[as].sy >= 0 ? sl[as].sy : sl[as].y;
                int dy = sl[as].y - sy;
                if (now_ms() - t_down >= edge_hold_for(md, dy)) {
                    flush_held();                /* held still in the edge strip (long press there): let Android have it now */
                    edge_kind = md;
                    md = EDGE_FWD;
                }
            }
            if (md == EDGE_ARM) eb_armed(count_active(), 0);   /* swipe up and hold: a still finger sends nothing */
            if (md == TZ && now_ms() - t_down >= G_TZ_MS) {   /* a still finger sends nothing: the long press goes to Android */
                n_tz_pass++;
                if (TOUCH_DEBUG) logf_("tap zone: held, to Android");
                flush_held(); md = PASS;
            }
            if (md == TWO && !two_done && !two_slide_active && G_TWO_LONG && now_ms() - two_t0 >= 2000) {
                two_done = 1;                    /* evaluated once: never re-arm expired deadline (prevents 1000 Hz poll spin) */
                if (count_active() >= 2 && sl[two_i[0]].active && sl[two_i[1]].active
                    && abs(sl[two_i[0]].x - two_sx[0]) < 60 && abs(sl[two_i[0]].y - two_sy[0]) < 60
                    && abs(sl[two_i[1]].x - two_sx[1]) < 60 && abs(sl[two_i[1]].y - two_sy[1]) < 60) action("invert", NULL);
            }
            if (md == PASS && !corner_fired && CORNER_MS > 0 && count_active() == 1 && now_ms() - t_down >= CORNER_MS) {
                corner_fired = 1;                /* evaluated once: non-corner hold must not spin poll(1ms) forever */
                int as = active_slot();
                const char *cn;
                int sx = sl[as].sx >= 0 ? sl[as].sx : sl[as].x, sy = sl[as].sy >= 0 ? sl[as].sy : sl[as].y;
                if (sl[as].active && in_corner(sl[as].x, sl[as].y, &cn) && abs(sl[as].x - sx) < 40 && abs(sl[as].y - sy) < 40 && hold_is_real(as)) {
                    logf_("corner: %s held %lld ms at %d,%d", cn, now_ms() - t_down, sl[as].x, sl[as].y);
                    cancel_to_android(); action(cn, NULL); md = SWALLOW;
                }
            }
            /* the same for a touch that started in the top / bottom edge strip and was handed to Android (EDGE_FWD): a finger
               held still sends no events, so only this tick sees the time run out. Same rule as handle_frame's EDGE_FWD
               branch (moved < 40 px) */
            if (md == EDGE_FWD && !corner_fired && CORNER_MS > 0 && count_active() == 1 && now_ms() - t_down >= CORNER_MS) {
                corner_fired = 1;
                int as = active_slot();
                const char *cn;
                int sx = sl[as].sx >= 0 ? sl[as].sx : sl[as].x, sy = sl[as].sy >= 0 ? sl[as].sy : sl[as].y;
                if (sl[as].active && in_corner(sl[as].x, sl[as].y, &cn) && abs(sl[as].x - sx) < 40 && abs(sl[as].y - sy) < 40 && hold_is_real(as)) {
                    logf_("corner: %s held %lld ms at %d,%d", cn, now_ms() - t_down, sl[as].x, sl[as].y);
                    cancel_to_android(); action(cn, NULL); md = SWALLOW;
                }
            }
            stuck_watchdog();
            continue;
        }
        if (pr < 0) { if (errno == EINTR) continue; break; }
        /* read everything that is queued in one call: one event per read() kept a starved single-core reader even further
           behind the 64-event evdev buffer of the 3.0 kernels */
        static struct input_event rb[64];
        static int eio_retries = 0;
        ssize_t n = read(tfd, rb, sizeof(rb));
        if (n < (ssize_t)sizeof(rb[0])) {
            if (n < 0 && (errno == EINTR || errno == EAGAIN)) continue;
            if (n < 0 && (errno == EIO || errno == ENODEV) && eio_retries < 10) {
                eio_retries++;
                usleep(100000);
                continue;
            }
            break;
        }
        eio_retries = 0;
        last_hw_ms = now_ms();
        if (paused) { nf = 0; dropping = 0; continue; }
        for (int k = 0; k < (int)(n / (ssize_t)sizeof(rb[0])); k++) {
            struct input_event e = rb[k];
            if (e.type == EV_SYN && e.code == SYN_DROPPED) {
                /* the kernel lost events: throw away the partial frame and everything up to the next SYN_REPORT,
                   then take the finger state from the kernel (evdev's documented recovery) */
                nf = 0; dropping = 1; drops++;
                continue;
            }
            if (e.type == EV_SYN && e.code == SYN_REPORT) {
                if (dropping) { dropping = 0; nf = 0; resync_slots(1); continue; }
                if (nf < MAXEV) frame[nf++] = e;
                if (src_proto == PROTO_B) {
                    /* name the slot: the panel only sends ABS_MT_SLOT when it changes, so a frame without one belongs to
                       the slot of the last one it sent. When a gesture swallowed that frame, Android's slot pointer stayed
                       elsewhere and this frame's contact landed in the wrong slot there (see the header) */
                    for (int k = 0; k < nf; k++) {
                        if (frame[k].type != EV_ABS) continue;
                        if (frame[k].code == ABS_MT_SLOT) break;
                        if (frame[k].code >= ABS_MT_TOUCH_MAJOR && frame[k].code <= ABS_MT_TOOL_Y && nf < MAXEV) {
                            memmove(&frame[1], &frame[0], nf * sizeof(frame[0]));
                            frame[0] = frame[1]; frame[0].type = EV_ABS; frame[0].code = ABS_MT_SLOT; frame[0].value = hw_slot; nf++;
                            break;
                        }
                    }
                    for (int k = 0; k < nf; k++)
                        if (frame[k].type == EV_ABS && frame[k].code == ABS_MT_SLOT) hw_slot = frame[k].value;
                    if (tlock_frame(frame, nf)) { nf = 0; continue; }
                    if (new_touch_over_active(frame, nf)) resync_slots(0);
                    rot_frame(frame, nf, 1);
                    handle_frame(frame, nf);
                } else {
                    static struct input_event conv[MAXEV];
                    int nc = normalize_frame(frame, nf, conv, MAXEV);
                    if (nc && !tlock_frame(conv, nc)) { rot_frame(conv, nc, 1); handle_frame(conv, nc); }
                }
                nf = 0;
            } else if (!dropping && nf < MAXEV - 1) frame[nf++] = e;
        }
    }
    boost_end();
    if (touch_ts_ptr) { munmap((void *)touch_ts_ptr, sizeof(uint64_t)); touch_ts_ptr = NULL; }
    ioctl(tfd, EVIOCGRAB, 0);
    if (tapfd >= 0) ioctl(tapfd, EVIOCGRAB, 0);
    if (ptfd >= 0) { ioctl(ptfd, EVIOCGRAB, 0); close(ptfd); ptfd = -1; }
    if (penfd >= 0) { pen_ungrab(); close(penfd); penfd = -1; }
    if (accelfd >= 0) { close(accelfd); accelfd = -1; }
    ioctl(ufd, UI_DEV_DESTROY);
    if (kfd >= 0) ioctl(kfd, UI_DEV_DESTROY);
    logf_("boost: %lu times, scroll hints: %lu, idle thaws: %lu", n_boost, n_scroll, n_thaw);
    if (n_tz || n_tz_pass) logf_("tap zones: %lu taps turned into page keys, %lu touches handed to Android", n_tz, n_tz_pass);
    if (PENDEV) logf_("pen: %lu pen touches sent as a finger", n_pen);
    logf_("stuck contacts: %lu lifted in Android, %lu tracking id changes, %lu watchdog checks, %lu resets", n_released, n_tidchg, n_wd, n_reset);
    logf_("stopped, forwarded %lu events, %lu drops, %lu stuck fingers lifted, %lu BTN_TOUCH fixed, %lu pressure fixed", fwd_count, drops, resync_lifts, btn_fixes, pres_fixes);
    return 0;
}
