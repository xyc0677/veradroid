#!/bin/sh
# 因固件太旧被拒时，屏幕上不再提示“长按电源键重启 Kindle 后再点一次安装”（重启没有用，走查 2.0.210 候选指出），
# 改成说明是固件太旧、先升级固件。别的未知原因照旧提示重启。把安装器 die() 里选提示语的那段取出来真跑一遍。
cd "$(dirname "$0")/.." || exit 2
fail=0
F() { echo "FAIL: $*"; fail=1; }
B=cloud/static/bootstrap.sh
T=$(mktemp -d) || exit 2
trap 'rm -rf "$T"' EXIT
awk '/^    dc=\$\{DIE_CODE:-\}$/ { on = 1 } on { print } on && /^    esac$/ { exit }' $B > "$T/pick.sh"
grep -q '太旧' "$T/pick.sh" && grep -q '^    esac$' "$T/pick.sh" || { echo "FAIL: cannot extract the hint picker from die()"; exit 1; }
pick() { ( set -- "$1"; DIE_CODE=; . "$T/pick.sh"; printf '%s\n%s\n' "$dc" "$dw" ); }
o=$(pick "固件 5.16.1.3 太旧；VeraDroid 需要 5.17 或更新")
echo "$o" | sed -n 1p | grep -qx 30 || F "old firmware keeps code 30: [$o]"
echo "$o" | grep -q '固件太旧' && echo "$o" | grep -q '重启也没有用' && echo "$o" | grep -q '先把 Kindle 固件升级' || F "old firmware must get the firmware hint: [$o]"
echo "$o" | grep -q '长按电源键重启 Kindle 后再点一次安装' && F "old firmware must not be told to restart: [$o]"
o=$(pick "需要 root/越狱环境")
echo "$o" | grep -q '长按电源键重启 Kindle 后再点一次安装' || F "unknown failures keep the restart hint: [$o]"
o=$(pick "Kindle 存储空间不够")
echo "$o" | sed -n 1p | grep -qx 21 || F "space failures keep code 21: [$o]"
# 两个安装器内嵌的译文表都有这两句（英文 / 日文）
for f in cloud/static/bootstrap.sh cloud/static/bootstrap-legacy.sh; do
    grep -q "^这台 Kindle 的固件太旧，VeraDroid 装不了。不是机器坏了，重启也没有用。	The firmware on this Kindle is too old" $f || F "$f: no translation for the first line"
    grep -q "^先把 Kindle 固件升级到上面写的版本或更新，再点一次安装。这台 Kindle 没有改动。	Update the Kindle firmware" $f || F "$f: no translation for the second line"
done
# 整屏画面出来之前就失败：屏幕上只有 eips 的英文。两个安装器在 die 之前都要给出这两句英文（走查 12-27：屏幕上还是叫人重启）
for f in cloud/static/bootstrap.sh cloud/static/bootstrap-legacy.sh; do
    n=$(grep -n 'die "固件 \$FW 太旧' $f | head -1 | cut -d: -f1)
    [ -n "$n" ] || { F "$f: the firmware check is gone"; continue; }
    sed -n "$((n - 5)),$((n - 1))p" $f > "$T/pre"
    grep -q 'VP_ERR_EN="Firmware too old. Update the Kindle first."' "$T/pre" || F "$f: VP_ERR_EN must be set right before the firmware die"
    grep -q 'echo "EN: Firmware \$FW is too old. Update the Kindle to .* or later."' "$T/pre" || F "$f: the EN: line for the library entry script is missing"
    # 第二屏那一行：不能有分号（有的 eips 字库没有，画到那里就停），最长的固件号（5.16.2.1.1 这种）代进去也不超过 68 个字符
    l=$(sed -n 's/^ *echo "\(EN: Firmware .*or later\.\)".*/\1/p' "$T/pre")
    case "$l" in *";"*) F "$f: no semicolon in the EN: line: [$l]" ;; esac
    l2=$(printf '%s' "$l" | sed -e 's/^EN: //' -e 's/\$FW/5.16.2.1.1/' -e 's/\${fwmin_s%%（\*}/5.17/')
    [ "$(printf '%s' "$l2" | wc -c | tr -d ' ')" -le 68 ] || F "$f: the EN: line is too long for one eips row: [$l2]"
    [ "$(printf '%s' 'Firmware too old. Update the Kindle first.' | wc -c | tr -d ' ')" -le 46 ] || F "the short English line must fit the 46 columns eips draws"
done
# vp_en_err 有 VP_ERR_EN 就用它，不再给通用的“重启再试”
sed -n '/^vp_en_err() {/,/^}/p' $B > "$T/en.sh"
o=$( . "$T/en.sh"; VP_ERR_EN="Firmware too old. Update the Kindle first."; vp_en_err 30 )
[ "$o" = "Firmware too old. Update the Kindle first." ] || F "vp_en_err must use the specific English line: [$o]"
o=$( . "$T/en.sh"; VP_ERR_EN=; NC_EN=; vp_en_err 30 ); case "$o" in "Device-side error. Restart"*) ;; *) F "other device-side errors keep the generic line: [$o]" ;; esac
# 新机型安装器里要求的版本号带括号说明时（5.16（PW5）），英文那一行只留数字
o=$( fwmin_s="5.16（PW5）"; FW=5.15.1; echo "EN: Firmware $FW is too old. Update the Kindle to ${fwmin_s%%（*} or later." )
[ "$o" = "EN: Firmware 5.15.1 is too old. Update the Kindle to 5.16 or later." ] || F "the EN: line must carry the plain version: [$o]"
[ $fail = 0 ] && echo "installer-oldfw-hint: ok" || { echo "installer-oldfw-hint: FAIL"; exit 1; }
