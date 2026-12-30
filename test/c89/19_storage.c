/* 19_storage.c -- storage-class specifiers and prototypes */
int first(int a[]);              /* prototype: used before definition */

static int filestatic = 7;

int main(void) {
    register int r = 3;          /* register accepted (treated as auto) */
    auto int a = 4;
    const int c = 5;
    static int s = 6;
    int arr[3] = {9, 8, 7};

    printf("%d\n", filestatic);                  /* 7 */
    printf("%d %d %d %d\n", r, a, c, s);         /* 3 4 5 6 */

    s = s + 1;
    printf("%d\n", s);                           /* 7 */

    printf("%d\n", first(arr));                  /* 9 */
    return 0;
}

int first(int a[]) {
    return a[0];
}