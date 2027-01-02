package com.cmini;

import org.antlr.v4.runtime.BaseErrorListener;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.RecognitionException;
import org.antlr.v4.runtime.Recognizer;
import org.antlr.v4.runtime.Token;

import java.io.FileOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;

/**
 * cmini -- a tiny C89 compiler.
 *
 *   java com.cmini.Main input.c output
 *
 * Runs a small preprocessor (#define/#ifdef/...), parses the result with
 * ANTLR, emits x86-64 machine code plus a data segment, and wraps both in
 * a static ELF64 executable for Linux.
 */
public class Main {

    public static void main(String[] args) throws Exception {
        boolean hlsMode = false;
        boolean icesugar = false;
        String topFunc = null;
        java.util.List<String> pos = new java.util.ArrayList<>();

        for (int i = 0; i < args.length; i++) {
            String a = args[i];
            if ("--hls".equals(a)) {
                hlsMode = true;
            } else if ("--icesugar".equals(a)) {
                hlsMode = true;
                icesugar = true;
            } else if ("--top".equals(a) && i + 1 < args.length) {
                topFunc = args[++i];
            } else {
                pos.add(a);
            }
        }

        if (pos.isEmpty()) {
            System.err.println("usage: cmini [--hls [--icesugar] [--top <func>]] <input.c> [output]");
            System.exit(2);
        }
        Path input = Path.of(pos.get(0));
        String outName = (pos.size() >= 2) ? pos.get(1) : (hlsMode ? "out.v" : "a.out");

        // ---- preprocess (macros, conditionals, #include "...") ----
        String src = Preprocessor.process(input, hlsMode);

        // ---- isolate embedded __rtl { ... } bodies before C89 lexing ----
        src = wrapRtlBlocks(src);

        // ---- lex & parse ----
        CLexer lexer = new CLexer(CharStreams.fromString(src));
        lexer.removeErrorListeners();
        lexer.addErrorListener(new ThrowingErrorListener());
        CommonTokenStream tokens = new CommonTokenStream(lexer);
        tokens.fill();

        // retag uses of typedef names as TYPEDEF_ID so the parser can tell
        // type positions from declarator positions (see C.g4 header note)
        retagTypedefUses(tokens.getTokens());

        CParser parser = new CParser(tokens);
        parser.removeErrorListeners();
        parser.addErrorListener(new ThrowingErrorListener());

        CParser.ProgramContext tree = parser.program();

        // ---- HLS Verilog backend ----
        if (hlsMode) {
            HlsGenerator hls = new HlsGenerator();
            HlsGenerator.HlsResult res = hls.generate(tree, topFunc, icesugar);
            Path outPath = Path.of(outName);
            Files.writeString(outPath, res.verilog);
            System.out.println("synthesized " + input + " -> " + outPath
                    + " (top module: " + res.topModule + ")");
            if (res.lpf != null) {
                String lpfName = outName.endsWith(".v")
                        ? outName.substring(0, outName.length() - 2) + ".lpf"
                        : outName + ".lpf";
                Files.writeString(Path.of(lpfName), res.lpf);
                System.out.println("wrote iCESugar-Pro constraints -> " + lpfName);
            }
            return;
        }

        // ---- x86-64 code generation ----
        CodeGenerator gen = new CodeGenerator();
        CodeGenerator.Result result = gen.generate(tree);

        // ---- write ELF ----
        try (FileOutputStream out = new FileOutputStream(outName)) {
            ELFWriter.write(out, 0x400000L, result.entryOffset, result.code, result.data);
        } catch (java.io.IOException e) {
            System.err.println("cmini: cannot write output '" + outName + "': "
                    + e.getMessage() + (Files.isDirectory(Path.of(outName))
                    ? " (a directory of that name exists; pick another output name)" : ""));
            System.exit(1);
        }
        try {
            Files.setPosixFilePermissions(Path.of(outName),
                    PosixFilePermissions.fromString("rwxr-xr-x"));
        } catch (UnsupportedOperationException ignored) {
            // non-POSIX filesystem; ignore
        }

        System.out.println("compiled " + input + " -> " + outName
                + " (" + result.code.length + " bytes of code, "
                + result.data.length + " bytes of data)");
    }

    /** Turn ANTLR syntax errors into a clean exception instead of a stack trace. */
    static class ThrowingErrorListener extends BaseErrorListener {
        @Override
        public void syntaxError(Recognizer<?, ?> recognizer, Object offendingSymbol,
                                int line, int charPositionInLine, String msg,
                                RecognitionException e) {
            throw new RuntimeException("syntax error at line " + line + ":"
                    + charPositionInLine + " " + msg);
        }
    }

    /**
     * Two-pass retagging of ID tokens:
     *
     *  pass 1 -- find every `typedef ... ;` span and the indices of the
     *            identifiers it *declares* (depth-0, brace-depth-0, not a
     *            struct/union/enum tag, followed by ; , [ ( or )).
     *  pass 2 -- retag every other occurrence of a typedef name as
     *            TYPEDEF_ID, so the parser treats it as a type specifier.
     *
     * This makes  int a;  (a = declarator),  T x;  (T = spec, x =
     * declarator) and  typedef int T;  (T = declarator) all unambiguous.
     */
    private static void retagTypedefUses(java.util.List<Token> tokens) {
        java.util.Set<String> names = new java.util.HashSet<>();
        java.util.Set<Integer> declareIdx = new java.util.HashSet<>();

        for (int i = 0; i < tokens.size(); i++) {
            Token t = tokens.get(i);
            // 'typedef' is an ANTLR-generated keyword token (not ID), so match
            // on text over the default channel rather than requiring ID type.
            if (t.getChannel() != Token.DEFAULT_CHANNEL) continue;
            if (!t.getText().equals("typedef")) continue;

            // end of the typedef span: the ';' at depth 0
            int depth = 0, braces = 0;
            int j = i + 1;
            for (; j < tokens.size(); j++) {
                Token u = tokens.get(j);
                if (u.getChannel() != Token.DEFAULT_CHANNEL) continue;
                String s = u.getText();
                if (s.equals("(") || s.equals("[")) depth++;
                else if (s.equals(")") || s.equals("]")) depth--;
                else if (s.equals("{")) braces++;
                else if (s.equals("}")) braces--;
                else if (s.equals(";") && depth == 0 && braces == 0) break;
            }

            // identifiers declared by this typedef
            braces = 0;
            for (int k = i + 1; k < j && k < tokens.size(); k++) {
                Token u = tokens.get(k);
                if (u.getChannel() != Token.DEFAULT_CHANNEL) continue;
                String s = u.getText();
                if (s.equals("{")) { braces++; continue; }
                if (s.equals("}")) { braces--; continue; }
                if (braces != 0 || u.getType() != CParser.ID) continue;
                String pv = prevText(tokens, k - 1);
                if (pv != null && (pv.equals("struct") || pv.equals("union")
                        || pv.equals("enum"))) continue;               // tag
                String nx = nextText(tokens, k + 1);
                if (nx != null && (nx.equals(";") || nx.equals(",")
                        || nx.equals("[") || nx.equals("(") || nx.equals(")"))) {
                    names.add(u.getText());
                    declareIdx.add(k);
                }
            }
            i = j;
        }

        // pass 2: retag uses
        for (int k = 0; k < tokens.size(); k++) {
            Token u = tokens.get(k);
            if (u.getChannel() != Token.DEFAULT_CHANNEL || u.getType() != CParser.ID) continue;
            if (!names.contains(u.getText())) continue;
            if (declareIdx.contains(k)) continue;                     // declared here
            String pv = prevText(tokens, k - 1);
            if (pv != null && (pv.equals("struct") || pv.equals("union")
                    || pv.equals("enum"))) continue;                   // tag
            ((org.antlr.v4.runtime.CommonToken) u).setType(CParser.TYPEDEF_ID);
        }
    }

    private static String nextText(java.util.List<Token> tokens, int from) {
        for (int k = from; k < tokens.size(); k++) {
            if (tokens.get(k).getChannel() == Token.DEFAULT_CHANNEL) {
                return tokens.get(k).getText();
            }
        }
        return null;
    }

    /**
     * Pre-lexer isolation of embedded __rtl { ... } blocks.
     *
     * Wraps the balanced-brace Verilog body following `__rtl [timing]` in
     * @@RTL_BEGIN@@ ... @@RTL_END@@ so ANTLR lexes it as a single RTL_BODY
     * token without colliding with C89 tokens (e.g. `<=`, `8'hFF`, `@(posedge clk)`).
     * Newlines inside the block are preserved verbatim so line numbers remain exact.
     */
    private static String wrapRtlBlocks(String src) {
        if (!src.contains("__rtl")) return src;
        StringBuilder out = new StringBuilder(src.length() + 64);
        int i = 0, n = src.length();
        while (i < n) {
            char c = src.charAt(i);
            // Skip C string literals
            if (c == '"') {
                int j = i + 1;
                while (j < n) {
                    if (src.charAt(j) == '\\') j += 2;
                    else if (src.charAt(j) == '"') { j++; break; }
                    else j++;
                }
                out.append(src, i, j);
                i = j;
                continue;
            }
            // Detect keyword __rtl at identifier boundary
            if (src.startsWith("__rtl", i)
                    && (i == 0 || !isIdentChar(src.charAt(i - 1)))
                    && (i + 5 >= n || !isIdentChar(src.charAt(i + 5)))) {
                // Find the opening '{' of the RTL body (after optional combinational/latency(N)/handshake)
                int k = i + 5;
                while (k < n && src.charAt(k) != '{' && src.charAt(k) != ';') k++;
                if (k < n && src.charAt(k) == '{') {
                    out.append(src, i, k);
                    int close = findMatchingBrace(src, k);
                    out.append("@@RTL_BEGIN@@");
                    out.append(src, k, close + 1);
                    out.append("@@RTL_END@@");
                    i = close + 1;
                    continue;
                }
            }
            out.append(c);
            i++;
        }
        return out.toString();
    }

    private static int findMatchingBrace(String s, int openIdx) {
        int depth = 0, n = s.length();
        for (int i = openIdx; i < n; i++) {
            char c = s.charAt(i);
            if (c == '"') {
                i++;
                while (i < n) {
                    if (s.charAt(i) == '\\') i += 2;
                    else if (s.charAt(i) == '"') break;
                    else i++;
                }
            } else if (c == '/' && i + 1 < n && s.charAt(i + 1) == '/') {
                while (i < n && s.charAt(i) != '\n') i++;
            } else if (c == '/' && i + 1 < n && s.charAt(i + 1) == '*') {
                i += 2;
                while (i + 1 < n && !(s.charAt(i) == '*' && s.charAt(i + 1) == '/')) i++;
                i++;
            } else if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) return i;
            }
        }
        throw new RuntimeException("unterminated __rtl { ... } block");
    }

    private static boolean isIdentChar(char c) {
        return Character.isLetterOrDigit(c) || c == '_';
    }

    private static String prevText(java.util.List<Token> tokens, int from) {
        for (int k = from; k >= 0; k--) {
            if (tokens.get(k).getChannel() == Token.DEFAULT_CHANNEL) {
                return tokens.get(k).getText();
            }
        }
        return null;
    }
}