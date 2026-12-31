package com.veradroid.home;

import java.io.File;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 书库长按“按书名重命名”（R24）的纯 Java 部分：新文件名怎么起、改名后哪些偏好键要跟着换。tests-jvm/BookRenameTest 测。
 *
 * 进度按什么做键（查过）：阅读器偏好 reader 里全是“前缀:绝对路径”（p: t: c: o: e: ch: st: fl: r: hr: bm: d: s: sn: ti: …），
 * 按路径，所以改名必须迁（readerKeys）；笔记 BookNotes 按路径的哈希存文件，改名时 BookNotes.move 挪；书单 shelf 存路径，Lib.moveInShelves 换；
 * 阅读档案 journal 的 key 是书名哈希（改名不变），但每本记着最后的路径 b.<key>.p，删书时按它找记录（R30 的 Journal.keysFor），所以也换（journalPaths）。
 * 只是缓存的（目录缓存 .toc、页缓存 .a8、封面 PNG）按路径+大小+时间算名字，换了路径自己重建，不迁。
 */
final class BookRename {
    private BookRename() { }

    /** 文件名里不能有的字符（vfat / Windows 规则，Kindle 的 /mnt/us 是 vfat 或 ext4，统一按严的来）换成“_”。 */
    static String safeName(String title) {
        if (title == null) return "";
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < title.length(); i++) {
            char c = title.charAt(i);
            if (c < 0x20 || c == 0x7f || "\\/:*?\"<>|".indexOf(c) >= 0) b.append('_');
            else b.append(c);
        }
        String s = b.toString().replaceAll("\\s+", " ").replaceAll("_{2,}", "_").trim();
        // vfat 会悄悄去掉结尾的点和空格；开头的点是隐藏文件（书库不列）
        while (s.endsWith(".") || s.endsWith(" ")) s = s.substring(0, s.length() - 1);
        while (s.startsWith(".") || s.startsWith(" ")) s = s.substring(1);
        // 名字最长 255 字节（ext4）/ 255 个 UTF-16 单元（vfat）：书名部分留到 180 字节，给扩展名和“ (12)”留地方
        Charset u8 = Charset.forName("UTF-8");
        while (s.getBytes(u8).length > 180) s = s.substring(0, s.offsetByCodePoints(0, s.codePointCount(0, s.length()) - 1)).trim();
        return s;
    }

    /**
     * 按书名起的新文件（同一个文件夹，扩展名不变）。重名加“ (2)”“ (3)”…；名字不能用或和现在一样返回 null。
     * exists 用来判断“这个名字被占了没有”（真机传 File::exists；测试用假的）。
     */
    static File target(File f, String title, Exists exists) {
        if (f == null || title == null) return null;
        String n = f.getName();
        int dot = n.lastIndexOf('.');
        String ext = dot > 0 ? n.substring(dot) : "";
        String base = safeName(title);
        if (base.length() == 0 || base.matches("_+")) return null;
        File dir = f.getParentFile();
        File t = new File(dir, base + ext);
        if (t.getName().equals(n)) return null;
        // 只差大小写（vfat 上是同一个文件）：照样改，不加序号
        if (t.getName().equalsIgnoreCase(n)) return t;
        for (int i = 2; exists.at(t) && i < 1000; i++) t = new File(dir, base + " (" + i + ")" + ext);
        if (exists.at(t)) return null;
        return t;
    }

    interface Exists { boolean at(File f); }
    static final Exists DISK = new Exists() { @Override public boolean at(File f) { return f.exists(); } };

    /** 偏好要做的改动：put 里的写上，remove 里的删掉。 */
    static final class Edit {
        final Map<String, Object> put = new LinkedHashMap<String, Object>();
        final List<String> remove = new ArrayList<String>();
        boolean empty() { return put.isEmpty() && remove.isEmpty(); }
    }

    /** reader 偏好里“前缀:旧路径”的键全换成“前缀:新路径”（值原样）。新路径已经有同名键的不覆盖。 */
    static Edit readerKeys(Map<String, ?> all, String from, String to) {
        Edit e = new Edit();
        if (all == null || from == null || to == null || from.equals(to)) return e;
        for (Map.Entry<String, ?> en : all.entrySet()) {
            String k = en.getKey();
            int colon = k.indexOf(':');
            if (colon <= 0 || !k.substring(colon + 1).equals(from)) continue;
            String nk = k.substring(0, colon + 1) + to;
            if (!all.containsKey(nk)) e.put.put(nk, en.getValue());
            e.remove.add(k);
        }
        return e;
    }

    /** 阅读档案 journal：最后路径 b.<key>.p 是旧路径的换成新路径（书名做的 key 不动）。 */
    static Edit journalPaths(Map<String, ?> all, String from, String to) {
        Edit e = new Edit();
        if (all == null || from == null || to == null || from.equals(to)) return e;
        for (Map.Entry<String, ?> en : all.entrySet()) {
            String k = en.getKey();
            if (k.startsWith("b.") && k.endsWith(".p") && from.equals(en.getValue())) e.put.put(k, to);
        }
        return e;
    }

    /** 记录里最后路径是 path 的那本书的 key（没有返回 null）。阅读器 / 书库换了显示的书名时，靠它接上原来的档案。 */
    static String journalKeyForPath(Map<String, ?> all, String path) {
        if (all == null || path == null || path.length() == 0) return null;
        for (Map.Entry<String, ?> en : all.entrySet()) {
            String k = en.getKey();
            if (k.startsWith("b.") && k.endsWith(".p") && k.length() > 4 && path.equals(en.getValue())) return k.substring(2, k.length() - 2);
        }
        return null;
    }
}
