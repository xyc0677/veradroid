package com.veradroid.ime;

import android.content.Context;

import java.util.HashMap;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 输入法自己的界面文字（键名、选项、状态行）：跟随 Android 系统语言（桌面“语言”设置会改系统语言，docs/i18n.md）。
 * 中文是原文；英文 / 日文查下面的表，查不到原样显示。拼音输入本身不变，“中”模式键不翻（它表示中文模式）。
 */
final class Tr {
    private Tr() { }

    private static final String[][] EN_JA = {
        // 中文, English, 日本語
        { "退格", "Delete", "削除" },
        { "重输", "Clear", "やり直し" },
        { "回车", "Return", "改行" },
        { "选项", "Options", "設定" },
        { "返回", "Back", "戻る" },
        { "输入法选项", "Keyboard options", "キーボードの設定" },
        { "编辑 · 选择中：用方向键扩大选区", "Edit · Selecting: use the arrow keys to extend", "編集 · 選択中：矢印キーで範囲を広げます" },
        { "编辑", "Edit", "編集" },
        { "数字", "Numbers", "数字" },
        { "符号 / 网址", "Symbols / URLs", "記号 / URL" },
        { "中文符号", "Chinese symbols", "中国語記号" },
        { "中符", "CN sym", "中記号" },
        { "英符", "EN sym", "英記号" },
        { "联想", "Suggestions", "予測" },
        { "拼音输入", "Pinyin", "ピンイン入力" },
        { "联想：上屏后给出下一个词", "Suggest the next word after each word", "予測：入力した語の次の語を候補に出す" },
        { "开", "On", "オン" },
        { "关", "Off", "オフ" },
        { "记住我打的词", "Remember words I type", "入力した語を記憶" },
        { "清除输入记录", "Clear typing history", "入力履歴を消去" },
        { "已清除输入记录", "Typing history cleared", "入力履歴を消去しました" },
        { "再点一次确认清除，不能恢复", "Tap again to clear. This can't be undone.", "もう一度タップすると消去します。元に戻せません" },
        { "返回键盘", "Back to keyboard", "キーボードに戻る" },
        { "空格", "space", "空白" },
        { "符", "#+=", "記号" },
        { "全选", "Select all", "全選択" },
        { "复制", "Copy", "コピー" },
        { "剪切", "Cut", "切り取り" },
        { "粘贴", "Paste", "貼り付け" },
        { "选择", "Select", "選択" },
        { "行首", "Line start", "行頭" },
        { "上移", "Up", "上へ" },
        { "行尾", "Line end", "行末" },
        { "撤销", "Undo", "取り消し" },
        { "左移", "Left", "左へ" },
        { "下移", "Down", "下へ" },
        { "右移", "Right", "右へ" },
        { "已全选", "All selected", "すべて選択しました" },
        { "剪切失败", "Couldn't cut", "切り取れませんでした" },
        { "复制失败", "Couldn't copy", "コピーできませんでした" },
        { "已剪切", "Cut", "切り取りました" },
        { "已复制", "Copied", "コピーしました" },
        { "请先选中文字（全选，或 选择 + 方向键）", "Select some text first (Select all, or Select + arrow keys)", "先に文字を選択してください（全選択、または 選択 + 矢印キー）" },
        { "已粘贴", "Pasted", "貼り付けました" },
        { "剪贴板是空的", "The clipboard is empty", "クリップボードは空です" },
        { "输入法测试", "Keyboard test", "キーボードのテスト" },
        { "点下面的输入框，用键盘输入 nihao，再点候选词；“编辑”键里有全选 / 复制 / 剪切 / 粘贴。",
          "Tap the box below, type nihao and tap a suggestion. The Edit key has Select all / Copy / Cut / Paste.",
          "下の入力欄をタップし、nihao と入力して候補をタップしてください。「編集」キーに全選択 / コピー / 切り取り / 貼り付けがあります。" },
        { "在这里输入…", "Type here…", "ここに入力…" },
        { "第二个输入框（粘贴到这里）", "Second box (paste here)", "2 つ目の入力欄（ここに貼り付け）" },
    };
    /** 带数字的句子：正则（中文） → 英文 / 日文，$1 是数字。 */
    private static final String[][] PATTERNS = {
        { "^已剪切 (\\d+) 字$", "Cut $1 characters", "$1 文字を切り取りました" },
        { "^已复制 (\\d+) 字$", "Copied $1 characters", "$1 文字をコピーしました" },
        { "^已粘贴 (\\d+) 字$", "Pasted $1 characters", "$1 文字を貼り付けました" },
        { "^(\\d+) 条$", "$1 entries", "$1 件" },
        { "^清除输入记录（(\\d+) 条）$", "Clear typing history ($1 entries)", "入力履歴を消去（$1 件）" },
    };
    private static final HashMap<String, String> EN = new HashMap<String, String>(), JA = new HashMap<String, String>();
    private static final Pattern[] PAT = new Pattern[PATTERNS.length];
    static {
        for (String[] r : EN_JA) { EN.put(r[0], r[1]); JA.put(r[0], r[2]); }
        for (int i = 0; i < PATTERNS.length; i++) PAT[i] = Pattern.compile(PATTERNS[i][0]);
    }

    /** zh / en / ja：系统语言 zh* 中文，ja* 日文，其它英文。 */
    static String lang(Context c) {
        Locale l = null;
        try { l = c.getResources().getConfiguration().locale; } catch (Throwable ignored) { }
        if (l == null) l = Locale.getDefault();
        String s = l.getLanguage();
        if (s == null || s.length() == 0 || s.startsWith("zh")) return "zh";
        return s.startsWith("ja") ? "ja" : "en";
    }

    static String t(Context c, String s) {
        if (s == null || c == null) return s;
        String l = lang(c);
        if ("zh".equals(l)) return s;
        String r = ("ja".equals(l) ? JA : EN).get(s);
        if (r != null) return r;
        for (int i = 0; i < PAT.length; i++) {
            Matcher m = PAT[i].matcher(s);
            if (m.matches()) return m.replaceFirst("ja".equals(l) ? PATTERNS[i][2] : PATTERNS[i][1]);
        }
        return s;
    }
}
