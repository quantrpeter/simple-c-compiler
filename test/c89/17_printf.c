/* 17_printf.c -- printf conversion specifiers */
int main(void) {
    printf("%d\n", 42);               /* 42 */
    printf("%i\n", -42);              /* -42 */
    printf("%u\n", 4294967295u);      /* 4294967295 */
    printf("%x\n", 255);              /* ff */
    printf("%X\n", 255);              /* FF */
    printf("%o\n", 8);                /* 10 */
    printf("%c\n", 'A');              /* A */
    printf("%s\n", "text");           /* text */
    printf("%%\n");                   /* % */
    printf("%d %d %d\n", 1, 2, 3);    /* 1 2 3 */
    printf("%s=%d\n", "n", 5);        /* n=5 */
    printf("%d-%s-%c-%x\n", 7, "s", 'z', 16);   /* 7-s-z-10 */
    return 0;
}