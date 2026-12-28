package com.yuez.yupy;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Local web search without an API key: queries the public HTML
 * results page of the chosen provider (Bing / DuckDuckGo / 搜狗)
 * and extracts title, snippet and URL for the top results. The
 * formatted block is injected into the chat context so the model
 * answers with fresh sources and cites them.
 */
public final class WebSearch {

    public static final String[] PROVIDERS = {"bing", "duckduckgo", "sogou"};
    public static final String[] PROVIDER_LABELS = {"Bing", "DuckDuckGo", "搜狗"};

    public static String providerLabel(String provider) {
        for (int i = 0; i < PROVIDERS.length; i++) {
            if (PROVIDERS[i].equals(provider)) return PROVIDER_LABELS[i];
        }
        return "Bing";
    }

    private WebSearch() {}

    /** Returns a context block. Tries the chosen provider first,
     *  then the others (Bing -> DuckDuckGo -> 搜狗 rotation) so one
     *  blocked provider never kills the search; throws only when
     *  every provider failed. */
    public static String search(String provider, String query) throws Exception {
        String q = query == null ? "" : query.trim();
        if (q.isEmpty()) throw new Exception("搜索内容为空");
        int start = 0;
        for (int i = 0; i < PROVIDERS.length; i++) {
            if (PROVIDERS[i].equals(provider)) start = i;
        }
        StringBuilder errors = new StringBuilder();
        for (int k = 0; k < PROVIDERS.length; k++) {
            String p = PROVIDERS[(start + k) % PROVIDERS.length];
            try {
                return searchOne(p, q);
            } catch (Exception e) {
                if (errors.length() > 0) errors.append("；");
                errors.append(providerLabel(p)).append("：")
                        .append(e.getMessage() == null ? "失败" : e.getMessage());
            }
        }
        throw new Exception("三个搜索提供商都失败（" + errors + "）");
    }

    private static String searchOne(String provider, String q) throws Exception {
        String encoded = URLEncoder.encode(q, "UTF-8");
        String url;
        if ("duckduckgo".equals(provider)) {
            url = "https://html.duckduckgo.com/html/?q=" + encoded;
        } else if ("sogou".equals(provider)) {
            url = "https://www.sogou.com/web?query=" + encoded;
        } else {
            url = "https://cn.bing.com/search?q=" + encoded
                    + "&count=8&mkt=zh-CN&setlang=zh-CN";
        }
        String html = fetch(url);
        List<String[]> results = "duckduckgo".equals(provider)
                ? parseDuck(html) : "sogou".equals(provider)
                ? parseSogou(html) : parseBing(html);
        if (results.isEmpty()) {
            throw new Exception("没有返回结果（可能被拦截）");
        }
        StringBuilder sb = new StringBuilder();
        sb.append("【联网搜索结果 · ").append(providerLabel(provider))
                .append("】查询：").append(q).append("\n");
        int shown = 0;
        for (String[] r : results) {
            if (shown++ >= 6) break;
            sb.append(shown).append(". ").append(r[0]).append("\n");
            if (!r[1].isEmpty()) sb.append("   ").append(r[1]).append("\n");
            if (!r[2].isEmpty()) sb.append("   来源：").append(r[2]).append("\n");
        }
        sb.append("回答时结合以上搜索结果，并标注来源链接；结果与问题无关时如实说明。");
        return sb.toString();
    }

    private static String fetch(String url) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(12000);
        conn.setReadTimeout(20000);
        conn.setRequestProperty("User-Agent",
                "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 "
                        + "(KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36");
        conn.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.6");
        conn.setRequestProperty("Accept",
                "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8");
        conn.setRequestProperty("Referer", "https://cn.bing.com/");
        conn.setInstanceFollowRedirects(true);
        try {
            int code = conn.getResponseCode();
            // Providers are fixed https endpoints; a redirect
            // downgrading to http would let a network attacker
            // inject fake results into the chat context.
            if (!"https".equalsIgnoreCase(conn.getURL().getProtocol())) {
                throw new Exception("搜索请求被重定向到非 https 地址，已拒绝");
            }
            if (code < 200 || code >= 300) {
                throw new Exception("搜索请求失败（HTTP " + code + "）");
            }
            // Byte-capped read: readLine() let one endless line
            // blow past the char cap into OOM.
            byte[] bytes = Io.readUpTo(conn.getInputStream(),
                    1024L * 1024);
            return new String(bytes, StandardCharsets.UTF_8);
        } finally {
            conn.disconnect();
        }
    }

    private static List<String[]> parseBing(String html) {
        List<String[]> out = new ArrayList<>();
        Matcher blocks = Pattern.compile(
                "<li class=\"b_algo\".*?</li>", Pattern.DOTALL).matcher(html);
        while (blocks.find() && out.size() < 8) {
            String block = blocks.group();
            String title = firstGroup(block, "<h2[^>]*>(.*?)</h2>");
            String href = firstGroup(block,
                    "<a[^>]*href=\"([^\"]+)\"[^>]*>\\s*<h2");
            if (href.isEmpty()) {
                href = firstGroup(block,
                        "<h2[^>]*>\\s*<a[^>]*href=\"([^\"]+)\"");
            }
            href = unwrapBing(href);
            String snippet = firstGroup(block, "<p[^>]*>(.*?)</p>");
            if (!title.isEmpty()) {
                out.add(new String[]{clean(title), clean(snippet), cleanUrl(href)});
            }
        }
        return out;
    }

    /** Bing wraps result links as /ck/a?...&u=a1<base64url>. */
    private static String unwrapBing(String href) {
        if (href == null) return "";
        String h = href.replace("&amp;", "&");
        int at = h.indexOf("u=a1");
        if (at < 0) return h.startsWith("/") ? "https://cn.bing.com" + h : h;
        String encoded = h.substring(at + 4);
        int amp = encoded.indexOf('&');
        if (amp >= 0) encoded = encoded.substring(0, amp);
        try {
            String b64 = encoded.replace('-', '+').replace('_', '/');
            while (b64.length() % 4 != 0) b64 += "=";
            return new String(android.util.Base64.decode(b64,
                    android.util.Base64.DEFAULT), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return h;
        }
    }

    private static List<String[]> parseDuck(String html) {
        List<String[]> out = new ArrayList<>();
        Matcher blocks = Pattern.compile(
                "class=\"result__body\".*?(?=class=\"result__body\"|</body>)",
                Pattern.DOTALL).matcher(html);
        while (blocks.find() && out.size() < 8) {
            String block = blocks.group();
            String title = firstGroup(block,
                    "class=\"result__a\"[^>]*>(.*?)</a>");
            String href = firstGroup(block,
                    "class=\"result__a\"[^>]*href=\"([^\"]+)\"");
            String snippet = firstGroup(block,
                    "class=\"result__snippet\"[^>]*>(.*?)</a>");
            if (!title.isEmpty()) {
                out.add(new String[]{clean(title), clean(snippet),
                        cleanUrl(unwrapDuck(href))});
            }
        }
        return out;
    }

    private static String unwrapDuck(String href) {
        int at = href.indexOf("uddg=");
        if (at < 0) return href;
        String encoded = href.substring(at + 5);
        int amp = encoded.indexOf('&');
        if (amp >= 0) encoded = encoded.substring(0, amp);
        try {
            return java.net.URLDecoder.decode(encoded, "UTF-8");
        } catch (Exception e) {
            return href;
        }
    }

    private static List<String[]> parseSogou(String html) {
        List<String[]> out = new ArrayList<>();
        Matcher blocks = Pattern.compile(
                "<div class=\"vrwrap\".*?(?=<div class=\"vrwrap\"|</body>)",
                Pattern.DOTALL).matcher(html);
        while (blocks.find() && out.size() < 8) {
            String block = blocks.group();
            String title = firstGroup(block, "<h3[^>]*>.*?<a[^>]*>(.*?)</a>");
            String href = firstGroup(block, "<h3[^>]*>.*?<a[^>]*href=\"([^\"]+)\"");
            String snippet = firstGroup(block,
                    "class=\"(?:str_info|text-layout|space-txt)\"[^>]*>(.*?)</");
            if (snippet.isEmpty()) snippet = firstGroup(block, "<p[^>]*>(.*?)</p>");
            if (!title.isEmpty()) {
                if (href.startsWith("/")) href = "https://www.sogou.com" + href;
                out.add(new String[]{clean(title), clean(snippet), cleanUrl(href)});
            }
        }
        return out;
    }

    private static String firstGroup(String text, String regex) {
        Matcher m = Pattern.compile(regex, Pattern.DOTALL).matcher(text);
        return m.find() && m.group(1) != null ? m.group(1) : "";
    }

    /** Source links keep their full length (clean() truncates
     *  display text at 220 chars, which broke long URLs) and
     *  only http/https survives: a javascript:/data: href in a
     *  results page must not reach the chat as a citable link. */
    private static String cleanUrl(String raw) {
        if (raw == null) return "";
        String url = raw.replace("&amp;", "&").replace("&quot;", "\"")
                .replace("&#39;", "'").trim();
        String low = url.toLowerCase(java.util.Locale.ROOT);
        if (!low.startsWith("http://") && !low.startsWith("https://")) {
            return "";
        }
        return url;
    }

    private static String clean(String raw) {
        if (raw == null) return "";
        String text = raw.replaceAll("<[^>]+>", " ");
        text = text.replace("&amp;", "&").replace("&lt;", "<")
                .replace("&gt;", ">").replace("&quot;", "\"")
                .replace("&#39;", "'").replace("&nbsp;", " ");
        text = text.replaceAll("\\s+", " ").trim();
        return text.length() > 220 ? text.substring(0, 220) + "…" : text;
    }
}
