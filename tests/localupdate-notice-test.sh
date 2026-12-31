#!/bin/sh
# 离线更新没装上（旧版本 / 别的机型 / 校验失败）要在屏幕上说原因，再接着启动；装上了走新版本；上一次留下的结果不算（#752）
cd "$(dirname "$0")/.." || exit 1
rc=0
for f in ${1:-host/pw6 host/k49 host/legacy}; do
    S=$f/boot/veradroid.sh; T=$(mktemp -d); VD=$T/vd; mkdir -p $VD/update $VD/boot/lib $T/w
    { echo 't() { echo "t $*"; }; storage_mount() { :; }; log_reopen() { exec >&3; }; vd_notice() { echo "NOTICE[$VN_TAG] $1" | tr "\n" " "; echo; }'
      echo 'exec 3>&1'; sed -n '/^lu_have=;/,/^fi$/p' $S | sed "s#>>/tmp/[a-z-]*stop.log#>>$T/stop.log#"; echo 'echo STARTED'; } > $T/run.sh
    grep -q localupdate.sh $T/run.sh || { echo "FAIL $S: block not found"; rc=1; }
    run() { : > $VD/update/veradroid-pw6-1.0.tar.gz; echo 'echo NEWVER' > $VD/boot/veradroid.sh; printf '%s\n' "$1" > $VD/boot/lib/localupdate.sh; VD=$VD W=$T/w sh $T/run.sh 2>&1; cat $T/stop.log 2>/dev/null; rm -f $T/stop.log; }
    o=$(run "printf 'result=rejected\nreason=版本 1.0 不比已安装的 2.0 新\n' > $VD/update/result.txt; exit 1")
    case "$o" in *'NOTICE[LOCAL UPDATE NOT INSTALLED] 离线更新没有安装：版本 1.0 不比已安装的 2.0 新'*STARTED*) ;; *) echo "FAIL $S rejected: $o"; rc=1 ;; esac
    case "$o" in *'NOTICE[LOCAL UPDATE CHECK]'*) ;; *) echo "FAIL $S: no notice before checking: $o"; rc=1 ;; esac
    o=$(run "exit 1"); case "$o" in *'NOT INSTALLED'*) echo "FAIL $S: old result shown"; rc=1 ;; *STARTED*) ;; *) echo "FAIL $S: did not start: $o"; rc=1 ;; esac
    o=$(run "printf 'result=ok\n' > $VD/update/result.txt; exit 0"); case "$o" in *'NOT INSTALLED'*|*STARTED*) echo "FAIL $S ok: $o"; rc=1 ;; *NEWVER*) ;; *) echo "FAIL $S ok: $o"; rc=1 ;; esac
    # 只放 zip、或只放 tar.gz 都要进更新；空文件夹不进
    rm -f $VD/update/*; : > "$VD/update/VeraDroid-Offline (1).zip"; echo 'echo RAN >&2; exit 1' > $VD/boot/lib/localupdate.sh
    o=$(VD=$VD W=$T/w sh $T/run.sh 2>&1; cat $T/stop.log); case "$o" in *RAN*) ;; *) echo "FAIL $S: zip alone ignored"; rc=1 ;; esac
    rm -f $VD/update/* $T/stop.log; o=$(VD=$VD W=$T/w sh $T/run.sh 2>&1; cat $T/stop.log 2>/dev/null); [ "$o" = STARTED ] || { echo "FAIL $S: empty folder: $o"; rc=1; }
    rm -rf "$T"
done
[ $rc = 0 ] && echo "localupdate-notice: ok"; exit $rc
