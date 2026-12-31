#!/bin/sh
# #681（pw6 2.0.209：夜间模式关掉以后隔很久才生效；日志里连着切夜间模式，每次“设置已应用”都隔 21 秒）。
# 以前每次应用设置都调 time_format_apply；TIME_12_24=auto 时它不限时地问 Kindle 的设置服务，Kindle 界面冻结着就等到
# lipc 自己超时（约 20 秒），命令循环被卡住，紧跟着的下一条命令要等它。现在：
# 1. 只在这次改了 TIME_12_24 / TZ_OVERRIDE 时才同步时间格式和时区（Mini 早就是这样）；
# 2. 那一句查询限 2 秒（vd_timeout），问不到就不改。
cd "$(dirname "$0")/.." || exit 2
fail=0
F() { echo "FAIL $*"; fail=1; }
T=$(mktemp -d) || exit 2
trap 'rm -rf "$T"' EXIT
for h in pw6 k49 legacy; do
    s=host/$h/boot/lib/settings.sh z=host/$h/boot/lib/tz.sh
    # 查询限时：把函数取出来真跑，vd_timeout 用记账的替身
    sed -n '/^time_format_apply() {/,/^}/p' $z > "$T/tf.sh"
    grep -q 'lipc-get-prop com.lab126.kppsettings timeFormat' "$T/tf.sh" || { F "$h: cannot extract time_format_apply"; continue; }
    grep 'lipc-get-prop com.lab126.kppsettings timeFormat' "$T/tf.sh" | grep -v '^ *#' | grep -q 'vd_timeout 2 lipc-get-prop' || F "$h: the Kindle time-format query must go through vd_timeout 2"
    rm -rf "$T/sys"; mkdir -p "$T/sys/data"
    mkdir -p "$T/bin"; printf '#!/bin/sh\necho "direct lipc" >> "$SYS/calls"\n' > "$T/bin/lipc-get-prop"; chmod +x "$T/bin/lipc-get-prop"
    o=$( SYS="$T/sys" TIME_12_24=auto PATH="$T/bin:$PATH" sh -c '
        vd_timeout() { echo "tmo $*" >> "$SYS/calls"; echo 24; }
        adb_sh_t() { echo "adb $*" >> "$SYS/calls"; return 0; }
        t() { :; }
        . "$1"; time_format_apply; cat "$SYS/calls"' sh "$T/tf.sh" 2>&1 )
    echo "$o" | grep -q '^tmo 2 lipc-get-prop com.lab126.kppsettings timeFormat$' || F "$h: auto mode must ask through vd_timeout 2: [$o]"
    echo "$o" | grep -q 'direct lipc' && F "$h: auto mode still calls lipc without a limit"
    echo "$o" | grep -q '^adb 20 settings put system time_12_24 24$' || F "$h: the value from the Kindle must still be applied: [$o]"
    # 问不到（超时返回空）：什么都不改
    rm -rf "$T/sys"; mkdir -p "$T/sys/data"
    o=$( SYS="$T/sys" TIME_12_24=auto sh -c '
        vd_timeout() { return 124; }; adb_sh_t() { echo "adb $*" >> "$SYS/calls"; }; t() { :; }
        . "$1"; time_format_apply; cat "$SYS/calls" 2>/dev/null' sh "$T/tf.sh" 2>&1 )
    [ -z "$o" ] || F "$h: no answer from the Kindle: nothing may be changed: [$o]"
    # 手动 12 / 24：不问 Kindle
    rm -rf "$T/sys"; mkdir -p "$T/sys/data"
    o=$( SYS="$T/sys" TIME_12_24=12 sh -c '
        vd_timeout() { echo "tmo $*" >> "$SYS/calls"; }; adb_sh_t() { echo "adb $*" >> "$SYS/calls"; return 0; }; t() { :; }
        . "$1"; time_format_apply; cat "$SYS/calls"' sh "$T/tf.sh" 2>&1 )
    echo "$o" | grep -q '^tmo ' && F "$h: a fixed 12 / 24 setting must not ask the Kindle"
    echo "$o" | grep -q '^adb 20 settings put system time_12_24 12$' || F "$h: fixed 12h must be applied: [$o]"

    # 应用设置：只有改了 TIME_12_24 / TZ_OVERRIDE 才同步
    sed -n '/^settings_apply() {/,/^}/p' $s > "$T/sa.sh"
    grep -q "grep -qE '^(TIME_12_24|TZ_OVERRIDE)=' \"\$sfile.upd\" 2>/dev/null && sa_tz_ch=1" "$T/sa.sh" || F "$h: settings_apply must set sa_tz_ch only when TIME_12_24 / TZ_OVERRIDE changed"
    grep -q 'sa_tz_ch=0' "$T/sa.sh" || F "$h: sa_tz_ch must be reset on every apply"
    awk '/if \[ "\$sa_tz_ch" = 1 \] && alive \$W\/pid; then/ { on = 1 } on { print } on && /^    fi$/ { exit }' "$T/sa.sh" > "$T/blk"
    grep -q 'time_format_apply' "$T/blk" && grep -q 'tz_sync_live' "$T/blk" || F "$h: the time-format / time-zone sync must sit inside the sa_tz_ch block"
    [ "$(grep -v '^ *#' "$T/sa.sh" | grep -c 'time_format_apply')" = 1 ] || F "$h: time_format_apply must be called in one place only (inside the block)"
    [ "$(grep -v '^ *#' "$T/sa.sh" | grep -c 'tz_sync_live')" = 1 ] || F "$h: tz_sync_live must be called in one place only (inside the block)"
done
[ $fail = 0 ] && echo "settings-timefmt: ok" || { echo "settings-timefmt: FAIL"; exit 1; }
