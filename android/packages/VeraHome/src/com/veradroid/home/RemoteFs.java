package com.veradroid.home;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Locale;

/**
 * 远程文件来源（批 A）：WebDAV、FTP、本机文件夹共用一个“远程浏览 + 下载队列”页面。纯 Java。
 * 路径一律是解码后的绝对路径（以 / 开头，目录不带结尾 /，根目录是 "/"）。
 */
interface RemoteFs {
    final class Entry {
        String name, path;
        boolean dir;
        long size = -1, mtime;
        Entry() { }
        Entry(String name, String path, boolean dir, long size, long mtime) { this.name = name; this.path = path; this.dir = dir; this.size = size; this.mtime = mtime; }
        @Override public String toString() { return (dir ? "D " : "F ") + path + (dir ? "" : " " + size); }
    }

    /** 打开的下载流：total = 整个文件的大小（不知道为 -1），offset = 实际从哪里开始（服务器不支持续传时为 0）。 */
    final class Stream {
        InputStream in;
        long total = -1, offset;
        String name;   // 服务器给的文件名（链接下载的 Content-Disposition），没有为 null
        Runnable closer;
        void close() { try { if (in != null) in.close(); } catch (Exception ignored) { } if (closer != null) try { closer.run(); } catch (Exception ignored) { } }
    }

    List<Entry> list(String path) throws IOException;
    /** 从 offset 开始读文件（续传）；服务器不支持就从 0 开始，Stream.offset 说明实际位置。 */
    Stream open(String path, long offset) throws IOException;
    void close();

    final class Paths {
        private Paths() { }
        static String parent(String p) {
            if (p == null || p.equals("/") || p.length() == 0) return "/";
            String s = p.endsWith("/") ? p.substring(0, p.length() - 1) : p;
            int i = s.lastIndexOf('/');
            return i <= 0 ? "/" : s.substring(0, i);
        }
        static String child(String dir, String name) { return (dir.endsWith("/") ? dir : dir + "/") + name; }
        static String norm(String p) {
            if (p == null || p.length() == 0) return "/";
            if (!p.startsWith("/")) p = "/" + p;
            while (p.length() > 1 && p.endsWith("/")) p = p.substring(0, p.length() - 1);
            return p;
        }
        static String name(String p) { String s = norm(p); return s.equals("/") ? "/" : s.substring(s.lastIndexOf('/') + 1); }
        static String ext(String n) { int i = n.lastIndexOf('.'); return i < 0 ? "" : n.substring(i + 1).toLowerCase(Locale.US); }
    }
}
