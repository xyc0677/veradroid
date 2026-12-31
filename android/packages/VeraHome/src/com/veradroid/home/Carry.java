package com.veradroid.home;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;

/**
 * 要跟着 Android 内部存储（/data/media/0）走的桌面文件：阅读器的划线 / 笔记（book_notes/）、生词本（vocab.json）。
 *
 * 为什么：这几样以前在应用自己的私有目录（/data/data/com.veradroid.home/files）。卸载 VeraDroid 只留 data/media
 * （veradroid/backup/media-keep，重装时放回），“全新安装（清 Android 数据）”也只留 data/media，私有目录整个删掉：
 * 读书统计、进度、读书档案（Store 里，.vdhome/state）都回来了，笔记和生词本却没了，用户事先不知道。
 * 现在放在 Store 的目录里（.vdhome/state/files/…，VeraHome 自己的 uid、0700，别的应用读不到），和统计一样跟着走。
 *
 * 规则（纯 Java，tests-jvm/CarryTest 在 JVM 上测）：
 *  - 新位置 store/rel，老位置 old/rel；老位置的文件比新位置的新（或新位置还没有）就先拷过来（.tmp 再改名，不留半截）。
 *    第一次用时把老数据搬过来；回到上一版（老版本只认私有目录）那几天在老版本里记的，再升上来时也接上。
 *    老位置的文件不删：回到上一版时老版本照样读得到。
 *  - 删（书删了，笔记跟着删）、挪（书改名）两边一起做，删掉的不会从老位置“复活”。
 */
final class Carry {
    private Carry() { }

    /** store/rel，用之前按上面的规则从 old/rel 接上。 */
    static File file(File store, File old, String rel) {
        File n = new File(store, rel), o = new File(old, rel);
        File p = n.getParentFile();
        if (p != null && !p.isDirectory()) p.mkdirs();
        if (o.isFile() && (!n.exists() || o.lastModified() > n.lastModified())) copy(o, n);
        return n;
    }

    /** 两边都删。 */
    static void delete(File store, File old, String rel) {
        new File(store, rel).delete();
        new File(old, rel).delete();
    }

    /** 两边都从 a 挪到 b（b 已经有的那边不动）。新位置挪成了返回 true。 */
    static boolean move(File store, File old, String a, String b) {
        File ob = new File(old, b), oa = new File(old, a);
        if (oa.isFile() && !ob.exists()) oa.renameTo(ob);
        File na = file(store, old, a), nb = new File(store, b);
        if (!na.isFile() || nb.exists()) return false;
        File p = nb.getParentFile();
        if (p != null && !p.isDirectory()) p.mkdirs();
        return na.renameTo(nb);
    }

    static boolean copy(File from, File to) {
        File tmp = new File(to.getPath() + ".carry.tmp");
        try {
            FileInputStream in = new FileInputStream(from);
            try {
                FileOutputStream out = new FileOutputStream(tmp);
                try {
                    byte[] b = new byte[16384]; int k;
                    while ((k = in.read(b)) > 0) out.write(b, 0, k);
                    out.getFD().sync();
                } finally { out.close(); }
            } finally { in.close(); }
            tmp.setReadable(false, false); tmp.setReadable(true, true);
            if (tmp.renameTo(to)) return true;
        } catch (Exception ignored) { }
        tmp.delete();
        return false;
    }
}
