/* 08_typedef.c -- typedef of scalars, pointers, arrays, structs */
typedef int Int32;
typedef unsigned char Byte;
typedef char *String;
typedef int Arr4[4];

struct Pair {
    Int32 a;
    Int32 b;
};
typedef struct Pair Pair;

int main(void) {
    Int32 x = 42;
    Byte b = 255;
    String s = "typedef";
    Arr4 arr;
    Pair p;
    int i;

    printf("%d\n", x);                   /* 42 */
    printf("%d\n", sizeof(Int32));       /* 4 */

    printf("%d\n", b);                   /* 255 */

    printf("%s\n", s);                   /* typedef */

    for (i = 0; i < 4; i = i + 1) {
        arr[i] = i * i;
    }
    printf("%d\n", arr[3]);              /* 9 */
    printf("%d\n", sizeof(Arr4));        /* 16 */

    p.a = 1;
    p.b = 2;
    printf("%d\n", p.a + p.b);           /* 3 */
    return 0;
}