package com.yuez.yupy;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Strict JSON syntax check with line/column定位 for .json files.
 *  Non-Python files must never go through the Python analyzer;
 *  JSON gets its own checker instead. */
public final class JsonCheck {
    private JsonCheck() {}

    public static List<Analyzer.Issue> analyze(String source) {
        Parser p = new Parser(source == null ? "" : source);
        p.run();
        return p.issues;
    }

    private static final class Parser {
        private final String s;
        private int i;
        private int line = 1;
        private int lineStart;
        final List<Analyzer.Issue> issues = new ArrayList<>();
        private boolean failed;

        Parser(String s) {
            this.s = s;
        }

        void run() {
            skipWs();
            if (i >= s.length()) {
                error("JSON 内容为空", "写一个对象 { } 或数组 [ ]");
                return;
            }
            value(0);
            if (failed) return;
            skipWs();
            if (i < s.length()) {
                error("JSON 后面多了内容", "一个文件只放一个 JSON 值");
            }
        }

        private int col() {
            return i - lineStart + 1;
        }

        private void error(String message, String suggestion) {
            if (failed) return;
            failed = true;
            issues.add(new Analyzer.Issue(line, col(), col() + 1,
                    Analyzer.FATAL, "json-syntax", message, suggestion,
                    null, -1, -1, null));
        }

        private void warn(int atLine, int atCol, String message) {
            issues.add(new Analyzer.Issue(atLine, atCol, atCol + 1,
                    Analyzer.WARNING, "json-duplicate-key", message,
                    "同一个对象里键不要重复，后面的会覆盖前面的",
                    null, -1, -1, null));
        }

        private char peek() {
            return i < s.length() ? s.charAt(i) : '\0';
        }

        private char next() {
            char c = peek();
            if (c == '\n') {
                line++;
                i++;
                lineStart = i;
            } else if (i < s.length()) {
                i++;
            }
            return c;
        }

        private void skipWs() {
            while (i < s.length()) {
                char c = s.charAt(i);
                if (c == ' ' || c == '\t' || c == '\r' || c == '\n') {
                    next();
                } else {
                    break;
                }
            }
        }

        private void value(int depth) {
            if (failed) return;
            if (depth > 200) {
                error("JSON 嵌套太深", "减少嵌套层数");
                return;
            }
            skipWs();
            char c = peek();
            if (c == '{') object(depth);
            else if (c == '[') array(depth);
            else if (c == '"') string();
            else if (c == 't') literal("true");
            else if (c == 'f') literal("false");
            else if (c == 'n') literal("null");
            else if (c == '-' || Character.isDigit(c)) number();
            else if (c == '\'') {
                error("JSON 字符串要用双引号", "把单引号换成双引号");
            } else if (c == '\0') {
                error("JSON 没写完", "补上后面的值");
            } else {
                error("这里不能用 " + c, "值只能是对象、数组、字符串、数字、true、false 或 null");
            }
        }

        private void object(int depth) {
            next(); // {
            skipWs();
            Set<String> keys = new HashSet<>();
            if (peek() == '}') {
                next();
                return;
            }
            while (!failed) {
                skipWs();
                if (peek() != '"') {
                    error(peek() == '\''
                                    ? "JSON 键要用双引号"
                                    : "对象里少了键（双引号字符串）",
                            "写成 \"键\": 值");
                    return;
                }
                int keyLine = line;
                int keyCol = col();
                String key = string();
                if (failed) return;
                if (key != null && !keys.add(key)) {
                    warn(keyLine, keyCol, "键 \"" + key + "\" 重复了");
                }
                skipWs();
                if (peek() != ':') {
                    error("键后面少了冒号", "写成 \"键\": 值");
                    return;
                }
                next();
                value(depth + 1);
                if (failed) return;
                skipWs();
                if (peek() == ',') {
                    next();
                    skipWs();
                    if (peek() == '}') {
                        error("最后一个键值对后面不能有逗号",
                                "删掉这个多余的逗号");
                        return;
                    }
                    continue;
                }
                if (peek() == '}') {
                    next();
                    return;
                }
                error("少了逗号或 }", "键值对之间用逗号隔开，对象用 } 结尾");
                return;
            }
        }

        private void array(int depth) {
            next(); // [
            skipWs();
            if (peek() == ']') {
                next();
                return;
            }
            while (!failed) {
                value(depth + 1);
                if (failed) return;
                skipWs();
                if (peek() == ',') {
                    next();
                    skipWs();
                    if (peek() == ']') {
                        error("最后一个元素后面不能有逗号",
                                "删掉这个多余的逗号");
                        return;
                    }
                    continue;
                }
                if (peek() == ']') {
                    next();
                    return;
                }
                error("少了逗号或 ]", "元素之间用逗号隔开，数组用 ] 结尾");
                return;
            }
        }

        private String string() {
            next(); // opening quote
            StringBuilder sb = new StringBuilder();
            while (i < s.length()) {
                char c = next();
                if (c == '"') return sb.toString();
                if (c == '\n') {
                    error("字符串没有闭合", "在行尾前补上双引号");
                    return null;
                }
                if (c < 0x20) {
                    error("字符串里不能有未转义的控制字符",
                            "换行写 \\n，制表写 \\t");
                    return null;
                }
                if (c == '\\') {
                    if (i >= s.length()) break;
                    char e = next();
                    switch (e) {
                        case '"': sb.append('"'); break;
                        case '\\': sb.append('\\'); break;
                        case '/': sb.append('/'); break;
                        case 'b': sb.append('\b'); break;
                        case 'f': sb.append('\f'); break;
                        case 'n': sb.append('\n'); break;
                        case 'r': sb.append('\r'); break;
                        case 't': sb.append('\t'); break;
                        case 'u': {
                            if (i + 4 > s.length()) {
                                error("\\u 后面要跟 4 位十六进制",
                                        "如 \\u4e2d");
                                return null;
                            }
                            int code = 0;
                            for (int k = 0; k < 4; k++) {
                                int d = Character.digit(next(), 16);
                                if (d < 0) {
                                    error("\\u 后面要跟 4 位十六进制",
                                            "如 \\u4e2d");
                                    return null;
                                }
                                code = code * 16 + d;
                            }
                            sb.append((char) code);
                            break;
                        }
                        default:
                            error("转义 \\" + e + " 不合法",
                                    "JSON 只支持 \\\" \\\\ \\/ \\b \\f \\n \\r \\t \\uXXXX");
                            return null;
                    }
                } else {
                    sb.append(c);
                }
            }
            error("字符串没有闭合", "补上结尾的双引号");
            return null;
        }

        private void literal(String word) {
            if (s.startsWith(word, i)) {
                for (int k = 0; k < word.length(); k++) next();
            } else {
                error("这里应该写 " + word, "true/false/null 要拼写完整且小写");
            }
        }

        private void number() {
            if (peek() == '-') next();
            if (peek() == '0') {
                next();
                if (Character.isDigit(peek())) {
                    error("数字不能有前导零", "如 0.5，不要写 00.5");
                    return;
                }
            } else if (Character.isDigit(peek())) {
                while (Character.isDigit(peek())) next();
            } else {
                error("数字写法不对", "如 123、-0.5、1e3");
                return;
            }
            if (peek() == '.') {
                next();
                if (!Character.isDigit(peek())) {
                    error("小数点后面要有数字", "如 1.5");
                    return;
                }
                while (Character.isDigit(peek())) next();
            }
            if (peek() == 'e' || peek() == 'E') {
                next();
                if (peek() == '+' || peek() == '-') next();
                if (!Character.isDigit(peek())) {
                    error("指数后面要有数字", "如 1e3");
                    return;
                }
                while (Character.isDigit(peek())) next();
            }
        }
    }
}
