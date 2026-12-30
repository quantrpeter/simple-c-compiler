/* 18_functions.c -- functions, recursion, parameters */
int fact(int n) {
    if (n <= 1) {
        return 1;
    }
    return n * fact(n - 1);
}

int gcd(int a, int b) {
    while (b != 0) {
        int t = b;
        b = a % b;
        a = t;
    }
    return a;
}

int fib(int n) {
    if (n < 2) {
        return n;
    }
    return fib(n - 1) + fib(n - 2);
}

int add3(int a, int b, int c) {
    return a + b + c;
}

int main(void) {
    printf("%d\n", fact(5));          /* 120 */
    printf("%d\n", fact(0));          /* 1 */
    printf("%d\n", fact(1));          /* 1 */
    printf("%d\n", gcd(48, 18));      /* 6 */
    printf("%d\n", gcd(17, 5));       /* 1 */
    printf("%d\n", fib(10));          /* 55 */
    printf("%d\n", add3(1, 2, 3));    /* 6 */
    printf("%d\n", add3(10, 20, 30)); /* 60 */
    return 0;
}