package com.veradroid.home;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * 下载队列（批 A）：云盘（WebDAV / FTP）、粘贴的链接、本机文件夹导入共用。一次下一本，按顺序。
 *  - 断点续传：没下完的放在 partDir/<id>.part，下次（重试、重启后）从已有字节续（Range / REST）；服务器不支持续传就从头来。
 *  - 失败重试：网络类错误自动再试 {@link #AUTO_TRIES} 次（间隔 5 s、10 s…）；密码错不重试；之后用户可点“重试”。
 *  - 后台继续：工作线程在 VeraHome 进程里，离开页面照样下；队列存在私有目录，进程重启后 {@link #resume()} 接着下。
 *  - 下完：改名到目标文件夹（同名加序号），交给 Env.finished（进书库、读书名），任务里记下书名给页面显示。
 * 纯 Java（tests-jvm 用假服务器测），和 Android 的接口都在 Env 里。
 */
final class DlQueue {
    static final int WAIT = 0, RUN = 1, DONE = 2, FAIL = 3;
    static int AUTO_TRIES = 3;
    static long RETRY_MS = 5000;

    static final class Task {
        String id = "", src = "", path = "", name = "", out = "", title = "", err = "";
        long size = -1, done;
        int state = WAIT, tries;
        volatile boolean cancel;
        long bps;
        String stateText() {
            switch (state) {
                case RUN: return "下载中";
                case DONE: return "已完成";
                case FAIL: return "失败";
                default: return "等待中";
            }
        }
    }

    interface Env {
        /** 按任务的 src 打开来源（账号 id / "url" / "local"）。 */
        RemoteFs fs(String src) throws IOException;
        /** 下完的文件放哪（已去重的新文件）。 */
        File target(Task t);
        /** 下完以后：进书库、读书名（返回书名，可为空）。在工作线程上调。 */
        String finished(Task t, File f);
        void changed();
    }

    final File stateDir, partDir;
    final Env env;
    private final List<Task> tasks = new ArrayList<Task>();
    private Thread worker;
    private boolean loaded;

    DlQueue(File stateDir, File partDir, Env env) { this.stateDir = stateDir; this.partDir = partDir; this.env = env; }

    synchronized List<Task> snapshot() { load(); return new ArrayList<Task>(tasks); }

    synchronized int active() { load(); int n = 0; for (Task t : tasks) if (t.state == WAIT || t.state == RUN) n++; return n; }

    /** 加一个任务（同一来源同一路径还在排队 / 在下的，不重复加）。返回任务。 */
    synchronized Task add(String src, String path, String name, long size) {
        load();
        for (Task t : tasks) if (t.src.equals(src) && t.path.equals(path) && (t.state == WAIT || t.state == RUN)) return t;
        Task t = new Task();
        t.id = Long.toString(System.currentTimeMillis(), 36) + MiniHttp.hex(MiniHttp.random(3));
        t.src = src; t.path = path; t.name = name; t.size = size;
        tasks.add(t);
        save();
        kick();
        env.changed();
        return t;
    }

    synchronized void retry(String id) {
        load();
        for (Task t : tasks) if (t.id.equals(id) && t.state == FAIL) { t.state = WAIT; t.tries = 0; t.err = ""; t.cancel = false; }
        save(); kick(); env.changed();
    }

    /** 取消（在下的会停下）并删掉半截文件；已完成的只从列表里去掉（书留在书库里）。 */
    synchronized void remove(String id) {
        load();
        for (int i = tasks.size() - 1; i >= 0; i--) {
            Task t = tasks.get(i);
            if (!t.id.equals(id)) continue;
            t.cancel = true;
            if (t.state != RUN) { part(t).delete(); tasks.remove(i); }
        }
        save(); env.changed();
    }

    synchronized void clearFinished() {
        load();
        for (int i = tasks.size() - 1; i >= 0; i--) if (tasks.get(i).state == DONE) tasks.remove(i);
        save(); env.changed();
    }

    /** 进程刚起来：上次没下完的接着下。 */
    synchronized void resume() { load(); for (Task t : tasks) if (t.state == RUN) t.state = WAIT; kick(); }

    File part(Task t) { return new File(partDir, t.id + ".part"); }

    private synchronized void kick() {
        if (worker != null && worker.isAlive()) { notifyAll(); return; }
        boolean any = false;
        for (Task t : tasks) if (t.state == WAIT) any = true;
        if (!any) return;
        worker = new Thread(new Runnable() { @Override public void run() { loop(); } }, "DlQueue");
        worker.setPriority(Thread.MIN_PRIORITY + 1);
        worker.start();
    }

    private synchronized Task next() {
        for (Task t : tasks) if (t.state == WAIT) { t.state = RUN; t.err = ""; return t; }
        return null;
    }

    private void loop() {
        while (true) {
            Task t;
            synchronized (this) {
                t = next();
                if (t == null) { worker = null; return; }
                save();
            }
            env.changed();
            run(t);
            synchronized (this) {
                if (t.cancel) { part(t).delete(); tasks.remove(t); }
                save();
            }
            env.changed();
        }
    }

    private void run(Task t) {
        while (true) {
            try {
                File f = fetch(t);
                if (t.cancel) return;
                t.out = f.getAbsolutePath();
                String title = null;
                try { title = env.finished(t, f); } catch (Throwable ignored) { }
                t.title = title == null ? "" : title;
                t.err = "";
                t.state = DONE;
                return;
            } catch (Throwable e) {
                if (t.cancel) return;
                t.tries++;
                t.err = msg(e);
                boolean auth = e instanceof MiniHttp.AuthException;
                if (auth || t.tries >= AUTO_TRIES || (e instanceof IOException && String.valueOf(e.getMessage()).startsWith("存储空间"))) { t.state = FAIL; return; }
                env.changed();
                try { Thread.sleep(RETRY_MS * t.tries); } catch (InterruptedException ie) { t.state = FAIL; return; }
                if (t.cancel) return;
            }
        }
    }

    static String msg(Throwable e) {
        if (e instanceof java.net.UnknownHostException) return "找不到这个地址（主机名不对，或者没联网）";
        if (e instanceof java.net.ConnectException) return "连不上（服务器没开，或者不在同一个 Wi-Fi）";
        if (e instanceof java.net.SocketTimeoutException) return "等太久没有回应";
        if (e instanceof javax.net.ssl.SSLException) return "https 证书不被信任：" + e.getMessage();
        String m = e.getMessage();
        return m == null || m.length() == 0 ? e.getClass().getSimpleName() : m;
    }

    /** 下一个文件：续传到 part，下完改名到目标。 */
    private File fetch(Task t) throws Exception {
        partDir.mkdirs();
        File p = part(t);
        long have = p.isFile() ? p.length() : 0;
        if (t.size >= 0 && have > t.size) { p.delete(); have = 0; }
        RemoteFs fs = env.fs(t.src);
        RemoteFs.Stream s = null;
        try {
            if (!(t.size >= 0 && have == t.size && have > 0)) {
                s = fs.open(t.path, have);
                if (s.total >= 0) t.size = s.total;
                if (s.name != null && s.name.length() > 0) t.name = s.name;
                if (s.offset != have) { have = s.offset; }   // 服务器不续传：从头
                FileOutputStream o = new FileOutputStream(p, have > 0);
                if (have == 0) o.getChannel().truncate(0);
                long freeCheck = 0;
                long t0 = System.currentTimeMillis(), b0 = have, lastUi = 0;
                try {
                    byte[] buf = new byte[65536];
                    int n;
                    t.done = have;
                    while ((n = s.in.read(buf)) > 0) {
                        if (t.cancel) throw new IOException("已取消");
                        o.write(buf, 0, n);
                        t.done += n;
                        if (t.done - freeCheck > (4L << 20)) {
                            freeCheck = t.done;
                            if (partDir.getUsableSpace() < (32L << 20)) throw new IOException("存储空间不够（剩余不足 32 MB）");
                        }
                        long now = System.currentTimeMillis();
                        if (now - lastUi > 1000) {
                            lastUi = now;
                            if (now > t0) t.bps = (t.done - b0) * 1000 / (now - t0);
                            env.changed();
                        }
                    }
                } finally { o.close(); }
                if (t.size >= 0 && p.length() < t.size) throw new IOException("连接中途断了（" + (p.length() >> 10) + " / " + (t.size >> 10) + " KB）");
                if (t.size < 0) t.size = p.length();
            }
        } finally {
            if (s != null) s.close();
            fs.close();
        }
        if (p.length() == 0) { p.delete(); throw new IOException("下载到的是空文件"); }
        File out = env.target(t);
        out.getParentFile().mkdirs();
        if (!p.renameTo(out)) {
            copy(p, out);
            p.delete();
        }
        out.setReadable(true, false);
        t.done = out.length();
        return out;
    }

    static void copy(File a, File b) throws IOException {
        java.io.FileInputStream in = new java.io.FileInputStream(a);
        FileOutputStream o = new FileOutputStream(b);
        try { byte[] buf = new byte[65536]; int n; while ((n = in.read(buf)) > 0) o.write(buf, 0, n); }
        finally { in.close(); o.close(); }
    }

    // ------------------------------------------------------------------ 存盘（私有目录，一行一个任务）

    private File file() { return new File(stateDir, "queue.txt"); }

    private void load() {
        if (loaded) return;
        loaded = true;
        try {
            if (!file().isFile()) return;
            String txt = new String(RemoteAccounts.readFile(file()), "UTF-8");
            for (String l : txt.split("\n")) {
                String[] p = l.split("\t", -1);
                if (p.length < 11) continue;
                Task t = new Task();
                t.id = RemoteAccounts.unesc(p[0]); t.src = RemoteAccounts.unesc(p[1]); t.path = RemoteAccounts.unesc(p[2]);
                t.name = RemoteAccounts.unesc(p[3]); t.out = RemoteAccounts.unesc(p[4]); t.title = RemoteAccounts.unesc(p[5]);
                t.err = RemoteAccounts.unesc(p[6]);
                try { t.size = Long.parseLong(p[7]); t.done = Long.parseLong(p[8]); t.state = Integer.parseInt(p[9]); t.tries = Integer.parseInt(p[10]); } catch (Exception e) { continue; }
                tasks.add(t);
            }
        } catch (Exception ignored) { }
    }

    private void save() {
        StringBuilder b = new StringBuilder();
        for (Task t : tasks) {
            b.append(RemoteAccounts.esc(t.id)).append('\t').append(RemoteAccounts.esc(t.src)).append('\t').append(RemoteAccounts.esc(t.path)).append('\t')
             .append(RemoteAccounts.esc(t.name)).append('\t').append(RemoteAccounts.esc(t.out)).append('\t').append(RemoteAccounts.esc(t.title)).append('\t')
             .append(RemoteAccounts.esc(t.err)).append('\t').append(t.size).append('\t').append(t.done).append('\t').append(t.state).append('\t').append(t.tries).append('\n');
        }
        try {
            stateDir.mkdirs();
            File tmp = new File(stateDir, "queue.txt.tmp");
            RemoteAccounts.writePrivate(tmp, b.toString().getBytes("UTF-8"));
            tmp.renameTo(file());
        } catch (Exception ignored) { }
    }
}
