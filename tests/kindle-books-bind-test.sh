#!/bin/sh
# Kindle 根目录的共享书文件夹绑进 Android 的 /sdcard/KindleBooks（container.sh）：名字不分大小写。
# #700：用户分区是 ext4 的机型（PW6 等）上建成 books，以前只认 Books，书库里找不到那个文件夹和里面的书。
# Books、books、BOOKS 里第一个真文件夹；符号链接不绑（不跟着链接出去）；都没有就不绑、也不建挂载点。
cd "$(dirname "$0")/.." || exit 2
fail=0
F() { echo "FAIL $*"; fail=1; }
T=$(mktemp -d) || exit 2
trap 'rm -rf "$T"' EXIT
for l in pw6 k49 legacy; do
    f=host/$l/boot/lib/container.sh
    sed -n '/# 共享根目录 Books 文件夹/,/^        fi$/p' "$f" > "$T/blk.sh"
    grep -q 'for _bk_n in Books books BOOKS; do' "$T/blk.sh" || { F "$l: cannot extract the Books block"; continue; }
    run() { # 在 $T/us 里摆好以后跑；输出被绑的源目录（没绑输出 none）
        rm -rf "$T/r"; : > "$T/mount.log"
        ( R=$T/r; VD_US_ROOT=$T/us
          mount() { echo "$*" >> "$T/mount.log"; }; chmod() { :; }
          . "$T/blk.sh" ) 2>"$T/err"
        [ -s "$T/err" ] && F "$l: stderr: $(head -2 "$T/err")"
        if [ -s "$T/mount.log" ]; then sed -e "s#^--bind $T/us/##" -e "s# $T/r/data/media/0/KindleBooks\$##" "$T/mount.log" | tr '\n' ' '; else printf 'none '; fi
        [ -d "$T/r/data/media/0/KindleBooks" ] && echo mp || echo nomp
    }
    case "$(uname -s)" in Darwin) cs=0 ;; *) cs=1 ;; esac   # macOS 的文件系统多半不分大小写：同时摆 Books 和 books 的那一条只在分大小写时跑
    rm -rf "$T/us"; mkdir -p "$T/us/Books";  o=$(run); [ "$o" = "Books mp" ]  || F "$l: Books: [$o]"
    rm -rf "$T/us"; mkdir -p "$T/us/books";  o=$(run); case "$o" in "books mp"|"Books mp") ;; *) F "$l: books (lower case) must be bound: [$o]" ;; esac
    rm -rf "$T/us"; mkdir -p "$T/us/BOOKS";  o=$(run); case "$o" in "BOOKS mp"|"Books mp") ;; *) F "$l: BOOKS must be bound: [$o]" ;; esac
    rm -rf "$T/us"; mkdir -p "$T/us/other";  o=$(run); [ "$o" = "none nomp" ] || F "$l: no books folder: nothing bound, no mount point: [$o]"
    rm -rf "$T/us"; mkdir -p "$T/us/real"; ln -s real "$T/us/books"; o=$(run); [ "$o" = "none nomp" ] || F "$l: a symlink must not be bound: [$o]"
    if [ $cs = 1 ]; then
        rm -rf "$T/us"; mkdir -p "$T/us/books" "$T/us/Books"; o=$(run); [ "$o" = "Books mp" ] || F "$l: Books wins over books: [$o]"
        rm -rf "$T/us"; mkdir -p "$T/us/real" "$T/us/BOOKS"; ln -s real "$T/us/Books"; o=$(run); [ "$o" = "BOOKS mp" ] || F "$l: a symlinked Books is skipped, the real BOOKS is bound: [$o]"
    fi
done
[ $fail = 0 ] && echo "kindle-books-bind: ok" || { echo "kindle-books-bind: FAIL"; exit 1; }
