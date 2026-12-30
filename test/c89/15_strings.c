/* 15_strings.c -- string literals, char arrays, escapes */
int mylen(char *s) {
    int n;
    n = 0;
    while (*s != '\0') {
        n = n + 1;
        s = s + 1;
    }
    return n;
}

int main(void) {
    char *p = "hello, world";
    char buf[20];
    int i;

    printf("%s\n", p);                    /* hello, world */
    printf("%d\n", mylen(p));             /* 12 */
    printf("%c\n", p[0]);                 /* h */
    printf("%c\n", p[7]);                 /* w  (h e l l o , _ w ...) */

    /* copy p into buf with a loop */
    i = 0;
    while (p[i] != '\0') {
        buf[i] = p[i];
        i = i + 1;
    }
    buf[i] = '\0';
    printf("%s\n", buf);                  /* hello, world */
    printf("%d\n", mylen(buf));           /* 12 */

    /* escape sequences */
    printf("%s\n", "tab:\there");
    printf("%s\n", "quote:\"q\"");
    printf("%s\n", "back\\slash");
    printf("%d\n", '\n' == 10);           /* 1 */
    printf("%d\n", '\0' == 0);            /* 1 */
    printf("%d\n", '\\' == 92);           /* 1 */
    return 0;
}