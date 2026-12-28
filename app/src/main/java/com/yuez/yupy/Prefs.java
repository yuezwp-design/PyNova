package com.yuez.yupy;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

public final class Prefs {
    private final SharedPreferences sp;
    private final Context ctx;

    // Hot-path cache (287): editorDark()/indentGuides()/tabWidth()
    // are read on every editor scroll frame (gutter + indent
    // guides + issue waves), and each uncached read was several
    // synchronized SharedPreferences hash lookups (editorDark
    // alone chained editorThemeMode -> themeMode -> shellDark).
    // Cached values are invalidated by the preference-change
    // listener below, which fires for any in-process edit --
    // including edits made through a different Prefs instance
    // (Settings page) -- so a settings change still takes
    // effect on the next frame. System night-mode flips
    // recreate the activity (uiMode is not in configChanges),
    // which builds a fresh Prefs, so shellDark cannot go stale.
    // The listener is held in a field because
    // SharedPreferences keeps only a weak reference to it.
    private Boolean cachedEditorDark;
    private Boolean cachedIndentGuides;
    private Integer cachedTabWidth;
    // Per-keystroke editor reads (292 hot-path): completion()
    // ran on every character, analysisKey() read maxLineLength
    // plus five analysis_* booleans (each an SP hash lookup
    // under lock, analysis() also concatenating its key), and
    // the draft pass read autoSave(). Same listener
    // invalidation as the caches above.
    private Boolean cachedCompletion;
    private Boolean cachedAutoSave;
    private Integer cachedMaxLineLength;
    private Integer cachedAnalysisMask;
    // Disabled-issue set cache (289 hot-path): analysisKey()
    // runs on every keystroke once analysis has run, and
    // disabledIssueCodes() copied the whole StringSet into a
    // fresh HashSet each time (then MainActivity copied and
    // sorted it again). The cached copy is unmodifiable and
    // invalidated by the listener below on any in-process
    // edit, including setIssueDisabled via another instance.
    private java.util.Set<String> cachedDisabledIssues;
    private final SharedPreferences.OnSharedPreferenceChangeListener
            hotCacheListener = (prefs, key) -> {
        if (key == null) {
            cachedEditorDark = null;
            cachedIndentGuides = null;
            cachedTabWidth = null;
            cachedDisabledIssues = null;
            cachedCompletion = null;
            cachedAutoSave = null;
            cachedMaxLineLength = null;
            cachedAnalysisMask = null;
            return;
        }
        switch (key) {
            case "theme_mode":
            case "editor_theme":
            case "editor_dark":
            case "editor_follow_default_v1":
                cachedEditorDark = null;
                break;
            case "indent_guides":
                cachedIndentGuides = null;
                break;
            case "tab_width":
                cachedTabWidth = null;
                break;
            case "disabled_issue_codes":
                cachedDisabledIssues = null;
                break;
            case "completion":
                cachedCompletion = null;
                break;
            case "auto_save":
                cachedAutoSave = null;
                break;
            case "max_line_length":
                cachedMaxLineLength = null;
                break;
            case "analysis_fatal":
            case "analysis_error":
            case "analysis_warning":
            case "analysis_convention":
            case "analysis_refactor":
                cachedAnalysisMask = null;
                break;
            default:
                break;
        }
    };

    // Process-wide cache for the two values read on page-build
    // hot paths (288 hot-path): I18n.resolved() runs per
    // Ui.text() (hundreds per page/list rebuild) and
    // Ui.isWide() per layout pass; each used to construct a
    // fresh Prefs (SP lookup + listener registration) just to
    // read one key. One static listener invalidates on any
    // in-process edit (setters, style-pack import), so a
    // settings change still lands on the next read. The
    // :run process keeps its own cache exactly as it kept
    // its own SharedPreferences snapshot before.
    private static volatile String cachedLanguage;
    private static volatile Boolean cachedLandscape;
    // Theme-signature cache (291 hot-path): Ui.themeStale()
    // runs on every AI composer keystroke (updateSendButton)
    // and used to construct a fresh Prefs plus join ~20
    // SharedPreferences lookups (incl. the whole custom-themes
    // JSON) into a new string per key. Any in-process edit
    // invalidates via the static listener below, so a theme
    // change still lands on the next read; the system
    // night-mode bit (the one input not in SP) is compared
    // on every hit.
    private static volatile String cachedThemeSignature;
    private static volatile int cachedThemeNight = -1;
    private static SharedPreferences staticSp;
    private static final SharedPreferences
            .OnSharedPreferenceChangeListener staticCacheListener =
            (prefs, key) -> {
        if (key == null || "ui_language".equals(key)) {
            cachedLanguage = null;
        }
        if (key == null || "landscape_version".equals(key)) {
            cachedLandscape = null;
        }
        // Any edit can feed the theme signature; dropping it
        // unconditionally is cheaper than enumerating its
        // ~20 keys and can never go stale on a new one.
        cachedThemeSignature = null;
    };

    public Prefs(Context c) {
        ctx = c.getApplicationContext();
        sp = ctx.getSharedPreferences("yupy", Context.MODE_PRIVATE);
        sp.registerOnSharedPreferenceChangeListener(hotCacheListener);
        if (staticSp != sp) {
            staticSp = sp;
            cachedLanguage = null;
            cachedLandscape = null;
            cachedThemeSignature = null;
            sp.registerOnSharedPreferenceChangeListener(
                    staticCacheListener);
        }
    }

    /** Language without constructing a Prefs on a cache hit. */
    public static String languageOf(Context c) {
        String v = cachedLanguage;
        return v != null ? v : new Prefs(c).language();
    }

    /** Landscape-version flag without constructing a Prefs. */
    public static boolean landscapeOf(Context c) {
        Boolean v = cachedLandscape;
        return v != null ? v : new Prefs(c).landscapeVersion();
    }

    private static int nightMask(Context c) {
        return c.getResources().getConfiguration().uiMode
                & android.content.res.Configuration
                        .UI_MODE_NIGHT_MASK;
    }

    /** Theme signature without constructing a Prefs on a hit. */
    public static String themeSignatureOf(Context c) {
        String v = cachedThemeSignature;
        if (v != null && cachedThemeNight == nightMask(c)) {
            return v;
        }
        return new Prefs(c).themeSignature();
    }

    /** Whole-app theme mode: "system" / "light" / "dark". Dark = every page dark. */
    public String themeMode() {
        String m = sp.getString("theme_mode", "");
        if (!m.isEmpty()) return m;
        // Fresh installs default to light (not system dark); a saved
        // user choice above always wins.
        if (sp.contains("editor_dark")) {
            return sp.getBoolean("editor_dark", false) ? "dark" : "light";
        }
        return "light";
    }
    public void setThemeMode(String m) {
        sp.edit().putString("theme_mode", m).apply();
    }
    /** UI language: system/zh/en/ja/ko/es/fr/de/ru/ar/pt/hi/id/vi/th/tr/it/nl/pl/uk/fa/ur. */
    public String language() {
        String v = cachedLanguage;
        if (v == null) {
            v = sp.getString("ui_language", "system");
            cachedLanguage = v;
        }
        return v;
    }
    public void setLanguage(String v) {
        sp.edit().putString("ui_language", v).apply();
        cachedLanguage = v;
    }
    /** Colour style: studio/ocean/forest/sunset/violet/rose/mono/mint. */
    public String styleTheme() { return sp.getString("style_theme", "studio"); }
    public void setStyleTheme(String v) { sp.edit().putString("style_theme", v).apply(); }
    /** User-designed themes JSON array; each {name,bg,card,text,accent,keyword,string,number}. */
    public String customThemes() { return sp.getString("custom_themes", "[]"); }
    public void setCustomThemes(String v) { sp.edit().putString("custom_themes", v).apply(); }
    public String activeCustomTheme() { return sp.getString("active_custom_theme", ""); }
    public void setActiveCustomTheme(String v) { sp.edit().putString("active_custom_theme", v).apply(); }
    /** Resolved whole-app darkness (shell, bars, cards, menus, dialogs). */
    public boolean shellDark() {
        String m = themeMode();
        if ("dark".equals(m)) return true;
        if ("light".equals(m)) return false;
        int night = ctx.getResources().getConfiguration().uiMode
                & android.content.res.Configuration.UI_MODE_NIGHT_MASK;
        return night == android.content.res.Configuration.UI_MODE_NIGHT_YES;
    }
    /** Editor/console theme: manual override wins, otherwise follows whole app. */
    public boolean editorDark() {
        Boolean cached = cachedEditorDark;
        if (cached != null) return cached;
        String e = editorThemeMode();
        boolean dark;
        if ("dark".equals(e)) dark = true;
        else if ("light".equals(e)) dark = false;
        else dark = shellDark();
        cachedEditorDark = dark;
        return dark;
    }
    public void setEditorDark(boolean v) {
        sp.edit().putString("editor_theme", v ? "dark" : "light").apply();
    }
    /** "follow" (default) / "light" / "dark". */
    public String editorThemeMode() {
        if (!sp.getBoolean("editor_follow_default_v1", false)) {
            // One-time: editor theme defaults to following the whole
            // app; clear any older manual pick so it takes effect.
            sp.edit().remove("editor_theme")
                    .putBoolean("editor_follow_default_v1", true).apply();
        }
        String e = sp.getString("editor_theme", "");
        return ("dark".equals(e) || "light".equals(e)) ? e : "follow";
    }
    public void setEditorThemeMode(String m) {
        if ("follow".equals(m)) sp.edit().remove("editor_theme").apply();
        else sp.edit().putString("editor_theme", m).apply();
    }
    /** Signature used to detect a theme change while a page was in background. */
    public String themeSignature() {
        int night = nightMask(ctx);
        String v = cachedThemeSignature;
        if (v != null && cachedThemeNight == night) return v;
        v = String.join("|", themeMode(), String.valueOf(shellDark()), String.valueOf(editorDark()), styleTheme(), language(), activeCustomTheme(), customThemes(), shapeStyle(), String.valueOf(cardRadius()), String.valueOf(windowRadius()), String.valueOf(iconCorner()), String.valueOf(borderWidth()), buttonLayout(), uiFont(), codeFont(), customFontPath(), String.valueOf(fontWeight()), String.valueOf(lineHeight()), String.valueOf(landscapeVersion()), String.valueOf(lockRotation()));
        cachedThemeNight = night;
        cachedThemeSignature = v;
        return v;
    }
    public String fontFamily() { return sp.getString("font_family", "monospace"); }
    public String uiFont() { return sp.getString("ui_font", "system"); }
    public void setUiFont(String v) { sp.edit().putString("ui_font", v).apply(); }
    public String codeFont() { return sp.getString("code_font", fontFamily()); }
    public void setCodeFont(String v) { sp.edit().putString("code_font", v).putString("font_family", v).apply(); }
    public int fontWeight() { return sp.getInt("font_weight", 400); }
    public void setFontWeight(int v) { sp.edit().putInt("font_weight", v).apply(); }
    public float lineHeight() { return sp.getFloat("line_height", 1.35f); }
    public void setLineHeight(float v) { sp.edit().putFloat("line_height", v).apply(); }
    public boolean landscapeVersion() {
        Boolean v = cachedLandscape;
        if (v == null) {
            v = sp.getBoolean("landscape_version", false);
            cachedLandscape = v;
        }
        return v;
    }
    public void setLandscapeVersion(boolean v) {
        sp.edit().putBoolean("landscape_version", v).apply();
        cachedLandscape = v;
    }
    /** Default ON: no auto-rotate until the user turns this off. */
    public boolean lockRotation() { return sp.getBoolean("lock_rotation", true); }
    public void setLockRotation(boolean v) { sp.edit().putBoolean("lock_rotation", v).apply(); }
    public String shapeStyle() { return sp.getString("shape_style", "classic"); }
    public void setShapeStyle(String v) { sp.edit().putString("shape_style", v).apply(); }
    public int cardRadius() { return sp.getInt("card_radius", 14); }
    public int windowRadius() { return sp.getInt("window_radius", 24); }
    public int iconCorner() { return sp.getInt("icon_corner", 12); }
    public int borderWidth() { return sp.getInt("border_width", 1); }
    public String buttonLayout() { return sp.getString("button_layout", "horizontal"); }
    public void setShape(int card,int win,int icon,int border,String buttons) {
        // No shadow field (audit P1-10): shadows are removed
        // app-wide; the old shadow_level key is dropped so a
        // stale value cannot linger as a fake setting.
        sp.edit().putInt("card_radius",Math.max(0,Math.min(32,card)))
            .putInt("window_radius",Math.max(0,Math.min(40,win)))
            .putInt("icon_corner",Math.max(0,Math.min(24,icon)))
            .remove("shadow_level")
            .putInt("border_width",Math.max(0,Math.min(3,border)))
            .putString("button_layout",buttons).apply();
    }
    /** Style-pack import: one editor, synchronous commit — either
     *  every field lands or none does (no half-applied pack if the
     *  process dies between the old sequential apply() calls). */
    public boolean applyStylePackAtomic(String language, String style,
            String themeMode, String customThemesJson, String active,
            String shape, int card, int win, int icon,
            int border, String buttons, String uiFont, String codeFont,
            int weight, float line, String editorTheme,
            boolean landscape, boolean lockRot) {
        SharedPreferences.Editor e = sp.edit()
            .putString("ui_language", language)
            .putString("style_theme", style)
            .putString("theme_mode", themeMode)
            .putString("active_custom_theme", active)
            .putString("shape_style", shape)
            .putInt("card_radius", card).putInt("window_radius", win)
            .putInt("icon_corner", icon).remove("shadow_level")
            .putInt("border_width", border)
            .putString("button_layout", buttons)
            .putString("ui_font", uiFont)
            .putString("code_font", codeFont)
            .putString("font_family", codeFont)
            .putInt("font_weight", weight)
            .putFloat("line_height", line)
            .putBoolean("landscape_version", landscape)
            .putBoolean("lock_rotation", lockRot);
        if ("follow".equals(editorTheme)) e.remove("editor_theme");
        else e.putString("editor_theme", editorTheme);
        if (customThemesJson != null) e.putString("custom_themes", customThemesJson);
        return e.commit();
    }
    public String customFontPath() { return sp.getString("custom_font_path", ""); }
    public void setCustomFontPath(String v) { sp.edit().putString("custom_font_path", v).apply(); }
    public boolean analysis(String level) {
        int bit = analysisBit(level);
        if (bit < 0) {
            return sp.getBoolean("analysis_" + level,
                    !Analyzer.REFACTOR.equals(level));
        }
        return (analysisMask() & bit) != 0;
    }
    private static int analysisBit(String level) {
        if (Analyzer.FATAL.equals(level)) return 1;
        if (Analyzer.ERROR.equals(level)) return 2;
        if (Analyzer.WARNING.equals(level)) return 4;
        if (Analyzer.CONVENTION.equals(level)) return 8;
        if (Analyzer.REFACTOR.equals(level)) return 16;
        return -1;
    }
    private int analysisMask() {
        Integer cached = cachedAnalysisMask;
        if (cached != null) return cached;
        int mask = 0;
        if (sp.getBoolean("analysis_fatal", true)) mask |= 1;
        if (sp.getBoolean("analysis_error", true)) mask |= 2;
        if (sp.getBoolean("analysis_warning", true)) mask |= 4;
        if (sp.getBoolean("analysis_convention", true)) mask |= 8;
        if (sp.getBoolean("analysis_refactor", false)) mask |= 16;
        cachedAnalysisMask = mask;
        return mask;
    }
    /** Exact pack of every pref analysisKey() depends on, so
     *  the editor can cache its key string per keystroke. */
    public long analysisFingerprint() {
        return ((long) maxLineLength() << 8) | analysisMask() | (lineTooLong() ? 32 : 0);
    }
    public void setAnalysis(String level, boolean v) {
        sp.edit().putBoolean("analysis_" + level, v).apply();
        cachedAnalysisMask = null;
    }
    /** Issue categories the user disabled from the detail dialog
     *  (Analyzer code, or level:message). Restorable in Settings. */
    /** Unmodifiable cached set; copy it before mutating. */
    public java.util.Set<String> disabledIssueCodes() {
        java.util.Set<String> cached = cachedDisabledIssues;
        if (cached == null) {
            cached = java.util.Collections.unmodifiableSet(
                    new java.util.HashSet<>(sp.getStringSet(
                            "disabled_issue_codes",
                            java.util.Collections.emptySet())));
            cachedDisabledIssues = cached;
        }
        return cached;
    }
    public void setIssueDisabled(String key, boolean disabled) {
        java.util.Set<String> set =
                new java.util.HashSet<>(disabledIssueCodes());
        if (disabled) set.add(key); else set.remove(key);
        sp.edit().putStringSet("disabled_issue_codes", set).apply();
        cachedDisabledIssues = null;
    }
    /** 行太长提示独立开关，默认关（存量用户也关，2026-12-23）。 */
    public boolean lineTooLong() { return sp.getBoolean("line_too_long", false); }
    public void setLineTooLong(boolean v) { sp.edit().putBoolean("line_too_long", v).apply(); }
    public int maxLineLength() {
        Integer cached = cachedMaxLineLength;
        if (cached != null) return cached;
        int v = sp.getInt("max_line_length", 100);
        cachedMaxLineLength = v;
        return v;
    }
    public void setMaxLineLength(int v) {
        sp.edit().putInt("max_line_length", v).apply();
        cachedMaxLineLength = null;
    }
    public String interpreterName() {
        String v = sp.getString("interpreter_name",
                "PyNova Python " + BuildConfig.PY_VERSION);
        // Renamed from YuPy in 1.9.8: migrate the old default only,
        // a name the user typed themselves is left alone.
        if ("YuPy Python 3.12".equals(v)
                || "PyNova Python 3.12".equals(v)
                        && !"3.12".equals(BuildConfig.PY_VERSION)) {
            v = "PyNova Python " + BuildConfig.PY_VERSION;
            sp.edit().putString("interpreter_name", v).apply();
        }
        return v;
    }
    public void setInterpreterName(String v) { sp.edit().putString("interpreter_name", v).apply(); }
    public int ompThreads() { return sp.getInt("omp_threads", 0); }
    public void setOmpThreads(int v) { sp.edit().putInt("omp_threads", v).apply(); }
    public String shellPath() { return sp.getString("shell_path", "/system/bin/sh"); }
    public void setShellPath(String v) { sp.edit().putString("shell_path", v).apply(); }
    // ---------- AI legacy values (read-only) ----------
    // Audit P3-127/128: the old setters and dead menus are
    // gone; these getters stay only so AiStore can migrate
    // pre-provider config into a provider once. New config
    // lives in AiStore, never write these keys again.
    public String aiBaseUrl() { return sp.getString("ai_base_url", ""); }
    public String aiModel() { return sp.getString("ai_model", ""); }

    /** API key stored AES-GCM encrypted with an AndroidKeyStore key. */
    public String aiApiKey() {
        String stored = sp.getString("ai_api_key_enc", "");
        if (stored.isEmpty()) return "";
        try {
            String[] parts = stored.split(":", 2);
            byte[] iv = android.util.Base64.decode(parts[0], android.util.Base64.NO_WRAP);
            byte[] cipherText = android.util.Base64.decode(parts[1], android.util.Base64.NO_WRAP);
            javax.crypto.Cipher cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(javax.crypto.Cipher.DECRYPT_MODE, aiKey(),
                    new javax.crypto.spec.GCMParameterSpec(128, iv));
            return new String(cipher.doFinal(cipherText), java.nio.charset.StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "";
        }
    }

    private javax.crypto.SecretKey aiKey() throws Exception {
        java.security.KeyStore ks = java.security.KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        if (ks.containsAlias("yupy_ai_key")) {
            return ((java.security.KeyStore.SecretKeyEntry)
                    ks.getEntry("yupy_ai_key", null)).getSecretKey();
        }
        javax.crypto.KeyGenerator gen = javax.crypto.KeyGenerator.getInstance(
                android.security.keystore.KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        gen.init(new android.security.keystore.KeyGenParameterSpec.Builder("yupy_ai_key",
                android.security.keystore.KeyProperties.PURPOSE_ENCRYPT
                        | android.security.keystore.KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(android.security.keystore.KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(
                        android.security.keystore.KeyProperties.ENCRYPTION_PADDING_NONE)
                .build());
        return gen.generateKey();
    }

    public boolean pipMirror() { return !"official".equals(pipSource()); }
    public void setPipMirror(boolean v) {
        setPipSource(v ? "tsinghua" : "official");
    }
    /** Pip source id; Tsinghua by default. */
    public String pipSource() {
        String id = sp.getString("pip_source", "");
        if (id == null || id.isEmpty()) {
            return sp.getBoolean("pip_mirror_tsinghua", true)
                    ? "tsinghua" : "official";
        }
        String valid = PipCore.resolveSourceId(id);
        return valid != null ? valid : "tsinghua";
    }
    public void setPipSource(String id) {
        String valid = PipCore.resolveSourceId(id);
        if (valid != null) id = valid;
        sp.edit().putString("pip_source", id)
                .putBoolean("pip_mirror_tsinghua", !"official".equals(id))
                .apply();
    }
    public float fontSize() { return sp.getFloat("font_size", 14f); }
    public void setFontSize(float v) { sp.edit().putFloat("font_size", v).apply(); }
    public float termFontSize() { return sp.getFloat("term_font_size", 12.5f); }
    public void setTermFontSize(float v) { sp.edit().putFloat("term_font_size", v).apply(); }
    public int tabWidth() {
        Integer cached = cachedTabWidth;
        if (cached != null) return cached;
        int v = sp.getInt("tab_width", 4);
        cachedTabWidth = v;
        return v;
    }
    public void setTabWidth(int v) { sp.edit().putInt("tab_width", v).apply(); }
    public boolean findCase() { return sp.getBoolean("find_case", false); }
    public void setFindCase(boolean v) { sp.edit().putBoolean("find_case", v).apply(); }
    public boolean findWord() { return sp.getBoolean("find_word", false); }
    public void setFindWord(boolean v) { sp.edit().putBoolean("find_word", v).apply(); }
    public boolean findRegex() { return sp.getBoolean("find_regex", false); }
    public void setFindRegex(boolean v) { sp.edit().putBoolean("find_regex", v).apply(); }
    public boolean lineNumbers() { return sp.getBoolean("line_numbers", true); }
    public void setLineNumbers(boolean v) { sp.edit().putBoolean("line_numbers", v).apply(); }
    public boolean indentGuides() {
        Boolean cached = cachedIndentGuides;
        if (cached != null) return cached;
        boolean v = sp.getBoolean("indent_guides", true);
        cachedIndentGuides = v;
        return v;
    }
    public void setIndentGuides(boolean v) { sp.edit().putBoolean("indent_guides", v).apply(); }
    public boolean completion() {
        Boolean cached = cachedCompletion;
        if (cached != null) return cached;
        boolean v = sp.getBoolean("completion", true);
        cachedCompletion = v;
        return v;
    }
    public boolean autoSave() {
        Boolean cached = cachedAutoSave;
        if (cached != null) return cached;
        boolean v = sp.getBoolean("auto_save", true);
        cachedAutoSave = v;
        return v;
    }
    public void setAutoSave(boolean v) {
        sp.edit().putBoolean("auto_save", v).apply();
        cachedAutoSave = null;
    }
    public void setCompletion(boolean v) {
        sp.edit().putBoolean("completion", v).apply();
        cachedCompletion = null;
    }
    public boolean storageGuideShown() { return sp.getBoolean("storage_guide_shown", false); }
    public void setStorageGuideShown() { sp.edit().putBoolean("storage_guide_shown", true).apply(); }
    public String lastFile() { return sp.getString("last_file", ""); }
    public void setLastFile(String v) {
        // Same-value apply still schedules a whole-file SP
        // write + listener invalidation (299 hot-path: tab
        // re-activation / re-save of the current file).
        if (v == null ? lastFile() == null
                : v.equals(lastFile())) return;
        sp.edit().putString("last_file", v).apply();
    }

    /** Tab activation: last_file + recent head in ONE edit
     *  (299 hot-path). The old pair of apply() calls each
     *  scheduled a whole-file SharedPreferences write on
     *  every tab switch; when neither value changes (same
     *  tab re-activated) nothing is written at all. */
    public void noteFileOpened(String path) {
        if (path == null || path.isEmpty()) return;
        List<String> list = recentFiles();
        boolean recentSame = !list.isEmpty()
                && path.equals(list.get(0)) && list.size() <= 20;
        boolean lastSame = path.equals(lastFile());
        if (recentSame && lastSame) return;
        android.content.SharedPreferences.Editor e299 = sp.edit();
        if (!lastSame) e299.putString("last_file", path);
        if (!recentSame) {
            list.remove(path);
            list.add(0, path);
            while (list.size() > 20) list.remove(list.size() - 1);
            e299.putString("recent",
                    new JSONArray(list).toString());
        }
        e299.apply();
    }

    public List<String> recentFiles() {
        List<String> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(sp.getString("recent", "[]"));
            for (int i = 0; i < a.length(); i++) out.add(a.getString(i));
        } catch (Exception ignored) {}
        return out;
    }

    public void pushRecent(String path) {
        if (path == null || path.isEmpty()) return;
        List<String> list = recentFiles();
        // Already the head: remove+re-add reproduces the
        // identical list, so skip the serialize + apply
        // (299 hot-path: every save of the current file).
        if (!list.isEmpty() && path.equals(list.get(0))
                && list.size() <= 20) return;
        list.remove(path);
        list.add(0, path);
        while (list.size() > 20) list.remove(list.size() - 1);
        sp.edit().putString("recent", new JSONArray(list).toString()).apply();
    }

    public List<String> bookmarks() {
        List<String> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(sp.getString("bookmarks", "[]"));
            for (int i = 0; i < a.length(); i++) out.add(a.getString(i));
        } catch (Exception ignored) {}
        return out;
    }

    public void addBookmark(String path) {
        if (path == null || path.isEmpty()) return;
        List<String> list = bookmarks();
        if (list.contains(path)) return; // no-op write (299)
        list.add(path);
        sp.edit().putString("bookmarks", new JSONArray(list).toString()).apply();
    }

    public String homeDir() { return sp.getString("home_dir", ""); }

    public void removeBookmark(String path) {
        List<String> list = bookmarks();
        if (!list.remove(path)) return; // no-op write (299)
        sp.edit().putString("bookmarks", new JSONArray(list).toString()).apply();
    }

    public void removeRecent(String path) {
        List<String> list = recentFiles();
        if (!list.remove(path)) return; // no-op write (299)
        sp.edit().putString("recent", new JSONArray(list).toString()).apply();
    }

    private static String remapPrefix(String path, String oldPrefix,
                                      String newPrefix) {
        if (path == null) return null;
        if (path.equals(oldPrefix)) return newPrefix;
        if (path.startsWith(oldPrefix + "/")) {
            return newPrefix + path.substring(oldPrefix.length());
        }
        return path;
    }

    private static boolean underPrefix(String path, String prefix) {
        return path != null && (path.equals(prefix)
                || path.startsWith(prefix + "/"));
    }

    /** Folder rename/move: every stored path under it follows. */
    public void remapStoredPaths(String oldPrefix, String newPrefix) {
        List<String> recent = new ArrayList<>();
        for (String p : recentFiles()) {
            String mapped = remapPrefix(p, oldPrefix, newPrefix);
            if (!recent.contains(mapped)) recent.add(mapped);
        }
        List<String> marks = new ArrayList<>();
        for (String p : bookmarks()) {
            String mapped = remapPrefix(p, oldPrefix, newPrefix);
            if (!marks.contains(mapped)) marks.add(mapped);
        }
        sp.edit()
                .putString("recent", new JSONArray(recent).toString())
                .putString("bookmarks", new JSONArray(marks).toString())
                .putString("home_dir",
                        remapPrefix(homeDir(), oldPrefix, newPrefix))
                .putString("last_file",
                        remapPrefix(lastFile(), oldPrefix, newPrefix))
                .apply();
    }

    /** Folder/file delete: no stored path may point into the grave. */
    public void removeStoredPathsUnder(String prefix) {
        List<String> recent = new ArrayList<>();
        for (String p : recentFiles()) {
            if (!underPrefix(p, prefix)) recent.add(p);
        }
        List<String> marks = new ArrayList<>();
        for (String p : bookmarks()) {
            if (!underPrefix(p, prefix)) marks.add(p);
        }
        android.content.SharedPreferences.Editor e = sp.edit()
                .putString("recent", new JSONArray(recent).toString())
                .putString("bookmarks", new JSONArray(marks).toString());
        if (underPrefix(homeDir(), prefix)) e.putString("home_dir", "");
        if (underPrefix(lastFile(), prefix)) e.putString("last_file", "");
        e.apply();
    }

    /** A folder added as a project via SAF; treeUri keeps persistable access. */
    public static final class ExternalProject {
        public final String name;
        public final String treeUri;
        public ExternalProject(String name, String treeUri) {
            this.name = name;
            this.treeUri = treeUri;
        }
    }

    public List<ExternalProject> externalProjects() {
        List<ExternalProject> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(sp.getString("external_projects", "[]"));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                String uri = o.optString("treeUri", "");
                if (!uri.isEmpty()) {
                    out.add(new ExternalProject(o.optString("name", "外部项目"), uri));
                }
            }
        } catch (Exception ignored) {}
        return out;
    }

    public void addExternalProject(String name, String treeUri) {
        if (treeUri == null || treeUri.isEmpty()) return;
        List<ExternalProject> list = externalProjects();
        list.removeIf(e -> e.treeUri.equals(treeUri));
        list.add(0, new ExternalProject(
                name == null || name.isEmpty() ? "外部项目" : name, treeUri));
        saveExternalProjects(list);
    }

    /** Removes only the record; the folder and its files are untouched. */
    public void removeExternalProject(String treeUri) {
        List<ExternalProject> list = externalProjects();
        list.removeIf(e -> e.treeUri.equals(treeUri));
        saveExternalProjects(list);
    }

    private void saveExternalProjects(List<ExternalProject> list) {
        try {
            JSONArray a = new JSONArray();
            for (ExternalProject e : list) {
                JSONObject o = new JSONObject();
                o.put("name", e.name);
                o.put("treeUri", e.treeUri);
                a.put(o);
            }
            sp.edit().putString("external_projects", a.toString()).apply();
        } catch (Exception ignored) {}
    }

    public File projectsDir() {
        File d = new File(ctx.getFilesDir(), "projects");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    public File sitePackagesDir() {
        File d = new File(ctx.getFilesDir(), "site-packages");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    public File draftsDir() {
        File d = new File(ctx.getFilesDir(), "drafts");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    // ---------- editor shortcut bar (MT-style) ----------
    /** Stored shortcut-keys JSON ("" = defaults), unparsed:
     *  the editor symbol bar compares this on every resume
     *  instead of parsing/building the key array (303). */
    public String shortcutKeysRaw() {
        return sp.getString("shortcut_keys_v1", "");
    }

    /** Each key: {title, st, sv, lt, lv}; type insert/action/none.
     *  Insert templates: $$ cursor, $S..$E selection, $T tab. */
    public JSONArray shortcutKeys() {
        String raw = sp.getString("shortcut_keys_v1", "");
        if (!raw.isEmpty()) {
            try { return new JSONArray(raw); } catch (Exception ignored) {}
        }
        return defaultShortcutKeys();
    }
    public void setShortcutKeys(JSONArray keys) {
        if (keys == null) sp.edit().remove("shortcut_keys_v1").apply();
        else sp.edit().putString("shortcut_keys_v1", keys.toString()).apply();
    }
    public static JSONObject shortcut(String title, String st, String sv,
                                      String lt, String lv) {
        JSONObject o = new JSONObject();
        try {
            o.put("title", title); o.put("st", st); o.put("sv", sv);
            o.put("lt", lt); o.put("lv", lv);
        } catch (Exception ignored) {}
        return o;
    }
    public static JSONArray defaultShortcutKeys() {
        JSONArray a = new JSONArray();
        a.put(shortcut("Tab", "action", "tab", "action", "outdent"));
        String[] syms = {":", ";", "'", "\"", "#", "(", ")", "[", "]",
                "{", "}", "=", "<", ">", "+", "-", "*", "/", "_", ".",
                ",", "%", "!", "&", "|"};
        for (String sym : syms) {
            String close = sym.equals("(") ? "($S$$)$E"
                    : sym.equals("[") ? "[$S$$]$E"
                    : sym.equals("{") ? "{$S$$}$E"
                    : sym.equals("'") ? "'$S$$'$E"
                    : sym.equals("\"") ? "\"$S$$\"$E" : sym;
            a.put(shortcut(sym, "insert", close, "none", ""));
        }
        a.put(shortcut("复制行", "action", "copyLine", "action", "dupLine"));
        a.put(shortcut("剪切行", "action", "cutLine", "action", "delLine"));
        a.put(shortcut("粘贴", "action", "paste", "action", "selectAll"));
        a.put(shortcut("注释", "action", "comment", "action", "format"));
        a.put(shortcut("缩进", "action", "indent", "action", "outdent"));
        a.put(shortcut("行首", "action", "home", "action", "up"));
        a.put(shortcut("行尾", "action", "end", "action", "down"));
        a.put(shortcut("括号", "action", "bracket", "action", "undo"));
        return a;
    }
    public static final String[] SHORTCUT_ACTIONS = {
            "tab", "copyLine", "cutLine", "paste", "dupLine", "delLine",
            "indent", "outdent", "comment", "format", "home", "end",
            "left", "right", "up", "down", "bracket", "selectAll",
            "undo", "redo", "copy", "cut", "save", "run"};
    public static String shortcutActionLabel(String id) {
        switch (id == null ? "" : id) {
            case "tab": return "Tab 缩进";
            case "copyLine": return "复制行";
            case "cutLine": return "剪切行";
            case "paste": return "粘贴";
            case "dupLine": return "复制到下一行";
            case "delLine": return "删除行";
            case "indent": return "增加缩进";
            case "outdent": return "减少缩进";
            case "comment": return "注释/取消";
            case "format": return "格式化";
            case "home": return "行首";
            case "end": return "行尾";
            case "left": return "光标左";
            case "right": return "光标右";
            case "up": return "光标上";
            case "down": return "光标下";
            case "bracket": return "括号跳转";
            case "selectAll": return "全选";
            case "undo": return "撤销";
            case "redo": return "重做";
            case "copy": return "复制选中";
            case "cut": return "剪切选中";
            case "save": return "保存";
            case "run": return "运行";
            default: return id == null ? "" : id;
        }
    }
}
