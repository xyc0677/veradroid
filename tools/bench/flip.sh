#!/bin/sh
# 翻页全链路分段计时（在 Kindle 宿主上跑，docs/perf-weread-flip.md）。
# 用法：flip.sh <标签> <次数> <每次等待ms> "<注入命令>" ["<注入命令2>" ...]
#   注入命令写给 veradroid-input 的 inject FIFO：pagekey 1（翻页键 = 音量下）、tap x y [按住ms]、swipe x1 y1 x2 y2 ms
# 每次一行：
#   F <标签> <序号> inj=<注入时刻> app=<注入 -> 应用交出第一帧（SurfaceFlinger 的 desiredPresent）>
#     sf=<-> SurfaceFlinger 合成完（actualPresent）> p=<-> 显示桥收到第一条 P> conv=<第一帧转换+比较 ms>
#     sent=<-> 第一次刷新发出> last=<-> 最后一次发出> done=<-> 面板刷完（最后一次）> n=<刷新次数> frames=<收到的 P 行数>
#     wfm=<波形:次数> hold=<被留住的原因> appcpu=<前台应用 CPU ms> sfcpu=<SF CPU ms> epdcpu=<显示桥 CPU ms>
# 时钟都是 CLOCK_MONOTONIC（显示桥 / 输入日志的 ms，SurfaceFlinger --latency 的 ns 同一个钟）。
# 显示桥要开计时日志：touch $W/kfb/ctl/timing（脚本自己开、结束时按原样恢复）。
W=/dev/shm/veradroid; E=$W/epd.log; I=$W/input.log
A="sh /mnt/base-us/veradroid/boot/ashell.sh"
label=$1; runs=$2; wait=$3; shift 3
ncmd=$#
T=$W/kfb/ctl/timing; had_t=0; [ -e $T ] && had_t=1; touch $T
pidof_cmd() { for p in /proc/[0-9]*; do c=$(tr '\0' ' ' < $p/cmdline 2>/dev/null); case "$c" in "$1"|"$1 "*) echo ${p#/proc/}; return;; esac; done; }
st() { [ -n "$1" ] && [ -r /proc/$1/stat ] && sed 's/.*) //' /proc/$1/stat | awk '{print $12+$13}' || echo 0; }
SF=$(pidof_cmd /system/bin/surfaceflinger); EP=$(cat $W/epd.pid 2>/dev/null)
fg=$(cat $W/kfb/fg 2>/dev/null); AP=$(pidof_cmd "$fg")
# 应用窗口的图层名（dumpsys SurfaceFlinger --list 里第一条含包名的）
LAYER=$($A dumpsys SurfaceFlinger --list 2>/dev/null | tr -d '\r' | grep -F "$fg/" | tail -1)
TMP=/tmp/flip.$$; : > $TMP.inj
MD=$(pidof_cmd vdmemd); [ -n "$MD" ] || MD=$(for p in /proc/[0-9]*; do [ "$(cat $p/comm 2>/dev/null)" = vdmemd ] && { echo ${p#/proc/}; break; }; done)
vm() { awk '$1 ~ /^(allocstall|allocstall_normal|allocstall_movable|pgscan_direct|pgscan_direct_normal|pgmajfault|compact_stall)$/ { s[$1] = $2 } END { print s["allocstall"] + s["allocstall_normal"] + s["allocstall_movable"], s["pgscan_direct"] + s["pgscan_direct_normal"], s["pgmajfault"], s["compact_stall"] + 0 }' /proc/vmstat; }
v1=$(vm); m1=$(st $MD)
r=0
while [ $r -lt $runs ]; do
  n=$((r % ncmd + 1)); eval "c=\${$n}"
  l1=$(wc -l < $E); i1=$(wc -l < $I)
  a1=$(st $AP); s1=$(st $SF); e1=$(st $EP)
  echo "$c" > $W/inject
  usleep $((wait * 1000))
  a2=$(st $AP); s2=$(st $SF); e2=$(st $EP)
  ti=$(tail -n +$((i1 + 1)) $I | sed -n 's/^\[\([0-9]*\)\] \(inject \|tap zone: .* tap -> key\|ptkey\).*/\1/p' | head -1)
  echo "$r $ti" >> $TMP.inj
  tail -n +$((l1 + 1)) $E > $TMP.e.$r
  echo "$r $((($a2 - $a1) * 10)) $((($s2 - $s1) * 10)) $((($e2 - $e1) * 10))" >> $TMP.cpu
  r=$((r + 1))
done
v2=$(vm); m2=$(st $MD)
# 整轮：vdmemd CPU、直接回收 / 缺页（PW5 4.9 内核 vmstat 名字错位，见 docs/perf-sys.md 第 5 节：那里只看相对变化）
echo "$v1 $v2" | awk -v lab="$label" -v md=$((($m2 - $m1) * 10)) -v n=$runs '{ printf "S %s runs=%d vdmemd_cpu=%d allocstall=%d pgscan_direct=%d pgmajfault=%d compact_stall=%d\n", lab, n, md, $5 - $1, $6 - $2, $7 - $3, $8 - $4 }'
# SurfaceFlinger 留着最近 128 帧：desiredPresent / actualPresent / frameReady（ns）
[ -n "$LAYER" ] && $A dumpsys SurfaceFlinger --latency "\"$LAYER\"" 2>/dev/null | tr -d '\r' > $TMP.lat
r=0
while [ $r -lt $runs ]; do
  ti=$(awk -v r=$r '$1 == r { print $2 }' $TMP.inj)
  cpu=$(awk -v r=$r '$1 == r { print $2, $3, $4 }' $TMP.cpu)
  awk -v ti="$ti" -v lab="$label" -v r=$r -v cpu="$cpu" -v latf=$TMP.lat -v wait=$wait '
    BEGIN { split(cpu, cc, " "); app = "-"; sf = "-"
      if (ti != "") while ((getline l < latf) > 0) { split(l, f, "\t"); if (f[3] == "") continue
        d = int(f[1] / 1000000); a = int(f[2] / 1000000); if (f[1] > 1e15 || f[2] > 1e15) continue
        if (d >= ti && d < ti + wait && (app == "-" || d - ti < app)) { app = d - ti; sf = a - ti } } }
    /epd: got [PY]/ { t = substr($1, 2) + 0; if (!np) p = t - ti; np++; next }
    /epd: frame page=/ { if (!nf) { s = $0; sub(/.*\(/, "", s); sub(/ ms\).*/, "", s); conv = s } nf++; next }
    /kept back/ { s = $0; sub(/.*kept back \(/, "", s); sub(/\).*/, "", s); gsub(/ /, "_", s); hold = hold (hold == "" ? "" : ",") s; next }
    /panel done/ { t = substr($1, 2) + 0; dn = t - ti; next }
    /epd: [0-9]+x[0-9]+\+/ { t = substr($1, 2) + 0; if (!n) first = t - ti; last = t - ti; n++
        w = $0; sub(/.* wfm=/, "", w); sub(/ .*/, "", w); fl = $0; sub(/.* full=/, "", fl); sub(/ .*/, "", fl); wf[w (fl == 1 ? "F" : "")]++ }
    END { s = ""; for (k in wf) s = s (s == "" ? "" : ",") k ":" wf[k]
      printf "F %s %d inj=%s app=%s sf=%s p=%s conv=%s sent=%s last=%s done=%s n=%d frames=%d wfm=%s hold=%s appcpu=%d sfcpu=%d epdcpu=%d\n",
        lab, r, ti, app, sf, (np ? p : "-"), (conv == "" ? "-" : conv), (n ? first : "-"), (n ? last : "-"), (dn ? dn : "-"), n, np,
        (s == "" ? "-" : s), (hold == "" ? "-" : hold), cc[1], cc[2], cc[3] }' $TMP.e.$r
  r=$((r + 1))
done
[ $had_t = 1 ] || rm -f $T
rm -f $TMP.*
