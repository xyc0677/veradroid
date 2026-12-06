package android.eink;

import android.content.ContentProviderClient;
import android.content.ContentResolver;
import android.content.Context;
import android.database.ContentObserver;
import android.os.Handler;
import android.os.SystemProperties;
import android.provider.Settings;
import android.text.TextUtils;
import com.android.internal.os.BackgroundThread;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * System-side e-ink policies (VeraDroid), all read from properties so the host / settings can change them without
 * a new image. Used by WindowManagerService (starting windows), ActivityManagerService (OOM cap), and AppErrors.
 * @hide
 */
public final class EinkConfig {
    private EinkConfig() { }

    private static volatile boolean sHideErrorDialogs = false;
    private static final AtomicBoolean sHideErrorInit = new AtomicBoolean(false);
    private static final AtomicBoolean sObserverRegistered = new AtomicBoolean(false);

    /**
     * Eagerly initializes the lock-free Settings.Global "hide_error_dialogs" cache off the AMS lock.
     * Registers ContentObserver before reading the initial value on BackgroundThread so updates
     * racing with startup are never lost; observer registration is tracked independently so retries
     * on transient read errors never leak duplicate observers.
     */
    public static void initHideErrorDialogs(Context context) {
        if (context == null || sHideErrorInit.get()) return;
        if (!sHideErrorInit.compareAndSet(false, true)) return;
        final Context appCtx = context.getApplicationContext() != null ? context.getApplicationContext() : context;
        final Handler bg;
        try {
            bg = BackgroundThread.getHandler();
        } catch (Throwable ignored) {
            sHideErrorInit.set(false);
            return;
        }
        final Runnable initTask = new Runnable() {
            @Override public void run() {
                final ContentResolver cr = appCtx.getContentResolver();
                if (cr == null) {
                    sHideErrorInit.set(false);
                    return;
                }
                try {
                    if (sObserverRegistered.compareAndSet(false, true)) {
                        try {
                            cr.registerContentObserver(
                                    Settings.Global.getUriFor("hide_error_dialogs"),
                                    false,
                                    new ContentObserver(bg) {
                                        @Override public void onChange(boolean selfChange) {
                                            try {
                                                sHideErrorDialogs = Settings.Global.getInt(cr, "hide_error_dialogs", 0) != 0;
                                            } catch (Throwable ignored) { }
                                        }
                                    });
                        } catch (Throwable regErr) {
                            sObserverRegistered.set(false);
                            throw regErr;
                        }
                    }
                    ContentProviderClient cpc = cr.acquireUnstableContentProviderClient(Settings.Global.CONTENT_URI);
                    if (cpc == null) {
                        throw new IllegalStateException("SettingsProvider not ready");
                    }
                    try {
                        sHideErrorDialogs = Settings.Global.getInt(cr, "hide_error_dialogs", 0) != 0;
                    } finally {
                        cpc.release();
                    }
                } catch (Throwable ignored) {
                    boolean posted = false;
                    try {
                        posted = bg.postDelayed(new Runnable() {
                            @Override public void run() {
                                sHideErrorInit.set(false);
                                initHideErrorDialogs(appCtx);
                            }
                        }, 2000L);
                    } catch (Throwable ignored2) { }
                    if (!posted) {
                        sHideErrorInit.set(false);
                    }
                }
            }
        };
        if (!bg.post(initTask)) {
            sHideErrorInit.set(false);
        }
    }

    /**
     * Lock-free cached read of Settings.Global "hide_error_dialogs" for AppErrors.
     * AppErrors holds the global ActivityManagerService lock; querying SettingsProvider synchronously there
     * can deadlock system_server.
     */
    public static boolean hideErrorDialogs(Context context) {
        if (!sHideErrorInit.get() && context != null) {
            initHideErrorDialogs(context);
        }
        return sHideErrorDialogs;
    }

    /**
     * Starting windows (the theme-coloured "splash" a launch shows before the app's first frame) cost one extra
     * full-screen panel update per launch on e-ink.
     * None, except for packages in persist.vd.splash.allow (comma list). persist.vd.splash=1 restores stock Android.
     */
    public static boolean allowStartingWindow(String pkg) {
        if (SystemProperties.getBoolean("persist.vd.splash", false)) return true;
        return pkg != null && inList(SystemProperties.get("persist.vd.splash.allow", ""), pkg);
    }

    /**
     * Highest OOM adj for a package's main process, -1 = no cap.
     * persist.vd.oomcap = "pkg:adj,pkg:adj"; default keeps the input method perceptible (200) without making it
     * persistent. "none" turns the cap off.
     */
    public static int oomCap(String pkg) {
        if (pkg == null) return -1;
        String v = SystemProperties.get("persist.vd.oomcap", "com.veradroid.ime:200");
        if (TextUtils.isEmpty(v) || "none".equals(v)) return -1;
        for (String e : v.split(",")) {
            int i = e.indexOf(':');
            if (i > 0 && pkg.equals(e.substring(0, i).trim())) {
                try {
                    int adj = Integer.parseInt(e.substring(i + 1).trim());
                    return adj >= 0 && adj <= 999 ? adj : -1;
                } catch (NumberFormatException x) {
                    return -1;
                }
            }
        }
        return -1;
    }

    static boolean inList(String list, String pkg) {
        if (TextUtils.isEmpty(list)) return false;
        for (String e : list.split(",")) if (pkg.equals(e.trim())) return true;
        return false;
    }
}
