/*
 * Simple cmini-HLS blink LED example for iCESugar-Pro (Lattice ECP5).
 *
 * The generated icesugar_pro_top wrapper calls blink_led(tick) roughly every
 * 0.67 s (2^24 cycles @ 25 MHz) with an incrementing 8-bit tick counter, and
 * drives the onboard active-low RGB LED from ap_return[2:0]:
 *   bit 0 -> Red   (pin B11)
 *   bit 1 -> Green (pin A11)
 *   bit 2 -> Blue  (pin A12)
 *
 * Build Verilog + LPF:
 *   java -jar ../../target/cmini.jar --hls --icesugar --top blink_led blink.c
 * blink.v
 */

unsigned char blink_led(unsigned char tick) {
  unsigned char phase = tick & 3;
  unsigned char color = 0;

  // if (phase == 0) {
  //     color = 1; /* Red   (3'b001) */
  // } else if (phase == 1) {
  //     color = 2; /* Green (3'b010) */
  // } else if (phase == 2) {
  //     color = 4; /* Blue  (3'b100) */
  // } else {
  //     color = 0; /* Off   (3'b000) */
  // }

  if (phase == 0) {
    color = 2;
  } else {
    color = 4;
  }

  return color;
}
