/*
 * Small cmini-HLS example: C89 function with embedded __rtl combinational block.
 *
 *   HLS (iCESugar-Pro):
 *     java -jar ../../target/cmini.jar --hls --icesugar --top bitrev_xor bitrev_demo.c bitrev_demo.v
 */

unsigned char bitrev_xor(unsigned char x, unsigned char mask) {
    unsigned char y = 0;

#ifdef __HLS__
    __rtl combinational {
        wire [7:0] rev = {x[0], x[1], x[2], x[3],
                          x[4], x[5], x[6], x[7]};
        assign y = rev ^ mask;
    } : "=y"(y) : "x"(x), "mask"(mask);
#else
    /* Portable pure-C89 behavioral reference fallback */
    int i;
    unsigned char rev = 0;
    for (i = 0; i < 8; i++) {
        rev = (rev << 1) | ((x >> i) & 1);
    }
    y = rev ^ mask;
#endif

    return y;
}
