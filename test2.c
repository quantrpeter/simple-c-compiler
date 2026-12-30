// test2.c -- more coverage
int fib(int n) {
    if (n < 2) {
        return n;
    }
    return fib(n - 1) + fib(n - 2);
}

int main() {
    // arithmetic precedence + negative numbers
    int a = 20 - 4 * 3;       // 20 - 12 = 8
    printf("%d\n", a);

    int b = 100 / 7;          // 14
    printf("%d\n", b);
    int c = 100 % 7;          // 2
    printf("%d\n", c);

    int d = -5 + 3;           // -2
    printf("%d\n", d);

    // logical operators
    int e = 1;
    int f = 0;
    if (e && !f) {
        printf("%d\n", 111);  // 111
    }
    if (e || f) {
        printf("%d\n", 222);  // 222
    }

    // comparisons
    if (5 >= 5) { printf("%d\n", 333); }   // 333
    if (5 != 5) { printf("%d\n", 444); }   // (skipped)
    if (3 < 4)  { printf("%d\n", 555); }   // 555

    // recursion
    printf("%d\n", fib(10));  // 55

    // break / continue
    int i = 0;
    while (i < 10) {
        i = i + 1;
        if (i % 2 == 0) {
            continue;        // skip even
        }
        if (i > 7) {
            break;
        }
        printf("%d\n", i);   // 1 3 5 7
    }

    return 0;
}