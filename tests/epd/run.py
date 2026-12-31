#!/usr/bin/env python3
"""Native veradroid-epd test (tests/epd-test.sh): display/epd.c built for the host with tests/epd/fbinkstub.c (no panel;
the stub's wait sleeps like a PW6 panel). Frames are written into the shared buffer and posted on the FIFO the way
hwcomposer.kindle does; the checks read the bridge's own refresh log (ctl/timing on).
Checks: touch scroll mode (DU, or A2 with SCROLLWFM 1, during the drag, one REAGL FULL cleanup after, a drag without frames leaves the next page
alone, style 2 holds everything until the end), page counting only after input (FLIPINPUT / FLIPCOUNT), FAST, FREEZE,
the H hint, NEWWIN, GCN, the page-turn merge window (TURNHOLD), and that unknown lines are ignored.
usage: run.py EPD_BINARY"""
import os, re, subprocess, sys, tempfile, time

W, H = 1272, 1696
PAGE = W * H * 4
REF = re.compile(r'^\[(\d+)\] epd: (\d+)x(\d+)\+(\d+)\+(\d+) mode=(\d+) wfm=(\d+) full=(\d+) flash=(\d+)')
WFM_AUTO, WFM_DU, WFM_GC16, WFM_A2, WFM_GL16, WFM_REAGL = 0, 1, 2, 4, 5, 6
fails = 0


def check(cond, msg):
    global fails
    print(('  ok   ' if cond else '  FAIL ') + msg)
    if not cond: fails += 1


class Bridge:
    def __init__(self, binary, extra=()):
        self.d = tempfile.mkdtemp(prefix='epdt-')
        self.shm = os.path.join(self.d, 'fb'); self.fifo = os.path.join(self.d, 'epd.fifo'); self.ctl = os.path.join(self.d, 'ctl')
        os.mkdir(self.ctl); open(os.path.join(self.ctl, 'timing'), 'w').close()
        with open(self.shm, 'wb') as f: f.write(b'\xff' * PAGE * 2)
        os.mkfifo(self.fifo)
        self.log = open(os.path.join(self.d, 'log'), 'w+')
        args = [binary, 'run', self.shm, self.fifo, self.ctl, '--w', str(W), '--h', str(H), '--contrast', '1.0', '--dither', '0',
                '--flash', '0', '--mode', '3', '--settle', '120', '--hold', '70', '--reagl-min', '30', '--anim-mode', '0'] + list(extra)
        self.p = subprocess.Popen(args, stderr=self.log, stdout=self.log)
        self.w = os.open(self.fifo, os.O_WRONLY)
        self.step = 0
        time.sleep(0.4)
        self.page(0, full=True); time.sleep(0.6)     # the first frame is drawn whole

    def send(self, *lines):
        os.write(self.w, ''.join(l + '\n' for l in lines).encode())

    def fill(self, y0, y1, x0=0, x1=W):
        """new content in rows y0..y1: text-like stripes that move every step (pixels change both ways)"""
        self.step += 1
        with open(self.shm, 'r+b') as f:
            for y in range(y0, y1):
                v = 0 if (y + self.step * 7) % 24 < 6 else 255
                row = bytes([v, v, v, 255]) * (x1 - x0)
                f.seek(y * W * 4 + x0 * 4); f.write(row)

    def page(self, n=0, full=False, small=False):
        if small: self.fill(800, 850, 600, 660)
        else: self.fill(0, H)
        self.send('P %d' % n)

    def mark(self):
        self.log.flush(); return os.path.getsize(self.log.name)

    def refreshes(self, since):
        self.log.flush()
        with open(self.log.name) as f:
            f.seek(since); txt = f.read()
        out = []
        for l in txt.splitlines():
            m = REF.match(l)
            if m: out.append(dict(t=int(m[1]), w=int(m[2]), h=int(m[3]), x=int(m[4]), y=int(m[5]), wfm=int(m[7]), full=int(m[8]), flash=int(m[9])))
        return out, txt

    def close(self):
        try: self.send('QUIT')
        except OSError: pass
        try: self.p.wait(timeout=3)
        except subprocess.TimeoutExpired: self.p.kill()
        if '-k' not in sys.argv: subprocess.call(['rm', '-rf', self.d])


def scroll(b, frames=6, gap=0.06, after=0.0):
    b.send('SCROLL 1'); time.sleep(0.02)
    for _ in range(frames): b.page(); time.sleep(gap)
    b.send('SCROLL 0')
    time.sleep(after)


def main():
    binary = sys.argv[1]
    print('== touch scroll mode')
    b = Bridge(binary, ['--scroll-delay', '1000'])
    m = b.mark(); scroll(b, 6, 0.06); time.sleep(1.6)
    r, txt = b.refreshes(m)
    du = [x for x in r if x['wfm'] == WFM_DU]
    clean = [x for x in r if x['wfm'] == WFM_REAGL and x['full']]
    check(len(du) >= 2 and all(x['wfm'] == WFM_DU for x in r[:len(du)]), f'drag frames go out as DU ({[x["wfm"] for x in r]})')
    check(len(clean) == 1 and r[-1] is clean[0] and 'scroll cleanup' in txt, 'one REAGL FULL cleanup after the drag, last')
    check(clean and clean[0]['t'] - du[-1]['t'] >= 1000, f'cleanup about SCROLLDELAY (1000 ms) after the last DU frame ({clean[0]["t"] - du[-1]["t"] if clean and du else "-"} ms)')
    check('flip new' not in txt and r and not any(x['flash'] for x in r), 'scroll frames are not page flips, no flash')
    # a drag during which the app drew nothing: the next page keeps its normal waveform
    m = b.mark(); b.send('SCROLL 1'); time.sleep(0.05); b.send('SCROLL 0'); time.sleep(0.1); b.page(); time.sleep(1.4)
    r, txt = b.refreshes(m)
    check(r and r[0]['wfm'] != WFM_DU and 'scroll cleanup' not in txt, f'drag without frames: the page after it is not DU ({[x["wfm"] for x in r]})')
    # SCROLLDELAY 0: hints ignored
    b.send('SCROLLDELAY 0'); time.sleep(0.05)
    m = b.mark(); scroll(b, 4, 0.3); time.sleep(1.4)
    r, txt = b.refreshes(m)
    check(r and not any(x['wfm'] == WFM_DU for x in r) and 'scroll' not in txt.replace('SCROLLDELAY', ''), f'SCROLLDELAY 0: no DU, no scroll handling ({[x["wfm"] for x in r]})')
    # SCROLLDU (burst fast mode, per-app) still works without input before the frames (FLIPINPUT must not hide them)
    b.send('SET 1.0 0 10 0 3 120', 'SCROLLDU 300'); time.sleep(0.05)     # KFB_FLASH 10 as on the devices
    m = b.mark()
    for _ in range(4): b.page(); time.sleep(0.3)
    time.sleep(1.0)
    r, txt = b.refreshes(m)
    check('burst: DU' in txt and any(x['wfm'] == WFM_DU for x in r), f'SCROLLDU 300 without SCROLL hints: burst frames in DU ({[x["wfm"] for x in r]})')
    # SCROLLDU with KFB_FLASH=0 (fresh bridge so last_big_ms starts unset) must still enter DU burst and clean up
    b0 = Bridge(binary, ['--flash', '0', '--scroll-du', '300'])
    m0 = b0.mark()
    for _ in range(4): b0.page(); time.sleep(0.3)
    time.sleep(1.0)
    r0, txt0 = b0.refreshes(m0)
    check('burst: DU' in txt0 and any(x['wfm'] == WFM_DU for x in r0),
          f'SCROLLDU 300 with KFB_FLASH=0: burst frames in DU ({[x["wfm"] for x in r0]})')
    check(r0 and r0[-1]['wfm'] in (WFM_REAGL, WFM_GL16) and not r0[-1]['flash'],
          f'SCROLLDU 300 with KFB_FLASH=0: 16-gray cleanup after idle ({[(x["wfm"], x["flash"]) for x in r0]})')
    # SCROLLDU with non-page_like large updates (NOFLIP hint) when flash_every > 0 still enters DU burst without counting flips
    b0.send('SET 1.0 0 2 0 3 120', 'SCROLLDU 300'); time.sleep(0.7)
    m0 = b0.mark()
    b0.send('NOFLIP 2000', 'TOUCH')
    for _ in range(4): b0.page(); time.sleep(0.3)
    time.sleep(1.0)
    r0, txt0 = b0.refreshes(m0)
    check('burst: DU' in txt0 and any(x['wfm'] == WFM_DU for x in r0) and not any(x['flash'] for x in r0),
          f'SCROLLDU 300 with non-page_like (NOFLIP): burst DU, no flash ({[(x["wfm"], x["flash"]) for x in r0]})')
    b0.close()
    b.send('SCROLLDU 0', 'SCROLLDELAY 1000', 'SET 1.0 0 0 0 3 120')
    # style 2: nothing during the drag, one REAGL after
    b.send('SCROLLSTYLE 2'); time.sleep(0.05)
    m = b.mark(); b.send('SCROLL 1'); time.sleep(0.02)
    for _ in range(5): b.page(); time.sleep(0.08)
    time.sleep(0.3); r1, _ = b.refreshes(m)
    b.send('SCROLL 0'); time.sleep(1.0)
    r, txt = b.refreshes(m)
    check(not r1, f'style 2: nothing drawn while the finger drags ({len(r1)} refreshes)')
    check(len(r) == 1 and r[0]['wfm'] == WFM_REAGL, f'style 2: one REAGL after the lift ({[x["wfm"] for x in r]})')
    b.send('SCROLLSTYLE 1')
    # SCROLLWFM 1: the drag frames go out as A2, the cleanup is still one REAGL FULL; RT is accepted and changes nothing visible
    b.send('SCROLLWFM 1', 'RT 0'); time.sleep(0.05)
    m = b.mark(); scroll(b, 6, 0.06); time.sleep(1.6)
    r, txt = b.refreshes(m)
    a2 = [x for x in r if x['wfm'] == WFM_A2]
    check(len(a2) >= 2 and not any(x['wfm'] == WFM_DU for x in r), f'SCROLLWFM 1: drag frames in A2, none in DU ({[x["wfm"] for x in r]})')
    check(r and r[-1]['wfm'] == WFM_REAGL and r[-1]['full'], 'SCROLLWFM 1: still one REAGL FULL cleanup at the end')
    b.send('SCROLLWFM 0'); time.sleep(0.05)
    m = b.mark(); b.page(); time.sleep(0.5)
    r, txt = b.refreshes(m)
    check(r and not any(x['wfm'] == WFM_A2 for x in r), f'SCROLLWFM 1 only applies to touch scrolls: a page outside a drag is not A2 ({[x["wfm"] for x in r]})')
    b.close()

    print('== page counting only after input (KFB_FLASH 2)')
    b = Bridge(binary, ['--flash', '2'])
    m = b.mark()
    for _ in range(4): b.page(); time.sleep(1.2)
    r, txt = b.refreshes(m)
    check(not any(x['flash'] for x in r) and txt.count('flip not counted (no input') >= 3, 'large changes with no input before them: not counted, no flash')
    m = b.mark()
    for _ in range(4): b.send('TOUCH'); time.sleep(0.1); b.page(); time.sleep(1.2)
    r, txt = b.refreshes(m)
    check(sum(x['flash'] for x in r) >= 1, f'page turns after TOUCH: counted, flash on the 2nd ({sum(x["flash"] for x in r)} flashes)')
    b.send('FLIPCOUNT 0'); m = b.mark()
    for _ in range(4): b.send('DIR 2'); time.sleep(0.1); b.page(); time.sleep(1.2)
    r, txt = b.refreshes(m)
    check(not any(x['flash'] for x in r), 'FLIPCOUNT 0 (home screen): no flash')
    b.send('FLIPCOUNT 1', 'FLIPINPUT 0'); m = b.mark()
    for _ in range(4): b.page(); time.sleep(1.2)
    r, txt = b.refreshes(m)
    check(sum(x['flash'] for x in r) >= 1, 'FLIPINPUT 0: every large change counts again')
    b.close()
    # #404: the built-in reader sends FLIPCOUNT 1 right before every page turn; that must not restart the count,
    # inverted (night) or not
    for inv in ('0', '1'):
        b = Bridge(binary, ['--flash', '3', '--invert', inv])
        time.sleep(0.5); m = b.mark()
        for _ in range(7): b.send('FLIPCOUNT 1', 'TOUCH'); time.sleep(0.05); b.page(); time.sleep(1.2)
        r, txt = b.refreshes(m)
        check(sum(x['flash'] for x in r) >= 2, f'reader FLIPCOUNT 1 before each turn (invert {inv}): KFB_FLASH 3 still flashes ({sum(x["flash"] for x in r)} flashes in 7 turns)')
        b.close()

    print('== FAST / FREEZE / H / NEWWIN / GCN')
    b = Bridge(binary)
    m = b.mark(); b.send('FAST 600'); time.sleep(0.02)
    for _ in range(4): b.page(); time.sleep(0.12)
    time.sleep(0.4); b.send('FAST 0'); time.sleep(1.6)
    r, txt = b.refreshes(m)
    check(r and r[0]['wfm'] == WFM_DU and r[-1]['wfm'] == WFM_REAGL and r[-1]['full'] and 'scroll cleanup' in txt,
          f'FAST: DU frames, then one cleanup ({[x["wfm"] for x in r]})')
    m = b.mark(); b.send('FREEZE 600'); time.sleep(0.02)
    for _ in range(4): b.page(); time.sleep(0.1)
    r1, _ = b.refreshes(m); time.sleep(0.8)
    r, txt = b.refreshes(m)
    check(not r1 and len(r) == 1, f'FREEZE: nothing during it, one refresh after ({len(r1)} / {len(r)})')
    m = b.mark(); b.send('FREEZE 5000'); b.page(); time.sleep(0.2); b.send('FREEZE 0'); time.sleep(0.6)
    r, _ = b.refreshes(m)
    check(len(r) == 1, f'FREEZE 0 ends it at once ({len(r)} refresh)')
    m = b.mark(); b.send('H D', 'H R'); b.page(); time.sleep(0.8)
    r, _ = b.refreshes(m)
    check(r and r[0]['wfm'] == WFM_REAGL, f'H D + H R before a frame: REAGL wins ({[x["wfm"] for x in r]})')
    m = b.mark(); b.send('H F'); b.page(small=True); time.sleep(0.8)
    r, _ = b.refreshes(m)
    check(r and r[0]['flash'] == 1, f'H F: the frame is a full flash ({[(x["wfm"], x["flash"]) for x in r]})')
    m = b.mark(); b.send('H D 0 0 400 300'); b.page(small=True); time.sleep(0.8)
    r, _ = b.refreshes(m)
    covers = any(x['w'] >= 400 and x['h'] >= 300 for x in r) or (len(r) >= 2)
    check(r and all(x['wfm'] == WFM_DU for x in r) and covers, f'H D with a rectangle: DU, the rectangle refreshed too ({[(x["w"], x["h"], x["wfm"]) for x in r]})')
    m = b.mark(); b.send('H D'); time.sleep(0.7); b.page(); time.sleep(0.8)
    r, _ = b.refreshes(m)
    check(r and r[0]['wfm'] != WFM_DU, f'a hint older than 500 ms is dropped ({[x["wfm"] for x in r]})')
    m = b.mark(); b.send('NEWWIN'); time.sleep(0.05); b.page(); time.sleep(0.8)
    r, _ = b.refreshes(m)
    check(r and r[0]['flash'] == 1, 'NEWWIN: the next large frame is a full flash')
    b.send('GCN 20'); m = b.mark()
    for _ in range(21): b.fill(300, 600); b.send('P 0'); time.sleep(0.35)
    time.sleep(0.8)
    r, txt = b.refreshes(m)
    check(sum(x['flash'] for x in r) == 1 and 'GCN 20 reached' in txt, f'GCN 20 (chosen by the user): one flash after 20 non-page refreshes ({sum(x["flash"] for x in r)})')
    # #661: the counts the smoothness levels switch on by themselves (12 / 15 / 18) never flash
    b.send('GCN 3'); m = b.mark()
    for _ in range(4): b.fill(300, 600); b.send('P 0'); time.sleep(0.9)
    time.sleep(0.8)
    r, txt = b.refreshes(m)
    whole = [x for x in r if x['w'] * x['h'] >= W * H * 9 // 10]
    check(sum(x['flash'] for x in r) == 0 and 'GCN 3 reached' in txt and len(whole) == 1 and whole[0]['wfm'] != WFM_DU,
          f'GCN 3 (automatic): no flash, one quiet whole-screen clean ({[(x["w"], x["h"], x["wfm"], x["flash"]) for x in r]})')
    b.send('GCN 3'); m = b.mark()
    for _ in range(8): b.fill(300, 420); b.send('P 0'); time.sleep(0.6)
    r, txt = b.refreshes(m)
    check('GCN 3 reached' not in txt and sum(x['flash'] for x in r) == 0 and not [x for x in r if x['w'] * x['h'] >= W * H * 9 // 10],
          f'GCN 3 (automatic): typing-sized refreshes are not counted ({len(r)} refreshes)')
    m = b.mark(); b.send('NOSUCHCOMMAND 1', 'H', 'FREEZE x', 'FAST'); b.page(); time.sleep(0.8)
    r, _ = b.refreshes(m)
    check(r and b.p.poll() is None, 'unknown / malformed lines are ignored, frames still drawn')
    b.close()

    print('== page-turn merge window (TURNHOLD)')
    gotp = lambda txt: [int(x) for x in re.findall(r'^\[(\d+)\] epd: got P', txt, re.M)]
    def anim_turn(b, frames=5, gap=0.06):
        for _ in range(frames): b.page(); time.sleep(gap)
    b = Bridge(binary)
    time.sleep(0.5); m = b.mark(); anim_turn(b); time.sleep(1.2)
    r, _ = b.refreshes(m)
    check(len(r) >= 2, f'TURNHOLD 0 (default): an animated turn whose first frame is a whole page is drawn more than once ({len(r)})')
    b.send('TURNHOLD 150'); time.sleep(0.6)
    m = b.mark(); anim_turn(b); time.sleep(1.2)
    r, txt = b.refreshes(m); p = gotp(txt)
    check(len(r) == 1, f'TURNHOLD 150: the same animated turn is one refresh ({len(r)})')
    check(r and p and r[0]['t'] - p[-1] >= 140, f'TURNHOLD 150: drawn once the frames stopped for 150 ms ({r[0]["t"] - p[-1] if r and p else "-"} ms after the last frame)')
    time.sleep(0.6); m = b.mark(); b.page(); time.sleep(0.8)
    r, txt = b.refreshes(m); p = gotp(txt)
    check(len(r) == 1 and p and r[0]['t'] - p[0] >= 140, f'TURNHOLD 150: a turn without animation waits the window ({r[0]["t"] - p[0] if r and p else "-"} ms)')
    time.sleep(0.6); m = b.mark(); b.page(small=True); time.sleep(0.6)
    r, txt = b.refreshes(m); p = gotp(txt)
    check(r and p and r[0]['t'] - p[0] < 140, f'TURNHOLD 150: a small change is not held by it ({r[0]["t"] - p[0] if r and p else "-"} ms)')
    b.send('TURNHOLD 0'); time.sleep(0.6)
    m = b.mark(); b.page(); time.sleep(0.8)
    r, txt = b.refreshes(m); p = gotp(txt)
    check(len(r) == 1 and p and r[0]['t'] - p[0] < 140, f'TURNHOLD 0: a page goes out at once again ({r[0]["t"] - p[0] if r and p else "-"} ms)')
    b.close()

    print('== text edges (docs/text-sharpness.md)')
    stub = lambda txt: [tuple(int(v) for v in re.match(r'stub: wfm=(\d+) dither=(\d+) full=(\d+)', l).groups()) for l in txt.splitlines() if l.startswith('stub: wfm=')]
    b = Bridge(binary)
    b.send('SET 1.0 3 0 0 1 40'); time.sleep(0.8)      # 灰度最准, hardware dithering on
    m = b.mark(); b.page(); time.sleep(1.0)
    _, txt = b.refreshes(m); s = stub(txt)
    check(s and all(d == 0 for _, d, _ in s), f'a text page goes out without hardware dithering ({s})')
    with open(b.shm, 'r+b') as f:      # a 320x320 mid-gray block: a picture
        for y in range(400, 720):
            f.seek(y * W * 4 + 400 * 4); f.write(bytes([128, 128, 128, 255]) * 320)
    m = b.mark(); b.send('P 0 400 720'); time.sleep(1.0)
    r, txt = b.refreshes(m); s = stub(txt)
    check(s and all(d != 0 for _, d, _ in s), f'a picture keeps the hardware dithering ({s})')
    check(r and all(x['wfm'] == WFM_GL16 and x['flash'] == 0 for x in r), f'ui_mode=1 non-page-turn uses non-flashing GL16, never GC16 ({[(x["wfm"], x["flash"]) for x in r]})')
    m = b.mark(); b.page(small=True); time.sleep(0.8)
    r, _ = b.refreshes(m)
    check(r and all(x['wfm'] == WFM_GL16 and x['flash'] == 0 for x in r), f'ui_mode=1 small update (menu/book-open) uses GL16 without black flash ({[(x["wfm"], x["flash"]) for x in r]})')
    b.send('SET 1.0 0 0 0 0 40', 'CLEAN 300'); time.sleep(0.8)   # 均衡: small changes DU, CLEAN pass after them
    # since 1.82 (Wave 52) the CLEAN pass only follows a change of at least 4% of the screen (15% in the fastest mode): a ~15 % band here
    m = b.mark(); b.fill(800, 1000); b.send('P 0'); time.sleep(1.4)
    r, txt = b.refreshes(m); s = stub(txt)
    cl = [x for x in s if x[0] == 5]
    check(r and r[0]['wfm'] == 1 and cl and all(f == 1 for _, _, f in cl), f'CLEAN after a DU change is GL16 FULL ({s})')
    m = b.mark(); b.page(small=True); time.sleep(1.4)
    r, txt = b.refreshes(m); s = stub(txt)
    check(r and not [x for x in s if x[0] == 5], f'a tiny DU change (below 4% of the screen) gets no CLEAN pass ({s})')
    # #368 #375 #383 (KPW5, WeRead, 均衡): the status bar clock (top centre) and the reader's clock (bottom left) tick together;
    # their bounding box was the whole left half and its GL16 FULL CLEAN made the left half blink every minute
    def ink(x0, y0, x1, y1, v):
        with open(b.shm, 'r+b') as f:
            for y in range(y0, y1):
                f.seek(y * W * 4 + x0 * 4); f.write(bytes([v, v, v, 255]) * (x1 - x0))
    for v in (0, 255):
        ink(600, 10, 690, 32, v); ink(30, 1600, 110, 1630, v)
        m = b.mark(); b.send('P 0'); time.sleep(1.2)
        r, _ = b.refreshes(m)
        check(r and all(x['wfm'] == WFM_DU for x in r) and all(x['w'] < 200 for x in r),
              f'two tiny far-apart DU changes (two clocks): no CLEAN over the box between them ({[(x["w"], x["h"], x["x"], x["y"], x["wfm"]) for x in r]})')
    ink(0, 100, 400, 300, 0); ink(800, 1300, W, 1500, 0)
    m = b.mark(); b.send('P 0'); time.sleep(1.4)
    r, _ = b.refreshes(m)
    cl = [x for x in r if x['wfm'] == WFM_GL16 and x['full']]
    check(len(cl) == 2 and all(x['w'] * x['h'] < W * H // 10 for x in cl),
          f'two larger far-apart DU pieces: each gets its own CLEAN, not one over the box ({[(x["w"], x["h"], x["x"], x["y"], x["wfm"], x["full"]) for x in r]})')
    b.close()

    print('== night/tinted-paper no-flash & ui_mode=2 single-box page-turn merge')
    b = Bridge(binary)
    # Night mode (#303030 bg + light text) and tinted eye-care beige (#CDC3AE bg + dark text):
    # must NOT be flagged as giant photos (no QPASS double-flash, no hardware dithering on text)
    b.send('SET 1.0 3 0 0 2 40', 'QPASS 300'); time.sleep(0.6)    # ui_mode=2 (fastest), dither on, QPASS on
    for label, bg, fg in [('night mode #303030', 48, 210), ('tinted beige #CDC3AE', 200, 20)]:
        with open(b.shm, 'r+b') as f:
            for y in range(H):
                v = fg if (y % 40) < 6 else bg
                f.seek(y * W * 4); f.write(bytes([v, v, v, 255]) * W)
        m = b.mark(); b.send('P 0'); time.sleep(0.9)
        r, txt = b.refreshes(m); s = stub(txt)
        check(len(r) == 1 and r[0]['wfm'] == WFM_DU and r[0]['flash'] == 0,
              f'{label} in ui_mode=2: single DU refresh, no QPASS double-flash ({[(x["wfm"], x["full"]) for x in r]})')
        check('epd: picture' not in txt and all(d == 0 for _, d, _ in s),
              f'{label}: flat text background not misclassified as photo ({s})')
    # ui_mode=2 (fastest/extreme) multi-strip page turn: 5 separate horizontal text bands (>48px gaps)
    # must merge into ONE atomic DU bounding box instead of 5 staggered strip refreshes
    with open(b.shm, 'r+b') as f:
        f.write(b'\xff' * PAGE)
    b.send('P 0'); time.sleep(0.6)
    with open(b.shm, 'r+b') as f:
        for band in range(5):
            y0 = 100 + band * 300
            for y in range(y0, y0 + 180):
                v = 0 if (y % 20) < 6 else 255
                f.seek(y * W * 4); f.write(bytes([v, v, v, 255]) * W)
    m = b.mark(); b.send('P 0'); time.sleep(0.6)
    r, txt = b.refreshes(m)
    check(len(r) == 1 and r[0]['wfm'] == WFM_DU and r[0]['h'] >= 1300,
          f'ui_mode=2 multi-strip page turn merges into 1 atomic DU box ({[(x["w"], x["h"], x["wfm"]) for x in r]})')
    b.close()
    print('== hardware swipe guard (KFB_SWIPE / SWIPEOK, automatic switch-off)')
    b = Bridge(binary)
    time.sleep(0.5); m = b.mark(); b.send('SWIPE 2 2'); b.page(); time.sleep(0.8)
    _, txt = b.refreshes(m)
    check('stub: swipe refresh' in txt, 'SWIPE one-shot: the next page is a swipe')
    b.send('SWIPEOK 0'); time.sleep(0.3)
    m = b.mark(); b.send('SWIPE 2 2'); b.page(); time.sleep(0.8)
    _, txt = b.refreshes(m)
    check('stub: swipe refresh' not in txt and re.search(r'epd: \d+x\d+', txt), 'SWIPEOK 0: SWIPE ignored, the page is a normal refresh')
    b.send('ANIM 2 2 12 45'); time.sleep(0.3)
    m = b.mark(); b.page(); time.sleep(0.8)
    _, txt = b.refreshes(m)
    check('stub: swipe refresh' not in txt, 'SWIPEOK 0: ANIM page turns are not swiped either')
    b.close()
    b = Bridge(binary, ['--swipe', '0'])
    time.sleep(0.5); m = b.mark(); b.send('SWIPE 2 2'); b.page(); time.sleep(0.8)
    _, txt = b.refreshes(m)
    check('stub: swipe refresh' not in txt, '--swipe 0: SWIPE ignored from the start')
    b.close()
    os.environ['STUB_SWIPE_HANG'] = '1'
    b = Bridge(binary)
    time.sleep(0.5); m = b.mark(); b.send('SWIPE 2 2'); b.page(); time.sleep(0.3); b.page(small=True); time.sleep(3.6)
    r, txt = b.refreshes(m)
    check('swipe did not complete' in txt, 'a swipe that does not complete within 2.5 s is noticed')
    check(any(x['flash'] for x in r), f'... and the panel gets one full refresh ({[(x["wfm"], x["full"], x["flash"]) for x in r]})')
    m = b.mark(); b.send('SWIPE 2 2'); b.page(); time.sleep(0.8)
    _, txt = b.refreshes(m)
    check('stub: swipe refresh' not in txt, 'after that, swipes are paused')
    check('strike 1/3, swipes paused' in b.refreshes(0)[1], 'one slow swipe only pauses swipes (strike 1/3), not off for the run')
    b.close()
    b = Bridge(binary)    # two swipes of one burst that both hang: one strike, not two (KT6 emulator: 3 swipes in flight)
    time.sleep(0.5); m = b.mark(); b.send('SWIPE 2 2'); b.page(); time.sleep(0.15); b.send('SWIPE 2 2'); b.page(); time.sleep(7.5)
    _, txt = b.refreshes(m)
    check('strike 1/3' in txt and 'strike 2/3' not in txt, 'two hung swipes of one burst count as one strike')
    b.close()
    del os.environ['STUB_SWIPE_HANG']
    print('== a hung swipe is bounded: strike from the main loop at ~2.5 s, one in flight, pause (fix/input-display-1126)')
    os.environ['STUB_SWIPE_HANG'] = '8000'
    b = Bridge(binary, ['--mode', '0'])
    time.sleep(0.5); b.send('ANIM 1 2 12 45'); time.sleep(0.3)
    m = b.mark(); b.send('DIR 2'); b.page(); t0 = time.monotonic(); time.sleep(1.0)
    b.send('DIR 2'); b.page(); time.sleep(2.2)                     # a page turn while the first swipe still hangs
    r, txt = b.refreshes(m)
    check(txt.count('stub: swipe refresh') == 1, f'only one swipe in flight: the page turn during the hang is not swiped ({txt.count("stub: swipe refresh")})')
    check('still running, rc=0): strike 1/3, swipes paused' in txt, 'the main loop strikes before the hung wait returns')
    check(any(x['flash'] for x in r), f'... with one full refresh within ~3 s of the swipe ({[(x["wfm"], x["full"], x["flash"]) for x in r]})')
    m = b.mark(); b.send('DIR 2'); b.page(); time.sleep(0.8)
    _, txt = b.refreshes(m)
    check('stub: swipe refresh' not in txt, 'paused: the next page turn is not swiped')
    time.sleep(6.0)
    _, txt = b.refreshes(0)
    check('the hung swipe finished' in txt and 'strike 2/3' not in txt, 'when the hung wait finally returns: no second strike')
    b.close()
    del os.environ['STUB_SWIPE_HANG']
    print('== KFB_SWIPE=2 (KT6): page-turn animation yes, desktop one-shots no (fix/input-display-1126)')
    b = Bridge(binary, ['--swipe', '2', '--mode', '0'])
    time.sleep(0.5); m = b.mark(); b.send('SWIPE 2 2'); b.page(); time.sleep(0.8)
    _, txt = b.refreshes(m)
    check('stub: swipe refresh' not in txt, 'SWIPEOK 2: SWIPE one-shot ignored')
    b.send('ANIM 1 2 12 45'); time.sleep(0.3)
    m = b.mark(); b.send('DIR 2'); b.page(); time.sleep(0.8)
    _, txt = b.refreshes(m)
    check('stub: swipe refresh' in txt, 'SWIPEOK 2: the user\'s page-turn animation (ANIM 1) is swiped')
    b.send('SWIPEOK 1'); time.sleep(0.3)
    m = b.mark(); b.send('SWIPE 2 2'); b.page(); time.sleep(0.8)
    _, txt = b.refreshes(m)
    check('stub: swipe refresh' in txt, 'SWIPEOK 1 again: one-shots back')
    b.close()

    print('== forced redraws are never swiped (fix/input-display-1126)')
    b = Bridge(binary, ['--mode', '0'])
    time.sleep(0.5); b.send('ANIM 1 2 12 45'); time.sleep(0.3)
    m = b.mark(); b.send('DIR 2'); b.page(); time.sleep(0.8)
    _, txt = b.refreshes(m)
    check('stub: swipe refresh' in txt, 'ANIM 1: a page turn is swiped')
    m = b.mark(); b.send('SET 1.0 0 0 1 0 120 0 0'); time.sleep(0.8)
    r, txt = b.refreshes(m)
    check(r and 'stub: swipe refresh' not in txt, f'SET with invert on: the whole-screen redraw is not swiped ({[(x["w"], x["h"], x["wfm"]) for x in r]})')
    m = b.mark(); b.send('REDRAW'); time.sleep(0.8)
    r, txt = b.refreshes(m)
    check(r and 'stub: swipe refresh' not in txt, 'REDRAW is not swiped')
    b.close()
    print('== invert: no FULL 16-gray refresh of the black page except a real flash (fix/input-display-1126)')
    for extra, what in [(['--mode', '0', '--clean', '300', '--pace', '1'], 'KFB_SMOOTH=2 style (REAGL turns + GL16 clean-up)'),
                        (['--mode', '1'], 'best gray (REAGL turns)')]:
        b = Bridge(binary, ['--invert', '1'] + extra)
        time.sleep(0.5); m = b.mark()
        for _ in range(3): b.page(); time.sleep(0.7)
        b.page(small=True); time.sleep(1.0)
        r, txt = b.refreshes(m)
        fulls = [x for x in r if x['full']]
        check(r and not fulls, f'invert, {what}: page turns and clean-ups never FULL ({[(x["w"], x["h"], x["wfm"], x["full"]) for x in r]})')
        m = b.mark(); b.page(); b.send('P 0 F'); time.sleep(0.8)
        r, txt = b.refreshes(m)
        check(any(x['flash'] for x in r), f'invert, {what}: an explicit full refresh still flashes')
        b.close()
    # inverted touch scroll cleanup: must push non-flashing GL16 PARTIAL (full=0), never skip or flash
    b = Bridge(binary, ['--invert', '1', '--scroll-delay', '400'])
    time.sleep(0.5); m = b.mark(); scroll(b, 5, 0.06); time.sleep(1.0)
    r, txt = b.refreshes(m)
    check('scroll cleanup' in txt and r and r[-1]['wfm'] == WFM_GL16 and r[-1]['full'] == 0 and not any(x['full'] for x in r),
          f'invert scroll cleanup: pushes non-flashing GL16 PARTIAL ({[(x["wfm"], x["full"]) for x in r]})')
    b.close()
    b = Bridge(binary, ['--invert', '0', '--mode', '0', '--reagl-min', '30'])
    time.sleep(0.5); m = b.mark(); b.page(); time.sleep(0.8)
    r, _ = b.refreshes(m)
    check(r and r[0]['wfm'] == WFM_REAGL and r[0]['full'], f'not inverted: page turns stay REAGL FULL ({[(x["wfm"], x["full"]) for x in r]})')
    b.close()

    print('== Colorsoft 32bpp CFA color pipeline (standard / vivid / chroma diff / B&W toggle)')
    os.environ['STUB_COLOR'] = '1'
    b = Bridge(binary, ['--color', '1'])
    # Paint a colored red block (R=220,G=80,B=80 -> luma ~115) and verify 32bpp RGBA + GLRC16/GCC16 output
    with open(b.shm, 'r+b') as f:
        row_red = bytes([220, 80, 80, 255]) * W
        for y in range(200, 600):
            f.seek(y * W * 4); f.write(row_red)
    m = b.mark(); b.send('P 0 F'); time.sleep(0.6)
    r, txt = b.refreshes(m)
    check(len(r) == 1 and r[0]['flash'] == 1 and 'bpp=4' in txt,
          f'Colorsoft FULL sends 32bpp RGBA with GCC16 flash ({[(x["wfm"], x["full"], x["flash"]) for x in r]})')
    # Pure chroma change with identical luminance: R=220,G=80,B=80 (y=115) -> R=40,G=165,B=165 (y=115)
    with open(b.shm, 'r+b') as f:
        row_cyan = bytes([40, 165, 165, 255]) * W
        for y in range(200, 600):
            f.seek(y * W * 4); f.write(row_cyan)
    m = b.mark(); b.send('P 0 R'); time.sleep(0.6)
    r, txt = b.refreshes(m)
    check(len(r) == 1 and r[0]['h'] >= 400 and 'bpp=4 px0=40,165,165,255' in txt,
          f'Colorsoft pure-chroma diff (equal luma) detected and pushed as 32bpp RGBA ({r})')
    # Vivid mode (COLOR 2) boosts saturation around luma
    m = b.mark(); b.send('COLOR 2'); time.sleep(0.6)
    r, txt = b.refreshes(m)
    check('color mode 1 -> 2' in txt and 'bpp=4' in txt and len(r) == 1 and r[0]['flash'] == 0,
          f'COLOR 2 vivid triggers non-flashing GLRC16 redraw ({r})')
    # Check vivid boosted RGB pixel on a fresh colored patch (R=200,G=100,B=100, y=129 -> dr=+71 -> R'=221,G'=91,B'=91)
    with open(b.shm, 'r+b') as f:
        row_p = bytes([200, 100, 100, 255]) * W
        for y in range(700, 900):
            f.seek(y * W * 4); f.write(row_p)
    m = b.mark(); b.send('P 0 R'); time.sleep(0.6)
    r, txt = b.refreshes(m)
    check('px0=221,91,91,255' in txt, f'COLOR 2 vivid boosts chroma +30% ({[l for l in txt.splitlines() if "px0=" in l]})')
    # TOPIC #94: small B&W partial update (IME keystroke / candidate bar) in color mode must stay on CFA
    # (WFM_GLRC16, bpp=4, never WFM_DU / SKIP_CFA) so hwtcon_v2 does not mix SKIP_CFA and CFA updates
    with open(b.shm, 'r+b') as f:
        key_bw = bytes([0, 0, 0, 255]) * 96
        for y in range(740, 820):
            f.seek((y * W + 120) * 4); f.write(key_bw)
    m = b.mark(); b.send('P 0'); time.sleep(0.5)
    r, txt = b.refreshes(m)
    check(len(r) == 1 and r[0]['wfm'] != WFM_DU and 'bpp=4' in txt,
          f'Colorsoft small B&W IME partial stays on CFA GLRC16 (no DU/SKIP_CFA mix) ({r})')
    # Switch to B&W mode (COLOR 0) -> enables SKIP_CFA
    m = b.mark(); b.send('COLOR 0'); time.sleep(0.5)
    _, txt = b.refreshes(m)
    check('color mode 2 -> 0 (cfa_skip=1)' in txt, 'COLOR 0 switches Colorsoft to B&W SKIP_CFA mode')
    b.close()
    del os.environ['STUB_COLOR']

    print('== LAUNCH badge clear on dark app top & immediate restore on LAUNCH 0')
    BADGE_RE = re.compile(r'epd: badge (\d+)x(\d+)\+(\d+)\+(\d+) -> 0')
    def fill_solid(b, val, y0=0, y1=H):
        with open(b.shm, 'r+b') as f:
            row = bytes([val, val, val, 255]) * W
            for y in range(y0, y1):
                f.seek(y * W * 4); f.write(row)
    def covers_badge(refreshes, bx, by, bw, bh):
        return any(r['x'] <= bx and r['y'] <= by and r['x'] + r['w'] >= bx + bw and r['y'] + r['h'] >= by + bh for r in refreshes)

    b = Bridge(binary)
    # 1) White desktop -> LAUNCH -> blank frame held >600ms -> badge drawn -> dark app (black top ~255==0) arrives
    fill_solid(b, 255)
    b.send('P 0 F'); time.sleep(0.5)
    m = b.mark()
    b.send('LAUNCH 3000')
    fill_solid(b, 255)
    b.send('P 0'); time.sleep(0.85)
    _, txt = b.refreshes(m)
    bm = BADGE_RE.search(txt)
    check(bm is not None, f'LAUNCH >600ms draws loading badge ({txt.strip().splitlines()[-3:]})')
    if bm:
        bw, bh, bx, by = int(bm[1]), int(bm[2]), int(bm[3]), int(bm[4])
        # New frame: pure black (0) strictly inside the badge rect (collides with old ~255 == 0!),
        # surrounding top stays white (255, unchanged vs prev_y8), and content is below so !page_blank.
        with open(b.shm, 'r+b') as f:
            blk = bytes([0, 0, 0, 255]) * bw
            for y in range(by, by + bh):
                f.seek((y * W + bx) * 4); f.write(blk)
        b.fill(min(H, by + bh + 200), H)
        m = b.mark(); b.send('P 0'); time.sleep(0.6)
        r, txt = b.refreshes(m)
        check(covers_badge(r, bx, by, bw, bh),
              f'white->badge->black-in-badge-rect refreshes badge {bw}x{bh}+{bx}+{by} ({[(x["w"], x["h"], x["x"], x["y"]) for x in r]})')

    # 2) LAUNCH 0 cancels active loading badge -> bg_restore() restores badge rect immediately without new frame
    fill_solid(b, 255)
    b.send('P 0 F'); time.sleep(0.5)
    m = b.mark()
    b.send('LAUNCH 3000')
    fill_solid(b, 255)
    b.send('P 0'); time.sleep(0.85)
    _, txt = b.refreshes(m)
    bm = BADGE_RE.search(txt)
    check(bm is not None, 'second LAUNCH >600ms draws loading badge before LAUNCH 0')
    if bm:
        bw, bh, bx, by = int(bm[1]), int(bm[2]), int(bm[3]), int(bm[4])
        m = b.mark(); b.send('LAUNCH 0'); time.sleep(0.4)
        r, txt = b.refreshes(m)
        check(covers_badge(r, bx, by, bw, bh),
              f'LAUNCH 0 immediately restores badge rect {bw}x{bh}+{bx}+{by} ({[(x["w"], x["h"], x["x"], x["y"]) for x in r]})')
    b.close()

    print('== Y8 zerocopy: PACE + multi-strip merge gap rows & h<8 expansion (no stale cur_y8 / prev_y8 pollution)')
    os.environ['STUB_CHECK_ROW'] = '500'
    b = Bridge(binary, ['--y8', '1', '--lightf', '0', '--pace', '1', '--hold', '0'])
    y8path = os.path.join(b.d, 'fb.y8')
    def y8_write_rows(y0, y1, val):
        with open(y8path, 'r+b') as f:
            row = bytes([val]) * W
            for y in range(y0, y1):
                f.seek(y * W); f.write(row)
    def y8_write_stripes(y0, y1, step):
        with open(y8path, 'r+b') as f:
            for y in range(y0, y1):
                v = 0 if (y + step * 7) % 24 < 6 else 255
                f.seek(y * W); f.write(bytes([v]) * W)
    with open(y8path, 'wb') as f: f.write(b'\xff' * (W * H))
    # Baseline Y8 full frame (255 -> prev_y8 = 255, cur_y8 = 255)
    b.send('Y F'); time.sleep(0.5)
    # 1) Push full-screen Y8 frame (200) so panel is busy for ~205ms (triggers PACE on immediate follow-up)
    y8_write_rows(0, H, 200)
    b.send('Y'); time.sleep(0.03)
    # 2) While panel is busy, write dark band 30 in gap rows [400, 600) and send Y -> hits PACE (return 2)
    y8_write_rows(400, 600, 30)
    b.send('Y'); time.sleep(0.03)
    # 3) Restore gap rows [400, 600) back to 200 (matches prev_y8) and draw two far-apart strips [100,320) & [700,1200)
    #    whose area > reagl_min (30%) so epd merges them into one bounding box [100, 1200) covering gap [400, 600).
    m = b.mark()
    y8_write_rows(400, 600, 200)
    y8_write_stripes(100, 320, 1)
    y8_write_stripes(700, 1200, 2)
    b.send('Y'); time.sleep(0.7)
    b.send('VERIFY'); time.sleep(0.2)
    r, txt = b.refreshes(m)
    merged = [x for x in r if x['y'] <= 100 and x['y'] + x['h'] >= 1200]
    row500 = [l for l in txt.splitlines() if l.startswith('stub: row=500 ')]
    check(len(merged) >= 1, f'Y8 zerocopy multi-strip merge emitted bounding box covering [100,1200) ({r})')
    check(row500 and all('px=200' in l for l in row500),
          f'Y8 zerocopy merged gap row 500 uses latest fb.y8 (px=200), not stale PACE frame ({row500})')
    check('verify page=3: panel picture matches' in txt,
          f'Y8 zerocopy merged refresh leaves zero prev_y8 pollution ({[l for l in txt.splitlines() if "verify" in l]})')
    b.close()

    # 4) h < 8 row expansion under Y8 zerocopy after PACE
    os.environ['STUB_CHECK_ROW'] = '1505'
    b = Bridge(binary, ['--y8', '1', '--lightf', '0', '--pace', '1', '--hold', '0'])
    y8path = os.path.join(b.d, 'fb.y8')
    with open(y8path, 'wb') as f: f.write(b'\xc8' * (W * H))
    b.send('Y F'); time.sleep(0.5)
    # Trigger busy on [1496, 1520), then PACE a frame that puts stale 40 on row 1505
    y8_write_rows(1496, 1520, 210)
    b.send('Y'); time.sleep(0.03)
    y8_write_rows(1504, 1508, 40)
    b.send('Y'); time.sleep(0.03)
    # Restore [1504, 1508) to 210 and change only 2 rows [1500, 1502) -> h=2 < 8 expands to [1500, 1508)
    m = b.mark()
    y8_write_rows(1504, 1508, 210)
    y8_write_rows(1500, 1502, 50)
    b.send('Y'); time.sleep(0.7)
    b.send('VERIFY'); time.sleep(0.2)
    r, txt = b.refreshes(m)
    row1505 = [l for l in txt.splitlines() if l.startswith('stub: row=1505 ')]
    check(row1505 and all('px=210' in l for l in row1505),
          f'Y8 zerocopy h<8 expanded row 1505 uses latest fb.y8 (px=210), not stale PACE frame ({row1505})')
    check('verify page=3: panel picture matches' in txt,
          f'Y8 zerocopy h<8 expanded refresh leaves zero prev_y8 pollution ({[l for l in txt.splitlines() if "verify" in l]})')
    b.close()
    del os.environ['STUB_CHECK_ROW']

    print('== MTK hardware swipe / disjoint UI ripples / lazy single cover skip spurious QPASS')
    b = Bridge(binary, ['--mode', '1'])
    b.send('ANIM 1 2 12 45', 'QPASS 300'); time.sleep(0.4)
    # 1) Disjoint bottom button ripple in busyq right before full-screen swipe with picture at [224, 544)
    with open(b.shm, 'r+b') as f:
        for y in range(1360, 1432):
            f.seek(y * W * 4 + 800 * 4); f.write(bytes([0, 0, 0, 255]) * 128)
    b.send('P 0'); time.sleep(0.05)
    b.send('DIR 2')
    b.fill(0, 1300)
    with open(b.shm, 'r+b') as f:      # bookshelf-style cover grid in upper region only (disjoint from [1360, 1432))
        for y in range(224, 544):
            f.seek(y * W * 4 + 32 * 4); f.write(bytes([128, 128, 128, 255]) * 640)
    m = b.mark(); b.send('P 0'); time.sleep(0.05)
    # 2) In-flight lazy GL16 cover right behind active MTK swipe + another after settle both skip QPASS
    with open(b.shm, 'r+b') as f:
        for y in range(224, 544):
            f.seek(y * W * 4 + 32 * 4); f.write(bytes([96, 96, 96, 255]) * 224)
    b.send('P 0'); time.sleep(1.0)
    with open(b.shm, 'r+b') as f:
        for y in range(224, 544):
            f.seek(y * W * 4 + 280 * 4); f.write(bytes([104, 104, 104, 255]) * 224)
    b.send('P 0'); time.sleep(1.0)
    r, txt = b.refreshes(m)
    check('stub: swipe refresh' in txt and 'epd: quality pass' not in txt,
          f'MTK swipe + disjoint button + in-flight/lazy GL16 covers skip redundant QPASS ({[(x["wfm"], x["full"]) for x in r]})')
    # 3) One dirty (DU) cover + a disjoint clean GL16 cover elsewhere: QPASS covers only the dirty cover, not both
    b.send('ANIM 0 2 12 45', 'HOLD 0', 'SET 1.0 3 0 0 0 40'); time.sleep(0.3)
    with open(b.shm, 'r+b') as f:      # small DU picture at [32..256, 224..480)
        for y in range(224, 480):
            f.seek(y * W * 4 + 32 * 4); f.write(bytes([112, 112, 112, 255]) * 224)
    m = b.mark(); b.send('P 0'); time.sleep(0.15)
    b.send('SET 1.0 3 0 0 1 40')       # switch to GL16, send disjoint clean cover at [800..1024, 800..1056)
    with open(b.shm, 'r+b') as f:
        for y in range(800, 1056):
            f.seek(y * W * 4 + 800 * 4); f.write(bytes([96, 96, 96, 255]) * 224)
    b.send('P 0'); time.sleep(1.0)
    r, txt = b.refreshes(m)
    qp = [x for x in r if x['wfm'] == WFM_GL16 and x['full'] == 1]
    check('epd: quality pass' in txt and len(qp) == 1 and qp[0]['w'] < 400 and qp[0]['h'] < 400,
          f'disjoint clean GL16 cover does not bloat dirty DU QPASS box ({[(x["w"], x["h"], x["wfm"], x["full"]) for x in r]})')
    # 4) Genuine 2-step progressive update on the same cover still triggers localized QPASS
    time.sleep(2.1)
    with open(b.shm, 'r+b') as f:
        for y in range(224, 544):
            f.seek(y * W * 4 + 32 * 4); f.write(bytes([144, 144, 144, 255]) * 224)
    b.send('P 0'); time.sleep(0.25)
    with open(b.shm, 'r+b') as f:
        for y in range(224, 420):
            f.seek(y * W * 4 + 32 * 4); f.write(bytes([80, 80, 80, 255]) * 224)
    m = b.mark(); b.send('P 0'); time.sleep(1.0)
    r, txt = b.refreshes(m)
    qp = [x for x in r if x['wfm'] == WFM_GL16 and x['full'] == 1]
    check('epd: quality pass' in txt and len(qp) == 1 and qp[0]['w'] < 400,
          f'2-step progressive cover load triggers localized QPASS only ({[(x["w"], x["h"], x["wfm"], x["full"]) for x in r]})')
    # 5) IMG 0 disables QPASS completely (no secondary refresh on progressive cover load)
    b.send('IMG 0'); time.sleep(0.2)
    with open(b.shm, 'r+b') as f:
        for y in range(224, 544):
            f.seek(y * W * 4 + 32 * 4); f.write(bytes([160, 160, 160, 255]) * 224)
    b.send('P 0'); time.sleep(0.25)
    with open(b.shm, 'r+b') as f:
        for y in range(224, 420):
            f.seek(y * W * 4 + 32 * 4); f.write(bytes([64, 64, 64, 255]) * 224)
    m = b.mark(); b.send('P 0'); time.sleep(1.0)
    r, txt = b.refreshes(m)
    check('epd: quality pass' not in txt,
          f'IMG 0 suppresses secondary image QPASS ({[(x["w"], x["h"], x["wfm"], x["full"]) for x in r]})')
    b.close()

    print('== vertical swipes / drags never play the page-turn animation (QQ #141, WeRead paragraph comments)')
    b = Bridge(binary, ['--mode', '0'])
    time.sleep(0.5); b.send('ANIM 6 2 12 45'); time.sleep(0.3)
    m = b.mark(); b.send('DIR 2'); b.page(); time.sleep(0.8)
    _, txt = b.refreshes(m)
    check('stub: swipe refresh' in txt, 'ANIM 6: a horizontal swipe (DIR 2) page turn is swiped')
    m = b.mark(); b.send('DIR 1'); b.page(); time.sleep(0.8)
    _, txt = b.refreshes(m)
    check('stub: swipe refresh' not in txt, 'DIR 1 (vertical swipe up): the page change is not swiped')
    m = b.mark(); b.send('DIR 0'); b.page(); time.sleep(0.8)
    _, txt = b.refreshes(m)
    check('stub: swipe refresh' not in txt, 'DIR 0 (vertical swipe down): the page change is not swiped')
    m = b.mark(); b.send('DIR 12'); b.page(); time.sleep(0.8)
    _, txt = b.refreshes(m)
    check('stub: swipe refresh' in txt, 'a side tap (DIR 12) right after a vertical swipe is a page turn again')
    m = b.mark(); b.send('SCROLL 1', 'SCROLL 0'); b.page(); time.sleep(0.8)
    _, txt = b.refreshes(m)
    check('stub: swipe refresh' not in txt, 'a drag that ended without a horizontal DIR (slow drag) is not swiped')
    m = b.mark(); b.send('SCROLL 1', 'SCROLL 0', 'DIR 3'); b.page(); time.sleep(0.8)
    _, txt = b.refreshes(m)
    check('stub: swipe refresh' in txt, 'a horizontal swipe (SCROLL 1 / 0 then DIR 3 at the lift) is swiped')
    b.send('ANIM 1 2 12 45'); time.sleep(0.3)
    m = b.mark(); b.send('DIR 1'); b.page(); time.sleep(0.8)
    _, txt = b.refreshes(m)
    check('stub: swipe refresh' not in txt, 'ANIM 1 (follow the gesture): a vertical swipe no longer slides the page up / down')
    b.close()

    print('== one-hand animation (ANIM 7): a tap on either side slides forward, only a real swipe back slides back (#716)')
    b = Bridge(binary, ['--mode', '0'])
    time.sleep(0.5)
    for am, d, want, why in ((7, 13, 2, 'one-hand: a left tap is the next page'), (7, 12, 2, 'one-hand: a right tap is the next page'),
                             (7, 3, 3, 'one-hand: a swipe back is the previous page'), (1, 13, 3, 'follow tap: a left tap slides back')):
        b.send(f'ANIM {am} 2 12 45'); time.sleep(0.2)
        m = b.mark(); b.send(f'DIR {d}'); b.page(); time.sleep(0.8)
        _, txt = b.refreshes(m)
        check(f'epd: swipe mode={am} dir={want} ' in txt, f'{why} (ANIM {am}, DIR {d} -> {want})')
    b.close()

    print('== the page-turn animation only right after a page turn (QQ 群 12-08..12-15: opening / loading / closing comments)')
    b = Bridge(binary, ['--mode', '0'])
    time.sleep(0.5); b.send('ANIM 1 2 12 45'); time.sleep(0.3)
    m = b.mark(); b.send('DIR 12'); b.page(); time.sleep(0.8)
    _, txt = b.refreshes(m)
    check('stub: swipe refresh' in txt, 'a side tap page turn is swiped')
    time.sleep(2.5)
    m = b.mark(); b.page(); time.sleep(0.8)
    _, txt = b.refreshes(m)
    check('stub: swipe refresh' not in txt, 'a whole-page change 2.5 s after the last page turn (comments that loaded late) is not swiped')
    m = b.mark(); b.send('DIR 12'); time.sleep(0.1); b.send('TOUCH', 'NOFLIP 1500'); time.sleep(1.7); b.page(); time.sleep(0.8)
    _, txt = b.refreshes(m)
    check('stub: swipe refresh' not in txt, 'after a middle tap (NOFLIP) the page change after its window is not swiped either')
    m = b.mark(); b.send('DIR 3'); b.page(); time.sleep(0.8)
    _, txt = b.refreshes(m)
    check('stub: swipe refresh' in txt, 'the next real page turn is swiped again')
    b.close()

    print('== half-screen bottom sheet (WeRead comments/Thoughts) non-flashing GL16 PARTIAL')
    b = Bridge(binary, ['--mode', '0', '--flash', '10', '--clean', '0', '--qpass', '0'])
    b.page(); time.sleep(0.6)
    m = b.mark()
    for step in range(3):
        b.fill(H // 2, H)
        b.send('P 0')
        time.sleep(0.35)
    time.sleep(0.6)
    r, txt = b.refreshes(m)
    check(len(r) >= 2 and all(x['wfm'] == WFM_GL16 and x['full'] == 0 and x['flash'] == 0 for x in r),
          f'half-screen bottom sheet uses non-flashing GL16 PARTIAL (never REAGL FULL): {[(x["w"], x["h"], x["wfm"], x["full"], x["flash"]) for x in r]}')
    b.close()

    # FLASHNOW (docs/perf-weread-flip.md): one-frame page turns (WeRead) get the KFB_FLASH page flashed at once; animated turns
    # keep the 180 ms wait for the picture to settle; FLASHNOW 0 = always wait
    print('== page-count flash at once for one-frame turns (FLASHNOW)')
    gotp = lambda txt: [int(x) for x in re.findall(r'^\[(\d+)\] epd: got P', txt, re.M)]
    def flash_delay(b, turns, frames=1):
        """turns page turns (TOUCH + frames frames 70 ms apart), 1.0 s apart; ms from the last frame of the flashed turn to its flash"""
        out = []
        for _ in range(turns):
            m = b.mark(); b.send('TOUCH', 'DIR 2'); time.sleep(0.03)
            for _ in range(frames): b.page(); time.sleep(0.07)
            time.sleep(0.9)
            r, txt = b.refreshes(m); p = gotp(txt)
            fl = [x for x in r if x['flash']]
            if fl and p: out.append(fl[0]['t'] - p[-1])
        return out, b
    b = Bridge(binary, ['--mode', '0', '--flash', '3', '--hold', '0', '--qpass', '0'])
    time.sleep(0.5); m0 = b.mark()
    d, _ = flash_delay(b, 7)
    r, txt = b.refreshes(m0)
    check(len(d) >= 2 and 'page-count flash now' in txt and d[-1] < 120,
          f'one-frame turns, KFB_FLASH 3: the counted page flashes at once once learned ({d} ms after its frame)')
    check(all(x['wfm'] == WFM_REAGL or x['flash'] for x in r if x['h'] >= 1000), 'the other turns are still REAGL')
    b.send('FLASHNOW 0'); time.sleep(0.1)
    d, _ = flash_delay(b, 6)
    check(d and min(d) >= 150, f'FLASHNOW 0: the flash waits for the picture to settle again ({d} ms)')
    b.close()
    b = Bridge(binary, ['--mode', '0', '--flash', '3', '--hold', '0', '--qpass', '0'])
    time.sleep(0.5); m0 = b.mark()
    d, _ = flash_delay(b, 7, frames=3)
    _, txt = b.refreshes(m0)
    check(d and min(d) >= 150 and 'page-count flash now' not in txt, f'animated turns (3 frames): the flash still waits ({d} ms)')
    b.close()

    # TURNPACE (docs/perf-weread-flip.md): quick page presses while the previous turn is still on the panel. STUB_COLLIDE: an
    # update that overlaps one on the panel starts only when that one is done (hwtcon). The newest page must reach the panel
    # sooner with TURNPACE 1, with fewer refreshes, and it must be the newest picture.
    print('== quick page presses while the previous turn is on the panel (TURNPACE, hwtcon collisions)')
    os.environ['STUB_COLLIDE'] = '1'; os.environ['STUB_CHECK_ROW'] = '800'
    PD = re.compile(r'^\[(\d+)\] epd: panel done after \d+ ms \(wait rc=0\) (\d+)x(\d+)\+', re.M)
    res = {}
    for tp in ('0', '1'):
        b = Bridge(binary, ['--mode', '0', '--hold', '0', '--qpass', '0', '--pace', '1', '--clean', '0'])
        b.send('TURNPACE ' + tp); time.sleep(0.6)
        lat, nref, ok = [], [], True
        for presses in (2, 3, 4, 3):
            m = b.mark()
            for _ in range(presses):
                b.send('TOUCH', 'DIR 2'); b.page(); time.sleep(0.07)
            want = 0 if (800 + b.step * 7) % 24 < 6 else 255
            time.sleep(1.3); b.send('VERIFY'); time.sleep(0.2)
            r, txt = b.refreshes(m); p = gotp(txt)
            done = [int(t) for t, w, h in PD.findall(txt) if int(h) >= 1000]
            rows = [int(l.split('px=')[1]) for l in txt.splitlines() if l.startswith('stub: row=800 ')]
            ok = ok and bool(rows) and rows[-1] == want and 'panel picture matches' in txt
            if done and p: lat.append(done[-1] - p[-1])
            nref.append(len([x for x in r if x['h'] >= 1000]))
        res[tp] = (lat, nref, ok)
        b.close()
    print('    TURNPACE 0: last page on the panel %s ms after its frame, page refreshes %s' % res['0'][:2])
    print('    TURNPACE 1: last page on the panel %s ms after its frame, page refreshes %s' % res['1'][:2])
    check(res['1'][2] and res['0'][2], 'both: the panel ends on the newest page')
    check(sum(res['1'][1]) < sum(res['0'][1]), f'TURNPACE 1: fewer page refreshes for quick presses ({res["1"][1]} vs {res["0"][1]})')
    check(res['1'][0] and res['0'][0] and sorted(res['1'][0])[len(res['1'][0]) // 2] + 100 < sorted(res['0'][0])[len(res['0'][0]) // 2],
          f'TURNPACE 1: the newest page is on the panel sooner (median {res["1"][0]} vs {res["0"][0]} ms)')
    del os.environ['STUB_COLLIDE'], os.environ['STUB_CHECK_ROW']

    # #413 (KO3 / imx41, 0.9.152): "first page-key press shows nothing, the second shows the page after". On the user's
    # log every key got its REAGL FULL ~150 ms later; this pins that on an i.MX panel (STUB_IMX: fb ioctl mutex, refresh
    # times) the paced waiter (8c2fc688) and the old one (VD_EPD_IMX_WAITLOCK=1) both send every turn, with the newest
    # picture, also right behind a page-number DU that is still on the panel and for quick double presses.
    os.environ['STUB_IMX'] = '1'
    os.environ['STUB_CHECK_ROW'] = '800'
    for lock in (None, '1'):
        if lock: os.environ['VD_EPD_IMX_WAITLOCK'] = lock
        tag = 'old waiter (WAITLOCK=1)' if lock else 'paced waiter'
        print('== i.MX page keys (#413), ' + tag)
        b = Bridge(binary, ['--mode', '0', '--settle', '15', '--hold', '0', '--scroll-delay', '240', '--qpass', '0', '--flip-input', '2000'])
        time.sleep(0.5)
        m = b.mark(); want = []
        for gap in (1.2, 0.6, 0.15, 2.0, 0.5, 0.3, 1.0):
            b.send('TOUCH', 'DIR 2')
            b.fill(1592, 1615, 168, 192); b.send('P 0'); time.sleep(0.15)       # page number / clock (DU, still on the panel)
            b.fill(140, 1615, 56, 1208); b.send('P 0')                         # the new page
            want.append(0 if (800 + b.step * 7) % 24 < 6 else 255)
            time.sleep(gap)
        time.sleep(1.2); b.send('VERIFY'); time.sleep(0.3)
        r, txt = b.refreshes(m)
        pages = [x for x in r if x['h'] >= 1000]
        rows = [int(l.split('px=')[1]) for l in txt.splitlines() if l.startswith('stub: row=800 ')]
        check(len(pages) >= len(want) - 2 and rows and rows[-1] == want[-1],
              f'{tag}: every turn reaches the panel, the last with the newest page ({len(pages)} page refreshes for {len(want)} turns, row 800 {rows} want {want})')
        check('panel picture matches' in txt, f'{tag}: what the bridge sent equals the newest frame ({[l for l in txt.splitlines() if "verify" in l]})')
        b.close()
        if lock: del os.environ['VD_EPD_IMX_WAITLOCK']
    del os.environ['STUB_IMX'], os.environ['STUB_CHECK_ROW']

    # #422 #423（KPW4 Mini，微信读书“想法”返回后不刷新）：写的一方（hwcomposer.kindle）拿着 fb.lock 超过显示桥的等待
    # （LOCK_WAIT_MS 250），显示桥读到画到一半的帧（“torn read ... lock timed out”），写完后也不再发“P”。
    # TORNFIX 1：约 100 ms 后同一区域重读一次，剩下的补上屏；TORNFIX 0（旧行为，对照）：半帧一直留在面板上。
    # RGBA 页和 Y8 直通页（KPW4 走这条）都测。
    import mmap, struct
    def torn_case(y8, fix, done_at=0.34, release_at=0.40):
        extra = ['--mode', '0', '--settle', '15', '--hold', '0', '--qpass', '0'] + (['--y8', '1'] if y8 else [])
        b = Bridge(binary, extra)
        y8f = os.path.join(b.d, 'fb.y8')
        if y8:
            with open(y8f, 'wb') as f: f.write(b'\xff' * (W * H))
        def fill_rows(y0, y1, v):
            if y8:
                with open(y8f, 'r+b') as f: f.seek(y0 * W); f.write(bytes([v]) * (W * (y1 - y0)))
            else:
                with open(b.shm, 'r+b') as f: f.seek(y0 * W * 4); f.write(bytes([v, v, v, 255]) * (W * (y1 - y0)))
        post = 'Y' if y8 else 'P 0'                                   # Y：hwcomposer.kindle 的 Y8 直通页
        if y8:
            b.send('Y F'); time.sleep(0.8)                            # 先让 Y8 页成为当前页
        b.send('TORNFIX %d' % fix); time.sleep(0.1)
        fd = os.open(os.path.join(b.d, 'fb.lock'), os.O_RDWR)
        lk = mmap.mmap(fd, 4096); os.close(fd)
        def lkset(i, v): lk[i * 4:i * 4 + 4] = struct.pack('<I', v & 0xffffffff)
        def lkget(i): return struct.unpack('<I', lk[i * 4:i * 4 + 4])[0]
        m = b.mark()
        lkset(1, int(time.monotonic() * 1000)); lkset(0, 1)          # LK_SINCE、LK_STATE = LOCK_WRITER（写方拿着锁）
        fill_rows(0, H // 2, 0); b.send(post)                         # 上半屏画好就发了帧通知
        time.sleep(done_at)                                           # 显示桥等锁 250 ms 超时，读走了半帧
        fill_rows(H // 2, H, 0)                                       # 写方（done_at 秒后）把下半屏画完……
        time.sleep(release_at - done_at)
        lkset(2, lkget(2) + 1); lkset(0, 0)                           # ……放锁，不再发“P"
        time.sleep(1.2); b.send('VERIFY'); time.sleep(0.4)
        r, txt = b.refreshes(m)
        b.close(); lk.close()
        return r, txt
    for y8 in (0, 1):
        tag = 'Y8 page (KPW4)' if y8 else 'RGBA page'
        print('== torn read re-read (#422 #423), ' + tag)
        r, txt = torn_case(y8, 1)
        rr = [l for l in txt.splitlines() if 'torn read' in l]
        check('lock timed out' in txt, f'{tag}: the read overlapped the writer and was logged torn ({rr})')
        check(any('re-read rows 0-%d' % H in l and 'redrawn' in l for l in rr), f'{tag}: TORNFIX 1: one re-read, the rest drawn ({rr})')
        rt = [int(l.split('] ')[0][1:]) for l in rr if 'lock timed out' in l]
        rd = [int(l.split('] ')[0][1:]) for l in rr if 're-read' in l]
        check(rt and rd and 80 <= rd[0] - rt[0] <= 400, f'{tag}: re-read once the writer let go (checks every 100 ms; {rd[0] - rt[0] if rt and rd else "-"} ms after the torn read)')
        check(len([l for l in rr if 're-read' in l]) == 1, f'{tag}: only one re-read')
        check('panel picture matches' in txt, f'{tag}: TORNFIX 1: the panel ends on the whole frame ({[l for l in txt.splitlines() if "verify" in l]})')
        check(not any(x['flash'] for x in r), f'{tag}: the re-read is no flash / page-count flash ({[(x["h"], x["wfm"], x["flash"]) for x in r]})')
        r, txt = torn_case(y8, 0)
        check('lock timed out' in txt and 're-read' not in txt and 'px differ' in txt,
              f'{tag}: TORNFIX 0 (old behaviour, control): the half frame stays ({[l for l in txt.splitlines() if "verify" in l or "torn" in l]})')
        # 慢帧：应用画一帧 0.9 秒（远超 0.25 秒），固定 100 ms 后重读还是半帧；要等写方画完再读
        r, txt = torn_case(y8, 1, 0.85, 0.90)
        rr = [l for l in txt.splitlines() if 'torn read' in l]
        rd = [l for l in rr if 're-read rows' in l]
        check(len(rd) == 1 and 'redrawn' in rd[0] and 'gave up' not in rd[0] and 'torn too' not in txt,
              f'{tag}: slow frame (0.9 s): waited for the writer, then one re-read ({rr})')
        check('panel picture matches' in txt, f'{tag}: slow frame: the panel ends on the whole frame ({[l for l in txt.splitlines() if "verify" in l]})')
        # 写方 1 秒内都没画完：到上限照当前内容补刷一次，不再排第二次
        r, txt = torn_case(y8, 1, 1.75, 1.80)
        rr = [l for l in txt.splitlines() if 'torn read' in l]
        rd = [l for l in rr if 're-read rows' in l]
        rt = [int(l.split('] ')[0][1:]) for l in rr if 'lock timed out' in l]
        dt = int(rd[0].split('] ')[0][1:]) - rt[0] if rd and rt else -1
        check(len(rd) == 1 and 'gave up waiting' in rd[0] and 1000 <= dt <= 1500,
              f'{tag}: writer busy for 1.8 s: gives up after ~1 s, draws what is there once ({dt} ms, {rr})')

    # #740（PW6，输入法）：读第 0 页撕裂后、补刷到点前，下一帧已经画在第 1 页（GLES 双缓冲）并上了屏。补刷要读最新的那一页；
    # 以前读旧的第 0 页，把刚上屏的字又擦掉（最后一个字母不出来、键停在按下的样子），last_page 也退回旧页，对账发现不了。
    print('== torn read, then the next frame lands on the other page (#740)')
    b = Bridge(binary, ['--mode', '0', '--settle', '15', '--hold', '0', '--qpass', '0'])
    b.send('TORNFIX 1'); time.sleep(0.1)
    fd = os.open(os.path.join(b.d, 'fb.lock'), os.O_RDWR); lk = mmap.mmap(fd, 4096); os.close(fd)
    def lkset(i, v): lk[i * 4:i * 4 + 4] = struct.pack('<I', v & 0xffffffff)
    def lkget(i): return struct.unpack('<I', lk[i * 4:i * 4 + 4])[0]
    def rows(page, y0, y1, v):
        with open(b.shm, 'r+b') as f: f.seek(page * PAGE + y0 * W * 4); f.write(bytes([v, v, v, 255]) * (W * (y1 - y0)))
    rows(0, 0, H, 255); rows(1, 0, H, 255); b.send('P 0'); time.sleep(0.8)
    m = b.mark()
    lkset(1, int(time.monotonic() * 1000)); lkset(0, 1)
    rows(0, 1100, 1240, 0); b.send('P 0')                             # 键按下（黑），读的时候写方还拿着锁
    time.sleep(0.32)
    lkset(2, lkget(2) + 1); lkset(0, 0)
    rows(1, 970, 1010, 0); b.send('P 1')                              # 下一帧在第 1 页：字母出来、键松开（白）
    time.sleep(1.8)
    r, txt = b.refreshes(m)
    rd = [l for l in txt.splitlines() if 're-read rows' in l]
    check('lock timed out' in txt and len(rd) == 1, f'other page: torn, one re-read ({[l for l in txt.splitlines() if "torn read" in l]})')
    check(rd and 'of page 1 ' in rd[0] and 'nothing left to draw' in rd[0], f'other page: the re-read looks at the newest page and changes nothing ({rd})')
    m = b.mark(); b.send('P 1'); time.sleep(0.6)
    r2, _ = b.refreshes(m)
    check(len(r2) == 0, f'other page: the panel holds the newest frame ({[(x["y"], x["h"]) for x in r2]})')
    b.close(); lk.close()

    # S17 静默对账（#422 #423 #438 #439，KPW4 Mini：看完微信读书“想法”/“注”返回，有时整屏或一块没刷新，双指整屏刷新能恢复）：
    # 共享内存里已经是新画面，但这一块的刷新通知丢了 / 只报了别的行。屏幕安静约 0.5 秒后，显示桥把最新一帧和自己记的屏上内容
    # 比一次，只补刷差异区域（REAGL，不闪）；RECONCILE 0（旧行为，对照）：旧画面一直留着。正常连续翻页不多刷。
    # i.MX（STUB_IMX，KPW4 同路径），Y8 直通页和 RGBA 页都测。
    os.environ['STUB_IMX'] = '1'
    def rc_bridge(y8, extra=()):
        b = Bridge(binary, ['--mode', '0', '--settle', '15', '--hold', '0', '--qpass', '0'] + (['--y8', '1'] if y8 else []) + list(extra))
        y8f = os.path.join(b.d, 'fb.y8')
        if y8:
            with open(y8f, 'wb') as f: f.write(b'\xff' * (W * H))
            b.send('Y F'); time.sleep(0.8)
        def rows(y0, y1, v, x0=0, x1=W):
            with open(y8f if y8 else b.shm, 'r+b') as f:
                for y in range(y0, y1):
                    if y8: f.seek(y * W + x0); f.write(bytes([v]) * (x1 - x0))
                    else: f.seek((y * W + x0) * 4); f.write(bytes([v, v, v, 255]) * (x1 - x0))
        def text(y0, y1, seed, x0=40, x1=W - 40):
            """a page of text-like stripes (changes both ways from the last one)"""
            with open(y8f if y8 else b.shm, 'r+b') as f:
                for y in range(y0, y1):
                    v = 0 if (y + seed * 7) % 24 < 6 else 255
                    if y8: f.seek(y * W + x0); f.write(bytes([v]) * (x1 - x0))
                    else: f.seek((y * W + x0) * 4); f.write(bytes([v, v, v, 255]) * (x1 - x0))
        post = (lambda y0=None, y1=None: b.send('Y' if y0 is None else 'Y %d %d' % (y0, y1))) if y8 else \
               (lambda y0=None, y1=None: b.send('P 0' if y0 is None else 'P 0 %d %d' % (y0, y1)))
        return b, rows, text, post
    rcl = lambda txt: [l for l in txt.splitlines() if 'epd: reconcile' in l]
    rct = lambda l: int(l.split('] ')[0][1:])
    for y8 in (1, 0):
        tag = 'Y8 page (KPW4)' if y8 else 'RGBA page'
        for fix in (1, 0):
            print('== S17 reconcile, lost notice: %s, RECONCILE %d' % (tag, fix))
            b, rows, text, post = rc_bridge(y8)
            b.send('RECONCILE %d' % fix); time.sleep(0.1)
            # (1) 通知只报了底部几行：“想法”返回，整页其实变了（rows 100-1200 改了，只说 1300-1400）
            m = b.mark()
            b.send('TOUCH'); time.sleep(0.05)
            text(100, 1200, 3); rows(1300, 1400, 128); post(1300, 1400)
            t_post = time.monotonic()
            time.sleep(1.6); b.send('VERIFY'); time.sleep(0.3)
            r, txt = b.refreshes(m)
            rr = [l for l in rcl(txt) if '-> redraw' in l]
            gotp = [int(x) for x in re.findall(r'^\[(\d+)\] epd: got [YP]', txt, re.M)]
            if fix:
                check(len(rr) == 1 and 'Y rows 1300-1400' in rr[0] if y8 else len(rr) == 1 and 'P rows 1300-1400' in rr[0],
                      f'{tag}: rows missed by the notice: one reconcile redraw, logged with the last notice ({rr})')
                dt = rct(rr[0]) - gotp[-1] if rr and gotp else -1
                check(450 <= dt <= 1300, f'{tag}: reconcile about 0.5 s after the screen went quiet ({dt} ms after the frame)')
                fixr = [x for x in r if rr and x['t'] >= rct(rr[0])]
                check(fixr and all(not x['flash'] and x['wfm'] == WFM_REAGL for x in fixr) and all(x['y'] >= 96 and x['y'] + x['h'] <= 1208 for x in fixr),
                      f'{tag}: only the missed area, REAGL, no flash ({[(x["w"], x["h"], x["x"], x["y"], x["wfm"], x["flash"]) for x in fixr]})')
                check('panel picture matches' in txt, f'{tag}: the panel ends on the newest frame ({[l for l in txt.splitlines() if "verify" in l]})')
            else:
                check(not rr and 'px differ' in txt, f'{tag}: RECONCILE 0 (old behaviour, control): the old picture stays ({[l for l in txt.splitlines() if "verify" in l]})')
            # (2) 通知整个丢了：点了“返回”（TOUCH），应用画好了新画面，FIFO 上什么也没来
            m = b.mark()
            b.send('TOUCH'); time.sleep(0.1)
            text(0, H, 5)
            time.sleep(1.6); b.send('VERIFY'); time.sleep(0.3)
            r, txt = b.refreshes(m)
            rr = [l for l in rcl(txt) if '-> redraw' in l]
            if fix:
                check(len(rr) == 1 and 'panel picture matches' in txt,
                      f'{tag}: no notice at all after a tap: one reconcile redraw, the panel ends on the newest frame ({rr} {[l for l in txt.splitlines() if "verify" in l]})')
                check(not any(x['flash'] for x in r), f'{tag}: no flash ({[(x["h"], x["wfm"], x["flash"]) for x in r]})')
                # 每次安静只对一次：之后 2 秒没有动静，不再对账
                m = b.mark(); time.sleep(2.0)
                r, txt = b.refreshes(m)
                check(not rcl(txt) and not r, f'{tag}: once per quiet period: nothing more while the screen stays quiet ({rcl(txt)}, {len(r)} refreshes)')
            else:
                check(not rr and 'px differ' in txt, f'{tag}: RECONCILE 0 (control): the old picture stays')
            b.close()
        print('== S17 reconcile, normal page turns: %s' % tag)
        b, rows, text, post = rc_bridge(y8)
        # 这里只看对账：0.25 / 0.3 秒的翻页会和上一页碰撞，S20 碰撞补发另有用例（下面），这里关掉免得多出补发的刷新
        b.send('RECONCILE 1', 'COLLFIX 0'); time.sleep(0.1)
        m = b.mark(); n = 0
        for gap in (0.7, 0.3, 1.2, 0.6, 0.25, 1.0, 0.8):
            b.send('TOUCH', 'DIR 2'); time.sleep(0.03)
            n += 1; text(60, H - 60, 10 + n); post(60, H - 60)
            time.sleep(gap)
        time.sleep(1.2); b.send('VERIFY', 'STATS'); time.sleep(0.3)
        r, txt = b.refreshes(m)
        pages = [x for x in r if x['h'] >= 1000]
        rr = [l for l in rcl(txt) if '-> redraw' in l]
        chk = [l for l in rcl(txt) if 'panel matches' in l]
        st = [l for l in txt.splitlines() if 'epd: reconcile on checks=' in l]
        check(not rr and len(pages) == n and len(r) == n, f'{tag}: {n} page turns: {len(r)} refreshes, no reconcile redraw ({rr})')
        check(1 <= len(chk) <= 5 and 'panel picture matches' in txt, f'{tag}: checked only in the quiet gaps ({len(chk)} checks for {n} turns), panel matches')
        check(st and 'redrawn=0' in st[0], f'{tag}: STATS counts the checks ({st})')
        # 小变化（时钟）之后：大部分行只算哈希、不转换
        m = b.mark(); rows(1600, 1620, 0, 100, 200); post(1600, 1620); time.sleep(1.4)
        r, txt = b.refreshes(m)
        hb = [int(x) for x in re.findall(r'panel matches \((\d+) of \d+ rows by hash only', txt)]
        check(hb and hb[-1] >= H - 40, f'{tag}: after a small change most rows are checked by hash only ({hb} of {H})')
        b.close()

    # S20 碰撞补发（#422，KPW4 Mini 0.4.91：对账 0 次补刷但有 9 次 collision）：i.MX 上大块刷新发出去时和还在刷的区域部分重叠，
    # EPDC 重叠部分没更新。显示桥记下重叠区域，等那块的刷新做完，按屏上内容补发一次 REAGL（FULL，不闪），只补一次，
    # 补发不触发对账 / 再补发。S23b/S23c：还在刷的那块本身是大块质量波形刷新（两帧整屏换页的上一帧）、被 16 灰阶新刷新整个盖住时
    # 不补——模拟器上每翻一页多补一次整屏；还在刷的是 DU 小框时照旧补（部分重叠、盖住 93% 都补，见下面 S23c 用例）。COLLFIX 0（对照）：不补。
    cfl = lambda txt: [l for l in txt.splitlines() if 'epd: collision fix:' in l and 'not needed' not in l]
    for y8 in (1, 0):
        tag = 'Y8 page (KPW4)' if y8 else 'RGBA page'
        print('== S20/S23b collision fix: two-frame page turn, %s' % tag)
        b, rows, text, post = rc_bridge(y8)
        b.send('COLLFIX 1', 'RECONCILE 1'); time.sleep(0.1)
        # 翻一页，0.1 秒后（上一页还在面板上，灰阶 450 ms）同一块又来一帧：第二帧整个盖住第一帧
        m = b.mark()
        b.send('TOUCH', 'DIR 2'); time.sleep(0.03); text(60, H - 60, 21); post(60, H - 60)
        time.sleep(0.1)
        text(60, H - 60, 22); post(60, H - 60)
        time.sleep(2.0); b.send('VERIFY', 'STATS'); time.sleep(0.3)
        r, txt = b.refreshes(m)
        coll = [l for l in txt.splitlines() if 'epd: collision:' in l]
        st = [l for l in txt.splitlines() if 'epd: collfix ' in l]
        check(len(coll) == 1, f'{tag}: the second frame still collides with the first (logged: {coll})')
        check(not cfl(txt) and len(r) == 2, f'{tag}: two-frame page turn: covered, no collision fix, 2 refreshes ({len(r)}, {cfl(txt)})')
        check(st and 'fixes=0 ' in st[0] and 'covered=1 ' in st[0] and 'pending=0' in st[0], f'{tag}: STATS counts it as covered ({st})')
        check('panel picture matches' in txt and not [l for l in rcl(txt) if '-> redraw' in l], f'{tag}: the panel ends on the newest frame')
        # 连续三页快翻：都被下一页整个盖住，不补
        m = b.mark()
        for k in range(3):
            b.send('TOUCH', 'DIR 2'); time.sleep(0.03); text(60, H - 60, 30 + k); post(60, H - 60); time.sleep(0.12)
        time.sleep(2.2); b.send('STATS'); time.sleep(0.3)
        r, txt = b.refreshes(m)
        st = [l for l in txt.splitlines() if 'epd: collfix ' in l]
        check(not cfl(txt) and len(r) == 3 and st and 'fixes=0 ' in st[0], f'{tag}: three quick turns: no fix, 3 refreshes ({len(r)}, {st})')
        b.close()
        for fix in (1, 0):
            print('== S20/S23b collision fix: DU still on the panel, partly covered by a REAGL page, %s, COLLFIX %d' % (tag, fix))
            b, rows, text, post = rc_bridge(y8)
            b.send('COLLFIX %d' % fix, 'RECONCILE 1'); time.sleep(0.1)
            m = b.mark()
            rows(1300, 1400, 0, 100, 700); post(1300, 1400)            # 局部小变化（DU，260 ms）
            time.sleep(0.05)
            b.send('TOUCH'); text(60, 1350, 23); post(60, 1350)        # 大块 REAGL，只盖住 DU 那块的上半
            time.sleep(2.0); b.send('VERIFY', 'STATS'); time.sleep(0.3)
            r, txt = b.refreshes(m)
            coll = [l for l in txt.splitlines() if 'epd: collision:' in l]
            ff = cfl(txt)
            st = [l for l in txt.splitlines() if 'epd: collfix ' in l]
            du = [x for x in r if x['wfm'] == WFM_DU]
            big = [x for x in r if x['h'] >= 1000]
            check(len(du) >= 1 and len(big) == 1 and big[0]['wfm'] == WFM_REAGL and len(coll) == 1,
                  f'{tag}: a DU refresh, then a REAGL page that collides with it ({[(x["w"], x["h"], x["x"], x["y"], x["wfm"]) for x in r]}, {coll})')
            if fix:
                check(len(ff) == 1, f'{tag}: partly covered: one collision fix ({ff})')
                fixr = [x for x in r if ff and x['t'] >= rct(ff[0])]
                d, p = (du + [None])[0], (big + [None])[0]
                oy0, oy1 = (max(d['y'], p['y']), min(d['y'] + d['h'], p['y'] + p['h'])) if d and p else (0, H)
                ox0, ox1 = (max(d['x'], p['x']), min(d['x'] + d['w'], p['x'] + p['w'])) if d and p else (0, W)
                check(len(fixr) == 1 and fixr[0]['wfm'] == WFM_GC16 and fixr[0]['full'] and fixr[0]['flash'] and
                      fixr[0]['y'] <= oy0 and fixr[0]['y'] + fixr[0]['h'] >= oy1 and fixr[0]['x'] <= ox0 and fixr[0]['x'] + fixr[0]['w'] >= ox1 and
                      fixr[0]['h'] <= oy1 - oy0 + 16 and fixr[0]['w'] <= ox1 - ox0 + 16,
                      f'{tag}: only the overlap, resent once as GC16 FULL flash over 1-bit DU ({[(x["w"], x["h"], x["x"], x["y"], x["wfm"], x["full"], x["flash"]) for x in fixr]}, overlap {ox1 - ox0}x{oy1 - oy0}+{ox0}+{oy0})')
                dt = rct(ff[0]) - rct(coll[0]) if ff and coll else -1
                check(dt >= 400, f'{tag}: the fix waits until the refreshes of that area are done ({dt} ms after the collision)')
                check(st and 'fixes=1 gc16=1 ' in st[0] and 'covered=0 ' in st[0] and 'pending=0' in st[0], f'{tag}: STATS counts the GC16 fix ({st})')
                check('panel picture matches' in txt and not [l for l in rcl(txt) if '-> redraw' in l],
                      f'{tag}: the fix does not start a reconcile redraw, the panel ends on the newest frame')
                m = b.mark(); time.sleep(2.0)
                r, txt = b.refreshes(m)
                check(not r and not cfl(txt), f'{tag}: only once: nothing more while the screen stays quiet ({len(r)} refreshes)')
            else:
                check(not ff, f'{tag}: COLLFIX 0 (old behaviour, control): no fix ({ff})')
                check(st and 'collfix off fixes=0' in st[0], f'{tag}: STATS shows collfix off ({st})')
            b.close()
        # S23c：还在刷的是 DU 小框，被整页 REAGL 盖住 93%：照旧补，只补重叠那块（S23b 的“盖住 >= 90% 就不补”会漏掉）。
        # (a) 纵向 93%：DU 框 y 1500-1600，REAGL 页 y 0-1593；(b) #446 诊断包（KPW4 Mini 0.4.91，user-device
        # epd.log 第 6 次碰撞）原样：用户点的小框 584x141+480+258 DU，177 ms 后 976x1345+48+51 REAGL 盖住它 544 列（93%），
        # 4 秒后用户手动清屏
        for name, du_box, page, gap in (('small DU 93% covered by a REAGL page', (200, 1500, 600, 1600), (40, 0, W - 40, 1593), 0.05),
                                        ('#446 collision as logged', (480, 258, 1064, 399), (48, 51, 1024, 1396), 0.177 - 0.05)):
            print('== S23c collision fix: %s, %s' % (name, tag))
            b, rows, text, post = rc_bridge(y8)
            b.send('COLLFIX 1', 'RECONCILE 1'); time.sleep(0.1)
            m = b.mark()
            dx0, dy0, dx1, dy1 = du_box
            px0, py0, px1, py1 = page
            rows(dy0, dy1, 0, dx0, dx1); post(dy0, dy1)                  # 点了小框：DU
            time.sleep(gap)
            b.send('TOUCH'); text(py0, py1, 41, px0, px1)
            rows(py0, py0 + 1, 0, px0, px1); rows(py1 - 1, py1, 0, px0, px1)   # 首尾行也变，外框正好是这一页
            post(py0, py1)
            time.sleep(2.0); b.send('VERIFY', 'STATS'); time.sleep(0.3)
            r, txt = b.refreshes(m)
            coll = [l for l in txt.splitlines() if 'epd: collision:' in l]
            ff = cfl(txt)
            st = [l for l in txt.splitlines() if 'epd: collfix ' in l]
            du = [x for x in r if x['wfm'] == WFM_DU]
            big = [x for x in r if x['h'] >= 1000]
            rs = [(x["w"], x["h"], x["x"], x["y"], x["wfm"]) for x in r]
            check(len(du) >= 1 and len(big) == 1 and big[0]['wfm'] == WFM_REAGL and len(coll) == 1, f'{tag}: {name}: DU, then a REAGL page that collides ({rs}, {coll})')
            if du and big:
                d, p = du[0], big[0]
                ox0, ox1 = max(d['x'], p['x']), min(d['x'] + d['w'], p['x'] + p['w'])
                oy0, oy1 = max(d['y'], p['y']), min(d['y'] + d['h'], p['y'] + p['h'])
                cov = (ox1 - ox0) * (oy1 - oy0) * 100 // max(1, d['w'] * d['h'])
                check(88 <= cov < 100, f'{tag}: {name}: the page covers {cov}% of the DU box')
            else:
                ox0 = oy0 = 0; ox1, oy1 = W, H
            fixr = [x for x in r if ff and x['t'] >= rct(ff[0])]
            check(len(fixr) == 1 and len(ff) == 1 and fixr[0]['wfm'] == WFM_GC16 and fixr[0]['full'] and fixr[0]['flash'] and
                  fixr[0]['x'] <= ox0 and fixr[0]['x'] + fixr[0]['w'] >= ox1 and fixr[0]['y'] <= oy0 and fixr[0]['y'] + fixr[0]['h'] >= oy1 and
                  fixr[0]['w'] <= ox1 - ox0 + 16 and fixr[0]['h'] <= oy1 - oy0 + 16,
                  f'{tag}: {name}: fixed once, only the overlap {ox1 - ox0}x{oy1 - oy0}+{ox0}+{oy0}, GC16 FULL flash ({ff}, {[(x["w"], x["h"], x["x"], x["y"], x["wfm"], x["flash"]) for x in fixr]})')
            check(st and 'fixes=1 gc16=1 ' in st[0] and 'covered=0 ' in st[0] and 'pending=0' in st[0], f'{tag}: {name}: STATS counts the GC16 fix, nothing counted as covered ({st})')
            check('panel picture matches' in txt, f'{tag}: {name}: the panel ends on the newest frame')
            b.close()
    # S25（#473）：被盖住的是非 1-bit（例如小块 GL16）时，collfix 仍保留 REAGL 不闪（gc16=0）
    print('== S25 collision fix: small non-1bit GL16 partly covered by REAGL stays REAGL (no flash)')
    b, rows, text, post = rc_bridge(1)
    b.send('COLLFIX 1', 'RECONCILE 1', 'SET 1.0 0 0 0 1 40'); time.sleep(0.6)
    m = b.mark()
    rows(1300, 1400, 0, 100, 700); post(1300, 1400)            # 小块 GL16（wfm_cls == 2，非 1-bit）
    time.sleep(0.05)
    b.send('SET 1.0 0 0 0 0 40', 'TOUCH'); text(60, 1350, 25); post(60, 1350)  # 大块 REAGL 部分盖住小块 GL16
    time.sleep(2.0); b.send('VERIFY', 'STATS'); time.sleep(0.3)
    r, txt = b.refreshes(m)
    ff = cfl(txt)
    st = [l for l in txt.splitlines() if 'epd: collfix ' in l]
    fixr = [x for x in r if ff and x['t'] >= rct(ff[0])]
    check(len(ff) == 1 and len(fixr) == 1 and fixr[0]['wfm'] == WFM_REAGL and fixr[0]['full'] and not fixr[0]['flash'],
          f'S25 non-1bit collision fix stays REAGL no flash ({ff}, {[(x["w"], x["h"], x["wfm"], x["full"], x["flash"]) for x in fixr]})')
    check(st and 'fixes=1 gc16=0 ' in st[0] and 'pending=0' in st[0], f'S25 non-1bit collision fix STATS gc16=0 ({st})')
    b.close()
    # #509（KV 微信读书翻页完再闪一下）：正常翻页（DIR 13）盖住 1-bit DU 点击反馈小框时，collfix 降级为无闪 REAGL（gc16=0）
    print('== #509 page-turn collision fix: 1-bit tap DU covered by DIR 13 page turn stays REAGL (no flash)')
    b, rows, text, post = rc_bridge(1)
    b.send('COLLFIX 1', 'RECONCILE 1'); time.sleep(0.1)
    m = b.mark()
    rows(1300, 1400, 0, 700, 1000); post(1300, 1400)           # 点按右半边翻页产生的小 1-bit DU 反馈框
    time.sleep(0.05)
    b.send('DIR 13'); text(60, 1350, 27); post(60, 1350)       # 紧接着整页 REAGL 翻页盖住它
    time.sleep(2.0); b.send('VERIFY', 'STATS'); time.sleep(0.3)
    r, txt = b.refreshes(m)
    ff = cfl(txt)
    st = [l for l in txt.splitlines() if 'epd: collfix ' in l]
    fixr = [x for x in r if ff and x['t'] >= rct(ff[0])]
    check(len(ff) == 1 and len(fixr) == 1 and fixr[0]['wfm'] == WFM_REAGL and fixr[0]['full'] and not fixr[0]['flash'],
          f'#509 DIR 13 page-turn collision fix stays REAGL no flash ({ff}, {[(x["w"], x["h"], x["wfm"], x["full"], x["flash"]) for x in fixr]})')
    check(st and 'fixes=1 gc16=0 ' in st[0] and 'pending=0' in st[0], f'#509 DIR 13 page-turn collision fix STATS gc16=0 ({st})')
    b.close()
    # 不碰撞的翻页（间隔 0.7 秒）：不补发
    print('== S20 collision fix: page turns without collision')
    b, rows, text, post = rc_bridge(1)
    m = b.mark()
    for k in range(4):
        b.send('TOUCH', 'DIR 2'); time.sleep(0.03); text(60, H - 60, 40 + k); post(60, H - 60); time.sleep(0.7)
    time.sleep(0.8)
    r, txt = b.refreshes(m)
    check(len(r) == 4 and not cfl(txt) and 'epd: collision:' not in txt, f'4 turns 0.7 s apart: 4 refreshes, no collision, no fix ({len(r)})')
    # 碰撞的小刷新（不是大块）：不补发
    m = b.mark()
    rows(800, 850, 0, 600, 660); post(800, 850); time.sleep(0.05)
    rows(800, 850, 128, 600, 660); post(800, 850); time.sleep(1.5)
    r, txt = b.refreshes(m)
    check(not cfl(txt), f'small overlapping refreshes: no collision fix ({len(r)} refreshes)')
    b.close()

    # S23 现场记录（#422 #446 #451 #452）：宿主发 FULL T（双指轻点）/ FULL U（别的手势绑的整屏刷新）时，显示桥先把之前 3 秒的
    # 帧通知 / 刷新 / 对账 / 碰撞记录、当时的状态和一次 VERIFY 写进日志，再整屏闪刷；STATS 有 twofinger= / userfull=。
    # 普通的 FULL（开机、醒来、诊断）不记。
    print('== S23 two-finger refresh: what happened before goes into the log')
    b, rows, text, post = rc_bridge(1)
    m = b.mark()
    b.send('TOUCH', 'DIR 2'); time.sleep(0.03); text(60, H - 60, 61); post(60, H - 60); time.sleep(1.5)
    rows(1300, 1400, 0, 100, 300); post(1300, 1400); time.sleep(0.3)
    b.send('FULL T'); time.sleep(0.6)
    r, txt = b.refreshes(m)
    lines = txt.splitlines()
    hd = [i for i, l in enumerate(lines) if 'epd: twofinger #1 (two-finger tap)' in l]
    dump = []
    if hd:
        for l in lines[hd[0] + 1:]:
            if not l.startswith('  -'): break
            dump.append(l)
    check(hd and re.search(r'what happened in the 3000 ms before, \d+ events', lines[hd[0]]), f'FULL T: a dump header ({lines[hd[0]] if hd else None})')
    check(any('frame Y rows 60-' in l for l in dump) and any('frame Y rows 1300-1400' in l for l in dump),
          f'FULL T: both frame notices are in the dump ({[l for l in dump if "frame" in l]})')
    check(any(' refresh ' in l and 'wfm=' in l for l in dump) and any('touch' in l for l in dump) and any('reconcile: match' in l for l in dump),
          f'FULL T: refreshes, the touch and the reconcile are in the dump ({len(dump)} lines)')
    st = [l for l in lines if 'epd: twofinger state:' in l]
    vf = [l for l in lines if 'epd: verify page=' in l]
    check(st and vf and 'panel picture matches' in vf[0], f'FULL T: state line and a VERIFY before the refresh ({st} {vf})')
    full_after = [x for x in r if x['flash'] and x['w'] == W and x['h'] == H]
    check(len(full_after) == 1 and hd and vf and lines.index(vf[0]) < max(i for i, l in enumerate(lines) if REF.match(l) and ' FLASH' in l),
          f'FULL T: then one full flash ({len(full_after)})')
    # 3 秒以前的不记；FULL U 单独计数；普通 FULL 不记
    time.sleep(3.3)
    m = b.mark(); b.send('FULL U'); time.sleep(0.6); b.send('FULL'); time.sleep(0.6); b.send('STATS'); time.sleep(0.3)
    r, txt = b.refreshes(m)
    lines = txt.splitlines()
    hd = [l for l in lines if 'epd: twofinger #' in l]
    check(len(hd) == 1 and '#1 (full refresh by a gesture)' in hd[0], f'FULL U: one dump, counted apart; plain FULL: none ({hd})')
    i0 = lines.index(hd[0]) if hd else 0
    old = [l for l in lines[i0 + 1:] if l.startswith('  -') and 'frame' in l]
    check(hd and not old, f'FULL U: frames from more than 3 s ago are left out ({old})')
    st = [l for l in lines if 'epd: twofinger=' in l]
    check(st and 'twofinger=1 userfull=1 ' in st[0] and 'closefix on ' in st[0], f'STATS: twofinger=1 userfull=1 ({st})')
    check(len([x for x in r if x['flash'] and x['h'] == H]) == 2, 'FULL U and FULL: both flash the whole screen')
    b.close()

    # S23 回到前一屏补刷（CLOSEFIX，i.MX）：打开“想法”（一大块变了）、看一会儿、关掉（屏幕换回原来那页）。对账 0 差异，
    # 但屏幕换回了前一屏：按屏上内容整屏补发一次 REAGL（FULL，不闪），只一次。CLOSEFIX 0（对照）：不补。
    czl = lambda txt: [l for l in txt.splitlines() if 'epd: close fix:' in l and 'not needed' not in l]
    for y8 in (1, 0):
        tag = 'Y8 page (KPW4)' if y8 else 'RGBA page'
        for fix in (1, 0):
            print('== S23 close fix: %s, CLOSEFIX %d' % (tag, fix))
            b, rows, text, post = rc_bridge(y8)
            b.send('CLOSEFIX %d' % fix); time.sleep(0.1)
            # 阅读页 A（先刷白：RGBA 的起始画面是整行的条纹，和 text(…, 1) 一样，整行一个颜色的行不算“有内容”）
            b.send('TOUCH'); rows(0, H, 255); text(0, H, 1); post(); time.sleep(1.6)
            m = b.mark()
            b.send('TOUCH'); text(300, 1400, 2); post(300, 1400); time.sleep(1.6)      # 打开“想法”：B 盖住中间一大块
            b.send('TOUCH'); text(300, 1400, 1); post(300, 1400); time.sleep(1.8)      # 关掉：换回 A
            b.send('VERIFY', 'STATS'); time.sleep(0.3)
            r, txt = b.refreshes(m)
            cz = czl(txt)
            st = [l for l in txt.splitlines() if 'epd: twofinger=' in l]
            rr = [l for l in rcl(txt) if '-> redraw' in l]
            if fix:
                check(len(cz) == 1 and 'back to the screen 1 before' in cz[0] and 'partial REAGL once' in cz[0], f'{tag}: closing the page: one close fix partial REAGL ({cz})')
                fixr = [x for x in r if cz and x['t'] >= rct(cz[0]) and x['w'] == W and x['h'] == H]
                check(len(fixr) == 1 and fixr[0]['w'] == W and fixr[0]['h'] == H and fixr[0]['wfm'] == WFM_REAGL and not fixr[0]['full'] and not fixr[0]['flash'],
                      f'{tag}: the whole screen, REAGL PARTIAL (full=0, flash=0), no white flash ({[(x["w"], x["h"], x["wfm"], x["full"], x["flash"]) for x in fixr]})')
                check(len(r) == 3 and not rr and 'panel picture matches' in txt, f'{tag}: open + close + one fix = 3 refreshes, no reconcile redraw ({len(r)})')
                check(st and 'fixes=1 ' in st[0], f'{tag}: STATS counts the close fix ({st})')
                m = b.mark(); time.sleep(2.0)
                r, txt = b.refreshes(m)
                check(not r and not czl(txt), f'{tag}: only once: nothing more while the screen stays quiet ({len(r)} refreshes)')
                # FB #451/#452/#429/#426/#495/#497/#499/#516/#519/#522：CZ_GAP_MS 为 3.5 秒，4 秒后连续第二次开/关窗口仍触发 CLOSEFIX 无闪局部 REAGL (full=0, flash=0)
                time.sleep(1.0)
                m = b.mark()
                b.send('TOUCH'); text(300, 1400, 2); post(300, 1400); time.sleep(1.4)
                b.send('TOUCH'); text(300, 1400, 1); post(300, 1400); time.sleep(0.95)
                r, txt = b.refreshes(m)
                cz2 = czl(txt)
                fixr2 = [x for x in r if cz2 and x['t'] >= rct(cz2[0]) and x['w'] == W and x['h'] == H]
                check(len(cz2) == 1 and 'partial REAGL once' in cz2[0] and len(fixr2) == 1 and fixr2[0]['w'] == W and fixr2[0]['h'] == H and fixr2[0]['wfm'] == WFM_REAGL and not fixr2[0]['full'] and not fixr2[0]['flash'] and len(r) == 3,
                      f'{tag}: open / close again after 4 s: second CLOSEFIX partial REAGL fires ({len(r)} refreshes, fixr2={[(x["w"], x["h"], x["wfm"], x["full"], x["flash"]) for x in fixr2]}, {cz2})')
                # S23b：3.5 秒内再开再关：不再补（来回切换的画面不会每次都补整屏）
                m = b.mark()
                b.send('TOUCH'); text(300, 1400, 2); post(300, 1400); time.sleep(0.85)
                b.send('TOUCH'); text(300, 1400, 1); post(300, 1400); time.sleep(1.2)
                r, txt = b.refreshes(m)
                check(not czl(txt) and len(r) == 2 and 'fixed a moment ago: not needed' in txt,
                      f'{tag}: open / close again within 3.5 s: no third fix ({len(r)} refreshes, {czl(txt)})')
            else:
                check(not cz and len(r) == 2, f'{tag}: CLOSEFIX 0 (control): no fix, 2 refreshes ({len(r)})')
                check(st and 'closefix off' in st[0], f'{tag}: STATS shows closefix off ({st})')
            b.close()
    # 正常往后翻页（每页都是新的）、小变化：不补
    # S25 DARKFLASH（i.MX，#451 / #473）：一大块深色（气泡 / 面板）关掉、变回浅色的那一次刷新，这一块用 GC16 FULL 发一次（只闪这一块）；
    # DARKFLASH 0（对照）不闪；3 秒内不做第二次；普通翻页、翻页手势后的深变浅（漫画翻页）不算。
    dfl = lambda txt: [l for l in txt.splitlines() if 'epd: dark flash:' in l]
    for y8 in (1, 0):
        tag = 'Y8 page (KPW4)' if y8 else 'RGBA page'
        for on in (1, 0):
            print('== S25 dark flash: %s, DARKFLASH %d' % (tag, on))
            b, rows, text, post = rc_bridge(y8)
            b.send('DARKFLASH %d' % on, 'CLOSEFIX 0'); time.sleep(0.1)
            b.send('TOUCH'); rows(0, H, 255); text(0, H, 1); post(); time.sleep(1.6)
            b.send('TOUCH'); rows(300, 1400, 0x20); post(300, 1400); time.sleep(1.6)       # 深色面板盖住中间一大块
            m = b.mark()
            b.send('TOUCH'); rows(300, 1400, 255); text(300, 1400, 1); post(300, 1400); time.sleep(1.8)   # 关掉：这一块变回浅色的字
            b.send('STATS'); time.sleep(0.3)
            r, txt = b.refreshes(m)
            d = dfl(txt)
            fl = [x for x in r if x['wfm'] == WFM_GC16 and x['full'] and x['flash']]
            if on:
                check(len(d) == 1, f'{tag}: closing a large dark panel: one dark flash ({d})')
                check(len(fl) == 1 and fl[0]['h'] < H and fl[0]['y'] >= 200 and fl[0]['y'] + fl[0]['h'] <= 1500,
                      f'{tag}: GC16 FULL on that area only, not the whole screen ({[(x["w"], x["h"], x["y"], x["wfm"], x["full"], x["flash"]) for x in r]})')
                check('darkflash on fixes=1 ' in txt, f'{tag}: STATS counts it')
                b.send('TOUCH'); rows(300, 1400, 0x20); post(300, 1400); time.sleep(0.7)
                m2 = b.mark()
                b.send('TOUCH'); rows(300, 1400, 255); text(300, 1400, 1); post(300, 1400); time.sleep(1.2)
                r2, t2 = b.refreshes(m2)
                check(not dfl(t2) and not [x for x in r2 if x['flash']], f'{tag}: again within 3 s: no second flash ({dfl(t2)})')
            else:
                check(not d and not fl, f'{tag}: DARKFLASH 0 (control): no flash ({[(x["h"], x["wfm"], x["flash"]) for x in r]})')
            b.close()
    print('== S25 dark flash: page turns')
    b, rows, text, post = rc_bridge(1)
    b.send('CLOSEFIX 0'); time.sleep(0.1)
    m = b.mark()
    for i in range(5):
        b.send('TOUCH'); text(0, H, 2 + i); post(); time.sleep(0.9)
    r, txt = b.refreshes(m)
    check(not dfl(txt) and not [x for x in r if x['flash']], f'5 pages of text: no dark flash ({dfl(txt)})')
    b.send('TOUCH'); rows(0, H, 0x20); post(); time.sleep(3.3)                             # 一页深色的图
    m = b.mark()
    b.send('TOUCH', 'DIR 2'); rows(0, H, 255); text(0, H, 9); post(); time.sleep(1.3)      # 翻页手势翻到一页字
    r, txt = b.refreshes(m)
    check(not dfl(txt), f'dark page -> text page by a page-turn gesture: no dark flash ({dfl(txt)})')
    b.send('TOUCH'); rows(0, H, 0x20); post(); time.sleep(3.3)
    m = b.mark()
    b.send('TOUCH'); rows(0, H, 255); text(0, H, 3); post(); time.sleep(1.3)               # 不是翻页（点按 / 返回）：整屏深变浅
    r, txt = b.refreshes(m)
    check(len(dfl(txt)) == 1, f'dark screen -> text without a page turn: one dark flash ({dfl(txt)})')
    b.close()

    # #541 遮罩帧（DIMFRAME）：整屏被半透明遮罩盖成中灰的那一帧原样显示（不加对比度 / 加黑）；一页字不算；DIMFRAME 0（对照）不判。
    diml = lambda txt: [l for l in txt.splitlines() if 'epd: dim frame' in l]
    for on in (1, 0):
        print('== #541 dim frame: DIMFRAME %d' % on)
        b, rows, text, post = rc_bridge(1)
        b.send('DIMFRAME %d' % on, 'DARKEN 1', 'CLOSEFIX 0', 'DARKFLASH 0'); time.sleep(0.3)
        m = b.mark()
        b.send('TOUCH'); rows(0, H, 255); text(0, H, 1); post(); time.sleep(1.2)
        _, txt = b.refreshes(m)
        check(not diml(txt), f'a page of text is not a dim frame ({diml(txt)})')
        m = b.mark()
        b.send('TOUCH'); rows(0, H, 0x80); post(); time.sleep(1.2)                          # 遮罩：整屏中灰
        _, txt = b.refreshes(m)
        if on:
            check(len(diml(txt)) == 1 and 'dim frame on' in diml(txt)[0], f'whole screen mid gray: dim frame on ({diml(txt)})')
            m = b.mark()
            b.send('TOUCH'); rows(0, H, 255); text(0, H, 2); post(); time.sleep(1.2)       # 遮罩关掉
            _, txt = b.refreshes(m)
            check(len(diml(txt)) == 1 and 'dim frame off' in diml(txt)[0], f'back to a page of text: dim frame off ({diml(txt)})')
        else:
            check(not diml(txt), f'DIMFRAME 0 (control): not detected ({diml(txt)})')
        b.close()

    print('== S23 close fix: normal page turns and small changes')
    b, rows, text, post = rc_bridge(1)
    m = b.mark(); n = 0
    for gap in (1.2, 0.8, 1.5, 0.7, 1.2):
        b.send('TOUCH', 'DIR 2'); time.sleep(0.03)
        n += 1; text(60, H - 60, 70 + n); post(60, H - 60); time.sleep(gap)
    for k in range(3):
        rows(1600, 1620, k * 100, 100, 200); post(1600, 1620); time.sleep(1.2)
    r, txt = b.refreshes(m)
    check(not czl(txt) and len(r) == n + 3 and not any(x['w'] == W and x['h'] == H for x in r),
          f'{n} page turns + 3 small changes: {len(r)} refreshes, no close fix, no whole-screen refresh ({czl(txt)})')
    b.close()
    # #519/#522：往返翻页（往前翻页回到前 1 屏 / 前 3 屏）：不误触发 CLOSEFIX
    print('== #519/#522 close fix: backward page turns must not trigger close fix')
    b, rows, text, post = rc_bridge(1)
    m = b.mark()
    for d, pg in ((2, 91), (2, 92), (2, 93), (3, 92), (13, 91)):
        b.send('TOUCH', f'DIR {d}'); time.sleep(0.03)
        text(60, H - 60, pg); post(60, H - 60); time.sleep(1.4)
    r, txt = b.refreshes(m)
    check(not czl(txt) and len(r) == 5 and 'normal page turn: not needed' in txt and not any(x['w'] == W and x['h'] == H for x in r),
          f'#519/#522 forward+backward page turns (1 and 3 screens back): 5 refreshes, no close fix ({len(r)}, {czl(txt)})')
    b.close()
    # S23d（#589）：开着翻页动画（i.MX 分条滑动）时往返翻页也不能触发。带动画的整页变化走提前返回的分支，
    # 以前那里 frame_big 还没算，这种翻页永远不算“正常翻页”
    print('== S23d close fix: backward page turns with the page-turn animation on (imx-swipe)')
    b, rows, text, post = rc_bridge(1)
    b.send('ANIM 2 2 12 45'); time.sleep(0.2)
    m = b.mark()
    for d, pg in ((2, 91), (2, 92), (2, 93), (3, 92), (13, 91), (2, 92), (3, 91)):
        b.send('TOUCH', f'DIR {d}'); time.sleep(0.03)
        text(60, H - 60, pg); post(60, H - 60); time.sleep(1.6)
    r, txt = b.refreshes(m)
    sw = [l for l in txt.splitlines() if 'imx-swipe' in l]
    check(len(sw) >= 5, f'S23d: the page turns were animated ({len(sw)} imx-swipe lines)')
    check(not czl(txt) and 'normal page turn: not needed' in txt,
          f'S23d: animated forward+backward page turns: no close fix ({czl(txt)})')
    # 对照：没有翻页手势的整页往返（开、关一个整屏页面）照旧补一次。先等上一次翻页手势过期（TURN_ANIM_MS = 2 秒）
    time.sleep(1.0)
    m = b.mark()
    b.send('TOUCH'); time.sleep(0.03); text(60, H - 60, 95); post(60, H - 60); time.sleep(1.6)
    b.send('TOUCH'); time.sleep(0.03); text(60, H - 60, 91); post(60, H - 60); time.sleep(1.6)
    r, txt = b.refreshes(m)
    check(len(czl(txt)) == 1, f'S23d control: a whole page opened and closed without a turn gesture still gets one close fix ({czl(txt)})')
    b.close()
    # #642（KPW3 开着翻页动画翻几页就有残影、字粗细不匀）：分条动画以前每条都是 PARTIAL，灰度最准档还是 GL16，残影要等按页数闪刷才清。
    # 现在每条和不开动画的翻页一样是 REAGL FULL（不闪）；反色页面还是 PARTIAL（FULL 会整屏闪）；最快档还是 DU。
    print('== #642 imx-swipe strips use the same waveform as a normal page turn')
    for args, wf, full, what in (([], WFM_REAGL, 1, 'balanced'), (['--mode', '1'], WFM_REAGL, 1, 'best gray'),
                                 (['--mode', '2'], WFM_DU, 0, 'fastest'), (['--invert', '1'], WFM_GL16, 0, 'inverted')):
        b, rows, text, post = rc_bridge(1, args)
        b.send('ANIM 2 2 12 45'); time.sleep(0.2)
        m = b.mark()
        for pg in (91, 92, 93):
            b.send('TOUCH', 'DIR 2'); time.sleep(0.03)
            text(60, H - 60, pg); post(60, H - 60); time.sleep(1.2)
        r, txt = b.refreshes(m)
        L = txt.splitlines(); st = []
        for i, l in enumerate(L):
            if 'imx-swipe' in l:
                st += [x for x in L[i + 1:i + 12] if x.startswith('stub: wfm=')][:6]
        ok = [x for x in st if f'wfm={int(wf)} ' in x + ' ' and f'full={full}' in x]
        check(len(st) >= 12 and len(ok) == len(st), f'#642 {what}: {len(ok)} of {len(st)} strips are wfm={int(wf)} full={full} ({sorted(set(st))})')
        check(not any(x['flash'] for x in r), f'#642 {what}: no flashing refresh')
        b.close()
    # 切口都在 8 的倍数上（驱动把每块按 8 对齐放大，叠上还在刷的邻条时 REAGL 整条丢掉），而且拼起来正好是整屏
    os.environ['STUB_RECT'] = '1'
    for mode_n, what in ((2, 'left'), (4, 'up'), (5, 'down')):
        b, rows, text, post = rc_bridge(1)
        b.send('ANIM %d 2 14 45' % mode_n); time.sleep(0.2)
        m = b.mark()
        b.send('TOUCH', 'DIR 2'); time.sleep(0.03); text(60, H - 60, 91); post(60, H - 60); time.sleep(1.2)
        r, txt = b.refreshes(m)
        L = txt.splitlines(); k = next((i for i, l in enumerate(L) if 'imx-swipe' in l), None)
        rc = [tuple(int(v) for v in re.findall(r'\d+', l)) for l in L[k + 1:] if l.startswith('stub: rect')][:7] if k is not None else []
        check(len(rc) == 7 and all(v % 8 == 0 for q in rc for v in q[2:]) and sum(q[0] * q[1] for q in rc) == max(x['w'] * x['h'] for x in r),
              f'#642 {what}: strips start on multiples of 8 and add up to the page ({rc})')
        b.close()
    del os.environ['STUB_RECT']
    # S23e（走查 12-24，kv-5136）：往回翻的那一次正好轮到“数页立刻全刷”（page-count flash now）时，全刷完约半秒又补了一次。
    # 那条分支推帧时 frame_big 也还没算，和 S23d 同理
    print('== S23e close fix: a backward page turn that gets the page-count flash')
    b, rows, text, post = rc_bridge(1, ['--flash', '3'])
    m = b.mark()
    for d, pg in ((2, 91), (2, 92), (2, 93), (3, 92), (2, 93), (3, 92), (2, 93), (3, 92), (2, 93), (3, 92), (2, 93), (3, 92)):
        b.send('TOUCH', f'DIR {d}'); time.sleep(0.03)
        text(60, H - 60, pg); post(60, H - 60); time.sleep(1.3)
    r, txt = b.refreshes(m)
    nfl = txt.count('page-count flash now')
    check(nfl >= 2, f'S23e: the counted pages were flashed at once ({nfl} times; fewer means this case no longer exercises that branch)')
    check(not czl(txt), f'S23e: no close fix after a page-count flash on a back-and-forth turn ({czl(txt)})')
    b.close()
    # in=N（#614）：大面积刷新（>= 1/3 屏）的日志行尾写“开始推送时距最近一次手指落下 / 翻页手势多少毫秒”，
    # 诊断包里才看得出点了以后多久出画面；小块刷新不写
    print('== in=N: a large refresh says how long after the last input it started')
    b, rows, text, post = rc_bridge(1)
    b.send('TOUCH'); text(0, H, 1); post(); time.sleep(1.6)
    m = b.mark()
    b.send('TOUCH', 'DIR 2'); time.sleep(0.25)
    text(60, H - 60, 71); post(60, H - 60); time.sleep(1.5)
    r, txt = b.refreshes(m)
    ins = [int(mm.group(1)) for l in txt.splitlines() if REF.match(l) for mm in [re.search(r' in=(\d+)$', l)] if mm]
    check(len(ins) >= 1 and 200 <= ins[0] <= 1500, f'a page drawn 250 ms after a turn gesture is logged with in=N of about that ({ins})')
    m = b.mark()
    text(700, 760, 5, 300, 500); post(700, 760); time.sleep(1.2)
    r, txt = b.refreshes(m)
    check(len(r) >= 1 and ' in=' not in txt, f'a small block is logged without in=N ({len(r)} refreshes)')
    # NOFLIP 也记一行：诊断包里才分得清“这次大面积变化为什么不算翻页”（Mini 协议页底部按钮，走查 0.4.120）
    m = b.mark(); b.send('TOUCH', 'NOFLIP 1500'); time.sleep(0.4)
    _, txt = b.refreshes(m)
    check('epd: NOFLIP 1500' in txt, 'a NOFLIP command is logged')
    b.close()
    # S23b（模拟器 kv-5136 微信读书登录页）：中间一块（很多行、但不到 1/3 屏）在两种画面之间来回换：不补
    print('== S23b close fix: a block that flips between two pictures')
    b, rows, text, post = rc_bridge(1)
    b.send('TOUCH'); text(0, H, 1); post(); time.sleep(1.6)
    m = b.mark()
    for k in range(5):
        text(200, 1400, 2 + (k & 1), 300, 760); post(200, 1400); time.sleep(1.6)
    r, txt = b.refreshes(m)
    check(not czl(txt) and len(r) == 5, f'a 460x1200 block flipping 5 times: 5 refreshes, no close fix ({len(r)}, {czl(txt)})')
    b.close()
    # #482（KO3 Zelda EPDC，g_no_hwdither=1）：两帧近全屏 REAGL 185 ms 内碰撞时不豁免，collfix 在旧刷新结束后补刷一次
    print('== #482 Zelda EPDC: two large REAGL frames colliding must run collfix once')
    os.environ['STUB_ZELDA'] = '1'
    b, rows, text, post = rc_bridge(1)
    b.send('COLLFIX 1', 'RECONCILE 1'); time.sleep(0.1)
    m = b.mark()
    b.send('TOUCH', 'DIR 2'); time.sleep(0.03); text(60, H - 60, 51); post(60, H - 60)
    time.sleep(0.18)
    text(60, H - 60, 52); post(60, H - 60)
    time.sleep(2.0); b.send('VERIFY', 'STATS'); time.sleep(0.3)
    r, txt = b.refreshes(m)
    ff = cfl(txt)
    st = [l for l in txt.splitlines() if 'epd: collfix ' in l]
    check(len(ff) == 1 and st and 'fixes=1 gc16=0 ' in st[0] and 'covered=0 ' in st[0],
          f'#482 Zelda REAGL+REAGL collision triggers 1 REAGL collfix ({ff}, {st})')
    check('panel picture matches' in txt, '#482 Zelda panel ends on newest frame')
    b.close()
    del os.environ['STUB_ZELDA']

    # S31（#667 / #668，KPW4 Mini 0.4.125）：4.1 内核的 EPDC v2 驱动遇到碰撞会把整次 REAGL 丢掉（只重发碰撞外框），
    # 所以在这种驱动上 REAGL 发出去时和还在刷的区域有重叠就改用 GL16。VD_EPD_REAGLCOLL=1 强制开（测试机不是 4.1 内核），
    # =0 / 不设 = 旧行为（上面的用例都是这样跑的）。
    for on in (1, 0):
        print('== S31 REAGL collision guard: DU still on the panel, then a REAGL page over it, VD_EPD_REAGLCOLL=%d' % on)
        os.environ['VD_EPD_REAGLCOLL'] = str(on)
        b, rows, text, post = rc_bridge(1)
        b.send('COLLFIX 1', 'RECONCILE 1'); time.sleep(0.1)
        m = b.mark()
        rows(1300, 1400, 0, 100, 700); post(1300, 1400)            # 按钮按下的小块（DU）
        time.sleep(0.05)
        b.send('TOUCH'); text(60, 1350, 23); post(60, 1350)        # 整页，DU 还没刷完
        time.sleep(2.0); b.send('STATS'); time.sleep(0.3)
        r, txt = b.refreshes(m)
        big = [x for x in r if x['h'] >= 1000]
        gl = [l for l in txt.splitlines() if 'epd: reagl -> gl16:' in l]
        st = [l for l in txt.splitlines() if 'epd: reaglcoll ' in l]
        if on:
            check(len(big) == 1 and big[0]['wfm'] == WFM_GL16 and big[0]['full'] and not big[0]['flash'] and len(gl) == 1,
                  f'S31 on: the page that collides goes out as GL16 FULL, no flash ({[(x["w"], x["h"], x["wfm"], x["full"], x["flash"]) for x in big]}, {gl})')
            check(st and 'reaglcoll on gl16=1' in st[0], f'S31 on: STATS counts it ({st})')
            check(len(cfl(txt)) == 1, f'S31 on: the collision fix of the overlap still runs once ({cfl(txt)})')
            # 不碰撞的翻页照旧 REAGL
            m = b.mark()
            for k in range(3):
                b.send('TOUCH', 'DIR 2'); time.sleep(0.03); text(60, H - 60, 60 + k); post(60, H - 60); time.sleep(0.9)
            r, txt = b.refreshes(m)
            big = [x for x in r if x['h'] >= 1000]
            check(len(big) == 3 and all(x['wfm'] == WFM_REAGL for x in big) and 'reagl -> gl16' not in txt,
                  f'S31 on: page turns that do not collide stay REAGL ({[(x["h"], x["wfm"]) for x in big]})')
            # 运行中 REAGLCOLL 0：回到旧行为
            b.send('REAGLCOLL 0'); time.sleep(1.2)
            m = b.mark()
            rows(1300, 1400, 0, 100, 700); post(1300, 1400)
            time.sleep(0.05)
            b.send('TOUCH'); text(60, 1350, 29); post(60, 1350)
            time.sleep(1.8)
            r, txt = b.refreshes(m)
            big = [x for x in r if x['h'] >= 1000]
            check(len(big) == 1 and big[0]['wfm'] == WFM_REAGL and 'reagl -> gl16' not in txt,
                  f'S31: REAGLCOLL 0 at run time: REAGL again ({[(x["h"], x["wfm"]) for x in big]})')
        else:
            check(len(big) == 1 and big[0]['wfm'] == WFM_REAGL and not gl,
                  f'S31 off (control): the page stays REAGL ({[(x["w"], x["h"], x["wfm"]) for x in big]}, {gl})')
            check(st and 'reaglcoll off gl16=0' in st[0], f'S31 off: STATS shows it off ({st})')
        b.close()
    del os.environ['VD_EPD_REAGLCOLL']
    del os.environ['STUB_IMX']
    # #486（KT5 MT8110 4.9.77）：MTK 上 --swipe soft / SWIPEOK soft 启用软件分条翻页动画（epd: soft-swipe）
    print('== #486 MTK soft-swipe (--swipe soft / SWIPEOK soft): software strip-wipe page turn')
    b, rows, text, post = rc_bridge(1)
    b.send('SWIPEOK soft', 'ANIM 2 2 12 45'); time.sleep(0.1)
    m = b.mark()
    b.send('TOUCH', 'DIR 2'); time.sleep(0.03); text(60, H - 60, 81); post(60, H - 60)
    time.sleep(1.0)
    r, txt = b.refreshes(m)
    check('epd: soft-swipe mode=2 dir=2 strips=6' in txt and 'stub: swipe refresh' not in txt,
          f'#486 MTK soft-swipe draws software strips without hardware swipe ({[l for l in txt.splitlines() if "swipe" in l]})')
    b.close()
    # #715（PW5）：夜间翻页改走软件分条，不用会黑白闪的硬件滑动；白天照旧硬件滑动；KFB_SWIPE=0 时夜间也不动画
    print('== #715 MTK night page turn: software strips, never the hardware swipe')
    for label, cmds, want in (('night', ['SWIPEOK 1'], 'soft'), ('day', ['SWIPEOK 1'], 'hw'), ('night, swipe off', ['SWIPEOK 0'], 'none')):
        b, rows, text, post = rc_bridge(1)
        if label != 'day': b.send('SET 1.0 0 0 1'); time.sleep(0.8)
        b.send(*cmds, 'ANIM 2 2 12 45'); time.sleep(0.1)
        m = b.mark()
        b.send('TOUCH', 'DIR 2'); time.sleep(0.03); text(60, H - 60, 81); post(60, H - 60)
        time.sleep(1.2)
        r, txt = b.refreshes(m)
        soft, hw = 'epd: soft-swipe' in txt, 'stub: swipe refresh' in txt
        got = 'soft' if soft and not hw else 'hw' if hw and not soft else 'none' if not soft and not hw else 'both'
        check(got == want, f'#715 {label}: {want} ({got}, {[(x["w"], x["wfm"], x["full"]) for x in r]})')
        if want == 'soft':
            st = [l for l in txt.splitlines() if l.startswith('stub: wfm=')]     # the bridge logs the whole page once, the stub every strip
            ok = [l for l in st if f'wfm={WFM_GL16} ' in l + ' ' and 'full=0' in l]
            check(len(st) >= 4 and len(ok) == len(st), f'#715 night strips are non-flashing GL16 PARTIAL ({len(ok)} of {len(st)}: {sorted(set(st))})')
        b.close()
    # MTK（PW5 以后）：CLOSEFIX 不动
    print('== S23 close fix: MTK panel stays as before')
    b, rows, text, post = rc_bridge(1)
    b.send('TOUCH'); text(0, H, 1); post(); time.sleep(1.6)
    m = b.mark()
    b.send('TOUCH'); text(300, 1400, 2); post(300, 1400); time.sleep(1.6)
    b.send('TOUCH'); text(300, 1400, 1); post(300, 1400); time.sleep(1.8)
    b.send('STATS'); time.sleep(0.3)
    r, txt = b.refreshes(m)
    st = [l for l in txt.splitlines() if 'epd: twofinger=' in l]
    check(not czl(txt) and len(r) == 2 and st and 'idle here' in st[0], f'MTK: no close fix, 2 refreshes ({len(r)}, {st})')
    b.close()

    # 手写笔 12ms 直绘协议与落笔防抢刷 / 抬笔零延迟无闪放行（不强升 M_REAGL、不触发二次清理重刷）
    print('== stylus 12ms direct ink protocol & zero-flash release')
    b = Bridge(binary)
    m = b.mark()
    b.send('STYLUS_RECT 40 120 1200 1600', 'STYLUS_TOOL 2 3', 'STYLUS_TOOL 1', 'STYLUS_TOOL 0', 'STYLUS 0', 'STYLUS 1', 'STYLUS_RECT 0 0 0 0')
    time.sleep(0.15)
    _, txt = b.refreshes(m)
    check('epd: stylus clip=1 (40,120)-(1200,1600)' in txt, 'STYLUS_RECT sets canvas clip rectangle')
    check('epd: stylus clip=0 ' in txt, 'STYLUS_RECT 0 0 0 0 clears canvas clip')
    check('epd: stylus tool=2 fixed_r=3' in txt and 'epd: stylus tool=1 fixed_r=3' in txt and 'epd: stylus tool=0 fixed_r=3' in txt,
          'STYLUS_TOOL parses fountain/suppress/ballpoint modes and radius')
    check('epd: stylus direct ink=0' in txt and 'epd: stylus direct ink=1' in txt, 'STYLUS 0/1 toggles direct ink')
    # 落笔期间 SurfaceFlinger 帧不得抢刷；抬笔后立刻按原模式无闪放行（不等待 120ms、不强升 M_REAGL、绝不 M_FULL 黑闪）
    m = b.mark()
    b.send('STYLUS_ACTIVE 1'); time.sleep(0.03)
    b.fill(200, 320); b.send('P 0 200 320'); time.sleep(0.08)
    b.fill(320, 440); b.send('P 0 320 440'); time.sleep(0.08)
    r_mid, txt_mid = b.refreshes(m)
    check(len(r_mid) == 0 and 'stylus hold: deferring frame' in txt_mid,
          f'during active stroke, SF frames are held without preemption ({len(r_mid)} refreshes)')
    b.send('STYLUS_ACTIVE 0')
    time.sleep(0.12)
    r_done, txt_done = b.refreshes(m)
    check(len(r_done) == 1 and 'stylus release: drawing deferred frame' in txt_done and r_done[0]['wfm'] in (WFM_AUTO, WFM_DU) and not r_done[0]['full'] and r_done[0]['flash'] == 0,
          f'on pen lift, deferred small frame releases immediately as non-flashing AUTO/DU without forced M_REAGL ({r_done})')
    sr_path = os.path.join(b.d, 'stylus_ready')
    check(os.path.exists(sr_path) and open(sr_path).read().strip() == '0',
          f'stylus_ready handshake file exists and reports 0 without stylus evdev ({sr_path})')
    b.close()

    # DARKEN / BLEACH 实时热切换与纯 LUT 漂白效果验证
    print('== DARKEN / BLEACH live LUT hot-switch & effect')
    b = Bridge(binary, ['--darken', '1', '--bleach', '2'])
    m = b.mark()
    b.send('STATS'); time.sleep(0.15)
    _, txt = b.refreshes(m)
    check('darken=1 bleach=2' in txt, f'startup --darken 1 --bleach 2 reported in STATS ({txt.strip()})')
    # 热切换 DARKEN 3 / BLEACH 3 立即重建 LUT 并重绘；重复同值不重绘
    m = b.mark()
    b.send('DARKEN 3'); time.sleep(0.35)
    b.send('BLEACH 3'); time.sleep(0.35)
    r_hot, txt_hot = b.refreshes(m)
    check('epd: darken=3 bleach=2' in txt_hot and 'epd: darken=3 bleach=3' in txt_hot and len(r_hot) >= 2,
          f'DARKEN / BLEACH live hot-switch rebuilds LUT and redraws ({len(r_hot)} refreshes)')
    m = b.mark()
    b.send('DARKEN 3', 'BLEACH 3'); time.sleep(0.2)
    r_noop, txt_noop = b.refreshes(m)
    check(len(r_noop) == 0 and '(no redraw)' in txt_noop,
          f'identical DARKEN / BLEACH values do not trigger redundant redraw ({len(r_noop)} refreshes)')
    # 越界值安全钳位
    m = b.mark()
    b.send('DARKEN 9', 'BLEACH -2', 'STATS'); time.sleep(0.35)
    _, txt_clamp = b.refreshes(m)
    check('darken=3 bleach=0' in txt_clamp, 'out-of-range DARKEN / BLEACH clamped to 0..3')
    # LUT 漂白效果：BLEACH 2 下 230 (#E6E6E6) 与 255 (#FFFFFF) 均映射为纯白 255，切换两者无像素差异不刷新
    b.send('DARKEN 0', 'BLEACH 2'); time.sleep(0.35)
    with open(b.shm, 'r+b') as f:
        f.seek(0); f.write(bytes([230, 230, 230, 255]) * (W * H))
    b.send('P 0'); time.sleep(0.45)
    m = b.mark()
    with open(b.shm, 'r+b') as f:
        f.seek(0); f.write(bytes([255, 255, 255, 255]) * (W * H))
    b.send('P 0'); time.sleep(0.35)
    r_bl, _ = b.refreshes(m)
    check(len(r_bl) == 0, f'BLEACH 2 maps light-gray #E6E6E6 to pure white 255 (0 diff refreshes, got {len(r_bl)})')
    # 恢复默认 0
    m = b.mark()
    b.send('DARKEN 0', 'BLEACH 0', 'STATS'); time.sleep(0.35)
    _, txt_rst = b.refreshes(m)
    check('darken=0 bleach=0' in txt_rst, 'DARKEN 0 / BLEACH 0 restored cleanly in STATS')
    b.close()

    print('FAILED: %d' % fails if fails else 'all passed')
    sys.exit(1 if fails else 0)


main()
