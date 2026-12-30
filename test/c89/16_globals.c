/* 16_globals.c -- globals, statics, initialization */
int g = 10;
int arr[4] = {1, 2, 3, 4};
char msg[] = "global string";
int *ptr = 0;

int counter(void) {
    static int n = 0;
    n = n + 1;
    return n;
}

int bump(void) {
    static int m;              /* zero-initialized */
    m = m + 5;
    return m;
}

int main(void) {
    printf("%d\n", g);                     /* 10 */
    printf("%d\n", arr[0] + arr[3]);       /* 5 */
    printf("%s\n", msg);                   /* global string */

    g = g * 2;
    printf("%d\n", g);                     /* 20 */

    arr[1] = 20;
    printf("%d\n", arr[1]);                /* 20 */

    printf("%d\n", counter());             /* 1 */
    printf("%d\n", counter());             /* 2 */
    printf("%d\n", counter());             /* 3 */

    printf("%d\n", bump());                /* 5 */
    printf("%d\n", bump());                /* 10 */

    ptr = arr;
    printf("%d\n", *ptr);                  /* 1 */
    return 0;
}