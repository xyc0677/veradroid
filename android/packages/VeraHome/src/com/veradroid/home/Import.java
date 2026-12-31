package com.veradroid.home;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * 导书（批 A）的 Android 一侧：账号库、下载队列单例、队列变化通知页面、读完自动归档的时机。
 * 账号和队列都放在 VeraHome 私有目录 /data/user_de/0/com.veradroid.home/files/remote（700 / 600）。
 * 半截文件放 Books/.vddl（隐藏目录，书库不扫），和成品同一个分区，下完直接改名。
 */
final class Import {
    private Import() { }

    private static RemoteAccounts accounts;
    private static DlQueue queue;
    private static Context app;
    private static final Handler UI = new Handler(Looper.getMainLooper());
    private static final List<Runnable> listeners = new ArrayList<Runnable>();
    private static boolean posted;

    /** 应用 Context（VeraApp.onCreate 之后才有；A2 的书库封面兜底用）。 */
    static Context app() { return app; }

    static File dir(Context c) {
        Context d = c.getApplicationContext() != null ? c.getApplicationContext() : c;
        try { d = d.createDeviceProtectedStorageContext(); } catch (Throwable ignored) { }
        return new File(d.getFilesDir(), "remote");
    }

    /** VeraApp.onCreate 调一次：上次没下完的接着下；回到书库时按需自动归档。 */
    static void init(Application a) {
        app = a;
        a.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            @Override public void onActivityCreated(Activity x, Bundle b) { }
            @Override public void onActivityDestroyed(Activity x) { }
            @Override public void onActivityResumed(Activity x) {
                if (x instanceof HomeActivity) {
                    try {
                        // 回桌面时书还开着（#732）：只有它自己读完了、要被移走时才先关掉，别的书照常归档
                        if (Lib.autoArchiveOn(x)) ReaderActivity.closeFinished();
                        int n = Lib.autoArchive(x);
                        if (n > 0) VeraToast.show(x, L.f("已把 {0} 本读完的书移到“已读完”文件夹", n));
                    } catch (Throwable ignored) { }
                }
            }
            @Override public void onActivityStarted(Activity x) { }
            @Override public void onActivityPaused(Activity x) { }
            @Override public void onActivityStopped(Activity x) { }
            @Override public void onActivitySaveInstanceState(Activity x, Bundle b) { }
        });
        UI.postDelayed(new Runnable() { @Override public void run() {
            new Thread(new Runnable() { @Override public void run() { try { queue(app).resume(); } catch (Throwable ignored) { } } }, "DlResume").start();
        } }, 20000);   // 开机后过一会儿再续，不和开机抢
    }

    static synchronized RemoteAccounts accounts(Context c) {
        if (accounts == null) accounts = new RemoteAccounts(dir(c));
        return accounts;
    }

    static synchronized DlQueue queue(Context c) {
        if (queue != null) return queue;
        final Context ac = c.getApplicationContext();
        if (app == null) app = ac;
        queue = new DlQueue(dir(ac), new File(Transfer.BOOKS, ".vddl"), new DlQueue.Env() {
            @Override public RemoteFs fs(String src) throws IOException {
                if (ImportSources.URL.equals(src)) return new ImportSources.Url();
                if (ImportSources.LOCAL.equals(src)) return new ImportSources.Local(new File(LOCAL_ROOT));
                RemoteAccounts.Account a = accounts(ac).get(src);
                if (a == null) throw new MiniHttp.AuthException("这个账号已经删了");
                return a.open();
            }
            @Override public File target(DlQueue.Task t) { return Transfer.uniqueFile(new File(Transfer.BOOKS), t.name); }
            @Override public String finished(DlQueue.Task t, File f) {
                String title = "";
                try { if (Lib.isBook(f.getName())) { String[] m = Lib.readMeta(f); if (m != null && m[0] != null) title = m[0]; } } catch (Throwable ignored) { }
                try { Lib.scan(ac, 0); } catch (Throwable ignored) { }
                return title;
            }
            @Override public void changed() { fire(); }
        });
        return queue;
    }

    /** 本机文件夹导入的根：内部存储（含 Download、Kindle 书库挂进来的 KindleLibrary）。 */
    static final String LOCAL_ROOT = "/data/media/0";

    static void addListener(Runnable r) { synchronized (listeners) { if (!listeners.contains(r)) listeners.add(r); } }
    static void removeListener(Runnable r) { synchronized (listeners) { listeners.remove(r); } }

    /** 队列有变化：合并到主线程一次（墨水屏别每 KB 刷一次，DlQueue 自己已经 1 秒一次）。 */
    private static void fire() {
        synchronized (listeners) { if (posted) return; posted = true; }
        UI.post(new Runnable() { @Override public void run() {
            List<Runnable> ls;
            synchronized (listeners) { posted = false; ls = new ArrayList<Runnable>(listeners); }
            for (Runnable r : ls) try { r.run(); } catch (Throwable ignored) { }
        } });
    }

    static String size(long b) {
        if (b < 0) return "";
        if (b >= 1048576) return (b * 10 / 1048576) / 10.0 + " MB";
        return Math.max(1, b / 1024) + " KB";
    }

    /** 能下载的：书和常见文档 / 漫画包；安装包、脚本不下（链接和云盘里都可能有）。 */
    static boolean downloadable(String name) {
        String x = RemoteFs.Paths.ext(name);
        if (x.equals("apk") || x.equals("sh") || x.equals("so") || x.equals("bin")) return false;
        return true;
    }
}
