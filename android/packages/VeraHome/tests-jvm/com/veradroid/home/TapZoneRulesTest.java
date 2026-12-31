package com.veradroid.home;

/**
 * R67 / #470：应用优化开启点屏翻页（TAPZONE）后书库打不开书的回归测试。
 * java -cp … com.veradroid.home.TapZoneRulesTest
 */
public class TapZoneRulesTest {
    static int fail = 0;
    static void ok(boolean c, String m) { System.out.println((c ? "ok   " : "FAIL ") + m); if (!c) fail++; }

    public static void main(String[] args) {
        // 自身包 / 输入法：始终排除 tap zone
        ok(TapZoneRules.isSelfPackage("com.veradroid.home"), "self: VeraHome");
        ok(TapZoneRules.isSelfPackage("com.veradroid.home.reader"), "self: VeraHome reader");
        ok(TapZoneRules.isSelfPackage("home"), "self: home");
        ok(TapZoneRules.isSelfPackage("com.veradroid.ime"), "self: VeraIME");
        ok(!TapZoneRules.isSelfPackage("com.tencent.weread.eink"), "non-self: WeRead");

        // 书架 / 书库 / 详情 / 设置等非阅读页：暂停 tap zone，确保点击书本不被吞掉
        String[][] nonReaders = {
            { "com.veradroid.home", "com.veradroid.home.HomeActivity" },
            { "com.veradroid.home", "com.veradroid.home.ReaderActivity" },
            { "com.tencent.weread.eink", "com.tencent.weread.WeReadFragmentActivity" },   // 真实的书架 / 书城 / 搜索（#645）
            { "com.tencent.weread.eink", "com.tencent.weread.LauncherActivity" },         // 真实的启动页
            { "com.tencent.weread", "com.tencent.weread.WeReadFragmentActivity" },
            { "com.tencent.weread.eink", "com.tencent.weread.eink.WeReadMainActivity" },
            { "com.tencent.weread.eink", "com.tencent.weread.eink.MainActivity" },
            { "com.tencent.weread.eink", "com.tencent.weread.eink.ui.shelf.BookshelfActivity" },
            { "com.tencent.weread.eink", "com.tencent.weread.eink.ui.BookDetailActivity" },
            { "com.tencent.weread.eink", "com.tencent.weread.eink.SearchActivity" },
            { "com.tencent.weread.eink", "com.tencent.weread.eink.LoginActivity" },
            { "com.qidian.QDReader", "com.qidian.QDReader.ui.activity.MainGroupActivity" },
            { "com.dragon.read", "com.dragon.read.pages.main.MainFragmentActivity" },
            { "com.duokan.reader", "com.duokan.reader.DkMainActivity" },
            { "io.legado.app.release", "io.legado.app.ui.main.MainActivity" },
            { "io.legado.app.release", "io.legado.app.ui.book.info.BookInfoActivity" },
            { "com.flyersoft.moonreader", "com.flyersoft.moonreader.ActivityMain" },
            { "com.chaozh.iReader", "com.chaozh.iReader.ui.activity.MainActivity" },
            { "com.amazon.kindle", "com.amazon.kindle.LibraryActivity" },
        };
        for (String[] p : nonReaders) ok(TapZoneRules.nonReaderActivity(p[0], p[1]), "non-reader pauses tapzone: " + p[0] + "/" + p[1]);

        // 正文阅读页 & 单 Activity 阅读器（KOReader）：保持 tap zone 生效
        String[][] readers = {
            { "com.tencent.weread.eink", "com.tencent.weread.ReaderFragmentActivity" },   // 真实的阅读页（#645）
            { "com.tencent.weread.eink", "com.tencent.weread.reader.ReaderActivity" },
            { "com.tencent.weread", "com.tencent.weread.reader.WeReadReaderActivity" },
            { "com.qidian.QDReader", "com.qidian.QDReader.ui.activity.QDBookReaderActivity" },
            { "com.dragon.read", "com.dragon.read.reader.ReaderActivity" },
            { "com.duokan.reader", "com.duokan.reader.DkReaderActivity" },
            { "io.legado.app.release", "io.legado.app.ui.book.read.ReadBookActivity" },
            { "com.flyersoft.moonreader", "com.flyersoft.moonreader.ActivityTxt" },
            { "com.chaozh.iReader", "com.chaozh.iReader.ui.activity.ReaderActivity" },
            { "org.koreader.launcher", "org.koreader.launcher.MainActivity" },
            { "org.koreader.launcher.fdroid", "org.koreader.launcher.MainActivity" },
        };
        for (String[] p : readers) ok(!TapZoneRules.nonReaderActivity(p[0], p[1]), "reader keeps tapzone: " + p[0] + "/" + p[1]);

        System.out.println(fail == 0 ? "TapZoneRulesTest: ok" : "TapZoneRulesTest: " + fail + " failed");
        System.exit(fail == 0 ? 0 : 1);
    }
}
