# SPDX-License-Identifier: GPL-3.0-or-later
# 屏保挑选（VeraHome 的 ScreensaverActivity，docs/host-settings.md 第 10 节）。
# 选择存在 Android 存储里的一个小文件（桌面写，宿主在每次进屏保时读）：
#   $SYS/data/media/0/Screensaver/.vd-saver   （Android 里 /sdcard/Screensaver/.vd-saver）
#     mode=kindle   用 Kindle 自带的屏保图（默认）
#     mode=rotate   轮换用户的全部图片（veradroid/screensaver/ 和 Android 的 Screensaver/）
#     mode=one      只用一张：file=sd/<文件名>（Android 的 Screensaver/）或 file=vd/<文件名>（Kindle 的 veradroid/screensaver/）
#     mode=cover    正在读的书的封面（微信读书；找不到封面时按“轮换 / Kindle 自带”的老做法）
#     mode=today    今日卡片（桌面画好的 .vd-today.png，见 saver_today_draw；不是今天画的按老做法）
# 没有这个文件 = 以前的做法（有用户图就轮换，没有就用 Kindle 自带的），老用户行为不变。
SAVER_SEL=$SYS/data/media/0/Screensaver/.vd-saver
# 读选择：设 smode（kindle / rotate / one / 空=旧做法）和 sone（一张图的宿主路径）
saver_choice() {
    smode=; sone=
    [ -f "$SAVER_SEL" ] && [ ! -L "$SAVER_SEL" ] || return 0
    smode=$(sed -n 's/^mode=\([a-z]*\)$/\1/p' "$SAVER_SEL" | tail -1)
    case "$smode" in kindle|rotate|one|cover|today) ;; *) smode= ; return 0 ;; esac
    [ "$smode" = one ] || return 0
    sf=$(sed -n 's/^file=\(.*\)$/\1/p' "$SAVER_SEL" | tail -1)
    sname=${sf#*/}
    case "$sname" in ''|*/*|.*) smode=rotate; return 0 ;; esac          # 只认文件名，不认路径（.. 之类一律不要）
    case "$sf" in
        sd/*) sone="$SYS/data/media/0/Screensaver/$sname" ;;
        vd/*) sone="$VD/screensaver/$sname" ;;
    esac
    [ -n "$sone" ] && [ -f "$sone" ] && [ ! -L "$sone" ] || { sone=; smode=rotate; }   # 那张图被删了：退回轮换
    return 0
}
# mode=cover：画正在读的书的封面。找封面、画图都交给 bin/vdminipanel（和 Mini 同一个程序，Mini 的“微信读书封面”屏保一直用它）：
# 先认微信读书自己存的 standby.png，再按正在读的书 id 在它的缓存里找封面图。Android 的数据从容器的根目录读（冻结了也能读），
# 容器不在时读 $SYS。最多 4 秒；找不到 / 画不了返回 1，调用的地方接着走老做法。
# mode=today：桌面画好的“今日卡片”（VeraHome BlocksHome.renderToday：日期、农历、诗句、天气、今天读了多久、继续阅读，
# 存在 /sdcard/Screensaver/.vd-today.png）。进屏保时 Android 来不及现画，桌面每次回到 / 离开前台时先画好；这里只认今天画的、
# PNG 头对的那张。画上了设 stoday=1（下面那行底部信息就不再叠：卡片里已经有日期和在读的书）。没有 / 不是今天的：返回 1，按老做法。
saver_today_draw() {
    stoday=0
    st_f=$SYS/data/media/0/Screensaver/.vd-today.png
    [ -f "$st_f" ] && [ ! -L "$st_f" ] && [ -s "$st_f" ] || { t "screensaver: today card not drawn yet (it is drawn when the launcher comes to the front)"; return 1; }
    [ "$(dd if="$st_f" bs=4 count=1 2>/dev/null | od -An -tx1 | tr -d ' \n')" = 89504e47 ] || { t "screensaver: today card is not a PNG"; return 1; }
    st_d=$(date -r "$st_f" +%Y%m%d 2>/dev/null)
    [ -n "$st_d" ] || st_d=$(date -d "@$(stat -c %Y "$st_f" 2>/dev/null)" +%Y%m%d 2>/dev/null)
    if [ -z "$st_d" ] || [ "$st_d" != "$(date +%Y%m%d)" ]; then t "screensaver: today card is from ${st_d:-?}, not today: using the usual pictures"; return 1; fi
    saver_draw "$st_f" "$st_f" 0 && { stoday=1; t "screensaver: today card"; return 0; }
    t "screensaver: today card could not be drawn"
    return 1
}
# #536：vdminipanel 找不到封面时的安全兜底（针对微信读书手机导入书 CB_*、无扩展名/.0 缓存、book_cover 目录或同书混合 WebP/JPEG 缓存）。
saver_cover_extract_bookid() {   # $1 = vdminipanel 输出，$2 = root1，$3 = root2 -> stdout bookid
    _sce_id=$(printf '%s\n' "$1" | sed -n 's/.*bookid=\([A-Za-z0-9_.-][A-Za-z0-9_.-]*\).*/\1/p' | head -1)
    if [ -n "$_sce_id" ] && [ "$_sce_id" != "(none)" ] && [ "$_sce_id" != "none" ]; then
        printf '%s\n' "$_sce_id"; return 0
    fi
    for _sce_r in "$2" "$3"; do
        [ -n "$_sce_r" ] && [ -d "$_sce_r" ] || continue
        for _sce_d in \
            "$_sce_r/data/data/com.tencent.weread.eink/shared_prefs" \
            "$_sce_r/data/user/0/com.tencent.weread.eink/shared_prefs" \
            "$_sce_r/data/data/com.tencent.weread/shared_prefs" \
            "$_sce_r/data/user/0/com.tencent.weread/shared_prefs"; do
            [ -d "$_sce_d" ] || continue
            for _sce_f in "$_sce_d"/*.xml; do
                [ -f "$_sce_f" ] && [ ! -L "$_sce_f" ] || continue
                _sce_id=$(sed -n 's/.*name="\(Reading_book_id\|Last_Read_Book\|currentReadingBookId\|lastReadBookId\|readingBookId\|last_read_book_id\|curReadingBookId\)"[^>]*>\([A-Za-z0-9_.-][A-Za-z0-9_.-]*\)<.*/\2/p' "$_sce_f" 2>/dev/null | head -1)
                if [ -n "$_sce_id" ]; then printf '%s\n' "$_sce_id"; return 0; fi
            done
        done
    done
    return 1
}
saver_cover_fallback() {   # $1 = root1，$2 = root2，$3 = vdminipanel 输出
    _scf_r1=$1; _scf_r2=$2; _scf_out=$3
    _scf_best=; _scf_best_sz=0; _scf_webp=0
    # 1. 扩展 standby 路径（含无扩展名/大小写目录）
    for _scf_r in "$_scf_r1" "$_scf_r2"; do
        [ -n "$_scf_r" ] && [ -d "$_scf_r" ] || continue
        for _scf_f in \
            "$_scf_r"/data/misc/standby*.png \
            "$_scf_r"/data/media/0/Android/data/com.tencent.weread.eink/files/standby* \
            "$_scf_r"/data/media/0/Android/data/com.tencent.weread.eink/files/Standby/* \
            "$_scf_r"/data/media/0/WeRead/standby* \
            "$_scf_r"/data/data/com.tencent.weread.eink/files/standby*; do
            [ -f "$_scf_f" ] && [ ! -L "$_scf_f" ] || continue
            _scf_sz=$(wc -c < "$_scf_f" 2>/dev/null | tr -d ' ')
            [ "${_scf_sz:-0}" -ge 2048 ] && [ "${_scf_sz:-0}" -le "${SAVER_MAX1:-33554432}" ] 2>/dev/null || continue
            saver_kind "$_scf_f"
            case "$skind" in
                png|jpeg|gif|bmp)
                    saver_complete "$_scf_f" || continue
                    if saver_draw "$_scf_f" "$_scf_f" 0; then
                        t "screensaver: book cover fallback standby ($_scf_f, $skind)"
                        return 0
                    fi ;;
            esac
        done
    done
    # 2. 按当前 bookid（含手机导入书 CB_* 与去前缀裸 ID）在缓存目录中按魔数查找（不限扩展名）
    _scf_id=$(saver_cover_extract_bookid "$_scf_out" "$_scf_r1" "$_scf_r2")
    [ -n "$_scf_id" ] || return 1
    _scf_bare=
    case "$_scf_id" in CB_*) _scf_bare=${_scf_id#CB_} ;; esac
    [ "${#_scf_bare}" -ge 6 ] || _scf_bare=
    for _scf_r in "$_scf_r1" "$_scf_r2"; do
        [ -n "$_scf_r" ] && [ -d "$_scf_r" ] || continue
        for _scf_rel in \
            data/data/com.tencent.weread.eink/cache/dataImage \
            data/data/com.tencent.weread.eink/cache/resourceImage \
            data/data/com.tencent.weread.eink/cache/image_manager_disk_cache \
            data/data/com.tencent.weread.eink/cache/WR_DISK_CACHE \
            data/data/com.tencent.weread.eink/cache/book_cover \
            data/data/com.tencent.weread.eink/cache/cover \
            data/data/com.tencent.weread.eink/files/book_cover \
            data/data/com.tencent.weread.eink/files/cover \
            data/media/0/Android/data/com.tencent.weread.eink/cache/dataImage \
            data/media/0/Android/data/com.tencent.weread.eink/cache/resourceImage \
            data/media/0/Android/data/com.tencent.weread.eink/cache/image_manager_disk_cache \
            data/media/0/Android/data/com.tencent.weread.eink/cache/WR_DISK_CACHE \
            data/media/0/Android/data/com.tencent.weread.eink/cache/book_cover \
            data/media/0/Android/data/com.tencent.weread.eink/cache/cover \
            data/media/0/Android/data/com.tencent.weread.eink/files/book_cover \
            data/media/0/Android/data/com.tencent.weread.eink/files/cover \
            data/data/com.tencent.weread/cache/dataImage \
            data/data/com.tencent.weread/cache/resourceImage \
            data/data/com.tencent.weread/cache/image_manager_disk_cache \
            data/data/com.tencent.weread/cache/WR_DISK_CACHE; do
            _scf_d="$_scf_r/$_scf_rel"
            [ -d "$_scf_d" ] || continue
            for _scf_f in "$_scf_d"/*"$_scf_id"* ${_scf_bare:+"$_scf_d"/*"$_scf_bare"*}; do
                [ -f "$_scf_f" ] && [ ! -L "$_scf_f" ] || continue
                _scf_sz=$(wc -c < "$_scf_f" 2>/dev/null | tr -d ' ')
                [ "${_scf_sz:-0}" -ge 2048 ] && [ "${_scf_sz:-0}" -le "${SAVER_MAX1:-33554432}" ] 2>/dev/null || continue
                saver_kind "$_scf_f"
                case "$skind" in
                    png|jpeg|gif|bmp)
                        saver_complete "$_scf_f" || continue
                        if [ "$_scf_sz" -gt "$_scf_best_sz" ] 2>/dev/null; then
                            _scf_best="$_scf_f"; _scf_best_sz="$_scf_sz"
                        fi ;;
                    webp) _scf_webp=$((_scf_webp + 1)) ;;
                esac
            done
        done
    done
    if [ -n "$_scf_best" ] && saver_draw "$_scf_best" "$_scf_best" 0; then
        t "screensaver: book cover fallback ($_scf_best, bookid=$_scf_id, ${_scf_best_sz}B)"
        return 0
    fi
    [ "$_scf_webp" -gt 0 ] && t "screensaver: book cover fallback saw $_scf_webp webp-only file(s) for bookid=$_scf_id"
    return 1
}
saver_cover_draw() {
    [ -x "$VD/bin/vdminipanel" ] || { t "screensaver: book cover skipped (bin/vdminipanel missing)"; return 1; }
    scr=$SYS; scp=$(cat "$W/pid" 2>/dev/null)
    [ -n "$scp" ] && [ -d "/proc/$scp/root/data" ] && scr=/proc/$scp/root
    scrc=0
    if type vd_timeout >/dev/null 2>&1; then
        scout=$(vd_timeout 4 "$VD/bin/vdminipanel" cover --root "$scr" --fallback-root "$SYS" --fb 2>&1) || scrc=$?
    else
        scout=$("$VD/bin/vdminipanel" cover --root "$scr" --fallback-root "$SYS" --fb 2>&1) || scrc=$?
    fi
    if [ "$scrc" = 0 ]; then t "screensaver: book cover ($scout)"; return 0; fi
    saver_cover_fallback "$scr" "$SYS" "$scout" && return 0
    t "screensaver: book cover not found (rc=$scrc $scout), using the usual pictures"
    return 1
}
# 屏保图片的格式（docs/host-settings.md 第 10 节，fix/saver-formats）。以前只认扩展名 png / jpg / jpeg，别的格式（webp、bmp、gif、
# 手机拍的 heic）放进去不报错也不显示。现在：
#  - 两个文件夹里这些扩展名（大小写都行）都算屏保图；真正是什么格式看文件头，不看扩展名（改了扩展名的 webp 也认得出来）。
#  - 桌面的屏保页打开时把每张图转成适合这块屏的灰度 PNG（按面板大小缩放，Android 能解 jpg / png / webp / bmp / gif），
#    放在 Screensaver/.vd-cache/：sd-<文件名>.png（Android 的 Screensaver）、vd-<文件名>.png（Kindle 的 veradroid/screensaver），
#    旁边的 .src 记着原图的“字节数 修改时间”。进屏保时原图没变就画转好的那张（小、快，几十兆的照片也不用在休眠的那一刻解码）。
#  - 没转过（还没打开过屏保页）时直接画原图：fbink 认 PNG / JPEG / BMP / GIF；webp / heic 之类画不了，跳到下一张，日志里写原因。
SAVER_EXTS='png jpg jpeg jpe jfif bmp gif webp heic heif avif tif tiff'
SAVER_CACHE=$SYS/data/media/0/Screensaver/.vd-cache
saver_is_img() {   # $1 = 文件名：扩展名在 SAVER_EXTS 里（不分大小写），不以 . 开头
    case "${1##*/}" in .*|*/*) return 1 ;; *.*) ;; *) return 1 ;; esac
    se=$(printf '%s' "${1##*.}" | tr 'A-Z' 'a-z')
    case " $SAVER_EXTS " in *" $se "*) return 0 ;; esac
    return 1
}
saver_kind() {     # 文件头 -> png / jpeg / gif / bmp / webp / heic / avif / tiff，认不出来时为空（设 skind）
    skind=
    sh_=$(dd if="$1" bs=16 count=1 2>/dev/null | od -An -tx1 2>/dev/null | tr -d ' \n')
    case "$sh_" in
    89504e470d0a1a0a*) skind=png ;;
    ffd8ff*) skind=jpeg ;;
    474946383[79]61*) skind=gif ;;
    424d*) skind=bmp ;;
    52494646????????57454250*) skind=webp ;;
    ????????6674797061766966*|????????6674797061766973*) skind=avif ;;
    ????????66747970*) skind=heic ;;
    49492a00*|4d4d002a*) skind=tiff ;;
    esac
}
saver_cached() {   # 桌面转好的灰度 PNG：有、不是链接、.src 和原图的“字节数 修改时间”一样（设 scache）
    scache=
    case "$1" in
    "$SYS"/data/media/0/Screensaver/*) sc_=$SAVER_CACHE/sd-${1##*/}.png ;;
    "$VD"/screensaver/*) sc_=$SAVER_CACHE/vd-${1##*/}.png ;;
    *) return 1 ;;
    esac
    [ -f "$sc_" ] && [ ! -L "$sc_" ] && [ -s "$sc_" ] && [ -f "$sc_.src" ] || return 1
    sc_src=$(cat "$sc_.src" 2>/dev/null)
    sc_st=$(stat -c '%s %Y' "$1" 2>/dev/null)
    [ -n "$sc_st" ] || return 1
    case "$sc_src" in "$sc_st"|"${sc_st} c") ;; *) return 1 ;; esac
    scache=$sc_
}
saver_complete() { # 没传完 / 截断的 JPEG、PNG（fbink 照样画出半张，剩下黑的灰的）：最后 4 KB 里要有 FF D9 / IEND（桌面 SaverFormat.complete 同一规则）
    case "$skind" in
    jpeg) tail -c 4096 "$1" 2>/dev/null | od -An -v -tx1 2>/dev/null | tr '\n' ' ' 2>/dev/null | tr -s ' ' 2>/dev/null | grep -q 'ff d9' ;;
    png) tail -c 4096 "$1" 2>/dev/null | grep -q IEND ;;
    *) return 0 ;;
    esac
}
saver_resolve() {  # 进屏保时这张图真正要画的文件（设 sdraw；空 = 这张用不了，写日志说为什么）
    sdraw=
    saver_cached "$1" && { sdraw=$scache; return 0; }
    saver_kind "$1"
    case "$skind" in
    png|jpeg|gif|bmp)
        if [ "$(stat -Lc %s "$1" 2>/dev/null || wc -c < "$1" | tr -d ' ')" -gt $SAVER_MAX1 ]; then t "screensaver: skipped $1 (bigger than 32 MB: too slow to decode while going to sleep)"
        elif saver_complete "$1"; then sdraw=$1; else t "screensaver: skipped $1 ($skind file is cut short)"; fi ;;
    '') t "screensaver: skipped $1 (not an image this Kindle can show)" ;;
    webp) t "screensaver: skipped $1 (webp: open 设置 → 屏保 once so the launcher converts it)" ;;
    *) t "screensaver: skipped $1 ($skind: this format cannot be shown, convert it to JPG or PNG)" ;;
    esac
}
# 给桌面看 veradroid/screensaver/ 里的图（Android 看不到 Kindle 的 veradroid 文件夹）：临时拷到 $X/saver/（tmpfs，Android 里 /dev/kfb/saver/），
# 另拷一张 Kindle 自带的屏保图当“Kindle 自带”的预览。页面关掉时 saver done 删掉。拷贝保留修改时间（cp -p：桌面转图时要记原图的修改时间）。
# 每张不超过 32 MB、合计不超过 96 MB（tmpfs 占的是内存）、最多 200 张；没拷的写进 .skipped（“文件名<TAB>字节数”），页面上说太大。
# 还写 .panel（屏保画在多大的屏上：fbink 看到的宽 高）和 .elsewhere（Kindle 盘上别的常见屏保文件夹里有几张图，那些地方 VeraDroid 不读）。
SAVER_MAX1=33554432
SAVER_MAXALL=100663296
saver_cmd() {
    case "$1" in
    list)
        rm -rf $X/saver $X/saver.tmp $X/ctl/saver.listed; mkdir -p $X/saver.tmp || return 0
        mem_kb=$(sed -n 's/^MemTotal:[[:space:]]*\([0-9][0-9]*\).*/\1/p' /proc/meminfo 2>/dev/null | head -1)
        maxall=$SAVER_MAXALL
        [ -n "$mem_kb" ] && [ "$mem_kb" -le 600000 ] && maxall=25165824
        n=0; tot=0; : > $X/saver.tmp/.skipped; : > $X/saver.tmp/.cached
        for f in "$VD"/screensaver/*; do
            [ -f "$f" ] && [ ! -L "$f" ] || continue
            saver_is_img "$f" || continue
            case "${f##*/}" in default.png|default.PNG) continue ;; esac
            sz=$(stat -Lc %s "$f" 2>/dev/null || wc -c < "$f" | tr -d ' ')
            if [ $n -ge 200 ]; then
                printf '%s\t%s\tcount\n' "${f##*/}" "$sz" >> $X/saver.tmp/.skipped; continue
            fi
            if [ "$sz" -gt $SAVER_MAX1 ]; then
                printf '%s\t%s\tsize\n' "${f##*/}" "$sz" >> $X/saver.tmp/.skipped; continue
            fi
            if saver_cached "$f"; then
                printf '%s\n' "${f##*/}" >> $X/saver.tmp/.cached
                n=$((n + 1)); continue
            fi
            if [ $((tot + sz)) -gt $maxall ]; then
                printf '%s\t%s\ttotal\n' "${f##*/}" "$sz" >> $X/saver.tmp/.skipped; continue
            fi
            cp -p "$f" $X/saver.tmp/ 2>/dev/null && { n=$((n + 1)); tot=$((tot + sz)); }
        done
        for f in /usr/share/blanket/screensaver/bg_ss*.png; do [ -f "$f" ] && { cp "$f" $X/saver.tmp/.kindle-preview.png 2>/dev/null; break; }; done
        pw=; ph=
        if [ -x "$FBINK" ]; then
            fe=$("$FBINK" -e 2>/dev/null | tr ';' '\n')
            pw=$(printf '%s\n' "$fe" | sed -n 's/^viewWidth=\([0-9][0-9]*\)$/\1/p' | head -1)
            ph=$(printf '%s\n' "$fe" | sed -n 's/^viewHeight=\([0-9][0-9]*\)$/\1/p' | head -1)
        fi
        [ -n "$pw" ] && [ -n "$ph" ] && echo "$pw $ph" > $X/saver.tmp/.panel
        : > $X/saver.tmp/.elsewhere
        for d in /mnt/us/screensaver /mnt/us/linkss/screensavers /mnt/us/documents/screensaver "$VD/Screensaver" "$VD/screensavers"; do
            [ -d "$d" ] || continue
            [ "$d" -ef "$VD/screensaver" ] 2>/dev/null && continue      # vfat / 不分大小写的盘上 Screensaver 就是 screensaver
            c=0; for f in "$d"/*; do [ -f "$f" ] && saver_is_img "$f" && c=$((c + 1)); done
            [ $c -gt 0 ] && printf '%s\t%s\n' "${d#/mnt/us/}" "$c" >> $X/saver.tmp/.elsewhere
        done
        chmod 755 $X/saver.tmp; chmod 644 $X/saver.tmp/* $X/saver.tmp/.[a-z]* 2>/dev/null
        mv $X/saver.tmp $X/saver; : > $X/ctl/saver.listed && chmod 644 $X/ctl/saver.listed 2>/dev/null
        t "screensaver: exported $n image(s) from veradroid/screensaver for the picker$([ -s $X/saver/.skipped ] && echo ", $(wc -l < $X/saver/.skipped | tr -d ' ') too big")" ;;
    done) rm -rf $X/saver $X/saver.tmp $X/ctl/saver.listed ;;
    esac
}

# 屏保页的“删除”（feat/saver-delete-1130）：删 veradroid/screensaver/ 里的一张图（Android 看不到那个文件夹，只能宿主删）+ 它的转换缓存
# （.vd-cache/vd-<名字>.png 和 .src）+ 给桌面看的临时副本（$X/saver/）和 .cached / .skipped 里的那一行。只删这一个名字：同名的
# Android 里的 Screensaver/<名字>（sd-）和它的缓存是另一份，不碰。名字必须是普通屏保图片文件名（不含 /、不以 . 开头、扩展名在
# SAVER_EXTS 里、不是 default.png），软链不删；没有这个文件算已经删好。从桌面经 wa 请求 saverdel 来（webadmin.sh），输出写给桌面看：ok=1 / error=...
saver_delete() {
    sdn_=$1
    case "$sdn_" in ''|*/*|.*) echo "error=name"; return 0 ;; esac
    [ "$(printf '%s' "$sdn_" | tr -d '\000-\037\177')" = "$sdn_" ] || { echo "error=name"; return 0; }
    saver_is_img "$sdn_" || { echo "error=name"; return 0; }
    case "$sdn_" in default.png|default.PNG) echo "error=name"; return 0 ;; esac
    sdf_=$VD/screensaver/$sdn_
    if [ -L "$sdf_" ]; then echo "error=name"; return 0; fi
    if [ -e "$sdf_" ]; then
        [ -f "$sdf_" ] || { echo "error=name"; return 0; }
        rm -f "$sdf_" 2>/dev/null
        if [ -e "$sdf_" ]; then t "screensaver: could not delete $sdf_"; echo "error=rm"; return 0; fi
    fi
    rm -f "$SAVER_CACHE/vd-$sdn_.png" "$SAVER_CACHE/vd-$sdn_.png.src" "$X/saver/$sdn_" 2>/dev/null
    for sdl_ in .skipped .cached; do
        [ -f "$X/saver/$sdl_" ] || continue
        SDN=$sdn_ awk -F'\t' 'BEGIN { n = ENVIRON["SDN"] } $1 != n' "$X/saver/$sdl_" > "$X/saver/$sdl_.new" 2>/dev/null && cat "$X/saver/$sdl_.new" > "$X/saver/$sdl_" 2>/dev/null
        rm -f "$X/saver/$sdl_.new" 2>/dev/null
    done
    t "screensaver: deleted veradroid/screensaver/$sdn_ (and its converted copy)"
    echo "ok=1"
    return 0
}

# Android 的 内部存储/Screensaver（/sdcard/Screensaver）：用户放屏保图片的另一个地方。开机就建好，里面放一份说明
# （和 veradroid/screensaver/ 的那份对应）。以前要等桌面第一次打开屏保页才由桌面自己建，是桌面 uid 的 0700
# （测试机上：10012 drwx------），传书网页以外的应用、文件管理进不去。现在和 Books / Download 一样：属主 media_rw（1023，
# sdcard 守护进程用它）、777。里面已有的文件（桌面写的 .vd-saver、导入的图）不动。
SAVER_NOTE_SD="把屏保图片（jpg / png / webp / bmp / gif，大小写都行）放在这个文件夹里。
Kindle 休眠时，VeraDroid 显示这里的图片。在 设置 → 屏保 里可以选“轮换全部图片”或只用其中一张。
竖图、和屏幕差不多大最好。webp 图要先打开一次 设置 → 屏保（桌面会把它转好）；手机拍的 HEIC 照片请先转成 JPG。

也可以用 USB 连电脑，放进 Kindle 盘的 veradroid/screensaver/ 文件夹；传书网页的“文件”里也能上传到这里。"
# 屏保文件夹（Android 的 Screensaver + 里面的 .vd-cache）里的东西主人不对时修回来（用户反馈 2026-11-29：导入图片报
# “转换失败：…/Screensaver/.vd-cache/sd-xxx.png.png.tmp (Permission denied)”，以前导入的图也用不了）。桌面（VeraHome）直接在
# /data/media/0/Screensaver 里读写，靠的是目录 777；系统重装 / 上次开机没走完后桌面的 uid 变了（或被 root 动过），旧的 .vd-cache（0700）、
# 导入的图（0600）还属于旧主人，新桌面进不去、读不了、覆盖不了。开机前（container_start）和每次开机后（saver_dir_fix）把
# Screensaver、它里面的文件、.vd-cache* 目录和里面的文件交给 media_rw（1023）：目录 777、文件 666，只改主人不对 / 权限不够的，不跟随软链，
# 不删任何东西（图片是用户的）。只看这几层，不钻进用户自己建的子文件夹。
saver_tree_fix() {
    sdt=$SYS/data/media/0/Screensaver
    [ ! -L "$SYS/data/media/0" ] && [ ! -L "$sdt" ] && [ -d "$sdt" ] || return 0
    svn=0
    for sdp in "$sdt" "$sdt"/* "$sdt"/.[!.]* "$sdt"/.vd-cache*/* "$sdt"/.vd-cache*/.[!.]*; do
        [ -e "$sdp" ] && [ ! -L "$sdp" ] && [ ! -L "${sdp%/*}" ] || continue     # 软链和软链目录里面的都不碰
        sdo=$(stat -c '%u %a' "$sdp" 2>/dev/null) || continue
        if [ -d "$sdp" ]; then
            case "$sdp" in "$sdt"|"$sdt"/.vd-cache*) ;; *) continue ;; esac      # 用户自己的子文件夹不动
            [ "$sdo" = "1023 777" ] && continue
            chown 1023:1023 "$sdp" 2>/dev/null; chmod 777 "$sdp" 2>/dev/null
        else
            case "$sdo" in "1023 "[0-7][0-7][4-7]) continue ;; esac     # 属主对、别的 uid 读得了就行
            chown 1023:1023 "$sdp" 2>/dev/null; chmod 666 "$sdp" 2>/dev/null
        fi
        svn=$((svn + 1))
    done
    [ "$svn" -gt 0 ] && t "screensaver: gave $svn entr$([ $svn = 1 ] && echo y || echo ies) in Screensaver back to media_rw (wrong owner / mode)"
    return 0
}
saver_dir_fix() {
    sdd=$SYS/data/media/0
    [ -d "$sdd" ] || return 0
    [ -L "$sdd/Screensaver" ] && return 0
    { [ -e "$sdd/Screensaver" ] && [ ! -d "$sdd/Screensaver" ]; } && return 0     # 同名的文件：用户的，不动
    mkdir -p "$sdd/Screensaver" 2>/dev/null || return 0
    chown 1023:1023 "$sdd/Screensaver" 2>/dev/null || true; chmod 777 "$sdd/Screensaver" 2>/dev/null || true
    sdn="$sdd/Screensaver/把屏保图片放这里.txt"
    [ -L "$sdn" ] && rm -f "$sdn" 2>/dev/null
    [ -L "$sdn" ] && return 0
    if [ "$(cat "$sdn" 2>/dev/null)" != "$SAVER_NOTE_SD" ]; then
        { printf '%s\n' "$SAVER_NOTE_SD" > "$sdn" && chmod 644 "$sdn" && chown 1023:1023 "$sdn"; } 2>/dev/null || true
    fi
    saver_tree_fix
    return 0
}

# 屏保信息条（#257，参考“墨痕”锁屏）：.vd-saver 里有 info=1 时，在画好的屏保底部盖一条白底：
#   12月13日 星期日 · 在读《书名》 42%
# 书和进度来自自带阅读器写的 documents/.vdsync/progress.json（docs/progress-sync.md，取最近读的那本）；没有就只写日期。
saver_info_on() { [ -f "$SAVER_SEL" ] && [ ! -L "$SAVER_SEL" ] && grep -qx 'info=[12]' "$SAVER_SEL" 2>/dev/null; }
saver_info_book() {   # 设 si_book（书名）和 si_pct（百分比整数，可能为空）
    si_book=; si_pct=
    si_pj=/mnt/us/documents/.vdsync/progress.json
    [ -f "$si_pj" ] && [ ! -L "$si_pj" ] || return 0
    [ "$(wc -c < "$si_pj" 2>/dev/null)" -le 1048576 ] 2>/dev/null || return 0
    # VeraHome 写的是每个字段一行的 JSON（toString(1)）：逐本记下 title / percent / ts，留 ts 最大的
    si_line=$(awk '
        /"title":/   { t=$0; sub(/^[^:]*: *"/, "", t); sub(/",? *$/, "", t) }
        /"percent":/ { p=$0; sub(/^[^:]*: */, "", p); sub(/,? *$/, "", p) }
        /"ts":/      { s=$0; sub(/^[^:]*: */, "", s); sub(/,? *$/, "", s); if (s + 0 > best) { best = s + 0; bt = t; bp = p }; t = ""; p = "" }
        END { if (bt != "") print bp "\t" bt }' "$si_pj" 2>/dev/null)
    [ -n "$si_line" ] || return 0
    si_book=${si_line#*	}
    si_p=${si_line%%	*}
    case "$si_p" in ''|*[!0-9.]*) si_pct= ;; *) si_pct=$(awk -v p="$si_p" 'BEGIN { printf "%d", p * 100 + 0.5 }') ;; esac
    # 书名太长截一截（fbink 一行放不下会折行）；去掉引号转义
    si_book=$(printf '%s' "$si_book" | sed 's/\\"/"/g' | cut -c1-60)
}
saver_info_draw() {
    [ "${stoday:-0}" = 1 ] && return 0   # 今日卡片里已经有日期和在读的书
    saver_info_on || return 0
    [ -x "$FBINK" ] && [ -n "$KFONT" ] && [ -f "$KFONT" ] || return 0
    si_e=$($FBINK -e 2>/dev/null | tr ';' '\n')
    si_h=$(printf '%s\n' "$si_e" | sed -n 's/^viewHeight=//p' | head -1); si_wd=$(printf '%s\n' "$si_e" | sed -n 's/^viewWidth=//p' | head -1)
    [ "${si_h:-0}" -gt 0 ] 2>/dev/null || si_h=1696
    [ "${si_wd:-0}" -gt 0 ] 2>/dev/null || si_wd=1272
    si_px=$(( 34 * si_h / 1696 )); si_band=$(( 110 * si_h / 1696 )); si_bot=$(( 36 * si_h / 1696 ))
    case "$(date +%u 2>/dev/null)" in 1) si_w=一 ;; 2) si_w=二 ;; 3) si_w=三 ;; 4) si_w=四 ;; 5) si_w=五 ;; 6) si_w=六 ;; *) si_w=日 ;; esac
    si_txt="$(date +%-m月%-d日 2>/dev/null || date +%m月%d日) 星期$si_w"
    si_book=; grep -qx 'info=2' "$SAVER_SEL" 2>/dev/null || saver_info_book   # info=2：只写日期（#379）
    if [ -n "$si_book" ]; then
        si_txt="$si_txt  ·  在读《$si_book》"
        [ -n "$si_pct" ] && si_txt="$si_txt $si_pct%"
    fi
    # 先把底部一条清成白色，再居中写一行字（不闪刷：屏保图刚整屏刷过）
    "$FBINK" -q -k top=$(( si_h - si_band )),left=0,width=$si_wd,height=$si_band -B WHITE >/dev/null 2>&1
    "$FBINK" -q -m -t "regular=$KFONT,px=$si_px,top=$(( si_h - si_band + (si_band - si_px) / 2 - si_px / 4 )),bottom=$si_bot" -B WHITE -C BLACK "$si_txt" >/dev/null 2>&1 \
        && t "screensaver: info line ($si_txt)" || t "screensaver: info line could not be drawn"
    return 0
}
