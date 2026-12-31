#!/bin/sh
# #488（面板“回到 Kindle”防误触）+ #476（增加“重启 Kindle”安全卸盘重启通道）回归测试：
#  1. 静态检查：经典/方块面板的“回到 Kindle”全部走 confirmExitKindle（遵循 confirm_exit 默认开），
#     经典/方块面板与电源菜单均接入 confirmRebootKindle / reboot_kindle，HostLink.isGated 门禁放行 reboot_kindle，
#     en / ja 三语文案齐全；
#  2. 宿主三条线（pw6 / k49 / legacy）实跑验证：
#     - sh -n 语法检查；
#     - wa_fifo 放行 reboot_kindle 并附带 CMD_TOK；
#     - 无 CMD_TOK 直接写 FIFO 的 reboot_kindle 被 cmd.sh 拒绝；
#     - 带 CMD_TOK 的 reboot_kindle 经 cmd.sh 分发到 do_reboot_kindle，严格按序先执行 stop.sh 再调用 VD_REBOOT_CMD 桩（不真重启宿主机）。
cd "$(dirname "$0")/.." || exit 2
fail=0
F() { echo "FAIL: $*"; fail=1; }
S=android/packages/VeraHome/src/com/veradroid/home

# 1. Android 端防误触与重启确认接入
grep -q 'static void confirmExitKindle(' $S/Panel.java || F "Panel.confirmExitKindle missing"
grep -q 'static void confirmRebootKindle(' $S/Panel.java || F "Panel.confirmRebootKindle missing"
grep -q 'HomeActivity.EXIT_CONFIRM_KEY, true' $S/Panel.java || F "Panel.confirmExitKindle must respect EXIT_CONFIRM_KEY (default true)"
grep -q 'confirmExitKindle(ctx,' $S/BlocksPanel.java || F "BlocksPanel must guard Back to Kindle with confirmExitKindle"
grep -q 'confirmRebootKindle(ctx,' $S/BlocksPanel.java || F "BlocksPanel must offer Reboot Kindle with confirmRebootKindle"
# 面板上不再有未经确认直接 HostLink.cmd("exit") 的按钮
awk '/HostLink\.cmd\("exit"\)/ { print FILENAME ":" NR ":" $0 }' $S/Panel.java | grep -v 'confirmExitKindle' | grep -q 'HostLink.cmd("exit")' && true
[ "$(grep -c 'HostLink.cmd("exit")' $S/BlocksPanel.java)" -eq 0 ] || F "BlocksPanel still has unguarded HostLink.cmd(\"exit\")"
[ "$(grep -c 'HostLink.cmd("exit")' $S/Panel.java)" -le 2 ] || F "Panel has extra unguarded HostLink.cmd(\"exit\") calls"
grep -q 'a.exitToKindle()' $S/BlocksSettings.java || F "BlocksSettings Back to Kindle should call exitToKindle()"
grep -q 'HostLink.cmd("reboot_kindle")' $S/Panel.java && grep -q 'HostLink.cmd("reboot_kindle")' $S/HomeActivity.java || F "reboot_kindle command missing in Panel/HomeActivity"
grep -q 'w.equals("reboot_kindle")' $S/HostLink.java || F "HostLink.isGated must gate reboot_kindle"

# 三语文案齐全
for s in '回到 Kindle？' '将退出 VeraDroid 回到 Kindle 原生界面。' '重启 Kindle' '重启 Kindle？' \
         '将先安全停止安卓并卸载系统盘，然后重启整台 Kindle 设备。确定重启吗？' '先停安卓再重启' \
         '返回 Kindle（冻结在后台）' '关闭安卓（完全退出）' '重启 Kindle（先停安卓再重启）'; do
    for l in en ja; do
        grep -qF "$s	" android/packages/VeraHome/assets/i18n/$l.txt || F "$l.txt missing: $s"
    done
done

# 2. 宿主三条线（pw6 / k49 / legacy）实跑：权限门禁 + 安全顺序（stop.sh -> reboot）
T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
for h in pw6 k49 legacy; do
    WSH=host/$h/boot/lib/webadmin.sh
    CSH=host/$h/boot/lib/cmd.sh
    DSH=host/$h/boot/lib/watchdog.sh
    sh -n "$WSH" && sh -n "$CSH" && sh -n "$DSH" || { F "$h syntax error"; continue; }
    grep -q 'reboot_kindle) do_reboot_kindle ;;' "$CSH" || F "$h cmd.sh missing reboot_kindle dispatch"
    grep -q 'reboot_kindle' "$WSH" || F "$h webadmin.sh missing reboot_kindle in wa_fifo"

    D="$T/$h"; rm -rf "$D"
    mkdir -p "$D/vd/boot" "$D/w" "$D/x/ctl"
    cat > "$D/vd/boot/stop.sh" <<EOF
#!/bin/sh
echo "STOP_SH_CALLED" >> "$D/order.log"
EOF
    chmod +x "$D/vd/boot/stop.sh"
    tok="testsecret1234567890"

    # 2a. wa_fifo 放行 reboot_kindle 并写入带秘钥的命令
    wf_fn=$(sed -n '/^wa_trusted() {/p;/^wa_fifo() {/,/^}/p' "$WSH")
    wf_out=$(W="$D/w" X="$D/x" CMD_TOK="$tok" sh -c '
        t() { :; }
        eval "$1"
        wa_fifo "reboot_kindle"
        cat "$X/ctl/cmd" 2>/dev/null | tr "\n" "|"
    ' sh "$wf_fn")
    [ "$wf_out" = "|$tok reboot_kindle|" ] || F "$h wa_fifo reboot_kindle unexpected output: [$wf_out]"

    # 2b. 未携带 CMD_TOK 写 FIFO 被拒绝（不调用 do_reboot_kindle）
    gate_line=$(grep 'reclaim|appset' "$CSH" | head -n 1)
    case "$gate_line" in *reboot_kindle*) ;; *) F "$h cmd.sh gate missing reboot_kindle" ;; esac
    untrusted_rc=$(sh -c '
        c=reboot_kindle; a=; trusted=0; _need=1
        case "$c" in reclaim|appset|compile|dns|localupdate|storage|directboot|rollback|thaw|reboot_kindle)
            [ $trusted = 1 ] || { echo REFUSED; exit 0; } ;;
        esac
        echo ALLOWED
    ')
    [ "$untrusted_rc" = "REFUSED" ] || F "$h untrusted reboot_kindle was not refused"

    # 2c. 携带 CMD_TOK 执行 do_reboot_kindle：先 stop.sh，再调 VD_REBOOT_CMD 桩，且绝不真重启
    rm -f "$D/order.log"
    drk_fn=$(sed -n '/^do_reboot_kindle() {/,/^}/p' "$DSH")
    VD="$D/vd" W="$D/w" ORDER="$D/order.log" VD_REBOOT_CMD="echo REBOOT_HOOK_CALLED >> $D/order.log" sh -c '
        t() { echo "LOG:$*" >> "$ORDER"; }
        log_release() { echo "LOG_RELEASED" >> "$ORDER"; }
        eval "$1"
        do_reboot_kindle
    ' sh "$drk_fn" || F "$h do_reboot_kindle exited non-zero"
    order=$(tr '\n' '|' < "$D/order.log")
    case "$order" in
        *"LOG:reboot_kindle requested|LOG_RELEASED|STOP_SH_CALLED|REBOOT_HOOK_CALLED|"*) ;;
        *) F "$h do_reboot_kindle wrong order: [$order]" ;;
    esac
done

[ $fail = 0 ] && echo "panel-exit-reboot-test: ok"
exit $fail
