/* 12_operators.c -- the full C89 operator set */
int main(void) {
    int a = 12, b = 10;

    printf("%d\n", a + b);           /* 22 */
    printf("%d\n", a - b);           /* 2 */
    printf("%d\n", a * b);           /* 120 */
    printf("%d\n", a / b);           /* 1 */
    printf("%d\n", a % b);           /* 2 */

    printf("%d\n", a & b);           /* 8 */
    printf("%d\n", a | b);           /* 14 */
    printf("%d\n", a ^ b);           /* 6 */
    printf("%d\n", ~a);              /* -13 */
    printf("%d\n", a << 2);          /* 48 */
    printf("%d\n", a >> 1);          /* 6 */

    printf("%d\n", a == b);          /* 0 */
    printf("%d\n", a != b);          /* 1 */
    printf("%d\n", a < b);           /* 0 */
    printf("%d\n", a <= b);          /* 0 */
    printf("%d\n", a > b);           /* 1 */
    printf("%d\n", a >= b);          /* 1 */

    printf("%d\n", 1 && 1);          /* 1 */
    printf("%d\n", 1 && 0);          /* 0 */
    printf("%d\n", 0 || 1);          /* 1 */
    printf("%d\n", !0);              /* 1 */
    printf("%d\n", !5);              /* 0 */

    printf("%d\n", a > b ? a : b);   /* 12 (ternary) */

    /* compound assignment */
    a = 12;
    a += 5;  printf("%d\n", a);      /* 17 */
    a -= 3;  printf("%d\n", a);      /* 14 */
    a *= 2;  printf("%d\n", a);      /* 28 */
    a /= 4;  printf("%d\n", a);      /* 7 */
    a %= 3;  printf("%d\n", a);      /* 1 */
    a <<= 4; printf("%d\n", a);      /* 16 */
    a >>= 2; printf("%d\n", a);      /* 4 */
    a &= 6;  printf("%d\n", a);      /* 4 */
    a |= 9;  printf("%d\n", a);      /* 13 */
    a ^= 5;  printf("%d\n", a);      /* 8 */

    /* precedence and parentheses */
    printf("%d\n", 2 + 3 * 4);       /* 14 */
    printf("%d\n", (2 + 3) * 4);     /* 20 */
    printf("%d\n", 1 < 2 == 1);      /* 1 */

    /* prefix / postfix increment and decrement */
    a = 5;
    printf("%d\n", a++);             /* 5 */
    printf("%d\n", a);               /* 6 */
    printf("%d\n", ++a);             /* 7 */
    printf("%d\n", a--);             /* 7 */
    printf("%d\n", a);               /* 6 */
    printf("%d\n", --a);             /* 5 */
    return 0;
}