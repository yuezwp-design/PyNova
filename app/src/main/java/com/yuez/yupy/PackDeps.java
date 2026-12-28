package com.yuez.yupy;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pre-pack dependency check (vc351).
 *
 * The packaged-app template ships only the CPython standard
 * library plus pynova_ui / pack_runner / java: no numpy,
 * requests, flask or any Pip-installed pack is inside it.
 * Code that imports those runs fine inside PyNova and then
 * crashes in the packaged app with ModuleNotFoundError, so
 * scan every .py in the project before packing and name the
 * modules that will be missing. The user may still continue.
 *
 * Accuracy rules:
 *  - stdlib list = CPython 3.12 stdlib_module_names plus the
 *    3.11-only names (32-bit template), minus modules the
 *    Chaquopy template does not ship (tkinter/turtle/curses/
 *    pwd/grp/readline/idlelib/ensurepip/nis...) and Windows-
 *    only modules. Verified against the template stdlib
 *    .imy contents.
 *  - project modules (root .py files and packages) are fine.
 *  - relative imports resolve against the project tree;
 *    a relative import in main.py itself is flagged because
 *    main.py runs as __main__ with no parent package.
 *  - imports guarded by try: or if TYPE_CHECKING: are
 *    optional by construction and are not flagged.
 *  - string literals / comments are stripped before parsing
 *    so "import numpy" inside a docstring is not flagged;
 *    dynamic __import__('x') / import_module('x') literals
 *    are checked separately.
 */
final class PackDeps {
    private PackDeps() {}

    private static final Set<String> AVAILABLE = new HashSet<>();
    static {
        String all = "__future__ _abc _aix_support _ast _asyncio _bisect _blake2 _bootsubprocess _bz2 "
            + "_codecs _codecs_cn _codecs_hk _codecs_iso2022 _codecs_jp _codecs_kr _codecs_tw "
            + "_collections _collections_abc _compat_pickle _compression _contextvars _csv "
            + "_ctypes _datetime _dbm _decimal _elementtree _frozen_importlib "
            + "_frozen_importlib_external _functools _hashlib _heapq _imp _io _json _locale "
            + "_lsprof _lzma _markupbase _md5 _multibytecodec _multiprocessing _opcode "
            + "_operator _osx_support _pickle _posixshmem _posixsubprocess _py_abc _pydatetime "
            + "_pydecimal _pyio _pylong _queue _random _sha1 _sha2 _sha256 _sha3 _signal "
            + "_sitebuiltins _socket _sqlite3 _sre _ssl _stat _statistics _string _strptime "
            + "_struct _symtable _thread _threading_local _tokenize _tracemalloc _typing _uuid "
            + "_warnings _weakref _weakrefset _zoneinfo abc aifc antigravity argparse array ast "
            + "asynchat asyncio asyncore atexit audioop base64 bdb binascii bisect builtins bz2 "
            + "cProfile calendar cgi cgitb chunk cmath cmd code codecs codeop collections "
            + "colorsys compileall concurrent configparser contextlib contextvars copy copyreg "
            + "crypt csv ctypes dataclasses datetime dbm decimal difflib dis distutils doctest "
            + "email encodings enum errno faulthandler fcntl filecmp fileinput fnmatch "
            + "fractions ftplib functools gc genericpath getopt getpass gettext glob graphlib "
            + "gzip hashlib heapq hmac html http imaplib imghdr imp importlib inspect io "
            + "ipaddress itertools java json keyword lib2to3 linecache locale logging lzma "
            + "mailbox mailcap marshal math mimetypes mmap modulefinder multiprocessing netrc "
            + "nntplib ntpath nturl2path numbers opcode operator optparse os ossaudiodev "
            + "pack_runner pathlib pdb pickle pickletools pipes pkg_resources pkgutil platform "
            + "plistlib poplib posix posixpath pprint profile pstats pty py_compile pyclbr "
            + "pydoc pyexpat pynova_ui queue quopri random re reprlib resource rlcompleter "
            + "runpy sched secrets select selectors setuptools shelve shlex shutil signal site "
            + "smtpd smtplib sndhdr socket socketserver sqlite3 sre_compile sre_constants "
            + "sre_parse ssl stat statistics string stringprep struct subprocess sunau symtable "
            + "sys sysconfig syslog tabnanny tarfile telnetlib tempfile termios textwrap this "
            + "threading time timeit token tokenize tomllib trace traceback tracemalloc tty "
            + "types typing unicodedata unittest urllib uu uuid venv warnings wave weakref "
            + "webbrowser wsgiref xdrlib xml xmlrpc zipapp zipfile zipimport zlib zoneinfo ";
        for (String s : all.split(" ")) {
            if (!s.isEmpty()) AVAILABLE.add(s);
        }
    }

    /** Friendly names for the modules users hit most. */
    private static final Map<String, String> HINTS =
            new LinkedHashMap<>();
    static {
        HINTS.put("numpy", "numpy（PyNova 预置库，打包 App 里没有）");
        HINTS.put("requests", "requests（PyNova 预置库，打包 App 里没有；可用标准库 urllib.request 代替）");
        HINTS.put("PIL", "PIL / Pillow（PyNova 预置库，打包 App 里没有）");
        HINTS.put("matplotlib", "matplotlib（PyNova 预置库，打包 App 里没有）");
        HINTS.put("flask", "flask（PyNova 预置库，打包 App 里没有；可用标准库 http.server 代替）");
        HINTS.put("cv2", "cv2 / OpenCV（Pip 库包，打包 App 里没有）");
        HINTS.put("pandas", "pandas（Pip 库包，打包 App 里没有）");
        HINTS.put("yaml", "yaml / PyYAML（打包 App 里没有）");
        HINTS.put("bs4", "bs4 / BeautifulSoup（打包 App 里没有）");
        HINTS.put("sklearn", "sklearn / scikit-learn（打包 App 里没有）");
        HINTS.put("Crypto", "Crypto / PyCryptodome（打包 App 里没有）");
        HINTS.put("serial", "serial / pyserial（打包 App 里没有）");
        HINTS.put("dotenv", "dotenv / python-dotenv（打包 App 里没有）");
        HINTS.put("tkinter", "tkinter（模板标准库不带；界面请用布局控件 + pynova_ui）");
        HINTS.put("turtle", "turtle（模板标准库不带）");
        HINTS.put("curses", "curses（模板标准库不带）");
    }

    // vc365: module names are Python identifiers, which are
    // Unicode -- import 工具 (a project 工具.py, or a missing
    // one) was invisible to the ASCII-only patterns.
    private static final String IDENT =
            "[\\p{L}_][\\p{L}\\p{Mn}\\p{Mc}\\p{Nd}\\p{Pc}_]*";
    private static final Pattern IMPORT_RE = Pattern.compile(
            "^\\s*import\\s+(.+)$");
    private static final Pattern FROM_RE = Pattern.compile(
            "^\\s*from\\s+(\\.*)(" + IDENT + "(?:\\." + IDENT
                    + ")*)?\\s+import\\s+(.+)$");
    private static final Pattern DYNAMIC_RE = Pattern.compile(
            "(?:__import__|import_module)\\s*\\(\\s*['\"](" + IDENT
                    + "(?:\\." + IDENT + ")*)['\"]");
    private static final Pattern NAME_RE = Pattern.compile(
            "^(" + IDENT + "(?:\\." + IDENT + ")*)");

    /** One problem per missing module, in first-seen order. */
    static List<String> scan(File projectDir) {
        List<String> problems = new ArrayList<>();
        if (projectDir == null || !projectDir.isDirectory()) {
            return problems;
        }
        Set<String> projectModules = new HashSet<>();
        File[] root = projectDir.listFiles();
        if (root != null) {
            for (File f : root) {
                String n = f.getName();
                if (f.isFile() && n.endsWith(".py")) {
                    projectModules.add(n.substring(0, n.length() - 3));
                } else if (f.isDirectory()
                        && !n.equals("__pycache__")
                        && containsPy(f)) {
                    projectModules.add(n);
                }
            }
        }
        List<File> pyFiles = new ArrayList<>();
        collectPy(projectDir, pyFiles, 0);
        // main.py first so its problems lead the list.
        pyFiles.sort((a, b) -> {
            boolean am = a.getName().equals("main.py");
            boolean bm = b.getName().equals("main.py");
            if (am != bm) return am ? -1 : 1;
            return a.getPath().compareTo(b.getPath());
        });
        Map<String, String> missing = new LinkedHashMap<>();
        for (File f : pyFiles) {
            String rel = relPath(projectDir, f);
            // A huge .py must not be read whole on the pack
            // click (main thread): name it as unchecked instead
            // of silently passing or OOMing.
            if (f.length() > 2L * 1048576) {
                missing.put("big:" + rel, "· " + rel
                        + " 太大（超过 2 MB），依赖检测已跳过这个文件，"
                        + "打包前请自己确认它 import 的库");
                continue;
            }
            String src;
            try (java.io.FileInputStream in =
                    new java.io.FileInputStream(f);
                    java.io.ByteArrayOutputStream buf =
                    new java.io.ByteArrayOutputStream()) {
                byte[] chunk = new byte[8192];
                int n;
                while ((n = in.read(chunk)) > 0) {
                    buf.write(chunk, 0, n);
                }
                src = new String(buf.toByteArray(),
                        StandardCharsets.UTF_8);
            } catch (Exception e) {
                continue;
            }
            scanSource(src, rel, f, projectDir, projectModules,
                    missing);
        }
        problems.addAll(missing.values());
        return problems;
    }

    private static boolean containsPy(File dir) {
        return containsPy(dir, 0);
    }

    // Depth caps: a symlink cycle inside the project used to
    // recurse until StackOverflow on the pack click.
    private static boolean containsPy(File dir, int depth) {
        return containsPy(dir, depth, new HashSet<>());
    }

    // vc365: depth cap alone did not stop a symlink fan-out
    // (each level branching into several links back to an
    // ancestor = exponential listFiles calls on the pack
    // click). Canonical-dir visited set bounds it to the
    // real directory count.
    private static boolean containsPy(File dir, int depth,
            Set<String> visited) {
        if (depth > 12) return false;
        try {
            if (!visited.add(dir.getCanonicalPath())) return false;
        } catch (Exception e) {
            return false;
        }
        File[] fs = dir.listFiles();
        if (fs == null) return false;
        for (File f : fs) {
            if (f.isFile() && f.getName().endsWith(".py")) return true;
            if (f.isDirectory() && !f.getName().equals("__pycache__")
                    && containsPy(f, depth + 1, visited)) return true;
        }
        return false;
    }

    private static void collectPy(File dir, List<File> out, int depth) {
        collectPy(dir, out, depth, new HashSet<>());
    }

    private static void collectPy(File dir, List<File> out, int depth,
            Set<String> visited) {
        if (depth > 12 || out.size() >= 2000) return;
        try {
            if (!visited.add(dir.getCanonicalPath())) return;
        } catch (Exception e) {
            return;
        }
        File[] fs = dir.listFiles();
        if (fs == null) return;
        for (File f : fs) {
            if (out.size() >= 2000) return;
            if (f.isDirectory()) {
                if (!f.getName().equals("__pycache__")) {
                    collectPy(f, out, depth + 1, visited);
                }
            } else if (f.getName().endsWith(".py")) {
                out.add(f);
            }
        }
    }

    private static String relPath(File base, File f) {
        String b = base.getAbsolutePath();
        String p = f.getAbsolutePath();
        return p.startsWith(b) ? p.substring(b.length() + 1) : f.getName();
    }

    private static void scanSource(String src, String rel, File file,
            File projectDir, Set<String> projectModules,
            Map<String, String> missing) {
        // Dynamic imports: check the literal, but not mentions
        // inside comments / docstrings (false positives there
        // blocked packing with a scary dialog for dead text).
        Matcher dyn = DYNAMIC_RE.matcher(
                stripCommentsAndDocstrings(src));
        while (dyn.find()) {
            checkTop(dyn.group(1), rel, projectModules, missing);
        }
        String clean = stripStringsAndComments(src);
        String[] rawLines = clean.split("\n", -1);
        // Join backslash continuations and parenthesised
        // from-imports into logical lines.
        List<String> lines = new ArrayList<>();
        StringBuilder pending = null;
        for (String line : rawLines) {
            String l = line;
            if (pending != null) {
                pending.append(' ').append(l.trim());
                if (parenBalance(pending.toString()) <= 0
                        && !l.trim().endsWith("\\")) {
                    lines.add(pending.toString());
                    pending = null;
                }
                continue;
            }
            if (l.trim().endsWith("\\")) {
                pending = new StringBuilder(
                        l.substring(0, l.lastIndexOf('\\')));
            } else if (FROM_RE.matcher(l).matches()
                    && parenBalance(l) > 0) {
                pending = new StringBuilder(l);
            } else {
                lines.add(l);
            }
        }
        if (pending != null) lines.add(pending.toString());

        // Guard tracking: imports inside try: / TYPE_CHECKING
        // blocks are optional and never flagged.
        List<Integer> guardIndents = new ArrayList<>();
        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) continue;
            int indent = indentOf(line);
            while (!guardIndents.isEmpty()
                    && indent <= guardIndents.get(
                            guardIndents.size() - 1)
                    && !trimmed.startsWith("except")
                    && !trimmed.startsWith("finally")
                    && !trimmed.startsWith("else")) {
                guardIndents.remove(guardIndents.size() - 1);
            }
            boolean guarded = !guardIndents.isEmpty()
                    && indent > guardIndents.get(
                            guardIndents.size() - 1);
            if (trimmed.equals("try:") || trimmed.startsWith("try:")
                    || trimmed.contains("TYPE_CHECKING")) {
                if (trimmed.endsWith(":")) guardIndents.add(indent);
            }
            if (guarded) continue;

            // vc365: imports after ';' or in a one-line suite
            // (x = 1; import numpy / if True: import numpy /
            // def f(): import numpy) were invisible to the
            // anchored patterns and packed into a crashing app.
            // Split into simple statements and check each;
            // strings/comments are already stripped, so ';'
            // and ':' here are real syntax.
            if (trimmed.startsWith("try:")
                    || trimmed.startsWith("except")
                    && trimmed.contains(":")
                    || trimmed.startsWith("finally:")
                    || trimmed.contains("TYPE_CHECKING")
                    && trimmed.contains(":")) {
                // One-line guarded suite: try:/except:/
                // TYPE_CHECKING: import stays optional.
                continue;
            }
            for (String stmt : splitSimple(line)) {
                checkImportStmt(stmt, rel, file, projectDir,
                        projectModules, missing);
            }
        }
    }

    private static List<String> splitSimple(String line) {
        List<String> out = new ArrayList<>();
        int depth = 0;
        int start = 0;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '(' || c == '[' || c == '{') depth++;
            else if (c == ')' || c == ']' || c == '}') depth--;
            else if (depth == 0 && (c == ';' || c == ':')) {
                // ':' also appears in slices/annotations/dicts
                // at depth 0 only in annotations and lambdas;
                // a following import/from is what matters, and
                // checkImportStmt only matches anchored
                // import/from, so extra splits are harmless.
                // Walrus := must not split.
                if (c == ':' && i + 1 < line.length()
                        && line.charAt(i + 1) == '=') {
                    i++;
                    continue;
                }
                out.add(line.substring(start, i));
                start = i + 1;
            }
        }
        out.add(line.substring(start));
        return out;
    }

    private static void checkImportStmt(String line, String rel,
            File file, File projectDir, Set<String> projectModules,
            Map<String, String> missing) {
            Matcher im = IMPORT_RE.matcher(line);
            if (im.matches()) {
                for (String part : im.group(1).split("[,;]")) {
                    String seg = part.trim();
                    if (seg.startsWith("import ")) {
                        seg = seg.substring(7).trim();
                    }
                    Matcher nm = NAME_RE.matcher(seg);
                    if (nm.find()) {
                        checkTop(nm.group(1), rel, projectModules,
                                missing);
                    }
                }
                return;
            }
            Matcher fm = FROM_RE.matcher(line);
            if (fm.matches()) {
                String dots = fm.group(1);
                String mod = fm.group(2);
                if (dots != null && !dots.isEmpty()) {
                    checkRelative(dots.length(), mod, fm.group(3),
                            rel, file, projectDir, missing);
                } else if (mod != null) {
                    checkTop(mod, rel, projectModules, missing);
                }
            }
    }

    private static int parenBalance(String s) {
        int bal = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '(') bal++;
            else if (c == ')') bal--;
        }
        return bal;
    }

    private static int indentOf(String line) {
        int n = 0;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == ' ') n++;
            else if (c == '\t') n += 8;
            else break;
        }
        return n;
    }

    private static void checkTop(String dotted, String rel,
            Set<String> projectModules,
            Map<String, String> missing) {
        if (dotted == null || dotted.isEmpty()) return;
        String top = dotted.split("\\.")[0];
        if (AVAILABLE.contains(top)
                || projectModules.contains(top)) {
            return;
        }
        if (missing.containsKey(top)) return;
        String hint = HINTS.get(top);
        String label = hint != null ? hint
                : top + "（非标准库，打包 App 里没有）";
        missing.put(top, "· " + label + " —— " + rel + " 里 import 了它，"
                + "打包出的 App 运行到这里会报 ModuleNotFoundError");
    }

    private static void checkRelative(int dots, String mod,
            String imported, String rel, File file, File projectDir,
            Map<String, String> missing) {
        // Resolve the target inside the project tree.
        File dir = file.getParentFile();
        for (int i = 1; i < dots && dir != null; i++) {
            dir = dir.getParentFile();
        }
        List<String> targets = new ArrayList<>();
        if (mod != null && !mod.isEmpty()) {
            targets.add(mod.replace('.', '/'));
        } else if (imported != null) {
            String names = imported.replace("(", " ")
                    .replace(")", " ");
            for (String part : names.split(",")) {
                Matcher nm = NAME_RE.matcher(part.trim());
                if (nm.find()) targets.add(nm.group(1));
            }
        }
        boolean isMain = rel.equals("main.py");
        for (String t : targets) {
            String key = "rel:" + rel + ":" + t;
            if (missing.containsKey(key)) continue;
            boolean exists = dir != null
                    && (new File(dir, t + ".py").isFile()
                    || new File(dir, t).isDirectory());
            String shown = t.replace('/', '.');
            if (!exists) {
                missing.put(key, "· 相对导入 ." + shown
                        + " 在工程里找不到对应文件 —— " + rel
                        + " 运行到这里会报 ModuleNotFoundError");
            } else if (isMain) {
                missing.put(key, "· main.py 里的相对导入 ." + shown
                        + " 运行会报错（main.py 没有父包）—— 改成 import "
                        + shown + " 即可");
            }
        }
    }

    /** Drop comments and triple-quoted blocks, keep single-line
     *  string literals so __import__('x') stays visible. */
    private static String stripCommentsAndDocstrings(String src) {
        StringBuilder out = new StringBuilder(src.length());
        int i = 0;
        int n = src.length();
        while (i < n) {
            char c = src.charAt(i);
            if (c == '#') {
                while (i < n && src.charAt(i) != '\n') i++;
                continue;
            }
            if (c == '\'' || c == '"') {
                boolean triple = i + 2 < n
                        && src.charAt(i + 1) == c
                        && src.charAt(i + 2) == c;
                if (triple) {
                    i += 3;
                    while (i < n) {
                        if (src.charAt(i) == '\\') { i += 2; continue; }
                        if (src.charAt(i) == c && i + 2 < n
                                && src.charAt(i + 1) == c
                                && src.charAt(i + 2) == c) {
                            i += 3;
                            break;
                        }
                        if (src.charAt(i) == '\n') out.append('\n');
                        i++;
                    }
                    out.append("''");
                    continue;
                }
                // Single-line string: copy verbatim.
                out.append(c);
                i++;
                while (i < n && src.charAt(i) != '\n') {
                    char d = src.charAt(i);
                    out.append(d);
                    i++;
                    if (d == '\\' && i < n) {
                        out.append(src.charAt(i));
                        i++;
                    } else if (d == c) {
                        break;
                    }
                }
                continue;
            }
            out.append(c);
            i++;
        }
        return out.toString();
    }

    /** Remove string literals and comments, keeping newlines
     *  and indentation so line-based parsing stays aligned. */
    private static String stripStringsAndComments(String src) {
        StringBuilder out = new StringBuilder(src.length());
        int i = 0;
        int n = src.length();
        while (i < n) {
            char c = src.charAt(i);
            if (c == '#') {
                while (i < n && src.charAt(i) != '\n') i++;
                continue;
            }
            if (c == '\'' || c == '"') {
                boolean triple = i + 2 < n
                        && src.charAt(i + 1) == c
                        && src.charAt(i + 2) == c;
                if (triple) {
                    i += 3;
                    while (i < n) {
                        if (src.charAt(i) == '\\') { i += 2; continue; }
                        if (src.charAt(i) == c && i + 2 < n
                                && src.charAt(i + 1) == c
                                && src.charAt(i + 2) == c) {
                            i += 3;
                            break;
                        }
                        if (src.charAt(i) == '\n') out.append('\n');
                        i++;
                    }
                    out.append("''");
                } else {
                    i++;
                    while (i < n && src.charAt(i) != '\n') {
                        if (src.charAt(i) == '\\') { i += 2; continue; }
                        if (src.charAt(i) == c) { i++; break; }
                        i++;
                    }
                    out.append("''");
                }
                continue;
            }
            out.append(c);
            i++;
        }
        return out.toString();
    }
}
