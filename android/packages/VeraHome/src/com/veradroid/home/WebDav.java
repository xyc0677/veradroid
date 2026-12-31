package com.veradroid.home;

import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * WebDAV 客户端（批 A）：PROPFIND Depth:1 列目录、GET（Range 续传）下载。坚果云、群晖、威联通、Nextcloud、飞牛、
 * Alist / OpenList（把百度网盘、阿里云盘、夸克、115、OneDrive、Google Drive 挂成 WebDAV）都走这一个。
 * base = 账号里填的地址（例如 https://dav.jianguoyun.com/dav/），路径都相对它。纯 Java。
 *
 * multistatus 用正则读（先去掉命名空间前缀）：各家回包的前缀五花八门（D: / d: / 没前缀 / lp1:），有的还不声明命名空间，
 * 严格的 XML 解析器会直接报错。
 */
final class WebDav implements RemoteFs {
    final String base;      // 不带结尾 /，例如 https://dav.jianguoyun.com/dav
    final String basePath;  // 解码后的路径部分，例如 /dav
    final MiniHttp.Auth auth;

    WebDav(String baseUrl, String user, String pass) {
        String b = baseUrl.trim();
        if (b.startsWith("dav://")) b = "http://" + b.substring(6);
        else if (b.startsWith("davs://")) b = "https://" + b.substring(7);
        while (b.endsWith("/")) b = b.substring(0, b.length() - 1);
        base = b;
        String p = "";
        try { p = new java.net.URI(MiniHttp.encodePath(b)).getRawPath(); } catch (Exception ignored) { }
        basePath = RemoteFs.Paths.norm(MiniHttp.decodePath(p == null ? "" : p));
        auth = new MiniHttp.Auth(user, pass);
    }

    String url(String path) {
        String p = RemoteFs.Paths.norm(path);
        return MiniHttp.encodePath(base) + (p.equals("/") ? "/" : MiniHttp.encodePath(p));
    }

    static final String PROPFIND_BODY = "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n"
        + "<D:propfind xmlns:D=\"DAV:\"><D:prop><D:displayname/><D:resourcetype/><D:getcontentlength/><D:getlastmodified/></D:prop></D:propfind>";

    @Override public List<Entry> list(String path) throws IOException {
        String u = url(path);
        if (!u.endsWith("/")) u += "/";
        Map<String, String> h = new LinkedHashMap<String, String>();
        h.put("Depth", "1");
        h.put("Content-Type", "application/xml; charset=utf-8");
        MiniHttp.Response r = MiniHttp.request("PROPFIND", u, h, PROPFIND_BODY.getBytes(MiniHttp.utf8()), auth);
        try {
            if (r.code == 401) throw new MiniHttp.AuthException("要填用户名和密码（或者应用密码）");
            if (r.code == 404) throw new IOException("找不到这个文件夹（404）");
            if (r.code == 403) throw new IOException("没有权限（403）");
            if (r.code == 405 || r.code == 501) throw new IOException("这个地址不支持 WebDAV（" + r.code + "），检查地址的路径，例如坚果云是 /dav/、Alist 是 /dav");
            if (r.code != 207 && r.code != 200) throw new IOException("HTTP " + r.code + " " + r.reason);
            String xml = r.text();
            if (xml.indexOf("multistatus") < 0) throw new IOException("这个地址不是 WebDAV（回的是网页）。检查地址的路径");
            return parse(xml, basePath, RemoteFs.Paths.norm(path));
        } finally { r.close(); }
    }

    @Override public Stream open(String path, long offset) throws IOException {
        Map<String, String> h = new LinkedHashMap<String, String>();
        if (offset > 0) h.put("Range", "bytes=" + offset + "-");
        final MiniHttp.Response r = MiniHttp.request("GET", url(path), h, null, auth);
        Stream s = new Stream();
        if (r.code == 416 && offset > 0) {   // 已经下完了
            r.close();
            s.in = new java.io.ByteArrayInputStream(new byte[0]); s.offset = offset; s.total = offset;
            return s;
        }
        if (r.code == 401) { r.close(); throw new MiniHttp.AuthException("用户名或密码不对"); }
        if (r.code == 404) { r.close(); throw new IOException("文件不在了（404）"); }
        if (r.code != 200 && r.code != 206) { r.close(); throw new IOException("HTTP " + r.code + " " + r.reason); }
        s.in = r.body;
        if (r.code == 206) { s.offset = offset; s.total = r.rangeTotal(); if (s.total < 0 && r.contentLength() >= 0) s.total = offset + r.contentLength(); }
        else { s.offset = 0; s.total = r.contentLength(); }
        s.closer = new Runnable() { @Override public void run() { r.close(); } };
        return s;
    }

    @Override public void close() { }

    // ------------------------------------------------------------------ multistatus

    private static final Pattern RESP = Pattern.compile("<response\\b[^>]*>(.*?)</response\\s*>", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern PREFIX = Pattern.compile("<(/?)[A-Za-z_][\\w.-]*:");

    /** 解析 PROPFIND 回包。basePath / dir 都是解码后的路径；返回 dir 下面的条目（不含 dir 自己），文件夹在前、按名字排。 */
    static List<Entry> parse(String xml, String basePath, String dir) {
        String x = PREFIX.matcher(xml).replaceAll("<$1");
        List<Entry> out = new ArrayList<Entry>();
        String bp = RemoteFs.Paths.norm(basePath);
        String want = RemoteFs.Paths.norm(dir);
        Matcher m = RESP.matcher(x);
        while (m.find()) {
            String r = m.group(1);
            String href = tag(r, "href");
            if (href == null) continue;
            href = href.trim();
            // 绝对地址（http://host/dav/a）只取路径
            int sch = href.indexOf("://");
            if (sch > 0) { int sl = href.indexOf('/', sch + 3); href = sl < 0 ? "/" : href.substring(sl); }
            int qm = href.indexOf('?');
            if (qm >= 0) href = href.substring(0, qm);
            boolean slash = href.endsWith("/");
            String full = RemoteFs.Paths.norm(MiniHttp.decodePath(href));
            String rel;
            if (bp.equals("/")) rel = full;
            else if (full.equals(bp)) rel = "/";
            else if (full.startsWith(bp + "/")) rel = full.substring(bp.length());
            else {
                // 有的服务器 href 不带编码前缀不一致（例如 base 里有空格编码成 + 号）：退一步按名字接到 dir 后面
                rel = RemoteFs.Paths.child(want, RemoteFs.Paths.name(full));
            }
            rel = RemoteFs.Paths.norm(rel);
            if (rel.equals(want)) continue;
            if (!RemoteFs.Paths.parent(rel).equals(want)) continue;   // Depth:1 以外的（有的服务器忽略 Depth）
            Entry e = new Entry();
            e.path = rel;
            String dn = tag(r, "displayname");
            String nm = RemoteFs.Paths.name(rel);
            e.name = nm.length() > 0 ? nm : (dn != null && dn.trim().length() > 0 ? dn.trim() : nm);
            String rt = tag(r, "resourcetype");
            e.dir = (rt != null && rt.toLowerCase(Locale.US).contains("<collection")) || (rt == null && slash);
            String len = tag(r, "getcontentlength");
            if (len != null) try { e.size = Long.parseLong(len.trim()); } catch (Exception ignored) { }
            String lm = tag(r, "getlastmodified");
            if (lm != null) e.mtime = httpDate(lm.trim());
            if (e.name.startsWith(".") && !e.dir) continue;   // .DS_Store、._xxx、.sync 等
            out.add(e);
        }
        sort(out);
        return out;
    }

    static void sort(List<Entry> l) {
        final java.text.Collator col = java.text.Collator.getInstance(Locale.CHINA);
        Collections.sort(l, new Comparator<Entry>() {
            @Override public int compare(Entry a, Entry b) {
                if (a.dir != b.dir) return a.dir ? -1 : 1;
                return col.compare(a.name, b.name);
            }
        });
    }

    /** 第一个 <name ...>内容</name>（命名空间前缀已去掉）；自闭合返回 ""；没有返回 null。 */
    static String tag(String x, String name) {
        Matcher m = Pattern.compile("<" + name + "\\b([^>]*?)(/?)>", Pattern.CASE_INSENSITIVE).matcher(x);
        if (!m.find()) return null;
        if (m.group(2).equals("/")) return "";
        int from = m.end();
        Matcher e = Pattern.compile("</" + name + "\\s*>", Pattern.CASE_INSENSITIVE).matcher(x);
        if (!e.find(from)) return null;
        String v = x.substring(from, e.start());
        if (v.startsWith("<![CDATA[") && v.endsWith("]]>")) return v.substring(9, v.length() - 3);
        return name.equalsIgnoreCase("resourcetype") ? v : unescape(v);
    }

    static String unescape(String s) {
        if (s.indexOf('&') < 0) return s;
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            int semi = c == '&' ? s.indexOf(';', i) : -1;
            if (semi > i && semi - i < 10) {
                String ent = s.substring(i + 1, semi);
                String rep = null;
                if (ent.equals("amp")) rep = "&"; else if (ent.equals("lt")) rep = "<"; else if (ent.equals("gt")) rep = ">";
                else if (ent.equals("quot")) rep = "\""; else if (ent.equals("apos")) rep = "'";
                else if (ent.startsWith("#x") || ent.startsWith("#X")) try { rep = new String(Character.toChars(Integer.parseInt(ent.substring(2), 16))); } catch (Exception ignored) { }
                else if (ent.startsWith("#")) try { rep = new String(Character.toChars(Integer.parseInt(ent.substring(1)))); } catch (Exception ignored) { }
                if (rep != null) { b.append(rep); i = semi; continue; }
            }
            b.append(c);
        }
        return b.toString();
    }

    static long httpDate(String s) {
        String[] fmts = { "EEE, dd MMM yyyy HH:mm:ss zzz", "EEEE, dd-MMM-yy HH:mm:ss zzz", "EEE MMM d HH:mm:ss yyyy", "yyyy-MM-dd'T'HH:mm:ss'Z'" };
        for (String f : fmts) {
            try {
                SimpleDateFormat d = new SimpleDateFormat(f, Locale.US);
                d.setTimeZone(TimeZone.getTimeZone("GMT"));
                return d.parse(s).getTime();
            } catch (Exception ignored) { }
        }
        return 0;
    }
}
