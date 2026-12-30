/* 06_unions.c -- unions overlay their members */
union U {
    int i;
    char c;
    short s;
};

int main(void) {
    union U u;

    printf("%d\n", sizeof(union U));    /* 4 (largest member) */

    u.i = 300;                          /* 0x0000012C */
    printf("%d\n", u.i);                /* 300 */
    printf("%d\n", u.c);                /* low byte: 44 */

    u.c = 65;
    printf("%d\n", u.i);                /* 321: low byte now 65, but byte 1
                                           (0x01, from 300=0x012C) is kept */

    u.s = 70000;                        /* keeps low 16 bits: 4464 */
    printf("%d\n", u.s);                /* 4464 */
    return 0;
}