#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
# VeraDroid Mainline Unified Kindle Manager (BusyBox ash / POSIX sh compatible)
# Supports CLI flags, TTY interactive menu, and KUAL menu integration.
PATH=/usr/bin:/bin:/usr/sbin:/sbin:$PATH; export PATH
set -u

MANAGER_VER="1.1.0"
VD_TOP="${VD_TOP:-/mnt/base-us}"
VD_US="${VD_US:-/mnt/us}"
VD_DIR="${VD_DIR:-$VD_TOP/veradroid}"
VD_SYS="${VD_SYS:-$VD_TOP/system/veradroid}"
VD_WORK="${VD_WORK:-/dev/shm/veradroid}"
VD_MINI_DIR="${VD_MINI_DIR:-$VD_TOP/veradroid-mini}"
VD_MINI_SYS="${VD_MINI_SYS:-$VD_TOP/system/veradroid-mini}"
VD_SYS_IMG="${VD_SYS_IMG:-$VD_TOP/veradroid-sys.img}"
VD_SWAP_FILE="${VD_SWAP_FILE:-$VD_TOP/veradroid-swap}"
VD_REPORT="${VD_REPORT:-$VD_US/veradroid-diag-report.txt}"
VD_BASE="${VD_BASE:-https://veradroid.wenjin.jp}"
VD_MIRROR="${VD_MIRROR:-https://dl.wenjin.jp}"
VD_DIAG_URL="${VD_DIAG_URL:-https://veradroid.wenjin.jp/api/diag/upload}"
VD_DRY_RUN="${VD_DRY_RUN:-${DRY_RUN:-0}}"
VD_YES="${VD_YES:-0}"
VD_FORCE="${VD_FORCE:-0}"
VD_CLEAN_MINI="${VD_CLEAN_MINI:-0}"
VD_RESIZE_MB="${VD_RESIZE_MB:-0}"
VD_NO_EIPS="${VD_NO_EIPS:-0}"
VD_CURL="${VD_CURL:-curl}"

EIPS_ROW=2
CURL_OPTS="-4 --http1.1"

# ---- Network overrides (network.conf) ----
# 诊断上传只发匿名 ID：保留前 6 位（机型代码，用来认机型），其余换成加盐哈希。以前直接发完整序列号（2026-12-07 审计）
vd_diag_anon_id() {
    _va_r=$1
    case "$_va_r" in ''|unknown|mini-unknown) printf '%s\n' "$_va_r"; return 0 ;; esac
    [ "${#_va_r}" -le 8 ] && { printf '%s\n' "$_va_r"; return 0; }
    _va_h=$(printf 'veradroid-diag:%s' "$_va_r" | sha256sum 2>/dev/null | cut -c1-10)
    [ -n "$_va_h" ] || _va_h=$(printf 'veradroid-diag:%s' "$_va_r" | md5sum 2>/dev/null | cut -c1-10)
    [ -n "$_va_h" ] || _va_h=x
    printf '%s%s\n' "$(printf '%s' "$_va_r" | cut -c1-6)" "$_va_h"
}
load_network_conf() {
    _nc="$VD_DIR/network.conf"
    [ -f "$_nc" ] && [ ! -L "$_nc" ] || return 0
    while IFS='=' read -r _k _v || [ -n "$_k" ]; do
        _k=$(printf '%s' "$_k" | tr -d '\r' | sed 's/^[[:space:]]*//; s/[[:space:]]*$//')
        _v=$(printf '%s' "$_v" | tr -d '\r' | sed 's/^[[:space:]]*//; s/[[:space:]]*$//')
        case "$_k" in ''|'#'*) continue ;; esac
        _k=${_k#export }
        case "$_v" in \"*\") _v=${_v#\"}; _v=${_v%\"} ;; \'*\') _v=${_v#\'}; _v=${_v%\'} ;; esac
        case "$_v" in *[\;\|\&\$\`\(\)\<\>\\\"\'\ ]*) continue ;; esac
        case "$_k" in
            VD_PROXY)  [ -n "$_v" ] && CURL_OPTS="$CURL_OPTS -x $_v" ;;
            VD_IP)     [ -n "$_v" ] && CURL_OPTS="$CURL_OPTS --resolve veradroid.wenjin.jp:443:$_v --resolve veradroid.wenjin.jp:80:$_v" ;;
            VD_DNS)    [ -n "$_v" ] && CURL_OPTS="$CURL_OPTS --dns-servers $_v" ;;
            VD_MIRROR) [ -n "$_v" ] && VD_MIRROR="$_v" ;;
            VD_BASE)   case "$_v" in http://*|https://*) VD_BASE="$_v" ;; esac ;;
        esac
    done < "$_nc"
}
load_network_conf

# ---- E-ink + TTY UI helpers ----
# 2026-12-08：屏幕输出改用 FBInk + Kindle 自带中文字体（同 Mini 管理工具）。以前只用 eips：没有中文字形、中文全被删掉，
# 每行一个 eips 行号、写到第 34 行就一直压在最后一行。现在：按屏宽算字号的中文大字、写满一屏自动翻页、每个操作结束在底部给出
# 「完成 / 出错 + 下一步」。没有 FBInk 或中文字体时退回 eips（只显示英文部分）。在终端（SSH）里运行时不画屏幕。
UI_FB=; UI_FONT=; UI_W=0; UI_H=0; UI_PX=30; UI_LH=45; UI_M=40; UI_Y=0; UI_STARTED=0; UI_TITLE=
has_eips() {
    [ "$VD_NO_EIPS" != 1 ] && [ -x /usr/sbin/eips ]
}
ui_screen() { [ "$VD_NO_EIPS" != 1 ] && [ ! -t 1 ]; }
ui_init() {
    [ "$UI_STARTED" = 1 ] && return 0
    UI_STARTED=1
    ui_screen || return 0
    # /mnt/base-us、/mnt/us 在 Kindle 上是 noexec 挂载：[ -x ] 照样成立，真跑却是 Permission denied（模拟器实测）。
    # 先试原地跑，跑不起来就拷到 /var/tmp（tmpfs，可执行；同 xjb 的做法）再试。
    for _c in "$VD_DIR/bin/fbink" /var/local/kmc/bin/fbink /var/local/kmc/kindlehf/bin/fbink /var/local/kmc/kindlepw2/bin/fbink /mnt/us/libkh/bin/fbink /mnt/us/koreader/fbink "$(command -v fbink 2>/dev/null || true)"; do
        [ -n "$_c" ] && [ -f "$_c" ] || continue
        if "$_c" -e >/dev/null 2>&1; then UI_FB=$_c; break; fi
        cp -f "$_c" /var/tmp/vd-mgr-fbink 2>/dev/null && chmod 755 /var/tmp/vd-mgr-fbink 2>/dev/null \
            && /var/tmp/vd-mgr-fbink -e >/dev/null 2>&1 && { UI_FB=/var/tmp/vd-mgr-fbink; break; }
    done
    for _f in /usr/java/lib/fonts/STHeitiMedium.ttf /usr/java/lib/fonts/STSongMedium.ttf /usr/java/lib/fonts/MYingHeiSMedium.ttf /usr/java/lib/fonts/MHeiM18030_E.ttf /usr/java/lib/fonts/MYingHei_18030_C-Medium.ttf; do
        [ -f "$_f" ] && { UI_FONT=$_f; break; }
    done
    if [ -n "$UI_FB" ] && [ -n "$UI_FONT" ]; then
        _st=$("$UI_FB" -e 2>/dev/null | tr ',;' '\n\n')
        UI_W=$(printf '%s\n' "$_st" | sed -n 's/.*viewWidth=\([0-9]*\).*/\1/p' | head -1)
        UI_H=$(printf '%s\n' "$_st" | sed -n 's/.*viewHeight=\([0-9]*\).*/\1/p' | head -1)
        case "$UI_W:$UI_H" in [0-9]*:[0-9]*) ;; *) UI_W=1072; UI_H=1448 ;; esac
        UI_PX=$((UI_W / 34)); [ "$UI_PX" -lt 24 ] && UI_PX=24; [ "$UI_PX" -gt 52 ] && UI_PX=52
        UI_LH=$((UI_PX * 3 / 2)); UI_M=$((UI_W / 28))
        sleep 1   # KUAL 关掉菜单、Kindle 重画主页要一点时间：先等它画完，否则会盖掉我们的字
    else
        UI_FB=
    fi
}
# ---- 屏幕文字的语言（docs/i18n.md）：画到屏幕上的字（ui_draw / eips）按中文原文查 mgr_tab 换成英文 / 日文；终端输出照旧中文
# 语言：环境变量 VD_LANG > settings.conf 的 VD_LANG > 宿主写的副本 veradroid/state/lang > Kindle 自己的语言；都没有 = 中文。查表和安装器的 vp_tr 是同一套
mgr_lang() {
    vl_=${VD_LANG:-}
    [ -n "$vl_" ] || vl_=$(sed -n 's/^VD_LANG=//p' "$VD_SYS/settings.conf" 2>/dev/null | tail -1)
    [ -n "$vl_" ] || vl_=$(head -c 8 "$VD_DIR/state/lang" 2>/dev/null)
    vl_=$(printf '%s' "$vl_" | tr -d ' \t\r\n')
    case "$vl_" in en|ja|zh) echo "$vl_"; return 0 ;; esac
    vk_=$(sed -n 's/^[A-Z_]*LANG=//p;s/^LC_ALL=//p' "${VD_KLOCALE:-/var/local/system/locale}" 2>/dev/null | head -1 | tr -d ' "\r')
    case "$vk_" in ja*) echo ja ;; zh*|'') echo zh ;; [a-z][a-z]*) echo en ;; *) echo zh ;; esac
}
mgr_tr() {
    [ -n "${MGR_LANG:-}" ] || MGR_LANG=$(mgr_lang)
    if [ "$MGR_LANG" = zh ]; then printf '%s' "$1"; return 0; fi
    case "$1" in *[!\ -~]*) ;; *) printf '%s' "$1"; return 0 ;; esac
    { mgr_tab; printf '\001\n%s' "$1"; } | awk -v L="$MGR_LANG" '
        function tr1(s,    i, k, v, n, f, p, pos, ok, vals, j, out, rest, q, a, b) {
            if (s in X) return X[s]
            for (i = 1; i <= np; i++) {
                k = PK[i]; n = split(k, f, /\{[0-9]\}/)
                # 句式以变量开头时 f[1] 是空串：BusyBox awk 的 index(s, "") 返回 0（mawk、macOS 的 awk 返回 1），不加这个判断
                # Kindle 上所有 “{0} …” 句式都匹配不上，英文 / 日文界面里 “解压安装包 · 完成”“x / y MB · 已用 1:26” 一直是中文
                if (f[1] != "" && index(s, f[1]) != 1) continue
                pos = length(f[1]) + 1; ok = 1
                for (j = 2; j <= n; j++) {
                    rest = substr(s, pos)
                    if (j == n) { if (f[j] == "") { vals[j - 1] = rest; pos = length(s) + 1; break }
                                  if (length(rest) <= length(f[j]) || substr(rest, length(rest) - length(f[j]) + 1) != f[j]) { ok = 0; break }
                                  vals[j - 1] = substr(rest, 1, length(rest) - length(f[j])); pos = length(s) + 1; break }
                    q = index(rest, f[j]); if (q <= 1) { ok = 0; break }
                    vals[j - 1] = substr(rest, 1, q - 1); pos += q - 1 + length(f[j])
                }
                if (!ok) continue
                out = PV[i]; j = 0
                while (match(out, /\{[0-9]\}/)) { v = substr(out, RSTART + 1, 1) + 1; a = substr(out, 1, RSTART - 1); b = substr(out, RSTART + RLENGTH); out = a tr1(vals[v]) b }
                return out
            }
            return s
        }
        BEGIN { FS = "\t" }
        !body && $0 == "\001" { body = 1; next }
        !body { if ($0 ~ /^#/ || NF < 2) next; v = (L == "ja" && NF >= 3 && $3 != "") ? $3 : $2
                if ($1 ~ /\{[0-9]\}/) { np++; PK[np] = $1; PV[np] = v } else X[$1] = v; next }
        { lines[++nl] = $0 }
        END { for (i = 1; i <= nl; i++) { printf "%s", tr1(lines[i]); if (i < nl) printf "\n" } }'
}
# 译文表：中文原文<TAB>English<TAB>日本語（{0} {1} 是变量，具体的句式放在笼统的前面）
mgr_tab() {
    cat <<'MGR_TAB_END'
# BEGIN mgr_tab
# == 标题（ui_banner / ui_finish 补画；终端菜单编号已去掉） ==
VeraDroid 完整版管理工具	VeraDroid Manager	VeraDroid 管理ツール
安装 VeraDroid 完整版（保留用户数据）	Install VeraDroid (keep data)	VeraDroid のインストール（データ保持）
完整重装 VeraDroid（清空旧镜像）	Clean reinstall VeraDroid	VeraDroid のクリーン再インストール
检查在线更新（只读）	Check for updates (read-only)	アップデートの確認（読み取りのみ）
在线更新 VeraDroid（保留设置）	Update VeraDroid (keep settings)	VeraDroid のアップデート（設定保持）
卸载 VeraDroid 完整版	Uninstall VeraDroid	VeraDroid のアンインストール
深度系统诊断	System diagnosis	システム詳細診断
隐私安全诊断日志上传	Upload diagnostic log (privacy-safe)	診断ログのアップロード（個人情報なし）
一键修复与性能优化	Quick fix and tuning	ワンタップ修復と最適化
启动 VeraDroid	Start VeraDroid	VeraDroid の起動
停止 VeraDroid（回到 Kindle）	Stop VeraDroid (back to Kindle)	VeraDroid の停止（Kindle に戻る）
回到上一版	Back to previous version	前のバージョンに戻す
当前状态 / Status	Status	現在の状態
主菜单 — 请选择操作	Main menu: choose an action	メインメニュー：操作を選択
{0}（续）	{0} (cont.)	{0}（続き）
# eips 退回路径（没有 fbink）：ui_banner 用 ui_line 画，带两个空格和编号
  VeraDroid Manager v{0} / 完整版管理工具	  VeraDroid Manager v{0}	  VeraDroid 管理ツール v{0}
  1. 安装 VeraDroid 完整版（保留用户数据）	  1. Install VeraDroid (keep data)	  1. VeraDroid のインストール（データ保持）
  2. 完整重装 VeraDroid（清空旧镜像）	  2. Clean reinstall VeraDroid	  2. VeraDroid のクリーン再インストール
  3. 检查在线更新（只读）	  3. Check for updates (read-only)	  3. アップデートの確認（読み取りのみ）
  4. 在线更新 VeraDroid（保留设置）	  4. Update VeraDroid (keep settings)	  4. VeraDroid のアップデート（設定保持）
  5. 卸载 VeraDroid 完整版	  5. Uninstall VeraDroid	  5. VeraDroid のアンインストール
  6. 深度系统诊断	  6. System diagnosis	  6. システム詳細診断
  7. 隐私安全诊断日志上传	  7. Upload diagnostic log (privacy-safe)	  7. 診断ログのアップロード（個人情報なし）
  8. 一键修复与性能优化	  8. Quick fix and tuning	  8. ワンタップ修復と最適化
# == 结束提示（ui_finish） ==
【等待确认】10 秒后、2 分钟内再点一次同一项	[Waiting] Tap the same item again after 10 s, within 2 min	【確認待ち】10 秒後〜2 分以内に同じ項目をもう一度タップ
【完成】按主页键返回 Kindle	[Done] Press Home to return to Kindle	【完了】ホームボタンで Kindle に戻ります
【出错】错误码 {0}：请在 KUAL 里点「上传诊断日志」，把编号发给我们	[Error] Code {0}: in KUAL tap "Upload diagnostic log" and send us the ID	【エラー】コード {0}：KUAL で「Upload diagnostic log」をタップし、番号をお知らせください
# == 确认（confirm_twice） ==
已取消，什么都没改	Cancelled, nothing changed	キャンセルしました。何も変更していません
【需要确认】10 秒后、2 分钟内在 KUAL 里再点一次同一项才会执行	[Confirm] Tap the same item in KUAL again after 10 s, within 2 min, to proceed	【確認】10 秒後〜2 分以内に KUAL で同じ項目をもう一度タップすると実行します
不想做：什么都不用点，2 分钟后自动作废	To cancel, do nothing; it expires in 2 min	やめる場合は何もしないでください。2 分後に自動で無効になります
完整重装会删掉 Android 系统盘里的应用和数据（Kindle 的书不动），再重新下载安装	Clean reinstall deletes the apps and data on the Android system disk (Kindle books are untouched), then downloads and installs again	クリーン再インストールは Android システムディスクのアプリとデータを削除し（Kindle の本はそのまま）、再ダウンロードしてインストールします
卸载完整版：Android 里的书和账号会留在 veradroid/backup，Kindle 的书不动	Uninstall: books and accounts in Android are kept in veradroid/backup; Kindle books are untouched	アンインストール：Android 内の本とアカウントは veradroid/backup に残り、Kindle の本はそのままです
彻底卸载：连同保留的书、微信读书下载、账号、字体、屏保和日志一起删掉，删了找不回来（Kindle 自己的书不动）	Uninstall everything: kept books, WeChat Read downloads, accounts, fonts, screensavers and logs are deleted for good (Kindle's own books are untouched)	完全アンインストール：保存した本、微信読書のダウンロード、アカウント、フォント、スクリーンセーバー、ログもすべて削除され、元に戻せません（Kindle 自体の本はそのまま）
回到 {0}：书和应用数据不动，之后自动更新只提醒、不自动装	Go back to {0}: books and app data stay; auto-update will only notify, not install	{0} に戻します：本とアプリのデータはそのままです。以後の自動アップデートは通知のみで、自動インストールしません
# == 通用 / 停止容器 / 清理 ==
[INFO] 停止运行中的 VeraDroid 容器...	[INFO] Stopping the running VeraDroid container...	[INFO] 実行中の VeraDroid コンテナを停止しています...
[DRY-RUN] 将释放嵌套 loop 设备、swap 与挂载点	[DRY-RUN] Would release nested loop devices, swap and mount points	[DRY-RUN] ネストした loop デバイス、swap、マウントポイントを解放する予定
[ERR] Mini 系统盘还挂着，未删除（请先在 Mini 里返回 Kindle）	[ERR] Mini system disk is still mounted, not deleted (go back to Kindle from Mini first)	[ERR] Mini のシステムディスクがマウント中のため削除していません（先に Mini で Kindle に戻ってください）
[DRY-RUN] 将恢复 preventScreenSaver=0、Wi-Fi 与 Kindle framework	[DRY-RUN] Would restore preventScreenSaver=0, Wi-Fi and the Kindle framework	[DRY-RUN] preventScreenSaver=0、Wi-Fi、Kindle framework を復元する予定
# == 安装器（run_installer） ==
正在下载安装器 {0}（先试国内镜像）...	Downloading installer {0} (trying the China mirror first)...	インストーラ {0} をダウンロード中（まず中国国内ミラーを試行）...
[ERR] 下载安装器失败：请确认 Kindle 已连上 Wi-Fi 再试一次	[ERR] Installer download failed: make sure the Kindle is on Wi-Fi and try again	[ERR] インストーラのダウンロードに失敗しました：Kindle が Wi-Fi に接続されているか確認して、もう一度お試しください
      网络不好时可以用电脑助手，或把官网的离线整包放进 documents 后在 KUAL → VeraDroid 里点「离线安装」	      On a poor network, use the PC helper, or copy the offline package from the website into documents and tap KUAL -> VeraDroid -> "Offline Install"	      ネットワークが不安定なら PC ツールを使うか、公式サイトのオフラインパッケージを documents に入れて KUAL → VeraDroid の「Offline Install」をタップしてください
[ERR] 安装器下载不完整（语法检查没过）：请再试一次	[ERR] Installer download incomplete (syntax check failed): try again	[ERR] インストーラのダウンロードが不完全です（構文チェック失敗）：もう一度お試しください
开始安装（日志：{0}）...	Installing (log: {0})...	インストール開始（ログ：{0}）...
[ERR] 安装器退出码 {0}	[ERR] Installer exit code {0}	[ERR] インストーラの終了コード {0}
      最后一条日志：{0}	      Last log line: {0}	      最後のログ：{0}
      装了一半没关系：已有的书和设置都还在。可以再点一次，或点「上传诊断日志」把编号发给我们	      A half-done install is fine: your books and settings are still there. Tap again, or tap "Upload diagnostic log" and send us the ID	      途中で止まっても大丈夫です。本と設定は残っています。もう一度タップするか、「Upload diagnostic log」で番号をお知らせください
# == 安装（cmd_install） ==
机型: {0} | 架构家族: {1} | 内核: {2}	Model: {0} | Family: {1} | Kernel: {2}	機種: {0} | ファミリー: {1} | カーネル: {2}
固件: {0}	Firmware: {0}	ファームウェア: {0}
[提示] 老机型第一次安装要先看风险说明并确认：	[Note] First install on an older model needs you to read and accept the risk notice:	[注意] 旧機種の初回インストールは、先にリスク説明を読んで確認する必要があります：
       请从官网「老机型安装」页下载 VeraDroid-Legacy.sh 放进 documents，在书库里点它（按提示点两次）	       Download VeraDroid-Legacy.sh from the "Install on older models" page on the website into documents, then tap it in the Library (tap twice as prompted)	       公式サイトの「旧機種へのインストール」ページから VeraDroid-Legacy.sh を documents に入れ、ライブラリでタップしてください（案内に従い 2 回）
[OK] 检测到原生 /dev/binder	[OK] Native /dev/binder found	[OK] ネイティブの /dev/binder を検出
[OK] 检测到内核模块目录 kmod/{0}	[OK] Kernel module directory kmod/{0} found	[OK] カーネルモジュールディレクトリ kmod/{0} を検出
[提示] 未检测到 /dev/binder（安装器会自动下载匹配这台的 binder 模块）	[Note] No /dev/binder (the installer will download a matching binder module)	[注意] /dev/binder がありません（インストーラが対応する binder モジュールを自動でダウンロードします）
可用空间 ({0}): {1} MB	Free space ({0}): {1} MB	空き容量 ({0}): {1} MB
[ERR] 空间不足（需要至少 600 MB，当前 {0} MB）	[ERR] Not enough space (need at least 600 MB, have {0} MB)	[ERR] 容量不足（600 MB 以上必要、現在 {0} MB）
      先用 USB 把不看的书挪到电脑，或在 KUAL → VeraDroid 里点「清理残留空间」，再来安装	      Move unread books to a computer over USB, or tap KUAL -> VeraDroid -> "Reclaim Space", then install	      USB で読まない本をパソコンに移すか、KUAL → VeraDroid の「Reclaim Space」をタップしてからインストールしてください
[提示] 这台还装了 VeraDroid Mini（{0}），两个可以共存，但会多占一份空间	[Note] VeraDroid Mini is also installed ({0}). Both can coexist but use extra space	[注意] VeraDroid Mini もインストールされています（{0}）。共存できますが、その分容量を使います
[OK] 已经装过：这次会保留书、账号和设置	[OK] Already installed: books, accounts and settings will be kept	[OK] インストール済み：本、アカウント、設定は保持されます
[DRY-RUN] 将下载并执行 {0}（保留用户 data.img 与 settings.conf）	[DRY-RUN] Would download and run {0} (keeping data.img and settings.conf)	[DRY-RUN] {0} をダウンロードして実行する予定（data.img と settings.conf は保持）
# == 完整重装 ==
[INFO] 清理共存的 VeraDroid Mini 残留...	[INFO] Removing leftovers of the coexisting VeraDroid Mini...	[INFO] 共存している VeraDroid Mini の残りを削除しています...
[提示] 这台 Kindle 也装了 Mini，这次没有动它（终端里加 --clean-mini 才会一并清理）	[Note] Mini is also installed and was left alone (add --clean-mini in a terminal to remove it too)	[注意] Mini もインストールされていますが、今回は触れていません（ターミナルで --clean-mini を付けると一緒に削除します）
[DRY-RUN] 将清理 {0}、{1}、{2} 及旧程序目录后执行全新安装	[DRY-RUN] Would remove {0}, {1}, {2} and the old program directory, then install fresh	[DRY-RUN] {0}、{1}、{2} と旧プログラムディレクトリを削除し、新規インストールする予定
[INFO] 清理旧系统镜像与状态...	[INFO] Removing the old system image and state...	[INFO] 古いシステムイメージと状態を削除しています...
# == 检查更新 / 在线更新 ==
架构家族: {0} | 本地版本: {1} | 通道: {2}	Family: {0} | Installed: {1} | Channel: {2}	ファミリー: {0} | 現在: {1} | チャネル: {2}
[ERR] 无法获取在线版本清单 ({0})：请确认 Kindle 已连上 Wi-Fi，再试一次	[ERR] Can't get the online version list ({0}): make sure the Kindle is on Wi-Fi and try again	[ERR] オンラインのバージョン一覧 ({0}) を取得できません：Kindle が Wi-Fi に接続されているか確認して、もう一度お試しください
在线版本: {0}	Online version: {0}	オンライン版: {0}
[未安装] 这台还没装完整版：在 KUAL 里点「高级 → 安装 VeraDroid」	[Not installed] VeraDroid isn't installed yet: in KUAL tap "Advanced -> Install VeraDroid"	[未インストール] VeraDroid はまだインストールされていません：KUAL で「Advanced → Install VeraDroid」をタップしてください
[OK] 当前已是最新版本 ({0})	[OK] Already up to date ({0})	[OK] 最新バージョンです ({0})
[有新版本] {0} -> {1}：在 KUAL 里点「在线更新」即可升级（保留书和设置）	[Update available] {0} -> {1}: in KUAL tap "Update online" (books and settings are kept)	[新バージョンあり] {0} → {1}：KUAL で「Update online」をタップしてください（本と設定は保持）
[OK] 本机版本 ({0}) 比在线的 ({1}) 还新，不需要更新	[OK] Installed version ({0}) is newer than online ({1}), no update needed	[OK] この端末のバージョン ({0}) はオンライン ({1}) より新しいので、更新は不要です
--- 最近更新摘要 ---	--- Recent changes ---	--- 最近の更新 ---
[ERR] 版本清单格式异常：过一会儿再试	[ERR] The version list looks broken: try again later	[ERR] バージョン一覧の形式が正しくありません：しばらくしてからお試しください
本地版本: {0} -> 在线版本: {1}	Installed: {0} -> Online: {1}	現在: {0} → オンライン: {1}
[已是最新] 不需要更新（要重装同一版本：终端里加 --force）	[Up to date] No update needed (to reinstall the same version, add --force in a terminal)	[最新] 更新は不要です（同じバージョンを再インストールするにはターミナルで --force）
[DRY-RUN] 将下载并执行 {0}，保留书和设置升级到 {1}，装完不自动进入 Android	[DRY-RUN] Would download and run {0} to update to {1}, keeping books and settings, without opening Android after	[DRY-RUN] {0} をダウンロードして実行し、本と設定を保持したまま {1} に更新する予定（完了後に Android は開きません）
[OK] 更新完成：{0}。点书库里的「VeraDroid 启动」进入新版本	[OK] Updated to {0}. Tap "VeraDroid 启动" (Launch) in the Library to open it	[OK] {0} に更新しました。ライブラリの「VeraDroid 启动」（起動）をタップすると新バージョンが開きます
[WARN] 安装器结束了，但版本还是 {0}（期望 {1}）：请点「上传诊断日志」把编号发给我们	[WARN] The installer finished but the version is still {0} (expected {1}): tap "Upload diagnostic log" and send us the ID	[WARN] インストーラは終了しましたが、バージョンが {0} のままです（期待値 {1}）：「Upload diagnostic log」をタップして番号をお知らせください
新版本有问题时：KUAL → VeraDroid → 「回到上一版（点两次）」	If the new version has problems: KUAL -> VeraDroid -> "Back to Previous Version (tap twice)"	新バージョンに問題があるとき：KUAL → VeraDroid → 「Back to Previous Version (tap twice)」
# == 卸载 / 彻底卸载 ==
[DRY-RUN] 将删除以下路径：	[DRY-RUN] Would delete these paths:	[DRY-RUN] 次のパスを削除する予定：
[DRY-RUN] 卸载预演完成（未修改任何文件）	[DRY-RUN] Uninstall rehearsal done (no files changed)	[DRY-RUN] アンインストールのリハーサル完了（ファイルは変更していません）
[ERR] 卸载没有做完（卸载器退出码 {0}，原因见 veradroid/logs/uninstall.log）：请重启 Kindle 后再点一次「卸载」	[ERR] Uninstall didn't finish (exit code {0}, see veradroid/logs/uninstall.log): restart the Kindle and tap "Uninstall" again	[ERR] アンインストールが完了しませんでした（終了コード {0}、原因は veradroid/logs/uninstall.log）：Kindle を再起動して「Uninstall」をもう一度タップしてください
      还不行就点「上传诊断日志」把编号发给我们	      If it still fails, tap "Upload diagnostic log" and send us the ID	      それでもだめなら「Upload diagnostic log」をタップして番号をお知らせください
[WARN] 系统已删除，但 {0} 留着：空间不够把书拷出来时书和账号就在里面，或者它还被占用	[WARN] System removed, but {0} remains: it holds books and accounts when there wasn't space to copy them out, or it's still in use	[WARN] システムは削除しましたが {0} が残っています：容量不足で本を取り出せなかった場合は本とアカウントが中にあるか、まだ使用中です
       重新安装会接着用它；不要了就重启 Kindle 后点「彻底卸载」	       Reinstalling will reuse it; if you don't need it, restart the Kindle and tap "Uninstall everything"	       再インストール時はこれを使います。不要なら Kindle を再起動して「Uninstall everything」をタップしてください
[WARN] 没有找到 {0}，按旧方式删除（Android 里的书不会保留）	[WARN] {0} not found, removing the old way (books in Android won't be kept)	[WARN] {0} が見つからないため旧方式で削除します（Android 内の本は保持されません）
[WARN] {0} 没有删（里面可能有书和账号）；不要了请点「彻底卸载」	[WARN] {0} was not deleted (it may hold books and accounts); if you don't need it, tap "Uninstall everything"	[WARN] {0} は削除していません（本とアカウントが入っている可能性があります）。不要なら「Uninstall everything」をタップしてください
[OK] VeraDroid 完整版已完全卸载，Kindle 原系统状态已恢复	[OK] VeraDroid is uninstalled and the Kindle is back to its original state	[OK] VeraDroid をアンインストールし、Kindle を元の状態に戻しました
[DRY-RUN] 还会删除：{0} 整个目录、{1}	[DRY-RUN] Would also delete: the whole {0} directory, {1}	[DRY-RUN] さらに削除する予定：{0} ディレクトリ全体、{1}
[WARN] {0} 还被占用着，现在删不能放出空间：请重启 Kindle 后再点一次「彻底卸载」	[WARN] {0} is still in use, so deleting it won't free space now: restart the Kindle and tap "Uninstall everything" again	[WARN] {0} はまだ使用中のため、今削除しても容量は空きません：Kindle を再起動して「Uninstall everything」をもう一度タップしてください
[WARN] {0} 删不掉：请重启 Kindle 后再点一次「彻底卸载」	[WARN] Can't delete {0}: restart the Kindle and tap "Uninstall everything" again	[WARN] {0} を削除できません：Kindle を再起動して「Uninstall everything」をもう一度タップしてください
[INFO] {0} 已删除，它还被占用着，空间要重启 Kindle 后才会放出来	[INFO] {0} deleted, but it's still in use; the space is freed after a Kindle restart	[INFO] {0} を削除しましたが使用中のため、容量は Kindle の再起動後に空きます
[WARN] 目录 {0} 不像 VeraDroid 的目录，没有删	[WARN] {0} doesn't look like a VeraDroid directory, not deleted	[WARN] {0} は VeraDroid のディレクトリに見えないため削除していません
[OK] 保留的书、账号、字体、屏保和日志也一起删掉了，下次安装就是全新的	[OK] Kept books, accounts, fonts, screensavers and logs are deleted too; the next install starts fresh	[OK] 保存していた本、アカウント、フォント、スクリーンセーバー、ログも削除しました。次回は新規インストールになります
# == 诊断 / 上传 ==
诊断完成！报告已写入: {0}	Diagnosis done. Report saved to: {0}	診断完了。レポートの保存先: {0}
汇总: [绿 OK={0}] [黄 WARN={1}] [红 ERR={2}]	Summary: [OK={0}] [WARN={1}] [ERR={2}]	集計: [OK={0}] [WARN={1}] [ERR={2}]
有红灯项：可以在 KUAL 里点「一键修复」，或点「上传诊断日志」把编号发给我们	Errors found: in KUAL tap "Quick fix", or tap "Upload diagnostic log" and send us the ID	エラー項目があります：KUAL で「Quick fix」をタップするか、「Upload diagnostic log」で番号をお知らせください
[ERR] 打包诊断归档失败	[ERR] Failed to pack the diagnostic archive	[ERR] 診断アーカイブの作成に失敗しました
已打包隐私安全归档 ({0} B，不含电子书/Wi-Fi密码/账号Cookie)	Packed privacy-safe archive ({0} B, no books, Wi-Fi passwords or account cookies)	個人情報を含まないアーカイブを作成しました ({0} B、本・Wi-Fi パスワード・アカウント Cookie なし)
[DRY-RUN] 将上传 {0} ({1} B) 至 {2}	[DRY-RUN] Would upload {0} ({1} B) to {2}	[DRY-RUN] {0} ({1} B) を {2} にアップロードする予定
[OK] 上传成功！诊断编号: {0}	[OK] Uploaded. Diagnostic ID: {0}	[OK] アップロード完了。診断番号: {0}
请将此编号发给开发者用于精准排查。	Send this ID to the developers so they can look into it.	この番号を開発者に送ってください。調査に使います。
[ERR] 上传失败: {0}	[ERR] Upload failed: {0}	[ERR] アップロード失敗: {0}
      先确认 Wi-Fi 连着再点一次；还不行：用 USB 把 Kindle 根目录的 veradroid-diag-report.txt 发给我们	      Check Wi-Fi and tap again; if it still fails, copy veradroid-diag-report.txt from the Kindle root over USB and send it to us	      Wi-Fi を確認してもう一度タップしてください。だめなら USB で Kindle 直下の veradroid-diag-report.txt を送ってください
# == 一键修复 ==
[FIX] 修复目录权限: {0} -> {1}	[FIX] Fixed directory permissions: {0} -> {1}	[FIX] ディレクトリ権限を修復: {0} -> {1}
[FIX] 清理残留安装临时目录: {0}	[FIX] Removed leftover install temp directory: {0}	[FIX] インストールの一時ディレクトリを削除: {0}
[FIX] 清理临时缓存: {0}	[FIX] Cleared temp cache: {0}	[FIX] 一時キャッシュを削除: {0}
[FIX] 清除卡住的 Wi-Fi 状态标记: {0}	[FIX] Cleared stuck Wi-Fi state flag: {0}	[FIX] 残っていた Wi-Fi 状態フラグを削除: {0}
[OK] 已重置 preventScreenSaver=0	[OK] Reset preventScreenSaver=0	[OK] preventScreenSaver=0 にリセット
[DRY-RUN] 确保只读共享字体目录 {0}	[DRY-RUN] Would ensure read-only shared font directory {0}	[DRY-RUN] 読み取り専用の共有フォントディレクトリ {0} を確認する予定
[FIX] 已挂载共享 Kindle 字体 -> {0}	[FIX] Mounted shared Kindle fonts -> {0}	[FIX] Kindle フォントを共有マウント -> {0}
[DRY-RUN] 将检查缺失 base.odex 的商店应用并调用 aot_fetch_pkg	[DRY-RUN] Would check store apps missing base.odex and run aot_fetch_pkg	[DRY-RUN] base.odex のないストアアプリを確認して aot_fetch_pkg を実行する予定
[FIX] 已获取云端离线 AOT: {0}	[FIX] Fetched prebuilt AOT from the cloud: {0}	[FIX] クラウドからビルド済み AOT を取得: {0}
[DRY-RUN] 将清理共存的 VeraDroid Mini	[DRY-RUN] Would remove the coexisting VeraDroid Mini	[DRY-RUN] 共存している VeraDroid Mini を削除する予定
[FIX] 已清理共存的 VeraDroid Mini	[FIX] Removed the coexisting VeraDroid Mini	[FIX] 共存していた VeraDroid Mini を削除
[DRY-RUN] 将安全扩容 {0} 至 {1} MB (e2fsck + resize2fs)	[DRY-RUN] Would safely grow {0} to {1} MB (e2fsck + resize2fs)	[DRY-RUN] {0} を {1} MB に安全に拡張する予定 (e2fsck + resize2fs)
[FIX] data.img 已扩容至 {0} MB	[FIX] Grew data.img to {0} MB	[FIX] data.img を {0} MB に拡張
[ERR] resize2fs 扩容失败	[ERR] resize2fs failed	[ERR] resize2fs による拡張に失敗
[WARN] 系统缺少 e2fsck/resize2fs，跳过 data.img 扩容	[WARN] e2fsck/resize2fs missing, skipped growing data.img	[WARN] e2fsck/resize2fs がないため data.img の拡張をスキップ
[OK] 一键修复与优化完成（处理项: {0}）	[OK] Quick fix done (items fixed: {0})	[OK] 修復と最適化が完了しました（処理数: {0}）
# == 启动 / 停止 / 回到上一版 ==
[未安装] 这台还没装完整版：在 KUAL 里点「高级 → 安装 VeraDroid」	[Not installed] VeraDroid isn't installed yet: in KUAL tap "Advanced -> Install VeraDroid"	[未インストール] VeraDroid はまだインストールされていません：KUAL で「Advanced → Install VeraDroid」をタップしてください
[DRY-RUN] 将启动 {0}	[DRY-RUN] Would start {0}	[DRY-RUN] {0} を起動する予定
正在启动 Android（冷启动约 20~60 秒，回到后台过的几秒就好）...	Starting Android (cold start 20-60 s, a few seconds if it was in the background)...	Android を起動しています（コールドスタートは約 20〜60 秒、バックグラウンドからなら数秒）...
[OK] Android 没有在运行，不用停	[OK] Android isn't running, nothing to stop	[OK] Android は実行されていないため、停止不要です
[DRY-RUN] 将运行 {0}	[DRY-RUN] Would run {0}	[DRY-RUN] {0} を実行する予定
[ERR] Android 还在运行：过半分钟再点一次；还不行就重启 Kindle	[ERR] Android is still running: tap again in 30 s; if that fails, restart the Kindle	[ERR] Android がまだ実行中です：30 秒後にもう一度タップし、だめなら Kindle を再起動してください
正在停止 Android，回到 Kindle（一般 10~40 秒）...	Stopping Android and returning to Kindle (usually 10-40 s)...	Android を停止して Kindle に戻っています（通常 10〜40 秒）...
[WARN] 停止还没做完（已等 {0} 秒），它会在后台接着做；过一两分钟点「查看当前状态」确认，一直不好就重启 Kindle	[WARN] Stopping isn't finished yet (waited {0} s); it keeps going in the background. Tap "Status" in a minute or two to check; if it never finishes, restart the Kindle	[WARN] 停止はまだ終わっていません（{0} 秒待ちました）。バックグラウンドで続けます。1〜2 分後に「Status」をタップして確認し、ずっと終わらない場合は Kindle を再起動してください
[ERR] Android 还在运行：过半分钟再点一次；还不行就重启 Kindle（经过记在 /tmp/veradroid-stop.log）	[ERR] Android is still running: tap again in 30 s; if that fails, restart the Kindle (details in /tmp/veradroid-stop.log)	[ERR] Android がまだ実行中です：30 秒後にもう一度タップし、だめなら Kindle を再起動してください（経過は /tmp/veradroid-stop.log に記録）
[OK] 已停止，长时间不用时这样最省电。要用时点书库里的「VeraDroid 启动」	[OK] Stopped. This saves the most power when idle. To use it, tap "VeraDroid 启动" (Launch) in the Library	[OK] 停止しました。長く使わないときは最も省電力です。使うときはライブラリの「VeraDroid 启动」（起動）をタップしてください
没有可以回去的上一版：更新后只保留一天，KT5 / KT6 / PW5（系统盘是镜像的机型）不保留	No previous version to go back to: it's kept for one day after an update, and not at all on KT5 / KT6 / PW5 (image-based system disk)	戻れる前のバージョンがありません：更新後 1 日だけ保持され、KT5 / KT6 / PW5（イメージ方式のシステムディスク）では保持されません
要装旧版本：在官网下载旧版离线整包，放进 documents 后用 KUAL → VeraDroid → 「离线安装」	For an older version: download its offline package from the website, put it in documents, then KUAL -> VeraDroid -> "Offline Install"	旧バージョンを入れるには：公式サイトから旧版のオフラインパッケージを documents に入れ、KUAL → VeraDroid → 「Offline Install」
现在：{0}  →  上一版：{1}	Now: {0} -> Previous: {1}	現在：{0}  →  前のバージョン：{1}
[ERR] 正在安装 / 更新：等它做完再来	[ERR] An install or update is running: wait for it to finish	[ERR] インストール / 更新の実行中です：終わるまでお待ちください
[DRY-RUN] 将写 rollback.request={0} 并重启 Android	[DRY-RUN] Would write rollback.request={0} and restart Android	[DRY-RUN] rollback.request={0} を書き込み Android を再起動する予定
正在换回 {0} 并重新启动 Android...	Switching back to {0} and restarting Android...	{0} に戻して Android を再起動しています...
# == 状态（cmd_status） ==
机型 Model：{0}	Model: {0}	機種: {0}
版本 Version：{0}	Version: {0}	バージョン: {0}
not installed / 未安装	not installed	未インストール
固件 Firmware：{0}	Firmware: {0}	ファームウェア: {0}
安卓 Android：{0}	Android: {0}	Android: {0}
未运行 stopped	stopped	停止中
运行中 running	running	実行中
在后台（已冻结） frozen	in background (frozen)	バックグラウンド（凍結中）
剩余空间 Free：{0} MB	Free space: {0} MB	空き容量: {0} MB
更新通道 Channel：{0}；自动更新：{1}	Channel: {0}; Auto-update: {1}	チャネル: {0}、自動アップデート: {1}
Mini：同时装了 Mini（also installed）	Mini: also installed	Mini: インストール済み
Mini：未安装（no）	Mini: not installed	Mini: 未インストール
下一步：KUAL → VeraDroid 完整版管理 → 高级 → 安装	Next: KUAL -> VeraDroid Manager -> Advanced -> Install VeraDroid	次へ：KUAL → VeraDroid Manager → Advanced → Install VeraDroid
[提示] 空间不多了：更新可能装不下，先挪走一些书或点「清理残留空间」	[Note] Low on space: an update may not fit. Move some books off or tap "Reclaim Space"	[注意] 空き容量が少なく、更新が入らない可能性があります。本を移すか「Reclaim Space」をタップしてください
要安装、更新、修复、上传日志或卸载：	To install, update, repair, upload logs or uninstall:	インストール・更新・修復・ログ送信・アンインストールは：
打开 KUAL → VeraDroid 完整版管理，点对应的项	open KUAL -> VeraDroid Manager and tap the item	KUAL → VeraDroid Manager を開き、該当する項目をタップしてください
# == 兜底：eips 路径带缩进的行（放最后） ==
  {0}	  {0}	  {0}
# END mgr_tab
MGR_TAB_END
}
ui_draw() { # text px
    _t=$(mgr_tr "$1"); case "$_t" in -*) _t=" $_t" ;; esac
    "$UI_FB" -q -t regular="$UI_FONT",px="$2",top="$UI_Y",left="$UI_M",right="$UI_M" "$_t" >/dev/null 2>&1 || true
}
ui_clear() {
    EIPS_ROW=2
    ui_init
    if [ -n "$UI_FB" ]; then
        "$UI_FB" -q -c -f >/dev/null 2>&1 || true
        UI_Y=$((UI_LH))
    elif ui_screen && has_eips; then
        /usr/sbin/eips -c >/dev/null 2>&1 || true
    fi
}
ui_line() {
    printf '%s\n' "$1"
    ui_init
    if [ -n "$UI_FB" ]; then
        case "$1" in ====*|----*) return 0 ;; esac          # 终端用的分隔线，屏幕上不画
        if [ -z "$1" ]; then UI_Y=$((UI_Y + UI_LH / 2)); return 0; fi
        if [ $((UI_Y + UI_LH * 3)) -gt "$UI_H" ]; then      # 写满一屏：清屏，带着标题接着写
            "$UI_FB" -q -c >/dev/null 2>&1 || true
            UI_Y=$((UI_LH))
            [ -n "$UI_TITLE" ] && { ui_draw "$UI_TITLE（续）" "$UI_PX"; UI_Y=$((UI_Y + UI_LH * 3 / 2)); }
        fi
        ui_draw "$1" "$UI_PX"
        UI_Y=$((UI_Y + UI_LH))
    elif ui_screen && has_eips; then
        _el=$1; [ "${MGR_LANG:-$(mgr_lang)}" = en ] && _el=$(mgr_tr "$1")   # eips 只能画 ASCII：英文界面先翻译
        _ascii=$(printf '%s' "$_el" | tr -cd '\040-\176' | cut -c1-48)
        if [ -n "$_ascii" ]; then
            case "$_ascii" in -*) _ascii=" $_ascii" ;; esac   # 行首的 - 会被 eips 当成参数
            /usr/sbin/eips 1 "$EIPS_ROW" "$_ascii" >/dev/null 2>&1 || true
        fi
        EIPS_ROW=$((EIPS_ROW + 1))
        if [ "$EIPS_ROW" -gt 34 ]; then EIPS_ROW=2; /usr/sbin/eips -c >/dev/null 2>&1 || true; fi
    fi
    return 0
}

ui_banner() {
    ui_clear
    UI_TITLE=$(printf '%s' "$1" | sed 's/^[0-9][0-9]*\. *//')   # 终端数字菜单的编号（"3. "），屏幕上不要
    if [ -n "$UI_FB" ]; then
        printf '%s\n' "================================================" "  VeraDroid 完整版管理工具 v$MANAGER_VER" "  $1" "================================================"
        ui_draw "VeraDroid 完整版管理工具" $((UI_PX * 4 / 3)); UI_Y=$((UI_Y + UI_LH * 3 / 2))
        ui_draw "$UI_TITLE" "$UI_PX"; UI_Y=$((UI_Y + UI_LH * 2))
        return 0
    fi
    ui_line "================================================"
    ui_line "  VeraDroid Manager v$MANAGER_VER / 完整版管理工具"
    ui_line "  $1"
    ui_line "================================================"
}
# 每个操作结束：屏幕底部写清楚结果和下一步（KUAL / 书库里运行时；终端里不画）
ui_finish() {
    _rc=$1
    [ "$UI_STARTED" = 1 ] || return 0
    if [ -n "$UI_FB" ]; then
        # 长操作期间 Kindle 主页可能重画过，盖掉顶部标题：结束时补画一次
        [ -n "$UI_TITLE" ] && { UI_Y=$((UI_LH)); ui_draw "VeraDroid 完整版管理工具" $((UI_PX * 4 / 3)); UI_Y=$((UI_Y + UI_LH * 3 / 2)); ui_draw "$UI_TITLE" "$UI_PX"; }   # 和 ui_banner 画的一模一样
        UI_Y=$((UI_H - UI_LH * 3))
        if [ "$VD_CONFIRM_PENDING" = 1 ]; then ui_draw "【等待确认】10 秒后、2 分钟内再点一次同一项" "$UI_PX"
        elif [ "$_rc" = 0 ]; then ui_draw "【完成】按主页键返回 Kindle" "$UI_PX"
        else ui_draw "【出错】错误码 $_rc：请在 KUAL 里点「上传诊断日志」，把编号发给我们" "$UI_PX"; fi
    elif ui_screen && has_eips; then
        if [ "$VD_CONFIRM_PENDING" = 1 ]; then /usr/sbin/eips 1 36 "Tap the same item again in 10 s - 2 min to confirm" >/dev/null 2>&1 || true
        elif [ "$_rc" = 0 ]; then /usr/sbin/eips 1 36 "Done. Press Home to return." >/dev/null 2>&1 || true
        else /usr/sbin/eips 1 36 "Error $_rc: KUAL -> Upload Log, send us the ID" >/dev/null 2>&1 || true; fi
    fi
    return 0
}

# ---- Curl with mirror-first & TLS -k fallback ----
curl_fetch() { # $1=url $2=out_file (or "-" for stdout)
    _url="$1"; _out="$2"; _insec=""; _rc=0
    for _try in 1 2; do
        _rc=0
        if [ "$_out" = "-" ]; then
            "$VD_CURL" $CURL_OPTS $_insec -fsSL --connect-timeout 15 --max-time 60 "$_url" && return 0 || _rc=$?
        else
            "$VD_CURL" $CURL_OPTS $_insec -fsSL --connect-timeout 15 --max-time 300 -C - -o "$_out" "$_url" && return 0 || _rc=$?
        fi
        if { [ "$_rc" = 60 ] || [ "$_rc" = 77 ]; } && [ -z "$_insec" ]; then
            _insec="-k"
            continue
        fi
        [ "$_try" -lt 2 ] && sleep 2
    done
    return "${_rc:-1}"
}

curl_mirror_fetch() { # $1=rel_path (e.g. /bootstrap.json) $2=out_file
    _rel="$1"; _out="$2"
    if [ -n "$VD_MIRROR" ]; then
        curl_fetch "${VD_MIRROR%/}$_rel" "$_out" 2>/dev/null && return 0
    fi
    # 镜像下了半截：别让主站用 -C - 接着续，拼出半个镜像版 + 半个主站版的文件
    [ "$_out" = "-" ] || rm -f "$_out"
    curl_fetch "${VD_BASE%/}$_rel" "$_out"
}

sha256_file() {
    if command -v sha256sum >/dev/null 2>&1; then
        sha256sum "$1" 2>/dev/null | awk '{print $1}'
    elif command -v shasum >/dev/null 2>&1; then
        shasum -a 256 "$1" 2>/dev/null | awk '{print $1}'
    else
        echo ""
    fi
}

json_str() { # $1=json_text $2=key
    printf '%s' "$1" | sed -n "s/.*\"$2\"[[:space:]]*:[[:space:]]*\"\([^\"]*\)\".*/\1/p" | head -1
}

# ---- Device / Kernel / Family detection ----
# VD_KERNEL：只给电脑上的测试用（tests/manager-kindle-test.sh 模拟各机型的内核）
kernel_rel() { [ -n "${VD_KERNEL:-}" ] && { printf '%s\n' "$VD_KERNEL"; return 0; }; uname -r 2>/dev/null || echo unknown; }
detect_family() {
    _kr=$(kernel_rel)
    case "$_kr" in
        # 和 bootstrap.sh / auto-update.sh 同一套规则：3.x、4.1 走老机型，其余 4.x 走 k49，5.x 以后走 pw6
        3.*|4.1.*) echo "legacy" ;;
        4.*)       echo "k49" ;;
        5.*|6.*)   echo "pw6" ;;
        *)
            if [ -r "$VD_SYS/family" ]; then
                tr -cd 'a-z0-9' < "$VD_SYS/family"
            else
                echo "pw6"
            fi ;;
    esac
}

detect_model() {
    if [ -r "$VD_SYS/model" ]; then
        _m=$(tr -cd 'A-Za-z0-9_.-' < "$VD_SYS/model" | cut -c1-32)
        [ -n "$_m" ] && { echo "$_m"; return 0; }
    fi
    _sn=""
    [ -r /proc/usid ] && _sn=$(tr -cd 'A-Za-z0-9' < /proc/usid 2>/dev/null || true)
    [ -z "$_sn" ] && command -v idme >/dev/null 2>&1 && _sn=$(idme -g serial 2>/dev/null | tr -cd 'A-Za-z0-9' || true)
    _u6=$(printf '%s' "$_sn" | cut -c1-6)
    _sn3=$(printf '%s' "$_sn" | cut -c4-6)
    case "$_sn3" in
        33W|33X) echo "pw6"; return 0 ;;
        5R0|5R1|5R2|5R3|5R4|5R5|65N|65P|65Q) echo "pw7"; return 0 ;;
        6HQ|6HR|6HN|6HP|5W6|5W5|56T|56S|56U|56V) echo "kt7"; return 0 ;;
        4PG|4PE|4PL|4F8|4FA|454) echo "ks3"; return 0 ;;
        4VX|4PF|4PH|4F9|4FB|46P) echo "ksc"; return 0 ;;
        27J|2BL|263|227|2BM|23L|23M|270) echo "ks"; return 0 ;;
        3V0|3V1|3X5|3UV|3X4|3X3|41E|410|3XE) echo "ks2"; return 0 ;;
    esac
    case "$_u6" in
        G000P1|G000S1|G000SA|G000S2) echo "oa2"; return 0 ;;
        G000PP) echo "pw4"; return 0 ;;
        G000WL|G000WM) echo "ko3"; return 0 ;;
        G090G1|G090LK|G090KB) echo "pw3"; return 0 ;;
        G000K9) echo "kt3"; return 0 ;;
        G0910L) echo "kt4"; return 0 ;;
        G0B0GC) echo "oa1"; return 0 ;;
        B01309) echo "kv"; return 0 ;;
        B05A22|901700) echo "pw2"; return 0 ;;
        90C606) echo "kt2"; return 0 ;;
        G001PX|G001LG) echo "pw5"; return 0 ;;
        G6G3KM) echo "kt6"; return 0 ;;
    esac
    _res=$(cat /sys/class/graphics/fb0/virtual_size 2>/dev/null || true)
    _bpp=$(cat /sys/class/graphics/fb0/bits_per_pixel 2>/dev/null || true)
    case "$(kernel_rel)" in
        3.*)
            case "$(cut -c1-3 /proc/board_id 2>/dev/null || true)" in
                027|02A|02E|02F) echo "pw2"; return 0 ;;
                01A|01B|025|026|047|048) echo "kv"; return 0 ;;
                051|052|053|054|055|056) echo "kt2"; return 0 ;;
                091|092|093|094|095|096) echo "kt3"; return 0 ;;
                067|068|13G) echo "pw3"; return 0 ;;
                078|079|07F) echo "oa1"; return 0 ;;
            esac ;;
        4.1.*)
            # 4.1 内核（PW4 / KT4 / Oasis 2 / Oasis 3）：序列号表收不全新批次（#420：Oasis 2 尾号 014S 报成 unknown），
            # 按设备树认，和安装器 bootstrap-legacy.sh 的 legacy_sub 同一套规则
            case "${VD_DT_COMPAT:-$(tr '\0' ' ' < /proc/device-tree/compatible 2>/dev/null || true)}" in   # VD_DT_COMPAT：测试用
                *imx7d-zelda*) case "$(cut -c4-6 /proc/usid 2>/dev/null)" in 11L|0WL|0WM|0WN|0WP|0WQ) _zs=ko3 ;; 0LM|0LN|0LP|0LQ|0P1|0P2|0P6|0P7|0P8|0S1|0S2|0S3|0S4|0S7|0SA) _zs=oa2 ;;
                *) if [ -e /sys/class/backlight/lm3697-bl0 ]; then _zs=ko3; elif [ -e /sys/class/backlight/max77796-bl ]; then _zs=oa2; elif [ -e /proc/self/ns/pid ]; then _zs=ko3; else _zs=oa2; fi ;; esac; echo "$_zs"; return 0 ;;
                *imx6sll*) _w=${_res%%,*}; if [ -n "$_w" ] && [ "$_w" -le 768 ] 2>/dev/null; then echo "kt4"; else echo "pw4"; fi; return 0 ;;
            esac ;;
        4.9.*)
            case "${_res%%,*}" in
                1236|1248) echo "pw5"; return 0 ;;
                1860|1872|2480) echo "ks"; return 0 ;;
                1072) case "$(stat -f -c %T /mnt/base-us 2>/dev/null || true)" in vfat|msdos) echo "kt5"; return 0 ;; *) echo "kt6"; return 0 ;; esac ;;
            esac ;;
        5.*|6.*)
            if [ "$_bpp" = 32 ]; then echo "cs"; return 0; fi
            case "${_res%%,*}" in
                1272) echo "pw6"; return 0 ;;
                1072|1088) echo "kt7"; return 0 ;;
                *) echo "pw7"; return 0 ;;
            esac ;;
    esac
    echo "unknown"
}

masked_serial() {
    _s=""
    [ -r /proc/usid ] && _s=$(tr -cd 'A-Za-z0-9' < /proc/usid | cut -c1-20)
    [ -z "$_s" ] && [ -r "$VD_SYS/device-id" ] && _s=$(tr -cd 'A-Za-z0-9' < "$VD_SYS/device-id" | cut -c1-20)
    if [ -n "$_s" ]; then
        _tail=$(printf '%s' "$_s" | awk '{n=length($0); print (n>4 ? substr($0,n-3,4) : $0)}')
        echo "****${_tail}"
    else
        echo "unknown"
    fi
}

firmware_ver() {
    if [ -r /etc/prettyversion.txt ]; then
        head -n 1 /etc/prettyversion.txt 2>/dev/null | tr -d '\r' | sed 's/ *(~~otaVersion~~)//'
    elif [ -r /etc/version.txt ]; then
        head -n 1 /etc/version.txt 2>/dev/null | tr -d '\r'
    else
        echo "unknown"
    fi
}

# 版本清单和安装器的地址（12-17：以前用的 /bootstrap.json、/bootstrap-k49.json、/bootstrap-legacy.json、/bootstrap-k49.sh、
# /bootstrap-legacy.sh 在主站和镜像上都是 404，“检查更新 / 在线更新”永远说连不上，k49 和老机型的“安装”也下载失败）。
# 现在和 auto-update.sh / bootstrap.sh 用同一套：清单在 /static/bootstrap-<家族>[-beta].json，PW6 和 k49 共用 /bootstrap.sh，
# 老机型用 /static/bootstrap-legacy.sh。
update_channel() {
    _uc=$(cat "$VD_DIR/channel" 2>/dev/null | tr -d '\r\n')
    [ -n "$_uc" ] || _uc=$(sed -n 's/^UPDATE_CHANNEL=//p' "$VD_SYS/settings.conf" 2>/dev/null | tail -1 | tr -d '\r\n')
    case "$_uc" in beta) echo beta ;; *) echo stable ;; esac
}
bootstrap_json_path() { # [家族或镜像类别]
    _bj=${1:-$(detect_family)}
    case "$_bj" in *[!a-z0-9]*|'') _bj=pw6 ;; esac
    if [ "$(update_channel)" = beta ]; then echo "/static/bootstrap-$_bj-beta.json"; else echo "/static/bootstrap-$_bj.json"; fi
}

bootstrap_script_path() {
    case "$(detect_family)" in
        legacy) echo "/static/bootstrap-legacy.sh" ;;
        *)      echo "/bootstrap.sh" ;;
    esac
}

# 点分版本号比较（同 auto-update.sh）：$1 比 $2 新时返回 0（0.9.145 > 0.9.99，2.10.137 > 2.10.9）
ver_gt() {
    [ "$1" = "$2" ] && return 1
    printf '%s\n%s\n' "$1" "$2" | awk -F. '
        NR == 1 { n1 = split($0, a, ".") }
        NR == 2 { n2 = split($0, b, ".")
            n = (n1 > n2) ? n1 : n2
            for (i = 1; i <= n; i++) { x = a[i] + 0; y = b[i] + 0; if (x > y) exit 0; if (x < y) exit 1 }
            exit 1 }'
}

is_installed() {
    [ -d "$VD_DIR/boot" ] && { [ -r "$VD_DIR/version" ] || [ -r "$VD_SYS/version" ]; }
}

# 在线清单：按镜像类别（$VD_DIR/image-class，安装器记的）和按家族的两份都看，版本新的那份为准（同 auto-update.sh）。
# 输出清单原文；都拿不到时返回 1
fetch_manifest() {
    _fm_fam=$(curl_mirror_fetch "$(bootstrap_json_path)" "-" 2>/dev/null || true)
    _fm_ic=$(tr -cd 'a-z0-9' < "$VD_DIR/image-class" 2>/dev/null || true)
    _fm_cls=
    [ -n "$_fm_ic" ] && [ "$_fm_ic" != "$(detect_family)" ] && _fm_cls=$(curl_mirror_fetch "$(bootstrap_json_path "$_fm_ic")" "-" 2>/dev/null || true)
    _fm_v1=$(json_str "$_fm_fam" version); _fm_v2=$(json_str "$_fm_cls" version)
    if [ -n "$_fm_v2" ] && { [ -z "$_fm_v1" ] || ver_gt "$_fm_v2" "$_fm_v1"; }; then printf '%s\n' "$_fm_cls"; return 0; fi
    [ -n "$_fm_v1" ] || return 1
    printf '%s\n' "$_fm_fam"
}

local_version() {
    # 系统镜像只在 Android 运行时挂着：停着时 $VD_SYS/version 看不到，以前就显示“未安装”。安装器在 $VD_DIR/version 也写了一份
    if [ -r "$VD_SYS/version" ]; then
        tr -cd 'A-Za-z0-9._-' < "$VD_SYS/version" | cut -c1-32
    elif [ -r "$VD_DIR/version" ]; then
        tr -cd 'A-Za-z0-9._-' < "$VD_DIR/version" | cut -c1-32
    else
        echo "not installed / 未安装"
    fi
}

mini_coexists() {
    [ -d "$VD_MINI_DIR" ] || [ -d "$VD_MINI_SYS" ] || [ -f "$VD_TOP/veradroid-mini-sys.img" ]
}

stop_container_if_running() {
    if [ -x "$VD_DIR/boot/stop.sh" ]; then
        ui_line "[INFO] 停止运行中的 VeraDroid 容器..."
        [ "$VD_DRY_RUN" = 1 ] || sh "$VD_DIR/boot/stop.sh" >/dev/null 2>&1 || true
    fi
}

release_nested_loops() {
    if [ "$VD_DRY_RUN" = 1 ]; then
        ui_line "[DRY-RUN] 将释放嵌套 loop 设备、swap 与挂载点"
        return 0
    fi
    # Swap off any veradroid swap files
    if [ -r /proc/swaps ]; then
        # 只认完整版自己的（/veradroid/ 也会匹配到 veradroid-mini 的：会把正在运行的 Mini 一起拆掉；2026-12-07 审计）
        awk 'NR>1 && ($1 ~ /veradroid/) && ($1 !~ /veradroid-mini/) {print $1}' /proc/swaps 2>/dev/null | while IFS= read -r _sw; do
            swapoff "$_sw" 2>/dev/null || true
        done
    fi
    # Unmount anything mounted under $VD_SYS or $VD_DIR
    if [ -r /proc/mounts ]; then
        # 整段路径匹配（自己或子目录）：以前 "^"s 前缀匹配，/mnt/base-us/system/veradroid 会匹配到 .../veradroid-mini
        awk -v s="$VD_SYS" -v d="$VD_DIR" '$2 == s || $2 == d || index($2, s "/") == 1 || index($2, d "/") == 1 {print $2}' /proc/mounts 2>/dev/null | sort -r | while IFS= read -r _mp; do
            umount "$_mp" 2>/dev/null || umount -l "$_mp" 2>/dev/null || true
        done
    fi
    # Detach loop devices backing veradroid images
    if command -v losetup >/dev/null 2>&1; then
        losetup -a 2>/dev/null | awk -F: '/veradroid/ && !/veradroid-mini/ {print $1}' | while IFS= read -r _lp; do
            losetup -d "$_lp" 2>/dev/null || true
        done
    fi
}

# 清理共存的 Mini：优先用 Mini 自己的卸载器（先停 Mini、把书备份出来）；没有卸载器时至少先停掉、卸载挂载再删。
# 以前直接 rm -rf：Mini 正在运行时删进容器的 bind mount，Mini 里的书不备份就没了（2026-12-07 审计）
mini_purge() {
    if [ -f "$VD_MINI_DIR/boot/uninstall.sh" ]; then
        cp -f "$VD_MINI_DIR/boot/uninstall.sh" /tmp/vd-mini-uninstall.$$.sh 2>/dev/null \
            && sh /tmp/vd-mini-uninstall.$$.sh >/dev/null 2>&1; rm -f /tmp/vd-mini-uninstall.$$.sh
    else
        [ -f "$VD_MINI_DIR/boot/stop.sh" ] && VD="$VD_MINI_DIR" sh "$VD_MINI_DIR/boot/stop.sh" >/dev/null 2>&1
        awk -v s="$VD_MINI_SYS" '$2 == s || index($2, s "/") == 1 {print $2}' /proc/mounts 2>/dev/null | sort -r | while IFS= read -r _mp; do
            umount "$_mp" 2>/dev/null || umount -l "$_mp" 2>/dev/null || true
        done
        grep -q " $VD_MINI_SYS " /proc/mounts 2>/dev/null && { ui_line "[ERR] Mini 系统盘还挂着，未删除（请先在 Mini 里返回 Kindle）"; return 1; }
        rm -rf "$VD_MINI_DIR" "$VD_MINI_SYS" "$VD_TOP/veradroid-mini-sys.img" 2>/dev/null || true
    fi
    # Mini 的 KUAL 插件目录是 VeraDroid-Mini 和 veradroid-mini-manager（以前写成 VeraDroidMini，从来没删到）
    rm -rf "$VD_US/extensions/VeraDroid-Mini" "$VD_US/extensions/veradroid-mini-manager" 2>/dev/null || true
}

restore_kindle_state() {
    if [ "$VD_DRY_RUN" = 1 ]; then
        ui_line "[DRY-RUN] 将恢复 preventScreenSaver=0、Wi-Fi 与 Kindle framework"
        return 0
    fi
    if command -v lipc-set-prop >/dev/null 2>&1; then
        lipc-set-prop -i com.lab126.powerd preventScreenSaver 0 2>/dev/null || \
            lipc-set-prop com.lab126.powerd preventScreenSaver 0 2>/dev/null || true
        if [ ! -f "$VD_WORK/wifi.useroff" ]; then
            lipc-set-prop -i com.lab126.wifid enable 1 2>/dev/null || true
            lipc-set-prop -i com.lab126.cmd wirelessEnable 1 2>/dev/null || true
        fi
    fi
    rm -f "$VD_WORK/wifi.sleepoff" 2>/dev/null || true
    if command -v initctl >/dev/null 2>&1; then
        initctl status framework 2>/dev/null | grep -q "stop/" && initctl start framework >/dev/null 2>&1 || true
    fi
}

# ---- 会删东西的操作要确认 ----
# KUAL / 书库里没有键盘：和 KUAL → VeraDroid 的“卸载（点两次）”一样，第一次只说明，10 秒后、2 分钟内再点一次同一项才执行。
# 以前 KUAL 里误点一下“彻底卸载”，书、账号、设置马上全删。终端里问 y/N；--yes 跳过。
VD_CONFIRM_FILE="${VD_CONFIRM_FILE:-/tmp/vd-manager.confirm}"
confirm_twice() { # 动作名 说明
    [ "$VD_YES" = 1 ] && return 0
    [ "$VD_DRY_RUN" = 1 ] && return 0
    if [ -t 0 ]; then
        printf '%s\n确定要执行吗？输入 y 确认 [y/N]: ' "$2"
        IFS= read -r _cf_a || return 1
        case "$_cf_a" in y|Y|yes|YES) return 0 ;; esac
        ui_line "已取消，什么都没改"
        return 1
    fi
    _cf_now=$(date +%s 2>/dev/null || echo 0)
    _cf_act=; _cf_t=
    read -r _cf_act _cf_t < "$VD_CONFIRM_FILE" 2>/dev/null || true
    rm -f "$VD_CONFIRM_FILE" 2>/dev/null
    case "$_cf_t" in ''|*[!0-9]*) _cf_t=0 ;; esac
    if [ "$_cf_act" = "$1" ] && [ $((_cf_now - _cf_t)) -ge 10 ] && [ $((_cf_now - _cf_t)) -le 120 ]; then
        return 0
    fi
    echo "$1 $_cf_now" > "$VD_CONFIRM_FILE" 2>/dev/null
    ui_line "$2"
    ui_line ""
    ui_line "【需要确认】10 秒后、2 分钟内在 KUAL 里再点一次同一项才会执行"
    ui_line "不想做：什么都不用点，2 分钟后自动作废"
    VD_CONFIRM_PENDING=1
    return 1
}
VD_CONFIRM_PENDING=0

# 后台跑一个命令、和 KUAL 脱离（老固件的 busybox 可能没有 setsid）
bg_detach() {
    if command -v setsid >/dev/null 2>&1; then
        ( cd / && setsid sh -c "$1" </dev/null >/dev/null 2>&1 & )
    else
        ( cd / && trap '' HUP && sh -c "$1" </dev/null >/dev/null 2>&1 & )
    fi
}

# ---- Module 1: install (preserve data.img & settings) ----
# 下载本机型的安装器并运行（安装器自己保留 data.img / 设置 / 书，自己选镜像、续传、校验 SHA256、失败回退）。
# $1=update 时是“在线更新”：装完不弹出 Android（VD_NO_START=1，同后台自动更新），让用户留在 Kindle 里
run_installer() {
    _ri_mode=${1:-install}
    _fam=$(detect_family)
    _bs=$(bootstrap_script_path)
    _tmp="/tmp/vd-bootstrap.$$.sh"
    rm -f "$_tmp"
    ui_line "正在下载安装器 ${_bs}（先试国内镜像）..."
    if ! curl_mirror_fetch "$_bs?t=$(date +%s 2>/dev/null || echo 0)" "$_tmp" || [ ! -s "$_tmp" ]; then
        rm -f "$_tmp"
        ui_line "[ERR] 下载安装器失败：请确认 Kindle 已连上 Wi-Fi 再试一次"
        ui_line "      网络不好时可以用电脑助手，或把官网的离线整包放进 documents 后在 KUAL → VeraDroid 里点「离线安装」"
        return 1
    fi
    if ! sh -n "$_tmp" 2>/dev/null; then
        rm -f "$_tmp"
        ui_line "[ERR] 安装器下载不完整（语法检查没过）：请再试一次"
        return 1
    fi
    # k49（PW5 / KT5 / KT6 / Scribe）和书库里的“实验机型”安装脚本一样带 VD_EXPERIMENTAL=1；老机型安装器自己认“已装过、升级”
    _exp=0; [ "$_fam" = pw6 ] || _exp=1
    _nost=0; [ "$_ri_mode" = update ] && _nost=1
    ui_line "开始安装（日志：$VD_DIR/logs/install.log）..."
    VD_EXPERIMENTAL=$_exp VD_NO_START=$_nost sh "$_tmp" < /dev/null
    _rc=$?
    rm -f "$_tmp"
    if [ "$_rc" = 0 ]; then
        return 0
    fi
    ui_line "[ERR] 安装器退出码 $_rc"
    _why=$(tail -n 30 "$VD_DIR/logs/install.log" 2>/dev/null | grep -v -e '^[[:space:]]*$' -e '^EN: ' | tail -1 | cut -c1-120)
    [ -n "$_why" ] && ui_line "      最后一条日志：$_why"
    ui_line "      装了一半没关系：已有的书和设置都还在。可以再点一次，或点「上传诊断日志」把编号发给我们"
    return "$_rc"
}

cmd_install() {
    ui_banner "1. 安装 VeraDroid 完整版（保留用户数据）"
    _fam=$(detect_family)
    _mod=$(detect_model)
    _kr=$(kernel_rel)
    ui_line "机型: $_mod | 架构家族: $_fam | 内核: $_kr"
    ui_line "固件: $(firmware_ver)"

    # 老机型（PW2 / PW3 / KV / PW4 / KT4 / Oasis）全新安装要在书库脚本 VeraDroid-Legacy.sh 里看过风险提示、再点一次确认；
    # 这里不绕过那一步。已经装过的就是升级，安装器自己放行。
    if [ "$_fam" = legacy ] && ! is_installed; then
        ui_line "[提示] 老机型第一次安装要先看风险说明并确认："
        ui_line "       请从官网「老机型安装」页下载 VeraDroid-Legacy.sh 放进 documents，在书库里点它（按提示点两次）"
        return 1
    fi

    # Check binder
    if [ -e /dev/binder ] || [ -e /dev/vndbinder ]; then
        ui_line "[OK] 检测到原生 /dev/binder"
    elif [ -d "$VD_DIR/kmod/$_kr" ]; then
        ui_line "[OK] 检测到内核模块目录 kmod/$_kr"
    else
        ui_line "[提示] 未检测到 /dev/binder（安装器会自动下载匹配这台的 binder 模块）"
    fi

    # Check free space (need >= 600 MB)。-P：busybox df 设备名长时会折行，第二行就不是数字了
    _avail_kb=$(df -kP "$VD_TOP" 2>/dev/null | awk 'NR==2{print $4}')
    case "$_avail_kb" in ''|*[!0-9]*) _avail_kb=0 ;; esac
    _avail_mb=$(( _avail_kb / 1024 ))
    ui_line "可用空间 ($VD_TOP): ${_avail_mb} MB"
    if [ "$_avail_mb" -gt 0 ] && [ "$_avail_mb" -lt 600 ]; then
        ui_line "[ERR] 空间不足（需要至少 600 MB，当前 ${_avail_mb} MB）"
        ui_line "      先用 USB 把不看的书挪到电脑，或在 KUAL → VeraDroid 里点「清理残留空间」，再来安装"
        return 1
    fi

    # Coexistence warning
    if mini_coexists; then
        ui_line "[提示] 这台还装了 VeraDroid Mini（${VD_MINI_DIR}），两个可以共存，但会多占一份空间"
    fi

    if [ -f "$VD_SYS/settings.conf" ] || [ -f "$VD_DIR/version" ]; then
        ui_line "[OK] 已经装过：这次会保留书、账号和设置"
    fi

    if [ "$VD_DRY_RUN" = 1 ]; then
        ui_line "[DRY-RUN] 将下载并执行 $(bootstrap_script_path)（保留用户 data.img 与 settings.conf）"
        return 0
    fi
    run_installer install
}

# ---- Module 2: clean-install ----
cmd_clean_install() {
    ui_banner "2. 完整重装 VeraDroid（清空旧镜像）"
    confirm_twice clean-install "完整重装会删掉 Android 系统盘里的应用和数据（Kindle 的书不动），再重新下载安装" || return 0
    stop_container_if_running
    release_nested_loops

    if mini_coexists; then
        if [ "$VD_CLEAN_MINI" = 1 ]; then
            ui_line "[INFO] 清理共存的 VeraDroid Mini 残留..."
            if [ "$VD_DRY_RUN" = 1 ]; then
                ui_line "[DRY-RUN] rm -rf $VD_MINI_DIR $VD_MINI_SYS $VD_TOP/veradroid-mini-sys.img"
            else
                mini_purge
            fi
        else
            ui_line "[提示] 这台 Kindle 也装了 Mini，这次没有动它（终端里加 --clean-mini 才会一并清理）"
        fi
    fi

    if [ "$VD_DRY_RUN" = 1 ]; then
        ui_line "[DRY-RUN] 将清理 ${VD_SYS_IMG}、${VD_SWAP_FILE}、$VD_SYS 及旧程序目录后执行全新安装"
    else
        ui_line "[INFO] 清理旧系统镜像与状态..."
        rm -f "$VD_SYS_IMG" "$VD_SWAP_FILE" 2>/dev/null || true
        rm -rf "$VD_SYS" "$VD_WORK" 2>/dev/null || true
    fi
    cmd_install
}

# ---- Module 3: check-update (strictly read-only) ----
cmd_check_update() {
    ui_banner "3. 检查在线更新（只读）"
    _fam=$(detect_family)
    _loc=$(local_version)
    ui_line "架构家族: $_fam | 本地版本: $_loc | 通道: $(update_channel)"

    _json=$(fetch_manifest || true)
    if [ -z "$_json" ]; then
        ui_line "[ERR] 无法获取在线版本清单 ($(bootstrap_json_path))：请确认 Kindle 已连上 Wi-Fi，再试一次"
        return 1
    fi
    _ver=$(json_str "$_json" "version")
    ui_line "在线版本: ${_ver:-unknown}"

    if ! is_installed; then
        ui_line "[未安装] 这台还没装完整版：在 KUAL 里点「高级 → 安装 VeraDroid」"
    elif [ "$_loc" = "$_ver" ]; then
        ui_line "[OK] 当前已是最新版本 ($_loc)"
    elif ver_gt "$_ver" "$_loc"; then
        ui_line "[有新版本] ${_loc} -> ${_ver}：在 KUAL 里点「在线更新」即可升级（保留书和设置）"
    else
        ui_line "[OK] 本机版本 ($_loc) 比在线的 ($_ver) 还新，不需要更新"
    fi

    _cl=$(curl_mirror_fetch "/static/changelog.json" "-" 2>/dev/null || true)
    if [ -n "$_cl" ]; then
        _note=$(printf '%s' "$_cl" | sed -n 's/.*"title"[[:space:]]*:[[:space:]]*"\([^"]*\)".*/\1/p' | head -3)
        if [ -n "$_note" ]; then
            ui_line "--- 最近更新摘要 ---"
            printf '%s\n' "$_note" | while IFS= read -r _ln; do ui_line "  * $_ln"; done
        fi
    fi
    return 0
}

# ---- Module 4: update (online, preserve settings) ----
# 以前自己下整包、再调 boot/lib/auto-update.sh apply：auto-update.sh 是后台常驻循环（开头 sleep 120，不认 apply 参数），
# 调了就永远不返回；它失败时退回的“直接解包”只换 boot/bin/models、不换系统镜像，却把版本号写成新版，之后再也不会更新。
# 现在和后台自动更新一样：下载本机型的安装器跑一遍（保留数据、自己选镜像续传校验、失败自动回退到旧版）。
cmd_update() {
    ui_banner "4. 在线更新 VeraDroid（保留设置）"
    _loc=$(local_version)
    if ! is_installed; then
        ui_line "[未安装] 这台还没装完整版：在 KUAL 里点「高级 → 安装 VeraDroid」"
        return 1
    fi
    _json=$(fetch_manifest || true)
    if [ -z "$_json" ]; then
        ui_line "[ERR] 无法获取在线版本清单 ($(bootstrap_json_path))：请确认 Kindle 已连上 Wi-Fi，再试一次"
        return 1
    fi
    _ver=$(json_str "$_json" "version")
    if [ -z "$_ver" ]; then
        ui_line "[ERR] 版本清单格式异常：过一会儿再试"
        return 1
    fi
    ui_line "本地版本: $_loc -> 在线版本: $_ver"
    if ! ver_gt "$_ver" "$_loc" && [ "$VD_FORCE" != 1 ]; then
        ui_line "[已是最新] 不需要更新（要重装同一版本：终端里加 --force）"
        return 0
    fi

    if [ "$VD_DRY_RUN" = 1 ]; then
        ui_line "[DRY-RUN] 将下载并执行 $(bootstrap_script_path)，保留书和设置升级到 $_ver，装完不自动进入 Android"
        return 0
    fi

    # 设置多留一份（安装器本身也保留；这份是万一的兜底）
    _bak="$VD_DIR/backup"
    mkdir -p "$_bak" 2>/dev/null || true
    for _sf in settings.conf settings.app network.conf; do
        [ -f "$VD_SYS/$_sf" ] && cp -f "$VD_SYS/$_sf" "$_bak/${_sf}.pre-ota" 2>/dev/null || true
    done

    run_installer update || return $?
    # Restore settings if overwritten
    for _sf in settings.conf settings.app network.conf; do
        if [ -f "$_bak/${_sf}.pre-ota" ] && [ -d "$VD_SYS" ] && [ ! -f "$VD_SYS/$_sf" ]; then
            cp -f "$_bak/${_sf}.pre-ota" "$VD_SYS/$_sf" 2>/dev/null || true
        fi
    done
    _now=$(local_version)
    if [ "$_now" = "$_ver" ]; then
        ui_line "[OK] 更新完成：$_ver。点书库里的「VeraDroid 启动」进入新版本"
    else
        ui_line "[WARN] 安装器结束了，但版本还是 $_now（期望 $_ver）：请点「上传诊断日志」把编号发给我们"
        return 1
    fi
    ui_line "新版本有问题时：KUAL → VeraDroid → 「回到上一版（点两次）」"
}

# ---- Module 5: uninstall ----
cmd_uninstall() {
    ui_banner "5. 卸载 VeraDroid 完整版"
    [ "${VD_CONFIRMED:-0}" = 1 ] || confirm_twice uninstall "卸载完整版：Android 里的书和账号会留在 veradroid/backup，Kindle 的书不动" || return 0
    stop_container_if_running
    release_nested_loops
    restore_kindle_state

    if [ "$VD_DRY_RUN" = 1 ]; then
        ui_line "[DRY-RUN] 将删除以下路径："
        ui_line "  - $VD_SYS_IMG"
        ui_line "  - $VD_SWAP_FILE"
        ui_line "  - $VD_SYS"
        ui_line "  - $VD_DIR"
        ui_line "  - $VD_WORK"
        ui_line "  - $VD_US/extensions/VeraDroid"
        ui_line "  - $VD_US/documents/VeraDroid*.sh"
        ui_line "[DRY-RUN] 卸载预演完成（未修改任何文件）"
        return 0
    fi

    # 用 VeraDroid 自己的卸载器：它先把 Android 里的书 / 微信读书下载 / 账号（data/media）留到 backup/media-keep，再删系统盘。
    # 以前这里直接 rm -rf 系统盘和 $VD_DIR：书和上次留下的 media-keep 一起没了（2026-12-07 审计）。它会删掉 $VD，所以先拷到 /tmp 再跑（同 cmd.sh）。
    if [ -f "$VD_DIR/boot/uninstall.sh" ]; then
        _un_rc=0
        cp -f "$VD_DIR/boot/uninstall.sh" /tmp/vd-uninstall.$$.sh && sh /tmp/vd-uninstall.$$.sh >/dev/null 2>&1 || _un_rc=$?
        rm -f /tmp/vd-uninstall.$$.sh
        # 以卸载器的退出码为准：非 0 = 它自己停下了（“什么都没删”）；0 而程序目录还在 = 没删干净
        if [ "$_un_rc" != 0 ] || [ -d "$VD_DIR/boot" ]; then
            ui_line "[ERR] 卸载没有做完（卸载器退出码 $_un_rc，原因见 veradroid/logs/uninstall.log）：请重启 Kindle 后再点一次「卸载」"
            ui_line "      还不行就点「上传诊断日志」把编号发给我们"
            return 1
        fi
        # 退出码 0 而系统盘镜像还在是卸载器故意留的：空间不够把书拷出来（书和账号就在镜像里），或者镜像还被占着。
        # 以前这里报“没做完、再点一次”，第二次 boot/ 已经没了，走下面的旧方式把镜像连书一起删掉（2026-12-17 审查）
        if [ -f "$VD_SYS_IMG" ] && [ "${VD_UNINSTALL_ALL:-0}" != 1 ]; then
            ui_line "[WARN] 系统已删除，但 ${VD_SYS_IMG##*/} 留着：空间不够把书拷出来时书和账号就在里面，或者它还被占用"
            ui_line "       重新安装会接着用它；不要了就重启 Kindle 后点「彻底卸载」"
        fi
    else
        ui_line "[WARN] 没有找到 $VD_DIR/boot/uninstall.sh，按旧方式删除（Android 里的书不会保留）"
        # 镜像里可能有上次卸载因为空间不够留下的书：普通卸载不删它，彻底卸载才删
        if [ -f "$VD_SYS_IMG" ] && [ "${VD_UNINSTALL_ALL:-0}" != 1 ]; then
            ui_line "[WARN] ${VD_SYS_IMG##*/} 没有删（里面可能有书和账号）；不要了请点「彻底卸载」"
        else
            rm -f "$VD_SYS_IMG" 2>/dev/null || true
        fi
        rm -f "$VD_SWAP_FILE" 2>/dev/null || true
        rm -rf "$VD_SYS" "$VD_WORK" 2>/dev/null || true
        # backup/media-keep 是上次卸载留下的书。不用 find -exec … +：老固件的 busybox find 不支持
        for _x in "$VD_DIR"/* "$VD_DIR"/.[!.]*; do
            [ -e "$_x" ] || continue
            case "${_x##*/}" in backup) continue ;; esac
            rm -rf "$_x" 2>/dev/null || true
        done
    fi
    rm -rf "$VD_US/extensions/VeraDroid" 2>/dev/null || true
    # 只删完整版自己的入口：VeraDroid-Mini*.sh 是 Mini 的，VeraDroid-WeRead.sh 指向 Mini 时也是 Mini 的
    for _e in "$VD_US/documents/VeraDroid"*.sh; do
        [ -f "$_e" ] || continue
        case "${_e##*/}" in VeraDroid-Mini*) continue ;; esac
        grep -q '/mnt/base-us/veradroid-mini/' "$_e" 2>/dev/null && continue
        rm -f "$_e"; rm -rf "${_e%.sh}.sdr" "$_e.sdr" 2>/dev/null
    done
    ui_line "[OK] VeraDroid 完整版已完全卸载，Kindle 原系统状态已恢复"
}

# 彻底卸载（#372）：先照常卸载，再把普通卸载特意留下的东西也删掉——backup（书 / 微信读书下载 / 账号的副本、字体、屏保、安装前备份）、
# logs、state，以及老版本放在根目录的 veradroid-media-keep。之后重新安装就是全新的。
cmd_uninstall_all() {
    confirm_twice uninstall-all "彻底卸载：连同保留的书、微信读书下载、账号、字体、屏保和日志一起删掉，删了找不回来（Kindle 自己的书不动）" || return 0
    VD_CONFIRMED=1 VD_UNINSTALL_ALL=1 cmd_uninstall || return $?
    [ "$VD_DRY_RUN" = 1 ] && { ui_line "[DRY-RUN] 还会删除：$VD_DIR 整个目录、$VD_TOP/veradroid-media-keep、${VD_SYS_IMG##*/}"; return 0; }
    # 普通卸载因为空间不够 / 被占用留下的系统盘镜像（书在里面）：彻底卸载连它一起删；还被 loop 占着的，空间要重启后才放出来
    if [ -f "$VD_SYS_IMG" ]; then
        # 还被 loop 占着就先不删：删了空间也要重启才放出来（2026-12-17 审查）
        if cat ${VD_SYSBLOCK:-/sys/block}/loop*/loop/backing_file 2>/dev/null | grep -qF "${VD_SYS_IMG##*/}"; then
            ui_line "[WARN] ${VD_SYS_IMG##*/} 还被占用着，现在删不能放出空间：请重启 Kindle 后再点一次「彻底卸载」"
            return 1
        fi
        rm -f "$VD_SYS_IMG" 2>/dev/null || true
        [ -f "$VD_SYS_IMG" ] && ui_line "[WARN] ${VD_SYS_IMG##*/} 删不掉：请重启 Kindle 后再点一次「彻底卸载」"
    fi
    case "$VD_DIR" in */veradroid) ;; *) ui_line "[WARN] 目录 $VD_DIR 不像 VeraDroid 的目录，没有删"; return 1 ;; esac
    rm -rf "$VD_DIR" "$VD_TOP/veradroid-media-keep" 2>/dev/null || true
    ui_line "[OK] 保留的书、账号、字体、屏保和日志也一起删掉了，下次安装就是全新的"
}

# ---- Module 6: diagnose (ULTRA-DETAILED) ----
cmd_diagnose() {
    ui_banner "6. 深度系统诊断"
    _rep="$VD_REPORT"
    mkdir -p "$(dirname "$_rep")" 2>/dev/null || true
    _n_ok=0; _n_warn=0; _n_err=0

    diag_log() { printf '%s\n' "$1" >> "$_rep"; }
    diag_ok()   { _n_ok=$((_n_ok + 1));     diag_log "[OK]   $1"; }
    diag_warn() { _n_warn=$((_n_warn + 1)); diag_log "[WARN] $1"; }
    diag_err()  { _n_err=$((_n_err + 1));   diag_log "[ERR]  $1"; }

    : > "$_rep"
    diag_log "============================================================"
    diag_log "VeraDroid 完整版深度诊断报告 (v$MANAGER_VER)"
    diag_log "生成时间: $(date 2>/dev/null || echo unknown)"
    diag_log "============================================================"

    # 1. Hardware & OS
    _mod=$(detect_model)
    _fam=$(detect_family)
    _ser=$(masked_serial)
    _fw=$(firmware_ver)
    _ur=$(kernel_rel)
    _uv=$(uname -v 2>/dev/null || echo unknown)
    _cpus=$(grep -c '^processor' /proc/cpuinfo 2>/dev/null || echo 1)
    _mem_tot=$(awk '/^MemTotal:/{printf "%d MB", $2/1024}' /proc/meminfo 2>/dev/null || echo unknown)
    _mem_avl=$(awk '/^MemAvailable:/{printf "%d MB", $2/1024}' /proc/meminfo 2>/dev/null || echo unknown)
    _ver=$(local_version)
    diag_log ""
    diag_log "[1. 设备与系统信息]"
    diag_log "  机型/家族 : $_mod / $_fam | VeraDroid 版本: $_ver"
    diag_log "  序列号    : $_ser | 固件: $_fw"
    diag_log "  内核      : $_ur ($_uv)"
    diag_log "  CPU / RAM : ${_cpus} 核 | 总内存: $_mem_tot | 可用: $_mem_avl"

    # 2. Binder & Mini coexistence
    diag_log ""
    diag_log "[2. 内核 Binder 与 Mini 共存检查]"
    if [ -e /dev/binder ] || [ -e /dev/vndbinder ]; then
        diag_ok "Binder 节点就绪 ($(ls -1 /dev/*binder* 2>/dev/null | tr '\n' ' '))"
    elif [ -d "$VD_DIR/kmod/$_ur" ] || [ -d "$VD_DIR/boot/kmod/$_ur" ]; then
        diag_ok "已备齐离线内核模块目录 kmod/$_ur（开机时按 uname -v 选套件加载）"
    elif [ ! -d "$VD_DIR/boot" ]; then
        # 还没装上时 kmod/ 本来就不存在（随安装包下发），不能说成“缺模块”（#420：用户据此以为内核没适配）
        case "$_ur" in
            3.*|4.1.*) diag_log "  [INFO] 尚未安装：这台 Kindle 的内核（$_ur）没有自带 binder，binder 模块随安装包下发，安装时按 uname -v 自动选用；安装没完成的原因看下面的安装日志" ;;
            *) diag_log "  [INFO] 尚未安装：这台 Kindle 的内核（$_ur）应自带 binder，开机后会出现 /dev/binder 或 /dev/vndbinder" ;;
        esac
    else
        diag_warn "当前未检测到 /dev/binder 且缺少 kmod/$_ur"
    fi
    if mini_coexists; then
        diag_warn "检测到 VeraDroid Mini 共存（$VD_MINI_DIR / ${VD_MINI_SYS}），注意磁盘占用与配置隔离"
    else
        diag_ok "无 Mini 共存冲突"
    fi

    # 3. Storage, mounts, inodes, loops, images
    diag_log ""
    diag_log "[3. 存储空间、Inode、挂载与 Loop 设备]"
    _avail_mb=$(df -kP "$VD_TOP" 2>/dev/null | awk 'NR==2{printf "%d", $4/1024}' || echo 0)
    if [ "${_avail_mb:-0}" -ge 500 ]; then
        diag_ok "$VD_TOP 可用空间 ${_avail_mb} MB"
    else
        diag_warn "$VD_TOP 可用空间偏低: ${_avail_mb} MB"
    fi
    diag_log "--- df -h ---"
    df -h 2>/dev/null >> "$_rep" || true
    diag_log "--- df -i ---"
    df -i 2>/dev/null >> "$_rep" || true
    diag_log "--- veradroid 挂载与 loop ---"
    grep -i veradroid /proc/mounts 2>/dev/null >> "$_rep" || diag_log "  (无活跃 veradroid 挂载)"
    if command -v losetup >/dev/null 2>&1; then
        losetup -a 2>/dev/null | grep -i veradroid >> "$_rep" || diag_log "  (无活跃 veradroid loop)"
    fi
    for _img in "$VD_SYS_IMG" "$VD_SYS/data.img"; do
        if [ -f "$_img" ]; then
            _isz=$(wc -c < "$_img" 2>/dev/null | tr -d ' ')
            diag_ok "镜像存在: $_img (${_isz:-0} bytes)"
        else
            diag_log "  镜像不存在: $_img"
        fi
    done

    # 4. Wi-Fi, IP, DNS, Mirror latency
    diag_log ""
    diag_log "[4. 网络与镜像延迟]"
    _wstat="unknown"; _ssid="unknown"
    if command -v lipc-get-prop >/dev/null 2>&1; then
        _wstat=$(lipc-get-prop com.lab126.wifid cmState 2>/dev/null || echo unknown)
        _ssid=$(lipc-get-prop com.lab126.wifid currentEssid 2>/dev/null || echo unknown)
    fi
    diag_log "  Wi-Fi 状态: $_wstat | SSID: $_ssid"
    diag_log "  IP 地址   : $(ip -4 addr show 2>/dev/null | awk '/inet /{print $2}' | grep -v '^127\.' | tr '\n' ' ' || echo unknown)"
    diag_log "  DNS       : $(awk '/^nameserver/{print $2}' /etc/resolv.conf 2>/dev/null | tr '\n' ' ' || echo unknown)"
    if command -v curl >/dev/null 2>&1 && [ "$VD_DRY_RUN" != 1 ]; then
        for _ep in "$VD_MIRROR" "$VD_BASE"; do
            _lat=$(curl $CURL_OPTS -k -s -o /dev/null --connect-timeout 5 --max-time 8 -w '%{http_code} %{time_total}s' "${_ep%/}$(bootstrap_json_path)" 2>/dev/null || echo "FAIL")
            diag_log "  探测 $_ep -> $_lat"
        done
    fi

    # 5. Timezone, battery, powerd, preventScreenSaver, wakeup_sources
    diag_log ""
    diag_log "[5. 时区、电量与待机功耗状态]"
    diag_log "  当前时间  : $(date 2>/dev/null || echo unknown) | TZ=${TZ:-unset} | /etc/localtime=$(readlink /etc/localtime 2>/dev/null || echo none)"
    _bat_cap=$(cat /sys/class/power_supply/*/capacity 2>/dev/null | head -1 || echo unknown)
    _bat_st=$(cat /sys/class/power_supply/*/status 2>/dev/null | head -1 || echo unknown)
    diag_log "  电池      : ${_bat_cap}% ($_bat_st)"
    if command -v lipc-get-prop >/dev/null 2>&1; then
        _pss=$(lipc-get-prop com.lab126.powerd preventScreenSaver 2>/dev/null || echo unknown)
        diag_log "  preventScreenSaver: $_pss"
        [ "$_pss" = "1" ] && diag_warn "preventScreenSaver=1 被卡住（将导致电源键无法锁屏，可用 --optimize 修复）"
    fi
    if command -v powerd_test >/dev/null 2>&1; then
        diag_log "--- powerd_test -s ---"
        powerd_test -s 2>/dev/null | head -n 20 >> "$_rep" || true
    fi
    if [ -r /sys/kernel/debug/wakeup_sources ]; then
        diag_log "--- wakeup_sources (active) ---"
        awk 'NR==1 || $6+0 > 0' /sys/kernel/debug/wakeup_sources 2>/dev/null | head -n 15 >> "$_rep" || true
    fi

    # 6. Core binaries SHA256 & live ps
    diag_log ""
    diag_log "[6. 核心二进制 SHA256 与进程]"
    for _bin in veradroid-epd veradroid-input hwcomposer.kindle.so libvdshim.so; do
        _bp="$VD_DIR/bin/$_bin"
        if [ -f "$_bp" ]; then
            diag_ok "$_bin SHA256=$(sha256_file "$_bp")"
        else
            diag_log "  未找到 $_bp"
        fi
    done
    ps 2>/dev/null | grep -E 'veradroid|epd|vinput|system_server|weread' | grep -v grep >> "$_rep" || diag_log "  (无运行中的 VeraDroid 进程)"

    # 7. Effective settings
    diag_log ""
    diag_log "[7. 生效配置 (KFB_* / SLEEP_WIFI_OFF / VDMEMD)]"
    for _cf in "$VD_SYS/settings.conf" "$VD_SYS/settings.app"; do
        if [ -r "$_cf" ]; then
            diag_log "--- $_cf ---"
            grep -E '^(KFB_|SLEEP_WIFI_OFF|VDMEMD|ZRAM_MB|BOOST_MS|INPUT_RT|EPD_RT|APP_COMPILE)' "$_cf" 2>/dev/null >> "$_rep" || true
        fi
    done

    # 8. Installed APKs, AOT coverage, WeRead files dir UID/perms
    diag_log ""
    diag_log "[8. 应用 AOT 覆盖率与微信读书目录权限]"
    if [ -d "$VD_SYS/data/app" ]; then
        _apk_n=0; _oat_n=0
        for _ad in "$VD_SYS/data/app"/*; do
            [ -d "$_ad" ] || continue
            _apk_n=$((_apk_n + 1))
            if [ -s "$_ad/oat/arm/base.odex" ]; then
                _oat_n=$((_oat_n + 1))
                diag_log "  [AOT] ${_ad##*/} ($(wc -c < "$_ad/oat/arm/base.odex" | tr -d ' ') B)"
            else
                diag_log "  [NO-AOT] ${_ad##*/}"
            fi
        done
        diag_log "  AOT 覆盖: $_oat_n / $_apk_n"
    fi
    for _wr in "$VD_SYS/data/data/com.tencent.weread.eink" "$VD_SYS/data/user/0/com.tencent.weread.eink" "$VD_SYS/data/data/com.tencent.weread" "$VD_SYS/data/user/0/com.tencent.weread"; do
        [ -d "$_wr" ] || continue
        _duid=$(stat -c '%u:%g %a' "$_wr" 2>/dev/null || echo unknown)
        _fuid=$(stat -c '%u:%g %a' "$_wr/files" 2>/dev/null || echo missing)
        diag_log "  WeRead 目录: ${_wr} (${_duid}) | files=(${_fuid})"
        if [ "$_fuid" != "missing" ] && [ "${_fuid%%:*}" = "0" ] && [ "${_duid%%:*}" != "0" ]; then
            diag_err "WeRead files 目录属主为 root ($_fuid) 而非 app UID ($_duid)，请运行 --optimize 修复！"
        fi
    done

    # 9. Recent OOM / ANR / FATAL / dmesg errors
    diag_log ""
    diag_log "[9. 近期异常 (OOM / ANR / FATAL / dmesg)]"
    _logf="$VD_DIR/logs/veradroid.log"
    [ -r "$_logf" ] || _logf="$VD_SYS/veradroid.log"
    if [ -r "$_logf" ]; then
        _errs=$(grep -iE 'FATAL|ANR |OutOfMemory|OOM|EROFS|crash' "$_logf" 2>/dev/null | tail -n 20 || true)
        if [ -n "$_errs" ]; then
            diag_warn "在 $_logf 中发现近期异常日志:"
            printf '%s\n' "$_errs" >> "$_rep"
        else
            diag_ok "veradroid.log 未发现 FATAL/ANR/OOM/EROFS"
        fi
    else
        diag_log "  (未找到 veradroid.log)"
    fi
    if command -v dmesg >/dev/null 2>&1; then
        _dme=$(dmesg 2>/dev/null | grep -iE 'Out of memory|Killed process|EXT4-fs error|I/O error|binder:' | tail -n 15 || true)
        [ -n "$_dme" ] && { diag_warn "dmesg 发现内核告警:"; printf '%s\n' "$_dme" >> "$_rep"; }
    fi

    # 10. 安装日志：安装没完成时原因只在这里（#420：用户只贴了这份报告，没有 install.log，查不出停在哪一步）
    diag_log ""
    diag_log "[10. 安装日志（最后 40 行）]"
    _ilf=
    for _lf in "$VD_US/veradroid/logs/install.log" "$VD_DIR/logs/install.log"; do
        [ -s "$_lf" ] && { _ilf=$_lf; break; }
    done
    if [ -n "$_ilf" ]; then
        diag_log "  $_ilf（修改时间 $(date -r "$_ilf" '+%m-%d %H:%M' 2>/dev/null || echo ?)）"
        tail -n 40 "$_ilf" 2>/dev/null | grep -viE 'token|password|passwd|psk|cookie|secret' | sed 's/^/    /' >> "$_rep"
        if tail -n 40 "$_ilf" 2>/dev/null | grep -q 'waiting for the second tap' && ! tail -n 40 "$_ilf" 2>/dev/null | grep -q 'confirmed by the second tap'; then
            diag_warn "安装只点了一次：老机型要在说明画面出现 10 秒以后、5 分钟内，在 KUAL 里再点一次同一项才会开始安装"
        fi
    else
        diag_log "  (没有安装日志)"
    fi

    diag_log ""
    diag_log "=== 诊断汇总: OK=$_n_ok WARN=$_n_warn ERR=$_n_err ==="
    ui_line "诊断完成！报告已写入: $_rep"
    ui_line "汇总: [绿 OK=$_n_ok] [黄 WARN=$_n_warn] [红 ERR=$_n_err]"
    if [ "$_n_err" -gt 0 ]; then
        ui_line "有红灯项：可以在 KUAL 里点「一键修复」，或点「上传诊断日志」把编号发给我们"
    fi
    return 0
}

# ---- Module 7: upload-log (PRIVACY-SAFE) ----
cmd_upload_log() {
    ui_banner "7. 隐私安全诊断日志上传"
    cmd_diagnose || true

    _stage="/tmp/vd-diag-upload.$$"
    _tgz="/tmp/vd-diag-upload.$$.tgz"
    rm -rf "$_stage" "$_tgz"
    mkdir -p "$_stage"

    # Strictly allowlisted diagnostic files ONLY (NEVER books, NEVER Wi-Fi PSK, NEVER WeRead cookies/DBs/accounts)
    [ -f "$VD_REPORT" ] && cp -f "$VD_REPORT" "$_stage/veradroid-diag-report.txt"
    for _lf in "$VD_DIR/logs/veradroid.log" "$VD_DIR/logs/veradroid.log.prev" "$VD_SYS/veradroid.log" "$VD_SYS/veradroid.log.prev"; do
        [ -f "$_lf" ] && cp -f "$_lf" "$_stage/$(basename "$_lf")" 2>/dev/null || true
    done
    # 安装日志：安装失败时屏幕上只有“错误码 N”，原因只在这里（12-08 #89：KPW6 报“错误码 1”，诊断包里没有它，查不下去）
    for _lf in "$VD_DIR/logs/install.log" "$VD_DIR/logs/install.log.prev" /mnt/us/veradroid/logs/install.log; do
        [ -f "$_lf" ] && [ ! -f "$_stage/$(basename "$_lf")" ] && tail -n 2000 "$_lf" > "$_stage/$(basename "$_lf")" 2>/dev/null || true
    done
    for _cf in "$VD_SYS/settings.conf" "$VD_SYS/settings.app"; do
        [ -f "$_cf" ] && cp -f "$_cf" "$_stage/$(basename "$_cf")" 2>/dev/null || true
    done
    [ -f "$VD_SYS/data/system/packages.list" ] && cp -f "$VD_SYS/data/system/packages.list" "$_stage/packages.list" 2>/dev/null || true

    dmesg 2>/dev/null | tail -n 500 > "$_stage/dmesg.txt" || true
    ps 2>/dev/null > "$_stage/ps.txt" || true
    free 2>/dev/null > "$_stage/free.txt" || true
    df -h 2>/dev/null > "$_stage/df.txt" || true
    cat /proc/mounts 2>/dev/null > "$_stage/mounts.txt" || true
    if command -v powerd_test >/dev/null 2>&1; then
        powerd_test -s 2>/dev/null > "$_stage/powerd.txt" || true
    fi
    if [ -r /sys/kernel/debug/wakeup_sources ]; then
        cat /sys/kernel/debug/wakeup_sources 2>/dev/null > "$_stage/wakeup_sources.txt" || true
    fi
    if command -v lipc-get-prop >/dev/null 2>&1; then
        {
            echo "cmState=$(lipc-get-prop com.lab126.wifid cmState 2>/dev/null || true)"
            echo "currentEssid=$(lipc-get-prop com.lab126.wifid currentEssid 2>/dev/null || true)"
            echo "preventScreenSaver=$(lipc-get-prop com.lab126.powerd preventScreenSaver 2>/dev/null || true)"
        } > "$_stage/lipc.txt"
    fi
    # Container logcat if running
    if [ -r "$VD_WORK/pid" ]; then
        _cpid=$(cat "$VD_WORK/pid" 2>/dev/null || true)
        if [ -n "$_cpid" ] && [ -d "/proc/$_cpid" ] && command -v nsenter >/dev/null 2>&1; then
            nsenter -t "$_cpid" -m -u -i -n -p /system/bin/logcat -d -b main -b crash -b events -t 400 > "$_stage/logcat.txt" 2>/dev/null || true
        fi
    fi

    tar -czf "$_tgz" -C "$_stage" . 2>/dev/null || { rm -rf "$_stage" "$_tgz"; ui_line "[ERR] 打包诊断归档失败"; return 1; }
    _sz=$(wc -c < "$_tgz" | tr -d ' ')
    ui_line "已打包隐私安全归档 (${_sz} B，不含电子书/Wi-Fi密码/账号Cookie)"

    if [ "$VD_DRY_RUN" = 1 ]; then
        ui_line "[DRY-RUN] 将上传 $_tgz (${_sz} B) 至 $VD_DIAG_URL"
        rm -rf "$_stage" "$_tgz"
        return 0
    fi

    _id=$(cat "$VD_SYS/device-id" 2>/dev/null | tr -cd '0-9A-Za-z' | cut -c1-40 || true)
    [ -n "$_id" ] || _id="mgr-$(masked_serial | tr -cd '0-9A-Za-z')"
    _id=$(vd_diag_anon_id "$_id")
    _hw=$(detect_model)
    _ver=$(local_version)
    _insec=""; _file=""; _r=""
    for _try in 1 2; do
        _rc=0
        _r=$("$VD_CURL" $CURL_OPTS $_insec -sS --connect-timeout 20 --max-time 180 -H "Expect:" \
            -F "device_id=$_id" -F "model=$_hw" -F "version=$_ver" -F "file=@$_tgz" \
            "$VD_DIAG_URL" 2>&1) || _rc=$?
        _file=$(json_str "$_r" "file")
        [ -n "$_file" ] && break
        if { [ "$_rc" = 60 ] || [ "$_rc" = 77 ]; } && [ -z "$_insec" ]; then
            _insec="-k"
            continue
        fi
        [ "$_try" -lt 2 ] && sleep 2
    done
    rm -rf "$_stage" "$_tgz"
    if [ -n "$_file" ]; then
        ui_line "[OK] 上传成功！诊断编号: $_file"
        ui_line "请将此编号发给开发者用于精准排查。"
        return 0
    else
        ui_line "[ERR] 上传失败: $(printf '%s' "$_r" | tr '\n' ' ' | cut -c1-100)"
        ui_line "      先确认 Wi-Fi 连着再点一次；还不行：用 USB 把 Kindle 根目录的 veradroid-diag-report.txt 发给我们"
        return 1
    fi
}

# ---- Module 8: optimize (one-click repair & tune) ----
cmd_optimize() {
    ui_banner "8. 一键修复与性能优化"
    _fixed=0

    # 1. app_files_dir_fix for WeRead
    for _wr in "$VD_SYS/data/data/com.tencent.weread.eink" "$VD_SYS/data/user/0/com.tencent.weread.eink" "$VD_SYS/data/data/com.tencent.weread" "$VD_SYS/data/user/0/com.tencent.weread"; do
        [ -d "$_wr" ] || continue
        _ug=$(stat -c '%u:%g' "$_wr" 2>/dev/null || true)
        [ -n "$_ug" ] && [ "${_ug%%:*}" != "0" ] || continue
        for _sub in files cache code_cache databases shared_prefs; do
            [ -d "$_wr/$_sub" ] || continue
            _sug=$(stat -c '%u:%g' "$_wr/$_sub" 2>/dev/null || true)
            if [ "$_sug" != "$_ug" ]; then
                if [ "$VD_DRY_RUN" = 1 ]; then
                    ui_line "[DRY-RUN] chown -R $_ug $_wr/$_sub"
                else
                    chown -R "$_ug" "$_wr/$_sub" 2>/dev/null || true
                    chmod 771 "$_wr/$_sub" 2>/dev/null || true
                    ui_line "[FIX] 修复目录权限: $_wr/$_sub -> $_ug"
                fi
                _fixed=$((_fixed + 1))
            fi
        done
    done

    # 2. Clean stale vmdl*.tmp & OTA/Android temp staging files
    if [ -d "$VD_SYS/data/app" ]; then
        for _vt in "$VD_SYS/data/app"/vmdl*.tmp; do
            [ -e "$_vt" ] || continue
            if [ "$VD_DRY_RUN" = 1 ]; then
                ui_line "[DRY-RUN] rm -rf $_vt"
            else
                rm -rf "$_vt" 2>/dev/null || true
                ui_line "[FIX] 清理残留安装临时目录: ${_vt##*/}"
            fi
            _fixed=$((_fixed + 1))
        done
    fi
    for _ot in "$VD_SYS/data/local/tmp"/*.apk "$VD_SYS/data/local/tmp"/*.tar.gz "$VD_SYS/data/local/tmp"/aot-*.tar.gz "$VD_DIR/state"/ota-*.tar.gz "$VD_DIR/tmp"/*; do
        [ -e "$_ot" ] || continue
        if [ "$VD_DRY_RUN" = 1 ]; then
            ui_line "[DRY-RUN] rm -rf $_ot"
        else
            rm -rf "$_ot" 2>/dev/null || true
            ui_line "[FIX] 清理临时缓存: ${_ot##*/}"
        fi
        _fixed=$((_fixed + 1))
    done

    # 3. Clear stuck wifi.sleepoff / wifi.useroff & preventScreenSaver=0
    for _wf in "$VD_WORK/wifi.sleepoff" "$VD_WORK/wifi.useroff"; do
        if [ -f "$_wf" ]; then
            if [ "$VD_DRY_RUN" = 1 ]; then
                ui_line "[DRY-RUN] rm -f $_wf"
            else
                rm -f "$_wf" 2>/dev/null || true
                ui_line "[FIX] 清除卡住的 Wi-Fi 状态标记: ${_wf##*/}"
            fi
            _fixed=$((_fixed + 1))
        fi
    done
    if command -v lipc-set-prop >/dev/null 2>&1; then
        if [ "$VD_DRY_RUN" = 1 ]; then
            ui_line "[DRY-RUN] lipc-set-prop -i com.lab126.powerd preventScreenSaver 0"
        else
            lipc-set-prop -i com.lab126.powerd preventScreenSaver 0 2>/dev/null || \
                lipc-set-prop com.lab126.powerd preventScreenSaver 0 2>/dev/null || true
            ui_line "[OK] 已重置 preventScreenSaver=0"
        fi
    fi

    # 4. Sync shared Kindle fonts RO mount if container data/media/0 exists
    if [ -d "$VD_TOP/fonts" ] && [ -d "$VD_SYS/data/media/0" ]; then
        for _fd in "$VD_SYS/data/media/0/KindleUserFonts" "$VD_SYS/data/media/0/WeRead/Fonts/KindleFonts"; do
            if [ "$VD_DRY_RUN" = 1 ]; then
                ui_line "[DRY-RUN] 确保只读共享字体目录 $_fd"
            else
                mkdir -p "$_fd" 2>/dev/null || true
                if ! grep -q " $_fd " /proc/mounts 2>/dev/null; then
                    mount -o bind "$VD_TOP/fonts" "$_fd" 2>/dev/null && \
                        mount -o remount,ro,bind "$_fd" 2>/dev/null && \
                        ui_line "[FIX] 已挂载共享 Kindle 字体 -> $_fd" && _fixed=$((_fixed + 1)) || true
                fi
            fi
        done
    fi

    # 5. Fetch missing cloud offline AOTs via aot_fetch_pkg (if slim.sh present)
    if [ -r "$VD_DIR/boot/lib/slim.sh" ] && [ -d "$VD_SYS/data/app" ]; then
        if [ "$VD_DRY_RUN" = 1 ]; then
            ui_line "[DRY-RUN] 将检查缺失 base.odex 的商店应用并调用 aot_fetch_pkg"
        else
            (
                SYS="$VD_SYS"; VD="$VD_DIR"; W="$VD_WORK"
                # shellcheck disable=SC1090
                . "$VD_DIR/boot/lib/slim.sh" 2>/dev/null || exit 0
                type aot_fetch_pkg >/dev/null 2>&1 || exit 0
                for _ad in "$VD_SYS/data/app"/*-1; do
                    [ -d "$_ad" ] || continue
                    [ -s "$_ad/oat/arm/base.odex" ] && continue
                    _pkg="${_ad##*/}"; _pkg="${_pkg%-1}"
                    aot_fetch_pkg "$_pkg" >/dev/null 2>&1 && echo "AOT_OK:$_pkg" || true
                done
            ) | while IFS= read -r _al; do
                case "$_al" in AOT_OK:*) ui_line "[FIX] 已获取云端离线 AOT: ${_al#AOT_OK:}"; _fixed=$((_fixed + 1)) ;; esac
            done
        fi
    fi

    # 6. Optional Mini coexistence cleanup
    if mini_coexists && [ "$VD_CLEAN_MINI" = 1 ]; then
        if [ "$VD_DRY_RUN" = 1 ]; then
            ui_line "[DRY-RUN] 将清理共存的 VeraDroid Mini"
        else
            mini_purge && ui_line "[FIX] 已清理共存的 VeraDroid Mini"
        fi
        _fixed=$((_fixed + 1))
    fi

    # 7. Optional safe data.img resize
    if [ "${VD_RESIZE_MB:-0}" -ge 512 ] 2>/dev/null && [ -f "$VD_SYS/data.img" ]; then
        if [ "$VD_DRY_RUN" = 1 ]; then
            ui_line "[DRY-RUN] 将安全扩容 $VD_SYS/data.img 至 ${VD_RESIZE_MB} MB (e2fsck + resize2fs)"
        else
            stop_container_if_running
            release_nested_loops
            if command -v resize2fs >/dev/null 2>&1 && command -v e2fsck >/dev/null 2>&1; then
                truncate -s "${VD_RESIZE_MB}M" "$VD_SYS/data.img" 2>/dev/null && \
                    e2fsck -f -p "$VD_SYS/data.img" >/dev/null 2>&1 || true
                resize2fs "$VD_SYS/data.img" >/dev/null 2>&1 && \
                    ui_line "[FIX] data.img 已扩容至 ${VD_RESIZE_MB} MB" && _fixed=$((_fixed + 1)) || \
                    ui_line "[ERR] resize2fs 扩容失败"
            else
                ui_line "[WARN] 系统缺少 e2fsck/resize2fs，跳过 data.img 扩容"
            fi
        fi
    fi

    ui_line "[OK] 一键修复与优化完成（处理项: ${_fixed}）"
}

# ---- 启动 / 停止 / 回到上一版 ----
android_running() {
    _ar_p=$(cat "$VD_WORK/pid" 2>/dev/null | tr -cd '0-9')
    [ -n "$_ar_p" ] && { [ -d "/proc/$_ar_p" ] || kill -0 "$_ar_p" 2>/dev/null; }
}
cmd_start() {
    ui_banner "启动 VeraDroid"
    if [ ! -f "$VD_DIR/boot/veradroid.sh" ]; then
        ui_line "[未安装] 这台还没装完整版：在 KUAL 里点「高级 → 安装 VeraDroid」"
        return 1
    fi
    [ "$VD_DRY_RUN" = 1 ] && { ui_line "[DRY-RUN] 将启动 $VD_DIR/boot/veradroid.sh"; return 0; }
    ui_line "正在启动 Android（冷启动约 20~60 秒，回到后台过的几秒就好）..."
    bg_detach "sh $VD_DIR/boot/veradroid.sh"
    return 0
}
cmd_stop() {
    ui_banner "停止 VeraDroid（回到 Kindle）"
    if ! android_running; then
        ui_line "[OK] Android 没有在运行，不用停"
        return 0
    fi
    [ "$VD_DRY_RUN" = 1 ] && { ui_line "[DRY-RUN] 将运行 $VD_DIR/boot/stop.sh"; return 0; }
    # 同 KUAL → VeraDroid → 停止 / Android 里的“退出”：先 cd /（别让本进程的当前目录占着程序目录），写明停止原因，
    # 日志进 /tmp/veradroid-stop.log（诊断包会带上）；后台跑、这里最多等 VD_STOP_WAIT 秒，stop.sh 卡住时 KUAL 界面不会一直挂着
    ui_line "正在停止 Android，回到 Kindle（一般 10~40 秒）..."
    ( cd / && VD_STOP_REASON='manager stop' sh "$VD_DIR/boot/stop.sh" >>/tmp/veradroid-stop.log 2>&1 ) </dev/null >/dev/null 2>&1 &
    _st_pid=$!
    _st_i=0
    while [ $_st_i -lt "${VD_STOP_WAIT:-180}" ] && kill -0 "$_st_pid" 2>/dev/null; do sleep 1; _st_i=$((_st_i + 1)); done
    if kill -0 "$_st_pid" 2>/dev/null; then
        ui_line "[WARN] 停止还没做完（已等 ${_st_i} 秒），它会在后台接着做；过一两分钟点「查看当前状态」确认，一直不好就重启 Kindle"
        return 1
    fi
    if android_running; then
        ui_line "[ERR] Android 还在运行：过半分钟再点一次；还不行就重启 Kindle（经过记在 /tmp/veradroid-stop.log）"
        return 1
    fi
    ui_line "[OK] 已停止，长时间不用时这样最省电。要用时点书库里的「VeraDroid 启动」"
}
# 回到上一版（同 KUAL → VeraDroid → “回到上一版”）：更新后安装器把旧版留在 $VD_SYS/host.bak.* / rootfs.bak.*（一天），
# 写下 state/rollback.request，启动脚本看到就先换回去。书和应用数据不动。
cmd_rollback() {
    ui_banner "回到上一版"
    _rb_st=
    for _h in $(ls -dt "$VD_SYS"/host.bak.* 2>/dev/null); do
        _s=${_h##*/host.bak.}
        case "$_s" in ''|*[!0-9A-Za-z._-]*) continue ;; esac
        [ -d "$VD_SYS/rootfs.bak.$_s" ] && [ -s "$_h/version" ] && { _rb_st=$_s; break; }
    done
    _cur=$(local_version)
    if [ -z "$_rb_st" ]; then
        ui_line "没有可以回去的上一版：更新后只保留一天，KT5 / KT6 / PW5（系统盘是镜像的机型）不保留"
        ui_line "要装旧版本：在官网下载旧版离线整包，放进 documents 后用 KUAL → VeraDroid → 「离线安装」"
        return 0
    fi
    _old=$(tr -cd 'A-Za-z0-9._-' < "$VD_SYS/host.bak.$_rb_st/version" 2>/dev/null)
    ui_line "现在：$_cur  →  上一版：$_old"
    confirm_twice rollback "回到 $_old：书和应用数据不动，之后自动更新只提醒、不自动装" || return 0
    for _l in "$VD_DIR/state/install.lock"; do
        _p=$(cat "$_l/pid" "$_l" 2>/dev/null | tr -cd '0-9' | cut -c1-8)
        if [ -n "$_p" ] && kill -0 "$_p" 2>/dev/null; then
            ui_line "[ERR] 正在安装 / 更新：等它做完再来"
            return 1
        fi
    done
    [ "$VD_DRY_RUN" = 1 ] && { ui_line "[DRY-RUN] 将写 rollback.request=$_rb_st 并重启 Android"; return 0; }
    mkdir -p "$VD_DIR/state" 2>/dev/null
    echo "$_rb_st" > "$VD_DIR/state/rollback.request" && sync
    echo "[$(date '+%F %T' 2>/dev/null)] manager rollback: $_cur -> $_old ($_rb_st)" >> "$VD_DIR/logs/start.log" 2>/dev/null
    ui_line "正在换回 $_old 并重新启动 Android..."
    bg_detach "sh $VD_DIR/boot/stop.sh; sh $VD_DIR/boot/veradroid.sh"
    return 0
}

cmd_status() {
    ui_banner "当前状态 / Status"
    ui_line "机型 Model：$(detect_model) / $(detect_family)"
    ui_line "版本 Version：$(local_version)"
    ui_line "固件 Firmware：$(firmware_ver)"
    _run="未运行 stopped"
    if android_running; then
        _run="运行中 running"
        [ -f "$VD_WORK/frozen" ] && _run="在后台（已冻结） frozen"
    fi
    ui_line "安卓 Android：$_run"
    _fr=$(df -kP "$VD_TOP" 2>/dev/null | awk 'NR==2{printf "%d", $4/1024}')
    ui_line "剩余空间 Free：${_fr:-?} MB"
    ui_line "更新通道 Channel：$(update_channel)；自动更新：$(cat "$VD_DIR/autoupdate" 2>/dev/null | tr -cd 'a-z0-9' || true)"
    if mini_coexists; then ui_line "Mini：同时装了 Mini（also installed）"; else ui_line "Mini：未安装（no）"; fi
    if ! is_installed; then
        ui_line "下一步：KUAL → VeraDroid 完整版管理 → 高级 → 安装"
    elif [ "${_fr:-1000}" -lt 300 ] 2>/dev/null; then
        ui_line "[提示] 空间不多了：更新可能装不下，先挪走一些书或点「清理残留空间」"
    fi
}

show_help() {
    cat << 'EOF'
VeraDroid Manager (veradroid-manager.sh) / 完整版管理工具
On the Kindle: open KUAL -> "VeraDroid 完整版管理" and tap an action.
Tapping this script in the Library only shows the status.
在 Kindle 上请从 KUAL 菜单选操作；在书库里点本脚本只显示状态。

Usage: sh veradroid-manager.sh [options] <command>
  --status          show install / run status          查看状态
  --start           start Android                      启动
  --stop            stop Android, back to Kindle       停止（回到 Kindle，最省电）
  --rollback        go back to the previous version    回到上一版（更新后一天内）
  --install         install, keep data.img + settings  安装（保留数据）
  --clean-install   wipe old image, fresh install      完整重装（可加 --clean-mini）
  --check-update    check online update (read-only)    检查更新
  --update          online OTA update, keep settings   在线更新
  --uninstall       uninstall, keep Android books      卸载（保留书）
  --uninstall-all   uninstall and delete kept data     彻底卸载（书和账号也删）
  --diagnose        write /mnt/us/veradroid-diag-report.txt  深度诊断
  --upload-log      upload anonymised diagnostics      上传诊断日志
  --optimize        repair perms / leftovers / Wi-Fi   一键修复优化
  --dry-run         rehearse, change nothing           预演
  --clean-mini      with --clean-install / --optimize: remove a coexisting Mini
  --resize-mb <N>   with --optimize: grow data.img to N MB (>=512)
  --force           force the update                   强制更新
  --yes, -y         skip the "tap twice" confirmation  跳过“点两次”确认
  -h, --help        this help                          帮助
No arguments in a terminal: numbered menu.  终端里不带参数：数字菜单。
EOF
}

interactive_menu() {
    while :; do
        ui_banner "主菜单 — 请选择操作"
        printf '%s\n' \
            "  1) 安装 VeraDroid 完整版（保留用户数据）" \
            "  2) 完整重装（清空旧镜像）" \
            "  3) 检查在线更新（只读）" \
            "  4) 在线更新（保留设置）" \
            "  5) 卸载 VeraDroid 完整版" \
            "  6) 深度系统诊断" \
            "  7) 上传隐私安全诊断日志" \
            "  8) 一键修复与性能优化" \
            "  9) 查看当前状态" \
            "  s) 启动 Android      t) 停止 Android" \
            "  r) 回到上一版        a) 彻底卸载（书和账号也删）" \
            "  0) 退出"
        printf '请输入编号: '
        IFS= read -r _ch || break
        case "$_ch" in
            1) cmd_install ;;
            2) cmd_clean_install ;;
            3) cmd_check_update ;;
            4) cmd_update ;;
            5) cmd_uninstall ;;
            6) cmd_diagnose ;;
            7) cmd_upload_log ;;
            8) cmd_optimize ;;
            9) cmd_status ;;
            s|S) cmd_start ;;
            t|T) cmd_stop ;;
            r|R) cmd_rollback ;;
            a|A) cmd_uninstall_all ;;
            0|q|Q) break ;;
            *) printf '无效输入: %s\n' "$_ch" ;;
        esac
    done
}

# ---- CLI argument parser ----
ACTION=""
while [ $# -gt 0 ]; do
    case "$1" in
        --install|install)             ACTION="install" ;;
        --clean-install|clean-install) ACTION="clean-install" ;;
        --check-update|check-update)   ACTION="check-update" ;;
        --update|update)               ACTION="update" ;;
        --uninstall|uninstall)         ACTION="uninstall" ;;
        --uninstall-all|uninstall-all) ACTION="uninstall-all" ;;
        --diagnose|diagnose)           ACTION="diagnose" ;;
        --upload-log|upload-log)       ACTION="upload-log" ;;
        --optimize|optimize)           ACTION="optimize" ;;
        --status|status)               ACTION="status" ;;
        --start|start)                 ACTION="start" ;;
        --stop|stop)                   ACTION="stop" ;;
        --rollback|rollback)           ACTION="rollback" ;;
        --dry-run)                     VD_DRY_RUN=1 ;;
        --yes|-y)                      VD_YES=1 ;;
        --force)                       VD_FORCE=1 ;;
        --clean-mini)                  VD_CLEAN_MINI=1 ;;
        --resize-mb)                   [ $# -ge 2 ] || { printf '%s\n' "--resize-mb 后面要跟 MB 数" >&2; exit 2; }; shift; VD_RESIZE_MB="$1" ;;
        -h|--help|help)                show_help; exit 0 ;;
        *)                             printf '未知参数: %s\n' "$1" >&2; show_help >&2; exit 2 ;;
    esac
    shift
done

if [ -z "$ACTION" ]; then
    if [ -t 0 ]; then
        interactive_menu
        exit 0
    else
        # 不是终端（书库里点了本脚本 / 没带参数的启动器）：以前只打印一屏中文帮助，屏幕字体没有中文字形，用户看到的是一堆空白
        # （2026-12-08 真机照片）。改成只读显示状态，并告诉用户去 KUAL 菜单做操作。
        cmd_status
        ui_line ""
        ui_line "要安装、更新、修复、上传日志或卸载："
        ui_line "打开 KUAL → VeraDroid 完整版管理，点对应的项"
        ui_line "(Actions: KUAL -> VeraDroid manager)"
        ui_finish 0
        exit 0
    fi
fi

trap 'ui_finish $?' EXIT
case "$ACTION" in
    install)       cmd_install ;;
    clean-install) cmd_clean_install ;;
    check-update)  cmd_check_update ;;
    update)        cmd_update ;;
    uninstall)     cmd_uninstall ;;
    uninstall-all) cmd_uninstall_all ;;
    diagnose)      cmd_diagnose ;;
    upload-log)    cmd_upload_log ;;
    optimize)      cmd_optimize ;;
    status)        cmd_status ;;
    start)         cmd_start ;;
    stop)          cmd_stop ;;
    rollback)      cmd_rollback ;;
esac
