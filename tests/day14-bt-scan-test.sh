#!/bin/sh
# Day14 专项回归测试：
#  - #514 / #515: PW6 shanwan Q37XSP 手柄 X 档配对搜不到
#  - #531: KPW5 智联纵横 HBTR002-XTE 蓝牙翻页器搜不到 / 完整版蓝牙打不开
set -u
cd "$(dirname "$0")/.." || exit 2
fail=0
F() { echo "FAIL: $*"; fail=1; }

# 1. 三线 bt.sh 语法与字节一致
for h in pw6 k49 legacy; do
    sh -n "host/$h/boot/lib/bt.sh" || F "host/$h/boot/lib/bt.sh syntax error"
done
cmp -s host/pw6/boot/lib/bt.sh host/k49/boot/lib/bt.sh || F "k49 bt.sh differs from pw6"
cmp -s host/pw6/boot/lib/bt.sh host/legacy/boot/lib/bt.sh || F "legacy bt.sh differs from pw6"

T=$(mktemp -d) || exit 2
trap 'rm -rf "$T"' EXIT

# 构造公共 mock 工具目录
BIN=$T/bin
mkdir -p "$BIN" "$T/work" "$T/x/ctl"

cat > "$BIN/lipc-get-prop" <<'EOF'
#!/bin/sh
S="$MOCK_STATE"
# 去掉可选标志
while [ $# -gt 0 ]; do case "$1" in -*) shift ;; *) break ;; esac; done
src=$1; prop=$2
echo "get $src $prop" >> "$S/log"
if [ "$src" = "com.lab126.cmd" ] && [ "$prop" = "wirelessEnable" ]; then
    cat "$S/wireless" 2>/dev/null || echo 1
    exit 0
fi
if [ "$src" = "com.lab126.btfd" ]; then
    case "$prop" in
        BTstate)
            [ -f "$S/svc_dead" ] && exit 1
            cat "$S/btstate" 2>/dev/null
            exit 0 ;;
        isBtchRunning)
            cat "$S/btch" 2>/dev/null || echo 0
            exit 0 ;;
    esac
fi
exit 1
EOF

cat > "$BIN/lipc-set-prop" <<'EOF'
#!/bin/sh
S="$MOCK_STATE"
flag=""
while [ $# -gt 0 ]; do case "$1" in -*) flag=$1; shift ;; *) break ;; esac; done
src=$1; prop=$2; val=$3
echo "set $flag $src $prop $val" >> "$S/log"
[ -f "$S/svc_dead" ] && exit 1
case "$prop" in
    StartDiscovery)
        [ -f "$S/no_start_disc" ] && exit 1
        if [ -f "$S/disc_on_start" ]; then
            cat "$S/disc_on_start" > "$S/ListDiscovered"
        fi
        exit 0 ;;
    StartLeDiscovery)
        if [ -f "$S/le_on_start" ]; then
            cat "$S/le_on_start" > "$S/ListLeDiscovered"
        fi
        exit 0 ;;
    StopDiscovery|StopLeDiscovery|ClearDiscovered|BTflightMode|BTkeepOnInFlightMode)
        exit 0 ;;
    triggerBTscan)
        if [ -f "$S/disc_on_btch" ]; then
            cat "$S/disc_on_btch" >> "$S/ListDiscovered"
        fi
        exit 0 ;;
    BTenable)
        if [ "$val" = 1 ]; then
            n=$(cat "$S/enable_cnt" 2>/dev/null || echo 0)
            n=$((n + 1))
            echo "$n" > "$S/enable_cnt"
            need=$(cat "$S/enable_need" 2>/dev/null || echo 1)
            if [ "$n" -ge "$need" ]; then
                echo 1 > "$S/btstate"
            fi
        else
            echo 0 > "$S/btstate"
        fi
        exit 0 ;;
esac
exit 0
EOF

cat > "$BIN/lipc-hash-prop" <<'EOF'
#!/bin/sh
S="$MOCK_STATE"
cat >/dev/null
while [ $# -gt 0 ]; do case "$1" in -*) shift ;; *) break ;; esac; done
src=$1; prop=$2
[ -f "$S/svc_dead" ] && exit 1
[ -f "$S/$prop" ] && cat "$S/$prop"
exit 0
EOF

cat > "$BIN/rfkill" <<'EOF'
#!/bin/sh
echo "rfkill $*" >> "$MOCK_STATE/log"
exit 0
EOF

cat > "$BIN/initctl" <<'EOF'
#!/bin/sh
echo "initctl $*" >> "$MOCK_STATE/log"
if [ "$1" = start ] && [ "$2" = btfd ] && [ -f "$MOCK_STATE/svc_wakeable" ]; then
    rm -f "$MOCK_STATE/svc_dead"
    echo 0 > "$MOCK_STATE/btstate"
fi
exit 0
EOF

cat > "$BIN/pidof" <<'EOF'
#!/bin/sh
exit 1
EOF

chmod 755 "$BIN"/*

run_bt() {
    _sc=$1; shift
    S="$T/sc_$_sc"
    rm -rf "$S" "$T/work" "$T/x/ctl"
    mkdir -p "$S" "$T/work" "$T/x/ctl"
    : > "$S/log"
    MOCK_STATE="$S" PATH="$BIN:$PATH" W="$T/work" X="$T/x" \
        BT_SCAN_STEP_SEC=0 BT_SCAN_DISC_ROUNDS=2 BT_SCAN_BTCH_ROUNDS=2 \
        BT_POWER_WAIT_SEC=1 BT_SVC_WAIT_SEC=1 \
        sh -c '
            t() { echo "$*" >> "$W/t.log"; }
            alive() { return 1; }
            status_write() { echo written >> "$W/status.written"; }
            . ./host/pw6/boot/lib/bt.sh
            '"$*"'
        '
}

# 2. bt_hash / bt_list_write 兼容性测试：shanwan 手柄 + HBTR002-XTE 翻页器 + 无名设备 + 12位/连字符MAC
run_bt parse '
    cat > "$MOCK_STATE/ListDiscovered" <<EOT
Hash Index: 0
	device_name = "ShanWan Q37XSP"
	bd_addr = "aa:bb:cc:11:22:33"
	is_paired = (0)
	is_connected = (0)
Hash Index: 1
	bd_name = ""
	bd_address = "11-22-33-44-55-66"
EOT
    cat > "$MOCK_STATE/ListLeDiscovered" <<EOT
Hash Index: 0
	name = "HBTR002-XTE"
	mac = "aabbcc445566"
	paired = (0)
	connected = (0)
EOT
    bt_list_write
'
L="$T/x/ctl/bt.list"
grep -q '^ShanWan Q37XSP	AA:BB:CC:11:22:33	0	0$' "$L" || F "ShanWan Q37XSP not parsed: $(cat "$L")"
grep -q '^HBTR002-XTE	AA:BB:CC:44:55:66	0	0$' "$L" || F "HBTR002-XTE BLE device not parsed: $(cat "$L")"
grep -q '^11:22:33:44:55:66	11:22:33:44:55:66	0	0$' "$L" || F "unnamed BLE device filtered out: $(cat "$L")"

# 3. 已配对设备原先无名（用 MAC 占位），后续扫描到真实名后应更新名称
run_bt rename '
    cat > "$MOCK_STATE/ListPaired" <<EOT
Hash Index: 0
	bd_name = "AA:BB:CC:44:55:66"
	bd_address = "aa:bb:cc:44:55:66"
	is_paired = (1)
EOT
    cat > "$MOCK_STATE/ListDiscovered" <<EOT
Hash Index: 0
	bd_name = "HBTR002-XTE"
	bd_address = "aa:bb:cc:44:55:66"
EOT
    bt_list_write
'
grep -q '^HBTR002-XTE	AA:BB:CC:44:55:66	1	0$' "$T/x/ctl/bt.list" || F "MAC placeholder name not upgraded: $(cat "$T/x/ctl/bt.list")"

# 4. bt_scan 场景 A：旧缓存已存在设备，StartDiscovery 未发现新设备 -> 必须补跑 triggerBTscan
run_bt stale_cache '
    echo 1 > "$MOCK_STATE/btstate"
    cat > "$MOCK_STATE/ListDiscovered" <<EOT
Hash Index: 0
	bd_name = "Old Neighbor TV"
	bd_address = "00:11:22:33:44:55"
EOT
    cat > "$MOCK_STATE/disc_on_btch" <<EOT
Hash Index: 1
	bd_name = "HBTR002-XTE"
	bd_address = "aa:bb:cc:44:55:66"
EOT
    bt_scan
'
grep -q 'set .* StopDiscovery 1' "$T/sc_stale_cache/log" || F "bt_scan did not clear previous discovery before starting"
grep -q 'set .* triggerBTscan 1' "$T/sc_stale_cache/log" || F "bt_scan skipped triggerBTscan when StartDiscovery found no NEW device"
grep -q '^HBTR002-XTE	AA:BB:CC:44:55:66	0	0$' "$T/x/ctl/bt.list" || F "HBTR002-XTE missing after triggerBTscan fallback"
grep -q '^ok=1$' "$T/x/ctl/bt.result" || F "stale_cache scan did not finish ok=1"

# 5. bt_scan 场景 B：StartDiscovery + StartLeDiscovery 扫出新设备 -> 不必再跑 triggerBTscan，且结束时调 StopDiscovery
run_bt disc_ok '
    echo 1 > "$MOCK_STATE/btstate"
    cat > "$MOCK_STATE/disc_on_start" <<EOT
Hash Index: 0
	bd_name = "ShanWan Q37XSP"
	bd_address = "aa:bb:cc:11:22:33"
EOT
    cat > "$MOCK_STATE/le_on_start" <<EOT
Hash Index: 0
	bd_name = "HBTR002-XTE"
	bd_address = "aa:bb:cc:44:55:66"
EOT
    bt_scan
'
grep -q 'set .* StartDiscovery 1' "$T/sc_disc_ok/log" || F "StartDiscovery not invoked"
grep -q 'set .* StartLeDiscovery 1' "$T/sc_disc_ok/log" || F "StartLeDiscovery not invoked"
grep -q 'set .* triggerBTscan 1' "$T/sc_disc_ok/log" && F "triggerBTscan should not run when StartDiscovery found new devices"
grep -q '^ShanWan Q37XSP	AA:BB:CC:11:22:33	0	0$' "$T/x/ctl/bt.list" || F "ShanWan Q37XSP missing in disc_ok"
grep -q '^HBTR002-XTE	AA:BB:CC:44:55:66	0	0$' "$T/x/ctl/bt.list" || F "HBTR002-XTE missing in disc_ok"

# 6. bt_power 场景 D：飞行模式 + 第一次 BTenable 1 失败，第二轮自动重试成功
run_bt power_retry '
    echo 0 > "$MOCK_STATE/btstate"
    echo 0 > "$MOCK_STATE/wireless"
    echo 2 > "$MOCK_STATE/enable_need"
    bt_power 1
'
grep -q '^rfkill unblock bluetooth$' "$T/sc_power_retry/log" || F "rfkill unblock not called"
grep -q 'set .* BTflightMode 0' "$T/sc_power_retry/log" || F "BTflightMode 0 not called"
grep -q 'set .* BTkeepOnInFlightMode 1' "$T/sc_power_retry/log" || F "BTkeepOnInFlightMode 1 not called under flight mode"
grep -q '^ok=1$' "$T/x/ctl/bt.result" || F "bt_power retry did not succeed: $(cat "$T/x/ctl/bt.result")"
[ "$(cat "$T/sc_power_retry/enable_cnt")" -ge 2 ] || F "bt_power did not retry BTenable"

# 7. bt_power 场景 E：btfd 服务挂起/未启动 -> initctl 自愈拉起并成功开启蓝牙
run_bt power_wake '
    touch "$MOCK_STATE/svc_dead" "$MOCK_STATE/svc_wakeable"
    bt_power 1
'
grep -q '^initctl start btfd$' "$T/sc_power_wake/log" || F "bt_ensure_service did not wake btfd via initctl"
grep -q '^ok=1$' "$T/x/ctl/bt.result" || F "bt_power failed after waking btfd: $(cat "$T/x/ctl/bt.result")"

# 8. bt_power 场景 F：btfd 彻底无响应 -> 明确返回 error=service
run_bt power_dead '
    touch "$MOCK_STATE/svc_dead"
    bt_power 1
'
grep -q '^error=service$' "$T/x/ctl/bt.result" || F "unresponsive btfd did not report error=service: $(cat "$T/x/ctl/bt.result")"

# 9. bt_on / bt_status_lines 兼容布尔字符串 / 空白
run_bt state_norm '
    printf "true \n" > "$MOCK_STATE/btstate"
    VD_BT_FORCE=1 bt_status_lines > "$W/st"
    bt_on && echo ON > "$W/on"
'
grep -q '^bton=1$' "$T/work/st" || F "bt_status_lines failed to normalize BTstate=true: $(cat "$T/work/st")"
grep -q '^ON$' "$T/work/on" || F "bt_on failed on BTstate=true"

# 10. BluetoothActivity.java 与 i18n 检查
BTA=android/packages/VeraHome/src/com/veradroid/home/BluetoothActivity.java
grep -q '"service"\.equals(e)' "$BTA" || F "BluetoothActivity missing error=service handling"
grep -q 'status\.setText(L\.t(msg))' "$BTA" || F "BluetoothActivity status.setText not wrapped with L.t"
grep -q 'Kindle 的蓝牙服务未启动或无响应' android/packages/VeraHome/assets/i18n/en.txt || F "en.txt missing service error translation"
grep -q 'Kindle 的蓝牙服务未启动或无响应' android/packages/VeraHome/assets/i18n/ja.txt || F "ja.txt missing service error translation"

[ "$fail" = 0 ] && echo "day14-bt-scan-test: ok"
exit "$fail"
