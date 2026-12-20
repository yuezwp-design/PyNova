package com.yuez.yupy;

import android.text.Editable;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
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
    // Soft keywords: only keywords in statement position, so a
    // variable named match/case keeps plain colour unless followed
    // by a space or colon (match x: / case 1:).
    private static final Set<String> SOFT = new HashSet<>(
            Arrays.asList("match", "case"));

    // Order matters: comment, string, decorator, number, identifier.
    private static final Pattern TOKEN = Pattern.compile(
            "(#[^\\n]*)"
                    + "|([rRbBuUfF]{0,2}(?:'''[\\s\\S]*?'''|\"\"\"[\\s\\S]*?\"\"\"|'(?:\\\\.|[^'\\\\\\n])*'|\"(?:\\\\.|[^\"\\\\\\n])*\"|'(?:\\\\.|[^'\\\\\\n])*(?=\\n|\\z)|\"(?:\\\\.|[^\"\\\\\\n])*(?=\\n|\\z)))"
                    + "|(@[\\p{L}_][\\p{L}\\p{Nd}_]*(?:\\.[\\p{L}_][\\p{L}\\p{Nd}_]*)*)"
                    + "|(?<![\\w.])(0[xX][0-9a-fA-F_]+|0[bB][01_]+|0[oO][0-7_]+|\\d[\\d_]*(?:\\.[\\d_]*)?(?:[eE][+-]?[\\d_]+)?j?|\\.\\d[\\d_]*(?:[eE][+-]?[\\d_]+)?j?)(?![\\w])"
                    + "|([\\p{L}_][\\p{L}\\p{Nd}_]*)");

    private static final Pattern IDENT = Pattern.compile(
            "[\\p{L}_][\\p{L}\\p{Nd}_]*");

    private static int budgetTick;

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
        // ±4k around the cursor still covers the visible screen
        // plus margin on phone/tablet; colours further out keep
        // their existing spans (they shift with edits) and are
        // refreshed by applyWindow when scrolled into view. The
        // line-bound expansion is capped at 2.5k per side so one
        // huge line cannot balloon the scan (was ±6k + 8k/side,
        // up to ~28k chars of regex + span churn per edit pause).
        int start = Math.max(0, center - 4000);
        int end = Math.min(len, center + 4000);
        int sLim = Math.max(0, start - 2500), eLim = Math.min(len, end + 2500);
        while (start > sLim && text.charAt(start - 1) != '\n') start--;
        while (end < eLim && text.charAt(end - 1) != '\n') end++;
        applyRange(text, theme, start, end);
    }

    /** Highlight a visible window (expanded to line bounds + margin)
     *  so large files colour in as they are scrolled, incrementally. */
    public static void applyWindow(Editable text, Ui.EditorTheme theme,
                                   int from, int to) {
        int len = text.length();
        // ±2k margin past the visible rows (was ±4k, with up to
        // 8k/side of line expansion): spans outside the window
        // persist, so a smaller margin only means the next
        // scroll-settle recolours a little sooner, never flicker.
        int start = Math.max(0, Math.min(from, len) - 2000);
        int end = Math.min(len, Math.max(to, 0) + 2000);
        int sLim = Math.max(0, start - 2500), eLim = Math.min(len, end + 2500);
        while (start > sLim && text.charAt(start - 1) != '\n') start--;
        while (end < eLim && text.charAt(end - 1) != '\n') end++;
        applyRange(text, theme, start, end);
    }

    private static void applyRange(Editable text, Ui.EditorTheme theme, int from, int to) {
        if (from >= to) return;
        // First pass only collects (start, end, color): matching
        // runs on the Editable itself via a Matcher region, so
        // the window is never copied to a String, and no spans
        // are touched while the matcher is reading. Group
        // presence is tested with start(g) instead of group(g),
        // which allocated a substring per token per group.
        int[] hits = new int[192];
        int hitCount = 0;
        Matcher m = TOKEN.matcher(text);
        m.region(from, to);
        try {
        while (m.find()) {
            // 0 = no colour; -1 is opaque white, a legal custom
            // theme colour that used to be skipped as "none".
            int color = 0;
            if (m.start(1) >= 0) color = theme.comment;
            else if (m.start(2) >= 0) color = theme.string;
            else if (m.start(3) >= 0) color = theme.decorator;
            else if (m.start(4) >= 0) color = theme.number;
            else if (m.start(5) >= 0) {
                String id = m.group(5);
                if (KW.contains(id)) color = theme.keyword;
                else if (SOFT.contains(id)) {
                    int after = m.end(5);
                    char nc = after < to ? text.charAt(after) : '\n';
                    if (nc == ' ' || nc == '\t' || nc == ':') {
                        color = theme.keyword;
                    }
                }
                else if (BI.contains(id)) color = theme.builtin;
            }
            if (color == 0) continue;
            if (hitCount * 3 + 3 > hits.length) {
                hits = Arrays.copyOf(hits, hits.length * 2);
            }
            hits[hitCount * 3] = m.start();
            hits[hitCount * 3 + 1] = m.end();
            hits[hitCount * 3 + 2] = color;
            hitCount++;
        }
        } catch (Throwable ignored) { return; }
        // Second pass diffs against the spans already there: a
        // plain highlight span with the same range, colour and
        // flags is kept as-is. Re-highlighting a mostly unchanged
        // window (every edit pause / scroll settle) used to
        // remove and recreate ~every span in it; each remove/set
        // shifts the span arrays, so that was the real cost, not
        // the regex. Only plain highlight spans take part:
        // subclasses (undefined-name 爆红 IssueTextSpan) must
        // survive re-highlight/scroll, exactly as before. Spans
        // left in the map afterwards (token gone, recoloured, or
        // crossing the window edge) are removed, as before.
        ForegroundColorSpan[] old = text.getSpans(from, to, ForegroundColorSpan.class);
        Map<Long, ForegroundColorSpan> reusable =
                new HashMap<>(Math.max(16, old.length * 2));
        for (ForegroundColorSpan s : old) {
            if (s.getClass() != ForegroundColorSpan.class) continue;
            long key = ((long) text.getSpanStart(s) << 32)
                    | (text.getSpanEnd(s) & 0xffffffffL);
            if (reusable.containsKey(key)) {
                // Duplicate span on one range: drop the extra so
                // it cannot linger unreconciled.
                text.removeSpan(s);
            } else {
                reusable.put(key, s);
            }
        }
        for (int i = 0; i < hitCount; i++) {
            int start = hits[i * 3], end = hits[i * 3 + 1];
            int color = hits[i * 3 + 2];
            long key = ((long) start << 32) | (end & 0xffffffffL);
            ForegroundColorSpan existing = reusable.remove(key);
            if (existing != null
                    && existing.getForegroundColor() == color
                    && text.getSpanFlags(existing)
                            == Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) {
                continue;
            }
            if (existing != null) text.removeSpan(existing);
            text.setSpan(new ForegroundColorSpan(color), start, end,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        for (ForegroundColorSpan s : reusable.values()) {
            text.removeSpan(s);
        }
        // Span budget: scrolling a huge file used to accumulate
        // spans forever, making every edit/highlight scan the
        // whole span table. Recycle plain highlight spans far
        // from this window; applyWindow repaints on scroll back.
        // Budget sweep allocates the whole span table; run it
        // every 16th highlight instead of every edit pause.
        if ((++budgetTick & 15) != 0) return;
        ForegroundColorSpan[] all = text.getSpans(0, text.length(),
                ForegroundColorSpan.class);
        if (all.length > 6000) {
            for (ForegroundColorSpan s : all) {
                if (s.getClass() != ForegroundColorSpan.class) continue;
                int ss = text.getSpanStart(s);
                int se = text.getSpanEnd(s);
                if (se < from - 20000 || ss > to + 20000) {
                    text.removeSpan(s);
                }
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
        // Second tier, case-insensitive: Pri -> print, pri -> Print
        // class names. Exact-case matches above always rank first.
        String lower = prefix.toLowerCase(java.util.Locale.ROOT);
        for (String k : KEYWORDS) if (k.toLowerCase(java.util.Locale.ROOT).startsWith(lower) && !k.equals(prefix) && seen.add(k)) out.add(k);
        for (String k : BUILTINS) if (k.toLowerCase(java.util.Locale.ROOT).startsWith(lower) && !k.equals(prefix) && seen.add(k)) out.add(k);
        for (String k : MODULES) if (k.toLowerCase(java.util.Locale.ROOT).startsWith(lower) && !k.equals(prefix) && seen.add(k)) out.add(k);
        String scan = wholeText == null ? "" : wholeText;
        if (scan.length() > 60000) scan = scan.substring(0, 60000);
        Matcher m = IDENT.matcher(scan);
        while (m.find() && out.size() < 40) {
            String id = m.group();
            if ((id.startsWith(prefix)
                    || id.toLowerCase(java.util.Locale.ROOT).startsWith(lower))
                    && !id.equals(prefix) && seen.add(id)) out.add(id);
        }
        if (out.size() > 12) out = out.subList(0, 12);
        return out;
    }
}
