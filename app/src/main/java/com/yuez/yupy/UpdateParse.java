package com.yuez.yupy;

import org.json.JSONObject;

/** Pure parsing of a GitHub latest-release response, split out
 *  of UpdateCheck so it can be unit-tested against mock
 *  responses without Android or the network (the API URL is
 *  hardcoded to GitHub and cannot be pointed at a local mock). */
final class UpdateParse {
    static final String RELEASES_URL =
            "https://github.com/yuezwp-design/PyNova/releases/latest";

    private UpdateParse() {
    }

    /** Returns {latestVersion, downloadUrl}, or null when the
     *  body carries no usable tag (caller treats null as a
     *  failed check and stays silent). A html_url outside this
     *  repo is never trusted; the canonical releases URL is
     *  used instead. */
    static String[] parseLatest(String body) {
        try {
            JSONObject o = new JSONObject(body);
            String tag = o.optString("tag_name", "").trim();
            String latest = tag.startsWith("v")
                    || tag.startsWith("V")
                    ? tag.substring(1) : tag;
            // vc373: truncating a long tag invented a version
            // that was never released; reject instead.
            if (latest.length() > 32) return null;
            if (latest.isEmpty()) return null;
            // vc365 mock-state-machine audit: a tag carrying
            // whitespace/control chars or prose ("v3.0.0 已发布"
            // style, or a compromised/mocked response) flowed
            // straight into the startup dialog text and the
            // version compare. Only a plain version token is
            // a release; anything else is a failed check.
            if (!Character.isDigit(latest.charAt(0))) return null;
            for (int i = 0; i < latest.length(); i++) {
                char c = latest.charAt(i);
                boolean ok = Character.isDigit(c)
                        || (c >= 'a' && c <= 'z')
                        || (c >= 'A' && c <= 'Z')
                        || c == '.' || c == '-' || c == '+';
                if (!ok) return null;
            }
            String url = RELEASES_URL;
            String html = o.optString("html_url", "");
            boolean htmlClean = true;
            for (int i = 0; i < html.length(); i++) {
                if (html.charAt(i) <= ' ') htmlClean = false;
            }
            // vc373: prefix alone allowed
            // .../PyNova/../../other/repo (browser normalises
            // it out of this repo) and backslash/encoded dots.
            String htmlLower = html.toLowerCase(
                    java.util.Locale.ROOT);
            if (html.contains("\\") || htmlLower.contains("%2e")
                    || htmlLower.contains("/../")
                    || htmlLower.endsWith("/..")) {
                htmlClean = false;
            }
            if (htmlClean && html.startsWith(
                    "https://github.com/yuezwp-design/PyNova/")) {
                url = html;
            }
            return new String[]{latest, url};
        } catch (Exception e) {
            return null;
        }
    }
}
