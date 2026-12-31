# SPDX-License-Identifier: GPL-3.0-or-later
# 开机画面：标题 + 随机一句与读书有关的诗文（中文和英文都有）+ 底部进度条。直接用 fbink 画（显示桥在开机期间被 ctl/sleep 挡住，不会盖掉它）。
# 进度来自 Android 自己的开机事件（logcat -b events 里的 boot_progress_*），不是假的计时条。
POEMS=$VD/boot/poems.txt

# 按语言挑（docs/i18n.md 2.6）：zh 只挑中文那几首、en 只挑英文、ja 用 poems-ja.txt；没设语言（auto）和原来一样全挑
splash_pick() {
    [ -f "$POEMS" ] || return 1
    sp_src=$POEMS
    case "$(vd_lang 2>/dev/null)" in
        zh) LC_ALL=C grep '[^ -~]' "$POEMS" > $W/poems.sel ;;
        en) LC_ALL=C grep -v '[^ -~]' "$POEMS" | grep . > $W/poems.sel ;;
        ja) if [ -s "$VD/boot/poems-ja.txt" ]; then cp "$VD/boot/poems-ja.txt" $W/poems.sel; else : > $W/poems.sel; fi ;;
        *) : > $W/poems.sel ;;
    esac
    [ -s $W/poems.sel ] && sp_src=$W/poems.sel
    n=$(grep -c . "$sp_src")
    [ "$n" -gt 0 ] || return 1
    r=$(( $(head -c 2 /dev/urandom | od -An -tu2 | tr -d ' \n') % n + 1 ))
    sed -n "${r}p" "$sp_src" > $W/poem
}

# 副标题按语言挑（docs/i18n.md 2.6）；没设语言（auto）= 中文，和原来一样
sp_tagline() {
    case "$(vd_lang 2>/dev/null)" in
        en) echo "Android for reading on E Ink" ;;
        ja) echo "E Ink で読書するための Android" ;;
        *) echo "墨水屏上的 Android 阅读环境" ;;
    esac
}

# 整屏画一次（带一次闪刷，把书库的画面彻底盖掉）
splash_begin() {
    # Kindle UI is paused and the framebuffer is free by now. Probe here too:
    # the early common.sh probe can fail while awesome is still holding fb0.
    fbink_probe || return 0
    [ -n "$SPLASH_KEEP" ] || splash_pick
    touch $X/ctl/sleep $W/splash.on 2>/dev/null     # 显示桥：开机期间不要画 Android 的帧（$W/splash.on 防止 sleep_reconcile 误撤 ctl/sleep）
    T="regular=$KFONT"
    TT="regular=${VP_FTITLE:-$KFONT}"
    # 位置和字号按 PW6（1696 高）定的：小屏（PW3 1448、PW2 1024）按高度等比缩，否则上下边距之和超过屏高，
    # FBInk 拒绝画字（"Opposing margins sum to greater than the viewport"），开机画面只剩进度条
    SH=$($FBINK -e 2>/dev/null | tr ';' '\n' | sed -n 's/^viewHeight=//p' | head -1)
    [ "${SH:-0}" -gt 0 ] 2>/dev/null || SH=$(sed -n 's/.*U:\([0-9][0-9]*\)x\([0-9][0-9]*\)p.*/\1 \2/p' /sys/class/graphics/fb0/modes 2>/dev/null | awk '$2 >= $1 { print $2; exit }')
    [ "${SH:-0}" -gt 0 ] 2>/dev/null || SH=1696
    sc() { echo $(( $1 * SH / 1696 )); }
    $FBINK -q -c -b -m -t $TT,px=$(sc 96),top=$(sc 320),bottom=$(sc 1200) "VeraDroid"
    $FBINK -q -b -m -t $T,px=$(sc 30),top=$(sc 462),bottom=$(sc 1100) "$(sp_tagline)"
    if type vp_r >/dev/null 2>&1 && sp_geom; then
        sp_rw=$(vp_sc 180); sp_rh=$(vp_sc 2); [ $sp_rh -ge 2 ] || sp_rh=2
        vp_r $(( (VP_W - sp_rw) / 2 )) $(sc 568) $sp_rw $sp_rh BLACK
    fi
    if [ -s $W/poem ]; then
        title=$(cut -d'|' -f1 $W/poem); poet=$(cut -d'|' -f2 $W/poem)
        tpx=36; case "$title" in *[A-Za-z]*) tpx=28 ;; esac
        $FBINK -q -b -m -t $T,px=$(sc $tpx),top=$(sc 700),bottom=$(sc 900) "$title · $poet"
        # 英文诗句更长：字小一点，行距也小一点，免得超出屏幕宽度
        px=52; step=96
        case "$(cut -d'|' -f3 $W/poem)" in *[A-Za-z]*) px=40; step=78 ;; esac
        # 诗句整段一次画出（每次调用 fbink 都要读一遍字体，分开画很慢）
        body=""; i=3
        while line=$(cut -d'|' -f$i $W/poem) && [ -n "$line" ]; do
            body="${body:+$body
}$line"
            i=$((i + 1)); [ $i -gt 8 ] && break
        done
        $FBINK -q -b -m -t $T,px=$(sc $px),top=$(sc 800),bottom=$(sc 500) "$body"
    fi
    # 底部：方块进度框（sp_box）；FBInk 太老 / 没有 progress.sh 时退回原来的整宽进度条
    if type vp_frame >/dev/null 2>&1 && sp_geom; then sp_box ${2:-3}; else $FBINK -q -b -P ${2:-3} -y -5; fi
    $FBINK -q -f -s
}

# 开机画面在后台画（splash_begin + 第一格进度；同 pw6 / k49）：fbink 每画一段字都要读一遍字体，老机型上整屏画完要好几秒
# （kv 模拟器 6.4 s），以前显示桥、触摸、容器都要等它画完才开始（perf/boot-path-x10）。fbink 探测（拿到可用的 FBINK，
# display_prepare 要用它读屏幕几何）仍在前台做。之后再画进度条（splash_update）之前先 splash_wait：两个 fbink 同时画同一块会花屏。
splash_bg() {
    fbink_probe || return 0
    ( splash_begin "$@"; splash_update 12 ) </dev/null &
    echo $! > $W/splash.pid
}
splash_wait() {
    sw_p=$(cat $W/splash.pid 2>/dev/null); rm -f $W/splash.pid
    [ -n "$sw_p" ] || return 0
    sw_i=0; while kill -0 "$sw_p" 2>/dev/null && [ $sw_i -lt 150 ]; do usleep 100000; sw_i=$((sw_i + 1)); done
    return 0
}

# 后台停 Kindle 服务（512 MB 机型连书库 KPPMainApp 一起停）时，X 会把桌面背景重画成白色，盖掉开机画面的字
# （PW3 模拟器实测：帧缓冲里只剩进度条）。等停完再画一遍（同一句诗），开机还没完成才画。
splash_after_stop() {
    fbink_probe || return 0
    i=0; while [ ! -f $FWD/stopdone ] && [ $i -lt 60 ]; do sleep 1; i=$((i + 1)); done
    sleep 2
    # 后台的第一遍（splash_bg）还没画完：等它画完再重画，两个 fbink 不同时画（不删 splash.pid，veradroid.sh 的 splash_wait 还要用）
    sas_p=$(cat $W/splash.pid 2>/dev/null); sas_i=0
    while [ -n "$sas_p" ] && kill -0 "$sas_p" 2>/dev/null && [ $sas_i -lt 150 ]; do usleep 100000; sas_i=$((sas_i + 1)); done
    [ -f $X/ctl/sleep ] || return 0
    SPLASH_KEEP=1 splash_begin "" "${PCT:-20}"
}

# 只更新底部进度条（它自带百分比，不再重复写一遍；局部刷新，很快）
splash_update() {   # $1 = 百分比  $2 = 文字
    fbink_probe || return 0
    if type vp_frame >/dev/null 2>&1 && sp_geom; then
        # 框架本来就停着（重启 Android）时 framework_stop 不会调 splash_begin：第一次更新时补画整屏
        [ -f $W/splash.on ] || splash_begin "" "$1"
        sp_draw "$1" "${2:-正在启动 Android}"
        return 0
    fi
    $FBINK -q -P $1 -y -5
}

# 开机完成：放开显示桥，整屏闪刷把 Android 桌面画出来
splash_end() {
    rm -f $X/ctl/sleep $W/splash.on
    # 开机（或自动更新后重启）期间没人碰屏幕，Kindle 的空闲计时一直在走，开完机马上就息屏（#251）：开机画面结束时续一次
    vd_timeout 5 lipc-set-prop -i com.lab126.powerd touchScreenSaverTimeout 1 >/dev/null 2>&1 &
    epd_send FULL
}

# ---- 开机画面底部的进度框（对齐现代简约方格桌面风格：极简细黑线框、无投影、宋体标题、纤细方格；progress.sh）----
# 状态放在 $W/splash.*（splash_update 在 veradroid.sh 和后台的 boot_watch 两个进程里都会调）。
# 刷新：方格只补新涂黑的格子，字变了才写；整个框一次局部刷新（GL16，不闪）。已用时间至少 5 秒走一次（splash_tick）。
sp_geom() {
    type vp_fb_find >/dev/null 2>&1 || return 1
    [ "${VP_W:-0}" -gt 0 ] 2>/dev/null || vp_fb_find "$FBINK" || return 1
    SPM=$(vp_sc 64); SPW=$((VP_W - 2 * SPM)); SPH=$(vp_sc 364); SPY=$((VP_H - SPH - $(vp_sc 64)))
    G_SH=0; G_PAD=$(vp_sc 36); G_BX=$((SPM + G_PAD)); G_BARW=$((SPW - 2 * G_PAD))
    G_BARY=$((SPY + $(vp_sc 144))); G_BARH=$(vp_sc 34); G_GAP=$(vp_sc 6); G_CW=$(( (G_BARW - G_GAP * (VP_N - 1)) / VP_N ))
    SPTX=$G_BX; SPTW=$((G_BARW - $(vp_sc 220))); SPPX=$((G_BX + G_BARW - $(vp_sc 210))); SPPW=$(vp_sc 210)
    SPI1=$((SPY + $(vp_sc 204))); SPI2=$((SPY + $(vp_sc 258)))
    return 0
}
sp_box() { # pct：画整个框（splash_begin 里，不刷新，最后整屏刷一次）
    sp_geom || return 0
    vp_frame $SPM $SPY $SPW $SPH 0
    vp_bar_all 0
    date +%s > $W/splash.t0; echo 0 > $W/splash.cells; : > $W/splash.txt; touch $W/splash.on
    sp_draw "${1:-3}" "正在准备" norefresh
}
# 进度框里的字按语言挑（en / ja；没设语言（auto）= 中文，和原来一样）。阶段名在 bootwatch.sh 里一直是中文，只在画的时候翻；
# 没有对应译文的原样显示。标题一行放不下会被裁掉：英文别超过 27 个字母，日文别超过 16 个字（tests/splash-lang-test.sh 查）
sp_stage() { # 中文阶段名
    case "$(vd_lang 2>/dev/null)" in
        en) case "$1" in
            正在准备) echo "Getting ready" ;;
            正在启动\ Android|启动\ Android) echo "Starting Android" ;;
            正在启动\ Android\ 内核服务) echo "Starting core services" ;;
            加载常用类库) echo "Loading libraries" ;;
            启动系统服务) echo "Starting system services" ;;
            启动包管理) echo "Starting package manager" ;;
            扫描系统应用) echo "Checking system apps" ;;
            扫描已安装的应用) echo "Checking installed apps" ;;
            应用已就绪) echo "Apps are ready" ;;
            准备桌面) echo "Preparing Home" ;;
            正在显示桌面) echo "Showing Home" ;;
            没有进展，正在处理…) echo "No progress, fixing it…" ;;
            *) echo "$1" ;;
            esac ;;
        ja) case "$1" in
            正在准备) echo "準備しています" ;;
            正在启动\ Android|启动\ Android) echo "Android を起動中" ;;
            正在启动\ Android\ 内核服务) echo "基本サービスを起動中" ;;
            加载常用类库) echo "ライブラリを読み込み中" ;;
            启动系统服务) echo "システムサービスを起動中" ;;
            启动包管理) echo "アプリ管理を起動中" ;;
            扫描系统应用) echo "システムアプリを確認中" ;;
            扫描已安装的应用) echo "追加したアプリを確認中" ;;
            应用已就绪) echo "アプリの準備完了" ;;
            准备桌面) echo "ホームを準備中" ;;
            正在显示桌面) echo "ホームを表示中" ;;
            没有进展，正在处理…) echo "進まないため対処中…" ;;
            *) echo "$1" ;;
            esac ;;
        *) echo "$1" ;;
    esac
}
# sp_info 写好中文的 i1 / i2 以后换成英文 / 日文。先写中文再换：判断“是不是在优化应用”看的是中文，
# $W/splash.dexopt 也必须一直是中文（bootwatch.sh 的 bw_dexn 从里面取序号判断有没有进展）
sp_info_tr() {
    si_l=$(vd_lang 2>/dev/null)
    case "$si_l" in en|ja) ;; *) return 0 ;; esac
    si_t=$(vp_mmss $e); si_n=; si_p=
    case "$i1" in
        *"正在优化应用 "*)
            si_n=${i1#*正在优化应用 }; si_p=${si_n#* · }; si_n=${si_n%% · *}
            si_n=${si_n#第 }; si_n=${si_n% 个}
            # 包名太长会挤到第二行、被下面一行盖掉：留后半段（能认出是哪个应用）
            [ ${#si_p} -le 21 ] || si_p="…$(printf '%s' "$si_p" | tail -c 20)" ;;
    esac
    if [ "$si_l" = en ]; then
        i1="$si_t elapsed"; [ -z "$si_n" ] || i1="$i1 · Optimizing $si_n · $si_p"
        case "$i2" in
            "") ;;
            更新后首次启动*) i2="First boot after an update: checking apps, about 2–3 min. It is not frozen" ;;
            第一次开机*) i2="First boot after install or update: apps are being optimized, so it is slower" ;;
            要回*) i2="To go back to Kindle: long-press the same corner once more. Otherwise it keeps starting" ;;
            比平常慢一些*) i2="A little slower than usual, please wait" ;;
            比平常慢*) i2="Slow, probably optimizing apps. $(sp_escape_hint)Returns to Kindle after $(( ${BW_QUIET_S:-300} / 60 )) min without progress" ;;
        esac
    else
        i1="経過 $si_t"; [ -z "$si_n" ] || i1="$i1 · 最適化中 $si_n · $si_p"
        case "$i2" in
            "") ;;
            更新后首次启动*) i2="更新後の初回起動：アプリを確認中（約 2〜3 分）。フリーズではありません" ;;
            第一次开机*) i2="インストール / 更新後の初回起動：アプリを最適化するため時間がかかります" ;;
            要回*) i2="Kindle に戻るには、同じ角をもう一度長押ししてください。何もしなければ起動を続けます" ;;
            比平常慢一些*) i2="いつもより少し時間がかかっています。お待ちください" ;;
            比平常慢*) i2="時間がかかっています（アプリの最適化中かもしれません）。$(sp_escape_hint)$(( ${BW_QUIET_S:-300} / 60 )) 分進まなければ自動で Kindle に戻ります" ;;
        esac
    fi
}
sp_info() { # 第一行：已用时间 + 正在优化哪个应用；第二行：慢的时候告诉用户怎么办
    e=$(( $(date +%s) - $(cat $W/splash.t0 2>/dev/null || date +%s) ))
    i1="已用 $(vp_mmss $e)"
    if [ -f $X/ctl/compile.status ] && grep -q '^state=running' $X/ctl/compile.status 2>/dev/null; then
        cs_i=$(sed -n 's/^index=//p' $X/ctl/compile.status); cs_n=$(sed -n 's/^total=//p' $X/ctl/compile.status); cs_p=$(sed -n 's/^pkg=//p' $X/ctl/compile.status)
        i1="$i1 · 正在优化应用 ${cs_i:-?}/${cs_n:-?} · $cs_p"
    elif [ -s $W/splash.dexopt ]; then
        i1="$i1 · $(cat $W/splash.dexopt)"
    fi
    # 这句以前每次开机都写（第 6 次开机还在，走查 12-23）。只在真的在优化应用时写
    i2=
    case "$i1" in *优化*|*dexopt*|*Optimiz*) i2="第一次开机（刚装好 / 刚更新）要优化应用，会慢一些" ;; esac
    # 这个版本还没成功开过机（刚装好 / 刚更新，bootwatch.sh 开机成功时记 $SYS/booted.version）：从一开始就说明会慢。
    # 以前只在“正在优化应用”时才写，首次开机前两三分钟写的是“比平常慢一些”（走查 2.0.196）。
    [ -z "$i2" ] && [ "$(cat "$VD/version" 2>/dev/null)" != "$(cat "$SYS/booted.version" 2>/dev/null)" ] && i2="第一次开机（刚装好 / 刚更新）要优化应用，会慢一些"
    # 没在优化、也不是首次，只是慢（模拟器和慢的机器正常开机也会超过 40 秒）：不说“第一次开机”（走查 2.0.194：第 3 次开机 0:47 起还写着）
    [ -z "$i2" ] && [ $e -ge ${SPLASH_SLOW_HINT_S:-40} ] && i2="比平常慢一些，请再等等"
    # 包管理真的在逐个检查应用（装好 / 更新后的第一次开机，PW4 真机报告里这一段 100 多秒，被当成死机）：说清楚要多久
    [ -s $W/splash.dexopt ] && i2="更新后首次启动正在检查应用，约 2–3 分钟，不是死机"
    # 慢了：告诉用户真的能做什么（2026-11-29：以前这里叫用户去强制重启，重启后再启动照样卡，屏幕还黑了）。
    # 能回 Kindle 的手势按设置里真绑了“回 Kindle”的来写（默认左下角长按 2 秒）；卡住 N 分钟没动静宿主会自己回 Kindle，不用等 10 分钟
    [ $e -ge 180 ] && i2="比平常慢，多半在优化应用，再等等。$(sp_escape_hint)卡住 $(( ${BW_QUIET_S:-300} / 60 )) 分钟没进展会自动回到 Kindle"
    if [ -f $W/exit.ask ]; then      # 开机时手势回 Kindle 要做两次（action.sh boot_exit_ok）
        _sa=; read -r _sa < $W/exit.ask 2>/dev/null; _sn=; read -r _sn _ < /proc/uptime 2>/dev/null; _sn=${_sn%%.*}
        case "$_sa$_sn" in ''|*[!0-9]*) ;; *) [ -n "$_sa" ] && [ $((_sn - _sa)) -le 20 ] && i2="要回 Kindle：请再长按一次同一个角。不用管它就继续启动" ;; esac
    fi
    ! type sp_info_tr >/dev/null 2>&1 || sp_info_tr
    return 0
}
sp_escape_hint() {
    se_l=$(vd_lang 2>/dev/null)
    for c in TL:左上角 TR:右上角 BL:左下角 BR:右下角; do
        eval "a=\${G_${c%%:*}:-none}"; [ "$c" = BL:左下角 ] && a=${G_BL:-kindle}
        case "$a" in kindle|return) ;; *) continue ;; esac
        case "$se_l:${c%%:*}" in
            en:TL) echo "To exit, hold the top-left corner for 2 s. " ;;
            en:TR) echo "To exit, hold the top-right corner for 2 s. " ;;
            en:BL) echo "To exit, hold the bottom-left corner for 2 s. " ;;
            en:BR) echo "To exit, hold the bottom-right corner for 2 s. " ;;
            ja:TL) echo "終了：画面左上を 2 秒長押し。" ;;
            ja:TR) echo "終了：画面右上を 2 秒長押し。" ;;
            ja:BL) echo "終了：画面左下を 2 秒長押し。" ;;
            ja:BR) echo "終了：画面右下を 2 秒長押し。" ;;
            *) echo "想退出：长按屏幕${c#*:} 2 秒回 Kindle。" ;;
        esac
        return
    done
    echo ""
}
sp_draw() { # pct 文字 [norefresh]
    sp_geom || return 0
    [ -f $W/splash.on ] || return 0
    pct=$1; [ "$pct" -gt 100 ] 2>/dev/null && pct=100
    old=$(cat $W/splash.cells 2>/dev/null || echo 0); cells=$((pct * VP_N / 100))
    if [ "$cells" -lt "$old" ] 2>/dev/null; then vp_bar_all $cells; else i=$old; while [ $i -lt $cells ]; do vp_cell $i 1; i=$((i + 1)); done; fi
    echo $cells > $W/splash.cells
    sp_info; sd_t=$(sp_stage "$2")
    new="$pct|$sd_t|$i1|$i2"
    if [ "$new" != "$(cat $W/splash.txt 2>/dev/null)" ]; then
        vp_t $SPTX $((SPY + $(vp_sc 42))) $SPTW $(vp_sc 80) $(vp_sc 52) "${VP_FTITLE:-$VP_FZB}" BLACK WHITE 0 "$sd_t"
        vp_t $SPPX $((SPY + $(vp_sc 34))) $SPPW $(vp_sc 90) $(vp_sc 62) "$VP_FEN" BLACK WHITE 1 "$pct%"
        vp_t $SPTX $SPI1 $G_BARW $(vp_sc 48) $(vp_sc 28) "$VP_FZB" BLACK WHITE 0 "$i1"
        vp_t $SPTX $SPI2 $G_BARW $(vp_sc 72) $(vp_sc 25) "$VP_FZR" BLACK WHITE 0 "$i2"
        printf '%s' "$new" > $W/splash.txt
    fi
    date +%s > $W/splash.last
    [ "${3:-}" = norefresh ] || vp_ref $SPM $SPY $SPW $SPH GL16
    return 0
}
# 每轮 boot_watch 调：离上次画超过 5 秒就只重画“已用时间”那两行（很小的一块局部刷新）
splash_tick() {
    [ -f $W/splash.on ] && [ -n "$FBINK" ] || return 0
    [ $W/exit.ask -nt $W/splash.last ] || [ $(( $(date +%s) - $(cat $W/splash.last 2>/dev/null || echo 0) )) -ge 5 ] || return 0
    sp_geom || return 0
    sp_info
    vp_t $SPTX $SPI1 $G_BARW $(vp_sc 48) $(vp_sc 30) "$VP_FZB" BLACK WHITE 0 "$i1"
    vp_t $SPTX $SPI2 $G_BARW $(vp_sc 70) $(vp_sc 26) "$VP_FZR" BLACK WHITE 0 "$i2"
    vp_ref $SPTX $SPI1 $G_BARW $((SPI2 + $(vp_sc 70) - SPI1)) GL16
    date +%s > $W/splash.last
    t_=$(cat $W/splash.txt 2>/dev/null); printf '%s' "${t_%|*|*}|$i1|$i2" > $W/splash.txt
}
