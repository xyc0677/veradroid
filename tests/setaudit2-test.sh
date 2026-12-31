#!/bin/sh
# 设置审计 2（应用优化 / 非全局设置“设了不起作用”）：
#  1. 内置前缀行（com.zhangyue.*）底下的用户行发布成 ub，appprof_fg 照内置推荐处理抄进来的值，全局设过的全刷周期照样管用
#  2. PKTAP（翻页键点屏幕两侧）的选项不跟系统镜像（ro.vd.oec）走：没有 OEC 的镜像上“应用优化”页照样有
#  3. 设置 › 电源“锁屏时关 Wi-Fi”（SLEEP_WIFI_OFF）能存进 settings.conf（以前 settings_apply 不收）
#  4. VeraHome 静态检查：自带阅读器的应用优化页只放管用的选项；社区方案叠在内置推荐上、恢复默认后不再套回来；极速墨迹开关看宿主发不发这个键
cd "$(dirname "$0")/.." || exit 2
fail() { echo "FAIL: $*"; exit 1; }
T=$(mktemp -d) || exit 2
trap 'rm -rf "$T"' EXIT
for h in pw6 k49 legacy; do
    sh -n host/$h/boot/lib/appprof.sh || fail "syntax host/$h appprof.sh"
    sh -n host/$h/boot/lib/settings.sh || fail "syntax host/$h settings.sh"
    rm -rf $T/a; mkdir -p $T/a/vd/boot $T/a/sys $T/a/w/kfb
    printf '%s\n' 'com.zhangyue.* KFB_SMOOTH=3;KFB_FLASH=6;OEC_TOAST=1' 'org.exact KFB_FLASH=10' > $T/a/vd/boot/appprofiles.conf
    printf '%s\n' 'com.zhangyue.read KFB_SMOOTH=3;KFB_FLASH=6;KFB_CONTRAST=1.6' 'com.plain KFB_FLASH=3' > $T/a/sys/settings.apps
    echo 'KFB_FLASH=100' > $T/a/sys/settings.conf
    out=$(VD=$T/a/vd SYS=$T/a/sys W=$T/a/w X=$T/a/w/kfb R=$T/a/r sh -c '
        t() { :; }; settings_load() { :; }; alive() { return 1; }
        . host/'$h'/boot/lib/appprof.sh
        appprof_publish
        grep "^com.zhangyue.read \|^com.plain " $X/appprof
        appprof_fg com.zhangyue.read; echo "FG $(tr "\n" ";" < $SYS/settings.app)"
        echo "KNOBS $(cut -d"|" -f1 $X/appknobs | tr "\n" ",")"')
    printf '%s\n' "$out" | grep -qxF 'com.zhangyue.read ub KFB_SMOOTH=3;KFB_FLASH=6;KFB_CONTRAST=1.6' || fail "$h: prefix builtin + user row not ub: $out"
    printf '%s\n' "$out" | grep -qxF 'com.plain u KFB_FLASH=3' || fail "$h: plain user row: $out"
    printf '%s\n' "$out" | grep -qxF 'FG KFB_SMOOTH=3;KFB_CONTRAST=1.6;' || fail "$h: builtin KFB_FLASH copied into the user row still beats global KFB_FLASH=100: $out"
    case "$(printf '%s\n' "$out" | sed -n 's/^KNOBS //p')" in *PKTAP,*) ;; *) fail "$h: PKTAP knob missing without OEC image: $out" ;; esac
    case "$(printf '%s\n' "$out" | sed -n 's/^KNOBS //p')" in *OEC_*) fail "$h: OEC knobs without OEC image: $out" ;; esac
    # 3. SLEEP_WIFI_OFF
    rm -rf $T/s; mkdir -p $T/s/w $T/s/x/ctl $T/s/sys; : > $T/s/sys/settings.conf; echo $h > $T/s/sys/model
    r=$(W=$T/s/w X=$T/s/x SYS=$T/s/sys VD=$T/s sh -c '
        _TW=$W; _TX=$X; _TSYS=$SYS; _TVD=$VD
        t() { :; }; lowmem_ram() { return 1; }; lowmem() { return 1; }; kindle_ui_mode() { echo keep; }; rot_deg() { echo 0; }
        . host/'$h'/boot/lib/common.sh 2>/dev/null
        . host/'$h'/boot/lib/settings.sh 2>/dev/null
        W=$_TW; X=$_TX; SYS=$_TSYS; VD=$_TVD
        settings_load() { :; }; settings_publish() { :; }; gestures_write() { :; }; status_write() { :; }
        printf "SLEEP_WIFI_OFF=0\n" > $X/ctl/settings.new; settings_apply >/dev/null 2>&1; echo "A $(grep "^SLEEP_WIFI_OFF=" $SYS/settings.conf)"
        printf "SLEEP_WIFI_OFF=7\n" > $X/ctl/settings.new; settings_apply >/dev/null 2>&1; echo "B $(grep "^SLEEP_WIFI_OFF=" $SYS/settings.conf)"
        printf "SLEEP_WIFI_OFF=default\n" > $X/ctl/settings.new; settings_apply >/dev/null 2>&1; echo "C $(grep -c "^SLEEP_WIFI_OFF=" $SYS/settings.conf)"')
    printf '%s\n' "$r" | grep -qxF 'A SLEEP_WIFI_OFF=0' || fail "$h: SLEEP_WIFI_OFF=0 not saved: $r"
    printf '%s\n' "$r" | grep -qxF 'B SLEEP_WIFI_OFF=0' || fail "$h: bad SLEEP_WIFI_OFF value accepted: $r"
    printf '%s\n' "$r" | grep -qxF 'C 0' || fail "$h: SLEEP_WIFI_OFF=default did not clear: $r"
done
S=android/packages/VeraHome/src/com/veradroid/home
grep -q 'knobs = forPkg(knobs(hasScroll, hostLines), pkg);' $S/AppDisplayActivity.java || fail "AppDisplayActivity: reader knobs not filtered"
grep -q 'static boolean readerKnob(String key) { return key.startsWith("KFB_") || "TOPGAP".equals(key); }' $S/AppDisplayActivity.java || fail "AppDisplayActivity: readerKnob"
[ "$(grep -c 'if (!reader) font = seg(' $S/AppDisplayActivity.java)" = 2 ] || fail "AppDisplayActivity: font row still shown for the reader"
grep -q 'if (font != null) font.select' $S/AppDisplayActivity.java && grep -q 'if (font != null) AppFont.set' $S/AppDisplayActivity.java || fail "AppDisplayActivity: font null guards"
grep -q 'CommunityProf.declined(AppDisplayActivity.this, pkg)' $S/AppDisplayActivity.java || fail "reset does not stop community re-apply"
grep -q 'AppProf.save(pkg, overBuiltin(AppProf.lookup(t, pkg)\[1\], spec));' $S/CommunityProf.java || fail "community spec not merged onto the built-in one"
grep -q 'tried == Long.MAX_VALUE' $S/CommunityProf.java || fail "maybeApply ignores declined"
grep -q 'if (cfg.containsKey("KFB_STYLUS_INK"))' $S/BlocksSettings.java || fail "stylus ink toggle shown on hosts without KFB_STYLUS_INK"
echo "setaudit2: ok"
