package com.veradroid.home;

/**
 * 书库里一本书存进索引（libidx）的那部分字段。单独成一个纯 Java 的类，索引的读写（{@link LibRules#encode} / {@link LibRules#decode}）
 * 就能在电脑上测（tests-jvm/LibFilterTest：新版写的索引旧版能读、旧版写的新版能读）。阅读进度、一摞之类不存索引的在 Lib.Book 里。
 */
class LibEntry {
    final String path;
    String title, author = "";
    long mtime, size;
    boolean noCover;      // 生成过，确实没有封面（TXT 等）
    // R24：书里写的书名 / 作者（BookMeta 读出、判断过能用的；不能用是空串）。metaDone = 这个版本的解析做过了
    String metaTitle = "", metaAuthor = "";
    boolean metaDone;
    // R39：书里写的系列名、卷号（EPUB / FB2 / CBZ 元数据，原样文字）；seriesDone = 按这一版读过了（存在索引里，打开书架不再解析）
    String series = "", seriesIdx = "";
    boolean seriesDone;
    /** 书名规则的结果缓存：hitFor 是算的时候的书名（书名变了重算），hit 为 null = 认不出。也存在索引里。 */
    String hitFor;
    Series.Hit hit;

    LibEntry(String p) { path = p; title = fileTitle(); }

    /** 文件名去掉扩展名（和 File.getName() 一样按最后一个 / 切）。 */
    String fileTitle() {
        String n = path.substring(path.lastIndexOf('/') + 1);
        int dot = n.lastIndexOf('.');
        return dot > 0 ? n.substring(0, dot) : n;
    }
}
