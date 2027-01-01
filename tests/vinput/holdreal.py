#!/usr/bin/env python3
"""四角长按：屏幕（或被抢了 CPU 的读取程序）漏掉了抬手，轻点一下角落不能算成长按 2 秒（左下角 = 回到 Kindle，#829）。
   python3 holdreal.py <veradroid-input> <fakeevdev.so> [--old]   --old：老程序，应该误触（证明用例有效）"""
import os, sys, tempfile
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
_s = open(os.path.join(os.path.dirname(os.path.abspath(__file__)), 'run.py')).read().rstrip()   # run.py 直接就跑，只借它的函数
assert _s.endswith('main()')
class R: pass
_g = {'__name__': 'vrun', '__file__': __file__}; exec(compile(_s[:-len('main()')], 'run.py', 'exec'), _g); R.run = staticmethod(_g['run']); R.android_state = staticmethod(_g['android_state'])
new, shim, old = sys.argv[1], sys.argv[2], '--old' in sys.argv
bad = 0
def check(ok, msg):
    global bad
    print(('ok   ' if ok else 'FAIL ') + msg); bad += not ok
for where, x, y in (('角落（条带外）', 50, 1560), ('角落（底边条带里）', 50, 1650)):
    mt = tempfile.mktemp(prefix='vt-mt-')
    env = {'VT_MTSTATE': mt, 'VT_SLOTS': '10'}
    r = R.run(new, shim, 'B', 'x', env, frames=[(0, [(0, x, y)]), (80, ('file', mt, '')), (2300, ('raw', []))])
    if os.path.exists(mt): os.unlink(mt)
    if old: check('bl' in r['acts'], f'{where}：老程序漏了抬手会误触 {r["acts"]}'); continue
    check('bl' not in r['acts'], f'{where}：抬手丢了，不当成长按 {r["acts"]}')
    check(R.android_state(r['touch'])[0] == {}, f'{where}：安卓那边也没有按住不放的手指')
    r = R.run(new, shim, 'B', 'x', {'VT_MTSTATE': mt, 'VT_SLOTS': '10'}, frames=[(0, [(0, x, y)]), (2300, [])])
    check(r['acts'] == ['bl'], f'{where}：真的按住 2 秒照样触发 {r["acts"]}')
    r = R.run(new, shim, 'B', 'x', None, frames=[(0, [(0, x, y)]), (2300, [])])
    check(r['acts'] == ['bl'], f'{where}：内核查不到触点的机型照旧 {r["acts"]}')
sys.exit(1 if bad else 0)
