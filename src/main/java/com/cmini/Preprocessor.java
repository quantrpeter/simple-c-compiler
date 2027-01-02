package com.cmini;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A small C preprocessor:
 *
 *   - #define NAME body        (object-like macros)
 *   - #define NAME(args) body  (function-like macros)
 *   - #undef NAME
 *   - #include "file"          (inlined; #include <file> is ignored --
 *                               there is no libc in this compiler)
 *   - #if / #ifdef / #ifndef / #elif / #else / #endif
 *   - other directives (#pragma, #error, ...) are ignored
 *
 * Comments are stripped, line continuations are spliced, and macro
 * expansion rescans its results (a guard set of currently-expanding macros
 * keeps self-referential and mutually-referential macros harmless, so
 * SQUARE(MAX) expands to ((100) * (100))). Line numbers are preserved by
 * emitting a blank line for every directive/consumed line.
 */
public class Preprocessor {

    private static class Macro {
        final String name;
        final List<String> params;   // null => object-like
        final String body;
        Macro(String name, List<String> params, String body) {
            this.name = name; this.params = params; this.body = body;
        }
        boolean isFunc() { return params != null; }
    }

    private final Map<String, Macro> macros = new HashMap<>();

    public static String process(Path file) throws IOException {
        return process(file, false);
    }

    public static String process(Path file, boolean hlsMode) throws IOException {
        Preprocessor pp = new Preprocessor();
        if (hlsMode) {
            pp.macros.put("__HLS__", new Macro("__HLS__", null, "1"));
        }
        return pp.run(file, 0);
    }

    private String run(Path file, int depth) throws IOException {
        if (depth > 16) throw new IOException("#include nesting too deep: " + file);
        String text = splice(Files.readString(file));
        text = stripComments(text);

        StringBuilder out = new StringBuilder();
        Deque<Boolean> active = new ArrayDeque<>();   // per #if: is this branch taken?
        Deque<Boolean> anyTaken = new ArrayDeque<>(); // has any branch been taken?

        for (String line : text.split("\n", -1)) {
            String trimmed = line.trim();
            boolean isActive = active.stream().allMatch(Boolean::booleanValue);

            if (trimmed.startsWith("#")) {
                String dir = trimmed.substring(1).trim();
                String name = word(dir);
                String rest = dir.substring(name.length()).trim();
                out.append('\n');                     // keep line numbering

                switch (name) {
                    case "define": {
                        if (!isActive) break;
                        defineMacro(rest);
                        break;
                    }
                    case "undef": {
                        if (!isActive) break;
                        macros.remove(word(rest));
                        break;
                    }
                    case "include": {
                        if (!isActive) break;
                        String arg = rest.trim();
                        if (arg.startsWith("\"") && arg.length() > 1) {
                            String fn = arg.substring(1, arg.indexOf('"', 1));
                            Path inc = file.toAbsolutePath().getParent().resolve(fn).normalize();
                            out.append(run(inc, depth + 1));
                            out.append('\n');
                        }
                        // <...> includes are ignored (no system headers)
                        break;
                    }
                    case "if": {
                        boolean parent = allActive(active);
                        boolean val = parent && evalCondition(expand(rest)) != 0;
                        active.push(val); anyTaken.push(val);
                        break;
                    }
                    case "ifdef": {
                        boolean parent = allActive(active);
                        boolean val = parent && macros.containsKey(word(rest));
                        active.push(val); anyTaken.push(val);
                        break;
                    }
                    case "ifndef": {
                        boolean parent = allActive(active);
                        boolean val = parent && !macros.containsKey(word(rest));
                        active.push(val); anyTaken.push(val);
                        break;
                    }
                    case "elif": {
                        // parent state = everything above this #if group
                        if (!active.isEmpty()) active.pop();
                        boolean parent = allActive(active);
                        boolean taken = anyTaken.isEmpty() ? true : anyTaken.pop();
                        boolean val = parent && !taken && evalCondition(expand(rest)) != 0;
                        anyTaken.push(taken || val); active.push(val);
                        break;
                    }
                    case "else": {
                        if (!active.isEmpty()) active.pop();
                        boolean parent = allActive(active);
                        boolean taken = anyTaken.isEmpty() ? true : anyTaken.pop();
                        boolean val = parent && !taken;
                        anyTaken.push(taken || val); active.push(val);
                        break;
                    }
                    case "endif": {
                        if (!active.isEmpty()) { active.pop(); anyTaken.pop(); }
                        break;
                    }
                    default:                         // #pragma, #error, ... ignored
                        break;
                }
            } else {
                if (isActive) out.append(expand(line));
                out.append('\n');
            }
        }
        return out.toString();
    }

    private static boolean allActive(Deque<Boolean> active) {
        return active.stream().allMatch(Boolean::booleanValue);
    }

    // ---- #define ----------------------------------------------------

    private void defineMacro(String rest) {
        String name = word(rest);
        if (name.isEmpty()) return;
        String after = rest.substring(name.length());
        // C89: the macro is function-like only if '(' comes IMMEDIATELY after
        // the name -- "#define FOO (x)" (with a space) is an object-like macro.
        if (after.startsWith("(")) {               // function-like
            int close = matchParen(after, 0);
            List<String> params = new ArrayList<>();
            String inner = after.substring(1, close);
            for (String p : inner.split(",")) {
                p = p.trim();
                if (!p.isEmpty()) params.add(word(p));
            }
            String body = after.substring(close + 1).trim();
            macros.put(name, new Macro(name, params, body));
        } else {                                     // object-like
            macros.put(name, new Macro(name, null, after.stripLeading()));
        }
    }

    // ---- macro expansion --------------------------------------------

    private String expand(String line) {
        return expand(line, java.util.Collections.emptySet());
    }

    /**
     * Expand macros in `line`. `guard` holds macros currently being expanded;
     * a guarded macro is never expanded again inside its own expansion, which
     * keeps self-referential (#define A (A+1)) and mutually-referential macros
     * harmless while still allowing SQUARE(MAX) to rescan its result.
     */
    private String expand(String line, Set<String> guard) {
        StringBuilder out = new StringBuilder();
        int i = 0;
        while (i < line.length()) {
            char c = line.charAt(i);
            if (c == '"') {                          // copy string literals verbatim
                int j = i + 1;
                while (j < line.length()) {
                    if (line.charAt(j) == '\\') j += 2;
                    else if (line.charAt(j) == '"') { j++; break; }
                    else j++;
                }
                out.append(line, i, j);
                i = j;
            } else if (c == '\'' && (i == 0 || !Character.isDigit(line.charAt(i - 1)))) {
                // C char literal (skip Verilog sized literals like 8'hFF, 1'b0)
                int j = i + 1;
                while (j < line.length() && line.charAt(j) != '\n') {
                    if (line.charAt(j) == '\\') j += 2;
                    else if (line.charAt(j) == '\'') { j++; break; }
                    else j++;
                }
                if (j <= line.length() && j > i + 1 && line.charAt(j - 1) == '\'') {
                    out.append(line, i, j);
                    i = j;
                } else {
                    out.append(c);
                    i++;
                }
            } else if (isIdStart(c)) {
                int j = i;
                while (j < line.length() && isIdPart(line.charAt(j))) j++;
                String id = line.substring(i, j);
                Macro m = macros.get(id);
                if (m == null || guard.contains(id)) {
                    out.append(id);
                } else if (m.isFunc()) {
                    int k = j;
                    while (k < line.length() && Character.isWhitespace(line.charAt(k))) k++;
                    if (k < line.length() && line.charAt(k) == '(') {
                        int close = matchParen(line, k);
                        String[] args = splitArgs(line.substring(k + 1, close));
                        // expand arguments in the caller's context, then rescan
                        // the substituted body with this macro guarded
                        Set<String> ng = new HashSet<>(guard);
                        ng.add(id);
                        String[] rargs = new String[args.length];
                        for (int a = 0; a < args.length; a++) rargs[a] = expand(args[a], guard);
                        out.append(expand(substitute(m, rargs), ng));
                        i = close + 1;
                        continue;
                    }
                    out.append(id);                  // not a call; leave as-is
                } else {
                    Set<String> ng = new HashSet<>(guard);
                    ng.add(id);
                    out.append(expand(m.body, ng));  // result is rescanned
                }
                i = j;
            } else {
                out.append(c);
                i++;
            }
        }
        return out.toString();
    }

    private String substitute(Macro m, String[] args) {
        StringBuilder body = new StringBuilder();
        int i = 0;
        String b = m.body;
        while (i < b.length()) {
            char c = b.charAt(i);
            if (isIdStart(c)) {
                int j = i;
                while (j < b.length() && isIdPart(b.charAt(j))) j++;
                String id = b.substring(i, j);
                int idx = m.params.indexOf(id);
                if (idx >= 0) body.append(args[idx]);
                else body.append(id);
                i = j;
            } else {
                body.append(c);
                i++;
            }
        }
        return body.toString();
    }

    private static String[] splitArgs(String s) {
        List<String> args = new ArrayList<>();
        int depth = 0;
        StringBuilder cur = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '(') depth++;
            if (c == ')') depth--;
            if (c == ',' && depth == 0) {
                args.add(cur.toString().trim());
                cur.setLength(0);
            } else {
                cur.append(c);
            }
        }
        String last = cur.toString().trim();
        if (!last.isEmpty() || !args.isEmpty()) args.add(last);
        return args.toArray(new String[0]);
    }

    // ---- #if expression evaluation ----------------------------------

    private long evalCondition(String expr) {
        List<String> toks = tokenize(expr);
        return new CondEval(toks, macros).parse();
    }

    private static class CondEval {
        final List<String> t;
        final Map<String, Macro> macros;
        int p;
        CondEval(List<String> t, Map<String, Macro> macros) { this.t = t; this.macros = macros; }

        long parse() { long v = ternary(); return (p == t.size()) ? v : 0; }

        long ternary() {
            long cond = logicOr();
            if (p < t.size() && t.get(p).equals("?")) {
                p++;
                long a = ternary();
                if (p < t.size() && t.get(p).equals(":")) p++;
                long b = ternary();
                return cond != 0 ? a : b;
            }
            return cond;
        }
        long logicOr() {
            long v = logicAnd();
            while (p < t.size() && t.get(p).equals("||")) { p++; v = (logicAnd() != 0 || v != 0) ? 1 : 0; }
            return v;
        }
        long logicAnd() {
            long v = bOr();
            while (p < t.size() && t.get(p).equals("&&")) { p++; v = (bOr() != 0 && v != 0) ? 1 : 0; }
            return v;
        }
        long bOr() {
            long v = bXor();
            while (p < t.size() && t.get(p).equals("|")) { p++; v |= bXor(); }
            return v;
        }
        long bXor() {
            long v = bAnd();
            while (p < t.size() && t.get(p).equals("^")) { p++; v ^= bAnd(); }
            return v;
        }
        long bAnd() {
            long v = equality();
            while (p < t.size() && t.get(p).equals("&")) { p++; v &= equality(); }
            return v;
        }
        long equality() {
            long v = relational();
            while (p < t.size() && (t.get(p).equals("==") || t.get(p).equals("!="))) {
                String op = t.get(p++); long r = relational();
                v = op.equals("==") ? (v == r ? 1 : 0) : (v != r ? 1 : 0);
            }
            return v;
        }
        long relational() {
            long v = shift();
            while (p < t.size()) {
                String op = t.get(p);
                if (op.equals("<") || op.equals(">") || op.equals("<=") || op.equals(">=")) {
                    p++; long r = shift();
                    switch (op) {
                        case "<":  v = v <  r ? 1 : 0; break;
                        case ">":  v = v >  r ? 1 : 0; break;
                        case "<=": v = v <= r ? 1 : 0; break;
                        default:   v = v >= r ? 1 : 0; break;
                    }
                } else break;
            }
            return v;
        }
        long shift() {
            long v = add();
            while (p < t.size() && (t.get(p).equals("<<") || t.get(p).equals(">>"))) {
                String op = t.get(p++); long r = add();
                v = op.equals("<<") ? v << r : v >> r;
            }
            return v;
        }
        long add() {
            long v = mul();
            while (p < t.size() && (t.get(p).equals("+") || t.get(p).equals("-"))) {
                String op = t.get(p++); long r = mul();
                v = op.equals("+") ? v + r : v - r;
            }
            return v;
        }
        long mul() {
            long v = unary();
            while (p < t.size()) {
                String op = t.get(p);
                if (op.equals("*")) { p++; v *= unary(); }
                else if (op.equals("/")) { p++; long r = unary(); v = r == 0 ? 0 : v / r; }
                else if (op.equals("%")) { p++; long r = unary(); v = r == 0 ? 0 : v % r; }
                else break;
            }
            return v;
        }
        long unary() {
            if (p < t.size()) {
                String op = t.get(p);
                if (op.equals("!")) { p++; return unary() == 0 ? 1 : 0; }
                if (op.equals("~")) { p++; return ~unary(); }
                if (op.equals("-")) { p++; return -unary(); }
                if (op.equals("+")) { p++; return unary(); }
            }
            return primary();
        }
        long primary() {
            if (p >= t.size()) return 0;
            String tok = t.get(p++);
            if (tok.equals("(")) {
                long v = ternary();
                if (p < t.size() && t.get(p).equals(")")) p++;
                return v;
            }
            if (tok.equals("defined")) {
                if (p < t.size() && t.get(p).equals("(")) {
                    p++;
                    String n = t.get(p++);
                    if (p < t.size() && t.get(p).equals(")")) p++;
                    return macros.containsKey(n) ? 1 : 0;
                }
                if (p < t.size()) return macros.containsKey(t.get(p++)) ? 1 : 0;
                return 0;
            }
            if (tok.startsWith("'") && tok.length() >= 2) return tok.charAt(1);
            if (tok.startsWith("0x") || tok.startsWith("0X")) {
                return Long.parseLong(tok.substring(2), 16);
            }
            if (tok.matches("[0-9]+")) return Long.parseLong(tok);
            return 0;                              // unknown identifiers are 0
        }
    }

    // ---- low-level helpers -------------------------------------------

    /** Join lines that end with a backslash (line splicing). */
    private static String splice(String text) {
        return text.replace("\\\r\n", "").replace("\\\n", "");
    }

    /** Remove line and block comments (string/char aware), preserving newlines. */
    private static String stripComments(String text) {
        StringBuilder out = new StringBuilder();
        int i = 0, n = text.length();
        while (i < n) {
            char c = text.charAt(i);
            if (c == '"') {
                int j = i + 1;
                while (j < n) {
                    if (text.charAt(j) == '\\') j += 2;
                    else if (text.charAt(j) == '"') { j++; break; }
                    else j++;
                }
                out.append(text, i, j); i = j;
            } else if (c == '\'' && (i == 0 || !Character.isDigit(text.charAt(i - 1)))) {
                // C char literal (do not consume Verilog sized literals like 8'hFF)
                int j = i + 1;
                while (j < n && text.charAt(j) != '\n') {
                    if (text.charAt(j) == '\\') j += 2;
                    else if (text.charAt(j) == '\'') { j++; break; }
                    else j++;
                }
                if (j <= n && j > i + 1 && text.charAt(j - 1) == '\'') {
                    out.append(text, i, j); i = j;
                } else {
                    out.append(c); i++;
                }
            } else if (c == '/' && i + 1 < n && text.charAt(i + 1) == '/') {
                while (i < n && text.charAt(i) != '\n') i++;
            } else if (c == '/' && i + 1 < n && text.charAt(i + 1) == '*') {
                i += 2;
                while (i + 1 < n && !(text.charAt(i) == '*' && text.charAt(i + 1) == '/')) {
                    if (text.charAt(i) == '\n') out.append('\n');  // keep line count
                    i++;
                }
                i += 2;
            } else {
                out.append(c); i++;
            }
        }
        return out.toString();
    }

    private static String word(String s) {
        int i = 0;
        while (i < s.length() && isIdPart(s.charAt(i))) i++;
        return s.substring(0, i);
    }

    private static int matchParen(String s, int open) {
        int depth = 0;
        for (int i = open; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '(') depth++;
            else if (c == ')') { depth--; if (depth == 0) return i; }
        }
        return s.length() - 1;
    }

    private static List<String> tokenize(String s) {
        List<String> toks = new ArrayList<>();
        int i = 0;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (Character.isWhitespace(c)) { i++; continue; }
            if (isIdStart(c)) {
                int j = i;
                while (j < s.length() && isIdPart(s.charAt(j))) j++;
                toks.add(s.substring(i, j)); i = j;
            } else if (Character.isDigit(c)) {
                int j = i;
                while (j < s.length() && (Character.isLetterOrDigit(s.charAt(j)) || s.charAt(j) == '.')) j++;
                toks.add(s.substring(i, j)); i = j;
            } else if (c == '\'' ) {
                int j = i + 1;
                while (j < s.length()) {
                    if (s.charAt(j) == '\\') j += 2;
                    else if (s.charAt(j) == '\'') { j++; break; }
                    else j++;
                }
                toks.add(s.substring(i, j)); i = j;
            } else {
                // multi-character operators
                String two = (i + 1 < s.length()) ? s.substring(i, i + 2) : "";
                if (two.equals("==") || two.equals("!=") || two.equals("<=") || two.equals(">=")
                        || two.equals("&&") || two.equals("||") || two.equals("<<") || two.equals(">>")) {
                    toks.add(two); i += 2;
                } else {
                    toks.add(String.valueOf(c)); i++;
                }
            }
        }
        return toks;
    }

    private static boolean isIdStart(char c) {
        return Character.isLetter(c) || c == '_';
    }
    private static boolean isIdPart(char c) {
        return Character.isLetterOrDigit(c) || c == '_';
    }
}