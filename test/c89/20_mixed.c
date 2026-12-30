/* 20_mixed.c -- a larger program: global data, bubble sort, statistics */
#define N 8

int data[N] = {5, 2, 9, 1, 7, 3, 8, 6};

void sort(int a[], int n) {
    int i, j, t;
    for (i = 0; i < n - 1; i = i + 1) {
        for (j = 0; j < n - 1 - i; j = j + 1) {
            if (a[j] > a[j + 1]) {
                t = a[j];
                a[j] = a[j + 1];
                a[j + 1] = t;
            }
        }
    }
}

int maxof(int a[], int n) {
    int i, m;
    m = a[0];
    for (i = 1; i < n; i = i + 1) {
        if (a[i] > m) {
            m = a[i];
        }
    }
    return m;
}

int minof(int a[], int n) {
    int i, m;
    m = a[0];
    for (i = 1; i < n; i = i + 1) {
        if (a[i] < m) {
            m = a[i];
        }
    }
    return m;
}

int main(void) {
    int i, sum;
    sum = 0;

    for (i = 0; i < N; i = i + 1) {
        printf("%d ", data[i]);     /* 5 2 9 1 7 3 8 6  */
        sum = sum + data[i];
    }
    printf("\n");

    printf("sum=%d\n", sum);        /* sum=41 */

    sort(data, N);
    for (i = 0; i < N; i = i + 1) {
        printf("%d ", data[i]);     /* 1 2 3 5 6 7 8 9  */
    }
    printf("\n");

    printf("max=%d min=%d\n", maxof(data, N), minof(data, N));
    /* max=9 min=1 */
    return 0;
}