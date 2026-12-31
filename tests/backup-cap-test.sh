#!/bin/sh
# 完整备份的时间上限（bk_pack / bk_guard / vd_backup_cap）：从 bootstrap.sh / bootstrap-legacy.sh 里把备份那一段原样截出来，
# 假的根目录 + 慢的假 tar（每个文件睡一会儿）模拟“书太多、备份太慢”，几秒就能跑完：
#  - 上限内做得完：照旧 full，没有 timeout；
#  - 估计做不完：很快停下，清单截短重做，放得下的书整本在备份里，其余的书不备份（kind=partial，timeout=partial）；
#  - 中途变慢到了上限：停下、改成轻量备份（kind=light，timeout=light），备份里没有书，安装界面 / 日志写“备份超时，已改为轻量备份”；
#  - 超时之后不留 .partial，备份是完好的 gzip；light / off 不受上限影响；cap=0 不限；vd_backup_cap 的取值顺序和容错。
cd "$(dirname "$0")/.." || exit 2
fail=0
bad() { echo "FAIL $*"; fail=1; }
SH=${SH:-sh}
T=${TMPDIR:-/tmp}/vd-bcap.$$; rm -rf "$T"; mkdir -p "$T/bin"
REALTAR=$(command -v tar); export REALTAR
# 慢的假 tar：-cvf - -C 目录 -T 清单。每个文件先在 stderr 报名字（和 GNU tar -v 一样是开始处理时）再睡 FAKE_DELAY 秒
# （第 FAKE_SLOWFROM 个以后睡 FAKE_DELAY2 秒），最后用真的 tar 把清单整个打出来。被杀就什么都不剩。
cat > "$T/bin/tar" <<'XEOF'
#!/bin/sh
case "$1" in -cvf) ;; *) exec "$REALTAR" "$@" ;; esac
d=; l=
while [ $# -gt 0 ]; do case "$1" in -C) d=$2; shift ;; -T) l=$2; shift ;; esac; shift; done
i=0
while IFS= read -r f; do
    i=$((i + 1)); echo "$f" >&2
    if [ "$i" -ge "${FAKE_SLOWFROM:-999999}" ]; then sleep "${FAKE_DELAY2:-1}" >/dev/null 2>&1; else sleep "${FAKE_DELAY:-0}" >/dev/null 2>&1; fi
done < "$l"
sleep "${FAKE_TAIL:-0}" >/dev/null 2>&1   # 最后一个文件特别慢
exec "$REALTAR" -cf - -C "$d" -T "$l"
XEOF
chmod 755 "$T/bin/tar"
cut_pw6() { awk '/^BKL=\$TMP\/bk.list/{p=1} /^# 安装前的 Kindle 书库清单/{p=0} p' cloud/static/bootstrap.sh; }
cut_legacy() { awk '/^BKL=\/tmp\/veradroid-bk/{p=1} /^EMU_BAKK=0$/{p=0} /^# 进度（bk_progress）/{p=1} /^# 安装前的 Kindle 书库清单/{p=0} p' cloud/static/bootstrap-legacy.sh; }
blk() { sed -n '/^# BEGIN vd_backup_mode/,/^# END vd_backup_mode/p' "$1"; }

# run_case 安装器 模式 [环境变量...]：书 BOOKS 本（每本 BOOKKB KB，稀疏文件），3 个小文件
run_case() {
    I=$1; M=$2; shift 2
    BOOKS=20; BOOKKB=10240
    for a in "$@"; do case $a in BOOKS=*|BOOKKB=*) eval "$a" ;; esac; done
    R=$T/r; rm -rf "$R" "$T/tmp"; mkdir -p "$R/documents/sub" "$R/koreader/settings" "$R/veradroid/backup" "$R/veradroid/state" "$R/veradroid/logs" "$R/system/veradroid" "$T/tmp"
    echo progress > "$R/documents/book1.sdr"; echo notes > "$R/documents/notes.txt"; echo settings > "$R/koreader/settings/reader.lua"
    # 轻量备份不该带的：KOReader 程序本身、插件的程序文件（bk_light_keep）
    mkdir -p "$R/koreader/frontend" "$R/extensions/kual/bin"; echo code > "$R/koreader/frontend/ui.lua"; echo bin > "$R/extensions/kual/bin/tool"; echo '{}' > "$R/extensions/kual/config.json"
    b=0; while [ $b -lt ${BOOKS:-20} ]; do
        b=$((b + 1)); n=$(printf '%02d' $b)
        # 文件名里的序号只管认得出；大小递增 1 KB，让“从小到大”排序稳定
        dd if=/dev/null of="$R/documents/sub/b$n.epub" bs=1 seek=$(( ${BOOKKB:-10240} * 1024 + b * 1024 )) 2>/dev/null
    done
    [ "$M" = none ] || echo "UPDATE_BACKUP=$M" > "$R/system/veradroid/settings.conf"
    {
        echo 'set -eu'
        echo "VD_TOP='$R'; VD_STATE='$R/veradroid/state'; VD_BACKUP='$R/veradroid/backup'; VD_LOGS='$R/veradroid/logs'; SYS='$R/system/veradroid'; TMP='$T/tmp'; stamp=20261130-120000"
        echo 'LOOP=0; PARTS=; PARTS_ROOTFS_GZ=; TESTED=device; VP_ON=; UI_AUTO=; VP_L2='
        echo 'vlog() { echo "$*" >> "$TMP/vlog"; }; show() { echo "$*" >> "$TMP/show"; }; vp_step() { echo "$*" >> "$TMP/show"; }'
        echo 'df() { echo "Filesystem 1K-blocks Used Available"; echo "fake 99999999 0 99999999"; }'
        echo 'progress_line() { :; }; vp_progress() { :; }; vp_now() { date +%s; }; vp_elapsed() { echo 0; }'
        echo 'is_installer_path() { case "$1" in documents/VeraDroid.sh*) return 0 ;; esac; return 1; }'
        blk "$I"
        if [ "$I" = cloud/static/bootstrap.sh ]; then cut_pw6; else cut_legacy; fi
        echo 'echo "USER_SAFE=$USER_SAFE"'
    } | sed -e "s#/mnt/base-us#$R#g" -e "s#/mnt/us#$R#g" -e "s#/tmp/veradroid-bk#$T/tmp/bk#g" > "$T/run.sh"
    s0=$(date +%s)
    ( env PATH=$T/bin:$PATH "$@" $SH "$T/run.sh" ) > "$T/out" 2>"$T/err" || bad "$I $M $*: rc=$? $(tail -3 "$T/err" | tr '\n' ' ')"
    SECS=$(( $(date +%s) - s0 ))
}
last() { sed -n "s/^$1=//p" "$R/veradroid/state/backup.last" 2>/dev/null; }
tgz() { ls "$R"/veradroid/backup/user-backup-*.tgz 2>/dev/null | head -1; }
nbooks() { "$REALTAR" -tzf "$(tgz)" 2>/dev/null | grep -c '\.epub$' || true; }
valid() { [ -n "$(tgz)" ] && gzip -t "$(tgz)" 2>/dev/null && "$REALTAR" -tzf "$(tgz)" >/dev/null 2>&1; }
nopartial() { [ ! -e "$R/veradroid/backup/user-backup.partial" ] || bad "$1: a .partial is left"; ls "$R"/veradroid/backup/ | grep -q 'partial' && bad "$1: partial file in backup/"; return 0; }

# --- vd_backup_cap 的取值 ---
capval() { # 描述 期望 [环境变量] [settings.conf 内容]
    mkdir -p "$T/c/s"; rm -f "$T/c/s/settings.conf"; [ -z "${4:-}" ] || printf '%s\n' "$4" > "$T/c/s/settings.conf"
    got=$( (env -u VD_BACKUP_CAP ${3:+VD_BACKUP_CAP=$3} SYS="$T/c/s" $SH -c "$(blk cloud/static/bootstrap.sh)
vd_backup_cap") )
    [ "$got" = "$2" ] || bad "vd_backup_cap $1: got '$got', want $2"
}
capval default 60
capval conf 25 "" "UPDATE_BACKUP_CAP=25"
capval env-over-conf 7 7 "UPDATE_BACKUP_CAP=25"
capval zero 0 "" "UPDATE_BACKUP_CAP=0"
capval leading-zero 10 "" "UPDATE_BACKUP_CAP=010"
capval junk 60 "" "UPDATE_BACKUP_CAP=abc"
capval huge 60 "" "UPDATE_BACKUP_CAP=99999999999"
capval spaces 30 "" "UPDATE_BACKUP_CAP= 30 "

# 两个安装器各跑各的，同时跑（都是等时间，不占处理器）
one_installer() {
    I=$1; T=$T/$2; mkdir -p "$T"; fail=0; cp -R "$TB" "$T/bin"
    # 1. 做得完：照旧 full，没有 timeout
    run_case $I full BOOKS=4 BOOKKB=100 FAKE_DELAY=0 VD_BACKUP_CAP=30
    valid || bad "$I fast: no valid backup"
    [ "$(nbooks)" = 4 ] && [ "$(last kind)" = full ] && [ -z "$(last timeout)" ] && [ "$(last result)" = ok ] || bad "$I fast: expected a full backup with 4 books ($(tr '\n' ' ' < "$R/veradroid/state/backup.last"))"
    grep -q '备份超时' "$T/tmp/show" 2>/dev/null && bad "$I fast: said timeout"
    # 2. 估计做不完：很快截短重做，一部分书
    run_case $I full BOOKS=20 FAKE_DELAY=0.5 VD_BACKUP_CAP=10
    valid || bad "$I partial: backup is not a valid tgz"
    nb=$(nbooks)
    [ "$nb" -ge 1 ] && [ "$nb" -lt 20 ] || bad "$I partial: $nb books in the backup (want 1..19)"
    "$REALTAR" -tzf "$(tgz)" | grep -q 'reader.lua' && "$REALTAR" -tzf "$(tgz)" | grep -q 'book1.sdr' || bad "$I partial: settings / progress missing"
    [ "$(last kind)" = partial ] && [ "$(last timeout)" = partial ] && [ "$(last result)" = ok ] && [ "$(last mode)" = full ] || bad "$I partial: backup.last ($(tr '\n' ' ' < "$R/veradroid/state/backup.last"))"
    grep -qx 'user-backup-20261130-120000.tgz partial' "$R/veradroid/state/backup-kinds" || bad "$I partial: backup-kinds"
    grep -q '备份超时，已改为轻量备份' "$T/tmp/show" || bad "$I partial: not said on the screen"
    grep -q '备份超时\|too slow' "$T/tmp/vlog" || bad "$I partial: not in the log"
    [ "$SECS" -le 14 ] || bad "$I partial: took ${SECS}s with a 10s limit"
    nopartial "$I partial"
    # 3. 中途变慢到了上限：改轻量，备份里没有书
    run_case $I full BOOKS=4 BOOKKB=1024 FAKE_DELAY=0.05 FAKE_SLOWFROM=6 FAKE_DELAY2=6 VD_BACKUP_CAP=8
    valid || bad "$I late: backup is not a valid tgz"
    [ "$(nbooks)" = 0 ] || bad "$I late: books in a light backup"
    "$REALTAR" -tzf "$(tgz)" | grep -q 'reader.lua' || bad "$I late: settings missing"
    [ "$(last kind)" = light ] && [ "$(last timeout)" = light ] && [ "$(last result)" = ok ] && [ "$(last mode)" = full ] || bad "$I late: backup.last ($(tr '\n' ' ' < "$R/veradroid/state/backup.last"))"
    grep -qx 'user-backup-20261130-120000.tgz light' "$R/veradroid/state/backup-kinds" || bad "$I late: backup-kinds"
    grep -q '备份超时，已改为轻量备份' "$T/tmp/show" || bad "$I late: not said on the screen"
    grep -q 'changed to a light backup' "$T/tmp/vlog" || bad "$I late: not in the log"
    [ "$SECS" -le 12 ] || bad "$I late: took ${SECS}s with an 8s limit"
    nopartial "$I late"
    # 4. cap=0 不限：慢也备份全部
    run_case $I full BOOKS=4 BOOKKB=1024 FAKE_DELAY=0.3 VD_BACKUP_CAP=0
    [ "$(nbooks)" = 4 ] && [ "$(last kind)" = full ] && [ -z "$(last timeout)" ] || bad "$I cap=0: expected everything ($(tr '\n' ' ' < "$R/veradroid/state/backup.last"))"
    # 5. light / off 不受上限影响（上限设成 1 秒，慢的 tar 也要做完）
    run_case $I light BOOKS=4 BOOKKB=1024 FAKE_DELAY=0.5 VD_BACKUP_CAP=1
    [ "$(last kind)" = light ] && [ -z "$(last timeout)" ] && [ "$(last result)" = ok ] && [ "$(nbooks)" = 0 ] || bad "$I light: affected by the cap ($(tr '\n' ' ' < "$R/veradroid/state/backup.last"))"
    grep -q '备份超时' "$T/tmp/show" 2>/dev/null && bad "$I light: said timeout"
    lt=$("$REALTAR" -tzf "$(tgz)" 2>/dev/null | tr '\n' ' ')
    case "$lt" in *koreader/settings/reader.lua*) ;; *) bad "$I light: KOReader settings not backed up ($lt)" ;; esac
    case "$lt" in *frontend/ui.lua*|*kual/bin/tool*) bad "$I light: program files backed up ($lt)" ;; esac
    case "$lt" in *kual/config.json*) ;; *) bad "$I light: extension config not backed up ($lt)" ;; esac
    run_case $I off BOOKS=4 FAKE_DELAY=0.5 VD_BACKUP_CAP=1
    [ "$(last result)" = off ] && [ -z "$(last timeout)" ] && [ -z "$(tgz)" ] || bad "$I off: affected by the cap"
    # 6. 到点时只差一点：多等一次（上限的三分之一），整份做完，不丢掉已经备份的
    run_case $I full BOOKS=4 BOOKKB=1024 FAKE_DELAY=0.3 FAKE_SLOWFROM=99 VD_BACKUP_CAP=6 FAKE_TAIL=5
    [ "$(nbooks)" = 4 ] && [ "$(last kind)" = full ] && [ -z "$(last timeout)" ] || bad "$I grace: expected everything ($(tr '\n' ' ' < "$R/veradroid/state/backup.last"))"
    return $fail
}
TB=$T/bin
one_installer cloud/static/bootstrap.sh a & p1=$!
one_installer cloud/static/bootstrap-legacy.sh b & p2=$!
wait $p1 || fail=1
wait $p2 || fail=1
[ -n "${KEEP:-}" ] || rm -rf "$T"
[ $fail = 0 ] && echo "backup-cap: ok"
exit $fail
