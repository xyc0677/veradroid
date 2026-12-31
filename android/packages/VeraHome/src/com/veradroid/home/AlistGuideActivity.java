package com.veradroid.home;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 网盘怎么连（批 A，docs/reader-roadmap.md 3.2）：百度网盘、阿里云盘、夸克、115、OneDrive、Google Drive 等都不开放给我们直连
 * （开发者资质 / 审核 / 收费），走 Alist / OpenList：用户在自己的电脑或 NAS 上登录网盘，挂成 WebDAV，再填进 VeraDroid。
 * 纯文字 + 一张示意图 + 项目主页二维码；不加载网页、不统计。
 */
public class AlistGuideActivity extends ImportBase {
    static final String HOME = "https://github.com/OpenListTeam/OpenList";

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        frame("网盘怎么连", null);
        action("添加 Alist 账号", true, new View.OnClickListener() { @Override public void onClick(View v) {
            if (getCallingActivity() != null) setResult(RESULT_OK);   // 从导入页来：回去直接弹出 Alist 模板
            else startActivity(new android.content.Intent(AlistGuideActivity.this, ImportActivity.class).putExtra("tpl", 1).addFlags(android.content.Intent.FLAG_ACTIVITY_NO_ANIMATION));
            finish();
        } });
        finishFrame("Cloud drives via Alist / OpenList");
        status.setText(L.t("百度网盘、阿里云盘、夸克、115、天翼云盘、OneDrive、Google Drive 都不让第三方随便直连。办法是用免费开源的 Alist / OpenList 把它们变成 WebDAV。"));

        list.addView(new Flow(this), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(120)));

        step("1", "找一台常开的机器装 OpenList",
            "家里的电脑、NAS（群晖、飞牛、威联通）、软路由都可以。OpenList 是 Alist 的社区延续版，两个用法一样，已经装了 Alist 的直接用。"
            + "\n下载：项目主页的 Releases 里有 Windows、macOS、Linux 版本；NAS 一般用 Docker 装（项目文档里有现成的命令）。"
            + "\n装好后在电脑浏览器打开 http://这台机器的IP:5244 ，第一次的管理员密码在启动日志里，也可以用命令重新设置。");
        step("2", "在 OpenList 里添加网盘",
            "管理 → 存储 → 添加，驱动选你的网盘（百度网盘、阿里云盘 Open、夸克、115、OneDrive、Google Drive……），按页面提示扫码登录或填令牌，挂载路径写成好认的名字，例如 /百度网盘。"
            + "\n你的网盘账号只存在你自己的机器上，VeraDroid 不经手。");
        step("3", "给 Kindle 开一个只读用户",
            "管理 → 用户 → 添加，勾上“WebDAV 读取”就够了（不用勾写入、删除）。用一个单独的用户，密码不要和网盘一样。");
        step("4", "在 Kindle 上添加账号",
            "导入书 → 添加云盘 → Alist / OpenList。地址填 http://这台机器的IP:5244/dav ，用户名、密码填第 3 步的。保存后会自动连一次，连上就能浏览、点书下载。");
        step("5", "下不动的时候",
            "有的网盘默认让 Kindle 直接去网盘服务器下载（302 跳转），会被限速或要求特定客户端：在 OpenList 的存储设置里把 WebDAV 策略改成“本地代理”，由你的机器转一道。百度网盘建议直接用本地代理。"
            + "\nKindle 和这台机器要在同一个 Wi-Fi；在外面用要自己做内网穿透，务必开 https 和强密码。");

        TextView q = Ui.text(this, "OpenList 项目主页（扫码在手机上看文档）", 14, true);
        q.setPadding(0, dp(18), 0, dp(6));
        list.addView(q);
        Bitmap bm = QrGen.make(HOME, dp(150));
        if (bm != null) {
            ImageView iv = new ImageView(this);
            iv.setImageBitmap(bm);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(150), dp(150));
            lp.gravity = Gravity.CENTER_HORIZONTAL;
            list.addView(iv, lp);
        }
        TextView url = Ui.text(this, HOME, 13, false);
        url.setGravity(Gravity.CENTER);
        url.setPadding(0, dp(4), 0, dp(16));
        list.addView(url);
    }

    private void step(String n, String title, String body) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setPadding(0, dp(14), 0, dp(4));
        TextView num = Ui.text(this, n, 20, true);
        num.setGravity(Gravity.CENTER);
        num.setTextColor(Color.WHITE);
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
        bg.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        bg.setColor(Color.BLACK);
        num.setBackground(bg);
        LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(dp(34), dp(34));
        np.rightMargin = dp(12);
        r.addView(num, np);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        TextView t = Ui.text(this, title, 18, true);
        t.setTextColor(Color.BLACK);
        col.addView(t);
        TextView bd = Ui.text(this, body, 15, false);
        bd.setTextColor(Color.BLACK);
        bd.setLineSpacing(0, 1.15f);
        bd.setPadding(0, dp(4), 0, 0);
        col.addView(bd);
        r.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        list.addView(r);
    }

    /** 示意图：网盘 → OpenList（你的电脑 / NAS）→ Kindle，三个框两支箭头，黑白线条。 */
    static final class Flow extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final String[][] boxes;
        Flow(Context c) {
            super(c);
            boxes = new String[][] {
                { L.t("网盘"), L.t("百度 · 阿里 · 夸克") },
                { "OpenList", L.t("你的电脑 / NAS") },
                { "Kindle", "WebDAV" } };
        }
        @Override protected void onDraw(Canvas c) {
            float d = getResources().getDisplayMetrics().density;
            float w = getWidth(), h = getHeight();
            float gap = 30 * d, bw = (w - gap * 2) / 3f, bh = h * 0.66f, top = (h - bh) / 2;
            for (int i = 0; i < 3; i++) {
                float l = i * (bw + gap);
                p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(Math.max(2, d * 1.2f)); p.setColor(Color.BLACK);
                c.drawRoundRect(new RectF(l + 1, top, l + bw - 1, top + bh), 8 * d, 8 * d, p);
                p.setStyle(Paint.Style.FILL);
                p.setTextAlign(Paint.Align.CENTER);
                p.setTypeface(Fonts.typeface(getContext()));
                p.setFakeBoldText(true); p.setTextSize(17 * d);
                c.drawText(boxes[i][0], l + bw / 2, top + bh * 0.45f, p);
                p.setFakeBoldText(false); p.setTextSize(12 * d);
                c.drawText(boxes[i][1], l + bw / 2, top + bh * 0.78f, p);
                if (i < 2) {
                    float ax = l + bw + 4 * d, bx = l + bw + gap - 4 * d, y = top + bh / 2;
                    p.setStrokeWidth(Math.max(2, d * 1.5f));
                    c.drawLine(ax, y, bx, y, p);
                    c.drawLine(bx, y, bx - 7 * d, y - 6 * d, p);
                    c.drawLine(bx, y, bx - 7 * d, y + 6 * d, p);
                }
            }
        }
    }
}
