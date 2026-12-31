package com.veradroid.home;

/** 手机管理网页：只读挂进来的 Kindle 字体文件夹要认得出来并说明原因（#588）。 */
public class FsBindsTest {
    static int fails;
    static void eq(Object a, Object b, String what) { if (a == null ? b != null : !a.equals(b)) { fails++; System.out.println("FAIL " + what + ": " + a + " != " + b); } }

    public static void main(String[] args) {
        for (String p : new String[] { "fonts/Kindle", "fonts/Kindle/sub", "fonts/KindleFont", "KindleUserFonts", "KindleUserFont", "KindleUserFonts/a", "WeRead/Fonts/KindleFonts", "/fonts/Kindle/" })
            eq(FsBinds.why(p), FsBinds.USER_WHY, p);
        eq(FsBinds.why("KindleFonts"), FsBinds.SYS_WHY, "KindleFonts");
        eq(FsBinds.why("KindleFonts/x"), FsBinds.SYS_WHY, "KindleFonts/x");
        // 用户自己的字体文件夹和名字相近的文件夹不受影响
        for (String p : new String[] { "", "fonts", "Fonts", "fonts/Kindle2", "fonts/KindleFonts", "fonts/My", "WeRead/Fonts", "KindleUserFontsX", "Books/fonts/Kindle", "KindleLibrary" })
            eq(FsBinds.why(p), null, "writable: " + p);
        eq(FsBinds.why(null), null, "null");
        if (fails > 0) { System.out.println(fails + " failed"); System.exit(1); }
        System.out.println("ok FsBindsTest");
    }
}
