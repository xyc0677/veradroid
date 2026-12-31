package com.veradroid.home;

import java.io.FileInputStream;
import java.io.InputStreamReader;

public class LangRuleTest {
    static int bad;
    static void eq(String what, String got, String want) {
        if (want == null ? got == null : want.equals(got)) return;
        bad++; System.out.println("FAIL " + what + ": want [" + want + "] got [" + got + "]");
    }
    public static void main(String[] a) throws Exception {
        eq("zh", LangRule.of("zh-Hant-TW"), "zh"); eq("null", LangRule.of(null), "zh"); eq("ja", LangRule.of("ja"), "ja"); eq("de", LangRule.of("de"), "en");
        // 跟随系统（中文）→ English → 日本語 → 跟随系统：回到 zh-CN
        eq("auto>en", LangRule.remember("auto", "en", "zh-CN"), "zh-CN");
        eq("en>ja keeps", LangRule.remember("en", "ja", "en-US"), null);
        eq("ja>auto", LangRule.remember("ja", "auto", "ja-JP"), null);
        eq("restore saved", LangRule.restoreTag("zh-CN", "en"), "zh-CN");
        // 老版本里选过、没记下来：按 Kindle 的语言，读不到 = 中文
        eq("restore kindle en", LangRule.restoreTag(null, "en"), "en-US"); eq("restore kindle ja", LangRule.restoreTag("", "ja"), "ja-JP");
        eq("restore none", LangRule.restoreTag(null, null), "zh-CN"); eq("restore zh", LangRule.restoreTag(null, "zh"), "zh-CN");
        // 走查 2.0.201 列的漏翻：真的词条文件里查得到，译文里没有剩下的中文原词
        String[] s = { "本周 45 分钟", "本周 3 小时 5 分", "本周 不足 1 分钟", "累计 12 小时 0 分 · 内置翻页 300 页", "本周 45 分钟 · 内置翻页 8 页", "今日 5 分钟",
            "仅本机统计（绑定账号后可开启同账号多台 Kindle 阅读互通）", "/书库/最近", "1 项", "12 项", "书和 Kindle 的设置都没有动", "已安装 VeraDroid 2.0.201", "已更新到 2.0.201",
            "数据、书架、绑定账号都保留", "当前：English。", "语言 · Language · 言語",
            "实验机型自检已完成\n请按一下电源键让 Kindle 休眠，几秒后再按一下唤醒；然后点“返回 Kindle”。结果在 USB 里的 veradroid/TEST-RESULT.txt" };
        for (String l : new String[] { "en", "ja" }) {
            I18nTable t = new I18nTable();
            t.load(new InputStreamReader(new FileInputStream(a[0] + "/" + l + ".txt"), "UTF-8"));
            for (String x : s) {
                String r = t.lookup(x);
                if (System.getenv("SHOW") != null) System.out.println(l + "  " + x + "  ->  " + r);
                if (r == null || r.equals(x)) { bad++; System.out.println("FAIL " + l + " no entry: " + x); }
                else if ("en".equals(l) && !x.startsWith("语言") && I18nTable.hasCjk(r)) { bad++; System.out.println("FAIL en still Chinese: " + r); }
                else if (r.contains("本周") || r.contains("分钟") || r.contains("累计")) { bad++; System.out.println("FAIL " + l + ": " + r); }
            }
            eq(l + " 1", t.lookup("1 项"), "en".equals(l) ? "1 item" : "1 件");
        }
        // 走查 2.0.202：句式抢走一半、代码里用 + 拼起来的几段常量
        String[] s2 = { "今日 1 分钟 · 累计 1 分钟", "WeRead · 今日 1 分钟 · 累计 2 小时 3 分",
            "开启后，VeraDroid 开机和每次从 Kindle 屏保醒来时先要输入 4–6 位数字密码。连续输错 5 次要等 30 秒，之后每错一次等待翻倍（最多 1 小时）。锁屏上的“回到 Kindle”、四角长按回 Kindle 和电源键不需要密码。",
            "忘了密码：用 USB 连电脑，在 Kindle 存储的 veradroid 文件夹里新建一个名为 reset-pin.txt 的文件（内容随意），拔线后再打开 VeraDroid（或从屏保醒来），密码就被清除，文件自动删掉。",
            "当前：没有壁纸（白底）。从内部存储的 VeraDroid/wallpaper、Pictures、Download 或 Kindle 的 documents 里选一张图；传书网页的“主题”页也能上传。转成灰度，只在主页（方块风格是“首页”标签）显示。",
            "回到 Kindle 的方式", "插上 USB 线时询问", "“USB”的结果（3）", "连接 Home-5G 失败：密码不对，路由器拒绝了连接，请重新输入。",
            "上次：2026-12-24 10:00 Books 搬到 Kindle 空间完成，12 个文件。", "上次：2026-12-24 10:00 扩大到 3.0 GB，成功。" };
        for (String l : new String[] { "en", "ja" }) {
            I18nTable t = new I18nTable();
            if ("ja".equals(l)) t.colon = "：";
            t.load(new InputStreamReader(new FileInputStream(a[0] + "/" + l + ".txt"), "UTF-8"));
            for (String x : s2) {
                String r = t.lookup(x);
                if (System.getenv("SHOW") != null) System.out.println(l + "  " + x + "  ->  " + r);
                if (r == null || r.equals(x)) { bad++; System.out.println("FAIL " + l + " no entry: " + x); }
                else if ("en".equals(l) ? I18nTable.hasCjk(r) : r.matches("(?s).*(分钟|小时|累计|没有|密码|开启|的方式|插上).*")) { bad++; System.out.println("FAIL " + l + " still Chinese: " + r); }
            }
            // 搜索结果的标签先各自翻好再拼，对话框还会再查一次：译文不能被再翻坏
            String lab = t.lookup("回到 Kindle 的方式") + "  ·  " + t.lookup("电源与休眠") + " › " + t.lookup("回到 Kindle"), again = t.lookup(lab);
            eq(l + " label twice", again == null ? lab : again, lab);
            // 书名这类翻不了的变量照旧留着，其余照翻
            String b = t.lookup("三体 · 今日 1 分钟 · 累计 2 小时 3 分");
            if (b == null || !b.startsWith("三体") || b.contains("分钟")) { bad++; System.out.println("FAIL " + l + " book: " + b); }
        }
        System.out.println(bad == 0 ? "LangRuleTest: ok" : "LangRuleTest: " + bad + " failed");
        if (bad > 0) System.exit(1);
    }
}
