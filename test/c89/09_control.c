/* 09_control.c -- if/else, while, do-while, for, break, continue */
int main(void) {
    int i, j, sum;

    /* if / else-if chain */
    i = 5;
    if (i < 3) {
        printf("%s\n", "small");
    } else if (i < 10) {
        printf("%s\n", "medium");
    } else {
        printf("%s\n", "large");
    }

    /* while */
    i = 0;
    while (i < 3) {
        printf("%d\n", i);           /* 0 1 2 */
        i = i + 1;
    }

    /* do-while (body runs at least once) */
    j = 0;
    do {
        j = j + 1;
    } while (j < 3);
    printf("%d\n", j);               /* 3 */

    /* for */
    sum = 0;
    for (i = 0; i < 5; i = i + 1) {
        sum = sum + i;
    }
    printf("%d\n", sum);             /* 10 */

    /* nested loops with continue */
    for (i = 0; i < 3; i = i + 1) {
        for (j = 0; j < 3; j = j + 1) {
            if (j == 1) {
                continue;
            }
            printf("%d%d\n", i, j);  /* 00 02 10 12 20 22 */
        }
    }

    /* break with an always-true condition */
    for (i = 0; ; i = i + 1) {
        if (i > 4) {
            break;
        }
    }
    printf("%d\n", i);               /* 5 */

    /* comma operator in for-head */
    i = 0;
    j = 0;
    for (i = 0, j = 10; i < j; i = i + 1, j = j - 1) {
        ;
    }
    printf("%d %d\n", i, j);         /* 5 5 */
    return 0;
}