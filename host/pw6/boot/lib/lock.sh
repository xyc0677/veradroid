# SPDX-License-Identifier: GPL-3.0-or-later
# 锁屏密码（VeraHome 的 LockScreen.java，docs/host-settings.md 第 9 节）。密码本身只在 Android 里（VeraHome 私有目录，加盐哈希）；
# 宿主只做两件事：
#   lock_request      屏保前 / 醒来后让桌面盖上锁屏（ctl/act.lock；没设密码时桌面什么都不做）
#   lock_reset_check  用户忘了密码：USB 里在 veradroid/ 放 reset-pin.txt（或 reset-pin、RESET-PIN.txt），
#                     下次启动 / 解冻 / 屏保醒来时删掉它并写 ctl/lock.reset，桌面清掉密码。没有账号，这是唯一的找回办法。
lock_request() { rm -f $X/home/lock.state 2>/dev/null; [ -d $X/ctl ] && { : > $X/ctl/.act.lock.$$ && chmod 644 $X/ctl/.act.lock.$$ && mv -f $X/ctl/.act.lock.$$ $X/ctl/act.lock; } 2>/dev/null; return 0; }
# 进屏保时冻结 Android 之前，等桌面把密码页真的盖上（#554 PW3：设了密码后唤醒要 15–20 秒才出输入页）。
# 以前发完请求固定等 0.3 秒、画完屏保就冻结；桌面在后台被换出去的低内存机型上来不及盖，被冻在半路：
# 醒来先露出冻结前的页面（没锁住的那一屏），等桌面慢慢把剩下的活干完才出密码页。
# 新桌面（VeraHome 362 起）在 $X/home/lock.v1 里写 pin / nopin（有没有设密码），处理完请求写 $X/home/lock.state：
# shown = 密码页已经画上，off = 没设密码。没设密码的机器这里直接返回，一毫秒都不多等。
# lock_request 先删掉这个文件，这里等它出现，最多 LOCK_WAIT_MS（默认 2500 毫秒，0 = 不等）；屏保这时已经画好，用户看不到这段等待。
# 老桌面不写这个文件：不等，和以前一样。
lock_wait() {
    [ "$(cat $X/home/lock.v1 2>/dev/null)" = pin ] || return 0     # 没设密码 / 老桌面：不等
    _lw_max=${1:-${LOCK_WAIT_MS:-2500}}
    case "$_lw_max" in ''|*[!0-9]*) _lw_max=2500 ;; esac
    _lw_i=0
    while [ $((_lw_i * 100)) -lt "$_lw_max" ]; do
        if [ -f $X/home/lock.state ]; then
            if [ "$(cat $X/home/lock.state 2>/dev/null)" = shown ]; then
                usleep 200000 2>/dev/null || true      # 让这一帧合成完
                [ "$_lw_i" -ge 8 ] && t "lock: PIN page was up ${_lw_i}00 ms after the request (slow desktop), freezing now"
            fi
            return 0
        fi
        usleep 100000 2>/dev/null || sleep 1
        _lw_i=$((_lw_i + 1))
    done
    [ "$_lw_max" -gt 0 ] && t "lock: the desktop did not answer the lock request within ${_lw_max} ms, freezing anyway"
    return 1
}
lock_reset_check() {
    for f in "$VD/reset-pin.txt" "$VD/reset-pin" "$VD/RESET-PIN.txt" "$VD/reset-pin.txt.txt"; do
        [ -e "$f" ] || continue
        rm -f "$f"
        [ -d $X/ctl ] && { : > $X/ctl/.lock.reset.$$ && chmod 644 $X/ctl/.lock.reset.$$ && mv -f $X/ctl/.lock.reset.$$ $X/ctl/lock.reset; } 2>/dev/null
        t "lock: reset file found ($f), asking VeraHome to clear the PIN"
        return 0
    done
    return 0
}
