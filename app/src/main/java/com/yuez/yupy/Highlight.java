package com.yuez.yupy;

import android.text.Editable;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class Highlight {
    public static final String[] KEYWORDS = {
            "False", "None", "True", "and", "as", "assert", "async", "await", "break",
            "class", "continue", "def", "del", "elif", "else", "except", "finally",
            "for", "from", "global", "if", "import", "in", "is", "lambda", "nonlocal",
            "not", "or", "pass", "raise", "return", "try", "while", "with", "yield"
    };
    public static final String[] BUILTINS = {
            "print", "input", "len", "range", "str", "int", "float", "bool", "list", "dict",
            "set", "tuple", "type", "isinstance", "enumerate", "zip", "map", "filter", "sorted",
            "reversed", "sum", "min", "max", "abs", "round", "open", "repr", "id", "hash",
            "iter", "next", "any", "all", "chr", "ord", "hex", "bin", "format", "super",
            "object", "Exception", "ValueError", "TypeError", "KeyError", "IndexError",
            "self", "cls"
    };
    public static final String[] MODULES = {
            "os", "sys", "re", "json", "math", "random", "time", "datetime", "collections",
            "itertools", "pathlib", "requests", "numpy", "matplotlib", "tqdm", "colorama",
            "threading", "csv", "io", "typing", "functools", "string", "textwrap"
    };
    private static final Set<String> KW = new HashSet<>(Arrays.asList(KEYWORDS));
    private static final Set<String> BI = new HashSet<>(Arrays.asList(BUILTINS));

    // Order matters: comment, string, decorator, number, identifier.
    private static final Pattern TOKEN = Pattern.compile(
            "(#[^\\n]*)"
                    + "|([rRbBuUfF]{0,2}(?:'''[\\s\\S]*?'''|\"\"\"[\\s\\S]*?\"\"\"|'(?:\\\\.|[^'\\\\\\n])*'|\"(?:\\\\.|[^\"\\\\\\n])*\"))"
                    + "|(@[\\p{L}_][\\p{L}\\p{Nd}_]*(?:\\.[\\p{L}_][\\p{L}\\p{Nd}_]*)*)"
                    + "|\\b(0[xX][0-9a-fA-F_]+|0[bB][01_]+|\\d[\\d_]*(?:\\.\\d[\\d_]*)?(?:[eE][+-]?\\d+)?j?)\\b"
                    + "|([\\p{L}_][\\p{L}\\p{Nd}_]*)");

    private Highlight() {}

    public static void apply(Editable text, Ui.EditorTheme theme) {
        applyRange(text, theme, 0, text.length());
    }

    /**
     * Re-highlight only a window around the cursor for large files, so
     * typing stays smooth; small files highlight fully.
     */
    public static void applyAround(Editable text, Ui.EditorTheme theme, int center) {
        int len = text.length();
        if (len <= 12000) {
            applyRange(text, theme, 0, len);
            return;
        }
        int start = Math.max(0, center - 6000);
        int end = Math.min(len, center + 6000);
        while (start > 0 && text.charAt(start - 1) != '\n') start--;
        while (end < len && text.charAt(end - 1) != '\n') end++;
        applyRange(text, theme, start, end);
    }

    /** Highlight a visible window (expanded to line bounds + margin)
     *  so large files colour in as they are scrolled, incrementally. */
    public static void applyWindow(Editable text, Ui.EditorTheme theme,
                                   int from, int to) {
        int len = text.length();
        int start = Math.max(0, Math.min(from, len) - 4000);
        int end = Math.min(len, Math.max(to, 0) + 4000);
        while (start > 0 && text.charAt(start - 1) != '\n') start--;
        while (end < len && text.charAt(end - 1) != '\n') end++;
        applyRange(text, theme, start, end);
    }

    private static void applyRange(Editable text, Ui.EditorTheme theme, int from, int to) {
        ForegroundColorSpan[] old = text.getSpans(from, to, ForegroundColorSpan.class);
        for (ForegroundColorSpan s : old) {
            // Only plain highlight spans: subclasses (undefined-name
            // 爆红 IssueTextSpan) must survive re-highlight/scroll.
            if (s.getClass() == ForegroundColorSpan.class) {
                text.removeSpan(s);
            }
        }
        String s = text.subSequence(from, to).toString();
        Matcher m = TOKEN.matcher(s);
        while (m.find()) {
            int color = -1;
            if (m.group(1) != null) color = theme.comment;
            else if (m.group(2) != null) color = theme.string;
            else if (m.group(3) != null) color = theme.decorator;
            else if (m.group(4) != null) color = theme.number;
            else if (m.group(5) != null) {
                String id = m.group(5);
                if (KW.contains(id)) color = theme.keyword;
                else if (BI.contains(id)) color = theme.builtin;
            }
            if (color != -1) {
                text.setSpan(new ForegroundColorSpan(color), from + m.start(), from + m.end(),
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
        }
    }

    /** Completion candidates for a prefix: keywords, builtins, identifiers in the file. */
    public static List<String> complete(String prefix, String wholeText) {
        List<String> out = new ArrayList<>();
        if (prefix == null || prefix.isEmpty()) return out;
        Set<String> seen = new HashSet<>();
        for (String k : KEYWORDS) if (k.startsWith(prefix) && !k.equals(prefix) && seen.add(k)) out.add(k);
        for (String k : BUILTINS) if (k.startsWith(prefix) && !k.equals(prefix) && seen.add(k)) out.add(k);
        for (String k : MODULES) if (k.startsWith(prefix) && !k.equals(prefix) && seen.add(k)) out.add(k);
        String scan = wholeText == null ? "" : wholeText;
        if (scan.length() > 60000) scan = scan.substring(0, 60000);
        Matcher m = Pattern.compile(
                "[\\p{L}_][\\p{L}\\p{Nd}_]+").matcher(scan);
        while (m.find() && out.size() < 40) {
            String id = m.group();
            if (id.startsWith(prefix) && !id.equals(prefix) && seen.add(id)) out.add(id);
        }
        if (out.size() > 12) out = out.subList(0, 12);
        return out;
    }
}
