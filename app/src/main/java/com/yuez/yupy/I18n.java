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
            {"system", "跟随系统 · System"}, {"zh", "中文"}, {"en", "English"},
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
    private static volatile String resolvedCacheKey;

    public static String resolved(Context c) {
        String v = new Prefs(c).language();
        String key = v + "|" + Locale.getDefault().getLanguage();
        if (key.equals(resolvedCacheKey) && resolvedCache != null) {
            return resolvedCache;
        }
        String out;
        if (!"system".equals(v)) {
            out = v;
        } else {
            String sys = Locale.getDefault().getLanguage();
            out = "en";
            for (String[] l : LANGUAGES) if (l[0].equals(sys)) out = sys;
        }
        resolvedCacheKey = key;
        resolvedCache = out;
        return out;
    }

    public static Locale locale(Context c) {
        String r = resolved(c);
        return "zh".equals(r) ? Locale.SIMPLIFIED_CHINESE : Locale.forLanguageTag(r);
    }

    public static boolean rtl(Context c) {
        String r = resolved(c);
        return "ar".equals(r) || "fa".equals(r) || "ur".equals(r);
    }

    public static String languageName(Context c) {
        String v = new Prefs(c).language();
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

    private static synchronized Map<String, String> core(Context c, String lang) {
        if ("en".equals(lang)) return null;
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
        Map<String, String> cm = core(c, lang);
        if (cm != null && cm.containsKey(s)) {cache.put(ck,cm.get(s));return cm.get(s);}
        String v = en(c).get(s);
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
        if (FILE_LIKE.matcher(s).find() || s.contains("/data/")
                || s.contains("://")) {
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
        dicts.add(en(c));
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
                }
            }
        }
        if (cache.size() > 6000) cache.clear(); cache.put(ck,out); return out;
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
        if ("zh".equals(resolved(a))) {
            // Switching back to Chinese must restore tagged
            // originals, not leave the previous language on screen
            // until the page happens to recreate.
            restoreView(decor);
            return;
        }
        applyView(a, decor);
        // Dynamic rows/dialogs often land a frame later.
        decor.postDelayed(() -> applyView(a, decor), 120);
        decor.postDelayed(() -> applyView(a, decor), 600);
    }

    private static void restoreView(View v) {
        if (v == null) return;
        Object od = v.getTag(TAG_ORIG_DESC);
        if (od instanceof String) v.setContentDescription((String) od);
        if (v instanceof TextView) {
            TextView tv = (TextView) v;
            Object ot = tv.getTag(TAG_ORIG);
            if (ot instanceof String
                    && !((String) ot).contentEquals(tv.getText())) {
                tv.setText((String) ot);
            }
            Object oh = tv.getTag(TAG_ORIG_HINT);
            if (oh instanceof String) tv.setHint((String) oh);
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
            String state = resolved(c) + "\0" + tv0.getText()
                    + "\0" + tv0.getHint() + "\0"
                    + v.getContentDescription();
            if (state.equals(v.getTag(TAG_I18N_STATE))) {
                leafDone = true;
            } else {
                v.setTag(TAG_I18N_STATE, state);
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
            if (!tr.contentEquals(desc)) v.setContentDescription(tr);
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
                if (!tr.contentEquals(hint)) tv.setHint(tr);
            }
        }
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) applyView(c, g.getChildAt(i));
        }
    }
}
