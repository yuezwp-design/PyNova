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

    // Precompiled once (300 hot-path batch 3): the mirror index
    // scan runs wheelTagOk / requiresPythonOk /
    // versionSatisfies per link (hundreds to thousands), the
    // release fallback sorts every version with compareVersion,
    // and versionKey alone compiled three patterns per call --
    // six per comparison. Same regexes, compiled once.
    private static final Pattern REQ_PY_CLAUSE_P = Pattern.compile(
            "^\\s*(>=|<=|==|!=|~=|>|<)\\s*([0-9]+(?:\\.[0-9]+)*)(\\.\\*)?\\s*$");
    private static final Pattern WHEEL_TAG_P = Pattern.compile(
            "^(py|cp|pp|ip)([0-9])([0-9]*)$");
    private static final Pattern VERSION_SPEC_CLAUSE_P = Pattern.compile(
            "^(===|==|!=|>=|<=|~=|>|<)\\s*([^\\s;]+)$");
    private static final Pattern DEP_HEAD_P = Pattern.compile(
            "^([A-Za-z0-9_.-]+)\\s*(?:\\[([^\\]]*)\\])?\\s*(.*)$");
    private static final Pattern VER_DEV_P = Pattern.compile(
            "[._-]?dev(\\d*)$");
    private static final Pattern VER_POST_P = Pattern.compile(
            "[._-]?(?:post|r)(\\d+)$");
    private static final Pattern VER_PRE_P = Pattern.compile(
            "[._-]?(alpha|beta|preview|pre|rc|a|b|c)(\\d*)$");
    private static final Pattern PRE_RELEASE_P = Pattern.compile(
            ".*(a|b|rc|dev)\\d.*");
    private static final Pattern REQUIRES_PYTHON_ATTR_P = Pattern.compile(
            "data-requires-python=\"([^\"]*)\"");
    private static final Pattern SDIST_STEM_P = Pattern.compile(
            "\\.(tar\\.gz|zip)$");
    private static final Pattern SHA256_HEX_P = Pattern.compile(
            "[0-9a-fA-F]{64}");
    private static final Pattern WHEEL_LINK_P = Pattern.compile(
            "<a\\s[^>]*href=\"([^\"]+\\.whl)"
                    + "(?:#sha256=([0-9a-fA-F]{64}))?\"[^>]*>");
    private static final Pattern SDIST_LINK_P = Pattern.compile(
            "<a\\s[^>]*href=\"([^\"]+\\.(?:tar\\.gz|zip))"
                    + "(?:#sha256=([0-9a-fA-F]{64}))?\"[^>]*>");
    private static final Pattern MARKER_ATOM_P = Pattern.compile(
            "^([A-Za-z_][A-Za-z0-9_]*)\\s*"
                    + "(===|==|!=|>=|<=|>|<|not\\s+in|in)\\s*"
                    + "['\"]([^'\"]*)['\"]");
    private static final char[] HEX_DIGITS_300 =
            "0123456789abcdef".toCharArray();
    // Compiled once (302 hot-path batch 5): searchPage
    // recompiled this per PyPI search.
    private static final Pattern SEARCH_SNIPPET_P302 =
            Pattern.compile(
                    "package-snippet__name\">\\s*([^<]+?)\\s*</span>"
                            + "\\s*<span class=\"package-snippet__version\">\\s*([^<]*?)\\s*</span>"
                            + "(?:(?:(?!</a>).)*?<p class=\"package-snippet__description\">"
                            + "\\s*([^<]*?)\\s*</p>)?",
                    Pattern.DOTALL);

    /** ASCII-fold ".dist-info" suffix check: the uninstall /
     *  cleanup sweeps toLowerCase()d every site-packages child
     *  name just for this test (300 hot-path batch 3). */
    private static boolean endsWithDistInfo300(String n) {
        int len = n.length();
        if (len < 10) return false;
        String suf = ".dist-info";
        for (int i = 0; i < 10; i++) {
            char c = n.charAt(len - 10 + i);
            if (c >= 'A' && c <= 'Z') c = (char) (c + 32);
            if (c != suf.charAt(i)) return false;
        }
        return true;
    }

    // Every distribution Chaquopy actually embeds (full scan of
    // requirements-common.imy dist-info dirs, 35 packages).
    // black/pyflakes/jedi/dulwich + their deps (platformdirs,
    // pathspec, parso, mypy-extensions) were embedded but missing
    // here, so pip treated them as not installed.
    public static final Set<String> BUILTIN = new HashSet<>(Arrays.asList(
            "requests", "urllib3", "certifi", "charset-normalizer", "idna", "tqdm", "colorama",
            "numpy", "pillow", "matplotlib",
            "flask", "markupsafe", "jinja2", "werkzeug", "itsdangerous", "blinker", "click",
            "contourpy", "cycler", "fonttools", "kiwisolver", "packaging",
            "pyparsing", "python-dateutil", "tzdata", "six", "pytz",
            "black", "pyflakes", "jedi", "dulwich",
            "platformdirs", "pathspec", "parso", "mypy-extensions",
            // Source-bundled in app/src/main/python (not a Chaquopy
            // dist), so it was missing from the builtin list.
            "ddddocr"));

    /** Real embedded version per builtin, scanned from the
     *  dist-info dirs inside requirements-common.imy. Every one
     *  is pinned == in app/build.gradle (direct + transitive),
     *  so this table cannot drift from the APK on rebuild.
     *  Before this, listInstalled reported the sentinel "内置"
     *  as the version and versionSatisfies compared it as 0:
     *  aiohttp's idna>=2.0 (embedded idna is 3.22) was rejected
     *  as unsatisfied, and any <= spec passed by accident. */
    private static final java.util.Map<String, String> BUILTIN_VERSIONS =
            new java.util.HashMap<>();
    static {
        BUILTIN_VERSIONS.put("black", "24.10.0");
        BUILTIN_VERSIONS.put("blinker", "1.9.0");
        BUILTIN_VERSIONS.put("certifi", "2026.11.20");
        BUILTIN_VERSIONS.put("charset-normalizer", "3.5.3");
        BUILTIN_VERSIONS.put("click", "8.5.1");
        BUILTIN_VERSIONS.put("colorama", "0.4.6");
        // 32-bit (Python 3.11) embeds older contourpy/matplotlib.
        BUILTIN_VERSIONS.put("contourpy",
                "3.11".equals(BuildConfig.PY_VERSION) ? "1.0.5" : "1.0.7");
        BUILTIN_VERSIONS.put("cycler", "0.12.1");
        BUILTIN_VERSIONS.put("ddddocr", "1.6.1");
        BUILTIN_VERSIONS.put("dulwich", "0.22.8");
        BUILTIN_VERSIONS.put("flask", "3.1.2");
        BUILTIN_VERSIONS.put("fonttools", "4.69.1");
        BUILTIN_VERSIONS.put("idna", "3.22");
        BUILTIN_VERSIONS.put("itsdangerous", "2.2.0");
        BUILTIN_VERSIONS.put("jedi", "0.19.2");
        BUILTIN_VERSIONS.put("jinja2", "3.1.6");
        BUILTIN_VERSIONS.put("kiwisolver", "1.4.5");
        BUILTIN_VERSIONS.put("markupsafe", "3.0.3");
        BUILTIN_VERSIONS.put("matplotlib",
                "3.11".equals(BuildConfig.PY_VERSION) ? "3.6.0" : "3.8.2");
        BUILTIN_VERSIONS.put("mypy-extensions", "1.2.0");
        BUILTIN_VERSIONS.put("numpy", "1.26.2");
        BUILTIN_VERSIONS.put("packaging", "26.4");
        BUILTIN_VERSIONS.put("parso", "0.8.8");
        BUILTIN_VERSIONS.put("pathspec", "1.1.1");
        BUILTIN_VERSIONS.put("pillow", "11.0.0");
        BUILTIN_VERSIONS.put("platformdirs", "4.16.0");
        BUILTIN_VERSIONS.put("pyflakes", "4.1.0");
        BUILTIN_VERSIONS.put("pyparsing", "3.1.2");
        BUILTIN_VERSIONS.put("python-dateutil", "4.0.0");
        BUILTIN_VERSIONS.put("pytz", "2026.6");
        BUILTIN_VERSIONS.put("requests", "2.34.2");
        BUILTIN_VERSIONS.put("six", "1.17.0");
        BUILTIN_VERSIONS.put("tqdm", "4.70.2");
        BUILTIN_VERSIONS.put("tzdata", "2026.6");
        BUILTIN_VERSIONS.put("urllib3", "2.8.1");
        BUILTIN_VERSIONS.put("werkzeug", "3.1.9");
    }

    /** Embedded version of a builtin, or "" when not builtin. */
    public static String builtinVersion(String name) {
        String v = BUILTIN_VERSIONS.get(normalize(name == null ? "" : name));
        return v == null ? "" : v;
    }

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
                return "替代：到 Pip 页「方案」下载 OpenCV 库包（自编译 4.10，装好即可 import cv2）；"
                        + "只做图像读写/缩放/滤镜也可用已预置的 pillow（PIL）。";
            case "lxml":
                return "替代：到 Pip 页「方案」下载 lxml 库包（GitHub）；或用标准库 xml.etree.ElementTree，HTML 解析装纯 Python 的 beautifulsoup4。";
            case "ddddocr":
            case "onnxruntime":
                return "ddddocr 代码已内置，模型包需在 Pip 页下载「ddddocr 模型包」（约 38MB），"
                        + "装好后 import ddddocr 即可识别验证码，"
                        + "DdddOcr(beta=True) 也可直接用（内置的是 int8 量化版 beta 模型）。";
            case "pygame":
                return "替代：pygame 没有 Android 轮子，装不进来（不是 PyNova 不想装）；"
                        + "可用内置 pynova_game 写 pygame 风格小游戏"
                        + "（窗口/矩形/圆/触摸/帧循环子集，非 pygame 本体，"
                        + "见示例页「小游戏接球」），或用 matplotlib 画图保存图片。";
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
        // Fast path (302 hot-path batch 5): most ids reaching
        // here are already normalized (pack ids, dist-info
        // names, meta keys) and the old body still paid trim
        // + toLowerCase + two replace scans, allocating at
        // each step, per row / per file sweep. A name with
        // no trim edge, no cut char past index 0, no '_'/'.'
        // and no char toLowerCase(US) would change (ASCII
        // upper or any non-ASCII) is its own normalize().
        // Fuzz-checked against the body below.
        int len302 = name.length();
        boolean clean302 = len302 > 0
                && name.charAt(0) > ' '
                && name.charAt(len302 - 1) > ' ';
        for (int i302 = 0; clean302 && i302 < len302; i302++) {
            char c302 = name.charAt(i302);
            if (c302 > 127 || (c302 >= 'A' && c302 <= 'Z')
                    || c302 == '_' || c302 == '.'
                    || (i302 > 0 && (c302 == '[' || c302 == '='
                            || c302 == '<' || c302 == '>'))) {
                clean302 = false;
            }
        }
        if (clean302) return name;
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

    /** vc376: one shared requirements.txt line parser for the
     *  terminal, IDE menu and AI tool (they diverged: only the
     *  terminal joined backslash continuations / stripped
     *  --hash, only some stripped tab comments, and the AI tool
     *  dropped markers and version constraints entirely).
     *  Joins continuations, strips full-line and whitespace-#
     *  comments and --hash= options; keeps -r / option lines
     *  for the caller to expand or report as skipped. */
    public static java.util.List<String> requirementLines(String text) {
        java.util.List<String> out = new java.util.ArrayList<>();
        if (text == null) return out;
        String joined = text.replace("\\\r\n", "")
                .replace("\\\n", "");
        for (String raw : joined.split("\n", -1)) {
            String t = raw.trim();
            if (t.isEmpty() || t.startsWith("#")) continue;
            for (int i = 1; i < t.length(); i++) {
                if (t.charAt(i) == '#'
                        && (t.charAt(i - 1) == ' '
                                || t.charAt(i - 1) == '\t')) {
                    t = t.substring(0, i).trim();
                    break;
                }
            }
            if (t.contains("--hash=")) {
                t = t.replaceAll("\\s+--hash=\\S+", "").trim();
            }
            t = t.replaceAll("\\s+", " ").trim();
            if (!t.isEmpty()) out.add(t);
        }
        return out;
    }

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
        byte[] digest = md.digest();
        char[] out = new char[digest.length * 2];
        for (int i = 0; i < digest.length; i++) {
            out[i * 2] = HEX_DIGITS_300[(digest[i] >> 4) & 0xf];
            out[i * 2 + 1] = HEX_DIGITS_300[digest[i] & 0xf];
        }
        return new String(out);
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
                && SHA256_HEX_P.matcher(r.sha256).matches()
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

    // BuildConfig constant: split+parse ran per wheel link /
    // requires-python clause in the index scans (300 batch 3).
    // Callers only read the array.
    private static final int[] PY_VER_300 = parsePyVer300();

    private static int[] parsePyVer300() {
        String[] p = BuildConfig.PY_VERSION.split("\\.");
        return new int[]{Integer.parseInt(p[0]),
                p.length > 1 ? Integer.parseInt(p[1]) : 0};
    }

    static int[] pyVer() {
        return PY_VER_300;
    }

    /** PEP 440 requires_python subset: comma clauses with
     *  >=,<=,>,<,==,!=,~= and .* suffixes. Unknown spec = allow
     *  (fewer restrictions; install still validates the wheel). */
    static boolean requiresPythonOk(String spec) {
        if (spec == null || spec.trim().isEmpty()
                || "null".equals(spec.trim())) return true;
        int[] cur = pyVer();
        for (String clause : spec.split(",")) {
            Matcher m = REQ_PY_CLAUSE_P.matcher(clause);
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
                case "~=":
                    // ~=3.11 means ==3.*, but ~=3.11.1 means
                    // ==3.11.* -- a 3.12 runtime used to pass.
                    ok = cmp >= 0 && cur[0] == maj
                            && (vp.length < 3 || cur[1] == min);
                    break;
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
        // Last three dash segments without split("-") (304
        // hot-path batch 7): this runs per wheel link in the
        // mirror index scan (thousands) and per urls[] entry,
        // and split allocated the whole segment array plus a
        // second array for the py tags. split drops trailing
        // empty segments, so strip trailing dashes first;
        // parts.length >= 5 is then >= 4 dashes in what
        // remains. Empty py-tag segments (leading/trailing
        // dot) never match WHEEL_TAG_P, exactly as split's.
        int stemEnd304 = stem.length();
        while (stemEnd304 > 0
                && stem.charAt(stemEnd304 - 1) == '-') {
            stemEnd304--;
        }
        if (stemEnd304 == 0) return false;
        int platDash304 = stem.lastIndexOf('-', stemEnd304 - 1);
        int abiDash304 = platDash304 < 0 ? -1
                : stem.lastIndexOf('-', platDash304 - 1);
        int pyDash304 = abiDash304 < 0 ? -1
                : stem.lastIndexOf('-', abiDash304 - 1);
        if (pyDash304 < 0
                || stem.lastIndexOf('-', pyDash304 - 1) < 0) {
            return false;
        }
        String pyTag = stem.substring(pyDash304 + 1, abiDash304);
        String abiTag = stem.substring(abiDash304 + 1, platDash304);
        String platTag = stem.substring(platDash304 + 1, stemEnd304);
        if (!"none".equals(abiTag) || !"any".equals(platTag)) return false;
        int[] cur = pyVer();
        for (int tagFrom304 = 0; ; ) {
            int dot304 = pyTag.indexOf('.', tagFrom304);
            String tag = dot304 < 0
                    ? pyTag.substring(tagFrom304)
                    : pyTag.substring(tagFrom304, dot304);
            Matcher m = WHEEL_TAG_P.matcher(tag);
            // PyPy/IronPython wheels do not run on CPython.
            if (m.matches()
                    && !"pp".equals(m.group(1))
                    && !"ip".equals(m.group(1))) {
                int maj = Integer.parseInt(m.group(2));
                if (maj == cur[0]) {
                    if (m.group(3).isEmpty()) return true;
                    int min = Integer.parseInt(m.group(3));
                    // abi=none + platform=any already enforced
                    // above: pure-Python wheel, older cp tag
                    // still runs (same test both branches had).
                    if (min <= cur[1]) return true;
                }
            }
            if (dot304 < 0) break;
            tagFrom304 = dot304 + 1;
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
        // Sentinels (内置/已禁用/库包) are not versions: comparing
        // them as 0 failed every >= and passed every <=.
        if (!Character.isDigit(v.charAt(0))) return false;
        for (String raw : spec.split(",")) {
            String clause = raw.trim();
            if (clause.isEmpty()) continue;
            Matcher m = VERSION_SPEC_CLAUSE_P.matcher(clause);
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
                        ? prefixMatch(v, want)
                        : cmp == 0; break;
                case "!=": ok = prefix
                        ? !prefixMatch(v, want)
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

    /** PEP 440 prefix match: ==1.0.* also matches 1.0a1 /
     *  1.0.post1 (same release segment), ==1.* matches 1a1;
     *  a plain startsWith(want + ".") missed those. */
    private static boolean prefixMatch(String v, String want) {
        if (v.equals(want) || v.startsWith(want + ".")) return true;
        if (!v.startsWith(want) || v.length() <= want.length()) {
            return false;
        }
        char next = v.charAt(want.length());
        return !Character.isDigit(next) && next != '.';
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
        Matcher m = DEP_HEAD_P.matcher(s);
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
        Matcher m = MARKER_ATOM_P.matcher(s.substring(pos[0]));
        if (!m.find()) {
            // Unparseable atom: skip it, allow the dep.
            pos[0] = s.length();
            return true;
        }
        pos[0] += m.end();
        String var = m.group(1);
        // replaceAll("\\s+", " ") only changes an op with a
        // non-space whitespace or a whitespace run; the
        // common "==" / "not in" forms pass through as-is
        // (302 hot-path batch 5, per marker atom).
        String opRaw302 = m.group(2);
        boolean opClean302 = true;
        for (int i302 = 0; i302 < opRaw302.length(); i302++) {
            char c302 = opRaw302.charAt(i302);
            if (c302 == '\t' || c302 == '\n' || c302 == '\u000B'
                    || c302 == '\f' || c302 == '\r'
                    || (c302 == ' ' && i302 + 1 < opRaw302.length()
                            && opRaw302.charAt(i302 + 1) == ' ')) {
                opClean302 = false;
                break;
            }
        }
        String op = opClean302 ? opRaw302
                : opRaw302.replaceAll("\\s+", " ");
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
                // Decorate-sort (300 batch 3): the comparator
                // re-parsed both version keys (3 regexes each)
                // on every one of the O(n log n) comparisons.
                java.util.Map<String, VKey> versKeys300 =
                        new java.util.HashMap<>();
                for (String v300 : vers) {
                    versKeys300.put(v300, versionKey(v300));
                }
                vers.sort((aSort300, bSort300) -> compareVersionKey(
                        versKeys300.get(bSort300),
                        versKeys300.get(aSort300)));
                int scanned = 0;
                for (String ver : vers) {
                    if (PRE_RELEASE_P.matcher(ver).matches()) continue;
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
        Matcher m = WHEEL_LINK_P.matcher(html);
        String bestUrl = null;
        String bestVersion = null;
        boolean bestPre300 = false;
        String bestHash = "";
        while (m.find()) {
            String href = m.group(1);
            String filename = href.substring(href.lastIndexOf('/') + 1);
            if (!wheelTagOk(filename)) continue;
            if (m.group(0).contains("data-yanked")) continue;
            Matcher rp = REQUIRES_PYTHON_ATTR_P.matcher(m.group(0));
            if (rp.find() && !requiresPythonOk(rp.group(1)
                    .replace("&gt;", ">").replace("&lt;", "<")
                    .replace("&amp;", "&"))) continue;
            // wheelTagOk above already proved >= 5 dash
            // segments, so segment 1 is between the first
            // two dashes; split("-") rebuilt every segment
            // per candidate link (304 batch 7).
            int dash1_304 = filename.indexOf('-');
            int dash2_304 = filename.indexOf('-', dash1_304 + 1);
            String ver = filename.substring(dash1_304 + 1,
                    dash2_304);
            if (!wantVersion.isEmpty() && !wantVersion.equals(ver)) continue;
            if (!versionSatisfies(ver, spec)) continue;
            // Skip pre-releases when a stable wheel exists.
            boolean pre = PRE_RELEASE_P.matcher(ver).matches();
            // bestPre tracked, not re-matched per candidate
            // link (300 batch 3); updated exactly where
            // bestVersion is.
            if (bestVersion == null || (bestPre300 && !pre)
                    || (pre == bestPre300 && compareVersion(ver, bestVersion) > 0)) {
                bestVersion = ver;
                bestPre300 = pre;
                bestHash = m.group(2) == null ? "" : m.group(2);
                try {
                    bestUrl = new URL(new URL(url), href).toString();
                } catch (Exception e) {
                    bestUrl = href;
                }
            }
        }
        if (bestUrl == null) {
            Matcher sm = SDIST_LINK_P.matcher(html);
            String sdistUrl = null;
            String sdistVersion = null;
            String sdistHash = "";
            while (sm.find()) {
                if (sm.group(0).contains("data-yanked")) continue;
                Matcher rp = REQUIRES_PYTHON_ATTR_P.matcher(sm.group(0));
                if (rp.find() && !requiresPythonOk(rp.group(1)
                        .replace("&gt;", ">").replace("&lt;", "<")
                        .replace("&amp;", "&"))) continue;
                String href = sm.group(1);
                String filename = href.substring(href.lastIndexOf('/') + 1);
                String stem = SDIST_STEM_P.matcher(filename)
                        .replaceAll("");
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
        Matcher devM = VER_DEV_P.matcher(s);
        if (devM.find()) {
            k.dev = devM.group(1).isEmpty() ? 0
                    : Long.parseLong(devM.group(1));
            s = s.substring(0, devM.start());
            if (k.preRank == 4) k.preRank = 0;
        }
        Matcher postM = VER_POST_P.matcher(s);
        if (postM.find()) {
            k.post = Long.parseLong(postM.group(1));
            s = s.substring(0, postM.start());
            // 1.0.post1.dev1 sits between 1.0 and 1.0.post1:
            // the dev-of-final rank (0) must not stick when a
            // post segment follows; a real pre segment below
            // still overwrites the rank.
            if (k.preRank == 0) k.preRank = 4;
        }
        Matcher preM = VER_PRE_P.matcher(s);
        if (preM.find()) {
            String tag = preM.group(1);
            k.preRank = (tag.equals("a") || tag.equals("alpha")) ? 1
                    : (tag.equals("b") || tag.equals("beta")) ? 2 : 3;
            k.preNum = preM.group(2).isEmpty() ? 0
                    : Long.parseLong(preM.group(2));
            s = s.substring(0, preM.start());
        }
        // Digit runs scanned in place (304 batch 7):
        // split("[^0-9]+") recompiled the regex and boxed
        // every segment into an ArrayList<Long> on every
        // compareVersion (per mirror candidate, per spec
        // clause, per marker atom). Same segments split
        // produced (non-empty digit runs); a run that
        // overflows long is 0, as parseLong throwing was.
        long[] rel304 = new long[4];
        int relN304 = 0;
        for (int i304 = 0; i304 < s.length(); ) {
            char c304 = s.charAt(i304);
            if (c304 < '0' || c304 > '9') { i304++; continue; }
            long val304 = 0;
            boolean over304 = false;
            while (i304 < s.length()) {
                char d304 = s.charAt(i304);
                if (d304 < '0' || d304 > '9') break;
                if (!over304) {
                    int digit304 = d304 - '0';
                    if (val304 > (Long.MAX_VALUE - digit304) / 10) {
                        over304 = true;
                    } else {
                        val304 = val304 * 10 + digit304;
                    }
                }
                i304++;
            }
            if (relN304 == rel304.length) {
                rel304 = Arrays.copyOf(rel304, relN304 * 2);
            }
            rel304[relN304++] = over304 ? 0L : val304;
        }
        k.rel = relN304 == 0 ? new long[1]
                : relN304 == rel304.length ? rel304
                : Arrays.copyOf(rel304, relN304);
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
        Matcher m = SEARCH_SNIPPET_P302.matcher(html);
        while (m.find() && rows.size() < 20) {
            String summary = m.group(3) == null ? "" : unescapeHtml(m.group(3).trim());
            rows.add(new String[]{unescapeHtml(m.group(1).trim()),
                    m.group(2).trim(), summary, ""});
        }
        return rows;
    }

    private static String unescapeHtml(String s) {
        // Every entity starts with '&'; most names/summaries
        // have none and paid six full replace scans (302).
        if (s.indexOf('&') < 0) return s;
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
        return installInternal(name, null, progress, true);
    }

    /** version null/empty installs the latest pure wheel from the source. */
    public List<String> install(String name, String version, Progress progress)
            throws Exception {
        return installInternal(name, version, progress, false);
    }

    private List<String> installInternal(String name, String version,
            Progress progress, boolean upgrade) throws Exception {
        MUTATION_LOCK.lock();
        // vc365 batch5: forceUpgrade was set before the lock,
        // so a concurrent plain install on the same instance
        // could inherit the upgrade bypass (or clear it).
        // Set/restore it only while holding the lock.
        boolean prevForceUpgrade = forceUpgrade;
        forceUpgrade = upgrade;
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
            forceUpgrade = prevForceUpgrade;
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
        // Version switch: drop files the new version no longer
        // ships, plus residue from replaced distributions whose
        // record is not this entry (old pack .so files etc.).
        JSONArray oldFiles = existing == null
                ? null : existing.optJSONArray("files");
        pruneStaleInstallFiles(files, oldFiles,
                sharedFiles(key, null));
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
                        || !endsWithDistInfo300(n)) continue;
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
                    || !endsWithDistInfo300(n)) {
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

    /**
     * Prune files left behind by previous versions of what was
     * just installed. commitStaged only overwrites same-name
     * files, so when a new pack/wheel drops or renames a file --
     * the aiohttp stack went pure-Python for multidict/yarl/
     * frozenlist -- the old native .so stayed in site-packages
     * and Python kept importing the stale extension over the new
     * .py, breaking the fresh install. Three sources of truth
     * for "old files": the previous install record of this same
     * pack/package, the RECORD of any older dist-info of a
     * distribution the new install ships (covers residue whose
     * record was already overwritten or lost), and any .so under
     * a package dir the new install ships that is not in its
     * file list (covers same-version pack rebuilds that dropped
     * the .so, where dist-info dir and RECORD are identical).
     * Files the new install ships are never touched. Old-record
     * files still referenced by other packages/packs are kept,
     * but a replaced distribution's own files are stale even
     * when another pack's record still claims them (the old
     * aiohttp pack claimed multidict/_multidict*.so). Shared
     * chaquopy/ libs are the one exception: several packs
     * genuinely co-own libffi.so and friends. Best-effort:
     * never fail an install that already committed. Returns
     * the number of files deleted.
     */
    private int pruneStaleInstallFiles(List<String> newFiles,
            JSONArray oldRecordFiles, Set<String> shared) {
        int deleted = 0;
        try {
            File root = prefs.sitePackagesDir();
            Set<String> keep = new HashSet<>(newFiles);
            Set<String> stale = new java.util.LinkedHashSet<>();
            if (oldRecordFiles != null) {
                for (int i = 0; i < oldRecordFiles.length(); i++) {
                    String f = oldRecordFiles.optString(i, "");
                    if (!f.isEmpty() && !keep.contains(f)
                            && !shared.contains(f)) {
                        stale.add(f);
                    }
                }
            }
            // Distributions and top-level packages shipped now.
            Set<String> newDistDirs = new HashSet<>();
            Set<String> newDistNames = new HashSet<>();
            Set<String> topDirs = new HashSet<>();
            Set<String> topStems = new HashSet<>();
            for (String f : newFiles) {
                int slash = f.indexOf('/');
                String top = slash > 0 ? f.substring(0, slash) : f;
                if (slash > 0 && !top.endsWith(".dist-info")
                        && !top.equals("chaquopy")) {
                    topDirs.add(top);
                    topStems.add(top);
                } else if (slash < 0 && top.endsWith(".py")) {
                    topStems.add(top.substring(0, top.length() - 3));
                }
                int idx = f.indexOf(".dist-info/");
                if (idx <= 0
                        || slash != idx + ".dist-info".length()) {
                    continue;
                }
                String dir = f.substring(
                        0, idx + ".dist-info".length());
                newDistDirs.add(dir);
                String base = dir.substring(0, idx);
                int dash = base.lastIndexOf('-');
                newDistNames.add(normalize(
                        dash > 0 ? base.substring(0, dash) : base));
            }
            List<File> oldDistDirs = new ArrayList<>();
            File[] children = root.listFiles();
            if (children != null && !newDistNames.isEmpty()) {
                for (File child : children) {
                    String n = child.getName();
                    if (!child.isDirectory()
                            || !endsWithDistInfo300(n)
                            || newDistDirs.contains(n)) continue;
                    String base = n.substring(
                            0, n.length() - ".dist-info".length());
                    int dash = base.lastIndexOf('-');
                    String pkg = dash > 0
                            ? base.substring(0, dash) : base;
                    if (!newDistNames.contains(normalize(pkg))) {
                        continue;
                    }
                    oldDistDirs.add(child);
                    File record = new File(child, "RECORD");
                    if (!record.isFile()) continue;
                    try {
                        for (String line
                                : Io.read(record).split("\n")) {
                            String path = recordFirstField(line);
                            if (path.isEmpty()
                                    || path.startsWith("..")
                                    || path.startsWith("/")
                                    || keep.contains(path)) {
                                continue;
                            }
                            if (path.startsWith("chaquopy/")
                                    && shared.contains(path)) {
                                continue;
                            }
                            stale.add(path);
                        }
                    } catch (Exception ignored) {}
                }
            }
            // Stale native extensions under replaced package
            // dirs (and top-level extension modules): the exact
            // residue that shadows the new pure-Python module.
            for (String top : topDirs) {
                collectStaleSo(new File(root, top), top,
                        keep, stale);
            }
            if (children != null) {
                for (File child : children) {
                    String n = child.getName();
                    if (!child.isFile() || !n.endsWith(".so")
                            || keep.contains(n)) continue;
                    int dot = n.indexOf('.');
                    String stem = dot > 0 ? n.substring(0, dot) : n;
                    if (topStems.contains(stem)) stale.add(n);
                }
            }
            List<File> parents = new ArrayList<>();
            for (String rel : stale) {
                File f = new File(root, rel);
                if (!insideSitePackages(f) || !f.isFile()) continue;
                File parent = f.getParentFile();
                if (f.delete()) {
                    deleted++;
                    deletePycacheFor(f);
                    if (parent != null) parents.add(parent);
                }
            }
            for (File dir : oldDistDirs) {
                // A leftover ghost dist-info otherwise lists a
                // phantom old version forever.
                deleteRecursively(dir);
            }
            parents.sort((a, b) -> b.getPath().length()
                    - a.getPath().length());
            for (File dir : parents) {
                File d = dir;
                while (d != null && !d.equals(root)
                        && insideSitePackages(d)) {
                    if (!d.delete()) break;
                    d = d.getParentFile();
                }
            }
        } catch (Exception ignored) {}
        return deleted;
    }

    private void collectStaleSo(File dir, String relPrefix,
            Set<String> keep, Set<String> stale) {
        File[] children = dir.listFiles();
        if (children == null) return;
        for (File child : children) {
            String rel = relPrefix + "/" + child.getName();
            if (child.isDirectory()) {
                collectStaleSo(child, rel, keep, stale);
            } else if (child.getName().endsWith(".so")
                    && !keep.contains(rel)) {
                stale.add(rel);
            }
        }
    }

    private static void deleteRecursively(File f) {
        if (Io.isSymlink(f)) { f.delete(); return; }
        File[] children = f.listFiles();
        if (children != null) {
            for (File child : children) deleteRecursively(child);
        }
        f.delete();
    }

    /** vc367: install staging/backup dirs live in cache and are
     *  removed in finally blocks, but process death mid-install
     *  (kill, crash, reboot) left pip-stage / sdist /
     *  pip-backup trees of up to hundreds of MB behind
     *  forever -- nothing swept them. Called once at app start
     *  (main process, before any install can be running);
     *  the 30-minute age floor also protects a staging dir a
     *  just-started install created while the sweep runs. */
    static boolean isStaleStaging(String name, long mtime,
                                  long now) {
        if (name == null) return false;
        if (!name.startsWith("pip-stage-")
                && !name.startsWith("pip-backup-")
                && !name.startsWith("sdist-")) {
            return false;
        }
        return mtime > 0 && now - mtime > 30L * 60 * 1000;
    }

    static void sweepStaleStaging(Context ctx) {
        try {
            File[] kids = ctx.getCacheDir().listFiles();
            if (kids == null) return;
            long now = System.currentTimeMillis();
            for (File kid : kids) {
                if (kid.isDirectory()
                        && isStaleStaging(kid.getName(),
                                kid.lastModified(), now)) {
                    deleteRecursively(kid);
                }
            }
        } catch (Exception ignored) {
        }
    }


    // ---------- GitHub native library packs ----------
    // Optional native packs live on GitHub Releases (tag packs-v1);
    // the App downloads, sha256-verifies and unpacks them into
    // site-packages. Shared libs land in chaquopy/lib and are
    // preloaded by YuPyApp before Python starts in the :run process.

    public static final String PACK_BASE_URL =
            "https://github.com/yuezwp-design/PyNova/releases/download/packs-v1/";

    /** {id, display name, file, size bytes, sha256, import hint}
     *  Synced with packs/packs.json (327 packs); scipy-stack
     *  dependency/incompatibility noted in display names. */
    public static final String[][] GITHUB_PACKS = {
            {"ddddocr-models", "ddddocr 模型包（验证码识别必需，按需下载）", "pynova-pack-ddddocr-models.zip", "37851842", "d7d0db95730868d7d517b89798e04c4a1a872b23da0a4b843fb28ee52b79be62", "import ddddocr"},
            {"pandas", "pandas 数据分析（与 scipy 栈不兼容，装栈改用 pandas 3）", "pynova-pack-pandas.zip", "10824073", "77f6be415f7687b3d54a3c27015838bc1eb874ea7a327075a91c137441f39298", "import pandas"},
            {"lxml", "lxml XML/HTML 解析", "pynova-pack-lxml.zip", "2392377", "e4b69808c6e037278ca63d61af99ef6261100246e8087636dc8abb92f431a1e1", "import lxml"},
            {"cryptography", "cryptography 加密", "pynova-pack-cryptography.zip", "1379432", "4b0e3f97d723e43014fc9b294640e504d6c8a6a1bd28e3224497f965b7cccf74", "import cryptography"},
            {"pycryptodome", "pycryptodome 加密", "pynova-pack-pycryptodome.zip", "1621848", "ac1e739b485c8449caf8ff693b5cd0fdf1e2ce74ca719ea72aedb37cbb1ae591", "import Crypto"},
            {"bcrypt", "bcrypt 密码哈希", "pynova-pack-bcrypt.zip", "319753", "9f8eed1a6caa09cf4dba3aad1599a3f75aa0d63dacf9b37ba1be6e88566cdb52", "import bcrypt"},
            {"pynacl", "PyNaCl 加密", "pynova-pack-pynacl.zip", "482939", "f4d5ab39808829452e4c65330ba6747292c172db520b0e5017660d4e4c2ba498", "import nacl"},
            {"pyyaml", "PyYAML YAML 解析", "pynova-pack-pyyaml.zip", "174672", "d2b34195e10d69e9974204b2c26fb8fcc7ba37a5649ee11c473ebc379fbd4887", "import yaml"},
            {"regex", "regex 正则", "pynova-pack-regex.zip", "287671", "3e41d2087330af87fd3208d5d89022f1923ac9fe145c2ebce652c44e6982f10d", "import regex"},
            {"aiohttp", "aiohttp 异步 HTTP", "pynova-pack-aiohttp.zip", "818957", "9d14ee5c31585797406909881bda7ad5401f888b241c3bb865e614e053b06f64", "import aiohttp"},
            {"tornado", "tornado Web 框架", "pynova-pack-tornado.zip", "443859", "fbc798850618ce63a90a5edec4f35780004be08b9b2bbbb64b1149e969085cf5", "import tornado"},
            {"psutil", "psutil 系统信息", "pynova-pack-psutil.zip", "227223", "d9598940564b6e0429b056a5c35574a97b4971f35f800bdafeb2dd7788584e6e", "import psutil"},
            {"greenlet", "greenlet 协程", "pynova-pack-greenlet.zip", "260043", "e09d50f21497035e7f73f3367299ef37f40cd0d5cceb7cc5a0e717860d55abbf", "import greenlet"},
            {"grpcio", "grpcio gRPC 远程调用", "pynova-pack-grpcio.zip", "3824079", "e318e52e5025894e38fd068e2567816c946bcf160ebb6f2a1e9c9ecf973a4bbd", "import grpc"},
            {"zstandard", "zstandard 压缩", "pynova-pack-zstandard.zip", "909070", "e464a81447d2b347836ae31a54bdea9aa9684531d02458019f99a9a16965ac6d", "import zstandard"},
            {"brotli", "Brotli 压缩", "pynova-pack-brotli.zip", "406021", "bd9dc73ee922fe4ba9b6e67814fe4a2181dea5644edc213f58305f3ca70c1c1a", "import brotli"},
            {"pyproj", "pyproj 地理投影", "pynova-pack-pyproj.zip", "6355960", "98e8ee94715a26131200ab8d2720fd92859d6ad6f5809b63997eca36b218d6ec", "import pyproj"},
            {"argon2-cffi", "argon2 密码哈希", "pynova-pack-argon2-cffi.zip", "336806", "16ecc9e3b6888abf14cf18c3a60e85a1dd992f306ecf98c179fed121429d68e8", "import argon2"},
            {"bitarray", "bitarray 位数组", "pynova-pack-bitarray.zip", "116373", "7913d6c48e77ee808faaa8f5f3cd6c3ba22845c2726ae5ccb935f11581ef0cd3", "import bitarray"},
            {"editdistance", "editdistance 编辑距离", "pynova-pack-editdistance.zip", "447928", "1f23f95f38457d1e75e6125f22238c38d2bff175bdaa4eb81d3fc83b95e4825b", "import editdistance"},
            {"ephem", "ephem 天文计算", "pynova-pack-ephem.zip", "1415287", "f313ced73b4413de25cf4f1632ccaa4251d2d780d2c759474a37ce79dd8d069c", "import ephem"},
            {"lz4", "lz4 压缩", "pynova-pack-lz4.zip", "164019", "2a70f603f7be04618e59dd839658e35da9e53dc4a6edb65c1acf90ab3dea291c", "import lz4"},
            {"netifaces", "netifaces 网卡信息", "pynova-pack-netifaces.zip", "12168", "a175ecc53d21cf033e02585a365259e810d761b80a20118920034265e33a5c58", "import netifaces"},
            {"pywavelets", "PyWavelets 小波变换", "pynova-pack-pywavelets.zip", "4293214", "0286615f070fe8bf57dda65e983e9dfffc78f344c0ac42e193e5b4e3d08c869e", "import pywt"},
            {"pyzbar", "pyzbar 条码识别", "pynova-pack-pyzbar.zip", "876142", "8f11959e99bb6fd13147c846e42dc58a94d98a6430097b7788ffb5a307fd5549", "import pyzbar"},
            {"tgcrypto", "TgCrypto Telegram 加密", "pynova-pack-tgcrypto.zip", "42442", "98d490ac60a553f06cb1f58de3ace2a4a3c4e8017ab124a46b2eb3ef0c16a873", "import tgcrypto"},
            {"google-crc32c", "google-crc32c CRC32C 校验", "pynova-pack-google-crc32c.zip", "492744", "9482bad8c447a3d261e94a9170ff6034398f322e0766de9cfb611cdf2cf338bd", "import google_crc32c"},
            {"zope-interface", "zope.interface 接口定义", "pynova-pack-zope-interface.zip", "201350", "23f7a3c481aab688f62835be7cb825ec8314707852c57fe73dc131f971d1413c", "import zope.interface"},
            {"cytoolz", "cytoolz 函数工具", "pynova-pack-cytoolz.zip", "399478", "3f1dd0a3126f9e69fff2076ac465902fa81f061c7849e9b71e95fe69873f6c4c", "import cytoolz"},
            {"ruamel-yaml-clib", "ruamel.yaml.clib YAML 加速", "pynova-pack-ruamel-yaml-clib.zip", "245853", "175e5eab295a53f0ad200cc366695205f0e2860a2e1bb9de6ec62687eff2d4fc", "import ruamel.yaml.clib"},
            {"multidict", "multidict 多值字典", "pynova-pack-multidict.zip", "29875", "c2ed6ac491d5d667414a8341d50a57c77bfbdd7bf86d86422bd24f6c236f7db4", "import multidict"},
            {"yarl", "yarl URL 处理", "pynova-pack-yarl.zip", "150627", "715f9eb2ba1e4452f334f6e263cdf83b971aa44f9f666aaf4f1101aaac442aa7", "import yarl"},
            {"frozenlist", "frozenlist 不可变列表", "pynova-pack-frozenlist.zip", "13409", "4fc0b1ffbb09139c133dc3405da9b1352ac6b821eacc484c2abc93bd219fb18d", "import frozenlist"},
            {"cymem", "cymem 内存管理", "pynova-pack-cymem.zip", "451541", "3b8b8be8d69b54fab52ea5cccf4c9dfc1c52a79f45eae30b6dcc4f4e08703b5c", "import cymem"},
            {"preshed", "preshed 哈希表（spaCy 依赖）", "pynova-pack-preshed.zip", "620403", "f100030617f5f001480493274c847f717985d867742bed2d10b266bf3f5ec3d6", "import preshed"},
            {"murmurhash", "murmurhash 哈希计算", "pynova-pack-murmurhash.zip", "437870", "51d7244fd62d1e5d87a96b47b27aac2cf501f8590cb5ec09b3e9dfa566f364a2", "import murmurhash"},
            {"srsly", "srsly 序列化与文件工具", "pynova-pack-srsly.zip", "1091151", "4ca5182f96b82f0ece33e823d1f7fb9d1079e042f039de6bdd4903984638f3aa", "import srsly"},
            {"astropy", "astropy 天文计算（需先装 scipy 栈）", "pynova-pack-astropy.zip", "9165475", "d10f79700cdab98f8ec5ebe2a0f9b8a9cadac14b3ad7f153b4c4c9c8d9987d90", "import astropy"},
            {"contourpy", "contourpy 等高线", "pynova-pack-contourpy.zip", "267363", "990cb3f55ae799d6f493ff8229e709d70d453fcc5425a1bcff7779098c701e93", "import contourpy"},
            {"kiwisolver", "kiwisolver 约束求解", "pynova-pack-kiwisolver.zip", "697551", "587be8cfd85c2f941141aaab7cf1758aaec5f5ffdd407bf810f6c2e5774f3a81", "import kiwisolver"},
            {"lameenc", "lameenc MP3 编码", "pynova-pack-lameenc.zip", "463316", "5b51d824c5ad3ad6032beaf0afe0ce06c77561efb3a54f14889ff11720b7266d", "import lameenc"},
            {"lru-dict", "lru-dict LRU 缓存", "pynova-pack-lru-dict.zip", "10204", "5e2f0a51de3e20c6555fb06ca3349001b15cc7f585f3c504edfbfb43e6f3f190", "import lru"},
            {"miniaudio", "miniaudio 音频播放与录制", "pynova-pack-miniaudio.zip", "580323", "0995a87bf06099c51bd499757901f6744cceba88948c8ac8bd98341820be550a", "import miniaudio"},
            {"pycocotools", "pycocotools COCO 数据集（mask 与 scipy 栈不兼容）", "pynova-pack-pycocotools.zip", "5788699", "21a44f850584cd284e6f750d60a93f2d8947157510c162773b7162309f55c186", "import pycocotools"},
            {"pycurl", "pycurl HTTP 客户端", "pynova-pack-pycurl.zip", "587781", "6c97e533e1f15f2494d39327d8033b473f3e3f90770e2544539c591009ec5d48", "import pycurl"},
            {"pyerfa", "pyerfa 天文历算", "pynova-pack-pyerfa.zip", "319928", "8ebc0b528efff21bee2a4c74ddf28fc36f984a88702237a2739a953c5cde1efd", "import erfa"},
            {"soxr", "soxr 音频重采样", "pynova-pack-soxr.zip", "185628", "12194c95d9eec2958a4eeb629984722077f2f9e8bd9b9aa64629a24dffd6eb0f", "import soxr"},
            {"typed-ast", "typed-ast AST 语法树解析", "pynova-pack-typed-ast.zip", "185745", "a9a157ffa0e5307125ea51f9be3cac67e711fa6fcd91dce495cea8bd938ee4ca", "import typed_ast"},
            {"aubio", "aubio 音频分析（与 scipy 栈不兼容，装栈后导入会被拦截）", "pynova-pack-aubio.zip", "4962689", "464ec3c5a6d059b9247040057a8f614bd2e4162e8ea4209a3ce105d839b8885b", "import aubio"},
            {"jpegio", "jpegio JPEG 读写（与 scipy 栈不兼容）", "pynova-pack-jpegio.zip", "5094831", "d86df0727908dab92f1888c1a92187d6e932b2bf5a18535ff0d26ef6789a0216", "import jpegio"},
            {"scipy", "scipy 科学计算栈（含 numpy2/matplotlib）", "pynova-pack-scipy.zip", "67865048", "81d8e54f5346bad2a683a20528faf2050a34c126fbd867dfd98ec7661524caba", "import scipy"},
            {"scikit-learn", "scikit-learn 机器学习（需先装 scipy 栈）", "pynova-pack-scikit-learn.zip", "10292269", "69bf57efb7ba0360807b5c32a37157705bffc3aa9b47d3bef3b7028a795baa45", "import sklearn"},
            {"msgpack", "msgpack 序列化", "pynova-pack-msgpack.zip", "111533", "961429129c4d8a2793250b4458a1145b37ab1f5ad4137274f02e2389062b1a6f", "import msgpack"},
            {"orjson", "orjson JSON 解析", "pynova-pack-orjson.zip", "300408", "f4d52fe3fee4eb201dec8f9725039823964838332033091760c8aaca49c4d9ae", "import orjson"},
            {"duckdb", "duckdb 分析数据库", "pynova-pack-duckdb.zip", "20728227", "28217af9f123fc6e67dcc98445069869061a786f8c544298eacddfc31b938579", "import duckdb"},
            {"pyarrow", "pyarrow Arrow 列式数据（需先装 scipy 栈）", "pynova-pack-pyarrow.zip", "21162329", "6a8ab967312b60dd8889148785478b0b32a7598bda96e493e0c123fbc7e4f37c", "import pyarrow"},
            {"polars", "polars 数据帧处理", "pynova-pack-polars.zip", "44864181", "fba725bde3dc768124f4358ed51c682f3473844058c9b62e6527c9929aff891b", "import polars"},
            {"pandas3", "pandas 3 数据分析（需先装 scipy 栈）", "pynova-pack-pandas3.zip", "11683514", "906a5d07a12c4ea932049140636e23d705c9504c172b277f1d1b2ec783a92e35", "import pandas"},
            {"opencv", "OpenCV 计算机视觉（自编译，与 scipy 栈不兼容，装栈后导入会被拦截）", "pynova-pack-opencv.zip", "11578757", "d0c3ffdac1462754435c14bb1cb4a8860890c8f8555f35367112b71fdd80e4e8", "import cv2"},
            {"igraph", "igraph 图计算", "pynova-pack-igraph.zip", "2193540", "cd101b40f7179ecc063a1c4fb099b343551609a7068bbfd6022ab311dd75cf2c", "import igraph"},
            {"pycryptodomex", "pycryptodomex 加密(Cryptodome)", "pynova-pack-pycryptodomex.zip", "1623346", "8cc6b3bcebef3ba7c1cd17416b8eb8557242f3b8f75f0044a913dc955047dcde", "import Cryptodome"},
            {"depthai", "depthai OAK 深度相机", "pynova-pack-depthai.zip", "11062110", "faca65133888a47bc39e3f00a06f8e2d0edc881c58b102681319c0f6027ec21b", "import depthai"},
            {"soundfile", "soundfile 音频读写", "pynova-pack-soundfile.zip", "1727727", "68dac8da194a6827a4b18377b1360ce1e89693809034bc8c5399924d7e8ba0ee", "import soundfile"},
            {"twisted", "twisted 异步网络", "pynova-pack-twisted.zip", "3696577", "ee842c276427abf534645dc40b0b4cb0ce1cd3971cc947e5f3b93b56532cbae9", "import twisted"},
            {"msgspec", "msgspec 序列化", "pynova-pack-msgspec.zip", "195973", "ab652a7c3389f33c19b9d8a17e04cd96d13f128713f909cff4b9dd04f0e113aa", "import msgspec"},
            {"rapidfuzz", "rapidfuzz 模糊匹配", "pynova-pack-rapidfuzz.zip", "1813649", "738af706a65897f491a61fc812db47bfe3b71034741de29ed112aa6ed17ed0fb", "import rapidfuzz"},
            {"ujson", "ujson JSON 解析", "pynova-pack-ujson.zip", "475475", "5ada0cde6173c38f55cee5cfdf708a85d5629258d98c805049ebe47b38072f7c", "import ujson"},
            {"xxhash", "xxhash 哈希计算", "pynova-pack-xxhash.zip", "38742", "7fa923f9f6a8bdda9a2742047ddc07709a071b893354ae6b1da527e35bf68cd5", "import xxhash"},
            {"cbor2", "cbor2 CBOR 序列化", "pynova-pack-cbor2.zip", "405352", "fb14650cf67d6b1733a7eefae62ca36dcdbab641f26aa7f7d6af10c09b43da80", "import cbor2"},
            {"ormsgpack", "ormsgpack MessagePack 序列化", "pynova-pack-ormsgpack.zip", "268109", "3629dba99c38327fe6bbe8aa496c79aa81d020d05181ec920098254dfe1df411", "import ormsgpack"},
            {"tiktoken", "tiktoken 分词计数", "pynova-pack-tiktoken.zip", "1236067", "63253d853e9f932825514c899485a47bf4aee0a5b8f4eb82db8c53869f4807d8", "import tiktoken"},
            {"safetensors", "safetensors 模型权重", "pynova-pack-safetensors.zip", "421435", "5301e85c7e7bda52bd21c421776b285ffa8f75c340846f6a5394b06d1c1f0455", "import safetensors"},
            {"pendulum", "pendulum 日期时间", "pynova-pack-pendulum.zip", "338139", "823b5b77df69d4e380f4be8e83704a26e0ecd67e06a63391bb4edce3b0d254ce", "import pendulum"},
            {"rpds-py", "rpds-py 持久数据结构", "pynova-pack-rpds-py.zip", "312766", "9e4bbf69ca2899fa175df916426510eaf7e2e8e116eaf8378ecbbd8d1be80bf8", "import rpds"},
            {"jiter", "jiter JSON 解析", "pynova-pack-jiter.zip", "273177", "fc79f4de0cdf3d6299dc637f5bad20df77d5d9299451b071ccd9cfab728ce5b0", "import jiter"},
            {"uuid-utils", "uuid-utils UUID 生成", "pynova-pack-uuid-utils.zip", "278463", "615fc65bcd1bc5927de83853d922aa552a5dfaf6e11ca28b46a4eb18a293051b", "import uuid_utils"},
            {"ifaddr", "ifaddr 网卡信息", "pynova-pack-ifaddr.zip", "12405", "1a2c7729047f65f8226bf450ad73eb99a7e7c5cc0bddfcabc6988c41ccbf4f7b", "import ifaddr"},
            {"pycares", "pycares 异步 DNS", "pynova-pack-pycares.zip", "403809", "a1f59ff14610d4363018b4d09cc37a21d2b2996245c4050c6c3f9ee86979c61b", "import pycares"},
            {"pyclipper", "pyclipper 多边形裁剪", "pynova-pack-pyclipper.zip", "545486", "85b744eb11b171afcd6a7d5a37c0f7137121a538f7fbd873c0237f534de05e4a", "import pyclipper"},
            {"pyxirr", "pyxirr 内部收益率", "pynova-pack-pyxirr.zip", "469764", "486f4ee1163157df34781d8adc35508161f0958232195fd74472d43c3c0b20fa", "import pyxirr"},
            {"shapely", "shapely 几何计算", "pynova-pack-shapely.zip", "3655842", "e5b0036bcbe4fe4e97be736ac076e9e672d292707767ee1c8851162ed109b7dd", "import shapely"},
            {"sqlalchemy", "sqlalchemy 数据库 ORM 框架", "pynova-pack-sqlalchemy.zip", "2416537", "21a3852fc62be7a532844102c1bd52b0fa900099ea74ffffd6961ef71592071f", "import sqlalchemy"},
            {"pydantic-core", "pydantic-core 校验核心", "pynova-pack-pydantic-core.zip", "2052449", "dfaca762d2f366b24db6b67d951d75548f861ca153dba387bdfa5ffd033d2b08", "import pydantic_core"},
            {"tokenizers", "tokenizers 分词器", "pynova-pack-tokenizers.zip", "4224091", "783d5d5bd5ab2e0ae6b7390ecad498e447b21330b92dbf2191de179286f74083", "import tokenizers"},
            {"pymupdf", "PyMuPDF PDF 处理", "pynova-pack-pymupdf.zip", "43201004", "58aa408140658e3c7c4d06f991ffc29ee1f3ae9b3bcec53165856fdde9919b3f", "import pymupdf"},
            {"onnxruntime", "onnxruntime ONNX 模型推理", "pynova-pack-onnxruntime.zip", "10880844", "3d03a6641dca6736bbc3e912ec91981739022d0b19f4aa242c2ce9379f420150", "import onnxruntime"},
            {"xgboost", "xgboost 梯度提升（需先装 scipy 栈）", "pynova-pack-xgboost.zip", "3203106", "864c20da27eaf7afc1be6af77e8d4d44d3cc8f1f2d10882725a996a07aab82ab", "import xgboost"},
            {"pyzmq", "pyzmq ZeroMQ 消息队列", "pynova-pack-pyzmq.zip", "1058228", "a61b26221b88fcf126be7ecbee916cb2b7907a3b4571f51887e426005dae8512", "import zmq"},
            {"websockets", "websockets WebSocket 通信", "pynova-pack-websockets.zip", "215871", "66c6fb30185eca9ca1d68cea5710912e304ff2eacd1ce45133faaba290a9d488", "import websockets"},
            {"protobuf", "protobuf 序列化", "pynova-pack-protobuf.zip", "354245", "7e6122e2911e40596670f32486b2b55a6060dffcc59e1ed37c056c545f5ad98b", "import google.protobuf"},
            {"apsw", "apsw SQLite 绑定", "pynova-pack-apsw.zip", "2047747", "7912d7ff7face55df7372d978a972f81727b19b8e8c32dd81f03c861ee046ec7", "import apsw"},
            {"pymongo", "pymongo MongoDB 客户端", "pynova-pack-pymongo.zip", "1177811", "19579e27578db48249ace28b4137a33d0dedb1624cb5737f2db88f279aa7eb6c", "import pymongo"},
            {"selectolax", "selectolax HTML 解析", "pynova-pack-selectolax.zip", "1437991", "544caedc7c991255d2bf1dadbb4f15f2d12ddd7318dc3f2a402f8f43936fda93", "import selectolax"},
            {"curl-cffi", "curl-cffi HTTP 客户端", "pynova-pack-curl-cffi.zip", "3533041", "ca915af72057057b33a6017cc0c5c22ff5b473a84e619bf67d6d5a42738b0b98", "import curl_cffi"},
            {"fiona", "fiona GIS 矢量数据", "pynova-pack-fiona.zip", "12650900", "e3120a45ee8b2af98304b5e15df21e880c0ca90d52028e249e860cb183298140", "import fiona"},
            {"pyogrio", "pyogrio GIS 读写（需先装 scipy 栈）", "pynova-pack-pyogrio.zip", "12308413", "775a6ece536e8352e032d56a495ec0bce1d741d3ccc49d12e5d77f20c98f07a6", "import pyogrio"},
            {"rasterio", "rasterio GIS 栅格（需先装 scipy 栈）", "pynova-pack-rasterio.zip", "16367332", "7657c4c945d721e6a724593d88379887a3fc3925b40cef402a8bbd4ea7cf1b82", "import rasterio"},
            {"gdal", "GDAL 地理数据", "pynova-pack-gdal.zip", "13044358", "bf202a3cbf07071a226c0b11264cdd488c53c6d1bb7ca745f7b925d16589428d", "import osgeo"},
            {"jq", "jq JSON 查询", "pynova-pack-jq.zip", "397684", "ced613eab1666ac3939235736caa39783a099960086e610860b07bf91bfc6899", "import jq"},
            {"psycopg2", "psycopg2 PostgreSQL 客户端", "pynova-pack-psycopg2.zip", "277703", "db4440bf009b7239ee972ab441a4f217dc35222e6408deddb2c154e8ef18aa02", "import psycopg2"},
            {"pysodium", "pysodium 加密", "pynova-pack-pysodium.zip", "358674", "1ed09c26a96c828dd84c2a0fa87b813d6f9ba270cf0267c8541a76048dfff80a", "import pysodium"},
            {"thrift", "thrift RPC 框架", "pynova-pack-thrift.zip", "525221", "47f18dd3bdc6dcbe9c200db511990c4c8b19f32076341b9cb15f153403437c47", "import thrift"},
            {"time-machine", "time-machine 时间模拟", "pynova-pack-time-machine.zip", "29107", "bc97b2b47b52f474096caa2eca756d13940a4f64fd19e6f9ca959ae91d77654d", "import time_machine"},
            {"zeroconf", "zeroconf 局域网发现", "pynova-pack-zeroconf.zip", "1135111", "2a185de487c0cebce3a8dfc164efedde356681ca9442327cc41f849057250681", "import zeroconf"},
            {"python-magic", "python-magic 文件类型", "pynova-pack-python-magic.zip", "1130845", "23f7c64d566c59f7ed4f7e636dbb8ff8dae3606e6927d79f1f6fd304cc8e5c32", "import magic"},
            {"pymssql", "pymssql SQL Server 客户端", "pynova-pack-pymssql.zip", "2429466", "aeda7bffa19c841d69fc9f42d89bede039640ed02c8f74dfec786ce71305ea2e", "import pymssql"},
            {"primp", "primp HTTP 客户端", "pynova-pack-primp.zip", "6047535", "95c3b02281a7f667c4da3a8f611ec58fe581229fdd62dff0b834de9f85226ca7", "import primp"},
            {"coolprop", "CoolProp 热物性（需先装 scipy 栈）", "pynova-pack-coolprop.zip", "6070250", "79bf2ffc0459e4332e3a1158f116d3c1cac6b45ec9f6b0cf3b3298018ace3660", "import CoolProp"},
            {"biopython", "biopython 生物信息（需先装 scipy 栈）", "pynova-pack-biopython.zip", "3087068", "6a1a808dc15d9ed9c64d8bb1ec649c697d367883f5181f686e4b957bcf63dd79", "import Bio"},
            {"faiss-cpu", "faiss-cpu 向量检索（需先装 scipy 栈）", "pynova-pack-faiss-cpu.zip", "6254935", "62ad60f860e64ba04d35c787514990ab4d260564c4abd455b47eaaeeb9eaada9", "import faiss"},
            {"ncnn", "ncnn 神经网络推理（需先装 scipy 栈）", "pynova-pack-ncnn.zip", "3570805", "0ea36d4887a5eb1053ff29c52c50b9378ba051f1cb73069d9239e441a77bf70a", "import ncnn"},
            {"sherpa-onnx", "sherpa-onnx 语音识别", "pynova-pack-sherpa-onnx.zip", "10703229", "090f7960f5d2db106766b7ced2b012eeb69db3d42890f9c171862e2b07e737ac", "import sherpa_onnx"},
            {"tflite-runtime", "tflite-runtime TFLite 推理（需先装 scipy 栈）", "pynova-pack-tflite-runtime.zip", "2690086", "8a6dd083b72ee29178f3e5265aa9d32293a57434e9b6bbf80f7ac199f688c714", "import tflite_runtime"},
            {"av", "PyAV 音视频", "pynova-pack-av.zip", "12122087", "be4669baab5091969eb4260627ff7aeab2c6bb0911dd012a723902810d3737ad", "import av"},
            {"oracledb", "oracledb Oracle 数据库", "pynova-pack-oracledb.zip", "3650956", "483da547f746cfc3e0732609c91dd014d04a3737826b8a94c193e3720a2abda4", "import oracledb"},
            {"spacy", "spaCy 自然语言处理（需先装 scipy 栈）", "pynova-pack-spacy.zip", "14398053", "2d3cd4f111413db5f70a6964e7240aefadae2727f8552c1bc3ed9f693602fc80", "import spacy"},
            {"surrealdb-embedded", "surrealdb-embedded 数据库", "pynova-pack-surrealdb-embedded.zip", "13466437", "40777092a7f748047eed41f21be4c1f551b61ce328258dfb4e9a8a6545d65f43", "import surrealdb_embedded"},
            {"llama-cpp-python", "llama-cpp-python 本地大模型（需先装 scipy 栈）", "pynova-pack-llama-cpp-python.zip", "3018018", "cefe99e00afe9c631a98b1e447f55f2a7bb983782523b3b49ed21a360de9149d", "import llama_cpp"},
            {"blis", "blis 线性代数运算", "pynova-pack-blis.zip", "1600521", "d6d13a82528ca2b9dd90fb0ff2d8df25791df79084dd8a7f158ec930fca580fd", "import blis"},
            {"thinc", "thinc 神经网络层（需先装 blis/pydantic/srsly 包）", "pynova-pack-thinc.zip", "1494070", "3559b03db21d63fdf7669332a3d9b9707f84fd9a06035b4dc84a5e7f857d457d", "import thinc"},
            {"cffi", "cffi C 接口", "pynova-pack-cffi.zip", "260434", "8709b3cb75d50739b6aefb99041f1edec50e151cc0e46afa0395ba025d680f49", "import cffi"},
            {"opaque", "opaque OPAQUE 密码协议（需先装 pysodium 包）", "pynova-pack-opaque.zip", "453799", "508f8982e843109970319bc36a294d2105caca5f3b4fee79ed7f12c50f5c9349", "import opaque"},
            {"jieba", "jieba 中文分词", "pynova-pack-jieba.zip", "19310638", "344e4fa721268cdbbaa79adb9c91c3a28b08b65d0bd7bb73472690e6f77e0b4f", "import jieba"},
            {"networkx", "networkx 图算法", "pynova-pack-networkx.zip", "2142205", "919e71e8ee745fa26f13e438c8534c7946dbc7ac793375f8770b9fca0f873d24", "import networkx"},
            {"sympy", "sympy 符号计算", "pynova-pack-sympy.zip", "6835529", "895654ac89e417aec270c931a99065b1e7799e88f233bad4ca3797b074624df4", "import sympy"},
            {"beautifulsoup4", "beautifulsoup4 HTML 解析", "pynova-pack-beautifulsoup4.zip", "221461", "0697c2be6846dc1f2da871394c954d7883fb3b5606066b4746517b336935355f", "import bs4"},
            {"openpyxl", "openpyxl Excel 读写", "pynova-pack-openpyxl.zip", "268947", "d2056b0e7e0f9467ecaf7a00c74dd1d9af742d02a2a751d0120a8e129341b98a", "import openpyxl"},
            {"xlsxwriter", "xlsxwriter Excel 写入", "pynova-pack-xlsxwriter.zip", "194569", "2e66bfaa78d77319209546d379e132b59592c7bace4a52d31e4f153d691f5eaf", "import xlsxwriter"},
            {"python-docx", "python-docx Word 读写（需先装 lxml 包）", "pynova-pack-python-docx.zip", "298536", "7bfb73128714f79ff2d3332d77dba0c6796687ab7d4bcf3efcb4b3f2b8c9509a", "import docx"},
            {"python-pptx", "python-pptx PPT 读写（需先装 lxml 包）", "pynova-pack-python-pptx.zip", "518337", "0f610ff8a8f399c023f7990b72f7fe31e7ba74992809c327b9e104e69eb47612", "import pptx"},
            {"reportlab", "reportlab PDF 生成", "pynova-pack-reportlab.zip", "2017595", "53fb57b84514c3861ebb13318c29d5d9f278cf88369000394334aa790b67cd5f", "import reportlab"},
            {"qrcode", "qrcode 二维码生成", "pynova-pack-qrcode.zip", "68622", "03ad3ddcdcde0c60ecfba73cb3009cdfb1dbc7f2fdd7a83b8ddd58e07064b2c2", "import qrcode"},
            {"pyotp", "pyotp 一次性密码", "pynova-pack-pyotp.zip", "17374", "dc2437616dcf62899b7bf50894a2adf1c5b172e03bd10dec4f51fb9587edfcb5", "import pyotp"},
            {"faker", "faker 假数据生成", "pynova-pack-faker.zip", "2081735", "ae13fae23eb6dc172a9ddb261ce5b97d6b37333bcdaeeba6602f8954ad1aeb0b", "import faker"},
            {"httpx", "httpx HTTP 客户端", "pynova-pack-httpx.zip", "369835", "11698db3b65eefea3a7a3cbd14a238e484f5a01775bf1e6b2ad2650042f1c341", "import httpx"},
            {"pydantic", "pydantic 数据校验（需先装 pydantic-core 包）", "pynova-pack-pydantic.zip", "567877", "573d8cc7e269ae27e1c13c2b8d324d1ee1db8f5a1f21dd70cb22c5337172412f", "import pydantic"},
            {"fastapi", "fastapi Web 框架（需先装 pydantic 包）", "pynova-pack-fastapi.zip", "526743", "df6a7a665d1841b0476e3b31f186151259e1c90ed4e7d1ec2693a010cf55dbcf", "import fastapi"},
            {"django", "django Web 框架", "pynova-pack-django.zip", "8520687", "320a193dfd9266f7c6a0f40721e282b97ca226c36e5085e30997484e0c239f6d", "import django"},
            {"plotly", "plotly 交互图表", "pynova-pack-plotly.zip", "10211764", "cce1e2b444f3c1d09096773b3e1a36e9f39199ce75b6e51f7cd0562ebec7ffcc", "import plotly"},
            {"pypdf", "pypdf PDF 读写", "pynova-pack-pypdf.zip", "441183", "d39d7224f8132ea6f37a4b159895841921e30b9d6464f4bae34458a55a4ebd23", "import pypdf"},
            {"tabulate", "tabulate 表格格式化", "pynova-pack-tabulate.zip", "39814", "932d9627d82ea8837ee115829f7f599f98b0f3cad3d4158235f7f59df8e0c4a7", "import tabulate"},
            {"rich", "rich 终端美化", "pynova-pack-rich.zip", "1670895", "30a2af25d1413a6fb443d06c713df8306e2f5bf1b82ec3c455c01c30cd6f6d36", "import rich"},
            {"loguru", "loguru 日志", "pynova-pack-loguru.zip", "69409", "f6eb29200c313578f3a3ad8b44b02b7c7746d416587b873c9a64772dc05f9a3e", "import loguru"},
            {"redis", "redis 客户端", "pynova-pack-redis.zip", "752147", "a7cc7a4cb00008e7e8aca87f8c2849f71c21525dab99d4ecabf99110f0646db8", "import redis"},
            {"paho-mqtt", "paho-mqtt MQTT 客户端", "pynova-pack-paho-mqtt.zip", "77202", "fc61ffd76bada41c14afad49e11979a6443016711c24a0d7d7b7f566bc30d599", "import paho.mqtt.client"},
            {"paramiko", "paramiko SSH 客户端（需先装 cryptography/cffi 包）", "pynova-pack-paramiko.zip", "372559", "95c52d753867be5d52324cb8135660a61fc436813b51a032804a091b9a7d5eb4", "import paramiko"},
            {"scapy", "scapy 网络包处理", "pynova-pack-scapy.zip", "2762122", "cc93c348b3952bd4ce72e971de5cac9f0df217728b89e5201f37a66829afc47e", "import scapy"},
            {"seaborn", "seaborn 统计绘图（需先装 scipy 栈和 pandas 3）", "pynova-pack-seaborn.zip", "294914", "949a940f2cdc450f9437ccacaf514be5aed471776142f76f4716cb09293d148f", "import seaborn"},
            {"nltk", "nltk 自然语言工具（需先装 regex 包）", "pynova-pack-nltk.zip", "2077046", "091d6a599cc6884ac0a1802bdf13d439bf7f02f1c4d7a25a2cc09f8c15660007", "import nltk"},
            {"uvicorn", "uvicorn ASGI 服务器", "pynova-pack-uvicorn.zip", "127096", "7f6b78f81a4ec2dd4bdf080a6ece7fcee2878d0c84b3fb1ee9d3977c14bf1efe", "import uvicorn"},
            {"aiofiles", "aiofiles 异步文件", "pynova-pack-aiofiles.zip", "14668", "fb59362ce92aa87566c6b952fd545e66a253cd656bc163fe9a497a118f9f3312", "import aiofiles"},
            {"pydantic-settings", "pydantic-settings 配置（需先装 pydantic 包）", "pynova-pack-pydantic-settings.zip", "108299", "ee46e76e2a01714a344226310b70f914e55a61d0d8fc6656bbe120706cc796b7", "import pydantic_settings"},
            {"pyjwt", "PyJWT JWT 令牌", "pynova-pack-pyjwt.zip", "33860", "2c44e627076255afb7aad25bf1db7073b2a1fa477f1b1c35a8a002b53d8fbab0", "import jwt"},
            {"flask-cors", "flask-cors 跨域", "pynova-pack-flask-cors.zip", "16692", "3e3b072cb85f7f829be6862daef2a1e2780d5c048fa720ea8236f7eba917245d", "import flask_cors"},
            {"pymysql", "PyMySQL MySQL 客户端", "pynova-pack-pymysql.zip", "46892", "c24c0c8ec9003f16076d0d49a809957b151957b7afc7591954d01f13a3c129f0", "import pymysql"},
            {"boto3", "boto3 AWS 云服务 SDK", "pynova-pack-boto3.zip", "17961678", "a9cf6a88eec0bdea3acef575fa491e610423d669365b150a1c1292df6c371520", "import boto3"},
            {"openai", "openai API 客户端（需先装 pydantic/httpx/jiter 包）", "pynova-pack-openai.zip", "3009560", "08607b82678fb322f36c6271ab86adcaa30fc544e80ee07d9ded2f00a820cc2e", "import openai"},
            {"imageio", "imageio 图像读写", "pynova-pack-imageio.zip", "328689", "df41d3c8166148a528f4063ad12acc35224c61f3297eb8af9b2f94979a61b4cf", "import imageio"},
            {"mutagen", "mutagen 音频标签", "pynova-pack-mutagen.zip", "195706", "d98daa7b56a84beed22cd92acbda7535c4521436f486556408b47630c4d329c7", "import mutagen"},
            {"py7zr", "py7zr 7z 压缩（需先装 pycryptodome/cffi 包）", "pynova-pack-py7zr.zip", "74655", "f1b7ff372fb317ccd6ef119a5a963443399729487a40bc22bf33fb5ede226125", "import py7zr"},
            {"feedparser", "feedparser RSS 解析", "pynova-pack-feedparser.zip", "92298", "daff5d627ca0f874393aceab0399fb95c6c1a1abefa926603bed3f9554661795", "import feedparser"},
            {"xmltodict", "xmltodict XML 转字典", "pynova-pack-xmltodict.zip", "14959", "a03e9ce548bd263cc1652a703141441d3589f5e67f3e0c2d2603781645efd042", "import xmltodict"},
            {"pdfplumber", "pdfplumber PDF 文本提取", "pynova-pack-pdfplumber.zip", "6652275", "819e985e41dcc67c567b2ee5862e0d73c83c14cea7a2084e49b4baab8fd483c9", "import pdfplumber"},
            {"xlrd", "xlrd Excel 读取", "pynova-pack-xlrd.zip", "96555", "361564b7a7cfba4182640690b77b62dfc0007f22804d5b74cca53ec3f6f1ddf9", "import xlrd"},
            {"optuna", "optuna 超参优化（需先装 scipy 栈和 sqlalchemy 包）", "pynova-pack-optuna.zip", "806947", "8b336318146b72a5be92f7ce0bcc04bfb702d32b5e9c42df7b7f0301edaf2f16", "import optuna"},
            {"apscheduler", "APScheduler 定时任务", "pynova-pack-apscheduler.zip", "83727", "37e60d89288adfcad2152e05b8a9d8de6225280837ee71bdc29bbd6377e0c34e", "import apscheduler"},
            {"arrow", "arrow 日期时间", "pynova-pack-arrow.zip", "68797", "8805f8ae26dd16d05957cc3da9dda87664e1f07a5c5967e5f6dcda8e20e70e72", "import arrow"},
            {"celery", "celery 任务队列", "pynova-pack-celery.zip", "1708056", "d2806b5d4f0e452b4d1abecf9edfc8f30fe92322bb1cb641f1ff3065cfe2b9f6", "import celery"},
            {"dask", "dask 并行计算（需先装 pyyaml/tokenizers 包）", "pynova-pack-dask.zip", "1603856", "106ef0804521123e29e5a7a309168918861ddc0c87c79988aabad1111e13ab76", "import dask"},
            {"imbalanced-learn", "imbalanced-learn 不平衡学习（需先装 scipy 栈和 scikit-learn 包）", "pynova-pack-imbalanced-learn.zip", "262012", "49561b3878d0abd32fe727701af4fa6117cdbc0528ac38701c79e5edb44d4b96", "import imblearn"},
            {"sacremoses", "sacremoses 分词工具（需先装 regex 包）", "pynova-pack-sacremoses.zip", "867756", "5dc1f285b43f5bc7b231648f2cf91e888e045b14d59d7019ce6d014d183c4055", "import sacremoses"},
            {"deep-translator", "deep-translator 翻译（需先装 beautifulsoup4 包）", "pynova-pack-deep-translator.zip", "42285", "f170cac6868165956d619a8966f5f19d8d8ed520e9455a1323c9a883864c5a8b", "import deep_translator"},
            {"peewee", "peewee 轻量 ORM 框架", "pynova-pack-peewee.zip", "194532", "8de699642a9f543dd0291754e06dc149b89c4a4d2e9347fe39b77a0170fb3dbf", "import peewee"},
            {"tortoise-orm", "tortoise-orm 异步 ORM", "pynova-pack-tortoise-orm.zip", "364127", "72f1d4935ca7fb513eb77bdac6eebf2bb2f8dd7ddcd3b3ae409e017b6b91bc70", "import tortoise"},
            {"elasticsearch", "elasticsearch 客户端", "pynova-pack-elasticsearch.zip", "1284720", "21b1ba29edbd2d03e1c01f948f4b4c28c00289e43b5d41b33f02b3ac1169b82f", "import elasticsearch"},
            {"neo4j", "neo4j 图数据库客户端", "pynova-pack-neo4j.zip", "390684", "1c3f8016847bad732a0d9709a7d924c6fb67a48ab010b311713661f8ec3a59cf", "import neo4j"},
            {"fpdf2", "fpdf2 PDF 生成", "pynova-pack-fpdf2.zip", "360586", "727df06d5fa7f5091f7384530904a5427b59f075bef932b4d54abb8307cdcbdb", "import fpdf"},
            {"typer", "typer CLI 框架（需先装 rich/pydantic 包）", "pynova-pack-typer.zip", "139252", "5f05efde0b35418be157ba76a87cbd820e3569d97bfd940a191ae73e7793f82e", "import typer"},
            {"textual", "textual 终端 UI（需先装 rich 包）", "pynova-pack-textual.zip", "834109", "bb9f68954dddcebb882478ab36d0488309bdb054d99c111290f072336eb52b3b", "import textual"},
            {"sentry-sdk", "sentry-sdk 错误监控", "pynova-pack-sentry-sdk.zip", "482897", "dd780bb2d1dfd79ac4900c3d35d2b34d4e8db1254392eb1d1f0cc2962503370a", "import sentry_sdk"},
            {"geopandas", "geopandas 地理数据（需先装 scipy 栈/pandas3/shapely/pyproj/pyogrio 包）", "pynova-pack-geopandas.zip", "368890", "7cb2b1a3488dffe7052e0ee781b37d97e3daff8950e67dc190ab9696793a76e8", "import geopandas"},
            {"yfinance", "yfinance 股票数据（需先装 scipy 栈/pandas3/beautifulsoup4/curl-cffi/lxml/peewee/protobuf/websockets 包）", "pynova-pack-yfinance.zip", "165699", "2b9dfab409f98e57a2e05de2632f7bc3facc0f2cd38154930e8f466cdb5b2628", "import yfinance"},
            {"altair", "altair 声明式图表", "pynova-pack-altair.zip", "934807", "94405cb6fded4a79bf809c2653cd6d35b6785a5d8414f3a03f8af2ca1872f3a1", "import altair"},
            {"flask", "flask Web 框架", "pynova-pack-flask.zip", "356750", "813a88d6c594f3f6cc56ac0e7bbaf8cbd3d0b203f124a5baab7a252473433a11", "import flask"},
            {"starlette", "starlette ASGI 框架", "pynova-pack-starlette.zip", "216100", "379bb4ddb6cec6aae36c81f67e97cb9a7637c956bedbfe3fdcb02948019212bf", "import starlette"},
            {"jsonschema", "jsonschema JSON 校验（需先装 rpds-py 包）", "pynova-pack-jsonschema.zip", "203315", "842c68d88c54946c5f32d98c88143ff092bf95148093c759b38bd848f8ddcbc7", "import jsonschema"},
            {"marshmallow", "marshmallow 对象序列化校验", "pynova-pack-marshmallow.zip", "53724", "73f66495a19d1c7e4cb9508ed1f1b55c3c233e682ec14dc0d081f14f2b7f2fb2", "import marshmallow"},
            {"attrs", "attrs 类定义", "pynova-pack-attrs.zip", "67548", "0b20d7d7a97d784eb75ddad80d915e39aefee7781ddfc91528020589830c5fe3", "import attr"},
            {"cachetools", "cachetools 缓存", "pynova-pack-cachetools.zip", "19843", "a6ca8e85394995cac0a4f90407dd2bb35dcdd6868390b22900174732f8d6f75f", "import cachetools"},
            {"sortedcontainers", "sortedcontainers 有序容器", "pynova-pack-sortedcontainers.zip", "29575", "280a78c667de70a0b4dae344801d7ee9e578169b0545c9fef808c9ed3d3b630b", "import sortedcontainers"},
            {"diskcache", "diskcache 磁盘缓存", "pynova-pack-diskcache.zip", "45631", "4cd865830d780de2afbbec5f4a7db83dd6ca2e1bccac9340116b0a986a027575", "import diskcache"},
            {"joblib", "joblib 并行/缓存", "pynova-pack-joblib.zip", "328492", "a4335c07e84945142add9ca129ef4bae2b3bccbdfdb4e121da3b7b3d0b267367", "import joblib"},
            {"dill", "dill 序列化", "pynova-pack-dill.zip", "120019", "f1b005b8a4025dece4d156be925f0e4adaf0772479bd085669ae8de3ec92cbe9", "import dill"},
            {"fire", "fire CLI 生成", "pynova-pack-fire.zip", "127543", "33feb8ed52c0f7d419bb1c882f3d06970ab97493e4ecc3c58699d6bb7bc70721", "import fire"},
            {"python-socketio", "python-socketio 实时通信", "pynova-pack-python-socketio.zip", "256154", "7e61e9d9b548affbb77b6a723af8c420d27bf83d0856e627107705ae141cd6ea", "import socketio"},
            {"waitress", "waitress WSGI 服务器", "pynova-pack-waitress.zip", "56232", "1c0b0f4f4325237333063f6f8b2d5ae113d28f496d5152a824227d9258f67d0e", "import waitress"},
            {"bottle", "bottle 微框架", "pynova-pack-bottle.zip", "104846", "2718cb8ee023ec37f3a76315a9c313bb518729e4d85c235d6887f464916cd269", "import bottle"},
            {"falcon", "falcon Web 框架", "pynova-pack-falcon.zip", "338472", "6ceec597b6d2122e10b9555b807765b35a8699aba24b89f55dc7eabb112d6385", "import falcon"},
            {"pygal", "pygal SVG 图表", "pynova-pack-pygal.zip", "189834", "44276489a98a0eab14a02ad1ecd4e03a303733a5ee00709e4a7831b768d7dfc2", "import pygal"},
            {"pyecharts", "pyecharts 图表", "pynova-pack-pyecharts.zip", "608997", "132af850a3bf750123511ec94d1269bd2c937ac0b673a7429d328f9423d39eb3", "import pyecharts"},
            {"base58", "base58 编码", "pynova-pack-base58.zip", "5919", "db829ca23b8cade21915cd1434286b833656895de8f8f4fe23e2622f3a254bea", "import base58"},
            {"mnemonic", "mnemonic 助记词", "pynova-pack-mnemonic.zip", "92701", "d99ae315e9328aa79aea4536381b67daaa824ff6fb292572da6da75d90f5c0ce", "import mnemonic"},
            {"ecdsa", "ecdsa 椭圆曲线签名", "pynova-pack-ecdsa.zip", "151608", "5e05131033ef9b37f8d8ab928da4df65e7b5663f397c5766ff9bc25f84e508b7", "import ecdsa"},
            {"shortuuid", "shortuuid 短 UUID", "pynova-pack-shortuuid.zip", "10529", "59948b1dd8ebefe95962e2bf4f8565a8dae288eec6c7a82827fdc4be59cf7a5d", "import shortuuid"},
            {"nanoid", "nanoid ID 生成", "pynova-pack-nanoid.zip", "5844", "5433e694cb9957508ccc32ceea98c3e80ab5daed59bd9f1909d8697ea7a7cb69", "import nanoid"},
            {"hashids", "hashids ID 编码", "pynova-pack-hashids.zip", "6556", "e284ed3e8960a85854653fac79dea7b95db2cc7ddaf8017c8095baeadb4b658b", "import hashids"},
            {"pandera", "pandera 数据校验（需先装 scipy 栈/pandas3/pydantic 包）", "pynova-pack-pandera.zip", "695062", "228651620caa41cee752671a0a5e7c7570509cc5ac82db7de79e851a19991938", "import pandera"},
            {"anthropic", "anthropic Claude API 客户端（需先装 pydantic/jiter 包）", "pynova-pack-anthropic.zip", "3695417", "09678c804f216b18e8ad8763ecca8892d2a93437be2dcf8c34f33953b7a847cb", "import anthropic"},
            {"groq", "groq 大模型 API 客户端（需先装 httpx/pydantic 包）", "pynova-pack-groq.zip", "308764", "dc034c0b392a180ef5080b9544d26bbcaca3ff88441161a37906a55887bea410", "import groq"},
            {"huggingface-hub", "huggingface-hub 模型仓库（需先装 pyyaml 包）", "pynova-pack-huggingface-hub.zip", "961981", "fb7ef270f0bb5c51454b5b6a763748a988a92d25b4aaa3f0f8cdb7decd9261e8", "import huggingface_hub"},
            {"structlog", "structlog 结构化日志", "pynova-pack-structlog.zip", "73764", "d1f4c8283ad93bc30830edd12dc850e932ea0d6fe1d92464c7fda0db7bcd7140", "import structlog"},
            {"prometheus-client", "prometheus-client 指标", "pynova-pack-prometheus-client.zip", "68529", "20c34e66d81c8611f9bf2494cff479e25fe282b433338a0d8749558d8ec362f3", "import prometheus_client"},
            {"opentelemetry-api", "opentelemetry-api 可观测", "pynova-pack-opentelemetry-api.zip", "66146", "2317b72d311f808d8c46c3c44ed058cb328781b1cba9fa38ae4fe860595c8b9b", "import opentelemetry"},
            {"prompt-toolkit", "prompt-toolkit 终端交互", "pynova-pack-prompt-toolkit.zip", "721916", "5e13ee9b77ed044065551c03f24f752054754fe61ca1c1f664787726de892401", "import prompt_toolkit"},
            {"questionary", "questionary 交互提问（需先装 prompt-toolkit 包）", "pynova-pack-questionary.zip", "36753", "19a23473f2922dca789698d8618883f4e92893f46895134b43c42c707ea4adab", "import questionary"},
            {"colorama", "colorama 终端颜色", "pynova-pack-colorama.zip", "25335", "32f85a9c0979d1c7cb8ca47560c7d41b5bf55177ede81324193c922d50fa3629", "import colorama"},
            {"tqdm", "tqdm 进度条", "pynova-pack-tqdm.zip", "80326", "b318ad3d72aa3e7b28e1fd83b80bc2eae7a0b3e3493e28f3e81471c1f18a04a5", "import tqdm"},
            {"cattrs", "cattrs 结构转换（需先装 attrs 包）", "pynova-pack-cattrs.zip", "74843", "f017ad7f3b504044873e729b9f78cb3f2fcc2f17e0854f7a4b2238c82a048e94", "import cattrs"},
            {"dacite", "dacite dict 转 dataclass", "pynova-pack-dacite.zip", "16973", "5041c869e0df6d3c6016cc5eb2bc339f600fb36cd1dc51e7b4a71540decad41e", "import dacite"},
            {"cerberus", "cerberus 数据校验", "pynova-pack-cerberus.zip", "30567", "9bbbea3c2ba05a1a0cbb0ec42add77ae42f2d19a5dc564f20eb249182f6f8972", "import cerberus"},
            {"voluptuous", "voluptuous 数据校验", "pynova-pack-voluptuous.zip", "31931", "004cfd5137f139cd8dc8046aff5b66e3c0f85dc22a22cfa806e9d7364d2b5e01", "import voluptuous"},
            {"jsonpath-ng", "jsonpath-ng JSONPath 查询", "pynova-pack-jsonpath-ng.zip", "85212", "b6bad9bd29089a21b56b610e7704639afe2f1a0114792cdb4665c16f026d2baa", "import jsonpath_ng"},
            {"jmespath", "jmespath JSON 查询", "pynova-pack-jmespath.zip", "20419", "26941b0b99ebbc8ad5f02a0ad4cd3c3c2bb68cf5a89286185c7beccc574f2dd0", "import jmespath"},
            {"python-slugify", "python-slugify URL 别名生成", "pynova-pack-python-slugify.zip", "95690", "dfd70c2be52c9d0f50681302f05bc8d23ae8d4e014808f9f2b25f54bbbf2f7a3", "import slugify"},
            {"unidecode", "unidecode 转 ASCII", "pynova-pack-unidecode.zip", "235837", "b534d7b3b574f20608ff6fd70a86f737a7ca75f227e832301219f45a7b254508", "import unidecode"},
            {"textblob", "textblob 文本处理（需先装 nltk/joblib/tqdm 包）", "pynova-pack-textblob.zip", "650571", "5792b3e9e507e06747cdd3c17186642c828800d46db7aa84df8fd5307b85a787", "import textblob"},
            {"vaderSentiment", "vaderSentiment 英文情感分析", "pynova-pack-vaderSentiment.zip", "125950", "37de35caa9fe94fbd763659501c39932bbbb6608217ebcf56ca575e8c0be8c44", "import vaderSentiment"},
            {"whoosh", "whoosh 全文搜索引擎", "pynova-pack-whoosh.zip", "468790", "4241fa2ca9bd04c72efca25e75bf1c40860e74e9fcd1ea9920487fb9ba506fd4", "import whoosh"},
            {"black", "black 代码格式化", "pynova-pack-black.zip", "333981", "a38cb240ad1f6e6a13129809e1f5d3ea8588a556c28bf6bd7a8942b80836d30d", "import black"},
            {"isort", "isort import 排序", "pynova-pack-isort.zip", "110144", "3d03303a2d93efc0177caf6e9057f2397175bd9fccb5b3dae00d51b0c074b654", "import isort"},
            {"invoke", "invoke 任务执行", "pynova-pack-invoke.zip", "160958", "7e66dc251c169ac4a5ddcfbe366749a541e047e968efec6be91587fefd81a068", "import invoke"},
            {"fabric", "fabric SSH 自动化（需先装 paramiko/invoke/bcrypt/cffi/pynacl 包）", "pynova-pack-fabric.zip", "175482", "3a71511d806f513c37af0d46c63d370ffaae3013a6d774694ed0fd063548f6a3", "import fabric"},
            {"minio", "minio 对象存储（需先装 argon2-cffi/pycryptodome/cffi 包）", "pynova-pack-minio.zip", "93751", "5f2d512a3dbbe8d8cf5231b50f19794c1cdc0c07c1a97ab8e37d4d437d4203c1", "import minio"},
            {"passlib", "passlib 密码哈希", "pynova-pack-passlib.zip", "307305", "aedafb95bc36dfb782c01c301c2bcc1a5061e64de7c15dd74fa5e4af5e8e38b9", "import passlib"},
            {"authlib", "authlib OAuth 认证（需先装 cryptography/cffi 包）", "pynova-pack-authlib.zip", "244473", "4f339fd84ba8f3a885d26504bb45d9d3eca09bae57f44592caaedb1ec44d4f0c", "import authlib"},
            {"stripe", "stripe 支付 API", "pynova-pack-stripe.zip", "2923605", "52f7ac1933bf271f33926ad7f8c6a13339f80859c9980a79da3b987a0f58be66", "import stripe"},
            {"twilio", "twilio 短信 API（需先装 aiohttp/pyjwt/attrs 包）", "pynova-pack-twilio.zip", "2551869", "e4d8b4113d6a7dc5876869ea8c036fc4462075bbe6ea289b010b8bf0572212f0", "import twilio"},
            {"notion-client", "notion-client Notion API 客户端（需先装 httpx 包）", "pynova-pack-notion-client.zip", "23092", "e44fc403ff71dfeaf0cc89cf46e2bb250f8a280a42686386a6c3ff3b4df30363", "import notion_client"},
            {"tenacity", "tenacity 重试", "pynova-pack-tenacity.zip", "32310", "cac5e6de6243af4cfa9532b4e549eaf9e560fedd5fad8d1b0380eb1752f36eed", "import tenacity"},
            {"schedule", "schedule 定时任务", "pynova-pack-schedule.zip", "12220", "ae0b5fc77e76fa2cac044c71d7264c698356b49b553b13dce0f95bab01dc9ec0", "import schedule"},
            {"pypinyin", "pypinyin 汉字拼音", "pynova-pack-pypinyin.zip", "855311", "30f968d0f4eac12a00d77a4960a8e14bec132cd45923046f275851318db111ad", "import pypinyin"},
            {"zhconv", "zhconv 繁简转换", "pynova-pack-zhconv.zip", "189491", "c38eacb4c9f2d4cbb27a579fc46bba2b16c439a1dc77b766a849309ac55b5e95", "import zhconv"},
            {"cn2an", "cn2an 中文数字转换", "pynova-pack-cn2an.zip", "365164", "77ab1146caf221f5a74e7dbf9f4fd2b6f00be208456294e9bcdfa2d3ee12993a", "import cn2an"},
            {"ccxt", "ccxt 交易所接口（需先装 aiohttp/cryptography/cffi/pycares 包）", "pynova-pack-ccxt.zip", "5802536", "2ad43963e46fd045815899787598671bbdb59fe474d0654bb53844dfcc089d71", "import ccxt"},
            {"tushare", "tushare 股票数据（需先装 scipy 栈/pandas3/beautifulsoup4/lxml 包）", "pynova-pack-tushare.zip", "319307", "e15576bbefc05e39c84484b6e8b2fd917355623841ea18b2c6964f5efa7c75bf", "import tushare"},
            {"baostock", "baostock 股票数据（需先装 scipy 栈/pandas3 包）", "pynova-pack-baostock.zip", "52424", "00064a4e26343e0ad1ccbe15dc1e1ba807d997c7b98d873b244ea631d068b247", "import baostock"},
            {"sqlmodel", "sqlmodel 数据库 ORM 框架（需先装 sqlalchemy/pydantic 包）", "pynova-pack-sqlmodel.zip", "32789", "635b742fed06774a680bbb177a8af31ec3061e90a0e40d6640f8c75ecfe94b6a", "import sqlmodel"},
            {"alembic", "alembic 数据库迁移（需先装 sqlalchemy 包）", "pynova-pack-alembic.zip", "351936", "9346400f030a5616ac22afb7826586768fd2869dc87a6cfc230484b61f2e2926", "import alembic"},
            {"motor", "motor MongoDB 异步客户端（需先装 pymongo 包）", "pynova-pack-motor.zip", "74996", "1ee055c9cb73f0517088952f16b120e6eb4d17f826b7a110d9ada9efc5951fca", "import motor"},
            {"aiomysql", "aiomysql MySQL 异步客户端（需先装 pymysql 包）", "pynova-pack-aiomysql.zip", "71834", "1345382a510d25000d3dffe8789a3834fddf62e55713e87d2583634243c4c40f", "import aiomysql"},
            {"quart", "quart 异步 Web 框架（需先装 aiofiles 包）", "pynova-pack-quart.zip", "323175", "2662e23504bd7efa75e74e0ba0b0903216fb15b225f4ca3b327f56088fd08cde", "import quart"},
            {"bokeh", "bokeh 交互图表（需先装 scipy 栈/tornado/pyyaml 包）", "pynova-pack-bokeh.zip", "7337355", "b41e5537ddc66e0e78bf37a29ce63cd0c0c4f5b536755d76779cb705d951a598", "import bokeh"},
            {"dash", "dash 数据可视化应用（需先装 plotly/pydantic 包）", "pynova-pack-dash.zip", "9444941", "713233c1f457deed99eec41d692a876ac731abb58bc99c5e0ec6acceb868adda", "import dash"},
            {"docxtpl", "docxtpl Word 模板（需先装 python-docx/lxml 包）", "pynova-pack-docxtpl.zip", "17881", "87c98da5469d9f08c5750d65208e80f1d0d7d680e03cb7ca985fe993e4d7ab01", "import docxtpl"},
            {"pyxlsb", "pyxlsb Excel 二进制读取", "pynova-pack-pyxlsb.zip", "23849", "51cf2d4440a87625cee955f8fc2b5c1930b919a059efa7304c580598c92559ac", "import pyxlsb"},
            {"aiogram", "aiogram Telegram 机器人（需先装 aiohttp/pydantic/aiofiles 包）", "pynova-pack-aiogram.zip", "1139754", "acedc09b250a61978c516df043f5b3cf78da3d7c7644b70e2cb1b1f4d3ff62eb", "import aiogram"},
            {"python-telegram-bot", "python-telegram-bot Telegram 机器人（需先装 httpx 包）", "pynova-pack-python-telegram-bot.zip", "769397", "eb8b399c6ce6ecb1f6ea3bd293c831df7dad9ea9f8776eae91e12657fd2536db", "import telegram"},
            {"scrapy", "scrapy 爬虫框架（需先装 twisted/lxml/cryptography/cffi/zope-interface 包）", "pynova-pack-scrapy.zip", "1245649", "2f9976afee69dff52333164580ce6efb6aa0d8f1c9337d50a727fc69ed062f08", "import scrapy"},
            {"pyairtable", "pyairtable Airtable API 客户端（需先装 pydantic 包）", "pynova-pack-pyairtable.zip", "111184", "b8cf310a883e97da2812d7acb908d5c1f81479cdd046b8614ad410a790957fd2", "import pyairtable"},
            {"google-auth", "google-auth Google 认证（需先装 cryptography/cffi 包）", "pynova-pack-google-auth.zip", "549463", "3e2268d27373d9a2d1246457c1618a8cbbf6187a23aa4d8bc0c72f83dc35cdad", "import google.auth"},
            {"oauthlib", "oauthlib OAuth 认证库", "pynova-pack-oauthlib.zip", "161934", "2c7e4ebf97e152e237e14c3fe486792f5746625213e24fce182b52b820d3d343", "import oauthlib"},
            {"requests-oauthlib", "requests-oauthlib OAuth 请求库（需先装 oauthlib 包）", "pynova-pack-requests-oauthlib.zip", "24179", "2f1605077939dd0ceb582da5e2ea9835c1fc6ede4596ed9590de2add878cf46c", "import requests_oauthlib"},
            {"msal", "msal 微软认证（需先装 cryptography/cffi/pyjwt 包）", "pynova-pack-msal.zip", "137626", "950207b7290914a06df9727a804cb8b6c54d88788fad7da6a5146f6a8840bb5f", "import msal"},
            {"qiniu", "qiniu 七牛云存储", "pynova-pack-qiniu.zip", "116339", "67f408f8338da098a47bc558d3967c14d24a58d03862df6e716a2db59104d66c", "import qiniu"},
            {"sendgrid", "sendgrid 邮件 API（需先装 ecdsa/flask 包）", "pynova-pack-sendgrid.zip", "110452", "280d0ea962ac3746e032741810f9088d36c9b1efed8991cbf5ceab645ce44f51", "import sendgrid"},
            {"resend", "resend 邮件 API", "pynova-pack-resend.zip", "131823", "9013e3ad78ec7069b9cedbcc8578f9e0e9c7d8c2af47039190a9588589cc07dc", "import resend"},
            {"plivo", "plivo 短信 API（需先装 lxml/pyjwt 包）", "pynova-pack-plivo.zip", "104401", "4680d7ed70f9ee614af7b6adb20f2edb809994f2b58a8d64d634cbb564a0d9f2", "import plivo"},
            {"pusher", "pusher 实时推送（需先装 cryptography/cffi/pynacl/pysodium 包）", "pynova-pack-pusher.zip", "307652", "cf2a8dee7de1632fa33503e1c18754af75755484ff1bc2ab80dd834a7ac6d5f8", "import pusher"},
            {"firebase-admin", "firebase-admin Firebase 服务端 SDK（需先装 google-auth/grpcio/protobuf/msgpack/pyjwt/opentelemetry-api/httpx/cryptography/cffi/google-crc32c 包）", "pynova-pack-firebase-admin.zip", "2052349", "0273e8caea2bb9c06c0f2a625210e138d2e3de08d16609c365439458cd5ad9cf", "import firebase_admin"},
            {"supabase", "supabase Supabase 数据库客户端（需先装 pydantic/pyjwt/websockets/multidict/yarl/cryptography/httpx 包）", "pynova-pack-supabase.zip", "401394", "06bc25d610a6364e6ada034d48973fdcc630987ccc13f921751686f101697192", "import supabase"},
            {"arxiv", "arxiv 论文 API（需先装 lxml 包）", "pynova-pack-arxiv.zip", "13369", "bd75e742faf211669e4866a17763ccf4e6a5de42608bb16e6f398ec426f04c66", "import arxiv"},
            {"semanticscholar", "semanticscholar 学术 API（需先装 httpx 包）", "pynova-pack-semanticscholar.zip", "60577", "2658885be2ee5fd8f7b6b589fe6a50e1939ace6850605f2699c4c8192193527c", "import semanticscholar"},
            {"habanero", "habanero Crossref 学术 API（需先装 tqdm 包）", "pynova-pack-habanero.zip", "411211", "e0777cd9f534f2956e0152e5f7ddb0d8f782cac763130792bf84ffdacd3223d7", "import habanero"},
            {"pyalex", "pyalex OpenAlex 学术 API", "pynova-pack-pyalex.zip", "15761", "cf69bab20d39b731b1ea7b130aa94a48ad25fcba6d67e264dd4b4cc930b79b80", "import pyalex"},
            {"ase", "ase 原子模拟（需先装 scipy 栈/contourpy/kiwisolver 包）", "pynova-pack-ase.zip", "3205205", "15d071252d5924ad09c37925a5b998f6fa2bfb18fdac1156206eb772d8c058dc", "import ase"},
            {"azure-identity", "azure-identity Azure 认证（需先装 msal/cryptography/cffi/pyjwt 包）", "pynova-pack-azure-identity.zip", "445545", "d0aa717a2d6cb1680f08431bd993ad1d9c6a485b9af832b22b1a65c6205e1a67", "import azure.identity"},
            {"google-api-python-client", "google-api-python-client Google API 客户端（需先装 google-auth/httplib2/protobuf/opentelemetry-api/cryptography/cffi 包）", "pynova-pack-google-api-python-client.zip", "18248875", "8978dda5a21c10f1c72e768850097d65d4ecd1680794421cde2228ed92dabacc", "import googleapiclient"},
            {"google-auth-oauthlib", "google-auth-oauthlib Google OAuth 认证（需先装 google-auth/oauthlib/requests-oauthlib/cryptography/cffi 包）", "pynova-pack-google-auth-oauthlib.zip", "287655", "3e14eb5671d8529a56c82278f26b9ef0cc57d2c52b0fad2d50d67e191b34b03e", "import google_auth_oauthlib"},
            {"httplib2", "httplib2 HTTP 客户端", "pynova-pack-httplib2.zip", "217070", "5e4ca5d6d606298e43a7f574f52914ef32b0602629baf3dc426b6071a26deb92", "import httplib2"},
            {"rsa", "rsa RSA 加密", "pynova-pack-rsa.zip", "119481", "9b2ba1917949e8cb94ac2efbd4debdc53673d91f833ed08904df3bcc13e61880", "import rsa"},
            {"toolz", "toolz 函数工具", "pynova-pack-toolz.zip", "60789", "54d18b5b3dbab023c5455d3d95b4a06572c05607de1682eeaae0dd486514894d", "import toolz"},
            {"funcy", "funcy 函数工具", "pynova-pack-funcy.zip", "29313", "0ae17d4eff4cd0ca7f78229cf40abdc3e4ee3d46b20c8dd78bb26bb3d749fb19", "import funcy"},
            {"boltons", "boltons 工具集", "pynova-pack-boltons.zip", "199536", "7d98031581b56c499105c3e763862b63273d99e7ce8c74d3afc2fc7e594fd4d2", "import boltons"},
            {"more-itertools", "more-itertools 迭代工具", "pynova-pack-more-itertools.zip", "74405", "66e62b48bc3759cffda39bad31d11cec1a542adde3e273220e6197714e073199", "import more_itertools"},
            {"pyrsistent", "pyrsistent 不可变数据", "pynova-pack-pyrsistent.zip", "58106", "68bb356d944f54c587591de6f5e20de789d6e51dcbf8dbce61c748edeff4cadc", "import pyrsistent"},
            {"frozendict", "frozendict 不可变字典", "pynova-pack-frozendict.zip", "18055", "7531d9b633ad2234296b0346598bde2eac2c823bff268d76b5eacb474773aa39", "import frozendict"},
            {"h2", "h2 HTTP/2 协议实现", "pynova-pack-h2.zip", "111867", "9e8438ae06d171c66b57e2cfb9c2cd012c351ff0d7268448cda8e00bbd92a394", "import h2"},
            {"autobahn", "autobahn WebSocket 通信（需先装 cryptography/cffi 包）", "pynova-pack-autobahn.zip", "772930", "5587496025463b1c9421e36d8f008b0f17ffa5c3bc0375c5b3da161e009a3d9b", "import autobahn"},
            {"asgiref", "asgiref ASGI 工具", "pynova-pack-asgiref.zip", "28769", "e1d2a267ac106fbeac70f1cf3335787ad44208d9745ea4ab75be71bbf460e5f3", "import asgiref"},
            {"gunicorn", "gunicorn WSGI 服务器", "pynova-pack-gunicorn.zip", "263696", "f3a938ff78d3be1a9bef62c2f1d55ee178dcadcebf4009bedde2a716cc88dac1", "import gunicorn"},
            {"hypercorn", "hypercorn ASGI 服务器（需先装 h2 包）", "pynova-pack-hypercorn.zip", "94947", "9adb2db14bf00db525c5f75337281f04dfb29c8239a9f3ea7441343bebac4173", "import hypercorn"},
            {"pyramid", "pyramid Web 框架（需先装 zope-interface 包）", "pynova-pack-pyramid.zip", "459291", "f63527838d0896ae538f5ad7678db11358e3dca39ce798f030994012b35f8e9e", "import pyramid"},
            {"flask-restful", "flask-restful Flask REST 接口（需先装 flask 包）", "pynova-pack-flask-restful.zip", "79110", "17d00f9d16ad6d0874a40d15bbc3659fe7f99279d0f1eff7bc495a79da737ce8", "import flask_restful"},
            {"webargs", "webargs 参数解析（需先装 marshmallow 包）", "pynova-pack-webargs.zip", "32500", "02bec6f7d3fb682226fea72de849dd49570820885f910f268da38e4d06348563", "import webargs"},
            {"markdown", "markdown Markdown 转换", "pynova-pack-markdown.zip", "119551", "d3aaadd8dc96eb0e4063403f07f79140ce8dcc2defe577f27b4a6e3be9439eff", "import markdown"},
            {"mistune", "mistune Markdown 解析", "pynova-pack-mistune.zip", "70398", "7f3cfcc82ece6c4e41f221978a73d115bb372838cb5012fff7852f14efc1f35c", "import mistune"},
            {"bleach", "bleach HTML 清理", "pynova-pack-bleach.zip", "173832", "435856ecf024e5d8062c24bfc0355bbe8ed5e1bd08896a98b154f97888ae8f8e", "import bleach"},
            {"html2text", "html2text HTML 转文本", "pynova-pack-html2text.zip", "34656", "8f26b082d74cd2c2e18cf62a4f8287157302312c199ebfd80c1271d800636f00", "import html2text"},
            {"icalendar", "icalendar 日历文件", "pynova-pack-icalendar.zip", "542336", "641ac15ec485c57bb24571e8eed248438f287d3b8f61cbd12bbadafbc2a5a65d", "import icalendar"},
            {"phonenumbers", "phonenumbers 电话号码", "pynova-pack-phonenumbers.zip", "2596396", "53d2f27205955935217ee0be4950c6b25fee1b2d82c700388fa046182e989031", "import phonenumbers"},
            {"email-validator", "email-validator 邮箱校验", "pynova-pack-email-validator.zip", "394686", "1f82c59da4f5c28e486790acd43bca5e49d4c0a6a1273c02bf10c69ecdaadc37", "import email_validator"},
            {"validators", "validators 数据校验", "pynova-pack-validators.zip", "46040", "106205dab9b58e140e651899dfe5ac0a0cdc50ca6d62e7da116a36a2e8628678", "import validators"},
            {"humanize", "humanize 人性化文本格式", "pynova-pack-humanize.zip", "133715", "5f2d66c96b80c67ffca2c2b433cd8faa5341835b187890a72ad4851683904fe1", "import humanize"},
            {"num2words", "num2words 数字转英文", "pynova-pack-num2words.zip", "62641", "9cf951450124a4bb4d87d95e0547f800c9c8702822f7701561001429caaf2f99", "import num2words"},
            {"python-dotenv", "python-dotenv 环境变量", "pynova-pack-python-dotenv.zip", "23266", "133bbbc0dcd04278901b5317d6b6e745ba4bc79863ace74f65303ecce7164287", "import dotenv"},
            {"ruamel-yaml", "ruamel.yaml YAML 往返", "pynova-pack-ruamel-yaml.zip", "118102", "26a8ac1ed145c13dc07f1f367905ea4c451ceea5edfe6c7d3a3d3ae066e47dee", "import ruamel.yaml"},
            {"docker", "docker Docker 客户端", "pynova-pack-docker.zip", "148775", "b3ee1181067b3a3c7828f7e202c997d66c67c45bbb69785b3946886b3a5a47a1", "import docker"},
            {"kubernetes", "kubernetes K8s 客户端（需先装 aiohttp/pydantic/pyyaml 包）", "pynova-pack-kubernetes.zip", "7807812", "3e2f9a48d75cc43cb0006fcb4b9dd2f11e654739fa6b17d99d3ec179d53888a6", "import kubernetes"},
            {"cherrypy", "CherryPy Web 框架（需先装 typer/rich/pydantic 包）", "pynova-pack-cherrypy.zip", "622662", "fe23b4882f8ca2f842300d7dec1cde50ebe1dabb4525bc6312bbffaa92260f38", "import cherrypy"},
            {"graphene", "graphene GraphQL 框架", "pynova-pack-graphene.zip", "411736", "cb6e3377db79d8cc31610e1e1a4626fdd4f8df66fe9dd9291b28de11dbdef9ea", "import graphene"},
            {"wtforms", "WTForms 表单校验", "pynova-pack-wtforms.zip", "172021", "68a3ead4dc1136853d2ad1a1c95a43da27df5c67a62d356afc3b41b13ebcabb8", "import wtforms"},
            {"fakeredis", "fakeredis Redis 模拟（需先装 redis/sortedcontainers 包）", "pynova-pack-fakeredis.zip", "211330", "6a5dc0ada35aa012ec2bbddbb6958239f325c50dfa3acc24eef0dcf91da23756", "import fakeredis"},
            {"mongomock", "mongomock MongoDB 模拟", "pynova-pack-mongomock.zip", "68613", "f8d8bffdf60f337f45bb2d7417ba799fb38c2b9a3d66f569bb9204cf9faf85f7", "import mongomock"},
            {"pytest", "pytest 测试框架", "pynova-pack-pytest.zip", "1696491", "b0b78d4dbcc7af8c19f2db72c80e162bfa35345fd4df9a50b3e9e53ab0d97287", "import pytest"},
            {"hypothesis", "hypothesis 属性测试（需先装 sortedcontainers 包）", "pynova-pack-hypothesis.zip", "544762", "bbedb2bac971bd8ad7ed48c4bcff9abd93b25c18c5d8e709428a8135c97c6b96", "import hypothesis"},
            {"freezegun", "freezegun 时间冻结", "pynova-pack-freezegun.zip", "19266", "2e9b63eff0b7b151143936bf9bc21b2899c2747b8ca9b6ad864f81ae2ab3fcc1", "import freezegun"},
            {"responses", "responses HTTP 模拟（需先装 pyyaml 包）", "pynova-pack-responses.zip", "36289", "7bec1f449f049a4dcb38112bae612328afa8212870f0e9563633bdd0a659a429", "import responses"},
            {"feedgen", "feedgen RSS 生成（需先装 lxml 包）", "pynova-pack-feedgen.zip", "38573", "895f865fa4d1cb4cc804e6d652b7f19f3ee21a214b9da62aa8c28e933d64cae9", "import feedgen"},
            {"inflect", "inflect 英文词形变化", "pynova-pack-inflect.zip", "161815", "dc8c718146886483bfe5bbb0a8cbc278e9d6e6dabc826f9b3e928f8a362b1e23", "import inflect"},
            {"parse", "parse 字符串模板解析", "pynova-pack-parse.zip", "21919", "f1df06ba7c65c7c4d9005a5fee3e7171f0bce3e35db3208eab04fd6b2182f0d8", "import parse"},
            {"toml", "toml TOML 读写", "pynova-pack-toml.zip", "16588", "3b55622c009b3472a6010cf4e45ea71d54a7dae5ba8da74e0c57ae8fb8223419", "import toml"},
            {"configobj", "configobj 配置文件读写", "pynova-pack-configobj.zip", "35615", "e9713a2756244e5db7cd78799bcba002ee5b1c71e07e1e33f469b1ab288b4867", "import configobj"},
            {"semver", "semver 语义化版本", "pynova-pack-semver.zip", "20355", "b16e3b56bba26e784dc7781c3772c1a8c089f21aef34e91ac47658a439ad704a", "import semver"},
            {"distro", "distro Linux 发行版识别", "pynova-pack-distro.zip", "20277", "a349a573b48c6b71a63c6211e3a242f0a5adbb6a9de6d8a94d94ea8250349b38", "import distro"},
            {"pathspec", "pathspec gitignore 路径匹配", "pynova-pack-pathspec.zip", "57328", "26dc6e2dec9a3ea0b842d136b79201420750f635e718e23de1424bc5d65280c9", "import pathspec"},
            {"deepdiff", "deepdiff 数据差异对比", "pynova-pack-deepdiff.zip", "213782", "93062aecd52b0beca3739fe99d1b2a44b68c0d04f9e4ceb963b4a18f44416d5a", "import deepdiff"},
            {"mergedeep", "mergedeep 字典深度合并", "pynova-pack-mergedeep.zip", "6354", "d199f41716ea5372ce340e51159c501470978619190484ab01f3e3d3555e41e1", "import mergedeep"},
            {"prettytable", "prettytable 表格打印", "pynova-pack-prettytable.zip", "367182", "f586b702ba4b4f6a8b4fa840e4197a756f7a51a643a4711536750f14c396305f", "import prettytable"},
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
            // Atomic like saveMeta: a crash mid-write used to
            // corrupt the manifest, orphaning every pack file
            // it tracked (un-uninstallable residue).
            File tmp = new File(f.getParentFile(),
                    f.getName() + ".tmp");
            Io.write(tmp, meta.toString());
            if (!tmp.renameTo(f)) {
                Io.write(f, meta.toString());
                tmp.delete();
            }
            packMetaCache = meta;
            packMetaStamp = f.lastModified() * 31L + f.length();
            packMetaPath = f.getAbsolutePath();
            markStatValidated(packMetaPath);
        } catch (Exception ignored) {}
    }

    public boolean isPackInstalled(String id) {
        return loadPackMeta().has(id);
    }

    /** Real installed version, or "" when absent. Never a
     *  sentinel: builtins report their embedded version (a
     *  disabled builtin reports "" so a dependency on it falls
     *  through to a real pip install), GitHub-pack packages
     *  report the version in their site-packages dist-info
     *  (listInstalled shadows that row with "库包"), and a
     *  user-installed overlay wins over the builtin. */
    public String installedVersion(String name) {
        String key = normalize(name);
        JSONObject meta = loadMeta().optJSONObject(key);
        if (meta != null && !meta.optString("version", "").isEmpty()) {
            return meta.optString("version", "");
        }
        if (BUILTIN.contains(key)) {
            return isBuiltinDisabled(key) ? "" : builtinVersion(key);
        }
        File[] dists = prefs.sitePackagesDir().listFiles(
                (d, n) -> n.endsWith(".dist-info"));
        if (dists != null) {
            for (File dist : dists) {
                String base = dist.getName().substring(
                        0, dist.getName().length() - ".dist-info".length());
                int dash = base.lastIndexOf('-');
                if (dash <= 0) continue;
                if (normalize(base.substring(0, dash)).equals(key)) {
                    return base.substring(dash + 1);
                }
            }
        }
        for (String[] row : listInstalled()) {
            if (normalize(row[0]).equals(key)
                    && !row[1].isEmpty()
                    && Character.isDigit(row[1].charAt(0))) {
                return row[1];
            }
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
        char[] out = new char[digest.length * 2];
        for (int i = 0; i < digest.length; i++) {
            out[i * 2] = HEX_DIGITS_300[(digest[i] >> 4) & 0xf];
            out[i * 2 + 1] = HEX_DIGITS_300[digest[i] & 0xf];
        }
        return new String(out);
    }

    /** Packs built against the builtin numpy 1.26.2. The scipy
     *  stack pack shadows it with numpy 2.x, under which these
     *  fail or hang on import (verified per pack, see
     *  packs/packs.json abi notes; runner.py also intercepts
     *  aubio/jpegio/pycocotools.mask/cv2 at import time). They
     *  and the scipy stack are mutually exclusive: block at
     *  install time, before any download, instead of letting
     *  the user install into a broken combination. pandas has
     *  a numpy-2 build (pandas3 pack) for stack users. */
    private static final java.util.Set<String>
            INCOMPATIBLE_WITH_SCIPY_STACK = new java.util.HashSet<>(
                    Arrays.asList("pandas", "aubio", "jpegio",
                            "pycocotools", "opencv"));

    /** Packs built against the scipy stack (its numpy 2 and
     *  bundled libs): without the stack installed they download
     *  fine but fail on import under the builtin numpy 1.26.2.
     *  Same set the display names mark "需先装 scipy 栈" —
     *  keep the two in sync when packs are added. Blocked at
     *  install time, before any download; uninstalling the
     *  stack is likewise blocked while any of these remain. */
    private static final java.util.Set<String>
            REQUIRES_SCIPY_STACK = new java.util.HashSet<>(
                    Arrays.asList("astropy", "scikit-learn",
                            "pyarrow", "pandas3", "xgboost",
                            "pyogrio", "rasterio", "coolprop",
                            "biopython", "faiss-cpu", "ncnn",
                            "tflite-runtime", "spacy",
                            "llama-cpp-python", "seaborn", "optuna",
                            "tushare", "baostock", "bokeh"));

    /** True when this pack needs the scipy stack installed
     *  first (see REQUIRES_SCIPY_STACK). */
    public static boolean requiresScipyStack(String id) {
        return REQUIRES_SCIPY_STACK.contains(id);
    }

    /** Non-scipy pack dependencies, matching the "需先装…包"
     *  notes in the display names above: these packs ship only
     *  their own files, so without the listed packs installed
     *  first they download fine but fail on import. Blocked at
     *  install time before any download, and uninstalling a
     *  dependency is blocked while a dependent remains — the
     *  same two-layer gate as the scipy stack. seaborn also
     *  needs pandas3 on top of the stack. Keep in sync with
     *  the display names when packs are added. */
    private static final java.util.Map<String, String[]>
            PACK_DEPENDENCIES = new java.util.HashMap<>();
    static {
        PACK_DEPENDENCIES.put("seaborn",
                new String[]{"pandas3"});
        PACK_DEPENDENCIES.put("thinc",
                new String[]{"blis", "pydantic", "srsly"});
        PACK_DEPENDENCIES.put("opaque",
                new String[]{"pysodium"});
        PACK_DEPENDENCIES.put("python-docx",
                new String[]{"lxml"});
        PACK_DEPENDENCIES.put("python-pptx",
                new String[]{"lxml"});
        PACK_DEPENDENCIES.put("pydantic",
                new String[]{"pydantic-core"});
        PACK_DEPENDENCIES.put("fastapi",
                new String[]{"pydantic"});
        PACK_DEPENDENCIES.put("paramiko",
                new String[]{"cryptography", "cffi"});
        PACK_DEPENDENCIES.put("nltk",
                new String[]{"regex"});
        PACK_DEPENDENCIES.put("pydantic-settings",
                new String[]{"pydantic"});
        PACK_DEPENDENCIES.put("openai",
                new String[]{"pydantic", "httpx", "jiter"});
        PACK_DEPENDENCIES.put("py7zr",
                new String[]{"pycryptodome", "cffi"});
        PACK_DEPENDENCIES.put("optuna",
                new String[]{"sqlalchemy"});
        PACK_DEPENDENCIES.put("ccxt",
                new String[]{"aiohttp", "cryptography", "cffi", "pycares"});
        PACK_DEPENDENCIES.put("tushare",
                new String[]{"pandas3", "beautifulsoup4", "lxml"});
        PACK_DEPENDENCIES.put("baostock",
                new String[]{"pandas3"});
        PACK_DEPENDENCIES.put("sqlmodel",
                new String[]{"sqlalchemy", "pydantic"});
        PACK_DEPENDENCIES.put("alembic",
                new String[]{"sqlalchemy"});
        PACK_DEPENDENCIES.put("motor",
                new String[]{"pymongo"});
        PACK_DEPENDENCIES.put("aiomysql",
                new String[]{"pymysql"});
        PACK_DEPENDENCIES.put("quart",
                new String[]{"aiofiles"});
        PACK_DEPENDENCIES.put("bokeh",
                new String[]{"tornado", "pyyaml"});
        PACK_DEPENDENCIES.put("dash",
                new String[]{"plotly", "pydantic"});
        PACK_DEPENDENCIES.put("docxtpl",
                new String[]{"python-docx", "lxml"});
        PACK_DEPENDENCIES.put("aiogram",
                new String[]{"aiohttp", "pydantic", "aiofiles"});
        PACK_DEPENDENCIES.put("python-telegram-bot",
                new String[]{"httpx"});
        PACK_DEPENDENCIES.put("scrapy",
                new String[]{"twisted", "lxml", "cryptography", "cffi", "zope-interface"});
        PACK_DEPENDENCIES.put("kubernetes",
                new String[]{"aiohttp", "pydantic", "pyyaml"});
        PACK_DEPENDENCIES.put("cherrypy",
                new String[]{"typer", "rich", "pydantic"});
        PACK_DEPENDENCIES.put("fakeredis",
                new String[]{"redis", "sortedcontainers"});
        PACK_DEPENDENCIES.put("hypothesis",
                new String[]{"sortedcontainers"});
        PACK_DEPENDENCIES.put("responses",
                new String[]{"pyyaml"});
        PACK_DEPENDENCIES.put("kubernetes",
                new String[]{"aiohttp", "pydantic", "pyyaml"});
        PACK_DEPENDENCIES.put("cherrypy",
                new String[]{"typer", "rich", "pydantic"});
        PACK_DEPENDENCIES.put("fakeredis",
                new String[]{"redis", "sortedcontainers"});
        PACK_DEPENDENCIES.put("hypothesis",
                new String[]{"sortedcontainers"});
        PACK_DEPENDENCIES.put("responses",
                new String[]{"pyyaml"});
    }

    /** Display name of a pack id, or the id itself. */
    public static String packDisplayName(String id) {
        for (String[] pack : GITHUB_PACKS) {
            if (pack[0].equals(id)) return pack[1];
        }
        return id;
    }

    /** Dependency pack ids of {@code id} that are not installed
     *  yet (empty when it may install now, dependency-wise). */
    public List<String> missingPackDependencies(String id) {
        List<String> missing = new ArrayList<>();
        String[] deps = PACK_DEPENDENCIES.get(id);
        if (deps != null) {
            for (String dep : deps) {
                if (!isPackInstalled(dep)) missing.add(dep);
            }
        }
        return missing;
    }

    /** Same answer against an already-computed installed
     *  pack id set (306 hot-path batch 9): the pack row
     *  builder holds installedPackIds() for the whole
     *  render, yet each shown row re-ran isPackInstalled()
     *  (synchronized loadPackMeta + File alloc) per
     *  dependency. Every dependency id is a GITHUB_PACKS
     *  id, so set membership is exactly meta.has(dep). */
    public List<String> missingPackDependencies(String id,
            java.util.Set<String> installedIds306) {
        List<String> missing = new ArrayList<>();
        String[] deps = PACK_DEPENDENCIES.get(id);
        if (deps != null) {
            for (String dep : deps) {
                if (!installedIds306.contains(dep)) {
                    missing.add(dep);
                }
            }
        }
        return missing;
    }

    /** "" when this pack may install now, else the user-facing
     *  reason it is blocked (missing scipy-stack dependency,
     *  or mutual exclusion with the scipy stack, checked in
     *  both directions). */
    public String packInstallBlockReason(String[] pack) {
        String id = pack[0];
        if (REQUIRES_SCIPY_STACK.contains(id)
                && !isPackInstalled("scipy")) {
            return pack[1] + " 依赖 scipy 科学计算栈"
                    + "（含 numpy 2/matplotlib），还没装栈时"
                    + "装上也导入不了（内置 numpy 1.26.2 与它"
                    + "不匹配）。请先在「方案」里下载安装"
                    + "「scipy 科学计算栈」库包，再装它。";
        }
        if (INCOMPATIBLE_WITH_SCIPY_STACK.contains(id)
                && isPackInstalled("scipy")) {
            String alt = id.equals("pandas")
                    ? "要用 pandas 请改装「pandas 3 数据分析」库包"
                            + "（专为 scipy 栈的 numpy 2 编译）；"
                    : "";
            return "已安装 scipy 科学计算栈（numpy 2），不能再装 "
                    + pack[1] + "：它按内置 numpy 1.26.2 编译，"
                    + "在 numpy 2 下导入会报错甚至卡死。" + alt
                    + "或者先在「方案」里卸载 scipy 库包"
                    + "（恢复内置 numpy 1.26.2）再装它。";
        }
        List<String> missingDeps = missingPackDependencies(id);
        if (!missingDeps.isEmpty()) {
            List<String> names = new ArrayList<>();
            for (String dep : missingDeps) {
                names.add("「" + packDisplayName(dep) + "」");
            }
            return pack[1] + " 依赖 " + String.join("、", names)
                    + " 库包，还没装时装上也导入不了。"
                    + "请先在「方案」里下载安装这些库包，再装它。";
        }
        if (id.equals("scipy")) {
            List<String> conflicts = new ArrayList<>();
            for (String[] other : GITHUB_PACKS) {
                if (INCOMPATIBLE_WITH_SCIPY_STACK.contains(other[0])
                        && isPackInstalled(other[0])) {
                    conflicts.add(other[1]);
                }
            }
            if (!conflicts.isEmpty()) {
                return "不能安装 scipy 科学计算栈（numpy 2）："
                        + "已安装的 " + String.join("、", conflicts)
                        + " 按内置 numpy 1.26.2 编译，装上栈后"
                        + "导入会报错甚至卡死。请先在「方案」里"
                        + "卸载它们再装 scipy 栈"
                        + (conflicts.toString().contains("pandas")
                                ? "（pandas 可改装「pandas 3 数据分析」"
                                        + "库包，与 scipy 栈兼容）"
                                : "")
                        + "。";
            }
        }
        return "";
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
        // Mutual-exclusion gate before any download: never let
        // a numpy-1 pack land on top of the scipy (numpy 2)
        // stack, or the stack land on top of one.
        String blockReason = packInstallBlockReason(pack);
        if (!blockReason.isEmpty()) {
            throw new IllegalStateException(blockReason);
        }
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
        // vc375: cap at the declared size exactly (was
        // +1MB slack); sha256 below is the real gate, this
        // just stops an oversize stream early.
        long downloadCap = declaredSize > 0
                ? declaredSize : MAX_DOWNLOAD_BYTES;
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
        if (declaredSize > 0 && data.length != declaredSize) {
            throw new IllegalStateException(
                    "库包大小与预期不一致（" + data.length + "/"
                    + declaredSize + " 字节），已丢弃，请重试");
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
        List<String> distributions = new ArrayList<>();
        // Previous record of this same pack: its file list is
        // what pruneStaleInstallFiles diffs against, so capture
        // it before the new record overwrites it below.
        JSONObject oldEntry = loadPackMeta().optJSONObject(id);
        JSONArray oldFiles = oldEntry == null
                ? null : oldEntry.optJSONArray("files");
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
                    // Build-time junk some packs carry (headers,
                    // cmake/pkgconfig) is never loaded at runtime.
                    // Worse: the numpy-1 packs (aubio/jpegio/
                    // pycocotools) bundle an old libopenblas/
                    // libgfortran that would overwrite the scipy
                    // stack's newer copies when installed after it
                    // (_aubio.so itself only needs libm/libpython).
                    // Never let them clobber an existing copy.
                    if (name.startsWith("chaquopy/include/")
                            || name.startsWith("chaquopy/lib/cmake/")
                            || name.startsWith("chaquopy/lib/pkgconfig/")
                            || ((name.equals("chaquopy/lib/libopenblas.so")
                                    || name.equals(
                                            "chaquopy/lib/libgfortran.so.3"))
                                && (id.equals("aubio") || id.equals("jpegio")
                                    || id.equals("pycocotools"))
                                && new File(prefs.sitePackagesDir(), name)
                                        .isFile())) {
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
                        distributions.add(dist);
                        int dash = dist.lastIndexOf('-');
                        if (dash > 0) packages.add(dist.substring(0, dash));
                    }
                }
            }
            commitStaged(staging, files);
        } finally {
            deleteRecursively(staging);
        }
        // Upgrade/reinstall: remove what the previous version
        // shipped that this one no longer does (stale native
        // .so residue broke the new pure-Python modules).
        int pruned = pruneStaleInstallFiles(files, oldFiles,
                sharedFiles(null, id));
        if (pruned > 0 && progress != null) {
            progress.onProgress("已清理旧版本残留 " + pruned + " 个文件");
        }
        JSONObject meta = loadPackMeta();
        // Alternative-version packs of one library (pandas vs
        // pandas3: same main distribution, different version)
        // cannot both own site-packages. Keeping both records
        // left a hybrid on uninstall of the live one: shared
        // paths kept the new version's content while its unique
        // files (pandas/_libs/_cyutility.so) were deleted, so
        // import pandas died on the missing module. Installing
        // one supersedes the other: drop the sibling record,
        // transfer its non-main-distribution files (pandas'
        // bundled pytz/six) to this record so uninstalling
        // this pack still cleans them, and delete any main-
        // distribution residue the prune above missed.
        String superseded = supersedeSiblingPacks(meta, id, files,
                packages, distributions);
        if (!superseded.isEmpty() && progress != null) {
            progress.onProgress("已替换旧版库包 " + superseded
                    + "（同一库只能装一个版本）");
        }
        JSONObject record = new JSONObject();
        record.put("files", new JSONArray(files));
        record.put("packages", new JSONArray(packages));
        record.put("distributions", new JSONArray(distributions));
        record.put("sha256", pack[4]);
        record.put("installedAt", System.currentTimeMillis());
        meta.put(id, record);
        savePackMeta(meta);
    }

    /** "" when this pack may uninstall now, else the
     *  user-facing reason: the scipy stack cannot go while
     *  packs that depend on it are still installed (they
     *  would be left broken under the builtin numpy). */
    public String packUninstallBlockReason(String id) {
        List<String> dependents = new ArrayList<>();
        for (String[] other : GITHUB_PACKS) {
            if (!isPackInstalled(other[0])) continue;
            boolean depends = id.equals("scipy")
                    && REQUIRES_SCIPY_STACK.contains(other[0]);
            String[] deps = PACK_DEPENDENCIES.get(other[0]);
            if (!depends && deps != null) {
                for (String dep : deps) {
                    if (dep.equals(id)) { depends = true; break; }
                }
            }
            if (depends) dependents.add(other[1]);
        }
        if (dependents.isEmpty()) return "";
        if (id.equals("scipy")) {
            return "不能卸载 scipy 科学计算栈：已安装的 "
                    + String.join("、", dependents)
                    + " 依赖它（numpy 2），卸掉栈后它们导入"
                    + "会报错。请先在「方案」里卸载这些库包，"
                    + "再卸载 scipy 栈。";
        }
        return "不能卸载「" + packDisplayName(id) + "」：已安装的 "
                + String.join("、", dependents)
                + " 依赖它，卸掉后它们导入会报错。"
                + "请先在「方案」里卸载这些库包，再卸载它。";
    }

    /** Removes pack files not shared with other installed packs. */
    public boolean uninstallGithubPack(String id) {
        String blockReason = packUninstallBlockReason(id);
        if (!blockReason.isEmpty()) {
            throw new IllegalStateException(blockReason);
        }
        MUTATION_LOCK.lock();
        try {
            return uninstallGithubPackLocked(id);
        } finally {
            MUTATION_LOCK.unlock();
        }
    }

    /** Main distribution a pack exists to provide: the shipped
     *  package matching the pack id (pandas -> pandas,
     *  pandas3 -> pandas, scikit-learn -> scikit-learn), or ""
     *  when the pack ships no such package. Two packs with the
     *  same main distribution are alternative versions of one
     *  library; only one can own site-packages at a time. */
    private static String packMainDistribution(String packId,
            JSONArray packages) {
        if (packages == null) return "";
        String exact = normalize(packId);
        // Trailing [0-9]+ strip without regex compile (302);
        // "\\d" without UNICODE_CHARACTER_CLASS is [0-9].
        int stripEnd302 = packId.length();
        while (stripEnd302 > 0) {
            char c302 = packId.charAt(stripEnd302 - 1);
            if (c302 < '0' || c302 > '9') break;
            stripEnd302--;
        }
        String stripped = normalize(stripEnd302 == packId.length()
                ? packId : packId.substring(0, stripEnd302));
        boolean hasExact = false;
        boolean hasStripped = false;
        for (int i = 0; i < packages.length(); i++) {
            String pkg = normalize(packages.optString(i, ""));
            if (pkg.equals(exact)) hasExact = true;
            if (pkg.equals(stripped)) hasStripped = true;
        }
        if (hasExact) return exact;
        return hasStripped ? stripped : "";
    }

    /** True when a site-packages relative path belongs to the
     *  main distribution itself (its package dir, single-file
     *  module, wheel .libs dir or dist-info), as opposed to a
     *  bundled dependency (pandas' pytz/six). */
    private static boolean belongsToMainDistribution(String path,
            String main) {
        if (main.isEmpty() || path.isEmpty()) return false;
        int slash = path.indexOf('/');
        String top = slash > 0 ? path.substring(0, slash) : path;
        String topLower = top.toLowerCase(Locale.US);
        // normalize(top) ran up to three times per file in
        // the supersede sweep (302 hot-path batch 5).
        String topNorm302 = normalize(top);
        if (topNorm302.equals(main)) return true;
        if (topLower.equals(main + ".libs")) return true;
        if (topLower.endsWith(".dist-info")
                && topNorm302.startsWith(main + "-")) return true;
        if (slash < 0 && (topLower.equals(main + ".py")
                || (topLower.startsWith(main + ".")
                        && topLower.endsWith(".so")))) return true;
        return false;
    }

    /** Install-time half of the alternative-version rule (see
     *  installGithubPackLocked): remove sibling pack records
     *  sharing this pack's main distribution, transferring
     *  their dependency files/packages to the new record and
     *  deleting main-distribution residue not shipped now.
     *  Returns the superseded pack ids, comma-joined. */
    private String supersedeSiblingPacks(JSONObject meta, String id,
            List<String> files, List<String> packages,
            List<String> distributions) {
        JSONArray pkgs = new JSONArray(packages);
        String main = packMainDistribution(id, pkgs);
        if (main.isEmpty()) return "";
        Set<String> keep = new HashSet<>(files);
        List<String> superseded = new ArrayList<>();
        Iterator<String> keys = meta.keys();
        List<String> otherIds = new ArrayList<>();
        while (keys.hasNext()) otherIds.add(keys.next());
        for (String otherId : otherIds) {
            if (otherId.equals(id)) continue;
            JSONObject other = meta.optJSONObject(otherId);
            if (other == null) continue;
            String otherMain = packMainDistribution(otherId,
                    other.optJSONArray("packages"));
            if (!main.equals(otherMain)) continue;
            superseded.add(otherId);
            // Files a third pack/package still references must
            // survive; everything else of the sibling either
            // transfers (dependencies) or is residue (main
            // distribution files this install does not ship).
            Set<String> shared = sharedFilesExcludingPacks(
                    new HashSet<>(java.util.Arrays.asList(
                            id, otherId)));
            File root = prefs.sitePackagesDir();
            List<File> parents = new ArrayList<>();
            JSONArray otherFiles = other.optJSONArray("files");
            if (otherFiles != null) {
                for (int i = 0; i < otherFiles.length(); i++) {
                    String name = otherFiles.optString(i, "");
                    if (name.isEmpty() || keep.contains(name)) {
                        continue;
                    }
                    if (!belongsToMainDistribution(name, main)) {
                        files.add(name);
                        keep.add(name);
                        continue;
                    }
                    if (shared.contains(name)) continue;
                    File f = new File(root, name);
                    if (!insideSitePackages(f)) continue;
                    File parent = f.getParentFile();
                    if (f.delete()) deletePycacheFor(f);
                    if (parent != null) parents.add(parent);
                }
            }
            cleanupEmptyParents(parents, root);
            JSONArray otherPkgs = other.optJSONArray("packages");
            if (otherPkgs != null) {
                for (int i = 0; i < otherPkgs.length(); i++) {
                    String pkg = otherPkgs.optString(i, "");
                    if (!pkg.isEmpty()
                            && !normalize(pkg).equals(main)
                            && !packages.contains(pkg)) {
                        packages.add(pkg);
                    }
                }
            }
            JSONArray otherDists =
                    other.optJSONArray("distributions");
            if (otherDists != null) {
                for (int i = 0; i < otherDists.length(); i++) {
                    String dist = otherDists.optString(i, "");
                    int dash = dist.lastIndexOf('-');
                    String pkg = dash > 0
                            ? dist.substring(0, dash) : dist;
                    if (!dist.isEmpty()
                            && !normalize(pkg).equals(main)
                            && !distributions.contains(dist)) {
                        distributions.add(dist);
                    }
                }
            }
            meta.remove(otherId);
        }
        return String.join(", ", superseded);
    }

    /** sharedFiles variant excluding several pack records at
     *  once (alternative-version union uninstall/supersede). */
    private Set<String> sharedFilesExcludingPacks(
            Set<String> excludePackIds) {
        Set<String> shared = new HashSet<>();
        JSONObject meta = loadMeta();
        Iterator<String> keys = meta.keys();
        while (keys.hasNext()) {
            JSONObject o = meta.optJSONObject(keys.next());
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
            if (excludePackIds.contains(other)) continue;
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

    private void cleanupEmptyParents(List<File> parents, File root) {
        parents.sort((a, b) -> b.getPath().length()
                - a.getPath().length());
        for (File dir : parents) {
            File d = dir;
            while (d != null && !d.equals(root)
                    && insideSitePackages(d)) {
                if (!d.delete()) break;
                d = d.getParentFile();
            }
        }
    }

    /** True when this record's main-distribution dist-info is
     *  the one actually on disk (the live version). */
    private boolean packMainDistOnDisk(JSONObject entry,
            String main, File root) {
        JSONArray dists = entry.optJSONArray("distributions");
        if (dists == null) return false;
        for (int i = 0; i < dists.length(); i++) {
            String dist = dists.optString(i, "");
            int dash = dist.lastIndexOf('-');
            String pkg = dash > 0 ? dist.substring(0, dash) : dist;
            if (normalize(pkg).equals(main)
                    && new File(root, dist + ".dist-info")
                            .isDirectory()) {
                return true;
            }
        }
        return false;
    }

    private boolean uninstallGithubPackLocked(String id) {
        JSONObject meta = loadPackMeta();
        JSONObject entry = meta.optJSONObject(id);
        if (entry == null) return false;
        File root = prefs.sitePackagesDir();
        // Alternative-version sibling still on record (installs
        // from before the supersede rule, e.g. pandas +
        // pandas3 both listed): the on-disk files are the live
        // version's, so uninstalling the live pack must remove
        // the union of both records or the sibling's shared
        // paths remain as a broken hybrid missing the live
        // pack's unique files (pandas/_libs/_cyutility.so).
        // Uninstalling the stale sibling alone only drops its
        // record and unshared files; the live pack keeps
        // working.
        String main = packMainDistribution(id,
                entry.optJSONArray("packages"));
        List<String> siblingIds = new ArrayList<>();
        if (!main.isEmpty()) {
            Iterator<String> keys = meta.keys();
            while (keys.hasNext()) {
                String otherId = keys.next();
                if (otherId.equals(id)) continue;
                JSONObject other = meta.optJSONObject(otherId);
                if (other != null && main.equals(
                        packMainDistribution(otherId,
                                other.optJSONArray("packages")))) {
                    siblingIds.add(otherId);
                }
            }
        }
        boolean union = false;
        if (!siblingIds.isEmpty()) {
            boolean thisLive = packMainDistOnDisk(entry, main, root);
            boolean siblingLive = false;
            for (String siblingId : siblingIds) {
                JSONObject other = meta.optJSONObject(siblingId);
                if (other != null && packMainDistOnDisk(
                        other, main, root)) {
                    siblingLive = true;
                }
            }
            union = thisLive || !siblingLive;
        }
        Set<String> exclude = new HashSet<>();
        exclude.add(id);
        if (union) exclude.addAll(siblingIds);
        Set<String> shared = sharedFilesExcludingPacks(exclude);
        List<JSONObject> records = new ArrayList<>();
        records.add(entry);
        if (union) {
            for (String siblingId : siblingIds) {
                JSONObject other = meta.optJSONObject(siblingId);
                if (other != null) records.add(other);
            }
        }
        List<File> parents = new ArrayList<>();
        Set<String> pkgNames = new HashSet<>();
        for (JSONObject record : records) {
            JSONArray files = record.optJSONArray("files");
            if (files != null) {
                for (int i = 0; i < files.length(); i++) {
                    String name = files.optString(i, "");
                    if (shared.contains(name)) continue;
                    File f = new File(root, name);
                    if (!insideSitePackages(f)) continue;
                    File parent = f.getParentFile();
                    f.delete();
                    // __pycache__ residue kept package dirs (and
                    // stale .pyc) behind on pack uninstall.
                    deletePycacheFor(f);
                    if (parent != null) parents.add(parent);
                }
            }
            JSONArray pkgs = record.optJSONArray("packages");
            if (pkgs != null) {
                for (int i = 0; i < pkgs.length(); i++) {
                    pkgNames.add(normalize(pkgs.optString(i, "")));
                }
            }
        }
        cleanupEmptyParents(parents, root);
        // Sweep residue from older versions of this pack's
        // distributions (pre-cleanup installs): an old dist-info
        // not claimed by any other pack/package, plus the files
        // its RECORD lists that nobody else references.
        if (!pkgNames.isEmpty()) {
            File[] children = root.listFiles();
            if (children != null) {
                for (File child : children) {
                    String n = child.getName();
                    if (!child.isDirectory()
                            || !endsWithDistInfo300(n)) {
                        continue;
                    }
                    String base = n.substring(
                            0, n.length() - ".dist-info".length());
                    int dash = base.lastIndexOf('-');
                    String pkg = dash > 0
                            ? base.substring(0, dash) : base;
                    if (!pkgNames.contains(normalize(pkg))) {
                        continue;
                    }
                    boolean referenced = false;
                    for (String s : shared) {
                        if (s.startsWith(n + "/")) {
                            referenced = true;
                            break;
                        }
                    }
                    if (referenced) continue;
                    File recordFile = new File(child, "RECORD");
                    if (recordFile.isFile()) {
                        try {
                            for (String line : Io.read(recordFile)
                                    .split("\n")) {
                                String path =
                                        recordFirstField(line);
                                if (path.isEmpty()
                                        || path.startsWith("..")
                                        || path.startsWith("/")
                                        || shared.contains(path)) {
                                    continue;
                                }
                                File f = new File(root, path);
                                if (insideSitePackages(f)) {
                                    f.delete();
                                    deletePycacheFor(f);
                                }
                            }
                        } catch (Exception ignored) {}
                    }
                    deleteRecursively(child);
                }
            }
        }
        // Final sweep: package dirs left holding only
        // __pycache__ (imported before uninstall) would
        // otherwise stay as residue.
        cleanupEmptyParents(parents, root);
        meta.remove(id);
        if (union) {
            for (String siblingId : siblingIds) {
                meta.remove(siblingId);
            }
        }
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
        // Disabled set once (306): isBuiltinDisabled(b) per
        // builtin re-ran the synchronized check plus a fresh
        // File/getAbsolutePath for the same answer. The set
        // holds normalized names and every BUILTIN id is
        // already normalized, so contains(b) is the same
        // test isBuiltinDisabled(b) made.
        java.util.Set<String> disabled306 = disabledBuiltins();
        for (String b : builtins) {
            if (seen.add(normalize(b))) {
                out.add(new String[]{b,
                        disabled306.contains(b) ? "已禁用" : "内置"});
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
            // Decorate once (306): the comparator called
            // getName() -- a substring allocation -- on both
            // files per comparison. Sorting indices by the
            // captured names is the same stable order,
            // ties included, so the seen-dedup winner for
            // a duplicated name is unchanged.
            String[] distNames306 = new String[dists.length];
            Integer[] distOrder306 = new Integer[dists.length];
            for (int i306 = 0; i306 < dists.length; i306++) {
                distNames306[i306] = dists[i306].getName();
                distOrder306[i306] = i306;
            }
            java.util.Arrays.sort(distOrder306, (a306, b306) ->
                    distNames306[a306].compareToIgnoreCase(
                            distNames306[b306]));
            for (int distIdx306 : distOrder306) {
                File dist = dists[distIdx306];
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

    /** vc392: classify install failures so users can tell
     *  network trouble from "no usable wheel" / server /
     *  disk problems. Already-friendly Chinese messages
     *  from the install logic pass through unchanged; the
     *  original detail is kept in parentheses (capped). */
    /** HTTP status in any message shape this app (or the
     *  platform) produces: "返回 404", "下载失败，返回 404",
     *  "下载失败 404", "HTTP 404", "status 404". A bare
     *  number elsewhere (version, size) must not match. */
    private static boolean httpCode(String low, String codes) {
        return low.matches("(?s).*(?:返回|下载失败|http|status|code)"
                + "[\\s，,:：]*(?:" + codes + ")\\b.*");
    }

    public static String friendlyError(Exception e) {
        String msg = null;
        String type = "";
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (msg == null && t.getMessage() != null
                    && !t.getMessage().isEmpty()) {
                msg = t.getMessage();
            }
            type += t.getClass().getSimpleName() + " ";
            if (t.getCause() == t) break;
        }
        if (msg == null) msg = e.getClass().getSimpleName();
        String low = (type + msg).toLowerCase(Locale.US);
        String kind = null;
        if (low.contains("unknownhost") || low.contains("unable to resolve host")
                || low.contains("no address associated")) {
            kind = "网络连接失败（域名解析不到），检查网络或切换装包源后重试";
        } else if (low.contains("sockettimeout") || low.contains("timed out")
                || low.contains("timeout")) {
            kind = "网络超时，检查网络后重试，或切换装包源";
        } else if (low.contains("sslhandshake") || low.contains("ssl")
                || low.contains("certificate")
                || low.contains("certpathvalidator")
                || low.contains("hostname") && low.contains("not verified")
                || low.contains("trust anchor")) {
            kind = "安全连接失败（证书/SSL），检查系统时间与网络后重试";
        } else if (low.contains("connectexception")
                || low.contains("failed to connect")
                || low.contains("connection refused")
                || low.contains("connection reset")
                || low.contains("broken pipe")
                || low.contains("network is unreachable")
                || low.contains("software caused connection abort")
                || low.contains("connection timed out")
                || low.contains("no route to host")) {
            kind = "网络连接失败，检查网络后重试";
        } else if (httpCode(low, "404|410")
                || low.contains("404 not found")) {
            // vc395: real messages are "PyPI 返回 429" /
            // "GitHub 下载失败，返回 404" / "搜索返回 403",
            // none of which matched the old "http 404" /
            // "下载失败 404" shapes, so classification
            // silently never fired for index/query errors.
            kind = "装包源上找不到这个包或版本（404），确认包名/版本，或切换装包源";
        } else if (httpCode(low, "401|403|407|429|451")) {
            kind = "装包源拒绝或限流（403/429），稍后重试或切换装包源";
        } else if (httpCode(low, "408")) {
            kind = "网络超时，检查网络后重试，或切换装包源";
        } else if (httpCode(low, "5\\d\\d")) {
            kind = "装包源服务器出错（5xx），稍后重试或切换装包源";
        } else if (low.contains("too many redirects")
                || low.contains("redirect loop")
                || low.contains("protocolexception")) {
            kind = "装包源重定向异常，切换装包源后重试";
        } else if (low.contains("no space") || low.contains("enospc")
                || low.contains("quota exceeded")) {
            kind = "存储空间不足，清理空间后重试";
        } else if (low.contains("permission denied") || low.contains("eperm")
                || low.contains("eacces")
                || low.contains("read-only file system")
                || low.contains("erofs")) {
            kind = "没有写入权限，检查存储权限后重试";
        } else if (low.contains("too many open files")
                || low.contains("emfile") || low.contains("enfile")) {
            kind = "同时打开的文件太多，关掉其他运行后重试";
        } else if (low.contains("zipexception") || low.contains("invalid zip")
                || low.contains("bad zip") || low.contains("crc")
                || low.contains("eofexception")
                || low.contains("unexpected end of")
                || low.contains("gzip") && low.contains("corrupt")) {
            kind = "下载的安装包已损坏，重新下载或切换装包源";
        }
        if (kind == null) return msg;
        String detail = msg.length() > 120
                ? msg.substring(0, 120) + "…" : msg;
        return kind + "（" + detail + "）";
    }
}
