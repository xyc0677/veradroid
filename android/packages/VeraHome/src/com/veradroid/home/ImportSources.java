package com.veradroid.home;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 下载队列里除了云盘账号以外的两种来源（批 A），纯 Java：
 *  - {@link Url}：粘贴的直链（http / https），GET + Range 续传，文件名取 Content-Disposition 或地址最后一段；拦本机回环地址。
 *  - {@link Local}：本机文件夹导入（例如 Download、U 盘拷进来的文件夹），只能在 root 下面走，不跟符号链接。
 */
final class ImportSources {
    private ImportSources() { }

    static final String URL = "url", LOCAL = "local";

    static final class Url implements RemoteFs {
        @Override public List<Entry> list(String path) throws IOException { throw new IOException("链接不能浏览"); }
        @Override public void close() { }

        @Override public Stream open(String url, long offset) throws IOException {
            check(url);
            Map<String, String> h = new LinkedHashMap<String, String>();
            if (offset > 0) h.put("Range", "bytes=" + offset + "-");
            final MiniHttp.Response r = MiniHttp.request("GET", MiniHttp.encodePath(url), h, null, null);
            Stream s = new Stream();
            if (r.code == 416 && offset > 0) { r.close(); s.in = new java.io.ByteArrayInputStream(new byte[0]); s.offset = s.total = offset; return s; }
            if (r.code != 200 && r.code != 206) { r.close(); throw new IOException(r.code == 401 || r.code == 403 ? "要登录才能下载（" + r.code + "），链接可能没有公开" : r.code == 404 ? "链接失效了（404）" : "HTTP " + r.code); }
            String type = r.header("content-type") == null ? "" : r.header("content-type").toLowerCase(Locale.US);
            String name = nameFrom(r.header("content-disposition"), r.url != null ? r.url : url);
            if (type.startsWith("text/html") && !name.toLowerCase(Locale.US).matches(".*\\.x?html?$")) {
                r.close();
                throw new IOException("对方返回的是网页，不是文件（链接可能没有公开，或需要登录）");
            }
            s.in = r.body;
            s.name = name;
            if (r.code == 206) { s.offset = offset; s.total = r.rangeTotal(); }
            else { s.offset = 0; s.total = r.contentLength(); }
            s.closer = new Runnable() { @Override public void run() { r.close(); } };
            return s;
        }

        static void check(String url) throws IOException {
            String u = url.toLowerCase(Locale.US);
            if (!u.startsWith("http://") && !u.startsWith("https://")) throw new IOException("只支持 http / https 链接");
            String h = MiniHttp.hostOf(MiniHttp.encodePath(url)).toLowerCase(Locale.US);
            if (h.startsWith("[") && h.endsWith("]")) h = h.substring(1, h.length() - 1);
            if (h.length() == 0) throw new IOException("链接地址无效");
            if (h.equals("localhost") || h.endsWith(".localhost") || h.startsWith("127.") || h.equals("::1") || h.equals("0.0.0.0") || h.startsWith("169.254."))
                throw new IOException("不允许访问本机地址");
        }
    }

    /** 从链接里挑出第一个 http(s) 地址（剪贴板里常是“分享文字 + 链接”）。没有返回 null。 */
    static String findUrl(String text) {
        if (text == null) return null;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("https?://[^\\s\"'<>，。、；！？）】」]+", java.util.regex.Pattern.CASE_INSENSITIVE).matcher(text);
        return m.find() ? m.group() : null;
    }

    static String nameFrom(String disposition, String url) {
        try {
            if (disposition != null) {
                String lo = disposition.toLowerCase(Locale.US);
                int i = lo.indexOf("filename*=");
                if (i >= 0) {
                    String v = disposition.substring(i + 10).split(";")[0].trim().replace("\"", "");
                    int q = v.indexOf("''");
                    if (q >= 0) v = v.substring(q + 2);
                    return clean(MiniHttp.decodePath(v));
                }
                i = lo.indexOf("filename=");
                if (i >= 0) {
                    String v = disposition.substring(i + 9).split(";")[0].trim().replace("\"", "");
                    byte[] raw = v.getBytes("ISO-8859-1");
                    String s = v.indexOf('%') >= 0 ? MiniHttp.decodePath(v) : MiniHttp.decodePath(pct(raw));
                    return clean(s);
                }
            }
        } catch (Exception ignored) { }
        String p = url;
        int q = p.indexOf('?'); if (q >= 0) p = p.substring(0, q);
        int hash = p.indexOf('#'); if (hash >= 0) p = p.substring(0, hash);
        String last = p.substring(p.lastIndexOf('/') + 1);
        if (last.length() > 0 && !p.endsWith("://" + last)) return clean(MiniHttp.decodePath(last));
        return "download-" + System.currentTimeMillis();
    }

    private static String pct(byte[] b) {
        StringBuilder s = new StringBuilder();
        for (byte x : b) s.append('%').append(String.format(Locale.US, "%02X", x & 0xff));
        return s.toString();
    }

    static String clean(String n) {
        if (n == null) n = "";
        int s = Math.max(n.lastIndexOf('/'), n.lastIndexOf('\\'));
        if (s >= 0) n = n.substring(s + 1);
        n = n.replaceAll("[\\p{Cntrl}:*?\"<>|]", "_").trim();
        while (n.startsWith(".")) n = n.substring(1);
        if (n.length() == 0) n = "download-" + System.currentTimeMillis();
        if (n.length() > 120) n = n.substring(n.length() - 120);
        return n;
    }

    static final class Local implements RemoteFs {
        final File root;
        Local(File root) { this.root = root; }

        File file(String path) throws IOException {
            String p = RemoteFs.Paths.norm(path);
            if (p.contains("/../") || p.endsWith("/..")) throw new IOException("路径不对");
            File f = new File(root, p.substring(1));
            try {
                String c = f.getCanonicalPath(), r = root.getCanonicalPath();
                if (!c.equals(r) && !c.startsWith(r + "/")) throw new IOException("不能离开这个文件夹");
            } catch (IOException e) { throw e; }
            return f;
        }

        @Override public List<Entry> list(String path) throws IOException {
            File d = file(path);
            File[] fs = d.listFiles();
            if (fs == null) throw new IOException("打不开这个文件夹");
            List<Entry> out = new ArrayList<Entry>();
            for (File f : fs) {
                String n = f.getName();
                if (n.startsWith(".") || n.equals("Android") || n.equals("LOST.DIR")) continue;
                out.add(new Entry(n, RemoteFs.Paths.child(RemoteFs.Paths.norm(path), n), f.isDirectory(), f.isDirectory() ? -1 : f.length(), f.lastModified()));
            }
            WebDav.sort(out);
            return out;
        }

        @Override public Stream open(String path, long offset) throws IOException {
            File f = file(path);
            FileInputStream in = new FileInputStream(f);
            long skip = 0;
            if (offset > 0 && offset <= f.length()) { skip = in.skip(offset); }
            Stream s = new Stream();
            s.in = in; s.offset = skip; s.total = f.length();
            return s;
        }

        @Override public void close() { }
    }
}
