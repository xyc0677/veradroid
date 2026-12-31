# SPDX-License-Identifier: GPL-3.0-or-later
# Per-model Android properties (stage 2 of the image optimisation; docs/slim-android.md "按机型").
# The image flavours stay generic (pw6 / k49 / legacy); what differs per model is data in models/<model>.conf, in the section
#   # >>> android props
#   #@prop ro.logd.size=64K
#   # <<< android props
# (sh comments, so settings_load ignores them; format shared with host/k49, docs/model-tuning.md section 0).
# props_apply runs before the container starts and edits the system image's build.prop IN PLACE: ro.* properties keep
# their first definition, so appending would not override. Every key it touches is remembered with its original line in
# $SYS/props.orig; a key the model file no longer lists gets its original line back. A new image (ro.vd.image changes)
# starts from a clean slate. Keys owned by host settings (heap, density, max_starting_bg: memory.sh) are refused here.
# Sources, later wins per key: models/ram-<256|512|1024>.conf (by MemTotal: < 400 MB, < 700 MB, else), then models/<model>.conf.
props_files() {
    mt=$(awk '/^MemTotal:/{print $2}' /proc/meminfo); c=1024
    [ -n "$mt" ] && [ "$mt" -lt 700000 ] && c=512; [ -n "$mt" ] && [ "$mt" -lt 400000 ] && c=256
    [ -f "$VD/models/ram-$c.conf" ] && echo "$VD/models/ram-$c.conf"
    m=$(cat "$SYS/model" 2>/dev/null); [ -n "$m" ] && [ -f "$VD/models/$m.conf" ] && echo "$VD/models/$m.conf"
    [ -n "${MODEL_SUB:-}" ] && [ "$MODEL_SUB" != "$m" ] && [ -f "$VD/models/$MODEL_SUB.conf" ] && echo "$VD/models/$MODEL_SUB.conf"
}
# 各 models 文件合起来要的 k=v（同一个键后面的文件说了算）
props_want() {
    _pw_mf=$(props_files | tr '\n' ' ')
    for _pw_f in $_pw_mf; do sed -n '/^# >>> android props/,/^# <<< android props/s/^#@prop //p' "$_pw_f"; done | grep -E '^[a-z][a-z0-9._-]*=[^ ]*$' |
        awk -F= '{ if (!($1 in v)) k[++n] = $1; v[$1] = $0 } END { for (i = 1; i <= n; i++) print v[k[i]] }'
}
# props_apply 真会去写的键（宿主设置的那几个除外）：memory.sh heap_fix 遇到这些键就让给 props_apply（机型 / 内存档 conf 优先）
props_conf_keys() { props_want | cut -d= -f1 | grep -v -e '^dalvik\.vm\.heap' -e '^ro\.sf\.lcd_density$' -e '^ro\.config\.max_starting_bg$'; }
props_re() { printf '%s\n' "$1" | sed 's/[][\\.^$*|/]/\\&/g'; }
props_repl() { printf '%s\n' "$1" | sed 's/[\\&|]/\\&/g'; }
# 开机时 build.prop 的缓存（perf/boot-path-x10）：heap_fix（memory.sh）+ props_apply 在 PW5 / 老机型上每次开机约 100 次 fork（每个键
# grep / sed 好几次），1 秒多，而它们的输入几乎从不变。上一次开机两步都做完时记下“build.prop 的内容 + 所有输入”的校验和（props.sig）；
# 这次开机前一模一样就两步都跳过（结果本来就和上次一样：build.prop 只有这两步和 slim_apply 写，都只依赖下面这些输入）。
# 输入：内存、内核、机型 / 内存档文件、settings.conf（含档位写进去的值）、这两个脚本本身，和 settings_load 算出来、heap_fix 用到的变量。
# 有任何一个变了、或者上次没做完（没写 props.sig）就照旧完整地做一遍。
props_sig() {
    { echo "mt=$(awk '/^MemTotal:/{print $2}' /proc/meminfo) k=$(uname -r) cores=${CPU_CORES:-} hg=${HEAP_GROWTH:-} hs=${HEAP_SIZE:-} hst=${HEAP_START:-} msb=${MAX_STARTING_BG:-} cbl=${COMPILE_BIG_LOW:-} art=${ART_HSPACE:-} sub=${MODEL_SUB:-}"
      cat "$R/system/build.prop" $(props_files) "$SYS/model" "$SYS/settings.conf" "$SYS/props.orig" "$VD/state/tier.bench" "$VD/boot/lib/memory.sh" "$VD/boot/lib/props.sh" 2>/dev/null; } | cksum
}
# heap_fix 开头调：和上次完全一样时返回 0，并设 PROPS_UNCHANGED=1（props_apply 跟着跳过）、取回上次的 HEAP_FIX_KEYS
props_unchanged() {
    PROPS_UNCHANGED=
    [ -f "$R/system/build.prop" ] && [ -s "$SYS/props.sig" ] || return 1
    [ "$(sed -n 1p "$SYS/props.sig")" = "$(props_sig)" ] || return 1
    HEAP_FIX_KEYS=$(sed -n 's/^hfk=//p' "$SYS/props.sig"); PROPS_UNCHANGED=1
    return 0
}
props_sig_save() { { props_sig; echo "hfk=${HEAP_FIX_KEYS:-}"; } > "$SYS/props.sig.tmp" 2>/dev/null && mv -f "$SYS/props.sig.tmp" "$SYS/props.sig"; }
props_apply() {
    pf=$R/system/build.prop; po=$SYS/props.orig
    [ -f "$pf" ] || return 0
    # heap_fix 已经确认和上次开机完全一样（props_unchanged）：什么都不用改
    [ -n "${PROPS_UNCHANGED:-}" ] && { PROPS_UNCHANGED=; return 0; }
    case $- in *f*) _pa_gf=1 ;; *) _pa_gf=0; set -f ;; esac
    img=$(sed -n 's/^ro\.vd\.image=//p' "$pf" | head -1)
    if [ -f "$po" ] && [ "$(sed -n 's/^#image=//p' "$po")" != "$img" ]; then rm -f "$po"; fi
    [ -f "$po" ] || printf '#image=%s\n' "$img" > "$po"
    want=$(props_want)
    n=0
    # 1. keys applied earlier and no longer wanted: original line back (or removed when there was none)
    for k in $(grep -v '^#' "$po" | cut -d'|' -f1); do
        kr=$(props_re "$k")
        printf '%s\n' "$want" | grep -q "^$kr=" && continue
        # conf 不再列这个键、heap_fix 这次开机写了它的默认值：那个值就是该有的，不拿旧值还原（否则两边来回改）
        case " ${HEAP_FIX_KEYS:-} " in *" $k "*) sed -i "/^$kr|/d" "$po"; t "props: $k back to heap_fix"; continue ;; esac
        orig=$(grep "^$kr|" "$po" | head -1 | cut -d'|' -f2-)
        if [ -n "$orig" ]; then
            or=$(props_repl "$orig")
            sed -i "s|^$kr=.*|$or|" "$pf"
        else
            sed -i "/^$kr=/d" "$pf"
        fi
        sed -i "/^$kr|/d" "$po"; n=$((n + 1)); t "props: $k restored${orig:+ ($orig)}"
    done
    # 2. wanted keys
    for kv in $want; do
        k=${kv%%=*}
        case "$k" in dalvik.vm.heap*|ro.sf.lcd_density|ro.config.max_starting_bg) t "props: $k is a host setting (memory.sh), ignored"; continue ;; esac
        kr=$(props_re "$k")
        grep -q "^$kr|" "$po" || printf '%s|%s\n' "$k" "$(grep "^$kr=" "$pf" | head -1)" >> "$po"
        grep -qxF -- "$kv" "$pf" && continue
        if grep -q "^$kr=" "$pf"; then
            kvr=$(props_repl "$kv")
            sed -i "s|^$kr=.*|$kvr|" "$pf"
        else
            printf '%s\n' "$kv" >> "$pf"
        fi
        n=$((n + 1)); t "props: $kv"
    done
    [ $n -gt 0 ] && chmod 644 "$pf"
    [ "$_pa_gf" = 0 ] && set +f
    props_sig_save
    return 0
}
