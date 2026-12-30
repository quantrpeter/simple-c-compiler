/* 04_pointers.c -- pointers and pointer arithmetic */
int main(void) {
    int a[3] = {1, 2, 3};
    int *p;
    int *q;
    int i;

    p = a;                      /* array decays to pointer */
    printf("%d\n", *p);         /* 1 */
    printf("%d\n", *(p + 1));   /* 2 */
    printf("%d\n", p[2]);       /* 3 */

    p = p + 2;
    printf("%d\n", *p);         /* 3 */
    p = p - 1;
    printf("%d\n", *p);         /* 2 */

    p = a;
    p = p + 1;
    *p = 20;
    printf("%d\n", a[1]);       /* 20 */

    p = a;
    q = &a[2];
    printf("%d\n", q - p);      /* 2 (element difference) */

    for (i = 0; i < 3; i = i + 1) {
        printf("%d\n", *(a + i));   /* 1 2 3 */
    }

    char buf[4] = "ab";
    char *bp = buf;
    printf("%s\n", bp);         /* ab */
    bp = bp + 1;
    printf("%c\n", *bp);        /* b */
    return 0;
}