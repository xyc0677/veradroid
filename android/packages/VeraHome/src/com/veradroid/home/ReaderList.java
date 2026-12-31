package com.veradroid.home;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * “阅读应用”默认名单和老用户补齐（纯 Java，JVM 测试 tests-jvm/ReaderListTest）。
 *
 * 用户在“首页卡片 → 继续阅读认哪些应用”里改过名单后，名单整份存进 blk_readers，以后默认名单再加新阅读器
 * （比如 R64 / #463 的 Reeden）他们就看不到。所以另记一份 blk_readers_seen：保存名单时“已经见过”的默认项。
 * 升级后只把“当前默认 − 已见过”的新默认项补进去；用户自己删掉的旧默认项已经见过，不会加回来。
 */
final class ReaderList {
    private ReaderList() { }

    /** R64 之前的默认名单：没有 blk_readers_seen 的老用户，按这份当作“已见过”。不要改它。 */
    static final String V1 = "com.tencent.weread.eink,com.tencent.weread,org.koreader.launcher,org.koreader.launcher.fdroid,com.flyersoft.moonreader,com.flyersoft.moonreaderp,"
        + "com.duokan.reader,com.duokan.einkreader,com.chaozh.iReaderFree,com.chaozh.iReader,com.zhangyue.read.iReader.eink,com.zhangyue.iReader.Eink,com.amazon.kindle,"
        + "com.dragon.read,com.jjwxc.reader,com.qidian.QDReader,com.kmxs.reader,com.jd.app.reader,com.jingdong.app.reader.campus,net.cpwxw.cpfiction,"
        + "com.douban.book.reader,com.shuqi.controller,com.qq.reader,com.ss.android.lark.read,com.tadu.android,org.geometerplus.zlibrary.ui.android,com.ireadercity,"
        + "io.legado.app.release,io.legado.ink,com.gedoor.monkeybook";

    /** 当前默认名单。以后再加默认项只往后面追加，老用户会自动补上。 */
    static final String DEFAULT = V1
        + ",app.reeden.eink";   // R64 / #463：Reeden 墨水屏版（应用商店和 appprofiles 里的包名）

    static final String KEY = "blk_readers";
    static final String SEEN_KEY = "blk_readers_seen";

    static List<String> split(String s) {
        List<String> l = new ArrayList<String>();
        if (s == null) return l;
        for (String x : s.split(",")) { x = x.trim(); if (x.length() > 0 && !l.contains(x)) l.add(x); }
        return l;
    }

    static String join(List<String> l) {
        StringBuilder b = new StringBuilder();
        for (String x : l) { if (b.length() > 0) b.append(','); b.append(x); }
        return b.toString();
    }

    /** 名单要不要补齐：用户没改过（saved == null）不用，默认名单就是最新的；已见过的就是当前默认也不用。 */
    static boolean needsMigrate(String saved, String seen, String defaults) {
        return saved != null && !defaults.equals(seen);
    }

    /**
     * 把 defaults 里没见过的项追加到用户名单末尾，返回新名单。seen 为 null（R64 前存的名单）按 V1 算。
     * 用户名单里已有的不重复加；用户删掉的旧默认项（在 seen 里）不加回。
     */
    static String migrate(String saved, String seen, String defaults) {
        List<String> out = split(saved);
        Set<String> was = new LinkedHashSet<String>(split(seen == null ? V1 : seen));
        for (String d : split(defaults)) if (!was.contains(d) && !out.contains(d)) out.add(d);
        return join(out);
    }
}
