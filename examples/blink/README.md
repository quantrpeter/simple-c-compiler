# iCESugar-Pro Blink LED Example (`blink`)

A minimal pure-C89 `cmini-HLS` example that blinks the RGB LED on the **iCESugar-Pro** (Lattice ECP5-25F) board in a **Red → Green → Blue → Off** sequence.

## Structure

- `blink.c` — Pure C89 function `blink_led(unsigned char tick)` mapping `tick & 3` to RGB LED bits (`1`=Red, `2`=Green, `4`=Blue, `0`=Off).
- `tb_blink.v` — Icarus Verilog testbench verifying `blink_led` directly.
- `Makefile` — Compiles C to Verilog + LPF via `cmini.jar`, runs `iverilog`/`vvp` simulation, builds the ECP5 bitstream in Docker (`quantrpeter/ice40:latest`), and flashes via `iCELink` / `icesprog`.

### Module Hierarchy

```text
FPGA:       icesugar_pro_top ──▶ u_hls : blink_led
Simulation: tb_blink         ──▶ dut   : blink_led
```

`icesugar_pro_top` triggers `blink_led` roughly every 0.67 s (`2^24` cycles at 25 MHz) with an incrementing `arg_seq` and latches `ap_return[2:0]` onto the active-low RGB LED pins (`led_r`=B11, `led_g`=A11, `led_b`=A12).

## Usage

```bash
make sim            # Generate blink.v and run testbench
make bit            # Build blink.bit via Docker
make flash          # Copy blink.bit to iCELink (or fallback to icesprog)
make USE_DOCKER=0 bit   # Build using local yosys/nextpnr-ecp5/ecppack
make clean          # Remove generated files
```
