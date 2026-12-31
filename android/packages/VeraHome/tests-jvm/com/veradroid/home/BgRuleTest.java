package com.veradroid.home;

import java.io.FileInputStream;
import java.io.InputStreamReader;

/** R57 / #449：清后台和切换器“全部关闭”共用的 BgRule。参数：en.txt ja.txt（查句式能不能翻）。 */
public class BgRuleTest {
    static int fail = 0;
    static void check(boolean ok, String what) { if (!ok) { System.out.println("FAIL " + what); fail = 1; } }

    public static void main(String[] a) throws Exception {
        // ---- 哪些算可以清的后台应用
        check(BgRule.judge("com.zhangyue.read.iReader.eink", "com.tencent.weread.eink", true, false, false) == BgRule.CLEAN, "后台的掌阅可以清");
        check(BgRule.judge("com.tencent.weread.eink", "com.tencent.weread.eink", true, false, false) == BgRule.FRONT, "前台的不清");
        check(BgRule.judge("com.tencent.weread.eink", null, true, false, false) == BgRule.CLEAN, "在桌面上（没有前台应用）都能清");
        check(BgRule.judge("com.veradroid.ime", null, false, false, false) == BgRule.NOT_USER, "输入法 / 系统应用不清");
        check(BgRule.judge("a.b", null, true, true, false) == BgRule.KEEP, "保持后台的不清");
        check(BgRule.judge("a.b", null, true, false, true) == BgRule.FG_SERVICE, "前台服务的不清");
        check(BgRule.judge("a.b", null, true, true, true) == BgRule.KEEP, "保持后台优先于前台服务（日志原因）");
        check(BgRule.judge(null, null, true, false, false) == BgRule.NOT_USER, "空包名");
        check(BgRule.judge("", null, true, false, false) == BgRule.NOT_USER, "空串包名");

        // ---- 进程状态：#449 的根因——普通后台服务（SERVICE = 300）以前算“在用”，现在照清
        check(BgRule.mayEnd(300, false), "普通后台服务（IMPORTANCE_SERVICE）可以结束");
        check(BgRule.mayEnd(400, false), "后台 / 缓存进程可以结束");
        check(!BgRule.mayEnd(200, false), "还看得见（VISIBLE）的先不动");
        check(!BgRule.mayEnd(130, false), "可感知（PERCEPTIBLE，前台服务）不动");
        check(!BgRule.mayEnd(100, false), "前台不动");
        check(BgRule.mayEnd(200, true), "切换器里用户点的关闭：任务已拿掉，不看可见");

        // ---- 清没清掉按进程号：粘性服务被系统重新拉起（新进程号）也算清掉了
        java.util.Set<Integer> b = new java.util.HashSet<Integer>(java.util.Arrays.asList(20589, 20615));
        check(BgRule.ended(b, new java.util.HashSet<Integer>(java.util.Arrays.asList(22099, 22128))), "进程号全换了 = 清掉了（微信读书 :seg 被重新拉起）");
        check(BgRule.ended(b, new java.util.HashSet<Integer>()), "进程都没了 = 清掉了");
        check(!BgRule.ended(b, new java.util.HashSet<Integer>(java.util.Arrays.asList(20615, 22099))), "还剩一个原来的进程 = 没清掉");
        check(!BgRule.ended(new java.util.HashSet<Integer>(), new java.util.HashSet<Integer>()), "动手前就没有进程的不算");

        // ---- 可用内存
        String m41 = "MemTotal:         493696 kB\nMemFree:           31652 kB\nMemAvailable:     175036 kB\nBuffers:           10436 kB\nCached:           202388 kB\n";
        long[] r = BgRule.meminfo(m41);
        check(r[0] == 170 && r[1] == 482, "imx41 诊断包的 meminfo → 170 / 482 MB，得到 " + r[0] + " / " + r[1]);
        check("可用内存 170 MB / 共 482 MB".equals(BgRule.memLine(m41)), "memLine 格式：" + BgRule.memLine(m41));
        String m30 = "MemTotal:         262144 kB\nMemFree:           20480 kB\nBuffers:           10240 kB\nCached:            71680 kB\n";
        r = BgRule.meminfo(m30);
        check(r[0] == 100 && r[1] == 256, "3.0 老内核没有 MemAvailable：MemFree + Buffers + Cached");
        check("".equals(BgRule.memLine("")) && "".equals(BgRule.memLine(null)), "读不出 meminfo → 空串（整行不显示）");

        // ---- 结果一句话
        check("后台没有可以清理的应用".equals(BgRule.cleanMsg(0, 0, 0)), "没有可清的");
        check(BgRule.cleanMsg(0, 2, 0).startsWith("2 个后台应用正在使用"), "有但都在用：不再说“没有可以清理的”");
        check("已清理 2 个应用，释放约 150 MB".equals(BgRule.cleanMsg(2, 0, 150)), "清掉两个");
        check(BgRule.cleanMsg(1, 1, 80).contains("1 个正在使用的留下"), "部分留下");

        // ---- 词条：每句都能翻成英文 / 日文
        String[] lines = { BgRule.memLine(m41), BgRule.cleanMsg(0, 0, 0), BgRule.cleanMsg(0, 2, 0), BgRule.cleanMsg(2, 0, 150), BgRule.cleanMsg(1, 1, 80),
            "2 个正在使用", "没有后台应用", "已清理 2 个" };
        for (String f : a) {
            I18nTable t = new I18nTable();
            InputStreamReader rd = new InputStreamReader(new FileInputStream(f), "UTF-8");
            try { t.load(rd); } finally { rd.close(); }
            for (String s : lines) {
                String tr = t.lookup(s);
                check(tr != null && !tr.equals(s), f + ": 翻不出 " + s + " → " + tr);
                if (f.endsWith("en.txt")) check(tr != null && !I18nTable.hasCjk(tr), f + ": 英文里还有中文：" + s + " → " + tr);
            }
        }
        System.out.println(fail == 0 ? "BgRuleTest: ok" : "BgRuleTest: FAILED");
        System.exit(fail);
    }
}
