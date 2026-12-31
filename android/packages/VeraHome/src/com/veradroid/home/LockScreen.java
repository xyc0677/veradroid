package com.veradroid.home;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.security.SecureRandom;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/**
 * 锁屏密码（docs/host-settings.md 第 9 节）：4–6 位数字，可选，默认关。
 *
 * 什么时候问：Android 开机后桌面第一次起来（HostService.onCreate），和每次从 Kindle 屏保醒来（宿主 sleep.sh 进屏保前、
 * 醒来后各写一次 ctl/act.lock）。界面是一个盖住全屏的悬浮窗（TYPE_SYSTEM_ERROR，比状态栏、下拉面板、导航条都高），
 * 底下的应用不知道它在；“回到 Kindle”按钮、宿主的手势（四角长按回 Kindle）和电源键都不经过这里，照常有效。
 *
 * 存在哪：VeraHome 自己的私有目录（设备加密区，/data/user_de/0/com.veradroid.home/shared_prefs/lock.xml），
 * 只存随机盐和 PBKDF2-SHA1（20000 轮）的结果，不存密码本身。别的应用读不到；/sdcard/.vdhome 里的偏好别的应用能读，所以不放那里。
 *
 * 输错：连续错 5 次，30 秒内不让再输；之后每再错一次等待时间翻倍（60 秒、2 分钟、4 分钟……），最多 1 小时，直到输对才清零。
 * 次数和到期时间存在文件里（重启 Android、桌面进程被杀都不清零）。以前每错 5 次只等 30 秒：4 位密码约 17 小时就能试完；
 * 现在试完一万个要一年以上。
 *
 * 忘了：没有账号可以找回。插 USB，在 Kindle 存储的 veradroid 文件夹里放一个名为 reset-pin.txt 的文件（内容随意），
 * 再打开 VeraDroid（或从屏保醒来）：宿主（lib/lock.sh）删掉这个文件并写 ctl/lock.reset，这里清掉密码。
 */
final class LockScreen {
    private LockScreen() { }

    static final int MIN = 4, MAX = 6;
    private static final int ITER = 20000;
    private static final int TRIES = 5;
    private static final long WAIT_MS = 30000, WAIT_MAX_MS = 3600000;

    /** 第 f 次连续输错以后要等多久：不到 5 次不等；第 5 次 30 秒，之后每多错一次翻倍，最多 1 小时。 */
    static long lockoutMs(int f) {
        if (f < TRIES) return 0;
        int k = Math.min(f - TRIES, 7);   // 30 s << 7 = 64 min，已经超过上限
        return Math.min(WAIT_MS << k, WAIT_MAX_MS);
    }

    private static View view;
    private static final Handler H = new Handler(Looper.getMainLooper());

    static SharedPreferences prefs(Context c) {
        Context d = c.getApplicationContext();
        try { d = d.createDeviceProtectedStorageContext(); } catch (Throwable ignored) { }
        return d.getSharedPreferences("lock", Context.MODE_PRIVATE);
    }

    static boolean enabled(Context c) { return prefs(c).getString("hash", null) != null; }

    static boolean set(Context c, String pin) {
        if (!valid(pin)) return false;
        byte[] salt = new byte[16];
        new SecureRandom().nextBytes(salt);
        String h = hash(pin, salt);
        if (h == null) return false;
        SharedPreferences.Editor e = prefs(c).edit().putString("salt", hex(salt)).putString("hash", h).putInt("len", pin.length())
            .putInt("fails", 0).putLong("until", 0);
        String s = sessionId();
        if (s != null) e.putString("unlocked_session", s);
        boolean ok = e.commit();
        announce(c);
        return ok;
    }

    static void clear(Context c) {
        prefs(c).edit().clear().commit();
        hide();
        announce(c);
    }

    static boolean valid(String pin) { return pin != null && pin.length() >= MIN && pin.length() <= MAX && pin.matches("[0-9]+"); }

    /** 对就把错误次数清零；错就记一次（满 5 次开始等，越错等得越久，见 lockoutMs）。在等待中一律算错，不去比对。 */
    static boolean check(Context c, String pin) {
        SharedPreferences p = prefs(c);
        if (waitMs(c) > 0) return false;
        String salt = p.getString("salt", null), want = p.getString("hash", null);
        if (salt == null || want == null) return true;
        String got = hash(pin, unhex(salt));
        if (got != null && slowEquals(got, want)) {
            SharedPreferences.Editor e = p.edit().putInt("fails", 0).putLong("until", 0);
            String s = sessionId();
            if (s != null) e.putString("unlocked_session", s);
            e.commit();
            return true;
        }
        int f = p.getInt("fails", 0) + 1;
        SharedPreferences.Editor e = p.edit().putInt("fails", f);
        long w = lockoutMs(f);
        if (w > 0) e.putLong("until", System.currentTimeMillis() + w);
        e.commit();
        return false;
    }

    /** 本次 Android 启动会话标识（内核 boot_id + 宿主本次冷启动重建的 ctl 目录 inode）：LMK 杀桌面重建时不变，冷启动必变。 */
    private static String sessionId() {
        try {
            java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader("/proc/sys/kernel/random/boot_id"));
            String boot;
            try { boot = r.readLine(); } finally { r.close(); }
            if (boot == null || boot.trim().length() == 0) return null;
            android.system.StructStat st = android.system.Os.stat(HostLink.CTL);
            if (st == null) return null;
            return boot.trim() + ":" + st.st_ino;
        } catch (Throwable t) {
            return null;
        }
    }

    static boolean isUnlocked(Context c) {
        String s = sessionId();
        return s != null && s.equals(prefs(c).getString("unlocked_session", null));
    }

    private static void markLocked(Context c) {
        // TOPIC #93：用 apply() 异步落盘，避免老机型（如 KPW3）唤醒瞬间在主线程同步 fsync 阻塞 wm.addView()
        prefs(c).edit().remove("unlocked_session").apply();
    }

    static int fails(Context c) { return prefs(c).getInt("fails", 0); }

    /** 还要等多久（毫秒）。时钟被往回拨时最多也只等这一档的时长。 */
    static long waitMs(Context c) {
        SharedPreferences p = prefs(c);
        long until = p.getLong("until", 0), now = System.currentTimeMillis();
        if (until <= now) return 0;
        return Math.min(until - now, Math.max(WAIT_MS, lockoutMs(p.getInt("fails", 0))));
    }

    /** “30 秒” / “4 分钟” / “1 小时” */
    static String waitText(long ms) {
        long s = (ms + 999) / 1000;
        if (s < 60) return s + " 秒";
        long m = (s + 59) / 60;
        return m < 60 ? m + " 分钟" : "1 小时";
    }

    static boolean showing() { return view != null; }

    /**
     * 告诉宿主密码页现在的状态（/dev/kfb/home/lock.state：shown = 已经画在屏幕上，off = 没设密码 / 已解锁）。
     * 宿主进屏保时先发上锁请求，等这里报出来再冻结 Android（lock.sh lock_wait，#554）：以前固定等 0.3 秒就冻，
     * 低内存机型上桌面来不及盖，醒来先露出没锁住的那一屏、十几秒后才出密码页。内存盘上的小文件，主线程写没有问题。
     */
    private static void report(String state) {
        try { HostLink.writeAtomic(new java.io.File(HostLink.KFB + "home/lock.state"), (state + "\n").getBytes("UTF-8")); }
        catch (Throwable ignored) { }
    }

    /**
     * 桌面起来时、设置 / 清除密码时各写一次 /dev/kfb/home/lock.v1：内容 pin = 设了密码，nopin = 没设。
     * 宿主只在内容是 pin 时才在冻结前等 lock.state（没设密码的机器一毫秒都不多等；老桌面不写这个文件，宿主照旧不等）。
     */
    static boolean announce(Context c) {
        try { return HostLink.writeAtomic(new java.io.File(HostLink.KFB + "home/lock.v1"), ((enabled(c) ? "pin" : "nopin") + "\n").getBytes("UTF-8")); }
        catch (Throwable ignored) { return false; }
    }

    /** 设了密码、而且现在锁着（锁屏盖着，或本次开机还没输对过）。管理网页（Transfer）锁着时只答状态。 */
    static boolean locked(Context c) { return enabled(c) && (showing() || !isUnlocked(c)); }

    private static String hash(String pin, byte[] salt) {
        try {
            SecretKeyFactory f = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1");
            byte[] k = f.generateSecret(new PBEKeySpec(pin.toCharArray(), salt, ITER, 256)).getEncoded();
            return hex(k);
        } catch (Exception e) {
            android.util.Log.w("VeraHome", "lock hash: " + e);
            return null;
        }
    }

    private static boolean slowEquals(String a, String b) {
        if (a.length() != b.length()) return false;
        int d = 0;
        for (int i = 0; i < a.length(); i++) d |= a.charAt(i) ^ b.charAt(i);
        return d == 0;
    }

    private static String hex(byte[] b) {
        StringBuilder s = new StringBuilder();
        for (byte x : b) s.append(String.format("%02x", x & 0xff));
        return s.toString();
    }

    private static byte[] unhex(String s) {
        byte[] b = new byte[s.length() / 2];
        try {
            for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16);
        } catch (NumberFormatException e) { return new byte[0]; }   // a damaged lock.xml must fail the PIN check, not crash the keypad
        return b;
    }

    // ---- 全屏悬浮窗 ------------------------------------------------------------------------------------------------

    static void hide() {
        H.removeCallbacksAndMessages(null);
        TapZones.cover("lock", false);
        if (view == null) return;
        try { ((WindowManager) view.getContext().getSystemService(Context.WINDOW_SERVICE)).removeView(view); } catch (Throwable ignored) { }
        view = null;
        NavBarService.updateLockState();
        report("off");
    }

    /** 设了密码而且还没盖上：盖上。只在主线程调。 */
    static void show(Context ctx) {
        final Context c = ctx.getApplicationContext();
        if (!enabled(c)) { report("off"); return; }
        markLocked(c);
        if (view != null) { report("shown"); return; }
        Panel.close();
        final StringBuilder typed = new StringBuilder();
        final int len = prefs(c).getInt("len", 0);
        final int sw = c.getResources().getDisplayMetrics().widthPixels, sh = c.getResources().getDisplayMetrics().heightPixels;
        final boolean land = sw > sh;

        LinearLayout root = new LinearLayout(c) {
            // 返回键、菜单键都吃掉：不能靠返回键把锁屏关掉
            @Override public boolean dispatchKeyEvent(KeyEvent e) {
                int k = e.getKeyCode();
                if (k == KeyEvent.KEYCODE_BACK || k == KeyEvent.KEYCODE_MENU || k == KeyEvent.KEYCODE_SEARCH) return true;
                return super.dispatchKeyEvent(e);
            }
        };
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.WHITE);
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        root.setFocusable(true);
        root.setFocusableInTouchMode(true);
        int pad = Ui.dp(c, land ? 14 : 24);
        int topPad = land ? Ui.dp(c, 12) : Math.min(sh / 14, Ui.dp(c, 48));
        root.setPadding(pad, topPad, pad, Ui.dp(c, land ? 12 : 16));

        ScrollView scroll = new ScrollView(c);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        LinearLayout content = new LinearLayout(c);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setGravity(Gravity.CENTER_HORIZONTAL);
        scroll.addView(content, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        if (Blocks.on(c)) {   // 方块风格：标题上面一行英文小字（键盘按钮由 Ui.button 画成直角框）
            TextView cap = Blocks.cap(c, "Locked");
            cap.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
            cap.setGravity(Gravity.CENTER);
            content.addView(cap);
        }
        TextView title = dpText(c, "输入锁屏密码", land ? 22 : 28, true);
        title.setGravity(Gravity.CENTER);
        content.addView(title);
        final TextView dots = dpText(c, "", land ? 28 : 36, true);
        dots.setGravity(Gravity.CENTER);
        dots.setPadding(0, Ui.dp(c, land ? 4 : 14), 0, Ui.dp(c, 4));
        content.addView(dots, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        final TextView msg = dpText(c, "", land ? 13 : 16, false);
        msg.setGravity(Gravity.CENTER);
        msg.setMaxLines(2);
        msg.setPadding(0, 0, 0, Ui.dp(c, land ? 6 : 14));
        content.addView(msg, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        final Runnable[] render = new Runnable[1];
        render[0] = new Runnable() {
            @Override public void run() {
                StringBuilder d = new StringBuilder();
                int n = Math.max(len, typed.length());
                for (int i = 0; i < n; i++) { if (i > 0) d.append(' '); d.append(i < typed.length() ? '*' : '_'); }
                dots.setText(d.length() == 0 ? " " : d.toString());
                long w = waitMs(c);
                H.removeCallbacks(render[0]);
                if (w > 0) {
                    msg.setText(L.t("已连续输错 " + fails(c) + " 次，请 " + waitText(w) + "后再试"));
                    // 不倒计时（墨水屏上每秒刷一次不值得）：到点只改一次字
                    H.postDelayed(render[0], w + 100);
                } else {
                    int f = fails(c);
                    msg.setText(L.t(f > 0 ? "密码不对（已错 " + f + " 次，连续错 " + TRIES + " 次起要等，越错等得越久）" : "忘了密码：用 USB 连电脑，在 veradroid 文件夹里新建 reset-pin.txt，再唤醒一次"));
                }
            }
        };

        final boolean[] checking = { false };
        final Runnable submit = new Runnable() {
            @Override public void run() {
                if (checking[0] || typed.length() < MIN) return;
                final String pin = typed.toString();
                typed.setLength(0);
                checking[0] = true;
                new Thread(new Runnable() {
                    @Override public void run() {
                        final boolean ok = check(c, pin);
                        H.post(new Runnable() {
                            @Override public void run() {
                                checking[0] = false;
                                if (view == null) return;
                                if (ok) { H.removeCallbacks(render[0]); hide(); return; }
                                render[0].run();
                            }
                        });
                    }
                }, "lock-check").start();
            }
        };

        int exitH = Math.max(Ui.dp(c, land ? 44 : 52), Math.min(Ui.dp(c, 60), sh / 16));
        int maxKeyH = Math.max(Ui.dp(c, 40), (sh - topPad - exitH - Ui.dp(c, land ? 170 : 240)) / 4);
        int keyH = Math.min(Math.max(Ui.dp(c, land ? 44 : 56), sh / (land ? 11 : 10)), maxKeyH);
        int keyW = Math.min((sw - 2 * pad) / 3 - Ui.dp(c, 12), Ui.dp(c, 200));
        int keyMargin = Ui.dp(c, land ? 4 : 6);
        String[] keys = { "1", "2", "3", "4", "5", "6", "7", "8", "9", "删除", "0", "确定" };
        for (int r = 0; r < 4; r++) {
            LinearLayout row = new LinearLayout(c);
            row.setGravity(Gravity.CENTER);
            for (int k = 0; k < 3; k++) {
                final String key = keys[r * 3 + k];
                Button b = dpButton(c, key, key.length() == 1 ? (land ? 22 : 30) : (land ? 16 : 20), key.equals("确定"), new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        if (checking[0]) return;
                        if (waitMs(c) > 0) { H.removeCallbacks(render[0]); render[0].run(); return; }
                        if (key.equals("删除")) { if (typed.length() > 0) typed.setLength(typed.length() - 1); }
                        else if (key.equals("确定")) { submit.run(); return; }
                        else if (typed.length() < MAX) typed.append(key);
                        // 长度和设的一样就直接比对，不用再点“确定”
                        if (len > 0 && typed.length() == len) { submit.run(); return; }
                        render[0].run();
                    }
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(keyW, keyH);
                lp.setMargins(keyMargin, keyMargin, keyMargin, keyMargin);
                row.addView(b, lp);
            }
            content.addView(row);
        }

        // 回 Kindle 不需要密码（Kindle 那边有它自己的锁屏）；宿主的手势和电源键本来就不经过这里
        Button exit = dpButton(c, "回到 Kindle", land ? 17 : 19, false, new View.OnClickListener() {
            @Override public void onClick(View v) { HostLink.cmd("exit"); }
        });
        LinearLayout.LayoutParams exitLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, exitH);
        exitLp.topMargin = Ui.dp(c, land ? 8 : 12);
        root.addView(exit, exitLp);

        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_SYSTEM_ERROR,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_FULLSCREEN
                | WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED,
            PixelFormat.OPAQUE);
        lp.windowAnimations = 0;
        lp.gravity = Gravity.TOP | Gravity.LEFT;
        lp.setTitle("VeraLock");
        try {
            ((WindowManager) c.getSystemService(Context.WINDOW_SERVICE)).addView(root, lp);
            view = root;
            TapZones.cover("lock", true);   // 点屏翻页区：密码键盘两侧的数字不能变成翻页键
            NavBarService.updateLockState();
            root.requestFocus();
            render[0].run();
            // 这一帧排进绘制队列之后再报“已盖上”（post 排在第一次布局 / 绘制的后面，再留 150 毫秒给合成）
            final View shownRoot = root;
            root.post(new Runnable() { @Override public void run() {
                shownRoot.postDelayed(new Runnable() { @Override public void run() { if (view == shownRoot) report("shown"); } }, 150);
            } });
        } catch (Throwable t) {
            android.util.Log.w("VeraHome", "lock overlay: " + t);
            view = null;
        }
    }

    /** 锁屏界面使用固定 dp 字号，避免被单应用 FONT_SCALE=2.0f 撑爆溢出底边。 */
    private static TextView dpText(Context c, String s, float dp, boolean bold) {
        TextView t = Ui.text(c, s, dp, bold);
        t.setTextSize(TypedValue.COMPLEX_UNIT_DIP, dp);
        return t;
    }

    private static Button dpButton(Context c, String label, float dp, boolean filled, View.OnClickListener l) {
        Button b = Ui.button(c, label, dp, filled, l);
        b.setTextSize(TypedValue.COMPLEX_UNIT_DIP, dp);
        return b;
    }
}
