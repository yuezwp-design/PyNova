package com.yuez.yupy;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * vc391: one-tap redacted error log for bug reports.
 *
 * Pure text transform (no Android deps, host-testable):
 * strips API keys / tokens / passwords / Authorization /
 * Bearer credentials and local private paths / usernames,
 * while keeping what a bug report needs -- error type,
 * line numbers, file names and relative paths.
 *
 * Redaction is best-effort pattern based; it never throws
 * and never returns null. Callers cap the input tail.
 */
public final class LogRedact {
    private LogRedact() {}

    public static final String MASK = "***";

    // PEM private key blocks (whole block, any flavour).
    private static final Pattern PEM = Pattern.compile(
            "-----BEGIN [A-Z ]*PRIVATE KEY-----.*?"
                    + "-----END [A-Z ]*PRIVATE KEY-----",
            Pattern.DOTALL);

    // Cookie / Set-Cookie: mask the whole header value --
    // masking only the first pair left later pairs
    // (other=...) in the copied log (vc394).
    private static final Pattern COOKIE_HEADER = Pattern.compile(
            "(?i)((?:set-)?cookie\\s*[:=]\\s*)[^\\r\\n]+");

    // Unclosed PEM (log tail cut the END line): mask from
    // BEGIN to end of text instead of leaking base64 body.
    private static final Pattern PEM_UNCLOSED = Pattern.compile(
            "-----BEGIN [A-Z ]*PRIVATE KEY-----.*",
            Pattern.DOTALL);

    // Authorization: <scheme> <value>  /  Authorization=<value>
    private static final Pattern AUTH_HEADER = Pattern.compile(
            "(?i)(authorization\\s*[:=]\\s*)(?:bearer|basic|token|digest)?\\s*"
                    + "[^\\s\"',;}\\]]+");

    // Bare Bearer/Basic credentials outside a header.
    private static final Pattern BEARER = Pattern.compile(
            "(?i)\\b(bearer|basic)\\s+[A-Za-z0-9._~+/=-]{8,}");

    // key = value / key: value / "key": "value" for secret-y
    // names. Value may be quoted; unquoted stops at space,
    // comma, semicolon, bracket or quote.
    private static final Pattern KV = Pattern.compile(
            "(?i)(?<![A-Za-z0-9])([\"']?(?:api[_-]?key|x-api-key|"
                    + "api[_-]?secret|app[_-]?secret|access[_-]?token|"
                    + "refresh[_-]?token|id[_-]?token|auth[_-]?token|"
                    + "session[_-]?token|csrf[_-]?token|xsrf[_-]?token|"
                    + "token|password|passwd|pwd|secret[_-]?access[_-]?key|"
                    + "secret|client[_-]?secret|webhook[_-]?secret|"
                    + "access[_-]?key(?:[_-]?id)?|auth[_-]?key|"
                    + "encryption[_-]?key|signing[_-]?key|master[_-]?key|"
                    + "private[_-]?key(?:[_-]?id)?|cookie|session[_-]?id|"
                    + "session|otp|verification[_-]?code|sms[_-]?code|"
                    + "credential|credentials)[\"']?\\s*[:=]\\s*)"
                    + "(\"[^\"]*\"|'[^']*'|[^\\s,;}\\]&]+)");

    // URL userinfo: scheme://user:pass@host
    private static final Pattern URL_USERINFO = Pattern.compile(
            "([a-zA-Z][a-zA-Z0-9+.-]*://)[^/@\\s:]+(?::[^/@\\s]*)?@");

    // URL query secrets: ?token=..&api_key=.. (also #fragment)
    private static final Pattern URL_QUERY = Pattern.compile(
            "(?i)([?&#;](?:api[_-]?key|api[_-]?secret|access[_-]?token|"
                    + "refresh[_-]?token|id[_-]?token|token|password|"
                    + "passwd|pwd|pass|secret|client[_-]?secret|auth|"
                    + "session[_-]?id|session|code|otp|key|sign|"
                    + "signature)=)[^&#;\\s\"']+");

    // Well-known key shapes, wherever they appear bare.
    private static final Pattern KEY_SHAPES = Pattern.compile(
            "\\b(?:sk-ant-[A-Za-z0-9_-]{8,}|sk-[A-Za-z0-9_-]{16,}"
                    + "|ghp_[A-Za-z0-9]{20,}|gho_[A-Za-z0-9]{20,}"
                    + "|github_pat_[A-Za-z0-9_]{20,}"
                    + "|(?:AKIA|ASIA)[A-Z0-9]{16}|AIza[A-Za-z0-9_-]{20,}"
                    + "|hf_[A-Za-z0-9]{20,}|glpat-[A-Za-z0-9_-]{16,}"
                    + "|pypi-[A-Za-z0-9_-]{16,}|npm_[A-Za-z0-9]{20,}"
                    + "|gsk_[A-Za-z0-9]{20,}|xai-[A-Za-z0-9]{20,}"
                    + "|(?:sk|rk|pk)_(?:live|test)_[A-Za-z0-9]{16,}"
                    + "|whsec_[A-Za-z0-9]{16,}|dop_v1_[A-Za-z0-9]{32,}"
                    + "|shpat_[A-Za-z0-9]{20,}|r8_[A-Za-z0-9]{20,}"
                    + "|SG\\.[A-Za-z0-9_-]{16,}\\.[A-Za-z0-9_-]{16,}"
                    + "|ya29\\.[A-Za-z0-9_-]{20,}"
                    + "|xox[baprs]-[A-Za-z0-9-]{10,}"
                    + "|eyJ[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{8,}"
                    + "\\.[A-Za-z0-9_-]{8,})\\b");

    // App-private / device paths. Keep the tail from a
    // meaningful relative anchor (projects/, files/...) so
    // tracebacks stay readable: .../files/projects/a/main.py
    // becomes projects/a/main.py.
    private static final Pattern APP_PRIVATE = Pattern.compile(
            "/data/(?:user/\\d+|data)/[A-Za-z0-9._]+/"
                    + "(?:files/|cache/|code_cache/)?");
    private static final Pattern STORAGE = Pattern.compile(
            "/(?:storage/emulated/\\d+|sdcard|mnt/sdcard)/");
    private static final Pattern HOME_UNIX = Pattern.compile(
            "/(?:home|Users)/[^/\\s\"']+/");
    private static final Pattern HOME_WIN = Pattern.compile(
            "(?i)[A-Za-z]:\\\\Users\\\\[^\\\\\\s\"']+\\\\");
    // Windows absolute / UNC paths outside C:\\Users:
    // keep last two segments like unix paths (vc394).
    private static final Pattern WIN_ABS = Pattern.compile(
            "(?<![\\w])(?:[A-Za-z]:\\\\|\\\\\\\\)"
                    + "(?:[^\\\\\\s\"'<>|]+\\\\)+"
                    + "[^\\\\\\s\"'<>|]+");
    // Any other absolute unix path with >=3 segments that is
    // not a well-known system location: keep last 2 segments.
    private static final Pattern ABS_PATH = Pattern.compile(
            "(?<![\\w./-])/(?!usr/|etc/|proc/|sys/|dev/|system/|"
                    + "apex/|vendor/|product/|odm/)"
                    + "(?:[\\w.@%+-]+/){2,}[\\w.@%+-]+");

    /** Redact one text blob. knownNames (e.g. account or
     *  device user names) are scrubbed as whole words. */
    public static String redact(String text, String... knownNames) {
        if (text == null) return "";
        String s = text;
        s = PEM.matcher(s).replaceAll("-----BEGIN PRIVATE KEY-----"
                + MASK + "-----END PRIVATE KEY-----");
        s = PEM_UNCLOSED.matcher(s).replaceAll(
                "-----BEGIN PRIVATE KEY-----" + MASK);
        s = COOKIE_HEADER.matcher(s).replaceAll("$1" + MASK);
        s = AUTH_HEADER.matcher(s).replaceAll("$1" + MASK);
        s = BEARER.matcher(s).replaceAll("$1 " + MASK);
        s = replaceKv(s);
        s = URL_USERINFO.matcher(s).replaceAll("$1" + MASK + "@");
        s = URL_QUERY.matcher(s).replaceAll("$1" + MASK);
        s = KEY_SHAPES.matcher(s).replaceAll(MASK);
        s = APP_PRIVATE.matcher(s).replaceAll("");
        s = STORAGE.matcher(s).replaceAll("");
        s = HOME_UNIX.matcher(s).replaceAll("~/");
        s = HOME_WIN.matcher(s).replaceAll("~\\\\");
        s = shortenWinPaths(s);
        s = shortenAbsPaths(s);
        if (knownNames != null) {
            for (String name : knownNames) {
                if (name == null || name.trim().length() < 2) continue;
                s = s.replaceAll("(?<![\\w])"
                        + Pattern.quote(name.trim()) + "(?![\\w])", MASK);
            }
        }
        return s;
    }

    private static String replaceKv(String s) {
        Matcher m = KV.matcher(s);
        StringBuffer out = new StringBuffer();
        while (m.find()) {
            String v = m.group(2);
            String rep;
            if (v.length() >= 2
                    && (v.charAt(0) == '"' || v.charAt(0) == '\'')) {
                rep = m.group(1) + v.charAt(0) + MASK + v.charAt(0);
            } else {
                rep = m.group(1) + MASK;
            }
            m.appendReplacement(out, Matcher.quoteReplacement(rep));
        }
        m.appendTail(out);
        return out.toString();
    }

    private static String shortenAbsPaths(String s) {
        Matcher m = ABS_PATH.matcher(s);
        StringBuffer out = new StringBuffer();
        while (m.find()) {
            String p = m.group();
            String[] seg = p.split("/");
            // seg[0] is "" (leading slash); keep last two
            // non-empty segments as the relative tail.
            String tail = seg.length >= 2
                    ? seg[seg.length - 2] + "/" + seg[seg.length - 1]
                    : seg[seg.length - 1];
            m.appendReplacement(out,
                    Matcher.quoteReplacement("<path>/" + tail));
        }
        m.appendTail(out);
        return out.toString();
    }

    private static String shortenWinPaths(String s) {
        Matcher m = WIN_ABS.matcher(s);
        StringBuffer out = new StringBuffer();
        while (m.find()) {
            String[] seg = m.group().split("\\\\");
            String tail = seg.length >= 2
                    ? seg[seg.length - 2] + "\\" + seg[seg.length - 1]
                    : seg[seg.length - 1];
            m.appendReplacement(out,
                    Matcher.quoteReplacement("<path>\\" + tail));
        }
        m.appendTail(out);
        return out.toString();
    }

    /** Relative display name for a script path: from the
     *  projects/ anchor when present, else the file name. */
    public static String relativeName(String path) {
        if (path == null || path.isEmpty()) return "";
        String p = path.replace('\\', '/');
        int i = p.indexOf("/projects/");
        if (i >= 0) return p.substring(i + 1);
        int slash = p.lastIndexOf('/');
        return slash >= 0 ? p.substring(slash + 1) : p;
    }

    /**
     * Assemble the shareable report: environment header +
     * redacted output tail (capped, truncation noted).
     * headerLines are caller-built "key: value" lines and
     * are redacted too, except they should carry no secrets.
     */
    public static String buildReport(String[] headerLines,
                                     String output, int maxOutputChars,
                                     String... knownNames) {
        StringBuilder sb = new StringBuilder();
        sb.append("PyNova 脱敏日志（已隐去 Key 与本地路径）\n");
        if (headerLines != null) {
            for (String line : headerLines) {
                if (line != null && !line.isEmpty()) {
                    sb.append(redact(line, knownNames)).append('\n');
                }
            }
        }
        sb.append("----\n");
        String out = output == null ? "" : output;
        boolean truncated = false;
        if (maxOutputChars > 0 && out.length() > maxOutputChars) {
            out = out.substring(out.length() - maxOutputChars);
            // Drop the partial first line: a cut mid-secret
            // or mid-PEM body can dodge every pattern.
            int nl = out.indexOf('\n');
            if (nl >= 0 && nl < out.length() - 1) {
                out = out.substring(nl + 1);
            }
            truncated = true;
        }
        if (truncated) sb.append("（日志过长，仅保留末尾部分）\n");
        sb.append(redact(out, knownNames));
        if (sb.charAt(sb.length() - 1) != '\n') sb.append('\n');
        return sb.toString();
    }
}
