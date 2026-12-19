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

    public Prefs(Context c) {
        ctx = c.getApplicationContext();
        sp = ctx.getSharedPreferences("yupy", Context.MODE_PRIVATE);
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
        String e = editorThemeMode();
        if ("dark".equals(e)) return true;
        if ("light".equals(e)) return false;
        return shellDark();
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
        return themeMode() + "|" + shellDark() + "|" + editorDark();
    }
    public String fontFamily() { return sp.getString("font_family", "monospace"); }
    public void setFontFamily(String v) { sp.edit().putString("font_family", v).apply(); }
    public boolean analysis(String level) {
        return sp.getBoolean("analysis_" + level,
                !Analyzer.REFACTOR.equals(level));
    }
    public void setAnalysis(String level, boolean v) {
        sp.edit().putBoolean("analysis_" + level, v).apply();
    }
    /** Issue categories the user disabled from the detail dialog
     *  (Analyzer code, or level:message). Restorable in Settings. */
    public java.util.Set<String> disabledIssueCodes() {
        return new java.util.HashSet<>(
                sp.getStringSet("disabled_issue_codes",
                        java.util.Collections.emptySet()));
    }
    public void setIssueDisabled(String key, boolean disabled) {
        java.util.Set<String> set = disabledIssueCodes();
        if (disabled) set.add(key); else set.remove(key);
        sp.edit().putStringSet("disabled_issue_codes", set).apply();
    }
    public int maxLineLength() { return sp.getInt("max_line_length", 100); }
    public void setMaxLineLength(int v) { sp.edit().putInt("max_line_length", v).apply(); }
    public String interpreterName() {
        String v = sp.getString("interpreter_name", "PyNova Python 3.12");
        // Renamed from YuPy in 1.9.8: migrate the old default only,
        // a name the user typed themselves is left alone.
        if ("YuPy Python 3.12".equals(v)) {
            v = "PyNova Python 3.12";
            sp.edit().putString("interpreter_name", v).apply();
        }
        return v;
    }
    public void setInterpreterName(String v) { sp.edit().putString("interpreter_name", v).apply(); }
    public int ompThreads() { return sp.getInt("omp_threads", 0); }
    public void setOmpThreads(int v) { sp.edit().putInt("omp_threads", v).apply(); }
    public String shellPath() { return sp.getString("shell_path", "/system/bin/sh"); }
    public void setShellPath(String v) { sp.edit().putString("shell_path", v).apply(); }
    // ---------- AI (all local config) ----------
    public String aiBaseUrl() { return sp.getString("ai_base_url", ""); }
    public void setAiBaseUrl(String v) { sp.edit().putString("ai_base_url", v).apply(); }
    public String aiModel() { return sp.getString("ai_model", ""); }
    public void setAiModel(String v) { sp.edit().putString("ai_model", v).apply(); }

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

    public void setAiApiKey(String key) {
        if (key == null || key.trim().isEmpty()) {
            sp.edit().remove("ai_api_key_enc").apply();
            return;
        }
        try {
            javax.crypto.Cipher cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(javax.crypto.Cipher.ENCRYPT_MODE, aiKey());
            String stored = android.util.Base64.encodeToString(cipher.getIV(),
                    android.util.Base64.NO_WRAP) + ":"
                    + android.util.Base64.encodeToString(cipher.doFinal(
                            key.trim().getBytes(java.nio.charset.StandardCharsets.UTF_8)),
                            android.util.Base64.NO_WRAP);
            sp.edit().putString("ai_api_key_enc", stored).apply();
        } catch (Exception ignored) {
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
    public int tabWidth() { return sp.getInt("tab_width", 4); }
    public void setTabWidth(int v) { sp.edit().putInt("tab_width", v).apply(); }
    public boolean lineNumbers() { return sp.getBoolean("line_numbers", true); }
    public void setLineNumbers(boolean v) { sp.edit().putBoolean("line_numbers", v).apply(); }
    public boolean indentGuides() { return sp.getBoolean("indent_guides", true); }
    public void setIndentGuides(boolean v) { sp.edit().putBoolean("indent_guides", v).apply(); }
    public boolean completion() { return sp.getBoolean("completion", true); }
    public boolean autoSave() { return sp.getBoolean("auto_save", true); }
    public void setAutoSave(boolean v) { sp.edit().putBoolean("auto_save", v).apply(); }
    public void setCompletion(boolean v) { sp.edit().putBoolean("completion", v).apply(); }
    public boolean storageGuideShown() { return sp.getBoolean("storage_guide_shown", false); }
    public void setStorageGuideShown() { sp.edit().putBoolean("storage_guide_shown", true).apply(); }
    public String lastFile() { return sp.getString("last_file", ""); }
    public void setLastFile(String v) { sp.edit().putString("last_file", v).apply(); }
    public String entryOf(String project) { return sp.getString("entry_" + project, "main.py"); }
    public void setEntryOf(String project, String file) { sp.edit().putString("entry_" + project, file).apply(); }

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
        if (!list.contains(path)) list.add(path);
        sp.edit().putString("bookmarks", new JSONArray(list).toString()).apply();
    }

    public String homeDir() { return sp.getString("home_dir", ""); }

    public void setHomeDir(String path) {
        sp.edit().putString("home_dir", path == null ? "" : path).apply();
    }

    public void removeBookmark(String path) {
        List<String> list = bookmarks();
        list.remove(path);
        sp.edit().putString("bookmarks", new JSONArray(list).toString()).apply();
    }

    public void removeRecent(String path) {
        List<String> list = recentFiles();
        list.remove(path);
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
