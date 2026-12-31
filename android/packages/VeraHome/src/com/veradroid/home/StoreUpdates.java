// SPDX-License-Identifier: GPL-3.0-or-later
package com.veradroid.home;

import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * 首页提醒商店里的应用有新版本（功能清单 S3 第二部分）：桌面回到前台时最多一天查一次商店，
 * 已装的应用比商店里的旧就弹一次“N 个应用有新版本”，点“去商店”打开商店。同一个应用的同一个新版本只提醒一次。
 * 不提醒：我们自己的组件（桌面 / 输入法走系统更新）、装着站长推荐给这台机器的版本（老机型的微信读书 1.9.7 等）。
 * 只看、不自动装。
 */
final class StoreUpdates {
    private StoreUpdates() { }

    private static final String CHECKED = "store_upd_checked", TOLD = "store_upd_told";
    static final String REMIND = "store_upd_remind";

    static void maybe(final HomeActivity a) {
        final SharedPreferences p = Store.prefs(a, "home");   // 和设置页同一个文件（“应用有新版本时提醒”开关）
        if (!p.getBoolean(REMIND, true)) return;   // 用户在提醒里点了“不再提醒”，或设置里关了（群里：这个提醒能关掉吗）
        long now = System.currentTimeMillis(), last = p.getLong(CHECKED, 0);
        if (now - last < 24 * 3600 * 1000L && now >= last) return;
        p.edit().putLong(CHECKED, now).apply();
        final Handler h = new Handler(Looper.getMainLooper());
        new Thread(new Runnable() {
            @Override public void run() {
                JSONArray apps;
                try { apps = StoreNet.json(StoreNet.base() + "/api/store/apps?vsel=1").optJSONArray("apps"); }
                catch (Throwable e) { p.edit().putLong(CHECKED, 0).apply(); return; }   // 没网：下次回到桌面再试
                if (apps == null) return;
                String line = SysUpdate.line();
                String told = "," + p.getString(TOLD, "") + ",";
                final List<String> names = new ArrayList<String>();
                StringBuilder nt = new StringBuilder();
                for (int i = 0; i < apps.length(); i++) {
                    JSONObject o = apps.optJSONObject(i);
                    if (o == null) continue;
                    String pkg = o.optString("package");
                    if (pkg.length() == 0 || pkg.startsWith("com.veradroid.")) continue;
                    int top = o.optInt("version_code"), inst;
                    try { inst = a.getPackageManager().getPackageInfo(pkg, 0).versionCode; } catch (Throwable e) { continue; }
                    if (inst <= 0 || inst >= top) continue;
                    boolean onRec = false;
                    JSONArray vs = o.optJSONArray("versions");
                    for (int k = 0; vs != null && k < vs.length(); k++) {
                        JSONObject v = vs.optJSONObject(k);
                        if (v != null && v.optInt("version_code") == inst
                                && ("," + v.optString("recommend_for", "").replace(" ", "") + ",").contains("," + line + ",")) onRec = true;
                    }
                    if (onRec) continue;
                    String key = pkg + ":" + top;
                    if (nt.length() > 0) nt.append(',');
                    nt.append(key);
                    if (told.contains("," + key + ",")) continue;
                    names.add(o.optString("name", pkg) + " " + o.optString("version_name", ""));
                }
                p.edit().putString(TOLD, nt.toString()).apply();   // 只留现在还有更新的，已经更新了的自然掉出去
                if (names.isEmpty()) return;
                h.post(new Runnable() { @Override public void run() {
                    if (a.isFinishing()) return;
                    // 第四十一轮：首次开机时这个框直接压在“上手”引导框上（两个框叠着）：引导开着就等它走完再弹
                    if (UiMode.oobeShowing()) { UiMode.runAfterOobe(this); return; }
                    StringBuilder sb = new StringBuilder();
                    for (int i = 0; i < names.size() && i < 6; i++) sb.append("· ").append(names.get(i)).append('\n');
                    if (names.size() > 6) sb.append(L.f("……等 {0} 个", names.size())).append('\n');
                    sb.append('\n').append(L.t("在商店里点应用旁边的“更新”就能装，数据保留。"));   // 逐段翻：应用名夹在中间，整段查表查不到
                    // 能关掉（群里：这个提醒能关吗）：点一下这行就不再提醒；设置 › 设备信息里能再打开
                    final android.widget.TextView off = Ui.text(a, "以后不再提醒  ›", 15, false);
                    off.setPadding(0, Ui.dp(a, 10), 0, Ui.dp(a, 4));
                    off.setOnClickListener(new android.view.View.OnClickListener() { @Override public void onClick(android.view.View v) {
                        p.edit().putBoolean(REMIND, false).apply();
                        off.setText(L.t("✓ 以后不再提醒（设置 › 设备信息里能再打开）"));
                    } });
                    new VeraDialog.Builder(a).title(L.f("{0} 个应用有新版本", names.size())).message(sb.toString()).view(off)
                        .negative("以后再说", null)
                        .positive("去商店", new Runnable() { @Override public void run() {
                            a.startActivity(new Intent(a, StoreActivity.class).putExtra("upd", true));   // 直接到“应用更新”
                        } }).show();
                } });
            }
        }, "store-upd").start();
    }
}
