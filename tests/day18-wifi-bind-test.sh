#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
# Day 18A (#367):
# 1) 锁屏唤醒后 Wi-Fi 假连接自愈（status.sh / network.sh / cmd.sh 三线 + MiniLogic / BlocksPanel / WifiActivity）
# 2) 设备已绑定状态直显（Token / BindGate / Update / HomeActivity + en.txt / ja.txt）
set -u
cd "$(dirname "$0")/.." || exit 2
fail() { echo "FAIL: $*"; exit 1; }
pass() { echo "PASS: $*"; }
T=$(mktemp -d) || exit 2
trap 'rm -rf "$T"' EXIT

# 1. 三线脚本语法与一致性校验
for h in pw6 k49 legacy; do
    for f in status.sh network.sh cmd.sh sleep.sh; do
        sh -n "host/$h/boot/lib/$f" || fail "syntax: host/$h/boot/lib/$f"
    done
done
cmp -s host/pw6/boot/lib/network.sh host/k49/boot/lib/network.sh || fail "pw6 vs k49 network.sh diverged"
pass "3-line sh -n & network.sh parity"

# 2. status.sh 假连接拦截单测（覆盖 pw6 / k49 / legacy）
for h in pw6 k49 legacy; do
    rm -rf "$T/st"
    mkdir -p "$T/st/w" "$T/st/x/ctl" "$T/st/vd" "$T/st/sys" "$T/st/bin" "$T/st/net/wlan0"
    cat > "$T/st/bin/lipc-get-prop" <<'EOF'
#!/bin/sh
case "$*" in
    *battLevel*) echo 80 ;;
    *isCharging*) echo 0 ;;
    *flIntensity*) echo 8 ;;
    *flMaxIntensity*) echo 24 ;;
    *screenSaverTimeout*) echo 600 ;;
    *alsLux*) echo -1 ;;
    *) echo "" ;;
esac
EOF
    cat > "$T/st/bin/ifconfig" <<'EOF'
#!/bin/sh
[ "$1" = "wlan0" ] && cat "$ST_IFCFG" 2>/dev/null || exit 1
EOF
    cat > "$T/st/bin/iwgetid" <<'EOF'
#!/bin/sh
cat "$ST_SSID" 2>/dev/null
EOF
    chmod +x "$T/st/bin/lipc-get-prop" "$T/st/bin/ifconfig" "$T/st/bin/iwgetid"

    run_status() {
        (
            set +u
            PATH="$T/st/bin:$PATH"
            W="$T/st/w"; X="$T/st/x"; VD="$T/st/vd"; SYS="$T/st/sys"
            NET_SYS="$T/st/net"; NET_ROUTE="$T/st/route"
            ST_IFCFG="$T/st/ifcfg"; ST_SSID="$T/st/ssid"
            HAS_WARMTH=0
            export PATH W X VD SYS NET_SYS NET_ROUTE ST_IFCFG ST_SSID HAS_WARMTH
            wifi_state() { cat "$T/st/ws"; }
            lowmem() { return 1; }
            kindle_ui_mode() { echo keep; }
            vd_timeout() { shift; "$@"; }
            . "host/$h/boot/lib/status.sh"
            status_write
        )
    }

    # Case A: 正常在线（operstate=up + 默认路由 + 合法 IP）
    echo 1 > "$T/st/ws"
    echo up > "$T/st/net/wlan0/operstate"
    printf 'Iface\tDestination\tGateway\tFlags\nwlan0\t00000000\t0101A8C0\t0003\n' > "$T/st/route"
    echo "wlan0     inet addr:192.168.1.50  Bcast:192.168.1.255" > "$T/st/ifcfg"
    echo "HomeWiFi" > "$T/st/ssid"
    run_status
    grep -q '^lanip=192\.168\.1\.50$' "$T/st/x/ctl/status" || fail "$h Case A: lanip missing"
    grep -q '^wificonn=1$' "$T/st/x/ctl/status" || fail "$h Case A: wificonn!=1"
    grep -q '^ssid=HomeWiFi$' "$T/st/x/ctl/status" || fail "$h Case A: ssid missing"

    # Case A2: 没有 iwgetid、wifid 的 connected 字段写 no（KPW5，#841）：有地址有路由就照样给出网络名
    : > "$T/st/ssid"
    printf '#!/bin/sh\necho "{"; echo "    essid = \\"CafeWiFi\\""; echo "    connected = \\"no\\""; echo "}"\n' > "$T/st/bin/lipc-hash-prop"; chmod +x "$T/st/bin/lipc-hash-prop"
    run_status
    grep -q '^ssid=CafeWiFi$' "$T/st/x/ctl/status" || fail "$h Case A2: ssid missing when wifid says connected=no"
    rm -f "$T/st/bin/lipc-hash-prop"; echo "HomeWiFi" > "$T/st/ssid"

    # Case B: 唤醒后假连接（残留 IP，但 operstate=down）-> 不得报假在线
    echo down > "$T/st/net/wlan0/operstate"
    run_status
    grep -q '^lanip=$' "$T/st/x/ctl/status" || fail "$h Case B: stale IP leaked when operstate=down"
    grep -q '^wificonn=0$' "$T/st/x/ctl/status" || fail "$h Case B: wificonn!=0 when operstate=down"
    grep -q '^ssid=$' "$T/st/x/ctl/status" || fail "$h Case B: stale ssid leaked when operstate=down"

    # Case C: 唤醒后假连接（operstate=up + 残留 IP，但无默认路由）-> 不得报假在线
    echo up > "$T/st/net/wlan0/operstate"
    printf 'Iface\tDestination\tGateway\tFlags\nwlan0\t0001A8C0\t00000000\t0001\n' > "$T/st/route"
    run_status
    grep -q '^lanip=$' "$T/st/x/ctl/status" || fail "$h Case C: stale IP leaked without default route"
    grep -q '^wificonn=0$' "$T/st/x/ctl/status" || fail "$h Case C: wificonn!=0 without default route"
    grep -q '^ssid=$' "$T/st/x/ctl/status" || fail "$h Case C: stale ssid leaked without default route"

    # Case D: 链路本地假地址 169.254.x.x -> 拒绝
    printf 'Iface\tDestination\tGateway\tFlags\nwlan0\t00000000\t0101A8C0\t0003\n' > "$T/st/route"
    echo "wlan0     inet addr:169.254.12.34  Bcast:169.254.255.255" > "$T/st/ifcfg"
    run_status
    grep -q '^lanip=$' "$T/st/x/ctl/status" || fail "$h Case D: link-local IP not rejected"
    grep -q '^wificonn=0$' "$T/st/x/ctl/status" || fail "$h Case D: wificonn!=0 for link-local IP"

    # Case E: Wi-Fi 关着（wifi=0）-> 忽略 wlan0，不报在线
    echo 0 > "$T/st/ws"
    echo "wlan0     inet addr:192.168.1.50  Bcast:192.168.1.255" > "$T/st/ifcfg"
    run_status
    grep -q '^lanip=$' "$T/st/x/ctl/status" || fail "$h Case E: wlan0 IP reported when wifi=0"
    grep -q '^wificonn=0$' "$T/st/x/ctl/status" || fail "$h Case E: wificonn!=0 when wifi=0"
done
pass "status.sh fake-connection filtering (pw6/k49/legacy)"

# 3. network.sh 唤醒后断连状态同步与一次性轻量自愈单测
for h in pw6 k49 legacy; do
    rm -rf "$T/nw"
    mkdir -p "$T/nw/w" "$T/nw/x/ctl" "$T/nw/bin" "$T/nw/net/wlan0"
    cat > "$T/nw/bin/ip" <<'EOF'
#!/bin/sh
case "$*" in
    route*) cat "$NW_ROUTE" 2>/dev/null ;;
    *"addr show"*) cat "$NW_ADDR" 2>/dev/null ;;
esac
EOF
    chmod +x "$T/nw/bin/ip"
    (
        set +u
        PATH="$T/nw/bin:$PATH"
        W="$T/nw/w"; X="$T/nw/x"; LOG="$T/nw/log"
        NET_SYS="$T/nw/net"; NET_UPTIME="$T/nw/uptime"; NET_RESOLV="$T/nw/resolv"
        NW_ROUTE="$T/nw/route"; NW_ADDR="$T/nw/addr"
        export PATH W X LOG NET_SYS NET_UPTIME NET_RESOLV NW_ROUTE NW_ADDR
        : > "$LOG"; : > "$NET_RESOLV"; touch "$W/booted"
        echo 2 > "$NET_SYS/wlan0/ifindex"
        . "host/$h/boot/lib/network.sh"
        t() { echo "$*" >> "$LOG"; }
        net_slirp_mode() { return 1; }
        net_frozen() { return 1; }
        wifi_state() { echo 1; }
        status_write() { echo "called" >> "$T/nw/status.calls"; }
        net_heal_kick() { echo "$1" >> "$T/nw/kick.calls"; }

        # 3a: net_host_up 拒绝 operstate=down 和 169.254.x.x
        echo "default via 192.168.1.1 dev wlan0" > "$NW_ROUTE"
        echo "    inet 192.168.1.50/24 dev wlan0" > "$NW_ADDR"
        echo "down" > "$NET_SYS/wlan0/operstate"
        net_host_up && exit 11
        echo "up" > "$NET_SYS/wlan0/operstate"
        echo "    inet 169.254.5.6/16 dev wlan0" > "$NW_ADDR"
        net_host_up && exit 12
        echo "    inet 192.168.1.50/24 dev wlan0" > "$NW_ADDR"
        net_host_up || exit 13

        # 3b: net_watch_tick 唤醒后 35 秒（过 25s grace，在 60s 内）从在线掉成 none -> 同步状态 + 触发一次 resume 自愈
        echo "wlan0 2 192.168.1.50/24 192.168.1.1 " > "$W/net.sig"
        echo "100" > "$W/sleep.wake_up"
        echo "7" > "$W/wake.gen"
        echo "135.00 1.00" > "$NET_UPTIME"
        : > "$NW_ROUTE"
        rm -f "$W/net.sig.cache"
        net_watch_tick
        [ "$(wc -l < "$T/nw/status.calls" | tr -d ' ')" -ge 1 ] || exit 14
        [ "$(cat "$T/nw/kick.calls")" = "resume" ] || exit 15

        # 3c: 同一次 wake.gen 下不再重复触发自愈（防耗电/循环）
        echo "wlan0 2 192.168.1.50/24 192.168.1.1 " > "$W/net.sig"
        rm -f "$W/net.sig.cache"
        net_watch_tick
        [ "$(wc -l < "$T/nw/kick.calls" | tr -d ' ')" = "1" ] || exit 16

        # 3d: 用户主动关 Wi-Fi (wifi.useroff) 时不触发自愈
        echo "8" > "$W/wake.gen"
        touch "$W/wifi.useroff"
        echo "wlan0 2 192.168.1.50/24 192.168.1.1 " > "$W/net.sig"
        rm -f "$W/net.sig.cache"
        net_watch_tick
        [ "$(wc -l < "$T/nw/kick.calls" | tr -d ' ')" = "1" ] || exit 17
    ) || fail "$h network.sh unit test failed (rc=$?)"
done
pass "network.sh net_host_up & post-wake one-shot self-heal (pw6/k49/legacy)"

# 4. cmd.sh wifi_current 在断网时不报假连接
for h in pw6 k49 legacy; do
    rm -rf "$T/cm"
    mkdir -p "$T/cm/bin"
    cat > "$T/cm/bin/lipc-hash-prop" <<'EOF'
#!/bin/sh
printf 'connected = "yes"\nessid = "StaleAP"\n'
EOF
    chmod +x "$T/cm/bin/lipc-hash-prop"
    out=$(
        set +u
        PATH="$T/cm/bin:$PATH"
        . "host/$h/boot/lib/cmd.sh"
        wifi_state() { echo 1; }
        net_host_up() { return 1; }
        wifi_current
    )
    [ -z "$out" ] || fail "$h cmd.sh wifi_current returned '$out' when net_host_up=1"
done
pass "cmd.sh wifi_current suppresses stale SSID when disconnected (pw6/k49/legacy)"

# 5. JVM 单测：MiniLogic.isValidLanIp / wifiState / wifiConnected
S=android/packages/VeraHome/src/com/veradroid/home
mkdir -p "$T/j/com/veradroid/home"
cat > "$T/j/com/veradroid/home/MiniWifiTest.java" <<'EOF'
package com.veradroid.home;

public class MiniWifiTest {
    private static void check(boolean cond, String msg) {
        if (!cond) throw new RuntimeException("ASSERT FAILED: " + msg);
    }
    public static void main(String[] args) {
        check(MiniLogic.isValidLanIp("192.168.1.50"), "valid lan ip");
        check(MiniLogic.isValidLanIp("10.0.0.2"), "valid 10.x");
        check(!MiniLogic.isValidLanIp(null), "null ip");
        check(!MiniLogic.isValidLanIp(""), "empty ip");
        check(!MiniLogic.isValidLanIp("0.0.0.0"), "0.0.0.0");
        check(!MiniLogic.isValidLanIp("127.0.0.1"), "127.0.0.1");
        check(!MiniLogic.isValidLanIp("169.254.12.34"), "link-local 169.254");
        check(MiniLogic.wifiState("0", "192.168.1.50") == MiniLogic.WIFI_OFF, "wifi off");
        check(MiniLogic.wifiState("1", "169.254.1.2") == MiniLogic.WIFI_NOLINK, "link-local nolink");
        check(MiniLogic.wifiState("1", "192.168.1.50") == MiniLogic.WIFI_LINK, "valid link");
        check(!MiniLogic.wifiConnected("1", "192.168.1.50", "0"), "wificonn=0 overrides stale ip");
        check(!MiniLogic.wifiConnected("1", "", "1"), "empty ip not connected");
        check(!MiniLogic.wifiConnected("0", "192.168.1.50", "1"), "wifi=0 not connected");
        check(MiniLogic.wifiConnected("1", "192.168.1.50", "1"), "connected ok");
        check(MiniLogic.wifiConnected("1", "192.168.1.50", null), "backward compat without wificonn");
        System.out.println("MiniWifiTest OK");
    }
}
EOF
if command -v javac >/dev/null 2>&1 && javac -version >/dev/null 2>&1 && java -version >/dev/null 2>&1; then
    javac -d "$T/j" "$S/MiniLogic.java" "$T/j/com/veradroid/home/MiniWifiTest.java" || fail "javac MiniLogic failed"
    java -cp "$T/j" com.veradroid.home.MiniWifiTest || fail "MiniWifiTest failed"
    pass "MiniLogic JVM unit tests"
else
    grep -q 'static boolean isValidLanIp' "$S/MiniLogic.java" || fail "MiniLogic.isValidLanIp missing"
    grep -q '169\.254\.' "$S/MiniLogic.java" || fail "MiniLogic missing 169.254 filter"
    grep -q 'static boolean wifiConnected' "$S/MiniLogic.java" || fail "MiniLogic.wifiConnected missing"
    pass "MiniLogic static checks (no local JDK)"
fi

# 6. VeraHome 源码与词条校验（Wi-Fi + 设备已绑定状态直显）
grep -q 'MiniLogic.wifiConnected' "$S/BlocksPanel.java" || fail "BlocksPanel missing MiniLogic.wifiConnected"
grep -q 'MiniLogic.wifiConnected' "$S/WifiActivity.java" || fail "WifiActivity missing MiniLogic.wifiConnected"
grep -q '"status".equals(path)' "$S/WifiActivity.java" || fail "WifiActivity does not watch status"
grep -q 'static boolean isBound' "$S/Token.java" || fail "Token.isBound missing"
grep -q 'static String boundUser' "$S/Token.java" || fail "Token.boundUser missing"
grep -q 'static void verifyBindStatus' "$S/Update.java" || fail "Update.verifyBindStatus missing"
grep -q '/api/store/status' "$S/Update.java" || fail "Update.verifyBindStatus missing /api/store/status"
grep -q 'accountBindEntry()' "$S/HomeActivity.java" || fail "HomeActivity missing accountBindEntry"
grep -q 'boundStatusDialog()' "$S/HomeActivity.java" || fail "HomeActivity missing boundStatusDialog"
grep -q 'Token.setBoundUser' "$S/BindGate.java" || fail "BindGate missing Token.setBoundUser"

for f in android/packages/VeraHome/assets/i18n/en.txt android/packages/VeraHome/assets/i18n/ja.txt; do
    for k in "当前未连接，点击已保存网络可立即重连" "账号绑定" "已绑定" "当前状态：已绑定" "正在校验云端绑定状态…" "解除本地绑定" "重新绑定"; do
        grep -Fq "${k}	" "$f" || fail "$f missing key: $k"
    done
done
pass "VeraHome binding & Wi-Fi source + i18n checks"

# 7. 确保未触碰 ReaderActivity.java
if git diff --name-only HEAD | grep -q 'ReaderActivity\.java'; then
    fail "ReaderActivity.java must NOT be modified by 18A"
fi
pass "ReaderActivity.java untouched"

echo "ALL DAY18A CHECKS PASSED"
