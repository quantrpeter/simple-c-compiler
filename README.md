# cmini — a tiny C compiler (Maven + Java + ANTLR → ELF)

`cmini` parses a small subset of C with an ANTLR grammar, emits raw x86-64
machine code, and wraps it in a static **ELF64** executable for Linux. No
external assembler or linker is involved — the Java program writes the bytes.

## Build

```bash
mvn compile
```

## Compile & run a C program

```bash
# compile test.c -> an executable named "test"
mvn -q exec:java -Dexec.args="test.c test"

# run it
./test
```

`exec.args` is `<input.c> [output]` (output defaults to `a.out`). The produced
file is marked executable.

## Supported C subset

- `int` functions (with `int` parameters) and recursion
- `int` local variables, assignment (`=`, `+=`, `-=`, `*=`, `/=`)
- arithmetic `+ - * / %` with correct precedence, unary `-`
- comparisons `< > <= >= == !=`
- logical `&& || !` (short-circuit)
- `if` / `else`, `while`, `break`, `continue`, `return`
- function calls with `int` arguments
- `printf("%d\n", expr)` — prints the integer argument (newline if the format
  contains `\n`). It is a compiler builtin; no libc is linked.

Not supported: pointers, arrays, strings (beyond the printf format), `float`,
`struct`, global variables, `for`, `do-while`, etc.

## How it works

```
test.c
  │  ANTLR (C.g4)                src/main/antlr4/com/cmini/C.g4
  ▼
parse tree
  │  CodeGenerator (visitor)     src/main/java/com/cmini/CodeGenerator.java
  ▼                              emits x86-64 via Assembler.java
machine code bytes
  │  ELFWriter                   src/main/java/com/cmini/ELFWriter.java
  ▼
static ELF64 executable
```

- **`C.g4`** — the grammar (lexer + parser).
- **`CodeGenerator.java`** — walks the parse tree and emits machine code.
  Expressions evaluate into `eax`; locals live at `[rbp-n]`; arguments are
  pushed as 8-byte registers and read above `rbp`.
- **`Assembler.java`** — a growable byte buffer with label/patch support for
  jumps and calls.
- **`ELFWriter.java`** — writes a minimal ELF64 header + one `PT_LOAD` segment
  containing the code. Entry point is a small `_start` stub that calls `main`
  and then exits with its return value.
- Printing is done with a hand-encoded `rt_print_int` runtime routine that uses
  the `write` syscall (no libc).

## Files

```
pom.xml
src/main/antlr4/com/cmini/C.g4
src/main/java/com/cmini/Main.java
src/main/java/com/cmini/CodeGenerator.java
src/main/java/com/cmini/Assembler.java
src/main/java/com/cmini/ELFWriter.java
test.c, test2.c        example programs
```