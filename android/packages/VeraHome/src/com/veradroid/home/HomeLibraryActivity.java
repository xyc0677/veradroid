package com.veradroid.home;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.util.Base64;
import android.util.Xml;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;
import org.xmlpull.v1.XmlPullParser;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 家庭书库（功能清单 R8）：浏览家里电脑 / NAS 上的 OPDS 书库（Calibre 内容服务器、Kavita、Komga 等），
 * 点一本就下载到本机书库（/sdcard/Books），下载完自动入库。只读：不改远端，不改原有书库。
 * 书库地址存在 prefs "homelib"（JSON 数组 name / url / user / pass），密码只存在这台 Kindle 上。
 */
public class HomeLibraryActivity extends Activity {
    private final Handler ui = new Handler(Looper.getMainLooper());
    private LinearLayout list;
    private TextView status;
    private View backBtn, searchBtn, moreBtn;
    private TextView titleView;

    /** 浏览路径：每一层是一个已解析的 feed */
    private final ArrayList<Feed> stack = new ArrayList<Feed>();
    private JSONObject source;   // 正在浏览的书库
    private volatile boolean busy;

    static final class Link { String href, type, rel, title; }
    static final class Entry { String title, author, summary; Link nav; final List<Link> acq = new ArrayList<Link>(); }
    static final class Feed {
        String url, title, next, search, searchTpl;
        final List<Entry> entries = new ArrayList<Entry>();
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.WHITE));
        getWindow().setWindowAnimations(0);

        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(Color.WHITE);
        page.setPadding(dp(16), dp(8), dp(16), dp(8));
        setContentView(page);

        titleView = Ui.text(this, "家庭书库", 30, true);
        titleView.setPadding(0, dp(8), 0, dp(4));
        page.addView(titleView);

        status = Ui.text(this, "", 14, false);
        status.setPadding(0, dp(4), 0, dp(6));
        page.addView(status);

        PageScrollView sv = new PageScrollView(this);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        sv.addView(list, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        page.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        actions.setPadding(0, dp(6), 0, dp(2));
        backBtn = Ui.button(this, "返回", 16, false, new View.OnClickListener() {
            @Override public void onClick(View v) { back(); }
        });
        actions.addView(backBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        searchBtn = Ui.button(this, "搜索", 16, false, new View.OnClickListener() {
            @Override public void onClick(View v) { searchDialog(); }
        });
        actions.addView(searchBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        moreBtn = Ui.button(this, "添加书库", 16, true, new View.OnClickListener() {
            @Override public void onClick(View v) { if (source == null) editSource(-1); else nextPage(); }
        });
        actions.addView(moreBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        page.addView(actions);
        Blocks.restyle(this, page, titleView, actions, "Home library / OPDS");
        showSources();
    }

    // ------------------------------------------------------------------ 书库列表

    private SharedPreferences sp() { return getSharedPreferences("homelib", MODE_PRIVATE); }

    private JSONArray sources() {
        try { return new JSONArray(sp().getString("sources", "[]")); } catch (Exception e) { return new JSONArray(); }
    }

    private void saveSources(JSONArray a) { sp().edit().putString("sources", a.toString()).apply(); }

    private void showSources() {
        source = null;
        stack.clear();
        list.removeAllViews();
        setTitle2(L.t("家庭书库"));
        searchBtn.setVisibility(View.GONE);
        ((TextView) moreBtn).setText(L.t("添加书库"));
        moreBtn.setVisibility(View.VISIBLE);
        JSONArray a = sources();
        if (a.length() == 0) {
            status.setText(L.t("把家里电脑或 NAS 上的书库连到这台 Kindle：能浏览、搜索，点一本就下载到本机书库。\n\n"
                + "支持 OPDS 书库：Calibre 的“内容服务器”（地址一般是 http://电脑的IP:8080/opds）、Kavita、Komga、安读等。"
                + "Kindle 和电脑要在同一个 Wi-Fi 里（或者书库有外网地址）。"));
            return;
        }
        status.setText(L.t("点一个书库开始浏览；长按可以修改或删除。"));
        for (int i = 0; i < a.length(); i++) {
            final int idx = i;
            JSONObject s = a.optJSONObject(i);
            if (s == null) continue;
            View row = row(s.optString("name", "书库"), s.optString("url"), new View.OnClickListener() {
                @Override public void onClick(View v) { open(idx); }
            });
            // 长按挂在里面那一行上：row() 返回的是外面一层（加分隔线用），触摸被可点击的里层接走，挂在外层永远收不到长按（#349 #354）
            ((ViewGroup) row).getChildAt(0).setOnLongClickListener(new View.OnLongClickListener() {
                @Override public boolean onLongClick(View v) { sourceMenu(idx); return true; }
            });
            list.addView(row);
        }
    }

    private void sourceMenu(final int idx) {
        new VeraDialog.Builder(this).title(sources().optJSONObject(idx).optString("name"))
            .items(new String[] { "修改", "删除" }, new VeraDialog.OnPick() {
                @Override public void onPick(int i) {
                    if (i == 0) { editSource(idx); return; }
                    JSONArray a = sources(), n = new JSONArray();
                    for (int k = 0; k < a.length(); k++) if (k != idx) n.put(a.opt(k));
                    saveSources(n);
                    showSources();
                }
            }).negative("取消", null).show();
    }

    private void editSource(final int idx) {
        JSONObject cur = idx >= 0 ? sources().optJSONObject(idx) : null;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        final EditText name = field(box, "名字", cur == null ? "我的书库" : cur.optString("name"), false);
        final EditText url = field(box, "地址（例如 http://192.168.1.10:8080/opds）", cur == null ? "http://" : cur.optString("url"), false);
        final EditText user = field(box, "用户名（没有就空着）", cur == null ? "" : cur.optString("user"), false);
        final EditText pass = field(box, "密码（没有就空着，只存在这台 Kindle 上）", cur == null ? "" : cur.optString("pass"), true);
        new VeraDialog.Builder(this).title(idx >= 0 ? "修改书库" : "添加书库").view(box)
            .negative("取消", null)
            .positive("保存", new Runnable() {
                @Override public void run() {
                    String u = url.getText().toString().trim();
                    if (!u.matches("(?i)https?://[^\\s/]+.*")) { VeraToast.show(HomeLibraryActivity.this, "地址要以 http:// 或 https:// 开头"); return; }
                    try {
                        JSONObject s = new JSONObject();
                        String nm = name.getText().toString().trim();
                        s.put("name", nm.length() > 0 ? nm : "书库");
                        s.put("url", u);
                        s.put("user", user.getText().toString().trim());
                        s.put("pass", pass.getText().toString());
                        JSONArray a = sources();
                        if (idx >= 0 && idx < a.length()) a.put(idx, s); else a.put(s);
                        saveSources(a);
                    } catch (Exception ignored) { }
                    showSources();
                }
            }).show();
    }

    private EditText field(LinearLayout box, String hint, String val, boolean secret) {
        TextView l = Ui.text(this, hint, 14, false);
        l.setPadding(0, dp(8), 0, dp(2));
        box.addView(l);
        EditText e = Ui.editText(this);
        e.setSingleLine(true);
        e.setText(val);
        e.setInputType(secret ? InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD
            : InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        box.addView(e, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return e;
    }

    // ------------------------------------------------------------------ 浏览

    private void open(int idx) {
        source = sources().optJSONObject(idx);
        if (source == null) return;
        stack.clear();
        load(source.optString("url"), false);
    }

    private void load(final String url, final boolean appendPage) {
        if (busy) return;
        busy = true;
        status.setText(L.t("正在打开…"));
        new Thread(new Runnable() {
            @Override public void run() {
                Feed f = null; String err = null;
                try { f = fetchFeed(url); } catch (Throwable t) { err = friendly(t); android.util.Log.w("VeraHomeLib", "open " + url.replaceAll("//[^/@]*@", "//") + ": " + t); }
                final Feed ff = f; final String ee = err;
                ui.post(new Runnable() { @Override public void run() {
                    busy = false;
                    if (isFinishing()) return;
                    if (ff == null) {
                        status.setText(L.t("打不开：" + ee));
                        if (stack.isEmpty()) { source = null; }
                        return;
                    }
                    if (appendPage && !stack.isEmpty()) {   // “下一页”：接在当前这一层后面
                        Feed top = stack.get(stack.size() - 1);
                        top.entries.addAll(ff.entries);
                        top.next = ff.next;
                    } else stack.add(ff);
                    render();
                }});
            }
        }, "HomeLib").start();
    }

    private void render() {
        if (stack.isEmpty()) { showSources(); return; }
        Feed f = stack.get(stack.size() - 1);
        setTitle2(f.title != null && f.title.length() > 0 ? f.title : source.optString("name", L.t("家庭书库")));
        list.removeAllViews();
        int books = 0, dirs = 0;
        for (final Entry e : f.entries) {
            if (!e.acq.isEmpty()) {
                books++;
                String sub = (e.author != null ? e.author + " · " : "") + formats(e);
                list.addView(row(shownTitle(e.title), sub, new View.OnClickListener() {
                    @Override public void onClick(View v) { download(e); }
                }));
            } else if (e.nav != null) {
                dirs++;
                list.addView(row(e.title + "  ›", e.summary, new View.OnClickListener() {
                    @Override public void onClick(View v) { load(e.nav.href, false); }
                }));
            }
        }
        status.setText(L.t(books > 0 ? "点一本书下载到本机书库" + (dirs > 0 ? "，点带 › 的进入下一层" : "") : (dirs > 0 ? "点一项进入" : "这里是空的")));
        searchBtn.setVisibility(f.search != null || f.searchTpl != null ? View.VISIBLE : View.GONE);
        ((TextView) moreBtn).setText(L.t("更多"));
        moreBtn.setVisibility(f.next != null ? View.VISIBLE : View.GONE);
    }

    private void nextPage() {
        if (stack.isEmpty()) return;
        Feed f = stack.get(stack.size() - 1);
        if (f.next != null) load(f.next, true);
    }

    private void back() {
        if (busy) return;
        if (stack.size() > 1) { stack.remove(stack.size() - 1); render(); return; }
        if (source != null) { showSources(); return; }
        finish();
    }

    @Override public void onBackPressed() { back(); }

    private void searchDialog() {
        if (stack.isEmpty()) return;
        final Feed f = stack.get(stack.size() - 1);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        final EditText q = field(box, "书名或作者", "", false);
        q.setInputType(InputType.TYPE_CLASS_TEXT);
        new VeraDialog.Builder(this).title("搜索书库").view(box).negative("取消", null)
            .positive("搜索", new Runnable() {
                @Override public void run() {
                    final String term = q.getText().toString().trim();
                    if (term.length() == 0) return;
                    busy = true;
                    status.setText(L.t("正在搜索…"));
                    new Thread(new Runnable() {
                        @Override public void run() {
                            String url = null, err = null;
                            try {
                                String tpl = f.searchTpl;
                                if (tpl == null && f.search != null) tpl = openSearchTemplate(f.search);
                                if (tpl == null) throw new Exception("这个书库不支持搜索");
                                url = tpl.replace("{searchTerms}", URLEncoder.encode(term, "UTF-8")).replaceAll("\\{[a-zA-Z:]+\\?\\}", "");
                            } catch (Throwable t) { err = friendly(t); }
                            final String uu = url, ee = err;
                            ui.post(new Runnable() { @Override public void run() {
                                busy = false;
                                if (uu == null) { status.setText(L.t(ee)); return; }
                                load(uu, false);
                            }});
                        }
                    }, "HomeLibSearch").start();
                }
            }).show();
    }

    // ------------------------------------------------------------------ 下载

    /** 挑一个 VeraDroid 能读的格式：EPUB > AZW3 > MOBI > PDF > FB2 > TXT > 其余 */
    private static final String[] PREF = { "epub", "azw3", "mobi", "pdf", "fb2", "txt", "cbz", "djvu" };

    static String ext(Link l) {
        String t = l.type == null ? "" : l.type.toLowerCase(Locale.US);
        if (t.contains("epub")) return "epub";
        if (t.contains("x-mobi8") || t.contains("azw3")) return "azw3";
        if (t.contains("mobipocket") || t.contains("x-mobi")) return "mobi";
        if (t.contains("pdf")) return "pdf";
        if (t.contains("fb2")) return "fb2";
        if (t.contains("text/plain")) return "txt";
        if (t.contains("cbz") || t.contains("comicbook")) return "cbz";
        if (t.contains("djvu")) return "djvu";
        String h = l.href == null ? "" : l.href.toLowerCase(Locale.US);
        int q = h.indexOf('?'); if (q >= 0) h = h.substring(0, q);
        int d = h.lastIndexOf('.');
        if (d >= 0 && h.length() - d <= 5) { String x = h.substring(d + 1); for (String p : PREF) if (p.equals(x)) return x; }
        return null;
    }

    private static String formats(Entry e) {
        StringBuilder s = new StringBuilder();
        for (Link l : e.acq) { String x = ext(l); if (x != null && s.indexOf(x.toUpperCase(Locale.US)) < 0) s.append(s.length() > 0 ? " / " : "").append(x.toUpperCase(Locale.US)); }
        return s.length() > 0 ? s.toString() : "其他格式";
    }

    private static Link best(Entry e) {
        for (String p : PREF) for (Link l : e.acq) if (p.equals(ext(l))) return l;
        return e.acq.isEmpty() ? null : e.acq.get(0);
    }

    private void download(final Entry e) {
        if (busy) return;
        final Link l = best(e);
        if (l == null) return;
        final String x = ext(l);
        if (x == null) { VeraToast.show(this, "这本书没有 VeraDroid 能读的格式"); return; }
        busy = true;
        status.setText(L.t("正在下载《" + shownTitle(e.title) + "》…"));
        new Thread(new Runnable() {
            @Override public void run() {
                String err = null; File out = null;
                try { out = fetchBook(l.href, shownTitle(e.title), x); } catch (Throwable t) { err = friendly(t); }
                if (out != null) { try { Lib.scan(HomeLibraryActivity.this, 0); } catch (Throwable ignored) { } }
                // R24：下载下来的书里写着书名的话，告诉用户书库里会显示成什么
                String mt = "";
                if (out != null) { try { if (Lib.showMeta) mt = Lib.readMeta(out)[0]; } catch (Throwable ignored) { } }
                final File oo = out; final String ee = err, metaTitle = mt;
                ui.post(new Runnable() { @Override public void run() {
                    busy = false;
                    if (isFinishing()) return;
                    if (oo == null) { status.setText(L.t("下载失败：" + ee)); return; }
                    status.setText(metaTitle.length() > 0 ? L.f("已下载到书库：《{0}》（{1}）", metaTitle, oo.getName()) : L.t("已下载到书库：" + oo.getName()));
                    VeraToast.show(HomeLibraryActivity.this, "已放到书库");
                }});
            }
        }, "HomeLibDl").start();
    }

    /**
     * R24：OPDS 的书名由书库服务器给（Calibre 等给的是真书名）；按文件夹出书的简单服务器常把文件名当书名（“123abc.epub”），
     * 列表里去掉结尾的扩展名。下载到本机后书库按书里写的书名显示（Lib / BookMeta）。
     */
    static String shownTitle(String t) {
        if (t == null) return "";
        String s = t.trim();
        String lo = s.toLowerCase(Locale.US);
        for (String x : new String[] { ".kepub.epub", ".epub", ".mobi", ".azw3", ".azw", ".pdf", ".txt", ".fb2", ".prc", ".cbz" }) {
            if (lo.endsWith(x) && s.length() > x.length()) return s.substring(0, s.length() - x.length()).trim();
        }
        return s;
    }

    private File fetchBook(String url, String title, String x) throws Exception {
        File dir = new File(Transfer.BOOKS);
        dir.mkdirs();
        String base = (title == null ? "book" : title).replaceAll("[\\\\/:*?\"<>|\\x00-\\x1f]", "_").trim();
        if (base.length() == 0) base = "book";
        if (base.length() > 80) base = base.substring(0, 80);
        File out = new File(dir, base + "." + x);
        for (int i = 2; out.exists() && i < 100; i++) out = new File(dir, base + " (" + i + ")." + x);
        File part = new File(dir, "." + out.getName() + ".part");
        HttpURLConnection c = conn(url);
        try {
            int code = c.getResponseCode();
            if (code == 401) throw new Exception("用户名或密码不对");
            if (code != 200) throw new Exception("HTTP " + code);
            InputStream in = c.getInputStream();
            OutputStream os = new FileOutputStream(part);
            try {
                byte[] buf = new byte[64 * 1024]; long total = 0; int n;
                while ((n = in.read(buf)) > 0) {
                    os.write(buf, 0, n); total += n;
                    if (total > 1024L * 1024 * 1024) throw new Exception("文件太大（超过 1 GB）");
                }
            } finally { try { os.close(); } catch (Exception ignored) { } try { in.close(); } catch (Exception ignored) { } }
            if (part.length() == 0) throw new Exception("下载到的是空文件");
            if (!part.renameTo(out)) throw new Exception("保存失败");
            out.setReadable(true, false);
            return out;
        } finally {
            c.disconnect();
            part.delete();
        }
    }

    // ------------------------------------------------------------------ 网络和 OPDS 解析

    private HttpURLConnection conn(String url) throws Exception {
        HttpURLConnection c = null;
        String u = url;
        for (int hop = 0; hop < 5; hop++) {   // 自己跟重定向（http ↔ https 之间 HttpURLConnection 不跟）
            c = (HttpURLConnection) new URL(u).openConnection();
            c.setConnectTimeout(10000);
            c.setReadTimeout(30000);
            c.setInstanceFollowRedirects(false);
            c.setRequestProperty("User-Agent", "VeraDroid-HomeLibrary/1");
            c.setRequestProperty("Accept", "application/atom+xml, application/opds+json, application/xml, text/xml, */*");
            String user = source == null ? "" : source.optString("user");
            if (user.length() > 0) {
                String tok = Base64.encodeToString((user + ":" + source.optString("pass")).getBytes("UTF-8"), Base64.NO_WRAP);
                c.setRequestProperty("Authorization", "Basic " + tok);
            }
            int code = c.getResponseCode();
            if (code >= 300 && code < 400) {
                String loc = c.getHeaderField("Location");
                c.disconnect();
                if (loc == null) throw new Exception("重定向没有地址");
                u = new URL(new URL(u), loc).toString();
                continue;
            }
            return c;
        }
        throw new Exception("重定向太多次");
    }

    private Feed fetchFeed(String url) throws Exception {
        HttpURLConnection c = conn(url);
        try {
            int code = c.getResponseCode();
            if (code == 401) throw new Exception("要用户名和密码（长按书库可以填）");
            if (code != 200) throw new Exception("HTTP " + code);
            String final_ = c.getURL().toString();
            String ct = c.getContentType() == null ? "" : c.getContentType().toLowerCase(Locale.ROOT);
            InputStream in = new java.io.BufferedInputStream(c.getInputStream());
            try {
                in.mark(512);
                byte[] head = new byte[512]; int hn = 0, r;
                while (hn < head.length && (r = in.read(head, hn, head.length - hn)) > 0) hn += r;
                in.reset();
                String hs = new String(head, 0, hn, "UTF-8").trim().toLowerCase(Locale.ROOT);
                if (hs.startsWith("\ufeff")) hs = hs.substring(1);
                // OPDS 2（JSON）：Komga / Kavita / BookOrbit 等新书库常用（#354）
                if (ct.contains("json") || hs.startsWith("{")) return parseJson(readAll(in), final_);
                if (hs.startsWith("<!doctype html") || hs.startsWith("<html") || ct.contains("text/html"))
                    throw new Exception("这个地址打开的是网页，不是 OPDS 书库：在书库网站的设置里找“OPDS 地址”（常以 /opds 结尾）");
                return parse(in, final_);
            } finally { in.close(); }
        } finally { c.disconnect(); }
    }

    private static String readAll(InputStream in) throws Exception {
        java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
        byte[] b = new byte[16384]; int n;
        while ((n = in.read(b)) > 0) { bo.write(b, 0, n); if (bo.size() > 8 * 1024 * 1024) throw new Exception("书库返回的内容太大"); }
        return bo.toString("UTF-8");
    }

    private static Link jlink(JSONObject o, String base) throws Exception {
        if (o == null || o.optString("href", "").length() == 0) return null;
        Link l = new Link();
        l.href = new URL(new URL(base), o.optString("href")).toString();
        l.type = o.optString("type", "");
        Object rel = o.opt("rel");
        l.rel = rel instanceof JSONArray ? ((JSONArray) rel).optString(0, "") : (rel == null ? "" : String.valueOf(rel));
        l.title = o.optString("title", null);
        return l;
    }

    /** OPDS 2.0：navigation（目录）、publications（书）、groups（分组里的两样）、links（next / search）。 */
    static Feed parseJson(String body, String base) throws Exception {
        JSONObject j = new JSONObject(body);
        Feed f = new Feed();
        f.url = base;
        JSONObject meta = j.optJSONObject("metadata");
        if (meta != null) f.title = meta.optString("title", null);
        JSONArray links = j.optJSONArray("links");
        for (int i = 0; links != null && i < links.length(); i++) {
            Link l = jlink(links.optJSONObject(i), base); if (l == null) continue;
            if ("next".equals(l.rel)) f.next = l.href;
            else if ("search".equals(l.rel)) {
                if (l.href.contains("%7BsearchTerms%7D") || l.href.contains("{searchTerms}") || links.optJSONObject(i).optBoolean("templated")) f.searchTpl = l.href.replace("%7BsearchTerms%7D", "{searchTerms}").replaceAll("\\{\\?[^}]*\\}", "");
                if (f.searchTpl != null && !f.searchTpl.contains("{searchTerms}")) f.searchTpl = f.searchTpl + (f.searchTpl.contains("?") ? "&" : "?") + "query={searchTerms}";
            }
        }
        boolean any = j.has("navigation") || j.has("publications") || j.has("groups");
        if (!any) throw new Exception("这个地址不是 OPDS 书库（没有目录也没有书）");
        addJson(f, j, base);
        JSONArray groups = j.optJSONArray("groups");
        for (int g = 0; groups != null && g < groups.length(); g++) { JSONObject go = groups.optJSONObject(g); if (go != null) addJson(f, go, base); }
        return f;
    }

    private static void addJson(Feed f, JSONObject j, String base) throws Exception {
        JSONArray nav = j.optJSONArray("navigation");
        for (int i = 0; nav != null && i < nav.length(); i++) {
            JSONObject o = nav.optJSONObject(i); Link l = jlink(o, base); if (l == null) continue;
            Entry e = new Entry(); e.title = o.optString("title", "（没有名字）"); e.nav = l; f.entries.add(e);
        }
        JSONArray pubs = j.optJSONArray("publications");
        for (int i = 0; pubs != null && i < pubs.length(); i++) {
            JSONObject o = pubs.optJSONObject(i); if (o == null) continue;
            JSONObject m = o.optJSONObject("metadata");
            Entry e = new Entry();
            e.title = m == null ? null : m.optString("title", null);
            if (m != null) {
                Object au = m.opt("author");
                if (au instanceof JSONArray) au = ((JSONArray) au).opt(0);
                e.author = au instanceof JSONObject ? ((JSONObject) au).optString("name", null) : (au instanceof String ? (String) au : null);
                String d = m.optString("description", "").replaceAll("<[^>]+>", "").trim();
                if (d.length() > 0) e.summary = d.length() > 80 ? d.substring(0, 80) + "…" : d;
            }
            if (e.title == null) e.title = "（没有书名）";
            JSONArray ls = o.optJSONArray("links");
            for (int k = 0; ls != null && k < ls.length(); k++) {
                Link l = jlink(ls.optJSONObject(k), base); if (l == null) continue;
                if (l.rel.startsWith("http://opds-spec.org/acquisition")) { if (!l.rel.contains("borrow") && !l.rel.contains("buy") && !l.rel.contains("subscribe")) e.acq.add(l); }
                else if ((l.type.contains("opds+json") || l.type.contains("atom+xml")) && e.nav == null && !"self".equals(l.rel)) e.nav = l;
            }
            f.entries.add(e);
        }
    }

    static Feed parse(InputStream in, String base) throws Exception {
        XmlPullParser p = Xml.newPullParser();
        p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false);
        p.setInput(in, null);
        Feed f = new Feed();
        f.url = base;
        Entry cur = null;
        boolean sawFeed = false;
        String text = null;
        for (int ev = p.getEventType(); ev != XmlPullParser.END_DOCUMENT; ev = p.next()) {
            if (ev == XmlPullParser.START_TAG) {
                String n = local(p.getName());
                text = null;
                if (n.equals("feed")) sawFeed = true;
                else if (n.equals("entry")) cur = new Entry();
                else if (n.equals("link")) {
                    Link l = new Link();
                    l.href = attr(p, "href"); l.type = attr(p, "type"); l.rel = attr(p, "rel"); l.title = attr(p, "title");
                    if (l.href == null) continue;
                    l.href = new URL(new URL(base), l.href).toString();
                    String rel = l.rel == null ? "" : l.rel;
                    String type = l.type == null ? "" : l.type;
                    if (cur != null) {
                        if (rel.startsWith("http://opds-spec.org/acquisition")) { if (!rel.contains("borrow") && !rel.contains("buy") && !rel.contains("subscribe")) cur.acq.add(l); }
                        else if (type.contains("atom+xml") && !rel.contains("image") && !rel.contains("thumbnail") && !rel.equals("alternate") && cur.nav == null) cur.nav = l;
                        else if (rel.equals("alternate") && type.contains("atom+xml") && cur.nav == null) cur.nav = l;
                    } else {
                        if (rel.equals("next")) f.next = l.href;
                        else if (rel.equals("search")) {
                            if (type.contains("opensearchdescription")) f.search = l.href;
                            else if (l.href.contains("%7BsearchTerms%7D") || l.href.contains("{searchTerms}")) f.searchTpl = l.href.replace("%7BsearchTerms%7D", "{searchTerms}");
                        }
                    }
                }
            } else if (ev == XmlPullParser.TEXT) {
                text = p.getText();
            } else if (ev == XmlPullParser.END_TAG) {
                String n = local(p.getName());
                String t = text == null ? null : text.trim();
                if (cur != null) {
                    if (n.equals("title") && t != null && cur.title == null) cur.title = t;
                    else if (n.equals("name") && t != null && cur.author == null) cur.author = t;
                    else if ((n.equals("content") || n.equals("summary")) && t != null && cur.summary == null) cur.summary = t.length() > 80 ? t.substring(0, 80) + "…" : t;
                    else if (n.equals("entry")) { if (cur.title == null) cur.title = "（没有书名）"; f.entries.add(cur); cur = null; }
                } else if (n.equals("title") && t != null && f.title == null) f.title = t;
                text = null;
            }
        }
        if (!sawFeed) throw new Exception("这个地址不是 OPDS 书库（Calibre 的地址一般以 /opds 结尾）");
        return f;
    }

    private String openSearchTemplate(String url) throws Exception {
        HttpURLConnection c = conn(url);
        try {
            if (c.getResponseCode() != 200) throw new Exception("搜索不可用（HTTP " + c.getResponseCode() + "）");
            XmlPullParser p = Xml.newPullParser();
            p.setInput(c.getInputStream(), null);
            String fallback = null;
            for (int ev = p.getEventType(); ev != XmlPullParser.END_DOCUMENT; ev = p.next()) {
                if (ev == XmlPullParser.START_TAG && local(p.getName()).equals("Url")) {
                    String tpl = attr(p, "template"), type = attr(p, "type");
                    if (tpl == null) continue;
                    tpl = new URL(new URL(url), tpl.replace("{searchTerms}", "SEARCHTERMS")).toString().replace("SEARCHTERMS", "{searchTerms}");
                    if (type != null && type.contains("atom")) return tpl;
                    if (fallback == null) fallback = tpl;
                }
            }
            return fallback;
        } finally { c.disconnect(); }
    }

    private static String local(String n) { int i = n.indexOf(':'); return i >= 0 ? n.substring(i + 1) : n; }

    private static String attr(XmlPullParser p, String name) {
        for (int i = 0; i < p.getAttributeCount(); i++) if (local(p.getAttributeName(i)).equals(name)) return p.getAttributeValue(i);
        return null;
    }

    private static String friendly(Throwable t) {
        if (t instanceof java.net.UnknownHostException) return "找不到这个地址（主机名不对，或者 Kindle 没联网）";
        if (t instanceof java.net.ConnectException) return "连不上（电脑没开、书库没启动，或者不在同一个 Wi-Fi）";
        if (t instanceof java.net.SocketTimeoutException) return "等太久没有回应";
        if (t instanceof org.xmlpull.v1.XmlPullParserException || t instanceof org.json.JSONException) return "这个地址不是 OPDS 书库（Calibre 的地址一般以 /opds 结尾）";
        if (t instanceof javax.net.ssl.SSLException) return "https 证书不被信任（自己签的证书或证书过期）：换成 http:// 地址试试";
        if (t instanceof java.net.MalformedURLException) return "地址格式不对：" + t.getMessage();
        String m = t.getMessage();
        return m == null || m.length() == 0 ? t.getClass().getSimpleName() : m;
    }

    // ------------------------------------------------------------------ 小部件

    private View row(String title, String sub, View.OnClickListener l) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.VERTICAL);
        r.setPadding(0, dp(12), 0, dp(12));
        TextView t = Ui.text(this, title, 18, false);
        t.setTextColor(Color.BLACK);
        r.addView(t);
        if (sub != null && sub.length() > 0) {
            TextView s = Ui.text(this, sub, 13, false);
            s.setPadding(0, dp(2), 0, 0);
            r.addView(s);
        }
        r.setClickable(true);
        r.setOnClickListener(l);
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.addView(r);
        View rule = new View(this);
        rule.setBackgroundColor(Color.BLACK);
        wrap.addView(rule, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1));
        return wrap;
    }

    private void setTitle2(String s) { if (titleView != null && titleView.getParent() != null) titleView.setText(s); else status.setTag(s); }

    private int dp(int v) { return Ui.dp(this, v); }

    @Override protected void onDestroy() {
        ui.removeCallbacksAndMessages(null);
        StatusBarService.suppress(this, false);
        super.onDestroy();
    }

    @Override protected void onResume() {
        super.onResume();
        StatusBarService.suppress(this, StatusBarService.hideOnSubPage(this));
        StatusBarService.refresh(this);
    }

    @Override protected void onPause() {
        StatusBarService.suppress(this, false);
        StatusBarService.refresh(this);
        super.onPause();
    }

    static void open(Context c) {
        c.startActivity(new android.content.Intent(c, HomeLibraryActivity.class).addFlags(android.content.Intent.FLAG_ACTIVITY_NO_ANIMATION));
    }
}
