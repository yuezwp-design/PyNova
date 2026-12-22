package com.yuez.yupy;

import java.util.ArrayList;
import java.util.List;

/**
 * Pure link detection for AI replies (no Android deps, JVM-testable):
 * Markdown links [label](url), images ![alt](url), autolinks
 * <https://...>, and bare http(s):// / www. URLs. Trailing sentence
 * punctuation (ASCII + CJK) and unbalanced closers are not part of
 * the URL, so "见 https://a.com/x。" links only the URL.
 */
public final class LinkParse {
    private LinkParse() {}

    /** One detected link: [start,end) in source, display label, URL. */
    public static final class Link {
        public final int start;
        public final int end;
        public final String label;
        public final String url;

        Link(int start, int end, String label, String url) {
            this.start = start;
            this.end = end;
            this.label = label;
            this.url = url;
        }
    }

    private static boolean isUrlChar(char c) {
        if (c <= ' ' || c == '"' || c == '\'' || c == '<' || c == '>'
                || c == '`' || c == '|' || c == '^' || c == '\\') return false;
        // CJK punctuation ends a bare URL in Chinese prose.
        return "。，、；：！？·…—「」『』【】《》〈〉“”‘’".indexOf(c) < 0;
    }

    /** Trim trailing punctuation / unbalanced closers off a bare URL. */
    static String trimUrl(String url) {
        // End-index scan (289 hot-path): the old loop copied
        // the URL with substring on every trimmed char and
        // rescanned it for bracket counts each time.
        int end = url.length();
        while (end > 0) {
            char last = url.charAt(end - 1);
            if (".,;:!?".indexOf(last) >= 0) {
                end--;
                continue;
            }
            if (last == ')' || last == ']' || last == '}') {
                char open = last == ')' ? '(' : last == ']' ? '[' : '{';
                int opens = 0;
                int closes = 0;
                for (int i = 0; i < end; i++) {
                    if (url.charAt(i) == open) opens++;
                    else if (url.charAt(i) == last) closes++;
                }
                if (closes > opens) {
                    end--;
                    continue;
                }
            }
            break;
        }
        return end == url.length() ? url : url.substring(0, end);
    }

    // regionMatches instead of toLowerCase copies (289
    // hot-path): these run per candidate link in every
    // Markdown paint and copied the whole URL each time.
    private static boolean looksLikeUrl(String u) {
        return u.regionMatches(true, 0, "http://", 0, 7)
                || u.regionMatches(true, 0, "https://", 0, 8)
                || u.regionMatches(true, 0, "www.", 0, 4)
                || u.regionMatches(true, 0, "mailto:", 0, 7);
    }

    private static String normalize(String u) {
        return u.regionMatches(true, 0, "www.", 0, 4)
                ? "https://" + u : u;
    }

    /**
     * Try to match a link starting exactly at index i.
     * Returns null when there is no link there.
     */
    public static Link matchAt(String s, int i) {
        if (s == null || i < 0 || i >= s.length()) return null;
        char c = s.charAt(i);

        // Markdown link / image: [label](url) / ![alt](url)
        int bracket = -1;
        if (c == '[') bracket = i;
        else if (c == '!' && i + 1 < s.length() && s.charAt(i + 1) == '[') {
            bracket = i + 1;
        }
        if (bracket >= 0) {
            int close = s.indexOf(']', bracket + 1);
            if (close > bracket + 1 && close + 1 < s.length()
                    && s.charAt(close + 1) == '(') {
                int endParen = s.indexOf(')', close + 2);
                if (endParen > close + 2) {
                    String inside = s.substring(close + 2, endParen).trim();
                    // Drop an optional "title" part.
                    int space = inside.indexOf(' ');
                    if (space > 0) inside = inside.substring(0, space);
                    if (inside.startsWith("<") && inside.endsWith(">")
                            && inside.length() > 2) {
                        inside = inside.substring(1, inside.length() - 1);
                    }
                    String label = s.substring(bracket + 1, close).trim();
                    if (!label.isEmpty() && looksLikeUrl(inside)) {
                        return new Link(i, endParen + 1, label,
                                normalize(inside));
                    }
                }
            }
            return null;
        }

        // Autolink: <https://...>
        if (c == '<') {
            int close = s.indexOf('>', i + 1);
            if (close > i + 1) {
                String inside = s.substring(i + 1, close).trim();
                if (looksLikeUrl(inside) && inside.indexOf(' ') < 0) {
                    return new Link(i, close + 1, inside, normalize(inside));
                }
            }
            return null;
        }

        // Bare URL, only at a word boundary.
        if (i > 0) {
            char prev = s.charAt(i - 1);
            if (Character.isLetterOrDigit(prev) || prev == '/' || prev == '.'
                    || prev == '-' || prev == '_' || prev == '@') {
                return null;
            }
        }
        // Char gate first: appendInline calls this per character,
        // and substring+toLowerCase per word boundary was a real
        // allocation hotspot in Markdown rendering.
        if (c != 'h' && c != 'H' && c != 'w' && c != 'W') return null;
        if (s.regionMatches(true, i, "http://", 0, 7)
                || s.regionMatches(true, i, "https://", 0, 8)
                || s.regionMatches(true, i, "www.", 0, 4)) {
            int end = i;
            while (end < s.length() && isUrlChar(s.charAt(end))) end++;
            String raw = trimUrl(s.substring(i, end));
            // Require something after the scheme / www.
            // Prefix length by regionMatches (289 hot-path):
            // the old form lowercased the URL and ran two
            // regex replaceFirst passes per bare link. The
            // gate above already proved one prefix matches;
            // non-ASCII URLs keep the old path because
            // lowercasing can change their length.
            int prefix = raw.regionMatches(true, 0, "https://", 0, 8)
                    ? 8
                    : raw.regionMatches(true, 0, "http://", 0, 7)
                            ? 7 : 4;
            boolean afterOk;
            if (isAscii(raw)) {
                afterOk = raw.length() - prefix >= 3
                        && raw.indexOf('.', prefix) >= 0;
            } else {
                String after = raw.toLowerCase(java.util.Locale.ROOT)
                        .replaceFirst("^https?://", "")
                        .replaceFirst("^www\\.", "");
                afterOk = after.length() >= 3 && after.contains(".");
            }
            if (afterOk) {
                return new Link(i, i + raw.length(), raw, normalize(raw));
            }
        }
        return null;
    }

    /** All links in a text (for source cards / export), de-duplicated. */
    public static List<Link> findAll(String s) {
        List<Link> out = new ArrayList<>();
        if (s == null) return out;
        java.util.Set<String> seen = new java.util.HashSet<>();
        int i = 0;
        while (i < s.length()) {
            Link link = matchAt(s, i);
            if (link != null && link.end > i) {
                if (seen.add(link.url)) out.add(link);
                i = link.end;
            } else {
                i++;
            }
        }
        return out;
    }

    private static boolean isAscii(String s) {
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) > 127) return false;
        }
        return true;
    }

    /** Host part for source chips, e.g. docs.python.org. */
    public static String hostOf(String url) {
        if (url == null) return "";
        // Manual scheme strip (289 hot-path): two regex
        // replaceFirst passes per source chip.
        String u = url;
        if (u.regionMatches(true, 0, "https://", 0, 8)) {
            u = u.substring(8);
        } else if (u.regionMatches(true, 0, "http://", 0, 7)) {
            u = u.substring(7);
        }
        if (u.regionMatches(true, 0, "mailto:", 0, 7)) {
            u = u.substring(7);
        }
        int slash = u.indexOf('/');
        if (slash >= 0) u = u.substring(0, slash);
        int at = u.lastIndexOf('@');
        if (at >= 0) u = u.substring(at + 1);
        int colon = u.indexOf(':');
        if (colon >= 0) u = u.substring(0, colon);
        return u;
    }
}
