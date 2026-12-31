#!/bin/sh
# 唤醒自检（sleep_apply active 之后 5 秒，“wake check: processes still stopped after thaw”）不再续 vdmemd / memkeep 有意冻住的进程
# （fix/resume-misc；用户诊断 user-device：同一个 pid 每次唤醒都被续一次，vdmemd 250 ms 后又冻回去）：
#  1 vdmemd 活着、VDMEMD_FREEZE 没关：uid >= 10000 且 oom_score_adj >= 900（vdmemd 的冻结条件）的 T 态进程不续
#  2 系统进程（uid < 10000）、受保护的应用（adj < 900）照旧续；vdmemd 不在 / VDMEMD=0 / VDMEMD_FREEZE=0 时一律照旧续
#  3 memkeep 后台冻结（$W/memfg.frozen 里的包）的进程不续
#  4 三条线的自检都经过 sleep_wk_prep / sleep_wk_intended
cd "$(dirname "$0")/.." || exit 2
T=$(mktemp -d) || exit 2
trap 'kill $VP 2>/dev/null; rm -rf "$T"' EXIT
fail() { echo "FAIL: $*"; exit 1; }
fn() { awk -v n="$2" '$0 ~ "^" n "\\(\\) \\{" { p = 1 } p { print } p && /^}/ { exit }' "$1"; }
mkp() { mkdir -p $T/proc/$1; printf 'Name:\tx\nUid:\t%s\t%s\t%s\t%s\n' $2 $2 $2 $2 > $T/proc/$1/status; echo $3 > $T/proc/$1/oom_score_adj; }
mkp 101 10057 906      # vdmemd 冻的后台缓存应用
mkp 102 1000 906       # 系统进程
mkp 103 10060 200      # 受保护（可感知）应用
mkp 104 10070 0        # 前台应用
mkp 105 10080 100      # memkeep 冻的包（adj 不够 vdmemd 的条件）
sleep 60 & VP=$!
for l in pw6 k49 legacy; do
    S=host/$l/boot/lib/sleep.sh
    sh -n $S || fail "$l: syntax"
    # 4
    grep -q '_wk_t=; sleep_wk_prep$' $S || fail "$l: wake check does not call sleep_wk_prep"
    grep -q 'T\*) sleep_wk_intended "$_wk_p" || _wk_t="$_wk_t $_wk_p" ;;' $S || fail "$l: wake check does not skip intended stops"
    ( W=$T/w-$l; mkdir -p $W; VD_PROC=$T/proc; export VD_PROC
      alive() { [ -f "$1" ] && kill -0 "$(cat "$1")" 2>/dev/null; }
      bg_pkg_pids() { [ "$1" = com.example.bg ] && echo 105; }
      eval "$(fn $S sleep_wk_prep)"; eval "$(fn $S sleep_wk_intended)"
      want() { # 期望被续的 pid 列表
          got=; sleep_wk_prep; for p in 101 102 103 104 105; do sleep_wk_intended $p || got="$got $p"; done
          [ "$got" = "$1" ] || fail "$l: $2: would SIGCONT '$got', want '$1'"
      }
      echo $VP > $W/vdmemd.pid
      want " 102 103 104 105" "vdmemd running"                                   # 1 / 2
      VDMEMD_FREEZE=0; want " 101 102 103 104 105" "VDMEMD_FREEZE=0"; unset VDMEMD_FREEZE
      VDMEMD=0; want " 101 102 103 104 105" "VDMEMD=0"; unset VDMEMD
      echo 999999 > $W/vdmemd.pid; want " 101 102 103 104 105" "vdmemd not running"
      rm -f $W/vdmemd.pid; want " 101 102 103 104 105" "no vdmemd.pid"
      echo com.example.bg > $W/memfg.frozen; want " 101 102 103 104" "memkeep froze com.example.bg"   # 3
      echo $VP > $W/vdmemd.pid; want " 102 103 104" "vdmemd + memkeep"
      exit 0 ) || exit 1
done
echo "wake-check-intended: ok"
