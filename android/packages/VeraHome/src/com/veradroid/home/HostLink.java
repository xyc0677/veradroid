// SPDX-License-Identifier: GPL-3.0-or-later
package com.veradroid.home;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.util.HashMap;
import java.util.Map;

/**
 * The link to the host program (the scripts on the Kindle), all through files in /dev/kfb:
 *   ctl/cmd            a FIFO the host reads one command line from: exit stop restart diag clear invert status apply
 *                      light N, warmth N, wifi 0|1.  (Writing blocks until the host reads, so it runs on its own thread.)
 *   ctl/settings.new   new settings (KEY=value lines); "apply" makes the host take them at once
 *   ctl/status         battery=NN charging=0|1 light=N lightmax=N warmth=N wifi=0|1 invert=0|1  (host -> here)
 *   settings           the host's current settings                                              (host -> here)
 *   ctl/app, ctl/act.* (host -> here) open an app / gesture actions, watched by HostService
 */
final class HostLink {
    static final String KFB = "/dev/kfb/";
    static final String CTL = KFB + "ctl/";

    private HostLink() { }

    // 一条线程按顺序发：以前每条命令一个线程，连点亮度 / 先 wifi 再 status 时到达顺序不定；
    // 宿主没在读 FIFO 时用 O_NONBLOCK 轮询最多 CMD_TIMEOUT_MS 毫秒，避免永久卡死整个 SENDER。
    private static final long CMD_TIMEOUT_MS = 10000L;
    private static final java.util.concurrent.ExecutorService SENDER = java.util.concurrent.Executors.newSingleThreadExecutor(
        new java.util.concurrent.ThreadFactory() {
            @Override public Thread newThread(Runnable r) { Thread t = new Thread(r, "hostlink"); t.setDaemon(true); return t; }
        });
    private static final java.util.concurrent.ExecutorService EPD_SENDER = java.util.concurrent.Executors.newSingleThreadExecutor(
        new java.util.concurrent.ThreadFactory() {
            @Override public Thread newThread(Runnable r) { Thread t = new Thread(r, "hostlink-epd"); t.setDaemon(true); return t; }
        });

    /** 翻页动画在这台机器上是实验性的（Kindle 2024 / KT6：宿主 KFB_SWIPE=2；硬件滑动在模拟器上会卡，真机没验证过）。 */
    static final String ANIM_EXP_HINT = "部分机器可能偶尔卡一下，会自动恢复";
    static boolean animExperimental(android.content.Context c) {
        try { if ("kt6".equals(Update.model(c))) return true; } catch (Throwable ignored) { }
        return "2".equals(kv(KFB + "settings").get("KFB_SWIPE"));
    }

    static void cmd(final String line) {
        final String w = verb(line);
        if (isSensitive(w) || isGated(line)) {
            // The command FIFO is writable by every app: the host refuses these verbs from it. They go as owner-checked requests
            // (HostReq, the file sits in our private dir) instead.
            if (w.equals("install")) {
                // 大 APK 算 SHA-256 可能耗时 5-15 秒，不能阻塞单线程 SENDER，否则后续 fullupdate / status / exit 会全部超时
                new Thread(new Runnable() { @Override public void run() { sendSensitive(w, line); } }, "hostlink-hash").start();
            } else {
                SENDER.execute(new Runnable() { @Override public void run() { sendSensitive(w, line); } });
            }
            return;
        }
        cmdRaw(line, line);
    }

    interface InstallCallback { void onError(String reason); }

    /** 发送 APK 安装请求，并将本地校验 / FIFO 写入 / wa 拒绝等精确错误回传给调用方，避免前端盲等 90s。 */
    static void sendInstall(final android.content.Context ctx, final String path, final InstallCallback cb) {
        sendInstall(ctx, path, null, cb);
    }

    static void sendInstall(final android.content.Context ctx, final String path, final String precomputedSha, final InstallCallback cb) {
        final android.content.Context c = ctx != null ? ctx.getApplicationContext() : appCtx;
        if (c == null) {
            android.util.Log.e("HostLink", "sendInstall: no context");
            if (cb != null) cb.onError("应用上下文不可用，请重启 VeraDroid 后重试");
            return;
        }
        init(c);
        final String line = "install " + path;
        new Thread(new Runnable() {
            @Override public void run() {
                String sha = (precomputedSha != null && precomputedSha.matches("[0-9a-fA-F]{64}"))
                    ? precomputedSha.toLowerCase(java.util.Locale.ROOT)
                    : sha256(new File(path));
                if (sha == null) {
                    android.util.Log.e("HostLink", "sendInstall: cannot hash " + path);
                    if (cb != null) cb.onError("无法读取安装包（文件不存在或无权限）");
                    return;
                }
                final String id = HostReq.fireWithId(c, "install", "", path + " " + sha, new HostReq.OnSent() {
                    @Override public void onSent(final String reqId) {
                        new Thread(new Runnable() {
                            @Override public void run() {
                                File out = new File(HostReq.OUT + reqId + ".out");
                                long until = android.os.SystemClock.uptimeMillis() + 5000L;
                                while (android.os.SystemClock.uptimeMillis() < until) {
                                    if (out.isFile()) {
                                        try {
                                            byte[] raw = HostReq.read(out, 4096);
                                            if (raw.length > 0) {
                                                String body = new String(raw, "UTF-8").trim();
                                                if (body.contains("error=unknown")) {
                                                    android.util.Log.w("HostLink", "old host rejected wa install, fallback to ctl/cmd");
                                                    cmdRaw(line, line);
                                                } else if (body.contains("error=")) {
                                                    String detail = body;
                                                    int idx = body.indexOf("error=");
                                                    if (idx >= 0) detail = body.substring(idx + 6).trim();
                                                    android.util.Log.e("HostLink", "wa install rejected: " + detail);
                                                    if (cb != null) cb.onError("宿主拒绝了安装请求（" + detail + "）");
                                                }
                                                return;
                                            }
                                        } catch (Throwable ignored) { }
                                    }
                                    try { Thread.sleep(60L); } catch (InterruptedException e) { return; }
                                }
                            }
                        }, "hostreq-inst-watch").start();
                    }
                }, new Runnable() {
                    @Override public void run() {
                        if (cb != null) cb.onError("宿主命令通道未响应（ctl/cmd 写入失败），请重启 VeraDroid 后重试");
                    }
                });
                if (id == null) {
                    android.util.Log.e("HostLink", "sendInstall: HostReq.fireWithId returned null");
                    if (cb != null) cb.onError("无法创建安装请求文件，请检查存储空间或重启 VeraDroid");
                }
            }
        }, "hostlink-hash").start();
    }

    static void cmdRaw(final String line, final String fallbackLine) {
        cmdRaw(line, fallbackLine, null, null);
    }

    static void cmdRaw(final String line, final String fallbackLine, final Runnable onSent) {
        cmdRaw(line, fallbackLine, onSent, null);
    }

    static void cmdRaw(final String line, final String fallbackLine, final Runnable onSent, final Runnable onFail) {
        SENDER.execute(new Runnable() {
            @Override public void run() {
                if (writeCmd(line)) {
                    if (onSent != null) onSent.run();
                } else {
                    if (onFail != null) onFail.run();
                    undelivered(fallbackLine != null ? fallbackLine : line);
                }
            }
        });
    }

    private static String verb(String line) {
        String c = line.trim();
        int sp = c.indexOf(' ');
        return sp > 0 ? c.substring(0, sp) : c;
    }

    static boolean isSensitive(String w) {
        return w.equals("install") || w.equals("uninstall") || w.equals("fullupdate") || w.equals("uninstallapp")
            || w.equals("diag-upload") || w.equals("feedback") || w.equals("media");
    }

    /**
     * Verbs the host refuses from the FIFO unless they carry its secret (audit r108 #3): they shrink the system
     * disk, clean up, replace the per-app display settings, run an offline update, recompile or change DNS. They go as owner-checked
     * "fifo" requests: the whole line is the data line, the host sends it on with the secret. "storage info" stays a plain command.
     */
    static boolean isGated(String line) {
        String c = line.trim();
        String w = verb(c);
        if (w.equals("storage")) return !(c.equals("storage info") || c.startsWith("storage info "));
        return w.equals("reclaim") || w.equals("appset") || w.equals("compile") || w.equals("dns") || w.equals("localupdate") || w.equals("directboot")
            || w.equals("rollback") || w.equals("reboot_kindle");
    }

    private static void toast(final String msg) {
        final android.content.Context ctx = appCtx;
        if (ctx == null || msg == null) return;
        new android.os.Handler(android.os.Looper.getMainLooper()).post(new Runnable() {
            @Override public void run() {
                try { android.widget.Toast.makeText(ctx, msg, android.widget.Toast.LENGTH_LONG).show(); } catch (Throwable ignored) { }
            }
        });
    }

    private static void sendSensitive(final String w, final String line) {
        final android.content.Context ctx = appCtx;
        if (ctx == null) { android.util.Log.e("HostLink", "no context for " + w); return; }
        String arg = line.trim().length() > w.length() ? line.trim().substring(w.length()).trim() : "";
        final HostReq.OnSent onSent = new HostReq.OnSent() {
            @Override public void onSent(final String id) {
                // 旧宿主 (< 1.49 / 1.57 / 0.8.58) 的 webadmin.sh 不认识这些 wa 动词，会立刻写 error=unknown 并丢弃；
                // 在 writeCmd 真正写出后再启动短轮询 .out，命中 error=unknown 时立刻回退到原始 ctl/cmd，新宿主不写 error=unknown 故安全边界不变。
                new Thread(new Runnable() {
                    @Override public void run() {
                        File out = new File(HostReq.OUT + id + ".out");
                        long until = android.os.SystemClock.uptimeMillis() + 5000L;
                        while (android.os.SystemClock.uptimeMillis() < until) {
                            if (out.isFile()) {
                                try {
                                    byte[] raw = HostReq.read(out, 4096);
                                    if (raw.length > 0) {
                                        String body = new String(raw, "UTF-8");
                                        if (body.contains("error=unknown")) {
                                            android.util.Log.w("HostLink", "old host rejected wa " + w + ", fallback to ctl/cmd");
                                            cmdRaw(line, line);
                                        }
                                        return;
                                    }
                                } catch (Throwable ignored) { }
                            }
                            try { Thread.sleep(60L); } catch (InterruptedException e) { return; }
                        }
                    }
                }, "hostreq-compat").start();
            }
        };
        final String id;
        if (w.equals("install")) {
            // the host copies the APK into a root-only folder and installs it only if the copy has this hash
            String sha = sha256(new File(arg));
            if (sha == null) {
                android.util.Log.e("HostLink", "cannot hash " + arg);
                toast("无法读取安装包，无法安装（文件不存在或无权限）");
                return;
            }
            id = HostReq.fireWithId(ctx, "install", "", arg + " " + sha, onSent);
        } else if (isGated(line)) {
            id = HostReq.fireWithId(ctx, "fifo", "", line.trim(), onSent);
        } else {
            id = HostReq.fireWithId(ctx, w, arg, null, onSent);
        }
        if (id == null) {
            android.util.Log.e("HostLink", "HostReq.fireWithId returned null for " + w);
            if (HostReq.dirBroken) toast(HostReq.BROKEN_MSG); else undelivered(line);
        }
    }

    static String sha256(File f) {
        java.io.InputStream in = null;
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            in = new java.io.FileInputStream(f);
            byte[] b = new byte[65536]; int n;
            while ((n = in.read(b)) > 0) md.update(b, 0, n);
            return HostReq.hex(md.digest());
        } catch (Exception e) { return null; }
        finally { if (in != null) try { in.close(); } catch (Exception ignored) { } }
    }

    /** Like cmd() but on the calling thread (never the UI thread): true = the line was written into ctl/cmd (waits up to CMD_TIMEOUT_MS for a reader). */
    static boolean cmdSync(String line) {
        // gated verbs (appset ...) cannot be written into the FIFO any more: file the owner-checked request instead
        if (isGated(line) && appCtx != null) return HostReq.fire(appCtx, "fifo", "", line.trim());
        return writeCmd(line);
    }

    /** 桌面的应用上下文（提示用）；HostService.onCreate / status() 时记下。 */
    private static volatile android.content.Context appCtx;
    static void init(android.content.Context c) { if (c != null && appCtx == null) appCtx = c.getApplicationContext(); }

    /**
     * 命令没送到宿主（2 秒里 ctl/cmd 没有读端：命令监听不在了。KT6 用户“回 Kindle / 上传日志点了没反应”，
     * 以前就是这样悄悄丢掉）。用户点的几条改走看门狗每轮都看的备用文件（$KFB/home/<命令>，看门狗换成 ctl 请求，同时会把命令监听重新拉起来），并提示用户；
     * 别的命令（状态刷新之类）不打扰。
     */
    private static void undelivered(String line) {
        String c = line.trim(), w = c.indexOf(' ') > 0 ? c.substring(0, c.indexOf(' ')) : c;
        String file = null;
        if (w.equals("exit") || w.equals("restart") || w.equals("stop") || w.equals("fullupdate")) file = w;
        else if (w.equals("diag") || w.equals("diag-upload") || w.equals("feedback")) file = "diag";
        else if (!(w.equals("apply") || w.equals("clear") || w.equals("screenshot") || w.equals("invert") || w.equals("light")
                || w.equals("install") || w.equals("uninstall") || w.equals("uninstallapp"))) return;
        boolean viaFile = false;
        if (file != null) {
            // ctl/ 只有宿主能写；桌面自己的 $KFB/home（0700，宿主的 settings.new 也走这里）里放一个空文件，看门狗每轮换成 ctl 请求
            try {
                File home = new File(KFB + "home");
                viaFile = home.isDirectory() && home.canWrite() && writeAtomic(new File(home, file), new byte[0]);
            } catch (Throwable ignored) { }
        }
        final String msg = "系统服务未响应，正在重启服务…" + (viaFile || w.equals("apply") ? "（约半分钟内执行）" : "")
                + "\n若一直没有反应：长按屏幕左下角 2 秒回到 Kindle。";
        toast(msg);
    }

    /** true = the line was written into ctl/cmd. */
    private static boolean writeCmd(String line) {
        byte[] b = (line + "\n").getBytes();
        long deadline = android.os.SystemClock.uptimeMillis() + CMD_TIMEOUT_MS;
        int lastErrno = 0;
        String lastStage = "open";
        while (true) {
            java.io.FileDescriptor fd = null;
            try {
                lastStage = "open";
                fd = android.system.Os.open(CTL + "cmd",
                        android.system.OsConstants.O_WRONLY | android.system.OsConstants.O_NONBLOCK, 0);
                int off = 0;
                while (off < b.length) {
                    try {
                        lastStage = "write";
                        int w = android.system.Os.write(fd, b, off, b.length - off);
                        if (w <= 0) {
                            android.util.Log.w("HostLink", "writeCmd(" + verb(line) + "): short write=" + w);
                            return false;
                        }
                        off += w;
                    } catch (android.system.ErrnoException we) {
                        lastErrno = we.errno;
                        if (we.errno != android.system.OsConstants.EAGAIN && we.errno != android.system.OsConstants.EINTR) {
                            android.util.Log.w("HostLink", "writeCmd(" + verb(line) + "): write errno=" + we.errno
                                    + " (" + android.system.Os.strerror(we.errno) + ")");
                            return false;
                        }
                        long left = deadline - android.os.SystemClock.uptimeMillis();
                        if (left <= 0) {
                            android.util.Log.w("HostLink", "writeCmd(" + verb(line) + "): write timeout after "
                                    + CMD_TIMEOUT_MS + "ms, errno=" + lastErrno + " (" + android.system.Os.strerror(lastErrno) + ")");
                            return false;
                        }
                        try { Thread.sleep(Math.min(50L, left)); } catch (InterruptedException ie) { return false; }
                    }
                }
                return true;
            } catch (android.system.ErrnoException e) {
                lastErrno = e.errno;
                if (e.errno != android.system.OsConstants.ENXIO
                        && e.errno != android.system.OsConstants.EAGAIN
                        && e.errno != android.system.OsConstants.ENOENT
                        && e.errno != android.system.OsConstants.EINTR) {
                    android.util.Log.w("HostLink", "writeCmd(" + verb(line) + "): open errno=" + e.errno
                            + " (" + android.system.Os.strerror(e.errno) + ")");
                    return false;
                }
            } catch (Throwable t) {
                android.util.Log.w("HostLink", "writeCmd(" + verb(line) + "): " + lastStage + " failed: " + t);
                return false;
            } finally {
                if (fd != null) try { android.system.Os.close(fd); } catch (Throwable ignored) { }
            }
            long left = deadline - android.os.SystemClock.uptimeMillis();
            if (left <= 0) {
                android.util.Log.w("HostLink", "writeCmd(" + verb(line) + "): " + lastStage + " timeout after "
                        + CMD_TIMEOUT_MS + "ms, lastErrno=" + lastErrno
                        + (lastErrno != 0 ? " (" + android.system.Os.strerror(lastErrno) + ")" : ""));
                return false;
            }
            try { Thread.sleep(Math.min(50L, left)); } catch (InterruptedException e) { return false; }
        }
    }

    /** Write data atomically into a world-writable dir using a unique tmp name without following symlinks. */
    static boolean writeAtomic(File target, byte[] data) {
        File parent = target.getParentFile();
        File tmp = new File(parent, target.getName() + ".tmp." + android.os.Process.myPid() + "." + System.nanoTime());
        java.io.FileDescriptor fd = null;
        boolean written = false;
        try {
            fd = android.system.Os.open(tmp.getPath(),
                    android.system.OsConstants.O_WRONLY
                            | android.system.OsConstants.O_CREAT
                            | android.system.OsConstants.O_EXCL
                            | android.system.OsConstants.O_NOFOLLOW,
                    0644);
            int off = 0;
            while (off < data.length) {
                int w = android.system.Os.write(fd, data, off, data.length - off);
                if (w <= 0) return false;
                off += w;
            }
            written = true;
        } catch (Throwable e) {
            return false;
        } finally {
            if (fd != null) try { android.system.Os.close(fd); } catch (Throwable ignored) { }
            if (!written) tmp.delete();
        }
        if (!tmp.renameTo(target)) {
            tmp.delete();
            return false;
        }
        return true;
    }

    /** Hand new settings to the host and make it apply them now. */
    static synchronized boolean settings(String lines) {
        // 同步 + 合并：界面线程和传书网页的线程会同时改设置。以前两次共用一个 settings.tmp，后一次改名失败（网页得到 ok:false），
        // 或者后一次把宿主还没取走的 settings.new 整个盖掉，前一次的改动就丢了。现在宿主没取走的那份留着，新的行接在后面（后面的优先）。
        try {
            String pending = "";
            File homeDir = new File(KFB + "home");
            File cur = (homeDir.isDirectory() && homeDir.canWrite())
                    ? new File(homeDir, "settings.new")
                    : new File(CTL + "settings.new");
            if (cur.isFile()) {
                try {
                    byte[] b = HostReq.read(cur, 65536);
                    pending = new String(b, "UTF-8");
                    if (pending.length() > 0 && !pending.endsWith("\n")) pending += "\n";
                } catch (Exception ignored) { pending = ""; }
            }
            if (!writeAtomic(cur, (pending + lines).getBytes("UTF-8"))) return false;
            synchronized (KV_CACHE) { KV_CACHE.remove(KFB + "settings"); }
            cmd("apply");
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 宿主的状态文件和显示设置文件（status / settings）：搭一页时、预搭时、签名里一再读同一个文件（开机时一秒里几十次）。
     * 一秒半之内、文件的修改时间和大小都没变就用刚读过的那份（给调用方一份拷贝）。别的文件每次都读。
     */
    private static final class Kv { long at, mtime, len, ino; Map<String, String> m; }
    private static final Map<String, Kv> KV_CACHE = new HashMap<String, Kv>();

    /**
     * ctl/status 加上 Android 自己的电量 / 充电状态（healthd，宿主每分钟让它重读一次，watchdog.sh bat_poke_tick）。
     * 宿主只在被问时写 status（打开桌面、面板时），桌面一直在前台时文件里的电量会停在几小时前
     * （PW6 1.03 用户“电量显示不同步”：一台测试机充满 100 % 时桌面顶栏还是 78 %）。读不到 Android 的就照旧用文件里的。
     */
    private static volatile boolean battRegistered = false;
    private static volatile int cachedBattPct = -1;
    private static volatile int cachedBattChg = -1;

    private static void parseBatteryIntent(android.content.Intent b) {
        if (b == null || !b.getBooleanExtra(android.os.BatteryManager.EXTRA_PRESENT, true)) return;
        int lv = b.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1), sc = b.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, 100);
        if (lv >= 0 && sc > 0) {
            cachedBattPct = Math.min(100, lv * 100 / sc);
            int bs = b.getIntExtra(android.os.BatteryManager.EXTRA_STATUS, -1);
            cachedBattChg = (bs == android.os.BatteryManager.BATTERY_STATUS_CHARGING
                || (bs == android.os.BatteryManager.BATTERY_STATUS_FULL && b.getIntExtra(android.os.BatteryManager.EXTRA_PLUGGED, 0) != 0)) ? 1 : 0;
        }
    }

    static void initBattery(android.content.Context c) {
        if (battRegistered || c == null) return;
        synchronized (HostLink.class) {
            if (battRegistered) return;
            try {
                android.content.Intent b = c.getApplicationContext().registerReceiver(
                    new android.content.BroadcastReceiver() {
                        @Override public void onReceive(android.content.Context ctx, android.content.Intent intent) {
                            parseBatteryIntent(intent);
                        }
                    },
                    new android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED));
                parseBatteryIntent(b);
                battRegistered = true;
            } catch (Throwable ignored) { }
        }
    }

    /**
     * 电量优先对齐 Kindle 原生桌面（powerd battLevel，由宿主写入 $X/ctl/batt，每 3 分钟及拉面板时同步）：
     * Kindle 桌面显示的是 powerd 映射后的百分比（如 74%），而 Android healthd 读原始 sysfs capacity（约低 4%，如 70%）。
     * 读不到宿主电量（如 QEMU 或老宿主未写 ctl/batt）时再回退到 Android 的 ACTION_BATTERY_CHANGED。
     */
    static int[] hostBattery() {
        try {
            Map<String, String> b = kv(CTL + "batt");
            int p = num(b, "battery", -1);
            if (p >= 0 && p <= 100) return new int[] { p, "1".equals(b.get("charging")) ? 1 : 0 };
        } catch (Throwable ignored) { }
        try {
            Map<String, String> s = kv(CTL + "status");
            int p = num(s, "battery", -1);
            if (p > 0 && p <= 100) return new int[] { p, "1".equals(s.get("charging")) ? 1 : 0 };
        } catch (Throwable ignored) { }
        return null;
    }

    static Map<String, String> status(android.content.Context c) {
        Map<String, String> st = new HashMap<String, String>(kv(CTL + "status"));
        init(c);
        initBattery(c);
        int[] hb = hostBattery();
        if (hb != null) {
            st.put("battery", String.valueOf(hb[0]));
            st.put("charging", hb[1] == 1 ? "1" : "0");
        } else {
            int pct = cachedBattPct, chg = cachedBattChg;
            if (pct >= 0) {
                st.put("battery", String.valueOf(pct));
                st.put("charging", chg == 1 ? "1" : "0");
            }
        }
        return st;
    }

    static Map<String, String> kv(String path) {
        boolean hot = path.equals(CTL + "status") || path.equals(CTL + "batt") || path.equals(KFB + "settings");
        if (!hot) return kv0(path);
        long now = android.os.SystemClock.uptimeMillis(), mt = 0, len = 0, ino = -1;
        try {
            android.system.StructStat st = android.system.Os.stat(path);
            mt = st.st_mtime; len = st.st_size; ino = st.st_ino;
        } catch (Throwable ignored) {
            java.io.File f = new java.io.File(path);
            mt = f.lastModified(); len = f.length();
        }
        synchronized (KV_CACHE) {
            Kv k = KV_CACHE.get(path);
            if (k != null && now - k.at < 1500 && k.mtime == mt && k.len == len && k.ino == ino) return new HashMap<String, String>(k.m);
        }
        Map<String, String> m = kv0(path);
        Kv k = new Kv();
        k.at = now; k.mtime = mt; k.len = len; k.ino = ino; k.m = new HashMap<String, String>(m);
        synchronized (KV_CACHE) { KV_CACHE.put(path, k); }
        return m;
    }

    private static Map<String, String> kv0(String path) {
        Map<String, String> m = new HashMap<String, String>();
        BufferedReader r = null;
        try {
            r = new BufferedReader(new java.io.InputStreamReader(new java.io.FileInputStream(path), "UTF-8"));
            String line;
            while ((line = r.readLine()) != null) {
                int eq = line.indexOf('=');
                if (eq > 0) m.put(line.substring(0, eq).trim(), line.substring(eq + 1).trim());
            }
        } catch (Exception ignored) {
        } finally {
            if (r != null) try { r.close(); } catch (Exception ignored) { }
        }
        return m;
    }

    static int num(Map<String, String> m, String key, int def) {
        try { return Integer.parseInt(m.get(key)); } catch (Exception e) { return def; }
    }

    static boolean hasColor() {
        return num(kv(CTL + "status"), "hascolor", 0) == 1;
    }

    /**
     * One-shot hint to the display bridge (/dev/kfb/epd.fifo, see display/epd.c HINT): for the next ms, changes of at least pct %
     * of the screen go out as REAGL instead of DU. Used when the pull-down panel opens / closes: drawn with DU, the page under it
     * shone through ("ghost text under the panel"). Non-blocking: no bridge reading the FIFO = the hint is simply dropped.
     */
    static void epdHint(final int ms, final int pct) {
        EPD_SENDER.execute(new Runnable() {
            @Override public void run() {
                java.io.FileDescriptor fd = null;
                try {
                    fd = android.system.Os.open(KFB + "epd.fifo", android.system.OsConstants.O_WRONLY | android.system.OsConstants.O_NONBLOCK, 0);
                    byte[] b = ("HINT " + ms + " " + pct + "\n").getBytes();
                    android.system.Os.write(fd, b, 0, b.length);
                } catch (Throwable ignored) {
                } finally {
                    if (fd != null) try { android.system.Os.close(fd); } catch (Throwable ignored) { }
                }
            }
        });
    }

    /** 发一行命令给显示桥的 FIFO（/dev/kfb/epd.fifo），不阻塞：桥没在读就丢掉。用于 SWIPE（方块风格的换页 / 设置单动画）。 */
    /**
     * 发一行命令给显示桥的 FIFO（/dev/kfb/epd.fifo）。直接在调用的线程上写（非阻塞打开，桥没在读就丢掉，不到 1 ms）：
     * SWIPE 必须在这一帧的“P n”之前进到 FIFO，放到别的线程上会有一半赶不上。
     */
    static void epd(String line) {
        java.io.FileDescriptor fd = null;
        try {
            fd = android.system.Os.open(KFB + "epd.fifo", android.system.OsConstants.O_WRONLY | android.system.OsConstants.O_NONBLOCK, 0);
            byte[] b = (line + "\n").getBytes();
            android.system.Os.write(fd, b, 0, b.length);
        } catch (Throwable ignored) {
        } finally {
            if (fd != null) try { android.system.Os.close(fd); } catch (Throwable ignored) { }
        }
    }

    /** Ask the panel to redraw everything with a flashing refresh (clears ghosts). Delayed so the new picture is ready. */
    static void flashSoon(android.os.Handler h) {
        h.postDelayed(new Runnable() { @Override public void run() { cmd("clear"); } }, 500);
    }
}
