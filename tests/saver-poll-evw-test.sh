#!/bin/sh
# 屏保轮询（host/*/boot/lib/sleep.sh sleep_poll_saver_body，perf/battery）：出屏保事件守候活着时，头 3 次每秒、之后每 20 秒问一次 powerd；
# 守候没起来时照旧（头 15 次每秒、之后每 5 秒）；SLEEP_POLL_SAVER_EVW_S / SLEEP_POLL_FAST_EVW_N 可改回原来的节奏。需要 Linux（/proc）。
cd "$(dirname "$0")/.." || exit 2
fail=0
T=$(mktemp -d) || exit 2
trap 'rm -rf "$T"' EXIT
naps() {   # naps <sleep.sh> <守候活着 0|1> [环境]：跑 20 轮，输出每轮的等待秒数（空格分隔）
    S=$1; EVW=$2; shift 2
    (
        W=$T/w; X=$T/x; VD=$T/vd; SYS=$T/sys; LOG=$T/log
        rm -rf "$W" "$X" "$T/naps"; mkdir -p "$W" "$X/ctl" "$VD" "$SYS"
        export W X VD SYS LOG
        for kv in "$@"; do export "$kv"; done
        t() { :; }; sleep_plog() { :; }; alive() { return 0; }; freezer_state() { echo FROZEN; }; kindle_ui_mode() { echo stop; }
        SLEEP_SAVER_EV=0
        . "$S"
        sleep_apply() { echo "$1" > "$W/sleep.cur"; }
        sleep_raw_state() { echo screenSaver; }
        sleep_saver_evw_start() { :; }
        if [ "$EVW" = 1 ]; then sleep_evw_alive() { return 0; }; else sleep_evw_alive() { return 1; }; fi
        sleep() { echo "$1" >> "$T/naps"; [ "$(wc -l < "$T/naps")" -ge 20 ] && rm -f "$W/sleep.pid"; return 0; }
        me=$$; echo $$ > "$W/sleep.pid"; echo saver > "$W/sleep.cur"; : > "$W/saver_frozen"
        sleep_poll_saver >/dev/null 2>&1
    )
    tr '\n' ' ' < "$T/naps" 2>/dev/null
}
want_evw="1 1 1 20 20 20 20 20 20 20 20 20 20 20 20 20 20 20 20 20 "
want_old="1 1 1 1 1 1 1 1 1 1 1 1 1 1 1 5 5 5 5 5 "
for h in pw6 k49 legacy; do
    S=host/$h/boot/lib/sleep.sh
    [ -f "$S" ] || continue
    got=$(naps $S 1); [ "$got" = "$want_evw" ] || { echo "FAIL $S: watcher alive, naps: $got"; fail=1; }
    got=$(naps $S 0); [ "$got" = "$want_old" ] || { echo "FAIL $S: no watcher, naps: $got"; fail=1; }
    got=$(naps $S 1 SLEEP_POLL_SAVER_EVW_S=5 SLEEP_POLL_FAST_EVW_N=15); [ "$got" = "$want_old" ] || { echo "FAIL $S: switch back to old pace, naps: $got"; fail=1; }
done
[ $fail = 0 ] && echo "saver-poll-evw: ok"
exit $fail
