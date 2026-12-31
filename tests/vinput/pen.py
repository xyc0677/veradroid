#!/usr/bin/env python3
"""Pen-as-finger test of veradroid-input (--pen, G_PEN in --gconf; driven by tests/vinput-test.sh).

A wacom-like pen FIFO (fakeevdev.so VT_PEN) next to a protocol-B touch FIFO. Checks:
  - G_PEN=1: a pen stroke reaches the virtual touch screen as one contact at the scaled position, the pen is grabbed;
  - G_PEN=0 (and no G_PEN line: off is the default): nothing from the pen reaches Android and the pen is never grabbed
    (Android keeps the raw pen, as before --pen existed);
  - G_PEN_RAW_APPS: with such an app in front the pen is let go when a stroke starts;
  - the switch is live (gconf rewritten between two strokes);
  - palm rejection: a finger already down is cancelled when the pen comes into range and ignored until it lifts;
  - side button -> G_PEN_BTN key (back by default, pagedown, none);
  - touch lock (--tlock file present): the pen touch is swallowed like a finger, the side button still works;
  - G_PEN_XFORM flips / swaps the axes;
  - a finger tap with the pen device present (pen idle) is forwarded exactly like before.
usage: pen.py BINARY SHIM.so
"""
import os, struct, subprocess, sys, tempfile, time

EV_SYN, EV_KEY, EV_ABS = 0, 1, 3
SYN_REPORT = 0
BTN_TOUCH, BTN_TOOL_PEN, BTN_TOOL_RUBBER, BTN_STYLUS = 0x14a, 0x140, 0x141, 0x14b
SYN_DROPPED = 3
ABS_X, ABS_Y, ABS_PRESSURE = 0, 1, 0x18
SLOT, MAJOR, PX, PY, TID = 0x2f, 0x30, 0x35, 0x36, 0x39
KEY_BACK, KEY_PAGEDOWN = 158, 109
EVFMT = 'llHHi'
EVSZ = struct.calcsize(EVFMT)
UDEV_SZ = 80 + 8 + 4 + 64 * 4 * 4
PMAXX, PMAXY = 15725, 20967
ARGS = ['--w', '1272', '--h', '1696', '--edge', '120', '--window', '40', '--edge-hold', '60', '--edge-swipe', '80',
        '--edge-back', '1', '--corner-ms', '2000']


def mapped(rx, ry, xform=''):
    """the position vinput.c pen_map gives on a 1272 x 1696 touch range (fakeevdev: 0..1272 / 0..1696)"""
    u = rx * 65535 // PMAXX; v = ry * 65535 // PMAXY
    if 'swap' in xform: u, v = v, u
    if 'flipx' in xform: u = 65535 - u
    if 'flipy' in xform: v = 65535 - v
    return u * 1272 // 65535, v * 1696 // 65535


def pack(evs):
    now = time.monotonic()
    sec, usec = int(now), int((now - int(now)) * 1e6)
    return b''.join(struct.pack(EVFMT, sec, usec, a, b, c) for a, b, c in evs + [(EV_SYN, SYN_REPORT, 0)])


def pen_stroke(points, button=False):
    """pen comes into range, touches down at points[0], moves through the rest, lifts, leaves: list of frames"""
    fr = [[(EV_KEY, BTN_TOOL_PEN, 1), (EV_ABS, ABS_X, points[0][0]), (EV_ABS, ABS_Y, points[0][1])]]
    if button: fr += [[(EV_KEY, BTN_STYLUS, 1)], [(EV_KEY, BTN_STYLUS, 0)]]
    fr.append([(EV_KEY, BTN_TOUCH, 1), (EV_ABS, ABS_PRESSURE, 900)])
    for x, y in points[1:]: fr.append([(EV_ABS, ABS_X, x), (EV_ABS, ABS_Y, y), (EV_ABS, ABS_PRESSURE, 1000)])
    fr.append([(EV_KEY, BTN_TOUCH, 0), (EV_ABS, ABS_PRESSURE, 0)])
    fr.append([(EV_KEY, BTN_TOOL_PEN, 0)])
    return fr


def finger(slot, x, y, down=True, first=True):
    if not down: return [(EV_ABS, SLOT, slot), (EV_ABS, TID, -1), (EV_KEY, BTN_TOUCH, 0)]
    ev = [(EV_ABS, SLOT, slot)]
    if first: ev += [(EV_ABS, TID, 40 + slot)]
    ev += [(EV_ABS, PX, x), (EV_ABS, PY, y)]
    if first: ev += [(EV_ABS, MAJOR, 30), (EV_KEY, BTN_TOUCH, 1)]
    return ev


def read_events(fn, skip_udev):
    if not os.path.exists(fn): return []
    b = open(fn, 'rb').read()
    if skip_udev: b = b[UDEV_SZ:]
    return [struct.unpack(EVFMT, b[i:i + EVSZ]) for i in range(0, len(b) - EVSZ + 1, EVSZ)]


def decode_mt(evs):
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


def run(binary, shim, gconf_text, steps, pen_arg=True, locked=False, fg='', penkey=None):
    """steps: list of ('pen' | 'touch', frames, gap_ms) or ('gconf', text, gap_ms) or
    ('state', 'tip pen rubber', gap_ms): what the kernel answers when asked (penkey = the first such state)"""
    d = tempfile.mkdtemp(prefix='vtpen-')
    tfifo = os.path.join(d, 'touch'); os.mkfifo(tfifo)
    pfifo = os.path.join(d, 'pen'); os.mkfifo(pfifo)
    log = os.path.join(d, 'log'); gconf = os.path.join(d, 'gestures')
    open(gconf, 'w').write(gconf_text)
    fgf = os.path.join(d, 'fg'); open(fgf, 'w').write(fg + '\n')
    tlock = os.path.join(d, 'touchlock')
    if locked: open(tlock, 'w').close()
    epd = os.path.join(d, 'epd.fifo'); os.mkfifo(epd)
    er = os.open(epd, os.O_RDWR | os.O_NONBLOCK)          # the display bridge's end
    pw = os.open(pfifo, os.O_RDWR | os.O_NONBLOCK)        # the pen "device" exists before vinput opens it
    env = dict(os.environ, LD_PRELOAD=shim, VT_SRC=tfifo, VT_PEN=pfifo, VT_CAPS='B', VT_OUT=d)
    pkf = os.path.join(d, 'penkey')
    if penkey is not None:
        open(pkf, 'w').write(penkey); env['VT_PENKEY'] = pkf
    p = subprocess.Popen([binary, tfifo, log, '', '--gconf', gconf, '--tlock', tlock, '--fg', fgf, '--epd-fifo', epd] + ARGS + (['--pen', pfifo] if pen_arg else []),
                         env=env, stderr=subprocess.PIPE)
    tw = open(tfifo, 'wb', buffering=0)
    time.sleep(0.3)
    for kind, what, gap in steps:
        if kind == 'gconf':
            open(gconf + '.tmp', 'w').write(what); os.rename(gconf + '.tmp', gconf)
        elif kind == 'state':
            open(pkf + '.tmp', 'w').write(what); os.rename(pkf + '.tmp', pkf)
        else:
            for fr in what:
                if kind == 'pen': os.write(pw, pack(fr))
                else: tw.write(pack(fr))
                time.sleep(0.015)
        time.sleep(gap / 1000)
    time.sleep(0.3)
    os.close(pw); time.sleep(0.1)
    tw.close()
    try: p.wait(timeout=2)                                  # EOF on the touch FIFO ends it on Linux
    except subprocess.TimeoutExpired: p.terminate(); p.wait(timeout=5)   # macOS poll() does not report it: SIGTERM
    try: bridge = os.read(er, 65536).decode().split('\n')
    except BlockingIOError: bridge = []
    os.close(er)
    touch = read_events(os.path.join(d, 'uinput0'), True)
    keys = read_events(os.path.join(d, 'uinput1'), True)
    grabs = open(os.path.join(d, 'pen.grab')).read().split() if os.path.exists(os.path.join(d, 'pen.grab')) else []
    r = dict(frames=decode_mt(touch), touch=touch, keys=[c for _, _, t, c, v in keys if t == EV_KEY and v == 1], grabs=grabs,
             log=open(log).read(), dir=d, scroll=[x for x in bridge if x.startswith('SCROLL')])
    if '-k' not in sys.argv: subprocess.call(['rm', '-rf', d])
    return r


fails = 0
def check(cond, msg):
    global fails
    print(('  ok   ' if cond else '  FAIL ') + msg)
    if not cond: fails += 1


def main():
    b, shim = sys.argv[1], sys.argv[2]
    on, off = 'G_PEN=1\n', 'G_PEN=0\n'
    pts = [(7862, 10483), (8000, 10483), (8200, 10600)]
    want = [(mapped(*q),) for q in pts] + [()]

    print('== pen as finger')
    r = run(b, shim, on, [('pen', pen_stroke(pts), 100)])
    check(r['frames'] == want, f'pen stroke -> one contact along the path {r["frames"]} (want {want})')
    check(r['grabs'] == ['1', '0'], f'pen grabbed at start, released when the program ends {r["grabs"]}')
    check(r['keys'] == [], f'no keys {r["keys"]}')

    # #660: a pen that draws uses the fast waveform until the lift; a tap or a switched-off G_PEN_FAST does not
    check(r['scroll'] == ['SCROLL 1', 'SCROLL 0'], f'drawing: SCROLL 1 once, SCROLL 0 at the lift {r["scroll"]}')
    r = run(b, shim, on, [('pen', pen_stroke([pts[0], (pts[0][0] + 20, pts[0][1])]), 100)])
    check(r['scroll'] == [], f'pen tap (moved < 6 px): no SCROLL {r["scroll"]}')
    r = run(b, shim, on + 'G_PEN_FAST=0\n', [('pen', pen_stroke(pts), 100)])
    check(r['scroll'] == [] and r['frames'] == want, f'G_PEN_FAST=0: stroke sent, no SCROLL {r["scroll"]}')

    r = run(b, shim, off, [('pen', pen_stroke(pts), 100)])
    check(r['touch'] == [] and r['grabs'] == [] and r['keys'] == [], f'G_PEN=0: nothing sent, never grabbed ({len(r["touch"])} events, grabs {r["grabs"]})')
    r = run(b, shim, '', [('pen', pen_stroke(pts), 100)])
    check(r['touch'] == [] and r['grabs'] == [], f'no G_PEN line: off (the default) {r["grabs"]}')
    r = run(b, shim, on + 'G_PEN_RAW_APPS=com.a.notes,com.b.draw\n', [('pen', pen_stroke(pts), 100)], fg='com.b.draw')
    check(r['touch'] == [] and r['grabs'] == ['1', '0'] and 'raw-pen app in front' in r['log'],
          f'raw-pen app in front: let go at the stroke, nothing sent {r["frames"]} grabs {r["grabs"]}')
    r = run(b, shim, on + 'G_PEN_RAW_APPS=com.a.notes\n', [('pen', pen_stroke(pts), 100)], fg='com.tencent.weread.eink')
    check(r['frames'] == want, f'other app in front: pen as finger {r["frames"]}')

    r = run(b, shim, off, [('pen', pen_stroke(pts), 400), ('gconf', on, 400), ('pen', pen_stroke(pts), 100)])
    check(r['frames'] == want and r['grabs'] == ['1', '0'], f'live switch 0 -> 1: second stroke reaches Android {r["frames"]} grabs {r["grabs"]}')

    r = run(b, shim, on, [('pen', pen_stroke(pts), 400), ('gconf', off, 400), ('pen', pen_stroke(pts), 100)])
    check(r['frames'] == want and r['grabs'] == ['1', '0'] and 'G_PEN=0' in r['log'], f'live switch 1 -> 0: only the first stroke, then released {r["frames"]} grabs {r["grabs"]}')

    print('== palm rejection')
    palm = [finger(0, 300, 1500)] + [finger(0, 300, 1500 + i, first=False) for i in range(1, 6)]
    after = [finger(0, 310, 1490 - i, first=False) for i in range(6)] + [finger(0, 0, 0, down=False)]
    r = run(b, shim, on, [('touch', palm, 150), ('pen', pen_stroke(pts), 50), ('touch', after, 100)])
    fr = r['frames']
    pen_at = [i for i, f in enumerate(fr) if f == (mapped(*pts[0]),)]
    check(len(pen_at) == 1 and all(f == () for f in fr[pen_at[0] - 1:pen_at[0]]), f'finger cancelled before the pen contact {fr}')
    check(pen_at and all(len(f) <= 1 and all(p[1] < 1400 or p == mapped(*pts[0]) for p in f) for f in fr[pen_at[0]:]) and fr[-1] == (),
          'the resting finger never reaches Android again after the pen')
    check(any(len(f) == 1 and f[0][0] == 300 and f[0][1] >= 1500 for f in fr[:pen_at[0] if pen_at else None]), 'the finger was forwarded before the pen came (normal touch)')

    r = run(b, shim, on, [('pen', pen_stroke(pts)[:1], 2000), ('touch', [finger(0, 500, 800)], 100), ('touch', [finger(0, 0, 0, down=False)], 100)])
    check(((500, 800),) in r['frames'], f'pen in range but quiet for 1.5 s: fingers work again {r["frames"]}')

    # #660: this process was held up, the kernel threw a batch of pen events away and the lift was in it
    print('== lost pen events')
    ftap = [('touch', [finger(0, 500, 800)], 100), ('touch', [finger(0, 0, 0, down=False)], 100)]
    down = pen_stroke(pts)[:-2]
    rub = [[(EV_KEY, BTN_TOOL_RUBBER if c == BTN_TOOL_PEN else c, v) if t == EV_KEY else (t, c, v) for t, c, v in f] for f in down]
    drop = [[(EV_SYN, SYN_DROPPED, 0)]]
    for name, st in (('pen', down), ('eraser', rub)):
        r = run(b, shim, on, [('pen', st, 50), ('state', '0 0 0', 0), ('pen', drop, 50)] + ftap, penkey='1 1 0')
        check(((500, 800),) in r['frames'] and r['frames'][-1] == () and r['scroll'] == ['SCROLL 1', 'SCROLL 0'],
              f'{name}: lift lost in a drop: the stroke ends, fingers work at once {r["frames"]} {r["scroll"]}')
    r = run(b, shim, on, [('pen', down, 0), ('state', '0 0 0', 2000)] + ftap, penkey='1 1 0')
    check(((500, 800),) in r['frames'] and 'kernel says it is up' in r['log'], f'lift lost without a notice: fingers work after 1.5 s {r["frames"]}')
    r = run(b, shim, on, [('pen', down, 2500)] + ftap + [('pen', pen_stroke(pts)[-2:], 50)], penkey='1 1 0')
    check(((500, 800),) not in r['frames'] and r['frames'] == want, f'pen really held still for 2.5 s: contact kept, palm still rejected {r["frames"]}')
    r = run(b, shim, on, [('pen', rub, 50), ('state', '1 0 1 8600 10800', 0), ('pen', drop, 50), ('pen', [[(EV_ABS, ABS_X, 9000), (EV_ABS, ABS_Y, 11000)]], 50),
                          ('state', '0 0 0', 0), ('pen', [[(EV_KEY, BTN_TOUCH, 0)], [(EV_KEY, BTN_TOOL_RUBBER, 0)]], 50)] + ftap, penkey='1 0 1')
    check((mapped(8600, 10800),) in r['frames'] and (mapped(9000, 11000),) in r['frames'] and () not in r['frames'][:r['frames'].index((mapped(9000, 11000),))] and ((500, 800),) in r['frames'],
          f'eraser: drop in the middle of a stroke, still down: one stroke, goes on {r["frames"]}')

    print('== side button')
    r = run(b, shim, on, [('pen', pen_stroke(pts, button=True), 100)])
    check(r['keys'] == [KEY_BACK], f'default -> back {r["keys"]}')
    r = run(b, shim, on + 'G_PEN_BTN=pagedown\n', [('pen', pen_stroke(pts, button=True), 100)])
    check(r['keys'] == [KEY_PAGEDOWN], f'pagedown {r["keys"]}')
    r = run(b, shim, on + 'G_PEN_BTN=none\n', [('pen', pen_stroke(pts, button=True), 100)])
    check(r['keys'] == [], f'none {r["keys"]}')
    r = run(b, shim, off, [('pen', pen_stroke(pts, button=True), 100)])
    check(r['keys'] == [], f'G_PEN=0: button does nothing {r["keys"]}')

    print('== touch lock')
    r = run(b, shim, on, [('pen', pen_stroke(pts, button=True), 100)], locked=True)
    check(r['frames'] == [] and r['keys'] == [KEY_BACK] and 'pen touch swallowed' in r['log'],
          f'locked: the pen touch is swallowed, the side button still works {r["frames"]} {r["keys"]}')
    tap = [finger(0, 500, 800), finger(0, 500, 801, first=False), finger(0, 0, 0, down=False)]
    r = run(b, shim, on, [('touch', tap, 100)], locked=True)
    check(r['frames'] == [] and 'touch lock: touch swallowed' in r['log'], f'locked: a finger touch is swallowed too {r["frames"]}')

    print('== axes')
    q = [(1000, 2000)]
    for xf in ('flipx', 'flipy', 'swap', 'swap,flipx'):
        r = run(b, shim, on + 'G_PEN_XFORM=%s\n' % xf, [('pen', pen_stroke(q), 100)])
        check((mapped(*q[0], xf),) in r['frames'], f'{xf}: {r["frames"]} want {mapped(*q[0], xf)}')
    check('pen down raw 1000,2000 ->' in r['log'], 'touch-down logged with raw and mapped position')

    print('== fingers unchanged with an idle pen device')
    tap = [finger(0, 500, 800), finger(0, 500, 801, first=False), finger(0, 0, 0, down=False)]
    r0 = run(b, shim, off, [('touch', tap, 100)], pen_arg=False)
    for g in (off, on):
        r1 = run(b, shim, g, [('touch', tap, 100)])
        check(r1['touch'] and [e[2:] for e in r1['touch']] == [e[2:] for e in r0['touch']] and r1['grabs'] == ([] if g == off else ['1', '0']),
              f'{g.strip()}: tap with an idle --pen gives the same events as without ({len(r1["touch"])} events)')
    print('FAILED: %d' % fails if fails else 'all passed')
    sys.exit(1 if fails else 0)


main()
