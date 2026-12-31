#!/bin/sh
# 12ms 手写笔原生直绘主线打通回归测试（POSIX sh，兼容 BusyBox）
set -eu

R=$(cd "$(dirname "$0")/.." && pwd)
PASS=0
FAIL=0

ok()   { PASS=$((PASS + 1)); printf '  ok   %s\n' "$1"; }
fail() { FAIL=$((FAIL + 1)); printf '  FAIL %s\n' "$1"; }
chk()  { if "$@"; then ok "$DESC"; else fail "$DESC"; fi; }

echo "== 1. POSIX sh 语法检查（pw6 / k49 / legacy）"
for p in pw6 k49 legacy; do
    for f in container.sh cmd.sh settings.sh input.sh; do
        DESC="$p/boot/lib/$f sh -n"
        chk sh -n "$R/host/$p/boot/lib/$f"
    done
done

echo "== 2. epd.fifo chmod 666 / settings chmod 644 / ctl/cmd 可写权限"
for p in pw6 k49 legacy; do
    DESC="$p container.sh display_start 显式 chmod 666 \$X/epd.fifo"
    chk grep -q '\[ -p \$X/epd\.fifo \] && chmod 666 \$X/epd\.fifo' "$R/host/$p/boot/lib/container.sh"

    DESC="$p settings.sh settings_publish 显式 chmod 644 \"\$sp_t\""
    chk grep -q '&& chmod 644 "\$sp_t"' "$R/host/$p/boot/lib/settings.sh"

    DESC="$p cmd.sh cmdfifo 允许普通 App 写入（chmod 622）"
    chk grep -q 'chmod 622 \$cmdfifo' "$R/host/$p/boot/lib/cmd.sh"
done

echo "== 3. pw6 与 k49 均向 veradroid-epd 传递 --stylus 并发布 KFB_STYLUS_INK / STYLUS_HW"
for p in pw6 k49; do
    DESC="$p container.sh 构造 --stylus \$KFB_STYLUS --stylus-ink"
    chk grep -q '_st_args="--stylus \$KFB_STYLUS --stylus-ink \${KFB_STYLUS_INK:-1}"' "$R/host/$p/boot/lib/container.sh"

    DESC="$p container.sh veradroid-epd 命令行传入 \$_st_args"
    chk grep -q 'veradroid-epd run.*\$_st_args' "$R/host/$p/boot/lib/container.sh"

    DESC="$p settings.sh 默认开启 KFB_STYLUS_INK=1"
    chk grep -q 'KFB_STYLUS_INK=1' "$R/host/$p/boot/lib/settings.sh"

    DESC="$p settings.sh settings_apply 推送 epd_send STYLUS"
    chk grep -q 'epd_send STYLUS \${KFB_STYLUS_INK:-1}' "$R/host/$p/boot/lib/settings.sh"

    DESC="$p input.sh 包含 input_find_stylus Wacom EMR 探测"
    chk grep -q 'input_find_stylus()' "$R/host/$p/boot/lib/input.sh"
done

echo "== 4. umask 077 沙盒实跑 settings_publish() 验证 /dev/kfb/settings 权限为 644 且含 STYLUS_HW / KFB_STYLUS_INK"
T=$(mktemp -d)
trap 'rm -rf "$T"' EXIT
for p in pw6 k49 legacy; do
    mkdir -p "$T/$p/x" "$T/$p/w/sysfont" "$T/$p/w/webview"
    (
        set +u
        umask 077
        X="$T/$p/x"
        W="$T/$p/w"
        SYS="$T/$p/sys"
        VD="$R/host/$p"
        KFB_STYLUS=/dev/null
        SYSTEM_FONT=default
        lowmem_ram() { return 1; }
        . "$R/host/$p/boot/lib/settings.sh"
        type settings_defaults >/dev/null 2>&1 && settings_defaults 2>/dev/null || true
        settings_publish >/dev/null 2>&1 || true
    ) || true
    _perm=$(stat -f '%Lp' "$T/$p/x/settings" 2>/dev/null || stat -c '%a' "$T/$p/x/settings" 2>/dev/null || echo "")
    DESC="$p settings_publish 在 umask 077 下产出 644（实测: ${_perm}）"
    chk test "$_perm" = "644"

    DESC="$p settings_publish 输出含 STYLUS_HW=1（当 KFB_STYLUS 为字符设备）"
    chk grep -qx 'STYLUS_HW=1' "$T/$p/x/settings"

    DESC="$p settings_publish 默认 G_PEN_RAW_APPS 含 com.veradroid.notes"
    chk grep -qE '^G_PEN_RAW_APPS=.*com\.veradroid\.notes' "$T/$p/x/settings"

    DESC="$p settings.sh 默认 G_PEN_RAW_APPS 及 gestures_write 兜底含 com.veradroid.notes"
    chk sh -c "grep -q 'G_PEN_RAW_APPS=com\.veradroid\.notes' '$R/host/$p/boot/lib/settings.sh' && grep -q 'G_PEN_RAW_APPS=\${G_PEN_RAW_APPS:-com\.veradroid\.notes}' '$R/host/$p/boot/lib/settings.sh'"

    if [ "$p" != legacy ]; then
        DESC="$p settings_publish 输出含默认 KFB_STYLUS_INK=1"
        chk grep -qx 'KFB_STYLUS_INK=1' "$T/$p/x/settings"
    fi
done

echo "== 5. display/epd.c 结构与无闪防卡死机制检查"
DESC="epd.c 定义 STYLUS_HOLD_MAX_MS 防假死上限与 g_stylus_ink_dirty 保护标志"
chk sh -c "grep -q '#define STYLUS_HOLD_MAX_MS 3000' '$R/display/epd.c' && grep -q 'static int g_stylus_ink_dirty = 0;' '$R/display/epd.c'"

DESC="epd.c STYLUS_RECT / STYLUS_TOOL / STYLUS_ACTIVE 解析顺序在 STYLUS 之前"
_l_rect=$(grep -n 'strncmp(line, "STYLUS_RECT"' "$R/display/epd.c" | head -n 1 | cut -d: -f1)
_l_tool=$(grep -n 'strncmp(line, "STYLUS_TOOL"' "$R/display/epd.c" | head -n 1 | cut -d: -f1)
_l_act=$(grep -n 'strncmp(line, "STYLUS_ACTIVE"' "$R/display/epd.c" | head -n 1 | cut -d: -f1)
_l_sty=$(grep -n 'strncmp(line, "STYLUS", 6)' "$R/display/epd.c" | head -n 1 | cut -d: -f1)
chk test -n "$_l_rect" -a -n "$_l_tool" -a -n "$_l_act" -a -n "$_l_sty" -a "$_l_rect" -lt "$_l_sty" -a "$_l_tool" -lt "$_l_sty" -a "$_l_act" -lt "$_l_sty"

DESC="epd.c stylus_flush_box 不触发 cl_add 二次清理闪刷且不武装 rc_arm"
chk sh -c "! sed -n '/^static void stylus_flush_box/,/^}/p' '$R/display/epd.c' | grep -qE '^[[:space:]]*(cl_add|rc_arm)\('"

DESC="epd.c 具备 held_why == 8 落笔暂缓与抬笔零延迟原模式放行（不强升 M_REAGL）"
chk sh -c "grep -q 'held_why = 8;' '$R/display/epd.c' && grep -q 'if (held_why == 8)' '$R/display/epd.c' && grep -q 'stylus release: drawing deferred frame' '$R/display/epd.c' && ! grep -q 'stylus settle: drawing 16-gray handoff' '$R/display/epd.c'"

DESC="epd.c select 主循环检查 deadline_hit 防止悬停 EMR 事件饿死定时器或 100% CPU 空转"
chk sh -c "grep -q 'int deadline_hit = (deadline >= 0 && now_ms() >= deadline);' '$R/display/epd.c'"

DESC="epd.c 两处 sleepf 休眠分支均清零 g_stylus_active / g_stylus_active_since / g_stylus_ink_dirty"
_sleep_clr=$(grep -c 'g_stylus_active = 0; g_stylus_active_since = 0; g_stylus_ink_dirty = 0;' "$R/display/epd.c")
chk test "$_sleep_clr" -ge 2

DESC="epd.c 具备 stylus_write_ready 握手标志（原子写入 0644，覆盖启动/打开/STYLUS/EOF/退出）"
chk sh -c "grep -q 'static void stylus_write_ready(int ready)' '$R/display/epd.c' && grep -q '/stylus_ready' '$R/display/epd.c' && grep -q 'chmod(g_stylus_ready_path, 0644)' '$R/display/epd.c' && grep -q 'stylus_write_ready(g_stylus_ink ? 1 : 0);' '$R/display/epd.c' && test \$(grep -c 'stylus_write_ready(0);' '$R/display/epd.c') -ge 3"

echo "== 6. tests/epd/run.py 语法与新增手写笔回归测试检查"
echo "== 找笔要早于启动显示桥（#660：12-06 起直绘从没在真机上启用过，只查字符串查不出来），把那一段真的跑一遍"
for p in pw6 k49; do
    sed -n '/^    _st_args=$/,/_st_args="--stylus/p' "$R/host/$p/boot/lib/container.sh" > "$T/st.sh"; echo '    fi; echo "ARGS=$_st_args"' >> "$T/st.sh"
    DESC="$p 启动显示桥时还没找过笔：当场找到并带上 --stylus"
    chk [ "$(sh -c 't() { :; }; input_find_stylus() { echo /dev/null; }; unset KFB_STYLUS; . "$1"' _ "$T/st.sh")" = "ARGS=--stylus /dev/null --stylus-ink 1" ]
    DESC="$p 没有笔的机型：不带 --stylus"
    chk [ "$(sh -c 't() { :; }; input_find_stylus() { echo; }; unset KFB_STYLUS; . "$1"' _ "$T/st.sh")" = "ARGS=" ]
    DESC="$p 这一段在 veradroid-epd run 之前"
    chk [ "$(grep -n 'KFB_STYLUS=$(input_find_stylus)' "$R/host/$p/boot/lib/container.sh" | head -1 | cut -d: -f1)" -lt "$(grep -n 'bin/veradroid-epd run' "$R/host/$p/boot/lib/container.sh" | head -1 | cut -d: -f1)" ]
done

DESC="tests/epd/run.py python3 -m py_compile"
chk python3 -m py_compile "$R/tests/epd/run.py"

DESC="tests/epd/run.py 包含 STYLUS_RECT / STYLUS_TOOL / STYLUS_ACTIVE 回归用例"
chk sh -c "grep -q 'STYLUS_RECT 40 120 1200 1600' '$R/tests/epd/run.py' && grep -q 'STYLUS_TOOL 2 3' '$R/tests/epd/run.py' && grep -q 'STYLUS_ACTIVE 1' '$R/tests/epd/run.py'"

echo "=== 结果: PASS=$PASS FAIL=$FAIL ==="
[ "$FAIL" -eq 0 ]
