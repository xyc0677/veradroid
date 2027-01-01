#!/usr/bin/env python3
"""Page keys around the lock screen (#816): while the host has frozen Android ("reset freeze"), a page key only wakes the
Kindle; Android must not get it (it turned a page once thawed). After "reset thaw", with "reset idle" (idle freeze) and
after a finger went down it turns pages as before.   usage: ptkeys.py BINARY SHIM.so"""
import os, struct, subprocess, sys, tempfile, time, shutil
FMT = 'llHHi'; UDEV = 80 + 8 + 4 + 64 * 4 * 4; fails = 0
def ev(t, c, v):
    n = time.time(); return struct.pack(FMT, int(n), int(n % 1 * 1e6), t, c, v)
def case(name, steps, want):
    global fails
    d = tempfile.mkdtemp(prefix='vp-'); f = lambda n: os.path.join(d, n)
    os.mkfifo(f('touch')); os.mkfifo(f('pt')); open(f('gestures'), 'w').close()
    env = dict(os.environ, LD_PRELOAD=sys.argv[2], VT_SRC=f('touch'), VT_CAPS='B', VT_OUT=d)
    ptw = os.open(f('pt'), os.O_RDWR)
    p = subprocess.Popen([sys.argv[1], f('touch'), f('log'), '', '--gconf', f('gestures'), '--w', '1272', '--h', '1696', '--inject', f('inject'), '--ptkeys', f('pt')], env=env, stderr=subprocess.DEVNULL)
    w = open(f('touch'), 'wb', buffering=0); time.sleep(0.4)
    for s in steps:
        if s in (104, 109): os.write(ptw, ev(1, s, 1) + ev(0, 0, 0) + ev(1, s, 0) + ev(0, 0, 0))
        elif s == 'finger':
            w.write(b''.join(ev(*e) for e in ((1, 0x14a, 1), (3, 0x2f, 0), (3, 0x39, 1), (3, 0x35, 600), (3, 0x36, 800), (0, 0, 0)))); time.sleep(0.15)
            w.write(b''.join(ev(*e) for e in ((3, 0x39, -1), (1, 0x14a, 0), (0, 0, 0))))
        else:
            with open(f('inject'), 'w') as i: i.write(s + '\n')
        time.sleep(0.35)
    w.close()
    try: p.wait(timeout=5)
    except subprocess.TimeoutExpired: p.kill()
    got = 0
    for n in os.listdir(d):
        if n.startswith('uinput') and '.' not in n:
            b = open(f(n), 'rb').read()[UDEV:]
            for o in range(0, len(b) - 23, 24):
                _, _, t, c, v = struct.unpack_from(FMT, b, o); got += t == 1 and v == 1 and c in (114, 115)
    ok = got == want; fails += not ok; print(('  ok   ' if ok else '  FAIL ') + f'{name}: {got} page key(s) reached Android, want {want}')
    os.close(ptw); shutil.rmtree(d)
case('no freeze', [109, 104], 2)
case('lock screen: the waking press', ['reset freeze', 109, 109, 'reset thaw'], 0)
case('after the wake', ['reset freeze', 109, 'reset thaw', 109, 104], 2)
case('idle freeze still turns pages', ['reset idle', 109], 1)
case('thaw message lost, a finger comes down', ['reset freeze', 'finger', 109], 1)
print('ptkeys: FAILED %d' % fails if fails else 'ptkeys: all passed'); sys.exit(1 if fails else 0)
