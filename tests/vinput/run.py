#!/usr/bin/env python3
"""Native veradroid-input test (driven by tests/vinput-test.sh, needs Linux: gcc + linux/input.h).

Feeds synthetic touch streams in three source protocols into a natively built veradroid-input through fakeevdev.so
(LD_PRELOAD: the touch device is a FIFO, uinput writes go to files) and checks:
  - every gesture fires its action / key, for protocol B (goodix-ts gtx8 framing), A (with and without
    ABS_MT_TRACKING_ID) and single touch (where a gesture needs only one finger);
  - normal one-finger taps / swipes reach the virtual touch screen with the same contacts as with a B panel, and the
    touch-down is forwarded no later than the existing two-finger decision window (+ one 10 ms poll tick + slack);
  - with --base OLD_BINARY: for protocol B the new binary's output (touch + key events + actions) is identical to the
    old one's, event for event;
  - stuck contacts (fix/vinput-stuck): whatever the panel does and whatever a gesture swallows, Android ends with no
    contact down: a slot change inside a swallowed gesture (KT5 diag: edge swipe -> panel left two contacts down), a
    tracking id that changes without a lift, a lift the kernel has but never sent (watchdog, EVIOCGMTSLOTS), the
    host's "reset", panels without BTN_TOUCH and with 32 slots (pt_mt), and random multi-finger streams;
  - panels with ABS_MT_PRESSURE (VT_PRES): every new contact reaches Android with a pressure > 0 (Android counts a
    contact with pressure 0 as hovering), also when the panel / the --inject path leaves pressure out, alternating
    between two values so a repeat is not dropped as unchanged; a panel's own pressure is forwarded untouched.
usage: run.py NEW_BINARY SHIM.so [--base OLD_BINARY]
"""
import json, os, struct, subprocess, sys, tempfile, time
from concurrent.futures import ThreadPoolExecutor

EV_SYN, EV_KEY, EV_ABS = 0, 1, 3
SYN_REPORT, SYN_MT_REPORT = 0, 2
BTN_TOUCH = 0x14a
ABS_X, ABS_Y = 0, 1
SLOT, MAJOR, PX, PY, TID, PRES = 0x2f, 0x30, 0x35, 0x36, 0x39, 0x3a
KEY_BACK = 158
EVFMT = 'llHHi'
EVSZ = struct.calcsize(EVFMT)
UDEV_SZ = 80 + 8 + 4 + 64 * 4 * 4          # struct uinput_user_dev
WINDOW = 40
ARGS = ['--w', '1272', '--h', '1696', '--edge', '120', '--window', str(WINDOW), '--edge-hold', '60', '--edge-swipe', '80',
        '--edge-back', '1', '--corner-ms', '2000']


class Encoder:
    """turns a list of fingers [(fid, x, y), ...] per frame into what a driver of that protocol sends"""
    def __init__(self, proto, pres=None):
        self.pres = pres                        # not None: the panel sends this ABS_MT_PRESSURE with every new contact
        self.p = proto; self.prev = {}; self.btn = 0; self.slot = -1; self.stx = self.sty = None; self.n = 0

    def frame(self, fingers):
        ev = []
        cur = {f: (x, y) for f, x, y in fingers}
        if self.p == 'B':                       # goodix_ts_report_finger after the input core's filtering
            if cur and not self.btn: ev.append((EV_KEY, BTN_TOUCH, 1))
            if not cur and self.btn: ev.append((EV_KEY, BTN_TOUCH, 0))
            for s in range(10):
                if s in self.prev and s not in cur:
                    if self.slot != s: ev.append((EV_ABS, SLOT, s)); self.slot = s
                    ev.append((EV_ABS, TID, -1))
                elif s in cur:
                    old = self.prev.get(s)
                    vals = []
                    if old is None: vals.append((TID, s))
                    if old is None or old[0] != cur[s][0]: vals.append((PX, cur[s][0]))
                    if old is None or old[1] != cur[s][1]: vals.append((PY, cur[s][1]))
                    if old is None: vals.append((MAJOR, 30))
                    if old is None and self.pres is not None: vals.append((PRES, self.pres))
                    if vals and self.slot != s: ev.append((EV_ABS, SLOT, s)); self.slot = s
                    ev += [(EV_ABS, c, v) for c, v in vals]
        elif self.p in ('A', 'AID'):
            self.n += 1                         # protocol A has no order: send the contacts reversed every other frame
            for f, (x, y) in sorted(cur.items(), reverse=self.n % 2 == 0):
                if self.p == 'AID': ev.append((EV_ABS, TID, 100 + f))
                ev += [(EV_ABS, PX, x), (EV_ABS, PY, y), (EV_ABS, MAJOR, 30), (EV_SYN, SYN_MT_REPORT, 0)]
            if not cur: ev.append((EV_SYN, SYN_MT_REPORT, 0))
            if cur and not self.btn: ev.append((EV_KEY, BTN_TOUCH, 1))
            if not cur and self.btn: ev.append((EV_KEY, BTN_TOUCH, 0))
        else:                                   # ST: one finger only
            if cur:
                x, y = list(cur.values())[0]
                if x != self.stx: ev.append((EV_ABS, ABS_X, x)); self.stx = x
                if y != self.sty: ev.append((EV_ABS, ABS_Y, y)); self.sty = y
            if cur and not self.btn: ev.append((EV_KEY, BTN_TOUCH, 1))
            if not cur and self.btn: ev.append((EV_KEY, BTN_TOUCH, 0))
        self.btn = 1 if cur else 0
        self.prev = cur
        ev.append((EV_SYN, SYN_REPORT, 0))
        return ev


def path(points, ms, steps=12):
    """one finger moving from points[0] to points[1] in ms: list of (t_ms, x, y)"""
    (x1, y1), (x2, y2) = points
    return [(ms * i // steps, x1 + (x2 - x1) * i // steps, y1 + (y2 - y1) * i // steps) for i in range(steps + 1)]


def scenario(name):
    """-> list of (t_ms, fingers) frames; the last one is all-up"""
    S = {}
    S['tap'] = [(0, [(0, 500, 800)]), (60, [(0, 500, 800)]), (80, [])]
    S['tap2'] = S['tap'] + [(400, [(0, 500, 800)]), (460, [(0, 500, 800)]), (480, [])]   # same slot, same place, twice
    S['swipe'] = [(t, [(0, x, y)]) for t, x, y in path(((900, 800), (200, 820)), 300)] + [(320, [])]
    S['vswipe'] = [(t, [(0, x, y)]) for t, x, y in path(((600, 1200), (610, 400)), 300)] + [(320, [])]
    S['edge_back'] = [(t, [(0, x, y)]) for t, x, y in path(((636, 1680), (636, 1450)), 80, 4)] + [(100, [])]
    S['edge_back_slow'] = [(t, [(0, x, y)]) for t, x, y in path(((636, 1680), (636, 1450)), 150, 6)] + [(170, [])]
    S['edge_panel'] = [(t, [(0, x, y)]) for t, x, y in path(((636, 10), (636, 300)), 150, 6)] + [(170, [])]
    S['edge_tap'] = [(0, [(0, 636, 1660)]), (40, [(0, 636, 1660)]), (60, [])]
    # #149: a pull-down that starts just below the top strip (--edge 120; up to 2.5x the strip) is the panel too, and a
    # tap at the same place still reaches Android
    S['edge_panel_low'] = [(t, [(0, x, y)]) for t, x, y in path(((636, 200), (636, 500)), 150, 6)] + [(170, [])]
    S['edge_low_tap'] = [(0, [(0, 636, 200)]), (60, [(0, 636, 200)]), (80, [])]
    # corner long press with frames every 200 ms, outside the top / bottom edge strips (--edge 120 < corner 160)
    S['corner'] = [(t, [(0, 50, 140)]) for t in range(0, 2400, 200)] + [(2450, [])]
    # corner long press starting INSIDE an edge strip (fix/corner-in-edge): the finger is held still, so after the
    # touch-down the driver sends nothing until the release -- only the poll tick can see the 2 s run out
    for c, (x, y) in {'tl': (50, 50), 'tr': (1222, 50), 'bl': (50, 1650), 'br': (1222, 1650)}.items():
        S['corner_strip_' + c] = [(0, [(0, x, y)]), (2450, [])]
    S['corner_strip_moving'] = [(t, [(0, 50 + (t // 200) % 2, 1650)]) for t in range(0, 2400, 200)] + [(2450, [])]
    # an edge swipe that starts in a corner is still back / panel; a tap in a corner inside the strip still reaches
    # Android; a long press in the strip outside the corners is not a gesture
    S['corner_swipe_back'] = [(t, [(0, x, y)]) for t, x, y in path(((60, 1680), (60, 1450)), 80, 4)] + [(100, [])]
    S['corner_swipe_panel'] = [(t, [(0, x, y)]) for t, x, y in path(((1212, 10), (1212, 300)), 150, 6)] + [(170, [])]
    S['corner_strip_tap'] = [(0, [(0, 50, 1650)]), (40, [(0, 50, 1650)]), (60, [])]
    S['strip_long'] = [(0, [(0, 636, 1650)]), (2450, [])]
    S['two_tap'] = [(0, [(0, 400, 800), (1, 800, 800)]), (80, [(0, 401, 800), (1, 800, 801)]), (150, [])]
    S['two_stagger'] = [(0, [(0, 400, 800)]), (20, [(0, 400, 800), (1, 800, 800)]), (150, [])]
    # #753: two opposite corners tapped together = a screenshot, like the Kindle itself. The second thumb may be late (after
    # the two-finger window, the first press already with Android); too late, moved = not a screenshot; held 2 s = invert as before
    S['diag_shot'] = [(0, [(0, 60, 60), (1, 1220, 1640)]), (80, [(0, 61, 60), (1, 1220, 1641)]), (150, [])]
    S['diag_shot_late'] = [(0, [(0, 1200, 200)]), (100, [(0, 1201, 200)]), (220, [(0, 1201, 200), (1, 70, 1500)]), (330, [])]
    S['diag_shot_edge'] = [(0, [(0, 60, 1660)]), (150, [(0, 60, 1660), (1, 1210, 60)]), (300, [(1, 1210, 60)]), (330, [])]
    S['diag_too_late'] = [(0, [(0, 60, 200)]), (600, [(0, 60, 200), (1, 1220, 1500)]), (700, [])]
    S['diag_held'] = [(t, [(0, 60, 60), (1, 1220, 1640)]) for t in range(0, 2400, 200)] + [(2450, [])]
    S['diag_same_side'] = [(0, [(0, 60, 200), (1, 60, 1500)]), (80, [(0, 60, 200), (1, 60, 1500)]), (150, [])]
    S['two_long'] = [(t, [(0, 400, 800), (1, 800, 800)]) for t in range(0, 2400, 200)] + [(2450, [])]
    S['two_back'] = [(t, [(0, 300 + 500 * i // 10, 800), (1, 300 + 500 * i // 10, 1000)]) for i, t in
                     enumerate(range(0, 220, 20))] + [(240, [])]
    S['two_light'] = [(t, [(0, 300, 1200 - 50 * i), (1, 400, 1200 - 50 * i)]) for i, t in
                      enumerate(range(0, 220, 20))] + [(240, [])]
    S['two_warmth'] = [(t, [(0, 900, 600 + 50 * i), (1, 1000, 600 + 50 * i)]) for i, t in
                       enumerate(range(0, 220, 20))] + [(240, [])]
    # every two-finger gesture off: two fingers go to Android (pinch); finger 0 moves left, finger 1 right
    # a fast drag (a frame every 4 ms, 6 px per frame): past PASS_PX after ~12 ms, long before the 40 ms window ends
    S['fast_drag'] = [(t, [(0, x, y)]) for t, x, y in path(((636, 1300), (636, 700)), 400, 100)] + [(420, [])]
    # a second finger 20 ms after the first, which moved a little (8 px, under PASS_PX): still the two-finger tap
    S['two_stagger_wobble'] = [(0, [(0, 400, 800)]), (10, [(0, 404, 804)]), (20, [(0, 404, 804), (1, 800, 800)]), (150, [])]
    S['pinch'] = [(t, [(0, 600 - 30 * i, 800), (1, 700 + 30 * i, 820)]) for i, t in enumerate(range(0, 220, 20))] + [(240, [])]
    # one of two fingers lifts, the other keeps moving (pinch off -> Android): the right one must keep its slot
    S['pinch_lift'] = ([(t, [(0, 400, 800), (1, 800 + 10 * i, 800)]) for i, t in enumerate(range(0, 100, 20))] +
                       [(t, [(1, 850 + 10 * i, 800)]) for i, t in enumerate(range(100, 200, 20))] + [(220, [])])
    # bottom edge in thirds (G_EDGE_THIRDS=1): swipe up from the left / middle / right third, swipe up and hold still
    up = lambda x, ms=80, st=4: [(t, [(0, xx, y)]) for t, xx, y in path(((x, 1680), (x, 1450)), ms, st)]
    S['eb_left'] = up(200) + [(100, [])]
    S['eb_mid'] = up(636) + [(100, [])]
    S['eb_right'] = up(1100) + [(100, [])]
    S['eb_left_slow'] = up(200, 150, 6) + [(170, [])]          # past the 60 ms edge hold: Android had the touch
    S['eb_hold'] = up(636) + [(200, [(0, 640, 1452)]), (900, [])]     # still (within the slop) for ~800 ms after the swipe
    S['eb_hold_left'] = up(200) + [(1000, [])]                  # no frames at all while held: only the idle tick sees it
    S['eb_hold_short'] = up(636) + [(400, [])]                  # held ~300 ms: not long enough
    S['eb_drag'] = [(t, [(0, x, y)]) for t, x, y in path(((636, 1680), (636, 700)), 1200, 40)] + [(1220, [])]   # slow, never still
    S['eb_tap'] = [(0, [(0, 200, 1660)]), (40, [(0, 200, 1660)]), (60, [])]
    return S[name]


EXPECT = {   # name -> (actions in the log, keys, touch reaches Android)
    'tap': ([], [], True), 'swipe': ([], [], True), 'vswipe': ([], [], True), 'edge_tap': ([], [], True),
    'edge_back': (['hint back'], [KEY_BACK], False), 'edge_back_slow': (['hint back'], [KEY_BACK], 'cancel'), 'edge_panel': (['panel'], [], False), 'edge_panel_low': (['panel'], [], False), 'edge_low_tap': ([], [], True),
    'corner': (['tl'], [], 'cancel'),
    'corner_strip_tl': (['tl'], [], 'cancel'), 'corner_strip_tr': (['tr'], [], 'cancel'),
    'corner_strip_bl': (['bl'], [], 'cancel'), 'corner_strip_br': (['br'], [], 'cancel'),
    'corner_strip_moving': (['bl'], [], 'cancel'),
    'corner_swipe_back': (['hint back'], [KEY_BACK], False), 'corner_swipe_panel': (['panel'], [], False),
    'corner_strip_tap': ([], [], True), 'strip_long': ([], [], True),
    'diag_shot': (['shot'], [], False), 'diag_shot_late': (['shot'], [], 'cancel'), 'diag_shot_edge': (['shot'], [], 'cancel'),
    'diag_too_late': ([], [], True), 'diag_held': (['invert'], [], False), 'diag_same_side': (['clear'], [], False),
    'two_tap': (['clear'], [], False), 'two_stagger': (['clear'], [], False), 'two_long': (['invert'], [], False),
    'two_back': (['hint back'], [KEY_BACK], False), 'fast_drag': ([], [], True), 'two_stagger_wobble': (['clear'], [], False), 'pinch': ([], [], True), 'pinch_lift': ([], [], True), 'two_light': (['light +'], [], False), 'two_warmth': (['warmth -'], [], False),
}
ONE = ['tap', 'swipe', 'vswipe', 'edge_tap', 'edge_back', 'edge_back_slow', 'edge_panel', 'edge_panel_low', 'edge_low_tap', 'corner',
       'corner_strip_tl', 'corner_strip_tr', 'corner_strip_bl', 'corner_strip_br', 'corner_strip_moving',
       'corner_swipe_back', 'corner_swipe_panel', 'corner_strip_tap', 'strip_long']
# behaviour this branch changes on purpose: the base binary fires nothing for these (corner check only in PASS)
CHANGED = {'corner_strip_tl', 'corner_strip_tr', 'corner_strip_bl', 'corner_strip_br', 'corner_strip_moving',
           'edge_panel_low', 'diag_shot', 'diag_shot_late', 'diag_shot_edge'}     # #149：从顶边稍低一点往下划也开面板，旧程序没有这个动作
PINCH = ['pinch', 'pinch_lift']
TWO = ['diag_shot', 'diag_shot_late', 'diag_shot_edge', 'diag_too_late', 'diag_held', 'diag_same_side', 'two_tap', 'two_stagger', 'two_stagger_wobble', 'two_long', 'two_back', 'two_light', 'two_warmth']


def held_suffix(frames, want, sent, lim_ms):
    """fix/next-input-tap: the frames held for the gesture decision reach Android as one touch-down at the latest held
    position, so Android's frames are `want` minus a prefix of frames that were all sent within lim_ms of the touch-down
    (the hold), possibly with the first frame of the rest being that latest held position"""
    if frames == want: return True
    t0 = sent[0][0] if sent else 0
    held = sum(1 for t, f in sent if f and (t - t0) * 1000 <= lim_ms)
    for k in range(1, held + 1):
        if frames == want[k:]: return True
    # ... and the tap dead zone (TAP_PX) after it: the touch-down at a held position, then the finger from where it left
    # the zone (a few more frames, also within lim_ms of the touch-down)
    if frames and frames[0] in want[:held + 1]:
        i = want.index(frames[0])
        for j in range(i + 1, held + 1):
            if frames[1:] == want[j:]: return True
    return False


def read_events(fn, skip_udev):
    if not os.path.exists(fn): return []
    b = open(fn, 'rb').read()
    if skip_udev: b = b[UDEV_SZ:]
    return [struct.unpack(EVFMT, b[i:i + EVSZ]) for i in range(0, len(b) - EVSZ + 1, EVSZ)]


def decode_mt(evs):
    """virtual protocol-B stream -> list of frames, each a sorted tuple of (x, y) of the active contacts"""
    slots, cur, frames = {}, 0, []
    for _, _, t, c, v in evs:
        if t == EV_ABS and c == SLOT: cur = v
        elif t == EV_ABS and c == TID:
            if v < 0: slots.pop(cur, None)
            else: slots[cur] = [None, None]
        elif t == EV_ABS and c in (PX, PY) and cur in slots: slots[cur][c - PX] = v
        elif t == EV_SYN and c == SYN_REPORT:
            f = tuple(sorted(tuple(p) for p in slots.values()))
            if not frames or frames[-1] != f: frames.append(f)
    return frames


class EncoderPT(Encoder):
    """pt_mt (KT5 / KT6): protocol B, 32 slots, a fresh tracking id per contact (input_mt), optionally no BTN_TOUCH"""
    def __init__(self, nobtn=True):
        Encoder.__init__(self, 'B'); self.nobtn = nobtn; self.tid = 500

    def frame(self, fingers):
        ev = []
        cur = {f: (x, y) for f, x, y in fingers}
        if not self.nobtn and cur and not self.btn: ev.append((EV_KEY, BTN_TOUCH, 1))
        if not self.nobtn and not cur and self.btn: ev.append((EV_KEY, BTN_TOUCH, 0))
        for s in range(32):
            if s in self.prev and s not in cur:
                if self.slot != s: ev.append((EV_ABS, SLOT, s)); self.slot = s
                ev.append((EV_ABS, TID, -1))
            elif s in cur:
                old = self.prev.get(s); vals = []
                if old is None: self.tid += 1; vals.append((TID, self.tid))
                if old is None or old[0] != cur[s][0]: vals.append((PX, cur[s][0]))
                if old is None or old[1] != cur[s][1]: vals.append((PY, cur[s][1]))
                if old is None: vals.append((MAJOR, 30))
                if vals and self.slot != s: ev.append((EV_ABS, SLOT, s)); self.slot = s
                ev += [(EV_ABS, c, v) for c, v in vals]
        self.btn = 1 if cur else 0; self.prev = cur
        ev.append((EV_SYN, SYN_REPORT, 0))
        return ev


def run(binary, shim, proto, name, env_extra=None, pres_send=None, inject=None, extra=None, gextra='', frames=None, enc=None):
    """frames: instead of scenario(name); a frame is a list of fingers, ('raw', [(type, code, value), ...]) sent as is,
    or ('file', path, text) written at that time (VT_MTSTATE: what the kernel says)"""
    d = tempfile.mkdtemp(prefix='vt-')
    fifo = os.path.join(d, 'touch'); os.mkfifo(fifo)
    log = os.path.join(d, 'log')
    gconf = os.path.join(d, 'gestures')
    two = 0 if name in PINCH else 1
    open(gconf, 'w').write('G_EDGE_BACK=1\nG_EDGE_PANEL=1\n' + ''.join('%s=%d\n' % (k, two) for k in ('G_TWO_TAP', 'G_TWO_LONG', 'G_TWO_BACK', 'G_TWO_SLIDE')) + gextra)
    env = dict(os.environ, LD_PRELOAD=shim, VT_SRC=fifo, VT_CAPS=proto, VT_OUT=d, **(env_extra or {}))
    ifile = os.path.join(d, 'inject')
    p = subprocess.Popen([binary, fifo, log, '', '--gconf', gconf] + ARGS + (['--inject', ifile] if inject else []) + (extra or []),
                         env=env, stderr=subprocess.PIPE)
    w = open(fifo, 'wb', buffering=0)
    time.sleep(0.3)
    enc = enc or Encoder('ST' if proto == 'ST' else proto, pres_send)
    t0 = time.monotonic(); sent = []
    for line in inject or []:
        with open(ifile, 'w') as f: f.write(line + '\n')
        time.sleep(0.4)
    for t, fingers in ([] if inject else frames if frames is not None else scenario(name)):
        dt = t0 + t / 1000 - time.monotonic()
        if dt > 0: time.sleep(dt)
        now = time.monotonic()
        sec, usec = int(now), int((now - int(now)) * 1e6)
        if fingers and fingers[0] == 'file':
            open(fingers[1], 'w').write(fingers[2]); continue
        evs = fingers[1] if fingers and fingers[0] == 'raw' else enc.frame(fingers)
        w.write(b''.join(struct.pack(EVFMT, sec, usec, a, b, c) for a, b, c in evs))
        sent.append((now, [] if fingers and fingers[0] == 'raw' else fingers))
    time.sleep(0.4)
    w.close(); p.wait(timeout=5)
    touch = read_events(os.path.join(d, 'uinput0'), True)
    keys = read_events(os.path.join(d, 'uinput1'), True)
    acts = [l.split('] action ', 1)[1].strip() for l in open(log) if '] action ' in l and 'poke' not in l]
    return dict(touch=touch, keys=[c for _, _, t, c, v in keys if t == EV_KEY and v == 1], acts=acts, sent=sent, dir=d,
                log=open(log).read())


def android_state(evs):
    """what Android's reader holds after the stream: {slot: tracking id} of the contacts down, BTN_TOUCH"""
    slots, cur, btn = {}, 0, 0
    for _, _, t, c, v in evs:
        if t == EV_ABS and c == SLOT: cur = v
        elif t == EV_ABS and c == TID:
            if v < 0: slots.pop(cur, None)
            else: slots[cur] = v
        elif t == EV_KEY and c == BTN_TOUCH: btn = v
    return slots, btn


def max_contacts(evs, since=0):
    """the most contacts Android had down at once (per SYN_REPORT written at or after `since`, monotonic seconds)"""
    slots, cur, m = set(), 0, 0
    for sec, usec, t, c, v in evs:
        if t == EV_ABS and c == SLOT: cur = v
        elif t == EV_ABS and c == TID: (slots.discard(cur) if v < 0 else slots.add(cur))
        elif t == EV_SYN and c == SYN_REPORT and sec + usec / 1e6 >= since: m = max(m, len(slots))
    return m


def new_contact_pressures(evs):
    """virtual stream -> [(slot, pressure sent in the frame of its new tracking id, or None)], plus all pressures sent"""
    cur, new, pres, out, every = 0, set(), {}, [], []
    for _, _, t, c, v in evs:
        if t == EV_ABS and c == SLOT: cur = v
        elif t == EV_ABS and c == TID and v >= 0: new.add(cur)
        elif t == EV_ABS and c == PRES: pres[cur] = v; every.append(v)
        elif t == EV_SYN and c == SYN_REPORT:
            out += [(s, pres.get(s)) for s in sorted(new)]
            new, pres = set(), {}
    return out, every


def pressure_cases(new):
    shim = sys.argv[2]
    print('== panels with ABS_MT_PRESSURE')
    for proto in ['B', 'A', 'AID']:
        for name in ['tap', 'tap2', 'swipe', 'pinch']:
            r = run(new, shim, proto, name, {'VT_PRES': '255'})
            got, every = new_contact_pressures(r['touch'])
            ok = len(got) >= (2 if name in ('tap2', 'pinch') else 1) and all(p is not None and p > 0 for _, p in got)
            check(ok, f'{proto} {name}, panel sends no pressure: every new contact got one {got}')
            if name == 'tap2':
                check(len(got) == 2 and got[0][1] != got[1][1], f'{proto} tap2: the second contact in the same slot got a different value {got}')
            if '-k' not in sys.argv: subprocess.call(['rm', '-rf', r['dir']])
    for name in ['tap', 'tap2', 'pinch']:
        r = run(new, shim, 'B', name, {'VT_PRES': '255'}, pres_send=40)
        got, every = new_contact_pressures(r['touch'])
        check(got and all(p == 40 for _, p in got) and all(v == 40 for v in every),
              f'B {name}, panel sends pressure 40: forwarded untouched {got} (all pressures sent {sorted(set(every))})')
        if '-k' not in sys.argv: subprocess.call(['rm', '-rf', r['dir']])
    r = run(new, shim, 'B', 'tap', {'VT_PRES': '255'}, inject=['tap 500 800', 'tap 500 800', 'swipe 900 800 200 820 200'])
    got, every = new_contact_pressures(r['touch'])
    check(len(got) == 3 and all(p is not None and p > 0 for _, p in got) and got[0][1] != got[1][1],
          f'--inject tap, tap, swipe: every contact got a pressure, the repeat a different one {got}')
    if '-k' not in sys.argv: subprocess.call(['rm', '-rf', r['dir']])
    r = run(new, shim, 'B', 'tap2')
    got, every = new_contact_pressures(r['touch'])
    check(not every, f'B tap2 without a pressure axis: no pressure sent ({every})')
    if '-k' not in sys.argv: subprocess.call(['rm', '-rf', r['dir']])


def early_release_cases(new):
    """PASS_PX: a single finger that moved past it inside the two-finger window goes to Android at once"""
    shim = sys.argv[2]
    print('== early release (PASS_PX)')
    def down_lat(name, gextra=''):
        r = run(new, shim, 'B', name, gextra=gextra)
        downs = [e for e in r['touch'] if e[2] == EV_ABS and e[3] in (PX, TID)]
        if '-k' not in sys.argv: subprocess.call(['rm', '-rf', r['dir']])
        return (downs[0][0] + downs[0][1] / 1e6 - r['sent'][0][0]) * 1000 if downs else None, decode_mt(r['touch']), r
    lat, frames, r = down_lat('fast_drag')
    check(lat is not None and lat < WINDOW - 10, f'fast drag: touch-down forwarded after {lat:.0f} ms (< {WINDOW - 10}, before the window ends)')
    want = []
    for _, fingers in r['sent']:
        f = tuple(sorted((x, y) for _, x, y in fingers))
        if not want or want[-1] != f: want.append(f)
    check(held_suffix(frames, want, r['sent'], WINDOW), f'fast drag: every position after the early release reached Android ({len(frames)} of {len(want)} frames)')
    lat, frames, r = down_lat('fast_drag', 'PASS_PX=0\n')
    check(lat is not None and lat >= WINDOW - 2, f'PASS_PX=0: touch-down waits for the window ({lat:.0f} ms)')
    lat, frames, r = down_lat('tap')
    check(lat is not None and lat >= WINDOW - 2, f'tap (no movement): still waits for the window ({lat:.0f} ms)')

def held_compact_cases(new):
    """fix/next-input-tap (多看 on KT6: tap-to-turn did nothing or went back a page): the frames held for the gesture
    decision used to be replayed to uinput in one burst (the kernel stamps the write time), so a tap with a few px of
    jitter reached Android as a move of thousands of px/s. Now: one touch-down at the latest held position (+ the lift
    when the finger already left); HELD_REPLAY=1 brings the replay back; a quick flick that ends inside the hold is still
    replayed as a flick."""
    shim = sys.argv[2]
    print('== held frames: one touch-down, not a burst (fix/next-input-tap)')
    jit = [(0, [(0, 800, 700)]), (10, [(0, 803, 701)]), (20, [(0, 806, 703)]), (30, [])]
    jit_long = [(0, [(0, 800, 700)]), (10, [(0, 803, 701)]), (20, [(0, 806, 703)]), (30, [(0, 807, 703)]), (60, [(0, 808, 704)]), (90, [(0, 808, 704)]), (110, [])]
    def frames_of(fr, gextra='', proto='B', enc=None):
        r = run(new, shim, proto, 'tap', frames=fr, gextra=gextra, enc=enc)
        f = decode_mt(r['touch'])
        if '-k' not in sys.argv: subprocess.call(['rm', '-rf', r['dir']])
        return f, r
    for proto in ['B', 'A', 'ST']:
        f, r = frames_of(jit, proto=proto)
        check(f == [((806, 703),), ()], f'{proto} 30 ms tap with 6 px jitter: Android gets down at the last position + up, no moves {f}')
    f, r = frames_of(jit, enc=EncoderPT())
    check(f == [((806, 703),), ()], f'pt_mt (KT6) 30 ms jittery tap: down + up {f}')
    f, r = frames_of(jit_long)
    check(f[:1] in ([((806, 703),)], [((807, 703),)]) and f[-1] == () and ((800, 700),) not in f and ((803, 701),) not in f,
          f'110 ms jittery tap (longer than the window): the held part is one touch-down, the jitter after it stays in the tap dead zone {f}')
    f, r = frames_of(jit, 'HELD_REPLAY=1\n')
    check(f == [((800, 700),), ((803, 701),), ((806, 703),), ()], f'HELD_REPLAY=1: the old replay {f}')
    # bottom edge strip (held 60 ms): a quick horizontal flick that ends inside the hold stays a flick
    flick = [(t, [(0, x, 1660)]) for t, x, y in path(((900, 1660), (700, 1660)), 40, 4)] + [(50, [])]
    f, r = frames_of(flick)
    check(len(f) >= 4 and f[0] == ((900, 1660),) and f[-1] == (), f'edge strip flick inside the hold: replayed as a flick ({len(f)} frames)')
    # a plain tap in the edge strip with jitter: down + up
    et = [(0, [(0, 600, 1660)]), (15, [(0, 603, 1661)]), (35, [])]
    f, r = frames_of(et)
    check(f == [((603, 1661),), ()], f'edge strip jittery tap: down + up {f}')
    # tap dead zone (TAP_PX, 28 px on this 1272 px panel): a tap whose contact drifts 25 px down over 120 ms (多看's flip
    # gesture: > 20 px from the touch-down = a swipe, down = previous page) reaches Android without the drift
    drift = [(0, [(0, 600, 800)])] + [(t, [(0, 600, 800 + 25 * t // 120)]) for t in range(10, 130, 10)] + [(140, [])]
    f, r = frames_of(drift)
    ys = [c[0][1] for c in f if c]
    check(f[-1] == () and len(ys) == 1 and ys[0] <= 800 + 25 * 40 // 120 + 1, f'25 px drifting tap: one position (the held touch-down), no move reaches Android {f}')
    f, r = frames_of(drift, 'TAP_PX=0\n')
    ys = [c[0][1] for c in f if c]
    check(max(ys) - min(ys) >= 15, f'TAP_PX=0: the drift is forwarded as before {ys}')
    # a slow drag leaves the zone: from then on Android follows the finger, the first frame out has both axes
    slow = [(0, [(0, 600, 800)])] + [(t, [(0, 600 + t // 10, 800 + t // 4)]) for t in range(10, 400, 10)] + [(410, [])]
    f, r = frames_of(slow)
    ys = [c[0][1] for c in f if c]
    check(f[-1] == () and len(ys) > 20 and ys[-1] == 800 + 390 // 4 and all(b > a for a, b in zip(ys[1:], ys[2:])),
          f'slow drag: out of the dead zone Android follows the finger ({len(ys)} positions, last {f[-2] if len(f) > 1 else None})')
    out = [c for c in f[1:] if c]
    if out:
        x, y = out[0][0]
        check(y - 800 > 28 and abs(x - (600 + (y - 800) * 4 // 10)) <= 1, f'slow drag: the first position out of the zone has both axes where the finger is ({x}, {y})')
    else: check(False, 'slow drag: no position out of the zone')
    # injected down / move / up (the emulator's test hook): moves are not lifted by the stuck watchdog
    r = run(new, shim, 'B', 'tap', inject=['down 500 800', 'move 520 800', 'move 560 800', 'up'])
    f = decode_mt(r['touch'])
    check(((560, 800),) in f and f[-1] == () and 'resync (watchdog)' not in r['log'], f'--inject down/move/up: the moves reach Android, no watchdog lift {f}')
    if '-k' not in sys.argv: subprocess.call(['rm', '-rf', r['dir']])


def tap_train_cases(new):
    """fix/input-display-1126 (KT6, 多看: a tap on a book did nothing and the next tap somewhere else opened the book;
    tap-to-turn jumped pages): a train of taps on a pt_mt panel (no BTN_TOUCH, pressure, 1072x1448) with jitter, in the
    middle, in the bottom / top edge strips and in quick succession. Every tap must reach Android as its own down + up
    at its own place, the up before the next tap's down, nothing left down at the end."""
    shim = sys.argv[2]
    print('== tap trains (fix/input-display-1126)')
    kt6 = ['--w', '1072', '--h', '1448']
    spots = [(300, 600), (800, 1400), (536, 1440), (200, 30), (900, 700), (100, 1380), (536, 724), (1000, 1420)]
    def train(gap, hold, jitter, gextra=''):
        fr, t = [], 0
        for i, (x, y) in enumerate(spots):
            fr.append((t, [(0, x, y)]))
            for k in range(1, hold // 12 + 1):
                fr.append((t + 12 * k, [(0, x + (jitter * k) // 3, min(1447, y + (jitter * k) // 4))]))
            fr.append((t + hold, []))
            t += hold + gap
        r = run(new, shim, 'B', 'tap', frames=fr, enc=EncoderPT(), extra=kt6, gextra=gextra, env_extra={'VT_PRES': '255', 'VT_NOBTN': '1', 'VT_SLOTS': '32', 'VT_MAXX': '1072', 'VT_MAXY': '1448'})
        f = decode_mt(r['touch'])
        slots, btn = android_state(r['touch'])
        if '-k' not in sys.argv: subprocess.call(['rm', '-rf', r['dir']])
        downs = [c for c in f if c]
        ok = len(downs) == len(spots) and all(f[2 * i + 1] == () for i in range(len(spots))) and not slots
        tol = jitter * (hold // 12) // 3 + 2      # the drift of the whole press (stays inside the tap dead zone)
        near = ok and all(abs(downs[i][0][0] - spots[i][0]) <= tol and abs(downs[i][0][1] - spots[i][1]) <= tol for i in range(len(spots)))
        return ok and near, f, r['acts']
    for gap, hold, jit, gx, what in [(150, 40, 0, '', 'clean 40 ms taps'), (150, 90, 6, '', '90 ms taps, 6 px drift'),
                                     (60, 30, 3, '', 'rapid taps 60 ms apart'), (150, 90, 6, 'G_TWO_TAP=0\nG_TWO_LONG=0\nG_TWO_BACK=0\nG_TWO_SLIDE=0\n', 'two-finger gestures off (zero-wait)'),
                                     (150, 200, 4, '', '200 ms presses')]:
        good, f, acts = train(gap, hold, jit, gx)
        check(good and not [a for a in acts if not a.startswith('hint')], f'pt_mt tap train, {what}: each tap down + up in place {f} {acts}')


KEY_PAGEUP, KEY_PAGEDOWN, KEY_VOLUMEDOWN, KEY_VOLUMEUP = 104, 109, 114, 115


def tapzone_cases(new):
    """tap zones (r33, feedback #414-#416): per app (--fg + G_TZ25_APPS / G_TZ33_APPS), a short still tap in the left /
    right 25 % / 33 % becomes a page key and never reaches Android; the middle, long presses, drags and two fingers go
    to Android as before; G_TZ_SWAP_APPS swaps, G_TZ_VOL_APPS sends volume keys; zones follow the rotation; the edge
    strips keep their gestures; PKTAP's own injected tap is not turned back into a key."""
    shim = sys.argv[2]
    print('== tap zones (G_TZ*_APPS)')
    d = tempfile.mkdtemp(prefix='vtz-')
    fg = os.path.join(d, 'fg'); open(fg, 'w').write('com.example.reader\n')
    fgx = ['--fg', fg]
    on33 = 'G_TZ33_APPS=com.other,com.example.reader\n'
    on25 = 'G_TZ25_APPS=com.example.reader\n'
    onfull = 'G_TZFULL_APPS=com.example.reader\n'
    tap = lambda x, y, ms=60: [(0, [(0, x, y)]), (ms // 2, [(0, x, y)]), (ms, [])]
    still = lambda x, y, ms: [(0, [(0, x, y)])] + [(t, [(0, x, y)]) for t in range(100, ms, 100)] + [(ms, [])]
    drift = [(0, [(0, 1150, 800)]), (20, [(0, 1158, 806)]), (40, [(0, 1166, 812)]), (60, [])]   # 16 px: still a tap
    swipe_r = [(t, [(0, x, y)]) for t, x, y in path(((1200, 800), (300, 820)), 300)] + [(320, [])]
    vsw_l = [(t, [(0, x, y)]) for t, x, y in path(((150, 1200), (160, 400)), 300)] + [(320, [])]
    two_r = [(0, [(0, 1150, 800)]), (20, [(0, 1150, 800), (1, 1000, 1000)]), (150, [])]
    pinch_r = [(t, [(0, 1100 - 30 * i, 800), (1, 1200, 820 + 30 * i)]) for i, t in enumerate(range(0, 220, 20))] + [(240, [])]
    edge_r = [(0, [(0, 1200, 1660)]), (40, [(0, 1200, 1660)]), (60, [])]
    back_r = [(t, [(0, x, y)]) for t, x, y in path(((1200, 1680), (1200, 1450)), 80, 4)] + [(100, [])]
    NONE = []
    cases = [   # (what, frames, gconf extra, extra args, keys, touch reaches Android)
        ('33%: right tap -> page down', tap(1150, 800), on33, [], [KEY_PAGEDOWN], False),
        ('33%: left tap -> page up', tap(150, 800), on33, [], [KEY_PAGEUP], False),
        ('33%: tap at 31 % of the width -> page up', tap(400, 800), on33, [], [KEY_PAGEUP], False),
        ('33%: middle tap -> Android', tap(636, 800), on33, [], NONE, True),
        ('33%: 16 px drifting tap -> still the key', drift, on33, [], [KEY_PAGEDOWN], False),
        ('33%: right long press (frames every 100 ms) -> Android', still(1150, 800, 700), on33, [], NONE, True),
        ('33%: right long press (no frames) -> Android', [(0, [(0, 1150, 800)]), (700, [])], on33, [], NONE, True),
        ('33%: swipe from the right zone -> Android', swipe_r, on33, [], NONE, True),
        ('33%: vertical drag in the left zone -> Android', vsw_l, on33, [], NONE, True),
        ('33%: two fingers from the right zone -> two-finger tap (clear)', two_r, on33, [], NONE, False),
        ('33%: bottom edge strip in the right zone -> Android (edge path)', edge_r, on33, [], NONE, True),
        ('33%: right side in the top 12 % (toolbar) -> Android', tap(1150, 190), on33, [], NONE, True),
        ('33%: right side in the bottom 10 % (toolbar) -> Android', tap(1150, 1540), on33, [], NONE, True),
        ('33%: right side just inside the band -> page down', tap(1150, 1500), on33, [], [KEY_PAGEDOWN], False),
        ('33%: bottom edge back from the right zone -> back', back_r, on33, [], [KEY_BACK], False),
        ('25%: tap at 31 % -> Android', tap(400, 800), on25, [], NONE, True),
        ('25%: tap at 20 % -> page up', tap(254, 800), on25, [], [KEY_PAGEUP], False),
        ('25%: right tap -> page down', tap(1000, 800), on25, [], [KEY_PAGEDOWN], False),
        ('swap: right tap -> page up', tap(1150, 800), on33 + 'G_TZ_SWAP_APPS=com.example.reader\n', [], [KEY_PAGEUP], False),
        ('swap: left tap -> page down', tap(150, 800), on33 + 'G_TZ_SWAP_APPS=com.example.reader\n', [], [KEY_PAGEDOWN], False),
        ('volume: right tap -> volume down', tap(1150, 800), on33 + 'G_TZ_VOL_APPS=com.example.reader\n', [], [KEY_VOLUMEDOWN], False),
        ('volume + swap: right tap -> volume up', tap(1150, 800), on33 + 'G_TZ_VOL_APPS=com.example.reader\nG_TZ_SWAP_APPS=com.example.reader\n', [], [KEY_VOLUMEUP], False),
        ('another app in front -> Android', tap(1150, 800), 'G_TZ33_APPS=com.other\n', [], NONE, True),
        ('a package that only starts the same -> Android', tap(1150, 800), 'G_TZ33_APPS=com.example.reade\n', [], NONE, True),
        ('no tap zone keys (default) -> Android', tap(1150, 800), '', [], NONE, True),
        ('bad list value ignored -> Android', tap(1150, 800), 'G_TZ33_APPS=com.example.reader;rm\n', [], NONE, True),
        ('gestures off (--flag) -> still the key', tap(1150, 800), on33, ['--flag', '/'], [KEY_PAGEDOWN], False),
        ('gestures off (--flag): middle tap -> Android', tap(636, 800), on33, ['--flag', '/'], NONE, True),
        # --rotate 90: logical x = panel y (logical 1696 x 1272): panel (636, 1600) is the user's right, (636, 100) the left,
        # panel (1150, 800) is in the middle of the landscape picture
        ('rotate 90: user right -> page down', tap(636, 1600), on33, ['--rotate', '90'], [KEY_PAGEDOWN], False),
        ('rotate 90: user left -> page up', tap(636, 100), on33, ['--rotate', '90'], [KEY_PAGEUP], False),
        ('rotate 90: panel right side = landscape middle -> Android', tap(1000, 800), on33, ['--rotate', '90'], NONE, True),
        ('rotate 180: panel right = user left -> page up', tap(1150, 800), on33, ['--rotate', '180'], [KEY_PAGEUP], False),
        # R55（#442）全屏：左边 15 %（1272 的 190 px）上一页，别处都是下一页；对调时窄边在右边；工具栏带、长按、滑动照常
        ('full: middle tap -> page down', tap(636, 800), onfull, [], [KEY_PAGEDOWN], False),
        ('full: right tap -> page down', tap(1150, 800), onfull, [], [KEY_PAGEDOWN], False),
        ('full: tap at 10 % -> page up', tap(127, 800), onfull, [], [KEY_PAGEUP], False),
        ('full: tap at 16 % -> page down', tap(210, 800), onfull, [], [KEY_PAGEDOWN], False),
        ('full: middle in the top 12 % (toolbar) -> Android', tap(636, 190), onfull, [], NONE, True),
        ('full: middle long press -> Android', still(636, 800, 700), onfull, [], NONE, True),
        ('full: horizontal swipe in the middle -> Android', [(t, [(0, x, y)]) for t, x, y in path(((900, 800), (300, 820)), 300)] + [(320, [])], onfull, [], NONE, True),
        ('full + swap: right 10 % -> page up', tap(1200, 800), onfull + 'G_TZ_SWAP_APPS=com.example.reader\n', [], [KEY_PAGEUP], False),
        ('full + swap: left 10 % -> page down', tap(127, 800), onfull + 'G_TZ_SWAP_APPS=com.example.reader\n', [], [KEY_PAGEDOWN], False),
        ('full + swap: middle -> page down', tap(636, 800), onfull + 'G_TZ_SWAP_APPS=com.example.reader\n', [], [KEY_PAGEDOWN], False),
        ('full + volume: middle -> volume down', tap(636, 800), onfull + 'G_TZ_VOL_APPS=com.example.reader\n', [], [KEY_VOLUMEDOWN], False),
        ('full wins over 33 %: tap at 31 % -> page down', tap(400, 800), onfull + on33, [], [KEY_PAGEDOWN], False),
        ('full for another app only -> Android', tap(636, 800), 'G_TZFULL_APPS=com.other\n', [], NONE, True),
        ('full, rotate 90: user left 10 % (panel y 120) -> page up', tap(636, 120), onfull, ['--rotate', '90'], [KEY_PAGEUP], False),
    ]
    for what, fr, gx, ex, keys, fwd in cases:
        r = run(new, shim, 'B', 'tap', frames=fr, gextra=gx, extra=fgx + ex)
        f = decode_mt(r['touch'])
        slots, btn = android_state(r['touch'])
        ok = r['keys'] == keys and not slots and not [a for a in r['acts'] if not a.startswith('hint') and a != 'clear']
        if fwd is True: ok = ok and len(f) >= 2 and f[-1] == () and any(f)
        else: ok = ok and all(c == () for c in f)
        if 'two fingers' in what: ok = ok and r['acts'] == ['clear']
        check(ok, f'{what}: keys {r["keys"]} actions {r["acts"]} Android {f[:3]}{"..." if len(f) > 3 else ""}')
        if '-k' not in sys.argv: subprocess.call(['rm', '-rf', r['dir']])
    # the launcher's / MiniStub's own window over the app (<dir of --fg>/home/tzoff): off; a stale marker does not count
    os.makedirs(os.path.join(d, 'home'))
    mk = os.path.join(d, 'home', 'tzoff'); open(mk, 'w').write('1\n')
    for what, age, keys in [('panel open (tzoff marker)', 0, []), ('tzoff marker 2 h old (leftover)', 7200, [KEY_PAGEDOWN])]:
        t = time.time() - age; os.utime(mk, (t, t))
        r = run(new, shim, 'B', 'tap', frames=tap(1150, 800), gextra=on33, extra=fgx)
        f = decode_mt(r['touch'])
        check(r['keys'] == keys and (bool(f) != bool(keys)), f'{what}: keys {r["keys"]} Android {f}')
        if '-k' not in sys.argv: subprocess.call(['rm', '-rf', r['dir']])
    os.remove(mk)
    # Mini: nobody writes --fg (empty file): "-" in the list means that
    open(fg, 'w').write('')
    for what, gx, keys in [('empty --fg, "-" listed (Mini)', 'G_TZ33_APPS=-,com.tencent.weread.eink\nG_TZ_VOL_APPS=-\n', [KEY_VOLUMEDOWN]),
                           ('empty --fg, "-" not listed', 'G_TZ33_APPS=com.tencent.weread.eink\n', [])]:
        r = run(new, shim, 'B', 'tap', frames=tap(1150, 800), gextra=gx, extra=fgx)
        f = decode_mt(r['touch'])
        check(r['keys'] == keys and (bool(f) != bool(keys)), f'{what}: keys {r["keys"]} Android {f}')
        if '-k' not in sys.argv: subprocess.call(['rm', '-rf', r['dir']])
    open(fg, 'w').write('com.example.reader\n')
    # a long press in a zone reaches Android after G_TZ_MS (350), not later
    r = run(new, shim, 'B', 'tap', frames=[(0, [(0, 1150, 800)]), (700, [])], gextra=on33, extra=fgx)
    downs = [e for e in r['touch'] if e[2] == EV_ABS and e[3] in (PX, TID)]
    lat = (downs[0][0] + downs[0][1] / 1e6 - r['sent'][0][0]) * 1000 if downs else -1
    check(330 <= lat <= 420, f'long press in the zone: touch-down reaches Android after {lat:.0f} ms (G_TZ_MS 350)')
    if '-k' not in sys.argv: subprocess.call(['rm', '-rf', r['dir']])
    r = run(new, shim, 'B', 'tap', frames=[(0, [(0, 1150, 800)]), (700, [])], gextra=on33 + 'G_TZ_MS=200\n', extra=fgx)
    downs = [e for e in r['touch'] if e[2] == EV_ABS and e[3] in (PX, TID)]
    lat = (downs[0][0] + downs[0][1] / 1e6 - r['sent'][0][0]) * 1000 if downs else -1
    check(180 <= lat <= 270, f'G_TZ_MS=200: touch-down reaches Android after {lat:.0f} ms')
    if '-k' not in sys.argv: subprocess.call(['rm', '-rf', r['dir']])
    # PKTAP (G_TAP_APPS) in the same app: the page key's injected tap at 88 % reaches the app, it is not a key again
    r = run(new, shim, 'B', 'tap', inject=['pagekey 1'], gextra=on33 + 'G_TAP_APPS=com.example.reader\n', extra=fgx)
    f = decode_mt(r['touch'])
    check(r['keys'] == [] and len(f) >= 2 and f[-1] == () and any(f), f'PKTAP + tap zones: the injected tap reaches the app {f} keys {r["keys"]}')
    if '-k' not in sys.argv: subprocess.call(['rm', '-rf', r['dir']])
    # the --inject test hook goes through the zones like a finger
    r = run(new, shim, 'B', 'tap', inject=['tap 1150 800', 'tap 150 800', 'tap 636 800'], gextra=on33, extra=fgx)
    f = decode_mt(r['touch'])
    check(r['keys'] == [KEY_PAGEDOWN, KEY_PAGEUP] and [c for c in f if c] == [((636, 800),)], f'--inject taps: right, left -> keys, middle -> Android {r["keys"]} {f}')
    if '-k' not in sys.argv: subprocess.call(['rm', '-rf', r['dir']])
    subprocess.call(['rm', '-rf', d])


def taplog_read(d):
    """input-taps.txt next to the log -> (size, [dict per record, by seq])"""
    fn = os.path.join(d, 'input-taps.txt')
    if not os.path.exists(fn): return -1, []
    raw = open(fn, 'rb').read()
    recs = []
    for ln in raw.decode().split('\n')[1:]:
        f = ln.split()
        if not f or not f[0].isdigit(): continue
        r = {'seq': int(f[0])}
        for kv in f[2:]:
            k, _, v = kv.partition('=')
            r[k] = v
        recs.append(r)
    return len(raw), sorted(recs, key=lambda r: r['seq'])


def taplog_cases(new):
    """S19（#440）点按记录：每次触摸抬手后在 log 旁边的 input-taps.txt 里写一行定长记录（环形 64 行）：按下 / 抬起、位移、
    时长、几何类别、veradroid-input 自己做了什么、Android 看到的位移、压力和标记"""
    shim = sys.argv[2]
    print('== tap log (input-taps.txt, S19)')
    d = tempfile.mkdtemp(prefix='vtl-')
    fg = os.path.join(d, 'fg'); open(fg, 'w').write('com.example.reader\n')
    tap = lambda t, x, y: [(t, [(0, x, y)]), (t + 30, [(0, x, y)]), (t + 60, [])]
    fr = tap(0, 1150, 800) + tap(400, 636, 800) \
        + [(800 + t, [(0, x, y)]) for t, x, y in path(((900, 800), (200, 820)), 300)] + [(1120, [])] \
        + [(1500, [(0, 500, 900)]), (2000, [(0, 503, 902)]), (2400, [])]
    r = run(new, shim, 'B', 'tap', frames=fr, gextra='G_TZ33_APPS=com.example.reader\n', extra=['--fg', fg])
    size, recs = taplog_read(r['dir'])
    check(size == 65 * 224, f'file is 65 x 224 bytes ({size})')
    want = [('tap-R', 'tz-next:109', '-'), ('tap-mid', '-', '+0,+0'), ('swipe-L', '-', None), ('long', '-', None)]
    got = [(x.get('cls'), x.get('act'), x.get('a')) for x in recs]
    ok = len(got) == 4 and all(g[0] == w[0] and g[1] == w[1] and (w[2] is None or g[2] == w[2]) for g, w in zip(got, want))
    # 滑动：Android 从提前放行（PASS_PX）的那一点开始看到，往左走了五六百 px；起点在 33 % 区里，移动后交给 Android（tzpass）
    ok = ok and int(got[2][2].split(',')[0]) < -500 and 'tzpass' in recs[2]['fl'].split(',') and 'dz' in recs[1]['fl'].split(',')
    check(ok, f'four touches: class / action / what Android saw {got}')
    if len(recs) == 4:
        check(recs[0]['d'] == '1150,800' and recs[0]['u'] == '1150,800' and recs[2]['dx'] == '-700' and recs[2]['max'] == '700',
              f'positions: {recs[0]["d"]} {recs[0]["u"]} swipe dx {recs[2]["dx"]} max {recs[2]["max"]}')
        check(400 <= int(recs[3]['t']) <= 1100 and recs[3]['a'] != '-', f'long press: {recs[3]["t"]} ms, Android saw it ({recs[3]["a"]})')
        check('tzpass' not in recs[0]['fl'] and recs[0]['p'] == '-', f'tap zone key: flags {recs[0]["fl"]}, no pressure axis -> p=-')
    if '-k' not in sys.argv: subprocess.call(['rm', '-rf', r['dir']])
    # 环形：70 次点按，留最后 64 次（序号 7..70），文件大小不变
    fr = []
    for i in range(70): fr += tap(i * 90, 600 + (i % 5) * 10, 800)
    r = run(new, shim, 'B', 'tap', frames=fr)
    size, recs = taplog_read(r['dir'])
    seqs = [x['seq'] for x in recs]
    check(size == 65 * 224 and seqs == list(range(7, 71)), f'70 taps: the last 64 kept (seq {seqs[:1]}..{seqs[-1:]}, {len(seqs)}), size {size}')
    if '-k' not in sys.argv: subprocess.call(['rm', '-rf', r['dir']])
    # 面板有压力轴：中途报压力 0（Android 当悬停 = 提前抬手）记成 p=…/1 和 hov1；新触点不带压力 -> pf1
    B = lambda *ev: ('raw', [(EV_ABS, c, v) for c, v in ev] + [(EV_SYN, SYN_REPORT, 0)])
    fr = [(0, B((SLOT, 0), (TID, 7), (PX, 700), (PY, 900), (PRES, 50))), (100, B((PX, 702), (PRES, 0))), (150, B((PRES, 60))), (200, B((TID, -1))),
          (400, B((TID, 8), (PX, 300), (PY, 900))), (440, B((TID, -1)))]
    r = run(new, shim, 'B', 'tap', {'VT_PRES': '255'}, frames=fr)
    size, recs = taplog_read(r['dir'])
    got = [(x.get('p'), x.get('fl')) for x in recs]
    check(len(recs) == 2 and recs[0]['p'] == '0-60/1' and 'hov1' in recs[0]['fl'].split(',') and recs[1]['p'] == '-' and 'pf1' in recs[1]['fl'].split(','),
          f'pressure 0 inside a touch -> p=0-60/1 hov1; a contact without pressure -> pf1 {got}')
    if '-k' not in sys.argv: subprocess.call(['rm', '-rf', r['dir']])
    subprocess.call(['rm', '-rf', d])


THIRDS = [   # (scenario, gconf extra, extra args, actions, keys, touch reaches Android)
    ('eb_left', '', [], ['eb appopt'], [], False),
    ('eb_mid', '', [], ['eb home'], [], False),
    ('eb_right', '', [], ['hint back'], [KEY_BACK], False),
    ('eb_left_slow', '', [], ['eb appopt'], [], 'cancel'),
    ('eb_hold', '', [], ['eb switch'], [], False),
    ('eb_hold_left', '', [], ['eb switch'], [], False),
    ('eb_hold_short', '', [], ['eb home'], [], False),
    ('eb_drag', '', [], ['eb home'], [], 'cancel'),
    ('eb_tap', '', [], [], [], True),
    # custom actions; a hold of "none" fires at once; a third and the hold both none: not a gesture there
    ('eb_mid', 'G_EB_M=panel\nG_EB_HOLD=none\n', [], ['eb panel'], [], False),
    ('eb_hold', 'G_EB_HOLD=kindle\nG_EB_HOLD_MS=600\n', [], ['eb kindle'], [], False),
    ('eb_left', 'G_EB_L=none\nG_EB_HOLD=none\n', [], [], [], True),
    ('eb_right', 'G_EB_R=none\n', [], [], [], False),          # swallowed (the hold could still come), nothing fired
    ('eb_left', 'G_EB_L=rm;x\n', [], ['eb appopt'], [], False),  # not a plain name: the default stays
    # thirds off / the bottom edge off / gestures off (--flag): as before
    ('eb_left', 'G_EDGE_THIRDS=0\n', [], ['hint back'], [KEY_BACK], False),
    ('eb_mid', 'G_EDGE_BACK=0\n', [], [], [], True),
    ('eb_hold', '', ['--flag', '/'], ['hint back'], [KEY_BACK], False),
]


def thirds_cases(new):
    shim = sys.argv[2]
    print('== bottom edge in thirds (G_EDGE_THIRDS)')
    for proto in ['B', 'A', 'ST']:
        for name, gx, extra, acts, keys, fwd in THIRDS:
            r = run(new, shim, proto, name, extra=extra, gextra='G_EDGE_THIRDS=1\n' + gx)
            label = f'{proto} {name} [{gx.strip().replace(chr(10), " ") or "defaults"}{" " + " ".join(extra) if extra else ""}]'
            check(r['acts'] == acts and r['keys'] == keys, f'{label}: actions {r["acts"]} keys {r["keys"]}')
            frames = decode_mt(r['touch'])
            if fwd is True: check(frames and frames[-1] == () and len(frames) >= 2, f'{label}: Android got the touch ({len(frames)} frames)')
            elif fwd is False: check(all(f == () for f in frames), f'{label}: nothing reached Android ({len(frames)} frames)')
            else: check(frames[-1:] == [()] and len(frames) >= 2, f'{label}: Android got the touch and then its cancel')
            if name in ('eb_hold', 'eb_hold_left') and not gx and not extra:
                lg = open(os.path.join(r['dir'], 'log')).read()
                fired = [int(l[1:l.index(']')]) for l in lg.splitlines() if 'edge thirds: hold' in l]
                check(len(fired) == 1, f'{label}: hold fired once ({len(fired)})')
                if name == 'eb_hold_left' and fired:   # vinput logs CLOCK_MONOTONIC ms, the same clock as time.monotonic()
                    stop, lift = r['sent'][-2][0] * 1000, r['sent'][-1][0] * 1000
                    check(stop + 450 <= fired[0] <= min(lift, stop + 650),
                          f'{label}: hold fired {fired[0] - stop:.0f} ms after the finger stopped, {lift - fired[0]:.0f} ms before the lift')
            if '-k' not in sys.argv: subprocess.call(['rm', '-rf', r['dir']])
    # scroll hint: an armed bottom-edge swipe never leaves the bridge in scroll mode
    d = tempfile.mkdtemp(prefix='vb-')
    ef = os.path.join(d, 'epd.fifo'); os.mkfifo(ef)
    fd = os.open(ef, os.O_RDWR); os.set_blocking(fd, False)
    r = run(new, shim, 'B', 'eb_left_slow', extra=['--epd-fifo', ef], gextra='G_EDGE_THIRDS=1\n')
    try: buf = os.read(fd, 65536).decode()
    except BlockingIOError: buf = ''
    sc = [l for l in buf.split('\n') if l.startswith('SCROLL')]
    check(sc in ([], ['SCROLL 1', 'SCROLL 0']), f'thirds slow swipe: scroll hints balanced ({sc})')
    os.close(fd)
    if '-k' not in sys.argv: subprocess.call(['rm', '-rf', r['dir'], d])


def boost_scroll_cases(new):
    """touch boost (--cpufreq, BOOST_MS) and scroll hints (SCROLL 1 / SCROLL 0 on --epd-fifo, SCROLL_PX)"""
    import threading
    shim = sys.argv[2]
    print('== touch boost and scroll hints')
    def one(name, gextra='', proto='B'):
        d = tempfile.mkdtemp(prefix='vb-')
        open(os.path.join(d, 'scaling_min_freq'), 'w').write('600000\n')
        open(os.path.join(d, 'scaling_max_freq'), 'w').write('2000000\n')
        ef = os.path.join(d, 'epd.fifo'); os.mkfifo(ef)
        lines, seen, stop = [], set(), [False]
        def reader():
            fd = os.open(ef, os.O_RDWR)            # keeps a writer so reads never see EOF
            os.set_blocking(fd, False)
            buf = b''
            while not stop[0]:
                try: buf += os.read(fd, 4096)
                except BlockingIOError: pass
                v = open(os.path.join(d, 'scaling_min_freq')).read().strip()
                seen.add(v)
                time.sleep(0.003)
            try: buf += os.read(fd, 4096)
            except BlockingIOError: pass
            lines.extend(l for l in buf.decode().split('\n') if l)
        th = threading.Thread(target=reader); th.start()
        time.sleep(0.05)
        r = run(new, shim, proto, name, extra=['--cpufreq', d, '--epd-fifo', ef], gextra=gextra)
        time.sleep(0.3)
        stop[0] = True; th.join()
        final = open(os.path.join(d, 'scaling_min_freq')).read().strip()
        if '-k' not in sys.argv: subprocess.call(['rm', '-rf', r['dir'], d])
        return seen, final, [l for l in lines if l.startswith('SCROLL')]
    seen, final, sc = one('tap')
    check('2000000' in seen and final == '600000', f'tap: min freq raised to the max while touched, back after ({sorted(seen)} -> {final})')
    check(sc == [], f'tap: no scroll hint ({sc})')
    seen, final, sc = one('swipe')
    check('2000000' in seen and final == '600000', f'swipe: boosted and restored ({sorted(seen)} -> {final})')
    check(sc == ['SCROLL 1', 'SCROLL 0'], f'swipe: SCROLL 1 then SCROLL 0 ({sc})')
    seen, final, sc = one('vswipe', proto='A')
    check(sc == ['SCROLL 1', 'SCROLL 0'], f'vertical swipe, protocol A: SCROLL 1 then SCROLL 0 ({sc})')
    seen, final, sc = one('edge_back')
    check(sc == [], f'edge back gesture: no scroll hint ({sc})')
    seen, final, sc = one('two_back')
    check(sc == [], f'two-finger gesture: no scroll hint ({sc})')
    seen, final, sc = one('swipe', 'BOOST_MS=0\nSCROLL_PX=0\n')
    check(seen == {'600000'} and final == '600000' and sc == [], f'BOOST_MS=0 SCROLL_PX=0: nothing touched ({sorted(seen)}, {sc})')
    seen, final, sc = one('tap', 'BOOST_KHZ=1000000\n')
    check('1000000' in seen and '2000000' not in seen and final == '600000', f'BOOST_KHZ=1000000: that frequency ({sorted(seen)} -> {final})')


def stuck_frames(seed):
    """random multi-finger stream: edge swipes (top / bottom), taps, drags, holds, overlapping, in any free slot 0..3"""
    import random
    rng = random.Random(seed)
    touches = []; t = 0
    for _ in range(rng.randint(2, 5)):
        kind = rng.choice(['top', 'top', 'bottom', 'tap', 'drag', 'hold'])
        start = t + rng.randint(0, 120)
        if kind == 'top': x, y = rng.randint(100, 1100), rng.randint(5, 100); dx, dy = rng.randint(-40, 40), rng.randint(60, 300); dur = rng.randint(40, 300)
        elif kind == 'bottom': x, y = rng.randint(100, 1100), rng.randint(1600, 1690); dx, dy = rng.randint(-40, 40), -rng.randint(60, 300); dur = rng.randint(40, 300)
        elif kind == 'tap': x, y = rng.randint(200, 1000), rng.randint(300, 1400); dx = dy = 0; dur = rng.randint(20, 150)
        elif kind == 'drag': x, y = rng.randint(200, 1000), rng.randint(300, 1400); dx, dy = rng.randint(-400, 400), rng.randint(-400, 400); dur = rng.randint(80, 400)
        else: x, y = rng.randint(200, 1000), rng.randint(300, 1400); dx = dy = 0; dur = rng.randint(200, 600)
        touches.append((start, start + dur, x, y, dx, dy))
        t = start + rng.choice([0, 10, 30, 50, 80, dur, dur + 50])
    end = max(e for _, e, *_ in touches)
    frames = []; slot_of = {}
    for tm in range(0, end + 25, 12):
        fingers = []
        for i, (s, e, x, y, dx, dy) in enumerate(touches):
            if s <= tm < e:
                if i not in slot_of:
                    used = {slot_of[j] for j in slot_of if touches[j][0] <= tm < touches[j][1]}
                    free = [k for k in range(4) if k not in used]
                    if not free: continue
                    slot_of[i] = rng.choice(free) if rng.random() < 0.5 else free[0]
                f = (tm - s) / max(1, e - s)
                fingers.append((slot_of[i], int(x + dx * f), int(y + dy * f)))
        frames.append((tm, fingers))
    frames.append((end + 40, []))
    return frames


def stuck_cases(new):
    shim = sys.argv[2]
    print('== stuck contacts')
    pool = ThreadPoolExecutor(4)
    PT = {'VT_NOBTN': '1', 'VT_SLOTS': '32'}
    def done(r):
        if '-k' not in sys.argv: subprocess.call(['rm', '-rf', r['dir']])
    # the KT5 diag: a two-finger tap (slots 0 + 1, swallowed: the panel's slot pointer ends on 1, Android's stays on 0),
    # then an edge swipe from the top in slot 1 (pt_mt hands out touch ids, not always the lowest free slot) that is
    # held, handed to Android (EDGE_FWD) and then taken back for the panel, then an ordinary tap. Before the fix the
    # swipe's contact went to Android's slot 0, the cancel lifted slot 1, slot 0 stayed down for good and the tap (slot 1
    # again) became the second pointer of a gesture that never ended; input.log showed the diag's signature, "btn_touch:
    # panel left it out on a new contact" right before "action panel".
    seq = ([(0, [(0, 400, 800), (1, 800, 800)]), (60, [(0, 401, 800), (1, 800, 801)]), (100, [(1, 800, 801)]), (120, [])] +
           [(300 + t, [(1, x, y)]) for t, x, y in path(((215, 30), (215, 330)), 400, 20)] + [(720, [])] +
           [(1000, [(1, 672, 924)]), (1080, [(1, 672, 924)]), (1100, [])])
    for nobtn in (True, False):
        r = run(new, shim, 'B', 'stuck_panel', PT if nobtn else {'VT_SLOTS': '32'}, frames=seq, enc=EncoderPT(nobtn))
        before = [e for e in r['touch'] if e[0] + e[1] / 1e6 < r['sent'][0][0] + 0.95]
        st, btn = android_state(before)
        tag = 'no BTN_TOUCH' if nobtn else 'BTN_TOUCH'
        check(r['acts'] == ['clear', 'panel'], f'swallowed slot change, then edge swipe -> panel ({tag}): actions {r["acts"]}')
        check(st == {} and btn == 0, f'... Android has no contact left after the panel opened ({st}, BTN_TOUCH {btn})')
        st, btn = android_state(r['touch'])
        check(st == {} and btn == 0, f'... nor at the end ({st}, BTN_TOUCH {btn})')
        mc = max_contacts(r['touch'], r['sent'][0][0] + 0.95)
        check(mc == 1, f'... the tap after it is a one-finger tap ({mc} contact(s) down in Android)')
        done(r)
    # a tracking id that changes without a lift while Android has the contact (a lost lift, or a slot reused in one frame)
    raw = [(0, ('raw', [(EV_ABS, SLOT, 0), (EV_ABS, TID, 10), (EV_ABS, PX, 500), (EV_ABS, PY, 800), (EV_SYN, SYN_REPORT, 0)])),
           (100, ('raw', [(EV_ABS, PX, 520), (EV_SYN, SYN_REPORT, 0)])),
           (200, ('raw', [(EV_ABS, TID, 11), (EV_ABS, PX, 900), (EV_ABS, PY, 300), (EV_SYN, SYN_REPORT, 0)])),
           (300, ('raw', [(EV_ABS, PX, 905), (EV_SYN, SYN_REPORT, 0)])),
           (400, ('raw', [(EV_ABS, TID, -1), (EV_SYN, SYN_REPORT, 0)]))]
    r = run(new, shim, 'B', 'tidchg', PT, frames=raw)
    fr = decode_mt(r['touch']); st, btn = android_state(r['touch'])
    check(() in fr[1:-1] and ((900, 300),) in fr and st == {}, f'tracking id change without a lift: Android got a lift, then the new contact {fr}')
    check('without a lift' in r['log'], 'tracking id change: logged')
    done(r)
    # watchdog: the finger is down (Android has it), then the kernel has no contact in that slot but the lift never
    # arrives (no more events): after --stuck-ms the contact is lifted, here and in Android
    d = tempfile.mkdtemp(prefix='vs-'); mt = os.path.join(d, 'mtstate')
    down = [(0, [(0, 500, 800)]), (100, [(0, 540, 800)])]   # 40 px: out of the tap dead zone (TAP_PX), Android gets the move
    r = run(new, shim, 'B', 'wd', dict(PT, VT_MTSTATE=mt), frames=down + [(150, ('file', mt, '')), (900, [])],
            extra=['--stuck-ms', '300'], enc=EncoderPT())
    st, btn = android_state(r['touch'])
    lift = [e for e in r['touch'] if e[2] == EV_ABS and e[3] == TID and e[4] < 0]
    t_lift = lift[0][0] + lift[0][1] / 1e6 - r['sent'][0][0] if lift else None
    check(st == {} and t_lift is not None and 0.35 < t_lift < 0.85 and 'resync (watchdog)' in r['log'],
          f'watchdog: a lift the kernel has but never sent is done after --stuck-ms (at {t_lift and round(t_lift * 1000)} ms)')
    done(r)
    # ... but a finger resting still (no events; the kernel still has it, or there is no kernel slot state) stays down
    for env, what in ((dict(PT, VT_MTSTATE=os.path.join(d, 'none')), 'kernel has it'), (PT, 'no EVIOCGMTSLOTS')):
        r = run(new, shim, 'B', 'wd2', env, frames=down + [(1000, [])], extra=['--stuck-ms', '300'], enc=EncoderPT())
        fr = decode_mt(r['touch'])
        check(fr == [((500, 800),), ((540, 800),), ()] and 'resync (watchdog)' not in r['log'] and 'release:' not in r['log'],
              f'watchdog: a finger resting still 0.9 s stays down ({what}) {fr}')
        done(r)
    subprocess.call(['rm', '-rf', d])
    # the host's "reset" (freeze / thaw): Android gets the finger lifted, the rest of that touch goes nowhere, the next works
    r = run(new, shim, 'B', 'reset', PT, inject=['down 500 800', 'reset freeze', 'up', 'tap 600 900'])
    fr = decode_mt(r['touch']); st, btn = android_state(r['touch'])
    check(fr == [((500, 800),), (), ((600, 900),), ()] and st == {} and 'reset (freeze)' in r['log'], f'reset: lifted in Android, the next tap normal {fr}')
    done(r)
    # pt_mt has 32 slots: a contact in slot 20 is seen by the gestures (slots >= 16 used to be ignored)
    hi = [(0, [(20, 400, 800), (21, 800, 800)]), (80, [(20, 401, 800), (21, 800, 801)]), (150, [])]
    r = run(new, shim, 'B', 'hi', PT, frames=hi, enc=EncoderPT())
    check(r['acts'] == ['clear'] and all(f == () for f in decode_mt(r['touch'])), f'two-finger tap in slots 20 + 21: {r["acts"]}')
    done(r)
    # every gesture / pass-through case on a pt_mt-like panel: same actions and contacts, nothing left down
    names = ONE + TWO + PINCH
    for name, r in zip(names, pool.map(lambda n: run(new, shim, 'B', n, PT, enc=EncoderPT()), names)):
        acts, keys, fwd = EXPECT[name]
        st, btn = android_state(r['touch'])
        ok = r['acts'] == acts and r['keys'] == keys and st == {} and btn == 0
        if fwd is True:
            want = []
            for _, fingers in r['sent']:
                f = tuple(sorted((x, y) for _, x, y in fingers))
                if not want or want[-1] != f: want.append(f)
            hl = (60 if name.startswith('edge') or 'strip' in name else WINDOW) + 25
            ok = ok and held_suffix(decode_mt(r['touch']), want, r['sent'], hl)
        check(ok, f'pt_mt {name}: actions {r["acts"]}, Android left with {st} BTN_TOUCH {btn}')
        done(r)
    # random multi-finger streams (seeds 119, 1201, 1380, 5106, 5234 left a contact down before the fix)
    seeds = [119, 1201, 1380, 5106, 5234] + list(range(7000, 7020))
    bad = []
    jobs = [(sd, nobtn, stuck_frames(sd)) for sd in seeds for nobtn in (True, False)]
    for (sd, nobtn, _), r in zip(jobs, pool.map(lambda j: run(new, shim, 'B', 'rand', PT if j[1] else {'VT_SLOTS': '32'}, frames=j[2], enc=EncoderPT(j[1])), jobs)):
        st, btn = android_state(r['touch'])
        if st or btn: bad.append((sd, nobtn, st, btn, r['acts']))
        done(r)
    check(not bad, f'{len(seeds) * 2} random multi-finger streams: Android never left with a contact down {bad}')


fails = 0
def check(cond, msg):
    global fails
    print(('  ok   ' if cond else '  FAIL ') + msg)
    if not cond: fails += 1


def run_parts(groups):
    d = tempfile.mkdtemp(prefix='vtp-')
    parts = [f'{p}:{i}:{n}' for p, n in (('B', 5), ('A', 3), ('AID', 3), ('ST', 1)) for i in range(n)] + groups
    ps = []
    for k, p in enumerate(parts):
        out = open(f'{d}/{k}.out', 'w')
        ps.append((p, subprocess.Popen([sys.executable] + sys.argv + ['--part', p, '--frames', f'{d}/{k}.json'], stdout=out, stderr=subprocess.STDOUT)))
    ref, bad = {}, 0
    for k, (p, q) in enumerate(ps):
        rc = q.wait(); txt = open(f'{d}/{k}.out').read(); print(f'---- {p} (rc {rc})\n{txt}', end='')
        bad += rc != 0
        if ':' in p and os.path.exists(f'{d}/{k}.json'): ref.setdefault(p.split(':')[0], {}).update(json.load(open(f'{d}/{k}.json')))
    for proto in ('A', 'AID', 'ST'):
        for name, fr in sorted(ref.get(proto, {}).items()):
            if name in ref.get('B', {}): check(fr == ref['B'][name], f'{proto} {name}: same as protocol B')
    subprocess.call(['rm', '-rf', d])
    bad += fails
    print('FAILED: %d' % bad if bad else 'all passed')
    return 1 if bad else 0


def main():
    new, shim = sys.argv[1], sys.argv[2]
    base = sys.argv[sys.argv.index('--base') + 1] if '--base' in sys.argv else None
    if os.environ.get('VT_ONLY') == 'taps':
        tap_train_cases(new)
        print('FAILED: %d' % fails if fails else 'all passed'); sys.exit(1 if fails else 0)
    if os.environ.get('VT_ONLY') == 'tz':            # VT_ONLY=tz sh tests/vinput-test.sh: just the tap zone cases (and the tap log)
        tapzone_cases(new)
        taplog_cases(new)
        print('FAILED: %d' % fails if fails else 'all passed'); sys.exit(1 if fails else 0)
    if os.environ.get('VT_ONLY') == 'held':          # VT_ONLY=held sh tests/vinput-test.sh: just the held-frames / dead zone cases
        held_compact_cases(new)
        print('FAILED: %d' % fails if fails else 'all passed'); sys.exit(1 if fails else 0)
    # 手势是按真实时间放的，一个个跑要 4 分钟多：拆成几份同时跑（--part 份名），不同协议之间的比对由父进程最后做
    groups = {'stuck': stuck_cases, 'pressure': pressure_cases, 'early': early_release_cases, 'compact': held_compact_cases, 'train': tap_train_cases,
              'boost': boost_scroll_cases, 'thirds': thirds_cases, 'tapzone': tapzone_cases, 'taplog': taplog_cases}
    if '--part' not in sys.argv: sys.exit(run_parts(list(groups)))
    part = sys.argv[sys.argv.index('--part') + 1]
    if part in groups:
        groups[part](new)
        print('FAILED: %d' % fails if fails else 'all passed'); sys.exit(1 if fails else 0)
    ref = {}
    proto, shard, shards = part.split(':')
    for proto in [proto]:
        print(f'== source protocol {proto} ({int(shard) + 1}/{shards})')
        for name in (ONE + (TWO + PINCH if proto != 'ST' else []))[int(shard)::int(shards)]:
            r = run(new, shim, proto, name)
            acts, keys, fwd = EXPECT[name]
            check(r['acts'] == acts and r['keys'] == keys, f'{name}: actions {r["acts"]} keys {r["keys"]}')
            frames = decode_mt(r['touch'])
            if fwd is True:
                # the contacts Android sees: one finger, following the same path as the source (positions per frame)
                want = []
                for _, fingers in r['sent']:
                    f = tuple(sorted((x, y) for _, x, y in fingers))
                    if not want or want[-1] != f: want.append(f)
                hl = (60 if name.startswith('edge') or 'strip' in name else WINDOW) + 25
                check(held_suffix(frames, want, r['sent'], hl), f'{name}: virtual touch screen got the same contacts, the hold as one touch-down ({len(frames)} of {len(want)} frames)')
                downs = [e for e in r['touch'] if e[2] == EV_ABS and e[3] in (PX, TID)]
                if downs:
                    lat = (downs[0][0] + downs[0][1] / 1e6 - r['sent'][0][0]) * 1000
                    lim = (60 if name.startswith('edge') or 'strip' in name else WINDOW) + 25
                    check(lat <= lim, f'{name}: touch-down forwarded after {lat:.0f} ms (limit {lim})')
                if name in PINCH:          # each finger stays in its own slot: per slot x only ever moves one way
                    xs, cur = {}, 0
                    for e in r['touch']:
                        if e[2] == EV_ABS and e[3] == SLOT: cur = e[4]
                        if e[2] == EV_ABS and e[3] == PX: xs.setdefault(cur, []).append(e[4])
                    mono = all(v == sorted(v) or v == sorted(v, reverse=True) for v in xs.values())
                    check(len(xs) == 2 and mono, f'{name}: each finger kept its slot {xs}')
                ref[name] = repr(frames)
            elif fwd is False:
                check(all(f == () for f in frames), f'{name}: nothing reached Android ({len(frames)} frames)')
            else:
                check(frames[-1:] == [()], f'{name}: Android got the touch and then its cancel')
            if proto == 'B' and base and name in CHANGED:
                o = run(base, shim, proto, name)
                check(o['acts'] == (['clear'] if name == 'diag_shot' else []) and o['keys'] == [], f'{name}: the old binary did not do this ({o["acts"]}) -- the intended change')
            elif proto == 'B' and base:
                o = run(base, shim, proto, name)
                # 'hint ...' actions (the on-screen gesture hint) came after the base binary on purpose: not compared
                nohint = lambda a: [x for x in a if not x.startswith('hint ')]
                same_ka = o['keys'] == r['keys'] and nohint(o['acts']) == nohint(r['acts'])
                raw = [e[2:] for e in o['touch']] == [e[2:] for e in r['touch']]
                # fix/vinput-stuck names the slot in every frame and lifts by what Android was told: the raw stream can carry
                # extra / fewer ABS_MT_SLOT writes than the old binary while Android sees the same contacts frame by frame
                of, nf = decode_mt(o['touch']), decode_mt(r['touch'])
                # Wave 49 (b8957c4b): when a gesture takes over after events were forwarded, the contacts are moved off-screen (-200, -200) before the
                # lift so Android does not see an in-place tap / pull-down: that extra frame is intended, everything else must match the old binary
                nf = [f for f in nf if not any(c == (-200, -200) for c in f)] if fwd in (True, 'cancel') else nf
                compact = fwd in (True, 'cancel') and nf[-1:] == of[-1:] and len(nf) < len(of) and all(f in of for f in nf)   # the hold as one touch-down + the tap dead zone
                check(same_ka and (raw or of == nf or compact),
                      f'{name}: same as the old binary ({"event for event" if raw else "same contacts per frame"}, {len(r["touch"])} touch events)')
            if '-k' not in sys.argv:
                subprocess.call(['rm', '-rf', r['dir']])
    if '--frames' in sys.argv: json.dump(ref, open(sys.argv[sys.argv.index('--frames') + 1], 'w'))
    print('FAILED: %d' % fails if fails else 'all passed')
    sys.exit(1 if fails else 0)


main()
