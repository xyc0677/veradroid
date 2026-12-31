package com.veradroid.home;

import java.util.List;

/** “阅读应用”默认名单补齐（R64 / #463）：没改过的用户直接用新默认；改过的只补新默认项，自己删掉的不加回。 */
public class ReaderListTest {
    static int fails;
    static void eq(Object a, Object b, String what) {
        if (a == null ? b != null : !a.equals(b)) { fails++; System.out.println("FAIL " + what + ": [" + a + "] != [" + b + "]"); }
        else System.out.println("ok " + what);
    }

    public static void main(String[] args) {
        String D = ReaderList.DEFAULT;
        eq(ReaderList.split(D).contains("app.reeden.eink"), true, "default has Reeden");
        eq(ReaderList.split(ReaderList.V1).contains("app.reeden.eink"), false, "V1 frozen without Reeden");
        eq(D.startsWith(ReaderList.V1 + ","), true, "new defaults only appended after V1");
        eq(ReaderList.split(D).size(), ReaderList.split(ReaderList.V1).size() + 1, "exactly one new default");

        // 没改过名单：不迁移
        eq(ReaderList.needsMigrate(null, null, D), false, "never edited -> no migrate");
        // R64 前改过名单（没有 seen）：要迁移，补 Reeden，用户删掉的微信读书手机版不加回，用户自加的保留
        String old = "com.tencent.weread.eink,org.koreader.launcher,com.example.myreader";
        eq(ReaderList.needsMigrate(old, null, D), true, "edited before R64 -> migrate");
        String m = ReaderList.migrate(old, null, D);
        eq(m, old + ",app.reeden.eink", "old user gets only Reeden appended");
        List<String> ml = ReaderList.split(m);
        eq(ml.contains("com.tencent.weread"), false, "removed default not re-added");
        eq(ml.contains("com.example.myreader"), true, "user's own app kept");
        // 迁移一次以后 seen = 当前默认：再跑不变；用户又删掉 Reeden 也不会再补回
        eq(ReaderList.needsMigrate(m, D, D), false, "after migrate -> stable");
        String noReeden = "com.tencent.weread.eink,org.koreader.launcher";
        eq(ReaderList.needsMigrate(noReeden, D, D), false, "user removed Reeden after seeing it -> stays removed");
        eq(ReaderList.migrate(noReeden, D, D), noReeden, "migrate with seen=current is a no-op");
        // 已经手动加过 Reeden 的老用户：不重复
        String has = "app.reeden.eink,com.tencent.weread.eink";
        eq(ReaderList.migrate(has, null, D), has, "no duplicate when user already added it");
        // 用户清空了名单（空串）：仍算改过，补新默认项
        eq(ReaderList.migrate("", null, D), "app.reeden.eink", "empty saved list gets only new default");
        // 以后再加默认项：seen 是上一版默认，只补更新的那项
        String D3 = D + ",com.future.reader";
        eq(ReaderList.migrate(noReeden, D, D3), noReeden + ",com.future.reader", "next version only adds its own new item");
        eq(ReaderList.split(" a, ,b,a ").toString(), "[a, b]", "split trims, skips blanks and dups");

        if (fails > 0) { System.out.println(fails + " FAILED"); System.exit(1); }
        System.out.println("ReaderListTest: all passed");
    }
}
