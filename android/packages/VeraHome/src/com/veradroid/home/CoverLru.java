package com.veradroid.home;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 按字节限量的 LRU（纯 Java，tests-jvm 能测；书库的内存封面缓存用它）。和 android.util.LruCache 一样“最近用到的留下”，
 * 但挤出去的值不回调、不 recycle：位图可能还挂在某个不可见的格子上，等那个格子换掉后由 GC 回收。
 * 只在一个线程（主线程）里用，不加锁。
 */
final class CoverLru<V> {
    interface Sizer<V> { int size(V v); }

    private final LinkedHashMap<String, V> map = new LinkedHashMap<String, V>(32, 0.75f, true);
    private final Sizer<V> sizer;
    private long max, bytes;

    CoverLru(long maxBytes, Sizer<V> s) { max = Math.max(1, maxBytes); sizer = s; }

    V get(String k) { return map.get(k); }

    void put(String k, V v) {
        if (k == null || v == null) return;
        V old = map.put(k, v);
        if (old != null) bytes -= sz(old);
        bytes += sz(v);
        trim();
    }

    V remove(String k) {
        V v = map.remove(k);
        if (v != null) bytes -= sz(v);
        return v;
    }

    void clear() { map.clear(); bytes = 0; }

    /** 改上限（换了屏幕方向 / 第一次知道是不是小内存机型），多出来的马上挤掉。 */
    void setMax(long maxBytes) { max = Math.max(1, maxBytes); trim(); }

    long max() { return max; }
    long bytes() { return bytes; }
    int size() { return map.size(); }
    java.util.Set<String> keys() { return map.keySet(); }

    /** 还放得下多少字节（预取下一页时看看能不能不挤掉当前这一页）。 */
    long room() { return Math.max(0, max - bytes); }

    private int sz(V v) { int s = sizer == null ? 1 : sizer.size(v); return Math.max(1, s); }

    private void trim() {
        // 至少留下最新的一张：一张比上限还大时也要能显示
        Iterator<Map.Entry<String, V>> it = map.entrySet().iterator();
        while (bytes > max && map.size() > 1 && it.hasNext()) {
            Map.Entry<String, V> e = it.next();
            bytes -= sz(e.getValue());
            it.remove();
        }
    }
}
