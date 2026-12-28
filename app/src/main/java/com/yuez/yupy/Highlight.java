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

    // Reused scratch (289 hot-path): applyRange runs on every
    // edit pause / scroll settle and allocated a fresh hits
    // array plus a HashMap sized to the window's span count
    // each time. Both callers are UI-thread editor tasks and
    // applyRange never re-enters, so static scratch is safe;
    // the map is cleared before and after use so no span is
    // retained between passes.
    private static int[] hitsScratch = new int[192];
    private static final Map<Long, ForegroundColorSpan> reusableScratch =
            new HashMap<>();

    // Identifier-kind cache (286 hot-path): applyRange runs on
    // every edit pause / scroll settle and used to allocate
    // m.group(5) + hash it for every identifier in the window,
    // most of them repeats (self/print/local names). 16-entry
    // round-robin compared char-by-char against the Editable,
    // so a hit allocates nothing. Kind: 0 plain, 1 keyword,
    // 2 soft keyword, 3 builtin. UI-thread only (both callers
    // are editor highlight tasks), so no synchronisation.
    private static final String[] ID_CACHE = new String[16];
    private static final byte[] ID_CACHE_KIND = new byte[16];
    private static int idCacheNext;

    private static int idKind(Editable text, int start, int end) {
        int len = end - start;
        // Length gate (306 hot-path8): every keyword, soft
        // keyword and builtin is 2..10 chars (isinstance /
        // ValueError are the longest), so a 1-char or >10-char
        // identifier is plain without scanning the 16-entry
        // cache, allocating its String, or evicting a useful
        // cached name (long local names did all three).
        if (len < 2 || len > 10) return 0;
        for (int i = 0; i < ID_CACHE.length; i++) {
            String k = ID_CACHE[i];
            if (k == null || k.length() != len) continue;
            boolean eq = true;
            for (int j = 0; j < len; j++) {
                if (text.charAt(start + j) != k.charAt(j)) {
                    eq = false; break;
                }
            }
            if (eq) return ID_CACHE_KIND[i];
        }
        String id = text.subSequence(start, end).toString();
        int kind = KW.contains(id) ? 1
                : SOFT.contains(id) ? 2
                : BI.contains(id) ? 3 : 0;
        ID_CACHE[idCacheNext] = id;
        ID_CACHE_KIND[idCacheNext] = (byte) kind;
        idCacheNext = (idCacheNext + 1) & 15;
        return kind;
    }

    // Pre-lowercased completion tables (286 hot-path): complete()
    // used to toLowerCase every keyword/builtin/module and every
    // identifier found in up to 60k chars, per completion pause.
    private static final String[] KEYWORDS_LOWER = lowerAll(KEYWORDS);
    private static final String[] BUILTINS_LOWER = lowerAll(BUILTINS);
    private static final String[] MODULES_LOWER = lowerAll(MODULES);

    private static String[] lowerAll(String[] in) {
        String[] out = new String[in.length];
        for (int i = 0; i < in.length; i++)
            out[i] = in[i].toLowerCase(java.util.Locale.ROOT);
        return out;
    }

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
        int[] hits = hitsScratch;
        int hitCount = 0;
        Matcher m = TOKEN.matcher(text);
        m.region(from, to);
        try {
        while (m.find()) {
            // 0 = no colour; -1 is opaque white, a legal custom
            // theme colour that used to be skipped as "none".
            int color = 0;
            // Whole-match bounds once (306 hot-path8): the
            // identifier alternative is the whole match, so
            // group-5 start/end and the later m.start()/end()
            // were four extra Matcher group lookups per token.
            int tokStartH8 = m.start();
            int tokEndH8 = m.end();
            if (m.start(1) >= 0) color = theme.comment;
            else if (m.start(2) >= 0) color = theme.string;
            else if (m.start(3) >= 0) color = theme.decorator;
            else if (m.start(4) >= 0) color = theme.number;
            else if (m.start(5) >= 0) {
                int kind = idKind(text, tokStartH8, tokEndH8);
                if (kind == 1) color = theme.keyword;
                else if (kind == 2) {
                    int after = tokEndH8;
                    char nc = after < to ? text.charAt(after) : '\n';
                    if (nc == ' ' || nc == '\t' || nc == ':') {
                        color = theme.keyword;
                    }
                }
                else if (kind == 3) color = theme.builtin;
            }
            if (color == 0) continue;
            if (hitCount * 3 + 3 > hits.length) {
                hits = Arrays.copyOf(hits, hits.length * 2);
                hitsScratch = hits;
            }
            hits[hitCount * 3] = tokStartH8;
            hits[hitCount * 3 + 1] = tokEndH8;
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
        Map<Long, ForegroundColorSpan> reusable = reusableScratch;
        reusable.clear();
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
        reusable.clear();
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
        return complete(prefix, wholeText, 0,
                wholeText == null ? 0
                        : Math.min(wholeText.length(), 60000));
    }

    /** Region form: scan [from, to) of an already-materialised
     *  snapshot instead of copying a 40k window String out of
     *  the editor per typing pause.
     *
     *  Ranking (batch9): identifiers actually used in the file
     *  first (by frequency), then keywords/builtins, then
     *  module names, then the case-insensitive tier. The old
     *  order put modules (collections/colorama/csv) ahead of
     *  the user's own counter for prefix "c", and suggested
     *  words that only appear inside comments/strings. */
    public static List<String> complete(String prefix,
            String wholeText, int from, int to) {
        List<String> out = new ArrayList<>();
        if (prefix == null || prefix.isEmpty()) return out;
        String lower = prefix.toLowerCase(java.util.Locale.ROOT);
        int plen = prefix.length();
        // File identifiers via TOKEN so comment/string words are
        // never suggested; only prefix-matching identifiers
        // allocate a String.
        java.util.LinkedHashMap<String, Integer> exact =
                new java.util.LinkedHashMap<>();
        java.util.LinkedHashMap<String, Integer> fuzzy =
                new java.util.LinkedHashMap<>();
        String scan = wholeText == null ? "" : wholeText;
        if (!scan.isEmpty()) {
            Matcher m = TOKEN.matcher(scan);
            m.region(Math.max(0, Math.min(from, scan.length())),
                    Math.max(0, Math.min(to, scan.length())));
            while (m.find()) {
                int st, en;
                if (m.start(5) >= 0) {
                    st = m.start(5); en = m.end(5);
                } else if (m.start(3) >= 0) {
                    // Decorator @name / @mod.name: base name is a
                    // real identifier candidate.
                    st = m.start(3) + 1; en = st;
                    while (en < m.end(3)
                            && scan.charAt(en) != '.') en++;
                } else {
                    continue;
                }
                if (en - st <= plen) continue;
                boolean exactHit = scan.regionMatches(st, prefix, 0, plen);
                if (!exactHit
                        && !scan.regionMatches(true, st, lower, 0, plen)) {
                    continue;
                }
                String id = scan.substring(st, en);
                java.util.LinkedHashMap<String, Integer> map =
                        exactHit ? exact : fuzzy;
                Integer n = map.get(id);
                map.put(id, n == null ? 1 : n + 1);
            }
        }
        Set<String> seen = new HashSet<>();
        addByFrequency(out, seen, exact);
        for (String k : KEYWORDS) if (k.startsWith(prefix) && !k.equals(prefix) && seen.add(k)) out.add(k);
        for (String k : BUILTINS) if (k.startsWith(prefix) && !k.equals(prefix) && seen.add(k)) out.add(k);
        for (String k : MODULES) if (k.startsWith(prefix) && !k.equals(prefix) && seen.add(k)) out.add(k);
        if (out.size() >= 12) return out.subList(0, 12);
        // Case-insensitive tier: Pri -> print, pri -> Print.
        addByFrequency(out, seen, fuzzy);
        for (int i = 0; i < KEYWORDS.length; i++) if (KEYWORDS_LOWER[i].startsWith(lower) && !KEYWORDS[i].equals(prefix) && seen.add(KEYWORDS[i])) out.add(KEYWORDS[i]);
        for (int i = 0; i < BUILTINS.length; i++) if (BUILTINS_LOWER[i].startsWith(lower) && !BUILTINS[i].equals(prefix) && seen.add(BUILTINS[i])) out.add(BUILTINS[i]);
        for (int i = 0; i < MODULES.length; i++) if (MODULES_LOWER[i].startsWith(lower) && !MODULES[i].equals(prefix) && seen.add(MODULES[i])) out.add(MODULES[i]);
        if (out.size() > 12) out = out.subList(0, 12);
        return out;
    }

    private static void addByFrequency(List<String> out,
            Set<String> seen,
            java.util.LinkedHashMap<String, Integer> counts) {
        if (counts.isEmpty()) return;
        List<Map.Entry<String, Integer>> entries =
                new ArrayList<>(counts.entrySet());
        // Stable sort: frequency desc, first-seen order breaks ties.
        entries.sort((a, b) -> Integer.compare(b.getValue(),
                a.getValue()));
        for (Map.Entry<String, Integer> e : entries) {
            if (seen.add(e.getKey())) out.add(e.getKey());
        }
    }
}
