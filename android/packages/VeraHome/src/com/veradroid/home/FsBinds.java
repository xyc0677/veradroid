package com.veradroid.home;

/**
 * 存储里只读挂进来的 Kindle 字体文件夹（host 的 container.sh 挂的）。手机管理网页要认得它们：
 * 否则照常给删除 / 改名 / 上传按钮，点了只回一句“有些没有删掉”，不说原因（反馈 #588）。纯 Java，JVM 上测。
 */
final class FsBinds {
    private FsBinds() { }

    /** Kindle 自带的系统字体（/usr/java/lib/fonts） */
    static final String SYS_WHY = "Kindle 自带字体，只读";
    /** 用户放在 Kindle 存储 fonts（或 font）文件夹里的字体：Android 这边只读挂载 */
    static final String USER_WHY = "这是 Kindle 存储里的 fonts 文件夹（Kindle 自己的字体），在这里只读，不能删除或改动。要删字体，请用数据线连电脑，在 Kindle 盘的 fonts 文件夹里删";

    private static final String[] USER = { "KindleUserFonts", "KindleUserFont", "fonts/Kindle", "fonts/KindleFont", "WeRead/Fonts/KindleFonts" };

    private static boolean under(String rel, String dir) { return rel.equals(dir) || rel.startsWith(dir + "/"); }

    /** rel：相对 Android 存储根目录的路径（不带开头的 /）。是只读的 Kindle 字体文件夹（或在它里面）就返回原因，否则 null。 */
    static String why(String rel) {
        if (rel == null) return null;
        while (rel.startsWith("/")) rel = rel.substring(1);
        while (rel.endsWith("/")) rel = rel.substring(0, rel.length() - 1);
        if (under(rel, "KindleFonts")) return SYS_WHY;
        for (String d : USER) if (under(rel, d)) return USER_WHY;
        return null;
    }
}
