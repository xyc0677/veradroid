package com.veradroid.home;

import android.content.Context;

import java.util.List;

/**
 * 划线同步（功能清单 N4）的入口：阅读器保存笔记后调 push。批 F 起 flomo / Readwise 和 Memos、Joplin、纸间书摘一起走 NotesHub / NotesPush
 * （同一套“发过没有”的记录，prefs notes_sync，升级后发过的不会再发）。flomo 链接和 Readwise Token 还存在 prefs "home"（原来的键）；
 * 新目标的地址和令牌在 NotesHub.PREFS，只在本机。
 */
final class NotesSync {
    static final String FLOMO_KEY = "notes_flomo";
    static final String READWISE_KEY = "notes_readwise";

    private NotesSync() { }

    static boolean configured(Context c) { return NotesHub.anyAuto(c); }

    /** 读者刚保存了这本书的笔记：在后台把还没发过的发到开了自动推送的目标。 */
    static void push(Context ctx, String title, List<BookNotes.Entry> entries) {
        NotesHub.autoPush(ctx, BookNotes.pathOf(entries), title, entries);
    }
}
