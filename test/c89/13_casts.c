/* 13_casts.c -- explicit casts and conversions */
int main(void) {
    int i = 300;
    char c;
    short s;
    unsigned char uc;
    int big = 200;
    char ch = 'A';
    int arr[10];

    c = (char) i;                     /* 300 mod 256 = 44 */
    printf("%d\n", c);                /* 44 */

    s = (short) 70000;                /* low 16 bits = 4464 */
    printf("%d\n", s);

    uc = (unsigned char) 200;
    printf("%d\n", uc);               /* 200 */

    printf("%d\n", (unsigned int) big);   /* 200 */

    printf("%d\n", ch);               /* 65 */
    printf("%c\n", ch);               /* A */
    printf("%d\n", ch + 1);           /* 66 (integer promotion) */

    printf("%d\n", sizeof(arr));              /* 40 */
    printf("%d\n", sizeof(arr) / sizeof(int));/* 10 */
    printf("%d\n", sizeof(char[5]));          /* 5 */
    return 0;
}