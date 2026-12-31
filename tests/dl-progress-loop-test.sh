#!/bin/sh
# 回归测试：下载进度 98% 倒退 / 90% 无限循环修复（bootstrap.sh & bootstrap-legacy.sh）
# 覆盖：
#  1. 两份安装器的 vd_dl 块一字不差 + sh -n 语法通过
#  2. 98% 分段遇到忽略 Range 返回 HTTP 200 的镜像：不污染/不删已下好的 98% 分段，标坏该源后切正常源续传完最后 2%，SHA256 一致且进度不倒退
#  3. 75%~90% 反复回退/断流（每轮都涨 >512 KB 但未突破历史最高水位 du_peak）：不会无限循环，受 du_try 与 VD_MAX_TRIES 双重上限干净退出
#  4. 单流续传遇到 HTTP 416（curl -f 返回 22）：自动清残片一次并重下成功，不死循环
set -eu
cd "$(dirname "$0")/.."
fail() { echo "FAIL: $*"; exit 1; }

L=cloud/static/bootstrap-legacy.sh
N=cloud/static/bootstrap.sh
blk() { sed -n "/^# BEGIN $1\$/,/^# END $1\$/p" "$2"; }
fn() { awk -v n="$1" '$0 ~ "^" n "\\(\\) \\{" { p = 1 } p { print } p && /^}/ { exit }' "$2"; }

[ "$(blk vd_dl $L)" = "$(blk vd_dl $N)" ] || fail "vd_dl differs between $L and $N"
sh -n "$L" || fail "syntax $L"
sh -n "$N" || fail "syntax $N"

command -v python3 >/dev/null && command -v curl >/dev/null || { echo "SKIP (no python3/curl)"; exit 0; }

W=$(mktemp -d "${TMPDIR:-/tmp}/vd-dloop.XXXXXX")
SRV=
trap '[ -z "$SRV" ] || { kill $SRV 2>/dev/null; wait $SRV 2>/dev/null || true; }; rm -rf "$W"' EXIT
mkdir -p "$W/root/bundles" "$W/tmp"

# 构造 9 MB 测试文件（>= 8 MB 触发 4 段）和 2 MB 单流测试文件
python3 - "$W/root/bundles/big.bin" "$W/root/bundles/mid.bin" <<'PY'
import os, sys
with open(sys.argv[1], "wb") as f:
    f.write(os.urandom(9 * 1024 * 1024))
with open(sys.argv[2], "wb") as f:
    f.write(os.urandom(2 * 1024 * 1024))
PY

# 迷你模拟 HTTP 服务器：
#  /main/...     : 正常支持 Range 206
#  /m-200/...    : 探测(0-262143)回 206，但后续续传 Range 忽略 Range 返回 HTTP 200 整文件！
#  /m-loop/...   : 永远在发完 600 KB 后主动断开连接（模拟 90% 反复断流）
#  /m-416/...    : Range 越界回 416，无 Range 回 200 完整文件
cat > "$W/srv.py" <<'PY'
import http.server, os, re, socketserver, sys

ROOT = sys.argv[1]
PORT_FILE = sys.argv[2]

class H(http.server.BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    def log_message(self, *a): pass
    def do_GET(self):
        path = self.path.split("?", 1)[0]
        parts = path.lstrip("/").split("/", 1)
        if len(parts) < 2:
            self.send_response(404); self.send_header("Content-Length", "0"); self.end_headers(); return
        mode, rel = parts[0], parts[1]
        if rel.startswith("main/"):
            rel = rel[5:]
        fp = os.path.join(ROOT, rel)
        if not os.path.isfile(fp):
            self.send_response(404); self.send_header("Content-Length", "0"); self.end_headers(); return
        data = open(fp, "rb").read()
        total = len(data)
        rng = self.headers.get("Range")
        if rng:
            m = re.match(r"bytes=(\d+)-(\d*)", rng)
            if not m:
                self.send_response(416); self.send_header("Content-Length", "0"); self.end_headers(); return
            a = int(m.group(1))
            b = int(m.group(2)) if m.group(2) else total - 1
            if a >= total:
                self.send_response(416); self.send_header("Content-Length", "0"); self.end_headers(); return
            b = min(b, total - 1)
            if mode == "m-200" and not (a == 0 and b == 262143):
                # 恶魔镜像：探测回 206，真正续传时忽略 Range 回 200 整文件
                self.send_response(200)
                self.send_header("Content-Length", str(total))
                self.end_headers()
                self.wfile.write(data)
                return
            chunk = data[a:b+1]
            if mode == "m-loop" and not (a == 0 and b == 262143):
                # 恶魔源：声称发完整段，实际每段只发 200KB 就强制断开连接（4 段合起来 800KB > 512KB，旧版会无限重置 du_try=0）
                self.close_connection = True
                self.send_response(206)
                self.send_header("Content-Range", f"bytes {a}-{b}/{total}")
                self.send_header("Content-Length", str(len(chunk)))
                self.end_headers()
                try:
                    self.wfile.write(chunk[:204800])
                    self.wfile.flush()
                except Exception:
                    pass
                return
            self.send_response(206)
            self.send_header("Content-Range", f"bytes {a}-{b}/{total}")
            self.send_header("Content-Length", str(len(chunk)))
            self.end_headers()
            self.wfile.write(chunk)
        else:
            self.send_response(200)
            self.send_header("Content-Length", str(total))
            self.end_headers()
            self.wfile.write(data)

class S(socketserver.ThreadingMixIn, http.server.HTTPServer):
    daemon_threads = True

srv = S(("127.0.0.1", 0), H)
with open(PORT_FILE, "w") as f:
    f.write(str(srv.server_address[1]))
srv.serve_forever()
PY

python3 "$W/srv.py" "$W/root" "$W/port" &
SRV=$!
i=0
while [ ! -s "$W/port" ]; do i=$((i + 1)); [ $i -lt 50 ] || fail "srv start"; sleep 0.1; done
P=$(cat "$W/port")
H=http://127.0.0.1:$P
sum() { if command -v sha256sum >/dev/null; then sha256sum "$1" | cut -c1-64; else shasum -a 256 "$1" | cut -c1-64; fi; }
BIG_SHA=$(sum "$W/root/bundles/big.bin")
BIG_SZ=$(wc -c < "$W/root/bundles/big.bin" | tr -d ' ')
MID_SHA=$(sum "$W/root/bundles/mid.bin")
MID_SZ=$(wc -c < "$W/root/bundles/mid.bin" | tr -d ' ')

for INST in $N $L; do
    echo "== $INST"
    TMP=$W/tmp; rm -rf "$TMP"; mkdir -p "$TMP"
    BASE=$H/main; VD_MIRROR=; unset VD_MIN_BPS VD_STALL_BPS VD_STALL_SEC VD_SEGS VD_MAX_TRIES 2>/dev/null || true
    curl_do() { curl "$@"; }
    vlog() { echo "$*" >> "$W/vlog"; }
    fsize() { { wc -c < "$1"; } 2>/dev/null | tr -d ' ' || true; }
    vp_now() { date +%s; }
    sleep() { command sleep 0.1; }
    show() { :; }; progress_line() { echo "$1" >> "$W/pcts"; }; vp_progress() { echo "$1" >> "$W/pcts"; }
    vp_upgrade() { :; }; vp_status() { :; }
    vp_mb() { echo $(( ${1:-0} / 1048576 )); }; vp_rate() { echo "$(( ${1:-0} / 1024 )) KB/s"; }; vp_mmss() { echo "${1:-0}s"; }
    VP_MODE=fb; NET_SUM=; VP_EN2=; DL_EARLY=1; DL_RC=0
    eval "$(blk vd_dl $INST)"
    eval "$(fn vd_download $INST)"

    # 场景 1：已下好 98%，遇到忽略 Range 回 200 的镜像 -> 不丢已下好的 98%，标坏切主站续传完最后 2%
    rm -rf "$W/o1" "$W/o1.seg" "$TMP/dl.bad" "$TMP/dl.pick" "$TMP"/dl.fc.* "$W/vlog" "$W/pcts"
    mkdir -p "$W/o1.seg"
    echo "$BIG_SZ 4" > "$W/o1.seg/plan"
    seg=$(( (BIG_SZ + 3) / 4 ))
    dd if="$W/root/bundles/big.bin" of="$W/o1.seg/0" bs=1024 count=$((seg / 1024)) 2>/dev/null
    dd if="$W/root/bundles/big.bin" of="$W/o1.seg/1" bs=1024 skip=$((seg / 1024)) count=$((seg / 1024)) 2>/dev/null
    dd if="$W/root/bundles/big.bin" of="$W/o1.seg/2" bs=1024 skip=$((seg * 2 / 1024)) count=$((seg / 1024)) 2>/dev/null
    # 第 3 段已有 92%（整体约 98%）
    part3=$(( seg / 1024 - 180 ))
    dd if="$W/root/bundles/big.bin" of="$W/o1.seg/3" bs=1024 skip=$((seg * 3 / 1024)) count=$part3 2>/dev/null
    VD_MIRRORS="http://localhost:$P/m-200 "
    vd_download "$H/main/bundles/big.bin" "$W/o1" "$BIG_SZ" || fail "$INST case1: failed (DL_RC=$DL_RC)"
    [ "$(sum "$W/o1")" = "$BIG_SHA" ] || fail "$INST case1: sha256 mismatch"
    [ ! -d "$W/o1.seg" ] || fail "$INST case1: seg dir left"
    # 检查记录的百分比没有倒退到 < 90%
    if [ -s "$W/pcts" ]; then
        bad_pct=$(awk '$1 >= 0 && $1 < 90 { print $1; exit }' "$W/pcts")
        [ -z "$bad_pct" ] || fail "$INST case1: progress regressed to ${bad_pct}%"
    fi

    # 场景 2：每轮 4 段共下 800KB (>512KB) 就断流 -> 旧版会无限重置 du_try=0；新版受 VD_MAX_TRIES 保护，有限次内退出绝不无限循环
    rm -rf "$W/o2" "$W/o2.seg" "$TMP/dl.bad" "$TMP/dl.pick" "$TMP"/dl.fc.* "$W/vlog"
    VD_MIRRORS=; VD_MAX_TRIES=5
    if vd_download "$H/m-loop/bundles/big.bin" "$W/o2" "$BIG_SZ"; then
        fail "$INST case2: loop server unexpectedly succeeded"
    fi
    [ ! -e "$W/o2" ] && [ ! -e "$W/o2.seg" ] || fail "$INST case2: partial left behind"
    tries=$(grep -c "dlfail:" "$W/vlog" || echo 0)
    [ "$tries" -eq 5 ] || fail "$INST case2: expected 5 tries (VD_MAX_TRIES cap), got $tries"

    # 场景 3：单流残留超长坏文件导致 HTTP 416 (curl 22) -> 自动清一次重下成功
    rm -rf "$W/o3" "$W/o3.seg" "$TMP/dl.bad" "$TMP/dl.pick" "$TMP"/dl.fc.* "$W/vlog"
    dd if=/dev/zero of="$W/o3" bs=1024 count=$(( MID_SZ / 1024 + 64 )) 2>/dev/null
    VD_MIRRORS=; VD_MAX_TRIES=6
    vd_download "$H/m-416/bundles/mid.bin" "$W/o3" "$MID_SZ" || fail "$INST case3: 416 recovery failed (DL_RC=$DL_RC)"
    [ "$(sum "$W/o3")" = "$MID_SHA" ] || fail "$INST case3: sha256 mismatch after 416 recovery"
done

echo "dl-progress-loop-test OK"
