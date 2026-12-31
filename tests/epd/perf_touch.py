#!/usr/bin/env python3
"""Latency replay for veradroid-epd (perf/touch): the bridge built with tests/epd/fbinkstub.c, three touch scenarios
(tap -> highlight + new screen, touch scroll, page turns with a status-bar change right after), each frame posted like
hwcomposer.kindle does. Measured from the moment a frame is posted on the FIFO to the moment the bridge's SEND_UPDATE
returned (log t0 + its "(n ms)"), and how long the main loop sat blocked in SEND_UPDATE in all.
STUB_IMX=1 in the environment = i.MX EPDC panel (fb ioctl mutex, PW3 timings); VD_EPD_IMX_WAITLOCK=1 = the bridge's old
waiter (A/B on the same binary).
usage: perf_touch.py EPD_BINARY [legacy|pw6]"""
import os, re, statistics, subprocess, sys, tempfile, time


class R:
    W, H = 1272, 1696

    class Bridge:      # the same harness as run.py (which runs its checks on import)
        def __init__(self, binary, extra=()):
            W, H = R.W, R.H
            self.d = tempfile.mkdtemp(prefix='epdp-')
            self.shm = os.path.join(self.d, 'fb'); self.fifo = os.path.join(self.d, 'epd.fifo'); self.ctl = os.path.join(self.d, 'ctl')
            os.mkdir(self.ctl); open(os.path.join(self.ctl, 'timing'), 'w').close()
            with open(self.shm, 'wb') as f: f.write(b'\xff' * W * H * 4 * 2)
            os.mkfifo(self.fifo)
            self.log = open(os.path.join(self.d, 'log'), 'w+')
            args = [binary, 'run', self.shm, self.fifo, self.ctl, '--w', str(W), '--h', str(H), '--contrast', '1.0', '--dither', '0',
                    '--flash', '0', '--anim-mode', '0'] + list(extra)
            self.p = subprocess.Popen(args, stderr=self.log, stdout=self.log)
            self.w = os.open(self.fifo, os.O_WRONLY)
            self.step = 0
            time.sleep(0.4)
            self.fill(0, H); self.send('P 0'); time.sleep(0.6)

        def send(self, *lines): os.write(self.w, ''.join(l + '\n' for l in lines).encode())

        def fill(self, y0, y1, x0=0, x1=None):
            x1 = R.W if x1 is None else x1
            self.step += 1
            with open(self.shm, 'r+b') as f:
                for y in range(y0, y1):
                    v = 0 if (y + self.step * 7) % 24 < 6 else 255
                    f.seek((y * R.W + x0) * 4); f.write(bytes([v, v, v, 255]) * (x1 - x0))

        def mark(self): self.log.flush(); return os.path.getsize(self.log.name)

        def close(self):
            try: self.send('QUIT')
            except OSError: pass
            try: self.p.wait(timeout=3)
            except subprocess.TimeoutExpired: self.p.kill()
            subprocess.call(['rm', '-rf', self.d])


REF = re.compile(r'^\[(\d+)\] epd: (\d+)x(\d+)\+(\d+)\+(\d+) mode=\d+ wfm=(\d+) .*-> -?\d+ \((\d+) ms\)')
PROFILE = {
    # host/legacy KFB_SMOOTH=2 (smooth_apply): mode 0, settle 15, hold 0, scroll delay 240; no PACE / CLEAN on legacy
    'legacy': ['--mode', '0', '--settle', '15', '--hold', '0', '--scroll-delay', '240', '--qpass', '0'],
    # host/pw6 KFB_SMOOTH=2: PACE 1, CLEAN 240, REAGL 22, SCROLLDU 240
    'pw6': ['--mode', '0', '--settle', '40', '--hold', '0', '--scroll-delay', '240', '--qpass', '0', '--pace', '1', '--clean', '240',
            '--reagl-min', '22'],
}


def now(): return int(time.monotonic() * 1000)


def post(b, posts, y0, y1, x0=0, x1=None, tag=''):
    b.fill(y0, y1, x0, x1)
    posts.append((now(), tag))
    b.send('P 0')


def refreshes(b, since):
    b.log.flush()
    with open(b.log.name) as f:
        f.seek(since); txt = f.read()
    return [(int(m[1]), int(m[7])) for m in map(REF.match, txt.splitlines()) if m]


def latencies(posts, refs, tag):
    out = []
    for tp, tg in posts:
        if tg != tag: continue
        nxt = [t0 + ms for t0, ms in refs if t0 >= tp - 1]
        if nxt: out.append(min(nxt) - tp)
    return out


def scenario(binary, extra, name):
    b = R.Bridge(binary, extra)
    time.sleep(1.0)
    m = b.mark(); posts = []
    if name == 'tap':          # button highlight, the app answers 120 ms later with a new screen, 0.9 s apart
        for i in range(8):
            post(b, posts, 900, 960, 300, 700, 'hl'); time.sleep(0.12)
            post(b, posts, 200, R.H, tag='screen'); time.sleep(0.9)
    elif name == 'scroll':     # finger drag: a frame every 70 ms for 1.2 s, then lift
        for i in range(3):
            b.send('SCROLL 1'); time.sleep(0.02)
            for k in range(17): post(b, posts, 100, R.H - 100, tag='frame'); time.sleep(0.07)
            b.send('SCROLL 0'); time.sleep(1.2)
    elif name == 'turn':       # page turn, the status bar / page number changes 40 ms later, next turn 0.6 s after
        for i in range(10):
            b.send('TOUCH'); post(b, posts, 80, R.H - 60, tag='page'); time.sleep(0.04)
            post(b, posts, 0, 40, 1000, 1200, 'status'); time.sleep(0.6)
    time.sleep(1.5)
    refs = refreshes(b, m)
    blocked = sum(ms for _, ms in refs)
    b.send('STATS'); time.sleep(0.2)
    stats = [l for l in refreshes_txt(b, m) if 'imx wait' in l]
    b.close()
    tag = {'tap': 'screen', 'scroll': 'frame', 'turn': 'page'}[name]
    lat = latencies(posts, refs, tag)
    return lat, blocked, len(refs), stats


def refreshes_txt(b, since):
    b.log.flush()
    with open(b.log.name) as f:
        f.seek(since); return f.read().splitlines()


def main():
    binary = sys.argv[1]; prof = sys.argv[2] if len(sys.argv) > 2 else 'legacy'
    for name in ('tap', 'scroll', 'turn'):
        lat, blocked, n, stats = scenario(binary, PROFILE[prof], name)
        if not lat: print('%-6s no refreshes' % name); continue
        lat.sort()
        print('%-6s n=%2d  post->sent median %4d ms  p90 %4d ms  max %4d ms | refreshes %3d, main loop blocked in SEND %5d ms %s' % (
            name, len(lat), statistics.median(lat), lat[int(len(lat) * 0.9) - 1 if len(lat) > 1 else 0], lat[-1], n, blocked,
            stats[-1].split('epd: ')[1] if stats else ''))


if __name__ == '__main__':
    main()
