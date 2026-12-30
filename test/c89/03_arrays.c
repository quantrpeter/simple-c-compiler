/* 03_arrays.c -- 1-D and 2-D arrays */
int sum(int a[], int n) {
    int i, s;
    s = 0;
    for (i = 0; i < n; i = i + 1) {
        s = s + a[i];
    }
    return s;
}

int main(void) {
    int a[5] = {10, 20, 30, 40, 50};
    int b[5];
    int c[2][3] = {{1, 2, 3}, {4, 5, 6}};
    char s[6] = "hello";
    int i;

    printf("%d\n", a[0]);               /* 10 */
    printf("%d\n", a[4]);               /* 50 */
    printf("%d\n", sizeof(a));          /* 20 */
    printf("%d\n", sizeof(a) / sizeof(a[0]));   /* 5 */

    for (i = 0; i < 5; i = i + 1) {
        b[i] = a[i] * 2;
    }
    printf("%d\n", sum(b, 5));          /* 300 */

    printf("%d\n", c[0][0]);            /* 1 */
    printf("%d\n", c[1][2]);            /* 6 */
    printf("%d\n", sizeof(c));          /* 24 */

    printf("%s\n", s);                  /* hello */
    printf("%c\n", s[4]);               /* o */
    return 0;
}