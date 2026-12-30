/* 11_goto.c -- goto and labels */
int main(void) {
    int i = 0;
    int sum = 0;

loop:
    i = i + 1;
    if (i <= 5) {
        sum = sum + i;
        goto loop;
    }

    printf("%d\n", sum);             /* 15 */

    if (i != 6) {
        goto fail;
    }
    printf("%s\n", "ok");
    goto end;

fail:
    printf("%s\n", "fail");

end:
    printf("%s\n", "done");
    return 0;
}