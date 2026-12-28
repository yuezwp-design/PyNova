package com.yuez.yupy;

import android.app.Activity;
import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.TextView;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.text.DateFormat;
import java.text.NumberFormat;
import java.util.Date;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/** Runtime UI localisation. Chinese is the source language; English has a
 * full main-surface dictionary in assets, other locales localise core
 * labels and fall back to English for long copy. View-tree translation
 * covers direct setText calls; originals are tagged so switching back
 * restores Chinese without losing user data. */
public final class I18n {
    public static final String[][] LANGUAGES = {
            {"system", "跟随系统 · System"}, {"zh", "简体中文"},
            {"zh-TW", "繁體中文"}, {"en", "English"},
            {"ja", "日本語"}, {"ko", "한국어"}, {"es", "Español"},
            {"fr", "Français"}, {"de", "Deutsch"}, {"ru", "Русский"},
            {"ar", "العربية"}, {"pt", "Português"}, {"hi", "हिन्दी"},
            {"id", "Bahasa Indonesia"}, {"vi", "Tiếng Việt"}, {"th", "ไทย"},
            {"tr", "Türkçe"}, {"it", "Italiano"}, {"nl", "Nederlands"},
            {"pl", "Polski"}, {"uk", "Українська"}, {"fa", "فارسی"},
            {"ur", "اردو"}};
    public static final int TAG_NO_I18N = 0x7f0a7004;
    private static final int TAG_ORIG = 0x7f0a7001;
    private static final int TAG_ORIG_HINT = 0x7f0a7002;
    private static final int TAG_ORIG_DESC = 0x7f0a7003;
    private static final int TAG_I18N_STATE = 0x7f0a7005;
    // Language last applied to an Activity's decor view.
    private static final int TAG_APPLIED_LANG = 0x7f0a7006;
    // Exact values we set, so restore can tell our
    // translation from newer dynamic page data (vc374).
    private static final int TAG_TR_TEXT = 0x7f0a7007;
    private static final int TAG_TR_HINT = 0x7f0a7008;
    private static final int TAG_TR_DESC = 0x7f0a7009;
    private static Map<String, String> en;
    // Only the active language's core map is kept (keys-once asset,
    // core.en dropped as an exact subset of the en dictionary).
    private static String coreLang;
    private static Map<String, String> coreMap;
    private static final Map<String,String> cache=new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.Map<Map<String,String>,java.util.List<Map.Entry<String,String>>> sortedCache=new java.util.IdentityHashMap<>();
    private static synchronized java.util.List<Map.Entry<String,String>> sortedEntries(Map<String,String> dict){java.util.List<Map.Entry<String,String>> l=sortedCache.get(dict);if(l==null){l=new java.util.ArrayList<>(dict.entrySet());l.sort((a,b)->b.getKey().length()-a.getKey().length());sortedCache.put(dict,l);}return l;}

    private I18n() {}

    private static volatile String resolvedCache;
    private static volatile String resolvedForValue;
    private static volatile String resolvedForLang;
    private static volatile String resolvedForCountry;
    private static volatile String resolvedForScript;

    public static String resolved(Context c) {
        // Hot path (288): resolved() runs per Ui.text(); the
        // old body built a Prefs, a toLanguageTag() and a
        // concatenated key string on every call. Compare the
        // cached inputs field-wise instead -- Locale getters
        // return the stored strings, nothing allocates on a
        // hit, and a language/system-locale change misses.
        String v = Prefs.languageOf(c);
        Locale dl = Locale.getDefault();
        if (resolvedCache != null
                && v.equals(resolvedForValue)
                && dl.getLanguage().equals(resolvedForLang)
                && dl.getCountry().equals(resolvedForCountry)
                && dl.getScript().equals(resolvedForScript)) {
            return resolvedCache;
        }
        String out;
        if (!"system".equals(v)) {
            out = v;
        } else {
            String sys = dl.getLanguage();
            out = "en";
            for (String[] l : LANGUAGES) if (l[0].equals(sys)) out = sys;
            if ("zh".equals(sys) && ("Hant".equals(dl.getScript())
                    || "TW".equals(dl.getCountry())
                    || "HK".equals(dl.getCountry())
                    || "MO".equals(dl.getCountry()))) {
                out = "zh-TW";
            }
        }
        resolvedForValue = v;
        resolvedForLang = dl.getLanguage();
        resolvedForCountry = dl.getCountry();
        resolvedForScript = dl.getScript();
        resolvedCache = out;
        return out;
    }

    /** Warm the active language's dictionary off the UI thread
     *  (perf audit P2-11): the first Ui.text() in a non-Chinese
     *  UI used to read + parse the assets JSON synchronously on
     *  the first frame. Loaders are synchronized, so a first
     *  frame that beats the warm-up still loads correctly. */
    public static void preload(Context c) {
        if (c == null) return;
        final Context app = c.getApplicationContext();
        final String lang = resolved(app);
        if ("zh".equals(lang)) return;
        new Thread(() -> {
            try {
                if ("zh-TW".equals(lang)) {
                    zhTw(app);
                } else {
                    core(app, lang);
                    en(app);
                }
            } catch (Exception ignored) {
            }
        }, "yupy-i18n-preload").start();
    }

    public static Locale locale(Context c) {
        String r = resolved(c);
        if ("zh".equals(r)) return Locale.SIMPLIFIED_CHINESE;
        if ("zh-TW".equals(r)) return Locale.TRADITIONAL_CHINESE;
        return Locale.forLanguageTag(r);
    }

    public static boolean rtl(Context c) {
        String r = resolved(c);
        return "ar".equals(r) || "fa".equals(r) || "ur".equals(r);
    }

    public static String languageName(Context c) {
        String v = Prefs.languageOf(c);
        for (String[] l : LANGUAGES) if (l[0].equals(v)) return l[1];
        return v;
    }

    private static synchronized Map<String, String> en(Context c) {
        if (en != null) return en;
        en = new HashMap<>();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(
                c.getAssets().open("i18n_en.json"), StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = r.readLine()) != null) sb.append(line);
            JSONObject o = new JSONObject(sb.toString());
            java.util.Iterator<String> it = o.keys();
            while (it.hasNext()) {
                String k = it.next();
                en.put(k, o.optString(k, k));
            }
        } catch (Exception ignored) {
        }
        return en;
    }

    private static Map<String, String> zhTw;

    private static synchronized Map<String, String> zhTw(Context c) {
        if (zhTw != null) return zhTw;
        zhTw = new HashMap<>();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(
                c.getAssets().open("i18n_zh_tw.json"), StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = r.readLine()) != null) sb.append(line);
            JSONObject o = new JSONObject(sb.toString());
            java.util.Iterator<String> it = o.keys();
            while (it.hasNext()) {
                String k = it.next();
                zhTw.put(k, o.optString(k, k));
            }
        } catch (Exception ignored) {
        }
        return zhTw;
    }

    private static synchronized Map<String, String> core(Context c, String lang) {
        if ("en".equals(lang) || "zh-TW".equals(lang)) return null;
        if (lang.equals(coreLang) && coreMap != null) return coreMap;
        Map<String, String> map = new HashMap<>();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(
                c.getAssets().open("i18n_core.json"), StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = r.readLine()) != null) sb.append(line);
            JSONObject o = new JSONObject(sb.toString());
            org.json.JSONArray keys = o.optJSONArray("k");
            JSONObject v = o.optJSONObject("v");
            org.json.JSONArray vals = v == null ? null : v.optJSONArray(lang);
            if (keys != null && vals != null) {
                int n = Math.min(keys.length(), vals.length());
                for (int i = 0; i < n; i++) {
                    String k = keys.optString(i, "");
                    if (!k.isEmpty()) map.put(k, vals.optString(i, k));
                }
            }
        } catch (Exception ignored) {
        }
        coreLang = lang;
        coreMap = map;
        return map;
    }

    /** Translate one UI string; user content/code without an exact
     * dictionary hit is returned unchanged. */
    private static final java.util.regex.Pattern FILE_LIKE =
            java.util.regex.Pattern.compile(
                    "(?i)\\.(py|json|txt|md|apk|zip|png|jpe?g|gif|webp|html?|css|js|java|kt|c|cpp|h|sh|log|csv|xml|ya?ml|toml|ini|whl|tar|gz)\\b");

    public static String t(Context c, String s) {
        if (s == null || s.isEmpty()) return s;
        String lang = resolved(c);
        if ("zh".equals(lang)) return s;
        String ck=lang+"\0"+s; String hit=cache.get(ck); if(hit!=null)return hit;
        boolean tw = "zh-TW".equals(lang);
        Map<String, String> cm = tw ? zhTw(c) : core(c, lang);
        // Bound the cache on exact hits too: only the substring
        // path below used to clear it, so a long non-Chinese
        // session grew it without limit.
        if (cache.size() > 6000) cache.clear();
        if (cm != null && cm.containsKey(s)) {cache.put(ck,cm.get(s));return cm.get(s);}
        String v = tw ? null : en(c).get(s);
        // Exact-hit English fallback for every locale: short core
        // misses （主题/未启用） used to stay Chinese because the
        // substring scan below only takes keys of 4+ chars.
        if (v != null) {cache.put(ck,v);return v;}
        // No exact UI-string hit: a file name / path / URL that
        // merely contains a UI word （设置.py · 2KB, 我的/设置/笔记）
        // is user data, not UI copy — substring replacement used
        // to mistranslate it. Exact dictionary hits above (real
        // UI strings mentioning .py) still translate.
        // No Han characters = already-translated / numeric / file
        // text: dictionary keys all contain Han, so the substring
        // scan below could never match. Skip it entirely.
        boolean hasHan = false;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch >= 0x4e00 && ch <= 0x9fff) { hasHan = true; break; }
        }
        if (!hasHan) {
            cache.put(ck, s);
            return s;
        }
        // vc374: a path-like user string (我的设置/笔记)
        // also keeps its words; the old guard only knew
        // /data/ and ://, so 设置 inside a filename was
        // substring-translated.
        if (FILE_LIKE.matcher(s).find() || s.contains("/data/")
                || s.contains("://")
                || (s.contains("/") && s.length() < 200
                        && s.indexOf(' ') < 0
                        && s.indexOf('。') < 0
                        && s.indexOf('，') < 0)) {
            cache.put(ck, s);
            return s;
        }
        // Dynamic fragments: core first, then English fallback.
        // Longest keys first; boundary fragments (>=2 chars with
        // leading/trailing space or punctuation) also participate.
        String out = s;
        // First-char prefilter: a key cannot match unless its first
        // char occurs in the text; replacements add their chars so
        // chained matches keep the exact original semantics while
        // most of the 2,460-entry scan is skipped per cache miss.
        java.util.Set<Character> present = new java.util.HashSet<>();
        for (int i = 0; i < out.length(); i++) present.add(out.charAt(i));
        java.util.List<Map<String, String>> dicts = new java.util.ArrayList<>();
        if (cm != null) dicts.add(cm);
        if (!tw) dicts.add(en(c));
        for (Map<String, String> dict : dicts) {
            java.util.List<Map.Entry<String, String>> entries =
                    sortedEntries(dict);
            for (Map.Entry<String, String> e : entries) {
                String k = e.getKey();
                if (k.isEmpty() || !present.contains(k.charAt(0))) continue;
                boolean boundary = k.length() >= 2
                        && (Character.isWhitespace(k.charAt(0))
                        || Character.isWhitespace(k.charAt(k.length() - 1))
                        || !Character.isLetterOrDigit(k.charAt(0))
                        || !Character.isLetterOrDigit(k.charAt(k.length() - 1)));
                if ((k.length() >= 4 || boundary) && out.contains(k)) {
                    out = out.replace(k, e.getValue());
                    String val = e.getValue();
                    for (int i = 0; i < val.length(); i++) {
                        present.add(val.charAt(i));
                    }
                } else if (k.length() >= 2 && k.length() <= 3
                        && out.contains(k)) {
                    // vc401: short words （清华源/卸载） inside a
                    // dynamic concatenation ("Python 3.12 ·
                    // 清华源", "anyio，Version 4.16.0，卸载")
                    // never translated: the substring scan only
                    // took 4+ char keys. Replace a 2-3 char key
                    // only where both neighbours are non-Han, so
                    // it cannot bite inside a longer Chinese word.
                    String replaced = replaceBounded(out, k, e.getValue());
                    if (!replaced.equals(out)) {
                        out = replaced;
                        String val = e.getValue();
                        for (int i = 0; i < val.length(); i++) {
                            present.add(val.charAt(i));
                        }
                    }
                }
            }
        }
        if (tw) out = zhTwChars(out);
        else if (!out.equals(s)) {
            // vc401: a translated dynamic string kept fullwidth
            // separators from its Chinese template
            // ("Appearance，App theme..."). Exact-hit strings
            // already carry English punctuation; only this
            // substring path needs normalising.
            out = normalizePunct(out);
        }
        if (cache.size() > 6000) cache.clear(); cache.put(ck,out); return out;
    }

    /** Separator for joining translated fragments in a
     *  content description, in the current language's style.
     *  Builders that hard-coded "，" left a fullwidth comma in
     *  English descriptions, and the apply() resume fast path
     *  never rescanned rows rebuilt after a language switch. */
    public static String sep(Context c) {
        String lang = resolved(c);
        return ("zh".equals(lang) || "zh-TW".equals(lang))
                ? "，" : ", ";
    }

    static String normalizePunct(String s) {
        if (s == null) return null;
        return s.replace("，", ", ").replace("：", ": ")
                .replace("。", ". ").replace("、", ", ")
                .replace("（", " (").replace("）", ") ");
    }

    /** Replace key only where both neighbours are non-Han. */
    private static String replaceBounded(String s, String k, String v) {
        StringBuilder out = null;
        int from = 0;
        while (true) {
            int at = s.indexOf(k, from);
            if (at < 0) break;
            int end = at + k.length();
            boolean leftOk = at == 0 || !isHan(s.charAt(at - 1));
            boolean rightOk = end >= s.length() || !isHan(s.charAt(end));
            if (leftOk && rightOk) {
                if (out == null) out = new StringBuilder();
                out.append(s, from, at).append(v);
                from = end;
            } else {
                if (out != null) out.append(s, from, at + 1);
                from = at + 1;
            }
        }
        if (out == null) return s;
        out.append(s, from, s.length());
        return out.toString();
    }

    private static boolean isHan(char ch) {
        return ch >= 0x4e00 && ch <= 0x9fff;
    }

    // Residual simplified -> traditional characters (310):
    // the zh-TW dictionary is exact/substring based, so a
    // newer UI string with no dictionary entry (打开文件,
    // IDE 工具（项目）, 预设主题) stayed simplified on a
    // 繁體 page. After the dictionary pass, convert the
    // unambiguous simplified characters that remain.
    // Ambiguous ones （复/制/干/系/面） are deliberately
    // absent: their traditional form depends on the word.
    private static final String ZH_TW_CHARS = "开開关關这這个個为為点點时時页頁项項题題预預设設风風颜顏长長与與话話语語试試请請调調运運过過还還进進远遠发發现現间間问問书書读讀写寫听聽说說课課验驗证證认認识識让讓经經结結红紅绿綠蓝藍门門阅閱谁誰谢謝谈談论論访訪评評诉訴词詞译譯诗詩诚誠诞誕询詢该該详詳误誤顺順须須领領频頻飞飛饭飯饮飲馆館马馬骑騎鱼魚鸟鳥鸡雞鸭鴨鹅鵝黄黃齐齊齿齒龙龍龟龜暂暫览覽录錄删刪规規则則选選择擇换換键鍵启啟闭閉显顯隐隱载載输輸补補检檢测測错錯细細历歷记記备備动動继繼续續断斷栈棧变變数數类類对對属屬参參异異抛拋获獲终終导導块塊库庫装裝筛篩组組标標签籤创創编編辑輯销銷径徑称稱扩擴阶階层層级級别別状狀态態栏欄边邊圆圓阴陰阳陽饱飽宽寬横橫竖豎锁鎖权權绝絕许許义義员員职職业業专專兴興爱愛欢歡乐樂忧憂伤傷难難简簡单單杂雜乱亂汇匯币幣账帳户戶银銀贷貸储儲财財务務税稅费費价價优優满滿减減赠贈购購车車订訂货貨质質范範号號码碼维維护護险險胁脅击擊御禦墙牆诈詐骗騙钓釣广廣荐薦热熱闻聞讯訊趋趨势勢报報计計图圖线線饼餅达達卫衛纬緯离離温溫湿濕气氣压壓云雲雾霧帧幀声聲滤濾镜鏡转轉场場叠疊缩縮并並采採样樣响響迟遲强強锐銳贴貼统統总總么麼吗嗎顾顧愿願临臨随隨归歸纳納据據档檔溃潰闪閃顿頓败敗执執册冊头頭学學丝絲邮郵视視绑綁宝寶联聯电電体體软軟网網画畫买買卖賣浏瀏无無当當带帶后後会會没沒机機钮鈕赖賴丢丟于於们們来來国國";

    private static String zhTwChars(String s) {
        StringBuilder out = null;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            int at = ZH_TW_CHARS.indexOf(ch);
            if (at >= 0 && at % 2 == 0) {
                if (out == null) {
                    out = new StringBuilder(s.length());
                    out.append(s, 0, i);
                }
                out.append(ZH_TW_CHARS.charAt(at + 1));
            } else if (out != null) {
                out.append(ch);
            }
        }
        return out == null ? s : out.toString();
    }

    public static String formatDate(Context c, long time) {
        return DateFormat.getDateTimeInstance(DateFormat.MEDIUM,
                DateFormat.SHORT, locale(c)).format(new Date(time));
    }

    public static String formatNumber(Context c, long n) {
        return NumberFormat.getInstance(locale(c)).format(n);
    }

    /** Translate a whole view tree in place, tagging originals. */
    public static void apply(Activity a) {
        if (a == null || a.getWindow() == null) return;
        View decor = a.getWindow().getDecorView();
        decor.setLayoutDirection(rtl(a)
                ? View.LAYOUT_DIRECTION_RTL : View.LAYOUT_DIRECTION_LTR);
        // Resume fast path (266, perf audit P1-7): apply() runs
        // on every onActivityResumed, and a non-Chinese UI used
        // to pay three full-tree scans (now + 120ms + 600ms)
        // per resume even when the language never changed --
        // thousands of views on a long AI history. The decor
        // tag remembers which language this exact tree was
        // last scanned for; same language = already translated,
        // skip. A fresh Activity (new decor, no tag) or a real
        // language change still scans. New rows built while
        // away go through Ui.text(), which translates at
        // creation, so they do not need the resume scan.
        String lang = resolved(a);
        Object applied = decor.getTag(TAG_APPLIED_LANG);
        if (lang.equals(applied)) return;
        decor.setTag(TAG_APPLIED_LANG, lang);
        if ("zh".equals(lang)) {
            // Switching back to Chinese must restore tagged
            // originals, but only on a tree that was actually
            // translated before (tag was a non-zh language).
            // Per-decor instead of the old process-global flag:
            // restoring one page must not mark every other
            // stacked page as already restored.
            if (applied instanceof String) restoreView(decor);
            return;
        }
        applyView(a, decor);
        // Dynamic rows/dialogs often land a frame later. Guard
        // each delayed pass: if the language changed again in
        // between, the next resume rescans for the new one.
        decor.postDelayed(() -> {
            if (lang.equals(resolved(a))) applyView(a, decor);
        }, 120);
        decor.postDelayed(() -> {
            if (lang.equals(resolved(a))) applyView(a, decor);
        }, 600);
    }

    private static void restoreView(View v) {
        if (v == null) return;
        // vc374: only restore a value that still holds our
        // translation; a label the page updated meanwhile
        // (dynamic status/count) must not revert to the
        // stale original on switching back to Chinese.
        Object od = v.getTag(TAG_ORIG_DESC);
        if (od instanceof String && v.getContentDescription() != null
                && v.getContentDescription().toString()
                        .equals(v.getTag(TAG_TR_DESC))) {
            v.setContentDescription((String) od);
        }
        if (v instanceof TextView) {
            TextView tv = (TextView) v;
            Object ot = tv.getTag(TAG_ORIG);
            if (ot instanceof String && tv.getText() != null
                    && tv.getText().toString()
                            .equals(tv.getTag(TAG_TR_TEXT))) {
                tv.setText((String) ot);
            }
            Object oh = tv.getTag(TAG_ORIG_HINT);
            if (oh instanceof String && tv.getHint() != null
                    && tv.getHint().toString()
                            .equals(tv.getTag(TAG_TR_HINT))) {
                tv.setHint((String) oh);
            }
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                restoreView(g.getChildAt(i));
            }
        }
    }

    private static void applyView(Context c, View v) {
        if (v != null && Boolean.TRUE.equals(v.getTag(TAG_NO_I18N))) {
            return;
        }
        if (v == null) return;
        // Fast path: leaf already translated for this language and
        // its text/hint/desc unchanged since — skip dictionary
        // lookups and span scans on every onResume triple-scan.
        // Children still recurse (dynamic rows may be new).
        boolean leafDone = false;
        if (v instanceof TextView) {
            TextView tv0 = (TextView) v;
            // vc374: the state key concatenated the whole
            // text -- the editor/console/AI views copied
            // megabytes per scan and the tag retained the
            // copy. Long text is never translated anyway
            // (600 cap below), so key only short labels.
            CharSequence t374 = tv0.getText();
            if (t374 != null && t374.length() >= 600) {
                leafDone = true;
            } else {
                String state = resolved(c) + "\0" + t374
                        + "\0" + tv0.getHint() + "\0"
                        + v.getContentDescription();
                if (state.equals(v.getTag(TAG_I18N_STATE))) {
                    leafDone = true;
                } else {
                    v.setTag(TAG_I18N_STATE, state);
                }
            }
        }
        if (!leafDone) {
        CharSequence desc = v.getContentDescription();
        if (desc != null && desc.length() > 0) {
            Object orig = v.getTag(TAG_ORIG_DESC);
            String src = orig instanceof String ? (String) orig : desc.toString();
            // Stale check (same as body text): a description the
            // page updated since tagging is the new source, the
            // old translation must not overwrite it back.
            if (orig != null && !desc.toString().equals(src)
                    && !desc.toString().equals(t(c, src))) {
                src = desc.toString();
                v.setTag(TAG_ORIG_DESC, src);
            }
            if (orig == null) v.setTag(TAG_ORIG_DESC, src);
            String tr = t(c, src);
            // vc405: descriptions built from already-translated
            // fragments joined by "，" contain no Han, so t()
            // returns them untouched and the fullwidth comma
            // survived ("Appearance，App theme..."). Descriptions
            // are UI copy, never user content: normalise here.
            if (!"zh-TW".equals(resolved(c))) tr = normalizePunct(tr);
            if (!tr.contentEquals(desc)) {
                v.setContentDescription(tr);
                v.setTag(TAG_TR_DESC, tr);
            }
        }
        if (v instanceof TextView) {
            TextView tv = (TextView) v;
            // Code is always LTR: monospace views (editor, console,
            // terminal, snippets) must not inherit the RTL decor
            // direction, or Python indents/gutter flip to the right.
            if (tv.getTypeface() != null
                    && tv.getTypeface().equals(android.graphics.Typeface.MONOSPACE)) {
                tv.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
                tv.setTextDirection(View.TEXT_DIRECTION_LTR);
            }
            // Never touch editor/code/input content: only labels
            // and hints. Monospace views are code/console/terminal/
            // snippet output — translating their text rewrote user
            // program output in non-Chinese locales.
            boolean mono = tv.getTypeface() != null && tv.getTypeface()
                    .equals(android.graphics.Typeface.MONOSPACE);
            // Spanned text (highlighted titles, Markdown links)
            // and selectable text (code the user copies) are
            // content, not UI labels: setText(plain) used to
            // strip their spans / mistranslate copyable code.
            boolean spanned = tv.getText() instanceof android.text.Spanned
                    && ((android.text.Spanned) tv.getText())
                            .getSpans(0, tv.getText().length(),
                                    Object.class).length > 0;
            if (!(v instanceof EditText) && !mono && !spanned
                    && !tv.isTextSelectable()) {
                CharSequence text = tv.getText();
                if (text != null && text.length() > 0 && text.length() < 600) {
                    Object orig = tv.getTag(TAG_ORIG);
                    String src = orig instanceof String ? (String) orig : text.toString();
                    if (orig != null && !text.toString().equals(src)
                            && !text.toString().equals(t(c, src))) {
                        src = text.toString();
                        tv.setTag(TAG_ORIG, src);
                    }
                    if (orig == null) tv.setTag(TAG_ORIG, src);
                    String tr = t(c, src);
                    if (!tr.contentEquals(text)) {
                        // Do not rewrite the view's line policy:
                        // forcing single-line titles/chips to 4
                        // lines broke their layout permanently.
                        tv.setText(tr);
                        tv.setTag(TAG_TR_TEXT, tr);
                    }
                }
            }
            CharSequence hint = tv.getHint();
            if (hint != null && hint.length() > 0
                    && !(v instanceof EditText
                            && ((EditText) v).getText().length() > 0
                            && hint.toString().equals(
                                    ((EditText) v).getText().toString()))) {
                Object orig = tv.getTag(TAG_ORIG_HINT);
                String src = orig instanceof String ? (String) orig : hint.toString();
                if (orig != null && !hint.toString().equals(src)
                        && !hint.toString().equals(t(c, src))) {
                    src = hint.toString();
                    tv.setTag(TAG_ORIG_HINT, src);
                }
                if (orig == null) tv.setTag(TAG_ORIG_HINT, src);
                String tr = t(c, src);
                if (!tr.contentEquals(hint)) {
                    tv.setHint(tr);
                    tv.setTag(TAG_TR_HINT, tr);
                }
            }
        }
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) applyView(c, g.getChildAt(i));
        }
    }
}
