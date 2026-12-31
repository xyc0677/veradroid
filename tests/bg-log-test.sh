#!/bin/sh
# 后台段里的日志不能丢：t 只写标准输出，放在 ( … ) </dev/null >/dev/null 2>&1 & 这样的段落里一行都留不下。
# 12-27 查 #691（锁屏过夜后无线不恢复）：真机日志里 53 次“待机关无线”，“醒来恢复无线”0 次——其实每次都做了，只是没记。
# 这种段落里要用 tl（直接写进日志文件），或者那一条自己带 >> "$LOG"。这里：
#  1. 扫所有宿主脚本，标准输出被丢掉的子 shell 段里不能有裸的 t "…"；
#  2. tl 真的写进日志文件（标准输出丢掉时也写），没有 LOG 时不报错。
cd "$(dirname "$0")/.." || exit 2
fail=0
F() { echo "FAIL $*"; fail=1; }
T=$(mktemp -d) || exit 2
trap 'rm -rf "$T"' EXIT
python3 - host/*/boot/lib/*.sh host/*/boot/*.sh > "$T/scan" <<'PY' || F "scanner crashed"
import io, re, sys
PAT = re.compile(r'(^\s*|[;&|{]\s*|then\s+|else\s+|do\s+)t "')
for p in sys.argv[1:]:
    L = io.open(p, encoding='utf-8', errors='replace').read().split('\n')
    stack = []
    for i, l in enumerate(L):
        s = l.strip()
        if s == '(' or s.endswith('&& (') or s.endswith('|| (') or re.search(r'(^|[;{]\s*)\($', s):
            stack.append(i)
        elif s.startswith(')') and stack:
            st = stack.pop()
            if re.search(r'>\s*/dev/null', s) and not re.search(r'>>', s):
                for k in range(st + 1, i):
                    if '>>' in L[k]: continue
                    if PAT.search(L[k]): print('%s:%d: %s' % (p, k + 1, L[k].strip()[:90]))
PY
[ -s "$T/scan" ] && { F "t inside a background block whose stdout is discarded (use tl):"; cat "$T/scan"; }
for f in host/pw6/boot/lib/sleep.sh host/k49/boot/lib/sleep.sh host/legacy/boot/lib/sleep.sh host/pw6/boot/lib/afterboot.sh host/k49/boot/lib/afterboot.sh; do
    grep -q '^type tl >/dev/null 2>&1 || tl() { t "\$@" >> "\${LOG:-/dev/null}" 2>/dev/null; return 0; }$' "$f" || { F "$f: tl is not defined"; continue; }
    { echo 't() { echo "[x] $*"; }'; grep '^type tl >/dev/null 2>&1 || tl() {' "$f"; } > "$T/f.sh"
    : > "$T/log"
    ( LOG=$T/log; . "$T/f.sh"; ( tl "restored" ) </dev/null >/dev/null 2>&1; tl "second line" >/dev/null )
    [ "$(cat "$T/log")" = "[x] restored
[x] second line" ] || F "$f: tl must write to the log file even when stdout is discarded: [$(cat "$T/log")]"
    o=$( ( unset LOG; . "$T/f.sh"; tl "nowhere"; echo rc=$? ) 2>&1 ); [ "$o" = "rc=0" ] || F "$f: tl without LOG must be silent and succeed: [$o]"
done
# 这几行以前一条都进不了日志：现在用的是 tl
for l in pw6 k49 legacy; do
    for m in 'tl "screensaver off: wifi restored"' 'tl "screensaver off: wifi restore retries finished, wifi still not on (wifid enable=' 'tl "screensaver: wifi turned off for standby (retry)"'; do
        grep -qF "$m" host/$l/boot/lib/sleep.sh || F "$l sleep.sh: [$m] must go through tl"
    done
done
[ $fail = 0 ] && echo "bg-log: ok" || { echo "bg-log: FAIL"; exit 1; }
