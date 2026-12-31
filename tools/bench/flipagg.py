#!/usr/bin/env python3
"""flip.sh 的输出按段汇总：中位数 / p90（ms）。翻页（普通页）和数页闪刷页分开。
用法：flipagg.py <flip 输出>... （每个文件一组，组名取 F 行的标签）"""
import re, sys

SEG = [('应用（注入→交帧）', 'app', None), ('合成（交帧→合成完）', 'sf', 'app'), ('到显示桥（合成完→收到）', 'p', 'sf'),
       ('显示桥（收到→发出）', 'sent', 'p'), ('面板（发出→刷完）', 'done', 'sent'), ('合计：发出', 'sent', None), ('合计：刷完', 'done', None)]


def q(v, p):
    v = sorted(v)
    if not v: return '-'
    k = (len(v) - 1) * p
    i = int(k)
    return round(v[i] + (v[min(i + 1, len(v) - 1)] - v[i]) * (k - i))


def main():
    groups = {}
    for fn in sys.argv[1:]:
        for l in open(fn, encoding='utf-8', errors='replace'):
            if not l.startswith('F '): continue
            f = l.split()
            d = dict(x.split('=', 1) for x in f[3:] if '=' in x)
            num = {k: int(v) for k, v in d.items() if re.fullmatch(r'-?\d+', v)}
            kind = '闪刷页' if '2F' in d.get('wfm', '') else '普通页'
            groups.setdefault((f[1], kind), []).append(num)
    for (lab, kind), rows in sorted(groups.items()):
        print(f'## {lab} {kind}（{len(rows)} 次）')
        for name, a, b in SEG:
            v = [r[a] - (r[b] if b else 0) for r in rows if a in r and (b is None or b in r)]
            print(f'  {name:<16} 中位 {q(v, .5):>5}  p90 {q(v, .9):>5}')


main()
