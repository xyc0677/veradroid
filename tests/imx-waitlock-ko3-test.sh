#!/bin/sh
# #413：老机型刷新兼容模式在 KO3 上默认开（用户确认过有效），其余机型默认关；设置里选“关”会写明确的 0
cd "$(dirname "$0")/.." || exit 1
fail=0; ok() { echo "ok   $1"; }; bad() { echo "FAIL $1"; fail=1; }
grep -q '^EPD_IMX_WAITLOCK=1 ' host/legacy/models/ko3.conf && ok "KO3: on by default (model file)" || bad "ko3.conf default missing"
[ "$(grep -l '^EPD_IMX_WAITLOCK=' host/*/models/*.conf | wc -l | tr -d ' ')" = 1 ] && ok "no other model changes the default" || bad "other models: $(grep -l '^EPD_IMX_WAITLOCK=' host/*/models/*.conf | tr '\n' ' ')"
grep -q '^    EPD_IMX_WAITLOCK=0 ' host/legacy/boot/lib/settings.sh && ok "general default still off" || bad "general default changed"
grep -q 'EPD_IMX_WAITLOCK=0|EPD_IMX_WAITLOCK=1|EPD_IMX_WAITLOCK=default) ;;' host/legacy/boot/lib/settings.sh && ok "an explicit 0 from the settings page is accepted (overrides the model default)" || bad "0 not accepted"
grep -q 'User settings.conf still wins' host/legacy/boot/lib/settings.sh && ok "user settings are read after the model file" || bad "load order comment gone: check that settings.conf still overrides models/*.conf"
grep -q '"EPD_IMX_WAITLOCK", ONOFF_L, ONOFF_V' android/packages/VeraHome/src/com/veradroid/home/HomeActivity.java && ok "settings page offers on / off" || bad "settings page entry"
[ $fail = 0 ] && echo "imx-waitlock-ko3-test: PASS" || { echo "imx-waitlock-ko3-test: FAIL"; exit 1; }
