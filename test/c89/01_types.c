/* 01_types.c -- integer types and sizeof */
int main(void) {
    printf("%d\n", sizeof(char));     /* 1 */
    printf("%d\n", sizeof(short));    /* 2 */
    printf("%d\n", sizeof(int));      /* 4 */
    printf("%d\n", sizeof(long));     /* 4 (cmini: long == int) */
    printf("%d\n", sizeof(int *));    /* 8 */
    printf("%d\n", sizeof(char *));   /* 8 */

    char c = 65;
    short s = 300;
    int i = 70000;
    long l = 123456;
    unsigned char uc = 200;
    unsigned int ui = 4000000000u;

    printf("%d\n", c);                /* 65 */
    printf("%d\n", s);                /* 300 */
    printf("%d\n", i);                /* 70000 */
    printf("%d\n", l);                /* 123456 */
    printf("%d\n", uc);               /* 200 */
    printf("%u\n", ui);               /* 4000000000 */
    return 0;
}