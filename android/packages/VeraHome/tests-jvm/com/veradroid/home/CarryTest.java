package com.veradroid.home;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.file.Files;

/** Carry 的规则：老位置接过来、老版本（回退期间）写的更新也接上、删 / 挪两边一起做。java -cp … CarryTest <临时目录> */
public class CarryTest {
    static int fail = 0;
    static void ok(boolean c, String m) { System.out.println((c ? "ok   " : "FAIL ") + m); if (!c) fail++; }
    static void put(File f, String s) throws Exception {
        f.getParentFile().mkdirs(); FileOutputStream o = new FileOutputStream(f); o.write(s.getBytes("UTF-8")); o.close();
    }
    static String get(File f) throws Exception { return f.isFile() ? new String(Files.readAllBytes(f.toPath()), "UTF-8") : null; }

    public static void main(String[] a) throws Exception {
        File root = new File(a[0]), st = new File(root, "store"), old = new File(root, "old");
        st.mkdirs(); old.mkdirs();
        // 1. 升级：私有目录里的老笔记第一次用时接过来，老的那份留着（回退时老版本还读得到）
        put(new File(old, "book_notes/aa.json"), "[1]");
        File n = Carry.file(st, old, "book_notes/aa.json");
        ok("[1]".equals(get(n)), "old notes copied into the store on first use");
        ok(new File(old, "book_notes/aa.json").isFile(), "old copy kept for a rollback");
        ok(!new File(st, "book_notes/aa.json.carry.tmp").exists(), "no temp file left");
        // 2. 新版本写了以后，再用不会被老的覆盖
        put(n, "[1,2]"); n.setLastModified(System.currentTimeMillis() + 5000);
        ok("[1,2]".equals(get(Carry.file(st, old, "book_notes/aa.json"))), "newer store copy wins");
        // 3. 卸载重装 / 全新安装：私有目录没了，store 里的照样在
        new File(old, "book_notes/aa.json").delete();
        ok("[1,2]".equals(get(Carry.file(st, old, "book_notes/aa.json"))), "notes survive a wiped app data dir");
        // 4. 回退期间老版本在私有目录里写的（比 store 新）再升上来时接上
        File o = new File(old, "vocab.json"); put(o, "{\"w\":1}");
        File v = Carry.file(st, old, "vocab.json");
        put(o, "{\"w\":2}"); o.setLastModified(v.lastModified() + 10000);
        ok("{\"w\":2}".equals(get(Carry.file(st, old, "vocab.json"))), "edits made by the old version during a rollback are picked up");
        // 5. 删：两边都删，不会从私有目录“复活”
        put(new File(old, "book_notes/bb.json"), "[9]");
        Carry.file(st, old, "book_notes/bb.json");
        Carry.delete(st, old, "book_notes/bb.json");
        ok(!Carry.file(st, old, "book_notes/bb.json").exists(), "deleted notes do not come back from the old location");
        // 6. 挪：书改名，两边跟着改名
        put(new File(old, "book_notes/cc.json"), "[3]");
        Carry.file(st, old, "book_notes/cc.json");
        ok(Carry.move(st, old, "book_notes/cc.json", "book_notes/dd.json"), "move done");
        ok("[3]".equals(get(Carry.file(st, old, "book_notes/dd.json"))), "notes follow the renamed book");
        ok(!Carry.file(st, old, "book_notes/cc.json").exists(), "nothing left under the old name (store or old dir)");
        // 7. 挪到已经有笔记的名字：不覆盖
        put(new File(st, "book_notes/ee.json"), "[5]"); put(new File(st, "book_notes/ff.json"), "[6]");
        ok(!Carry.move(st, old, "book_notes/ee.json", "book_notes/ff.json") && "[6]".equals(get(new File(st, "book_notes/ff.json"))), "move never overwrites");
        System.out.println(fail == 0 ? "CarryTest: ok" : "CarryTest: " + fail + " failed");
        System.exit(fail == 0 ? 0 : 1);
    }
}
