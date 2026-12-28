package com.yuez.yupy;

/**
 * Catastrophic-backtracking shape check for user-supplied regexes.
 * Android's ICU regex engine copies the input to a String
 * internally, so a deadline CharSequence alone cannot interrupt
 * it (verified on device, vc353 batch8); risky shapes are refused
 * up front on longer inputs instead.
 *
 * Two families are refused:
 *  1. Quantified groups whose body itself contains a quantifier
 *     or alternation: (a+)+, (a*)*, (a|aa)+, (.*)+.
 *  2. Adjacent unbounded quantifiers over overlapping atoms
 *     (polynomial blow-up with a failing suffix): .*.*, .+.+,
 *     \d+\d+, a*a*, [0-9]+[0-9]+, (a*)(a*), (a)+(a)+.
 *     Only equivalent-ish atoms count (dot/dot, same literal,
 *     same escape class, identical character class, [0-9] vs \d),
 *     so common shapes like .*\d+ or \w+\s+ stay allowed.
 * Possessive quantifiers (a++, .*+) cannot backtrack and break
 * an adjacency chain instead of joining it.
 */
final class RegexGuard {
    private RegexGuard() {}

    // Atom kinds for the adjacency scan.
    private static final int K_OTHER = 0;
    private static final int K_DOT = 1;
    private static final int K_LIT = 2;    // + code point in aux
    private static final int K_ESC = 3;    // + d/w/s/D/W/S in aux
    private static final int K_CLASS = 4;  // class text in auxText

    private static final class Frame {
        boolean hasQuantifier;   // body contains a quantifier
        boolean hasAlternation;  // body contains |
        // Adjacency state inside this frame.
        int lastKind = K_OTHER;
        int lastAux;
        String lastClass;
        boolean lastUnbounded;
        // Single-token body summary for the enclosing frame:
        // (a*) and (a)+ both act as one quantified 'a' atom.
        int tokenCount;
        int onlyKind = K_OTHER;
        int onlyAux;
        String onlyClass;
        boolean onlyUnbounded;
    }

    static boolean risky(String pat) {
        if (pat == null || pat.isEmpty()) return false;
        java.util.ArrayDeque<Frame> stack =
                new java.util.ArrayDeque<>();
        stack.push(new Frame()); // top level
        int i = 0;
        int n = pat.length();
        while (i < n) {
            char c = pat.charAt(i);
            if (c == '(') {
                // Group prefixes (?: (?= (?! (?<= (?<! (?<name>
                // (?flags) (?flags:...) -- the frame still tracks
                // the body; a bare flag group (?i) has no body and
                // its ')' closes the frame immediately.
                stack.push(new Frame());
                i++;
                if (i < n && pat.charAt(i) == '?') {
                    i++;
                    // Skip prefix letters/symbols up to ':' or
                    // ')' or '>' (named group) so '?'/'='/'!'
                    // are not read as quantifier/atoms.
                    while (i < n) {
                        char p = pat.charAt(i);
                        if (p == ':' || p == ')') break;
                        if (p == '>') { i++; break; }
                        i++;
                    }
                    if (i < n && pat.charAt(i) == ':') i++;
                }
                continue;
            }
            if (c == ')') {
                if (stack.size() <= 1) { i++; continue; }
                Frame done = stack.pop();
                i++;
                int[] q = quantifierAt(pat, i);
                boolean quantified = q != null;
                if (quantified && (done.hasQuantifier
                        || done.hasAlternation)) {
                    return true;
                }
                Frame parent = stack.peek();
                if (quantified) parent.hasQuantifier = true;
                // The group as an atom in the parent frame.
                int kind = K_OTHER, aux = 0;
                String cls = null;
                boolean unbounded = false;
                if (done.tokenCount == 1) {
                    kind = done.onlyKind;
                    aux = done.onlyAux;
                    cls = done.onlyClass;
                    unbounded = done.onlyUnbounded
                            || (quantified && q[1] == 1);
                }
                if (quantified && q[2] == 1) unbounded = false;
                // Empty / flag-only groups ((?i), ()) are
                // zero-width: they neither join nor break an
                // adjacency chain (.*(?i).* is still risky).
                if ((done.tokenCount > 0 || quantified)
                        && noteAtom(parent, kind, aux, cls,
                                unbounded)) {
                    return true;
                }
                if (quantified) i = q[0];
                continue;
            }
            if (c == '|') {
                Frame f = stack.peek();
                f.hasAlternation = true;
                f.lastUnbounded = false;
                f.tokenCount = 2; // not a single-token body
                i++;
                continue;
            }
            if (c == '^' || c == '$') {
                Frame f = stack.peek();
                f.lastUnbounded = false;
                f.tokenCount++;
                i++;
                continue;
            }
            // One atom.
            int kind = K_OTHER, aux = 0;
            String cls = null;
            if (c == '\\' && i + 1 < n) {
                char e = pat.charAt(i + 1);
                if (e == 'd' || e == 'w' || e == 's'
                        || e == 'D' || e == 'W' || e == 'S') {
                    kind = K_ESC;
                    aux = e;
                } else if (e == 'b' || e == 'B' || e == 'A'
                        || e == 'z' || e == 'G') {
                    // Zero-width assertion: breaks adjacency.
                    Frame f = stack.peek();
                    f.lastUnbounded = false;
                    f.tokenCount++;
                    i += 2;
                    continue;
                } else if (e == 'Q') {
                    int end = pat.indexOf("\\E", i + 2);
                    i = end < 0 ? n : end + 2;
                    Frame f = stack.peek();
                    f.lastUnbounded = false;
                    f.tokenCount = 2;
                    continue;
                } else {
                    kind = K_LIT;
                    aux = e;
                }
                i += 2;
            } else if (c == '[') {
                int end = classEnd(pat, i);
                cls = pat.substring(i, Math.min(end, n));
                kind = K_CLASS;
                i = end;
            } else if (c == '.') {
                kind = K_DOT;
                i++;
            } else if (c == '+' || c == '*' || c == '?') {
                // Quantifier with no atom (invalid pattern, or a
                // lazy/possessive suffix already consumed below):
                // let the compiler report it; just move on.
                i++;
                continue;
            } else {
                kind = K_LIT;
                aux = c;
                i++;
            }
            int[] q = quantifierAt(pat, i);
            boolean unbounded = q != null && q[1] == 1 && q[2] == 0;
            Frame f = stack.peek();
            if (q != null) f.hasQuantifier = true;
            if (noteAtom(f, kind, aux, cls, unbounded)) return true;
            if (q != null) i = q[0];
        }
        return false;
    }

    /** Record one atom in a frame; true when it forms an
     *  adjacent overlapping unbounded pair with the previous. */
    private static boolean noteAtom(Frame f, int kind, int aux,
            String cls, boolean unbounded) {
        boolean hit = unbounded && f.lastUnbounded
                && overlaps(f.lastKind, f.lastAux, f.lastClass,
                        kind, aux, cls);
        f.lastKind = kind;
        f.lastAux = aux;
        f.lastClass = cls;
        f.lastUnbounded = unbounded;
        f.tokenCount++;
        if (f.tokenCount == 1) {
            f.onlyKind = kind;
            f.onlyAux = aux;
            f.onlyClass = cls;
            f.onlyUnbounded = unbounded;
        }
        return hit;
    }

    private static boolean overlaps(int k1, int a1, String c1,
            int k2, int a2, String c2) {
        if (k1 == K_OTHER || k2 == K_OTHER) return false;
        if (k1 == K_DOT && k2 == K_DOT) return true;
        if (k1 == K_LIT && k2 == K_LIT) return a1 == a2;
        if (k1 == K_ESC && k2 == K_ESC) return a1 == a2;
        if (k1 == K_CLASS && k2 == K_CLASS) {
            return c1 != null && c1.equals(c2);
        }
        // [0-9] is \d spelled out.
        if (k1 == K_CLASS && k2 == K_ESC) {
            return a2 == 'd' && "[0-9]".equals(c1);
        }
        if (k1 == K_ESC && k2 == K_CLASS) {
            return a1 == 'd' && "[0-9]".equals(c2);
        }
        return false;
    }

    /** Quantifier at pos: {endPos, unbounded?1:0, possessive?1:0}
     *  or null. {n,m} counts as unbounded-ish when m is absent
     *  or >= 10 (a{0,100}a{0,100} still blows up polynomially);
     *  a '{' that is not a valid quantifier is a literal. */
    private static int[] quantifierAt(String pat, int pos) {
        if (pos >= pat.length()) return null;
        char c = pat.charAt(pos);
        int end;
        boolean unbounded;
        if (c == '+' || c == '*') {
            end = pos + 1;
            unbounded = true;
        } else if (c == '?') {
            end = pos + 1;
            unbounded = false;
        } else if (c == '{') {
            int j = pos + 1;
            long min = -1, max = -2;
            long v = 0;
            boolean any = false;
            while (j < pat.length()
                    && Character.isDigit(pat.charAt(j))) {
                v = Math.min(v * 10 + (pat.charAt(j) - '0'),
                        1000000);
                any = true;
                j++;
            }
            if (any) min = v;
            if (j < pat.length() && pat.charAt(j) == ',') {
                j++;
                v = 0;
                any = false;
                while (j < pat.length()
                        && Character.isDigit(pat.charAt(j))) {
                    v = Math.min(v * 10 + (pat.charAt(j) - '0'),
                            1000000);
                    any = true;
                    j++;
                }
                max = any ? v : -1;
            } else {
                max = min;
            }
            if (min < 0 || j >= pat.length()
                    || pat.charAt(j) != '}') {
                return null; // literal '{'
            }
            end = j + 1;
            unbounded = max < 0 || max >= 10;
        } else {
            return null;
        }
        boolean possessive = false;
        if (end < pat.length()) {
            char s = pat.charAt(end);
            if (s == '+') {
                possessive = true;
                end++;
            } else if (s == '?') {
                end++; // lazy marker, still backtracks
            }
        }
        return new int[]{end, unbounded ? 1 : 0,
                possessive ? 1 : 0};
    }

    /** Index just past the ']' closing the class at start. */
    private static int classEnd(String pat, int start) {
        int i = start + 1;
        if (i < pat.length() && pat.charAt(i) == '^') i++;
        if (i < pat.length() && pat.charAt(i) == ']') i++;
        while (i < pat.length()) {
            char c = pat.charAt(i);
            if (c == '\\') { i += 2; continue; }
            if (c == ']') return i + 1;
            i++;
        }
        return pat.length();
    }
}
