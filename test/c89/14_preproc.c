/* 14_preproc.c -- preprocessor directives */
#define MAX 100
#define SQUARE(x) ((x) * (x))
#define LONGEXPR (1 + 2 * 3)
#define CONT ( \
    1 + \
    2 )

#define DEBUG 1

int main(void) {
    printf("%d\n", MAX);              /* 100 */
    printf("%d\n", SQUARE(5));        /* 25 */
    printf("%d\n", SQUARE(MAX));      /* 10000 */
    printf("%d\n", LONGEXPR);         /* 7 */
    printf("%d\n", CONT);             /* 3 */

#ifdef DEBUG
    printf("%s\n", "debug on");
#endif

#ifndef RELEASE
    printf("%s\n", "no release");
#endif

#if MAX > 50
    printf("%s\n", "max big");
#else
    printf("%s\n", "max small");
#endif

#if 0
    skipped text !!! ### ;;;
    int not = parsed;
#endif

#undef DEBUG
#ifdef DEBUG
    printf("%s\n", "bad");
#else
    printf("%s\n", "undef ok");
#endif
    return 0;
}