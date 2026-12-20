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
    /** Process-wide mutation lock: Pip page, terminal and AI tools
     *  each construct their own PipCore, so instance synchronized
     *  did not stop concurrent installs trampling site-packages
     *  and meta files. Reentrant for recursive dependency installs. */
    private static final java.util.concurrent.locks.ReentrantLock
            MUTATION_LOCK = new java.util.concurrent.locks.ReentrantLock();

    public static final Set<String> BUILTIN = new HashSet<>(Arrays.asList(
            "requests", "urllib3", "certifi", "charset-normalizer", "idna", "tqdm", "colorama",
            "numpy", "pillow", "matplotlib",
            "flask", "markupsafe", "jinja2", "werkzeug", "itsdangerous", "blinker", "click",
            "contourpy", "cycler", "fonttools", "kiwisolver", "packaging",
            "pyparsing", "python-dateutil", "tzdata", "six", "pytz"));

    // Extraction/download budgets: every archive Pip touches
    // (wheel, sdist zip/tar.gz, GitHub pack) is untrusted input.
    // Without caps a zip bomb (or a hostile/broken mirror) fills
    // the disk or OOMs the process before any check runs. Limits
    // are far above real pure-Python packages (largest legit
    // wheels unpack to tens of MB / a few thousand files) and the
    // GitHub packs (<=14MB compressed). Exceeding any cap aborts
    // the whole install; staging + rollback keep the previous
    // install untouched and no half-extracted tree is left behind.
    static final long MAX_DOWNLOAD_BYTES = 256L * 1024 * 1024;
    static final long MAX_EXTRACT_TOTAL_BYTES = 512L * 1024 * 1024;
    static final long MAX_EXTRACT_FILE_BYTES = 256L * 1024 * 1024;
    static final int MAX_EXTRACT_ENTRIES = 60000;
    static final int MAX_ENTRY_PATH_CHARS = 1024;
    static final int MAX_ENTRY_DEPTH = 64;
    /** Metadata (METADATA/PKG-INFO) is parsed in memory; real
     *  files are KBs, so anything past this is not parsed whole. */
    static final long MAX_METADATA_BYTES = 4L * 1024 * 1024;
    /** PyPI JSON / simple-index HTML read into memory. */
    static final long MAX_INDEX_BYTES = 64L * 1024 * 1024;

    /** Running budget for one archive extraction. */
    private static final class ExtractBudget {
        private long total;
        private int entries;

        void onEntry(String name) {
            if (++entries > MAX_EXTRACT_ENTRIES) {
                throw new IllegalStateException("安装包文件数超过上限（"
                        + MAX_EXTRACT_ENTRIES + " 个），已中止，旧版本未受影响");
            }
            if (name == null || name.isEmpty()
                    || name.length() > MAX_ENTRY_PATH_CHARS) {
                throw new IllegalStateException("安装包包含非法路径，已中止");
            }
            int depth = 1;
            for (int i = 0; i < name.length(); i++) {
                if (name.charAt(i) == '/' || name.charAt(i) == '\\') depth++;
            }
            if (depth > MAX_ENTRY_DEPTH) {
                throw new IllegalStateException("安装包目录层级过深，已中止");
            }
        }

        /** Account n extracted bytes; fileTotal is this file so far. */
        void onBytes(long n, long fileTotal) {
            if (n < 0 || fileTotal < 0) {
                throw new IllegalStateException(
                        "安装包大小字段非法，已中止");
            }
            if (fileTotal > MAX_EXTRACT_FILE_BYTES) {
                throw new IllegalStateException("安装包内单个文件超过上限（"
                        + (MAX_EXTRACT_FILE_BYTES / 1024 / 1024)
                        + "MB），已中止，旧版本未受影响");
            }
            total += n;
            if (total > MAX_EXTRACT_TOTAL_BYTES) {
                throw new IllegalStateException("安装包解压总量超过上限（"
                        + (MAX_EXTRACT_TOTAL_BYTES / 1024 / 1024)
                        + "MB），已中止，旧版本未受影响");
            }
        }
    }

    /** InputStream that fails once more than limit bytes are read,
     *  so an endless/oversize download is cut while streaming,
     *  not after it has been buffered whole. */
    private static final class LimitedInputStream
            extends java.io.FilterInputStream {
        private final long limit;
        private long read;

        LimitedInputStream(InputStream in, long limit) {
            super(in);
            this.limit = limit;
        }

        @Override public int read(byte[] b, int off, int len)
                throws java.io.IOException {
            int n = super.read(b, off, len);
            if (n > 0) {
                read += n;
                if (read > limit) {
                    throw new java.io.IOException("下载大小超过上限（"
                            + (limit / 1024 / 1024) + "MB），已中止");
                }
            }
            return n;
        }

        long readCount() { return read; }

        @Override public int read() throws java.io.IOException {
            int v = super.read();
            if (v >= 0 && ++read > limit) {
                throw new java.io.IOException("下载大小超过上限（"
                        + (limit / 1024 / 1024) + "MB），已中止");
            }
            return v;
        }
    }

    private static byte[] readAllLimited(InputStream in, long limit)
            throws Exception {
        return Io.readAll(new LimitedInputStream(in, limit));
    }

    /** Drain a skipped zip entry (directory/manifest) through the
     *  budget: getNextEntry would inflate-discard it uncounted,
     *  letting a bomb burn CPU past the extraction cap. */
    private static void drainEntry(ZipInputStream zip,
                                   ExtractBudget budget)
            throws Exception {
        byte[] buf = new byte[8192];
        long fileTotal = 0;
        int n;
        while ((n = zip.read(buf)) != -1) {
            fileTotal += n;
            budget.onBytes(n, fileTotal);
        }
    }

    // Render-scoped stat snapshot: a Pip render asks per row
    // (packProvides / isPackInstalled / isUserInstalled /
    // canPipUpgrade / isBuiltinDisabled), and each ask used to
    // re-stat the same meta file (isFile + lastModified + length)
    // just to validate the stamp cache. Inside a snapshot the
    // first ask stats+parses once and later asks reuse the
    // cache; outside a snapshot every ask revalidates as before,
    // so click handlers and background work see fresh state.
    // ThreadLocal: a render on the UI thread never leaks its
    // snapshot into install/check threads. Depth-counted so
    // listInstalled can nest inside a render snapshot.
    private static final class StatSnapshot {
        int depth;
        // Meta files already stamp-validated in this snapshot:
        // the first ask per file still stats (freshness is
        // unchanged), later asks in the same render reuse it.
        final Set<String> validated = new HashSet<>();
    }

    private static final ThreadLocal<StatSnapshot> statSnapshot =
            new ThreadLocal<StatSnapshot>() {
                @Override protected StatSnapshot initialValue() {
                    return new StatSnapshot();
                }
            };

    public static void beginStatSnapshot() {
        StatSnapshot snap = statSnapshot.get();
        if (snap.depth == 0) snap.validated.clear();
        snap.depth++;
    }

    public static void endStatSnapshot() {
        StatSnapshot snap = statSnapshot.get();
        if (snap.depth > 0) snap.depth--;
        if (snap.depth == 0) snap.validated.clear();
    }

    private static boolean statValidated(String path) {
        StatSnapshot snap = statSnapshot.get();
        return snap.depth > 0 && snap.validated.contains(path);
    }

    private static void markStatValidated(String path) {
        StatSnapshot snap = statSnapshot.get();
        if (snap.depth > 0) snap.validated.add(path);
    }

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
        if (disabledCache != null
                && f.getAbsolutePath().equals(disabledPath)
                && statValidated(disabledPath)) {
            return new HashSet<>(disabledCache);
        }
        long stamp = f.isFile() ? f.lastModified() * 31L + f.length() : -1L;
        if (disabledCache != null && stamp == disabledStamp
                && f.getAbsolutePath().equals(disabledPath)) {
            markStatValidated(disabledPath);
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
        markStatValidated(disabledPath);
        return out;
    }

    public synchronized boolean isBuiltinDisabled(String name) {
        // Snapshot fast path: no file stat, no defensive copy of
        // the whole set per row.
        if (disabledCache != null
                && new File(ctx.getFilesDir(), "disabled-builtins.json")
                        .getAbsolutePath().equals(disabledPath)
                && statValidated(disabledPath)) {
            return disabledCache.contains(normalize(name));
        }
        return disabledBuiltins().contains(normalize(name));
    }

    public synchronized void setBuiltinDisabled(String name, boolean disabled) {
        java.util.Set<String> set = disabledBuiltins();
        if (disabled) set.add(normalize(name));
        else set.remove(normalize(name));
        try {
            File f = new File(ctx.getFilesDir(), "disabled-builtins.json");
            Io.write(f, new JSONArray(set).toString());
            // Keep the stamp cache in step with our own write
            // (saveMeta/savePackMeta already do), so a render
            // snapshot right after toggling cannot resurrect the
            // pre-write set.
            disabledCache = new HashSet<>(set);
            disabledStamp = f.lastModified() * 31L + f.length();
            disabledPath = f.getAbsolutePath();
            markStatValidated(disabledPath);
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
        // Expected sha256/size from the index (PyPI digests or the
        // simple-index #sha256= fragment). Verified against the
        // downloaded bytes before anything is committed; a mirror
        // hash only proves the transfer was not truncated/corrupt
        // (hash and file share a source), the official digests
        // additionally pin the exact release file.
        String sha256 = "";
        long size = -1;
    }

    private static void fillHash(Resolved r, JSONObject u) {
        if (u == null) return;
        JSONObject digests = u.optJSONObject("digests");
        if (digests != null) {
            r.sha256 = digests.optString("sha256", "");
        }
        r.size = u.optLong("size", -1);
    }

    private static String hexDigest(java.security.MessageDigest md) {
        StringBuilder sb = new StringBuilder();
        for (byte b : md.digest()) {
            sb.append(String.format(Locale.US, "%02x", b));
        }
        return sb.toString();
    }

    /** Final integrity gate before commit: exact size (index size
     *  or Content-Length) and sha256 when the index gave one. A
     *  truncated stream that still contained METADATA used to be
     *  committed as a complete package. */
    private static void verifyDownload(String name, Resolved r,
            long downloaded, long contentLength,
            java.security.MessageDigest md) {
        long expected = r != null && r.size > 0 ? r.size
                : contentLength;
        if (expected > 0 && downloaded != expected) {
            throw new IllegalStateException(name
                    + " 下载不完整（" + downloaded + "/" + expected
                    + " 字节），已中止，旧版本未受影响");
        }
        if (r != null && r.sha256 != null
                && r.sha256.matches("[0-9a-fA-F]{64}")
                && !hexDigest(md).equalsIgnoreCase(r.sha256)) {
            throw new IllegalStateException(name
                    + " 校验失败（sha256 不一致），已丢弃，请重试");
        }
    }

    private static void drainToEof(InputStream in) throws Exception {
        byte[] buf = new byte[8192];
        while (in.read(buf) != -1) {
            // digest/counting wrappers below see every byte
        }
    }

    static int[] pyVer() {
        String[] p = BuildConfig.PY_VERSION.split("\\.");
        return new int[]{Integer.parseInt(p[0]),
                p.length > 1 ? Integer.parseInt(p[1]) : 0};
    }

    /** PEP 440 requires_python subset: comma clauses with
     *  >=,<=,>,<,==,!=,~= and .* suffixes. Unknown spec = allow
     *  (fewer restrictions; install still validates the wheel). */
    static boolean requiresPythonOk(String spec) {
        if (spec == null || spec.trim().isEmpty()
                || "null".equals(spec.trim())) return true;
        int[] cur = pyVer();
        for (String clause : spec.split(",")) {
            Matcher m = Pattern.compile(
                    "^\\s*(>=|<=|==|!=|~=|>|<)\\s*([0-9]+(?:\\.[0-9]+)*)(\\.\\*)?\\s*$")
                    .matcher(clause);
            if (!m.matches()) continue;
            String[] vp = m.group(2).split("\\.");
            int maj = Integer.parseInt(vp[0]);
            int min = vp.length > 1 ? Integer.parseInt(vp[1]) : 0;
            int cmp = cur[0] != maj ? Integer.compare(cur[0], maj)
                    : Integer.compare(cur[1], min);
            boolean ok;
            switch (m.group(1)) {
                case ">=": ok = cmp >= 0; break;
                case "<=": ok = cmp <= 0; break;
                case ">": ok = cmp > 0
                        || (vp.length < 2 && cur[0] == maj); break;
                case "<": ok = cmp < 0; break;
                case "==": ok = m.group(3) != null
                        ? (cur[0] == maj && (vp.length < 2 || cur[1] == min))
                        : cmp == 0; break;
                case "!=": ok = !(cur[0] == maj
                        && (vp.length < 2 || cur[1] == min)); break;
                case "~=": ok = cmp >= 0 && cur[0] == maj; break;
                default: ok = true;
            }
            if (!ok) return false;
        }
        return true;
    }

    /** Wheel filename python/abi/platform tags vs this runtime:
     *  py3/py310/cp312 style, compressed tags py2.py3, abi none,
     *  platform any. A py313 wheel must not install on 3.12. */
    static boolean wheelTagOk(String filename) {
        if (filename == null || !filename.endsWith(".whl")) return false;
        String stem = filename.substring(0, filename.length() - 4);
        String[] parts = stem.split("-");
        if (parts.length < 5) return false;
        String pyTag = parts[parts.length - 3];
        String abiTag = parts[parts.length - 2];
        String platTag = parts[parts.length - 1];
        if (!"none".equals(abiTag) || !"any".equals(platTag)) return false;
        int[] cur = pyVer();
        for (String tag : pyTag.split("\\.")) {
            Matcher m = Pattern.compile("^(py|cp|pp|ip)([0-9])([0-9]*)$")
                    .matcher(tag);
            if (!m.matches()) continue;
            // PyPy/IronPython wheels do not run on CPython.
            if ("pp".equals(m.group(1)) || "ip".equals(m.group(1))) {
                continue;
            }
            int maj = Integer.parseInt(m.group(2));
            if (maj != cur[0]) continue;
            if (m.group(3).isEmpty()) return true;
            int min = Integer.parseInt(m.group(3));
            if ("cp".equals(m.group(1))) {
                // abi=none + platform=any already enforced above:
                // pure-Python wheel, older cp tag still runs.
                if (min <= cur[1]) return true;
            } else if (min <= cur[1]) {
                return true;
            }
        }
        return false;
    }

    private Resolved resolve(String name, String version) throws Exception {
        return resolve(name, version, "");
    }

    private Resolved resolve(String name, String version, String spec)
            throws Exception {
        return useMirror() ? resolveMirror(name, version, spec)
                : resolveOfficial(name, version, spec);
    }

    /** PEP 440 version spec subset: comma clauses with
     *  >=,<=,>,<,==,!=,~=,=== and .* prefix matching. Unknown
     *  clause = allow (fewer restrictions). */
    static boolean versionSatisfies(String version, String spec) {
        if (spec == null || spec.trim().isEmpty()) return true;
        if (version == null || version.trim().isEmpty()) return false;
        String v = version.trim();
        for (String raw : spec.split(",")) {
            String clause = raw.trim();
            if (clause.isEmpty()) continue;
            Matcher m = Pattern.compile(
                    "^(===|==|!=|>=|<=|~=|>|<)\\s*([^\\s;]+)$")
                    .matcher(clause);
            if (!m.matches()) continue;
            String op = m.group(1);
            String want = m.group(2);
            boolean prefix = want.endsWith(".*");
            if (prefix) want = want.substring(0, want.length() - 2);
            int cmp = compareVersion(v, want);
            boolean ok;
            switch (op) {
                case "===": ok = v.equals(want); break;
                case "==": ok = prefix
                        ? (v.equals(want) || v.startsWith(want + "."))
                        : cmp == 0; break;
                case "!=": ok = prefix
                        ? !(v.equals(want) || v.startsWith(want + "."))
                        : cmp != 0; break;
                case ">=": ok = cmp >= 0; break;
                case "<=": ok = cmp <= 0; break;
                case ">": ok = cmp > 0; break;
                case "<": ok = cmp < 0; break;
                case "~=": {
                    // ~=2.2 -> >=2.2, ==2.* ; ~=2.2.1 -> >=2.2.1, ==2.2.*
                    int dot = want.lastIndexOf('.');
                    String pre = dot > 0 ? want.substring(0, dot) : want;
                    ok = cmp >= 0 && (v.equals(pre)
                            || v.startsWith(pre + "."));
                    break;
                }
                default: ok = true;
            }
            if (!ok) return false;
        }
        return true;
    }

    /** One Requires-Dist entry, parsed. */
    static final class Dep {
        String name = "";
        String spec = "";
        String marker = "";
        String directUrl = "";
        final java.util.Set<String> extras = new HashSet<>();
    }

    static Dep parseDep(String dep) {
        Dep d = new Dep();
        if (dep == null) return d;
        String s = dep.trim();
        int semi = s.indexOf(';');
        if (semi >= 0) {
            d.marker = s.substring(semi + 1).trim();
            s = s.substring(0, semi).trim();
        }
        Matcher m = Pattern.compile(
                "^([A-Za-z0-9_.-]+)\\s*(?:\\[([^\\]]*)\\])?\\s*(.*)$")
                .matcher(s);
        if (!m.matches()) return d;
        d.name = m.group(1);
        if (m.group(2) != null) {
            for (String e : m.group(2).split(",")) {
                String x = e.trim().toLowerCase(Locale.US);
                if (!x.isEmpty()) d.extras.add(x);
            }
        }
        String rest = m.group(3) == null ? "" : m.group(3).trim();
        if (rest.startsWith("(") && rest.endsWith(")")) {
            rest = rest.substring(1, rest.length() - 1).trim();
        }
        if (rest.startsWith("@")) {
            d.directUrl = rest.substring(1).trim();
            d.spec = "";
        } else {
            d.spec = rest;
        }
        return d;
    }

    /** Environment marker evaluation for this runtime
     *  (Android/Linux, CPython 3.11/3.12). Supports and/or,
     *  parentheses, ==/!=/</<=/>/>=/in/not in. Unknown
     *  variables allow the dep (fewer restrictions). */
    static boolean markerApplies(String marker,
                                 java.util.Set<String> extras) {
        if (marker == null || marker.trim().isEmpty()) return true;
        try {
            int[] pos = {0};
            boolean v = markerOr(marker, pos, extras);
            return v;
        } catch (Exception e) {
            return true;
        }
    }

    private static void markerWs(String s, int[] pos) {
        while (pos[0] < s.length()
                && Character.isWhitespace(s.charAt(pos[0]))) pos[0]++;
    }

    private static boolean markerWord(String s, int[] pos, String w) {
        markerWs(s, pos);
        if (s.startsWith(w, pos[0])) {
            int end = pos[0] + w.length();
            if (end >= s.length()
                    || !Character.isLetterOrDigit(s.charAt(end))) {
                pos[0] = end;
                return true;
            }
        }
        return false;
    }

    private static boolean markerOr(String s, int[] pos,
                                    java.util.Set<String> extras) {
        boolean v = markerAnd(s, pos, extras);
        while (markerWord(s, pos, "or")) {
            boolean r = markerAnd(s, pos, extras);
            v = v || r;
        }
        return v;
    }

    private static boolean markerAnd(String s, int[] pos,
                                     java.util.Set<String> extras) {
        boolean v = markerAtom(s, pos, extras);
        while (markerWord(s, pos, "and")) {
            boolean r = markerAtom(s, pos, extras);
            v = v && r;
        }
        return v;
    }

    private static String markerValue(String var,
                                      java.util.Set<String> extras) {
        int[] py = pyVer();
        switch (var) {
            case "python_version": return py[0] + "." + py[1];
            case "python_full_version": return BuildConfig.PY_VERSION;
            case "sys_platform": return "linux";
            case "platform_system": return "Linux";
            case "os_name": return "posix";
            case "platform_machine":
                return BuildConfig.APP_ABI.contains("arm64")
                        ? "aarch64" : "armv7l";
            case "implementation_name": return "cpython";
            case "platform_python_implementation": return "CPython";
            case "extra": return null; // handled specially
            default: return null;
        }
    }

    private static boolean markerAtom(String s, int[] pos,
                                      java.util.Set<String> extras) {
        markerWs(s, pos);
        if (pos[0] < s.length() && s.charAt(pos[0]) == '(') {
            pos[0]++;
            boolean v = markerOr(s, pos, extras);
            markerWs(s, pos);
            if (pos[0] < s.length() && s.charAt(pos[0]) == ')') pos[0]++;
            return v;
        }
        Matcher m = Pattern.compile(
                "^([A-Za-z_][A-Za-z0-9_]*)\\s*"
                        + "(===|==|!=|>=|<=|>|<|not\\s+in|in)\\s*"
                        + "['\"]([^'\"]*)['\"]")
                .matcher(s.substring(pos[0]));
        if (!m.find()) {
            // Unparseable atom: skip it, allow the dep.
            pos[0] = s.length();
            return true;
        }
        pos[0] += m.end();
        String var = m.group(1);
        String op = m.group(2).replaceAll("\\s+", " ");
        String want = m.group(3);
        if ("extra".equals(var)) {
            boolean has = extras != null && extras.contains(
                    want.trim().toLowerCase(Locale.US));
            if ("==".equals(op) || "in".equals(op)) return has;
            if ("!=".equals(op) || "not in".equals(op)) return !has;
            return true;
        }
        String have = markerValue(var, extras);
        if (have == null) return true;
        boolean versionVar = var.startsWith("python_");
        int cmp = versionVar ? compareVersion(have, want)
                : have.compareTo(want);
        switch (op) {
            case "==": case "===": return have.equals(want)
                    || (versionVar && cmp == 0);
            case "!=": return !have.equals(want)
                    && !(versionVar && cmp == 0);
            case ">=": return cmp >= 0;
            case "<=": return cmp <= 0;
            case ">": return cmp > 0;
            case "<": return cmp < 0;
            case "in": return want.contains(have);
            case "not in": return !want.contains(have);
            default: return true;
        }
    }

    private Resolved resolveOfficial(String name, String version,
                                     String spec) throws Exception {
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
                        && wheelTagOk(u.optString("filename", ""))
                        && requiresPythonOk(u.optString("requires_python", ""))) {
                    Resolved r = new Resolved();
                    r.version = want;
                    r.wheelUrl = u.getString("url");
                    fillHash(r, u);
                    r.depsFromMetadata = true;
                    return r;
                }
            }
            for (int i = 0; i < rel.length(); i++) {
                JSONObject u = rel.optJSONObject(i);
                if (u == null || u.optBoolean("yanked")) continue;
                if ("sdist".equals(u.optString("packagetype"))
                        && requiresPythonOk(u.optString("requires_python", ""))) {
                    Resolved r = new Resolved();
                    r.version = want;
                    r.wheelUrl = u.getString("url");
                    fillHash(r, u);
                    r.sdist = true;
                    r.depsFromMetadata = true;
                    return r;
                }
            }
            return null;
        }
        JSONObject wheel = findPureWheel(json);
        boolean specOk = versionSatisfies(
                info.optString("version", ""), spec);
        if (wheel == null || !specOk) {
            // Pure-Python sdist-only packages are installable by
            // extracting the source tree; only native extensions
            // are truly unsupported.
            JSONArray urls = json.optJSONArray("urls");
            if (urls != null && specOk) {
                for (int i = 0; i < urls.length(); i++) {
                    JSONObject u = urls.optJSONObject(i);
                    if (u != null && !u.optBoolean("yanked")
                            && "sdist".equals(u.optString("packagetype"))
                            && requiresPythonOk(u.optString("requires_python",
                                    info.optString("requires_python", "")))) {
                        Resolved r = new Resolved();
                        r.version = info.optString("version", "");
                        r.wheelUrl = u.getString("url");
                    fillHash(r, u);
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
            // Latest needs a newer Python (or only ships py3xx
            // wheels for it): fall back to the newest release
            // this runtime can actually run instead of failing.
            JSONObject releases = json.optJSONObject("releases");
            if (releases != null) {
                List<String> vers = new ArrayList<>();
                Iterator<String> keys = releases.keys();
                while (keys.hasNext()) vers.add(keys.next());
                vers.sort((a, b) -> compareVersion(b, a));
                int scanned = 0;
                for (String ver : vers) {
                    if (ver.matches(".*(a|b|rc|dev)\\d.*")) continue;
                    if (!versionSatisfies(ver, spec)) continue;
                    if (++scanned > 300) break;
                    JSONArray rel = releases.optJSONArray(ver);
                    if (rel == null) continue;
                    for (int i = 0; i < rel.length(); i++) {
                        JSONObject u = rel.optJSONObject(i);
                        if (u == null || u.optBoolean("yanked")) continue;
                        boolean wheelOk = "bdist_wheel".equals(
                                u.optString("packagetype"))
                                && wheelTagOk(u.optString("filename", ""));
                        boolean sdistOk = "sdist".equals(
                                u.optString("packagetype"));
                        if ((wheelOk || sdistOk) && requiresPythonOk(
                                u.optString("requires_python", ""))) {
                            Resolved r = new Resolved();
                            r.version = ver;
                            r.wheelUrl = u.getString("url");
                    fillHash(r, u);
                            r.sdist = sdistOk && !wheelOk;
                            r.depsFromMetadata = true;
                            return r;
                        }
                    }
                }
            }
            return null;
        }
        Resolved r = new Resolved();
        r.version = info.optString("version", "");
        r.wheelUrl = wheel.getString("url");
        fillHash(r, wheel);
        JSONArray deps = info.optJSONArray("requires_dist");
        if (deps != null) {
            for (int i = 0; i < deps.length(); i++) r.deps.add(deps.optString(i, ""));
        }
        return r;
    }

    /** Tsinghua simple index: parse wheel links, pick newest pure wheel. */
    private Resolved resolveMirror(String name, String version,
                                   String spec) throws Exception {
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
            html = new String(readAllLimited(in, MAX_INDEX_BYTES),
                    StandardCharsets.UTF_8);
        } finally {
            conn.disconnect();
        }
        String wantVersion = version == null ? "" : version.trim();
        Matcher m = Pattern.compile(
                "<a\\s[^>]*href=\"([^\"]+\\.whl)"
                        + "(?:#sha256=([0-9a-fA-F]{64}))?\"[^>]*>")
                .matcher(html);
        String bestUrl = null;
        String bestVersion = null;
        String bestHash = "";
        while (m.find()) {
            String href = m.group(1);
            String filename = href.substring(href.lastIndexOf('/') + 1);
            if (!wheelTagOk(filename)) continue;
            if (m.group(0).contains("data-yanked")) continue;
            Matcher rp = Pattern.compile(
                    "data-requires-python=\"([^\"]*)\"").matcher(m.group(0));
            if (rp.find() && !requiresPythonOk(rp.group(1)
                    .replace("&gt;", ">").replace("&lt;", "<")
                    .replace("&amp;", "&"))) continue;
            String[] parts = filename.split("-");
            if (parts.length < 2) continue;
            String ver = parts[1];
            if (!wantVersion.isEmpty() && !wantVersion.equals(ver)) continue;
            if (!versionSatisfies(ver, spec)) continue;
            // Skip pre-releases when a stable wheel exists.
            boolean pre = ver.matches(".*(a|b|rc|dev)\\d.*");
            boolean bestPre = bestVersion != null
                    && bestVersion.matches(".*(a|b|rc|dev)\\d.*");
            if (bestVersion == null || (bestPre && !pre)
                    || (pre == bestPre && compareVersion(ver, bestVersion) > 0)) {
                bestVersion = ver;
                bestHash = m.group(2) == null ? "" : m.group(2);
                try {
                    bestUrl = new URL(new URL(url), href).toString();
                } catch (Exception e) {
                    bestUrl = href;
                }
            }
        }
        if (bestUrl == null) {
            Matcher sm = Pattern.compile(
                    "<a\\s[^>]*href=\"([^\"]+\\.(?:tar\\.gz|zip))"
                            + "(?:#sha256=([0-9a-fA-F]{64}))?\"[^>]*>")
                    .matcher(html);
            String sdistUrl = null;
            String sdistVersion = null;
            String sdistHash = "";
            while (sm.find()) {
                if (sm.group(0).contains("data-yanked")) continue;
                Matcher rp = Pattern.compile(
                        "data-requires-python=\"([^\"]*)\"").matcher(sm.group(0));
                if (rp.find() && !requiresPythonOk(rp.group(1)
                        .replace("&gt;", ">").replace("&lt;", "<")
                        .replace("&amp;", "&"))) continue;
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
                if (!versionSatisfies(ver, spec)) continue;
                if (sdistVersion == null
                        || compareVersion(ver, sdistVersion) > 0) {
                    sdistVersion = ver;
                    sdistHash = sm.group(2) == null ? "" : sm.group(2);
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
                r.sha256 = sdistHash;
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
        r.sha256 = bestHash;
        r.depsFromMetadata = true;
        return r;
    }

    /** PEP 440 ordering subset: epoch, release segments,
     *  pre (dev<a<b<rc<final), post, dev. 1.0rc1 < 1.0 < 1.0.post1,
     *  1!2.0 > 2.0. Local +segment ignored for ordering. */
    static int compareVersion(String a, String b) {
        return compareVersionKey(versionKey(a), versionKey(b));
    }

    private static final class VKey {
        long epoch; long[] rel; int preRank; long preNum;
        long post; long dev; // dev = Long.MAX_VALUE when absent
    }

    private static VKey versionKey(String v) {
        VKey k = new VKey();
        k.post = -1; k.dev = Long.MAX_VALUE; k.preRank = 4; k.preNum = 0;
        String s = v == null ? "" : v.trim().toLowerCase(Locale.US);
        int plus = s.indexOf('+');
        if (plus >= 0) s = s.substring(0, plus);
        int bang = s.indexOf('!');
        if (bang > 0) {
            try { k.epoch = Long.parseLong(s.substring(0, bang)); }
            catch (Exception ignored) { }
            s = s.substring(bang + 1);
        }
        Matcher devM = Pattern.compile("[._-]?dev(\\d*)$").matcher(s);
        if (devM.find()) {
            k.dev = devM.group(1).isEmpty() ? 0
                    : Long.parseLong(devM.group(1));
            s = s.substring(0, devM.start());
            if (k.preRank == 4) k.preRank = 0;
        }
        Matcher postM = Pattern.compile("[._-]?(?:post|r)(\\d+)$").matcher(s);
        if (postM.find()) {
            k.post = Long.parseLong(postM.group(1));
            s = s.substring(0, postM.start());
        }
        Matcher preM = Pattern.compile(
                "[._-]?(alpha|beta|preview|pre|rc|a|b|c)(\\d*)$").matcher(s);
        if (preM.find()) {
            String tag = preM.group(1);
            k.preRank = (tag.equals("a") || tag.equals("alpha")) ? 1
                    : (tag.equals("b") || tag.equals("beta")) ? 2 : 3;
            k.preNum = preM.group(2).isEmpty() ? 0
                    : Long.parseLong(preM.group(2));
            s = s.substring(0, preM.start());
        }
        String[] parts = s.split("[^0-9]+");
        java.util.List<Long> rel = new ArrayList<>();
        for (String part : parts) {
            if (!part.isEmpty()) {
                try { rel.add(Long.parseLong(part)); }
                catch (Exception ignored) { rel.add(0L); }
            }
        }
        k.rel = new long[Math.max(1, rel.size())];
        for (int i = 0; i < rel.size(); i++) k.rel[i] = rel.get(i);
        return k;
    }

    private static int compareVersionKey(VKey a, VKey b) {
        if (a.epoch != b.epoch) return Long.compare(a.epoch, b.epoch);
        int n = Math.max(a.rel.length, b.rel.length);
        for (int i = 0; i < n; i++) {
            long va = i < a.rel.length ? a.rel[i] : 0;
            long vb = i < b.rel.length ? b.rel[i] : 0;
            if (va != vb) return Long.compare(va, vb);
        }
        if (a.preRank != b.preRank) return Integer.compare(a.preRank, b.preRank);
        if (a.preNum != b.preNum) return Long.compare(a.preNum, b.preNum);
        if (a.post != b.post) return Long.compare(a.post, b.post);
        return Long.compare(a.dev, b.dev);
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
                return new JSONObject(new String(
                        readAllLimited(in, MAX_INDEX_BYTES),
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
            return new JSONObject(new String(
                    readAllLimited(in, MAX_INDEX_BYTES),
                    StandardCharsets.UTF_8));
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
                    && wheelTagOk(filename)
                    && requiresPythonOk(u.optString("requires_python", ""))) {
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
            html = new String(readAllLimited(in, MAX_INDEX_BYTES),
                    StandardCharsets.UTF_8);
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

    private volatile boolean forceUpgrade;

    /** pip install --upgrade: bypass the already-installed shortcut. */
    public List<String> installUpgrade(String name, Progress progress)
            throws Exception {
        forceUpgrade = true;
        try {
            return install(name, null, progress);
        } finally {
            forceUpgrade = false;
        }
    }

    /** version null/empty installs the latest pure wheel from the source. */
    public List<String> install(String name, String version, Progress progress)
            throws Exception {
        MUTATION_LOCK.lock();
        try {
            List<String> notes = new ArrayList<>();
            Dep top = parseDep(name == null ? "" : name);
            if (!top.directUrl.isEmpty()) {
                throw new Exception("暂不支持直接引用 " + top.name
                        + " @ " + top.directUrl
                        + "，请改用包名+版本约束从当前源安装");
            }
            // requirements.txt lines carry markers too: a win32-only
            // line must skip here, not install (deps already did).
            if (!markerApplies(top.marker, top.extras)) {
                notes.add((top.name.isEmpty() ? name : top.name)
                        + " 不适用于当前环境（" + top.marker + "），已跳过");
                return notes;
            }
            String topName = top.name.isEmpty() ? name : top.name;
            installRecursive(topName, version, top.spec, top.extras,
                    0, new HashSet<>(), notes, progress);
            return notes;
        } finally {
            MUTATION_LOCK.unlock();
        }
    }

    private boolean installRecursive(String name, String version,
            String spec, java.util.Set<String> extras, int depth,
            Set<String> visiting, List<String> notes,
            Progress progress) throws Exception {
        String key0 = normalize(name);
        if (!visiting.add(key0)) return true; // cycle: already installing
        try {
            return installRecursiveInner(name, version, spec, extras,
                    depth, visiting, notes, progress);
        } finally {
            // Stack semantics: a diamond dependency reached again
            // via another branch is checked against what is now
            // installed, not silently skipped forever.
            visiting.remove(key0);
        }
    }

    private boolean installRecursiveInner(String name, String version,
            String spec, java.util.Set<String> extras, int depth,
            Set<String> visiting, List<String> notes,
            Progress progress) throws Exception {
        String key = normalize(name);
        boolean hasExtras = extras != null && !extras.isEmpty();
        if (BUILTIN.contains(key) && !isBuiltinDisabled(key)
                && !hasExtras) {
            String have = installedVersion(name);
            String wantB = version != null ? version.trim() : "";
            if ((!wantB.isEmpty() && !wantB.equals(have))
                    || !versionSatisfies(have, spec)) {
                throw new IllegalStateException(name + " " + have
                        + " 已随 App 预置，不满足要求的 "
                        + (!wantB.isEmpty() ? wantB : spec)
                        + "，不能假报已满足");
            }
            if (depth == 0) notes.add(name + " 已随 App 预置，可直接 import");
            return true;
        }
        if (BUILTIN.contains(key) && hasExtras) {
            // Builtin short-circuit used to swallow extras:
            // requests[socks] reported success but PySocks never
            // downloaded. Fall through to a real install, which
            // records the extras and pulls their dependencies.
            notes.add(name + " 已预置，继续安装 extras 依赖");
        }
        if (packProvides(name)) {
            String want0 = depth == 0 && version != null ? version.trim() : "";
            if ((!want0.isEmpty() && !want0.equals(installedVersion(name)))
                    || !versionSatisfies(installedVersion(name), spec)) {
                throw new IllegalStateException(name + " " + installedVersion(name)
                        + " 是 GitHub 库包带入的原生依赖，不能单独升级到 "
                        + want0 + "，随库包更新");
            }
            if (depth == 0) notes.add(name + " 已通过 GitHub 库包安装，可直接 import");
            return true;
        }
        String want = version != null ? version.trim() : "";
        JSONObject existing = loadMeta().optJSONObject(key);
        if (existing != null && !(forceUpgrade && depth == 0)
                && (want.isEmpty()
                || want.equals(existing.optString("version", "")))
                && versionSatisfies(
                        existing.optString("version", ""), spec)
                && existing.optBoolean("complete", true)
                && extrasRecorded(existing, extras)
                && metaFilesIntact(existing)) {
            if (depth == 0) notes.add(name + " 已安装");
            return true;
        }
        if (existing != null
                && !existing.optBoolean("complete", true)) {
            notes.add(name + " 上次依赖没装全，重新安装");
        } else if (existing != null && !extrasRecorded(existing, extras)) {
            notes.add(name + " 已安装，继续补装 extras 依赖");
        }
        if (existing != null && !metaFilesIntact(existing)) {
            notes.add(name + " 记录在但文件不完整，重新安装");
        }
        if (progress != null) progress.onProgress("正在从" + sourceName() + "查询 " + name + " …");
        Resolved resolved;
        try {
            resolved = resolve(name, want, spec);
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
            return false;
        }
        String resolvedVersion = resolved.version;
        if (progress != null) progress.onProgress("正在下载 " + name + " " + resolvedVersion + " …");
        List<String> files = resolved.sdist
                ? downloadAndExtractSdist(resolved, name,
                        resolvedVersion, progress)
                : downloadAndUnzip(resolved, name, progress);
        if (existing != null) {
            // Version switch: drop files the new version no longer
            // ships, unless another package/pack references them.
            JSONArray oldFiles = existing.optJSONArray("files");
            Set<String> keep = new HashSet<>(files);
            keep.addAll(sharedFiles(key, null));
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
        java.util.Set<String> recordedExtras = new java.util.HashSet<>();
        if (existing != null) {
            JSONArray prev = existing.optJSONArray("extras");
            if (prev != null) {
                for (int i = 0; i < prev.length(); i++) {
                    recordedExtras.add(prev.optString(i, ""));
                }
            }
        }
        if (extras != null) recordedExtras.addAll(extras);
        entry.put("extras", new JSONArray(recordedExtras));
        entry.put("complete", false);
        meta.put(key, entry);
        saveMeta(meta);
        notes.add("已安装 " + name + " " + resolvedVersion);
        boolean depFailed = false;
        if (depth < 12) {
            List<String> deps = resolved.deps;
            if (resolved.depsFromMetadata) deps = readMetadataDeps(files);
            if (deps != null) {
                for (String depText : deps) {
                    Dep dep = parseDep(depText);
                    if (dep.name.isEmpty()) continue;
                    if (!dep.directUrl.isEmpty()) {
                        depFailed = true;
                        notes.add("依赖 " + dep.name
                                + " 是直接引用，暂不支持自动安装");
                        continue;
                    }
                    if (!markerApplies(dep.marker, extras)) continue;
                    try {
                        if (!installRecursive(dep.name, null, dep.spec,
                                dep.extras, depth + 1, visiting,
                                notes, progress)) {
                            depFailed = true;
                        }
                    } catch (Exception e) {
                        depFailed = true;
                        notes.add("依赖 " + dep.name + " 安装失败："
                                + friendlyError(e));
                    }
                }
            }
        } else {
            depFailed = true;
            notes.add(name + " 依赖层级过深，更深的依赖未自动安装");
        }
        // Keep the entry with complete=false on failure: deleting
        // it left files+dist-info behind as a ghost package that
        // listed as installed but could not be uninstalled, and
        // the parent still claimed success. Retry re-resolves.
        JSONObject meta2 = loadMeta();
        JSONObject entry2 = meta2.optJSONObject(key);
        if (entry2 != null) {
            entry2.put("complete", !depFailed);
            saveMeta(meta2);
        }
        if (depFailed) {
            notes.add(name + " 本体已下载但依赖没装全，再装一次会重试依赖");
        }
        return !depFailed;
    }

    private boolean extrasRecorded(JSONObject entry,
            java.util.Set<String> extras) {
        if (extras == null || extras.isEmpty()) return true;
        JSONArray recorded = entry.optJSONArray("extras");
        java.util.Set<String> have = new java.util.HashSet<>();
        if (recorded != null) {
            for (int i = 0; i < recorded.length(); i++) {
                have.add(recorded.optString(i, ""));
            }
        }
        return have.containsAll(extras);
    }

    /** Requires-Dist lines from the installed wheel's METADATA (mirror path). */
    private List<String> readMetadataDeps(List<String> files) {
        List<String> deps = new ArrayList<>();
        for (String f : files) {
            if (f.endsWith(".dist-info/METADATA")) {
                // Stream with a cap: a wheel may legally carry a
                // huge METADATA (single-file budget is 256MB) and
                // reading it whole would OOM after a good install.
                // Requires-Dist lives in the header block, so
                // stopping at the cap loses nothing real.
                try (java.io.BufferedReader reader =
                             new java.io.BufferedReader(
                                     new java.io.InputStreamReader(
                                             new LimitedInputStream(
                                                     new java.io.FileInputStream(
                                                             new File(prefs.sitePackagesDir(), f)),
                                                     MAX_METADATA_BYTES),
                                             StandardCharsets.UTF_8))) {
                    String line;
                    StringBuilder cur = null;
                    while ((line = reader.readLine()) != null) {
                        // Header block ends at the first blank
                        // line; the long description below must
                        // not yield phantom dependencies.
                        if (line.isEmpty()) break;
                        if ((line.startsWith(" ") || line.startsWith("\t"))
                                && cur != null) {
                            cur.append(' ').append(line.trim());
                            continue;
                        }
                        if (cur != null) deps.add(cur.toString());
                        cur = line.startsWith("Requires-Dist:")
                                ? new StringBuilder(line.substring(
                                        "Requires-Dist:".length()).trim())
                                : null;
                    }
                    if (cur != null) deps.add(cur.toString());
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
    private List<String> downloadAndExtractSdist(Resolved resolved,
            String name, String version, Progress progress)
            throws Exception {
        String url = resolved.wheelUrl;
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(10000);
        conn.setReadTimeout(60000);
        conn.setRequestProperty("User-Agent", "PyNova/" + BuildConfig.VERSION_NAME);
        if (conn.getResponseCode() != 200) {
            throw new IllegalStateException("下载失败 " + conn.getResponseCode());
        }
        if (conn.getContentLengthLong() > MAX_DOWNLOAD_BYTES) {
            conn.disconnect();
            throw new IllegalStateException(name + " 安装包超过下载上限（"
                    + (MAX_DOWNLOAD_BYTES / 1024 / 1024) + "MB），已中止");
        }
        File tmpDir = new File(ctx.getCacheDir(),
                "sdist-" + normalize(name) + "-" + System.currentTimeMillis());
        tmpDir.mkdirs();
        try {
            String lower = url.toLowerCase(Locale.US);
            long contentLength = conn.getContentLengthLong();
            java.security.MessageDigest md =
                    java.security.MessageDigest.getInstance("SHA-256");
            LimitedInputStream limited = new LimitedInputStream(
                    new java.security.DigestInputStream(
                            conn.getInputStream(), md),
                    MAX_DOWNLOAD_BYTES);
            try (InputStream in = limited) {
                if (lower.contains(".zip")) {
                    extractZip(in, tmpDir);
                } else {
                    extractTarGz(in, tmpDir);
                }
                // Extractors stop before the archive tail (zip
                // central directory, gzip CRC): drain so the
                // digest/size cover the whole file, then verify
                // before anything is copied into place.
                drainToEof(in);
            } finally {
                conn.disconnect();
            }
            verifyDownload(name, resolved, limited.readCount(),
                    contentLength, md);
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
            File destRoot = new File(ctx.getCacheDir(),
                    "pip-stage-sdist-" + normalize(name) + "-"
                            + System.currentTimeMillis());
            destRoot.mkdirs();
          try {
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
            if (pkgInfo.isFile()
                    && pkgInfo.length() <= MAX_METADATA_BYTES) {
                metadata = Io.read(pkgInfo);
            } else {
                metadata = "Metadata-Version: 2.1\nName: " + name
                        + "\nVersion: " + version + "\n";
            }
            Io.write(new File(diDir, "METADATA"), metadata);
            files.add(distInfo + "/METADATA");
            commitStaged(destRoot, files);
            return files;
          } finally {
            deleteRecursively(destRoot);
          }
        } finally {
            deleteRecursively(tmpDir);
        }
    }

    private static boolean dirHasPython(File dir) {
        return dirHasPython(dir, 0);
    }

    /** Recursive: PEP 420 namespace packages have no __init__.py
     *  at the top and .py only in subpackages. */
    private static boolean dirHasPython(File dir, int depth) {
        if (depth > 6) return false;
        File[] kids = dir.listFiles();
        if (kids == null) return false;
        for (File k : kids) {
            String n = k.getName();
            if (k.isFile() && n.endsWith(".py")) return true;
            if (k.isDirectory() && !n.equals("tests") && !n.equals("test")
                    && !n.equals("__pycache__") && !n.startsWith(".")
                    && dirHasPython(k, depth + 1)) return true;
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
        ExtractBudget budget = new ExtractBudget();
        try (ZipInputStream zip = new ZipInputStream(in)) {
            ZipEntry entry;
            byte[] buf = new byte[8192];
            while ((entry = zip.getNextEntry()) != null) {
                budget.onEntry(entry.getName());
                File out = new File(dest, entry.getName());
                String cp = out.getCanonicalPath();
                if (!cp.equals(rootPath) && !cp.startsWith(rootPath + File.separator)) {
                    throw new IllegalStateException("安装包包含非法路径，已中止");
                }
                if (entry.isDirectory()) {
                    out.mkdirs();
                    drainEntry(zip, budget);
                    continue;
                }
                if (cp.equals(rootPath)) {
                    throw new IllegalStateException("安装包包含非法路径，已中止");
                }
                if (entry.getSize() > MAX_EXTRACT_FILE_BYTES) {
                    budget.onBytes(0, entry.getSize()); // throws
                }
                File parent = out.getParentFile();
                if (parent != null) parent.mkdirs();
                long fileTotal = 0;
                try (FileOutputStream fos = new FileOutputStream(out)) {
                    int n;
                    while ((n = zip.read(buf)) != -1) {
                        fileTotal += n;
                        budget.onBytes(n, fileTotal);
                        fos.write(buf, 0, n);
                    }
                }
            }
        }
    }

    /** Minimal ustar reader for .tar.gz sdists. Symlink/hardlink
     *  and other non-regular entries are skipped (never created),
     *  but their payload still counts against the budget. */
    private static void extractTarGz(InputStream in, File dest)
            throws Exception {
        String rootPath = dest.getCanonicalPath();
        ExtractBudget budget = new ExtractBudget();
        try (java.util.zip.GZIPInputStream gz =
                     new java.util.zip.GZIPInputStream(in)) {
            byte[] header = new byte[512];
            while (true) {
                int read = readFully(gz, header);
                if (read == 0) break;
                if (read < 512) {
                    throw new IllegalStateException(
                            "源码包不完整（下载被截断），已中止");
                }
                boolean empty = true;
                for (byte b : header) if (b != 0) { empty = false; break; }
                if (empty) break;
                String name = tarString(header, 0, 100);
                String prefix = tarString(header, 345, 155);
                if (!prefix.isEmpty()) name = prefix + "/" + name;
                if ((header[124] & 0x80) != 0) {
                    // Base-256 size encoding: refuse instead of
                    // misreading the payload as further headers.
                    throw new IllegalStateException(
                            "源码包 tar 格式不受支持，已中止");
                }
                long size = tarOctal(header, 124, 12);
                char type = (char) header[156];
                budget.onEntry(name);
                File out = new File(dest, name);
                String cp = out.getCanonicalPath();
                if (!cp.equals(rootPath) && !cp.startsWith(rootPath + File.separator)) {
                    throw new IllegalStateException("安装包包含非法路径，已中止");
                }
                // Count the declared payload up front: oversize
                // entries abort before a byte is written.
                budget.onBytes(size, size);
                if (type == '5') {
                    out.mkdirs();
                    skipFully(gz, size);
                } else if (type == '0' || type == '\0') {
                    if (cp.equals(rootPath)) {
                        throw new IllegalStateException(
                                "安装包包含非法路径，已中止");
                    }
                    File parent = out.getParentFile();
                    if (parent != null) parent.mkdirs();
                    try (FileOutputStream fos = new FileOutputStream(out)) {
                        long left = size;
                        byte[] buf = new byte[8192];
                        while (left > 0) {
                            int n = gz.read(buf, 0,
                                    (int) Math.min(buf.length, left));
                            if (n == -1) {
                                throw new IllegalStateException(
                                        "源码包不完整（下载被截断），已中止");
                            }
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
            if (n == -1) {
                throw new IllegalStateException(
                        "源码包不完整（下载被截断），已中止");
            }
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
        // Strict: a negative/invalid size used to return a
        // negative budget credit (or 0 while payload bytes were
        // skipped uncounted), bypassing the extract caps.
        long v;
        try {
            v = Long.parseLong(text, 8);
        } catch (NumberFormatException e) {
            throw new IllegalStateException(
                    "源码包 tar 大小字段非法，已中止");
        }
        if (v < 0) {
            throw new IllegalStateException(
                    "源码包 tar 大小字段非法，已中止");
        }
        return v;
    }

    /**
     * Commit staged files into site-packages with rollback: every
     * overwritten file is first moved to a backup dir, and any
     * failure restores the previous tree, so a half-downloaded or
     * corrupt package never leaves a broken half-install behind.
     */
    private void commitStaged(File staging, List<String> files)
            throws Exception {
        File destRoot = prefs.sitePackagesDir();
        destRoot.mkdirs();
        String destRootPath = destRoot.getCanonicalPath();
        File backup = new File(ctx.getCacheDir(),
                "pip-backup-" + System.currentTimeMillis());
        List<String> committed = new ArrayList<>();
        List<String> backedUp = new ArrayList<>();
        try {
            for (String rel : files) {
                File src = new File(staging, rel);
                File dst = new File(destRoot, rel);
                String dstPath = dst.getCanonicalPath();
                if (!dstPath.startsWith(destRootPath + File.separator)) {
                    throw new IllegalStateException(
                            "安装包包含非法路径，已中止，旧版本未受影响");
                }
                if (dst.isFile()) {
                    File bak = new File(backup, rel);
                    File bp = bak.getParentFile();
                    if (bp != null) bp.mkdirs();
                    if (!dst.renameTo(bak)) {
                        copyFile(dst, bak);
                        dst.delete();
                    }
                    backedUp.add(rel);
                }
                File parent = dst.getParentFile();
                if (parent != null) parent.mkdirs();
                if (!src.renameTo(dst)) {
                    copyFile(src, dst);
                    src.delete();
                }
                committed.add(rel);
            }
        } catch (Exception e) {
            for (String rel : committed) {
                new File(destRoot, rel).delete();
            }
            for (String rel : backedUp) {
                File bak = new File(backup, rel);
                File dst = new File(destRoot, rel);
                File parent = dst.getParentFile();
                if (parent != null) parent.mkdirs();
                if (!bak.renameTo(dst)) {
                    try { copyFile(bak, dst); } catch (Exception ignored) {}
                }
            }
            throw e;
        } finally {
            deleteRecursively(backup);
        }
    }

    private List<String> downloadAndUnzip(Resolved resolved,
            String name, Progress progress) throws Exception {
        String url = resolved.wheelUrl;
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(10000);
        conn.setReadTimeout(60000);
        conn.setRequestProperty("User-Agent", "PyNova/" + BuildConfig.VERSION_NAME);
        if (conn.getResponseCode() != 200) {
            throw new IllegalStateException("下载失败 " + conn.getResponseCode());
        }
        long total = conn.getContentLengthLong();
        if (total > MAX_DOWNLOAD_BYTES) {
            conn.disconnect();
            throw new IllegalStateException(name + " 安装包超过下载上限（"
                    + (MAX_DOWNLOAD_BYTES / 1024 / 1024) + "MB），已中止");
        }
        // Stage in cache first; site-packages is only touched by
        // commitStaged after the whole wheel downloaded cleanly.
        File destRoot = new File(ctx.getCacheDir(),
                "pip-stage-" + normalize(name) + "-"
                        + System.currentTimeMillis());
        destRoot.mkdirs();
        String rootPath = destRoot.getCanonicalPath();
        List<String> files = new ArrayList<>();
        java.security.MessageDigest md =
                java.security.MessageDigest.getInstance("SHA-256");
        java.io.InputStream raw = new java.security.DigestInputStream(
                conn.getInputStream(), md);
        final long[] downloaded = {0};
        java.io.FilterInputStream counting = new java.io.FilterInputStream(raw) {
            long read;
            long lastReport;
            long startAt = System.currentTimeMillis();
            @Override public int read(byte[] b, int off, int len) throws java.io.IOException {
                int n = super.read(b, off, len);
                if (n > 0) {
                    read += n;
                    downloaded[0] = read;
                    if (read > MAX_DOWNLOAD_BYTES) {
                        throw new java.io.IOException(name
                                + " 安装包超过下载上限（"
                                + (MAX_DOWNLOAD_BYTES / 1024 / 1024)
                                + "MB），已中止");
                    }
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
        ExtractBudget budget = new ExtractBudget();
        java.util.Set<String> seenFiles = new java.util.HashSet<>();
        try (ZipInputStream zip = new ZipInputStream(counting)) {
            ZipEntry entry;
            byte[] buf = new byte[8192];
            while ((entry = zip.getNextEntry()) != null) {
                budget.onEntry(entry.getName());
                File out = new File(destRoot, entry.getName());
                String cp = out.getCanonicalPath();
                if (!cp.equals(rootPath) && !cp.startsWith(rootPath + File.separator)) {
                    throw new IllegalStateException("安装包包含非法路径，已中止");
                }
                if (entry.isDirectory()) {
                    out.mkdirs();
                    drainEntry(zip, budget);
                    continue;
                }
                if (cp.equals(rootPath)) {
                    throw new IllegalStateException("安装包包含非法路径，已中止");
                }
                if (entry.getSize() > MAX_EXTRACT_FILE_BYTES) {
                    budget.onBytes(0, entry.getSize()); // throws
                }
                File parent = out.getParentFile();
                if (parent != null) parent.mkdirs();
                long fileTotal = 0;
                try (FileOutputStream fos = new FileOutputStream(out)) {
                    int n;
                    while ((n = zip.read(buf)) != -1) {
                        fileTotal += n;
                        budget.onBytes(n, fileTotal);
                        fos.write(buf, 0, n);
                    }
                }
                if (seenFiles.add(entry.getName())) {
                    files.add(entry.getName());
                }
            }
            // ZipInputStream stops at the central directory:
            // drain the tail so size/sha256 cover the whole
            // wheel, verify before commitStaged below.
            drainToEof(counting);
            verifyDownload(name, resolved, downloaded[0],
                    total, md);
        } catch (Exception e) {
            deleteRecursively(destRoot);
            throw e;
        } finally {
            conn.disconnect();
        }
        boolean hasMetadata = false;
        for (String f : files) {
            if (f.endsWith(".dist-info/METADATA")) hasMetadata = true;
        }
        if (!hasMetadata) {
            deleteRecursively(destRoot);
            throw new IllegalStateException(name
                    + " 安装包不完整（缺 METADATA），已中止，旧版本未受影响");
        }
        try {
            commitStaged(destRoot, files);
        } finally {
            deleteRecursively(destRoot);
        }
        return files;
    }

    /** Deletes the package files, its dist-info and now-empty folders. */
    public boolean uninstall(String name) {
        MUTATION_LOCK.lock();
        try {
            return uninstallLocked(name);
        } finally {
            MUTATION_LOCK.unlock();
        }
    }

    /** Files still referenced by other pip entries or GitHub
     *  packs (namespace-package __init__, shared data files).
     *  Uninstall / version-switch must never delete these, or the
     *  other package breaks while its meta still claims installed. */
    private Set<String> sharedFiles(String excludePipKey,
            String excludePackId) {
        Set<String> shared = new HashSet<>();
        JSONObject meta = loadMeta();
        Iterator<String> keys = meta.keys();
        while (keys.hasNext()) {
            String other = keys.next();
            if (other.equals(excludePipKey)) continue;
            JSONObject o = meta.optJSONObject(other);
            JSONArray f = o == null ? null : o.optJSONArray("files");
            if (f != null) {
                for (int i = 0; i < f.length(); i++) {
                    shared.add(f.optString(i, ""));
                }
            }
        }
        JSONObject packMeta = loadPackMeta();
        Iterator<String> packKeys = packMeta.keys();
        while (packKeys.hasNext()) {
            String other = packKeys.next();
            if (other.equals(excludePackId)) continue;
            JSONObject o = packMeta.optJSONObject(other);
            JSONArray f = o == null ? null : o.optJSONArray("files");
            if (f != null) {
                for (int i = 0; i < f.length(); i++) {
                    shared.add(f.optString(i, ""));
                }
            }
        }
        return shared;
    }

    /** Meta alone is not proof of install: files deleted by hand
     *  (file manager, cleanup) left a record that made every later
     *  install skip as "already installed" while import failed. */
    private boolean metaFilesIntact(JSONObject entry) {
        JSONArray files = entry == null ? null : entry.optJSONArray("files");
        if (files == null || files.length() == 0) return false;
        File root = prefs.sitePackagesDir();
        int present = 0;
        for (int i = 0; i < files.length(); i++) {
            if (new File(root, files.optString(i)).isFile()) present++;
        }
        return present * 2 >= files.length();
    }

    private boolean uninstallLocked(String name) {
        String key = normalize(name);
        JSONObject meta = loadMeta();
        JSONObject entry = meta.optJSONObject(key);
        Set<String> shared = sharedFiles(key, null);
        File root = prefs.sitePackagesDir();
        List<File> parents = new ArrayList<>();
        JSONArray files = entry == null ? null : entry.optJSONArray("files");
        if (entry == null) {
            // Ghost package: dist-info on disk (listed as
            // installed) but no meta record — dependency-failure
            // cleanup and lost meta used to make it undeletable.
            // Rebuild the file list from dist-info/RECORD.
            files = ghostRecordFiles(key, root);
            if (files == null) return false;
        }
        if (files != null) {
            for (int i = 0; i < files.length(); i++) {
                if (shared.contains(files.optString(i))) continue;
                File f = new File(root, files.optString(i));
                if (!insideSitePackages(f)) continue;
                File parent = f.getParentFile();
                f.delete();
                deletePycacheFor(f);
                if (parent != null) parents.add(parent);
            }
        }
        File[] children = root.listFiles();
        if (children != null) {
            for (File child : children) {
                String n = child.getName();
                if (!child.isDirectory()
                        || !n.toLowerCase(Locale.US).endsWith(".dist-info")) continue;
                String base = n.substring(0, n.length() - ".dist-info".length());
                int dash = base.lastIndexOf('-');
                String pkg = dash > 0 ? base.substring(0, dash) : base;
                if (!normalize(pkg).equals(key)) continue;
                // A pack may have shipped this same dist-info.
                boolean referenced = false;
                for (String s : shared) {
                    if (s.startsWith(n + "/")) { referenced = true; break; }
                }
                if (!referenced) deleteRecursively(child);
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

    private JSONArray ghostRecordFiles(String key, File root) {
        File[] children = root.listFiles();
        if (children == null) return null;
        for (File child : children) {
            String n = child.getName();
            if (!child.isDirectory()
                    || !n.toLowerCase(Locale.US).endsWith(".dist-info")) {
                continue;
            }
            String base = n.substring(0, n.length() - ".dist-info".length());
            int dash = base.lastIndexOf('-');
            String pkg = dash > 0 ? base.substring(0, dash) : base;
            if (!normalize(pkg).equals(key)) continue;
            JSONArray files = new JSONArray();
            File record = new File(child, "RECORD");
            if (record.isFile()) {
                try {
                    for (String line : Io.read(record).split("\\n")) {
                        String path = recordFirstField(line);
                        if (!path.isEmpty() && !path.startsWith("..")) {
                            files.put(path);
                        }
                    }
                } catch (Exception ignored) {
                }
            }
            return files;
        }
        return null;
    }

    /** RECORD is CSV: a path containing a comma is quoted
     *  ("pkg/a,b.py",hash) — splitting on the first comma left
     *  that file behind on ghost uninstall (emulator-verified
     *  132). Parse the first CSV field properly. */
    private static String recordFirstField(String line) {
        String s = line.trim();
        if (!s.startsWith("\"")) {
            int comma = s.indexOf(',');
            return (comma >= 0 ? s.substring(0, comma) : s).trim();
        }
        StringBuilder out = new StringBuilder();
        for (int i = 1; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"') {
                if (i + 1 < s.length() && s.charAt(i + 1) == '"') {
                    out.append('"');
                    i++;
                } else {
                    break;
                }
            } else {
                out.append(c);
            }
        }
        return out.toString().trim();
    }

    private void deletePycacheFor(File f) {
        String n = f.getName();
        if (!n.endsWith(".py") || f.getParentFile() == null) return;
        File cache = new File(f.getParentFile(), "__pycache__");
        String stem = n.substring(0, n.length() - 3) + ".";
        File[] pycs = cache.listFiles((d, name) ->
                name.startsWith(stem) && name.endsWith(".pyc"));
        if (pycs != null) for (File pyc : pycs) pyc.delete();
        cache.delete();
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
        if (Io.isSymlink(f)) { f.delete(); return; }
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
            {"multidict", "multidict 多值字典", "pynova-pack-multidict.zip", "29875", "c2ed6ac491d5d667414a8341d50a57c77bfbdd7bf86d86422bd24f6c236f7db4", "import multidict"},
            {"yarl", "yarl URL 处理", "pynova-pack-yarl.zip", "109786", "a35e65c5922de111cea984c2999bd25309213c40482f0411bc80879adfee147d", "import yarl"},
            {"frozenlist", "frozenlist 冻结列表", "pynova-pack-frozenlist.zip", "13409", "4fc0b1ffbb09139c133dc3405da9b1352ac6b821eacc484c2abc93bd219fb18d", "import frozenlist"},
            {"cymem", "cymem 内存池", "pynova-pack-cymem.zip", "37165", "63b703b27f7618a08cea0fe0a5052714816a6bc6c18745e38515b17e0aa18a93", "import cymem"},
            {"preshed", "preshed 哈希表", "pynova-pack-preshed.zip", "174847", "b53d2da79d746ac25542203ef9abc5f79cd046b3e4722d29adbfcdfba63a913b", "import preshed"},
            {"murmurhash", "murmurhash 哈希", "pynova-pack-murmurhash.zip", "23957", "ae31e77eb512e0abf7f69bfccdfcf269d37393ad8255511fb042441b30386e17", "import murmurhash"},
            {"srsly", "srsly 序列化工具", "pynova-pack-srsly.zip", "491865", "c2a6a34cf8dd3998d77b650155f5e9bfe2444ab0e9e7b2af70189b5ab1ee5397", "import srsly"},
            {"astropy", "astropy 天文计算", "pynova-pack-astropy.zip", "13658542", "d76e4145c384b807f8b6a2914160975d25b81ae9043a4d971cb7c3759161a64f", "import astropy"},
            {"contourpy", "contourpy 等高线", "pynova-pack-contourpy.zip", "5057778", "499224b93f21acfee4ce19cc1ce9dfc935ee4aac8605420eda8f330d714f7f37", "import contourpy"},
            {"kiwisolver", "kiwisolver 约束求解", "pynova-pack-kiwisolver.zip", "70355", "b2b337562b8cbd972400ec574a28e7dc541127401c29949a454b43c37f007e84", "import kiwisolver"},
            {"lameenc", "lameenc MP3 编码", "pynova-pack-lameenc.zip", "463316", "5b51d824c5ad3ad6032beaf0afe0ce06c77561efb3a54f14889ff11720b7266d", "import lameenc"},
            {"lru-dict", "lru-dict LRU 缓存", "pynova-pack-lru-dict.zip", "10204", "5e2f0a51de3e20c6555fb06ca3349001b15cc7f585f3c504edfbfb43e6f3f190", "import lru"},
            {"miniaudio", "miniaudio 音频", "pynova-pack-miniaudio.zip", "572414", "039c342d610cba4c9faa7523f8fe8a8afca25467e045aefa844f19a5149d8c7e", "import miniaudio"},
            {"pycocotools", "pycocotools COCO 数据集", "pynova-pack-pycocotools.zip", "6094060", "e5468698d7662d84dd7a8b8139eb99f197ec335c336ee51927cfbcf9521579af", "import pycocotools"},
            {"pycurl", "pycurl HTTP 客户端", "pynova-pack-pycurl.zip", "520488", "03ef3969fb514e892af67037093a7e2736471751dc1568e94664edbaae983bb9", "import pycurl"},
            {"pyerfa", "pyerfa 天文历算", "pynova-pack-pyerfa.zip", "5154369", "0a47f7071b36785c3df5cc4097033080e9e4054c61ce203846a455f37b8acd45", "import erfa"},
            {"soxr", "soxr 音频重采样", "pynova-pack-soxr.zip", "5214275", "7000437fc1101db68a1f910b51dfbaaab1de4521c20223b57523d6c254967436", "import soxr"},
            {"typed-ast", "typed-ast 类型 AST", "pynova-pack-typed-ast.zip", "185745", "a9a157ffa0e5307125ea51f9be3cac67e711fa6fcd91dce495cea8bd938ee4ca", "import typed_ast"},
            {"aubio", "aubio 音频分析", "pynova-pack-aubio.zip", "4962689", "464ec3c5a6d059b9247040057a8f614bd2e4162e8ea4209a3ce105d839b8885b", "import aubio"},
            {"jpegio", "jpegio JPEG 读写", "pynova-pack-jpegio.zip", "5094831", "d86df0727908dab92f1888c1a92187d6e932b2bf5a18535ff0d26ef6789a0216", "import jpegio"},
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
            if (packMetaCache != null
                    && f.getAbsolutePath().equals(packMetaPath)
                    && statValidated(packMetaPath)) {
                return packMetaCache;
            }
            long stamp = f.isFile()
                    ? f.lastModified() * 31L + f.length() : -1L;
            if (packMetaCache != null && stamp == packMetaStamp
                    && f.getAbsolutePath().equals(packMetaPath)) {
                markStatValidated(packMetaPath);
                return packMetaCache;
            }
            JSONObject parsed = f.isFile()
                    ? new JSONObject(Io.read(f)) : new JSONObject();
            packMetaCache = parsed;
            packMetaStamp = stamp;
            packMetaPath = f.getAbsolutePath();
            markStatValidated(packMetaPath);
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
            markStatValidated(packMetaPath);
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

    private static java.util.Set<String> packProvidedCache;
    private static long packProvidedStamp = Long.MIN_VALUE;

    /** True when a GitHub pack providing this package is installed.
     *  The provided-name set is built once per meta stamp instead
     *  of rescanning every pack for every library row. */
    public boolean packProvides(String name) {
        String key = normalize(name);
        JSONObject meta = loadPackMeta();
        synchronized (PipCore.class) {
            if (packProvidedCache == null
                    || packProvidedStamp != packMetaStamp) {
                java.util.Set<String> provided =
                        new java.util.HashSet<>();
                Iterator<String> keys = meta.keys();
                while (keys.hasNext()) {
                    String id = keys.next();
                    provided.add(normalize(id));
                    JSONObject entry = meta.optJSONObject(id);
                    JSONArray pkgs = entry == null ? null
                            : entry.optJSONArray("packages");
                    if (pkgs != null) {
                        for (int i = 0; i < pkgs.length(); i++) {
                            provided.add(normalize(
                                    pkgs.optString(i, "")));
                        }
                    }
                }
                packProvidedCache = provided;
                packProvidedStamp = packMetaStamp;
            }
            return packProvidedCache.contains(key);
        }
    }

    private static String sha256Hex(byte[] data) throws Exception {
        byte[] digest = java.security.MessageDigest.getInstance("SHA-256").digest(data);
        StringBuilder sb = new StringBuilder();
        for (byte b : digest) sb.append(String.format(Locale.US, "%02x", b));
        return sb.toString();
    }

    /** Blocking; call off the UI thread. */
    public void installGithubPack(String[] pack, Progress progress) throws Exception {
        MUTATION_LOCK.lock();
        try {
            installGithubPackLocked(pack, progress);
        } finally {
            MUTATION_LOCK.unlock();
        }
    }

    private void installGithubPackLocked(String[] pack, Progress progress) throws Exception {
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
        long declaredSize = -1;
        try { declaredSize = Long.parseLong(pack[3]); }
        catch (Exception ignored) {}
        long downloadCap = declaredSize > 0
                ? declaredSize + 1024 * 1024 : MAX_DOWNLOAD_BYTES;
        if (conn.getContentLengthLong() > downloadCap) {
            conn.disconnect();
            throw new IllegalStateException(
                    "库包大小与预期不一致，已丢弃，请重试");
        }
        byte[] data;
        try (InputStream in = new LimitedInputStream(
                conn.getInputStream(), downloadCap)) {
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
        File staging = new File(ctx.getCacheDir(),
                "pip-stage-pack-" + id + "-"
                        + System.currentTimeMillis());
        staging.mkdirs();
        String stagingPath = staging.getCanonicalPath();
        List<String> files = new ArrayList<>();
        List<String> packages = new ArrayList<>();
        try {
            ExtractBudget budget = new ExtractBudget();
            java.util.Set<String> seenFiles = new java.util.HashSet<>();
            try (ZipInputStream zip = new ZipInputStream(
                    new java.io.ByteArrayInputStream(data))) {
                ZipEntry entry;
                byte[] buf = new byte[65536];
                while ((entry = zip.getNextEntry()) != null) {
                    String name = entry.getName();
                    budget.onEntry(name);
                    if (entry.isDirectory()
                            || name.equals("pynova-pack-manifest.json")) {
                        drainEntry(zip, budget);
                        continue;
                    }
                    File dest = new File(staging, name);
                    String cp = dest.getCanonicalPath();
                    if (!cp.startsWith(stagingPath + File.separator)) {
                        throw new IllegalStateException(
                                "库包内有非法路径：" + name);
                    }
                    if (entry.getSize() > MAX_EXTRACT_FILE_BYTES) {
                        budget.onBytes(0, entry.getSize()); // throws
                    }
                    File parent = dest.getParentFile();
                    if (parent != null) parent.mkdirs();
                    long fileTotal = 0;
                    try (java.io.FileOutputStream out =
                                 new java.io.FileOutputStream(dest)) {
                        int n;
                        while ((n = zip.read(buf)) > 0) {
                            fileTotal += n;
                            budget.onBytes(n, fileTotal);
                            out.write(buf, 0, n);
                        }
                    }
                    if (seenFiles.add(name)) files.add(name);
                    if (name.endsWith(".dist-info/METADATA")) {
                        String dist = name.substring(
                                0, name.indexOf(".dist-info/"));
                        int dash = dist.lastIndexOf('-');
                        if (dash > 0) packages.add(dist.substring(0, dash));
                    }
                }
            }
            commitStaged(staging, files);
        } finally {
            deleteRecursively(staging);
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
        MUTATION_LOCK.lock();
        try {
            return uninstallGithubPackLocked(id);
        } finally {
            MUTATION_LOCK.unlock();
        }
    }

    private boolean uninstallGithubPackLocked(String id) {
        JSONObject meta = loadPackMeta();
        JSONObject entry = meta.optJSONObject(id);
        if (entry == null) return false;
        Set<String> shared = sharedFiles(null, id);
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
        // One stat snapshot for the whole scan: isBuiltinDisabled
        // per builtin plus both meta loads share a single
        // validation of each file instead of re-statting per row.
        beginStatSnapshot();
        try {
            return listInstalledSnapshot();
        } finally {
            endStatSnapshot();
        }
    }

    private List<String[]> listInstalledSnapshot() {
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
            if (metaCache != null
                    && f.getAbsolutePath().equals(metaCachePath)
                    && statValidated(metaCachePath)) {
                return metaCache;
            }
            long stamp = f.isFile()
                    ? f.lastModified() * 31L + f.length() : -1L;
            if (metaCache != null && stamp == metaCacheStamp
                    && f.getAbsolutePath().equals(metaCachePath)) {
                markStatValidated(metaCachePath);
                return metaCache;
            }
            JSONObject parsed = f.isFile()
                    ? new JSONObject(Io.read(f)) : new JSONObject();
            metaCache = parsed;
            metaCacheStamp = stamp;
            metaCachePath = f.getAbsolutePath();
            markStatValidated(metaCachePath);
            return parsed;
        } catch (Exception ignored) {}
        return new JSONObject();
    }

    public synchronized void saveMeta(JSONObject meta) {
        try {
            File f = metaFile();
            File tmp = new File(f.getParentFile(),
                    f.getName() + ".tmp");
            Io.write(tmp, meta.toString());
            if (!tmp.renameTo(f)) {
                Io.write(f, meta.toString());
                tmp.delete();
            }
            metaCache = meta;
            metaCacheStamp = f.lastModified() * 31L + f.length();
            metaCachePath = f.getAbsolutePath();
            markStatValidated(metaCachePath);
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
