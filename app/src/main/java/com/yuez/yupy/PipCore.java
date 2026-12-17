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
            "numpy", "pillow", "matplotlib"));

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
                return "替代：用已预置的 numpy + 标准库 csv/json 处理表格，画图用 matplotlib；"
                        + "或在电脑上把数据预处理成 CSV/JSON 再拷进项目。";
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
                return "替代：XML 用标准库 xml.etree.ElementTree，HTML 解析装纯 Python 的 beautifulsoup4。";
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
                return "替代：哈希/HMAC 用标准库 hashlib、hmac；对称加密需求请改用在线服务或电脑端处理。";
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
                return "替代：它已随 App 预置，可直接 import，不需要安装。";
            default:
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
            return null;
        }
        JSONObject wheel = findPureWheel(json);
        if (wheel == null) return null;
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

    /** Latest version on PyPI (download still follows the source). */
    public String latestVersion(String name) throws Exception {
        return fetchJson(name).getJSONObject("info").optString("version", "");
    }

    public static boolean isNewer(String latest, String current) {
        return latest != null && !latest.isEmpty() && current != null
                && !current.isEmpty() && compareVersion(latest, current) > 0;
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
        if (BUILTIN.contains(key)) {
            if (depth == 0) notes.add(name + " 已随 App 预置，可直接 import");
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
        List<String> files = downloadAndUnzip(resolved.wheelUrl, name, progress);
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
        out.add(new String[]{"requests", "内置"});
        out.add(new String[]{"tqdm", "内置"});
        out.add(new String[]{"colorama", "内置"});
        out.add(new String[]{"numpy", "内置"});
        out.add(new String[]{"pillow", "内置"});
        out.add(new String[]{"matplotlib", "内置"});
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
