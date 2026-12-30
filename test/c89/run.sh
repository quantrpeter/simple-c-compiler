#!/bin/sh
# run.sh -- build cmini and run the whole C89 test suite.
#
# Each test/c89/NN_name.c is compiled to a static ELF64 binary, executed,
# and its stdout is compared against test/c89/NN_name.expected.
#
# Usage:  test/c89/run.sh
set -u
cd "$(dirname "$0")/../.." || exit 1

# ---- build the compiler ----
if ! mvn -q compile 2>/dev/null; then
    echo "compiler build failed"
    exit 1
fi
CPFILE=$(mktemp)
mvn -q dependency:build-classpath -Dmdep.outputFile="$CPFILE" >/dev/null 2>&1
CP="target/classes:$(cat "$CPFILE")"
rm -f "$CPFILE"

OUTDIR=$(mktemp -d)
trap 'rm -rf "$OUTDIR"' EXIT

PASS=0
FAIL=0
for src in test/c89/*.c; do
    name=$(basename "$src" .c)
    exp="test/c89/$name.expected"
    bin="$OUTDIR/$name"

    if ! java -cp "$CP" com.cmini.Main "$src" "$bin" >"$OUTDIR/$name.clog" 2>&1; then
        echo "FAIL $name (compile error)"
        grep -v "Picked up" "$OUTDIR/$name.clog" | head -3 | sed 's/^/    /'
        FAIL=$((FAIL + 1))
        continue
    fi
    if ! timeout 10 "$bin" >"$OUTDIR/$name.out" 2>&1; then
        echo "FAIL $name (runtime error/timeout, exit $?)"
        FAIL=$((FAIL + 1))
        continue
    fi
    if diff -u "$exp" "$OUTDIR/$name.out" >"$OUTDIR/$name.diff" 2>&1; then
        echo "PASS $name"
        PASS=$((PASS + 1))
    else
        echo "FAIL $name (output mismatch)"
        head -20 "$OUTDIR/$name.diff" | sed 's/^/    /'
        FAIL=$((FAIL + 1))
    fi
done

echo "----------------------------------------"
echo "$PASS passed, $FAIL failed"
[ "$FAIL" -eq 0 ]