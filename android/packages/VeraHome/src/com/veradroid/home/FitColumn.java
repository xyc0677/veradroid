package com.veradroid.home;

import android.content.Context;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.IdentityHashMap;
import java.util.Map;

/**
 * 竖排的一页内容，放不下时整页按比例缩小文字（#565）。
 * 字号是按“桌面字号”算的，可字形有多宽、行有多高要看用户换的系统字体：同样选“大”，有的字体（行距很大的书法 / 装饰字体）
 * 一页就装不下，下面几行被翻页条压住或切掉。这里测量时按实际字体量一遍：内容总高超过可用高度、或者标了单行的数字一行放不下，
 * 就把这一页所有文字一起按比例缩小（每次 8%，最多缩到 0.6 倍），标了 {@link #flex} 的固定高度块（图表）跟着缩。
 * 只在尺寸变化时重算，字号没变就不触发重新排版。
 */
class FitColumn extends LinearLayout {
    static final float MIN = 0.6f, STEP = 0.92f;

    private final Map<TextView, Float> base = new IdentityHashMap<TextView, Float>();
    private final Map<View, Integer> flexH = new IdentityHashMap<View, Integer>();
    private int lastW = -1, lastH = -1;
    private float scale = 1f;

    FitColumn(Context c) {
        super(c);
        setOrientation(VERTICAL);
    }

    /** 固定高度的块（图表），整页缩小时高度一起按比例缩；h = 原本的高度（像素）。 */
    void addFlex(View v, int h) {
        flexH.put(v, h);
        addView(v, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, h));
    }

    float scale() { return scale; }

    @Override protected void onMeasure(int wSpec, int hSpec) {
        int w = MeasureSpec.getSize(wSpec), h = MeasureSpec.getSize(hSpec);
        boolean bounded = MeasureSpec.getMode(hSpec) != MeasureSpec.UNSPECIFIED;
        if (w != lastW || h != lastH) {
            lastW = w; lastH = h;
            collect(this);
            float s = 1f;
            apply(s);
            int free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
            while (true) {
                super.onMeasure(wSpec, free);
                boolean tall = bounded && getMeasuredHeight() > h;
                if (!(tall || clipped(this)) || s <= MIN) break;
                s = Math.max(MIN, s * STEP);
                apply(s);
            }
            scale = s;
        }
        super.onMeasure(wSpec, hSpec);
    }

    private void collect(View v) {
        if (v instanceof TextView) {
            TextView t = (TextView) v;
            if (!base.containsKey(t)) base.put(t, t.getTextSize());
        } else if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) collect(g.getChildAt(i));
        }
    }

    private void apply(float s) {
        for (Map.Entry<TextView, Float> e : base.entrySet())
            e.getKey().setTextSize(TypedValue.COMPLEX_UNIT_PX, e.getValue() * s);   // 同一个值 TextView 自己不会重新排版
        for (Map.Entry<View, Integer> e : flexH.entrySet()) {
            ViewGroup.LayoutParams lp = e.getKey().getLayoutParams();
            int nh = Math.round(e.getValue() * s);
            if (lp != null && lp.height != nh) { lp.height = nh; e.getKey().setLayoutParams(lp); }
        }
    }

    /** 标了单行的文字（大数字）在给它的宽度里放不下。 */
    static boolean clipped(View v) {
        if (v instanceof TextView) {
            TextView t = (TextView) v;
            if (t.getMaxLines() != 1 || t.getMeasuredWidth() <= 0) return false;
            float need = t.getPaint().measureText(String.valueOf(t.getText()));
            return need > t.getMeasuredWidth() - t.getTotalPaddingLeft() - t.getTotalPaddingRight() + 0.5f;
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) if (clipped(g.getChildAt(i))) return true;
        }
        return false;
    }
}
