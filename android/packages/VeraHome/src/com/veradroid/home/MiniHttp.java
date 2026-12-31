package com.veradroid.home;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 最小 HTTP/1.1 客户端（批 A，docs/reader-roadmap.md 3.2）：WebDAV 要 PROPFIND，而 HttpURLConnection 不让用 PROPFIND，
 * 所以自己写。只做客户端要的：任意方法、请求体、Content-Length / chunked 响应、Range、Basic / Digest（MD5、qop=auth）认证、
 * 跟随重定向（换主机时不带认证）、HTTPS（SSLSocket + 主机名校验）。每个请求一条连接（Connection: close），简单可靠。
 * 纯 Java，不 import android.*（tests-jvm 里用本地假服务器测）。
 */
final class MiniHttp {
    private MiniHttp() { }

    static int connectTimeoutMs = 15000, readTimeoutMs = 40000;
    /** 本线程临时用的超时 {连接, 读}（批 A2 的 RSS 抓取要短一些；不改全局，免得影响同时在下的书）。null = 用上面的默认。 */
    static final ThreadLocal<int[]> threadTimeouts = new ThreadLocal<int[]>();
    static final String UA = "VeraDroid/2 (Kindle; reader import)";

    /** 主机名校验：Android 上用系统默认的（HttpsURLConnection 的那个）；测试里可以换。 */
    static volatile javax.net.ssl.HostnameVerifier verifier = null;
    static volatile javax.net.ssl.SSLSocketFactory sslFactory = null;

    static final class Response {
        int code;
        String reason = "";
        final Map<String, String> headers = new LinkedHashMap<String, String>();   // 键小写；同名的用 ", " 连起来
        InputStream body;
        Socket sock;
        String url;
        String header(String k) { return headers.get(k.toLowerCase(Locale.US)); }
        long contentLength() { try { return Long.parseLong(header("content-length").trim()); } catch (Exception e) { return -1; } }
        /** Content-Range: bytes a-b/total 里的 total（没有或 * 返回 -1）。 */
        long rangeTotal() {
            String r = header("content-range");
            if (r == null) return -1;
            int s = r.lastIndexOf('/');
            try { return s < 0 ? -1 : Long.parseLong(r.substring(s + 1).trim()); } catch (Exception e) { return -1; }
        }
        String text() throws IOException {
            try { return new String(readAll(body, 8 << 20), "UTF-8"); } finally { close(); }
        }
        void close() { try { if (body != null) body.close(); } catch (Exception ignored) { } try { if (sock != null) sock.close(); } catch (Exception ignored) { } }
    }

    static final class AuthException extends IOException { AuthException(String m) { super(m); } }

    /** 认证状态：Basic 一开始就带（WebDAV 服务器多数要），收到 Digest 质询后改用 Digest。 */
    static final class Auth {
        final String user, pass;
        String realm, nonce, opaque, qop, algorithm;
        int nc;
        boolean digest;
        Auth(String user, String pass) { this.user = user == null ? "" : user; this.pass = pass == null ? "" : pass; }
        boolean has() { return user.length() > 0; }

        String header(String method, String uriPath) {
            if (!has()) return null;
            if (!digest) return "Basic " + base64((user + ":" + pass).getBytes(utf8()));
            nc++;
            String ncs = String.format(Locale.US, "%08x", nc);
            String cnonce = hex(random(8));
            String ha1 = md5(user + ":" + realm + ":" + pass);
            if ("MD5-sess".equalsIgnoreCase(algorithm)) ha1 = md5(ha1 + ":" + nonce + ":" + cnonce);
            String ha2 = md5(method + ":" + uriPath);
            boolean auth = qop != null && (("," + qop.replace(" ", "") + ",").contains(",auth,"));
            String resp = auth ? md5(ha1 + ":" + nonce + ":" + ncs + ":" + cnonce + ":auth:" + ha2) : md5(ha1 + ":" + nonce + ":" + ha2);
            StringBuilder b = new StringBuilder("Digest username=\"").append(q(user)).append("\", realm=\"").append(q(realm))
                .append("\", nonce=\"").append(q(nonce)).append("\", uri=\"").append(q(uriPath)).append("\", response=\"").append(resp).append('"');
            if (algorithm != null) b.append(", algorithm=").append(algorithm);
            if (opaque != null) b.append(", opaque=\"").append(q(opaque)).append('"');
            if (auth) b.append(", qop=auth, nc=").append(ncs).append(", cnonce=\"").append(cnonce).append('"');
            return b.toString();
        }

        /** 读 WWW-Authenticate；能用 Digest 返回 true（以后都用 Digest）。 */
        boolean challenge(String www) {
            if (www == null) return false;
            int i = www.toLowerCase(Locale.US).indexOf("digest ");
            if (i < 0) return false;
            Map<String, String> p = params(www.substring(i + 7));
            if (p.get("nonce") == null) return false;
            boolean stale = "true".equalsIgnoreCase(p.get("stale"));
            if (digest && !stale && p.get("nonce").equals(nonce)) return false;   // 同一个 nonce 又被拒：密码不对
            digest = true; realm = p.get("realm") == null ? "" : p.get("realm"); nonce = p.get("nonce");
            opaque = p.get("opaque"); qop = p.get("qop"); algorithm = p.get("algorithm"); nc = 0;
            return true;
        }
        private static String q(String s) { return s == null ? "" : s.replace("\\", "\\\\").replace("\"", "\\\""); }
    }

    static Map<String, String> params(String s) {
        Map<String, String> m = new LinkedHashMap<String, String>();
        int i = 0, n = s.length();
        while (i < n) {
            while (i < n && (s.charAt(i) == ' ' || s.charAt(i) == ',')) i++;
            int eq = s.indexOf('=', i);
            if (eq < 0) break;
            String k = s.substring(i, eq).trim().toLowerCase(Locale.US);
            i = eq + 1;
            String v;
            if (i < n && s.charAt(i) == '"') {
                StringBuilder b = new StringBuilder();
                i++;
                while (i < n && s.charAt(i) != '"') { if (s.charAt(i) == '\\' && i + 1 < n) i++; b.append(s.charAt(i++)); }
                i++;
                v = b.toString();
            } else {
                int c = s.indexOf(',', i);
                if (c < 0) c = n;
                v = s.substring(i, c).trim();
                i = c;
            }
            m.put(k, v);
        }
        return m;
    }

    /** 发一个请求。url 必须已经编码好（路径里的中文用 {@link #encodePath}）。返回的 Response 用完要 close()。 */
    static Response request(String method, String url, Map<String, String> headers, byte[] body, Auth auth) throws IOException {
        String cur = url;
        String firstHost = hostOf(url);
        for (int hop = 0; hop < 6; hop++) {
            boolean sameHost = hostOf(cur).equalsIgnoreCase(firstHost);
            Auth a = sameHost ? auth : null;
            Response r = once(method, cur, headers, body, a);
            if (r.code == 401 && a != null && a.has()) {
                String www = r.header("www-authenticate");
                r.close();
                if (a.challenge(www)) r = once(method, cur, headers, body, a);
                else throw new AuthException("用户名或密码不对");
                if (r.code == 401) { r.close(); throw new AuthException("用户名或密码不对"); }
            }
            if ((r.code == 301 || r.code == 302 || r.code == 303 || r.code == 307 || r.code == 308) && r.header("location") != null) {
                String loc = r.header("location");
                r.close();
                cur = URI.create(cur).resolve(loc.replace(" ", "%20")).toString();
                if (r.code == 303) { method = "GET"; body = null; }
                continue;
            }
            r.url = cur;
            return r;
        }
        throw new IOException("重定向太多次");
    }

    static Response once(String method, String url, Map<String, String> headers, byte[] body, Auth auth) throws IOException {
        URI u;
        try { u = new URI(url); } catch (Exception e) { throw new IOException("地址格式不对：" + url); }
        String scheme = u.getScheme() == null ? "" : u.getScheme().toLowerCase(Locale.US);
        boolean tls = "https".equals(scheme) || "davs".equals(scheme);
        if (!tls && !"http".equals(scheme) && !"dav".equals(scheme)) throw new IOException("只支持 http / https");
        String host = u.getHost();
        if (host == null) throw new IOException("地址里没有主机名");
        int port = u.getPort() > 0 ? u.getPort() : tls ? 443 : 80;
        String path = u.getRawPath() == null || u.getRawPath().length() == 0 ? "/" : u.getRawPath();
        if (u.getRawQuery() != null) path += "?" + u.getRawQuery();

        Socket s = new Socket();
        boolean ok = false;
        try {
            int[] tt = threadTimeouts.get();
            s.connect(new InetSocketAddress(host, port), tt != null ? tt[0] : connectTimeoutMs);
            s.setSoTimeout(tt != null ? tt[1] : readTimeoutMs);
            if (tls) {
                javax.net.ssl.SSLSocketFactory f = sslFactory != null ? sslFactory : (javax.net.ssl.SSLSocketFactory) javax.net.ssl.SSLSocketFactory.getDefault();
                javax.net.ssl.SSLSocket ss = (javax.net.ssl.SSLSocket) f.createSocket(s, host, port, true);   // 带主机名：SNI
                ss.startHandshake();
                javax.net.ssl.HostnameVerifier v = verifier != null ? verifier : javax.net.ssl.HttpsURLConnection.getDefaultHostnameVerifier();
                if (!v.verify(host, ss.getSession())) { ss.close(); throw new javax.net.ssl.SSLPeerUnverifiedException("证书和主机名不符：" + host); }
                s = ss;
            }
            StringBuilder h = new StringBuilder();
            h.append(method).append(' ').append(path).append(" HTTP/1.1\r\n");
            boolean defPort = (!tls && port == 80) || (tls && port == 443);
            h.append("Host: ").append(host.contains(":") ? "[" + host + "]" : host).append(defPort ? "" : ":" + port).append("\r\n");
            h.append("User-Agent: ").append(UA).append("\r\n");
            h.append("Connection: close\r\n");
            h.append("Accept-Encoding: identity\r\n");
            String ah = auth == null ? null : auth.header(method, path);
            if (ah != null) h.append("Authorization: ").append(ah).append("\r\n");
            if (headers != null) for (Map.Entry<String, String> e : headers.entrySet()) h.append(e.getKey()).append(": ").append(e.getValue()).append("\r\n");
            if (body != null) h.append("Content-Length: ").append(body.length).append("\r\n");
            h.append("\r\n");
            OutputStream os = s.getOutputStream();
            os.write(h.toString().getBytes(utf8()));
            if (body != null) os.write(body);
            os.flush();

            InputStream in = new BufferedInputStream(s.getInputStream(), 32768);
            Response r = new Response();
            String status = line(in);
            if (status == null || !status.startsWith("HTTP/")) throw new IOException("对方回的不是 HTTP");
            String[] p = status.split(" ", 3);
            try { r.code = Integer.parseInt(p[1].trim()); } catch (Exception e) { throw new IOException("HTTP 状态行不对：" + status); }
            r.reason = p.length > 2 ? p[2] : "";
            for (String l; (l = line(in)) != null && l.length() > 0; ) {
                int c = l.indexOf(':');
                if (c <= 0) continue;
                String k = l.substring(0, c).trim().toLowerCase(Locale.US), v = l.substring(c + 1).trim();
                String old = r.headers.get(k);
                r.headers.put(k, old == null ? v : old + ", " + v);
            }
            boolean noBody = "HEAD".equals(method) || r.code == 204 || r.code == 304 || (r.code >= 100 && r.code < 200);
            String te = r.header("transfer-encoding");
            if (noBody) r.body = new java.io.ByteArrayInputStream(new byte[0]);
            else if (te != null && te.toLowerCase(Locale.US).contains("chunked")) r.body = new Chunked(in);
            else if (r.contentLength() >= 0) r.body = new Limited(in, r.contentLength());
            else r.body = in;   // 读到连接关闭
            r.sock = s;
            ok = true;
            return r;
        } finally {
            if (!ok) try { s.close(); } catch (Exception ignored) { }
        }
    }

    /** 读一行（CRLF 或 LF 结尾），按 ISO-8859-1；连接关了返回 null。头部行最长 64 KB。 */
    static String line(InputStream in) throws IOException {
        StringBuilder b = new StringBuilder();
        int c;
        while ((c = in.read()) >= 0) {
            if (c == '\n') { int n = b.length(); if (n > 0 && b.charAt(n - 1) == '\r') b.setLength(n - 1); return b.toString(); }
            b.append((char) c);
            if (b.length() > 65536) throw new IOException("HTTP 头太长");
        }
        return b.length() == 0 ? null : b.toString();
    }

    static final class Limited extends FilterInputStream {
        long left;
        Limited(InputStream in, long n) { super(in); left = n; }
        @Override public int read() throws IOException { if (left <= 0) return -1; int c = in.read(); if (c >= 0) left--; return c; }
        @Override public int read(byte[] b, int o, int n) throws IOException {
            if (left <= 0) return -1;
            int r = in.read(b, o, (int) Math.min(n, left));
            if (r > 0) left -= r;
            else if (r < 0) throw new IOException("连接中途断了");
            return r;
        }
    }

    static final class Chunked extends InputStream {
        final InputStream in;
        long left = 0;
        boolean eof;
        Chunked(InputStream in) { this.in = in; }
        private boolean next() throws IOException {
            if (eof) return false;
            if (left == 0) {
                String l = line(in);
                if (l != null && l.length() == 0) l = line(in);   // 上一块后面的 CRLF
                if (l == null) throw new IOException("连接中途断了");
                int sc = l.indexOf(';');
                left = Long.parseLong((sc >= 0 ? l.substring(0, sc) : l).trim(), 16);
                if (left == 0) { eof = true; while ((l = line(in)) != null && l.length() > 0) { } return false; }
            }
            return true;
        }
        @Override public int read() throws IOException { byte[] b = new byte[1]; int n = read(b, 0, 1); return n <= 0 ? -1 : b[0] & 0xff; }
        @Override public int read(byte[] b, int o, int n) throws IOException {
            if (!next()) return -1;
            int r = in.read(b, o, (int) Math.min(n, left));
            if (r < 0) throw new IOException("连接中途断了");
            left -= r;
            return r;
        }
        @Override public void close() throws IOException { in.close(); }
    }

    // ------------------------------------------------------------------ 小工具

    static String hostOf(String url) { try { String h = new URI(url).getHost(); return h == null ? "" : h; } catch (Exception e) { return ""; } }

    /** 路径按段做百分号编码（UTF-8），保留 '/'。已经是 %XX 的不再编码。 */
    static String encodePath(String p) {
        StringBuilder b = new StringBuilder();
        byte[] bs = p.getBytes(utf8());
        for (int i = 0; i < bs.length; i++) {
            int c = bs[i] & 0xff;
            boolean keep = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
                || "/-._~!$&'()*+,;=:@".indexOf(c) >= 0;
            if (c == '%' && i + 2 < bs.length && isHex(bs[i + 1]) && isHex(bs[i + 2])) keep = true;
            if (keep) b.append((char) c); else b.append('%').append(Character.toUpperCase(Character.forDigit(c >> 4, 16))).append(Character.toUpperCase(Character.forDigit(c & 15, 16)));
        }
        return b.toString();
    }
    private static boolean isHex(byte c) { return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F'); }

    /** %XX 按 UTF-8 解码（'+' 不变成空格）；不是合法 UTF-8 时按 GBK 试一次（老 IIS / 群晖偶见）。 */
    static String decodePath(String s) {
        if (s == null || s.indexOf('%') < 0) return s;
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '%' && i + 2 < s.length() && Character.digit(s.charAt(i + 1), 16) >= 0 && Character.digit(s.charAt(i + 2), 16) >= 0) {
                bo.write(Character.digit(s.charAt(i + 1), 16) * 16 + Character.digit(s.charAt(i + 2), 16));
                i += 2;
            } else {
                byte[] x = String.valueOf(c).getBytes(utf8());
                bo.write(x, 0, x.length);
            }
        }
        byte[] b = bo.toByteArray();
        try {
            return java.nio.charset.Charset.forName("UTF-8").newDecoder()
                .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT).decode(java.nio.ByteBuffer.wrap(b)).toString();
        } catch (Exception e) {
            try { return new String(b, "GBK"); } catch (Exception e2) { return new String(b, utf8()); }
        }
    }

    static java.nio.charset.Charset utf8() { return java.nio.charset.Charset.forName("UTF-8"); }

    static byte[] readAll(InputStream in, int max) throws IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] b = new byte[8192];
        int n;
        while (in != null && (n = in.read(b)) > 0) { bo.write(b, 0, n); if (bo.size() > max) throw new IOException("回应太大"); }
        return bo.toByteArray();
    }

    static String md5(String s) {
        try { return hex(MessageDigest.getInstance("MD5").digest(s.getBytes(utf8()))); } catch (Exception e) { throw new RuntimeException(e); }
    }
    static String hex(byte[] b) { StringBuilder s = new StringBuilder(); for (byte x : b) s.append(String.format(Locale.US, "%02x", x & 0xff)); return s.toString(); }
    static byte[] random(int n) { byte[] b = new byte[n]; new SecureRandom().nextBytes(b); return b; }

    private static final char[] B64 = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/".toCharArray();
    /** java.util.Base64 要 API 26，Android 7.1 没有；android.util.Base64 JVM 上没有。 */
    static String base64(byte[] d) {
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < d.length; i += 3) {
            int b = (d[i] & 0xff) << 16 | (i + 1 < d.length ? (d[i + 1] & 0xff) << 8 : 0) | (i + 2 < d.length ? d[i + 2] & 0xff : 0);
            s.append(B64[b >> 18 & 63]).append(B64[b >> 12 & 63]).append(i + 1 < d.length ? B64[b >> 6 & 63] : '=').append(i + 2 < d.length ? B64[b & 63] : '=');
        }
        return s.toString();
    }
}
