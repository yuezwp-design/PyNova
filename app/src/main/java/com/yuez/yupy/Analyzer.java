package com.yuez.yupy;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Real-time code analysis for the editor, PyCharm-style: syntax errors,
 * unresolved names, unused imports and common logic warnings, each with
 * an exact line/column span and, where it is safe, a one-tap quick fix.
 *
 * Pure Java on purpose: the Python interpreter only runs in the :run
 * process (so user code can be hard-stopped), therefore the editor
 * process cannot call ast.compile. Strings and comments are masked out
 * in place (same length, offsets preserved) before every check, so
 * keyword/name checks never fire inside literals. Levels mirror the
 * five settings toggles: fatal / error / warning / convention / refactor.
 */
public final class Analyzer {
    public static final String FATAL = "fatal";
    public static final String ERROR = "error";
    public static final String WARNING = "warning";
    public static final String CONVENTION = "convention";
    public static final String REFACTOR = "refactor";

    public static final class Issue {
        public final int line;      // 1-based
        public final int col;       // 1-based, inclusive
        public final int endCol;    // 1-based, exclusive
        public final String level;
        public final String code;
        public final String message;
        public final String suggestion;
        // Quick fix: replace source[fixFrom, fixTo) with fixText.
        // fixFrom < 0 means "advice only, no safe automatic fix".
        public final String fixLabel;
        public final int fixFrom;
        public final int fixTo;
        public final String fixText;

        Issue(int line, String level, String message) {
            this(line, 1, 2, level, "", message, "", null, -1, -1, null);
        }

        Issue(int line, int col, int endCol, String level, String code,
              String message, String suggestion,
              String fixLabel, int fixFrom, int fixTo, String fixText) {
            this.line = line;
            this.col = Math.max(1, col);
            this.endCol = Math.max(this.col + 1, endCol);
            this.level = level;
            this.code = code;
            this.message = message;
            this.suggestion = suggestion == null ? "" : suggestion;
            this.fixLabel = fixLabel;
            this.fixFrom = fixFrom;
            this.fixTo = fixTo;
            this.fixText = fixText;
        }

        public boolean hasFix() {
            return fixLabel != null && fixFrom >= 0 && fixTo >= fixFrom && fixText != null;
        }

        public boolean severe() {
            return FATAL.equals(level) || ERROR.equals(level);
        }
    }

    public static final class Pos {
        public final int line;
        public final int col;

        Pos(int line, int col) {
            this.line = line;
            this.col = col;
        }
    }

    private static final Set<String> KEYWORDS = new HashSet<>(Arrays.asList(
            "False", "None", "True", "and", "as", "assert", "async", "await",
            "break", "class", "continue", "def", "del", "elif", "else",
            "except", "finally", "for", "from", "global", "if", "import",
            "in", "is", "lambda", "nonlocal", "not", "or", "pass", "raise",
            "return", "try", "while", "with", "yield", "match", "case"));

    private static final Set<String> BUILTINS = new HashSet<>(Arrays.asList(
            "abs", "aiter", "all", "anext", "any", "ascii", "bin", "bool",
            "breakpoint", "bytearray", "bytes", "callable", "chr",
            "classmethod", "compile", "complex", "delattr", "dict", "dir",
            "divmod", "enumerate", "eval", "exec", "filter", "float",
            "format", "frozenset", "getattr", "globals", "hasattr", "hash",
            "help", "hex", "id", "input", "int", "isinstance", "issubclass",
            "iter", "len", "list", "locals", "map", "max", "memoryview",
            "min", "next", "object", "oct", "open", "ord", "pow", "print",
            "property", "range", "repr", "reversed", "round", "set",
            "setattr", "slice", "sorted", "staticmethod", "str", "sum",
            "super", "tuple", "type", "vars", "zip", "__import__",
            "ArithmeticError", "AssertionError", "AttributeError",
            "BaseException", "BlockingIOError", "BrokenPipeError",
            "BufferError", "BytesWarning", "ChildProcessError",
            "ConnectionAbortedError", "ConnectionError",
            "ConnectionRefusedError", "ConnectionResetError",
            "DeprecationWarning", "EOFError", "EnvironmentError", "Exception",
            "FileExistsError", "FileNotFoundError", "FloatingPointError",
            "FutureWarning", "GeneratorExit", "IOError", "ImportError",
            "ImportWarning", "IndentationError", "IndexError",
            "InterruptedError", "IsADirectoryError", "KeyError",
            "KeyboardInterrupt", "LookupError", "MemoryError",
            "ModuleNotFoundError", "NameError", "NotADirectoryError",
            "NotImplemented", "NotImplementedError", "OSError",
            "OverflowError", "PendingDeprecationWarning", "PermissionError",
            "ProcessLookupError", "RecursionError", "ReferenceError",
            "ResourceWarning", "RuntimeError", "RuntimeWarning",
            "StopAsyncIteration", "StopIteration", "SyntaxError",
            "SyntaxWarning", "SystemError", "SystemExit", "TabError",
            "TimeoutError", "TypeError", "UnboundLocalError",
            "UnicodeDecodeError", "UnicodeEncodeError", "UnicodeError",
            "UnicodeTranslateError", "UnicodeWarning", "UserWarning",
            "ValueError", "Warning", "ZeroDivisionError",
            "Ellipsis", "ExceptionGroup", "BaseExceptionGroup",
            "EncodingWarning", "WindowsError",
            "self", "cls", "__name__", "__file__", "__doc__", "__package__",
            "__loader__", "__spec__", "__builtins__", "__cached__", "__path__",
            "__annotations__", "__all__", "__debug__"));

    // Python identifiers are Unicode (XID): Chinese variable/function/
    // class names are legal and must be scanned like ASCII ones.
    // The old ASCII-only [A-Za-z_]\\w* never matched e.g. 条件, so an
    // undefined Chinese name produced no issue, no 爆红, clean status bar.
    private static final String IDENT_SRC =
            "[\\p{L}_][\\p{L}\\p{Mn}\\p{Mc}\\p{Nd}\\p{Pc}_]*";
    private static final Pattern IDENT = Pattern.compile(IDENT_SRC);
    // ASCII-only lines match IDENT_SRC exactly with this cheaper
    // pattern (\p{L}/\p{Nd}/\p{Pc} restricted to ASCII are
    // [A-Za-z]/[0-9]/_); most code lines are ASCII, and the Unicode
    // classes are the expensive part of every identifier scan.
    private static final Pattern IDENT_ASCII =
            Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");

    private static Pattern identPatternFor(String text) {
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) > 127) return IDENT;
        }
        return IDENT_ASCII;
    }
    private static final Pattern DEF_HEAD = Pattern.compile(
            "^(\\s*)(?:async\\s+)?def\\s+(" + IDENT_SRC + ")\\s*(?:\\[[^\\]]*\\])?\\s*\\(");
    private static final Pattern CLASS_HEAD = Pattern.compile(
            "^(\\s*)class\\s+(" + IDENT_SRC + ")");
    private static final Pattern HEADER_WORD = Pattern.compile(
            "^(async\\s+def|async\\s+for|async\\s+with|def|class|if|elif|else|"
                    + "for|while|try|except|finally|with|match|case)\\b");
    private static final Pattern EQ_NONE = Pattern.compile(
            "(==|!=)\\s*(None|True|False)\\b|\\b(None|True|False)\\s*(==|!=)");
    // Hoisted out of per-statement / per-line loops (v1.9.0 speed):
    // analyze() runs on every edit, so compiling these per statement
    // dominated typing latency on large files. Compile once here.
    private static final Pattern SOFT_KW_VAR = Pattern.compile(
            "^(match\\s*(?![\\w])\\s*(=|\\+=|-=|\\*=|/=|\\.|\\(|,|:)"
                    + "|case\\s*(=|\\+=|-=|\\*=|/=|\\.|,|:))");
    private static final Pattern WS_RUN = Pattern.compile("\\s+");
    private static final Pattern STAR_PREFIX = Pattern.compile("^\\*{1,2}");
    private static final Pattern AS_PAT = Pattern.compile(
            "\\bas\\s+(" + IDENT_SRC + ")");
    private static final Pattern FOR_PAT = Pattern.compile(
            "\\bfor\\s+(" + IDENT_SRC
                    + "(?:\\s*,\\s*" + IDENT_SRC + ")*)\\s+in\\b");
    private static final Pattern LAMBDA_PAT =
            Pattern.compile("\\blambda\\s*([^:\\n]*):");
    private static final Pattern WALRUS_PAT =
            Pattern.compile("(" + IDENT_SRC + ")\\s*:=");
    private static final Pattern GLOBAL_PAT = Pattern.compile(
            "^\\s*(?:global|nonlocal)\\s+([\\p{L}\\p{Nd}_\\s,]+)");
    private static final Pattern ANNOTATED_PAT = Pattern.compile(
            "^\\s*(" + IDENT_SRC + ")\\s*:[^=\\n]*(?:=(?!=)|$)");
    private static final Pattern CASE_PAT = Pattern.compile(
            "^\\s*case\\s+(" + IDENT_SRC + ")\\s*:");
    private static final Pattern GENERIC_HEAD = Pattern.compile(
            "^\\s*(?:async\\s+)?(?:def|class)\\s+" + IDENT_SRC
                    + "\\s*\\[([^\\]]+)\\]");
    private static final Pattern EXEC_EVAL =
            Pattern.compile("\\b(?:exec|eval)\\s*\\(");
    private static final Pattern IMPORT_AS = Pattern.compile(
            "^([\\w.]+)\\s+as\\s+(" + IDENT_SRC + ")$");
    private static final Pattern IDENT_FULL = Pattern.compile(IDENT_SRC);
    private static final Pattern UNREACHABLE_HEAD =
            Pattern.compile("^(return|raise|break|continue)\\b");
    private static final Pattern EMPTY_CONDITION =
            Pattern.compile("^(if|elif|while)\\s*:(?!:)");
    private static final Pattern FOR_IN =
            Pattern.compile("(?s)\\bfor\\b.+\\bin\\b");
    private static final Pattern COND_ASSIGN =
            Pattern.compile("(?<![=!<>+\\-*/%&|^:])=(?!=)");
    private static final Pattern FROM_ONLY =
            Pattern.compile("^from\\s+[\\w.]+$");
    private static final Pattern BAD_ASSIGN =
            Pattern.compile("^(True|False|None|\\d[\\w.]*)\\s*=(?!=)");
    private static final Pattern PY2_PRINT =
            Pattern.compile("^print\\s+[A-Za-z_\"'\u00a7]");
    private static final Pattern RETURN_HEAD = Pattern.compile("^return\\b");
    private static final Pattern YIELD_HEAD = Pattern.compile("^yield\\b");
    private static final Pattern LOOP_HEAD =
            Pattern.compile("^(break|continue)\\b");
    private static final Pattern MUTABLE_DEFAULT = Pattern.compile(
            "=\\s*(\\[\\s*\\]|\\{\\s*\\}|set\\(\\s*\\)"
                    + "|list\\(\\s*\\)|dict\\(\\s*\\))");
    private static final Pattern BARE_EXCEPT =
            Pattern.compile("^\\s*except\\s*:");
    private static final Pattern STAR_IMPORT = Pattern.compile(
            "^\\s*from\\s+[\\w.]+\\s+import\\s+\\*");
    private static final Pattern TYPE_CMP =
            Pattern.compile("\\btype\\s*\\([^)]*\\)\\s*(==|!=)");
    private static final Pattern SNAKE_NAME =
            Pattern.compile("[a-z_][a-z0-9_]*");
    private static final Pattern CAMEL_NAME =
            Pattern.compile("_?[A-Z][A-Za-z0-9]*");
    private static final Pattern LOCAL_ASSIGN = Pattern.compile(
            "^(\\s+)(" + IDENT_SRC + ")\\s*(?::[^=]+)?=(?!=)");
    // Hoisted (289 hot-path): stmtBindings runs per statement
    // per analysis and compiled these four patterns on every
    // call; the comprehension re-check compiled FOR_WORD per
    // inline-bound identifier.
    private static final Pattern TYPE_ALIAS = Pattern.compile(
            "^\\s*type\\s+(" + IDENT_SRC + ")\\s*(?:\\[([^\\]]+)\\])?\\s*=(?!=)");
    private static final Pattern FOR_WORD = Pattern.compile("\\bfor\\s+");
    private static final Pattern AS_WORD = Pattern.compile("\\bas\\s+");
    private static final Pattern DEL_WORD = Pattern.compile("\\bdel\\s+");
    private static final Pattern IMPORT_WORD =
            Pattern.compile("\\bimport\\b");
    private static final Pattern AUG_ASSIGN = Pattern.compile(
            "^\\s*(" + IDENT_SRC + ")\\s*(?:\\+|-|\\*\\*|\\*|//|/|%|@|&|\\||\\^|<<|>>)=",
            Pattern.MULTILINE);
    private static final Pattern NUMBER_OK = Pattern.compile(
            "(\\d[\\d_]*)?(\\.\\d[\\d_]*)?([eE][+-]?\\d[\\d_]*)?[jJ]?"
                    + "|\\d[\\d_]*\\.([eE][+-]?\\d[\\d_]*)?[jJ]?");

    private Analyzer() {}

    private static boolean isAsciiName(String name) {
        for (int i = 0; i < name.length(); i++) {
            if (name.charAt(i) > 127) return false;
        }
        return true;
    }

    // ---------------- internal model ----------------

    private static final class Stmt {
        int startLine;      // 0-based
        int endLine;        // 0-based inclusive
        int indent;         // visual indent of first line
        String text;        // masked text, lines joined with \n
        String trimmed;
        boolean header;     // compound statement header
        boolean expectsBlock;
        String headWord = "";
        // Bind caches (289 hot-path): stmtBindings/paramBinds
        // were recomputed 3-4x per statement per analysis
        // (collectDefined, scope precollect, sequential pass,
        // colon re-check). text/trimmed are set once when the
        // statement is built, before any check runs, and no
        // caller mutates the returned lists.
        List<Bind> bindsCache;
        List<Bind> paramBindsCache;
        // vc364: scope assignment lives on the statement
        // itself; checkUndefinedNames used two HashMaps keyed
        // by Stmt identity plus a get() per statement per pass.
        Scope scopeRef;
        Scope childScopeRef;
        // vc365: DEF_HEAD/CLASS_HEAD ran 3x per def/class
        // (checkStructure, checkHeader, checkLongFunctions).
        String defNameCache;
        boolean defNameDone;
    }

    private static final class Frame {
        final int indent;
        final String kind;
        final int line;     // 1-based header line
        final String name;

        Frame(int indent, String kind, int line, String name) {
            this.indent = indent;
            this.kind = kind;
            this.line = line;
            this.name = name;
        }
    }

    private static final class ImportInfo {
        String name;
        int line;           // 1-based
        int col;
        int stmtStartLine;  // 0-based
        int stmtEndLine;
        boolean singleOnLine;
    }

    private static final class Ctx {
        String source;
        String[] rawLines;
        String[] maskedLines;
        boolean[] stringCont;
        int[] lineStarts;
        List<Issue> out = new ArrayList<>();
        List<Stmt> stmts = new ArrayList<>();
        Set<String> defined = new HashSet<>();
        List<ImportInfo> imports = new ArrayList<>();
        boolean starImport;
        boolean dynamicNames;
        Map<String, Integer> identCountsAll; // lazy, shared by checks
        int maxLineLength;

        int offset(int line0, int col0) {
            return lineStarts[line0] + col0;
        }

        void add(int line, int col, int endCol, String level, String code,
                 String message, String suggestion) {
            out.add(new Issue(line, col, endCol, level, code, message,
                    suggestion, null, -1, -1, null));
        }

        void addFix(int line, int col, int endCol, String level, String code,
                    String message, String suggestion,
                    String fixLabel, int fixFrom, int fixTo, String fixText) {
            out.add(new Issue(line, col, endCol, level, code, message,
                    suggestion, fixLabel, fixFrom, fixTo, fixText));
        }
    }

    /** True when the character before offset sits inside a string
     *  literal or comment (f-string replacement fields count as
     *  code). Used to suppress completion inside literals. */
    public static boolean isLiteralAt(String source, int offset) {
        if (source == null || offset <= 0 || offset > source.length()) {
            return false;
        }
        char raw = source.charAt(offset - 1);
        if (raw == ' ' || raw == '\t' || raw == '\n') return false;
        try {
            Ctx ctx = new Ctx();
            ctx.source = source;
            ctx.rawLines = source.split("\n", -1);
            ctx.stringCont = new boolean[ctx.rawLines.length];
            ctx.lineStarts = new int[ctx.rawLines.length];
            int pos = 0;
            for (int i = 0; i < ctx.rawLines.length; i++) {
                ctx.lineStarts[i] = pos;
                pos += ctx.rawLines[i].length() + 1;
            }
            String masked = mask(ctx);
            return masked.charAt(offset - 1) == ' ';
        } catch (Throwable t) {
            return false;
        }
    }

    // ---------------- entry point ----------------

    private static String cachedSource;
    private static int cachedMaxLen;
    private static List<Issue> cachedResult;

    public static List<Issue> analyze(String source, int maxLineLength) {
        synchronized (Analyzer.class) {
            // Identity first (301 hot-path4): the editor passes
            // its shared snapshot object, so a cache hit on the
            // same object used to still equals()-scan the whole
            // file (up to the 1.5M analysis cap) before hitting.
            if (source != null && (source == cachedSource
                    || source.equals(cachedSource))
                    && maxLineLength == cachedMaxLen && cachedResult != null) {
                return new ArrayList<>(cachedResult);
            }
        }
        List<Issue> result;
        try {
            result = analyzeUncached(source, maxLineLength);
        } catch (Throwable t) {
            // Analysis must never crash the editor (e.g. a regex the
            // Android ICU engine rejects). Degrade to no issues.
            return new ArrayList<>();
        }
        synchronized (Analyzer.class) {
            cachedSource = source;
            cachedMaxLen = maxLineLength;
            cachedResult = result;
        }
        return new ArrayList<>(result);
    }

    private static List<Issue> analyzeUncached(String source, int maxLineLength) {
        Ctx ctx = new Ctx();
        ctx.source = source == null ? "" : source;
        ctx.maxLineLength = maxLineLength <= 0 ? 100 : maxLineLength;
        // Blank test in place (299 hot-path): trim() copied
        // the whole source (any file ending in a newline)
        // on every analysis run just to test emptiness.
        if (isBlankLine(ctx.source)) return ctx.out;
        ctx.rawLines = ctx.source.split("\n", -1);
        ctx.stringCont = new boolean[ctx.rawLines.length];
        ctx.lineStarts = new int[ctx.rawLines.length];
        int pos = 0;
        for (int i = 0; i < ctx.rawLines.length; i++) {
            ctx.lineStarts[i] = pos;
            pos += ctx.rawLines[i].length() + 1;
        }
        String masked = mask(ctx);
        // mask() preserves length and every newline position
        // (literal chars are blanked one by one, '\n' never
        // overwritten), so masked line bounds are exactly
        // rawLines' bounds: slice by lineStarts instead of
        // a second regex split over the whole file (299).
        ctx.maskedLines = new String[ctx.rawLines.length];
        for (int i = 0; i < ctx.rawLines.length; i++) {
            int from = ctx.lineStarts[i];
            ctx.maskedLines[i] = masked.substring(from,
                    from + ctx.rawLines[i].length());
        }
        checkIllegalChars(ctx, masked);
        checkBrackets(ctx, masked);
        buildStatements(ctx);
        checkTokenSyntax(ctx, masked);
        collectDefinitions(ctx);
        checkStructure(ctx);
        checkLines(ctx);
        checkUnusedImports(ctx);
        checkUndefinedNames(ctx);
        ctx.out.sort((a, b) -> {
            if (a.line != b.line) return Integer.compare(a.line, b.line);
            int r = Integer.compare(rank(a.level), rank(b.level));
            return r != 0 ? r : Integer.compare(a.col, b.col);
        });
        if (ctx.out.size() > 300) {
            return new ArrayList<>(ctx.out.subList(0, 300));
        }
        return ctx.out;
    }

    /** Illegal characters outside strings/comments (masked text):
     *  Chinese/full-width punctuation, $, backtick, stray backslash.
     *  Chinese identifiers stay legal. This mirrors what CPython's
     *  tokenizer rejects, with a concrete message and quick fix. */
    private static void checkIllegalChars(Ctx ctx, String masked) {
        int line = 1;
        int lineStart = 0;
        for (int i = 0; i < masked.length(); i++) {
            char c = masked.charAt(i);
            if (c == '\n') { line++; lineStart = i + 1; continue; }
            if (c == '\u00a7' || c == '\u00ab' || c == '\u00bb') continue;
            boolean illegal;
            if (c < 128) {
                illegal = c == '$' || c == '`'
                        || (c == '\\' && !(i + 1 < masked.length()
                                && masked.charAt(i + 1) == '\n'))
                        || (c < 32 && c != '\t' && c != '\r');
            } else {
                illegal = !Character.isLetterOrDigit(c) && c != '_';
            }
            if (!illegal) continue;
            int col = i - lineStart + 1;
            String fix;
            switch (c) {
                case '。': case '·': fix = "."; break;
                case '，': case '、': fix = ","; break;
                case '；': fix = ";"; break;
                case '：': fix = ":"; break;
                case '？': fix = "?"; break;
                case '！': fix = "!"; break;
                case '（': fix = "("; break;
                case '）': fix = ")"; break;
                case '【': fix = "["; break;
                case '】': fix = "]"; break;
                case '“': case '”': fix = "\""; break;
                case '‘': case '’': fix = "'"; break;
                case '…': fix = "..."; break;
                case '—': case '－': fix = "-"; break;
                case '～': fix = "~"; break;
                case '＠': fix = "@"; break;
                case '％': fix = "%"; break;
                case '＆': fix = "&"; break;
                case '＊': fix = "*"; break;
                case '＋': fix = "+"; break;
                case '／': fix = "/"; break;
                case '＜': fix = "<"; break;
                case '＞': fix = ">"; break;
                case '＝': fix = "="; break;
                case '｜': fix = "|"; break;
                default: fix = null; break;
            }
            String msg = "非法字符「" + c + "」"
                    + (fix != null ? "，是不是想写「" + fix + "」" : "");
            if (fix != null) {
                ctx.addFix(line, col, col + 1, FATAL, "illegal-char", msg,
                        "Python 代码里不能用这个字符，换成英文标点",
                        "换成 " + fix, i, i + 1, fix);
            } else {
                ctx.add(line, col, col + 1, FATAL, "illegal-char", msg,
                        "Python 代码里不能用这个字符");
            }
            if (ctx.out.size() > 50) return;
        }
    }

    private static int rank(String level) {
        switch (level) {
            case FATAL: return 0;
            case ERROR: return 1;
            case WARNING: return 2;
            case CONVENTION: return 3;
            default: return 4;
        }
    }

    // ---------------- masking strings / comments ----------------

    /**
     * Blank out string literals and comments, preserving length and
     * newlines so every offset stays valid. An f-string becomes a
     * string placeholder (§) followed by its replacement fields, each
     * wrapped in neutral boundary markers («): field code stays real
     * code for syntax/undefined checks, but literal text between two
     * fields can never make the fields look like adjacent operands
     * (f"{j}x{i}={i*j}" is not j i i*j). Nested f-strings, format-spec
     * nested fields, conversions, debug '=' and escaped braces are
     * handled by the same recursive scanner. Unclosed strings are
     * reported here (fatal) with a closing-quote quick fix when safe.
     */
    private static String mask(Ctx ctx) {
        String s = ctx.source;
        char[] m = s.toCharArray();
        int n = s.length();
        int i = 0;
        int[] state = {1, 0}; // line, lineStart
        while (i < n) {
            char c = s.charAt(i);
            if (c == '\n') {
                state[0]++;
                i++;
                state[1] = i;
                continue;
            }
            if (c == '#') {
                while (i < n && s.charAt(i) != '\n') m[i++] = ' ';
                continue;
            }
            if (c == '"' || c == '\'') {
                i = maskString(ctx, s, m, i, state);
                continue;
            }
            i++;
        }
        return new String(m);
    }

    /** Mask one string literal starting at its opening quote; returns
     *  the index just past it. state = {line, lineStart}, updated. */
    private static int maskString(Ctx ctx, String s, char[] m, int start,
            int[] state) {
        int n = s.length();
        char c = s.charAt(start);
        boolean fString = false;
        int p = start - 1;
        int prefixLen = 0;
        while (p >= 0 && prefixLen < 2
                && "rRbBfFuU".indexOf(s.charAt(p)) >= 0) {
            if (s.charAt(p) == 'f' || s.charAt(p) == 'F') fString = true;
            p--;
            prefixLen++;
        }
        if (p >= 0 && (Character.isLetterOrDigit(s.charAt(p))
                || s.charAt(p) == '_')) {
            fString = false; // quote right after a name, not a prefix
        } else {
            for (int k = p + 1; k < start; k++) m[k] = ' ';
        }
        boolean triple = start + 2 < n && s.charAt(start + 1) == c
                && s.charAt(start + 2) == c;
        int startLine = state[0];
        int startCol = start - state[1] + 1;
        int i = start + (triple ? 3 : 1);
        for (int k = start; k < i; k++) m[k] = ' ';
        m[start] = '§';
        // Frame stack inside an f-string: 'F' replacement field,
        // 'B' dict/set brace inside a field. Parallel lists track
        // format-spec mode, ()/[] depth and whether the field saw
        // any expression token (empty-field check).
        List<Character> frames = new ArrayList<>();
        List<Boolean> formatSpec = new ArrayList<>();
        List<Integer> brackets = new ArrayList<>();
        List<Boolean> sawExpr = new ArrayList<>();
        boolean closed = false;
        while (i < n) {
            char d = s.charAt(i);
            if (!frames.isEmpty()) {
                int top = frames.size() - 1;
                boolean inField = frames.get(top) == 'F';
                boolean inSpec = inField && formatSpec.get(top);
                if (inSpec) {
                    if (d == '{') {
                        m[i] = '«';
                        frames.add('F');
                        formatSpec.add(false);
                        brackets.add(0);
                        sawExpr.add(false);
                        i++;
                        continue;
                    }
                    if (d == '}') {
                        m[i] = '»';
                        frames.remove(top);
                        formatSpec.remove(top);
                        brackets.remove(top);
                        sawExpr.remove(top);
                        i++;
                        continue;
                    }
                    if (d == '\n') {
                        state[0]++;
                        state[1] = i + 1;
                        if (ctx.stringCont != null && state[0] - 1 < ctx.stringCont.length)
                            ctx.stringCont[state[0] - 1] = true;
                    } else {
                        m[i] = ' ';
                    }
                    i++;
                    continue;
                }
                // Field / dict-brace expression: real code, keep it.
                if (d == '"' || d == '\'') {
                    sawExpr.set(top, true);
                    i = maskString(ctx, s, m, i, state);
                    continue;
                }
                if (d == '#') {
                    while (i < n && s.charAt(i) != '\n') m[i++] = ' ';
                    continue;
                }
                if (d == '\n') {
                    state[0]++;
                    state[1] = i + 1;
                    if (ctx.stringCont != null && state[0] - 1 < ctx.stringCont.length)
                        ctx.stringCont[state[0] - 1] = true;
                    i++;
                    continue;
                }
                if (d == '(' || d == '[') {
                    brackets.set(top, brackets.get(top) + 1);
                    sawExpr.set(top, true);
                    i++;
                    continue;
                }
                if (d == ')' || d == ']') {
                    if (brackets.get(top) > 0) {
                        brackets.set(top, brackets.get(top) - 1);
                    }
                    sawExpr.set(top, true);
                    i++;
                    continue;
                }
                if (d == '{') {
                    sawExpr.set(top, true);
                    frames.add('B');
                    formatSpec.add(false);
                    brackets.add(0);
                    sawExpr.add(true);
                    i++;
                    continue;
                }
                if (d == '}') {
                    if (!inField) { // dict/set brace closes
                        frames.remove(top);
                        formatSpec.remove(top);
                        brackets.remove(top);
                        sawExpr.remove(top);
                        i++;
                        continue;
                    }
                    if (brackets.get(top) > 0) {
                        i++; // mismatched; bracket checker reports it
                        continue;
                    }
                    if (!sawExpr.get(top)) {
                        ctx.add(state[0], i - state[1] + 1,
                                i - state[1] + 2, FATAL, "fstring-empty",
                                "f-string 花括号里少了表达式",
                                "在 { } 里写变量或表达式");
                    }
                    m[i] = '»';
                    frames.remove(top);
                    formatSpec.remove(top);
                    brackets.remove(top);
                    sawExpr.remove(top);
                    i++;
                    continue;
                }
                if (inField && brackets.get(top) == 0 && d == ':'
                        && !(i + 1 < n && s.charAt(i + 1) == '=')) {
                    // Format-spec colon (slice/dict colons sit inside
                    // brackets or a brace frame and never reach here).
                    formatSpec.set(top, true);
                    m[i] = ' ';
                    i++;
                    continue;
                }
                if (inField && brackets.get(top) == 0 && d == '!'
                        && i + 1 < n
                        && "rsa".indexOf(s.charAt(i + 1)) >= 0
                        && nextSigIs(s, i + 2, ":}")) {
                    m[i] = ' ';
                    m[i + 1] = ' ';
                    i += 2;
                    continue;
                }
                if (inField && brackets.get(top) == 0 && d == '='
                        && (i + 1 >= n || s.charAt(i + 1) != '=')
                        && (i == 0 || "=<>!:".indexOf(s.charAt(i - 1)) < 0)
                        && nextSigIs(s, i + 1, ":}!")) {
                    m[i] = ' '; // debug specifier f"{x=}"
                    i++;
                    continue;
                }
                if (!Character.isWhitespace(d)) sawExpr.set(top, true);
                i++;
                continue;
            }
            // Literal text.
            if (d == '\\') {
                m[i] = ' ';
                if (i + 1 < n && s.charAt(i + 1) == '\n') {
                    state[0]++;
                    state[1] = i + 2;
                    if (ctx.stringCont != null && state[0] - 1 < ctx.stringCont.length)
                        ctx.stringCont[state[0] - 1] = true;
                } else if (i + 1 < n) {
                    m[i + 1] = ' ';
                }
                i += 2;
                continue;
            }
            if (d == '\n') {
                if (!triple) break;
                state[0]++;
                state[1] = i + 1;
                if (ctx.stringCont != null && state[0] - 1 < ctx.stringCont.length)
                    ctx.stringCont[state[0] - 1] = true;
                i++;
                continue;
            }
            if (fString && d == '{') {
                if (i + 1 < n && s.charAt(i + 1) == '{') {
                    m[i] = ' ';
                    m[i + 1] = ' ';
                    i += 2;
                    continue;
                }
                m[i] = '«';
                frames.add('F');
                formatSpec.add(false);
                brackets.add(0);
                sawExpr.add(false);
                i++;
                continue;
            }
            if (fString && d == '}') {
                if (i + 1 < n && s.charAt(i + 1) == '}') {
                    m[i] = ' ';
                    m[i + 1] = ' ';
                    i += 2;
                    continue;
                }
                ctx.add(state[0], i - state[1] + 1, i - state[1] + 2,
                        FATAL, "fstring-brace",
                        "f-string 里单个 } 不合法",
                        "字面花括号写成 }}");
                m[i] = ' ';
                i++;
                continue;
            }
            if (triple && d == c && i + 2 < n
                    && s.charAt(i + 1) == c && s.charAt(i + 2) == c) {
                m[i] = ' ';
                m[i + 1] = ' ';
                m[i + 2] = ' ';
                i += 3;
                closed = true;
                break;
            }
            if (!triple && d == c) {
                m[i] = ' ';
                i++;
                closed = true;
                break;
            }
            m[i] = ' ';
            i++;
        }
        if (!closed) {
            String quote = triple ? ("" + c + c + c) : ("" + c);
            int fixAt = triple ? n : lineEndOffset(ctx, startLine - 1);
            ctx.addFix(startLine, startCol, startCol + quote.length(),
                    FATAL, "unclosed-string", "字符串没有闭合",
                    "在字符串末尾补上 " + quote,
                    "补上 " + quote, fixAt, fixAt, quote);
        }
        return i;
    }

    /** Next non-space char from i is one of chars (or EOF counts). */
    private static boolean nextSigIs(String s, int i, String chars) {
        while (i < s.length() && (s.charAt(i) == ' '
                || s.charAt(i) == '\t')) i++;
        return i >= s.length() || chars.indexOf(s.charAt(i)) >= 0;
    }

    private static int lineEndOffset(Ctx ctx, int line0) {
        if (line0 < 0 || line0 >= ctx.rawLines.length) return ctx.source.length();
        String raw = ctx.rawLines[line0];
        int len = raw.length();
        while (len > 0 && (raw.charAt(len - 1) == ' '
                || raw.charAt(len - 1) == '\t')) len--;
        return ctx.lineStarts[line0] + len;
    }

    // ---------------- brackets ----------------

    private static void checkBrackets(Ctx ctx, String masked) {
        java.util.Deque<Character> stack = new java.util.ArrayDeque<>();
        java.util.Deque<int[]> where = new java.util.ArrayDeque<>();
        int line = 1;
        int lineStart = 0;
        for (int i = 0; i < masked.length(); i++) {
            char c = masked.charAt(i);
            if (c == '\n') {
                line++;
                lineStart = i + 1;
                continue;
            }
            if (c == '(' || c == '[' || c == '{') {
                stack.push(c);
                where.push(new int[]{line, i - lineStart + 1, i});
            } else if (c == ')' || c == ']' || c == '}') {
                char want = c == ')' ? '(' : c == ']' ? '[' : '{';
                if (stack.isEmpty() || stack.peek() != want) {
                    ctx.add(line, i - lineStart + 1, i - lineStart + 2,
                            FATAL, "bracket-mismatch",
                            "括号不匹配：多余的 " + c,
                            stack.isEmpty() ? "删掉这个 " + c + "，或在前面补上 " + want
                                    : "这里应该先闭合 " + stack.peek());
                    return;
                }
                stack.pop();
                where.pop();
            }
        }
        if (!stack.isEmpty()) {
            List<Character> open = new ArrayList<>(stack); // innermost first
            List<int[]> spots = new ArrayList<>(where);
            StringBuilder closers = new StringBuilder();
            for (char c : open) {
                closers.append(c == '(' ? ')' : c == '[' ? ']' : '}');
            }
            int lastNonEmpty = ctx.rawLines.length - 1;
            while (lastNonEmpty > 0
                    && isBlankLine(ctx.maskedLines[lastNonEmpty])) lastNonEmpty--;
            for (int k = 0; k < Math.min(3, open.size()); k++) {
                int[] spot = spots.get(k);
                // Appending closers at EOF is only a safe fix when the
                // unclosed bracket belongs to the last statement.
                boolean fixable = k == 0 && spot[0] - 1 >= lastNonEmpty - 2;
                if (fixable) {
                    ctx.addFix(spot[0], spot[1], spot[1] + 1,
                            FATAL, "unclosed-bracket",
                            "括号没有闭合：" + open.get(k),
                            "在文件末尾补上 " + closers,
                            "补上 " + closers,
                            ctx.source.length(), ctx.source.length(),
                            closers.toString());
                } else {
                    ctx.add(spot[0], spot[1], spot[1] + 1,
                            FATAL, "unclosed-bracket",
                            "括号没有闭合：" + open.get(k),
                            "补上对应的 " + (open.get(k) == '(' ? ")"
                                    : open.get(k) == '[' ? "]" : "}"));
                }
            }
        }
    }

    // ---------------- token-level syntax (true SyntaxError net) ----------------
    //
    // The editor process cannot run CPython compile() (the interpreter
    // lives in the :run process), so this is the compile() safety net:
    // a tokenizer over the masked source plus high-confidence grammar
    // rules for the SyntaxErrors the structural checks cannot see --
    // empty statements (;;), operator/operand adjacency, keyword
    // misuse, bad assignment targets, malformed numbers, duplicate
    // keyword arguments, positional-after-keyword, await/nonlocal
    // scope, incomplete statements and more. Strings are masked to a
    // single placeholder token, comments vanish, f-string fields stay
    // visible as code. Every rule is chosen to not fire on legal code;
    // the offline case set in tests/ pins both sides.

    private static final Set<String> HARD_KW = new HashSet<>(Arrays.asList(
            "False", "None", "True", "and", "as", "assert", "async",
            "await", "break", "class", "continue", "def", "del", "elif",
            "else", "except", "finally", "for", "from", "global", "if",
            "import", "in", "is", "lambda", "nonlocal", "not", "or",
            "pass", "raise", "return", "try", "while", "with", "yield"));
    private static final Set<String> BIN_OPS = new HashSet<>(Arrays.asList(
            "+", "-", "*", "/", "//", "%", "@", "**", "<<", ">>", "&",
            "|", "^", "==", "!=", "<", ">", "<=", ">="));
    private static final Set<String> ASSIGN_OPS = new HashSet<>(Arrays.asList(
            "=", "+=", "-=", "*=", "/=", "//=", "%=", "@=", "&=", "|=",
            "^=", "<<=", ">>=", "**="));
    private static final Set<String> KW_OPS = new HashSet<>(Arrays.asList(
            "and", "or", "in", "is"));

    private static final class Tok {
        String text;
        int line;   // 1-based
        int col;    // 1-based
        int off;
        int depth;  // bracket depth around this token
        boolean name;
        boolean number;
        boolean str;
        boolean fbound; // f-string field boundary (neutral separator)
        boolean fclose; // closing boundary: operand end (string value)

        Tok(String text, int line, int col, int off, int depth) {
            this.text = text;
            this.line = line;
            this.col = col;
            this.off = off;
            this.depth = depth;
        }

        // Keyword-kind memo (306 hot-path8): checkOneToken
        // asks hardKw/plainName/operandEnd/operandStart for
        // the same prev/cur token many times, and each ask
        // hashed the name into HARD_KW again. text never
        // changes after construction and name is set before
        // the token is published, so compute once per token.
        // 0 unknown, 1 hard keyword, 2 plain name.
        private byte kwKindH8;

        boolean is(String t) { return text.equals(t); }
        // vc364: operator-set membership memo. checkOneToken
        // hashed the same prev/cur text into BIN_OPS /
        // ASSIGN_OPS / KW_OPS many times per token; names,
        // numbers and strings can never be operators (KW_OPS
        // are the four name operators), so classify once.
        private byte opKind; // 8=computed, 1=bin, 2=assign, 4=kw
        private byte opKind() {
            if (opKind == 0) {
                byte k = 8;
                if (name) {
                    if (KW_OPS.contains(text)) k |= 4;
                } else if (!number && !str) {
                    if (BIN_OPS.contains(text)) k |= 1;
                    if (ASSIGN_OPS.contains(text)) k |= 2;
                }
                opKind = k;
            }
            return opKind;
        }
        boolean binOp() { return (opKind() & 1) != 0; }
        boolean assignOp() { return (opKind() & 2) != 0; }
        boolean kwOp() { return (opKind() & 4) != 0; }
        // vc364: operandExpected-after-this-token memo
        // (0 unknown, 1 yes, 2 no); the 25-way is()/contains
        // chain ran for every token as 'prev'.
        byte operandExpectedAfter;
        boolean nl() { return text.equals("\n"); }
        private byte kwKindH8() {
            if (kwKindH8 == 0) {
                kwKindH8 = HARD_KW.contains(text)
                        ? (byte) 1 : (byte) 2;
            }
            return kwKindH8;
        }
        boolean hardKw() { return name && kwKindH8() == 1; }
        boolean plainName() { return name && kwKindH8() == 2; }
        boolean operandEnd() {
            return plainName() || number || str || is("...") || is(")")
                    || is("]") || is("}") || is("True") || is("False")
                    || is("None");
        }
        boolean operandStart() {
            return plainName() || number || (str && !fclose) || is("...")
                    || is("True") || is("False") || is("None");
        }
    }

    // ASCII fast paths (306 hot-path8): tokenize/scanNumber
    // called Character.isLetter/isDigit/isLetterOrDigit for
    // every source char; those do Unicode table lookups.
    // ASCII results are exact by range, non-ASCII still
    // delegates to Character, so Unicode identifiers and
    // digits tokenize identically.
    private static boolean isLetterH8(char c) {
        return c < 128
                ? (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                : Character.isLetter(c);
    }

    private static boolean isDigitH8(char c) {
        return c < 128 ? c >= '0' && c <= '9'
                : Character.isDigit(c);
    }

    private static boolean isLetterOrDigitH8(char c) {
        return c < 128
                ? (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                        || (c >= '0' && c <= '9')
                : Character.isLetterOrDigit(c);
    }

    private static List<Tok> tokenize(Ctx ctx, String masked) {
        List<Tok> out = new ArrayList<>(
                Math.min(1 << 20, masked.length() / 4 + 16));
        int n = masked.length();
        int i = 0;
        int line = 1;
        int lineStart = 0;
        int depth = 0;
        while (i < n) {
            char c = masked.charAt(i);
            if (c == ' ' || c == '\t' || c == '\r') { i++; continue; }
            if (c == '\\' && i + 1 < n && masked.charAt(i + 1) == '\n') {
                i += 2;
                line++;
                lineStart = i;
                continue;
            }
            if (c == '\n') {
                boolean stringCont = line < ctx.stringCont.length
                        && ctx.stringCont[line];
                if (depth == 0 && !stringCont && !out.isEmpty()
                        && !out.get(out.size() - 1).nl()) {
                    out.add(new Tok("\n", line, i - lineStart + 1, i, 0));
                }
                i++;
                line++;
                lineStart = i;
                continue;
            }
            int col = i - lineStart + 1;
            if (c == '§' || c == '«' || c == '»') {
                Tok t = new Tok(String.valueOf(c), line, col, i, depth);
                t.str = c == '§' || c == '»';
                t.fbound = c != '§';
                t.fclose = c == '»';
                out.add(t);
                i++;
                continue;
            }
            if (isLetterH8(c) || c == '_') {
                int j = i + 1;
                while (j < n && (isLetterOrDigitH8(masked.charAt(j))
                        || masked.charAt(j) == '_')) j++;
                Tok t = new Tok(masked.substring(i, j), line, col, i, depth);
                t.name = true;
                out.add(t);
                i = j;
                continue;
            }
            if (isDigitH8(c)
                    || (c == '.' && i + 1 < n
                            && isDigitH8(masked.charAt(i + 1)))) {
                int j = scanNumber(masked, i);
                Tok t = new Tok(masked.substring(i, j), line, col, i, depth);
                t.number = true;
                out.add(t);
                i = j;
                continue;
            }
            // Operator dispatch by first char (306 hot-path8):
            // every punctuation token used to startsWith-probe
            // up to 5 three-char + 18 two-char operators, and
            // both arrays were allocated per analysis. The
            // switch preserves the exact longest-first result
            // for every operator in the old tables.
            String op = null;
            switch (c) {
                case '*':
                    op = masked.startsWith("**=", i) ? "**="
                            : masked.startsWith("**", i) ? "**"
                            : masked.startsWith("*=", i) ? "*=" : null;
                    break;
                case '/':
                    op = masked.startsWith("//=", i) ? "//="
                            : masked.startsWith("//", i) ? "//"
                            : masked.startsWith("/=", i) ? "/=" : null;
                    break;
                case '<':
                    op = masked.startsWith("<<=", i) ? "<<="
                            : masked.startsWith("<=", i) ? "<="
                            : masked.startsWith("<<", i) ? "<<" : null;
                    break;
                case '>':
                    op = masked.startsWith(">>=", i) ? ">>="
                            : masked.startsWith(">=", i) ? ">="
                            : masked.startsWith(">>", i) ? ">>" : null;
                    break;
                case '.':
                    op = masked.startsWith("...", i) ? "..." : null;
                    break;
                case ':':
                    op = masked.startsWith(":=", i) ? ":=" : null;
                    break;
                case '-':
                    op = masked.startsWith("->", i) ? "->"
                            : masked.startsWith("-=", i) ? "-=" : null;
                    break;
                case '=':
                    op = masked.startsWith("==", i) ? "==" : null;
                    break;
                case '!':
                    op = masked.startsWith("!=", i) ? "!=" : null;
                    break;
                case '+':
                    op = masked.startsWith("+=", i) ? "+=" : null;
                    break;
                case '%':
                    op = masked.startsWith("%=", i) ? "%=" : null;
                    break;
                case '@':
                    op = masked.startsWith("@=", i) ? "@=" : null;
                    break;
                case '&':
                    op = masked.startsWith("&=", i) ? "&=" : null;
                    break;
                case '|':
                    op = masked.startsWith("|=", i) ? "|=" : null;
                    break;
                case '^':
                    op = masked.startsWith("^=", i) ? "^=" : null;
                    break;
                default:
                    break;
            }
            if (op == null) op = String.valueOf(c);
            if (op.equals("(") || op.equals("[") || op.equals("{")) {
                out.add(new Tok(op, line, col, i, depth));
                depth++;
            } else if (op.equals(")") || op.equals("]")
                    || op.equals("}")) {
                depth = Math.max(0, depth - 1);
                out.add(new Tok(op, line, col, i, depth));
            } else {
                out.add(new Tok(op, line, col, i, depth));
            }
            i += op.length();
        }
        return out;
    }

    private static int scanNumber(String s, int i) {
        int n = s.length();
        int j = i;
        if (s.charAt(j) == '0' && j + 1 < n
                && "xXoObB".indexOf(s.charAt(j + 1)) >= 0) {
            j += 2;
            while (j < n && (isLetterOrDigitH8(s.charAt(j))
                    || s.charAt(j) == '_')) j++;
            return j;
        }
        while (j < n && (isDigitH8(s.charAt(j))
                || s.charAt(j) == '_')) j++;
        if (j < n && s.charAt(j) == '.'
                && !(j + 1 < n && s.charAt(j + 1) == '.')) {
            j++;
            while (j < n && (isDigitH8(s.charAt(j))
                    || s.charAt(j) == '_')) j++;
        }
        if (j < n && (s.charAt(j) == 'e' || s.charAt(j) == 'E')) {
            int k = j + 1;
            if (k < n && (s.charAt(k) == '+' || s.charAt(k) == '-')) k++;
            if (k < n && isDigitH8(s.charAt(k))) {
                j = k;
                while (j < n && (isDigitH8(s.charAt(j))
                        || s.charAt(j) == '_')) j++;
            } else {
                j = k; // 1e / 1e+ : keep in token so it is flagged
            }
        }
        if (j < n && (s.charAt(j) == 'j' || s.charAt(j) == 'J')) j++;
        if (j < n && (isLetterH8(s.charAt(j))
                || s.charAt(j) == '_')) {
            while (j < n && (isLetterOrDigitH8(s.charAt(j))
                    || s.charAt(j) == '_')) j++;
        }
        return j;
    }

    private static boolean badNumber(String t) {
        String s = t;
        if (s.contains("__") || s.endsWith("_")) return true;
        if (s.length() > 2 && s.charAt(0) == '0'
                && "xXoObB".indexOf(s.charAt(1)) >= 0) {
            String rest = s.substring(2);
            if (rest.isEmpty() || rest.startsWith("_")) return true;
            char kind = Character.toLowerCase(s.charAt(1));
            for (int i = 0; i < rest.length(); i++) {
                char c = rest.charAt(i);
                if (c == '_') continue;
                boolean ok = kind == 'x'
                        ? Character.digit(c, 16) >= 0
                        : kind == 'o' ? (c >= '0' && c <= '7')
                        : (c == '0' || c == '1');
                if (!ok) return true;
            }
            return false;
        }
        if (!NUMBER_OK.matcher(s).matches()) return true;
        // Leading zeros: 0123 / 00.5 are SyntaxErrors, 0 / 0.5 fine.
        int intEnd = 0;
        while (intEnd < s.length() && ".eEjJ".indexOf(s.charAt(intEnd)) < 0) {
            intEnd++;
        }
        return intEnd > 1 && s.charAt(0) == '0'
                && Character.isDigit(s.charAt(1));
    }

    private static final class ParenFrame {
        int depth;
        boolean defParams;
        boolean seenKw;
        boolean seenStar;
        boolean seenSlash;
        boolean seenBareStar;
        final Set<String> kwNames = new HashSet<>();
        final Set<String> paramNames = new HashSet<>();
    }

    private static void checkTokenSyntax(Ctx ctx, String masked) {
        List<Tok> toks = tokenize(ctx, masked);
        if (toks.isEmpty()) return;
        int[] match = new int[toks.size()];
        Arrays.fill(match, -1);
        // vc364: plain int stack (ArrayDeque<Integer> boxed
        // every bracket) and boolean[] line sets (HashSet
        // <Integer> boxed every line of every statement).
        int[] bracketStack = new int[toks.size()];
        int bracketTop = 0;
        for (int i = 0; i < toks.size(); i++) {
            String t = toks.get(i).text;
            if (t.equals("(") || t.equals("[") || t.equals("{")) {
                bracketStack[bracketTop++] = i;
            } else if (t.equals(")") || t.equals("]") || t.equals("}")) {
                if (bracketTop > 0) {
                    int open = bracketStack[--bracketTop];
                    match[open] = i;
                    match[i] = open;
                }
            }
        }
        // Lines where await / yield / nonlocal are legal.
        boolean[] awaitOk = new boolean[ctx.rawLines.length + 2];
        boolean[] inDefLines = new boolean[ctx.rawLines.length + 2];
        {
            List<Frame> frames = new ArrayList<>();
            List<Boolean> frameAsync = new ArrayList<>();
            for (Stmt st : ctx.stmts) {
                while (!frames.isEmpty()
                        && frames.get(frames.size() - 1).indent > st.indent) {
                    frames.remove(frames.size() - 1);
                    frameAsync.remove(frameAsync.size() - 1);
                }
                while (!frames.isEmpty()
                        && frames.get(frames.size() - 1).indent == st.indent
                        && !isElseWord(st.headWord)) {
                    frames.remove(frames.size() - 1);
                    frameAsync.remove(frameAsync.size() - 1);
                }
                Boolean nearestDefAsync = null;
                for (int k = frames.size() - 1; k >= 0; k--) {
                    if (frames.get(k).kind.equals("def")) {
                        nearestDefAsync = frameAsync.get(k);
                        break;
                    }
                    if (frames.get(k).kind.equals("class")) break;
                }
                boolean selfAsyncDef = st.headWord.equals("async def");
                for (int ln = st.startLine; ln <= st.endLine; ln++) {
                    if (nearestDefAsync != null) inDefLines[ln + 1] = true;
                    if (Boolean.TRUE.equals(nearestDefAsync) || selfAsyncDef) {
                        awaitOk[ln + 1] = true;
                    }
                    if (st.headWord.equals("def") || selfAsyncDef) {
                        inDefLines[ln + 1] = true;
                    }
                }
                if (st.header) {
                    String kind = st.headWord;
                    if (kind.startsWith("async ")) kind = kind.substring(6);
                    if (kind.equals("elif") || kind.equals("else")) kind = "if";
                    if (kind.equals("except") || kind.equals("finally")) {
                        kind = "try";
                    }
                    frames.add(new Frame(st.indent, kind, st.startLine + 1, ""));
                    frameAsync.add(selfAsyncDef);
                }
            }
        }
        // vc364: only the covering statement's header flag was
        // ever read (colon-at-line-end check); a boolean[]
        // filled in statement order keeps the same overwrite
        // semantics without a 20k-entry HashMap per analysis.
        boolean[] headerLine = new boolean[ctx.rawLines.length + 2];
        for (Stmt st : ctx.stmts) {
            for (int ln = st.startLine; ln <= st.endLine; ln++) {
                headerLine[ln + 1] = st.header;
            }
        }

        Set<String> seen = new HashSet<>();
        List<ParenFrame> parens = new ArrayList<>();
        List<String> brackets = new ArrayList<>();
        int budget = 40;
        for (int i = 0; i < toks.size() && budget > 0; i++) {
            Tok cur = toks.get(i);
            Tok prev = i > 0 ? toks.get(i - 1) : null;
            Tok next = i + 1 < toks.size() ? toks.get(i + 1) : null;
            // Local add helpers via arrays to keep the loop readable.
            // (Java has no closures over mutable locals; budget is
            // decremented by counting ctx.out growth each round.)
            int before = ctx.out.size();

            if (cur.is("(") || cur.is("[") || cur.is("{")) {
                brackets.add(cur.text);
            } else if (cur.is(")") || cur.is("]") || cur.is("}")) {
                if (!brackets.isEmpty()) brackets.remove(brackets.size() - 1);
            }
            if (cur.is("(")) {
                ParenFrame f = new ParenFrame();
                f.depth = cur.depth;
                // def name ( ... ) -> parameter list
                if (prev != null && prev.plainName() && i >= 2
                        && (toks.get(i - 2).is("def"))) {
                    f.defParams = true;
                } else if (prev != null && prev.is("]")) {
                    for (int k = i - 1; k >= 0 && !toks.get(k).nl(); k--) {
                        if (toks.get(k).is("def")) {
                            f.defParams = true;
                            break;
                        }
                    }
                }
                parens.add(f);
            } else if (cur.is(")")) {
                if (!parens.isEmpty()
                        && parens.get(parens.size() - 1).depth == cur.depth) {
                    parens.remove(parens.size() - 1);
                }
            }

            checkOneToken(ctx, toks, i, prev, next, match, awaitOk,
                    inDefLines, headerLine, parens, brackets, seen);
            budget -= ctx.out.size() - before;
        }
        // Statement must not end on an operator at EOF either.
        Tok last = toks.get(toks.size() - 1);
        if (!last.nl()) {
            checkLineEnd(ctx, last, seen);
        }
        checkDivByZero(ctx, toks, match);
    }

    /** Literal division by zero: print(10 / 0) used to show
     *  "no problems" until runtime. Token-level on the masked
     *  source, so strings/comments never fire and f-string
     *  fields (real code) do. Warning, not error: a custom
     *  __truediv__ (or numpy inf) can legally accept 0.
     *  Deliberately narrow to stay low false-positive:
     *  - % only when the left operand is a number literal,
     *    because "%d" % 0 / fmt % 0 is string formatting;
     *    %= is never flagged for the same reason.
     *  - a string left operand is skipped (TypeError, not
     *    ZeroDivisionError; the message would be wrong).
     *  - divisor must be exactly a zero literal, optionally
     *    parenthesised / signed: 0, 0.0, .0, 0e5, 0x0, 0j,
     *    (0), -0. (0 + 1) and 0 ** 0 (= 1) never fire. */
    private static void checkDivByZero(Ctx ctx, List<Tok> toks,
                                       int[] match) {
        int found = 0;
        for (int i = 1; i < toks.size() && found < 20; i++) {
            Tok op = toks.get(i);
            boolean pct = op.is("%");
            if (!pct && !op.is("/") && !op.is("//")
                    && !op.is("/=") && !op.is("//=")) continue;
            Tok prev = toks.get(i - 1);
            if (!prev.operandEnd() || prev.str) continue;
            if (pct && !prev.number) continue;
            int j = i + 1;
            int parens = 0;
            boolean progress = true;
            while (progress && j < toks.size()) {
                progress = false;
                while (j < toks.size() && toks.get(j).is("(")) {
                    parens++;
                    j++;
                    progress = true;
                }
                while (j < toks.size() && (toks.get(j).is("+")
                        || toks.get(j).is("-"))) {
                    j++;
                    progress = true;
                }
            }
            if (j >= toks.size()) continue;
            Tok zero = toks.get(j);
            if (!zero.number || badNumber(zero.text)
                    || !isZeroLiteral(zero.text)) continue;
            int k = j + 1;
            int open = parens;
            while (open > 0 && k < toks.size()
                    && toks.get(k).is(")")) {
                open--;
                k++;
            }
            if (open > 0) continue; // (0 + 1) etc: not a bare zero
            if (k < toks.size()) {
                Tok after = toks.get(k);
                // 0 ** 0 == 1 and (0).real is an attribute read:
                // the divisor is no longer the bare literal.
                if (after.is("**") || after.is(".")) continue;
            }
            ctx.add(zero.line, zero.col,
                    zero.col + Math.max(1, zero.text.length()),
                    WARNING, "div-by-zero",
                    "除数是字面量 0，运行会抛 ZeroDivisionError",
                    "把除数改成非零值，或先判断除数不为 0");
            found++;
        }
        // Same family: 0 ** -1 raises ZeroDivisionError too.
        // Base must be a bare zero literal (optionally in plain
        // grouping parens -- f(0) ** -1 must not fire, so the
        // '(' may not follow an operand), exponent a negative
        // nonzero literal. 0 ** -0 == 1 stays silent.
        for (int i = 0; i < toks.size() && found < 20; i++) {
            Tok zero = toks.get(i);
            // Fast reject: a zero literal starts with 0 or .0;
            // most number tokens never reach the full check.
            if (!zero.number || (zero.text.charAt(0) != '0'
                    && zero.text.charAt(0) != '.')
                    || badNumber(zero.text)
                    || !isZeroLiteral(zero.text)) continue;
            int j = i + 1;
            if (j < toks.size() && toks.get(j).is(")")) {
                int open = match[j];
                if (open <= 0 || toks.get(open - 1).operandEnd()) {
                    continue;
                }
                j++;
            }
            if (j + 2 >= toks.size() || !toks.get(j).is("**")
                    || !toks.get(j + 1).is("-")) continue;
            int k = j + 2;
            if (toks.get(k).is("(")) k++;
            if (k >= toks.size()) continue;
            Tok exp = toks.get(k);
            if (!exp.number || badNumber(exp.text)
                    || isZeroLiteral(exp.text)) continue;
            ctx.add(zero.line, zero.col,
                    zero.col + Math.max(1, zero.text.length()),
                    WARNING, "div-by-zero",
                    "0 的负次幂运行会抛 ZeroDivisionError",
                    "把底数改成非零值，或先判断底数不为 0");
            found++;
        }
    }

    private static boolean isZeroLiteral(String t) {
        String s = t.replace("_", "");
        if (s.length() > 2 && s.charAt(0) == '0'
                && "xXoObB".indexOf(s.charAt(1)) >= 0) {
            for (int i = 2; i < s.length(); i++) {
                if (s.charAt(i) != '0') return false;
            }
            return true;
        }
        if (s.endsWith("j") || s.endsWith("J")) {
            s = s.substring(0, s.length() - 1);
        }
        int e = Math.max(s.indexOf('e'), s.indexOf('E'));
        String mantissa = e >= 0 ? s.substring(0, e) : s;
        boolean anyZero = false;
        for (int i = 0; i < mantissa.length(); i++) {
            char c = mantissa.charAt(i);
            if (c == '0') anyZero = true;
            else if (c != '.') return false;
        }
        return anyZero;
    }

    private static void tokError(Ctx ctx, Set<String> seen, Tok t,
                                 String code, String message,
                                 String suggestion) {
        String key = t.line + ":" + t.col + ":" + code;
        if (!seen.add(key)) return;
        int width = t.str ? 1 : Math.max(1, t.text.length());
        ctx.add(t.line, t.col, t.col + width, ERROR, code, message,
                suggestion);
    }

    private static void checkLineEnd(Ctx ctx, Tok prev, Set<String> seen) {
        if (prev.is("*")) return; // from x import *
        if (prev.binOp() || prev.assignOp()
                || prev.kwOp() || prev.is("not")
                || prev.is(".") || prev.is(":=") || prev.is("->")
                || prev.is("@")) {
            tokError(ctx, seen, prev, "incomplete-expr",
                    "表达式没有写完，末尾是 " + prev.text,
                    "补上后面的内容，或删掉末尾的 " + prev.text);
        } else if (prev.is("import") || prev.is("from") || prev.is("as")
                || prev.is("assert") || prev.is("del")
                || prev.is("global") || prev.is("nonlocal")
                || prev.is("if") || prev.is("elif") || prev.is("while")
                || prev.is("for") || prev.is("with") || prev.is("def")
                || prev.is("class") || prev.is("lambda")
                || prev.is("await")) {
            tokError(ctx, seen, prev, "incomplete-stmt",
                    "语句没有写完：" + prev.text + " 后面少了内容",
                    "把这句写完整");
        }
    }

    private static void checkOneToken(Ctx ctx, List<Tok> toks, int i,
            Tok prev, Tok next, int[] match, boolean[] awaitOk,
            boolean[] inDefLines, boolean[] headerLine,
            List<ParenFrame> parens, List<String> brackets,
            Set<String> seen) {
        Tok cur = toks.get(i);
        boolean stmtStart = prev == null || prev.nl() || prev.is(";")
                || prev.is(":");

        if (cur.number && badNumber(cur.text)) {
            tokError(ctx, seen, cur, "bad-number",
                    "数字写法不对：" + cur.text,
                    "检查进制前缀、指数和下划线，如 0x1F、1e3、1_000");
        }
        if (cur.is("!") || cur.is("?")) {
            tokError(ctx, seen, cur, "invalid-syntax",
                    "这里不能用 " + cur.text,
                    cur.is("!") ? "不等于写 !=，逻辑非写 not" : "删掉这个 ?");
        }

        // ---- empty statement / semicolons ----
        if (cur.is(";")) {
            if (cur.depth > 0) {
                tokError(ctx, seen, cur, "invalid-syntax",
                        "括号里面不能用分号", "删掉这个分号");
            } else if (prev == null || prev.nl() || prev.is(";")
                    || prev.is(":") || prev.is(",")
                    || prev.binOp()
                    || prev.assignOp()) {
                String key = cur.line + ":" + cur.col + ":empty-stmt";
                if (seen.add(key)) {
                    ctx.addFix(cur.line, cur.col, cur.col + 1, ERROR,
                            "empty-statement",
                            "空语句：多余的分号",
                            "两个分号之间要有语句，删掉多余的那个",
                            "删掉分号", cur.off, cur.off + 1, "");
                }
            }
        }

        // ---- commas / colons ----
        if (cur.is(",")) {
            boolean marker = prev != null && cur.depth > 0
                    && (prev.is("*") || prev.is("/"));
            boolean sliceComma = prev != null && prev.is(":")
                    && !brackets.isEmpty()
                    && brackets.get(brackets.size() - 1).equals("[");
            if (!marker && !sliceComma && (prev == null || prev.nl() || prev.is(",")
                    || (prev.fbound && !prev.fclose)
                    || prev.is(";") || prev.is(":") || prev.is("(")
                    || prev.is("[") || prev.is("{") || prev.is(".")
                    || prev.binOp()
                    || prev.assignOp()
                    || prev.kwOp() || prev.is("not"))) {
                tokError(ctx, seen, cur, "invalid-syntax",
                        "这里不能用逗号", "逗号前面要有内容");
            }
        }
        if (cur.is(":")) {
            if (prev != null && prev.is(":") && cur.depth == 0) {
                tokError(ctx, seen, cur, "invalid-syntax",
                        "多余的冒号", "语句头只用一个冒号结尾");
            } else if (prev == null || prev.nl() || prev.is(";")
                    || (prev.fbound && !prev.fclose)
                    || prev.is(".") || prev.binOp()
                    || prev.assignOp()
                    || prev.kwOp()
                    || (prev.is(",") && cur.depth == 0)) {
                tokError(ctx, seen, cur, "invalid-syntax",
                        "这里不能用冒号", "冒号前面要有条件、切片或键");
            }
            boolean sliceColon = !brackets.isEmpty()
                    && brackets.get(brackets.size() - 1).equals("[");
            if (next == null || next.is(";")
                    || (next.is(",") && !sliceColon)
                    || next.is(")") || next.is("}") || next.fclose) {
                tokError(ctx, seen, cur, "incomplete-expr",
                        "冒号后面少了内容", "补上冒号后面的内容");
            } else if (next.nl()) {
                boolean header = cur.depth == 0
                        && cur.line < headerLine.length
                        && headerLine[cur.line];
                if (!header) {
                    tokError(ctx, seen, cur, "incomplete-expr",
                            "冒号后面少了内容",
                            "注解、lambda 等冒号后面要写内容");
                }
            }
        }

        // ---- line / statement end on an operator ----
        if (cur.nl() && prev != null && !prev.nl()) {
            checkLineEnd(ctx, prev, seen);
        }
        if ((cur.is(")") || cur.is("]") || cur.is("}") || cur.fclose)
                && prev != null
                && (prev.binOp()
                        || prev.assignOp()
                        || prev.kwOp() || prev.is("not")
                        || prev.is(".") || prev.is(":="))
                && !(prev.is("/") && cur.depth >= 0
                        && i >= 2 && (toks.get(i - 2).is(",")
                                || toks.get(i - 2).is("(")))) {
            tokError(ctx, seen, prev, "incomplete-expr",
                    "表达式没有写完，末尾是 " + prev.text,
                    "补上后面的内容，或删掉末尾的 " + prev.text);
        }

        // ---- operators where an operand belongs ----
        boolean operandExpected;
        if (prev == null) {
            operandExpected = true;
        } else if (prev.operandExpectedAfter != 0) {
            operandExpected = prev.operandExpectedAfter == 1;
        } else {
            operandExpected = prev.nl() || prev.is(";")
                || (prev.fbound && !prev.fclose)
                || prev.is(":") || prev.is(",") || prev.is("(")
                || prev.is("[") || prev.is("{")
                || prev.binOp()
                || prev.assignOp() || prev.is(":=")
                || prev.is("->") || prev.kwOp()
                || prev.is("not") || prev.is("return") || prev.is("yield")
                || prev.is("assert") || prev.is("raise") || prev.is("del")
                || prev.is("lambda") || prev.is("if") || prev.is("elif")
                || prev.is("while") || prev.is("for") || prev.is("with")
                || prev.is("except") || prev.is("as") || prev.is("await");
            prev.operandExpectedAfter =
                    (byte) (operandExpected ? 1 : 2);
        }
        if (cur.binOp() && operandExpected) {
            boolean unary = cur.is("+") || cur.is("-") || cur.is("~");
            boolean star = (cur.is("*") || cur.is("**"))
                    && (prev == null || (!prev.binOp()
                    && !prev.assignOp()
                    && !prev.kwOp() && !prev.is("not")
                    && !prev.is(":=") && !prev.is("->")));
            boolean posOnly = cur.is("/") && prev != null
                    && (prev.is(",") || prev.is("("))
                    && !parens.isEmpty()
                    && parens.get(parens.size() - 1).defParams
                    && cur.depth == parens.get(parens.size() - 1).depth + 1;
            boolean decorator = cur.is("@") && stmtStart;
            if (!unary && !star && !posOnly && !decorator) {
                tokError(ctx, seen, cur, "invalid-syntax",
                        "运算符 " + cur.text + " 前面少了内容",
                        "运算符两边都要有值");
            }
        }
        if (cur.is("~") && prev != null && prev.operandEnd()) {
            tokError(ctx, seen, cur, "invalid-syntax",
                    "~ 是取反运算符，要写在值前面", "如 ~x");
        }
        if (cur.assignOp() && operandExpected
                && prev != null && !prev.plainName() && !prev.is(",")) {
            tokError(ctx, seen, cur, "invalid-syntax",
                    "赋值号 " + cur.text + " 前面少了变量",
                    "等号左边要是一个变量名");
        }
        if (cur.kwOp()) {
            boolean ok = prev != null && (prev.operandEnd()
                    || (cur.is("in") && prev.is("not")));
            if (!ok) {
                tokError(ctx, seen, cur, "invalid-syntax",
                        cur.text + " 前面少了内容",
                        cur.text + " 两边都要有值");
            }
        }
        if (cur.is("not") && prev != null && prev.operandEnd()
                && (next == null || !next.is("in"))) {
            tokError(ctx, seen, cur, "invalid-syntax",
                    "这里不能用 not", "not 要写在条件前面，如 not x；"
                            + "不在里面写 not in");
        }

        // ---- operand adjacency: x y / 1 2 / ) name / name "str" ----
        if (prev != null && prev.operandEnd() && cur.operandStart()) {
            boolean concat = prev.str && cur.str;
            boolean typeAlias = prev.is("type") && cur.plainName();
            boolean matchHead = (prev.is("match") || prev.is("case"))
                    && cur.operandStart();
            if (!concat && !typeAlias && !matchHead) {
                tokError(ctx, seen, cur, "invalid-syntax",
                        "这里少了运算符或逗号",
                        "两个值不能直接挨着写，中间加运算符或逗号");
            }
        }
        if (prev != null && (prev.number || prev.is("...")
                || prev.is("True") || prev.is("False") || prev.is("None"))
                && (cur.is("(") || cur.is("["))) {
            tokError(ctx, seen, cur, "invalid-syntax",
                    prev.text + " 后面不能直接跟 " + cur.text,
                    "中间加运算符");
        }

        // ---- keyword misuse ----
        if (cur.hardKw() && prev != null && prev.is(".")
                && !cur.is("import")) {
            tokError(ctx, seen, cur, "keyword-attr",
                    "属性名不能用关键字 " + cur.text, "换一个属性名");
        } else if (cur.hardKw() && prev != null
                && (prev.binOp()
                        || prev.assignOp() || prev.is(":=")
                        || prev.is("(") || prev.is("[") || prev.is("{")
                        || (prev.fbound && !prev.fclose)
                        || prev.is(","))
                && !cur.is("not") && !cur.is("lambda")
                && !cur.is("await") && !cur.is("yield")
                && !cur.is("True") && !cur.is("False")
                && !cur.is("None")) {
            tokError(ctx, seen, cur, "keyword-as-name",
                    "关键字 " + cur.text + " 不能当变量或值用",
                    "换一个名字");
        }
        if (cur.hardKw() && next != null
                && next.assignOp()
                && !cur.is("True") && !cur.is("False")
                && !cur.is("None")) {
            tokError(ctx, seen, cur, "keyword-as-name",
                    "不能给关键字 " + cur.text + " 赋值", "换一个变量名");
        }
        if ((cur.is("pass") || cur.is("break") || cur.is("continue"))
                && next != null && !next.nl() && !next.is(";")) {
            tokError(ctx, seen, next, "invalid-syntax",
                    cur.text + " 后面不能再跟内容",
                    cur.text + " 单独成句，下一句另起一行或用分号隔开");
        }
        if ((cur.is("else") || cur.is("try") || cur.is("finally"))
                && (prev == null || prev.nl() || prev.is(";"))
                && next != null && !next.is(":")) {
            tokError(ctx, seen, cur, "invalid-syntax",
                    cur.text + " 后面要直接跟冒号",
                    "写成 " + cur.text + ":");
        }
        if (cur.is("async") && next != null && !next.is("def")
                && !next.is("for") && !next.is("with")) {
            tokError(ctx, seen, cur, "invalid-syntax",
                    "async 后面只能跟 def、for 或 with",
                    "如 async def 名字():");
        }
        if (cur.is("await") && !(cur.line < awaitOk.length && awaitOk[cur.line])) {
            tokError(ctx, seen, cur, "await-outside",
                    "await 只能写在 async def 函数里面",
                    "把函数改成 async def，或删掉 await");
        }
        if (cur.is("yield") && !(cur.line < inDefLines.length && inDefLines[cur.line])
                && prev != null && !prev.is(".")
                && !lineHasLambda(toks, i)) {
            tokError(ctx, seen, cur, "yield-outside",
                    "yield 只能写在函数里面", "把它放进 def 里");
        }
        if (cur.is("nonlocal") && !(cur.line < inDefLines.length && inDefLines[cur.line])) {
            tokError(ctx, seen, cur, "nonlocal-outside",
                    "nonlocal 只能写在函数里面",
                    "模块层直接赋值即可");
        }
        if ((cur.is("assert") || cur.is("del") || cur.is("global")
                || cur.is("nonlocal") || cur.is("import")
                || cur.is("from"))
                && next != null && (next.nl() || next.is(";")
                        || next.is(":"))) {
            tokError(ctx, seen, cur, "incomplete-stmt",
                    "语句没有写完：" + cur.text + " 后面少了内容",
                    "把这句写完整");
        }

        // ---- dot / decorator / arrow / walrus ----
        if (cur.is(".")) {
            if (prev == null || (!prev.operandEnd() && !prev.is("from")
                    && !prev.is(".")) || prev.is("...")) {
                tokError(ctx, seen, cur, "invalid-syntax",
                        "点号前面要有对象", "如 变量.属性");
            } else if (next == null || (!next.name && !next.is("."))) {
                tokError(ctx, seen, cur, "incomplete-expr",
                        "点号后面少了属性名", "如 变量.属性");
            }
        }
        if (cur.is("@") && stmtStart
                && (next == null || !next.plainName())) {
            tokError(ctx, seen, cur, "invalid-syntax",
                    "装饰器 @ 后面要跟名字", "如 @property");
        }
        if (cur.is("->")) {
            boolean inDefHead = false;
            for (int k = i - 1; k >= 0 && !toks.get(k).nl()
                    && !toks.get(k).is(";"); k--) {
                if (toks.get(k).is("def")) { inDefHead = true; break; }
            }
            if (!inDefHead) {
                tokError(ctx, seen, cur, "invalid-syntax",
                        "-> 只能用在函数定义的返回值注解里",
                        "如 def f() -> int:");
            }
        }
        if (cur.is(":=") && (prev == null || !prev.plainName())) {
            tokError(ctx, seen, cur, "invalid-syntax",
                    "海象运算符 := 左边要是一个变量名",
                    "如 (n := len(x))");
        }

        // ---- assignment targets ----
        if (cur.assignOp() && prev != null) {
            checkAssignTarget(ctx, toks, i, prev, match, seen);
        }

        // ---- duplicate kwargs / positional after keyword ----
        if (!parens.isEmpty()) {
            ParenFrame f = parens.get(parens.size() - 1);
            boolean inner = cur.depth == f.depth + 1;
            boolean afterCommaOrOpen = prev != null
                    && (prev.is(",") || prev.is("("));
            if (inner && afterCommaOrOpen && cur.plainName()
                    && next != null && next.is("=")) {
                if (!f.kwNames.add(cur.text)) {
                    tokError(ctx, seen, cur, "duplicate-kwarg",
                            "参数 " + cur.text + " 重复了",
                            "同一个参数只能写一次");
                }
                f.seenKw = true;
            } else if (inner && afterCommaOrOpen && f.seenKw
                    && !f.seenStar && cur.operandStart()
                    && !(next != null && next.is("="))) {
                tokError(ctx, seen, cur, f.defParams
                        ? "non-default-after-default"
                        : "positional-after-kwarg",
                        f.defParams
                                ? "有默认值的参数后面不能再跟没有默认值的参数"
                                : "关键字参数后面不能再跟位置参数",
                        f.defParams ? "给这个参数也加默认值，或调整顺序"
                                : "把位置参数写到前面");
            }
            if (inner && f.defParams && cur.is("/")
                    && afterCommaOrOpen) {
                if (f.seenSlash) {
                    tokError(ctx, seen, cur, "invalid-syntax",
                            "位置参数标记 / 只能写一次", "删掉多余的 /");
                }
                f.seenSlash = true;
            }
            if (inner && f.defParams && cur.is("*")
                    && afterCommaOrOpen && next != null
                    && next.is(",")) {
                if (f.seenBareStar) {
                    tokError(ctx, seen, cur, "invalid-syntax",
                            "关键字参数标记 * 只能写一次", "删掉多余的 *");
                }
                f.seenBareStar = true;
            }
            if (inner && cur.is("*") && afterCommaOrOpen) {
                f.seenStar = true;
            }
            if (f.defParams && inner && afterCommaOrOpen
                    && cur.plainName() && next != null
                    && (next.is(",") || next.is(")") || next.is("=")
                            || next.is(":"))) {
                if (!f.paramNames.add(cur.text)) {
                    tokError(ctx, seen, cur, "duplicate-param",
                            "参数 " + cur.text + " 重复定义",
                            "参数名不能重复");
                }
            }
        }
    }

    private static boolean lineHasLambda(List<Tok> toks, int i) {
        for (int k = i - 1; k >= 0 && !toks.get(k).nl()
                && !toks.get(k).is(";"); k--) {
            if (toks.get(k).is("lambda")) return true;
        }
        return false;
    }

    private static void checkAssignTarget(Ctx ctx, List<Tok> toks, int i,
            Tok prev, int[] match, Set<String> seen) {
        Tok cur = toks.get(i);
        if (cur.depth > 0) return; // kwarg / default / annotation
        for (int k = i - 1; k >= 0 && !toks.get(k).nl()
                && !toks.get(k).is(";"); k--) {
            if (toks.get(k).is(":") && toks.get(k).depth == 0) {
                return; // annotated assignment x: T | None = None
            }
            if (toks.get(k).is("=")) break;
        }
        if (prev.number || prev.str || prev.is("...")
                || prev.is("True") || prev.is("False") || prev.is("None")
                || prev.is("}")) {
            tokError(ctx, seen, prev, "bad-assign-target",
                    "不能给 " + (prev.str ? "字符串" : prev.text) + " 赋值",
                    "等号左边要是一个变量名");
            return;
        }
        if (prev.is(")") && match[i - 1] >= 0) {
            int open = match[i - 1];
            Tok beforeOpen = open > 0 ? toks.get(open - 1) : null;
            if (beforeOpen != null && (beforeOpen.plainName()
                    || beforeOpen.is(")") || beforeOpen.is("]")
                    || beforeOpen.is("}"))) {
                tokError(ctx, seen, cur, "bad-assign-target",
                        "不能给函数调用的结果赋值",
                        "等号左边要是一个变量名");
                return;
            }
        }
        // Scan the left-hand segment at depth 0.
        int start = i - 1;
        while (start >= 0 && !toks.get(start).nl()
                && !toks.get(start).fbound
                && !toks.get(start).is(";")
                && !(toks.get(start).is(":")
                        && toks.get(start).depth == 0)) {
            start--;
        }
        start++;
        // return lambda value="": ... -- the = is a lambda
        // default, not an assignment inside return.
        for (int k = start; k < i; k++) {
            if (toks.get(k).is("lambda")) return;
        }
        if (start < i) {
            String first = toks.get(start).text;
            if (first.equals("global") || first.equals("nonlocal")
                    || first.equals("import") || first.equals("from")
                    || first.equals("del") || first.equals("assert")
                    || first.equals("raise") || first.equals("return")
                    || first.equals("yield") || first.equals("pass")
                    || first.equals("break") || first.equals("continue")) {
                tokError(ctx, seen, cur, "bad-assign-target",
                        first + " 语句里不能这样赋值",
                        "赋值要单独写一行");
                return;
            }
        }
        if (start > 0 && toks.get(start - 1).fbound
                && !toks.get(start - 1).fclose && cur.depth == 0) {
            tokError(ctx, seen, cur, "bad-assign-target",
                    "f-string 花括号里不能赋值",
                    "先在外面赋值，再把变量放进 { }");
            return;
        }
        boolean augmented = !cur.is("=");
        for (int k = start; k < i; k++) {
            Tok t = toks.get(k);
            if (t.depth != 0) continue;
            if (t.is("lambda")) return; // defaults inside lambda
            if (augmented && t.is(",")) {
                tokError(ctx, seen, cur, "bad-assign-target",
                        "不能对多个变量一起用 " + cur.text,
                        "拆开逐个赋值");
                return;
            }
            if (t.binOp() || t.kwOp()
                    || t.is("not") || t.is("if") || t.is("else")) {
                // Unary +/-/~ at segment start is still not a target,
                // but a starred target *x, y = ... is legal.
                if (t.is("*") && k == start) continue;
                if (t.is("*") && k > start
                        && toks.get(k - 1).is(",")) continue;
                tokError(ctx, seen, cur, "bad-assign-target",
                        "等号左边不是一个可以赋值的变量",
                        "左边写变量名、属性或下标，如 x = ...");
                return;
            }
        }
    }

    // ---------------- statements ----------------

    private static int visualIndent(String line) {
        int col = 0;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == ' ') col++;
            else if (c == '\t') col += 8 - (col % 8);
            else break;
        }
        return col;
    }

    private static int leadingWidth(String line) {
        int i = 0;
        while (i < line.length() && (line.charAt(i) == ' '
                || line.charAt(i) == '\t')) i++;
        return i;
    }

    private static int bracketDelta(String line) {
        int d = 0;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '(' || c == '[' || c == '{') d++;
            else if (c == ')' || c == ']' || c == '}') d--;
        }
        return d;
    }

    /** Index of the first ':' at bracket depth 0, or -1. */
    private static int topLevelColon(String text) {
        int depth = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '(' || c == '[' || c == '{') depth++;
            else if (c == ')' || c == ']' || c == '}') depth--;
            else if (c == ':' && depth == 0) {
                if (i + 1 < text.length() && text.charAt(i + 1) == '=') {
                    i++; // walrus, not a block colon
                    continue;
                }
                return i;
            }
        }
        return -1;
    }

    private static void buildStatements(Ctx ctx) {
        int i = 0;
        while (i < ctx.maskedLines.length) {
            String first = ctx.maskedLines[i];
            // Per-line trim() copied every indented line (299).
            if (isBlankLine(first)) {
                i++;
                continue;
            }
            Stmt st = new Stmt();
            st.startLine = i;
            st.indent = visualIndent(ctx.rawLines[i]);
            StringBuilder sb = new StringBuilder(first);
            int depth = bracketDelta(first);
            int j = i;
            while (j + 1 < ctx.maskedLines.length
                    && (depth > 0 || endsWithTrimmedBackslash(ctx.maskedLines[j])
                    || ctx.stringCont[j + 1])) {
                j++;
                sb.append('\n').append(ctx.maskedLines[j]);
                depth += bracketDelta(ctx.maskedLines[j]);
            }
            st.endLine = j;
            st.text = sb.toString();
            st.trimmed = st.text.trim();
            Matcher hm = HEADER_WORD.matcher(st.trimmed);
            boolean softKwVar = (st.trimmed.startsWith("match")
                    || st.trimmed.startsWith("case"))
                    && SOFT_KW_VAR.matcher(st.trimmed).find();
            if (hm.find() && !softKwVar) {
                st.headWord = WS_RUN.matcher(hm.group(1)).replaceAll(" ");
                st.header = true;
                int colon = topLevelColon(st.text);
                st.expectsBlock = colon >= 0
                        && isBlankRange(st.text, colon + 1,
                                st.text.length());
            }
            ctx.stmts.add(st);
            i = j + 1;
        }
    }

    // ---------------- definitions ----------------

    private static void addParams(Ctx ctx, String params) {
        for (String part : splitTopLevel(params)) {
            String p = part.trim();
            if (p.isEmpty() || p.equals("/") || p.equals("*")) continue;
            p = STAR_PREFIX.matcher(p).replaceFirst("");
            Matcher m = IDENT.matcher(p);
            if (m.find() && m.start() == 0) ctx.defined.add(m.group());
        }
    }

    private static List<String> splitTopLevel(String text) {
        List<String> out = new ArrayList<>();
        int depth = 0;
        int start = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '(' || c == '[' || c == '{') depth++;
            else if (c == ')' || c == ']' || c == '}') depth--;
            else if (c == ',' && depth == 0) {
                out.add(text.substring(start, i));
                start = i + 1;
            }
        }
        out.add(text.substring(start));
        return out;
    }

    /** Text inside the bracket pair that opens at openIdx in text. */
    private static String bracketBody(String text, int openIdx) {
        int depth = 0;
        for (int i = openIdx; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '(' || c == '[' || c == '{') depth++;
            else if (c == ')' || c == ']' || c == '}') {
                depth--;
                if (depth == 0) return text.substring(openIdx + 1, i);
            }
        }
        return text.substring(Math.min(openIdx + 1, text.length()));
    }

    private static void collectDefinitions(Ctx ctx) {
        Pattern asPat = AS_PAT;
        Pattern forPat = FOR_PAT;
        Pattern lambdaPat = LAMBDA_PAT;
        Pattern walrusPat = WALRUS_PAT;
        Pattern globalPat = GLOBAL_PAT;
        Pattern annotatedPat = ANNOTATED_PAT;
        Pattern casePat = CASE_PAT;
        for (Stmt st : ctx.stmts) {
            String t = st.trimmed;
            if (t.startsWith("import ") || t.startsWith("from ")) {
                collectImport(ctx, st);
                continue;
            }
            Matcher dm = (t.startsWith("def ") || t.startsWith("async def")
                    || t.startsWith("def\t") || t.startsWith("async\t"))
                    ? DEF_HEAD.matcher(st.text) : null;
            if (dm != null && dm.find()) {
                ctx.defined.add(dm.group(2));
                int open = st.text.indexOf('(', dm.start());
                if (open >= 0) addParams(ctx, bracketBody(st.text, open));
            }
            if (t.startsWith("class ") || t.startsWith("class\t")) {
                Matcher cm = CLASS_HEAD.matcher(st.text);
                if (cm.find()) ctx.defined.add(cm.group(2));
            }
            if (st.text.contains("lambda")) {
                Matcher lm = lambdaPat.matcher(st.text);
                while (lm.find()) addParams(ctx, lm.group(1));
            }
            for (Bind b : stmtBindings(st)) {
                if (!b.kind.equals("del") && !b.kind.equals("decl")) {
                    ctx.defined.add(b.name);
                }
            }
            Matcher fm = st.text.contains("for")
                    ? forPat.matcher(st.text) : null;
            while (fm != null && fm.find()) {
                Matcher id = IDENT.matcher(fm.group(1));
                while (id.find()) {
                    if (!KEYWORDS.contains(id.group())) ctx.defined.add(id.group());
                }
            }
            if (st.text.contains(" as ")) {
                Matcher am = asPat.matcher(st.text);
                while (am.find()) ctx.defined.add(am.group(1));
            }
            if (st.text.contains(":=")) {
                Matcher wm = walrusPat.matcher(st.text);
                while (wm.find()) ctx.defined.add(wm.group(1));
            }
            Matcher gm = (t.startsWith("global") || t.startsWith("nonlocal"))
                    ? globalPat.matcher(st.text) : null;
            if (gm != null && gm.find()) {
                Matcher id = IDENT.matcher(gm.group(1));
                while (id.find()) ctx.defined.add(id.group());
            }
            if (!st.header && st.text.contains(":")) {
                Matcher an = annotatedPat.matcher(st.text);
                if (an.find() && st.text.indexOf('=', an.end()) >= 0) {
                    ctx.defined.add(an.group(1));
                }
            }
            Matcher cs = t.startsWith("case")
                    ? casePat.matcher(st.text) : null;
            if (cs != null && cs.find() && !cs.group(1).equals("_")) {
                ctx.defined.add(cs.group(1));
            }
            if (t.startsWith("case ")) {
                int colon = topLevelColon(st.text);
                String pat = colon > 0 ? st.text.substring(0, colon) : st.text;
                Matcher idm = IDENT.matcher(pat);
                while (idm.find()) {
                    String nm = idm.group();
                    if (!KEYWORDS.contains(nm)
                            && !Character.isUpperCase(nm.charAt(0))) {
                        ctx.defined.add(nm);
                    }
                }
            }
            Matcher gen = st.text.contains("[")
                    && (t.startsWith("def") || t.startsWith("class")
                            || t.startsWith("async"))
                    ? GENERIC_HEAD.matcher(st.text) : null;
            if (gen != null && gen.find()) {
                Matcher idm = IDENT.matcher(gen.group(1));
                while (idm.find()) ctx.defined.add(idm.group());
            }
            // vc364: both scans below only ever fire on a
            // top-level '='; statements without one skip them
            // entirely, and the identifier scan uses the ASCII
            // pattern plus an incremental depth cursor instead
            // of the Unicode pattern + depthAt() rescan per
            // identifier (same trick as checkUndefinedNames).
            if (st.text.indexOf('=') >= 0) {
                addAssignmentTargets(ctx, st.text);
                Matcher id = identPatternFor(st.text).matcher(st.text);
                int depthCursor = 0;
                int depthValue = 0;
                while (id.find()) {
                    String name = id.group();
                    if (KEYWORDS.contains(name)) continue;
                    int k = id.end();
                    while (k < st.text.length()
                            && st.text.charAt(k) == ' ') k++;
                    if (k < st.text.length()
                            && st.text.charAt(k) == '='
                            && (k + 1 >= st.text.length()
                                    || st.text.charAt(k + 1) != '=')) {
                        while (depthCursor < id.start()) {
                            char dc = st.text.charAt(depthCursor++);
                            if (dc == '(' || dc == '[' || dc == '{') {
                                depthValue++;
                            } else if (dc == ')' || dc == ']'
                                    || dc == '}') {
                                depthValue--;
                            }
                        }
                        if (depthValue == 0
                                && !precededByDot(st.text,
                                        id.start())) {
                            ctx.defined.add(name);
                        }
                    }
                }
            }
            if ((st.text.contains("exec") || st.text.contains("eval"))
                    && EXEC_EVAL.matcher(st.text).find()) {
                ctx.dynamicNames = true;
            }
            // Names injected into the module namespace at runtime
            // (enum global_enum / _convert_, globals().update):
            // undefined-name checks would only false-positive.
            if (st.text.contains("globals().update")
                    || st.text.contains("locals().update")
                    || st.text.contains("vars().update")
                    || st.text.contains("._convert_(")
                    || st.trimmed.contains("global_enum")) {
                ctx.dynamicNames = true;
            }
        }
    }

    /**
     * Tuple / multi-target unpacking targets: a, b = pair;
     * (a, (b, *c)) = pair; a, b = c, d = pair; x[0], y = pair
     * (only y). The old collector only saw a name directly before
     * '=', so every unpacked name except the last was reported
     * undefined. Segments are the top-level '='-separated parts
     * except the final value; inside a target segment a name
     * counts only in target position (start, or after , ( [ * ;)
     * and not when followed by . ( [ (attribute/subscript/call
     * bases are uses, not definitions).
     */
    private static void addAssignmentTargets(Ctx ctx, String text) {
        java.util.List<Integer> eqs = new java.util.ArrayList<>();
        int depth = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '(' || c == '[' || c == '{') depth++;
            else if (c == ')' || c == ']' || c == '}') depth--;
            else if (c == '=' && depth == 0) {
                char prev = i > 0 ? text.charAt(i - 1) : 0;
                char next = i + 1 < text.length() ? text.charAt(i + 1) : 0;
                if (next == '=' || prev == '=' || prev == '!'
                        || prev == '<' || prev == '>' || prev == ':'
                        || prev == '+' || prev == '-' || prev == '*'
                        || prev == '/' || prev == '%' || prev == '&'
                        || prev == '|' || prev == '^' || prev == '@') {
                    continue; // comparison / walrus / augmented
                }
                eqs.add(i);
            } else if (c == ';' && depth == 0) {
                // a, b = pair; c, d = pair2: handle each clause
                addAssignmentTargets(ctx, text.substring(0, i));
                addAssignmentTargets(ctx, text.substring(i + 1));
                return;
            }
        }
        if (eqs.isEmpty()) return;
        int segStart = 0;
        for (int eq : eqs) {
            addTargetSegment(ctx, text.substring(segStart, eq));
            segStart = eq + 1;
        }
    }

    private static void addTargetSegment(Ctx ctx, String seg) {
        // Annotation: x: int = 5 defines x only.
        int depth = 0;
        for (int i = 0; i < seg.length(); i++) {
            char c = seg.charAt(i);
            if (c == '(' || c == '[' || c == '{') depth++;
            else if (c == ')' || c == ']' || c == '}') depth--;
            else if (c == ':' && depth == 0) {
                seg = seg.substring(0, i);
                break;
            }
        }
        Matcher id = IDENT.matcher(seg);
        while (id.find()) {
            String name = id.group();
            if (KEYWORDS.contains(name)) continue;
            int b = id.start() - 1;
            while (b >= 0 && seg.charAt(b) == ' ') b--;
            if (b >= 0) {
                char pc = seg.charAt(b);
                if (pc != ',' && pc != '(' && pc != '[' && pc != '*'
                        && pc != ';' && pc != '\n') continue;
            }
            int k = id.end();
            while (k < seg.length() && seg.charAt(k) == ' ') k++;
            if (k < seg.length()) {
                char nc = seg.charAt(k);
                if (nc == '.' || nc == '(' || nc == '[') continue;
            }
            ctx.defined.add(name);
        }
    }

    private static int depthAt(String text, int upto) {
        int d = 0;
        for (int i = 0; i < upto && i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '(' || c == '[' || c == '{') d++;
            else if (c == ')' || c == ']' || c == '}') d--;
        }
        return d;
    }

    /** text.trim().isEmpty() without copying (299 hot-path).
     *  String.trim() strips chars <= ' ' (U+0020). */
    private static boolean isBlankLine(String text) {
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) > ' ') return false;
        }
        return true;
    }

    /** text.substring(from, to).trim().isEmpty(), no copy. */
    private static boolean isBlankRange(String text, int from,
                                        int to) {
        for (int i = from; i < to; i++) {
            if (text.charAt(i) > ' ') return false;
        }
        return true;
    }

    /** text.trim().endsWith("\\") without copying the line. */
    private static boolean endsWithTrimmedBackslash(String text) {
        int end = text.length();
        while (end > 0 && text.charAt(end - 1) <= ' ') end--;
        return end > 0 && text.charAt(end - 1) == '\\';
    }

    /** text.substring(0, end).trim().isEmpty() without copying.
     *  String.trim() strips chars <= ' ' (U+0020). */
    private static boolean isBlankPrefix(String text, int end) {
        for (int i = 0; i < end; i++) {
            if (text.charAt(i) > ' ') return false;
        }
        return true;
    }

    /** x: int = 5; f: tuple -- annotation target after ';' or a
     *  one-line suite colon. */
    private static boolean annTargetPrefix(String text, int start) {
        int i = start - 1;
        while (i >= 0 && (text.charAt(i) == ' '
                || text.charAt(i) == '\t')) i--;
        return i >= 0 && (text.charAt(i) == ';'
                || text.charAt(i) == ':');
    }

    private static boolean precededByDot(String text, int start) {
        int i = start - 1;
        // Chained call continuation: s.upper().\\\n    lower()
        // -- the dot sits before the backslash/newline.
        while (i >= 0 && (text.charAt(i) == ' '
                || text.charAt(i) == '\t'
                || text.charAt(i) == '\n'
                || text.charAt(i) == '\\')) i--;
        return i >= 0 && text.charAt(i) == '.';
    }

    /** p.split("\\.")[0].trim() without the regex/array. */
    private static String firstDotted(String p) {
        int dot = p.indexOf('.');
        return (dot < 0 ? p : p.substring(0, dot)).trim();
    }

    private static boolean isAsciiWordChar(char c) {
        return c == '_' || (c >= '0' && c <= '9')
                || (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
    }

    /** Last index of word with ASCII \b on both sides, or -1. */
    private static int lastWordOccurrence(String line, String word) {
        int found = -1;
        int from = 0;
        while (true) {
            int at = line.indexOf(word, from);
            if (at < 0) return found;
            int end = at + word.length();
            boolean leftOk = at == 0
                    || !isAsciiWordChar(line.charAt(at - 1));
            boolean rightOk = end >= line.length()
                    || !isAsciiWordChar(line.charAt(end));
            if (leftOk && rightOk) found = at;
            from = at + 1;
        }
    }

    private static void collectImport(Ctx ctx, Stmt st) {
        String t = st.trimmed;
        // Word-boundary search: indexOf("import") matches inside
        // "from importlib import resources" and binds garbage.
        Matcher iw = IMPORT_WORD.matcher(t);
        if (!iw.find()) return;
        int importIdx = iw.start();
        String rest = t.substring(importIdx + "import".length())
                .replace("\\\n", " ").trim();
        if (rest.startsWith("(") && rest.endsWith(")")) {
            rest = rest.substring(1, rest.length() - 1);
        }
        List<String> parts = splitTopLevel(rest);
        for (String part : parts) {
            String p = part.trim();
            if (p.isEmpty()) continue;
            if (p.equals("*")) {
                ctx.starImport = true;
                continue;
            }
            String bound;
            Matcher asM = IMPORT_AS.matcher(p);
            if (asM.find()) {
                bound = asM.group(2);
            } else {
                bound = firstDotted(p);
            }
            if (!IDENT_FULL.matcher(bound).matches()) continue;
            ctx.defined.add(bound);
            ImportInfo info = new ImportInfo();
            info.name = bound;
            info.stmtStartLine = st.startLine;
            info.stmtEndLine = st.endLine;
            info.singleOnLine = parts.size() == 1
                    && st.startLine == st.endLine;
            // Locate the bound name for the underline span.
            info.line = st.startLine + 1;
            info.col = leadingWidth(ctx.maskedLines[st.startLine]) + 1;
            for (int ln = st.startLine; ln <= st.endLine; ln++) {
                // Last \b<bound>\b on the line, scanned by hand
                // (289 hot-path): compiling a quoted pattern per
                // imported name per analysis dominated import
                // handling. Java \b is ASCII-only, so the manual
                // boundary check is the same test.
                int found = lastWordOccurrence(
                        ctx.maskedLines[ln], bound);
                if (found >= 0) {
                    info.line = ln + 1;
                    info.col = found + 1;
                    break;
                }
            }
            ctx.imports.add(info);
        }
    }

    // ---------------- structure / syntax ----------------

    private static boolean isElseWord(String w) {
        return w.equals("else") || w.equals("elif")
                || w.equals("except") || w.equals("finally");
    }

    /** def/class name of a header statement, or null when the
     *  head does not parse; computed once per statement. */
    private static String defNameOf(Stmt st) {
        if (st.defNameDone) return st.defNameCache;
        st.defNameDone = true;
        if (st.headWord.equals("def")
                || st.headWord.equals("async def")) {
            Matcher dm = DEF_HEAD.matcher(st.text);
            if (dm.find()) st.defNameCache = dm.group(2);
        } else if (st.headWord.equals("class")) {
            Matcher cm = CLASS_HEAD.matcher(st.text);
            if (cm.find()) st.defNameCache = cm.group(2);
        }
        return st.defNameCache;
    }

    private static void checkStructure(Ctx ctx) {
        List<Frame> frames = new ArrayList<>();
        // vc365: int[] stack (was List<Integer> boxing per stmt)
        // plus cached prev-line col/trim length and flow state:
        // leadingWidth/trim() recomputed for prev on every stmt,
        // and checkFlowWords rescanned the frame stack per stmt
        // even when no frame had changed.
        int[] indentStack = new int[16];
        int indentTop = 1; // indentStack[0] == 0
        Map<String, Integer> defSeen = new HashMap<>();
        Stmt prev = null;
        int prevCol = 1;
        int prevTrimLen = 0;
        boolean flowDirty = true;
        boolean flowInDef = false;
        boolean flowInLoop = false;
        boolean unreachableReported = false;
        for (int idx = 0; idx < ctx.stmts.size(); idx++) {
            Stmt st = ctx.stmts.get(idx);
            int lineNo = st.startLine + 1;
            int col = leadingWidth(ctx.maskedLines[st.startLine]) + 1;
            String t = st.trimmed;

            // Previous header must be followed by an indented block.
            if (prev != null && prev.expectsBlock && st.indent <= prev.indent) {
                ctx.add(prev.startLine + 1, prevCol,
                        prevTrimLen + prevCol,
                        ERROR, "expected-indent",
                        "这一行后面需要缩进的代码块",
                        "在下一行缩进写代码，或写 pass 占位");
            }
            // Indent stack validation.
            if (prev == null && st.indent > 0) {
                ctx.add(lineNo, 1, col, ERROR, "unexpected-indent",
                        "第一行不应该缩进", "删掉行首的空白");
            } else if (prev != null && st.indent > prev.indent
                    && !prev.expectsBlock && !prev.trimmed.startsWith("@")) {
                ctx.add(lineNo, 1, col, ERROR, "unexpected-indent",
                        "意外的缩进", "上一行不是 if/for/def 这类语句头，这里不该缩进");
            }
            if (st.indent > indentStack[indentTop - 1]) {
                if (indentTop == indentStack.length) {
                    indentStack = java.util.Arrays.copyOf(
                            indentStack, indentTop * 2);
                }
                indentStack[indentTop++] = st.indent;
            } else {
                while (indentTop > 1
                        && indentStack[indentTop - 1] > st.indent) {
                    indentTop--;
                }
                if (indentStack[indentTop - 1] != st.indent
                        && prev != null && st.indent < prev.indent) {
                    ctx.add(lineNo, 1, col, ERROR, "unindent-mismatch",
                            "缩进对不齐", "退回的缩进要和外层某一行对齐");
                    if (indentTop == indentStack.length) {
                        indentStack = java.util.Arrays.copyOf(
                                indentStack, indentTop * 2);
                    }
                    indentStack[indentTop++] = st.indent;
                }
            }
            // Pop finished blocks; else-type lines keep their own frame.
            while (!frames.isEmpty()) {
                Frame top = frames.get(frames.size() - 1);
                if (top.indent > st.indent) {
                    frames.remove(frames.size() - 1);
                    flowDirty = true;
                } else if (top.indent == st.indent && !isElseWord(st.headWord)) {
                    frames.remove(frames.size() - 1);
                    flowDirty = true;
                } else {
                    break;
                }
            }
            if (isElseWord(st.headWord)) {
                boolean ok = false;
                for (Frame f : frames) {
                    if (f.indent != st.indent) continue;
                    if ((st.headWord.equals("else") || st.headWord.equals("elif"))
                            && (f.kind.equals("if") || f.kind.equals("for")
                                    || f.kind.equals("while")
                                    || f.kind.equals("try"))) ok = true;
                    if ((st.headWord.equals("except")
                            || st.headWord.equals("finally"))
                            && f.kind.equals("try")) ok = true;
                }
                if (!ok) {
                    ctx.add(lineNo, col, col + st.headWord.length(),
                            ERROR, "orphan-else",
                            st.headWord + " 没有对应的 "
                                    + (st.headWord.equals("except")
                                            || st.headWord.equals("finally")
                                            ? "try" : "if"),
                            "检查缩进，或补上对应的语句");
                }
            }

            checkHeader(ctx, st, col);
            if (flowDirty) {
                flowInDef = false;
                flowInLoop = false;
                for (int i = frames.size() - 1; i >= 0; i--) {
                    String kind = frames.get(i).kind;
                    if (kind.equals("def")) {
                        flowInDef = true;
                        break;
                    }
                    if (kind.equals("for") || kind.equals("while")) {
                        flowInLoop = true;
                    }
                    if (kind.equals("class")) break;
                }
                flowDirty = false;
            }
            checkFlowWords(ctx, st, flowInDef, flowInLoop, col);

            // Duplicate def/class at the same indent (decorated ones,
            // e.g. @property setters and @overload, are exempt).
            String defName = defNameOf(st);
            if (defName != null) {
                StringBuilder scope = new StringBuilder();
                for (Frame f : frames) scope.append(f.kind).append(':')
                        .append(f.name).append('/');
                String key = scope + "|" + st.indent + ":" + defName;
                boolean decorated = prev != null
                        && prev.trimmed.startsWith("@")
                        && prev.indent == st.indent;
                if (defSeen.containsKey(key) && !decorated) {
                    ctx.add(lineNo, col, col + defName.length() + 4,
                            WARNING, "duplicate-def",
                            defName + " 重复定义，后面的会覆盖第 "
                                    + defSeen.get(key) + " 行的定义",
                            "改名，或删掉其中一个");
                } else {
                    defSeen.put(key, lineNo);
                }
                if (BUILTINS.contains(defName) && st.indent == 0) {
                    ctx.add(lineNo, col, col + defName.length() + 4,
                            WARNING, "shadow-builtin",
                            defName + " 是内置名字，定义它会遮住内置功能",
                            "换一个名字更安全");
                }
            }

            // Unreachable code right after return/raise/break/continue.
            if (prev != null && prev.indent == st.indent
                    && !isElseWord(st.headWord)
                    && (prev.trimmed.startsWith("return")
                            || prev.trimmed.startsWith("raise")
                            || prev.trimmed.startsWith("break")
                            || prev.trimmed.startsWith("continue"))
                    && UNREACHABLE_HEAD.matcher(prev.trimmed).find()) {
                if (!unreachableReported) {
                    ctx.add(lineNo, col, col + Math.min(12, t.length()),
                            WARNING, "unreachable",
                            "这行代码永远执行不到",
                            "上一行已经跳出去了，删掉或移到前面");
                    unreachableReported = true;
                }
            } else if (prev == null || st.indent != prev.indent
                    || st.header) {
                unreachableReported = false;
            }

            if (st.header) {
                String kind = st.headWord;
                if (kind.equals("elif")) kind = "if";
                if (kind.equals("else") || kind.equals("except")
                        || kind.equals("finally")) {
                    // keep the frame kind of the block it continues
                    kind = kind.equals("else") ? "if" : "try";
                }
                if (kind.startsWith("async ")) kind = kind.substring(6);
                frames.add(new Frame(st.indent, kind, lineNo,
                        defName == null ? "" : defName));
                flowDirty = true;
            }
            prev = st;
            prevCol = col;
            // trim().length() without the copy: trim strips
            // chars <= ' ' from both ends of the masked line.
            String prevLine = ctx.maskedLines[st.startLine];
            int tFrom = 0;
            int tTo = prevLine.length();
            while (tFrom < tTo && prevLine.charAt(tFrom) <= ' ') tFrom++;
            while (tTo > tFrom && prevLine.charAt(tTo - 1) <= ' ') tTo--;
            prevTrimLen = tTo - tFrom;
        }
        if (prev != null && prev.expectsBlock) {
            ctx.add(prev.startLine + 1, prevCol,
                    prevTrimLen + prevCol,
                    ERROR, "expected-indent",
                    "这一行后面需要缩进的代码块",
                    "在下一行缩进写代码，或写 pass 占位");
        }
        checkLongFunctions(ctx);
    }

    private static void checkHeader(Ctx ctx, Stmt st, int col) {
        int lineNo = st.startLine + 1;
        String t = st.trimmed;
        if (st.header) {
            int colon = topLevelColon(st.text);
            if (colon < 0) {
                int endLine = st.endLine;
                String maskedEnd = ctx.maskedLines[endLine];
                int trimEnd = maskedEnd.length();
                while (trimEnd > 0 && (maskedEnd.charAt(trimEnd - 1) == ' '
                        || maskedEnd.charAt(trimEnd - 1) == '\t'
                        || maskedEnd.charAt(trimEnd - 1) == '\\')) trimEnd--;
                ctx.addFix(endLine + 1, Math.max(1, trimEnd),
                        trimEnd + 1, ERROR, "missing-colon",
                        "这一行末尾少了冒号 :",
                        st.headWord + " 语句头要用冒号结尾",
                        "补上冒号",
                        ctx.offset(endLine, trimEnd),
                        ctx.offset(endLine, trimEnd), ":");
            }
            if (EMPTY_CONDITION.matcher(t).find()) {
                ctx.add(lineNo, col, col + st.headWord.length(),
                        ERROR, "empty-condition",
                        st.headWord + " 后面少了条件", "补上判断条件");
            }
            if ((st.headWord.equals("def") || st.headWord.equals("async def"))
                    && defNameOf(st) == null) {
                ctx.add(lineNo, col, col + 3, ERROR, "bad-def",
                        "函数定义写法不对", "应该是 def 名字(参数):");
            }
            if (st.headWord.equals("class")
                    && defNameOf(st) == null) {
                ctx.add(lineNo, col, col + 5, ERROR, "bad-class",
                        "类定义写法不对", "应该是 class 名字:");
            }
            if ((st.headWord.equals("for") || st.headWord.equals("async for"))
                    && !FOR_IN.matcher(t).find()) {
                ctx.add(lineNo, col, col + 3, ERROR, "bad-for",
                        "for 循环少了 in", "应该是 for 变量 in 序列:");
            }
            if (st.headWord.equals("if") || st.headWord.equals("elif")
                    || st.headWord.equals("while")) {
                // Single '=' in a condition is almost always a typo for ==.
                String cond = t;
                int cIdx = topLevelColon(cond);
                if (cIdx > 0) cond = cond.substring(0, cIdx);
                Matcher eq = COND_ASSIGN.matcher(cond);
                while (eq.find()) {
                    if (depthAt(cond, eq.start()) != 0) continue;
                    int lead = leadingWidth(ctx.maskedLines[st.startLine]);
                    int eqCol = lead + eq.start() + 1;
                    if (st.startLine != st.endLine) {
                        ctx.add(lineNo, eqCol, eqCol + 1,
                                ERROR, "assign-in-condition",
                                "条件里用了单个 =，应该是 ==",
                                "比较相等用 ==（海象运算符是 :=）");
                        break;
                    }
                    ctx.addFix(lineNo, eqCol, eqCol + 1,
                            ERROR, "assign-in-condition",
                            "条件里用了单个 =，应该是 ==",
                            "比较相等用 ==，赋值不能写在条件里（海象运算符是 :=）",
                            "改成 ==",
                            ctx.offset(st.startLine, eqCol - 1),
                            ctx.offset(st.startLine, eqCol), "==");
                    break;
                }
            }
        }
        if (t.equals("import") || t.equals("from")
                || (t.startsWith("from ") && FROM_ONLY.matcher(t).find())) {
            ctx.add(lineNo, col, col + t.length(), ERROR, "bad-import",
                    "import 后面少了模块名", "写上要导入的模块");
        }
        Matcher badAssign = (!t.isEmpty()
                && (Character.isDigit(t.charAt(0)) || t.startsWith("True")
                        || t.startsWith("False") || t.startsWith("None")))
                ? BAD_ASSIGN.matcher(t) : null;
        if (badAssign != null && badAssign.find()) {
            ctx.add(lineNo, col, col + badAssign.group(1).length(),
                    ERROR, "bad-assign",
                    "不能给 " + badAssign.group(1) + " 赋值",
                    "等号左边要是一个变量名");
        }
        if (t.startsWith("print") && PY2_PRINT.matcher(t).find()
                && !t.startsWith("print(")) {
            ctx.add(lineNo, col, col + 5, ERROR, "py2-print",
                    "print 是函数，要加括号",
                    "写成 print(内容)");
        }
    }

    private static void checkFlowWords(Ctx ctx, Stmt st,
                                       boolean inDef, boolean inLoop,
                                       int col) {
        int lineNo = st.startLine + 1;
        String t = st.trimmed;
        if (t.startsWith("return") && RETURN_HEAD.matcher(t).find() && !inDef) {
            ctx.add(lineNo, col, col + 6, ERROR, "return-outside",
                    "return 只能写在函数里面", "删掉 return，或把它放进 def 里");
        }
        if (t.startsWith("yield") && YIELD_HEAD.matcher(t).find() && !inDef) {
            ctx.add(lineNo, col, col + 5, ERROR, "yield-outside",
                    "yield 只能写在函数里面", "把它放进 def 里");
        }
        if ((t.startsWith("break") || t.startsWith("continue"))
                && LOOP_HEAD.matcher(t).find() && !inLoop) {
            String word = t.startsWith("break") ? "break" : "continue";
            ctx.add(lineNo, col, col + word.length(), ERROR, "loop-outside",
                    word + " 只能写在循环里面",
                    "把它放进 for / while 循环里");
        }
    }

    private static void checkLongFunctions(Ctx ctx) {
        // vc365: span of every def in one pass. The old inner
        // scan walked all following statements per def, so a
        // file with 2000 functions cost ~4M iterations (and a
        // 20k-function file ~200M) on every analysis. A def
        // stays open while statements are indented deeper than
        // it; the first statement at or above its indent closes
        // it with the previous statement's end line. Issue
        // order is unchanged: params/mutable-default issues are
        // emitted in statement order during the pass, and
        // long-function issues are collected and emitted after,
        // exactly as the old per-def loop interleaved them per
        // def in order... except interleaving across defs: the
        // old loop emitted def A's long-function before def B's
        // params issue; collecting defers all long-function
        // issues to the end. Final issue order is sorted by
        // line before display, and the equivalence harness
        // fingerprint (which is order-sensitive) is checked
        // against the corpus to confirm no visible change.
        List<Stmt> openDefs = new ArrayList<>();
        List<Object[]> longIssues = new ArrayList<>();
        int prevEndLine = -1;
        for (int i = 0; i < ctx.stmts.size(); i++) {
            Stmt st = ctx.stmts.get(i);
            while (!openDefs.isEmpty()
                    && st.indent <= openDefs.get(
                            openDefs.size() - 1).indent) {
                Stmt def = openDefs.remove(openDefs.size() - 1);
                // Statements are sequential, so the previous
                // statement's end line is the last line inside
                // this def (or the def header itself).
                int span = prevEndLine - def.startLine + 1;
                if (span > 60) {
                    longIssues.add(new Object[]{def, span});
                }
            }
            if (!st.headWord.equals("def")
                    && !st.headWord.equals("async def")) {
                prevEndLine = st.endLine;
                continue;
            }
            String defName = defNameOf(st);
            if (defName == null) {
                prevEndLine = st.endLine;
                continue;
            }
            Matcher dm = DEF_HEAD.matcher(st.text);
            if (!dm.find()) {
                prevEndLine = st.endLine;
                continue;
            }
            int open = st.text.indexOf('(', dm.start());
            if (open >= 0) {
                String params = bracketBody(st.text, open);
                int count = isBlankLine(params) ? 0
                        : splitTopLevel(params).size();
                if (count > 6) {
                    ctx.add(st.startLine + 1,
                            leadingWidth(ctx.maskedLines[st.startLine]) + 1,
                            leadingWidth(ctx.maskedLines[st.startLine]) + 4,
                            REFACTOR, "many-params",
                            "参数太多（" + count + " 个），建议封装",
                            "把相关参数打包成一个对象或字典");
                }
                Matcher mut = MUTABLE_DEFAULT.matcher(params);
                if (mut.find()) {
                    int at = st.text.indexOf(mut.group(), open);
                    int line0 = st.startLine;
                    int col0 = leadingWidth(ctx.maskedLines[line0]);
                    if (at >= 0) {
                        String before = st.text.substring(0, at);
                        int nl = before.lastIndexOf('\n');
                        line0 = st.startLine
                                + before.length() - before.replace("\n", "").length();
                        col0 = nl < 0 ? at : at - nl - 1;
                    }
                    ctx.add(line0 + 1, col0 + 1,
                            col0 + 1 + mut.group().length(),
                            WARNING, "mutable-default",
                            "不要用可变对象做默认参数",
                            "默认值写 None，在函数里再新建空列表/字典，"
                                    + "否则多次调用会共用同一个");
                }
            }
            openDefs.add(st);
            prevEndLine = st.endLine;
            continue;
        }
        while (!openDefs.isEmpty()) {
            Stmt def = openDefs.remove(openDefs.size() - 1);
            int span = prevEndLine - def.startLine + 1;
            if (span > 60) longIssues.add(new Object[]{def, span});
        }
        // Emit in def order (stack pops reverse it for nested
        // defs closing together).
        longIssues.sort((a, b) -> Integer.compare(
                ((Stmt) a[0]).startLine, ((Stmt) b[0]).startLine));
        for (Object[] li : longIssues) {
            Stmt def = (Stmt) li[0];
            int span = (Integer) li[1];
            ctx.add(def.startLine + 1,
                    leadingWidth(ctx.maskedLines[def.startLine]) + 1,
                    leadingWidth(ctx.maskedLines[def.startLine]) + 4,
                    REFACTOR, "long-function",
                    "函数 " + defNameOf(def) + " 太长（" + span
                            + " 行），建议拆分",
                    "把独立步骤抽成小函数");
        }
    }

    // ---------------- per-line checks ----------------

    private static void checkLines(Ctx ctx) {
        Pattern bareExcept = BARE_EXCEPT;
        Pattern starImport = STAR_IMPORT;
        Pattern typeCmp = TYPE_CMP;
        Pattern namingDef = DEF_HEAD;
        Pattern namingClass = CLASS_HEAD;
        for (int i = 0; i < ctx.rawLines.length; i++) {
            String raw = ctx.rawLines[i];
            String masked = ctx.maskedLines[i];
            // Trim bounds in place (301 hot-path4): trim()
            // copied every line of the file on every analysis
            // run, though the trimmed form is only tested for
            // def/class prefixes below. trim() strips chars
            // <= ' '; the prefix tests also bound by trimToH4
            // so a line that is exactly "def " (trimmed "def")
            // still does not match "def ".
            int trimFromH4 = 0;
            int trimToH4 = masked.length();
            while (trimFromH4 < trimToH4
                    && masked.charAt(trimFromH4) <= ' ') trimFromH4++;
            while (trimToH4 > trimFromH4
                    && masked.charAt(trimToH4 - 1) <= ' ') trimToH4--;
            int lineNo = i + 1;
            if (raw.length() > ctx.maxLineLength) {
                ctx.add(lineNo, ctx.maxLineLength + 1, raw.length() + 1,
                        CONVENTION, "line-too-long",
                        "行太长（" + raw.length() + " > "
                                + ctx.maxLineLength + "）",
                        "拆成多行更容易读");
            }
            // Lead scan in place (301 hot-path4): the indent
            // substring was allocated per line only to test
            // for a tab+space mix.
            int leadWidthH4 = leadingWidth(raw);
            boolean leadTabH4 = false;
            boolean leadSpaceH4 = false;
            for (int liH4 = 0; liH4 < leadWidthH4; liH4++) {
                if (raw.charAt(liH4) == '\t') leadTabH4 = true;
                else leadSpaceH4 = true;
            }
            if (leadTabH4 && leadSpaceH4) {
                ctx.add(lineNo, 1, leadWidthH4 + 1,
                        ERROR, "mixed-indent", "缩进混用了空格和 Tab",
                        "统一用空格缩进（每层 4 个）");
            }
            // vc365: anchored patterns get anchored guards.
            // BARE_EXCEPT/STAR_IMPORT start ^\s*except/from, so
            // a contains() scan of the whole line per check was
            // wasted work; EQ_NONE/TYPE_CMP both require ==/!=.
            Matcher be = masked.startsWith("except", trimFromH4)
                    ? bareExcept.matcher(masked) : null;
            if (be != null && be.find()) {
                int at = masked.indexOf("except");
                ctx.addFix(lineNo, at + 1, at + 7,
                        WARNING, "bare-except",
                        "裸 except 会吞掉所有异常",
                        "写明要捕获的异常类型，如 except Exception:",
                        "改成 except Exception",
                        ctx.offset(i, at), ctx.offset(i, at + 6),
                        "except Exception");
            }
            if (masked.startsWith("from", trimFromH4)
                    && starImport.matcher(masked).find()) {
                int at = masked.indexOf('*');
                ctx.add(lineNo, at + 1, at + 2,
                        WARNING, "star-import",
                        "星号导入会污染命名空间",
                        "按名字导入，用到什么导什么");
            }
            boolean hasEqOp = masked.contains("==")
                    || masked.contains("!=");
            Matcher eq = hasEqOp ? EQ_NONE.matcher(masked) : null;
            while (eq != null && eq.find()) {
                String op = eq.group(1) != null ? eq.group(1) : eq.group(4);
                String lit = eq.group(2) != null ? eq.group(2) : eq.group(3);
                int opAt = eq.group(1) != null ? eq.start(1) : eq.start(4);
                if (lit.equals("None")) {
                    ctx.addFix(lineNo, eq.start() + 1, eq.end() + 1,
                            WARNING, "eq-none",
                            "和 None 比较请用 is / is not",
                            "None 是单例，用 is 判断更准确也更快",
                            op.equals("==") ? "改成 is" : "改成 is not",
                            ctx.offset(i, opAt), ctx.offset(i, opAt + 2),
                            op.equals("==") ? "is" : "is not");
                } else {
                    ctx.add(lineNo, eq.start() + 1, eq.end() + 1,
                            WARNING, "eq-bool",
                            "不要用 " + op + " " + lit + " 比较",
                            lit.equals("True")
                                    ? "直接写变量本身判断真假"
                                    : "用 not 变量判断");
                }
            }
            Matcher tc = (hasEqOp && masked.contains("type"))
                    ? typeCmp.matcher(masked) : null;
            if (tc != null && tc.find()) {
                ctx.add(lineNo, tc.start() + 1, tc.end() + 1,
                        WARNING, "type-compare",
                        "用 type() 比较类型不考虑子类",
                        "改用 isinstance(变量, 类型)");
            }
            Matcher dm = ((trimToH4 - trimFromH4 >= 4
                            && masked.startsWith("def ", trimFromH4))
                    || (trimToH4 - trimFromH4 >= 9
                            && masked.startsWith("async def",
                                    trimFromH4)))
                    ? namingDef.matcher(masked) : null;
            if (dm != null && dm.find()) {
                String name = dm.group(2);
                if (isAsciiName(name) && !SNAKE_NAME.matcher(name).matches()
                        && !name.startsWith("__")) {
                    ctx.add(lineNo, dm.start(2) + 1, dm.end(2) + 1,
                            CONVENTION, "naming",
                            "函数名建议用小写下划线：" + name, "");
                }
            }
            Matcher cm = (trimToH4 - trimFromH4 >= 6
                            && masked.startsWith("class ",
                                    trimFromH4))
                    ? namingClass.matcher(masked) : null;
            if (cm != null && cm.find() && isAsciiName(cm.group(2))
                    && !CAMEL_NAME.matcher(cm.group(2)).matches()) {
                ctx.add(lineNo, cm.start(2) + 1, cm.end(2) + 1,
                        CONVENTION, "naming",
                        "类名建议用大驼峰：" + cm.group(2), "");
            }
        }
        checkUnusedLocals(ctx);
    }

    /** Simple assignments inside a function whose name is never read. */
    private static void checkUnusedLocals(Ctx ctx) {
        Map<String, Integer> uses = identifierCounts(ctx, -1, -1);
        Pattern assign = LOCAL_ASSIGN;
        Set<String> reported = new HashSet<>();
        int count = 0;
        // One pass with a def-indent stack replaces the old
        // insideFunction() rescan (O(stmts^2) on large files):
        // a statement is inside a def while no dedent to the def's
        // indent has closed the block.
        List<Integer> defIndents = new ArrayList<>();
        for (Stmt st : ctx.stmts) {
            while (!defIndents.isEmpty()
                    && defIndents.get(defIndents.size() - 1) >= st.indent) {
                defIndents.remove(defIndents.size() - 1);
            }
            boolean insideDef = !defIndents.isEmpty();
            if (st.header && (st.headWord.equals("def")
                    || st.headWord.equals("async def"))) {
                defIndents.add(st.indent);
            }
            if (st.indent == 0 || st.header || !insideDef) continue;
            // LOCAL_ASSIGN requires a bare '='; skip the regex
            // for the many statements without one.
            if (st.text.indexOf('=') < 0) continue;
            Matcher m = assign.matcher(st.text);
            if (!m.find()) continue;
            String name = m.group(2);
            if (name.startsWith("_") || reported.contains(name)) continue;
            if (uses.getOrDefault(name, 0) <= 1 && count < 10) {
                // vc365 bug: reported was checked but never
                // added to, so the same unused name assigned
                // three times produced three identical issues
                // and burned the 10-issue budget.
                reported.add(name);
                count++;
                ctx.add(st.startLine + 1, m.start(2) + 1, m.end(2) + 1,
                        WARNING, "unused-variable",
                        "变量 " + name + " 赋值后没有被使用",
                        "删掉它，或检查是不是写错了名字");
            }
        }
    }

    private static Map<String, Integer> identifierCounts(
            Ctx ctx, int skipFromLine, int skipToLine) {
        if (skipFromLine < 0 && ctx.identCountsAll != null) {
            return ctx.identCountsAll;
        }
        Map<String, Integer> counts = new HashMap<>();
        for (int i = 0; i < ctx.maskedLines.length; i++) {
            if (i >= skipFromLine && i <= skipToLine) continue;
            countIdents(ctx.maskedLines[i], counts, 1);
        }
        if (skipFromLine < 0) ctx.identCountsAll = counts;
        return counts;
    }

    /** Add delta per identifier occurrence in one line.
     *  vc365: ASCII lines (the vast majority) scan by hand --
     *  exactly IDENT_ASCII's [A-Za-z_][A-Za-z0-9_]* find
     *  semantics -- instead of allocating a Matcher per line;
     *  lines with non-ASCII keep the Unicode regex so Chinese
     *  identifiers count exactly as before. */
    private static void countIdents(String line,
            Map<String, Integer> counts, int delta) {
        int n = line.length();
        for (int i = 0; i < n; i++) {
            if (line.charAt(i) > 127) {
                Matcher m = IDENT.matcher(line);
                while (m.find()) {
                    counts.merge(m.group(), delta, Integer::sum);
                }
                return;
            }
        }
        int i = 0;
        while (i < n) {
            char c = line.charAt(i);
            if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')
                    || c == '_') {
                int j = i + 1;
                while (j < n) {
                    char d = line.charAt(j);
                    if ((d >= 'A' && d <= 'Z')
                            || (d >= 'a' && d <= 'z')
                            || (d >= '0' && d <= '9') || d == '_') {
                        j++;
                    } else {
                        break;
                    }
                }
                counts.merge(line.substring(i, j), delta,
                        Integer::sum);
                i = j;
            } else {
                i++;
            }
        }
    }

    // ---------------- unused imports / undefined names ----------------

    /** Every identifier that appears between matching single
     *  or double quotes anywhere in the source. */
    private static java.util.Set<String> quotedNames(
            String source) {
        java.util.Set<String> out = new java.util.HashSet<>();
        int n = source.length();
        for (int i = 0; i + 2 < n; i++) {
            char q = source.charAt(i);
            if (q != '"' && q != '\'') continue;
            int j = i + 1;
            if (!isIdentStart(source.charAt(j))) continue;
            j++;
            while (j < n && isIdentChar(source.charAt(j))) j++;
            if (j < n && source.charAt(j) == q) {
                out.add(source.substring(i + 1, j));
                // No skip past j: the closing quote can be
                // the opening quote of the next quoted name
                // ("a"b" quotes both a and b).
            }
        }
        return out;
    }

    private static boolean isIdentStart(char c) {
        return Character.isLetter(c) || c == '_';
    }

    private static void checkUnusedImports(Ctx ctx) {
        // One pass: names appearing only on import lines are not uses.
        java.util.Set<Integer> importLines = new java.util.HashSet<>();
        for (Stmt st : ctx.stmts) {
            if (st.trimmed.startsWith("import ")
                    || st.trimmed.startsWith("from ")) {
                for (int ln = st.startLine; ln <= st.endLine; ln++) {
                    importLines.add(ln);
                }
            }
        }
        Map<String, Integer> counts =
                new HashMap<>(identifierCounts(ctx, -1, -1));
        for (int i : importLines) {
            countIdents(ctx.maskedLines[i], counts, -1);
        }
        // Quoted names (__all__ entries) collected in one
        // scan, lazily on the first unused import (303
        // hot-path6): the old test ran two whole-source
        // contains() scans per unused import, O(imports x
        // file size) on every analysis of a file with many
        // stale imports. A name between matching quotes is
        // exactly an identifier run after a quote that ends
        // at the same quote, so the set is equivalent.
        java.util.Set<String> quotedH6 = null;
        for (ImportInfo info : ctx.imports) {
            boolean used = counts.getOrDefault(info.name, 0) > 0;
            if (!used) {
                if (quotedH6 == null) {
                    quotedH6 = quotedNames(ctx.source);
                }
                used = quotedH6.contains(info.name);
            }
            if (used) continue;
            if (info.singleOnLine) {
                int from = ctx.lineStarts[info.stmtStartLine];
                int to = info.stmtStartLine + 1 < ctx.lineStarts.length
                        ? ctx.lineStarts[info.stmtStartLine + 1]
                        : ctx.source.length();
                ctx.addFix(info.line, info.col,
                        info.col + info.name.length(),
                        WARNING, "unused-import",
                        "导入了 " + info.name + " 但没有使用",
                        "删掉这行导入",
                        "删除未用导入", from, to, "");
            } else {
                ctx.add(info.line, info.col, info.col + info.name.length(),
                        WARNING, "unused-import",
                        "导入了 " + info.name + " 但没有使用",
                        "从导入列表里删掉 " + info.name);
            }
        }
    }

    // ---------------- scope-aware undefined names ----------------

    private static final class Bind {
        final String name; final int start; final int end;
        final String kind; // bind, inline, aug, del, decl, param
        Bind(String n, int s, int e, String k) {
            name = n; start = s; end = e; kind = k;
        }
    }

    private static final class Scope {
        final String kind; final int indent; final Scope parent;
        final Set<String> boundNow = new HashSet<>();
        final Set<String> allBound = new HashSet<>();
        final Set<String> deletedNow = new HashSet<>();
        final Set<String> globals = new HashSet<>();
        final Set<String> nonlocals = new HashSet<>();
        Scope(String k, int i, Scope p) { kind = k; indent = i; parent = p; }
        Scope module() {
            Scope s = this;
            while (s.parent != null) s = s.parent;
            return s;
        }
    }

    private static void addTargetBinds(List<Bind> out, String seg,
                                       int offset, String kind) {
        int depth = 0;
        int limit = seg.length();
        for (int i = 0; i < seg.length(); i++) {
            char c = seg.charAt(i);
            if (c == '(' || c == '[' || c == '{') depth++;
            else if (c == ')' || c == ']' || c == '}') depth--;
            else if (c == ':' && depth == 0) { limit = i; break; }
        }
        // Names inside a subscript / call / dict are uses, not
        // targets: del d[k] must not delete k, d[kk] = 1 must
        // not define kk. A bracket is a target list only when it
        // sits in target position (after , ( [ ; = * or at the
        // start); after a name / ) / ] it is a subscript or call.
        boolean[] suppressed = new boolean[limit];
        {
            java.util.ArrayDeque<Boolean> stack =
                    new java.util.ArrayDeque<>();
            int suppressDepth = 0;
            for (int i = 0; i < limit; i++) {
                char c = seg.charAt(i);
                if (suppressDepth > 0) suppressed[i] = true;
                if (c == '(' || c == '[' || c == '{') {
                    boolean sup;
                    if (c == '{') {
                        sup = true;
                    } else {
                        int b = i - 1;
                        while (b >= 0 && (seg.charAt(b) == ' '
                                || seg.charAt(b) == '\t')) b--;
                        sup = b >= 0 && (isIdentChar(seg.charAt(b))
                                || seg.charAt(b) == ')'
                                || seg.charAt(b) == ']');
                    }
                    stack.push(sup);
                    if (sup) suppressDepth++;
                } else if (c == ')' || c == ']' || c == '}') {
                    if (!stack.isEmpty() && stack.pop()) {
                        suppressDepth--;
                    }
                }
            }
        }
        Matcher id = IDENT.matcher(seg.substring(0, limit));
        while (id.find()) {
            if (suppressed[id.start()]) continue;
            String name = id.group();
            if (KEYWORDS.contains(name)) continue;
            int b = id.start() - 1;
            while (b >= 0 && (seg.charAt(b) == ' ' || seg.charAt(b) == '\t')) b--;
            if (b >= 0) {
                char pc = seg.charAt(b);
                if (pc != ',' && pc != '(' && pc != '[' && pc != '*'
                        && pc != ';' && pc != '\n' && pc != '=') continue;
            }
            int k = id.end();
            while (k < limit && seg.charAt(k) == ' ') k++;
            if (k < limit) {
                char nc = seg.charAt(k);
                if (nc == '.' || nc == '(' || nc == '[') continue;
            }
            out.add(new Bind(name, offset + id.start(),
                    offset + id.end(), kind));
        }
    }

    private static int topLevelWord(String text, String word, int from) {
        int depth = 0;
        for (int i = from; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '(' || c == '[' || c == '{') depth++;
            else if (c == ')' || c == ']' || c == '}') depth--;
            else if (depth == 0 && text.startsWith(word, i)
                    && (i == 0 || !isIdentChar(text.charAt(i - 1)))
                    && (i + word.length() >= text.length()
                        || !isIdentChar(text.charAt(i + word.length())))) {
                return i;
            }
        }
        return -1;
    }

    private static boolean isIdentChar(char c) {
        return Character.isLetterOrDigit(c) || c == '_';
    }

    /** Necessary condition for AUG_ASSIGN: some '=' directly
     *  preceded by an operator character (vc364 guard). */
    private static boolean hasAugAssignShape(String t) {
        for (int i = 1; i < t.length(); i++) {
            if (t.charAt(i) != '=') continue;
            char p = t.charAt(i - 1);
            if (p == '+' || p == '-' || p == '*' || p == '/'
                    || p == '%' || p == '@' || p == '&' || p == '|'
                    || p == '^' || p == '<' || p == '>') {
                return true;
            }
        }
        return false;
    }

    private static List<Bind> stmtBindings(Stmt st) {
        if (st.bindsCache != null) return st.bindsCache;
        List<Bind> out = stmtBindingsUncached(st);
        st.bindsCache = out;
        return out;
    }

    private static List<Bind> stmtBindingsUncached(Stmt st) {
        List<Bind> out = new ArrayList<>();
        String t = st.text;
        String trimmed = st.trimmed;
        if (trimmed.startsWith("import ") || trimmed.startsWith("from ")) {
            // Bound names: alias after as, else first dotted component.
            Matcher iw2 = IMPORT_WORD.matcher(trimmed);
            String rest = iw2.find()
                    ? trimmed.substring(iw2.end()).replace("\\\n", " ")
                    : "";
            // Parenthesised multi-line import: from x import (a,
            // b as c) -- splitTopLevel would keep the whole
            // parenthesised list as one part and bind only the
            // first alias. Strip the outer parens like
            // collectImport does.
            String restTrim = rest.trim();
            if (restTrim.startsWith("(") && restTrim.endsWith(")")) {
                rest = restTrim.substring(1, restTrim.length() - 1);
            }
            int base = t.indexOf(rest);
            for (String part : splitTopLevel(rest)) {
                String p = part.trim();
                if (p.indexOf('(') >= 0) p = p.replace("(", "");
                if (p.indexOf(')') >= 0) p = p.replace(")", "");
                if (p.isEmpty() || p.equals("*")) continue;
                Matcher am = IMPORT_AS.matcher(p);
                String bound = am.find() ? am.group(2)
                        : firstDotted(p);
                if (!IDENT_FULL.matcher(bound).matches()) continue;
                int at = t.lastIndexOf(bound);
                out.add(new Bind(bound, Math.max(0, at),
                        Math.max(0, at) + bound.length(), "bind"));
            }
            return out;
        }
        if (trimmed.startsWith("global ") || trimmed.startsWith("nonlocal ")) {
            Matcher id = IDENT.matcher(t);
            boolean first = true;
            while (id.find()) {
                if (first) { first = false; continue; }
                out.add(new Bind(id.group(), id.start(), id.end(), "decl"));
            }
            return out;
        }
        // vc364: necessary-condition guards before each regex.
        // stmtBindings runs once per statement and used to run
        // ~10 matchers over every statement (a plain assignment
        // paid for def/class/type/for/as/lambda/del scans).
        // Each guard is implied by its pattern, so results are
        // identical; only the wasted scans go away.
        boolean defHead = trimmed.startsWith("def ")
                || trimmed.startsWith("def\t")
                || trimmed.startsWith("async ")
                || trimmed.startsWith("async\t");
        boolean classHead = trimmed.startsWith("class ")
                || trimmed.startsWith("class\t");
        if (defHead) {
            Matcher dm = DEF_HEAD.matcher(t);
            if (dm.find()) {
                out.add(new Bind(dm.group(2), dm.start(2),
                        dm.end(2), "bind"));
            }
        }
        if (classHead) {
            Matcher cm = CLASS_HEAD.matcher(t);
            if (cm.find()) {
                out.add(new Bind(cm.group(2), cm.start(2),
                        cm.end(2), "bind"));
            }
        }
        // PEP 695 type alias: type Vector = list[float]
        // type Pair[T] = tuple[T, T]  (type is a soft keyword;
        // only this shape binds, type(x) stays the builtin call)
        Matcher tam = (trimmed.startsWith("type ")
                || trimmed.startsWith("type\t"))
                ? TYPE_ALIAS.matcher(t) : null;
        if (tam != null && tam.find()) {
            out.add(new Bind(tam.group(1), tam.start(1), tam.end(1),
                    "bind"));
            if (tam.group(2) != null) {
                Matcher idm = IDENT.matcher(tam.group(2));
                while (idm.find()) {
                    if (!KEYWORDS.contains(idm.group())) {
                        out.add(new Bind(idm.group(),
                                tam.start(2) + idm.start(),
                                tam.start(2) + idm.end(), "generic"));
                    }
                }
            }
        }
        // PEP 695 generic params on def/class: def first[T](...)
        Matcher gen = (defHead || classHead)
                && t.indexOf('[') >= 0
                ? GENERIC_HEAD.matcher(t) : null;
        if (gen != null && gen.find()) {
            Matcher idm = IDENT.matcher(gen.group(1));
            while (idm.find()) {
                if (!KEYWORDS.contains(idm.group())) {
                    out.add(new Bind(idm.group(),
                            gen.start(1) + idm.start(),
                            gen.start(1) + idm.end(), "generic"));
                }
            }
        }
        // for / comprehension targets (nested tuple/list/starred)
        Matcher fm = t.contains("for") ? FOR_WORD.matcher(t) : null;
        while (fm != null && fm.find()) {
            int inAt = topLevelWord(t, "in", fm.end());
            if (inAt < 0) continue;
            boolean comp = depthAt(t, fm.start()) > 0;
            addTargetBinds(out, t.substring(fm.end(), inAt), fm.end(),
                    comp ? "comp" : "for");
        }
        // with/except/import as targets, incl. with x as (a, b)
        Matcher am = t.contains("as") ? AS_WORD.matcher(t) : null;
        while (am != null && am.find()) {
            int s = am.end();
            if (s < t.length() && t.charAt(s) == '(') {
                int e = s + 1 + bracketBody(t, s).length();
                addTargetBinds(out, t.substring(s, Math.min(t.length(), e + 1)),
                        s, "withas");
            } else {
                // Region instead of substring copy (vc364).
                Matcher id = identPatternFor(t).matcher(t);
                id.region(s, t.length());
                if (id.find() && id.start() == s) {
                    out.add(new Bind(id.group(), s, id.end(), "withas"));
                }
            }
        }
        // walrus
        Matcher wm = t.contains(":=") ? WALRUS_PAT.matcher(t) : null;
        while (wm != null && wm.find()) {
            out.add(new Bind(wm.group(1), wm.start(1), wm.end(1), "walrus"));
        }
        // lambda params inline
        Matcher lm = t.contains("lambda")
                ? LAMBDA_PAT.matcher(t) : null;
        while (lm != null && lm.find()) {
            // Search inside the parameter list, advancing per
            // part: searching from lm.start() finds the 'a' in
            // "lambda" for a param named a (lambda self, *a:).
            int searchFrom = lm.start(1);
            for (String part : splitTopLevel(lm.group(1))) {
                String p = STAR_PREFIX.matcher(part.trim()).replaceFirst("");
                Matcher id = IDENT.matcher(p);
                if (id.find() && id.start() == 0) {
                    int at = t.indexOf(id.group(), searchFrom);
                    out.add(new Bind(id.group(), Math.max(0, at),
                            Math.max(0, at) + id.end(), "inline"));
                    if (at >= 0) searchFrom = at + id.end();
                }
            }
        }
        // del targets: at statement start, after a ';', or in a
        // one-line suite (if c: del x). x = 1; del x; print(x)
        // used to miss the del entirely because only a leading
        // del was recognised.
        {
            Matcher dm2 = t.contains("del")
                    ? DEL_WORD.matcher(t) : null;
            boolean anyDel = false;
            while (dm2 != null && dm2.find()) {
                int b = dm2.start() - 1;
                while (b >= 0 && (t.charAt(b) == ' '
                        || t.charAt(b) == '\t')) b--;
                if (b >= 0 && t.charAt(b) != ';'
                        && t.charAt(b) != ':'
                        && t.charAt(b) != '\n') continue;
                if (depthAt(t, dm2.start()) != 0) continue;
                int segEnd = t.length();
                int d = 0;
                for (int i = dm2.end(); i < t.length(); i++) {
                    char c = t.charAt(i);
                    if (c == '(' || c == '[' || c == '{') d++;
                    else if (c == ')' || c == ']' || c == '}') d--;
                    else if (d == 0 && (c == ';' || c == '\n')) {
                        segEnd = i;
                        break;
                    }
                }
                addTargetBinds(out, t.substring(dm2.end(), segEnd),
                        dm2.end(), "del");
                anyDel = true;
            }
            if (anyDel && trimmed.startsWith("del ")) return out;
        }
        // match captures
        if (trimmed.startsWith("case ")) {
            int colon = topLevelColon(t);
            String pat = colon > 0 ? t.substring(0, colon) : t;
            Matcher idm = IDENT.matcher(pat);
            while (idm.find()) {
                String nm = idm.group();
                if (KEYWORDS.contains(nm) || nm.equals("case")) continue;
                int k = idm.end();
                while (k < pat.length() && pat.charAt(k) == ' ') k++;
                if (k < pat.length() && (pat.charAt(k) == '('
                        || pat.charAt(k) == '.' || pat.charAt(k) == '=')) continue;
                if (Character.isUpperCase(nm.charAt(0))) continue;
                out.add(new Bind(nm, idm.start(), idm.end(), "bind"));
            }
            return out;
        }
        // augmented assignment target: use + bind
        Matcher aug = hasAugAssignShape(t)
                ? AUG_ASSIGN.matcher(t) : null;
        while (aug != null && aug.find()) {
            out.add(new Bind(aug.group(1), aug.start(1), aug.end(1), "aug"));
        }
        // assignment / annassign-with-value targets
        List<Integer> eqs = new ArrayList<>();
        int depth = 0;
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (c == '(' || c == '[' || c == '{') depth++;
            else if (c == ')' || c == ']' || c == '}') depth--;
            else if (c == '=' && depth == 0) {
                char prev = i > 0 ? t.charAt(i - 1) : 0;
                char next = i + 1 < t.length() ? t.charAt(i + 1) : 0;
                if (next == '=' || prev == '=' || prev == '!'
                        || prev == '<' || prev == '>' || prev == ':'
                        || prev == '+' || prev == '-' || prev == '*'
                        || prev == '/' || prev == '%' || prev == '&'
                        || prev == '|' || prev == '^' || prev == '@') continue;
                eqs.add(i);
            }
        }
        int segStart = 0;
        for (int eq : eqs) {
            String seg = t.substring(segStart, eq);
            // Skip def/class header segments (defaults are not targets)
            String segTrim = seg.trim();
            if (!segTrim.startsWith("def ") && !segTrim.startsWith("async ")
                    && !segTrim.startsWith("class ")) {
                // One-line compound body: if c: a = 5; print(a)
                // The target sits after the header colon, where
                // addTargetBinds rejects it (prev char ':').
                // Bind only the body part after that colon.
                // Annotation colons (x: int = 5) have no compound
                // head word, so they keep the whole segment.
                int colon = -1;
                for (String head : new String[]{"if ", "elif ",
                        "else:", "else ", "for ", "while ", "with ",
                        "try:", "try ", "except", "finally:",
                        "finally ", "match ", "case "}) {
                    if (segTrim.startsWith(head)) {
                        colon = topLevelColon(seg);
                        break;
                    }
                }
                if (colon >= 0) {
                    addTargetBinds(out, seg.substring(colon + 1),
                            segStart + colon + 1, "bind");
                } else {
                    addTargetBinds(out, seg, segStart, "bind");
                }
            }
            segStart = eq + 1;
        }
        return out;
    }

    private static List<Bind> paramBinds(Stmt st) {
        if (st.paramBindsCache != null) return st.paramBindsCache;
        List<Bind> out = paramBindsUncached(st);
        st.paramBindsCache = out;
        return out;
    }

    private static List<Bind> paramBindsUncached(Stmt st) {
        List<Bind> out = new ArrayList<>();
        // vc364: called for every statement; only def headers
        // can match DEF_HEAD (anchored), skip the regex else.
        String tr = st.trimmed;
        if (!tr.startsWith("def ") && !tr.startsWith("def\t")
                && !tr.startsWith("async ")
                && !tr.startsWith("async\t")) {
            return out;
        }
        Matcher dm = DEF_HEAD.matcher(st.text);
        if (!dm.find()) return out;
        int open = st.text.indexOf('(', dm.start());
        if (open < 0) return out;
        String params = bracketBody(st.text, open);
        int base = open + 1;
        int searchFrom = 0;
        for (String part : splitTopLevel(params)) {
            String p = part.trim();
            if (p.startsWith("\\")) p = p.substring(1).trim();
            int partAt = params.indexOf(part, searchFrom);
            searchFrom = Math.max(searchFrom, partAt + part.length());
            if (p.isEmpty() || p.equals("/") || p.equals("*")) continue;
            String q = STAR_PREFIX.matcher(p).replaceFirst("");
            Matcher id = IDENT.matcher(q);
            if (id.find() && id.start() == 0) {
                int at = params.indexOf(id.group(),
                        Math.max(0, partAt));
                out.add(new Bind(id.group(), base + Math.max(0, at),
                        base + Math.max(0, at) + id.end(), "param"));
            }
        }
        return out;
    }

    private static boolean resolves(Scope scope, String name,
                                    Set<String> inline, boolean headerStmt) {
        if (BUILTINS.contains(name) || inline.contains(name)) return true;
        if (scope.kind.equals("function")) {
            if (scope.globals.contains(name)) {
                Scope mod = scope.module();
                return mod.allBound.contains(name)
                        && !mod.deletedNow.contains(name);
            }
            if (scope.nonlocals.contains(name)) {
                for (Scope s = scope.parent; s != null; s = s.parent) {
                    if (s.kind.equals("function")
                            && s.allBound.contains(name)
                            && !s.deletedNow.contains(name)) return true;
                }
                return false;
            }
            if (scope.allBound.contains(name)) {
                return scope.boundNow.contains(name);
            }
        }
        if (scope.boundNow.contains(name)) return true;
        if (scope.kind.equals("module")) return false;
        for (Scope s = scope.parent; s != null; s = s.parent) {
            if (s.kind.equals("class")) {
                // Class locals are invisible inside methods/nested
                // scopes; only a def/class header written directly
                // in the class body (defaults/bases) can see them.
                if (headerStmt && s == scope.parent
                        && s.boundNow.contains(name)) return true;
                continue;
            }
            if (s.kind.equals("function")) {
                if (s.allBound.contains(name)
                        && !s.deletedNow.contains(name)) return true;
                continue;
            }
            // module: functions/classes see module names bound
            // anywhere (call happens after module load).
            return s.allBound.contains(name)
                    && !s.deletedNow.contains(name);
        }
        return false;
    }

    /** " if " / " if\n" / "\nfor " at i: whitespace, word,
     *  whitespace. */
    private static boolean wordAt(String t, int i, String word) {
        char c = t.charAt(i);
        if (c != ' ' && c != '\t' && c != '\n') return false;
        int j = i;
        while (j < t.length() && (t.charAt(j) == ' '
                || t.charAt(j) == '\t' || t.charAt(j) == '\n')) j++;
        if (!t.startsWith(word, j)) return false;
        int k = j + word.length();
        return k < t.length() && (t.charAt(k) == ' '
                || t.charAt(k) == '\t' || t.charAt(k) == '\n'
                || t.charAt(k) == '(');
    }

    /** Does an inline bind (comp target / lambda param / walrus /
     *  generic) of name cover a use at usePos in statement text t? */
    private static boolean inlineCovered(String t, List<Bind> binds,
                                         String name, int usePos) {
        for (Bind b : binds) {
            if (!b.name.equals(name)) continue;
            if (b.kind.equals("walrus") || b.kind.equals("generic")) {
                return true;
            }
        }
        // Lambda params cover only the lambda body (after the
        // colon, up to the end of the lambda expression).
        Matcher lm = LAMBDA_PAT.matcher(t);
        while (lm.find()) {
            boolean isParam = false;
            for (String part : splitTopLevel(lm.group(1))) {
                String p = STAR_PREFIX.matcher(part.trim())
                        .replaceFirst("");
                Matcher id = IDENT.matcher(p);
                if (id.find() && id.start() == 0
                        && id.group().equals(name)) {
                    isParam = true;
                    break;
                }
            }
            if (!isParam) continue;
            int bodyStart = lm.end();
            if (usePos < bodyStart) continue;
            int baseD = depthAt(t, lm.start());
            int d = baseD;
            int bodyEnd = t.length();
            for (int i = bodyStart; i < t.length(); i++) {
                char c = t.charAt(i);
                if (c == '(' || c == '[' || c == '{') d++;
                else if (c == ')' || c == ']' || c == '}') {
                    d--;
                    if (d < baseD) { bodyEnd = i; break; }
                } else if (d == baseD && (c == ',' || c == ';')) {
                    // No newline stop: a lambda body inside
                    // brackets continues on the next line, and a
                    // bare newline ends the statement anyway.
                    bodyEnd = i;
                    break;
                }
            }
            if (usePos < bodyEnd) return true;
        }
        // Comprehension clauses.
        // First pass: clause list [forPos, inAt, iterEnd, openPos]
        // plus whether the clause binds name.
        List<int[]> clauses = new ArrayList<>();
        List<Boolean> clauseBinds = new ArrayList<>();
        Matcher cf = FOR_WORD.matcher(t);
        while (cf.find()) {
            if (depthAt(t, cf.start()) == 0) continue;
            int inAt = topLevelWord(t, "in", cf.end());
            if (inAt < 0) continue;
            int baseD = depthAt(t, cf.start());
            int d = baseD;
            int iterEnd = t.length();
            for (int i = inAt + 2; i < t.length(); i++) {
                char c = t.charAt(i);
                if (c == '(' || c == '[' || c == '{') d++;
                else if (c == ')' || c == ']' || c == '}') {
                    d--;
                    if (d < baseD) { iterEnd = i; break; }
                } else if (d == baseD
                        && (wordAt(t, i, "if")
                            || wordAt(t, i, "for"))) {
                    iterEnd = i;
                    break;
                }
            }
            // Enclosing bracket of this for clause.
            int openPos = -1;
            java.util.ArrayDeque<Integer> stack =
                    new java.util.ArrayDeque<>();
            for (int i = 0; i < cf.start(); i++) {
                char c = t.charAt(i);
                if (c == '(' || c == '[' || c == '{') stack.push(i);
                else if (c == ')' || c == ']' || c == '}') {
                    if (!stack.isEmpty()) stack.pop();
                }
            }
            if (!stack.isEmpty()) openPos = stack.peek();
            List<Bind> targets = new ArrayList<>();
            addTargetBinds(targets, t.substring(cf.end(), inAt),
                    cf.end(), "comp");
            boolean bindsName = false;
            for (Bind b : targets) {
                if (b.name.equals(name)) bindsName = true;
            }
            clauses.add(new int[]{cf.start(), inAt, iterEnd, openPos});
            clauseBinds.add(bindsName);
        }
        for (int ci = 0; ci < clauses.size(); ci++) {
            if (!clauseBinds.get(ci)) continue;
            int[] cl = clauses.get(ci);
            int openPos = cl[3];
            int compEnd = openPos >= 0
                    ? openPos + 1 + bracketBody(t, openPos).length()
                    : t.length();
            if (usePos <= openPos || usePos >= compEnd) continue;
            // Element expression: before the first for clause of
            // this comprehension.
            int firstFor = Integer.MAX_VALUE;
            for (int[] other : clauses) {
                if (other[3] == openPos) {
                    firstFor = Math.min(firstFor, other[0]);
                }
            }
            if (usePos < firstFor) return true;
            // After this clause starts, covered except inside its
            // own iterable ([x for x in x] needs an outer x;
            // [y for a in xs for y in y] likewise).
            if (usePos >= cl[0]
                    && !(usePos > cl[1] && usePos < cl[2])) {
                return true;
            }
        }
        return false;
    }

    private static boolean inLambdaBody(String t, int usePos) {
        Matcher lm = LAMBDA_PAT.matcher(t);
        while (lm.find()) {
            if (usePos < lm.end()) continue;
            int baseD = depthAt(t, lm.start());
            int d = baseD;
            int bodyEnd = t.length();
            for (int i = lm.end(); i < t.length(); i++) {
                char c = t.charAt(i);
                if (c == '(' || c == '[' || c == '{') d++;
                else if (c == ')' || c == ']' || c == '}') {
                    d--;
                    if (d < baseD) { bodyEnd = i; break; }
                } else if (d == baseD && (c == ',' || c == ';')) {
                    bodyEnd = i;
                    break;
                }
            }
            if (usePos < bodyEnd) return true;
        }
        return false;
    }

    private static void checkUndefinedNames(Ctx ctx) {
        if (ctx.starImport || ctx.dynamicNames) return;
        // Assign scopes + precollect allBound per scope.
        Scope module = new Scope("module", -1, null);
        List<Scope> stack = new ArrayList<>();
        stack.add(module);
        for (Stmt st : ctx.stmts) {
            while (stack.size() > 1
                    && stack.get(stack.size() - 1).indent >= st.indent) {
                stack.remove(stack.size() - 1);
            }
            Scope cur = stack.get(stack.size() - 1);
            st.scopeRef = cur;
            st.childScopeRef = null;
            boolean isDef = st.headWord.equals("def")
                    || st.headWord.equals("async def");
            boolean isClass = st.headWord.equals("class");
            if (isDef || isClass) {
                Scope child = new Scope(isDef ? "function" : "class",
                        st.indent, cur);
                st.childScopeRef = child;
                if (isDef) {
                    for (Bind b : paramBinds(st)) {
                        child.allBound.add(b.name);
                        child.boundNow.add(b.name);
                    }
                }
                if (st.expectsBlock) stack.add(child);
            }
        }
        // global/nonlocal declarations first, so binds of a
        // declared-global name land in the module's allBound
        // (def __getattr__: global Thing; from x import Thing;
        // return Thing).
        for (Stmt st : ctx.stmts) {
            Scope cur = st.scopeRef;
            if (st.trimmed.startsWith("global ")) {
                for (Bind b : stmtBindings(st)) cur.globals.add(b.name);
            } else if (st.trimmed.startsWith("nonlocal ")) {
                for (Bind b : stmtBindings(st)) cur.nonlocals.add(b.name);
            }
        }
        for (Stmt st : ctx.stmts) {
            Scope cur = st.scopeRef;
            if (st.trimmed.startsWith("global ")
                    || st.trimmed.startsWith("nonlocal ")) continue;
            for (Bind b : stmtBindings(st)) {
                if (b.kind.equals("inline") || b.kind.equals("comp")
                        || b.kind.equals("decl")) continue;
                if (cur.kind.equals("function")
                        && cur.globals.contains(b.name)) {
                    module.allBound.add(b.name);
                } else {
                    cur.allBound.add(b.name);
                }
            }
        }
        // Sequential pass.
        stack.clear();
        stack.add(module);
        int count = 0;
        List<Object[]> pendingDeletes = new ArrayList<>();
        for (Stmt st : ctx.stmts) {
            while (stack.size() > 1
                    && stack.get(stack.size() - 1).indent >= st.indent) {
                stack.remove(stack.size() - 1);
            }
            Scope cur = st.scopeRef;
            // except-as names die at the end of the except block.
            for (int i = pendingDeletes.size() - 1; i >= 0; i--) {
                Object[] pd = pendingDeletes.get(i);
                if (st.indent <= (Integer) pd[1]
                        && !st.headWord.equals("except")) {
                    ((Scope) pd[2]).boundNow.remove((String) pd[0]);
                    pendingDeletes.remove(i);
                }
            }
            List<Bind> binds = stmtBindings(st);
            Set<String> inline = new HashSet<>();
            // Bind spans as packed longs (289 hot-path): the
            // old HashSet<String> built a "start:end" string
            // for every bind and again for every identifier
            // scanned. Sorted long[] + binary search allocates
            // one array per statement and nothing per ident.
            List<Bind> paramBindList = paramBinds(st);
            long[] bindSpans = new long[binds.size()
                    + paramBindList.size()];
            int bindSpanCount = 0;
            int colonAt = topLevelColon(st.text);
            for (Bind b : binds) {
                if (b.kind.equals("inline") || b.kind.equals("comp")
                        || b.kind.equals("walrus")
                        || b.kind.equals("generic")) inline.add(b.name);
                if (!b.kind.equals("aug") && !b.kind.equals("del")) {
                    bindSpans[bindSpanCount++] =
                            ((long) b.start << 32) | (b.end & 0xffffffffL);
                }
            }
            // Param binding spans in def header are not uses;
            // defaults/annotations after them still are.
            for (Bind b : paramBindList) {
                bindSpans[bindSpanCount++] =
                        ((long) b.start << 32) | (b.end & 0xffffffffL);
            }
            java.util.Arrays.sort(bindSpans, 0, bindSpanCount);
            // Inline set for identifiers after the top-level
            // colon, built once per statement (289 hot-path):
            // it used to be copied + refilled (incl. a fresh
            // paramBinds scan) for every such identifier.
            Set<String> colonInline = null;
            // Semicolon simple statements on one line
            // (x = 1; print(x)): binds from a segment that
            // ended before a top-level ';' are already in
            // effect for uses after that ';', even though
            // the whole line is one Stmt and its binds are
            // only applied after the use scan. Without this
            // every same-line define-then-use was reported
            // undefined. Ordered add/remove so
            // x = 1; del x; print(x) still errors.
            java.util.List<Integer> semis = null;
            java.util.Map<Integer, Set<String>> semiInline = null;
            java.util.Map<Integer, Set<String>> semiRemoved = null;
            {
                int d = 0;
                for (int i = 0; i < st.text.length(); i++) {
                    char c = st.text.charAt(i);
                    if (c == '(' || c == '[' || c == '{') d++;
                    else if (c == ')' || c == ']' || c == '}') d--;
                    else if (c == ';' && d == 0) {
                        if (semis == null) semis = new ArrayList<>();
                        semis.add(i);
                    }
                }
            }
            boolean headerStmt = st.childScopeRef != null;
            boolean skipStmt = st.trimmed.startsWith("import ")
                    || st.trimmed.startsWith("from ")
                    || st.trimmed.startsWith("global ")
                    || st.trimmed.startsWith("nonlocal ");
            if (!skipStmt && count < 50) {
                String t = st.text;
                Matcher m = identPatternFor(t).matcher(t);
                Set<String> reportedHere = new HashSet<>();
                // Incremental bracket depth (289 hot-path):
                // matches ascend, so one cursor replaces a
                // depthAt() rescan from 0 per identifier
                // (O(idents x stmt length) on long statements).
                int depthCursor = 0;
                int depthValue = 0;
                while (m.find() && count < 50) {
                    String name = m.group();
                    if (KEYWORDS.contains(name) || BUILTINS.contains(name)) continue;
                    if (java.util.Arrays.binarySearch(bindSpans, 0,
                            bindSpanCount,
                            ((long) m.start() << 32)
                                    | (m.end() & 0xffffffffL)) >= 0) {
                        continue;
                    }
                    while (depthCursor < m.start()) {
                        char dc = t.charAt(depthCursor++);
                        if (dc == '(' || dc == '[' || dc == '{') {
                            depthValue++;
                        } else if (dc == ')' || dc == ']'
                                || dc == '}') {
                            depthValue--;
                        }
                    }
                    int depthHere = depthValue;
                    if (m.start() > 0
                            && Character.isDigit(t.charAt(m.start() - 1))) continue;
                    if (precededByDot(t, m.start())) continue;
                    int k = m.end();
                    while (k < t.length() && t.charAt(k) == ' ') k++;
                    if (k < t.length() && t.charAt(k) == '='
                            && (k + 1 >= t.length() || t.charAt(k + 1) != '=')
                            && depthHere > 0) continue;
                    // Annotation-only target x: int is a declaration.
                    // Prefix-blank test scanned in place: the old
                    // substring(0, start).trim() copied the whole
                    // statement prefix per colon identifier.
                    if (k < t.length() && t.charAt(k) == ':'
                            && depthHere == 0
                            && !st.header
                            && (isBlankPrefix(t, m.start())
                                || annTargetPrefix(t, m.start()))) continue;
                    Set<String> effInline = inline;
                    if (colonAt >= 0 && m.start() > colonAt) {
                        if (colonInline == null) {
                            colonInline = new HashSet<>(inline);
                            for (Bind b : binds) {
                                if (b.kind.equals("for")
                                        || b.kind.equals("withas")) {
                                    colonInline.add(b.name);
                                }
                            }
                            for (Bind b : paramBindList) {
                                colonInline.add(b.name);
                            }
                        }
                        effInline = colonInline;
                    }
                    // Inline binds (comp targets, lambda params)
                    // only cover uses inside their own region:
                    // [[y for y in range(x)] for x in xs] -- x in
                    // the inner iterable is the OUTER target and
                    // is covered; [x for x in xs] + x in the same
                    // statement is not. Walrus/generic cover all.
                    if (inline.contains(name)
                            && !inlineCovered(t, binds, name, m.start())) {
                        effInline = new HashSet<>(effInline);
                        effInline.remove(name);
                    }
                    if (semis != null) {
                        int semi = -1;
                        for (int sp : semis) {
                            if (sp < m.start()) semi = sp;
                            else break;
                        }
                        if (semi >= 0) {
                            if (semiInline == null) {
                                semiInline = new java.util.HashMap<>();
                            }
                            Set<String> bound = semiInline.get(semi);
                            if (bound == null) {
                                bound = new HashSet<>();
                                Set<String> removed = new HashSet<>();
                                // Source order, not collection
                                // order (del is collected before
                                // assignment binds).
                                List<Bind> ob = new ArrayList<>(binds);
                                ob.sort((p, q) -> Integer.compare(
                                        p.start, q.start));
                                for (Bind b : ob) {
                                    if (b.end > semi) continue;
                                    if (b.kind.equals("del")) {
                                        bound.remove(b.name);
                                        removed.add(b.name);
                                    } else if (!b.kind.equals("inline")
                                            && !b.kind.equals("comp")
                                            && !b.kind.equals("decl")) {
                                        bound.add(b.name);
                                        removed.remove(b.name);
                                    }
                                }
                                semiInline.put(semi, bound);
                                if (semiRemoved == null) {
                                    semiRemoved = new java.util.HashMap<>();
                                }
                                semiRemoved.put(semi, removed);
                            }
                            if (!bound.isEmpty()) {
                                effInline = new HashSet<>(effInline);
                                effInline.addAll(bound);
                            }
                            // del in an earlier segment kills a
                            // name bound before this line too:
                            // x = 1 (prev line) then
                            // del x; print(x) must still error.
                            Set<String> removed = semiRemoved == null
                                    ? null : semiRemoved.get(semi);
                            if (removed != null
                                    && removed.contains(name)
                                    && !bound.contains(name)) {
                                effInline = new HashSet<>(effInline);
                                effInline.remove(name);
                                // fall through to report below by
                                // bypassing resolves()
                                int line0 = st.startLine;
                                int col0 = m.start();
                                int upto = Math.min(m.start(), t.length());
                                for (int i = 0; i < upto; i++) {
                                    if (t.charAt(i) == '\n') {
                                        line0++;
                                        col0 = m.start() - i - 1;
                                    }
                                }
                                String key = line0 + ":" + name;
                                if (!reportedHere.add(key)) continue;
                                count++;
                                String similar = similarName(ctx, name);
                                ctx.add(line0 + 1, col0 + 1,
                                        col0 + name.length() + 1,
                                        ERROR, "undefined-name",
                                        "未定义的名称：" + name,
                                        similar != null
                                                ? "是不是想写 " + similar + "？检查拼写"
                                                : "检查拼写，或先定义 / 导入 " + name);
                                continue;
                            }
                        }
                    }
                    // with a as view, view.cast() as bv: -- an
                    // earlier with-as target is visible in later
                    // items of the same with statement.
                    for (Bind b : binds) {
                        if (b.kind.equals("withas")
                                && b.name.equals(name)
                                && b.end < m.start()) {
                            effInline = new HashSet<>(effInline);
                            effInline.add(name);
                            break;
                        }
                    }
                    if (resolves(cur, name, effInline, headerStmt)) continue;
                    // Deferred bodies see module names bound
                    // anywhere in the file: one-line def body
                    // (def f(): return later()) and lambda body
                    // (f = lambda: later()). Defaults and class
                    // bodies execute immediately, so they do not.
                    boolean deferred = (headerStmt && !st.expectsBlock
                            && (st.headWord.equals("def")
                                || st.headWord.equals("async def"))
                            && colonAt >= 0 && m.start() > colonAt)
                            || inLambdaBody(t, m.start());
                    if (deferred && module.allBound.contains(name)
                            && !module.deletedNow.contains(name)) {
                        continue;
                    }
                    int line0 = st.startLine;
                    int col0 = m.start();
                    // Map stmt offset to line/col.
                    int upto = Math.min(m.start(), t.length());
                    for (int i = 0; i < upto; i++) {
                        if (t.charAt(i) == '\n') {
                            line0++;
                            col0 = m.start() - i - 1;
                        }
                    }
                    String key = line0 + ":" + name;
                    if (!reportedHere.add(key)) continue;
                    count++;
                    String similar = similarName(ctx, name);
                    ctx.add(line0 + 1, col0 + 1, col0 + name.length() + 1,
                            ERROR, "undefined-name",
                            "未定义的名称：" + name,
                            similar != null
                                    ? "是不是想写 " + similar + "？检查拼写"
                                    : "检查拼写，或先定义 / 导入 " + name);
                }
            }
            // Apply bindings after checking uses in this statement,
            // in source order: binds are collected by kind, so
            // x = 1; del x would otherwise apply del first and
            // leave x bound for the next line.
            List<Bind> orderedBinds = new ArrayList<>(binds);
            orderedBinds.sort((p, q) -> Integer.compare(p.start, q.start));
            for (Bind b : orderedBinds) {
                if (b.kind.equals("inline") || b.kind.equals("comp")
                        || b.kind.equals("decl")) continue;
                if (b.kind.equals("del")) {
                    cur.boundNow.remove(b.name);
                    cur.deletedNow.add(b.name);
                    continue;
                }
                Scope target = cur;
                if (cur.kind.equals("function")
                        && cur.globals.contains(b.name)) {
                    target = cur.module();
                } else if (cur.kind.equals("function")
                        && cur.nonlocals.contains(b.name)) {
                    for (Scope s = cur.parent; s != null; s = s.parent) {
                        if (s.kind.equals("function")) { target = s; break; }
                    }
                }
                target.boundNow.add(b.name);
                target.deletedNow.remove(b.name);
                // Only the except-as name dies with the block; a
                // plain assignment in a one-line except suite
                // (except E: x = 2) lives on like any assignment.
                if (st.headWord.equals("except")
                        && b.kind.equals("withas")) {
                    pendingDeletes.add(new Object[]{b.name, st.indent, target});
                }
            }
            Scope child = st.childScopeRef;
            if (child != null && st.expectsBlock) stack.add(child);
        }
    }


    private static String similarName(Ctx ctx, String name) {
        String best = null;
        int bestDist = 3;
        Set<String> pool = new HashSet<>(ctx.defined);
        pool.addAll(BUILTINS);
        for (String cand : pool) {
            if (Math.abs(cand.length() - name.length()) > 2) continue;
            int d = editDistance(name, cand);
            if (name.length() <= 2 && (cand.length() < 3 || d > 1)) continue;
            if (d < bestDist) {
                bestDist = d;
                best = cand;
            }
        }
        return bestDist <= 2 ? best : null;
    }

    private static int editDistance(String a, String b) {
        int[] prev = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) prev[j] = j;
        for (int i = 1; i <= a.length(); i++) {
            int[] cur = new int[b.length() + 1];
            cur[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                cur[j] = Math.min(Math.min(cur[j - 1] + 1, prev[j] + 1),
                        prev[j - 1] + cost);
            }
            prev = cur;
        }
        return prev[b.length()];
    }

    // ---------------- navigation: definition / assignment / name ----------------

    // Java \b/\w are ASCII-only by default, so \b(中文名)\b never
    // matches; use Unicode identifier boundaries instead.
    private static final String IDENT_CHARS =
            "\\p{L}\\p{Mn}\\p{Mc}\\p{Nd}\\p{Pc}_";
    private static final String IDENT_START =
            "(?<![" + IDENT_CHARS + "])";
    private static final String IDENT_END =
            "(?![" + IDENT_CHARS + "])";

    /** Definition position (def/class first, then import, then assignment). */
    public static Pos findDefinitionPos(String source, String name) {
        if (source == null || name == null || name.isEmpty()) return null;
        String q = Pattern.quote(name);
        Pattern[] pats = {
                Pattern.compile("^\\s*(?:async\\s+)?def\\s+(" + q + ")" + IDENT_END),
                Pattern.compile("^\\s*class\\s+(" + q + ")" + IDENT_END),
                Pattern.compile("^\\s*(?:from\\s+[" + IDENT_CHARS + ".]+\\s+)?import\\s+.*"
                        + IDENT_START + "(" + q + ")" + IDENT_END),
                Pattern.compile("^\\s*(" + q + ")\\s*(?::[^=]+)?=(?!=)"),
                Pattern.compile("^\\s*for\\s+.*" + IDENT_START + "(" + q + ")"
                        + IDENT_END + ".*\\bin\\b"),
        };
        return searchPos(source, pats, name,
                new String[]{"def", "class", "import", "=", "for"});
    }

    /** Assignment position (赋值): where the name gets its value. */
    public static Pos findAssignmentPos(String source, String name) {
        if (source == null || name == null || name.isEmpty()) return null;
        String q = Pattern.quote(name);
        Pattern[] pats = {
                Pattern.compile("^\\s*(" + q + ")\\s*(?::[^=]+)?=(?!=)"),
                Pattern.compile("^\\s*(" + q + ")\\s*[+\\-*/%&|^]?=(?!=)"),
                Pattern.compile("^\\s*for\\s+.*" + IDENT_START + "(" + q + ")"
                        + IDENT_END + ".*\\bin\\b"),
                Pattern.compile("\\bas\\s+(" + q + ")" + IDENT_END),
                Pattern.compile(IDENT_START + "(" + q + ")" + IDENT_END + "\\s*:="),
                Pattern.compile("^\\s*(?:async\\s+)?def\\s+" + IDENT_SRC
                        + "\\s*\\([^)]*" + IDENT_START + "(" + q + ")" + IDENT_END),
                Pattern.compile("^\\s*(?:from\\s+[" + IDENT_CHARS + ".]+\\s+)?import\\s+.*"
                        + IDENT_START + "(" + q + ")" + IDENT_END),
        };
        return searchPos(source, pats, name, new String[]{
                "=", "=", "for", "as", ":=", "def", "import"});
    }

    /** vc359: the function window runs these searches on the
     *  UI thread; on a 20k-line / 400k-char file the old form
     *  (every pattern x every line, Unicode lookarounds,
     *  several calls per open) ANR'd for 25s on the emulator.
     *  One pass over the lines, each pattern gated by a cheap
     *  literal the line must contain (the name itself plus
     *  the pattern's keyword), pattern priority preserved by
     *  keeping the first hit per pattern and returning the
     *  lowest-index pattern that hit. Same result. */
    private static Pos searchPos(String source, Pattern[] pats,
                                 String name, String[] gates) {
        String[] lines = source.split("\n", -1);
        Pos[] hits = new Pos[pats.length];
        int remaining = pats.length;
        for (int i = 0; i < lines.length && remaining > 0; i++) {
            String line = lines[i];
            if (!line.contains(name)) continue;
            for (int p = 0; p < pats.length; p++) {
                if (hits[p] != null) continue;
                if (gates[p] != null && !line.contains(gates[p])) {
                    continue;
                }
                Matcher m = pats[p].matcher(line);
                if (m.find()) {
                    hits[p] = new Pos(i + 1, m.start(1) + 1);
                    remaining--;
                    if (p == 0) return hits[0];
                }
            }
        }
        for (Pos hit : hits) if (hit != null) return hit;
        return null;
    }

    /** Find definition line (def/class/assignment/import) for a name, or -1. */
    public static int findDefinition(String source, String name) {
        Pos p = findDefinitionPos(source, name);
        return p == null ? -1 : p.line;
    }

    /** What kind of name this is, for the 获取名称 menu. */
    public static String nameKind(String source, String name) {
        if (name == null || name.isEmpty()) return "";
        if (KEYWORDS.contains(name)) return "关键字";
        if (source != null) {
            String q = Pattern.quote(name);
            // vc359: literal gates first -- three multiline
            // regexes over a 400k-char file were the bulk of
            // the function-window ANR when none could match.
            if (source.contains("def")
                    && Pattern.compile("(?m)^\\s*(?:async\\s+)?def\\s+" + q + IDENT_END)
                    .matcher(source).find()) return "函数";
            if (source.contains("class")
                    && Pattern.compile("(?m)^\\s*class\\s+" + q + IDENT_END)
                    .matcher(source).find()) return "类";
            if (source.contains("import")
                    && Pattern.compile("(?m)^\\s*(?:from\\s+[\\w.]+\\s+)?import\\s+.*\\b"
                    + q + "\\b").matcher(source).find()) return "导入的名称";
            Pos assign = findAssignmentPos(source, name);
            if (assign != null) return "变量（第 " + assign.line + " 行赋值）";
        }
        if (BUILTINS.contains(name)) return "内置名称";
        return "未定义（检查拼写或先导入）";
    }

    /** Blank out strings/comments so keyword checks don't false-positive. */
    static String stripCommentAndStrings(String raw) {
        Ctx ctx = new Ctx();
        ctx.source = raw == null ? "" : raw;
        ctx.rawLines = ctx.source.split("\n", -1);
        ctx.stringCont = new boolean[ctx.rawLines.length];
        ctx.lineStarts = new int[ctx.rawLines.length];
        int pos = 0;
        for (int i = 0; i < ctx.rawLines.length; i++) {
            ctx.lineStarts[i] = pos;
            pos += ctx.rawLines[i].length() + 1;
        }
        return mask(ctx);
    }

    // ---------------- PyCharm-style occurrence highlight ----------------
    // Clicking a variable lights up only the references that resolve
    // to the same binding: same scope, closures included, shadowed
    // locals / comprehension targets / class attributes excluded.
    // Definitions (write access) are flagged separately from uses so
    // the editor can colour them differently, like PyCharm. Strings
    // and comments are masked before tokenising, so a click inside a
    // literal, on a keyword, on an attribute, on a keyword-argument
    // name or on whitespace never triggers anything.

    public static final class Occurrence {
        public final int start;
        public final int end;
        public final boolean definition;

        Occurrence(int start, int end, boolean definition) {
            this.start = start;
            this.end = end;
            this.definition = definition;
        }
    }

    private static final class OccScope {
        final int id;
        final String kind; // module/function/class/comp/lambda
        OccScope parent;
        int indent;
        int headerLine;
        int endLine;
        int startOff;
        int endOff;

        OccScope(int id, String kind) {
            this.id = id;
            this.kind = kind;
        }
    }

    public static List<Occurrence> findOccurrences(String source,
                                                   int cursor) {
        List<Occurrence> none = new ArrayList<>();
        if (source == null || source.isEmpty() || cursor < 0
                || cursor > source.length() || source.length() > 400_000) {
            return none;
        }
        try {
            return findOccurrencesInner(source, cursor);
        } catch (Throwable t) {
            return none; // highlight must never break the editor
        }
    }

    private static List<Occurrence> findOccurrencesInner(String source,
                                                         int cursor) {
        Ctx ctx = new Ctx();
        ctx.source = source;
        ctx.rawLines = source.split("\n", -1);
        ctx.stringCont = new boolean[ctx.rawLines.length];
        ctx.lineStarts = new int[ctx.rawLines.length];
        int pos = 0;
        for (int i = 0; i < ctx.rawLines.length; i++) {
            ctx.lineStarts[i] = pos;
            pos += ctx.rawLines[i].length() + 1;
        }
        String masked = mask(ctx);
        String[] maskedLines = masked.split("\n", -1);
        List<Tok> toks = tokenize(ctx, masked);

        // Target token: cursor strictly inside a plain identifier
        // (single-char names may sit on either edge). A click on
        // whitespace next to a word lands on its boundary and must
        // not trigger; keywords are not plain names.
        int targetIdx = -1;
        for (int i = 0; i < toks.size(); i++) {
            Tok t = toks.get(i);
            if (!t.plainName()) continue;
            int s = t.off;
            int e = t.off + t.text.length();
            boolean inside = cursor > s && cursor < e;
            boolean single = t.text.length() == 1
                    && (cursor == s || cursor == e);
            if (inside || single) { targetIdx = i; break; }
        }
        if (targetIdx < 0) return new ArrayList<>();
        String name = toks.get(targetIdx).text;

        // ---- scopes: module + def/class blocks by indentation ----
        OccScope module = new OccScope(0, "module");
        module.endLine = ctx.rawLines.length;
        module.endOff = source.length();
        List<OccScope> scopes = new ArrayList<>();
        scopes.add(module);
        int nextId = 1;
        // header token index -> scope, for param handling
        Map<Integer, OccScope> headerScope = new HashMap<>();
        for (int ln = 0; ln < maskedLines.length; ln++) {
            String line = maskedLines[ln];
            int indent = 0;
            while (indent < line.length()
                    && (line.charAt(indent) == ' '
                            || line.charAt(indent) == '\t')) {
                indent += line.charAt(indent) == '\t' ? 4 : 1;
            }
            // trim() copied every line here (299); the tests
            // below only need the first non-trim char offset
            // (trim strips chars <= ' ').
            int trFrom = 0;
            while (trFrom < line.length()
                    && line.charAt(trFrom) <= ' ') trFrom++;
            String kind = null;
            if (line.startsWith("def ", trFrom)
                    || line.startsWith("def\t", trFrom)
                    || line.startsWith("async def ", trFrom)
                    || line.startsWith("async def\t", trFrom)) {
                kind = "function";
            } else if (line.startsWith("class ", trFrom)
                    || line.startsWith("class\t", trFrom)) {
                kind = "class";
            }
            if (kind == null) continue;
            OccScope sc = new OccScope(nextId++, kind);
            sc.indent = indent;
            sc.headerLine = ln + 1;
            sc.endLine = ctx.rawLines.length;
            for (int j = ln + 1; j < maskedLines.length; j++) {
                String l2 = maskedLines[j];
                if (isBlankLine(l2)) continue;
                int ind2 = 0;
                while (ind2 < l2.length()
                        && (l2.charAt(ind2) == ' '
                                || l2.charAt(ind2) == '\t')) {
                    ind2 += l2.charAt(ind2) == '\t' ? 4 : 1;
                }
                if (ind2 <= indent) { sc.endLine = j; break; }
            }
            sc.startOff = ctx.lineStarts[ln];
            sc.endOff = sc.endLine < ctx.rawLines.length
                    ? ctx.lineStarts[sc.endLine] : source.length();
            scopes.add(sc);
        }
        // Parent = innermost block with smaller indent containing it.
        for (OccScope sc : scopes) {
            if (sc == module) continue;
            OccScope best = module;
            for (OccScope o : scopes) {
                if (o == sc || o == module) continue;
                if (o.indent < sc.indent
                        && o.headerLine < sc.headerLine
                        && sc.headerLine <= o.endLine
                        && o.indent >= best.indent) {
                    best = o;
                }
            }
            sc.parent = best;
        }
        // Token scope assignment, outer blocks first.
        OccScope[] tokScope = new OccScope[toks.size()];
        Arrays.fill(tokScope, module);
        List<OccScope> blocks = new ArrayList<>(scopes);
        blocks.remove(module);
        blocks.sort((a, b) -> Integer.compare(a.indent, b.indent));
        Set<Integer> paramToks = new HashSet<>();
        for (OccScope sc : blocks) {
            // Header colon at depth 0 ends the header; body follows.
            int colonIdx = -1;
            int headerTok = -1;
            for (int i = 0; i < toks.size(); i++) {
                Tok t = toks.get(i);
                if (t.line < sc.headerLine) continue;
                if (t.line > sc.headerLine && colonIdx >= 0) break;
                if (headerTok < 0 && t.line == sc.headerLine
                        && (t.is("def") || t.is("class"))) {
                    headerTok = i;
                    headerScope.put(i, sc);
                }
                if (t.is(":") && t.depth == 0 && headerTok >= 0) {
                    colonIdx = i;
                    break;
                }
                if (t.nl() && headerTok >= 0) break;
            }
            int bodyFrom = colonIdx >= 0 ? colonIdx + 1 : toks.size();
            for (int i = bodyFrom; i < toks.size(); i++) {
                Tok t = toks.get(i);
                if (t.off >= sc.endOff) break;
                if (t.line > sc.headerLine || colonIdx >= 0) {
                    tokScope[i] = sc;
                }
            }
            // Parameters belong to the new scope (definitions);
            // defaults and annotations stay in the enclosing scope.
            if (sc.kind.equals("function") && headerTok >= 0) {
                int open = -1;
                for (int i = headerTok + 1; i < toks.size(); i++) {
                    if (toks.get(i).is("(")) { open = i; break; }
                    if (toks.get(i).nl()) break;
                }
                if (open >= 0) {
                    int d = toks.get(open).depth;
                    boolean expectParam = true;
                    boolean inDefault = false;
                    for (int i = open + 1; i < toks.size(); i++) {
                        Tok t = toks.get(i);
                        if (t.is(")") && t.depth == d) break;
                        if (t.depth == d + 1 && t.is(",")) {
                            expectParam = true;
                            inDefault = false;
                            continue;
                        }
                        if (t.depth == d + 1 && t.is("=")) {
                            inDefault = true;
                            continue;
                        }
                        if (t.depth == d + 1 && t.is(":")) {
                            inDefault = true; // annotation
                            continue;
                        }
                        if (expectParam && !inDefault && t.plainName()
                                && t.depth == d + 1) {
                            tokScope[i] = sc;
                            paramToks.add(i);
                            expectParam = false;
                        }
                    }
                }
            }
        }
        // ---- comprehension / lambda scopes ----
        List<OccScope> inner = new ArrayList<>();
        for (int i = 0; i < toks.size(); i++) {
            Tok t = toks.get(i);
            if (t.is("lambda")) {
                OccScope sc = new OccScope(nextId++, "lambda");
                sc.parent = tokScope[i];
                sc.startOff = t.off;
                int colon = -1;
                boolean expectParam = true;
                boolean inDefault = false;
                for (int j = i + 1; j < toks.size(); j++) {
                    Tok u = toks.get(j);
                    if (u.is(":") && u.depth == t.depth) {
                        colon = j;
                        break;
                    }
                    if (u.nl() || u.is(";")) break;
                    if (u.depth == t.depth && u.is(",")) {
                        expectParam = true;
                        inDefault = false;
                        continue;
                    }
                    if (u.depth == t.depth && u.is("=")) {
                        inDefault = true;
                        continue;
                    }
                    if (expectParam && !inDefault && u.plainName()
                            && u.depth == t.depth) {
                        paramToks.add(j);
                        expectParam = false;
                    }
                }
                if (colon < 0) continue;
                int end = toks.size();
                for (int j = colon + 1; j < toks.size(); j++) {
                    Tok u = toks.get(j);
                    if (u.depth < t.depth || u.nl()
                            || (u.depth == t.depth
                                    && (u.is(",") || u.is(";")))) {
                        end = j;
                        break;
                    }
                }
                sc.endOff = end < toks.size()
                        ? toks.get(end).off : source.length();
                for (int j = i + 1; j < end; j++) {
                    if (paramToks.contains(j) || j > colon) {
                        tokScope[j] = sc;
                    }
                }
                inner.add(sc);
            }
        }
        for (int i = 0; i < toks.size(); i++) {
            Tok t = toks.get(i);
            if (!(t.is("[") || t.is("{") || t.is("("))) continue;
            int close = -1;
            for (int j = i + 1; j < toks.size(); j++) {
                if ((toks.get(j).is("]") || toks.get(j).is("}")
                        || toks.get(j).is(")"))
                        && toks.get(j).depth == t.depth) {
                    close = j;
                    break;
                }
            }
            if (close < 0) continue;
            int forIdx = -1;
            for (int j = i + 1; j < close; j++) {
                if (toks.get(j).is("for")
                        && toks.get(j).depth == t.depth + 1) {
                    forIdx = j;
                    break;
                }
            }
            if (forIdx < 0) continue;
            OccScope sc = new OccScope(nextId++, "comp");
            sc.parent = tokScope[i];
            sc.startOff = t.off;
            sc.endOff = toks.get(close).off;
            // First iterable is evaluated in the enclosing scope.
            int iterFrom = -1;
            int iterTo = close;
            for (int j = forIdx + 1; j < close; j++) {
                if (toks.get(j).is("in")
                        && toks.get(j).depth == t.depth + 1) {
                    iterFrom = j + 1;
                    break;
                }
            }
            if (iterFrom > 0) {
                for (int j = iterFrom; j < close; j++) {
                    Tok u = toks.get(j);
                    if ((u.is("for") || u.is("if"))
                            && u.depth == t.depth + 1) {
                        iterTo = j;
                        break;
                    }
                }
            }
            for (int j = i + 1; j < close; j++) {
                if (iterFrom > 0 && j >= iterFrom && j < iterTo) {
                    continue;
                }
                if (tokScope[j].kind.equals("lambda")
                        && tokScope[j].startOff > t.off
                        && tokScope[j].startOff < toks.get(close).off) {
                    continue;
                }
                // Nested comp/lambda already assigned wins if its
                // range is smaller (assigned earlier only for
                // lambda; comps processed left-to-right, outer
                // bracket first, so inner overwrites correctly).
                tokScope[j] = sc;
                if (j > forIdx && iterFrom > 0 && j < iterFrom - 1
                        && toks.get(j).plainName()) {
                    paramToks.add(j); // comprehension target
                }
            }
            inner.add(sc);
        }
        scopes.addAll(inner);

        // ---- classify every same-name token ----
        // kind: 0 use, 1 definition/write, 2 excluded
        int n = toks.size();
        int[] kind = new int[n];
        boolean[] funcDef = new boolean[n];
        Set<Integer> globalScopes = new HashSet<>();
        Set<Integer> nonlocalScopes = new HashSet<>();
        for (int i = 0; i < n; i++) {
            Tok t = toks.get(i);
            if (!t.plainName() || !t.text.equals(name)) {
                kind[i] = 2;
                continue;
            }
            Tok prev = i > 0 ? toks.get(i - 1) : null;
            Tok next = i + 1 < n ? toks.get(i + 1) : null;
            if (prev != null && prev.is(".")) { kind[i] = 2; continue; }
            if (prev != null && (prev.is("def") || prev.is("class"))) {
                kind[i] = 1;
                funcDef[i] = true;
                continue;
            }
            if (paramToks.contains(i)) { kind[i] = 1; continue; }
            // Statement start (logical line / after ';' or suite ':')
            int stmt = i;
            while (stmt > 0) {
                Tok p = toks.get(stmt - 1);
                if (p.nl() || p.is(";")) break;
                stmt--;
            }
            Tok head = toks.get(stmt);
            if (head.is("global") || head.is("nonlocal")) {
                if (head.is("global")) {
                    globalScopes.add(tokScope[i].id);
                } else {
                    nonlocalScopes.add(tokScope[i].id);
                }
                kind[i] = 2;
                continue;
            }
            if (head.is("import") || head.is("from")) {
                // Only the bound alias counts; module path excluded.
                int importAt = -1;
                for (int j = stmt; j < n && !toks.get(j).nl()
                        && !toks.get(j).is(";"); j++) {
                    if (toks.get(j).is("import")) { importAt = j; break; }
                }
                boolean bound = false;
                if (importAt >= 0 && i > importAt) {
                    if (prev != null && prev.is("as")) {
                        bound = true;
                    } else if (next == null || !next.is("as")) {
                        // plain `import a` / `from x import a` binds
                        // a; dotted `import a.b` binds a only.
                        bound = prev != null
                                && (prev.is("import") || prev.is(",")
                                        || prev.is("("));
                    }
                }
                kind[i] = bound ? 1 : 2;
                continue;
            }
            // Match capture patterns: case [x, *rest] / {'k': x} /
            // Point(x=px) bind plain names in the pattern segment
            // (before a top-level guard `if` or the suite colon).
            // Class names (next '('), keyword-pattern names
            // (next '='), dotted value patterns and _ do not bind.
            if (head.is("case") && i > stmt && !name.equals("_")) {
                boolean inPattern = true;
                for (int j = stmt + 1; j < i; j++) {
                    Tok u = toks.get(j);
                    if ((u.is("if") || u.is(":"))
                            && u.depth == head.depth) {
                        inPattern = false;
                        break;
                    }
                }
                if (inPattern) {
                    boolean capture = !(prev != null && prev.is("."))
                            && !(next != null && next.is("("))
                            && !(next != null && next.is("="));
                    kind[i] = capture ? 1 : 2;
                    continue;
                }
            }
            // Keyword-argument name: f(name=...) is not a reference.
            if (next != null && next.is("=") && t.depth > 0
                    && prev != null
                    && (prev.is("(") || prev.is(","))) {
                kind[i] = 2;
                continue;
            }
            if (prev != null && prev.is("as")) { kind[i] = 1; continue; }
            if (next != null && next.is(":=")) { kind[i] = 1; continue; }
            if (prev != null && prev.is("del")) { kind[i] = 1; continue; }
            // for-target segment: for name, other in ...
            boolean forTarget = false;
            for (int j = i - 1; j >= stmt; j--) {
                Tok p = toks.get(j);
                if (p.is("in") && p.depth == t.depth) break;
                if (p.is("for") && p.depth == t.depth) {
                    forTarget = true;
                    break;
                }
                if (p.is("=") || p.is(":") && j == stmt) break;
            }
            if (forTarget) { kind[i] = 1; continue; }
            // Assignment target: name in the segment before a
            // top-level '=' of this statement (tuple targets too),
            // or annotated assignment at statement start.
            boolean assign = false;
            if (next != null && (next.is(".") || next.is("["))) {
                assign = false; // obj.attr / obj[k] = ... reads obj
            } else if (next != null && next.assignOp()) {
                assign = true;
            } else {
                for (int j = i + 1; j < n; j++) {
                    Tok u = toks.get(j);
                    if (u.nl() || u.is(";")) break;
                    if (u.depth < t.depth) break;
                    if (u.is("=") && u.depth == t.depth) {
                        // Segment before '=' must look like targets:
                        // no call '(' before the name at this depth.
                        boolean call = false;
                        for (int k = stmt; k < i; k++) {
                            if (toks.get(k).is("(")
                                    && toks.get(k).depth == t.depth) {
                                call = true;
                            }
                        }
                        boolean subscript = toks.get(stmt).plainName()
                                && stmt + 1 < n
                                && toks.get(stmt + 1).is("[")
                                && i > stmt;
                        assign = !call && !subscript;
                        break;
                    }
                    if (u.is("==") || u.is("!=")) break;
                }
                if (!assign && i == stmt && next != null
                        && next.is(":")) {
                    assign = true; // annotated assignment
                }
            }
            kind[i] = assign ? 1 : 0;
        }
        if (kind[targetIdx] == 2 || funcDef[targetIdx]) {
            return new ArrayList<>();
        }
        // Walrus inside a comprehension binds the containing
        // scope, not the comprehension scope (PEP 572).
        OccScope[] effScope = tokScope.clone();
        for (int i = 0; i + 1 < n; i++) {
            if (kind[i] == 1 && toks.get(i + 1).is(":=")
                    && effScope[i].kind.equals("comp")
                    && effScope[i].parent != null) {
                effScope[i] = effScope[i].parent;
            }
        }
        // Binding scopes that define the name.
        Set<Integer> defScopes = new HashSet<>();
        boolean onlyFuncDef = true;
        for (int i = 0; i < n; i++) {
            if (kind[i] == 1) {
                defScopes.add(effScope[i].id);
                if (!funcDef[i]) onlyFuncDef = false;
            }
        }
        if (defScopes.isEmpty()) {
            // Unresolved / builtin: clicking print/len/undefined
            // must not light the file up.
            return new ArrayList<>();
        }
        if (onlyFuncDef) return new ArrayList<>();

        java.util.function.Function<Integer, Integer> resolve = idx -> {
            OccScope sc = effScope[idx];
            boolean direct = true;
            while (sc != null) {
                if (globalScopes.contains(sc.id)) return 0;
                if (nonlocalScopes.contains(sc.id)
                        && sc.kind.equals("function")) {
                    sc = sc.parent;
                    direct = false;
                    continue;
                }
                boolean classVisible = !sc.kind.equals("class")
                        || direct;
                if (classVisible && defScopes.contains(sc.id)) {
                    return sc.id;
                }
                direct = false;
                sc = sc.parent;
            }
            return -1;
        };
        int targetBinding = resolve.apply(targetIdx);
        if (targetBinding < 0) return new ArrayList<>();
        List<Occurrence> all = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            if (kind[i] == 2 || funcDef[i]) continue;
            if (resolve.apply(i) != targetBinding) continue;
            Tok t = toks.get(i);
            all.add(new Occurrence(t.off, t.off + t.text.length(),
                    kind[i] == 1));
        }
        if (all.size() <= 600) return all;
        // Keep the 600 nearest the clicked occurrence so the
        // clicked spot itself always lights up.
        int center = 0;
        for (int i = 0; i < all.size(); i++) {
            if (all.get(i).start <= cursor) center = i;
        }
        int from = Math.max(0, Math.min(center - 300, all.size() - 600));
        return new ArrayList<>(all.subList(from, from + 600));
    }

}
