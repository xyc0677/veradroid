#!/usr/bin/env python3
"""核对官网上给用户下载的脚本 / 插件包是不是仓库里的最新版。只读：只下载、比较、打印，不改线上。

用法：python3 tools/kual/check-live-downloads.py [--base URL或目录] [--mini Mini仓库目录]
  --base 默认 https://veradroid.wenjin.jp/static；在 build host 上可以直接给 static 目录。
  给了 --mini 才核对 Mini 的下载项。
退出码：0 全部一致；1 有落后的或包里内容不对；2 有取不到的（没法下结论）。

2026-12-22：发版脚本 publish_claude_w*.py 只换安装包和清单，不碰这些下载项（会换的 publish-static.sh 没人再跑），
线上 veradroid-kual.zip 停在 12-10、管理插件停在 12-08～12-18，发了好几版都没人发现。
zip 按里面的文件逐个比，不比整包校验值（时间戳不同不算落后）。
"""
import argparse, importlib.util, io, os, subprocess, sys, tempfile, time, urllib.request, zipfile

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

def tree(prefix, d):
    return {prefix + os.path.relpath(os.path.join(p, f), d).replace(os.sep, '/'): os.path.join(p, f)
            for p, _, fs in os.walk(d) for f in fs if f != '.DS_Store'}

def full():
    # 包里该有什么以打包脚本为准，不另记一份清单
    spec = importlib.util.spec_from_file_location('kz', os.path.join(ROOT, 'tools/kual/build-kual-zips.py'))
    kz = importlib.util.module_from_spec(spec); spec.loader.exec_module(kz)
    s = os.path.join(ROOT, 'cloud/static')
    out = {n: os.path.join(s, n) for n in ('VeraDroid.sh', 'VeraDroid-Experimental.sh', 'VeraDroid-Legacy.sh', 'VeraDroid-Update.sh', 'VeraDroid-Factory.sh', 'bootstrap.sh', 'bootstrap-legacy.sh')}
    out['veradroid-manager.sh'] = os.path.join(ROOT, 'host/manager/veradroid-manager.sh')
    for name, ents in kz.all_zips():
        out[os.path.basename(name)] = {n: p for n, p in ents if p}
    return out

def mini(root, tmp):
    # 安装入口是把 bootstrap-mini.sh 嵌进去现打的，拿现打的来比
    z = os.path.join(tmp, 'm.zip')
    subprocess.run(['sh', os.path.join(root, 'installer/mk-installer-zip.sh'), z], check=True, stdout=subprocess.DEVNULL)
    zipfile.ZipFile(z).extractall(tmp)
    ins = {'VeraDroid-Mini-Install.sh': os.path.join(tmp, 'VeraDroid-Mini-Install.sh')}
    m = os.path.join(root, 'host/manager'); i = os.path.join(root, 'installer')
    mgr = tree('veradroid-mini-manager/', os.path.join(m, 'kual/veradroid-mini-manager'))
    mgr['veradroid-mini-manager/veradroid-mini-manager.sh'] = os.path.join(m, 'veradroid-mini-manager.sh')
    return {
        'VeraDroid-Mini.zip': ins,
        'bootstrap-mini.sh': os.path.join(i, 'bootstrap-mini.sh'),
        'veradroid-mini-manager.sh': os.path.join(m, 'veradroid-mini-manager.sh'),
        'veradroid-mini-manager-kual.zip': mgr,
        'VeraDroid-Mini-KUAL.zip': tree('extensions/VeraDroid-Mini/', os.path.join(i, 'kual/extensions/VeraDroid-Mini')),
        'VeraDroid-Mini-Repair.sh': os.path.join(i, 'VeraDroid-Mini-Repair.sh'),
        'VeraDroid-Mini-Uninstall.sh': os.path.join(i, 'VeraDroid-Mini-Uninstall.sh'),
    }

def rd(p):
    with open(p, 'rb') as f:
        return f.read()

def fetch(base, name):
    if '://' not in base:
        return rd(os.path.join(base, name))
    rq = urllib.request.Request('%s/%s?t=%d' % (base.rstrip('/'), name, time.time()), headers={'User-Agent': 'curl/8', 'Cache-Control': 'no-cache'})
    with urllib.request.urlopen(rq, timeout=60) as r:
        return r.read()

def compare(data, want):
    """返回差异说明的列表，空 = 一致"""
    if isinstance(want, str):
        return [] if data == rd(want) else ['内容和仓库不同']
    try:
        with zipfile.ZipFile(io.BytesIO(data)) as z:
            have = {i.filename: z.read(i) for i in z.infolist() if not i.is_dir()}
    except zipfile.BadZipFile:
        return ['不是完整的 zip']
    out = ['缺 ' + n for n in sorted(set(want) - set(have))]
    out += ['多 ' + n for n in sorted(set(have) - set(want))]
    return out + ['旧 ' + n for n in sorted(set(want) & set(have)) if have[n] != rd(want[n])]

def main():
    a = argparse.ArgumentParser()
    a.add_argument('--base', default='https://veradroid.wenjin.jp/static')
    a.add_argument('--mini')
    a = a.parse_args()
    with tempfile.TemporaryDirectory() as tmp:
        items = full()
        if a.mini:
            items.update(mini(a.mini, tmp))
        return check(a.base, items)

def check(base, items):
    stale = miss = 0
    for name, want in items.items():
        try:
            data = fetch(base, name)
        except Exception as e:
            miss += 1; print('取不到  %s（%s）' % (name, e)); continue
        d = compare(data, want)
        if d:
            stale += 1; print('落后    %s：%s' % (name, '；'.join(d)))
        else:
            print('一致    %s' % name)
    print('共 %d 项：落后 %d，取不到 %d' % (len(items), stale, miss))
    return 1 if stale else 2 if miss else 0

if __name__ == '__main__':
    sys.exit(main())
