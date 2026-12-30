// test.c -- exercise the cmini subset
int add(int a, int b) {
    return a + b;
}

int main() {
    int x = 5;
    int y = 3;
    int z = x * y + 2;

    printf("%d\n", z);          // 17
    printf("%d\n", add(x, y));  // 8

    if (z > 10) {
        printf("%d\n", x);      // 5
    } else {
        printf("%d\n", y);
    }

    int i = 0;
    while (i < 3) {
        printf("%d\n", i);      // 0 1 2
        i = i + 1;
    }

    int n = 7;
    if (n % 2 == 1) {
        printf("%d\n", n);      // 7
    }

    return 0;
}