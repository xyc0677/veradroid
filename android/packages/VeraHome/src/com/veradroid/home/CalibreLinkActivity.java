package com.veradroid.home;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.StatFs;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;

import java.io.File;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * “Calibre 无线连接”页（批 A2）：在电脑上的 calibre 里点“连接/共享 → 启动无线设备连接”，这里点“查找并连接”，
 * calibre 就把这台 Kindle 当成一台设备：发书直接进书库（Books/Calibre/作者/书名.epub），书单和已读状态回报给 calibre，
 * calibre 里删设备上的书时这里先问一次。连接在后台线程里（离开这页也连着），协议在 {@link CalibreLink}。
 * <p>
 * 安卓在容器里走 slirp 用户态 NAT，UDP 广播出不去：自动查找除了广播，还按 Kindle 的局域网地址（宿主 status 的 lanip）
 * 把同网段 254 个地址的 54982 端口挨个问一遍（calibre 回的是单播，NAT 能收到）。找不到时可以手动填电脑的地址和端口。
 */
public class CalibreLinkActivity extends ImportBase {

    // ------------------------------------------------------------------ 连接（进程内单例）

    static final class Link {
        static final Handler UI = new Handler(Looper.getMainLooper());
        static Context app;
        static CalibreLink.Store store;
        static volatile CalibreLink.Session session;
        static volatile String state = "", detail = "";
        static volatile boolean busy;
        static volatile CalibreLinkActivity front;
        static final List<String> log = new ArrayList<String>();
        // 等用户回答“删不删”
        static volatile CountDownLatch askLatch;
        static volatile boolean askAnswer;
        static volatile List<CalibreLink.Book> askBooks;

        static synchronized CalibreLink.Store store(Context c) {
            if (store == null) {
                app = c.getApplicationContext();
                store = new CalibreLink.Store(new File(Import.dir(c), "calibre"), new File(Transfer.BOOKS, "Calibre"));
                privDir(store.dir);
            }
            return store;
        }

        static boolean connected() { CalibreLink.Session s = session; return s != null && s.connected(); }

        static void note(String s) {
            synchronized (log) { log.add(0, s); while (log.size() > 8) log.remove(log.size() - 1); }
        }

        static void changed() {
            UI.post(new Runnable() { @Override public void run() { CalibreLinkActivity a = front; if (a != null && !a.isFinishing()) a.render(); } });
        }

        static void connect(final Context c, final String host, final int port) {
            if (busy || connected()) return;
            busy = true;
            synchronized (log) { log.clear(); }  // “这次连接”只列这一次的
            state = L.f("正在连接 {0}:{1}…", host, port);
            changed();
            final CalibreLink.Store st = store(c);
            new Thread(new Runnable() { @Override public void run() {
                CalibreLink.Options o = options(c);
                CalibreLink.Session s = new CalibreLink.Session(st, env(c), o);
                try {
                    s.connect(host, port, 10000);
                    session = s;
                    busy = false;
                    state = L.f("已连上 calibre（{0}）", host);
                    saveLast(c, host, port);
                    changed();
                    s.run(15 * 60 * 1000);
                    if (s.badPassword) state = L.t("calibre 说密码不对：在这页“密码”里改成 calibre 里设的那个");
                    else state = s.received + s.deleted > 0 ? L.f("已断开。这次收到 {0} 本，删了 {1} 本", s.received, s.deleted) : L.t("已断开");
                } catch (Throwable t) {
                    state = L.t("连接失败：") + (t.getMessage() == null ? t.getClass().getSimpleName() : L.t(t.getMessage()));
                } finally {
                    busy = false;
                    session = null;
                    changed();
                }
            } }, "CalibreLink").start();
        }

        static void disconnect() {
            CalibreLink.Session s = session;
            if (s != null) s.close();
        }

        static CalibreLink.Options options(Context c) {
            SharedPreferences p = Store.prefs(c, "calibre");
            CalibreLink.Options o = new CalibreLink.Options();
            o.password = password(c);
            o.readColumn = p.getString("readCol", "").trim();
            o.readDateColumn = p.getString("readDateCol", "").trim();
            o.deviceName = "Kindle (VeraDroid)";
            try { o.appVersion = c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName; } catch (Throwable ignored) { }
            return o;
        }

        static void saveLast(Context c, String host, int port) {
            Store.prefs(c, "calibre").edit().putString("host", host).putInt("port", port).apply();
        }

        static CalibreLink.Env env(final Context c) {
            final Context ac = c.getApplicationContext();
            return new CalibreLink.Env() {
                @Override public long freeSpace() {
                    try { StatFs s = new StatFs(Transfer.BOOKS); return s.getAvailableBytes(); } catch (Throwable t) { return -1; }
                }
                @Override public long totalSpace() {
                    try { StatFs s = new StatFs(Transfer.BOOKS); return s.getTotalBytes(); } catch (Throwable t) { return 0; }
                }
                @Override public boolean isRead(File f) { return Store.prefs(ac, "reader").getBoolean("d:" + f.getAbsolutePath(), false); }
                @Override public long lastRead(File f) { return Store.prefs(ac, "reader").getLong("r:" + f.getAbsolutePath(), 0); }
                @Override public void setRead(final File f, final boolean read) {
                    UI.post(new Runnable() { @Override public void run() {
                        for (Lib.Book b : new ArrayList<Lib.Book>(Lib.all())) if (b.file.equals(f)) { Lib.markDone(ac, b, read); return; }
                        Store.prefs(ac, "reader").edit().putBoolean("d:" + f.getAbsolutePath(), read).apply();
                    } });
                }
                @Override public boolean confirmDelete(List<CalibreLink.Book> books) { return ask(ac, books); }
                @Override public void event(int kind, String text, int a, int b) {
                    switch (kind) {
                        case CalibreLink.EV_CONNECTED: if (text.length() > 0) detail = L.f("calibre 书库：{0}", text); break;
                        case CalibreLink.EV_RECEIVING: detail = L.f("正在接收第 {0}/{1} 本：{2}", a, b, text); break;
                        case CalibreLink.EV_PROGRESS: detail = L.f("正在接收：{0}（{1}%）", text, a); break;
                        case CalibreLink.EV_RECEIVED: detail = L.f("收到第 {0}/{1} 本：{2}", a, b, text); note(L.t("收到：") + text); break;
                        case CalibreLink.EV_DELETED: detail = "kept".equals(text) ? L.f("calibre 要删 {0} 本，按你的选择留在了书库里", b) : L.f("按 calibre 的要求删了 {0} 本", a); note(detail); break;
                        case CalibreLink.EV_MESSAGE: detail = L.t("calibre：") + text; note(detail); break;
                        case CalibreLink.EV_CLOSED: detail = ""; break;
                    }
                    changed();
                }
                @Override public void received(File f, CalibreLink.Book b) {
                    UI.post(new Runnable() { @Override public void run() { try { Lib.scan(ac, 0); } catch (Throwable ignored) { } } });
                }
                @Override public void libraryChanged() {
                    UI.post(new Runnable() { @Override public void run() { try { Lib.scan(ac, 0); } catch (Throwable ignored) { } } });
                }
            };
        }

        /** calibre 要删书：在页面上问；页面没开着就把它叫出来问。90 秒没人回答当“不删”（文件留着）。 */
        static boolean ask(Context ac, List<CalibreLink.Book> books) {
            askBooks = books;
            askAnswer = false;
            CountDownLatch l = new CountDownLatch(1);
            askLatch = l;
            UI.post(new Runnable() { @Override public void run() {
                CalibreLinkActivity a = front;
                if (a != null && !a.isFinishing()) a.askDelete();
                else {
                    Intent i = new Intent(app, CalibreLinkActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION).putExtra("ask", true);
                    try { app.startActivity(i); } catch (Throwable ignored) { }
                }
            } });
            try { l.await(90, TimeUnit.SECONDS); } catch (InterruptedException ignored) { }
            askLatch = null;
            askBooks = null;
            changed();
            return askAnswer;
        }

        static void answer(boolean yes) {
            askAnswer = yes;
            CountDownLatch l = askLatch;
            if (l != null) l.countDown();
        }

        // 密码：calibre 那边设的，用户自己输入；AES-GCM 加密存在私有目录（同云盘账号的做法），不进设置备份
        static String password(Context c) {
            try {
                File d = store(c).dir, f = new File(d, "pass"), k = new File(d, "key");
                if (!f.isFile() || !k.isFile()) return "";
                return RemoteAccounts.decrypt(RemoteAccounts.readFile(k), new String(RemoteAccounts.readFile(f), "UTF-8").trim());
            } catch (Throwable t) { return ""; }
        }

        static void setPassword(Context c, String pw) throws Exception {
            File d = store(c).dir, f = new File(d, "pass"), k = new File(d, "key");
            d.mkdirs();
            if (pw == null || pw.length() == 0) { f.delete(); return; }
            if (!k.isFile() || k.length() != 32) RemoteAccounts.writePrivate(k, MiniHttp.random(32));
            RemoteAccounts.writePrivate(f, RemoteAccounts.encrypt(RemoteAccounts.readFile(k), pw).getBytes("UTF-8"));
        }
    }

    /** 书库封面兜底：calibre 发来的书文件里没封面（TXT、PDF 渲染失败…）时用 calibre 给的缩略图。只在后台线程调。 */
    static Bitmap thumb(Context c, File f) {
        try {
            if (!f.getAbsolutePath().startsWith(new File(Transfer.BOOKS, "Calibre").getAbsolutePath() + "/")) return null;
            CalibreLink.Store st = Link.store(c);
            CalibreLink.Book b = st.byFile(f);
            File t = b == null ? null : st.thumb(b);
            if (t == null || !t.isFile()) return null;
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inPreferredConfig = Bitmap.Config.RGB_565;
            return BitmapFactory.decodeFile(t.getAbsolutePath(), o);
        } catch (Throwable e) { return null; }
    }

    // ------------------------------------------------------------------ 页面

    static void open(Context c) {
        c.startActivity(new Intent(c, CalibreLinkActivity.class).addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION));
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Link.store(this);
        frame("Calibre 无线连接", null);
        action("手动连接", false, new View.OnClickListener() { @Override public void onClick(View v) { manual(); } });
        action("查找并连接", true, new View.OnClickListener() { @Override public void onClick(View v) {
            if (Link.connected()) Link.disconnect(); else find();
        } });
        finishFrame("Calibre wireless");
        render();
        if (getIntent().getBooleanExtra("ask", false)) ui.post(new Runnable() { @Override public void run() { askDelete(); } });
    }

    @Override protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        if (i.getBooleanExtra("ask", false)) askDelete();
    }

    @Override protected void onResume() {
        super.onResume();
        Link.front = this;
        render();
        if (Link.askLatch != null) askDelete();
    }

    @Override protected void onPause() {
        if (Link.front == this) Link.front = null;
        super.onPause();
    }

    private boolean asking;

    void askDelete() {
        final List<CalibreLink.Book> bs = Link.askBooks;
        if (bs == null || asking || isFinishing()) return;
        asking = true;
        StringBuilder t = new StringBuilder();
        for (int i = 0; i < bs.size() && i < 8; i++) t.append("\n· ").append(bs.get(i).title);
        if (bs.size() > 8) t.append("\n…");
        new VeraDialog.Builder(this).title("calibre 要删除书")
            .message(L.f("calibre 要从这台 Kindle 上删除 {0} 本书：", bs.size()) + t + "\n\n" + L.t("选“留着”：书留在书库里，只是不再归 calibre 管。"))
            .negative("留着", new Runnable() { @Override public void run() { asking = false; Link.answer(false); render(); } })
            .positive("删除", new Runnable() { @Override public void run() { asking = false; Link.answer(true); render(); } }).show();
    }

    void render() {
        list.removeAllViews();
        boolean on = Link.connected();
        String st = Link.state.length() > 0 ? Link.state : L.t("在电脑上的 calibre 里点“连接/共享 → 启动无线设备连接”，再点下面的“查找并连接”。");
        if (on && Link.detail.length() > 0) st += "\n" + Link.detail;
        status.setText(st);
        if (actions.getChildCount() >= 3) ((android.widget.TextView) actions.getChildAt(2)).setText(L.t(on ? "断开" : Link.busy ? "正在连接…" : "查找并连接"));

        section("连接");
        SharedPreferences p = Store.prefs(this, "calibre");
        final String host = p.getString("host", "");
        final int port = p.getInt("port", CalibreLink.DEFAULT_PORT);
        if (on) {
            row("断开连接", L.t("calibre 里也可以点“断开设备”"), null, new View.OnClickListener() { @Override public void onClick(View v) { Link.disconnect(); } }, null);
        } else if (host.length() > 0) {
            row(L.f("连接上次的 {0}:{1}", host, port), "电脑地址变了就用“查找并连接”", null, new View.OnClickListener() {
                @Override public void onClick(View v) { Link.connect(CalibreLinkActivity.this, host, port); }
            }, null);
        }
        final boolean hasPw = Link.password(this).length() > 0;
        row("密码", hasPw ? "已设（和 calibre 里“无线设备连接”设的密码一致才能连上）" : "calibre 里没设密码就空着", null, new View.OnClickListener() {
            @Override public void onClick(View v) { editPassword(); }
        }, null);
        final String col = p.getString("readCol", "");
        row("同步“已读”", col.length() > 0 ? L.f("calibre 的列：{0}（是/否 类型）", col) : "没设：填 calibre 里一个“是/否”自定义列的查找名，如 #read", null, new View.OnClickListener() {
            @Override public void onClick(View v) { editReadCol(); }
        }, null);

        synchronized (Link.log) {
            if (!Link.log.isEmpty()) {
                section("这次连接");
                for (String s : Link.log) para(s);
            }
        }

        CalibreLink.Store store = Link.store(this);
        List<CalibreLink.Book> bs = store.snapshot();
        section(L.f("calibre 发来的书（{0}）", bs.size()));
        if (bs.isEmpty()) para("还没有。在 calibre 里选中书 → “发送到设备”。书放在书库的 Calibre 文件夹里。");
        for (int i = bs.size() - 1; i >= 0 && i >= bs.size() - 60; i--) {
            final CalibreLink.Book b = bs.get(i);
            String sub = b.author();
            if (b.seriesLabel().length() > 0) sub += (sub.length() > 0 ? " · " : "") + b.seriesLabel();
            final File f = store.file(b);
            if (!f.isFile()) sub = L.t("（文件已不在）") + sub;
            row(b.title.length() > 0 ? b.title : f.getName(), sub, null, new View.OnClickListener() {
                @Override public void onClick(View v) { openBook(f); }
            }, null);
        }
        section("说明");
        para("· 两边要在同一个 Wi-Fi。calibre 默认端口 9090；电脑防火墙要放行 calibre。\n· 发来的书进书库的 Calibre 文件夹，书名、作者、系列、封面用 calibre 的。\n· calibre 读取设备书单时会带上“已读”状态；设了同步列，两边的已读会互相同步。\n· 在 calibre 里删设备上的书，这里会先问你。\n· Kindle 回到原生系统或睡眠时连接会断，回来后再连一次。");
    }

    private void openBook(File f) {
        for (Lib.Book b : new ArrayList<Lib.Book>(Lib.all())) if (b.file.equals(f)) { Lib.open(this, b); return; }
        VeraToast.show(this, f.isFile() ? "书库还在整理，稍等再点" : "这本书的文件已经不在了");
        try { Lib.scan(this, 0); } catch (Throwable ignored) { }
    }

    private void find() {
        if (Link.busy) return;
        status.setText(L.t("正在局域网里找 calibre…（大约 5 秒）"));
        new Thread(new Runnable() { @Override public void run() {
            List<CalibreLink.Server> got = new ArrayList<CalibreLink.Server>();
            String err = null;
            try {
                List<InetAddress> to = new ArrayList<InetAddress>();
                to.add(InetAddress.getByName("255.255.255.255"));
                List<CalibreLink.Server> b = CalibreLink.discover(to, CalibreLink.BROADCAST_PORTS, 1500);
                got.addAll(b);
                if (got.isEmpty()) {
                    // 容器在 NAT 后面，广播出不去：问同网段每个地址（只问默认的 54982 端口）
                    Map<String, String> s = HostLink.kv(HostLink.CTL + "status");
                    String lan = s.get("lanip");
                    if (lan == null || lan.length() == 0) lan = s.get("ip");
                    if (lan != null && lan.matches("\\d+\\.\\d+\\.\\d+\\.\\d+") && !lan.startsWith("10.168.77.")) {
                        String pre = lan.substring(0, lan.lastIndexOf('.') + 1);
                        List<InetAddress> all = new ArrayList<InetAddress>();
                        for (int i = 1; i < 255; i++) if (!(pre + i).equals(lan)) all.add(InetAddress.getByName(pre + i));
                        got.addAll(CalibreLink.discover(all, new int[] { CalibreLink.BROADCAST_PORTS[0] }, 3500));
                    }
                }
            } catch (Throwable t) { err = t.getMessage(); }
            final List<CalibreLink.Server> fs = got;
            final String e = err;
            ui.post(new Runnable() { @Override public void run() {
                if (isFinishing()) return;
                if (fs.isEmpty()) {
                    render();
                    new VeraDialog.Builder(CalibreLinkActivity.this).title("没找到 calibre")
                        .message(L.t("确认电脑上的 calibre 已经点了“连接/共享 → 启动无线设备连接”，两边在同一个 Wi-Fi。也可以手动填电脑的 IP 地址和端口（calibre 那个菜单里能看到）。")
                            + (e != null ? "\n\n" + e : ""))
                        .negative("取消", null).positive("手动连接", new Runnable() { @Override public void run() { manual(); } }).show();
                } else if (fs.size() == 1) {
                    Link.connect(CalibreLinkActivity.this, fs.get(0).host, fs.get(0).port);
                } else {
                    String[] names = new String[fs.size()];
                    for (int i = 0; i < names.length; i++) names[i] = fs.get(i).name + "  " + fs.get(i).host + ":" + fs.get(i).port;
                    new VeraDialog.Builder(CalibreLinkActivity.this).title("找到几台电脑，连哪台？").items(names, new VeraDialog.OnPick() {
                        @Override public void onPick(int w) { Link.connect(CalibreLinkActivity.this, fs.get(w).host, fs.get(w).port); }
                    }).negative("取消", null).show();
                }
            } });
        } }, "CalibreFind").start();
    }

    private void manual() {
        if (Link.connected() || Link.busy) return;
        SharedPreferences p = Store.prefs(this, "calibre");
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        final EditText host = field(box, "电脑的 IP 地址（如 192.168.1.20）", p.getString("host", ""), false);
        final EditText port = field(box, "端口（calibre 默认 9090）", String.valueOf(p.getInt("port", CalibreLink.DEFAULT_PORT)), false);
        new VeraDialog.Builder(this).title("手动连接 calibre").view(box).negative("取消", null).positive("连接", new Runnable() { @Override public void run() {
            String h = host.getText().toString().trim();
            int pt;
            try { pt = Integer.parseInt(port.getText().toString().trim()); } catch (NumberFormatException e) { pt = -1; }
            if (h.length() == 0 || !h.matches("[A-Za-z0-9.\\-:\\[\\]]+") || pt <= 0 || pt > 65535) { VeraToast.show(CalibreLinkActivity.this, "地址或端口不对"); return; }
            Link.connect(CalibreLinkActivity.this, h, pt);
        } }).show();
    }

    /** 目录只给自己（700）。注意不能用 RemoteAccounts.priv：那是给文件的（600），目录少了 x 就进不去、建不了文件。 */
    static void privDir(File d) {
        d.mkdirs();
        d.setReadable(false, false); d.setWritable(false, false); d.setExecutable(false, false);
        d.setReadable(true, true); d.setWritable(true, true); d.setExecutable(true, true);
    }

    private void editPassword() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        final EditText pw = field(box, "calibre 里设的密码（没有就空着）", Link.password(this), true);
        new VeraDialog.Builder(this).title("calibre 无线连接密码")
            .message("这是你在 calibre“无线设备连接”里自己设的密码，加密存在这台 Kindle 上。")
            .view(box).negative("取消", null).positive("保存", new Runnable() { @Override public void run() {
                try { Link.setPassword(CalibreLinkActivity.this, pw.getText().toString()); } catch (Exception e) { VeraToast.show(CalibreLinkActivity.this, e.getMessage()); }
                render();
            } }).show();
    }

    private void editReadCol() {
        final SharedPreferences p = Store.prefs(this, "calibre");
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        final EditText c = field(box, "“已读”列的查找名（如 #read，空 = 不同步）", p.getString("readCol", ""), false);
        final EditText d = field(box, "“读完日期”列（可空，日期类型，如 #read_date）", p.getString("readDateCol", ""), false);
        new VeraDialog.Builder(this).title("和 calibre 同步已读")
            .message("calibre 里先建一个“是/否”类型的自定义列。下次连接时生效。")
            .view(box).negative("取消", null).positive("保存", new Runnable() { @Override public void run() {
                String a = c.getText().toString().trim(), b = d.getText().toString().trim();
                if ((a.length() > 0 && !a.startsWith("#")) || (b.length() > 0 && !b.startsWith("#"))) { VeraToast.show(CalibreLinkActivity.this, "自定义列的查找名以 # 开头"); return; }
                p.edit().putString("readCol", a).putString("readDateCol", b).apply();
                render();
            } }).show();
    }
}
