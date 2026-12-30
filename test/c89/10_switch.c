/* 10_switch.c -- switch/case/default, fall-through */
int main(void) {
    int i;

    for (i = 0; i < 6; i = i + 1) {
        switch (i) {
            case 0:
                printf("%s\n", "zero");
                break;
            case 1:
            case 2:
                printf("%s\n", "one-or-two");
                break;
            case 3:
                printf("%s\n", "three");
                /* fall through on purpose */
            case 4:
                printf("%s\n", "four");
                break;
            default:
                printf("%s\n", "many");
                break;
        }
    }
    printf("%d\n", i);               /* 6 */

    switch (2) {
        case 2:
            printf("%s\n", "two");
            break;
    }
    return 0;
}