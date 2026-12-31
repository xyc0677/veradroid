#!/bin/sh
# #517 专项回归测试：长时间锁屏唤醒后检查系统更新连接修复（SysUpdate + webadmin updatefetch + network.sh 三线）
set -u
HERE=$(cd "$(dirname "$0")" && pwd)
REPO=$(dirname "$HERE")
FAIL=0
pass() { printf '  [PASS] %s\n' "$1"; }
fail() { printf '  [FAIL] %s\n' "$1"; FAIL=$((FAIL + 1)); }

echo "=== day12-update-net-test (#517) ==="

# 1. 静态检查 SysUpdate.java
SYSUP="$REPO/android/packages/VeraHome/src/com/veradroid/home/SysUpdate.java"
for pat in \
    'setUseCaches\(false\)' \
    'setRequestProperty\("Connection", "close"\)' \
    'setRequestProperty\("Cache-Control", "no-cache"\)' \
    'HostLink\.cmd\("netcheck"\)' \
    'HostReq\.run\(ctx, "updatefetch"' \
    'parseResponse\(' \
    'getViaHost\(' \
    'kickHostNetHeal\('
do
    if grep -qE "$pat" "$SYSUP"; then
        pass "SysUpdate.java matches $pat"
    else
        fail "SysUpdate.java missing $pat"
    fi
done

# 2. 三线 webadmin.sh 与 network.sh 语法及一致性检查
for line in pw6 k49 legacy; do
    sh -n "$REPO/host/$line/boot/lib/webadmin.sh" && pass "$line webadmin.sh sh -n" || fail "$line webadmin.sh sh -n"
    sh -n "$REPO/host/$line/boot/lib/network.sh" && pass "$line network.sh sh -n" || fail "$line network.sh sh -n"
    grep -q 'updatefetch)' "$REPO/host/$line/boot/lib/webadmin.sh" && pass "$line webadmin.sh has updatefetch verb" || fail "$line webadmin.sh missing updatefetch verb"
    grep -q 'net_slirp_alive()' "$REPO/host/$line/boot/lib/network.sh" && pass "$line network.sh has net_slirp_alive" || fail "$line network.sh missing net_slirp_alive"
    grep -q 'net_dns_flush()' "$REPO/host/$line/boot/lib/network.sh" && pass "$line network.sh has net_dns_flush" || fail "$line network.sh missing net_dns_flush"
done
cmp -s "$REPO/host/pw6/boot/lib/webadmin.sh" "$REPO/host/k49/boot/lib/webadmin.sh" \
    && cmp -s "$REPO/host/pw6/boot/lib/webadmin.sh" "$REPO/host/legacy/boot/lib/webadmin.sh" \
    && pass "webadmin.sh identical across pw6/k49/legacy" \
    || fail "webadmin.sh differs across lines"

# 3. 动态测试 wa_updatefetch（白名单、SSRF 防护、network.conf 解析、curl 选项与输出格式）
TMP=$(mktemp -d "${TMPDIR:-/tmp}/day12-upd.XXXXXX")
trap 'rm -rf "$TMP"' EXIT

cat > "$TMP/curl" <<'EOF'
#!/bin/sh
out=""
url=""
printf '%s\n' "$*" > "$MOCK_LOG"
while [ $# -gt 0 ]; do
    case "$1" in
        -o) out=$2; shift 2 ;;
        -w|-H|-x|--resolve|--dns-servers|--max-redirs|--connect-timeout|--max-time) shift 2 ;;
        http://*|https://*) url=$1; shift ;;
        *) shift ;;
    esac
done
if [ "${MOCK_CURL_FAIL:-0}" = 1 ]; then
    printf '000'
    exit 6
fi
printf '{"version":"2.0.999","url":"https://veradroid.wenjin.jp/dl.tgz"}' > "$out"
printf '%s' "${MOCK_HTTP_CODE:-200}"
exit 0
EOF
chmod +x "$TMP/curl"

cat > "$TMP/net.conf" <<'EOF'
VD_PROXY="http://127.0.0.1:7890"
VD_IP=1.2.3.4
VD_DNS=223.5.5.5
EOF

(
    PATH="$TMP:$PATH"
    W="$TMP/w" X="$TMP/x" SYS="$TMP/sys" VD="$TMP/vd"
    mkdir -p "$W" "$X/ctl" "$SYS" "$VD"
    t() { :; }
    . "$REPO/host/pw6/boot/lib/webadmin.sh"

    # 3a. 拒绝非官网 URL
    rm -f "$TMP/curl.args"
    MOCK_LOG="$TMP/curl.args"
    export MOCK_LOG
    r=$(wa_updatefetch "https://evil.example/api/bootstrap" 2>/dev/null)
    [ "$r" = "error=badurl" ] && [ ! -f "$TMP/curl.args" ] || exit 11

    # 3b. 拒绝官网非白名单路径与路径穿越
    r=$(wa_updatefetch "https://veradroid.wenjin.jp/admin/secret" 2>/dev/null)
    [ "$r" = "error=badurl" ] || exit 12
    r=$(wa_updatefetch "https://veradroid.wenjin.jp/static/bootstrap-../../etc/passwd.json" 2>/dev/null)
    [ "$r" = "error=badurl" ] || exit 13

    # 3c. 拒绝含 shell 元字符的 URL
    r=$(wa_updatefetch 'https://veradroid.wenjin.jp/api/bootstrap?t=1;id' 2>/dev/null)
    [ "$r" = "error=badurl" ] || exit 14

    # 3d. 放行白名单 URL 并传递 network.conf + Connection: close
    VD_NETCONF="$TMP/net.conf"
    r=$(wa_updatefetch "https://veradroid.wenjin.jp/api/bootstrap?t=12345&device_id=abc" 2>/dev/null)
    rc=$?
    [ "$rc" = 0 ] || exit 15
    first=$(printf '%s\n' "$r" | sed -n 1p)
    second=$(printf '%s\n' "$r" | sed -n 2p)
    [ "$first" = "http=200" ] || exit 16
    printf '%s' "$second" | grep -q '"version":"2.0.999"' || exit 17
    grep -q -- '-4 --http1.1' "$TMP/curl.args" || exit 18
    grep -q -- '-x http://127.0.0.1:7890' "$TMP/curl.args" || exit 19
    grep -q -- '--resolve veradroid.wenjin.jp:443:1.2.3.4' "$TMP/curl.args" || exit 20
    grep -q -- '--dns-servers 223.5.5.5' "$TMP/curl.args" || exit 21
    grep -q 'Connection: close' "$TMP/curl.args" || exit 22

    # 3e. 放行 changelog 与 static bootstrap-*.json
    r=$(wa_updatefetch "https://veradroid.wenjin.jp/api/changelog?line=pw6&since=2.0.1" 2>/dev/null)
    [ "$(printf '%s\n' "$r" | sed -n 1p)" = "http=200" ] || exit 23
    r=$(wa_updatefetch "https://veradroid.wenjin.jp/static/bootstrap-pw6.json?t=99" 2>/dev/null)
    [ "$(printf '%s\n' "$r" | sed -n 1p)" = "http=200" ] || exit 24

    # 3f. curl 失败返回 error=curl:6
    MOCK_CURL_FAIL=1
    export MOCK_CURL_FAIL
    r=$(wa_updatefetch "https://veradroid.wenjin.jp/api/bootstrap?t=1" 2>/dev/null)
    rc=$?
    [ "$rc" != 0 ] && [ "$r" = "error=curl:6" ] || exit 25
) && pass "wa_updatefetch whitelist, SSRF guard, network.conf, and response format" \
  || fail "wa_updatefetch dynamic test failed (rc=$?)"

# 4. 动态测试三线 network.sh（resolv.conf 空保护、死 slirp 检测、唤醒超时重置 net.sig、net_dns_flush 调用）
for line in pw6 k49 legacy; do
    (
        set +u
        W="$TMP/net-$line/w" X="$TMP/net-$line/x" FZ="$TMP/net-$line/fz" VD="$TMP/net-$line/vd"
        mkdir -p "$W" "$X/ctl" "$FZ" "$VD"
        : > "$W/booted"
        t() { :; }
        hostns() { return 1; }
        . "$REPO/host/$line/boot/lib/network.sh"

        # 4a. net_slirp_dns 空保护与更新
        printf 'nameserver 192.168.1.1\n' > "$W/resolv.conf"
        dns_upstream() { :; }
        net_slirp_dns force
        [ "$(cat "$W/resolv.conf")" = "nameserver 192.168.1.1" ] || exit 31
        dns_upstream() { printf '10.0.0.1\n223.5.5.5\n'; }
        net_slirp_dns
        grep -q 'nameserver 10.0.0.1' "$W/resolv.conf" || exit 32

        # 4b. net_watch_tick 检测死 slirp4netns 进程立即触发 slirp-dead
        echo "wlan0 3 192.168.1.50/24 192.168.1.1 192.168.1.1," > "$W/net.sig"
        echo "999999" > "$W/slirp.pid"
        echo "100 ok" > "$W/net.last"
        NET_UPTIME="$TMP/net-$line/uptime"
        echo "120.00 0.00" > "$NET_UPTIME"
        net_sig() { echo "wlan0 3 192.168.1.50/24 192.168.1.1 192.168.1.1,"; }
        net_frozen() { return 1; }
        KICKED=""
        net_heal_kick() { KICKED="$1"; }
        net_watch_tick
        [ "$KICKED" = "slirp-dead" ] || exit 33

        # 4c. net_heal resume 等待超时后将 net.sig 置为 none，避免迟到 Wi-Fi 拿回相同 IP 被漏检
        echo "wlan0 3 192.168.1.50/24 192.168.1.1 192.168.1.1," > "$W/net.sig"
        touch "$W/wifi.useroff"
        net_host_up() { return 1; }
        # 先验证无 useroff 且直接超时的分支
        rm -f "$W/wifi.useroff"
        wifi_wake_query() { WQ_WS=1; WQ_WPA=DISCONNECTED; WQ_CM=DISCONNECTED; WQ_TO=; }
        wifi_wake_heal() { :; }
        wifi_state() { echo 1; }
        sleep() { :; }
        net_heal resume
        [ "$(cat "$W/net.sig")" = "none" ] || exit 34

        # 随后 Wi-Fi 迟到恢复了相同 IP/网关/DNS，net_watch_tick 必须触发 change
        echo "120.00 0.00" > "$NET_UPTIME"
        echo "$$" > "$W/slirp.pid"
        KICKED=""
        net_watch_tick
        [ "$KICKED" = "change" ] || exit 35

        # 4d. net_heal 发现 slirp4netns 已死，直接重启 slirp + 刷 DNS 缓存并跳过首轮 48s probe 等待
        echo "999999" > "$W/slirp.pid"
        net_host_up() { return 0; }
        RE_CNT=0; FL_CNT=0; PR_CNT=0
        net_slirp_restart() { RE_CNT=$((RE_CNT + 1)); echo "$$" > "$W/slirp.pid"; }
        net_dns_flush() { FL_CNT=$((FL_CNT + 1)); }
        net_probe() { PR_CNT=$((PR_CNT + 1)); NP_OK="www.baidu.com"; return 0; }
        net_heal user
        [ "$RE_CNT" = 1 ] && [ "$FL_CNT" -ge 1 ] && [ "$PR_CNT" = 1 ] || exit 36
    ) && pass "$line network.sh dynamic wake-heal & slirp-dead recovery" \
      || fail "$line network.sh dynamic test failed (rc=$?)"
done

if [ "$FAIL" -ne 0 ]; then
    echo "=== FAILED: $FAIL ==="
    exit 1
fi
echo "=== day12-update-net-test: ALL PASS ==="
