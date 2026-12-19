package com.yuez.yupy;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Shared pure-Python wheel installer used by Pip page and terminal pip. */
public final class PipCore {
    public static final Set<String> BUILTIN = new HashSet<>(Arrays.asList(
            "requests", "urllib3", "certifi", "charset-normalizer", "idna", "tqdm", "colorama",
            "numpy", "pillow", "matplotlib",
            "flask", "markupsafe", "jinja2", "werkzeug", "itsdangerous", "blinker", "click",
            "contourpy", "cycler", "fonttools", "kiwisolver", "packaging",
            "pyparsing", "python-dateutil", "tzdata", "six", "pytz"));

    /** Builtins the user deleted/disabled (runner blocks their
     *  imports; restore removes them from this set). */
    private static java.util.Set<String> disabledCache;
    private static long disabledStamp = Long.MIN_VALUE;
    private static String disabledPath = "";

    public synchronized java.util.Set<String> disabledBuiltins() {
        // Cached by file stamp: listInstalled asks once per
        // builtin and every Pip row asked again — dozens of file
        // reads on the UI thread made entering Pip stutter.
        File f = new File(ctx.getFilesDir(), "disabled-builtins.json");
        long stamp = f.isFile() ? f.lastModified() * 31L + f.length() : -1L;
        if (disabledCache != null && stamp == disabledStamp
                && f.getAbsolutePath().equals(disabledPath)) {
            return new HashSet<>(disabledCache);
        }
        java.util.Set<String> out = new HashSet<>();
        try {
            if (f.isFile()) {
                JSONArray arr = new JSONArray(Io.read(f));
                for (int i = 0; i < arr.length(); i++) {
                    out.add(normalize(arr.optString(i, "")));
                }
            }
        } catch (Exception ignored) {}
        disabledCache = new HashSet<>(out);
        disabledStamp = stamp;
        disabledPath = f.getAbsolutePath();
        return out;
    }

    public boolean isBuiltinDisabled(String name) {
        return disabledBuiltins().contains(normalize(name));
    }

    public void setBuiltinDisabled(String name, boolean disabled) {
        java.util.Set<String> set = disabledBuiltins();
        if (disabled) set.add(normalize(name));
        else set.remove(normalize(name));
        try {
            Io.write(new File(ctx.getFilesDir(), "disabled-builtins.json"),
                    new JSONArray(set).toString());
        } catch (Exception ignored) {}
    }

    public interface Progress {
        void onProgress(String message);
    }

    private final Context ctx;
    private final Prefs prefs;

    public PipCore(Context c) {
        ctx = c.getApplicationContext();
        prefs = new Prefs(ctx);
    }

    /**
     * Working alternative when a native package cannot be installed
     * at runtime, so the failure message is actionable instead of a
     * dead end. Returns "" when there is no specific suggestion;
     * callers then fall back to the generic prebuilt note.
     */
    public static String nativeAlternative(String name) {
        switch (normalize(name == null ? "" : name)) {
            case "pandas":
                return "替代：到 Pip 页「方案」下载 pandas 库包（GitHub），装好即可 import pandas；"
                        + "或用已预置的 numpy + 标准库 csv/json 处理表格。";
            case "scipy":
                return "替代：多数数值计算可用已预置的 numpy 完成；符号计算可装纯 Python 的 sympy。";
            case "scikit-learn":
            case "sklearn":
                return "替代：简单模型可用 numpy 手写（线性回归/聚类）；复杂训练请在电脑上完成，"
                        + "把参数导出为 JSON 在 PyNova 里推理。";
            case "opencv-python":
            case "opencv-python-headless":
            case "opencv":
                return "替代：图像读写/缩放/滤镜用已预置的 pillow（PIL），数组运算用 numpy。";
            case "lxml":
                return "替代：到 Pip 页「方案」下载 lxml 库包（GitHub）；或用标准库 xml.etree.ElementTree，HTML 解析装纯 Python 的 beautifulsoup4。";
            case "ddddocr":
            case "onnxruntime":
                return "ddddocr 本体是纯 Python，但依赖 onnxruntime + opencv-python-headless，"
                        + "两者都没有 Python 3.12 的 Android 原生轮子（Chaquopy 仓库无 onnxruntime，"
                        + "opencv 只有 cp38/cp310），暂时做不了库包，装了也会 import 失败。"
                        + "替代：验证码/OCR 可调用在线 OCR 接口，或在电脑上跑 ddddocr 后把结果传回。";
            case "pygame":
                return "替代：PyNova 没有图形窗口运行时；可用 matplotlib 画图保存图片，"
                        + "或把游戏逻辑写成控制台版练习。";
            case "torch":
            case "tensorflow":
            case "jax":
                return "替代：PyNova 装不了深度学习框架；可在电脑/云端训练后导出权重，"
                        + "用 numpy 在 PyNova 里做推理，或调用在线模型 API。";
            case "cryptography":
            case "pycryptodome":
                return "替代：到 Pip 页「方案」下载对应加密库包（GitHub）；哈希/HMAC 也可用标准库 hashlib、hmac。";
            case "psycopg2":
            case "psycopg2-binary":
            case "mysqlclient":
            case "pymysql":
                return "替代：本地数据用标准库 sqlite3；远程数据库请走后端 HTTP 接口，不要直连。";
            case "pyarrow":
            case "polars":
                return "替代：用标准库 csv/json + numpy 读写表格数据。";
            case "openpyxl":
                return "替代：openpyxl 本身是纯 Python 包，可直接 pip install openpyxl。";
            case "uvloop":
            case "orjson":
            case "ujson":
                return "替代：用标准库 asyncio / json，功能等价只是慢一些。";
            case "regex":
                return "替代：用标准库 re。";
            case "pillow":
            case "numpy":
            case "matplotlib":
            case "flask":
            case "markupsafe":
                return "替代：它已随 App 预置，可直接 import，不需要安装。";
            default:
                for (String[] pack : GITHUB_PACKS) {
                    if (pack[0].equals(normalize(name))) {
                        return "替代：到 Pip 页「方案」下载 " + pack[1]
                                + " 库包（GitHub），装好即可 import。";
                    }
                }
                return "";
        }
    }

    /** Full native-package failure message with alternative. */
    public static String nativeUnsupportedMessage(String name) {
        String alt = nativeAlternative(name);
        return name + " 没有纯 Python 安装包，暂不支持（原生包带编译代码，"
                + "运行时 pip 装不了，需打包 App 时预置）"
                + (alt.isEmpty()
                        ? "。替代：找纯 Python 实现的同类库，或用标准库/已预置的 "
                                + "numpy、pillow、matplotlib 完成同样功能。"
                        : "。" + alt);
    }

    public static String normalize(String name) {
        String n = name.trim();
        int bracket = n.indexOf('[');
        if (bracket > 0) n = n.substring(0, bracket);
        int eq = n.indexOf('=');
        if (eq > 0) n = n.substring(0, eq);
        int lt = n.indexOf('<');
        if (lt > 0) n = n.substring(0, lt);
        int gt = n.indexOf('>');
        if (gt > 0) n = n.substring(0, gt);
        return n.trim().toLowerCase(Locale.US).replace('_', '-').replace('.', '-');
    }

    /** Package sources; Tsinghua is the default. */
    public static final String[][] SOURCES = {
            {"tsinghua", "清华源", "https://pypi.tuna.tsinghua.edu.cn/simple"},
            {"aliyun", "阿里云", "https://mirrors.aliyun.com/pypi/simple"},
            {"douban", "豆瓣", "https://pypi.doubanio.com/simple"},
            {"ustc", "中科大", "https://pypi.mirrors.ustc.edu.cn/simple"},
            {"huawei", "华为云", "https://repo.huaweicloud.com/repository/pypi/simple"},
            {"tencent", "腾讯云", "https://mirrors.cloud.tencent.com/pypi/simple"},
            {"official", "官方源", "https://pypi.org/simple"},
    };

    /** Resolve any source id / Chinese name / alias to its id, or null. */
    public static String resolveSourceId(String v) {
        if (v == null) return null;
        String s = v.trim().toLowerCase(Locale.US);
        if (s.equals("mirror")) return "tsinghua";
        if (s.equals("pypi")) return "official";
        for (String[] src : SOURCES) {
            if (src[0].equals(s) || src[1].equals(v.trim())
                    || src[1].replace("源", "").equals(v.trim())) {
                return src[0];
            }
        }
        return null;
    }

    /** Chaquopy runtime components shipped with the app (e.g.
     *  chaquopy-libcxx required by pandas): present in the APK,
     *  never in site-packages, so pip_check must not flag them. */
    public static boolean isRuntimeProvided(String name) {
        String key = normalize(name);
        return key.startsWith("chaquopy-") || key.equals("chaquopy");
    }

    public String sourceId() {
        android.content.SharedPreferences sp = ctx.getSharedPreferences(
                "yupy", Context.MODE_PRIVATE);
        String id = sp.getString("pip_source", "");
        if (id == null || id.isEmpty()) {
            id = sp.getBoolean("pip_mirror_tsinghua", true)
                    ? "tsinghua" : "official";
        }
        for (String[] src : SOURCES) if (src[0].equals(id)) return id;
        return "tsinghua";
    }

    public void setSourceId(String id) {
        ctx.getSharedPreferences("yupy", Context.MODE_PRIVATE).edit()
                .putString("pip_source", id)
                .putBoolean("pip_mirror_tsinghua", !"official".equals(id))
                .apply();
    }

    public boolean useMirror() { return !"official".equals(sourceId()); }

    public void setUseMirror(boolean v) {
        setSourceId(v ? "tsinghua" : "official");
    }

    public String sourceName() {
        for (String[] src : SOURCES) {
            if (src[0].equals(sourceId())) return src[1];
        }
        return "清华源";
    }

    public String sourceUrl() {
        for (String[] src : SOURCES) {
            if (src[0].equals(sourceId())) return src[2];
        }
        return SOURCES[0][2];
    }

    private static final class Resolved {
        String version;
        String wheelUrl;
        boolean sdist;
        List<String> deps = new ArrayList<>();
        boolean depsFromMetadata;
    }

    private Resolved resolve(String name, String version) throws Exception {
        return useMirror() ? resolveMirror(name, version) : resolveOfficial(name, version);
    }

    private Resolved resolveOfficial(String name, String version) throws Exception {
        JSONObject json = fetchJson(name);
        JSONObject info = json.getJSONObject("info");
        String want = version == null ? "" : version.trim();
        if (!want.isEmpty()) {
            JSONObject releases = json.optJSONObject("releases");
            JSONArray rel = releases == null ? null : releases.optJSONArray(want);
            if (rel == null) {
                throw new IllegalStateException(name + " 没有版本 " + want + "，检查一下版本号");
            }
            for (int i = 0; i < rel.length(); i++) {
                JSONObject u = rel.optJSONObject(i);
                if (u == null || u.optBoolean("yanked")) continue;
                if ("bdist_wheel".equals(u.optString("packagetype"))
                        && u.optString("filename", "").endsWith("-none-any.whl")) {
                    Resolved r = new Resolved();
                    r.version = want;
                    r.wheelUrl = u.getString("url");
                    r.depsFromMetadata = true;
                    return r;
                }
            }
            for (int i = 0; i < rel.length(); i++) {
                JSONObject u = rel.optJSONObject(i);
                if (u == null || u.optBoolean("yanked")) continue;
                if ("sdist".equals(u.optString("packagetype"))) {
                    Resolved r = new Resolved();
                    r.version = want;
                    r.wheelUrl = u.getString("url");
                    r.sdist = true;
                    r.depsFromMetadata = true;
                    return r;
                }
            }
            return null;
        }
        JSONObject wheel = findPureWheel(json);
        if (wheel == null) {
            // Pure-Python sdist-only packages are installable by
            // extracting the source tree; only native extensions
            // are truly unsupported.
            JSONArray urls = json.optJSONArray("urls");
            if (urls != null) {
                for (int i = 0; i < urls.length(); i++) {
                    JSONObject u = urls.optJSONObject(i);
                    if (u != null && !u.optBoolean("yanked")
                            && "sdist".equals(u.optString("packagetype"))) {
                        Resolved r = new Resolved();
                        r.version = info.optString("version", "");
                        r.wheelUrl = u.getString("url");
                        r.sdist = true;
                        JSONArray deps = info.optJSONArray("requires_dist");
                        if (deps != null) {
                            for (int j = 0; j < deps.length(); j++) {
                                r.deps.add(deps.optString(j, ""));
                            }
                        }
                        return r;
                    }
                }
            }
            return null;
        }
        Resolved r = new Resolved();
        r.version = info.optString("version", "");
        r.wheelUrl = wheel.getString("url");
        JSONArray deps = info.optJSONArray("requires_dist");
        if (deps != null) {
            for (int i = 0; i < deps.length(); i++) r.deps.add(deps.optString(i, ""));
        }
        return r;
    }

    /** Tsinghua simple index: parse wheel links, pick newest pure wheel. */
    private Resolved resolveMirror(String name, String version) throws Exception {
        String url = sourceUrl() + "/"
                + URLEncoder.encode(normalize(name), "UTF-8") + "/";
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(10000);
        conn.setReadTimeout(15000);
        conn.setRequestProperty("User-Agent", "PyNova/" + BuildConfig.VERSION_NAME);
        int code = conn.getResponseCode();
        if (code == 404) throw new IllegalStateException(sourceName() + "上没有这个包，检查一下名字");
        if (code != 200) throw new IllegalStateException(sourceName() + "返回 " + code);
        String html;
        try (InputStream in = conn.getInputStream()) {
            html = new String(Io.readAll(in), StandardCharsets.UTF_8);
        } finally {
            conn.disconnect();
        }
        String wantVersion = version == null ? "" : version.trim();
        Matcher m = Pattern.compile("href=\"([^\"]+\\.whl)(?:#[^\"]*)?\"").matcher(html);
        String bestUrl = null;
        String bestVersion = null;
        while (m.find()) {
            String href = m.group(1);
            String filename = href.substring(href.lastIndexOf('/') + 1);
            if (!filename.endsWith("-none-any.whl")) continue;
            String[] parts = filename.split("-");
            if (parts.length < 2) continue;
            String ver = parts[1];
            if (!wantVersion.isEmpty() && !wantVersion.equals(ver)) continue;
            // Skip pre-releases when a stable wheel exists.
            boolean pre = ver.matches(".*(a|b|rc|dev)\\d.*");
            boolean bestPre = bestVersion != null
                    && bestVersion.matches(".*(a|b|rc|dev)\\d.*");
            if (bestVersion == null || (bestPre && !pre)
                    || (pre == bestPre && compareVersion(ver, bestVersion) > 0)) {
                bestVersion = ver;
                try {
                    bestUrl = new URL(new URL(url), href).toString();
                } catch (Exception e) {
                    bestUrl = href;
                }
            }
        }
        if (bestUrl == null) {
            Matcher sm = Pattern.compile(
                    "href=\"([^\"]+\\.(?:tar\\.gz|zip))(?:#[^\"]*)?\"")
                    .matcher(html);
            String sdistUrl = null;
            String sdistVersion = null;
            while (sm.find()) {
                String href = sm.group(1);
                String filename = href.substring(href.lastIndexOf('/') + 1);
                String stem = filename.replaceAll(
                        "\\.(tar\\.gz|zip)$", "");
                int dash = stem.lastIndexOf('-');
                if (dash <= 0) continue;
                String ver = stem.substring(dash + 1);
                if (!wantVersion.isEmpty() && !wantVersion.equals(ver)) {
                    continue;
                }
                if (sdistVersion == null
                        || compareVersion(ver, sdistVersion) > 0) {
                    sdistVersion = ver;
                    try {
                        sdistUrl = new URL(new URL(url), href).toString();
                    } catch (Exception e) {
                        sdistUrl = href;
                    }
                }
            }
            if (sdistUrl != null) {
                Resolved r = new Resolved();
                r.version = sdistVersion;
                r.wheelUrl = sdistUrl;
                r.sdist = true;
                r.depsFromMetadata = true;
                return r;
            }
            if (!wantVersion.isEmpty() && !html.contains("-" + wantVersion + "-")
                    && !html.contains("-" + wantVersion + ".")) {
                throw new IllegalStateException(name + " 在" + sourceName() + "上没有版本 "
                        + wantVersion + "，检查一下版本号");
            }
            return null;
        }
        Resolved r = new Resolved();
        r.version = bestVersion;
        r.wheelUrl = bestUrl;
        r.depsFromMetadata = true;
        return r;
    }

    static int compareVersion(String a, String b) {
        String[] pa = a.split("[^0-9]+");
        String[] pb = b.split("[^0-9]+");
        int n = Math.max(pa.length, pb.length);
        for (int i = 0; i < n; i++) {
            int va = i < pa.length && !pa[i].isEmpty() ? Integer.parseInt(pa[i]) : 0;
            int vb = i < pb.length && !pb[i].isEmpty() ? Integer.parseInt(pb[i]) : 0;
            if (va != vb) return Integer.compare(va, vb);
        }
        return a.compareTo(b);
    }

    /** Pure wheel download size in bytes; 0 builtin, -1 no pure wheel. */
    public long pureWheelSize(String name) throws Exception {
        if (BUILTIN.contains(normalize(name))) return 0;
        JSONObject wheel = findPureWheel(fetchJson(name));
        return wheel == null ? -1 : wheel.optLong("size", -1);
    }

    /** Latest version on PyPI (download still follows the source). */
    public String latestVersion(String name) throws Exception {
        try {
            return fetchJson(name).getJSONObject("info").optString("version", "");
        } catch (Exception e) {
            // Mirror JSON endpoint as fallback (official may be slow).
            String base = sourceUrl().replace("/simple", "");
            HttpURLConnection conn = (HttpURLConnection) new URL(
                    base + "/pypi/" + URLEncoder.encode(normalize(name), "UTF-8")
                            + "/json").openConnection();
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(10000);
            conn.setRequestProperty("User-Agent", "PyNova/" + BuildConfig.VERSION_NAME);
            if (conn.getResponseCode() != 200) throw e;
            try (InputStream in = conn.getInputStream()) {
                return new JSONObject(new String(Io.readAll(in),
                        StandardCharsets.UTF_8)).getJSONObject("info")
                        .optString("version", "");
            } finally {
                conn.disconnect();
            }
        }
    }

    public static boolean isNewer(String latest, String current) {
        // Sentinel versions (内置/已禁用/库包) are not versions:
        // comparing them as 0 made every pack look updatable.
        return latest != null && !latest.isEmpty() && current != null
                && !current.isEmpty()
                && Character.isDigit(current.charAt(0))
                && compareVersion(latest, current) > 0;
    }

    public JSONObject fetchJson(String name) throws Exception {
        String url = "https://pypi.org/pypi/" + URLEncoder.encode(normalize(name), "UTF-8") + "/json";
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(10000);
        conn.setReadTimeout(15000);
        conn.setRequestProperty("User-Agent", "PyNova/" + BuildConfig.VERSION_NAME);
        int code = conn.getResponseCode();
        if (code == 404) throw new IllegalStateException("PyPI 上没有这个包，检查一下名字");
        if (code != 200) throw new IllegalStateException("PyPI 返回 " + code);
        try (InputStream in = conn.getInputStream()) {
            return new JSONObject(new String(Io.readAll(in), StandardCharsets.UTF_8));
        } finally {
            conn.disconnect();
        }
    }

    public JSONObject findPureWheel(JSONObject json) {
        JSONArray urls = json.optJSONArray("urls");
        if (urls == null) return null;
        for (int i = 0; i < urls.length(); i++) {
            JSONObject u = urls.optJSONObject(i);
            if (u == null) continue;
            String filename = u.optString("filename", "");
            if (!u.optBoolean("yanked")
                    && "bdist_wheel".equals(u.optString("packagetype"))
                    && filename.endsWith("-none-any.whl")) {
                return u;
            }
        }
        return null;
    }

    /**
     * Search PyPI by package name. Rows are [name, version, summary, pure]
     * where pure is "1" (pure wheel confirmed), "0" (none) or "" (unknown,
     * resolved at install time). Exact-name JSON lookup first, then the
     * PyPI search page for near matches. Metadata comes from PyPI; the
     * download itself follows the selected source. Throws on network
     * failure instead of pretending there are no results.
     */
    public List<String[]> search(String query, int limit) throws Exception {
        String q = query == null ? "" : query.trim();
        List<String[]> out = new ArrayList<>();
        if (q.isEmpty()) return out;
        Set<String> seen = new HashSet<>();
        Exception exactError = null;
        try {
            JSONObject json = fetchJson(q);
            JSONObject info = json.getJSONObject("info");
            String name = info.optString("name", q);
            out.add(new String[]{name, info.optString("version", ""),
                    info.optString("summary", ""),
                    findPureWheel(json) != null ? "1" : "0"});
            seen.add(normalize(name));
        } catch (Exception e) {
            String msg = e.getMessage() == null ? "" : e.getMessage();
            if (!msg.contains("没有这个包")) exactError = e;
        }
        try {
            for (String[] row : searchPage(q)) {
                if (seen.add(normalize(row[0]))) out.add(row);
                if (out.size() >= limit) break;
            }
        } catch (Exception e) {
            if (out.isEmpty()) throw exactError != null ? exactError : e;
        }
        if (out.isEmpty() && exactError != null) throw exactError;
        return out;
    }

    private List<String[]> searchPage(String q) throws Exception {
        String url = "https://pypi.org/search/?q=" + URLEncoder.encode(q, "UTF-8");
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(10000);
        conn.setReadTimeout(15000);
        conn.setRequestProperty("User-Agent", "PyNova/" + BuildConfig.VERSION_NAME);
        conn.setRequestProperty("Accept", "text/html");
        int code = conn.getResponseCode();
        if (code != 200) throw new IllegalStateException("PyPI 搜索返回 " + code);
        String html;
        try (InputStream in = conn.getInputStream()) {
            html = new String(Io.readAll(in), StandardCharsets.UTF_8);
        } finally {
            conn.disconnect();
        }
        List<String[]> rows = new ArrayList<>();
        Matcher m = Pattern.compile(
                "package-snippet__name\">\\s*([^<]+?)\\s*</span>"
                        + "\\s*<span class=\"package-snippet__version\">\\s*([^<]*?)\\s*</span>"
                        + "(?:(?:(?!</a>).)*?<p class=\"package-snippet__description\">"
                        + "\\s*([^<]*?)\\s*</p>)?",
                Pattern.DOTALL).matcher(html);
        while (m.find() && rows.size() < 20) {
            String summary = m.group(3) == null ? "" : unescapeHtml(m.group(3).trim());
            rows.add(new String[]{unescapeHtml(m.group(1).trim()),
                    m.group(2).trim(), summary, ""});
        }
        return rows;
    }

    private static String unescapeHtml(String s) {
        return s.replace("&lt;", "<").replace("&gt;", ">")
                .replace("&quot;", "\"").replace("&#39;", "'")
                .replace("&apos;", "'").replace("&amp;", "&");
    }

    /** Blocking; call off the UI thread. Returns human-readable notes. */
    public List<String> install(String name, Progress progress) throws Exception {
        return install(name, null, progress);
    }

    /** version null/empty installs the latest pure wheel from the source. */
    public List<String> install(String name, String version, Progress progress)
            throws Exception {
        List<String> notes = new ArrayList<>();
        installRecursive(name, version, 0, new HashSet<>(), notes, progress);
        return notes;
    }

    private void installRecursive(String name, String version, int depth, Set<String> visiting,
                                  List<String> notes, Progress progress) throws Exception {
        String key = normalize(name);
        if (BUILTIN.contains(key) && !isBuiltinDisabled(key)) {
            if (depth == 0) notes.add(name + " 已随 App 预置，可直接 import");
            return;
        }
        if (packProvides(name)) {
            String want0 = depth == 0 && version != null ? version.trim() : "";
            if (!want0.isEmpty() && !want0.equals(installedVersion(name))) {
                throw new IllegalStateException(name + " " + installedVersion(name)
                        + " 是 GitHub 库包带入的原生依赖，不能单独升级到 "
                        + want0 + "，随库包更新");
            }
            if (depth == 0) notes.add(name + " 已通过 GitHub 库包安装，可直接 import");
            return;
        }
        String want = depth == 0 && version != null ? version.trim() : "";
        JSONObject existing = loadMeta().optJSONObject(key);
        if (existing != null && (want.isEmpty()
                || want.equals(existing.optString("version", "")))) {
            if (depth == 0) notes.add(name + " 已安装");
            return;
        }
        if (!visiting.add(key)) return;
        if (progress != null) progress.onProgress("正在从" + sourceName() + "查询 " + name + " …");
        Resolved resolved;
        try {
            resolved = resolve(name, want);
        } catch (Exception e) {
            throw new IllegalStateException(sourceName() + "查询失败：" + friendlyError(e)
                    + (useMirror() ? "（可切换官方源重试）" : ""));
        }
        if (resolved == null) {
            if (depth == 0) {
                throw new IllegalStateException(want.isEmpty()
                        ? nativeUnsupportedMessage(name)
                        : name + " " + want + " 没有纯 Python 安装包，暂不支持。"
                                + nativeAlternative(name));
            }
            String alt = nativeAlternative(name);
            notes.add("依赖 " + name + " 是原生包，已跳过，相关功能可能不可用"
                    + (alt.isEmpty() ? "" : "。" + alt));
            return;
        }
        String resolvedVersion = resolved.version;
        if (progress != null) progress.onProgress("正在下载 " + name + " " + resolvedVersion + " …");
        List<String> files = resolved.sdist
                ? downloadAndExtractSdist(resolved.wheelUrl, name,
                        resolvedVersion, progress)
                : downloadAndUnzip(resolved.wheelUrl, name, progress);
        if (existing != null) {
            // Version switch: drop files the new version no longer ships.
            JSONArray oldFiles = existing.optJSONArray("files");
            Set<String> keep = new HashSet<>(files);
            if (oldFiles != null) {
                for (int i = 0; i < oldFiles.length(); i++) {
                    String f = oldFiles.optString(i);
                    if (!keep.contains(f)) deleteInSitePackages(f);
                }
            }
        }
        JSONObject meta = loadMeta();
        JSONObject entry = new JSONObject();
        entry.put("version", resolvedVersion);
        entry.put("files", new JSONArray(files));
        meta.put(key, entry);
        saveMeta(meta);
        notes.add("已安装 " + name + " " + resolvedVersion);
        boolean depFailed = false;
        if (depth < 3) {
            List<String> deps = resolved.deps;
            if (resolved.depsFromMetadata) deps = readMetadataDeps(files);
            if (deps != null) {
                for (String dep : deps) {
                    if (dep.contains("extra ==") || dep.contains("extra==")) continue;
                    if (dep.contains("sys_platform") && dep.contains("win")) continue;
                    if (dep.contains("platform_system") && dep.contains("Windows")) continue;
                    if (dep.contains("sys_platform") && dep.contains("darwin")) continue;
                    if (dep.contains("sys_platform") && dep.contains("win32")) continue;
                    Matcher m = Pattern.compile("^\\s*([A-Za-z0-9_.-]+)").matcher(dep);
                    if (m.find()) {
                        try {
                            installRecursive(m.group(1), null, depth + 1, visiting, notes, progress);
                        } catch (Exception e) {
                            depFailed = true;
                            notes.add("依赖 " + m.group(1) + " 安装失败：" + friendlyError(e));
                        }
                    }
                }
            }
        }
        if (depFailed) {
            // Don't mark as installed: retrying must re-resolve deps
            // instead of reporting "already installed".
            JSONObject meta2 = loadMeta();
            meta2.remove(key);
            saveMeta(meta2);
            notes.add(name + " 本体已下载但依赖没装全，再装一次会重试依赖");
        }
    }

    /** Requires-Dist lines from the installed wheel's METADATA (mirror path). */
    private List<String> readMetadataDeps(List<String> files) {
        List<String> deps = new ArrayList<>();
        for (String f : files) {
            if (f.endsWith(".dist-info/METADATA")) {
                try {
                    String text = Io.read(new File(prefs.sitePackagesDir(), f));
                    for (String line : text.split("\n")) {
                        if (line.startsWith("Requires-Dist:")) {
                            deps.add(line.substring("Requires-Dist:".length()).trim());
                        }
                    }
                } catch (Exception ignored) {}
                break;
            }
        }
        return deps;
    }

    /**
     * Install a pure-Python sdist: download, unpack (.tar.gz/.zip),
     * copy package dirs / top-level modules into site-packages and
     * synthesize dist-info from PKG-INFO. Native extensions inside
     * mean it is not pure: refuse instead of half-installing.
     */
    private List<String> downloadAndExtractSdist(String url, String name,
            String version, Progress progress) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(10000);
        conn.setReadTimeout(30000);
        conn.setRequestProperty("User-Agent", "PyNova/" + BuildConfig.VERSION_NAME);
        if (conn.getResponseCode() != 200) {
            throw new IllegalStateException("下载失败 " + conn.getResponseCode());
        }
        File tmpDir = new File(ctx.getCacheDir(),
                "sdist-" + normalize(name) + "-" + System.currentTimeMillis());
        tmpDir.mkdirs();
        try {
            String lower = url.toLowerCase(Locale.US);
            try (InputStream in = conn.getInputStream()) {
                if (lower.contains(".zip")) {
                    extractZip(in, tmpDir);
                } else {
                    extractTarGz(in, tmpDir);
                }
            } finally {
                conn.disconnect();
            }
            File root = tmpDir;
            File[] top = tmpDir.listFiles();
            if (top != null && top.length == 1 && top[0].isDirectory()) {
                root = top[0];
            }
            File srcRoot = new File(root, "src");
            if (!srcRoot.isDirectory()) srcRoot = root;
            // Native extension check in the source tree.
            if (hasNativeExtension(srcRoot)) {
                throw new IllegalStateException(name
                        + " 源码包含原生扩展，不是纯 Python 包，暂不支持。"
                        + nativeAlternative(name));
            }
            File destRoot = prefs.sitePackagesDir();
            destRoot.mkdirs();
            List<String> files = new ArrayList<>();
            File[] children = srcRoot.listFiles();
            if (children != null) {
                for (File child : children) {
                    String cn = child.getName();
                    if (child.isDirectory()) {
                        if (cn.endsWith(".egg-info") || cn.equals("tests")
                                || cn.equals("test") || cn.startsWith(".")) {
                            continue;
                        }
                        if (new File(child, "__init__.py").isFile()
                                || dirHasPython(child)) {
                            copyTree(child, new File(destRoot, cn),
                                    destRoot, files);
                        }
                    } else if (cn.endsWith(".py")
                            && !cn.equals("setup.py")
                            && !cn.equals("conftest.py")) {
                        copyFile(child, new File(destRoot, cn));
                        files.add(cn);
                    }
                }
            }
            if (files.isEmpty()) {
                throw new IllegalStateException(name
                        + " 源码包里没找到可安装的 Python 模块");
            }
            String distInfo = normalize(name).replace('-', '_')
                    + "-" + version + ".dist-info";
            File diDir = new File(destRoot, distInfo);
            diDir.mkdirs();
            File pkgInfo = new File(root, "PKG-INFO");
            String metadata;
            if (pkgInfo.isFile()) {
                metadata = Io.read(pkgInfo);
            } else {
                metadata = "Metadata-Version: 2.1\nName: " + name
                        + "\nVersion: " + version + "\n";
            }
            Io.write(new File(diDir, "METADATA"), metadata);
            files.add(distInfo + "/METADATA");
            return files;
        } finally {
            deleteRecursively(tmpDir);
        }
    }

    private static boolean dirHasPython(File dir) {
        File[] kids = dir.listFiles();
        if (kids == null) return false;
        for (File k : kids) {
            if (k.isFile() && k.getName().endsWith(".py")) return true;
        }
        return false;
    }

    private static boolean hasNativeExtension(File dir) {
        File[] kids = dir.listFiles();
        if (kids == null) return false;
        for (File k : kids) {
            String n = k.getName().toLowerCase(Locale.US);
            if (k.isDirectory()) {
                if (!n.equals("tests") && !n.equals("test")
                        && hasNativeExtension(k)) return true;
            } else if (n.endsWith(".so") || n.endsWith(".pyd")
                    || n.endsWith(".pyx")) {
                return true;
            }
        }
        return false;
    }

    private static void copyTree(File src, File dst, File destRoot,
                                 List<String> files) throws Exception {
        if (src.isDirectory()) {
            dst.mkdirs();
            File[] kids = src.listFiles();
            if (kids != null) {
                for (File k : kids) {
                    if (k.getName().equals("__pycache__")) continue;
                    copyTree(k, new File(dst, k.getName()), destRoot, files);
                }
            }
        } else {
            copyFile(src, dst);
            String rootPath = destRoot.getCanonicalPath();
            String path = dst.getCanonicalPath();
            files.add(path.substring(rootPath.length() + 1)
                    .replace(File.separatorChar, '/'));
        }
    }

    private static void copyFile(File src, File dst) throws Exception {
        File parent = dst.getParentFile();
        if (parent != null) parent.mkdirs();
        try (InputStream in = new java.io.FileInputStream(src);
             FileOutputStream out = new FileOutputStream(dst)) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
        }
    }

    private static void extractZip(InputStream in, File dest)
            throws Exception {
        String rootPath = dest.getCanonicalPath();
        try (ZipInputStream zip = new ZipInputStream(in)) {
            ZipEntry entry;
            byte[] buf = new byte[8192];
            while ((entry = zip.getNextEntry()) != null) {
                File out = new File(dest, entry.getName());
                if (!out.getCanonicalPath().startsWith(rootPath)) {
                    throw new IllegalStateException("安装包包含非法路径，已中止");
                }
                if (entry.isDirectory()) {
                    out.mkdirs();
                    continue;
                }
                File parent = out.getParentFile();
                if (parent != null) parent.mkdirs();
                try (FileOutputStream fos = new FileOutputStream(out)) {
                    int n;
                    while ((n = zip.read(buf)) != -1) fos.write(buf, 0, n);
                }
            }
        }
    }

    /** Minimal ustar reader for .tar.gz sdists. */
    private static void extractTarGz(InputStream in, File dest)
            throws Exception {
        String rootPath = dest.getCanonicalPath();
        try (java.util.zip.GZIPInputStream gz =
                     new java.util.zip.GZIPInputStream(in)) {
            byte[] header = new byte[512];
            while (true) {
                int read = readFully(gz, header);
                if (read < 512) break;
                boolean empty = true;
                for (byte b : header) if (b != 0) { empty = false; break; }
                if (empty) break;
                String name = tarString(header, 0, 100);
                String prefix = tarString(header, 345, 155);
                if (!prefix.isEmpty()) name = prefix + "/" + name;
                long size = tarOctal(header, 124, 12);
                char type = (char) header[156];
                File out = new File(dest, name);
                if (!out.getCanonicalPath().startsWith(rootPath)) {
                    throw new IllegalStateException("安装包包含非法路径，已中止");
                }
                if (type == '5') {
                    out.mkdirs();
                } else if (type == '0' || type == '\0') {
                    File parent = out.getParentFile();
                    if (parent != null) parent.mkdirs();
                    try (FileOutputStream fos = new FileOutputStream(out)) {
                        long left = size;
                        byte[] buf = new byte[8192];
                        while (left > 0) {
                            int n = gz.read(buf, 0,
                                    (int) Math.min(buf.length, left));
                            if (n == -1) break;
                            fos.write(buf, 0, n);
                            left -= n;
                        }
                    }
                } else {
                    skipFully(gz, size);
                }
                long pad = (512 - (size % 512)) % 512;
                if (pad > 0) skipFully(gz, pad);
            }
        }
    }

    private static int readFully(InputStream in, byte[] buf)
            throws Exception {
        int total = 0;
        while (total < buf.length) {
            int n = in.read(buf, total, buf.length - total);
            if (n == -1) break;
            total += n;
        }
        return total;
    }

    private static void skipFully(InputStream in, long count)
            throws Exception {
        long left = count;
        byte[] buf = new byte[8192];
        while (left > 0) {
            int n = in.read(buf, 0, (int) Math.min(buf.length, left));
            if (n == -1) break;
            left -= n;
        }
    }

    private static String tarString(byte[] header, int off, int len) {
        int end = off;
        while (end < off + len && header[end] != 0) end++;
        return new String(header, off, end - off, StandardCharsets.UTF_8)
                .trim();
    }

    private static long tarOctal(byte[] header, int off, int len) {
        String text = tarString(header, off, len).trim();
        if (text.isEmpty()) return 0;
        try {
            return Long.parseLong(text, 8);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private List<String> downloadAndUnzip(String url, String name, Progress progress) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(10000);
        conn.setReadTimeout(30000);
        conn.setRequestProperty("User-Agent", "PyNova/" + BuildConfig.VERSION_NAME);
        if (conn.getResponseCode() != 200) {
            throw new IllegalStateException("下载失败 " + conn.getResponseCode());
        }
        long total = conn.getContentLengthLong();
        File destRoot = prefs.sitePackagesDir();
        String rootPath = destRoot.getCanonicalPath();
        List<String> files = new ArrayList<>();
        java.io.InputStream raw = conn.getInputStream();
        java.io.FilterInputStream counting = new java.io.FilterInputStream(raw) {
            long read;
            long lastReport;
            long startAt = System.currentTimeMillis();
            @Override public int read(byte[] b, int off, int len) throws java.io.IOException {
                int n = super.read(b, off, len);
                if (n > 0) {
                    read += n;
                    long now = System.currentTimeMillis();
                    if (progress != null && now - lastReport >= 200) {
                        lastReport = now;
                        double secs = Math.max(0.1, (now - startAt) / 1000.0);
                        double speed = read / secs;
                        String speedText = speed > 1048576
                                ? String.format(java.util.Locale.US, "%.1fMB/s", speed / 1048576)
                                : String.format(java.util.Locale.US, "%.0fKB/s", speed / 1024);
                        if (total > 0) {
                            int pct = (int) Math.min(100, read * 100 / total);
                            int filled = pct / 5;
                            StringBuilder bar = new StringBuilder();
                            for (int i = 0; i < 20; i++) bar.append(i < filled ? '#' : '-');
                            progress.onProgress("下载 " + name + " " + pct + "%|"
                                    + bar + "| " + speedText);
                        } else {
                            progress.onProgress("下载 " + name + " "
                                    + (read / 1024) + "KB · " + speedText);
                        }
                    }
                }
                return n;
            }
        };
        try (ZipInputStream zip = new ZipInputStream(counting)) {
            ZipEntry entry;
            byte[] buf = new byte[8192];
            while ((entry = zip.getNextEntry()) != null) {
                File out = new File(destRoot, entry.getName());
                if (!out.getCanonicalPath().startsWith(rootPath)) {
                    throw new IllegalStateException("安装包包含非法路径，已中止");
                }
                if (entry.isDirectory()) {
                    out.mkdirs();
                    continue;
                }
                File parent = out.getParentFile();
                if (parent != null) parent.mkdirs();
                try (FileOutputStream fos = new FileOutputStream(out)) {
                    int n;
                    while ((n = zip.read(buf)) != -1) fos.write(buf, 0, n);
                }
                files.add(entry.getName());
            }
        } finally {
            conn.disconnect();
        }
        return files;
    }

    /** Deletes the package files, its dist-info and now-empty folders. */
    public boolean uninstall(String name) {
        String key = normalize(name);
        JSONObject meta = loadMeta();
        JSONObject entry = meta.optJSONObject(key);
        if (entry == null) return false;
        File root = prefs.sitePackagesDir();
        List<File> parents = new ArrayList<>();
        JSONArray files = entry.optJSONArray("files");
        if (files != null) {
            for (int i = 0; i < files.length(); i++) {
                File f = new File(root, files.optString(i));
                if (!insideSitePackages(f)) continue;
                File parent = f.getParentFile();
                f.delete();
                if (parent != null) parents.add(parent);
            }
        }
        File[] children = root.listFiles();
        if (children != null) {
            String dash = key + "-";
            String under = key.replace('-', '_') + "-";
            for (File child : children) {
                String n = child.getName().toLowerCase(Locale.US);
                if (child.isDirectory() && n.endsWith(".dist-info")
                        && (n.startsWith(dash) || n.startsWith(under))) {
                    deleteRecursively(child);
                }
            }
        }
        parents.sort((a, b) -> b.getPath().length() - a.getPath().length());
        for (File dir : parents) {
            File d = dir;
            while (d != null && !d.equals(root) && insideSitePackages(d)) {
                if (!d.delete()) break;
                d = d.getParentFile();
            }
        }
        meta.remove(key);
        saveMeta(meta);
        return true;
    }

    private boolean insideSitePackages(File f) {
        try {
            String rootPath = prefs.sitePackagesDir().getCanonicalPath();
            String path = f.getCanonicalPath();
            return path.equals(rootPath) || path.startsWith(rootPath + File.separator);
        } catch (Exception e) {
            return false;
        }
    }

    private void deleteInSitePackages(String relative) {
        File f = new File(prefs.sitePackagesDir(), relative);
        if (insideSitePackages(f)) f.delete();
    }

    private static void deleteRecursively(File f) {
        File[] children = f.listFiles();
        if (children != null) {
            for (File child : children) deleteRecursively(child);
        }
        f.delete();
    }


    // ---------- GitHub native library packs ----------
    // Optional native packs live on GitHub Releases (tag packs-v1);
    // the App downloads, sha256-verifies and unpacks them into
    // site-packages. Shared libs land in chaquopy/lib and are
    // preloaded by YuPyApp before Python starts in the :run process.

    public static final String PACK_BASE_URL =
            "https://github.com/yuezwp-design/PyNova/releases/download/packs-v1/";

    /** {id, display name, file, size bytes, sha256, import hint} */
    public static final String[][] GITHUB_PACKS = {
            {"pandas", "pandas 数据分析", "pynova-pack-pandas.zip", "10824073", "77f6be415f7687b3d54a3c27015838bc1eb874ea7a327075a91c137441f39298", "import pandas"},
            {"lxml", "lxml XML/HTML 解析", "pynova-pack-lxml.zip", "2392377", "e4b69808c6e037278ca63d61af99ef6261100246e8087636dc8abb92f431a1e1", "import lxml"},
            {"cryptography", "cryptography 加密", "pynova-pack-cryptography.zip", "1375537", "cde33f568da9b585b03bed5af37367989676654755200ec292a2400a64592e05", "import cryptography"},
            {"pycryptodome", "pycryptodome 加密", "pynova-pack-pycryptodome.zip", "1621848", "ac1e739b485c8449caf8ff693b5cd0fdf1e2ce74ca719ea72aedb37cbb1ae591", "import Crypto"},
            {"bcrypt", "bcrypt 密码哈希", "pynova-pack-bcrypt.zip", "311818", "b3213a010239fc97a0ef6bf6120bf22bdf2709d00756d03d4f9fa323a3b37a58", "import bcrypt"},
            {"pynacl", "PyNaCl 加密", "pynova-pack-pynacl.zip", "475671", "f5f7c8942ab6ee85f41f5f3e9c259a5501912010855d4a0c7bf409231adc5691", "import nacl"},
            {"pyyaml", "PyYAML", "pynova-pack-pyyaml.zip", "204925", "4bc4dc28d986c0cc4008a56a147a78c9372aff3709c22ee42c29dbbe50e0920f", "import yaml"},
            {"regex", "regex 正则", "pynova-pack-regex.zip", "286115", "b4782f2f6457eb461f67b7683cb7704dbcff99dec17dbd647cfcea07ff670edc", "import regex"},
            {"aiohttp", "aiohttp 异步 HTTP", "pynova-pack-aiohttp.zip", "570774", "3fbbb3ebf1496abbf10d9a9a58ae9a0c7de1587e071f6fe6a30f145a4d92ca6f", "import aiohttp"},
            {"tornado", "tornado Web 框架", "pynova-pack-tornado.zip", "443859", "fbc798850618ce63a90a5edec4f35780004be08b9b2bbbb64b1149e969085cf5", "import tornado"},
            {"psutil", "psutil 系统信息", "pynova-pack-psutil.zip", "227223", "d9598940564b6e0429b056a5c35574a97b4971f35f800bdafeb2dd7788584e6e", "import psutil"},
            {"greenlet", "greenlet 协程", "pynova-pack-greenlet.zip", "260043", "e09d50f21497035e7f73f3367299ef37f40cd0d5cceb7cc5a0e717860d55abbf", "import greenlet"},
            {"grpcio", "grpcio RPC", "pynova-pack-grpcio.zip", "3631598", "c7896672d032226aa3f3c1bef6759d2382e7e430b736826de2da2492df1d2e5e", "import grpc"},
            {"zstandard", "zstandard 压缩", "pynova-pack-zstandard.zip", "902573", "5f5d080060b919f2ba13a8d94d0e67096cc40bbe5725bab69413daf435d18982", "import zstandard"},
            {"brotli", "Brotli 压缩", "pynova-pack-brotli.zip", "406021", "bd9dc73ee922fe4ba9b6e67814fe4a2181dea5644edc213f58305f3ca70c1c1a", "import brotli"},
            {"pyproj", "pyproj 地理投影", "pynova-pack-pyproj.zip", "5263936", "e3f71b6240223d487b9dc2dcc70a2b1dbcd208e5f3c2b5c50c851fc2ec2c512c", "import pyproj"},
            {"argon2-cffi", "argon2 密码哈希", "pynova-pack-argon2-cffi.zip", "328943", "31d80d0f27f9a0806847dd265307e68e4a075b73aecb28443ba81cf210151934", "import argon2"},
            {"bitarray", "bitarray 位数组", "pynova-pack-bitarray.zip", "116373", "7913d6c48e77ee808faaa8f5f3cd6c3ba22845c2726ae5ccb935f11581ef0cd3", "import bitarray"},
            {"editdistance", "editdistance 编辑距离", "pynova-pack-editdistance.zip", "320016", "d236fc0afbf11b27ef7f95ccbb21b92cd88c3dd12b969ae14145cb05ff2b4291", "import editdistance"},
            {"ephem", "ephem 天文计算", "pynova-pack-ephem.zip", "1415287", "f313ced73b4413de25cf4f1632ccaa4251d2d780d2c759474a37ce79dd8d069c", "import ephem"},
            {"lz4", "lz4 压缩", "pynova-pack-lz4.zip", "164019", "2a70f603f7be04618e59dd839658e35da9e53dc4a6edb65c1acf90ab3dea291c", "import lz4"},
            {"netifaces", "netifaces 网卡信息", "pynova-pack-netifaces.zip", "12168", "a175ecc53d21cf033e02585a365259e810d761b80a20118920034265e33a5c58", "import netifaces"},
            {"pywavelets", "PyWavelets 小波变换", "pynova-pack-pywavelets.zip", "4193169", "28919d7ab51736a817511437a8a56263733e7934798cee4f3d5fa2156d042461", "import pywt"},
            {"pyzbar", "pyzbar 条码识别", "pynova-pack-pyzbar.zip", "876142", "8f11959e99bb6fd13147c846e42dc58a94d98a6430097b7788ffb5a307fd5549", "import pyzbar"},
            {"tgcrypto", "TgCrypto Telegram 加密", "pynova-pack-tgcrypto.zip", "42442", "98d490ac60a553f06cb1f58de3ace2a4a3c4e8017ab124a46b2eb3ef0c16a873", "import tgcrypto"},
            {"google-crc32c", "google-crc32c 校验", "pynova-pack-google-crc32c.zip", "364900", "28751fbf46602acd5f1003f92477515c5f41ebc5140d681a227fd4c48d28c224", "import google_crc32c"},
            {"zope-interface", "zope.interface 接口", "pynova-pack-zope-interface.zip", "201350", "23f7a3c481aab688f62835be7cb825ec8314707852c57fe73dc131f971d1413c", "import zope.interface"},
            {"cytoolz", "cytoolz 函数工具", "pynova-pack-cytoolz.zip", "399478", "3f1dd0a3126f9e69fff2076ac465902fa81f061c7849e9b71e95fe69873f6c4c", "import cytoolz"},
            {"ruamel-yaml-clib", "ruamel.yaml.clib YAML 加速", "pynova-pack-ruamel-yaml-clib.zip", "120023", "f0cf32ab4663b9a896c7d5fb2385e9db614ae2323aa1bb60d67926bfc5021af6", "import ruamel.yaml.clib"},
    };

    public File packMetaFile() {
        return new File(ctx.getFilesDir(), "packs-installed.json");
    }

    private static JSONObject packMetaCache;
    private static long packMetaStamp = Long.MIN_VALUE;
    private static String packMetaPath = "";

    public synchronized JSONObject loadPackMeta() {
        // Stamp-cached like loadMeta: packProvides/isPackInstalled
        // run per row and re-read+reparsed the file every time.
        try {
            File f = packMetaFile();
            long stamp = f.isFile()
                    ? f.lastModified() * 31L + f.length() : -1L;
            if (packMetaCache != null && stamp == packMetaStamp
                    && f.getAbsolutePath().equals(packMetaPath)) {
                return packMetaCache;
            }
            JSONObject parsed = f.isFile()
                    ? new JSONObject(Io.read(f)) : new JSONObject();
            packMetaCache = parsed;
            packMetaStamp = stamp;
            packMetaPath = f.getAbsolutePath();
            return parsed;
        } catch (Exception ignored) {}
        return new JSONObject();
    }

    private synchronized void savePackMeta(JSONObject meta) {
        try {
            File f = packMetaFile();
            Io.write(f, meta.toString());
            packMetaCache = meta;
            packMetaStamp = f.lastModified() * 31L + f.length();
            packMetaPath = f.getAbsolutePath();
        } catch (Exception ignored) {}
    }

    public boolean isPackInstalled(String id) {
        return loadPackMeta().has(id);
    }

    /** Installed version from listInstalled, or "" when absent. */
    public String installedVersion(String name) {
        String key = normalize(name);
        for (String[] row : listInstalled()) {
            if (normalize(row[0]).equals(key)) return row[1];
        }
        return "";
    }

    /** True when the user installed it via pip (meta record), as
     *  opposed to a dist-info that arrived inside a GitHub pack. */
    public boolean isUserInstalled(String name) {
        return loadMeta().has(normalize(name));
    }

    /** Only user-installed pure packages can upgrade via PyPI.
     *  Pack dependencies (cffi inside cryptography, ...) are
     *  native and version-locked to their pack: offering a PyPI
     *  "update" for them silently did nothing. */
    public boolean canPipUpgrade(String name) {
        return isUserInstalled(name) && !packProvides(name)
                && !BUILTIN.contains(normalize(name));
    }

    /** True when a GitHub pack providing this package is installed. */
    public boolean packProvides(String name) {
        String key = normalize(name);
        JSONObject meta = loadPackMeta();
        Iterator<String> keys = meta.keys();
        while (keys.hasNext()) {
            String id = keys.next();
            if (id.equals(key)) return true;
            JSONObject entry = meta.optJSONObject(id);
            JSONArray pkgs = entry == null ? null : entry.optJSONArray("packages");
            if (pkgs != null) {
                for (int i = 0; i < pkgs.length(); i++) {
                    if (key.equals(normalize(pkgs.optString(i, "")))) return true;
                }
            }
        }
        return false;
    }

    private static String sha256Hex(byte[] data) throws Exception {
        byte[] digest = java.security.MessageDigest.getInstance("SHA-256").digest(data);
        StringBuilder sb = new StringBuilder();
        for (byte b : digest) sb.append(String.format(Locale.US, "%02x", b));
        return sb.toString();
    }

    /** Blocking; call off the UI thread. */
    public void installGithubPack(String[] pack, Progress progress) throws Exception {
        String id = pack[0];
        String url = PACK_BASE_URL + pack[2];
        if (progress != null) progress.onProgress("正在从 GitHub 下载 " + pack[1] + " …");
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(60000);
        conn.setInstanceFollowRedirects(true);
        conn.setRequestProperty("User-Agent", "PyNova/" + BuildConfig.VERSION_NAME);
        int code = conn.getResponseCode();
        if (code == 404) {
            conn.disconnect();
            throw new IllegalStateException("GitHub 上还没有这个库包（Releases 的 packs-v1 "
                    + "还没上传 " + pack[2] + "），上传后再试");
        }
        if (code != 200) {
            conn.disconnect();
            throw new IllegalStateException("GitHub 下载失败，返回 " + code);
        }
        byte[] data;
        try (InputStream in = conn.getInputStream()) {
            // Stream with live progress: percent + MB + speed, so a
            // 10MB pack on slow GitHub never looks stuck.
            long total = conn.getContentLengthLong();
            if (total <= 0) {
                try { total = Long.parseLong(pack[3]); }
                catch (Exception ignored) {}
            }
            java.io.ByteArrayOutputStream out =
                    new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[65536];
            long read = 0;
            long lastReport = 0;
            long startAt = System.currentTimeMillis();
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                read += n;
                long now = System.currentTimeMillis();
                if (progress != null && now - lastReport >= 200) {
                    lastReport = now;
                    double secs = Math.max(0.1, (now - startAt) / 1000.0);
                    double speed = read / secs;
                    String speedText = speed > 1048576
                            ? String.format(Locale.US, "%.1fMB/s",
                                    speed / 1048576)
                            : String.format(Locale.US, "%.0fKB/s",
                                    speed / 1024);
                    if (total > 0) {
                        int pct = (int) Math.min(100, read * 100 / total);
                        progress.onProgress("下载 " + pack[1] + " " + pct
                                + "% · " + String.format(Locale.US,
                                        "%.1f/%.1fMB", read / 1048576.0,
                                        total / 1048576.0)
                                + " · " + speedText);
                    } else {
                        progress.onProgress("下载 " + pack[1] + " "
                                + (read / 1024) + "KB · " + speedText);
                    }
                }
            }
            data = out.toByteArray();
        } finally {
            conn.disconnect();
        }
        if (!sha256Hex(data).equalsIgnoreCase(pack[4])) {
            throw new IllegalStateException("库包校验失败（sha256 不一致），已丢弃，请重试");
        }
        if (progress != null) progress.onProgress("正在解压 " + pack[1] + " …");
        File root = prefs.sitePackagesDir();
        List<String> files = new ArrayList<>();
        List<String> packages = new ArrayList<>();
        try (ZipInputStream zip = new ZipInputStream(
                new java.io.ByteArrayInputStream(data))) {
            ZipEntry entry;
            byte[] buf = new byte[65536];
            while ((entry = zip.getNextEntry()) != null) {
                String name = entry.getName();
                if (entry.isDirectory() || name.equals("pynova-pack-manifest.json")) {
                    continue;
                }
                File dest = new File(root, name);
                if (!insideSitePackages(dest)) {
                    throw new IllegalStateException("库包内有非法路径：" + name);
                }
                File parent = dest.getParentFile();
                if (parent != null) parent.mkdirs();
                try (java.io.FileOutputStream out = new java.io.FileOutputStream(dest)) {
                    int n;
                    while ((n = zip.read(buf)) > 0) out.write(buf, 0, n);
                }
                files.add(name);
                if (name.endsWith(".dist-info/METADATA")) {
                    String dist = name.substring(0, name.indexOf(".dist-info/"));
                    int dash = dist.lastIndexOf('-');
                    if (dash > 0) packages.add(dist.substring(0, dash));
                }
            }
        }
        JSONObject meta = loadPackMeta();
        JSONObject record = new JSONObject();
        record.put("files", new JSONArray(files));
        record.put("packages", new JSONArray(packages));
        record.put("sha256", pack[4]);
        meta.put(id, record);
        savePackMeta(meta);
    }

    /** Removes pack files not shared with other installed packs. */
    public boolean uninstallGithubPack(String id) {
        JSONObject meta = loadPackMeta();
        JSONObject entry = meta.optJSONObject(id);
        if (entry == null) return false;
        Set<String> shared = new HashSet<>();
        Iterator<String> keys = meta.keys();
        while (keys.hasNext()) {
            String other = keys.next();
            if (other.equals(id)) continue;
            JSONObject o = meta.optJSONObject(other);
            JSONArray f = o == null ? null : o.optJSONArray("files");
            if (f != null) {
                for (int i = 0; i < f.length(); i++) shared.add(f.optString(i, ""));
            }
        }
        File root = prefs.sitePackagesDir();
        JSONArray files = entry.optJSONArray("files");
        List<File> parents = new ArrayList<>();
        if (files != null) {
            for (int i = 0; i < files.length(); i++) {
                String name = files.optString(i, "");
                if (shared.contains(name)) continue;
                File f = new File(root, name);
                if (!insideSitePackages(f)) continue;
                File parent = f.getParentFile();
                f.delete();
                if (parent != null) parents.add(parent);
            }
        }
        parents.sort((a, b) -> b.getPath().length() - a.getPath().length());
        for (File dir : parents) {
            File d = dir;
            while (d != null && !d.equals(root) && insideSitePackages(d)) {
                if (!d.delete()) break;
                d = d.getParentFile();
            }
        }
        meta.remove(id);
        savePackMeta(meta);
        return true;
    }

    /** Installed packages as [name, version] rows, builtin included. */
    public List<String[]> listInstalled() {
        List<String[]> out = new ArrayList<>();
        JSONObject meta = loadMeta();
        List<String> names = new ArrayList<>();
        Iterator<String> keys = meta.keys();
        while (keys.hasNext()) names.add(keys.next());
        names.sort(String.CASE_INSENSITIVE_ORDER);
        for (String name : names) {
            JSONObject info = meta.optJSONObject(name);
            out.add(new String[]{name, info != null ? info.optString("version", "") : ""});
        }
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (String[] row : out) seen.add(normalize(row[0]));
        // Every builtin, not just the headline eight: dependencies
        // (urllib3/jinja2/contourpy/...) are installed too and
        // pip_list/self-check must not claim they are missing.
        java.util.List<String> builtins = new ArrayList<>(BUILTIN);
        builtins.sort(String.CASE_INSENSITIVE_ORDER);
        for (String b : builtins) {
            if (seen.add(normalize(b))) {
                out.add(new String[]{b,
                        isBuiltinDisabled(b) ? "已禁用" : "内置"});
            }
        }
        // Merge what meta alone misses: GitHub packs and every
        // dist-info actually in site-packages (dependencies pip
        // installed alongside, packs unpacked by hand, ...).
        JSONObject packMeta = loadPackMeta();
        Iterator<String> packKeys = packMeta.keys();
        while (packKeys.hasNext()) {
            String id = packKeys.next();
            if (seen.add(normalize(id))) {
                out.add(new String[]{id, "库包"});
            }
        }
        File[] dists = prefs.sitePackagesDir().listFiles(
                (d, n) -> n.endsWith(".dist-info"));
        if (dists != null) {
            java.util.Arrays.sort(dists, (a, b) ->
                    a.getName().compareToIgnoreCase(b.getName()));
            for (File dist : dists) {
                String base = dist.getName().substring(
                        0, dist.getName().length() - ".dist-info".length());
                int dash = base.lastIndexOf('-');
                String name = dash > 0 ? base.substring(0, dash) : base;
                String version = dash > 0 ? base.substring(dash + 1) : "";
                if (seen.add(normalize(name))) {
                    out.add(new String[]{name, version});
                }
            }
        }
        return out;
    }

    public File metaFile() {
        return new File(ctx.getFilesDir(), "pip-installed.json");
    }

    // Meta cache keyed by file stamp: listInstalled / install
    // checks re-read and re-parsed pip-installed.json on every
    // call. Callers that mutate the result always saveMeta() it
    // right after (existing pattern), so returning the live
    // cached object stays consistent within the process.
    private static JSONObject metaCache;
    private static long metaCacheStamp = -1L;
    private static String metaCachePath = "";

    public synchronized JSONObject loadMeta() {
        try {
            File f = metaFile();
            long stamp = f.isFile()
                    ? f.lastModified() * 31L + f.length() : -1L;
            if (metaCache != null && stamp == metaCacheStamp
                    && f.getAbsolutePath().equals(metaCachePath)) {
                return metaCache;
            }
            JSONObject parsed = f.isFile()
                    ? new JSONObject(Io.read(f)) : new JSONObject();
            metaCache = parsed;
            metaCacheStamp = stamp;
            metaCachePath = f.getAbsolutePath();
            return parsed;
        } catch (Exception ignored) {}
        return new JSONObject();
    }

    public synchronized void saveMeta(JSONObject meta) {
        try {
            File f = metaFile();
            Io.write(f, meta.toString());
            metaCache = meta;
            metaCacheStamp = f.lastModified() * 31L + f.length();
            metaCachePath = f.getAbsolutePath();
        } catch (Exception ignored) {}
    }

    public static String friendlyError(Exception e) {
        String msg = e.getMessage();
        if (msg == null || msg.isEmpty()) msg = e.getClass().getSimpleName();
        if (msg.contains("Unable to resolve host") || msg.contains("Failed to connect")
                || msg.contains("timeout") || msg.contains("timed out")) {
            return "网络连接失败，检查网络后重试";
        }
        return msg;
    }
}
