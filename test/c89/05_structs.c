/* 05_structs.c -- struct declaration, members, nesting */
struct Point {
    int x;
    int y;
};

struct Rect {
    struct Point tl;
    int w;
    int h;
};

int area(struct Point *p) {
    return p->x * p->y;
}

int main(void) {
    struct Point p;
    struct Point q = {7, 9};
    struct Rect r;
    struct Point arr[2];
    struct Point *pp;
    int i;

    p.x = 3;
    p.y = 4;
    printf("%d\n", p.x);                    /* 3 */
    printf("%d\n", p.y);                    /* 4 */
    printf("%d\n", sizeof(struct Point));   /* 8 */

    printf("%d\n", area(&q));               /* 63 */

    r.tl.x = 1;
    r.tl.y = 2;
    r.w = 10;
    r.h = 5;
    printf("%d\n", r.tl.x);                 /* 1 */
    printf("%d\n", r.w * r.h);              /* 50 */
    printf("%d\n", sizeof(struct Rect));    /* 16 */

    arr[0].x = 10;
    arr[1].y = 20;
    printf("%d\n", arr[0].x);               /* 10 */
    printf("%d\n", arr[1].y);               /* 20 */

    pp = &arr[1];
    printf("%d\n", pp->y);                  /* 20 */
    return 0;
}