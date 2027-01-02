# cmini — a tiny C89 & HLS compiler (Java + Maven + ANTLR → x86-64 ELF64 / Verilog-2001)

`cmini` compiles a practical subset of **C89 (ANSI C)** either:

1. Directly to **x86-64 machine code** wrapped in a static **ELF64** Linux executable (no external assembler, linker, or libc), or
2. In **`--hls` mode**, to synthesizable **IEEE 1364-2001 Verilog** with **first-class embedded `__rtl` blocks** inside C89 source code, targeting the open-source **iCESugar-Pro (Lattice ECP5-25F)** toolchain (`yosys` + `nextpnr-ecp5` + `ecppack` + `icesprog`).

```
                  ┌─► CodeGenerator ──► ELFWriter ──► foo (x86-64 ELF64)
foo.c ─► Preproc ─┼─► ANTLR (C.g4)
                  └─► HlsGenerator (--hls) ──► foo.v (+ .lpf) ──► yosys ──► nextpnr-ecp5 ──► ecppack ──► foo.bit
```

## Build

```bash
mvn compile            # regenerates the parser from C.g4 and compiles everything
mvn package            # additionally produces the executable fat jar target/cmini.jar
                       # (bundles the ANTLR runtime -- runnable anywhere with java -jar)
```

Requires: JDK 17+ (built and tested on OpenJDK 25), Maven 3.8+, x86-64 Linux
(the emitted binaries are Linux/x86-64 ELF64).

## Compile & run a C program

```bash
# build the compiler jar once
mvn -q package

# compile test.c into an executable named "hello" (output defaults to a.out).
# Note: don't name the output "test" -- that name is the test suite directory.
java -jar target/cmini.jar test.c hello

# run it
./hello
```

Alternatives (no jar needed):

```bash
mvn -q exec:java -Dexec.args="test.c hello"
./hello
```

```bash
# classpath directly (faster than Maven per run)
mvn -q dependency:build-classpath -Dmdep.outputFile=/tmp/cp.txt
java -cp "target/classes:$(cat /tmp/cp.txt)" com.cmini.Main test.c hello
./hello
```

## High-Level Synthesis (HLS) & Embedded `__rtl` (iCESugar-Pro)

In `--hls` mode, `cmini` defines `__HLS__` and lets you embed synthesizable Verilog-2001 directly inside C89 functions using `__rtl`:

```c
unsigned char bitrev_xor(unsigned char x, unsigned char mask) {
    unsigned char y = 0;
#ifdef __HLS__
    __rtl combinational {
        wire [7:0] rev = {x[0], x[1], x[2], x[3],
                          x[4], x[5], x[6], x[7]};
        assign y = rev ^ mask;
    } : "=y"(y) : "x"(x), "mask"(mask);
#else
    /* pure C89 fallback for software testing */
#endif
    return y;
}
```

Supported timing contracts: `combinational`, `latency(N)`, and `handshake`.

### Run the small iCESugar-Pro example

```bash
# 1. Build the compiler fat jar once
mvn -q package

# 2. Synthesize C89 + embedded __rtl -> Verilog + iCESugar-Pro .lpf constraints
cd examples/icesugar_bitrev
java -jar ../../target/cmini.jar --hls --icesugar --top bitrev_xor bitrev_demo.c bitrev_demo.v

# 3. Simulate with Icarus Verilog (verifies all test vectors)
make sim

# 4. Synthesize & build the ECP5-25F bitstream (requires yosys, nextpnr-ecp5, ecppack)
make bit

# 5. Flash to an iCESugar-Pro board (requires icesprog)
make flash
```

You can also lint the generated Verilog with `verilator --lint-only bitrev_demo.v` or inspect ECP5 resource utilization with:

```bash
yosys -p "read_verilog bitrev_demo.v; synth_ecp5 -top icesugar_pro_top; stat"
```

## Test suite

```bash
test/c89/run.sh
```

Compiles every `test/c89/NN_name.c`, runs it, and diffs its stdout against
`test/c89/NN_name.expected`. The suite covers types, unsigned arithmetic,
arrays (1-D and 2-D), pointers, structs, unions, enums, typedefs, all control
statements, switch/goto, the full operator set, casts, the preprocessor,
strings, globals/statics, the printf builtin, functions/recursion, storage
classes, a larger mixed program, and `#include "..."`.

## Project layout

```
pom.xml                                  Maven build (ANTLR + exec + shade plugins; `mvn package` -> target/cmini.jar)
src/main/antlr4/com/cmini/C.g4           C89 grammar (lexer + parser rules)
src/main/java/com/cmini/
    Main.java            driver: preprocess → parse → codegen → ELF
    Preprocessor.java    #define/#undef, #if/#ifdef/#ifndef/#elif/#else/#endif,
                         #include "...", comments, line splicing, macro expansion
    Type.java            type model (kind, size, signedness, pointee/element links)
    Aggregate.java       struct/union member layout with natural alignment
    CodeGenerator.java   two-pass semantic + x86-64 code generation (~2200 lines)
    HlsGenerator.java    HLS backend: C89 + embedded __rtl → Verilog-2001 + iCESugar-Pro .lpf
    Assembler.java       growable byte buffer: ~80 hand-encoded instruction
                         helpers, labels, patchable immediates
    ELFWriter.java       minimal ELF64 writer (one RWX PT_LOAD: code + data)
examples/icesugar_bitrev/  small C89 + embedded __rtl HLS example & Makefile
paper/                   LaTeX research paper (main.tex, references.bib, Makefile)
test.c, test2.c         small regression programs
test/c89/               C89 conformance test suite + runner
```

## Compiler design

### Pipeline

1. **Preprocessor** (`Preprocessor.java`) — a single left-to-right pass:
   * `#define` object-like and function-like macros (argument substitution,
     nested parentheses in arguments), `#undef`.
   * `#include "file"` (recursive, resolved relative to the including file,
     depth ≤ 16). `#include <...>` is ignored — there is no libc.
   * Conditional compilation: `#if / #ifdef / #ifndef / #elif / #else /
     #endif` with a full C expression evaluator (`defined`, arithmetic,
     comparisons, logical operators, ternary). Inactive branches are skipped
     but still line-numbered.
   * `//` and `/* */` comment stripping (string/char aware) and backslash
     line splicing; line numbers are preserved so error messages match.
   * Macro expansion is a single pass; expansion results are **not**
     re-expanded (self-referential macros are harmless).

2. **Parser** (`C.g4`) — a complete C89 grammar: all declaration specifiers
   (`char/short/int/long`, `signed/unsigned`, `const/static/extern/register/
   auto`, `typedef`, `struct`, `union`, `enum`), declarators (pointers,
   arrays, functions), every statement (`if/else`, `while`, `do-while`,
   `for`, `switch/case/default`, `goto` + labels, `break/continue`,
   `return`, compound, expression, null), and every expression (all binary/
   unary operators, `++/--`, casts, `sizeof`, comma, conditional, all ten
   assignment operators, calls, subscripting, `.` and `->`).

   *Typedef disambiguation:* C grammar is ambiguous between
   `typedef-name declarator` and `expression` positions (the classic
   `T *x;` vs `a * b;` problem). `cmini` solves it with a **token retagging
   pre-pass** in `Main`: a lexical scan finds every `typedef ... ;` span and
   the names it declares; all *other* occurrences of those names are retyped
   from `ID` to a dedicated `TYPEDEF_ID` token before parsing. The grammar
   then has no ambiguity: `TYPEDEF_ID` can only be a type specifier, `ID`
   only a declarator/expression.

3. **Code generator** (`CodeGenerator.java`) — two passes over the parse
   tree:
   * *Semantic pass*: collects typedefs, struct/union layouts (with natural
     alignment), enum constants, function signatures (including prototypes),
     and global variables; writes global initializers (which must be
     constant expressions in C89) straight into the data segment.
   * *Codegen pass*: emits function bodies, evaluating expressions with full
     type information.

### Value representation & calling convention

* Integer-like values (`char/short/int/long/enum`) live 32-bit in **`eax`**;
  pointers live 64-bit in **`rax`**. Loads/stores of narrower types use
  `movsx`/`movzx` so C's sign/zero-extension rules hold.
* An lvalue's address is computed into **`rdi`**; loads and stores go
  through `[rdi]`. Temporaries are spilled with `push`/`pop`.
* Arguments are pushed left-to-right as 8-byte `push rax`; the callee reads
  argument *i* at `[rbp + 16 + 8*(n-1-i)]`; the caller cleans up with
  `add rsp, 8*n`. Locals live at `[rbp - off]` (offsets start at 8 and grow,
  16-byte-aligned frame). Every function ends with `leave; ret`; a
  fall-through `main` returns 0.
* `_start` (the ELF entry) calls `main`, then exits with its return value via
  the `exit` syscall (60).

### Data segment & ELF layout

Globals, statics (including static locals), and string literals live in a
data segment appended after the code in a single **RWX `PT_LOAD`** segment
(loaded at 0x400000; the ELF header is 120 bytes... more precisely the
program header table sits between, and `dataBase = 0x400000 + 120 + codeLen`).
References to data are emitted as reserved 32-bit immediates that are patched
once the final code length is known; pointer initializers that reference
string literals use 64-bit relocations patched the same way.

Static locals with initializers are baked into the data segment at compile
time (C89 requires constant initializers), so they are initialized exactly
once — matching C semantics even when the function runs repeatedly.

### printf builtin

`printf` is a compiler builtin (no libc). The format string must be a string
literal; the compiler parses it at compile time, evaluates the value
arguments, pushes them, and emits calls to hand-encoded runtime helpers that
use the `write` syscall:

| conversion | helper          | notes                          |
|------------|-----------------|--------------------------------|
| `%d` `%i`  | `rt_print_int`  | signed 32-bit                  |
| `%u`       | `rt_print_uint` | unsigned 32-bit                |
| `%x` `%X`  | `rt_print_hex`  | lowercase / uppercase          |
| `%o`       | `rt_print_oct`  | octal                          |
| `%c`       | `rt_print_char` | single character               |
| `%s`       | `rt_print_str`  | NUL-terminated string pointer  |
| `%%`       | —               | literal percent                |

Flags, field width, precision, and the `l`/`h` length modifiers are accepted
and ignored; `%f`, `%*`, and `.%.` precision are rejected. Literal text
between conversions is emitted as interned string literals.

### Assembler

`Assembler.java` is a growable byte buffer (~80 helpers) with:
label definition/reference and resolution, patchable 32-bit immediates
(`mov edi/esi/eax, imm32` with a returned patch position), `[rbp±d]`,
`[rsp+d]`, `[rdi]`, and absolute-disp32 memory operands, plus the full
instruction set the generator needs (mov/movsx/movzx, add/sub/imul/idiv/div,
shifts by `cl`, setcc, cqo/cdq, rep movsb, syscall, ...).

## Supported C89 features

* All integer types: `char`, `signed/unsigned char`, `short`, `int`, `long`,
  with their usual sizes (`long` is 32-bit — see limitations), arithmetic,
  conversions, and C's integer promotion rules.
* Arrays: 1-D and multi-dimensional, with and without initializers, decay to
  pointers, `sizeof`.
* Pointers: arithmetic (+/- int, pointer difference), dereferencing,
  subscripting, comparison, assignment, `&`/`*`, arrays as function
  parameters.
* `struct` / `union` / `enum` / `typedef` (scalars, pointers, arrays,
  aggregates, self-referential structs), member access `.` / `->`, nested
  definitions, natural alignment.
* All statements: `if/else`, `while`, `do-while`, `for` (also the C99-style
  declaration in the init clause), `switch/case/default` with fall-through,
  `goto` + labels, `break`, `continue`, `return`, blocks.
* All expressions and operators: arithmetic, bitwise, shifts, comparisons,
  logical (short-circuit), `?:`, comma, all ten compound assignments,
  prefix/postfix `++/--`, casts, `sizeof` (type and expression forms),
  function calls, recursion, prototypes.
* Storage classes: `static` (globals and locals, correct once-only
  initialization), `extern` (accepted), `register`/`auto`/`const`/`volatile`
  (accepted, ignored).
* Preprocessor: object/function-like macros, `#undef`, conditional
  compilation with expression evaluation, `#include "..."`, comments, line
  continuation.
* String literals with escape sequences (`\n \t \r \\ \" \' \a \b \f \v \0`,
  octal, `\x` hex), char literals, string initialization of arrays and
  pointers.

## Limitations (deliberate simplifications)

* **No floating point** (`float`/`double` rejected with a clear error).
* `long` is 4 bytes (same as `int`); no `long long`, no `size_t`/`ptrdiff_t`
  typedefs, no `<stdint.h>` types.
* **No libc**: no `printf` from a library (builtin only), no `malloc`, no
  string functions — programs must be self-contained. `#include <...>` is
  ignored.
* No function pointers; no passing or returning structs/unions by value
  (use pointers); no struct assignment (`s1 = s2;`); no bit-fields.
* No K&R-style function definitions; no implicit `int` (every function needs
  an explicit return type); no variable-length arrays; no `register`
  optimization.
* `sizeof` with an abstract array declarator supports one dimension
  (`sizeof(int[5])` yes, `sizeof(int[2][3])` no).
* The `printf` builtin ignores width/precision/flags and does not support
  `%f`, `%*`, or `.*`.
* A statement like `a * b;` (bare multiplication) parses as a declaration
  unless `a`/`b` are known non-typedefs — the retagging pre-pass resolves the
  common cases; genuinely ambiguous legacy code is rejected.
* No optimization whatsoever: every expression is evaluated straightforwardly
  (this is a teaching compiler, not a production one).

## How the pieces fit (quick tour)

* **`Main.java`** — reads the file, runs the preprocessor, lexes, retags
  typedef-name tokens, parses, generates, writes the ELF, marks it
  executable. ANTLR syntax errors are reported as `syntax error at line L:C
  ...`; semantic errors as `cmini: ...`.
* **`CodeGenerator.java`** — `semanticPass()` resolves all types first
  (typedefs, aggregates, enums, function signatures, globals + constant
  initializers); `generate()` then emits `_start`, every function body, and
  the runtime helpers, and finally patches data references.
* **`Type.java` / `Aggregate.java`** — the type model: sizes, signedness,
  pointee/element links, and struct/union member layout with natural
  alignment (`alignOf`/`layout`).
* **`ELFWriter.java`** — 64-bit ELF header + one program header + code and
  data bytes in a single RWX segment; entry point offset passed in by the
  generator.

## Debugging tip

The emitted binaries are plain ELF64; disassemble with:

```bash
dd if=./test of=/tmp/code.bin bs=1 skip=120
objdump -D -b binary -m i386:x86-64 --adjust-vma=0x400078 /tmp/code.bin
```