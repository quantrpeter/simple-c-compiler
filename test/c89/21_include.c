/* 21_include.c -- #include "..." pulls in local headers */
#include "include/defs.h"

int main(void) {
    struct Item it;

    printf("%d\n", VERSION);                 /* 2 */
    printf("%d\n", FAST);                    /* 0 */
    printf("%d\n", SLOW);                    /* 1 */
    printf("%d\n", sizeof(struct Item));     /* 8 */

    it.id = 3;
    it.value = 4;
    printf("%d\n", it.id * it.value);        /* 12 */
    return 0;
}