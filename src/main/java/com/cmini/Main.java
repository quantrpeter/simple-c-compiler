package com.cmini;

import org.antlr.v4.runtime.BaseErrorListener;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.RecognitionException;
import org.antlr.v4.runtime.Recognizer;

import java.io.FileOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;

/**
 * cmini -- a tiny C compiler.
 *
 *   java com.cmini.Main input.c output
 *
 * Parses a small subset of C with ANTLR, emits x86-64 machine code and
 * wraps it in a static ELF64 executable for Linux.
 */
public class Main {

    public static void main(String[] args) throws Exception {
        if (args.length < 1) {
            System.err.println("usage: cmini <input.c> [output]");
            System.exit(2);
        }
        Path input = Path.of(args[0]);
        String outName = (args.length >= 2) ? args[1] : "a.out";

        // ---- lex & parse ----
        CLexer lexer = new CLexer(CharStreams.fromPath(input));
        lexer.removeErrorListeners();
        lexer.addErrorListener(new ThrowingErrorListener());
        CParser parser = new CParser(new CommonTokenStream(lexer));
        parser.removeErrorListeners();
        parser.addErrorListener(new ThrowingErrorListener());

        CParser.ProgramContext tree = parser.program();

        // ---- code generation ----
        CodeGenerator gen = new CodeGenerator();
        CodeGenerator.Result result = gen.generate(tree);

        // ---- write ELF ----
        try (FileOutputStream out = new FileOutputStream(outName)) {
            ELFWriter.write(out, 0x400000L, result.entryOffset, result.code);
        }
        try {
            Files.setPosixFilePermissions(Path.of(outName),
                    PosixFilePermissions.fromString("rwxr-xr-x"));
        } catch (UnsupportedOperationException ignored) {
            // non-POSIX filesystem; ignore
        }

        System.out.println("compiled " + input + " -> " + outName
                + " (" + result.code.length + " bytes of code)");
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
}