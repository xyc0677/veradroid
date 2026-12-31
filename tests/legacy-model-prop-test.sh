#!/bin/sh
# #477: 完整版老机型 build.prop 机型映射（host/legacy/boot/lib/memory.sh model_prop_fix）
set -eu

ROOT=$(cd "$(dirname "$0")/.." && pwd)
PASS=0; FAIL=0
ok()  { PASS=$((PASS + 1)); printf '  ok  %s\n' "$1"; }
bad() { FAIL=$((FAIL + 1)); printf '  FAIL %s\n' "$1" >&2; }

sh -n "$ROOT/host/legacy/boot/lib/memory.sh" && ok "legacy memory.sh sh -n" || bad "legacy memory.sh sh -n"

T=$(mktemp -d "${TMPDIR:-/tmp}/legacy-model-prop.XXXXXX")
trap 'rm -rf "$T"' EXIT

run_case() {
    label=$1
    sys_model=$2
    sub_mode=$3    # env | fn | w | vd | none
    sub_val=$4
    init_model=$5
    want_model=$6

    case_dir="$T/$(printf '%s' "$label" | tr ' /():' '_____')"
    mkdir -p "$case_dir/sys" "$case_dir/w" "$case_dir/vd"
    printf '%s\n' "$sys_model" > "$case_dir/sys/model"
    prop="$case_dir/build.prop"
    cat > "$prop" <<EOF
ro.product.model=$init_model
ro.product.brand=VeraDroid
ro.product.manufacturer=VeraDroid
EOF

    (
        SYS="$case_dir/sys"
        W="$case_dir/w"
        VD="$case_dir/vd"
        MODEL_SUB=
        case "$sub_mode" in
            env) MODEL_SUB="$sub_val" ;;
            w)   printf '%s\n' "$sub_val" > "$W/submodel" ;;
            vd)  printf '%s\n' "$sub_val" > "$VD/submodel" ;;
        esac
        # macOS BSD sed 的 -i 需要后缀参数；这里包装成 BusyBox/GNU sed 行为以便跨平台单测
        sed() {
            if [ "${1:-}" = "-i" ]; then
                shift
                command sed -i '' "$@"
            else
                command sed "$@"
            fi
        }
        # shellcheck disable=SC1090
        . "$ROOT/host/legacy/boot/lib/memory.sh"
        if [ "$sub_mode" = "fn" ]; then
            eval "model_sub() { echo '$sub_val'; }"
        fi
        model_prop_fix "$prop"
    )

    got_model=$(command sed -n 's/^ro\.product\.model=//p' "$prop" | head -1)
    got_brand=$(command sed -n 's/^ro\.product\.brand=//p' "$prop" | head -1)
    got_mfg=$(command sed -n 's/^ro\.product\.manufacturer=//p' "$prop" | head -1)
    if [ "$got_model" = "$want_model" ] && [ "$got_brand" = "Kindle" ] && [ "$got_mfg" = "Amazon" ]; then
        ok "$label -> $got_model"
    else
        bad "$label: want model='$want_model' brand='Kindle' mfg='Amazon', got model='$got_model' brand='$got_brand' mfg='$got_mfg'"
    fi
}

# 全部老机型映射（$SYS/model 为 legacy / imx41）
run_case "pw2 via MODEL_SUB" legacy env pw2 "VeraDroid" "Kindle Paperwhite 2"
run_case "pw3 via MODEL_SUB" legacy env pw3 "VeraDroid" "Kindle Paperwhite 3"
run_case "pw4 via MODEL_SUB" imx41  env pw4 "VeraDroid" "Kindle Paperwhite 4"
run_case "kv via MODEL_SUB"  legacy env kv  "VeraDroid" "Kindle Voyage"
run_case "kt2 via MODEL_SUB" legacy env kt2 "VeraDroid" "Kindle 7"
run_case "kt3 via MODEL_SUB" legacy env kt3 "VeraDroid" "Kindle 8"
run_case "kt4 via MODEL_SUB" imx41  env kt4 "VeraDroid" "Kindle"
run_case "oa1 via MODEL_SUB" legacy env oa1 "VeraDroid" "Kindle Oasis"
run_case "ko1 via MODEL_SUB" legacy env ko1 "VeraDroid" "Kindle Oasis"
run_case "oa2 via MODEL_SUB" imx41  env oa2 "VeraDroid" "Kindle Oasis 2"
run_case "ko2 via MODEL_SUB" imx41  env ko2 "VeraDroid" "Kindle Oasis 2"
run_case "ko3 via MODEL_SUB" imx41  env ko3 "VeraDroid" "Kindle Oasis 3"
run_case "oa3 via MODEL_SUB" imx41  env oa3 "VeraDroid" "Kindle Oasis 3"

# 运行期来源回退：model_sub() / $W/submodel / $VD/submodel / $SYS/model
run_case "pw3 via model_sub()"   legacy fn   pw3 "generic" "Kindle Paperwhite 3"
run_case "ko3 via W/submodel"    imx41  w    ko3 "AOSP"    "Kindle Oasis 3"
run_case "kv via VD/submodel"    legacy vd   kv  ""        "Kindle Voyage"
run_case "pw4 via SYS/model"     pw4    none ""  "VeraDroid" "Kindle Paperwhite 4"

# 老用户升级：旧版已写成 "Kindle (VeraDroid)" 能自动升级成具体型号
run_case "upgrade fallback pw3"  legacy env pw3 "Kindle (VeraDroid)" "Kindle Paperwhite 3"
run_case "upgrade fallback ko3"  imx41  env ko3 "Kindle (VeraDroid)" "Kindle Oasis 3"

# 兜底：完全认不出子机型时保留 Kindle (VeraDroid)
run_case "fallback unknown legacy" legacy none "" "VeraDroid" "Kindle (VeraDroid)"
run_case "fallback unknown imx41"  imx41  none "" "VeraDroid" "Kindle (VeraDroid)"

# 保护用户自定义 ro.product.model 不被覆盖
run_case "preserve custom model" legacy env pw3 "MyCustomReader" "MyCustomReader"

printf '\nResults: %d passed, %d failed\n' "$PASS" "$FAIL"
[ "$FAIL" -eq 0 ]
