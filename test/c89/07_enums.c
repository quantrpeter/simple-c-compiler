/* 07_enums.c -- enumerations */
enum Color { RED, GREEN = 5, BLUE };
enum Day { MON, TUE, WED, THU, FRI, SAT, SUN };

int main(void) {
    enum Color c;
    enum Day d;

    printf("%d\n", RED);                     /* 0 */
    printf("%d\n", GREEN);                   /* 5 */
    printf("%d\n", BLUE);                    /* 6 */
    printf("%d\n", sizeof(enum Color));      /* 4 */

    c = BLUE;
    printf("%d\n", c);                       /* 6 */
    c = RED;
    printf("%d\n", c);                       /* 0 */

    switch (c) {
        case RED:
            printf("%s\n", "red");
            break;
        case GREEN:
            printf("%s\n", "green");
            break;
        default:
            printf("%s\n", "other");
            break;
    }

    d = FRI;
    printf("%d\n", d);                       /* 4 */
    return 0;
}