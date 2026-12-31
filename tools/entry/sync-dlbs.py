#!/usr/bin/env python3
"""tools/entry/dlbs.sh 是联网入口“下载安装器”那一段的唯一来源：替换各入口脚本里 # BEGIN vd_dlbs … # END vd_dlbs 之间的内容。
用法：python3 tools/entry/sync-dlbs.py [--check]   （改完 dlbs.sh 跑一次，再跑 tools/kual/build-kual-zips.py 重建 zip）"""
import os, sys
ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
FILES = ['cloud/static/VeraDroid.sh', 'cloud/static/VeraDroid-Experimental.sh', 'cloud/static/VeraDroid-Legacy.sh',
         'cloud/static/VeraDroid-Factory.sh', 'kual/VeraDroid/install.sh',
         'host/pw6/kual/install.sh', 'host/k49/kual/install.sh', 'host/legacy/kual/install.sh']
B, E_ = '# BEGIN vd_dlbs', '# END vd_dlbs\n'
src = open(os.path.join(ROOT, 'tools/entry/dlbs.sh')).read()
bad = 0
for f in FILES:
    p = os.path.join(ROOT, f); s = open(p).read()
    if s.count(B) != 1 or s.count(E_) != 1:
        print('no vd_dlbs block in', f); bad = 1; continue
    a = s.index(B); b = s.index(E_) + len(E_)
    if s[a:b] == src: continue
    if '--check' in sys.argv: print('out of date:', f); bad = 1
    else: open(p, 'w').write(s[:a] + src + s[b:]); print('updated', f)
sys.exit(bad)
