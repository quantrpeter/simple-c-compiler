/* 02_unsigned.c -- unsigned arithmetic, conversion, comparison */
int main(void) {
    unsigned int a = 4000000000u;
    unsigned int b = a + 1000000000u;   /* wraps mod 2^32 */
    printf("%u\n", b);                  /* 705032704 */

    int c = -1;
    unsigned int d = c;                 /* 4294967295 */
    printf("%u\n", d);

    printf("%d\n", c > 0);              /* 0  (signed) */
    printf("%d\n", -1 < 1);             /* 1  (signed) */
    printf("%d\n", d > 0);              /* 1  (unsigned) */

    printf("%u\n", 7 / 2u);             /* 3 */
    printf("%u\n", 7u % 3u);            /* 1 */

    unsigned int g = 1u << 31;          /* 2147483648 */
    printf("%u\n", g);
    printf("%u\n", g >> 1);             /* 1073741824 (logical shift) */

    char h = 200;                       /* char is signed: -56 */
    printf("%d\n", h);
    unsigned char k = 200;
    printf("%d\n", k);                  /* 200 */
    printf("%d\n", (int) k);            /* 200 */
    return 0;
}